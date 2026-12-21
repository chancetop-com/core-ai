package ai.core.event;

import java.util.List;
import java.util.Optional;

/**
 * SPI for append-only event log storage.
 *
 * @author stephen
 */
public interface EventStore {
    EventEnvelope append(NewEvent event);

    Optional<EventEnvelope> get(String eventId);

    List<EventEnvelope> list(String subjectType, String subjectId, long afterSeq, int limit);

    long lastSeq(String subjectType, String subjectId);
}
