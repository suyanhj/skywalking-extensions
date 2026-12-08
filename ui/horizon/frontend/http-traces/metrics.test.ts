// SPDX-License-Identifier: Apache-2.0
import { describe,expect,it,vi } from 'vitest';
import type { NativeSpan } from '@/api/client';
import type { ExpressionResult } from '@skywalking-horizon-ui/api-client';
vi.mock('@/api/client',()=>({bffClient:{}}));
import { metricSpecs,metricSeries } from './metrics';
import { parseShare,shareParams } from './share';
import type { Entry } from './entry';
const span={traceId:'t',segmentId:'s',spanId:0,serviceCode:'app',serviceInstanceName:'i',
  endpointName:'POST:/orders',startTime:120000,endTime:120263} as NativeSpan;
describe('metric scope and time',()=>{
  it('never reuses original service or unknown instance / endpoint',()=>{
    expect(metricSpecs({name:'other',normal:true},span,true,true)).toEqual([]);
    const specs=metricSpecs({name:'app',normal:true},span,false,false);
    expect(specs).toHaveLength(3);
    expect(specs.every(s=>!s.entity.endpointName&&!s.entity.serviceInstanceName)).toBe(true);
    const all=metricSpecs({name:'app',normal:true},span,true,true);
    expect(all.filter(s=>s.entity.endpointName)).toHaveLength(3);
    expect(all.filter(s=>s.entity.serviceInstanceName)).toHaveLength(6);
  });
  it('preserves zero, gaps and null, rejects bad timestamps',()=>{
    const result:ExpressionResult={type:'TIME_SERIES_VALUES',results:[{metric:{labels:[]},values:[
      {id:'120000',value:'0'},{id:'240000',value:'9'},{id:'180001',value:'999'},{id:'300000',value:null},
    ]}]};
    expect(metricSeries(result,120001,300000)[0]?.points).toEqual([[120000,0],[180000,null],[240000,9],[300000,null]]);
    expect(metricSeries({...result,type:'UNKNOWN'},120001,300000)).toEqual([]);
  });
});
describe('safe entry sharing',()=>{
  it('pins absolute window and exact identity, excluding untrusted values',()=>{
    const entry={span,method:'POST',route:'/orders?secret=1',duration:263,key:'e'} as Entry;
    const params=shareParams({layer:'general',serviceId:'a.1',service:'app',startMs:120000,endMs:300000},entry,
      {method:'POST',state:'SUCCESS',minMs:100,tagKey:'token',tagValue:'secret',route:'/secret',instance:'private'});
    expect(JSON.stringify(params)).not.toMatch(/secret|private|token/);
    expect(parseShare(params)).toMatchObject({startMs:120000,endMs:300000,traceId:'t',segmentId:'s',spanId:0,filters:{method:'POST',minMs:100}});
    expect(parseShare({...params,span:'-1'})).toBeNull();
    expect(parseShare({...params,to:'999999999'})).toBeNull();
    expect(parseShare({...params,service:['a','b']})).toBeNull();
  });
});
