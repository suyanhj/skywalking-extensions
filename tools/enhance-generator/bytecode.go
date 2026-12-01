// SPDX-License-Identifier: Apache-2.0
package main

import (
	"archive/zip"
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf16"
)

const (
	accPublic = 0x0001
	accStatic = 0x0008
	accBridge = 0x0040
	accNative = 0x0100
	accInterface = 0x0200
	accAbstract = 0x0400
	accSynthetic = 0x1000
	accAnnotation = 0x2000
	accEnum = 0x4000
)

type classInfo struct {
	name string
	access uint16
	annotations []string
	methods []methodInfo
}

type methodInfo struct {
	name string
	access uint16
	annotations []string
	args []string // JVM descriptors, not Java source types
	result string
}

func (m methodInfo) static() bool { return m.access&accStatic != 0 }
func (m methodInfo) springPublic() bool {
	return !m.static() && m.access&accPublic != 0 && !strings.HasPrefix(m.name, "<")
}
func (m methodInfo) signature() string {
	args := make([]string,len(m.args))
	for i,t := range m.args { args[i] = officialType(t) }
	return m.name+"("+strings.Join(args,",")+")"
}

func (c classInfo) spring() bool {
	count := 0
	for _, a := range c.annotations {
		switch a {
		case "Lorg/springframework/stereotype/Service;", "Lorg/springframework/stereotype/Component;",
			"Lorg/springframework/stereotype/Repository;", "Lorg/springframework/context/annotation/Bean;":
			count++
		}
	}
	return count == 1
}
func (c classInfo) excluded() bool {
	if c.access&(accInterface|accAnnotation|accEnum|accSynthetic) != 0 { return true }
	for _,a:=range c.annotations {
		switch a {
		case "Lorg/springframework/web/bind/annotation/RestController;", "Lorg/springframework/stereotype/Controller;",
			"Lorg/springframework/context/annotation/Configuration;":
			return true
		}
	}
	return false
}
func (m methodInfo) eligible() bool {
	if strings.HasPrefix(m.name,"<") || m.access&(accAbstract|accNative|accSynthetic|accBridge)!=0 { return false }
	switch m.name {
	case "toString","equals","hashCode","getClass","clone","finalize","getSkyWalkingDynamicField","setSkyWalkingDynamicField":
		return false
	}
	for _,a:=range m.annotations {
		if strings.HasPrefix(a,"Lorg/springframework/web/bind/annotation/"){return false}
		switch a {
		case "Lorg/apache/skywalking/apm/toolkit/trace/Trace;", "Lorg/springframework/scheduling/annotation/Async;",
			"Lorg/springframework/scheduling/annotation/Scheduled;":
			return false
		}
	}
	return true
}

// A metadata reader for the JVMS class-file format, not an interpreter.
// Unknown attributes (including Code) are skipped by their declared length.
type cursor struct { data []byte; err error }
func (r *cursor) take(n int) []byte {
	if r.err!=nil { return nil }
	if n<0 || n>len(r.data) { r.err=io.ErrUnexpectedEOF; return nil }
	b:=r.data[:n];r.data=r.data[n:];return b
}
func (r *cursor) u1() byte { b:=r.take(1);if b==nil{return 0};return b[0] }
func (r *cursor) u2() uint16 { b:=r.take(2);if b==nil{return 0};return binary.BigEndian.Uint16(b) }
func (r *cursor) u4() uint32 { b:=r.take(4);if b==nil{return 0};return binary.BigEndian.Uint32(b) }
func (r *cursor) fail(s string) { if r.err==nil {r.err=fmt.Errorf("%s",s)} }
func (r *cursor) count() int { return int(r.u2()) }

