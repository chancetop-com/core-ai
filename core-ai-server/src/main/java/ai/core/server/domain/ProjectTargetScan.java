package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * "Offered to the attributor" marker of one member record within one project. Whether the attributor
 * attributed the target or skipped it as unclear, the record is not offered again unless it GROWS
 * (its material time moves past {@code material_at}, e.g. a session receives new messages). This is
 * what makes the attribution stage convergent: every record costs at most one LLM pass per version.
 *
 * @author stephen
 */
public class ProjectTargetScan {
    public String id;

    public String projectId;

    // session | run | workflow_run
    public String targetType;

    public String targetId;

    // material time of the record when it was offered (session.last_message_at / run.started_at)
    public ZonedDateTime materialAt;

    public ZonedDateTime scannedAt;
}
