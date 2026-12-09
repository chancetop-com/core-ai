# CLI 上手

`core-ai-cli` 提供本地 Agent、编辑器 ACP 模式和 Server Hub 命令。可以独立连接模型，也可以登录 Server 使用代理模型和已授权资源。

## 安装与确认

从[官方 Releases](https://github.com/chancetop-com/core-ai/releases)选择适合系统和处理器架构的版本。资产名为 `core-ai-cli-darwin.tar.gz` 与 `core-ai-cli-windows.zip`，包内文件为 `core-ai-cli-darwin` 与 `core-ai-cli-windows.exe`。安装到自己的用户 bin 并加入用户 PATH。

- [macOS 排障](cli-troubleshooting.md#macos)：解压、核对架构、用户执行位和 shell PATH。
- [Windows 排障](cli-troubleshooting.md#windows)：PowerShell 解压、exe 命名、用户 PATH 和空格路径。
- [跨平台排障](cli-troubleshooting.md)：旧版本覆盖、JSON 引号、编码及 hooks。

原生发布包自带运行时，源码构建需要 Java 25。发布包安装与 Windows 实机未在本次验证。

```sh
core-ai-cli --version
core-ai-cli --help
core-ai-cli mcp call --help
```

预期显示所选版本和参数。本次初始核对的是 2.0.19 Java 源码输出，后续 2.0.21 的 8 组 help/version 也全部通过；未执行原生发布包。

## 连接 Server

替换成自己的测试服务地址：

```sh
core-ai-cli --login=https://core-ai.example.com
```

按交互完成登录。登录数据在 `~/.core-ai/auth.json`（Windows 通常在用户目录），保留在自己的机器上。先进行只读发现：

```sh
core-ai-cli catalog --json
core-ai-cli mcp search echo --json
```

把搜索结果的实际 `server/tool` 传给 `mcp describe`，按返回 schema 创建参数文件，最后调用 `mcp call ... --args-file args.json --json`。`demo/echo` 是离线样例名，服务上可能不存在。这些联网步骤已核对源码，未在本次执行。

根命令没有 `--server`，Hub 子命令仍支持它。精确参数位置看对应 help；共享截图和命令历史中不要包含实际 key。

## 知识库查询、阅读与同步

操作服务端知识空间需要空间开启 `allow_cli_access`，并由调用者具备对应权限（设计见 [design-knowledge-base.md](design-knowledge-base.md)）。

### 查询与阅读（`spaces` / `ls` / `grep` / `read`）

```sh
# 列出当前账号可读且开放 CLI 的空间及各空间必读路径（pinned_paths）
core-ai-cli knowledge spaces

# 查看空间目录索引（path + title + summary）；超 200 篇时先按顶层目录聚合
core-ai-cli knowledge ls "Engineering Handbook"
core-ai-cli knowledge ls "Engineering Handbook" --prefix /processes/
core-ai-cli knowledge ls "Engineering Handbook" --all --json

# 关键词检索（严格全词命中优先，零命中时回退部分命中并提示）
core-ai-cli knowledge grep "Engineering Handbook" "订单 退款" --prefix /processes/ --limit 8

# 按 doc_id 或路径精确行号阅读（支持历史版本，EXTERNAL 镜像自动包裹防注入边界并解析文内互链）
core-ai-cli knowledge read "Engineering Handbook" /processes/order-refund.md --start-line 1 --max-lines 200
core-ai-cli knowledge read "Engineering Handbook" <doc-id> --version 2 --json
```

所有读命令均支持 `--json` 输出结构化结果；`grep` 另支持 `--exclude-doc <doc-id>` 排除当前文档（便于查重与内链推荐）。

### 提交局部修改提案（`propose`）

对 `NATIVE` 文档提交 `CREATE` / `APPEND` / `REPLACE_SECTION` 变更提案（禁止整篇覆写，由空间编辑者在 Web UI `Inbox` 审批合入）：

```sh
# 追加新条款到已有文档
core-ai-cli knowledge propose "Biz Processes" --mode append --doc /processes/order-refund.md \
  --base-version 3 --new-text "- 节假日退款顺延至下一工作日" --reason "补充节假日规则"

# 局部精确替换（可用 --old-file / --new-file 从文件读入长文本）
core-ai-cli knowledge propose "Biz Processes" --mode replace_section --doc <doc-id> \
  --base-version 3 --heading "Limits" --old-text "30天内退款" --new-text "14天内退款" --reason "更新退款时限"
```

### 同步本地文档到知识库（`sync`）

把本地或 Git 仓库里的 Markdown 目录镜像到知识空间，作为只读的 `EXTERNAL` 文档；调用者至少是该空间的 `EDITOR`。

```sh
core-ai-cli knowledge sync "Engineering Handbook" ./docs/cn --prefix /eng/ \
  --source-url-base https://github.com/org/repo/blob/main/docs/cn/ \
  --source-version "$(git log -1 --format=%ct)" --source-ref "git:$(git rev-parse --short HEAD)" --prune
```

内容未变的文件在服务端是空操作，适合每次 CI 构建都跑；`--source-version` 必须单调递增，比已入库版本旧的内容会被跳过而不是回滚。`--prune` 只归档前缀下本地已删除的 `EXTERNAL` 文档，本地一个文件都没扫到时拒绝执行。先用 `--dry-run` 查看将要发生的变化。

## 独立模型与工作区

独立模型配置在 `~/.core-ai/agent.properties`，工作区 `.core-ai/agent.properties` 可覆盖全局。provider 属性与初始化条件由实际配置项决定。

```sh
core-ai-cli --workspace /path/to/my-project
core-ai-cli --continue
core-ai-cli --resume
core-ai-cli --resume cli-20261030-164801
```

`--continue` 恢复最近一个会话；`--resume` 不带值时列出最近会话供交互选择，`--resume <session-id>` 直接恢复指定会话（也可与 `--prompt` 组合，恢复后跑一轮再退出）。两者互斥；id 不存在、会话损坏或来自更新版本时会明确报错，headless（`--prompt`）下以非 0 退出码结束。

这些命令进入 Agent 使用流程，可能调用模型；先配置自己的测试环境。交互用 `/help` 查看命令，当前 `/init` 创建 `.core-ai/AGENTS.md`。见[跨平台排障](cli-troubleshooting.md#两个系统都适用)。

## 更多操作

[Hub 发现与调用](#连接-server) · [函数工具与 MCP](tutorial-tool-calling.md) · [跨平台排障](cli-troubleshooting.md) · [完整 CLI 操作手册（英文）](/skills/core-ai-cli-manual/SKILL)
