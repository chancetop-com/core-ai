package ai.core.agent;

import ai.core.agent.doomloop.DoomLoopLifecycle;
import ai.core.agent.doomloop.DoomLoopStrategy;
import ai.core.agent.doomloop.ErrorStreakStrategy;
import ai.core.agent.doomloop.RepetitiveCallStrategy;
import ai.core.agent.doomloop.TaskReminderStrategy;
import ai.core.agent.doomloop.TodoReminderStrategy;
import ai.core.agent.guard.CompletionGuard;
import ai.core.agent.guard.JsonSchemaCompletionGuard;
import ai.core.agent.lifecycle.ResponseValidationLifecycle;
import ai.core.agent.todo.TodoCompletionGuard;
import ai.core.context.Compression;
import ai.core.context.CompressionLifecycle;
import ai.core.context.ToolCallPruning;
import ai.core.context.ToolCallPruningLifecycle;
import ai.core.memory.MemoryConfig;
import ai.core.memory.MemoryLifecycle;
import ai.core.prompt.PromptInject;
import ai.core.prompt.langfuse.LangfusePrompt;
import ai.core.prompt.langfuse.LangfusePromptProvider;
import ai.core.prompt.langfuse.LangfusePromptProviderRegistry;
import ai.core.rag.RagConfig;
import ai.core.tool.registry.BuiltinToolProvider;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolExposure;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.tool.tools.CaptionImageTool;
import ai.core.tool.tools.SkillTool;
import ai.core.tool.tools.ToolActivationTool;
import ai.core.tool.tools.WriteTodoTaskTool;
import ai.core.tool.tools.WriteTodosTool;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * @author stephen
 */
final class AgentAssembler {

    static void assemble(AgentBuilder builder, Agent agent) {
        agent.systemPrompt = builder.systemPrompt;
        agent.systemPromptAppendix = builder.systemPromptAppendix;
        agent.promptTemplate = builder.promptTemplate == null ? "" : builder.promptTemplate;
        agent.maxTurnNumber = normalizeMaxTurnNumber(builder.maxTurnNumber);
        agent.turnTimeoutSeconds = builder.turnTimeoutSeconds;
        agent.temperature = builder.temperature;
        agent.model = builder.model;
        agent.multiModalModel = builder.multiModalModel;
        agent.preferCaptionPath = builder.preferCaptionPath;
        agent.llmProvider = builder.llmProvider;
        if (agent.llmProvider == null) {
            throw new Error("llmProvider is required for agent, please set it with llmProvider() method");
        }
        agent.toolRegistry = builder.toolRegistry;
        agent.subAgents = builder.subAgents;
        agent.ragConfig = builder.ragConfig;
        agent.useGroupContext = builder.useGroupContext;
        agent.setPersistence(new AgentPersistence());
        agent.agentLifecycles = new ArrayList<>(builder.agentLifecycles);
        agent.compression = builder.compression;
        if (agent.compression != null) {
            agent.compression.onLlmUsage((model, usage) -> {
                agent.addLlmUsage(model, usage);
                var budget = agent.getExecutionContext().getRunBudget();
                if (budget != null) {
                    budget.recordExternalUsage("compression", model, usage);
                }
            });
        }
        agent.reasoningEffort = builder.reasoningEffort;
        configureGuards(builder, agent);
        if (agent.ragConfig == null) {
            agent.ragConfig = new RagConfig();
        }
        agent.getSystemVariables().putAll(builder.extraSystemVariables);
    }

    private static int normalizeMaxTurnNumber(Integer maxTurnNumber) {
        if (maxTurnNumber == null) return 100;
        return maxTurnNumber <= 0 ? Integer.MAX_VALUE : maxTurnNumber;
    }

    private static void configureGuards(AgentBuilder builder, Agent agent) {
        agent.harnessOptions = builder.harnessOptions;
        agent.responseFormat = builder.responseFormat;
        var guards = new ArrayList<CompletionGuard>();
        if (builder.responseSchema != null) guards.add(new JsonSchemaCompletionGuard(builder.responseSchema));
        agent.todoCompletionGuard = new TodoCompletionGuard(builder.todoCompletionGuardConfig);
        guards.add(agent.todoCompletionGuard);
        guards.addAll(builder.completionGuards);
        agent.completionGuards = List.copyOf(guards);
    }

