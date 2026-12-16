// SPDX-License-Identifier: Apache-2.0
package main

import (
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"time"
)

// Prefer the project's wrapper (including a parent reactor's wrapper), then
// the installed Maven. Never compile/package or run tests to resolve a tree.
func selectorMavenCommand(project string) (string,error) {
	wrapper := "mvnw"
	if runtime.GOOS=="windows" {wrapper="mvnw.cmd"}
	for dir:=project;;dir=filepath.Dir(dir) {
		path:=filepath.Join(dir,wrapper)
		if info,err:=os.Stat(path);err==nil && info.Mode().IsRegular() &&
			(runtime.GOOS=="windows" || info.Mode().Perm()&0111!=0) {return path,nil}
		if filepath.Dir(dir)==dir {break}
	}
	return exec.LookPath("mvn")
}

// A fresh output file per invocation prevents stale or partially resolved trees
// from being treated as successful evidence. Append reactor module trees.
func selectorMavenTree(pom string, profiles []string, out io.Writer) (selectorEvidence,error) {
	e:=selectorEvidence{hits:map[string]map[string]bool{}}
	pom,err:=filepath.Abs(pom);if err!=nil{return e,err}
	project:=filepath.Dir(pom)
	maven,err:=selectorMavenCommand(project);if err!=nil{return e,fmt.Errorf("Maven not available: %w",err)}
	tmp,err:=os.MkdirTemp("","sw-selector-maven-");if err!=nil{return e,err}
	defer os.RemoveAll(tmp)
	tree:=filepath.Join(tmp,"dependencies.txt")
	args:=[]string{"-B","-f",pom,"org.apache.maven.plugins:maven-dependency-plugin:3.8.1:tree","-DoutputType=text","-Dtokens=standard","-Dverbose=false","-DappendOutput=true","-DoutputFile="+tree}
	if len(profiles)>0 {args=append(args,"-P"+strings.Join(profiles,","))}
	ctx,cancel:=context.WithTimeout(context.Background(),5*time.Minute);defer cancel()
	var cmd *exec.Cmd
	if runtime.GOOS=="windows" && (strings.HasSuffix(strings.ToLower(maven),".cmd")||strings.HasSuffix(strings.ToLower(maven),".bat")) {
		// cmd's expansion differs from normal argv. Reject shell metacharacters
		// rather than interpret arbitrary filenames/profile strings as commands.
		for _,arg:=range append([]string{maven},args...) {
			if strings.ContainsAny(arg,"&|<>^()%!\"\r\n") {return e,fmt.Errorf("Maven batch path/argument requires manual --tree export")}
		}
		cmd=exec.CommandContext(ctx,"cmd.exe",append([]string{"/d","/v:off","/c","call",maven},args...)...)
	} else {
		cmd=exec.CommandContext(ctx,maven,args...)
	}
	cmd.Dir=project
	cmd.Stdout=out
	cmd.Stderr=out
	fmt.Fprintf(out,"Resolving Maven dependencies: %s\n",pom)
	if err=cmd.Run();err!=nil{
		if ctx.Err()!=nil{return e,fmt.Errorf("Maven dependency resolution timed out: %w",ctx.Err())}
		return e,fmt.Errorf("Maven dependency:tree failed: %w",err)
	}
	if err=e.tree(tree);err!=nil{return e,fmt.Errorf("Maven tree unavailable: %w",err)}
	return e,nil
}

func selectorMergeEvidence(dst *selectorEvidence,src selectorEvidence) {
	for rule,hits:=range src.hits {for reason:=range hits {dst.add(rule,reason)}}
	if dst.versions==nil{dst.versions=map[string]map[string]bool{}}
	for family,versions:=range src.versions{
		if dst.versions[family]==nil{dst.versions[family]=map[string]bool{}}
		for version:=range versions{dst.versions[family][version]=true}
	}
	dst.complete=dst.complete||src.complete
}

