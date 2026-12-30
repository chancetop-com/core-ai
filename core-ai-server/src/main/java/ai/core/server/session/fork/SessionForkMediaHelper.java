package ai.core.server.session.fork;

import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.session.context.SessionContextPayloadStore;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.session.context.MessageSerializer;
import ai.core.utils.JsonUtil;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Extracts and rewrites session-scoped media and video references across display messages,
 * LLM payloads, externalized payload blobs, and compression views during session fork cloning.
 *
 * @author xander
 */
final class SessionForkMediaHelper {
    // "image_" also starts ordinary field names such as image_url, so only a whole id counts there
    private static final Pattern REF_ID_PATTERN = Pattern.compile("(?:media|video)_[A-Za-z0-9-]+|image_[0-9a-f]{8}-[0-9a-f-]{27}");

    /** The media named up to {@code lastLlmSeq}, the last model message the fork takes over. */
    static Set<String> extractRefIds(List<ChatMessage> displayMessages,
                                     List<SessionLlmMessageRecord> llmMessages,
                                     List<SessionContextViewRecord> views,
                                     Long lastLlmSeq,
                                     SessionContextPayloadStore payloadStore) {
        var ids = new LinkedHashSet<String>();
        if (displayMessages != null) {
            for (var msg : displayMessages) {
                if (msg != null) scanText(JsonUtil.toJson(msg), ids);
            }
        }
        if (llmMessages != null) {
            for (var msg : llmMessages) {
                if (msg != null && takenOver(msg.seq, lastLlmSeq)) scanLlmMessage(msg, payloadStore, ids);
            }
        }
        if (views != null) {
            for (var view : views) {
                if (view != null && view.syntheticMessagesJson != null && takenOver(view.afterLlmSeq, lastLlmSeq)) {
                    scanText(view.syntheticMessagesJson, ids);
                }
            }
        }
        return ids;
    }

    static String rewriteText(String text, String sourceSessionId, String targetSessionId, Map<String, String> idMap) {
        if (text == null || idMap == null || text.isEmpty() || idMap.isEmpty()) return text;
        var rewritten = text;
        for (var entry : idMap.entrySet()) {
            var oldPath = "/api/sessions/" + sourceSessionId + "/media/" + entry.getKey();
            var newPath = "/api/sessions/" + targetSessionId + "/media/" + entry.getValue();
            rewritten = rewritten.replace(oldPath, newPath);
            rewritten = rewritten.replace(entry.getKey(), entry.getValue());
        }
        return rewritten;
    }

    static String rewriteMessagePayloadJson(String payloadJson, String sourceSessionId, String targetSessionId,
                                            Map<String, String> idMap, Map<String, SessionAttachmentRef> refMap) {
        if (payloadJson == null || payloadJson.isEmpty()) return payloadJson;
        if ((idMap == null || idMap.isEmpty()) && (refMap == null || refMap.isEmpty())) return payloadJson;
        var msg = MessageSerializer.fromJson(payloadJson);
        if (msg == null) return rewriteText(payloadJson, sourceSessionId, targetSessionId, idMap);
        rewriteMessageInPlace(msg, sourceSessionId, targetSessionId, idMap, refMap);
        return MessageSerializer.toJson(msg);
    }

    static void rewriteMessageInPlace(Message msg, String sourceSessionId, String targetSessionId,
                                      Map<String, String> idMap, Map<String, SessionAttachmentRef> refMap) {
        if (msg == null) return;
        if (msg.content != null) {
            for (var part : msg.content) {
                rewriteContentPart(part, sourceSessionId, targetSessionId, idMap, refMap);
            }
        }
        if (msg.toolCalls != null) {
            for (var call : msg.toolCalls) {
                if (call != null && call.function != null && call.function.arguments != null) {
                    call.function.arguments = rewriteText(
                            call.function.arguments, sourceSessionId, targetSessionId, idMap);
                }
            }
        }
    }

    private static void rewriteContentPart(Content part, String sourceSessionId,
                                           String targetSessionId, Map<String, String> idMap,
                                           Map<String, SessionAttachmentRef> refMap) {
        if (part == null) return;
        if (part.text != null) {
            part.text = rewriteText(part.text, sourceSessionId, targetSessionId, idMap);
        }
        if (part.imageRef == null || part.imageRef.id == null || refMap == null) return;
        var copied = refMap.get(part.imageRef.id);
        if (copied != null) {
            part.imageRef.id = copied.id;
            part.imageRef.container = copied.container;
            part.imageRef.blobName = copied.blobName;
            part.imageRef.etag = copied.sourceETag;
        }
    }

    private static boolean takenOver(Long seq, Long lastLlmSeq) {
        return seq == null || lastLlmSeq == null || seq <= lastLlmSeq;
    }

    private static void scanLlmMessage(SessionLlmMessageRecord msg, SessionContextPayloadStore payloadStore,
                                       Set<String> ids) {
        if (msg.payloadJson != null) scanText(msg.payloadJson, ids);
        if (payloadStore == null || msg.blobRef == null || msg.blobRef.isBlank()) return;
        var resolved = payloadStore.readPayload(msg.blobRef);
        if (resolved != null) scanText(resolved, ids);
    }

    static boolean containsRef(String text, Map<String, String> idMap) {
        if (text == null || idMap == null || text.isEmpty() || idMap.isEmpty()) return false;
        for (var oldId : idMap.keySet()) {
            if (text.contains(oldId)) return true;
        }
        return false;
    }

    private static void scanText(String text, Set<String> out) {
        if (text == null) return;
        var matcher = REF_ID_PATTERN.matcher(text);
        while (matcher.find()) {
            out.add(matcher.group());
        }
    }

    private SessionForkMediaHelper() {
    }
}
