package ai.core.server.trace;

import ai.core.server.trace.domain.TraceStatus;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * A partial trace update keyed by trace id. Ingest and cleanup only ever touch a handful of columns,
 * never the whole document: concurrent requests increment the token counters while another one sets
 * the payload, and a full replace would drop one of the two.
 *
 * @author stephen
 */
public class TraceUpdate {
    public String traceId;
    // when set, the update only applies if the trace is still in this status
    public TraceStatus requireStatus;

    public TraceStatus status;
    public String errorMessage;
    public boolean clearErrorMessage;
    public String input;
    public String output;
    public Long durationMs;
    public ZonedDateTime completedAt;
    public ZonedDateTime updatedAt;

    public String name;
    public String sessionId;
    public String userId;
    public String source;
    public String type;
    public String agentName;
    public String agentId;
    public String model;
    // provider that actually served the call; set only when known (gateway-routed traces)
    public String providerId;
    // true once any span of the trace crossed pools; never cleared, so a later non-overflow span
    // cannot hide that the trace needed an overflow attempt
    public Boolean crossPoolFallback;
    public Map<String, String> metadata;
    // write the identity columns even when null, used when the root span replaces a provisional trace
    public boolean writeIdentityNulls;

    // when set, only this column is written, and only while it is still null or blank
    public EmptyGuard setOnlyWhenEmpty;
    public String valueWhenEmpty;
    // NAME may also be replaced while it still holds one of these generic operation titles
    public List<String> namePlaceholders;

    public Long inputTokensDelta;
    public Long outputTokensDelta;
    public Long totalTokensDelta;
    public Long cachedTokensDelta;
    public Double costUsdDelta;

    // absolute totals produced by recomputing from spans; applied with max semantics so a stale
    // concurrent recompute can never lower a newer value
    public Long inputTokens;
    public Long outputTokens;
    public Long totalTokens;
    public Long cachedTokens;
    public Double costUsd;

    public enum EmptyGuard {
        AGENT_NAME, AGENT_ID, MODEL, NAME, PROVIDER_ID
    }
}
