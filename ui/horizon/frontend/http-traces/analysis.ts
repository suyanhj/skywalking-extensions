// SPDX-License-Identifier: Apache-2.0
import type { NativeSpan } from '@/api/client';
import { spanKey, type Entry } from './entry';
import { forest, type Node } from './timeline';

const validTime=(s:NativeSpan)=>Number.isFinite(s.startTime)&&Number.isFinite(s.endTime)&&s.endTime>=s.startTime;
const elapsed=(s:NativeSpan)=>validTime(s)?s.endTime-s.startTime:null;
function signature(s:NativeSpan){
  // Use the exact recorded statement, if present. Never rewrite literals
  // into a guessed SQL template or compare different statements as identical.
  const statement=s.tags?.find(t=>t.key==='db.statement')?.value??'';
  return [s.serviceCode,s.component,s.endpointName,s.type,s.peer,statement];
}
export interface CallGroup {
  key:string; path:string; members:NativeSpan[]; count:number; timed:number;
  errors:number; unknownStatus:number; total:number|null; mean:number|null;
  max:number|null; covered:number; comparable:number; after:number;
  serial:boolean; retryHint:boolean;
}
export interface CallAnalysis {
  groups:CallGroup[]; warnings:number; invalidTimes:number; internalErrors:number;
  unknownStatus:number; linked:number; unlinked:number; entryResolved:boolean;
}
function union(intervals:[number,number][]):number{
  intervals.sort((a,b)=>a[0]-b[0]);
  let total=0,end=-Infinity;
  for(const [left,right] of intervals){total+=Math.max(0,right-Math.max(left,end));end=Math.max(end,right);}
  return total;
}
export function analyzeCalls(spans:NativeSpan[],entry:Entry):CallAnalysis{
  const nodes:Node[]=[];const todo=[...forest(spans)];
  while(todo.length){const n=todo.pop()!;nodes.push(n);todo.push(...n.children);}
  const matches=nodes.filter(n=>spanKey(n.span)===entry.key);
  const result:CallAnalysis={groups:[],warnings:nodes.filter(n=>!!n.warning).length,
    invalidTimes:nodes.filter(n=>!validTime(n.span)).length,internalErrors:0,
    unknownStatus:0,linked:0,unlinked:0,entryResolved:matches.length===1&&!matches[0]!.warning};
  if(!result.entryResolved){result.unlinked=nodes.length;return result;}
  const root=matches[0]!;
  const grouped=new Map<string,{path:string;members:NativeSpan[]}>();
  const pending=root.children.map(node=>({node,path:[] as string[][],labels:[] as string[]}));
  while(pending.length){
    const {node,path,labels}=pending.pop()!;
    if(node.warning)continue;
    const s=node.span;
    const next=[...path,signature(s)];
    const nextLabels=[...labels,[s.serviceCode,s.component,s.endpointName,s.type,s.peer].filter(Boolean).join(' · ')];
    const key=JSON.stringify(next);
    const item=grouped.get(key)??{path:nextLabels.join(' → '),members:[]};
    item.members.push(s);grouped.set(key,item);
    result.linked++;
    if(s.isError===true)result.internalErrors++;
    if(s.isError!==true&&s.isError!==false)result.unknownStatus++;
    for(const child of node.children)pending.push({node:child,path:next,labels:nextLabels});
  }
  // Other roots may be legitimate upstream/sibling requests; do not call
  // every non-descendant a missing branch.
  result.unlinked=nodes.length-result.linked-1;
  for(const [key,item] of grouped){
    const members=[...item.members].sort((a,b)=>(elapsed(b)??-1)-(elapsed(a)??-1)||spanKey(a).localeCompare(spanKey(b)));
    const times=members.flatMap(s=>{const ms=elapsed(s);return ms===null?[]:[ms];});
    const local=members.filter(s=>validTime(s)&&s.segmentId===entry.span.segmentId&&
      s.serviceCode===entry.span.serviceCode&&s.serviceInstanceName===entry.span.serviceInstanceName);
    const intervals:[number,number][]=[];
    for(const s of local){
      const left=Math.max(s.startTime,entry.span.startTime),right=Math.min(s.endTime,entry.span.endTime);
      if(right>left)intervals.push([left,right]);
    }
    // Serial/retry hints require the same actual parent and a confirmed
    // clock, not just matching logical paths across multiple parent calls.
    const siblings=new Map<number,NativeSpan[]>();
    for(const s of local){
      if(s.parentSpanId<0)continue;
      const list=siblings.get(s.parentSpanId)??[];list.push(s);siblings.set(s.parentSpanId,list);
    }
    let serial=false,retryHint=false;
    for(const list of siblings.values()){
      list.sort((a,b)=>a.startTime-b.startTime||a.endTime-b.endTime);
      if(list.length>=3&&list.every((s,i)=>i===0||s.startTime>=list[i-1]!.endTime))serial=true;
      if(list.some((s,i)=>i>0&&list[i-1]!.isError===true&&s.isError===false&&s.startTime>=list[i-1]!.endTime))retryHint=true;
    }
    const total=times.length?times.reduce((a,b)=>a+b,0):null;
    result.groups.push({key,path:item.path,members,count:members.length,timed:times.length,
      errors:members.filter(s=>s.isError===true).length,
      unknownStatus:members.filter(s=>s.isError!==true&&s.isError!==false).length,
      total,mean:total===null?null:total/times.length,max:times.length?times.reduce((a,b)=>Math.max(a,b)):null,
      covered:union(intervals),comparable:local.length,after:local.filter(s=>s.endTime>entry.span.endTime).length,
      serial,retryHint});
  }
  result.groups.sort((a,b)=>(b.max??-1)-(a.max??-1)||b.count-a.count||a.key.localeCompare(b.key));
  return result;
}
export function sameRoute(a:Entry,b:Entry):boolean{
  return !!a.method&&!!a.route&&a.span.serviceCode===b.span.serviceCode&&a.method===b.method&&a.route===b.route;
}
export function baselineChoices(current:Entry,rows:Entry[],startMs:number,endMs:number,instance:string):Entry[]{
  return [...new Map(rows.filter(e=>e.key!==current.key&&sameRoute(current,e)&&
    e.span.startTime>=startMs&&e.span.startTime<=endMs&&(!instance||e.span.serviceInstanceName===instance))
    .map(e=>[e.key,e])).values()];
}
export function recommendBaseline(current:Entry,choices:Entry[]){
  const nearby=choices.filter(e=>sameRoute(current,e)&&e.key!==current.key&&e.span.isError===false&&
    Math.abs(e.span.startTime-current.span.startTime)<=5*60000)
    .sort((a,b)=>a.duration-b.duration||a.key.localeCompare(b.key));
  if(nearby.length<3)return {entry:null,median:null,count:nearby.length};
  const middle=Math.floor(nearby.length/2);
  const median=nearby.length%2?nearby[middle]!.duration:(nearby[middle-1]!.duration+nearby[middle]!.duration)/2;
  const best=[...nearby].sort((a,b)=>Math.abs(a.duration-median)-Math.abs(b.duration-median)||
    Math.abs(a.span.startTime-current.span.startTime)-Math.abs(b.span.startTime-current.span.startTime)||a.key.localeCompare(b.key))[0]!;
  return {entry:best,median,count:nearby.length};
}
export function compareCalls(current:CallAnalysis,baseline:CallAnalysis){
  const a=new Map(current.groups.map(g=>[g.key,g])),b=new Map(baseline.groups.map(g=>[g.key,g]));
  const keys=new Set([...a.keys(),...b.keys()]);
  return [...keys].map(key=>{
    const now=a.get(key),before=b.get(key);
    const state=now&&before?'matched':now?'current-only':'baseline-only';
    const delta=now&&before&&now.total!==null&&before.total!==null&&now.timed===now.count&&before.timed===before.count?now.total-before.total:null;
    return {key,path:(now??before)!.path,now,before,state,delta};
  }).sort((a,b)=>Math.abs(b.delta??0)-Math.abs(a.delta??0)||a.path.localeCompare(b.path));
}
export function instanceSamples(rows:Entry[]){
  const groups=new Map<string,Entry[]>();
  for(const row of new Map(rows.map(r=>[r.key,r])).values()){
    const name=row.span.serviceInstanceName||'';
    const bucket=groups.get(name)??[];bucket.push(row);groups.set(name,bucket);
  }
  return [...groups].map(([name,entries])=>{
    const ordered=entries.map(e=>e.duration).sort((a,b)=>a-b);
    const middle=Math.floor(ordered.length/2);
    return {name,count:entries.length,errors:entries.filter(e=>e.span.isError===true).length,
      unknown:entries.filter(e=>e.span.isError!==true&&e.span.isError!==false).length,
      median:ordered.length%2?ordered[middle]!:(ordered[middle-1]!+ordered[middle]!)/2,max:ordered[ordered.length-1]!};
  }).sort((a,b)=>b.count-a.count||a.name.localeCompare(b.name));
}

