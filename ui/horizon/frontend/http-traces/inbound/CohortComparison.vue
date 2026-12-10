<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import {computed,ref,watch} from 'vue';
import type {NativeSpan} from '@/api/client';
import type {Entry} from '../shared/span';
import {compareCohorts} from './cohorts';
const props=defineProps<{rows:Entry[];keys:string[];traces:Map<string,NativeSpan[]>}>();
const report=computed(()=>compareCohorts(props.rows,new Set(props.keys),props.traces));
const limit=ref(20);
watch(()=>props.keys,()=>{limit.value=20;});
const pct=(n:number,d:number)=>d?(100*n/d).toFixed(1)+'%':'—';
</script>
<template>
  <section v-if="keys.length" class="cohort">
    <h4>框选样本差异</h4>
    <p>框选 {{report.selected}} 条 · 其余 {{report.other}} 条 · 不确定链路 {{report.selectedUncertain}} / {{report.otherUncertain}}</p>
    <p class="hint">仅当前页同接口样本，受查询排序及筛选条件影响，不代表全量分布。缺失值不纳入可判定分母；未观测下游不等于一定没有调用。差异不是因果关系。</p>
    <p v-if="report.selected<3||report.other<3">至少需要每组 3 条样本，当前不足，不展示占比差异。</p>
    <div v-else class="scroll"><table>
      <thead><tr><th>类别</th><th>对象</th><th>框选组（命中/可判定）</th><th>其余组（命中/可判定）</th><th>差异（百分点）</th></tr></thead>
      <tbody><tr v-for="row in report.rows.slice(0,limit)" :key="row.kind+row.label">
        <td>{{row.kind}}</td><td>{{row.label}}</td>
        <td>{{row.selected}} / {{row.selectedKnown}} · {{pct(row.selected,row.selectedKnown)}}</td>
        <td>{{row.other}} / {{row.otherKnown}} · {{pct(row.other,row.otherKnown)}}</td>
        <td>{{row.delta===null?'—':(row.delta>0?'+':'')+row.delta.toFixed(1)}}</td>
      </tr></tbody>
    </table></div>
    <button v-if="report.selected>=3&&report.other>=3&&report.rows.length>limit" class="sw-btn" type="button" @click="limit+=20">更多差异</button>
  </section>
</template>
<style scoped>
.cohort{display:grid;gap:8px}.cohort h4,.cohort p{margin:0}.hint{color:var(--sw-fg-2)}.scroll{overflow:auto}table{width:100%;border-collapse:collapse}td,th{padding:8px;text-align:left;border-bottom:1px solid var(--sw-line-2);white-space:nowrap}
</style>
