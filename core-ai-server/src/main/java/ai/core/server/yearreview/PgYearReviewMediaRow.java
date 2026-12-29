package ai.core.server.yearreview;

import core.framework.db.Column;

/**
 * @author Xander
 */
public class PgYearReviewMediaRow {
    @Column(name = "images")
    public Long images;

    @Column(name = "videos")
    public Long videos;
}
