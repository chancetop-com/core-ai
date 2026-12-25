package ai.core.server.agent;

import ai.core.agent.Agent;
import ai.core.agent.AgentBuilder;
import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.api.server.session.SessionConfig;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.persistence.PersistenceProviders;
import ai.core.telemetry.AgentTracer;
import ai.core.server.approval.AgentToolApprovalPolicyResolver;
import ai.core.server.dataset.DatasetRecordService;
import ai.core.server.dataset.DatasetService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolRegistryEntry;
import ai.core.server.event.ConsultSubAgentToolCall;
import ai.core.server.event.DetachedAgentInvocationService;
import ai.core.server.event.DispatchSubAgentToolCall;
import ai.core.server.event.ForkConsultationService;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.session.SessionDatasetHelper;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.run.AgentHarnessAssembler;
import ai.core.server.skill.SkillService;
import ai.core.server.skill.SkillToolAssembler;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.util.IdLists;
import ai.core.prompt.PromptInject;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.tool.tools.SubAgentToolCall;
import core.framework.inject.Inject;
import core.framework.util.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds sub-agents (tools + skills included) from agent definitions.
 * Session rebuilds use the current published harness snapshot for the configured agent ID.
 * Shared by the run path (AgentRunner) and the session path (SessionSubAgentManager) so both assemble
 * sub-agents identically — in particular both wire skills, which previously only the top-level agent did.
 *
 * @author Xander
 */
public class SubAgentAssembler {
    private static String normalizeThinkingEffort(String value) {
        var effort = ReasoningEffort.fromString(value);
        return effort != null ? effort.name().toLowerCase(Locale.ROOT) : null;
    }

    public static String normalizedAgentName(String name) {
        return name != null && !name.isBlank() ? name.trim().replaceAll("[\\s<|\\\\/>]+", "-") : "assistant";
    }

    public static String dispatchToolName(String normalizedName) {
        return "dispatch_" + normalizedName;
    }

    private final Logger logger = LoggerFactory.getLogger(SubAgentAssembler.class);

    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    ToolRegistryService toolRegistryService;
    @Inject
    SystemPromptService systemPromptService;
    @Inject
    LLMProviders llmProviders;
    @Inject
    PersistenceProviders persistenceProviders;
    @Inject
    SkillToolAssembler skillToolAssembler;
    @Inject
    SkillService skillService;
    @Inject
    SystemSettingsService systemSettingsService;
    @Inject
    GatewayRoutingEngine gatewayRoutingEngine;
    @Inject
    AgentTracer agentTracer;
    @Inject
    DatasetService datasetService;
    @Inject
    DatasetRecordService datasetRecordService;

    private volatile DetachedAgentInvocationService detachedInvocationService;
    private volatile ForkConsultationService forkConsultationService;
    private SessionDatasetHelper datasetHelper;

    public void setDetachedAgentInvocationService(DetachedAgentInvocationService detachedInvocationService) {
        this.detachedInvocationService = detachedInvocationService;
    }

    public void setForkConsultationService(ForkConsultationService forkConsultationService) {
        this.forkConsultationService = forkConsultationService;
    }

    private SessionDatasetHelper datasetHelper() {
        if (datasetHelper == null) datasetHelper = new SessionDatasetHelper(datasetService, datasetRecordService);
        return datasetHelper;
    }

    /**
     * Loads sub-agent definitions by id and wraps each as a callable tool.
     * A missing or broken sub-agent is logged and skipped so it never blocks the parent agent from starting.
     */
    public List<SubAgentToolCall> assemble(List<String> subAgentIds, String sessionId) {
        return assemble(subAgentIds, sessionId, null);
    }

    public List<SubAgentToolCall> assemble(List<String> subAgentIds, String sessionId, String callerUserId) {
        var ids = IdLists.clean(subAgentIds);
        if (ids.isEmpty()) return List.of();
        var tools = new ArrayList<SubAgentToolCall>();
        for (var id : ids) {
            try {
                var definition = agentDefinitionStore.get(id)
                        .orElseThrow(() -> new RuntimeException("subagent not found, id=" + id));
                tools.add(lazySubAgentTool(definition, sessionId, callerUserId));
                logger.info("assembled subagent lazily {} (id={})", definition.name, id);
            } catch (Exception e) {
                logger.warn("failed to assemble subagent id={}: {}", id, e.getMessage());
            }
        }
        return tools;
    }

