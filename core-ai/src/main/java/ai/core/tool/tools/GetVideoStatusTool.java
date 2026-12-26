package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.media.MediaProvider;
import ai.core.media.domain.VideoStatusResponse;
import ai.core.media.reference.ManagedReferenceProvider;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import core.framework.util.Strings;
import core.framework.web.exception.BadRequestException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Checks a submitted video generation task and saves the finished video.
 * <p>
 * While the video is still processing the call itself waits for it, up to {@link #DEFAULT_WAIT_MS}, so a model
 * without a completion notice needs a handful of calls instead of one every few seconds. A video the session
 * already follows (see {@link VideoCompletionNotice}) is reported at once, and so is every check of a tool
 * built with {@code waitMs(0)} for callers that poll on their own.
 *
 * @author stephen
 */
public final class GetVideoStatusTool extends ToolCall {
    public static final String TOOL_NAME = "get_video_status";
    public static final String VIDEO_OUTPUT_SINK_CONTEXT_KEY = "__video_output_sink";
    static final long DEFAULT_WAIT_MS = 2 * 60 * 1000L;
    private static final long CHECK_INTERVAL_MS = 5_000L;
    // a completed status is followed by the MP4 download in the same call; the default 5 min tool
    // timeout would cut that download off on a slow link
    private static final long DOWNLOAD_TIMEOUT_MS = 10 * 60 * 1000L;

    private static final String WAITING_DESC = """
            Check a previously submitted video generation task. When the video is finished, this
            saves it and returns where it is.

            - If generate_video said you will be notified automatically, do not call this to wait
              for the video. Call it only when the user asks about the progress.
            - Otherwise call it with the video_id. It waits up to 2 minutes for the video by itself,
              so never sleep before or between calls. If it still reports processing, call it again
              with the SAME video_id until the status is "completed" or "failed".

            While a task is still processing, do NOT submit a new generate_video request — it will
            be rejected until this task reaches a terminal status.

            Parameters:
            - video_id (required): The video task ID returned by generate_video
            """;

    private static final String IMMEDIATE_DESC = """
            Check the status of a previously submitted video generation task.
            Returns the current status and progress. If the video is still processing,
            poll again after a short wait (5-10 seconds). If completed, the result
            includes the video ID for reference.

            IMPORTANT: Keep polling with the SAME video_id until the status is
            "completed" or "failed". While a task is still processing, do NOT submit
            a new generate_video request — it will be rejected until this task reaches
            a terminal status.

            Parameters:
            - video_id (required): The video task ID returned by generate_video
            """;

    public static Builder builder() {
        return new Builder();
    }

    private static boolean finished(VideoStatusResponse status) {
        return "completed".equals(status.status()) || "failed".equals(status.status());
    }

    private final long waitMs;
    private final long checkIntervalMs;

    private GetVideoStatusTool(long waitMs, long checkIntervalMs) {
        this.waitMs = waitMs;
        this.checkIntervalMs = checkIntervalMs;
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return ToolCallResult.failed("get_video_status requires execution context");
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        var startTime = System.currentTimeMillis();
        var provider = context.getVideoMediaProvider();
        if (provider == null) return ToolCallResult.failed("no media provider configured");
        String videoId = null;
        try {
            var args = parseArguments(arguments);
            videoId = getStringValue(args, "video_id");
            if (Strings.isBlank(videoId)) return ToolCallResult.failed("video_id is required");

            var followed = VideoCompletionNotice.isFollowed(context, videoId);
            var status = awaitStatus(provider, videoId, followed ? 0 : waitMs, context);

            var result = switch (status.status()) {
                case "completed" -> completed(provider, videoId, context);
                case "failed" -> {
                    GenerateVideoTool.releasePendingTask(context, videoId);
                    yield ToolCallResult.failed("Video generation failed: " + (status.error() != null ? status.error() : "unknown error"))
                            .withTaskId(videoId);
                }
                // "processing", "queued", or any other non-terminal status
                default -> stillProcessing(videoId, status, followed);
            };
            return result.withDuration(System.currentTimeMillis() - startTime)
                    .withStats("video_id", videoId)
                    .withStats("status", status.status());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ToolCallResult.failed("waiting for the video was interrupted, it is still being generated; video_id: " + videoId)
                    .withStats("video_id", videoId);
        } catch (RuntimeException e) {
            var message = "Video status check failed: " + e.getMessage()
                    + GenerateImageTool.httpHint(e.getMessage(), provider instanceof ManagedReferenceProvider);
            if (videoId != null) message += "\nvideo_id: " + videoId + " — call get_video_status again to retry the download.";
            var failed = ToolCallResult.failed(message, e).withDuration(System.currentTimeMillis() - startTime);
            return videoId != null ? failed.withStats("video_id", videoId) : failed;
        }
    }

    private ToolCallResult completed(MediaProvider provider, String videoId, ExecutionContext context) {
        GenerateVideoTool.releasePendingTask(context, videoId);
        var output = saveVideo(context, provider.downloadVideo(videoId), videoId);
        return ToolCallResult.completed("Video generation completed.\nvideo_id: " + videoId + "\n\n[Download/play video](" + output + ")")
                .withTaskId(videoId)
                .withStats("video_path", output);
    }

    private ToolCallResult stillProcessing(String videoId, VideoStatusResponse status, boolean followed) {
        var progress = status.progress() != null ? status.progress() + "%" : "unknown";
        return ToolCallResult.pending(videoId, "Video is still processing. Progress: " + progress + ". " + nextStep(followed))
                .withOwnFollowUp()
                .withStats("progress", status.progress());
    }

    private String nextStep(boolean followed) {
        if (followed) {
            return "You will be notified automatically when it finishes, so do not check again: tell the user it is still being generated and end your turn.";
        }
        if (waitMs == 0) return "Poll again in 5-10 seconds.";
        return "Call get_video_status again with the same video_id to keep waiting; it waits by itself, so do not sleep.";
    }

    private VideoStatusResponse awaitStatus(MediaProvider provider, String videoId, long maxWaitMs, ExecutionContext context)
            throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMs);
        while (true) {
            var status = provider.getVideoStatus(videoId);
            var remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remainingMs <= 0 || finished(status) || context.isCancelled()) return status;
            Thread.sleep(Math.min(checkIntervalMs, remainingMs));
        }
    }

    private String saveVideo(ExecutionContext context, byte[] data, String videoId) {
        var fileName = "video-" + videoId + ".mp4";
        var outputSink = context.getCustomVariables().get(VIDEO_OUTPUT_SINK_CONTEXT_KEY);
        if (outputSink instanceof VideoOutputSink sink) return sink.save(fileName, "video/mp4", data);

        var workspace = context.getCustomVariables().get("workspace");
        if (!(workspace instanceof String workspacePath) || workspacePath.isBlank()) {
            throw new BadRequestException("workspace or video output sink is required to save the generated video");
        }
        var outputDirectory = Path.of(workspacePath).resolve(".core-ai").resolve("media").resolve("videos");
        var outputPath = outputDirectory.resolve(fileName);
        try {
            Files.createDirectories(outputDirectory);
            Files.write(outputPath, data);
            return outputPath.toString();
        } catch (IOException e) {
            throw new RuntimeException("failed to save generated video: " + outputPath, e);
        }
    }

    public interface VideoOutputSink {
        String save(String fileName, String contentType, byte[] bytes);
    }

    public static class Builder extends ToolCall.Builder<Builder, GetVideoStatusTool> {
        private long waitMs = DEFAULT_WAIT_MS;
        private long checkIntervalMs = CHECK_INTERVAL_MS;

        /** How long one call waits for an unfinished video; 0 for a caller that polls on its own. */
        public Builder waitMs(long waitMs) {
            this.waitMs = waitMs;
            return this;
        }

        Builder checkIntervalMs(long checkIntervalMs) {
            this.checkIntervalMs = checkIntervalMs;
            return this;
        }

        @Override
        protected Builder self() {
            return this;
        }

        public GetVideoStatusTool build() {
            this.name(TOOL_NAME);
            this.description(waitMs == 0 ? IMMEDIATE_DESC : WAITING_DESC);
            this.timeoutMs(DOWNLOAD_TIMEOUT_MS + waitMs);
            this.parameters(ToolCallParameters.of(
                    ToolCallParameters.ParamSpec.of(String.class, "video_id", "The video task ID returned by generate_video").required()
            ));
            var tool = new GetVideoStatusTool(waitMs, checkIntervalMs);
            build(tool);
            return tool;
        }
    }
}
