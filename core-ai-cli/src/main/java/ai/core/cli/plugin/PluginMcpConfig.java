package ai.core.cli.plugin;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parse-only reader and validator for Agent Plugins 1.0.0 mcp.json (with legacy .mcp.json fallback).
 * Produces inert validated server definitions and human-readable problem reports without launching processes
 * or opening network connections.
 *
 * @author stephen
 */
public final class PluginMcpConfig {
    public static final String MCP_CONFIG_FILE = "mcp.json";
    public static final String LEGACY_MCP_CONFIG_FILE = ".mcp.json";
    public static final String SUPPORTED_MCP_SCHEMA = "https://agent-plugins.org/schemas/1.0.0/mcp.schema.json";

    private static final Set<String> ALLOWED_TOP_LEVEL_FIELDS = Set.of("$schema", "mcpServers");
    private static final Set<String> ALLOWED_STDIO_FIELDS = Set.of("type", "command", "args", "env", "cwd");
    private static final Set<String> ALLOWED_HTTP_FIELDS = Set.of("type", "url", "headers");

    public static Path resolveConfigFile(Path pluginDir) {
        Path rootFile = pluginDir.resolve(MCP_CONFIG_FILE);
        if (Files.exists(rootFile)) {
            return rootFile;
        }
        Path legacyFile = pluginDir.resolve(LEGACY_MCP_CONFIG_FILE);
        if (Files.exists(legacyFile)) {
            return legacyFile;
        }
        return null;
    }

    public static PluginMcpConfig empty() {
        return new PluginMcpConfig(null, false, false, Map.of(), List.of(), 0);
    }

    public static PluginMcpConfig load(Path pluginDir) {
        Path configFile = resolveConfigFile(pluginDir);
        if (configFile == null) {
            return empty();
        }
        try {
            Path realPluginRoot = pluginDir.toRealPath();
            String content = Files.readString(configFile, StandardCharsets.UTF_8);
            JsonNode root = JsonUtil.OBJECT_MAPPER.readTree(content);
            return parseRoot(configFile, realPluginRoot, root);
        } catch (IOException | RuntimeException e) {
            return disabled(configFile, "Failed to read or parse " + configFile.getFileName() + ": " + e.getMessage());
        }
    }

    private static PluginMcpConfig disabled(Path configFile, String problem) {
        return new PluginMcpConfig(configFile, true, true, Map.of(), List.of(problem), 0);
    }

    private static PluginMcpConfig parseRoot(Path configFile, Path realPluginRoot, JsonNode root) {
        if (root == null || !root.isObject()) {
            return disabled(configFile, configFile.getFileName() + " root must be a JSON object");
        }
        var topLevelProblems = validateTopLevel(root);
        if (!topLevelProblems.isEmpty()) {
            return new PluginMcpConfig(configFile, true, true, Map.of(), topLevelProblems, 0);
        }
        JsonNode serversNode = root.get("mcpServers");
        var servers = new LinkedHashMap<String, ServerEntry>();
        var problems = new ArrayList<String>();
        int skipped = 0;
        for (var entry : serversNode.properties()) {
            String serverName = entry.getKey();
            var parsed = parseServerEntry(serverName, entry.getValue(), realPluginRoot, problems);
            if (parsed != null) {
                servers.put(serverName, parsed);
            } else {
                skipped++;
            }
        }
        return new PluginMcpConfig(configFile, true, false, servers, problems, skipped);
    }

    private static List<String> validateTopLevel(JsonNode root) {
        var problems = new ArrayList<String>();
        var unknown = findUnknownFields(root, ALLOWED_TOP_LEVEL_FIELDS);
        if (!unknown.isEmpty()) {
            problems.add("Unknown top-level field(s) not allowed in MCP config: " + String.join(", ", unknown));
        }
        if (!root.has("$schema")) {
            problems.add("Missing required top-level field '$schema'");
        } else {
            JsonNode schemaNode = root.get("$schema");
            if (!schemaNode.isTextual() || !SUPPORTED_MCP_SCHEMA.equals(schemaNode.asText())) {
                problems.add("Unsupported or invalid MCP '$schema': " + schemaNode);
            }
        }
        if (!root.has("mcpServers")) {
            problems.add("Missing required top-level field 'mcpServers'");
        } else if (!root.get("mcpServers").isObject()) {
            problems.add("Top-level field 'mcpServers' must be a JSON object");
        }
        return problems;
    }

    private static ServerEntry parseServerEntry(String serverName, JsonNode node, Path realPluginRoot, List<String> problems) {
        if (serverName == null || serverName.isBlank()) {
            problems.add("Server name must not be blank");
            return null;
        }
        if (node == null || !node.isObject()) {
            problems.add("Server '" + serverName + "' must be a JSON object");
            return null;
        }
        JsonNode typeNode = node.get("type");
        if (typeNode == null || !typeNode.isTextual()) {
            problems.add("Server '" + serverName + "' is missing required string field 'type'");
            return null;
        }
        ServerType type = ServerType.fromWireValue(typeNode.asText());
        if (type == null) {
            problems.add("Server '" + serverName + "' has unknown type '" + typeNode.asText() + "'");
            return null;
        }
        if (type == ServerType.STDIO) {
            return parseStdioServer(serverName, node, realPluginRoot, problems);
        }
        return parseHttpServer(serverName, type, node, problems);
    }

