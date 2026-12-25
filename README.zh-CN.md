<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="./assets/core-ai-logo-v5-symbol-c-wordmark-dark.svg">
    <img src="./assets/core-ai-logo-v5-symbol-c-wordmark.svg" alt="core-ai" width="640">
  </picture>
</p>

<div align="center">

[![Java Source](https://img.shields.io/badge/Java%20source-25-blue.svg)](https://www.oracle.com/java/)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)
[![Documentation](https://img.shields.io/badge/Documentation-Available-brightgreen.svg)](https://chancetop-com.github.io/core-ai/cn/)
[![GitHub Stars](https://img.shields.io/github/stars/chancetop-com/core-ai?style=social)](https://github.com/chancetop-com/core-ai)

[English](README.md) | [中文](README.zh-CN.md)

</div>

# Core AI

## 中文官网

**[访问 Core AI 中文官网 →](https://chancetop-com.github.io/core-ai/cn/)** · [English documentation](https://chancetop-com.github.io/core-ai/en/)

Core AI 让你在桌面、终端、团队服务和 Java 应用里使用同一套 Agent 能力。

## 选择入口

| 部分 | 用途 | 开始阅读 |
| --- | --- | --- |
| **桌面端** | 在图形界面里运行本地 Agent：内嵌浏览器、产物预览、定时任务（预览版） | [桌面端指南](https://chancetop-com.github.io/core-ai/cn/desktop) |
| **CLI** | 在终端和脚本里使用 Agent，接入编辑器，调用 Server 上的资源 | [CLI 指南](https://chancetop-com.github.io/core-ai/cn/cli) |
| **Server** | 团队共用的 Agent 平台：管理 Agent、工具、技能和工作流，查看调用链 | [Server 指南](https://chancetop-com.github.io/core-ai/cn/server) |
| **Java 框架** | 在自己的 Java 应用里构建 Agent | [框架指南](https://chancetop-com.github.io/core-ai/cn/framework) |

四个部分可以单独使用。桌面端内置 CLI 引擎，两者共用 `~/.core-ai` 里的会话和配置；CLI 和 Server 都建立在 Java 框架上。

![桌面端：会话、对话与工作区](./docs/imgs/desktop/desktop-chat-cn.png)

## 快速开始

### 桌面端

在 [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true) 下载最新的 `desktop-v*` 版本，支持 Apple 芯片的 Mac 和 Windows x64。预览包还没有正式签名，第一次打开需要[手动放行](https://chancetop-com.github.io/core-ai/cn/desktop#install)。

### CLI

macOS：

```sh
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-darwin.tar.gz | tar xz
chmod +x core-ai-cli-darwin
sudo mv core-ai-cli-darwin /usr/local/bin/core-ai-cli
core-ai-cli --version
```

Linux 把文件名里的 `darwin` 换成 `linux`。Windows 见[安装步骤](https://chancetop-com.github.io/core-ai/cn/cli#install)。发布包自带运行时，不需要 Java。

接着配置模型，二选一：

```sh
# 登录团队的 Server，使用它提供的模型
core-ai-cli --login https://core-ai.example.com
```

```properties
# 或者使用自己的密钥，写入 ~/.core-ai/agent.properties
openai.api.base=https://api.openai.com/v1
openai.api.key=<你的密钥>
openai.model=<模型名>
```

在项目目录里运行 `core-ai-cli`，开始对话。

### Server

用 Compose 在本机试用，需要 Docker：

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
docker volume create core-ai_postgres-data
docker volume create core-ai_redis-data
```

启动之前，先按[部署步骤](https://chancetop-com.github.io/core-ai/cn/server#deploy)设置管理员密码和加密密钥。数据表会在启动时自动创建。

### Java 框架

需要 JDK 25。在 Gradle 项目里加入仓库和依赖：

```kotlin
repositories {
    mavenCentral()
    maven("https://neowu.github.io/maven-repo/")
    maven("https://chancetop-com.github.io/maven-repo/")
}

dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
}
```

然后运行[离线示例](https://chancetop-com.github.io/core-ai/cn/framework#offline-agent)，不需要密钥。

## 从源码运行

需要 JDK 25，使用仓库自带的 Gradle Wrapper：

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
./gradlew :core-ai-cli:run --args='--help'
```

| 任务 | 命令 | 还需要 |
| --- | --- | --- |
| 编译原生 CLI | `./gradlew :core-ai-cli:nativeCompile` | GraalVM JDK 25 |
| 运行 Server | `./gradlew :core-ai-server:run` | PostgreSQL、Redis，见 [Server 说明](core-ai-server/README.md) |
| 构建 Server 网页 | 在 `core-ai-frontend/` 运行 `npm install --legacy-peer-deps` 和 `npm run build` | Node.js 22 |
| 构建桌面端 | 见[桌面端说明](core-ai-desktop/README.md) | Node.js |

Windows PowerShell 使用 `.\gradlew.bat`。

## 文档

- [快速开始](https://chancetop-com.github.io/core-ai/cn/quickstart)
- [教程](https://chancetop-com.github.io/core-ai/cn/tutorials)：用 Java 框架构建 Agent
- [技能](https://chancetop-com.github.io/core-ai/skills/)：可以装到桌面端、CLI、Claude Code 和 Codex
- [API 参考](https://chancetop-com.github.io/core-ai/cn/api)
- [CLI 排障](https://chancetop-com.github.io/core-ai/cn/cli-troubleshooting)

## 贡献

通过 [Issues](https://github.com/chancetop-com/core-ai/issues)提交版本、复现步骤与去敏错误。代码变更遵循 [AGENTS.md](AGENTS.md)，运行相关模块检查；文档变更可在 `docs/` 使用 `npm ci`、`npm run build` 和 `npm run check:links`（当前文档 CI 使用 Node 20 与 Python 3）。请附上验证范围。

## 许可

本项目采用 [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)（SPDX 标识：`LicenseRef-MITNC-1.0`）发布。该协议是基于 MIT 衍生的源代码可用（Source-Available）许可，对除 Anthropic, PBC 及其关联方、代表其行事的人员、爬虫、训练/评测管线、产品和内部研究模型之外的所有主体授予宽松的 MIT 风格权限，详见 [LICENSE](LICENSE)。

第三方组件与随仓库分发的上游技能（如 `browser-use`、`gui-automation`、`ocg`）继续沿用各自原有的开源协议，详见对应目录的 `SOURCE.md` / `LICENSE` 文件。
