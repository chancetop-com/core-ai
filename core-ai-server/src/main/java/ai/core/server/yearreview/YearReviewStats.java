package ai.core.server.yearreview;

import java.time.LocalDate;

/**
 * Everything one person's review is made of. It is counted anew on every visit and never stored.
 *
 * @param recordsSince the day this server began to keep chats, when that was after the year had begun; null otherwise
 * @author Xander
 */
public record YearReviewStats(YearReviewPeriod period, YearReviewActivity activity, Conversations conversations, Creations creations, LocalDate recordsSince) {
    /** Nothing was written and nothing was made, so there is no year to look back on. */
    public boolean isEmpty() {
        return activity.isEmpty() && creations.images() == 0 && creations.videos() == 0 && creations.agents() == 0;
    }

    /**
     * @param total          conversations the person wrote in
     * @param distinctAgents agents they talked to, including ones that no longer exist
     * @param favourite      the agent they wrote to most; null when it was deleted or is no longer theirs to see
     */
    public record Conversations(long total, int distinctAgents, FavouriteAgent favourite) {
    }

    /** @param personalAssistant the assistant everybody gets, whose name contains its owner's */
    public record FavouriteAgent(String name, boolean personalAssistant) {
    }

    /**
     * @param images times the person had pictures made; one time can bring several
     * @param videos times the person had a video made
     * @param agents agents they built that still exist
     */
    public record Creations(long images, long videos, long agents) {
    }
}
