package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * One execution of a published workflow version: the durable cursor plus the single cross-replica claim
 * (lease). Mirrors AgentRun (status) + AgentSchedule.nextRunAt (the CAS-on-a-timestamp lease). The
 * authoritative per-node facts live in WorkflowNodeRun; this document holds only run-level state and the
 * lease. There is deliberately no edge_state cache here — the planner re-derives it from node-runs.
 *
 * @author Xander
 */
public class WorkflowRun {
    public String id;

    @NotNull
    public String workflowId;

    public String versionId;

    public String versionSha256;

    @NotNull
    public String userId;

    public WorkflowMode mode;

    public String sessionId;

    public TriggerType triggeredBy;

    // True for draft-preview ("Test") runs, whose pinned version is a throwaway preview snapshot. A TTL co-expires
    // these runs with that 1-day version snapshot so run history never shows a run whose graph snapshot is gone.
    public Boolean preview;

    // ---- resume-from-node lineage: set only when this run was seeded from a source run's frozen prefix ----
    public String resumedFromRunId;

    public String resumeFromNodeId;

    // ---- Sub-workflow lineage (WORKFLOW node): set when this run is a child started by a parent run's WORKFLOW node ----
    public String parentRunId;

    public String parentNodeId;

    // nesting depth from the top-level run (top-level = 0). The runtime recursion backstop caps this.
    public Integer depth;

    @NotNull
    public RunStatus status;

    public WorkflowVisibility visibility;

    public String input;

    public String output;

    // Files the run delivers to the caller: the union (by file_id) of every COMPLETED node-run's artifacts.
    public List<ArtifactRef> artifacts;

    public TokenUsage tokenUsage;

    public String error;

    // ---- run-level CAS lease: the only cross-replica claim (mirrors AgentSchedule.nextRunAt) ----
    public String claimedBy;

    public ZonedDateTime leaseUntil;

    public ZonedDateTime startedAt;

    public ZonedDateTime completedAt;

    public ZonedDateTime createdAt;
}
