package ai.core.llm.providers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The reasoning of one /responses stream: readable text for the user, and the encrypted items an
 * endpoint that stores nothing expects back.
 *
 * @author stephen
 */
final class ResponsesReasoning {
    /** A summary part that opens with a heading is a paragraph of its own; any other part continues the text. */
    private static String continuePart(String partText) {
        return partText.startsWith("**") ? "\n\n" + partText : partText;
    }

    private static void appendParts(StringBuilder text, Object parts) {
        if (!(parts instanceof List<?> list)) return;
        for (var part : list) {
            if (!(part instanceof Map<?, ?> rawPart)) continue;
            var partMap = LiteLLMResponsesUtil.asStringObjectMap(rawPart);
            var type = LiteLLMResponsesUtil.string(partMap.get("type"));
            if (!"summary_text".equals(type) && !"reasoning_text".equals(type)) continue;
            var partText = LiteLLMResponsesUtil.string(partMap.get("text"));
            if (partText != null) text.append(text.isEmpty() ? partText : continuePart(partText));
        }
    }

    private final StringBuilder text = new StringBuilder();
    private final Map<String, Map<String, Object>> encryptedItems = new LinkedHashMap<>();
    private boolean partStarted;

    void startPart() {
        partStarted = !text.isEmpty();
    }

    /** Returns the delta as it continues the text so far. */
    String append(String rawDelta) {
        var delta = partStarted ? continuePart(rawDelta) : rawDelta;
        partStarted = false;
        text.append(delta);
        return delta;
    }

    /** The finished item replaces what its deltas added up to. */
    void complete(Map<String, Object> item) {
        if (item.get("encrypted_content") != null) {
            encryptedItems.put(String.valueOf(item.get("id")), item);
        }
        var finished = new StringBuilder();
        appendParts(finished, item.get("summary"));
        appendParts(finished, item.get("content"));
        if (finished.isEmpty()) return;
        text.setLength(0);
        text.append(finished);
    }

    String text() {
        return text.toString();
    }

    List<Map<String, Object>> encryptedItems() {
        return List.copyOf(encryptedItems.values());
    }
}
