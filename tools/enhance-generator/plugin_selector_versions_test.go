// SPDX-License-Identifier: Apache-2.0
package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestSelectorResolvedVersionPruning(t *testing.T) {
	agent:=selectorFixture(t)
	for _,name:=range []string{"apm-mysql-5.x-plugin-9.6.0.jar","apm-mysql-6.x-plugin-9.6.0.jar","apm-okhttp-3.x-plugin-9.6.0.jar","jedis-4.x-plugin-9.6.0.jar","apm-lettuce-5.x-6.4.x-plugin-9.6.0.jar","apm-lettuce-6.5.x-plugin-9.6.0.jar","apm-springmvc-annotation-5.x-plugin-9.6.0.jar","apm-springmvc-annotation-4.x-plugin-9.6.0.jar","apm-mysql-5.x-plugin-9.7.0.jar"}{
		if err:=os.WriteFile(filepath.Join(agent,"plugins",name),nil,0644);err!=nil{t.Fatal(err)}
	}
	optional:="apm-springmvc-annotation-6.x-plugin-9.6.0.jar"
	if err:=os.WriteFile(filepath.Join(agent,"optional-plugins",optional),nil,0644);err!=nil{t.Fatal(err)}
	tree:=selectorWrite(t,t.TempDir(),"tree.txt",[]byte("example:app:jar:1.0\n+- com.mysql:mysql-connector-j:jar:8.0.33:runtime\n+- com.squareup.okhttp3:okhttp:jar:4.7.2:compile\n+- redis.clients:jedis:jar:3.9.0:compile\n+- io.lettuce:lettuce-core:jar:6.7.1.RELEASE:compile\n\\- org.springframework:spring-webmvc:jar:6.0.2:compile\n"))
	e:=selectorEvidence{hits:map[string]map[string]bool{}}
	if err:=e.tree(tree);err!=nil{t.Fatal(err)}
	check:=func(keep []string,want map[string]string){
		t.Helper()
		plugins,err:=selectPlugins(agent,e,keep);if err!=nil{t.Fatal(err)}
		got:=map[string]string{}
		for _,p:=range plugins{got[p.name]=p.action}
		for name,action:=range want{if got[name]!=action{t.Errorf("%s: got %s want %s",name,got[name],action)}}
	}
	check(nil,map[string]string{
		"apm-mysql-5.x-plugin-9.6.0.jar":"OMIT","apm-mysql-6.x-plugin-9.6.0.jar":"OMIT","apm-mysql-8.x-plugin-9.6.0.jar":"KEEP",
		"apm-mysql-commons-9.6.0.jar":"KEEP","apm-mysql-5.x-plugin-9.7.0.jar":"KEEP",
		"apm-okhttp-3.x-plugin-9.6.0.jar":"OMIT","apm-okhttp-4.x-plugin-9.6.0.jar":"KEEP",
		"jedis-4.x-plugin-9.6.0.jar":"OMIT","jedis-2.x-3.x-plugin-9.6.0.jar":"KEEP",
		"apm-lettuce-5.x-6.4.x-plugin-9.6.0.jar":"OMIT","apm-lettuce-6.5.x-plugin-9.6.0.jar":"KEEP",
		"apm-springmvc-annotation-5.x-plugin-9.6.0.jar":"KEEP",optional:"OPTIONAL",
	})
	check([]string{"*mysql-5.x-plugin-9.6.0.jar",optional},map[string]string{
		"apm-mysql-5.x-plugin-9.6.0.jar":"KEEP","apm-mysql-6.x-plugin-9.6.0.jar":"OMIT",
		"apm-springmvc-annotation-5.x-plugin-9.6.0.jar":"OMIT",optional:"KEEP",
	})
	e.resolvedVersion("redis.clients","jedis","4.4.6")
	check(nil,map[string]string{"jedis-4.x-plugin-9.6.0.jar":"KEEP","jedis-2.x-3.x-plugin-9.6.0.jar":"KEEP"})
	e.resolvedVersion("com.squareup.okhttp3","okhttp","5.0.0")
	check(nil,map[string]string{"apm-okhttp-3.x-plugin-9.6.0.jar":"KEEP","apm-okhttp-4.x-plugin-9.6.0.jar":"KEEP"})
}
func TestSelectorVersionBoundaries(t *testing.T) {
	for _,tt:=range []struct{family,version,want string}{
		{"Tomcat","9.0.71","tomcat-7.x-8.x-plugin"},
		{"Tomcat","10.0.22","tomcat-10x-plugin"},
		{"Tomcat","11.0.0",""},
		{"Lettuce","6.4.2.RELEASE","lettuce-5.x-6.4.x-plugin"},
		{"Lettuce","6.5.0.RELEASE","lettuce-6.5.x-plugin"},
		{"Lettuce","6.8.0",""},
		{"MySQL","8.0.33-SNAPSHOT",""},
		{"MySQL","8.4.0","mysql-8.x-plugin"},
		{"Spring MVC","6.0.2","springmvc-annotation-6.x-plugin"},
	}{
		if got:=selectorVariant(tt.family,tt.version);got!=tt.want{t.Errorf("%s %s: %s",tt.family,tt.version,got)}
	}
	if got:=selectorKnownVariant(selectorPlugin{name:"apm-okhttp-4.x-plugin-9.7.0.jar",family:"OkHttp"});strings.TrimSpace(got)!=""{t.Fatal(got)}
}
