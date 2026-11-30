package ai.core.server.apimcp.serviceapi.domain;

import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author stephen
 */
public class ServiceApi {
    public String id;
    @NotNull
    @NotBlank
    public String name;
    @NotNull
    public Boolean enabled = Boolean.TRUE;
    public String baseUrl;
    @NotNull
    @NotBlank
    public String version;
    public String description;
    public String url;
    public String payload;
    public String definitionFormat;
    public List<ServiceAdditional> serviceAdditional;
    public List<TypeAdditional> typeAdditional;
    public String createdBy;
    public ZonedDateTime createdAt;
    public String updatedBy;
    public ZonedDateTime updatedAt;
}
