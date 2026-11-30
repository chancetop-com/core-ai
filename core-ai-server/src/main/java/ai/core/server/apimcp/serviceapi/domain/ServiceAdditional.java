package ai.core.server.apimcp.serviceapi.domain;

import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * @author stephen
 */
public class ServiceAdditional {
    @NotNull
    @NotBlank
    public String name;
    public String description;
    @NotNull
    public Boolean enabled = Boolean.TRUE;
    public List<OperationAdditional> operationAdditional;
}
