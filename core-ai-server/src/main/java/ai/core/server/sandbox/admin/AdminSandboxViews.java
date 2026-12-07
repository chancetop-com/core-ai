package ai.core.server.sandbox.admin;

import ai.core.api.server.sandbox.AdminSandboxActionResultView;
import ai.core.api.server.sandbox.AdminSandboxDetailView;
import ai.core.api.server.sandbox.AdminSandboxEventView;
import ai.core.api.server.sandbox.AdminSandboxItemView;
import ai.core.api.server.sandbox.ListAdminSandboxEventsRequest;
import ai.core.api.server.sandbox.ListAdminSandboxesRequest;
import ai.core.server.sandbox.kubernetes.KubernetesPodDetails;
import ai.core.server.sandbox.kubernetes.KubernetesPodDiagnostics;
import ai.core.server.sandbox.snapshot.SandboxSnapshotDoc;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * @author xander
 */
final class AdminSandboxViews {
    static boolean matchesFilter(AdminSandboxItemView item, ListAdminSandboxesRequest req) {
        if (req == null) return true;
        if (req.kind != null && !req.kind.isBlank() && !req.kind.equalsIgnoreCase(item.kind)) return false;
        if (req.status != null && !req.status.isBlank() && !req.status.equalsIgnoreCase(item.status)) return false;
        if (req.userId != null && !req.userId.isBlank() && !req.userId.equals(item.userId)) return false;
        if (req.sessionId != null && !req.sessionId.isBlank() && !req.sessionId.equals(item.sessionId)) return false;
        if (Boolean.TRUE.equals(req.onlyOrphan) && !"ORPHAN_CR".equals(item.reconciliationState)
                && !"DANGLING_BINDING".equals(item.reconciliationState)) return false;
        if (Boolean.TRUE.equals(req.onlyOom) && !isOom(item)) return false;
        if (Boolean.TRUE.equals(req.onlyAbnormal) && !isAbnormal(item)) return false;
        return matchesSearch(item, req.q);
    }

    static boolean isHardFailure(String failureCode) {
        return SandboxFailureCode.CONTAINER_OOM_KILLED.equals(failureCode)
                || SandboxFailureCode.POD_EVICTED.equals(failureCode)
                || SandboxFailureCode.IMAGE_PULL_ERROR.equals(failureCode)
                || SandboxFailureCode.CRASH_LOOP.equals(failureCode)
                || SandboxFailureCode.POD_UNSCHEDULABLE.equals(failureCode);
    }

    static String formatIso(ZonedDateTime timestamp) {
        return timestamp != null ? timestamp.toInstant().toString() : null;
    }

    static boolean isOlderThan(String isoTimestamp, Instant cutoff) {
        if (isoTimestamp == null || isoTimestamp.isBlank()) return true;
        try {
            return Instant.parse(isoTimestamp).isBefore(cutoff);
        } catch (Exception e) {
            return false;
        }
    }

    static SandboxEventQuery toEventQuery(ListAdminSandboxEventsRequest req) {
        if (req == null) return new SandboxEventQuery(null, null, null, null, null, null, null, false, null, 50, 0);
        ZonedDateTime since = req.hours != null && req.hours > 0 ? ZonedDateTime.now().minusHours(req.hours) : null;
        int limit = req.limit != null && req.limit > 0 ? Math.min(req.limit, 200) : 50;
        int offset = req.offset != null && req.offset > 0 ? req.offset : 0;
        return new SandboxEventQuery(req.q, req.sandboxId, req.sessionId, req.userId, req.severity, req.failureCode,
                req.eventType, Boolean.TRUE.equals(req.onlyFailures), since, limit, offset);
    }

    static AdminSandboxItemView copyItem(AdminSandboxItemView s) {
        var copy = new AdminSandboxItemView();
        copy.sandboxId = s.sandboxId;
        copy.kind = s.kind;
        copy.status = s.status;
        copy.reconciliationState = s.reconciliationState;
        copy.userId = s.userId;
        copy.sessionId = s.sessionId;
        copy.podName = s.podName;
        copy.podPhase = s.podPhase;
        copy.podIp = s.podIp;
        copy.nodeName = s.nodeName;
        copy.restartCount = s.restartCount;
        copy.exitCode = s.exitCode;
        copy.k8sReason = s.k8sReason;
        copy.failureCode = s.failureCode;
        copy.failureSummary = s.failureSummary;
        copy.memoryUsageBytes = s.memoryUsageBytes;
        copy.memoryLimitBytes = s.memoryLimitBytes;
        copy.oomKillCount = s.oomKillCount;
        copy.runningAsyncTasks = s.runningAsyncTasks;
        copy.createdAt = s.createdAt;
        copy.shutdownTime = s.shutdownTime;
        copy.bindingUpdatedAt = s.bindingUpdatedAt;
        copy.latestSnapshotAt = s.latestSnapshotAt;
        copy.latestSnapshotBytes = s.latestSnapshotBytes;
        copy.latestSnapshotFileCount = s.latestSnapshotFileCount;
        copy.trackedLocally = s.trackedLocally;
        copy.turnActive = s.turnActive;
        return copy;
    }

