package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

public class UserTodo {
    public String id;

    @NotNull
    public String userId;

    @NotNull
    public String title;

    public String description;

    @NotNull
    public Boolean completed = Boolean.FALSE;

    public String priority;

    public ZonedDateTime dueDate;

    /** MANUAL or AUTO; documents written before the field existed read as MANUAL. */
    @NotNull
    public String source = "MANUAL";

    /** AUTO only: the local date (Asia/Shanghai) whose sessions were summarized. */
    public String originDate;

    /** AUTO only: the sessions that produced this todo. */
    public List<String> originSessionIds;

    /** AUTO only: deterministic dedupe key, one per user/day/session/title. */
    public String dedupeKey;

    /** AUTO only: the model that summarized the sessions. */
    public String generatedBy;

    public ZonedDateTime generatedAt;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
