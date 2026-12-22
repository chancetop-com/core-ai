package ai.core.agent.guard;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToLongFunction;

/**
 * @author Lim Chen
 */
public final class GraderContextAssembler {
    private static final int TASK_INPUT_LIMIT = 2_000;
    private static final Set<String> PRIVATE_FIELDS = Set.of("runtime_variables", "runtimeVariables", "reasoning_content", "reasoningContent", "chain_of_thought");

    public static AssembledEnvelope assemble(GradingInput input, GraderEnvelopeConfig config) {
        var envelope = JsonUtil.OBJECT_MAPPER.createObjectNode();
        var task = Objects.requireNonNullElse(input.taskInput(), "");
        envelope.put("task_input", prefix(task, TASK_INPUT_LIMIT));
        var called = envelope.putArray("tools_called");
        var latest = new LinkedHashMap<CallKey, ToolEvidenceRecord>();
        for (var call : input.runToolResults()) {
            called.add(call.toolName());
            if (config.includes(call.toolName())) {
                latest.putLast(new CallKey(call.toolName(), call.argsSummary()), call);
            }
        }
        var results = latest.values().stream().map(GraderContextAssembler::publicEvidence).toList();
        var quotas = allocate(results, config.toolEvidenceMaxChars());
        var evidence = envelope.putArray("tool_evidence");
        boolean truncated = task.length() > TASK_INPUT_LIMIT;
        for (var call : results) {
            var raw = Objects.requireNonNullElse(call.rawResult(), "");
            int quota = quotas.get(call);
            truncated |= raw.length() > quota;
            append(evidence, call, headTail(raw, quota));
        }
        envelope.put("candidate_output", input.candidateOutput());
        return new AssembledEnvelope(JsonUtil.toJson(envelope), truncated);
    }

    private static ToolEvidenceRecord publicEvidence(ToolEvidenceRecord call) {
        var raw = call.rawResult();
        if (raw == null) return call;
        var text = raw.stripLeading();
        if (!text.startsWith("{") && !text.startsWith("[")) return call;
        if (!text.contains("\\u") && PRIVATE_FIELDS.stream().noneMatch(text::contains)) return call;
        try {
            var node = JsonUtil.OBJECT_MAPPER.readTree(text);
            removePrivateFields(node);
            return new ToolEvidenceRecord(call.turnIndex(), call.toolCallId(), call.toolName(), call.argsSummary(), JsonUtil.toJson(node), call.failed());
        } catch (IOException e) {
            return new ToolEvidenceRecord(call.turnIndex(), call.toolCallId(), call.toolName(), call.argsSummary(), "[redacted]", true);
        }
    }

    private static void removePrivateFields(JsonNode node) {
        if (node instanceof ObjectNode object) object.remove(PRIVATE_FIELDS);
        node.forEach(GraderContextAssembler::removePrivateFields);
    }

    private static void append(ArrayNode evidence, ToolEvidenceRecord call, String result) {
        var item = evidence.addObject();
        item.put("tool_name", call.toolName());
        item.put("tool_call_id", call.toolCallId());
        item.put("turn_index", call.turnIndex());
        item.put("failed", call.failed());
        item.put("result", result);
    }

    private static Map<ToolEvidenceRecord, Integer> allocate(List<ToolEvidenceRecord> calls, int budget) {
        var groups = new LinkedHashMap<String, List<ToolEvidenceRecord>>();
        for (var call : calls) {
            groups.computeIfAbsent(call.toolName(), ignored -> new ArrayList<>()).add(call);
        }
        var perTool = fairShares(new ArrayList<>(groups.keySet()), budget,
            name -> groups.get(name).stream().mapToLong(GraderContextAssembler::length).sum());
        var shares = new LinkedHashMap<ToolEvidenceRecord, Integer>();
        groups.forEach((name, results) -> shares.putAll(fairShares(results, perTool.get(name), GraderContextAssembler::length)));
        return shares;
    }

    private static long length(ToolEvidenceRecord result) {
        return result.rawResult() == null ? 0 : result.rawResult().length();
    }

    private static <T> Map<T, Integer> fairShares(List<T> items, int budget, ToLongFunction<T> length) {
        var shares = new LinkedHashMap<T, Integer>();
        items.sort(Comparator.comparingLong(length));
        int remaining = budget;
        int count = items.size();
        for (var item : items) {
            int quota = (int) Math.min(length.applyAsLong(item), remaining / count);
            shares.put(item, quota);
            remaining -= quota;
            count--;
        }
        return shares;
    }

    private static String prefix(String text, int length) {
        if (text.length() <= length) return text;
        int end = length > 0 && Character.isHighSurrogate(text.charAt(length - 1)) ? length - 1 : length;
        return text.substring(0, end);
    }

    private static String headTail(String text, int quota) {
        if (text.length() <= quota) return text;
        if (quota < 3) return prefix(text, quota);
        int head = quota / 2;
        int start = text.length() - (quota - head - 1);
        if (Character.isLowSurrogate(text.charAt(start))) start++;
        return prefix(text, head) + "…" + text.substring(start);
    }

    private GraderContextAssembler() {
    }

    private record CallKey(String name, String args) {
    }
}
