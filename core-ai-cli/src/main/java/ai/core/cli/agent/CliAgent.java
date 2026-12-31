package ai.core.cli.agent;

import ai.core.agent.Agent;
import ai.core.agent.AgentBuilder;

import ai.core.agent.ExecutionContext;
import ai.core.agent.SubAgentConfig;
import ai.core.agent.subagent.SubagentModelResolver;
import ai.core.agent.budget.RunBudget;
import ai.core.agent.hook.HookEvent;
import ai.core.agent.hook.StopHookCompletionGuard;
import ai.core.agent.profile.AgentProfile;
import ai.core.agent.profile.AgentProfileRegistry;
import ai.core.agent.profile.BuiltinAgentProfileProvider;
import ai.core.agent.profile.BuiltinSessionProfileProvider;
import ai.core.tool.wait.WaitCapability;
import ai.core.cli.agent.profile.FilesystemAgentProfileProvider;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.auth.RuntimeAuthConfig;
import ai.core.cli.decision.DecisionSupport;
import ai.core.cli.hook.HookConfig;
import ai.core.cli.hook.ScriptHookLifecycle;
import ai.core.cli.hook.ScriptHookRunner;
import ai.core.cli.memory.CliMemoryLifecycle;
import ai.core.cli.memory.MdMemoryProvider;
import ai.core.cli.memory.MemorySystemPrompt;
import ai.core.cli.memory.MemoryTriggerService;
import ai.core.cli.media.MediaModelCatalog;
import ai.core.cli.plugin.PluginGrantGate;
import ai.core.cli.plugin.PluginManager;
import ai.core.cli.plugin.PluginPromptSections;
import ai.core.cli.plugin.PluginSkillRoots;
import ai.core.cli.plugin.PluginGuards;
import ai.core.cli.plugin.PluginTools;
import ai.core.cli.speech.SpeechClient;
import ai.core.cli.a2a.A2ARemoteAgentConfig;
import ai.core.cli.a2a.A2ARemoteServerConfig;
import ai.core.cli.a2a.RemoteAgentToolProvider;
import ai.core.cli.helper.HelperAgentToolProvider;
import ai.core.cli.helper.HelperEntry;
import ai.core.cli.helper.HelperService;
import ai.core.cli.hub.HubCredentialResolver;
import ai.core.cli.hub.skill.CliSkillIdentityResolver;
import ai.core.cli.hub.skill.CliSkillTelemetryUploader;
import ai.core.cli.hub.skill.SkillHubClient;
import ai.core.cli.subagent.FileSubagentOutputSinkFactory;
import ai.core.cli.task.FileTodoStoreFactory;
import ai.core.cli.tool.HubVideoUnderstandingService;
import ai.core.cli.trace.HttpTraceUploader;
import ai.core.cli.trace.PlatformTraceGate;
import ai.core.cli.trace.TraceCollectorLifecycle;
import ai.core.llm.LLMProviders;
import ai.core.media.CoreAiGatewayMediaProvider;
import ai.core.media.MediaProvider;
import ai.core.persistence.PersistenceProvider;
import ai.core.prompt.PromptInject;
import ai.core.skill.SkillConfig;
import ai.core.skill.SkillToolProvider;
import ai.core.skill.telemetry.SkillTelemetryLifecycle;
import ai.core.tool.ToolCall;
import ai.core.tool.mcp.McpToolProvider;
import ai.core.tool.registry.FactoryContext;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.tool.tools.AddMcpServerTool;
import ai.core.tool.tools.AskUserTool;
import ai.core.tool.tools.DecideTool;
import ai.core.tool.tools.GenerateImageTool;
import ai.core.tool.tools.GenerateVideoTool;
import ai.core.tool.tools.GetVideoStatusTool;
import ai.core.tool.tools.MediaModelHint;
import ai.core.tool.tools.TranscribeAudioTool;
import ai.core.tool.tools.UnderstandVideoTool;
import ai.core.utils.SystemUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * @author stephen
 */
public class CliAgent {

