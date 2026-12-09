// SPDX-License-Identifier: Apache-2.0
import { describe, expect, it } from 'vitest';
import type { NativeSpan } from '@/api/client';
import { coverage, entries, filterEntries, descendants } from './entry';
import { forest, timelineRows, maxDuration } from './timeline';
function span(overrides: Partial<NativeSpan> = {}): NativeSpan {
  return {traceId:'t',segmentId:'s',spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',
    serviceInstanceName:'i',startTime:0,endTime:1000,endpointName:'POST:/orders',
    type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[],...overrides};
}
const scope = {service:'app',startMs:0,endMs:10000};
describe('HTTP entry analysis', () => {
  it('ranks the entry duration rather than background or downstream spans', () => {
    const a=span({endTime:263});
    const b=span({segmentId:'s2',endTime:800});
    const rows=entries([a,b,span({spanId:1,type:'Local',endTime:300000}),
      span({spanId:2,type:'Exit',endTime:9000}),span({segmentId:'s3',serviceCode:'other'})],scope);
    expect(rows.map(x=>x.duration)).toEqual([800,263]);
  });
  it('applies method, route, state and tags to the same entry and retains repeated entries', () => {
    const a=span({tags:[{key:'k',value:'v'}]});
    const b=span({spanId:1,endpointName:'GET:/orders',isError:true});
    const rows=entries([a,b,a,span({spanId:2,type:'Exit',isError:true})],scope);
    expect(rows).toHaveLength(2);
    expect(filterEntries(rows,{method:'POST',state:'ERROR'})).toHaveLength(0);
    expect(filterEntries(rows,{method:'POST',tagKey:'k',tagValue:'v'})).toHaveLength(1);
    expect(filterEntries(rows,{method:'GET',tagKey:'k',tagValue:'v'})).toHaveLength(0);
  });
  it('rejects unknown protocol, invalid time and other service', () => {
    expect(entries([span({layer:''}),span({startTime:10001,endTime:11000}),
      span({endTime:-1}),span({serviceCode:'other'})],scope)).toEqual([]);
  });
  it('unions overlapping same-segment children and excludes uncertain clocks', () => {
    const a=span();
    const data=[a,span({spanId:1,parentSpanId:0,type:'Local',startTime:100,endTime:500}),
      span({spanId:2,parentSpanId:0,type:'Exit',startTime:300,endTime:700}),
      span({spanId:3,parentSpanId:0,type:'Local',startTime:1000,endTime:300000}),
      span({segmentId:'orphan',spanId:0,parentSpanId:9,type:'Local'})];
    const entry=entries([a],scope)[0]!;
    expect(descendants(data,entry)).toHaveLength(3);
    expect(coverage(data,entry)).toEqual({covered:600,uncovered:400,excluded:0,uncertain:1});
  });
  it('does not infer a method from conflicting evidence', () => {
    expect(entries([span({tags:[{key:'http.method',value:'GET'}]})],scope)[0]!.method).toBe('');
  });
});

