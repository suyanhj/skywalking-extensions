<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed,ref,watch } from 'vue';
import type { NativeSpan } from '@/api/client';
import type { Entry } from './entry';
import { analyzeCalls,baselineChoices,recommendBaseline,compareCalls,componentCoverage,callStatistics,type CallStatsMode } from './analysis';
import TraceStatsView from '@/render/widgets/TraceStatsView.vue';
const props=defineProps<{entry:Entry;spans:NativeSpan[];candidates:Entry[];comparison:Entry[];
  traces:Map<string,NativeSpan[]>;startMs:number;endMs:number;instance:string;loading?:boolean;loaded?:boolean;loadError?:string}>();
const emit=defineEmits<{select:[span:NativeSpan];load:[]}>();
const analysis=computed(()=>analyzeCalls(props.spans,props.entry));
const components=computed(()=>componentCoverage(analysis.value,props.entry));
const repeated=computed(()=>analysis.value.groups.filter(g=>g.count>1));
const statsMode=ref<CallStatsMode>('name'),responseOnly=ref(true),repeatOnly=ref(false),foldStatsThreads=ref(true);
const stats=computed(()=>callStatistics(analysis.value,props.entry,statsMode.value,responseOnly.value,repeatOnly.value,foldStatsThreads.value));
const choices=computed(()=>baselineChoices(props.entry,props.candidates,props.startMs,props.endMs,props.instance)
  .filter(e=>props.traces.has(e.span.traceId)));
