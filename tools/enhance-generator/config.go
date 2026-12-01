// SPDX-License-Identifier: Apache-2.0
package main

import (
	"fmt"
	"io"
	"os"
	"regexp"
	"strings"

	"gopkg.in/yaml.v3"
)

const (
	auto = "auto"
	spring = "spring-annotation"
	custom = "customize-enhance"
)
type config struct {
	enabled, dependencies, capture bool
	maxClasses,maxMethods int
	rules []rule
}
type rule struct {
	mode,operation string
	packages,classes,methods []string
	excludePackages,excludeClasses,excludeMethods []string
	tags map[string]string
}
func mapping(v any, name string, allowed ...string)(map[string]any,error){
	m,ok:=v.(map[string]any)
	if !ok{return nil,fmt.Errorf("%s: expected YAML mapping",name)}
	if allowed!=nil{
		for k:=range m{
			found:=false;for _,a:=range allowed{if k==a{found=true;break}}
			if !found{return nil,fmt.Errorf("%s: unknown configuration key: %s",name,k)}
		}
	}
	return m,nil
}
func str(v any)(string,error){
	s,ok:=v.(string)
	if !ok||strings.TrimSpace(s)==""{return "",fmt.Errorf("expected nonempty string")}
	return strings.TrimSpace(s),nil
}
func list(v any)[]any{
	if v==nil{return nil}
	if a,ok:=v.([]any);ok{return a}
	return []any{v}
}
func stringList(v any)([]string,error){
	var result []string
	for _,item:=range list(v){s,e:=str(item);if e!=nil{return nil,e};result=append(result,s)}
	return result,nil
}
func stringOption(m map[string]any,k,fallback string)(string,error){
	if v,ok:=m[k];ok{return str(v)};return fallback,nil
}
func boolOption(m map[string]any,k string,fallback bool)(bool,error){
	if v,ok:=m[k];ok{b,ok:=v.(bool);if !ok{return false,fmt.Errorf("%s must be true or false",k)};return b,nil};return fallback,nil
}
func intOption(m map[string]any,k string,fallback int)(int,error){
	if v,ok:=m[k];ok{n,ok:=v.(int);if !ok||n<1||int64(n)>2147483647{return 0,fmt.Errorf("%s must be a positive integer",k)};return n,nil};return fallback,nil
}
func rejectAliases(n *yaml.Node)error{
	if n.Kind==yaml.AliasNode{return fmt.Errorf("YAML aliases are not supported")}
	for _,child:=range n.Content{if e:=rejectAliases(child);e!=nil{return e}}
	return nil
}
func readConfig(path string)(config,error){
	f,e:=os.Open(path);if e!=nil{return config{},e};defer f.Close()
	return decodeConfig(f)
}
func decodeConfig(reader io.Reader)(config,error){
	var c config
	dec:=yaml.NewDecoder(reader)
	var node yaml.Node
	if e:=dec.Decode(&node);e!=nil{return c,e}
	var extra yaml.Node
	if e:=dec.Decode(&extra);e!=io.EOF{return c,fmt.Errorf("expected one YAML document")}
	if e:=rejectAliases(&node);e!=nil{return c,e}
	var raw any
	if e:=node.Decode(&raw);e!=nil{return c,e}
	m,e:=mapping(raw,"config","enabled","mode","include_dependencies","max_classes","max_methods","capture_values","rules");if e!=nil{return c,e}
	if c.enabled,e=boolOption(m,"enabled",false);e!=nil{return c,e}
	if !c.enabled{return c,nil}
	if c.dependencies,e=boolOption(m,"include_dependencies",false);e!=nil{return c,e}
	if c.capture,e=boolOption(m,"capture_values",false);e!=nil{return c,e}
	if c.maxClasses,e=intOption(m,"max_classes",200);e!=nil{return c,e}
	if c.maxMethods,e=intOption(m,"max_methods",1000);e!=nil{return c,e}
	mode,e:=stringOption(m,"mode",custom);if e!=nil{return c,e}
	if !validMode(mode){return c,fmt.Errorf("invalid mode: %s",mode)}
	for i,v:=range list(m["rules"]){
		r,e:=decodeRule(v,mode);if e!=nil{return c,fmt.Errorf("rule %d: %w",i+1,e)}
		c.rules=append(c.rules,r)
	}
	return c,nil
}
func validMode(v string)bool{return v==auto||v==spring||v==custom}
var concretePackage=regexp.MustCompile("^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+$")
var operationPattern=regexp.MustCompile("^[A-Za-z0-9_./:$#-]{1,150}$")
func decodeRule(v any, mode string)(rule,error){
	var r rule
	m,e:=mapping(v,"rule","mode","packages","classes","methods","exclude","tags","operation_name");if e!=nil{return r,e}
	if r.mode,e=stringOption(m,"mode",mode);e!=nil{return r,e}
	if !validMode(r.mode){return r,fmt.Errorf("invalid mode: %s",r.mode)}
	if r.packages,e=stringList(m["packages"]);e!=nil{return r,e}
	if r.classes,e=stringList(m["classes"]);e!=nil{return r,e}
	if r.methods,e=stringList(m["methods"]);e!=nil{return r,e}
	if v,ok:=m["exclude"];ok{
		ex,e:=mapping(v,"exclude","packages","classes","methods");if e!=nil{return r,e}
		if r.excludePackages,e=stringList(ex["packages"]);e!=nil{return r,e}
		if r.excludeClasses,e=stringList(ex["classes"]);e!=nil{return r,e}
		if r.excludeMethods,e=stringList(ex["methods"]);e!=nil{return r,e}
	}
	qualified:=false
	for _,n:=range r.classes{if strings.Contains(n,".")&&!strings.HasPrefix(n,"*")&&!strings.Contains(n,"?"){qualified=true}}
	if len(r.packages)==0&&!qualified{return r,fmt.Errorf("rule requires a package or qualified class")}
	for _,p:=range r.packages{if !concretePackage.MatchString(p){return r,fmt.Errorf("use a concrete package prefix: %s",p)}}
	if v,ok:=m["tags"];ok{
		tags,e:=mapping(v,"tags");if e!=nil{return r,e}
		r.tags=map[string]string{}
		for k,v:=range tags{
			key,e:=str(k);if e!=nil{return r,e}
			value,e:=str(v);if e!=nil{return r,e}
			r.tags[key]=value
		}
	}
	if r.operation,e=stringOption(m,"operation_name","");e!=nil{return r,e}
	if r.operation!=""&&!operationPattern.MatchString(r.operation){return r,fmt.Errorf("operation_name must be static and at most 150 characters")}
	return r,nil
}
