package ai.core.server;

import ai.core.McpServerModule;
import ai.core.MultiAgentModule;
import ai.core.server.agenthub.AgentHubModule;
import ai.core.server.cataloghub.HubCatalogModule;
import ai.core.server.apimcp.mcp.McpModule;
import ai.core.server.apimcp.serviceapi.ServiceApiModule;
import ai.core.server.apitoolhub.ApiToolHubModule;
import ai.core.server.comparison.AgentVersionStoreModule;
import ai.core.server.comparison.ComparisonModule;
import ai.core.server.schedule.AgentScheduleStoreModule;
import ai.core.server.schedule.SessionScheduleStoreModule;
import ai.core.server.costalert.CostAlertModule;
import ai.core.server.hub.HubCallAuditModule;
import ai.core.server.hub.HubCallModule;
import ai.core.server.hub.HubDatasetModule;
import ai.core.server.mcphub.McpHubModule;
import ai.core.server.sandboxhub.SandboxHubModule;
import ai.core.server.skillhub.SkillHubModule;
import ai.core.server.plugin.PluginRegistryModule;
import ai.core.server.rbac.RbacModule;
import ai.core.server.replay.ReplayModule;
import core.framework.module.App;
import core.framework.module.SystemModule;
import core.framework.db.Database;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;

/**
 * @author stephen
 */
