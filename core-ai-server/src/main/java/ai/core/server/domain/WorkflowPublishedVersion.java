package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * An immutable workflow snapshot. Non-preview rows are manual versions (v1/v2/...) created by an explicit user save;
 * preview rows are throwaway snapshots used only for Test. Publishing a workflow moves the definition's public
 * pointer to one manual version; it does not mutate the version itself.
 *
 * @author Xander
 */
public class WorkflowPublishedVersion {
    public String id;

    @NotNull
    public String workflowId;

    @NotNull
    public Integer version;

    // a throwaway snapshot created to run the draft (preview); not promoted to the definition's published version
    public Boolean preview;

    public WorkflowVersionStatus status;

    public String sha256;

    public String graph;

    public Map<String, String> envVars;

    // node_id -> serialized AgentPublishedConfig snapshot; populated when AGENT/LLM executors land (1c).
    public Map<String, String> agentSnapshots;

    public Map<String, String> agentSnapshotSources;

    public Map<String, String> toolDigests;

    public String publishedBy;

    public ZonedDateTime publishedAt;
}
