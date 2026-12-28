---
description: 解决 core-ai-cli 在 macOS、Linux 和 Windows 上安装、启动、登录和调用时的常见问题。
---

# CLI 排障

<span class="legacy-anchor" id="cli-跨平台排障"></span>

按你看到的现象查找。如果这里没有答案，带上版本号、系统和去掉密钥的报错，到 [GitHub Issues](https://github.com/chancetop-com/core-ai/issues) 反馈。

## 安装和启动 {#install}

### 找不到命令 {#command-not-found}

程序所在的目录不在 PATH 里。先确认系统能不能找到它：

::: code-group

```sh [macOS / Linux]
command -v core-ai-cli
```

```powershell [Windows]
Get-Command core-ai-cli -All
```

:::

没有输出时，把程序所在目录加入 PATH，然后重开终端。zsh 改 `~/.zshrc`，bash 改 `~/.bashrc`，Windows 改"用户环境变量"。

### 升级后还是旧版本 {#old-version}

电脑上有不止一份程序，PATH 里排在前面的是旧的那份。列出全部位置，删掉不用的：

::: code-group

```sh [macOS / Linux]
type -a core-ai-cli
```

```powershell [Windows]
Get-Command core-ai-cli -All
```

:::

### 启动后要求登录 Server {#login-prompt}

CLI 没有找到可用的模型配置。你可以登录 Server，也可以按 <kbd>Ctrl+C</kbd> 取消，然后[填写自己的密钥](cli.md#own-key)。

如果已经在桌面端配置过模型，仍然看到这个提示，说明 CLI 是 2.0.113 或更早的版本。运行 `core-ai-cli --upgrade` 升级后，它会直接使用桌面端的配置。

### 提示 `No model is configured` {#no-provider}

没有可用的模型，CLI 会列出配置方法，并以退出码 1 结束。[配置模型](cli.md#configure-model)后再运行。

在脚本和 CI 里，CLI 不会弹出登录提示，而是直接显示这段说明。运行前先写好 `~/.core-ai/agent.properties`，或者用 `core-ai-cli --login <地址>` 登录。

## macOS {#macos}

| 现象 | 处理 |
| --- | --- |
| `permission denied` | 运行 `chmod +x <程序路径>` |
| 系统提示无法验证开发者 | 确认文件来自官方 Releases，再到"系统设置 → 隐私与安全性"点"仍要打开" |
| `bad CPU type in executable` | 用 `uname -m` 和 `file <程序路径>` 对比架构。架构不一致时，[从源码构建](https://github.com/chancetop-com/core-ai#run-from-source) |

## Windows {#windows}

| 现象 | 处理 |
| --- | --- |
| 路径里有空格，无法启动 | 用调用运算符：`& 'C:\path with spaces\core-ai-cli.exe' --version` |
| 升级时提示文件被占用 | 退出所有正在运行的会话，再升级 |
| 配置没有生效 | 检查文件是不是被存成了 `agent.properties.txt`。正确位置是 `%USERPROFILE%\.core-ai\agent.properties` |
| hook 没有执行 | hooks 通过 `sh -c` 运行，需要 PATH 里有 `sh`，例如安装 Git for Windows 并把它的 `bin` 目录加入 PATH |
| 复制的多行命令报错 | 文档里的 `\` 续行是 bash 写法，PowerShell 请写成一行，或者用反引号续行 |

Agent 运行命令时，依次使用 `pwsh`、`powershell` 和 `cmd` 中第一个可用的，不需要安装 Bash。

<span class="legacy-anchor" id="两个系统都适用"></span>

## 登录和权限 {#login}

| 现象 | 处理 |
| --- | --- |
| `server is required` | 还没有登录。运行 `core-ai-cli --login <地址>` |
| 退出码 3 | 登录失效，重新登录 |
| 退出码 4 | 账号没有这个资源的权限，联系管理员 |
| `certificate of ... is not trusted` | 服务用的是自签名证书，见下面的说明 |

在 CI 里调用 Server 上的资源时，可以不登录，改用环境变量 `CORE_AI_SERVER` 和 `CORE_AI_API_KEY`。它们只对 `mcp`、`agent`、`skill` 这类命令有效，不能为 `--prompt` 提供模型。

### 连接自签名证书的 Server {#self-signed}

自己用 Docker 启动的 Server 用的是自签名证书，CLI 默认不接受。只对你自己的 Server 这样做：

- **登录时接受**：运行 `core-ai-cli --login https://localhost:8443`，CLI 发现证书不受信任时会问你，回答 `y` 后记住这个 Server。加 `--insecure` 可以跳过询问。以前登录过但一直报证书错误，重新登录一次即可。
- **写进配置**：不登录，或者模型网关也用自签名证书时，在 `~/.core-ai/agent.properties` 里列出主机名，或者设置环境变量 `TLS_INSECURE_HOSTS`。Server 用的是同一个环境变量。

```properties
# 只写主机名，不带 https:// 和端口；多个用逗号分隔，* 匹配任意字符
tls.insecure.hosts=localhost,192.168.1.*
```

其他主机的证书照常校验。项目目录里的 `.core-ai/agent.properties` 不能设置这一项，避免打开别人的项目时证书校验被关掉。

## 参数和编码 {#arguments}

### JSON 参数解析失败 {#json}

不同 shell 处理引号的方式不同。把参数写进文件最可靠：

```sh
core-ai-cli mcp call <server>/<tool> --args-file args.json --json
```

文件使用 UTF-8 编码。

### 配置里的中文变成乱码 {#encoding}

`agent.properties` 是 Java Properties 格式，中文写成 `\uXXXX`。Windows 路径用 `/`，或者写两个反斜杠：`C:\\work`。

## 查看详细信息 {#debug}

```sh
core-ai-cli --debug
```

日志保存在 `~/.core-ai/logs/`。分享之前，先检查有没有密钥和业务内容。
