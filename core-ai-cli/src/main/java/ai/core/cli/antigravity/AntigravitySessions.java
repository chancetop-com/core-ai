package ai.core.cli.antigravity;

import ai.core.utils.AtomicFiles;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which Antigravity conversation each chat continues ({@code antigravity.json} next to the session files). agy keeps
 * the conversation itself.
 *
 * @author xander
 */
public final class AntigravitySessions {
    private static final Logger LOGGER = LoggerFactory.getLogger(AntigravitySessions.class);
    private static final String FILE_NAME = "antigravity.json";

    private static Map<String, String> read(Path file) {
        if (!Files.exists(file)) return Map.of();
        try {
            var saved = JsonUtil.fromJson(new TypeReference<Map<String, String>>() { }, Files.readString(file));
            return saved == null ? Map.of() : saved;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("failed to read {}: {}", file, e.getMessage());
            return Map.of();
        }
    }

    private final Path file;
    private final Map<String, String> conversations;

    public AntigravitySessions(Path sessionsDir) {
        this.file = sessionsDir.resolve(FILE_NAME);
        this.conversations = new ConcurrentHashMap<>(read(file));
    }

    String conversation(String sessionId) {
        return conversations.get(sessionId);
    }

    void set(String sessionId, String conversation) {
        if (!conversation.equals(conversations.put(sessionId, conversation))) save();
    }

    /** Also when the chat changes without agy: it would go on from what it remembers. */
    public void remove(String sessionId) {
        if (conversations.remove(sessionId) != null) save();
    }

    public void retainOnly(Set<String> liveIds) {
        if (conversations.keySet().retainAll(liveIds)) save();
    }

    private void save() {
        synchronized (file) {
            try {
                AtomicFiles.writeString(file, JsonUtil.toJson(conversations));
            } catch (RuntimeException e) {
                LOGGER.warn("failed to save {}: {}", file, e.getMessage());
            }
        }
    }
}
