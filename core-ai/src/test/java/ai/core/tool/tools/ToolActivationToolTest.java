package ai.core.tool.tools;

import ai.core.agent.internal.AgentHelper;
import ai.core.mcp.client.McpClientManager;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.mcp.McpToolCall;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolExposure;
import ai.core.tool.registry.ToolRegistryFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Tests for ToolActivationTool — the progressive tool disclosure mechanism.
 * <p>
 * Two modes based on tool count:
 * <ul>
 *   <li><b>Catalog mode</b> (&le; 30 discoverable tools): deterministic static list in description, LLM picks directly</li>
 *   <li><b>Search mode</b> (&gt; 30): LLM searches by keyword first, then activates from results</li>
 * </ul>
 *
 * @author stephen
 */
class ToolActivationToolTest {
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolActivationToolTest.class);

    private static ToolCall createTool(String name, String description, boolean discoverable) {
        return new StubTool(name, description, discoverable, null);
    }

    private static ToolCall createDeferredTool(String name, String description) {
        return new StubTool(name, description, false, ToolExposure.DEFERRED);
    }

    private static ToolCall createHiddenTool(String name, String description) {
        return new StubTool(name, description, false, ToolExposure.HIDDEN);
    }

    private static List<ToolCall> buildLargeToolList(int targetCount) {
        var services = List.of("user_service", "order_service", "payment_service",
                "inventory_service", "notification_service", "auth_service",
                "report_service", "analytics_service", "shipping_service", "billing_service");
        var operations = List.of(
                new String[]{"list", "List all %s records"},
                new String[]{"create", "Create a new %s record"},
                new String[]{"update", "Update an existing %s record"},
                new String[]{"delete", "Delete a %s record"},
                new String[]{"get", "Get a single %s by ID"});

        var tools = new ArrayList<ToolCall>();
        for (var service : services) {
            for (var op : operations) {
                if (tools.size() >= targetCount) break;
                var domain = service.replace("_service", "");
                tools.add(createTool(
                        service + "_" + op[0],
                        String.format(op[1], domain) + " via " + service + " API. Handles " + domain + " inventory and management.",
                        true));
            }
            if (tools.size() >= targetCount) break;
        }
        return tools;
    }

    private List<ToolCall> allToolCalls;
    private ToolCall coreReadFile;

    @BeforeEach
    void setUp() {
        coreReadFile = createTool("read_file", "Read content from a file", false);
        var coreWriteFile = createTool("write_file", "Write content to a file", false);
        var discoverablePostgres = createTool("postgres_query", "Execute SQL queries against PostgreSQL database", true);
        var discoverableMysql = createTool("mysql_connect", "Connect to MySQL database and run queries", true);
        var discoverableRedis = createTool("redis_client", "Redis key-value store operations", true);
        allToolCalls = new ArrayList<>(List.of(coreReadFile, coreWriteFile, discoverablePostgres, discoverableMysql, discoverableRedis));
    }

    @Test
    void catalogModeShouldListDiscoverableToolsDeterministicallySorted() {
        for (var tool : allToolCalls) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(allToolCalls).build();
        var desc = activationTool.getDescription();
        LOGGER.info("Catalog mode description:\n{}", desc);

        assertTrue(desc.contains("postgres_query"));
        assertTrue(desc.contains("mysql_connect"));
        assertTrue(desc.contains("redis_client"));
        assertFalse(desc.contains("read_file"));
        assertTrue(desc.indexOf("mysql_connect") < desc.indexOf("postgres_query"));
        assertTrue(desc.indexOf("postgres_query") < desc.indexOf("redis_client"));
    }

    @Test
    void catalogModeShouldTruncateLongDescriptions() {
        var tools = new ArrayList<ToolCall>();
        tools.add(createTool("verbose_tool", "A".repeat(200), true));
        var catalog = ToolActivationTool.buildCatalogDescription(tools);

        assertTrue(catalog.contains("..."));
        assertFalse(catalog.contains("A".repeat(200)));
    }

    @Test
    void catalogModeDescriptionShouldStayStaticAfterActivationForPromptCacheStability() {
        for (var tool : allToolCalls) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(allToolCalls).build();

        var descBefore = activationTool.getDescription();
        assertTrue(descBefore.contains("postgres_query"));

        var firstActivation = activationTool.execute("{\"tool_names\": [\"postgres_query\"]}");
        assertTrue(firstActivation.isCompleted());
        assertTrue(firstActivation.getResult().contains("Activated tools: postgres_query"));

        var descAfter = activationTool.getDescription();
        assertEquals(descBefore, descAfter);

        var searchAfter = activationTool.execute("{\"query\": \"postgres\"}");
        assertTrue(searchAfter.isCompleted());
        assertTrue(searchAfter.getResult().contains("No tools found"));

        var mixedActivation = activationTool.execute("{\"tool_names\": [\"redis_client\", \"postgres_query\", \"missing_tool\"]}");
        assertTrue(mixedActivation.isCompleted());
        assertTrue(mixedActivation.getResult().contains("Activated tools: redis_client"));
        assertTrue(mixedActivation.getResult().contains("Already active: postgres_query."));
        assertTrue(mixedActivation.getResult().contains("Tools not found: missing_tool"));
        assertEquals(descBefore, activationTool.getDescription());
    }

    @Test
    void searchModeShouldBeEnabledWhenToolCountExceedsThreshold() {
        var tools = buildLargeToolList(ToolActivationTool.CATALOG_MODE_THRESHOLD + 10);
        var activationTool = ToolActivationTool.builder().allToolCalls(tools).build();

        var desc = activationTool.getDescription();
        LOGGER.info("Search mode description:\n{}", desc);
        assertTrue(desc.contains("Search"));
        assertFalse(desc.contains("tool_0:"));
    }

    @Test
    void searchShouldMatchByName() {
        var tools = buildLargeToolList(ToolActivationTool.CATALOG_MODE_THRESHOLD + 10);
        for (var tool : tools) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(tools).build();

        var result = activationTool.execute("{\"query\": \"order\"}");
        LOGGER.info("Search by name result:\n{}", result.getResult());
        assertTrue(result.isCompleted());
        assertTrue(result.getResult().contains("order_service"));
    }

    @Test
    void searchShouldMatchByDescription() {
        var tools = buildLargeToolList(ToolActivationTool.CATALOG_MODE_THRESHOLD + 10);
        for (var tool : tools) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(tools).build();

        var result = activationTool.execute("{\"query\": \"inventory\"}");
        LOGGER.info("Search by description result:\n{}", result.getResult());
        assertTrue(result.isCompleted());
        assertTrue(result.getResult().contains("inventory"));
    }

    @Test
    void searchKeepsOrSemanticsAcrossMultipleKeywords() {
        var tools = buildLargeToolList(ToolActivationTool.CATALOG_MODE_THRESHOLD + 10);
        for (var tool : tools) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(tools).build();

        var result = activationTool.execute("{\"query\": \"order inventory\"}");
        LOGGER.info("Multi-keyword search result:\n{}", result.getResult());
        assertTrue(result.isCompleted());
        assertTrue(result.getResult().contains("order_service_create"), "tool matching only 'order' must be returned");
        assertTrue(result.getResult().contains("auth_service_list"), "tool matching only 'inventory' must be returned (OR)");
    }

    @Test
    void searchShouldMatchByMcpServerLabel() {
        var manager = mock(McpClientManager.class);
        var githubTool = McpToolCall.builder()
                .name("create_issue")
                .description("Open a new tracking ticket")
                .mcpClientManager(manager)
                .serverName("srv-opaque-1")
                .serverLabel("github")
                .exposure(ToolExposure.DEFERRED)
                .build();
        var jiraTool = McpToolCall.builder()
                .name("create_ticket")
                .description("Open a new tracking ticket")
                .mcpClientManager(manager)
                .serverName("srv-opaque-2")
                .serverLabel("jira")
                .exposure(ToolExposure.DEFERRED)
                .build();
        var descOnlyTool = createDeferredTool("misc_helper", "Works with github repositories");

        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(ListToolProvider.of("mcp-deferred", List.of(descOnlyTool, jiraTool, githubTool)));
        var activationTool = ToolActivationTool.builder().toolRegistry(registry).build();

        var result = activationTool.execute("{\"query\": \"github\"}");
        assertTrue(result.isCompleted());
        assertTrue(result.getResult().contains("create_issue"));
        assertFalse(result.getResult().contains("create_ticket"));
        assertTrue(result.getResult().indexOf("create_issue") < result.getResult().indexOf("misc_helper"));
    }

    @Test
    void searchThenActivateShouldWork() {
        var tools = buildLargeToolList(ToolActivationTool.CATALOG_MODE_THRESHOLD + 10);
        for (var tool : tools) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(tools).build();
        tools.add(activationTool);

        var searchResult = activationTool.execute("{\"query\": \"order\"}");
        assertTrue(searchResult.isCompleted());

        var activateResult = activationTool.execute("{\"tool_names\": [\"order_service_list\"]}");
        LOGGER.info("Activate after search: {}", activateResult.getResult());
        assertTrue(activateResult.getResult().contains("Activated tools: order_service_list"));

        var visible = AgentHelper.toReqTools(tools);
        assertTrue(visible.stream().anyMatch(t -> "order_service_list".equals(t.function.name)));
    }

    @Test
    void searchNoMatchShouldReturnEmptyMessage() {
        var tools = buildLargeToolList(ToolActivationTool.CATALOG_MODE_THRESHOLD + 10);
        var activationTool = ToolActivationTool.builder().allToolCalls(tools).build();

        var result = activationTool.execute("{\"query\": \"xyznonexistent\"}");
        assertTrue(result.getResult().contains("No tools found"));
    }

    @Test
    void activateShouldMakeDiscoverableToolVisible() {
        for (var tool : allToolCalls) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(allToolCalls).build();
        allToolCalls.add(activationTool);

        var visibleBefore = AgentHelper.toReqTools(allToolCalls);
        assertEquals(3, visibleBefore.size());

        activationTool.execute("{\"tool_names\": [\"postgres_query\", \"redis_client\"]}");

        var visibleAfter = AgentHelper.toReqTools(allToolCalls);
        assertEquals(5, visibleAfter.size());
        var names = visibleAfter.stream().map(t -> t.function.name).toList();
        assertTrue(names.contains("postgres_query"));
        assertTrue(names.contains("redis_client"));
        assertFalse(names.contains("mysql_connect"));
    }

    @Test
    void deferredExposureWithoutLlmVisibleFalseShouldBeDiscoveredAndActivated() {
        var deferredTool = createDeferredTool("warehouse_sql", "Run analytics SQL queries");
        assertTrue(deferredTool.isLlmVisible());
        assertFalse(deferredTool.isDiscoverable());
        assertEquals(ToolExposure.DEFERRED, deferredTool.getExposure());

        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(ListToolProvider.of("analytics", List.of(coreReadFile, deferredTool)));
        var activationTool = ToolActivationTool.builder().toolRegistry(registry).build();
        registry.registerProvider(ListToolProvider.of(ToolActivationTool.TOOL_NAME, List.of(activationTool)));

        var initialDefs = registry.materialize().definitions().stream().map(t -> t.function.name).toList();
        assertFalse(initialDefs.contains("warehouse_sql"));
        assertTrue(initialDefs.contains(ToolActivationTool.TOOL_NAME));
        assertTrue(activationTool.getDescription().contains("warehouse_sql"));

        var searchBefore = activationTool.execute("{\"query\": \"analytics\"}");
        assertTrue(searchBefore.isCompleted());
        assertTrue(searchBefore.getResult().contains("warehouse_sql"));

        var descBefore = activationTool.getDescription();
        var activateResult = activationTool.execute("{\"tool_names\": [\"warehouse_sql\"]}");
        assertTrue(activateResult.isCompleted());
        assertTrue(activateResult.getResult().contains("Activated tools: warehouse_sql"));
        assertEquals(ToolExposure.DIRECT, deferredTool.getExposure());
        assertTrue(deferredTool.isLlmVisible());
        assertEquals(descBefore, activationTool.getDescription());

        var afterDefs = registry.materialize().definitions().stream().map(t -> t.function.name).toList();
        assertTrue(afterDefs.contains("warehouse_sql"));

        var searchAfter = activationTool.execute("{\"query\": \"analytics\"}");
        assertTrue(searchAfter.getResult().contains("No tools found"));

        var secondActivate = activationTool.execute("{\"tool_names\": [\"warehouse_sql\"]}");
        assertTrue(secondActivate.isCompleted());
        assertTrue(secondActivate.getResult().contains("Already active: warehouse_sql."));
    }

    @Test
    void hiddenToolsShouldNeverBeDiscoveredOrActivated() {
        var hiddenTool = createHiddenTool("internal_audit", "Internal audit hook");
        var deferredTool = createDeferredTool("public_report", "Generate report");

        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(ListToolProvider.of("mixed", List.of(hiddenTool, deferredTool)));
        var activationTool = ToolActivationTool.builder().toolRegistry(registry).build();

        assertFalse(activationTool.getDescription().contains("internal_audit"));
        assertTrue(activationTool.getDescription().contains("public_report"));

        var searchResult = activationTool.execute("{\"query\": \"audit\"}");
        assertTrue(searchResult.getResult().contains("No tools found"));

        var activateResult = activationTool.execute("{\"tool_names\": [\"internal_audit\"]}");
        assertTrue(activateResult.getResult().contains("Tools not found: internal_audit"));
        assertEquals(ToolExposure.HIDDEN, hiddenTool.getExposure());
    }

    @Test
    void activateIdempotent() {
        for (var tool : allToolCalls) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(allToolCalls).build();

        activationTool.execute("{\"tool_names\": [\"postgres_query\"]}");
        var result = activationTool.execute("{\"tool_names\": [\"postgres_query\"]}");
        assertTrue(result.isCompleted());
        assertTrue(result.getResult().contains("Already active: postgres_query."));
    }

    @Test
    void activateNonexistentShouldReportNotFound() {
        var activationTool = ToolActivationTool.builder().allToolCalls(allToolCalls).build();
        var result = activationTool.execute("{\"tool_names\": [\"nonexistent_tool\"]}");
        assertTrue(result.getResult().contains("not found"));
    }

    @Test
    void coreToolsShouldNeverBeAffected() {
        for (var tool : allToolCalls) {
            if (tool.isDiscoverable()) tool.setLlmVisible(Boolean.FALSE);
        }
        var activationTool = ToolActivationTool.builder().allToolCalls(allToolCalls).build();

        var result = activationTool.execute("{\"tool_names\": [\"read_file\"]}");
        assertTrue(result.getResult().contains("not found"));
        assertTrue(coreReadFile.isLlmVisible());
    }

    @Test
    void noParamsShouldFail() {
        var activationTool = ToolActivationTool.builder().allToolCalls(allToolCalls).build();
        var result = activationTool.execute("{\"tool_names\": []}");
        assertTrue(result.isFailed());
    }

    private static final class StubTool extends ToolCall {
        StubTool(String name, String description, boolean discoverable, ToolExposure exposure) {
            setName(name);
            setDescription(description);
            setParameters(List.of());
            setDiscoverable(discoverable);
            if (exposure != null) {
                setExposure(exposure);
            }
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("executed " + getName());
        }
    }
}
