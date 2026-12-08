package ai.core.cli.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Conformance tests for Agent Plugins 1.0.0 manifest loading and MCP config exposure in PluginManager.
 *
 * @author stephen
 */
class PluginManagerManifestTest {
    private static final String PLUGIN_SCHEMA = "https://agent-plugins.org/schemas/1.0.0/plugin.schema.json";
    private static final String MCP_SCHEMA = "https://agent-plugins.org/schemas/1.0.0/mcp.schema.json";

    @TempDir
    Path tempDir;

    private PluginManager newManager() {
        return new PluginManager(
                tempDir.resolve("config"),
                tempDir.resolve("local-plugins"),
                tempDir.resolve("global-plugins")
        );
    }

    private Path writeRootManifest(String dirName, String json) throws IOException {
        Path pluginDir = tempDir.resolve("local-plugins").resolve(dirName);
        Files.createDirectories(pluginDir);
        Files.writeString(pluginDir.resolve("plugin.json"), json, StandardCharsets.UTF_8);
        return pluginDir;
    }

    private Path writeLegacyManifest(String dirName, String json) throws IOException {
        Path pluginDir = tempDir.resolve("local-plugins").resolve(dirName);
        Path legacyDir = pluginDir.resolve(".claude-plugin");
        Files.createDirectories(legacyDir);
        Files.writeString(legacyDir.resolve("plugin.json"), json, StandardCharsets.UTF_8);
        return pluginDir;
    }

