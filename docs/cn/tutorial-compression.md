---
description: 对话接近模型的上下文上限时，自动把较早的内容总结成摘要。
---

# 上下文压缩

<span class="legacy-anchor" id="教程-压缩机制-上下文管理"></span>
<span class="legacy-anchor" id="目录"></span>
<span class="legacy-anchor" id="概述"></span>
<span class="legacy-anchor" id="核心特性"></span>
<span class="legacy-anchor" id="压缩触发时机"></span>
<span class="legacy-anchor" id="压缩原理"></span>
<span class="legacy-anchor" id="压缩流程"></span>
<span class="legacy-anchor" id="压缩后的消息结构"></span>
<span class="legacy-anchor" id="配置"></span>
<span class="legacy-anchor" id="基本用法"></span>
<span class="legacy-anchor" id="自定义配置"></span>
<span class="legacy-anchor" id="配置参数"></span>
<span class="legacy-anchor" id="禁用压缩"></span>
<span class="legacy-anchor" id="压缩算法"></span>
<span class="legacy-anchor" id="算法设计原则"></span>
<span class="legacy-anchor" id="核心算法流程"></span>
<span class="legacy-anchor" id="步骤-1-检查触发条件"></span>
<span class="legacy-anchor" id="步骤-2-消息拆分策略"></span>
<span class="legacy-anchor" id="步骤-3-对话链保护"></span>
<span class="legacy-anchor" id="步骤-4-摘要生成"></span>
<span class="legacy-anchor" id="步骤-5-结果组装"></span>
<span class="legacy-anchor" id="最佳实践"></span>
<span class="legacy-anchor" id="_1-选择合适的阈值"></span>
<span class="legacy-anchor" id="_2-根据用例调整保留轮数"></span>
<span class="legacy-anchor" id="_3-监控-token-使用"></span>
<span class="legacy-anchor" id="_4-与长期记忆结合"></span>
<span class="legacy-anchor" id="_5-处理边缘情况"></span>
<span class="legacy-anchor" id="实现细节"></span>
<span class="legacy-anchor" id="核心类"></span>
<span class="legacy-anchor" id="生命周期集成"></span>
<span class="legacy-anchor" id="token-计数"></span>
<span class="legacy-anchor" id="总结"></span>

模型一次能处理的内容有限。对话接近上限时，框架会把较早的消息总结成摘要，保留最近几轮原文，让对话可以继续。

压缩默认开启，大多数情况下不需要设置。

## 什么时候调整 {#when}

- 短任务或测试：用 `.compression(false)` 关闭，减少变数
- 模型的上下文很小：降低触发比例，早一点压缩
- 想节省费用：指定一个便宜的模型来写摘要

<span class="legacy-anchor" id="开关与参数"></span>

## 设置参数 {#options}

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

`CompressionConfig` 在 `ai.core.context` 包里。传 `null` 表示使用默认值：

| 参数 | 默认值 | 作用 |
| --- | --- | --- |
| `triggerThreshold` | 0.8 | 用到上下文的多少比例时开始压缩 |
| `keepRecentTurns` | 5 | 保留最近几轮原文 |
| `keepMinTokens` | 15000 | 至少保留多少 token 的原文 |
| `contextWindowTokens` | 按模型名查找 | 模型的上下文大小。框架不认识你的模型时，按 100 万计算，这时一定要自己填 |
| `summaryModel` | 当前模型 | 用哪个模型写摘要 |

<span class="legacy-anchor" id="验证压缩"></span>

## 检查效果 {#verify}

压缩会丢掉细节。上线前用真实的长对话测试：

1. 开头给出一个明确的要求，例如"金额都用美元"。
2. 继续对话，直到发生压缩。
3. 检查 Agent 是否还遵守这个要求，是否记得之前工具返回的关键结果。

必须一直遵守的规则，写进 `systemPrompt`，不要只在对话里说。

## 接下来 {#next}

- [记忆](tutorial-memory.md)：跨会话保存信息
- [Compression 源码](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/context/Compression.java)
