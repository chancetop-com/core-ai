package ai.core.server.evaluation.simulator;

import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.trace.service.ModelPricingService;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/**
 * Black-box user simulator backed by {@link LLMProvider}. Generates natural-language follow-up
 * user messages or termination signals strictly from {@link SimulatorInput}.
 *
 * @author stephen
 */
public class EvalUserSimulator {
    public static final double DEFAULT_TEMPERATURE = 0.3;
    public static final int DEFAULT_MAX_COMPLETION_TOKENS = 512;
    public static final int DEFAULT_TIMEOUT_SECONDS = 30;
    public static final String REASON_SIMULATOR_LOOP = "SIMULATOR_LOOP";
    public static final String REASON_SIMULATOR_ERROR = "SIMULATOR_ERROR";

    private static final Logger LOGGER = LoggerFactory.getLogger(EvalUserSimulator.class);
    private static final int MAX_RETRIES = 2;
    private static final long[] RETRY_BACKOFF_MS = {1000L, 2000L};
    private static final long MIN_RETRY_DEADLINE_SECONDS = 5L;
    private static final int MAX_ASSISTANT_RESPONSE_CHARS = 4000;
    private static final int MAX_HISTORY_CHARS = 24000;
    private static final int MAX_USER_MESSAGE_CHARS = 4000;
    private static final String OMITTED_MARKER = "[... earlier turns omitted ...]";
    private static final String DEFAULT_PERSONA = "A clear, cooperative user who answers questions accurately "
        + "without volunteering unrequested hidden details prematurely.";
    private static final Pattern GOAL_PATTERN = Pattern.compile("(?i)\\[GOAL_REACHED\\](?:\\s*[:：\\-]\\s*(.*))?");
    private static final Pattern ABORT_PATTERN = Pattern.compile("(?i)\\[ABORT\\](?:\\s*[:：\\-]\\s*(.*))?");
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern NON_RETRYABLE_STATUS = Pattern.compile("statusCode=(?:400|401|403|404)\\b");

