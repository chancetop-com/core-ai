package ai.core.server.run;

import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;

import java.time.ZonedDateTime;

/**
 * @author Lim Chen
 */
public class AgentRunIdempotencyCleanupJob implements Job {
    @Inject
    AgentRunIdempotencyStore store;

    @Override
    public void execute(JobContext context) {
        store.deleteExpired(ZonedDateTime.now());
    }
}
