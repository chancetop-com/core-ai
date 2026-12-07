package ai.core.server.gateway;

import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.format.DateTimeFormatter;

/**
 * Sends one administrator notification per UTC day summarizing cross-pool overflow. A day without overflow
 * produces no notification, so the absence of a summary is itself the signal that nothing crossed pools.
 *
 * @author stephen
 */
public class GatewayOverflowDailySummaryJob implements Job {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayOverflowDailySummaryJob.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    @Inject
    GatewayOverflowGuardService overflowGuardService;

    @Inject
    GatewayTrafficAlertService alertService;

    @Override
    public void execute(JobContext context) {
        run();
    }

    private void run() {
        try {
            var from = GatewayOverflowGuardService.previousUtcDayStart();
            var to = from.plusDays(1);
            var stats = overflowGuardService.dailyStats(from, to);
            if (stats.count() <= 0) {
                LOGGER.info("no gateway cross-pool overflow on {}, skipping daily summary", DAY.format(from));
                return;
            }
            var reasonLines = stats.byReason().stream()
                    .map(reason -> "- " + reason.reason() + ": " + reason.count())
                    .toList();
            alertService.sendDailySummary(DAY.format(from), stats.count(), reasonLines, overflowGuardService.externalOverflowEnabled());
            LOGGER.info("gateway overflow daily summary sent, day={}, overflowCount={}", DAY.format(from), stats.count());
        } catch (RuntimeException e) {
            // a summary is reporting, not routing: never let it take the scheduler down
            LOGGER.warn("failed to send gateway overflow daily summary", e);
        }
    }
}
