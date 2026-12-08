// SPDX-License-Identifier: Apache-2.0
import type { MqeEntity, ExpressionResult } from '@skywalking-horizon-ui/api-client';
import type { NativeSpan } from '@/api/client';
import { bffClient } from '@/api/client';
import type { Query } from './query';

export interface MetricSpec {
  title:string;
  expression:string;
  unit:string;
  entity:MqeEntity;
}
export interface MetricSeries {
  name:string;
  points:[number,number|null][];
}
export interface MetricCard {
  spec:MetricSpec;
  series:MetricSeries[];
  error?:string;
}
export function metricSpecs(service:{name:string;normal:boolean},span:NativeSpan,
  knownEndpoint:boolean,knownInstance:boolean):MetricSpec[] {
  if(service.name!==span.serviceCode)return [];
  const entity={serviceName:service.name,normal:service.normal};
  const specs:MetricSpec[]=[];
  function add(scope:string,metric:string,expression:string,unit:string,target:MqeEntity){
    specs.push({title:scope+' · '+metric,expression,unit,entity:target});
  }
  function traffic(scope:string,prefix:string,target:MqeEntity){
    add(scope,'请求量',prefix+'_cpm','RPM',target);
    add(scope,'延迟分位数',prefix+"_percentile{p='50,95,99'}",'ms',target);
    add(scope,'错误率','100 - '+prefix+'_sla/100','%',target);
  }
  traffic('服务','service',entity);
  if(knownEndpoint&&span.endpointName)traffic('接口','endpoint',{...entity,endpointName:span.endpointName});
  if(knownInstance&&span.serviceInstanceName){
    const target={...entity,serviceInstanceName:span.serviceInstanceName};
    add('实例','JVM CPU','instance_jvm_cpu','%',target);
    add('实例','JVM Heap','instance_jvm_memory_heap/1048576','MiB',target);
    add('实例','Young GC 次数','instance_jvm_young_gc_count','次',target);
    add('实例','Old GC 次数','instance_jvm_old_gc_count','次',target);
    add('实例','Young GC 耗时','instance_jvm_young_gc_time','ms',target);
    add('实例','Old GC 耗时','instance_jvm_old_gc_time','ms',target);
  }
  return specs;
}
export function metricSeries(result:ExpressionResult,startMs:number,endMs:number):MetricSeries[]{
  if(result.type!=='TIME_SERIES_VALUES'||result.error)return [];
  const first=Math.floor(startMs/60000)*60000,last=Math.floor(endMs/60000)*60000;
  if(!Number.isFinite(first)||!Number.isFinite(last)||last<first||last-first>3600000)return [];
  const series:MetricSeries[]=[];
  for(const [i,row] of (result.results??[]).entries()){
    const points=new Map<number,number|null>();
    for(const v of row.values??[]){
      const at=Number(v.id);
      // The pinned Horizon API exposes epoch-ms bucket ids. Never infer
      // timestamps from array order or fill missing metrics with zero.
      if(!v.id||!Number.isSafeInteger(at)||at<first||at>last||at%60000!==0)continue;
      const raw=v.value;
      const n=raw===null||raw===undefined||raw.trim()===''?NaN:Number(raw);
      points.set(at,Number.isFinite(n)?n:null);
    }
    if(![...points.values()].some(v=>v!==null))continue;
    const data:MetricSeries['points']=[];
    for(let at=first;at<=last;at+=60000)data.push([at,points.get(at)??null]);
    series.push({name:row.metric?.labels?.map(l=>l.key+'='+l.value).join(' · ')||String(i+1),points:data});
  }
  return series;
}
export async function readMetrics(spec:MetricSpec,q:Query,signal:AbortSignal):Promise<MetricCard>{
  try{
    const response=await bffClient.mqe.exec({expression:spec.expression,entity:spec.entity,
      step:'MINUTE',startMs:q.startMs,endMs:q.endMs},signal);
    if(response.result.type!=='TIME_SERIES_VALUES'||response.result.error)
      return {spec,series:[],error:response.result.error||'OAP 未返回时间序列'};
    return {spec,series:metricSeries(response.result,q.startMs,q.endMs)};
  }catch(e){return {spec,series:[],error:String(e)};}
}
