package ai.core.cli.hook;

import ai.core.agent.hook.HookConfig;
import ai.core.cli.plugin.PluginManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads and merges plugin and workspace declarative hook configurations for the CLI.
 *
 * @author Stephen
 */
final class CliHookConfigLoader {
    private static final Logger LOGGER = LoggerFactory.getLogger(CliHookConfigLoader.class);

    static HookConfig loadAll(Path workspace, PluginManager pluginManager) {
        var sources = new ArrayList<HookConfig>();
        if (pluginManager != null) {
            for (var plugin : pluginManager.getLoadedPlugins()) {
                var pluginName = plugin.manifest().name();
                if (pluginManager.isDisabled(pluginName)) {
                    LOGGER.debug("Skipping disabled plugin hooks: {}", pluginName);
                    continue;
                }
                var hooksFile = plugin.dir().resolve("hooks").resolve("hooks.json");
                if (Files.isRegularFile(hooksFile)) {
                    parseFile(hooksFile, plugin.dir(), pluginName, sources);
                }
            }
        }
        if (workspace != null) {
            var userHooksFile = workspace.resolve(".core-ai").resolve("hooks.json");
            if (Files.isRegularFile(userHooksFile)) {
                parseFile(userHooksFile, workspace, null, sources);
            }
        }
        return HookConfig.merge(sources);
    }

    static HookConfig parseConfig(String json, Path baseDir, String pluginName) throws IOException {
        return HookConfig.parse(json, baseDir, pluginName);
    }

    private static void parseFile(Path file, Path baseDir, String pluginName, List<HookConfig> target) {
        try {
            var content = Files.readString(file, StandardCharsets.UTF_8);
            target.add(HookConfig.parse(content, baseDir, pluginName));
            LOGGER.debug("Loaded hooks from {}", pluginName != null ? "plugin " + pluginName : file);
        } catch (IOException e) {
            LOGGER.warn("Failed to load hooks from {}: {}", file, e.getMessage());
        }
    }

    private CliHookConfigLoader() {
    }
}
