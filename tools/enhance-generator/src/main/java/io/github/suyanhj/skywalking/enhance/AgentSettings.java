// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.enhance;

import java.io.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.lang.reflect.Method;
import java.util.*;
import java.util.jar.*;
import java.util.stream.Stream;

/** Resolve the target Agent's settings without starting the Agent or loading business classes. */
final class AgentSettings {
    static final String ORDINARY = "extensions-spring-event";
    static final String TRANSACTIONAL = "extensions-spring-transactional-event";
    final boolean ordinary, transactional;

    AgentSettings(boolean ordinary, boolean transactional) {
        this.ordinary = ordinary;
        this.transactional = transactional;
    }

    static AgentSettings read(Path home, String agentOptions) throws Exception {
        home = home.toAbsolutePath().normalize();
        Path jar = home.resolve("skywalking-agent.jar");
        if (!Files.isRegularFile(jar)) throw new IOException("Target Agent JAR missing: " + jar);
        String specified = System.getProperty("skywalking_config", "");
        Path config = specified.isEmpty() ? home.resolve("config/agent.config") : Paths.get(specified);
        Properties settings = new Properties();
        try (Reader reader = Files.newBufferedReader(config, StandardCharsets.UTF_8)) {
            settings.load(reader);
        }
        // Use the target distribution's official placeholder resolver, not a second implementation.
        // No premain, plugin class initialization or business class loading.
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            Class<?> type = Class.forName("org.apache.skywalking.apm.util.PropertyPlaceholderHelper", true, loader);
            Object helper = type.getField("INSTANCE").get(null);
            Method resolve = type.getMethod("replacePlaceholders", String.class, Properties.class);
            for (String key : settings.stringPropertyNames()) {
                settings.setProperty(key, (String) resolve.invoke(helper, settings.getProperty(key), settings));
            }
        } catch (ReflectiveOperationException | LinkageError ex) {
            throw new IllegalArgumentException("Cannot resolve target Agent configuration using its official resolver; verify Agent compatibility.");
        }
        for (String key : System.getProperties().stringPropertyNames()) {
            if (key.startsWith("skywalking."))
                settings.setProperty(key.substring("skywalking.".length()), System.getProperty(key));
        }
        applyAgentOptions(settings, agentOptions);
        Set<String> mounted = mountedDefinitions(home, settings);
        AgentSettings result = coverage(settings, mounted);
        System.out.printf("Target Agent config: %s; Event listener coverage: ordinary=%s, transactional=%s%n",
            config.toAbsolutePath().normalize(), result.ordinary, result.transactional);
        return result;
    }

    static AgentSettings coverage(Properties settings, Set<String> mounted) {
        Set<String> excluded = new HashSet<>(Arrays.asList(
            checked(settings, "plugin.exclude_plugins", "").toLowerCase(Locale.ROOT).split(",")));
        boolean active = flag(settings, "plugin.springevent.active");
        return new AgentSettings(
            active && flag(settings, "plugin.springevent.trace_listener")
                && mounted.contains(ORDINARY) && !excluded.contains(ORDINARY),
            active && flag(settings, "plugin.springevent.trace_transactional")
                && mounted.contains(TRANSACTIONAL) && !excluded.contains(TRANSACTIONAL));
    }

    private static boolean flag(Properties settings, String key) {
        String value = checked(settings, key, "true");
        if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value))
            throw new IllegalArgumentException("Expected true/false in target Agent setting: " + key);
        return Boolean.parseBoolean(value);
    }

    private static String checked(Properties settings, String key, String fallback) {
        String value = settings.getProperty(key, fallback);
        if (value.contains("${")) throw new IllegalArgumentException("Unresolved target Agent setting: " + key);
        return value;
    }

    private static Set<String> mountedDefinitions(Path home, Properties settings) throws IOException {
        Set<String> names = new HashSet<>();
        String mounts = checked(settings, "plugin.mount", "plugins,activations");
        if (mounts.trim().isEmpty()) return names;
        for (String mount : mounts.split(",")) {
            if (mount.trim().isEmpty()) continue;
            Path dir = new File(home.toFile(), mount).toPath();
            if (!Files.exists(dir)) continue;
            if (!Files.isDirectory(dir)) throw new IOException("Invalid Agent plugin mount: " + dir);
            try (Stream<Path> files = Files.list(dir)) {
                for (Iterator<Path> it = files.iterator(); it.hasNext();) {
                    Path path = it.next();
                    if (!path.getFileName().toString().endsWith(".jar")) continue;
                    try (JarFile jar = new JarFile(path.toFile())) {
                        JarEntry def = jar.getJarEntry("skywalking-plugin.def");
                        if (def == null) continue;
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                            jar.getInputStream(def), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                                int eq = line.indexOf('=');
                                if (eq > 0) names.add(line.substring(0, eq));
                            }
                        }
                    }
                }
            }
        }
        return names;
    }

    /** Same key/value and quoted-comma convention as the 9.6.0 agent options. */
    static void applyAgentOptions(Properties settings, String options) {
        if (options == null || options.isEmpty()) return;
        StringBuilder part = new StringBuilder();
        List<String> terms = new ArrayList<>();
        boolean quoted = false;
        for (char ch : options.trim().replaceAll("^,+|,+$", "").toCharArray()) {
            if (ch == '\'' || ch == '"') quoted = !quoted;
            else if (ch == '=' && !quoted) { terms.add(part.toString()); part.setLength(0); }
            else if (ch == ',' && !quoted) {
                terms.add(part.toString()); part.setLength(0);
                addOption(settings, terms); terms.clear();
            } else part.append(ch);
        }
        if (quoted) throw new IllegalArgumentException("Unclosed quote in Agent options");
        terms.add(part.toString());
        addOption(settings, terms);
    }

    private static void addOption(Properties settings, List<String> terms) {
        if (terms.size() != 2 || terms.get(0).isEmpty())
            throw new IllegalArgumentException("Invalid Agent option; expected key=value");
        settings.setProperty(terms.get(0), terms.get(1));
    }
}