    public static SimulatorDecision parseResponse(String raw) {
        var trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            throw new SimulatorParseException("simulator returned empty response");
        }
        var goalMatcher = GOAL_PATTERN.matcher(trimmed);
        var abortMatcher = ABORT_PATTERN.matcher(trimmed);
        boolean goalMatched = goalMatcher.find();
        boolean abortMatched = abortMatcher.find();
        if (goalMatched && abortMatched) {
            throw new SimulatorParseException("conflicting control signals");
        }
        if (goalMatched) {
            return SimulatorDecision.goalReached(goalMatcher.group(1));
        }
        if (abortMatched) {
            return SimulatorDecision.abort(abortMatcher.group(1));
        }
        var message = trimmed.length() <= MAX_USER_MESSAGE_CHARS
            ? trimmed : trimmed.substring(0, MAX_USER_MESSAGE_CHARS);
        return SimulatorDecision.nextMessage(message);
    }

    static boolean isSelfLoop(String candidateMessage, List<SimulatorInput.TurnSummary> history) {
        if (candidateMessage == null || history == null || history.isEmpty()) return false;
        var normalized = normalizeMessage(candidateMessage);
        if (normalized.isEmpty()) return false;
        var lastUser = history.getLast().userMessage();
        return normalized.equals(normalizeMessage(lastUser));
    }

    static String normalizeMessage(String text) {
        if (text == null) return "";
        return WHITESPACE_PATTERN.matcher(text.trim()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    static String formatHistory(List<SimulatorInput.TurnSummary> history) {
        if (history == null || history.isEmpty()) return "";
        var blocks = new ArrayList<String>(history.size());
        for (var turn : history) {
            blocks.add(formatTurnBlock(turn));
        }
        var joined = String.join("\n\n", blocks);
        if (joined.length() <= MAX_HISTORY_CHARS) return joined;
        return compactHistory(blocks);
    }

    private static String compactHistory(List<String> blocks) {
        var first = blocks.getFirst();
        if (blocks.size() == 1) {
            return first.length() <= MAX_HISTORY_CHARS ? first : first.substring(0, MAX_HISTORY_CHARS);
        }
        var separator = "\n\n" + OMITTED_MARKER + "\n\n";
        int fixedLen = first.length() + separator.length();
        var tail = new ArrayList<String>();
        int tailLen = 0;
        for (int i = blocks.size() - 1; i >= 1; i--) {
            var block = blocks.get(i);
            int extra = tail.isEmpty() ? block.length() : block.length() + 2;
            if (fixedLen + tailLen + extra > MAX_HISTORY_CHARS) {
                if (tail.isEmpty()) {
                    int remaining = Math.max(0, MAX_HISTORY_CHARS - fixedLen);
                    tail.add(block.length() <= remaining ? block : block.substring(0, remaining));
                }
                break;
            }
            tail.addFirst(block);
            tailLen += extra;
        }
        var result = first + separator + String.join("\n\n", tail);
        return result.length() <= MAX_HISTORY_CHARS ? result : result.substring(0, MAX_HISTORY_CHARS);
    }

    private static String formatTurnBlock(SimulatorInput.TurnSummary turn) {
        var sb = new StringBuilder(256);
        sb.append("[Turn ").append(turn.userTurnIndex()).append(" - User]\n")
            .append(turn.userMessage() == null ? "" : turn.userMessage())
            .append("\n\n[Turn ").append(turn.userTurnIndex()).append(" - Assistant]\n")
            .append(truncate(turn.agentResponse(), MAX_ASSISTANT_RESPONSE_CHARS));
        return sb.toString();
    }

    private static void defaultSleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        if (value.length() <= max) return value;
        return value.substring(0, max);
    }

    private static Long toLong(Integer value) {
        return value == null ? 0L : (long) value;
    }

    @Inject
    LLMProviders llmProviders;
    @Inject
    ModelPricingService modelPricingService;
    @Inject
    ApiUserQuotaService apiUserQuotaService;

    private LongConsumer sleeper = EvalUserSimulator::defaultSleep;

    public void setLlmProviders(LLMProviders llmProviders) {
        this.llmProviders = llmProviders;
    }

    public void setModelPricingService(ModelPricingService modelPricingService) {
        this.modelPricingService = modelPricingService;
    }

    public void setApiUserQuotaService(ApiUserQuotaService apiUserQuotaService) {
        this.apiUserQuotaService = apiUserQuotaService;
    }

    public void setSleeper(LongConsumer sleeper) {
        this.sleeper = sleeper == null ? EvalUserSimulator::defaultSleep : sleeper;
    }

    public SimulatorDecision nextTurn(SimulatorInput input, ZonedDateTime trialDeadlineAt, String actorId) {
        return nextTurn(input, DEFAULT_TIMEOUT_SECONDS, trialDeadlineAt, actorId);
    }

    public SimulatorDecision nextTurn(SimulatorInput input, int timeoutSeconds, ZonedDateTime trialDeadlineAt, String actorId) {
        if (input == null) {
            throw new EvalSimulatorException(REASON_SIMULATOR_ERROR, "simulator input is required", List.of());
        }
        var provider = resolveProvider();
        var accumulatedUsages = new ArrayList<EvalBodies.SimulatorUsage>();
        RuntimeException lastError = null;

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                var request = buildRequest(input, timeoutSeconds);
                var response = provider.completion(request);
                var usage = recordUsage(input.nextUserTurn(), input.model(), provider, response, actorId);
                if (usage != null) {
                    accumulatedUsages.add(usage);
                }
                var decision = parseResponse(extractContent(response));
                if (decision.kind() == SimulatorDecision.Kind.MESSAGE && isSelfLoop(decision.message(), input.history())) {
                    throw new EvalSimulatorException(REASON_SIMULATOR_LOOP,
                        "simulator repeated identical user message across consecutive turns", accumulatedUsages);
                }
                return decision.withUsages(accumulatedUsages);
            } catch (EvalSimulatorException e) {
                throw e;
            } catch (SimulatorParseException e) {
                lastError = e;
                LOGGER.warn("simulator response parse failed, attempt={}, turn={}, error={}",
                    attempt + 1, input.nextUserTurn(), e.getMessage());
                if (!waitBeforeRetry(attempt, trialDeadlineAt)) break;
            } catch (RuntimeException e) {
                lastError = e;
                LOGGER.warn("simulator upstream call failed, attempt={}, turn={}, error={}",
                    attempt + 1, input.nextUserTurn(), e.getMessage());
                if (!isRetryable(e) || !waitBeforeRetry(attempt, trialDeadlineAt)) break;
            }
        }
        var message = lastError == null ? "simulator failed" : lastError.getMessage();
        throw new EvalSimulatorException(REASON_SIMULATOR_ERROR, message, accumulatedUsages, lastError);
    }

    private CompletionRequest buildRequest(SimulatorInput input, int timeoutSeconds) {
        var messages = List.of(
            Message.of(RoleType.SYSTEM, buildSystemPrompt(input)),
            Message.of(RoleType.USER, buildUserPrompt(input))
        );
        var request = new CompletionRequest();
        request.messages = messages;
        request.model = input.model();
        request.temperature = Double.isFinite(input.temperature())
            ? Math.clamp(input.temperature(), 0.0, 1.0) : DEFAULT_TEMPERATURE;
        request.maxCompletionTokens = DEFAULT_MAX_COMPLETION_TOKENS;
        request.tools = null;
        request.toolChoice = null;
        request.stream = Boolean.FALSE;
        request.setTimeoutSeconds(Math.clamp(timeoutSeconds, 5, 120));
        return request;
    }

    private String buildSystemPrompt(SimulatorInput input) {
        var persona = input.userPersona() == null || input.userPersona().isBlank()
            ? DEFAULT_PERSONA : input.userPersona().trim();
        var sb = new StringBuilder(1024);
        sb.append("You are simulating a real user in a multi-turn evaluation. ")
            .append("Respond only as the user. Never act as the assistant, never reveal that you are a simulator, ")
            .append("and never invent new goals outside the Conversation Plan.\n\n")
            .append("### User Persona\n").append(persona).append("\n\n")
            .append("### Conversation Plan\n").append(input.conversationPlan()).append("\n\n")
            .append("### Turn Budget\n")
            .append("This is user turn ").append(input.nextUserTurn()).append(" of ").append(input.maxUserTurns()).append('.');
        if (input.nextUserTurn() >= input.maxUserTurns()) {
            sb.append(" This is your final user turn; if your goal is already satisfied, emit [GOAL_REACHED] now.");
        }
        sb.append("\n\n### Control Signal Protocol\n")
            .append("- When all core goals in the Conversation Plan have been satisfied by the assistant and no further follow-up is needed, ")
            .append("output ONLY [GOAL_REACHED] (optionally followed on the same line by a brief reason, e.g. [GOAL_REACHED]: refund steps confirmed).\n")
            .append("- When the assistant is stuck in a repetition loop, persistently fails to help, or refuses service so the task cannot be completed, ")
            .append("output ONLY [ABORT] (optionally followed by a brief reason, e.g. [ABORT]: agent repeatedly asked for order id already provided).\n")
            .append("- Otherwise, output the next single natural-language user message directly without any role prefix such as \"User:\".");
        return sb.toString();
    }

    private String buildUserPrompt(SimulatorInput input) {
        var historyText = formatHistory(input.history());
        var sb = new StringBuilder(historyText.length() + 256);
        sb.append("### Conversation History\n");
        if (!historyText.isEmpty()) {
            sb.append(historyText).append("\n\n");
        }
        sb.append("### Instruction\n")
            .append("Produce the next single user message, or emit [GOAL_REACHED] / [ABORT] if the conversation should stop now.");
        return sb.toString();
    }

    private LLMProvider resolveProvider() {
        if (llmProviders == null || llmProviders.isEmpty()) {
            throw new EvalSimulatorException(REASON_SIMULATOR_ERROR, "no LLM provider configured for user simulator", List.of());
        }
        return llmProviders.getProvider();
    }

    private String extractContent(CompletionResponse response) {
        if (response == null || response.choices == null || response.choices.isEmpty()) return "";
        var first = response.choices.getFirst();
        if (first == null || first.message == null) return "";
        return first.message.content == null ? "" : first.message.content;
    }

    private EvalBodies.SimulatorUsage recordUsage(int turnIndex, String requestedModel, LLMProvider provider,
                                                  CompletionResponse response, String actorId) {
        if (response == null) return null;
        var usage = new EvalBodies.SimulatorUsage();
        usage.turnIndex = turnIndex;
        usage.model = requestedModel;
        usage.resolvedModel = response.model != null && !response.model.isBlank() ? response.model : requestedModel;
        usage.providerId = llmProviders == null ? null : llmProviders.getProviderId(provider);
        if (response.usage != null) {
            usage.inputTokens = Math.max(0, response.usage.getPromptTokens());
            usage.outputTokens = Math.max(0, response.usage.getCompletionTokens());
            usage.cachedInputTokens = response.usage.getPromptTokensDetails() == null
                ? 0 : Math.max(0, response.usage.getPromptTokensDetails().cachedTokens);
            usage.costUsd = estimateCost(usage);
            if (apiUserQuotaService != null && actorId != null && (usage.inputTokens > 0 || usage.outputTokens > 0)) {
                apiUserQuotaService.recordUsage(actorId, usage.inputTokens, usage.outputTokens);
            }
        }
        return usage;
    }

    private Double estimateCost(EvalBodies.SimulatorUsage usage) {
        if (modelPricingService == null) return null;
        try {
            var price = modelPricingService.resolve(usage.model, usage.resolvedModel, usage.providerId,
                toLong(usage.inputTokens), toLong(usage.outputTokens), toLong(usage.cachedInputTokens),
                ZonedDateTime.now(), null);
            return price.costUsd();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean isRetryable(RuntimeException e) {
        var message = e.getMessage();
        return message == null || !NON_RETRYABLE_STATUS.matcher(message).find();
    }

    private boolean waitBeforeRetry(int attempt, ZonedDateTime trialDeadlineAt) {
        if (attempt >= MAX_RETRIES) return false;
        if (trialDeadlineAt != null && Duration.between(ZonedDateTime.now(), trialDeadlineAt).getSeconds() < MIN_RETRY_DEADLINE_SECONDS) {
            return false;
        }
        sleeper.accept(RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)]);
        return !Thread.currentThread().isInterrupted();
    }
}
