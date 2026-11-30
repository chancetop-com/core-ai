package ai.core.server.apimcp.serviceapi.domain;

import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * @author stephen
 */
public class OperationAdditional {
    @NotNull
    @NotBlank
    public String name;
    public String description;
    public String example;
    @NotNull
    public Boolean enabled = Boolean.TRUE;
    public Boolean needAuth;
    public List<PathParamAdditional> pathParamAdditional;
}
