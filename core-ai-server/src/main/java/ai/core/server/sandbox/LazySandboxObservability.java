package ai.core.server.sandbox;

import ai.core.api.server.session.SandboxEvent;
import ai.core.api.server.session.SandboxEventType;
import ai.core.sandbox.Sandbox;
import ai.core.server.sandbox.admin.SandboxDiagnosticAuditor;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import ai.core.tool.ToolCallResult;
import io.opentelemetry.api.trace.Span;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * @author xander
 */
final class LazySandboxObservability {
    private static final Logger LOGGER = LoggerFactory.getLogger(LazySandboxObservability.class);

    private final Consumer<SandboxEvent> eventDispatcher;
    private final String sessionId;
    private final String userId;
    private final AtomicReference<String> pendingAgentNotice = new AtomicReference<>();

    LazySandboxObservability(Consumer<SandboxEvent> eventDispatcher, String sessionId, String userId) {
        this.eventDispatcher = eventDispatcher;
        this.sessionId = sessionId;
        this.userId = userId;
    }

    void dispatchEvent(Sandbox delegate, SandboxEventType type) {
        dispatchEvent(delegate, type, null, null);
    }

    void dispatchEvent(Sandbox delegate, SandboxEventType type, Long durationMs, String readyMessage) {
        if (eventDispatcher == null) return;

        try {
            var sandboxId = delegate != null ? delegate.getId() : "pending";
            var hostname = delegate != null ? delegate.hostname() : null;
            var ip = delegate != null ? delegate.ip() : null;
            var image = delegate != null ? delegate.image() : null;
            var event = switch (type) {
                case CREATING -> SandboxEvent.creating(sessionId, sandboxId);
                case READY -> {
                    var readyEvent = SandboxEvent.ready(sessionId, sandboxId, durationMs != null ? durationMs : 0L, hostname, ip, image);
                    if (readyMessage != null) readyEvent.message = readyMessage;
                    yield readyEvent;
                }
                case ERROR -> SandboxEvent.error(sessionId, sandboxId, "Sandbox error");
                case REPLACING -> SandboxEvent.replacing(sessionId, sandboxId);
                case TERMINATED -> SandboxEvent.terminated(sessionId, sandboxId);
            };
            eventDispatcher.accept(event);
        } catch (Exception e) {
            LOGGER.warn("failed to dispatch sandbox event: type={}", type, e);
        }
    }

    ToolCallResult attachPendingNotice(ToolCallResult result) {
        if (result == null) return null;
        var notice = pendingAgentNotice.getAndSet(null);
        if (notice == null) return result;
        var existing = result.getResult();
        var combined = existing == null || existing.isEmpty() ? notice : existing + "\n\n" + notice;
        return result.withResult(combined).withStats("sandboxNotice", notice);
    }

    ToolCallResult onToolExecuted(SandboxDiagnosticAuditor auditor, Sandbox delegate, String toolName, ToolCallResult result) {
        if (auditor != null) {
            auditor.onToolResult(delegate, sessionId, userId, toolName, result);
        }
        return attachPendingNotice(result);
    }

    void onBeforeReplace(SandboxDiagnosticAuditor auditor, Sandbox current) {
        dispatchEvent(current, SandboxEventType.REPLACING);
        if (auditor != null) {
            auditor.onBeforeReplace(current, sessionId, userId);
        }
    }

    void recordAcquire(SandboxDiagnosticAuditor auditor, Sandbox delegate, AcquireOutcome outcome) {
        recordLifecycleSpan(delegate, outcome);
        if (auditor != null) {
            auditor.onAcquired(delegate, sessionId, userId, outcome.totalDurationMs());
            if (outcome.restore().outcome() == SandboxSnapshotService.RestoreOutcome.DEGRADED) {
                auditor.onRestoreDegraded(delegate, sessionId, userId);
            }
        }
        var notice = buildAgentNotice(delegate, outcome);
        if (notice != null) {
            pendingAgentNotice.set(notice);
        }
    }

    private String buildAgentNotice(Sandbox delegate, AcquireOutcome outcome) {
        var restoreOutcome = outcome.restore().outcome();
        if (outcome.replaced()) {
            var newId = delegate != null ? delegate.getId() : "unknown";
            if (restoreOutcome == SandboxSnapshotService.RestoreOutcome.RESTORED) {
                var ts = outcome.restore().snapshotCreatedAt() != null
                        ? outcome.restore().snapshotCreatedAt().toString()
                        : "an earlier checkpoint";
                return "[Sandbox Notice] Previous sandbox (" + outcome.previousId() + ") was replaced by a new sandbox (" + newId
                        + "). Files were restored from the last snapshot captured at " + ts
                        + "; files created or modified after that snapshot may be missing.";
            }
            if (restoreOutcome == SandboxSnapshotService.RestoreOutcome.DEGRADED) {
                return "[Sandbox Notice] Previous sandbox (" + outcome.previousId() + ") was replaced by a new sandbox (" + newId
                        + "), and restoring the previous snapshot failed; starting from a clean sandbox.";
            }
            return "[Sandbox Notice] Previous sandbox (" + outcome.previousId() + ") was replaced by a new sandbox (" + newId
                    + "); starting from a clean sandbox, so previously created temporary files may be missing.";
        }
        if (restoreOutcome == SandboxSnapshotService.RestoreOutcome.DEGRADED) {
            return "[Sandbox Notice] Previous work files could not be restored from snapshot; starting from a clean sandbox.";
        }
        return null;
    }

    private void recordLifecycleSpan(Sandbox delegate, AcquireOutcome outcome) {
        var span = Span.current();
        if (!span.getSpanContext().isValid()) return;
        if (delegate != null) span.setAttribute("sandbox.id", delegate.getId());
        span.setAttribute("sandbox.replaced", outcome.replaced());
        if (outcome.previousId() != null) span.setAttribute("sandbox.previous_id", outcome.previousId());
        span.setAttribute("sandbox.acquire_ms", outcome.acquireDurationMs());
        span.setAttribute("sandbox.ready_ms", outcome.totalDurationMs());
        span.setAttribute("sandbox.snapshot.outcome", outcome.restore().outcome().name());
        if (outcome.restore().snapshotCreatedAt() != null) {
            span.setAttribute("sandbox.snapshot.created_at", outcome.restore().snapshotCreatedAt().toString());
        }
    }

    record AcquireOutcome(String previousId, boolean replaced, long acquireDurationMs, long totalDurationMs,
                          SandboxSnapshotService.RestoreResult restore) {
    }
}
