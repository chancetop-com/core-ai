package ai.core.server.artifact;

import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.project.ProjectArtifactBinder;
import ai.core.server.project.ProjectAttributionStore;
import ai.core.server.run.AgentRunStore;
import core.framework.web.exception.NotFoundException;

/**
 * @author xander
 */
public final class AgentRunArtifactSink implements ArtifactSink {
    private final String runId;
    private final AgentRunStore agentRunStore;
    private final ProjectArtifactBinder binder;

    public AgentRunArtifactSink(String runId, AgentRunStore agentRunStore) {
        this(runId, agentRunStore, null);
    }

    public AgentRunArtifactSink(String runId, AgentRunStore agentRunStore, ProjectArtifactBinder binder) {
        this.runId = runId;
        this.agentRunStore = agentRunStore;
        this.binder = binder;
    }

    @Override
    public void append(AgentRunArtifact artifact) {
        if (!agentRunStore.appendArtifact(runId, artifact)) {
            throw new NotFoundException("run not found, id=" + runId);
        }
        if (binder != null) {
            var agentId = agentRunStore.get(runId).map(run -> run.agentId).orElse(null);
            binder.onArtifact(ProjectAttributionStore.TARGET_RUN, runId, artifact.fileId, agentId, artifact.createdAt);
        }
    }
}



