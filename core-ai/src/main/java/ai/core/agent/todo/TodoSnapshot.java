package ai.core.agent.todo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * Immutable view of a session's active todo list across V1 ({@code write_todos}) and V2 ({@code TodoStore}).
 *
 * @author stephen
 */
public record TodoSnapshot(
        TodoSource source,
        List<TodoEntry> items,
        String fingerprint,
        boolean updatedInCurrentRun) {

    public static String computeFingerprint(TodoSource source, List<TodoEntry> entries) {
        var sb = new StringBuilder(source.name());
        for (var entry : entries) {
            sb.append('|').append(entry.id()).append(':').append(entry.status()).append(':').append(entry.content());
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public TodoSnapshot {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public boolean hasIncomplete() {
        return !items.isEmpty() && items.stream().anyMatch(item -> !item.completed());
    }

    public int completedCount() {
        return (int) items.stream().filter(TodoEntry::completed).count();
    }

    public int incompleteCount() {
        return items.size() - completedCount();
    }

    public List<TodoEntry> incompleteItems() {
        return items.stream().filter(item -> !item.completed()).toList();
    }

    public enum TodoSource {
        WRITE_TODOS,
        TASK_V2
    }

    public record TodoEntry(String id, String content, String status, boolean completed) {
    }
}
