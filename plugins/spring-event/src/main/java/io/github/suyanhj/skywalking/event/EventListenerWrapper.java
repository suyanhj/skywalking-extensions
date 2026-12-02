// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.AbstractCollection;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import org.apache.skywalking.apm.agent.core.context.ContextManager;
import org.apache.skywalking.apm.agent.core.context.trace.AbstractSpan;
import org.apache.skywalking.apm.agent.core.context.trace.NoopSpan;
import org.apache.skywalking.apm.network.trace.component.ComponentsDefine;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;

/**
 * Lightweight listener decorator used only by TRACE_ONLY_ACTIVE.
 *
 * The wrapper collection is a view over Spring's already-resolved collection:
 * it preserves ordering and keeps listener instances strongly reachable for the
 * duration of dispatch. Cached wrappers hold weak listener references, so the
 * registry does not retain application listeners or their ApplicationContext.
 */
final class EventListenerWrapper implements ApplicationListener<ApplicationEvent> {
    private static final Map<SimpleApplicationEventMulticaster, WrapperRegistry> REGISTRIES =
        new WeakHashMap<SimpleApplicationEventMulticaster, WrapperRegistry>();
    private static final ClassValue<MethodHandle> ASYNC_SUPPORT = new ClassValue<MethodHandle>() {
        @Override
        protected MethodHandle computeValue(Class<?> listenerClass) {
            ClassLoader loader = listenerClass.getClassLoader();
            if (loader == null) {
                loader = ClassLoader.getSystemClassLoader();
            }
            try {
                Class<?> listenerType = Class.forName(
                    "org.springframework.context.ApplicationListener", false, loader);
                try {
                    Method method = listenerType.getMethod("supportsAsyncExecution");
                    return MethodHandles.publicLookup().unreflect(method);
                } catch (NoSuchMethodException ignored) {
                    // Spring versions before 6.1 do not define this optional contract.
                    return MethodHandles.dropArguments(
                        MethodHandles.constant(boolean.class, true), 0, listenerType);
                }
            } catch (ClassNotFoundException error) {
                throw new IllegalStateException("Cannot resolve ApplicationListener API", error);
            } catch (IllegalAccessException error) {
                throw new IllegalStateException("Cannot access ApplicationListener.supportsAsyncExecution", error);
            }
        }
    };

    private final WeakReference<ApplicationListener<?>> delegate;
    private final EventMetadata.Metadata metadata;
    private final boolean transactional;

    private EventListenerWrapper(ApplicationListener<?> delegate, EventMetadata.Metadata metadata,
                                 boolean transactional) {
        this.delegate = new WeakReference<ApplicationListener<?>>(delegate);
        this.metadata = metadata;
        this.transactional = transactional;
    }

    static Collection<ApplicationListener<?>> wrap(SimpleApplicationEventMulticaster multicaster,
                                                    Collection<?> listeners) {
        WrapperRegistry registry;
        synchronized (REGISTRIES) {
            registry = REGISTRIES.get(multicaster);
            if (registry == null) {
                registry = new WrapperRegistry();
                REGISTRIES.put(multicaster, registry);
            }
        }
        return new ListenerCollectionView(listeners, registry);
    }

