package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.media.MediaProvider;
import ai.core.media.domain.ImageGenerationRequest;
import ai.core.media.domain.ImageGenerationResponse;
import ai.core.media.domain.VideoGenerationRequest;
import ai.core.media.domain.VideoGenerationResponse;
import ai.core.media.domain.VideoStatusResponse;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class GetVideoStatusToolTest {
    private static final String ARGUMENTS = "{\"video_id\":\"video-1\"}";

    @Test
    void oneCallWaitsUntilTheVideoIsFinished() {
        var provider = new CountingProvider(4);
        var tool = GetVideoStatusTool.builder().waitMs(30_000).checkIntervalMs(5).build();

        var result = tool.execute(ARGUMENTS, context(provider));

        assertTrue(result.isCompleted(), result.getResult());
        assertEquals(4, provider.checks.get());
    }

    @Test
    void returnsAPendingResultWhenTheVideoOutlastsTheWait() {
        var provider = new CountingProvider(Integer.MAX_VALUE);
        var tool = GetVideoStatusTool.builder().waitMs(50).checkIntervalMs(10).build();

        var result = tool.execute(ARGUMENTS, context(provider));

        assertTrue(result.isPending());
        assertTrue(provider.checks.get() > 1, "the call itself must have waited");
        var text = result.toResultForLLM();
        assertTrue(text.contains("Call get_video_status again"), text);
        assertFalse(text.contains("async_task_output"), text);
        assertFalse(text.contains("5-10 seconds"), text);
    }

    @Test
    void aCallerThatPollsByItselfGetsEveryStatusAtOnce() {
        var provider = new CountingProvider(Integer.MAX_VALUE);
        var tool = GetVideoStatusTool.builder().waitMs(0).build();

        var result = tool.execute(ARGUMENTS, context(provider));

        assertTrue(result.isPending());
        assertEquals(1, provider.checks.get());
        assertTrue(result.getResult().contains("Poll again in 5-10 seconds"), result.getResult());
    }

    @Test
    void aVideoTheSessionFollowsIsReportedAtOnceAndNotToBeCheckedAgain() {
        var provider = new CountingProvider(Integer.MAX_VALUE);
        var context = context(provider);
        context.getCustomVariables().put(VideoCompletionNotice.CONTEXT_KEY, new FollowingNotice());
        var tool = GetVideoStatusTool.builder().waitMs(30_000).checkIntervalMs(5).build();

        var result = tool.execute(ARGUMENTS, context);

        assertTrue(result.isPending());
        assertEquals(1, provider.checks.get());
        assertTrue(result.getResult().contains("do not check again"), result.getResult());
    }

    @Test
    void anInterruptedWaitEndsTheCall() throws InterruptedException {
        var provider = new CountingProvider(Integer.MAX_VALUE);
        var tool = GetVideoStatusTool.builder().waitMs(60_000).checkIntervalMs(60_000).build();
        var failed = new AtomicInteger();
        var thread = Thread.ofVirtual().start(() -> {
            if (tool.execute(ARGUMENTS, context(provider)).isFailed()) failed.incrementAndGet();
        });

        thread.interrupt();
        thread.join(5_000);

        assertFalse(thread.isAlive(), "a new user message must not wait for the video");
        assertEquals(1, failed.get());
    }

    private ExecutionContext context(MediaProvider provider) {
        var context = ExecutionContext.builder()
                .customVariable(GetVideoStatusTool.VIDEO_OUTPUT_SINK_CONTEXT_KEY,
                        (GetVideoStatusTool.VideoOutputSink) (fileName, contentType, bytes) -> "/videos/" + fileName)
                .build();
        context.setVideoMediaProvider(provider);
        return context;
    }

    private static final class FollowingNotice implements VideoCompletionNotice {
        @Override
        public boolean follow(String videoId) {
            return true;
        }

        @Override
        public boolean follows(String videoId) {
            return true;
        }
    }

    private static final class CountingProvider implements MediaProvider {
        private final int finishedAtCheck;
        private final AtomicInteger checks = new AtomicInteger();

        private CountingProvider(int finishedAtCheck) {
            this.finishedAtCheck = finishedAtCheck;
        }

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
            var status = checks.incrementAndGet() >= finishedAtCheck ? "completed" : "processing";
            return new VideoStatusResponse(videoId, status, null, null, null);
        }

        @Override
        public byte[] downloadVideo(String videoId) {
            return new byte[]{1};
        }
    }
}
