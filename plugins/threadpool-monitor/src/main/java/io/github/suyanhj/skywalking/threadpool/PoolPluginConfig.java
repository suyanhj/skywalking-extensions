// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.threadpool;

import java.util.Collections;
import java.util.List;
import org.apache.skywalking.apm.agent.core.boot.PluginConfig;

public final class PoolPluginConfig {
    public static class Plugin {
        @PluginConfig(root = PoolPluginConfig.class)
        public static class Springthreadpool {
            public static boolean ACTIVE = true;
            public static boolean COLLECT_WORKER_COUNTS = true;
            public static int MAX_POOLS = 32;
            public static List<String> INCLUDE_NAMES = Collections.emptyList();
            public static List<String> EXCLUDE_NAMES = Collections.emptyList();
        }
    }

    private PoolPluginConfig() {
    }

    static boolean accepts(String name) {
        if (!Plugin.Springthreadpool.ACTIVE || matches(name, Plugin.Springthreadpool.EXCLUDE_NAMES)) return false;
        return Plugin.Springthreadpool.INCLUDE_NAMES.stream().allMatch(s -> s == null || s.trim().isEmpty())
            || matches(name, Plugin.Springthreadpool.INCLUDE_NAMES);
    }

    private static boolean matches(String name, List<String> prefixes) {
        for (String value : prefixes) {
            if (value == null) continue;
            String prefix = value.trim();
            if (!prefix.isEmpty() && name.startsWith(prefix)) return true;
        }
        return false;
    }

    static int limit() {
        // Hard safety bound even if an operator requests an excessive number.
        return Math.max(0, Math.min(128, Plugin.Springthreadpool.MAX_POOLS));
    }
}
