package ai.core.server.approval;

import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.ZonedDateTime;

/**
 * Retention cleanup job for terminal approval checkpoints and expired capability tokens.
 * Red line: NEVER deletes PENDING approvals or WAITING/READY/CLAIMED checkpoints.
 *
 * @author Stephen
 */
public class ToolApprovalCleanupJob implements Job {
    public static final int DEFAULT_RETENTION_DAYS = 14;
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolApprovalCleanupJob.class);

    @Inject
    public ToolApprovalStore store;

    public Clock clock = Clock.systemUTC();
    public int retentionDays = DEFAULT_RETENTION_DAYS;

    @Override
    public void execute(JobContext context) {
        cleanup();
    }

    public CleanupStats cleanup() {
        var cutoff = ZonedDateTime.now(clock).minusDays(Math.max(1, retentionDays));
        int checkpointsCleaned = store.cleanupTerminalCheckpoints(cutoff);
        int tokensDeleted = store.cleanupExpiredTokens(cutoff);
        if (checkpointsCleaned > 0 || tokensDeleted > 0) {
            LOGGER.info("cleaned tool approval retention data, checkpointsCleaned={}, tokensDeleted={}, cutoff={}",
                    checkpointsCleaned, tokensDeleted, cutoff);
        }
        return new CleanupStats(checkpointsCleaned, tokensDeleted);
    }

    public record CleanupStats(int checkpointsCleaned, int tokensDeleted) {
    }
}
