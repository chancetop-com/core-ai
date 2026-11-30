package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * In-progress HTML report draft of the report-renderer agent: the agent writes the report section
 * by section through the append_report_section tool (single LLM calls cannot emit a full report),
 * and the report stage assembles the sections into the final artifact once the agent run finishes.
 *
 * @author stephen
 */
public class ProjectReportDraft {
    public String id;          // per-render draft id (passed to the agent via runtime variables)

    public String subjectId;

    public List<String> sections;   // HTML fragments in order; the first carries the <style> block

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
