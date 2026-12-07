package ai.core.server.sandbox.admin;

/**
 * @author xander
 */
public final class SandboxFailureCode {
    public static final String CONTAINER_OOM_KILLED = "CONTAINER_OOM_KILLED";
    public static final String SUBPROCESS_OOM_KILLED = "SUBPROCESS_OOM_KILLED";
    public static final String DISK_FULL = "DISK_FULL";
    public static final String POD_EVICTED = "POD_EVICTED";
    public static final String POD_UNSCHEDULABLE = "POD_UNSCHEDULABLE";
    public static final String IMAGE_PULL_ERROR = "IMAGE_PULL_ERROR";
    public static final String CRASH_LOOP = "CRASH_LOOP";
    public static final String POD_GONE = "POD_GONE";
    public static final String QUOTA_EXCEEDED = "QUOTA_EXCEEDED";
    public static final String WARM_POOL_EXHAUSTED = "WARM_POOL_EXHAUSTED";
    public static final String CREATE_TIMEOUT = "CREATE_TIMEOUT";
    public static final String PROVIDER_ERROR = "PROVIDER_ERROR";
    public static final String RUNTIME_UNREACHABLE = "RUNTIME_UNREACHABLE";
    public static final String RUNTIME_TIMEOUT = "RUNTIME_TIMEOUT";
    public static final String SNAPSHOT_CAPTURE_FAILED = "SNAPSHOT_CAPTURE_FAILED";
    public static final String SNAPSHOT_RESTORE_DEGRADED = "SNAPSHOT_RESTORE_DEGRADED";
    public static final String TTL_EXPIRED = "TTL_EXPIRED";
    public static final String IDLE_EVICTED = "IDLE_EVICTED";
    public static final String MEMORY_EVICTED = "MEMORY_EVICTED";
    public static final String ADMIN_RELEASED = "ADMIN_RELEASED";

    private SandboxFailureCode() {
    }
}
