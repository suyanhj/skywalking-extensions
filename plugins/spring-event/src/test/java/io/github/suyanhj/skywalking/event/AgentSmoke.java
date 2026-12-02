// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractTracingSpan;
import org.apache.skywalking.apm.network.language.agent.v3.SpanType;
import org.apache.skywalking.apm.network.trace.component.ComponentsDefine;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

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
            verifyComponent(ComponentsDefine.SPRING_ANNOTATION.getId());
            verifyTag("event.type", TestEvent.class.getName());
            verifyTag("event.listener", Probe.class.getName() + "#onApplicationEvent");
        }
    }

    public static void main(String[] args) throws Exception {
        sync();
        ignoredContext();
        async();
        failure();
        transactional();
        check(java.util.Arrays.stream(org.springframework.context.event.ApplicationListenerMethodAdapter.class.getDeclaredMethods())
            .noneMatch(m -> m.getName().startsWith("$sw$original$processEvent$")),
            "ordinary adapter must not have transaction processEvent interception");
        transactionalPayloadFactory();
        annotatedNested();
        annotatedAsync();
        filterFrameworkEvents();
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

    private static void ignoredContext() {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        final int[] calls = {0};
        bus.addApplicationListener((ApplicationListener<ApplicationEvent>) event -> {
            calls[0]++;
            check(ContextManager.getSpanId() == -1, "ignored context replaced");
        });
        // An empty operation name deterministically creates an IgnoredTracerContext.
        org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan parent =
            ContextManager.createLocalSpan("");
        try {
            check(ContextManager.getSpanId() == -1, "expected ignored context");
            bus.multicastEvent(new TestEvent());
            check(calls[0] == 1, "ignored event was not delivered");
            check(ContextManager.activeSpan() == parent, "ignored parent changed");
        } finally {
            ContextManager.stopSpan(parent);
        }
        check(!ContextManager.isActive(), "ignored context leaked");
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

    public static class TransactionProbe {
        int calls;
        int before;
        int rollback;
        int completion;
        int checkedCallbacks;
        String operation;
        String trace;

        @TransactionalEventListener
        public void afterCommit(TestEvent event) {
            calls++;
            operation = ContextManager.activeSpan().getOperationName();
            trace = ContextManager.getGlobalTraceId();
            verifyComponent(ComponentsDefine.SPRING_TX.getId());
            verifyTag("event.transaction_phase", "AFTER_COMMIT");
            verifyTag("event.listener", TransactionProbe.class.getName() + "#afterCommit");
        }

        @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
        public void beforeCommit(TestEvent event) {
            before++;
            checkCallback("beforeCommit");
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
        public void afterRollback(TestEvent event) {
            rollback++;
            checkCallback("afterRollback");
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION)
        public void afterCompletion(TestEvent event) {
            completion++;
            checkCallback("afterCompletion");
        }

        private void checkCallback(String method) {
            verifyComponent(ComponentsDefine.SPRING_TX.getId());
            check(("SpringEvent/transactional/process/" + TransactionProbe.class.getName() + "#" + method)
                .equals(ContextManager.activeSpan().getOperationName()), "callback span missing: " + method);
            verifyTag("event.listener", TransactionProbe.class.getName() + "#" + method);
            verifyTag("event.transaction_phase", "beforeCommit".equals(method) ? "BEFORE_COMMIT" :
                "afterRollback".equals(method) ? "AFTER_ROLLBACK" : "AFTER_COMPLETION");
            checkedCallbacks++;
        }
    }

    private static void transactional() {
        try (AnnotationConfigApplicationContext app = new AnnotationConfigApplicationContext()) {
            app.registerBean(TransactionalEventListenerFactory.class);
            app.registerBean(TransactionProbe.class);
            app.refresh();
            TransactionProbe probe = app.getBean(TransactionProbe.class);
            ContextManager.createLocalSpan("smoke/transaction");
            try {
                String trace = ContextManager.getGlobalTraceId();
                app.publishEvent(new TestEvent());
                check(probe.calls == 0, "transactional listener ran without a transaction");
                // Synthetic Spring transaction synchronization; no database required.
                TransactionSynchronizationManager.setActualTransactionActive(true);
                TransactionSynchronizationManager.initSynchronization();
                try {
                    app.publishEvent(new TestEvent());
                    check(probe.calls == 0, "after-commit listener executed too early");
                    for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                        synchronization.beforeCommit(false);
                    }
                    check(probe.before == 1, "before-commit missing");
                    TransactionSynchronizationUtils.invokeAfterCompletion(
                        TransactionSynchronizationManager.getSynchronizations(), TransactionSynchronization.STATUS_COMMITTED);
                    check(probe.calls == 1 && probe.rollback == 0 && probe.completion == 1, "commit callbacks");
                    check(("SpringEvent/transactional/process/" + TransactionProbe.class.getName() + "#afterCommit")
                        .equals(probe.operation), "actual transactional callback span missing: " + probe.operation);
                    check(trace.equals(probe.trace), "transaction callback trace changed");
                    check("smoke/transaction".equals(ContextManager.activeSpan().getOperationName()),
                        "transaction parent lost");
                } finally {
                    TransactionSynchronizationManager.clearSynchronization();
                    TransactionSynchronizationManager.setActualTransactionActive(false);
                }
                TransactionSynchronizationManager.setActualTransactionActive(true);
                TransactionSynchronizationManager.initSynchronization();
                try {
                    app.publishEvent(new TestEvent());
                    TransactionSynchronizationUtils.invokeAfterCompletion(
                        TransactionSynchronizationManager.getSynchronizations(), TransactionSynchronization.STATUS_ROLLED_BACK);
                    check(probe.calls == 1 && probe.before == 1 && probe.rollback == 1 && probe.completion == 2,
                        "rollback callbacks");
                    check(probe.checkedCallbacks == 4, "not all phase callback spans were validated");
                } finally {
                    TransactionSynchronizationManager.clearSynchronization();
                    TransactionSynchronizationManager.setActualTransactionActive(false);
                }
            } finally {
                ContextManager.stopSpan();
            }
            check(!ContextManager.isActive(), "transaction callback context leaked");
        }
    }

    private static void transactionalPayloadFactory() throws Exception {
        Class<?> contract;
        try {
            contract = Class.forName("org.springframework.transaction.event.TransactionalApplicationListener");
        } catch (ClassNotFoundException beforeSpring53) {
            return;
        }
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Consumer<String> consumer = value -> {
            verifyTag("event.listener", "TransactionalApplicationListener#forPayload");
            verifyTag("event.transaction_phase", "AFTER_COMMIT");
            check("SpringEvent/transactional/process/TransactionalApplicationListener#forPayload"
                .equals(ContextManager.activeSpan().getOperationName()), "missing factory callback span");
            calls.incrementAndGet();
        };
        ApplicationListener<?> listener = (ApplicationListener<?>) contract
            .getMethod("forPayload", java.util.function.Consumer.class).invoke(null, consumer);
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        bus.addApplicationListener(listener);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        try {
            bus.multicastEvent(new org.springframework.context.PayloadApplicationEvent<>(bus, "test"));
            check(calls.get() == 0, "early factory callback");
            TransactionSynchronizationUtils.invokeAfterCompletion(TransactionSynchronizationManager.getSynchronizations(),
                TransactionSynchronization.STATUS_COMMITTED);
            check(calls.get() == 1, "factory callback count");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    public static class NestedProbe {
        static class ChildEvent extends ApplicationEvent {
            ChildEvent(Object source) { super(source); }
        }

        @org.springframework.beans.factory.annotation.Autowired
        private org.springframework.context.ApplicationEventPublisher publisher;

        int parentCalls;
        int childCalls;
        String parentTrace;
        String childTrace;

        @EventListener
        public void parent(TestEvent event) {
            parentCalls++;
            parentTrace = ContextManager.getGlobalTraceId();
            check(("SpringEvent/listener/" + NestedProbe.class.getName() + "#parent")
                .equals(ContextManager.activeSpan().getOperationName()), "business parent listener name missing");
            publisher.publishEvent(new ChildEvent(this));
            check(("SpringEvent/listener/" + NestedProbe.class.getName() + "#parent")
                .equals(ContextManager.activeSpan().getOperationName()), "nested listener leaked context");
        }

        @EventListener
        public void child(ChildEvent event) {
            childCalls++;
            childTrace = ContextManager.getGlobalTraceId();
            check(("SpringEvent/listener/" + NestedProbe.class.getName() + "#child")
                .equals(ContextManager.activeSpan().getOperationName()), "business child listener name missing");
        }
    }

    private static void annotatedNested() {
        try (AnnotationConfigApplicationContext app = new AnnotationConfigApplicationContext()) {
            app.registerBean(NestedProbe.class);
            app.refresh();
            NestedProbe probe = app.getBean(NestedProbe.class);
            ContextManager.createLocalSpan("smoke/nested");
            try {
                String trace = ContextManager.getGlobalTraceId();
                app.publishEvent(new TestEvent());
                check(probe.parentCalls == 1 && probe.childCalls == 1, "nested event call counts");
                check(trace.equals(probe.parentTrace) && trace.equals(probe.childTrace),
                    "nested event trace propagation");
                check("smoke/nested".equals(ContextManager.activeSpan().getOperationName()), "nested parent lost");
            } finally {
                ContextManager.stopSpan();
            }
            check(!ContextManager.isActive(), "nested context leaked");
        }
    }

    public static class AsyncProbe {
        static final CountDownLatch done = new CountDownLatch(1);
        static volatile String trace;
        static volatile Thread thread;

        @Async("smokeExecutor")
        @EventListener
        public void receive(TestEvent event) {
            thread = Thread.currentThread();
            trace = ContextManager.getGlobalTraceId();
            done.countDown();
        }
    }

    @Configuration
    @EnableAsync
    public static class AsyncConfig {
        @Bean
        public ThreadPoolTaskExecutor smokeExecutor() {
            ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
            pool.setThreadNamePrefix("AsyncEventSmoke-");
            pool.setCorePoolSize(1);
            pool.setMaxPoolSize(1);
            return pool;
        }

        @Bean
        public AsyncProbe asyncProbe() {
            return new AsyncProbe();
        }
    }

    private static void annotatedAsync() throws Exception {
        try (AnnotationConfigApplicationContext app = new AnnotationConfigApplicationContext(AsyncConfig.class)) {
            ContextManager.createLocalSpan("smoke/annotated-async");
            try {
                String trace = ContextManager.getGlobalTraceId();
                app.publishEvent(new TestEvent());
                check(AsyncProbe.done.await(10, TimeUnit.SECONDS), "annotated async listener not executed");
                check(AsyncProbe.thread != Thread.currentThread(), "annotated listener not async");
                check(trace.equals(AsyncProbe.trace), "official async propagation failed: " + AsyncProbe.trace);
                check("smoke/annotated-async".equals(ContextManager.activeSpan().getOperationName()), "async parent lost");
            } finally {
                ContextManager.stopSpan();
            }
        }
    }

    private static void filterFrameworkEvents() {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        AtomicReference<String> observed = new AtomicReference<>();
        bus.addApplicationListener((ApplicationListener<ApplicationEvent>) event ->
            observed.set(ContextManager.activeSpan().getOperationName()));
        try (AnnotationConfigApplicationContext source = new AnnotationConfigApplicationContext()) {
            ContextManager.createLocalSpan("smoke/filter");
            try {
                bus.multicastEvent(new org.springframework.context.event.ContextRefreshedEvent(source));
                check("smoke/filter".equals(observed.get()), "framework event should be excluded");
            } finally {
                ContextManager.stopSpan();
            }
        }
    }

    private static void verify(Probe listener, String trace) {
        check(listener.invoked, "listener not called");
        check(trace != null && !"N/A".equals(trace) && !trace.isEmpty(), "no real trace ID");
        check(trace.equals(listener.trace), "trace ID not propagated: " + listener.trace);
        check(("SpringEvent/listener/" + Probe.class.getName() + "#onApplicationEvent")
            .equals(listener.operation), "listener span missing: " + listener.operation);
    }

    private static void verifyComponent(int component) {
        org.apache.skywalking.apm.network.language.agent.v3.SpanObject.Builder span =
            ((AbstractTracingSpan) ContextManager.activeSpan()).transform();
        check(span.getComponentId() == component && span.getSpanType() == SpanType.Local,
            "wrong event component or span type");
    }

    private static void verifyTag(String key, String value) {
        org.apache.skywalking.apm.network.language.agent.v3.SpanObject.Builder span =
            ((AbstractTracingSpan) ContextManager.activeSpan()).transform();
        check(span.getTagsList().stream().anyMatch(tag -> key.equals(tag.getKey()) && value.equals(tag.getValue())),
            "missing span tag " + key + "=" + value);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
