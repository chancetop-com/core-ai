package ai.core.agent;

import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.InputModality;
import ai.core.llm.ModalitySupport;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.media.FileSessionMediaStore;
import ai.core.media.SessionMediaStore;
import ai.core.tool.tools.CaptionImageTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Xander
 */
class AgentPreferCaptionPathTest {
    /** The store a request of the agent may read pictures from; null keeps the ones of the conversation out of it. */
    private static SessionMediaStore storeOfARequest(boolean preferCaptionPath, Path mediaDirectory) {
        var provider = new MockLLMProvider();
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "ok"))), null));
        var sent = new AtomicReference<CompletionRequest>();
        var agent = Agent.builder()
                .name("caption-history")
                .systemPrompt("test")
                .llmProvider(provider)
                .preferCaptionPath(preferCaptionPath)
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public void beforeModel(CompletionRequest request, ExecutionContext context) {
                        sent.set(request);
                    }
                })
                .compression(false)
                .build();
        agent.run("and now?", ExecutionContext.builder().sessionId("session-1")
                .customVariable(SessionMediaStore.CONTEXT_KEY, new FileSessionMediaStore(mediaDirectory)).build());
        return sent.get().getMediaStore();
    }

    @TempDir
    Path mediaDirectory;

    @Test
    void storedPicturesStayOutOfTheRequestsOfACaptioningAgent() {
        assertNull(storeOfARequest(true, mediaDirectory));
        assertNotNull(storeOfARequest(false, mediaDirectory));
    }

    @Test
    void preferCaptionPathForcesCaptionRouting() {
        var agent = Agent.builder()
                .name("caption-preferred")
                .description("test agent")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .preferCaptionPath(true)
                .build();

        assertFalse(agent.getExecutionContext().isVisionNative());
    }

    @Test
    void unknownModelDefaultsToVisionNative() {
        var agent = Agent.builder()
                .name("default-routing")
                .description("test agent")
                .systemPrompt("test")
                .llmProvider(new MockLLMProvider())
                .build();

        assertTrue(agent.getExecutionContext().isVisionNative());
    }

    @Test
    void textOnlyMainModelAutomaticallyExposesCaptionImageTool() {
        var provider = new MockLLMProvider();
        provider.setModalityRegistry((model, modality) -> {
            if (modality == InputModality.TEXT) return ModalitySupport.SUPPORTED;
            return "deepseek-model".equals(model) ? ModalitySupport.UNSUPPORTED : ModalitySupport.SUPPORTED;
        });
        var agent = Agent.builder()
                .name("caption-fallback")
                .description("test agent")
                .systemPrompt("test")
                .llmProvider(provider)
                .model("deepseek-model")
                .multiModalModel("vision-model")
                .build();

        assertFalse(agent.getExecutionContext().isVisionNative());
        assertTrue(agent.getToolCalls().stream().anyMatch(tool -> CaptionImageTool.TOOL_NAME.equals(tool.getName())));
    }

    @Test
    void visionMainKeepsCaptionToolInDispatchRegistryForRuntimeDowngrade() {
        var provider = new MockLLMProvider();
        provider.setModalityRegistry((model, modality) -> ModalitySupport.SUPPORTED);
        var agent = Agent.builder()
                .name("vision-main")
                .description("test agent")
                .systemPrompt("test")
                .llmProvider(provider)
                .model("vision-model")
                .multiModalModel("vision-fallback")
                .build();

        assertTrue(agent.getExecutionContext().isVisionNative());
        assertTrue(agent.getToolCalls().stream().anyMatch(tool -> CaptionImageTool.TOOL_NAME.equals(tool.getName())));
    }
}
