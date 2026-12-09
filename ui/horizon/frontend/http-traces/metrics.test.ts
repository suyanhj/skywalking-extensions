// SPDX-License-Identifier: Apache-2.0
import { describe,expect,it,vi } from 'vitest';
import type { NativeSpan } from '@/api/client';
import type { ExpressionResult } from '@skywalking-horizon-ui/api-client';
vi.mock('@/api/client',()=>({bffClient:{}}));
import { metricSpecs,metricSeries,instanceComparisonSpecs,combineInstanceMetrics,metricContextQuery,responseBuckets } from './metrics';
import { parseShare,shareParams } from './share';
import type { Entry } from './entry';
const span={traceId:'t',segmentId:'s',spanId:0,serviceCode:'app',serviceInstanceName:'i',
  endpointName:'POST:/orders',startTime:120000,endTime:120263} as NativeSpan;
describe('metric scope and time',()=>{
  it('anchors metrics to a fixed ten-minute window regardless of search size, no-time lookup or long trace tail',()=>{
    const q={layer:'general',serviceId:'a.1',service:'app',startMs:1,endMs:86400000,traceId:'t',noTimeRange:true};
    const response={...span,startTime:3600123,endTime:3600123+3000000};
    expect(metricContextQuery(q,response)).toMatchObject({startMs:3300123,endMs:3900123,noTimeRange:false});
    expect(metricContextQuery({...q,noTimeRange:false,startMs:3500000},response)).toEqual(metricContextQuery(q,response));
    expect(responseBuckets(3300123,3900123,response.startTime,response.endTime)).toEqual({from:5,to:10,startVisible:true,endVisible:false});
    expect(responseBuckets(3300123,3900123,response.startTime,response.startTime+200)).toEqual({from:5,to:5,startVisible:true,endVisible:true});
    expect(responseBuckets(3300123,3900123,4200000,4300000)).toBeNull();
  });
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

describe('instance metric comparison',()=>{
  it('only queries catalog-confirmed peers in the same service',()=>{
    const svc={name:'app',normal:true};
    expect(instanceComparisonSpecs(svc,'a','b',['a'])).toEqual([]);
    expect(instanceComparisonSpecs(svc,'a','a',['a'])).toEqual([]);
    const pairs=instanceComparisonSpecs(svc,'a','b',['a','b','c']);
    expect(pairs).toHaveLength(4);
    expect(pairs.flat()).toHaveLength(8);
    expect(pairs.every(pair=>pair.map(s=>s.entity.serviceInstanceName).join(',')==='a,b')).toBe(true);
    expect(pairs.flat().every(s=>s.entity.serviceName==='app')).toBe(true);
    const pair=pairs[0]!;
    const combined=combineInstanceMetrics([{spec:pair[0]!,series:[{name:'1',points:[[120000,0]]}]},
      {spec:pair[1]!,series:[],error:'unavailable'}]);
    expect(combined).toMatchObject({series:[{name:'a',points:[[120000,0]]}],error:'b: unavailable'});
  });
});
