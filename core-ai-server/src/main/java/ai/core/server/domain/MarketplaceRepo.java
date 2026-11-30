package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class MarketplaceRepo {
    public String id;

    @NotNull
    public String name;

    @NotNull
    public String repoUrl;

    @NotNull
    public String branch;

    @NotNull
    public String skillPath;

    public String description;

    public String iconUrl;

    public Integer skillCount;

    public Boolean featured;

    public String category;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
