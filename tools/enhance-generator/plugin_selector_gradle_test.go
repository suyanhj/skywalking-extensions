// SPDX-License-Identifier: Apache-2.0
package main

import (
	"bytes"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
)

func TestSelectorGradlePriorityAndFallback(t *testing.T) {
	if runtime.GOOS == "windows" { t.Skip("POSIX wrapper fixture") }
	dir, agent := t.TempDir(), selectorFixture(t)
	selectorWrite(t, dir, "settings.gradle.kts", []byte("rootProject.name = \"example\""))
	selectorWrite(t, filepath.Join(agent,"plugins"), "apm-okhttp-3.x-plugin-9.6.0.jar", nil)
	jar := selectorWrite(t, dir, "app.jar", selectorZip(t, map[string][]byte{
		"BOOT-INF/lib/mysql.jar": selectorZip(t, map[string][]byte{"com/mysql/cj/Driver.class": nil}),
	}))
	wrapper := filepath.Join(dir,"gradlew")
	script := "#!/bin/sh\nset -eu\nfor arg in \"$@\"; do\n case \"$arg\" in\n -Dsw.selector.output=*) output=${arg#*=};;\n -Dsw.selector.module=:app) module=app;;\n :app:swSelectorRuntimeDependencies) task=ok;;\n esac\ndone\ntest \"$module\" = app && test \"$task\" = ok\nprintf '%s\\n' '{\"schema\":1,\"module\":\":app\",\"dependencies\":[{\"group\":\"com.squareup.okhttp3\",\"artifact\":\"okhttp\",\"version\":\"4.7.2\"}]}' > \"$output\"\n"
	if err:=os.WriteFile(wrapper,[]byte(script),0755);err!=nil{t.Fatal(err)}
	var out, stderr bytes.Buffer
	args:=[]string{"plugins","--agent",agent,"--gradle",dir,"--module",":app","--jar",jar}
	if err:=run(args,&out,&stderr);err!=nil{t.Fatal(err,stderr.String())}
	for _,want:=range []string{"Dependency source: Gradle runtimeClasspath","KEEP     plugins/apm-okhttp-4","OMIT     plugins/apm-okhttp-3","OMIT     plugins/apm-mysql-8"} {
		if !strings.Contains(out.String(),want){t.Fatal(want,out.String())}
	}
	// A partial report from a failed command must never influence selection.
	if err:=os.WriteFile(wrapper,[]byte(script+"exit 1\n"),0755);err!=nil{t.Fatal(err)}
	out.Reset();stderr.Reset()
	if err:=run(args,&out,&stderr);err!=nil{t.Fatal(err,stderr.String())}
	for _,want:=range []string{"JAR/WAR fallback","KEEP     plugins/apm-mysql-8","OMIT     plugins/apm-okhttp-4"} {
		if !strings.Contains(out.String(),want){t.Fatal(want,out.String())}
	}
	if !strings.Contains(stderr.String(),"falling back"){t.Fatal(stderr.String())}
	out.Reset();stderr.Reset()
	if err:=run(append(args,"--no-resolve"),&out,&stderr);err!=nil{t.Fatal(err)}
	if !strings.Contains(out.String(),"JAR/WAR fallback")||strings.Contains(stderr.String(),"Resolving Gradle"){t.Fatal(out.String(),stderr.String())}
}

func TestSelectorGradleInvalidReport(t *testing.T) {
	dir:=t.TempDir()
	for _,body:=range []string{
		`{}`, `{"schema":1,"module":":wrong","dependencies":[]}`,
		`{"schema":1,"module":":","dependencies":null}`,
		`{"schema":1,"module":":","dependencies":[{"group":"x","artifact":"okhttp"}]}`,
	} {
		path:=selectorWrite(t,dir,"dependencies.json",[]byte(body))
		e,err:=selectorReadGradleReport(path,":")
		if err==nil||e.complete{t.Fatal("accepted incomplete report",body)}
	}
	for _,module:=range []string{"app",":app:","::app",":..",":app;build",":app/other"} {
		if selectorGradleModule(module){t.Fatal("accepted invalid module",module)}
	}
	for _,module:=range []string{":",":app",":platform:application",":my-app"} {
		if !selectorGradleModule(module){t.Fatal("rejected module",module)}
	}
}

func TestSelectorGradleRootArchive(t *testing.T) {
	dir,agent:=t.TempDir(),selectorFixture(t)
	selectorWrite(t,dir,"build.gradle",nil)
	libs:=filepath.Join(dir,"build","libs")
	if err:=os.MkdirAll(libs,0755);err!=nil{t.Fatal(err)}
	selectorWrite(t,libs,"app.jar",selectorZip(t,map[string][]byte{
		"BOOT-INF/lib/mysql.jar":selectorZip(t,map[string][]byte{"com/mysql/cj/Driver.class":nil}),
	}))
	selectorWrite(t,libs,"app-plain.jar",nil)
	var out,stderr bytes.Buffer
	args:=[]string{"plugins","--agent",agent,"--gradle",dir,"--no-resolve"}
	if err:=run(args,&out,&stderr);err!=nil{t.Fatal(err,stderr.String())}
	if !strings.Contains(out.String(),"KEEP     plugins/apm-mysql-8"){t.Fatal(out.String())}
	if err:=run(append(args,"--module",":app"),&out,&stderr);err==nil{t.Fatal("non-root module guessed root artifact")}
}
