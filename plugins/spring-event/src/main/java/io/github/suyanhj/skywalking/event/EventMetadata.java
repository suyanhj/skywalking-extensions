// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import org.apache.skywalking.apm.agent.core.plugin.interceptor.enhance.EnhancedInstance;
import java.lang.reflect.Proxy;
import org.springframework.context.PayloadApplicationEvent;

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
        final boolean accepted;
        final String listenerOperation;
        final String transactionDispatchOperation;
        final String transactionProcessOperation;

        Metadata(String listener, String phase) {
            this.listener = listener;
            this.phase = phase;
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
        ClassLoader loader = instance.getClass().getClassLoader();
        if (args.length == 3 && args[1] instanceof Class && args[2] instanceof Method) {
            Method method = (Method) args[2];
            Class<?> targetClass = (Class<?>) args[1];
            Method target = resolveTarget(method, targetClass, loader);
            String phase = findClass(instance.getClass(), LEGACY_TX) != null
                ? mergedPhase(method, loader) : null;
            instance.setSkyWalkingDynamicField(new Metadata(
                target.getDeclaringClass().getName() + "#" + target.getName(), phase));
        } else if (args.length == 1 && args[0] != null
                && findClass(instance.getClass(), PROGRAMMATIC_TX) != null) {
            Class<?> target = args[0].getClass();
            // Spring's forPayload factory wraps the Consumer in its own lambda.
            String listener = target.isSynthetic() && target.getName().startsWith(TX_LISTENER + "$$Lambda")
                ? "TransactionalApplicationListener#forPayload" : CLASS_NAMES.get(target) + "#onApplicationEvent";
            instance.setSkyWalkingDynamicField(new Metadata(listener, null));
        }
    }

    private static Method resolveTarget(Method method, Class<?> targetClass, ClassLoader loader) {
        try {
            // Match Spring's constructor resolution through public APIs.
            if (Proxy.isProxyClass(targetClass)) {
                Class<?> resolver = Class.forName("org.springframework.core.BridgeMethodResolver", false, loader);
                return (Method) resolver.getMethod("findBridgedMethod", Method.class).invoke(null, method);
            }
            Class<?> aop = Class.forName("org.springframework.aop.support.AopUtils", false, loader);
            return (Method) aop.getMethod("getMostSpecificMethod", Method.class, Class.class)
                .invoke(null, method, targetClass);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return method;
        }
    }

    private static String mergedPhase(Method method, ClassLoader loader) {
        try {
            // Spring 5.0-5.2 uses merged annotations on the original constructor Method.
            Class<?> annotationType = Class.forName(
                "org.springframework.transaction.event.TransactionalEventListener", false, loader);
            Class<?> utils = Class.forName("org.springframework.core.annotation.AnnotatedElementUtils", false, loader);
            Annotation annotation = (Annotation) utils.getMethod("findMergedAnnotation", AnnotatedElement.class, Class.class)
                .invoke(null, method, annotationType);
            if (annotation != null) {
                Object phase = annotationType.getMethod("phase").invoke(annotation);
                if (phase instanceof Enum) return ((Enum<?>) phase).name();
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Metadata failure must never affect event dispatch.
        }
        return "unknown";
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

    private static final ClassValue<Method> TRANSACTION_PHASE_GETTER = new ClassValue<Method>() {
        @Override protected Method computeValue(Class<?> type) {
            try {
                Class<?> contract = Class.forName(TX_LISTENER, false, type.getClassLoader());
                return contract.isAssignableFrom(type) ? contract.getMethod("getTransactionPhase") : null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return null;
            }
        }
    };

    static String transactionPhase(Object listener) {
        Metadata metadata = metadata(listener);
        if (metadata != null && metadata.phase != null) return metadata.phase;
        try {
            // The public interface is available from Spring 5.3. Programmatic
            // listeners may change their phase after construction.
            Method getter = TRANSACTION_PHASE_GETTER.get(listener.getClass());
            if (getter != null) {
                Object phase = getter.invoke(listener);
                if (phase instanceof Enum) return ((Enum<?>) phase).name();
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Older Spring or unavailable metadata.
        }
        return "unknown";
    }

    private static Class<?> findClass(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().equals(name)) {
                return current;
            }
        }
        return null;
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
