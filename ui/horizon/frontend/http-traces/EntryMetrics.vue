<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import {ref,shallowRef,computed,watch,onBeforeUnmount} from 'vue';
import {bffClient} from '@/api/client';
import {useAuthStore} from '@/state/auth';
import type {NativeSpan} from '@/api/client';
import type {Entry} from './entry';
import type {Query} from './query';
import {metricSpecs,instanceHealthSpecs,readMetrics,readThreadPoolMetrics,readDatasourceMetrics,
  dependencyCandidates,confirmDependency,dependencyMetricSpecs,dependencyLayers,METRIC_CONTEXT_MINUTES,groupedMetricCards,
  type DependencyKind,type MetricService,type MetricCard,type MetricSpec} from './metrics';
import MetricSeries from './MetricSeries.vue';
import {confirmExitTarget,linkedDestination,protocolOf,relationSpecs} from './outbound';
type Category='traffic'|'jvm'|'pool'|'datasource'|'relation'|DependencyKind;
interface Result {cards:MetricCard[];notice?:string;pools?:Map<string,MetricCard[]>}
const props=defineProps<{query:Query;span:NativeSpan;response:NativeSpan;entry:Entry;spans:NativeSpan[];services:MetricService[]}>();
const auth=useAuthStore();
const category=ref<Category>('traffic'),target=ref(''),selectedPool=ref('');
const cache=shallowRef(new Map<string,Result>());
const error=ref(''),busy=ref(false);
let generation=0,controller:AbortController|null=null;
let knownEndpoint:boolean|undefined,knownInstance:boolean|undefined;
const rosters=new Map<string,MetricService[]>();
const outbound=computed(()=>props.span.type?.toUpperCase()==='EXIT'&&!!protocolOf(props.span));
const exitLink=computed(()=>outbound.value?linkedDestination(props.spans,props.entry):null);
const deps=computed(()=>outbound.value?[]:dependencyCandidates(props.spans,props.entry));
const definitions:{key:Category;label:string}[]=[
  {key:'traffic',label:'服务 / 接口'},{key:'jvm',label:'JVM'},{key:'pool',label:'线程池'},
  {key:'datasource',label:'数据库连接池'},{key:'database',label:'虚拟数据库'},
  {key:'cache',label:'虚拟缓存'},{key:'mq',label:'虚拟消息队列'},{key:'downstream',label:'下游服务'},
];
const isDependency=(key:Category):key is DependencyKind=>key==='database'||key==='cache'||key==='mq'||key==='downstream';
const tabs=computed<{key:Category;label:string}[]>(()=>outbound.value?[
  {key:'traffic',label:'服务 / 实例'},{key:'jvm',label:'JVM'},{key:'pool',label:'线程池'},
  {key:'relation',label:'客户端关系'},
  ...(exitLink.value?.name?[{key:'downstream' as const,label:'下游服务'}]:[]),
]:definitions.filter(x=>isDependency(x.key)?deps.value.some(d=>d.kind===x.key):x.key==='datasource'?deps.value.some(d=>d.kind==='database'):true));
const candidates=computed(()=>deps.value.filter(d=>d.kind===category.value));
const candidate=computed(()=>candidates.value.find(d=>d.name===target.value));
const selectedService=computed(()=>{const matches=props.services.filter(s=>s.name===props.span.serviceCode&&s.normal===true);return matches.length===1?matches[0]:undefined;});
const eligible=computed(()=>auth.hasVerbOnLayer('metrics:read',props.query.layer)&&
  (props.span.type?.toUpperCase()==='ENTRY'||outbound.value)&&!!selectedService.value&&
  (!outbound.value||auth.hasVerbOnLayer('metrics:read','general/'+encodeURIComponent(selectedService.value?.group??''))));
