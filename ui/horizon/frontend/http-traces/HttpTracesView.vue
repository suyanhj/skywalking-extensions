<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed, ref, shallowRef, watch, onBeforeUnmount, defineAsyncComponent } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useAuthStore } from '@/state/auth';
import { copyText } from '@/utils/clipboard';
import { bffClient } from '@/api/client';
import type { NativeSpan, TraceListRow } from '@/api/client';
import { useLayerEntryKey } from '@/shell/useLayerEntry';
import { useSelectedService } from '@/layer/useSelectedService';
import { useLayerServices } from '@/layer/useLayerServices';
import { useLayers, layerMenuRows } from '@/shell/useLayers';
import { entryOf, layerPath } from '@/utils/layerRoute';
import { httpTraceMenuRows } from './navigation';
import TraceListPanel from '@/render/widgets/TraceListPanel.vue';
import { useI18n } from 'vue-i18n';
const TraceDistribution=defineAsyncComponent(()=>import('@/render/widgets/TraceDistribution.vue'));
const NativeTraceWaterfall=defineAsyncComponent(()=>import('@/layer/traces/NativeTraceWaterfall.vue'));
const SpanDetailModal=defineAsyncComponent(()=>import('@/render/widgets/SpanDetailModal.vue'));
const EntryTimeline=defineAsyncComponent(()=>import('./EntryTimeline.vue'));
const EntryMetrics=defineAsyncComponent(()=>import('./EntryMetrics.vue'));
const EntryEvents=defineAsyncComponent(()=>import('./EntryEvents.vue'));
const EntryAnalysis=defineAsyncComponent(()=>import('./EntryAnalysis.vue'));
const InstanceComparison=defineAsyncComponent(()=>import('./InstanceComparison.vue'));
const CohortComparison=defineAsyncComponent(()=>import('./CohortComparison.vue'));
import {childMatch,childFilterActive,emptyChildFilter,linkedCalls} from './cohorts';
import {parsePreset,readPresets,presetKey,type Preset} from './presets';
import { sameRoute } from './analysis';
import { parseShare, shareParams, type SharedEntry } from './share';
import { buildServiceColors } from '@/render/widgets/traceDetailShared';
import { coverage, filterEntries, spanKey, type Entry } from './entry';
import { readSample, type Query, type Sample } from './query';
const { layers } = useLayers();
const {t}=useI18n({useScope:'global'});
const auth=useAuthStore();
const currentRoute=useRoute(),router=useRouter();
const shared=shallowRef<SharedEntry|null>(parseShare({...currentRoute.query,service:currentRoute.query.httpService??currentRoute.query.service}));
const shareNotice=ref('');
const metricTarget=shallowRef<NativeSpan|null>(null);
const page=ref(1);
const pageSize=20;
const layer=useLayerEntryKey();
const {selectedId,setSelected}=useSelectedService();
const serviceId=computed(()=>selectedId.value??'');
const currentLayer=computed(()=>layers.value.find(l=>l.key===layer.value));
const supported=computed(()=>!!currentLayer.value&&httpTraceMenuRows(currentLayer.value,layerMenuRows(currentLayer.value),auth.hasVerbOnLayer('traces:read',layer.value)).some(r=>r.path==='http-traces'));
const rosterKey=computed(()=>supported.value?layer.value:'');
const {services,isLoading:rosterLoading,error:rosterError}=useLayerServices(rosterKey,{rideTicker:false});
const serviceReady=computed(()=>supported.value&&services.value.some(s=>s.id===serviceId.value&&!!s.name));
const advanced=ref(false),showPresets=ref(false),railOpen=ref(true);
type DetailTab='timeline'|'scatter'|'analysis'|'metrics'|'instances'|'events'|'raw';
const detailTab=ref<DetailTab>('timeline');
const tabs:{key:DetailTab;label:string}[]=[{key:'timeline',label:'响应时间线'},{key:'scatter',label:'同接口分布'},{key:'analysis',label:'调用分析'},{key:'metrics',label:'指标'},{key:'instances',label:'实例对比'},{key:'events',label:'事件'},{key:'raw',label:'完整 Trace'}];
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
const servicesError=computed(()=>rosterError.value?String(rosterError.value):'');
const child=ref(emptyChildFilter());
const brushKeys=ref<string[]>([]);
const presets=ref<Preset[]>([]),presetName=ref(''),chosenPreset=ref(''),presetNotice=ref('');

