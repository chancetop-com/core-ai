package ai.core.server.yearreview;

import core.framework.db.Column;

/**
 * @author Xander
 */
public class PgYearReviewLetterRow {
    @Column(name = "status")
    public String status;

    @Column(name = "claim_token")
    public String claimToken;

    @Column(name = "letter")
    public String letter;

    @Column(name = "abandoned")
    public Boolean abandoned;
}