func selectorLocalPOM() []string {
	if info,err:=os.Stat("pom.xml");err==nil&&info.Mode().IsRegular(){return []string{"pom.xml"}}
	return nil
}

// Only guess a local build artifact when exactly one candidate is present.
// A multi-module deployment or ambiguous target requires an explicit --jar.
func selectorLocalArchive(pom string) (string,error) {
	target:=filepath.Join(filepath.Dir(pom),"target")
	files,err:=os.ReadDir(target);if os.IsNotExist(err){return "",nil};if err!=nil{return "",err}
	var candidates []string
	for _,f:=range files {
		n:=f.Name()
		if !f.Type().IsRegular() || !(strings.HasSuffix(n,".jar")||strings.HasSuffix(n,".war")) ||
			strings.HasPrefix(n,"original-") || strings.HasSuffix(n,"-sources.jar") || strings.HasSuffix(n,"-javadoc.jar") ||
			strings.HasSuffix(n,"-tests.jar") || strings.HasSuffix(n,"-test.jar") || strings.HasSuffix(n,"-plain.jar") {continue}
		candidates=append(candidates,filepath.Join(target,n))
	}
	if len(candidates)>1{return "",fmt.Errorf("multiple target archives in %s; specify --jar",target)}
	if len(candidates)==1{return candidates[0],nil}
	return "",nil
}

// Exported dependency trees are authoritative offline inputs. Otherwise resolve
// with Maven first. On failure, discard partial Maven output and fall back to
// packaged runtime classes. Raw POM/imports are weaker evidence only.
func collectSelectorEvidence(jars,poms,trees,sources,profiles,libs []string,noMaven bool,out,errOut io.Writer) (selectorEvidence,error) {
	e:=selectorEvidence{hits:map[string]map[string]bool{}}
	if len(trees)>0 {
		for _,p:=range trees {if err:=e.tree(p);err!=nil{return e,err}}
		fmt.Fprintln(out,"Dependency source: exported Maven tree")
		return e,nil
	}
	if len(poms)==0&&!noMaven {poms=selectorLocalPOM()}
	if len(poms)>0&&!noMaven {
		resolved:=selectorEvidence{hits:map[string]map[string]bool{}}
		ok:=true
		for _,p:=range poms {
			part,err:=selectorMavenTree(p,profiles,errOut)
			if err!=nil {fmt.Fprintf(errOut,"[WARN] %v; falling back to packaged dependencies/POM.\n",err);ok=false;break}
			selectorMergeEvidence(&resolved,part)
		}
		if ok {fmt.Fprintln(out,"Dependency source: Maven dependency:tree");return resolved,nil}
	}
	if len(jars)==0&&len(libs)==0 {
		for _,p:=range poms {
			jar,err:=selectorLocalArchive(p)
			if err!=nil {fmt.Fprintf(errOut,"[WARN] %v\n",err);continue}
			if jar!="" {jars=append(jars,jar)}
		}
	}
	for _,p:=range jars {if err:=e.archive(p);err!=nil{return e,err}}
	for _,p:=range libs {if err:=e.libDir(p);err!=nil{return e,err}}
	// For archive fallback, declared dependencies and explicit source evidence
	// may preserve extra plugins (e.g. provided container dependencies).
	for _,p:=range poms {if err:=e.pom(p);err!=nil{return e,err}}
	for _,p:=range sources {if err:=e.source(p);err!=nil{return e,err}}
	if len(jars)+len(poms)+len(sources)+len(libs)==0 {return e,fmt.Errorf("no pom.xml or dependency input; specify --pom, --jar, --lib-dir, --tree or --source")}
	if len(libs)>0 {fmt.Fprintln(out,"Dependency source: runtime lib directory fallback (JAR/POM/source supplement)")} else if len(jars)>0 {fmt.Fprintln(out,"Dependency source: JAR/WAR fallback (POM/source supplement)")} else {fmt.Fprintln(out,"Dependency source: POM/source fallback (incomplete)")}
	return e,nil
}
