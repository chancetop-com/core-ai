package ai.core.server.messaging;

import ai.core.server.domain.ToolRef;

import java.util.List;

/**
 * Internal command payload DTOs for {@link InProcessCommandHandler}.
 *
 * @author Stephen
 */
final class SessionCommandPayloads {
    private SessionCommandPayloads() {
    }

    @SuppressWarnings("unused")
    record LoadToolsPayload(List<ToolRef> tools) {
    }

    @SuppressWarnings("unused")
    record LoadSkillsPayload(List<String> skillIds) {
    }

    @SuppressWarnings("unused")
    record UnloadSkillsPayload(List<String> skillIds) {
    }

    @SuppressWarnings("unused")
    record LoadSubAgentsPayload(List<String> agentIds) {
    }
}
