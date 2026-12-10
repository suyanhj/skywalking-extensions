<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import {computed,ref,shallowRef,watch,onBeforeUnmount} from 'vue';
import type {EventRow} from '@skywalking-horizon-ui/api-client';
import type {NativeSpan} from '@/api/client';
import {bffClient} from '@/api/client';
import {useAuthStore} from '@/state/auth';
import {parseEntryKey} from '@/utils/layerRoute';
import type {Query} from '../shared/query';
import {scopedEvents,entryEventsRequest} from './events';
const props=defineProps<{query:Query;span:NativeSpan;response:NativeSpan;services:{id:string;name:string;normal:boolean|null}[]}>();
const auth=useAuthStore();
const rows=shallowRef<EventRow[]>([]),busy=ref(false),loaded=ref(false),capped=ref(false),error=ref('');
const layer=computed(()=>parseEntryKey(props.query.layer).layer.toUpperCase());
// Conservative until service-group scoped event reads have been integration tested.
const eligible=computed(()=>auth.hasVerb('events:read')&&!!props.span.serviceCode&&props.services.filter(s=>s.name===props.span.serviceCode).length===1&&props.span.type?.toUpperCase()==='ENTRY');
let token=0,controller:AbortController|null=null;
function reset(){token++;controller?.abort();controller=null;rows.value=[];busy.value=false;loaded.value=false;capped.value=false;error.value='';}
watch(()=>[props.query,props.span,props.response,eligible.value],reset);
onBeforeUnmount(reset);
async function load(){
  reset();if(!eligible.value)return;
  const n=token,q=props.query,span=props.span;controller=new AbortController();const signal=controller.signal;busy.value=true;
  try{
    const res=await bffClient.events.query(entryEventsRequest(span,q.startMs,q.endMs),signal);
    if(n!==token)return;
    if(!res.reachable)throw Error(res.error||'OAP 事件接口不可用');
    rows.value=scopedEvents(res.events,layer.value,span,q.startMs,q.endMs);
    capped.value=res.hasNext;loaded.value=true;
  }catch(e){if(n===token)error.value=String(e);}
  finally{if(n===token){controller=null;busy.value=false;}}
}
const pct=(t:number)=>Math.max(0,Math.min(100,100*(t-props.query.startMs)/(props.query.endMs-props.query.startMs)));
const clock=(t:number|null)=>t&&t>0?new Date(t).toLocaleString():'未知';
function location(e:EventRow){return pct(e.startTime>0?e.startTime:e.endTime??props.query.startMs)+'%';}
function width(e:EventRow){return e.startTime>0&&e.endTime!==null?Math.max(0,pct(e.endTime)-pct(e.startTime))+'%':'0%';}
</script>
<template>
  <section class="events">
    <div class="head"><h4>请求时间窗内的 OAP 事件</h4><button v-if="eligible" type="button" class="sw-btn" :disabled="busy" @click="load">{{busy?'读取中…':'加载事件'}}</button></div>
    <p>{{span.serviceCode}} / {{span.serviceInstanceName||'未知实例'}} · {{clock(query.startMs)}} – {{clock(query.endMs)}}</p>
    <p class="hint">来源：OAP queryEvents。只展示已报告的事件名称、类型、所属对象及时间，不根据指标波动推断发布、重启或告警。开放事件只显示已知时间点；告警记录库和未上报的 GC 事件不在此查询内。</p>
    <p v-if="!eligible" class="hint">需要全局 events:read 权限及已确认的服务。暂不对仅有分组事件权限的账号开放此查询。</p>
    <div v-if="error" role="alert" class="event-error"><p>事件查询失败，请检查 OAP 事件接口及存储状态。</p><details><summary>错误详情</summary><pre>{{error}}</pre></details></div>
    <p v-if="loaded">{{rows.length}} 条匹配事件 · {{capped?'OAP 候选页已截断':'候选页未报告更多'}}。按服务和时间读取最多 100 条候选，再匹配 Layer、实例及接口；没有匹配事件不代表没有发生变更。</p>
    <div v-if="loaded&&rows.length" class="scroll">
      <div class="event-row axis"><span>事件 / 对象</span><span>{{clock(query.startMs)}} → {{clock(query.endMs)}}</span><span>事件起止</span></div>
      <div v-for="e in rows" :key="e.uuid" class="event-row">
        <div>{{e.name}} · {{e.type}}<small>{{e.source.serviceInstance||'服务级'}} {{e.source.endpoint}}</small></div>
        <div class="track"><i class="response" :style="{left:pct(response.startTime)+'%',width:Math.max(0,pct(response.endTime)-pct(response.startTime))+'%'}" />
          <i class="mark" :class="{err:e.type==='Error'}" :style="{left:location(e),width:width(e)}" /></div>
        <div>{{clock(e.startTime)}}<small>{{clock(e.endTime)}}</small></div>
      </div>
    </div>
    <p v-if="loaded&&rows.length" class="hint">竖线/阴影表示 HTTP 响应区间；时间相关不证明因果关系。浏览器本地时区。</p>
  </section>
</template>
<style scoped>
.events{display:grid;gap:8px}.events h4,.events p{margin:0}.head{display:flex;justify-content:space-between;align-items:center}.hint,.event-row small{color:var(--sw-fg-2)}.scroll{overflow:auto}.event-row{display:grid;grid-template-columns:minmax(220px,1fr) minmax(300px,2fr) 190px;gap:8px;min-width:740px;padding:8px;border-bottom:1px solid var(--sw-line-2);align-items:center;overflow-wrap:anywhere}.event-row small{display:block}.track{position:relative;height:24px;background:var(--sw-bg-1)}.response,.mark{position:absolute;inset-block:2px;min-width:2px}.response{background:var(--sw-accent);opacity:.25}.mark{inset-block:8px;background:var(--sw-accent);min-width:4px}.mark.err{background:var(--sw-err)}.axis{font-size:12px}
.event-error{color:var(--sw-err);min-width:0}.event-error summary{cursor:pointer;font-size:12px}.event-error pre{white-space:pre-wrap;overflow-wrap:anywhere;max-height:180px;overflow:auto;font-size:11px}
</style>
