package ai.core.tool;

import ai.core.persistence.PersistenceProvider;
import core.framework.json.JSON;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Server-side D2 / B-3 guardrail for paused {@code BUDGET_EXHAUSTED} sandbox jobs:
 * prevents automatic resumption during a notification turn, enforces confirmation TTL expiry,
 * disambiguates multiple paused jobs, and performs atomic CAS consumption on {@code resumedByJobId}.
 *
 * @author stephen
 */
final class ResumeConfirmationGuard {
    private static final String TASK_PREFIX = "async_task:";

    private final PersistenceProvider persistence;
    private final Function<String, Object> lockProvider;
    private final Function<String, Optional<AsyncTaskData>> loader;
    private final Consumer<AsyncTaskData> saver;

    ResumeConfirmationGuard(PersistenceProvider persistence,
                            Function<String, Object> lockProvider,
                            Function<String, Optional<AsyncTaskData>> loader,
                            Consumer<AsyncTaskData> saver) {
        this.persistence = persistence;
        this.lockProvider = lockProvider;
        this.loader = loader;
        this.saver = saver;
    }

    void onUserMessage(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return;
        var now = System.currentTimeMillis();
        for (var data : sessionTasks(sessionId)) {
            if (!ToolCallAsyncTaskManager.RESUME_STATE_PENDING.equals(data.resumeConfirmationState)) continue;
            confirmOrExpire(data.taskId, now);
        }
    }

