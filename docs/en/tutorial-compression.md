---
description: Summarize older messages automatically when a conversation gets close to the model's context limit.
---

# Context compression

<span class="legacy-anchor" id="tutorial-compression-context-management"></span>
<span class="legacy-anchor" id="table-of-contents"></span>
<span class="legacy-anchor" id="overview"></span>
<span class="legacy-anchor" id="key-features"></span>
<span class="legacy-anchor" id="when-compression-triggers"></span>
<span class="legacy-anchor" id="how-compression-works"></span>
<span class="legacy-anchor" id="compression-flow"></span>
<span class="legacy-anchor" id="message-structure-after-compression"></span>
<span class="legacy-anchor" id="configuration"></span>
<span class="legacy-anchor" id="basic-usage"></span>
<span class="legacy-anchor" id="custom-configuration"></span>
<span class="legacy-anchor" id="configuration-parameters"></span>
<span class="legacy-anchor" id="disabling-compression"></span>
<span class="legacy-anchor" id="compression-algorithm"></span>
<span class="legacy-anchor" id="algorithm-design-principles"></span>
<span class="legacy-anchor" id="core-algorithm-flow"></span>
<span class="legacy-anchor" id="step-1-check-trigger-condition"></span>
<span class="legacy-anchor" id="step-2-message-splitting-strategy"></span>
<span class="legacy-anchor" id="step-3-conversation-chain-protection"></span>
<span class="legacy-anchor" id="step-4-summary-generation"></span>
<span class="legacy-anchor" id="step-5-result-assembly"></span>
<span class="legacy-anchor" id="best-practices"></span>
<span class="legacy-anchor" id="_1-choose-appropriate-threshold"></span>
<span class="legacy-anchor" id="_2-adjust-keep-recent-turns-based-on-use-case"></span>
<span class="legacy-anchor" id="_3-monitor-token-usage"></span>
<span class="legacy-anchor" id="_4-combine-with-long-term-memory"></span>
<span class="legacy-anchor" id="_5-handle-edge-cases"></span>
<span class="legacy-anchor" id="implementation-details"></span>
<span class="legacy-anchor" id="core-classes"></span>
<span class="legacy-anchor" id="lifecycle-integration"></span>
<span class="legacy-anchor" id="token-counting"></span>
<span class="legacy-anchor" id="summary"></span>

A model can only take in so much at once. When a conversation gets close to that limit, the framework summarizes the older messages and keeps the latest turns as they are, so the conversation can continue.

Compression is on by default, and most of the time you don't need to configure it.

## When to change it {#when}

- Short tasks or tests: turn it off with `.compression(false)` so there is less to account for
- Models with a small context: lower the trigger so compression starts earlier
- Lower cost: use a cheaper model to write the summaries

<span class="legacy-anchor" id="开关与参数"></span>

## Settings {#options}

```java
var compression = new CompressionConfig(
    true,      // enabled
    0.7,       // triggerThreshold
    5,         // keepRecentTurns
    null,      // keepMinTokens
    128_000,   // contextWindowTokens
    null       // summaryModel
);

var agent = Agent.builder()
    .name("long-chat-agent")
    .llmProvider(provider)
    .model(model)
    .compression(compression)
    .build();
```

`CompressionConfig` is in `ai.core.context`. Pass `null` to use a default:

| Parameter | Default | What it does |
| --- | --- | --- |
| `triggerThreshold` | 0.8 | How full the context gets before compression starts |
| `keepRecentTurns` | 5 | How many recent turns to keep as they are |
| `keepMinTokens` | 15000 | The least amount of original text to keep, in tokens |
| `contextWindowTokens` | Looked up by model name | The model's context size. For a model the framework doesn't know, it assumes 1 million, so always set it yourself |
| `summaryModel` | The current model | Which model writes the summaries |

<span class="legacy-anchor" id="验证压缩"></span>

## Check the result {#verify}

Compression loses detail. Before you go live, test it with a real, long conversation:

1. Start with a clear rule, such as "always use US dollars".
2. Keep talking until compression happens.
3. Check that the agent still follows the rule and remembers the important tool results.

Put rules that must always apply in `systemPrompt`, not just in the conversation.

## Next steps {#next}

- [Memory](tutorial-memory.md): keep information across sessions
- [Compression source](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/context/Compression.java)
