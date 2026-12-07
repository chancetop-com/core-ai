package ai.core.server.sandbox.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * @author xander
 */
public class SandboxEventRecorder {
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxEventRecorder.class);
    private static final int MAX_SUMMARY_CHARS = 500;
    private static final int MAX_DETAIL_CHARS = 8000;

    private static String resolvePodName() {
        var hostname = System.getenv("HOSTNAME");
        if (hostname != null && !hostname.isBlank()) return hostname;
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private final SandboxEventStore store;
    private final String providerType;
    private final String serverPod;

    public SandboxEventRecorder(SandboxEventStore store, String providerType) {
        this.store = store;
        this.providerType = providerType == null || providerType.isBlank() ? "unknown" : providerType;
        this.serverPod = resolvePodName();
    }

    public String providerType() {
        return providerType;
    }

    public void record(PgSandboxEventRow row) {
        if (store == null || row == null) return;
        try {
            if (row.id == null || row.id.isBlank()) {
                row.id = UUID.randomUUID().toString();
            }
            if (row.sandboxId == null || row.sandboxId.isBlank()) {
                row.sandboxId = "pending";
            }
            if (row.providerType == null || row.providerType.isBlank()) {
                row.providerType = providerType;
            }
            if (row.serverPod == null || row.serverPod.isBlank()) {
                row.serverPod = serverPod;
            }
            if (row.severity == null || row.severity.isBlank()) {
                row.severity = "INFO";
            }
            if (row.summary == null || row.summary.isBlank()) {
                row.summary = row.eventType != null ? row.eventType : "sandbox event";
            } else if (row.summary.length() > MAX_SUMMARY_CHARS) {
                row.summary = row.summary.substring(0, MAX_SUMMARY_CHARS);
            }
            if (row.detailJson != null && row.detailJson.length() > MAX_DETAIL_CHARS) {
                row.detailJson = row.detailJson.substring(0, MAX_DETAIL_CHARS);
            }
            if (row.createdAt == null) {
                row.createdAt = ZonedDateTime.now();
            }
            store.insert(row);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to persist sandbox event: sandboxId={}, eventType={}",
                    row.sandboxId, row.eventType, e);
        }
    }

    public void recordSimple(EventContext ctx, String eventType, String severity, String failureCode, String summary) {
        var row = new PgSandboxEventRow();
        row.sandboxId = ctx.sandboxId();
        row.sessionId = ctx.sessionId();
        row.userId = ctx.userId();
        row.sandboxKind = ctx.sandboxKind();
        row.podName = ctx.podName();
        row.eventType = eventType;
        row.severity = severity;
        row.failureCode = failureCode;
        row.summary = summary;
        record(row);
    }

    public void recordAdminAction(EventContext ctx, String actorUserId, String failureCode,
                                  String summary, String detailJson) {
        var row = new PgSandboxEventRow();
        row.sandboxId = ctx.sandboxId();
        row.sessionId = ctx.sessionId();
        row.userId = ctx.userId();
        row.sandboxKind = ctx.sandboxKind();
        row.podName = ctx.podName();
        row.actorUserId = actorUserId;
        row.eventType = "ADMIN_ACTION";
        row.severity = "INFO";
        row.failureCode = failureCode;
        row.summary = summary;
        row.detailJson = detailJson;
        record(row);
    }

    public record EventContext(String sandboxId, String sessionId, String userId, String sandboxKind, String podName) {
        public EventContext(String sandboxId, String sessionId, String userId) {
            this(sandboxId, sessionId, userId, null, null);
        }
    }
}
