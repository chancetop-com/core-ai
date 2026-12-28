package ai.core.cli.antigravity;

import ai.core.context.Compression;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EarlierChatTest {
    private static Message user(String text) {
        return Message.of(RoleType.USER, text);
    }

    private static Message assistant(String text) {
        return Message.of(RoleType.ASSISTANT, text);
    }

    private static String chat(String earlier) {
        return earlier.substring(earlier.indexOf("<earlier-chat>\n") + 15, earlier.indexOf("\n</earlier-chat>"));
    }

    @Test
    void aFirstMessageHasNothingBeforeIt() {
        assertNull(EarlierChat.before(List.of(user("hi"))));
        assertNull(EarlierChat.before(List.of(Message.of(RoleType.SYSTEM, "You are core-ai."), user("hi"))));
        assertNull(EarlierChat.before(List.of()));
    }

    @Test
    void keepsWhatWasSaidAndLeavesOutTheRest() {
        var call = Message.of(RoleType.ASSISTANT, "Let me look.", null, null, List.of(FunctionCall.of("c1", "function", "read_file", "{}")), "");
        var earlier = EarlierChat.before(List.of(
                Message.of(RoleType.SYSTEM, "You are core-ai."),
                Message.of(RoleType.TOOL, "They set up the project.", Compression.COMPRESSION_TOOL_NAME, "c0", null),
                user("What is in a.txt?"), call,
                Message.of(RoleType.TOOL, "secret file content", "read_file", "c1", null),
                assistant("A greeting."),
                user("<system-reminder>The user interrupted the previous action.</system-reminder>"),
                user("Translate it")));

        assertEquals("""
                Summary of the messages before:
                They set up the project.

                User:
                What is in a.txt?

                Assistant:
                Let me look.

                Assistant:
                A greeting.""", chat(earlier));
    }

    @Test
    void aLongChatKeepsItsNewestMessages() {
        var long1 = "a".repeat(EarlierChat.MAX_CHARS / 2);
        var earlier = chat(EarlierChat.before(List.of(user("the oldest"), assistant(long1), assistant(long1), user("newest"), user("now"))));
        assertTrue(earlier.startsWith("[Older messages are left out.]"), earlier.substring(0, 60));
        assertTrue(earlier.endsWith("User:\nnewest"));
        assertFalse(earlier.contains("the oldest"));
        assertTrue(earlier.length() < EarlierChat.MAX_CHARS + 100);

        var huge = chat(EarlierChat.before(List.of(assistant("b".repeat(EarlierChat.MAX_CHARS) + "the end"), user("now"))));
        assertTrue(huge.endsWith("the end"));
        assertTrue(huge.length() < EarlierChat.MAX_CHARS + 100);
    }
}
