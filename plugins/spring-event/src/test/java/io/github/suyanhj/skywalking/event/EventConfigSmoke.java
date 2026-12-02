// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractTracingSpan;
import org.apache.skywalking.apm.network.language.agent.v3.SpanObject;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

public final class EventConfigSmoke {
    static class AllowedEvent extends ApplicationEvent {
        AllowedEvent() { super("synthetic"); }
    }
    static class BlockedEvent extends ApplicationEvent {
        BlockedEvent() { super("synthetic"); }
    }

    static class SelectedListener implements ApplicationListener<ApplicationEvent> {
        String op;
        @Override public void onApplicationEvent(ApplicationEvent event) {
            op = ContextManager.activeSpan().getOperationName();
        }
    }
    static class OtherListener extends SelectedListener { }
    static class SelectedExcluded extends SelectedListener { }

    public static void main(String[] args) {
        String mode = args[0];
        if (mode.startsWith("errors-")) {
            boolean details = mode.equals("errors-details");
            checkError(new IllegalArgumentException("synthetic-private-value"), false, details);
            checkError(new IllegalStateException("synthetic-private-value"), true, details);
            System.exit(0);
        }
        if ("active-only".equals(mode) || "standalone".equals(mode)) {
            activeOnly("active-only".equals(mode));
            System.exit(0);
        }
        if ("transaction-dispatch".equals(mode) || "transaction-no-dispatch".equals(mode)) {
            transactionDispatch("transaction-dispatch".equals(mode));
            System.exit(0);
        }
        if ("listener-filters".equals(mode)) {
            listenerFilters();
            System.exit(0);
        }
        if ("disabled".equals(mode) || "publish".equals(mode) || "publish-only".equals(mode)
                || "filters".equals(mode)) {
            checkEnhancement(mode);
        }
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        AtomicReference<String> op = new AtomicReference<>();
        bus.addApplicationListener((ApplicationListener<ApplicationEvent>) event ->
            op.set(ContextManager.activeSpan().getOperationName()));
        try (AnnotationConfigApplicationContext source = new AnnotationConfigApplicationContext()) {
            ContextManager.createLocalSpan("config/parent");
            try {
                bus.multicastEvent(new AllowedEvent());
                String expected = "filters".equals(mode) ? "SpringEvent/listener/" :
                    ("publish".equals(mode) || "publish-only".equals(mode)) ? "SpringEvent/publish/" : "config/parent";
                check(op.get(), expected);
                bus.multicastEvent(new BlockedEvent());
                check(op.get(), ("publish".equals(mode) || "publish-only".equals(mode)) ? "SpringEvent/publish/" : "config/parent");
                bus.multicastEvent(new ContextRefreshedEvent(source));
                // Explicit empty exclusion must override the built-in framework exclusion.
                check(op.get(), "filters".equals(mode) ? "SpringEvent/listener/" : "config/parent");
                check(ContextManager.activeSpan().getOperationName(), "config/parent");
            } finally {
                ContextManager.stopSpan();
            }
        }
        if (ContextManager.isActive()) throw new AssertionError("context leaked");
        System.out.println("Event config " + mode + " passed");
        System.exit(0);
    }

    private static void checkEnhancement(String mode) {
        boolean publish = mode.startsWith("publish");
        boolean listener = "filters".equals(mode);
        checkOriginal(SimpleApplicationEventMulticaster.class, "multicastEvent", publish);
        checkOriginal(SimpleApplicationEventMulticaster.class, "doInvokeListener", listener);
        if ("disabled".equals(mode) || "publish-only".equals(mode)) {
            Class<?> adapter = org.springframework.context.event.ApplicationListenerMethodAdapter.class;
            checkOriginal(adapter, "processEvent", false);
            if (org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance.class
                    .isAssignableFrom(adapter)) throw new AssertionError("Disabled adapter still enhanced");
        }
    }