const recommend=computed(()=>recommendBaseline(props.entry,baselineChoices(props.entry,props.comparison,props.startMs,props.endMs,props.instance).filter(e=>props.traces.has(e.span.traceId))));
const baselineKey=ref('');
const diffLimit=ref(20),componentLimit=ref(8);
watch(()=>props.entry.key,()=>{baselineKey.value='';diffLimit.value=20;componentLimit.value=8;});
watch(choices,rows=>{if(baselineKey.value&&!rows.some(e=>e.key===baselineKey.value))baselineKey.value='';});
const baseline=computed(()=>choices.value.find(e=>e.key===baselineKey.value));
const baselineAnalysis=computed(()=>baseline.value?analyzeCalls(props.traces.get(baseline.value.span.traceId)??[],baseline.value):null);
const diff=computed(()=>baselineAnalysis.value?.entryResolved&&analysis.value.entryResolved?compareCalls(analysis.value,baselineAnalysis.value):[]);
const pct=(n:number)=>props.entry.duration>0?Math.min(100,n/props.entry.duration*100):0;
const fmt=(n:number|null|undefined)=>n===null||n===undefined?'—':n.toLocaleString(undefined,{maximumFractionDigits:2});
const clock=(n:number)=>new Date(n).toLocaleString();
const flags=(a:typeof analysis.value)=>a.warnings||a.invalidTimes||a.unknownStatus||!a.entryResolved;
</script>
<template>
  <section class="analysis-panel">
    <div class="analysis-kpis">
      <div><span>HTTP 响应</span><strong>{{fmt(entry.duration)}} ms</strong></div>
      <div><span>已关联子调用</span><strong>{{analysis.linked}}</strong></div>
      <div><span>重复调用组</span><strong>{{repeated.length}}</strong></div>
      <div><span>内部错误</span><strong :class="{err:analysis.internalErrors}">{{analysis.internalErrors}}</strong></div>
    </div>
    <details class="integrity">
      <summary>链路完整性 · {{entry.span.isError===true?'入口失败':entry.span.isError===false?'入口成功':'入口状态未知'}}<span v-if="flags(analysis)" class="err"> · 存在不确定数据</span></summary>
      <p>未归入当前入口 {{analysis.unlinked}} · 状态未知 {{analysis.unknownStatus}} · 不确定引用/身份 {{analysis.warnings}} · 无效时间 {{analysis.invalidTimes}}</p>
      <p class="hint">其他入口或上游可能不属于当前请求；无结构警告不保证无漏采。{{entry.span.isError===false&&analysis.internalErrors?'入口成功，但已观测内部调用有错误。':''}}</p>
    </details>
    <section class="analysis-section">
      <h4 title="同 Segment 同实例的 HTTP 响应区间并集；跨时钟不计入覆盖，组件之间可能重叠，不是阻塞时间。">组件耗时分布 <span class="hint">响应区间覆盖</span></h4>
      <div v-if="components.length" class="component-grid">
        <div v-for="g in components.slice(0,componentLimit)" :key="g.name" class="component-row" :title="'已确认同钟 '+g.comparable+'/'+g.count+' 次 · 错误 '+g.errors">
          <span class="component-name">{{g.name}}</span><div class="cover-track"><i :style="{width:pct(g.covered)+'%'}" /></div>
          <span class="mono num">{{g.comparable?fmt(g.covered)+' ms':'—'}}</span>
          <span class="mono num">{{g.comparable&&entry.duration>0?fmt(pct(g.covered))+'%':'—'}}</span><span class="num hint">{{g.count}} 次</span>
        </div>
      </div><p v-else class="hint">无可确认的子调用。</p>
      <button v-if="components.length>componentLimit" class="sw-btn small ghost" type="button" @click="componentLimit+=8">更多组件</button>
    </section>
    <section class="analysis-section">
      <div class="stats-controls"><h4>调用统计 <span class="hint">{{stats.length}} 组</span></h4>
        <div class="stats-modes"><button type="button" :class="{active:statsMode==='name'}" :aria-pressed="statsMode==='name'" @click="statsMode='name'">按名称</button><button type="button" :class="{active:statsMode==='path'}" :aria-pressed="statsMode==='path'" @click="statsMode='path'">按调用路径</button></div>
      </div>
      <div class="stats-controls">
        <label title="筛选与响应区间相交的 Span，保留完整耗时；无效时间保留为未知"><input v-model="responseOnly" type="checkbox" /> 仅响应区间</label>
        <label><input v-model="repeatOnly" type="checkbox" /> 仅重复调用</label>
        <label v-if="statsMode==='name'" title="同名线程池的数字后缀归并，仅影响展示"><input v-model="foldStatsThreads" type="checkbox" /> 归并线程名称</label>
      </div>
      <p class="hint">仅已确认的子调用，不含 HTTP 入口本身；覆盖为同 Segment 同实例的响应区间并集。</p>
      <div class="table-scroll"><TraceStatsView :key="entry.key" :spans="spans" :analysis-rows="stats" @select="s=>emit('select',s)" /></div>
    </section>
    <details class="analysis-section baseline">
      <summary><strong>当前请求与基线对比</strong> <span class="hint">{{choices.length}} 条可选样本</span></summary>
      <p class="hint">优先使用已加载同接口请求；独立成功样本可推荐中位数基线。</p>
      <div class="actions"><button v-if="entry.method&&entry.route" type="button" class="sw-btn small ghost" :disabled="loading" data-testid="load-scatter" @click="emit('load')">{{loading?'加载中…':loaded?'重新加载独立样本':'加载独立对照样本'}}</button></div>
      <p v-if="loadError" class="err">{{loadError}}</p>
      <p v-if="!choices.length" class="hint">当前没有其他同接口请求。</p>
    <div v-if="choices.length" class="actions">
      <select v-model="baselineKey" aria-label="对照请求">
        <option value="">选择对照请求</option>
        <option v-for="e in choices" :key="e.key" :value="e.key">{{clock(e.span.startTime)}} · {{e.duration}} ms · {{e.span.serviceInstanceName||'未知'}} · {{e.span.isError===true?'Error':e.span.isError===false?'OK':'Unknown'}} · {{e.span.traceId}}/{{e.span.spanId}}</option>
      </select>
      <button v-if="recommend.entry" type="button" class="sw-btn" @click="baselineKey=recommend.entry?.key??''">推荐中位数基线</button>
    </div>
    <p class="hint" title="前后 5 分钟内至少 3 条独立同接口成功样本；不代表正常 SLA。">独立成功候选 {{recommend.count}} 条 · {{recommend.median===null?'样本不足':'中位数 '+fmt(recommend.median)+' ms'}}</p>
    <div v-if="baseline" class="analysis-kpis"><div><span>当前</span><strong>{{entry.duration}} ms</strong></div><div><span>基线</span><strong>{{baseline.duration}} ms</strong></div><div><span>差值</span><strong>{{fmt(entry.duration-baseline.duration)}} ms</strong></div></div>
    <p v-if="baselineAnalysis&&(!baselineAnalysis.entryResolved||flags(baselineAnalysis)||flags(analysis))" class="hint">存在不完整或不确定结构，未对齐调用不得视作确定增减。</p>
    <div v-if="diff.length" class="table-scroll"><table>
      <thead><tr><th>调用路径</th><th>状态</th><th>次数 基线 → 当前</th><th>累计 ms 基线 → 当前</th><th>累计差 ms</th><th>错误 基线 → 当前</th><th>最慢成员</th></tr></thead>
      <tbody><tr v-for="d in diff.slice(0,diffLimit)" :key="d.key">
        <td class="path">{{d.path}}</td><td>{{d.state==='matched'?'已对齐':d.state==='current-only'?'仅当前':'仅基线'}}</td>
        <td>{{d.before?.count??'—'}} → {{d.now?.count??'—'}}</td>
        <td>{{fmt(d.before?.total)}} → {{fmt(d.now?.total)}}</td><td>{{fmt(d.delta)}}</td><td>{{d.before?.errors??'—'}} → {{d.now?.errors??'—'}}</td>
        <td><button v-if="d.before&&d.before.max!==null" type="button" class="link" @click="emit('select',d.before.members[0]!)">基线 {{fmt(d.before.max)}}</button>
          <button v-if="d.now&&d.now.max!==null" type="button" class="link" @click="emit('select',d.now.members[0]!)">当前 {{fmt(d.now.max)}}</button></td>
      </tr></tbody></table></div>
    <button v-if="diff.length>diffLimit" class="sw-btn" type="button" @click="diffLimit+=30">更多对齐结果</button>
    </details>
  </section>
