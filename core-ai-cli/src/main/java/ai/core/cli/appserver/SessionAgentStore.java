package ai.core.cli.appserver;

import ai.core.utils.AtomicFiles;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sidecar store for the session role picked at creation ({@code agents.json} next to the other
 * session data files), so a session keeps its role across restarts without changing the session
 * persistence format or the global default agent.
 *
 * @author stephen
 */
public class SessionAgentStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionAgentStore.class);
    private static final String FILE_NAME = "agents.json";

    private final Path file;
    private final Map<String, String> entries = new ConcurrentHashMap<>();

    public SessionAgentStore(Path sessionsDir) {
        this.file = sessionsDir.resolve(FILE_NAME);
        if (Files.exists(file)) {
            try {
                var loaded = JsonUtil.fromJson(new TypeReference<Map<String, String>>() { }, Files.readString(file));
                if (loaded != null) {
                    loaded.entrySet().stream()
                            .filter(entry -> entry.getKey() != null && entry.getValue() != null && !entry.getValue().isBlank())
                            .forEach(entry -> entries.put(entry.getKey(), entry.getValue()));
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("failed to load session agents from {}: {}", file, e.getMessage());
                quarantine();
            }
        }
    }

    public Optional<String> agent(String sessionId) {
        return Optional.ofNullable(entries.get(sessionId));
    }

    public void set(String sessionId, String agent) {
        if (sessionId == null || agent == null || agent.isBlank()) return;
        entries.put(sessionId, agent);
        save();
    }

    public void remove(String sessionId) {
        if (entries.remove(sessionId) != null) {
            save();
        }
    }

    public Set<String> ids() {
        return Set.copyOf(entries.keySet());
    }

    public void retainOnly(Set<String> liveIds) {
        var changed = entries.keySet().removeIf(id -> !liveIds.contains(id));
        if (changed) save();
    }

    private void save() {
        try {
            AtomicFiles.writeString(file, JsonUtil.toJson(entries));
        } catch (RuntimeException e) {
            LOGGER.warn("failed to save session agents to {}: {}", file, e.getMessage());
        }
    }

    private void quarantine() {
        try {
            if (Files.exists(file)) {
                Files.move(file, file.resolveSibling(file.getFileName() + ".bad-" + System.currentTimeMillis()));
            }
        } catch (IOException e) {
            LOGGER.warn("failed to quarantine corrupt session agents file {}: {}", file, e.getMessage());
        }
    }
}
