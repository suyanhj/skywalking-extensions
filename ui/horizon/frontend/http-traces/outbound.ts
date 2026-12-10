// SPDX-License-Identifier: Apache-2.0
import type {NativeSpan} from '@/api/client';
import {parentKey,spanKey,type Entry,type Scope,type Filters,filterEntries} from './entry';
import type {MetricService,MetricSpec} from './metrics';

export type Protocol='HTTP'|'RPC';
export interface ExitFilters extends Filters {
  protocol?:Protocol|'ALL';peer?:string;host?:string;operation?:string;
  component?:string;status?:string;association?:'ALL'|'linked'|'unconfirmed';
}
const methods=/^(GET|HEAD|POST|PUT|PATCH|DELETE|OPTIONS|CONNECT|TRACE)$/;
function uniqueTag(s:NativeSpan,keys:string[]){
  const values=[...new Set((s.tags??[]).filter(t=>keys.includes(t.key)&&t.value).map(t=>t.value))];
  return values.length===1?values[0]!:'';
}
export function protocolOf(s:NativeSpan):Protocol|undefined{
  const layer=s.layer?.toUpperCase();
  return layer==='HTTP'?'HTTP':layer==='RPCFRAMEWORK'?'RPC':undefined;
}
function httpUrl(value:string){
  try{const url=new URL(value);return url.protocol==='http:'||url.protocol==='https:'?url:null;}catch{return null;}
}
export function exitInfo(s:NativeSpan){
  const protocol=protocolOf(s);
  const peer=s.peer??'';
  const name=s.endpointName??'';
  if(protocol!=='HTTP')return {protocol,peer,host:'',method:'',operation:name,status:''};
  const prefix=/^(GET|HEAD|POST|PUT|PATCH|DELETE|OPTIONS|CONNECT|TRACE):(.+)$/i.exec(name);
  const tags=(s.tags??[]).filter(t=>['http.method','http.request.method'].includes(t.key)&&t.value);
  const known=[...new Set([...tags.map(t=>t.value.toUpperCase()),...(prefix?[prefix[1]!.toUpperCase()]:[])])];
  const method=known.length===1&&methods.test(known[0]!)?known[0]!:'';
  const raw=uniqueTag(s,['url','http.url','url.full']);
  const url=httpUrl(raw)||httpUrl(prefix?.[2]??name);
  // Never display query strings, fragments or URL user information in lists.
  const fallback=(prefix?.[2]??name).split(/[?#]/,1)[0]??'';
  const operation=url?.pathname||(/^[a-z][a-z0-9+.-]*:\/\//i.test(fallback)?'':fallback);
  const peerUrl=peer&&!/[/?#@]/.test(peer)?httpUrl('http://'+peer):null;
  const host=url?.hostname||peerUrl?.hostname||'';
  const code=uniqueTag(s,['http.status_code','http.response.status_code']);
  return {protocol,peer,host,method,operation,status:/^[1-5][0-9]{2}$/.test(code)?code:''};
}
export function outboundEntries(spans:NativeSpan[],scope:Scope):Entry[]{
  const result=new Map<string,Entry>();
  for(const s of spans){
    if(s.type?.toUpperCase()!=='EXIT'||!protocolOf(s)||s.serviceCode!==scope.service||
      !s.traceId||!s.segmentId||!Number.isFinite(s.spanId)||!Number.isFinite(s.startTime)||!Number.isFinite(s.endTime)||
      s.endTime<s.startTime||s.startTime<scope.startMs||s.startTime>scope.endMs)continue;
    const key=spanKey(s),info=exitInfo(s);
    if(!result.has(key))result.set(key,{key,span:s,method:info.method,route:info.operation,duration:s.endTime-s.startTime});
  }
  return [...result.values()].sort((a,b)=>b.duration-a.duration||b.span.startTime-a.span.startTime||a.key.localeCompare(b.key));
}
function identityMap(spans:NativeSpan[]){
  const map=new Map<string,NativeSpan|null>();
  for(const s of spans){const key=spanKey(s);map.set(key,map.has(key)?null:s);}
  return map;
}
export function callSource(spans:NativeSpan[],row:Entry){
  const map=identityMap(spans),path:NativeSpan[]=[];
  const seen=new Set<string>();let current=map.get(row.key)??null;
  let entry:NativeSpan|null=null,uncertain=!current;
  while(current){
    const key=spanKey(current);
    if(seen.has(key)){uncertain=true;break;}
    seen.add(key);path.unshift(current);
    if(current.serviceCode!==row.span.serviceCode)break;
    if(current.type?.toUpperCase()==='ENTRY'){entry=current;break;}
    const parent=parentKey(current);
    if(parent===null){if(current.refs?.length)uncertain=true;break;}
    const next=map.get(parent);
    if(!next){uncertain=true;break;}
    if(next.serviceCode!==row.span.serviceCode)break;
    current=next;
  }
  return {entry,path,uncertain};
}
export function linkedDestination(spans:NativeSpan[],row:Entry){
  const map=identityMap(spans);
  if(!map.get(row.key))return {name:'',ambiguous:true};
  const children=spans.filter(s=>s.type?.toUpperCase()==='ENTRY'&&parentKey(s)===row.key);
  const names=[...new Set(children.map(s=>s.serviceCode).filter(Boolean))];
  const ambiguous=children.some(s=>!map.get(spanKey(s))||!s.serviceCode)||names.length>1||
    spans.some(s=>s.type?.toUpperCase()==='ENTRY'&&(s.refs?.length??0)>1&&s.refs.some(ref=>JSON.stringify([ref.traceId,ref.parentSegmentId,ref.parentSpanId])===row.key));
  return {name:!ambiguous&&names.length===1?names[0]!:'',ambiguous};
}
export function matchesExit(row:Entry,spans:NativeSpan[],f:ExitFilters){
  const info=exitInfo(row.span);
  if(!filterEntries([row],f).length||
    (f.protocol&&f.protocol!=='ALL'&&info.protocol!==f.protocol)||
    (f.peer&&f.peer!==info.peer)||(f.host&&f.host.toLowerCase()!==info.host.toLowerCase())||
    (f.operation&&!info.operation.includes(f.operation))||
    (f.component&&f.component!==row.span.component)||(f.status&&f.status!==info.status))return false;
  if(f.association&&f.association!=='ALL'){
    const linked=!!linkedDestination(spans,row).name;
    if(linked!==(f.association==='linked'))return false;
  }
  return true;
}
export function targetKey(row:Entry,byOperation=false){
  const i=exitInfo(row.span);
  return JSON.stringify([i.protocol,i.host||i.peer,byOperation?i.method:'',byOperation?i.operation:'']);
}
export function summarizeExits(rows:Entry[],byOperation=false){
  const groups=new Map<string,Entry[]>();
  for(const row of rows){const k=targetKey(row,byOperation);const g=groups.get(k)??[];g.push(row);groups.set(k,g);}
  return [...groups].map(([key,members])=>{
    const i=exitInfo(members[0]!.span),times=members.map(e=>e.duration).sort((a,b)=>a-b);
    const errors=members.filter(e=>e.span.isError===true).length,unknown=members.filter(e=>typeof e.span.isError!=='boolean').length;
    return {key,protocol:i.protocol,target:i.host||i.peer||'未知目标',operation:byOperation?[i.method,i.operation].filter(Boolean).join(' '):'',count:times.length,avg:times.reduce((a,b)=>a+b,0)/times.length,p95:times[Math.ceil(times.length*.95)-1]!,max:times[times.length-1]!,errors,unknown,members};
  }).sort((a,b)=>b.max-a.max||b.count-a.count||a.key.localeCompare(b.key));
}
export function confirmExitTarget(row:Entry,spans:NativeSpan[],roster:readonly MetricService[]){
  const link=linkedDestination(spans,row);
  if(link.ambiguous)return undefined;
  // Linked Entry identifies a real service. For uninstrumented destinations,
  // only an exact virtual service name matching Peer is accepted.
  const matches=roster.filter(s=>link.name?s.name===link.name&&s.normal===true:!!row.span.peer&&s.name===row.span.peer&&s.normal===false);
  return matches.length===1?matches[0]:undefined;
}
export function relationSpecs(source:MetricService,target:MetricService):MetricSpec[]{
  if(!source.name||source.normal!==true||!target.name||typeof target.normal!=='boolean')return [];
  const entity={serviceName:source.name,normal:true,destServiceName:target.name,destNormal:target.normal};
  return [
    {title:'客户端请求量',expression:'service_relation_client_cpm',unit:'RPM',entity},
    {title:'客户端平均延迟',expression:'service_relation_client_resp_time',unit:'ms',entity},
    {title:'客户端延迟分位数',expression:"service_relation_client_percentile{p='50,95,99'}",unit:'ms',entity},
    {title:'客户端错误率',expression:'100 - service_relation_client_call_sla/100',unit:'%',entity},
  ];
}
