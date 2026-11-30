// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;

/** Runs in a separate JVM with the actual Agent and both plugin JARs installed. */
public final class AgentSmoke {
    private static final class TestEvent extends ApplicationEvent {
        TestEvent() {
            super("synthetic");
        }
    }

    private static final class Probe implements ApplicationListener<TestEvent> {
        volatile String trace;
        volatile String operation;
        volatile boolean invoked;

        @Override
        public void onApplicationEvent(TestEvent event) {
            invoked = true;
            trace = ContextManager.getGlobalTraceId();
            operation = ContextManager.isActive() ? ContextManager.activeSpan().getOperationName() : "";
        }
    }

    public static void main(String[] args) throws Exception {
        sync();
        async();
        failure();
        System.out.println("Spring Event Agent smoke test passed");
        // The official Agent starts background services; the smoke process is disposable.
        System.exit(0);
    }

    private static void sync() {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        Probe listener = new Probe();
        bus.addApplicationListener(listener);
        ContextManager.createLocalSpan("smoke/sync");
        try {
            String trace = ContextManager.getGlobalTraceId();
            bus.multicastEvent(new TestEvent());
            verify(listener, trace);
            check("smoke/sync".equals(ContextManager.activeSpan().getOperationName()), "sync parent lost");
            bus.removeAllListeners();
            bus.multicastEvent(new TestEvent());
            check("smoke/sync".equals(ContextManager.activeSpan().getOperationName()), "empty dispatch leaked span");
        } finally {
            ContextManager.stopSpan();
        }
        check(!ContextManager.isActive(), "sync context leaked");
    }

    private static void async() throws Exception {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Probe listener = new Probe();
        bus.addApplicationListener(listener);
        bus.setTaskExecutor(pool);
        ContextManager.createLocalSpan("smoke/async");
        String trace;
        try {
            trace = ContextManager.getGlobalTraceId();
            bus.multicastEvent(new TestEvent());
            check("smoke/async".equals(ContextManager.activeSpan().getOperationName()), "async parent lost");
        } finally {
            ContextManager.stopSpan();
            pool.shutdown();
        }
        check(pool.awaitTermination(10, TimeUnit.SECONDS), "worker timeout");
        verify(listener, trace);
        check(!ContextManager.isActive(), "async caller context leaked");
    }

    private static void failure() {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        AtomicReference<Throwable> caught = new AtomicReference<>();
        IllegalStateException expected = new IllegalStateException("synthetic listener error");
        bus.addApplicationListener(new ApplicationListener<TestEvent>() {
            @Override
            public void onApplicationEvent(TestEvent event) {
                throw expected;
            }
        });
        bus.setErrorHandler(caught::set);
        ContextManager.createLocalSpan("smoke/error");
        try {
            bus.multicastEvent(new TestEvent());
            check(caught.get() == expected, "listener exception behavior changed");
            check("smoke/error".equals(ContextManager.activeSpan().getOperationName()), "exception leaked span");
        } finally {
            ContextManager.stopSpan();
        }
        check(!ContextManager.isActive(), "error context leaked");
    }

    private static void verify(Probe listener, String trace) {
        check(listener.invoked, "listener not called");
        check(trace != null && !"N/A".equals(trace) && !trace.isEmpty(), "no real trace ID");
        check(trace.equals(listener.trace), "trace ID not propagated: " + listener.trace);
        check(("SpringEvent/listener/" + Probe.class.getName() + "#onApplicationEvent")
            .equals(listener.operation), "listener span missing: " + listener.operation);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
