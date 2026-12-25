package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.AgentBuilder;
import ai.core.agent.AttachedContent;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.agent.ExecutionContext;
import ai.core.tool.wait.WaitCapability;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.media.MediaProvider;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.gateway.ContextualMediaProvider;
import ai.core.server.gateway.GatewayMediaProvider;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.gateway.MediaJobOwner;
import ai.core.sandbox.Sandbox;
import ai.core.telemetry.AgentTracer;
import ai.core.server.artifact.AgentRunArtifactSink;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.artifact.ServerImageOutputSink;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.agent.AssistantBehaviorPrompt;
import ai.core.server.agent.UserIdentityPrompt;
import ai.core.server.dataset.DatasetRecordService;
import ai.core.server.dataset.DatasetService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.evaluation.service.EvalConversationHistory;
import ai.core.server.evaluation.service.EvalMockToolProvider;
import ai.core.server.file.FileDownloadUrlResolver;
import ai.core.server.file.FileService;
import ai.core.server.memory.AgentMemoryService;
import ai.core.server.memory.MemoryCapability;
import ai.core.server.memory.experiment.AgentMemoryExperimentService;
import ai.core.server.sandbox.SandboxLifecycle;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.skill.SkillService;
import ai.core.server.skill.SkillToolAssembler;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.tool.CallerContexts;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.session.SessionDatasetHelper;
import ai.core.server.session.SessionReadService;
import ai.core.server.session.SessionSearchService;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.tools.GenerateImageTool;
import ai.core.tool.tools.GetVideoStatusTool;
import ai.core.tool.tools.InternalUrlResolver;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds agents for run execution. Extracted from AgentRunner to keep the file under the 450-line limit.
 *
 * @author stephen
 */