    static void configureMemory(AgentBuilder builder) {
        if (builder.memory == null) return;
        var config = builder.memoryConfig != null ? builder.memoryConfig : MemoryConfig.defaultConfig();
        var lifecycle = new MemoryLifecycle(builder.memory, config.getMaxRecallRecords());
        builder.agentLifecycles.add(lifecycle);
        if (config.isAutoRecall()) {
            builder.toolCalls.add(lifecycle.getMemoryRecallTool());
        }
    }

    static void fetchLangfusePromptsIfConfigured(AgentBuilder builder) {
        if (builder.langfuseSystemPromptName == null && builder.langfusePromptTemplateName == null) return;
        var provider = LangfusePromptProviderRegistry.getProvider();
        if (provider == null) {
            throw new IllegalStateException("Langfuse prompts are configured but Langfuse provider is not initialized. "
                    + "Please configure langfuse.prompt.base.url in your properties file.");
        }
        try {
            if (builder.langfuseSystemPromptName != null) {
                builder.systemPrompt = fetchLangfusePrompt(provider, builder.langfuseSystemPromptName, builder.langfusePromptVersion, builder.langfusePromptLabel).getPromptContent();
            }
            if (builder.langfusePromptTemplateName != null) {
                builder.promptTemplate = fetchLangfusePrompt(provider, builder.langfusePromptTemplateName, builder.langfusePromptVersion, builder.langfusePromptLabel).getPromptContent();
            }
        } catch (LangfusePromptProvider.LangfusePromptException e) {
            throw new RuntimeException("Failed to fetch prompts from Langfuse", e);
        }
    }

    private static LangfusePrompt fetchLangfusePrompt(LangfusePromptProvider provider, String name, Integer version, String label) throws LangfusePromptProvider.LangfusePromptException {
        if (version != null) return provider.getPrompt(name, version);
        if (label != null) return provider.getPromptByLabel(name, label);
        return provider.getPrompt(name);
    }

    static void configureDoomLoop(AgentBuilder builder) {
        var strategies = new ArrayList<DoomLoopStrategy>();
        if (builder.doomLoopEnabled) {
            strategies.add(new RepetitiveCallStrategy(builder.doomLoopWindowSize, builder.doomLoopThreshold));
            strategies.add(new ErrorStreakStrategy(builder.doomLoopThreshold));
        }
        boolean hasTaskV2 = hasTool(builder, WriteTodoTaskTool.TOOL_NAME_CREATE);
        if (hasTaskV2) {
            strategies.add(new TaskReminderStrategy());
        }
        boolean hasWriteTodos = hasTool(builder, WriteTodosTool.WT_TOOL_NAME);
        if (hasWriteTodos) {
            strategies.add(new TodoReminderStrategy());
        }
        if (!strategies.isEmpty()) {
            builder.agentLifecycles.add(new DoomLoopLifecycle(strategies));
        }
    }

    private static boolean hasTool(AgentBuilder builder, String toolName) {
        if (builder.toolRegistry != null) {
            return builder.toolRegistry.getToolCalls().stream().anyMatch(t -> toolName.equals(t.getName()));
        }
        return builder.toolCalls.stream().anyMatch(t -> toolName.equals(t.getName()));
    }

    static void configureToolCallPruning(AgentBuilder builder) {
        if (builder.toolCallPruningEnabled) {
            var pruningCfg = builder.toolCallPruningConfig != null ? builder.toolCallPruningConfig : ToolCallPruning.Config.defaultConfig();
            builder.agentLifecycles.addFirst(new ToolCallPruningLifecycle(new ToolCallPruning(pruningCfg.keepRecentSegments(), pruningCfg.excludeToolNames())));
        }
    }

