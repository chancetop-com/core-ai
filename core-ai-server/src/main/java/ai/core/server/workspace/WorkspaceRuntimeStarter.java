package ai.core.server.workspace;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Starts a workspace runtime, executes bootstrap.sh (once per volume) and start.sh (every wake)
 * before transitioning the workspace to READY, and records failure logs while keeping the volume.
 *
 * @author stephen
 */
class WorkspaceRuntimeStarter {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorkspaceRuntimeStarter.class);

    static boolean isInitFailure(String errorCode) {
        return WorkspaceException.BOOTSTRAP_FAILED.equals(errorCode)
                || WorkspaceException.START_FAILED.equals(errorCode);
    }

    private final WorkspaceStore workspaces;
    private final WorkspaceBindingStore bindings;
    private final WorkspaceProvisioner provisioner;
    private final WorkspaceRuntimeManager runtimes;
    private final WorkspaceRuntimeLifecycle runtimeLifecycle;
    private final WorkspaceBootstrapRunner bootstrapRunner;
    private final WorkspaceAudit audit;
    private final WorkspaceUsageService usage;
    private final WorkspaceConfig config;
    private final Executor wakeExecutor;

    WorkspaceRuntimeStarter(Deps deps) {
        this.workspaces = deps.workspaces();
        this.bindings = deps.bindings();
        this.provisioner = deps.provisioner();
        this.runtimes = deps.runtimes();
        this.runtimeLifecycle = deps.runtimeLifecycle();
        this.bootstrapRunner = deps.bootstrapRunner();
        this.audit = deps.audit();
        this.usage = deps.usage();
        this.config = deps.config();
        this.wakeExecutor = deps.wakeExecutor();
    }

    boolean claim(String id, WorkspaceRuntimeStatus expected, long generation) {
        return expected != WorkspaceRuntimeStatus.PROVISIONING
                && workspaces.transitionRuntime(id, generation - 1, expected,
                    () -> workspaces.updateRuntimeState(id, WorkspaceRuntimeStatus.PROVISIONING, generation, null, null));
    }

    void schedule(WorkspaceRecord workspace, long generation, Runnable start) {
        try {
            wakeExecutor.execute(() -> startInBackground(workspace.id, generation, start));
        } catch (RuntimeException e) {
            throw fail(workspace, generation, e);
        }
    }

    private void startInBackground(String id, long generation, Runnable start) {
        try {
            start.run();
        } catch (RuntimeException e) {
            LOGGER.warn("background workspace start failed, workspace={}, generation={}", id, generation, e);
        }
    }

    WorkspaceRecord await(String id, long generation) {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WorkspaceRuntimeLifecycle.startupTimeoutSeconds(config));
        while (true) {
            var current = workspaces.get(id).orElseThrow(() -> new WorkspaceException(WorkspaceException.NOT_FOUND, "workspace not found: " + id));
            if (current.deleted()) throw new WorkspaceException(WorkspaceException.DELETED, "workspace is deleted: " + id);
            if (current.runtimeGeneration != generation) {
                throw new WorkspaceException(WorkspaceException.REPLACED, "workspace wake superseded: " + id);
            }
            if (current.runtimeStatus == WorkspaceRuntimeStatus.READY) return current;
            if (current.runtimeStatus == WorkspaceRuntimeStatus.ERROR) {
                throw new WorkspaceException(current.errorCode != null ? current.errorCode : WorkspaceException.WAKE_FAILED,
                        current.errorMessage != null ? current.errorMessage : "workspace wake failed");
            }
            if (current.runtimeStatus != WorkspaceRuntimeStatus.PROVISIONING) {
                throw new WorkspaceException(WorkspaceException.REPLACED, "workspace wake cancelled: " + id);
            }
            if (runtimeLifecycle.expireAbandonedStart(current, config)) continue;
            if (System.nanoTime() >= deadline) throw new WorkspaceException(WorkspaceException.WAKING, "workspace is still waking");
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new WorkspaceException(WorkspaceException.WAKING, "interrupted while waiting for workspace wake", e);
            }
        }
    }

    void start(WorkspaceRecord workspace, WorkspaceVolumeRecord volume, long generation, boolean forceRerunBootstrap) {
        var id = workspace.id;
        var sandboxName = createRuntime(workspace, volume, generation);
        try {
            requireOwnership(id, generation);
            var state = initialize(workspace, sandboxName, forceRerunBootstrap);
            publish(id, sandboxName, generation, state);
        } catch (RuntimeException e) {
            discardUnbound(id, sandboxName);
            if (e instanceof WorkspaceException error && WorkspaceException.REPLACED.equals(error.errorCode)
                    && workspaces.get(id).map(WorkspaceRecord::deleted).orElse(Boolean.TRUE)) return;
            throw e;
        }
        audit.append(id, "woken", workspace.ownerUserId, Map.of("sandboxId", sandboxName, "runtimeGeneration", generation));
        sampleUsageAsync(id);
    }

    private String createRuntime(WorkspaceRecord workspace, WorkspaceVolumeRecord volume, long generation) {
        var runtime = runtimeSpec(workspace, volume, generation);
        String sandboxName = null;
        try {
            sandboxName = runtimes.create(runtime);
            runtimes.waitReady(sandboxName, config.wakeTimeoutSeconds);
            return sandboxName;
        } catch (RuntimeException e) {
            discardUnbound(workspace.id, sandboxName);
            throw new WorkspaceException(WorkspaceException.WAKE_FAILED,
                    "workspace runtime failed to start: " + e.getMessage(), e);
        }
    }

    private void discardUnbound(String id, String sandboxName) {
        if (sandboxName == null || bindings.get(id).filter(binding -> sandboxName.equals(binding.sandboxId)).isPresent()) return;
        runtimeLifecycle.deleteQuietly(sandboxName);
    }

    void requireOwnership(String id, long generation) {
        var current = workspaces.get(id).orElse(null);
        if (current == null || current.deleted() || current.runtimeStatus != WorkspaceRuntimeStatus.PROVISIONING
                || current.runtimeGeneration != generation) {
            throw new WorkspaceException(WorkspaceException.REPLACED, "workspace wake superseded: " + id);
        }
    }

    WorkspaceException fail(WorkspaceRecord workspace, long generation, RuntimeException cause) {
        var id = workspace.id;
        var failure = cause instanceof WorkspaceException e ? e
                : new WorkspaceException(WorkspaceException.WAKE_FAILED, "workspace wake failed: " + cause.getMessage(), cause);
        var recorded = workspaces.transitionRuntime(id, generation, WorkspaceRuntimeStatus.PROVISIONING, () -> {
            if (failure.getCause() instanceof WorkspaceBootstrapRunner.BootstrapFailure initFailure) {
                workspaces.updateBootstrapState(id, initFailure.state);
            }
            workspaces.updateRuntimeState(id, WorkspaceRuntimeStatus.ERROR, generation, failure.errorCode, failure.getMessage());
        });
        if (recorded && isInitFailure(failure.errorCode)) {
            var eventType = WorkspaceException.BOOTSTRAP_FAILED.equals(failure.errorCode) ? "bootstrap_failed" : "start_failed";
            audit.append(id, eventType, workspace.ownerUserId,
                    Map.of("errorCode", failure.errorCode, "message", failure.getMessage()));
        }
        return failure;
    }

    private WorkspaceBootstrapState initialize(WorkspaceRecord workspace, String sandboxName, boolean forceRerunBootstrap) {
        if (bootstrapRunner == null) return null;
        var host = runtimes.endpointHost(sandboxName).orElseThrow(() -> new WorkspaceException(WorkspaceException.WAKE_FAILED,
                "workspace runtime endpoint unavailable for bootstrap: " + sandboxName));
        try {
            return bootstrapRunner.prepare(workspace, host, forceRerunBootstrap);
        } catch (WorkspaceBootstrapRunner.BootstrapFailure e) {
            throw new WorkspaceException(e.errorCode, e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new WorkspaceException(WorkspaceException.BOOTSTRAP_FAILED,
                    "workspace initialization failed: " + e.getMessage(), e);
        }
    }

    private void publish(String id, String sandboxName, long generation, WorkspaceBootstrapState state) {
        var now = ZonedDateTime.now();
        var binding = WorkspaceBindingRecord.create(id, sandboxName, provisioner.provider(), generation);
        binding.runtimeStartedAt = now;
        var published = workspaces.transitionRuntime(id, generation, WorkspaceRuntimeStatus.PROVISIONING, () -> {
            if (state != null) workspaces.updateBootstrapState(id, state);
            bindings.upsert(binding);
            workspaces.updateRuntimeState(id, WorkspaceRuntimeStatus.READY, generation, null, null);
            workspaces.touchWoken(id, now);
            workspaces.touchLastUsed(id, now);
        });
        if (!published) throw new WorkspaceException(WorkspaceException.REPLACED, "workspace wake superseded: " + id);
    }

    StartedRuntime startRaw(WorkspaceRecord workspace, WorkspaceVolumeRecord volume) {
        var generation = workspace.runtimeGeneration + 1;
        if (!claim(workspace.id, WorkspaceRuntimeStatus.NONE, generation)) {
            throw new WorkspaceException(WorkspaceException.REPLACED, "workspace changed before restore: " + workspace.id);
        }
        String sandboxName = null;
        try {
            sandboxName = createRuntime(workspace, volume, generation);
            requireOwnership(workspace.id, generation);
            var host = requireRuntimeHost(sandboxName);
            return new StartedRuntime(sandboxName, host, generation);
        } catch (RuntimeException e) {
            discardUnbound(workspace.id, sandboxName);
            throw fail(workspace, generation, e);
        }
    }

    private String requireRuntimeHost(String sandboxName) {
        return runtimes.endpointHost(sandboxName).orElseThrow(() -> new WorkspaceException(WorkspaceException.WAKE_FAILED,
                "workspace runtime endpoint unavailable: " + sandboxName));
    }

    void finalizeRestored(WorkspaceRecord workspace, StartedRuntime started) {
        publish(workspace.id, started.sandboxName(), started.runtimeGeneration(), null);
        sampleUsageAsync(workspace.id);
    }

    void abortRaw(WorkspaceRecord workspace, StartedRuntime started, WorkspaceException failure) {
        if (started == null) return;
        discardUnbound(workspace.id, started.sandboxName());
        fail(workspace, started.runtimeGeneration(), failure);
    }

    private void sampleUsageAsync(String id) {
        if (wakeExecutor == null || usage == null) return;
        try {
            wakeExecutor.execute(() -> usage.sample(id));
        } catch (RuntimeException e) {
            LOGGER.warn("failed to schedule workspace usage sample, workspace={}", id, e);
        }
    }

    private WorkspaceRuntimeSpec runtimeSpec(WorkspaceRecord workspace, WorkspaceVolumeRecord volume, long runtimeGeneration) {
        var runtime = new WorkspaceRuntimeSpec();
        runtime.workspaceId = workspace.id;
        runtime.ownerUserId = workspace.ownerUserId;
        runtime.image = workspace.image != null ? workspace.image : config.image;
        runtime.pvcName = volume.pvcName;
        runtime.runtimeGeneration = runtimeGeneration;
        runtime.profile = workspace.profile;
        runtime.maxRuntimeSeconds = WorkspaceDefaults.MAX_RUNTIME_SECONDS;
        return runtime;
    }

    record StartedRuntime(String sandboxName, String host, long runtimeGeneration) {
    }

    record Deps(WorkspaceStore workspaces, WorkspaceBindingStore bindings, WorkspaceProvisioner provisioner,
                WorkspaceRuntimeManager runtimes, WorkspaceRuntimeLifecycle runtimeLifecycle,
                WorkspaceBootstrapRunner bootstrapRunner, WorkspaceAudit audit, WorkspaceUsageService usage,
                WorkspaceConfig config, Executor wakeExecutor) {
    }
}
