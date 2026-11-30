package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class SkillRepoConfig {
    public String repoUrl;

    public String branch;

    public String skillPath;

    public ZonedDateTime lastSyncedAt;

    public String lastCommitHash;

    public String lastSyncStatus;

    public String lastRejectedCommitHash;

    public String lastSyncError;
}
