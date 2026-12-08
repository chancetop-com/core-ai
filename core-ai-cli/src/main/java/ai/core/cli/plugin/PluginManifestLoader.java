package ai.core.cli.plugin;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;

/**
 * Shared Agent Plugins 1.0.0 manifest loader and validator used by both PluginManager and PluginDiscovery.
 *
 * @author stephen
 */
public final class PluginManifestLoader {
    public static final String PLUGIN_MANIFEST_FILE = "plugin.json";
    public static final String LEGACY_MANIFEST_DIR = ".claude-plugin";
    public static final String SUPPORTED_PLUGIN_SCHEMA = "https://agent-plugins.org/schemas/1.0.0/plugin.schema.json";

    private static final Logger LOGGER = LoggerFactory.getLogger(PluginManifestLoader.class);
    private static final int MAX_NAME_LENGTH = 64;
    private static final Set<String> KNOWN_TOP_LEVEL_FIELDS = Set.of(
            "$schema",
            "name",
            "version",
            "description",
            "author",
            "homepage",
            "repository",
            "license",
            "keywords",
            "extensions"
    );

    public static Path resolveManifestFile(Path pluginDir) {
        Path rootManifest = pluginDir.resolve(PLUGIN_MANIFEST_FILE);
        if (Files.exists(rootManifest)) {
            return rootManifest;
        }
        Path legacyManifest = pluginDir.resolve(LEGACY_MANIFEST_DIR).resolve(PLUGIN_MANIFEST_FILE);
        if (Files.exists(legacyManifest)) {
            return legacyManifest;
        }
        return null;
    }

    public static LoadedManifest load(Path pluginDir) {
        Path manifestFile = resolveManifestFile(pluginDir);
        if (manifestFile == null) {
            return null;
        }
        try {
            String content = Files.readString(manifestFile, StandardCharsets.UTF_8);
            JsonNode root = JsonUtil.OBJECT_MAPPER.readTree(content);
            if (root == null || !root.isObject()) {
                LOGGER.warn("Rejecting plugin manifest {}: root must be a JSON object", manifestFile);
                return null;
            }
            if (!validateSchema(root, manifestFile)) {
                return null;
            }
            String name = validateName(root, manifestFile);
            if (name == null) {
                return null;
            }
            warnUnknownTopLevelFields(root, manifestFile);
            String version = optionalString(root, "version", manifestFile);
            String description = optionalString(root, "description", manifestFile);
            String author = normalizeAuthor(root.get("author"), manifestFile);
            String license = optionalString(root, "license", manifestFile);
            return new LoadedManifest(name, version, description, author, license);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Failed to load plugin manifest from {}: {}", manifestFile, e.getMessage());
            return null;
        }
    }

    private static boolean validateSchema(JsonNode root, Path manifestFile) {
        if (!root.has("$schema")) {
            LOGGER.debug("Plugin manifest {} omits $schema; accepting for legacy compatibility", manifestFile);
            return true;
        }
        JsonNode schemaNode = root.get("$schema");
        if (!schemaNode.isTextual()) {
            LOGGER.warn("Rejecting plugin manifest {}: unsupported non-string $schema value {}", manifestFile, schemaNode);
            return false;
        }
        String schema = schemaNode.asText();
        if (!SUPPORTED_PLUGIN_SCHEMA.equals(schema)) {
            LOGGER.warn("Rejecting plugin manifest {}: unsupported $schema '{}'", manifestFile, schema);
            return false;
        }
        return true;
    }

    private static String validateName(JsonNode root, Path manifestFile) {
        JsonNode nameNode = root.get("name");
        if (nameNode == null || nameNode.isNull()) {
            LOGGER.warn("Rejecting plugin manifest {}: missing required 'name' field", manifestFile);
            return null;
        }
        if (!nameNode.isTextual()) {
            LOGGER.warn("Rejecting plugin manifest {}: 'name' must be a string", manifestFile);
            return null;
        }
        String name = nameNode.asText();
        String violation = findNameViolation(name);
        if (violation != null) {
            LOGGER.warn("Rejecting plugin manifest {}: invalid 'name' '{}': {}", manifestFile, name, violation);
            return null;
        }
        return name;
    }