const storageKey=computed(()=>auth.user?.username?presetKey(auth.user.username,auth.user.provider??''):'');
watch(storageKey,key=>{
  presets.value=[];chosenPreset.value='';presetName.value='';presetNotice.value='';
  if(key)try{presets.value=readPresets(localStorage.getItem(key));}catch{presetNotice.value='浏览器存储不可用';}
},{immediate:true});
let generation=0, selectionGeneration=0;
function reset() {
  generation++; selectionGeneration++; brushKeys.value=[];
  sample.value=null; scatter.value=null; selected.value=null; detail.value=null; metricTarget.value=null; page.value=1;
  query.value=null; error.value=''; scatterError.value=''; scatterBasis.value=''; busy.value=false; scatterBusy.value=false;
}
watch([layer,serviceId,minutes,traceId,candidateLimit,candidateOrder],reset,{flush:'sync'});
// A share link restores conditions, but never queries until Run query.
let restoredShare=false;
watch([services,layer],()=>{
  const link=shared.value;
  if(restoredShare||!link||link.layer!==layer.value||!services.value.some(s=>s.id===link.serviceId))return;
  restoredShare=true;advanced.value=true;
  if(serviceId.value!==link.serviceId)setSelected(link.serviceId);
  traceId.value=link.traceId;method.value=link.filters.method??'';state.value=link.filters.state??'ALL';
  minimum.value=link.filters.minMs??null;maximum.value=link.filters.maxMs??null;
},{immediate:true});
watch(detailTab,tab=>{if(tab!=='scatter'&&scatterBusy.value){selectionGeneration++;scatterBusy.value=false;}});
watch(supported,ok=>{if(!ok)reset();},{flush:'sync'});
onBeforeUnmount(()=>{generation++;selectionGeneration++;});
const filters=computed(()=>({
  method:method.value,route:route.value.trim(),instance:instance.value.trim(),state:state.value,
  minMs:minimum.value===null||minimum.value===''?undefined:Number(minimum.value),
  maxMs:maximum.value===null||maximum.value===''?undefined:Number(maximum.value),
  tagKey:tagKey.value.trim(),tagValue:tagValue.value,
}));
const linkedIndex=computed(()=>childFilterActive(child.value)?new Map((sample.value?.rows??[]).map(e=>[e.key,linkedCalls(sample.value?.traces.get(e.span.traceId)??[],e)])):new Map<string,ReturnType<typeof linkedCalls>>());
const matchingSpans=computed(()=>childFilterActive(child.value)?new Map((sample.value?.rows??[]).map(e=>[e.key,childMatch(linkedIndex.value.get(e.key)?.calls??[],e,child.value)])):new Map<string,NativeSpan[]>());
const rows=computed(()=>filterEntries(sample.value?.rows??[],filters.value).filter(e=>!childFilterActive(child.value)||(matchingSpans.value.get(e.key)?.length??0)>0));
watch(child,()=>{page.value=1;},{deep:true});
watch(instance,()=>{brushKeys.value=[];});
const pages=computed(()=>Math.max(1,Math.ceil(rows.value.length/pageSize)));
const pageRows=computed(()=>rows.value.slice((page.value-1)*pageSize,page.value*pageSize));
watch(filters,()=>{page.value=1;});
async function run(link?:SharedEntry){
  if(!serviceReady.value)return;
  reset(); shared.value=null; shareNotice.value='';
  const picked=services.value.find(s=>s.id===serviceId.value);
  if(!picked||!layer.value||!supported.value)return;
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
        if(entry)pick(entry);else error.value='分享的入口未返回（可能已过期、未采集或无权限）。';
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
  return [...unique.values()].map(listRow);
});
function pick(row:Entry){
  if(!query.value)return;
  selectionGeneration++;detailTab.value='timeline';
  brushKeys.value=[]; selected.value=row; detail.value=null; metricTarget.value=row.span; scatter.value=null; scatterError.value=''; scatterBasis.value=''; scatterBusy.value=false;
}
function closeDetail(){selectionGeneration++;selected.value=null;detail.value=null;metricTarget.value=null;scatter.value=null;scatterBusy.value=false;brushKeys.value=[];}
async function loadScatter(){
  const q=query.value,row=selected.value;
  if(!q||!row||detailTab.value!=='scatter'||scatterBusy.value||scatter.value)return;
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
  if(!currentLayer.value)return;
  const params=shareParams(query.value,selected.value,filters.value);
  const href=router.resolve({path:layerPath(entryOf(currentLayer.value),'http-traces'),query:{...params,httpService:params.service}}).href;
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
  reset();setSelected(p.serviceId);minutes.value=p.minutes;candidateLimit.value=p.limit;candidateOrder.value=p.order;method.value=p.method;state.value=p.state;minimum.value=p.min;maximum.value=p.max;
  traceId.value='';route.value='';instance.value='';tagKey.value='';tagValue.value='';child.value=emptyChildFilter();presetNotice.value='已恢复相对时间和常用条件，请手动查询';
}
function applyPreset(){const p=presets.value.find(x=>x.name===chosenPreset.value);if(!p)return;
  if(p.layer!==layer.value){presetNotice.value='请先切换到该常用查询所属应用分组';return;}
  shared.value=null;applyPresetFields(p);
}
function runConfirmed(){const link=shared.value;void run(link&&link.layer===layer.value&&link.serviceId===serviceId.value&&link.traceId===traceId.value?link:undefined);}
function listRow(e:Entry):TraceListRow{return {key:e.key,endpointNames:[e.span.endpointName],duration:e.duration,start:String(e.span.startTime),isError:e.span.isError===true,errorUnknown:typeof e.span.isError!=='boolean',traceIds:[e.span.traceId]};}
const listRows=computed(()=>pageRows.value.map(listRow));
const maxDuration=computed(()=>Math.max(1,...rows.value.map(e=>e.duration)));
function pickList(row:TraceListRow){const e=rows.value.find(x=>x.key===row.key);if(e)pick(e);}
function removePreset(){persistPresets(presets.value.filter(p=>p.name!==chosenPreset.value));chosenPreset.value='';}
const clock=(ms:number)=>new Date(ms).toLocaleString();
</script>
<template>
  <section v-if="supported" class="http-page">
    <header class="tr-toolbar sw-card">
      <div class="tr-toolbar-head">
        <span class="kicker">HTTP 慢请求</span>
        <span class="hint">有限候选 · 按入口耗时排序</span>
        <span v-if="busy" class="hint">{{t('refreshing…')}}</span>
        <button class="sw-btn small ghost" type="button" @click="advanced=!advanced">{{advanced?'收起条件':'更多条件'}}</button>
        <button v-if="storageKey" class="sw-btn small ghost" type="button" @click="showPresets=!showPresets">常用查询</button>
        <button class="sw-btn primary tr-run-btn" type="button" :disabled="!serviceReady||busy" @click="runConfirmed">{{t('Run query')}}</button>
        <button v-if="busy" class="sw-btn small ghost" type="button" @click="reset">取消</button>
      </div>
      <div class="tr-conditions">
        <label class="cf"><span>{{t('Time range')}}</span><select v-model.number="minutes" class="cf-input"><option :value="5">5 min</option><option :value="15">15 min</option><option :value="30">30 min</option><option :value="60">60 min</option></select></label>
        <label class="cf"><span>HTTP Method</span><select v-model="method" class="cf-input"><option value="">{{t('All')}}</option><option v-for="m in ['GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS','CONNECT','TRACE']" :key="m">{{m}}</option></select></label>
        <label class="cf cf-wide"><span>{{t('Endpoint')}}（精确）</span><input v-model.trim="route" class="cf-input mono" :placeholder="t('All')" /></label>
        <label class="cf"><span>{{t('Status')}}</span><select v-model="state" class="cf-input"><option value="ALL">{{t('All')}}</option><option value="SUCCESS">{{t('Success')}}</option><option value="ERROR">{{t('Error')}}</option></select></label>
        <label class="cf"><span>{{t('Duration range (ms)')}}</span><div class="cf-range"><input v-model.number="minimum" class="cf-input" type="number" min="0" :placeholder="t('min')" /><span>–</span><input v-model.number="maximum" class="cf-input" type="number" min="0" :placeholder="t('max')" /></div></label>
        <label class="cf"><span>{{t('Limit')}}</span><select v-model.number="candidateLimit" class="cf-input"><option :value="20">20</option><option :value="60">60</option><option :value="100">100</option></select></label>
        <label class="cf"><span>候选获取顺序</span><select v-model="candidateOrder" class="cf-input"><option value="BY_START_TIME">{{t('Newest')}}</option><option value="BY_DURATION">Trace/Segment {{t('Slowest')}}</option></select></label>
      </div>
      <div v-if="advanced" class="tr-conditions extra">
        <label class="cf cf-wide"><span>Trace ID</span><input v-model.trim="traceId" class="cf-input mono" /></label>
        <label class="cf"><span>{{t('Instance')}}（精确）</span><input v-model.trim="instance" class="cf-input" /></label>
        <label class="cf"><span>Tag key / value</span><div class="cf-range"><input v-model="tagKey" class="cf-input" placeholder="key" /><input v-model="tagValue" class="cf-input" placeholder="value" /></div></label>
        <label class="cf"><span>子调用组件</span><input v-model.trim="child.component" class="cf-input" /></label>
        <label class="cf"><span>下游服务</span><input v-model.trim="child.service" class="cf-input" /></label>
        <label class="cf"><span>子调用最小耗时 ms</span><input type="number" min="0" :value="child.minMs??''" class="cf-input" @input="childMinimum" /></label>
        <div class="cf"><label><input type="checkbox" v-model="child.error" /> 子调用错误</label><label><input type="checkbox" v-model="child.entrySuccess" /> 入口成功且内部错误</label><button class="sw-btn small ghost" type="button" @click="child=emptyChildFilter()">清除子条件</button></div>
      </div>
      <div v-if="showPresets&&storageKey" class="preset-row extra">
        <select v-model="chosenPreset" class="cf-input"><option value="">常用查询</option><option v-for="p in presets" :key="p.name" :value="p.name">{{p.name}}</option></select>
        <button class="sw-btn small ghost" type="button" :disabled="!chosenPreset" @click="applyPreset">恢复</button><button class="sw-btn small ghost" type="button" :disabled="!chosenPreset" @click="removePreset">删除</button>
        <input v-model="presetName" class="cf-input" placeholder="名称" maxlength="80" /><button class="sw-btn small ghost" type="button" :disabled="!serviceId||!presetName.trim()" @click="savePreset">保存</button><span class="hint">{{presetNotice}}</span>
      </div>
      <div v-if="shared" class="hint">分享入口：确认服务及条件后运行查询，使用链接的绝对时间窗。</div>
      <div v-if="candidateLimit>20" class="hint">最多 {{candidateLimit}} 次顺序详情读取；不是全量排行。</div>
    </header>
    <div v-if="servicesError||error" class="banner err" role="alert">{{servicesError||error}}</div>
    <div v-if="sample&&query" class="tr-api-banner">{{clock(query.startMs)}} – {{clock(query.endMs)}} · 候选 {{sample.candidates}} · 详情失败 {{sample.failed}} · HTTP 入口 {{sample.rows.length}} · 命中 {{rows.length}} · {{sample.capped?'已截断':'候选页未报告更多'}}。入口条件在候选内筛选；非全量排行。</div>
    <article v-if="!selected" class="sw-card tr-list-card">
      <header class="tr-list-head"><h4>HTTP 请求</h4><span v-if="sample" class="hint">{{rows.length}} 条</span></header>
      <div v-if="!serviceReady" class="tr-empty">{{rosterLoading?t('Resolving service…'):t('Pick a service to run this query.')}}</div>
      <div v-else-if="busy" class="tr-empty">{{t('Reading data…')}}</div>
      <div v-else-if="!sample" class="tr-empty">{{t('Pick your conditions, then click Run query.')}}</div>
      <div v-else-if="!rows.length" class="tr-empty">候选样本无匹配入口，不代表整个时间窗无请求。</div>
      <div v-else class="table-wrap">
        <table><thead><tr><th>Method / {{t('Endpoint')}}</th><th>{{t('Status')}}</th><th>{{t('Duration range (ms)')}}</th><th>{{t('Instance')}}</th><th>Start</th><th>Trace ID</th></tr></thead>
        <tbody><tr v-for="row in pageRows" :key="row.key" @click="pick(row)">
          <td><button class="link mono" type="button" @click.stop="pick(row)">{{row.method||'—'}} {{row.route||'—'}}</button></td>
          <td><span :class="row.span.isError===true?'status-err':row.span.isError===false?'status-ok':'hint'">{{row.span.isError===true?'ERR':row.span.isError===false?'OK':'—'}}</span></td>
          <td class="mono">{{row.duration}} ms<div class="duration-track"><i :style="{width:100*row.duration/maxDuration+'%'}" /></div></td>
          <td>{{row.span.serviceInstanceName}}</td><td class="mono">{{clock(row.span.startTime)}}</td><td class="mono">{{row.span.traceId}}</td>
        </tr></tbody></table>
      </div>
      <footer v-if="rows.length" class="pagination"><button class="sw-btn small ghost" type="button" :disabled="page===1" @click="page--">«</button><span class="hint">{{page}} / {{pages}}</span><button class="sw-btn small ghost" type="button" :disabled="page>=pages" @click="page++">»</button></footer>
    </article>
    <section v-else class="tr-detail-split" :class="{'rail-collapsed':!railOpen}">
      <aside class="rail">
        <TraceListPanel foldable :rail-open="railOpen" :rows="listRows" :selected-key="selected.key" :max-duration="maxDuration" title="HTTP 请求" :count-hint="rows.length" @select="pickList" @toggle-rail="railOpen=!railOpen" />
        <div v-if="railOpen" class="pagination"><button class="sw-btn small ghost" type="button" :disabled="page===1" @click="page--">«</button><span class="hint">{{page}} / {{pages}}</span><button class="sw-btn small ghost" type="button" :disabled="page>=pages" @click="page++">»</button></div>
      </aside>
      <article class="sw-card detail">
        <header class="tr-list-head"><h4 class="mono">{{selected.method}} {{selected.route}}</h4><span class="kicker">{{selected.duration}} ms</span><span class="hint grow">{{shareNotice}}</span><button class="sw-btn small ghost" type="button" @click="share">分享</button><button class="sw-btn small ghost" type="button" @click="closeDetail">{{t('Close')}}</button></header>
        <div class="detail-meta mono">{{selected.span.traceId}} / {{selected.span.segmentId}} / {{selected.span.spanId}}<br />{{clock(selected.span.startTime)}} – {{clock(selected.span.endTime)}} · {{selected.span.serviceInstanceName}}</div>
        <nav class="detail-tabs" role="tablist"><button v-for="tab in tabs" :key="tab.key" type="button" role="tab" :aria-selected="detailTab===tab.key" :class="{on:detailTab===tab.key}" @click="detailTab=tab.key">{{tab.label}}</button></nav>
        <div class="detail-body">
          <template v-if="detailTab==='timeline'">
            <p v-if="metrics" class="hint">同 Segment 覆盖 {{metrics.covered}} ms · 未覆盖 {{metrics.uncovered}} ms · 不确定引用 {{metrics.uncertain}} · 排除 {{metrics.excluded}}。未覆盖不等于 CPU、锁或 GC。</p>
            <EntryTimeline :spans="selectedSpans" :entry="selected" :match-keys="selectedMatches.map(spanKey)" @select="openSpan" />
            <div v-if="selectedMatches.length" class="hint">命中子调用 {{selectedMatches.length}} 个 <div v-for="s in selectedMatches" :key="spanKey(s)"><button class="link" type="button" @click="openSpan(s)">{{s.component}} · {{s.serviceCode}} · {{s.endpointName}}</button></div></div>
          </template>
          <template v-else-if="detailTab==='scatter'">
            <div class="tr-toolbar-head"><span class="kicker">同接口分布</span><button class="sw-btn primary tr-run-btn" type="button" :disabled="scatterBusy||!!scatter" @click="loadScatter">{{scatterBusy?t('Reading data…'):'加载同接口样本'}}</button></div>
            <p v-if="!scatter" class="hint">按需读取最多 20 条独立近期候选。未加载不发起查询。</p>
            <p v-if="scatterError" class="banner err">{{scatterError}}</p><p v-if="scatterBasis" class="hint">{{scatterBasis}}</p>
            <template v-if="scatter"><p class="hint">候选 {{scatter.candidates}} · 详情失败 {{scatter.failed}} · {{scatter.capped?'已截断':'未报告更多'}} · {{points.length}} 个入口</p>
              <TraceDistribution :rows="points" :max-duration="Math.max(...points.map(p=>p.duration),1)" :selected-key="selected.key" :highlight-keys="brushKeys" @select="pickPoint" @brush="brush" />
              <button v-if="brushKeys.length" class="sw-btn small ghost" type="button" @click="brushKeys=[]">清除框选</button>
              <CohortComparison v-if="brushKeys.length" :rows="independentComparison" :keys="brushKeys" :traces="availableTraces" />
            </template>
          </template>
          <EntryAnalysis v-else-if="detailTab==='analysis'&&query" :entry="selected" :spans="selectedSpans" :candidates="analysisCandidates" :comparison="independentComparison" :traces="availableTraces" :start-ms="query.startMs" :end-ms="query.endMs" :instance="instance.trim()" @select="s=>detail=s" />
          <EntryMetrics v-else-if="detailTab==='metrics'&&query&&metricTarget" :query="query" :span="metricTarget" :response="selected.span" :services="services" />
          <InstanceComparison v-else-if="detailTab==='instances'&&query&&metricTarget" :query="query" :span="metricTarget" :response="selected.span" :services="services" />
          <EntryEvents v-else-if="detailTab==='events'&&query&&metricTarget" :query="query" :span="metricTarget" :response="selected.span" :services="services" />
          <NativeTraceWaterfall v-else-if="detailTab==='raw'" :spans="selectedSpans" :selected-span="detail??selected.span" @select-span="pickSpan" />
        </div>
      </article>
    </section>
    <SpanDetailModal v-if="detail" :span="detail" :trace-id="detail.traceId" :service-colors="colors" @close="detail=null" />
  </section>
  <div v-else class="sw-card tr-empty">此应用未提供 Native Trace 或当前账号无 Trace 读取权限。</div>
