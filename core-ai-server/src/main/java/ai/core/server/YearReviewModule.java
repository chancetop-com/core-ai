package ai.core.server;

import ai.core.api.server.yearreview.YearReviewWebService;
import ai.core.server.yearreview.PgYearReviewAgentRow;
import ai.core.server.yearreview.PgYearReviewCountRow;
import ai.core.server.yearreview.PgYearReviewLetterRow;
import ai.core.server.yearreview.PgYearReviewLetterStore;
import ai.core.server.yearreview.PgYearReviewMediaRow;
import ai.core.server.yearreview.PgYearReviewRecordsRow;
import ai.core.server.yearreview.PgYearReviewSlotRow;
import ai.core.server.yearreview.PgYearReviewStatsStore;
import ai.core.server.yearreview.PgYearReviewTitleRow;
import ai.core.server.yearreview.YearReviewLetterService;
import ai.core.server.yearreview.YearReviewLetterStore;
import ai.core.server.yearreview.YearReviewLetterWriter;
import ai.core.server.yearreview.YearReviewStatsService;
import ai.core.server.yearreview.YearReviewStatsStore;
import ai.core.server.yearreview.YearReviewWebServiceImpl;
import core.framework.module.Module;

/**
 * Everybody's own year in review.
 *
 * @author Xander
 */
public class YearReviewModule extends Module {
    @Override
    protected void initialize() {
        db().view(PgYearReviewSlotRow.class);
        db().view(PgYearReviewAgentRow.class);
        db().view(PgYearReviewTitleRow.class);
        db().view(PgYearReviewCountRow.class);
        db().view(PgYearReviewMediaRow.class);
        db().view(PgYearReviewRecordsRow.class);
        db().view(PgYearReviewLetterRow.class);
        bind(YearReviewStatsStore.class, bind(PgYearReviewStatsStore.class));
        bind(YearReviewLetterStore.class, bind(PgYearReviewLetterStore.class));
        bind(YearReviewStatsService.class);
        bind(YearReviewLetterWriter.class);
        bind(YearReviewLetterService.class);
        api().service(YearReviewWebService.class, bind(YearReviewWebServiceImpl.class));
    }
}
