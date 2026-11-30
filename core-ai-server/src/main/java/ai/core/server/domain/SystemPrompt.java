package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author Xander
 */
public class SystemPrompt {
    public String id;

    @NotNull
    public String promptId;

    @NotNull
    public String name;

    public String description;

    @NotNull
    public String content;

    public List<String> variables;

    @NotNull
    public Integer version;

    public String changelog;

    public List<String> tags;

    @NotNull
    public String userId;

    @NotNull
    public ZonedDateTime createdAt;
}
