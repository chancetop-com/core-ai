package ai.core.session.checkpoint;

import java.util.List;

/**
 * Summary of files restored, deleted, or skipped during a workspace checkpoint rewind.
 *
 * @author Stephen
 */
public record FileRewindReport(
        List<String> restoredFiles,
        List<String> deletedFiles,
        List<String> skippedFiles) {

    public FileRewindReport {
        restoredFiles = restoredFiles == null ? List.of() : List.copyOf(restoredFiles);
        deletedFiles = deletedFiles == null ? List.of() : List.copyOf(deletedFiles);
        skippedFiles = skippedFiles == null ? List.of() : List.copyOf(skippedFiles);
    }

    public boolean isEmpty() {
        return totalAffected() == 0 && skippedFiles.isEmpty();
    }

    public int totalAffected() {
        return restoredFiles.size() + deletedFiles.size();
    }
}
