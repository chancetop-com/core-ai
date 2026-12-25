---
description: 设置提示词和上下文，流式输出，并根据运行状态决定下一步。
---

# 基础 Agent

<span class="legacy-anchor" id="教程-构建智能代理-agent"></span>
<span class="legacy-anchor" id="目录"></span>
<span class="legacy-anchor" id="代理基础概念"></span>
<span class="legacy-anchor" id="什么是代理-agent"></span>
<span class="legacy-anchor" id="代理的核心组件"></span>
<span class="legacy-anchor" id="核心架构设计"></span>
<span class="legacy-anchor" id="代理执行流程"></span>
<span class="legacy-anchor" id="_1-最简单的代理"></span>
<span class="legacy-anchor" id="_2-配置丰富的代理"></span>
<span class="legacy-anchor" id="_3-流式输出代理"></span>
<span class="legacy-anchor" id="_1-静态系统提示"></span>
<span class="legacy-anchor" id="_2-动态模板-mustache"></span>
<span class="legacy-anchor" id="_3-用户查询的提示模板"></span>
<span class="legacy-anchor" id="_4-langfuse-提示集成"></span>
<span class="legacy-anchor" id="反思机制"></span>
<span class="legacy-anchor" id="_1-基本反思"></span>
<span class="legacy-anchor" id="_2-自定义反思配置"></span>
<span class="legacy-anchor" id="_3-带监听器的反思"></span>
<span class="legacy-anchor" id="_4-简化的反思配置"></span>
<span class="legacy-anchor" id="状态转换机制原理"></span>
<span class="legacy-anchor" id="_1-代理状态"></span>
<span class="legacy-anchor" id="_2-持久化和恢复"></span>
<span class="legacy-anchor" id="_3-重置代理状态"></span>
<span class="legacy-anchor" id="_4-token-使用跟踪"></span>
<span class="legacy-anchor" id="最佳实践"></span>
<span class="legacy-anchor" id="_1-单一职责原则"></span>
<span class="legacy-anchor" id="_2-错误处理"></span>
<span class="legacy-anchor" id="_3-正确使用上下文"></span>
<span class="legacy-anchor" id="_4-可观测性与追踪"></span>
<span class="legacy-anchor" id="_5-记忆集成"></span>
<span class="legacy-anchor" id="总结"></span>
<span class="legacy-anchor" id="下一步"></span>

这篇接着[框架上手](framework.md)往下讲：怎样设置提示词、区分用户、边生成边输出，以及判断运行是否真的完成。

<span class="legacy-anchor" id="创建基本代理"></span>

<span class="legacy-anchor" id="系统提示和模板"></span>

## 创建 Agent {#create}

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

| 设置 | 作用 |
| --- | --- |
| `name` | 出现在日志和调用链里，用来区分不同的 Agent |
| `systemPrompt` | 角色、规则和回答方式 |
| `temperature` | 越低越稳定，越高越多样 |
| `maxTurn` | 一次运行最多调用几轮模型，防止工具调用停不下来 |

`maxTurn` 限制的是轮数，不是时间。需要超时控制时，在调用方处理。

## 传入用户和会话 {#context}

```java
var context = ExecutionContext.builder()
    .userId("user-42")
    .sessionId("session-7")
    .build();
String answer = agent.run("Where is my order?", context);
```

`userId` 会用来区分[记忆](tutorial-memory.md)，要使用登录后的真实身份，不要直接采用请求参数里的值。

不需要区分用户时，用 `ExecutionContext.empty()`。

<span class="legacy-anchor" id="流式响应"></span>

## 边生成边输出 {#streaming}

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

`StreamingCallback` 在 `ai.core.llm.streaming` 包里，只有 `onChunk` 必须实现。回调里不要做耗时操作，否则会拖慢输出。

<span class="legacy-anchor" id="状态管理"></span>

## 判断是否完成 {#status}

`run` 返回字符串，不代表任务已经结束。Agent 可能在等用户授权，或者等后台任务。用 `agent.getNodeStatus()` 判断：

| 状态 | 意思 | 怎么处理 |
| --- | --- | --- |
| `COMPLETED` | 已完成 | 使用结果 |
| `WAITING_FOR_USER_INPUT` | 有工具需要授权 | 询问用户，同意后[放行再运行](tutorial-tool-calling.md#safety) |
| `WAITING_FOR_ASYNC_TASK` | 后台任务还没结束 | 等待，不要重复提交 |
| `FAILED` | 失败 | 查看日志里的异常 |
| `INITED`、`RUNNING` | 还没开始，或正在运行 | |

## 为 Agent 写测试 {#testing}

[离线示例](framework.md#offline-agent)里的 `CannedProvider` 可以直接用在单元测试里：固定模型的回答，检查你的代码怎样处理结果和状态。这样测试不花钱，结果也稳定。

## 接下来 {#next}

- [工具](tutorial-tool-calling.md)：让 Agent 调用你的代码
- [上下文压缩](tutorial-compression.md)：支持更长的对话
