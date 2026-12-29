<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="./assets/core-ai-logo-v5-symbol-c-wordmark-dark.svg">
  <img src="./assets/core-ai-logo-v5-symbol-c-wordmark.svg" alt="Core AI" width="560">
</picture>

### 一个 Agent 引擎，从桌面到团队

在桌面端或终端里让 Agent 干活，用 Server 统一管理团队的 Agent、工具和技能，<br>
用 Java 框架把它装进自己的应用。

[![CLI 版本](https://img.shields.io/github/v/release/chancetop-com/core-ai?label=CLI)](https://github.com/chancetop-com/core-ai/releases/latest)
[![Java 25](https://img.shields.io/badge/Java-25-blue.svg)](https://chancetop-com.github.io/core-ai/cn/framework)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

[中文官网](https://chancetop-com.github.io/core-ai/cn/) · [English docs](https://chancetop-com.github.io/core-ai/en/) · [版本发布](https://github.com/chancetop-com/core-ai/releases) · [反馈问题](https://github.com/chancetop-com/core-ai/issues)

[English](README.md) | **中文**

</div>

<div align="center">

<a href="https://chancetop-com.github.io/core-ai/cn/#film"><img src="./assets/film/cover-cn.jpg" alt="观看 Core AI 桌面端演示：说一句话，改好面包店的网站，做好配图，再定好每周复查" width="840"></a>

**[观看演示](https://chancetop-com.github.io/core-ai/cn/#film)**（54 秒）：说一句话，整件事做完。

</div>

## 选择入口

| 部分 | 用来做什么 | 需要准备 | 开始 |
| --- | --- | --- | --- |
| **桌面端**（预览版） | 在图形界面里运行本地 Agent | Apple 芯片的 Mac 或 Windows x64 | [安装](#桌面端) · [指南](https://chancetop-com.github.io/core-ai/cn/desktop) |
| **CLI** | 在终端、脚本和编辑器里使用 Agent | macOS、Linux 或 Windows | [安装](#cli) · [指南](https://chancetop-com.github.io/core-ai/cn/cli) |
| **Server** | 和团队共用 Agent、工具和工作流 | Docker | [部署](#server) · [指南](https://chancetop-com.github.io/core-ai/cn/server) |
| **Java 框架** | 在自己的应用里构建 Agent | JDK 25 | [接入](#java-框架) · [指南](https://chancetop-com.github.io/core-ai/cn/framework) |

四个部分都可以单独使用。先选一个开始，其余的按需要再加。

## 能做什么

**在自己的电脑上（桌面端和 CLI）**

- **模型由你选**：可以用 OpenAI、DeepSeek、Azure OpenAI、OpenRouter、LiteLLM，或任何兼容 OpenAI 接口的服务；也可以登录 Server，使用团队的模型。桌面端还支持 [ChatGPT 套餐](https://chancetop-com.github.io/core-ai/cn/desktop#chatgpt-plan)和 [Antigravity](https://chancetop-com.github.io/core-ai/cn/desktop#antigravity)，聊到一半也能换模型。
- **你决定它能自己做多少**：需要权限的操作会先问你，桌面端可以在三档权限之间切换。
- **看得到它做了什么**：桌面端在对话旁边显示文件改动，轨迹页列出每一步和耗时。
- **重启后接着干**：退出、更新或电脑重启时还没做完的桌面会话，会自己继续。
- **窗口和终端接着用**：两边读同一份会话，`core-ai-cli --continue` 可以从桌面端停下的地方继续。
- **不只是文件和命令**：桌面端自带浏览器、终端和定时任务；开启后能操作本机应用，登录 Server 后能生成图片和视频。
- **可以扩展**：支持 MCP 服务、技能、子 Agent 和 Hook。

**和团队一起（Server）**

- **先草稿，后发布**：改动在发布之后，其他人才会用到。
- **发布前先评测**：用固定的数据集给 Agent 打分，和基线对比。
- **调用前先审批**：MCP 和 API 工具可以等人同意后再执行。
- **从多个入口启动**：网页对话、Slack、Telegram、定时、Webhook 和 REST API。
- **在画布上编排工作流**：把 Agent、HTTP、代码、分支和人工审批连成流程。
- **每次运行都可追踪**：能看到每一步的耗时、工具调用和 token 用量。
- **隔离执行**：命令和文件操作可以放进 Docker 或 Kubernetes 沙箱。

**在代码里（Java 框架）**

- **Java 方法就是工具**：加一个注解即可，有风险的方法可以要求先审批。
- **其他能力按需使用**：MCP、技能、记忆、上下文压缩，以及基于 Milvus 或 HNSWLib 的 RAG。

## 快速开始

### 桌面端

1. 在 [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true) 下载最新的 `desktop-v*` 版本：Mac 选 `.dmg`，Windows 选 `.exe`。
2. 安装并打开。macOS 版已经过 Apple 公证；Windows 安装包还没有签名，第一次打开需要[手动放行](https://chancetop-com.github.io/core-ai/cn/desktop#install)。
3. 在 **Settings → Models & Gateway** 里添加模型密钥或连接 ChatGPT 套餐，也可以点左下角的账号按钮登录 Server。
4. 点 **New chat**，说明要做的事。

### CLI

**1. 安装。** 发布包自带运行时，不需要 Java。macOS：

```sh
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-darwin.tar.gz | tar xz
chmod +x core-ai-cli-darwin
sudo mv core-ai-cli-darwin /usr/local/bin/core-ai-cli
core-ai-cli --version
```

<details>
<summary>Linux</summary>

```sh
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-linux.tar.gz | tar xz
chmod +x core-ai-cli-linux
sudo mv core-ai-cli-linux /usr/local/bin/core-ai-cli
core-ai-cli --version
```

</details>

<details>
<summary>Windows（PowerShell）</summary>

```powershell
mkdir "$env:USERPROFILE\bin" -Force
Invoke-WebRequest https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-windows.zip -OutFile core-ai-cli.zip
Expand-Archive core-ai-cli.zip -DestinationPath core-ai-cli -Force
Move-Item core-ai-cli\core-ai-cli-windows.exe "$env:USERPROFILE\bin\core-ai-cli.exe" -Force
# Add %USERPROFILE%\bin to your user PATH, then reopen the terminal
```

</details>

**2. 配置模型。** 把自己的密钥写入 `~/.core-ai/agent.properties`：

```properties
openai.api.base=https://api.openai.com/v1
openai.api.key=<你的密钥>
openai.model=<模型名>
```

如果团队已有 Server，也可以登录后直接使用它提供的模型：

```sh
core-ai-cli --login https://core-ai.example.com
```

**3. 启动。** 在项目目录里运行：

```sh
core-ai-cli                                  # 开始对话
core-ai-cli --continue                       # 继续最近一次会话
core-ai-cli --prompt "说明这个项目是做什么的"   # 运行一次后退出
```

### Server

以下步骤用 Docker Compose 在本机试用。

**1.** 获取文件，创建数据卷：

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
docker volume create core-ai_postgres-data
```

**2.** 新建 `docker-compose.override.local.yml`，填入自己的密码和加密密钥。不要提交这个文件：

```yaml
services:
  core-ai-server:
    environment:
      SYS_ADMIN_EMAIL: "you@example.com"
      SYS_ADMIN_PASSWORD: "<登录密码>"
      SYS_GATEWAY_SECRET_KEY: "<随机字符串>"
      SYS_SANDBOX_PROVIDER: "none"
```

`SYS_GATEWAY_SECRET_KEY` 用来加密你保存的模型密钥，之后不要再改。`none` 表示先不启用沙箱，需要时再[开启](https://chancetop-com.github.io/core-ai/cn/server#sandbox)。

**3.** 启动，数据表会自动创建：

```sh
docker compose -f docker-compose.local.yml -f docker-compose.override.local.yml up -d
```

**4.** 打开 `https://localhost:8443`，接受自签名证书并登录。在 **Gateway** 里添加服务商和模型，然后[创建第一个 Agent](https://chancetop-com.github.io/core-ai/cn/server#first-agent)。

给团队正式部署之前，先看[上线前检查](https://chancetop-com.github.io/core-ai/cn/server#production)。

### Java 框架

在 `build.gradle.kts` 里加入仓库和依赖，其中工具注解来自 `core-ai-api`：

```kotlin
repositories {
    mavenCentral()
    maven("https://neowu.github.io/maven-repo/")
    maven("https://chancetop-com.github.io/maven-repo/")
}

dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
    implementation("com.chancetop:core-ai-api:1.4.0-SNAPSHOT")
}
```

给方法加上注解，它就成了工具，再交给 Agent 使用：

```java
import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.tool.function.CoreAiMethod;
import ai.core.api.tool.function.CoreAiParameter;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.tool.function.Functions;

public class OrderAgent {
    public static void main(String[] args) {
        var model = System.getenv("LLM_MODEL");
        // Works with any OpenAI-compatible service, for example https://api.openai.com/v1
        var provider = new LiteLLMProvider(new LLMProviderConfig(model, 0.7, null),
            System.getenv("LLM_BASE_URL"), System.getenv("LLM_API_KEY"));
        var agent = Agent.builder()
            .name("order-agent")
            .llmProvider(provider)
            .model(model)
            .toolCalls(Functions.from(new OrderTools()))
            .build();
        System.out.println(agent.run("Where is order A-1042?", ExecutionContext.empty()));
    }

    public static class OrderTools {
        @CoreAiMethod(name = "find_order", description = "Find an order by its number. Returns status and delivery date.")
        public String findOrder(@CoreAiParameter(name = "order_id", description = "Order number, for example A-1042") String orderId) {
            return orderId + ": shipped, arrives on Friday";
        }
    }
}
```

还没有模型密钥？先跑[离线示例](https://chancetop-com.github.io/core-ai/cn/framework#offline-agent)。

## 整体结构

```mermaid
flowchart TB
    desktop["桌面端"] --> cli["CLI<br/>（也是桌面端的引擎）"]
    clients["网页控制台、REST API、<br/>Slack、Telegram"] --> server["Server"]
    cli -. "登录后使用团队的<br/>模型、工具和 Agent" .-> server
    cli --> framework["Java 框架"]
    server --> framework
    app["你的 Java 应用"] --> framework
```

CLI、Server 和你自己的应用都用同一套 Java 框架运行 Agent。桌面端内置 CLI 引擎，两者共用 `~/.core-ai` 里的会话和配置。

| 目录 | 内容 |
| --- | --- |
| [`core-ai`](core-ai) | 框架：Agent、模型服务商、工具、记忆、压缩和 RAG |
| [`core-ai-api`](core-ai-api) | 接口定义和共用的数据类型 |
| [`core-ai-cli`](core-ai-cli) | 终端程序，也是桌面端的引擎 |
| [`core-ai-desktop`](core-ai-desktop) | Electron 桌面端 |
| [`core-ai-server`](core-ai-server) | 服务端：会话、运行、触发器、权限和调用链 |
| [`core-ai-frontend`](core-ai-frontend) | Server 的网页控制台 |
| [`core-ai-sandbox-runtime`](core-ai-sandbox-runtime) | 在沙箱里执行命令和文件操作的程序 |
| [`sdk`](sdk) | 向量库、技能脚本 SDK 和桌面端插件 SDK |

## 从源码构建

需要 JDK 25，仓库自带 Gradle Wrapper。Windows PowerShell 使用 `.\gradlew.bat`。

| 任务 | 命令 | 还需要 |
| --- | --- | --- |
| 运行 CLI | `./gradlew :core-ai-cli:run --args='--help'` | |
| 编译原生 CLI | `./gradlew :core-ai-cli:nativeCompile` | GraalVM JDK 25 |
| 运行 Server | `./gradlew :core-ai-server:run` | PostgreSQL 16，见 [Server 说明](core-ai-server/README.md) |
| 构建网页控制台 | 在 `core-ai-frontend/` 运行 `npm install --legacy-peer-deps && npm run build` | Node.js 22 |
| 构建桌面端 | 见[桌面端说明](core-ai-desktop/README.md) | Node.js 22 |
| 运行测试 | `./gradlew test` | |

## 文档

- **入门**：[快速开始](https://chancetop-com.github.io/core-ai/cn/quickstart) · [概览](https://chancetop-com.github.io/core-ai/cn/overview) · [CLI 排障](https://chancetop-com.github.io/core-ai/cn/cli-troubleshooting)
- **开发**：[框架教程](https://chancetop-com.github.io/core-ai/cn/tutorials) · [API 参考](https://chancetop-com.github.io/core-ai/cn/api) · [架构](https://chancetop-com.github.io/core-ai/cn/tutorial-architecture)
- **扩展**：[技能](https://chancetop-com.github.io/core-ai/skills/)，可以装到桌面端、CLI、Claude Code 和 Codex

## 贡献

- **反馈问题**：在 [Issues](https://github.com/chancetop-com/core-ai/issues) 里写明版本、复现步骤和报错，提交前去掉密钥和个人信息。
- **修改代码**：遵循 [AGENTS.md](AGENTS.md)，并运行所改模块的检查。
- **修改文档**：在 `docs/` 里运行 `npm ci`、`npm run build` 和 `npm run check:links`，需要 Node.js 20 和 Python 3。

提交 PR 时，请说明验证了哪些内容。

## 许可

本项目采用 [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)（SPDX 标识：`LicenseRef-MITNC-1.0`）发布。该协议是基于 MIT 衍生的源代码可用（Source-Available）许可，对除 Anthropic, PBC 及其关联方、代表其行事的人员、爬虫、训练/评测管线、产品和内部研究模型之外的所有主体授予宽松的 MIT 风格权限，详见 [LICENSE](LICENSE)。

第三方组件与随仓库分发的上游技能（如 `browser-use`、`gui-automation`、`ocg`）继续沿用各自原有的开源协议，详见对应目录的 `SOURCE.md` / `LICENSE` 文件。
