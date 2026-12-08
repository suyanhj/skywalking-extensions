<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed, ref, shallowRef, watch, onBeforeUnmount, nextTick } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useAuthStore } from '@/state/auth';
import { copyText } from '@/utils/clipboard';
import { bffClient } from '@/api/client';
import type { NativeSpan, TraceListRow } from '@/api/client';
import { useLayers } from '@/shell/useLayers';
import TypeaheadSelect from '@/components/primitives/TypeaheadSelect.vue';
import TraceDistribution from '@/render/widgets/TraceDistribution.vue';
import NativeTraceWaterfall from '@/layer/traces/NativeTraceWaterfall.vue';
import SpanDetailModal from '@/render/widgets/SpanDetailModal.vue';
import EntryTimeline from './EntryTimeline.vue';
import EntryMetrics from './EntryMetrics.vue';
import EntryEvents from './EntryEvents.vue';
import EntryAnalysis from './EntryAnalysis.vue';
import InstanceComparison from './InstanceComparison.vue';
import CohortComparison from './CohortComparison.vue';
import {childMatch,childFilterActive,emptyChildFilter,linkedCalls} from './cohorts';
import {parsePreset,readPresets,presetKey,type Preset} from './presets';
import { sameRoute } from './analysis';
import { parseShare, shareParams, type SharedEntry } from './share';
import { buildServiceColors } from '@/render/widgets/traceDetailShared';
import { coverage, filterEntries, spanKey, type Entry } from './entry';
import { readSample, type Query, type Sample } from './query';
const { availableLayers } = useLayers();
const auth=useAuthStore();
const currentRoute=useRoute(),router=useRouter();
const shared=shallowRef<SharedEntry|null>(parseShare(currentRoute.query));
const shareNotice=ref('');
const metricTarget=shallowRef<NativeSpan|null>(null);
const page=ref(1);
const pageSize=20;
const layer = ref('');
const serviceId = ref('');
const services = ref<{id:string;name:string;normal:boolean|null}[]>([]);
const layerOptions=computed(()=>availableLayers.value.filter(l=>auth.hasVerbOnLayer('traces:read',l.key)).map(l=>({value:l.key,label:l.name||l.key})));
const serviceOptions=computed(()=>services.value.map(s=>({value:s.id,label:s.name})));
const minutes=ref(15);
const candidateLimit=ref<20|60|100>(20);
const candidateOrder=ref<'BY_START_TIME'|'BY_DURATION'>('BY_START_TIME');
const scatterBasis=ref('');
const traceId=ref('');
const method=ref('');
const route=ref('');
const instance=ref('');
const state=ref<'ALL'|'ERROR'|'SUCCESS'>('ALL');
const minimum=ref<number|string|null>(null);
const maximum=ref<number|string|null>(null);
const tagKey=ref('');
const tagValue=ref('');
const sample=shallowRef<Sample|null>(null);
const query=shallowRef<Query|null>(null);
const scatter=shallowRef<Sample|null>(null);
const selected=shallowRef<Entry|null>(null);
const detail=shallowRef<NativeSpan|null>(null);
const busy=ref(false);
const scatterBusy=ref(false);
const error=ref('');
const scatterError=ref('');
const servicesError=ref('');
const child=ref(emptyChildFilter());
const brushKeys=ref<string[]>([]);
const presets=ref<Preset[]>([]),presetName=ref(''),chosenPreset=ref(''),presetNotice=ref('');
const pendingPreset=shallowRef<Preset|null>(null);
const storageKey=computed(()=>auth.user?.username?presetKey(auth.user.username,auth.user.provider??''):'');
watch(storageKey,key=>{
  presets.value=[];chosenPreset.value='';pendingPreset.value=null;presetName.value='';presetNotice.value='';
  if(key)try{presets.value=readPresets(localStorage.getItem(key));}catch{presetNotice.value='浏览器存储不可用';}
},{immediate:true});
let generation=0, serviceGeneration=0, selectionGeneration=0;
function reset() {
  generation++; selectionGeneration++; brushKeys.value=[];
  sample.value=null; scatter.value=null; selected.value=null; detail.value=null; metricTarget.value=null; page.value=1;
  query.value=null; error.value=''; scatterError.value=''; scatterBasis.value=''; busy.value=false; scatterBusy.value=false;
}
watch(layer,async key=>{
  const token=++serviceGeneration;
  if(pendingPreset.value?.layer!==key)pendingPreset.value=null;
  reset(); serviceId.value=''; services.value=[]; servicesError.value='';
  if(!key)return;
  try{
    const res=await bffClient.layer.services(key);
    if(token!==serviceGeneration)return;
    if(!res.reachable)throw new Error(res.error||'Service list unavailable');
    services.value=res.services;
    const preset=pendingPreset.value;
    if(preset&&preset.layer===key){pendingPreset.value=null;applyPresetFields(preset);return;}
    const link=shared.value;
    if(link&&link.layer===key){
      if(!res.services.some(s=>s.id===link.serviceId)){shared.value=null;servicesError.value='分享的服务不可用或无权限。';return;}
      serviceId.value=link.serviceId;traceId.value=link.traceId;
      method.value=link.filters.method??'';state.value=link.filters.state??'ALL';
      minimum.value=link.filters.minMs??null;maximum.value=link.filters.maxMs??null;
      await nextTick();
      if(token===serviceGeneration&&shared.value===link)await run(link);
    }
  }catch(e){if(token===serviceGeneration)servicesError.value=String(e);}
});
watch([serviceId,minutes,traceId,candidateLimit,candidateOrder],reset);
watch(layerOptions,options=>{
  const link=shared.value;
  if(link&&options.some(o=>o.value===link.layer)&&layer.value!==link.layer)layer.value=link.layer;
},{immediate:true});
onBeforeUnmount(()=>{generation++;serviceGeneration++;selectionGeneration++;});
const filters=computed(()=>({
  method:method.value,route:route.value.trim(),instance:instance.value.trim(),state:state.value,
  minMs:minimum.value===null||minimum.value===''?undefined:Number(minimum.value),
  maxMs:maximum.value===null||maximum.value===''?undefined:Number(maximum.value),
  tagKey:tagKey.value.trim(),tagValue:tagValue.value,
}));
const linkedIndex=computed(()=>new Map((sample.value?.rows??[]).map(e=>[e.key,linkedCalls(sample.value?.traces.get(e.span.traceId)??[],e)])));
const matchingSpans=computed(()=>new Map((sample.value?.rows??[]).map(e=>[e.key,childFilterActive(child.value)?childMatch(linkedIndex.value.get(e.key)?.calls??[],e,child.value):[]])));
const rows=computed(()=>filterEntries(sample.value?.rows??[],filters.value).filter(e=>!childFilterActive(child.value)||(matchingSpans.value.get(e.key)?.length??0)>0));
watch(child,()=>{page.value=1;},{deep:true});
watch(instance,()=>{brushKeys.value=[];});
const pages=computed(()=>Math.max(1,Math.ceil(rows.value.length/pageSize)));
const pageRows=computed(()=>rows.value.slice((page.value-1)*pageSize,page.value*pageSize));
watch(filters,()=>{page.value=1;});
async function run(link?:SharedEntry){
  reset(); shared.value=null; pendingPreset.value=null; shareNotice.value='';
  const picked=services.value.find(s=>s.id===serviceId.value);
  if(!picked||!layer.value)return;
  const endMs=link?.endMs??Date.now();
  const q:Query={layer:layer.value,serviceId:picked.id,service:picked.name,startMs:link?.startMs??endMs-Number(minutes.value)*60_000,endMs,traceId:traceId.value.trim(),limit:candidateLimit.value,order:candidateOrder.value};
  const token=generation;
  busy.value=true;
  try{
    const result=await readSample(q,()=>token===generation);
    if(token===generation){
      sample.value=result;query.value=q;
      if(link){
        const entry=result.rows.find(e=>e.span.traceId===link.traceId&&e.span.segmentId===link.segmentId&&e.span.spanId===link.spanId);
        if(entry)void pick(entry);else error.value='分享的入口未返回（可能已过期、未采集或无权限）。';
      }
    }
  }catch(e){if(token===generation)error.value=String(e);}
  finally{if(token===generation)busy.value=false;}
}
const selectedSpans=computed(()=>{
  if(!selected.value)return [];
  const id=selected.value.span.traceId;
  return scatter.value?.traces.get(id)??sample.value?.traces.get(id)??[];
});
const metrics=computed(()=>selected.value?coverage(selectedSpans.value,selected.value):null);
const availableTraces=computed(()=>new Map([...(sample.value?.traces??new Map<string,NativeSpan[]>()),...(scatter.value?.traces??new Map<string,NativeSpan[]>())]));
const analysisCandidates=computed(()=>[...(sample.value?.rows??[]),...(scatter.value?.rows??[])]);
const independentComparison=computed(()=>selected.value?(scatter.value?.rows??[]).filter(e=>sameRoute(selected.value!,e)&&(!instance.value.trim()||e.span.serviceInstanceName===instance.value.trim())):[]);
const colors=computed(()=>buildServiceColors(detail.value?availableTraces.value.get(detail.value.traceId)??selectedSpans.value:selectedSpans.value));
const points=computed<TraceListRow[]>(()=>{
  const e=selected.value;
  if(!e)return [];
  const others=filterEntries(scatter.value?.rows??[],{method:e.method,route:e.route,instance:instance.value.trim()});
  const unique=new Map(others.filter(x=>x.method===e.method&&x.route===e.route).map(x=>[x.key,x]));
  unique.set(e.key,e);
  return [...unique.values()].map(x=>({key:x.key,endpointNames:[x.span.endpointName],duration:x.duration,
    start:String(x.span.startTime),isError:x.span.isError,traceIds:[x.span.traceId]}));
});
async function pick(row:Entry){
  const q=query.value;
  if(!q)return;
  brushKeys.value=[]; selected.value=row; detail.value=null; metricTarget.value=row.span; scatter.value=null; scatterError.value=''; scatterBasis.value=''; scatterBusy.value=false;
  const token=++selectionGeneration;
  if(!row.method||!row.route){scatterError.value='Method or route is unknown; comparison unavailable.';return;}
  scatterBusy.value=true;
  try{
    // Resolve the exact endpoint through the official scoped roster. This
    // narrows candidates only; HTTP method and entry identity still match locally.
    let endpointId:string|undefined;
    const service=services.value.find(s=>s.id===q.serviceId);
    if(service){
      try{
        const res=await bffClient.layer.endpoints(q.layer,service,row.span.endpointName,20);
        const exact=res.reachable?res.endpoints.filter(e=>e.name===row.span.endpointName):[];
        if(exact.length===1)endpointId=exact[0]!.id;
      }catch{/* Fallback is explicitly labelled below. */}
    }
    if(token!==selectionGeneration)return;
    scatterBasis.value=endpointId?'按 OAP 接口 ID 独立查询近期候选，再严格匹配入口。':'接口目录未确认，按服务近期候选过滤；覆盖可能较低。';
    const result=await readSample({...q,traceId:undefined,endpointId,limit:20,order:'BY_START_TIME'},()=>token===selectionGeneration);
    if(token===selectionGeneration)scatter.value=result;
  }catch(e){if(token===selectionGeneration)scatterError.value=String(e);}
  finally{if(token===selectionGeneration)scatterBusy.value=false;}
}
function pickPoint(row:TraceListRow){
  const e=scatter.value?.rows.find(x=>x.key===row.key)??sample.value?.rows.find(x=>x.key===row.key);
  if(e){selected.value=e;detail.value=null;metricTarget.value=e.span;}
}
function openSpan(s:NativeSpan){detail.value=s;if(s.type?.toUpperCase()==='ENTRY')metricTarget.value=s;}
function pickSpan(s:{segmentId:string;spanId:number}){
  const found=selectedSpans.value.find(x=>x.segmentId===s.segmentId&&x.spanId===s.spanId);
  if(found)openSpan(found);
}
async function share(){
  if(!query.value||!selected.value)return;
  const href=router.resolve({name:'http-traces',query:shareParams(query.value,selected.value,filters.value)}).href;
  try{shareNotice.value=await copyText(new URL(href,window.location.origin).toString())?'已复制入口链接（不含 Tag、路径及实例名）':'复制失败';}
  catch{shareNotice.value='复制失败';}
}
function brush(keys:string[]){const valid=new Set(independentComparison.value.map(e=>e.key));brushKeys.value=keys.filter(k=>valid.has(k));}
const selectedMatches=computed(()=>selected.value&&childFilterActive(child.value)?childMatch(linkedCalls(selectedSpans.value,selected.value).calls,selected.value,child.value):[]);
function childMinimum(event:Event){const value=(event.target as HTMLInputElement).value;child.value.minMs=value===''?null:Math.max(0,Number(value));}
function persistPresets(next:Preset[]){
  if(!storageKey.value)return;
  try{localStorage.setItem(storageKey.value,JSON.stringify(next));presets.value=next;presetNotice.value='已保存到此浏览器';}catch{presetNotice.value='浏览器存储不可用';}
}
function savePreset(){
  const p=parsePreset({name:presetName.value.trim(),layer:layer.value,serviceId:serviceId.value,minutes:minutes.value,limit:candidateLimit.value,order:candidateOrder.value,method:method.value,state:state.value,min:filters.value.minMs??null,max:filters.value.maxMs??null});
  if(!p||!storageKey.value){presetNotice.value='请填写有效名称、服务和条件';return;}
  persistPresets([p,...presets.value.filter(x=>x.name!==p.name)].slice(0,20));chosenPreset.value=p.name;
}
function applyPresetFields(p:Preset){
  if(!services.value.some(s=>s.id===p.serviceId)){presetNotice.value='服务不存在或无权限';return;}
  reset();serviceId.value=p.serviceId;minutes.value=p.minutes;candidateLimit.value=p.limit;candidateOrder.value=p.order;method.value=p.method;state.value=p.state;minimum.value=p.min;maximum.value=p.max;
  traceId.value='';route.value='';instance.value='';tagKey.value='';tagValue.value='';child.value=emptyChildFilter();presetNotice.value='已恢复相对时间和常用条件，请手动查询';
}
function applyPreset(){const p=presets.value.find(x=>x.name===chosenPreset.value);if(!p)return;
  if(!layerOptions.value.some(l=>l.value===p.layer)){presetNotice.value='Layer 无权限或不可用';return;}
  shared.value=null;
  if(layer.value===p.layer)applyPresetFields(p);else{pendingPreset.value=p;layer.value=p.layer;}
}
function removePreset(){persistPresets(presets.value.filter(p=>p.name!==chosenPreset.value));chosenPreset.value='';}
const clock=(ms:number)=>new Date(ms).toLocaleString();
</script>
<template>
  <section class="http-page">
    <header><h2>HTTP 慢请求 / HTTP requests</h2>
      <p class="notice">精确全局排行暂未支持。按选定策略获取有限 OAP 候选 Trace，再按其中 HTTP 入口自身耗时排序；不是全量排行。</p>
    </header>
    <form class="filters" @submit.prevent="run()">
      <label>Layer<TypeaheadSelect v-model="layer" :options="layerOptions" block /></label>
      <label>服务<TypeaheadSelect v-model="serviceId" :options="serviceOptions" :disabled="!layer" block /></label>
      <label>时间窗<select v-model.number="minutes"><option :value="5">5 min</option><option :value="15">15 min</option><option :value="30">30 min</option><option :value="60">60 min</option></select></label>
      <label>Trace ID<input v-model="traceId" placeholder="Optional" /></label>
      <label>候选上限<select v-model.number="candidateLimit"><option :value="20">20（默认）</option><option :value="60">60</option><option :value="100">100</option></select></label>
      <label>候选获取顺序<select v-model="candidateOrder"><option value="BY_START_TIME">最近开始</option><option value="BY_DURATION">OAP Trace/Segment 耗时</option></select></label>
      <button class="sw-btn" type="submit" :disabled="!serviceId||busy">{{busy?'查询中…':'查询候选样本'}}</button>
    </form>
    <div v-if="storageKey" class="filters">
      <label>常用查询<select v-model="chosenPreset"><option value="">请选择</option><option v-for="p in presets" :key="p.name" :value="p.name">{{p.name}}</option></select></label>
      <button type="button" class="sw-btn" :disabled="!chosenPreset" @click="applyPreset">恢复</button><button type="button" class="sw-btn" :disabled="!chosenPreset" @click="removePreset">删除</button>
      <label>名称<input v-model="presetName" maxlength="80" /></label><button type="button" class="sw-btn" :disabled="!serviceId||!presetName.trim()" @click="savePreset">保存</button><span role="status">{{presetNotice}}</span>
    </div>
    <p v-if="storageKey" class="notice">常用查询按账号区分并保存在当前浏览器，最多 20 项。不保存路径、实例、Tag、Trace ID 或子调用条件。</p>
    <p v-if="candidateLimit>20" class="notice">扩大候选会增加 OAP 查询次数；每次顺序读取，最多 {{candidateLimit}} 次详情查询，不自动刷新。散点仍最多 20 条。</p>
    <p v-if="servicesError||error" role="alert">{{servicesError||error}}</p>
    <p v-if="shared&&!layerOptions.some(o=>o.value===shared?.layer)" role="status">等待共享服务目录；若目录不包含此服务，可能无权限。</p>
    <div class="filters" v-if="sample">
      <label>方法<select v-model="method"><option value="">All</option><option v-for="m in ['GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS','CONNECT','TRACE']" :key="m">{{m}}</option></select></label>
      <label>路由（精确）<input v-model="route" /></label>
      <label>实例（精确）<input v-model="instance" /></label>
      <label>入口状态<select v-model="state"><option value="ALL">All</option><option value="SUCCESS">Success</option><option value="ERROR">Error</option></select></label>
      <label>最小耗时 ms<input type="number" min="0" v-model.number="minimum" /></label>
      <label>最大耗时 ms<input type="number" min="0" v-model.number="maximum" /></label>
      <label>Tag key<input v-model="tagKey" /></label><label>Tag value<input v-model="tagValue" /></label>
    </div>
    <div v-if="sample" class="filters">
      <strong>链路包含（同一子 Span）</strong><label>组件<input v-model.trim="child.component" /></label><label>下游服务<input v-model.trim="child.service" /></label>
      <label>最小子调用耗时 ms<input type="number" min="0" :value="child.minMs??''" @input="childMinimum" /></label>
      <label><input type="checkbox" v-model="child.error" /> 子调用错误</label><label><input type="checkbox" v-model="child.entrySuccess" /> 入口成功且内部错误</label>
      <button type="button" class="sw-btn" @click="child=emptyChildFilter()">清除</button>
    </div>
    <p v-if="sample&&childFilterActive(child)" class="notice">仅筛选已采集且可确认归属的子 Span，所有子条件必须命中同一 Span。无匹配不代表实际没有此调用。</p>
    <p v-if="sample&&query" class="notice">{{clock(query.startMs)}} – {{clock(query.endMs)}} · OAP 候选页 {{sample.pages}} · 候选 {{sample.candidates}} · 详情失败 {{sample.failed}} · HTTP 入口 {{sample.rows.length}} · 命中 {{rows.length}} · {{sample.capped?'查询已截断':'候选页未报告更多'}}（浏览器本地时区）</p>
    <p v-if="sample&&!rows.length">候选样本无匹配入口，不代表整个时间窗没有 HTTP 请求。</p>
    <div class="table-wrap" v-if="rows.length"><table>
      <thead><tr><th>Method</th><th>Route</th><th>Start</th><th>Duration</th><th>Status</th><th>Instance</th><th>Trace ID</th></tr></thead>
      <tbody><tr v-for="row in pageRows" :key="row.key" :class="{chosen:selected?.key===row.key}">
        <td>{{row.method||'—'}}</td><td><button class="link" type="button" @click="pick(row)">{{row.route||'—'}}</button></td>
        <td>{{clock(row.span.startTime)}}</td><td>{{row.duration}} ms</td><td>{{row.span.isError?'Error':'OK'}}</td>
        <td>{{row.span.serviceInstanceName}}</td><td class="mono">{{row.span.traceId}}</td>
      </tr></tbody></table></div>
    <div v-if="rows.length" class="filters"><button class="sw-btn" type="button" :disabled="page===1" @click="page--">上一页</button><span>候选结果 {{page}} / {{pages}} 页</span><button class="sw-btn" type="button" :disabled="page>=pages" @click="page++">下一页</button></div>
    <section v-if="selected" class="sw-card detail">
      <h3>{{selected.method}} {{selected.route}} · {{selected.duration}} ms</h3>
      <p class="mono">Trace {{selected.span.traceId}} / Segment {{selected.span.segmentId}} / Span {{selected.span.spanId}}</p>
      <button class="sw-btn" type="button" @click="share">复制入口分享链接</button><span role="status">{{shareNotice}}</span>
      <p>响应区间：{{clock(selected.span.startTime)}} – {{clock(selected.span.endTime)}}</p>
      <p v-if="metrics">同 Segment 已观测覆盖 {{metrics.covered}} ms · 未覆盖 {{metrics.uncovered}} ms · 跨 Segment / 无效时间排除 {{metrics.excluded}} · 不确定引用 {{metrics.uncertain}}。未覆盖时间不等于 CPU、锁或 GC。</p>
      <h4>同路由延迟散点（有限候选，不是随机样本）</h4>
      <p v-if="scatterBusy">查询对照样本中…</p><p v-if="scatterError" role="alert">{{scatterError}}</p>
      <p v-if="scatterBasis" class="notice">{{scatterBasis}}</p>
      <p v-if="scatter">独立查询 {{scatter.candidates}} 条候选 Trace，详情失败 {{scatter.failed}}，{{scatter.capped?'已截断':'未报告更多'}}，含当前点 {{points.length}} 个入口。</p>
      <TraceDistribution v-if="scatter&&points.length" :rows="points" :max-duration="Math.max(...points.map(p=>p.duration),1)" :selected-key="selected.key" :highlight-keys="brushKeys" @select="pickPoint" @brush="brush" />
      <p v-if="scatter" class="notice">拖动框选散点，与独立查询的其余点对照。<button v-if="brushKeys.length" class="sw-btn" type="button" @click="brushKeys=[]">清除框选</button></p>
      <CohortComparison v-if="scatter" :rows="independentComparison" :keys="brushKeys" :traces="availableTraces" />
      <div v-if="selectedMatches.length"><strong>命中子调用 {{selectedMatches.length}} 个</strong><div v-for="s in selectedMatches" :key="s.segmentId+':'+s.spanId"><button class="link" type="button" @click="openSpan(s)">{{s.component}} · {{s.serviceCode}} · {{s.endpointName}}</button></div></div>
      <h4>HTTP 入口响应时间线</h4>
      <EntryTimeline :spans="selectedSpans" :entry="selected" :match-keys="selectedMatches.map(spanKey)" @select="openSpan" />
      <details><summary>原生完整 Trace 瀑布图</summary>
        <NativeTraceWaterfall :spans="selectedSpans" :selected-span="detail??selected.span" @select-span="pickSpan" />
      </details>
      <EntryAnalysis v-if="query" :entry="selected" :spans="selectedSpans" :candidates="analysisCandidates" :comparison="independentComparison" :traces="availableTraces" :start-ms="query.startMs" :end-ms="query.endMs" :instance="instance.trim()" @select="s=>detail=s" />
      <EntryEvents v-if="query&&metricTarget" :query="query" :span="metricTarget" :response="selected.span" :services="services" />
      <EntryMetrics v-if="query&&metricTarget" :query="query" :span="metricTarget" :response="selected.span" :services="services" />
      <InstanceComparison v-if="query&&metricTarget" :query="query" :span="metricTarget" :response="selected.span" :services="services" />
    </section>
    <SpanDetailModal v-if="detail" :span="detail" :trace-id="detail.traceId" :service-colors="colors" @close="detail=null" />
  </section>
</template>
<style scoped>
.http-page{padding:16px;display:grid;gap:12px;min-width:0}.http-page h2,.http-page h3,.http-page h4{margin:0}.notice{color:var(--sw-fg-2);margin:4px 0;line-height:1.5}.filters{display:flex;flex-wrap:wrap;gap:12px;align-items:end}.filters label{display:grid;gap:4px;min-width:130px}.filters input,.filters select{background:var(--sw-bg-1);color:inherit;border:1px solid var(--sw-line-2);border-radius:4px;padding:7px;max-width:240px}.table-wrap{overflow:auto}table{width:100%;border-collapse:collapse;white-space:nowrap}td,th{padding:8px;text-align:left;border-bottom:1px solid var(--sw-line-2)}.chosen{background:var(--sw-bg-2)}.link{color:var(--sw-accent);background:none;border:0;cursor:pointer;text-align:left}.detail{padding:12px;min-width:0;overflow:auto}.mono{overflow-wrap:anywhere}.detail p{margin:8px 0}
</style>
