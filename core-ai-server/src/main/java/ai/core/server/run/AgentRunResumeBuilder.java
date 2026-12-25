package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.AgentPersistence;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.llm.domain.Usage;
import ai.core.sandbox.Sandbox;
import ai.core.server.approval.AgentToolApprovalPolicyResolver;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.artifact.AgentRunArtifactSink;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolRegistryEntry;
import ai.core.server.file.FileService;
import ai.core.server.memory.MemoryCapability;
import ai.core.server.sandbox.SandboxLifecycle;
import ai.core.server.tool.ToolRegistryService;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.tool.approval.ToolApprovalPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Helper for resolving approval policies and rebuilding an {@link Agent} from a persisted approval checkpoint.
 *
 * @author Stephen
 */
final class AgentRunResumeBuilder {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunResumeBuilder.class);
    private static final Pattern FILE_CONTENT_URL_PATTERN = Pattern.compile(".*/api/files/([^/?#]+)/content.*");

    static ToolApprovalPolicy resolvePolicy(AgentPublishedConfig config, AgentDefinition definition,
                                            ToolRegistryService toolRegistryService) {
        List<ToolRef> toolRefs;
        if (config != null) {
            toolRefs = config.tools != null ? config.tools : List.of();
        } else if (definition != null && definition.tools != null) {
            toolRefs = definition.tools;
        } else {
            toolRefs = List.of();
        }
        var entries = toolRegistryService != null ? toolRegistryService.listTools(null) : List.<ToolRegistryEntry>of();
        return AgentToolApprovalPolicyResolver.resolve(toolRefs, entries);
    }

    static Agent buildForResume(AgentRunBuilder builder, ResumeBuildParams params) {
        var definition = params.definition();
        var runEntity = params.runEntity();
        var config = definition.publishedConfig;
        var registry = builder.resolveToolRegistry(config, definition, runEntity);
        var context = builder.buildExecutionContext(runEntity, definition, params.sandbox(), params.variables());
        context.setToolApprovalPolicy(resolvePolicy(config, definition, builder.toolRegistryService));
        if (params.attachments() != null && !params.attachments().isEmpty()) {
            var reminted = params.attachments().stream()
                    .map(att -> remintAttachment(att, builder.fileService))
                    .map(builder::toAttachedContent)
                    .toList();
            context.setAttachedContents(reminted);
        }
        builder.attachSkillsAndSubAgents(config, definition, registry, runEntity);
        MemoryCapability.attach(registry, context, definition, builder.agentMemoryService,
                builder.sessionSearchService, builder.sessionReadService);
        var agentBuilder = builder.createBaseBuilder(definition, registry, context);
        builder.configureAgentBuilder(agentBuilder, config, definition, runEntity, context, params.sandbox());
        AgentHarnessAssembler.applyForResume(agentBuilder, definition, context, builder.skillService,
                builder.agentTracer, params.snapshot());
        var agent = agentBuilder.build();
        agent.setExecutionContext(context);
        agent.setAuthenticated(true);
        new AgentPersistence().deserialization(agent, params.checkpoint().agentPersistenceJson);
        seedTokenUsage(agent, params.checkpoint());
        if (params.sandbox() != null) {
            new SandboxLifecycle(builder.fileService,
                    new AgentRunArtifactSink(runEntity.id, builder.agentRunStore, builder.artifactBinder),
                    builder.publicUrlConfiguration, builder.attachmentRepository)
                    .ensureAttachedForResume(agent, context);
        }
        return agent;
    }

    private static void seedTokenUsage(Agent agent, ToolApprovalCheckpointRecord cp) {
        int prompt = cp.tokenInput != null ? (int) Math.min(Integer.MAX_VALUE, cp.tokenInput) : 0;
        int completion = cp.tokenOutput != null ? (int) Math.min(Integer.MAX_VALUE, cp.tokenOutput) : 0;
        double cost = cp.costUsd != null ? cp.costUsd : 0.0;
        if (prompt > 0 || completion > 0 || cost > 0.0) {
            var usage = new Usage(prompt, completion, prompt + completion);
            if (cp.tokenCached != null && cp.tokenCached > 0) {
                var details = new Usage.PromptTokensDetails();
                details.cachedTokens = (int) Math.min(Integer.MAX_VALUE, cp.tokenCached);
                usage.setPromptTokensDetails(details);
            }
            agent.seedTokenUsage(usage, cost);
        }
    }

    static LLMCallRequest.Attachment remintAttachment(LLMCallRequest.Attachment attachment, FileService fileService) {
        if (attachment == null || fileService == null || attachment.url == null || attachment.data != null) {
            return attachment;
        }
        var fileId = extractFileId(attachment.url);
        if (fileId == null) return attachment;
        try {
            var record = fileService.resolve(fileId);
            var freshUrl = fileService.downloadUrl(record);
            if (freshUrl == null) freshUrl = fileService.publicUrl(record);
            if (freshUrl == null) return attachment;
            var copy = new LLMCallRequest.Attachment();
            copy.type = attachment.type;
            copy.url = freshUrl;
            copy.mediaType = attachment.mediaType;
            return copy;
        } catch (RuntimeException e) {
            LOGGER.warn("failed to re-mint attachment url on resume, fileId={}", fileId, e);
            return attachment;
        }
    }

    private static String extractFileId(String url) {
        if (!url.contains("://") && !url.startsWith("/")) return url;
        var matcher = FILE_CONTENT_URL_PATTERN.matcher(url);
        if (matcher.matches()) return matcher.group(1);
        return null;
    }

    private AgentRunResumeBuilder() {
    }

    record ResumeBuildParams(AgentRun runEntity, AgentDefinition definition, Sandbox sandbox,
                             Map<String, Object> variables, List<LLMCallRequest.Attachment> attachments,
                             ToolApprovalCheckpointRecord checkpoint, AgentHarnessSnapshot snapshot) {
    }
}