    public static Agent of(Config config) {
        var pluginManager = PluginManager.getInstance(Path.of(System.getProperty("user.home"), ".core-ai"));
        var auth = AuthConfig.load();
        var decisionSupport = DecisionSupport.create(auth);
        var restricted = Boolean.getBoolean("core.ai.workspace.restricted");
        var skillTelemetry = createSkillTelemetry(auth);
        var skillProvider = new SkillToolProvider(buildSkillConfig(config, pluginManager),
                config.workspace.toAbsolutePath().toString(),
                skill -> PluginGrantGate.fromEnvironment().permits(skill.getSkillDir()),
                skillTelemetry != null ? skillTelemetry.uploader() : null,
                skillTelemetry != null ? skillTelemetry.resolver() : null);
        var toolRegistry = buildToolRegistry(config, auth, decisionSupport, skillProvider);
        applySessionProfileToTools(config, toolRegistry);

        var hookConfig = restricted ? null : HookConfig.load(config.workspace, pluginManager);
        var hookRunner = hookConfig == null || hookConfig.isEmpty() ? null : new ScriptHookRunner(config.workspace);
        var hookLifecycle = hookRunner == null ? null : new ScriptHookLifecycle(hookConfig, hookRunner);
        String hookOutput = hookLifecycle != null ? hookLifecycle.runSessionStartHooks() : "";
        var builder = Agent.builder()
                .llmProvider(config.providers.getDefaultProvider())
                .maxTurn(effectiveMaxTurn(config))
                .toolRegistry(toolRegistry)
                .temperature(0.8);
        if (hookConfig != null && hookRunner != null && hookConfig.hasHooks(HookEvent.STOP)) {
            builder.completionGuard(new StopHookCompletionGuard(hookConfig.toCoreConfig(), hookRunner));
        }
        if (config.sessionProfile() != null) {
            builder.turnTimeoutSeconds(config.sessionProfile().turnTimeoutSeconds());
        }
        configureSystemPrompt(builder, config, hookOutput);
        configureLifecycles(builder, config, hookLifecycle);
        var pluginGuards = PluginGuards.fromEnvironment();
        if (pluginGuards != null) builder.addAgentLifecycle(pluginGuards);
        // the model must be set before compression: Compression resolves its context window from it
        if (config.modelOverride != null) builder.model(config.modelOverride);
        builder.compression(config.compressionConfig);
        if (config.persistenceProvider != null) builder.persistenceProvider(config.persistenceProvider);
        var multiModalModel = config.providers.getDefaultProvider().config.getMultiModalModel();
        if (multiModalModel != null) builder.multiModalModel(multiModalModel);
        var agent = builder.build();
        attachTraceUpload(agent, config, auth);
        if (skillTelemetry != null) {
            skillTelemetry.uploader().replayOfflineAsync();
            agent.addLifecycle(new SkillTelemetryLifecycle(
                    skillProvider.registry(),
                    skillTelemetry.resolver(),
                    skillTelemetry.uploader(),
                    skillTelemetry.uploader()::flushAsync));
        }
        configureExecutionContext(agent, config, auth, decisionSupport, hookOutput);
        return agent;
    }

    /**
     * A session profile's tool allowlist is enforced at materialization time, so tools added after
     * this method (e.g. the desktop session tools) are filtered by the same rule.
     */
    private static void applySessionProfileToTools(Config config, ToolRegistry toolRegistry) {
        var profile = config.sessionProfile();
        if (profile == null || !profile.isSession()) return;
        var tools = profile.effectiveTools();
        if (tools != null) {
            toolRegistry.restrictTo(Set.copyOf(tools));
        }
    }

    private static int effectiveMaxTurn(Config config) {
        var profile = config.sessionProfile();
        if (profile != null && profile.maxTurnNumber() != null) return profile.maxTurnNumber();
        return config.maxTurn;
    }

    /** Login-gated, best-effort trace upload. Not logged in -> not attached -> zero overhead. */
    private static void attachTraceUpload(Agent agent, Config config, AuthConfig auth) {
        if (auth == null || auth.serverUrl() == null || auth.apiKey() == null) return;
        var uploader = new HttpTraceUploader(auth.serverUrl(), auth.apiKey(), auth.insecure(),
                config.workspace.resolve(".core-ai").resolve("media").resolve("sessions")
                        .resolve(config.sessionId == null ? "default" : config.sessionId));
        // the uploader pins its server at construction, so the gate compares it against the live login:
        // switching servers inside a session must not upload the new server's turns to the old one
        var gate = new PlatformTraceGate(() -> RuntimeAuthConfig.instance().serverUrl(),
                RuntimeAuthConfig.proxyEndpoint(auth.serverUrl()));
        agent.addLifecycle(new TraceCollectorLifecycle(uploader, config.clientType, gate));
    }

