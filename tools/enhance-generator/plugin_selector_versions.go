// SPDX-License-Identifier: Apache-2.0
package main

import (
	"regexp"
	"strconv"
	"strings"
)

// Only resolved Maven/Gradle coordinates are used for version pruning. POM property
// expressions and class names alone cannot establish a library version.
func (e *selectorEvidence) resolvedVersion(group, artifact, version string) {
	var family string
	switch group+":"+artifact {
	case "mysql:mysql-connector-java", "com.mysql:mysql-connector-j": family="MySQL"
	case "com.squareup.okhttp:okhttp", "com.squareup.okhttp3:okhttp": family="OkHttp"
	case "redis.clients:jedis": family="Jedis"
	case "io.lettuce:lettuce-core": family="Lettuce"
	case "org.springframework:spring-webmvc": family="Spring MVC"
	case "org.apache.tomcat.embed:tomcat-embed-core", "org.apache.tomcat:tomcat-catalina": family="Tomcat"
	}
	if family=="" {return}
	if e.versions==nil {e.versions=map[string]map[string]bool{}}
	if e.versions[family]==nil {e.versions[family]=map[string]bool{}}
	e.versions[family][version]=true
}

// Official 9.6.0 module POMs, Supported-list.md and scenario support-version.list
// establish these family boundaries. They are selection ranges, not a claim
// that every patch release is tested. Do not infer ranges from arbitrary names.
var selectorVersionPattern=regexp.MustCompile(`^([0-9]+)\.([0-9]+)(?:\.[0-9]+)?(?:\.(?:RELEASE|Final|GA))?$`)

func selectorVariant(family, version string) string {
	m:=selectorVersionPattern.FindStringSubmatch(version)
	if m==nil{return ""}
	major,err:=strconv.Atoi(m[1]);if err!=nil{return ""}
	minor,err:=strconv.Atoi(m[2]);if err!=nil{return ""}
	switch family {
	case "MySQL":
		switch major {case 5,6,8:return "mysql-"+m[1]+".x-plugin"}
	case "OkHttp":
		switch major {case 2,3,4:return "okhttp-"+m[1]+".x-plugin"}
	case "Jedis":
		switch major {case 2,3:return "jedis-2.x-3.x-plugin";case 4:return "jedis-4.x-plugin"}
	case "Lettuce":
		if major==5||(major==6&&minor<=4){return "lettuce-5.x-6.4.x-plugin"}
		if major==6&&minor>=5&&minor<=7{return "lettuce-6.5.x-plugin"}
	case "Spring MVC":
		if major>=3&&major<=6{return "springmvc-annotation-"+m[1]+".x-plugin"}
	case "Tomcat":
		if major>=7&&major<=9{return "tomcat-7.x-8.x-plugin"}
		if major==10{return "tomcat-10x-plugin"}
	}
	return ""
}

var selectorKnownVariants=map[string][]string{
	"MySQL":{"mysql-5.x-plugin","mysql-6.x-plugin","mysql-8.x-plugin"},
	"OkHttp":{"okhttp-2.x-plugin","okhttp-3.x-plugin","okhttp-4.x-plugin"},
	"Jedis":{"jedis-2.x-3.x-plugin","jedis-4.x-plugin"},
	"Lettuce":{"lettuce-5.x-6.4.x-plugin","lettuce-6.5.x-plugin"},
	"Spring MVC":{"springmvc-annotation-3.x-plugin","springmvc-annotation-4.x-plugin","springmvc-annotation-5.x-plugin","springmvc-annotation-6.x-plugin"},
	"Tomcat":{"tomcat-7.x-8.x-plugin","tomcat-10x-plugin"},
}

func selectorKnownVariant(p selectorPlugin) string {
	stem:=strings.TrimPrefix(strings.ToLower(p.name),"apm-")
	if !strings.HasSuffix(stem,"-9.6.0.jar"){return ""}
	stem=strings.TrimSuffix(stem,"-9.6.0.jar")
	for _,v:=range selectorKnownVariants[p.family]{if stem==v{return v}}
	return ""
}

func selectPluginVersions(plugins []selectorPlugin,e selectorEvidence) {
	if !e.complete{return}
	for family,versions:=range e.versions {
		if len(versions)==0{continue}
		wanted:=map[string]bool{}
		valid:=true
		for version:=range versions{
			v:=selectorVariant(family,version)
			if v==""{valid=false;break}
			wanted[v]=true
		}
		if !valid{continue}
		// Never remove a fallback if the corresponding version plugin is absent
		// or optional but not enabled. Preserve unknown/new Agent JAR variants.
		available:=map[string]bool{}
		for _,p:=range plugins{
			if p.family!=family{continue}
			v:=selectorKnownVariant(p)
			if v!=""&&p.action=="KEEP"{available[v]=true}
		}
		for v:=range wanted{if !available[v]{valid=false;break}}
		for i:=range plugins{
			p:=&plugins[i]
			if p.family!=family||strings.HasPrefix(p.reason,"explicit --keep "){continue}
			v:=selectorKnownVariant(*p)
			if v==""{continue}
			reason:="resolved "+family+" version(s): "+strings.Join(sortedKeys(versions),", ")
			if wanted[v] {
				if p.action=="KEEP"||p.action=="OPTIONAL"{p.reason=reason+"; matching variant; "+p.reason}
			} else if valid&&p.action=="KEEP"{
				p.action,p.reason="OMIT",reason+"; different supported version family"
			} else if p.action=="OPTIONAL"{
				p.action,p.reason="INACTIVE",reason+"; different version family"
			}
		}
	}
}
