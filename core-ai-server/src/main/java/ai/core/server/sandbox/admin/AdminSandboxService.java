package ai.core.server.sandbox.admin;

import ai.core.api.server.sandbox.AdminSandboxActionResultView;
import ai.core.api.server.sandbox.AdminSandboxDetailView;
import ai.core.api.server.sandbox.AdminSandboxEventListView;
import ai.core.api.server.sandbox.AdminSandboxEventView;
import ai.core.api.server.sandbox.AdminSandboxItemView;
import ai.core.api.server.sandbox.AdminSandboxListView;
import ai.core.api.server.sandbox.AdminSandboxLogsView;
import ai.core.api.server.sandbox.AdminSandboxOverviewView;
import ai.core.api.server.sandbox.AdminSandboxPruneResultView;
import ai.core.api.server.sandbox.DeleteAdminSandboxRequest;
import ai.core.api.server.sandbox.GetAdminSandboxLogsRequest;
import ai.core.api.server.sandbox.ListAdminSandboxEventsRequest;
import ai.core.api.server.sandbox.ListAdminSandboxesRequest;
import ai.core.api.server.sandbox.PruneAdminSandboxesRequest;
import ai.core.api.server.sandbox.RenewAdminSandboxRequest;
import ai.core.sandbox.SandboxConstants;
import ai.core.server.sandbox.SandboxBindingStore;
import ai.core.server.sandbox.SandboxManager;
import ai.core.server.sandbox.agentsandbox.AgentSandboxProvider;
import ai.core.server.sandbox.kubernetes.KubernetesClient;
import ai.core.server.sandbox.kubernetes.KubernetesPodDetails;
import ai.core.server.sandbox.kubernetes.KubernetesPodDiagnostics;
import ai.core.server.sandbox.kubernetes.KubernetesSandboxProvider;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * @author xander
 */
