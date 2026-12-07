package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingPolicyWebService;
import core.framework.module.Module;
import core.framework.scheduler.Trigger;

import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/**
 * Gateway traffic-plane observability and guardrails: overflow statistics, the one-click overflow kill
 * switch, route preview, administrator alerts and the daily overflow summary.
 *
 * <p>Loads after the trace, user and notification modules because the guard service reads persisted traces
 * and the alerts go through the notification pipeline, and after {@code GatewayModule} because it hands the
 * already-bound proxy service and LLM provider their alert collaborator.
 *
 * @author stephen
 */
public class GatewayTrafficAlertModule extends Module {
    // 00:15 UTC: the previous UTC day is complete, and no summary is sent when nothing overflowed
    private static final LocalTime DAILY_SUMMARY_TIME = LocalTime.of(0, 15);

    @Override
    protected void initialize() {
        var alertService = bind(GatewayTrafficAlertService.class);
        bind(GatewayOverflowGuardService.class);
        bind(GatewayRoutePreviewService.class);

        // gateway routing is wired in GatewayModule, which loads before the notification pipeline exists
        bean(GatewayProxyService.class).configureTrafficAlerts(alertService);
        bean(GatewayLLMProvider.class).configureTrafficAlerts(alertService);

        api().service(GatewayRoutingPolicyWebService.class, bind(GatewayRoutingPolicyWebServiceImpl.class));
        schedule().trigger("gateway-overflow-daily-summary", bind(GatewayOverflowDailySummaryJob.class),
                new UtcDailyTrigger(DAILY_SUMMARY_TIME));
    }

    /**
     * core-ng's DailyTrigger follows the JVM default zone; the summary reports on a UTC day, so the trigger
     * pins its wall-clock time to UTC regardless of where the pod runs.
     */
    private static final class UtcDailyTrigger implements Trigger {
        private final LocalTime time;

        UtcDailyTrigger(LocalTime time) {
            this.time = time;
        }

        @Override
        public ZonedDateTime next(ZonedDateTime previous) {
            var next = previous.withZoneSameInstant(ZoneOffset.UTC).with(time);
            if (!next.isAfter(previous)) next = next.plusDays(1);
            return next.withZoneSameInstant(previous.getZone());
        }

        @Override
        public String toString() {
            return "daily@" + time + "Z";
        }
    }
}