describe('response timeline',()=>{
  it('folds component siblings but preserves errors and the complete response-after branch',()=>{
    const a=span();
    const first=span({spanId:1,parentSpanId:0,type:'Exit',endpointName:'SQL',startTime:10,endTime:20});
    const second=span({spanId:2,parentSpanId:0,type:'Exit',endpointName:'SQL',startTime:30,endTime:60});
    const bad=span({spanId:3,parentSpanId:0,type:'Exit',endpointName:'SQL',startTime:70,endTime:90});
    const error=span({spanId:4,parentSpanId:3,type:'Local',isError:true,startTime:75,endTime:80});
    const after=span({spanId:5,parentSpanId:0,type:'Local',startTime:1001,endTime:300000});
    const root=forest([a,first,second,bad,error,after]);
    const entry=entries([a],scope)[0]!;
    const rows=timelineRows(root,entry,false,true,new Set());
    const group=rows.find(r=>r.group)!;
    expect(group.members).toHaveLength(2);
    expect(maxDuration(group)).toBe(30);
    expect(rows.some(r=>r.members.some(n=>n.span.spanId===4))).toBe(true);
    expect(rows.some(r=>r.members.some(n=>n.span.spanId===5))).toBe(false);
    expect(timelineRows(root,entry,true,true,new Set()).some(r=>r.members.some(n=>n.span.spanId===5))).toBe(true);
    const opened=timelineRows(root,entry,false,true,new Set([group.key]));
    expect(opened.filter(r=>!r.group&&[1,2].includes(r.members[0]!.span.spanId))).toHaveLength(2);
    expect(opened.some(r=>r.group&&r.key===group.key)).toBe(false);
    expect(opened.find(r=>r.members[0]!.span===first)?.expandedGroup?.key).toBe(group.key);
  });
  it('keeps invalid and ambiguous references in full view',()=>{
    const a=span();
    const missing=span({spanId:1,parentSpanId:999,type:'Local'});
    const cycle=span({spanId:2,parentSpanId:2,type:'Local'});
    const entry=entries([a],scope)[0]!;
    const rows=timelineRows(forest([a,missing,cycle]),entry,true,true,new Set());
    expect(rows).toHaveLength(3);
    expect(rows.filter(r=>r.members[0]!.warning)).toHaveLength(2);
  });
});

describe('component grouping',()=>{
  it('leaves singleton operations visible without moving across intervening siblings or parents',()=>{
    const root=span();
    const redis=(id:number,op:string,start:number,extra:Partial<NativeSpan>={})=>span({spanId:id,parentSpanId:0,component:'Jedis',type:'Exit',endpointName:'Jedis/'+op,startTime:start,endTime:start+10,...extra});
    const a=redis(1,'get',10),b=redis(3,'set',30),c=redis(5,'del',50,{parentSpanId:4});
    const sql=span({spanId:2,parentSpanId:0,component:'Mysql',type:'Exit',endpointName:'SQL',startTime:20,endTime:25});
    const branch=span({spanId:4,parentSpanId:0,component:'Unknown',type:'Local',startTime:40,endTime:90});
    const bad=redis(6,'get',60,{isError:true});
    const data=[root,a,sql,b,branch,c,bad],entry=entries([root],scope)[0]!,tree=forest(data);
    const rows=timelineRows(tree,entry,true,true,new Set());
    const groups=rows.filter(r=>r.group);
    expect(groups).toHaveLength(0);
    expect(rows.some(r=>!r.group&&r.members[0]!.span.spanId===6)).toBe(true);
    expect(timelineRows(tree,entry,true,false,new Set()).filter(r=>!r.group)).toHaveLength(data.length);
  });
  it('keeps selected entry ancestors and matched descendant paths visible',()=>{
    const upstream=span({spanId:0,component:'Spring',type:'Local'});
    const entrySpan=span({spanId:1,parentSpanId:0});
    const parent=span({spanId:2,parentSpanId:1,component:'Mybatis',type:'Local'});
    const match=span({spanId:3,parentSpanId:2,component:'Jedis',type:'Exit'});
    const entry=entries([entrySpan],scope)[0]!;
    const rows=timelineRows(forest([upstream,entrySpan,parent,match]),entry,true,true,new Set(),new Set([JSON.stringify(['t','s',3])]));
    expect(rows.filter(r=>!r.group).map(r=>r.members[0]!.span.spanId)).toEqual([0,1,2,3]);
  });
});

it('does not fold different segments into one component group even with the same cross-segment parent',()=>{
  const root=span(),entry=entries([root],scope)[0]!;
  const a=span({spanId:1,parentSpanId:0,component:'Jedis',type:'Exit'});
  const b=span({segmentId:'async',spanId:0,parentSpanId:-1,component:'Jedis',type:'Exit',refs:[{traceId:'t',parentSegmentId:'s',parentSpanId:0}] as NativeSpan['refs']});
  const groups=timelineRows(forest([root,a,b]),entry,true,true,new Set()).filter(r=>r.group);
  expect(groups).toHaveLength(0);
});

