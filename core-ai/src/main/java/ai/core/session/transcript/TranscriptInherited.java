package ai.core.session.transcript;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Identifies transcript turns marked as inherited from a parent session so usage accounting
 * excludes them consistently across startup, read-only scans, and rewinds.
 *
 * @author xander
 */
final class TranscriptInherited {
    static Set<String> inheritedTurnIds(List<TranscriptRecord> records) {
        if (records == null || records.isEmpty()) return Set.of();
        var inherited = new HashSet<String>();
        for (var record : records) {
            if (record == null || record.turnId == null) continue;
            if (Boolean.TRUE.equals(record.bool("inherited"))) {
                inherited.add(record.turnId);
            }
        }
        return inherited;
    }

    private TranscriptInherited() {
    }
}