    public List<ToolCall> assembleForSession(AgentDefinition parentDefinition, List<String> subAgentIds,
                                             List<String> subAgentDispatchIds, String sessionId, String callerUserId) {
        var ids = IdLists.clean(subAgentIds);
        if (ids.isEmpty()) return List.of();
        var dispatchSet = new HashSet<>(IdLists.cleanSubset(subAgentDispatchIds, ids));
        var tools = new ArrayList<ToolCall>();
        var seenNames = new HashSet<String>();
        for (var id : ids) {
            var definition = agentDefinitionStore.get(id).orElse(null);
            if (definition == null) {
                logger.warn("failed to assemble subagent id={}: subagent not found", id);
                continue;
            }
            List<ToolCall> created;
            try {
                created = dispatchSet.contains(id)
                        ? List.of(consultSubAgentTool(definition, callerUserId),
                        dispatchSubAgentTool(parentDefinition, definition, callerUserId))
                        : List.of(lazySubAgentTool(definition, sessionId, callerUserId));
            } catch (Exception e) {
                logger.warn("failed to assemble subagent id={}: {}", id, e.getMessage());
                continue;
            }
            for (var tool : created) {
                if (!seenNames.add(tool.getName().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("subagent tool name conflict: " + tool.getName());
                }
            }
            tools.addAll(created);
        }
        return tools;
    }

    public ToolCall consultSubAgentTool(AgentDefinition definition, String callerUserId) {
        requireUsablePublishedSubAgent(definition);
        return ConsultSubAgentToolCall.create(normalizedAgentName(definition.name), definition, callerUserId,
                forkConsultationService);
    }

    public ToolCall dispatchSubAgentTool(AgentDefinition parentDefinition, AgentDefinition definition, String callerUserId) {
        requireUsablePublishedSubAgent(definition);
        var toolName = dispatchToolName(normalizedAgentName(definition.name));
        return DispatchSubAgentToolCall.create(toolName, parentDefinition, definition, callerUserId, detachedInvocationService);
    }

    /**
     * Exposes the subagent as a callable tool without building the agent. Building it resolves its tool
     * registry, which starts sandbox-hosted MCP servers — that must happen on first use, not when the
     * parent session or run is created.
     */
    public SubAgentToolCall lazySubAgentTool(AgentDefinition definition, String sessionId, String callerUserId) {
        requireUsablePublishedSubAgent(definition);
        return SubAgentToolCall.builder()
                .lazySubAgent(normalizedAgentName(definition.name), definition.description,
                        () -> buildSubAgent(definition, sessionId, callerUserId))
                .build();
    }

    public Agent buildSubAgent(AgentDefinition definition, String sessionId) {
        return buildSubAgent(definition, sessionId, null);
    }

    public Agent buildSubAgent(AgentDefinition definition, String sessionId, String callerUserId) {
        requireUsablePublishedSubAgent(definition);
        var config = toSessionConfig(definition);
        var toolRegistry = resolveToolsToRegistry(definition, sessionId, callerUserId);
        var datasetConfig = AgentDefinitionService.resolveDatasetConfig(definition);
        Map<String, Object> extraVars = null;
        if (datasetConfig != null && !datasetConfig.isEmpty()) {
            datasetHelper().addDatasetToolsToRegistry(toolRegistry, datasetConfig, definition.id, sessionId);
            config.systemPrompt = datasetHelper().appendDatasetInstructions(config.systemPrompt, datasetConfig);
            extraVars = datasetHelper().buildDatasetSystemVars(datasetConfig);
        }
        skillToolAssembler.attach(resolveSkillIds(definition), toolRegistry);
        var childContext = ExecutionContext.builder().sessionId(sessionId).userId(callerUserId).build();
        var childTools = definition.publishedConfig != null ? definition.publishedConfig.tools : definition.tools;
        var entries = toolRegistryService != null ? toolRegistryService.listTools(null) : List.<ToolRegistryEntry>of();
        childContext.setToolApprovalPolicy(AgentToolApprovalPolicyResolver.resolve(childTools, entries));
        var bc = new BuildAgentConfig(config, toolRegistry, childContext, definition.name, extraVars, definition.id, null, null, null);
        return buildAgent(bc, definition);
    }

    private List<String> resolveSkillIds(AgentDefinition definition) {
        var source = definition.publishedConfig;
        return source != null ? source.skillIds : definition.skillIds;
    }

    public ToolRegistry resolveToolsToRegistry(AgentDefinition definition, String sessionId) {
        return resolveToolsToRegistry(definition, sessionId, null);
    }

    public ToolRegistry resolveToolsToRegistry(AgentDefinition definition, String sessionId, String callerUserId) {
        requireUsablePublishedSubAgent(definition);
        return resolveConfiguredToolsToRegistry(definition.publishedConfig.tools, sessionId, callerUserId, false);
    }

    public ToolRegistry resolveTopLevelToolsToRegistry(AgentDefinition definition, String sessionId,
                                                       String callerUserId) {
        var source = definition.publishedConfig;
        var tools = source != null ? source.tools : definition.tools;
        // top-level tools belong to a long-lived chat session and must not hold session creation
        // while a sandbox-hosted MCP server downloads its package
        return resolveConfiguredToolsToRegistry(tools, sessionId, callerUserId, true);
    }

    private ToolRegistry resolveConfiguredToolsToRegistry(List<ToolRef> tools, String sessionId,
                                                          String callerUserId, boolean chatSessionTools) {
        if (tools == null || tools.isEmpty()) return ToolRegistryFactory.createEmpty();
        return chatSessionTools
            ? toolRegistryService.resolveToToolRegistryForChatSession(tools, sessionId, callerUserId)
            : toolRegistryService.resolveToToolRegistry(tools, sessionId, callerUserId);
    }

    public List<ToolCall> resolveTools(AgentDefinition definition, String sessionId) {
        return resolveTools(definition, sessionId, null);
    }

    public List<ToolCall> resolveTools(AgentDefinition definition, String sessionId, String callerUserId) {
        requireUsablePublishedSubAgent(definition);
        var tools = definition.publishedConfig.tools;
        return tools != null && !tools.isEmpty()
            ? toolRegistryService.resolveToolRefs(tools, sessionId, callerUserId)
            : List.of();
    }

    public SessionConfig toSessionConfig(AgentDefinition definition) {
        var config = new SessionConfig();
        var source = definition.publishedConfig;
        var hasSource = source != null;
        var systemPromptId = hasSource ? source.systemPromptId : definition.systemPromptId;
        var inlineSystemPrompt = hasSource ? source.systemPrompt : definition.systemPrompt;
        config.systemPrompt = !Strings.isBlank(systemPromptId) ? systemPromptService.resolveContent(systemPromptId) : inlineSystemPrompt;
        config.model = hasSource ? source.model : definition.model;
        config.multiModalModel = hasSource ? source.multiModalModel : definition.multiModalModel;
        config.preferCaptionPath = hasSource ? source.preferCaptionPath : definition.preferCaptionPath;
        config.temperature = hasSource ? source.temperature : definition.temperature;
        config.reasoningEffort = normalizeThinkingEffort(hasSource ? source.thinkingEffort : definition.thinkingEffort);
        config.maxTurns = hasSource ? source.maxTurns : definition.maxTurns;
        return config;
    }

    private void requireUsablePublishedSubAgent(AgentDefinition definition) {
        if (!AgentDependencyAccessPolicy.hasUsablePublishedSubAgent(definition)) {
            throw new IllegalArgumentException("sub-agent is unavailable");
        }
    }

    public Agent buildAgent(BuildAgentConfig c) {
        var definition = agentDefinitionStore == null || Strings.isBlank(c.agentId) ? null : agentDefinitionStore.get(c.agentId).orElse(null);
        return buildAgent(c, definition);
    }

    private Agent buildAgent(BuildAgentConfig c, AgentDefinition definition) {
        var llmProvider = llmProviders.getProvider();
        boolean detachedNoTools = c.context != null
                && Boolean.TRUE.equals(c.context.getCustomVariables().get(ChatSession.CTX_DETACHED_NO_TOOLS));
        var builder = Agent.builder()
                .name(normalizedAgentName(c.agentName))
                .llmProvider(llmProvider)
                .toolRegistry(c.toolRegistry)
                .temperature(c.config != null && c.config.temperature != null ? c.config.temperature : 0.8)
                .tracer(agentTracer);
        if (!Strings.isBlank(c.agentId)) builder.id(c.agentId);
        configureModelAndPrompt(builder, c.config, llmProvider, detachedNoTools);
        if (c.context != null) builder.executionContext(c.context);
        var provider = persistenceProviders.getDefaultPersistenceProvider();
        if (provider != null) builder.persistenceProvider(provider);
        if (c.extraSystemVars != null) c.extraSystemVars.forEach(builder::extraSystemVariable);
        if (c.extraLifecycles != null && !c.extraLifecycles.isEmpty()) builder.agentLifecycle(c.extraLifecycles);
        if (c.memoryInject != null) builder.systemPromptSection(c.memoryInject);
        if (c.channelInject != null) builder.systemPromptSection(c.channelInject);
        if (c.context != null) c.context.getPromptSections().forEach(builder::systemPromptSection);
        if (!detachedNoTools) AgentHarnessAssembler.apply(builder, definition, c.context, skillService);
        return builder.build();
    }

    private void configureModelAndPrompt(AgentBuilder builder, SessionConfig config, LLMProvider llmProvider,
                                         boolean detachedNoTools) {
        var model = config != null && config.model != null && !config.model.isBlank()
                ? config.model : resolveDefaultModel();
        builder.systemPrompt(config != null && config.systemPrompt != null
                ? config.systemPrompt : "You are a helpful AI assistant.");
        if (model != null) builder.model(model);
        if (!detachedNoTools) {
            configureMultiModalModel(builder, config, llmProvider);
            if (config != null && Boolean.TRUE.equals(config.preferCaptionPath)) builder.preferCaptionPath(true);
        }
        if (config != null && config.reasoningEffort != null) {
            builder.reasoningEffort(ReasoningEffort.fromString(config.reasoningEffort));
        }
        if (config != null && config.maxTurns != null) builder.maxTurn(config.maxTurns);
    }

    // mirrors AgentRunBuilder.resolveModel: the settings page model wins over the gateway default,
    // and the gateway default wins over the static provider default (which is a legacy prefixed name)
    private String resolveDefaultModel() {
        var model = systemSettingsService.configuredLlmModel();
        if (model == null || model.isBlank()) model = gatewayRoutingEngine.defaultChatModelId(GatewayTrafficPlane.AGENT);
        if (model == null || model.isBlank()) model = systemSettingsService.llmModel();
        return model;
    }

    private void configureMultiModalModel(AgentBuilder builder, SessionConfig config, LLMProvider llmProvider) {
        var mmModel = resolveMultiModalModel(config, llmProvider);
        if (mmModel != null) builder.multiModalModel(mmModel);
    }

    // mirrors AgentRunBuilder: a pinned text-only model still needs a vision fallback when images appear,
    // otherwise the upstream rejects the request with 400
    private String resolveMultiModalModel(SessionConfig config, LLMProvider llmProvider) {
        if (config != null && config.multiModalModel != null) return config.multiModalModel;
        var mmModel = systemSettingsService.captionImageModel();
        return mmModel != null ? mmModel : llmProvider.config.getMultiModalModel();
    }

    public record BuildAgentConfig(SessionConfig config, ToolRegistry toolRegistry, ExecutionContext context,
                                    String agentName, Map<String, Object> extraSystemVars, String agentId,
                                    List<AbstractLifecycle> extraLifecycles, PromptInject memoryInject,
                                    PromptInject channelInject) {
    }
}
