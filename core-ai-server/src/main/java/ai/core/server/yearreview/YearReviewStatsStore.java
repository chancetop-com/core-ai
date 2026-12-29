package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewStats.Creations;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Reads what one person did themselves during a period. "Typed" messages leave out everything a person did not write:
 * text copied in by a fork, prompts of scheduled tasks, conversations of other callers and channels, test chats of an
 * editor, and the second arm of a comparison. Deleted conversations are never read. Periods include their start and exclude their end.
 *
 * @author Xander
 */
public interface YearReviewStatsStore {
    List<MessageSlot> messageSlots(String userId, ZonedDateTime from, ZonedDateTime to);

    /** Most used first. */
    List<AgentUse> agentUse(String userId, ZonedDateTime from, ZonedDateTime to);

    /** The conversations the person wrote most in, without forks: those took their title over from another chat. */
    List<ConversationTitle> conversationTitles(String userId, ZonedDateTime from, ZonedDateTime to, int limit);

    /** False as soon as one of the conversations was deleted. */
    boolean allStillThere(List<String> conversationIds);

    Creations creations(String userId, ZonedDateTime from, ZonedDateTime to);

    /** When the first message was kept, whoever wrote it. */
    Optional<ZonedDateTime> firstRecord();

    /**
     * Typed messages of one quarter of an hour. Every time zone is a whole number of quarters away from UTC, so all
     * messages of a slot share their local day and hour.
     */
    record MessageSlot(ZonedDateTime lastAt, long messages) {
    }

    record AgentUse(String agentId, long conversations, long messages) {
    }

    record ConversationTitle(String conversationId, String title) {
    }
}
