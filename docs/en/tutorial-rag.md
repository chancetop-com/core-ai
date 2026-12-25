---
description: "Answer from your own documents: build an index, search it, and give the results to the model."
---

# RAG: answer from your documents

<span class="legacy-anchor" id="retrieval-augmented-generation"></span>

RAG has two parts. First you split documents into chunks and index them. Then, when someone asks a question, you find the related chunks and give them to the model along with the question.

This tutorial uses a local HNSW index, so there is no database to set up. Finish [Java framework](framework.md) first.

## Add the dependency {#dependency}

```kotlin
dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
    implementation("com.chancetop:core-ai-vectorstore-hnswlib:1.4.0-SNAPSHOT")
}
```

If several instances share an index, or you have a lot of data, use `core-ai-vectorstore-milvus` instead.

<span class="legacy-anchor" id="接入-ragconfig"></span>

## Complete example {#example}

```java
import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.document.Document;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.rag.DistanceMetricType;
import ai.core.rag.RagConfig;
import ai.core.vectorstore.hnswlib.HnswConfig;
import ai.core.vectorstore.hnswlib.HnswLibVectorStore;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

public class RagExample {
    public static void main(String[] args) throws Exception {
        var model = System.getenv("LLM_MODEL");
        var config = new LLMProviderConfig(model, 0.0, System.getenv("EMBEDDING_MODEL"));
        var provider = new RetrievalProvider(config, System.getenv("LLM_BASE_URL"), System.getenv("LLM_API_KEY"));

        // Index: embed each chunk, then write the index file
        var chunks = List.of(
            "Refund requests are accepted within 14 days.",
            "Standard shipping takes 3 to 5 days.",
            "Reset your password from the sign-in page.");
        var documents = provider.embeddings(new EmbeddingRequest(chunks)).embeddings.stream()
            .map(item -> new Document(item.text, item.embedding, Map.of("source", "handbook.md")))
            .toList();
        var path = Files.createTempDirectory("rag").resolve("handbook.index").toString();
        int dimension = documents.getFirst().embedding.vectors().size();
        var index = new HnswConfig(path, dimension, 1000, 40, 200, 16, DistanceMetricType.COSINE);
        HnswLibVectorStore.build(index, documents);

        // Ask: the agent embeds the question, searches the index and adds the matches to its prompt
        var rag = RagConfig.builder()
            .useRag(true)
            .vectorStore(new HnswLibVectorStore(index))
            .llmProvider(provider)
            .topK(2)
            .threshold(0.5)
            .enableQueryRewriting(false)
            .build();
        var agent = Agent.builder()
            .name("handbook-agent")
            .systemPrompt("Answer from the context only. Say so if it does not cover the question.")
            .llmProvider(provider)
            .model(model)
            .ragConfig(rag)
            .build();
        System.out.println(agent.run("How long do I have to ask for a refund?", ExecutionContext.empty()));
    }

    // LiteLLMProvider has no reranker. RAG uses the first reranked entry as context, so return the matches joined
    static class RetrievalProvider extends LiteLLMProvider {
        RetrievalProvider(LLMProviderConfig config, String url, String token) {
            super(config, url, token);
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            var response = new RerankingResponse();
            response.rerankedDocuments = List.of(String.join("\n\n", request.candidates));
            return response;
        }
    }
}
```

Set `LLM_BASE_URL`, `LLM_API_KEY`, `LLM_MODEL` and `EMBEDDING_MODEL` before you run it. The service must provide both chat and embeddings.

The agent adds the search results after the question. This is what the model receives:

```text
How long do I have to ask for a refund?
Context:Refund requests are accepted within 14 days.

Reset your password from the sign-in page.
```

::: warning You must provide a reranker
After searching, `ragConfig` always calls `rerankings(...)` and uses the first entry it returns as the context. `LiteLLMProvider` does not implement it, so using it directly throws a null pointer exception.

`RetrievalProvider` above returns all the matches joined into one entry. If you have a reranking service, call it there.
:::

## Settings {#options}

| Parameter | Default | What it does |
| --- | --- | --- |
| `topK` | 5 | The most chunks to return |
| `threshold` | 0 | Filters matches. HNSW uses distance, where **smaller means more similar**, and keeps only results at or below this value, so you must raise it |
| `enableQueryRewriting` | `true` | Has the model rewrite the question before searching, which adds a model call |

Turn rewriting off until search works well, then turn it on and compare.

<span class="legacy-anchor" id="按顺序检查"></span>

<span class="legacy-anchor" id="常见问题"></span>

## When results are wrong {#troubleshooting}

Check search before you look at the answer:

1. **Nothing is found**: check whether `threshold` is too small, and whether the index and the question use the same embedding model.
2. **The matches aren't relevant**: the chunks may be too long or too short. Call `similaritySearch(...)` directly to see the chunks and scores.
3. **The chunks are right but the answer is wrong**: tell the model in the prompt to answer only from the context, and to say when it doesn't know.

::: tip Check permissions before searching
Search doesn't know whether a user may see a document. Keep separate indexes for each user or team, or filter when you search.
:::

## Next steps {#next}

- [Tools](tutorial-tool-calling.md): let the agent decide when to search instead of searching every time
- [RagConfig source](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/rag/RagConfig.java)
