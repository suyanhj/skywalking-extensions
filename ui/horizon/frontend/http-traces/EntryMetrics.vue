<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { ref,shallowRef,computed,watch,onBeforeUnmount } from 'vue';
import { bffClient } from '@/api/client';
import { useAuthStore } from '@/state/auth';
import type { NativeSpan } from '@/api/client';
import type { Query } from './query';
import { metricSpecs,readMetrics,readThreadPoolMetrics,METRIC_CONTEXT_MINUTES,type MetricCard } from './metrics';
import MetricSeries from './MetricSeries.vue';
const props=defineProps<{query:Query;span:NativeSpan;response:NativeSpan;services:{id:string;name:string;normal:boolean|null}[]}>();
const auth=useAuthStore();
const cards=shallowRef<MetricCard[]>([]);
const pools=shallowRef(new Map<string,MetricCard[]>()),selectedPool=ref(''),poolNotice=ref('');
const poolNames=computed(()=>[...pools.value.keys()].sort());
const poolCards=computed(()=>pools.value.get(selectedPool.value)??[]);
const error=ref('');
const notice=ref('');
const busy=ref(false);
let generation=0,controller:AbortController|null=null;
const eligible=computed(()=>auth.hasVerbOnLayer('metrics:read',props.query.layer)&&props.span.type?.toUpperCase()==='ENTRY'&&props.services.filter(s=>s.name===props.span.serviceCode&&s.normal===true).length===1);
function clear(){generation++;controller?.abort();controller=null;cards.value=[];pools.value=new Map();selectedPool.value='';poolNotice.value='';error.value='';notice.value='';busy.value=false;}
watch(()=>[props.query,props.span,props.response],clear);
onBeforeUnmount(clear);
async function load(){
  clear();
  if(!eligible.value){error.value='当前账号没有指标读取权限。';return;}
  const span=props.span,q=props.query;
  if(span.type?.toUpperCase()!=='ENTRY'){error.value='请选择入口 Span；非入口调用无法确认指标对象。';return;}
  const matches=props.services.filter(s=>s.name===span.serviceCode&&s.normal===true);
  if(matches.length!==1){error.value='当前服务目录无法唯一确认此入口所属服务；不沿用原服务指标。';return;}
  const service=matches[0]!;
  const token=generation;
  controller=new AbortController();
  const signal=controller.signal;
  busy.value=true;
  try{
    // Both are existing permission-scoped Horizon APIs. Require a catalog
    // match before using endpoint or instance names in MQE.
    let knownEndpoint=false,knownInstance=false;
    try{
      if(span.endpointName){
        const res=await bffClient.layer.endpoints(q.layer,service,span.endpointName,20);
        knownEndpoint=res.reachable&&res.endpoints.some(e=>e.name===span.endpointName);
      }
    }catch{/* missing mapping remains unknown */}
    if(token!==generation)return;
    try{
      const lookback=Math.ceil((Date.now()-q.startMs)/60000);
      if(span.serviceInstanceName&&lookback>=1&&lookback<=1440){
        const res=await bffClient.layer.instances(q.layer,service,{windowMinutes:lookback});
        knownInstance=res.reachable&&res.instances.some(i=>i.name===span.serviceInstanceName);
      }
    }catch{/* missing mapping remains unknown */}
    if(token!==generation)return;
    notice.value=[!knownEndpoint?'接口目录未确认，跳过接口指标。':'',!knownInstance?'实例目录未确认，跳过实例指标。':''].filter(Boolean).join(' ');
    for(const spec of metricSpecs({name:service.name,normal:true},span,knownEndpoint,knownInstance)){
      if(token!==generation)return;
      const card=await readMetrics(spec,q,signal);
      if(token!==generation)return;
      cards.value=[...cards.value,card];
    }
    if(knownInstance&&token===generation){
      const result=await readThreadPoolMetrics({name:service.name,normal:true},span,q,signal);
      if(token!==generation)return;
      pools.value=result.pools;
      selectedPool.value=poolNames.value[0]??'';
      poolNotice.value=result.error?'线程池指标不可用：'+result.error:poolNames.value.length?'':'当前实例在该时间窗没有可用的线程池 Meter 数据。';
    }
  }catch(e){if(token===generation)error.value=String(e);}
  finally{if(token===generation)busy.value=false;}
}
</script>
<template>
  <section class="entry-metrics">
    <div class="metric-heading">
      <h4>请求发生时的指标</h4>
      <button v-if="eligible" type="button" class="sw-btn" :disabled="busy" @click="load">{{busy?'加载中…':'加载指标'}}</button>
    </div>
    <p>{{span.serviceCode}} / {{span.serviceInstanceName||'未知实例'}} / {{span.endpointName||'未知接口'}}</p>
    <p class="hint">HTTP 请求开始前后各 {{METRIC_CONTEXT_MINUTES}} 分钟 · {{new Date(query.startMs).toLocaleString()}} – {{new Date(query.endMs).toLocaleString()}} · 分钟粒度。标线表示请求所在分钟，跨分钟区间以阴影提示，不代表精确毫秒耗时。</p>
    <p v-if="!eligible" class="hint">服务无法确认或当前账号无指标读取权限。</p>
    <p v-if="error" role="alert">{{error}}</p><p v-if="notice" class="hint">{{notice}}</p>
    <div v-if="cards.length" class="metrics-grid">
      <MetricSeries v-for="card in cards" :key="card.spec.expression+card.spec.title" :card="card" :start-ms="query.startMs" :end-ms="query.endMs" :response-start="response.startTime" :response-end="response.endTime" />
    </div>
    <p v-if="poolNotice" class="hint">{{poolNotice}}</p>
    <section v-if="poolNames.length" class="pool-metrics">
      <div class="metric-heading"><h4>线程池指标</h4><select v-model="selectedPool" aria-label="线程池"><option v-for="name in poolNames" :key="name" :value="name">{{name}}</option></select></div>
      <p class="hint">当前实例的池级采样；默认显示首个池，可切换。累计任务数不是每分钟新增任务数，不代表该请求必然使用所选池。</p>
      <div class="metrics-grid">
        <MetricSeries v-for="card in poolCards" :key="selectedPool+card.spec.title" :card="card" :start-ms="query.startMs" :end-ms="query.endMs" :response-start="response.startTime" :response-end="response.endTime" />
      </div>
    </section>
  </section>
</template>
<style scoped>
.entry-metrics{display:grid;gap:8px}.metric-heading{display:flex;align-items:center;justify-content:space-between;gap:8px}.metric-heading h4{margin:0}.hint{color:var(--sw-fg-2)}.entry-metrics{min-width:0}.entry-metrics p{margin:0}.metrics-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:10px;min-width:0}
.pool-metrics{display:grid;gap:8px;min-width:0}.pool-metrics select{max-width:60%;min-width:0;background:var(--sw-bg-2);color:inherit;border:1px solid var(--sw-line-2);border-radius:4px;padding:5px 8px}
</style>
