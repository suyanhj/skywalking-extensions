// SPDX-License-Identifier: Apache-2.0
import type {LayerDef,LayerMenuRow} from '@skywalking-horizon-ui/api-client';
import {entryOf} from '@/utils/layerRoute';
export function httpTraceMenuRows(layer:Pick<LayerDef,'key'>,rows:LayerMenuRow[],allowed:boolean):LayerMenuRow[]{
  if(!allowed||entryOf(layer).layer!=='general')return rows;
  const i=rows.findIndex(r=>r.path==='trace');
  if(i<0)return rows;
  const additions:LayerMenuRow[]=[];
  if(!rows.some(r=>r.path==='http-traces'))additions.push({path:'http-traces',icon:'trace',name:'HTTP 慢请求'});
  if(!rows.some(r=>r.path==='outbound-traces'))additions.push({path:'outbound-traces',icon:'trace',name:'出站请求分析'});
  return additions.length?[...rows.slice(0,i+1),...additions,...rows.slice(i+1)]:rows;
}
