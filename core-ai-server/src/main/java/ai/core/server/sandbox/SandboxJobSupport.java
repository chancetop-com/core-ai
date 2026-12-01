package ai.core.server.sandbox;

import ai.core.sandbox.Sandbox;

/**
 * Long-running sandbox job keepalive, restart-only reattach (B-2), and checkpoint archival (C1-A)
 * helpers extracted from {@link SandboxService}.
 *
 * @author stephen
 */
final class SandboxJobSupport {
    static void renewSandbox(SandboxService service, String sessionId) {
        if (!service.enabled) return;
        var sandbox = service.sessionSandboxes.get(sessionId);
        if (sandbox == null) return;
        var id = sandbox.getId();
        if ("pending".equals(id)) return;
        if (!(sandbox instanceof WorkspaceSandbox)) {
            service.sandboxManager.renew(id);
        }
        var hubBinding = service.hubBinding();
        if (hubBinding != null) {
            hubBinding.rebindIfNeeded(sandbox, sessionId);
            hubBinding.heal(sandbox, sessionId);
        }
    }

    static void renewForActiveJob(SandboxService service, String sessionId, String userId, String agentName) {
        if (!service.enabled || sessionId == null) return;
        var sandbox = service.sessionSandboxes.get(sessionId);
        if (sandbox == null) return;
        var id = sandbox.getId();
        if ("pending".equals(id)) return;
        if (!(sandbox instanceof WorkspaceSandbox)) {
            service.sandboxManager.renew(id);
        }
        var hubBinding = service.hubBinding();
        if (hubBinding != null) {
            hubBinding.ensureFreshBinding(sandbox, sessionId, userId, agentName);
        }
    }

    static Sandbox reattachExistingOnly(SandboxService service, String sessionId, String userId, String agentName) {
        if (!service.enabled || sessionId == null) return null;
        var existing = service.sessionSandboxes.get(sessionId);
        if (existing != null) return existing;
        var sandboxId = service.getSandboxId(sessionId);
        if (sandboxId == null || sandboxId.isBlank()) return null;
        var attached = service.reattachOrCreateSandbox(sandboxId, service.getDefaultConfig(), sessionId, userId, agentName, null);
        var hubBinding = service.hubBinding();
        if (attached != null && hubBinding != null) {
            hubBinding.ensureFreshBinding(attached, sessionId, userId, agentName);
        }
        return attached;
    }

    static void archiveCheckpoint(SandboxService service, String sessionId) {
        if (!service.enabled || sessionId == null) return;
        var sandbox = service.sessionSandboxes.get(sessionId);
        if (!(sandbox instanceof LazySandbox)) return;
        service.captureBeforeRelease(sessionId);
    }

    private SandboxJobSupport() {
    }
}
