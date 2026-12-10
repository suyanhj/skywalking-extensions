// SPDX-License-Identifier: Apache-2.0
import type { NativeSpan } from '@/api/client';
import { spanKey,type Entry } from '../shared/span';
import { forest,type Node } from '../shared/timeline';
export interface ChildFilter {component:string;service:string;minMs:number|null;error:boolean;entrySuccess:boolean}
export const emptyChildFilter=():ChildFilter=>({component:'',service:'',minMs:null,error:false,entrySuccess:false});
export function childFilterActive(f:ChildFilter){return !!(f.component||f.service||f.minMs!==null||f.error||f.entrySuccess);}
export function linkedCalls(spans:NativeSpan[],entry:Entry){
  const all:Node[]=[],pending=[...forest(spans)];
  while(pending.length){const n=pending.pop()!;all.push(n);pending.push(...n.children);}
  const matches=all.filter(n=>spanKey(n.span)===entry.key);
  const warnings=all.some(n=>!!n.warning);
  if(matches.length!==1||matches[0]!.warning)return {calls:[] as NativeSpan[],uncertain:true,resolved:false};
  const calls:NativeSpan[]=[],todo=[...matches[0]!.children];
  while(todo.length){const n=todo.pop()!;if(n.warning)continue;calls.push(n.span);todo.push(...n.children);}
  return {calls,uncertain:warnings,resolved:true};
}
export function childMatch(calls:NativeSpan[],entry:Entry,f:ChildFilter):NativeSpan[]{
  if(f.entrySuccess&&entry.span.isError!==false)return [];
  return calls.filter(s=>(!f.component||s.component===f.component)&&(!f.service||s.serviceCode===f.service)&&
    (f.minMs===null||(Number.isFinite(s.startTime)&&Number.isFinite(s.endTime)&&s.endTime>=s.startTime&&s.endTime-s.startTime>=f.minMs))&&
    (!(f.error||f.entrySuccess)||s.isError===true));
}
interface Observation {entry:Entry;calls:NativeSpan[];unknown:boolean}
export interface Distribution {kind:string;label:string;selected:number;other:number;selectedKnown:number;otherKnown:number;delta:number|null}
export function compareCohorts(rows:Entry[],keys:ReadonlySet<string>,traces:Map<string,NativeSpan[]>){
  const unique=[...new Map(rows.map(e=>[e.key,e])).values()];
  const observations:Observation[]=unique.map(entry=>{
    const trace=traces.get(entry.span.traceId);
    const linked=trace?linkedCalls(trace,entry):{calls:[],uncertain:true,resolved:false};
    return {entry,calls:linked.calls,unknown:linked.uncertain||!linked.resolved};
  });
  const a=observations.filter(o=>keys.has(o.entry.key)),b=observations.filter(o=>!keys.has(o.entry.key));
  const results:Distribution[]=[];
  function add(kind:string,label:string,read:(o:Observation)=>boolean|null){
    const x=a.map(read),y=b.map(read);
    const ak=x.filter(v=>v!==null).length,bk=y.filter(v=>v!==null).length;
    const selected=x.filter(v=>v===true).length,other=y.filter(v=>v===true).length;
    results.push({kind,label,selected,other,selectedKnown:ak,otherKnown:bk,delta:ak&&bk?100*(selected/ak-other/bk):null});
  }
  add('状态','入口错误',o=>typeof o.entry.span.isError==='boolean'?o.entry.span.isError:null);
  add('状态','已观测内部错误',o=>o.calls.some(s=>s.isError===true)?true:o.unknown||o.calls.some(s=>typeof s.isError!=='boolean')?null:false);
  const instances=new Set(unique.map(e=>e.span.serviceInstanceName).filter(Boolean));
  for(const name of instances)add('实例',name,o=>o.entry.span.serviceInstanceName?o.entry.span.serviceInstanceName===name:null);
  const services=new Set(observations.flatMap(o=>o.calls.map(s=>s.serviceCode).filter(n=>n&&n!==o.entry.span.serviceCode)));
  for(const name of services)add('下游服务',name,o=>o.calls.some(s=>s.serviceCode===name)?true:o.unknown?null:false);
  // Fixed low-cardinality HTTP status labels only. No arbitrary tag values
  // (URLs, tokens, SQL, user IDs, etc.) enter the distribution.
  const status=(o:Observation):string|null=>{
    const values=(o.entry.span.tags??[]).filter(t=>t.key==='http.status_code'||t.key==='http.response.status_code').map(t=>t.value);
    if(!values.length||values.some(v=>!(/^[1-5][0-9]{2}$/).test(v))||new Set(values).size!==1)return null;
    return values[0]!;
  };
  for(const code of new Set(observations.map(status).filter((v):v is string=>v!==null))){
    add('入口标签','HTTP '+code,o=>{const value=status(o);return value===null?null:value===code;});
  }
  return {selected:a.length,other:b.length,selectedUncertain:a.filter(o=>o.unknown).length,otherUncertain:b.filter(o=>o.unknown).length,
    rows:results.sort((x,y)=>Math.abs(y.delta??0)-Math.abs(x.delta??0)||x.label.localeCompare(y.label))};
}
