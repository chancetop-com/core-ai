package ai.core.server.artifact;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.project.ProjectArtifactBinder;
import ai.core.server.project.ProjectAttributionStore;
import ai.core.server.run.AgentRunStore;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class AgentRunArtifactSinkTest {
    @Test
    void appendUsesAtomicStoreAppendInsteadOfWholeRowReplace() {
        var store = mock(AgentRunStore.class);
        var binder = mock(ProjectArtifactBinder.class);
        var artifact = artifact("file-1");
        var run = new AgentRun();
        run.id = "run-1";
        run.agentId = "agent-1";
        when(store.appendArtifact("run-1", artifact)).thenReturn(Boolean.TRUE);
        when(store.get("run-1")).thenReturn(Optional.of(run));
        var sink = new AgentRunArtifactSink("run-1", store, binder);

        sink.append(artifact);

        verify(store).appendArtifact("run-1", artifact);
        verify(store, never()).replace(any());
        verify(binder).onArtifact(ProjectAttributionStore.TARGET_RUN, "run-1", "file-1", "agent-1", artifact.createdAt);
    }

    @Test
    void appendThrowsNotFoundWhenRunDoesNotExist() {
        var store = mock(AgentRunStore.class);
        var artifact = artifact("file-1");
        when(store.appendArtifact("missing", artifact)).thenReturn(Boolean.FALSE);
        var sink = new AgentRunArtifactSink("missing", store);

        assertThrows(NotFoundException.class, () -> sink.append(artifact));
        verify(store, never()).replace(any());
    }

    private AgentRunArtifact artifact(String fileId) {
        var artifact = new AgentRunArtifact();
        artifact.fileId = fileId;
        artifact.fileName = "report.pdf";
        artifact.createdAt = ZonedDateTime.now();
        return artifact;
    }
}
