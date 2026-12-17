package ai.core.api.server.evaluation.response;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Response payload for importing production AgentRun records into an evaluation dataset revision.
 *
 * @author stephen
 */
public class EvalImportFromRunsResponse {
    @Property(name = "dataset")
    public DatasetRevisionView dataset;

    @Property(name = "imported_count")
    public Integer importedCount;

    @Property(name = "skipped_duplicate_run_ids")
    public List<String> skippedDuplicateRunIds;

    @Property(name = "already_in_previous_revision_run_ids")
    public List<String> alreadyInPreviousRevisionRunIds;

    @Property(name = "warnings")
    public List<String> warnings;
}
