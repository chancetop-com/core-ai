package ai.core.server.workflow;

import ai.core.server.agent.AgentDefinitionStore;

import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentSnapshotSource;
import ai.core.server.domain.ToolSourceType;
import ai.core.server.domain.WorkflowPublishedVersion;
import core.framework.inject.Inject;
import core.framework.json.JSON;

import java.util.ArrayList;
import java.util.List;

/**
 * Rejects owner-bound executable resources before a Workflow Version becomes public.
 *
 * @author Xander
 */
public class WorkflowPrivateAgentSafetyValidator {
    @Inject
    AgentDefinitionStore agentDefinitionStore;

    public List<String> validate(WorkflowPublishedVersion version) {
        if (version.agentSnapshotSources == null) {
            return validateLegacySnapshots(version);
        }
        var errors = new ArrayList<String>();
        if (version.agentSnapshots != null) {
            for (String nodeId : version.agentSnapshots.keySet()) {
                if (!version.agentSnapshotSources.containsKey(nodeId)) {
                    errors.add("node " + nodeId + " is missing agent snapshot source metadata");
                }
            }
        }
        for (var entry : version.agentSnapshotSources.entrySet()) {
            validateSnapshot(version, entry.getKey(), entry.getValue(), errors);
        }
        return errors;
    }

    public void requireSafe(WorkflowPublishedVersion version) {
        List<String> errors = validate(version);
        if (!errors.isEmpty()) throw new WorkflowValidationException(errors);
    }

    private List<String> validateLegacySnapshots(WorkflowPublishedVersion version) {
        if (version.agentSnapshots == null || version.agentSnapshots.isEmpty()) return List.of();
        var errors = new ArrayList<String>();
        for (var entry : version.agentSnapshots.entrySet()) {
            if (isMissingJsonValue(entry.getValue())) {
                errors.add("node " + entry.getKey() + " has a malformed agent snapshot");
            } else {
                validatePublishedSnapshot(entry.getKey(), entry.getValue(), errors);
            }
        }
        return errors;
    }

    private boolean isMissingJsonValue(String json) {
        return json == null || json.isBlank() || "null".equals(json.trim());
    }

    private void validateSnapshot(WorkflowPublishedVersion version, String nodeId, String sourceJson,
                                  List<String> errors) {
        if (isMissingJsonValue(sourceJson)) {
            errors.add("node " + nodeId + " has malformed agent snapshot source metadata");
            return;
        }
        AgentSnapshotSource source;
        try {
            source = JSON.fromJSON(AgentSnapshotSource.class, sourceJson);
        } catch (RuntimeException e) {
            errors.add("node " + nodeId + " has malformed agent snapshot source metadata");
            return;
        }
        if (source == null || !"OWNED_EDITABLE".equals(source.sourceKind) && !"PUBLISHED".equals(source.sourceKind)) {
            errors.add("node " + nodeId + " has malformed agent snapshot source metadata");
            return;
        }
        if (version.agentSnapshots == null || !version.agentSnapshots.containsKey(nodeId)) {
            errors.add("node " + nodeId + " is missing an agent snapshot");
            return;
        }
        String snapshotJson = version.agentSnapshots.get(nodeId);
        if ("PUBLISHED".equals(source.sourceKind)) {
            if (isMissingJsonValue(snapshotJson)) {
                errors.add("node " + nodeId + " has a malformed agent snapshot");
                return;
            }
            validatePublishedSnapshot(nodeId, snapshotJson, errors);
            return;
        }
        if (isMissingJsonValue(snapshotJson)) {
            errors.add("node " + nodeId + " has a malformed private agent snapshot");
            return;
        }
        AgentPublishedConfig config;
        try {
            config = JSON.fromJSON(AgentPublishedConfig.class, snapshotJson);
        } catch (RuntimeException e) {
            errors.add("node " + nodeId + " has a malformed private agent snapshot");
            return;
        }
        if (config == null) {
            errors.add("node " + nodeId + " has a malformed private agent snapshot");
            return;
        }
        validateConfig(nodeId, config, errors);
    }

