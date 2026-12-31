package ai.core.cli.acp;

import ai.core.agent.Agent;
import ai.core.bootstrap.AgentBootstrap;
import ai.core.bootstrap.BootstrapResult;
import ai.core.bootstrap.PropertiesFileSource;
import ai.core.cli.CliAppHelper;
import ai.core.agent.subagent.SubagentModelResolver;
import ai.core.cli.agent.CliAgent;
import ai.core.cli.agent.CliSubagentModelResolver;
import ai.core.cli.agent.CliToolPolicy;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.auth.RuntimeAuthConfig;
import ai.core.cli.helper.HelperConfigStore;
import ai.core.cli.hook.ScriptHookLifecycle;
import ai.core.cli.log.CliLogger;
import ai.core.cli.memory.SessionCloseExtractor;
import ai.core.cli.media.MediaModelCatalog;
import ai.core.cli.a2a.A2ARemoteAgentConfig;
import ai.core.cli.a2a.A2ARemoteAgentConfigLoader;
import ai.core.cli.a2a.A2ARemoteServerConfig;
import ai.core.cli.appserver.Housekeeping;
import ai.core.cli.appserver.ProtectedWorkspacePermissionStore;
import ai.core.cli.appserver.WorkspaceDirs;
import ai.core.cli.utils.PathUtils;
import ai.core.context.CompressionConfig;
import ai.core.cli.config.LlmProviderStore;
import ai.core.cli.config.ProviderWiring;
import ai.core.mcp.client.McpClientManager;
import ai.core.mcp.client.McpClientManagerRegistry;
import ai.core.media.MediaProvider;
import ai.core.session.FileSessionPersistence;
import ai.core.session.SessionLock;
import com.agentclientprotocol.sdk.agent.AcpAgent;
import com.agentclientprotocol.sdk.agent.AcpSyncAgent;
import com.agentclientprotocol.sdk.agent.SyncPromptContext;
import com.agentclientprotocol.sdk.agent.transport.StdioAcpAgentTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static com.agentclientprotocol.sdk.spec.AcpSchema.AvailableCommand;
import static com.agentclientprotocol.sdk.spec.AcpSchema.AvailableCommandInput;
import static com.agentclientprotocol.sdk.spec.AcpSchema.AvailableCommandsUpdate;

/**
 * ACP (Agent Client Protocol) agent runner — bridges ACP stdio transport
 * to the core-ai Agent.
 */
