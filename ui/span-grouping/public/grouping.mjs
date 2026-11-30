// SPDX-License-Identifier: Apache-2.0
const keyOf = (segment, span) => JSON.stringify([String(segment), String(span)]);
const groupKey = s => JSON.stringify([s.serviceCode, s.serviceInstanceName, s.component,
    s.endpointName, s.type, s.peer]);
const duration = s => Math.max(0, Number(s.endTime) - Number(s.startTime)) || 0;

/** Non-mutating projection of stored spans. No grouping for unresolved roots. */
export function buildForest(spans) {
    const nodes = spans.map((span, index) => ({span, index, children: [], parent: null, warning: ""}));
    const byId = new Map();
    for (const node of nodes) {
        const key = keyOf(node.span.segmentId, node.span.spanId);
        if (byId.has(key)) byId.set(key, null); // ambiguous identities
        else byId.set(key, node);
    }
    for (const node of nodes) {
        const s = node.span;
        if (byId.get(keyOf(s.segmentId, s.spanId)) !== node) {
            node.warning = "Duplicate span identity";
            continue;
        }
        if (Number(s.parentSpanId) >= 0) {
            node.parent = byId.get(keyOf(s.segmentId, s.parentSpanId)) || null;
            if (!node.parent) node.warning = "Missing or ambiguous parent";
        } else if ((s.refs || []).length) {
            const refs = s.refs;
            const candidates = new Set(refs.map(ref => ref.traceId === s.traceId
                ? byId.get(keyOf(ref.parentSegmentId, ref.parentSpanId)) || null : null));
            if (candidates.size === 1 && !candidates.has(null)) {
                node.parent = candidates.values().next().value;
            } else {
                node.warning = "Unresolved or multiple cross-segment references";
            }
        }
    }
    // Break malformed cycles before constructing children.
    for (const node of nodes) {
        const seen = new Set([node]);
        for (let parent = node.parent; parent; parent = parent.parent) {
            if (seen.has(parent)) {
                node.parent = null;
                node.warning = "Cyclic parent reference";
                break;
            }
            seen.add(parent);
        }
    }
    const roots = [];
    for (const node of nodes) {
        if (node.parent) node.parent.children.push(node);
        else roots.push(node);
    }
    const compare = (a, b) => Number(a.span.startTime) - Number(b.span.startTime) || a.index - b.index;
    roots.sort(compare);
    for (const node of nodes) node.children.sort(compare);
    return roots;
}

export function groupSiblings(nodes, enabled = true) {
    if (!enabled) return nodes.map(node => ({members: [node]}));
    const groups = [];
    for (const node of nodes) {
        const span = node.span;
        const previous = groups[groups.length - 1];
        const eligible = node.parent && !node.warning && span.isError === false;
        if (eligible && previous && previous.key === groupKey(span)
                && previous.members[0].parent === node.parent) {
            previous.members.push(node);
        } else {
            groups.push({key: eligible ? groupKey(span) : null, members: [node]});
        }
    }
    return groups;
}

export function stats(members) {
    let total = 0, min = Infinity, max = 0;
    for (const {span} of members) {
        const ms = duration(span);
        total += ms;
        min = Math.min(min, ms);
        max = Math.max(max, ms);
    }
    return {count: members.length, total, min: members.length ? min : 0, max};
}
