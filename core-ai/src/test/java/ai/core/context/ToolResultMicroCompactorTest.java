package ai.core.context;

import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class ToolResultMicroCompactorTest {
    private static final String SPILL_ROOT_PROPERTY = "core.ai.spill.dir";

    private static List<Message> conversationWithToolResults(int count, int repeatsPerTool) {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.USER, "analyze the repository"));
        for (int i = 0; i < count; i++) {
            String callId = "call_" + i;
            String toolName = "read_file";
            messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                    List.of(FunctionCall.of(callId, "function", toolName, "{\"i\":" + i + "}"))));
            messages.add(Message.of(RoleType.TOOL, "payload_" + i + " " + "token ".repeat(repeatsPerTool),
                    toolName, callId, null));
        }
        return messages;
    }

    private static String extractSavedPath(String text) {
        String marker = "full output saved at ";
        int idx = text.indexOf(marker);
        if (idx < 0) {
            return null;
        }
        int end = text.indexOf(']', idx + marker.length());
        return end >= 0 ? text.substring(idx + marker.length(), end).trim() : null;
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
    }

    @Test
    void doesNotMutateWhenBelowThreshold() {
        List<Message> messages = conversationWithToolResults(9, 450);
        int tokens = MessageTokenCounterUtil.count(messages);
        int maxContextTokens = tokens * 2;

        List<Message> result = ToolResultMicroCompactor.compact(messages, maxContextTokens, 0.80, "s1", null, true);

        assertSame(messages, result);
        assertFalse(Files.exists(spillRoot.resolve("s1")));
    }

    @Test
    void doesNotMutateWhenSavingsAreBelowClearAtLeastFloor() {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.USER, "filler ".repeat(14_000)));
        for (int i = 0; i < 7; i++) {
            String callId = "call_" + i;
            messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                    List.of(FunctionCall.of(callId, "function", "read_file", "{}"))));
            messages.add(Message.of(RoleType.TOOL, "word ".repeat(400), "read_file", callId, null));
        }

        List<Message> result = ToolResultMicroCompactor.compact(messages, 20_000, 0.80, "floor-session", null, true);

        assertSame(messages, result);
        assertFalse(Files.exists(spillRoot.resolve("floor-session")));
    }

    @Test
    void clearsOnlyEligibleStaleToolResultsAndPreservesProtectedAndRecentOnes() {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("call_mem", "function", Compression.COMPRESSION_TOOL_NAME, "{}"))));
        Message memorySummary = Message.of(RoleType.TOOL, "summary ".repeat(600),
                Compression.COMPRESSION_TOOL_NAME, "call_mem", null);
        messages.add(memorySummary);

        Message staleBulky1 = Message.of(RoleType.TOOL, "stale_one ".repeat(600), "grep", "call_s1", null);
        Message staleSmall = Message.of(RoleType.TOOL, "tiny output", "echo", "call_small", null);
        Message staleImage = new Message();
        staleImage.role = RoleType.TOOL;
        staleImage.name = "screenshot";
        staleImage.toolCallId = "call_img";
        staleImage.content = List.of(Content.of("caption ".repeat(500)),
                Content.of(Content.ImageUrl.of("https://example.com/a.png", "png")));
        Message staleAlreadyCleared = Message.of(RoleType.TOOL,
                "[Cleared stale tool output: read_file, ~800 tokens removed] " + "pad ".repeat(400),
                "read_file", "call_cleared", null);
        Message staleBulky2 = Message.of(RoleType.TOOL, "stale_two ".repeat(600), "read_file", "call_s2", null);

        messages.add(Message.of(RoleType.ASSISTANT, null, null, null, List.of(
                FunctionCall.of("call_s1", "function", "grep", "{}"),
                FunctionCall.of("call_small", "function", "echo", "{}"),
                FunctionCall.of("call_img", "function", "screenshot", "{}"),
                FunctionCall.of("call_cleared", "function", "read_file", "{}"),
                FunctionCall.of("call_s2", "function", "read_file", "{}"))));
        messages.add(staleBulky1);
        messages.add(staleSmall);
        messages.add(staleImage);
        messages.add(staleAlreadyCleared);
        messages.add(staleBulky2);

        List<Message> recentTools = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String callId = "call_recent_" + i;
            messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                    List.of(FunctionCall.of(callId, "function", "read_file", "{}"))));
            Message recent = Message.of(RoleType.TOOL, "recent_" + i + " " + "data ".repeat(400),
                    "read_file", callId, null);
            recentTools.add(recent);
            messages.add(recent);
        }

        int totalTokens = MessageTokenCounterUtil.count(messages);
        List<Message> result = ToolResultMicroCompactor.compact(messages, totalTokens, 0.80, "filter-session", null, false);

        assertNotSame(messages, result);
        assertEquals(messages.size(), result.size());
        assertSame(memorySummary, result.get(2));
        assertTrue(result.get(4).getTextContent().startsWith(ToolResultMicroCompactor.CLEARED_MARKER_PREFIX));
        assertTrue(result.get(4).getTextContent().contains("grep"));
        assertSame(staleSmall, result.get(5));
        assertSame(staleImage, result.get(6));
        assertSame(staleAlreadyCleared, result.get(7));
        assertTrue(result.get(8).getTextContent().startsWith(ToolResultMicroCompactor.CLEARED_MARKER_PREFIX));
        assertTrue(result.get(8).getTextContent().contains("read_file"));

        for (int i = 0; i < 6; i++) {
            assertSame(recentTools.get(i), result.get(10 + i * 2), "recent tool result " + i + " must stay untouched");
        }
    }

    @Test
    void doesNotMutateOriginalMessageInstancesInPlace() {
        List<Message> messages = conversationWithToolResults(9, 600);
        Message originalTool = messages.get(3);
        String originalText = originalTool.getTextContent();
        String trackingId = originalTool.ensureContextTrackingId();
        int totalTokens = MessageTokenCounterUtil.count(messages);

        List<Message> result = ToolResultMicroCompactor.compact(messages, totalTokens, 0.80, "immut-session", null, false);

        assertNotSame(messages, result);
        Message replaced = result.get(3);
        assertNotSame(originalTool, replaced);
        assertEquals(originalText, originalTool.getTextContent());
        assertEquals(RoleType.TOOL, replaced.role);
        assertEquals(originalTool.name, replaced.name);
        assertEquals(originalTool.toolCallId, replaced.toolCallId);
        assertEquals(trackingId, replaced.contextTrackingId());
        assertTrue(replaced.getTextContent().startsWith(ToolResultMicroCompactor.CLEARED_MARKER_PREFIX));
        assertFalse(replaced.getTextContent().contains("full output saved at"));
    }

    @Test
    void spillsUnspilledContentAndPreservesExistingSpillPathWithoutRespilling() throws IOException {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.USER, "inspect logs"));

        String rawUnspilled = "UNSPILLED-MARKER " + "logline ".repeat(700);
        String existingPath = "/tmp/core-ai/existing/already_spilled.txt";
        String alreadySpilled = "[Tool result truncated]\nTool: bash\nFile: " + existingPath + "\n"
                + "preview ".repeat(700) + "\nFile path: " + existingPath;

        messages.add(Message.of(RoleType.ASSISTANT, null, null, null, List.of(
                FunctionCall.of("c0", "function", "read_file", "{}"),
                FunctionCall.of("c1", "function", "bash", "{}"))));
        messages.add(Message.of(RoleType.TOOL, rawUnspilled, "read_file", "c0", null));
        messages.add(Message.of(RoleType.TOOL, alreadySpilled, "bash", "c1", null));

        for (int i = 0; i < 6; i++) {
            String callId = "recent_" + i;
            messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                    List.of(FunctionCall.of(callId, "function", "read_file", "{}"))));
            messages.add(Message.of(RoleType.TOOL, "recent " + "word ".repeat(350), "read_file", callId, null));
        }

        int totalTokens = MessageTokenCounterUtil.count(messages);
        List<Message> result = ToolResultMicroCompactor.compact(messages, totalTokens, 0.80, "spill-session", null, true);

        assertNotSame(messages, result);
        String clearedUnspilled = result.get(3).getTextContent();
        String savedPath = extractSavedPath(clearedUnspilled);
        assertNotNull(savedPath, clearedUnspilled);
        assertTrue(savedPath.startsWith(spillRoot.toString()), savedPath);
        assertEquals(rawUnspilled, Files.readString(Path.of(savedPath)));

        String clearedExisting = result.get(4).getTextContent();
        assertEquals(existingPath, extractSavedPath(clearedExisting));

        try (var files = Files.list(spillRoot.resolve("spill-session"))) {
            assertEquals(1, files.count(), "already-spilled tool result must not be spilled a second time");
        }
    }

    @Test
    void doesNotFalseMatchFileLineInUnspilledToolOutputAndStillSpillsToStore() throws IOException {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.USER, "read readme"));

        String rawReadme = "Documentation overview\nFile: some/doc.txt\nFile path: /not/a/real/spill\n"
                + "content ".repeat(1400);
        messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("c0", "function", "read_file", "{}"))));
        messages.add(Message.of(RoleType.TOOL, rawReadme, "read_file", "c0", null));

        for (int i = 0; i < 6; i++) {
            String callId = "recent_" + i;
            messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
                    List.of(FunctionCall.of(callId, "function", "read_file", "{}"))));
            messages.add(Message.of(RoleType.TOOL, "recent " + "word ".repeat(350), "read_file", callId, null));
        }

        int totalTokens = MessageTokenCounterUtil.count(messages);
        List<Message> result = ToolResultMicroCompactor.compact(messages, totalTokens, 0.80, "false-match-session", null, true);

        assertNotSame(messages, result);
        String cleared = result.get(3).getTextContent();
        String savedPath = extractSavedPath(cleared);
        assertNotNull(savedPath, cleared);
        assertNotEquals("some/doc.txt", savedPath, "must not false-match File: line in normal tool output");
        assertNotEquals("/not/a/real/spill", savedPath, "must not false-match File path: line in normal tool output");
        assertTrue(savedPath.startsWith(spillRoot.toString()), savedPath);
        assertEquals(rawReadme, Files.readString(Path.of(savedPath)));
    }

    @Test
    void respectsLowerCompressionTriggerThreshold() {
        List<Message> messages = conversationWithToolResults(12, 500);
        int totalTokens = MessageTokenCounterUtil.count(messages);
        int maxContextTokens = (int) (totalTokens / 0.55);

        List<Message> skippedAtDefault = ToolResultMicroCompactor.compact(messages, maxContextTokens, 0.80, "t1", null, false);
        assertSame(messages, skippedAtDefault);

        List<Message> compactedAtLowerThreshold = ToolResultMicroCompactor.compact(messages, maxContextTokens, 0.50, "t1", null, false);
        assertNotSame(messages, compactedAtLowerThreshold);
        assertTrue(MessageTokenCounterUtil.count(compactedAtLowerThreshold) < totalTokens);
    }

    @Test
    void beforeModelSkipsLlmSummarizationWhenMicroCompactionBringsTokensBelowThreshold() {
        var provider = new CountingLLMProvider("should not be called");
        List<Message> messages = conversationWithToolResults(9, 600);
        int totalTokens = MessageTokenCounterUtil.count(messages);
        int windowTokens = (int) (totalTokens / 0.85);
        var config = new CompressionConfig(Boolean.TRUE, 0.80, 1, 100, windowTokens, null);
        var compression = new Compression(config, provider, "test-model");
        var lifecycle = new CompressionLifecycle(compression);
        lifecycle.beforeAgentRun(new AtomicReference<>("inspect"), null);

        var request = new CompletionRequest();
        request.messages = messages;
        int beforeTokens = MessageTokenCounterUtil.count(request.messages);

        lifecycle.beforeModel(request, null);

        assertEquals(0, provider.calls(), "LLM summarization must be skipped after micro-compaction relieves context pressure");
        assertTrue(MessageTokenCounterUtil.count(request.messages) < beforeTokens);
        assertTrue(request.messages.get(3).getTextContent().startsWith(ToolResultMicroCompactor.CLEARED_MARKER_PREFIX));
    }

    private static final class CountingLLMProvider extends CompressionTest.MockLLMProvider {
        private int callCount;

        private CountingLLMProvider(String summary) {
            super(summary);
        }

        private int calls() {
            return callCount;
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            callCount++;
            return super.doCompletion(request);
        }
    }
}
