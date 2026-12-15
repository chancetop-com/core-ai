package ai.core.cli.appserver;

import ai.core.session.SessionPersistence;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * @author stephen
 */
class SessionListingTest {
    private static SessionPersistence.SessionInfo session(String id, long savedAt) {
        return new SessionPersistence.SessionInfo(id, Instant.ofEpochMilli(savedAt));
    }

    private static List<String> ids(List<SessionPersistence.SessionInfo> infos) {
        return infos.stream().map(SessionPersistence.SessionInfo::id).toList();
    }

    @Test
    void runningTurnLeadsTheListThoughItsSnapshotIsNotSavedYet() {
        var listed = List.of(session("saved-last", 3_000), session("older", 1_000), session("running", 2_000));
        var ordered = SessionListing.runningTurnsFirst(listed, Map.of("running", 9_000L));
        assertEquals(List.of("running", "saved-last", "older"), ids(ordered));
    }

    @Test
    void newestRunningTurnSortsAboveOlderOnes() {
        var listed = List.of(session("first", 3_000), session("second", 2_000), session("old-turn", 1_000));
        var ordered = SessionListing.runningTurnsFirst(listed,
                Map.of("old-turn", 4_000L, "second", 9_000L));
        assertEquals(List.of("second", "old-turn", "first"), ids(ordered));
    }

    @Test
    void savedOrderIsKeptWhenNothingRuns() {
        var listed = List.of(session("a", 3_000), session("b", 2_000), session("c", 1_000));
        assertSame(listed, SessionListing.runningTurnsFirst(listed, Map.of()));
    }

    @Test
    void unsavedLiveSessionLeadsTheList() {
        var listed = List.of(session("saved", 3_000));
        var ordered = SessionListing.unsavedFirst(Map.of("unsaved", 5_000L), listed);
        assertEquals(List.of("unsaved", "saved"), ids(ordered));
    }

    @Test
    void newestUnsavedSessionSortsAboveOlderOnes() {
        var listed = List.of(session("saved", 3_000));
        var ordered = SessionListing.unsavedFirst(Map.of("older", 2_000L, "newer", 9_000L), listed);
        assertEquals(List.of("newer", "older", "saved"), ids(ordered));
    }

    @Test
    void unsavedSessionIsDatedByItsLiveActivity() {
        var ordered = SessionListing.unsavedFirst(Map.of("unsaved", 5_000L), List.of());
        assertEquals(Instant.ofEpochMilli(5_000), ordered.getFirst().lastModified());
    }

    @Test
    void savedListIsKeptWhenEveryLiveSessionIsSaved() {
        var listed = List.of(session("a", 3_000), session("b", 2_000));
        assertSame(listed, SessionListing.unsavedFirst(Map.of("a", 9_000L), listed));
    }

    @Test
    void savedListIsKeptWhenNothingIsLive() {
        var listed = List.of(session("a", 3_000));
        assertSame(listed, SessionListing.unsavedFirst(Map.of(), listed));
    }
}
