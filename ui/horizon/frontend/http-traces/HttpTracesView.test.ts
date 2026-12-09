// SPDX-License-Identifier: Apache-2.0
import {afterEach,beforeEach,describe,expect,it,vi} from 'vitest';
import {flushPromises,mount,type VueWrapper} from '@vue/test-utils';
import {ref} from 'vue';
import type {NativeSpan} from '@/api/client';
const mocks=vi.hoisted(()=>({list:vi.fn(),detail:vi.fn(),endpoints:vi.fn(),permission:vi.fn()}));
vi.mock('@/api/client',()=>({bffClient:{trace:{list:mocks.list,detail:mocks.detail},layer:{endpoints:mocks.endpoints}}}));
vi.mock('vue-router',()=>({useRoute:()=>({query:{}}),useRouter:()=>({resolve:()=>({href:'/layer/general/http-traces'})})}));
vi.mock('vue-i18n',()=>({useI18n:()=>({t:(s:string)=>s})}));
vi.mock('@/state/auth',()=>({useAuthStore:()=>({hasVerbOnLayer:mocks.permission,hasVerb:()=>false})}));
vi.mock('@/shell/useLayerEntry',()=>({useLayerEntryKey:()=>ref('general')}));
vi.mock('@/layer/useSelectedService',()=>({useSelectedService:()=>({selectedId:ref('app.1'),setSelected:vi.fn()})}));
vi.mock('@/layer/useLayerServices',()=>({useLayerServices:()=>({services:ref([{id:'app.1',name:'app',normal:true}]),isLoading:ref(false),error:ref(null)})}));
vi.mock('@/shell/useLayers',()=>({useLayers:()=>({layers:ref([{key:'general'}])}),layerMenuRows:()=>[{path:'trace',icon:'trace'}]}));
vi.mock('@/utils/clipboard',()=>({copyText:async()=>true}));
vi.mock('@/render/widgets/TraceListPanel.vue',()=>({__esModule:true,default:{template:'<div />'}}));
vi.mock('@/render/widgets/traceDetailShared',()=>({buildServiceColors:()=>new Map()}));
vi.mock('./EntryTimeline.vue',()=>({__esModule:true,default:{template:'<div>timeline fixture</div>'}}));
vi.mock('./EntryAnalysis.vue',()=>({__esModule:true,default:{template:'<div>analysis fixture</div>'}}));
vi.mock('@/render/widgets/TraceDistribution.vue',()=>({__esModule:true,default:{template:'<div>scatter fixture</div>'}}));
import HttpTracesView from './HttpTracesView.vue';
let w:VueWrapper;
function span(id:string,method='GET'):NativeSpan{
 const now=Date.now()-1000;
 return {traceId:id,segmentId:'s'+id,spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',serviceInstanceName:'i',startTime:now,endTime:now+100,endpointName:method+':/a',type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[]};
}
beforeEach(()=>{
  mocks.list.mockReset();mocks.detail.mockReset();mocks.endpoints.mockReset();
  mocks.permission.mockImplementation((verb:string)=>verb==='traces:read');
  mocks.list.mockImplementation(async(_layer:string,q:{pageNum:number;endpointId?:string})=>{
    const id=q.endpointId?'scatter':'p1';
    return {native:{api:'queryBasicTraces',reachable:true,hasNext:false,traces:[{traceIds:[id],segmentId:'s'+id}]}};
  });
  mocks.detail.mockImplementation(async(id:string)=>({native:{reachable:true,spans:[span(id,id==='p2'?'POST':'GET')]}}));
  mocks.endpoints.mockResolvedValue({reachable:true,endpoints:[{id:'ep',name:'GET:/a'}]});
  w=mount(HttpTracesView);
});
afterEach(()=>w.unmount());
describe('HTTP request page interactions',()=>{
  it('shows advanced conditions by default and retains the same scatter container when toggled',async()=>{
    const toggle=w.get('[data-testid="toggle-advanced"]');
    const scatter=w.get('[data-testid="http-page-scatter"]').element;
    expect(toggle.attributes('aria-expanded')).toBe('true');
    expect(w.find('#http-advanced-conditions').exists()).toBe(true);
    await toggle.trigger('click');
    expect(toggle.attributes('aria-expanded')).toBe('false');
    expect(w.find('#http-advanced-conditions').exists()).toBe(false);
    expect(w.get('[data-testid="http-page-scatter"]').element).toBe(scatter);
    await toggle.trigger('click');
    expect(w.find('#http-advanced-conditions').exists()).toBe(true);
    expect(w.get('[data-testid="http-page-scatter"]').element).toBe(scatter);
    expect(mocks.list).not.toHaveBeenCalled();
  });
  it('fills HTTP pages across OAP batches and reuses cached pages',async()=>{
    expect(mocks.list).not.toHaveBeenCalled();
    const strip=w.get('.tr-top-strip');
    expect(strip.find('.tr-toolbar').exists()).toBe(true);
    expect(strip.find('[data-testid="http-page-scatter"]').exists()).toBe(true);
    expect(w.text()).not.toContain('常用查询');expect(w.text()).not.toContain('候选上限');
    mocks.list.mockImplementation(async(_layer:string,q:{pageNum:number})=>{
      const ids=q.pageNum===1?['skip']:q.pageNum===2?Array.from({length:24},(_,i)=>'t'+(i+1)):Array.from({length:16},(_,i)=>'t'+(i+25));
      return {native:{api:'queryBasicTraces',reachable:true,hasNext:q.pageNum<3,traces:ids.map(id=>({traceIds:[id],segmentId:'s'+id}))}};
    });
    mocks.detail.mockImplementation(async(id:string)=>({native:{reachable:true,spans:[span(id,id==='skip'?'POST':'GET')]}}));
    await w.get('[data-testid="http-method"]').setValue('GET');
    await w.get('.tr-run-btn').trigger('click');await flushPromises();
    expect(w.findAll('tbody tr')).toHaveLength(20);
    expect(w.find('[data-testid="http-page-scatter"]').exists()).toBe(true);
    expect(mocks.list).toHaveBeenCalledTimes(2);
    const first=mocks.list.mock.calls[0]![1];
    await w.get('[data-testid="next-page"]').trigger('click');await flushPromises();
    expect(w.findAll('tbody tr')).toHaveLength(20);
    expect(mocks.list.mock.calls[2]![1]).toMatchObject({pageNum:3,startMs:first.startMs,endMs:first.endMs});
    expect(w.get('[data-testid="next-page"]').attributes('disabled')).toBeDefined();
    await w.get('[data-testid="prev-page"]').trigger('click');await flushPromises();
    expect(w.findAll('tbody tr')).toHaveLength(20);
    expect(mocks.list).toHaveBeenCalledTimes(3);
  });
  it('opens detail without hidden network reads; permits explicit comparison load and hides unauthorized tabs',async()=>{
    await w.get('.tr-run-btn').trigger('click');await flushPromises();
    await w.get('tbody button.link').trigger('click');await flushPromises();
    expect(mocks.list).toHaveBeenCalledTimes(1);expect(mocks.endpoints).not.toHaveBeenCalled();
    expect(w.find('aside.rail footer.rail-pagination').exists()).toBe(true);
    expect(w.find('.tr-top-strip [data-testid="http-page-scatter"]').exists()).toBe(true);
    const header=w.get('header.identity-bar');
    expect(header.text()).toContain('p1');
    expect(header.text()).not.toContain('GET /a');
    expect(header.text()).not.toContain('100 ms');
    expect(header.findAll('button').map(b=>b.text())).toEqual(['复制 ID','复制链接','标识详情','Close']);
    expect(w.find('.identity-details').exists()).toBe(false);
    await header.findAll('button')[2]!.trigger('click');
    expect(w.get('.identity-details').text()).toContain('Segment ID');
    await header.findAll('button')[0]!.trigger('click');await flushPromises();
    expect(header.get('[role="status"]').text()).toBe('已复制 Trace ID');
    await header.findAll('button')[1]!.trigger('click');await flushPromises();
    expect(header.get('[role="status"]').text()).toContain('已复制入口链接');
    expect(w.text()).not.toContain('同 Segment 覆盖');
    expect(w.find('[data-testid="tab-raw"]').exists()).toBe(false);
    expect(w.findAll('[data-testid="tab-timeline"]')).toHaveLength(1);
    expect(w.find('[data-testid="tab-metrics"]').exists()).toBe(false);
    expect(w.find('[data-testid="tab-events"]').exists()).toBe(false);
    await w.get('[data-testid="tab-analysis"]').trigger('click');await flushPromises();
    expect(w.text()).toContain('同 Segment 覆盖');
    expect(mocks.list).toHaveBeenCalledTimes(1);
    await w.get('[data-testid="load-scatter"]').trigger('click');await flushPromises();
    expect(mocks.endpoints).toHaveBeenCalledTimes(1);
    expect(mocks.list.mock.calls[1]![1]).toMatchObject({pageNum:1,endpointId:'ep'});
  });
});
