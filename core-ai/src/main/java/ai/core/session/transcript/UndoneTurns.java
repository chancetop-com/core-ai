package ai.core.session.transcript;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds the transcript turns an undo takes back. Undo works on the model's context, which leaves stopped and
 * failed turns out, so the newest transcript turn need not be the one that was undone.
 *
 * @author xander
 */
final class UndoneTurns {
    /**
     * @param asked        the user message that was removed from the context
     * @param messageIndex where it stood in the context
     * @param finished     whether its turn had finished; a stopped or failed one stays in the context until the session is reloaded
     * @return the start of the undone turn and of every turn after it; empty when none matches
     */
    static List<TranscriptRecord> of(List<TranscriptRecord> records, String asked, int messageIndex, boolean finished) {
        var starts = visibleStarts(records);
        if (starts.isEmpty()) return List.of();
        var before = starts.getLast().number("message_count_before");
        if (before != null && messageIndex >= before) return List.of(starts.getLast());
        int match = -1;
        for (int i = starts.size() - 1; i >= 0; i--) {
            var ending = ending(records, starts.get(i).turnId);
            var leftOut = ending != null && !Boolean.TRUE.equals(ending.bool("interrupted"));
            var hit = asked(starts.get(i), asked);
            if (hit && !finished) return List.copyOf(starts.subList(i, starts.size()));
            if (hit && (match < 0 || !leftOut)) match = i;
            // a turn that was cut off may have died before anything of it reached the context, and one that was
            // written down from the messages later may have failed, which they do not tell
            if (hit && !leftOut || ending == null && !Boolean.TRUE.equals(starts.get(i).synthetic)) break;
        }
        return match < 0 ? List.of() : List.copyOf(starts.subList(match, starts.size()));
    }

    static List<TranscriptRecord> visibleStarts(List<TranscriptRecord> records) {
        var rewinds = TranscriptRewind.of(records);
        var starts = new ArrayList<TranscriptRecord>();
        for (var record : records) {
            if (!TranscriptKinds.TURN_START.equals(record.kind)) continue;
            if (TranscriptRewind.turnSeq(record.turnId) >= 0 && !rewinds.covers(record.turnId)) starts.add(record);
        }
        return starts;
    }

    /** How a turn ended that did not finish: stopped, failed or cut off. Null for a finished one. */
    private static TranscriptRecord ending(List<TranscriptRecord> records, String turnId) {
        for (var record : records) {
            if (!turnId.equals(record.turnId)) continue;
            var field = TranscriptKinds.ERROR.equals(record.kind) ? "terminal" : "cancelled";
            var ends = TranscriptKinds.ERROR.equals(record.kind) || TranscriptKinds.TURN_COMPLETE.equals(record.kind);
            if (ends && Boolean.TRUE.equals(record.bool(field))) return record;
        }
        return null;
    }

    private static boolean asked(TranscriptRecord start, String message) {
        var inputs = start.objects("inputs");
        if (inputs == null || inputs.isEmpty() || message == null) return false;
        var text = inputs.getFirst().get("text");
        if (text == null) text = inputs.getFirst().get("text_preview");
        return text != null && !text.toString().isBlank() && message.startsWith(text.toString());
    }

    private UndoneTurns() {
    }
}
