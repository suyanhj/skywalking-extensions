// SPDX-License-Identifier: Apache-2.0
import type { MqeEntity, ExpressionResult } from '@skywalking-horizon-ui/api-client';
import type { NativeSpan } from '@/api/client';
import { bffClient } from '@/api/client';
import type { Query } from './query';
import {descendants,type Entry} from './entry';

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

export type DependencyKind='database'|'cache'|'mq'|'downstream';
export const dependencyLayers:Record<DependencyKind,string>={database:'virtual_database',cache:'virtual_cache',mq:'virtual_mq',downstream:'general'};
export interface DependencyCandidate {kind:DependencyKind;name:string;count:number}
export interface MetricService {id:string;name:string;normal:boolean|null;group?:string}
/** OAP RPCAnalysisListener maps unaliased DB/cache/MQ peers to virtual service names.
 * Only associated spans with the correct layer/type qualify. Never infer a
 * virtual service from a component name, tag, partial address or an unrelated trace. */
export function dependencyCandidates(spans:NativeSpan[],entry:Entry):DependencyCandidate[]{
  const found=new Map<string,DependencyCandidate>();
  function add(kind:DependencyKind,name:string){
    if(!name||name==='No Peer')return;
    const key=JSON.stringify([kind,name]),old=found.get(key);
    if(old)old.count++;else found.set(key,{kind,name,count:1});
  }
  for(const s of descendants(spans,entry)){
    const type=s.type?.toUpperCase(),layer=s.layer?.toUpperCase();
    if(type==='EXIT'){
      if(layer==='DATABASE')add('database',s.peer);
      else if(layer==='CACHE')add('cache',s.peer);
      else if(layer==='MQ')add('mq',s.peer);
    }
    if(type==='ENTRY'&&layer==='MQ')add('mq',s.peer);
    if(type==='ENTRY'&&s.serviceCode!==entry.span.serviceCode)add('downstream',s.serviceCode);
  }
  return [...found.values()].sort((a,b)=>a.kind.localeCompare(b.kind)||b.count-a.count||a.name.localeCompare(b.name));
}
export function confirmDependency(candidate:DependencyCandidate,roster:readonly MetricService[]):MetricService|undefined{
  const matches=roster.filter(s=>s.name===candidate.name&&s.normal===(candidate.kind==='downstream'));
  return matches.length===1?matches[0]:undefined;
}
export function dependencyMetricSpecs(kind:DependencyKind,service:MetricService):MetricSpec[]{
  if(!service.name||service.normal!==(kind==='downstream'))return [];
  const entity={serviceName:service.name,normal:service.normal};
  const spec=(title:string,expression:string,unit:string):MetricSpec=>({title,expression,unit,entity});
  const access=(prefix:string,title:string,withPercentiles=true)=>[
    spec(title+' · 请求量',prefix+'_cpm','RPM'),
    spec(title+' · 平均延迟',prefix+'_resp_time','ms'),
    spec(title+' · 成功率',prefix+'_sla/100','%'),
    ...(withPercentiles?[spec(title+' · 延迟分位数',prefix+"_percentile{p='50,75,90,95,99'}",'ms')]:[]),
  ];
  if(kind==='database')return access('database_access','数据库');
  if(kind==='cache')return [...access('cache_access','缓存'),...access('cache_read','读'),...access('cache_write','写')];
  if(kind==='mq')return [
    spec('生产量','mq_service_produce_cpm','RPM'),
    spec('消费量','mq_service_consume_cpm','RPM'),
    spec('平均传输延迟','mq_service_consume_latency','ms'),
    spec('生产成功率','mq_service_produce_sla/100','%'),
    spec('消费成功率','mq_service_consume_sla/100','%'),
    spec('传输延迟分位数',"mq_service_consume_percentile{p='50,75,90,95,99'}",'ms'),
  ];
  return access('service','下游服务');
}
export function instanceHealthSpecs(service:{name:string;normal:boolean},span:NativeSpan):MetricSpec[]{
  if(service.name!==span.serviceCode||!service.normal||!span.serviceInstanceName)return [];
  const entity={serviceName:service.name,normal:true,serviceInstanceName:span.serviceInstanceName};
  const data=[
    ['实例 · 请求量','service_instance_cpm','RPM'],['实例 · 平均延迟','service_instance_resp_time','ms'],
    ['实例 · 错误率','100 - service_instance_sla/100','%'],
    ['JVM Heap 上限','instance_jvm_memory_heap_max/1048576','MiB'],
    ['JVM Non-heap','instance_jvm_memory_noheap/1048576','MiB'],
    ['JVM Non-heap 上限','instance_jvm_memory_noheap_max/1048576','MiB'],
    ['JVM 活跃线程','instance_jvm_thread_live_count','线程'],
    ['JVM 守护线程','instance_jvm_thread_daemon_count','线程'],
    ['JVM 峰值线程','instance_jvm_thread_peak_count','线程'],
    ['JVM Runnable','instance_jvm_thread_runnable_state_thread_count','线程'],
    ['JVM Blocked','instance_jvm_thread_blocked_state_thread_count','线程'],
    ['JVM Waiting','instance_jvm_thread_waiting_state_thread_count','线程'],
    ['JVM Timed waiting','instance_jvm_thread_timed_waiting_state_thread_count','线程'],
  ];
  return data.map(([title,expression,unit])=>({title:title!,expression:expression!,unit:unit!,entity}));
}
/** Official datasource meter uses name/status labels, all values are connection counts. */
export function datasourceCards(spec:MetricSpec,result:ExpressionResult,startMs:number,endMs:number):PoolMetricResult{
  const pools=new Map<string,MetricCard[]>();
  if(result.type!=='TIME_SERIES_VALUES'||result.error)return {pools,error:result.error||'OAP 未返回连接池时间序列'};
  for(const row of result.results??[]){
    const name=row.metric?.labels?.find(x=>x.key==='name')?.value;
    const status=row.metric?.labels?.find(x=>x.key==='status')?.value;
    if(!name||!status)continue;
    const s=metricSeries({...result,results:[row]},startMs,endMs)[0];
    if(!s)continue;
    const points:MetricSeries['points']=s.points.map(([at,n])=>[at,n!==null&&n>=0?n:null]);
    if(!points.some(p=>p[1]!==null))continue;
    const card=pools.get(name)?.[0]??{spec,series:[]};
    if(!card.series.some(x=>x.name===status))card.series.push({name:status,points});
    pools.set(name,[card]);
  }
  return {pools};
}
export async function readDatasourceMetrics(service:{name:string;normal:boolean},span:NativeSpan,q:Query,signal:AbortSignal):Promise<PoolMetricResult>{
  const pools=new Map<string,MetricCard[]>();
  if(service.name!==span.serviceCode||!service.normal||!span.serviceInstanceName)return {pools};
  const spec:MetricSpec={title:'数据库连接池',expression:'meter_datasource',unit:'连接',entity:{serviceName:service.name,normal:true,serviceInstanceName:span.serviceInstanceName}};
  try{
    const response=await bffClient.mqe.exec({expression:spec.expression,entity:spec.entity,step:'MINUTE',startMs:q.startMs,endMs:q.endMs},signal);
    return datasourceCards(spec,response.result,q.startMs,q.endMs);
  }catch(e){return {pools,error:String(e)};}
}

