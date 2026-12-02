// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import java.lang.reflect.Proxy;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.BridgeMethodResolver;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.function.Function;

/** Resolve metadata only; never stringify or serialize event payloads. */
final class EventMetadata {
    private static final String TX_LISTENER = "org.springframework.transaction.event.TransactionalApplicationListener";
    private static final ClassValue<String> CLASS_NAMES = new ClassValue<String>() {
        @Override protected String computeValue(Class<?> type) {
            if (type.isArray()) return get(type.getComponentType()) + "[]";
            return stableClassName(type);
        }
    };

    private EventMetadata() {
    }

    static final class EventType {
        final String name;
        final String operation;
        final boolean accepted;

        EventType(String name) {
            this.name = name;
            this.operation = "SpringEvent/publish/" + name;
            this.accepted = EventPluginConfig.accepts(name);
        }
    }

    private static final ClassValue<EventType> EVENT_TYPES = new ClassValue<EventType>() {
        @Override protected EventType computeValue(Class<?> type) {
            return new EventType(CLASS_NAMES.get(type));
        }
    };

    static EventType event(Object event) {
        if (event == null) return Unknown.EVENT;
        if (event instanceof PayloadApplicationEvent) {
            try {
                Object payload = ((PayloadApplicationEvent<?>) event).getPayload();
                if (payload != null) return EVENT_TYPES.get(payload.getClass());
            } catch (RuntimeException | LinkageError ignored) {
                // Fall back to the event class without affecting dispatch.
            }
        }
        return EVENT_TYPES.get(event.getClass());
    }

    private static class Unknown {
        static final EventType EVENT = new EventType("unknown");
    }

    static String eventType(Object event) {
        return event(event).name;
    }

    private static final String LEGACY_TX = "org.springframework.transaction.event.ApplicationListenerMethodTransactionalAdapter";
    private static final String PROGRAMMATIC_TX = "org.springframework.transaction.event.TransactionalApplicationListenerAdapter";

    static final class Metadata {
        final String listener;
        final String phase;
        final Function<Object, String> phaseReader;
        final boolean accepted;
        final String listenerOperation;
        final String transactionDispatchOperation;
        final String transactionProcessOperation;

        Metadata(String listener, String phase) {
            this(listener, phase, null);
        }

        Metadata(String listener, String phase, Function<Object, String> phaseReader) {
            this.listener = listener;
            this.phase = phase;
            this.phaseReader = phaseReader;
            this.accepted = EventPluginConfig.acceptsListener(listener);
            this.listenerOperation = "SpringEvent/listener/" + listener;
            this.transactionDispatchOperation = "SpringEvent/transactional/dispatch/" + listener;
            this.transactionProcessOperation = "SpringEvent/transactional/process/" + listener;
        }
    }

    private static final ClassValue<Metadata> DIRECT_LISTENERS = new ClassValue<Metadata>() {
        @Override protected Metadata computeValue(Class<?> type) {
            return new Metadata(CLASS_NAMES.get(type) + "#onApplicationEvent", null);
        }
    };

    static void capture(EnhancedInstance instance, Object[] args) {
        Object previous = instance.getSkyWalkingDynamicField();
        if (previous != null && !(previous instanceof Metadata)) return;
        if (args.length == 3 && args[1] instanceof Class && args[2] instanceof Method) {
            Method method = (Method) args[2];
            Class<?> targetClass = (Class<?>) args[1];
            Method target = resolveTarget(method, targetClass);
            String phase = transactional(instance) ? mergedPhase(method) : null;
            instance.setSkyWalkingDynamicField(new Metadata(
                target.getDeclaringClass().getName() + "#" + target.getName(), phase));
        }
    }

    static void captureProgrammatic(EnhancedInstance instance, Object[] args, Function<Object, String> phaseReader) {
        Object previous = instance.getSkyWalkingDynamicField();
        if (previous != null && !(previous instanceof Metadata)) return;
        if (args.length == 1 && args[0] != null) {
            Class<?> target = args[0].getClass();
            String listener = target.isSynthetic() && target.getName().startsWith(TX_LISTENER + "$$Lambda")
                ? "TransactionalApplicationListener#forPayload" : CLASS_NAMES.get(target) + "#onApplicationEvent";
            instance.setSkyWalkingDynamicField(new Metadata(listener, null, phaseReader));
        }
    }

    private static Method resolveTarget(Method method, Class<?> targetClass) {
        try {
            return Proxy.isProxyClass(targetClass) ? BridgeMethodResolver.findBridgedMethod(method)
                : AopUtils.getMostSpecificMethod(method, targetClass);
        } catch (RuntimeException | LinkageError ignored) {
            return method;
        }
    }

    private static String mergedPhase(Method method) {
        try {
            TransactionalEventListener annotation =
                AnnotatedElementUtils.findMergedAnnotation(method, TransactionalEventListener.class);
            return annotation == null ? "unknown" : annotation.phase().name();
        } catch (RuntimeException | LinkageError ignored) {
            return "unknown";
        }
    }

    private static Metadata metadata(Object listener) {
        if (!(listener instanceof EnhancedInstance)) return null;
        Object value = ((EnhancedInstance) listener).getSkyWalkingDynamicField();
        return value instanceof Metadata ? (Metadata) value : null;
    }

    static Metadata listenerMetadata(Object listener) {
        Metadata metadata = metadata(listener);
        if (metadata != null) return metadata;
        // Missing constructor metadata (e.g. another plugin owns the dynamic field):
        // keep a safe framework identity instead of reading private internals.
        return DIRECT_LISTENERS.get(listener.getClass());
    }

    static String listener(Object listener) {
        return listener == null ? "unknown" : listenerMetadata(listener).listener;
    }

    static boolean transactional(Object listener) {
        return listener != null && TRANSACTIONAL.get(listener.getClass());
    }

    private static final ClassValue<Boolean> TRANSACTIONAL = new ClassValue<Boolean>() {
        @Override protected Boolean computeValue(Class<?> listenerClass) {
            for (Class<?> type = listenerClass; type != null; type = type.getSuperclass()) {
                String name = type.getName();
                if ("org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter".equals(name)
                        || LEGACY_TX.equals(name) || PROGRAMMATIC_TX.equals(name)) return true;
            }
            return false;
        }
    };

    static String transactionPhase(Object listener) {
        Metadata metadata = metadata(listener);
        if (metadata == null) return "unknown";
        if (metadata.phase != null) return metadata.phase;
        if (metadata.phaseReader != null) {
            try {
                return metadata.phaseReader.apply(listener);
            } catch (RuntimeException | LinkageError ignored) {
                // Metadata failure must not change dispatch.
            }
        }
        return "unknown";
    }

    private static String stableClassName(Class<?> type) {
        if (Proxy.isProxyClass(type)) {
            for (Class<?> contract : type.getInterfaces()) {
                if (!contract.getName().startsWith("org.springframework.aop.")) {
                    return contract.getName();
                }
            }
            return "java.lang.reflect.Proxy";
        }
        String name = type.getName();
        int generated = name.indexOf("$$");
        return generated >= 0 ? name.substring(0, generated) : name;
    }
}
