package ai.core.api.server.analytics;

import core.framework.api.json.Property;

/**
 * @author stephen
 */
public class LlmThroughputPointView {
    @Property(name = "bucketStart")
    public String bucketStart;

    @Property(name = "calls")
    public Long calls;

    @Property(name = "errors")
    public Long errors;

    @Property(name = "inputTokens")
    public Long inputTokens;

    @Property(name = "outputTokens")
    public Long outputTokens;

    @Property(name = "cachedTokens")
    public Long cachedTokens;

    @Property(name = "costUsd")
    public Double costUsd;

    /** Total time inside the bucket's LLM calls (request issued to last streamed token). */
    @Property(name = "callMs")
    public Long callMs;

    /** Time to first token over the same calls. */
    @Property(name = "ttftMs")
    public Long ttftMs;

    /** Time after the first token (reasoning, tool-call JSON and answer streaming). */
    @Property(name = "streamMs")
    public Long streamMs;

    /** The part of {@code streamMs} spent reasoning before the first answer content token. */
    @Property(name = "thinkMs")
    public Long thinkMs;
}
