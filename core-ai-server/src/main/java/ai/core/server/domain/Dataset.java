package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author stephen
 */
public class Dataset {
    public String id;

    @NotNull
    public String name;

    public String description;

    @NotNull
    public String userId;

    // null means GENERAL (backward compatible with existing datasets)
    public DatasetType type;

    public List<SchemaField> schema;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
