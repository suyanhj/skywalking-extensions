// SPDX-License-Identifier: Apache-2.0
package main

import (
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)
const usage="Usage: enhance-generator --jar APP.jar [--jar OTHER.jar | --classes DIR] --config RULES.yml [--output DIR] [--dry-run]\n       "+selectorUsage
func run(args []string,out,errOut io.Writer)error{
	if len(args)>0 && args[0]=="plugins" { return runPluginSelector(args[1:],out,errOut) }
	var inputs []string
	var configPath,output string
	dry:=false
	for i:=0;i<len(args);i++{
		a:=args[i]
		switch a{
		case "--help","-h":fmt.Fprintln(out,usage);return nil
		case "--dry-run":dry=true
		case "--jar","--classes","--config","--output":
			i++
			if i>=len(args)||strings.HasPrefix(args[i],"--"){return fmt.Errorf("missing value for %s",a)}
			switch a{case "--jar","--classes":inputs=append(inputs,args[i]);case "--config":configPath=args[i];case "--output":output=args[i]}
		default:return fmt.Errorf("unknown option: %s",a)
		}
	}
	if configPath==""||len(inputs)==0||(!dry&&output==""){return fmt.Errorf("missing required options")}
	c,e:=readConfig(configPath);if e!=nil{return e}
	classes:=map[string]classInfo{}
	if c.enabled{classes,e=scan(inputs,c.dependencies);if e!=nil{return e}}
	p,e:=buildPlan(c,classes);if e!=nil{return e}
	for _,w:=range p.warnings{fmt.Fprintln(errOut,"[WARN] "+w)}
	report(out,p,len(classes))
	if dry{fmt.Fprintln(out,"Dry run: no generated files written.");return nil}
	destination,e:=filepath.Abs(output);if e!=nil{return e}
	if e=writePlan(p,destination);e!=nil{return e}
	fmt.Fprintln(out,"Generated: "+destination+" (customize_enhance.xml, agent.properties, plugins.list)")
	return nil
}
func main(){
	if e:=run(os.Args[1:],os.Stdout,os.Stderr);e!=nil{
		fmt.Fprintln(os.Stderr,"Enhance generator:",e)
		fmt.Fprintln(os.Stderr,usage)
		os.Exit(1)
	}
}
