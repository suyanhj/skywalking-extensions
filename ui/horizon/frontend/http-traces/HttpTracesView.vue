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
import { useLayerInstances } from '@/layer/useLayerInstances';
import { useLayerEndpoints } from '@/layer/useLayerEndpoints';
import TagInput from '@/components/primitives/TagInput.vue';
import DateTimeField from '@/components/primitives/DateTimeField.vue';
import {NO_TIME_RANGE} from '@/layer/traces/useTraceQueryMode';
import {resolveRecordRange,recordRangeWarning,MAX_RECORD_RANGE_DAYS,SLOW_RECORD_RANGE_HOURS} from '@/utils/recordTimeRange';
import { useLayers, layerMenuRows } from '@/shell/useLayers';
import { entryOf, layerPath } from '@/utils/layerRoute';
import { httpTraceMenuRows } from './navigation';
import TraceListPanel from '@/render/widgets/TraceListPanel.vue';
import { useI18n } from 'vue-i18n';
const TraceDistribution=defineAsyncComponent(()=>import('@/render/widgets/TraceDistribution.vue'));
const SpanDetailModal=defineAsyncComponent(()=>import('@/render/widgets/SpanDetailModal.vue'));
const EntryTimeline=defineAsyncComponent(()=>import('./EntryTimeline.vue'));
const EntryMetrics=defineAsyncComponent(()=>import('./EntryMetrics.vue'));
const EntryEvents=defineAsyncComponent(()=>import('./EntryEvents.vue'));
const EntryAnalysis=defineAsyncComponent(()=>import('./EntryAnalysis.vue'));
const InstanceComparison=defineAsyncComponent(()=>import('./InstanceComparison.vue'));
const CohortComparison=defineAsyncComponent(()=>import('./CohortComparison.vue'));
import {childMatch,childFilterActive,emptyChildFilter,linkedCalls} from './cohorts';

import { sameRoute,instanceSamples } from './analysis';
import { metricContextQuery } from './metrics';
import { parseShare, shareParams, type SharedEntry } from './share';
import { buildServiceColors } from '@/render/widgets/traceDetailShared';
import { coverage, filterEntries, spanKey, type Entry, type Filters } from './entry';
import { readPage,readEntryPage,createEntryPaging,entryContextQuery,PAGE_SIZE, type Query, type Sample } from './query';
const { layers } = useLayers();
const {t}=useI18n({useScope:'global'});
const auth=useAuthStore();
const currentRoute=useRoute(),router=useRouter();
const shared=shallowRef<SharedEntry|null>(parseShare({...currentRoute.query,service:currentRoute.query.httpService??currentRoute.query.service}));
const shareNotice=ref('');
const showIdentity=ref(false);
const metricTarget=shallowRef<NativeSpan|null>(null);
const page=ref(1);
let paging=createEntryPaging();
const scanProgress=ref('');
const pageBrushKeys=ref<string[]>([]);

const layer=useLayerEntryKey();
const {selectedId,setSelected}=useSelectedService();
const serviceId=computed(()=>selectedId.value??'');
const currentLayer=computed(()=>layers.value.find(l=>l.key===layer.value));
const supported=computed(()=>!!currentLayer.value&&httpTraceMenuRows(currentLayer.value,layerMenuRows(currentLayer.value),auth.hasVerbOnLayer('traces:read',layer.value)).some(r=>r.path==='http-traces'));
const rosterKey=computed(()=>supported.value?layer.value:'');
const {services,isLoading:rosterLoading,error:rosterError}=useLayerServices(rosterKey,{rideTicker:false});
const serviceReady=computed(()=>supported.value&&services.value.some(s=>s.id===serviceId.value&&!!s.name));
const advanced=ref(true),railOpen=ref(true);
type DetailTab='timeline'|'analysis'|'metrics'|'instances'|'events';
const detailTab=ref<DetailTab>('timeline');
const allTabs:{key:DetailTab;label:string}[]=[{key:'timeline',label:'Trace'},{key:'analysis',label:'调用分析'},{key:'metrics',label:'指标'},{key:'instances',label:'实例对比'},{key:'events',label:'事件'}];
const timeChoice=ref(30),customStart=ref<string|null>(null),customEnd=ref<string|null>(null);
const timePresets=[{minutes:5,label:'Last 5 min'},{minutes:15,label:'Last 15 min'},{minutes:30,label:'Last 30 min'},{minutes:60,label:'Last 1 hour'},{minutes:180,label:'Last 3 hours'},{minutes:360,label:'Last 6 hours'},{minutes:720,label:'Last 12 hours'},{minutes:1440,label:'Last 24 hours'}];
const isCustomRange=computed(()=>timeChoice.value===-1);
const localDateTime=(ms:number)=>{
  const d=new Date(ms),pad=(n:number)=>String(n).padStart(2,'0');
  return d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate())+'T'+pad(d.getHours())+':'+pad(d.getMinutes());
};
watch(isCustomRange,custom=>{
  if(custom&&(!customStart.value||!customEnd.value)){
    const end=Date.now();customStart.value=localDateTime(end-30*60000);customEnd.value=localDateTime(end);
  }
});
function leaveCustomRange(){customStart.value=null;customEnd.value=null;timeChoice.value=traceId.value.trim()?NO_TIME_RANGE:30;}
const timeKey=computed(()=>JSON.stringify([timeChoice.value,isCustomRange.value?customStart.value:null,isCustomRange.value?customEnd.value:null]));
// Preserve an unchanged shared absolute window down to milliseconds.
const sharedBounds=shallowRef<{key:string;startMs:number;endMs:number}|null>(null);
const customRange=computed(()=>sharedBounds.value?.key===timeKey.value
  ? {startMs:sharedBounds.value.startMs,endMs:sharedBounds.value.endMs}
  : resolveRecordRange(customStart.value,customEnd.value));