    @Test
    void loadsAuthorStringAsIs() throws IOException {
        Path dir = writeRootManifest("author-string", """
                {"$schema": "%s", "name": "my-plugin", "author": "Ada Lovelace"}
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace", manifest.author());
    }

    @Test
    void loadsAuthorObjectWithNameOnly() throws IOException {
        Path dir = writeRootManifest("author-name", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": "Ada Lovelace"}}
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace", manifest.author());
    }

    @Test
    void loadsAuthorObjectWithNameAndEmail() throws IOException {
        Path dir = writeRootManifest("author-name-email", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": "Ada Lovelace", "email": "ada@example.com"}}
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace <ada@example.com>", manifest.author());
    }

    @Test
    void loadsAuthorObjectWithNameAndUrl() throws IOException {
        Path dir = writeRootManifest("author-name-url", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": "Ada Lovelace", "url": "https://ada.example.com"}}
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace (https://ada.example.com)", manifest.author());
    }

    @Test
    void loadsAuthorObjectWithNameEmailAndUrl() throws IOException {
        Path dir = writeRootManifest("author-all", """
                {
                  "$schema": "%s",
                  "name": "my-plugin",
                  "author": {
                    "name": "Ada Lovelace",
                    "email": "ada@example.com",
                    "url": "https://ada.example.com"
                  }
                }
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace <ada@example.com> (https://ada.example.com)", manifest.author());
    }

    @Test
    void toleratesAuthorObjectWithNonStringField() throws IOException {
        Path dir = writeRootManifest("author-bad-field", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": 42}}
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("my-plugin", manifest.name());
        assertNull(manifest.author());
    }

    @Test
    void loadsManifestWhenAuthorAbsent() throws IOException {
        Path dir = writeRootManifest("author-absent", """
                {"$schema": "%s", "name": "my-plugin"}
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertNull(manifest.author());
    }

    @Test
    void prefersRootManifestOverLegacyManifest() throws IOException {
        Path dir = writeRootManifest("both-manifests", """
                {"$schema": "%s", "name": "my-plugin", "description": "from-root"}
                """.formatted(PLUGIN_SCHEMA));
        Path legacyDir = dir.resolve(".claude-plugin");
        Files.createDirectories(legacyDir);
        Files.writeString(legacyDir.resolve("plugin.json"), """
                {"name": "my-plugin", "description": "from-legacy"}
                """, StandardCharsets.UTF_8);

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("from-root", manifest.description());
    }

    @Test
    void fallsBackToLegacyManifestWhenRootAbsent() throws IOException {
        Path dir = writeLegacyManifest("legacy-only", """
                {"name": "legacy-plugin", "description": "from-legacy"}
                """);

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("legacy-plugin", manifest.name());
        assertEquals("from-legacy", manifest.description());
    }

    @Test
    void acceptsSupportedSchema100() throws IOException {
        Path dir = writeRootManifest("schema-100", """
                {"$schema": "%s", "name": "my-plugin"}
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("my-plugin", manifest.name());
    }

    @Test
    void acceptsManifestWhenSchemaAbsent() throws IOException {
        Path dir = writeRootManifest("schema-absent", """
                {"name": "my-plugin", "version": "1.0.0"}
                """);

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("my-plugin", manifest.name());
    }

    @Test
    void rejectsUnrecognizedSchemaWithoutThrowing() throws IOException {
        Path dir = writeRootManifest("schema-unsupported", """
                {"$schema": "https://agent-plugins.org/schemas/2.0.0/plugin.schema.json", "name": "my-plugin"}
                """);

        var manager = newManager();

        assertNull(manager.loadPluginManifest(dir));
        assertTrue(manager.loadPlugin(dir).isEmpty());
    }

    @Test
    void acceptsValidPluginNames() throws IOException {
        for (String name : List.of("my-plugin", "acme.tools", "lint3r", "a")) {
            Path dir = writeRootManifest("valid-" + name, """
                    {"$schema": "%s", "name": "%s"}
                    """.formatted(PLUGIN_SCHEMA, name));

            var manifest = newManager().loadPluginManifest(dir);

            assertNotNull(manifest, "expected valid name to load: " + name);
            assertEquals(name, manifest.name());
        }
    }

    @Test
    void rejectsInvalidPluginNames() throws IOException {
        int index = 0;
        for (String name : List.of("My-Plugin", "-start", "has--double", "too.many..dots", "")) {
            Path dir = writeRootManifest("invalid-" + index++, """
                    {"$schema": "%s", "name": "%s"}
                    """.formatted(PLUGIN_SCHEMA, name));

            var manifest = newManager().loadPluginManifest(dir);

            assertNull(manifest, "expected invalid name to be rejected: " + name);
        }
    }

    @Test
    void rejectsPluginNameExceeding64Characters() throws IOException {
        String longName = "a".repeat(65);
        Path dir = writeRootManifest("too-long-name", """
                {"$schema": "%s", "name": "%s"}
                """.formatted(PLUGIN_SCHEMA, longName));

        assertNull(newManager().loadPluginManifest(dir));
    }

    @Test
    void rejectsManifestMissingName() throws IOException {
        Path dir = writeRootManifest("missing-name", """
                {"$schema": "%s", "version": "1.0.0"}
                """.formatted(PLUGIN_SCHEMA));

        assertNull(newManager().loadPluginManifest(dir));
    }

    @Test
    void continuesLoadingWhenUnknownTopLevelFieldPresent() throws IOException {
        Path dir = writeRootManifest("unknown-top-level", """
                {
                  "$schema": "%s",
                  "name": "my-plugin",
                  "coreai": {"schemaVersion": 1, "id": "example.my-plugin"}
                }
                """.formatted(PLUGIN_SCHEMA));

        var manifest = newManager().loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("my-plugin", manifest.name());
    }

    @Test
    void specConformantAuthorObjectDoesNotSilentlyDropPlugin() throws IOException {
        Path dir = writeRootManifest("defect1-regression", """
                {
                  "$schema": "%s",
                  "name": "spec-plugin",
                  "version": "1.0.0",
                  "description": "Spec conformant plugin",
                  "author": {"name": "Spec Author", "email": "spec@example.com"}
                }
                """.formatted(PLUGIN_SCHEMA));

        var manager = newManager();
        var loaded = manager.loadPlugin(dir);

        assertTrue(loaded.isPresent());
        assertEquals("spec-plugin", loaded.get().manifest().name());
        assertEquals("Spec Author <spec@example.com>", loaded.get().manifest().author());
    }

    @Test
    void exposesParsedMcpConfigPerLoadedPluginAndDisablesMcpOnSchemaMismatchWithoutDroppingPlugin() throws IOException {
        Path validPlugin = writeRootManifest("mcp-good", """
                {"$schema": "%s", "name": "mcp-good"}
                """.formatted(PLUGIN_SCHEMA));
        Files.writeString(validPlugin.resolve("mcp.json"), """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "docs": {"type": "streamable-http", "url": "https://example.com/mcp"}
                  }
                }
                """.formatted(MCP_SCHEMA), StandardCharsets.UTF_8);

        Path disabledMcpPlugin = writeRootManifest("mcp-bad", """
                {"$schema": "%s", "name": "mcp-bad"}
                """.formatted(PLUGIN_SCHEMA));
        Files.createDirectories(disabledMcpPlugin.resolve("skills"));
        Files.writeString(disabledMcpPlugin.resolve("mcp.json"), """
                {
                  "$schema": "https://agent-plugins.org/schemas/9.0.0/mcp.schema.json",
                  "mcpServers": {}
                }
                """, StandardCharsets.UTF_8);

        var manager = newManager();
        manager.initializeIfNeeded(tempDir.resolve("nonexistent.jar"));

        assertEquals(2, manager.getLoadedPlugins().size());
        var goodConfig = manager.getPluginMcpConfig("mcp-good").orElseThrow();
        assertEquals(1, goodConfig.servers().size());
        assertTrue(goodConfig.problems().isEmpty());
        assertTrue(manager.getPluginMcpConfigs().containsKey("mcp-good"));

        var badConfig = manager.getPluginMcpConfig("mcp-bad").orElseThrow();
        assertTrue(badConfig.isDisabled());
        assertTrue(badConfig.servers().isEmpty());
        assertFalse(badConfig.problems().isEmpty());

        var loadedBad = manager.getLoadedPlugins().stream()
                .filter(p -> "mcp-bad".equals(p.manifest().name()))
                .findFirst()
                .orElseThrow();
        assertTrue(loadedBad.hasComponent(PluginManager.PluginComponent.SKILLS));
        assertFalse(loadedBad.hasComponent(PluginManager.PluginComponent.MCP));
    }
}