    private static String findNameViolation(String name) {
        if (name.isBlank()) {
            return "name must not be empty or blank";
        }
        if (name.length() > MAX_NAME_LENGTH) {
            return "name length " + name.length() + " exceeds maximum of " + MAX_NAME_LENGTH;
        }
        if (!isAlphanumeric(name.charAt(0)) || !isAlphanumeric(name.charAt(name.length() - 1))) {
            return "name must start and end with a lowercase ASCII letter or digit";
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!isAllowedNameChar(c)) {
                return "name contains disallowed character '" + c + "' (only a-z, 0-9, '-', '.' allowed)";
            }
        }
        if (name.contains("--")) {
            return "name must not contain consecutive hyphens ('--')";
        }
        if (name.contains("..")) {
            return "name must not contain consecutive periods ('..')";
        }
        return null;
    }

    private static boolean isAlphanumeric(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9';
    }

    private static boolean isAllowedNameChar(char c) {
        return c == '-' || c == '.' || isAlphanumeric(c);
    }

    private static void warnUnknownTopLevelFields(JsonNode root, Path manifestFile) {
        var unknown = new ArrayList<String>();
        var fields = root.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!KNOWN_TOP_LEVEL_FIELDS.contains(field)) {
                unknown.add(field);
            }
        }
        if (!unknown.isEmpty()) {
            Collections.sort(unknown);
            LOGGER.warn("Ignoring unknown top-level field(s) {} in plugin manifest {}", unknown, manifestFile);
        }
    }

    private static String optionalString(JsonNode root, String fieldName, Path manifestFile) {
        JsonNode node = root.get(fieldName);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            LOGGER.warn("Ignoring non-string optional field '{}' in plugin manifest {}", fieldName, manifestFile);
            return null;
        }
        return node.asText();
    }

    private static String normalizeAuthor(JsonNode authorNode, Path manifestFile) {
        if (authorNode == null || authorNode.isNull()) {
            return null;
        }
        if (authorNode.isTextual()) {
            return authorNode.asText();
        }
        if (!authorNode.isObject()) {
            LOGGER.warn("Ignoring malformed 'author' field (expected string or object) in plugin manifest {}", manifestFile);
            return null;
        }
        return normalizeAuthorObject(authorNode, manifestFile);
    }

    private static String normalizeAuthorObject(JsonNode authorNode, Path manifestFile) {
        String name = extractAuthorField(authorNode, "name");
        String email = extractAuthorField(authorNode, "email");
        String url = extractAuthorField(authorNode, "url");
        if (hasNonStringAuthorField(authorNode)) {
            LOGGER.warn("Ignoring malformed 'author' object with non-string field in plugin manifest {}", manifestFile);
            return null;
        }
        var parts = new ArrayList<String>(3);
        if (name != null && !name.isEmpty()) {
            parts.add(name);
        }
        if (email != null && !email.isEmpty()) {
            parts.add("<" + email + ">");
        }
        if (url != null && !url.isEmpty()) {
            parts.add("(" + url + ")");
        }
        if (parts.isEmpty()) {
            LOGGER.warn("Ignoring 'author' object with no name, email, or url in plugin manifest {}", manifestFile);
            return null;
        }
        return String.join(" ", parts);
    }

    private static boolean hasNonStringAuthorField(JsonNode authorNode) {
        return isInvalidAuthorField(authorNode, "name")
                || isInvalidAuthorField(authorNode, "email")
                || isInvalidAuthorField(authorNode, "url");
    }

    private static boolean isInvalidAuthorField(JsonNode authorNode, String fieldName) {
        return authorNode.has(fieldName) && !authorNode.get(fieldName).isTextual();
    }

    private static String extractAuthorField(JsonNode authorNode, String fieldName) {
        JsonNode node = authorNode.get(fieldName);
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private PluginManifestLoader() {
    }

    public record LoadedManifest(String name, String version, String description, String author, String license) { }
}
