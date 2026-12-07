package ai.core.api.server.gateway;

import java.util.List;

/**
 * Shared routing constants for gateway pools, billing modes, model management modes and plane policies.
 *
 * @author stephen
 */
public final class GatewayRoutingConstants {
    public static final String PLANE_EXTERNAL = "external";
    public static final String PLANE_AGENT = "agent";

    public static final String POOL_OFFICIAL = "official";
    public static final String POOL_CODING = "coding";
    // a provider without a configured pool still has to be reported somewhere: trace attributes use this
    // value instead of null, so plane/pool analytics never mix "unknown" with a real pool name
    public static final String POOL_DEFAULT = "default";
    public static final String POOL_PATTERN = "^[a-z0-9][a-z0-9-]{0,31}$";

    public static final String FALLBACK_REASON_QUOTA_429 = "quota_429";
    public static final String FALLBACK_REASON_QUOTA_BODY = "quota_body";
    public static final String FALLBACK_REASON_OUTAGE = "outage";
    public static final String FALLBACK_REASON_MISSING_MODEL_DIRECT = "missing_model_direct";

    public static final long DEFAULT_POOL_PRIORITY = 100L;

    public static final String BILLING_PAY_PER_TOKEN = "PAY_PER_TOKEN";
    public static final String BILLING_SUBSCRIPTION = "SUBSCRIPTION";
    public static final String BILLING_CREDIT = "CREDIT";

    public static final String MODEL_MANAGEMENT_EXPLICIT_ROWS = "EXPLICIT_ROWS";
    public static final String MODEL_MANAGEMENT_BINDINGS = "BINDINGS";

    public static final String OVERFLOW_TRIGGER_QUOTA_ONLY = "QUOTA_ONLY";
    public static final String OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE = "QUOTA_AND_OUTAGE";

    public static final String MISSING_MODEL_ALLOW_OFFICIAL_DIRECT = "allow-official-direct";
    public static final String MISSING_MODEL_STRICT = "strict";

    public static final int DEFAULT_CONSECUTIVE_QUOTA_FAILURES = 3;
    public static final int DEFAULT_OPEN_MINUTES = 2;

    public static final List<String> DEFAULT_SCOPED_ENDPOINTS = List.of("chat.completions", "responses", "messages");

    private GatewayRoutingConstants() {
    }
}
