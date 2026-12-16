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

func TestSelectorMavenPriorityAndFallback(t *testing.T) {
	if runtime.GOOS=="windows" {t.Skip("POSIX wrapper fixture")}
	dir:=t.TempDir()
	agent:=selectorFixture(t)
	pom:=selectorWrite(t,dir,"pom.xml",[]byte("<project><dependencies><dependency><artifactId>okhttp</artifactId></dependency></dependencies></project>"))
	nested:=selectorZip(t,map[string][]byte{"com/mysql/cj/Driver.class":nil})
	jar:=selectorWrite(t,dir,"app.jar",selectorZip(t,map[string][]byte{"BOOT-INF/lib/mysql.jar":nested}))
	wrapper:=filepath.Join(dir,"mvnw")
	script:="#!/bin/sh\nset -eu\nfor arg in \"$@\"; do\n case \"$arg\" in\n -DoutputFile=*) output=\${arg#*=};;\n -Pprod) profile=prod;;\n esac\ndone\ntest \"$profile\" = prod\nprintf '%s\\n' 'example:app:jar:1.0' '+- redis.clients:jedis:jar:3.9.0:compile' '\\- com.mysql:mysql-connector-j:jar:8.0.33:test' > \"$output\"\n"
	if err:=os.WriteFile(wrapper,[]byte(script),0755);err!=nil{t.Fatal(err)}
	var out,errs bytes.Buffer
	args:=[]string{"plugins","--agent",agent,"--pom",pom,"--jar",jar,"--profile","prod"}
	if err:=run(args,&out,&errs);err!=nil{t.Fatal(err,errs.String())}
	for _,want:=range []string{"Dependency source: Maven dependency:tree","KEEP     plugins/jedis","OMIT     plugins/apm-mysql-8","OMIT     plugins/apm-okhttp"} {if !strings.Contains(out.String(),want){t.Fatalf("missing %s: %s",want,out.String())}}
	if err:=os.WriteFile(wrapper,[]byte("#!/bin/sh\nexit 1\n"),0755);err!=nil{t.Fatal(err)}
	out.Reset();errs.Reset()
	if err:=run(args,&out,&errs);err!=nil{t.Fatal(err)}
	if !strings.Contains(out.String(),"JAR/WAR fallback")||!strings.Contains(out.String(),"KEEP     plugins/apm-mysql-8")||!strings.Contains(errs.String(),"falling back"){t.Fatal(out.String(),errs.String())}
}
func TestSelectorExportedTreeOverridesMaven(t *testing.T){
	dir:=t.TempDir()
	agent:=selectorFixture(t)
	tree:=selectorWrite(t,dir,"tree.txt",[]byte("example:app:jar:1.0\n+- redis.clients:jedis:jar:3.9.0:compile\n"))
	var out,errs bytes.Buffer
	if err:=run([]string{"plugins","--agent",agent,"--tree",tree,"--pom",filepath.Join(dir,"missing.xml"),"--jar",filepath.Join(dir,"missing.jar")},&out,&errs);err!=nil{t.Fatal(err)}
	if !strings.Contains(out.String(),"exported Maven tree")||!strings.Contains(out.String(),"KEEP     plugins/jedis"){t.Fatal(out.String())}
}
func TestSelectorLocalArchive(t *testing.T){
	dir:=t.TempDir()
	pom:=filepath.Join(dir,"pom.xml")
	target:=filepath.Join(dir,"target")
	if err:=os.Mkdir(target,0755);err!=nil{t.Fatal(err)}
	jar:=selectorWrite(t,target,"app.jar",nil)
	selectorWrite(t,target,"app-sources.jar",nil)
	selectorWrite(t,target,"original-app.jar",nil)
	if got,err:=selectorLocalArchive(pom);err!=nil||got!=jar{t.Fatal(got,err)}
	selectorWrite(t,target,"another.war",nil)
	if _,err:=selectorLocalArchive(pom);err==nil{t.Fatal("ambiguous target accepted")}
}
