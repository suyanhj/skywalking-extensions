// SPDX-License-Identifier: Apache-2.0
import {describe,it,expect} from 'vitest';
import type {NativeSpan} from '@/api/client';
import {entries} from '../shared/span';
import {childMatch,emptyChildFilter,linkedCalls,compareCohorts} from './cohorts';
const scope={service:'app',startMs:0,endMs:100000};
function span(p:Partial<NativeSpan>={}):NativeSpan{return {traceId:'t',segmentId:'s',spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',serviceInstanceName:'i',startTime:1000,endTime:2000,endpointName:'GET:/a',type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[],...p};}
describe('child query',()=>{
  it('distinguishes child failure from a successful entry with internal failure, including asynchronous tails',()=>{
    for(const status of [false,true,undefined]){
      const root=span();Object.assign(root,{isError:status});
      const e=entries([root],scope)[0]!;
      const failed=span({spanId:1,parentSpanId:0,isError:true,startTime:2100,endTime:2200});
      const ok=span({spanId:2,parentSpanId:0,isError:false});
      const orphan=span({spanId:3,parentSpanId:99,isError:true});
      const calls=linkedCalls([root,failed,ok,orphan],e).calls;
      expect(childMatch(calls,e,{...emptyChildFilter(),error:true})).toEqual([failed]);
      expect(childMatch(calls,e,{...emptyChildFilter(),entrySuccess:true})).toEqual(status===false?[failed]:[]);
      expect(childMatch(calls,e,{...emptyChildFilter(),error:true,entrySuccess:true})).toEqual(status===false?[failed]:[]);
      expect(childMatch([ok],e,{...emptyChildFilter(),error:true})).toEqual([]);
    }
  });
  it('requires service and duration on the same confirmed call',()=>{
    const root=span(),e=entries([root],scope)[0]!;
    const payment=span({spanId:1,parentSpanId:0,serviceCode:'payment',endTime:1080,isError:true});
    const stock=span({spanId:2,parentSpanId:0,serviceCode:'stock',endTime:1900});
    const orphan=span({spanId:3,parentSpanId:99,serviceCode:'payment',endTime:1990});
    const linked=linkedCalls([root,payment,stock,orphan],e);
    expect(linked.uncertain).toBe(true);
    expect(childMatch(linked.calls,e,{...emptyChildFilter(),service:'payment',minMs:500})).toEqual([]);
    expect(childMatch(linked.calls,e,{...emptyChildFilter(),entrySuccess:true,service:'payment'})).toEqual([payment]);
  });
});
describe('cohorts',()=>{
  it('computes 65 percentage point difference on independent entries only',()=>{
    const data=Array.from({length:200},(_,i)=>span({traceId:'t'+i,serviceInstanceName:i<15||(i>=20&&i<38)?'a':'b'}));
    const rows=entries(data,scope);
    const keys=new Set(rows.filter(e=>Number(e.span.traceId.slice(1))<20).map(e=>e.key));
    const traces=new Map(data.map(s=>[s.traceId,[s]]));
    const report=compareCohorts([...rows,rows[0]!],keys,traces);
    expect(report.selected).toBe(20);expect(report.other).toBe(180);
    expect(report.rows.find(r=>r.kind==='实例'&&r.label==='a')).toMatchObject({selected:15,other:18,selectedKnown:20,otherKnown:180,delta:65});
  });
});
describe('allowlisted HTTP status distribution',()=>{
  it('does not disclose arbitrary values or count conflicting codes as success',()=>{
    const data=[span({traceId:'a',tags:[{key:'http.status_code',value:'200'},{key:'token',value:'secret'}]}),
      span({traceId:'b',tags:[{key:'http.response.status_code',value:'500'}]}),
      span({traceId:'c',tags:[{key:'http.status_code',value:'200'},{key:'http.response.status_code',value:'500'}]})];
    const rows=entries(data,scope);
    const report=compareCohorts(rows,new Set(rows.filter(e=>e.span.traceId==='a').map(e=>e.key)),new Map(data.map(s=>[s.traceId,[s]])));
    expect(report.rows.find(r=>r.kind==='入口标签'&&r.label==='HTTP 200')).toMatchObject({selected:1,selectedKnown:1,other:0,otherKnown:1,delta:100});
    expect(JSON.stringify(report)).not.toContain('secret');
  });
});
