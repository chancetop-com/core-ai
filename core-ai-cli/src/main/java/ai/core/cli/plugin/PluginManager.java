package ai.core.cli.plugin;

import ai.core.utils.JsonUtil;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.EnumSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;

/**
* author cyril
* description
* createTime  2026/4/10
**/
@SuppressFBWarnings("MS_EXPOSE_REP")
public final class PluginManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(PluginManager.class);

    public static final String PLUGINS_DIR_NAME = "plugins";
    public static final String DISABLED_PROPERTY = "plugin.disabled";

    public static final String PLUGIN_MANIFEST_DIR = ".claude-plugin";
    public static final String PLUGIN_MANIFEST_FILE = "plugin.json";
    public static final String SKILLS_DIR = "skills";
    public static final String COMMANDS_DIR = "commands";
    public static final String HOOKS_DIR = "hooks";
    public static final String AGENTS_DIR = "agents";

    private static volatile PluginManager instance;

    public static PluginManager getInstance(Path configDir) {
        if (instance == null) {
            synchronized (PluginManager.class) {
                if (instance == null) {
                    instance = new PluginManager(configDir);
                }
            }
        }
        return instance;
    }

    private final Path globalPluginsDir;
    private final Path localPluginsDir;
    private final Path configDir;
    private final Set<String> disabledPlugins;
    private final Map<String, Plugin> pluginCache = new ConcurrentHashMap<>();
    private final Map<String, PluginMcpConfig> pluginMcpConfigs = new ConcurrentHashMap<>();

    /** Ordered list of all loaded plugins (local-first). Populated by initializeIfNeeded. */
    private volatile List<Plugin> loadedPlugins = List.of();

    private PluginManager(Path configDir) {
        this(configDir, Path.of(".core-ai", PLUGINS_DIR_NAME),
                Path.of(System.getProperty("user.home"), ".core-ai", PLUGINS_DIR_NAME));
    }

    PluginManager(Path configDir, Path localPluginsDir, Path globalPluginsDir) {
        this.configDir = configDir;
        this.localPluginsDir = localPluginsDir;
        this.globalPluginsDir = globalPluginsDir;
        this.disabledPlugins = loadDisabledPlugins();
    }


    public void initializeIfNeeded(Path jarPath) {
        updateBundledPlugins(jarPath);
        loadedPlugins = loadAllPlugins();
    }

    public List<Plugin> getLoadedPlugins() {
        return loadedPlugins;
    }

    public Map<String, PluginMcpConfig> getPluginMcpConfigs() {
        return Collections.unmodifiableMap(pluginMcpConfigs);
    }

    public Optional<PluginMcpConfig> getPluginMcpConfig(String pluginName) {
        return Optional.ofNullable(pluginMcpConfigs.get(pluginName));
    }

    public boolean isDisabled(String pluginName) {
        return disabledPlugins.contains(pluginName);
    }


    public List<String[]> getEnabledPluginSkillSources() {
        var sources = new ArrayList<String[]>();
        for (var plugin : loadedPlugins) {
            if (disabledPlugins.contains(plugin.manifest().name())) continue;
            var skillsDir = plugin.dir().resolve(SKILLS_DIR);
            if (Files.isDirectory(skillsDir)) {
                sources.add(new String[]{plugin.manifest().name(), skillsDir.toString()});
            }
        }
        return sources;
    }

    private void updateBundledPlugins(Path jarPath) {
        var bundledPluginNames = getBundledPluginNames(jarPath);
        if (bundledPluginNames.isEmpty()) {
            LOGGER.debug("No plugins found in JAR, skipping update");
            return;
        }

        try {
            Files.createDirectories(globalPluginsDir);
        } catch (IOException e) {
            LOGGER.warn("Failed to create plugins directory: {}", e.getMessage());
            return;
        }

        var updatedPlugins = new ArrayList<String>();
        for (String pluginName : bundledPluginNames) {
            String bundledVersion = getBundledPluginVersion(jarPath, pluginName);
            String installedVersion = getInstalledPluginVersion(globalPluginsDir, pluginName);

            int cmp = VersionComparator.compareVersions(bundledVersion, installedVersion);
            if (cmp == 0 && Files.exists(globalPluginsDir.resolve(pluginName))) {
                LOGGER.debug("Plugin '{}' up to date (version: {}), skipping", pluginName, bundledVersion);
                continue;
            }
            if (cmp < 0) {
                LOGGER.info("Plugin '{}' installed version '{}' is newer than bundled '{}', keeping installed",
                        pluginName, installedVersion, bundledVersion);
                continue;
            }

            LOGGER.info("Updating plugin '{}' from version '{}' to '{}'...",
                    pluginName, installedVersion != null ? installedVersion : "none", bundledVersion);
            Plugin evicted = pluginCache.remove(globalPluginsDir.resolve(pluginName).toString());
            if (evicted != null) {
                pluginMcpConfigs.remove(evicted.manifest().name());
            }
            extractPluginFromJar(jarPath, pluginName, globalPluginsDir);
            updatedPlugins.add(pluginName);
        }

        if (!updatedPlugins.isEmpty()) {
            setExecutablePermissions(globalPluginsDir);
            LOGGER.info("Plugins updated: {}", updatedPlugins);
        }
    }

    private List<Plugin> loadAllPlugins() {
        var plugins = new ArrayList<Plugin>();
        var seen = new HashSet<String>();
        scanDirectory(localPluginsDir, plugins, seen);
        scanDirectory(globalPluginsDir, plugins, seen);
        return Collections.unmodifiableList(plugins);
    }

    private void scanDirectory(Path pluginsDir, List<Plugin> plugins, Set<String> seen) {
        if (!Files.isDirectory(pluginsDir)) return;

        try (var stream = Files.list(pluginsDir)) {
            stream.filter(Files::isDirectory).forEach(dir -> {
                Path fileNamePath = dir.getFileName();
                String name = fileNamePath != null ? fileNamePath.toString() : dir.toString();
                if (seen.add(name)) {
                    loadPlugin(dir).ifPresent(plugins::add);
                }
            });
        } catch (IOException e) {
            LOGGER.warn("Failed to scan plugins directory {}: {}", pluginsDir, e.getMessage());
        }
    }

    Optional<Plugin> loadPlugin(Path dir) {
        String cacheKey = dir.toString();
        Plugin cached = pluginCache.get(cacheKey);
        if (cached != null) {
            return Optional.of(cached);
        }
        var manifest = loadPluginManifest(dir);
        if (manifest == null) return Optional.empty();
        var mcpConfig = PluginMcpConfig.load(dir);
        logMcpSummary(manifest.name(), mcpConfig);
        pluginMcpConfigs.put(manifest.name(), mcpConfig);
        var plugin = new Plugin(dir, manifest, detectComponents(dir, mcpConfig));
        pluginCache.put(cacheKey, plugin);
        return Optional.of(plugin);
    }

    PluginManifest loadPluginManifest(Path pluginDir) {
        try {
            var loaded = PluginManifestLoader.load(pluginDir);
            if (loaded == null) {
                return null;
            }
            return new PluginManifest(
                    loaded.name(),
                    loaded.version(),
                    loaded.description(),
                    loaded.author(),
                    loaded.license()
            );
        } catch (Exception e) {
            LOGGER.warn("Failed to load plugin manifest from {}: {}", pluginDir, e.getMessage());
            return null;
        }
    }

    private void logMcpSummary(String pluginName, PluginMcpConfig mcpConfig) {
        int parsed = mcpConfig.servers().size();
        int skipped = mcpConfig.skippedCount();
        if (mcpConfig.problems().isEmpty()) {
            LOGGER.info("Plugin '{}' MCP config: {} server(s) parsed, {} skipped", pluginName, parsed, skipped);
        } else {
            LOGGER.warn("Plugin '{}' MCP config: {} server(s) parsed, {} skipped; reasons: {}",
                    pluginName, parsed, skipped, String.join("; ", mcpConfig.problems()));
        }
    }

    private Set<PluginComponent> detectComponents(Path pluginDir, PluginMcpConfig mcpConfig) {
        var components = EnumSet.noneOf(PluginComponent.class);
        if (Files.isDirectory(pluginDir.resolve(SKILLS_DIR))) components.add(PluginComponent.SKILLS);
        if (Files.isDirectory(pluginDir.resolve(COMMANDS_DIR))) components.add(PluginComponent.COMMANDS);
        if (Files.isDirectory(pluginDir.resolve(HOOKS_DIR))) components.add(PluginComponent.HOOKS);
        if (Files.isDirectory(pluginDir.resolve(AGENTS_DIR))) components.add(PluginComponent.AGENTS);
        if (mcpConfig.isPresent() && !mcpConfig.isDisabled()) components.add(PluginComponent.MCP);
        if (Files.exists(pluginDir.resolve(".lsp.json"))) components.add(PluginComponent.LSP);
        return components;
    }

    private Set<String> loadDisabledPlugins() {
        var disabled = new HashSet<String>();
        var propsFile = configDir.resolve("agent.properties");
        if (!Files.exists(propsFile)) return disabled;

        try {
            String content = Files.readString(propsFile);
            for (String line : content.split("\\r?\\n")) {
                if (line.startsWith(DISABLED_PROPERTY + "=")) {
                    String value = line.substring(DISABLED_PROPERTY.length() + 1).trim();
                    if (!value.isEmpty()) {
                        for (String name : value.split(",")) {
                            disabled.add(name.trim());
                        }
                    }
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to load disabled plugins: {}", e.getMessage());
        }
        return disabled;
    }

    private String getBundledPluginVersion(Path jarPath, String pluginName) {
        if (!Files.exists(jarPath)) return null;
        String rootManifestPath = PLUGINS_DIR_NAME + "/" + pluginName + "/" + PLUGIN_MANIFEST_FILE;
        String legacyManifestPath = PLUGINS_DIR_NAME + "/" + pluginName + "/" + PLUGIN_MANIFEST_DIR + "/" + PLUGIN_MANIFEST_FILE;
        String legacyVersion = null;

        try (JarInputStream jar = new JarInputStream(Files.newInputStream(jarPath))) {
            JarEntry entry = jar.getNextJarEntry();
            while (entry != null) {
                if (rootManifestPath.equals(entry.getName())) {
                    return readVersionFromJson(new String(jar.readAllBytes(), StandardCharsets.UTF_8));
                }
                if (legacyManifestPath.equals(entry.getName())) {
                    legacyVersion = readVersionFromJson(new String(jar.readAllBytes(), StandardCharsets.UTF_8));
                }
                entry = jar.getNextJarEntry();
            }
        } catch (IOException e) {
            LOGGER.debug("Failed to read bundled plugin version for '{}': {}", pluginName, e.getMessage());
        }
        return legacyVersion;
    }

    private String getInstalledPluginVersion(Path pluginsDir, String pluginName) {
        var manifestFile = PluginManifestLoader.resolveManifestFile(pluginsDir.resolve(pluginName));
        if (manifestFile == null) return null;

        try {
            String content = Files.readString(manifestFile, StandardCharsets.UTF_8);
            return readVersionFromJson(content);
        } catch (Exception e) {
            LOGGER.debug("Failed to read installed plugin version for '{}': {}", pluginName, e.getMessage());
        }
        return null;
    }

    private String readVersionFromJson(String content) {
        try {
            var root = JsonUtil.OBJECT_MAPPER.readTree(content);
            if (root != null && root.isObject() && root.has("version") && root.get("version").isTextual()) {
                return root.get("version").asText();
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private Set<String> getBundledPluginNames(Path jarPath) {
        var pluginNames = new HashSet<String>();
        if (!Files.exists(jarPath)) return pluginNames;

        try (JarInputStream jar = new JarInputStream(Files.newInputStream(jarPath))) {
            JarEntry entry = jar.getNextJarEntry();
            while (entry != null) {
                String name = entry.getName();
                if (name.startsWith(PLUGINS_DIR_NAME + "/") && !PLUGINS_DIR_NAME.equals(name)) {
                    String relative = name.substring((PLUGINS_DIR_NAME + "/").length());
                    int slashIdx = relative.indexOf('/');
                    if (slashIdx > 0) {
                        pluginNames.add(relative.substring(0, slashIdx));
                    }
                }
                entry = jar.getNextJarEntry();
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to read bundled plugins from JAR: {}", e.getMessage());
        }
        return pluginNames;
    }

    private void extractPluginFromJar(Path jarPath, String pluginName, Path pluginsDir) {
        Path targetPluginDir = pluginsDir.resolve(pluginName);
        if (Files.exists(targetPluginDir)) {
            deleteDirectory(targetPluginDir);
        }

        try (JarInputStream jar = new JarInputStream(Files.newInputStream(jarPath))) {
            JarEntry entry = jar.getNextJarEntry();
            String prefix = PLUGINS_DIR_NAME + "/" + pluginName + "/";
            while (entry != null) {
                String name = entry.getName();
                if (name.startsWith(prefix) && !entry.isDirectory()) {
                    extractEntry(jar, entry, pluginName, pluginsDir);
                }
                entry = jar.getNextJarEntry();
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to extract plugin '{}' from JAR: {}", pluginName, e.getMessage());
        }
    }

    private void extractEntry(JarInputStream jar, JarEntry entry, String pluginName, Path pluginsDir) throws IOException {
        String relativePath = entry.getName().substring((PLUGINS_DIR_NAME + "/" + pluginName + "/").length());
        Path targetPath = pluginsDir.resolve(pluginName).resolve(relativePath);
        Path targetParent = targetPath.getParent();
        if (targetParent == null) throw new IOException("No parent for: " + targetPath);
        Files.createDirectories(targetParent);

        try (OutputStream os = Files.newOutputStream(targetPath)) {
            jar.transferTo(os);
        }
    }

    private void deleteDirectory(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(this::deletePathQuietly);
        } catch (IOException e) {
            LOGGER.warn("Failed to delete directory: {}", dir);
        }
    }

    private void deletePathQuietly(Path path) {
        try {
            Files.delete(path);
        } catch (IOException e) {
            LOGGER.warn("Failed to delete: {}", path);
        }
    }

    private void setExecutablePermissions(Path pluginsDir) {
        try (var stream = Files.walk(pluginsDir)) {
            stream.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".sh"))
                  .forEach(p -> p.toFile().setExecutable(true, false));
        } catch (IOException e) {
            LOGGER.warn("Failed to set executable permissions: {}", e.getMessage());
        }
    }

    public record Plugin(Path dir, PluginManifest manifest, Set<PluginComponent> components) {
        public boolean hasComponent(PluginComponent component) {
            return components.contains(component);
        }
    }

    public record PluginManifest(String name, String version, String description, String author, String license) { }
    public enum PluginComponent {
        SKILLS, COMMANDS, HOOKS, AGENTS, MCP, LSP
    }
}
