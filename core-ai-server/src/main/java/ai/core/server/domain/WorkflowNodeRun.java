package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * A node execution at one scope: the engine's only durable per-node fact, and a checkpoint for value reuse,
 * recovery and observability. Identity is (run_id, node_id, scope_path_key), so a container sub-graph node
 * executed N times yields N distinct records; the race-safe insert relies on the unique index over those
 * three fields (same idiom as spans.span_id — see SchemaMigrationVWorkflowIndexes).
 *
 * <p>Control flow is carried by {@code chosen_edge_ids} alone: null means NORMAL (every out-edge active),
 * non-null means BRANCH (only those edges active). The planner derives all edge verdicts from this; edge
 * tri-state is never stored.
 *
 * @author Xander
 */
public class WorkflowNodeRun {
    public String id;

    @NotNull
    public String runId;

    public String workflowId;

    @NotNull
    public String nodeId;

    public String nodeType;

    public List<ScopeFrame> scopePath;

    @NotNull
    public String scopePathKey;

    @NotNull
    public NodeRunStatus status;

    public String inputJson;

    public String output;

    // Downstream file references this node produced (AGENT lifts them from its child run; AGGREGATOR unions its
    // inputs'). Exposed as nodes.<id>.artifacts in the variable pool. Empty/absent for nodes that produce no file.
    public List<ArtifactRef> artifacts;

    public List<String> chosenEdgeIds;

    public String childRunId;

    public String externalCallRef;

    public String spanId;

    public WorkflowNodeTraceMetadata traceMetadata;

    public Integer attempt;

    // Mirrors the owning run's preview flag so a TTL can co-expire preview node-runs with their preview run/version.
    public Boolean preview;

    public String error;

    public String errorStack;

    public ZonedDateTime startedAt;

    public ZonedDateTime completedAt;

    public ZonedDateTime createdAt;
}