    private static ServerEntry parseStdioServer(String serverName, JsonNode node, Path realPluginRoot, List<String> problems) {
        var unknown = findUnknownFields(node, ALLOWED_STDIO_FIELDS);
        if (!unknown.isEmpty()) {
            problems.add("Server '" + serverName + "' (stdio) has disallowed field(s): " + String.join(", ", unknown));
            return null;
        }
        JsonNode commandNode = node.get("command");
        if (commandNode == null || !commandNode.isTextual()) {
            problems.add("Server '" + serverName + "' (stdio) is missing required string field 'command'");
            return null;
        }
        var commandResult = PluginMcpPathGuard.resolveCommand(realPluginRoot, commandNode.asText());
        if (!commandResult.valid()) {
            problems.add("Server '" + serverName + "': " + commandResult.error());
            return null;
        }
        var args = parseArgs(serverName, node, realPluginRoot, problems);
        if (args == null) {
            return null;
        }
        var env = parseEnv(serverName, node, realPluginRoot, problems);
        if (env == null) {
            return null;
        }
        String cwd = parseCwd(serverName, node, realPluginRoot, problems);
        if (cwd == null && node.has("cwd")) {
            return null;
        }
        return ServerEntry.stdio(serverName, commandResult.value(), args, env, cwd);
    }

    private static List<String> parseArgs(String serverName, JsonNode node, Path realPluginRoot, List<String> problems) {
        if (!node.has("args")) {
            return List.of();
        }
        JsonNode argsNode = node.get("args");
        if (!argsNode.isArray()) {
            problems.add("Server '" + serverName + "' field 'args' must be an array of strings");
            return null;
        }
        var result = new ArrayList<String>(argsNode.size());
        for (int i = 0; i < argsNode.size(); i++) {
            JsonNode item = argsNode.get(i);
            if (!item.isTextual()) {
                problems.add("Server '" + serverName + "' field 'args[" + i + "]' must be a string");
                return null;
            }
            var expanded = PluginMcpPathGuard.expandValue(realPluginRoot, item.asText(), "'args[" + i + "]'");
            if (!expanded.valid()) {
                problems.add("Server '" + serverName + "': " + expanded.error());
                return null;
            }
            result.add(expanded.value());
        }
        return result;
    }

    private static Map<String, String> parseEnv(String serverName, JsonNode node, Path realPluginRoot, List<String> problems) {
        if (!node.has("env")) {
            return Map.of();
        }
        JsonNode envNode = node.get("env");
        if (!envNode.isObject()) {
            problems.add("Server '" + serverName + "' field 'env' must be an object of strings");
            return null;
        }
        var result = new LinkedHashMap<String, String>();
        for (var entry : envNode.properties()) {
            String key = entry.getKey();
            if (key.contains(PluginMcpPathGuard.PLACEHOLDER_PLUGIN_DATA)) {
                problems.add("Server '" + serverName + "': 'env." + key + "' uses " + PluginMcpPathGuard.PLACEHOLDER_PLUGIN_DATA
                        + ", which is not supported because core-ai does not provide a plugin data directory yet");
                return null;
            }
            JsonNode valueNode = entry.getValue();
            if (!valueNode.isTextual()) {
                problems.add("Server '" + serverName + "' field 'env." + key + "' must be a string");
                return null;
            }
            var expanded = PluginMcpPathGuard.expandValue(realPluginRoot, valueNode.asText(), "'env." + key + "'");
            if (!expanded.valid()) {
                problems.add("Server '" + serverName + "': " + expanded.error());
                return null;
            }
            result.put(key, expanded.value());
        }
        return result;
    }

    private static String parseCwd(String serverName, JsonNode node, Path realPluginRoot, List<String> problems) {
        if (!node.has("cwd")) {
            return null;
        }
        JsonNode cwdNode = node.get("cwd");
        if (!cwdNode.isTextual()) {
            problems.add("Server '" + serverName + "' field 'cwd' must be a string");
            return null;
        }
        var resolved = PluginMcpPathGuard.resolveCwd(realPluginRoot, cwdNode.asText());
        if (!resolved.valid()) {
            problems.add("Server '" + serverName + "': " + resolved.error());
            return null;
        }
        return resolved.value();
    }