const rangeError=computed(()=>isCustomRange.value&&typeof customRange.value==='string'?customRange.value:'');
const spanMs=computed(()=>isCustomRange.value?(typeof customRange.value==='string'?null:customRange.value.endMs-customRange.value.startMs):timeChoice.value*60000);
const rangeWarning=computed(()=>recordRangeWarning(spanMs.value));
// Suggestions are recent catalogue lookups, not historical Trace queries.
// Keep their existing bounded lookback for long/custom trace searches.
const minutes=computed(()=>Math.min(60,Math.max(1,Math.ceil(((spanMs.value||30*60000))/60000))));
const candidateOrder=ref<'BY_START_TIME'|'BY_DURATION'>('BY_START_TIME');
const traceId=ref('');
const noTimeRange=computed(()=>timeChoice.value===NO_TIME_RANGE&&!!traceId.value.trim());
let previousTime:{choice:number;start:string|null;end:string|null;bounds:typeof sharedBounds.value}|null=null;
watch(()=>traceId.value.trim(),(id,old)=>{
  if(id&&!old){
    previousTime={choice:timeChoice.value,start:customStart.value,end:customEnd.value,bounds:sharedBounds.value};
    timeChoice.value=NO_TIME_RANGE;
  }else if(!id&&old){
    timeChoice.value=previousTime?.choice??30;
    customStart.value=previousTime?.start??null;customEnd.value=previousTime?.end??null;
    sharedBounds.value=previousTime?.bounds??null;previousTime=null;
  }
},{flush:'sync'});
const method=ref('');
const route=ref('');
const instance=ref('');
const state=ref<'ALL'|'ERROR'|'SUCCESS'>('ALL');
const minimum=ref<number|string|null>(null);
const maximum=ref<number|string|null>(null);
const tagInput=ref('');
const tagParts=computed(()=>{
  const raw=tagInput.value,eq=raw.indexOf('=');
  return {key:(eq<0?raw:raw.slice(0,eq)).trim(),value:eq<0?'':raw.slice(eq+1),complete:!raw.trim()||(eq>0&&!!raw.slice(0,eq).trim())};
});
// Directory lookups are lazy and service-scoped. Keep typed values even
// when the catalogue cannot resolve them; suggestions never narrow a query.
const instanceOpened=ref(false),endpointOpened=ref(false),endpointFocused=ref(false);
const endpointQuery=ref(''),endpointLimit=ref(50);
const directoryService=computed(()=>serviceReady.value?services.value.find(s=>s.id===serviceId.value)??null:null);
const {instances:directoryInstances}=useLayerInstances(layer,computed(()=>instanceOpened.value?directoryService.value:null),minutes);
const {endpoints:directoryEndpoints}=useLayerEndpoints(layer,computed(()=>endpointOpened.value?directoryService.value:null),endpointQuery,endpointLimit);
function openEndpoints(){
  endpointFocused.value=true;endpointQuery.value=route.value.trim();endpointOpened.value=true;
}
watch(route,(value,_old,onCleanup)=>{
  if(!endpointFocused.value)return;
  const timer=setTimeout(()=>{if(endpointFocused.value)endpointQuery.value=value.trim();},300);
  onCleanup(()=>clearTimeout(timer));
});
watch([layer,serviceId,supported],()=>{
  instanceOpened.value=false;endpointOpened.value=false;endpointFocused.value=false;endpointQuery.value='';
},{flush:'sync'});
const httpEndpointPattern=/^(GET|HEAD|POST|PUT|PATCH|DELETE|OPTIONS|CONNECT|TRACE):(.+)$/i;
const choices=(values:string[])=>[...new Set(values.filter(Boolean))].sort((a,b)=>a.localeCompare(b)).slice(0,100);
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
const applied=shallowRef<Filters>({});
const appliedChild=shallowRef(emptyChildFilter());
const pendingLink=shallowRef<SharedEntry|null>(null);
const appliedTimeKey=ref('');
let generation=0, selectionGeneration=0;
let queryController:AbortController|null=null,comparisonController:AbortController|null=null;
function invalidateQuery(){generation++;queryController?.abort();queryController=null;}
function invalidateComparison(){selectionGeneration++;comparisonController?.abort();comparisonController=null;}
function reset() {
  invalidateQuery();invalidateComparison();pageBrushKeys.value=[];paging=createEntryPaging();scanProgress.value='';
  sample.value=null; scatter.value=null; selected.value=null; detail.value=null; metricTarget.value=null; page.value=1;
  query.value=null; pendingLink.value=null; error.value=''; scatterError.value='';  busy.value=false; scatterBusy.value=false;
}
watch([layer,serviceId],reset,{flush:'sync'});
// A share link restores conditions, but never queries until Run query.
let restoredShare=false;
watch([services,layer],()=>{
  const link=shared.value;
  if(restoredShare||!link||link.layer!==layer.value||!services.value.some(s=>s.id===link.serviceId))return;
  restoredShare=true;advanced.value=true;
  if(serviceId.value!==link.serviceId)setSelected(link.serviceId);
  traceId.value=link.traceId;method.value=link.filters.method??'';state.value=link.filters.state??'ALL';
  minimum.value=link.filters.minMs??null;maximum.value=link.filters.maxMs??null;
  timeChoice.value=-1;customStart.value=localDateTime(link.startMs);customEnd.value=localDateTime(link.endMs);
  sharedBounds.value={key:timeKey.value,startMs:link.startMs,endMs:link.endMs};
},{immediate:true});
watch(detailTab,tab=>{if(tab!=='instances'&&tab!=='analysis'&&scatterBusy.value){invalidateComparison();scatterBusy.value=false;}});
watch(supported,ok=>{if(!ok)reset();},{flush:'sync'});
onBeforeUnmount(()=>{invalidateQuery();invalidateComparison();});
const filters=computed<Filters>(()=>({
  method:method.value,route:route.value.trim(),instance:instance.value.trim(),state:state.value,
  minMs:minimum.value===null||minimum.value===''?undefined:Number(minimum.value),
  maxMs:maximum.value===null||maximum.value===''?undefined:Number(maximum.value),
  tagKey:tagParts.value.key,tagValue:tagParts.value.value,
}));
const rows=computed(()=>sample.value?.rows??[]);
const endpointChoices=computed(()=>choices([
  ...directoryEndpoints.value.flatMap(e=>{
    const match=httpEndpointPattern.exec(e.name);
    return match?(!method.value||match[1]!.toUpperCase()===method.value?[match[2]!]:[]):e.name.startsWith('/')?[e.name]:[];
  }),
  ...rows.value.filter(e=>!method.value||e.method===method.value).map(e=>e.route),
]));
const instanceChoices=computed(()=>choices([...directoryInstances.value.map(i=>i.name),...rows.value.map(e=>e.span.serviceInstanceName)]));
// Bounded suggestions from the current page, not a new trace search.
const observedChildChoices=computed(()=>{
  const components=new Set<string>(),services=new Set<string>(),visited=new Set<string>();
  for(const e of rows.value){
    const key=JSON.stringify([e.span.traceId,e.span.serviceCode]);
    if(visited.has(key))continue;
    visited.add(key);
    const spans=sample.value?.traces.get(e.span.traceId);
    if(!spans)continue;
    for(const s of spans){
      if(s.component)components.add(s.component);
      if(s.serviceCode&&s.serviceCode!==e.span.serviceCode)services.add(s.serviceCode);
    }
  }
  return {components:choices([...components]),services:choices([...services])};
});
const downstreamChoices=computed(()=>choices([...observedChildChoices.value.services,...services.value.filter(s=>s.id!==serviceId.value).map(s=>s.name)]));
const pageRows=computed(()=>pageBrushKeys.value.length?rows.value.filter(e=>pageBrushKeys.value.includes(e.key)):rows.value);
const canNext=computed(()=>!!sample.value?.hasNext&&!busy.value);
const dirty=computed(()=>!!query.value&&(JSON.stringify(filters.value)!==JSON.stringify(applied.value)||JSON.stringify(child.value)!==JSON.stringify(appliedChild.value)||
  candidateOrder.value!==query.value.order||traceId.value.trim()!==(query.value.traceId??'')||timeKey.value!==appliedTimeKey.value));
