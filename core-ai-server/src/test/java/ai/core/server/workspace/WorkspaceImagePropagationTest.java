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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for workspace image allowlist validation and agent-to-workspace image propagation.
 *
 * @author stephen
 */
class WorkspaceImagePropagationTest {
    private static final String DEFAULT_IMAGE = "chancetop/core-ai-sandbox-runtime:1.0.61";
    private static final String DEV_IMAGE = "chancetop/core-ai-sandbox-dev:1.0.61-dev.1";

    private WorkspaceConfig config;
    private WorkspaceService service;

    @BeforeEach
    void setUp() {
        config = new WorkspaceConfig();
        config.enabled = true;
        config.image = DEFAULT_IMAGE;
        var stores = new WorkspaceStores(new InMemoryWorkspaces(), new InMemoryVolumes(), new InMemoryBindings(),
                new NoopEvents(), new NoopLeases(), new NoopUsage());
        service = new WorkspaceService(stores, new StubProvisioner(), new AvailableRuntimes(), config, Runnable::run);
    }

    @Test
    void policyCarriesAgentImageWhenPresentAndNullWhenAbsent() {
        var enabledSandbox = new EnabledSandboxService();
        var withImage = new AgentSandboxConfig();
        withImage.workspaceEnabled = Boolean.TRUE;
        withImage.workspaceSizeGb = 64;
        withImage.workspaceProfile = "workspace-build";
        withImage.image = DEV_IMAGE;

        var policy = WorkspacePolicy.of(withImage, enabledSandbox);
        assertEquals(Boolean.TRUE, policy.enabled());
        assertEquals(64, policy.sizeGb());
        assertEquals("workspace-build", policy.profile());
        assertEquals(DEV_IMAGE, policy.image());

        var withoutImage = new AgentSandboxConfig();
        withoutImage.workspaceEnabled = Boolean.TRUE;
        var nullImagePolicy = WorkspacePolicy.of(withoutImage, enabledSandbox);
        assertNull(nullImagePolicy.image());

        assertNull(WorkspacePolicy.of(null, enabledSandbox).image());
        assertNull(WorkspacePolicy.of(withImage, new SandboxService()).image());
    }

    @Test
    void explicitCreateAppliesAllowedImageAndRejectsDisallowedOrInvalidImage() {
        var created = service.create("user-1", new WorkspaceCreateSpec("dev-box", "agent-1", 64,
                "workspace-build", 30, null, null, "  " + DEV_IMAGE + "  "));
        assertEquals(DEV_IMAGE, created.image);

        var defaultCreated = service.create("user-2", new WorkspaceCreateSpec("default-box", "agent-1", 32,
                null, 15, null, null, null));
        assertEquals(DEFAULT_IMAGE, defaultCreated.image);

        var disallowed = assertThrows(WorkspaceException.class, () -> service.create("user-3",
                new WorkspaceCreateSpec("bad-box", "agent-1", 32, null, 15, null, null, "ubuntu:24.04")));
        assertEquals(WorkspaceException.INVALID_REQUEST, disallowed.errorCode);
        assertTrue(disallowed.getMessage().contains("not allowed"));

        var blank = assertThrows(WorkspaceException.class, () -> service.create("user-3",
                new WorkspaceCreateSpec("blank-box", "agent-1", 32, null, 15, null, null, "   ")));
        assertEquals(WorkspaceException.INVALID_REQUEST, blank.errorCode);

        var withWhitespace = assertThrows(WorkspaceException.class, () -> service.create("user-3",
                new WorkspaceCreateSpec("ws-space", "agent-1", 32, null, 15, null, null, DEV_IMAGE + " extra")));
        assertEquals(WorkspaceException.INVALID_REQUEST, withWhitespace.errorCode);
    }

    @Test
    void resolveDefaultAppliesAllowedImageAndFallsBackForDisallowedOrBlankImage() {
        var allowed = service.resolveDefault("user-dev", "agent-dev", 64, "workspace-build", DEV_IMAGE);
        assertEquals(DEV_IMAGE, allowed.image);
        assertEquals(WorkspaceProfile.BUILD, allowed.profile);
        assertEquals(64, allowed.sizeGb);

        var disallowed = service.resolveDefault("user-bad", "agent-bad", 32, null, "evil/repo:latest");
        assertEquals(DEFAULT_IMAGE, disallowed.image);

        var blank = service.resolveDefault("user-blank", "agent-blank", 32, null, "   ");
        assertEquals(DEFAULT_IMAGE, blank.image);

        var legacyFourArg = service.resolveDefault("user-legacy", "agent-legacy", 32, null);
        assertEquals(DEFAULT_IMAGE, legacyFourArg.image);
    }

    @Test
    void sessionBinderPropagatesPolicyImageToDefaultWorkspace() {
        var binder = new WorkspaceSessionBinder(service);
        var session = new ChatSession();
        session.id = "session-1";
        session.userId = "user-1";
        session.agentId = "agent-autodev";

        var policy = new WorkspacePolicy(Boolean.TRUE, 64, "workspace-build", DEV_IMAGE);
        binder.bindNewSession(session, policy);

        assertNotNull(session.workspaceId);
        var workspace = service.get("user-1", session.workspaceId);
        assertEquals(DEV_IMAGE, workspace.image);
        assertEquals(WorkspaceProfile.BUILD, workspace.profile);
        assertEquals(64, workspace.sizeGb);

        var fallbackSession = new ChatSession();
        fallbackSession.id = "session-2";
        fallbackSession.userId = "user-2";
        fallbackSession.agentId = "agent-disallowed";
        binder.bindNewSession(fallbackSession, new WorkspacePolicy(Boolean.TRUE, 32, null, "evil/image:latest"));

        assertNotNull(fallbackSession.workspaceId);
        assertEquals(DEFAULT_IMAGE, service.get("user-2", fallbackSession.workspaceId).image);
    }

    @Test
    void workspaceImagesValidatesLengthWhitespaceAndPrefixAllowlist() {
        assertNull(WorkspaceImages.normalize(null));
        assertNull(WorkspaceImages.normalize("  "));
        assertEquals(DEV_IMAGE, WorkspaceImages.normalize(" " + DEV_IMAGE + " "));

        var tooLong = "chancetop/core-ai-sandbox-" + "a".repeat(250);
        var lengthErr = assertThrows(WorkspaceException.class, () -> WorkspaceImages.normalize(tooLong));
        assertEquals(WorkspaceException.INVALID_REQUEST, lengthErr.errorCode);

        assertNull(WorkspaceImages.normalizeOptional(" ", config));
        assertEquals(DEV_IMAGE, WorkspaceImages.requireAllowed(DEV_IMAGE, config));

        var emptyAllowlist = new WorkspaceConfig();
        emptyAllowlist.allowedImagePrefixes = List.of();
        var rejected = assertThrows(WorkspaceException.class,
                () -> WorkspaceImages.requireAllowed(DEV_IMAGE, emptyAllowlist));
        assertEquals(WorkspaceException.INVALID_REQUEST, rejected.errorCode);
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