function allowed(key:Category){
  if(!eligible.value)return false;
  if(key==='relation'||(outbound.value&&key==='downstream'))return auth.hasVerbOnLayer('metrics:read','general');
  if(!isDependency(key))return true;
  if(key==='downstream'){
    // Service group grants are checked again against the matched roster row.
    return auth.hasVerbOnLayer('metrics:read','general');
  }
  return auth.hasVerbOnLayer('metrics:read',dependencyLayers[key]);
}
const cacheKey=computed(()=>JSON.stringify([category.value,isDependency(category.value)?target.value:'']));
const result=computed(()=>cache.value.get(cacheKey.value));
const poolNames=computed(()=>[...(result.value?.pools?.keys()??[])].sort());
const cards=computed(()=>result.value?.pools?result.value.pools.get(selectedPool.value)??[]:groupedMetricCards(category.value,result.value?.cards??[]));
function cancel(){generation++;controller?.abort();controller=null;busy.value=false;error.value='';}
function clear(){
  cancel();cache.value=new Map();rosters.clear();knownEndpoint=undefined;knownInstance=undefined;
  category.value='traffic';target.value='';selectedPool.value='';
}
watch(()=>[props.query,props.span,props.response,props.spans,props.entry,props.services],clear);
onBeforeUnmount(cancel);
function save(key:string,value:Result){
  cache.value=new Map(cache.value).set(key,value);
  selectedPool.value=[...(value.pools?.keys()??[])].sort()[0]??'';
}
async function endpointKnown(service:MetricService,token:number,signal:AbortSignal){
  if(knownEndpoint!==undefined)return knownEndpoint;
  if(!props.span.endpointName)return false;
  try{
    const res=await bffClient.layer.endpoints(props.query.layer,service,props.span.endpointName,20,signal);
    if(token!==generation)return false;
    if(res.reachable)knownEndpoint=res.endpoints.some(e=>e.name===props.span.endpointName);
  }catch{/* unavailable remains retryable */}
  return knownEndpoint??false;
}
async function instanceKnown(service:MetricService,token:number,signal:AbortSignal){
  // The selected Exit was read from the authorized source service's Trace.
  // Its exact instance identity is sufficient even for historical records
  // absent from the recent instance directory; OAP may return no data.
  if(outbound.value)return !!props.span.serviceInstanceName;
  if(knownInstance!==undefined)return knownInstance;
  const lookback=Math.ceil((Date.now()-props.query.startMs)/60000);
  if(!props.span.serviceInstanceName||lookback<1||lookback>1440)return false;
  try{
    const res=await bffClient.layer.instances(props.query.layer,service,{windowMinutes:lookback},signal);
    if(token!==generation)return false;
    if(res.reachable)knownInstance=res.instances.some(i=>i.name===props.span.serviceInstanceName);
  }catch{/* unavailable remains retryable */}
  return knownInstance??false;
}
async function load(refresh=false){
  if(busy.value)return;
  const key=cacheKey.value,tab=category.value,q=props.query,span=props.span,service=selectedService.value,dep=candidate.value;
  if(!allowed(tab)||!service){error.value='当前账号没有对应指标读取权限，或调用服务未确认。';return;}
  if(cache.value.has(key)&&!refresh){
    selectedPool.value=poolNames.value[0]??'';return;
  }
  if(refresh){
    const next=new Map(cache.value);next.delete(key);cache.value=next;
    knownEndpoint=undefined;knownInstance=undefined;
    if(tab==='relation')rosters.delete('general');
    else if(isDependency(tab))rosters.delete(dependencyLayers[tab]);
  }
  const token=++generation;
  controller=new AbortController();const signal=controller.signal;
  busy.value=true;error.value='';
  let specs:MetricSpec[]=[];let notice='';
  try{
    if(outbound.value&&(tab==='relation'||tab==='downstream')){
      let roster=rosters.get('general');
      if(!roster){
        const res=await bffClient.layer.services('general',signal);
        if(token!==generation)return;
        if(!res.reachable)throw Error(res.error||'目标服务目录不可用');
        roster=res.services;rosters.set('general',roster);
      }
      const matched=confirmExitTarget(props.entry,props.spans,roster);
      if(!matched||(tab==='downstream'&&matched.normal!==true)){
        save(key,{cards:[],notice:'未能唯一确认目标服务（Peer：'+(span.peer||'未知')+'）。仅影响当前目标指标，自身服务、JVM、线程池仍可查询。'});return;
      }
      if(!auth.hasVerbOnLayer('metrics:read','general/'+encodeURIComponent(matched.group??''))){
        save(key,{cards:[],notice:'当前账号没有目标服务组的指标权限。'});return;
      }
      specs=tab==='relation'?relationSpecs(service,matched):dependencyMetricSpecs('downstream',matched);
      notice=(tab==='relation'?service.name+' → ':'')+matched.name+' · 服务聚合指标，不是当前 URL 或 RPC 方法的独占数据。';
    }else if(isDependency(tab)){
      if(!dep){save(key,{cards:[],notice:'当前链路没有可关联的依赖。'});return;}
      const layer=dependencyLayers[tab];
      let roster=rosters.get(layer);
      if(!roster){
        const res=await bffClient.layer.services(layer,signal);
        if(token!==generation)return;
        if(!res.reachable)throw Error(res.error||'依赖服务目录不可用');
        roster=res.services;rosters.set(layer,roster);
      }
      const matched=confirmDependency(dep,roster);
      if(!matched){save(key,{cards:[],notice:'官方服务目录未能唯一确认该依赖，跳过指标查询。'});return;}
      if(tab==='downstream'&&!auth.hasVerbOnLayer('metrics:read','general/'+encodeURIComponent(matched.group??''))){
        save(key,{cards:[],notice:'当前账号没有目标服务组的指标权限。'});return;
      }
      specs=dependencyMetricSpecs(tab,matched);
      notice='虚拟服务/下游服务的聚合访问指标，不等于当前请求的独占耗时。';
    }else if(tab==='traffic'){
      const endpoint=outbound.value?false:await endpointKnown(service,token,signal);if(token!==generation)return;
      const instance=await instanceKnown(service,token,signal);if(token!==generation)return;
      specs=metricSpecs({name:service.name,normal:true},span,endpoint,false);
      if(instance)specs.push(...instanceHealthSpecs({name:service.name,normal:true},span).filter(s=>s.expression.includes('service_instance_')));
      notice=[!outbound.value&&!endpoint?'接口目录未确认，跳过接口指标。':'',!instance?(outbound.value?'Span 未提供实例名称，跳过实例指标。':'实例目录未确认，跳过实例指标。'):'',outbound.value?'当前调用方自身的服务和实例聚合指标。':''].filter(Boolean).join(' ');
    }else{
      const instance=await instanceKnown(service,token,signal);if(token!==generation)return;
      if(!instance){save(key,{cards:[],notice:outbound.value?'Span 未提供实例名称，跳过实例指标。':'实例目录未确认，跳过实例指标。'});return;}
      const svc={name:service.name,normal:true};
      if(tab==='pool'||tab==='datasource'){
        const data=tab==='pool'?await readThreadPoolMetrics(svc,span,q,signal):await readDatasourceMetrics(svc,span,q,signal);
        if(token!==generation)return;
        save(key,{cards:[],pools:data.pools,notice:data.error||(!data.pools.size?'当前实例没有可用的 Meter 数据。':'实例池级采样，不代表当前请求必然使用所选池。')});
        return;
      }
      specs=[...metricSpecs(svc,span,false,true).filter(s=>s.entity.serviceInstanceName),
        ...instanceHealthSpecs(svc,span).filter(s=>!s.expression.includes('service_instance_'))];
    }
    const collected:MetricCard[]=[];
    for(const spec of specs){
      if(token!==generation||!allowed(tab))return;
      const card=await readMetrics(spec,q,signal);
      if(token!==generation)return;
      collected.push(card);
    }
    save(key,{cards:collected,notice});
  }catch(err){if(token===generation)error.value=String(err);}
  finally{if(token===generation){busy.value=false;controller=null;}}
}
function choose(key:Category){
  if(category.value===key){void load();return;}
  cancel();category.value=key;
  target.value=candidates.value[0]?.name??'';selectedPool.value='';
  void load();
}
function chooseTarget(event:Event){
  cancel();target.value=(event.target as HTMLSelectElement).value;selectedPool.value='';void load();
}
</script>
<template>
  <section class="entry-metrics">
    <div class="metric-heading">
      <h4>{{outbound?'出站调用发生时的指标':'请求发生时的指标'}}</h4>
      <button v-if="eligible" type="button" class="sw-btn small ghost" :disabled="busy||!allowed(category)" @click="load(!!result)">{{busy?'加载中…':result?'重新加载':'加载指标'}}</button>
    </div>
    <p class="metric-object">{{span.serviceCode}} / {{span.serviceInstanceName||'未知实例'}}<template v-if="!outbound"> / {{span.endpointName||'未知接口'}}</template></p>
    <p class="hint">前后各 {{METRIC_CONTEXT_MINUTES}} 分钟 · {{new Date(query.startMs).toLocaleString()}} – {{new Date(query.endMs).toLocaleString()}} · MINUTE</p>
    <nav class="metric-tabs" aria-label="指标分类">
      <button v-for="tab in tabs" :key="tab.key" type="button" class="metric-tab" :class="{active:category===tab.key}" :aria-pressed="category===tab.key" :disabled="!allowed(tab.key)" :data-testid="'metric-tab-'+tab.key" @click="choose(tab.key)">{{tab.label}}</button>
    </nav>
    <div v-if="candidates.length" class="metric-heading">
      <label for="metric-dependency">依赖对象</label>
      <select id="metric-dependency" :value="target" @change="chooseTarget"><option v-for="dep in candidates" :key="dep.name" :value="dep.name">{{dep.name}} · {{dep.count}} 个 Span</option></select>
    </div>
    <div v-if="poolNames.length" class="metric-heading">
      <label for="metric-pool">{{category==='datasource'?'连接池':'线程池'}}</label>
      <select id="metric-pool" v-model="selectedPool"><option v-for="name in poolNames" :key="name" :value="name">{{name}}</option></select>
    </div>
    <p v-if="!eligible" class="hint">服务无法确认或当前账号无指标读取权限。</p>
    <p v-if="error" role="alert">{{error}}</p>
    <p v-if="result?.notice" class="hint">{{result.notice}}</p>
    <p v-if="busy" class="hint" role="status">正在读取当前分类指标…</p>
    <p v-else-if="!result&&!error&&eligible" class="hint">点击加载指标，或选择其他分类按需加载。</p>
    <div v-if="cards.length" class="metrics-grid">
      <MetricSeries v-for="card in cards" :key="card.spec.expression+card.spec.title" :card="card" :start-ms="query.startMs" :end-ms="query.endMs" :response-start="response.startTime" :response-end="response.endTime" />
    </div>
    <p v-if="cards.length" class="hint">标线为{{outbound?'出站调用':'HTTP 请求'}}所在分钟；指标为时间窗聚合数据，不证明因果关系。</p>
  </section>
</template>
<style scoped>
.entry-metrics{display:grid;gap:8px;min-width:0}.entry-metrics p{margin:0}.metric-heading{display:flex;align-items:center;justify-content:space-between;gap:8px;min-width:0}.metric-heading h4{margin:0}.hint{color:var(--sw-fg-2)}.metric-object{overflow-wrap:anywhere}.metrics-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:10px;min-width:0}
.metric-tabs{display:flex;flex-wrap:wrap;gap:4px;border-bottom:1px solid var(--sw-line);padding-bottom:5px}.metric-tab{background:transparent;border:0;border-bottom:2px solid transparent;padding:6px 9px;color:var(--sw-fg-2);cursor:pointer;font:inherit;font-size:12px}.metric-tab.active{border-bottom-color:var(--sw-accent);color:var(--sw-accent);background:var(--sw-bg-2)}.metric-tab:disabled{opacity:.45;cursor:not-allowed}.metric-heading select{max-width:75%;min-width:0;background:var(--sw-bg-2);color:inherit;border:1px solid var(--sw-line-2);border-radius:4px;padding:5px 8px}
</style>
