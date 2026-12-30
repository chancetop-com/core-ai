package ai.core.server.workflow;

import ai.core.server.run.AgentRunStore;

import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.ArtifactRef;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.domain.WorkflowPublishedVersion;
import ai.core.server.domain.WorkflowRun;
import ai.core.server.file.FileService;
import ai.core.server.run.AgentRunner;
import ai.core.server.run.WorkflowRunContext;
import ai.core.server.run.WorkflowTraceContext;
import ai.core.server.sandbox.StagedFile;
import ai.core.workflow.engine.WorkflowNode;
import core.framework.inject.Inject;
import core.framework.json.JSON;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Production {@link AgentRunGateway}: an AGENT/LLM node runs as a DECOUPLED child AgentRun. It builds a
 * snapshot-only transient AgentDefinition from the published version's embedded AgentPublishedConfig (never the
 * agent's current draft — that is the anti-drift guarantee), hands it to the existing AgentRunner, then polls
 * agent_runs for the terminal status. The child run owns its own sandbox, tools, transcript and token usage.
 *
 * @author Xander
 */
public class StoreAgentRunGateway implements AgentRunGateway {
    private static final Set<RunStatus> TERMINAL = Set.of(RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.TIMEOUT,
            RunStatus.CANCELLED, RunStatus.SKIPPED, RunStatus.REJECTED);
    private static final long POLL_INTERVAL_MS = 500;
    private static final long MAX_WAIT_MS = 2 * 60 * 60 * 1000L;   // hard backstop; the child run has its own timeout
    // A non-terminal child older than this is a ghost row (AgentRunner has no reaper that flips a stale run terminal),
    // so we stop holding a node-pool thread for it. Mirrors AgentRunner.STALE_RUN_THRESHOLD_SECONDS.
    private static final long STALE_SECONDS = 1800;

    // Snapshot-only definition: AgentRunner reads everything from publishedConfig; sandbox_config is lifted to the
    // top-level field that SandboxService.getEffectiveConfig reads, so the run honors the snapshot's sandbox too.
    static AgentDefinition transientDefinition(WorkflowNode node, String userId, AgentPublishedConfig snapshot) {
        var definition = new AgentDefinition();
        definition.id = String.valueOf(node.config().get("agent_id"));
        definition.name = configString(node, "agent_name");
        definition.userId = userId;
        definition.type = "LLM".equals(node.type()) ? DefinitionType.LLM_CALL : DefinitionType.AGENT;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = snapshot;
        definition.sandboxConfig = snapshot.sandboxConfig;
        return definition;
    }

    private static String configString(WorkflowNode node, String key) {
        Object value = node.config().get(key);
        return value != null && !String.valueOf(value).isBlank() ? String.valueOf(value) : null;
    }

    private static void sleep() {
        try {
            Thread.sleep(POLL_INTERVAL_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while awaiting child agent run", e);
        }
    }

    private final WorkflowPrivateAgentSafetyValidator privateAgentSafetyValidator;

    @Inject
    AgentRunner agentRunner;

    @Inject
    AgentRunStore agentRunStore;

    @Inject
    WorkflowVersionStore versionStore;

    @Inject
    FileService fileService;
    @Inject
    PublicUrlConfiguration publicUrlConfiguration;
    @Inject
    ApiUserQuotaService apiUserQuotaService;

    public StoreAgentRunGateway(WorkflowPrivateAgentSafetyValidator privateAgentSafetyValidator) {
        this.privateAgentSafetyValidator = Objects.requireNonNull(privateAgentSafetyValidator);
    }

    @Override
    public StartedAgentRun startChildRun(WorkflowRun run, WorkflowNode node, String input, List<StagedFile> stagedFiles) {
        AgentPublishedConfig snapshot = loadSnapshot(run.versionId, node.id(), !Boolean.TRUE.equals(run.preview));
        AgentDefinition definition = transientDefinition(node, run.userId, snapshot);
        apiUserQuotaService.checkCostQuota(run.userId);
        var traceContext = new WorkflowTraceContext(run.workflowId, run.id, node.id(), node.type());
        String runId = agentRunner.run(definition, input, TriggerType.WORKFLOW, null, null, new WorkflowRunContext(traceContext, stagedFiles));
        return new StartedAgentRun(runId, snapshot.model, snapshot.multiModalModel);
    }

    @Override
    public AgentRunResult awaitResult(String childRunId) {
        long deadline = System.currentTimeMillis() + MAX_WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            AgentRun child = agentRunStore.get(childRunId).orElse(null);
            if (child != null) {
                if (child.status == RunStatus.WAITING_APPROVAL) {
                    return AgentRunResult.waitingApproval(child.traceId, child.tokenUsage);
                }
                if (TERMINAL.contains(child.status)) {
                    return child.status == RunStatus.COMPLETED
                        ? AgentRunResult.completed(child.output, artifactRefs(child), child.traceId, child.status, child.tokenUsage)
                        : AgentRunResult.failed(child.error != null ? child.error : "child run " + child.status,
                            child.errorStack, child.traceId, child.status, child.tokenUsage);
                }
                if (child.startedAt != null && child.startedAt.isBefore(ZonedDateTime.now().minusSeconds(STALE_SECONDS))) {
                    return AgentRunResult.failed(
                        "child agent run " + childRunId + " is stalled (no terminal status after " + STALE_SECONDS + "s)",
                        child.traceId, child.status, child.tokenUsage);
                }
            }
            sleep();
        }
        return AgentRunResult.failed("child agent run did not finish within the wait window");
    }

    @Override
    public void cancel(String childRunId) {
        agentRunner.cancel(childRunId);
    }

    // Lift the child run's submitted artifacts to downstream references (file_id + absolute url + metadata,
    // never bytes), reusing the platform's single download-URL source of truth.
    List<ArtifactRef> artifactRefs(AgentRun child) {
        if (child.artifacts == null || child.artifacts.isEmpty()) {
            return List.of();
        }
        var refs = new ArrayList<ArtifactRef>(child.artifacts.size());
        for (AgentRunArtifact artifact : child.artifacts) {
            var shared = fileService.share(artifact.fileId, child.userId);
            refs.add(ArtifactRef.of(artifact, publicUrlConfiguration.sharedArtifactDownloadUrl(shared.shareToken)));
        }
        return refs;
    }

    private AgentPublishedConfig loadSnapshot(String versionId, String nodeId, boolean requirePublicSafety) {
        WorkflowPublishedVersion version = versionStore.get(versionId)
            .orElseThrow(() -> new IllegalStateException("published workflow version not found: " + versionId));
        if (requirePublicSafety) privateAgentSafetyValidator.requireSafe(version);
        String snapshotJson = version.agentSnapshots != null ? version.agentSnapshots.get(nodeId) : null;
        if (snapshotJson == null) {
            throw new IllegalStateException("no embedded agent snapshot for node " + nodeId);
        }
        AgentPublishedConfig snapshot = JSON.fromJSON(AgentPublishedConfig.class, snapshotJson);
        if (!AgentDependencyAccessPolicy.hasValidatedPublishedSkills(snapshot)) {
            throw new IllegalStateException("agent snapshot contains unvalidated skills");
        }
        return snapshot;
    }
}



