// SPDX-License-Identifier: Apache-2.0
package main

import (
	"fmt"
	"regexp"
	"strings"
	"unicode"
)

var primitiveNames=map[byte]string{'V':"void",'Z':"boolean",'B':"byte",'C':"char",'S':"short",'I':"int",'J':"long",'F':"float",'D':"double"}

func descriptorType(s string, allowVoid bool)(string,string,error){
	i:=0
	for i<len(s)&&s[i]=='['{i++}
	if i>=len(s){return "","",fmt.Errorf("invalid descriptor: %s",s)}
	if s[i]=='L' {
		n:=strings.IndexByte(s[i+1:],';')
		if n<1{return "","",fmt.Errorf("invalid descriptor: %s",s)}
		end:=i+n+2;return s[:end],s[end:],nil
	}
	if _,ok:=primitiveNames[s[i]];!ok||(s[i]=='V'&&(!allowVoid||i!=0)){return "","",fmt.Errorf("invalid descriptor: %s",s)}
	return s[:i+1],s[i+1:],nil
}
func parseDescriptor(s string)([]string,string,error){
	if !strings.HasPrefix(s,"("){return nil,"",fmt.Errorf("invalid method descriptor: %s",s)}
	s=s[1:];var args []string
	for len(s)>0&&s[0]!=')'{
		t,rest,e:=descriptorType(s,false);if e!=nil{return nil,"",e}
		args=append(args,t);s=rest
	}
	if len(s)==0{return nil,"",fmt.Errorf("missing return descriptor")}
	t,rest,e:=descriptorType(s[1:],true)
	if e!=nil||rest!=""{return nil,"",fmt.Errorf("invalid return descriptor: %s",s)}
	return args,t,nil
}
func javaType(t string)string{
	if t[0]=='['{return javaType(t[1:])+"[]"}
	if t[0]=='L'{return strings.ReplaceAll(t[1:len(t)-1],"/",".")}
	return primitiveNames[t[0]]
}
func officialType(t string)string{
	if t[0]=='['{return strings.ReplaceAll(t,"/",".")}
	if t[0]=='L'{return javaType(t)}
	return javaType(t)+".class"
}
func typeMatches(pattern,t string)bool{
	if pattern=="string"{pattern="java.lang.String"}
	pattern=strings.TrimSuffix(pattern,".class")
	if pattern==javaType(t)||pattern==officialType(t){return true}
	if t[0]=='['{return strings.HasSuffix(pattern,"[]")&&typeMatches(strings.TrimSuffix(pattern,"[]"),t[1:])}
	name:=javaType(t)
	return t[0]=='L'&&!strings.Contains(pattern,".")&&name[strings.LastIndex(name,".")+1:]==pattern
}

type methodPattern struct{
	source,name string
	types []string // nil = all overloads; empty non-nil = no args
}
func glob(pattern,value string)bool{
	var b strings.Builder;b.WriteString("^")
	for _,ch:=range pattern{
		switch ch{case '*':b.WriteString(".*");case '?':b.WriteByte('.');default:b.WriteString(regexp.QuoteMeta(string(ch)))}
	}
	b.WriteString("$")
	matched,_:=regexp.MatchString(b.String(),value);return matched
}
func (p methodPattern) matches(m methodInfo)bool{
	if !glob(p.name,m.name){return false}
	if p.types==nil{return true}
	if len(p.types)!=len(m.args){return false}
	for i,t:=range p.types{if !typeMatches(t,m.args[i]){return false}}
	return true
}
var spacedArray=regexp.MustCompile("\\s*\\[\\s*\\]")
func parsePattern(source string)(methodPattern,error){
	bad:=fmt.Errorf("invalid method signature: %s",source)
	p:=methodPattern{source:source,name:source}
	open,close:=strings.IndexByte(source,'('),strings.IndexByte(source,')')
	if open<0{
		if close<0&&!strings.Contains(source,","){return p,nil};return p,bad
	}
	if open==0||close!=len(source)-1||strings.Contains(source[open+1:],"("){return p,bad}
	p.name=strings.TrimSpace(source[:open])
	if p.name==""||strings.Contains(p.name,","){return p,bad}
	p.types=[]string{}
	inner:=strings.TrimSpace(source[open+1:close])
	if inner==""{return p,nil}
	var typ strings.Builder
	normalize:=func(last bool)error{
		t:=spacedArray.ReplaceAllString(strings.TrimSpace(typ.String()),"[]")
		if strings.HasSuffix(t,"..."){
			if !last{return bad};t=strings.TrimSpace(strings.TrimSuffix(t,"..."));if t==""{return bad};t+="[]"
		}
		if t==""||strings.Contains(t,"...")||strings.ContainsFunc(t,unicode.IsSpace){return bad}
		p.types=append(p.types,t);typ.Reset();return nil
	}
	depth:=0
	var previous rune
	for _,ch:=range inner{
		switch{
		case ch=='<':
			if previous==0||strings.ContainsRune("<,>[]",previous){return p,bad};depth++
		case ch=='>':
			if depth==0||previous=='<'||previous==','{return p,bad};depth--
		case ch==','&&depth==0:
			if e:=normalize(false);e!=nil{return p,e}
		case ch==','&&(previous=='<'||previous==','):return p,bad
		case depth==0:typ.WriteRune(ch)
		}
		if !unicode.IsSpace(ch){previous=ch}
	}
	if depth!=0{return p,bad}
	return p,normalize(true)
}
func patterns(values []string)([]methodPattern,error){
	var result []methodPattern
	for _,v:=range values{p,e:=parsePattern(v);if e!=nil{return nil,e};result=append(result,p)}
	return result,nil
}
func anyMethod(ps []methodPattern,m methodInfo)bool{
	for _,p:=range ps{if p.matches(m){return true}};return false
}
func packageMatches(ps []string,name string)bool{
	if len(ps)==0{return true}
	for _,p:=range ps{if strings.HasPrefix(name,p+"."){return true}};return false
}
func classMatches(ps []string,name string)bool{
	if len(ps)==0{return true}
	for _,p:=range ps{
		n:=name;if !strings.Contains(p,"."){n=name[strings.LastIndex(name,".")+1:]}
		if glob(p,n){return true}
	}
	return false
}
