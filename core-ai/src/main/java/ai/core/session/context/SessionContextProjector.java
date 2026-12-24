package ai.core.session.context;

import ai.core.llm.domain.Content;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Projects an immutable session context log into the working LLM message list for resume or fork.
 *
 * @author xander
 */
public final class SessionContextProjector {
    public static final String MISSING_BLOB_PLACEHOLDER = "[historical payload unavailable]";

    public static List<Message> project(List<SessionContextTurn> turns,
                                        List<SessionContextMessage> messages,
                                        List<SessionContextView> views,
                                        Function<String, String> blobResolver,
                                        ContextProjectionOptions options) {
        return projectDetailed(turns, messages, views, blobResolver, options).stream()
                .map(ProjectedMessage::message)
                .toList();
    }

    public static List<ProjectedMessage> projectDetailed(List<SessionContextTurn> turns,
                                                         List<SessionContextMessage> messages,
                                                         List<SessionContextView> views,
                                                         Function<String, String> blobResolver,
                                                         ContextProjectionOptions options) {
        if (turns == null || messages == null || turns.isEmpty() || messages.isEmpty()) {
            return List.of();
        }
        var effectiveOptions = options == null ? ContextProjectionOptions.forResume() : options;
        var eligibleTurns = turns.stream().filter(SessionContextTurn::isEligibleForProjection).toList();
        if (eligibleTurns.isEmpty()) {
            return List.of();
        }
        var effectiveCutoff = resolveCutoff(eligibleTurns, effectiveOptions.cutoffLlmSeq());
        if (effectiveCutoff == null) {
            return List.of();
        }
        var eligibleTurnIds = collectEligibleTurnIds(eligibleTurns, effectiveCutoff);
        if (eligibleTurnIds.isEmpty()) {
            return List.of();
        }

        var eligibleMessages = messages.stream()
                .filter(m -> m != null && eligibleTurnIds.contains(m.turnId()) && m.seq() <= effectiveCutoff)
                .sorted(Comparator.comparingLong(SessionContextMessage::seq))
                .toList();
        if (eligibleMessages.isEmpty()) {
            return List.of();
        }

        var view = latestEffectiveView(views, eligibleTurnIds, effectiveCutoff);
        var projected = view == null
                ? projectWithoutView(eligibleMessages, blobResolver, effectiveOptions.stripSystem())
                : projectWithView(view, eligibleMessages, blobResolver, effectiveOptions.stripSystem(), effectiveCutoff);

        var sanitized = sanitizeToolPairs(projected);
        if (effectiveOptions.foldToolHistory()) {
            var folded = ToolHistoryFolder.fold(sanitized.stream().map(ProjectedMessage::message).toList());
            return folded.stream().map(m -> new ProjectedMessage(m, null, null)).toList();
        }
        return sanitized;
    }

    private static Set<String> collectEligibleTurnIds(List<SessionContextTurn> eligibleTurns, long cutoff) {
        var ids = new HashSet<String>();
        for (var turn : eligibleTurns) {
            if (turn.lastLlmSeq() <= cutoff) {
                ids.add(turn.turnId());
            }
        }
        return ids;
    }

    private static Long resolveCutoff(List<SessionContextTurn> eligibleTurns, Long requestedCutoff) {
        if (requestedCutoff != null) return requestedCutoff;
        Long maxSeq = null;
        for (var turn : eligibleTurns) {
            if (maxSeq == null || turn.lastLlmSeq() > maxSeq) {
                maxSeq = turn.lastLlmSeq();
            }
        }
        return maxSeq;
    }

    private static SessionContextView latestEffectiveView(List<SessionContextView> views,
                                                          Set<String> eligibleTurnIds,
                                                          long cutoffLlmSeq) {
        if (views == null || views.isEmpty()) return null;
        SessionContextView latest = null;
        for (var view : views) {
            if (view == null || view.invalidatedByRewind()) continue;
            if (view.afterLlmSeq() > cutoffLlmSeq) continue;
            if (view.afterTurnId() != null && !eligibleTurnIds.contains(view.afterTurnId())) continue;
            if (latest == null
                    || view.viewSeq() > latest.viewSeq()
                    || view.viewSeq() == latest.viewSeq() && view.afterLlmSeq() > latest.afterLlmSeq()) {
                latest = view;
            }
        }
        return latest;
    }

    private static List<ProjectedMessage> projectWithoutView(List<SessionContextMessage> eligibleMessages,
                                                             Function<String, String> blobResolver,
                                                             boolean stripSystem) {
        var result = new ArrayList<ProjectedMessage>(eligibleMessages.size());
        for (var entry : eligibleMessages) {
            var message = materialize(entry, blobResolver);
            if (message == null || stripSystem && message.role == RoleType.SYSTEM) continue;
            result.add(new ProjectedMessage(message, entry.id(), entry.seq()));
        }
        return result;
    }

