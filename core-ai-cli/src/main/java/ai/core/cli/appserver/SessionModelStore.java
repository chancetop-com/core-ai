package ai.core.cli.appserver;

import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.utils.AtomicFiles;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sidecar store for per-session model picks ({@code models.json} next to the {@code .data} files), so a
 * session keeps its own model without touching the session persistence format or the global
 * agent.properties default.
 *
 * @author stephen
 */
public class SessionModelStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionModelStore.class);
    private static final String FILE_NAME = "models.json";

    public static String normalizeConnectionId(String value) {
        if (value == null || value.isBlank()) return null;
        var trimmed = value.trim();
        if (LLMProviderType.LITELLM.getName().equalsIgnoreCase(trimmed)
                || LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(trimmed)) {
            return LLMProviders.SERVER_CONNECTION_ID;
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    public static String legacyProviderFor(String connectionId) {
        var normalized = normalizeConnectionId(connectionId);
        if (normalized == null) return null;
        return LLMProviders.SERVER_CONNECTION_ID.equals(normalized)
                ? LLMProviderType.LITELLM.getName()
                : normalized;
    }

    private final Path file;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public SessionModelStore(Path sessionsDir) {
        this.file = sessionsDir.resolve(FILE_NAME);
        if (Files.exists(file)) {
            try {
                var loaded = JsonUtil.fromJson(new TypeReference<Map<String, Entry>>() { }, Files.readString(file));
                if (loaded != null) {
                    entries.putAll(loaded);
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("failed to load session models from {}: {}", file, e.getMessage());
                quarantine();
            }
        }
    }

    public Optional<Entry> model(String sessionId) {
        return Optional.ofNullable(entries.get(sessionId));
    }

    public void set(String sessionId, String model, String connectionOrProvider) {
        var normalized = normalizeConnectionId(connectionOrProvider);
        var entry = new Entry();
        entry.model = model;
        entry.connectionId = normalized;
        entry.provider = legacyProviderFor(normalized);
        entries.put(sessionId, entry);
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
            LOGGER.warn("failed to save session models to {}: {}", file, e.getMessage());
        }
    }

    private void quarantine() {
        try {
            if (Files.exists(file)) {
                Files.move(file, file.resolveSibling(file.getFileName() + ".bad-" + System.currentTimeMillis()));
            }
        } catch (IOException e) {
            LOGGER.warn("failed to quarantine corrupt session models file {}: {}", file, e.getMessage());
        }
    }

    public static class Entry {
        public String connectionId;
        public String model;
        public String provider;

        public String effectiveConnectionId() {
            var primary = connectionId != null && !connectionId.isBlank() ? connectionId : provider;
            return normalizeConnectionId(primary);
        }
    }
}
