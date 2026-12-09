package ai.core.server.async;

/**
 * Standard machine-readable error codes for asynchronous agent and LLM invocations.
 *
 * @author xander
 */
public final class AsyncErrorCodes {
    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    public static final String UNAUTHORIZED = "UNAUTHORIZED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String TARGET_NOT_ALLOWED = "TARGET_NOT_ALLOWED";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT";
    public static final String QUOTA_EXCEEDED = "QUOTA_EXCEEDED";
    public static final String CAPACITY_EXCEEDED = "CAPACITY_EXCEEDED";
    public static final String KAFKA_DISABLED = "KAFKA_DISABLED";
    public static final String MAX_TURNS_EXCEEDED = "MAX_TURNS_EXCEEDED";
    public static final String DEADLINE_EXCEEDED = "DEADLINE_EXCEEDED";
    public static final String EXECUTION_FAILED = "EXECUTION_FAILED";
    public static final String EXECUTION_OUTCOME_UNKNOWN = "EXECUTION_OUTCOME_UNKNOWN";
    public static final String CANCELLED = "CANCELLED";

    private AsyncErrorCodes() {
    }
}
