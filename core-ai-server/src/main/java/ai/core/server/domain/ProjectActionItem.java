package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * Action item embedded in the {@link ProjectSubject} document (current state; every create/status/
 * title change also appends an action_item history event).
 *
 * @author stephen
 */
public class ProjectActionItem {
    public String subjectId;

    public String id;   // UUID generated on create

    public String title;

    public String status;   // open | in_progress | done, validated in service

    public String note;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;

    public String updatedBy;
}
