package ai.core.server.sandbox;

import core.framework.api.json.Property;

import java.util.List;
import java.util.Map;

/**
 * JSON wire messages exchanged with {@code core-ai-sandbox-runtime}.
 *
 * @author stephen
 */
public final class SandboxRuntimeProtocol {
    private SandboxRuntimeProtocol() {
    }

    public static class BindRequest {
        @Property(name = "server_url")
        public String serverUrl;
        @Property(name = "token")
        public String token;
        @Property(name = "session_id")
        public String sessionId;
        @Property(name = "agent_name")
        public String agentName;
        @Property(name = "expires_at")
        public long expiresAt;
    }

    public static class ExecuteRequest {
        @Property(name = "tool")
        public String tool;
        @Property(name = "arguments")
        public String arguments;
        @Property(name = "client_job_id")
        public String clientJobId;
    }

    public static class HealthResponse {
        @Property(name = "status")
        public String status;
        @Property(name = "bound")
        public Boolean bound;
        @Property(name = "sync_max_timeout_ms")
        public Long syncMaxTimeoutMs;
        @Property(name = "async_max_timeout_ms")
        public Long asyncMaxTimeoutMs;
        @Property(name = "async_default_timeout_ms")
        public Long asyncDefaultTimeoutMs;
        @Property(name = "async_retention_ms")
        public Long asyncRetentionMs;
        @Property(name = "max_async_tasks")
        public Integer maxAsyncTasks;
        @Property(name = "running_async_tasks")
        public Integer runningAsyncTasks;
        @Property(name = "token_expires_at")
        public Long tokenExpiresAt;
    }

    public static class ExecuteResponse {
        @Property(name = "status")
        public String status;
        @Property(name = "result")
        public String result;
        @Property(name = "task_id")
        public String taskId;
        @Property(name = "duration_ms")
        public Long durationMs;
        @Property(name = "job_state")
        public String jobState;
        @Property(name = "started_at_ms")
        public Long startedAtMs;
        @Property(name = "deadline_at_ms")
        public Long deadlineAtMs;
        @Property(name = "effective_timeout_ms")
        public Long effectiveTimeoutMs;
        @Property(name = "policy_cap_ms")
        public Long policyCapMs;
        @Property(name = "budget_clamped")
        public Boolean budgetClamped;
        @Property(name = "log_path")
        public String logPath;
        @Property(name = "log_bytes")
        public Long logBytes;
        @Property(name = "last_output_at_ms")
        public Long lastOutputAtMs;
        @Property(name = "tail_excerpt")
        public String tailExcerpt;
        @Property(name = "checkpoint_path")
        public String checkpointPath;
        @Property(name = "checkpoint_exists")
        public Boolean checkpointExists;
        @Property(name = "exit_code")
        public Integer exitCode;
        @Property(name = "graceful_exit")
        public Boolean gracefulExit;
    }

    public static class McpStartRequest {
        @Property(name = "id")
        public String id;
        @Property(name = "command")
        public String command;
        @Property(name = "args")
        public List<String> args;
        @Property(name = "env")
        public Map<String, String> env;
    }

    public static class McpStopRequest {
        @Property(name = "id")
        public String id;
    }
}
