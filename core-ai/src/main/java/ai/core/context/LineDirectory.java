package ai.core.context;

import ai.core.document.Tokenizer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * @author stephen
 */
final class LineDirectory {
    static final int MAX_CHUNK_TOKENS = 2000;
    static final int MAX_ENTRIES = 50;
    private static final int HINT_CHARS = 110;
    private static final int LONG_LINE_CHARS = 2000;
    private static final int LINE_PREFIX_TOKENS = 3;
    private static final Pattern LINE_BREAK = Pattern.compile("\\r\\n|\\r|\\n");

    static String entries(String content) {
        var sb = new StringBuilder();
        for (Chunk chunk : chunks(content)) {
            sb.append(chunk.range()).append(" (~").append(formatTokens(chunk.tokens())).append(" tokens): ")
                .append(chunk.hint()).append('\n');
        }
        return sb.toString();
    }

    static List<Chunk> chunks(String content) {
        List<Chunk> chunks = new ArrayList<>();
        String[] lines = splitLines(content);
        if (lines.length == 0) {
            return chunks;
        }
        int[] lineTokens = new int[lines.length];
        int totalTokens = 0;
        for (int i = 0; i < lines.length; i++) {
            lineTokens[i] = Tokenizer.tokenCount(lines[i]) + 1 + LINE_PREFIX_TOKENS;
            totalTokens += lineTokens[i];
        }
        int budget = Math.max(MAX_CHUNK_TOKENS, (int) Math.ceil((double) totalTokens / MAX_ENTRIES));
        int start = 0;
        int tokens = 0;
        for (int i = 0; i < lines.length; i++) {
            if (i > start && tokens + lineTokens[i] > budget) {
                chunks.add(chunk(lines, start, i - 1, tokens));
                start = i;
                tokens = 0;
            }
            tokens += lineTokens[i];
        }
        chunks.add(chunk(lines, start, lines.length - 1, tokens));
        return chunks;
    }

    static boolean hasLongLine(String content) {
        if (content == null || content.isEmpty()) {
            return false;
        }
        return Arrays.stream(splitLines(content)).anyMatch(line -> line.length() > LONG_LINE_CHARS);
    }

    private static Chunk chunk(String[] lines, int start, int end, int tokens) {
        String hint = "";
        int longest = 0;
        for (int i = start; i <= end; i++) {
            longest = Math.max(longest, lines[i].length());
            if (hint.isEmpty() && !lines[i].isBlank()) {
                hint = shorten(lines[i].trim());
            }
        }
        if (hint.isEmpty()) {
            hint = "(blank)";
        } else if (longest > LONG_LINE_CHARS) {
            hint = hint + " [line up to " + longest + " chars]";
        }
        return new Chunk(start + 1, end + 1, tokens, hint);
    }

    private static String shorten(String line) {
        if (line.length() <= HINT_CHARS) {
            return line;
        }
        int end = HINT_CHARS;
        if (Character.isHighSurrogate(line.charAt(end - 1))) {
            end--;
        }
        return line.substring(0, end) + "...";
    }

    private static String formatTokens(int tokens) {
        if (tokens < 1000) {
            return Integer.toString(tokens);
        }
        return String.format(Locale.ROOT, "%.1fk", tokens / 1000.0);
    }

    private static String[] splitLines(String content) {
        if (content == null || content.isEmpty()) {
            return new String[0];
        }
        String[] lines = LINE_BREAK.split(content, -1);
        if (content.endsWith("\n") || content.endsWith("\r")) {
            return Arrays.copyOf(lines, lines.length - 1);
        }
        return lines;
    }

    private LineDirectory() {
    }

    record Chunk(int startLine, int endLine, int tokens, String hint) {
        String range() {
            return startLine == endLine ? "L" + startLine : "L" + startLine + "-" + endLine;
        }
    }
}
