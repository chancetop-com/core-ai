package ai.core.event;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class EventFilterTest {
    private static EventEnvelope endedEvent(String outcome) {
        return new EventEnvelope(
                "evt_1", EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN, "run-1",
                2L, "ended", 1, Instant.now(),
                Map.of("outcome", outcome, "status", outcome.toUpperCase(java.util.Locale.ROOT)),
                Map.of(), 0, null);
    }

    private final EventCatalog catalog = EventCatalog.defaultCatalog();

    @Test
    void matchesExactTypeAndPrefixWildcard() {
        var exact = EventFilter.forTypes(List.of(EventTypes.AGENT_RUN_ENDED));
        var prefix = EventFilter.forTypes(List.of("agent.run.*"));
        var started = new EventEnvelope(
                "evt_0", EventTypes.AGENT_RUN_STARTED, EventTypes.SUBJECT_AGENT_RUN, "run-1",
                1L, "started", 1, Instant.now(), Map.of(), Map.of(), 0, null);
        var ended = endedEvent("completed");

        assertFalse(exact.matches(started));
        assertTrue(exact.matches(ended));
        assertTrue(prefix.matches(started));
        assertTrue(prefix.matches(ended));
    }

    @Test
    void emptyFilterMatchesAllTerminalOutcomes() {
        var filter = EventFilter.forTypes(List.of(EventTypes.AGENT_RUN_ENDED));
        for (var outcome : EventTypes.KNOWN_TERMINAL_OUTCOMES) {
            assertTrue(filter.matches(endedEvent(outcome)), "should match outcome " + outcome);
        }
    }

    @Test
    void filtersByWhitelistedOutcomeList() {
        var filter = new EventFilter(
                List.of(EventTypes.AGENT_RUN_ENDED),
                Map.of("outcome", List.of("failed", "timeout")));

        assertTrue(filter.matches(endedEvent("failed")));
        assertTrue(filter.matches(endedEvent("TIMEOUT")));
        assertFalse(filter.matches(endedEvent("completed")));
        assertFalse(filter.matches(endedEvent("cancelled")));
    }

    @Test
    void rejectsUnknownTypesAndUnknownFilterKeys() {
        var valid = new EventFilter(List.of(EventTypes.AGENT_RUN_ENDED), Map.of("outcome", List.of("completed")));
        assertDoesNotThrow(() -> valid.validate(catalog, EventTypes.SUBJECT_AGENT_RUN));

        var unknownType = EventFilter.forTypes(List.of("agent.run.does_not_exist"));
        assertThrows(IllegalArgumentException.class, () -> unknownType.validate(catalog, EventTypes.SUBJECT_AGENT_RUN));

        var unknownKey = new EventFilter(List.of(EventTypes.AGENT_RUN_ENDED), Map.of("arbitraryField", List.of("x")));
        assertThrows(IllegalArgumentException.class, () -> unknownKey.validate(catalog, EventTypes.SUBJECT_AGENT_RUN));

        var unknownOutcome = new EventFilter(List.of(EventTypes.AGENT_RUN_ENDED), Map.of("outcome", List.of("bogus")));
        assertThrows(IllegalArgumentException.class, () -> unknownOutcome.validate(catalog, EventTypes.SUBJECT_AGENT_RUN));
    }
}
