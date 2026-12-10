// SPDX-License-Identifier: Apache-2.0
import { describe,expect,it,vi } from 'vitest';
import type { NativeSpan } from '@/api/client';
import type { ExpressionResult } from '@skywalking-horizon-ui/api-client';
vi.mock('@/api/client',()=>({bffClient:{}}));
import { metricSpecs,metricSeries,instanceComparisonSpecs,combineInstanceMetrics,metricContextQuery,responseBuckets,threadPoolCards,dependencyCandidates,confirmDependency,dependencyMetricSpecs,instanceHealthSpecs,datasourceCards,groupedMetricCards,type MetricCard } from './metrics';
import { parseShare,shareParams } from './share';
import type { Entry } from './entry';
const span={traceId:'t',segmentId:'s',spanId:0,serviceCode:'app',serviceInstanceName:'i',
  endpointName:'POST:/orders',startTime:120000,endTime:120263} as NativeSpan;
describe('metric scope and time',()=>{
  it('groups same-unit JVM metrics without replacing gaps, missing samples or errors',()=>{
    const specs=[...metricSpecs({name:'app',normal:true},span,false,true).filter(s=>s.entity.serviceInstanceName),
      ...instanceHealthSpecs({name:'app',normal:true},span).filter(s=>!s.expression.startsWith('service_instance_'))];
    const cards:MetricCard[]=specs.map(spec=>({spec,series:[{name:'1',points:[[120000,0],[180000,null]]}]}));
    const heapMax=cards.find(c=>c.spec.expression==='instance_jvm_memory_heap_max/1048576')!;
    heapMax.series=[];heapMax.error='not reported';
    const grouped=groupedMetricCards('jvm',cards);
    expect(grouped).toHaveLength(6);
    const memory=grouped.find(c=>c.spec.title==='JVM 内存')!;
    expect(memory.series.map(s=>s.name)).toEqual(['Heap','Non-heap','Non-heap 上限']);
    expect(memory.series[0]?.points).toEqual([[120000,0],[180000,null]]);
    expect(memory.error).toContain('Heap 上限：not reported');
    expect(grouped.find(c=>c.spec.title==='GC 次数')?.spec.unit).toBe('次');
    expect(grouped.find(c=>c.spec.title==='GC 耗时')?.spec.unit).toBe('ms');
    expect(cards.find(c=>c.spec.expression==='instance_jvm_memory_heap/1048576')?.series[0]?.name).toBe('1');
  });
  it('combines virtual metric charts without discarding percentile labels',()=>{
    const svc={id:'db',name:'db:3306',normal:false};
    const make=(kind:'database'|'cache'|'mq'):MetricCard[]=>dependencyMetricSpecs(kind,svc).map(spec=>({spec,series:[{name:spec.expression.includes('_percentile')?'p=95':'1',points:[[120000,7]]}]}));
    expect(groupedMetricCards('cache',make('cache'))).toHaveLength(6);
    expect(groupedMetricCards('mq',make('mq'))).toHaveLength(3);
    const db=groupedMetricCards('database',make('database'));
    expect(db).toHaveLength(3);
    expect(db.find(c=>c.spec.title==='数据库 · 响应延迟')?.series.map(s=>s.name)).toEqual(['平均','分位数 · p=95']);
  });
  it('discovers only linked dependencies and requires exact layer catalogue identity',()=>{
    const entry={span,key:JSON.stringify(['t','s',0]),method:'POST',route:'/orders',duration:263};
    const exit=(id:number,layer:string,peer:string,parent=0):NativeSpan=>({...span,spanId:id,parentSpanId:parent,layer,peer,type:'Exit',refs:[]});
    const deps=dependencyCandidates([span,exit(1,'Database','db:3306'),exit(2,'Database','db:3306'),
      exit(3,'Cache','redis:6379'),exit(4,'MQ','broker:9092'),exit(5,'Database','unrelated:3306',999),
      exit(6,'HTTP','not-a-database')],entry);
    expect(deps).toEqual([{kind:'cache',name:'redis:6379',count:1},{kind:'database',name:'db:3306',count:2},{kind:'mq',name:'broker:9092',count:1}]);
    const db=deps[1]!,svc={id:'db',name:'db:3306',normal:false};
    expect(confirmDependency(db,[{...svc,name:'db:3307'}, {...svc,normal:true}])).toBeUndefined();
    expect(confirmDependency(db,[svc,{...svc,id:'duplicate'}])).toBeUndefined();
    expect(confirmDependency(db,[svc])).toEqual(svc);
    expect(dependencyMetricSpecs('database',svc).map(s=>s.expression)).toEqual(['database_access_cpm','database_access_resp_time','database_access_sla/100',"database_access_percentile{p='50,75,90,95,99'}"]);
    expect(dependencyMetricSpecs('cache',svc)).toHaveLength(12);
    expect(dependencyMetricSpecs('mq',svc)).toHaveLength(6);
    expect(dependencyMetricSpecs('database',{...svc,normal:true})).toEqual([]);
    expect(instanceHealthSpecs({name:'app',normal:true},span).some(s=>s.expression==='instance_jvm_thread_blocked_state_thread_count')).toBe(true);
  });
  it('groups official datasource name/status labels by pool',()=>{
    const spec={title:'连接池',expression:'meter_datasource',unit:'连接',entity:{serviceName:'app',normal:true,serviceInstanceName:'i'}};
    const row=(name:string,status:string,value:string)=>({metric:{labels:[{key:'name',value:name},{key:'status',value:status}]},values:[{id:'120000',value}]});
    const result:ExpressionResult={type:'TIME_SERIES_VALUES',results:[row('a','active','2'),row('a','idle','0'),row('b','active','3'),row('b','unknown','-1')]};
    const data=datasourceCards(spec,result,120000,180000);
    expect(data.pools.get('a')?.[0]?.series.map(s=>s.name)).toEqual(['active','idle']);
    expect(data.pools.get('b')?.[0]?.series.map(s=>s.name)).toEqual(['active']);
  });
  it('anchors metrics to a fixed twenty-minute window regardless of search size, no-time lookup or long trace tail',()=>{
    const q={layer:'general',serviceId:'a.1',service:'app',startMs:1,endMs:86400000,traceId:'t',noTimeRange:true};
    const response={...span,startTime:3600123,endTime:3600123+3000000};
    expect(metricContextQuery(q,response)).toMatchObject({startMs:3000123,endMs:4200123,noTimeRange:false});
    expect(metricContextQuery({...q,noTimeRange:false,startMs:3500000},response)).toEqual(metricContextQuery(q,response));
    expect(responseBuckets(3000123,4200123,response.startTime,response.endTime)).toEqual({from:10,to:20,startVisible:true,endVisible:false});
    expect(responseBuckets(3000123,4200123,response.startTime,response.startTime+200)).toEqual({from:10,to:10,startVisible:true,endVisible:true});
    expect(responseBuckets(3000123,4200123,4300000,4400000)).toBeNull();
  });
  it('separates pool names and quantities, preserves zero and ignores unavailable gauges',()=>{
    const spec={title:'线程池',expression:'meter_thread_pool',unit:'',entity:{serviceName:'app',normal:true,serviceInstanceName:'i'}};
    const row=(pool:string,type:string,value:string)=>({metric:{labels:[{key:'pool_name',value:pool},{key:'metric_type',value:type}]},values:[{id:'120000',value}]});
    const result:ExpressionResult={type:'TIME_SERIES_VALUES',results:[
      row('spring:BizEvent','active_size','3'),row('spring:BizEvent','queue_size','0'),
      row('spring:BizEvent','queue_capacity','-1'),row('spring:Other','pool_size','8'),
      row('spring:Other','task_count','100'),row('spring:Other','unknown','9')]};
    const data=threadPoolCards(spec,result,120000,180000);
    expect([...data.pools.keys()]).toEqual(['spring:BizEvent','spring:Other']);
    expect(data.pools.get('spring:BizEvent')?.map(c=>c.series.map(s=>s.name))).toEqual([['active_size'],['queue_size']]);
    expect(data.pools.get('spring:BizEvent')?.[1]?.series[0]?.points[0]).toEqual([120000,0]);
    expect(data.pools.get('spring:Other')?.map(c=>c.series.map(s=>s.name))).toEqual([['pool_size'],['task_count']]);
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
