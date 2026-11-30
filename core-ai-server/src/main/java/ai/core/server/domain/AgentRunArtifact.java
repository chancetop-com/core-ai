package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * @author xander
 */
public class AgentRunArtifact {
    public String fileId;

    public String fileName;

    public String contentType;

    public Long size;

    public String sourcePath;

    public String title;

    public String description;

    public ZonedDateTime createdAt;
}
