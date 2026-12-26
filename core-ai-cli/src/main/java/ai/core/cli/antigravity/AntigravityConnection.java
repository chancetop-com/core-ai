package ai.core.cli.antigravity;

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
import ai.core.llm.streaming.StreamingCallback;

/**
 * Stands for Antigravity in the list of connections, so a chat can be bound to it. It never calls a model: Google lets
 * other apps run agy as an agent, but not use it as a source of model answers for an agent of their own
 * (https://antigravity.google/terms).
 *
 * @author xander
 */
public final class AntigravityConnection extends LLMProvider {
    private static UnsupportedOperationException notAModel() {
        return new UnsupportedOperationException("Antigravity runs its own agent; its models cannot be used for anything else");
    }

    public AntigravityConnection(String model) {
        super(new LLMProviderConfig(model, null, null));
    }

    @Override
    public String name() {
        return "antigravity";
    }

    @Override
    public boolean chargesPerToken() {
        return false;
    }

    @Override
    protected CompletionResponse doCompletion(CompletionRequest request) {
        throw notAModel();
    }

    @Override
    protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
        throw notAModel();
    }

    @Override
    public EmbeddingResponse embeddings(EmbeddingRequest request) {
        throw notAModel();
    }

    @Override
    public RerankingResponse rerankings(RerankingRequest request) {
        throw notAModel();
    }

    @Override
    public CaptionImageResponse captionImage(CaptionImageRequest request) {
        throw notAModel();
    }
}
