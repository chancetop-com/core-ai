package ai.core.cli;

import ai.core.agent.profile.AgentProfile;
import ai.core.bootstrap.AgentBootstrap;
import ai.core.bootstrap.BootstrapResult;
import ai.core.bootstrap.PropertiesFileSource;
import ai.core.cli.acp.AcpAgentRunner;
import ai.core.cli.a2a.A2ARemoteAgentConfigLoader;
import ai.core.cli.agent.AgentSessionRunner;
import ai.core.cli.agent.CliAgent;
import ai.core.cli.agent.CliSubagentModelResolver;
import ai.core.cli.agent.CliToolPolicy;
import ai.core.cli.appserver.Housekeeping;
import ai.core.cli.appserver.ProtectedWorkspacePermissionStore;
import ai.core.cli.appserver.WorkspaceDirs;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.auth.AuthManager;
import ai.core.cli.auth.RuntimeAuthConfig;
import ai.core.cli.budget.CliBudgetConfig;
import ai.core.cli.config.InteractiveConfigSetup;
import ai.core.cli.config.LlmProviderStore;
import ai.core.cli.config.ModelRegistry;
import ai.core.cli.config.ProviderWiring;
import ai.core.cli.config.ServerModelCatalog;
import ai.core.cli.helper.HelperConfigStore;
import ai.core.cli.hook.ScriptHookLifecycle;
import ai.core.cli.log.CliLogger;
import ai.core.cli.memory.MdMemoryProvider;
import ai.core.cli.memory.MemoryTriggerService;
import ai.core.cli.plugin.PluginManager;
import ai.core.cli.skill.ManagedSkillProvisioner;
import ai.core.cli.trace.HttpTraceUploader;
import ai.core.cli.ui.AnsiTheme;
import ai.core.cli.ui.TerminalUI;
import ai.core.cli.utils.PathUtils;
import ai.core.session.FileSessionPersistence;
import ai.core.session.SessionLoadState;
import ai.core.session.SessionManager;
import ai.core.session.transcript.LocalSessionForker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.ZoneId;
import java.util.Properties;

public class CliApp {
    private static final Logger LOGGER = LoggerFactory.getLogger(CliApp.class);

    @edu.umd.cs.findbugs.annotations.SuppressFBWarnings("DE_MIGHT_IGNORE")
    private static void closeShutdownResources(java.util.List<AutoCloseable> resources) {
        for (var resource : resources) {
            try {
                resource.close();
            } catch (Exception ignored) {
                // shutdown cleanup failure is non-critical
            }
        }
    }

    private final Path configFile;
    private final String modelOverride;
    private final CliAppOptions options;
    private final String prompt;
    private final boolean autoApproveAll;
    private final boolean continueSession;
    private final boolean forkSession;
    /** null = no resume request, empty = interactive picker, otherwise the exact session id */
    private final String resumeSessionId;
    private final Path workspace;
    private final Integer timeLimitSeconds;

    public CliApp(CliAppOptions options) {
        this.options = options;
        this.configFile = options.configFile() != null ? options.configFile() : PathUtils.DEFAULT_CONFIG;
        this.modelOverride = options.modelOverride();
        this.prompt = options.prompt();
        this.autoApproveAll = options.autoApproveAll();
        this.continueSession = options.continueSession();
        this.forkSession = options.forkSession();
        this.resumeSessionId = options.resumeSessionId();
        this.workspace = options.workspace() != null ? options.workspace().toAbsolutePath() : Paths.get("").toAbsolutePath();
        this.timeLimitSeconds = options.timeLimitSeconds();
    }

    /**
     * Populate RuntimeAuthConfig from saved auth and register a listener that
     * updates the LiteLLM provider when credentials change (login / server-switch).
     */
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

