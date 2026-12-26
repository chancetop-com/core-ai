---
description: 安装 core-ai-cli，配置模型，在终端和脚本里使用 Agent，并调用 Server 上的资源。
---

# CLI

<span class="legacy-anchor" id="cli-上手"></span>
<span class="legacy-anchor" id="查询与阅读-spaces-ls-grep-read"></span>
<span class="legacy-anchor" id="提交局部修改提案-propose"></span>
<span class="legacy-anchor" id="同步本地文档到知识库-sync"></span>
<span class="legacy-anchor" id="更多操作"></span>

`core-ai-cli` 是终端里的 Agent。它可以陪你对话，可以在脚本里执行一次就退出，也可以替其他工具调用 Server 上的资源。

<span class="legacy-anchor" id="安装与确认"></span>

## 安装 {#install}

发布包自带运行时，不需要 Java。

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

确认安装成功：

```sh
core-ai-cli --version
```

找不到命令，或者版本不对，见[排障](cli-troubleshooting.md)。

## 配置模型 {#configure-model}

二选一。两个都没有配置时，CLI 启动后会引导你登录 Server。

### 登录 Server {#login}

```sh
core-ai-cli --login https://core-ai.example.com
```

按提示在浏览器里授权，或者粘贴 API key。登录后，对话直接使用 Server 提供的模型，也能[调用 Server 上的资源](#connect-server)。

<span class="legacy-anchor" id="独立模型与工作区"></span>

### 使用自己的密钥 {#own-key}

创建 `~/.core-ai/agent.properties`，按你的服务商填写：

::: code-group

```properties [OpenAI 兼容]
openai.api.base=https://api.openai.com/v1
openai.api.key=<你的密钥>
openai.model=<模型名>
```

```properties [DeepSeek]
deepseek.api.key=<你的密钥>
deepseek.model=deepseek-chat
```

```properties [OpenRouter]
openrouter.api.key=<你的密钥>
openrouter.model=<模型名>
```

```properties [Azure OpenAI]
azure.api.base=<资源地址>
azure.api.key=<你的密钥>
azure.model=<部署名>
```

```properties [LiteLLM]
litellm.api.base=http://localhost:4000
litellm.api.key=<你的密钥>
litellm.model=<模型名>
```

:::

之后想增加服务商或切换模型，在会话里输入 `/model`。通过 `/model` 和桌面端设置添加的服务商，保存在 `~/.core-ai/llm-providers.json`。

## 开始和恢复会话 {#sessions}

在项目目录里启动，CLI 会把当前目录作为工作区：

```sh
cd my-project
core-ai-cli
```

```sh
core-ai-cli --continue                          # 继续最近一次会话
core-ai-cli --resume                            # 从最近的会话里选一个
core-ai-cli --resume cli-20261225-150533-ta4a   # 继续指定的会话
core-ai-cli --continue --fork                   # 从最近一次会话分出新会话，原会话不变
```

会话保存在 `~/.core-ai/sessions/`，和桌面端共用。

需要授权的动作会先问你。子 agent 也会询问：每个问题都写明是哪个子 agent，多个问题逐个出现。如果正在输入时弹出询问，回答后会恢复你已输入的文字。拒绝子 agent 后，它会跳过这个动作，做完其余的事，并说明漏了什么；拒绝主 agent 则结束这一轮。`--dangerously-skip-permissions` 会跳过所有询问，只在隔离环境里使用。

## 会话里的命令 {#commands}

输入 `/` 会弹出命令列表。常用的有：

| 命令 | 作用 |
| --- | --- |
| `/help` | 查看全部命令 |
| `/model` | 选择模型，或添加服务商 |
| `/thinking` | 调整当前模型的思考强度，和桌面端共用 |
| `/compact` | 压缩较早的消息，腾出上下文 |
| `/undo` | 撤回上一条消息和它的回复 |
| `/resume` | 切换到之前的会话 |
| `/stats` | 查看 token 用量 |
| `/export` | 把会话导出为 Markdown |
| `/init` | 创建项目说明 `.core-ai/AGENTS.md` |
| `/exit` | 退出 |

## 给项目加上说明和工具 {#project-files}

这些文件放在项目的 `.core-ai/` 目录里，只对这个项目生效：

| 文件 | 用途 |
| --- | --- |
| `AGENTS.md` | 告诉 Agent 这个项目的约定，每次会话都会读取 |
| `agent.properties` | 覆盖全局配置 |
| `MCP.json` | 添加本地 MCP 服务 |
| `skills/` | 项目专用的技能 |
| `agents/` | 自定义子 Agent |
| `hooks.json` | 在特定时机运行脚本 |

例如，添加一个 MCP 服务：

```json
{
  "playwright": {
    "command": "npx",
    "args": ["@playwright/mcp@latest", "--isolated"]
  }
}
```

重新启动后，用 `/mcp` 查看连接状态。

## 在脚本里使用 {#headless}

`--prompt` 执行一次就退出：

```sh
core-ai-cli --prompt "总结 CHANGELOG.md 里最近一个版本的改动"
```

如果命令不在终端里运行、没有人能回答，需要授权的动作会被拒绝，并在输出里说明。把脚本要用的工具写进 `.core-ai/tool-permissions.json`。

和 `--continue` 一起用，可以接着上一次的上下文：

```sh
core-ai-cli --continue --prompt "再翻译成英文"
```

给运行加上限制，避免超出预算：

```sh
core-ai-cli --time-limit-seconds 300 --cost-budget-usd 0.5 --prompt "跑一遍测试并修复失败项"
```

## 接入编辑器 {#acp}

支持 [Agent Client Protocol](https://agentclientprotocol.com) 的编辑器，可以把启动命令设为：

```sh
core-ai-cli --acp-agent
```

编辑器里的会话也会出现在终端和 Desktop 里，可以在那边接着聊。想在编辑器里继续之前的会话，先新建一个会话，再输入 `/resume <会话 ID>`：接着聊的是一份副本，原来的会话保持不变。

<span class="legacy-anchor" id="连接-server"></span>

## 调用 Server 上的资源 {#connect-server}

登录后，不启动会话也能查找和调用 Server 上的工具。Claude Code、Codex 和 CI 也可以这样使用。

按这个顺序操作，不要猜名称：

```sh
# 1. 查找
core-ai-cli mcp search "订单" --json

# 2. 查看参数
core-ai-cli mcp describe <server>/<tool> --json

# 3. 调用
core-ai-cli mcp call <server>/<tool> --args-file args.json --json
```

其他资源用法相似：

| 命令 | 资源 |
| --- | --- |
| `catalog` | 一次列出你能用的工具、接口、Agent 和知识空间 |
| `mcp` | MCP 工具 |
| `api-tool` | 已注册的 HTTP 接口 |
| `agent` | Server 上的 Agent |
| `skill` | 技能，可以下载到本地 |
| `knowledge` | 知识空间 |
| `dataset`、`report` | 数据集和报告 |

把任务交给 Server 上的 Agent，并附上本地文件：

```sh
core-ai-cli agent run "周报助手" --task "根据附件写本周小结" --attach-file notes.md
```

任务超过等待时间不会中断，它仍在 Server 上运行。

命令的退出码可以用来判断结果：

| 退出码 | 含义 | 怎么处理 |
| --- | --- | --- |
| 0 | 成功 | |
| 1 | 工具执行失败，或 Server 出错 | 查看返回的错误信息 |
| 2 | 命令或参数有误 | 对照 `--help` 检查 |
| 3 | 没有登录，或登录失效 | 重新 `--login` |
| 4 | 没有权限 | 联系管理员授权 |
| 5 | 资源不存在 | 重新 `search`，确认名称 |
| 6 | 等待超时 | Agent 任务可能还在运行，先查状态 |
| 7 | Agent 在等你回复 | 用 `agent reply` 回答 |

<span class="legacy-anchor" id="知识库查询、阅读与同步"></span>

## 读写知识空间 {#knowledge}

需要空间允许 CLI 访问，并且你有对应权限。

```sh
core-ai-cli knowledge spaces                                      # 你能访问的空间
core-ai-cli knowledge ls "Engineering Handbook"                   # 目录
core-ai-cli knowledge grep "Engineering Handbook" "订单 退款"      # 搜索
core-ai-cli knowledge read "Engineering Handbook" /processes/order-refund.md
```

**修改文档**：提交的是提案，由空间编辑者审批后生效。

```sh
core-ai-cli knowledge propose "Biz Processes" --mode append --doc /processes/order-refund.md \
  --base-version 3 --new-text "- 节假日退款顺延至下一工作日" --reason "补充节假日规则"
```

**同步整个目录**：把本地或 Git 仓库里的 Markdown 镜像成只读文档，适合放进 CI。先用 `--dry-run` 查看会发生什么。

```sh
core-ai-cli knowledge sync "Engineering Handbook" ./docs --prefix /eng/ \
  --source-url-base https://github.com/org/repo/blob/main/docs/ \
  --source-version "$(git log -1 --format=%ct)" --source-ref "git:$(git rev-parse --short HEAD)" --prune
```

`--prune` 会归档本地已经删除的文档。`--source-version` 必须越来越大，否则旧内容会被跳过。

## 升级 {#upgrade}

```sh
core-ai-cli --upgrade
```

新版本装到当前程序所在的目录；那里不能写入时，装到 `~/.core-ai/bin/`，记得把它加入 PATH。

## 接下来

- [CLI 排障](cli-troubleshooting.md)
- [完整操作手册（英文）](/skills/core-ai-cli-manual/SKILL)：全部配置项、hooks、记忆和 MCP
- [给 CLI 编写技能](tutorial-skills.md)
