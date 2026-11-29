package ai.core.server.comparison;

import ai.core.api.server.agent.SandboxConfigView;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Keeps the comparison config converter aligned with the agent one on workspace init fields.
 *
 * @author stephen
 */
class ComparisonViewsSandboxConfigTest {
    private static final String IMAGE = "chancetop/core-ai-sandbox-dev:1.0.61-dev.1";
    private static final String BOOTSTRAP_SCRIPT = "#!/usr/bin/env bash\nmkdir -p /workspace/repo\n";
    private static final String START_SCRIPT = "#!/usr/bin/env bash\ndf -h /workspace\n";

    @Test
    void sandboxConfigViewRoundTripsWorkspaceInitFields() {
        var source = new SandboxConfigView();
        source.enabled = Boolean.TRUE;
        source.image = IMAGE;
        source.workspaceEnabled = Boolean.TRUE;
        source.workspaceSizeGb = 64;
        source.workspaceProfile = "workspace-build";
        source.workspaceBootstrapScript = BOOTSTRAP_SCRIPT;
        source.workspaceStartScript = START_SCRIPT;
        source.workspaceIdleSleepMinutes = 30;

        var entity = ComparisonViews.fromSandboxConfigView(source);
        assertEquals(IMAGE, entity.image);
        assertEquals(Boolean.TRUE, entity.workspaceEnabled);
        assertEquals(64, entity.workspaceSizeGb);
        assertEquals("workspace-build", entity.workspaceProfile);
        assertEquals(BOOTSTRAP_SCRIPT, entity.workspaceBootstrapScript);
        assertEquals(START_SCRIPT, entity.workspaceStartScript);
        assertEquals(30, entity.workspaceIdleSleepMinutes);

        var view = ComparisonViews.toSandboxConfigView(entity);
        assertEquals(IMAGE, view.image);
        assertEquals(Boolean.TRUE, view.workspaceEnabled);
        assertEquals(64, view.workspaceSizeGb);
        assertEquals("workspace-build", view.workspaceProfile);
        assertEquals(BOOTSTRAP_SCRIPT, view.workspaceBootstrapScript);
        assertEquals(START_SCRIPT, view.workspaceStartScript);
        assertEquals(30, view.workspaceIdleSleepMinutes);
    }

    @Test
    void absentInitFieldsStayNull() {
        var entity = ComparisonViews.fromSandboxConfigView(new SandboxConfigView());
        assertNull(entity.workspaceBootstrapScript);
        assertNull(entity.workspaceStartScript);
        assertNull(entity.workspaceIdleSleepMinutes);

        var view = ComparisonViews.toSandboxConfigView(entity);
        assertNull(view.workspaceBootstrapScript);
        assertNull(view.workspaceStartScript);
        assertNull(view.workspaceIdleSleepMinutes);
    }
}
