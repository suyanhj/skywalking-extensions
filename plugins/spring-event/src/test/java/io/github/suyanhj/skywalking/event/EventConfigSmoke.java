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
