package ai.core.server.trace.domain;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * @author Xander
 */
public class Span {
    public String id;

    public String traceId;

    public String userId;

    public String spanId;

    public String parentSpanId;

    public String name;

    public SpanType type;

    public String model;

    // model that actually answered when it differs from the requested alias (gateway fallback or a
    // renamed upstream); null for spans ingested before the gateway recorded it
    public String resolvedModel;

    public String providerId;

    // gateway traffic plane ("external" | "agent") and pool that served this call; null for calls that
    // never went through the gateway
    public String trafficPlane;

    public String routingPool;

    // pool the request started in, set only when the call crossed pools
    public String requestedPool;

    // true when the serving attempt came from an overflow pool; null when the producer did not report it
    public Boolean crossPoolFallback;

    // quota_429 | quota_body | outage | missing_model_direct
    public String fallbackReason;

    public String input;

    public String output;

    public Long inputTokens;

    public Long outputTokens;

    public Long cachedTokens;

    // Reasoning/thinking tokens included in output_tokens. They are generated before the answer starts,
    // so the gap between TTFT and the first answer token splits their generation time out of the
    // answer streaming time.
    public Long reasoningTokens;

    public Double costUsd;

    public String costSource;

    public String pricingModelId;

    public Double inputPricePer1MTokens;

    public Double outputPricePer1MTokens;

    public Long durationMs;

    public Long ttftMs;

    // Time to the first answer-content token; ttft_ms covers reasoning tokens too, this one starts the
    // answer's decode window.
    public Long firstContentMs;

    public SpanStatus status;

    public String errorMessage;

    // id of the client tool call this span was synthesized from; used to dedupe replayed
    // tool messages when each gateway request carries the full conversation history
    public String toolCallId;

    public Map<String, String> attributes;

    public ZonedDateTime startedAt;

    public ZonedDateTime completedAt;

    public ZonedDateTime createdAt;
}
