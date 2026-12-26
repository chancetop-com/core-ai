package ai.core.session;

import ai.core.agent.ExecutionContext;
import ai.core.media.MediaProvider;
import ai.core.media.domain.ImageGenerationRequest;
import ai.core.media.domain.ImageGenerationResponse;
import ai.core.media.domain.VideoGenerationRequest;
import ai.core.media.domain.VideoGenerationResponse;
import ai.core.media.domain.VideoStatusResponse;
import ai.core.session.lifecycle.TaskRunCoordinator;
import ai.core.session.lifecycle.TaskRunState;
import ai.core.tool.tools.VideoCompletionNotice;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
@Timeout(30)
class VideoTaskWatcherTest {
    private static final String PENDING_VIDEO = "__pending_video_task_id";

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        var deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for " + what);
            Thread.sleep(5);
        }
    }

    private final AtomicBoolean turnActive = new AtomicBoolean();
    private final ScriptedVideoProvider provider = new ScriptedVideoProvider();
    private final List<Report> reports = new CopyOnWriteArrayList<>();
    private final ExecutionContext context = ExecutionContext.builder().build();
    private final TaskRunCoordinator taskRuns = new TaskRunCoordinator("s-1", "inc-1");
    private final VideoTaskWatcher watcher = new VideoTaskWatcher(() -> context, taskRuns, turnActive::get,
            (videoId, status, toolName, xml) -> reports.add(new Report(status, xml)), 1);

    @BeforeEach
    void setUp() {
        context.setVideoMediaProvider(provider);
    }

    @AfterEach
    void close() {
        watcher.close();
    }

    @Test
    void aFailedVideoIsReportedAndNoLongerBlocksTheNextOne() throws InterruptedException {
        reportInLaterTurns();
        context.getCustomVariables().put(PENDING_VIDEO, "video-1");
        provider.status = "failed";
        turnActive.set(true);

        assertTrue(watcher.follow("video-1"));

        await(() -> !reports.isEmpty(), "the failure report");
        assertEquals("failed", reports.getFirst().status());
        assertTrue(reports.getFirst().xml().contains("upstream exploded"), reports.getFirst().xml());
        assertFalse(context.hasCustomVariable(PENDING_VIDEO), "the next generate_video must be accepted");
        assertFalse(watcher.hasOpenVideos());
    }

    @Test
    void leavesTheVideoToTheRunningTurnOfASessionWithoutNotice() throws InterruptedException {
        provider.status = "failed";
        turnActive.set(true);

        watcher.submitted("video-1");
        Thread.sleep(100);
        assertEquals(0, provider.checks.get(), "the model waits for the video itself");
        assertTrue(watcher.hasOpenVideos());

        turnActive.set(false);
        await(() -> !reports.isEmpty(), "the report once the turn is over");
    }

    @Test
    void aVideoTheModelReadItselfIsNotReportedAgain() throws InterruptedException {
        turnActive.set(true);
        watcher.submitted("video-1");
        watcher.settledByModel("video-1", true);
        provider.status = "failed";
        turnActive.set(false);

        assertFalse(watcher.hasOpenVideos());
        Thread.sleep(100);
        assertTrue(reports.isEmpty());
        assertEquals(0, provider.checks.get());
    }

    @Test
    void aModelToldToWaitForANotificationHearsWhenNobodyLooksAnyMore() throws InterruptedException {
        reportInLaterTurns();
        provider.broken = true;

        watcher.follow("video-1");

        await(() -> !reports.isEmpty(), "the report that the video is no longer followed");
        assertEquals("failed", reports.getFirst().status());
        assertTrue(reports.getFirst().xml().contains("Call get_video_status with video_id video-1"), reports.getFirst().xml());
        assertFalse(watcher.hasOpenVideos());
    }

    @Test
    void givingUpWithoutNoticeMarksTheRun() throws InterruptedException {
        taskRuns.openRoot("request-1", "turn-1");
        provider.broken = true;

        watcher.submitted("video-1");

        await(() -> !watcher.hasOpenVideos(), "the watcher to stop");
        await(() -> taskRuns.activeSnapshot().state() == TaskRunState.NEEDS_ATTENTION, "the run to ask for attention");
        assertTrue(reports.isEmpty());
    }

    private void reportInLaterTurns() {
        context.getCustomVariables().put(VideoCompletionNotice.CONTEXT_KEY, watcher);
    }

    private record Report(String status, String xml) {
    }

    private static final class ScriptedVideoProvider implements MediaProvider {
        private final AtomicInteger checks = new AtomicInteger();
        private volatile String status = "processing";
        private volatile boolean broken;

        @Override
        public ImageGenerationResponse generateImage(ImageGenerationRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public VideoGenerationResponse generateVideo(VideoGenerationRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public VideoStatusResponse getVideoStatus(String videoId) {
            checks.incrementAndGet();
            if (broken) throw new IllegalStateException("gateway unreachable");
            return new VideoStatusResponse(videoId, status, null, "upstream exploded", null);
        }

        @Override
        public byte[] downloadVideo(String videoId) {
            return new byte[]{1};
        }
    }
}
