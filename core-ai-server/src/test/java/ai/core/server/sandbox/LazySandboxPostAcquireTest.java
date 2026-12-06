package ai.core.server.sandbox;

import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.SandboxEventType;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxStatus;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import ai.core.tool.ToolCallResult;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.time.ZonedDateTime;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LazySandboxPostAcquireTest {
    @Test
    @SuppressFBWarnings("NAB_NEEDLESS_BOOLEAN_CONSTANT_CONVERSION")
    void passesRestoredOutcomeToHookBeforeReadyEvent() {
        var manager = mock(SandboxManager.class);
        var sandbox = readySandbox();
        when(manager.acquire(any(), any(), any())).thenReturn(sandbox);
        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.enabled()).thenReturn(true);
        var createdAt = ZonedDateTime.now().minusMinutes(1);
        when(snapshotService.restoreLatestWithMetadata("session-1", "user-1", "10.0.0.1", 8080))
                .thenReturn(new SandboxSnapshotService.RestoreResult(
                        SandboxSnapshotService.RestoreOutcome.RESTORED, createdAt));
        var outcome = new AtomicReference<SandboxSnapshotService.RestoreResult>();
        var steps = new ArrayList<String>();
        var lazy = new LazySandbox(new SandboxConfig(), manager,
                event -> {
                    if (event.type == SandboxEventType.READY) steps.add("ready");
                },
                new LazySandbox.SessionIdentity("session-1", "user-1"),
                value -> {
                    outcome.set(value);
                    steps.add("hook");
                }, snapshotService);

        lazy.ensureReady();

        assertEquals(SandboxSnapshotService.RestoreOutcome.RESTORED, outcome.get().outcome());
        assertEquals(createdAt, outcome.get().snapshotCreatedAt());
        assertEquals(java.util.List.of("hook", "ready"), steps);
    }

    @Test
    void disabledSnapshotPassesNoneOutcome() {
        var manager = mock(SandboxManager.class);
        var sandbox = readySandbox();
        when(manager.acquire(any(), any(), any())).thenReturn(sandbox);
        var outcome = new AtomicReference<SandboxSnapshotService.RestoreResult>();
        var lazy = new LazySandbox(new SandboxConfig(), manager, null,
                new LazySandbox.SessionIdentity("session-1", "user-1"), outcome::set, null);

        lazy.ensureReady();

        assertEquals(SandboxSnapshotService.RestoreOutcome.NONE, outcome.get().outcome());
    }

    @Test
    void replacesExternallyExpiredReadyDelegateBeforeFirstExecution() {
        var manager = mock(SandboxManager.class);
        var expired = readySandbox("expired");
        var replacement = readySandbox("replacement");
        when(manager.acquire(any(), any(), any())).thenReturn(replacement);
        when(manager.getStatus(expired)).thenReturn(SandboxStatus.TERMINATED);
        var lazy = attachedLazySandbox(expired, manager);

        lazy.execute("read_file", "{\"file_path\":\"/tmp/report.txt\"}", mock(ExecutionContext.class));

        verify(expired, never()).execute(any(), any(), any());
        verify(manager).release(expired);
        verify(replacement).execute(any(), any(), any());
    }

    @Test
    void retainsLocallyReadyDelegateWhenProviderValidationFails() {
        var manager = mock(SandboxManager.class);
        var current = readySandbox("current");
        when(manager.getStatus(current)).thenThrow(new IllegalStateException("control plane unavailable"));
        var lazy = attachedLazySandbox(current, manager);

        lazy.execute("read_file", "{\"file_path\":\"/tmp/report.txt\"}", mock(ExecutionContext.class));

        verify(current).execute(any(), any(), any());
        verify(manager, never()).release(any());
        verify(manager, never()).acquire(any(), any(), any());
    }

    @Test
    void validatesProviderOnlyOnceDuringBurstOfOperations() {
        var manager = mock(SandboxManager.class);
        var current = readySandbox("current");
        when(manager.getStatus(current)).thenReturn(SandboxStatus.READY);
        var lazy = attachedLazySandbox(current, manager);

        lazy.execute("read_file", "{\"file_path\":\"/tmp/report.txt\"}", mock(ExecutionContext.class));
        lazy.execute("read_file", "{\"file_path\":\"/tmp/report.txt\"}", mock(ExecutionContext.class));

        verify(manager, times(1)).getStatus(current);
        verify(current, times(2)).execute(any(), any(), any());
    }

    @Test
    @SuppressFBWarnings("NAB_NEEDLESS_BOOLEAN_CONSTANT_CONVERSION")
    void attachesOneShotAgentNoticeWhenSandboxIsReplacedAndRolledBackToSnapshot() {
        var manager = mock(SandboxManager.class);
        var expired = readySandbox("sandbox-old");
        var replacement = readySandbox("sandbox-new");
        when(manager.acquire(any(), any(), any())).thenReturn(replacement);
        when(manager.getStatus(expired)).thenReturn(SandboxStatus.TERMINATED);
        when(replacement.execute(any(), any(), any()))
                .thenReturn(ToolCallResult.failed("error reading file: no such file"))
                .thenReturn(ToolCallResult.completed("second-call"));

        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.enabled()).thenReturn(true);
        var snapshotTime = ZonedDateTime.parse("2026-12-03T10:00:00Z");
        when(snapshotService.restoreLatestWithMetadata("session-1", "user-1", "10.0.0.1", 8080))
                .thenReturn(new SandboxSnapshotService.RestoreResult(
                        SandboxSnapshotService.RestoreOutcome.RESTORED, snapshotTime));

        var lazy = new LazySandbox(expired, new SandboxConfig(), manager,
                new LazySandbox.SandboxContext(null,
                        new LazySandbox.SessionIdentity("session-1", "user-1"), null, snapshotService, 1L));

        var first = lazy.execute("read_file", "{\"file_path\":\"/tmp/missing.html\"}", mock(ExecutionContext.class));
        var second = lazy.execute("read_file", "{\"file_path\":\"/tmp/other.html\"}", mock(ExecutionContext.class));

        assertTrue(first.isFailed());
        assertTrue(first.getResult().contains("[Sandbox Notice]"));
        assertTrue(first.getResult().contains("sandbox-old"));
        assertTrue(first.getResult().contains("sandbox-new"));
        assertTrue(first.getResult().contains("2026-12-03T10:00Z"));
        assertEquals("second-call", second.getResult());
        assertFalse(second.getResult().contains("[Sandbox Notice]"));
    }

    @Test
    @SuppressFBWarnings("NAB_NEEDLESS_BOOLEAN_CONSTANT_CONVERSION")
    void attachesOneShotNoticeWhenInitialSnapshotRestoreDegrades() {
        var manager = mock(SandboxManager.class);
        var sandbox = readySandbox("sandbox-1");
        when(manager.acquire(any(), any(), any())).thenReturn(sandbox);
        when(sandbox.execute(any(), any(), any()))
                .thenReturn(ToolCallResult.completed("No files found"))
                .thenReturn(ToolCallResult.completed("ok"));
        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.enabled()).thenReturn(true);
        when(snapshotService.restoreLatestWithMetadata("session-1", "user-1", "10.0.0.1", 8080))
                .thenReturn(new SandboxSnapshotService.RestoreResult(
                        SandboxSnapshotService.RestoreOutcome.DEGRADED, null));

        var lazy = new LazySandbox(new SandboxConfig(), manager, null,
                new LazySandbox.SessionIdentity("session-1", "user-1"), null, snapshotService);

        var first = lazy.execute("glob_file", "{\"pattern\":\"*\"}", mock(ExecutionContext.class));
        var second = lazy.execute("glob_file", "{\"pattern\":\"*\"}", mock(ExecutionContext.class));

        assertTrue(first.getResult().contains("[Sandbox Notice]"));
        assertTrue(first.getResult().contains("could not be restored"));
        assertEquals("ok", second.getResult());
    }

    @Test
    @SuppressFBWarnings("NAB_NEEDLESS_BOOLEAN_CONSTANT_CONVERSION")
    void doesNotAlterToolResultOnNormalInitialAcquire() {
        var manager = mock(SandboxManager.class);
        var sandbox = readySandbox("sandbox-1");
        when(manager.acquire(any(), any(), any())).thenReturn(sandbox);
        when(sandbox.execute(any(), any(), any())).thenReturn(ToolCallResult.completed("clean-result"));
        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.enabled()).thenReturn(true);
        when(snapshotService.restoreLatestWithMetadata("session-1", "user-1", "10.0.0.1", 8080))
                .thenReturn(new SandboxSnapshotService.RestoreResult(
                        SandboxSnapshotService.RestoreOutcome.RESTORED, ZonedDateTime.now()));

        var lazy = new LazySandbox(new SandboxConfig(), manager, null,
                new LazySandbox.SessionIdentity("session-1", "user-1"), null, snapshotService);

        var res = lazy.execute("glob_file", "{\"pattern\":\"*\"}", mock(ExecutionContext.class));

        assertEquals("clean-result", res.getResult());
    }

    private LazySandbox attachedLazySandbox(Sandbox sandbox, SandboxManager manager) {
        return new LazySandbox(sandbox, new SandboxConfig(), manager,
                new LazySandbox.SandboxContext(null,
                        new LazySandbox.SessionIdentity("session-1", "user-1"), null, null, 0L));
    }

    private Sandbox readySandbox() {
        return readySandbox("sandbox-1");
    }

    private Sandbox readySandbox(String id) {
        var sandbox = mock(Sandbox.class);
        when(sandbox.getId()).thenReturn(id);
        when(sandbox.getStatus()).thenReturn(SandboxStatus.READY);
        when(sandbox.ip()).thenReturn("10.0.0.1");
        when(sandbox.port()).thenReturn(8080);
        return sandbox;
    }
}
