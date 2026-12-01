// SPDX-License-Identifier: Apache-2.0
package main

import (
	"archive/zip"
	"bytes"
	"encoding/binary"
	"encoding/xml"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func mustMethod(t *testing.T,name,desc string,access uint16)methodInfo{
	t.Helper()
	args,result,e:=parseDescriptor(desc);if e!=nil{t.Fatal(e)}
	return methodInfo{name:name,args:args,result:result,access:access}
}
func testClasses(t *testing.T)map[string]classInfo{
	name:="example.UserService"
	return map[string]classInfo{name:{name:name,annotations:[]string{"Lorg/springframework/stereotype/Service;"},methods:[]methodInfo{
		mustMethod(t,"query","(I)I",accPublic),
		mustMethod(t,"query","(Ljava/lang/Long;)I",accPublic),
		mustMethod(t,"format","(Ljava/lang/String;)Ljava/lang/String;",accPublic),
	}}}
}
func makePlan(t *testing.T,source string,classes map[string]classInfo)(plan,error){
	t.Helper()
	c,e:=decodeConfig(strings.NewReader("enabled: true\n"+source));if e!=nil{return plan{},e}
	return buildPlan(c,classes)
}
func TestRulesAndNativeSignatures(t *testing.T){
	classes:=testClasses(t)
	p,e:=makePlan(t,"rules:\n  - classes: example.UserService\n",classes)
	if e!=nil||len(p.spring)!=0||len(p.custom)!=1||p.methods!=3{t.Fatalf("default customize plan: %+v %v",p,e)}
	for _,mode:=range []string{"auto","spring-annotation"}{
		p,e=makePlan(t,"mode: "+mode+"\nrules:\n  - classes: example.UserService\n",classes)
		if e!=nil||len(p.spring)!=1||len(p.custom)!=0||p.methods!=3{t.Fatalf("%s plan: %+v %v",mode,p,e)}
	}
	p,e=makePlan(t,"rules:\n  - classes: example.UserService\n    mode: spring-annotation\n",classes)
	if e!=nil||len(p.spring)!=1||len(p.custom)!=0{t.Fatalf("rule override: %+v %v",p,e)}
	p,e=makePlan(t,"rules:\n  - classes: example.UserService\n    methods: [query, 'query(int)', missing, 'query(string)']\n",classes)
	if e!=nil||p.methods!=2||len(p.custom)!=1||len(p.warnings)!=2{t.Fatalf("partial plan: %+v %v",p,e)}
	if _,ok:=p.custom["example.UserService"].methods["query(java.lang.Long)"];!ok{t.Fatal("boxed overload missing")}
	p,e=makePlan(t,"rules:\n  - classes: example.UserService\n    methods: [query, format]\n    exclude: {methods: [format, absent]}\n",classes)
	if e!=nil||p.methods!=2||len(p.warnings)!=0{t.Fatalf("exclusion: %+v %v",p,e)}
	p,e=makePlan(t,"rules:\n  - classes: example.UserService\n  - classes: example.UserService\n    methods: 'query(int)'\n",classes)
	if e!=nil||p.methods!=3||len(p.spring)!=0||len(p.custom)!=1{t.Fatalf("union: %+v %v",p,e)}
	for _,source:=range []string{
		"rules:\n  - classes: example.UserService\n    methods: missing\n",
		"rules:\n  - classes: example.UserService\n    methods: [query, 'query(int,)']\n",
		"rules:\n  - classes: example.UserService\n    mode: spring-annotation\n    methods: query\n",
		"max_methods: 1\nrules:\n  - classes: example.UserService\n",
	}{
		if _,e=makePlan(t,source,classes);e==nil{t.Fatalf("accepted %s",source)}
	}
}
func TestGenericVarargsAndDescriptors(t *testing.T){
	m:=mustMethod(t,"describe","(Ljava/util/Map;[Ljava/lang/String;[[I)Z",accPublic)
	if m.signature()!="describe(java.util.Map,[Ljava.lang.String;,[[I)"{t.Fatal(m.signature())}
	for _,v:=range []string{"describe","describe(Map<String, List<Long>>, string[], int[]...)","describe(java.util.Map,[Ljava.lang.String;,[[I)"}{
		p,e:=parsePattern(v);if e!=nil||!p.matches(m){t.Fatalf("%s: %v",v,e)}
	}
	for _,v:=range []string{"describe(Map<String,>,string[],int[][])","describe(Map<,String>)","describe(List<>)","describe(List<String)","describe(int...,long)","describe(...)","describe(int,)","describe)"}{
		if _,e:=parsePattern(v);e==nil{t.Fatalf("accepted invalid signature %s",v)}
	}
	if typeMatches("Integer","I")||typeMatches("int","Ljava/lang/Integer;"){t.Fatal("primitive and boxed confused")}
	if _,_,e:=parseDescriptor("([V)V");e==nil{t.Fatal("accepted void array")}
}
func TestTagsAndGeneratedXML(t *testing.T){
	classes:=testClasses(t)
	source:="capture_values: true\nrules:\n  - classes: example.UserService\n    methods: 'format(string)'\n    operation_name: Demo/format\n    tags: {label: 'arg[0]', result: returnedObj}\n"
	p,e:=makePlan(t,source,classes);if e!=nil{t.Fatal(e)}
	out:=t.TempDir();if e=writePlan(p,out);e!=nil{t.Fatal(e)}
	data,e:=os.ReadFile(filepath.Join(out,"customize_enhance.xml"));if e!=nil{t.Fatal(e)}
	var x xmlConfig
	if e=xml.Unmarshal(data,&x);e!=nil{t.Fatal(e)}
	if len(x.Classes)!=1||len(x.Classes[0].Methods)!=1{t.Fatalf("%+v",x)}
	m:=x.Classes[0].Methods[0]
	if m.Signature!="format(java.lang.String)"||m.Static||m.Operation!="Demo/format"||len(m.Tags)!=2||m.Tags[0].Value!="arg[0]"||m.Tags[1].Value!="returnedObj"{t.Fatalf("%+v",m)}
	for _,bad:=range []string{
		strings.Replace(source,"capture_values: true","capture_values: false",1),
		strings.Replace(source,"label:","password:",1),
		strings.Replace(source,"arg[0]","arg[00]",1),
		strings.Replace(source,"arg[0]","arg[1]",1),
		strings.Replace(source,"arg[0]","arg[0].getBytes()",1),
	}{
		if _,e=makePlan(t,bad,classes);e==nil{t.Fatalf("accepted %s",bad)}
	}
	if e=validateTags(true,map[string]string{"count":"arg[0]"},mustMethod(t,"query","(Ljava/lang/Long;)I",accPublic));e!=nil{t.Fatal(e)}
	if e=validateTags(true,map[string]string{"value":"arg[0]"},mustMethod(t,"query","([I)V",accPublic));e==nil{t.Fatal("accepted array tag")}
	p,e=makePlan(t,"mode: spring-annotation\nrules:\n  - classes: example.UserService\n",classes);if e!=nil{t.Fatal(e)}
	if e=writePlan(p,out);e!=nil{t.Fatal(e)}
	props,e:=os.ReadFile(filepath.Join(out,"agent.properties"));if e!=nil{t.Fatal(e)}
	if string(props)!="plugin.springannotation.classname_match_regex=^(?:\\\\Qexample.UserService\\\\E)$\n"{t.Fatalf("properties: %s",props)}
}
func TestYAMLValidation(t *testing.T){
	for _,source:=range []string{
		"enabled: true\nenabled: false\n",
		"enabled: 'true'\n",
		"enabled: true\nunknown: 1\n",
		"enabled: true\nrules: &r []\n---\nenabled: false\n",
		"enabled: true\nrules: &r [{classes: example.UserService}]\nmode: *r\n",
	}{
		if _,e:=decodeConfig(strings.NewReader(source));e==nil{t.Fatalf("accepted %s",source)}
	}
}

// Small metadata fixture; the actual executable class files are tested by the
// existing Java Demo/Agent CI. No javac is needed for these unit tests.
func classFixture(name string)[]byte{
	var b bytes.Buffer
	u1:=func(v byte){b.WriteByte(v)}
	u2:=func(v uint16){binary.Write(&b,binary.BigEndian,v)}
	u4:=func(v uint32){binary.Write(&b,binary.BigEndian,v)}
	utf:=func(v string){u1(1);u2(uint16(len(v)));b.WriteString(v)}
	u4(0xcafebabe);u2(0);u2(65);u2(10)
	utf(name);u1(7);u2(1)
	utf("java/lang/Object");u1(7);u2(3)
	utf("query");utf("(I)I");utf("RuntimeVisibleAnnotations")
	utf("Lorg/springframework/stereotype/Service;")
	utf("Lorg/springframework/context/event/EventListener;")
	u2(accPublic);u2(2);u2(4);u2(0);u2(0);u2(1)
	u2(accPublic);u2(5);u2(6);u2(1)
	u2(7);u4(6);u2(1);u2(9);u2(0)
	u2(1);u2(7);u4(6);u2(1);u2(8);u2(0)
	return b.Bytes()
}
func zipFixture(t *testing.T,files map[string][]byte)[]byte{
	t.Helper()
	var b bytes.Buffer;w:=zip.NewWriter(&b)
	for name,data:=range files{f,e:=w.Create(name);if e!=nil{t.Fatal(e)};if _,e=f.Write(data);e!=nil{t.Fatal(e)}}
	if e:=w.Close();e!=nil{t.Fatal(e)};return b.Bytes()
}
func TestScanAndCLI(t *testing.T){
	data:=classFixture("example/UserService")
	c,e:=readClass(data);if e!=nil||!c.spring()||len(c.methods)!=1||!c.methods[0].eligible(){t.Fatalf("%+v %v",c,e)}
	if c.methods[0].signature()!="query(int.class)"||len(c.methods[0].annotations)!=1{t.Fatalf("%+v",c.methods[0])}
	if _,e=readClass(data[:len(data)-1]);e==nil{t.Fatal("truncated class accepted")}
	root:=t.TempDir()
	jar:=filepath.Join(root,"app.jar")
	dep:=zipFixture(t,map[string][]byte{"example/Helper.class":classFixture("example/Helper")})
	fat:=zipFixture(t,map[string][]byte{"BOOT-INF/classes/example/UserService.class":data,"BOOT-INF/lib/helper.jar":dep})
	if e=os.WriteFile(jar,fat,0600);e!=nil{t.Fatal(e)}
	for _,dependencies:=range []bool{false,true}{
		classes,e:=scan([]string{jar},dependencies);if e!=nil{t.Fatal(e)}
		want:=1;if dependencies{want=2};if len(classes)!=want{t.Fatalf("%d classes",len(classes))}
	}
	if _,e=scan([]string{jar,jar},false);e==nil{t.Fatal("duplicate class accepted")}
	rules:=filepath.Join(root,"enhance.yml");if e=os.WriteFile(rules,[]byte("enabled: true\nrules:\n  - classes: example.UserService\n"),0600);e!=nil{t.Fatal(e)}
	dest:=filepath.Join(root,"output")
	var out,stderr bytes.Buffer
	args:=[]string{"--jar",jar,"--config",rules,"--output",dest}
	if e=run(append(args,"--dry-run"),&out,&stderr);e!=nil{t.Fatal(e)}
	if !strings.Contains(out.String(),"customize-enhance example.UserService#query(int.class)"){t.Fatal(out.String())}
	if _,e=os.Stat(dest);!os.IsNotExist(e){t.Fatal("dry run wrote files")}
	if e=run(args,&out,&stderr);e!=nil{t.Fatal(e)}
	plugins,e:=os.ReadFile(filepath.Join(dest,"plugins.list"));if e!=nil||string(plugins)!="apm-customize-enhance-plugin\n"{t.Fatalf("%s %v",plugins,e)}
}
