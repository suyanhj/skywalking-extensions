// SPDX-License-Identifier: Apache-2.0
package main

import (
	"encoding/xml"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

type entry struct{
	method methodInfo
	tags map[string]string
	operation string
}
type selection struct{
	class classInfo
	methods map[string]entry
	custom,spring bool
}
type plan struct{
	custom,spring map[string]*selection
	warnings []string
	methods int
}
func sortedKeys[V any](m map[string]V)[]string{
	keys:=make([]string,0,len(m));for k:=range m{keys=append(keys,k)};sort.Strings(keys);return keys
}
func buildPlan(c config,classes map[string]classInfo)(plan,error){
	p:=plan{custom:map[string]*selection{},spring:map[string]*selection{}}
	if !c.enabled{return p,nil}
	selected:=map[string]*selection{}
	names:=sortedKeys(classes)
	for i,r:=range c.rules{
		in,e:=patterns(r.methods);if e!=nil{return p,e}
		ex,e:=patterns(r.excludeMethods);if e!=nil{return p,e}
		unmatched:=map[string]bool{}
		for _,s:=range r.methods{unmatched[s]=true}
		precise:=len(in)>0||len(ex)>0||len(r.tags)>0||r.operation!=""
		if r.mode==spring&&precise{return p,fmt.Errorf("Spring Annotation cannot express method-level rules")}
		matches:=0
		for _,name:=range names{
			cl:=classes[name]
			if cl.excluded()||!packageMatches(r.packages,name)||!classMatches(r.classes,name)||
				(len(r.excludePackages)>0&&packageMatches(r.excludePackages,name))||
				(len(r.excludeClasses)>0&&classMatches(r.excludeClasses,name)){continue}
			for _,m:=range cl.methods{
				if !m.eligible(){continue}
				included:=len(in)==0
				for _,pattern:=range in{if pattern.matches(m){included=true;delete(unmatched,pattern.source)}}
				if !included||anyMethod(ex,m){continue}
				s:=selected[name]
				if s==nil{s=&selection{class:cl,methods:map[string]entry{}};selected[name]=s}
				s.custom=s.custom||r.mode==custom||precise
				s.spring=s.spring||r.mode==spring
				if len(r.tags)>0{if e:=validateTags(c.capture,r.tags,m);e!=nil{return p,e}}
				sig:=m.signature()
				old:=s.methods[sig]
				tags:=map[string]string{}
				for k,v:=range old.tags{tags[k]=v}
				for k,v:=range r.tags{
					if prev,ok:=tags[k];ok&&prev!=v{return p,fmt.Errorf("conflicting tag for %s#%s",name,sig)}
					tags[k]=v
				}
				operation:=old.operation
				if r.operation!=""{
					if operation!=""&&operation!=r.operation{return p,fmt.Errorf("conflicting operation_name for %s#%s",name,sig)}
					operation=r.operation
				}
				s.methods[sig]=entry{method:m,tags:tags,operation:operation}
				matches++
			}
		}
		if matches==0{return p,fmt.Errorf("rule %d matched no eligible methods: classes=%v packages=%v methods=%v",i+1,r.classes,r.packages,r.methods)}
		for _,pattern:=range r.methods{
			if unmatched[pattern]{p.warnings=append(p.warnings,fmt.Sprintf("Rule %d: no eligible method matched '%s' in classes=%v, packages=%v",i+1,pattern,r.classes,r.packages));delete(unmatched,pattern)}
		}
		if (len(r.tags)>0||r.operation!="")&&matches!=1{return p,fmt.Errorf("Tags/operation_name require exactly one matched method; specify its signature")}
	}
	if len(selected)==0{return p,fmt.Errorf("enabled configuration has no matching rules")}
	for _,name:=range sortedKeys(selected){
		s:=selected[name]
		compatible:=s.class.spring()
		for _,m:=range s.class.methods{
			_,included:=s.methods[m.signature()]
			if m.springPublic()!=included{compatible=false;break}
		}
		if s.spring&&(s.custom||!compatible){return p,fmt.Errorf("Spring Annotation cannot safely cover %s",name)}
		if compatible&&!s.custom{p.spring[name]=s}else{p.custom[name]=s}
		p.methods+=len(s.methods)
	}
	if len(selected)>c.maxClasses||p.methods>c.maxMethods{return p,fmt.Errorf("rule count exceeds max_classes/max_methods; narrow the selection")}
	return p,nil
}

var tagKey=regexp.MustCompile("^[A-Za-z][A-Za-z0-9_.-]{0,63}$")
var sensitiveKey=regexp.MustCompile("pass|secret|token|auth|cookie|phone|email|mobile|card|identity|credential|user.?id|address|session|otp")
var argumentTag=regexp.MustCompile("^arg\\[(0|[1-9][0-9]*)\\]$")
func scalarTag(t string)bool{
	if len(t)==1{return strings.Contains("ZBCSIJFD",t)}
	switch javaType(t){
	case "java.lang.Boolean","java.lang.Byte","java.lang.Character","java.lang.Short","java.lang.Integer",
		"java.lang.Long","java.lang.Float","java.lang.Double","java.lang.String":return true
	}
	return false
}
func validateTags(capture bool,tags map[string]string,m methodInfo)error{
	if !capture{return fmt.Errorf("Tags require explicit capture_values: true")}
	for _,k:=range sortedKeys(tags){
		expr:=tags[k]
		if !tagKey.MatchString(k)||sensitiveKey.MatchString(strings.ToLower(k)){return fmt.Errorf("sensitive or invalid tag key: %s",k)}
		t:=m.result
		if expr!="returnedObj"{
			match:=argumentTag.FindStringSubmatch(expr);if match==nil{return fmt.Errorf("only direct arg[n] or returnedObj is allowed")}
			i,e:=strconv.Atoi(match[1]);if e!=nil||i>=len(m.args){return fmt.Errorf("tag argument index out of range")}
			t=m.args[i]
		}
		if !scalarTag(t){return fmt.Errorf("tag must reference a primitive, boxed primitive or String: %s",k)}
	}
	return nil
}
func report(w io.Writer,p plan,scanned int){
	fmt.Fprintf(w,"Scanned %d classes; Spring Annotation: %d classes; Customize Enhance: %d classes; selected methods: %d\n",scanned,len(p.spring),len(p.custom),p.methods)
	for _,backend:=range []struct{name string;classes map[string]*selection}{{spring,p.spring},{custom,p.custom}}{
		for _,name:=range sortedKeys(backend.classes){
			for _,sig:=range sortedKeys(backend.classes[name].methods){fmt.Fprintf(w,"%s %s#%s\n",backend.name,name,sig)}
		}
	}
}
type xmlConfig struct{
	XMLName xml.Name `xml:"enhanced"`
	Classes []xmlClass `xml:"class"`
}
type xmlClass struct{
	Name string `xml:"class_name,attr"`
	Methods []xmlMethod `xml:"method"`
}
type xmlMethod struct{
	Signature string `xml:"method,attr"`
	Static bool `xml:"static,attr"`
	Operation string `xml:"operation_name,attr,omitempty"`
	Tags []xmlTag `xml:"tag"`
}
type xmlTag struct{
	Key string `xml:"key,attr"`
	Value string `xml:",chardata"`
}
func javaQuote(s string)string{
	return "\\Q"+strings.ReplaceAll(s,"\\E","\\E\\\\E\\Q")+"\\E"
}
func escapeProperty(s string)string{return strings.ReplaceAll(s,"\\","\\\\")}
func writePlan(p plan,out string)error{
	if e:=os.MkdirAll(out,0755);e!=nil{return e}
	var config xmlConfig
	for _,name:=range sortedKeys(p.custom){
		cl:=xmlClass{Name:name}
		for _,sig:=range sortedKeys(p.custom[name].methods){
			e:=p.custom[name].methods[sig]
			m:=xmlMethod{Signature:sig,Static:e.method.static(),Operation:e.operation}
			for _,k:=range sortedKeys(e.tags){m.Tags=append(m.Tags,xmlTag{Key:k,Value:e.tags[k]})}
			cl.Methods=append(cl.Methods,m)
		}
		config.Classes=append(config.Classes,cl)
	}
	data,e:=xml.MarshalIndent(config,"","  ");if e!=nil{return e}
	var props,plugins strings.Builder
	if len(p.spring)>0{
		var parts []string
		for _,name:=range sortedKeys(p.spring){parts=append(parts,javaQuote(name))}
		props.WriteString("plugin.springannotation.classname_match_regex="+escapeProperty("^(?:"+strings.Join(parts,"|")+")$")+"\n")
		plugins.WriteString("apm-spring-annotation-plugin\n")
	}
	if len(p.custom)>0{
		props.WriteString("plugin.customize.enhance_file="+escapeProperty(filepath.Join(out,"customize_enhance.xml"))+"\n")
		plugins.WriteString("apm-customize-enhance-plugin\n")
	}
	for _,f:=range []struct{name,content string}{
		{"customize_enhance.xml",xml.Header+string(data)+"\n"},
		{"agent.properties",props.String()},
		{"plugins.list",plugins.String()},
	}{if e:=atomicWrite(filepath.Join(out,f.name),f.content);e!=nil{return e}}
	return nil
}
func atomicWrite(path,content string)error{
	f,e:=os.CreateTemp(filepath.Dir(path),".enhance-*.tmp");if e!=nil{return e}
	defer os.Remove(f.Name())
	_,e=f.WriteString(content)
	closeErr:=f.Close()
	if e!=nil{return e};if closeErr!=nil{return closeErr}
	return os.Rename(f.Name(),path)
}
