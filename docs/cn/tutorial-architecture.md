---
description: Core AI 的模块划分、一次运行的过程，以及从哪里开始看源码。
---

# 架构

<span class="legacy-anchor" id="架构与运行边界"></span>
<span class="legacy-anchor" id="core-ai-架构与原理深度解析"></span>
<span class="legacy-anchor" id="目录"></span>
<span class="legacy-anchor" id="整体架构"></span>
<span class="legacy-anchor" id="分层架构设计"></span>
<span class="legacy-anchor" id="核心设计原则"></span>
<span class="legacy-anchor" id="agent-执行引擎"></span>
<span class="legacy-anchor" id="执行流程详解"></span>
<span class="legacy-anchor" id="状态转换机制"></span>
<span class="legacy-anchor" id="核心代码解析"></span>
<span class="legacy-anchor" id="生命周期系统"></span>
<span class="legacy-anchor" id="钩子点设计"></span>
<span class="legacy-anchor" id="abstractlifecycle-抽象类"></span>
<span class="legacy-anchor" id="内置生命周期实现"></span>
<span class="legacy-anchor" id="自定义生命周期示例"></span>
<span class="legacy-anchor" id="工具执行机制"></span>
<span class="legacy-anchor" id="json-schema-自动生成"></span>
<span class="legacy-anchor" id="schema-生成核心逻辑"></span>
<span class="legacy-anchor" id="工具执行流程"></span>
<span class="legacy-anchor" id="工具执行核心代码"></span>
<span class="legacy-anchor" id="消息处理流程"></span>
<span class="legacy-anchor" id="消息类型与结构"></span>
<span class="legacy-anchor" id="消息构建流程"></span>
<span class="legacy-anchor" id="flow-执行引擎"></span>
<span class="legacy-anchor" id="flow-图结构"></span>
<span class="legacy-anchor" id="flow-执行流程"></span>
<span class="legacy-anchor" id="边的处理逻辑"></span>
<span class="legacy-anchor" id="条件路由"></span>
<span class="legacy-anchor" id="追踪与遥测"></span>
<span class="legacy-anchor" id="opentelemetry-集成"></span>
<span class="legacy-anchor" id="agenttracer-核心方法"></span>
<span class="legacy-anchor" id="追踪属性规范"></span>
<span class="legacy-anchor" id="总结"></span>
<span class="legacy-anchor" id="三部分与公共-api"></span>
<span class="legacy-anchor" id="agent-运行入口"></span>
<span class="legacy-anchor" id="工具与资源身份"></span>
<span class="legacy-anchor" id="上下文与编排"></span>
<span class="legacy-anchor" id="源码定位"></span>

这篇写给准备扩展 Core AI，或者想读源码的人。只是使用的话，看[概览](overview.md)就够了。

## 模块 {#modules}

<div class="architecture-map">
<div><strong>使用入口</strong><a href="/core-ai/cn/desktop">桌面端</a><a href="/core-ai/cn/cli">CLI</a><a href="/core-ai/cn/server">Server 和网页</a><span>你的 Java 应用</span></div>
<div><strong>Agent 执行</strong><span>core-ai 框架</span><span>模型、工具、上下文</span></div>
<div><strong>共享类型</strong><span>core-ai-api</span><a href="/core-ai/cn/api">接口和数据结构</a></div>
</div>

| 目录 | 内容 |
| --- | --- |
| `core-ai` | 框架：Agent、模型接入、工具、记忆、压缩、RAG |
| `core-ai-api` | 接口定义和共享的数据结构 |
| `core-ai-cli` | 终端程序，也是桌面端的引擎 |
| `core-ai-desktop` | 桌面客户端，通过标准输入输出和引擎通信 |
| `core-ai-server` | 服务端：会话、运行、触发器、权限、调用链 |
| `core-ai-frontend` | Server 的网页 |
| `sdk` | 向量库等可选组件 |

## 一次运行的过程 {#run}

1. 调用 `agent.run(query, context)`。
2. 框架组装提示词：系统提示词、技能说明、记忆，以及 RAG 检索结果。
3. 把消息发给模型。
4. 模型要求调用工具时，框架执行工具，把结果加入对话，回到第 3 步。
5. 对话接近上下文上限时，先[压缩](tutorial-compression.md)再继续。
6. 模型给出最终回答，状态变为 `COMPLETED`。需要用户输入或等待后台任务时，运行会暂停。

桌面端、CLI 和 Server 走的都是这个过程，区别在于从哪里接收输入，以及怎样处理授权。

## 容易混淆的地方 {#distinctions}

- **本地 MCP 和 Server 上的 MCP 是两套。** 前者由 CLI 或桌面端启动，只有本机可用；后者由 Server 执行，按账号授权。
- **Java Flow 和 Server 工作流不能互换。** 前者是代码里的编排，后者在网页上编辑，保存在 Server。
- **记忆、压缩和 RAG 解决不同的问题。** 记忆保存用户信息，压缩处理过长的对话，RAG 查找文档。

## 从哪里开始看源码 {#source}

| 想了解 | 文件 |
| --- | --- |
| 运行和状态 | [Node.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/Node.java) |
| Agent 的全部设置 | [AgentBuilder.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/AgentBuilder.java) |
| CLI 参数 | [Main.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai-cli/src/main/java/Main.java) |
| Server 启动 | [ServerApp.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai-server/src/main/java/ai/core/server/ServerApp.java) |

## 接下来 {#next}

- [Server 架构](design-server-architecture.md)
- [参与开发](https://github.com/chancetop-com/core-ai/blob/master/AGENTS.md)
