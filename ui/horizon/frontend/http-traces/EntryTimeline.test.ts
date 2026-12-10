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
  it('opens repeated component groups without singleton summaries, preserves errors, and keeps full trace accessible',async()=>{
    const spans=[root,redis(1,'get',1010,1020),redis(2,'set',1030,1040),redis(3,'del',1050,1060,true),{...redis(4,'get',1300,300000),component:'Mysql',endpointName:'SQL'}];
    const entry=entries([root],{service:'app',startMs:0,endMs:2000})[0]!;
    const w=mount(EntryTimeline,{props:{spans,entry}});
    expect(w.findAll('.tr-group-toggle').map(b=>b.attributes('aria-label'))).toEqual(['展开 Jedis ×2']);
    expect(w.text()).toContain('Jedis/del');expect(w.text()).not.toContain('Jedis/get');
    await w.get('.tr-group-toggle').trigger('click');
    expect(w.text()).toContain('Jedis/get');expect(w.text()).toContain('Jedis/set');
    const first=w.findAll('.tr-default-row').find(r=>r.text().includes('Jedis/get'))!;
    expect(first.get('.tr-name').element.nextElementSibling).toBe(first.get('.http-group-count').element);
    expect(w.text()).toContain('SQL');
    expect(w.findAll('.tr-default-row')).toHaveLength(spans.length);
    const row=w.findAll('.tr-default-row').find(r=>r.text().includes('Jedis/get'))!;
    await row.trigger('click');expect(w.emitted('select')?.[0]?.[0]).toEqual(spans[1]);
    await w.get('[data-testid="response-only"]').setValue(true);expect(w.text()).not.toContain('SQL');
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

it('matches the native row order and depths when fully expanded, preserving thread subtrees',async()=>{
  const a:NativeSpan={...root,segmentId:'a',spanId:0,parentSpanId:-1,refs:[{traceId:'t',parentSegmentId:'s',parentSpanId:0}] as NativeSpan['refs'],component:'JdkThreading',type:'Local',endpointName:'SwRunnableWrapper/CommonThreadPool-27',startTime:1100,endTime:1200};
  const b:NativeSpan={...a,segmentId:'b',endpointName:'SwRunnableWrapper/CommonThreadPool-4',startTime:1005,endTime:1100};
  const child=(s:NativeSpan,id:number,op:string):NativeSpan=>({...redis(id,op,s.startTime,s.endTime),segmentId:s.segmentId,parentSpanId:0});
  const spans=[root,a,child(a,1,'hmget'),b,child(b,1,'sync'),child(b,2,'set')];
  const entry=entries([root],{service:'app',startMs:0,endMs:2000})[0]!;
  const w=mount(EntryTimeline,{props:{spans,entry}}),native=mount(TraceWaterfallView,{props:{spans}});
  const structure=(x:ReturnType<typeof mount>)=>x.findAll('.tr-default-row').filter(row=>!row.classes('http-group')).map(row=>[row.get('.tr-name').text(),row.get('.tr-name-indent').attributes('style')]);
  expect((w.get('[data-testid="fold-threads"]').element as HTMLInputElement).checked).toBe(true);
  expect(w.findAll('.tr-group-toggle').map(x=>x.attributes('aria-label'))).toEqual(['展开 SwRunnableWrapper/CommonThreadPool ×2']);
  expect(w.text()).not.toContain(a.endpointName);
  await w.get('[data-testid="fold-threads"]').setValue(false);
  expect(w.text()).toContain(a.endpointName);expect(w.text()).toContain(b.endpointName);
  expect(w.findAll('.tr-group-toggle').map(x=>x.attributes('aria-label'))).toEqual(['展开 Jedis ×2']);
  await w.get('[data-testid="fold-threads"]').setValue(true);
  expect(w.findAll('.tr-group-toggle').map(x=>x.attributes('aria-label'))).toEqual(['展开 SwRunnableWrapper/CommonThreadPool ×2']);
  await w.get('.tr-group-toggle').trigger('click');
  expect(w.text()).toContain(a.endpointName);expect(w.text()).toContain(b.endpointName);
  for(const button of w.findAll('.tr-group-toggle').slice(1))await button.trigger('click');
  expect(structure(w)).toEqual(structure(native));
  await w.get('[data-testid="fold-components"]').setValue(false);
  expect(structure(w)).toEqual(structure(native));
  expect(w.findAll('.tr-group-toggle,.tr-branch-toggle')).toHaveLength(0);
  expect(w.find('[data-testid="fold-threads"]').exists()).toBe(false);
  await w.get('[data-testid="fold-components"]').setValue(true);
  expect(w.findAll('.tr-group-toggle').map(x=>x.attributes('aria-label'))).toEqual(['展开 SwRunnableWrapper/CommonThreadPool ×2']);
  w.unmount();native.unmount();
});

it('uses the actual MyBatis row to collapse and reopen its subtree; row click still opens details',async()=>{
  const sql:NativeSpan={...root,spanId:1,parentSpanId:0,type:'Local',component:'MyBatis',endpointName:'DefaultSqlSession.selectList'};
  const db:NativeSpan={...redis(2,'get',1010,1020,true),parentSpanId:1,component:'Mysql',endpointName:'executeSQL'};
  const close:NativeSpan={...redis(3,'get',1020,1030),parentSpanId:1,component:'AlibabaDruid',endpointName:'Druid/Connection/close'};
  const spans=[root,sql,db,close,redis(4,'get',1040,1050)];
  const entry=entries([root],{service:'app',startMs:0,endMs:2000})[0]!;
  const w=mount(EntryTimeline,{props:{spans,entry}});
  expect(w.findAll('.tr-group-toggle')).toHaveLength(0);
  const sqlRow=()=>w.findAll('.tr-default-row').find(r=>r.text().includes(sql.endpointName))!;
  await sqlRow().get('.tr-branch-toggle').trigger('click');
  expect(w.findAll('.tr-default-row')).toHaveLength(3);
  expect(sqlRow().text()).toContain('+2 Span');expect(sqlRow().text()).toContain('1 Error');
  expect(w.emitted('select')).toBeUndefined();
  await sqlRow().trigger('click');expect(w.emitted('select')?.[0]?.[0]).toEqual(sql);
  await sqlRow().get('.tr-branch-toggle').trigger('click');
  expect(w.findAll('.tr-default-row')).toHaveLength(spans.length);w.unmount();
});

it('renders only the SQL root folding control, with no nested grouping or toggles',async()=>{
  const sql:NativeSpan={...root,spanId:1,parentSpanId:0,type:'Local',component:'MyBatis',endpointName:'org.apache.ibatis.session.defaults.DefaultSqlSession.selectList(java.lang.String,java.lang.Object)'};
  const jdbc:NativeSpan={...sql,spanId:2,parentSpanId:1,component:'ShardingSphere',endpointName:'/ShardingSphere/JDBCRootInvoke/'};
  const route:NativeSpan={...jdbc,spanId:3,parentSpanId:2,endpointName:'/ShardingSphere/routeSQL/'};
  const rewrite:NativeSpan={...route,spanId:4,endpointName:'/ShardingSphere/rewriteSQL/'};
  const execute:NativeSpan={...route,spanId:5,endpointName:'/ShardingSphere/executeSQL/'};
  const db:NativeSpan={...redis(6,'get',1010,1020,true),parentSpanId:5,component:'Mysql',endpointName:'Mysql/JDBC/PreparedStatement/execute'};
  const spans=[root,sql,jdbc,route,rewrite,execute,db];
  const entry=entries([root],{service:'app',startMs:0,endMs:2000})[0]!;
  const w=mount(EntryTimeline,{props:{spans,entry}});
  const native=mount(TraceWaterfallView,{props:{spans}});
  const rows=()=>w.findAll('.tr-default-row');
  const names=(x:ReturnType<typeof mount>)=>x.findAll('.tr-default-row').map(row=>[row.get('.tr-name').text(),row.get('.tr-name-indent').attributes('style')]);
  expect(names(w)).toEqual(names(native));
  expect(w.findAll('.tr-group-toggle')).toHaveLength(0);
  expect(rows().slice(2).every(row=>!row.find('.tr-branch-toggle').exists())).toBe(true);
  await rows()[1]!.get('.tr-branch-toggle').trigger('click');
  expect(rows()).toHaveLength(2);expect(rows()[1]!.text()).toContain('+5 Span');
  expect(rows()[1]!.text()).toContain('1 Error');
  await rows()[1]!.get('.tr-branch-toggle').trigger('click');
  expect(names(w)).toEqual(names(native));
  w.unmount();native.unmount();
});

it('reserves a single fixed control slot per row and puts expanded count after the peer (or name when no peer)',async()=>{
  const http:NativeSpan={...redis(4,'get',1040,1100),component:'HttpClient',endpointName:'/nimserver/chatroom/toggleCloseStat.action'};
  const task:NativeSpan={...redis(5,'get',1040,1200),parentSpanId:4,component:'JdkThreading',type:'Local',endpointName:'SwRunnableWrapper/OkHttp TaskRunner',endTime:300000};
  const close:NativeSpan={...redis(3,'get',1030,1040),component:'AlibabaDruid',endpointName:'Druid/Connection/close'};
  const spans=[root,{...redis(1,'zscore',1010,1020),peer:'172.16.22.252:6379'},{...redis(2,'get',1020,1030),peer:'172.16.22.252:6379'},close,http,task];
  const entry=entries([root],{service:'app',startMs:0,endMs:2000})[0]!;
  const w=mount(EntryTimeline,{props:{spans,entry}});
  await w.get('.tr-group-toggle').trigger('click');
  const rows=w.findAll('.tr-default-row');
  expect(rows).toHaveLength(spans.length);
  for(const row of rows){
    expect(row.classes('http-layout')).toBe(true);
    expect(row.findAll('.http-toggle-slot')).toHaveLength(1);
    expect(row.get('.tr-name').element.previousElementSibling).toBe(row.get('.http-toggle-slot').element);
  }
  expect(rows[1]!.get('.tr-peer').text()).toBe('→ 172.16.22.252:6379');
  expect(rows[1]!.get('.tr-peer').element.nextElementSibling).toBe(rows[1]!.get('.http-group-count').element);
  expect(rows[1]!.get('.http-group-count').text()).toBe('×2');
  expect(rows[2]!.find('.http-group-count').exists()).toBe(false);
  expect(rows.slice(1,5).map(row=>row.get('.tr-name-indent').attributes('style'))).toEqual(Array(4).fill('width: 22px;'));
  expect(rows[5]!.get('.tr-name-indent').attributes('style')).toBe('width: 44px;');
  expect(rows[5]!.text()).toContain('跨响应结束');
  w.unmount();
});

it('defaults healthy SQL units to closed, opens manually and disables all folding controls with the master switch',async()=>{
  const sql:NativeSpan={...root,spanId:1,parentSpanId:0,type:'Local',component:'MyBatis',endpointName:'DefaultSqlSession.selectList'};
  const db:NativeSpan={...redis(2,'get',1010,1020),parentSpanId:1,component:'Mysql',endpointName:'executeSQL'};
  const spans=[root,sql,db,redis(3,'get',1040,1050)];
  const entry=entries([root],{service:'app',startMs:0,endMs:2000})[0]!;
  const w=mount(EntryTimeline,{props:{spans,entry}});
  const sqlRow=()=>w.findAll('.tr-default-row').find(r=>r.text().includes(sql.endpointName))!;
  expect(w.findAll('.tr-default-row')).toHaveLength(3);
  expect(sqlRow().get('.tr-branch-toggle').attributes('aria-expanded')).toBe('false');
  expect(w.text()).not.toContain('响应结束后仍有');
  await sqlRow().get('.tr-branch-toggle').trigger('click');
  expect(w.findAll('.tr-default-row')).toHaveLength(4);
  await sqlRow().get('.tr-branch-toggle').trigger('click');
  expect(w.findAll('.tr-default-row')).toHaveLength(3);
  await w.get('[data-testid="fold-components"]').setValue(false);
  expect(w.findAll('.tr-default-row')).toHaveLength(4);
  expect(w.findAll('.tr-group-toggle,.tr-branch-toggle')).toHaveLength(0);
  await w.get('[data-testid="fold-components"]').setValue(true);
  expect(w.findAll('.tr-default-row')).toHaveLength(3);
  await w.setProps({matchKeys:[JSON.stringify([db.traceId,db.segmentId,db.spanId])]});
  expect(w.findAll('.tr-default-row')).toHaveLength(4);
  w.unmount();
});

it('uses response coverage for group totals, preserves crossing span tails and avoids repeated late-branch labels',async()=>{
  const entrySpan={...root,endTime:1200};
  const late:NativeSpan={...redis(4,'get',1100,301100),component:'JdkThreading',type:'Local',endpointName:'SwRunnableWrapper/OkHttp TaskRunner'};
  const after:NativeSpan={...redis(5,'get',1250,1260),parentSpanId:4};
  const spans=[entrySpan,redis(1,'get',1010,1070),redis(2,'set',1050,1110),late,after];
  const entry=entries([entrySpan],{service:'app',startMs:0,endMs:2000})[0]!;
  const w=mount(EntryTimeline,{props:{spans,entry}});
  const task=()=>w.findAll('.tr-default-row').find(r=>r.text().includes(late.endpointName))!;
  const group=()=>w.get('.http-group');
  expect(group().get('.http-percent').text()).toBe('50%');
  expect(group().get('.http-duration').text()).toContain('100');
  expect(group().get('.http-duration').attributes('title')).toContain('累计');
  expect(task().find('.http-after-band').exists()).toBe(true);
  expect(task().get('.http-percent').text()).toBe('50%');
  expect(w.findAll('.http-response-note')).toHaveLength(1);
  const fullDuration=task().get('.http-duration').text();
  await w.get('[data-testid="response-only"]').setValue(true);
  expect(task().get('.http-duration').text()).toBe(fullDuration);
  expect(task().get('.http-response-line').attributes('style')).toContain('left: 80%');
  expect(task().get('.http-after-band').attributes('style')).toContain('left: 80%');
  expect(task().get('.http-after-band').attributes('style')).toContain('width: 20%');
  expect(w.text()).toContain('右侧时间轴压缩');
  expect(w.findAll('.tr-default-row')).toHaveLength(3);
  expect(task().get('.http-duration').attributes('title')).toContain('完整 Span');
  expect(task().get('.http-percent').text()).toBe('50%');
  w.unmount();
});
