package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Lightweight campaign container: loose organization of agents/workflows/sessions/traces/artifacts.
 * The project itself is a scaffold — it defines the campaign (playbook, report sources, members)
 * and carries the analysis cursors; it holds NO subject state. Current state (phase/summary/action
 * items) lives on {@link ProjectSubject}, history (KPIs/notes/transitions) in {@link ProjectSubjectEvent}.
 *
 * @author stephen
 */
public class Project {
    public String id;

    @NotNull
    public String userId;   // owner

    @NotNull
    public String name;

    public String description;

    public String goal;

    // free-text campaign definition: overall process + KPI evaluation methodology (human-written)
    public String playbook;

    // which members produce the reports this project evaluates (structured, machine-readable)
    public List<ProjectReportSource> reportSources;

    // members attached to this project (membership lives on the project side — definitions carry no project link)
    public List<ProjectMemberRef> members;

    // subject auto-discovery mode: off | propose | create (null = propose); validated in the service layer
    public String autoSubjects;

    // normalized names of rejected proposals: the attributor is told not to propose them again
    public List<String> rejectedSubjectNames;

    // active | archived; validated in service layer
    @NotNull
    public String status;

    // ---- analysis pipeline cursors / single-flight state ----
    public ZonedDateTime lastAnalyzedAt;   // when the attribution stage last completed (attribution job gate)

    // forward-scan cursor of the attribution stage: member records with a material time up to this
    // point have been offered to the attributor at least once. Sessions that grow past it are
    // offered again. Exposed in the UI as "attribution scanned through <date>".
    public ZonedDateTime attributionBackfilledAt;

    public String analysisStatus;          // running | error | idle (single-flight claim marker; null = idle)

    public String analysisError;           // last failed analysis message

    public ZonedDateTime analysisClaimedAt;   // heartbeat of the running claim; stale = the process died mid-run

    public ZonedDateTime lastAnalysisAt;      // when the subject-analysis stage last completed (analysis job gate)

    // v1.4 event backfill marker (migration idempotency only)
    public ZonedDateTime eventsBackfilledAt;

    // cached cost snapshot lives in the project_stats collection (separate entity — core-ng
    // generates codecs only for registered @Collection classes, so $set on an embedded instance
    // fails); stats_dirty/last_stats_at stay here for the refresh job scan and display
    public Boolean statsDirty;

    public ZonedDateTime lastStatsAt;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;

    public ZonedDateTime archivedAt;
}
