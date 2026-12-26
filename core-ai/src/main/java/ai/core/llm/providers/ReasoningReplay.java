package ai.core.llm.providers;

import ai.core.llm.domain.FunctionCall;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Keeps the encrypted reasoning that preceded a round of tool calls and puts it back in front of
 * them in the next request. An endpoint that stores nothing otherwise makes the model start its
 * reasoning over after every tool result.
 *
 * @author xander
 */
final class ReasoningReplay {
    private final Map<String, Entry> byFirstCallId = Collections.synchronizedMap(new RecentEntries());

    void remember(String model, List<Map<String, Object>> reasoningItems, List<FunctionCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty() || reasoningItems.isEmpty()) return;
        var callId = toolCalls.getFirst().id;
        if (callId != null) byFirstCallId.put(callId, new Entry(model, List.copyOf(reasoningItems)));
    }

    /** Only the model that produced the reasoning can read it. */
    List<Map<String, Object>> insertInto(List<Map<String, Object>> input, String model) {
        var result = new ArrayList<Map<String, Object>>(input.size());
        for (var item : input) {
            var entry = "function_call".equals(item.get("type")) ? byFirstCallId.get(String.valueOf(item.get("call_id"))) : null;
            if (entry != null && entry.model.equals(model)) {
                // text of the same reply was produced after the reasoning, so the reasoning goes first
                boolean afterText = !result.isEmpty() && "assistant".equals(result.getLast().get("role"));
                result.addAll(afterText ? result.size() - 1 : result.size(), entry.reasoningItems);
            }
            result.add(item);
        }
        return result;
    }

    boolean isEmpty() {
        return byFirstCallId.isEmpty();
    }

    void clear() {
        byFirstCallId.clear();
    }

    private record Entry(String model, List<Map<String, Object>> reasoningItems) {
    }

    private static final class RecentEntries extends LinkedHashMap<String, Entry> {
        private static final long serialVersionUID = 4193775861127355806L;
        private static final int MAX_ENTRIES = 256;

        RecentEntries() {
            super(64, 0.75f, true);
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            return size() > MAX_ENTRIES;
        }
    }
}
