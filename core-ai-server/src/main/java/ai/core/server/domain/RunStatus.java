package ai.core.server.domain;

/**
 * @author stephen
 */
public enum RunStatus {
    PENDING,
    RUNNING,
    // parked on a HUMAN_INPUT node — not claimable (claim filter only takes PENDING/RUNNING); the resume
    // endpoint flips it back to PENDING. Not terminal: no completed_at.
    PAUSED,
    WAITING_APPROVAL,
    COMPLETED,
    FAILED,
    TIMEOUT,
    CANCELLED,
    // schedule occurrence consumed without execution (SKIP concurrency policy, or agent missing/unpublished);
    // written by AgentScheduler only, never by workflow child runs
    SKIPPED,
    // refused by entry admission (run queue or per-agent concurrency full) — kept apart from FAILED so
    // capacity rejections do not pollute failure rates
    REJECTED
}