    /**
     * Spring 6.1+ asks listeners whether they support asynchronous execution.
     * Keep this optional method in the Java 8-compatible common JAR and delegate
     * through a cached interface MethodHandle when the running Spring API has it.
     */
    public boolean supportsAsyncExecution() {
        ApplicationListener<?> target = delegate.get();
        if (target == null) {
            return true;
        }
        MethodHandle handle = ASYNC_SUPPORT.get(target.getClass());
        try {
            return (boolean) handle.invoke(target);
        } catch (Throwable error) {
            EventListenerWrapper.<RuntimeException>throwUnchecked(error);
            return true;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void onApplicationEvent(ApplicationEvent event) {
        ApplicationListener<ApplicationEvent> target =
            (ApplicationListener<ApplicationEvent>) delegate.get();
        if (target == null) {
            return;
        }
        if (!EventInterceptor.canTrace()) {
            target.onApplicationEvent(event);
            return;
        }

        EventMetadata.EventType eventType = EventMetadata.event(event);
        if (!eventType.accepted || !metadata.accepted) {
            target.onApplicationEvent(event);
            return;
        }

        boolean trace = transactional
            ? EventPluginConfig.transactionalDispatchEnabled()
            : EventPluginConfig.listenerEnabled();
        if (!trace) {
            target.onApplicationEvent(event);
            return;
        }

        AbstractSpan span = EventInterceptor.startSpan(
            transactional ? metadata.transactionDispatchOperation : metadata.listenerOperation,
            eventType, metadata,
            transactional ? ComponentsDefine.SPRING_TX : ComponentsDefine.SPRING_ANNOTATION);
        if (span instanceof NoopSpan) {
            try {
                target.onApplicationEvent(event);
            } finally {
                ContextManager.stopSpan(span);
            }
            return;
        }

        try {
            if (transactional) {
                EventInterceptor.tagPhase(span, EventMetadata.transactionPhase(target));
            }
            target.onApplicationEvent(event);
        } catch (Throwable error) {
            EventInterceptor.recordException(span, error);
            EventListenerWrapper.<RuntimeException>throwUnchecked(error);
        } finally {
            ContextManager.stopSpan(span);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwUnchecked(Throwable error) throws T {
        throw (T) error;
    }

    private static final class ListenerCollectionView extends AbstractCollection<ApplicationListener<?>> {
        private final Collection<?> delegates;
        private final WrapperRegistry registry;

        private ListenerCollectionView(Collection<?> delegates, WrapperRegistry registry) {
            this.delegates = delegates;
            this.registry = registry;
        }

        @Override
        public Iterator<ApplicationListener<?>> iterator() {
            final Iterator<?> iterator = delegates.iterator();
            return new Iterator<ApplicationListener<?>>() {
                @Override
                public boolean hasNext() {
                    return iterator.hasNext();
                }

                @Override
                public ApplicationListener<?> next() {
                    return registry.wrap((ApplicationListener<?>) iterator.next());
                }
            };
        }

        @Override
        public int size() {
            return delegates.size();
        }
    }

    private static final class WrapperRegistry {
        private final ReferenceQueue<ApplicationListener<?>> collected = new ReferenceQueue<ApplicationListener<?>>();
        private final Map<IdentityReference, EventListenerWrapper> wrappers =
            new HashMap<IdentityReference, EventListenerWrapper>();

        synchronized ApplicationListener<?> wrap(ApplicationListener<?> listener) {
            if (listener == null || listener instanceof EventListenerWrapper) {
                return listener;
            }
            boolean transactional = EventMetadata.transactional(listener);
            if (transactional ? !EventPluginConfig.transactionalDispatchEnabled()
                    : !EventPluginConfig.listenerEnabled()) {
                return listener;
            }
            EventMetadata.Metadata metadata = EventMetadata.listenerMetadata(listener);
            if (!metadata.accepted) {
                return listener;
            }

            expungeCollected();
            IdentityReference lookup = new IdentityReference(listener, null);
            EventListenerWrapper wrapper = wrappers.get(lookup);
            if (wrapper != null) {
                return wrapper;
            }
            wrapper = new EventListenerWrapper(listener, metadata, transactional);
            wrappers.put(new IdentityReference(listener, collected), wrapper);
            return wrapper;
        }

        private void expungeCollected() {
            IdentityReference reference;
            while ((reference = (IdentityReference) collected.poll()) != null) {
                wrappers.remove(reference);
            }
        }
    }

    private static final class IdentityReference extends WeakReference<ApplicationListener<?>> {
        private final int hash;

        private IdentityReference(ApplicationListener<?> listener,
                                  ReferenceQueue<ApplicationListener<?>> queue) {
            super(listener, queue);
            this.hash = System.identityHashCode(listener);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof IdentityReference)) {
                return false;
            }
            ApplicationListener<?> listener = get();
            return listener != null && listener == ((IdentityReference) other).get();
        }
    }
}
