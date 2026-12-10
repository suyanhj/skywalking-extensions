// SPDX-License-Identifier: Apache-2.0
import {describe,it,expect} from 'vitest';
import type {LayerMenuRow} from '@skywalking-horizon-ui/api-client';
import {httpTraceMenuRows} from './navigation';
const rows:LayerMenuRow[]=[{path:'service',icon:'svc'},{path:'trace',icon:'trace'},{path:'logs',icon:'log'}];
describe('layer navigation',()=>{
  it('inserts immediately below native trace for GENERAL only',()=>{
    expect(httpTraceMenuRows({key:'general'},rows,true).map(r=>r.path)).toEqual(['service','trace','http-traces','outbound-traces','logs']);
    expect(httpTraceMenuRows({key:'general/payments'},rows,true)).toHaveLength(5);
    const both=httpTraceMenuRows({key:'general'},rows,true);
    expect(both.filter(r=>['http-traces','outbound-traces'].includes(r.path)).map(r=>r.name)).toEqual(['入站请求分析','出站请求分析']);
    expect(httpTraceMenuRows({key:'general'},both,true)).toBe(both);
    expect(httpTraceMenuRows({key:'mesh'},rows,true)).toBe(rows);
    expect(httpTraceMenuRows({key:'general'},rows,false)).toBe(rows);
    expect(httpTraceMenuRows({key:'general'},rows.slice(0,1),true)).toHaveLength(1);
  });
});
