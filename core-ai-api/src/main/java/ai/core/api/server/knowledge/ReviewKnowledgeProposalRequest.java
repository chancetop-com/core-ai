package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

/**
 * Reviewer decision payload for approving or rejecting a knowledge proposal.
 *
 * @author xander
 */
public class ReviewKnowledgeProposalRequest {
    @Property(name = "review_note")
    public String reviewNote;

    @Property(name = "confirm_shrinkage")
    public Boolean confirmShrinkage;
}
