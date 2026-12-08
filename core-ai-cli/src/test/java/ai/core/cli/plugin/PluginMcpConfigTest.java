package ai.core.cli.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests for Agent Plugins 1.0.0 mcp.json parsing, validation, placeholder expansion, and path containment.
 *
 * @author stephen
 */
class PluginMcpConfigTest {
    private static final String MCP_SCHEMA = "https://agent-plugins.org/schemas/1.0.0/mcp.schema.json";

    @TempDir
    Path tempDir;

    private Path createPluginDir(String name, String mcpJson) throws IOException {
        Path pluginDir = tempDir.resolve(name);
        Files.createDirectories(pluginDir);
        Files.writeString(pluginDir.resolve("mcp.json"), mcpJson, StandardCharsets.UTF_8);
        return pluginDir;
    }

    private boolean createOutsideLink(Path linkPath, Path outsideTarget) {
        try {
            Files.createSymbolicLink(linkPath, outsideTarget);
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            return createWindowsJunction(linkPath, outsideTarget);
        }
    }

    private boolean createWindowsJunction(Path linkPath, Path outsideTarget) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("win")) {
            return false;
        }
        try {
            var process = new ProcessBuilder(
                    "cmd", "/c", "mklink", "/J", linkPath.toString(), outsideTarget.toString())
                    .redirectErrorStream(true)
                    .start();
            return process.waitFor() == 0 && Files.exists(linkPath);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    @Test
    void parsesValidStdioServerWithBareCommandArgsAndEnv() throws IOException {
        Path dir = createPluginDir("stdio-bare", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "tools": {
                      "type": "stdio",
                      "command": "npx",
                      "args": ["-y", "@acme/mcp-server"],
                      "env": {"LOG_LEVEL": "info"}
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.isPresent());
        assertFalse(config.isDisabled());
        assertTrue(config.problems().isEmpty());
        assertEquals(0, config.skippedCount());
        var server = config.servers().get("tools");
        assertNotNull(server);
        assertEquals("tools", server.name());
        assertEquals(PluginMcpConfig.ServerType.STDIO, server.type());
        assertEquals("npx", server.command());
        assertEquals(List.of("-y", "@acme/mcp-server"), server.args());
        assertEquals(Map.of("LOG_LEVEL", "info"), server.env());
    }

    @Test
    void parsesValidStdioServerWithRelativeCommandContainedInPluginRoot() throws IOException {
        Path dir = createPluginDir("stdio-relative-cmd", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "local": {
                      "type": "stdio",
                      "command": "./bin/server.sh"
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));
        Files.createDirectories(dir.resolve("bin"));
        Files.writeString(dir.resolve("bin").resolve("server.sh"), "#!/bin/sh\n", StandardCharsets.UTF_8);

        var config = PluginMcpConfig.load(dir);
        Path realRoot = dir.toRealPath();

        assertTrue(config.problems().isEmpty());
        var server = config.servers().get("local");
        assertNotNull(server);
        Path resolvedCommand = Path.of(server.command());
        assertTrue(resolvedCommand.startsWith(realRoot));
        assertEquals(realRoot.resolve("bin").resolve("server.sh"), resolvedCommand);
    }

    @Test
    void expandsPluginRootInStdioArgsEnvAndCwdContainedInPluginRoot() throws IOException {
        Path dir = createPluginDir("stdio-placeholders", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "local": {
                      "type": "stdio",
                      "command": "node",
                      "args": ["${PLUGIN_ROOT}/scripts/server.js", "--config=${PLUGIN_ROOT}/config.json"],
                      "env": {"PLUGIN_HOME": "${PLUGIN_ROOT}", "DATA_FILE": "${PLUGIN_ROOT}/data/index.json"},
                      "cwd": "${PLUGIN_ROOT}/scripts"
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));
        Files.createDirectories(dir.resolve("scripts"));

        var config = PluginMcpConfig.load(dir);
        Path realRoot = dir.toRealPath();

        assertTrue(config.problems().isEmpty());
        var server = config.servers().get("local");
        assertNotNull(server);
        assertEquals(realRoot.resolve("scripts").resolve("server.js").toString(), server.args().get(0));
        assertEquals("--config=" + realRoot.resolve("config.json"), server.args().get(1));
        assertEquals(realRoot.toString(), server.env().get("PLUGIN_HOME"));
        assertEquals(realRoot.resolve("data").resolve("index.json").toString(), server.env().get("DATA_FILE"));
        assertEquals(realRoot.resolve("scripts").toString(), server.cwd());
        assertTrue(Path.of(server.cwd()).startsWith(realRoot));
    }

    @Test
    void skipsServerUsingPluginDataWhileParsingOtherServers() throws IOException {
        Path dir = createPluginDir("plugin-data-skip", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "needs-data-cwd": {
                      "type": "stdio",
                      "command": "node",
                      "cwd": "${PLUGIN_DATA}/work"
                    },
                    "needs-data-arg": {
                      "type": "stdio",
                      "command": "node",
                      "args": ["${PLUGIN_DATA}/cache.db"]
                    },
                    "needs-data-env": {
                      "type": "stdio",
                      "command": "node",
                      "env": {"CACHE_DIR": "${PLUGIN_DATA}"}
                    },
                    "good": {
                      "type": "stdio",
                      "command": "node",
                      "args": ["--version"]
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertEquals(1, config.servers().size());
        assertNotNull(config.servers().get("good"));
        assertEquals(3, config.skippedCount());
        assertEquals(3, config.problems().size());
        assertTrue(config.problems().stream().allMatch(p -> p.contains("${PLUGIN_DATA}") && p.contains("plugin data directory")));
    }

    @Test
    void rejectsPathEscapeInCwdAndPluginRootValues() throws IOException {
        Path dir = createPluginDir("path-escape", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "escape-cwd": {
                      "type": "stdio",
                      "command": "node",
                      "cwd": "./../../outside"
                    },
                    "escape-root-arg": {
                      "type": "stdio",
                      "command": "node",
                      "args": ["${PLUGIN_ROOT}/../escape"]
                    },
                    "escape-root-cwd": {
                      "type": "stdio",
                      "command": "node",
                      "cwd": "${PLUGIN_ROOT}/../escape"
                    },
                    "escape-relative-cmd": {
                      "type": "stdio",
                      "command": "./../outside/bin"
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.servers().isEmpty());
        assertEquals(4, config.skippedCount());
        assertEquals(4, config.problems().size());
    }

    @Test
    void rejectsSymlinkOrJunctionPointingOutsidePluginRoot() throws IOException {
        Path outside = tempDir.resolve("outside-secret");
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("tool.sh"), "#!/bin/sh\n", StandardCharsets.UTF_8);

        Path dir = createPluginDir("symlink-escape", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "linked-cwd": {
                      "type": "stdio",
                      "command": "node",
                      "cwd": "./escape-link"
                    },
                    "linked-arg": {
                      "type": "stdio",
                      "command": "node",
                      "args": ["${PLUGIN_ROOT}/escape-link/tool.sh"]
                    },
                    "linked-cmd": {
                      "type": "stdio",
                      "command": "./escape-link/tool.sh"
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        boolean created = createOutsideLink(dir.resolve("escape-link"), outside);
        assumeTrue(created, "Platform does not permit creating symlinks or junctions in temp dir");

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.servers().isEmpty());
        assertEquals(3, config.skippedCount());
        assertEquals(3, config.problems().size());
    }

    @Test
    void parsesValidStreamableHttpAndSseServersWithHttpsUrl() throws IOException {
        Path dir = createPluginDir("http-https", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "remote": {
                      "type": "streamable-http",
                      "url": "https://api.example.com/mcp",
                      "headers": {"X-Api-Version": "1"}
                    },
                    "events": {
                      "type": "sse",
                      "url": "https://sse.example.com/events"
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.problems().isEmpty());
        assertEquals(2, config.servers().size());
        var remote = config.servers().get("remote");
        assertEquals(PluginMcpConfig.ServerType.STREAMABLE_HTTP, remote.type());
        assertEquals("https://api.example.com/mcp", remote.url());
        assertEquals(Map.of("X-Api-Version", "1"), remote.headers());
        var events = config.servers().get("events");
        assertEquals(PluginMcpConfig.ServerType.SSE, events.type());
        assertEquals("https://sse.example.com/events", events.url());
    }

    @Test
    void validatesHttpUrlSecurityRulesForLoopbackUserinfoAndFragments() throws IOException {
        Path dir = createPluginDir("http-security", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "http-remote": {"type": "streamable-http", "url": "http://example.com/mcp"},
                    "http-localhost": {"type": "streamable-http", "url": "http://localhost:8080/mcp"},
                    "http-ipv4-loopback": {"type": "streamable-http", "url": "http://127.0.0.1:8080/mcp"},
                    "http-ipv6-loopback": {"type": "streamable-http", "url": "http://[::1]:8080/mcp"},
                    "with-userinfo": {"type": "streamable-http", "url": "https://user:pw@example.com/mcp"},
                    "with-fragment": {"type": "streamable-http", "url": "https://example.com/mcp#frag"}
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertEquals(3, config.servers().size());
        assertNotNull(config.servers().get("http-localhost"));
        assertNotNull(config.servers().get("http-ipv4-loopback"));
        assertNotNull(config.servers().get("http-ipv6-loopback"));
        assertEquals(3, config.skippedCount());
        assertEquals(3, config.problems().size());
    }

    @Test
    void doesNotExpandPluginRootInUrlOrHeaders() throws IOException {
        Path dir = createPluginDir("no-http-expansion", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "remote": {
                      "type": "streamable-http",
                      "url": "https://example.com/mcp?root=${PLUGIN_ROOT}",
                      "headers": {
                        "X-Root-${PLUGIN_ROOT}": "${PLUGIN_ROOT}/literal"
                      }
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.problems().isEmpty());
        var remote = config.servers().get("remote");
        assertNotNull(remote);
        assertEquals("https://example.com/mcp?root=${PLUGIN_ROOT}", remote.url());
        assertEquals("${PLUGIN_ROOT}/literal", remote.headers().get("X-Root-${PLUGIN_ROOT}"));
    }

    @Test
    void rejectsCommandContainingPluginRootPlaceholder() throws IOException {
        Path dir = createPluginDir("command-placeholder", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "bad-cmd": {
                      "type": "stdio",
                      "command": "${PLUGIN_ROOT}/bin/server"
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.servers().isEmpty());
        assertEquals(1, config.skippedCount());
        assertEquals(1, config.problems().size());
    }

    @Test
    void skipsUnknownServerTypeWhileParsingOthers() throws IOException {
        Path dir = createPluginDir("unknown-type", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "weird": {"type": "websocket", "url": "wss://example.com"},
                    "ok": {"type": "stdio", "command": "node"}
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertEquals(1, config.servers().size());
        assertNotNull(config.servers().get("ok"));
        assertEquals(1, config.skippedCount());
        assertEquals(1, config.problems().size());
    }

    @Test
    void rejectsFieldsBelongingToAnotherVariant() throws IOException {
        Path dir = createPluginDir("cross-variant-fields", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "stdio-with-url": {
                      "type": "stdio",
                      "command": "node",
                      "url": "https://example.com/mcp"
                    },
                    "http-with-command": {
                      "type": "streamable-http",
                      "url": "https://example.com/mcp",
                      "command": "node"
                    }
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.servers().isEmpty());
        assertEquals(2, config.skippedCount());
        assertEquals(2, config.problems().size());
    }

    @Test
    void rejectsServerEntryMissingType() throws IOException {
        Path dir = createPluginDir("missing-type", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "untyped": {"command": "node"}
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.servers().isEmpty());
        assertEquals(1, config.skippedCount());
        assertEquals(1, config.problems().size());
    }

    @Test
    void acceptsEmptyMcpServersObjectWithNoProblems() throws IOException {
        Path dir = createPluginDir("empty-servers", """
                {"$schema": "%s", "mcpServers": {}}
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.isPresent());
        assertFalse(config.isDisabled());
        assertTrue(config.servers().isEmpty());
        assertTrue(config.problems().isEmpty());
        assertEquals(0, config.skippedCount());
    }

    @Test
    void disablesMcpOnInvalidJsonWithoutThrowing() throws IOException {
        Path dir = createPluginDir("invalid-json", "{ not valid json");

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.isPresent());
        assertTrue(config.isDisabled());
        assertTrue(config.servers().isEmpty());
        assertFalse(config.problems().isEmpty());
    }

    @Test
    void disablesMcpAndRecordsProblemWhenSchemaAbsentBecauseSchemaIsRequiredBySpecB2() throws IOException {
        Path dir = createPluginDir("missing-schema", """
                {
                  "mcpServers": {
                    "docs": {"type": "streamable-http", "url": "https://example.com/mcp"}
                  }
                }
                """);

        var config = PluginMcpConfig.load(dir);

        assertTrue(config.isPresent());
        assertTrue(config.isDisabled());
        assertTrue(config.servers().isEmpty());
        assertTrue(config.problems().stream().anyMatch(p -> p.contains("$schema")));
    }

    @Test
    void prefersRootMcpJsonOverLegacyDotMcpJson() throws IOException {
        Path dir = createPluginDir("both-mcp", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "from-root": {"type": "stdio", "command": "node"}
                  }
                }
                """.formatted(MCP_SCHEMA));
        Files.writeString(dir.resolve(".mcp.json"), """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "from-legacy": {"type": "stdio", "command": "python3"}
                  }
                }
                """.formatted(MCP_SCHEMA), StandardCharsets.UTF_8);

        var config = PluginMcpConfig.load(dir);

        assertEquals(dir.resolve("mcp.json"), config.sourceFile());
        assertEquals(1, config.servers().size());
        assertNotNull(config.servers().get("from-root"));
    }

    @Test
    void fallsBackToLegacyDotMcpJsonWhenRootAbsent() throws IOException {
        Path dir = tempDir.resolve("legacy-mcp-only");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(".mcp.json"), """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "from-legacy": {"type": "stdio", "command": "python3"}
                  }
                }
                """.formatted(MCP_SCHEMA), StandardCharsets.UTF_8);

        var config = PluginMcpConfig.load(dir);

        assertEquals(dir.resolve(".mcp.json"), config.sourceFile());
        assertEquals(1, config.servers().size());
        assertNotNull(config.servers().get("from-legacy"));
    }

    @Test
    void isolatesInvalidServerEntrySoOtherServersStillParse() throws IOException {
        Path dir = createPluginDir("partial-validity", """
                {
                  "$schema": "%s",
                  "mcpServers": {
                    "broken": {"type": "stdio", "command": "node server.js"},
                    "valid-stdio": {"type": "stdio", "command": "node", "args": ["index.js"]},
                    "broken-http": {"type": "streamable-http", "url": "http://remote.example.com/mcp"},
                    "valid-http": {"type": "streamable-http", "url": "https://remote.example.com/mcp"}
                  }
                }
                """.formatted(MCP_SCHEMA));

        var config = PluginMcpConfig.load(dir);

        assertFalse(config.isDisabled());
        assertEquals(2, config.servers().size());
        assertNotNull(config.servers().get("valid-stdio"));
        assertNotNull(config.servers().get("valid-http"));
        assertEquals(2, config.skippedCount());
        assertEquals(2, config.problems().size());
    }
}
