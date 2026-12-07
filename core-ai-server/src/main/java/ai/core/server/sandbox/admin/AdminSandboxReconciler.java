package ai.core.server.sandbox.admin;

import ai.core.api.server.sandbox.AdminSandboxItemView;
import ai.core.sandbox.SandboxConstants;
import ai.core.server.sandbox.SandboxBindingEntry;
import ai.core.server.sandbox.SandboxBindingStore;
import ai.core.server.sandbox.SandboxManager;
import ai.core.server.sandbox.agentsandbox.AgentSandboxClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxFleetReader;
import ai.core.server.sandbox.agentsandbox.AgentSandboxProvider;
import ai.core.server.sandbox.kubernetes.KubernetesClient;
import ai.core.server.sandbox.kubernetes.KubernetesSandboxProvider;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * @author xander
 */
public class AdminSandboxReconciler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AdminSandboxReconciler.class);
    private static final String AGENT_SANDBOX_POD_SELECTOR = "agents.x-k8s.io/sandbox-name-hash";
    private static final int MAX_LIVE_HEALTH_PROBES = 25;
    private static final long CACHE_TTL_NANOS = Duration.ofSeconds(4).toNanos();

    public volatile Predicate<String> sessionBusy;

    private final SandboxManager sandboxManager;
    private final SandboxBindingStore bindingStore;
    private final SandboxSnapshotService snapshotService;
    private final SandboxEventStore eventStore;
    private final SandboxHealthProbe healthProbe;
    private volatile CachedFleet cachedBase;

    public AdminSandboxReconciler(SandboxManager sandboxManager, SandboxBindingStore bindingStore,
                                  SandboxSnapshotService snapshotService, SandboxEventStore eventStore,
                                  SandboxHealthProbe healthProbe) {
        this.sandboxManager = sandboxManager;
        this.bindingStore = bindingStore;
        this.snapshotService = snapshotService;
        this.eventStore = eventStore;
        this.healthProbe = healthProbe;
    }

    SandboxHealthProbe healthProbe() {
        return healthProbe;
    }

    public void invalidateCache() {
        cachedBase = null;
    }

    public ReconciledFleet reconcile(boolean probeHealth) {
        var base = loadOrRefreshBase();
        if (!probeHealth) return base;
        var cloned = copyItems(base.items());
        probeLiveHealth(cloned);
        return new ReconciledFleet(cloned, base.claimsLive(), base.directCrsLive(), base.podsLive(),
                base.bindingsTotal(), base.orphansTotal(), base.danglingBindingsTotal(),
                base.warmPoolReady(), base.warmPoolDesired(), base.danglingBindingSessions());
    }

    private ReconciledFleet loadOrRefreshBase() {
        var now = System.nanoTime();
        var cached = cachedBase;
        if (cached != null && now - cached.cachedAtNanos() < CACHE_TTL_NANOS) {
            return cached.fleet();
        }
        var fresh = computeBase();
        cachedBase = new CachedFleet(fresh, System.nanoTime());
        return fresh;
    }

    private ReconciledFleet computeBase() {
        var provider = sandboxManager != null ? sandboxManager.provider() : null;
        var bindings = bindingStore != null ? bindingStore.listAllBindings() : List.<SandboxBindingEntry>of();
        var bindingBySandbox = indexBindings(bindings);
        var localBySandbox = indexLocalEntries();

        var itemsById = new LinkedHashMap<String, AdminSandboxItemView>();
        int claimsCount = 0;
        int directCrsCount = 0;
        int podsCount = 0;
        int warmPoolReady = 0;
        int warmPoolDesired = 0;

        if (provider instanceof AgentSandboxProvider agentProvider) {
            var poolSummary = collectAgentSandboxes(agentProvider, bindingBySandbox, localBySandbox, itemsById);
            claimsCount = poolSummary.claims;
            directCrsCount = poolSummary.directCrs;
            warmPoolReady = poolSummary.warmPoolReady;
            warmPoolDesired = poolSummary.warmPoolDesired;
        } else if (provider instanceof KubernetesSandboxProvider k8sProvider) {
            podsCount = collectK8sPods(k8sProvider, bindingBySandbox, localBySandbox, itemsById);
        } else {
            collectLocalOnly(bindingBySandbox, localBySandbox, itemsById);
        }

        var danglingSessions = appendDanglingBindings(bindings, itemsById);
        var items = new ArrayList<>(itemsById.values());
        enrichWithLatestFailures(items);
        enrichWithLatestSnapshots(items);
        enrichWithTurnActivity(items);
        items.sort(Comparator.comparing(this::sortPriority)
                .thenComparing(this::sortTimestamp, Comparator.reverseOrder()));

        int orphans = (int) items.stream().filter(i -> "ORPHAN_CR".equals(i.reconciliationState)).count();
        return new ReconciledFleet(items, claimsCount, directCrsCount, podsCount, bindings.size(),
                orphans, danglingSessions.size(), warmPoolReady, warmPoolDesired, List.copyOf(danglingSessions));
    }

    private AgentCollectionResult collectAgentSandboxes(AgentSandboxProvider agentProvider,
                                                        Map<String, SandboxBindingEntry> bindingBySandbox,
                                                        Map<String, SandboxManager.SandboxEntry> localBySandbox,
                                                        Map<String, AdminSandboxItemView> itemsById) {
        var reader = agentProvider.fleetReader();
        var claims = reader.listClaims();
        var allCrs = reader.listAllSandboxCrs();
        var warmPools = reader.listWarmPools();
        var podsByName = indexAgentSandboxPods(agentProvider.kubernetesClient(), !claims.isEmpty() || !allCrs.isEmpty());

        var crByName = new HashMap<String, AgentSandboxClient.SandboxCR>();
        for (var cr : allCrs) {
            if (cr.getName() != null) crByName.put(cr.getName(), cr);
        }

        for (var claim : claims) {
            var id = claim.getName();
            if (id == null) continue;
            var crName = claim.status != null && claim.status.sandbox != null ? claim.status.sandbox.name : null;
            var backingCr = crName != null ? crByName.get(crName) : null;
            var pod = AdminSandboxItemBuilder.matchPodForCr(backingCr, crName, podsByName);
            var item = AdminSandboxItemBuilder.buildClaimItem(claim, backingCr, pod, bindingBySandbox.get(id), localBySandbox.get(id));
            itemsById.put(id, item);
        }

        int directCount = collectDirectAndWorkspaceCrs(allCrs, podsByName, bindingBySandbox, localBySandbox, itemsById);

        int ready = 0;
        int desired = 0;
        for (var wp : warmPools) {
            if (wp.status != null && wp.status.readyReplicas != null) ready += wp.status.readyReplicas;
            if (wp.spec != null && wp.spec.replicas != null) desired += wp.spec.replicas;
        }
        return new AgentCollectionResult(claims.size(), directCount, ready, desired);
    }

    private int collectDirectAndWorkspaceCrs(List<AgentSandboxClient.SandboxCR> allCrs,
                                             Map<String, KubernetesClient.PodInfo> podsByName,
                                             Map<String, SandboxBindingEntry> bindingBySandbox,
                                             Map<String, SandboxManager.SandboxEntry> localBySandbox,
                                             Map<String, AdminSandboxItemView> itemsById) {
        int directCount = 0;
        for (var cr : allCrs) {
            var id = cr.getName();
            if (id == null || itemsById.containsKey(id)) continue;
            var labels = cr.metadata != null ? cr.metadata.labels : null;
            var component = labels != null ? labels.get("core-ai/component") : null;
            if ("workspace".equals(component)) {
                var item = AdminSandboxItemBuilder.buildDirectCrItem(cr,
                        AdminSandboxItemBuilder.matchPodForCr(cr, id, podsByName), null, null);
                item.kind = "workspace";
                item.reconciliationState = "WORKSPACE";
                itemsById.put(id, item);
                directCount++;
            } else if ("sandbox".equals(component) && AgentSandboxFleetReader.isDirectSandboxCR(cr)) {
                var pod = AdminSandboxItemBuilder.matchPodForCr(cr, id, podsByName);
                itemsById.put(id, AdminSandboxItemBuilder.buildDirectCrItem(cr, pod,
                        bindingBySandbox.get(id), localBySandbox.get(id)));
                directCount++;
            }
        }
        return directCount;
    }

    private int collectK8sPods(KubernetesSandboxProvider k8sProvider,
                               Map<String, SandboxBindingEntry> bindingBySandbox,
                               Map<String, SandboxManager.SandboxEntry> localBySandbox,
                               Map<String, AdminSandboxItemView> itemsById) {
        var pods = listPodsSafe(k8sProvider.kubernetesClient(), "component=sandbox");
        for (var pod : pods) {
            var id = pod.getName();
            if (id == null) continue;
            var item = AdminSandboxItemBuilder.baseItem(id, "pod", bindingBySandbox.get(id), localBySandbox.get(id));
            item.createdAt = pod.metadata != null ? pod.metadata.creationTimestamp : null;
            AdminSandboxItemBuilder.fillLabels(item, pod.getLabels());
            AdminSandboxItemBuilder.finalizeReconciliationState(item, bindingBySandbox.get(id), localBySandbox.get(id));
            AdminSandboxItemBuilder.applyPodInfo(item, pod);
            item.status = AdminSandboxItemBuilder.derivePodStatus(pod, item.failureCode);
            itemsById.put(id, item);
        }
        return pods.size();
    }

    private void collectLocalOnly(Map<String, SandboxBindingEntry> bindingBySandbox,
                                  Map<String, SandboxManager.SandboxEntry> localBySandbox,
                                  Map<String, AdminSandboxItemView> itemsById) {
        for (var entry : localBySandbox.entrySet()) {
            var id = entry.getKey();
            var local = entry.getValue();
            var item = AdminSandboxItemBuilder.baseItem(id, "local", bindingBySandbox.get(id), local);
            item.status = local.sandbox.getStatus() != null ? local.sandbox.getStatus().name() : "UNKNOWN";
            item.podIp = local.sandbox.ip();
            item.createdAt = local.createdAt != null ? local.createdAt.toString() : null;
            itemsById.put(id, item);
        }
    }

    private List<String> appendDanglingBindings(List<SandboxBindingEntry> bindings, Map<String, AdminSandboxItemView> itemsById) {
        var liveIds = itemsById.keySet();
        var danglingSessions = new ArrayList<String>();
        var seenDangling = new HashMap<String, AdminSandboxItemView>();
        for (var binding : bindings) {
            if (binding.sandboxId() == null || liveIds.contains(binding.sandboxId())) continue;
            if (binding.sessionId() != null && !binding.sessionId().isBlank()) {
                danglingSessions.add(binding.sessionId());
            }
            if (seenDangling.containsKey(binding.sandboxId())) continue;
            var item = new AdminSandboxItemView();
            item.sandboxId = binding.sandboxId();
            item.kind = "unknown";
            item.status = "TERMINATED";
            item.reconciliationState = "DANGLING_BINDING";
            item.sessionId = binding.sessionId();
            item.bindingUpdatedAt = AdminSandboxViews.formatIso(binding.updatedAt());
            item.failureCode = SandboxFailureCode.POD_GONE;
            item.failureSummary = "Binding points to sandbox that no longer exists in cluster";
            item.restartCount = 0;
            item.trackedLocally = Boolean.FALSE;
            seenDangling.put(binding.sandboxId(), item);
        }
        itemsById.putAll(seenDangling);
        return danglingSessions;
    }

    private void enrichWithLatestFailures(List<AdminSandboxItemView> items) {
        if (eventStore == null || items.isEmpty()) return;
        var ids = items.stream().map(i -> i.sandboxId).filter(id -> id != null && !id.isBlank()).toList();
        var latestBySandbox = eventStore.latestFailureBySandboxIds(ids);
        for (var item : items) {
            var ev = latestBySandbox.get(item.sandboxId);
            if (ev == null) continue;
            if (item.userId == null) item.userId = ev.userId;
            if (item.failureCode == null) {
                item.failureCode = ev.failureCode;
                item.failureSummary = ev.summary;
                if (item.exitCode == null) item.exitCode = ev.exitCode;
                if (item.k8sReason == null) item.k8sReason = ev.k8sReason;
            }
        }
    }

    private void enrichWithLatestSnapshots(List<AdminSandboxItemView> items) {
        if (snapshotService == null || items.isEmpty()) return;
        var sessionIds = items.stream().map(i -> i.sessionId)
                .filter(s -> s != null && !s.isBlank()).distinct().toList();
        if (sessionIds.isEmpty()) return;
        var snapshots = snapshotService.latestAvailableBySessions(sessionIds);
        for (var item : items) {
            if (item.sessionId == null) continue;
            var snap = snapshots.get(item.sessionId);
            if (snap == null) continue;
            item.latestSnapshotAt = AdminSandboxViews.formatIso(snap.createdAt);
            item.latestSnapshotBytes = snap.sizeBytes;
            item.latestSnapshotFileCount = snap.fileCount;
        }
    }

    private void enrichWithTurnActivity(List<AdminSandboxItemView> items) {
        var check = sessionBusy;
        if (check == null) return;
        for (var item : items) {
            if (item.sessionId == null || item.sessionId.isBlank()) continue;
            try {
                item.turnActive = check.test(item.sessionId);
            } catch (RuntimeException e) {
                LOGGER.debug("turn activity lookup failed: sessionId={}, error={}", item.sessionId, e.getMessage());
            }
        }
    }

    private void probeLiveHealth(List<AdminSandboxItemView> items) {
        if (healthProbe == null) return;
        var targets = items.stream()
                .filter(i -> i.podIp != null && !i.podIp.isBlank() && "READY".equals(i.status))
                .limit(MAX_LIVE_HEALTH_PROBES)
                .toList();
        if (targets.isEmpty()) return;
        try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = targets.stream()
                    .map(item -> CompletableFuture.runAsync(() -> applyHealthProbe(item), exec))
                    .toList();
            CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0])).orTimeout(1500, TimeUnit.MILLISECONDS).join();
        } catch (Exception e) {
            LOGGER.debug("live sandbox health probe batch timed out or failed: {}", e.getMessage());
        }
    }

    private void applyHealthProbe(AdminSandboxItemView item) {
        var snap = healthProbe.probeFast(item.podIp, SandboxConstants.RUNTIME_PORT);
        if (snap == null) return;
        item.memoryUsageBytes = snap.memoryUsageBytes();
        if (snap.memoryLimitBytes() != null && snap.memoryLimitBytes() > 0) {
            item.memoryLimitBytes = snap.memoryLimitBytes();
        }
        item.oomKillCount = snap.oomKillCount();
        item.runningAsyncTasks = snap.runningAsyncTasks();
        if (item.failureCode == null && snap.oomKillCount() != null && snap.oomKillCount() > 0) {
            item.failureCode = SandboxFailureCode.SUBPROCESS_OOM_KILLED;
            item.failureSummary = "Linux cgroup recorded " + snap.oomKillCount() + " OOM kill(s) inside this sandbox";
        }
    }

    private Map<String, SandboxBindingEntry> indexBindings(List<SandboxBindingEntry> bindings) {
        var map = new HashMap<String, SandboxBindingEntry>();
        for (var b : bindings) {
            if (b.sandboxId() != null) map.putIfAbsent(b.sandboxId(), b);
        }
        return map;
    }

    private Map<String, SandboxManager.SandboxEntry> indexLocalEntries() {
        var map = new HashMap<String, SandboxManager.SandboxEntry>();
        if (sandboxManager == null) return map;
        for (var entry : sandboxManager.getActiveSandboxes()) {
            if (entry.sandbox != null && entry.sandbox.getId() != null) {
                map.put(entry.sandbox.getId(), entry);
            }
        }
        return map;
    }

    private Map<String, KubernetesClient.PodInfo> indexAgentSandboxPods(KubernetesClient k8s, boolean hasClusterResources) {
        var pods = listPodsSafe(k8s, AGENT_SANDBOX_POD_SELECTOR);
        if (hasClusterResources && pods.isEmpty()) {
            pods = listPodsSafe(k8s, "");
        }
        var map = new HashMap<String, KubernetesClient.PodInfo>();
        for (var pod : pods) {
            if (pod.getName() != null) map.put(pod.getName(), pod);
        }
        return map;
    }

    private List<KubernetesClient.PodInfo> listPodsSafe(KubernetesClient k8s, String selector) {
        if (k8s == null) return List.of();
        try {
            return k8s.listPods(selector);
        } catch (Exception e) {
            LOGGER.debug("failed to list pods for sandbox reconciliation: {}", e.getMessage());
            return List.of();
        }
    }

    private int sortPriority(AdminSandboxItemView item) {
        if ("DANGLING_BINDING".equals(item.reconciliationState)) return 3;
        if (item.failureCode != null || "ERROR".equals(item.status)
                || item.restartCount != null && item.restartCount > 0) return 0;
        if ("ORPHAN_CR".equals(item.reconciliationState)) return 1;
        return 2;
    }

    private String sortTimestamp(AdminSandboxItemView item) {
        if (item.createdAt != null && !item.createdAt.isBlank()) return item.createdAt;
        return item.bindingUpdatedAt != null ? item.bindingUpdatedAt : "";
    }

    private List<AdminSandboxItemView> copyItems(List<AdminSandboxItemView> source) {
        var list = new ArrayList<AdminSandboxItemView>(source.size());
        for (var s : source) {
            list.add(AdminSandboxViews.copyItem(s));
        }
        return list;
    }

    private record CachedFleet(ReconciledFleet fleet, long cachedAtNanos) {
    }

    private record AgentCollectionResult(int claims, int directCrs, int warmPoolReady, int warmPoolDesired) {
    }

    public record ReconciledFleet(
            List<AdminSandboxItemView> items,
            int claimsLive,
            int directCrsLive,
            int podsLive,
            int bindingsTotal,
            int orphansTotal,
            int danglingBindingsTotal,
            int warmPoolReady,
            int warmPoolDesired,
            List<String> danglingBindingSessions
    ) {
    }
}
