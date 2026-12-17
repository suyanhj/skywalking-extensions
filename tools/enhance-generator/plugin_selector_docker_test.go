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

func TestSelectorDockerSource(t *testing.T) {
	if runtime.GOOS=="windows"{t.Skip("POSIX Docker fixture")}
	dir:=t.TempDir()
	agent:=selectorFixture(t)
	log:=filepath.Join(dir,"docker.log")
	t.Setenv("SW_TEST_DOCKER_LOG",log)
	t.Setenv("SW_TEST_AGENT",agent)
	t.Setenv("PATH",dir+string(os.PathListSeparator)+os.Getenv("PATH"))
	script:=`#!/bin/sh
set -eu
printf '%s\n' "$*" >> "$SW_TEST_DOCKER_LOG"
case "$1" in
create) printf '%064d\n' 1 ;;
cp) if [ "${SW_TEST_COPY_FAIL:-}" = 1 ]; then exit 1; fi
    cp -R "$SW_TEST_AGENT/." "$3" ;;
rm) exit 0 ;;
*) exit 2 ;;
esac
`
	if err:=os.WriteFile(filepath.Join(dir,"docker"),[]byte(script),0755);err!=nil{t.Fatal(err)}
	tree:=selectorWrite(t,dir,"tree.txt",[]byte("example:app:jar:1.0\n+- redis.clients:jedis:jar:3.9.0:compile\n"))
	output:=filepath.Join(dir,"plugins-lite")
	args:=[]string{"plugins","--agent-image","example/agent:9.6.0","--tree",tree,"--output",output}
	var out,errs bytes.Buffer
	if err:=run(append(append([]string{},args...),"--dry-run"),&out,&errs);err!=nil{t.Fatal(err,errs.String())}
	if _,err:=os.Stat(output);!os.IsNotExist(err){t.Fatal("dry-run wrote output")}
	if err:=run(args,&out,&errs);err!=nil{t.Fatal(err,errs.String())}
	if _,err:=os.Stat(filepath.Join(output,"jedis-2.x-3.x-plugin-9.6.0.jar"));err!=nil{t.Fatal(err)}
	if !strings.Contains(out.String(),"/skywalking/agent/plugins-lite"){t.Fatal(out.String())}
	b,err:=os.ReadFile(log);if err!=nil{t.Fatal(err)}
	lines:=string(b)
	if strings.Count(lines,"create --entrypoint /bin/true example/agent:9.6.0")!=2||strings.Count(lines,"rm -v ")!=2||strings.Count(lines,":/skywalking/agent/. ")!=2||strings.Contains(lines,"run "){t.Fatal(lines)}
	if err:=run(append(args,"--agent",agent),&out,&errs);err==nil{t.Fatal("both Agent sources accepted")}
	t.Setenv("SW_TEST_COPY_FAIL","1")
	if err:=run([]string{"plugins","--agent-image","example/agent:9.6.0","--agent-path","/opt/agent","--tree",tree},&out,&errs);err==nil{t.Fatal("failed extraction accepted")}
	b,err=os.ReadFile(log);if err!=nil{t.Fatal(err)}
	if strings.Count(string(b),"rm -v ")!=3||!strings.Contains(string(b),":/opt/agent/. "){t.Fatal(string(b))}
}
