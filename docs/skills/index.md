---
description: 可以直接安装的技能：CLI 操作手册、浏览器、桌面操作、聊天软件，适用于 Core AI、Claude Code 和 Codex。
---

# 技能

<span class="legacy-anchor" id="skills-技能包"></span>
<span class="legacy-anchor" id="下载与安装"></span>
<span class="legacy-anchor" id="core-ai-desktop-内置技能"></span>
<span class="legacy-anchor" id="core-ai-cli-manual-—-core-ai-cli-操作手册"></span>
<span class="legacy-anchor" id="browser-use-—-浏览器自动化"></span>
<span class="legacy-anchor" id="gui-automation-—-computer-use"></span>
<span class="legacy-anchor" id="ocg-—-im-渠道-qq-微信-telegram-dingtalk-discord"></span>
<span class="legacy-anchor" id="其他技能包"></span>

技能教 Agent 完成某类任务。这里的技能可以装到桌面端、CLI，也可以装到 Claude Code、Codex 等工具里。想自己写一个，看[技能教程](/cn/tutorial-skills)。

## 有哪些技能 {#list}

| 技能 | 让 Agent 能够 | 还需要 | 下载 |
| --- | --- | --- | --- |
| [core-ai-cli-manual](#core-ai-cli-manual) | 正确使用 `core-ai-cli`，查找和调用 Server 资源 | `core-ai-cli` | [zip](/skills/core-ai-cli-manual.zip) |
| [browser-use](#browser-use) | 打开网页、点击、输入、截图 | `browser-use` | [zip](/skills/browser-use.zip) |
| [gui-automation](#gui-automation) | 操作本机应用 | `cua` | [zip](/skills/gui-automation.zip) |
| [ocg](#ocg) | 收发 QQ、微信、Telegram、钉钉、Discord 消息 | `ocg` | [zip](/skills/ocg.zip) |
| [core-ai-session-sample](#samples) | 参考 Python SDK 的完整示例 | Python | [zip](/skills/core-ai-session-sample.zip) |
| [session-probe](#samples) | 查看当前会话能用哪些工具和数据 | Python | [zip](/skills/session-probe.zip) |

## 安装 {#install}

**桌面端**已经内置前四个技能，不需要下载。浏览器、桌面操作和聊天软件，按 **Settings** 里的提示安装所需程序即可。

**其他工具**：下载 zip，解压到对应的目录。

| 工具 | 目录 |
| --- | --- |
| core-ai-cli | `~/.core-ai/skills/`，或项目里的 `.core-ai/skills/` |
| Claude Code | `~/.claude/skills/`，或项目里的 `.claude/skills/` |
| Codex | `~/.agents/skills/`，或项目里的 `.agents/skills/` |

以 Claude Code 为例：

::: code-group

```sh [macOS / Linux]
curl -LO https://chancetop-com.github.io/core-ai/skills/core-ai-cli-manual.zip
unzip core-ai-cli-manual.zip -d ~/.claude/skills/
```

```powershell [Windows]
Invoke-WebRequest https://chancetop-com.github.io/core-ai/skills/core-ai-cli-manual.zip -OutFile core-ai-cli-manual.zip
Expand-Archive core-ai-cli-manual.zip -DestinationPath "$env:USERPROFILE\.claude\skills"
```

:::

Codex 也可以直接从 GitHub 安装，在会话里输入：

```text
$skill-installer install https://github.com/chancetop-com/core-ai/tree/master/docs/skills/core-ai-cli-manual
```

需要在脚本里核对版本和内容时，读取 [manifest.json](https://chancetop-com.github.io/core-ai/skills/manifest.json)。

## core-ai-cli-manual {#core-ai-cli-manual}

`core-ai-cli` 的完整操作手册（英文），人和 Agent 都可以读。

| 页面 | 内容 |
| --- | --- |
| [手册主页](/skills/core-ai-cli-manual/SKILL) | 安装、升级和配置文件一览 |
| [调用 Server 资源](/skills/core-ai-cli-manual/references/hub) | 查找、查看、调用的步骤，退出码，Python SDK |
| [全部配置项](/skills/core-ai-cli-manual/references/agent-properties) | `agent.properties` 每一项的说明和默认值 |
| [运行模式和命令](/skills/core-ai-cli-manual/references/cli-modes) | 启动参数、会话命令、自定义 Agent |
| [Hooks](/skills/core-ai-cli-manual/references/hooks) | 在特定时机运行脚本 |
| [本地 MCP](/skills/core-ai-cli-manual/references/mcp) | 添加 MCP 服务 |
| [记忆](/skills/core-ai-cli-manual/references/memory) | 保存位置和设置 |
| [模型服务商](/skills/core-ai-cli-manual/references/providers) | 各服务商的配置示例 |

来源和许可：[SOURCE](/skills/core-ai-cli-manual/SOURCE)

## browser-use {#browser-use}

直接控制浏览器，完成打开页面、点击、输入、读取内容和截图。在桌面端里，它操作的是应用内嵌的浏览器。

先安装依赖的程序：

```sh
uv tool install browser-use
```

[使用说明](/skills/browser-use/SKILL)，[来源和许可](/skills/browser-use/SOURCE)

## gui-automation {#gui-automation}

截图、点击、输入、拖拽和管理窗口，用于没有命令行也没有网页的软件。

桌面端在 **Settings → MCP & Tools → Computer use** 里一次完成安装和系统授权。其他工具需要自己安装 `cua`。

[使用说明](/skills/gui-automation/SKILL)，[命令参考](/skills/gui-automation/references/command-reference)，[来源和许可](/skills/gui-automation/SOURCE)

## ocg {#ocg}

让 Agent 读取聊天软件的消息并回复。账号信息和扫码登录都在你自己的电脑上完成。

```sh
npm install -g openclaw-channel-gateway
ocg doctor
```

微信还需要 `@tencent-weixin/openclaw-weixin` 插件，并扫码登录。

[使用说明](/skills/ocg/SKILL)，[来源和许可](/skills/ocg/SOURCE)

## 示例技能 {#samples}

写自己的技能时可以参考：

- [core-ai-session-sample](/skills/core-ai-session-sample/SKILL)：同一个 Python 脚本，既能在本机运行，也能在 Server 沙箱里运行
- [session-probe](/skills/session-probe/SKILL)：列出当前会话的身份、可用工具和数据集