// Class-file CONSTANT_Utf8 uses modified UTF-8, including surrogate pairs.
func modifiedUTF8(b []byte) (string,error) {
	var units []uint16
	for len(b)>0 {
		x:=b[0]
		switch {
		case x<0x80: units=append(units,uint16(x));b=b[1:]
		case x&0xe0==0xc0 && len(b)>=2 && b[1]&0xc0==0x80:
			units=append(units,uint16(x&31)<<6|uint16(b[1]&63));b=b[2:]
		case x&0xf0==0xe0 && len(b)>=3 && b[1]&0xc0==0x80 && b[2]&0xc0==0x80:
			units=append(units,uint16(x&15)<<12|uint16(b[1]&63)<<6|uint16(b[2]&63));b=b[3:]
		default:return "",fmt.Errorf("invalid modified UTF-8")
		}
	}
	return string(utf16.Decode(units)),nil
}
type constant struct { tag byte; text string; index uint16 }
func cpUTF(r *cursor, cp []constant, i uint16) string {
	if i==0 || int(i)>=len(cp) || cp[i].tag!=1 {r.fail("invalid UTF8 constant index");return ""}
	return cp[i].text
}
func constants(r *cursor) []constant {
	n:=r.count()
	cp:=make([]constant,n)
	for i:=1;i<n && r.err==nil;i++ {
		tag:=r.u1();cp[i].tag=tag
		switch tag {
		case 1:
			s,e:=modifiedUTF8(r.take(r.count()));if e!=nil{r.fail(e.Error())};cp[i].text=s
		case 3,4:r.take(4)
		case 5,6:r.take(8);i++;if i>=n {r.fail("invalid wide constant")}
		case 7,8,16,19,20:cp[i].index=r.u2()
		case 9,10,11,12,17,18:r.take(4)
		case 15:r.take(3)
		default:r.fail(fmt.Sprintf("unsupported constant-pool tag %d",tag))
		}
	}
	return cp
}
func annotation(r *cursor,cp []constant,depth int) string {
	if depth>64 {r.fail("annotation nesting too deep");return ""}
	name:=cpUTF(r,cp,r.u2())
	n:=r.count()
	for i:=0;i<n&&r.err==nil;i++ {r.u2();element(r,cp,depth+1)}
	return name
}
func element(r *cursor,cp []constant,depth int) {
	if depth>64 {r.fail("annotation nesting too deep");return}
	switch r.u1() {
	case 'B','C','D','F','I','J','S','Z','s','c':r.u2()
	case 'e':r.take(4)
	case '@':annotation(r,cp,depth+1)
	case '[':
		n:=r.count();for i:=0;i<n&&r.err==nil;i++ {element(r,cp,depth+1)}
	default:r.fail("invalid annotation element")
	}
}
func attributes(r *cursor,cp []constant,collect bool) []string {
	var names []string
	n:=r.count()
	for i:=0;i<n&&r.err==nil;i++ {
		name:=cpUTF(r,cp,r.u2())
		length:=r.u4()
		if uint64(length)>uint64(len(r.data)) {r.fail("truncated attribute");break}
		data:=r.take(int(length))
		if collect&&(name=="RuntimeVisibleAnnotations"||name=="RuntimeInvisibleAnnotations") {
			a:=cursor{data:data};count:=a.count()
			for j:=0;j<count&&a.err==nil;j++ {names=append(names,annotation(&a,cp,0))}
			if a.err!=nil||len(a.data)!=0 {r.fail("invalid annotation attribute")}
		}
	}
	return names
}
func readClass(data []byte) (classInfo,error) {
	r:=cursor{data:data}
	if r.u4()!=0xcafebabe{return classInfo{},fmt.Errorf("not a Java class")}
	r.take(4) // minor/major, the metadata format is independent of bytecode instructions.
	cp:=constants(&r)
	c:=classInfo{access:r.u2()}
	i:=r.u2()
	if i==0||int(i)>=len(cp)||cp[i].tag!=7{return c,fmt.Errorf("invalid class constant")}
	c.name=strings.ReplaceAll(cpUTF(&r,cp,cp[i].index),"/",".")
	r.u2();r.take(2*r.count()) // super and interfaces
	n:=r.count()
	for j:=0;j<n&&r.err==nil;j++ {r.take(6);attributes(&r,cp,false)}
	n=r.count()
	for j:=0;j<n&&r.err==nil;j++ {
		m:=methodInfo{access:r.u2()}
		m.name=cpUTF(&r,cp,r.u2())
		desc:=cpUTF(&r,cp,r.u2())
		m.annotations=attributes(&r,cp,true)
		var e error
		m.args,m.result,e=parseDescriptor(desc)
		if e!=nil {return c,fmt.Errorf("%s#%s: %w",c.name,m.name,e)}
		c.methods=append(c.methods,m)
	}
	c.annotations=attributes(&r,cp,true)
	if r.err!=nil{return c,r.err}
	if len(r.data)!=0{return c,fmt.Errorf("trailing class data")}
	return c,nil
}
func classEntry(name string) bool {
	return strings.HasSuffix(name,".class") && !strings.HasPrefix(name,"META-INF/") &&
		!strings.HasPrefix(name,"org/springframework/boot/loader/") &&
		!strings.HasSuffix(name,"module-info.class") && !strings.HasSuffix(name,"package-info.class")
}
func scan(inputs []string, dependencies bool) (map[string]classInfo,error) {
	result:=map[string]classInfo{}
	add:=func(data []byte, origin string)error {
		c,e:=readClass(data);if e!=nil{return fmt.Errorf("%s: %w",origin,e)}
		if strings.HasSuffix(c.name,"module-info")||strings.HasSuffix(c.name,"package-info"){return nil}
		if _,exists:=result[c.name];exists{return fmt.Errorf("duplicate class in inputs: %s",c.name)}
		result[c.name]=c;return nil
	}
	var archive func([]*zip.File,string,bool)error
	archive=func(files []*zip.File, origin string,nested bool)error {
		for _,f:=range files {
			name:=f.Name
			dep:=nested&&dependencies&&strings.HasSuffix(name,".jar")&&(strings.HasPrefix(name,"BOOT-INF/lib/")||strings.HasPrefix(name,"WEB-INF/lib/"))
			if !classEntry(name)&&!dep{continue}
			rc,e:=f.Open();if e!=nil{return e}
			data,e:=io.ReadAll(rc);rc.Close();if e!=nil{return e}
			path:=origin+"!/"+name
			if dep {
				z,e:=zip.NewReader(bytes.NewReader(data),int64(len(data)));if e!=nil{return fmt.Errorf("%s: %w",path,e)}
				if e=archive(z.File,path,false);e!=nil{return e}
			} else if e=add(data,path);e!=nil{return e}
		}
		return nil
	}
	for _,input:=range inputs {
		info,e:=os.Stat(input);if e!=nil{return nil,e}
		if info.IsDir() {
			e=filepath.WalkDir(input,func(path string,entry fs.DirEntry,err error)error{
				if err!=nil{return err};if !entry.Type().IsRegular(){return nil}
				rel,err:=filepath.Rel(input,path);if err!=nil{return err}
				if !classEntry(filepath.ToSlash(rel)){return nil}
				data,err:=os.ReadFile(path);if err!=nil{return err};return add(data,path)
			})
		} else {
			z,err:=zip.OpenReader(input);if err!=nil{return nil,err}
			e=archive(z.File,input,true);z.Close()
		}
		if e!=nil{return nil,e}
	}
	return result,nil
}
