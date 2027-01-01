---
description: 安装 Core AI 桌面端，配置模型，使用浏览器、定时任务和 Computer use。
---

# 桌面端

<span class="legacy-anchor" id="桌面端上手"></span>
<span class="legacy-anchor" id="验证范围"></span>

在窗口里运行本地 Agent：它能读写文件、运行命令、操作网页，生成的文件可以直接在旁边预览。安装包自带 CLI 引擎，不需要另外安装。

想先看看效果：[观看 54 秒演示](/cn/#film)。

![桌面端：左侧是项目，中间是对话，右侧是 Changes 面板](../imgs/desktop/desktop-chat-cn.png)

<span class="legacy-anchor" id="下载与首次运行"></span>

## 安装 {#install}

在 [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true) 下载最新的 `desktop-v*` 版本。

| 系统 | 下载 |
| --- | --- |
| macOS（Apple 芯片） | `core-ai-desktop-mac-arm64.dmg` |
| Windows x64 | `core-ai-desktop-win-x64.exe` |

macOS 版已经签名并通过 Apple 公证，第一次打开时只需要确认一下。

::: warning Windows 第一次打开需要手动放行
Windows 安装包还没有签名。出现 SmartScreen 提示时，点"更多信息"，再点"仍要运行"。
:::

## 配置模型 {#configure-model}

选一种，也可以都配：

- **用自己的密钥**：打开 **Settings → Models & Gateway**，添加服务商、密钥和模型。密钥保存在本机的 `~/.core-ai/llm-providers.json`。
- **用团队的模型**：点左下角的账号按钮登录 Server，直接选它提供的模型。
- **用 ChatGPT 套餐**：见下面的说明。
- **用 Antigravity**：对话交给本机的 Antigravity CLI 完成，见下面的说明。

对话框下方的按钮显示当前的模型和思考强度，点开可以随时切换，对话进行到一半也可以。最近用过的几个模型排在最前面，其余的按来源收在下面，也可以直接输入名字搜索。这里的选择只影响当前对话。

新对话默认用哪个模型，在 **Settings → Models & Gateway → Default model** 里选；在新对话里换模型时，也可以直接点提示里的 **Use for new chats**。从手机发起的对话和 CLI 也用这个模型。

菜单底部的 **Thinking** 控制模型思考多少。每个模型只列自己支持的档位，并记住你上次的选择，对用到它的所有对话生效。**Default** 表示由模型自己决定。

### 使用 ChatGPT 套餐 {#chatgpt-plan}

有 ChatGPT 套餐的话，不需要 API key 也能用它包含的模型：

1. 打开 **Settings → Models & Gateway**，点 **Continue with ChatGPT**。
2. 在浏览器里登录，并允许 core-ai 使用你的套餐。
3. 回到桌面端，在对话框下方选套餐里的模型。

用这些模型时，对话框下方会显示 **Using ChatGPT plan**。用量计入你的 ChatGPT 套餐，点 **Manage usage** 可以查看，也可以给 core-ai 单独设上限。达到上限时对话会停下来提示，不会改用别的付费方式。

- 这是单独的授权，和 Codex 的登录无关，Codex 登录过也要再授权一次。
- 登录凭据保存在本机的 `~/.core-ai/chatgpt-plan.json`，只发给 OpenAI。点 **Sign out** 会同时结束这次授权。
- 想换账号，点 **Add account**。
- 登录失效后，卡片会提示重新登录。不想再用的话，点 **Remove** 去掉这个连接。
- 部分账号、工作区或地区可能不能用，由 OpenAI 决定。

### 在 Antigravity 里对话 {#antigravity}

有 Google 套餐并且装了 Antigravity CLI（`agy`）的话，可以在桌面端里直接用它对话：

1. 按 [Google 的说明](https://antigravity.google/docs/getting-started?tab=cli)安装 `agy`。
2. 打开 **Settings → Models & Gateway**，在 **Use Antigravity** 卡片上点 **Connect**。`agy` 还没登录时，会打开浏览器让你登录 Google，把页面最后显示的代码粘贴回来即可。
3. 在对话框下方的模型菜单里打开 **Antigravity**，选一个模型。

这和其他来源不同：Google 允许别的应用做 Antigravity 的界面，但不允许把它当成模型接口。所以这种对话由 `agy` 自己完成，用的是它的工具、设置和历史，桌面端负责显示过程和审批。

- 对话中途可以换到 Antigravity，也可以从它换到其他模型。双方都看得到之前说过的话，但看不到对方的工具调用过程。换到 Antigravity 时，这些话会随你的下一条消息一起发给它，很长的对话只发最近的部分。
- Skills、记忆、MCP、子代理、撤销、压缩和分支这些 core-ai 的功能，在这种对话里不可用。
- 用量计入你的 Google 套餐，剩余额度见 **Usage** 页面顶部的 **Plans**。额度用完时，对话会停下来，并显示恢复时间。
- `agy` 要运行命令或改文件时，照样在桌面端里审批。审批方式和已保存的规则同样有效。
- 项目自带 Antigravity 的 hooks、MCP 服务、插件或 agent 时，启动前会先问你，因为它们会直接在本机运行命令。选 **Always allow** 后，这些文件有变化才会再问。
- 桌面端不读取也不保存 Google 的登录凭据。点 **Disconnect** 只是从桌面端移除；要退出 Antigravity 本身，在终端运行 `agy logout`。
- 可以把它设为新对话的默认。手机发起的对话和 CLI 不能用它，所以这时还要在 **Everything else uses** 里选一个模型。
- 同一个模型有多个思考强度时，菜单里只列一次，在 **Thinking** 里选强度。

<span class="legacy-anchor" id="界面要点"></span>

## 开始第一个会话 {#first-session}

1. 选一个文件夹作为工作区。不选也可以，会使用按日期创建的 `~/.core-ai/workspaces/<日期>`。
2. 点 **New chat**（<kbd>⌘N</kbd> / <kbd>Ctrl+N</kbd>），输入任务。
3. Agent 需要你同意时，对话里会出现审批条列出它要执行的动作（窗口在后台时会触发系统通知与任务栏/程序坞提醒）。你可以允许一次、在本次会话内允许（允许文件写入会同时覆盖本次会话内的新建与修改文件，但权限规则与钩子配置文件仍会询问）、始终允许，或者拒绝。子 agent 也会询问，回复结束后也可能出现；审批条会写明是哪个子 agent，多个请求逐个显示。拒绝子 agent，或者 5 分钟内没人回答时，它会跳过这个动作，做完其余的事，并说明漏了什么；拒绝主 agent（或 5 分钟审批超时）会结束这次回复并直接展示原因。

回复顶部的 **Thinking** 和 **Tool use** 可以展开，里面有每次工具调用的参数、耗时和结果。

::: tip 信任工作区
如果文件夹里带有 `.core-ai` 配置，桌面端会先问你是否信任它。这些配置可以让 Agent 执行命令，只信任你能控制的文件夹。
:::

## 控制权限 {#permissions}

对话框下方的 **Permissions** 决定哪些动作会停下来问你：

| 选项 | 效果 |
| --- | --- |
| **Ask** | 需要授权的动作都先问你 |
| **Workspace auto** | 工作区里的文件可以直接改；运行命令、写工作区以外的文件、改权限规则与钩子配置文件（`.core-ai/tool-permissions.json`、`.core-ai/hooks.json`），仍然先问你 |
| **Full access** | 全部直接执行，只适合你完全信任的任务 |

建议从 **Ask** 开始，熟悉之后换成 **Workspace auto**。

## 右侧面板 {#side-panel}

点右上角的面板按钮，在对话旁边打开 **Changes**、**Browser**、**Files** 或 **Terminal**。它们各占一个标签页，点 **+** 可以再开一个。每个会话记住自己打开的标签页。

### 查看改动 {#changes}

**Changes** 有两种视图：

- **Uncommitted**：当前文件夹里还没提交到 git 的全部改动，包括你自己改的。
- **This chat**：Agent 在这个会话里用文件工具改过的文件，提交之后也还在。通过 shell 命令改的文件不在这里，要到 Uncommitted 里看。

文件夹不是 git 仓库时，默认显示 This chat。这个面板只用来查看，不能撤销改动。

### 浏览文件 {#files}

**Files** 列出当前文件夹里的文件，可以按名字查找，预览代码、Markdown 和图片。点预览上方的 **Mention in chat**，会把文件路径加到输入框里。文件在这里是只读的。

对话里指向当前文件夹内文件的链接（`file:///…`、完整路径或相对路径）点开后也在这里预览；带行号后缀的链接（如 `#L120`）打开同一个文件。

### 使用终端 {#terminal}

**Terminal** 在当前文件夹里打开你自己的 shell。切换标签页、会话或关掉面板时，命令会继续运行；关闭终端的标签页或退出应用时，命令随之结束。

终端由你操作，Agent 看不到里面的内容。需要它处理某段输出时，复制到对话里。

## 使用浏览器 {#browser}

在右侧面板里点 **Browser** 打开内嵌浏览器。它是真实的 Chromium，支持多个标签页，可以登录网站。Agent 操作的就是你看到的页面，你随时可以接手。

本地对话里的网页链接也在这里打开，每次新开一个标签页。按住 <kbd>⌘</kbd>（Windows 和 Linux 上是 <kbd>Ctrl</kbd>）再点，会改用系统默认浏览器打开，适合你已经在那里登录过的网站。想每次都用系统默认浏览器，把 **Settings → General → Open chat links in** 改成 **Default browser**。Cloud 对话里的链接始终用系统默认浏览器打开。

## 查看产物 {#artifacts}

Agent 把文件作为结果交给你时，右侧会自动打开 **Artifacts** 面板。你可以在这里预览 Markdown、图片和视频，也可以在文件管理器中定位。

![产物面板：右侧预览 Agent 生成的 SUMMARY.md](../imgs/desktop/desktop-artifacts-cn.png)

以前的产物列在右侧面板的首页，点 **+** 就能看到。想预览的文件不在里面时，告诉 Agent"把 SUMMARY.md 作为产物提交"。

登录 Server 后，Agent 还能生成图片和视频，文件保存在工作区的 `.core-ai/media/`。

## 查看执行轨迹 {#trajectory}

想知道 Agent 按什么顺序做了什么、哪一步慢、哪一步失败，点会话标题旁的 **Trajectory**。每次输入、模型回复、工具调用和子 Agent 的调用各占一行，点一行可以看完整的参数和结果。

- 打开 **Duration**，上方时间轴会按实际耗时缩放，等待你批准的时间画成斜纹。
- **Turns**、**Calls**、**Subcalls** 折叠对应层级；点 **N failed** 跳到下一个失败的步骤。
- 带 `≈` 的模型耗时是根据前后间隔推算的，不是精确值。

目前只支持本地会话。

## 定时执行任务 {#scheduled-tasks}

直接在对话里说清楚时间和内容，例如"每个工作日 9 点整理昨天的构建结果"。已有的任务在 **Library → Scheduled tasks** 里查看。

默认情况下，打开应用时任务才会执行。要让它在关闭窗口后继续，到 **Settings → General** 打开 **Run in background to execute scheduled tasks**。

## 操作本机应用 {#computer-use}

Computer use 让 Agent 截图、点击和输入，适合没有命令行也没有网页的软件。它默认关闭，在 **Settings → MCP & Tools → Computer use** 按提示启用。没有启用时，模型不知道有这个能力。

## 接收聊天软件的消息 {#im-channels}

在 **Settings → Channels & Tasks** 连接 QQ、微信、Telegram、钉钉或 Discord。连接依赖本机运行的 OCG 服务，安装方法见[技能页](/skills/)。

从手机发来的任务在回复之前如果停在需要批准的操作上，几秒后聊天里会收到“正在等待桌面批准”的提示。批准要在电脑上完成，几分钟内没有处理会自动拒绝。提示不包含具体操作内容。回复之后，后台子 agent 再请求批准时只在桌面端显示。

## 查看用量 {#usage}

打开 **Library → Usage**，查看用掉的 token、请求次数、成功率和估算费用。

- **This computer**：本机所有会话，包括在终端里用 CLI 跑的。可以按项目拆分，最近的请求会列出状态和耗时，点一下就能打开对应会话。
  其中 **Models by source** 列出每个来源用过的每个模型：core-ai 的各个连接，以及本机的 Claude Code、Codex 和 Antigravity。后三个读自它们保存在本机的会话记录，只取模型名和 token 数。
- **Cloud account**：Server 为你的账号记录的用量，按天和按模型显示，需要登录。

页面顶部的 **Plans** 显示本机 Claude Code、Codex 和 Antigravity 订阅的剩余额度和重置时间，登录了哪个就显示哪个，一个都没有登录时不显示。数据由这些工具自己的命令行提供，桌面端不读取它们的登录凭据。

用 Server 模型的本地会话在两边都会出现，不要把两个数相加。费用是按模型单价估算的，不是账单。用 ChatGPT 套餐或 Antigravity 的请求只记 token，不计费用。

## 扩展能力 {#extend}

Skills、Hub、Plugins 和 Memory 都在侧边栏底部的 **Library** 里。

| 入口 | 用途 |
| --- | --- |
| **Skills** | 查看和管理技能。内置技能不需要登录 |
| **Hub** | 浏览 Server 上你能用的工具、Agent 和技能 |
| **Plugins** | 安装插件，增加页面和工具 |
| **Memory** | 查看 Agent 记住的偏好和项目知识 |
| **Settings → MCP & Tools** | 给当前工作区添加 MCP 服务 |

## 快捷键和外观 {#shortcuts}

| 操作 | macOS | Windows |
| --- | --- | --- |
| 新建对话 | <kbd>⌘N</kbd> | <kbd>Ctrl+N</kbd> |
| 搜索和命令 | <kbd>⌘K</kbd> | <kbd>Ctrl+K</kbd> |
| 显示或隐藏侧栏 | <kbd>⌘B</kbd> | <kbd>Ctrl+B</kbd> |
| 打开设置 | <kbd>⌘,</kbd> | <kbd>Ctrl+,</kbd> |
| 打开或关闭 Changes | <kbd>⇧⌘D</kbd> | <kbd>Ctrl+Shift+D</kbd> |
| 打开或关闭 Browser | <kbd>⇧⌘B</kbd> | <kbd>Ctrl+Shift+B</kbd> |
| 打开或关闭 Files | <kbd>⇧⌘F</kbd> | <kbd>Ctrl+Shift+F</kbd> |
| 打开或关闭 Terminal | <kbd>⌘J</kbd> | <kbd>Ctrl+J</kbd> |

光标在终端里时，<kbd>Ctrl</kbd> 组合键归 shell 使用，例如 <kbd>Ctrl+K</kbd> 不会打开搜索。

**Settings → Appearance** 里有 8 套主题，也可以跟随系统，或者给对话设置背景图。

## 更新和退出 {#updates}

应用默认在后台下载新版本，下载完成后问你是否安装。选择"稍后"的话，可以在 **Settings → About & Diagnostics** 里安装。

更新后第一次打开时，右下角会出现 **What’s new** 卡片，列出这次更新改了什么；一次跨了多个版本，会把中间各版本的内容一起列出来。以前各版本的更新内容在 **Settings → About & Diagnostics** 里。

关闭窗口后，应用仍在系统托盘里运行。要完全退出，使用托盘菜单。

### 重启后继续未完成的会话 {#continue-after-restart}

退出、更新、崩溃或电脑重启时仍在运行的会话，下次打开桌面端后会自动接着跑，不用先点开它。会话里会出现 **Continued after restart**，点开能看到 Agent 收到的说明。

- 只继续被打断的会话。你自己停止的、已经完成的，以及中断超过一天的都不会自动继续。
- 中断时正在执行的命令不会重放。Agent 会被告知结果未知，先检查现状再决定要不要重做。
- 需要你批准的操作，继续后会重新询问。会话不在屏幕上时，窗口右上方会出现提示，点它就能打开。
- 从手机发来的任务不走这里，由消息通道重新投递后再执行。发送太久、桌面端不再执行的消息不会继续。

不想自动继续，关闭 **Settings → General → Continue interrupted sessions**。打开被打断的会话，点 **Continue** 可以手动继续。

<span class="legacy-anchor" id="与-cli-的关系"></span>

## 和 CLI 一起用 {#with-cli}

桌面端和 CLI 共用会话、登录状态和模型配置。在桌面端做到一半的会话，可以到终端里继续：

```sh
cd <同一个工作区>
core-ai-cli --continue
```

反过来也一样，CLI 创建的会话会出现在桌面端的列表里。