    private static List<ProjectedMessage> projectWithView(SessionContextView view,
                                                          List<SessionContextMessage> eligibleMessages,
                                                          Function<String, String> blobResolver,
                                                          boolean stripSystem,
                                                          long cutoffLlmSeq) {
        var byId = new LinkedHashMap<String, SessionContextMessage>(eligibleMessages.size());
        for (var entry : eligibleMessages) {
            byId.put(entry.id(), entry);
        }

        var result = new ArrayList<ProjectedMessage>();
        var emittedIds = new HashSet<String>();
        for (var synthetic : MessageSerializer.fromJsonList(view.syntheticMessagesJson())) {
            if (synthetic == null || stripSystem && synthetic.role == RoleType.SYSTEM) continue;
            result.add(new ProjectedMessage(MessageSerializer.deepCopy(synthetic), null, null));
        }
        for (var keptId : MessageSerializer.fromStringListJson(view.keptMessageIdsJson())) {
            var entry = byId.get(keptId);
            if (entry == null || !emittedIds.add(keptId)) continue;
            var message = materialize(entry, blobResolver);
            if (message == null || stripSystem && message.role == RoleType.SYSTEM) continue;
            result.add(new ProjectedMessage(message, entry.id(), entry.seq()));
        }
        for (var entry : eligibleMessages) {
            if (entry.seq() <= view.afterLlmSeq() || entry.seq() > cutoffLlmSeq) continue;
            if (!emittedIds.add(entry.id())) continue;
            var message = materialize(entry, blobResolver);
            if (message == null || stripSystem && message.role == RoleType.SYSTEM) continue;
            result.add(new ProjectedMessage(message, entry.id(), entry.seq()));
        }
        return result;
    }

    private static Message materialize(SessionContextMessage entry, Function<String, String> blobResolver) {
        var message = MessageSerializer.fromJson(entry.payloadJson());
        if (message == null) return null;
        if (entry.blobRef() != null && !entry.blobRef().isBlank()) {
            var resolved = blobResolver != null ? blobResolver.apply(entry.blobRef()) : null;
            message.content = resolved != null
                    ? new ArrayList<>(MessageSerializer.decodeExternalizedContent(resolved))
                    : new ArrayList<>(List.of(Content.of(MISSING_BLOB_PLACEHOLDER)));
        }
        return message;
    }

    private static List<ProjectedMessage> sanitizeToolPairs(List<ProjectedMessage> projected) {
        if (projected == null || projected.isEmpty()) return List.of();
        var answeredToolCallIds = collectAnsweredToolCallIds(projected);
        var sanitized = new ArrayList<ProjectedMessage>(projected.size());
        var validDeclaredIds = new HashSet<String>();
        for (var item : projected) {
            var message = item == null ? null : item.message();
            if (message == null) continue;
            if (message.role == RoleType.ASSISTANT && message.toolCalls != null && !message.toolCalls.isEmpty()) {
                var adjusted = sanitizeAssistantToolCalls(item, answeredToolCallIds, validDeclaredIds);
                if (adjusted != null) sanitized.add(adjusted);
                continue;
            }
            if (message.role == RoleType.TOOL) {
                if (message.toolCallId != null && validDeclaredIds.remove(message.toolCallId)) {
                    sanitized.add(item);
                }
                continue;
            }
            sanitized.add(item);
        }
        return sanitized;
    }

    private static Set<String> collectAnsweredToolCallIds(List<ProjectedMessage> projected) {
        var answered = new HashSet<String>();
        for (var item : projected) {
            var message = item == null ? null : item.message();
            if (message != null && message.role == RoleType.TOOL && message.toolCallId != null) {
                answered.add(message.toolCallId);
            }
        }
        return answered;
    }

    private static ProjectedMessage sanitizeAssistantToolCalls(ProjectedMessage item,
                                                               Set<String> answeredToolCallIds,
                                                               Set<String> validDeclaredIds) {
        var message = item.message();
        var matchedCalls = new ArrayList<FunctionCall>();
        for (var call : message.toolCalls) {
            if (call != null && call.id != null && answeredToolCallIds.contains(call.id)) {
                matchedCalls.add(call);
                validDeclaredIds.add(call.id);
            }
        }
        if (matchedCalls.isEmpty()) {
            var text = message.getJoinedTextContent();
            if (text == null || text.isBlank()) return null;
            var copy = MessageSerializer.deepCopy(message);
            copy.toolCalls = null;
            return new ProjectedMessage(copy, item.sourceMessageId(), item.sourceSeq());
        }
        if (matchedCalls.size() != message.toolCalls.size()) {
            var copy = MessageSerializer.deepCopy(message);
            copy.toolCalls = matchedCalls;
            return new ProjectedMessage(copy, item.sourceMessageId(), item.sourceSeq());
        }
        return item;
    }

    private SessionContextProjector() {
    }

    public record ProjectedMessage(Message message, String sourceMessageId, Long sourceSeq) {
    }
}
