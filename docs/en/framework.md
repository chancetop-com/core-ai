---
description: "Build agents into a Java application: create a project, run the offline example, then connect a real model."
---

# Java framework

<span class="legacy-anchor" id="java-framework-guide"></span>

`core-ai` runs agents inside your own Java application. You supply the model and the tools, and the framework handles the back-and-forth calls, context compression and run status.

<span class="legacy-anchor" id="环境与依赖"></span>

## Create a project {#setup}

You need **JDK 25** and Gradle. In a new folder, create `build.gradle.kts`:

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

The framework depends on core-ng, so you need both repositories. `core-ai-api` contains the annotations that [turn Java methods into tools](tutorial-tool-calling.md).

::: tip
The published version is a SNAPSHOT, so its contents can change. If you need stable builds, keep a copy of the version you use in your own artifact repository.
:::

<span class="legacy-anchor" id="离线-agent"></span>

## Run the offline example {#offline-agent}

This example uses a fixed answer in place of a real model, so it needs no key and no network. Use it to check that your project is set up correctly, or as a starting point for unit tests.

Save it as `src/main/java/OfflineAgent.java`:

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

Run it:

```sh
gradle run
```

These two lines mean it worked:

```text
result: Hello from an offline agent
status: COMPLETED
```

<span class="legacy-anchor" id="实际模型与工具"></span>

## Switch to a real model {#real-model}

Replace the provider and nothing else. `LiteLLMProvider` works with any OpenAI-compatible service:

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

Set the environment variables before you run it. `LLM_BASE_URL` must include the version path, for example `https://api.openai.com/v1`.

Never put keys in your code.

## Add capabilities step by step {#next}

| You want the agent to | Tutorial |
| --- | --- |
| Stream its output and handle waiting states | [Agent basics](tutorial-basic-agent.md) |
| Call your Java methods or MCP servers | [Tools](tutorial-tool-calling.md) |
| Remember user preferences | [Memory](tutorial-memory.md) |
| Handle very long conversations | [Context compression](tutorial-compression.md) |
| Answer from your documents | [RAG](tutorial-rag.md) |
| Follow written steps | [Skills](tutorial-skills.md) |

## Work inside the repository {#in-repo}

When you add a module to the core-ai repository, depend on the source and register the module in `settings.gradle.kts`:

```kotlin
dependencies {
    implementation(project(":core-ai"))
    implementation(project(":core-ai-api"))
}
```
