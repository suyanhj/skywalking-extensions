<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed,ref,watch } from 'vue';
import { useI18n } from 'vue-i18n';
import type { NativeSpan } from '@/api/client';
import TraceWaterfallView from '@/render/widgets/TraceWaterfallView.vue';
import { buildServiceColors,fmtDateTime,fmtMs } from '@/render/widgets/traceDetailShared';
import { spanKey,type Entry } from './entry';
import { forest,maxDuration,timelineRows,type Node } from './timeline';
const {t}=useI18n({useScope:'global'});
const props=defineProps<{spans:NativeSpan[];entry:Entry;matchKeys?:string[]}>();
const emit=defineEmits<{select:[span:NativeSpan]}>();
// One official waterfall. Full trace by default; response scope is only
// a filter of that same view, not a second trace renderer.
const responseOnly=ref(false),fold=ref(true),foldThreads=ref(true);
const expanded=ref(new Set<string>());
const toggledBranches=ref(new Set<string>());
watch(()=>props.entry.key,()=>{responseOnly.value=false;expanded.value=new Set();toggledBranches.value=new Set();});
watch([responseOnly,fold,foldThreads],()=>{expanded.value=new Set();toggledBranches.value=new Set();});
const matched=computed(()=>new Set(props.matchKeys??[]));
const roots=computed(()=>forest(props.spans,true));
const rows=computed(()=>timelineRows(roots.value,props.entry,!responseOnly.value,fold.value,expanded.value,matched.value,foldThreads.value,toggledBranches.value));
const colors=computed(()=>buildServiceColors(props.spans));
const valid=(s:NativeSpan)=>Number.isFinite(s.startTime)&&Number.isFinite(s.endTime)&&s.endTime>=s.startTime;
const fullRange=computed(()=>{
  let start=props.entry.span.startTime,end=props.entry.span.endTime;
  for(const s of props.spans)if(valid(s)){start=Math.min(start,s.startTime);end=Math.max(end,s.endTime);}
  return {start,end};
});
const range=computed(()=>responseOnly.value?{start:props.entry.span.startTime,end:props.entry.span.endTime}:fullRange.value);
const width=computed(()=>Math.max(1,range.value.end-range.value.start));
const responseEnd=computed(()=>props.entry.span.endTime-range.value.start);
const afterCount=computed(()=>props.spans.filter(s=>valid(s)&&s.endTime>props.entry.span.endTime).length);
const warningCount=computed(()=>{
  let count=0;const pending=[...roots.value];
  while(pending.length){const n=pending.pop()!;if(n.warning||!valid(n.span))count++;pending.push(...n.children);}
  return count;
});
function band(s:NativeSpan,window:{start:number;end:number}){
  if(!valid(s))return [];
  const start=Math.max(window.start,s.startTime),end=Math.min(window.end,s.endTime);
  return end<start?[]:[{startOffset:start-window.start,duration:end-start}];
}
const responseRange=computed(()=>({start:props.entry.span.startTime,end:props.entry.span.endTime}));
function mergeBands(bands:{startOffset:number;duration:number}[]){
  const out:typeof bands=[];
  for(const b of bands.sort((a,b)=>a.startOffset-b.startOffset||a.duration-b.duration)){
    const last=out[out.length-1];
    if(last&&b.startOffset<=last.startOffset+last.duration)last.duration=Math.max(last.duration,b.startOffset+b.duration-last.startOffset);
    else out.push({...b});
  }
  return out;
}
const total=(bands:{duration:number}[])=>bands.reduce((sum,b)=>sum+b.duration,0);
const late=(s:NativeSpan)=>valid(s)&&s.endTime>props.entry.span.endTime;
function responseNote(members:Node[]){
  // Show the boundary of a late branch, not the same annotation on every child.
  const boundary=members.filter(n=>late(n.span)&&(!n.parent||!late(n.parent.span)));
  if(!boundary.length)return '';
  return boundary.every(n=>n.span.startTime>=props.entry.span.endTime)?'响应后':'跨响应结束';
}
const displayRows=computed(()=>rows.value.map(row=>{
  const n=row.members[0]!,span=n.span;
  const allBands=mergeBands(row.members.flatMap(m=>band(m.span,fullRange.value)));
  const responseBands=mergeBands(row.members.flatMap(m=>band(m.span,responseRange.value)));
  const bands=mergeBands(row.members.flatMap(m=>band(m.span,range.value))).flatMap(b=>{
    const end=b.startOffset+b.duration,cut=responseEnd.value;
    if(b.startOffset>=cut&&end>cut)return [{...b,outside:true}];
    if(end>cut)return [{startOffset:b.startOffset,duration:cut-b.startOffset,outside:false},{startOffset:cut,duration:end-cut,outside:true}];
    return [{...b,outside:false}];
  });
  const fullMs=total(allBands),responseMs=total(responseBands);
  const cumulative=row.members.reduce((sum,m)=>sum+(valid(m.span)?m.span.endTime-m.span.startTime:0),0);
  const duration=responseOnly.value?responseMs:fullMs;
  return {span,key:row.key,depth:row.depth,startOffset:bands[0]?.startOffset??0,
    duration,bands,invalidTime:!valid(span),
    responsePercent:props.entry.duration>0?100*responseMs/props.entry.duration:undefined,
    clipped:responseOnly.value&&fullMs>responseMs,
    durationHint:(row.group?'组内覆盖 '+fmtMs(fullMs)+' · 累计 '+fmtMs(cumulative)+' · 最慢 '+fmtMs(maxDuration(row)):'完整 Span '+fmtMs(fullMs))+' · HTTP 区间覆盖 '+fmtMs(responseMs)+'（按记录时间，非阻塞耗时）',
    group:row.group?{label:row.label??span.component,count:row.members.length,expanded:expanded.value.has(row.key)}:undefined,
    expandedGroup:row.expandedGroup,branch:row.branch,
    selected:!row.group&&spanKey(span)===props.entry.key,
    matched:!row.group&&matched.value.has(spanKey(span)),
    warning:n.warning,responseNote:responseNote(row.members)};
}));
function toggle(key:string){
  const next=new Set(expanded.value);if(next.has(key))next.delete(key);else next.add(key);expanded.value=next;
}
function toggleBranch(key:string){
  const next=new Set(toggledBranches.value);if(next.has(key))next.delete(key);else next.add(key);toggledBranches.value=next;
}
</script>
<template>
  <section class="entry-waterfall" :class="{'fold-disabled':!fold}">
    <div class="tr-kpis">
      <div><div class="kpi-label">{{t('started')}}</div><div class="kpi-val">{{fmtDateTime(entry.span.startTime)}}</div></div>
      <div><div class="kpi-label" title="所选 HTTP Entry Span 的结束时间减去开始时间">HTTP 响应</div><div class="kpi-val">{{fmtMs(entry.duration)}}</div></div>
      <div><div class="kpi-label">Trace {{t('duration')}}</div><div class="kpi-val">{{fmtMs(fullRange.end-fullRange.start)}}</div></div>
      <div><div class="kpi-label">{{t('spans')}}</div><div class="kpi-val">{{spans.length}}</div></div>
      <div><div class="kpi-label">{{t('services')}}</div><div class="kpi-val">{{colors.size}}</div></div>
    </div>
    <div class="tr-svc-legend">
      <span v-for="[code,color] in colors" :key="code" class="svc-chip"><span class="svc-swatch" :style="{background:color}"/><span class="mono">{{code}}</span></span>
    </div>
    <div class="waterfall-tools">
      <label title="折叠重复组件及正常 SQL 子树；关闭后展开全部调用"><input v-model="fold" type="checkbox" data-testid="fold-components" /> 按组件折叠</label>
      <label v-if="fold" title="汇总连续同级、同线程池的线程分支"><input v-model="foldThreads" type="checkbox" data-testid="fold-threads" /> 线程分支折叠</label>
      <label title="仅显示与 HTTP 入口时间区间重叠的调用及必要父节点"><input v-model="responseOnly" type="checkbox" data-testid="response-only" /> 仅响应区间</label>
      <span v-if="afterCount" class="hint" :title="'按记录时间，结束晚于 HTTP 入口的 Span（含正常异步调用）：'+fmtDateTime(entry.span.endTime)">响应结束后仍有 {{afterCount}} 个 Span</span>
      <span class="hint" title="区间覆盖比例以 HTTP Entry 耗时为分母；并行区间去重，不代表阻塞或关键路径">耗时 · HTTP 区间占比</span>
      <span v-if="warningCount" class="hint">不确定引用/时间 {{warningCount}} 个</span>
    </div>
    <TraceWaterfallView :spans="spans" :display-rows="displayRows" :display-duration="width" :response-end-offset="responseEnd" @toggle-group="toggle" @toggle-branch="toggleBranch" @select-span="emit('select',$event)" />
  </section>
