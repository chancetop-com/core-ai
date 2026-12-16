package ai.core.server.evaluation.service;

import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JavaType;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Serializes and restores prior multi-turn evaluation history for cross-run agent seeding
 * without leaking system messages.
 *
 * @author stephen
 */
public final class EvalConversationHistory {
    public static final String HISTORY_VARIABLE = "__eval_conversation_history";

    private static final JavaType MESSAGE_LIST_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
        .constructCollectionType(List.class, Message.class);

    public static String extractHistoryJson(Map<String, Object> variables) {
        if (variables == null) return null;
        var value = variables.get(HISTORY_VARIABLE);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    public static String serializeTurns(List<EvalTrialTurnEntity> turns) {
        if (turns == null || turns.isEmpty()) return null;
        var messages = new ArrayList<Message>();
        for (var turn : turns) {
            if (turn == null) continue;
            appendTurnMessages(turn, messages);
        }
        return messages.isEmpty() ? null : JsonUtil.toJson(messages);
    }

    public static List<Message> deserializeMessages(String historyJson) {
        if (historyJson == null || historyJson.isBlank()) return List.of();
        try {
            List<Message> raw = JsonUtil.OBJECT_MAPPER.readValue(historyJson, MESSAGE_LIST_TYPE);
            if (raw == null || raw.isEmpty()) return List.of();
            var filtered = new ArrayList<Message>(raw.size());
            for (var message : raw) {
                if (message == null || message.role == null) continue;
                if (message.role == RoleType.USER || message.role == RoleType.ASSISTANT || message.role == RoleType.TOOL) {
                    filtered.add(message);
                }
            }
            return filtered;
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static void appendTurnMessages(EvalTrialTurnEntity turn, List<Message> messages) {
        var delta = parseTrajectory(turn.turnTraceJson);
        if (delta == null || delta.steps == null || delta.steps.isEmpty()) {
            if (turn.userMessage != null) {
                messages.add(Message.of(RoleType.USER, turn.userMessage));
            }
            if (turn.agentOutput != null) {
                messages.add(Message.of(RoleType.ASSISTANT, turn.agentOutput));
            }
            return;
        }
        messages.addAll(buildTurnMessages(turn.turnIndex == null ? 0 : turn.turnIndex, delta.steps));
    }

    private static List<Message> buildTurnMessages(int turnIndex, List<EvalBodies.TrajectoryStep> steps) {
        var messages = new ArrayList<Message>(steps.size());
        var pendingCalls = new ArrayDeque<PendingCall>();
        var groupedToolCalls = new ArrayList<FunctionCall>();
        int callSeq = 0;

        for (var step : steps) {
            if (step == null || step.role == null || "system".equalsIgnoreCase(step.role)) {
                flushToolCalls(groupedToolCalls, messages);
                continue;
            }
            if ("tool_call".equalsIgnoreCase(step.role)) {
                callSeq++;
                var id = "eval_call_" + turnIndex + "_" + callSeq;
                var toolName = step.toolName == null ? "" : step.toolName;
                var args = step.toolArgsJson == null ? "{}" : step.toolArgsJson;
                groupedToolCalls.add(FunctionCall.of(id, "function", toolName, args));
                pendingCalls.addLast(new PendingCall(id, toolName));
                continue;
            }
            flushToolCalls(groupedToolCalls, messages);
            appendNonToolCallStep(step, pendingCalls, messages);
        }
        flushToolCalls(groupedToolCalls, messages);
        return messages;
    }

    private static void flushToolCalls(List<FunctionCall> groupedToolCalls, List<Message> messages) {
        if (groupedToolCalls.isEmpty()) return;
        messages.add(Message.of(RoleType.ASSISTANT, "", null, null, new ArrayList<>(groupedToolCalls)));
        groupedToolCalls.clear();
    }

    private static void appendNonToolCallStep(EvalBodies.TrajectoryStep step, Deque<PendingCall> pendingCalls,
                                              List<Message> messages) {
        if ("user".equalsIgnoreCase(step.role)) {
            messages.add(Message.of(RoleType.USER, step.content == null ? "" : step.content));
            return;
        }
        if ("tool".equalsIgnoreCase(step.role)) {
            var matched = pollPendingCall(pendingCalls, step.toolName);
            if (matched != null) {
                var text = step.toolResult != null ? step.toolResult : step.content;
                messages.add(Message.of(RoleType.TOOL, text == null ? "" : text,
                    matched.toolName(), matched.id(), null));
            }
            return;
        }
        if ("assistant".equalsIgnoreCase(step.role)) {
            messages.add(Message.of(RoleType.ASSISTANT, step.content == null ? "" : step.content));
        }
    }

    private static PendingCall pollPendingCall(Deque<PendingCall> pendingCalls, String toolName) {
        if (pendingCalls.isEmpty()) return null;
        for (var iterator = pendingCalls.iterator(); iterator.hasNext(); ) {
            var item = iterator.next();
            if (toolName == null || Objects.equals(item.toolName(), toolName)) {
                iterator.remove();
                return item;
            }
        }
        return pendingCalls.pollFirst();
    }

    private static EvalBodies.EvalTrajectory parseTrajectory(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return JsonUtil.fromJson(EvalBodies.EvalTrajectory.class, json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private EvalConversationHistory() {
    }

    private record PendingCall(String id, String toolName) {
    }
}
