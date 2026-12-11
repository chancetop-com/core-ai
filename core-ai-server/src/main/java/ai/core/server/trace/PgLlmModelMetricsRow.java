package ai.core.server.trace;

import core.framework.db.Column;

/**
 * @author stephen
 */
public class PgLlmModelMetricsRow {
    @Column(name = "model")
    public String model;

    @Column(name = "calls")
    public Long calls;

    @Column(name = "errors")
    public Long errors;

    @Column(name = "calls_with_ttft")
    public Long callsWithTtft;

    @Column(name = "calls_with_decode")
    public Long callsWithDecode;

    @Column(name = "input_tokens")
    public Long inputTokens;

    @Column(name = "output_tokens")
    public Long outputTokens;

    @Column(name = "cached_tokens")
    public Long cachedTokens;

    @Column(name = "cost_usd")
    public Double costUsd;

    @Column(name = "avg_ttft_ms")
    public Double avgTtftMs;

    @Column(name = "p50_ttft_ms")
    public Double p50TtftMs;

    @Column(name = "p95_ttft_ms")
    public Double p95TtftMs;

    @Column(name = "avg_duration_ms")
    public Double avgDurationMs;

    @Column(name = "p50_duration_ms")
    public Double p50DurationMs;

    @Column(name = "p95_duration_ms")
    public Double p95DurationMs;

    @Column(name = "avg_output_tokens_per_second")
    public Double avgOutputTokensPerSecond;

    @Column(name = "p50_output_tokens_per_second")
    public Double p50OutputTokensPerSecond;

    @Column(name = "p95_output_tokens_per_second")
    public Double p95OutputTokensPerSecond;

    @Column(name = "avg_topt_ms")
    public Double avgToptMs;

    @Column(name = "p50_topt_ms")
    public Double p50ToptMs;

    @Column(name = "p95_topt_ms")
    public Double p95ToptMs;

    @Column(name = "total_duration_ms")
    public Long totalDurationMs;

    @Column(name = "total_ttft_ms")
    public Long totalTtftMs;

    @Column(name = "total_stream_ms")
    public Long totalStreamMs;

    @Column(name = "total_think_ms")
    public Long totalThinkMs;
}
