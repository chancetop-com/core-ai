package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

public class UserReport {
    public String id;

    @NotNull
    public String userId;

    @NotNull
    public String title;

    public String content;

    public String type;

    public List<String> tags;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