const validFilters=computed(()=>{
  const f=filters.value;
  return !rangeError.value&&(!noTimeRange.value||/^[^\s*?]+$/.test(traceId.value.trim()))&&(f.minMs===undefined||Number.isFinite(f.minMs)&&f.minMs>=0)&&(f.maxMs===undefined||Number.isFinite(f.maxMs)&&f.maxMs>=0)&&
    (f.minMs===undefined||f.maxMs===undefined||f.minMs<=f.maxMs)&&tagParts.value.complete&&(!f.tagValue||!!f.tagKey)&&
    (child.value.minMs===null||Number.isFinite(child.value.minMs)&&child.value.minMs>=0);
});
async function fetchPage(q:Query,n:number,link?:SharedEntry){
  if(busy.value||!serviceReady.value)return;
  error.value='';const token=++generation;queryController=new AbortController();const signal=queryController.signal;
  busy.value=true;scanProgress.value='';
  const session=paging;
  const entryFilters={...applied.value},childFilters={...appliedChild.value};
  try{
    const result=await readEntryPage(q,n,session,(e,spans)=>
      filterEntries([e],entryFilters).length>0&&(!childFilterActive(childFilters)||childMatch(linkedCalls(spans,e).calls,e,childFilters).length>0),
      ()=>token===generation,s=>{
        scanProgress.value='已扫描 '+(s.nextCandidatePage-1)+' 个 OAP 页 · 已匹配 '+s.rows.length+' 条 HTTP 请求 · 本页 '+Math.max(0,Math.min(PAGE_SIZE,s.rows.length-(n-1)*PAGE_SIZE))+'/'+PAGE_SIZE;
      },signal);
    if(token!==generation)return;
    query.value=q;
    // The candidate feed may have more non-HTTP data but no next HTTP page.
    // Keep the previous page instead of navigating into an empty page.
    if(n>1&&!result.rows.length&&!result.hasNext&&sample.value){
      sample.value={...sample.value,hasNext:false,candidates:result.candidates,failed:result.failed};
      if(link){pendingLink.value=null;error.value='分享的入口未返回（可能过期、未采集或无权限）。';}
      return;
    }
    const hadDetail=!!selected.value;
    closeDetail();pageBrushKeys.value=[];sample.value=result;page.value=n;
    if(hadDetail&&!link&&result.rows.length)pick(result.rows[0]!,true);
    if(link){
      const entry=result.rows.find(e=>e.span.traceId===link.traceId&&e.span.segmentId===link.segmentId&&e.span.spanId===link.spanId);
      if(entry){pendingLink.value=null;pick(entry,true);}
      else if(!result.hasNext){pendingLink.value=null;error.value='分享的入口未返回（可能过期、未采集或无权限）。';}
      else error.value='本页未找到分享入口，可继续下一页。';
    }
  }catch(e){if(token===generation)error.value=String(e);}
  finally{if(token===generation){queryController=null;busy.value=false;scanProgress.value='';}}
}
async function run(link?:SharedEntry,endpointName?:string){
  if(!serviceReady.value||busy.value||!validFilters.value)return;
  const picked=services.value.find(s=>s.id===serviceId.value);
  if(!picked||!supported.value)return;
  const custom=isCustomRange.value?customRange.value:null;
  if(typeof custom==='string')return;
  const unrestricted=noTimeRange.value&&!link;
  const endMs=unrestricted?0:link?.endMs??custom?.endMs??Date.now();
  const startMs=unrestricted?0:link?.startMs??custom?.startMs??endMs-timeChoice.value*60000;
  reset();shared.value=null;shareNotice.value='';
  applied.value={...filters.value};appliedChild.value={...child.value,component:child.value.component.trim(),service:child.value.service.trim()};appliedTimeKey.value=timeKey.value;pendingLink.value=link??null;
  const q:Query={layer:layer.value,serviceId:picked.id,service:picked.name,startMs,endMs,traceId:traceId.value.trim(),order:candidateOrder.value,...(unrestricted?{noTimeRange:true}:{})};
  const exactName=endpointName||(!q.traceId&&applied.value.method&&applied.value.route?applied.value.method+':'+applied.value.route:'');
  if(exactName&&!q.traceId){
    const token=++generation;queryController=new AbortController();const signal=queryController.signal;busy.value=true;
    try{
      const res=await bffClient.layer.endpoints(q.layer,picked,exactName,20,signal);
      if(token!==generation)return;
      const exact=res.reachable?res.endpoints.filter(e=>e.name===exactName):[];
      if(exact.length===1)q.endpointId=exact[0]!.id;
    }catch{/* Unresolved directory: retain service-scoped query. */}
    finally{if(token===generation){queryController=null;busy.value=false;}}
    if(token!==generation)return;
  }
  await fetchPage(q,1,link);
}
function querySameEndpoint(){
  const row=selected.value,q=detailQuery.value;
  if(!row?.method||!row.route||!q||busy.value)return;
  traceId.value='';method.value=row.method;route.value=row.route;instance.value='';
  state.value='ALL';minimum.value=null;maximum.value=null;tagInput.value='';child.value=emptyChildFilter();
  candidateOrder.value='BY_START_TIME';
  timeChoice.value=-1;customStart.value=localDateTime(q.startMs);customEnd.value=localDateTime(q.endMs);
  sharedBounds.value={key:timeKey.value,startMs:q.startMs,endMs:q.endMs};
  void run(undefined,row.span.endpointName);
}
function movePage(n:number){
  if(!query.value||busy.value||n<1||n===page.value||(n>page.value&&!canNext.value))return;
  void fetchPage(query.value,n,pendingLink.value??undefined);
}
const detailQuery=computed(()=>query.value&&selected.value?entryContextQuery(query.value,selected.value):null);
const metricQuery=computed(()=>query.value&&selected.value?metricContextQuery(query.value,selected.value.span):null);
const selectedSpans=computed(()=>{
  if(!selected.value)return [];
  const id=selected.value.span.traceId;
  return sample.value?.traces.get(id)??[];
});
const metrics=computed(()=>selected.value?coverage(selectedSpans.value,selected.value):null);
const cachedRows=computed(()=>sample.value?[...paging.rows]:[]);
const availableTraces=computed(()=>new Map([...(scatter.value?.traces??new Map<string,NativeSpan[]>()),...(sample.value?paging.traces:new Map<string,NativeSpan[]>())]));
const analysisCandidates=computed(()=>[...cachedRows.value,...(scatter.value?.rows??[])]);
const independentComparison=computed(()=>selected.value?(scatter.value?.rows??[]).filter(e=>sameRoute(selected.value!,e)&&(!applied.value.instance||e.span.serviceInstanceName===applied.value.instance)):[]);
const instanceRows=computed(()=>selected.value?instanceSamples(scatter.value?independentComparison.value:cachedRows.value.filter(e=>sameRoute(selected.value!,e))):[]);
const cohortRows=computed(()=>rows.value.length&&rows.value.every(e=>sameRoute(rows.value[0]!,e))?rows.value:[]);
const canCompareMetrics=computed(()=>auth.hasVerbOnLayer('metrics:read',layer.value)&&!!metricTarget.value?.serviceInstanceName&&services.value.filter(s=>s.name===metricTarget.value?.serviceCode&&s.normal===true).length===1);
const colors=computed(()=>buildServiceColors(detail.value?availableTraces.value.get(detail.value.traceId)??selectedSpans.value:selectedSpans.value));
function pick(row:Entry,internal=false){
  if(!query.value||(busy.value&&!internal))return;
  invalidateComparison();detailTab.value='timeline';
  selected.value=row; detail.value=null; metricTarget.value=row.span; scatter.value=null; scatterError.value='';  scatterBusy.value=false;
}
function closeDetail(){invalidateComparison();selected.value=null;detail.value=null;metricTarget.value=null;scatter.value=null;scatterBusy.value=false;}
async function loadScatter(){
  const q=detailQuery.value,row=selected.value;
  if(!q||!row||!['instances','analysis'].includes(detailTab.value)||scatterBusy.value)return;
  scatterError.value='';
  const token=++selectionGeneration;
  if(!row.method||!row.route){scatterError.value='Method or route is unknown; comparison unavailable.';return;}
  comparisonController=new AbortController();const signal=comparisonController.signal;scatterBusy.value=true;
  try{
    // Resolve the exact endpoint through the official scoped roster. This
    // narrows candidates only; HTTP method and entry identity still match locally.
    let endpointId:string|undefined;
    const service=services.value.find(s=>s.id===q.serviceId);
    if(service){
      try{
        const res=await bffClient.layer.endpoints(q.layer,service,row.span.endpointName,20,signal);
        const exact=res.reachable?res.endpoints.filter(e=>e.name===row.span.endpointName):[];
        if(exact.length===1)endpointId=exact[0]!.id;
      }catch{/* Fall back to scoped service candidates; still match the exact route locally. */}
    }
    if(token!==selectionGeneration)return;
    const result=await readPage({...q,traceId:undefined,endpointId,order:'BY_START_TIME'},1,()=>token===selectionGeneration,undefined,signal);
    if(token===selectionGeneration)scatter.value=result;
  }catch(e){if(token===selectionGeneration)scatterError.value=String(e);}
  finally{if(token===selectionGeneration){comparisonController=null;scatterBusy.value=false;}}
}
function openSpan(s:NativeSpan){detail.value=s;if(s.type?.toUpperCase()==='ENTRY')metricTarget.value=s;}
watch(()=>selected.value?.key,()=>{showIdentity.value=false;shareNotice.value='';});
async function copyTraceId(){
  if(!selected.value)return;
  try{shareNotice.value=await copyText(selected.value.span.traceId)?'已复制 Trace ID':'复制失败';}
  catch{shareNotice.value='复制失败';}
}
async function share(){
  if(!query.value||!selected.value)return;
  if(!currentLayer.value)return;
  const params=shareParams(entryContextQuery(query.value,selected.value),selected.value,applied.value);
  const href=router.resolve({path:layerPath(entryOf(currentLayer.value),'http-traces'),query:{...params,httpService:params.service}}).href;
  try{shareNotice.value=await copyText(new URL(href,window.location.origin).toString())?'已复制入口链接（不含 Tag、路径及实例名）':'复制失败';}
  catch{shareNotice.value='复制失败';}
}
const selectedMatches=computed(()=>selected.value&&childFilterActive(appliedChild.value)?childMatch(linkedCalls(selectedSpans.value,selected.value).calls,selected.value,appliedChild.value):[]);
function childMinimum(event:Event){const value=(event.target as HTMLInputElement).value;child.value.minMs=value===''?null:Math.max(0,Number(value));}
function runConfirmed(){const link=shared.value;void run(link&&link.layer===layer.value&&link.serviceId===serviceId.value&&link.traceId===traceId.value&&sharedBounds.value?.key===timeKey.value?link:undefined);}
function listRow(e:Entry):TraceListRow{return {key:e.key,endpointNames:[e.span.endpointName],duration:e.duration,start:String(e.span.startTime),isError:e.span.isError===true,errorUnknown:typeof e.span.isError!=='boolean',traceIds:[e.span.traceId]};}
const listRows=computed(()=>pageRows.value.map(listRow));
const pagePoints=computed(()=>rows.value.map(listRow));
function brushPage(keys:string[]){
  const valid=new Set(rows.value.map(e=>e.key));
  pageBrushKeys.value=[...new Set(keys.filter(k=>valid.has(k)))];
  if(selected.value&&pageBrushKeys.value.length&&!pageBrushKeys.value.includes(selected.value.key))closeDetail();
}
function pickPagePoint(row:TraceListRow){
  pageBrushKeys.value=[];pickList(row);
}
const tabs=computed(()=>allTabs.filter(tab=>{
  if(tab.key==='metrics')return auth.hasVerbOnLayer('metrics:read',layer.value)&&!!metricTarget.value&&services.value.filter(s=>s.name===metricTarget.value?.serviceCode&&s.normal===true).length===1;
  if(tab.key==='instances')return !!selected.value;
  if(tab.key==='events')return auth.hasVerb('events:read')&&!!metricTarget.value&&services.value.filter(s=>s.name===metricTarget.value?.serviceCode).length===1;
  return true;
}));
watch(tabs,next=>{if(!next.some(t=>t.key===detailTab.value))detailTab.value='timeline';});
const maxDuration=computed(()=>Math.max(1,...rows.value.map(e=>e.duration)));
function pickList(row:TraceListRow){if(busy.value)return;const e=rows.value.find(x=>x.key===row.key);if(e)pick(e);}

