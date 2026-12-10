// SPDX-License-Identifier: Apache-2.0
import {describe,it,expect,vi,beforeEach} from 'vitest';
import type {NativeSpan} from '@/api/client';
const {list,detail}=vi.hoisted(()=>({list:vi.fn(),detail:vi.fn()}));
vi.mock('@/api/client',()=>({bffClient:{trace:{list,detail}}}));
import {readPage,readEntryPage,createEntryPaging} from './query';
import {parseShare} from './share';
import {MAX_RECORD_RANGE_MS} from '@/utils/recordTimeRange';
const q={layer:'general',serviceId:'app.1',service:'app',startMs:1000,endMs:5000};
const span=(id:string,segment='s'+id,start=2000,end=2400):NativeSpan=>({traceId:id,segmentId:segment,spanId:0,parentSpanId:-1,refs:[],serviceCode:'app',serviceInstanceName:'i',startTime:start,endTime:end,endpointName:'GET:/a',type:'Entry',layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[]});
const page=(ids:string[],hasNext:boolean)=>({native:{api:'queryBasicTraces',reachable:true,traces:ids.map(id=>({traceIds:[id],segmentId:'s'+id})),hasNext}});
beforeEach(()=>{list.mockReset();detail.mockReset();detail.mockImplementation(async(id:string)=>({native:{reachable:true,spans:[span(id)]}}));});
describe('actual OAP paging',()=>{
  it('rejects missing scope and invalid page',async()=>{
    await expect(readPage({...q,serviceId:''},1,()=>true)).rejects.toThrow();
    await expect(readPage(q,0,()=>true)).rejects.toThrow();
    expect(list).not.toHaveBeenCalled();
  });
  it('accepts longer windows and enforces the official seven-day cap for queries and sharing',async()=>{
    list.mockResolvedValue(page([],false));
    const endMs=q.startMs+24*3600000;
    await readPage({...q,endMs},1,()=>true);
    expect(list.mock.calls[0]?.[1]).toMatchObject({startMs:q.startMs,endMs});
    await expect(readPage({...q,endMs:q.startMs+MAX_RECORD_RANGE_MS+1},1,()=>true)).rejects.toThrow();
    expect(list).toHaveBeenCalledTimes(1);
    const params={layer:'general',service:'app.1',trace:'t',segment:'s',span:'0',from:String(q.startMs),to:String(endMs)};
    expect(parseShare(params)?.endMs).toBe(endMs);
    expect(parseShare({...params,to:String(q.startMs+MAX_RECORD_RANGE_MS+1)})).toBeNull();
  });
  it('omits both time parameters only for an exact id, preserves service scope and caches unrestricted detail',async()=>{
    const unbounded={...q,traceId:'t',noTimeRange:true,startMs:0,endMs:0};
    list.mockResolvedValue(page(['t'],false));
    const cache=new Map<string,NativeSpan[]>();
    const first=await readPage(unbounded,1,()=>true,cache);
    expect(first.rows).toHaveLength(1);
    expect(list.mock.calls[0]?.[1]).toMatchObject({serviceId:q.serviceId,traceId:'t'});
    expect(list.mock.calls[0]?.[1]).not.toHaveProperty('startMs');
    expect(list.mock.calls[0]?.[1]).not.toHaveProperty('endMs');
    expect(detail).toHaveBeenCalledWith('t','native',undefined,undefined);
    await readPage(unbounded,2,()=>true,cache);
    expect(detail).toHaveBeenCalledTimes(1);
    await expect(readPage({...unbounded,traceId:''},1,()=>true)).rejects.toThrow();
    await expect(readPage({...unbounded,traceId:'*'},1,()=>true)).rejects.toThrow();
    expect(list).toHaveBeenCalledTimes(2);
  });
  it('fetches only requested page, even far beyond old limit',async()=>{
    list.mockResolvedValue(page(['t'],true));
    const result=await readPage({...q,order:'BY_DURATION'},23,()=>true);
    expect(list).toHaveBeenCalledTimes(1);
    expect(list.mock.calls[0]?.[1]).toMatchObject({pageNum:23,pageSize:20,queryOrder:'BY_DURATION'});
    expect(detail).toHaveBeenCalledTimes(1);
    expect(result).toMatchObject({page:23,hasNext:true,candidates:1,failed:0});
    expect(result).not.toHaveProperty('total');
  });
  it('only displays V1 entries belonging to segments on this page',async()=>{
    list.mockResolvedValue(page(['t','t'],false));
    detail.mockResolvedValue({native:{reachable:true,spans:[span('t'),span('t','other')]}});
    const result=await readPage(q,2,()=>true);
    expect(detail).toHaveBeenCalledTimes(1);
    expect(result.rows.map(e=>e.span.segmentId)).toEqual(['st']);
    expect(result.hasNext).toBe(false);
  });
  it('uses inline V2 spans without another detail request',async()=>{
    list.mockResolvedValue({native:{api:'queryTraces',reachable:true,hasNext:false,traces:[{traceIds:['a'],segmentId:'sa',spans:[span('a')]}]}});
    expect((await readPage(q,1,()=>true)).rows).toHaveLength(1);
    expect(detail).not.toHaveBeenCalled();
  });
  it('sorts entry rows newest or slowest within each OAP page',async()=>{
    list.mockResolvedValue(page(['a','b'],false));
    detail.mockImplementation(async(id:string)=>({native:{reachable:true,spans:[id==='a'?span('a','sa',1000,4000):span('b','sb',2000,2300)]}}));
    expect((await readPage(q,1,()=>true)).rows.map(e=>e.span.traceId)).toEqual(['b','a']);
    expect((await readPage({...q,order:'BY_DURATION'},1,()=>true)).rows.map(e=>e.span.traceId)).toEqual(['a','b']);
  });
  it('pins trace identity and reports failed detail',async()=>{
    list.mockResolvedValue(page(['other','t'],true));
    detail.mockResolvedValue({native:{reachable:false,spans:[]}});
    const result=await readPage({...q,traceId:'t'},1,()=>true);
    expect(detail).toHaveBeenCalledTimes(1);
    expect(detail.mock.calls[0]?.[0]).toBe('t');
    expect(result).toMatchObject({failed:1,rows:[]});
  });
  it('passes the abort signal through and never counts cancelled detail as a failed trace',async()=>{
    const controller=new AbortController();
    list.mockResolvedValue(page(['a','b'],true));
    detail.mockImplementation(async()=>{controller.abort();throw Error('cancelled');});
    const session=createEntryPaging();
    await readEntryPage(q,1,session,()=>true,()=>true,undefined,controller.signal);
    expect(list.mock.calls[0]?.[2]).toBe(controller.signal);
    expect(detail.mock.calls[0]?.[3]).toBe(controller.signal);
    expect(detail).toHaveBeenCalledTimes(1);
    expect(session.nextCandidatePage).toBe(1);
    expect(session.failed).toBe(0);
    expect(session.rows).toEqual([]);
  });
  it('stops before detail fanout if query superseded',async()=>{
    let current=true;list.mockImplementation(async()=>{current=false;return page(['t'],true);});
    await readPage(q,1,()=>current);expect(detail).not.toHaveBeenCalled();
  });
});