public class ServerApp extends App {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerApp.class);
    // large one-time data copies can exceed the default start budget; the canary overrides it
    private static final Duration STARTUP_TIMEOUT = Duration.ofSeconds(
        Math.max(60, Long.parseLong(System.getenv().getOrDefault("SYS_STARTUP_TIMEOUT_SECONDS", "180"))));
    @SuppressFBWarnings("MDM_RUNTIME_EXIT_OR_HALT")
    private static void halt() {
        Runtime.getRuntime().halt(1);
    }
    private volatile boolean startupCompleted;
    private Thread startupWatchdog;
    @Override
    protected void initialize() {
        // must run before any other startup hook, see StartupDependencyCheck
        onStartup(this::verifyStartupDependencies);
        loadSystemModules();
        verifyStoreMode();
        load(new PostgresModule());
        // quality policy/run storage must exist before AgentDefinitionModule binds the publish gate
        load(new AgentQualityStoreModule());
        // agent definitions are read by project attribution/session runtime during startup wiring
        load(new AgentDefinitionStoreModule());
        load(new AgentVersionStoreModule());
        load(new AgentScheduleStoreModule());
        load(new SessionScheduleStoreModule());
        load(new BackgroundTaskStoreModule());
        load(new NotificationStoreModule());
        load(new CostAlertStoreModule());
        load(new SandboxSnapshotStoreModule());
        load(new MediaJobStoreModule());
        load(new HubCallStoreModule());
        loadRunStoreModules();
        load(new AgentMemoryStoreModule());
        load(new AgentComparisonStoreModule());
        load(new WorkflowStoreModule());
        load(new ReplayStoreModule());
        load(new SpanStoreModule());
        load(new TraceStoreModule());
        // must load before ProjectAttributionModule: ProjectArtifactBinder injects ChatSessionStore eagerly
        load(new SessionStoreModule());
        // must load before ProjectAttributionModule: ProjectAttributionStore injects FileRecordStore eagerly
        load(new FileStoreModule());
        // small G2 collections are consumed by channel/session/gateway modules loaded below
        load(new SmallCollectionStoreModule());
        load(new UserStoreModule());
        load(new GatewayStoreModule());
        load(new ToolRegistryStoreModule());
        load(new SkillStoreModule());
        load(new ChannelStoreModule());
        load(new ProjectDataStoreModule());
        load(new MultiAgentModule());
        load(new ServiceApiModule());
        load(new McpServerModule());
        load(new McpModule());
        loadPlatformInfrastructure();
        loadDomainModules();
        loadTransportModules();
        // registered after all modules, so it runs as the last startup hook
        onStartup(this::markStartupCompleted);
    }

    /**
     * PostgreSQL is the only supported store. Any unsupported {@code sys.store.mode} value must fail
     * loudly instead of silently running against PostgreSQL with stale expectations.
     */
    private void verifyStoreMode() {
        var mode = property("sys.store.mode").orElse("pg");
        if (!"pg".equals(mode)) {
            throw new Error("unsupported sys.store.mode=" + mode + ", PostgreSQL is the only supported store");
        }
    }

    private void verifyStartupDependencies() {
        startStartupWatchdog();
        new StartupDependencyCheck(bean(Database.class)).verify();
    }
    /**
     * A startup hook that never returns leaves the http server up, so k8s keeps the pod ready while the
     * runtime stays partially initialized. Halt the process instead of serving traffic in that state.
     */
    private void startStartupWatchdog() {
        startupWatchdog = Thread.ofVirtual().name("startup-watchdog").start(() -> {
            try {
                Thread.sleep(STARTUP_TIMEOUT);
            } catch (InterruptedException e) {
                return;
            }
            if (!startupCompleted) {
                LOGGER.error("startup did not complete within {}, halt to avoid serving with partially initialized runtime", STARTUP_TIMEOUT);
                halt();
            }
        });
    }

    private void markStartupCompleted() {
        startupCompleted = true;
        if (startupWatchdog != null) {
            startupWatchdog.interrupt();
        }
    }

    private void loadSystemModules() {
        load(new SystemModule("sys.properties"));
        load(new LogMaskModule());
        loadProperties("agent.properties");
    }

    private void loadPlatformInfrastructure() {
        load(new SettingsModule());
        // before ObjectStorageModule: the file upload controller writes project attributions
        load(new ProjectAttributionModule());
        load(new ObjectStorageModule());
        load(new SseTransportModule());
        // gateway controllers record remote model calls into hub_calls, so the audit writer must be bound first
        load(new HubCallAuditModule());
        load(new GatewayModule());
        load(new PromptModule());
        load(new AnalyticsModule());
        load(new SandboxSnapshotModule());
        load(new SystemSettingsWebModule());
        load(new TaskModule());
        // must load before TraceModule: trace ingest services depend on ApiUserQuotaService for quota accounting
        load(new ApiUserModule());
        load(new RbacModule());
        load(new TraceModule());
        load(new ReplayModule());
        load(new MemoryModule());
        load(new MessagingInfrastructureModule());
        load(new SandboxModule());
        // after SandboxModule: reuses the agent-sandbox provider's clients for PVC and runtime management
        load(new WorkspaceModule());
        // after SandboxModule: SandboxFfmpegRunner injects SandboxService and bind() resolves eagerly
        load(new RenderModule());
        // after GatewayModule, ObjectStorageModule (FileService) and SettingsModule (SystemSettingsService)
        load(new ImageEditModule());
        load(new AuthModule());
        load(new UserModule());
        load(new ArtifactModule());
        load(new ChannelInfrastructureModule());
    }

    private void loadDomainModules() {
        // the skill quality store and rule kernel must exist before SkillModule binds the publish gate
        load(new SkillQualityStoreModule());
        load(new SkillQualityModule());
        load(new SkillModule());
        // publish gate must exist before AgentDefinitionModule binds AgentDefinitionService
        load(new QualityGateModule());
        // Skill Hub needs SkillService (catalog invalidator) — must follow SkillModule
        load(new SkillHubModule());
        // Desktop plugin registry: metadata + digest pinning; no dependency on SkillModule.
        load(new PluginRegistryModule());
        load(new GitHubModule());
        load(new AgentDefinitionModule());
        loadDatasetModules();
        load(new ToolRegistryModule());
        wireQualityGate();
        // MCP Hub needs ToolRegistryService; its schedule job keeps the hub catalog warm for SessionModule etc.
        load(new McpHubModule());
        load(new WebFoundationModule());
        // API-Tool Hub needs ToolRegistryService + HubCallAuditService (HubCallAuditModule); loads after
        // WebFoundationModule so its /api/api-tools/mcp interceptor runs inside the auth chain.
        load(new ApiToolHubModule());
        // read side of the hub call audit records (hub_calls) — follows the modules that write them
        load(new HubCallModule());
        load(new AsyncToolTaskModule());
        load(new SessionModule());
        load(new SessionShareModule());
        // Sandbox Hub serves the owning session's tools and needs AgentSessionManager (SessionModule)
        // and HubCallAuditService (HubCallAuditModule), so it follows both.
        load(new SandboxHubModule());
        // Hub dataset access for local scripts needs SessionRegistry (SessionModule) and DatasetRecordService
        // (DatasetModule), so it follows both.
        load(new HubDatasetModule());
        // Agent version comparison: needs AgentSessionManager (SessionModule), AgentDefinitionService
        // (AgentDefinitionModule) and SessionRegistry, so it loads after all three.
        load(new ComparisonModule());
        load(new BuilderToolsModule());
        load(new OpenClawModule());
        load(new PlatformApiModule());
        load(new SelfHarnessModule());
        load(new A2AModule());
        loadNotificationModules();
        loadGatewayAlertModules();
        loadPersonalModules();
        loadAgentRunnerModules();
        loadEvaluationAndGovernance();
        // Agent Hub needs ServerA2AService (A2AModule) and AgentRunService (AgentRunnerModule): core-ng
        // resolves @Inject while binding, so it must load after both.
        load(new AgentHubModule());
        // Hub Catalog composes the MCP, API-tool and agent catalogs, so it follows all three modules.
        load(new HubCatalogModule());
        load(new TriggerModule());
        loadMessagingAndAsyncModules();
        // direct desktop conversations inject AgentHubService and CommandPublisher, so they load last.
        load(new ai.core.server.conversation.ConversationModule());
        load(new SessionSchedulerModule());
        load(new ChannelModule());
        load(new WorkflowModule());
        // ProjectModule loads last: it injects AgentRunner and ToolRegistryService; bind() resolves eagerly.
        load(new ProjectModule());
    }

    private void loadPersonalModules() {
        load(new ForYouModule());
        load(new YearReviewModule());
    }

    private void loadAgentRunnerModules() {
        load(new ToolApprovalModule());
        load(new AgentRunnerModule());
    }

    private void loadNotificationModules() {
        load(new NotificationModule());
        load(new ai.core.server.agenthealth.AgentHealthModule());
    }

    private void loadRunStoreModules() {
        load(new AgentRunStoreModule());
        load(new EventStoreModule());
        load(new AsyncInvocationStoreModule());
        load(new ToolApprovalStoreModule());
    }

    private void loadMessagingAndAsyncModules() {
        load(new MessagingRuntimeModule());
        load(new AsyncInvocationModule());
        load(new EventRuntimeModule());
        load(new ToolApprovalRuntimeModule());
    }

    /** gateway overflow guardrails and alerts need the trace store, the user store and the notification pipeline */
    private void loadGatewayAlertModules() {
        load(new ai.core.server.gateway.GatewayTrafficAlertModule());
        load(new CostAlertModule());
    }

    private void loadEvaluationAndGovernance() {
        load(new EvaluationModule());
        load(new RuntimeGovernanceModule());
    }
    private void loadDatasetModules() {
        load(new DatasetModule());
        load(new KnowledgeModule());
        load(new ReportModule());
    }
    private void loadTransportModules() {
        load(new WebModule());
    }

    // the gate is bound before the tool/dataset modules exist, and runs only after all of them load
    private void wireQualityGate() {
        try {
            var toolRegistry = bean(ai.core.server.tool.ToolRegistryService.class);
            var referenceResolver = bean(ai.core.server.quality.QualityReferenceResolver.class);
            referenceResolver.setToolRegistryService(toolRegistry);
            referenceResolver.setDatasetService(bean(ai.core.server.dataset.DatasetService.class));
            var capabilityResolver = bean(ai.core.server.quality.EffectiveCapabilityResolver.class);
            capabilityResolver.setToolRegistryService(toolRegistry);
            capabilityResolver.setGatewayRoutingEngine(bean(ai.core.server.gateway.GatewayRoutingEngine.class));
            bean(ai.core.server.skill.quality.SkillQualityGate.class)
                .setDecisions(bean(ai.core.server.quality.QualityDecisionGateway.class));
        } catch (Error e) {
            // wiring tests load a subset of modules; a real missing bean is still rethrown (only the
            // explicit "not bound" error is tolerated, and the gate reports unavailable if never wired)
            if (e.getMessage() == null || !e.getMessage().contains("can not find bean")) throw e;
            LOGGER.debug("quality gate wiring skipped, module not loaded: {}", e.getMessage());
        }
    }
}
