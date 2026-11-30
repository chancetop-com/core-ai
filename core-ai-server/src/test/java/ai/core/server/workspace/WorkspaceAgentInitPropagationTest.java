package ai.core.server.workspace;

import ai.core.sandbox.SandboxConfig;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.ChatSession;
import ai.core.server.sandbox.SandboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Unit tests for propagating agent workspace bootstrap/start scripts and idle sleep settings.
 *
 * @author stephen
 */
class WorkspaceAgentInitPropagationTest {
    private static final String DEFAULT_IMAGE = "chancetop/core-ai-sandbox-runtime:1.0.61";
    private static final String DEV_IMAGE = "chancetop/core-ai-sandbox-dev:1.0.61-dev.1";
    private static final String BOOTSTRAP_SCRIPT = "#!/usr/bin/env bash\nmkdir -p /workspace/repo\n";
    private static final String START_SCRIPT = "#!/usr/bin/env bash\ndf -h /workspace\n";

    private WorkspaceService service;
    private InMemoryVolumes volumes;

    @BeforeEach
    void setUp() {
        var config = new WorkspaceConfig();
        config.enabled = true;
        config.image = DEFAULT_IMAGE;
        config.idleSleepMinutes = 15;
        volumes = new InMemoryVolumes();
        var stores = new WorkspaceStores(new InMemoryWorkspaces(), volumes, new InMemoryBindings(),
                new NoopEvents(), new NoopLeases(), new NoopUsage());
        service = new WorkspaceService(stores, new StubProvisioner(), new AvailableRuntimes(), config, Runnable::run);
    }

    @Test
    void resolveDefaultProvisionsTheVolumeBeforeTheFirstTurn() {
        var workspace = service.resolveDefault("user-fresh", "agent-fresh", WorkspacePolicy.unset());

        var volume = volumes.active(workspace.id).orElse(null);
        assertNotNull(volume, "a session-created default workspace must have a provisioned volume");
        assertEquals(WorkspaceVolumeStatus.READY, volume.status);
    }

    @Test
    void policyCarriesInitFieldsWhenPresentAndNullWhenAbsent() {
        var enabledSandbox = new EnabledSandboxService();
        var configured = new AgentSandboxConfig();
        configured.workspaceEnabled = Boolean.TRUE;
        configured.workspaceSizeGb = 64;
        configured.workspaceProfile = "workspace-build";
        configured.image = DEV_IMAGE;
        configured.workspaceBootstrapScript = BOOTSTRAP_SCRIPT;
        configured.workspaceStartScript = START_SCRIPT;
        configured.workspaceIdleSleepMinutes = 30;

        var policy = WorkspacePolicy.of(configured, enabledSandbox);
        assertEquals(Boolean.TRUE, policy.enabled());
        assertEquals(64, policy.sizeGb());
        assertEquals("workspace-build", policy.profile());
        assertEquals(DEV_IMAGE, policy.image());
        assertEquals(BOOTSTRAP_SCRIPT, policy.bootstrapScript());
        assertEquals(START_SCRIPT, policy.startScript());
        assertEquals(30, policy.idleSleepMinutes());

        var minimal = new AgentSandboxConfig();
        minimal.workspaceEnabled = Boolean.TRUE;
        var absentPolicy = WorkspacePolicy.of(minimal, enabledSandbox);
        assertNull(absentPolicy.bootstrapScript());
        assertNull(absentPolicy.startScript());
        assertNull(absentPolicy.idleSleepMinutes());

        var inherited = WorkspacePolicy.unset();
        assertNull(inherited.bootstrapScript());
        assertNull(inherited.startScript());
        assertNull(inherited.idleSleepMinutes());

        var disabled = WorkspacePolicy.disabled();
        assertNull(disabled.bootstrapScript());
        assertNull(disabled.startScript());
        assertNull(disabled.idleSleepMinutes());

        var legacyThreeArg = new WorkspacePolicy(Boolean.TRUE, 32, "workspace-default");
        assertNull(legacyThreeArg.image());
        assertNull(legacyThreeArg.bootstrapScript());
        assertNull(legacyThreeArg.startScript());
        assertNull(legacyThreeArg.idleSleepMinutes());
    }

