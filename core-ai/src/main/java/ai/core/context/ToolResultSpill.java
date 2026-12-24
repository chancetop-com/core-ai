package ai.core.context;

import ai.core.document.Tokenizer;
import ai.core.sandbox.Sandbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * @author xander
 */
final class ToolResultSpill {
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolResultSpill.class);
    private static final int HEAD_TOKENS = 500;
    private static final int TAIL_TOKENS = 500;

    static boolean exceedsLimit(String result, int maxToolResultTokens) {
        if (result == null || result.isEmpty()) {
            return false;
        }
        return Tokenizer.tokenCount(result) > maxToolResultTokens;
    }

    static String compress(String toolName, String result, String sessionId, int maxToolResultTokens) {
        return compress(toolName, result, sessionId, maxToolResultTokens, null);
    }

    /**
     * The spilled file has to live where the agent can read it back: in the sandbox filesystem when the
     * tool ran there, on the local filesystem otherwise.
     */
    static String compress(String toolName, String result, String sessionId, int maxToolResultTokens, Sandbox sandbox) {
        if (result == null || result.isEmpty()) {
            return result;
        }

        int tokenCount = Tokenizer.tokenCount(result);
        if (tokenCount <= maxToolResultTokens) {
            return result;
        }

        String storedPath = SessionSpillStore.store(toolName, result, sessionId, sandbox);
        LOGGER.debug("Long tool result from {} ({} tokens, max: {}) truncated, stored at {}",
            toolName, tokenCount, maxToolResultTokens, storedPath);
        return buildSummary(toolName, result, tokenCount, storedPath, maxToolResultTokens);
    }

    private static String buildSummary(String toolName, String content, int tokenCount, String storedPath, int maxToolResultTokens) {
        String headContent = truncateToTokens(content);
        String tailContent = extractTailTokens(content);
        String directory = directorySection(content, storedPath, maxToolResultTokens);

        return String.format("[Tool result truncated]\n"
            + "Tool: %s\n"
            + "%s"
            + "Total: %d tokens (exceeds %d token limit)\n\n"
            + "%s"
            + "=== HEAD (first %d tokens) ===\n"
            + "%s\n\n"
            + "=== ... truncated ... ===\n\n"
            + "=== TAIL (last %d tokens) ===\n"
            + "%s\n\n"
            + "%s",
            toolName,
            storedPath != null ? String.format("File: %s\n", storedPath) : "",
            tokenCount, maxToolResultTokens,
            directory,
            HEAD_TOKENS, headContent,
            TAIL_TOKENS, tailContent,
            readBackHint(storedPath, maxToolResultTokens));
    }

    private static String directorySection(String content, String storedPath, int maxToolResultTokens) {
        if (storedPath == null) {
            return "";
        }
        String longLineNote = LineDirectory.hasLongLine(content)
            ? "Some lines are longer than 2000 characters, which read_file truncates per line; to inspect the middle of such a line use a shell or grep command on the File path instead of read_file.\n"
            : "";
        return "=== DIRECTORY (line ranges with ~2k-token spans) ===\n"
            + LineDirectory.entries(content)
            + "Read only the ranges you need with read_file(file_path=<the File path above>, offset=<start line>, limit=<line count>); "
            + "keep each read-back under about " + maxToolResultTokens + " tokens.\n"
            + longLineNote + "\n";
    }

    private static String readBackHint(String storedPath, int maxToolResultTokens) {
        if (storedPath == null) {
            return "[WARNING: the dropped middle of this result is gone. Re-run the tool with a narrower"
                + " query, or ask it to write to a file, when you need that content.]";
        }
        return String.format("[WARNING: This is a large result. Do NOT read the full file directly as it will be"
            + " truncated again. Use the DIRECTORY above to pick a line range and read it with file related tools;"
            + " keep each read-back under about %d tokens.]\n"
            + "File path: %s", maxToolResultTokens, storedPath);
    }

    private static String truncateToTokens(String content) {
        List<Integer> tokens = Tokenizer.encode(content);
        if (tokens.size() <= HEAD_TOKENS) {
            return content;
        }
        return Tokenizer.decode(tokens.subList(0, HEAD_TOKENS));
    }

    private static String extractTailTokens(String content) {
        List<Integer> tokens = Tokenizer.encode(content);
        if (tokens.size() <= TAIL_TOKENS) {
            return content;
        }
        int startIndex = tokens.size() - TAIL_TOKENS;
        return Tokenizer.decode(tokens.subList(startIndex, tokens.size()));
    }

    private ToolResultSpill() {
    }
}
