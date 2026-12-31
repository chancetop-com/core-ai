package ai.core.agent.hook;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.utils.JsonUtil;
import ai.core.utils.SystemUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end tests for {@link StopHookCompletionGuard} with {@link Agent} and real hook subprocesses.
 *
 * @author Stephen
 */
class StopHookCompletionGuardTest {

    private static CompletionResponse textResponse(String text) {
        return CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, text))),
                new Usage(10, 10, 20));
    }

    @Test
    void stopHookBlocksFirstCompletionAndAcceptsSecondCompletion(@TempDir Path workspace) throws IOException {
        var script = workspace.resolve("StopGateHook.java");
        Files.writeString(script, """
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;

                public class StopGateHook {
                    public static void main(String[] args) throws Exception {
                        String stdin = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
                        Path marker = Path.of("stop-attempt.txt");
                        if (!Files.exists(marker)) {
                            Files.writeString(marker, stdin, StandardCharsets.UTF_8);
                            System.err.println("please include verification result");
                            System.exit(2);
                        }
                        Files.writeString(Path.of("stop-second-env.txt"),
                                System.getenv("CORE_AI_QUERY") + "|" + System.getenv("CORE_AI_RESULT"),
                                StandardCharsets.UTF_8);
                    }
                }
                """, StandardCharsets.UTF_8);

        var config = HookConfig.of(Map.of(
                HookEvent.STOP, List.of(HookEntry.of(HookRunnerTest.javaScriptCommand(script), null, 15))
        ));
        var provider = new MockLLMProvider();
        provider.addResponses(textResponse("first draft"), textResponse("final verified answer"));

        var agent = Agent.builder()
                .llmProvider(provider)
                .maxTurn(5)
                .completionGuard(new StopHookCompletionGuard(config, new HookRunner(workspace)))
                .build();

        var output = agent.run("implement feature", ExecutionContext.builder().sessionId("sess-42").build());

        assertEquals("first draft\n\nfinal verified answer", output);
        assertEquals(2, provider.getCallCount());
        assertTrue(agent.getMessages().stream()
                .anyMatch(m -> m.role == RoleType.USER
                        && m.getTextContent() != null
                        && m.getTextContent().contains("[STOP_HOOK_BLOCKED] please include verification result")));

        var firstPayload = JsonUtil.toMap(Files.readString(workspace.resolve("stop-attempt.txt"), StandardCharsets.UTF_8));
        assertEquals("Stop", firstPayload.get("event"));
        assertEquals("implement feature", firstPayload.get("query"));
        assertEquals("first draft", firstPayload.get("output"));
        assertEquals(1, firstPayload.get("iteration"));
        assertEquals("sess-42", firstPayload.get("sessionId"));

        var secondEnv = Files.readString(workspace.resolve("stop-second-env.txt"), StandardCharsets.UTF_8);
        assertEquals("implement feature|final verified answer", secondEnv);
    }

    @Test
    void stopHookRespectsMaxRetryCapAndTerminates(@TempDir Path workspace) {
        var alwaysBlockCmd = SystemUtil.detectPlatform().isWindows()
                ? "echo never satisfied 1>&2 & exit /b 2"
                : "echo 'never satisfied' >&2; exit 2";

        var config = HookConfig.of(Map.of(
                HookEvent.STOP, List.of(HookEntry.of(alwaysBlockCmd, null))
        ));
        var provider = new MockLLMProvider();
        provider.addResponses(
                textResponse("attempt 1"),
                textResponse("attempt 2"),
                textResponse("attempt 3"));

        var agent = Agent.builder()
                .llmProvider(provider)
                .maxTurn(10)
                .completionGuard(new StopHookCompletionGuard(config, new HookRunner(workspace), 2))
                .build();

        var output = agent.run("do task", ExecutionContext.empty());

        assertEquals("attempt 1\n\nattempt 2\n\nattempt 3", output);
        assertEquals(3, provider.getCallCount());
    }

    @Test
    void stopHookPreservesLiveStreamingWithoutBuffering(@TempDir Path workspace) {
        var config = HookConfig.of(Map.of(
                HookEvent.STOP, List.of(HookEntry.of("echo allow-stop", null))
        ));
        var streamedChunks = new ArrayList<String>();
        var provider = new MockLLMProvider() {
            @Override
            protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
                callback.onChunk("hello ");
                callback.onChunk("world");
                callback.onComplete();
                return doCompletion(request);
            }
        };
        provider.addResponse(textResponse("hello world"));

        var agent = Agent.builder()
                .llmProvider(provider)
                .streaming(Boolean.TRUE)
                .streamingCallback(streamedChunks::add)
                .completionGuard(new StopHookCompletionGuard(config, new HookRunner(workspace)))
                .build();

        assertFalse(agent.hasStructuredOrOutcomeGuard());
        var output = agent.run("say hello", ExecutionContext.empty());

        assertEquals("hello world", output);
        assertEquals(List.of("hello ", "world"), streamedChunks);
    }
}
