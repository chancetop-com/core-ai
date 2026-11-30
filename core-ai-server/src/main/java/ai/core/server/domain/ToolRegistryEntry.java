package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * @author stephen
 */
public class ToolRegistryEntry {
    public String id;

    @NotNull
    public String name;

    public String description;

    @NotNull
    public ToolType type;

    public String category;

    @NotNull
    public Map<String, String> config;

    public String rawConfig;

    @NotNull
    public Boolean enabled;

    @NotNull
    public ZonedDateTime createdAt;
}
