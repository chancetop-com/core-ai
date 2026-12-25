package ai.core.server.event;

import ai.core.agent.Agent;
import ai.core.agent.CancellationToken;
import ai.core.agent.ExecutionContext;
import ai.core.event.EventTriggerPrompt;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.run.AgentRunQuery;
import ai.core.server.run.AgentRunStore;
import ai.core.server.sandboxhub.RunAgentRegistry;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.context.SessionContextService;
import ai.core.session.context.ToolHistoryFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds an isolated read-only fork of a dispatch-mode subagent: a fresh agent from the target definition,
 * restored with the caller session's projected context and the current state of jobs dispatched to it.
 *
 * @author stephen
 */
public class ForkConsultationService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ForkConsultationService.class);
    static final int MAX_RECENT_RUNS = 5;
    static final int MAX_RUN_INPUT_CHARS = 800;
    static final int MAX_RUN_RESULT_CHARS = 1200;
    static final int MAX_LIVE_SNAPSHOT_CHARS = 6000;

    private static String escape(String text) {
        return text == null ? "" : EventTriggerPrompt.escapeXml(text);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text;
        return text.substring(0, maxChars) + "...[truncated]";
    }

    private static String tailTruncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) return text;
        return "...[truncated]\n" + text.substring(text.length() - maxChars);
    }

    private final SubAgentAssembler subAgentAssembler;
    private final SessionContextService sessionContextService;
    private final ChatMessageService chatMessageService;
    private final AgentRunStore agentRunStore;
    private final RunAgentRegistry runAgentRegistry;

    public ForkConsultationService(SubAgentAssembler subAgentAssembler,
                                   SessionContextService sessionContextService,
                                   ChatMessageService chatMessageService,
                                   AgentRunStore agentRunStore,
                                   RunAgentRegistry runAgentRegistry) {
        this.subAgentAssembler = subAgentAssembler;
        this.sessionContextService = sessionContextService;
        this.chatMessageService = chatMessageService;
        this.agentRunStore = agentRunStore;
        this.runAgentRegistry = runAgentRegistry;
    }

    public PreparedConsultation prepare(AgentDefinition targetDefinition, String sessionId, String callerUserId,
                                        String query, ExecutionContext parentContext) {
        var agent = subAgentAssembler.buildSubAgent(targetDefinition, sessionId, callerUserId);
        var forkContext = loadForkContext(sessionId);
        if (!forkContext.isEmpty()) {
            agent.restorePersistedState(forkContext, null);
        }
        var prompt = buildPrompt(targetDefinition, sessionId, query);
        var context = isolatedContext(parentContext);
        return new PreparedConsultation(agent, context, prompt, context.getCancellationToken());
    }

    private List<Message> loadForkContext(String sessionId) {
        if (sessionContextService != null) {
            try {
                var projected = sessionContextService.projectForkContext(sessionId);
                if (!projected.isEmpty()) return projected;
            } catch (RuntimeException e) {
                LOGGER.warn("failed to project consultation fork context, sessionId={}", sessionId, e);
            }
        }
        return displayHistory(sessionId);
    }

    private List<Message> displayHistory(String sessionId) {
        if (chatMessageService == null) return List.of();
        try {
            var records = chatMessageService.history(sessionId);
            if (records == null || records.isEmpty()) return List.of();
            var history = new ArrayList<Message>(records.size());
            for (var record : records) {
                if (record == null || record.content == null || record.content.isBlank()) continue;
                history.add(Message.of("user".equals(record.role) ? RoleType.USER : RoleType.ASSISTANT, record.content));
            }
            return history;
        } catch (RuntimeException e) {
            LOGGER.warn("failed to load display history for consultation fork, sessionId={}", sessionId, e);
            return List.of();
        }
    }

    private String buildPrompt(AgentDefinition target, String sessionId, String query) {
        var prompt = new StringBuilder(512).append(
                "You are answering a read-only consultation in an isolated fork of the current session. "
                        + "A running job is not interrupted or changed by this question, and you must not start new work for it; "
                        + "just answer the question using your definition");
        var state = currentStateBlock(target, sessionId);
        if (state != null && !state.isBlank()) {
            prompt.append(", the forked conversation above, and the current dispatched-job state below");
        }
        prompt.append(".\n");
        if (state != null && !state.isBlank()) {
            prompt.append("\n<dispatched-jobs>\n").append(state).append("</dispatched-jobs>\n");
        }
        prompt.append("\n<question>\n").append(query).append("\n</question>");
        return prompt.toString();
    }

    private String currentStateBlock(AgentDefinition target, String sessionId) {
        if (agentRunStore == null || target == null || target.id == null) return null;
        var query = new AgentRunQuery();
        query.agentId = target.id;
        query.parentSessionId = sessionId;
        query.limit = MAX_RECENT_RUNS;
        List<AgentRun> runs;
        try {
            runs = agentRunStore.find(query);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to load dispatched runs for consultation, agentId={}, sessionId={}", target.id, sessionId, e);
            return null;
        }
        if (runs == null || runs.isEmpty()) return null;
        var block = new StringBuilder();
        for (var run : runs) {
            if (run == null) continue;
            appendRun(block, run);
        }
        return block.isEmpty() ? null : block.toString();
    }

    private void appendRun(StringBuilder block, AgentRun run) {
        block.append("- run ").append(run.id).append(" status=").append(run.status)
                .append(" dispatched_query=\"").append(escape(truncate(run.input, MAX_RUN_INPUT_CHARS))).append('"');
        if (run.startedAt != null) block.append(" started_at=").append(run.startedAt);
        if (run.completedAt != null) block.append(" completed_at=").append(run.completedAt);
        block.append('\n');
        if (run.output != null && !run.output.isBlank()) {
            block.append("  output: ").append(truncate(run.output, MAX_RUN_RESULT_CHARS)).append('\n');
        }
        if (run.error != null && !run.error.isBlank()) {
            block.append("  error: ").append(truncate(run.error, MAX_RUN_RESULT_CHARS)).append('\n');
        }
        if (run.status == RunStatus.RUNNING || run.status == RunStatus.PENDING) {
            var snapshot = liveSnapshot(run.id);
            if (snapshot != null && !snapshot.isBlank()) {
                block.append("  live_progress:\n").append(snapshot).append('\n');
            }
        }
    }

    private String liveSnapshot(String runId) {
        if (runAgentRegistry == null) return null;
        var live = runAgentRegistry.agent(runId);
        if (live == null) return null;
        var messages = copyLiveMessages(live, runId);
        if (messages == null) return null;
        try {
            var text = renderFolded(ToolHistoryFolder.fold(messages));
            return text.isBlank() ? null : tailTruncate(text, MAX_LIVE_SNAPSHOT_CHARS);
        } catch (RuntimeException e) {
            LOGGER.debug("failed to snapshot live run for consultation, runId={}", runId, e);
            return null;
        }
    }

    private List<Message> copyLiveMessages(Agent live, String runId) {
        try {
            return new ArrayList<>(live.getMessages());
        } catch (RuntimeException e) {
            LOGGER.debug("failed to copy live messages for consultation, runId={}", runId, e);
            return null;
        }
    }

    private String renderFolded(List<Message> folded) {
        var text = new StringBuilder();
        for (var message : folded) {
            if (message == null || message.role == RoleType.SYSTEM) continue;
            var content = message.getJoinedTextContent();
            if (content == null || content.isBlank()) continue;
            var role = message.role == RoleType.USER ? "user"
                    : message.role == RoleType.ASSISTANT ? "assistant" : message.role.name().toLowerCase(Locale.ROOT);
            text.append(role).append(": ").append(content.trim()).append('\n');
        }
        return text.toString();
    }

    private ExecutionContext isolatedContext(ExecutionContext parent) {
        var parentBudget = parent.getRunBudget();
        var parentToken = parent.getCancellationToken();
        var childToken = parentToken != null ? parentToken.createChild() : null;
        var builder = ExecutionContext.builder()
                .sessionId(parent.getSessionId()).userId(parent.getUserId()).caller(parent.getCaller())
                .taskId(parent.getTaskId()).taskName(parent.getTaskName()).parentCallId(parent.getCurrentToolCallId())
                .customVariables(parent.getCustomVariables())
                .asyncTaskManager(parent.getAsyncTaskManager())
                .persistenceProvider(parent.getPersistenceProvider())
                .subagentOutputSinkFactory(parent.getSubagentOutputSinkFactory())
                .backgroundTaskStore(parent.getBackgroundTaskStore())
                .todoStoreFactory(parent.getTodoStoreFactory())
                .promptSections(parent.getPromptSections())
                .sandbox(parent.getSandbox()).taskManager(parent.getTaskManager())
                .waitCapability(parent.getWaitCapability())
                .runBudget(parentBudget != null ? parentBudget.childScope() : null)
                .cancellationToken(childToken);
        var child = builder.build();
        child.setAttachedContents(parent.getAttachedContents());
        child.setMediaProvider(parent.getMediaProvider());
        child.setImageMediaProvider(parent.getImageMediaProvider());
        child.setVideoMediaProvider(parent.getVideoMediaProvider());
        child.setDecisionProvider(parent.getDecisionProvider());
        child.setTokenCostCallback(parent.getTokenCostCallback());
        child.setSubAgentConfigs(parent.getSubAgentConfigs());
        child.setSubagentModelResolver(parent.getSubagentModelResolver());
        child.setAgentProfileRegistry(parent.getAgentProfileRegistry());
        child.setProcessEnvironment(parent.getProcessEnvironment());
        child.setSkillCapabilities(parent.getSkillCapabilities());
        if (parent.isSkillCapabilityScopeActive()) child.activateSkillCapabilityScope();
        child.setWaitEventListener(parent.getWaitEventListener());
        return child;
    }

    public record PreparedConsultation(Agent agent, ExecutionContext context, String prompt, CancellationToken cancellationToken) {
    }
}
