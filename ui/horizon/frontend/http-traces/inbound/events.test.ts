// SPDX-License-Identifier: Apache-2.0
import {describe,it,expect} from 'vitest';
import type {EventRow} from '@skywalking-horizon-ui/api-client';
import type {NativeSpan} from '@/api/client';
import {scopedEvents,entryEventsRequest} from './events';
const span={serviceCode:'app',serviceInstanceName:'i',endpointName:'GET:/a'} as NativeSpan;
const row=(p:Partial<EventRow>={}):EventRow=>({uuid:'e',source:{service:'app',serviceInstance:'',endpoint:''},
  name:'Deployment',type:'Normal',message:null,parameters:[],startTime:1000,endTime:2000,layer:'GENERAL',...p});
describe('event scope',()=>{
  it('queries exact service and time without the incompatible ES layer term',()=>{
    const request=entryEventsRequest(span,1200,2100);
    expect(request).toEqual({service:'app',startMs:1200,endMs:2100,page:1,pageSize:100,order:'DES'});
    expect(request).not.toHaveProperty('layer');
    expect(entryEventsRequest(span,1,2).service).toBe('app');
    expect(()=>entryEventsRequest({...span,serviceCode:''},1,2)).toThrow();
    expect(()=>entryEventsRequest(span,2,1)).toThrow();
  });
  it('keeps service and selected instance events only, clips by overlap, rejects invalid dates and duplicate IDs',()=>{
    const base=row();
    const instance=row({uuid:'i',source:{service:'app',serviceInstance:'i',endpoint:'GET:/a'},startTime:0,endTime:1500});
    const rows=[base,base,instance,row({uuid:'wrong',source:{service:'app',serviceInstance:'j',endpoint:''}}),
      row({uuid:'other',source:{service:'other',serviceInstance:'',endpoint:''}}),row({uuid:'layer',layer:'MESH'}),
      row({uuid:'bad',startTime:1900,endTime:1000}),row({uuid:'late',startTime:3000,endTime:null})];
    expect(scopedEvents(rows,'general',span,1200,2100)).toEqual([base,instance]);
  });
});