describe('HTTP entry paging over OAP candidates',()=>{
  it('skips empty batches, fills pages, carries surplus, and reuses previous pages',async()=>{
    const ids=(a:number,b:number)=>Array.from({length:b-a+1},(_,i)=>'t'+(a+i));
    list.mockImplementation(async(_layer:string,q:{pageNum:number})=>{
      const pages=[['x'],ids(1,12),ids(13,24),ids(25,40),['x2']];
      return page(pages[q.pageNum-1]??[],q.pageNum<5);
    });
    detail.mockImplementation(async(id:string)=>({native:{reachable:true,spans:[id.startsWith('x')?{...span(id),type:'Local'}:span(id)]}}));
    const session=createEntryPaging(),match=()=>true;
    const first=await readEntryPage(q,1,session,match,()=>true);
    expect(first.rows).toHaveLength(20);expect(session.rows).toHaveLength(24);expect(list).toHaveBeenCalledTimes(3);
    const second=await readEntryPage(q,2,session,match,()=>true);
    expect(second.rows).toHaveLength(20);expect(list).toHaveBeenCalledTimes(4);
    expect(second.rows.map(e=>e.span.traceId)).toEqual(expect.arrayContaining(ids(21,24)));
    expect(new Set([...first.rows,...second.rows].map(e=>e.key)).size).toBe(40);
    expect((await readEntryPage(q,1,session,match,()=>true)).rows).toEqual(first.rows);
    expect(list).toHaveBeenCalledTimes(4);
    const last=await readEntryPage(q,3,session,match,()=>true);
    expect(last.rows).toEqual([]);expect(last.hasNext).toBe(false);
  });
  it('deduplicates repeated identities, applies filters before counting, and returns a short final page',async()=>{
    list.mockImplementation(async(_layer:string,q:{pageNum:number})=>page(q.pageNum===1?['a','b']:['a','c'],q.pageNum===1));
    const session=createEntryPaging();
    const result=await readEntryPage(q,1,session,e=>e.span.traceId!=='b',()=>true);
    expect(result.rows.map(e=>e.span.traceId)).toEqual(['a','c']);
    expect(result.hasNext).toBe(false);
    expect(list).toHaveBeenCalledTimes(2);
  });
});