</template>
<style scoped>
.analysis-panel{display:grid;gap:8px;min-width:0}.analysis-panel h4,.analysis-panel p{margin:0}.hint{color:var(--sw-fg-2)}.group{display:flex;gap:8px;align-items:start;border-bottom:1px solid var(--sw-line-2);padding:8px 0}.group details{flex:1;min-width:0;overflow-wrap:anywhere}.group summary{cursor:pointer}.members{padding:3px 8px}.link{color:var(--sw-accent);background:none;border:0;text-align:left;cursor:pointer;overflow-wrap:anywhere}.actions{display:flex;gap:8px;flex-wrap:wrap}.actions select{max-width:100%;background:var(--sw-bg-1);color:inherit;padding:6px;border:1px solid var(--sw-line-2)}.table-scroll{overflow:auto}table{width:100%;border-collapse:collapse}td,th{padding:8px;text-align:left;border-bottom:1px solid var(--sw-line-2);white-space:nowrap}.path{white-space:normal;min-width:240px;max-width:500px;overflow-wrap:anywhere}
.analysis-kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(100px,1fr));gap:8px}.analysis-kpis>div{display:grid;gap:5px;padding:8px 10px;background:var(--sw-bg-2);border:1px solid var(--sw-line);border-radius:5px}.analysis-kpis span{font-size:10px;color:var(--sw-fg-3)}.analysis-kpis strong{font-size:16px;font-family:var(--sw-mono);font-weight:600}.err{color:var(--sw-err)}.integrity,.analysis-section{padding:10px 0;border-bottom:1px solid var(--sw-line)}.analysis-section:not(details){display:grid;gap:8px}.analysis-section h4 .hint{font-weight:400;margin-left:6px}.analysis-section summary,.integrity summary{cursor:pointer}.baseline[open]>summary,.integrity[open]>summary{margin-bottom:8px}.baseline[open]>*+*{margin-top:8px}.component-grid{display:grid;gap:6px}.component-row{display:grid;grid-template-columns:minmax(80px,1fr) minmax(40px,3fr) 70px 52px 56px;gap:8px;align-items:center}.component-name{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.cover-track{height:8px;background:var(--sw-bg-2);border-radius:3px;overflow:hidden}.cover-track i{display:block;height:100%;background:var(--sw-info);border-radius:3px}.num{text-align:right}.mono{font-family:var(--sw-mono)}.repeat-table .path{min-width:150px}.full-path{overflow-wrap:anywhere;color:var(--sw-fg-2);padding:5px 0}.analysis-section>button{justify-self:start}
.stats-controls{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.stats-controls h4{margin-right:auto}.stats-controls label{display:inline-flex;align-items:center;gap:4px;white-space:nowrap}.stats-modes{display:inline-flex;border:1px solid var(--sw-line-2);border-radius:4px;overflow:hidden}.stats-modes button{background:transparent;color:var(--sw-fg-2);border:0;padding:5px 9px;font:inherit;cursor:pointer}.stats-modes button.active{background:var(--sw-accent);color:var(--sw-bg-0)}
</style>
