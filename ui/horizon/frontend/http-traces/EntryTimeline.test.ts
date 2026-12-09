// SPDX-License-Identifier: Apache-2.0
import {describe,it,expect,vi} from 'vitest';
import {mount} from '@vue/test-utils';
import type {NativeSpan} from '@/api/client';
import {entries} from './entry';
import EntryTimeline from './EntryTimeline.vue';
import TraceWaterfallView from '@/render/widgets/TraceWaterfallView.vue';
vi.mock('vue-i18n',()=>({useI18n:()=>({t:(s:string)=>s})}));
vi.mock('@/layer/service-map/useTopologyIcons',()=>({componentIconOrNull:()=>null}));
const root:NativeSpan={traceId:'t',segmentId:'s',spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',serviceInstanceName:'i',startTime:1000,endTime:1263,endpointName:'POST:/a',type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[]};
const redis=(id:number,op:string,start:number,end:number,isError=false):NativeSpan=>({...root,spanId:id,parentSpanId:0,component:'Jedis',type:'Exit',layer:'Cache',endpointName:'Jedis/'+op,startTime:start,endTime:end,isError});
describe('one shared official trace view',()=>{
  it('opens component groups including singleton, preserves errors, and keeps full trace accessible',async()=>{
    const spans=[root,redis(1,'get',1010,1020),redis(2,'set',1030,1040),redis(3,'del',1050,1060,true),{...redis(4,'get',1300,300000),component:'Mysql',endpointName:'SQL'}];
    const entry=entries([root],{service:'app',startMs:0,endMs:2000})[0]!;
    const w=mount(EntryTimeline,{props:{spans,entry}});
    expect(w.findAll('.tr-group-toggle').map(b=>b.text())).toEqual(['▸ Jedis ×2','▸ Mysql ×1']);
    expect(w.text()).toContain('Jedis/del');expect(w.text()).not.toContain('Jedis/get');
    await w.get('.tr-group-toggle').trigger('click');
    expect(w.text()).toContain('Jedis/get');expect(w.text()).toContain('Jedis/set');
    await w.findAll('.tr-group-toggle')[1]!.trigger('click');expect(w.text()).toContain('SQL');
    const row=w.findAll('.tr-default-row').find(r=>r.text().includes('Jedis/get'))!;
    await row.trigger('click');expect(w.emitted('select')?.[0]?.[0]).toEqual(spans[1]);
    await w.get('[data-testid="response-only"]').setValue(true);expect(w.text()).not.toContain('Mysql ×1');
    await w.get('[data-testid="response-only"]').setValue(false);
    await w.get('[data-testid="fold-components"]').setValue(false);
    expect(w.findAll('.tr-default-row')).toHaveLength(spans.length);
    expect(w.findAll('.tr-group-toggle')).toHaveLength(0);w.unmount();
  });
  it('leaves native Trace callers unchanged without optional display rows',()=>{
    const spans=[root,redis(1,'get',1010,1020),redis(2,'set',1030,1040)];
    const w=mount(TraceWaterfallView,{props:{spans}});
    expect(w.findAll('.tr-default-row')).toHaveLength(3);
    expect(w.findAll('.tr-group-toggle')).toHaveLength(0);
    expect(w.find('.http-response-line').exists()).toBe(false);w.unmount();
  });
});