    @Test
    void resolveDefaultAppliesScriptsAndIdleMinutesFromAgentConfig() {
        var enabledSandbox = new EnabledSandboxService();
        var agentConfig = new AgentSandboxConfig();
        agentConfig.workspaceEnabled = Boolean.TRUE;
        agentConfig.workspaceSizeGb = 64;
        agentConfig.workspaceProfile = "workspace-build";
        agentConfig.image = DEV_IMAGE;
        agentConfig.workspaceBootstrapScript = BOOTSTRAP_SCRIPT;
        agentConfig.workspaceStartScript = START_SCRIPT;
        agentConfig.workspaceIdleSleepMinutes = 45;

        var policy = WorkspacePolicy.of(agentConfig, enabledSandbox);
        var workspace = service.resolveDefault("user-dev", "agent-autodev", policy);
        assertEquals(DEV_IMAGE, workspace.image);
        assertEquals(WorkspaceProfile.BUILD, workspace.profile);
        assertEquals(64, workspace.sizeGb);
        assertEquals(BOOTSTRAP_SCRIPT, workspace.bootstrapScript);
        assertEquals(START_SCRIPT, workspace.startScript);
        assertEquals(45, workspace.idleSleepMinutes);

        var defaultWorkspace = service.resolveDefault("user-plain", "agent-plain", WorkspacePolicy.unset());
        assertNull(defaultWorkspace.bootstrapScript);
        assertNull(defaultWorkspace.startScript);
        assertEquals(15, defaultWorkspace.idleSleepMinutes);
    }

    @Test
    void resolveDefaultFallsBackToConfigDefaultWhenIdleSleepMinutesOutOfRange() {
        var zeroPolicy = new WorkspacePolicy(Boolean.TRUE, 32, null, DEV_IMAGE, BOOTSTRAP_SCRIPT, START_SCRIPT, 0);
        var zeroWorkspace = service.resolveDefault("user-zero", "agent-zero", zeroPolicy);
        assertEquals(15, zeroWorkspace.idleSleepMinutes);
        assertEquals(BOOTSTRAP_SCRIPT, zeroWorkspace.bootstrapScript);
        assertEquals(START_SCRIPT, zeroWorkspace.startScript);

        var overMaxPolicy = new WorkspacePolicy(Boolean.TRUE, 32, null, DEV_IMAGE, BOOTSTRAP_SCRIPT, START_SCRIPT, 1441);
        var overMaxWorkspace = service.resolveDefault("user-over", "agent-over", overMaxPolicy);
        assertEquals(15, overMaxWorkspace.idleSleepMinutes);
        assertEquals(BOOTSTRAP_SCRIPT, overMaxWorkspace.bootstrapScript);
        assertEquals(START_SCRIPT, overMaxWorkspace.startScript);

        var minValid = service.resolveDefault("user-min", "agent-min",
                new WorkspacePolicy(Boolean.TRUE, 32, null, null, null, null, 1));
        assertEquals(1, minValid.idleSleepMinutes);

        var maxValid = service.resolveDefault("user-max", "agent-max",
                new WorkspacePolicy(Boolean.TRUE, 32, null, null, null, null, 1440));
        assertEquals(1440, maxValid.idleSleepMinutes);
    }

    @Test
    void disallowedImageFallsBackWhileScriptsSurvive() {
        var binder = new WorkspaceSessionBinder(service);
        var session = new ChatSession();
        session.id = "session-fallback";
        session.userId = "user-fallback";
        session.agentId = "agent-disallowed-image";

        var policy = new WorkspacePolicy(Boolean.TRUE, 64, "workspace-build",
                "evil/image:latest", BOOTSTRAP_SCRIPT, START_SCRIPT, 30);
        binder.bindNewSession(session, policy);

        assertNotNull(session.workspaceId);
        var workspace = service.get("user-fallback", session.workspaceId);
        assertEquals(DEFAULT_IMAGE, workspace.image);
        assertEquals(BOOTSTRAP_SCRIPT, workspace.bootstrapScript);
        assertEquals(START_SCRIPT, workspace.startScript);
        assertEquals(30, workspace.idleSleepMinutes);
    }

    @Test
    void onlyAnExplicitOptInBindsAWorkspace() {
        var binder = new WorkspaceSessionBinder(service);

        var unsetSession = session("session-unset", "agent-unset");
        binder.bindNewSession(unsetSession, WorkspacePolicy.unset());
        assertNull(unsetSession.workspaceId, "an agent without workspaceEnabled must not get a workspace");

        var optedOut = session("session-out", "agent-out");
        binder.bindNewSession(optedOut, WorkspacePolicy.disabled());
        assertNull(optedOut.workspaceId, "an explicit opt-out must not get a workspace");

        var optedIn = session("session-in", "agent-in");
        binder.bindNewSession(optedIn, new WorkspacePolicy(Boolean.TRUE, 32, "workspace-default"));
        assertNotNull(optedIn.workspaceId, "an explicit opt-in must get a workspace");
        assertEquals(0, service.list(optedIn.userId).stream()
                .filter(w -> "agent-unset".equals(w.agentId) || "agent-out".equals(w.agentId)).count(),
                "the deployment switch alone must not create workspaces");
    }

