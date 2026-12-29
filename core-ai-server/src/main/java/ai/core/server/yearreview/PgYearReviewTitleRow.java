package ai.core.server.yearreview;

import core.framework.db.Column;

/**
 * @author Xander
 */
public class PgYearReviewTitleRow {
    @Column(name = "id")
    public String id;

    @Column(name = "title")
    public String title;
}
