// SPDX-License-Identifier: Apache-2.0
import {buildForest, groupSiblings, stats} from "./grouping.mjs";
const $ = id => document.getElementById(id);
let roots = [], all = [];
function el(tag, text = "", cls = "") {
    const element = document.createElement(tag);
    element.textContent = text;
    if (cls) element.className = cls;
    return element;
}
function matches(s, query) {
    return !query || [s.endpointName, s.component, s.segmentId, s.spanId, s.serviceCode]
        .some(value => String(value ?? "").toLowerCase().includes(query));
}
function subtreeMatches(node, query) {
    const pending = [node];
    while (pending.length) {
        const current = pending.pop();
        if (matches(current.span, query)) return true;
        for (const child of current.children) pending.push(child);
    }
    return false;
}
function spanNode(node, query) {
    const s = node.span;
    const div = el("div", "", "node");
    const detail = el("details");
    const summary = el("summary", s.endpointName || "(unnamed)", s.isError ? "error" : "");
    if (query && matches(s, query)) summary.classList.add("matched");
    summary.append(el("span", " " + (s.component || s.type) + " · " + stats([node]).total + " ms · #" + s.spanId, "meta"));
    if (node.warning) summary.append(el("span", " · " + node.warning, "warning"));
    detail.append(summary, el("pre", JSON.stringify(s, null, 2)));
    div.append(detail);
    // Children remain attached to their original span, not to a synthetic aggregate.
    renderChildren(div, node.children, query);
    return div;
}
function renderChildren(container, nodes, query) {
    for (const group of groupSiblings(nodes, $("group").checked)) {
        if (group.members.length === 1) {
            container.append(spanNode(group.members[0], query));
        } else {
            const s = group.members[0].span;
            const data = stats(group.members);
            const detail = el("details", "", "group");
            const summary = el("summary", s.endpointName || "(unnamed)");
            summary.append(el("span", "× " + data.count, "badge"),
                el("span", " " + data.total + " ms 累计 · " + data.min + "–" + data.max + " ms", "meta"));
            if (query && group.members.some(n => subtreeMatches(n, query))) {
                detail.open = true;
                summary.classList.add("matched");
            }
            detail.append(summary);
            for (const member of group.members) detail.append(spanNode(member, query));
            container.append(detail);
        }
    }
}
function render() {
    const tree = $("tree");
    tree.replaceChildren();
    const query = $("search").value.trim().toLowerCase();
    renderChildren(tree, roots, query);
    $("status").textContent = "已记录 Span：" + all.length + (query ? " · 匹配：" + all.filter(s => matches(s, query)).length : "") + " · 完整性未知";
}
$("group").addEventListener("change", render);
$("search").addEventListener("input", render);
$("query").addEventListener("submit", async event => {
    event.preventDefault();
    const id = $("trace").value.trim();
    $("status").textContent = "查询中…";
    try {
        const response = await fetch("/demo/traces/" + encodeURIComponent(id));
        if (!response.ok) throw new Error("HTTP " + response.status);
        const data = await response.json();
        if (data.errors?.length) throw new Error(data.errors.map(e => e.message).join("; "));
        if (!Array.isArray(data.data?.queryTrace?.spans)) throw new Error("OAP 未返回 spans");
        all = data.data.queryTrace.spans;
        roots = buildForest(all);
        render();
    } catch (error) {
        all = []; roots = []; $("tree").replaceChildren();
        $("status").textContent = "查询失败：" + error.message;
    }
});
