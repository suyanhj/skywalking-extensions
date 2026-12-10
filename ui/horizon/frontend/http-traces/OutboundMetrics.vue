<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import {computed,ref,shallowRef,watch,onBeforeUnmount} from 'vue';
import {bffClient} from '@/api/client';
import type {NativeSpan} from '@/api/client';
import {useAuthStore} from '@/state/auth';
import type {Entry} from './entry';
import type {Query} from './query';
import {metricContextQuery,readMetrics,type MetricCard,type MetricService} from './metrics';
import {confirmExitTarget,relationSpecs} from './outbound';
import MetricSeries from './MetricSeries.vue';
const props=defineProps<{row:Entry;spans:NativeSpan[];query:Query;services:MetricService[]}>();
const auth=useAuthStore();
const cards=shallowRef<MetricCard[]>([]),busy=ref(false),notice=ref('');
const q=computed(()=>metricContextQuery(props.query,props.row.span));
const eligible=computed(()=>auth.hasVerbOnLayer('metrics:read',props.query.layer)&&auth.hasVerbOnLayer('metrics:read','general'));
let token=0,controller:AbortController|null=null;
function reset(){token++;controller?.abort();controller=null;cards.value=[];busy.value=false;notice.value='';}
watch(()=>[props.row,props.query,props.spans,eligible.value],reset);onBeforeUnmount(reset);
async function load(){
  reset();if(!eligible.value)return;
  const sources=props.services.filter(s=>s.name===props.row.span.serviceCode&&s.normal===true);
  if(sources.length!==1){notice.value='无法唯一确认调用方服务。';return;}
  const version=token;controller=new AbortController();const signal=controller.signal;busy.value=true;
  try{
    const res=await bffClient.layer.services('general',signal);if(version!==token)return;
    if(!res.reachable)throw Error(res.error||'服务目录不可用');
    const target=confirmExitTarget(props.row,props.spans,res.services);
    if(!target){notice.value='无法通过关联 Entry 或精确 Peer 唯一确认目标，跳过关系指标。';return;}
    if(!auth.hasVerbOnLayer('metrics:read','general/'+encodeURIComponent(target.group??''))){notice.value='没有目标服务组的指标权限。';return;}
    notice.value=sources[0]!.name+' → '+target.name+' · 服务关系聚合指标，不是当前 URL 或 RPC 方法的独占数据。';
    for(const spec of relationSpecs(sources[0]!,target)){
      if(version!==token||!eligible.value)return;
      const card=await readMetrics(spec,q.value,signal);if(version!==token)return;
      cards.value=[...cards.value,card];
    }
  }catch(e){if(version===token)notice.value=String(e);}
  finally{if(version===token){controller=null;busy.value=false;}}
}
</script>
<template>
  <section class="exit-metrics">
    <div class="head"><h4>客户端关系指标 · 调用开始前后各 10 分钟</h4><button class="sw-btn" type="button" :disabled="busy||!eligible" @click="load">{{busy?'读取中…':'加载指标'}}</button><button v-if="busy" class="sw-btn" type="button" @click="reset">取消</button></div>
    <p v-if="!eligible">需要调用方及 GENERAL 指标权限。</p><p v-if="notice" role="status">{{notice}}</p>
    <div class="grid"><MetricSeries v-for="card in cards" :key="card.spec.expression" :card="card" :start-ms="q.startMs" :end-ms="q.endMs" :response-start="row.span.startTime" :response-end="row.span.endTime" /></div>
  </section>
</template>
<style scoped>.exit-metrics{display:grid;gap:8px;min-width:0}.exit-metrics h4,.exit-metrics p{margin:0}.head{display:flex;gap:8px;align-items:center;flex-wrap:wrap}.head h4{margin-right:auto}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:10px;min-width:0}</style>
