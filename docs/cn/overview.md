---
description: Core AI 的四个部分分别做什么，它们之间是什么关系。
---

# 概览

<span class="legacy-anchor" id="core-ai-概览"></span>
<span class="legacy-anchor" id="core-ai-概述"></span>
<span class="legacy-anchor" id="什么是-core-ai"></span>
<span class="legacy-anchor" id="核心特性"></span>
<span class="legacy-anchor" id="_1-统一的-llm-抽象"></span>
<span class="legacy-anchor" id="_2-智能代理-agent"></span>
<span class="legacy-anchor" id="_3-工具调用-tool-calling"></span>
<span class="legacy-anchor" id="_4-rag-检索增强生成"></span>
<span class="legacy-anchor" id="_5-流程编排-flow"></span>
<span class="legacy-anchor" id="_6-可观测性"></span>
<span class="legacy-anchor" id="架构设计"></span>
<span class="legacy-anchor" id="分层架构"></span>
<span class="legacy-anchor" id="模块化设计"></span>
<span class="legacy-anchor" id="设计原则"></span>
<span class="legacy-anchor" id="_1-构建者模式"></span>
<span class="legacy-anchor" id="_2-异步优先"></span>
<span class="legacy-anchor" id="_3-可扩展性"></span>
<span class="legacy-anchor" id="_4-生产就绪"></span>
<span class="legacy-anchor" id="使用场景"></span>
<span class="legacy-anchor" id="技术栈"></span>
<span class="legacy-anchor" id="开源生态"></span>
<span class="legacy-anchor" id="下一步"></span>
<span class="legacy-anchor" id="选择入口"></span>
<span class="legacy-anchor" id="环境与版本"></span>
<span class="legacy-anchor" id="能力与前提"></span>
<span class="legacy-anchor" id="推荐阅读路径"></span>
<span class="legacy-anchor" id="验证范围"></span>

Core AI 让你在桌面、终端、团队服务和 Java 应用里使用同一套 Agent 能力。它由四个部分组成，都在同一个仓库里。

## 四个部分 {#parts}

| 部分 | 适合谁 | 能做什么 |
| --- | --- | --- |
| [桌面端](desktop.md) | 想用图形界面的人 | 本地会话、内嵌浏览器、产物预览、定时任务 |
| [CLI](cli.md) | 在终端里工作的人，以及脚本 | 本地会话、单次执行、编辑器接入、调用 Server 资源 |
| [Server](server.md) | 团队和管理员 | 管理 Agent、工具、技能、工作流和数据集，查看调用链 |
| [Java 框架](framework.md) | Java 开发者 | 在自己的应用里构建 Agent |

## 它们怎么配合 {#how-they-fit}

- **CLI 和 Server 都建立在 Java 框架上。** 工具调用、上下文压缩这类能力，在两边是同一份实现。
- **桌面端内置 CLI 引擎。** 两者共用本机的 `~/.core-ai` 目录，在桌面端开始的会话，可以到终端里用 `core-ai-cli --continue` 接着做。
- **Server 是可选的。** 不登录 Server，桌面端和 CLI 也能用你自己的模型密钥工作。登录之后，它们可以用 Server 提供的模型，也能调用你有权限的工具和 Agent。

## 选哪一个 {#choose}

- 只是自己用：桌面端或 CLI。
- 想让同事用上你调好的 Agent，或者需要定时运行、接入聊天软件、统一管理权限：Server。
- 想把 Agent 做进自己的产品：Java 框架；如果产品不是用 Java 写的，通过 [REST 接口](server.md#api)调用 Server。

## 名词 {#terms}

| 名词 | 意思 |
| --- | --- |
| Agent | 一份配置：提示词、模型和可用的工具 |
| 工具 | Agent 能调用的动作，例如读文件、查数据库、发请求 |
| 技能 | 一份 `SKILL.md` 加上脚本和资料，教 Agent 完成某类任务 |
| 会话 | 一次连续的对话，可以恢复 |
| Hub | 桌面端和 CLI 查找、调用 Server 资源的入口 |

## 接下来

- [快速开始](quickstart.md)：选一条路线，跑出第一个结果
- [架构](tutorial-architecture.md)：模块划分和一次运行的过程
