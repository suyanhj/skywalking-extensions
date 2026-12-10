// SPDX-License-Identifier: Apache-2.0
import type {NativeSpan} from '@/api/client';
import {type Entry,type Filters,filterEntries} from '../shared/span';
import {exitInfo,linkedDestination,type Protocol} from '../shared/exit';

export interface ExitFilters extends Filters {
  protocol?:Protocol|'ALL';peer?:string;host?:string;operation?:string;
  component?:string;status?:string;association?:'ALL'|'linked'|'unconfirmed';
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
