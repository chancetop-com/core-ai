---
description: 按顺序学习用 Java 框架构建 Agent，从离线示例到工具、记忆和 RAG。
---

# 教程

<span class="legacy-anchor" id="教程与学习路径"></span>
<span class="legacy-anchor" id="第一个可核对的成功结果"></span>
<span class="legacy-anchor" id="示例的验证范围"></span>

这些教程面向用 Java 框架开发 Agent 的人。如果你只是使用桌面端、CLI 或 Server，看对应的[使用指南](quickstart.md)就够了。

## 先跑通一个 Agent {#start}

1. [框架上手](framework.md)：创建项目，运行离线示例，再换成真实模型。
2. [基础 Agent](tutorial-basic-agent.md)：提示词、上下文、流式输出和运行状态。
3. [工具](tutorial-tool-calling.md)：让 Agent 调用你的 Java 方法和 MCP 服务。

学完这三篇，就能做出一个可用的 Agent。

## 按需要选读 {#topics}

| 遇到的问题 | 教程 |
| --- | --- |
| 每次都要重新告诉它用户的偏好 | [记忆](tutorial-memory.md) |
| 对话太长，超出模型的上下文 | [上下文压缩](tutorial-compression.md) |
| 需要根据内部文档回答 | [RAG](tutorial-rag.md) |
| 同一类任务每次做法不一样 | [技能](tutorial-skills.md) |
| 想了解模块怎么划分 | [架构](tutorial-architecture.md) |

## 运行示例 {#running}

教程里的代码都可以放进[框架上手](framework.md#setup)创建的项目。片段中的 `provider` 和 `model`，用你自己的，或者用离线示例里的 `CannedProvider`。

代码和文档对不上时，以[源码](https://github.com/chancetop-com/core-ai)为准，并[告诉我们](https://github.com/chancetop-com/core-ai/issues)。