type ChartGroup={title:string;members:readonly (readonly [string,string])[]};
const percentiles=(prefix:string)=>prefix+"_percentile{p='50,75,90,95,99'}";
const chartGroups:Record<string,ChartGroup[]>={
  traffic:[
    {title:'请求量',members:[['service_cpm','服务'],['endpoint_cpm','接口'],['service_instance_cpm','实例']]},
    {title:'错误率',members:[['100 - service_sla/100','服务'],['100 - endpoint_sla/100','接口'],['100 - service_instance_sla/100','实例']]},
  ],
  jvm:[
    {title:'JVM 内存',members:[['instance_jvm_memory_heap/1048576','Heap'],['instance_jvm_memory_heap_max/1048576','Heap 上限'],['instance_jvm_memory_noheap/1048576','Non-heap'],['instance_jvm_memory_noheap_max/1048576','Non-heap 上限']]},
    {title:'GC 次数',members:[['instance_jvm_young_gc_count','Young GC'],['instance_jvm_old_gc_count','Old GC']]},
    {title:'GC 耗时',members:[['instance_jvm_young_gc_time','Young GC'],['instance_jvm_old_gc_time','Old GC']]},
    {title:'JVM 线程数量',members:[['instance_jvm_thread_live_count','Live'],['instance_jvm_thread_daemon_count','Daemon'],['instance_jvm_thread_peak_count','Peak']]},
    {title:'JVM 线程状态',members:[['instance_jvm_thread_runnable_state_thread_count','Runnable'],['instance_jvm_thread_blocked_state_thread_count','Blocked'],['instance_jvm_thread_waiting_state_thread_count','Waiting'],['instance_jvm_thread_timed_waiting_state_thread_count','Timed waiting']]},
  ],
  database:[
    {title:'数据库 · 响应延迟',members:[['database_access_resp_time','平均'],[percentiles('database_access'),'分位数']]},
  ],
  cache:[
    {title:'缓存 · 请求量',members:[['cache_access_cpm','总访问'],['cache_read_cpm','读'],['cache_write_cpm','写']]},
    {title:'缓存 · 平均延迟',members:[['cache_access_resp_time','总访问'],['cache_read_resp_time','读'],['cache_write_resp_time','写']]},
    {title:'缓存 · 成功率',members:[['cache_access_sla/100','总访问'],['cache_read_sla/100','读'],['cache_write_sla/100','写']]},
  ],
  mq:[
    {title:'MQ · 消息流量',members:[['mq_service_produce_cpm','生产'],['mq_service_consume_cpm','消费']]},
    {title:'MQ · 成功率',members:[['mq_service_produce_sla/100','生产'],['mq_service_consume_sla/100','消费']]},
    {title:'MQ · 传输延迟',members:[['mq_service_consume_latency','平均'],[percentiles('mq_service_consume'),'分位数']]},
  ],
  downstream:[
    {title:'下游服务 · 响应延迟',members:[['service_resp_time','平均'],[percentiles('service'),'分位数']]},
  ],
};
/** Display-only grouping of explicitly comparable metrics; no sums, no extra
 * queries and no unit conversion. A missing member remains missing, not zero.
 * Each input is aligned to the same minute buckets by metricSeries(). */
