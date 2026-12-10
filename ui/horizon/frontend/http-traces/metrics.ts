// SPDX-License-Identifier: Apache-2.0
import type { MqeEntity, ExpressionResult } from '@skywalking-horizon-ui/api-client';
import type { NativeSpan } from '@/api/client';
import { bffClient } from '@/api/client';
import type { Query } from './query';

/** Fixed minute-resolution context around the selected HTTP entry, independent
 * of the candidate query and of long-lived asynchronous spans. */
export const METRIC_CONTEXT_MINUTES=10;
export function metricContextQuery(q:Query,response:NativeSpan):Query{
  const at=response.startTime;
  return {...q,noTimeRange:false,traceId:undefined,endpointId:undefined,
    startMs:Math.max(0,at-METRIC_CONTEXT_MINUTES*60000),endMs:at+METRIC_CONTEXT_MINUTES*60000};
}

/** Category indices for the observed response within the minute buckets.
 * A sub-minute request occupies its containing bucket, not a full minute of
 * measured execution; a response continuing past the chart has no end mark. */
export function responseBuckets(startMs:number,endMs:number,responseStart:number,responseEnd:number){
  const first=Math.floor(startMs/60000)*60000,last=Math.floor(endMs/60000)*60000;
  if(![first,last,responseStart,responseEnd].every(Number.isFinite)||last<first||responseEnd<responseStart||responseEnd<startMs||responseStart>endMs)return null;
  const from=Math.max(0,Math.floor((responseStart-first)/60000));
  const to=Math.min((last-first)/60000,Math.floor((responseEnd-first)/60000));
  return {from,to,startVisible:responseStart>=startMs,endVisible:responseEnd<=endMs};
}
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

/** Only two explicitly chosen, catalog-confirmed instances, same service.
 * Each expression is fixed; no user-provided MQE is evaluated. */
export function instanceComparisonSpecs(service:{name:string;normal:boolean},current:string,peer:string,
  knownInstances:readonly string[]):MetricSpec[][]{
  if(!service.name||!service.normal||!current||!peer||current===peer||
    !knownInstances.includes(current)||!knownInstances.includes(peer))return [];
  const metrics=[['JVM CPU','instance_jvm_cpu','%'],['JVM Heap','instance_jvm_memory_heap/1048576','MiB'],
    ['Young GC 耗时','instance_jvm_young_gc_time','ms'],['Old GC 耗时','instance_jvm_old_gc_time','ms']] as const;
  return metrics.map(([title,expression,unit])=>[current,peer].map(name=>({
    title,expression,unit,entity:{serviceName:service.name,normal:service.normal,serviceInstanceName:name},
  })));
}
export function combineInstanceMetrics(cards:MetricCard[]):MetricCard|null{
  const first=cards[0];if(!first||cards.length!==2)return null;
  if(cards.some(c=>c.spec.expression!==first.spec.expression||c.spec.entity.serviceName!==first.spec.entity.serviceName))return null;
  const errors:string[]=[];
  const series:MetricSeries[]=[];
  for(const card of cards){
    const name=card.spec.entity.serviceInstanceName??'未知实例';
    if(card.error||!card.series.length){errors.push(name+': '+(card.error||'无有效数据'));continue;}
    for(const s of card.series)series.push({...s,name:name+(card.series.length>1?' · '+s.name:'')});
  }
  return {spec:first.spec,series,error:errors.length?errors.join('；'):undefined};
}

/** One existing instance-scoped meter read. Keep unlike quantities separate,
 * and require explicit pool_name/metric_type labels rather than guessing
 * a pool from a thread suffix. -1 denotes an unavailable custom gauge. */
const poolGroups=[
  {title:'工作线程',unit:'线程',types:['active_size','pool_size','largest_pool_size']},
  {title:'线程配置',unit:'线程',types:['core_pool_size','max_pool_size']},
  {title:'队列',unit:'任务',types:['queue_size','queue_capacity']},
  {title:'累计任务',unit:'任务',types:['task_count','completed_task_count']},
];
export interface PoolMetricResult {pools:Map<string,MetricCard[]>;error?:string}
export function threadPoolCards(spec:MetricSpec,result:ExpressionResult,startMs:number,endMs:number):PoolMetricResult{
  const pools=new Map<string,MetricCard[]>();
  if(result.type!=='TIME_SERIES_VALUES'||result.error)return {pools,error:result.error||'OAP 未返回线程池时间序列'};
  const byPool=new Map<string,Map<string,MetricSeries>>();
  for(const row of result.results??[]){
    const labels=row.metric?.labels??[];
    const pool=labels.find(x=>x.key==='pool_name')?.value;
    const type=labels.find(x=>x.key==='metric_type')?.value;
    if(!pool||!type||!poolGroups.some(g=>g.types.includes(type)))continue;
    const series=metricSeries({...result,results:[row]},startMs,endMs)[0];
    if(!series)continue;
    const points:MetricSeries['points']=series.points.map(([at,n])=>[at,n!==null&&n>=0?n:null]);
    if(!points.some(p=>p[1]!==null))continue;
    const metrics=byPool.get(pool)??new Map<string,MetricSeries>();
    // An instance-scoped pool/type is expected to resolve to one series.
    // Do not merge a duplicate identity into an invented aggregate.
    if(!metrics.has(type))metrics.set(type,{name:type,points});
    byPool.set(pool,metrics);
  }
  for(const [pool,metrics] of byPool){
    const cards=poolGroups.flatMap(group=>{
      const series=group.types.flatMap(type=>{const s=metrics.get(type);return s?[s]:[];});
      return series.length?[{spec:{...spec,title:'线程池 · '+group.title,unit:group.unit},series}]:[];
    });
    if(cards.length)pools.set(pool,cards);
  }
  return {pools};
}
export async function readThreadPoolMetrics(service:{name:string;normal:boolean},span:NativeSpan,q:Query,signal:AbortSignal):Promise<PoolMetricResult>{
  const pools=new Map<string,MetricCard[]>();
  if(service.name!==span.serviceCode||!service.normal||!span.serviceInstanceName)return {pools};
  const spec:MetricSpec={title:'线程池',expression:'meter_thread_pool',unit:'',entity:{serviceName:service.name,normal:true,serviceInstanceName:span.serviceInstanceName}};
  try{
    const response=await bffClient.mqe.exec({expression:spec.expression,entity:spec.entity,step:'MINUTE',startMs:q.startMs,endMs:q.endMs},signal);
    return threadPoolCards(spec,response.result,q.startMs,q.endMs);
  }catch(e){return {pools,error:String(e)};}
}
