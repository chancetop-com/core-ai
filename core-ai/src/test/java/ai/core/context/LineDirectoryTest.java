package ai.core.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class LineDirectoryTest {
    private static final String SPILL_ROOT_PROPERTY = "core.ai.spill.dir";

    private static String firstFilePath(String text) {
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("File:")) {
                return trimmed.substring(5).trim();
            }
        }
        return null;
    }

    private static int directoryEntries(String text) {
        int entries = 0;
        for (String line : text.split("\n")) {
            if (Pattern.compile("^L\\d+(-\\d+)? \\(").matcher(line).find()) {
                entries++;
            }
        }
        return entries;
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
    void chunksCoverEveryLineOnceWithinTheTokenBudget() {
        var content = new StringBuilder();
        for (int i = 1; i <= 200; i++) {
            content.append("line ").append(i).append(' ').append("word ".repeat(40)).append('\n');
        }

        var chunks = LineDirectory.chunks(content.toString());

        assertTrue(chunks.size() > 1);
        assertEquals(1, chunks.getFirst().startLine());
        assertEquals(200, chunks.getLast().endLine());
        for (int i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            assertTrue(chunk.tokens() <= LineDirectory.MAX_CHUNK_TOKENS, "chunk tokens " + chunk.tokens());
            assertFalse(chunk.hint().isBlank());
            if (i > 0) {
                assertEquals(chunks.get(i - 1).endLine() + 1, chunk.startLine());
            }
        }
    }

    @Test
    void longSingleLineBecomesItsOwnChunk() {
        var chunks = LineDirectory.chunks("word ".repeat(3000));

        assertEquals(1, chunks.size());
        assertTrue(chunks.getFirst().tokens() > LineDirectory.MAX_CHUNK_TOKENS);
        assertTrue(chunks.getFirst().hint().startsWith("word word word"));
        assertTrue(chunks.getFirst().hint().contains("[line up to"));
        assertTrue(LineDirectory.entries("word ".repeat(3000)).startsWith("L1 (~"));
        assertTrue(LineDirectory.hasLongLine("word ".repeat(3000)));
    }

    @Test
    void entryCountIsCappedForHugeContent() {
        var content = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            content.append("word ".repeat(100)).append('\n');
        }
        String text = content.toString();

        var chunks = LineDirectory.chunks(text);

        assertTrue(chunks.size() <= LineDirectory.MAX_ENTRIES, "entries=" + chunks.size());
        assertEquals(1, chunks.getFirst().startLine());
        assertEquals(2000, chunks.getLast().endLine());
        for (int i = 1; i < chunks.size(); i++) {
            assertEquals(chunks.get(i - 1).endLine() + 1, chunks.get(i).startLine());
        }
        assertEquals(chunks.size(), directoryEntries(LineDirectory.entries(text)));
    }

    @Test
    void emptyAndNullContentProduceNoEntries() {
        assertTrue(LineDirectory.chunks(null).isEmpty());
        assertTrue(LineDirectory.chunks("").isEmpty());
        assertEquals("", LineDirectory.entries(""));
        assertFalse(LineDirectory.hasLongLine(null));
        assertFalse(LineDirectory.hasLongLine("short\nlines"));
    }

    @Test
    void loneCarriageReturnAndBlankOnlyContentAreHandled() {
        var crChunks = LineDirectory.chunks("first\rsecond\rthird");
        assertEquals(1, crChunks.size());
        assertEquals(3, crChunks.getFirst().endLine());
        assertEquals("first", crChunks.getFirst().hint());

        var blankChunks = LineDirectory.chunks("\n");
        assertEquals(1, blankChunks.size());
        assertEquals(1, blankChunks.getFirst().startLine());
        assertEquals("(blank)", blankChunks.getFirst().hint());
    }

    @Test
    void longHintsAreTruncatedWithoutSplittingSurrogatePairs() {
        String emoji = "\uD83D\uDE00";
        String line = "a".repeat(109) + emoji + "tail";
        String hint = LineDirectory.chunks(line).getFirst().hint();

        assertTrue(hint.endsWith("..."), hint);
        assertFalse(Character.isHighSurrogate(hint.charAt(hint.length() - 4)), hint);
        assertEquals("a".repeat(109) + "...", hint);

        String plain = LineDirectory.chunks("b".repeat(200)).getFirst().hint();
        assertEquals("b".repeat(110) + "...", plain);
    }

    @Test
    void trailingNewlineDoesNotCreateAnExtraLine() {
        var chunks = LineDirectory.chunks("first\nsecond\n");

        assertEquals(1, chunks.size());
        assertEquals(1, chunks.getFirst().startLine());
        assertEquals(2, chunks.getFirst().endLine());
        assertEquals("first", chunks.getFirst().hint());
    }

    @Test
    void crlfLinesAreNumberedLikeReadFile() {
        var chunks = LineDirectory.chunks("first\r\nsecond\r\nthird");

        assertEquals(1, chunks.size());
        assertEquals(3, chunks.getFirst().endLine());
    }

    @Test
    void spilledToolResultPreviewCarriesTheLineDirectoryAndReadBackCap() throws IOException {
        var provider = new CompressionTest.MockLLMProvider(null);
        var compression = new Compression(provider, "test-model");
        var content = new StringBuilder();
        for (int i = 1; i <= 400; i++) {
            content.append("log line ").append(i).append(' ').append("word ".repeat(50)).append('\n');
        }
        String raw = content.toString();

        String preview = compression.compressToolResult("run_bash_command", raw, "tool-directory-session");

        assertTrue(preview.contains("=== DIRECTORY (line ranges with ~2k-token spans) ==="), preview);
        assertTrue(preview.contains("keep each read-back under about 12000 tokens"), preview);
        var matcher = Pattern.compile("L(\\d+)-(\\d+)").matcher(preview);
        int firstStart = -1;
        int lastEnd = 0;
        while (matcher.find()) {
            if (firstStart < 0) {
                firstStart = Integer.parseInt(matcher.group(1));
            }
            lastEnd = Integer.parseInt(matcher.group(2));
        }
        assertEquals(1, firstStart);
        assertEquals(400, lastEnd);
        String path = firstFilePath(preview);
        assertNotNull(path);
        assertTrue(path.startsWith(spillRoot.toString()), path);
        assertEquals(raw, Files.readString(Path.of(path)), "spilled tool content stays verbatim");
        Files.deleteIfExists(Path.of(path));
    }

    @Test
    void singleLineToolOutputStillGetsADirectoryEntry() throws IOException {
        var compression = new Compression(new CompressionTest.MockLLMProvider(null), "test-model");
        String raw = "word ".repeat(100000);

        String preview = compression.compressToolResult("search_tool", raw, "tool-single-line-session");

        assertTrue(preview.contains("=== DIRECTORY (line ranges with ~2k-token spans) ==="));
        assertTrue(preview.contains("L1 (~"), preview.substring(0, Math.min(preview.length(), 500)));
        assertTrue(preview.contains("Some lines are longer than 2000 characters"));
        String path = firstFilePath(preview);
        assertNotNull(path);
        Files.deleteIfExists(Path.of(path));
    }

    @Test
    void previewDirectoryStaysBoundedForHugeOutput() throws IOException {
        var compression = new Compression(new CompressionTest.MockLLMProvider(null), "test-model");
        var content = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            content.append("word ".repeat(100)).append('\n');
        }

        String preview = compression.compressToolResult("run_bash_command", content.toString(), "tool-huge-session");

        int entries = directoryEntries(preview);
        assertTrue(entries <= LineDirectory.MAX_ENTRIES, "entries=" + entries);
        assertFalse(preview.contains("\r"), "preview uses one newline convention");
        String path = firstFilePath(preview);
        assertNotNull(path);
        Files.deleteIfExists(Path.of(path));
    }
}
