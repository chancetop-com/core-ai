package ai.core.agent;

import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.LLMStreamException;
import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelGatewayTest {
    @Test
    void captionModelDoesNotReplaceTheMainLoopModel() {
        var agent = Agent.builder()
                .name("text-main")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .model("deepseek-model")
                .multiModalModel("vision-model")
                .compression(false)
                .build();
        assertEquals("deepseek-model", ModelGateway.resolveEffectiveModel(agent));
    }

    @Test
    void imageHistoryKeepsMainModelAndReasoningOnTheActualRequest() {
        var provider = new MockLLMProvider();
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "ok"))),
                null));
        var captured = new AtomicReference<CompletionRequest>();
        var agent = Agent.builder()
                .name("text-main")
                .systemPrompt("test")
                .llmProvider(provider)
                .model("deepseek-model")
                .multiModalModel("vision-model")
                .reasoningEffort(ReasoningEffort.HIGH)
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public void beforeModel(CompletionRequest request, ExecutionContext context) {
                        captured.set(request);
                    }
                })
                .compression(false)
                .build();
        var imageMessage = Message.of(new Message.MessageRecord(
                RoleType.USER,
                List.of(
                        Content.of("describe this image"),
                        Content.of(Content.ImageUrl.of("https://blob.example/image.png", "image/png"))),
                null, null, null, null));

        ModelGateway.handLLM(agent, List.of(imageMessage), List.of());

        assertEquals("deepseek-model", captured.get().model);
        assertEquals(ReasoningEffort.HIGH, captured.get().reasoningEffort);
    }

    @Test
    void retriesTheModelCallAfterALifecycleRecoversFromContextOverflow() {
        var provider = new MockLLMProvider();
        provider.addError(new LLMStreamException(
                "This model's maximum context length is 1000 tokens. However, you requested 2000 tokens"));
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "ok"))),
                null));
        var recoveries = new AtomicInteger();
        var agent = Agent.builder()
                .name("context-recovery")
                .systemPrompt("test")
                .llmProvider(provider)
                .model("recovery-model")
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public boolean onModelError(CompletionRequest request, RuntimeException error, ExecutionContext context) {
                        recoveries.incrementAndGet();
                        return true;
                    }
                })
                .compression(false)
                .build();

        var choice = ModelGateway.handLLM(agent, List.of(Message.of(RoleType.USER, "hi")), List.of());

        assertEquals("ok", choice.message.content);
        assertEquals(1, recoveries.get());
    }

    @Test
    void agentTemperatureOverridesProviderDefault() {
        var provider = new MockLLMProvider();
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "ok"))),
                null));
        var captured = new AtomicReference<CompletionRequest>();
        var agent = Agent.builder()
                .name("temp-override")
                .systemPrompt("test")
                .llmProvider(provider)
                .model("gpt-5-mini")
                .temperature(1.0)
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public void beforeModel(CompletionRequest request, ExecutionContext context) {
                        captured.set(request);
                    }
                })
                .compression(false)
                .build();

        ModelGateway.handLLM(agent, List.of(Message.of(RoleType.USER, "hi")), List.of());

        assertEquals(1.0, captured.get().temperature);
    }

    @Test
    void nullAgentTemperatureFallsBackToProviderDefault() {
        var provider = new MockLLMProvider();
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "ok"))),
                null));
        var captured = new AtomicReference<CompletionRequest>();
        var agent = Agent.builder()
                .name("temp-fallback")
                .systemPrompt("test")
                .llmProvider(provider)
                .model("gpt-5-mini")
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public void beforeModel(CompletionRequest request, ExecutionContext context) {
                        captured.set(request);
                    }
                })
                .compression(false)
                .build();

        ModelGateway.handLLM(agent, List.of(Message.of(RoleType.USER, "hi")), List.of());

        assertEquals(0.7, captured.get().temperature);
    }
}