describe('preserve official hierarchy and sibling order',()=>{
  const wrapper=(segmentId:string,id:number,parentSpanId:number,name:string,refs:NativeSpan['refs']=[])=>span({segmentId,spanId:id,parentSpanId,component:'JdkThreading',type:'Local',endpointName:'SwRunnableWrapper/CommonThreadPool-'+name,refs,startTime:50,endTime:100});
  const redis=(segmentId:string,id:number,parentSpanId:number,op:string)=>span({segmentId,spanId:id,parentSpanId,type:'Exit',component:'Jedis',endpointName:'Jedis/'+op,startTime:60,endTime:70});
  const ref=(segmentId:string,parentSpanId:number)=>[{traceId:'t',parentSegmentId:segmentId,parentSpanId}] as NativeSpan['refs'];
  it('keeps numbered wrappers, nested wrappers and separate Redis branches in input order',()=>{
    const root=span();
    // Deliberately non-monotonic timestamps: official waterfall uses
    // returned sibling order, not chronological sorting.
    const a=wrapper('a',0,-1,'27',ref('s',0));a.startTime=80;
    const aInner=wrapper('a',1,0,'27');
    const b=wrapper('b',0,-1,'4',ref('s',0));b.startTime=10;
    const bInner=wrapper('b',1,0,'4');
    const aGet=redis('a',2,1,'hmget');
    const bGet=redis('b',2,1,'sync'),bSet=redis('b',3,1,'set');
    const data=[root,a,aInner,aGet,b,bInner,bGet,bSet];
    const e=entries([root],scope)[0]!,tree=forest(data,true);
    const plain=timelineRows(tree,e,true,false,new Set());
    expect(plain.map(r=>r.members[0]!.span)).toEqual(data);
    expect(plain.map(r=>r.depth)).toEqual([0,1,2,3,1,2,3,3]);
    const folded=timelineRows(tree,e,true,true,new Set());
    expect(folded.filter(r=>!r.group).map(r=>r.members[0]!.span)).toEqual([root,a,aInner,aGet,b,bInner]);
    expect(folded.filter(r=>r.group).map(r=>[r.members.map(n=>n.span.segmentId),r.depth])).toEqual([[['b','b'],3]]);
    const summarized=timelineRows(tree,e,true,true,new Set(),new Set(),true);
    const thread=summarized.find(r=>r.group&&r.label==='SwRunnableWrapper/CommonThreadPool')!;
    expect(thread.members.map(n=>n.span)).toEqual([a,b]);
    expect(thread.depth).toBe(1);
    const opened=timelineRows(tree,e,true,true,new Set([thread.key]),new Set(),true);
    expect(opened.filter(r=>!r.group).map(r=>[r.members[0]!.span,r.depth])).toEqual([[root,0],[a,1],[aInner,2],[aGet,3],[b,1],[bInner,2]]);
    const allOpen=timelineRows(tree,e,true,true,new Set([thread.key,...opened.filter(r=>r.group).map(r=>r.key)]),new Set(),true);
    expect(allOpen.filter(r=>!r.group).map(r=>[r.members[0]!.span,r.depth])).toEqual(plain.map(r=>[r.members[0]!.span,r.depth]));
  });
  it('does not hide actual nonleaf component boundaries or join nonconsecutive thread branches',()=>{
    const root=span(),a=wrapper('a',0,-1,'27',ref('s',0)),b=wrapper('b',0,-1,'4',ref('s',0));
    const sql=span({spanId:1,parentSpanId:0,component:'MyBatis',type:'Local',endpointName:'update'});
    const jdbc=span({spanId:2,parentSpanId:1,component:'Mysql',type:'Exit',endpointName:'execute'});
    const rows=timelineRows(forest([root,a,sql,jdbc,b],true),entries([root],scope)[0]!,true,true,new Set(),new Set(),true);
    expect(rows.filter(r=>!r.group).map(r=>r.members[0]!.span)).toEqual([root,a,sql,jdbc,b]);
    expect(rows.some(r=>r.group)).toBe(false);
  });
});

