<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed,onMounted,onBeforeUnmount,ref,watch } from 'vue';
import * as echarts from 'echarts';
import type { MetricCard } from './metrics';
const props=defineProps<{card:MetricCard;startMs:number;endMs:number;responseStart:number;responseEnd:number}>();
const host=ref<HTMLDivElement|null>(null);
const hasData=computed(()=>props.card.series.length>0);
let chart:echarts.ECharts|null=null,observer:ResizeObserver|null=null;
function render(){
  if(!chart)return;
  const first=Math.floor(props.startMs/60000)*60000,last=Math.max(first+60000,Math.ceil(props.endMs/60000)*60000);
  const begin=Math.max(first,props.responseStart),end=Math.min(last,props.responseEnd);
  const option:echarts.EChartsOption={
    animation:false,
    tooltip:{trigger:'axis',renderMode:'richText'},
    legend:{show:props.card.series.length>1,type:'scroll'},
    grid:{left:48,right:18,top:32,bottom:28},
    xAxis:{type:'time',min:first,max:last},
    yAxis:{type:'value',name:props.card.spec.unit,scale:true},
    series:props.card.series.map((s,i)=>({
      name:s.name,type:'line',data:s.points,showSymbol:true,symbolSize:4,connectNulls:false,
      ...(i===0?{
        markLine:{silent:true,symbol:'none',label:{show:false},data:[{xAxis:props.responseStart},{xAxis:props.responseEnd}]},
        ...(begin<end?{markArea:{silent:true,itemStyle:{opacity:0.12},data:[[{xAxis:begin},{xAxis:end}]]}}:{}),
      }:{}),
    })),
  };
  chart.setOption(option,true);
}
onMounted(()=>{if(!host.value)return;chart=echarts.init(host.value);observer=new ResizeObserver(()=>chart?.resize());observer.observe(host.value);render();});
watch(()=>[props.card,props.startMs,props.endMs,props.responseStart,props.responseEnd],render);
onBeforeUnmount(()=>{observer?.disconnect();chart?.dispose();});
</script>
<template>
  <article class="metric">
    <strong>{{card.spec.title}}</strong>
    <small>{{card.spec.expression}} · {{card.spec.unit}}</small>
    <p v-if="card.error" role="status">{{card.error}}</p>
    <p v-if="!hasData&&!card.error">未返回有效指标样本（不代表 0）</p>
    <div v-show="hasData" ref="host" class="metric-chart" />
  </article>
</template>
<style scoped>
.metric{border:1px solid var(--sw-line-2);border-radius:6px;padding:10px;min-width:0;display:grid;gap:5px}.metric small{color:var(--sw-fg-2);overflow-wrap:anywhere}.metric p{color:var(--sw-fg-2);overflow-wrap:anywhere}.metric-chart{height:180px;width:100%}
</style>
