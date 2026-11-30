package ai.core.server.domain;

import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class DatasetRecord {
    public String id;

    @NotNull
    public String datasetId;

    @NotNull
    public String agentId;

    // null for session state records (no run dimension)
    public String runId;

    // session state record key, unique per dataset via partial unique index
    public String sessionId;

    public String userId;

    public String data;

    @NotNull
    public ZonedDateTime runStartedAt;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    @NotBlank
    public String createdBy;

    @NotNull
    public ZonedDateTime updatedAt;

    @NotNull
    @NotBlank
    public String updatedBy;
}