</template>
<style scoped>
 .entry-waterfall{min-width:0}.fold-disabled :deep(.http-toggle-slot){display:none}.tr-kpis{display:flex;gap:28px;padding:8px 14px;border-bottom:1px solid var(--sw-line);flex-wrap:wrap}.kpi-label{font-size:9.5px;text-transform:uppercase;letter-spacing:.06em;color:var(--sw-fg-3)}.kpi-val{font-family:var(--sw-mono);font-size:14px;color:var(--sw-fg-0);font-weight:700}.tr-svc-legend{display:flex;gap:6px;flex-wrap:wrap;padding:6px 14px;border-bottom:1px solid var(--sw-line)}.svc-chip{display:inline-flex;align-items:center;gap:6px;font-size:10.5px;color:var(--sw-fg-1);border:1px solid var(--sw-line-2);border-radius:10px;padding:2px 7px;background:var(--sw-bg-2)}.svc-swatch{width:8px;height:8px;border-radius:2px}.mono{font-family:var(--sw-mono)}.waterfall-tools{display:flex;flex-wrap:wrap;align-items:center;gap:12px;padding:7px 14px;border-bottom:1px solid var(--sw-line);font-size:11px;color:var(--sw-fg-2)}.waterfall-tools label{display:inline-flex;align-items:center;gap:5px;cursor:pointer}.hint{font-size:10.5px;color:var(--sw-fg-3)}
</style>