    private static SkillTelemetryWiring createSkillTelemetry(AuthConfig auth) {
        if (auth == null || auth.serverUrl() == null || auth.apiKey() == null) return null;
        if ("false".equalsIgnoreCase(System.getenv("CORE_AI_SKILL_TELEMETRY"))) return null;
        var hubClient = new SkillHubClient(auth.serverUrl(), auth.apiKey(), auth.insecure());
        var uploader = new CliSkillTelemetryUploader(hubClient, CliSkillTelemetryUploader.defaultOfflineQueuePath());
        var resolver = new CliSkillIdentityResolver(auth.serverUrl());
        return new SkillTelemetryWiring(uploader, resolver);
    }

    static ToolRegistry buildToolRegistry(Config config,
                                          AuthConfig auth, DecisionSupport decisionSupport,
                                          SkillToolProvider skillProvider) {
        var toolRegistry = ToolRegistryFactory.create(buildFactoryContext(config));
        toolRegistry.registerProvider(new McpToolProvider());
        toolRegistry.registerProvider(skillProvider);
        toolRegistry.registerProvider(ListToolProvider.of(cliUserTools(config)));
        var mediaTools = mediaTools(config);
        if (!mediaTools.isEmpty()) {
            toolRegistry.registerProvider(ListToolProvider.of(mediaTools));
        }
        var pluginTools = PluginTools.fromEnvironment();
        if (!pluginTools.isEmpty()) {
            toolRegistry.registerProvider(ListToolProvider.of(pluginTools));
        }
        if (decisionSupport.available()) {
            toolRegistry.registerProvider(ListToolProvider.of(List.of(decideTool(decisionSupport))));
        }
        if (auth != null && auth.serverUrl() != null && auth.apiKey() != null) {
            toolRegistry.registerProvider(ListToolProvider.of(List.of(TranscribeAudioTool.builder(
                    new SpeechClient(auth.serverUrl(), auth.apiKey(), auth.insecure())).build())));
            var videoUnderstanding = videoUnderstandingTool(auth);
            if (videoUnderstanding != null) {
                toolRegistry.registerProvider(ListToolProvider.of(List.of(videoUnderstanding)));
            }
        }
        toolRegistry.registerProvider(buildRemoteAgentProvider(config));
        var helperProvider = buildHelperProvider(config, toolRegistry);
        if (helperProvider != null) {
            toolRegistry.registerProvider(helperProvider);
        }
        return toolRegistry;
    }

    static ToolCall decideTool(DecisionSupport decisionSupport) {
        var description = DecideTool.buildDescription(decisionSupport.models(), decisionSupport.defaultModel());
        return DecideTool.builder().description(description).build();
    }

    /**
     * The server owns the Gemini file cache and model routing, so video understanding is login-gated like
     * transcribe_audio. A CLI or desktop turn carries a video as a plain file reference (never a video
     * attachment), which is why the tool also accepts a local path or an http(s) URL.
     */
    static ToolCall videoUnderstandingTool(AuthConfig auth) {
        if (auth == null || auth.serverUrl() == null || auth.apiKey() == null) return null;
        var credentials = new HubCredentialResolver.HubCredentials(auth.serverUrl(), auth.apiKey(), auth.insecure());
        var tool = UnderstandVideoTool.builder(new HubVideoUnderstandingService(credentials)).build();
        tool.setDescription(tool.getDescription()
                + "\nOutside a sandbox attachment_reference_id may also be a local video file path or an http(s) URL."
                + " When the message references a video file on disk, pass that path here for any question about the"
                + " video instead of inspecting it with shell commands or read_file.");
        return tool;
    }

