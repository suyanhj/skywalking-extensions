<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed,ref,watch } from 'vue';
import type { NativeSpan } from '@/api/client';
import type { Entry } from './entry';
import { analyzeCalls,baselineChoices,recommendBaseline,compareCalls,instanceSamples } from './analysis';
const props=defineProps<{entry:Entry;spans:NativeSpan[];candidates:Entry[];comparison:Entry[];
  traces:Map<string,NativeSpan[]>;startMs:number;endMs:number;instance:string}>();
const emit=defineEmits<{select:[span:NativeSpan]}>();
const analysis=computed(()=>analyzeCalls(props.spans,props.entry));
const repeated=computed(()=>analysis.value.groups.filter(g=>g.count>1));
const choices=computed(()=>baselineChoices(props.entry,props.candidates,props.startMs,props.endMs,props.instance)
  .filter(e=>props.traces.has(e.span.traceId)));
const recommend=computed(()=>recommendBaseline(props.entry,baselineChoices(props.entry,props.comparison,props.startMs,props.endMs,props.instance).filter(e=>props.traces.has(e.span.traceId))));
const baselineKey=ref('');
const repeatedLimit=ref(20),diffLimit=ref(30);
watch(()=>props.entry.key,()=>{baselineKey.value='';repeatedLimit.value=20;diffLimit.value=30;});
watch(choices,rows=>{if(baselineKey.value&&!rows.some(e=>e.key===baselineKey.value))baselineKey.value='';});
const baseline=computed(()=>choices.value.find(e=>e.key===baselineKey.value));
const baselineAnalysis=computed(()=>baseline.value?analyzeCalls(props.traces.get(baseline.value.span.traceId)??[],baseline.value):null);
const diff=computed(()=>baselineAnalysis.value?.entryResolved&&analysis.value.entryResolved?compareCalls(analysis.value,baselineAnalysis.value):[]);
const instances=computed(()=>instanceSamples(props.comparison));
const fmt=(n:number|null|undefined)=>n===null||n===undefined?'—':n.toLocaleString(undefined,{maximumFractionDigits:2});
const clock=(n:number)=>new Date(n).toLocaleString();
const flags=(a:typeof analysis.value)=>a.warnings||a.invalidTimes||a.unknownStatus||!a.entryResolved;
</script>
<template>
  <section class="analysis-panel">
    <h4>异常与链路完整性</h4>
    <p>{{entry.span.isError===true?'入口失败':entry.span.isError===false?'入口成功':'入口状态未知'}} · 已确认归属子调用 {{analysis.linked}} · 内部错误 {{analysis.internalErrors}} · 状态未知 {{analysis.unknownStatus}} · 未归入当前入口 {{analysis.unlinked}}</p>
    <p v-if="entry.span.isError===false&&analysis.internalErrors">入口成功，但已观测内部调用有错误。</p>
    <p v-if="flags(analysis)" class="hint">不确定引用/身份 {{analysis.warnings}}，无效时间 {{analysis.invalidTimes}}；部分调用无法对齐或统计。</p>
    <p class="hint">未归入的 Span 可能属于上游或其他入口。即使没有结构警告，也不能证明没有漏采或达到 Span 上限。</p>
    <h4>重复调用分析（已确认调用路径）</h4>
    <p class="hint">按路径、服务、组件、操作、类型、目标及原样 SQL statement（存在时）分组；不猜测 SQL 模板或重试原因。累计耗时包含并行及响应后调用，不等于接口延迟。覆盖量仅统计同 Segment 同实例响应区间并集。</p>
    <p v-if="!repeated.length">未发现可确认的重复调用。</p>
    <div v-for="g in repeated.slice(0,repeatedLimit)" :key="g.key" class="group">
      <details>
        <summary>{{g.path}} ×{{g.count}} · 最慢 {{fmt(g.max)}} ms · 错误 {{g.errors}}</summary>
        <p>均值 {{fmt(g.mean)}} ms · 累计 {{fmt(g.total)}} ms · 同 Segment 覆盖 {{fmt(g.covered)}} ms（{{g.comparable}}/{{g.count}} 可比） · 超出响应结束 {{g.after}} · 有效耗时 {{g.timed}}/{{g.count}}</p>
        <p v-if="g.serial||g.retryHint" class="hint">{{g.serial?'同父节点连续非重叠重复，可能是循环或 N+1；':''}} {{g.retryHint?'同父节点失败后成功，可能重试；':''}}仅供排查。</p>
        <div class="members" v-for="(s,i) in g.members" :key="i">
          <button type="button" class="link" @click="emit('select',s)">{{s.endpointName}} · {{clock(s.startTime)}} · {{Number.isFinite(s.startTime)&&Number.isFinite(s.endTime)&&s.endTime>=s.startTime?fmt(s.endTime-s.startTime):'未知'}} ms {{s.isError?'· Error':''}}</button>
        </div>
      </details>
      <button v-if="g.max!==null" class="sw-btn" type="button" @click="emit('select',g.members[0]!)">定位最慢</button>
    </div>
    <button v-if="repeated.length>repeatedLimit" type="button" class="sw-btn" @click="repeatedLimit+=20">更多重复调用</button>
    <h4>当前请求与基线对比</h4>
    <p class="hint">从已加载的同服务、同方法、同路由入口手动选择；自动推荐仅使用独立散点查询中的成功样本（另见下方说明）。新增/仅基线表示已观测路径差异，不代表真实调用一定增减。</p>
    <p v-if="!choices.length" class="hint">当前没有其他同接口请求，可先加载对照样本。</p>
    <div v-if="choices.length" class="actions">
      <select v-model="baselineKey" aria-label="对照请求">
        <option value="">选择对照请求</option>
        <option v-for="e in choices" :key="e.key" :value="e.key">{{clock(e.span.startTime)}} · {{e.duration}} ms · {{e.span.serviceInstanceName||'未知'}} · {{e.span.isError===true?'Error':e.span.isError===false?'OK':'Unknown'}} · {{e.span.traceId}}/{{e.span.spanId}}</option>
      </select>
      <button v-if="recommend.entry" type="button" class="sw-btn" @click="baselineKey=recommend.entry?.key??''">推荐中位数基线</button>
    </div>
    <p class="hint">推荐条件：当前请求前后 5 分钟内、同接口及实例范围、至少 3 条其他成功候选。当前候选 {{recommend.count}} 条，{{recommend.median===null?'样本不足': '样本中位数 '+fmt(recommend.median)+' ms'}}；不代表正常 SLA。</p>
    <p v-if="baseline">当前 {{entry.duration}} ms · 基线 {{baseline.duration}} ms · 差值 {{fmt(entry.duration-baseline.duration)}} ms</p>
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
    <h4>同接口实例样本对比</h4>
    <p class="hint">仅独立查询返回的同路由样本，不把榜单选中点额外加入样本。不代表各实例真实流量比例。</p>
    <div v-if="instances.length" class="table-scroll"><table>
      <thead><tr><th>实例</th><th>样本数</th><th>中位耗时 ms</th><th>最慢 ms</th><th>错误数</th><th>未知状态</th></tr></thead>
      <tbody><tr v-for="i in instances" :key="i.name"><td>{{i.name||'未知实例'}}</td><td>{{i.count}}</td><td>{{fmt(i.median)}}</td><td>{{fmt(i.max)}}</td><td>{{i.errors}}</td><td>{{i.unknown}}</td></tr></tbody>
    </table></div><p v-else>没有可比样本。</p>
  </section>
</template>
<style scoped>
.analysis-panel{display:grid;gap:8px;min-width:0}.analysis-panel h4,.analysis-panel p{margin:0}.hint{color:var(--sw-fg-2)}.group{display:flex;gap:8px;align-items:start;border-bottom:1px solid var(--sw-line-2);padding:8px 0}.group details{flex:1;min-width:0;overflow-wrap:anywhere}.group summary{cursor:pointer}.members{padding:3px 8px}.link{color:var(--sw-accent);background:none;border:0;text-align:left;cursor:pointer;overflow-wrap:anywhere}.actions{display:flex;gap:8px;flex-wrap:wrap}.actions select{max-width:100%;background:var(--sw-bg-1);color:inherit;padding:6px;border:1px solid var(--sw-line-2)}.table-scroll{overflow:auto}table{width:100%;border-collapse:collapse}td,th{padding:8px;text-align:left;border-bottom:1px solid var(--sw-line-2);white-space:nowrap}.path{white-space:normal;min-width:240px;max-width:500px;overflow-wrap:anywhere}
</style>