    Optional<String> checkSubmission(String sessionId, boolean isTaskNotificationTurn,
                                     String requestedResumeFrom, String commandOrScript,
                                     boolean autoResumeEnabled) {
        if (autoResumeEnabled || sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        var now = System.currentTimeMillis();
        var scan = scanSession(sessionId, requestedResumeFrom, now);

        if (isTaskNotificationTurn && !scan.pendingIds.isEmpty()) {
            return Optional.of("RESUME_CONFIRMATION_REQUIRED: sandbox job(s) " + scan.pendingIds
                    + " reached their budget limit and require explicit user confirmation before resuming. "
                    + "Report current progress, checkpoint path, and estimated remaining work to the user and finish this turn.");
        }
        if (requestedResumeFrom != null && !requestedResumeFrom.isBlank()) {
            return validateExplicitTarget(requestedResumeFrom, scan.requestedTask, now);
        }
        var expiredMatch = matchExpiredCheckpointRef(scan.expiredTasks, commandOrScript);
        if (expiredMatch.isPresent()) {
            return expiredMatch;
        }
        if (scan.confirmedTasks.size() > 1 && findConfirmedByRef(scan.confirmedTasks, commandOrScript) == null) {
            var ids = scan.confirmedTasks.stream().map(t -> t.taskId).toList();
            return Optional.of("RESUME_TARGET_AMBIGUOUS: multiple paused jobs await resume in this session: " + ids
                    + ". Reference the specific checkpoint path or specify resume_from=<job_id> to disambiguate.");
        }
        return Optional.empty();
    }

    boolean consume(String sessionId, String prevJobId, String newJobId) {
        if (prevJobId == null || newJobId == null || prevJobId.isBlank() || newJobId.isBlank()) return false;
        synchronized (lockProvider.apply(prevJobId)) {
            var data = loader.apply(prevJobId).orElse(null);
            if (data == null) return false;
            if (sessionId != null && !sessionId.equals(data.sessionId)) return false;
            if (data.resumedByJobId != null || ToolCallAsyncTaskManager.RESUME_STATE_CONSUMED.equals(data.resumeConfirmationState)) {
                return false;
            }
            if (isExpired(data, System.currentTimeMillis())) {
                data.resumeConfirmationState = ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED;
                saver.accept(data);
                return false;
            }
            if (!ToolCallAsyncTaskManager.RESUME_STATE_CONFIRMED.equals(data.resumeConfirmationState)) {
                return false;
            }
            data.resumedByJobId = newJobId;
            data.resumeConfirmationState = ToolCallAsyncTaskManager.RESUME_STATE_CONSUMED;
            saver.accept(data);
            return true;
        }
    }

    Optional<String> findConfirmedTarget(String sessionId, String requestedResumeFrom, String commandOrScript) {
        if (sessionId == null || sessionId.isBlank()) return Optional.empty();
        if (requestedResumeFrom != null && !requestedResumeFrom.isBlank()) return Optional.of(requestedResumeFrom);
        var now = System.currentTimeMillis();
        var confirmed = new ArrayList<AsyncTaskData>();
        for (var data : sessionTasks(sessionId)) {
            if (ToolCallAsyncTaskManager.RESUME_STATE_CONFIRMED.equals(data.resumeConfirmationState) && !isExpired(data, now)) {
                confirmed.add(data);
            }
        }
        if (confirmed.size() == 1) return Optional.of(confirmed.getFirst().taskId);
        var matched = findConfirmedByRef(confirmed, commandOrScript);
        return matched != null ? Optional.of(matched.taskId) : Optional.empty();
    }

    private Optional<String> validateExplicitTarget(String requestedResumeFrom, AsyncTaskData target, long now) {
        if (target == null) {
            return Optional.of("RESUME_TARGET_NOT_FOUND: paused job " + requestedResumeFrom + " was not found in this session.");
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_CONSUMED.equals(target.resumeConfirmationState) || target.resumedByJobId != null) {
            return Optional.of("RESUME_ALREADY_CONSUMED: job " + requestedResumeFrom
                    + " was already resumed by " + target.resumedByJobId + ".");
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED.equals(target.resumeConfirmationState) || isExpired(target, now)) {
            markExpired(target.taskId);
            return Optional.of("RESUME_CHECKPOINT_EXPIRED: confirmation window for job " + requestedResumeFrom
                    + " has expired. Verify whether the checkpoint file still exists or start a fresh run.");
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_PENDING.equals(target.resumeConfirmationState)) {
            return Optional.of("RESUME_CONFIRMATION_REQUIRED: job " + requestedResumeFrom
                    + " still awaits user confirmation before resuming.");
        }
        return Optional.empty();
    }

    private Optional<String> matchExpiredCheckpointRef(List<AsyncTaskData> expiredTasks, String commandOrScript) {
        if (commandOrScript == null || commandOrScript.isBlank()) return Optional.empty();
        for (var expired : expiredTasks) {
            if (expired.checkpointPath != null && commandOrScript.contains(expired.checkpointPath)) {
                return Optional.of("RESUME_CHECKPOINT_EXPIRED: confirmation window for job " + expired.taskId
                        + " (" + expired.checkpointPath + ") has expired. Ask the user to confirm a fresh run.");
            }
        }
        return Optional.empty();
    }

    private ScanResult scanSession(String sessionId, String requestedResumeFrom, long now) {
        var pendingIds = new ArrayList<String>();
        var confirmed = new ArrayList<AsyncTaskData>();
        var expired = new ArrayList<AsyncTaskData>();
        AsyncTaskData requestedTask = requestedResumeFrom == null || requestedResumeFrom.isBlank()
                ? null
                : loader.apply(requestedResumeFrom).filter(d -> sessionId.equals(d.sessionId)).orElse(null);

        for (var data : sessionTasks(sessionId)) {
            classifyTask(data, now, pendingIds, confirmed, expired);
        }
        return new ScanResult(pendingIds, confirmed, expired, requestedTask);
    }

    private void classifyTask(AsyncTaskData data, long now, List<String> pendingIds,
                              List<AsyncTaskData> confirmed, List<AsyncTaskData> expired) {
        if (data.resumeConfirmationState == null
                && !ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED.equals(data.jobState)) {
            return;
        }
        var state = data.resumeConfirmationState;
        if (ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED.equals(state)) {
            expired.add(data);
            return;
        }
        if (isExpired(data, now)) {
            markExpired(data.taskId);
            expired.add(data);
            return;
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_PENDING.equals(state)) {
            pendingIds.add(data.taskId);
        } else if (ToolCallAsyncTaskManager.RESUME_STATE_CONFIRMED.equals(state)) {
            confirmed.add(data);
        }
    }

    private List<AsyncTaskData> sessionTasks(String sessionId) {
        var result = new ArrayList<AsyncTaskData>();
        for (var json : persistence.loadAll(TASK_PREFIX).values()) {
            if (json == null || json.isBlank()) continue;
            var data = JSON.fromJSON(AsyncTaskData.class, json);
            if (sessionId.equals(data.sessionId)) result.add(data);
        }
        return result;
    }

    private void confirmOrExpire(String taskId, long now) {
        synchronized (lockProvider.apply(taskId)) {
            var fresh = loader.apply(taskId).orElse(null);
            if (fresh == null || !ToolCallAsyncTaskManager.RESUME_STATE_PENDING.equals(fresh.resumeConfirmationState)) return;
            fresh.resumeConfirmationState = isExpired(fresh, now)
                    ? ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED
                    : ToolCallAsyncTaskManager.RESUME_STATE_CONFIRMED;
            saver.accept(fresh);
        }
    }

    private void markExpired(String taskId) {
        synchronized (lockProvider.apply(taskId)) {
            var fresh = loader.apply(taskId).orElse(null);
            if (fresh == null || ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED.equals(fresh.resumeConfirmationState)) return;
            fresh.resumeConfirmationState = ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED;
            saver.accept(fresh);
        }
    }

    private AsyncTaskData findConfirmedByRef(List<AsyncTaskData> confirmed, String commandOrScript) {
        if (commandOrScript == null || commandOrScript.isBlank()) return null;
        AsyncTaskData matched = null;
        for (var item : confirmed) {
            boolean matches = item.taskId != null && commandOrScript.contains(item.taskId)
                    || item.checkpointPath != null && commandOrScript.contains(item.checkpointPath);
            if (!matches) continue;
            if (matched != null) return null;
            matched = item;
        }
        return matched;
    }

    private boolean isExpired(AsyncTaskData data, long now) {
        return data.confirmationExpiresAtMs != null && now > data.confirmationExpiresAtMs;
    }

    private record ScanResult(List<String> pendingIds, List<AsyncTaskData> confirmedTasks,
                              List<AsyncTaskData> expiredTasks, AsyncTaskData requestedTask) {
    }
}