    private BootstrapCore bootstrapCore() {
        PropertiesFileSource props;
        if (Files.exists(configFile)) {
            LOGGER.info("loading config from {}", configFile);
            props = PropertiesFileSource.fromFile(configFile);
        } else {
            LOGGER.info("no config file at {}, using defaults", configFile);
            props = new PropertiesFileSource(new Properties());
        }
        CliAppHelper.mergeWorkspaceConfig(props, workspace);

        // Inject LiteLLM fallback from saved auth credentials so logged-in
        // users reach the server's CLI LLM endpoint without configuring
        // provider properties in agent.properties.
        CliAppHelper.injectLiteLLMFallback(props);

        var bootstrap = new AgentBootstrap(props);
        CliAppHelper.registerMcpLoadingListener();
        var result = bootstrap.initialize();
        ConsoleWriter.clearLine();
        LOGGER.info("bootstrap initialized");

        var providerStore = LlmProviderStore.load();
        ProviderWiring.apply(providerStore, result, props);

        // Register listener so LiteLLM provider is updated on login / server-switch.
        registerAuthListener(result);
        CliAppHelper.configureInlineImages(result, props);
        ProviderWiring.applyDefault(providerStore, result.llmProviders, props);
        int maxTurn = props.property("agent.max.turn").map(Integer::parseInt).orElse(100);
        boolean memory = props.property("agent.memory.enabled").map(Boolean::parseBoolean).orElse(Boolean.TRUE);
        boolean dailyLogs = props.property("agent.memory.daily.logs.enabled").map(Boolean::parseBoolean).orElse(Boolean.FALSE);
        boolean coding = props.property("agent.coding.enabled").map(Boolean::parseBoolean).orElse(Boolean.FALSE);
        boolean todoV2 = props.property("agent.todo.v2.enabled").map(Boolean::parseBoolean).orElse(Boolean.FALSE);
        props.property("agent.memory.timezone").map(ZoneId::of).ifPresent(MemoryTriggerService::setTimezone);
        var remoteAgents = A2ARemoteAgentConfigLoader.load(props);
        var remoteServers = A2ARemoteAgentConfigLoader.loadServers(props);
        var sessionsDir = WorkspaceDirs.ensure(workspace);
        Housekeeping.run(sessionsDir);
        var sessionPersistence = new FileSessionPersistence(sessionsDir.toString());
        var sessionManager = new SessionManager(sessionPersistence);
        var permissionStore = ProtectedWorkspacePermissionStore.protect(CliAppHelper.whiteToolsPermissionStore(workspace), workspace);
        var subAgentConfigs = CliAppHelper.parseSubAgentConfig(props, result.llmProviders);
        var helpers = HelperConfigStore.defaultStore().list();
        boolean a2aAutoDiscover = props.property("a2a.autoDiscover").map(Boolean::parseBoolean).orElse(Boolean.FALSE);
        var imageMediaProvider = CliAppHelper.imageMediaProvider(props);
        var videoMediaProvider = CliAppHelper.videoMediaProvider(props);
        var mediaProvider = CliAppHelper.sharedMediaProvider(props);
        var mediaCatalog = CliAppHelper.mediaModelCatalog(imageMediaProvider, videoMediaProvider, AuthConfig.load());
        var disabledTools = CliToolPolicy.disabledTools(props);
        return new BootstrapCore(props, result, maxTurn, memory, dailyLogs, coding, todoV2,
                remoteAgents, remoteServers, sessionPersistence, sessionManager, permissionStore, subAgentConfigs, a2aAutoDiscover,
                mediaProvider, imageMediaProvider, videoMediaProvider,
                props.property("media.image.model").orElse(null), props.property("media.video.model").orElse(null),
                props.property("media.image.edit.model").orElse(null), helpers, mediaCatalog, disabledTools);
    }

    private String resolveSessionId(BootstrapCore bc, TerminalUI ui) {
        if (continueSession) {
            var sessions = bc.sessionManager().listSessions();
            if (sessions.isEmpty()) {
                ui.printStreamingChunk(AnsiTheme.MUTED + "No previous sessions found. Starting new session." + AnsiTheme.RESET + "\n");
                return null;
            }
            for (var session : sessions) {
                if (bc.sessionManager().title(session.id()).state() == SessionLoadState.OK) {
                    ui.printStreamingChunk(AnsiTheme.MUTED + "Resuming session: " + session.id() + AnsiTheme.RESET + "\n");
                    return session.id();
                }
            }
            ui.printStreamingChunk(AnsiTheme.MUTED + "Previous sessions are unreadable. Starting new session." + AnsiTheme.RESET + "\n");
            return null;
        }
        if (resumeSessionId == null) return null;
        if (resumeSessionId.isEmpty()) {
            var sessions = bc.sessionManager().listSessions();
            if (sessions.isEmpty()) {
                ui.printStreamingChunk(AnsiTheme.MUTED + "No previous sessions found. Starting new session." + AnsiTheme.RESET + "\n");
                return null;
            }
            return CliAppHelper.pickSession(sessions, bc.sessionManager(), ui::printStreamingChunk, ui::readRawLine);
        }
        var sessionId = SessionResume.requireReadable(bc.sessionPersistence(), resumeSessionId);
        ui.printStreamingChunk(AnsiTheme.MUTED + "Resuming session: " + sessionId + AnsiTheme.RESET + "\n");
        return sessionId;
    }