</template>
<style scoped>
.http-page{display:flex;flex-direction:column;gap:12px;padding:4px 0 0;min-width:0;min-height:0;font-size:11.5px;color:var(--sw-fg-1)}
.tr-toolbar{padding:10px 12px;display:flex;flex-direction:column;gap:10px}.tr-toolbar-head{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.tr-run-btn{margin-left:auto}.kicker{font-size:10px;text-transform:uppercase;letter-spacing:.1em;color:var(--sw-accent);font-weight:600}.hint{font-size:10.5px;color:var(--sw-fg-3);overflow-wrap:anywhere}.tr-conditions{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px 10px}.cf{display:flex;flex-direction:column;gap:3px;font-size:11px;color:var(--sw-fg-3);font-weight:500;min-width:0}.cf-wide{grid-column:span 2}.cf-input{height:28px;padding:0 8px;background:var(--sw-bg-2);border:1px solid var(--sw-line-2);border-radius:4px;color:var(--sw-fg-0);font:inherit;font-size:11px;width:100%;min-width:0;box-sizing:border-box}.cf-range{display:flex;gap:4px;align-items:center}.extra{border-top:1px dashed var(--sw-line);padding-top:8px}.preset-row{display:flex;gap:6px;align-items:center;flex-wrap:wrap}.preset-row .cf-input{width:160px}.sw-btn.primary{background:var(--sw-accent);color:var(--sw-bg-0);border:none;height:26px;padding:0 14px;border-radius:4px;font-size:11px;font-weight:600;cursor:pointer}.sw-btn.small{height:24px;padding:0 10px;font-size:11px}.sw-btn.ghost{background:transparent;border:1px solid var(--sw-line-2);color:var(--sw-fg-2)}.sw-btn:disabled{opacity:.5;cursor:not-allowed}.tr-list-card{padding:0;display:flex;flex-direction:column;min-height:0;overflow:hidden}.tr-list-head{display:flex;align-items:center;gap:8px;padding:10px 14px;border-bottom:1px solid var(--sw-line);flex-wrap:wrap}.tr-list-head h4{margin:0;font-size:12px;font-weight:600;color:var(--sw-fg-0);overflow-wrap:anywhere}.tr-empty{padding:24px;text-align:center;color:var(--sw-fg-3);font-size:11.5px}.tr-api-banner{padding:7px 12px;border:1px solid var(--sw-line);border-radius:6px;background:var(--sw-bg-2);color:var(--sw-fg-2);font-size:11px;line-height:1.5}.banner.err{padding:8px 12px;background:var(--sw-err-soft);border:1px solid var(--sw-err);border-radius:6px;color:var(--sw-err);font-size:11.5px}.table-wrap{overflow:auto;max-height:calc(100vh - 300px);min-height:120px}table{width:100%;border-collapse:collapse;white-space:nowrap;font-size:11.5px}th,td{padding:8px 10px;text-align:left;border-bottom:1px solid var(--sw-line)}th{position:sticky;top:0;background:var(--sw-bg-2);color:var(--sw-fg-2);z-index:1;font-weight:500}tbody tr{cursor:pointer}tbody tr:hover{background:var(--sw-bg-2)}.status-ok{color:var(--sw-ok)}.status-err{color:var(--sw-err)}.duration-track{height:4px;background:var(--sw-bg-2);border-radius:3px;margin-top:4px}.duration-track i{height:4px;display:block;background:var(--sw-info);border-radius:3px}.link{background:none;border:0;color:var(--sw-info);cursor:pointer;padding:0;font:inherit;text-align:left}.mono{font-family:var(--sw-mono)}.pagination{display:flex;justify-content:flex-end;align-items:center;gap:8px;padding:6px 12px}.tr-detail-split{display:grid;grid-template-columns:320px minmax(0,1fr);gap:12px;align-items:start;min-width:0}.tr-detail-split.rail-collapsed{grid-template-columns:64px minmax(0,1fr)}.rail{min-width:0;max-height:calc(100vh - 220px);overflow:auto}.detail{padding:0;min-width:0;overflow:hidden}.detail-meta{padding:8px 14px;color:var(--sw-fg-2);font-size:10.5px;overflow-wrap:anywhere}.detail-tabs{display:flex;gap:2px;padding:0 10px;border-bottom:1px solid var(--sw-line);overflow:auto}.detail-tabs button{background:transparent;color:var(--sw-fg-2);border:0;border-bottom:2px solid transparent;padding:8px 10px;white-space:nowrap;font:inherit;cursor:pointer}.detail-tabs button.on{border-bottom-color:var(--sw-accent);color:var(--sw-fg-0)}.detail-body{padding:12px;min-width:0;overflow:auto;max-height:calc(100vh - 260px);min-height:180px}.detail-body :deep(h4){font-size:12px;font-weight:600}.detail-body :deep(p){font-size:11px}.detail-body :deep(table){font-size:11px}.detail-body :deep(.sw-btn){font-size:11px}.grow{flex:1}.detail-body .hint{margin:6px 0}@media(max-width:900px){.tr-conditions{grid-template-columns:repeat(2,minmax(0,1fr))}.tr-detail-split{grid-template-columns:minmax(0,1fr)}.tr-detail-split.rail-collapsed{grid-template-columns:minmax(0,1fr)}.rail{max-height:220px}.detail-body{max-height:none}.table-wrap{max-height:none}}
</style>
