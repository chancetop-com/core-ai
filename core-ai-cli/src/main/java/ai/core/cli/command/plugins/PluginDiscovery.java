package ai.core.cli.command.plugins;

import ai.core.cli.plugin.PluginManifestLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Discovers and loads plugin manifests from plugin directories.
 */
public class PluginDiscovery {

    private static final String[] PLUGIN_DIRS = {
        ".core-ai/plugins",
        System.getProperty("user.home") + "/.core-ai/plugins"
    };

    /**
     * Scans all plugin directories for plugins.
     */
    public List<PluginEntry> scanPlugins() {
        var result = new ArrayList<PluginEntry>();
        for (String dir : PLUGIN_DIRS) {
            var path = Path.of(dir);
            if (!Files.isDirectory(path)) continue;
            try (var stream = Files.list(path)) {
                stream.filter(Files::isDirectory)
                      .sorted()
                      .forEach(p -> {
                          var manifest = loadPluginManifest(p);
                          if (manifest != null) {
                              result.add(new PluginEntry(
                                  manifest.name(),
                                  p,
                                  manifest.version(),
                                  manifest.description()
                              ));
                          }
                      });
            } catch (IOException ignored) {
                // skip unreadable directories
            }
        }
        return result;
    }

    public PluginManifest loadPluginManifest(Path pluginDir) {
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
        } catch (RuntimeException e) {
            return null;
        }
    }

    public record PluginEntry(String name, Path path, String version, String description) { }

    public record PluginManifest(String name, String version, String description, String author, String license) { }
}
