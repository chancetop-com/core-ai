package ai.core.agent.hook;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Locale;

/**
 * Structured outcome of executing a declarative hook command.
 *
 * @author Stephen
 */
public record HookDecision(Decision decision,
                           String reason,
                           String updatedInputJson,
                           String additionalContext,
                           int exitCode,
                           boolean timedOut) {
    private static final String DEFAULT_BLOCK_REASON = "blocked by hook";
    private static final ObjectMapper OBJECT_MAPPER = JsonUtil.OBJECT_MAPPER;

    public static HookDecision allow(int exitCode) {
        return new HookDecision(Decision.ALLOW, null, null, null, exitCode, false);
    }

    public static HookDecision allow(String additionalContext, String updatedInputJson, int exitCode) {
        return new HookDecision(Decision.ALLOW, null, updatedInputJson, additionalContext, exitCode, false);
    }

    public static HookDecision block(String reason, int exitCode) {
        var effectiveReason = reason != null && !reason.isBlank() ? reason.strip() : DEFAULT_BLOCK_REASON;
        return new HookDecision(Decision.BLOCK, effectiveReason, null, null, exitCode, false);
    }

    public static HookDecision timeout() {
        return new HookDecision(Decision.ALLOW, null, null, null, -1, true);
    }

    public static HookDecision failOpen(int exitCode) {
        return new HookDecision(Decision.ALLOW, null, null, null, exitCode, false);
    }

    public static HookDecision parse(int exitCode, String stdout, String stderr, boolean timedOut) {
        if (timedOut) {
            return timeout();
        }
        if (exitCode == 2) {
            return block(resolveExitTwoReason(stdout, stderr), exitCode);
        }
        if (exitCode != 0) {
            return failOpen(exitCode);
        }
        return parseZeroExit(stdout);
    }

    private static String resolveExitTwoReason(String stdout, String stderr) {
        if (stderr != null && !stderr.isBlank()) {
            return stderr.strip();
        }
        if (stdout != null && !stdout.isBlank()) {
            return stdout.strip();
        }
        return DEFAULT_BLOCK_REASON;
    }

    private static HookDecision parseZeroExit(String stdout) {
        var trimmed = stdout == null ? "" : stdout.strip();
        if (trimmed.isEmpty()) {
            return allow(0);
        }
        var root = tryParseObject(trimmed);
        if (root == null) {
            return allow(trimmed, null, 0);
        }
        var specific = root.has("hookSpecificOutput") && root.get("hookSpecificOutput").isObject()
                ? root.get("hookSpecificOutput") : null;
        var decision = resolveDecision(root, specific);
        var reason = resolveReason(root, specific, decision);
        var updatedInputJson = resolveUpdatedInput(root, specific);
        var additionalContext = resolveAdditionalContext(root, specific);
        return new HookDecision(decision, reason, updatedInputJson, additionalContext, 0, false);
    }

    private static JsonNode tryParseObject(String trimmed) {
        if (!trimmed.startsWith("{")) {
            return null;
        }
        try {
            var node = OBJECT_MAPPER.readTree(trimmed);
            return node != null && node.isObject() ? node : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static Decision resolveDecision(JsonNode root, JsonNode specific) {
        var raw = firstText(root, specific, "decision", "permissionDecision");
        if (raw == null) {
            return Decision.ALLOW;
        }
        var normalized = raw.strip().toLowerCase(Locale.ROOT);
        if ("block".equals(normalized) || "deny".equals(normalized)) {
            return Decision.BLOCK;
        }
        return Decision.ALLOW;
    }

    private static String resolveReason(JsonNode root, JsonNode specific, Decision decision) {
        var reason = firstText(root, specific, "reason", "permissionDecisionReason", "stopReason");
        if (decision == Decision.BLOCK && (reason == null || reason.isBlank())) {
            return DEFAULT_BLOCK_REASON;
        }
        return reason;
    }

    private static String resolveUpdatedInput(JsonNode root, JsonNode specific) {
        var node = firstObject(root, specific, "updatedInput");
        if (node == null) {
            return null;
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(node);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static String resolveAdditionalContext(JsonNode root, JsonNode specific) {
        return firstText(root, specific, "additionalContext", "systemMessage");
    }

    private static String firstText(JsonNode root, JsonNode specific, String... fieldNames) {
        for (String field : fieldNames) {
            var value = textField(root, field);
            if (value != null) {
                return value;
            }
            value = textField(specific, field);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String textField(JsonNode node, String field) {
        if (node == null || !node.has(field)) {
            return null;
        }
        var child = node.get(field);
        if (child == null || !child.isTextual()) {
            return null;
        }
        var text = child.asText().strip();
        return text.isEmpty() ? null : text;
    }

    private static JsonNode firstObject(JsonNode root, JsonNode specific, String field) {
        if (root != null && root.has(field) && root.get(field).isObject()) {
            return root.get(field);
        }
        if (specific != null && specific.has(field) && specific.get(field).isObject()) {
            return specific.get(field);
        }
        return null;
    }

    public boolean isBlocked() {
        return decision == Decision.BLOCK;
    }

    public boolean isAllowed() {
        return decision == Decision.ALLOW;
    }

    public enum Decision {
        ALLOW,
        BLOCK
    }
}
