package ai.core.api.server.evaluation.request;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Request payload to import production AgentRun records as an immutable evaluation dataset revision.
 *
 * @author stephen
 */
public class EvalImportFromRunsRequest {
    @Property(name = "request_key")
    public String requestKey;

    @Property(name = "agent_run_ids")
    public List<String> agentRunIds;

    @Property(name = "name")
    public String name;

    @Property(name = "split")
    public String split;

    @Property(name = "default_arg_match_mode")
    public String defaultArgMatchMode;

    @Property(name = "include_trajectory")
    public Boolean includeTrajectory;

    @Property(name = "include_mock_responses")
    public Boolean includeMockResponses;

    @Property(name = "tags")
    public List<String> tags;
}
