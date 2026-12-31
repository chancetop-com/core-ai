package ai.core.agent.hook;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Loads, parses, and merges Claude-Code-compatible declarative hook configurations.
 *
 * @author Stephen
 */
public final class HookConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(HookConfig.class);
    private static final ObjectMapper OBJECT_MAPPER = JsonUtil.OBJECT_MAPPER;

    public static HookConfig empty() {
        return new HookConfig(Map.of());
    }

    public static HookConfig of(Map<HookEvent, List<HookEntry>> hooks) {
        return new HookConfig(hooks);
    }

    public static HookConfig load(Path workspace) {
        if (workspace == null) {
            return empty();
        }
        var hooksFile = workspace.resolve(".core-ai").resolve("hooks.json");
        if (!Files.isRegularFile(hooksFile)) {
            return empty();
        }
        try {
            var content = Files.readString(hooksFile, StandardCharsets.UTF_8);
            return parse(content, workspace, null);
        } catch (IOException e) {
            LOGGER.warn("Failed to load hooks.json from {}: {}", hooksFile, e.getMessage());
            return empty();
        }
    }

    public static HookConfig parse(String json, Path baseDir) throws IOException {
        return parse(json, baseDir, null);
    }

    public static HookConfig parse(String json, Path baseDir, String pluginName) throws IOException {
        var root = OBJECT_MAPPER.readTree(json);
        if (root == null || !root.isObject()) {
            return empty();
        }
        var hooksNode = root.has("hooks") && root.get("hooks").isObject() ? root.get("hooks") : root;
        Map<HookEvent, List<HookEntry>> parsed = new EnumMap<>(HookEvent.class);
        for (var event : HookEvent.values()) {
            var eventNode = hooksNode.get(event.jsonName());
            if (eventNode == null || !eventNode.isArray()) {
                continue;
            }
            var entries = parseEventEntries(eventNode, baseDir, pluginName);
            if (!entries.isEmpty()) {
                parsed.put(event, entries);
            }
        }
        return new HookConfig(parsed);
    }

    public static HookConfig merge(List<HookConfig> sources) {
        if (sources == null || sources.isEmpty()) {
            return empty();
        }
        Map<HookEvent, Map<String, HookEntry>> merged = new EnumMap<>(HookEvent.class);
        for (var source : sources) {
            if (source != null && !source.isEmpty()) {
                mergeSource(merged, source);
            }
        }
        Map<HookEvent, List<HookEntry>> result = new EnumMap<>(HookEvent.class);
        for (var entry : merged.entrySet()) {
            result.put(entry.getKey(), List.copyOf(entry.getValue().values()));
        }
        return new HookConfig(result);
    }

    private static void mergeSource(Map<HookEvent, Map<String, HookEntry>> merged, HookConfig source) {
        for (var entry : source.hooks.entrySet()) {
            var byKey = merged.computeIfAbsent(entry.getKey(), k -> new LinkedHashMap<>());
            for (var hook : entry.getValue()) {
                byKey.put(hook.dedupeKey(), hook);
            }
        }
    }

    static String resolveCommand(String command, Path baseDir) {
        var trimmed = command.trim();
        if (isAbsoluteOrHomePath(trimmed)) {
            return expandHomeIfNeeded(trimmed);
        }
        if (baseDir == null) {
            return trimmed;
        }
        if (startsWithRelativePrefix(trimmed)) {
            return resolveRelativePrefix(trimmed, baseDir);
        }
        if (!containsWhitespace(trimmed)) {
            var candidate = baseDir.resolve(trimmed);
            if (Files.isRegularFile(candidate)) {
                return candidate.normalize().toAbsolutePath().toString();
            }
        }
        return trimmed;
    }

    private static List<HookEntry> parseEventEntries(JsonNode eventNode, Path baseDir, String pluginName) {
        var entries = new ArrayList<HookEntry>();
        for (var matcherGroup : eventNode) {
            if (matcherGroup == null || !matcherGroup.isObject()) {
                continue;
            }
            var matcher = matcherGroup.has("matcher") && matcherGroup.get("matcher").isTextual()
                    ? matcherGroup.get("matcher").asText() : null;
            var hooksArray = matcherGroup.get("hooks");
            if (hooksArray == null || !hooksArray.isArray()) {
                continue;
            }
            addHookEntries(entries, hooksArray, matcher, baseDir, pluginName);
        }
        return entries;
    }

    private static void addHookEntries(List<HookEntry> entries, JsonNode hooksArray, String matcher,
                                       Path baseDir, String pluginName) {
        for (var hookNode : hooksArray) {
            if (hookNode == null || !hookNode.isObject()) {
                continue;
            }
            var type = hookNode.has("type") && hookNode.get("type").isTextual()
                    ? hookNode.get("type").asText().trim().toLowerCase(Locale.ROOT) : "command";
            if (!"command".equals(type)) {
                LOGGER.debug("Skipping unsupported hook type: {}", type);
                continue;
            }
            var command = hookNode.has("command") && hookNode.get("command").isTextual()
                    ? hookNode.get("command").asText() : null;
            if (command == null || command.isBlank()) {
                continue;
            }
            var timeout = parseTimeout(hookNode);
            entries.add(HookEntry.ofPlugin(pluginName, resolveCommand(command, baseDir), matcher, timeout));
        }
    }

    private static Integer parseTimeout(JsonNode hookNode) {
        if (!hookNode.has("timeout") || !hookNode.get("timeout").isNumber()) {
            return null;
        }
        int seconds = hookNode.get("timeout").asInt();
        return seconds > 0 ? seconds : null;
    }

    private static boolean isAbsoluteOrHomePath(String command) {
        if (command.startsWith("/") || command.startsWith("~")) {
            return true;
        }
        return command.length() >= 3
                && Character.isLetter(command.charAt(0))
                && command.charAt(1) == ':'
                && (command.charAt(2) == '\\' || command.charAt(2) == '/');
    }

    private static String expandHomeIfNeeded(String command) {
        if (command.startsWith("~")) {
            return System.getProperty("user.home") + command.substring(1);
        }
        return command;
    }

    private static boolean startsWithRelativePrefix(String command) {
        return command.startsWith("./")
                || command.startsWith("../")
                || command.startsWith(".\\")
                || command.startsWith("..\\");
    }

    private static String resolveRelativePrefix(String command, Path baseDir) {
        int splitIdx = firstWhitespaceIndex(command);
        if (splitIdx < 0) {
            return baseDir.resolve(command).normalize().toAbsolutePath().toString();
        }
        var scriptPath = baseDir.resolve(command.substring(0, splitIdx)).normalize().toAbsolutePath().toString();
        var args = command.substring(splitIdx);
        if (containsWhitespace(scriptPath)) {
            return "\"" + scriptPath + "\"" + args;
        }
        return scriptPath + args;
    }

    private static boolean containsWhitespace(String value) {
        return firstWhitespaceIndex(value) >= 0;
    }

    private static int firstWhitespaceIndex(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static Map<HookEvent, List<HookEntry>> copyHooks(Map<HookEvent, List<HookEntry>> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<HookEvent, List<HookEntry>> copy = new EnumMap<>(HookEvent.class);
        for (var entry : source.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                copy.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private final Map<HookEvent, List<HookEntry>> hooks;

    private HookConfig(Map<HookEvent, List<HookEntry>> hooks) {
        this.hooks = copyHooks(hooks);
    }

    public List<HookEntry> getHooks(HookEvent event) {
        return hooks.getOrDefault(event, List.of());
    }

    public boolean hasHooks(HookEvent event) {
        return !getHooks(event).isEmpty();
    }

    public boolean isEmpty() {
        return hooks.isEmpty();
    }

    public Map<HookEvent, List<HookEntry>> allHooks() {
        return hooks;
    }
}
