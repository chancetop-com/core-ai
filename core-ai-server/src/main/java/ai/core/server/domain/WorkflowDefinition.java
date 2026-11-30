package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * The editable draft of a workflow. Auto-save overwrites {@link #draftGraph}; an explicit "save version" captures
 * that draft into an immutable {@link WorkflowPublishedVersion}. The public workflow is only a pointer to one
 * saved version, so editing the draft never changes what API callers or WORKFLOW nodes run.
 *
 * @author Xander
 */
public class WorkflowDefinition {
    public String id;

    @NotNull
    public String userId;

    @NotNull
    public String name;

    public String description;

    public WorkflowMode mode;

    public String draftGraph;

    public WorkflowVisibility visibility;

    public WorkflowDefinitionStatus status;

    public String publishedVersionId;

    public Integer publishedVersion;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;

    public ZonedDateTime archivedAt;

    public String archivedBy;
}