    static void configureToolDiscovery(AgentBuilder builder) {
        if (builder.toolRegistry == null || builder.toolRegistry.providers().isEmpty()) {
            return;
        }
        var allTools = builder.toolRegistry.getToolCalls();
        var discoverableTools = allTools.stream()
                .filter(ToolActivationTool::isDiscoverableTool)
                .toList();
        if (discoverableTools.isEmpty()) {
            return;
        }
        for (var tool : discoverableTools) {
            tool.setExposure(ToolExposure.DEFERRED);
            tool.setLlmVisible(Boolean.FALSE);
        }
        boolean alreadyRegistered = allTools.stream()
                .anyMatch(t -> ToolActivationTool.TOOL_NAME.equals(t.getName()));
        if (!alreadyRegistered) {
            var activationTool = ToolActivationTool.builder()
                    .toolRegistry(builder.toolRegistry)
                    .allToolCalls(allTools)
                    .build();
            builder.toolRegistry.registerProvider(
                    ListToolProvider.of(ToolActivationTool.TOOL_NAME, List.of(activationTool)));
        }
    }

    static void configureToolRegistry(AgentBuilder builder) {
        if (builder.toolNames != null && !builder.toolNames.isEmpty()) {
            if (builder.toolRegistry == null) {
                throw new IllegalStateException("toolNames is set but no ToolRegistry provided — pass a ToolRegistry via toolRegistry()");
            }
            builder.toolRegistry = ToolRegistryFactory.derive(builder.toolRegistry, Set.copyOf(builder.toolNames));
            return;
        }
        if (builder.toolRegistry == null) {
            builder.toolRegistry = ToolRegistryFactory.createEmpty();
        }
        for (var tc : builder.toolCalls) {
            builder.toolRegistry.registerProvider(ListToolProvider.of(tc.getName(), List.of(tc)));
        }
    }

    static void configureModalityTools(AgentBuilder builder) {
        if (builder.multiModalModel == null && !builder.preferCaptionPath) {
            return;
        }
        if (builder.toolRegistry.getToolCalls().stream().anyMatch(tool -> CaptionImageTool.TOOL_NAME.equals(tool.getName()))) {
            return;
        }
        builder.toolRegistry.registerProvider(BuiltinToolProvider.fromSet(ToolProvider.BUILTIN_MULTIMODAL));
    }

    static void configureSystemPrompt(AgentBuilder builder) {
        var ordered = new ArrayList<PromptInject>(builder.systemPromptSections.size());
        for (var section : builder.systemPromptSections) {
            if (section != null && !section.volatileSection()) {
                ordered.add(section);
            }
        }
        for (var section : builder.systemPromptSections) {
            if (section != null && section.volatileSection()) {
                ordered.add(section);
            }
        }
        var sections = new StringBuilder();
        for (var section : ordered) {
            var text = section.inject();
            if (text != null && !text.isEmpty()) {
                if (!sections.isEmpty()) sections.append("\n\n");
                sections.append(text);
            }
        }
        builder.systemPromptAppendix = sections.toString();
        if (builder.systemPrompt == null || builder.systemPrompt.isEmpty()) {
            builder.systemPrompt = sections.isEmpty() ? "you are a helpful assistant" : "";
        }
    }

    static void configureResponseValidation(AgentBuilder builder) {
        builder.agentLifecycles.add(new ResponseValidationLifecycle());
    }

    static void configureCompression(AgentBuilder builder) {
        if (builder.compressionEnabled) {
            if (builder.compression == null) {
                builder.compression = new Compression(builder.llmProvider, builder.resolveCompressionModel());
            }
            builder.agentLifecycles.add(new CompressionLifecycle(builder.compression));
        }
    }

    static void configureSkills(AgentBuilder builder) {
        if (builder.skillRegistry == null) return;
        if (builder.skillRegistry.listAll().isEmpty()) return;
        if (builder.toolCalls.stream().noneMatch(t -> SkillTool.TOOL_NAME.equals(t.getName()))) {
            builder.toolCalls.add(SkillTool.builder().registry(builder.skillRegistry).build());
        }
    }

    private AgentAssembler() {
    }
}
