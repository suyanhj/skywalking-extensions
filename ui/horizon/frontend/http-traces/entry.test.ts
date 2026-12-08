// SPDX-License-Identifier: Apache-2.0
import { describe, expect, it } from 'vitest';
import type { NativeSpan } from '@/api/client';
import { coverage, entries, filterEntries, descendants } from './entry';
import { forest, timelineRows, maxDuration } from './timeline';
function span(overrides: Partial<NativeSpan> = {}): NativeSpan {
  return {traceId:'t',segmentId:'s',spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',
    serviceInstanceName:'i',startTime:0,endTime:1000,endpointName:'POST:/orders',
    type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[],...overrides};
}
const scope = {service:'app',startMs:0,endMs:10000};
describe('HTTP entry analysis', () => {
  it('ranks the entry duration rather than background or downstream spans', () => {
    const a=span({endTime:263});
    const b=span({segmentId:'s2',endTime:800});
    const rows=entries([a,b,span({spanId:1,type:'Local',endTime:300000}),
      span({spanId:2,type:'Exit',endTime:9000}),span({segmentId:'s3',serviceCode:'other'})],scope);
    expect(rows.map(x=>x.duration)).toEqual([800,263]);
  });
  it('applies method, route, state and tags to the same entry and retains repeated entries', () => {
    const a=span({tags:[{key:'k',value:'v'}]});
    const b=span({spanId:1,endpointName:'GET:/orders',isError:true});
    const rows=entries([a,b,a,span({spanId:2,type:'Exit',isError:true})],scope);
    expect(rows).toHaveLength(2);
    expect(filterEntries(rows,{method:'POST',state:'ERROR'})).toHaveLength(0);
    expect(filterEntries(rows,{method:'POST',tagKey:'k',tagValue:'v'})).toHaveLength(1);
    expect(filterEntries(rows,{method:'GET',tagKey:'k',tagValue:'v'})).toHaveLength(0);
  });
  it('rejects unknown protocol, invalid time and other service', () => {
    expect(entries([span({layer:''}),span({startTime:10001,endTime:11000}),
      span({endTime:-1}),span({serviceCode:'other'})],scope)).toEqual([]);
  });
  it('unions overlapping same-segment children and excludes uncertain clocks', () => {
    const a=span();
    const data=[a,span({spanId:1,parentSpanId:0,type:'Local',startTime:100,endTime:500}),
      span({spanId:2,parentSpanId:0,type:'Exit',startTime:300,endTime:700}),
      span({spanId:3,parentSpanId:0,type:'Local',startTime:1000,endTime:300000}),
      span({segmentId:'orphan',spanId:0,parentSpanId:9,type:'Local'})];
    const entry=entries([a],scope)[0]!;
    expect(descendants(data,entry)).toHaveLength(3);
    expect(coverage(data,entry)).toEqual({covered:600,uncovered:400,excluded:0,uncertain:1});
  });
  it('does not infer a method from conflicting evidence', () => {
    expect(entries([span({tags:[{key:'http.method',value:'GET'}]})],scope)[0]!.method).toBe('');
  });
});

describe('response timeline',()=>{
  it('folds adjacent siblings but preserves errors and the complete response-after branch',()=>{
    const a=span();
    const first=span({spanId:1,parentSpanId:0,type:'Exit',endpointName:'SQL',startTime:10,endTime:20});
    const second=span({spanId:2,parentSpanId:0,type:'Exit',endpointName:'SQL',startTime:30,endTime:60});
    const bad=span({spanId:3,parentSpanId:0,type:'Exit',endpointName:'SQL',startTime:70,endTime:90});
    const error=span({spanId:4,parentSpanId:3,type:'Local',isError:true,startTime:75,endTime:80});
    const after=span({spanId:5,parentSpanId:0,type:'Local',startTime:1001,endTime:300000});
    const root=forest([a,first,second,bad,error,after]);
    const entry=entries([a],scope)[0]!;
    const rows=timelineRows(root,entry,false,true,new Set());
    const group=rows.find(r=>r.group)!;
    expect(group.members).toHaveLength(2);
    expect(maxDuration(group)).toBe(30);
    expect(rows.some(r=>r.members.some(n=>n.span.spanId===4))).toBe(true);
    expect(rows.some(r=>r.members.some(n=>n.span.spanId===5))).toBe(false);
    expect(timelineRows(root,entry,true,true,new Set()).some(r=>r.members.some(n=>n.span.spanId===5))).toBe(true);
    expect(timelineRows(root,entry,false,true,new Set([group.key])).filter(r=>r.key.endsWith('/member'))).toHaveLength(2);
  });
  it('keeps invalid and ambiguous references in full view',()=>{
    const a=span();
    const missing=span({spanId:1,parentSpanId:999,type:'Local'});
    const cycle=span({spanId:2,parentSpanId:2,type:'Local'});
    const entry=entries([a],scope)[0]!;
    const rows=timelineRows(forest([a,missing,cycle]),entry,true,true,new Set());
    expect(rows).toHaveLength(3);
    expect(rows.filter(r=>r.members[0]!.warning)).toHaveLength(2);
  });
});
