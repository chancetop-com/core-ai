package ai.core.server.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Normalizes id arrays accepted from APIs or older stored documents.
 */
public final class IdLists {
    public static List<String> clean(List<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        Set<String> cleaned = new LinkedHashSet<>(ids.size());
        for (var id : ids) {
            if (id == null) continue;
            var cleanId = id.trim();
            if (cleanId.isEmpty()) continue;
            cleaned.add(cleanId);
        }
        return new ArrayList<>(cleaned);
    }

    public static List<String> cleanOrNull(List<String> ids) {
        var cleaned = clean(ids);
        return cleaned.isEmpty() ? null : cleaned;
    }

    public static List<String> cleanSubset(List<String> subset, List<String> allowed) {
        if (subset == null || allowed == null || subset.isEmpty() || allowed.isEmpty()) return List.of();
        var allowedSet = new LinkedHashSet<>(clean(allowed));
        if (allowedSet.isEmpty()) return List.of();
        var result = new ArrayList<String>();
        for (var id : clean(subset)) {
            if (allowedSet.contains(id)) result.add(id);
        }
        return result;
    }

    public static List<String> cleanSubsetOrNull(List<String> subset, List<String> allowed) {
        var cleaned = cleanSubset(subset, allowed);
        return cleaned.isEmpty() ? null : cleaned;
    }

    private IdLists() {
    }
}
