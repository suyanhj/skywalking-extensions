// SPDX-License-Identifier: Apache-2.0
export interface Preset {
  name:string;layer:string;serviceId:string;minutes:5|15|30|60;limit:20|60|100;
  order:'BY_START_TIME'|'BY_DURATION';method:string;state:'ALL'|'SUCCESS'|'ERROR';min:number|null;max:number|null;
}
const str=(v:unknown,n:number)=>typeof v==='string'&&v.length>0&&v.length<=n?v:null;
const number=(v:unknown)=>typeof v==='number'&&Number.isFinite(v)&&v>=0?v:null;
export function parsePreset(value:unknown):Preset|null{
  if(!value||typeof value!=='object')return null;
  const x=value as Record<string,unknown>;
  const name=str(x.name,80),layer=str(x.layer,512),serviceId=str(x.serviceId,512);
  if(!name||!layer||!serviceId)return null;
  if(x.minutes!==5&&x.minutes!==15&&x.minutes!==30&&x.minutes!==60)return null;
  if(x.limit!==20&&x.limit!==60&&x.limit!==100)return null;
  if(x.order!=='BY_START_TIME'&&x.order!=='BY_DURATION')return null;
  const method=typeof x.method==='string'&&/^(|GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS|CONNECT|TRACE)$/.test(x.method)?x.method:'';
  const state=x.state==='SUCCESS'||x.state==='ERROR'?x.state:'ALL';
  const min=number(x.min),max=number(x.max);
  if(min!==null&&max!==null&&min>max)return null;
  return {name,layer,serviceId,minutes:x.minutes,limit:x.limit,order:x.order,method,state,min,max};
}
export function readPresets(raw:string|null):Preset[]{
  try{const rows:unknown=JSON.parse(raw??'[]');if(!Array.isArray(rows))return [];
    return rows.slice(0,20).flatMap(row=>{const p=parsePreset(row);return p?[p]:[];});
  }catch{return [];}
}
export const presetKey=(username:string,provider:string)=>'horizon:http-presets:v1:'+encodeURIComponent(JSON.stringify([username,provider]));
