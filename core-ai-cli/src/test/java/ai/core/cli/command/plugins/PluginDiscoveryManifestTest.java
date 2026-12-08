package ai.core.cli.command.plugins;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Conformance tests for Agent Plugins 1.0.0 manifest loading in PluginDiscovery.
 *
 * @author stephen
 */
class PluginDiscoveryManifestTest {
    private static final String SCHEMA_1_0_0 = "https://agent-plugins.org/schemas/1.0.0/plugin.schema.json";

    private final PluginDiscovery discovery = new PluginDiscovery();

    @TempDir
    Path tempDir;

    private Path writeRootManifest(String dirName, String json) throws IOException {
        Path pluginDir = tempDir.resolve(dirName);
        Files.createDirectories(pluginDir);
        Files.writeString(pluginDir.resolve("plugin.json"), json, StandardCharsets.UTF_8);
        return pluginDir;
    }

    private Path writeLegacyManifest(String dirName, String json) throws IOException {
        Path pluginDir = tempDir.resolve(dirName);
        Path legacyDir = pluginDir.resolve(".claude-plugin");
        Files.createDirectories(legacyDir);
        Files.writeString(legacyDir.resolve("plugin.json"), json, StandardCharsets.UTF_8);
        return pluginDir;
    }

    @Test
    void loadsAuthorStringAsIs() throws IOException {
        Path dir = writeRootManifest("author-string", """
                {"$schema": "%s", "name": "my-plugin", "author": "Ada Lovelace"}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace", manifest.author());
    }

    @Test
    void loadsAuthorObjectWithNameOnly() throws IOException {
        Path dir = writeRootManifest("author-name", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": "Ada Lovelace"}}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace", manifest.author());
    }

    @Test
    void loadsAuthorObjectWithNameAndEmail() throws IOException {
        Path dir = writeRootManifest("author-name-email", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": "Ada Lovelace", "email": "ada@example.com"}}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace <ada@example.com>", manifest.author());
    }

    @Test
    void loadsAuthorObjectWithNameAndUrl() throws IOException {
        Path dir = writeRootManifest("author-name-url", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": "Ada Lovelace", "url": "https://ada.example.com"}}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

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
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("Ada Lovelace <ada@example.com> (https://ada.example.com)", manifest.author());
    }

    @Test
    void toleratesAuthorObjectWithNonStringField() throws IOException {
        Path dir = writeRootManifest("author-bad-field", """
                {"$schema": "%s", "name": "my-plugin", "author": {"name": 42}}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("my-plugin", manifest.name());
        assertNull(manifest.author());
    }

    @Test
    void loadsManifestWhenAuthorAbsent() throws IOException {
        Path dir = writeRootManifest("author-absent", """
                {"$schema": "%s", "name": "my-plugin"}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertNull(manifest.author());
    }

    @Test
    void prefersRootManifestOverLegacyManifest() throws IOException {
        Path dir = writeRootManifest("both-manifests", """
                {"$schema": "%s", "name": "my-plugin", "description": "from-root"}
                """.formatted(SCHEMA_1_0_0));
        Path legacyDir = dir.resolve(".claude-plugin");
        Files.createDirectories(legacyDir);
        Files.writeString(legacyDir.resolve("plugin.json"), """
                {"name": "my-plugin", "description": "from-legacy"}
                """, StandardCharsets.UTF_8);

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("from-root", manifest.description());
    }

    @Test
    void fallsBackToLegacyManifestWhenRootAbsent() throws IOException {
        Path dir = writeLegacyManifest("legacy-only", """
                {"name": "legacy-plugin", "description": "from-legacy"}
                """);

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("legacy-plugin", manifest.name());
        assertEquals("from-legacy", manifest.description());
    }

    @Test
    void acceptsSupportedSchema100() throws IOException {
        Path dir = writeRootManifest("schema-100", """
                {"$schema": "%s", "name": "my-plugin"}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("my-plugin", manifest.name());
    }

    @Test
    void acceptsManifestWhenSchemaAbsent() throws IOException {
        Path dir = writeRootManifest("schema-absent", """
                {"name": "my-plugin", "version": "1.0.0"}
                """);

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("my-plugin", manifest.name());
    }

    @Test
    void rejectsUnrecognizedSchemaWithoutThrowing() throws IOException {
        Path dir = writeRootManifest("schema-unsupported", """
                {"$schema": "https://agent-plugins.org/schemas/2.0.0/plugin.schema.json", "name": "my-plugin"}
                """);

        var manifest = discovery.loadPluginManifest(dir);

        assertNull(manifest);
    }

    @Test
    void acceptsValidPluginNames() throws IOException {
        for (String name : List.of("my-plugin", "acme.tools", "lint3r", "a")) {
            Path dir = writeRootManifest("valid-" + name, """
                    {"$schema": "%s", "name": "%s"}
                    """.formatted(SCHEMA_1_0_0, name));

            var manifest = discovery.loadPluginManifest(dir);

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
                    """.formatted(SCHEMA_1_0_0, name));

            var manifest = discovery.loadPluginManifest(dir);

            assertNull(manifest, "expected invalid name to be rejected: " + name);
        }
    }

    @Test
    void rejectsPluginNameExceeding64Characters() throws IOException {
        String longName = "a".repeat(65);
        Path dir = writeRootManifest("too-long-name", """
                {"$schema": "%s", "name": "%s"}
                """.formatted(SCHEMA_1_0_0, longName));

        var manifest = discovery.loadPluginManifest(dir);

        assertNull(manifest);
    }

    @Test
    void rejectsManifestMissingName() throws IOException {
        Path dir = writeRootManifest("missing-name", """
                {"$schema": "%s", "version": "1.0.0"}
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNull(manifest);
    }

    @Test
    void continuesLoadingWhenUnknownTopLevelFieldPresent() throws IOException {
        Path dir = writeRootManifest("unknown-top-level", """
                {
                  "$schema": "%s",
                  "name": "my-plugin",
                  "coreai": {"schemaVersion": 1, "id": "example.my-plugin"}
                }
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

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
                """.formatted(SCHEMA_1_0_0));

        var manifest = discovery.loadPluginManifest(dir);

        assertNotNull(manifest);
        assertEquals("spec-plugin", manifest.name());
        assertEquals("Spec Author <spec@example.com>", manifest.author());
    }
}
