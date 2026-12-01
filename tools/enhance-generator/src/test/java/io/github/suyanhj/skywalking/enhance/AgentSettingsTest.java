// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.enhance;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AgentSettingsTest {
    private final Set<String> installed = new HashSet<>(Arrays.asList(AgentSettings.ORDINARY, AgentSettings.TRANSACTIONAL));

    @Test public void installedAndEnabled() {
        AgentSettings coverage = AgentSettings.coverage(new Properties(), installed);
        assertTrue(coverage.ordinary);
        assertTrue(coverage.transactional);
        coverage = AgentSettings.coverage(new Properties(), Collections.emptySet());
        assertFalse(coverage.ordinary);
        assertFalse(coverage.transactional);
    }

    @Test public void actualSwitchesAndExcludedPlugins() {
        Properties config = new Properties();
        config.setProperty("plugin.springevent.trace_listener", "false");
        AgentSettings coverage = AgentSettings.coverage(config, installed);
        assertFalse(coverage.ordinary);
        assertTrue(coverage.transactional);
        config.setProperty("plugin.springevent.trace_listener", "true");
        config.setProperty("plugin.exclude_plugins", AgentSettings.TRANSACTIONAL.toUpperCase(Locale.ROOT));
        coverage = AgentSettings.coverage(config, installed);
        assertTrue(coverage.ordinary);
        assertFalse(coverage.transactional);
        config.setProperty("plugin.springevent.active", "false");
        coverage = AgentSettings.coverage(config, installed);
        assertFalse(coverage.ordinary);
        assertFalse(coverage.transactional);
    }

    @Test public void agentOptionsOverrideConfig() {
        Properties config = new Properties();
        config.setProperty("plugin.springevent.active", "false");
        AgentSettings.applyAgentOptions(config,
            "plugin.springevent.active=true,plugin.exclude_plugins='extensions-spring-event,other'");
        AgentSettings coverage = AgentSettings.coverage(config, installed);
        assertFalse(coverage.ordinary);
        assertTrue(coverage.transactional);
    }
}
