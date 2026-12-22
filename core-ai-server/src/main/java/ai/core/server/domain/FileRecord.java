package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class FileRecord {
    public String id;

    public String shortId;

    @NotNull
    public String userId;

    @NotNull
    public String fileName;

    public String contentType;

    @NotNull
    public Long size;

    public String contentHash;

    public String data;

    public String storagePath;

    public String thumbStoragePath;

    public String shareToken;

    public ZonedDateTime sharedAt;

    @NotNull
    public ZonedDateTime createdAt;
}
