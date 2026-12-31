package ai.core.context;

import ai.core.llm.LearnedContextWindows;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.LLMStreamException;
import ai.core.utils.MessageTokenCounterUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class EmergencyContextShrinkerTest {
    private static final String SPILL_ROOT_PROPERTY = "core.ai.spill.dir";

    private static CompletionRequest request(List<Message> messages, String model) {
        var req = new CompletionRequest();
        req.messages = messages;
        req.model = model;
        return req;
    }

    @TempDir
    Path spillRoot;

    private String previousSpillRoot;

    @BeforeEach
    void redirectSpillRoot() {
        previousSpillRoot = System.getProperty(SPILL_ROOT_PROPERTY);
        System.setProperty(SPILL_ROOT_PROPERTY, spillRoot.toString());
    }

    @AfterEach
    void restoreSpillRoot() {
        if (previousSpillRoot == null) {
            System.clearProperty(SPILL_ROOT_PROPERTY);
        } else {
            System.setProperty(SPILL_ROOT_PROPERTY, previousSpillRoot);
        }
        LearnedContextWindows.clear();
    }

    @Test
    void recoversInOnModelErrorWhenSingleGiantToolOutputExceedsLearnedWindow() {
        var provider = new CompressionTest.MockLLMProvider("summary");
        var compression = new Compression(
                new CompressionConfig(Boolean.TRUE, 0.80, 1, 100, 10_000, null), provider, "emergency-tool-model");
        var lifecycle = new CompressionLifecycle(compression);
        lifecycle.beforeAgentRun(new AtomicReference<>("inspect"), null);

        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.USER, "run big query"));
        messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("call_big", "function", "bash", "{\"cmd\":\"cat huge.log\"}"))));
        messages.add(Message.of(RoleType.TOOL, "output ".repeat(4000), "bash", "call_big", null));

        var req = request(messages, "emergency-tool-model");
        int beforeTokens = MessageTokenCounterUtil.count(req.messages);
        int beforeCount = req.messages.size();

        boolean recovered = lifecycle.onModelError(req, new LLMStreamException(
                "This model's maximum context length is 2000 tokens. However, you requested 4200 tokens"), null);

        assertTrue(recovered);
        assertEquals(beforeCount, req.messages.size(), "tool message is cleared in-place by count, preserving pairing");
        assertTrue(MessageTokenCounterUtil.count(req.messages) < beforeTokens);
        assertTrue(MessageTokenCounterUtil.count(req.messages) <= 2000);
        assertEquals(RoleType.SYSTEM, req.messages.getFirst().role);
        assertEquals("system prompt", req.messages.getFirst().getTextContent());
        assertTrue(new ToolCallPruning(2, Set.of()).validateMessageStructure(req.messages));
        assertTrue(req.messages.get(3).getTextContent().startsWith(ToolResultMicroCompactor.CLEARED_MARKER_PREFIX));
    }

    @Test
    void recoversInOnModelErrorWhenOnlyTwoMessagesWithGiantUserMessage() {
        var provider = new CompressionTest.MockLLMProvider("summary");
        var compression = new Compression(
                new CompressionConfig(Boolean.TRUE, 0.80, 1, 100, 10_000, null), provider, "emergency-user-model");
        var lifecycle = new CompressionLifecycle(compression);
        lifecycle.beforeAgentRun(new AtomicReference<>("analyze"), null);

        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.USER, "HEAD-MARKER " + "middle ".repeat(3500) + " TAIL-MARKER"));

        var req = request(messages, "emergency-user-model");
        int beforeTokens = MessageTokenCounterUtil.count(req.messages);

        boolean recovered = lifecycle.onModelError(req, new LLMStreamException(
                "This model's maximum context length is 1500 tokens. However, you requested 3800 tokens"), null);

        assertTrue(recovered);
        assertEquals(2, req.messages.size());
        assertTrue(MessageTokenCounterUtil.count(req.messages) < beforeTokens);
        assertTrue(MessageTokenCounterUtil.count(req.messages) <= 1500);
        assertEquals("system prompt", req.messages.getFirst().getTextContent());
        String truncatedUser = req.messages.get(1).getTextContent();
        assertTrue(truncatedUser.contains("HEAD-MARKER"), truncatedUser);
        assertTrue(truncatedUser.contains("TAIL-MARKER"), truncatedUser);
        assertTrue(truncatedUser.contains("[Truncated for context limit:"), truncatedUser);
    }

    @Test
    void fallsBackToEmergencyShrinkerWhenForceCompressResultStillExceedsLearnedWindow() {
        var provider = new CompressionTest.MockLLMProvider("short summary");
        var compression = new Compression(
                new CompressionConfig(Boolean.TRUE, 0.80, 1, 100, 20_000, null), provider, "partial-shrink-model");
        var lifecycle = new CompressionLifecycle(compression);
        lifecycle.beforeAgentRun(new AtomicReference<>("debug"), null);

        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        for (int i = 0; i < 4; i++) {
            messages.add(Message.of(RoleType.USER, "earlier question " + i + " " + "context ".repeat(200)));
            messages.add(Message.of(RoleType.ASSISTANT, "earlier answer " + i + " " + "reply ".repeat(200)));
        }
        messages.add(Message.of(RoleType.USER, "latest question"));
        messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("call_latest", "function", "read_file", "{}"))));
        messages.add(Message.of(RoleType.TOOL, "huge recent tool result ".repeat(2000), "read_file", "call_latest", null));

        var req = request(messages, "partial-shrink-model");
        boolean recovered = lifecycle.onModelError(req, new LLMStreamException(
                "This model's maximum context length is 2000 tokens. However, you requested 7000 tokens"), null);

        assertTrue(recovered);
        assertTrue(MessageTokenCounterUtil.count(req.messages) <= 2000);
        assertTrue(new ToolCallPruning(2, Set.of()).validateMessageStructure(req.messages));
    }

    @Test
    void returnsFalseCleanlyWhenNothingCanBeShrunkFurther() {
        var provider = new CompressionTest.MockLLMProvider("summary");
        var compression = new Compression(
                new CompressionConfig(Boolean.TRUE, 0.80, 1, 100, 10_000, null), provider, "unshrinkable-model");
        var lifecycle = new CompressionLifecycle(compression);
        lifecycle.beforeAgentRun(new AtomicReference<>("hello"), null);

        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "huge immutable system prompt ".repeat(600)));
        messages.add(Message.of(RoleType.USER, "short question"));

        var req = request(messages, "unshrinkable-model");
        int beforeTokens = MessageTokenCounterUtil.count(req.messages);

        boolean recovered = lifecycle.onModelError(req, new LLMStreamException(
                "This model's maximum context length is 1000 tokens. However, you requested 2500 tokens"), null);

        assertFalse(recovered);
        assertEquals(beforeTokens, MessageTokenCounterUtil.count(req.messages));
    }

    @Test
    void stage1StopsEarlyAndSpillsClearedToolsAndProtectsMemoryCompress() throws IOException {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system"));
        messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("call_mem", "function", Compression.COMPRESSION_TOOL_NAME, "{}"))));
        Message summary = Message.of(RoleType.TOOL, "summary ".repeat(400),
                Compression.COMPRESSION_TOOL_NAME, "call_mem", null);
        messages.add(summary);
        messages.add(Message.of(RoleType.ASSISTANT, null, null, null, List.of(
                FunctionCall.of("c1", "function", "read_file", "{}"),
                FunctionCall.of("c2", "function", "grep", "{}"))));
        String firstToolText = "FIRST-TOOL-DATA " + "alpha ".repeat(1500);
        Message firstTool = Message.of(RoleType.TOOL, firstToolText, "read_file", "c1", null);
        Message secondTool = Message.of(RoleType.TOOL, "SECOND-TOOL-DATA " + "beta ".repeat(500), "grep", "c2", null);
        messages.add(firstTool);
        messages.add(secondTool);

        List<Message> shrunk = EmergencyContextShrinker.shrink(messages, 1500, "stage1-session", null, true);

        assertNotSame(messages, shrunk);
        assertSame(summary, shrunk.get(2), "memory_compress must not be cleared in stage 1");
        assertNotSame(firstTool, shrunk.get(4));
        assertEquals(firstToolText, firstTool.getTextContent(), "original message must not be mutated");
        assertTrue(shrunk.get(4).getTextContent().startsWith(ToolResultMicroCompactor.CLEARED_MARKER_PREFIX));
        assertTrue(shrunk.get(4).getTextContent().contains("full output saved at "));
        assertSame(secondTool, shrunk.get(5), "stage 1 must stop early once below target tokens");
        assertTrue(MessageTokenCounterUtil.count(shrunk) <= (int) (1500 * 0.85));

        try (var files = Files.list(spillRoot.resolve("stage1-session"))) {
            List<Path> spilled = files.toList();
            assertEquals(1, spilled.size());
            assertEquals(firstToolText, Files.readString(spilled.getFirst()));
        }
    }

    @Test
    void stage2TruncatesOlderMessagesBeforeFinalUserAndPreservesNonTextParts() {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system"));
        messages.add(Message.of(RoleType.USER, "OLD-HEAD " + "old ".repeat(1200) + " OLD-TAIL"));
        Message assistantWithReasoning = Message.of(RoleType.ASSISTANT, "reply ".repeat(100),
                null, null, null, "thinking ".repeat(800));
        messages.add(assistantWithReasoning);
        Message finalUser = new Message();
        finalUser.role = RoleType.USER;
        finalUser.content = List.of(Content.of("FINAL-USER-QUESTION"),
                Content.of(Content.ImageUrl.of("https://example.com/img.png", "png")));
        messages.add(finalUser);

        List<Message> shrunk = EmergencyContextShrinker.shrink(messages, 2000, "stage2-session", null, true);

        assertNotSame(messages, shrunk);
        assertTrue(MessageTokenCounterUtil.count(shrunk) <= (int) (2000 * 0.85));
        assertTrue(shrunk.get(1).getTextContent().contains("OLD-HEAD"));
        assertTrue(shrunk.get(1).getTextContent().contains("OLD-TAIL"));
        assertTrue(shrunk.get(1).getTextContent().contains("full content saved at "));
        assertSame(finalUser, shrunk.get(3), "final user message stays intact when older messages suffice");
    }
}
