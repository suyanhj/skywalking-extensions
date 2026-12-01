// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.TracingContext;
import org.apache.skywalking.apm.agent.core.context.TracingContextListener;
import org.apache.skywalking.apm.agent.core.context.trace.TraceSegment;
import org.apache.skywalking.apm.network.language.agent.v3.SegmentObject;
import org.apache.skywalking.apm.network.language.agent.v3.SpanObject;

/** Actual official plugin, no OAP or additional test framework. */
public final class EnhanceSmoke {
    public static void main(String[] args) {
        Thread owner = Thread.currentThread();
        AtomicReference<TraceSegment> captured = new AtomicReference<>();
        TracingContextListener listener = segment -> {
            if (Thread.currentThread() == owner) captured.set(segment);
        };
        TracingContext.ListenerManager.add(listener);
        int parentId = ContextManager.createLocalSpan("smoke/enhance").getSpanId();
        try {
            String result = new DemoBusinessProbe().describe(3L, "synthetic",
                Arrays.asList("a", "b"), true, 1, 2);
            check("synthetic:3:2:true:2".equals(result), "business result changed");
            check(ContextManager.activeSpan().getSpanId() == parentId, "parent span lost");
        } finally {
            ContextManager.stopSpan();
            TracingContext.ListenerManager.remove(listener);
        }
        check(!ContextManager.isActive(), "context leaked");
        check(captured.get() != null, "no finished segment");
        SegmentObject segment = captured.get().transform();
        SpanObject span = segment.getSpansList().stream()
            .filter(s -> "Demo/business/describe".equals(s.getOperationName())).findFirst()
            .orElseThrow(() -> new AssertionError("generated instance method was not enhanced"));
        check(segment.getSpansCount() == 2, "unexpected duplicate or missing spans: " + segment.getSpansCount());
        check(span.getParentSpanId() == parentId, "wrong parent span");
        tag(span, "demo.count", "3");
        tag(span, "demo.label", "synthetic");
        tag(span, "demo.active", "true");
        tag(span, "demo.result", "synthetic:3:2:true:2");
        System.out.println("Official generated enhancement and tags passed");
        System.exit(0);
    }

    private static void tag(SpanObject span, String key, String value) {
        check(span.getTagsList().stream().anyMatch(t -> key.equals(t.getKey()) && value.equals(t.getValue())),
            "missing tag " + key + "=" + value);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
