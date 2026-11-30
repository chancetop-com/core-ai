package ai.core.server.trigger.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * @author stephen
 */
public class Trigger {
    public String id;

    @NotNull
    public String userId;

    @NotNull
    public String name;

    public String description;

    @NotNull
    public TriggerType type;

    @NotNull
    public Boolean enabled;

    public Map<String, String> config;

    @NotNull
    public String actionType;

    public Map<String, String> actionConfig;

    public ZonedDateTime lastTriggeredAt;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
