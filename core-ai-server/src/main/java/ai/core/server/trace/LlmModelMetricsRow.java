package ai.core.server.trace;

/**
 * Per-model LLM observability metrics over a window, read from {@code app.spans} (type {@code LLM}).
 * {@code callsWithTtft} tells how much of the window carries the measurement: spans recorded before
 * TTFT existed have none, so an average over a mostly-unmeasured model is not comparable.
 *
 * @author stephen
 */
public class LlmModelMetricsRow {
    public String model;
    public Long calls;
    public Long errors;
    public Long callsWithTtft;
    /** Calls whose decode window is long enough to measure a speed (and therefore a TPOT). */
    public Long callsWithDecode;
    public Long inputTokens;
    public Long outputTokens;
    public Long cachedTokens;
    public Double costUsd;
    public Double avgTtftMs;
    public Double p50TtftMs;
    public Double p95TtftMs;
    public Double avgDurationMs;
    public Double p50DurationMs;
    public Double p95DurationMs;
    /** Output tokens per second in the decode window, counting reasoning and tool-call tokens. */
    public Double avgOutputTokensPerSecond;
    public Double p50OutputTokensPerSecond;
    public Double p95OutputTokensPerSecond;
    /** Decode time per output token (ms) in the same window; the reciprocal of the speed above. */
    public Double avgTpotMs;
    public Double p50TpotMs;
    public Double p95TpotMs;
    /** Total time inside this model's calls over the window. */
    public Long totalDurationMs;
    /** Total time to first token over the same calls. */
    public Long totalTtftMs;
    /** Total time after the first token (reasoning, tool-call JSON and answer streaming). */
    public Long totalStreamMs;
    /** The part of {@link #totalStreamMs} spent reasoning before the first answer content token. */
    public Long totalThinkMs;
}
