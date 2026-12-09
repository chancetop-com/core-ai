package ai.core.server.settings;

import ai.core.server.domain.SystemSettings;

import java.util.Optional;

/**
 * System settings persistence for a small singleton/override document set backed by PostgreSQL.
 * Kept as an interface so callers stay decoupled from SQL storage details.
 *
 * @author stephen
 */
public interface SystemSettingsStore {
    Optional<SystemSettings> get(String id);

    void insert(SystemSettings entity);

    void replace(SystemSettings entity);

    void delete(String id);
}
