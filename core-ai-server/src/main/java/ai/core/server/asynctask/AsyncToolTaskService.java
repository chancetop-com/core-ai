package ai.core.server.asynctask;

import ai.core.persistence.PersistenceProvider;
import ai.core.sandbox.Sandbox;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.session.SessionRegistry;
import ai.core.server.tool.ToolRegistryService;
import ai.core.session.BackgroundTaskStore;
import ai.core.tool.AsyncTaskData;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallAsyncTask;
import ai.core.tool.ToolCallAsyncTaskManager;
import ai.core.tool.ToolCallResult;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The one place long-running tool calls live on the server. Every {@code pending} result any tool
 * returns (clip renders, assembly, enhancement, post-process, video generation, sandbox jobs) is stored by the
 * executor through {@link #manager()}, refreshed here on a fixed rate, and — when it turns terminal —
 * handed to the issuing session as a task notification, exactly like a background agent finishing.
 * Domain queues (render, assembly) keep their own dispatchers; this layer is about the tool call's
 * lifecycle, not about doing the work.
 * <p>
 * Delivery goes through the session command bus and is acknowledged, not fire-and-forget: a task whose
 * notification never reached its session stays on the books and is re-announced on later ticks. A
 * terminal task is never polled again, so a dropped notification here is a conversation that silently
 * stops forever.
 *
 * @author stephen
 */
public class AsyncToolTaskService {
    static final Duration TERMINAL_RETENTION = Duration.ofHours(72);
    static final int MAX_NOTIFY_ATTEMPTS = 10;
    static final Duration NOTIFY_RETRY_BASE_BACKOFF = Duration.ofSeconds(30);
    static final Duration NOTIFY_RETRY_MAX_BACKOFF = Duration.ofMinutes(10);
    static final long ACTIVE_JOB_RENEW_INTERVAL_MS = Duration.ofMinutes(5).toMillis();
    static final long JOB_TERM_GRACE_MS = 30_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncToolTaskService.class);

    @Inject
    PersistenceProvider persistence;
    @Inject
    ToolRegistryService toolRegistryService;
    @Inject
    SessionOwnershipRegistry ownershipRegistry;
    @Inject
    SandboxService sandboxService;

    private volatile SessionRegistry sessionRegistry;
    private volatile PgServerBackgroundTaskStore backgroundTaskStore;
    private volatile ToolCallAsyncTaskManager manager;
    private volatile TaskNotificationDispatcher dispatcher =
        (sessionId, taskId, toolName, status, xml) -> TaskNotificationDispatcher.Outcome.RETRY;
    private volatile Consumer<String> jobTerminalRollupFlusher;
    private volatile boolean autoResumeEnabled;
    /** M-2: O(1) in-memory index of open sandbox tasks: sessionId -> (taskId -> deadlineAtMs, 0 when unset). */
    private final Map<String, Map<String, Long>> openSandboxTasksBySession = new ConcurrentHashMap<>();
    private final Map<String, String> taskSessionIndex = new ConcurrentHashMap<>();
    private volatile boolean indexReconciled;

    public void setBackgroundTaskStore(PgServerBackgroundTaskStore store) {
        this.backgroundTaskStore = store;
    }

    public void setSessionRegistry(SessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
    }

    public void setJobTerminalRollupFlusher(Consumer<String> flusher) {
        this.jobTerminalRollupFlusher = flusher;
    }

    public void setAutoResumeEnabled(boolean enabled) {
        this.autoResumeEnabled = enabled;
        var current = manager;
        if (current != null) {
            current.autoResumeEnabled = enabled;
        }
    }

    public BackgroundTaskStore backgroundTaskStore() {
        return backgroundTaskStore;
    }

    public ToolCallAsyncTaskManager manager() {
        var current = manager;
        if (current == null) {
            synchronized (this) {
                if (manager == null) {
                    var created = new ServerAsyncTaskManager(persistence, toolRegistryService);
                    created.autoResumeEnabled = autoResumeEnabled;
                    created.addTerminalListener(this::onTaskTerminal);
                    created.addTaskStateListener(new ToolCallAsyncTaskManager.TaskStateListener() {
                        @Override
                        public void onSaved(AsyncTaskData data) {
                            updateOpenIndex(data);
                        }

                        @Override
                        public void onDeleted(String taskId) {
                            removeFromOpenIndex(taskId);
                        }
                    });
                    created.addBudgetExhaustedListener(this::onBudgetExhausted);
                    created.sandboxTaskPoller = (sessionId, sandboxTaskId) -> {
                        Sandbox sandbox = sandboxService == null ? null : sandboxService.getSandbox(sessionId);
                        return sandbox == null ? null : sandbox.pollTask(sandboxTaskId);
                    };
                    created.sandboxTaskCanceller = (sessionId, sandboxTaskId) -> {
                        Sandbox sandbox = sandboxService == null ? null : sandboxService.getSandbox(sessionId);
                        return sandbox == null ? null : sandbox.cancelTask(sandboxTaskId);
                    };
                    manager = created;
                }
                current = manager;
            }
        }
        return current;
    }

    /** Wired after the command bus exists (it loads later than this module). */
    public void setNotificationDispatcher(TaskNotificationDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    /**
     * One tick: reconcile the O(1) active-job index, refresh every open task through its tool
     * (reattaching existing sandboxes after pod restarts and renewing active job leases),
     * re-announce the finished ones whose session never took the notification, then drop the long-finished.
     */
    public void pollOpenTasks() {
        var current = manager();
        var tasks = current.listTasks();
        reconcileOpenIndex(tasks);
        var now = System.currentTimeMillis();
        for (var task : tasks) {
            if (ownedElsewhere(task.sessionId())) continue;   // the owning replica drives its own sessions
            try {
                if (task.open()) {
                    if (task.sandboxTask()) {
                        ensureSandboxAttachedForPoll(task);
                    }
                    var polled = current.pollTask(task.taskId());
                    if (polled != null && task.sandboxTask() && !polled.isTerminal()) {
                        renewActiveJobLeaseIfDue(current, task, now);
                    }
                } else if (task.notificationPending()) {
                    retryNotification(current, task);
                }
            } catch (Exception e) {
                LOGGER.warn("async task tick failed, taskId={}", task.taskId(), e);
            }
        }
        current.purgeTerminalOlderThan(TERMINAL_RETENTION);
        if (backgroundTaskStore != null) {
            try {
                backgroundTaskStore.purgeTerminalOlderThan(TERMINAL_RETENTION);
            } catch (RuntimeException e) {
                LOGGER.warn("failed to purge terminal server background tasks", e);
            }
        }
    }

    /**
     * M-2: O(1) memory read for whether this session has an open, non-expired sandbox job.
     * Strictly bounded by {@code deadlineAtMs + JOB_TERM_GRACE_MS} so expired zombies never block cleanup.
     */
    public boolean hasOpenSandboxTask(String sessionId) {
        if (sessionId == null) return false;
        if (!indexReconciled) {
            reconcileOpenIndex(manager().listTasks());
        }
        var openTasks = openSandboxTasksBySession.get(sessionId);
        if (openTasks == null || openTasks.isEmpty()) return false;
        long now = System.currentTimeMillis();
        for (var deadline : openTasks.values()) {
            if (deadline == null || deadline <= 0L || now < deadline + JOB_TERM_GRACE_MS) {
                return true;
            }
        }
        return false;
    }

    /** B-4: O(1) validation that {@code jobId} is a real active sandbox job belonging to {@code sessionId}. */
    public boolean isActiveSandboxJob(String sessionId, String jobId) {
        if (sessionId == null || jobId == null || jobId.isBlank()) return false;
        if (!indexReconciled) {
            reconcileOpenIndex(manager().listTasks());
        }
        var openTasks = openSandboxTasksBySession.get(sessionId);
        return openTasks != null && openTasks.containsKey(jobId);
    }

    /** Called by the command handler once the owning session has taken the notification. */
    public boolean claimNotificationDelivery(String taskId) {
        return manager().markNotificationDelivered(taskId);
    }

    /** Called by the command handler when the session refused it after the claim, so the sweep retries. */
    public void releaseNotificationDelivery(String taskId) {
        manager().reopenNotification(taskId);
    }

    private void ensureSandboxAttachedForPoll(ToolCallAsyncTaskManager.TaskSnapshot task) {
        if (sandboxService == null || task.sessionId() == null) return;
        if (sandboxService.getSandbox(task.sessionId()) != null) return;
        // B-2: mutually exclusive claim before reattaching an existing sandbox after server pod restart.
        if (ownershipRegistry != null && !ownershipRegistry.isOwner(task.sessionId())
                && !ownershipRegistry.claim(task.sessionId())) {
            return;
        }
        var identity = resolveSessionIdentity(task.sessionId());
        var reattached = sandboxService.reattachExistingOnly(task.sessionId(), identity.userId(), identity.agentId());
        if (reattached != null) {
            LOGGER.info("reattached existing sandbox for active job after takeover: sessionId={}, taskId={}, sandboxId={}",
                    task.sessionId(), task.taskId(), reattached.getId());
        }
    }

    private void renewActiveJobLeaseIfDue(ToolCallAsyncTaskManager current, ToolCallAsyncTaskManager.TaskSnapshot task, long now) {
        if (sandboxService == null || task.sessionId() == null) return;
        var deadline = task.deadlineAtMs();
        if (deadline != null) {
            long deadlineMs = deadline;
            if (deadlineMs > 0 && now >= deadlineMs + JOB_TERM_GRACE_MS) {
                return;
            }
        }
        var lastRenewed = task.lastRenewedAtMs();
        if (lastRenewed != null && now - lastRenewed < ACTIVE_JOB_RENEW_INTERVAL_MS) {
            return;
        }
        var identity = resolveSessionIdentity(task.sessionId());
        sandboxService.renewForActiveJob(task.sessionId(), identity.userId(), identity.agentId());
        if (ownershipRegistry != null) {
            ownershipRegistry.claimOrRenew(task.sessionId());
        }
        current.updateLastRenewedAt(task.taskId(), now);
    }

    private SessionIdentity resolveSessionIdentity(String sessionId) {
        var registry = sessionRegistry;
        if (registry == null) return new SessionIdentity(null, null);
        try {
            var session = registry.get(sessionId);
            if (session != null) {
                return new SessionIdentity(session.userId, session.agentId);
            }
        } catch (RuntimeException e) {
            LOGGER.debug("failed to look up session identity for active job, sessionId={}", sessionId, e);
        }
        return new SessionIdentity(null, null);
    }

    private void onBudgetExhausted(AsyncTaskData data) {
        if (sandboxService == null || data == null || data.sessionId == null) return;
        if (Boolean.TRUE.equals(data.checkpointExists)) {
            try {
                sandboxService.archiveCheckpoint(data.sessionId);
            } catch (RuntimeException e) {
                LOGGER.warn("failed to archive checkpoint on BUDGET_EXHAUSTED, sessionId={}, taskId={}",
                        data.sessionId, data.taskId, e);
            }
        }
    }

    private void onTaskTerminal(String sessionId, ToolCallAsyncTask task, ToolCallResult result) {
        var flusher = jobTerminalRollupFlusher;
        if (flusher != null && task != null && task.taskId() != null) {
            try {
                flusher.accept(task.taskId());
            } catch (RuntimeException e) {
                LOGGER.warn("failed to flush job hub rollup on terminal, taskId={}", task.taskId(), e);
            }
        }
        notifySession(sessionId, task, result);
    }

    private void updateOpenIndex(AsyncTaskData data) {
        if (data == null || data.taskId == null) return;
        boolean openSandbox = Boolean.TRUE.equals(data.sandboxTask)
                && (data.status == ToolCallResult.Status.PENDING || data.status == ToolCallResult.Status.WAITING_FOR_INPUT);
        if (openSandbox && data.sessionId != null) {
            taskSessionIndex.put(data.taskId, data.sessionId);
            openSandboxTasksBySession.computeIfAbsent(data.sessionId, k -> new ConcurrentHashMap<>())
                    .put(data.taskId, data.deadlineAtMs != null ? data.deadlineAtMs : 0L);
        } else {
            removeFromOpenIndex(data.taskId);
        }
    }

    private void removeFromOpenIndex(String taskId) {
        if (taskId == null) return;
        var sid = taskSessionIndex.remove(taskId);
        if (sid != null) {
            openSandboxTasksBySession.computeIfPresent(sid, (k, tasks) -> {
                tasks.remove(taskId);
                return tasks.isEmpty() ? null : tasks;
            });
        }
    }

    private void reconcileOpenIndex(List<ToolCallAsyncTaskManager.TaskSnapshot> tasks) {
        var rebuilt = new ConcurrentHashMap<String, Map<String, Long>>();
        var rebuiltTaskToSession = new ConcurrentHashMap<String, String>();
        for (var task : tasks) {
            if (task.open() && task.sandboxTask() && task.sessionId() != null) {
                rebuilt.computeIfAbsent(task.sessionId(), k -> new ConcurrentHashMap<>())
                        .put(task.taskId(), task.deadlineAtMs() != null ? task.deadlineAtMs() : 0L);
                rebuiltTaskToSession.put(task.taskId(), task.sessionId());
            }
        }
        openSandboxTasksBySession.clear();
        openSandboxTasksBySession.putAll(rebuilt);
        taskSessionIndex.clear();
        taskSessionIndex.putAll(rebuiltTaskToSession);
        indexReconciled = true;
    }

    private void retryNotification(ToolCallAsyncTaskManager current, ToolCallAsyncTaskManager.TaskSnapshot task) {
        if (task.notifyAttempts() >= MAX_NOTIFY_ATTEMPTS) {
            current.abandonNotification(task.taskId());
            return;
        }
        var last = task.lastNotifyAttemptAtMs();
        if (last != null && System.currentTimeMillis() - last < backoffMs(task.notifyAttempts())) return;
        current.retryNotification(task.taskId());
    }

    /** Doubling backoff so a session that is down for a while is not re-announced at the poll rate. */
    private long backoffMs(int attempts) {
        var scaled = NOTIFY_RETRY_BASE_BACKOFF.toMillis() << Math.min(attempts, 8);
        return Math.min(scaled, NOTIFY_RETRY_MAX_BACKOFF.toMillis());
    }

    /**
     * Every replica runs this job, so without an owner check they would all poll the same task and
     * announce it more than once. An unowned session is still fair game: whoever publishes the command
     * claims it, exactly like {@code CommandPublisher} does for a user message.
     */
    private boolean ownedElsewhere(String sessionId) {
        if (sessionId == null || ownershipRegistry == null) return false;
        var owner = ownershipRegistry.getOwner(sessionId);
        return owner != null && !owner.equals(ownershipRegistry.getHostname());
    }

    void notifySession(String sessionId, ToolCallAsyncTask task, ToolCallResult result) {
        if (sessionId == null) return;
        var stats = result.getStats();
        var jobState = AsyncTaskNotificationFormatter.stringStat(stats, "jobState");
        String status;
        if ("BUDGET_EXHAUSTED".equalsIgnoreCase(jobState)) {
            status = "budget_exhausted";
        } else if ("cancelled".equals(stats.get("taskStatus")) || "CANCELLED".equalsIgnoreCase(jobState)) {
            status = "cancelled";
        } else {
            status = result.isCompleted() ? "completed" : "failed";
        }
        var toolName = task.tool().getName();
        var outcome = dispatcher.dispatch(sessionId, task.taskId(), toolName, status, notificationXml(task, status, result));
        switch (outcome) {
            case DISPATCHED -> LOGGER.info("async task notification dispatched, taskId={}, tool={}, session={}, status={}",
                task.taskId(), toolName, sessionId, status);
            case ABANDONED -> manager().abandonNotification(task.taskId());
            case RETRY -> LOGGER.info("async task notification not accepted, will retry, taskId={}, session={}", task.taskId(), sessionId);
            default -> throw new IllegalStateException("unknown notification outcome: " + outcome);
        }
    }

    String notificationXml(ToolCallAsyncTask task, String status, ToolCallResult result) {
        return AsyncTaskNotificationFormatter.format(task, status, result, autoResumeEnabled);
    }

    private record SessionIdentity(String userId, String agentId) {
    }

    /** Falls back to the server tool catalogue, so a task survives even when no tool was registered by hand. */
    static final class ServerAsyncTaskManager extends ToolCallAsyncTaskManager {
        private final ToolRegistryService toolRegistryService;

        ServerAsyncTaskManager(PersistenceProvider persistence, ToolRegistryService toolRegistryService) {
            super(persistence);
            this.toolRegistryService = toolRegistryService;
        }

        @Override
        protected ToolCall resolveTool(String toolName) {
            var registered = super.resolveTool(toolName);
            return registered != null ? registered : toolRegistryService.findBuiltinTool(toolName);
        }
    }
}