const clock=(ms:number)=>new Date(ms).toLocaleString();
</script>
<template>
  <section v-if="supported" class="http-page">
    <div class="tr-top-strip">
    <header class="tr-toolbar sw-card">
      <div class="tr-toolbar-head">
        <span class="kicker">HTTP 慢请求</span>
        
        <span v-if="busy" class="hint" role="status">{{scanProgress||t('refreshing…')}}</span>
        <button class="sw-btn small ghost" type="button" data-testid="toggle-advanced" :aria-expanded="advanced" aria-controls="http-advanced-conditions" @click="advanced=!advanced">{{advanced?'收起条件':'更多条件'}}</button>
        
        <button class="sw-btn primary tr-run-btn" type="button" :disabled="!serviceReady||busy||!validFilters" @click="runConfirmed">{{t('Run query')}}</button>
        <button v-if="busy" class="sw-btn small ghost" type="button" data-testid="cancel-query" @click="reset">取消</button>
      </div>
      <div class="tr-conditions">
        <div class="cf" :class="{'cf-wide':isCustomRange}">
          <span>{{t('Time range')}}</span>
          <div v-if="isCustomRange" class="cf-range">
            <DateTimeField v-model="customStart" class="cf-range-num" data-testid="custom-start" :aria-label="t('From')" />
            <span class="cf-range-sep">–</span>
            <DateTimeField v-model="customEnd" class="cf-range-num" data-testid="custom-end" :aria-label="t('To')" />
            <button class="sw-btn small ghost" type="button" data-testid="leave-custom" :title="t('Back to presets')" @click="leaveCustomRange">×</button>
          </div>
          <select v-else v-model.number="timeChoice" class="cf-input" data-testid="time-range" :aria-label="t('Time range')">
            <option v-if="traceId.trim()" :value="NO_TIME_RANGE">{{t('No time range')}}</option>
            <option v-for="p in timePresets" :key="p.minutes" :value="p.minutes">{{t(p.label)}}</option>
            <option :value="-1">{{t('Custom…')}}</option>
          </select>
          <span v-if="rangeError" class="cf-note cf-note--err" data-testid="range-error">{{t(rangeError,{d:MAX_RECORD_RANGE_DAYS})}}</span>
          <span v-else-if="rangeWarning" class="cf-note">{{t(rangeWarning,{h:SLOW_RECORD_RANGE_HOURS})}}</span>
          <span v-else-if="noTimeRange" class="cf-note">按 Trace ID 查询，不发送时间范围；冷数据可能需要指定时间。</span>
        </div>
        <label class="cf"><span>HTTP Method</span><select v-model="method" data-testid="http-method" class="cf-input"><option value="">{{t('All')}}</option><option v-for="m in ['GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS','CONNECT','TRACE']" :key="m">{{m}}</option></select></label>
        <label class="cf cf-wide"><span>{{t('Endpoint')}}（精确）</span><TagInput kind="plain" v-model="route" test-id="endpoint-input" :options="endpointChoices" :placeholder="t('All')" description="输入精确路径，或从当前服务的 HTTP 接口建议中选择" @focus="openEndpoints" @blur="endpointFocused=false" /></label>
        <label class="cf"><span>{{t('Status')}}</span><select v-model="state" class="cf-input"><option value="ALL">{{t('All')}}</option><option value="SUCCESS">{{t('Success')}}</option><option value="ERROR">{{t('Error')}}</option></select></label>
        <label class="cf"><span>{{t('Duration range (ms)')}}</span><div class="cf-range"><input v-model.number="minimum" class="cf-input" type="number" min="0" :placeholder="t('min')" /><span>–</span><input v-model.number="maximum" class="cf-input" type="number" min="0" :placeholder="t('max')" /></div></label>
        
        <label class="cf"><span>{{t('Order')}}</span><select v-model="candidateOrder" class="cf-input"><option value="BY_START_TIME">{{t('Newest')}}</option><option value="BY_DURATION">{{t('Slowest')}}</option></select></label>
      </div>
      <div v-if="advanced" id="http-advanced-conditions" class="tr-conditions extra">
        <label class="cf cf-wide"><span>Trace ID</span><input v-model.trim="traceId" data-testid="trace-id" class="cf-input mono" /></label>
        <label class="cf"><span>{{t('Instance')}}（精确）</span><TagInput kind="plain" v-model="instance" test-id="instance-input" :options="instanceChoices" :placeholder="t('All')" @focus="instanceOpened=true" /></label>
        <label class="cf"><span>Tag key / value</span><TagInput :key="layer+':'+serviceId+':'+minutes" v-model="tagInput" kind="trace" test-id="tag-input" :window-minutes="minutes" :disabled="!serviceReady" placeholder="key=value" title="复用官方 Trace 标签建议；实际匹配当前 HTTP 入口的一个标签" /></label>
        <label class="cf"><span>子调用组件</span><TagInput kind="plain" v-model="child.component" test-id="child-component-input" :options="observedChildChoices.components" description="手动输入或选择当前页已观测组件" /></label>
        <label class="cf"><span>下游服务</span><TagInput kind="plain" v-model="child.service" test-id="child-service-input" :options="downstreamChoices" description="手动输入或选择已加载服务目录及当前页已观测服务" /></label>
        <label class="cf"><span>子调用最小耗时 ms</span><input type="number" min="0" :value="child.minMs??''" class="cf-input" @input="childMinimum" /></label>
        <div class="cf"><label title="当前入口已确认关联的任意子孙 Span 标记 isError=true；包括响应后的异步任务"><input type="checkbox" v-model="child.error" /> 子调用错误</label><label title="HTTP Entry 标记 isError=false，且存在满足其他子条件的错误子孙 Span"><input type="checkbox" v-model="child.entrySuccess" /> 入口成功且内部错误</label><button class="sw-btn small ghost" type="button" @click="child=emptyChildFilter()">清除子条件</button></div>
      </div>
      <div v-if="shared" class="hint">分享入口：确认服务及条件后运行查询，使用链接的绝对时间窗。</div>
      <div v-if="!validFilters&&!rangeError" class="banner err">请输入合法耗时范围及完整 Tag 条件。</div><div v-else-if="dirty" class="hint">条件已修改，点击运行查询生效；翻页仍使用上次确认的条件。</div>
    </header>
    <section class="sw-card page-scatter" data-testid="http-page-scatter" aria-label="当前页 HTTP 响应耗时分布">
      <header class="page-scatter-head">
        <span class="kicker" :title="'当前页 '+rows.length+' 条 HTTP 请求；点击查看详情，框选筛选本页'">{{pageBrushKeys.length?'已选 '+pageBrushKeys.length+' 条':t('Distribution')}}</span>
        <span class="scatter-legend"><span><i class="lg ok"/>{{t('ok')}}</span><span><i class="lg err"/>{{t('err')}}</span></span>
        <button v-if="pageBrushKeys.length" class="sw-btn small ghost scatter-reset" type="button" title="清除当前页框选" @click="pageBrushKeys=[]">{{t('Reset')}}</button>
      </header>
      <TraceDistribution :rows="pagePoints" :max-duration="maxDuration" :selected-key="selected?.key??null" :highlight-keys="pageBrushKeys" @select="pickPagePoint" @brush="brushPage" />
    </section>
    </div>
    <details v-if="pageBrushKeys.length&&cohortRows.length" class="sw-card cohort-card"><summary>框选样本差异 · 当前页同接口 {{cohortRows.length}} 条</summary><CohortComparison :rows="cohortRows" :keys="pageBrushKeys" :traces="availableTraces" /></details>
    <div v-if="servicesError||error" class="banner err" role="alert">{{servicesError||error}}</div>
    <div v-if="sample&&query" class="tr-api-banner">{{query.noTimeRange?'Trace ID · '+t('No time range'):clock(query.startMs)+' – '+clock(query.endMs)}} · 第 {{page}} 页 · 本页 HTTP 请求 {{rows.length}} 条 · {{sample.hasNext?'可继续查找下一页':'没有下一页'}}<span v-if="sample.failed"> · 累计详情读取失败 {{sample.failed}} 条</span>。按 OAP 候选顺序扫描、每页最多 {{PAGE_SIZE}} 个匹配入口，页内按入口排序；总数未知。</div>
    <article v-if="!selected" class="sw-card tr-list-card">
      <header class="tr-list-head"><h4>HTTP 请求</h4><span v-if="sample" class="hint">{{pageRows.length}} 条</span></header>
      <div v-if="!serviceReady" class="tr-empty">{{rosterLoading?t('Resolving service…'):t('Pick a service to run this query.')}}</div>
      <div v-else-if="busy" class="tr-empty">{{t('Reading data…')}}</div>
      <div v-else-if="!sample" class="tr-empty">{{t('Pick your conditions, then click Run query.')}}</div>
      <div v-else-if="!rows.length" class="tr-empty">查询范围内未找到匹配的 HTTP 请求，请调整条件。</div>
      <div v-else class="table-wrap">
        <table><thead><tr><th>Method / {{t('Endpoint')}}</th><th>{{t('Status')}}</th><th>{{t('Duration range (ms)')}}</th><th>{{t('Instance')}}</th><th>Start</th><th>Trace ID</th></tr></thead>
        <tbody><tr v-for="row in pageRows" :key="row.key" @click="pick(row)">
          <td><button class="link mono" type="button" @click.stop="pick(row)">{{row.method||'—'}} {{row.route||'—'}}</button></td>
          <td><span :class="row.span.isError===true?'status-err':row.span.isError===false?'status-ok':'hint'">{{row.span.isError===true?'ERR':row.span.isError===false?'OK':'—'}}</span></td>
          <td class="mono">{{row.duration}} ms<div class="duration-track"><i :style="{width:100*row.duration/maxDuration+'%'}" /></div></td>
          <td>{{row.span.serviceInstanceName}}</td><td class="mono">{{clock(row.span.startTime)}}</td><td class="mono">{{row.span.traceId}}</td>
        </tr></tbody></table>
      </div>
      <footer v-if="sample" class="pagination"><button class="sw-btn small ghost" type="button" :disabled="page===1||busy" data-testid="prev-page" @click="movePage(page-1)">上一页</button><span class="hint">第 {{page}} 页</span><button class="sw-btn small ghost" type="button" :disabled="!canNext" data-testid="next-page" @click="movePage(page+1)">下一页</button></footer>
    </article>
    <section v-else class="tr-detail-split" :class="{'rail-collapsed':!railOpen}">
      <aside class="rail">
        <TraceListPanel foldable :rail-open="railOpen" :rows="listRows" :selected-key="selected.key" :max-duration="maxDuration" title="HTTP 请求" :count-hint="pageRows.length" @select="pickList" @toggle-rail="railOpen=!railOpen" />
        <footer v-if="railOpen" class="pagination rail-pagination"><button class="sw-btn small ghost" type="button" :disabled="page===1||busy" data-testid="prev-page" @click="movePage(page-1)">上一页</button><span class="hint">第 {{page}} 页</span><button class="sw-btn small ghost" type="button" :disabled="!canNext" data-testid="next-page" @click="movePage(page+1)">下一页</button></footer>
      </aside>
      <article class="sw-card detail">
        <header class="detail-meta identity-bar">
          <span class="hint">Trace</span><span class="identity-id mono" :title="selected.span.traceId">{{selected.span.traceId}}</span>
          <button class="sw-btn small ghost" type="button" @click="copyTraceId">复制 ID</button>
          <button class="sw-btn small ghost" type="button" @click="share">复制链接</button>
          <button class="sw-btn small ghost" type="button" :aria-expanded="showIdentity" @click="showIdentity=!showIdentity">{{showIdentity?'收起详情':'标识详情'}}</button>
          <button v-if="selected.method&&selected.route" class="sw-btn small ghost" type="button" data-testid="query-same-endpoint" :disabled="busy" title="保留当前查询时间窗，清除其他筛选，查询当前 Method / Endpoint" @click="querySameEndpoint">查询同接口</button>
          <span v-if="shareNotice" class="hint identity-notice" role="status">{{shareNotice}}</span>
          <button class="sw-btn small ghost identity-close" type="button" @click="closeDetail">{{t('Close')}}</button>
        </header>
        <dl v-if="showIdentity" class="identity-details mono">
          <dt>Trace ID</dt><dd>{{selected.span.traceId}}</dd>
          <dt>Segment ID</dt><dd>{{selected.span.segmentId}}</dd>
          <dt>Span ID</dt><dd>{{selected.span.spanId}}</dd>
          <dt>实例</dt><dd>{{selected.span.serviceInstanceName||'—'}}</dd>
          <dt>响应区间</dt><dd>{{clock(selected.span.startTime)}} – {{clock(selected.span.endTime)}}</dd>
        </dl>
        <nav class="detail-tabs" role="tablist"><button v-for="tab in tabs" :key="tab.key" type="button" role="tab" :data-testid="'tab-'+tab.key" :aria-selected="detailTab===tab.key" :class="{on:detailTab===tab.key}" @click="detailTab=tab.key">{{tab.label}}</button></nav>
        <div class="detail-body">
          <template v-if="detailTab==='timeline'">
            <EntryTimeline :spans="selectedSpans" :entry="selected" :match-keys="selectedMatches.map(spanKey)" @select="openSpan" />
            <div v-if="selectedMatches.length" class="hint">命中子调用 {{selectedMatches.length}} 个 <div v-for="s in selectedMatches" :key="spanKey(s)"><button class="link" type="button" @click="openSpan(s)">{{s.component}} · {{s.serviceCode}} · {{s.endpointName}}</button></div></div>
          </template>
          <template v-else-if="detailTab==='analysis'&&detailQuery">
            <p v-if="query?.noTimeRange" class="hint">对照时间窗：HTTP 入口前后各 15 分钟。</p>
            <details v-if="metrics" class="coverage-detail"><summary>链路时间覆盖 · {{metrics.covered}} ms / {{selected.duration}} ms</summary><p class="hint">同 Segment 覆盖 {{metrics.covered}} ms · 未覆盖 {{metrics.uncovered}} ms · 不确定引用 {{metrics.uncertain}} · 排除 {{metrics.excluded}}。未覆盖不等于 CPU、锁或 GC。</p></details>
            <EntryAnalysis :entry="selected" :spans="selectedSpans" :candidates="analysisCandidates" :comparison="independentComparison" :traces="availableTraces" :start-ms="detailQuery.startMs" :end-ms="detailQuery.endMs" :instance="applied.instance||''" :loading="scatterBusy" :loaded="!!scatter" :load-error="scatterError" @load="loadScatter" @select="s=>detail=s" />
          </template>
          <EntryMetrics v-else-if="detailTab==='metrics'&&metricQuery&&metricTarget" :query="metricQuery" :span="metricTarget" :response="selected.span" :entry="selected" :spans="selectedSpans" :services="services" />
          <template v-else-if="detailTab==='instances'&&detailQuery">
            <div class="tr-toolbar-head"><h4>同接口实例样本对比</h4><span class="hint">{{scatter?'独立查询样本':'已缓存请求样本'}} · 非全量统计</span><button v-if="selected.method&&selected.route" type="button" class="sw-btn small ghost tr-run-btn" :disabled="scatterBusy" @click="loadScatter">{{scatterBusy?'加载中…':scatter?'重新加载':'加载独立样本'}}</button></div>
            <p v-if="scatterError" class="banner err">{{scatterError}}</p>
            <div v-if="instanceRows.length" class="table-wrap"><table><thead><tr><th>实例</th><th>样本数</th><th>中位耗时 ms</th><th>最慢 ms</th><th>错误</th><th>状态未知</th></tr></thead><tbody><tr v-for="i in instanceRows" :key="i.name"><td>{{i.name||'未知实例'}}</td><td>{{i.count}}</td><td>{{i.median}}</td><td>{{i.max}}</td><td>{{i.errors}}</td><td>{{i.unknown}}</td></tr></tbody></table></div><p v-else class="hint">没有可比样本。</p>
            <details v-if="canCompareMetrics&&metricTarget&&metricQuery" class="coverage-detail"><summary>JVM 指标对比</summary><InstanceComparison :query="metricQuery" :span="metricTarget" :response="selected.span" :services="services" /></details>
          </template>
          <EntryEvents v-else-if="detailTab==='events'&&detailQuery&&metricTarget" :query="detailQuery" :span="metricTarget" :response="selected.span" :services="services" />
        </div>
      </article>
    </section>
    <SpanDetailModal v-if="detail" :span="detail" :trace-id="detail.traceId" :service-colors="colors" @close="detail=null" />
  </section>
  <div v-else class="sw-card tr-empty">此应用未提供 Native Trace 或当前账号无 Trace 读取权限。</div>
