package ai.core.server.session.fork;

import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Durable idempotency store for session fork requests.
 *
 * @author xander
 */
public interface SessionForkIdempotencyStore {
    Optional<Record> find(String userId, String sourceSessionId, String idempotencyKey);

    boolean insertIfAbsent(Record record);

    record Record(String userId, String sourceSessionId, String idempotencyKey, String requestHash,
                  String childSessionId, String responseJson, ZonedDateTime createdAt) { }
}
