package ai.core.server.domain;

import core.framework.api.validate.NotNull;

/**
 * @author stephen
 */
public class AgentDatasetConfig {
    @NotNull
    public String datasetId;

    @NotNull
    public DatasetPermission permission = DatasetPermission.READ;

    public Boolean isOutput;
}