public class AcpAgentRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger(AcpAgentRunner.class);

    private static void registerMcpLoadingListener() {
        McpClientManagerRegistry.addCreationListener(manager ->
                manager.addListener((serverName, oldState, newState) -> {
                    if (newState == McpClientManager.ConnectionState.CONNECTING) {
                        LOGGER.info("Loading MCP server: {}", serverName);
                    } else if (newState == McpClientManager.ConnectionState.CONNECTED) {
                        LOGGER.info("MCP server loaded: {}", serverName);
                    } else if (newState == McpClientManager.ConnectionState.FAILED) {
                        LOGGER.warn("MCP server failed: {}", serverName);
                    }
                })
        );
    }

    private final Path configFile;
    private final String modelOverride;
    private final boolean autoApproveAll;
    private final Path workspace;
    private final Path sessionsDir;
    private final AcpSlashCommandHandler slashCommands;
    private final Map<String, AcpSession> sessions = new ConcurrentHashMap<>();
    private final AtomicReference<AcpSyncAgent> acpAgentRef = new AtomicReference<>();
    private SubagentModelResolver subagentModelResolver;

    public AcpAgentRunner(Path configFile, String modelOverride, boolean autoApproveAll, Path workspace) {
        this.configFile = configFile != null ? configFile : PathUtils.DEFAULT_CONFIG;
        this.modelOverride = modelOverride;
        this.autoApproveAll = autoApproveAll;
        this.workspace = workspace != null ? workspace.toAbsolutePath() : Paths.get("").toAbsolutePath();
        this.sessionsDir = WorkspaceDirs.ensure(this.workspace);
        Housekeeping.run(sessionsDir);
        this.slashCommands = new AcpSlashCommandHandler(this.workspace);
    }

    /**
     * Returns the list of available slash commands for ACP client autocomplete.
     */
    public List<AcpSlashCommandHandler.CommandInfo> getSlashCommands() {
        return slashCommands.listCommands();
    }

    /**
     * Runs the ACP agent: initializes core-ai infrastructure, sets up stdio transport,
     * and blocks until the transport closes.
     */
    public void run() {
        System.setProperty("core.appName", "core-ai-cli");
        System.setProperty("user.dir", workspace.toString());

        var props = PropertiesFileSource.fromFile(configFile);
        CliAppHelper.mergeWorkspaceConfig(props, workspace);
        CliAppHelper.injectLiteLLMFallback(props);
        var bootstrap = new AgentBootstrap(props);
        registerMcpLoadingListener();
        var result = bootstrap.initialize();
        LOGGER.info("ACP agent bootstrap initialized");
        var providerStore = LlmProviderStore.load();
        ProviderWiring.apply(providerStore, result, props);
        this.subagentModelResolver = CliSubagentModelResolver.create(props, result.llmProviders, providerStore);

        registerAuthListener(result);
        CliAppHelper.configureInlineImages(result, props);
        ProviderWiring.applyDefault(providerStore, result.llmProviders, props);

        var imageMediaProvider = CliAppHelper.imageMediaProvider(props);
        var videoMediaProvider = CliAppHelper.videoMediaProvider(props);
        var ctx = new AgentContext(result,
                props.property("agent.memory.enabled").map(Boolean::parseBoolean).orElse(Boolean.TRUE),
                props.property("agent.memory.daily.logs.enabled").map(Boolean::parseBoolean).orElse(Boolean.FALSE),
                props.property("agent.coding.enabled").map(Boolean::parseBoolean).orElse(Boolean.FALSE),
                props.property("agent.max.turn").map(Integer::parseInt).orElse(100),
                A2ARemoteAgentConfigLoader.load(props),
                A2ARemoteAgentConfigLoader.loadServers(props),
                CliAppHelper.sharedMediaProvider(props),
                imageMediaProvider,
                videoMediaProvider,
                props.property("media.image.model").orElse(null),
                props.property("media.video.model").orElse(null),
                props.property("media.image.edit.model").orElse(null),
                CliAppHelper.compressionConfig(props),
                CliAppHelper.mediaModelCatalog(imageMediaProvider, videoMediaProvider, AuthConfig.load()),
                CliToolPolicy.disabledTools(props));
        var prompts = new AcpPromptHandler(slashCommands, result.llmProviders);
        var agent = buildAgent(ctx, prompts);
        acpAgentRef.set(agent);
        LOGGER.info("ACP agent starting...");
        agent.run();
        LOGGER.info("ACP agent terminated");

        closeSessions(ctx, prompts);
        ScriptHookLifecycle.fireSessionStopHooks(workspace);
    }

    private void closeSessions(AgentContext ctx, AcpPromptHandler prompts) {
        sessions.values().forEach(acpSession -> {
            acpSession.prompts().close();
            acpSession.recorder().interruptForClose();
        });
        sessions.values().forEach(acpSession -> {
            prompts.save(acpSession);
            if (ctx.memoryEnabled) {
                SessionCloseExtractor.onSessionClose(acpSession.agent(), workspace, ctx.memoryEnabled, ctx.dailyLogsEnabled, null);
            }
            acpSession.recorder().close();
            acpSession.lock().close();
        });
    }

    @SuppressWarnings("unchecked")
    private AcpSyncAgent buildAgent(AgentContext ctx, AcpPromptHandler prompts) {
        var transport = new StdioAcpAgentTransport();
        return AcpAgent.sync(transport)
                .initializeHandler(req -> {
                    LOGGER.info("ACP client initialized: protocolVersion={}", req.protocolVersion());
                    var caps = new AcpSchema.AgentCapabilities(
                            Boolean.TRUE,
                            new AcpSchema.McpCapabilities(),
                            new AcpSchema.PromptCapabilities());
                    return AcpSchema.InitializeResponse.ok(caps);
                })
                .newSessionHandler(req -> {
                    var response = handleNewSession(req, ctx);
                    broadcastAvailableCommands(response.sessionId());
                    return response;
                })
                .loadSessionHandler(req -> {
                    var response = handleLoadSession(req, ctx);
                    broadcastAvailableCommands(req.sessionId());
                    return response;
                })
                .promptHandler((req, promptCtx) -> handlePrompt(req, promptCtx, prompts))
                .cancelHandler(notification -> {
                    var acpSession = sessions.get(notification.sessionId());
                    if (acpSession != null) {
                        LOGGER.info("ACP cancel: session={}", notification.sessionId());
                        acpSession.prompts().stop();
                    }
                })
                .build();
    }

    private AcpSchema.NewSessionResponse handleNewSession(AcpSchema.NewSessionRequest req, AgentContext ctx) {
        Path effectiveWorkspace = req.cwd() != null && !req.cwd().isBlank()
                ? Path.of(req.cwd())
                : workspace;
        String sessionId = CliAppHelper.defaultSessionId("acp-");
        LOGGER.info("ACP newSession: id={}, cwd={}", sessionId, effectiveWorkspace);
        sessions.put(sessionId, createAcpSession(sessionId, effectiveWorkspace, ctx, false));
        return new AcpSchema.NewSessionResponse(sessionId, null, null);
    }

    private AcpSchema.LoadSessionResponse handleLoadSession(AcpSchema.LoadSessionRequest req, AgentContext ctx) {
        var sessionId = req.sessionId();
        LOGGER.info("ACP loadSession: id={}", sessionId);
        if (sessions.get(sessionId) != null) {
            return new AcpSchema.LoadSessionResponse(null, null);
        }
        Path effectiveWorkspace = req.cwd() != null && !req.cwd().isBlank()
                ? Path.of(req.cwd())
                : workspace;
        var acpSession = createAcpSession(sessionId, effectiveWorkspace, ctx, true);
        sessions.put(sessionId, acpSession);
        LOGGER.info("ACP session loaded: id={}, messages={}", sessionId, acpSession.agent().getMessages().size());
        return new AcpSchema.LoadSessionResponse(null, null);
    }

    private AcpSession createAcpSession(String sessionId, Path effectiveWorkspace, AgentContext ctx, boolean loadExisting) {
        CliLogger.initialize(workspace, sessionId);
        var sessionLock = acquire(sessionId);
        var sessionPersistence = new FileSessionPersistence(sessionsDir.toString());
        var imageMediaProvider = CliAppHelper.sessionMediaProvider(ctx.imageMediaProvider, sessionId);
        var videoMediaProvider = CliAppHelper.sessionMediaProvider(ctx.videoMediaProvider, sessionId);
        var agentConfig = new CliAgent.Config(
                ctx.result.llmProviders, modelOverride, ctx.maxTurn, sessionPersistence,
                effectiveWorkspace,
                question -> "(user input not available in ACP mode)",
                ctx.memoryEnabled, ctx.dailyLogsEnabled, ctx.coding, false, sessionId, ctx.remoteAgents, ctx.remoteServers,
                    Map.of(), false, ctx.mediaProvider, imageMediaProvider, videoMediaProvider,
                    ctx.defaultImageModel, ctx.defaultVideoModel, ctx.defaultImageEditModel, null,
                    ctx.compressionConfig(), "cli", HelperConfigStore.defaultStore().list(), ctx.mediaCatalog, null,
                    ctx.disabledTools, subagentModelResolver, null);

        Agent coreAgent;
        AcpSessionRecorder recorder;
        try {
            coreAgent = CliAgent.of(agentConfig);
            if (coreAgent.hasPersistenceProvider()) {
                AcpSessionLoader.restore(coreAgent, sessionPersistence, sessionId);
            }
            recorder = new AcpSessionRecorder(sessionsDir, sessionId, effectiveWorkspace, coreAgent);
            if (loadExisting) recorder.openExisting();
        } catch (RuntimeException e) {
            sessionLock.close();
            throw e;
        }
        return AcpSession.of(coreAgent, sessionPersistence, sessionLock, recorder, autoApproveAll,
                ProtectedWorkspacePermissionStore.protect(CliAppHelper.whiteToolsPermissionStore(workspace), effectiveWorkspace));
    }

    private AcpSchema.PromptResponse handlePrompt(AcpSchema.PromptRequest req, SyncPromptContext promptCtx,
                                                    AcpPromptHandler prompts) {
        var acpSession = sessions.get(req.sessionId());
        if (acpSession == null) {
            LOGGER.warn("ACP prompt for unknown session: {}", req.sessionId());
            return AcpSchema.PromptResponse.refusal();
        }
        return prompts.handle(acpSession, req.text(), promptCtx);
    }

    private SessionLock acquire(String sessionId) {
        var acquire = SessionLock.tryAcquire(sessionsDir, sessionId, "acp");
        if (acquire instanceof SessionLock.AcquireResult.Busy busy) {
            var holder = busy.holder() == null ? "another process" : busy.holder().describe();
            throw new IllegalStateException("session is in use by " + holder);
        }
        return ((SessionLock.AcquireResult.Acquired) acquire).lock();
    }

    private void broadcastAvailableCommands(String sessionId) {
        var acpAgent = acpAgentRef.get();
        if (acpAgent == null) return;
        var commands = slashCommands.listCommands().stream()
                .map(cmd -> {
                    var name = cmd.command().startsWith("/") ? cmd.command().substring(1) : cmd.command();
                    return new AvailableCommand(name, cmd.description(),
                            new AvailableCommandInput(""));
                })
                .toList();
        acpAgent.sendSessionUpdate(sessionId,
                new AvailableCommandsUpdate("available_commands_update", commands));
        LOGGER.debug("Broadcast {} available commands to session {}", commands.size(), sessionId);
    }

    private void registerAuthListener(BootstrapResult result) {
        var auth = AuthConfig.load();
        if (auth != null && auth.apiKey() != null) {
            RuntimeAuthConfig.instance().update(RuntimeAuthConfig.proxyEndpoint(auth.serverUrl()), auth.apiKey());
        }
        if (result.liteLLMProvider != null) {
            RuntimeAuthConfig.instance().addListener(() -> {
                var rt = RuntimeAuthConfig.instance();
                if (rt.isConfigured()) {
                    result.liteLLMProvider.updateCredentials(rt.serverUrl(), rt.apiKey());
                }
            });
        }
    }

    private record AgentContext(BootstrapResult result,
                                boolean memoryEnabled,
                                boolean dailyLogsEnabled,
                                boolean coding,
                                int maxTurn,
                                List<A2ARemoteAgentConfig> remoteAgents,
                                List<A2ARemoteServerConfig> remoteServers,
                                MediaProvider mediaProvider,
                                MediaProvider imageMediaProvider,
                                MediaProvider videoMediaProvider,
                                String defaultImageModel,
                                String defaultVideoModel,
                                String defaultImageEditModel,
                                CompressionConfig compressionConfig,
                                MediaModelCatalog mediaCatalog,
                                Set<String> disabledTools) {
    }
}
