package ai.core.context;

import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.sandbox.Sandbox;
import ai.core.utils.MessageTokenCounterUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * @author stephen
 */
class CompressionArchiveTest {
    private static final String ARCHIVE_MARKER_LINE = "The full text of the";
    private static final String SPILL_ROOT_PROPERTY = "core.ai.spill.dir";

    private static List<Message> detailedMessages() {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.USER, "OLD-DETAIL-MARKER question " + "detail ".repeat(80)));
        String callId = "call_read";
        messages.add(Message.of(RoleType.ASSISTANT, null, null, null,
            List.of(FunctionCall.of(callId, "function", "read_file", "{\"file_path\":\"Note.md\"}"))));
        messages.add(Message.of(RoleType.TOOL, "read result " + "line ".repeat(80), "read_file", callId, null));
        messages.add(Message.of(RoleType.ASSISTANT, "answer 0 " + "result ".repeat(80)));
        for (int i = 1; i < 8; i++) {
            messages.add(Message.of(RoleType.USER, "question " + i + " " + "detail ".repeat(80)));
            messages.add(Message.of(RoleType.ASSISTANT, "answer " + i + " " + "result ".repeat(80)));
        }
        messages.add(Message.of(RoleType.USER, "final question"));
        return messages;
    }

    private static String summaryText(List<Message> messages) {
        return messages.stream()
            .filter(message -> message.role == RoleType.TOOL && Compression.COMPRESSION_TOOL_NAME.equals(message.name))
            .findFirst()
            .map(Message::getTextContent)
            .orElse(null);
    }

    private static String archivePath(String text) {
        for (String line : text.split("\n")) {
            if (!line.contains(ARCHIVE_MARKER_LINE)) {
                continue;
            }
            int index = line.indexOf("is saved at: ");
            if (index >= 0) {
                return line.substring(index + "is saved at: ".length()).trim();
            }
        }
        return null;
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
    void compressionArchivesOriginalTextAndAppendsADirectoryToTheSummary() throws IOException {
        var provider = new CompressionTest.MockLLMProvider("Short summary", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 2, 100, provider, "test-model", "test-model");
        var messages = detailedMessages();

        var result = compression.compress(messages, "archive-test-session", null);

        assertNotSame(messages, result);
        String summaryText = summaryText(result);
        assertNotNull(summaryText);
        assertTrue(summaryText.contains("[Compressed History Archive]"), summaryText);
        assertTrue(summaryText.contains("Directory (~2k-token spans, 1-based line numbers):"), summaryText);
        assertTrue(summaryText.contains("read_file(file_path="), summaryText);
        assertTrue(summaryText.contains("L1-"), summaryText);
        assertTrue(summaryText.contains("Earlier archive files (from prior compactions):\n(none)"), summaryText);

        String path = archivePath(summaryText);
        assertNotNull(path);
        assertTrue(path.startsWith(spillRoot.toString()), path);
        assertTrue(path.contains("archive-test-session"), path);
        String archived = Files.readString(Path.of(path));
        assertTrue(archived.contains("OLD-DETAIL-MARKER"), "archive keeps the original text");
        assertTrue(archived.startsWith("[1] USER"), archived.substring(0, Math.min(80, archived.length())));
        assertTrue(archived.contains("Tool call read_file: {\"file_path\":\"Note.md\"}"), archived);
        assertTrue(archived.contains("TOOL result (read_file)"), archived);
    }

    @Test
    void archiveWrapsLongLinesSoReadFileDoesNotTruncateThem() throws IOException {
        var provider = new CompressionTest.MockLLMProvider("Short summary", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 1, 100, provider, "test-model", "test-model");
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        String longLine = "LONG-LINE-START " + "x".repeat(4000) + " LONG-LINE-END";
        messages.add(Message.of(RoleType.USER, longLine));
        messages.add(Message.of(RoleType.ASSISTANT, "ack"));
        messages.add(Message.of(RoleType.USER, "question 2 " + "detail ".repeat(80)));
        messages.add(Message.of(RoleType.ASSISTANT, "answer 2 " + "result ".repeat(80)));
        messages.add(Message.of(RoleType.USER, "question 3 " + "detail ".repeat(80)));
        messages.add(Message.of(RoleType.ASSISTANT, "answer 3 " + "result ".repeat(80)));
        messages.add(Message.of(RoleType.USER, "final question"));

        var result = compression.compress(messages, "archive-wrap-session", null);
        String text = summaryText(result);
        String path = archivePath(text);
        assertNotNull(path, text);
        String archived = Files.readString(Path.of(path));

        for (String line : archived.split("\n")) {
            assertTrue(line.length() <= 1500, "archive lines must stay readable by read_file, was " + line.length());
        }
        String joined = archived.replace("\n", "");
        assertTrue(joined.contains("LONG-LINE-START"), "wrapped lines keep the start of the long line");
        assertTrue(joined.contains("LONG-LINE-END"), "wrapped lines keep the end of the long line");
    }

    @Test
    void archiveWrappingNeverSplitsASurrogatePair() throws IOException {
        var provider = new CompressionTest.MockLLMProvider("Short summary", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 1, 100, provider, "test-model", "test-model");
        String emoji = "\uD83D\uDE00";
        String line = "a".repeat(1499) + emoji + "b".repeat(20);
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.ASSISTANT, "ack"));
        messages.add(Message.of(RoleType.USER, line));
        messages.add(Message.of(RoleType.ASSISTANT, "answer " + "result ".repeat(80)));
        messages.add(Message.of(RoleType.USER, "question " + "detail ".repeat(80)));
        messages.add(Message.of(RoleType.ASSISTANT, "answer " + "result ".repeat(80)));
        messages.add(Message.of(RoleType.USER, "final question"));

        var result = compression.compress(messages, "archive-emoji-session", null);

        String text = summaryText(result);
        String path = archivePath(text);
        assertNotNull(path, text);
        String archived = Files.readString(Path.of(path), StandardCharsets.UTF_8);
        assertTrue(archived.contains(emoji), "the emoji must survive wrapping");
        assertFalse(archived.contains("?"), "no replacement characters expected");
        for (String archivedLine : archived.split("\n")) {
            if (!archivedLine.isEmpty()) {
                assertFalse(Character.isHighSurrogate(archivedLine.charAt(archivedLine.length() - 1)),
                    "a wrapped line must not end with half of a surrogate pair");
            }
        }
    }

    @Test
    void archiveIsUploadedToTheSandboxWhenOneIsUsed() {
        var provider = new CompressionTest.MockLLMProvider("Short summary", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 2, 100, provider, "test-model", "test-model");
        Sandbox sandbox = mock(Sandbox.class);
        List<String> uploadedPaths = new ArrayList<>();
        List<String> uploadedContents = new ArrayList<>();
        doAnswer(invocation -> {
            uploadedPaths.add(invocation.getArgument(0));
            uploadedContents.add(new String(invocation.<byte[]>getArgument(1), StandardCharsets.UTF_8));
            return null;
        }).when(sandbox).uploadFile(anyString(), any(byte[].class));

        var result = compression.compress(detailedMessages(), "archive-sandbox-session", sandbox);

        assertEquals(1, uploadedPaths.size());
        String sandboxPath = uploadedPaths.getFirst();
        assertTrue(sandboxPath.startsWith("/tmp/core-ai/archive-sandbox-session/compact_"), sandboxPath);
        assertTrue(uploadedContents.getFirst().contains("OLD-DETAIL-MARKER"));
        String summaryText = summaryText(result);
        assertTrue(summaryText.contains(sandboxPath), summaryText);
        Path localPath = spillRoot.resolve("archive-sandbox-session")
            .resolve(Objects.requireNonNull(Path.of(sandboxPath).getFileName()).toString());
        assertFalse(Files.exists(localPath), "a sandbox archive must not also be written to the local spill directory");
    }

    @Test
    void sandboxUploadFailureKeepsTheSummaryWithoutAnArchiveSection() {
        var provider = new CompressionTest.MockLLMProvider("Short summary", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 2, 100, provider, "test-model", "test-model");
        Sandbox sandbox = mock(Sandbox.class);
        doThrow(new IllegalStateException("sandbox is down")).when(sandbox).uploadFile(anyString(), any(byte[].class));

        var result = compression.compress(detailedMessages(), "archive-degraded-session", sandbox);

        assertNotSame(detailedMessages(), result);
        String summaryText = summaryText(result);
        assertTrue(summaryText.contains("[Previous Conversation Summary]"), summaryText);
        assertTrue(summaryText.contains("Short summary"), summaryText);
        assertFalse(summaryText.contains("[Compressed History Archive]"), summaryText);
    }

    @Test
    void archiveIsSkippedWhenDisabled() {
        var provider = new CompressionTest.MockLLMProvider("Short summary", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 2, 100, provider, "test-model", "test-model");

        var result = compression.compress(detailedMessages(), "archive-disabled-session", null, false);

        String summaryText = summaryText(result);
        assertTrue(summaryText.contains("Short summary"), summaryText);
        assertFalse(summaryText.contains("[Compressed History Archive]"), summaryText);
        assertFalse(Files.exists(spillRoot.resolve("archive-disabled-session")));
    }

    @Test
    void archiveIsKeptOnlyWhenItShrinksTheContextAndDoesNotUndoThresholdRelief() {
        var plain = List.of(Message.of(RoleType.ASSISTANT, "word ".repeat(80)));
        var archived = List.of(Message.of(RoleType.ASSISTANT, "word ".repeat(680)));
        var archivedBeyondOriginal = List.of(Message.of(RoleType.ASSISTANT, "word ".repeat(1200)));
        int plainTokens = MessageTokenCounterUtil.count(plain);
        int archivedTokens = MessageTokenCounterUtil.count(archived);
        int originalContextTokens = MessageTokenCounterUtil.count(archivedBeyondOriginal);

        assertTrue(plainTokens < archivedTokens && archivedTokens < originalContextTokens,
            "fixture: plain < archived < original context");
        assertTrue(CompressionArchive.keepsCompression(archived, plain, originalContextTokens, archivedTokens + 100),
            "plain and archived results stay below the trigger");
        assertFalse(CompressionArchive.keepsCompression(archived, plain, originalContextTokens, (plainTokens + archivedTokens) / 2),
            "archive pushes a below-trigger result back over the trigger");
        assertTrue(CompressionArchive.keepsCompression(archived, plain, originalContextTokens, plainTokens),
            "plain result already reaches the trigger, archive still shrinks the context");
        assertFalse(CompressionArchive.keepsCompression(archivedBeyondOriginal, plain, archivedTokens, plainTokens),
            "archive does not shrink the original context");
    }

    @Test
    void archiveIsDroppedAndDeletedWhenItWouldNotShrinkTheContext() throws IOException {
        var provider = new CompressionTest.MockLLMProvider("S", new Usage(10, 5, 15));
        var config = new CompressionConfig(Boolean.TRUE, 0.01, 1, 100, 1000, null);
        var compression = new Compression(config, provider, "test-model");
        List<Message> messages = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            messages.add(Message.of(RoleType.USER, "q" + i));
            messages.add(Message.of(RoleType.ASSISTANT, "a" + i));
        }
        messages.add(Message.of(RoleType.USER, "last"));

        var result = compression.forceCompress(messages, "archive-guard-session", null, true);

        assertNotSame(messages, result);
        String summaryText = summaryText(result);
        assertEquals("[Previous Conversation Summary]\nS\n[End Summary]", summaryText);
        Path sessionDir = spillRoot.resolve("archive-guard-session");
        if (Files.isDirectory(sessionDir)) {
            try (var files = Files.list(sessionDir)) {
                assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith("compact_")),
                    "the dropped archive must be deleted");
            }
        }
    }

    @Test
    void sessionIdsCannotEscapeTheSpillDirectory() throws IOException {
        var provider = new CompressionTest.MockLLMProvider("Short summary", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 2, 100, provider, "test-model", "test-model");

        var result = compression.compress(detailedMessages(), "../../etc/passwd", null);

        String path = archivePath(summaryText(result));
        assertNotNull(path);
        Path archive = Path.of(path).normalize();
        assertTrue(archive.startsWith(spillRoot.normalize()), "archive must stay inside the spill root: " + archive);
        assertFalse(path.contains(".."), path);
        assertTrue(Files.readString(archive).contains("OLD-DETAIL-MARKER"));
    }

    @Test
    void previousSummaryIsMergedInsteadOfSummarizedAgain() {
        var provider = new CompressionTest.MockLLMProvider("SUMMARY-V1", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 2, 100, provider, "test-model", "test-model");
        var first = compression.compress(detailedMessages(), "fold-session", null);
        assertTrue(provider.getLastPrompt().contains("Existing summary of earlier work:\n(none)"), provider.getLastPrompt());

        var second = new ArrayList<>(first);
        second.add(Message.of(RoleType.ASSISTANT, "answer after the first compaction " + "result ".repeat(80)));
        second.add(Message.of(RoleType.USER, "NEW-CONVERSATION-MARKER"));

        var result = compression.compress(second, "fold-session", null);

        assertNotSame(second, result);
        String prompt = provider.getLastPrompt();
        assertNotNull(prompt);
        assertTrue(prompt.contains("Existing summary of earlier work:\nSUMMARY-V1"), prompt);
        assertTrue(prompt.contains("Conversation to summarize:"), prompt);
        assertTrue(prompt.contains("answer after the first compaction"), prompt);
        assertFalse(prompt.contains("[Previous Conversation Summary]"), "the old summary must not be fed back as conversation text");
        assertFalse(prompt.contains("[Called tools: memory_compress]"), "the old compression tool call is not conversation");
        assertFalse(prompt.contains("[Compressed History Archive]"), "the old archive block is not fed into the summarizer as text");
        String firstArchive = archivePath(summaryText(first));
        assertNotNull(firstArchive);
        assertTrue(summaryText(result).contains("Earlier archive files (from prior compactions):\n" + firstArchive),
            summaryText(result));
    }

    @Test
    void legacySummaryWithoutNameAndWithPercentSignsIsMergedSafely() {
        var provider = new CompressionTest.MockLLMProvider("SUMMARY-V2", new Usage(10, 5, 15));
        var compression = new Compression(0.0, 1, 100, provider, "test-model", "test-model");
        List<Message> messages = new ArrayList<>();
        messages.add(Message.of(RoleType.SYSTEM, "system prompt"));
        messages.add(Message.of(RoleType.TOOL,
            "[Previous Conversation Summary]\nOLD-SUMMARY-100% done\n[End Summary]\n\n[Compressed History Archive]\nsaved earlier\nis saved at: /old/archive.txt\nDirectory:\nL1-A (~9.9k tokens): old",
            null, null, null));
        for (int i = 0; i < 6; i++) {
            messages.add(Message.of(RoleType.USER, "question " + i + " at 50% quota " + "detail ".repeat(60)));
            messages.add(Message.of(RoleType.ASSISTANT, "answer " + i + " " + "result ".repeat(60)));
        }
        messages.add(Message.of(RoleType.USER, "final question 100%"));

        var result = assertDoesNotThrow(() -> compression.compress(messages, "legacy-session", null));

        String prompt = provider.getLastPrompt();
        assertNotNull(prompt);
        assertTrue(prompt.contains("Existing summary of earlier work:\nOLD-SUMMARY-100% done"), prompt);
        assertFalse(prompt.contains("[Compressed History Archive]"), prompt);
        assertFalse(prompt.contains("[End Summary]"), prompt);
        assertTrue(summaryText(result).contains("Earlier archive files (from prior compactions):\n/old/archive.txt"),
            summaryText(result));
    }
}
