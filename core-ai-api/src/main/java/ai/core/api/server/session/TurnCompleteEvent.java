package ai.core.api.server.session;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author stephen
 */
public class TurnCompleteEvent implements AgentEvent {
    public static TurnCompleteEvent of(String sessionId, String output) {
        return of(sessionId, output, null);
    }

    public static TurnCompleteEvent of(String sessionId, String output, String turnId) {
        var event = new TurnCompleteEvent();
        event.sessionId = sessionId;
        event.output = output;
        event.turnId = turnId;
        event.cancelled = Boolean.FALSE;
        return event;
    }

    public static TurnCompleteEvent cancelled(String sessionId) {
        return cancelled(sessionId, "");
    }

    /**
     * Cancelled turn that may still carry partial output (e.g. text produced before ESC),
     * so persistence listeners can record what was produced before the interruption.
     */
    public static TurnCompleteEvent cancelled(String sessionId, String output) {
        return cancelled(sessionId, output, null);
    }

    public static TurnCompleteEvent cancelled(String sessionId, String output, String turnId) {
        var event = new TurnCompleteEvent();
        event.sessionId = sessionId;
        event.output = output != null ? output : "";
        event.turnId = turnId;
        event.cancelled = Boolean.TRUE;
        return event;
    }

    @NotNull
    @Property(name = "sessionId")
    public String sessionId;

    @Property(name = "output")
    public String output;

    /** Caller-supplied correlation id (e.g. an OCG mailbox message id); null for older clients. */
    @Property(name = "turn_id")
    public String turnId;

    @NotNull
    @Property(name = "cancelled")
    public Boolean cancelled;

    /**
     * Set together with {@link #cancelled} when the runtime stopped the turn (shutdown, forced close)
     * and nobody asked for it, so the work may be continued later. Null for a user stop.
     */
    @Property(name = "interrupted")
    public Boolean interrupted;

    /**
     * Structured cause when {@link #cancelled} is true and the stop was not a plain user ESC
     * (e.g. {@code approval_timeout}, {@code approval_denied}, {@code permission_denied}).
     */
    @Property(name = "cancel_reason")
    public String cancelReason;

    /** Human-readable explanation paired with {@link #cancelReason}, shown in the client UI. */
    @Property(name = "cancel_detail")
    public String cancelDetail;

    @NotNull
    @Property(name = "max_turns_reached")
    public Boolean maxTurnsReached = Boolean.FALSE;

    /** Turn wall time (RUNNING dispatch to turn end), in milliseconds. */
    @Property(name = "duration_ms")
    public Long durationMs;

    /** Sum of the turn's LLM first-token latencies (TTFT), null when no call was measured. */
    @Property(name = "waiting_ms")
    public Long waitingMs;

    @Property(name = "input_tokens")
    public Long inputTokens;

    @Property(name = "output_tokens")
    public Long outputTokens;

    /** Turn delta of prompt-cache hits, when the provider reports them. */
    @Property(name = "cached_tokens")
    public Long cachedTokens;

    /** Turn delta of prompt-cache creation tokens, when the provider reports them. */
    @Property(name = "cache_creation_tokens")
    public Long cacheCreationTokens;

    @Property(name = "cost_usd")
    public Double costUsd;

    @NotNull
    @Property(name = "budget_exhausted")
    public Boolean budgetExhausted = Boolean.FALSE;

    @Property(name = "budget_level")
    public String budgetLevel;

    @Property(name = "budget_binding")
    public String budgetBinding;

    @Property(name = "budget_tokens_spent")
    public Long budgetTokensSpent;

    @Property(name = "budget_cost_spent")
    public Double budgetCostSpent;

    @Property(name = "budget_cost_estimated")
    public Boolean budgetCostEstimated;

    @Override
    public String sessionId() {
        return sessionId;
    }
}
