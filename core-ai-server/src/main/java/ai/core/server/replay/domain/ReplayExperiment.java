package ai.core.server.replay.domain;

import java.time.ZonedDateTime;

/**
 * A replay experiment: snapshot of one LLM span's request/response plus the
 * editable draft and the runs executed against it.
 * <p>
 * The experiment owns all payload snapshots (traces are archived and deleted
 * after the retention window), runs live in a separate collection because a
 * run's full request snapshot can reach MB scale.
 *
 * @author stephen
 */
public class ReplayExperiment {
    public String id;

    public String userId;

    public ReplayExperimentOrigin origin;

    // ── Source references (display / jump-back only, not required to survive) ──
    public String traceId;

    public String spanId;

    // ── Denormalized from Trace/Span for list filtering ──
    public String agentId;

    public String agentName;

    public String sessionId;

    public String traceSource;

    public String spanName;

    public String originalModel;

    // ── Payload snapshots (survive trace archiving) ──
    public String originalInput;

    public String originalOutput;

    public String originalParams;

    public ReplayUsage originalUsage;

    public String traceSnapshot;

    // ── Editing state ──
    public String draftRequest;

    public String note;

    public Integer runCount;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
