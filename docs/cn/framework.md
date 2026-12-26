---
description: 在 Java 应用里构建 Agent：创建项目、跑通离线示例、接入真实模型。
---

# Java 框架

<span class="legacy-anchor" id="java-框架上手"></span>

`core-ai` 让你在自己的 Java 应用里运行 Agent。你提供模型和工具，框架负责多轮调用、上下文压缩和执行状态。

<span class="legacy-anchor" id="环境与依赖"></span>

## 创建项目 {#setup}

需要 **JDK 25** 和 Gradle。新建一个目录，写入 `build.gradle.kts`：

```kotlin
plugins {
    application
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

repositories {
    mavenCentral()
    maven {
        url = uri("https://neowu.github.io/maven-repo/")
        content { includeGroupByRegex("core\\.framework.*") }
    }
    maven {
        url = uri("https://chancetop-com.github.io/maven-repo/")
        content { includeGroupByRegex("com\\.chancetop.*") }
    }
}

dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
    implementation("com.chancetop:core-ai-api:1.4.0-SNAPSHOT")
}

application {
    mainClass = "OfflineAgent"
}
```

框架依赖 core-ng，所以两个仓库都要加。`core-ai-api` 提供把 [Java 方法变成工具](tutorial-tool-calling.md)的注解。

::: tip
当前发布的是 SNAPSHOT 版本，内容会更新。需要稳定构建时，把用到的版本存到自己的制品库。
:::

<span class="legacy-anchor" id="离线-agent"></span>

## 跑通离线示例 {#offline-agent}

这个例子用固定的回答代替真实模型，不需要密钥，也不联网。它用来确认项目配置正确，也适合作为单元测试的起点。

保存为 `src/main/java/OfflineAgent.java`：

```java
import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;

import java.util.List;

public class OfflineAgent {
    public static void main(String[] args) {
        var agent = Agent.builder()
            .name("offline-agent")
            .llmProvider(new CannedProvider("Hello from an offline agent"))
            .model("canned-model")
            .compression(false)
            .maxTurn(3)
            .build();
        var context = ExecutionContext.builder()
            .userId("demo-user")
            .sessionId("demo-session")
            .build();

        System.out.println("result: " + agent.run("Say hello", context));
        System.out.println("status: " + agent.getNodeStatus());
    }

    // Answers every request with the same text, so no key or network is needed
    static class CannedProvider extends LLMProvider {
        private final String answer;

        CannedProvider(String answer) {
            super(new LLMProviderConfig("canned-model", 0.0, null));
            this.answer = answer;
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            var message = Message.of(RoleType.ASSISTANT, answer);
            return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, message)), new Usage(10, 5, 15));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            callback.onChunk(answer);
            callback.onComplete();
            return doCompletion(request);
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
            return "canned";
        }
    }
}
```

运行：

```sh
gradle run
```

看到这两行就成功了：

```text
result: Hello from an offline agent
status: COMPLETED
```

<span class="legacy-anchor" id="实际模型与工具"></span>

## 换成真实模型 {#real-model}

只需要换掉 provider。`LiteLLMProvider` 适用于任何兼容 OpenAI 接口的服务：

```java
import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.providers.LiteLLMProvider;

public class RealModel {
    public static void main(String[] args) {
        var config = new LLMProviderConfig(System.getenv("LLM_MODEL"), 0.7, null);
        var provider = new LiteLLMProvider(config, System.getenv("LLM_BASE_URL"), System.getenv("LLM_API_KEY"));
        var agent = Agent.builder()
            .name("assistant")
            .systemPrompt("Answer in one short sentence.")
            .llmProvider(provider)
            .model(System.getenv("LLM_MODEL"))
            .build();
        System.out.println(agent.run("What is an agent?", ExecutionContext.empty()));
    }
}
```

设置环境变量后运行。`LLM_BASE_URL` 要包含版本路径，例如 `https://api.openai.com/v1`。

不要把密钥写进代码。

## 逐步增加能力 {#next}

| 你想让 Agent | 教程 |
| --- | --- |
| 边生成边输出、处理等待状态 | [基础 Agent](tutorial-basic-agent.md) |
| 调用你的 Java 方法或 MCP 服务 | [工具](tutorial-tool-calling.md) |
| 记住用户的偏好 | [记忆](tutorial-memory.md) |
| 处理很长的对话 | [上下文压缩](tutorial-compression.md) |
| 根据你的文档回答 | [RAG](tutorial-rag.md) |
| 按写好的步骤完成任务 | [技能](tutorial-skills.md) |

## 在仓库里开发 {#in-repo}

在 core-ai 仓库里新增模块时，直接依赖源码，并在 `settings.gradle.kts` 里注册模块：

```kotlin
dependencies {
    implementation(project(":core-ai"))
    implementation(project(":core-ai-api"))
}
```