    public void startAcpAgent() {
        System.setProperty("core.appName", "core-ai-cli");
        try {
            var runner = new AcpAgentRunner(configFile, modelOverride, autoApproveAll, workspace);
            runner.run();
        } finally {
            HttpTraceUploader.flush();
        }
    }

    @edu.umd.cs.findbugs.annotations.SuppressFBWarnings("DE_MIGHT_IGNORE")
    public int start() {
        System.setProperty("core.appName", "core-ai-cli");
        Path jarPath = PathUtils.getJarPath();
        Path configDir = configFile.getParent();
        PluginManager.getInstance(configDir).initializeIfNeeded(jarPath);
        var ui = new TerminalUI();
        ui.setPromptMode(prompt != null);
        InteractiveConfigSetup.setupIfNeeded(ui);
        ManagedSkillProvisioner.provision();
        SessionContext sessionContext;
        try {
            sessionContext = initializeSession(ui);
        } catch (SessionResumeException e) {
            ui.printStreamingChunk("\n  " + AnsiTheme.ERROR + e.getMessage() + AnsiTheme.RESET + "\n");
            CliAppHelper.closeQuietly(ui);
            return prompt != null ? 1 : 0;
        } catch (ModelNotConfiguredException e) {
            CliAppHelper.closeQuietly(ui);
            ConsoleWriter.printError(e.getMessage());
            return 1;
        }
        var shutdownResources = sessionContext.result().shutdownResources();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            CliAppHelper.closeQuietly(ui);
            // Traces are uploaded asynchronously; the daemon worker dies with the JVM, so drain it
            // before any other shutdown work can consume the remaining time budget.
            HttpTraceUploader.flush();
            ScriptHookLifecycle.fireSessionStopHooks(workspace);
            closeShutdownResources(shutdownResources);
        }, "cli-shutdown-hook"));
        if (prompt != null) {
            runSinglePrompt(ui, sessionContext, prompt);
        } else {
            runSessionLoop(ui, sessionContext);
        }
        CliAppHelper.closeQuietly(ui);
        HttpTraceUploader.flush();
        CliAppHelper.closeShutdownResources(sessionContext.result());
        return 0;
    }

    private SessionContext initializeSession(TerminalUI ui) {
        var bc = bootstrapCore();
        if (bc.result().llmProviders.isEmpty()) {
            CliAppHelper.closeShutdownResources(bc.result());
            throw new ModelNotConfiguredException(configFile);
        }
        var modelName = modelOverride != null ? modelOverride : bc.result().llmProviders.getDefaultProvider().config.getModel();
        var runBudget = CliBudgetConfig.create(options, bc.props(), modelName);
        String currentSessionId;
        try {
            currentSessionId = resolveSessionId(bc, ui);
            if (forkSession) {
                currentSessionId = forkResolvedSession(ui, currentSessionId);
            }
        } catch (SessionResumeException e) {
            CliAppHelper.closeShutdownResources(bc.result());
            throw e;
        }
        if (currentSessionId == null) currentSessionId = CliAppHelper.defaultSessionId("cli-");
        CliLogger.initialize(workspace, currentSessionId);
        var noteMemory = bc.memoryEnabled() ? new MdMemoryProvider(workspace) : null;
        var modelRegistry = new ModelRegistry(bc.result().llmProviders, bc.props(), LlmProviderStore.load());
        boolean promptExtraction = bc.props().property("agent.memory.prompt.extraction").map(Boolean::parseBoolean).orElse(Boolean.FALSE);
        return new SessionContext(bc.result(), bc.props(), bc.maxTurn(), bc.sessionPersistence(), bc.sessionManager(), modelName,
                currentSessionId, bc.permissionStore(), noteMemory, modelRegistry, bc.memoryEnabled(), bc.dailyLogsEnabled(),
                bc.coding(), bc.todoV2Enabled(), bc.remoteAgents(), bc.remoteServers(), bc.subAgentConfigs(), promptExtraction, timeLimitSeconds, bc.a2aAutoDiscover(),
                bc.mediaProvider(), bc.imageMediaProvider(), bc.videoMediaProvider(), bc.defaultImageModel(), bc.defaultVideoModel(),
                bc.defaultImageEditModel(), bc.helpers(), bc.mediaCatalog(), runBudget, bc.disabledTools());
    }

    private String forkResolvedSession(TerminalUI ui, String sourceId) {
        if (sourceId == null) {
            throw new SessionResumeException("No previous session found to fork.");
        }
        var childId = CliAppHelper.defaultSessionId("cli-");
        try {
            var sessionsDir = WorkspaceDirs.ensure(workspace);
            LocalSessionForker.fork(sessionsDir, sourceId, childId);
            ui.printStreamingChunk(AnsiTheme.MUTED + "Forked session " + sourceId + " → " + childId + AnsiTheme.RESET + "\n");
            return childId;
        } catch (RuntimeException e) {
            throw new SessionResumeException("Failed to fork session " + sourceId + ": " + e.getMessage(), e);
        }
    }

    private void runSessionLoop(TerminalUI ui, SessionContext ctx) {
        try {
            printAuthBanner(ui);
            String currentSessionId = ctx.currentSessionId();
            while (true) {
                var runner = createLocalRunner(ui, ctx, currentSessionId);
                String nextSessionId = runner.run();
                if (nextSessionId == null) break;
                currentSessionId = nextSessionId.isEmpty() ? null : nextSessionId;
            }
            ui.printStreamingChunk("Goodbye!\n");
        } finally {
            CliLogger.close();
        }
    }

    private void runSinglePrompt(TerminalUI ui, SessionContext ctx, String promptText) {
        try {
            var runner = createLocalRunner(ui, ctx, ctx.currentSessionId());
            runner.runPrompt(promptText);
        } finally {
            CliLogger.close();
        }
    }

    private AgentSessionRunner createLocalRunner(TerminalUI ui, SessionContext ctx, String sessionId) {
        ServerModelCatalog.installContextWindowResolver();
        var scheduledTaskStore = new ai.core.cli.schedule.FileScheduledTaskStore(
                Path.of(System.getProperty("user.home"), ".core-ai", "schedules.json"), workspace);
        var imageMediaProvider = CliAppHelper.sessionMediaProvider(ctx.imageMediaProvider(), sessionId);
        var videoMediaProvider = CliAppHelper.sessionMediaProvider(ctx.videoMediaProvider(), sessionId);
        var subagentModelResolver = new CliSubagentModelResolver(ctx.modelRegistry(), ctx.result().llmProviders);
        var agentConfig = new CliAgent.Config(ctx.result().llmProviders, modelOverride, ctx.maxTurn(), ctx.sessionPersistence(), workspace, question -> {
            return ui.readRawLine("\n  " + AnsiTheme.WARNING + "? " + AnsiTheme.RESET + question + "\n" + AnsiTheme.PROMPT + "  > " + AnsiTheme.RESET);
        }, ctx.memoryEnabled(), ctx.dailyLogsEnabled(), ctx.coding(), ctx.todoV2Enabled(), sessionId, ctx.remoteAgents(), ctx.remoteServers(), ctx.subAgentConfigs(), ctx.a2aAutoDiscover(),
                ctx.mediaProvider(), imageMediaProvider, videoMediaProvider, ctx.defaultImageModel(), ctx.defaultVideoModel(),
                ctx.defaultImageEditModel(), scheduledTaskStore,
                CliAppHelper.compressionConfig(ctx.props()), "cli", ctx.helpers(), ctx.mediaCatalog(), ctx.runBudget(),
                ctx.disabledTools(), subagentModelResolver, null);
        var agent = CliAgent.of(agentConfig);
        var registry = agent.getExecutionContext().getAgentProfileRegistry();
        if (registry != null) {
            ui.setAgentProfiles(registry.listAll().stream().map(AgentProfile::name).toList());
        }
        var defaultServerUrl = ctx.props().property("core.server.url").orElse(null);
        var backgroundWaitSeconds = ctx.props().property("agent.background.wait.seconds")
                .map(Integer::parseInt).orElse(null);
        var config = new AgentSessionRunner.Config(ctx.modelName(), autoApproveAll, sessionId, ctx.sessionManager(), ctx.permissionStore(), ctx.noteMemory(), ctx.modelRegistry(), ctx.sessionPersistence(), ctx.memoryEnabled(), ctx.dailyLogsEnabled(), ctx.promptExtractionEnabled(), ctx.timeLimitSeconds(), defaultServerUrl, scheduledTaskStore, backgroundWaitSeconds, ctx.runBudget());
        return new AgentSessionRunner(ui, agent, ctx.result().llmProviders, config);
    }

    private void printAuthBanner(TerminalUI ui) {
        if (AuthManager.isLoggedIn()) {
            var status = AuthManager.status();
            ui.printStreamingChunk(AnsiTheme.MUTED + "  [" + status + "]" + AnsiTheme.RESET + "\n");
        }
    }
}
