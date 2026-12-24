package ai.core.context;

import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the compressed message window and extracts its synthetic and kept slices.
 *
 * @author xander
 */
final class CompressionPartsBuilder {
    static CompressedParts build(Message systemMsg, String summary, Message preservedUserMsg, List<Message> toKeep) {
        var toolCallId = Compression.COMPRESSION_TOOL_NAME + "_" + System.currentTimeMillis();
        var compressCall = FunctionCall.of(toolCallId, "function", Compression.COMPRESSION_TOOL_NAME, "{}");
        var toolCallMsg = Message.of(RoleType.ASSISTANT, null, null, null, List.of(compressCall), "");
        var toolResultMsg = Message.of(RoleType.TOOL, summary, Compression.COMPRESSION_TOOL_NAME, toolCallId, null);

        var result = new ArrayList<Message>();
        if (systemMsg != null) {
            result.add(systemMsg);
        }
        result.add(toolCallMsg);
        result.add(toolResultMsg);
        if (preservedUserMsg != null) {
            result.add(preservedUserMsg);
        }
        result.addAll(toKeep);
        var sanitized = ToolCallPruning.dropOrphanToolMessages(result);
        var keptStart = (systemMsg != null ? 1 : 0) + 2;
        var kept = keptStart < sanitized.size() ? List.copyOf(sanitized.subList(keptStart, sanitized.size())) : List.<Message>of();
        return new CompressedParts(sanitized, List.of(toolCallMsg, toolResultMsg), kept);
    }

    private CompressionPartsBuilder() {
    }

    record CompressedParts(List<Message> all, List<Message> syntheticMessages, List<Message> keptMessages) {
    }
}
