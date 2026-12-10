// SPDX-License-Identifier: Apache-2.0
import type { Entry,Filters } from './entry';
import { MAX_RECORD_RANGE_MS } from '@/utils/recordTimeRange';
import type { Query } from './query';
export interface SharedEntry {
  layer:string;serviceId:string;startMs:number;endMs:number;
  traceId:string;segmentId:string;spanId:number;filters:Filters;
}
type Params=Record<string,unknown>;
const MAX_EPOCH=253402300799999;
const methods=new Set(['GET','HEAD','POST','PUT','PATCH','DELETE','OPTIONS','CONNECT','TRACE']);
const str=(v:unknown,max=512)=>typeof v==='string'&&v.length<=max&&v.trim()===v?v:'';
function integer(v:unknown):number|null{
  if(typeof v!=='string'||!/^\d+$/.test(v))return null;
  const n=Number(v);return Number.isSafeInteger(n)?n:null;
}
export function parseShare(params:Params):SharedEntry|null{
  const layer=str(params.layer),serviceId=str(params.service),traceId=str(params.trace),segmentId=str(params.segment);
  const startMs=integer(params.from),endMs=integer(params.to),spanId=integer(params.span);
  if(!layer||!serviceId||!traceId||!segmentId||startMs===null||endMs===null||spanId===null||
      startMs<1||endMs>MAX_EPOCH||endMs<=startMs||endMs-startMs>MAX_RECORD_RANGE_MS)return null;
  const method=str(params.method);
  const state=params.state==='ERROR'||params.state==='SUCCESS'?params.state:'ALL';
  const minimum=integer(params.min);
  const maximum=integer(params.max);
  return {layer,serviceId,startMs,endMs,traceId,segmentId,spanId,filters:{
    method:methods.has(method)?method:undefined,state,minMs:minimum??undefined,maxMs:maximum??undefined,
  }};
}
/** Only opaque IDs, time and allowlisted non-sensitive filters. Never copy
 * tag values, raw paths, instance names, credentials or current URL params. */
export function shareParams(q:Query,entry:Entry,filters:Filters):Record<string,string>{
  const params:Record<string,string>={layer:q.layer,service:q.serviceId,from:String(q.startMs),to:String(q.endMs),
    trace:entry.span.traceId,segment:entry.span.segmentId,span:String(entry.span.spanId)};
  if(filters.method&&methods.has(filters.method))params.method=filters.method;
  if(filters.state==='ERROR'||filters.state==='SUCCESS')params.state=filters.state;
  if(Number.isSafeInteger(filters.minMs)&&filters.minMs!>=0)params.min=String(filters.minMs);
  if(Number.isSafeInteger(filters.maxMs)&&filters.maxMs!>=0)params.max=String(filters.maxMs);
  return params;
}
