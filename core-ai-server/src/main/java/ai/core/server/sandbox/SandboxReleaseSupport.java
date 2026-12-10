package ai.core.server.sandbox;

import ai.core.sandbox.Sandbox;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/**
 * The paths that take a sandbox away: capture a dirty sandbox's /workspace before it goes, and shut the
 * service down. Kept out of {@link SandboxService} because every release path shares the same rules and
 * the service itself is at its size budget.
 *
 * @author stephen
 */
final class SandboxReleaseSupport {
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxReleaseSupport.class);

    /**
     * Best-effort snapshot capture before a session's sandbox is released. Used by the idle-session
     * close path, the sandbox TTL cleanup path and quota eviction; the first two release regardless of
     * the result, eviction keeps the sandbox when this returns false.
     */
    static boolean capture(SandboxService service, String sessionId, String sandboxId) {
        var snapshotService = service.snapshotService;
        if (snapshotService == null || !snapshotService.enabled()) return true;
        try {
            var sandbox = service.sessionSandboxes.get(sessionId);
            if (!(sandbox instanceof LazySandbox lazy)) return true;
            if (sandboxId != null && !sandboxId.equals(lazy.getId())) return true;
            if (!lazy.snapshotDirty()) return true;
            var ip = lazy.ip();
            var port = lazy.port();
            if (ip == null || port == 0) return true; // sandbox never materialized
            if (!lazy.isDelegateTracked()) {
                LOGGER.info("skip snapshot capture, sandbox already released by ttl cleanup: sessionId={}", sessionId);
                return true;
            }
            var target = new SandboxSnapshotService.CaptureTarget(lazy.getId(), ip, port, lazy.image());
            return snapshotService.captureBeforeRelease(sessionId, lazy.userId(), lazy.snapshotEpochForCapture(), target);
        } catch (Exception e) {
            LOGGER.warn("sandbox snapshot capture failed, releasing anyway: sessionId={}", sessionId, e);
            return false;
        }
    }

    static void close(SandboxService service, Sandbox sandbox) {
        try {
            if (sandbox instanceof WorkspaceSandbox || sandbox instanceof LazySandbox) {
                // releasing a workspace handle only detaches the session; the runtime and volume stay
                sandbox.close();
            } else {
                service.sandboxManager().release(sandbox);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("failed to release replaced sandbox: id={}", sandbox.getId(), e);
        }
    }

    static void shutdown(SandboxService service) {
        if (!service.enabled) return;
        LOGGER.info("shutting down sandbox service");

        var preserveRemote = service.provider() != null && service.provider().preservesAcrossServerRestart();
        for (var entry : service.sessionSandboxes.entrySet()) {
            if (service.persistentSessionIds.contains(entry.getKey())) continue;
            try {
                var sandbox = entry.getValue();
                if (preserveRemote && sandbox instanceof LazySandbox lazy) {
                    lazy.detach();
                } else {
                    sandbox.close();
                }
            } catch (Exception e) {
                LOGGER.warn("failed to close sandbox for session: {}", entry.getKey(), e);
            }
        }
        service.sessionSandboxes.clear();
        service.persistentSessionIds.clear();
        service.sandboxFileService.clearAll();
        service.sessionMcpProcesses.closeAll();
        service.discoverySandbox.close();
        service.cleanupScheduler.shutdown();
        try {
            if (!service.cleanupScheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                service.cleanupScheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            service.cleanupScheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }

        LOGGER.info("sandbox service shutdown complete");
    }

    private SandboxReleaseSupport() {
    }
}