    private static void configureExecutionContext(Agent agent, Config config, AuthConfig auth,
                                                  DecisionSupport decisionSupport, String hookOutput) {
        var imageProvider = config.imageMediaProvider != null ? config.imageMediaProvider : config.mediaProvider;
        var videoProvider = config.videoMediaProvider != null ? config.videoMediaProvider : config.mediaProvider;
        var imageModel = effectiveImageModel(imageProvider, config.defaultImageModel, config.mediaCatalog);
        var videoModel = effectiveVideoModel(videoProvider, config.defaultVideoModel, config.mediaCatalog);
        var editModels = imageProvider instanceof CoreAiGatewayMediaProvider
                ? modelIds(imageEditModels(config.mediaCatalog)) : List.<String>of();
        var execCtx = ExecutionContext.builder()
                .sessionId(config.sessionId)
                .userId(auth != null ? auth.userId() : null)
                .customVariables(Map.of(
                        "workspace", config.workspace.toAbsolutePath().toString(),
                        "media.image.model", blankToEmpty(imageModel),
                        "media.image.default.model", blankToEmpty(imageModel),
                        "media.image.edit.model", blankToEmpty(effectiveImageEditModel(imageProvider,
                                config.defaultImageModel, config.defaultImageEditModel, config.mediaCatalog)),
                        "media.image.edit.models", editModels,
                        "media.video.model", blankToEmpty(videoModel),
                        "media.video.default.model", blankToEmpty(videoModel)))
                .customVariable(ai.core.media.SessionMediaStore.CONTEXT_KEY, mediaStore(config))
                .customVariable(ai.core.media.SessionMediaStore.KEY_CONTEXT_KEY,
                        config.sessionId == null ? null : new ai.core.media.SessionMediaKey(config.sessionId, auth != null ? auth.userId() : null))
                .persistenceProvider(config.persistenceProvider)
                .subagentOutputSinkFactory(new FileSubagentOutputSinkFactory(config.workspace.resolve(".core-ai/tasks")))
                .todoStoreFactory(new FileTodoStoreFactory(config.workspace.resolve(".core-ai/todos")))
                .promptSections(constructPromptSection(config, hookOutput))
                .runBudget(config.runBudget())
                // the CLI turn thread is a dedicated virtual thread: parking it does not hold a shared
                // execution slot, so an explicit async wait can block the turn until the task is terminal
                .waitCapability(WaitCapability.ENABLED)
                .build();
        execCtx.setMediaProvider(config.mediaProvider);
        execCtx.setImageMediaProvider(config.imageMediaProvider);
        execCtx.setVideoMediaProvider(config.videoMediaProvider);
        execCtx.setDecisionProvider(decisionSupport.provider());
        execCtx.setSubAgentConfigs(config.subAgentConfigs);
        execCtx.setSubagentModelResolver(config.subagentModelResolver);
        execCtx.setAgentProfileRegistry(agentProfiles(config.workspace));
        agent.setExecutionContext(execCtx);
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value;
    }

    /**
     * Media bytes of a CLI session live under the workspace, next to the other session-scoped runtime
     * files, so the store survives a CLI restart while the snapshot only keeps refs.
     */
    private static ai.core.media.SessionMediaStore mediaStore(Config config) {
        return new ai.core.media.FileSessionMediaStore(config.workspace
                .resolve(".core-ai").resolve("media").resolve("sessions")
                .resolve(config.sessionId == null ? "default" : config.sessionId));
    }

    private static String effectiveImageModel(MediaProvider provider, String configured, MediaModelCatalog catalog) {
        if (configured != null && !configured.isBlank()) return configured.trim();
        if (!(provider instanceof CoreAiGatewayMediaProvider) || catalog == null) return null;
        return catalog.defaultImageModel();
    }

    private static String effectiveVideoModel(MediaProvider provider, String configured, MediaModelCatalog catalog) {
        if (configured != null && !configured.isBlank()) return configured.trim();
        if (!(provider instanceof CoreAiGatewayMediaProvider) || catalog == null) return null;
        return catalog.defaultVideoModel();
    }

