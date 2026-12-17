// SPDX-License-Identifier: Apache-2.0
package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"
)

// Run only an isolated dependency-graph task. The init script is temporary,
// independent of the project's build DSL, and never resolves artifact files.
const selectorGradleInit = `
import groovy.json.JsonOutput
import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.UnresolvedDependencyResult

gradle.projectsEvaluated {
    if (gradle.rootProject.projectDir.canonicalFile != new File(System.getProperty('sw.selector.project')).canonicalFile) {
        throw new GradleException("Specify the Gradle root with --gradle and the deployment --module")
    }
    def module = System.getProperty('sw.selector.module')
    def selected = gradle.rootProject.findProject(module)
    if (selected == null) {
        throw new GradleException("Unknown deployment module: " + module)
    }
    def configuration = selected.configurations.findByName('runtimeClasspath')
    if (configuration == null || !configuration.canBeResolved) {
        throw new GradleException("No resolvable runtimeClasspath in " + module + "; specify the deployment --module")
    }
    selected.tasks.register('swSelectorRuntimeDependencies') {
        doLast {
            def graph = configuration.incoming.resolutionResult
            def unresolved = graph.allDependencies.findAll { it instanceof UnresolvedDependencyResult }
            if (!unresolved.isEmpty()) {
                throw new GradleException("Unresolved runtime dependencies: " + unresolved.collect { it.attempted }.join(', '))
            }
            def coordinates = []
            def rootBuild = graph.rootComponent.get().id.build
            graph.allComponents.each { component ->
                def id = component.id
                if (id instanceof ModuleComponentIdentifier) {
                    coordinates.add([group: id.group, artifact: id.module, version: id.version])
                } else if (id instanceof ProjectComponentIdentifier) {
                    if (id.build != rootBuild) {
                        throw new GradleException("Included-build runtime dependency; supply the deployment JAR/lib directory")
                    }
                    def project = gradle.rootProject.findProject(id.projectPath)
                    def runtime = project?.configurations?.findByName('runtimeClasspath')
                    if (runtime?.allDependencies?.any { it instanceof FileCollectionDependency }) {
                        throw new GradleException("Local file runtime dependencies in " + id.projectPath + "; supply the deployment JAR/lib directory")
                    }
                } else {
                    throw new GradleException("Unsupported runtime component: " + id)
                }
            }
            coordinates.sort { a, b -> [a.group, a.artifact, a.version].join(':') <=> [b.group, b.artifact, b.version].join(':') }
            new File(System.getProperty('sw.selector.output')).setText(
                JsonOutput.toJson([schema: 1, module: module, dependencies: coordinates]), 'UTF-8')
        }
    }
}
`

type selectorGradleReport struct {
	Schema int `json:"schema"`
	Module string `json:"module"`
	Dependencies []struct {
		Group string `json:"group"`
		Artifact string `json:"artifact"`
		Version string `json:"version"`
	} `json:"dependencies"`
}

func selectorGradleProject(dir string) bool {
	for _, name := range []string{"settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts"} {
		if info, err := os.Stat(filepath.Join(dir, name)); err == nil && info.Mode().IsRegular() {
			return true
		}
	}
	return false
}

func selectorGradleModule(module string) bool {
	if module == ":" { return true }
	if !strings.HasPrefix(module, ":") { return false }
	for _, part := range strings.Split(module[1:], ":") {
		if part == "" || part == "." || part == ".." { return false }
		for _, r := range part {
			if !(r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '_' || r == '-' || r == '.') { return false }
		}
	}
	return true
}

func selectorGradleCommand(project string) (string, error) {
	wrapper := "gradlew"
	if runtime.GOOS == "windows" { wrapper = "gradlew.bat" }
	path := filepath.Join(project, wrapper)
	if info, err := os.Stat(path); err == nil && info.Mode().IsRegular() &&
		(runtime.GOOS == "windows" || info.Mode().Perm() & 0111 != 0) {
		return path, nil
	}
	return exec.LookPath("gradle")
}

func selectorReadGradleReport(path, module string) (selectorEvidence, error) {
	e := selectorEvidence{hits: map[string]map[string]bool{}}
	data, err := os.ReadFile(path)
	if err != nil { return e, err }
	var report selectorGradleReport
	if err := json.Unmarshal(data, &report); err != nil { return e, err }
	if report.Schema != 1 || report.Module != module || report.Dependencies == nil {
		return e, fmt.Errorf("invalid Gradle runtime dependency report")
	}
	for _, d := range report.Dependencies {
		if d.Group == "" || d.Artifact == "" || d.Version == "" {
			return selectorEvidence{}, fmt.Errorf("incomplete Gradle component coordinates")
		}
		e.artifact(d.Artifact, "Gradle runtimeClasspath: "+d.Group+":"+d.Artifact+":"+d.Version)
		e.resolvedVersion(d.Group, d.Artifact, d.Version)
	}
	e.complete = true
	return e, nil
}

func selectorGradleTree(project, module string, out io.Writer) (selectorEvidence, error) {
	e := selectorEvidence{hits: map[string]map[string]bool{}}
	project, err := filepath.Abs(project)
	if err != nil { return e, err }
	if !selectorGradleProject(project) { return e, fmt.Errorf("no Gradle project in %s", project) }
	gradle, err := selectorGradleCommand(project)
	if err != nil { return e, fmt.Errorf("Gradle not available: %w", err) }
	tmp, err := os.MkdirTemp("", "sw-selector-gradle-")
	if err != nil { return e, err }
	defer os.RemoveAll(tmp)
	initPath, reportPath := filepath.Join(tmp, "selector.gradle"), filepath.Join(tmp, "dependencies.json")
	if err := os.WriteFile(initPath, []byte(selectorGradleInit), 0600); err != nil { return e, err }
	task := strings.TrimSuffix(module, ":") + ":swSelectorRuntimeDependencies"
	args := []string{"--no-daemon", "--no-configuration-cache", "--no-configure-on-demand", "--console=plain", "--init-script", initPath,
		"-Dsw.selector.project="+project, "-Dsw.selector.module="+module, "-Dsw.selector.output="+reportPath, task}
	// Wrapper initialization and dependency resolution can take time on cold caches.
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	cmd, err := selectorBuildCommand(ctx, gradle, args)
	if err != nil { return e, err }
	cmd.Dir, cmd.Stdout, cmd.Stderr = project, out, out
	fmt.Fprintf(out, "Resolving Gradle runtimeClasspath: %s (%s)\n", project, module)
	if err := cmd.Run(); err != nil {
		if ctx.Err() != nil { return e, fmt.Errorf("Gradle dependency resolution timed out: %w", ctx.Err()) }
		return e, fmt.Errorf("Gradle runtimeClasspath resolution failed: %w", err)
	}
	return selectorReadGradleReport(reportPath, module)
}
