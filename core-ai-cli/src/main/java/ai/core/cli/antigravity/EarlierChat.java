package ai.core.cli.antigravity;

import ai.core.agent.LiveMessages;
import ai.core.context.Compression;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;

import java.util.ArrayDeque;
import java.util.List;

/**
 * What was said in a chat before Antigravity took it over, for the first message of the conversation agy starts. The
 * tool calls are left out: their results are in the project, and agy could not repeat them with tools it does not have.
 *
 * @author xander
 */
final class EarlierChat {
    static final int MAX_CHARS = 60_000;
    private static final String INTRODUCTION = """
            This chat began with another model, and you are taking it over. Below is what was said so far, without the \
            tool calls. Files may have changed since then, so look at them before you rely on it. \
            Don't answer the earlier messages again; the user's new message comes after them.
            """;

    /** @return null when the newest question is the first thing anybody said */
    static String before(List<Message> messages) {
        int question = LiveMessages.lastQuestion(messages);
        var parts = new ArrayDeque<String>();
        int left = MAX_CHARS;
        boolean cut = false;
        for (int i = question - 1; i >= 0 && !cut; i--) {
            var part = part(messages.get(i));
            if (part == null) continue;
            cut = part.length() > left;
            // the newest message always gets in, if only its end
            if (!cut) parts.addFirst(part);
            else if (parts.isEmpty()) parts.addFirst(part.substring(part.length() - left));
            left -= part.length();
        }
        if (parts.isEmpty()) return null;
        if (cut) parts.addFirst("[Older messages are left out.]");
        return INTRODUCTION + "\n<earlier-chat>\n" + String.join("\n\n", parts) + "\n</earlier-chat>";
    }

    private static String part(Message message) {
        var text = message.getTextContent();
        if (text == null || text.isBlank()) return null;
        if (message.role == RoleType.USER) return isNote(text) ? null : "User:\n" + text.strip();
        if (message.role == RoleType.ASSISTANT) return "Assistant:\n" + text.strip();
        // stands for the messages core-ai no longer keeps word for word
        return Compression.COMPRESSION_TOOL_NAME.equals(message.name) ? "Summary of the messages before:\n" + text.strip() : null;
    }

    /** Written by core-ai for its own model, in the user's name. */
    private static boolean isNote(String text) {
        return text.startsWith("<system-reminder>") || text.startsWith("<task-notification>");
    }

    private EarlierChat() {
    }
}
