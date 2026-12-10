<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import {computed,ref,shallowRef,watch,onBeforeUnmount,defineAsyncComponent} from 'vue';
import {useAuthStore} from '@/state/auth';
import {useLayerEntryKey} from '@/shell/useLayerEntry';
import {useSelectedService} from '@/layer/useSelectedService';
import {useLayerServices} from '@/layer/useLayerServices';
import {useLayers,layerMenuRows} from '@/shell/useLayers';
import {useI18n} from 'vue-i18n';
import {copyText} from '@/utils/clipboard';
import type {NativeSpan,TraceListRow} from '@/api/client';
import TagInput from '@/components/primitives/TagInput.vue';
import DateTimeField from '@/components/primitives/DateTimeField.vue';
import TraceListPanel from '@/render/widgets/TraceListPanel.vue';
import {buildServiceColors} from '@/render/widgets/traceDetailShared';
import {NO_TIME_RANGE} from '@/layer/traces/useTraceQueryMode';
import {resolveRecordRange,recordRangeWarning,MAX_RECORD_RANGE_DAYS,SLOW_RECORD_RANGE_HOURS} from '@/utils/recordTimeRange';
import {httpTraceMenuRows} from '../navigation';
import {readEntryPage,createEntryPaging,PAGE_SIZE,type Query,type Sample} from '../shared/query';
import {exitInfo,callSource,linkedDestination,outboundEntries} from '../shared/exit';
import {matchesExit,summarizeExits,targetKey,type ExitFilters} from './outbound';
import {instanceSamples} from '../shared/analysis';
import {metricContextQuery} from '../shared/metrics';
import type {Entry} from '../shared/span';
const TraceDistribution=defineAsyncComponent(()=>import('@/render/widgets/TraceDistribution.vue'));
const EntryTimeline=defineAsyncComponent(()=>import('../shared/components/SpanTimeline.vue'));
const SpanDetailModal=defineAsyncComponent(()=>import('@/render/widgets/SpanDetailModal.vue'));
const EntryMetrics=defineAsyncComponent(()=>import('../shared/components/SpanMetrics.vue'));
const {t}=useI18n({useScope:'global'}),auth=useAuthStore(),layer=useLayerEntryKey();
const {layers}=useLayers(),{selectedId}=useSelectedService();
const serviceId=computed(()=>selectedId.value??'');
const supported=computed(()=>{const l=layers.value.find(l=>l.key===layer.value);return !!l&&httpTraceMenuRows(l,layerMenuRows(l),auth.hasVerbOnLayer('traces:read',layer.value)).some(r=>r.path==='outbound-traces');});
const {services,isLoading,error:rosterError}=useLayerServices(computed(()=>supported.value?layer.value:''),{rideTicker:false});
const service=computed(()=>supported.value?services.value.find(s=>s.id===serviceId.value&&!!s.name):undefined);
const protocol=ref<'ALL'|'HTTP'|'RPC'>('ALL'),peer=ref(''),host=ref(''),operation=ref(''),component=ref(''),instance=ref('');
const method=ref(''),status=ref(''),state=ref<'ALL'|'ERROR'|'SUCCESS'>('ALL'),association=ref<'ALL'|'linked'|'unconfirmed'>('ALL');
const minimum=ref<number|string|null>(null),maximum=ref<number|string|null>(null),tagInput=ref(''),traceId=ref('');
const advanced=ref(true),order=ref<'BY_START_TIME'|'BY_DURATION'>('BY_START_TIME'),timeChoice=ref(30);
const customStart=ref<string|null>(null),customEnd=ref<string|null>(null);
const timePresets=[{minutes:5,label:'Last 5 min'},{minutes:15,label:'Last 15 min'},{minutes:30,label:'Last 30 min'},{minutes:60,label:'Last 1 hour'},{minutes:180,label:'Last 3 hours'},{minutes:360,label:'Last 6 hours'},{minutes:720,label:'Last 12 hours'},{minutes:1440,label:'Last 24 hours'}];
const localDateTime=(ms:number)=>{const d=new Date(ms),pad=(n:number)=>String(n).padStart(2,'0');return d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate())+'T'+pad(d.getHours())+':'+pad(d.getMinutes());};
const custom=computed(()=>timeChoice.value===-1);
watch(custom,v=>{if(v&&(!customStart.value||!customEnd.value)){const now=Date.now();customStart.value=localDateTime(now-30*60000);customEnd.value=localDateTime(now);}});
let previousTime=30;
watch(()=>traceId.value.trim(),(id,old)=>{if(id&&!old){previousTime=timeChoice.value;timeChoice.value=NO_TIME_RANGE;}else if(!id&&old)timeChoice.value=previousTime;},{flush:'sync'});
watch(protocol,v=>{if(v==='RPC'){host.value='';method.value='';status.value='';}});
const noTime=computed(()=>timeChoice.value===NO_TIME_RANGE&&!!traceId.value.trim());
const range=computed(()=>resolveRecordRange(customStart.value,customEnd.value));
const rangeError=computed(()=>custom.value&&typeof range.value==='string'?range.value:'');
const rangeWarning=computed(()=>recordRangeWarning(custom.value?(typeof range.value==='string'?null:range.value.endMs-range.value.startMs):timeChoice.value*60000));
const minutes=computed(()=>Math.min(60,Math.max(1,timeChoice.value>0?timeChoice.value:30)));
const filters=computed<ExitFilters>(()=>{const raw=tagInput.value,eq=raw.indexOf('=');return {protocol:protocol.value,peer:peer.value.trim(),host:protocol.value==='RPC'?'':host.value.trim(),operation:operation.value.trim(),component:component.value.trim(),instance:instance.value.trim(),method:protocol.value==='RPC'?'':method.value,status:protocol.value==='RPC'?'':status.value.trim(),state:state.value,association:association.value,minMs:minimum.value===null||minimum.value===''?undefined:Number(minimum.value),maxMs:maximum.value===null||maximum.value===''?undefined:Number(maximum.value),tagKey:eq>0?raw.slice(0,eq).trim():'',tagValue:eq>0?raw.slice(eq+1):''};});
const valid=computed(()=>{const f=filters.value;return !rangeError.value&&(!traceId.value.trim()||/^[^\s*?]+$/.test(traceId.value.trim()))&&(!f.status||/^[1-5][0-9]{2}$/.test(f.status))&&(!tagInput.value.trim()||!!f.tagKey)&&(f.minMs===undefined||Number.isFinite(f.minMs)&&f.minMs>=0)&&(f.maxMs===undefined||Number.isFinite(f.maxMs)&&f.maxMs>=0)&&(f.minMs===undefined||f.maxMs===undefined||f.minMs<=f.maxMs);});
const sample=shallowRef<Sample|null>(null),query=shallowRef<Query|null>(null),selected=shallowRef<Entry|null>(null),detail=shallowRef<NativeSpan|null>(null);
const busy=ref(false),error=ref(''),progress=ref(''),page=ref(1),brush=ref<string[]>([]),railOpen=ref(true);
const tab=ref<'trace'|'analysis'|'metrics'>('trace'),view=ref<'list'|'summary'>('list'),byOperation=ref(false),summaryTarget=ref('');
const summarySort=ref<'max'|'avg'|'count'|'p95'|'errors'>('max');
const applied=shallowRef<ExitFilters>({}),appliedTime=ref('');
const timeKey=computed(()=>JSON.stringify([timeChoice.value,customStart.value,customEnd.value,traceId.value.trim(),order.value]));
const dirty=computed(()=>!!query.value&&(JSON.stringify(filters.value)!==JSON.stringify(applied.value)||timeKey.value!==appliedTime.value));
let paging=createEntryPaging(),generation=0,controller:AbortController|null=null;
const rows=computed(()=>sample.value?.rows??[]);
const cached=computed(()=>sample.value?[...paging.rows]:[]);
const groups=computed(()=>summarizeExits(cached.value,byOperation.value).sort((a,b)=>b[summarySort.value]-a[summarySort.value]));
const summaryRows=computed(()=>summaryTarget.value?cached.value.filter(r=>targetKey(r,byOperation.value)===summaryTarget.value):[]);
const pageRows=computed(()=>brush.value.length?rows.value.filter(e=>brush.value.includes(e.key)):rows.value);
const choices=(values:string[])=>[...new Set(values.filter(Boolean))].sort((a,b)=>a.localeCompare(b)).slice(0,100);
const observed=computed(()=>rows.value.map(e=>exitInfo(e.span)));
const peerChoices=computed(()=>choices(observed.value.map(i=>i.peer)));
const hostChoices=computed(()=>choices(observed.value.map(i=>i.host)));
const opChoices=computed(()=>choices(observed.value.map(i=>i.operation)));
const compChoices=computed(()=>choices(rows.value.map(r=>r.span.component)));
const instanceChoices=computed(()=>choices(rows.value.map(r=>r.span.serviceInstanceName)));
const traces=computed(()=>selected.value?paging.traces.get(selected.value.span.traceId)??[]:[]);
const source=computed(()=>selected.value?callSource(traces.value,selected.value):null);
const destination=computed(()=>selected.value?linkedDestination(traces.value,selected.value):null);
const related=computed(()=>selected.value?cached.value.filter(r=>targetKey(r,true)===targetKey(selected.value!,true)):[]);
const sameTrace=computed(()=>selected.value?outboundEntries(traces.value,{service:selected.value.span.serviceCode,startMs:-Infinity,endMs:Infinity}).filter(r=>targetKey(r,true)===targetKey(selected.value!,true)):[]);
const instances=computed(()=>instanceSamples(related.value));
const colors=computed(()=>buildServiceColors(traces.value));
const maxDuration=computed(()=>Math.max(1,...rows.value.map(r=>r.duration)));
const canNext=computed(()=>!!sample.value?.hasNext&&!busy.value);
const canMetrics=computed(()=>auth.hasVerbOnLayer('metrics:read',layer.value));
const metricQuery=computed(()=>query.value&&selected.value?metricContextQuery(query.value,selected.value.span):null);
watch(canMetrics,ok=>{if(!ok&&tab.value==='metrics')tab.value='trace';});
const fmt=(v:number)=>v.toLocaleString(undefined,{maximumFractionDigits:2});
const clock=(v:number)=>new Date(v).toLocaleString();
function label(row:Entry){const i=exitInfo(row.span);return [i.method,i.host||i.peer,i.operation].filter(Boolean).join(' ');}
function listRow(e:Entry):TraceListRow{return {key:e.key,endpointNames:[label(e)],duration:e.duration,start:String(e.span.startTime),isError:e.span.isError===true,errorUnknown:typeof e.span.isError!=='boolean',traceIds:[e.span.traceId]};}
const points=computed(()=>rows.value.map(listRow)),listRows=computed(()=>pageRows.value.map(listRow));
function close(){selected.value=null;detail.value=null;tab.value='trace';}
function cancel(){generation++;controller?.abort();controller=null;busy.value=false;progress.value='';}
function reset(){cancel();paging=createEntryPaging();sample.value=null;query.value=null;page.value=1;brush.value=[];summaryTarget.value='';view.value='list';error.value='';close();}
watch([layer,serviceId,supported],reset,{flush:'sync'});onBeforeUnmount(cancel);
async function fetchPage(q:Query,n:number){
  if(busy.value||!service.value)return;
  const token=++generation;controller=new AbortController();const signal=controller.signal;
  busy.value=true;error.value='';
  const session=paging,f={...applied.value};
  try{
    const result=await readEntryPage(q,n,session,(row,spans)=>matchesExit(row,spans,f),()=>token===generation,s=>{
      progress.value='已扫描 '+(s.nextCandidatePage-1)+' 个候选页 · 已匹配 '+s.rows.length+' 条出站请求';
    },signal);
    if(token!==generation)return;
    query.value=q;
    if(n>1&&!result.rows.length&&!result.hasNext&&sample.value){sample.value={...sample.value,hasNext:false,candidates:result.candidates,failed:result.failed};return;}
    close();brush.value=[];summaryTarget.value='';sample.value=result;page.value=n;
  }catch(e){if(token===generation)error.value=String(e);}
  finally{if(token===generation){busy.value=false;controller=null;progress.value='';}}
}
function run(){
  if(!service.value||busy.value||!valid.value)return;
  const picked=service.value,customRange=custom.value?range.value:null;
  if(typeof customRange==='string')return;
  const endMs=noTime.value?0:customRange?.endMs??Date.now(),startMs=noTime.value?0:customRange?.startMs??endMs-timeChoice.value*60000;
  const q:Query={layer:layer.value,serviceId:picked.id,service:picked.name,startMs,endMs,traceId:traceId.value.trim(),order:order.value,direction:'outbound',...(noTime.value?{noTimeRange:true}:{})};
  reset();applied.value={...filters.value};appliedTime.value=timeKey.value;void fetchPage(q,1);
}
function move(n:number){if(query.value&&!busy.value&&n>=1&&n!==page.value&&(n<page.value||canNext.value))void fetchPage(query.value,n);}
function pick(row:Entry){if(busy.value)return;selected.value=row;detail.value=null;tab.value='trace';view.value='list';}
function pickPoint(row:TraceListRow){const e=rows.value.find(r=>r.key===row.key);if(e){brush.value=[];pick(e);}}
function pickList(row:TraceListRow){const e=cached.value.find(r=>r.key===row.key);if(e)pick(e);}
function brushPage(keys:string[]){const valid=new Set(rows.value.map(r=>r.key));brush.value=[...new Set(keys.filter(k=>valid.has(k)))];if(selected.value&&brush.value.length&&!brush.value.includes(selected.value.key))close();}
function chooseSummary(){close();view.value='summary';summaryTarget.value='';}
function showGroup(key:string){summaryTarget.value=summaryTarget.value===key?'':key;}
async function pickSummary(row:Entry){
  if(busy.value||!query.value)return;
  const index=paging.rows.findIndex(e=>e.key===row.key);if(index<0)return;
  const n=Math.floor(index/PAGE_SIZE)+1;
  if(n!==page.value)await fetchPage(query.value,n);
  if(rows.value.some(e=>e.key===row.key)){brush.value=[];pick(row);}
}
const copyNotice=ref('');
async function copyId(){if(selected.value)copyNotice.value=await copyText(selected.value.span.traceId)?'已复制 Trace ID':'复制失败';}
watch(()=>selected.value?.key,()=>{copyNotice.value='';});
</script>
<template>
<section v-if="supported" class="http-page">
  <div class="tr-top-strip">
    <header class="tr-toolbar sw-card">
      <div class="tr-toolbar-head"><span class="kicker">出站请求分析</span><span v-if="busy" class="hint" role="status">{{progress||t('Reading data…')}}</span><button class="sw-btn small ghost" type="button" @click="advanced=!advanced">{{advanced?'收起条件':'更多条件'}}</button><button class="sw-btn primary tr-run-btn" type="button" :disabled="!service||busy||!valid" data-testid="run-exit" @click="run">{{t('Run query')}}</button><button v-if="busy" class="sw-btn small ghost" type="button" @click="reset">取消</button></div>
      <div class="tr-conditions">
        <div class="cf" :class="{'cf-wide':custom}"><span>{{t('Time range')}}</span><div v-if="custom" class="cf-range"><DateTimeField v-model="customStart" class="cf-range-num" :aria-label="t('From')" /><span>–</span><DateTimeField v-model="customEnd" class="cf-range-num" :aria-label="t('To')" /><button class="sw-btn small ghost" type="button" @click="timeChoice=traceId.trim()?NO_TIME_RANGE:30">×</button></div><select v-else v-model.number="timeChoice" class="cf-input" data-testid="exit-time"><option v-if="traceId.trim()" :value="NO_TIME_RANGE">{{t('No time range')}}</option><option v-for="p in timePresets" :key="p.minutes" :value="p.minutes">{{t(p.label)}}</option><option :value="-1">{{t('Custom…')}}</option></select><span v-if="rangeError" class="cf-note cf-note--err">{{t(rangeError,{d:MAX_RECORD_RANGE_DAYS})}}</span><span v-else-if="rangeWarning" class="cf-note">{{t(rangeWarning,{h:SLOW_RECORD_RANGE_HOURS})}}</span></div>
        <label class="cf"><span>调用协议</span><select v-model="protocol" class="cf-input" data-testid="exit-protocol"><option value="ALL" title="HTTP + RPC">ALL</option><option>HTTP</option><option>RPC</option></select></label>
        <label class="cf"><span>目标 Peer（精确）</span><TagInput v-model="peer" kind="plain" :options="peerChoices" test-id="exit-peer" :placeholder="t('All')" /></label>
        <label class="cf"><span>操作 / 路径（包含）</span><TagInput v-model="operation" kind="plain" :options="opChoices" test-id="exit-operation" :placeholder="t('All')" /></label>
        <label v-if="protocol!=='RPC'" class="cf"><span>目标域名（精确）</span><TagInput v-model="host" kind="plain" :options="hostChoices" :placeholder="t('All')" /></label>
        <label v-if="protocol!=='RPC'" class="cf"><span>HTTP Method</span><select v-model="method" class="cf-input"><option value="">{{t('All')}}</option><option v-for="m in ['GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS','CONNECT','TRACE']" :key="m">{{m}}</option></select></label>
        <label v-if="protocol!=='RPC'" class="cf"><span>HTTP 状态码</span><input v-model.trim="status" class="cf-input" placeholder="200 / 429 / 500" /></label>
        <label class="cf"><span>{{t('Status')}}</span><select v-model="state" class="cf-input"><option value="ALL">{{t('All')}}</option><option value="SUCCESS">{{t('Success')}}</option><option value="ERROR">{{t('Error')}}</option></select></label>
        <label class="cf"><span>{{t('Duration range (ms)')}}</span><div class="cf-range"><input v-model.number="minimum" type="number" min="0" class="cf-input" :placeholder="t('min')" /><span>–</span><input v-model.number="maximum" type="number" min="0" class="cf-input" :placeholder="t('max')" /></div></label>
        <label class="cf"><span>{{t('Order')}}</span><select v-model="order" class="cf-input"><option value="BY_START_TIME">{{t('Newest')}}</option><option value="BY_DURATION">{{t('Slowest')}}</option></select></label>
      </div>
      <div v-if="advanced" class="tr-conditions extra">
        <label class="cf cf-wide"><span>Trace ID</span><input v-model.trim="traceId" class="cf-input mono" data-testid="exit-trace-id" /></label>
        <label class="cf"><span>{{t('Instance')}}（精确）</span><TagInput v-model="instance" kind="plain" :options="instanceChoices" /></label>
        <label class="cf"><span>组件（精确）</span><TagInput v-model="component" kind="plain" :options="compChoices" /></label>
        <label class="cf"><span>下游 Entry 关联</span><select v-model="association" class="cf-input"><option value="ALL">全部</option><option value="linked">已确认关联</option><option value="unconfirmed">未确认关联</option></select></label>
        <label class="cf cf-wide"><span>Tag key / value</span><TagInput v-model="tagInput" kind="trace" :key="layer+':'+serviceId+':'+minutes" :window-minutes="minutes" :disabled="!service" placeholder="key=value" /></label>
      </div>
      <div v-if="!valid&&!rangeError" class="banner err">请检查 Trace ID、耗时、HTTP 状态码及 Tag 条件。</div><div v-else-if="dirty" class="hint">条件已修改，运行查询生效，翻页仍使用已确认条件。</div>
    </header>
    <section class="sw-card page-scatter"><header class="page-scatter-head"><span class="kicker">{{t('Distribution')}} · 当前页 Exit</span><button v-if="brush.length" class="sw-btn small ghost" type="button" @click="brush=[]">{{t('Reset')}}</button></header><TraceDistribution :rows="points" :max-duration="maxDuration" :selected-key="selected?.key??null" :highlight-keys="brush" @select="pickPoint" @brush="brushPage" /></section>
  </div>
  <div v-if="error||rosterError" class="banner err" role="alert">{{error||String(rosterError)}}</div>
  <div v-if="sample&&query" class="tr-api-banner">{{query.noTimeRange?'Trace ID · 不限时间':clock(query.startMs)+' – '+clock(query.endMs)}} · 第 {{page}} 页 · 本页 {{rows.length}} 条 · 已缓存 {{cached.length}} 个匹配 Exit · {{sample.hasNext?'可继续查找':'候选已耗尽'}}<span v-if="sample.failed"> · 详情失败 {{sample.failed}}</span>。仅 HTTP/RPC 已采集样本；按 OAP 候选分页、页内排序，不是全量排行。</div>
  <div class="exit-switch"><button class="sw-btn small" type="button" :class="{primary:view==='list'}" @click="view='list'">请求明细</button><button class="sw-btn small" type="button" :class="{primary:view==='summary'}" @click="chooseSummary">目标汇总</button></div>
  <article v-if="view==='summary'" class="sw-card tr-list-card"><header class="tr-list-head"><h4>已缓存样本汇总</h4><label><input v-model="byOperation" type="checkbox" @change="summaryTarget=''" /> 按操作细分</label><label>排序 <select v-model="summarySort" class="cf-input"><option value="max">最大</option><option value="avg">平均</option><option value="p95">P95</option><option value="count">次数</option><option value="errors">错误数</option></select></label><span class="hint">不新增查询，不代表整个时间窗。</span></header>
    <div v-if="!groups.length" class="tr-empty">暂无已匹配样本。</div>
    <div v-else class="table-wrap"><table><thead><tr><th>协议</th><th>目标</th><th v-if="byOperation">操作</th><th>样本数</th><th>平均 ms</th><th>P95 ms</th><th>最大 ms</th><th>错误 / 未知</th></tr></thead><tbody><tr v-for="g in groups" :key="g.key" @click="showGroup(g.key)"><td>{{g.protocol}}</td><td><button class="link" type="button" @click.stop="showGroup(g.key)">{{g.target}}</button></td><td v-if="byOperation">{{g.operation}}</td><td>{{g.count}}</td><td>{{fmt(g.avg)}}</td><td>{{fmt(g.p95)}}</td><td>{{fmt(g.max)}}</td><td>{{g.errors}} / {{g.unknown}}</td></tr></tbody></table></div>
    <div v-if="summaryTarget" class="table-wrap"><table><thead><tr><th>调用</th><th>耗时</th><th>开始</th></tr></thead><tbody><tr v-for="r in summaryRows" :key="r.key"><td><button class="link" type="button" @click="pickSummary(r)">{{label(r)}}</button></td><td>{{r.duration}} ms</td><td>{{clock(r.span.startTime)}}</td></tr></tbody></table></div>
    <footer v-if="sample" class="pagination"><button class="sw-btn small ghost" type="button" :disabled="page===1||busy" @click="move(page-1)">上一页</button><span>第 {{page}} 页</span><button class="sw-btn small ghost" type="button" :disabled="!canNext" @click="move(page+1)">下一页</button></footer>
  </article>
  <article v-else-if="!selected" class="sw-card tr-list-card">
    <header class="tr-list-head"><h4>HTTP / RPC 出站请求</h4><span class="hint">{{pageRows.length}} 条</span></header>
    <div v-if="!service" class="tr-empty">{{isLoading?'读取服务目录…':'请选择服务'}}</div><div v-else-if="busy" class="tr-empty">{{t('Reading data…')}}</div><div v-else-if="!sample" class="tr-empty">选择条件后运行查询。</div><div v-else-if="!rows.length" class="tr-empty">未找到匹配的出站请求。</div>
    <div v-else class="table-wrap"><table><thead><tr><th>协议</th><th>目标 Peer / 域名</th><th>操作</th><th>组件</th><th>状态</th><th>耗时 ms</th><th>实例</th><th>开始</th><th>Trace ID</th></tr></thead><tbody><tr v-for="row in pageRows" :key="row.key" @click="pick(row)"><td>{{exitInfo(row.span).protocol}}</td><td>{{exitInfo(row.span).host||exitInfo(row.span).peer||'—'}}<div v-if="exitInfo(row.span).host&&exitInfo(row.span).peer&&exitInfo(row.span).host!==exitInfo(row.span).peer" class="hint">{{exitInfo(row.span).peer}}</div></td><td><button class="link mono" type="button" @click.stop="pick(row)">{{row.method}} {{row.route||'—'}}</button></td><td>{{row.span.component}}</td><td :class="row.span.isError===true?'status-err':row.span.isError===false?'status-ok':'hint'">{{row.span.isError===true?'ERR':row.span.isError===false?'OK':'—'}} {{exitInfo(row.span).status}}</td><td class="mono">{{row.duration}}<div class="duration-track"><i :style="{width:100*row.duration/maxDuration+'%'}" /></div></td><td>{{row.span.serviceInstanceName}}</td><td>{{clock(row.span.startTime)}}</td><td>{{row.span.traceId}}</td></tr></tbody></table></div>
    <footer v-if="sample" class="pagination"><button class="sw-btn small ghost" type="button" :disabled="page===1||busy" @click="move(page-1)">上一页</button><span>第 {{page}} 页</span><button class="sw-btn small ghost" type="button" :disabled="!canNext" data-testid="exit-next" @click="move(page+1)">下一页</button></footer>
  </article>
  <section v-else class="tr-detail-split" :class="{'rail-collapsed':!railOpen}">
    <aside class="rail"><TraceListPanel foldable :rail-open="railOpen" :rows="listRows" :selected-key="selected.key" :max-duration="maxDuration" title="出站请求" :count-hint="pageRows.length" @select="pickList" @toggle-rail="railOpen=!railOpen" /><footer v-if="railOpen" class="pagination rail-pagination"><button class="sw-btn small ghost" type="button" :disabled="page===1||busy" @click="move(page-1)">上一页</button><span>第 {{page}} 页</span><button class="sw-btn small ghost" type="button" :disabled="!canNext" @click="move(page+1)">下一页</button></footer></aside>
    <article class="sw-card detail">
      <header class="detail-meta identity-bar"><strong class="mono">{{label(selected)}} · {{selected.duration}} ms</strong><button class="sw-btn small ghost" type="button" @click="detail=selected.span">Span 详情</button><button class="sw-btn small ghost" type="button" @click="copyId">复制 Trace ID</button><span class="hint">{{copyNotice}}</span><button class="sw-btn small ghost identity-close" type="button" @click="close">{{t('Close')}}</button></header>
      <div class="detail-meta">调用方 {{selected.span.serviceCode}} / {{selected.span.serviceInstanceName||'—'}} · {{clock(selected.span.startTime)}} · {{selected.span.traceId}} / {{selected.span.segmentId}} / {{selected.span.spanId}}</div>
      <nav class="detail-tabs" role="tablist"><button type="button" :class="{on:tab==='trace'}" @click="tab='trace'">Trace</button><button type="button" :class="{on:tab==='analysis'}" @click="tab='analysis'">调用分析</button><button v-if="canMetrics" type="button" :class="{on:tab==='metrics'}" @click="tab='metrics'">指标</button></nav>
      <div class="detail-body">
        <EntryTimeline v-if="tab==='trace'" :entry="selected" :spans="traces" :match-keys="[selected.key]" outbound @select="s=>detail=s" />
        <section v-else-if="tab==='analysis'" class="exit-analysis">
          <h4>调用来源</h4><p>{{source?.entry?source.entry.endpointName:'未确认所属入口（可能是后台任务或链路不完整）'}} <span v-if="source?.uncertain" class="hint">· 引用不确定</span></p>
          <div class="source-path"><button v-for="(s,i) in source?.path??[]" :key="i" type="button" class="link mono" @click="detail=s">{{s.endpointName||s.component||'—'}}</button></div>
          <p>下游 Entry：{{destination?.name||'未确认'}}。未关联不等于第三方。</p>
          <h4>同目标 / 同操作样本</h4><p class="hint">当前已缓存 {{related.length}} 条；完整选中 Trace 内同服务同目标操作 {{sameTrace.length}} 条（不受列表过滤约束）。不是重试次数或全量调用量。</p>
          <div class="table-wrap"><table><thead><tr><th>调用方实例</th><th>样本数</th><th>中位耗时 ms</th><th>最大 ms</th><th>错误</th><th>未知</th></tr></thead><tbody><tr v-for="i in instances" :key="i.name"><td>{{i.name||'未知'}}</td><td>{{i.count}}</td><td>{{fmt(i.median)}}</td><td>{{i.max}}</td><td>{{i.errors}}</td><td>{{i.unknown}}</td></tr></tbody></table></div>
        </section>
        <EntryMetrics v-else-if="tab==='metrics'&&metricQuery&&canMetrics" :entry="selected" :span="selected.span" :response="selected.span" :spans="traces" :query="metricQuery" :services="services" />
      </div>
    </article>
  </section>
  <SpanDetailModal v-if="detail" :span="detail" :trace-id="detail.traceId" :service-colors="colors" @close="detail=null" />
</section>
<div v-else class="sw-card tr-empty">此应用未提供 Native Trace 或当前账号无 Trace 读取权限。</div>
</template>
<style scoped src="../shared/request-layout.css"></style>
<style scoped>.exit-switch{display:flex;gap:6px}.exit-switch .sw-btn{padding:4px 12px}.exit-analysis{display:grid;gap:8px}.exit-analysis h4,.exit-analysis p{margin:0}.source-path{display:flex;flex-wrap:wrap;gap:6px}.source-path button+button:before{content:'→ ';color:var(--sw-fg-3)}.source-path button{overflow-wrap:anywhere}.tr-list-head label{display:flex;align-items:center;gap:4px}.tr-list-head select{width:auto}</style>
