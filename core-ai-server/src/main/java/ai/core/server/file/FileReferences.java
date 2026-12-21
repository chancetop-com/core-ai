package ai.core.server.file;

import ai.core.server.domain.FileRecord;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Assigns the short references agents receive for files and resolves them back to records. Internal code
 * that joins on record ids keeps using the primary key, while callers holding a reference from a tool
 * result may present either form.
 *
 * @author stephen
 */
class FileReferences {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileReferences.class);
    private static final int SHORT_ID_ATTEMPTS = 5;

    private final FileRecordStore fileRecordStore;

    FileReferences(FileRecordStore fileRecordStore) {
        this.fileRecordStore = fileRecordStore;
    }

    FileRecord resolve(String id) {
        if (!FileShortId.isShortId(id)) {
            return fileRecordStore.get(id).orElseThrow(() -> notFound(id));
        }
        return fileRecordStore.getByShortId(id).orElseThrow(() -> notFound(id));
    }

    String ensureShortId(FileRecord record) {
        if (record.shortId != null && !record.shortId.isBlank()) return record.shortId;
        RuntimeException lastError = null;
        for (int attempt = 0; attempt < SHORT_ID_ATTEMPTS; attempt++) {
            var candidate = FileShortId.next();
            try {
                if (fileRecordStore.claimShortId(record.id, candidate)) {
                    record.shortId = candidate;
                    LOGGER.info("file short id assigned, id={}, shortId={}", record.id, candidate);
                    return candidate;
                }
            } catch (RuntimeException e) {
                lastError = e;   // the candidate collides with another record's short id, draw again
                continue;
            }
            var latest = resolve(record.id);
            if (latest.shortId != null && !latest.shortId.isBlank()) {
                record.shortId = latest.shortId;
                return latest.shortId;
            }
        }
        throw new IllegalStateException("failed to assign short id, id=" + record.id, lastError);
    }

    private NotFoundException notFound(String id) {
        return new NotFoundException("file not found, id=" + id);
    }
}
