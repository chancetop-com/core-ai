package ai.core.server.trace;

import java.time.ZonedDateTime;

/**
 * One time bucket of LLM call throughput, read from {@code app.spans} (type {@code LLM}).
 *
 * @author stephen
 */
public class LlmThroughputRow {
    public ZonedDateTime bucketStart;
    public Long calls;
    public Long errors;
    public Long inputTokens;
    public Long outputTokens;
    public Long cachedTokens;
    public Double costUsd;
    /** Total time inside LLM calls: request issued to last streamed token. */
    public Long callMs;
    /** Time to first token over the same calls; the part of {@link #callMs} a user waits before any output. */
    public Long ttftMs;
    /** Time after the first token (reasoning, tool-call JSON and answer streaming). */
    public Long streamMs;
    /** The part of {@link #streamMs} spent reasoning before the first answer content token. */
    public Long thinkMs;
}
