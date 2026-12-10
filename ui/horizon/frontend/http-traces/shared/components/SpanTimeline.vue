<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed,ref,watch } from 'vue';
import { useI18n } from 'vue-i18n';
import type { NativeSpan } from '@/api/client';
import TraceWaterfallView from '@/render/widgets/TraceWaterfallView.vue';
import { buildServiceColors,fmtDateTime,fmtMs } from '@/render/widgets/traceDetailShared';
import { spanKey,type Entry } from '../span';
import { forest,maxDuration,timelineRows,type Node } from '../timeline';
const {t}=useI18n({useScope:'global'});
const props=defineProps<{spans:NativeSpan[];entry:Entry;matchKeys?:string[];outbound?:boolean}>();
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
// In focus mode reserve a separate, compressed tail for visible crossing spans.
const focusTail=computed(()=>{
  if(!responseOnly.value)return 0;
  let end=props.entry.span.endTime;
  for(const row of rows.value)for(const {span:s} of row.members)
    if(valid(s)&&s.startTime<=props.entry.span.endTime&&s.endTime>=props.entry.span.startTime)
      end=Math.max(end,s.endTime);
  return end-props.entry.span.endTime;
});
const range=computed(()=>responseOnly.value?{start:props.entry.span.startTime,end:props.entry.span.endTime+focusTail.value}:fullRange.value);
// Display coordinates in focus mode are percentages on two independently scaled regions.
const width=computed(()=>responseOnly.value?100:Math.max(1,range.value.end-range.value.start));
const focusBoundary=computed(()=>focusTail.value>0?80:100);
const responseEnd=computed(()=>responseOnly.value?focusBoundary.value:props.entry.span.endTime-range.value.start);
function displayOffset(offset:number){
  if(!responseOnly.value)return offset;
  const duration=props.entry.duration;
  if(offset<=duration)return duration>0?offset/duration*focusBoundary.value:focusBoundary.value;
  return focusBoundary.value+(focusTail.value>0?(offset-duration)/focusTail.value*(100-focusBoundary.value):0);
}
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
  return boundary.every(n=>n.span.startTime>=props.entry.span.endTime)?(props.outbound?'调用后':'响应后'):(props.outbound?'跨调用结束':'跨响应结束');
}
const displayRows=computed(()=>rows.value.map(row=>{
  const n=row.members[0]!,span=n.span;
  const allBands=mergeBands(row.members.flatMap(m=>band(m.span,fullRange.value)));
  const responseBands=mergeBands(row.members.flatMap(m=>band(m.span,responseRange.value)));
  const cut=props.entry.span.endTime-range.value.start;
  const bands=mergeBands(row.members.flatMap(m=>band(m.span,range.value))).flatMap(b=>{
    const end=b.startOffset+b.duration;
    const part=(start:number,end:number,outside:boolean)=>({startOffset:displayOffset(start),duration:displayOffset(end)-displayOffset(start),outside});
    if(b.startOffset>=cut&&end>cut)return [part(b.startOffset,end,true)];
    if(end>cut)return [part(b.startOffset,cut,false),part(cut,end,true)];
    return [part(b.startOffset,end,false)];
  });
  const fullMs=total(allBands),responseMs=total(responseBands);
  const cumulative=row.members.reduce((sum,m)=>sum+(valid(m.span)?m.span.endTime-m.span.startTime:0),0);
  const duration=fullMs;
  return {span,key:row.key,depth:row.depth,startOffset:bands[0]?.startOffset??0,
    duration,bands,invalidTime:!valid(span),
    responsePercent:props.entry.duration>0?100*responseMs/props.entry.duration:undefined,
    durationHint:(row.group?'组内覆盖 '+fmtMs(fullMs)+' · 累计 '+fmtMs(cumulative)+' · 最慢 '+fmtMs(maxDuration(row)):'完整 Span '+fmtMs(fullMs))+' · '+(props.outbound?'调用':'HTTP')+' 区间覆盖 '+fmtMs(responseMs)+'（按记录时间，非阻塞耗时）',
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
  <section class="entry-waterfall" :class="{'fold-disabled':!fold,'response-focus':responseOnly}">
    <div class="tr-kpis">
      <div><div class="kpi-label">{{t('started')}}</div><div class="kpi-val">{{fmtDateTime(entry.span.startTime)}}</div></div>
      <div><div class="kpi-label" title="所选 Span 的结束时间减去开始时间">{{outbound?'出站耗时':'HTTP 响应'}}</div><div class="kpi-val">{{fmtMs(entry.duration)}}</div></div>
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
      <label :title="outbound?'聚焦与所选 Exit 时间区间重叠的调用':'聚焦与 HTTP 入口时间区间重叠的调用，保留跨响应 Span 的完整耗时及结束线右侧时间条'"><input v-model="responseOnly" type="checkbox" data-testid="response-only" /> {{outbound?'仅调用区间':'仅响应区间'}}</label>
      <span v-if="afterCount" class="hint" :title="(outbound?'按记录时间，结束晚于所选 Exit 的 Span：':'按记录时间，结束晚于 HTTP 入口的 Span（含正常异步调用）：')+fmtDateTime(entry.span.endTime)">{{outbound?'调用结束':'响应结束'}}后仍有 {{afterCount}} 个 Span</span>
      <span v-if="responseOnly&&focusTail>0" class="hint" title="左侧为 HTTP 响应区间，右侧为可见跨响应 Span 的延伸区间；两侧时间比例不同">右侧时间轴压缩</span>
      <span class="hint" :title="outbound?'区间覆盖比例以所选 Exit 耗时为分母；并行区间去重，不代表阻塞或关键路径':'区间覆盖比例以 HTTP Entry 耗时为分母；并行区间去重，不代表阻塞或关键路径'">{{outbound?'耗时 · 调用区间占比':'耗时 · HTTP 区间占比'}}</span>
      <span v-if="warningCount" class="hint">不确定引用/时间 {{warningCount}} 个</span>
    </div>
    <TraceWaterfallView :spans="spans" :display-rows="displayRows" :display-duration="width" :response-end-offset="responseEnd" @toggle-group="toggle" @toggle-branch="toggleBranch" @select-span="emit('select',$event)" />
  </section>
</template>
<style scoped>
 .entry-waterfall{min-width:0}.fold-disabled :deep(.http-toggle-slot){display:none}.response-focus :deep(.http-layout .tr-name-band-bg.http-after-band){opacity:.3;outline-style:none}.response-focus :deep(.tr-default-row.err .tr-name-band-bg.http-after-band){opacity:.45}.tr-kpis{display:flex;gap:28px;padding:8px 14px;border-bottom:1px solid var(--sw-line);flex-wrap:wrap}.kpi-label{font-size:9.5px;text-transform:uppercase;letter-spacing:.06em;color:var(--sw-fg-3)}.kpi-val{font-family:var(--sw-mono);font-size:14px;color:var(--sw-fg-0);font-weight:700}.tr-svc-legend{display:flex;gap:6px;flex-wrap:wrap;padding:6px 14px;border-bottom:1px solid var(--sw-line)}.svc-chip{display:inline-flex;align-items:center;gap:6px;font-size:10.5px;color:var(--sw-fg-1);border:1px solid var(--sw-line-2);border-radius:10px;padding:2px 7px;background:var(--sw-bg-2)}.svc-swatch{width:8px;height:8px;border-radius:2px}.mono{font-family:var(--sw-mono)}.waterfall-tools{display:flex;flex-wrap:wrap;align-items:center;gap:12px;padding:7px 14px;border-bottom:1px solid var(--sw-line);font-size:11px;color:var(--sw-fg-2)}.waterfall-tools label{display:inline-flex;align-items:center;gap:5px;cursor:pointer}.hint{font-size:10.5px;color:var(--sw-fg-3)}
</style>