    private static String effectiveImageEditModel(MediaProvider provider, String configuredImageModel,
                                                  String configuredEditModel, MediaModelCatalog catalog) {
        if (configuredEditModel != null && !configuredEditModel.isBlank()) return configuredEditModel.trim();
        if (!(provider instanceof CoreAiGatewayMediaProvider)) {
            return effectiveImageModel(provider, configuredImageModel, null);
        }
        var imageModel = effectiveImageModel(provider, configuredImageModel, catalog);
        var editIds = modelIds(imageEditModels(catalog));
        if (imageModel != null && editIds.contains(imageModel)) return imageModel;
        var catalogEditModel = catalog == null ? null : catalog.defaultImageEditModel();
        return catalogEditModel != null ? catalogEditModel : imageModel;
    }

    private static List<MediaModelHint> imageModels(MediaModelCatalog catalog) {
        return catalog == null ? List.of() : catalog.imageModels();
    }

    private static List<MediaModelHint> imageEditModels(MediaModelCatalog catalog) {
        return catalog == null ? List.of() : catalog.imageEditModels();
    }

    private static List<MediaModelHint> videoModels(MediaModelCatalog catalog) {
        return catalog == null ? List.of() : catalog.videoModels();
    }

    private static List<String> modelIds(List<MediaModelHint> models) {
        var ids = new ArrayList<String>(models.size());
        for (var model : models) ids.add(model.modelId());
        return List.copyOf(ids);
    }

    private static void configureLifecycles(AgentBuilder builder, Config config, ScriptHookLifecycle hookLifecycle) {
        builder.addAgentLifecycle(new RunBudgetLifecycle(config.runBudget()));
        if (hookLifecycle != null) builder.addAgentLifecycle(hookLifecycle);
        if (config.memoryEnabled) {
            builder.addAgentLifecycle(new CliMemoryLifecycle(MemoryTriggerService.getInstance(config.workspace), config.dailyLogsEnabled));
        }
    }

    private static SkillConfig buildSkillConfig(Config config, PluginManager pluginManager) {
        return skillConfig(config.workspace, pluginManager.getEnabledPluginSkillSources());
    }

    static SkillConfig skillConfig(Path workspace, List<String[]> pluginSources) {
        // Lower priority value wins in SkillRegistry: workspace overrides plugins overrides user.
        boolean restricted = Boolean.getBoolean("core.ai.workspace.restricted");
        var builder = SkillConfig.builder();
        if (!restricted) {
            builder.source("workspace", workspace.resolve(".core-ai/skills").toString(), 50);
        }
        builder.source("user", userSkillsDir().toString(), 100);

        int priority = 75; // Between workspace (50) and user (100)
        if (!restricted) {
            for (var source : pluginSources) {
                builder.source("plugin:" + source[0], source[1], priority);
            }
        }

        // Desktop-managed plugin packages: the host injects only active, granted roots.
        for (var root : PluginSkillRoots.fromEnvironment()) {
            builder.source("plugin-store:" + root.name(), root.dir(), priority);
        }

        return builder.build();
    }

    private static FactoryContext buildFactoryContext(Config config) {
        var platform = SystemUtil.detectPlatform();
        var defaultProvider = config.providers().getDefaultProvider();
        var providerType = config.providers().getProviderType(defaultProvider);
        var modelProvider = providerType != null ? providerType.name() : config.providers().getProviderId(defaultProvider);
        return FactoryContext.of(platform, modelProvider, config.todoV2Enabled(), config.disabledTools());
    }

    private static List<ToolCall> cliUserTools(Config config) {
        var tools = new ArrayList<ToolCall>();
        tools.add(AskUserTool.builder().questionHandler(config.askUserHandler()).build());
        // Desktop-managed MCP owns the configuration: a tool that writes workspace MCP.json must not
        // exist there, or the two stores would silently diverge.
        var mcpManager = ai.core.mcp.client.McpClientManagerRegistry.getManager();
        if (mcpManager == null || !mcpManager.isSnapshotMode()) {
            tools.add(AddMcpServerTool.builder().build());
        }
        if (config.scheduledTaskStore() != null) {
            tools.add(ai.core.tool.tools.ScheduledTaskTool.builder(config.scheduledTaskStore()).build());
        }
        return List.copyOf(tools);
    }

