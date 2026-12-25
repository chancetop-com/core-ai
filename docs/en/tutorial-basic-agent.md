---
description: Set the prompt and context, stream output, and use the run status to decide what to do next.
---

# Agent basics

<span class="legacy-anchor" id="basic-agent"></span>
<span class="legacy-anchor" id="tutorial-building-ai-agents"></span>
<span class="legacy-anchor" id="table-of-contents"></span>
<span class="legacy-anchor" id="what-is-an-agent"></span>
<span class="legacy-anchor" id="core-architecture-design"></span>
<span class="legacy-anchor" id="state-transition-mechanism"></span>
<span class="legacy-anchor" id="agent-core-components"></span>
<span class="legacy-anchor" id="agent-execution-flow"></span>
<span class="legacy-anchor" id="creating-agents"></span>
<span class="legacy-anchor" id="_1-simple-agent"></span>
<span class="legacy-anchor" id="_2-configured-agent"></span>
<span class="legacy-anchor" id="_3-streaming-agent"></span>
<span class="legacy-anchor" id="system-prompts-and-templates"></span>
<span class="legacy-anchor" id="_1-static-system-prompt"></span>
<span class="legacy-anchor" id="_2-dynamic-templates-mustache"></span>
<span class="legacy-anchor" id="_3-prompt-template-for-user-query"></span>
<span class="legacy-anchor" id="_4-langfuse-prompt-integration"></span>
<span class="legacy-anchor" id="reflection-mechanism"></span>
<span class="legacy-anchor" id="反思机制"></span>
<span class="legacy-anchor" id="_1-basic-reflection"></span>
<span class="legacy-anchor" id="_2-custom-reflection-configuration"></span>
<span class="legacy-anchor" id="_3-reflection-with-listener"></span>
<span class="legacy-anchor" id="_4-simple-reflection-with-evaluation-criteria"></span>
<span class="legacy-anchor" id="state-management"></span>
<span class="legacy-anchor" id="_1-agent-status"></span>
<span class="legacy-anchor" id="_2-persistence-and-recovery"></span>
<span class="legacy-anchor" id="_3-reset-agent-state"></span>
<span class="legacy-anchor" id="_4-token-usage-tracking"></span>
<span class="legacy-anchor" id="best-practices"></span>
<span class="legacy-anchor" id="_1-single-responsibility-principle"></span>
<span class="legacy-anchor" id="_2-error-handling"></span>
<span class="legacy-anchor" id="_3-proper-context-usage"></span>
<span class="legacy-anchor" id="_4-observability-with-tracing"></span>
<span class="legacy-anchor" id="_5-memory-integration"></span>
<span class="legacy-anchor" id="summary"></span>
<span class="legacy-anchor" id="下一步"></span>

This tutorial picks up where [Java framework](framework.md) ends. You'll set a prompt, tell users apart, stream output as it is generated, and check whether a run really finished.

<span class="legacy-anchor" id="创建基本代理"></span>

<span class="legacy-anchor" id="系统提示和模板"></span>

## Create an agent {#create}

```java
var agent = Agent.builder()
    .name("support-agent")
    .systemPrompt("You are a support assistant. Answer in two sentences or fewer.")
    .llmProvider(provider)
    .model(model)
    .temperature(0.3)
    .maxTurn(10)
    .build();
```

| Setting | What it does |
| --- | --- |
| `name` | Identifies the agent in logs and traces |
| `systemPrompt` | The role, rules and answer style |
| `temperature` | Lower is more consistent, higher is more varied |
| `maxTurn` | The most model calls in one run, so tool calls can't go on forever |

`maxTurn` limits turns, not time. If you need a timeout, handle it in the calling code.

## Pass the user and session {#context}

```java
var context = ExecutionContext.builder()
    .userId("user-42")
    .sessionId("session-7")
    .build();
String answer = agent.run("Where is my order?", context);
```

`userId` keeps each user's [memory](tutorial-memory.md) separate. Use the identity from sign-in, not a value taken from the request.

When you don't need to tell users apart, use `ExecutionContext.empty()`.

<span class="legacy-anchor" id="流式响应"></span>

## Stream the output {#streaming}

```java
var agent = Agent.builder()
    .name("streaming-agent")
    .llmProvider(provider)
    .model(model)
    .streaming(true)
    .streamingCallback(new StreamingCallback() {
        @Override
        public void onChunk(String chunk) {
            System.out.print(chunk);
        }

        @Override
        public void onComplete() {
            System.out.println();
        }

        @Override
        public void onError(Throwable error) {
            System.err.println(error.getMessage());
        }
    })
    .build();
```

`StreamingCallback` is in `ai.core.llm.streaming`, and only `onChunk` is required. Don't do slow work in the callbacks, because it holds up the output.

<span class="legacy-anchor" id="状态管理"></span>

## Check whether it finished {#status}

`run` returns a string, but that doesn't mean the task is done. The agent may be waiting for permission or for a background task. Check `agent.getNodeStatus()`:

| Status | Meaning | What to do |
| --- | --- | --- |
| `COMPLETED` | Finished | Use the result |
| `WAITING_FOR_USER_INPUT` | A tool needs permission | Ask the user. If they agree, [approve and run again](tutorial-tool-calling.md#safety) |
| `WAITING_FOR_ASYNC_TASK` | A background task is still running | Wait, and don't submit it again |
| `FAILED` | Failed | Check the exception in the logs |
| `INITED`, `RUNNING` | Not started, or running | |

## Test your agent {#testing}

Use the `CannedProvider` from the [offline example](framework.md#offline-agent) in unit tests. With the model's answer fixed, you can check how your code handles results and statuses. The tests cost nothing and give the same result every time.

## Next steps {#next}

- [Tools](tutorial-tool-calling.md): let the agent call your code
- [Context compression](tutorial-compression.md): support longer conversations