/** Union confirmed response intervals across paths, excluding other clocks. */
export function componentCoverage(analysis:CallAnalysis,entry:Entry){
  const groups=new Map<string,{name:string;count:number;comparable:number;errors:number;intervals:[number,number][]}>();
  for(const g of analysis.groups)for(const s of g.members){
    const name=s.component||'Unknown';
    const item=groups.get(name)??{name,count:0,comparable:0,errors:0,intervals:[]};
    item.count++;if(s.isError===true)item.errors++;
    if(validTime(s)&&s.segmentId===entry.span.segmentId&&s.serviceCode===entry.span.serviceCode&&s.serviceInstanceName===entry.span.serviceInstanceName){
      item.comparable++;
      const left=Math.max(s.startTime,entry.span.startTime),right=Math.min(s.endTime,entry.span.endTime);
      if(right>left)item.intervals.push([left,right]);
    }
    groups.set(name,item);
  }
  return [...groups.values()].map(({intervals,...g})=>({...g,covered:union(intervals)}))
    .sort((a,b)=>b.covered-a.covered||b.count-a.count||a.name.localeCompare(b.name));
}

export type CallStatsMode='name'|'path';
function statsName(s:NativeSpan,foldThreads:boolean){
  const name=s.endpointName||s.component||s.peer||'—';
  return foldThreads&&s.type?.toUpperCase()==='LOCAL'&&/^jdkthreading$/i.test(s.component??'')
    ? name.replace(/^(SwRunnableWrapper\/.+)-\d+$/,'$1'):name;
}
export function callStatistics(analysis:CallAnalysis,entry:Entry,mode:CallStatsMode,responseOnly:boolean,repeatOnly:boolean,foldThreads:boolean){
  const groups=new Map<string,{name:string;service:string;path:string;members:NativeSpan[]}>();
  for(const g of analysis.groups)for(const s of g.members){
    if(responseOnly&&validTime(s)&&(s.startTime>entry.span.endTime||s.endTime<entry.span.startTime))continue;
    const name=statsName(s,mode==='name'&&foldThreads);
    const key=JSON.stringify(mode==='name'?[s.serviceCode,name]:[g.key]);
    const item=groups.get(key)??{name,service:s.serviceCode,path:mode==='path'?g.path:'',members:[]};
    item.members.push(s);groups.set(key,item);
  }
  return [...groups.entries()].flatMap(([key,g])=>{
    if(repeatOnly&&g.members.length<2)return [];
    const members=[...g.members].sort((a,b)=>(elapsed(b)??-1)-(elapsed(a)??-1)||spanKey(a).localeCompare(spanKey(b)));
    const times=members.flatMap(s=>{const n=elapsed(s);return n===null?[]:[n];});
    const local=members.filter(s=>validTime(s)&&s.segmentId===entry.span.segmentId&&s.serviceCode===entry.span.serviceCode&&s.serviceInstanceName===entry.span.serviceInstanceName);
    const intervals:[number,number][]=[];
    for(const s of local){const a=Math.max(s.startTime,entry.span.startTime),b=Math.min(s.endTime,entry.span.endTime);if(b>a)intervals.push([a,b]);}
    const total=times.length?times.reduce((a,b)=>a+b,0):null;
    const covered=local.length?union(intervals):null;
    const counts=new Map<string,number>();
    for(const s of members)if(s.component)counts.set(s.component,(counts.get(s.component)??0)+1);
    return [{key,name:g.name,service:g.service,path:g.path,members,count:members.length,
      total,avg:total===null?null:total/times.length,max:times.length?times.reduce((a,b)=>Math.max(a,b)):null,
      covered,percent:covered!==null&&entry.duration>0?100*covered/entry.duration:null,
      errors:members.filter(s=>s.isError===true).length,unknownStatus:members.filter(s=>typeof s.isError!=='boolean').length,
      components:[...counts].map(([name,count])=>({name,count})).sort((a,b)=>b.count-a.count).slice(0,3)}];
  });
}
