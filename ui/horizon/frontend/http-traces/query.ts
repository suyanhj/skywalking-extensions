// SPDX-License-Identifier: Apache-2.0
import { bffClient } from '@/api/client';
import type { NativeSpan } from '@/api/client';
import { entries, type Entry, type Scope } from './entry';

export interface Query extends Scope {
  layer: string;
  serviceId: string;
  traceId?: string;
  // Explicit candidate-only sampling options; never a global HTTP rank.
  limit?: 20 | 60 | 100;
  order?: 'BY_START_TIME' | 'BY_DURATION';
  endpointId?: string;
}
export interface Sample {
  rows: Entry[];
  candidates: number;
  failed: number;
  capped: boolean;
  pages: number;
  traces: Map<string, NativeSpan[]>;
}
export const DEFAULT_CANDIDATES = 20;
const PAGE_SIZE=20;
const allowedLimits=new Set([20,60,100]);

/** Bounded sequential candidate inspection, not an exact global HTTP rank.
 * Keep all traffic on Horizon's authenticated API. Candidate ordering and
 * endpointId are OAP segment/trace-level, never entry-level predicates. */
export async function readSample(q: Query, current: () => boolean): Promise<Sample> {
  if (!q.serviceId || !q.service || !q.layer || !Number.isFinite(q.startMs) ||
      !Number.isFinite(q.endMs) || q.endMs <= q.startMs || q.endMs-q.startMs > 60*60_000) {
    throw new Error('Select a service and a time window of at most 60 minutes.');
  }
  const limit=q.traceId?DEFAULT_CANDIDATES:(allowedLimits.has(q.limit??0)?q.limit!:DEFAULT_CANDIDATES);
  const traces = new Map<string, NativeSpan[]>();
  const sample: Sample = {rows:[],candidates:0,failed:0,capped:false,pages:0,traces};
  const ids=new Set<string>();
  // Page cap bounds calls even if many pages contain duplicate trace IDs.
  for(let pageNum=1;pageNum<=limit/PAGE_SIZE;pageNum++){
    if(!current())return sample;
    const res = await bffClient.trace.list(q.layer,{
      source:'native',serviceId:q.serviceId,service:q.service,
      startMs:q.startMs,endMs:q.endMs,traceId:q.traceId || undefined,
      endpointId:q.endpointId || undefined,
      queryOrder:q.order==='BY_DURATION'?'BY_DURATION':'BY_START_TIME',pageNum,pageSize:PAGE_SIZE,
    });
    if(!current())return sample;
    if(!res.native)throw new Error('Native trace store is unavailable for this layer.');
    if(!res.native.reachable)throw new Error(res.native.error||'Native trace query failed.');
    sample.pages++;
    const pageIds=res.native.traces.flatMap(row=>row.traceIds).filter(id=>!!id&&(!q.traceId||id===q.traceId));
    for(const id of pageIds)ids.add(id);
    sample.capped=res.native.hasNext||ids.size>limit;
    if(!res.native.hasNext||ids.size>=limit||q.traceId)break;
  }
  sample.candidates=Math.min(ids.size,limit);
  for(const id of [...ids].slice(0,limit)){
    if(!current())return sample;
    try{
      const detail=await bffClient.trace.detail(id,'native',{startMs:q.startMs,endMs:q.endMs,step:'MINUTE'});
      if(!current())return sample;
      if(!detail.native?.reachable||!detail.native.spans.length){
        sample.failed++;continue;
      }
      // Keep full returned detail, but only rank entry identities whose
      // trace is actually available for selection in this sample.
      traces.set(id,detail.native.spans);
    }catch{sample.failed++;}
  }
  sample.rows=entries([...traces.values()].flat(),q).filter(e=>traces.has(e.span.traceId)&&(!q.traceId||e.span.traceId===q.traceId));
  return sample;
}
