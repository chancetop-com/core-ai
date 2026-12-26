package ai.core.agent;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * @author stephen
 */
final class MessageNormalizer {
    /**
     * Answers the tool calls a cancelled turn left open. The answer goes right behind the call: providers
     * reject a conversation in which anything else, such as the marker of a stop request, comes first.
     */
    static void normalize(Node<?> node) {
        var messages = LiveMessages.snapshot(node.getMessages());
        Set<String> answered = new HashSet<>();
        for (var message : messages) {
            if (message.role == RoleType.TOOL && message.toolCallId != null) answered.add(message.toolCallId);
        }
        var repaired = new ArrayList<Message>(messages.size() + 1);
        var missing = new ArrayList<Message>();
        for (var message : messages) {
            // results that are there already stay first
            if (message.role != RoleType.TOOL) {
                repaired.addAll(missing);
                missing.clear();
            }
            repaired.add(message);
            if (message.role != RoleType.ASSISTANT || message.toolCalls == null) continue;
            for (var call : message.toolCalls) {
                if (answered.add(call.id)) missing.add(cancelled(call.id));
            }
        }
        repaired.addAll(missing);
        if (repaired.size() == messages.size()) return;
        LiveMessages.replaceFirst(node.getMessages(), messages.size(), repaired);
    }

    private static Message cancelled(String callId) {
        return Message.of(RoleType.TOOL, "Error: Tool execution was cancelled or interrupted.", "system", callId, null);
    }

    private MessageNormalizer() {
    }
}
