package ai.core.server.apimcp.serviceapi.domain;

import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

/**
 * @author stephen
 */
public class PathParamAdditional {
    @NotNull
    @NotBlank
    public String name;
    public String description;
    public String example;
}
