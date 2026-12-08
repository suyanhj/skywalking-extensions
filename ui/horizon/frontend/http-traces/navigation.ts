// SPDX-License-Identifier: Apache-2.0
import type {LayerDef,LayerMenuRow} from '@skywalking-horizon-ui/api-client';
import {entryOf} from '@/utils/layerRoute';
export function httpTraceMenuRows(layer:Pick<LayerDef,'key'>,rows:LayerMenuRow[],allowed:boolean):LayerMenuRow[]{
  if(!allowed||entryOf(layer).layer!=='general'||rows.some(r=>r.path==='http-traces'))return rows;
  const i=rows.findIndex(r=>r.path==='trace');
  if(i<0)return rows;
  return [...rows.slice(0,i+1),{path:'http-traces',icon:'trace',name:'HTTP 慢请求'},...rows.slice(i+1)];
}
