package ai.core.api.server.analytics;

import core.framework.api.json.Property;

/**
 * One model's LLM call metrics over the requested window. Latency and TTFT are milliseconds.
 * <p>
 * The output speeds cover the whole decode window, from the first streamed token to the end of the
 * stream, and every output token — reasoning, tool-call JSON and answer text — so they compare with
 * provider benchmarks and vLLM TPOT. Calls whose decode window is shorter than 200 ms are left out
 * because they measure chunk arrival rather than model speed. {@code avgOutputTokensPerSecond} is the
 * token-weighted overall rate, {@code p50OutputTokensPerSecond} the typical call.
 *
 * @author stephen
 */
public class LlmModelMetricsView {
    @Property(name = "model")
    public String model;

    @Property(name = "calls")
    public Long calls;

    @Property(name = "errors")
    public Long errors;

    /** Calls that carry a TTFT measurement; 0 for traffic recorded before the measurement existed. */
    @Property(name = "callsWithTtft")
    public Long callsWithTtft;

    /** Calls whose decode window is long enough to measure a speed (and therefore a TPOT). */
    @Property(name = "callsWithDecode")
    public Long callsWithDecode;

    @Property(name = "inputTokens")
    public Long inputTokens;

    @Property(name = "outputTokens")
    public Long outputTokens;

    @Property(name = "cachedTokens")
    public Long cachedTokens;

    @Property(name = "costUsd")
    public Double costUsd;

    @Property(name = "avgTtftMs")
    public Long avgTtftMs;

    @Property(name = "p50TtftMs")
    public Long p50TtftMs;

    @Property(name = "p95TtftMs")
    public Long p95TtftMs;

    @Property(name = "avgDurationMs")
    public Long avgDurationMs;

    @Property(name = "p50DurationMs")
    public Long p50DurationMs;

    @Property(name = "p95DurationMs")
    public Long p95DurationMs;

    @Property(name = "avgOutputTokensPerSecond")
    public Double avgOutputTokensPerSecond;

    @Property(name = "p50OutputTokensPerSecond")
    public Double p50OutputTokensPerSecond;

    @Property(name = "p95OutputTokensPerSecond")
    public Double p95OutputTokensPerSecond;

    /** Decode time per output token in milliseconds: the inverse of the speeds above, per call then aggregated. */
    @Property(name = "avgTpotMs")
    public Double avgTpotMs;

    @Property(name = "p50TpotMs")
    public Double p50TpotMs;

    @Property(name = "p95TpotMs")
    public Double p95TpotMs;

    /** Total time inside this model's calls over the window. */
    @Property(name = "totalDurationMs")
    public Long totalDurationMs;

    /** Total time to first token over the same calls. */
    @Property(name = "totalTtftMs")
    public Long totalTtftMs;

    /** Total time after the first token (reasoning, tool-call JSON and answer streaming). */
    @Property(name = "totalStreamMs")
    public Long totalStreamMs;

    /** The part of {@code totalStreamMs} spent reasoning before the first answer content token. */
    @Property(name = "totalThinkMs")
    public Long totalThinkMs;
}

