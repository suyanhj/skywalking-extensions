// SPDX-License-Identifier: Apache-2.0
package main

import (
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

var selectorContainerID=regexp.MustCompile(`^[a-f0-9]{64}$`)

// Extract only; docker create never starts the container. Docker can pull a
// missing image using the Jenkins host's existing registry credentials.
func selectorDockerAgent(image,agentPath string,out io.Writer) (string,func(),error) {
	noop:=func(){}
	if strings.TrimSpace(image)==""||strings.HasPrefix(image,"-")||strings.ContainsAny(image," \t\r\n"){return "",noop,fmt.Errorf("invalid Agent image reference")}
	if !strings.HasPrefix(agentPath,"/")||agentPath=="/"||path.Clean(agentPath)!=agentPath||strings.ContainsAny(agentPath,":\r\n"){return "",noop,fmt.Errorf("--agent-path must be an absolute clean container directory")}
	docker,err:=exec.LookPath("docker");if err!=nil{return "",noop,fmt.Errorf("Docker unavailable: %w",err)}
	tmp,err:=os.MkdirTemp("","sw-selector-agent-");if err!=nil{return "",noop,err}
	cleanup:=func(){_ = os.RemoveAll(tmp)}
	agent:=filepath.Join(tmp,"agent")
	if err=os.Mkdir(agent,0755);err!=nil{cleanup();return "",noop,err}
	ctx,cancel:=context.WithTimeout(context.Background(),10*time.Minute);defer cancel()
	fmt.Fprintf(out,"Extracting Agent from Docker image: %s (%s)\n",image,agentPath)
	cmd:=exec.CommandContext(ctx,docker,"create","--entrypoint","/bin/true",image)
	cmd.Stderr=out
	raw,err:=cmd.Output()
	id:=strings.TrimSpace(string(raw))
	if err!=nil||!selectorContainerID.MatchString(id){
		cleanup()
		return "",noop,fmt.Errorf("docker create failed or returned invalid container ID: %v",err)
	}
	remove:=func()error{
		// Use an independent timeout even when the extraction context expired.
		ctx,cancel:=context.WithTimeout(context.Background(),30*time.Second);defer cancel()
		cmd:=exec.CommandContext(ctx,docker,"rm","-v",id);cmd.Stdout=out;cmd.Stderr=out
		return cmd.Run()
	}
	cmd=exec.CommandContext(ctx,docker,"cp",id+":"+agentPath+"/.",agent)
	cmd.Stdout=out;cmd.Stderr=out
	copyErr:=cmd.Run()
	removeErr:=remove()
	if copyErr!=nil||removeErr!=nil{
		cleanup()
		return "",noop,fmt.Errorf("Docker Agent extraction failed: copy=%v cleanup=%v (container %s)",copyErr,removeErr,id)
	}
	return agent,cleanup,nil
}
