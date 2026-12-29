---
description: 用桌面端、CLI、Server 或 Java 框架，在几分钟内跑通第一个 Agent。
---

# 快速开始

<span class="legacy-anchor" id="下一步"></span>

Core AI 有四种用法，彼此独立。选一种开始，以后可以随时加上其他几种。

| 你想做什么 | 用这个 | 要准备什么 |
| --- | --- | --- |
| 在图形界面里让 Agent 干活 | [桌面端](#desktop) | Apple 芯片的 Mac 或 Windows x64 |
| 在终端或脚本里使用 Agent | [CLI](#cli) | macOS、Linux 或 Windows |
| 给团队提供 Agent 和工具 | [Server](#server) | 团队的服务地址，或者 Docker |
| 在 Java 应用里加入 Agent | [Java 框架](#java) | JDK 25 |

桌面端和 CLI 都需要一个模型来源：可以用自己的模型密钥，也可以登录团队的 Server，直接用它提供的模型。

## 桌面端 {#desktop}

1. 在 [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true) 下载最新的 `desktop-v*` 版本：Mac 选 `.dmg`，Windows 选 `.exe`。
2. 安装并打开。macOS 版已经过 Apple 公证；Windows 安装包还没有签名，第一次打开需要[手动放行](desktop.md#install)。
3. 打开 **Settings → Models & Gateway** 添加模型密钥或连接 ChatGPT 套餐，也可以点左下角的账号按钮登录 Server。
4. 点 **New chat**，输入第一条消息。

想先试试效果，可以让它"列出这个文件夹里的文件，并说明每个文件的用途"。

继续看：[桌面端指南](desktop.md)

<span class="legacy-anchor" id="_1-检查本地入口"></span>

## CLI {#cli}

下载并安装：

::: code-group

```sh [macOS]
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-darwin.tar.gz | tar xz
chmod +x core-ai-cli-darwin
sudo mv core-ai-cli-darwin /usr/local/bin/core-ai-cli
```

```sh [Linux]
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-linux.tar.gz | tar xz
chmod +x core-ai-cli-linux
sudo mv core-ai-cli-linux /usr/local/bin/core-ai-cli
```

```powershell [Windows]
mkdir "$env:USERPROFILE\bin" -Force
Invoke-WebRequest https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-windows.zip -OutFile core-ai-cli.zip
Expand-Archive core-ai-cli.zip -DestinationPath core-ai-cli -Force
Move-Item core-ai-cli\core-ai-cli-windows.exe "$env:USERPROFILE\bin\core-ai-cli.exe" -Force
# 把 %USERPROFILE%\bin 加入用户 PATH，然后重开终端
```

:::

看到版本号，就说明装好了：

```sh
core-ai-cli --version
```

然后[配置模型](cli.md#configure-model)，进入项目目录开始对话：

```sh
cd my-project
core-ai-cli
```

继续看：[CLI 指南](cli.md)

<span class="legacy-anchor" id="_3-接入自己的测试环境"></span>

## Server {#server}

**团队已经有 Server**：向管理员要服务地址和账号，用浏览器登录，然后在 **Chat** 里选一个 Agent 开始对话。

**想自己部署**：仓库里有 Compose 文件，会一起启动 PostgreSQL 和 Server。步骤见 [Server 指南](server.md#deploy)。

<span class="legacy-anchor" id="_2-运行离线演示"></span>

## Java 框架 {#java}

[框架指南](framework.md)里有一个完整的示例，复制即可运行。它不需要密钥，也不联网，运行后会看到：

```text
result: Hello from an offline agent
status: COMPLETED
```

看懂这个例子之后，换成真实模型只需要改一处。

## 接下来

- 遇到安装或启动问题：[CLI 排障](cli-troubleshooting.md)
- 想先弄清四个部分的关系：[概览](overview.md)
- 想按主题学习框架：[教程](tutorials.md)
