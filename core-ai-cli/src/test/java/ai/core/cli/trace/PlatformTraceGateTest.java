package ai.core.cli.trace;

import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformTraceGateTest {

    private static final String PLATFORM = "https://platform.example.com/api/cli/v1";
    private static final String DIRECT = "https://api.deepseek.com/v1";

    private static ExecutionContext context(LLMProvider provider) {
        var context = ExecutionContext.builder().build();
        context.setLlmProvider(provider);
        return context;
    }

    private static ExecutionContext context(String endpoint) {
        return context(new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), endpoint, "k"));
    }

    @Test
    void allowsWhenProviderActiveAndUploaderAgree() {
        var gate = new PlatformTraceGate(() -> PLATFORM, PLATFORM);

        var decision = gate.decide(context(PLATFORM));

        assertTrue(decision.allowed());
        assertNull(decision.reason());
        assertFalse(decision.unexpected());
    }

    @Test
    void directProviderIsAnExpectedSuppression() {
        var gate = new PlatformTraceGate(() -> PLATFORM, PLATFORM);

        var decision = gate.decide(context(DIRECT));

        assertFalse(decision.allowed());
        assertFalse(decision.unexpected(), "a direct provider is the normal case, not an anomaly");
    }

    @Test
    void uploaderBoundToAnotherServerIsAnUnexpectedSuppression() {
        var gate = new PlatformTraceGate(() -> "https://b.example.com/api/cli/v1", PLATFORM);

        var decision = gate.decide(context("https://b.example.com/api/cli/v1"));

        assertFalse(decision.allowed());
        assertTrue(decision.unexpected(), "uploading server B's conversation to server A must be loud");
    }

    @Test
    void missingOrForeignProviderIsAnUnexpectedSuppression() {
        var gate = new PlatformTraceGate(() -> PLATFORM, PLATFORM);

        assertTrue(gate.decide(null).unexpected());
        assertTrue(gate.decide(context((LLMProvider) null)).unexpected());
        assertTrue(gate.decide(context(new StubProvider())).unexpected());
    }

    @Test
    void unconfiguredActiveEndpointIsAnUnexpectedSuppression() {
        var gate = new PlatformTraceGate(() -> null, PLATFORM);

        assertTrue(gate.decide(context(PLATFORM)).unexpected());
    }

    @Test
    void unusableUrlsAreAnUnexpectedSuppression() {
        assertTrue(new PlatformTraceGate(() -> "not a url", PLATFORM).decide(context(PLATFORM)).unexpected());
        assertTrue(new PlatformTraceGate(() -> PLATFORM, "not a url").decide(context(PLATFORM)).unexpected());
    }

    @Test
    void aFailingEndpointSupplierSuppressesInsteadOfPropagating() {
        var gate = new PlatformTraceGate(() -> {
            throw new IllegalStateException("boom");
        }, PLATFORM);

        var decision = gate.decide(context(PLATFORM));

        assertFalse(decision.allowed());
        assertTrue(decision.unexpected());
    }

    @Test
    void normalizationIgnoresTrailingSlashesRepeatedSlashesDefaultPortsAndHostCase() {
        assertEquals(PLATFORM, PlatformTraceGate.normalize(PLATFORM));
        assertEquals(PLATFORM, PlatformTraceGate.normalize(PLATFORM + "/"));
        assertEquals(PLATFORM, PlatformTraceGate.normalize("https://platform.example.com//api//cli/v1"));
        assertEquals(PLATFORM, PlatformTraceGate.normalize("https://platform.example.com:443/api/cli/v1"));
        assertEquals(PLATFORM, PlatformTraceGate.normalize("HTTPS://Platform.Example.COM/api/cli/v1"));
        assertEquals(PLATFORM, PlatformTraceGate.normalize("  " + PLATFORM + "  "));
        assertEquals("http://host:8080/api/cli/v1", PlatformTraceGate.normalize("http://host:8080/api/cli/v1/"));
        assertEquals("http://host/api/cli/v1", PlatformTraceGate.normalize("http://host:80/api/cli/v1"));
    }

    @Test
    void normalizationKeepsPathCaseAndRejectsUnusableValues() {
        assertEquals("https://host/API/CLI", PlatformTraceGate.normalize("https://host/API/CLI"));
        assertNull(PlatformTraceGate.normalize(null));
        assertNull(PlatformTraceGate.normalize("   "));
        assertNull(PlatformTraceGate.normalize("not a url"));
        assertNull(PlatformTraceGate.normalize("/api/cli/v1"));
    }

    @Test
    void suppressionKeyIsInternalSoItNeverReachesToolArguments() {
        assertTrue(PlatformTraceGate.SUPPRESSED_KEY.startsWith(ExecutionContext.INTERNAL_VARIABLE_PREFIX));
    }

    private static final class StubProvider extends LLMProvider {
        StubProvider() {
            super(new LLMProviderConfig("stub-model", 0.7d, null));
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            throw new UnsupportedOperationException();
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "stub";
        }
    }
}