    private static ServerEntry parseHttpServer(String serverName, ServerType type, JsonNode node, List<String> problems) {
        var unknown = findUnknownFields(node, ALLOWED_HTTP_FIELDS);
        if (!unknown.isEmpty()) {
            problems.add("Server '" + serverName + "' (" + type.wireValue() + ") has disallowed field(s): " + String.join(", ", unknown));
            return null;
        }
        JsonNode urlNode = node.get("url");
        if (urlNode == null || !urlNode.isTextual()) {
            problems.add("Server '" + serverName + "' (" + type.wireValue() + ") is missing required string field 'url'");
            return null;
        }
        var urlResult = PluginMcpPathGuard.validateHttpUrl(urlNode.asText());
        if (!urlResult.valid()) {
            problems.add("Server '" + serverName + "': " + urlResult.error());
            return null;
        }
        var headers = parseHeaders(serverName, node, problems);
        if (headers == null) {
            return null;
        }
        return ServerEntry.http(serverName, type, urlResult.value(), headers);
    }

    private static Map<String, String> parseHeaders(String serverName, JsonNode node, List<String> problems) {
        if (!node.has("headers")) {
            return Map.of();
        }
        JsonNode headersNode = node.get("headers");
        if (!headersNode.isObject()) {
            problems.add("Server '" + serverName + "' field 'headers' must be an object of strings");
            return null;
        }
        var result = new LinkedHashMap<String, String>();
        for (var entry : headersNode.properties()) {
            JsonNode valueNode = entry.getValue();
            if (!valueNode.isTextual()) {
                problems.add("Server '" + serverName + "' field 'headers." + entry.getKey() + "' must be a string");
                return null;
            }
            result.put(entry.getKey(), valueNode.asText());
        }
        return result;
    }

    private static List<String> findUnknownFields(JsonNode node, Set<String> allowed) {
        var unknown = new ArrayList<String>();
        var fields = node.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!allowed.contains(field)) {
                unknown.add(field);
            }
        }
        Collections.sort(unknown);
        return unknown;
    }

    private final Path sourceFile;
    private final boolean present;
    private final boolean disabled;
    private final Map<String, ServerEntry> servers;
    private final List<String> problems;
    private final int skippedCount;

    private PluginMcpConfig(Path sourceFile, boolean present, boolean disabled,
                            Map<String, ServerEntry> servers, List<String> problems, int skippedCount) {
        this.sourceFile = sourceFile;
        this.present = present;
        this.disabled = disabled;
        this.servers = Collections.unmodifiableMap(new LinkedHashMap<>(servers));
        this.problems = List.copyOf(problems);
        this.skippedCount = skippedCount;
    }

    public Path sourceFile() {
        return sourceFile;
    }

    public boolean isPresent() {
        return present;
    }

    public boolean isDisabled() {
        return disabled;
    }

    public Map<String, ServerEntry> servers() {
        return servers;
    }

    public List<String> problems() {
        return problems;
    }

    public int skippedCount() {
        return skippedCount;
    }

    public enum ServerType {
        STDIO("stdio"),
        STREAMABLE_HTTP("streamable-http"),
        SSE("sse");

        public static ServerType fromWireValue(String value) {
            if ("stdio".equals(value)) {
                return STDIO;
            }
            if ("streamable-http".equals(value)) {
                return STREAMABLE_HTTP;
            }
            if ("sse".equals(value)) {
                return SSE;
            }
            return null;
        }

        private final String wireValue;

        ServerType(String wireValue) {
            this.wireValue = wireValue;
        }

        public String wireValue() {
            return wireValue;
        }
    }

    public static final class ServerEntry {
        static ServerEntry stdio(String name, String command, List<String> args, Map<String, String> env, String cwd) {
            return new ServerEntry(name, command, args, env, cwd);
        }

        static ServerEntry http(String name, ServerType type, String url, Map<String, String> headers) {
            return new ServerEntry(name, type, url, headers);
        }

        private final String name;
        private final ServerType type;
        private final String command;
        private final List<String> args;
        private final Map<String, String> env;
        private final String cwd;
        private final String url;
        private final Map<String, String> headers;

        private ServerEntry(String name, String command, List<String> args, Map<String, String> env, String cwd) {
            this.name = name;
            this.type = ServerType.STDIO;
            this.command = command;
            this.args = args == null ? List.of() : List.copyOf(args);
            this.env = env == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(env));
            this.cwd = cwd;
            this.url = null;
            this.headers = Map.of();
        }

        private ServerEntry(String name, ServerType type, String url, Map<String, String> headers) {
            this.name = name;
            this.type = type;
            this.command = null;
            this.args = List.of();
            this.env = Map.of();
            this.cwd = null;
            this.url = url;
            this.headers = headers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
        }

        public String name() {
            return name;
        }

        public ServerType type() {
            return type;
        }

        public String command() {
            return command;
        }

        public List<String> args() {
            return args;
        }

        public Map<String, String> env() {
            return env;
        }

        public String cwd() {
            return cwd;
        }

        public String url() {
            return url;
        }

        public Map<String, String> headers() {
            return headers;
        }
    }
}
