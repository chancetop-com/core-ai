package ai.core.server.sandbox;

import ai.core.server.sandbox.admin.SandboxFailureCode;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.UUID;

/**
 * Parses sandbox runtime v1/v2 JSON responses, builds structured job guidance messages,
 * attaches job telemetry stats, and clamps server-side async timeout arguments.
 *
 * @author stephen
 */
final class SandboxResponseParser {
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxResponseParser.class);

    @SuppressFBWarnings("REC_CATCH_EXCEPTION")
    static ToolCallResult parseResponse(String baseUrl, String responseBody, long durationMs,
                                        boolean namespacePendingTask, String preGeneratedJobId, Long requestedTimeoutMs) {
        try {
            var root = JsonUtil.OBJECT_MAPPER.readTree(responseBody);
            var status = textField(root, "status");
            var normalizedStatus = status == null ? "" : status.toLowerCase(Locale.ROOT);
            var resultText = textField(root, "result");
            var taskId = textField(root, "task_id");
            var result = switch (normalizedStatus) {
                case "completed" -> ToolCallResult.completed(resultText)
                        .withDuration(durationMs)
                        .withStats("sandboxStatus", "completed")
                        .withStats("jobState", "COMPLETED");
                case "failed" -> ToolCallResult.failed(resultText)
                        .withDuration(durationMs)
                        .withStats("sandboxStatus", "failed")
                        .withStats("jobState", "FAILED")
                        .withStats("errorCode", "JOB_EXECUTION_FAILED");
                case "cancelled" -> ToolCallResult.failed(cancelledMessage(resultText))
                        .withDuration(durationMs)
                        .withStats("sandboxStatus", "cancelled")
                        .withStats("taskStatus", "cancelled")
                        .withStats("jobState", "CANCELLED")
                        .withStats("errorCode", "JOB_CANCELLED");
                case "timeout" -> timeoutResult(root, resultText, durationMs, namespacePendingTask);
                case "pending" -> pendingResult(root, taskId, durationMs, namespacePendingTask, preGeneratedJobId, requestedTimeoutMs);
                default -> ToolCallResult.hardFailed("Unknown sandbox response: " + status)
                        .withDuration(durationMs);
            };
            attachJobStats(root, result, requestedTimeoutMs);
            return result;
        } catch (Exception e) {
            if (!namespacePendingTask) {
                LOGGER.warn("failed to parse sandbox poll response: url={}, error={}", baseUrl, e.getMessage());
                return null;
            }
            return ToolCallResult.hardFailed("Failed to parse sandbox response: " + e.getMessage(), e)
                    .withDuration(durationMs);
        }
    }

    static boolean isAsyncArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) return false;
        try {
            var node = JsonUtil.OBJECT_MAPPER.readTree(arguments);
            return node.path("run_in_background").asBoolean(false) || node.path("async").asBoolean(false);
        } catch (JsonProcessingException ignored) {
            return false;
        }
    }

    static Long extractRequestedTimeoutMs(String arguments) {
        if (arguments == null || arguments.isBlank()) return null;
        try {
            var node = JsonUtil.OBJECT_MAPPER.readTree(arguments);
            if (node.has("timeout_ms") && node.get("timeout_ms").isNumber()) {
                return node.get("timeout_ms").asLong();
            }
            if (node.has("timeout") && node.get("timeout").isNumber()) {
                return node.get("timeout").asLong();
            }
        } catch (JsonProcessingException ignored) {
            return null;
        }
        return null;
    }

    static String clampAsyncArgumentsTimeout(String arguments, long serverCapMs) {
        if (arguments == null || arguments.isBlank() || serverCapMs <= 0) return arguments;
        try {
            var node = JsonUtil.OBJECT_MAPPER.readTree(arguments);
            if (!(node instanceof ObjectNode obj)) return arguments;
            boolean changed = clampField(obj, "timeout", serverCapMs);
            changed = clampField(obj, "timeout_ms", serverCapMs) || changed;
            return changed ? JsonUtil.OBJECT_MAPPER.writeValueAsString(obj) : arguments;
        } catch (JsonProcessingException ignored) {
            return arguments;
        }
    }

    private static boolean clampField(ObjectNode obj, String field, long capMs) {
        if (obj.has(field) && obj.get(field).isNumber() && obj.get(field).asLong() > capMs) {
            obj.put(field, capMs);
            return true;
        }
        return false;
    }

    private static ToolCallResult timeoutResult(JsonNode root, String resultText, long durationMs, boolean isSyncCall) {
        if (isSyncCall) {
            var eff = longField(root, "effective_timeout_ms");
            var cap = longField(root, "policy_cap_ms");
            var limitStr = eff != null ? eff + "ms" : "120000ms";
            var capStr = cap != null ? cap + "ms" : "600000ms";
            var message = "SYNC_COMMAND_TIMEOUT (process_state=TERMINATED, effective_limit_ms=" + limitStr
                    + ", sync_max_ms=" + capStr + "): " + (resultText == null ? "" : resultText);
            return ToolCallResult.hardFailed(message)
                    .withDuration(durationMs)
                    .withStats("sandboxStatus", "timeout")
                    .withStats("errorCode", "SYNC_COMMAND_TIMEOUT")
                    .withStats("processState", "TERMINATED");
        }
        var message = "JOB_BUDGET_EXHAUSTED: async sandbox job reached its time budget and was stopped. "
                + (resultText == null ? "" : resultText);
        return ToolCallResult.failed(message)
                .withDuration(durationMs)
                .withStats("sandboxStatus", "timeout")
                .withStats("jobState", "BUDGET_EXHAUSTED")
                .withStats("errorCode", "JOB_BUDGET_EXHAUSTED")
                .withStats("resumable", Boolean.TRUE);
    }

    private static String cancelledMessage(String detail) {
        if (detail == null || detail.isBlank()) return "CANCELLED: task cancelled";
        return detail.startsWith("CANCELLED") ? detail : "CANCELLED: " + detail;
    }

    private static ToolCallResult pendingResult(JsonNode root, String runtimeTaskId, long durationMs,
                                                boolean namespacePendingTask, String preGeneratedJobId, Long requestedTimeoutMs) {
        var agentTaskId = resolveAgentTaskId(runtimeTaskId, namespacePendingTask, preGeneratedJobId);
        var message = namespacePendingTask
                ? buildSubmittedMessage(root, agentTaskId, requestedTimeoutMs)
                : buildPollPendingMessage(root, agentTaskId);
        var result = ToolCallResult.pending(agentTaskId, message)
                .withDuration(durationMs)
                .withStats("sandboxStatus", "pending")
                .withStats("taskId", agentTaskId);
        if (namespacePendingTask) {
            result.withStats("sandboxTask", "true").withStats("sandboxTaskId", runtimeTaskId);
        }
        return result;
    }

    private static String resolveAgentTaskId(String runtimeTaskId, boolean namespacePendingTask, String preGeneratedJobId) {
        if (!namespacePendingTask) return runtimeTaskId;
        if (runtimeTaskId != null && runtimeTaskId.startsWith("st-")) return runtimeTaskId;
        if (preGeneratedJobId != null) return preGeneratedJobId;
        return "st-" + UUID.randomUUID();
    }

    private static String buildSubmittedMessage(JsonNode root, String jobId, Long requestedTimeoutMs) {
        var eff = longField(root, "effective_timeout_ms");
        var cap = longField(root, "policy_cap_ms");
        var clamped = Boolean.TRUE.equals(boolField(root, "budget_clamped"));
        var logPath = textField(root, "log_path");
        var checkpointPath = textField(root, "checkpoint_path");
        var sb = new StringBuilder(1024)
                .append("Async sandbox job started:\n- job_id: ").append(jobId)
                .append("\n- status: RUNNING\n");
        appendBudgetLine(sb, eff, requestedTimeoutMs, cap);
        if (logPath != null) sb.append("- log_path: ").append(logPath).append('\n');
        appendCheckpointLines(sb, checkpointPath);
        sb.append("- notify: true\n");
        if (clamped && cap != null) {
            sb.append("\nWARNING [BUDGET_CLAMPED]: requested timeout ").append(requestedTimeoutMs)
                    .append("ms exceeded this sandbox's policy cap (").append(cap)
                    .append("ms). The job will receive SIGTERM with 30s grace at ").append(cap)
                    .append("ms to flush its checkpoint, and you must report progress and ask for user confirmation before resuming.\n");
        }
        sb.append("\nGuidance:\n"
                        + "- Do NOT use `sleep` in `run_bash_command` to poll this job.\n"
                        + "- If the job will take > 2-5 minutes, finish this turn and inform the user; you will be automatically notified when it completes (or hits budget limit).\n"
                        + "- For short bounded waits (max 300000ms), call `async_task_output(action=\"wait\", task_id=\"")
                .append(jobId)
                .append("\", timeout_ms=300000)`.\n- To inspect live progress immediately without sleeping, call `async_task_output(action=\"poll\", task_id=\"")
                .append(jobId).append("\")`.");
        return sb.toString();
    }

    private static void appendBudgetLine(StringBuilder sb, Long eff, Long requestedTimeoutMs, Long cap) {
        if (eff == null) return;
        sb.append("- effective_timeout_ms: ").append(eff);
        if (requestedTimeoutMs != null || cap != null) {
            sb.append(" [");
            if (requestedTimeoutMs != null) sb.append("requested: ").append(requestedTimeoutMs);
            if (requestedTimeoutMs != null && cap != null) sb.append(", ");
            if (cap != null) sb.append("policy_cap: ").append(cap);
            sb.append(']');
        }
        sb.append('\n');
    }

    private static void appendCheckpointLines(StringBuilder sb, String checkpointPath) {
        if (checkpointPath == null) return;
        var jobDir = checkpointPath.substring(0, Math.max(0, checkpointPath.lastIndexOf('/')));
        if (!jobDir.isBlank()) {
            sb.append("- progress_file: ").append(jobDir).append("/progress.json\n");
        }
        sb.append("- checkpoint_file: ").append(checkpointPath).append('\n');
    }

    private static String buildPollPendingMessage(JsonNode root, String jobId) {
        var sb = new StringBuilder(512);
        var jobState = normalizeJobState(textField(root, "job_state"));
        sb.append("Sandbox job ").append(jobId).append(" is ").append(jobState != null ? jobState : "RUNNING");
        var started = longField(root, "started_at_ms");
        if (started != null && started > 0) {
            long now = System.currentTimeMillis();
            var deadline = longField(root, "deadline_at_ms");
            sb.append(" (elapsed_ms=").append(Math.max(0L, now - started));
            if (deadline != null && deadline > 0) {
                sb.append(", remaining_budget_ms=").append(Math.max(0L, deadline - now));
            }
            sb.append(')');
        }
        var progressJson = serializeNode(root.get("progress"));
        if (progressJson != null) {
            sb.append("\nprogress: ").append(progressJson);
        }
        var logPath = textField(root, "log_path");
        if (logPath != null) {
            sb.append("\nlog_path: ").append(logPath);
            var logBytes = longField(root, "log_bytes");
            if (logBytes != null) sb.append(" (").append(logBytes).append(" bytes)");
        }
        var checkpointExists = boolField(root, "checkpoint_exists");
        if (checkpointExists != null) {
            sb.append("\ncheckpoint_exists: ").append(checkpointExists);
        }
        var tail = textField(root, "tail_excerpt");
        if (tail != null && !tail.isBlank()) {
            sb.append("\ntail_excerpt:\n").append(tail);
        }
        return sb.toString();
    }

    private static void attachJobStats(JsonNode root, ToolCallResult result, Long requestedTimeoutMs) {
        var jobState = normalizeJobState(textField(root, "job_state"));
        if (jobState != null) result.withStats("jobState", jobState);
        if (requestedTimeoutMs != null) result.withStats("requestedTimeoutMs", requestedTimeoutMs);
        putIfPresent(result, "effectiveTimeoutMs", longField(root, "effective_timeout_ms"));
        putIfPresent(result, "policyCapMs", longField(root, "policy_cap_ms"));
        putIfPresent(result, "budgetClamped", boolField(root, "budget_clamped"));
        putIfPresent(result, "deadlineAtMs", longField(root, "deadline_at_ms"));
        putIfPresent(result, "startedAtMs", longField(root, "started_at_ms"));
        putIfPresent(result, "logPath", textField(root, "log_path"));
        if (Boolean.TRUE.equals(boolField(root, "oom_killed"))) {
            result.withStats("oomKilled", Boolean.TRUE);
            result.withStats("errorCode", SandboxFailureCode.SUBPROCESS_OOM_KILLED);
        }
        putIfPresent(result, "logBytes", longField(root, "log_bytes"));
        putIfPresent(result, "lastOutputAtMs", longField(root, "last_output_at_ms"));
        putIfPresent(result, "tailExcerpt", textField(root, "tail_excerpt"));
        putIfPresent(result, "checkpointPath", textField(root, "checkpoint_path"));
        putIfPresent(result, "checkpointExists", boolField(root, "checkpoint_exists"));
        putIfPresent(result, "exitCode", intField(root, "exit_code"));
        putIfPresent(result, "gracefulExit", boolField(root, "graceful_exit"));
        var progressJson = serializeNode(root.get("progress"));
        if (progressJson != null) {
            var clipped = progressJson.length() > 4096 ? progressJson.substring(0, 4096) : progressJson;
            result.withStats("progressJson", clipped);
        }
    }

    private static String serializeNode(JsonNode node) {
        if (node == null || node.isNull()) return null;
        try {
            return JsonUtil.OBJECT_MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    private static void putIfPresent(ToolCallResult result, String key, Object value) {
        if (value != null) result.withStats(key, value);
    }

    private static String normalizeJobState(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim().toUpperCase(Locale.ROOT);
    }

    private static String textField(JsonNode root, String name) {
        var node = root.get(name);
        return node == null || node.isNull() ? null : node.asText();
    }

    private static Long longField(JsonNode root, String name) {
        var node = root.get(name);
        return node != null && node.isNumber() ? node.asLong() : null;
    }

    private static Integer intField(JsonNode root, String name) {
        var node = root.get(name);
        return node != null && node.isNumber() ? node.asInt() : null;
    }

    private static Boolean boolField(JsonNode root, String name) {
        var node = root.get(name);
        return node != null && node.isBoolean() ? node.asBoolean() : null;
    }

    private SandboxResponseParser() {
    }
}
