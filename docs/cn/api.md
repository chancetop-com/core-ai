---
description: Core AI 的 Java 类型、REST 接口和 CLI 命令参考入口。
---

# API 参考

<span class="legacy-anchor" id="api-参考-类型与源码"></span>

按你的使用方式查找。类型和接口以源码为准，这里列出最常用的入口。

## Java 框架 {#agent}

| 类型 | 用途 |
| --- | --- |
| [`AgentBuilder`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/AgentBuilder.java) | Agent 的全部设置 |
| [`Node`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/Node.java) | `run(...)` 和 `getNodeStatus()` |
| [`ExecutionContext`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/ExecutionContext.java) | 用户、会话和变量 |
| [`LLMProvider`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/llm/LLMProvider.java) | 接入自己的模型服务时继承它 |
| [`LiteLLMProvider`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/llm/providers/LiteLLMProvider.java) | 兼容 OpenAI 接口的服务 |
| [`StreamingCallback`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/llm/streaming/StreamingCallback.java) | 流式输出回调 |

教程：[基础 Agent](/cn/tutorial-basic-agent)

## 工具 {#tools}

| 类型 | 用途 |
| --- | --- |
| [`@CoreAiMethod`、`@CoreAiParameter`](https://github.com/chancetop-com/core-ai/tree/master/core-ai-api/src/main/java/ai/core/api/tool/function) | 把方法声明为工具 |
| [`Functions`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/tool/function/Functions.java) | 把带注解的对象转换成工具列表 |
| [内置工具](https://github.com/chancetop-com/core-ai/tree/master/core-ai/src/main/java/ai/core/tool) | 文件、命令、网页等 |

教程：[工具](/cn/tutorial-tool-calling)

## REST 接口 {#rest}

请求头带上 `Authorization: Bearer coreai_...`。完整示例见 [Server 指南](/cn/server#api)。

| 接口 | 作用 |
| --- | --- |
| `POST /api/runs/agent/:agentId/trigger` | 异步运行 Agent，返回 `run_id` |
| `GET /api/runs/:id` | 查询运行状态和结果 |
| `POST /api/runs/:id/cancel` | 取消运行 |
| `POST /api/sessions` | 创建多轮会话 |
| `POST /api/sessions/:sessionId/messages` | 发送消息 |
| `PUT /api/sessions/events?agent-session-id=` | 订阅会话事件（SSE） |
| `POST /api/sessions/:sessionId/approve` | 同意或拒绝工具调用 |
| `POST /api/webhook-triggers/:id` | 触发 Webhook，使用触发器自己的密钥 |

[全部接口和数据结构](https://github.com/chancetop-com/core-ai/tree/master/core-ai-api/src/main/java/ai/core/api/server)

## CLI {#server-cli}

每个命令都可以加 `--help` 查看参数：

```sh
core-ai-cli --help
core-ai-cli mcp call --help
```

说明：[CLI 指南](/cn/cli) 和[完整操作手册（英文）](/skills/core-ai-cli-manual/SKILL)

## 示例 {#examples}

- [离线 Agent](/cn/framework#offline-agent)：不需要密钥，复制即可运行
- [RAG](/cn/tutorial-rag#example)：建立索引、检索、回答
