package ai.core.context;

import ai.core.document.Tokenizer;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.sandbox.Sandbox;
import ai.core.utils.MessageTokenCounterUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * @author stephen
 */
final class CompressionArchive {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompressionArchive.class);
    private static final int MAX_LINE_CHARS = 1500;
    private static final String ARCHIVE_MARKER = "is saved at: ";
    private static final Pattern LINE_BREAK = Pattern.compile("\\r\\n|\\r|\\n");

    static Section attach(List<Message> compressedMessages, String sessionId, Sandbox sandbox, int readBackTokenLimit) {
        try {
            String archive = render(compressedMessages);
            String storedPath = SessionSpillStore.store("compact", archive, sessionId, sandbox);
            if (storedPath == null) {
                return Section.EMPTY;
            }
            String block = block(storedPath, archive, compressedMessages, readBackTokenLimit);
            return new Section(block, sandbox == null ? storedPath : null);
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to archive compressed messages, continuing with the summary only", e);
            return Section.EMPTY;
        }
    }

    static boolean keepsCompression(List<Message> archived, List<Message> plain, int contextTokens, int triggerTokens) {
        int archivedTokens = MessageTokenCounterUtil.count(archived);
        if (archivedTokens >= contextTokens) return false;
        return MessageTokenCounterUtil.count(plain) >= triggerTokens || archivedTokens < triggerTokens;
    }

    private static String block(String storedPath, String archive, List<Message> compressedMessages, int readBackTokenLimit) {
        int totalTokens = Tokenizer.tokenCount(archive);
        List<String> earlier = earlierArchivePaths(compressedMessages);
        String earlierList = earlier.isEmpty() ? "(none)\n" : earlier.stream().collect(Collectors.joining("\n", "", "\n"));
        return String.format("""

            [Compressed History Archive]
            The full text of the %d compressed messages as they appeared in the context (~%d tokens) is saved at: %s
            Earlier archive files (from prior compactions):
            %sIf a needed detail is missing from the summary above, find its line range in the directory and read it back with read_file(file_path=%s, offset=<start line>, limit=<line count>). Keep each read-back under about %d tokens and never read the whole archive at once.
            Directory (~2k-token spans, 1-based line numbers):
            %s""", compressedMessages.size(), totalTokens, storedPath, earlierList, storedPath, readBackTokenLimit, LineDirectory.entries(archive));
    }

    private static List<String> earlierArchivePaths(List<Message> messages) {
        List<String> paths = new ArrayList<>();
        for (Message message : messages) {
            String text = message.getJoinedTextContent();
            if (text == null || !text.contains(ARCHIVE_MARKER)) {
                continue;
            }
            for (String line : LINE_BREAK.split(text, -1)) {
                int index = line.indexOf(ARCHIVE_MARKER);
                if (index < 0) {
                    continue;
                }
                String path = line.substring(index + ARCHIVE_MARKER.length()).trim();
                if (!path.isEmpty() && !paths.contains(path)) {
                    paths.add(path);
                }
            }
        }
        return paths;
    }

    private static String render(List<Message> messages) {
        var sb = new StringBuilder();
        int index = 1;
        for (Message message : messages) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append('[').append(index++).append("] ").append(header(message)).append('\n');
            String text = message.getJoinedTextContent();
            if (text != null && !text.isBlank()) {
                appendWrapped(sb, text.stripTrailing());
            }
            appendToolCalls(sb, message.toolCalls);
        }
        return sb.toString();
    }

    private static String header(Message message) {
        if (message.role == RoleType.TOOL) {
            return "TOOL result" + (message.name != null ? " (" + message.name + ")" : "");
        }
        return message.role.name();
    }

    private static void appendToolCalls(StringBuilder sb, List<FunctionCall> toolCalls) {
        if (toolCalls == null) {
            return;
        }
        for (FunctionCall call : toolCalls) {
            String name = call.function != null && call.function.name != null ? call.function.name : "unknown";
            String arguments = call.function != null && call.function.arguments != null ? call.function.arguments : "";
            appendWrapped(sb, "Tool call " + name + ": " + arguments);
        }
    }

    private static void appendWrapped(StringBuilder sb, String text) {
        for (String line : LINE_BREAK.split(text, -1)) {
            if (line.isEmpty()) {
                sb.append('\n');
                continue;
            }
            int start = 0;
            while (start < line.length()) {
                int end = Math.min(line.length(), start + MAX_LINE_CHARS);
                if (end < line.length() && Character.isHighSurrogate(line.charAt(end - 1))) {
                    end--;
                }
                sb.append(line, start, end).append('\n');
                start = end;
            }
        }
    }

    private CompressionArchive() {
    }

    record Section(String text, String localPath) {
        static final Section EMPTY = new Section("", null);

        boolean attached() {
            return !text.isEmpty();
        }

        void discard() {
            SessionSpillStore.deleteLocal(localPath);
        }
    }
}
