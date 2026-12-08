package ai.core.server.sandboxhub;

import ai.core.agent.ExecutionContext;
import ai.core.api.apidefinition.ApiDefinition;
import ai.core.api.server.sandboxhub.SandboxHubGroup;
import ai.core.api.server.sandboxhub.SandboxHubToolDetail;
import ai.core.mcp.client.McpClientManager;
import ai.core.sandbox.SandboxConstants;
import ai.core.server.apimcp.serviceapi.service.ApiDefinitionService;
import ai.core.server.dataset.DatasetRecordService;
import ai.core.server.dataset.DatasetService;
import ai.core.server.dataset.tool.DatasetAccessRegistry;
import ai.core.server.dataset.tool.DatasetToolProvider;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.Dataset;
import ai.core.server.domain.DatasetPermission;
import ai.core.server.domain.DatasetType;
import ai.core.server.domain.SchemaField;
import ai.core.server.domain.SchemaFieldType;
import ai.core.server.tool.InternalApiToolLoader;
import ai.core.skill.SkillCapability;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.function.Function;
import ai.core.tool.mcp.McpToolCall;
import ai.core.tool.registry.ToolExposure;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Catalog derivation is the contract a script sees: which of the session agent's tools are callable
 * and under which name. Derived from a real {@link ToolRegistry}, so a change in provider ids or tool
 * naming breaks these tests the same way it would break a script.
 *
 * @author xander
 */
class SandboxHubCatalogTest {
    private static final String DATASET_ID = "ds1";

    private static SandboxHubGroup group(List<SandboxHubGroup> groups, String kind, String name) {
        for (var group : groups) {
            if (group.kind.equals(kind) && Optional.ofNullable(name).equals(Optional.ofNullable(group.group))) return group;
        }
        throw new AssertionError("group not found: " + kind + "/" + name + ", available: " + groups.size());
    }

    private static SandboxHubToolDetail detail(SandboxHubCatalog.Entry entry) {
        return SandboxHubCatalog.detail(entry, SandboxHubCatalog.defaultTimeoutSeconds(entry));
    }

    private static SandboxHubCatalog.Entry only(SandboxHubCatalog catalog) {
        assertEquals(1, catalog.size(), "expected exactly one catalog entry");
        return catalog.entries().getFirst();
    }

    private static SandboxHubCatalog.Entry entry(List<SandboxHubCatalog.Entry> entries, String name) {
        for (var entry : entries) {
            if (entry.name().equals(name)) return entry;
        }
        throw new AssertionError("entry not found: " + name + ", available: " + entries.size());
    }

    private static SandboxHubCatalog catalog(ToolProvider... providers) {
        var registry = new ToolRegistry();
        for (var provider : providers) {
            registry.registerProvider(provider);
        }
        var context = ExecutionContext.builder().build();
        context.setToolRegistry(registry);
        return SandboxHubCatalog.of(context);
    }

