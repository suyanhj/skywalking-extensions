// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.event;

import org.apache.skywalking.apm.agent.core.boot.PluginConfig;

public final class EventPluginConfig {
    public static class Plugin {
        @PluginConfig(root = EventPluginConfig.class)
        public static class Springevent {
            public static boolean ACTIVE = true;
            public static boolean TRACE_PUBLISH = true;
            public static boolean TRACE_LISTENER = true;
            public static boolean TRACE_TRANSACTIONAL = true;
            public static String INCLUDE_PACKAGES = "";
            public static String EXCLUDE_PACKAGES = "org.springframework.";
        }
    }

    private EventPluginConfig() {
    }

    static boolean accepts(String eventType) {
        for (String prefix : Filters.EXCLUDE) {
            if (eventType.startsWith(prefix)) return false;
        }
        if (Filters.INCLUDE.length == 0) return true;
        for (String prefix : Filters.INCLUDE) {
            if (eventType.startsWith(prefix)) return true;
        }
        return false;
    }

    private static class Filters {
        static final String[] INCLUDE = prefixes(Plugin.Springevent.INCLUDE_PACKAGES);
        static final String[] EXCLUDE = prefixes(Plugin.Springevent.EXCLUDE_PACKAGES);
    }

    private static String[] prefixes(String value) {
        return java.util.Arrays.stream(value.split(","))
            .map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
    }
}
