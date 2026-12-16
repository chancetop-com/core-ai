package ai.core.server.workspace;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;

/**
 * Stops and inspects the replaceable Sandbox CR behind a workspace. Deleting a runtime never touches
 * the PVC; the binding row is the only pointer that is removed with it.
 *
 * @author stephen
 */
class WorkspaceRuntimeLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorkspaceRuntimeLifecycle.class);

    static long startupTimeoutSeconds(WorkspaceConfig config) {
        return WorkspaceDefaults.PROVISION_TIMEOUT_SECONDS + (long) config.wakeTimeoutSeconds
                + config.bootstrapTimeoutSeconds + config.startTimeoutSeconds;
    }

    private final WorkspaceStore workspaces;
    private final WorkspaceBindingStore bindings;
    private final WorkspaceRuntimeManager runtimes;

    WorkspaceRuntimeLifecycle(WorkspaceStore workspaces, WorkspaceBindingStore bindings, WorkspaceRuntimeManager runtimes) {
        this.workspaces = workspaces;
        this.bindings = bindings;
        this.runtimes = runtimes;
    }

    boolean runtimeAvailable() {
        return runtimes.available();
    }

    boolean exists(String sandboxId) {
        if (sandboxId == null || sandboxId.isBlank()) return false;
        try {
            return runtimes.get(sandboxId).isPresent();
        } catch (RuntimeException e) {
            LOGGER.warn("failed to read workspace runtime {}, treating it as gone", sandboxId, e);
            return false;
        }
    }

    boolean expireAbandonedStart(WorkspaceRecord workspace, WorkspaceConfig config) {
        if (workspace.runtimeStatus != WorkspaceRuntimeStatus.PROVISIONING) return false;
        var startedAt = workspace.lastProvisionedAt != null ? workspace.lastProvisionedAt : workspace.updatedAt;
        if (startedAt == null || startedAt.plusSeconds(startupTimeoutSeconds(config)).isAfter(ZonedDateTime.now())) return false;
        var generation = workspace.runtimeGeneration;
        return workspaces.transitionRuntime(workspace.id, generation, WorkspaceRuntimeStatus.PROVISIONING,
                () -> workspaces.updateRuntimeState(workspace.id, WorkspaceRuntimeStatus.ERROR, generation,
                        WorkspaceException.WAKE_FAILED, "workspace wake expired before completion"));
    }

    void stop(WorkspaceRecord workspace) {
        var id = workspace.id;
        var binding = bindings.get(id).orElse(null);
        if (!workspace.deleted()) {
            var stopped = workspaces.transitionRuntime(id, workspace.runtimeGeneration, workspace.runtimeStatus, () -> {
                if (binding != null) bindings.delete(id);
                if (workspace.runtimeStatus != WorkspaceRuntimeStatus.NONE) {
                    workspaces.updateRuntimeState(id, WorkspaceRuntimeStatus.NONE, workspace.runtimeGeneration, null, null);
                    workspaces.touchSlept(id, ZonedDateTime.now());
                }
            });
            if (!stopped) throw new WorkspaceException(WorkspaceException.REPLACED, "workspace changed while stopping: " + id);
        }
        if (binding != null) deleteQuietly(binding.sandboxId);
    }

    void deleteQuietly(String sandboxName) {
        if (sandboxName == null || sandboxName.isBlank()) return;
        try {
            runtimes.delete(sandboxName);
        } catch (RuntimeException e) {
            // the controller's own shutdown policy will remove it; the volume was never owned by the CR
            LOGGER.warn("failed to delete workspace sandbox {}, leaving it to the controller", sandboxName, e);
        }
    }
}
