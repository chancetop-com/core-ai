---
description: 让 Agent 根据你的文档回答：建立索引、检索、把结果交给模型。
---

# RAG：根据文档回答

<span class="legacy-anchor" id="rag-检索增强"></span>
<span class="legacy-anchor" id="教程-rag-检索增强生成-集成"></span>
<span class="legacy-anchor" id="目录"></span>
<span class="legacy-anchor" id="rag-概述"></span>
<span class="legacy-anchor" id="什么是-rag"></span>
<span class="legacy-anchor" id="core-ai-的-rag-架构"></span>
<span class="legacy-anchor" id="向量存储配置"></span>
<span class="legacy-anchor" id="_1-milvus-向量存储"></span>
<span class="legacy-anchor" id="_2-hnswlib-向量存储-轻量级"></span>
<span class="legacy-anchor" id="文档处理"></span>
<span class="legacy-anchor" id="_1-文档加载和分割"></span>
<span class="legacy-anchor" id="_2-智能文档分割"></span>
<span class="legacy-anchor" id="嵌入和检索"></span>
<span class="legacy-anchor" id="_1-生成嵌入向量"></span>
<span class="legacy-anchor" id="_2-相似度检索"></span>
<span class="legacy-anchor" id="_3-重排序"></span>
<span class="legacy-anchor" id="查询优化"></span>
<span class="legacy-anchor" id="_1-查询重写"></span>
<span class="legacy-anchor" id="_2-自适应检索"></span>
<span class="legacy-anchor" id="rag-配置和集成"></span>
<span class="legacy-anchor" id="_1-代理-rag-配置"></span>
<span class="legacy-anchor" id="_2-动态知识更新"></span>
<span class="legacy-anchor" id="实战案例"></span>
<span class="legacy-anchor" id="案例1-技术文档助手"></span>
<span class="legacy-anchor" id="案例2-客户支持知识库"></span>
<span class="legacy-anchor" id="案例3-研究论文助手"></span>
<span class="legacy-anchor" id="性能优化"></span>
<span class="legacy-anchor" id="_1-索引优化"></span>
<span class="legacy-anchor" id="_2-查询优化"></span>
<span class="legacy-anchor" id="监控和调试"></span>
<span class="legacy-anchor" id="_1-rag-性能监控"></span>
<span class="legacy-anchor" id="最佳实践"></span>
<span class="legacy-anchor" id="总结"></span>

RAG 分两步：先把文档切成片段并建立索引；用户提问时，找出相关片段，连同问题一起交给模型。

这篇用本地的 HNSW 索引，不需要部署数据库。先完成[框架上手](framework.md)。

## 添加依赖 {#dependency}

```kotlin
dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
    implementation("com.chancetop:core-ai-vectorstore-hnswlib:1.4.0-SNAPSHOT")
}
```

需要多个实例共享索引，或者数据量很大时，换成 `core-ai-vectorstore-milvus`。

<span class="legacy-anchor" id="接入-ragconfig"></span>

## 完整示例 {#example}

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

运行前设置 `LLM_BASE_URL`、`LLM_API_KEY`、`LLM_MODEL` 和 `EMBEDDING_MODEL`。同一个服务需要同时提供对话和向量接口。

Agent 会在你的问题后面附上检索结果，模型实际收到的是：

```text
How long do I have to ask for a refund?
Context:Refund requests are accepted within 14 days.

Reset your password from the sign-in page.
```

::: warning 必须提供重排实现
`ragConfig` 检索之后一定会调用 `rerankings(...)`，并把返回的第一条当作上下文。`LiteLLMProvider` 没有实现它，直接使用会抛出空指针异常。

上面的 `RetrievalProvider` 把所有匹配片段合并成一条返回。如果你有重排服务，在这里调用它。
:::

## 调整参数 {#options}

| 参数 | 默认值 | 作用 |
| --- | --- | --- |
| `topK` | 5 | 最多取几个片段 |
| `threshold` | 0 | 过滤匹配结果。HNSW 用的是距离，**越小越相似**，只保留不超过这个值的结果，所以必须调大 |
| `enableQueryRewriting` | `true` | 检索前先让模型改写问题，会多一次模型调用 |

先关闭改写，把检索调好，再打开对比效果。

<span class="legacy-anchor" id="按顺序检查"></span>

<span class="legacy-anchor" id="常见问题"></span>

## 结果不对时 {#troubleshooting}

按顺序检查，先确认检索，再看回答：

1. **没有检索到内容**：`threshold` 是不是太小；索引和提问是不是用了同一个向量模型。
2. **检索到了，但不相关**：片段切得太长或太短。直接调用 `similaritySearch(...)` 看返回的片段和分数。
3. **片段正确，回答不对**：在提示词里要求只根据上下文回答，没有就说不知道。

::: tip 权限要在检索前处理
检索不会判断用户能不能看某份文档。按用户或团队分开索引，或者在检索时过滤。
:::

## 接下来 {#next}

- [工具](tutorial-tool-calling.md)：让 Agent 自己决定什么时候搜索，而不是每次都检索
- [RagConfig 源码](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/rag/RagConfig.java)
