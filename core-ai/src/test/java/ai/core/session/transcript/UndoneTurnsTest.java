package ai.core.session.transcript;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author xander
 */
class UndoneTurnsTest {
    private final List<TranscriptRecord> records = new ArrayList<>();

    private TranscriptRecord append(String kind, String turnId) {
        var record = new TranscriptRecord();
        record.seq = records.size() + 1L;
        record.kind = kind;
        record.turnId = turnId == null ? "t" + record.seq : turnId;
        records.add(record);
        return record;
    }

    private TranscriptRecord turn(String question, int messagesBefore) {
        var start = append(TranscriptKinds.TURN_START, null);
        start.put("inputs", List.of(Map.of("text", question))).put("message_count_before", (long) messagesBefore);
        return append(TranscriptKinds.TURN_COMPLETE, start.turnId);
    }

    private List<String> undone(String asked, int messageIndex) {
        return undone(asked, messageIndex, true);
    }

    private List<String> undone(String asked, int messageIndex, boolean finished) {
        return UndoneTurns.of(records, asked, messageIndex, finished).stream()
                .map(start -> String.valueOf(start.objects("inputs").getFirst().get("text"))).toList();
    }

    @Test
    void theLastTurnWhenTheMessageStandsInIt() {
        turn("one", 1);
        turn("two", 3);
        assertEquals(List.of("two"), undone("a message sent while it was running", 5));
    }

    @Test
    void theTurnBehindAStoppedAndAFailedOne() {
        turn("one", 1);
        turn("two", 3);
        turn("stopped", 5).put("cancelled", Boolean.TRUE);
        turn("failed", 5).put("terminal", Boolean.TRUE).kind = TranscriptKinds.ERROR;
        assertEquals(List.of("two", "stopped", "failed"), undone("two", 3));
    }

    @Test
    void theTurnBehindOneThatDiedBeforeItReachedTheContext() {
        turn("one", 1);
        turn("two", 3);
        turn("killed", 5).put("cancelled", Boolean.TRUE).put("interrupted", Boolean.TRUE);
        assertEquals(List.of("two", "killed"), undone("two", 3));
        assertEquals(List.of("killed"), undone("killed", 2), "after a compression the position says nothing");
    }

    @Test
    void theOneInTheContextWhenTheSameWordsWereStoppedLater() {
        turn("one", 1);
        turn("go on", 3);
        turn("go on", 5).put("cancelled", Boolean.TRUE);
        assertEquals(List.of("go on", "go on"), undone("go on", 3));
    }

    @Test
    void onlyTheStoppedOneWhileItIsStillInTheContext() {
        turn("one", 1);
        turn("go on", 3);
        turn("go on with the tests", 5).put("cancelled", Boolean.TRUE);
        assertEquals(List.of("go on with the tests"), undone("go on with the tests", 2, false), "after a compression the position says nothing");
        turn("go on", 6).put("cancelled", Boolean.TRUE);
        assertEquals(List.of("go on"), undone("go on", 2, false));
    }

    @Test
    void theTurnBehindOneThatNobodyKnowsTheEndOf() {
        turn("one", 1);
        turn("two", 3);
        turn("written down later, failed", 5);
        records.forEach(record -> record.synthetic = Boolean.TRUE);
        assertEquals(List.of("two", "written down later, failed"), undone("two", 3));
    }

    @Test
    void nothingWhenAFinishedTurnStandsBetween() {
        turn("one", 1);
        turn("two", 3);
        assertEquals(List.of(), undone("one", 1));
    }
}
