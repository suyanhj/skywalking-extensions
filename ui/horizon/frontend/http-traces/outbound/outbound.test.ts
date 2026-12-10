// SPDX-License-Identifier: Apache-2.0
import {describe,it,expect} from 'vitest';
import type {NativeSpan} from '@/api/client';
import {outboundEntries,exitInfo,callSource,linkedDestination,confirmExitTarget,relationSpecs} from '../shared/exit';
import {matchesExit,summarizeExits} from './outbound';
const scope={service:'app',startMs:1000,endMs:5000};
function span(o:Partial<NativeSpan>={}):NativeSpan{return {traceId:'t',segmentId:'s',spanId:1,parentSpanId:-1,refs:[],serviceCode:'app',serviceInstanceName:'i',startTime:2000,endTime:2200,endpointName:'/pay',type:'Exit',layer:'Http',peer:'pay.example:443',component:'OkHttp',isError:false,tags:[{key:'url',value:'https://pay.example/pay?token=secret#fragment'},{key:'http.method',value:'POST'},{key:'http.status_code',value:'200'}],logs:[],attachedEvents:[],...o};}
describe('outbound requests',()=>{
  it('selects only source service HTTP/RPC Exit, preserves repeated identities and excludes invalid times and other layers',()=>{
    const a=span(),b=span({spanId:2,layer:'RPCFramework',endpointName:'Order/create',endTime:2500});
    const rows=outboundEntries([a,a,b,span({spanId:3,layer:'Database'}),span({spanId:4,layer:'Cache'}),span({spanId:5,layer:'MQ'}),span({spanId:6,type:'Entry'}),span({spanId:7,type:'Local'}),span({spanId:8,serviceCode:'other'}),span({spanId:9,startTime:5100,endTime:5200})],scope);
    expect(rows.map(r=>r.span.spanId)).toEqual([2,1]);
    expect(exitInfo(a)).toMatchObject({host:'pay.example',operation:'/pay',method:'POST',status:'200'});
    expect(exitInfo(span({endpointName:'GET:/pay',tags:[{key:'http.method',value:'POST'},{key:'http.status_code',value:'200'},{key:'http.response.status_code',value:'500'}]}))).toMatchObject({method:'',status:''});
  });
  it('keeps path-only HTTP exits with no method or URL tags',()=>{
    const a=span({endpointName:'/v2/check',tags:[]});
    const b=span({spanId:2,endpointName:'/v2/check',tags:[{key:'http.method',value:'POST'}]});
    const rows=outboundEntries([a,b],scope);
    expect(rows).toHaveLength(2);
    expect(rows.find(r=>r.span.spanId===1)).toMatchObject({method:'',route:'/v2/check'});
    expect(rows.filter(r=>matchesExit(r,[a,b],{protocol:'ALL',operation:'/v2/check'}))).toHaveLength(2);
    expect(rows.filter(r=>matchesExit(r,[a,b],{protocol:'HTTP',operation:'/v2/check'}))).toHaveLength(2);
    expect(rows.filter(r=>matchesExit(r,[a,b],{protocol:'HTTP',method:'POST',operation:'/v2/check'})).map(r=>r.span.spanId)).toEqual([2]);
  });
  it('combines conditions on one Exit; RPC never matches an HTTP method or status',()=>{
    const a=span(),b=span({spanId:2,layer:'RPCFramework',isError:true});
    const rows=outboundEntries([a,b],scope);
    expect(rows.filter(r=>matchesExit(r,[a,b],{protocol:'RPC',method:'POST'}))).toHaveLength(0);
    expect(rows.filter(r=>matchesExit(r,[a,b],{state:'ERROR',status:'200'}))).toHaveLength(0);
    expect(rows.filter(r=>matchesExit(r,[a,b],{protocol:'HTTP',host:'PAY.EXAMPLE',peer:'pay.example:443',method:'POST',status:'200',operation:'pay',minMs:100}))).toHaveLength(1);
  });
  it('identifies source and destination only through confirmed parent references, including background root',()=>{
    const root=span({spanId:0,type:'Entry',endpointName:'GET:/login'}),local=span({spanId:3,parentSpanId:0,type:'Local'}),a=span({parentSpanId:3});
    const target=span({segmentId:'down',spanId:0,serviceCode:'payment',type:'Entry',refs:[],parentSpanId:-1});
    const child={...target,refs:[{traceId:'t',parentSegmentId:'s',parentSpanId:1}]} as NativeSpan;
    const row=outboundEntries([a],scope)[0]!;
    expect(callSource([root,local,a,child],row).path.map(s=>s.spanId)).toEqual([0,3,1]);
    expect(callSource([a],row).uncertain).toBe(true);
    expect(callSource([span()],row).entry).toBeNull();
    expect(linkedDestination([a,child],row)).toEqual({name:'payment',ambiguous:false});
    expect(linkedDestination([a,child,child],row).ambiguous).toBe(true);
    expect(linkedDestination([a,target],row).name).toBe('');
    expect(matchesExit(row,[a,child],{association:'linked'})).toBe(true);
    expect(matchesExit(row,[a,target],{association:'unconfirmed'})).toBe(true);
    const src={id:'app.1',name:'app',normal:true},dst={id:'payment.1',name:'payment',normal:true},virt={id:'pay.0',name:'pay.example:443',normal:false};
    expect(confirmExitTarget(row,[a,child],[dst,virt])).toEqual(dst);
    expect(confirmExitTarget(row,[a],[dst,virt])).toEqual(virt);
    expect(confirmExitTarget(row,[a,child,child],[dst,virt])).toBeUndefined();
    expect(relationSpecs(src,dst)).toHaveLength(4);
    expect(relationSpecs(src,dst)[0]!.entity).toEqual({serviceName:'app',normal:true,destServiceName:'payment',destNormal:true});
  });
  it('summarizes sample-only domain and operation counts, errors and nearest rank p95',()=>{
    const a=span(),b=span({spanId:2,endTime:2300,isError:true}),c=span({spanId:3,endpointName:'/other',tags:[],isError:undefined,endTime:2100});
    const rows=outboundEntries([a,b,c],scope);
    expect(summarizeExits(rows)).toHaveLength(1);
    expect(summarizeExits(rows)[0]).toMatchObject({count:3,avg:200,p95:300,max:300,errors:1,unknown:1});
    expect(summarizeExits(rows,true)).toHaveLength(2);
  });
});
