// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** Resolve metadata only; never stringify or serialize event payloads. */
final class EventMetadata {
    private static final String PAYLOAD_EVENT = "org.springframework.context.PayloadApplicationEvent";
    private static final String METHOD_ADAPTER = "org.springframework.context.event.ApplicationListenerMethodAdapter";

    private EventMetadata() {
    }

    static String eventType(Object event) {
        if (event == null) {
            return "unknown";
        }
        Class<?> payloadEvent = findClass(event.getClass(), PAYLOAD_EVENT);
        if (payloadEvent != null) {
            try {
                Object payload = payloadEvent.getMethod("getPayload").invoke(event);
                if (payload != null) {
                    return stableClassName(payload.getClass());
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Fall back to the event class without affecting dispatch.
            }
        }
        return stableClassName(event.getClass());
    }

    static String listener(Object listener) {
        if (listener == null) {
            return "unknown";
        }
        Class<?> type = listener.getClass();
        Class<?> adapter = findClass(type, METHOD_ADAPTER);
        if (adapter != null) {
            try {
                Method target = targetMethod(adapter, listener);
                if (target != null) {
                    return target.getDeclaringClass().getName() + "#" + target.getName();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Spring version or module accessibility may differ.
            }
        }
        // Modern programmatic transaction adapters wrap an actual application listener.
        Class<?> programmatic = findClass(type,
            "org.springframework.transaction.event.TransactionalApplicationListenerAdapter");
        if (programmatic != null) {
            try {
                java.lang.reflect.Field field = programmatic.getDeclaredField("targetListener");
                field.setAccessible(true);
                Object target = field.get(listener);
                if (target != null && target != listener) {
                    return stableClassName(target.getClass()) + "#onApplicationEvent";
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Keep the adapter identity if metadata cannot be resolved.
            }
        }
        return stableClassName(type) + "#onApplicationEvent";
    }

    private static Method targetMethod(Class<?> adapter, Object listener) throws ReflectiveOperationException {
        try {
            Method accessor = adapter.getDeclaredMethod("getTargetMethod");
            accessor.setAccessible(true);
            return (Method) accessor.invoke(listener);
        } catch (NoSuchMethodException legacy) {
            // Spring <= 5.2 exposes only the field.
            java.lang.reflect.Field field = adapter.getDeclaredField("targetMethod");
            field.setAccessible(true);
            return (Method) field.get(listener);
        }
    }

    static boolean transactional(Object listener) {
        if (listener == null) return false;
        for (Class<?> type = listener.getClass(); type != null; type = type.getSuperclass()) {
            String name = type.getName();
            if ("org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter".equals(name)
                    || "org.springframework.transaction.event.ApplicationListenerMethodTransactionalAdapter".equals(name)
                    || "org.springframework.transaction.event.TransactionalApplicationListenerAdapter".equals(name)) {
                return true;
            }
        }
        return false;
    }

    static String transactionPhase(Object listener) {
        try {
            Object phase;
            try {
                phase = listener.getClass().getMethod("getTransactionPhase").invoke(listener);
            } catch (NoSuchMethodException legacy) {
                Class<?> type = findClass(listener.getClass(),
                    "org.springframework.transaction.event.ApplicationListenerMethodTransactionalAdapter");
                if (type == null) return "unknown";
                java.lang.reflect.Field field = type.getDeclaredField("annotation");
                field.setAccessible(true);
                java.lang.annotation.Annotation annotation = (java.lang.annotation.Annotation) field.get(listener);
                phase = annotation.annotationType().getMethod("phase").invoke(annotation);
            }
            return phase instanceof Enum ? ((Enum<?>) phase).name() : "unknown";
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return "unknown";
        }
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
