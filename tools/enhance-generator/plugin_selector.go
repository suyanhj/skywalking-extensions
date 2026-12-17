// SPDX-License-Identifier: Apache-2.0
package main

import (
	"archive/zip"
	"bufio"
	"bytes"
	"encoding/xml"
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

const selectorUsage = "Usage: enhance-generator plugins (--agent DIR | --agent-image IMAGE) [--agent-path PATH] [--pom pom.xml | --gradle DIR] [--module :app] [--tree dependencies.txt | --jar APP.jar | --source DIR]... [--lib-dir DIR]... [--profile NAME]... [--no-resolve] [--keep GLOB]... [--output DIR] [--dry-run]"

type selectorArgs []string

func (a *selectorArgs) String() string { return strings.Join(*a, ",") }
func (a *selectorArgs) Set(v string) error {
	if strings.TrimSpace(v) == "" { return fmt.Errorf("empty argument") }
	*a = append(*a, v)
	return nil
}

type componentRule struct {
	name string
	plugins []string
	artifacts []string
	packages []string
}

// Family-level evidence only. Keep all installed version variants and common
// libraries; the Agent's own witness checks decide actual compatibility.
var componentRules = []componentRule{
	{"Tomcat", []string{"tomcat-"}, []string{"tomcat-embed-core", "tomcat-catalina", "spring-boot-starter-tomcat"}, []string{"org/apache/catalina/"}},
	{"Spring MVC", []string{"springmvc-annotation-"}, []string{"spring-webmvc", "spring-boot-starter-web"}, []string{"org/springframework/web/servlet/"}},
	{"Spring WebFlux", []string{"spring-webflux-"}, []string{"spring-webflux", "spring-boot-starter-webflux"}, []string{"org/springframework/web/reactive/"}},
	{"RestTemplate", []string{"spring-resttemplate-"}, []string{"spring-web"}, []string{"org/springframework/web/client/"}},
	{"MySQL", []string{"mysql-"}, []string{"mysql-connector-java", "mysql-connector-j"}, []string{"com/mysql/jdbc/", "com/mysql/cj/"}},
	{"PostgreSQL", []string{"postgresql-"}, []string{"postgresql"}, []string{"org/postgresql/"}},
	{"MariaDB", []string{"mariadb-"}, []string{"mariadb-java-client"}, []string{"org/mariadb/jdbc/"}},
	{"H2", []string{"h2-"}, []string{"h2"}, []string{"org/h2/"}},
	{"MyBatis", []string{"mybatis-"}, []string{"mybatis", "mybatis-plus-core", "mybatis-spring"}, []string{"org/apache/ibatis/"}},
	{"HikariCP", []string{"hikaricp-"}, []string{"hikaricp"}, []string{"com/zaxxer/hikari/"}},
	{"Druid", []string{"druid-"}, []string{"druid"}, []string{"com/alibaba/druid/"}},
	{"Jedis", []string{"jedis-"}, []string{"jedis"}, []string{"redis/clients/jedis/"}},
	{"Lettuce", []string{"lettuce-"}, []string{"lettuce-core"}, []string{"io/lettuce/core/", "com/lambdaworks/redis/"}},
	{"Redisson", []string{"redisson-"}, []string{"redisson"}, []string{"org/redisson/"}},
	{"OkHttp", []string{"okhttp-"}, []string{"okhttp"}, []string{"okhttp3/", "com/squareup/okhttp/"}},
	{"Apache HttpClient", []string{"httpclient-", "httpasyncclient-"}, []string{"httpclient", "httpclient5", "httpasyncclient", "commons-httpclient"}, []string{"org/apache/http/client/", "org/apache/http/impl/client/", "org/apache/hc/client5/", "org/apache/commons/httpclient/", "org/apache/http/nio/client/"}},
	{"Feign", []string{"feign-", "spring-cloud-feign-"}, []string{"feign-core", "spring-cloud-openfeign-core", "spring-cloud-starter-openfeign", "spring-cloud-netflix-core"}, []string{"feign/", "org/springframework/cloud/openfeign/"}},
	{"Kafka", []string{"kafka-", "spring-kafka-"}, []string{"kafka-clients", "spring-kafka"}, []string{"org/apache/kafka/", "org/springframework/kafka/"}},
	{"RabbitMQ", []string{"rabbitmq-"}, []string{"amqp-client", "spring-rabbit"}, []string{"com/rabbitmq/client/"}},
	{"RocketMQ", []string{"rocketmq-"}, []string{"rocketmq-client", "rocketmq-client-java"}, []string{"org/apache/rocketmq/"}},
	{"Dubbo", []string{"dubbo-"}, []string{"dubbo", "dubbo-common", "dubbo-rpc-api"}, []string{"org/apache/dubbo/", "com/alibaba/dubbo/"}},
	{"Elasticsearch", []string{"elasticsearch-"}, []string{"elasticsearch", "elasticsearch-rest-client", "elasticsearch-rest-high-level-client"}, []string{"org/elasticsearch/"}},
	{"MongoDB", []string{"mongodb-"}, []string{"mongo-java-driver", "mongodb-driver", "mongodb-driver-core", "mongodb-driver-sync", "mongodb-driver-reactivestreams"}, []string{"com/mongodb/"}},
	{"gRPC", []string{"grpc-"}, []string{"grpc-core", "grpc-api", "grpc-stub"}, []string{"io/grpc/"}},
	{"XXL-JOB", []string{"xxl-job-"}, []string{"xxl-job-core"}, []string{"com/xxl/job/"}},
	{"Nacos", []string{"nacos-client-"}, []string{"nacos-client"}, []string{"com/alibaba/nacos/"}},
	{"Quartz", []string{"quartz-scheduler-"}, []string{"quartz"}, []string{"org/quartz/"}},
}

type selectorEvidence struct {
	hits map[string]map[string]bool
	versions map[string]map[string]bool
	complete bool
}

func (e *selectorEvidence) add(rule, reason string) {
	if e.hits[rule] == nil { e.hits[rule] = map[string]bool{} }
	e.hits[rule][reason] = true
}
func (e *selectorEvidence) artifact(id, reason string) {
	id = strings.ToLower(strings.TrimSpace(id))
	for _, r := range componentRules {
		for _, a := range r.artifacts {
			if id == a { e.add(r.name, reason); break }
		}
	}
}
func (e *selectorEvidence) class(name, reason string) {
	for _, r := range componentRules {
		for _, p := range r.packages {
			if strings.HasPrefix(name, p) { e.add(r.name, reason); break }
		}
	}
}

type selectorDependency struct {
	Group string `xml:"groupId"`
	Artifact string `xml:"artifactId"`
	Version string `xml:"version"`
	Scope string `xml:"scope"`
}
type selectorPOM struct {
	XMLName xml.Name `xml:"project"`
	Dependencies []selectorDependency `xml:"dependencies>dependency"`
}
func (e *selectorEvidence) pom(path string) error {
	f, err := os.Open(path); if err != nil { return err }; defer f.Close()
	var p selectorPOM
	if err = xml.NewDecoder(f).Decode(&p); err != nil { return fmt.Errorf("%s: %w", path, err) }
	for _, d := range p.Dependencies {
		if d.Scope == "test" || d.Scope == "import" { continue }
		e.artifact(d.Artifact, "POM: "+d.Group+":"+d.Artifact+":"+d.Version)
	}
	return nil
}

// Maven dependency:tree text output (default text format, not DOT/JSON).
var selectorTreeLine = regexp.MustCompile(`(?:\+-|\\-)\s+([^\s:]+(?::[^\s:]+){4,5})(?:\s|$)`)
func (e *selectorEvidence) tree(path string) error {
	f, err := os.Open(path); if err != nil { return err }; defer f.Close()
	s := bufio.NewScanner(f)
	count := 0
	for s.Scan() {
		m := selectorTreeLine.FindStringSubmatch(s.Text())
		if m == nil { continue }
		parts := strings.Split(m[1], ":")
		scope := parts[len(parts)-1]
		switch scope { case "compile", "runtime", "provided", "system", "test": default: continue }
		count++
		if scope != "test" {
			e.artifact(parts[1], "tree: "+m[1])
			e.resolvedVersion(parts[0],parts[1],parts[len(parts)-2])
		}
	}
	if err := s.Err(); err != nil { return err }
	if count == 0 { return fmt.Errorf("%s: no Maven dependency tree entries found", path) }
	e.complete = true
	return nil
}
func (e *selectorEvidence) archive(path string) error {
	z, err := zip.OpenReader(path); if err != nil { return err }; defer z.Close()
	for _, f := range z.File {
		name := f.Name
		if strings.HasSuffix(name, ".class") {
			e.class(strings.TrimPrefix(strings.TrimPrefix(name, "BOOT-INF/classes/"), "WEB-INF/classes/"), "JAR classes: "+filepath.Base(path))
		}
		if !strings.HasSuffix(name, ".jar") || !(strings.HasPrefix(name,"BOOT-INF/lib/") || strings.HasPrefix(name,"WEB-INF/lib/")) { continue }
		e.complete = true
		if f.UncompressedSize64 > 256<<20 { return fmt.Errorf("nested JAR too large: %s", name) }
		r, err := f.Open(); if err != nil { return err }
		data, err := io.ReadAll(io.LimitReader(r, (256<<20)+1)); r.Close()
		if err != nil { return err }
		if len(data) > 256<<20 { return fmt.Errorf("nested JAR too large: %s", name) }
		nested, err := zip.NewReader(bytes.NewReader(data), int64(len(data))); if err != nil { return fmt.Errorf("%s: %w",name,err) }
		for _, entry := range nested.File {
			if strings.HasSuffix(entry.Name, ".class") { e.class(entry.Name, "JAR dependency: "+filepath.Base(name)) }
		}
	}
	return nil
}
// A supplied lib directory represents the deployment classpath, not an arbitrary
// Maven cache. Scan direct JAR entries without unpacking them to disk.
func (e *selectorEvidence) libDir(dir string) error {
	entries,err:=os.ReadDir(dir);if err!=nil{return err}
	count:=0
	for _,f:=range entries{
		if f.IsDir()||!strings.HasSuffix(strings.ToLower(f.Name()),".jar"){continue}
		p:=filepath.Join(dir,f.Name())
		info,err:=os.Stat(p);if err!=nil{return err}
		if !info.Mode().IsRegular(){return fmt.Errorf("not a regular dependency JAR: %s",p)}
		if err:=e.archive(p);err!=nil{return fmt.Errorf("%s: %w",p,err)}
		count++
	}
	if count==0{return fmt.Errorf("no dependency JARs in %s",dir)}
	e.complete=true
	return nil
}

var selectorImport = regexp.MustCompile(`(?m)^\s*import\s+(?:static\s+)?([A-Za-z0-9_.$]+)(?:\.\*)?\s*;`)
func (e *selectorEvidence) source(path string) error {
	return filepath.WalkDir(path, func(p string, d os.DirEntry, err error) error {
		if err != nil { return err }
		if d.IsDir() && p != path && (d.Name()=="target" || d.Name()=="build" || d.Name()==".gradle" || d.Name()==".git" || d.Name()=="test") { return filepath.SkipDir }
		if !d.Type().IsRegular() || !strings.HasSuffix(p,".java") { return nil }
		b, err := os.ReadFile(p); if err != nil { return err }
		for _, m := range selectorImport.FindAllStringSubmatch(string(b),-1) {
			e.class(strings.ReplaceAll(m[1],".","/")+"/", "source import: "+m[1])
		}
		return nil
	})
}

type selectorPlugin struct { name, dir, family, action, reason string }

func selectorFamily(name string) string {
	stem := strings.TrimPrefix(strings.ToLower(name),"apm-")
	// Shared libraries, patch JARs and our extensions are never pruned by inference.
	if strings.Contains(stem,"common") || strings.Contains(stem,"patch") || strings.Contains(stem,"thread-pool") { return "" }
	for _, r := range componentRules {
		for _, prefix := range r.plugins {
			if strings.HasPrefix(stem,prefix) { return r.name }
		}
	}
	return ""
}
func selectPlugins(agent string, e selectorEvidence, keep []string) ([]selectorPlugin,error) {
	var result []selectorPlugin
	matched := make([]bool,len(keep))
	active := map[string]bool{}
	for _, dir := range []string{"plugins","optional-plugins","bootstrap-plugins"} {
		entries,err := os.ReadDir(filepath.Join(agent,dir))
		if os.IsNotExist(err) && dir!="plugins" { continue }
		if err != nil { return nil,err }
		for _, f := range entries {
			if f.IsDir() || !strings.HasSuffix(f.Name(),".jar") { continue }
			p := selectorPlugin{name:f.Name(),dir:dir,family:selectorFamily(f.Name())}
			if dir=="plugins" { active[p.name]=true }
			hits := e.hits[p.family]
			if dir == "plugins" {
				switch {
				case p.family=="": p.action,p.reason="KEEP","unmapped/shared/core: preserve"
				case len(hits)>0: p.action,p.reason="KEEP",strings.Join(sortedKeys(hits),"; ")
				case !e.complete: p.action,p.reason="REVIEW","no evidence; incomplete inputs"
				default: p.action,p.reason="OMIT","no evidence in supplied runtime dependencies"
				}
			} else {
				p.action,p.reason="INACTIVE","not enabled by default"
				if len(hits)>0 { p.action,p.reason="OPTIONAL",strings.Join(sortedKeys(hits),"; ") }
			}
			for i,glob := range keep {
				ok,err := filepath.Match(glob,p.name); if err!=nil {return nil,err}
				if ok { matched[i]=true; p.action,p.reason="KEEP","explicit --keep "+glob }
			}
			if dir!="plugins" && active[p.name] { p.action,p.reason="INACTIVE","same filename already in active plugins directory; prefer active copy" }
			result=append(result,p)
		}
	}
	for i,ok := range matched { if !ok { return nil,fmt.Errorf("--keep pattern matched no JAR: %s",keep[i]) } }
	selectPluginVersions(result,e)
	return result,nil
}
func writeSelectedPlugins(agent, output string, plugins []selectorPlugin) error {
	if err := os.Mkdir(output,0755); err != nil { return err }
	success := false
	defer func(){ if !success { _=os.RemoveAll(output) } }()
	seen := map[string]bool{}
	for _,p := range plugins {
		if p.action!="KEEP" { continue }
		if seen[p.name] { return fmt.Errorf("duplicate selected JAR: %s",p.name) }
		seen[p.name]=true
		src,err:=os.Open(filepath.Join(agent,p.dir,p.name)); if err!=nil{return err}
		info,err:=src.Stat(); if err!=nil || !info.Mode().IsRegular(){src.Close();return fmt.Errorf("not a regular JAR: %s",p.name)}
		dst,err:=os.OpenFile(filepath.Join(output,p.name),os.O_WRONLY|os.O_CREATE|os.O_EXCL,0644)
		if err!=nil {src.Close();return err}
		_,err=io.Copy(dst,src); src.Close(); closeErr:=dst.Close()
		if err!=nil{return err}; if closeErr!=nil{return closeErr}
	}
	success=true
	return nil
}
func runPluginSelector(args []string,out,errOut io.Writer) error {
	fs:=flag.NewFlagSet("plugins",flag.ContinueOnError)
	fs.SetOutput(errOut)
	fs.Usage=func(){fmt.Fprintln(out,selectorUsage);fs.PrintDefaults()}
	var jars,poms,trees,sources,keep,profiles,libs selectorArgs
	var agent,output,agentImage,agentPath,gradle,module string
	var dry,noResolve bool
	fs.StringVar(&agent,"agent","","Agent installation directory")
	fs.StringVar(&agentImage,"agent-image","","Docker image containing Agent")
	fs.StringVar(&agentPath,"agent-path","/skywalking/agent","Agent directory inside Docker image")
	fs.Var(&jars,"jar","application JAR/WAR (repeatable)")
	fs.Var(&libs,"lib-dir","directory of external runtime dependency JARs (repeatable; fallback)")
	fs.Var(&poms,"pom","Maven project POM (defaults to current directory pom.xml; repeatable)")
	fs.Var(&profiles,"profile","Maven profile to activate (repeatable)")
	fs.StringVar(&gradle,"gradle","","Gradle project root (auto-detected from current directory)")
	fs.StringVar(&module,"module","","Gradle deployment module path (default : for root)")
	fs.BoolVar(&noResolve,"no-resolve",false,"do not execute or auto-discover Maven/Gradle")
	fs.BoolVar(&noResolve,"no-maven",false,"legacy alias for --no-resolve")
	fs.Var(&trees,"tree","Maven dependency:tree text (repeatable)")
	fs.Var(&sources,"source","Java source directory (repeatable)")
	fs.Var(&keep,"keep","explicit JAR filename glob, including optional/bootstrap (repeatable)")
	fs.StringVar(&output,"output","","new plugin directory (local Agent: direct child; image: workspace path)")
	fs.BoolVar(&dry,"dry-run",false,"report only, even with --output")
	if err:=fs.Parse(args);err!=nil {if err==flag.ErrHelp{return nil};return err}
	if (agent=="")== (agentImage=="") || fs.NArg()!=0 {return fmt.Errorf("exactly one of --agent or --agent-image is required; unexpected positional arguments are not allowed")}
	if agentImage=="" && agentPath!="/skywalking/agent" {return fmt.Errorf("--agent-path requires --agent-image")}
	if len(profiles)>0 && (noResolve||len(trees)>0||gradle!="") {return fmt.Errorf("--profile requires automatic Maven resolution")}
	if gradle!="" && (len(poms)>0||len(trees)>0) {return fmt.Errorf("--gradle cannot be combined with --pom or --tree")}
	if module!="" && (!selectorGradleModule(module)||len(poms)>0||len(trees)>0||len(profiles)>0) {return fmt.Errorf("--module requires a Gradle module path such as :app")}
	if gradle!="" && !selectorGradleProject(gradle) {return fmt.Errorf("no Gradle project in %s",gradle)}
	if agentImage!="" {
		var cleanup func()
		var err error
		agent,cleanup,err=selectorDockerAgent(agentImage,agentPath,errOut);if err!=nil{return err};defer cleanup()
	}
	agent,err:=filepath.Abs(agent);if err!=nil{return err}
	agent,err=filepath.EvalSymlinks(agent);if err!=nil{return err}
	if info,err:=os.Stat(filepath.Join(agent,"skywalking-agent.jar"));err!=nil||!info.Mode().IsRegular(){return fmt.Errorf("missing skywalking-agent.jar in %s",agent)}
	e,err:=collectSelectorEvidence(jars,poms,trees,sources,profiles,libs,gradle,module,noResolve,out,errOut);if err!=nil{return err}
	plugins,err:=selectPlugins(agent,e,keep);if err!=nil{return err}
	fmt.Fprintln(out,"Plugin selection (resolved-version and family recommendations; review before deployment):")
	counts:=map[string]int{}
	for _,p:=range plugins {counts[p.action]++;fmt.Fprintf(out,"%-8s %s/%s  %s\n",p.action,p.dir,p.name,p.reason)}
	fmt.Fprintf(out,"KEEP=%d OMIT=%d REVIEW=%d OPTIONAL=%d INACTIVE=%d\n",counts["KEEP"],counts["OMIT"],counts["REVIEW"],counts["OPTIONAL"],counts["INACTIVE"])
	var before,after int64
	var baseline int
	for _,p:=range plugins{
		if p.dir!="plugins"&&p.action!="KEEP"{continue}
		info,err:=os.Stat(filepath.Join(agent,p.dir,p.name));if err!=nil{return err}
		if p.dir=="plugins"{baseline++;before+=info.Size()}
		if p.action=="KEEP"||p.action=="REVIEW"{after+=info.Size()}
	}
	fmt.Fprintf(out,"Plugin load candidates (activations excluded): %d -> %d; bytes: %d -> %d",baseline,counts["KEEP"]+counts["REVIEW"],before,after)
	if before>0{fmt.Fprintf(out,"; byte reduction: %.1f%%",100*(1-float64(after)/float64(before)))}
	fmt.Fprintln(out)
	fmt.Fprintln(out,"Activations are not changed. Unknown version variants and shared JARs are retained; optional/bootstrap plugins require explicit --keep.")
	if !e.complete {fmt.Fprintln(errOut,"[WARN] Incomplete dependency evidence (POM/source/thin JAR) may miss transitive dependencies; provide a packaged Fat JAR/WAR, runtime lib directory or dependency tree before generating.")}
	if output==""||dry {fmt.Fprintln(out,"Report only: no files written.");return nil}
	if !e.complete || len(e.hits)==0 {return fmt.Errorf("refusing output without runtime dependency evidence; review the report")}
	output,err=filepath.Abs(output);if err!=nil{return err}
	parent,err:=filepath.EvalSymlinks(filepath.Dir(output));if err!=nil{return err}
	if agentImage=="" && parent!=agent {return fmt.Errorf("--output must be a new direct child directory of --agent")}
	if agentImage!="" && (parent==agent||strings.HasPrefix(parent,agent+string(filepath.Separator))) {return fmt.Errorf("image output must be outside the temporary Agent directory")}
	output=filepath.Join(parent,filepath.Base(output))
	name:=filepath.Base(output)
	if strings.ContainsAny(name,",\r\n") {return fmt.Errorf("invalid mount directory name")}
	for _,reserved:=range []string{"plugins","activations","optional-plugins","bootstrap-plugins","config","logs"} {if strings.EqualFold(name,reserved){return fmt.Errorf("reserved output directory: %s",name)}}
	if counts["KEEP"]==0{return fmt.Errorf("no selected JARs")}
	if err:=writeSelectedPlugins(agent,output,plugins);err!=nil{return err}
	fmt.Fprintf(out,"Generated: %s\nSW_MOUNT_FOLDERS=%s,activations\n",output,name)
	if agentImage!="" {fmt.Fprintf(out,"Copy this directory to %s/%s in the deployment image, retaining the same source Agent image and activations.\n",agentPath,name)}
	return nil
}