describe('outbound paging',()=>{
  it('fills multiple UI pages from one Trace and never re-reads it for cached surplus',async()=>{
    const query={...q,direction:'outbound' as const,endpointId:'must-not-be-sent'};
    const root=span('a');
    const exits=Array.from({length:43},(_,i)=>({...root,spanId:i+1,type:'Exit',layer:'Http',peer:'remote:443'} as NativeSpan));
    list.mockResolvedValue(page(['a'],false));detail.mockResolvedValue({native:{reachable:true,spans:[root,...exits,{...root,spanId:90,type:'Exit',layer:'Cache'}]}});
    const session=createEntryPaging(),match=()=>true;
    const a=await readEntryPage(query,1,session,match,()=>true);
    const b=await readEntryPage(query,2,session,match,()=>true);
    const c=await readEntryPage(query,3,session,match,()=>true);
    expect([a.rows.length,b.rows.length,c.rows.length]).toEqual([20,20,3]);
    expect(new Set([...a.rows,...b.rows,...c.rows].map(e=>e.key)).size).toBe(43);
    expect(c.hasNext).toBe(false);
    expect(list).toHaveBeenCalledTimes(1);expect(detail).toHaveBeenCalledTimes(1);
    expect(list.mock.calls[0]?.[1].endpointId).toBeUndefined();
  });
  it('reuses confirmed trace details across V1 candidate segments without duplicating Exit rows',async()=>{
    const query={...q,direction:'outbound' as const};
    const a={...span('t'),type:'Exit',layer:'Http'} as NativeSpan,b={...a,segmentId:'other'};
    list.mockResolvedValueOnce(page(['t'],true)).mockResolvedValueOnce({native:{api:'queryBasicTraces',reachable:true,traces:[{traceIds:['t'],segmentId:'other'}],hasNext:false}});
    detail.mockResolvedValue({native:{reachable:true,spans:[a,b]}});
    const result=await readEntryPage(query,1,createEntryPaging(),()=>true,()=>true);
    expect(result.rows.map(r=>r.span.segmentId).sort()).toEqual(['other','st']);
    expect(detail).toHaveBeenCalledTimes(1);
  });
});
