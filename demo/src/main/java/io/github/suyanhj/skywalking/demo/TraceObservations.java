// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.apache.skywalking.apm.toolkit.trace.TraceContext;

/** Demo only: independently observe the trace ID at each actual callback. */
final class TraceObservations {
    private final String requestTrace = TraceContext.traceId();
    private final ConcurrentLinkedQueue<Map<String, Object>> callbacks = new ConcurrentLinkedQueue<>();

    void record(String eventType, String listener) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("eventType", eventType);
        item.put("listener", listener);
        item.put("thread", Thread.currentThread().getName());
        item.put("traceId", TraceContext.traceId());
        callbacks.add(item);
    }

    void appendTo(Map<String, Object> result) {
        List<Map<String, Object>> snapshot = new ArrayList<>(callbacks);
        result.put("traceId", requestTrace);
        result.put("callbacks", snapshot);
        boolean available = valid(requestTrace) && !snapshot.isEmpty();
        boolean same = available;
        for (Map<String, Object> item : snapshot) {
            String id = (String) item.get("traceId");
            available &= valid(id);
            same &= requestTrace.equals(id);
        }
        result.put("traceMatched", available ? same : null);
    }

    private static boolean valid(String id) {
        return id != null && !id.isEmpty() && !"N/A".equals(id) && !"Ignored_Trace".equals(id);
    }
}
