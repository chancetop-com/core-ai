package ai.core.server.domain;

import core.framework.api.validate.NotNull;

/**
 * An allowlisted artifact or attachment with a public identifier independent of its storage location.
 *
 * @author Xander
 */
public class SessionShareFile {
    @NotNull
    public String id;

    public String fileId;

    public String attachmentRefId;

    public String container;

    public String blobName;

    public String fileName;

    public String contentType;

    public Long size;

    public String sourceUrl;

    public String title;

    public String description;

    public Long firstMessageSeq;

    public String sourceETag;
}
