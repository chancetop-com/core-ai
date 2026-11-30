package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * Append-only event row of the authoritative subject history (product decision D7). The embedded
 * arrays on the project document stay the "current state" read surface; this collection feeds the
 * timeline, trends and the HTML campaign report renderer.
 *
 * @author stephen
 */
public class ProjectSubjectEvent {
    public static final String TYPE_PHASE = "phase";
    public static final String TYPE_SUMMARY = "summary";
    public static final String TYPE_KPI = "kpi";
    public static final String TYPE_ACTION_ITEM = "action_item";
    public static final String TYPE_NOTE = "note";
    public static final String TYPE_SUBJECT_STATUS = "subject_status";

    public String id;

    public String projectId;

    public String subjectId;

    // phase | summary | kpi | action_item | note | subject_status
    public String type;

    // grouping key: phase name / kpi key / action item id
    public String key;

    // the new value at this point: new phase / kpi value / new status / content
    public String value;

    // optional JSON context: {unit} / {previous_phase} / {title}
    public String meta;

    public ZonedDateTime at;   // event time = write time

    public String createdBy;   // "project-agent" or the acting userId
}
