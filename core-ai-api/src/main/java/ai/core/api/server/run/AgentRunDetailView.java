package ai.core.api.server.run;

import ai.core.api.server.approval.PendingApprovalView;
import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class AgentRunDetailView {
    @NotNull
    @Property(name = "id")
    public String id;

    @NotNull
    @Property(name = "agent_id")
    public String agentId;

    @NotNull
    @Property(name = "triggered_by")
    public String triggeredBy;

    @NotNull
    @Property(name = "status")
    public RunStatus status;

    @Property(name = "input")
    public String input;

    @Property(name = "output")
    public String output;

    @Property(name = "error")
    public String error;

    @Property(name = "error_stack")
    public String errorStack;

    @Property(name = "token_usage")
    public Map<String, Long> tokenUsage;

    @Property(name = "outcome_evaluation")
    public OutcomeEvaluationView outcomeEvaluation;

    @Property(name = "stage_latencies_ms")
    public StageLatenciesView stageLatenciesMs;

    @Property(name = "cost_usd")
    public Double costUsd;

    @Property(name = "budget_exhausted")
    public Boolean budgetExhausted;

    @Property(name = "trace_id")
    public String traceId;

    @Property(name = "started_at")
    public ZonedDateTime startedAt;

    @Property(name = "completed_at")
    public ZonedDateTime completedAt;

    @Property(name = "transcript")
    public List<TranscriptEntryView> transcript;

    @Property(name = "artifacts")
    public List<ArtifactView> artifacts;

    @Property(name = "pending_approval")
    public PendingApprovalView pendingApproval;

    public static class TranscriptEntryView {
        @Property(name = "ts")
        public String timestamp;

        @Property(name = "role")
        public String role;

        @Property(name = "content")
        public String content;

        @Property(name = "name")
        public String name;

        @Property(name = "args")
        public String args;

        @Property(name = "status")
        public String status;

        @Property(name = "result")
        public String result;
    }

    public static class ArtifactView {
        @Property(name = "file_id")
        public String fileId;

        @Property(name = "file_name")
        public String fileName;

        @Property(name = "content_type")
        public String contentType;

        @Property(name = "size")
        public Long size;

        @Property(name = "source_path")
        public String sourcePath;

        @Property(name = "title")
        public String title;

        @Property(name = "description")
        public String description;

        @Property(name = "download_url")
        public String downloadUrl;

        @Property(name = "created_at")
        public ZonedDateTime createdAt;
    }
}
