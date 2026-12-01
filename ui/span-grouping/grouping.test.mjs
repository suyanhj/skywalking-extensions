// SPDX-License-Identifier: Apache-2.0
import test from "node:test";
import assert from "node:assert/strict";
import {buildForest, groupSiblings, stats} from "./public/grouping.mjs";

const span = (id, parent, extra = {}) => ({traceId:"trace", segmentId:"a", spanId:id,
    parentSpanId:parent, refs:[], serviceCode:"svc", serviceInstanceName:"inst",
    component:"Jedis", endpointName:"get", type:"Exit", peer:"redis", isError:false,
    startTime:id*10, endTime:id*10+2, ...extra});

test("consecutive siblings fold, errors separate, nested members preserved", () => {
    const spans = [span(0,-1),span(1,0),span(2,0),span(3,0,{isError:true}),
        span(4,0),span(5,0),span(6,2)];
    const before = JSON.stringify(spans);
    const [root] = buildForest(spans);
    const groups = groupSiblings(root.children);
    assert.deepEqual(groups.map(g=>g.members.length),[2,1,2]);
    assert.deepEqual(stats(groups[0].members),{count:2,total:4,min:2,max:2});
    assert.equal(groups[0].members[1].children[0].span.spanId,6);
    assert.equal(groupSiblings(root.children,false).length,5);
    assert.equal(JSON.stringify(spans),before);
});
test("cross-segment references resolve, missing parents and different traces remain roots", () => {
    const ref = {traceId:"trace",parentSegmentId:"a",parentSpanId:0,type:"CROSS_THREAD"};
    const roots = buildForest([span(0,-1),span(0,-1,{segmentId:"b",refs:[ref]}),
        span(0,-1,{segmentId:"c",refs:[{...ref,traceId:"other"}]}),span(7,99)]);
    assert.equal(roots.length,3);
    assert.equal(roots[0].children[0].span.segmentId,"b");
    assert.ok(roots[1].warning);
    assert.ok(roots[2].warning);
    assert.equal(groupSiblings(roots).length,3);
});
test("different peer/instance and cycles never lose spans", () => {
    const [root] = buildForest([span(0,-1),span(1,0),span(2,0,{peer:"other"}),
        span(3,0,{serviceInstanceName:"other"}),span(4,0)]);
    assert.equal(groupSiblings(root.children).length,4);
    const roots = buildForest([span(1,2),span(2,1)]);
    assert.equal(roots.length,1);
    assert.equal(roots[0].children.length,1);
});