    static AdminSandboxActionResultView actionResult(boolean success, String sandboxId, String message,
                                                     String snapshotId, String shutdownTime) {
        var view = new AdminSandboxActionResultView();
        view.success = success;
        view.sandboxId = sandboxId;
        view.message = message;
        view.snapshotId = snapshotId;
        view.shutdownTime = shutdownTime;
        return view;
    }

    static AdminSandboxDetailView.ContainerView toContainerView(KubernetesPodDiagnostics.ContainerDiagnostic c) {
        var view = new AdminSandboxDetailView.ContainerView();
        view.name = c.name();
        view.ready = c.ready();
        view.restartCount = c.restartCount();
        view.image = c.image();
        view.waitingReason = c.waitingReason();
        view.waitingMessage = c.waitingMessage();
        view.terminatedReason = c.terminatedReason();
        view.lastTerminatedReason = c.lastTerminatedReason();
        view.exitCode = c.exitCode();
        view.finishedAt = c.finishedAt();
        view.terminatedMessage = c.terminatedMessage();
        return view;
    }

    static AdminSandboxDetailView.K8sEventView toK8sEventView(KubernetesPodDetails.K8sEvent e) {
        var view = new AdminSandboxDetailView.K8sEventView();
        view.type = e.type;
        view.reason = e.reason;
        view.message = e.message;
        view.count = e.count;
        view.lastTimestamp = e.lastTimestamp != null ? e.lastTimestamp : e.eventTime;
        return view;
    }

    static AdminSandboxDetailView.SnapshotView toSnapshotView(SandboxSnapshotDoc doc) {
        var view = new AdminSandboxDetailView.SnapshotView();
        view.id = doc.id;
        view.epoch = doc.epoch;
        view.status = doc.status;
        view.sizeBytes = doc.sizeBytes;
        view.fileCount = doc.fileCount;
        view.runtimeVersion = doc.runtimeVersion;
        view.createdAt = formatIso(doc.createdAt);
        view.expiresAt = formatIso(doc.expiresAt);
        return view;
    }

    static AdminSandboxEventView toEventView(PgSandboxEventRow row) {
        var view = new AdminSandboxEventView();
        view.id = row.id;
        view.sandboxId = row.sandboxId;
        view.sessionId = row.sessionId;
        view.userId = row.userId;
        view.providerType = row.providerType;
        view.sandboxKind = row.sandboxKind;
        view.eventType = row.eventType;
        view.severity = row.severity;
        view.failureCode = row.failureCode;
        view.summary = row.summary;
        view.podName = row.podName;
        view.podPhase = row.podPhase;
        view.exitCode = row.exitCode;
        view.restartCount = row.restartCount;
        view.k8sReason = row.k8sReason;
        view.serverPod = row.serverPod;
        view.actorUserId = row.actorUserId;
        view.detailJson = row.detailJson;
        view.createdAt = formatIso(row.createdAt);
        return view;
    }

    private static boolean matchesSearch(AdminSandboxItemView item, String q) {
        if (q == null || q.isBlank()) return true;
        var needle = q.trim().toLowerCase(Locale.ROOT);
        return contains(item.sandboxId, needle) || contains(item.sessionId, needle)
                || contains(item.userId, needle) || contains(item.podName, needle)
                || contains(item.failureCode, needle) || contains(item.failureSummary, needle);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static boolean isOom(AdminSandboxItemView item) {
        return SandboxFailureCode.CONTAINER_OOM_KILLED.equals(item.failureCode)
                || SandboxFailureCode.SUBPROCESS_OOM_KILLED.equals(item.failureCode)
                || item.oomKillCount != null && item.oomKillCount > 0;
    }

    private static boolean isAbnormal(AdminSandboxItemView item) {
        return item.failureCode != null
                || item.restartCount != null && item.restartCount > 0
                || isAbnormalReconciliation(item.reconciliationState)
                || "ERROR".equals(item.status);
    }

    private static boolean isAbnormalReconciliation(String state) {
        return !"BOUND".equals(state) && !"WORKSPACE".equals(state) && !"SYSTEM".equals(state);
    }

    private AdminSandboxViews() {
    }
}
