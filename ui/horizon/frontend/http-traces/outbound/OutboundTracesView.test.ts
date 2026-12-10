// SPDX-License-Identifier: Apache-2.0
import {beforeEach,describe,it,expect,vi} from 'vitest';
import {mount,flushPromises} from '@vue/test-utils';
import {ref} from 'vue';
import type {NativeSpan} from '@/api/client';
const mocks=vi.hoisted(()=>({list:vi.fn(),detail:vi.fn(),permission:vi.fn(),tagKeys:vi.fn(),tagValues:vi.fn()}));
vi.mock('@/api/client',()=>({bffClient:{trace:{list:mocks.list,detail:mocks.detail,tagKeys:mocks.tagKeys,tagValues:mocks.tagValues}}}));
vi.mock('vue-i18n',()=>({useI18n:()=>({t:(s:string)=>s,locale:ref('en')})}));
vi.mock('@/state/auth',()=>({useAuthStore:()=>({hasVerbOnLayer:mocks.permission})}));
vi.mock('@/shell/useLayerEntry',()=>({useLayerEntryKey:()=>ref('general')}));
vi.mock('@/layer/useSelectedService',()=>({useSelectedService:()=>({selectedId:ref('app.1')})}));
vi.mock('@/layer/useLayerServices',()=>({useLayerServices:()=>({services:ref([{id:'app.1',name:'app',normal:true}]),isLoading:ref(false),error:ref(null)})}));
vi.mock('@/shell/useLayers',()=>({useLayers:()=>({layers:ref([{key:'general'}])}),layerMenuRows:()=>[{path:'trace',icon:'trace'}]}));
vi.mock('@/utils/clipboard',()=>({copyText:async()=>true}));
vi.mock('@/render/widgets/TraceListPanel.vue',()=>({default:{template:'<div />'}}));
vi.mock('@/render/widgets/traceDetailShared',()=>({buildServiceColors:()=>new Map()}));
vi.mock('@/render/widgets/TraceDistribution.vue',()=>({__esModule:true,default:{template:'<div />'}}));
vi.mock('../shared/components/SpanTimeline.vue',()=>({__esModule:true,default:{props:{entry:Object,outbound:Boolean},template:'<div data-testid="timeline">{{entry.span.spanId}} / {{outbound}}</div>'}}));
vi.mock('../shared/components/SpanMetrics.vue',()=>({__esModule:true,default:{props:['query','span','response'],template:'<div data-testid="source-metrics">{{span.spanId}} / {{query.startMs===span.startTime-600000}} / {{query.endMs===span.startTime+600000}}</div>'}}));
import OutboundTracesView from './OutboundTracesView.vue';
function spans():NativeSpan[]{const now=Date.now()-1000;const root:NativeSpan={traceId:'t',segmentId:'s',spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',serviceInstanceName:'i',startTime:now,endTime:now+100,endpointName:'GET:/root',type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[]};return [root,{...root,spanId:1,parentSpanId:0,type:'Exit',peer:'api.example:443',endpointName:'/pay',component:'OkHttp'},{...root,spanId:2,parentSpanId:0,type:'Exit',layer:'RPCFramework',peer:'rpc:20880',endpointName:'Order/create',component:'Dubbo'},{...root,spanId:3,parentSpanId:0,type:'Exit',layer:'Cache',endpointName:'Jedis/get'}];}
beforeEach(()=>{vi.resetAllMocks();mocks.permission.mockImplementation((v:string)=>v==='traces:read');mocks.list.mockResolvedValue({native:{api:'queryBasicTraces',reachable:true,hasNext:false,traces:[{traceIds:['t'],segmentId:'s'}]}});mocks.detail.mockImplementation(async()=>({native:{reachable:true,spans:spans()}}));mocks.tagKeys.mockResolvedValue({keys:[]});mocks.tagValues.mockResolvedValue({values:[]});});
describe('outbound page',()=>{
  it('loads only on confirm, filters by protocol and opens the actual selected Exit',async()=>{
    const w=mount(OutboundTracesView);
    expect(mocks.list).not.toHaveBeenCalled();
    expect(w.get('[data-testid="exit-protocol"]').findAll('option').map(o=>o.text())).toEqual(['ALL','HTTP','RPC']);
    await w.get('[data-testid="run-exit"]').trigger('click');await flushPromises();
    expect(w.findAll('tbody tr')).toHaveLength(2);expect(w.text()).not.toContain('Jedis/get');
    await w.get('[data-testid="exit-protocol"]').setValue('RPC');
    await w.get('[data-testid="run-exit"]').trigger('click');await flushPromises();
    expect(w.findAll('tbody tr')).toHaveLength(1);expect(w.text()).toContain('Order/create');
    await w.get('tbody button.link').trigger('click');await flushPromises();
    expect(w.get('[data-testid="timeline"]').text()).toBe('2 / true');
    w.unmount();
  });
  it('passes the selected Exit and a fixed metric window to the shared metric panel',async()=>{
    mocks.permission.mockReturnValue(true);
    const w=mount(OutboundTracesView);
    await w.get('[data-testid="run-exit"]').trigger('click');await flushPromises();
    await w.get('tbody button.link').trigger('click');await flushPromises();
    const button=w.findAll('nav.detail-tabs button').find(b=>b.text()==='指标');
    expect(button).toBeDefined();await button!.trigger('click');await flushPromises();
    expect(w.get('[data-testid="source-metrics"]').text()).toMatch(/^[12] \/ true \/ true$/);
    w.unmount();
  });
  it('supports exact Trace ID without time range',async()=>{
    const w=mount(OutboundTracesView);
    await w.get('[data-testid="exit-trace-id"]').setValue('t');
    await w.get('[data-testid="run-exit"]').trigger('click');await flushPromises();
    expect(mocks.list.mock.calls[0]?.[1]).toMatchObject({traceId:'t',serviceId:'app.1'});
    expect(mocks.list.mock.calls[0]?.[1]).not.toHaveProperty('startMs');w.unmount();
  });
  it('does not expose the query without native trace permission',()=>{
    mocks.permission.mockReturnValue(false);const w=mount(OutboundTracesView);
    expect(w.find('[data-testid="run-exit"]').exists()).toBe(false);expect(mocks.list).not.toHaveBeenCalled();w.unmount();
  });
});