    private ChatSession session(String sessionId, String agentId) {
        var session = new ChatSession();
        session.id = sessionId;
        session.userId = "user-optin";
        session.agentId = agentId;
        return session;
    }

    private static final class EnabledSandboxService extends SandboxService {
        @Override
        public boolean isSandboxEnabled(SandboxConfig config) {
            return config == null || !Boolean.FALSE.equals(config.enabled);
        }

        @Override
        public SandboxConfig getEffectiveConfig(AgentSandboxConfig config) {
            var effective = createDefaultConfig();
            if (config != null) config.applyTo(effective);
            return effective;
        }
    }

    private static final class AvailableRuntimes extends WorkspaceRuntimeManager {
        AvailableRuntimes() {
            super(null, null, null);
        }

        @Override
        public boolean available() {
            return true;
        }
    }

    private static final class StubProvisioner implements WorkspaceProvisioner {
        @Override
        public String provider() {
            return "stub";
        }

        @Override
        public String volumeName(String workspaceId, long volumeGeneration) {
            return "ws-" + workspaceId + "-g" + volumeGeneration;
        }

        @Override
        public VolumeHandle ensureVolume(WorkspaceRecord workspace, long volumeGeneration) {
            return new VolumeHandle(volumeName(workspace.id, volumeGeneration), "Bound");
        }

        @Override
        public void deleteVolume(WorkspaceVolumeRecord volume) {
        }
    }

    private static final class InMemoryWorkspaces implements WorkspaceStore {
        private final Map<String, WorkspaceRecord> rows = new HashMap<>();

        @Override
        public Optional<WorkspaceRecord> get(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<WorkspaceRecord> findDefault(String ownerUserId, String agentId) {
            return rows.values().stream()
                    .filter(w -> w.isDefault && !w.deleted() && ownerUserId.equals(w.ownerUserId) && agentId.equals(w.agentId))
                    .findFirst();
        }

        @Override
        public Optional<WorkspaceRecord> findByName(String ownerUserId, String name) {
            return rows.values().stream()
                    .filter(w -> !w.deleted() && ownerUserId.equals(w.ownerUserId) && name.equals(w.name))
                    .findFirst();
        }

        @Override
        public List<WorkspaceRecord> listByOwner(String ownerUserId) {
            return listByOwner(ownerUserId, false);
        }

        @Override
        public List<WorkspaceRecord> listByOwner(String ownerUserId, boolean includeDeleted) {
            return rows.values().stream()
                    .filter(w -> (includeDeleted || !w.deleted()) && ownerUserId.equals(w.ownerUserId))
                    .toList();
        }

        @Override
        public List<WorkspaceRecord> listActive() {
            return rows.values().stream().filter(w -> !w.deleted()).toList();
        }

        @Override
        public List<WorkspaceRecord> listDeletedBefore(ZonedDateTime cutoff) {
            return List.of();
        }

        @Override
        public boolean insertIfAbsent(WorkspaceRecord workspace) {
            var nameTaken = rows.values().stream()
                    .anyMatch(w -> !w.deleted() && workspace.ownerUserId.equals(w.ownerUserId) && workspace.name.equals(w.name));
            if (nameTaken || rows.containsKey(workspace.id)) return false;
            rows.put(workspace.id, workspace);
            return true;
        }

        @Override
        public void update(WorkspaceRecord workspace) {
            rows.put(workspace.id, workspace);
        }

        @Override
        public void updateVolumeState(String id, WorkspaceVolumeStatus status, Long activeVolumeGeneration,
                                      String errorCode, String errorMessage) {
            var workspace = rows.get(id);
            if (workspace == null) return;
            workspace.volumeStatus = status;
            workspace.activeVolumeGeneration = activeVolumeGeneration;
            workspace.errorCode = errorCode;
            workspace.errorMessage = errorMessage;
        }

        @Override
        public void updateRuntimeState(String id, WorkspaceRuntimeStatus status, long runtimeGeneration,
                                       String errorCode, String errorMessage) {
        }

        @Override
        public void updateBootstrapState(String id, WorkspaceBootstrapState state) {
        }

        @Override
        public void touchLastUsed(String id, ZonedDateTime at) {
        }

        @Override
        public void touchWoken(String id, ZonedDateTime at) {
        }

        @Override
        public void touchSlept(String id, ZonedDateTime at) {
        }

        @Override
        public boolean softDelete(String id, ZonedDateTime at) {
            return false;
        }

        @Override
        public boolean restore(String id) {
            return false;
        }

        @Override
        public boolean purge(String id) {
            return false;
        }

        @Override
        public void makeDefault(String ownerUserId, String agentId, String id) {
        }
    }