    private static void checkOriginal(Class<?> type, String method, boolean expected) {
        boolean found = java.util.Arrays.stream(type.getDeclaredMethods())
            .anyMatch(m -> m.getName().startsWith("$sw$original$" + method + "$"));
        if (found != expected) throw new AssertionError("Unexpected enhancement: " + type + "#" + method
            + ", expected=" + expected + ", found=" + found);
    }

    private static void checkError(RuntimeException failure, boolean expectedError, boolean details) {
        AtomicReference<AbstractTracingSpan> publish = new AtomicReference<>();
        AtomicReference<AbstractTracingSpan> listener = new AtomicReference<>();
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster() {
            @Override protected void invokeListener(ApplicationListener<?> target, ApplicationEvent event) {
                publish.set((AbstractTracingSpan) ContextManager.activeSpan());
                super.invokeListener(target, event);
            }
        };
        bus.addApplicationListener((ApplicationListener<AllowedEvent>) event -> {
            listener.set((AbstractTracingSpan) ContextManager.activeSpan());
            throw failure;
        });
        ContextManager.createLocalSpan("config/errors");
        try {
            bus.multicastEvent(new AllowedEvent());
            throw new AssertionError("listener exception missing");
        } catch (RuntimeException actual) {
            if (actual != failure) throw actual;
            if (listener.get() == publish.get()) throw new AssertionError("listener span missing");
            for (AbstractTracingSpan span : new AbstractTracingSpan[]{publish.get(), listener.get()}) {
                SpanObject.Builder data = span.transform();
                if (data.getIsError() != expectedError) throw new AssertionError("incorrect error status");
                if (details != data.toString().contains(failure.getMessage())) throw new AssertionError("error details");
                if (!details && (data.getLogsCount() != 0 || data.getTagsList().stream().noneMatch(
                        tag -> tag.getKey().equals("error.kind") && tag.getValue().equals(failure.getClass().getName())))) {
                    throw new AssertionError("expected only the exception type");
                }
            }
        } finally {
            ContextManager.stopSpan();
        }
    }

    private static void activeOnly(boolean onlyActive) {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        AtomicReference<String> op = new AtomicReference<>();
        bus.addApplicationListener((ApplicationListener<ApplicationEvent>) event ->
            op.set(ContextManager.isActive() ? ContextManager.activeSpan().getOperationName() : "inactive"));
        bus.multicastEvent(new AllowedEvent());
        check(op.get(), onlyActive ? "inactive" : "SpringEvent/listener/");
        if (ContextManager.isActive()) throw new AssertionError("standalone context leaked");
        ContextManager.createLocalSpan("config/parent");
        try {
            bus.multicastEvent(new AllowedEvent());
            check(op.get(), "SpringEvent/listener/");
            check(ContextManager.activeSpan().getOperationName(), "config/parent");
        } finally {
            ContextManager.stopSpan();
        }
        if (ContextManager.isActive()) throw new AssertionError("active context leaked");
        activeOnlyFailure();
        activeOnlyAsyncCapability();
    }

    private static void activeOnlyAsyncCapability() {
        try {
            ApplicationListener.class.getMethod("supportsAsyncExecution");
        } catch (NoSuchMethodException olderSpring) {
            return;
        }
        AtomicBoolean executorUsed = new AtomicBoolean();
        AtomicBoolean listenerCalled = new AtomicBoolean();
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        bus.setTaskExecutor(task -> {
            executorUsed.set(true);
            task.run();
        });
        bus.addApplicationListener(new ApplicationListener<AllowedEvent>() {
            @Override
            public void onApplicationEvent(AllowedEvent event) {
                listenerCalled.set(true);
            }

            // Introduced by Spring 6.1; intentionally no @Override for Spring 5.x compilation.
            public boolean supportsAsyncExecution() {
                return false;
            }
        });
        ContextManager.createLocalSpan("config/parent-async-capability");
        try {
            bus.multicastEvent(new AllowedEvent());
            if (!listenerCalled.get()) throw new AssertionError("sync-only listener was not invoked");
            if (executorUsed.get()) throw new AssertionError("wrapper changed supportsAsyncExecution=false");
        } finally {
            ContextManager.stopSpan();
        }
        if (ContextManager.isActive()) throw new AssertionError("async capability context leaked");
    }