    /**
     * A managed gateway needs at least one known model: the server rejects a request without a model, and a
     * tool the agent can see but never call successfully wastes a turn. A custom endpoint is registered as
     * before, with the static description, because the server does not know its models.
     */
    static List<ToolCall> mediaTools(Config config) {
        var catalog = config.mediaCatalog;
        // the first session on a cold engine may race the warm-up fetch; bound the wait so the tools
        // are registered from the real catalog instead of appearing only on the second session
        if (catalog != null) catalog.ensureLoaded(3_000);
        var imageProvider = config.imageMediaProvider != null ? config.imageMediaProvider : config.mediaProvider;
        var videoProvider = config.videoMediaProvider != null ? config.videoMediaProvider : config.mediaProvider;
        var imageModel = effectiveImageModel(imageProvider, config.defaultImageModel, catalog);
        var videoModel = effectiveVideoModel(videoProvider, config.defaultVideoModel, catalog);
        var tools = new ArrayList<ToolCall>();
        if (imageToolAvailable(imageProvider, imageModel)) {
            var managed = imageProvider instanceof CoreAiGatewayMediaProvider;
            var description = GenerateImageTool.buildDescription(
                    managed ? imageModels(catalog) : List.of(),
                    managed ? imageEditModels(catalog) : List.of());
            if (imageModel != null) description += "\n\nDefault image model for this session: " + imageModel;
            tools.add(GenerateImageTool.builder().description(description).build());
        }
        if (videoToolAvailable(videoProvider, videoModel)) {
            var managed = videoProvider instanceof CoreAiGatewayMediaProvider;
            var description = GenerateVideoTool.buildDescription(managed ? videoModels(catalog) : List.of());
            if (videoModel != null) description += "\n\nDefault video model for this session: " + videoModel;
            tools.add(GenerateVideoTool.builder(videoProvider).description(description).build());
            tools.add(GetVideoStatusTool.builder().build());
        }
        return tools;
    }

    private static boolean imageToolAvailable(MediaProvider provider, String model) {
        if (provider == null) return false;
        return !(provider instanceof CoreAiGatewayMediaProvider) || model != null;
    }

    private static boolean videoToolAvailable(MediaProvider provider, String model) {
        if (provider == null) return false;
        return !(provider instanceof CoreAiGatewayMediaProvider) || model != null;
    }

    private static RemoteAgentToolProvider buildRemoteAgentProvider(Config config) {
        return RemoteAgentToolProvider.discover(config.remoteAgents(), config.remoteServers(), config.a2aAutoDiscover());
    }

    /**
     * Mounts enabled helpers as delegation tools. The reserved-name snapshot is taken from the
     * registry first, so a colliding helper is renamed instead of being silently shadowed.
     */
    private static HelperAgentToolProvider buildHelperProvider(Config config, ToolRegistry toolRegistry) {
        var helpers = config.helpers();
        if (helpers == null || helpers.isEmpty()) {
            return null;
        }
        var reserved = toolRegistry.materialize().getDispatchMap().keySet();
        return HelperAgentToolProvider.create(helpers, reserved, HelperService::clientOrNull, HelperService::uploaderOrNull);
    }

    private static Path userSkillsDir() {
        return Path.of(System.getProperty("user.home"), ".core-ai", "skills");
    }

    private static void configureSystemPrompt(AgentBuilder builder, Config config, String hookOutput) {
        builder.systemPromptSections(constructPromptSection(config, hookOutput));
    }

    private static List<PromptInject> constructPromptSection(Config config, String hookOutput) {
        List<PromptInject> sections = new ArrayList<>();
        sections.add(identityPrompt(config.coding, config.clientType));
        var profile = config.sessionProfile();
        if (profile != null && profile.systemPrompt() != null && !profile.systemPrompt().isBlank()) {
            sections.add(new CliAgentRolePrompt(profile.systemPrompt()));
        }
        sections.add(new CliAgentWorkingRulesPrompt());
        sections.add(new CliAgentPersonalityPrompt());
        sections.add(new CliAgentEnvironmentPrompt(config.workspace, config.clientType));
        sections.add(new CliAgentExternalContentPrompt());
        if (config.runBudget() != null) {
            sections.add(new RunBudgetPrompt(config.runBudget()));
        }
        if (managedBrowser()) {
            sections.add(new CliAgentManagedBrowserPrompt());
        }
        if (computerUseEnabled()) {
            sections.add(new CliAgentComputerUsePrompt());
        }
        sections.add(new CliAgentInstructionsPrompt(config.workspace));
        sections.addAll(PluginPromptSections.fromEnvironment());
        // changes on every write, so it sits after the stable instructions and plugin sections to keep the
        // prompt-cache prefix identical between turns
        sections.add(new CliAgentGitStatusPrompt(config.workspace));
        if (config.memoryEnabled) {
            var content = new MdMemoryProvider(config.workspace).load();
            sections.add(new MemorySystemPrompt(content));
        }
        sections.add(new CliAgentHookPrompt(hookOutput));
        return sections;
    }

