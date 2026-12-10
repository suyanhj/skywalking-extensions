<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed,ref,shallowRef,watch,onBeforeUnmount } from 'vue';
import { bffClient } from '@/api/client';
import { useAuthStore } from '@/state/auth';
import type { NativeSpan } from '@/api/client';
import type { Query } from '../shared/query';
import { instanceComparisonSpecs,combineInstanceMetrics,readMetrics,METRIC_CONTEXT_MINUTES,type MetricCard } from '../shared/metrics';
import MetricSeries from '../shared/components/MetricSeries.vue';
const props=defineProps<{query:Query;span:NativeSpan;response:NativeSpan;services:{id:string;name:string;normal:boolean|null}[]}>();
const auth=useAuthStore();
const service=computed(()=>{
  const matches=props.services.filter(s=>s.name===props.span.serviceCode&&s.normal===true);
  return matches.length===1?matches[0]:undefined;
});
const eligible=computed(()=>!!service.value&&!!props.span.serviceInstanceName&&auth.hasVerbOnLayer('metrics:read',props.query.layer));
const roster=ref<string[]>([]);
const peer=ref('');
const cards=shallowRef<MetricCard[]>([]);
const status=ref('');
const busy=ref(false);
let version=0,controller:AbortController|null=null;
function cancel(){version++;controller?.abort();controller=null;busy.value=false;cards.value=[];status.value='';}
function reset(){cancel();roster.value=[];peer.value='';}
watch(()=>[props.query,props.span,props.response,eligible.value],reset);
// Clear prior results before a new operation captures its generation.
watch(peer,cancel,{flush:'sync'});
onBeforeUnmount(reset);
async function loadRoster(){
  reset();const svc=service.value,q=props.query;
  if(!eligible.value||!svc)return;
  // Instance roster is a lookback API rather than an absolute window. Do
  // not silently broaden historical queries beyond a bounded lookback.
  const lookback=Math.ceil((Date.now()-q.startMs)/60000);
  if(lookback<1||lookback>1440){status.value='实例目录仅按近期活动读取，本次历史窗口超过 24 小时，无法确认实例。';return;}
  const token=version;controller=new AbortController();const signal=controller.signal;busy.value=true;
  try{
    const res=await bffClient.layer.instances(q.layer,svc,{windowMinutes:lookback},signal);
    if(token!==version)return;
    if(!res.reachable)throw Error(res.error||'实例目录不可用');
    roster.value=[...new Set(res.instances.map(i=>i.name).filter(Boolean))].sort();
    if(!roster.value.includes(props.span.serviceInstanceName)){roster.value=[];status.value='目录无法确认当前实例。';}
    else if(roster.value.length<2)status.value='同服务没有其他可确认实例。';
  }catch(e){if(token===version)status.value=String(e);}
  finally{if(token===version){controller=null;busy.value=false;}}
}
async function compare(){
  cancel();const svc=service.value,q=props.query,current=props.span.serviceInstanceName,other=peer.value;
  if(!eligible.value||!svc)return;
  const pairs=instanceComparisonSpecs({name:svc.name,normal:true},current,other,roster.value);
  if(!pairs.length){status.value='请选择已确认的其他实例。';return;}
  const token=version;controller=new AbortController();const signal=controller.signal;busy.value=true;
  try{
    for(const pair of pairs){
      const result:MetricCard[]=[];
      for(const spec of pair){
        if(token!==version)return;
        result.push(await readMetrics(spec,q,signal));
      }
      if(token!==version)return;
      const card=combineInstanceMetrics(result);
      if(card)cards.value=[...cards.value,card];
    }
  }finally{if(token===version){controller=null;busy.value=false;}}
}
</script>
<template>
  <section class="compare">
    <h4>同服务实例 JVM 指标对照</h4>
    <p>{{span.serviceCode}} · 当前实例 {{span.serviceInstanceName||'未知'}}</p>
    <p class="hint">按需查询当前与一个其他实例，最多 8 次 MQE。两者使用所选 HTTP 请求开始前后各 {{METRIC_CONTEXT_MINUTES}} 分钟的固定窗口；标线表示请求所在分钟，其他实例不一定处理了此请求。</p>
    <p v-if="!eligible" class="hint">服务/实例无法确认或无指标权限，无法对照。</p>
    <div class="actions">
      <button type="button" class="sw-btn" :disabled="!eligible||busy" @click="loadRoster">读取实例目录</button>
      <select v-if="roster.length>1" v-model="peer" aria-label="对照实例">
        <option value="">选择其他实例</option>
        <option v-for="name in roster.filter(n=>n!==span.serviceInstanceName)" :key="name" :value="name">{{name}}</option>
      </select>
      <button v-if="peer&&eligible" type="button" class="sw-btn" :disabled="busy" @click="compare">加载对照指标</button>
      <button v-if="busy" type="button" class="sw-btn" @click="cancel">取消</button>
    </div>
    <p v-if="status" role="status">{{status}}</p>
    <p v-if="busy">查询中…</p>
    <div v-if="cards.length" class="grid">
      <MetricSeries v-for="card in cards" :key="card.spec.expression" :card="card" :start-ms="query.startMs" :end-ms="query.endMs" :response-start="response.startTime" :response-end="response.endTime" />
    </div>
  </section>
</template>
<style scoped>
 .compare{display:grid;gap:8px;min-width:0}.compare h4,.compare p{margin:0}.hint{color:var(--sw-fg-2)}.actions{display:flex;gap:8px;flex-wrap:wrap}.actions select{background:var(--sw-bg-1);color:inherit;border:1px solid var(--sw-line-2);padding:6px;max-width:100%}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:10px;min-width:0}
</style>
