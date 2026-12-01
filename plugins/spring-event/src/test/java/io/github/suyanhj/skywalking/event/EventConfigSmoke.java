// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.util.concurrent.atomic.AtomicReference;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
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
        SimpleApplicationEventMulticaster bus = new SimpleApplicationEventMulticaster();
        AtomicReference<String> op = new AtomicReference<>();
        bus.addApplicationListener((ApplicationListener<ApplicationEvent>) event ->
            op.set(ContextManager.activeSpan().getOperationName()));
        try (AnnotationConfigApplicationContext source = new AnnotationConfigApplicationContext()) {
            ContextManager.createLocalSpan("config/parent");
            try {
                bus.multicastEvent(new AllowedEvent());
                String expected = "filters".equals(mode) ? "SpringEvent/listener/" :
                    "publish".equals(mode) ? "SpringEvent/publish/" : "config/parent";
                check(op.get(), expected);
                bus.multicastEvent(new BlockedEvent());
                check(op.get(), "publish".equals(mode) ? "SpringEvent/publish/" : "config/parent");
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
