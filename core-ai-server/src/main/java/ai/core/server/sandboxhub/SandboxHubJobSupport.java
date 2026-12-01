package ai.core.server.sandboxhub;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.sandboxhub.SandboxHubLlmUsage;
import ai.core.api.server.session.CustomEvent;
import ai.core.server.asynctask.AsyncToolTaskService;
import ai.core.server.hub.HubCallAuditService;
import ai.core.session.InProcessAgentSession;
import ai.core.skill.SkillCapability;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Background-job verification (B-4), rollup recording, and skill-SDK event emission helpers
 * for {@link SandboxHubService}.
 *
 * @author stephen
 */
final class SandboxHubJobSupport {
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxHubJobSupport.class);

    static String verifyActiveJobId(boolean jobTraceRollupEnabled,
                                    AsyncToolTaskService asyncToolTaskService,
                                    SandboxHubService.SandboxHubSession session) {
        if (!jobTraceRollupEnabled || session == null || session.jobId() == null || session.jobId().isBlank()) {
            return null;
        }
        if (asyncToolTaskService == null || !asyncToolTaskService.isActiveSandboxJob(session.sessionId(), session.jobId())) {
            LOGGER.debug("ignoring unverified/inactive X-Core-AI-Job-Id={}, sessionId={}", session.jobId(), session.sessionId());
            return null;
        }
        return session.jobId();
    }

    static boolean isExemptFromAggregation(SandboxHubCatalog.Entry entry,
                                           Set<String> aggregateExemptKinds,
                                           Set<String> aggregateExemptTools) {
        if (entry == null) return false;
        var kind = entry.kind() == null ? "" : entry.kind().toLowerCase(Locale.ROOT);
        if (aggregateExemptKinds != null && aggregateExemptKinds.contains(kind)) return true;
        return aggregateExemptTools != null && aggregateExemptTools.contains(entry.name());
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    static void recordJobObservation(JobTelemetryRollup rollup, HubCallAuditService auditService,
                                     SandboxHubService.SandboxHubSession session, SandboxHubCatalog.Entry entry,
                                     String arguments, String jobId, long durationMs, int outputBytes,
                                     boolean isError, String errorMessage, SandboxHubLlmUsage usage,
                                     boolean aggregateAudit) {
        if (rollup == null) return;
        long inTokens = usage != null && usage.inputTokens != null ? usage.inputTokens : 0L;
        long outTokens = usage != null && usage.outputTokens != null ? usage.outputTokens : 0L;
        rollup.recordCall(new JobTelemetryRollup.CallObservation(
                jobId, session.sessionId(), session.userId(), session.sandboxId(),
                entry.name(), entry.kind(), entry.refId(), arguments,
                durationMs, outputBytes, isError, errorMessage, inTokens, outTokens, aggregateAudit
        ), auditService);
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    static void emitCall(SandboxHubService.SandboxHubSession session, InProcessAgentSession agentSession, Agent agent,
                         SandboxHubCatalog.Entry entry, String callId, String status, Long durationMs, String error) {
        try {
            if (agentSession == null) return;
            var contributors = contributors(agent.getExecutionContext(), entry);
            if (contributors.isEmpty()) return;
            var items = new ArrayList<Map<String, String>>();
            items.add(Map.of("label", "Capability", "value", entry.kind() + ": " + entry.path()));
            items.add(Map.of("label", "Status", "value", status));
            items.add(Map.of("label", "Skill", "value", String.join(", ", contributors)));
            if (durationMs != null) items.add(Map.of("label", "Duration", "value", durationMs + " ms"));
            if (error != null && !error.isBlank()) items.add(Map.of("label", "Error", "value", error));
            var card = JsonUtil.toJson(Map.of(
                    "schema_version", 1,
                    "title", "Skill SDK · " + entry.path(),
                    "blocks", List.of(Map.of("type", "key_values", "items", items))));
            Long reportedDuration = durationMs != null ? durationMs : 0L;
            var data = JsonUtil.toJson(Map.of(
                    "call_id", callId,
                    "capability", entry.refId(),
                    "kind", entry.kind(),
                    "status", status,
                    "contributors", contributors,
                    "duration_ms", reportedDuration));
            agentSession.dispatchEvent(CustomEvent.of(session.sessionId(), "skill_sdk_call", data, card, callId));
        } catch (RuntimeException e) {
            LOGGER.warn("failed to emit skill sdk call event, session={}, call={}", session.sessionId(), callId, e);
        }
    }

    private static List<String> contributors(ExecutionContext context, SandboxHubCatalog.Entry entry) {
        var result = new ArrayList<String>();
        for (SkillCapability capability : context.getSkillCapabilities()) {
            if (capability == null || !entry.refId().equals(capability.refId())) continue;
            if (!result.contains(capability.qualifiedName())) result.add(capability.qualifiedName());
        }
        return result;
    }

    private SandboxHubJobSupport() {
    }
}
