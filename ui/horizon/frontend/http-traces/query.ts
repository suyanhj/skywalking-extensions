// SPDX-License-Identifier: Apache-2.0
import { bffClient } from '@/api/client';
import type { NativeSpan } from '@/api/client';
import { entries, type Entry, type Scope } from './entry';

export interface Query extends Scope {
  layer:string;serviceId:string;traceId?:string;
  order?:'BY_START_TIME'|'BY_DURATION';endpointId?:string;
}
export interface Sample {
  rows:Entry[];candidates:number;failed:number;hasNext:boolean;page:number;
  traces:Map<string,NativeSpan[]>;
}
export const PAGE_SIZE=20;

/** One actual OAP page, no global cap and no invented count. V1 rows are
 * segments: only display entries belonging to those segments, not unrelated
 * entries in the full trace. V2 returns full traces inline. */
export async function readPage(q:Query,page:number,current:()=>boolean):Promise<Sample>{
  if(!q.serviceId||!q.service||!q.layer||!Number.isFinite(q.startMs)||
    !Number.isFinite(q.endMs)||q.endMs<=q.startMs||q.endMs-q.startMs>3600000||
    !Number.isSafeInteger(page)||page<1)throw Error('Invalid service, time window or page.');
  const traces=new Map<string,NativeSpan[]>();
  const result:Sample={rows:[],candidates:0,failed:0,hasNext:false,page,traces};
  if(!current())return result;
  const res=await bffClient.trace.list(q.layer,{
    source:'native',serviceId:q.serviceId,service:q.service,
    startMs:q.startMs,endMs:q.endMs,traceId:q.traceId||undefined,
    endpointId:q.endpointId||undefined,queryOrder:q.order==='BY_DURATION'?'BY_DURATION':'BY_START_TIME',
    pageNum:page,pageSize:PAGE_SIZE,
  });
  if(!current())return result;
  const native=res.native;
  if(!native?.reachable)throw Error(native?.error||'Native trace store unavailable.');
  result.candidates=native.traces.length;
  result.hasNext=native.hasNext;
  const segments=new Map<string,Set<string>>();
  for(const row of native.traces){
    for(const id of row.traceIds){
      if(!id||(q.traceId&&id!==q.traceId))continue;
      const keys=segments.get(id)??new Set<string>();keys.add(row.segmentId);segments.set(id,keys);
      if(row.spans?.length)traces.set(id,row.spans);
    }
  }
  for(const id of segments.keys()){
    if(!current())return result;
    if(traces.has(id))continue;
    try{
      const detail=await bffClient.trace.detail(id,'native',{startMs:q.startMs,endMs:q.endMs,step:'MINUTE'});
      if(!current())return result;
      if(!detail.native?.reachable||!detail.native.spans.length){result.failed++;continue;}
      traces.set(id,detail.native.spans);
    }catch{result.failed++;}
  }
  result.rows=entries([...traces.values()].flat(),q).filter(e=>{
    const keys=segments.get(e.span.traceId);
    return traces.has(e.span.traceId)&&!!keys&&(native.api==='queryTraces'||keys.has(e.span.segmentId));
  });
  if(q.order!=='BY_DURATION')result.rows.sort((a,b)=>b.span.startTime-a.span.startTime||b.duration-a.duration||a.key.localeCompare(b.key));
  return result;
}