    private static ToolProvider provider(String id, ToolCall... tools) {
        var map = new LinkedHashMap<String, ToolCall>();
        for (var tool : tools) {
            map.put(tool.getName(), tool);
        }
        return new ToolProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public Map<String, ToolCall> provide() {
                return map;
            }
        };
    }

    private static ToolCall subAgentTool(String name) {
        var tool = new ToolCall() {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed(arguments);
            }

            @Override
            public boolean isSubAgent() {
                return true;
            }
        };
        tool.setName(name);
        tool.setParameters(new ArrayList<>());
        tool.setExposure(ToolExposure.DIRECT);
        return tool;
    }

    private static ToolCall tool(String name) {
        return tool(name, ToolExposure.DIRECT);
    }

    private static ToolCall tool(String name, ToolExposure exposure) {
        var tool = new ToolCall() {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed(arguments);
            }
        };
        tool.setName(name);
        tool.setDescription(name);
        tool.setParameters(new ArrayList<>());
        tool.setExposure(exposure);
        return tool;
    }

    private static McpToolCall mcpTool(String serverKey, String serverLabel, String toolName) {
        var tool = McpToolCall.builder()
                .name(toolName)
                .description("mcp tool")
                .parameters(new ArrayList<>())
                .mcpClientManager(mock(McpClientManager.class))
                .serverName(serverKey)
                .serverLabel(serverLabel)
                .build();
        tool.setExposure(ToolExposure.DIRECT);
        return tool;
    }

    private static Function apiTool(String app, String toolName) {
        var tool = Function.builder()
                .name(toolName)
                .description("api tool")
                .parameters(new ArrayList<>())
                .namespace(app)
                .sourceType("api")
                .build();
        tool.setExposure(ToolExposure.DIRECT);
        return tool;
    }

    private static DatasetToolProvider datasetProvider(DatasetService datasetService) {
        var config = new AgentDatasetConfig();
        config.datasetId = DATASET_ID;
        config.permission = DatasetPermission.WRITE;
        var registry = DatasetAccessRegistry.from(List.of(config), datasetService);
        return new DatasetToolProvider(datasetService, mock(DatasetRecordService.class), registry, "agent1", "run1");
    }

    private static Dataset sessionDataset() {
        var dataset = new Dataset();
        dataset.id = DATASET_ID;
        dataset.name = "menu-state";
        dataset.type = DatasetType.SESSION;
        dataset.description = "菜单发布状态";
        var field = new SchemaField();
        field.name = "menuItems";
        field.type = SchemaFieldType.STRING;
        dataset.schema = List.of(field);
        return dataset;
    }

    @Test
    void skillCapabilitiesAreMergedWithoutEnteringToolRegistry() {
        var registry = new ToolRegistry();
        var context = ExecutionContext.builder().build();
        context.setToolRegistry(registry);
        var tool = tool("run_query");
        context.setSkillCapabilities(List.of(new SkillCapability("skill-1", "Admin/analytics", "mcp",
                "mcp:analytics:run_query", "analytics/run_query", "analytics", tool)));

        var catalog = SandboxHubCatalog.of(context);
        var entry = only(catalog);

        assertEquals("mcp", entry.kind());
        assertEquals("analytics", entry.group());
        assertEquals("analytics/run_query", entry.path());
        assertEquals("mcp:analytics:run_query", entry.refId());
        assertEquals("skill", entry.exposure());
        assertTrue(entry.callable());
        assertTrue(registry.getToolCalls().isEmpty());
    }

    @Test
    void mcpToolKeepsServerScopeInRefAndScriptName() {
        var catalog = catalog(provider("mcp:menu-hub", tool("search")));

        var entry = only(catalog);

        assertEquals("mcp", entry.kind());
        assertEquals("menu-hub", entry.group());
        assertEquals("menu-hub/search", entry.path());
        assertEquals("mcp:menu-hub:search", entry.refId());
        assertEquals("menu_hub_search", entry.name());
        assertTrue(entry.callable());
        assertEquals("direct", detail(entry).exposure);
    }

    @Test
    void serverSlugPrefixIsStrippedFromMcpToolName() {
        var catalog = catalog(provider("mcp:menu-hub", tool("menu_hub_search")));

        var entry = only(catalog);

        assertEquals("mcp:menu-hub:search", entry.refId());
        assertEquals("menu_hub_search", entry.name());
    }

    @Test
    void mcpToolKeepsServerGroupingWhenLoadedUnderAGenericProvider() {
        var catalog = catalog(provider("count", mcpTool("507f1f77bcf86cd799439011", "google-gbp", "list_locations")));

        var entry = only(catalog);

        assertEquals("mcp", entry.kind());
        assertEquals("google-gbp", entry.group());
        assertEquals("google-gbp/list_locations", entry.path());
        assertEquals("mcp:google-gbp:list_locations", entry.refId());
        assertEquals("google_gbp_list_locations", entry.name());
        assertEquals(1, catalog.groups().size());
        assertEquals(1, group(catalog.groups(), "mcp", "google-gbp").count);
    }

    @Test
    void mcpToolLoadedUnderAGenericProviderStillStripsTheSlugPrefix() {
        var catalog = catalog(provider("list_locations", mcpTool("gbp-id", "google-gbp", "google_gbp_list_locations")));

        var entry = only(catalog);

        assertEquals("mcp:google-gbp:list_locations", entry.refId());
        assertEquals("google_gbp_list_locations", entry.name());
    }

    @Test
    void apiToolKeepsAppGroupingWhenLoadedUnderAGenericProvider() {
        var catalog = catalog(provider("menu_api_menu_search", apiTool("menu-api", "menu_api_menu_search")));

        var entry = only(catalog);

        assertEquals("api", entry.kind());
        assertEquals("menu-api", entry.group());
        assertEquals("menu-api/menu_api_menu_search", entry.path());
        assertEquals("menu-api/menu_api_menu_search", entry.refId());
    }

    @Test
    void apiOperationRefBecomesServicePath() {
        var catalog = catalog(provider("api-tools:api-operation:menu-api:menu:search", tool("menu_api_menu_search")));

        var entry = only(catalog);

        assertEquals("api", entry.kind());
        assertEquals("menu-api", entry.group());
        assertEquals("menu-api/menu/search", entry.refId());
        assertEquals("menu_api_menu_search", entry.name());
    }

    @Test
    void apiAppRefIsGroupedByApp() {
        var catalog = catalog(provider("api-tools:api-app:menu-api", tool("menu_api")));

        var entry = only(catalog);

        assertEquals("api", entry.kind());
        assertEquals("menu-api", entry.group());
        assertEquals("menu-api", entry.refId());
    }

    @Test
    void apiServiceRefExposesEveryOperationUnderTheService() {
        var catalog = catalog(provider(
                "api-tools:api-service:operation-assistant-api:InfluencerOutreachOperationWebService",
                tool("operation_assistant_api_InfluencerOutreachOperationWebService_searchPlatformInfluencer"),
                tool("operation_assistant_api_InfluencerOutreachOperationWebService_enrichAndPrescreen"),
                tool("operation_assistant_api_InfluencerOutreachOperationWebService_vetting")));

        assertEquals(3, catalog.size());
        var search = entry(catalog.entries(), "operation_assistant_api_InfluencerOutreachOperationWebService_searchPlatformInfluencer");
        var enrich = entry(catalog.entries(), "operation_assistant_api_InfluencerOutreachOperationWebService_enrichAndPrescreen");
        var vet = entry(catalog.entries(), "operation_assistant_api_InfluencerOutreachOperationWebService_vetting");

        assertEquals("operation-assistant-api", search.group());
        assertEquals("operation-assistant-api/InfluencerOutreachOperationWebService/searchPlatformInfluencer", search.path());
        assertEquals("operation-assistant-api/InfluencerOutreachOperationWebService/enrichAndPrescreen", enrich.path());
        assertEquals("operation-assistant-api/InfluencerOutreachOperationWebService/vetting", vet.path());
        assertEquals(3, group(catalog.groups(), "api", "operation-assistant-api").count);
    }

    @Test
    void loadedApiServiceAndAppToolsKeepCanonicalAppServiceOperationPath() {
        var def = new ApiDefinition();
        def.app = "operation-assistant-api";
        def.baseUrl = "http://operation-assistant-api.uat:8080";
        def.types = List.of();
        var outreach = new ApiDefinition.Service();
        outreach.name = "InfluencerOutreachOperationWebService";
        var op1 = new ApiDefinition.Operation();
        op1.name = "enrichAndPrescreen";
        op1.method = "PUT";
        op1.path = "/influencer/campaign/:id/enrich-and-prescreen";
        var op2 = new ApiDefinition.Operation();
        op2.name = "vetting";
        op2.method = "PUT";
        op2.path = "/influencer/campaign/:id/vetting";
        outreach.operations = List.of(op1, op2);

        var brand = new ApiDefinition.Service();
        brand.name = "BrandSiteOperationWebService";
        var op3 = new ApiDefinition.Operation();
        op3.name = "get";
        op3.method = "GET";
        op3.path = "/brand-site/:id";
        brand.operations = List.of(op3);
        def.services = List.of(outreach, brand);

        var apiDefinitionService = mock(ApiDefinitionService.class);
        when(apiDefinitionService.loadAll()).thenReturn(List.of(def));
        var loader = new InternalApiToolLoader(apiDefinitionService);

        var serviceTools = loader.loadByToolId("api-service:operation-assistant-api:InfluencerOutreachOperationWebService");
        var serviceCatalog = catalog(provider(
                "api-tools:api-service:operation-assistant-api:InfluencerOutreachOperationWebService",
                serviceTools.toArray(ToolCall[]::new)));
        assertEquals(2, serviceCatalog.size());
        assertEquals("operation-assistant-api/InfluencerOutreachOperationWebService/enrichAndPrescreen",
                entry(serviceCatalog.entries(), "operation_assistant_api_InfluencerOutreachOperationWebService_enrichAndPrescreen").path());
        assertEquals("operation-assistant-api/InfluencerOutreachOperationWebService/vetting",
                entry(serviceCatalog.entries(), "operation_assistant_api_InfluencerOutreachOperationWebService_vetting").path());

        // Whole api-app mount and generic provider fallback must both preserve app/service/operation
        var appTools = loader.loadByToolId("api-app:operation-assistant-api");
        var appCatalog = catalog(provider("api-tools:api-app:operation-assistant-api", appTools.toArray(ToolCall[]::new)));
        assertEquals(3, appCatalog.size());
        assertEquals("operation-assistant-api/BrandSiteOperationWebService/get",
                entry(appCatalog.entries(), "operation_assistant_api_BrandSiteOperationWebService_get").path());

        var genericCatalog = catalog(provider("dynamic", appTools.toArray(ToolCall[]::new)));
        assertEquals(3, genericCatalog.size());
        assertEquals("operation-assistant-api/InfluencerOutreachOperationWebService/vetting",
                entry(genericCatalog.entries(), "operation_assistant_api_InfluencerOutreachOperationWebService_vetting").path());
    }

    @Test
    void llmCallDefinitionIsNamedAfterItsTool() {
        var catalog = catalog(provider("llm-call:def1", tool("image_recognition")));

        var entry = only(catalog);

        assertEquals("llm_call", entry.kind());
        assertEquals("image_recognition", entry.refId());
        assertEquals("image_recognition", entry.name());
        assertNull(entry.group());
    }

    @Test
    void builtinToolWithoutProviderPrefixKeepsItsName() {
        var catalog = catalog(provider(ToolProvider.BUILTIN_WEB, tool("web_search")));

        var entry = only(catalog);

        assertEquals("builtin", entry.kind());
        assertEquals("web_search", entry.refId());
        assertNull(entry.group());
    }

    @Test
    void subAgentGetsAgentKindAndLongDefaultTimeout() {
        var catalog = catalog(provider(ToolProvider.BUILTIN, subAgentTool("menu_agent")));

        var entry = only(catalog);

        assertEquals("agent", entry.kind());
        assertEquals(SandboxHubCatalog.AGENT_TIMEOUT_SECONDS, SandboxHubCatalog.defaultTimeoutSeconds(entry));
    }

    @Test
    void deferredToolsStayCallableAndHiddenOnesDoNot() {
        var catalog = catalog(provider(ToolProvider.BUILTIN, tool("deferred_tool", ToolExposure.DEFERRED),
                tool("hidden_tool", ToolExposure.HIDDEN), tool("activate_tools")));

        assertTrue(entry(catalog.entries(), "deferred_tool").callable());
        assertFalse(entry(catalog.entries(), "hidden_tool").callable());
        assertFalse(entry(catalog.entries(), "activate_tools").callable());
        assertEquals("hidden", detail(entry(catalog.entries(), "hidden_tool")).exposure);
    }

    @Test
    void interceptedToolsNeverReachTheScript() {
        var intercepted = SandboxConstants.INTERCEPTED_TOOLS.iterator().next();
        var catalog = catalog(provider(ToolProvider.BUILTIN, tool(intercepted), tool("web_search")));

        assertNull(catalog.find(intercepted), intercepted);
        assertEquals(1, catalog.size());
    }

    @Test
    void findAcceptsScriptNameAndRawToolName() {
        var catalog = catalog(provider("mcp:menu-hub", tool("search")));

        assertEquals("mcp:menu-hub:search", catalog.find("menu_hub_search").refId());
        assertEquals("mcp:menu-hub:search", catalog.find("search").refId());
        assertNull(catalog.find("missing"));
    }

    @Test
    void groupsCountOneEntryPerKindAndGroup() {
        var catalog = catalog(provider("mcp:menu-hub", tool("search"), tool("get_menu")),
                provider(ToolProvider.BUILTIN_WEB, tool("web_search")));

        var groups = catalog.groups();

        assertEquals(2, groups.size());
        assertEquals(2, group(groups, "mcp", "menu-hub").count);
        assertEquals(1, group(groups, "builtin", null).count);
    }

    @Test
    void contextWithoutRegistryYieldsEmptyCatalog() {
        assertEquals(0, SandboxHubCatalog.of(ExecutionContext.empty()).size());
    }

    @Test
    void announcesTheDatasetsOfTheDatasetProvider() {
        var datasetService = mock(DatasetService.class);
        when(datasetService.get(DATASET_ID)).thenReturn(sessionDataset());

        var datasets = catalog(datasetProvider(datasetService)).datasets();

        assertEquals(1, datasets.size());
        assertEquals(DATASET_ID, datasets.getFirst().datasetId);
        assertEquals("menu-state", datasets.getFirst().name);
        assertEquals("SESSION", datasets.getFirst().type);
        assertEquals("WRITE", datasets.getFirst().permission);
        assertEquals("菜单发布状态", datasets.getFirst().description);
        assertEquals("menuItems", datasets.getFirst().schema.getFirst().name);
        assertEquals("STRING", datasets.getFirst().schema.getFirst().type);
    }

    @Test
    void announcesNoDatasetsWithoutADatasetProvider() {
        assertEquals(List.of(), catalog(provider("mcp:menu-hub", tool("search"))).datasets());
    }

    @Test
    void announcesNoDatasetsForASessionWithoutBindings() {
        var datasetService = mock(DatasetService.class);

        var datasets = catalog(new DatasetToolProvider(datasetService, mock(DatasetRecordService.class),
                DatasetAccessRegistry.from(null, datasetService), "agent1", "run1")).datasets();

        assertEquals(List.of(), datasets);
    }
}