    private static void activeOnlyFailure() {
        AtomicReference<AbstractTracingSpan> listenerSpan = new AtomicReference<>();
        AtomicReference<Throwable> caught = new AtomicReference<>();
        IllegalStateException expected = new IllegalStateException("active-only listener failure");
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        bus.addApplicationListener((ApplicationListener<AllowedEvent>) event -> {
            listenerSpan.set((AbstractTracingSpan) ContextManager.activeSpan());
            throw expected;
        });
        bus.setErrorHandler(caught::set);
        ContextManager.createLocalSpan("config/parent-error");
        try {
            bus.multicastEvent(new AllowedEvent());
            if (caught.get() != expected) throw new AssertionError("active-only listener exception changed");
            AbstractTracingSpan span = listenerSpan.get();
            if (span == null) throw new AssertionError("active-only listener span missing on exception");
            SpanObject.Builder data = span.transform();
            if (!data.getIsError()) throw new AssertionError("active-only listener error status missing");
            if (data.getTagsList().stream().noneMatch(tag ->
                    "error.kind".equals(tag.getKey()) && IllegalStateException.class.getName().equals(tag.getValue()))) {
                throw new AssertionError("active-only listener error tag missing");
            }
            check(ContextManager.activeSpan().getOperationName(), "config/parent-error");
        } finally {
            ContextManager.stopSpan();
        }
        if (ContextManager.isActive()) throw new AssertionError("active-only exception context leaked");
    }

    public static class TransactionListener {
        @org.springframework.transaction.event.TransactionalEventListener
        public void handle(AllowedEvent event) {
            throw new AssertionError("No transaction: listener must not execute");
        }
    }

    private static void transactionDispatch(boolean dispatch) {
        try (AnnotationConfigApplicationContext app = new AnnotationConfigApplicationContext()) {
            app.registerBean(org.springframework.transaction.event.TransactionalEventListenerFactory.class);
            app.registerBean(TransactionListener.class);
            app.refresh();
            int parent = ContextManager.createLocalSpan("config/parent").getSpanId();
            try {
                app.publishEvent(new AllowedEvent());
                int next = ContextManager.createLocalSpan("config/next").getSpanId();
                ContextManager.stopSpan();
                if (next - parent != (dispatch ? 3 : 2)) {
                    throw new AssertionError("Unexpected transaction dispatch span count: " + (next - parent - 1));
                }
                check(ContextManager.activeSpan().getOperationName(), "config/parent");
            } finally {
                ContextManager.stopSpan();
            }
        }
        if (ContextManager.isActive()) throw new AssertionError("transaction dispatch leaked");
    }

    private static void listenerFilters() {
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        SelectedListener selected = new SelectedListener();
        OtherListener other = new OtherListener();
        SelectedExcluded excluded = new SelectedExcluded();
        bus.addApplicationListener(selected);
        bus.addApplicationListener(other);
        bus.addApplicationListener(excluded);
        ContextManager.createLocalSpan("config/parent");
        try {
            bus.multicastEvent(new AllowedEvent());
            check(selected.op, "SpringEvent/listener/");
            check(other.op, "SpringEvent/publish/");
            check(excluded.op, "SpringEvent/publish/");
            check(ContextManager.activeSpan().getOperationName(), "config/parent");
        } finally {
            ContextManager.stopSpan();
        }
        if (ContextManager.isActive()) throw new AssertionError("context leaked");
    }

    private static void check(String value, String prefix) {
        if (value == null || !value.startsWith(prefix)) {
            throw new AssertionError("Expected " + prefix + " but got " + value);
        }
    }
}
