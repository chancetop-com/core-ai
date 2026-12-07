package ai.core.server.sandbox.admin;

import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;

import java.time.ZonedDateTime;

/**
 * Periodically prunes persisted sandbox diagnostic events older than the retention window.
 *
 * @author xander
 */
public class SandboxEventsRetentionJob implements Job {
    private static final int RETENTION_DAYS = 30;

    @Inject
    SandboxEventStore eventStore;

    @Override
    public void execute(JobContext context) {
        eventStore.deleteOlderThan(ZonedDateTime.now().minusDays(RETENTION_DAYS));
    }
}
