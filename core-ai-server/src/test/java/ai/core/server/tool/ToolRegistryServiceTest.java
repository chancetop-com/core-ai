package ai.core.server.tool;

import ai.core.api.server.tool.UpdateMcpServerRequest;
import ai.core.server.domain.ToolRegistryEntry;
import ai.core.server.domain.ToolType;
import ai.core.server.gateway.GatewayRoutingEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.MockitoAnnotations;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * @author xander
 */
class ToolRegistryServiceTest {
    private static ToolRegistryEntry entry(String id, boolean enabled) {
        var entry = new ToolRegistryEntry();
        entry.id = id;
        entry.name = id;
        entry.category = "marketing";
        entry.type = ToolType.MCP;
        entry.enabled = enabled;
        entry.config = Map.of("url", "https://example.com/mcp");
        return entry;
    }

    @Mock
    private GatewayRoutingEngine gatewayRoutingEngine;
    @InjectMocks
    private ToolRegistryService service;
    private final Map<String, ToolRegistryEntry> database = new HashMap<>();
    private final ToolRegistryStore toolRegistryStore = new InMemoryToolRegistryStore(database);
    private AutoCloseable mocks;
    private MockedConstruction<McpServerConnectionManager> connections;

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        service.toolRegistryStore = toolRegistryStore;
        connections = mockConstruction(McpServerConnectionManager.class);
    }

    @AfterEach
    void tearDown() throws Exception {
        connections.close();
        mocks.close();
    }

    @Test
    void startupKeepsDisabledMcpVisibleWithoutRegisteringItOrOtherDisabledTools() {
        var disabled = entry("google-ads", false);
        database.put(disabled.id, disabled);
        var disabledApi = entry("disabled-api", false);
        disabledApi.type = ToolType.API;
        database.put(disabledApi.id, disabledApi);

        service.initialize(null);

        assertSame(disabled, service.getTool(disabled.id));
        assertTrue(service.listTools("marketing").contains(disabled));
        assertThrows(RuntimeException.class, () -> service.getTool(disabledApi.id));
        verifyNoInteractions(connection());
    }

    @Test
    void syncLoadsDisabledRemoteAndSandboxServersWithoutRegisteringOrWarmingThem() {
        service.initialize(null);
        var remote = entry("google-ads", false);
        var sandbox = entry("sandbox", false);
        sandbox.config = Map.of("transport", "sandbox_hosted", "command", "uvx");
        database.put(remote.id, remote);
        database.put(sandbox.id, sandbox);

        service.syncDatabaseTools();
        service.syncDatabaseTools();

        assertSame(remote, service.getTool(remote.id));
        assertSame(sandbox, service.getTool(sandbox.id));
        verifyNoInteractions(connection());
    }

    @Test
    void disabledServerRemainsEditableAndCanBeEnabledAfterRepeatedSync() {
        var entity = entry("google-ads", true);
        database.put(entity.id, entity);
        service.initialize(null);
        clearInvocations(connection());

        service.disableMcpServer(entity.id);
        service.syncDatabaseTools();
        service.syncDatabaseTools();
        var update = new UpdateMcpServerRequest();
        update.description = "Updated while disabled";
        var edited = service.updateMcpServer(entity.id, update);

        assertFalse(edited.enabled);
        assertEquals(update.description, edited.description);
        assertTrue(service.enableMcpServer(entity.id).enabled);
        verify(connection()).unregisterMcpServer(entity.id);
        verify(connection()).registerMcpServer(entity);
        verify(connection()).warmupMcpServer(entity.id);
    }

    @Test
    void syncRemovesDeletedDatabaseServersAndPreservesConfiguredAndBuiltinTools() {
        var entity = entry("google-ads", true);
        database.put(entity.id, entity);
        service.initialize("{\"configured\":{\"url\":\"https://example.com/mcp\"}}");
        var builtins = service.listTools("builtin");
        assertFalse(builtins.isEmpty());
        clearInvocations(connection());
        database.remove(entity.id);

        service.syncDatabaseTools();

        assertThrows(RuntimeException.class, () -> service.getTool(entity.id));
        assertEquals("configured", service.getTool("config:configured").name);
        assertTrue(service.listTools("builtin").containsAll(builtins));
        verify(connection()).unregisterMcpServer(entity.id);
    }

    @Test
    void syncAppliesDisableFromAnotherServerWithoutRemovingTheRegistryEntry() {
        var enabled = entry("google-ads", true);
        database.put(enabled.id, enabled);
        service.initialize(null);
        clearInvocations(connection());
        var disabled = entry(enabled.id, false);
        database.put(disabled.id, disabled);

        service.syncDatabaseTools();
        service.syncDatabaseTools();

        assertSame(disabled, service.getTool(disabled.id));
        verify(connection()).applyMcpServerState(disabled, false);
    }

    private McpServerConnectionManager connection() {
        return connections.constructed().getFirst();
    }

    private static final class InMemoryToolRegistryStore implements ToolRegistryStore {
        private final Map<String, ToolRegistryEntry> entries;

        private InMemoryToolRegistryStore(Map<String, ToolRegistryEntry> entries) {
            this.entries = entries;
        }

        @Override
        public Optional<ToolRegistryEntry> get(String id) {
            return Optional.ofNullable(entries.get(id));
        }

        @Override
        public List<ToolRegistryEntry> listEnabledOrMcp() {
            return entries.values().stream()
                .filter(entry -> Boolean.TRUE.equals(entry.enabled) || entry.type == ToolType.MCP)
                .toList();
        }

        @Override
        public List<ToolRegistryEntry> listByType(ToolType type) {
            return entries.values().stream()
                .filter(entry -> entry.type == type)
                .toList();
        }

        @Override
        public Optional<ToolRegistryEntry> findMcpServerByName(String name) {
            return entries.values().stream()
                .filter(entry -> entry.type == ToolType.MCP && name.equals(entry.name))
                .findFirst();
        }

        @Override
        public void insert(ToolRegistryEntry entry) {
            entries.put(entry.id, entry);
        }

        @Override
        public void replace(ToolRegistryEntry entry) {
            entries.put(entry.id, entry);
        }

        @Override
        public void delete(String id) {
            entries.remove(id);
        }
    }
}
