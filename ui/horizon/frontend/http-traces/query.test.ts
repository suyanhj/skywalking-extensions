// SPDX-License-Identifier: Apache-2.0
import { describe,it,expect,vi,beforeEach } from 'vitest';
import type { NativeSpan } from '@/api/client';
const { list,detail }=vi.hoisted(()=>({list:vi.fn(),detail:vi.fn()}));
vi.mock('@/api/client',()=>({bffClient:{trace:{list,detail}}}));
import { readSample } from './query';
const q={layer:'general',serviceId:'app.1',service:'app',startMs:1000,endMs:5000};
const span=(id:string):NativeSpan=>({traceId:id,segmentId:'s'+id,spanId:0,parentSpanId:-1,refs:[],
  serviceCode:'app',serviceInstanceName:'i',startTime:2000,endTime:2400,endpointName:'GET:/a',type:'Entry',
  layer:'Http',peer:'',component:'SpringMVC',isError:false,tags:[],logs:[],attachedEvents:[]});
const page=(ids:string[],hasNext:boolean)=>({native:{reachable:true,traces:ids.map(id=>({traceIds:[id]})),hasNext}});
beforeEach(()=>{list.mockReset();detail.mockReset();detail.mockImplementation(async(id:string)=>({native:{reachable:true,spans:[span(id)]}}));});
describe('bounded OAP candidate reads',()=>{
  it('never runs an unscoped query',async()=>{
    await expect(readSample({...q,serviceId:''},()=>true)).rejects.toThrow();
    expect(list).not.toHaveBeenCalled();
  });
  it('defaults to one page and no entry-level predicates at OAP',async()=>{
    list.mockResolvedValue(page(['t'],true));
    const result=await readSample(q,()=>true);
    expect(list).toHaveBeenCalledTimes(1);
    expect(list.mock.calls[0]?.[1]).toMatchObject({serviceId:'app.1',pageNum:1,pageSize:20,queryOrder:'BY_START_TIME'});
    expect(list.mock.calls[0]?.[1]).not.toHaveProperty('minTraceDuration');
    expect(list.mock.calls[0]?.[1]).not.toHaveProperty('traceState');
    expect(result).toMatchObject({candidates:1,capped:true,pages:1,failed:0});
  });
  it('bounds paging and deduplicates IDs even when pages repeat',async()=>{
    list.mockResolvedValue(page(['t'],true));
    const result=await readSample({...q,limit:60,order:'BY_DURATION'},()=>true);
    expect(list).toHaveBeenCalledTimes(3);
    expect(detail).toHaveBeenCalledTimes(1);
    expect(result).toMatchObject({candidates:1,capped:true,pages:3});
  });
  it('pins trace identity and reports unavailable detail',async()=>{
    list.mockResolvedValue(page(['other','t'],true));
    detail.mockResolvedValue({native:{reachable:false,spans:[]}});
    const result=await readSample({...q,traceId:'t',limit:100},()=>true);
    expect(detail).toHaveBeenCalledTimes(1);
    expect(detail.mock.calls[0]?.[0]).toBe('t');
    expect(result).toMatchObject({candidates:1,failed:1,rows:[]});
  });
  it('cancels after a superseded response before detail fanout',async()=>{
    let current=true;
    list.mockImplementation(async()=>{current=false;return page(['t'],true);});
    await readSample(q,()=>current);
    expect(detail).not.toHaveBeenCalled();
  });
});