public class AdminSandboxService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AdminSandboxService.class);
    private static final long ORPHAN_GRACE_SECONDS = 300L;
    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)(Bearer\\s+[A-Za-z0-9._\\-]{8,}|(?:api[_-]?key|token|authorization)\\s*[:=]\\s*[^\\s\"'&;]{8,}|sk-[A-Za-z0-9]{12,})");

    private static String redactSecrets(String raw) {
        if (raw == null || raw.isBlank()) return raw;
        return SECRET_PATTERN.matcher(raw).replaceAll("[REDACTED]");
    }

    public volatile Predicate<String> sessionBusy;

    private final SandboxManager sandboxManager;
    private final SandboxBindingStore bindingStore;
    private final SandboxSnapshotService snapshotService;
    private final SandboxEventStore eventStore;
    private final SandboxDiagnosticAuditor auditor;
    private final AdminSandboxReconciler reconciler;

    public AdminSandboxService(SandboxManager sandboxManager, SandboxBindingStore bindingStore,
                               SandboxSnapshotService snapshotService, SandboxEventStore eventStore,
                               SandboxDiagnosticAuditor auditor, AdminSandboxReconciler reconciler) {
        this.sandboxManager = sandboxManager;
        this.bindingStore = bindingStore;
        this.snapshotService = snapshotService;
        this.eventStore = eventStore;
        this.auditor = auditor;
        this.reconciler = reconciler;
    }

    public AdminSandboxOverviewView overview() {
        var reconciled = reconciler.reconcile(false);
        var since24h = ZonedDateTime.now().minusHours(24);
        var failures24h = eventStore != null ? eventStore.countFailuresByCodeSince(since24h) : Map.<String, Long>of();

        var view = new AdminSandboxOverviewView();
        view.enabled = sandboxManager != null && sandboxManager.provider() != null;
        view.providerType = auditor.recorder().providerType();
        view.claimsLive = reconciled.claimsLive();
        view.directCrsLive = reconciled.directCrsLive();
        view.podsLive = reconciled.podsLive();
        view.bindingsTotal = reconciled.bindingsTotal();
        view.orphansTotal = reconciled.orphansTotal();
        view.danglingBindingsTotal = reconciled.danglingBindingsTotal();
        view.warmPoolReady = reconciled.warmPoolReady();
        view.warmPoolDesired = reconciled.warmPoolDesired();
        if (sandboxManager != null) {
            var fleet = sandboxManager.fleet();
            view.createsTotal = fleet.createsTotal;
            view.createsFailedTotal = fleet.createsFailedTotal;
            view.evictedTotal = sandboxManager.evictedTotal();
            view.rejectedTotal = sandboxManager.rejectedTotal();
        } else {
            view.createsTotal = 0L;
            view.createsFailedTotal = 0L;
            view.evictedTotal = 0L;
            view.rejectedTotal = 0L;
        }
        view.oomCount24h = failures24h.getOrDefault(SandboxFailureCode.CONTAINER_OOM_KILLED, 0L)
                + failures24h.getOrDefault(SandboxFailureCode.SUBPROCESS_OOM_KILLED, 0L);
        view.replacedCount24h = eventStore != null ? eventStore.countByEventTypeSince("REPLACED", since24h) : 0L;
        view.evictedOrScheduledFailed24h = failures24h.getOrDefault(SandboxFailureCode.POD_EVICTED, 0L)
                + failures24h.getOrDefault(SandboxFailureCode.POD_UNSCHEDULABLE, 0L)
                + failures24h.getOrDefault(SandboxFailureCode.IMAGE_PULL_ERROR, 0L);
        view.snapshotFailed24h = failures24h.getOrDefault(SandboxFailureCode.SNAPSHOT_CAPTURE_FAILED, 0L)
                + failures24h.getOrDefault(SandboxFailureCode.SNAPSHOT_RESTORE_DEGRADED, 0L);
        view.failuresByCode24h = failures24h;
        return view;
    }

    public AdminSandboxListView list(ListAdminSandboxesRequest request) {
        var reconciled = reconciler.reconcile(true);
        var filtered = reconciled.items().stream().filter(item -> AdminSandboxViews.matchesFilter(item, request)).toList();
        var view = new AdminSandboxListView();
        view.enabled = sandboxManager != null && sandboxManager.provider() != null;
        view.providerType = auditor.recorder().providerType();
        view.total = filtered.size();
        view.items = filtered;
        return view;
    }

    public AdminSandboxDetailView detail(String sandboxId) {
        var reconciled = reconciler.reconcile(false);
        var item = reconciled.items().stream()
                .filter(i -> sandboxId.equals(i.sandboxId))
                .findFirst()
                .map(AdminSandboxViews::copyItem)
                .orElseGet(() -> historicalPlaceholder(sandboxId));

        var view = new AdminSandboxDetailView();
        view.sandbox = item;
        var pod = auditor.resolvePod(sandboxId, item.kind);
        var k8sEvents = pod != null ? auditor.listEvents(pod.getName()) : auditor.listEvents(sandboxId);
        var diag = pod != null ? KubernetesPodDiagnostics.analyze(pod, k8sEvents) : null;
        applyDiagnosticDetail(view, item, diag, k8sEvents);
        applyLiveHealthDetail(view, item);
        view.snapshots = loadSnapshots(item.sessionId);
        view.events = loadSandboxEvents(sandboxId);
        return view;
    }

    public AdminSandboxLogsView logs(String sandboxId, GetAdminSandboxLogsRequest request, String actorUserId) {
        int tailLines = request != null && request.tailLines != null ? request.tailLines : 200;
        boolean previous = request != null && Boolean.TRUE.equals(request.previous);
        var item = findItem(sandboxId);
        var pod = auditor.resolvePod(sandboxId, item != null ? item.kind : null);
        var view = new AdminSandboxLogsView();
        view.sandboxId = sandboxId;
        var resolvedPodName = resolvePodName(pod, item);
        view.podName = resolvedPodName;
        view.previous = previous;
        view.logs = redactSecrets(auditor.getPodLogs(sandboxId, item != null ? item.kind : null, tailLines, previous));
        auditor.recorder().recordAdminAction(
                eventContext(sandboxId, item, resolvedPodName),
                actorUserId, null, "Admin viewed sandbox logs (previous=" + previous + ", tail=" + tailLines + ")", null);
        return view;
    }

    public AdminSandboxEventListView events(ListAdminSandboxEventsRequest request) {
        var query = AdminSandboxViews.toEventQuery(request);
        var view = new AdminSandboxEventListView();
        if (eventStore == null) {
            view.total = 0L;
            view.items = List.of();
            return view;
        }
        view.total = eventStore.count(query);
        view.items = eventStore.query(query).stream().map(AdminSandboxViews::toEventView).toList();
        return view;
    }

    public AdminSandboxActionResultView captureSnapshot(String sandboxId, String actorUserId) {
        var item = findItem(sandboxId);
        if (item == null || item.podIp == null || item.podIp.isBlank()) {
            return AdminSandboxViews.actionResult(false, sandboxId, "Sandbox is not reachable for snapshot", null, null);
        }
        if (item.sessionId == null || item.sessionId.isBlank() || item.userId == null || item.userId.isBlank()) {
            return AdminSandboxViews.actionResult(false, sandboxId, "Sandbox has no bound session/user for snapshot", null, null);
        }
        if (snapshotService == null || !snapshotService.enabled()) {
            return AdminSandboxViews.actionResult(false, sandboxId, "Sandbox snapshot feature is disabled", null, null);
        }
        var target = new SandboxSnapshotService.CaptureTarget(
                sandboxId, item.podIp, SandboxConstants.RUNTIME_PORT, SandboxConstants.DEFAULT_IMAGE);
        boolean ok = snapshotService.captureManualSnapshot(item.sessionId, item.userId, target);
        if (!ok) {
            return AdminSandboxViews.actionResult(false, sandboxId, "Snapshot capture failed; check server logs and events", null, null);
        }
        reconciler.invalidateCache();
        var latest = snapshotService.latestAvailable(item.sessionId);
        auditor.recorder().recordAdminAction(
                eventContext(sandboxId, item, item.podName),
                actorUserId, null, "Admin triggered manual snapshot", null);
        return AdminSandboxViews.actionResult(true, sandboxId, "Snapshot captured", latest != null ? latest.id : null, null);
    }

    public AdminSandboxActionResultView renew(String sandboxId, RenewAdminSandboxRequest request, String actorUserId) {
        int extendSeconds = request != null && request.extendSeconds != null && request.extendSeconds > 0
                ? Math.min(request.extendSeconds, 86_400) : 3600;
        var newShutdownTime = Instant.now().plus(extendSeconds, ChronoUnit.SECONDS).toString();
        var item = findItem(sandboxId);
        if (sandboxManager != null) {
            sandboxManager.renew(sandboxId);
        }
        patchRemoteShutdownTime(sandboxId, item != null ? item.kind : null, newShutdownTime);
        reconciler.invalidateCache();
        auditor.recorder().recordAdminAction(
                eventContext(sandboxId, item, item != null ? item.podName : null),
                actorUserId, null, "Admin extended TTL by " + extendSeconds + "s until " + newShutdownTime, null);
        return AdminSandboxViews.actionResult(true, sandboxId, "Renewed until " + newShutdownTime, null, newShutdownTime);
    }

    public AdminSandboxActionResultView delete(String sandboxId, DeleteAdminSandboxRequest request, String actorUserId) {
        boolean snapFirst = request != null && Boolean.TRUE.equals(request.snapshotBeforeDelete);
        boolean force = request != null && Boolean.TRUE.equals(request.force);
        var item = findItem(sandboxId);
        if (!force && item != null && isSessionBusy(item.sessionId)) {
            return AdminSandboxViews.actionResult(false, sandboxId,
                    "Sandbox has an active turn or running async task; enable force delete to terminate it anyway", null, null);
        }
        if (snapFirst && item != null && item.podIp != null && item.sessionId != null && item.userId != null) {
            var snapRes = captureSnapshot(sandboxId, actorUserId);
            if (!force && !Boolean.TRUE.equals(snapRes.success)) {
                return AdminSandboxViews.actionResult(false, sandboxId,
                        "Aborted deletion because pre-delete snapshot failed: " + snapRes.message
                                + " (enable force delete to delete without snapshot)", null, null);
            }
        }
        var pod = auditor.resolvePod(sandboxId, item != null ? item.kind : null);
        var diag = pod != null ? KubernetesPodDiagnostics.analyze(pod, auditor.listEvents(pod.getName())) : null;
        deleteRemoteAndLocal(sandboxId, item);
        if (item != null && item.sessionId != null && bindingStore != null) {
            bindingStore.deleteBinding(item.sessionId);
        }
        reconciler.invalidateCache();
        var resolvedPodName = resolvePodName(pod, item);
        auditor.recorder().recordAdminAction(
                eventContext(sandboxId, item, resolvedPodName),
                actorUserId, SandboxFailureCode.ADMIN_RELEASED,
                "Admin deleted sandbox" + (snapFirst ? " (snapshot captured first)" : "") + (force ? " [forced]" : ""),
                diag != null ? diag.detailJson() : null);
        return AdminSandboxViews.actionResult(true, sandboxId, "Sandbox deleted", null, null);
    }

    private String resolvePodName(KubernetesClient.PodInfo pod, AdminSandboxItemView item) {
        if (pod != null && pod.getName() != null) return pod.getName();
        return item != null ? item.podName : null;
    }

    private SandboxEventRecorder.EventContext eventContext(String sandboxId, AdminSandboxItemView item, String podName) {
        return new SandboxEventRecorder.EventContext(
                sandboxId,
                item != null ? item.sessionId : null,
                item != null ? item.userId : null,
                item != null ? item.kind : null,
                podName);
    }

    private boolean isSessionBusy(String sessionId) {
        var check = sessionBusy;
        if (check == null || sessionId == null || sessionId.isBlank()) return false;
        try {
            return check.test(sessionId);
        } catch (RuntimeException e) {
            LOGGER.warn("session busy check failed, failing closed for admin delete: sessionId={}", sessionId, e);
            return true;
        }
    }

    public AdminSandboxPruneResultView pruneOrphans(PruneAdminSandboxesRequest request, String actorUserId) {
        boolean dryRun = request == null || !Boolean.FALSE.equals(request.dryRun);
        var reconciled = reconciler.reconcile(false);
        var cutoff = Instant.now().minusSeconds(ORPHAN_GRACE_SECONDS);
        var orphanIds = new ArrayList<String>();
        var danglingSessions = new ArrayList<String>();

        for (var item : reconciled.items()) {
            if ("ORPHAN_CR".equals(item.reconciliationState) && AdminSandboxViews.isOlderThan(item.createdAt, cutoff)) {
                orphanIds.add(item.sandboxId);
                if (!dryRun) deleteRemoteAndLocal(item.sandboxId, item);
            }
        }
        for (var sessionId : reconciled.danglingBindingSessions()) {
            danglingSessions.add(sessionId);
            if (!dryRun && bindingStore != null) bindingStore.deleteBinding(sessionId);
        }
        int deleted = dryRun ? 0 : orphanIds.size() + danglingSessions.size();
        if (!dryRun && deleted > 0) {
            reconciler.invalidateCache();
            auditor.recorder().recordAdminAction(new SandboxEventRecorder.EventContext("cluster", null, null),
                    actorUserId, SandboxFailureCode.ADMIN_RELEASED,
                    "Admin pruned " + orphanIds.size() + " orphan(s) and " + danglingSessions.size() + " dangling binding(s)",
                    null);
        }
        var view = new AdminSandboxPruneResultView();
        view.dryRun = dryRun;
        view.orphanResources = orphanIds;
        view.danglingBindingSessions = danglingSessions;
        view.deletedCount = deleted;
        return view;
    }

    private void patchRemoteShutdownTime(String sandboxId, String kind, String shutdownTime) {
        var provider = sandboxManager != null ? sandboxManager.provider() : null;
        if (!(provider instanceof AgentSandboxProvider agentProvider)) return;
        try {
            if ("claim".equalsIgnoreCase(kind) && agentProvider.extensionsClient() != null) {
                agentProvider.extensionsClient().patchShutdownTime(sandboxId, shutdownTime);
            } else if (agentProvider.client() != null) {
                agentProvider.client().patchShutdownTime(sandboxId, shutdownTime);
            }
        } catch (Exception e) {
            LOGGER.warn("failed to patch remote shutdownTime for sandbox={}", sandboxId, e);
        }
    }

    private void deleteRemoteAndLocal(String sandboxId, AdminSandboxItemView item) {
        if (sandboxManager != null) {
            var tracked = sandboxManager.get(sandboxId);
            if (tracked != null) {
                sandboxManager.release(tracked);
                return;
            }
        }
        var provider = sandboxManager != null ? sandboxManager.provider() : null;
        if (provider instanceof AgentSandboxProvider agentProvider) {
            deleteAgentSandboxRemote(agentProvider, sandboxId, item != null ? item.kind : null);
        } else if (provider instanceof KubernetesSandboxProvider k8sProvider) {
            k8sProvider.kubernetesClient().deletePod(sandboxId);
            k8sProvider.kubernetesClient().deleteService("svc-" + sandboxId);
        }
    }

    private void deleteAgentSandboxRemote(AgentSandboxProvider agentProvider, String sandboxId, String kind) {
        if (agentProvider.kubernetesClient() != null) {
            agentProvider.kubernetesClient().deleteService("svc-" + sandboxId);
        }
        if ("claim".equalsIgnoreCase(kind) && agentProvider.extensionsClient() != null) {
            agentProvider.extensionsClient().deleteClaim(sandboxId);
            return;
        }
        if (agentProvider.client() != null) {
            agentProvider.client().deleteSandbox(sandboxId);
        }
    }

    private void applyDiagnosticDetail(AdminSandboxDetailView view, AdminSandboxItemView item,
                                       KubernetesPodDiagnostics.PodDiagnostic diag,
                                       List<KubernetesPodDetails.K8sEvent> k8sEvents) {
        if (diag != null) {
            item.restartCount = diag.restartCount();
            item.exitCode = diag.exitCode();
            item.k8sReason = diag.k8sReason();
            if (diag.memoryLimitBytes() != null) item.memoryLimitBytes = diag.memoryLimitBytes();
            if (diag.failureCode() != null) {
                item.failureCode = diag.failureCode();
                item.failureSummary = diag.summary();
            }
            view.containers = diag.containers().stream().map(AdminSandboxViews::toContainerView).toList();
        } else {
            view.containers = List.of();
        }
        view.k8sEvents = k8sEvents.stream().map(AdminSandboxViews::toK8sEventView).toList();
    }

    private void applyLiveHealthDetail(AdminSandboxDetailView view, AdminSandboxItemView item) {
        var healthProbe = reconciler.healthProbe();
        if (healthProbe == null || item.podIp == null || item.podIp.isBlank()) return;
        var snap = healthProbe.probe(item.podIp, SandboxConstants.RUNTIME_PORT);
        if (snap == null) return;
        view.runtimeVersion = snap.runtimeVersion();
        view.runtimeBound = snap.bound();
        view.maxAsyncTasks = snap.maxAsyncTasks();
        view.workspaceAvailBytes = snap.workspaceAvailBytes();
        view.tmpAvailBytes = snap.tmpAvailBytes();
        view.uptimeSeconds = snap.uptimeSeconds();
        item.memoryUsageBytes = snap.memoryUsageBytes();
        if (snap.memoryLimitBytes() != null && snap.memoryLimitBytes() > 0) {
            item.memoryLimitBytes = snap.memoryLimitBytes();
        }
        item.oomKillCount = snap.oomKillCount();
        item.runningAsyncTasks = snap.runningAsyncTasks();
    }

    private List<AdminSandboxDetailView.SnapshotView> loadSnapshots(String sessionId) {
        if (snapshotService == null || sessionId == null || sessionId.isBlank()) return List.of();
        return snapshotService.listBySession(sessionId).stream().map(AdminSandboxViews::toSnapshotView).toList();
    }

    private List<AdminSandboxEventView> loadSandboxEvents(String sandboxId) {
        if (eventStore == null) return List.of();
        var query = new SandboxEventQuery(null, sandboxId, null, null, null, null, null, false, null, 100, 0);
        return eventStore.query(query).stream().map(AdminSandboxViews::toEventView).toList();
    }

    private AdminSandboxItemView findItem(String sandboxId) {
        return reconciler.reconcile(false).items().stream()
                .filter(i -> sandboxId.equals(i.sandboxId))
                .findFirst()
                .orElse(null);
    }

    private AdminSandboxItemView historicalPlaceholder(String sandboxId) {
        var item = new AdminSandboxItemView();
        item.sandboxId = sandboxId;
        item.kind = "historical";
        item.status = "TERMINATED";
        item.reconciliationState = "HISTORICAL";
        item.restartCount = 0;
        item.trackedLocally = Boolean.FALSE;
        var events = loadSandboxEvents(sandboxId);
        if (!events.isEmpty()) {
            var latest = events.getFirst();
            item.sessionId = latest.sessionId;
            item.userId = latest.userId;
            item.podName = latest.podName;
            item.podPhase = latest.podPhase;
            item.failureCode = latest.failureCode;
            item.failureSummary = latest.summary;
            item.exitCode = latest.exitCode;
            item.k8sReason = latest.k8sReason;
            item.restartCount = latest.restartCount != null ? latest.restartCount : 0;
        }
        return item;
    }
}
