// SPDX-License-Identifier: Apache-2.0
import type {EventRow,EventsQueryRequest} from '@skywalking-horizon-ui/api-client';
import type {NativeSpan} from '@/api/client';
export function scopedEvents(rows:EventRow[],layer:string,span:NativeSpan,start:number,end:number){
  const unique=new Map<string,EventRow>();
  for(const row of rows){
    if(!row.uuid||row.layer?.toUpperCase()!==layer.toUpperCase()||row.source?.service!==span.serviceCode)continue;
    if(row.source.serviceInstance&&row.source.serviceInstance!==span.serviceInstanceName)continue;
    if(row.source.endpoint&&row.source.endpoint!==span.endpointName)continue;
    const first=row.startTime>0&&Number.isFinite(row.startTime)?row.startTime:null;
    const last=row.endTime!==null&&row.endTime>0&&Number.isFinite(row.endTime)?row.endTime:null;
    if(first!==null&&last!==null&&last<first)continue;
    const left=first??last,right=last??first;
    if(left===null||right===null||right<start||left>end)continue;
    if(!unique.has(row.uuid))unique.set(row.uuid,row);
  }
  return [...unique.values()].sort((a,b)=>(a.startTime||a.endTime||0)-(b.startTime||b.endTime||0)||a.uuid.localeCompare(b.uuid));
}

/** ES OAP versions including 10.4.0 store layer as an integer but forward
 * the layer string to a term query. Omit only that optional filter, never
 * the exact service or time range. Caller must hold global events:read.
 * scopedEvents still enforces layer, service, instance and endpoint locally. */
export function entryEventsRequest(span:NativeSpan,startMs:number,endMs:number):EventsQueryRequest{
  if(!span.serviceCode||!Number.isFinite(startMs)||!Number.isFinite(endMs)||endMs<=startMs)
    throw Error('事件查询缺少服务或有效时间范围');
  return {service:span.serviceCode,startMs,endMs,page:1,pageSize:100,order:'DES'};
}