public class AgentRunBuilder {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunBuilder.class);

    static String safeNodeName(AgentDefinition definition) {
        var name = definition.name != null && !definition.name.isBlank() ? definition.name : "agent-" + definition.id;
        return name.trim().replaceAll("[\\s<|\\\\/>]+", "-");
    }

    private static void putModel(Map<String, Object> variables, String key, String model) {
        if (model != null) variables.put(key, model);
    }

    static String appendSopPriorityDeclaration(String systemPrompt) {
        var declaration = "\n\n## Behavior Rules\n\n"
                + "1. The current Skill SOP is your only behavior specification. Follow the SOP step order\n"
                + "   exactly — do NOT skip, merge, or modify any step.\n"
                + "2. Historical patterns in Memory are supplementary reference only. Use the search_memory\n"
                + "   tool to look them up when helpful, but NEVER substitute them for SOP steps.\n"
                + "3. When SOP and Memory conflict, SOP ALWAYS takes priority.\n";
        var text = systemPrompt != null ? systemPrompt : "";
        return declaration + text;
    }

    @Inject
    ToolRegistryService toolRegistryService;
    @Inject
    SkillToolAssembler skillToolAssembler;
    @Inject
    SkillService skillService;
    @Inject
    RunHarnessCounters harnessCounters;
    @Inject
    SubAgentAssembler subAgentAssembler;
    @Inject
    SystemPromptService systemPromptService;
    @Inject
    AgentMemoryService agentMemoryService;
    @Inject
    SessionSearchService sessionSearchService;
    @Inject
    SessionReadService sessionReadService;
    @Inject
    AgentMemoryExperimentService memoryExperimentService;
    @Inject
    FileService fileService;
    @Inject
    PublicUrlConfiguration publicUrlConfiguration;
    @Inject
    SessionAttachmentRefRepository attachmentRepository;
    @Inject
    DatasetService datasetService;
    @Inject
    DatasetRecordService datasetRecordService;
    @Inject
    LLMProviders llmProviders;
    @Inject
    MediaProvider mediaProvider;
    @Inject
    ai.core.decision.DecisionProvider decisionProvider;
    @Inject
    SystemSettingsService systemSettingsService;
    @Inject
    GatewayRoutingEngine gatewayRoutingEngine;
    @Inject
    ApiUserQuotaService apiUserQuotaService;
    @Inject
    LLMCallExecutor llmCallExecutor;
    @Inject
    AgentTracer agentTracer;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    AgentRunLifecycleTransitions lifecycleTransitions;
    @Inject
    ai.core.server.project.ProjectArtifactBinder artifactBinder;
    @Inject
    UserStore userStore;
    @Inject
    ai.core.server.asynctask.AsyncToolTaskService asyncToolTaskService;

    private SessionDatasetHelper datasetHelper;

    private SessionDatasetHelper datasetHelper() {
        if (datasetHelper == null) datasetHelper = new SessionDatasetHelper(datasetService, datasetRecordService);
        return datasetHelper;
    }

    Agent buildAgent(AgentRun runEntity, AgentDefinition definition, Sandbox sandbox, Map<String, Object> variables,
                     List<LLMCallRequest.Attachment> attachments) {
        var config = definition.publishedConfig;
        var mockConfigJson = EvalMockToolProvider.extractConfig(variables);
        var registry = mockConfigJson != null
            ? EvalMockToolProvider.createIsolatedRegistry(mockConfigJson)
            : resolveToolRegistry(config, definition, runEntity);
        var context = buildExecutionContext(runEntity, definition, sandbox, variables);
        if (mockConfigJson == null) {
            context.setToolApprovalPolicy(AgentRunResumeBuilder.resolvePolicy(config, definition, toolRegistryService));
        }
        if (attachments != null && !attachments.isEmpty()) {
            context.setAttachedContents(attachments.stream().map(this::toAttachedContent).toList());
        }
        if (mockConfigJson == null) {
            attachSkillsAndSubAgents(config, definition, registry, runEntity);
            MemoryCapability.attach(registry, context, definition, agentMemoryService, sessionSearchService, sessionReadService);
        }
        var builder = createBaseBuilder(definition, registry, context);
        configureAgentBuilder(builder, config, definition, runEntity, context, sandbox);
        AgentHarnessAssembler.apply(builder, definition, context, skillService, agentTracer);
        var agent = builder.build();
        var evalHistoryJson = EvalConversationHistory.extractHistoryJson(variables);
        if (evalHistoryJson != null) {
            agent.restoreHistory(EvalConversationHistory.deserializeMessages(evalHistoryJson));
        }
        if (mockConfigJson != null) {
            registry.unregisterProvider(ToolProvider.BUILTIN_MULTIMODAL);
        }
        agent.setAuthenticated(true);
        return agent;
    }

    void configureAgentBuilder(AgentBuilder builder, AgentPublishedConfig config, AgentDefinition definition,
                               AgentRun runEntity, ExecutionContext context, Sandbox sandbox) {
        var enableMemory = config != null ? config.enableMemory : definition.enableMemory;
        var systemPrompt = resolveSystemPromptWithPriority(config, definition, enableMemory);
        var model = resolveModel(config, definition);
        var multiModalModel = resolveMultiModalModel(config, definition);
        var temperature = config != null ? config.temperature : definition.temperature;
        var thinkingEffort = resolveThinkingEffort(config, definition);
        var maxTurns = config != null ? config.maxTurns : definition.maxTurns;
        if (systemPrompt != null) builder.systemPrompt(systemPrompt);
        if (model != null) builder.model(model);
        if (multiModalModel != null) {
            builder.multiModalModel(multiModalModel);
        } else if (model == null) {
            var mmModel = llmProviders.getProvider().config.getMultiModalModel();
            if (mmModel != null) builder.multiModalModel(mmModel);
        }
        var preferCaptionPath = config != null && config.preferCaptionPath != null ? config.preferCaptionPath : definition.preferCaptionPath;
        if (Boolean.TRUE.equals(preferCaptionPath)) builder.preferCaptionPath(true);
        if (temperature != null) builder.temperature(temperature);
        if (thinkingEffort != null) builder.reasoningEffort(thinkingEffort);
        if (maxTurns != null) builder.maxTurn(maxTurns);
        var datasetVars = datasetHelper().buildDatasetSystemVars(AgentDefinitionService.resolveDatasetConfig(definition));
        if (datasetVars != null) datasetVars.forEach(builder::extraSystemVariable);
        if (AgentMemoryService.memoryEnabled(enableMemory)) attachMemoryExperiment(builder, definition, runEntity.id);
        if (context.getPromptSections() != null) context.getPromptSections().forEach(builder::systemPromptSection);
        if (sandbox != null) {
            builder.addAgentLifecycle(new SandboxLifecycle(fileService,
                    new AgentRunArtifactSink(runEntity.id, agentRunStore, artifactBinder), publicUrlConfiguration,
                    attachmentRepository));
        }
    }

    AttachedContent toAttachedContent(LLMCallRequest.Attachment attachment) {
        var type = AttachedContent.AttachedContentType.valueOf(attachment.type.name());
        if (type == AttachedContent.AttachedContentType.VIDEO) {
            return AttachedContent.ofReference(attachment.url, attachment.mediaType, null);
        }
        if (attachment.data != null) {
            return AttachedContent.ofBase64(attachment.data, attachment.mediaType, type);
        }
        return AttachedContent.ofUrl(attachment.url, type);
    }

    ExecutionContext buildExecutionContext(AgentRun runEntity, AgentDefinition definition, Sandbox sandbox, Map<String, Object> variables) {
        var context = ExecutionContext.builder()
                .sessionId("run:" + runEntity.id)
                .userId(definition.userId)
                .asyncTaskManager(asyncToolTaskService.manager())
                .customVariables(variables)
                .customVariable(InternalUrlResolver.CONTEXT_KEY, new FileDownloadUrlResolver(fileService, publicUrlConfiguration.value()))
                .customVariable(GenerateImageTool.IMAGE_OUTPUT_SINK_CONTEXT_KEY,
                        new ServerImageOutputSink(definition.userId, fileService,
                                new AgentRunArtifactSink(runEntity.id, agentRunStore, artifactBinder), publicUrlConfiguration))
                .customVariable(GetVideoStatusTool.VIDEO_OUTPUT_SINK_CONTEXT_KEY,
                        new ServerImageOutputSink(definition.userId, fileService,
                                new AgentRunArtifactSink(runEntity.id, agentRunStore, artifactBinder), publicUrlConfiguration))
                .customVariables(mediaModelVariables())
                .waitCapability(WaitCapability.DISABLED)
                .build();
        // quota metering per LLM call: sub-agents and tool-internal calls share this context, so the
        // whole run's token usage is accounted against the run initiator (runEntity.userId) synchronously
        context.setTokenCostCallback(usage -> apiUserQuotaService.recordUsage(runEntity.userId,
                usage.getPromptTokens(), usage.getCompletionTokens()));
        context.setDecisionProvider(decisionProvider);
        // caller identity follows the run initiator (runEntity.userId), not the agent definition owner
        var caller = userStore.get(runEntity.userId).orElse(null);
        context.setCaller(CallerContexts.fromUser(caller));
        UserIdentityPrompt.attach(context, definition, caller);
        AssistantBehaviorPrompt.attach(context, definition);
        if (sandbox != null) context.sandbox(sandbox);
        if (mediaProvider instanceof GatewayMediaProvider gatewayMediaProvider) {
            var contextualProvider = new ContextualMediaProvider(gatewayMediaProvider,
                    new MediaJobOwner(definition.userId, context.getSessionId(), runEntity.id));
            context.setImageMediaProvider(contextualProvider);
            context.setVideoMediaProvider(contextualProvider);
        } else if (mediaProvider != null) {
            context.setImageMediaProvider(mediaProvider);
            context.setVideoMediaProvider(mediaProvider);
        }
        return context;
    }

    private Map<String, Object> mediaModelVariables() {
        var variables = new HashMap<String, Object>();
        putModel(variables, "media.caption.model", systemSettingsService.captionImageModel());
        putModel(variables, "media.summarize_pdf.model", systemSettingsService.summarizePdfModel());
        putModel(variables, "media.image.model", systemSettingsService.imageGenerationModel());
        putModel(variables, "media.video.model", systemSettingsService.videoGenerationModel());
        return variables;
    }

    private String resolveModel(AgentPublishedConfig config, AgentDefinition definition) {
        var model = config != null ? config.model : definition.model;
        // the model configured on the settings page wins over the gateway default, the gateway default
        // wins over the legacy config; treat blank as unset since the UI clears the field to an empty string
        if (model == null || model.isBlank()) model = systemSettingsService.configuredLlmModel();
        if (model == null || model.isBlank()) model = gatewayRoutingEngine.defaultChatModelId(GatewayTrafficPlane.AGENT);
        if (model == null || model.isBlank()) model = systemSettingsService.llmModel();
        return model;
    }

    private String resolveMultiModalModel(AgentPublishedConfig config, AgentDefinition definition) {
        var mmm = config != null ? config.multiModalModel : definition.multiModalModel;
        if (mmm == null || mmm.isBlank()) mmm = systemSettingsService.captionImageModel();
        return mmm;
    }

    private ReasoningEffort resolveThinkingEffort(AgentPublishedConfig config, AgentDefinition definition) {
        var value = config != null ? config.thinkingEffort : definition.thinkingEffort;
        return ReasoningEffort.fromString(value);
    }

    void attachSkillsAndSubAgents(AgentPublishedConfig config, AgentDefinition definition,
                                  ToolRegistry registry, AgentRun runEntity) {
        skillToolAssembler.attach(config != null ? config.skillIds : definition.skillIds, registry);
        var subAgents = subAgentAssembler.assemble(
            config != null ? config.subAgentIds : definition.subAgentIds, runEntity.id, runEntity.userId);
        if (!subAgents.isEmpty()) {
            registry.registerProvider(ListToolProvider.of("sub-agents", new ArrayList<>(subAgents)));
        }
    }

    private void attachMemoryExperiment(AgentBuilder builder, AgentDefinition definition, String runId) {
        var memoryInject = memoryExperimentService.prepareAndRecord(definition.id, "run:" + runId, runId);
        if (memoryInject != null) {
            builder.systemPromptSection(memoryInject);
        }
    }

    void updateRunStatus(AgentRun runEntity, RunStatus status, String output, String error, Agent agent) {
        updateRunStatus(runEntity, status, output, error, null, agent);
    }

    void updateRunStatus(AgentRun runEntity, RunStatus status, String output, String error, String errorStack, Agent agent) {
        var latestRun = agentRunStore.get(runEntity.id).orElse(runEntity);
        runEntity.artifacts = latestRun.artifacts;
        if ((runEntity.traceId == null || runEntity.traceId.isBlank()) && latestRun.traceId != null && !latestRun.traceId.isBlank()) {
            runEntity.traceId = latestRun.traceId;
        }
        runEntity.status = status;
        runEntity.output = output;
        runEntity.error = error;
        runEntity.errorStack = errorStack;
        runEntity.completedAt = ZonedDateTime.now();

        AgentHarnessAssembler.populateRunTelemetry(runEntity, agent);
        if (agent != null) runEntity.transcript = buildTranscript(agent);

        var transitions = lifecycleTransitions != null
                ? lifecycleTransitions : AgentRunLifecycleTransitions.withoutEvents(agentRunStore);
        if (transitions.finishInTransaction(runEntity)) {
            AgentHarnessAssembler.countCommitted(runEntity, agent, harnessCounters);
        } else {
            LOGGER.info("run already finished, keep its terminal status, runId={}, ignoredStatus={}", runEntity.id, status);
        }
    }

    List<TranscriptEntry> buildTranscript(Agent agent) {
        return AgentTranscriptBuilder.fromAgent(agent);
    }

    List<TranscriptEntry> buildLLMCallTranscript(String systemPrompt, String input, String output) {
        var transcript = new ArrayList<TranscriptEntry>();
        if (systemPrompt != null) {
            var systemEntry = new TranscriptEntry();
            systemEntry.timestamp = ZonedDateTime.now();
            systemEntry.role = "system";
            systemEntry.content = systemPrompt;
            transcript.add(systemEntry);
        }
        var userEntry = new TranscriptEntry();
        userEntry.timestamp = ZonedDateTime.now();
        userEntry.role = "user";
        userEntry.content = input;
        transcript.add(userEntry);

        var assistantEntry = new TranscriptEntry();
        assistantEntry.timestamp = ZonedDateTime.now();
        assistantEntry.role = "assistant";
        assistantEntry.content = output;
        transcript.add(assistantEntry);
        return transcript;
    }

    void extractDatasetRecords(String output, AgentDefinition definition, String runId, String agentId, ZonedDateTime runStartedAt) {
        if (output == null || output.isBlank()) return;
        var outputDatasetId = AgentDefinitionService.resolveOutputDatasetId(definition);
        if (outputDatasetId == null) return;
        try {
            var dataset = datasetService.get(outputDatasetId);
            if (dataset == null) {
                LOGGER.warn("output dataset not found, datasetId={}, runId={}", outputDatasetId, runId);
                return;
            }
            var data = llmCallExecutor.extractStructured(output, dataset, definition);
            if (data != null && !data.isEmpty()) {
                datasetRecordService.insert(new DatasetRecordService.InsertRequest(
                        dataset.id, agentId, runId, runStartedAt, data, definition.userId, definition.userId));
            }
        } catch (Exception e) {
            LOGGER.warn("failed to extract dataset record, datasetId={}, runId={}, cause={}", outputDatasetId, runId, e.getClass().getSimpleName());
        }
    }

    private String resolveSystemPrompt(AgentPublishedConfig config, AgentDefinition definition) {
        var promptId = config != null ? config.systemPromptId : definition.systemPromptId;
        if (promptId != null && !promptId.isBlank()) {
            return systemPromptService.resolveContent(promptId);
        }
        return config != null ? config.systemPrompt : definition.systemPrompt;
    }

    ToolRegistry resolveToolRegistry(AgentPublishedConfig config, AgentDefinition definition, AgentRun runEntity) {
        List<ToolRef> toolRefs;
        if (config != null) {
            toolRefs = config.tools != null ? config.tools : List.of();
        } else if (definition.tools != null && !definition.tools.isEmpty()) {
            toolRefs = definition.tools;
        } else {
            toolRefs = List.of();
        }
        var registry = toolRegistryService.resolveToToolRegistry(toolRefs, runEntity.id, runEntity.userId);
        datasetHelper().addDatasetToolsToRegistry(registry,
                AgentDefinitionService.resolveDatasetConfig(definition), definition.id, runEntity.id);
        return registry;
    }

    private String resolveSystemPromptWithPriority(AgentPublishedConfig config, AgentDefinition definition, Boolean enableMemory) {
        var systemPrompt = resolveSystemPrompt(config, definition);
        var datasetConfig = AgentDefinitionService.resolveDatasetConfig(definition);
        if (datasetConfig != null && !datasetConfig.isEmpty()) {
            systemPrompt = datasetHelper().appendDatasetInstructions(systemPrompt, datasetConfig);
        }
        if (AgentMemoryService.memoryEnabled(enableMemory)) {
            systemPrompt = appendSopPriorityDeclaration(systemPrompt);
        }
        return systemPrompt;
    }

    AgentBuilder createBaseBuilder(AgentDefinition definition, ToolRegistry registry, ExecutionContext context) {
        return Agent.builder()
                .name(safeNodeName(definition))
                .id(definition.id)
                .description(definition.description != null ? definition.description : definition.name)
                .llmProvider(llmProviders.getProvider())
                .toolRegistry(registry)
                .executionContext(context)
                .tracer(agentTracer);
    }
}


