// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.apache.skywalking.apm.agent.core.boot.PluginConfig;
import java.util.Collections;
import java.util.List;

public final class EventPluginConfig {
    public static class Plugin {
        @PluginConfig(root = EventPluginConfig.class)
        public static class Springevent {
            public static boolean ACTIVE = true;
            public static boolean TRACE_PUBLISH = true;
            public static boolean TRACE_LISTENER = true;
            public static boolean TRACE_TRANSACTIONAL = true;
            public static boolean TRACE_TRANSACTIONAL_DISPATCH = false;
            public static boolean TRACE_ONLY_ACTIVE = false;
            public static boolean LOG_EXCEPTION_DETAILS = false;
            public static List<String> INCLUDE_PACKAGES = Collections.emptyList();
            public static List<String> EXCLUDE_PACKAGES = Collections.singletonList("org.springframework.");
            public static List<String> LISTENER_INCLUDE_PACKAGES = Collections.emptyList();
            public static List<String> LISTENER_EXCLUDE_PACKAGES = Collections.singletonList("org.springframework.");
        }
    }

    private EventPluginConfig() {
    }

    // These switches are startup-only. AgentClassLoader initializes @PluginConfig
    // for both enhancement definitions and application-side interceptors.
    static boolean publishEnabled() {
        return Plugin.Springevent.ACTIVE && Plugin.Springevent.TRACE_PUBLISH;
    }

    static boolean transactionalEnabled() {
        return Plugin.Springevent.ACTIVE && Plugin.Springevent.TRACE_TRANSACTIONAL;
    }

    static boolean listenerEnabled() {
        return Plugin.Springevent.ACTIVE && Plugin.Springevent.TRACE_LISTENER;
    }

    static boolean transactionalDispatchEnabled() {
        return Plugin.Springevent.ACTIVE && Plugin.Springevent.TRACE_TRANSACTIONAL
            && Plugin.Springevent.TRACE_TRANSACTIONAL_DISPATCH;
    }

    static boolean dispatchEnabled() {
        return listenerEnabled() || transactionalDispatchEnabled();
    }

    static boolean metadataEnabled() {
        return dispatchEnabled() || transactionalEnabled();
    }

    static boolean accepts(String eventType) {
        return accepts(eventType, Filters.INCLUDE, Filters.EXCLUDE);
    }

    static boolean acceptsListener(String listener) {
        return accepts(listener, Filters.LISTENER_INCLUDE, Filters.LISTENER_EXCLUDE);
    }

    private static boolean accepts(String name, String[] include, String[] exclude) {
        for (String prefix : exclude) {
            if (name.startsWith(prefix)) return false;
        }
        if (include.length == 0) return true;
        for (String prefix : include) {
            if (name.startsWith(prefix)) return true;
        }
        return false;
    }

    private static class Filters {
        static final String[] INCLUDE = prefixes(Plugin.Springevent.INCLUDE_PACKAGES);
        static final String[] EXCLUDE = prefixes(Plugin.Springevent.EXCLUDE_PACKAGES);
        static final String[] LISTENER_INCLUDE = prefixes(Plugin.Springevent.LISTENER_INCLUDE_PACKAGES);
        static final String[] LISTENER_EXCLUDE = prefixes(Plugin.Springevent.LISTENER_EXCLUDE_PACKAGES);
    }

    private static String[] prefixes(List<String> value) {
        return value.stream().filter(java.util.Objects::nonNull)
            .map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
    }
}
