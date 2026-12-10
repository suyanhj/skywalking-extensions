// SPDX-License-Identifier: Apache-2.0
import {beforeEach,describe,expect,it,vi} from 'vitest';
import {mount,flushPromises} from '@vue/test-utils';
import type {NativeSpan} from '@/api/client';
const mocks=vi.hoisted(()=>({services:vi.fn(),endpoints:vi.fn(),instances:vi.fn(),exec:vi.fn(),permission:vi.fn()}));
vi.mock('@/api/client',()=>({bffClient:{layer:{services:mocks.services,endpoints:mocks.endpoints,instances:mocks.instances},mqe:{exec:mocks.exec}}}));
vi.mock('@/state/auth',()=>({useAuthStore:()=>({hasVerbOnLayer:mocks.permission})}));
vi.mock('./MetricSeries.vue',()=>({default:{props:['card'],template:'<div class="metric-fixture">{{card.spec.title}}</div>'}}));
import EntryMetrics from './SpanMetrics.vue';
import {metricContextQuery} from '../metrics';
const now=Date.now()-60000;
const root:NativeSpan={traceId:'t',segmentId:'s',spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',serviceInstanceName:'i',startTime:now,endTime:now+100,endpointName:'GET:/a',type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[]};
const exit=(id:number,layer:string,peer:string):NativeSpan=>({...root,spanId:id,parentSpanId:0,type:'Exit',layer,peer});
const props={span:root,response:root,entry:{span:root,key:JSON.stringify(['t','s',0]),method:'GET',route:'/a',duration:100},
  query:{layer:'general',serviceId:'app.1',service:'app',startMs:now-600000,endMs:now+600000},
  services:[{id:'app.1',name:'app',normal:true}],
  spans:[root,exit(1,'Database','db:3306'),exit(2,'Database','db:3307'),exit(3,'Cache','redis:6379')]};
beforeEach(()=>{
  vi.resetAllMocks();
  mocks.permission.mockReturnValue(true);
  mocks.services.mockImplementation(async(layer:string)=>({reachable:true,services:layer==='virtual_database'?[{id:'db.0',name:'db:3306',normal:false}]:[{id:'redis.0',name:'redis:6379',normal:false}]}));
  mocks.exec.mockResolvedValue({result:{type:'TIME_SERIES_VALUES',results:[]}});
  mocks.endpoints.mockResolvedValue({reachable:true,endpoints:[{name:root.endpointName}]});
  mocks.instances.mockResolvedValue({reachable:true,instances:[{name:'i'}]});
});
describe('request metric categories',()=>{
  it('aborts an in-flight endpoint lookup when a different category is chosen',async()=>{
    let signal:AbortSignal|undefined;
    let release!:()=>void;
    mocks.endpoints.mockImplementation((_layer:string,_svc:unknown,_name:string,_limit:number,s:AbortSignal)=>{
      signal=s;return new Promise(resolve=>{release=()=>resolve({reachable:true,endpoints:[{name:root.endpointName}]});});
    });
    const w=mount(EntryMetrics,{props});
    await w.get('[data-testid="metric-tab-traffic"]').trigger('click');
    expect(signal?.aborted).toBe(false);
    await w.get('[data-testid="metric-tab-database"]').trigger('click');await flushPromises();
    expect(signal?.aborted).toBe(true);
    release();await flushPromises();
    expect(mocks.instances).not.toHaveBeenCalled();
    expect(mocks.exec).toHaveBeenCalledTimes(4);
    w.unmount();
  });
  it('combines service, endpoint and instance traffic but keeps JVM metrics in their own category',async()=>{
    const w=mount(EntryMetrics,{props});
    await w.get('[data-testid="metric-tab-traffic"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(9);
    expect(mocks.exec.mock.calls.some(([q])=>q.expression==='100 - service_instance_sla/100')).toBe(true);
    expect(w.findAll('.metric-fixture')).toHaveLength(5);
    await w.get('[data-testid="metric-tab-jvm"]').trigger('click');await flushPromises();
    expect(mocks.exec.mock.calls.slice(9).every(([q])=>q.expression.startsWith('instance_jvm_'))).toBe(true);
    expect(w.findAll('.metric-fixture')).toHaveLength(6);
    w.unmount();
  });
  it('loads only the chosen exact dependency, caches it and never guesses an unmatched peer',async()=>{
    const w=mount(EntryMetrics,{props});
    expect(mocks.exec).not.toHaveBeenCalled();
    expect(w.find('[data-testid="metric-tab-mq"]').exists()).toBe(false);
    await w.get('[data-testid="metric-tab-database"]').trigger('click');await flushPromises();
    expect(mocks.services).toHaveBeenCalledTimes(1);
    expect(mocks.services.mock.calls[0]?.[0]).toBe('virtual_database');
    expect(mocks.exec).toHaveBeenCalledTimes(4);
    expect(w.findAll('.metric-fixture')).toHaveLength(3);
    expect(mocks.exec.mock.calls.every(([q])=>q.entity.serviceName==='db:3306'&&q.entity.normal===false)).toBe(true);
    await w.get('#metric-dependency').setValue('db:3307');await flushPromises();
    expect(w.text()).toContain('未能唯一确认');
    expect(mocks.exec).toHaveBeenCalledTimes(4);
    await w.get('#metric-dependency').setValue('db:3306');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(4);
    await w.get('[data-testid="metric-tab-cache"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(16);
    expect(w.findAll('.metric-fixture')).toHaveLength(6);
    await w.get('[data-testid="metric-tab-database"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(16);
    expect(mocks.services).toHaveBeenCalledTimes(2);
    w.unmount();
  });
  it('does not query a virtual layer without its metrics permission',async()=>{
    mocks.permission.mockImplementation((_verb:string,layer:string)=>layer!=='virtual_database');
    const w=mount(EntryMetrics,{props});
    expect(w.get('[data-testid="metric-tab-database"]').attributes('disabled')).toBeDefined();
    expect(mocks.services).not.toHaveBeenCalled();expect(mocks.exec).not.toHaveBeenCalled();
    w.unmount();
  });
});

describe('outbound source metrics',()=>{
  function outboundProps(overrides:Partial<NativeSpan>={}){
    const startTime=Date.now()-3*86400000;
    const span={...exit(7,'Http','api.netease.im:443'),parentSpanId:-1,endpointName:'/v2/check',startTime,endTime:startTime+32,...overrides};
    return {...props,span,response:span,entry:{span,key:JSON.stringify([span.traceId,span.segmentId,span.spanId]),method:'',route:span.endpointName,duration:32},
      spans:[span],query:metricContextQuery(props.query,span)};
  }
  it('queries historical source service and instance directly from Exit without endpoint, entry, peer directory or instance lookups',async()=>{
    const p=outboundProps();
    const w=mount(EntryMetrics,{props:p});
    expect(w.get('[data-testid="metric-tab-traffic"]').text()).toBe('服务 / 实例');
    expect(w.find('[data-testid="metric-tab-database"]').exists()).toBe(false);
    expect(w.find('[data-testid="metric-tab-downstream"]').exists()).toBe(false);
    await w.get('[data-testid="metric-tab-traffic"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(6);
    expect(mocks.endpoints).not.toHaveBeenCalled();expect(mocks.instances).not.toHaveBeenCalled();expect(mocks.services).not.toHaveBeenCalled();
    expect(mocks.exec.mock.calls.every(([q])=>q.entity.serviceName==='app'&&!q.entity.endpointName&&q.startMs===p.span.startTime-600000&&q.endMs===p.span.startTime+600000)).toBe(true);
    expect(mocks.exec.mock.calls.filter(([q])=>q.entity.serviceInstanceName==='i')).toHaveLength(3);
    await w.get('[data-testid="metric-tab-jvm"]').trigger('click');await flushPromises();
    expect(w.findAll('.metric-fixture')).toHaveLength(6);
    expect(mocks.exec.mock.calls.slice(6).every(([q])=>q.entity.serviceInstanceName==='i'&&q.expression.startsWith('instance_jvm_'))).toBe(true);
    await w.get('[data-testid="metric-tab-pool"]').trigger('click');await flushPromises();
    expect(mocks.exec.mock.calls.at(-1)?.[0]).toMatchObject({expression:'meter_thread_pool',entity:{serviceName:'app',serviceInstanceName:'i'}});
    const count=mocks.exec.mock.calls.length;
    await w.get('[data-testid="metric-tab-relation"]').trigger('click');await flushPromises();
    expect(w.text()).toContain('未能唯一确认目标服务');expect(w.text()).toContain('api.netease.im:443');
    expect(mocks.exec).toHaveBeenCalledTimes(count);
    await w.get('[data-testid="metric-tab-traffic"]').trigger('click');await flushPromises();
    expect(w.findAll('.metric-fixture')).toHaveLength(4);
    expect(mocks.exec).toHaveBeenCalledTimes(count);w.unmount();
  });
  it('keeps source service metrics when the Exit has no instance identity',async()=>{
    const w=mount(EntryMetrics,{props:outboundProps({serviceInstanceName:''})});
    await w.get('[data-testid="metric-tab-traffic"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(3);
    expect(w.text()).toContain('Span 未提供实例名称');
    await w.get('[data-testid="metric-tab-jvm"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(3);w.unmount();
  });
  it('loads a confirmed real downstream only on demand',async()=>{
    const p=outboundProps();
    const child={...root,segmentId:'child',serviceCode:'payment',refs:[{traceId:'t',parentSegmentId:'s',parentSpanId:7}]} as NativeSpan;
    mocks.services.mockResolvedValue({reachable:true,services:[{id:'payment.1',name:'payment',normal:true,group:''}]});
    const w=mount(EntryMetrics,{props:{...p,spans:[p.span,child]}});
    expect(mocks.services).not.toHaveBeenCalled();
    await w.get('[data-testid="metric-tab-relation"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(4);
    expect(mocks.exec.mock.calls.every(([q])=>q.entity.serviceName==='app'&&q.entity.destServiceName==='payment'&&q.entity.destNormal===true)).toBe(true);
    await w.get('[data-testid="metric-tab-downstream"]').trigger('click');await flushPromises();
    expect(mocks.exec).toHaveBeenCalledTimes(8);
    expect(mocks.exec.mock.calls.slice(4).every(([q])=>q.entity.serviceName==='payment'&&!q.entity.destServiceName)).toBe(true);
    expect(mocks.services).toHaveBeenCalledTimes(1);w.unmount();
  });
  it('does not query metrics when the calling service group is unauthorized',async()=>{
    mocks.permission.mockImplementation((_verb:string,layer:string)=>layer!=='general/private');
    const p=outboundProps();
    const w=mount(EntryMetrics,{props:{...p,services:[{id:'app.1',name:'app',normal:true,group:'private'}]}});
    expect(w.get('[data-testid="metric-tab-traffic"]').attributes('disabled')).toBeDefined();
    expect(mocks.exec).not.toHaveBeenCalled();w.unmount();
  });
});
