package ai.core.session;

import ai.core.agent.Agent;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.CustomEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.domain.AssistantMessage;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.media.MediaProvider;
import ai.core.media.domain.ImageGenerationRequest;
import ai.core.media.domain.ImageGenerationResponse;
import ai.core.media.domain.VideoGenerationRequest;
import ai.core.media.domain.VideoGenerationResponse;
import ai.core.media.domain.VideoStatusResponse;
import ai.core.tool.tools.GenerateVideoTool;
import ai.core.tool.tools.GetVideoStatusTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The model submits a video and ends its turn; the finished video starts a turn of its own, without a single
 * status call from the model.
 *
 * @author stephen
 */
@Timeout(60)
class VideoInLaterTurnTest {
    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        var deadline = System.nanoTime() + 20_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting for " + what);
            Thread.sleep(10);
        }
    }

    @Test
    void theFinishedVideoStartsATurnOfItsOwn() throws InterruptedException {
        var videos = new GatedVideoProvider();
        var llm = new MockLLMProvider();
        llm.addResponse(callsGenerateVideo());
        llm.addResponse(says("being generated"));
        llm.addResponse(says("here is your video"));
        var agent = Agent.builder().llmProvider(llm)
                .toolCalls(List.of(GenerateVideoTool.builder(videos).build(), GetVideoStatusTool.builder().build())).build();
        var context = agent.getExecutionContext();
        context.setVideoMediaProvider(videos);
        var session = new InProcessAgentSession("s-video", agent, true, new InMemoryToolPermissionStore());
        session.reportVideosInLaterTurns();
        context.getCustomVariables().put(GetVideoStatusTool.VIDEO_OUTPUT_SINK_CONTEXT_KEY, publishingSink(context.getCustomVariable(
                CustomEventEmitter.CONTEXT_KEY, CustomEventEmitter.class)));
        var listener = new Listener();
        session.onEvent(listener);
        try {
            session.sendMessage("make a video");

            await(() -> listener.turns.size() == 1 && !session.isTurnRunning(), "the first turn to end");
            assertEquals("being generated", listener.turns.getFirst().output);
            assertTrue(session.hasPendingWork(), "an idle cleanup must not close a session whose video is still generated");

            videos.finished.countDown();

            await(() -> listener.turns.size() == 2, "the turn that reports the video");
            assertEquals("here is your video", listener.turns.getLast().output);
            await(() -> !session.hasPendingWork(), "the session to become idle");
            assertEquals(List.of("generate_video"), listener.tools);
            assertEquals(List.of("artifact"), listener.customEvents, "the video saved between the turns must still reach the panel");
        } finally {
            session.close();
        }
    }

    private GetVideoStatusTool.VideoOutputSink publishingSink(CustomEventEmitter emitter) {
        return (fileName, contentType, bytes) -> {
            emitter.emitOrDefer("artifact", "{}", null, null);
            return "/videos/" + fileName;
        };
    }

    private CompletionResponse callsGenerateVideo() {
        var message = new AssistantMessage();
        message.content = "";
        message.toolCalls = List.of(FunctionCall.of("call-1", "function", "generate_video", "{\"prompt\":\"a fox\"}"));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message.toMessage())), new Usage(1, 1, 2));
    }

    private CompletionResponse says(String text) {
        var message = new AssistantMessage();
        message.content = text;
        return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, message.toMessage())), new Usage(1, 1, 2));
    }

    private static final class Listener implements AgentEventListener {
        private final List<TurnCompleteEvent> turns = new CopyOnWriteArrayList<>();
        private final List<String> tools = new CopyOnWriteArrayList<>();
        private final List<String> customEvents = new CopyOnWriteArrayList<>();

        @Override
        public void onTurnComplete(TurnCompleteEvent event) {
            turns.add(event);
        }

        @Override
        public void onToolStart(ToolStartEvent event) {
            tools.add(event.toolName);
        }

        @Override
        public void onCustomEvent(CustomEvent event) {
            customEvents.add(event.name);
        }
    }

    private static final class GatedVideoProvider implements MediaProvider {
        private final CountDownLatch finished = new CountDownLatch(1);

        @Override
        public ImageGenerationResponse generateImage(ImageGenerationRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public VideoGenerationResponse generateVideo(VideoGenerationRequest request) {
            return new VideoGenerationResponse("video-1", "processing", null, null);
        }

        @Override
        public VideoStatusResponse getVideoStatus(String videoId) {
            try {
                finished.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new VideoStatusResponse(videoId, "completed", 100, null, null);
        }

        @Override
        public byte[] downloadVideo(String videoId) {
            return new byte[]{1};
        }
    }
}
