package ai.core.server.comparison.domain;

import java.time.ZonedDateTime;

/**
 * One tester's vote on one turn of a session pair; upserted by (comparison_id, session_a, turn).
 *
 * @author stephen
 */
public class ComparisonVote {
    public String id;

    public String comparisonId;

    public String pairId;

    public String sessionA;

    public String sessionB;

    /** 1-based ordinal of the user turn within the pair. */
    public Long turn;

    public ComparisonVoteChoice chosen;

    public String comment;

    public String messageA;

    public String messageB;

    public String userId;

    public ZonedDateTime createdAt;
}
