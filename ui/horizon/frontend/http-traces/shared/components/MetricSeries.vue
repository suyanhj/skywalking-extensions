<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import {computed} from 'vue';
import TimeChart from '@/components/charts/TimeChart.vue';
import {colorForMetric} from '@/utils/metricColor';
import {responseBuckets,type MetricCard} from '../metrics';
const props=defineProps<{card:MetricCard;startMs:number;endMs:number;responseStart:number;responseEnd:number}>();
const series=computed(()=>props.card.series.map(s=>({label:s.name,data:s.points.map(p=>p[1])})));
const labels=computed(()=>props.card.series[0]?.points.map(p=>new Date(p[0]).toLocaleTimeString(undefined,{hour:'2-digit',minute:'2-digit',hour12:false}))??[]);
const marker=computed(()=>responseBuckets(props.startMs,props.endMs,props.responseStart,props.responseEnd)??undefined);
const accent=computed(()=>{
  const expression=props.card.spec.expression;
  return colorForMetric(expression.endsWith('_cpm')?'cpm':expression.includes('_sla')?'err':expression);
});
</script>
<template>
  <article class="metric sw-card" :style="{'--widget-accent':accent}">
    <header class="metric-head"><strong :title="card.spec.expression">{{card.spec.title}}</strong><small>{{card.spec.unit}}</small></header>
    <p v-if="card.error" role="status">{{card.error}}</p>
    <p v-if="!series.length&&!card.error" class="empty">未返回有效指标样本（不代表 0）</p>
    <TimeChart v-if="series.length" :series="series" :x-labels="labels" :unit="card.spec.unit" :accent="accent" :height="180" :response-buckets="marker" />
  </article>
</template>
<style scoped>
.metric{min-width:0;width:100%;box-sizing:border-box;overflow:hidden;display:flex;flex-direction:column;gap:6px;padding:0 10px 10px;border:1px solid var(--sw-line-2);border-left:3px solid var(--widget-accent);border-radius:6px}
.metric-head{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:8px 0 6px;border-bottom:1px solid var(--sw-line);min-width:0}.metric-head strong{font-size:12px;color:var(--widget-accent);overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.metric-head small{color:var(--sw-fg-3);flex:0 0 auto}.metric p{margin:0;color:var(--sw-fg-2);overflow-wrap:anywhere}.metric :deep(.time-chart){min-width:0;max-width:100%;overflow:hidden}.empty{min-height:180px;display:grid;place-items:center}
</style>