    private void validateConfig(String nodeId, AgentPublishedConfig config, List<String> errors) {
        if (config.systemPromptId != null && !config.systemPromptId.isBlank()) {
            errors.add("node " + nodeId + " private agent snapshot contains a system prompt reference");
        }
        if (config.skillIds != null && !config.skillIds.isEmpty()) {
            errors.add("node " + nodeId + " private agent snapshot contains skills");
        }
        if (config.datasetConfig != null && !config.datasetConfig.isEmpty()) {
            errors.add("node " + nodeId + " private agent snapshot contains dataset access");
        }
        if (config.knowledgeConfig != null && !config.knowledgeConfig.isEmpty()) {
            errors.add("node " + nodeId + " agent snapshot mounts knowledge spaces, which are not supported in workflows");
        }
        if (Boolean.TRUE.equals(config.enableMemory)) {
            errors.add("node " + nodeId + " private agent snapshot enables memory");
        }
        if (hasUnavailableSubAgent(config)) {
            errors.add("node " + nodeId + " private agent snapshot requires unavailable sub-agents");
        }
        if (config.tools != null && config.tools.stream().anyMatch(AgentDependencyAccessPolicy::isLlmCallRef)) {
            errors.add("node " + nodeId + " agent snapshot contains an unsupported LLM call tool dependency");
        } else if (config.tools != null && config.tools.stream().anyMatch(tool -> tool == null
                   || tool.type != ToolSourceType.BUILTIN && tool.type != ToolSourceType.API)) {
            errors.add("node " + nodeId + " private agent snapshot contains a disallowed tool type");
        }
        if (config.sandboxConfig != null
            && config.sandboxConfig.environmentVariables != null
            && !config.sandboxConfig.environmentVariables.isEmpty()) {
            errors.add("node " + nodeId + " private agent snapshot contains sandbox environment variables");
        }
        if (config.sandboxConfig != null
            && config.sandboxConfig.gitRepoUrl != null
            && !config.sandboxConfig.gitRepoUrl.isBlank()) {
            errors.add("node " + nodeId + " private agent snapshot contains a sandbox git repository");
        }
    }

    private boolean hasUnavailableSubAgent(AgentPublishedConfig config) {
        if (config.subAgentIds == null || config.subAgentIds.isEmpty()) {
            return false;
        }
        for (String subAgentId : config.subAgentIds) {
            if (subAgentId == null || subAgentId.isBlank() || agentDefinitionStore == null) {
                return true;
            }
            try {
                AgentDefinition subAgent = agentDefinitionStore.get(subAgentId).orElse(null);
                if (!WorkflowAgentAccessPolicy.hasUsablePublishedSubAgent(subAgent)) {
                    return true;
                }
            } catch (RuntimeException e) {
                return true;
            }
        }
        return false;
    }

    private void validatePublishedSnapshot(String nodeId, String snapshotJson, List<String> errors) {
        AgentPublishedConfig config;
        try {
            config = JSON.fromJSON(AgentPublishedConfig.class, snapshotJson);
        } catch (RuntimeException e) {
            errors.add("node " + nodeId + " has a malformed agent snapshot");
            return;
        }
        if (config == null) {
            errors.add("node " + nodeId + " has a malformed agent snapshot");
        } else if (!AgentDependencyAccessPolicy.hasValidatedPublishedSkills(config)) {
            errors.add("node " + nodeId + " agent snapshot contains unvalidated skills");
        } else if (config.systemPromptId != null && !config.systemPromptId.isBlank()) {
            errors.add("node " + nodeId + " agent snapshot contains a mutable system prompt reference");
        } else if (hasUnavailableSubAgent(config)) {
            errors.add("node " + nodeId + " private agent snapshot requires unavailable sub-agents");
        } else if (config.knowledgeConfig != null && !config.knowledgeConfig.isEmpty()) {
            errors.add("node " + nodeId + " agent snapshot mounts knowledge spaces, which are not supported in workflows");
        } else if (config.tools != null
                   && config.tools.stream().anyMatch(AgentDependencyAccessPolicy::isLlmCallRef)) {
            errors.add("node " + nodeId
                + " agent snapshot contains an unsupported LLM call tool dependency");
        }
    }
}
