// SPDX-License-Identifier: Apache-2.0
import { bffClient } from '@/api/client';
import type { NativeSpan } from '@/api/client';
import { entries, type Entry, type Scope } from './entry';

export interface Query extends Scope {
  layer: string;
  serviceId: string;
  traceId?: string;
}
export interface Sample {
  rows: Entry[];
  candidates: number;
  failed: number;
  capped: boolean;
  traces: Map<string, NativeSpan[]>;
}
export const MAX_CANDIDATES = 20;

/** Explicit bounded candidate inspection, not an exact global HTTP rank.
 * Reuse the authenticated native Horizon API. Never use a broad OAP query
 * with a missing service, never send entry-duration predicates to segment queries. */
export async function readSample(q: Query, current: () => boolean): Promise<Sample> {
  if (!q.serviceId || !q.service || !q.layer || !Number.isFinite(q.startMs) ||
      !Number.isFinite(q.endMs) || q.endMs <= q.startMs || q.endMs-q.startMs > 60*60_000) {
    throw new Error('Select a service and a time window of at most 60 minutes.');
  }
  const traces = new Map<string, NativeSpan[]>();
  const sample: Sample = {rows:[],candidates:0,failed:0,capped:false,traces};
  const res = await bffClient.trace.list(q.layer,{
    source:'native',serviceId:q.serviceId,service:q.service,
    startMs:q.startMs,endMs:q.endMs,traceId:q.traceId || undefined,
    queryOrder:'BY_START_TIME',pageNum:1,pageSize:MAX_CANDIDATES,
  });
  if (!current()) return sample;
  if (!res.native) throw new Error('Native trace store is unavailable for this layer.');
  if (!res.native.reachable) throw new Error(res.native.error || 'Native trace query failed.');
  const ids = [...new Set(res.native.traces.flatMap(row=>row.traceIds).filter(Boolean))];
  sample.candidates = Math.min(ids.length,MAX_CANDIDATES);
  sample.capped = res.native.hasNext || ids.length>MAX_CANDIDATES;
  for (const id of ids.slice(0,MAX_CANDIDATES)) {
    if (!current()) return sample;
    // Even v2 inline results are not assumed to contain the complete detail.
    try {
      const detail = await bffClient.trace.detail(id,'native',{startMs:q.startMs,endMs:q.endMs,step:'MINUTE'});
      if (!current()) return sample;
      if (!detail.native?.reachable || !detail.native.spans.length) {
        sample.failed++;
        continue;
      }
      traces.set(id,detail.native.spans);
    } catch {
      sample.failed++;
    }
  }
  sample.rows=entries([...traces.values()].flat(),q);
  return sample;
}