    private static final class InMemoryVolumes implements WorkspaceVolumeStore {
        private final Map<String, WorkspaceVolumeRecord> rows = new HashMap<>();

        @Override
        public Optional<WorkspaceVolumeRecord> get(String workspaceId, long volumeGeneration) {
            return Optional.ofNullable(rows.get(workspaceId + ":" + volumeGeneration));
        }

        @Override
        public Optional<WorkspaceVolumeRecord> active(String workspaceId) {
            return rows.values().stream().filter(v -> workspaceId.equals(v.workspaceId)).findFirst();
        }

        @Override
        public List<WorkspaceVolumeRecord> listByWorkspace(String workspaceId) {
            return rows.values().stream().filter(v -> workspaceId.equals(v.workspaceId)).toList();
        }

        @Override
        public List<WorkspaceVolumeRecord> listByStatus(WorkspaceVolumeStatus status) {
            return List.of();
        }

        @Override
        public boolean insertIfAbsent(WorkspaceVolumeRecord volume) {
            rows.put(volume.workspaceId + ":" + volume.volumeGeneration, volume);
            return true;
        }

        @Override
        public void update(WorkspaceVolumeRecord volume) {
            rows.put(volume.workspaceId + ":" + volume.volumeGeneration, volume);
        }

        @Override
        public void updateStatus(String workspaceId, long volumeGeneration, WorkspaceVolumeStatus status) {
            var volume = rows.get(workspaceId + ":" + volumeGeneration);
            if (volume != null) volume.status = status;
        }

        @Override
        public void markDeleted(String workspaceId, long volumeGeneration, WorkspaceVolumeStatus status) {
        }
    }

    private static final class InMemoryBindings implements WorkspaceBindingStore {
        @Override
        public Optional<WorkspaceBindingRecord> get(String workspaceId) {
            return Optional.empty();
        }

        @Override
        public void upsert(WorkspaceBindingRecord binding) {
        }

        @Override
        public boolean clearSessionIfBound(String workspaceId, String sessionId, ZonedDateTime at) {
            return false;
        }

        @Override
        public boolean rebindSession(String workspaceId, String sandboxId, long runtimeGeneration, String sessionId, ZonedDateTime at) {
            return false;
        }

        @Override
        public void delete(String workspaceId) {
        }
    }

    private static final class NoopEvents implements WorkspaceEventStore {
        @Override
        public void append(WorkspaceEventRecord event) {
        }

        @Override
        public List<WorkspaceEventRecord> list(String workspaceId, int limit) {
            return List.of();
        }

        @Override
        public int deleteByWorkspace(String workspaceId) {
            return 0;
        }
    }

    private static final class NoopLeases implements WorkspaceLeaseStore {
        @Override
        public Optional<WorkspaceLeaseRecord> get(String workspaceId) {
            return Optional.empty();
        }

        @Override
        public boolean insert(WorkspaceLeaseRecord lease) {
            return true;
        }

        @Override
        public boolean replace(String workspaceId, String expectedToken, WorkspaceLeaseRecord lease) {
            return true;
        }

        @Override
        public boolean renew(String workspaceId, String leaseToken, ZonedDateTime expiresAt) {
            return true;
        }

        @Override
        public boolean release(String workspaceId, String leaseToken) {
            return true;
        }

        @Override
        public int releaseBySession(String sessionId) {
            return 0;
        }

        @Override
        public int releaseByWorkspace(String workspaceId) {
            return 0;
        }
    }

    private static final class NoopUsage implements WorkspaceUsageStore {
        @Override
        public Optional<WorkspaceUsageRecord> get(String workspaceId) {
            return Optional.empty();
        }

        @Override
        public Map<String, WorkspaceUsageRecord> listByWorkspaces(List<String> workspaceIds) {
            return Map.of();
        }

        @Override
        public void upsert(WorkspaceUsageRecord usage) {
        }

        @Override
        public void delete(String workspaceId) {
        }
    }
}
