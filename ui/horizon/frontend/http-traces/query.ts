// SPDX-License-Identifier: Apache-2.0
import { bffClient } from '@/api/client';
import { MAX_RECORD_RANGE_MS } from '@/utils/recordTimeRange';
import type { NativeSpan } from '@/api/client';
import { entries, type Entry, type Scope } from './entry';
import { outboundEntries } from './outbound';

export interface Query extends Scope {
  layer:string;serviceId:string;traceId?:string;
  direction?:'outbound';
  order?:'BY_START_TIME'|'BY_DURATION';endpointId?:string;
  /** Only an exact Trace ID can omit the OAP time condition. */
  noTimeRange?:boolean;
}
export interface Sample {
  rows:Entry[];candidates:number;failed:number;hasNext:boolean;page:number;
  traces:Map<string,NativeSpan[]>;
}
export const PAGE_SIZE=20;

/** A no-window lookup has no metric/comparison time axis. Use a bounded
 *  context around the selected HTTP entry, never the current wall clock. */
export function entryContextQuery(q:Query,entry:Entry):Query{
  if(!q.noTimeRange)return q;
  const startMs=Math.max(1,entry.span.startTime-15*60000);
  const endMs=Math.min(startMs+MAX_RECORD_RANGE_MS,Math.max(startMs+1,entry.span.endTime+15*60000));
  return {...q,noTimeRange:false,startMs,endMs};
}

/** One actual OAP page, no global cap and no invented count. V1 rows are
 * segments: only display entries belonging to those segments, not unrelated
 * entries in the full trace. V2 returns full traces inline. */
export async function readPage(q:Query,page:number,current:()=>boolean,knownTraces?:Map<string,NativeSpan[]>,signal?:AbortSignal):Promise<Sample>{
  const validTime=q.noTimeRange
    ? !!q.traceId&&/^[^\s*?]+$/.test(q.traceId)
    : Number.isFinite(q.startMs)&&Number.isFinite(q.endMs)&&q.endMs>q.startMs&&q.endMs-q.startMs<=MAX_RECORD_RANGE_MS;
  if(!q.serviceId||!q.service||!q.layer||!validTime||
    !Number.isSafeInteger(page)||page<1)throw Error('Invalid service, time window or page.');
  const traces=new Map<string,NativeSpan[]>();
  const result:Sample={rows:[],candidates:0,failed:0,hasNext:false,page,traces};
  if(!current()||signal?.aborted)return result;
  const res=await bffClient.trace.list(q.layer,{
    source:'native',serviceId:q.serviceId,service:q.service,
    ...(q.noTimeRange?{}:{startMs:q.startMs,endMs:q.endMs}),traceId:q.traceId||undefined,
    endpointId:q.direction==='outbound'?undefined:q.endpointId||undefined,queryOrder:q.order==='BY_DURATION'?'BY_DURATION':'BY_START_TIME',
    pageNum:page,pageSize:PAGE_SIZE,
  },signal);
  if(!current()||signal?.aborted)return result;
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
    if(!current()||signal?.aborted)return result;
    if(traces.has(id))continue;
    const cached=knownTraces?.get(id);
    if(cached){traces.set(id,cached);continue;}
    try{
      const detail=await bffClient.trace.detail(id,'native',q.noTimeRange?undefined:{startMs:q.startMs,endMs:q.endMs,step:'MINUTE'},signal);
      if(!current()||signal?.aborted)return result;
      if(!detail.native?.reachable||!detail.native.spans.length){result.failed++;continue;}
      traces.set(id,detail.native.spans);
      if(q.noTimeRange)knownTraces?.set(id,detail.native.spans);
    }catch{if(!current()||signal?.aborted)return result;result.failed++;}
  }
  result.rows=(q.direction==='outbound'?outboundEntries:entries)([...traces.values()].flat(),q.noTimeRange?{service:q.service,startMs:-Infinity,endMs:Infinity}:q).filter(e=>{
    const keys=segments.get(e.span.traceId);
    return traces.has(e.span.traceId)&&!!keys&&(native.api==='queryTraces'||keys.has(e.span.segmentId));
  });
  if(q.order!=='BY_DURATION')result.rows.sort((a,b)=>b.span.startTime-a.span.startTime||b.duration-a.duration||a.key.localeCompare(b.key));
  return result;
}

/** A fixed-query HTTP entry cursor. OAP pages are candidates, not UI pages.
 * Retain matching entries and their traces only, in candidate scan order.
 * Previous pages and surplus entries need no additional OAP calls. */
export interface EntryPaging {
  nextCandidatePage:number; exhausted:boolean; candidates:number; failed:number;
  rows:Entry[]; seen:Set<string>; traces:Map<string,NativeSpan[]>;
}
export function createEntryPaging():EntryPaging{
  return {nextCandidatePage:1,exhausted:false,candidates:0,failed:0,rows:[],seen:new Set(),traces:new Map()};
}
export async function readEntryPage(q:Query,n:number,session:EntryPaging,
  matches:(entry:Entry,spans:NativeSpan[])=>boolean,current:()=>boolean,
  progress?:(session:EntryPaging)=>void,signal?:AbortSignal):Promise<Sample>{
  if(!Number.isSafeInteger(n)||n<1)throw Error('Invalid HTTP page.');
  const target=n*PAGE_SIZE;
  while(current()&&!signal?.aborted&&!session.exhausted&&session.rows.length<target){
    const batch=await readPage(q,session.nextCandidatePage,current,q.noTimeRange||q.direction==='outbound'?session.traces:undefined,signal);
    if(!current()||signal?.aborted)break;
    for(const entry of batch.rows){
      if(session.seen.has(entry.key))continue;
      const spans=batch.traces.get(entry.span.traceId)??[];
      if(!matches(entry,spans))continue;
      session.seen.add(entry.key);session.rows.push(entry);
      session.traces.set(entry.span.traceId,spans);
    }
    session.nextCandidatePage++;
    session.candidates+=batch.candidates;session.failed+=batch.failed;
    session.exhausted=!batch.hasNext;
    progress?.(session);
  }
  const rows=session.rows.slice((n-1)*PAGE_SIZE,target);
  // A UI page can span multiple candidate pages. Sort only within it;
  // never reorder already published pages or claim a global HTTP ranking.
  rows.sort(q.order==='BY_DURATION'
    ? (a,b)=>b.duration-a.duration||b.span.startTime-a.span.startTime||a.key.localeCompare(b.key)
    : (a,b)=>b.span.startTime-a.span.startTime||b.duration-a.duration||a.key.localeCompare(b.key));
  const traces=new Map<string,NativeSpan[]>();
  for(const e of rows){const spans=session.traces.get(e.span.traceId);if(spans)traces.set(e.span.traceId,spans);}
  return {rows,traces,page:n,candidates:session.candidates,failed:session.failed,
    hasNext:session.rows.length>target||!session.exhausted};
}
