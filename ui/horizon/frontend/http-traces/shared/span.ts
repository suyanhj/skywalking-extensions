// SPDX-License-Identifier: Apache-2.0
import type { NativeSpan } from '@/api/client';

export interface Scope {
  service: string;
  startMs: number;
  endMs: number;
}
export interface Filters {
  method?: string;
  route?: string;
  instance?: string;
  state?: 'ALL' | 'ERROR' | 'SUCCESS';
  minMs?: number;
  maxMs?: number;
  tagKey?: string;
  tagValue?: string;
}
export interface Entry {
  key: string;
  span: NativeSpan;
  method: string;
  route: string;
  duration: number;
}
export const spanKey = (s: NativeSpan) => JSON.stringify([s.traceId, s.segmentId, s.spanId]);
const methods = /^(GET|HEAD|POST|PUT|PATCH|DELETE|OPTIONS|CONNECT|TRACE)$/;
function tag(s: NativeSpan, key: string): string {
  return s.tags?.find(t => t.key === key)?.value ?? '';
}
export function entries(spans: NativeSpan[], scope: Scope): Entry[] {
  const result = new Map<string, Entry>();
  for (const s of spans) {
    if (s.type?.toUpperCase() !== 'ENTRY' || s.layer?.toUpperCase() !== 'HTTP' ||
        s.serviceCode !== scope.service || !s.traceId || !s.segmentId ||
        !Number.isFinite(s.spanId) || !Number.isFinite(s.startTime) || !Number.isFinite(s.endTime) ||
        s.endTime < s.startTime || s.startTime < scope.startMs || s.startTime > scope.endMs) continue;
    const prefix = /^(GET|HEAD|POST|PUT|PATCH|DELETE|OPTIONS|CONNECT|TRACE):(.+)$/i.exec(s.endpointName ?? '');
    const tagged = (tag(s, 'http.method') || tag(s, 'http.request.method')).toUpperCase();
    const fromName = prefix?.[1]?.toUpperCase() ?? '';
    // Do not guess when instrumentation reports conflicting methods.
    const method = tagged && (!methods.test(tagged) || (fromName && tagged !== fromName))
      ? '' : tagged || fromName;
    const route = prefix?.[2] ?? s.endpointName ?? '';
    const key = spanKey(s);
    if (!result.has(key)) result.set(key, { key, span: s, method, route, duration: s.endTime - s.startTime });
  }
  return [...result.values()].sort((a, b) => b.duration - a.duration || b.span.startTime - a.span.startTime || a.key.localeCompare(b.key));
}
export function filterEntries(rows: Entry[], filters: Filters): Entry[] {
  return rows.filter(e =>
    (!filters.method || e.method === filters.method) &&
    (!filters.route || e.route === filters.route) &&
    (!filters.instance || e.span.serviceInstanceName === filters.instance) &&
    (!filters.state || filters.state === 'ALL' || e.span.isError === (filters.state === 'ERROR')) &&
    (filters.minMs === undefined || e.duration >= filters.minMs) &&
    (filters.maxMs === undefined || e.duration <= filters.maxMs) &&
    (!filters.tagKey || e.span.tags?.some(t => t.key === filters.tagKey && t.value === filters.tagValue)));
}
export function parentKey(s: NativeSpan): string | null {
  if (s.parentSpanId >= 0) return JSON.stringify([s.traceId, s.segmentId, s.parentSpanId]);
  // Multiple refs do not prove a unique parent. Keep the span visible but
  // do not include it in a particular entry's coverage.
  if (s.refs?.length === 1) {
    const ref = s.refs[0]!;
    return JSON.stringify([ref.traceId, ref.parentSegmentId, ref.parentSpanId]);
  }
  return null;
}
export function descendants(spans: NativeSpan[], entry: Entry): NativeSpan[] {
  const children = new Map<string, NativeSpan[]>();
  for (const span of spans) {
    const parent = parentKey(span);
    if (parent === null) continue;
    const bucket = children.get(parent) ?? [];
    bucket.push(span);
    children.set(parent, bucket);
  }
  const seen = new Set([entry.key]);
  const result: NativeSpan[] = [];
  const pending = [...(children.get(entry.key) ?? [])];
  while (pending.length) {
    const span = pending.pop()!;
    const key = spanKey(span);
    if (seen.has(key)) continue;
    seen.add(key);
    result.push(span);
    for (const child of children.get(key) ?? []) pending.push(child);
  }
  return result.sort((a,b) => a.startTime-b.startTime || spanKey(a).localeCompare(spanKey(b)));
}
export function coverage(spans: NativeSpan[], entry: Entry) {
  const children = descendants(spans, entry);
  const intervals: [number, number][] = [];
  let excluded = 0;
  for (const s of children) {
    // Conservative: only the same segment shares a confirmed clock here.
    if (s.segmentId !== entry.span.segmentId || s.serviceCode !== entry.span.serviceCode ||
        s.serviceInstanceName !== entry.span.serviceInstanceName ||
        !Number.isFinite(s.startTime) || !Number.isFinite(s.endTime) || s.endTime < s.startTime) {
      excluded++;
      continue;
    }
    const left = Math.max(entry.span.startTime, s.startTime);
    const right = Math.min(entry.span.endTime, s.endTime);
    if (right > left) intervals.push([left, right]);
  }
  intervals.sort((a,b) => a[0]-b[0]);
  let covered = 0;
  let end = entry.span.startTime;
  for (const [left,right] of intervals) {
    covered += Math.max(0, right - Math.max(end, left));
    end = Math.max(end,right);
  }
  const keys = new Set(spans.map(spanKey));
  const uncertain = spans.filter(s => {
    const parent = parentKey(s);
    return (s.refs?.length ?? 0) > 1 || (parent !== null && !keys.has(parent));
  }).length;
  return { covered, uncovered: entry.duration - covered, excluded, uncertain };
}
