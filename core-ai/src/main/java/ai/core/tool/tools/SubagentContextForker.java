package ai.core.tool.tools;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.context.ToolCallPruning;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.media.MediaRef;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Produces a protocol-valid, deep-copied snapshot of a parent agent's conversation history so a
 * newly spawned forked subagent starts with full prior context while keeping its own system prompt
 * and never sharing mutable message state with the parent.
 *
 * @author Stephen
 */
final class SubagentContextForker {
    static void seedFromParent(Agent child, ExecutionContext parentContext) {
        if (child == null || parentContext == null) return;
        var supplier = parentContext.getParentMessagesSupplier();
        if (supplier == null) return;
        var prefix = snapshotParentPrefix(supplier.get());
        if (!prefix.isEmpty()) {
            child.restoreHistory(prefix);
        }
    }

    static List<Message> snapshotParentPrefix(List<Message> parentMessages) {
        if (parentMessages == null || parentMessages.isEmpty()) return List.of();
        var nonSystem = new ArrayList<Message>(parentMessages.size());
        for (var message : parentMessages) {
            if (message != null && message.role != RoleType.SYSTEM) {
                nonSystem.add(message);
            }
        }
        int validEnd = findCompleteTurnEnd(nonSystem);
        if (validEnd <= 0) return List.of();
        var trimmed = nonSystem.subList(0, validEnd);
        var sanitized = ToolCallPruning.dropOrphanToolMessages(trimmed);
        var copied = new ArrayList<Message>(sanitized.size());
        for (var message : sanitized) {
            copied.add(copyMessage(message));
        }
        return copied;
    }

    private static int findCompleteTurnEnd(List<Message> messages) {
        int end = messages.size();
        while (end > 0) {
            int idx = end - 1;
            while (idx >= 0 && messages.get(idx).role == RoleType.TOOL) {
                idx--;
            }
            if (idx < 0) return 0;
            var candidate = messages.get(idx);
            if (!hasToolCalls(candidate)) {
                return idx < end - 1 ? idx + 1 : end;
            }
            if (allToolCallsAnswered(candidate, messages, idx + 1, end)) {
                return end;
            }
            end = idx;
        }
        return end;
    }

    private static boolean hasToolCalls(Message message) {
        return message.role == RoleType.ASSISTANT && message.toolCalls != null && !message.toolCalls.isEmpty();
    }

    private static boolean allToolCallsAnswered(Message assistant, List<Message> messages, int toolStart, int toolEnd) {
        Set<String> answered = new HashSet<>();
        for (int i = toolStart; i < toolEnd; i++) {
            var toolMsg = messages.get(i);
            if (toolMsg.toolCallId != null) {
                answered.add(toolMsg.toolCallId);
            }
        }
        for (var call : assistant.toolCalls) {
            if (call == null || call.id == null || !answered.contains(call.id)) {
                return false;
            }
        }
        return true;
    }

    private static Message copyMessage(Message source) {
        var copy = new Message();
        copy.role = source.role;
        copy.reasoningContent = source.reasoningContent;
        copy.name = source.name;
        copy.toolCallId = source.toolCallId;
        if (source.content != null) {
            var parts = new ArrayList<Content>(source.content.size());
            for (var part : source.content) {
                parts.add(part == null ? null : copyContent(part));
            }
            copy.content = parts;
        }
        if (source.toolCalls != null) {
            var calls = new ArrayList<FunctionCall>(source.toolCalls.size());
            for (var call : source.toolCalls) {
                calls.add(call == null ? null : copyFunctionCall(call));
            }
            copy.toolCalls = calls;
        }
        return copy;
    }

    private static Content copyContent(Content source) {
        var copy = new Content();
        copy.type = source.type;
        copy.text = source.text;
        copy.imageUrl = copyImageUrl(source.imageUrl);
        copy.imageRef = copyMediaRef(source.imageRef);
        copy.file = copyFileContent(source.file);
        copy.video = copyVideoContent(source.video);
        return copy;
    }

    private static Content.ImageUrl copyImageUrl(Content.ImageUrl source) {
        if (source == null) return null;
        var copy = new Content.ImageUrl();
        copy.url = source.url;
        copy.format = source.format;
        copy.detail = source.detail;
        return copy;
    }

    private static MediaRef copyMediaRef(MediaRef source) {
        if (source == null) return null;
        var copy = new MediaRef();
        copy.id = source.id;
        copy.kind = source.kind;
        copy.container = source.container;
        copy.blobName = source.blobName;
        copy.path = source.path;
        copy.url = source.url;
        copy.mediaType = source.mediaType;
        copy.format = source.format;
        copy.sizeBytes = source.sizeBytes;
        copy.sha256 = source.sha256;
        copy.etag = source.etag;
        copy.displayName = source.displayName;
        copy.source = source.source;
        return copy;
    }

    private static Content.FileContent copyFileContent(Content.FileContent source) {
        if (source == null) return null;
        var copy = new Content.FileContent();
        copy.fileId = source.fileId;
        copy.filename = source.filename;
        copy.fileData = source.fileData;
        return copy;
    }

    private static Content.VideoContent copyVideoContent(Content.VideoContent source) {
        if (source == null) return null;
        var copy = new Content.VideoContent();
        copy.uri = source.uri;
        copy.mediaType = source.mediaType;
        copy.filename = source.filename;
        return copy;
    }

    private static FunctionCall copyFunctionCall(FunctionCall source) {
        var copy = new FunctionCall();
        copy.id = source.id;
        copy.type = source.type;
        copy.index = source.index;
        if (source.function != null) {
            var fn = new FunctionCall.Function();
            fn.name = source.function.name;
            fn.arguments = source.function.arguments;
            copy.function = fn;
        }
        copy.extraContent = copyExtraContent(source.extraContent);
        return copy;
    }

    private static Map<String, Object> copyExtraContent(Map<String, Object> source) {
        if (source == null) return null;
        var copy = new LinkedHashMap<String, Object>(source.size());
        for (var entry : source.entrySet()) {
            copy.put(entry.getKey(), copyExtraValue(entry.getValue()));
        }
        return copy;
    }

    private static Object copyExtraValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<Object, Object>(map.size());
            for (var entry : map.entrySet()) {
                copy.put(entry.getKey(), copyExtraValue(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof List<?> list) {
            var copy = new ArrayList<Object>(list.size());
            for (var item : list) {
                copy.add(copyExtraValue(item));
            }
            return copy;
        }
        return value;
    }

    private SubagentContextForker() {
    }
}
