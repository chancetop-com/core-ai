package ai.core.server.evaluation.service;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Redacts credential-like secrets from plain text and JSON payloads without breaking JSON validity.
 *
 * @author stephen
 */
final class EvalCredentialRedactor {
    private static final String REDACTED = "[REDACTED]";
    private static final int MIN_GENERIC_SECRET_LENGTH = 8;

    private static final Pattern SECRET_PATTERN = Pattern.compile(
        "(?i)(Bearer\\s+[A-Za-z0-9._\\-]{8,}"
            + "|(?:x-api-key|api[_-]?key|access[_-]?token|auth[_-]?token|refresh[_-]?token|token|authorization|client[_-]?secret|api[_-]?secret)\\s*[:=]\\s*[^\\s\"'&;,}\\]]{8,}"
            + "|sk-[A-Za-z0-9_\\-]{12,})");

    private static final Pattern QUOTED_SECRET_PATTERN = Pattern.compile(
        "(?i)(\"(?:x-api-key|api[_-]?key|access[_-]?token|auth[_-]?token|refresh[_-]?token|token|authorization|client[_-]?secret|api[_-]?secret)\"\\s*:\\s*\")([^\"\\s\\r\\n]{8,})(\")");

    private static final Set<String> STRICT_SENSITIVE_KEYS = Set.of(
        "api_key", "apikey", "api-key", "x-api-key", "authorization",
        "access_token", "access-token", "refresh_token", "refresh-token",
        "auth_token", "auth-token", "api_secret", "api-secret",
        "client_secret", "client-secret");

    private static final Set<String> GENERIC_SENSITIVE_KEYS = Set.of("token", "secret");

    static RedactedText redactText(String raw) {
        if (raw == null || raw.isEmpty()) return new RedactedText(raw, false);
        var afterInline = SECRET_PATTERN.matcher(raw).replaceAll(REDACTED);
        var afterQuoted = redactQuotedSecrets(afterInline);
        return new RedactedText(afterQuoted, !afterQuoted.equals(raw));
    }

    static RedactedJson redactAndCanonicalizeJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) return new RedactedJson(null, true, false);
        JsonNode node;
        try {
            node = JsonUtil.OBJECT_MAPPER.readTree(rawJson);
        } catch (IOException e) {
            return new RedactedJson(null, false, false);
        }
        if (node == null || node.isNull()) return new RedactedJson(null, true, false);
        var redacted = new AtomicBoolean(false);
        var cleaned = redactNode(node, redacted);
        try {
            var canonical = JsonUtil.OBJECT_MAPPER.writeValueAsString(cleaned);
            return new RedactedJson(canonical, true, redacted.get());
        } catch (IOException e) {
            return new RedactedJson(null, false, false);
        }
    }

    private static String redactQuotedSecrets(String input) {
        var matcher = QUOTED_SECRET_PATTERN.matcher(input);
        var result = new StringBuilder(input.length());
        while (matcher.find()) {
            if (REDACTED.equals(matcher.group(2))) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group(0)));
            } else {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group(1) + REDACTED + matcher.group(3)));
            }
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static JsonNode redactNode(JsonNode node, AtomicBoolean redacted) {
        if (node instanceof ObjectNode objectNode) {
            redactObjectNode(objectNode, redacted);
            return objectNode;
        }
        if (node instanceof ArrayNode arrayNode) {
            redactArrayNode(arrayNode, redacted);
            return arrayNode;
        }
        if (node.isTextual()) {
            var masked = redactText(node.textValue());
            if (masked.redacted()) {
                redacted.set(true);
                return TextNode.valueOf(masked.text());
            }
        }
        return node;
    }

    private static void redactObjectNode(ObjectNode objectNode, AtomicBoolean redacted) {
        var names = objectNode.fieldNames();
        while (names.hasNext()) {
            var key = names.next();
            redactObjectField(objectNode, key, objectNode.get(key), redacted);
        }
    }

    private static void redactObjectField(ObjectNode objectNode, String key, JsonNode child, AtomicBoolean redacted) {
        if (!child.isTextual()) {
            redactNode(child, redacted);
            return;
        }
        var value = child.textValue();
        if (isSensitiveFieldValue(key, value) && !REDACTED.equals(value)) {
            objectNode.put(key, REDACTED);
            redacted.set(true);
            return;
        }
        var masked = redactText(value);
        if (masked.redacted()) {
            objectNode.put(key, masked.text());
            redacted.set(true);
        }
    }

    private static void redactArrayNode(ArrayNode arrayNode, AtomicBoolean redacted) {
        for (int i = 0; i < arrayNode.size(); i++) {
            redactArrayItem(arrayNode, i, arrayNode.get(i), redacted);
        }
    }

    private static void redactArrayItem(ArrayNode arrayNode, int index, JsonNode item, AtomicBoolean redacted) {
        if (!item.isTextual()) {
            redactNode(item, redacted);
            return;
        }
        var masked = redactText(item.textValue());
        if (masked.redacted()) {
            arrayNode.set(index, TextNode.valueOf(masked.text()));
            redacted.set(true);
        }
    }

    private static boolean isSensitiveFieldValue(String key, String value) {
        if (key == null || value == null || value.isBlank()) return false;
        var lower = key.toLowerCase(Locale.ROOT);
        if (STRICT_SENSITIVE_KEYS.contains(lower)) return true;
        return GENERIC_SENSITIVE_KEYS.contains(lower)
            && value.length() >= MIN_GENERIC_SECRET_LENGTH
            && !containsWhitespace(value);
    }

    private static boolean containsWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) return true;
        }
        return false;
    }

    private EvalCredentialRedactor() {
    }

    record RedactedText(String text, boolean redacted) {
    }

    record RedactedJson(String canonicalJson, boolean validJson, boolean redacted) {
    }
}
