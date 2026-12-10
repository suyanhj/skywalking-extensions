// SPDX-License-Identifier: Apache-2.0
import {describe,it,expect} from 'vitest';
import type {NativeSpan} from '@/api/client';
import {entries} from './entry';
import {analyzeCalls,compareCalls,baselineChoices,recommendBaseline,instanceSamples,componentCoverage,callStatistics} from './analysis';
const scope={service:'app',startMs:0,endMs:1000000};
function span(p:Partial<NativeSpan>={}):NativeSpan{
  return {traceId:'t',segmentId:'s',spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',
    serviceInstanceName:'i',startTime:1000,endTime:2000,endpointName:'GET:/a',type:'Entry',
    layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[],...p};
}
function sql(id:number,start:number,end:number,error=false,p:Partial<NativeSpan>={}){
  return span({spanId:id,parentSpanId:0,startTime:start,endTime:end,type:'Exit',layer:'Database',
    component:'Mysql',endpointName:'SQL',peer:'db',isError:error,tags:[{key:'db.statement',value:'select ?'}],...p});
}
describe('call analysis',()=>{
  it('rolls up exact names across paths, preserves full crossing duration and filters response-only members',()=>{
    const root=span(),entry=entries([root],scope)[0]!;
    const a=analyzeCalls([root,sql(1,1100,1600),sql(2,1400,2400,true,{tags:[{key:'db.statement',value:'other'}]}),sql(3,2100,2500),sql(4,1700,1700,false,{endpointName:'zero'})],entry);
    const rows=callStatistics(a,entry,'name',true,false,true);
    expect(rows.find(g=>g.name==='SQL')).toMatchObject({count:2,total:1500,avg:750,max:1000,covered:900,percent:90,errors:1});
    expect(rows.find(g=>g.name==='zero')).toMatchObject({count:1,total:0,covered:0});
    expect(callStatistics(a,entry,'name',false,true,true)[0]).toMatchObject({count:3,total:1900});
    expect(callStatistics(a,entry,'path',true,false,true)).toHaveLength(3);
  });
  it('folds only numbered local JdkThreading wrappers by pool name and retains concrete members',()=>{
    const root=span(),entry=entries([root],scope)[0]!;
    const worker=(id:number,name:string,component='JdkThreading')=>span({spanId:id,parentSpanId:0,type:'Local',component,endpointName:name,startTime:1200,endTime:1300});
    const a=analyzeCalls([root,worker(1,'SwRunnableWrapper/BizEventExecutor-94'),worker(2,'SwRunnableWrapper/BizEventExecutor-129'),worker(3,'SwRunnableWrapper/OkHttp TaskRunner'),worker(4,'SwRunnableWrapper/BizEventExecutor-7','Other')],entry);
    const grouped=callStatistics(a,entry,'name',true,false,true);
    expect(grouped.find(g=>g.name==='SwRunnableWrapper/BizEventExecutor')).toMatchObject({count:2,total:200,covered:100});
    expect(grouped).toHaveLength(3);
    expect(callStatistics(a,entry,'name',true,false,false)).toHaveLength(4);
  });
  it('unions component coverage across distinct paths and excludes response tails',()=>{
    const root=span(),entry=entries([root],scope)[0]!;
    const a=analyzeCalls([root,sql(1,1100,1600),sql(2,1400,1900,false,{tags:[{key:'db.statement',value:'other'}]}),sql(3,1900,2400)],entry);
    expect(componentCoverage(a,entry)[0]).toMatchObject({name:'Mysql',count:3,comparable:3,covered:900});
  });
  it('separates cumulative time from response coverage and preserves errors',()=>{
    const root=span(),entry=entries([root],scope)[0]!;
    const a=analyzeCalls([root,sql(1,1100,1500),sql(2,1300,1700,true),sql(3,1900,2400)],entry);
    expect(a.groups[0]).toMatchObject({count:3,errors:1,total:1300,max:500,covered:700,after:1,serial:false});
    expect(a.internalErrors).toBe(1);
  });
  it('aligns across instance/trace IDs and separates different SQL text',()=>{
    const a=span(),b=span({traceId:'b',segmentId:'b',serviceInstanceName:'j'});
    const before=analyzeCalls([b,sql(1,1100,1200,false,{traceId:'b',segmentId:'b',serviceInstanceName:'j'})],entries([b],scope)[0]!);
    const now=analyzeCalls([a,sql(1,1100,1200),sql(2,1300,1500,true),sql(3,1600,1700,false,{tags:[{key:'db.statement',value:'other'}]})],entries([a],scope)[0]!);
    const diff=compareCalls(now,before);
    expect(diff.find(d=>d.state==='matched')).toMatchObject({delta:200,now:{count:2,errors:1},before:{count:1}});
    expect(diff.some(d=>d.state==='current-only')).toBe(true);
  });
  it('shows 30 additional SQL calls including a failure and the slowest member',()=>{
    const a=span(),b=span({traceId:'b',segmentId:'b'});
    const before=analyzeCalls([b,sql(1,1100,1110,false,{traceId:'b',segmentId:'b'})],entries([b],scope)[0]!);
    const calls=Array.from({length:31},(_,i)=>sql(i+1,1100+i*10,1110+i*10,i===29));
    calls[30]=sql(31,1400,1600);
    const now=analyzeCalls([a,...calls],entries([a],scope)[0]!);
    const d=compareCalls(now,before).find(d=>d.state==='matched')!;
    expect(d.now!.count-d.before!.count).toBe(30);
    expect(d.now!.errors).toBe(1);
    expect(d.now!.max).toBe(200);
    expect(d.now!.members[0]!.spanId).toBe(31);
  });
  it('never attributes ambiguous or orphan spans to an entry',()=>{
    const root=span(),entry=entries([root],scope)[0]!;
    expect(analyzeCalls([root,root,sql(1,1100,1200)],entry).entryResolved).toBe(false);
    const a=analyzeCalls([root,sql(1,1100,1200,false,{parentSpanId:99})],entry);
    expect(a.groups).toHaveLength(0);expect(a.warnings).toBe(1);
  });
  it('only suggests serial/retry with same parent and comparable time',()=>{
    const root=span(),entry=entries([root],scope)[0]!;
    const a=analyzeCalls([root,sql(1,1100,1200,true),sql(2,1200,1300),sql(3,1300,1400)],entry);
    expect(a.groups[0]).toMatchObject({serial:true,retryHint:true});
  });
});
describe('comparison sample',()=>{
  it('recommends a nearby successful median only with enough distinct samples',()=>{
    const current=entries([span()],scope)[0]!;
    const rows=entries([span({traceId:'a',endTime:1100}),span({traceId:'b',endTime:1300}),
      span({traceId:'c',endTime:1500}),span({traceId:'d',isError:true,endTime:1300}),
      span({traceId:'wrong',endpointName:'POST:/a'}),span({traceId:'far',startTime:400000,endTime:401000})],scope);
    const choices=baselineChoices(current,[...rows,...rows],0,1000000,'i');
    const rec=recommendBaseline(current,choices);
    expect(rec).toMatchObject({count:3,median:300,entry:{span:{traceId:'b'}}});
    expect(recommendBaseline(current,choices.slice(0,1)).entry).toBeNull();
    expect(instanceSamples([...choices,...choices])[0]?.count).toBe(5);
  });
});
