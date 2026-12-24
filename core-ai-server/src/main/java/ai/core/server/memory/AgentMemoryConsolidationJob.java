package ai.core.server.memory;

import ai.core.server.agent.AgentDefinitionStore;

import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.trace.SpanStore;
import ai.core.server.trace.TraceQuery;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.domain.TraceStatus;
import ai.core.server.trace.service.TracePayloadStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * V2 memory consolidation: append-only extraction, no REFINE/MERGE.
 * Key changes from V1:
 * <ul>
 *   <li>Layer 2 (methods): extracted patterns are appended, never merged/refined.</li>
 *   <li>Layer 3 (trajectories): per-trace session summaries, append-only.</li>
 *   <li>Layer 1 (knowledge): NOT auto-generated — only via manual/semi-auto confirmation.</li>
 *   <li>FIFO eviction for Layer 2 (max 50) handled by AgentMemoryService.</li>
 * </ul>
 *
 * @author stephen
 */
public class AgentMemoryConsolidationJob implements Job {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentMemoryConsolidationJob.class);
    private static final int MAX_TRACES_PER_AGENT = 50;
    private static final int MIN_TRACES_FOR_EXTRACTION = 1;
    private static final int IDLE_THRESHOLD_HOURS = 1;
    private static final int MIN_MEANINGFUL_USER_TURNS = 3;
    private static final int MIN_TOOL_CALLS_FOR_SHORT_SESSION = 5;
    private static final int MESSAGE_LOOKBACK_SECONDS = 5;
    private static final int MESSAGE_LOOKAHEAD_SECONDS = 30;
    private static final int PROCESSING_TIMEOUT_SECONDS = 55;
    public static final String DEFAULT_EXTRACTION_MODEL = "deepseek-flash";

    @Inject
    LLMProviders llmProviders;
    @Inject
    TraceStore traceStore;
    @Inject
    ai.core.server.session.ChatMessageStore chatMessageStore;
    @Inject
    ChatSessionStore chatSessionStore;
    @Inject
    SpanStore spanStore;
    @Inject
    TracePayloadStore payloadStore;
    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    AgentMemoryService agentMemoryService;
    @Inject
    SystemSettingsService systemSettingsService;

    public String extractionModel = DEFAULT_EXTRACTION_MODEL;

    @Override
    public void execute(JobContext context) {
        // LLM extraction batches take longer than the 10s scheduler default; raise the SLOW_PROCESS threshold
        ActionLogContext.maxProcessTime(Duration.ofMinutes(5));
        var agentIds = collectAgentIds();
        if (agentIds.isEmpty()) {
            LOGGER.debug("no agents with traces found");
            return;
        }
        LOGGER.info("memory consolidation starting for {} agents", agentIds.size());
        var deadline = ZonedDateTime.now().plusSeconds(PROCESSING_TIMEOUT_SECONDS);
        var processed = new AtomicInteger(0);
        var failed = new AtomicInteger(0);
        var futures = new ArrayList<Future<?>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var agentId : agentIds) {
                if (ZonedDateTime.now().isAfter(deadline)) {
                    LOGGER.warn("memory consolidation timeout reached, skipping remaining {} agents",
                            agentIds.size() - processed.get() - failed.get());
                    break;
                }
                futures.add(executor.submit(() -> processAgentAsync(agentId, processed, failed)));
            }
        }
        for (var future : futures) {
            try {
                future.get();
            } catch (InterruptedException e) {
                LOGGER.warn("memory consolidation interrupted", e);
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                LOGGER.warn("memory consolidation task failed unexpectedly", e);
            }
        }
        LOGGER.info("memory consolidation completed: processed={}, failed={}, total={}",
                processed.get(), failed.get(), agentIds.size());
    }

    private Set<String> collectAgentIds() {
        var cutoff = ZonedDateTime.now().minusHours(IDLE_THRESHOLD_HOURS);
        var query = new TraceQuery();
        query.status = TraceStatus.COMPLETED.name();
        query.agentIdPresent = true;
        query.startTo = cutoff;
        query.limit = 500;
        var traces = traceStore.list(query);
        var ids = new HashSet<String>();
        for (var trace : traces) {
            if (isInternalDerivedTrace(trace)) continue;
            if (trace.agentId != null && !trace.agentId.isBlank()
                    && !PersonalAssistantService.isForkableTemplate(trace.agentId)) {
                ids.add(trace.agentId);
            }
        }
        return ids;
    }

    private boolean isInternalDerivedTrace(Trace trace) {
        if (chatSessionStore == null || trace == null || trace.sessionId == null || trace.sessionId.isBlank()) {
            return false;
        }
        return chatSessionStore.get(trace.sessionId).map(ChatSession::isInternalDerived).orElse(Boolean.FALSE);
    }

    private void processAgentAsync(String agentId, AtomicInteger processed, AtomicInteger failed) {
        try {
            processAgent(agentId);
            processed.incrementAndGet();
        } catch (Exception e) {
            LOGGER.error("failed to consolidate memory for agent={}", agentId, e);
            failed.incrementAndGet();
        }
    }

    @SuppressFBWarnings("VA_FORMAT_STRING_USES_NEWLINE")
    private void processAgent(String agentId) {
        var definition = agentDefinitionStore.get(agentId).orElse(null);
        if (definition == null) {
            LOGGER.debug("agent={} definition not found, skipping extraction", agentId);
            return;
        }
        var enableMemory = definition.publishedConfig != null ? definition.publishedConfig.enableMemory : definition.enableMemory;
        if (!AgentMemoryService.memoryEnabled(enableMemory)) {
            LOGGER.debug("agent={} memory disabled, skipping extraction", agentId);
            return;
        }
        var cursor = agentMemoryService.getCursor(agentId);
        var since = cursor != null ? cursor.lastProcessedAt : ZonedDateTime.now().minusYears(10);
        var cutoff = ZonedDateTime.now().minusHours(IDLE_THRESHOLD_HOURS);
        var query = new TraceQuery();
        query.agentId = agentId;
        query.status = TraceStatus.COMPLETED.name();
        query.startAfter = since;
        query.startTo = cutoff;
        query.ascending = true;
        query.limit = MAX_TRACES_PER_AGENT;
        var traces = traceStore.list(query).stream()
                .filter(trace -> !isInternalDerivedTrace(trace))
                .toList();
        if (traces.size() < MIN_TRACES_FOR_EXTRACTION) {
            LOGGER.debug("agent={} has {} new traces, skipping (min={})", agentId, traces.size(), MIN_TRACES_FOR_EXTRACTION);
            return;
        }
        if (!hasMeaningfulInteractions(traces)) {
            LOGGER.debug("agent={} has no meaningful interactions, advancing cursor without extraction", agentId);
            advanceCursor(agentId, traces);
            return;
        }
        var tracesText = buildSessionLog(traces);
        int trajectoryMaxChars = MemoryExtractionParser.TRAJECTORY_MAX_CHARS;
        var prompt = MemoryConsolidationPrompt.EXTRACTION_PROMPT.formatted(trajectoryMaxChars, tracesText, trajectoryMaxChars);
        var response = callLLM(prompt);
        var result = MemoryExtractionParser.parse(response, agentId, traces);
        if (!result.isEmpty()) {
            agentMemoryService.appendMemories(agentId, result);
        }
        advanceCursor(agentId, traces);
        LOGGER.info("memory V2 appended for agent={}, total={}, traces={}", agentId, result.size(), traces.size());
    }

    private void advanceCursor(String agentId, List<Trace> traces) {
        var newCursor = new AgentMemoryExtractionCursor();
        newCursor.agentId = agentId;
        newCursor.lastProcessedAt = traces.getLast().startedAt;
        newCursor.lastTraceIds = traces.stream().map(t -> t.traceId).toList();
        agentMemoryService.upsertCursor(newCursor);
    }

    private String buildSessionLog(List<Trace> traces) {
        var allMessages = queryChatMessages(traces);
        if (allMessages.isEmpty()) return "(no session data)";
        var systemPrompt = extractSystemPrompt(traces);
        var bySession = allMessages.stream()
                .collect(Collectors.groupingBy(m -> m.sessionId, LinkedHashMap::new, Collectors.toList()));
        var sb = new StringBuilder(256);
        if (systemPrompt != null) {
            sb.append("## System Prompt\n").append(truncate(systemPrompt, 2000)).append("\n\n");
        }
        int totalChars = sb.length();
        for (var entry : bySession.entrySet()) {
            if (totalChars > 50000) break;
            var section = formatSessionLog(entry.getKey(), entry.getValue());
            totalChars += section.length();
            sb.append(section);
        }
        return sb.toString();
    }

    @SuppressFBWarnings("PCAIL_POSSIBLE_CONSTANT_ALLOCATION_IN_LOOP")
    private String extractSystemPrompt(List<Trace> traces) {
        var traceIds = traces.stream().map(t -> t.traceId).toList();
        var spans = spanStore.llmSpansByTraces(traceIds, 5);
        if (payloadStore != null) payloadStore.hydrate(spans, true);
        for (var span : spans) {
            if (span.input == null || span.input.isBlank()) continue;
            JsonNode node;
            try {
                node = new ObjectMapper().readTree(span.input);
            } catch (Exception e) {
                LOGGER.warn("failed to parse span input JSON: {}", e.getMessage());
                continue;
            }
            if (node == null) continue;
            var messages = node.get("messages");
            if (messages == null || !messages.isArray()) continue;
            for (var msg : messages) {
                var role = msg.get("role");
                if (role != null && "system".equals(role.asText())) {
                    return extractTextContent(msg);
                }
            }
        }
        return null;
    }

    private String extractTextContent(JsonNode message) {
        var content = message.get("content");
        if (content == null) return null;
        if (content.isTextual()) return content.asText();
        if (content.isArray()) {
            for (var block : content) {
                if ("text".equals(block.get("type").asText())) {
                    var text = block.get("text");
                    return text != null ? text.asText() : null;
                }
            }
        }
        return null;
    }

    private List<ChatMessage> queryChatMessages(List<Trace> traces) {
        var traceIds = traces.stream()
                .map(t -> t.traceId)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .toList();
        var windows = new ArrayList<ai.core.server.session.ChatMessageQuery.SessionWindow>();
        for (var trace : traces) {
            if (trace.sessionId == null || trace.sessionId.isBlank() || trace.startedAt == null) continue;
            var end = trace.completedAt != null ? trace.completedAt : trace.startedAt;
            var window = new ai.core.server.session.ChatMessageQuery.SessionWindow();
            window.sessionId = trace.sessionId;
            window.from = trace.startedAt.minusSeconds(MESSAGE_LOOKBACK_SECONDS);
            window.to = end.plusSeconds(MESSAGE_LOOKAHEAD_SECONDS);
            windows.add(window);
        }
        if (traceIds.isEmpty() && windows.isEmpty()) return List.of();
        var query = new ai.core.server.session.ChatMessageQuery();
        query.anyScope = true;
        query.traceIds = traceIds;
        query.sessionWindows = windows;
        query.sortField = "created_at";
        query.limit = 500;
        return chatMessageStore.find(query);
    }

    private boolean hasMeaningfulInteractions(List<Trace> traces) {
        var messages = queryChatMessages(traces);
        var userTurns = messages.stream()
                .filter(m -> "user".equals(m.role))
                .count();
        var toolCalls = messages.stream()
                .filter(m -> m.tools != null && "agent".equals(m.role))
                .mapToLong(m -> m.tools.size())
                .sum();
        if (userTurns >= MIN_MEANINGFUL_USER_TURNS) return true;
        return toolCalls >= MIN_TOOL_CALLS_FOR_SHORT_SESSION;
    }

    private String formatSessionLog(String sessionId, List<ChatMessage> messages) {
        var sb = new StringBuilder(256);
        sb.append("## Session ").append(sessionId).append('\n');
        int turnNum = 0;
        for (var msg : messages) {
            if ("user".equals(msg.role)) {
                turnNum++;
                sb.append("\n### Turn ").append(turnNum).append("\nUser: ").append(truncate(msg.content, 3000)).append('\n');
            } else if ("agent".equals(msg.role)) {
                sb.append("Agent:");
                if (msg.thinking != null && !msg.thinking.isBlank()) {
                    sb.append(" [thinking] ").append(truncate(msg.thinking, 1000));
                }
                if (msg.tools != null && !msg.tools.isEmpty()) {
                    sb.append("\n  Tools used:");
                    for (var tool : msg.tools) {
                        sb.append("\n    -> ").append(tool.name)
                                .append('(').append(truncate(tool.arguments, 500)).append(')');
                        appendToolResult(sb, tool);
                    }
                }
                sb.append('\n');
                if (msg.content != null && !msg.content.isBlank()) {
                    sb.append(truncate(msg.content, 3000)).append('\n');
                }
            }
        }
        sb.append('\n');
        return sb.toString();
    }

    private void appendToolResult(StringBuilder sb, ChatMessage.ToolCallRecord tool) {
        if (tool.result != null && !tool.result.isBlank()) {
            sb.append(" = ").append(truncate(tool.result, 500));
        }
        if (tool.status != null && !"success".equalsIgnoreCase(tool.status)) {
            sb.append(" [").append(tool.status).append(']');
        }
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "";
        if (text.length() <= maxLen) return text;
        return text.substring(0, maxLen) + "...(truncated)";
    }

    private String callLLM(String prompt) {
        var provider = llmProviders.getProvider();
        var msgs = List.of(Message.of(RoleType.USER, prompt));
        var model = systemSettingsService.memoryExtractionModel();
        var request = CompletionRequest.of(msgs, null, provider.config.getTemperature(), model, "memory-consolidator");
        request.setTimeoutSeconds(120);
        var response = provider.completion(request);
        if (response != null && response.choices != null && !response.choices.isEmpty()) {
            return response.choices.getFirst().message.content;
        }
        return "";
    }
}