export function groupedMetricCards(category:string,cards:readonly MetricCard[]):MetricCard[]{
  const groups=chartGroups[category]??[];
  const byExpression=new Map(cards.map(c=>[c.spec.expression,c]));
  const used=new Set<MetricCard>();
  const result:MetricCard[]=[];
  for(const card of cards){
    if(used.has(card))continue;
    const group=groups.find(g=>g.members.some(([expression])=>expression===card.spec.expression));
    if(!group){result.push(card);continue;}
    const members=group.members.flatMap(([expression,label])=>{
      const c=byExpression.get(expression);
      return c&&c.spec.unit===card.spec.unit&&!used.has(c)?[{card:c,label}]:[];
    });
    if(members.length<2){result.push(card);continue;}
    const series:MetricSeries[]=[];const errors:string[]=[];const missing:string[]=[];
    for(const {card:c,label} of members){
      used.add(c);
      if(c.error)errors.push(label+'：'+c.error);
      if(!c.series.length&&!c.error)missing.push(label);
      for(const s of c.series){
        const multi=c.spec.expression.includes('_percentile{')||c.series.length>1;
        series.push({...s,name:multi?label+' · '+s.name:label});
      }
    }
    if(series.length&&missing.length)errors.push('无有效样本：'+missing.join('、'));
    result.push({spec:{...card.spec,title:group.title,expression:members.map(m=>m.card.spec.expression).join(' ; ')},series,error:errors.length?errors.join('；'):undefined});
  }
  return result;
}
