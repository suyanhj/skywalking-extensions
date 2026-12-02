# SPDX-License-Identifier: Apache-2.0
"""Median of independent JVM forks, paired before/after within the same runner."""
import csv
import sys
from collections import defaultdict
from statistics import median

groups = defaultdict(list)
with open(sys.argv[1], newline="") as f:
    for row in csv.DictReader(f):
        groups[row["scenario"], row["mode"], row["revision"]].append(row)

def med(rows, key):
    return median(float(row[key]) for row in rows)

print("# Offline Spring Event benchmark\n")
print("No OAP; same runner and Agent; publisher-thread allocation only. Latency bins: 0.1 us (>=10 ms capped).")
print("\n| Scenario | Mode | Baseline events/s | Before events/s | After events/s | Throughput change | Before B/event | After B/event | Allocation change | Before/after P99 us |")
print("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|")
for scenario, mode, revision in groups:
    if revision != "before":
        continue
    before = groups[scenario, mode, "before"]
    after = groups[scenario, mode, "after"]
    base = groups[scenario, "baseline", "baseline"]
    assert len(before) == len(after) == len(base)
    b, a = med(before, "events_s"), med(after, "events_s")
    bb, ab = med(before, "alloc_B"), med(after, "alloc_B")
    print(f"| {scenario} | {mode} | {med(base,'events_s'):,.0f} | {b:,.0f} | {a:,.0f} | {100*(a/b-1):+.1f}% | {bb:,.0f} | {ab:,.0f} | {100*(ab/bb-1):+.1f}% | {med(before,'p99_us'):.1f}/{med(after,'p99_us'):.1f} |")
print("\nRaw CSV contains every fork, P50/P95/P99 and latency overflow count; hosted-runner variance is expected.")
