package ai.core.persistence;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * @author stephen
 */
public interface PersistenceProvider {
    void save(String id, String context);

    void clear();

    void delete(List<String> ids);

    Optional<String> load(String id);

    /** Keys starting with prefix; stores that cannot enumerate return nothing (server-side drivers need a store that can). */
    default List<String> listIds(String prefix) {
        return List.of();
    }

    /** Batch-loads all entries whose key starts with prefix; database stores override this to avoid N+1 queries. */
    default Map<String, String> loadAll(String prefix) {
        var result = new LinkedHashMap<String, String>();
        for (var id : listIds(prefix)) {
            load(id).ifPresent(value -> result.put(id, value));
        }
        return result;
    }
}
