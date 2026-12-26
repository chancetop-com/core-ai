package ai.core.session;

import ai.core.agent.ExecutionContext;
import ai.core.media.MediaProvider;
import ai.core.session.lifecycle.TaskRunCoordinator;
import ai.core.session.lifecycle.TaskRunOutcome;
import ai.core.tool.tools.GenerateVideoTool;
import ai.core.tool.tools.GetVideoStatusTool;
import ai.core.tool.tools.VideoCompletionNotice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Follows the videos a session submitted until they are finished, saves them and reports their end as a task
 * notification. In a session without a {@link VideoCompletionNotice} the model waits for the video inside its
 * turn, so the watcher only steps in once that turn is over.
 *
 * @author stephen
 */
final class VideoTaskWatcher implements VideoCompletionNotice {
    private static final Logger LOGGER = LoggerFactory.getLogger(VideoTaskWatcher.class);
    private static final int MAX_CHECKS = 360;
    private static final int MAX_CONSECUTIVE_ERRORS = 12;
    private static final long CHECK_INTERVAL_MS = 5_000L;

    private final Supplier<ExecutionContext> context;
    private final TaskRunCoordinator taskRuns;
    private final BooleanSupplier turnActive;
    private final Reporter reporter;
    private final long checkIntervalMs;
    private final Set<String> watching = ConcurrentHashMap.newKeySet();
    private final Set<String> settled = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    VideoTaskWatcher(Supplier<ExecutionContext> context, TaskRunCoordinator taskRuns, BooleanSupplier turnActive, Reporter reporter) {
        this(context, taskRuns, turnActive, reporter, CHECK_INTERVAL_MS);
    }

    VideoTaskWatcher(Supplier<ExecutionContext> context, TaskRunCoordinator taskRuns, BooleanSupplier turnActive, Reporter reporter,
                     long checkIntervalMs) {
        this.context = context;
        this.taskRuns = taskRuns;
        this.turnActive = turnActive;
        this.reporter = reporter;
        this.checkIntervalMs = checkIntervalMs;
    }

    @Override
    public boolean follow(String videoId) {
        if (videoId == null || closed) return false;
        var executionContext = context.get();
        var provider = executionContext.getVideoMediaProvider();
        if (provider == null) return false;
        if (!watching.add(videoId)) return true;
        taskRuns.taskLaunched(videoId, 0L);
        Thread.ofVirtual().name("video-watch-" + videoId).start(() -> watch(videoId, executionContext, provider));
        return true;
    }

    @Override
    public boolean follows(String videoId) {
        return !closed && watching.contains(videoId);
    }

    /** Follows a video whose submission was seen in the session's events, whoever told the model what to do next. */
    void submitted(String videoId) {
        if (videoId != null && settled.contains(videoId) || follow(videoId)) return;
        taskRuns.markUntrackable(videoId == null || closed ? "video_status_unavailable" : "video_provider_not_configured");
    }

    /** The model read the end of the video itself, so nothing is left to report. */
    void settledByModel(String videoId, boolean completed) {
        if (videoId == null || !settled.add(videoId)) return;
        watching.remove(videoId);
        taskRuns.taskSettled(videoId, 0L, completed ? TaskRunOutcome.RETURNED : TaskRunOutcome.FAILED, false,
                completed ? "completed" : "video generation failed");
    }

    boolean hasOpenVideos() {
        return !closed && !watching.isEmpty();
    }

    void close() {
        closed = true;
    }

    private void watch(String videoId, ExecutionContext executionContext, MediaProvider provider) {
        int checks = 0;
        int errors = 0;
        while (follows(videoId)) {
            if (VideoCompletionNotice.isAvailable(executionContext) || !turnActive.getAsBoolean()) {
                try {
                    if (settleWhenFinished(videoId, executionContext, provider)) return;
                    errors = 0;
                } catch (RuntimeException e) {
                    errors++;
                    LOGGER.debug("video status check failed, videoId={}, errors={}", videoId, errors, e);
                }
                checks++;
                if (errors >= MAX_CONSECUTIVE_ERRORS) {
                    giveUp(videoId, executionContext, "video_status_unavailable", "its status could not be read");
                    return;
                }
                if (checks >= MAX_CHECKS) {
                    giveUp(videoId, executionContext, "video_watch_timeout", "it was still processing after 30 minutes");
                    return;
                }
            }
            try {
                Thread.sleep(checkIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private boolean settleWhenFinished(String videoId, ExecutionContext executionContext, MediaProvider provider) {
        var status = provider.getVideoStatus(videoId);
        if ("failed".equals(status.status())) {
            // the model may never look at this video again, and its next submission must not be refused because of it
            GenerateVideoTool.releasePendingTask(executionContext, videoId);
            finish(videoId, "failed", null, status.error() != null ? status.error() : "video generation failed");
            return true;
        }
        if (!"completed".equals(status.status())) return false;
        var result = GetVideoStatusTool.builder().waitMs(0).build().execute("{\"video_id\":\"" + videoId + "\"}", executionContext);
        if (result.isCompleted()) {
            finish(videoId, "completed", result.getResult(), null);
        } else {
            finish(videoId, "failed", null, result.getResult());
        }
        return true;
    }

    /**
     * The video itself may still be finished later, but nobody is looking any more: a model that was told to
     * wait for a notification has to hear that.
     */
    private void giveUp(String videoId, ExecutionContext executionContext, String reason, String detail) {
        if (!follows(videoId)) return;
        LOGGER.warn("stopped following a video, videoId={}, reason={}", videoId, reason);
        if (VideoCompletionNotice.isAvailable(executionContext)) {
            finish(videoId, "failed", null, "The session stopped following this video: " + detail
                    + ". It may still be finished. Call get_video_status with video_id " + videoId + " to check it.");
            return;
        }
        watching.remove(videoId);
        taskRuns.markNeedsAttention(reason);
    }

    private void finish(String videoId, String status, String result, String error) {
        if (closed || !settled.add(videoId)) return;
        watching.remove(videoId);
        LOGGER.info("video task settled, videoId={}, status={}, error={}", videoId, status, error);
        reporter.report(videoId, status, GenerateVideoTool.TOOL_NAME,
                TaskNotificationText.buildNotificationXml(videoId, status, null, result, error, 0L));
    }

    @FunctionalInterface
    interface Reporter {
        void report(String videoId, String status, String toolName, String notificationXml);
    }
}