it('collapses the actual SQL node without changing its identity or sibling order',()=>{
  const root=span(),sql=span({spanId:1,parentSpanId:0,type:'Local',component:'MyBatis',endpointName:'DefaultSqlSession.selectList'});
  const jdbc=span({spanId:2,parentSpanId:1,type:'Local',component:'ShardingSphere'});
  const db=span({spanId:3,parentSpanId:2,type:'Exit',component:'Mysql',isError:true});
  const close=span({spanId:4,parentSpanId:1,type:'Local',component:'AlibabaDruid'});
  const sibling=span({spanId:5,parentSpanId:0,type:'Exit',component:'Jedis'});
  const tree=forest([root,sql,jdbc,db,close,sibling],true),e=entries([root],scope)[0]!;
  const before=timelineRows(tree,e,true,true,new Set());
  const sqlRow=before.find(r=>r.members[0]!.span===sql)!;
  expect(sqlRow.branch).toMatchObject({count:3,errors:1,collapsed:false});
  const after=timelineRows(tree,e,true,true,new Set(),new Set(),false,new Set([sqlRow.key]));
  expect(after.map(r=>r.members[0]!.span)).toEqual([root,sql,sibling]);
  expect(after[1]!.branch).toMatchObject({count:3,errors:1,collapsed:true});
  expect(after[1]!.depth).toBe(sqlRow.depth);
  expect(timelineRows(tree,e,true,true,new Set())).toEqual(before);
});

it('treats DefaultSqlSession as one folding unit and leaves internal spans verbatim',()=>{
  const root=span();
  const sql=span({spanId:1,parentSpanId:0,type:'Local',component:'MyBatis',endpointName:'org.apache.ibatis.session.defaults.DefaultSqlSession.selectList(java.lang.String,java.lang.Object)'});
  const jdbc=span({spanId:2,parentSpanId:1,type:'Local',component:'ShardingSphere',endpointName:'/ShardingSphere/JDBCRootInvoke/'});
  const route=span({spanId:3,parentSpanId:2,type:'Local',component:'ShardingSphere',endpointName:'/ShardingSphere/routeSQL/'});
  const rewrite=span({spanId:4,parentSpanId:2,type:'Local',component:'ShardingSphere',endpointName:'/ShardingSphere/rewriteSQL/'});
  const execute=span({spanId:5,parentSpanId:2,type:'Local',component:'ShardingSphere',endpointName:'/ShardingSphere/executeSQL/'});
  const db=span({spanId:6,parentSpanId:5,type:'Exit',component:'Mysql',isError:true});
  const close=span({spanId:7,parentSpanId:1,type:'Local',component:'AlibabaDruid'});
  const redis1=span({spanId:8,parentSpanId:0,type:'Exit',component:'Jedis'});
  const redis2=span({spanId:9,parentSpanId:0,type:'Exit',component:'Jedis'});
  const data=[root,sql,jdbc,route,rewrite,execute,db,close,redis1,redis2];
  const tree=forest(data,true),e=entries([root],scope)[0]!;
  const rows=timelineRows(tree,e,true,true,new Set());
  expect(rows.filter(r=>r.group).map(r=>r.members.map(n=>n.span.spanId))).toEqual([[8,9]]);
  const internal=rows.filter(r=>r.members[0]!.span.spanId>=2&&r.members[0]!.span.spanId<=7);
  expect(internal.map(r=>r.members[0]!.span)).toEqual(data.slice(2,8));
  expect(internal.map(r=>r.depth)).toEqual([2,3,3,3,4,2]);
  expect(internal.every(r=>!r.group&&!r.branch)).toBe(true);
  const sqlRow=rows.find(r=>r.members[0]!.span===sql)!;
  expect(sqlRow.branch).toMatchObject({count:6,errors:1,collapsed:false});
  const closed=timelineRows(tree,e,true,true,new Set(),new Set(),false,new Set([sqlRow.key]));
  expect(closed.map(r=>r.members[0]!.span.spanId)).toEqual([0,1,8]);
  expect(closed[1]!.branch).toMatchObject({count:6,errors:1,collapsed:true});
});