</template>
<style scoped>
.http-page{display:flex;flex-direction:column;gap:12px;padding:4px 0 0;min-width:0;min-height:0;font-size:11.5px;color:var(--sw-fg-1)}
.tr-top-strip{display:grid;grid-template-columns:minmax(0,4fr) minmax(250px,1fr);gap:12px;align-items:stretch;min-width:0}.tr-top-strip>.sw-card{margin:0;min-width:0}.tr-toolbar{padding:10px 12px;display:flex;flex-direction:column;gap:10px}.tr-toolbar-head{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.tr-run-btn{margin-left:auto}.kicker{font-size:10px;text-transform:uppercase;letter-spacing:.1em;color:var(--sw-accent);font-weight:600}.hint{font-size:10.5px;color:var(--sw-fg-3);overflow-wrap:anywhere}.tr-conditions{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px 10px}.cf{display:flex;flex-direction:column;gap:3px;font-size:11px;color:var(--sw-fg-3);font-weight:500;min-width:0}.cf-wide{grid-column:span 2}.cf-input{height:28px;padding:0 8px;background:var(--sw-bg-2);border:1px solid var(--sw-line-2);border-radius:4px;color:var(--sw-fg-0);font:inherit;font-size:11px;width:100%;min-width:0;box-sizing:border-box}.cf-range{display:flex;gap:4px;align-items:center}.cf-range-num{flex:1;min-width:0}.cf-range-sep{color:var(--sw-fg-3);flex:0 0 auto}.cf-note{color:var(--sw-fg-3);font-size:10.5px}.cf-note--err{color:var(--sw-err)}.extra{border-top:1px dashed var(--sw-line);padding-top:8px}.sw-btn.primary{background:var(--sw-accent);color:var(--sw-bg-0);border:none;height:26px;padding:0 14px;border-radius:4px;font-size:11px;font-weight:600;cursor:pointer}.sw-btn.small{height:24px;padding:0 10px;font-size:11px}.sw-btn.ghost{background:transparent;border:1px solid var(--sw-line-2);color:var(--sw-fg-2)}.sw-btn:disabled{opacity:.5;cursor:not-allowed}.tr-list-card{padding:0;display:flex;flex-direction:column;min-height:0;overflow:hidden}.tr-list-head{display:flex;align-items:center;gap:8px;padding:10px 14px;border-bottom:1px solid var(--sw-line);flex-wrap:wrap}.tr-list-head h4{margin:0;font-size:12px;font-weight:600;color:var(--sw-fg-0);overflow-wrap:anywhere}.tr-empty{padding:24px;text-align:center;color:var(--sw-fg-3);font-size:11.5px}.tr-api-banner{padding:7px 12px;border:1px solid var(--sw-line);border-radius:6px;background:var(--sw-bg-2);color:var(--sw-fg-2);font-size:11px;line-height:1.5}.banner.err{padding:8px 12px;background:var(--sw-err-soft);border:1px solid var(--sw-err);border-radius:6px;color:var(--sw-err);font-size:11.5px}.table-wrap{overflow:auto;max-height:calc(100vh - 300px);min-height:120px}table{width:100%;border-collapse:collapse;white-space:nowrap;font-size:11.5px}th,td{padding:8px 10px;text-align:left;border-bottom:1px solid var(--sw-line)}th{position:sticky;top:0;background:var(--sw-bg-2);color:var(--sw-fg-2);z-index:1;font-weight:500}tbody tr{cursor:pointer}tbody tr:hover{background:var(--sw-bg-2)}.status-ok{color:var(--sw-ok)}.status-err{color:var(--sw-err)}.duration-track{height:4px;background:var(--sw-bg-2);border-radius:3px;margin-top:4px}.duration-track i{height:4px;display:block;background:var(--sw-info);border-radius:3px}.link{background:none;border:0;color:var(--sw-info);cursor:pointer;padding:0;font:inherit;text-align:left}.mono{font-family:var(--sw-mono)}.pagination{display:flex;justify-content:flex-end;align-items:center;gap:8px;padding:6px 12px}.tr-detail-split{display:grid;grid-template-columns:320px minmax(0,1fr);gap:12px;align-items:start;min-width:0}.tr-detail-split.rail-collapsed{grid-template-columns:64px minmax(0,1fr)}.rail{min-width:0;display:flex;flex-direction:column;max-height:calc(100vh - 220px);overflow:hidden;gap:6px}.rail :deep(.tr-rail){position:static;top:auto;min-height:0;max-height:none;flex:1 1 auto}.rail :deep(.rail-list),.rail :deep(.rail-mini){min-height:0;overflow-y:auto}.rail-pagination{flex:0 0 auto;justify-content:center;border:1px solid var(--sw-line);border-radius:4px;box-sizing:border-box;white-space:nowrap}.page-scatter{padding:6px 10px 8px;display:flex;flex-direction:column;min-height:190px;box-sizing:border-box}.page-scatter-head{display:flex;align-items:baseline;gap:6px;flex-wrap:wrap;margin-bottom:2px;flex:0 0 auto}.scatter-legend{margin-left:auto;display:inline-flex;align-items:center;gap:10px;font-size:10.5px;color:var(--sw-fg-3);white-space:nowrap}.scatter-legend .lg{display:inline-block;width:7px;height:7px;border-radius:50%;margin-right:3px;vertical-align:middle}.scatter-legend .ok{background:var(--sw-accent)}.scatter-legend .err{background:var(--sw-err)}.page-scatter :deep(.scatter-wrap){flex:1;min-height:0}.page-scatter :deep(.scatter-svg){flex:1;min-height:140px;height:0}.page-scatter :deep(.scatter-empty){flex:1;min-height:140px}.scatter-reset{flex:0 0 auto}.detail{padding:0;min-width:0;overflow:hidden}.detail-meta{padding:8px 14px;color:var(--sw-fg-2);font-size:10.5px;overflow-wrap:anywhere}.identity-bar{display:flex;align-items:center;gap:8px;min-width:0;padding-block:8px;flex-wrap:wrap;border-bottom:1px solid var(--sw-line)}.identity-id{max-width:300px;min-width:0;flex:0 1 260px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.identity-bar button{flex:0 0 auto}.identity-notice{min-width:0}.identity-close{margin-left:auto}.identity-details{margin:0;padding:6px 14px 10px;display:grid;grid-template-columns:max-content minmax(0,1fr);gap:5px 12px;font-size:11px;color:var(--sw-fg-2)}.identity-details dd{margin:0;overflow-wrap:anywhere}.identity-details dt{color:var(--sw-fg-3)}.detail-tabs{display:flex;gap:2px;padding:0 10px;border-bottom:1px solid var(--sw-line);overflow:auto}.detail-tabs button{background:transparent;color:var(--sw-fg-2);border:0;border-bottom:2px solid transparent;padding:8px 10px;white-space:nowrap;font:inherit;cursor:pointer}.detail-tabs button.on{border-bottom-color:var(--sw-accent);color:var(--sw-fg-0)}.detail-body{padding:12px;min-width:0;overflow:auto;max-height:calc(100vh - 260px);min-height:180px}.detail-body :deep(h4){font-size:12px;font-weight:600}.detail-body :deep(p){font-size:11px}.detail-body :deep(table){font-size:11px}.detail-body :deep(.sw-btn){font-size:11px}.detail-body .hint{margin:6px 0}@media(max-width:1100px){.tr-top-strip{grid-template-columns:minmax(0,1fr)}.page-scatter{height:190px}}@media(max-width:900px){.tr-conditions{grid-template-columns:repeat(2,minmax(0,1fr))}.tr-detail-split{grid-template-columns:minmax(0,1fr)}.tr-detail-split.rail-collapsed{grid-template-columns:minmax(0,1fr)}.rail{max-height:220px}.detail-body{max-height:none}.table-wrap{max-height:none}}
.coverage-detail{padding:6px 0;border-bottom:1px solid var(--sw-line);margin-bottom:8px}.coverage-detail summary,.cohort-card summary{cursor:pointer;color:var(--sw-fg-2)}.cohort-card{padding:10px 12px}.cohort-card[open]>summary{margin-bottom:10px}
</style>