    /**
     * The desktop app is a general assistant, so it gets its own identity and never the CLI coding prompt — even
     * though it reads the same {@code agent.coding.enabled} flag from the config file the CLI uses.
     */
    static PromptInject identityPrompt(boolean coding, String clientType) {
        if (CliClientType.isDesktop(clientType)) return new CliAgentAssistantPrompt();
        return coding ? new CliAgentCodeBasePrompt() : new CliAgentBasePrompt();
    }

    /** The desktop app spawns the engine with this flag; its built-in browser pane is the only browser. */
    private static boolean managedBrowser() {
        return "1".equals(System.getenv("CORE_AI_BROWSER_MANAGED"));
    }

    /** The desktop app enables this after the user turns on Computer use in Settings. */
    private static boolean computerUseEnabled() {
        return "1".equals(System.getenv("CORE_AI_COMPUTER_USE"));
    }

    /** Subagent profiles: built-in types plus the user and workspace agent directories. */
    public static AgentProfileRegistry agentProfiles(Path workspace) {
        var registry = new AgentProfileRegistry();
        registry.addProvider(new BuiltinAgentProfileProvider());

        Path userAgentsDir = Path.of(System.getProperty("user.home"), ".core-ai", "agents");
        if (Files.isDirectory(userAgentsDir)) {
            registry.addProvider(new FilesystemAgentProfileProvider(userAgentsDir, 50));
        }

        Path workspaceAgentsDir = workspace.resolve(".core-ai").resolve("agents");
        if (Files.isDirectory(workspaceAgentsDir)) {
            registry.addProvider(new FilesystemAgentProfileProvider(workspaceAgentsDir, 100));
        }

        return registry;
    }

    /**
     * Session roles: built-in session roles plus user-global agent files only. Workspace files are
     * untrusted and must not widen a session role's tool allowlist.
     */
    public static AgentProfileRegistry sessionAgentProfiles() {
        var registry = new AgentProfileRegistry();
        registry.addProvider(new BuiltinSessionProfileProvider());

        Path userAgentsDir = Path.of(System.getProperty("user.home"), ".core-ai", "agents");
        if (Files.isDirectory(userAgentsDir)) {
            registry.addProvider(new FilesystemAgentProfileProvider(userAgentsDir, 50));
        }

        return registry;
    }

    public record Config(LLMProviders providers, String modelOverride, int maxTurn,
                         PersistenceProvider persistenceProvider, Path workspace,
                         Function<String, String> askUserHandler,
                         boolean memoryEnabled,
                         boolean dailyLogsEnabled,
                         boolean coding,
                         boolean todoV2Enabled,
                         String sessionId,
                         List<A2ARemoteAgentConfig> remoteAgents,
                         List<A2ARemoteServerConfig> remoteServers,
                          Map<String, SubAgentConfig> subAgentConfigs,
                            boolean a2aAutoDiscover,
                             MediaProvider mediaProvider,
                             MediaProvider imageMediaProvider,
                             MediaProvider videoMediaProvider,
                             String defaultImageModel,
                             String defaultVideoModel,
                             String defaultImageEditModel,
                             ai.core.schedule.ScheduledTaskStore scheduledTaskStore,
                             ai.core.context.CompressionConfig compressionConfig,
                             String clientType,
                             List<HelperEntry> helpers,
                             MediaModelCatalog mediaCatalog,
                             RunBudget runBudget,
                             Set<String> disabledTools,
                             SubagentModelResolver subagentModelResolver,
                             AgentProfile sessionProfile) {
    }

    private record SkillTelemetryWiring(CliSkillTelemetryUploader uploader, CliSkillIdentityResolver resolver) {
    }
}
