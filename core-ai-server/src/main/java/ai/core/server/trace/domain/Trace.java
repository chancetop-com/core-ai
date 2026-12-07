package ai.core.server.trace.domain;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * @author Xander
 */
public class Trace {
    public String id;

    public String traceId;

    public String name;

    public String model;

    // provider that actually served the LLM calls in this trace; null for traces ingested before
    // provider attribution was recorded (analytics then falls back to the model-to-provider mapping)
    public String providerId;

    // model that actually answered the first LLM call when it differs from the requested alias;
    // null when the request was served by the alias itself or the producer did not report it
    public String resolvedModel;

    // gateway traffic plane and pool that served this trace's LLM calls, plus cross-pool overflow
    // metadata; null for traces that never went through the gateway
    public String trafficPlane;

    public String routingPool;

    public String requestedPool;

    public Boolean crossPoolFallback;

    public String fallbackReason;

    public String type;       // agent | llm_call | external

    public String source;     // chat | test | api | a2a | scheduled | workflow | llm_test | llm_api | gateway | external | cli | desktop

    public String agentName;

    public String agentId;

    public String sessionId;

    public String userId;

    public TraceStatus status;

    public String errorMessage;

    public String input;

    public String output;

    public Map<String, String> metadata;

    public Long inputTokens;

    public Long outputTokens;

    public Long totalTokens;

    public Long cachedTokens;

    public Double costUsd;

    public Long durationMs;

    public ZonedDateTime startedAt;

    public ZonedDateTime completedAt;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
