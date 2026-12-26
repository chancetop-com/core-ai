package ai.core.agent;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Safe changes to an agent's live messages. The turn thread owns them, but a stop request marks the
 * interruption and saves the conversation from its own thread, so both work on the list at the same
 * moment. A walk over the list sees a stable copy; changes that take more than one step hold the list's
 * lock, and so does whoever must not see them half done.
 *
 * @author xander
 */
public final class LiveMessages {
    static List<Message> create() {
        return new CopyOnWriteArrayList<>();
    }

    static void add(List<Message> live, Message message) {
        synchronized (live) {
            live.add(message);
        }
    }

    static void addAll(List<Message> live, List<Message> messages) {
        synchronized (live) {
            live.addAll(messages);
        }
    }

    /** What to save, or to work a replacement out from: never a list that is halfway through a change. */
    public static List<Message> snapshot(List<Message> live) {
        synchronized (live) {
            return new ArrayList<>(live);
        }
    }

    /** Where the user's newest question stands, or -1. The note that a stop leaves in the conversation is not one. */
    public static int lastQuestion(List<Message> live) {
        for (int i = live.size() - 1; i >= 0; i--) {
            var message = live.get(i);
            if (message.role == RoleType.USER && !isStopNote(message)) return i;
        }
        return -1;
    }

    /** Whether this is the note that a stop leaves in the conversation for the model. */
    public static boolean isStopNote(Message message) {
        return AgentInterruptionHandler.isInterruptionMarker(message);
    }

    /**
     * Puts {@code replacement} in the place of the first {@code replaced} messages. Messages that were
     * added while the replacement was worked out (the marker of a stop request) stay behind it, so work it
     * out from a {@link #snapshot} and pass the size of that.
     */
    public static void replaceFirst(List<Message> target, int replaced, List<Message> replacement) {
        synchronized (target) {
            var updated = new ArrayList<>(replacement);
            if (replaced < target.size()) updated.addAll(target.subList(replaced, target.size()));
            target.clear();
            target.addAll(updated);
        }
    }

    private LiveMessages() {
    }
}
