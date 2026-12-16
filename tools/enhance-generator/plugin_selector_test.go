// SPDX-License-Identifier: Apache-2.0
package main

import (
	"archive/zip"
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func selectorFixture(t *testing.T) string {
	t.Helper()
	dir:=t.TempDir()
	for _,d:=range []string{"plugins","optional-plugins","bootstrap-plugins","activations"} {
		if err:=os.Mkdir(filepath.Join(dir,d),0755);err!=nil{t.Fatal(err)}
	}
	for _,p:=range []string{"skywalking-agent.jar","plugins/apm-mysql-8.x-plugin-9.6.0.jar","plugins/apm-mysql-commons-9.6.0.jar","plugins/jedis-2.x-3.x-plugin-9.6.0.jar","plugins/apm-okhttp-4.x-plugin-9.6.0.jar","plugins/spring-event-plugin-9.6.0.jar","plugins/unknown-plugin.jar","optional-plugins/apm-mybatis-3.x-plugin-9.6.0.jar","bootstrap-plugins/apm-jdk-threadpool-plugin-9.6.0.jar","activations/apm-toolkit-trace-activation.jar"} {
		if err:=os.WriteFile(filepath.Join(dir,p),[]byte(p),0644);err!=nil{t.Fatal(err)}
	}
	return dir
}

func selectorZip(t *testing.T, entries map[string][]byte) []byte {
	t.Helper()
	var b bytes.Buffer
	z:=zip.NewWriter(&b)
	for name,data:=range entries {
		w,err:=z.Create(name);if err!=nil{t.Fatal(err)}
		if _,err=w.Write(data);err!=nil{t.Fatal(err)}
	}
	if err:=z.Close();err!=nil{t.Fatal(err)}
	return b.Bytes()
}
func selectorWrite(t *testing.T,dir,name string,b []byte)string{
	t.Helper()
	p:=filepath.Join(dir,name)
	if err:=os.WriteFile(p,b,0644);err!=nil{t.Fatal(err)}
	return p
}
func TestSelectorFatJarAndPOM(t *testing.T) {
	agent:=selectorFixture(t)
	input:=t.TempDir()
	nested:=selectorZip(t,map[string][]byte{"com/mysql/cj/Driver.class":nil,"org/apache/ibatis/session/SqlSession.class":nil})
	jar:=selectorWrite(t,input,"app.jar",selectorZip(t,map[string][]byte{"BOOT-INF/lib/renamed.jar":nested}))
	pom:=selectorWrite(t,input,"pom.xml",[]byte("<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><dependencyManagement><dependencies><dependency><artifactId>jedis</artifactId></dependency></dependencies></dependencyManagement><dependencies><dependency><groupId>com.squareup.okhttp3</groupId><artifactId>okhttp</artifactId><version>4.7.2</version></dependency><dependency><artifactId>jedis</artifactId><scope>test</scope></dependency></dependencies></project>"))
	output:=filepath.Join(agent,"plugins-lite")
	args:=[]string{"plugins","--agent",agent,"--no-maven","--jar",jar,"--pom",pom,"--keep","*jdk-threadpool*","--output",output}
	var report, warnings bytes.Buffer
	if err:=run(append(append([]string{},args...),"--dry-run"),&report,&warnings);err!=nil{t.Fatal(err)}
	if _,err:=os.Stat(output);!os.IsNotExist(err){t.Fatal("dry-run wrote output")}
	for _,want:=range []string{"OMIT     plugins/jedis","KEEP     plugins/apm-mysql-8","KEEP     plugins/apm-okhttp","OPTIONAL optional-plugins/apm-mybatis","POM: com.squareup.okhttp3:okhttp:4.7.2"}{
		if !strings.Contains(report.String(),want){t.Fatalf("missing %s in %s",want,report.String())}
	}
	report.Reset()
	if err:=run(args,&report,&warnings);err!=nil{t.Fatal(err)}
	for _,p:=range []string{"apm-mysql-8.x-plugin-9.6.0.jar","apm-mysql-commons-9.6.0.jar","apm-okhttp-4.x-plugin-9.6.0.jar","spring-event-plugin-9.6.0.jar","unknown-plugin.jar","apm-jdk-threadpool-plugin-9.6.0.jar"}{
		if _,err:=os.Stat(filepath.Join(output,p));err!=nil{t.Fatal(err)}
	}
	if _,err:=os.Stat(filepath.Join(output,"jedis-2.x-3.x-plugin-9.6.0.jar"));!os.IsNotExist(err){t.Fatal("unneeded JAR copied")}
	if _,err:=os.Stat(filepath.Join(agent,"plugins","jedis-2.x-3.x-plugin-9.6.0.jar"));err!=nil{t.Fatal("original modified",err)}
	if _,err:=os.Stat(filepath.Join(output,"apm-mybatis-3.x-plugin-9.6.0.jar"));!os.IsNotExist(err){t.Fatal("optional implicitly enabled")}
	if !strings.Contains(report.String(),"SW_MOUNT_FOLDERS=plugins-lite,activations"){t.Fatal(report.String())}
	if err:=run(args,&report,&warnings);err==nil{t.Fatal("existing output accepted")}
}
func TestSelectorIncompleteAndTree(t *testing.T){
	agent:=selectorFixture(t)
	input:=t.TempDir()
	pom:=selectorWrite(t,input,"pom.xml",[]byte("<project><dependencies><dependency><artifactId>jedis</artifactId></dependency></dependencies></project>"))
	var out,errs bytes.Buffer
	args:=[]string{"plugins","--agent",agent,"--no-maven","--pom",pom}
	if err:=run(args,&out,&errs);err!=nil{t.Fatal(err)}
	if !strings.Contains(out.String(),"REVIEW")||!strings.Contains(errs.String(),"transitive"){t.Fatal(out.String(),errs.String())}
	output:=filepath.Join(agent,"lite")
	if err:=run(append(args,"--output",output),&out,&errs);err==nil{t.Fatal("incomplete input allowed output")}
	tree:=selectorWrite(t,input,"tree.txt",[]byte("example:app:jar:1.0\n+- redis.clients:jedis:jar:3.9.0:compile\n\\- com.mysql:mysql-connector-j:jar:8.0.33:test\n"))
	out.Reset()
	if err:=run([]string{"plugins","--agent",agent,"--tree",tree,"--output",output},&out,&errs);err!=nil{t.Fatal(err)}
	if !strings.Contains(out.String(),"KEEP     plugins/jedis")||!strings.Contains(out.String(),"OMIT     plugins/apm-mysql-8"){t.Fatal(out.String())}
	if err:=run([]string{"plugins","--agent",agent,"--tree",tree,"--keep","not-found*"},&out,&errs);err==nil{t.Fatal("unknown keep accepted")}
	if err:=run([]string{"plugins","--agent",agent,"--tree",tree,"--output",filepath.Join(input,"other")},&out,&errs);err==nil{t.Fatal("external output accepted")}
}
func TestSelectorSourceImports(t *testing.T){
	d:=t.TempDir()
	selectorWrite(t,d,"Demo.java",[]byte("import redis.clients.jedis.Jedis;\nimport okhttp3.*;\n"))
	e:=selectorEvidence{hits:map[string]map[string]bool{}}
	if err:=e.source(d);err!=nil{t.Fatal(err)}
	if len(e.hits["Jedis"])==0||len(e.hits["OkHttp"])==0||e.complete{t.Fatalf("%+v",e)}
}


func TestSelectorExternalLibDir(t *testing.T){
	agent:=selectorFixture(t)
	lib:=t.TempDir()
	selectorWrite(t,lib,"renamed-jdbc.jar",selectorZip(t,map[string][]byte{"com/mysql/cj/Driver.class":nil}))
	selectorWrite(t,lib,"redis.jar",selectorZip(t,map[string][]byte{"redis/clients/jedis/Jedis.class":nil}))
	var out,errs bytes.Buffer
	dest:=filepath.Join(agent,"plugins-external")
	if err:=run([]string{"plugins","--agent",agent,"--no-maven","--lib-dir",lib,"--output",dest},&out,&errs);err!=nil{t.Fatal(err,errs.String())}
	for _,want:=range []string{"runtime lib directory fallback","KEEP     plugins/apm-mysql-8","KEEP     plugins/jedis","OMIT     plugins/apm-okhttp","byte reduction:"}{
		if !strings.Contains(out.String(),want){t.Fatal(want,out.String())}
	}
	if _,err:=os.Stat(filepath.Join(dest,"jedis-2.x-3.x-plugin-9.6.0.jar"));err!=nil{t.Fatal(err)}
	if err:=run([]string{"plugins","--agent",agent,"--no-maven","--lib-dir",t.TempDir()},&out,&errs);err==nil{t.Fatal("empty lib directory accepted")}
	selectorWrite(t,lib,"broken.jar",[]byte("bad"))
	if err:=run([]string{"plugins","--agent",agent,"--no-maven","--lib-dir",lib},&out,&errs);err==nil{t.Fatal("broken dependency accepted")}
}
