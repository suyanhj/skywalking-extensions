<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import type { NativeSpan } from '@/api/client';
import { spanKey, type Entry } from './entry';
import { forest, maxDuration, timelineRows } from './timeline';
const props=defineProps<{spans:NativeSpan[];entry:Entry;matchKeys?:string[]}>();
const matched=computed(()=>new Set(props.matchKeys??[]));
const emit=defineEmits<{select:[span:NativeSpan]}>();
const full=ref(false);
const fold=ref(true);
const expanded=ref(new Set<string>());
watch(()=>props.entry.key,()=>{full.value=false;expanded.value=new Set();});
const roots=computed(()=>forest(props.spans));
const rows=computed(()=>timelineRows(roots.value,props.entry,full.value,fold.value,expanded.value));
const range=computed(()=>{
  let start=props.entry.span.startTime,end=props.entry.span.endTime;
  if(full.value)for(const s of props.spans){
    if(Number.isFinite(s.startTime)&&Number.isFinite(s.endTime)&&s.endTime>=s.startTime){
      start=Math.min(start,s.startTime);end=Math.max(end,s.endTime);
    }
  }
  return {start,end,width:Math.max(1,end-start)};
});
const responseEnd=computed(()=>100*(props.entry.span.endTime-range.value.start)/range.value.width);
const percent=(value:number)=>Math.max(0,Math.min(100,100*(value-range.value.start)/range.value.width));
function bar(s:NativeSpan){
  if(!Number.isFinite(s.startTime)||!Number.isFinite(s.endTime)||s.endTime<s.startTime)return null;
  const left=percent(s.startTime),right=percent(s.endTime);
  return {left:left+'%',width:Math.max(0,right-left)+'%'};
}
function toggle(key:string){
  const next=new Set(expanded.value);
  if(next.has(key))next.delete(key);else next.add(key);
  expanded.value=next;
}
const clock=(ms:number)=>Number.isFinite(ms)?new Date(ms).toLocaleString():'—';
</script>
<template>
  <section class="timeline">
    <div class="toolbar">
      <button type="button" class="sw-btn" :disabled="!full" @click="full=false">响应区间</button>
      <button type="button" class="sw-btn" :disabled="full" @click="full=true">完整链路</button>
      <label><input v-model="fold" type="checkbox" /> 折叠重复调用</label>
      <span>响应结束线：{{clock(entry.span.endTime)}}</span>
    </div>
    <p class="hint">时间重叠不代表请求等待该调用。跨 Segment 时间基准未验证；完整链路保留缺失引用和响应后的任务。</p>
    <p v-if="!rows.length" role="status">未能唯一定位入口，请切换完整链路。</p>
    <div class="timeline-scroll">
      <div class="axis"><span>{{clock(range.start)}}</span><span>{{clock(range.end)}}</span></div>
      <div v-for="row in rows" :key="row.key" class="timeline-row" :class="{picked:spanKey(row.members[0]!.span)===entry.key,matched:row.members.some(n=>matched.has(spanKey(n.span)))}">
        <div class="operation" :style="{paddingLeft:Math.min(row.depth,16)*12+'px'}">
          <button v-if="row.group" type="button" class="operation-button" @click="toggle(row.key)" :aria-expanded="expanded.has(row.key)">
            {{expanded.has(row.key)?'▾':'▸'}} {{row.members[0]!.span.endpointName}} ×{{row.members.length}}
          </button>
          <button v-else type="button" class="operation-button" @click="emit('select',row.members[0]!.span)">
            {{row.members[0]!.span.endpointName||'—'}}
          </button>
          <small>{{row.members[0]!.span.serviceCode}} · {{row.members[0]!.span.component}}
            <span v-if="row.members[0]!.span.isError"> · Error</span>
            <span v-if="row.members.some(n=>matched.has(spanKey(n.span)))"> · 命中筛选</span>
            <span v-if="row.members[0]!.warning"> · {{row.members[0]!.warning}}</span>
          </small>
        </div>
        <div class="track">
          <i class="end-line" :style="{left:responseEnd+'%'}" />
          <i v-if="!row.group&&bar(row.members[0]!.span)" class="bar" :class="{err:row.members[0]!.span.isError}" :style="bar(row.members[0]!.span)??{}" />
          <span v-if="!row.group&&row.members[0]!.span.endTime>entry.span.endTime" class="after">响应后</span>
        </div>
        <span class="elapsed">{{row.group?'最慢 ':''}}{{maxDuration(row)}} ms</span>
      </div>
    </div>
  </section>
</template>
<style scoped>
.timeline{display:grid;gap:8px}.toolbar{display:flex;gap:8px;flex-wrap:wrap;align-items:center}.hint{color:var(--sw-fg-2)}.timeline-scroll{overflow:auto}.axis{display:flex;justify-content:space-between;color:var(--sw-fg-2);min-width:680px}.timeline-row{display:grid;grid-template-columns:minmax(240px,2fr) minmax(320px,3fr) 100px;gap:8px;align-items:center;min-height:38px;border-bottom:1px solid var(--sw-line-2);min-width:680px}.picked{background:var(--sw-bg-2)}.matched{outline:1px solid var(--sw-accent);outline-offset:-1px}.operation{min-width:0;display:grid}.operation-button{background:none;border:0;color:var(--sw-accent);text-align:left;cursor:pointer;overflow-wrap:anywhere}.operation small{color:var(--sw-fg-2);overflow-wrap:anywhere}.track{position:relative;min-height:26px;background:var(--sw-bg-1)}.bar{position:absolute;top:8px;height:10px;border-radius:2px;background:var(--sw-accent);min-width:1px}.bar.err{background:var(--sw-err)}.end-line{position:absolute;inset-block:0;border-left:2px dashed var(--sw-warn);z-index:1}.after{position:absolute;right:2px;top:0;font-size:10px;color:var(--sw-warn)}.elapsed{text-align:right;font-variant-numeric:tabular-nums}
</style>
