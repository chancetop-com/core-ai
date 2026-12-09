# Desktop MCP 配置能力 — Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | v0.8 已发布（Engine `v2.0.94` + Desktop `v0.1.88`，2026-11-27）；v0.9 为第七轮评审后的设计修订，**尚未实现**（§14.6 列出与已发布实现的差异） |
| 文档版本 | v0.9（v0.6 设计 + 第七轮评审修订 + §14 实现与发布记录） |
| 日期 | 2026-11-26（v0.9 修订：2026-11-27） |
| 作者 | core-ai |
| 需求提出者 / 决策人 | 用户 |
| 范围 | core-ai-desktop 中按 workspace 隔离的 MCP 配置、密钥、生命周期、权限、UX、IPC、测试与分期 |
| 事实来源 | 2026-11-26 对 `core-ai-desktop`、`core-ai-cli`、`core-ai`、`core-ai-server` 当前工作区的源码核查；行号会随代码变化漂移 |
| 交付边界 | 仅技术设计；不修改代码、不修改数据库、不部署、不发布 |

## 0. 原始需求、编号与文档治理

### 0.1 用户原始需求（原文）

> 为 core-ai-desktop 设计「MCP 配置」能力。只出技术设计，不写实现代码、不改数据库、不部署。
>
> 目标：用户能在 desktop 里添加/编辑/启停 MCP server，不再手改 `.core-ai/MCP.json`；设计与现有 CLI / server hub / workspace trust 机制兼容。
>
> 先探索（必须核对源码，不要凭印象）：
>
> - `core-ai-desktop` 现有的 workspace trust、`.core-ai/MCP.json` 加载、agent.properties、插件/Hub 能力桥接、Settings 页面与 IPC。
> - CLI 的 MCP 配置来源与优先级（`~/.core-ai`、workspace `.core-ai`、`mcp` 子命令、`core-ai-session` SDK）。
> - server 侧 MCP hub / session MCP readiness（如有），以及 agent 配置里的 MCP 引用。
>
> 设计文档写到 `docs/cn/design-desktop-mcp-config.md`，至少覆盖：
>
> 1. 需求与范围：v1 做什么、不做什么；stdio / SSE / HTTP 哪些支持。
> 2. 配置模型与优先级：全局用户级 vs workspace 级 vs agent 级；与现有 `MCP.json` 的迁移/兼容；secret 如何存（Electron safeStorage / OS keychain），不落明文。
> 3. 数据模型与持久化：配置文件 schema、版本、校验、导入/导出（Claude/Cursor 格式可选）。
> 4. 生命周期：何时启动/停止 MCP 进程、按 workspace/session 隔离还是共享、健康检查、重启、崩溃隔离、工具发现缓存。
> 5. 安全与权限：workspace trust、命令/参数确认、环境变量与 secret 注入、工具级审批、只读/危险工具标记、防止恶意 MCP server 读取本地文件或外发。
> 6. UX：Settings 列表、添加/编辑表单、Test connection、工具列表、状态/日志、启停、错误提示；新建会话时如何选择/继承。
> 7. IPC/API 设计：renderer ↔ main 的接口、主进程与 engine 的边界；多窗口/多 workspace。
> 8. 失败与可观测性：启动失败、握手超时、工具冲突、日志位置、用户可见错误。
> 9. 测试与验收：单元/集成/E2E、迁移测试、恶意配置测试。
> 10. 分期与开放决策：P0/P1/P2，明确需要用户拍板的点。
>
> 约束：只出设计；不要修改代码；不要声称用户批准；中文文档，保留用户需求原文与决策台账。完成后汇报文档路径、关键决策、待确认项。

### 0.2 用户补充要求（原文，2026-11-26）

> 重点是mcp不能影响cli或者desktop的状态 另外 我希望是不同的workspace有不同的mcp配置

这两条是本版设计的最高约束，优先于前一版中“与 CLI 共享用户级配置文件”的设想。

### 0.3 需求分解

| ID | 要求 | 来源 |
|---|---|---|
| R1 | Desktop 内完成 MCP server 的添加、编辑、启停、删除 | 用户原文 |
| R2 | **MCP 配置能力不得改变 CLI 的配置、状态和行为**；不得写 CLI 读取的文件，不得让 CLI 因 Desktop 的 MCP 配置而加载/停止服务器 | 用户补充要求 |
| R3 | **MCP 配置能力不得改变 Desktop 的全局配置/状态**；编辑 MCP 不改变 workspace trust 指纹、不重启其他 workspace、不污染 `settings.json` 的其他域 | 用户补充要求 |
| R4 | **不同 workspace 有各自的 MCP 配置**；A 的 server 不出现在 B，A 的进程/secret 不与 B 共享 | 用户补充要求 |
| R5 | 与 workspace trust 兼容：受限 workspace 不执行 MCP；但编辑 MCP 本身不触发重新信任 | 用户原文 + R3 推导 |
| R6 | 与 CLI / server hub 边界清晰：CLI 文件只作为导入来源，server hub 只读/调用，不混为同一配置面 | 用户原文 + 架构推导 |
| R7 | Secret 用 Electron safeStorage / OS keychain，配置文件不落明文 | 用户原文 |
| R8 | 明确 MCP 进程启动/停止、workspace/session 隔离、健康检查、重启、崩溃隔离、工具发现缓存 | 用户原文 |
| R9 | 工具级审批、危险工具标记、恶意 MCP server 的文件读取/外发风险边界 | 用户原文 + 安全推导 |
| R10 | Settings 列表、表单、Test connection、工具列表、状态/日志、启停、错误提示、新会话继承 | 用户原文 |
| R11 | Renderer ↔ Main IPC、Main ↔ Engine 边界；多窗口/多 workspace | 用户原文 |
| R12 | 启动失败、握手超时、工具冲突、日志位置、用户可见错误 | 用户原文 |
| R13 | 单元/集成/E2E、迁移测试、恶意配置测试、验收标准 | 用户原文 |
| R14 | P0/P1/P2 分期，明确需要用户拍板的点 | 用户原文 |
| R15 | 本轮只出设计，不改代码、不改数据库、不部署 | 用户原文 |

R2–R6 是本设计从用户补充要求推导出的硬约束；任何与“共享配置更方便”冲突的方案都应让位于隔离。

### 0.4 文档治理与事实口径

- 源码是现状的唯一事实来源。本文把“已有事实”“已发现缺口”“拟新增设计”分开标注；新增路径、方法名、字段、RPC 均为提案，除非明确写“已有”。
- 代码引用使用仓库相对路径与行号，行号基于 2026-11-26 核查；实现前需重新核对。
- AI Review 只作为技术建议，不构成用户批准；决策台账和 Review 记录分开维护。
- 本轮不修改任何代码或数据库；文中的 JSON、接口、伪代码是设计契约，不是已实现能力。
- UI 文案沿用 desktop 现有英文界面；本文用中文解释语义。

### 0.5 决策台账（摘要）

| ID | 决策 | 提议 | 状态 | 影响 |
|---|---|---|---|---|
| D1 | Desktop MCP 配置归属 | **Desktop 自有、按 workspace 隔离的 store**；不新增 `~/.core-ai/MCP.json`，不写 workspace `.core-ai/MCP.json` | 提议，待确认 | 与 CLI 配置彻底解耦；同一 server 若两端都要用，需要各自配置或导入 |
| D2 | CLI 文件的关系 | CLI 的 `.core-ai/MCP.json` / `agent.properties` 只作为**显式导入来源**；Desktop 运行时不读取、不写入、不监视它们 | 提议，待确认 | CLI 行为完全不变；Desktop 不会“自动跟随”CLI 配置 |
| D3 | Engine 配置注入 | Desktop 模式（`app-server --desktop-mcp` 显式选项）忽略文件型 MCP 源，改由 `mcp/config` + `mcp/secrets` RPC 注入；CLI 模式完全走旧路径 | 提议，待确认 | 用命令行选项而不是环境变量，避免被 Bash/Hook 子进程继承；旧 engine 不传该选项 |
| D4 | Workspace trust | 受限 workspace 不执行 MCP；Desktop MCP 配置在 workspace 外，**编辑不改变 trust 指纹**，不需要重新 Trust | 提议，待确认 | 保持安全门禁，同时避免 MCP 编辑扰动 Desktop 状态 |
| D5 | Secret 模型 | 按 workspace、按 server 分组的 safeStorage 密文；通过 `mcp/secrets` 送入 engine 内存；**不注入 engine `process.env`** | 提议，待确认 | 同 workspace 内不同 server 不共享未显式下发的 secret；不同 workspace 完全隔离 |
| D6 | 作用域 | **只有 per-workspace 一层**；没有用户级/全局 MCP 列表；agent/session 级是 P1 过滤器，不是第二套定义 | 提议，待确认 | 切 workspace 即切配置；复制/模板是显式操作，不是隐式继承 |
| D7 | 生效方式 | P0 只安全点重启**当前 workspace** 的 engine；不 `shutdownAll`，不重启其他 workspace | 提议，待确认 | 编辑 MCP 不会打断其他 workspace 的 turn |
| D8 | 工具名冲突 | 禁止 MCP 覆盖**任何非 MCP 工具**；跨 MCP server 按名称排序确定性获胜；`>64` 名称拒绝 | 提议，需修复核心行为 | 现有 MCP priority=3 会覆盖 builtin；这是安全前置项。**影响面含 `core-ai-server`**：它复用 `core-ai` 的 `ToolRegistry`/`McpToolProvider`，且 `BuiltinToolProvider` 明确以 priority=10 允许动态工具按名覆盖内置工具；全局改动前必须跑 server 侧工具解析回归，U5 决定作用域 |
| D9 | Agent/session 级 | P0 不做；所有会话继承当前 workspace 的启用集合 | 提议 | P1 只做过滤器（disabled/allowlist），不做第二套 server 定义 |
| D10 | Plugin `.mcp.json` | 不启用；Desktop 继续把插件 MCP 组件标为 unsupported | 提议 | 避免绕过 trust/审批的第三条执行路径 |
| D11 | `add_mcp_server` | Desktop（`--desktop-mcp`）模式下不注册该工具；其他 app-server/CLI 模式保留 | 提议，待确认 | 防止模型/子 agent 绕过 Desktop store 启动任意 MCP |
| D12 | SSE | 支持，标为 legacy；stdio 与 Streamable HTTP 为主 | 提议 | 与 engine 现有三传输一致 |
| D13 | CLI 行为 | P0 不改变 CLI 的配置加载、合并、默认值和命令；仅有的共享代码改动是安全修复（D8）与 Desktop-only 分支 | 提议，待确认 | 若要求“零 CLI 行为变化”，D8 也可只作用于 Desktop 模式；但不推荐留下 CLI 漏洞。U5 决定边界 |

## 1. 结论与范围

### 1.1 推荐结论

**Desktop 为每个 workspace 维护一份自己的 MCP 配置；Engine 仍是唯一 MCP 宿主；CLI 完全走自己的旧路径。**

三条隔离线：

1. **文件隔离**：Desktop 只读写 Electron `app.getPath('userData')/mcp/**` 下自己的 store（例如 `%APPDATA%\core-ai-desktop\mcp`）；不写 `~/.core-ai/agent.properties`、`~/.core-ai/MCP.json`、workspace `.core-ai/MCP.json`、`mcp-state.json`，也不创建这些文件。
2. **运行隔离**：每个 workspace 一个 engine、一份 MCP 配置、一组 MCP 进程和 secret；A 的配置/进程/secret 不出现在 B。CLI 进程不读取 Desktop store。
3. **状态隔离**：编辑 MCP 不改变 workspace trust 指纹，不重启其他 workspace，不修改 `settings.json` 的其他域；只对当前 workspace 的 engine 做安全点重启。

### 1.2 v1 做什么

| 能力 | P0 范围 |
|---|---|
| 作用域 | 仅当前 workspace；每个 workspace 一份独立配置；无用户级/全局列表 |
| 传输 | stdio（`command`/`args`/`env`）、Streamable HTTP（`url`/`endpoint`/`headers`）、legacy SSE（`transport: "sse"`） |
| CRUD | 添加、编辑、删除、启用、禁用、复制为 JSON、导入、导出 |
| 密钥 | `${env:NAME}` 占位；safeStorage 按 workspace + server 加密；缺失时 fail closed；Renderer 不可回读明文 |
| 验证 | 保存前字段校验；保存后异步 Test connection；工具列表；连接状态；日志尾部 |
| 生效 | 只对当前 workspace 的 engine 做安全点重启；其他 workspace 不受影响 |
| 信任 | 受限 workspace 不执行 MCP；编辑 MCP 不改变 trust 指纹，不触发重新 Trust |
| 冲突 | 禁止覆盖任何非 MCP 工具；跨 server 同名工具确定性处理并告警；Desktop 模式禁用 `add_mcp_server` |
| 兼容 | 可显式导入 workspace `.core-ai/MCP.json` / legacy `agent.properties`；导入是复制，不是实时共享 |
| 观测 | 结构化错误码；日志位置；启动/握手/工具冲突的用户可见说明 |

### 1.3 v1 不做什么

- 不做 Desktop 与 CLI 的 MCP 配置实时同步/共享；不新增共享的 `~/.core-ai/MCP.json`。
- 不写 workspace `.core-ai/MCP.json`；不改 `agent.properties`；不改 CLI 的 MCP 合并顺序。
- 不做用户级/全局 MCP 列表；不同 workspace 的配置默认不互通。
- 不做 MCP server 的 OS 沙箱、文件/网络 egress 隔离；P0 只能做“用户确认 + 审批 + 不落明文 + restricted 抑制”，不能承诺恶意 server 读不到本地文件或不能外发。
- 不做 server hub 的管理/注册；Desktop 只消费 hub 的只读/调用接口。
- 不启用 plugin 的 `.mcp.json` 组件；不把插件 MCP 作为第四条配置路径。
- 不做远程会话的本地 MCP 注入；远程会话使用 server agent 的工具配置。
- 不做多窗口产品化；但 IPC 从第一天按 workspace 绑定，避免以后返工。
- 不做 MCP 工具名统一前缀（P0 采用“禁止覆盖任何非 MCP 工具 + 跨 server 确定性”）；前缀化会改变模型可见工具名，留到 P1 评估。
- 不做明文 secret 回退；safeStorage 不可用时拒绝保存 secret 字段，而不是降级写文件。

### 1.4 传输支持矩阵

| 传输 | P0 | 依据 / 约束 |
|---|---|---|
| stdio | 支持 | `McpServerConfig.fromMap` 有 `command` 即走 stdio；Windows 下 `npx`/`npm`/`node`/`pnpm`/`yarn`/`bun`/`.cmd`/`.bat` 由 `McpTransportFactory` 包装为 `cmd.exe /c`（`core-ai/src/main/java/ai/core/mcp/client/McpTransportFactory.java:55-83`） |
| Streamable HTTP | 支持 | `url` 无 `transport` 或 `transport` 非 `sse` 时走 `STREAMABLE_HTTP`；URL 以 `/mcp` 结尾且未给 `endpoint` 时自动拆分（`McpTransportFactory.java:85-119`） |
| SSE | 支持，标 legacy | `transport: "sse"`；SDK 仍支持，但 MCP 生态已弃用 SSE，UI 标 legacy（`McpServerConfig.java:87-90`、`McpTransportFactory.java:121-153`） |
| `sandbox_hosted` | 不支持（本地） | 这是 server 侧把 stdio 放进 session sandbox 的传输；本地 CLI 无意义（`docs/skills/core-ai-cli-manual/references/mcp.md:64`） |
| ACP 客户端下发 MCP | 不支持 | `AcpAgentRunner` 声明空 `McpCapabilities` 且不读 `NewSessionRequest.mcpServers`；不属于 desktop 范围 |

### 1.5 与现有三类 MCP 面的边界

| 面 | 执行位置 | 谁管理 | Desktop 本设计的关系 |
|---|---|---|---|
| Desktop MCP（本设计） | 本机各 workspace 的 engine | Desktop，按 workspace | 本设计主体；存储与 CLI 完全分离 |
| CLI 本地 MCP（`MCP.json` / `mcp.servers.json`） | 本机 CLI/engine | 用户/workspace 文件 | **不读 workspace `MCP.json`、不写入**；`agent.properties` 作为常规配置读取但丢弃 `mcp.servers.json` 键；只提供一次性导入 |
| Server MCP Hub（`/api/mcp-hub/*`、`/api/tools/mcp-servers`） | core-ai-server | 管理员/`mcp.manage` | 只读/调用；Desktop 不写 server |
| Plugin `.mcp.json` | 取决于插件运行时 | CLI plugin manager（仅探测，未加载） | 不启用；Desktop 继续标 unsupported |

`core-ai-cli mcp ...` 是 **hub 数据面**，不是本地 MCP 管理命令；它看不到本地 `MCP.json` 的服务器（`docs/skills/core-ai-cli-manual/references/hub.md:126-128`）。Desktop 的 MCP 设置页必须明确写“These servers are stored by core-ai-desktop for this workspace. CLI uses `.core-ai/MCP.json` separately.”。

### 1.6 隔离保证（本设计的验收底线）

| 保证 | 含义 | 验证方式 |
|---|---|---|
| 不写 CLI 文件 | Desktop 不创建/修改/删除 `~/.core-ai/agent.properties`、`~/.core-ai/MCP.json`、`<ws>/.core-ai/MCP.json`、`<ws>/.core-ai/mcp.json`、`~/.core-ai/mcp-state.json` | 文件 mtime/hash 前后对比；E2E 监控 |
| CLI 不读 Desktop store | CLI 进程不访问 `userData/mcp/**`（Desktop 应用数据目录，不在 `~/.core-ai`）；CLI 的 MCP 启动只由旧配置决定 | CLI 启动日志/文件访问断言；CLI 代码不引用该路径 |
| 只读导入 CLI 文件 | Desktop 只在用户点击 Import 时读取 `.core-ai/MCP.json` 一次；`agent.properties` 作为常规配置读取但丢弃 `mcp.servers.json`；不监视、不自动加载、不写回 | 导入前后 CLI 文件 hash 不变；无文件 watcher |
| 不改变 trust 指纹 | 编辑 Desktop MCP 不改变 workspace 的 `.core-ai` 文件，因此 `WorkspaceTrust` 指纹不变 | 保存前后 `workspace/trust` 指纹一致 |
| 不重启其他 workspace | 保存/启停只触发当前 workspace 的 `quiesce + restart`；不调用 `shutdownAll` | 其他 workspace engine pid/启动时间不变 |
| 不污染 `settings.json` | MCP 数据不进 `settings.json`；只存独立的 MCP store | 全生命周期 CRUD 前后 `settings.json` sha256 相同（§11.9 T1） |
| Secret 不回显 | `${env:NAME}` 的值不出现在 URL、日志文件、`engine:log`、status/probe 结果或错误消息 | 含 secret 的失败路径全链路 grep（§11.9 T5） |
| 跨 workspace 隔离 | A 的 server/secret/进程不出现在 B；B 的 engine 不加载 A 的配置 | 两 workspace 分别 status/tools/进程检查 |
| 不改变 CLI 行为 | 无 `--desktop-mcp` 时 engine 走旧路径；CLI 命令/配置语义不变 | CLI 回归测试 + 同一配置前后对比 |

**唯一例外**：U5 若选择把 D8（禁止 MCP 覆盖非 MCP 工具、`>64` 拒绝）全局应用，CLI 的异常工具冲突行为会改变；这是安全修复，不是配置/状态改动，需用户明确确认。若 U5 选择 Desktop-only，CLI 完全不变。

## 2. 现状核查（源码事实）

### 2.1 Desktop 现状

| 事实 | 源码依据 | 对本设计的意义 |
|---|---|---|
| 每 workspace 一个 app-server engine，懒启动、initialize 握手、退出检测 | `core-ai-desktop/src/main/engine/EngineSupervisor.ts:1-3`、`:71-137` | MCP 进程随 workspace engine 生命周期；天然可按 workspace 隔离 |
| Engine 只传 `app-server --workspace`，没有 MCP 专用 config/env | `EngineSupervisor.ts:120-137`；`core-ai-cli/src/main/java/ai/core/cli/appserver/AppServerCommand.java:17-34` | 需要 Desktop-only 模式开关与 `mcp/config`/`mcp/secrets` 注入 |
| Desktop 已有安全点 reload：quiesce → restart；busy 时延迟到 turn 结束，但实现是布尔集合 + 无条件删 pending | `core-ai-desktop/src/main/main.ts:454-514`；`mcpService.ts:193-235` | MCP 变更**不直接复用**该机制；改为 §6.3 的 per-workspace revision 串行循环，只对当前 workspace |
| Settings 是单页大面板，已有 `collapsibleSettingsSection`、`settings-grid`、`settings-actions` | `core-ai-desktop/src/renderer/app.ts:7579-7604`、`:7651-7795` | MCP 设置复用组件，不引入新前端框架 |
| 当前 Settings 没有 MCP 区块；`MCP.json` 只在 trust 文案里出现 | `app.ts:7651-7795`、`:2872-2897`、`:7798-7836` | 需要新增列表/表单/状态 UI |
| Renderer 通过 `window.coreai.*` 调 Main；没有 Node、没有 ipcRenderer | `core-ai-desktop/src/preload/preload.ts:4-194`；`main.ts:954-1671` | 新 MCP API 必须加在 preload 白名单和 Main handler，并做 main-frame guard |
| Workspace trust 由 engine 计算指纹，Desktop 只存用户侧记录；**只有 `app-server` 入口调用 `WorkspaceTrust`** | `core-ai-cli/src/main/java/ai/core/cli/workspace/WorkspaceTrust.java:18-28`、`:50-76`；`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineBootstrap.java:76-80`；`core-ai-desktop/src/main/plugins/workspaceTrust.ts:33-101`；`main.ts:999-1020` | Desktop MCP 配置在 workspace 外，编辑不改变指纹；**交互式 CLI（`CliApp`）不读写 `workspace-trust.json`**，下文所谓“CLI trust”均指非 `--desktop-mcp` 的 `app-server` 模式，不能假设交互式 CLI 会因文件变化要求 Trust |
| Restricted workspace 会移除 `mcp.servers.json`，包括全局 MCP | `core-ai-cli/src/main/java/ai/core/cli/appserver/EngineBootstrap.java:178-198` | Desktop 模式也必须保持“restricted 不执行 MCP” |
| Desktop 没有 MCP 存储；`settings.json` 只放 desktop 偏好 | `main.ts:75-102`、`:202-219` | 新增独立 MCP store，避免污染 settings |
| Desktop 没有 `safeStorage` 使用；provider 密钥是明文 JSON（显式 0600），auth 密钥也是明文 JSON（**未显式设置 0600**） | `core-ai-desktop/src/main/providers/ProviderStore.ts:110-127`；`core-ai-desktop/src/main/auth/AuthStore.ts:54-57`；全仓 `rg safeStorage` 无结果 | MCP secret 不能沿用明文存储；需要新的 safeStorage 封装 |
| Plugin host 明确不向 engine 传 hook/MCP 路径 | `core-ai-desktop/src/main/plugins/PluginHost.ts:1-7`；`app.ts:7914-7915` | 本设计不改变 plugin 的 MCP 边界 |

### 2.2 CLI / engine 现状

| 事实 | 源码依据 | 对本设计的意义 |
|---|---|---|
| CLI 配置链：全局 `~/.core-ai/agent.properties` → workspace `.core-ai/agent.properties` → workspace `MCP.json` | `core-ai-cli/src/main/java/ai/core/cli/CliAppHelper.java:137-152`；`CliMcpConfig.java:18-51` | **CLI 默认链不变**；Desktop 模式用 `includeWorkspaceMcpFile=false` 跳过 `MCP.json` 合并，并丢弃 `agent.properties` 里的 `mcp.servers.json` 键 |
| Workspace `MCP.json` 同时接受 `MCP.json` 与 `mcp.json`（先 canonical） | `CliMcpConfig.java:46-51` | Desktop 只把这两个文件当导入来源；不写 |
| `mcpServers` 包装与裸 map 都接受 | `CliMcpConfig.java:53-61` | 导入兼容 Claude/Cursor 格式 |
| 一个 server 配置非法会抛异常，`AgentBootstrap` 捕获后整份 MCP 不可用 | `core-ai/src/main/java/ai/core/bootstrap/AgentBootstrap.java:231-254`；`McpClientManager.java:24-34` | P0 需要逐 server 隔离（至少 Desktop 模式） |
| 解析字段：`command`/`args`/`env`/`url`/`endpoint`/`transport`/`headers`/超时/重连/心跳 | `core-ai/src/main/java/ai/core/mcp/client/McpServerConfig.java:25-101`、`:140-205`、`:206-240` | Desktop 表单只暴露子集；编辑时保留未知字段 |
| 传输枚举：STDIO / STREAMABLE_HTTP / SSE / SANDBOX_HOSTED | `core-ai/src/main/java/ai/core/mcp/client/TransportType.java:6-11` | 本地只支持前三者 |
| `mcp.servers.json` 不展开 `${VAR}`；env/header 值原样传给子进程/HTTP | `McpServerConfig.java:166-205`；`McpTransportFactory.java:55-153` | Desktop 模式需要新的 secret map 展开；CLI 保持原样 |
| MCP manager 在 bootstrap 时 `warmup()` 并启动心跳；CLI/app-server 现状是 eager 连接 | `McpClientManager.java:149-165`；`AgentBootstrap.java:238` | Desktop 模式改为延迟 warmup，等 `mcp/config` + `mcp/secrets` + `mcp/finalize` 后连接 |
| 连接状态：NOT_CONNECTED / CONNECTING / CONNECTED / DISCONNECTED / RECONNECTING / FAILED | `McpClientManager.java:411-418` | 可暴露为 `mcp/status`；但当前无 RPC |
| 默认超时：connect 10s、request 60s、init 60s；重连 3 次、5s 起、指数退避、上限 60s | `McpServerConfig.java:226-240`；`McpConnectionMonitor.java` | UI 高级项默认值；Test 超时要覆盖 init + tools |
| 非认证 `FAILED` 会在心跳周期重置并继续重试；只有认证错误永久失败 | `McpConnectionMonitor.java:114-134`；`McpClientManager.java:249-277` | UI 用 `retrying`，不承诺“3 次后永久停止” |
| **既有缺陷（P0 前置修复）**：`warmup()` 中任一 server 初次建连失败会触发 `scheduleReconnect` → `ensureSchedulerRunning()` 先创建 `scheduler`，随后 `warmup()` 末尾的 `startHeartbeat()` 命中 `if (scheduler != null) return`，**整个 engine 的心跳/周期重连永不启动**；`createClient()` 也未调用 `isAuthError(e)`，401/403 首轮仍会多余重连 | `McpClientManager.java:171-187`、`:477-495`；`McpConnectionMonitor.java:56-60`、`:209-217`；`McpClientManager.java:373-387` | 这是现状 bug，不是本设计新增；Desktop MCP 的“重连后恢复”依赖它。P0 必须先修：`startHeartbeat()` 的防重判据改为 `heartbeatTask != null`（同锁保护），`createClient()` 对认证错误不排重连并直接标永久失败 |
| `McpClientManager.close()` 会 `Schedulers.shutdownNow()`（JVM 全局副作用） | `McpClientManager.java:302-338` | 临时 probe 用一次性 `McpClientService`，不用 manager |
| MCP 工具按 raw name 注册，描述加 `[MCP:server]` 前缀 | `core-ai/src/main/java/ai/core/tool/mcp/McpToolCalls.java:49-60` | 同名跨 server 会覆盖；描述可用于 UI 来源显示 |
| `McpToolProvider` priority=3，`ListToolProvider`=5、`BuiltinToolProvider`=10；`ToolRegistry` 升序 `putIfAbsent` | `McpToolProvider.java:62-64`；`core-ai/src/main/java/ai/core/tool/registry/ToolRegistry.java:99-121` | MCP 先注册，可覆盖非 MCP 工具；安全前置项 |
| 工具名超过 64 字符会被截断（取后 64 再裁到第一个 `_` 之后） | `core-ai/src/main/java/ai/core/tool/ToolCall.java:193-209` | P0 在 MCP 注册阶段直接拒绝 >64 名称 |
| MCP tool annotations（readOnlyHint/destructiveHint）未被读取 | `McpToolCalls.java:49-60`；全仓无 `readOnlyHint` 引用 | 只能做“信息展示”，不能当安全边界 |
| 工具审批走通用 `ServerPermissionLifecycle`；子 agent、autoApproveAll、session allow 会跳过 | `core-ai/src/main/java/ai/core/session/ServerPermissionLifecycle.java:108-136`、`:178-188` | MCP 工具不是天然免审批；`full`/子 agent 会跳过，需在文档和 UI 说明 |
| CLI 预允许一批 builtin 工具名（`read_file`、`grep_file` 等） | `core-ai-cli/src/main/java/ai/core/cli/CliAppHelper.java:345-363` | 若 MCP 工具覆盖这些名字，可能继承预允许 |
| `WorkspaceAutoPermissionStore` 自动放行 workspace 内 `write_file`/`edit_file`/`hash_edit_file` | `core-ai-cli/src/main/java/ai/core/cli/appserver/WorkspaceAutoPermissionStore.java:19-47` | 同名覆盖的风险不仅是 builtin 预允许 |
| `AddMcpServerTool` 无条件注册，允许模型传任意 command/url 启动 MCP | `core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java:298-305`；`core-ai/src/main/java/ai/core/tool/tools/AddMcpServerTool.java:86-106` | Desktop 模式必须禁用它，否则绕过 store |
| Engine 日志：`~/.core-ai/logs/<workspaceName>_<date>.log`；INFO 只写文件，WARN/ERROR 同时 stderr | `core-ai-cli/src/main/java/ai/core/cli/log/CliLogger.java:33-67`、`:132-150` | Desktop 可读日志尾部；需脱敏与大小上限 |
| App-server 已有 `tools/list`（扁平 name/description），没有 MCP 状态/探测 | `core-ai-cli/src/main/java/ai/core/cli/appserver/AppServerEngine.java:205`、`:318-330` | 需要新增 MCP RPC；不能靠 `tools/list` 区分状态 |
| `AppServer` 单线程读行分发，慢 RPC 会阻塞 approve/cancel/quiesce | `core-ai-cli/src/main/java/ai/core/cli/appserver/AppServer.java:57-70` | `mcp/probe` 必须异步；`mcp/config`/`status` 必须快 |

### 2.3 Server 侧与 agent MCP 引用

| 事实 | 源码依据 | 对本设计的意义 |
|---|---|---|
| MCP Hub 是只读/调用代理，暴露 servers/tools/describe/call 四个路由 | `core-ai-api/src/main/java/ai/core/api/server/McpHubWebService.java:14-35`；`McpHubServiceImpl.java` | Desktop 不写 hub；Hub 路由与本地 MCP 分开 |
| Hub 路由需要 `mcp.call`；默认 `user` 角色没有该权限 | `core-ai-server/src/main/java/ai/core/server/mcphub/McpHubWebServiceImpl.java:25-49`；`RoleRegistry.java:38-49` | Desktop 的 Hub 功能受 server RBAC 约束 |
| Hub 无持久化，工具目录是 30s 刷新的内存快照 | `McpToolCatalogService.java:21-28`、`:186-219` | 不能把 Hub 工具当本地 MCP 状态 |
| Server 侧 MCP server 由 `tool_registry` + 部署配置 `mcp.servers.json` 注册；写操作需 `mcp.manage` | `ToolRegistryEntry.java`；`ToolRegistryService.java:158-194`；`ToolRegistryWebServiceImpl.java:101-139` | Desktop 不做 server 注册 |
| Server agent 用 `ToolRef` 引用 MCP：`mcp-tool:{serverId}:{tool}` 或 server 级 `MCP` | `core-ai-server/src/main/java/ai/core/server/domain/ToolRef.java:10-32`；`ToolRefResolutionService.java:316-361` | 远程 agent 的 MCP 来自 server，不来自 desktop 本地配置 |
| Sandbox-hosted MCP 按 session 启动，首 turn 有 readiness 等待 | `SessionMcpReadinessLifecycle.java:40-52`；`SessionMcpProcesses.java:17-124`；`SandboxConstants.java:74-98` | 这是 server 侧生命周期，不与 Desktop 本地 engine 共用 |
| CLI/app-server 没有 session 级 MCP readiness；MCP manager 是 engine 进程全局 | `AgentBootstrap.java:231-254`；`CliAgent.java:116-123`；`McpToolProvider.java:32-39` | 同一 workspace 的会话共享 MCP 进程；不同 workspace 由不同 engine 隔离 |
| 本地 subagent 通过 tool name allowlist 过滤，不是独立 MCP server 配置 | `core-ai/src/main/java/ai/core/agent/AgentBuilder.java:181-215` | agent 级只能做“选择/过滤”，不能定义新 server |

### 2.4 关键缺口与风险

| ID | 缺口 / 风险 | 证据 | 级别 | 本设计的处理 |
|---|---|---|---|---|
| G1 | Desktop 没有 MCP 管理 UI / IPC / store | `preload.ts:4-194`、`main.ts:954-1671`、`app.ts:7651-7795` | 功能缺口 | P0 新增 `mcp:*` API、Settings 区块、per-workspace store |
| G2 | 一个非法 server 会让整份 MCP 不可用 | `AgentBootstrap.java:231-254`；`McpClientManager.java:24-34` | S1 | Desktop 模式逐 server 隔离；非法项进 status |
| G3 | 配置没有 secret 机制，env/header 只能写明文 | `McpServerConfig.java:166-205`；全仓无 `${env:}` 展开 | S1 | Desktop 模式新增 `${env:NAME}` + safeStorage；缺失 fail closed |
| G4 | MCP 工具可覆盖 builtin 工具名，且 builtin 名称在 CLI 预允许列表里 | `McpToolProvider.java:62-64`；`ToolRegistry.java:99-121`；`CliAppHelper.java:345-363` | S1 | P0 保护所有非 MCP provider；冲突工具不注册并告警 |
| G5 | 跨 MCP server 同名工具由 `ConcurrentHashMap` 顺序决定，不确定 | `McpClientManager.java:99-101`；`McpToolProvider.java:72-90` | S2 | 按 server name 排序注册；冲突记录并告警 |
| G6 | 没有 MCP 状态/探测 RPC；同步 RPC 会阻塞单线程 AppServer | `AppServerEngine.java:205`、`:318-330`；`AppServer.java:57-70` | S1 | P0 新增 `mcp/status` + 异步 `mcp/probe/start/result` |
| G7 | 现有 `AgentBootstrap` 在构造期 eager warmup，无法等 Desktop 配置 | `AgentBootstrap.java:231-254`；`McpClientManager.java:149-165` | S1 | Desktop 模式延迟 warmup，`mcp/config` + `mcp/secrets` 后再连接 |
| G8 | 临时 `McpClientManager.close()` 会关全局 Reactor scheduler 并注册 shutdownHook | `McpClientManager.java:302-338` | S1（实现前置） | probe 用一次性 `McpClientService`；不用临时 manager |
| G9 | MCP 进程与 engine 同用户权限，无文件/网络隔离 | `McpTransportFactory.java:55-83`；`McpClientService.java:228-331` | S2（无法 P0 消除） | UI/文档明确“可执行本地代码”；P2 才评估 OS 沙箱/egress |
| G10 | 把 secret 注入 engine `process.env` 会让 Bash/Skill/Hook 和所有 MCP 子进程读到 | `EngineSupervisor.ts:122-123`；`McpTransportFactory.java:71-73` | S1 | 改为 `mcp/secrets` 内存 map；Desktop 模式禁止回退 process.env |
| G11 | MCP annotations 未读取，无法区分只读/危险 | `McpToolCalls.java:49-60` | S3 | P0 只展示 server 描述；P1 解析 annotations 作 advisory |
| G12 | 日志无轮转，MCP server stderr 未单独归档；同名 workspace 共享日志文件 | `CliLogger.java:33-67` | S3 | P0 日志尾部 + 大小上限；P1 ring buffer/轮转 |
| G13 | `add_mcp_server` 运行时工具可绕过配置/确认/状态 | `CliAgent.java:298-305`；`AddMcpServerTool.java:86-106`；`ServerPermissionLifecycle.java:178-188` | S1 | Desktop（`--desktop-mcp`）模式不注册该工具；其他 app-server/CLI 不变 |
| G14 | `engine:call` 已加 main-frame/known-workspace/internal-RPC guard（含拒绝 `mcp/`），但 `isKnownWorkspace()` 只查默认 workspace + `settings.workspaces`（上限 8），`schedules.json` 的历史 workspace 会被误拒 | `main.ts:1583-1590`、`:221` | S2 | 保留现有 guard，不重复添加；白名单扩展为默认 ∪ settings ∪ schedules ∪ live engines（§9.5） |
| G15 | `McpServerConfig` 解析失败日志记录原始 headers/env 字符串 | `McpServerConfig.java:166-205` | S2 | P0 前置脱敏：只记录字段名/长度，不打印原值 |
| G16 | Windows `cmd.exe /c` 包装可能被 command/args 中的 `&`/`|`/`%VAR%` 注入 | `McpTransportFactory.java:55-83` | S2 | P0 对 command 本体和 args 硬拒绝危险元字符；展开后的 secret 也复检 |
| G17 | CLI 的 MCP 配置与 Desktop 共享会互相扰动 | 现状无 Desktop store | 架构缺口 | 本设计用独立 store + Desktop-only 注入彻底隔离 |
| G18 | 用户级/全局 MCP 会让 workspace 之间串配置 | 前一版设计 | 架构缺口 | 本设计只做 per-workspace，无全局层 |
| G19 | 心跳调度被 `scheduler != null` 误判为已启动；任一 server 首连失败即让整个 engine 失去心跳/周期重连 | `McpClientManager.java:171-187`；`McpConnectionMonitor.java:56-60` | S1（既有 bug） | P0 前置修复：改判 `heartbeatTask`；补 `createClient()` 认证错误判定 |
| G20 | `applyProviderReload` 布尔集合会丢第二次快速保存；已发布 `mcpService.pendingReload` + 5s×24 重试耗尽后删除 pending，store 已改但 engine 可能仍旧；`quiesce` 超时且无活跃 turn 时测试永久 pending | `main.ts:458-499`；`mcpService.ts:193-235`；`EngineSupervisor.ts:57-67` | S1 | per-workspace `desiredRevision/appliedRevision` 串行循环 + 有界退避 + `MCP_RELOAD_STUCK`（§6.3） |
| G21 | `engines.set` 早于 `ready`；已发布 MCP 配置在 `onReady` 后由 `syncWorkspace` 异步推送且异常只记日志；若进程在 RPC 中退出，可能保留死 client / 假健康 | `EngineSupervisor.ts:100-113`；`mcpService.ts:155-169` | S1 | `ready` 屏障内完成 MCP 初始化；先 await ready 再 set；区分“进程已死”与“业务降级”（§9.4） |
| G22 | 在 `url`/`endpoint` 展开 secret 后，连接异常的 message 会带完整 URL，经 `CliLogger` → stderr → `engine:log` 泄露 | `McpClientService.java:101-103`、`:147`；`AppServer.java:103-107`；`main.ts:1842-1845` | S1 | P0 禁止 URL/endpoint 展开；`mcp/*` 异常固定文案 + 脱敏（§4.6/§7.4/§10.2） |
| G23 | config store 与 secret store 两次 rename 之间崩溃会留下“新密钥 + 旧 URL”或半配置 | `workspaceTrust.ts:92-97` 的 rename 退化路径 | S2 | 两阶段 journal + generation 启动对账（§5.4） |
| G24 | 存量 `<canonical>` 迁移后，Desktop Revoke 删除 `#desktop-mcp` 记录，下次启动又迁移回来（僵尸信任） | `workspaceTrust.ts:58-62`；`WorkspaceTrust.java:101-110` | S1 | 显式 `revoked` 墓碑 + Java 只读（§4.4） |
| G25 | 多 workspace 并发 `initialize` 会并发写 `index.json`，无串行队列/原子写 | `ScheduleWaker.ts:65`；`main.ts` 现有写队列只覆盖 trust | S2 | `index.json` 独立串行队列 + temp/fsync/rename + 损坏自愈（§5.1） |
| G26 | helper 的 reserved 名称包含 MCP 工具；子 agent `derive()` 绕过两阶段注册，可能冻结空 allowlist 或让 MCP 与内置工具冲突 | `CliAgent.java:364-370`；`ToolRegistryFactory.java:45-104` | S2 | reserved 只取非 MCP provider；`derive()` 走统一注册/过滤（§7.6） |
| G27 | Windows 把原生 `node` 也包进 `cmd.exe /c`，导致含 `&`/`%`/`!`/`"` 的合法参数被误杀 | `McpTransportFactory.java:59-63`、`:78-83` | S2 | `node` 移出 shell 包装；元字符硬拒绝只对真正需要 shell 的启动器（§7.10） |

## 3. 目标架构与 ADR

### 3.1 分层

```text
Renderer (Settings → MCP servers for this workspace)
  │  window.coreai.mcp*  (workspace-scoped, sanitized DTO)
  ▼
Preload (explicit allowlist)
  ▼
Electron Main
  ├─ McpStore          <userData>/mcp/workspaces/<hash>.json
  ├─ McpSecretStore    safeStorage ciphertext, same workspace partition
  ├─ McpService        IPC, validation, import, safe-point reload
  └─ EngineSupervisor  Desktop mode flag + mcpConfigProvider
        │  engine RPC: mcp/config | mcp/secrets | mcp/finalize | mcp/status | mcp/probe/*
        ▼
core-ai-cli app-server engine (Java, Desktop mode)
  ├─ DesktopMcpConfig (new): per-workspace config from RPC; skips file MCP
  ├─ McpSecretProvider (new): per-server env map from RPC; never process.env
  ├─ McpClientManager (existing): stdio / HTTP / SSE, heartbeat/reconnect
  └─ ToolRegistry (existing): non-MCP providers first, then MCP; conflicts skipped
        ▼
MCP server processes / remote endpoints (one set per workspace engine)
```

### 3.2 ADR-1：Desktop 自有、按 workspace 隔离的 MCP store

**决定**：

- Desktop 的 MCP 定义存 `app.getPath('userData')/mcp/workspaces/<sha256(workspaceKey)>.json`。
- secret 存 `app.getPath('userData')/mcp/secrets/<sha256(workspaceKey)>.json`（safeStorage 密文）。
- 不创建、不修改任何 CLI 的文件（`agent.properties`、`MCP.json`、`mcp-state.json`）；只在用户显式 Import 时读取一次。
- 每个 workspace 一个文件；文件内记录 `workspaceKey` 便于诊断。

**理由**：

- 用户明确要求“不同 workspace 不同配置”和“MCP 不能影响 CLI/Desktop 状态”。共享文件、workspace 文件、`agent.properties` 都会把 MCP 编辑变成对 CLI/工作区状态的写入，违背约束。
- Desktop store 在 workspace 外，编辑不改变 workspace trust 指纹；不会让工作区突然变成 restricted。
- CLI 完全看不到 Desktop store；CLI 的旧配置链不变。

**代价**：

- 同一 server 若 CLI 和 Desktop 都要用，需要在两端各配一次；用“导入”降低摩擦。
- Desktop 不再自动跟随 `.core-ai/MCP.json` 的变更；这是有意的隔离。

### 3.3 ADR-2：Engine 的 Desktop 模式是显式、可关闭的分支

**决定**：

- Desktop spawn engine 时传 `app-server --desktop-mcp`（**不用环境变量**，避免被 Bash/Hook 子进程继承后污染 CLI）。只对 bundled/dev engine 或确认支持的 external engine 传；不支持的 external engine 不传，MCP 管理 UI 显示“engine 不支持”。
- **两条 spawn 分支都必须透传**：`EngineSupervisor.spawnClient()` 的 (a) Windows `java -classpath <lib>/* Main app-server` 直启分支与 (b) 二进制/`.bat`/`.cmd` 分支都要带 `['--desktop-mcp']`。只在其中一条加会导致 dev 或 packaged 环境静默退回 CLI 文件型 MCP，属于 R2/R4 破坏。spawn 日志必须打印最终 argv（不含 secret）。
- **版本/能力门控（三层，从便宜到权威）**：
  1. `resolveEnginePath()` 后按 **enginePath 缓存** `desktopMcpSupported`：packaged 默认支持；dev/external 先跑一次 `app-server --help`（Windows 脚本同样经 `cmd.exe /c`），20s 超时、异步、不阻塞窗口，输出含 `--desktop-mcp` 才传；无输出/超时按不支持处理，UI 显示不支持。
  2. 带参启动成功后，`initialize` 的 capabilities 必须含 `mcp_management_v1` 才调用 `mcp/*`；缺 capability 时把该 enginePath 标记为不支持（避免同一版本反复带参）。
  3. 兜底：若带参启动以 exit=2 且 **启动期完整 stderr 缓冲**含 `Unknown option`/`--desktop-mcp` 失败，允许**一次**无参重试并标记 unsupported。不要只看最后一行 stderr（picocli 先打 Usage 多行），也不要把 `EngineAlreadyRunning`（同为 exit=2，stderr 含 workspace lock/another engine 信息）误判成未知选项；`RpcClient` 必须保留启动期 stderr 缓冲供匹配。
- **重试位置与并发可见性**：无参重试必须发生在 `EngineSupervisor.create()` 内部（spawn + initialize 的同一个 `creating` promise），失败时删除 `this.engines` 并 `client.kill()`；`acquire()` 的并发调用者只能看到成功或失败的最终态，**不能让并发 `acquire` 在重试替换 `this.engines` 之前拿到失败的 `ready`**。缓存键是 `enginePath`（同一 Desktop 切换 workspace 不重复探测）。
- **升级语义**：`mcp_management_v1` 是唯一运行时判据；manifest 版本号只用于提前隐藏 UI，不得作为调用 `mcp/*` 的依据。
- 该模式下：
  - `EngineBootstrap` 跳过 `MCP.json` 合并（`includeWorkspaceMcpFile=false`），并在 `agent.properties` 合并后丢弃 `mcp.servers.json`，不加载任何文件型 MCP。
  - `AgentBootstrap` 创建空 `McpClientManager` 但不 warmup。
  - `initialize` 返回 `mcp_management_v1`。
  - Desktop 依次调用 `mcp/config`、`mcp/secrets`、`mcp/finalize`；engine 校验后异步 warmup。
  - 启用 `mcp/status`、`mcp/probe/*`；不注册 `add_mcp_server`。
- 没有 `--desktop-mcp` 选项时，engine 完全走旧路径：文件型 MCP、eager warmup、`add_mcp_server` 保持现状。
- 该分支不改变 CLI 的配置加载、合并、默认值或命令。

**理由**：

- 直接改 `CliMcpConfig`/`CliAppHelper` 的 CLI 配置合并链会改变 CLI 行为，违反 R2。
- Desktop 需要一个“只认 Desktop store”的 engine 实例；显式命令行选项是最小、可审计、且不会被子进程继承的开关。
- Capability 让 Desktop 能识别旧 engine 并降级，而不是发送未知 RPC 把旧 engine 打挂。

### 3.4 ADR-3：Workspace trust 是执行门禁，不是配置存储

**决定**：

- Desktop MCP 配置在 workspace 外，不参与 `WorkspaceTrust` 指纹。
- **Desktop 模式使用独立的 trust 指纹**：排除 `.core-ai/MCP.json`、`.core-ai/mcp.json`、根 `MCP.json`/`mcp.json`（Desktop 不加载它们），保留 `hooks.json`、`agent.properties`、`.core-ai/plugins/**`、`.core-ai/skills/**`。非 Desktop 的 `app-server` 模式仍包含 MCP 文件。trust record key 用 `<canonical>#desktop-mcp`，与 `<canonical>` 的 record 分开；`trustState` 同时返回 `workspaceKey`（canonical path）供 MCP store 使用。**`workspace-trust.json` 的唯一写者是 Desktop `WorkspaceTrustStore`，Java 只读**（§4.4）。
- 受限 workspace 不执行 MCP：Desktop 不发送 `mcp/config`/`mcp/secrets`（或发送空 map），engine 也拒绝加载。
- 编辑 MCP 不需要重新 Trust；保存后只有当前 workspace 的 engine 在安全点重启。
- 编辑 CLI `.core-ai/MCP.json` 只改变非 Desktop `app-server` 模式的指纹，**不改变 Desktop 模式的指纹**；Desktop 不会因此变 restricted。非 Desktop `app-server` 自己仍按原语义评估；交互式 CLI 不参与 `WorkspaceTrust`，不受该文件影响。
- 如果 workspace 因为其他可执行输入（hooks/skills/`agent.properties`）变成 restricted，MCP 仍按 restricted 处理；用户 Trust 后恢复。

**理由**：

- 用户要“MCP 不影响 Desktop 状态”；把 MCP 写进 workspace 会让每次编辑都改指纹、触发 restricted/重新 Trust，这是典型的状态扰动。
- 但 MCP server 仍是本机可执行代码，必须保留“受限 workspace 不执行”的安全门禁。
- 配置归属（Desktop）与执行门禁（workspace trust）分离，两者都满足。

### 3.5 ADR-4：P0 只重启当前 workspace，P1 再热更新

**决定**：

- 保存/启停/删除：写 Desktop store → `desiredRevision++` → 对当前 workspace `quiesce` → 空闲则 `restart + ensureRunning`；busy 则 `waiting_turn`，turn 结束后由 revision 循环继续（§6.3，不是布尔 pending）。
- 不调用 `supervisor.shutdownAll()`；不遍历其他 workspace；`shutdownAllInProgress` 时循环退出。
- P1 可选：`mcp/reconnect`、`mcp/add`、`mcp/remove` 热操作；仍只影响当前 engine。

**理由**：

- engine 的 MCP manager 是进程全局；配置变更最可靠的方式是重启该 engine。
- 只影响当前 workspace 是“不影响其他 Desktop 状态”的最小代价。
- 热更新需要处理 manager、tool registry cache、provider 注册、审批规则等多处状态，风险更高。

### 3.6 ADR-5：Secret 按 workspace + server 隔离，走内存 map

**决定**：

- 配置只写 `${env:NAME}`；值用 `safeStorage.encryptString` 加密，按 workspace + server + env 存储。
- Desktop 在 `initialize` 后调用 `mcp/secrets`，传 `{servers: {name: {ENV: value}}}`；engine 只存内存。
- engine 用 `(serverName, ENV)` 解析 `${env:NAME}`，**只在 `env`/`headers` 的值中展开**；`url`/`endpoint`/`command`/`args` 出现占位符即校验失败（§4.6），避免异常 message/argv 把 secret 带入日志。
- Desktop 模式**禁止回退 `process.env`**：缺失即该 server 失败；防止恶意配置借 `${env:...}` 读取宿主环境。
- 展开后的值只存在于 engine 内存与子进程 env/header；`mcp/secrets`、`mcp/status`、`mcpTest`、日志都不回显值（§7.4）。
- CLI 模式保持现状：**不展开 `${env:NAME}`**，字面量传给 server；本设计不改变 CLI 的 MCP 配置语义。

**理由**：

- 避免 Bash/Skill/Hook 和无关 MCP 子进程读取 secret。
- 不同 workspace 的 secret 不会进入对方的 engine。
- 同 workspace 内不同 server 不共享未显式下发的变量。

### 3.7 被拒绝的替代方案

| 方案 | 拒绝理由 |
|---|---|
| 与 CLI 共享 `~/.core-ai/MCP.json` 或 `mcp-state.json` | 违背 R2；CLI 会读/被写；旧 CLI 不认识 `enabled`，禁用不生效或整表失败 |
| Desktop 直接写 workspace `.core-ai/MCP.json` | 改变 workspace trust 指纹，触发 restricted/重新 Trust；违背 R3；还会被 Git 跟踪 |
| 直接编辑 `agent.properties` 单行 JSON | 破坏用户文件、无法表达 disabled、secret 明文、并发冲突 |
| Desktop 内置 Node MCP client | 两套协议实现；secret/审批/工具注册分叉；无法复用 engine 的进程树清理 |
| 把 server 配置放 SQLite/数据库 | 用户要求不改 DB；CLI 无法读取；破坏文件可移植性 |
| 每次保存都自动信任 workspace | 等于取消指纹语义；外部编辑与 UI 编辑无法区分 |
| 用户级/全局 MCP 列表 | 违背 R4；workspace 之间串配置；用户已明确要 per-workspace |
| 把 secret 注入 engine `process.env` | Bash/Skill/Hook 和所有 MCP 子进程都能读取；改为 `mcp/secrets` 内存 map |
| P0 在同步 RPC 里做 probe | AppServer 单线程分发会被阻塞；必须异步 start/result |
| P0 做 per-session MCP 进程 | engine 当前 manager 是进程全局；改动大，收益低；先用 workspace 隔离 + P1 过滤 |
| 把 Hub server 当本地 server 编辑 | Hub 是管理员注册、server 执行、凭据不出 server；Desktop 不应越权 |

## 4. 配置模型与优先级

### 4.1 只有一个作用域：当前 workspace

| 维度 | P0 行为 |
|---|---|
| 配置来源 | 仅 Desktop store 中当前 workspace 的文件 |
| 优先级 | 没有多层优先级；同一 workspace 内 server name 唯一，重复即校验错误 |
| 用户级 | 不存在 |
| 全局级 | 不存在 |
| Agent 级 | P1 过滤器（禁用/白名单），不是第二套定义 |
| Session 级 | P1 参数（选择子集），不是第二套定义 |
| CLI 文件 | 仅导入来源；不参与运行时 |
| Server Hub | 独立面；只读/调用 |
| Plugin `.mcp.json` | 不启用 |

**切换 workspace 的效果**：UI 列表、secret、engine 配置、MCP 进程全部切到目标 workspace 的那一份；A 的 server 不会出现在 B。

### 4.2 合并与覆盖规则

- 没有跨层合并。一个 workspace 的 effective 配置 = 该 workspace store 中 `enabled=true` 的 server 定义。
- 同一 workspace 内 server name 唯一；保存时若重名，视为编辑已有项或要求改名（由 UI 明确）。
- 禁用不删除定义；`enabled=false` 的项不进 `mcp/config`，但保留在 store 中，便于恢复。
- 导入冲突：Skip / Replace / Rename（默认 Skip）；导入是复制，不是链接。
- 未知字段：保留在 `definition` 中；UI 编辑已知字段时不丢弃。
- 解析失败：单 server 校验失败只跳过该 server；整个 store 文件损坏则视为空并提示，不覆盖原文件。

### 4.3 启用/禁用模型

- 存在 Desktop store 的 `servers[name].enabled`，不是 engine 配置字段。
- 启停只改 Desktop store，不改 CLI 文件，不改 workspace 指纹。
- 生效：当前 workspace 安全点重启；其他 workspace 不变。
- 旧 engine 降级：没有 `mcp_management_v1` 时，Desktop 不提供 MCP 管理（显示“engine 不支持”），也不写任何 CLI 文件。

### 4.4 Restricted workspace

- Engine 计算 trust；restricted 时：
  - Desktop 不发送 `mcp/config`/`mcp/secrets`（或发送空 map）。
  - Engine 即使收到也拒绝加载；`mcp/status` 返回 `restricted: true` 和空 servers（engine 没有 config，不应猜列表）。Desktop 用 store 列表叠加渲染，所有行标 `BLOCKED`。
- Desktop UI：
  - MCP 区块显示 “MCP is disabled until this workspace is trusted”，提供 “Trust this workspace…” 按钮。
  - **允许编辑/保存定义**（store 在 workspace 外，保存不执行任何东西），但**禁用启停/Test/Probe**；保存后保持 disabled/blocked，直到 Trust。
- 编辑 MCP 本身不会让 workspace 变成 restricted；只有 Desktop 模式指纹内的可执行输入变化才会。
- Trust 后，Desktop 重新发送配置并重启当前 engine；其他 workspace 不受影响。
- **CLI MCP 文件不参与 Desktop 指纹**：只有 `.core-ai/MCP.json` 的 workspace 在 Desktop 模式下不会因此 restricted；Desktop 不加载该文件，只把它当导入来源。CLI 自己的 trust 仍包含该文件。
- **模式隔离**：非 Desktop `app-server` 的 trust record（`<canonical>`）与 Desktop trust record（`<canonical>#desktop-mcp`）分开；在 CLI 里 Trust 不会自动信任 Desktop 的可执行输入，反之亦然。交互式 CLI 不参与 `WorkspaceTrust`。
- **`agent.properties` 例外**：Desktop 模式仍把 `.core-ai/agent.properties` 纳入指纹（它可能包含 provider/hooks 等设置），不做按 key 的拆分。如果该文件只有 `mcp.servers.json`，workspace 仍可能因它变为 restricted；P0 不解析“只有 MCP 的 agent.properties”，P1 可评估按 key 的指纹。
- **文案**：`app.ts:2906` 的 Trust 弹窗在 Desktop 模式不应把 `MCP.json` 列为“Desktop 将执行的输入”；应写“CLI MCP config is not loaded by Desktop; it only affects the CLI app-server trust”。

#### 4.4.1 存量信任迁移（唯一写者与指纹归属）

本节是第七轮评审两个 S1 的落地设计，必须按此实现；旧版“engine 自己写回 trust 记录”的做法作废。

**记录形态**：`workspace-trust.json` 升到 `schemaVersion: 2`，兼容读取 v1。

```json
{
  "schemaVersion": 2,
  "workspaces": {
    "C:\\work\\project-a": { "fingerprint": "<legacy-full>", "trustedAt": "2026-11-20T..." },
    "C:\\work\\project-a#desktop-mcp": { "state": "revoked", "revokedAt": "2026-11-27T..." }
  }
}
```

- trusted entry：`{fingerprint, trustedAt}`（沿用 v1 形状；`state` 省略即 trusted）。
- revoked tombstone：`{state: "revoked", revokedAt}`，**没有 fingerprint**。
- 读 v1 文档时按 trusted 处理；下一次写入升级为 v2。Desktop `WorkspaceTrustStore.load()` 必须保留 `state: "revoked"` 条目（当前实现会丢弃没有 `fingerprint` 的记录，必须修正）。具体：v2 条目若有 `fingerprint` → trusted；若 `state === "revoked"` 且无 `fingerprint` → revoked tombstone；两者都不是 → 丢弃。v1 文件没有 `state` 字段，按 trusted 读取，不能把整个文件当空文档丢弃。

**唯一写者**：`workspace-trust.json` 只由 Desktop Main 的 `WorkspaceTrustStore` 写入（单进程 Promise 队列 + temp/fsync/rename）。Java `WorkspaceTrust` **严格只读**：删除 `writeRecord()` 与 `migrateLegacyRecord()` 的落盘行为，只做评估。理由：engine 是每 workspace 一个进程，`ScheduleWaker` 会并发拉起多个 engine；任何 Java 侧写都会与 Desktop 的整份 read-modify-write 竞争，可能丢记录或写坏文件。

**指纹归属**：迁移写入的是 **Desktop 模式指纹**（`fingerprint(workspace, DESKTOP_MCP)`），不是旧 CLI 完整指纹。写旧指纹会导致下一次启动立即 `fingerprint_changed` 并误落 restricted。

**engine 侧评估（只读）**：`WorkspaceTrust.evaluate(workspace, DESKTOP_MCP)` 返回：

```text
state: trusted | restricted
key: "<workspaceKey>#desktop-mcp"
workspaceKey, fingerprint(desktop), hasExecutableInputs, reason
migratedFromLegacy: boolean
migration?: { legacyKey: "<workspaceKey>", legacyFingerprint, desktopKey, desktopFingerprint }
```

判定顺序（**revoked 必须最先判**，否则空 workspace 会因“无可执行输入”把撤销吃掉）：

0. `desktopKey` 是 revoked 墓碑 → `restricted / trust_revoked`，**不迁移，也不因 `hasExecutableInputs=false` 放行**。
1. `desktopKey` 有 trusted 记录且指纹等于 desktopFingerprint → `trusted`。
2. `desktopKey` 有 trusted 记录但指纹不等 → `restricted / fingerprint_changed`。
3. `desktopKey` 无任何记录且 `hasExecutableInputs=false` → `trusted / no_workspace_config`；不迁移。
4. `desktopKey` 无任何记录且 `hasExecutableInputs=true`：
   - 读 `<workspaceKey>` legacy 记录；用 `Mode.CLI` 重算完整指纹；相等 → `trusted`（本次会话）+ `migratedFromLegacy=true` + 返回 `migration`；不落盘。
   - 不相等或 legacy 不存在 → `restricted / not_trusted`。

**Desktop 写入时机**：`EngineSupervisor.initialize()` 拿到 `trustState` 后，若 `migratedFromLegacy === true`，由 trust coordinator 调用 `WorkspaceTrustStore.applyMigration(migration)`。**该调用必须在 `mcpConfigProvider` 之前 `await` 完成**：`EngineSupervisor.initialize()` 内先 `await options.onTrustState?.(state)`（trust coordinator 在这里落迁移；写失败只记日志、不阻断），再进入 `mcp/config`。禁止把 `applyMigration` 挂在 `onReady` 后异步跑——那会与 `mcp/config` 竞态。**这里不要获取 lifecycleLock**：重启循环可能正持有该锁并等待 `ensureRunning()` 完成，重入会死锁；`applyMigration` 的串行化由 `WorkspaceTrustStore` 自己的 Promise 队列提供，幂等性由“desktopKey 已存在则返回”保证。

- 在 store 队列里重新读文件；若 `desktopKey` 已存在（trusted 或 revoked），直接返回（revoke 优先，幂等）。
- 否则写 `{fingerprint: desktopFingerprint, trustedAt: now}`，原子落盘，schemaVersion=2。
- 写失败只记录日志：本次会话仍按 engine 的 trusted 结果运行；下次 `initialize` 会再次返回 `migratedFromLegacy`，重试即可。
- 迁移发生在 `mcp/config` 之前；**不需要重启 engine**，因为 engine 本次已按 legacy 匹配放行。

**撤销闭环（防僵尸信任）**：`workspace:setTrust(workspace, false)` 在同一 `lifecycleLock` 内先 `quiesce`（busy 则拒绝），再对 `#desktop-mcp` key 调用 `WorkspaceTrustStore.revoke()` 写 `{state:"revoked"}` 墓碑，**绝不 delete 键**；随后 `supervisor.restart(workspace)`（dispose，不立即 respawn），确保当前正在运行的 MCP 子进程立刻停止，而不是等下次启动。下次启动 engine 读到墓碑 → `restricted / trust_revoked`，不会再回退 legacy 记录。用户重新 Trust 时 `trust()` 用新记录覆盖墓碑。墓碑不自动清理；P1 若做“忘记工作区”，必须同时删除 legacy 记录，否则僵尸会复活。

**Revoke 不触发新 engine**：`workspace:setTrust(false)` 不得为了拿 `key`/`fingerprint` 先调用 `ensureTrustState()` 启动一个 trusted engine；`workspaceKey` 可由 canonical path 计算，墓碑不需要 fingerprint。顺序固定为：取 `lifecycleLock` → 若已有 engine 则 `quiesce`（busy 拒绝，不杀 live turn）→ 写 `{state:"revoked"}` → `supervisor.restart()` dispose → 释放锁。只有 Trust=true 才需要 engine 返回 desktop fingerprint（可先 quiesce，再 `ensureTrustState` 读一次，再写记录并走 revision 循环）。

**已发布版本的残留窗口（诚实记录）**：v0.1.88 / v2.0.94 的 Revoke 是 `delete`，没有墓碑。升级到 v0.9 后，这类被撤销过的 workspace 首次启动会因“无记录 + legacy 匹配”被一次性迁移回 trusted；用户再次 Revoke 后即持久生效。这是无法从现有文件区分的既成事实，不宣称完全消除。

**并发与幂等**：迁移判定在 engine（只读），写入在 Desktop（单写者）；同一 workspace 的并发启动由 `EngineSupervisor.acquire()` 的 `creating` Promise 共享，`applyMigration` 自身幂等（desktopKey 已存在即返回）；多 workspace 并发只在 `WorkspaceTrustStore` 的串行队列里排队，不会互相覆盖。

**验证**：§11.9 T2（迁移后 Revoke → 重启仍 restricted，且 legacy 记录未被修改）。

### 4.5 与现有 `MCP.json` 的迁移/兼容

**读取边界**：Desktop 不监视、不自动读取这些文件；只有用户点击 Import 时读取一次，用于预览和复制。导入后两边独立，Desktop 不写回、不删除原文件。

| 场景 | 行为 |
|---|---|
| 已有 `.core-ai/MCP.json`（裸 map） | 不自动加载；UI 显示 “CLI config detected” + Import 按钮；导入时兼容裸 map |
| 已有 `.core-ai/MCP.json`（`mcpServers` 包装） | 同上；导入 `mcpServers` |
| 已有 `.core-ai/mcp.json`（小写） | 同上；导入时读取小写文件 |
| 根目录 `MCP.json`/`mcp.json` | 不读取；UI 可提示“root MCP.json affects CLI trust but is not used by Desktop” |
| 旧 `agent.properties#mcp.servers.json` | 不自动加载；提供 “Import from agent.properties”；不修改原文件 |
| 用户级 `~/.core-ai/MCP.json` | 不存在此设计；如果用户手工创建，Desktop 不读取 |
| 导入 Claude Desktop / Cursor `mcpServers` | 支持；粘贴/文件导入；多 server 按 key 命名 |
| 导出 | 输出 `{"mcpServers":{...}}`；secret 保持 `${env:NAME}`，不含明文 |
| 未知传输/字段 | 保留并提示“当前版本不支持，engine 可能忽略”；不静默删除 |
| 双向同步 | 不做；导入后两边独立；需要更新时重新导入 |

**迁移原则**：只读、复制、不删除、不改写。Desktop 不能因为“导入”就修改 CLI 的配置；用户要清理 CLI 文件时自己处理。

### 4.6 Secret 解析与注入

- 语法：`${env:NAME}`，只支持整个值或值内嵌（如 `Bearer ${env:TOKEN}`）；不支持默认值、嵌套、命令替换。
- **展开范围（v0.9 收紧，安全边界）**：**只允许 `env` 的值和 `headers` 的值**。
  - `url`、`endpoint`、`command`、`args` 一律**不展开**；出现 `${env:` 即校验失败 `MCP_SECRET_UNSUPPORTED_LOCATION`（字段名进错误，值不回显）。
  - 理由：连接异常/HTTP 客户端异常经常把完整 URI 或 argv 打进 message，而 `CliLogger` 的 WARN/ERROR 会同时写文件与 stderr，Desktop 又把 stderr 原样转 `engine:log`；URL 内展开 secret 无法靠局部脱敏保证 AC3。`args` 还会暴露在进程列表。需要 token 的 server 应通过 `env` 读取（多数 MCP server 支持）。
  - 这是相对 v0.6 的功能收缩，列入 U18；若用户选择放开，必须先落地 §7.4 的全链路 secret 值脱敏器并单独评审。
- Desktop 模式：
  - 按当前 workspace、当前 server 从 secret store 取值。
  - `mcp/secrets` 形态：`{servers: {name: {ENV: value}}}`。
  - 缺失变量 → 该 server `INVALID`/`FAILED`；错误只含变量名。
  - **不回退** `process.env`；不同 workspace 的 secret 不进入本 engine。
- CLI 模式：没有 Desktop secret map；保持现状，**不展开 `${env:NAME}`**（字面量传给 server）。如果 CLI 用户需要 secret，使用自己的环境变量或字面值（与今天一致）。
- **保留 env 名（对所有 `definition.env` key 生效，包括非 secret 值）**：`PATH`、`HOME`、`USERPROFILE`、`SYSTEMROOT`、`WINDIR`、`TEMP`、`TMP`、`APPDATA`、`LOCALAPPDATA`、`PROGRAMDATA`、`COMSPEC`、`PATHEXT`、`JAVA_HOME`、`NODE_OPTIONS`、`NODE_PATH`、`LD_PRELOAD`、`LD_LIBRARY_PATH`、`DYLD_INSERT_LIBRARIES`、`DYLD_LIBRARY_PATH`、`BASH_ENV`、`ENV`、`PYTHONPATH`、`RUBYOPT`、`PERL5OPT`、任何 `CORE_AI_*`。`${env:NAME}` 的 NAME 同样受此约束。错误码 `MCP_ENV_NAME_RESERVED`。
  - 不能只校验 secret 名：普通 `definition.env` 里的 `NODE_OPTIONS`/`LD_PRELOAD`/`COMSPEC` 同样能劫持子进程加载或命令解释器。
- Windows env name 大小写不敏感：校验/注入按大小写不敏感去重；POSIX 保持大小写敏感。
- 日志与回显：任何路径都不打印值；`mcp/secrets` 请求/响应不进日志/trace；`mcp/status`、`mcp/probe/result` 的错误只含变量名/字段名；URL 展示时去掉 query 与 userinfo。

### 4.7 变更影响矩阵

| 变更 | 写文件 | 改 trust 指纹 | 影响范围 | 需要重启 |
|---|---|---|---|---|
| 添加/编辑/删除当前 workspace server | Desktop store | **否** | 仅当前 workspace | 是（当前 engine，安全点） |
| 启用/禁用当前 workspace server | Desktop store | **否** | 仅当前 workspace | 是（当前 engine，安全点） |
| 修改 secret | Desktop secret store | **否** | 仅当前 workspace | 是（当前 engine，重新注入） |
| 导入 CLI `MCP.json` | Desktop store | **否** | 仅当前 workspace | 是（当前 engine） |
| 编辑 CLI `MCP.json` | 用户/CLI | **是（仅非 Desktop `app-server` 的 trust）**；Desktop 模式指纹排除该文件 | 该 `app-server` 模式的行为；Desktop 不变 restricted | 不影响 Desktop 的 MCP store 或 Desktop trust；见 U17（推荐 B）；交互式 CLI 不参与 trust |
| 切换 workspace | 无 | 否 | UI 切到另一份 store | 目标 engine 懒启动/已有 engine 不变 |
| 信任/撤销 workspace | trust record | 记录变化 | 仅当前 workspace | 是（当前 engine） |

**注意**：如果 CLI 的 MCP 配置是 inline 在 `.core-ai/agent.properties`（`mcp.servers.json`），Desktop 模式仍会把该文件纳入指纹（它可能含其他可执行设置）；此时编辑 inline MCP 可能让 Desktop restricted。用 `.core-ai/MCP.json` 存放 CLI MCP 可以实现“CLI 编辑不影响 Desktop”；inline 方式没有这个保证。

### 4.8 Engine 接入点（提案，全部 Desktop-only）

| 位置 | 变更 |
|---|---|
| `core-ai-cli/src/main/java/ai/core/cli/appserver/AppServerCommand.java` | 新增 `--desktop-mcp` 选项；仅该模式启用 Desktop MCP 分支 |
| `core-ai-cli/src/main/java/ai/core/cli/workspace/WorkspaceTrust.java` | 新增 mode 参数：Desktop 模式指纹排除 `.core-ai/MCP.json`/`mcp.json`/根 `MCP.json`/`mcp.json`，trust record key 加 `#desktop-mcp`；**删除写盘路径，只读评估**；识别 `revoked` 墓碑；返回 `migratedFromLegacy` + `migration{legacyKey, legacyFingerprint, desktopKey, desktopFingerprint}`；非 Desktop 模式不变 |
| `core-ai-cli/src/main/java/ai/core/cli/appserver/EngineBootstrap.java:178-198` | 当 `--desktop-mcp`：调用 `CliAppHelper.mergeWorkspaceConfig(..., includeWorkspaceMcpFile=false)`，**不读 workspace `MCP.json`**；仍合并 `agent.properties` 的其他键；然后 `removeProperty("mcp.servers.json")` 丢弃 inline 值 |
| `core-ai/src/main/java/ai/core/bootstrap/AgentBootstrap.java:231-254` | 新增 `deferMcp` 分支：创建空 `McpClientManager`、注册到 `BootstrapResult` 和 `McpClientManagerRegistry`、不 warmup；**不能被“无 `mcp.servers.json` 就 clear registry”的旧分支清掉**；CLI 默认分支不变 |
| `core-ai-cli/src/main/java/ai/core/cli/appserver/AppServerEngine.java` | 新增 `mcp/config`、`mcp/secrets`、`mcp/finalize`、`mcp/status`、异步 `mcp/probe/start/result/cancel`；Desktop 模式 capability `mcp_management_v1`；**Desktop 模式 `initialize` 不启动 scheduler，由 `mcp/finalize` 启动**；`EngineScheduler.start()` 幂等 |
| `core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java:298-305` | Desktop 模式不注册 `AddMcpServerTool`；CLI 交互模式不变 |
| `core-ai/src/main/java/ai/core/mcp/client/McpServerConfig.java` | 新增可选 secret map 参数，**只对 `env`/`headers` 值做 `${env:NAME}` 展开**；`url`/`endpoint`/`command`/`args` 含占位符时抛校验错误；不传 map 时保持 CLI 现状（不展开，字面量传给 server）；解析异常只记录字段名/长度，不打印原值 |
| `core-ai/src/main/java/ai/core/mcp/client/McpClientManager.java` | 逐 server 错误收集；审计 `close()` 的全局 Reactor 副作用；跨 server 工具名排序/冲突；Desktop 模式 `warmup` 幂等（AtomicBoolean）并用专用 executor，不用 common ForkJoinPool；**修复心跳门控（`heartbeatTask != null`）与 `createClient()` 认证错误判定**；`reconnectNow()`/`createClient()` 成功后刷新 tool snapshot；收到 `tools/list_changed` 时后台刷新 |
| `core-ai/src/main/java/ai/core/tool/registry/ToolRegistry.java:99-121` | 两阶段注册：先所有非 MCP provider，再 MCP；MCP 不覆盖非 MCP；>64 名称拒绝；提供 `materialize` 的“非 MCP 视图”，供 helper reserved 名称计算；`derive()` 不得绕开两阶段过滤 |
| `core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java:364-370` | `buildHelperProvider` 的 `reserved` 只收集**非 MCP** provider 的工具名；MCP 工具不得迫使 helper 改名（避免 warmup 前后命名不确定） |
| `core-ai/src/main/java/ai/core/tool/mcp/McpToolProvider.java:72-90` | Desktop 模式改为读非阻塞 tool snapshot；`map.put` 改排序后 `putIfAbsent`；CLI 模式保持 `EVERY_TURN` + `safeListTools` |

**明确不改 CLI 默认路径**：`CliMcpConfig.java` 的 CLI 调用、`CliAppHelper.mergeWorkspaceConfig` 的默认 `includeWorkspaceMcpFile=true`、`LocalToolRuntime` 的 MCP 合并、`AcpAgentRunner` 的 MCP 行为、`app-server --config` 语义。只给 `EngineBootstrap` 增加 `includeWorkspaceMcpFile=false` 的 Desktop 分支；CLI 调用仍为 true。

## 5. 数据模型与持久化

### 5.1 文件布局

| 文件 | 权限 | 内容 | 谁读 |
|---|---|---|---|
| `<userData>/mcp/workspaces/<sha256>.json` | 0600（目录 0700） | 单个 workspace 的 server 定义 + enabled + 元数据 | Desktop Main only |
| `<userData>/mcp/secrets/<sha256>.json` | 0600（目录 0700） | 单个 workspace 的 safeStorage 密文；无明文 | Desktop Main only |
| `<userData>/mcp/README`（可选） | — | 说明该目录是 Desktop 私有，CLI 不读 | 用户 |

- 文件名 = `sha256(workspaceKey)`；`workspaceKey` 用 engine 返回的 `trustState.workspaceKey`（`WorkspaceTrust.canonicalKey`：`toRealPath`，失败则 `toAbsolutePath().normalize()`）。不要在 Node 侧另算 canonical path，避免 Windows 盘符大小写/短路径/junction 不一致。
- `trustState.key` 是 **trust record key**（`<workspaceKey>#desktop-mcp`），只用于写/读 `workspace-trust.json`；不要拿它当 MCP store 文件名。
- 读取时校验文件内 `workspaceKey` 与当前 `trustState.workspaceKey` 一致；不一致视为损坏/不匹配，不加载，提示用户。
- 拿不到 `trustState.workspaceKey` 时，禁止写操作；读/删除可回退到 `index.json`（见下）。
- **索引**：`<userData>/mcp/index.json` 保存 `{version, workspaces: {<normalizedPath>: <workspaceKey>}}`，在 `initialize` 拿到 `trustState.workspaceKey` 时即 upsert（Windows key 小写归一），不等第一次保存。engine 不可用时，`McpService` 用 UI 的 normalized path 查索引，允许只读列表/删除/导出；找不到则显示 “engine unavailable; cannot locate this workspace's MCP config”。索引不含 secret。
  - **并发写**：`ScheduleWaker` 会 `Promise.all` 同时拉起多个 workspace engine，`initialize` 的 upsert 必须进入 `index.json` **独立的串行队列**（不要和 config/secret 的文件队列混用），并走 temp → fsync → rename；禁止“读-改-写”裸覆盖。
  - **损坏自愈**：解析失败时先备份为 `index.json.corrupt-<ts>`，再从 `workspaces/*.json` 的 `workspaceKey` 重建；重建失败只影响离线定位，不影响已加载 workspace。
  - 索引写入失败不能让 `initialize` 失败；只记录 Main 日志。
- **身份统一**：`McpService` 先用 `supervisor.ensureTrustState(workspace)` 拿 `trustState.workspaceKey`（store key）和 `trustState.key`（trust record）；**`EngineSupervisor` 内部必须对 UI 传入的 workspace 做统一 key 归一**（`path.resolve`、去尾分隔符、Windows 盘符/大小写归一），`engines`/`creating`/生命周期锁全部用归一后的 key，避免同一目录的 `C:\WS\` / `C:\ws` 触发两个 engine 或 `EngineAlreadyRunningException`。MCP store 仍以 engine 返回的 `trustState.workspaceKey` 为准（canonical realpath 可能进一步解析 junction，不能只靠 Node 归一）。
- **懒启动边界**：`mcpList` 为解析 `workspaceKey` 可能触发该 workspace 的 engine 懒启动；这不写配置、不重启、不影响其他 workspace。若要求“仅打开 Settings 不启动 engine”，P1 可先用 `index.json` + `path.resolve` 读，缺失 key 时再启动。
- **重启闭环**：`supervisor.restart(workspace)` 只 dispose，不会自动拉起；MCP 保存后必须再 `ensureTrustState(workspace)`，否则 UI 会看到“engine 已停止”。
- 一个 workspace 一个文件；删除 workspace 不自动删除文件（P1 清理），避免误删。

### 5.2 Store Schema

```json
{
  "version": 1,
  "generation": 7,
  "workspaceKey": "C:\\work\\project-a",
  "updatedAt": "2026-11-26T10:00:00.000Z",
  "servers": {
    "github": {
      "enabled": true,
      "definition": {
        "command": "npx",
        "args": ["-y", "@modelcontextprotocol/server-github"],
        "env": {
          "GITHUB_PERSONAL_ACCESS_TOKEN": "${env:GITHUB_PERSONAL_ACCESS_TOKEN}"
        }
      },
      "createdAt": "2026-11-26T09:58:00.000Z",
      "updatedAt": "2026-11-26T10:00:00.000Z"
    },
    "remote-example": {
      "enabled": false,
      "definition": {
        "url": "https://mcp.example.com",
        "endpoint": "/mcp",
        "headers": {
          "Authorization": "Bearer ${env:EXAMPLE_MCP_TOKEN}"
        },
        "connectTimeout": 15,
        "requestTimeout": 90
      }
    }
  }
}
```

字段：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `version` | number | 是 | 当前 1；不匹配时只读并提示升级，不覆盖 |
| `generation` | number | 是 | 单调递增；与 secret store 的同名 generation 配对，用于崩溃对账（§5.4） |
| `workspaceKey` | string | 是 | engine 的 canonical key；用于诊断和校验 |
| `servers.<name>.enabled` | boolean | 是 | 启停；不传给 engine 配置文件 |
| `servers.<name>.definition` | object | 是 | engine 兼容的 server 配置；只放无 secret 的值 |
| `servers.<name>.confirmedCommandHash` | string | 否 | 上次用户确认的 command/args/env 名称哈希；不写 `settings.json` |
| `definition.command` | string | stdio 必填 | 不展开 `${env:}` |
| `definition.args` | string[] | 否 | **不展开** `${env:NAME}`（v0.9 收紧） |
| `definition.env` | `object<string,string>` | 否 | 值支持 `${env:NAME}`；key 受保留名约束 |
| `definition.url` | string | HTTP/SSE 必填 | **不展开** `${env:NAME}`（v0.9 收紧） |
| `definition.endpoint` | string | 否 | **不展开** `${env:NAME}`（v0.9 收紧） |
| `definition.transport` | string | 否 | `sse` 显式 SSE；其他/缺省 Streamable HTTP |
| `definition.headers` | `object<string,string>` | 否 | 值支持 `${env:NAME}` |
| `definition.connectTimeout` | number | 否 | 秒，默认 10 |
| `definition.requestTimeout` | number | 否 | 秒，默认 60 |
| `definition.initializationTimeout` | number | 否 | 秒，默认 60 |
| `definition.autoReconnect` | boolean | 否 | 默认 true |
| `definition.maxReconnectAttempts` | number | 否 | 默认 3 |
| `definition.reconnectInterval` | number | 否 | 秒，默认 5 |
| `definition.heartbeat` | number/boolean | 否 | 默认开启，30s |
| `definition.heartbeatTimeout` | number | 否 | 秒，默认 10 |
| `description` | string | 否 | Desktop 显示用；不传给 engine |

禁止：

- 不写 `enabled` 到 `definition`（engine 不认识，且会污染 CLI 兼容 schema）。
- 不写 secret 明文；只写 `${env:NAME}`。
- 不写 `sandbox_hosted`。

### 5.3 Secret Schema

```json
{
  "version": 1,
  "generation": 7,
  "workspaceKey": "C:\\work\\project-a",
  "servers": {
    "github": {
      "GITHUB_PERSONAL_ACCESS_TOKEN": {
        "cipher": "base64...",
        "hint": "••••abcd",
        "updatedAt": "2026-11-26T10:01:00.000Z"
      }
    }
  }
}
```

- Key 是 server name；同一 workspace 内一个 server 的 env 名唯一。
- `cipher` = `safeStorage.encryptString(value)` 的 base64；不存明文、不存可逆混淆。
- `hint` 只保留末 4 位；短值显示 `••••`。
- `generation` 必须与同一 workspace 的 config store `generation` 相同；不一致时启动对账（§5.4）。
- `safeStorage.isEncryptionAvailable()` 为 false：拒绝保存 secret 字段；无 secret 的配置仍可保存/运行。
- Linux 上若 `safeStorage.getSelectedStorageBackend()` 为 `basic_text`，说明没有可用 keyring，`basic_text` 使用硬编码固定密钥，本质是可逆混淆，与 §5.3“不存可逆混淆”冲突。**v0.9 推荐 U16 选 B：默认拒绝保存 secret**，UI 指引安装 GNOME Keyring/KWallet；只有用户显式勾选“我知道这是弱存储”的风险豁免才允许落盘（该豁免记录在 secret store 的 `weakStorageAcknowledged`，不写 settings）。U16 最终由用户拍板（见 §12.2）。
- 解密失败（换机器、DPAPI 失效）→ 视为缺失；UI 提示重新输入，不自动删除其他 secret。
- secret 文件损坏 → 视为空并提示；不覆盖原文件。

### 5.4 原子写、并发与版本

- **expectedHash 覆盖两个文件**：每次 `mcpSave`/`mcpSecretSet`/`mcpDelete` 前记录 config store 与 secret store 的 SHA-256（`expected.configHash`、`expected.secretHash`）。
- **复核时机**：`expectedHash` 必须在原生确认弹窗返回之后、**进入该 workspace 的写队列锁内**重新读取并比对；任一变化 → `MCP_STORE_CHANGED`，UI 显示 Reload，不覆盖外部编辑。弹窗期间的外部修改不能靠弹窗前的 hash 放行。
- 同一进程内按 workspace 串行化写入（Promise queue）；config、secret、index 使用不同队列，避免互相阻塞。
- **两阶段提交（journal + generation）**，解决两次 rename 之间崩溃/断电导致“新密钥 + 旧 URL”：
  1. 计算 `generation = current + 1`；在内存构造两份目标文档（config 不含 secret，secret 只含 ciphertext），**两份都写同一 generation**（即使其中一份内容未变，也重写以保持配对）。
  2. 写 `<userData>/mcp/pending/<workspaceHash>.json` 日志：`{generation, configDocument, secretDocument, configHashBefore, secretHashBefore, createdAt}`。日志仅含密文，0600，temp → fsync → rename；写日志失败即中止，不动正式文件。
  3. 依次写 secret store、config store（各自 temp → fsync → rename）。
  4. 两份都成功后删除 journal。
- **启动对账**：发现 journal 时按以下规则恢复，绝不半应用：
  - 两份文件都已是 `generation` 且内容与 journal 一致 → 删除 journal。
  - 任一文件仍是旧 generation → 用 journal 重放两份（幂等），再删除 journal。
  - 一份已是新 generation、另一份旧 → 以 journal 为准重放两份。
  - journal 解析失败 → 不修改正式文件；把该 workspace 标为 `MCP_STORE_INCONSISTENT`，MCP 禁用并提示用户选择“用磁盘现状”或“丢弃未完成提交”；禁止静默继续。
- **Windows rename 语义**：覆盖已有文件时 `rename` 可能被退化为 `rm + rename`（杀毒/索引器），因此不能把“两次 rename 成功”当作原子提交；恢复能力由 journal 提供，而不是依赖 rename 原子性。
- 写入失败保留 temp/journal 供诊断；journal/temp 不得含明文 secret（只有 safeStorage 密文）。
- 备份：仅在导入覆盖/迁移时生成 `.bak-<timestamp>`；普通编辑依赖 journal 与用户备份。
- 读取上限：1 MiB/文件；超过拒绝并提示，防止巨大 JSON 卡死 Main/Renderer。
- JSON 格式化：2 空格、UTF-8、末尾换行；server key 保留用户顺序，UI 可排序显示。
- **验证**：§11.9 T4 覆盖连续保存 + 崩溃注入；单测覆盖 journal 四种恢复分支。

### 5.5 导入/导出

导入：

- 接受 `{"mcpServers":{...}}`（Claude Desktop / Cursor）、裸单 server 配置、裸多 server map。
- 单 server 且无 key：要求用户填 name；建议名从 `name`、`args` 首个非 flag token、URL host 推导。
- 多 server：key 为 name；请求里的 name 忽略。
- 冲突：Skip existing / Replace existing / Rename with suffix（默认 Skip）。
- 校验：每个 server 单独校验；全部通过才写（或明确 partial import）。
- Secret：检测到敏感项（`Authorization`、`*TOKEN*`、`*KEY*`、`*SECRET*`、`*PASSWORD*`）必须选择 “Store as secret” 并输入/确认变量名，否则该 server 不能导入；非敏感值可保留明文并标 `non-secret`。
- 导入不会写回 CLI 文件；只写 Desktop store/secret store。

导出：

- 输出当前 workspace 的 `{"mcpServers":{...}}`；保留 `${env:NAME}`，绝不导出 secret 值。
- 可选 “Export for Claude/Cursor”（同形状；字段尽量保留）。
- 导出前提示 “Secrets are not included; set these environment variables on the target machine: …”。

### 5.6 校验规则

| 规则 | 错误码 |
|---|---|
| name 非空，`[A-Za-z0-9][A-Za-z0-9._-]{0,63}` | `MCP_NAME_INVALID` |
| stdio 必须有 `command`，不能同时有 `url` | `MCP_TRANSPORT_INVALID` |
| HTTP/SSE 必须有 `url`，不能同时有 `command` | `MCP_TRANSPORT_INVALID` |
| `args` 必须是字符串数组 | `MCP_ARGS_INVALID` |
| `env`/`headers` 必须是 string→string | `MCP_ENV_INVALID` |
| `${env:NAME}` 的 NAME 匹配 `[A-Za-z_][A-Za-z0-9_]*` | `MCP_SECRET_NAME_INVALID` |
| `${env:NAME}` 只允许出现在 `env`/`headers` 的值；`url`/`endpoint`/`command`/`args` 出现即拒绝 | `MCP_SECRET_UNSUPPORTED_LOCATION` |
| 不允许保留 env name（对**所有** `definition.env` key 与 `${env:NAME}` 生效） | `MCP_ENV_NAME_RESERVED` |
| Desktop 模式下某 server 引用的 `${env:NAME}` 不在其 secret store 中 | `MCP_SECRET_MISSING` |
| 同一 server 的 env 对象出现大小写近似的重复 key（Windows） | `MCP_ENV_DUPLICATE` |
| 超时为正数、上限 600s | `MCP_TIMEOUT_INVALID` |
| URL 必须 `http://` 或 `https://`（本地回环允许 http） | `MCP_URL_INVALID` |
| header 名称/值不得含 `\r`/`\n` | `MCP_HEADER_INVALID` |
| `command`/args 不得含 `\0`/`\r`/`\n`；Windows 仅对真正走 `cmd.exe` 的 `.cmd`/`.bat` 与 `npx`/`npm`/`pnpm`/`yarn`/`bun` 拒绝 `command` 本体和 args 中的 `&|<>^%!"` 及未包裹的 `()`；`node` 直启不套用 | `MCP_ARG_UNSAFE`（固定文案，不回显字符/下标/值） |
| 走 `cmd.exe` 的 `command` 含未引号空格，无法安全判定为单个可执行文件 | `MCP_COMMAND_UNSAFE`（固定文案） |
| 不允许 `sandbox_hosted` | `MCP_TRANSPORT_UNSUPPORTED` |
| 未知字段 | 保留 + `MCP_UNKNOWN_FIELD` 警告（不阻断） |
| 文件过大/JSON 非法 | `MCP_STORE_PARSE_ERROR` |

## 6. 生命周期

### 6.1 启动与停止

- **Engine 启动（Desktop 模式）**：
  1. EngineBootstrap 因 `--desktop-mcp` 调用 `mergeWorkspaceConfig(..., includeWorkspaceMcpFile=false)`，**不读 workspace `MCP.json`**；仍合并 `agent.properties` 的其他键，然后丢弃 `mcp.servers.json`（inline），不创建文件型 MCP manager。
  2. `AgentBootstrap` 创建空 `McpClientManager`，注册到 `BootstrapResult`，不 warmup、不启动心跳。
  3. `initialize` 返回 `mcp_management_v1`、`trustState`；**不启动 scheduler**。Desktop 模式必须在配置/secret 就绪后才启动 scheduler，避免定时任务在 MCP 未就绪时抢跑。
  4. Desktop 在 `ready` 屏障内调用 `mcp/config`（当前 workspace 的 enabled server 定义），再调用 `mcp/secrets`（按 server 分组的 secret，可空），最后调用 `mcp/finalize`。
  5. engine 校验配置、逐 server 隔离错误、存入内存；`mcp/secrets` 立即返回并异步 `warmup()`。
  6. 仅当 `workspaceTrusted` 启动 scheduler；标记 `mcpReady=true`。
  7. **失败不阻塞工作区（仅限活进程的业务失败）**：`mcp/config` 校验失败或 `mcp/secrets` 业务失败时，engine 仍完成 `initialize`/`ready`，MCP 标记 unavailable；会话可正常使用（无 MCP 工具），UI 显示错误。不能因为 MCP 配置错误让整个 workspace 打不开。**若 RPC 期间进程退出或 stdout 关闭（或超时后 `client.isRunning === false`），属于“engine 已死”，不适用本降级**：Desktop 必须 reject 本次创建、删除 `engines`/`creating` 并 kill/清理（§9.4/§9.7）。**超时但进程仍存活**是业务降级，不能误判为死亡；两者以每次 RPC 后的 `isRunning` 为准。
  8. **终态信号**：无论 config/secrets 成功、空还是失败，Desktop 都必须调用一次 `mcp/finalize` 作为 MCP 初始化终态；engine 收到后**必须启动 scheduler（仅 trusted，幂等）并置 `mcpConfigured`/`mcpReady`**。`mcp/finalize` 若发现 config 已加载但尚未触发 warmup，用空 secret map 触发一次异步 warmup。若 Desktop 不发 finalize：engine 以“最后一次 MCP RPC 后 10s 静默 / 首次 initialize 后 30s”兜底 finalize。否则定时任务会永久停摆、首 turn 白等。**scheduler 可能在 warmup 完成前触发**：定时任务按 snapshot 的可用子集执行，不阻塞等待完整 MCP；需要完整 MCP 的定时任务在 P1 增加 readiness 等待。
  9. **兜底 finalize 不得锁死首次 secrets（v0.9 修正）**：兜底 finalize 用空 map 触发的 warmup 只是“先跑起来”，**不消耗 Desktop 的首次 `mcp/secrets` 配额**。engine 用独立的 `secretsDeliveredByDesktop` 标志：Desktop 首次送达非空 map 时仍然接受，并对因 `MCP_SECRET_MISSING` 失败的 server 重新 warmup；只有“Desktop 已成功送达过一次、第二次内容不同”才返回 `MCP_SECRETS_ALREADY_LOADED`。`mcp/status` 返回 `fallbackFinalized`、`secretsDelivered`、`degradedServers`，Desktop 若在自己的 secrets 尚未送达时看到 `fallbackFinalized=true`，立即补发一次并重试受影响的 server。这样 Linux keyring 解锁超过 10s/30s 不会让含 secret 的 server 永久失活。
  10. **调用顺序**：`mcp/config` **从未调用**时，`mcp/secrets` 返回 `MCP_CONFIG_NOT_LOADED`；config 已调用但失败时，`mcp/secrets` 接受空 map（no-op）。`mcp/finalize` 任何时候都可调用；`mcp/config`/`mcp/finalize` 可重复调用但内容/结果幂等，不同 config 则 `MCP_CONFIG_ALREADY_LOADED`；空配置合法（表示该 workspace 没有 MCP）。
  11. **等待可取消（v0.9 修正）**：会话 driver 线程在枚举工具前最多等 10s `mcpConfigured` 的等待必须接受 `turnToken`/中断信号；用户点 Cancel 或 `session/cancel` 到达时立即退出等待，不得卡满 10s。该等待放在 Desktop-only 的可选钩子 `awaitMcpConfigured(timeout, cancellationToken)` 中，`core-ai` 公共模块不反向依赖 Desktop。
- **CLI 启动**：没有 `--desktop-mcp`，走旧路径（文件合并 + eager warmup + `add_mcp_server`）。
- **Engine 停止**：`McpClientManager.close()` 关闭所有 client、销毁 stdio 进程树；现有 `McpClientService` 已处理 Windows `taskkill /F /T` 和孤儿进程。
- **Desktop 退出**：`EngineSupervisor.shutdownAll()` 关闭各 workspace engine；MCP 子进程随 engine 退出。
- **禁用/删除**：写 Desktop store → 当前 workspace 安全点重启；旧进程随 engine 退出。

### 6.2 Workspace / session 隔离

| 维度 | P0 行为 | 说明 |
|---|---|---|
| Workspace | 每 workspace 一个 engine、一份配置、一组 MCP 进程/secret | A 的 server 不出现在 B；A 的 secret 不进 B 的 engine |
| Session | 同一 workspace 的所有 session 共享 manager 和进程 | 现有 `CliAgent` 全局 `McpToolProvider`；P0 不做 session 隔离 |
| Agent | 共享 manager；P1 用 tool name allowlist 过滤 | 本地 subagent 的 `tools:` 是名称过滤，不是独立 server 定义 |
| 远程会话 | 不注入本地 MCP | 远程会话使用 server agent 的 ToolRef |
| Server hub | 独立连接与执行 | 不走本地 manager |
| CLI | 不读 Desktop store；不因 Desktop 配置改变 | 两套配置完全独立 |

### 6.3 配置变更的生效

**结论：不复用 `applyProviderReload` 的布尔集合，也不保留 `mcpService` 的 `pendingReload` 集合。** 现有 provider reload（`main.ts:458-499`）在 `providerReloadInFlight.has(workspace)` 时直接 `return false`，且函数末尾无条件删除 `providerPendingReload`；已发布的 `mcpService.reload()`（`mcpService.ts:193-235`）另有 `pendingReload` + 5s×24 重试，重试耗尽后直接删除 pending，store 已改但 engine 仍可能停在旧配置，`mcpTest` 只看到“pending 没了”却不知道实际版本。两者都不是可证明的串行化。v0.9 统一改为 **per-workspace revision 串行循环**，上述布尔/集合路径删除，不保留兼容分支。

**状态（每 workspace，内存）**：

```text
desiredRevision: number   // 每次 store/secret 变更 +1
appliedRevision: number   // 只有“新 engine 已 ready 且 MCP 初始化完成”才前移
reloadLoopRunning: boolean
reloadState: idle | reloading | waiting_turn | stuck | failed
lastReloadError?: McpError
shutdownAllInProgress: boolean
```

**写入路径**：

1. `mcpSave`/`mcpSetEnabled`/`mcpRemove`/`mcpSecretSet` 先完成 store 原子写，成功后 `desiredRevision++`；若 `reloadState` 是 `stuck`/`failed`，同时置 `idle`（新变更视为重试，否则循环不会再启动）。返回本次 `{revision}`（不是全局 revision，而是该 workspace 的）。
2. `void runReloadLoop(workspace)`；该函数单飞，已在跑则直接返回（新 revision 由循环条件覆盖，不需要 pending 集合）。

**`runReloadLoop` 伪代码**：

```text
if (shutdownAllInProgress) return;              // 退出阶段不再重启
if (reloadLoopRunning) return;
reloadLoopRunning = true;
try {
  let attempts = 0;
  while (appliedRevision < desiredRevision) {
    const target = desiredRevision;               // 快照；循环末尾会重新读
    if (runningSessionCount(workspace) > 0) {         // 先查再 quiesce，避免无谓阻塞 approve/cancel 3s
      reloadState = waiting_turn;
      await waitForTurnEnd(workspace, 30min);     // 可被 shutdown/新 revision 唤醒
      continue;
    }
    const q = await quiesce(workspace, 3s);
    if (!q.idle) {
      if (q.hasActiveTurn) {
        reloadState = waiting_turn;
        await waitForTurnEnd(workspace, 30min);
        continue;
      }
      // 无活跃 turn 但 quiesce 超时：有界退避，不能永久 pending
      if (++attempts > 3) { reloadState = stuck; lastReloadError = MCP_RELOAD_STUCK; break; }
      await delay([250, 1000, 3000][attempts - 1]);
      continue;
    }
    attempts = 0;
    reloadState = reloading;
    try {
      await supervisor.restart(workspace);          // dispose only
      await supervisor.ensureRunning(workspace, settings.approvalPolicy ?? 'ask'); // ready + MCP init; throws on failure
    } catch (e) {                                   // engine 起不来/ready 失败
      if (++attempts > 3) { reloadState = failed; lastReloadError = toMcpError(e); break; }
      await delay([500, 2000, 5000][attempts - 1]);
      continue;
    }
    appliedRevision = target;                     // 只在这之后前移
    reloadState = idle;
    emit engine:reloaded { workspace, revision: target };
  }
} finally {
  reloadLoopRunning = false;
  if (desiredRevision > appliedRevision && reloadState === idle) void runReloadLoop(workspace);
}
```

**关键语义**：

- **`quiesce` 返回值扩展（API 变更）**：现有 `EngineSupervisor.quiesce()` 返回 `'ok'|'busy'|'unsupported'`（`EngineSupervisor.ts:57-67`），无法区分“无活跃 turn 但超时”和“有活跃 turn”。v0.9 改为 `{ status: 'idle'|'busy'|'unsupported'; hasActiveTurn: boolean }`；`status='idle'` 等价旧 `'ok'`。调用方（reload 循环、`workspace:setTrust`、provider reload）必须同步改，不能继续用字符串比较。
- 循环条件用 `appliedRevision < desiredRevision`，**不再有 pending 布尔值**；重启期间的新保存只会把 `desiredRevision` 抬高，循环自然再跑一轮，不会丢。
- **API 契约**：`supervisor.ensureRunning()` 已存在（`EngineSupervisor.ts:46`），v0.9 把它的语义从“spawn 完成”扩展为“engine ready 且 `mcp/config`→`mcp/secrets`→`mcp/finalize` 已结束或按 §9.4 降级完成”；失败时抛带 `code` 的错误，调用方签名仍是 `Promise<void>`。`restart()` 仍只 `dispose`，随后必须 `ensureRunning()`，与现有 `main.ts` 的重启闭环一致。
- **lifecycle mutex**：每个 workspace 一个 `lifecycleLock`（与 `creating` 不同，覆盖 quiesce/restart/trust 写入）。MCP revision 循环、`workspace:setTrust`、provider reload 共用同一把锁；**每个 iteration 只在 `quiesce` → `restart` → `ensureRunning` 之间持锁；`waiting_turn` 的 30min 等待前必须释放，醒来重新取锁**，否则 `setTrust` 会被长时间阻塞。`workspace:setTrust` 的 quiesce 与 trust 写入必须在同一个临界区，避免与 MCP reload 互相踩踏。实现时必须保证 `ensureTrustState()` 不反向获取该锁（否则死锁）：它只做只读 trust 评估/懒启动，不参与 quiesce/restart 临界区。`approvalPolicy` 一律传 `settings.approvalPolicy ?? 'ask'`，禁止使用 `ensureTrustState()` 的默认值。
- `quiesce` 返回 `idle` 但实际有卡住的 turn 时，走 `stuck` + `MCP_RELOAD_STUCK`，UI 提供 Retry / Force restart；不得让 `mcpTest` 永久等。`waitForTurnEnd(workspace, 30min)` 超时同样置 `stuck` 并退出循环（不无限等待）；下一次保存或用户 Retry 会重新置 `idle` 并启动循环。
- `appliedRevision` 只在 engine `ready` 且 `mcp/config`→`mcp/secrets`→`mcp/finalize` 全部完成后前移；MCP 配置失败但 engine 可用时，仍算“已应用”（配置错误已进入 `mcp/status`），避免无限重启。
- `shutdownAllInProgress` 由 `shutdownAll()` 置位；循环在下次检查点退出，不 spawn 新 engine。Desktop 退出后下次启动从 `appliedRevision=0` 重新加载 store，无需持久化 revision。
- 不遍历其他 workspace；不调用 `shutdownAll`。
- restricted：不发送 config/secrets；UI blocked；用户 Trust 后走同一循环（`workspaceSetTrust` 先 `quiesce`，再写 trust，再 `desiredRevision++`）。
- **`Save and test`**：`mcpSave` 返回 `{revision}`；`mcpTest` 先等 `appliedRevision >= revision`（监听 `engine:reloaded` 且 revision 匹配，超时 30s），再调 `mcp/probe/start`；超时返回 `MCP_RELOAD_PENDING` + 当前 `reloadState`，不再永久拒绝。
- **验证**：§11.9 T4 覆盖“连续保存 + quiesce 超时且无活跃 turn + 新 engine 就绪”全链路。

### 6.4 健康检查

- **连接状态**：`getAllStates()` 暴露 `NOT_CONNECTED/CONNECTING/CONNECTED/DISCONNECTED/RECONNECTING/FAILED`。
- **Warmup 执行器**：Desktop 模式用专用有界 executor（或 virtual threads）做 connect + `listTools`，不要用 `parallelStream()` 的 common ForkJoinPool；否则慢 server 会占满公共池，拖慢其他异步任务。
- **心跳**：默认 30s；`McpConnectionMonitor` 对 CONNECTED 且启用 heartbeat 的 client 做 ping；失败触发重连。
- **重连**：`autoReconnect=true`，单轮最多 3 次，指数退避 5s→60s，jitter ±10%；401/403 等认证错误标记永久失败。非认证 `FAILED` 会在心跳周期重置并再次尝试（`McpConnectionMonitor.java:114-134`）；UI 显示 `retrying`，不承诺“永久停止”。
- **手动刷新**：P0 UI “Refresh status” 调 `mcp/status`；不主动连接。P1 加 `Reconnect`。
- **健康检查不替代工具调用成功**：CONNECTED 只表示握手成功；工具可能仍失败。

### 6.5 崩溃隔离

- 单个 stdio MCP server 崩溃：
  - `McpClientService` 检测进程退出，client 状态 FAILED；engine 不退出。
  - 心跳/重连尝试恢复；单轮超过 3 次后 FAILED，但非认证错误会在后续心跳周期再试；UI 显示 `retrying`。
  - 其他 server/工具不受影响（manager 按 server 隔离 client）。
  - 崩溃循环可能持续占用重连线程/日志；P0 用禁用/删除止损，P1 评估有界重试。
- 单个工具调用超时：
  - 默认 60s `requestTimeout`；同一 server 的工具调用串行（`McpClientService` `synchronized`），其他 server 不受影响。
- 恶意/失控 server 大量输出：
  - SDK 日志被 CLI muted；子进程 stderr 可能进入 engine 日志；P0 加日志大小上限/尾部读取。
- Engine 崩溃：
  - `EngineSupervisor` 检测退出，下次调用重新 spawn；MCP 子进程由 engine 退出清理。
- P0 **不提供** CPU/内存/文件/网络隔离；见 §7.7。

### 6.6 工具发现缓存

- Engine：`McpToolProvider` 默认 `EVERY_TURN`，每 turn 枚举所有 server 的 `listTools`；没有持久化缓存。
- Desktop：只为 UI 缓存最近一次 probe 结果（内存），显示 “last refreshed at”；engine 重启/配置变更后标记 stale。
- **Desktop 模式必须非阻塞**：`tools/list`、`session/create`、`session/resume`、helper 构造都在 `AppServer` 单线程分发循环上（`AppServer.java:57-70`；`AppServerEngine.java:318-330`；`CliAgent.java:364`）。它们不能调用 `McpToolProvider.provide()` → `McpClientManager.safeListTools()` → `getClient()/reconnectNow()`（`McpClientManager.java:204-216`），否则一个慢/坏 server 会卡住 `session/approve`/`cancel`/`quiesce`。
  - Desktop 模式新增 **tool snapshot**：warmup、**每次成功 `createClient()`**、**每次 `reconnectNow()` 成功**、以及收到 MCP `tools/list_changed` 通知时，在后台 `listTools()` 并原子替换该 server 的 snapshot；`McpToolProvider` 只读 snapshot，不发起连接/重连。**不能只靠 `doPing()` 成功**：现有 `McpClientService.doPing()` 只 ping 不 `listTools()`，心跳恢复后必须显式刷新，否则状态是 CONNECTED 但工具数永久为 0。P0 不跨 turn 轮询新增工具（除 `list_changed`/重连外）。
  - snapshot 缺失的 server 在该 turn 提供 0 个工具，后台刷新；不能阻塞等待。
  - `mcp/status`/`mcp/tools`（P1）也读 snapshot；`mcp/probe` 是唯一允许现场连接的地方，且在工作线程。
  - CLI 模式保留现有 `EVERY_TURN` + `safeListTools` 行为，避免改变 CLI。
- 安全：缓存只用于展示/工具枚举，不用于审批/权限判断；实际工具调用仍由 engine live client 执行。
- 大工具列表：列表截断（如 200 个），提示 refine；不把完整 schema 全量推给 renderer。

### 6.7 Test connection / probe

- P0 只允许探测 **已保存、enabled 的 server name**，不允许把未保存草稿传给 engine：
  - 避免执行未确认的任意命令；
  - 避免 secret 通过 RPC 反复传输；
  - 避免临时注入未保存 secret。
- **异步接口**：`mcp/probe/start {name}` 立即返回 `{probeId}`；engine 用工作线程执行 probe，完成后通知 `mcp/probe/result {probeId, ok, tools, elapsedMs, error}`；`mcp/probe/cancel {probeId}` 只置取消标记并**异步** close/interrupt 后立即返回。不能在 `AppServer` 单线程读行循环里同步等待握手或同步 `close()`（`AppServer.java:57-70`；`McpClientService.close()` 可能等进程树清理 15s+）。
- **实现方式**：一次性 `McpClientService`（可独立构造/关闭，`McpClientService.java:35-52`），禁用 reconnect/heartbeat；构造器同步握手只发生在**工作线程**，绝不占用 AppServer 分发线程；cancel 时置标记并 interrupt/close 该 handle。不要构造临时 `McpClientManager`（会注册 shutdownHook，且 `close()` 调用全局 `Schedulers.shutdownNow()`，`McpClientManager.java:302-338`）。
- 流程：保存为 enabled → `mcp/probe/start` → 结果通知 → 关闭一次性 client。Probe 不注册到 `ToolRegistry`。
- 超时：connect 10s + init 60s + list 30s；工作线程总预算 90s；UI 可取消/超时后忽略结果。
- 失败映射：命令不存在、握手超时、401/403、协议版本不匹配、工具列表超时。
- 受限 workspace / disabled server / config 未加载：拒绝 probe，返回 `MCP_RESTRICTED` / `MCP_DISABLED` / `MCP_CONFIG_NOT_LOADED`。
- P1 才考虑“探测未保存草稿”；需要单独的临时 secret 注入和更严格确认。

### 6.8 关闭与孤儿进程

- Engine 退出：`McpClientManager.close()` → 每个 `McpClientService.close()` → `forceDestroyProcessTree`；Windows 用 `taskkill /F /T /PID`，并对已死父进程做 PowerShell 子进程扫描（`McpClientService.java:228-331`）。
- Desktop crash：engine 作为子进程通常随父进程退出；Windows 无 job object 保证，需依赖 engine shutdown hook/启动时清理。P1 可加 Windows Job Object。
- 不手动 kill 单个 MCP 进程；避免 engine 状态与实际进程不一致。P1 `mcp/reconnect` 由 engine 自己关闭/重建 client。

## 7. 安全与权限

### 7.1 威胁模型

| 威胁 | P0 是否覆盖 | 说明 |
|---|---|---|
| 恶意 workspace 通过 `MCP.json` 影响 Desktop | **是（设计）** | Desktop 不加载 workspace 文件；只在用户显式导入时读取，并展示预览 |
| 恶意 workspace 通过 Desktop store 注入 | **是（设计）** | store 在 workspace 外，workspace 无写权限；Desktop 只接受 UI/受控导入 |
| 恶意用户级配置（本机其他进程写入） | 部分 | Desktop store 同用户可写；保存时有确认；同用户恶意软件本身已能执行代码 |
| MCP server 读取本地文件/外发 | **否**（无法保证） | MCP 子进程与 engine 同用户权限；P0 只做审批/确认/最小 secret，P2 才评估沙箱/egress |
| MCP server 读取其他 server 的 secret | **部分** | 按 server 分组的 secret map；子进程不继承其他 server 的变量。同用户进程内存仍有理论风险 |
| Bash/Skill/Hook 读取 MCP secret | **是（设计）** | secret 不进 engine `process.env`；只走 `mcp/secrets` 内存 map |
| 模型通过 `add_mcp_server` 启动任意 MCP | **是（P0 修复）** | Desktop（`--desktop-mcp`）模式不注册该工具；其他模式不变 |
| MCP 工具覆盖非 MCP 工具并继承预允许规则 | **是（P0 修复）** | 两阶段注册；MCP 冲突不注册 |
| MCP 工具提示注入/恶意描述 | 部分 | 描述作为不可信文本渲染；不自动批准；P1 标注来源 |
| Secret 明文落盘/日志 | 是（设计） | safeStorage 密文；配置只放 `${env:}`；日志脱敏 |
| 通过 Test connection 执行未保存命令 | 是（P0 限制） | 只探测已保存 server；保存前有命令确认 |
| 插件/第三方绕过 MCP 配置 | 是（边界） | Plugin MCP 不启用；Hub 不写本地 |

### 7.2 Workspace trust 协调

- 配置在 workspace 外，编辑 MCP **不改 trust 指纹**。
- 保存/启停/删除后：
  1. 写 Desktop store。
  2. 当前 workspace `quiesce`。
  3. 空闲 → `restart + ensureRunning`（其 `initialize` 返回 trustState）；busy → 等 turn 结束后由 §6.3 的 revision 循环继续（不是布尔 pending）。
  4. 若 trustState 为 restricted：不发送 config/secrets；UI 显示 “MCP is disabled until this workspace is trusted”。
- 用户点击 “Trust this workspace…” → 现有 trust 确认 → `workspaceSetTrust`（先 quiesce，失败 `resumeIntake`）。Trust=true：写记录后 `desiredRevision++` 走 §6.3 循环，由 `ensureRunning` 重新加载 MCP；Trust=false（Revoke）：写墓碑后只 `restart`（dispose），不立即 respawn，确保 MCP 子进程立刻停止。
- 外部编辑 workspace 文件仍按现有 trust 逻辑处理；Desktop 不自动信任。
- 不允许 renderer 直接写 trust record；只能通过 Main 的 `workspaceSetTrust`。

### 7.3 命令/参数确认

- 首次保存或修改 stdio `command`/`args`/`env` 名称时，Main 弹原生确认：
  ```
  Run this MCP server?
  command: npx -y @scope/server
  cwd: <workspace>
  env: GITHUB_TOKEN, NODE_ENV
  Only continue if you trust this executable. MCP servers run with your user permissions.
  ```
- 确认记录：存在 MCP store 的 `servers[name].confirmedCommandHash = sha256(command+args+envNames+sorted)`；同一配置再次保存不重复弹窗；命令/参数/环境变量名变化 → 重新确认。**不写 `settings.json`**，避免 MCP 数据污染 Desktop 全局设置。
- 该记录只是 UI 防误操作，不是安全边界；真正的门禁是 workspace trust 与 OS 用户边界。
- HTTP/SSE：确认 URL/host 与 headers **名称**（不显示值）。
- 不在 renderer 里用 `window.confirm` 作为唯一确认；Main 原生 dialog 才是可信 UI。

### 7.4 Secret 注入

见 §4.6。要点：

- 按当前 workspace、当前 server 取变量；不跨 workspace。
- 缺失 → fail closed；Desktop 模式不回退 `process.env`。
- **`${env:NAME}` 只在 `env`/`headers` 的值中展开；`url`/`endpoint`/`command`/`args` 不展开**（§4.6）。这消除了“连接异常 message 带完整 URL → `CliLogger` → stderr → `engine:log`”的泄露链；不接受用“局部脱敏”替代该约束。
- 不把 secret 放进 store、日志、renderer DTO、错误消息、trace。
- `mcp/probe/start` 不接收 secret 值；使用 engine 内存中已加载的 map。
- engine 只把解析后的值放进目标 server 的 `env`/`headers`；Bash/Skill/Hook 不继承。
- **兜底脱敏器（深度防御）**：engine 维护当前已加载 secret 值的集合（只用于替换，不落盘），对 `mcp/*` 错误 message、`lastError`、`mcp/probe/result` 的 stderr 摘要、MCP 相关 WARN/ERROR 做全量字符串替换；命中值为空/长度 < 4 时跳过（避免把普通单词替换成 `***`）。该脱敏器不能作为允许 URL 展开的理由。
- **禁止回显**：`mcp/status`、`mcp/probe/result`、`mcpTest` 失败、`engine:log` 都不返回原始 `e.getMessage()`/stack；固定错误码 + 字段名/变量名。`McpClientService` 的异常日志同样过脱敏器。
- P0 限制：同一 server 显式列出的 env var 该 server 可读；不同 server 之间不共享未显式下发的 secret。

### 7.5 工具级审批与危险标记

- 现有审批链：`ServerPermissionLifecycle.beforeTool` → `ToolApprovalRequestEvent` → Desktop approval bar → `session/approve`（`ServerPermissionLifecycle.java:108-136`；`app.ts:5812-5833`）。
- MCP 工具 `needAuth=false`，但仍走通用审批；`full` 策略、`autoApproveAll`、子 agent 会跳过（`ServerPermissionLifecycle.java:178-188`）。
- **Desktop（`--desktop-mcp`）模式不注册 `add_mcp_server`**（`CliAgent.java:298-305`、`AddMcpServerTool.java:86-106`）；否则模型/子 agent 可绕过 store 启动任意 MCP。其他 app-server/CLI 模式保留。
- P0 UI：
  - 工具列表显示工具名、描述、来源 server；描述前缀 `[MCP:server]` 可用于来源提示。
  - 审批 bar 显示 tool name + arguments；P0 可加 `toolType=mcp` 与 server label。
  - 不提供“按 readOnlyHint 自动批准”；annotations 是 server 自报，不能作为安全边界。
- P1：
  - 解析 `annotations.readOnlyHint`/`destructiveHint`/`idempotentHint`，仅作 badge/提示。
  - 每 server 的 tool allow/deny 列表（用户显式配置）；默认仍 ask。
  - 稳定权限规则 id：`mcp:<server>/<tool>`（避免 raw name 冲突）。
- 建议默认 `approvalPolicy=ask`；UI 在 MCP 区块提示 “Full access auto-approves MCP tool calls”。

### 7.6 工具名冲突

**P0 必须修复**：

- 现状：MCP priority=3，`ListToolProvider`=5、`BuiltinToolProvider`=10；`ToolRegistry` 升序 `putIfAbsent` → MCP 先注册，非 MCP 同名被丢弃（`core-ai/src/main/java/ai/core/tool/registry/ToolRegistry.java:99-121`）。
- 风险：CLI 预允许 `read_file`/`grep_file` 等 builtin 名称（`CliAppHelper.java:345-363`）；`WorkspaceAutoPermissionStore` 还会自动放行 `write_file`/`edit_file`/`hash_edit_file`。恶意 MCP server 提供同名工具可继承预允许，绕过审批。
- 方案：
  1. **两阶段注册**：先收集/注册所有非 MCP provider（builtin、list、skill、plugin、remote agent、helper 等），再注册 MCP。MCP 名称与非 MCP 冲突时直接跳过并记录 `conflict`。这不依赖已知 priority 列表，能覆盖未来新增 provider。
  2. 跨 MCP server 同名：按 server name 排序遍历，第一个获胜；`McpToolProvider` 用 `putIfAbsent`，不要用 `map.put` 覆盖；后续记录 `conflict`，UI 标 degraded。
   3. **长工具名**：`>64` 的 MCP 工具名在注册阶段直接拒绝（工具不注册、server 标 degraded），不做 schema/dispatch 双截断映射（`ToolCall.java:193-209`）。
   4. **helper 命名不受 MCP 影响**：`CliAgent.buildHelperProvider` 的 `reserved` 只从**非 MCP provider** 收集（`CliAgent.java:364-370`）；否则 MCP 工具名会迫使 helper 改名，而 warmup 前后集合不同，导致同一 turn 内工具名不稳定。`ToolRegistry.derive()` 必须复用两阶段过滤结果，不能把已跳过的 MCP 工具重新带进来。
- **影响面**：MCP 工具不再能覆盖任何非 MCP 工具；这是行为变更，但属于安全修复。列为 U5，建议全局应用；若要求零 CLI 行为变化，可只作用于 Desktop 模式，但不推荐。
- **`core-ai-server` 回归**：`core-ai-server` 也使用同一个 `ToolRegistry`，且 `BuiltinToolProvider` 故意用 priority=10 支持动态覆盖；改为“非 MCP 优先”后，必须补 server 侧 ToolRegistry 回归测试（内置工具仍可覆盖、MCP 不可覆盖），否则 U5 全局化可能改变 server agent 工具选择。
- P1 可选：统一前缀 `server__tool`，彻底消除跨 server 冲突，但会改变模型可见名称和权限规则。

### 7.7 文件/网络边界（诚实限制）

- P0 **不能**阻止一个被信任的 MCP server：
  - 读取用户有权读取的任意文件；
  - 访问网络、外发数据；
  - 启动子进程、读取自己的环境变量；
  - 消耗 CPU/内存。
- **已知环境继承**：`EngineSupervisor` 目前用 `{...process.env, ...extraEnv}` spawn engine（`EngineSupervisor.ts:122-123`），所以 MCP 子进程能读到 Desktop 进程的环境变量（可能含用户/系统 token）。本设计只保证 MCP secret 不额外进入 `process.env`，不清洗继承的宿主环境；P1 评估给 engine 最小化 env 允许列表。P0 文档/UI 不宣称“MCP 看不到任何宿主凭据”。
- 这是因为 MCP stdio server 是普通本机进程，与 engine 同用户权限；`McpTransportFactory` 只是启动命令，不是沙箱。
- P0 可做的缓解：
  - Workspace trust + 保存前命令确认 + 原生 dialog；
  - 默认 `ask` 审批；不自动批准 annotations；
  - Secret 不落明文、按 server 最小下发、保留名拒绝；
  - Restricted workspace 完全禁用 MCP；
  - 禁止 MCP 覆盖任何非 MCP 工具；
  - 日志/错误脱敏；
  - UI/文档明确“只安装你信任的 MCP server”。
- P2 才评估：
  - OS 沙箱（Windows AppContainer/Job Object、macOS sandbox-exec、Linux namespaces）；
  - 网络 egress 允许列表/代理；
  - 文件系统只读根 + 显式挂载；
  - secret 轮换/最小权限/按 server 审计；
  - 签名/来源验证。
- 本文不把“用户确认”描述成沙箱或安全证明。

### 7.8 审计

- P0 本地审计：
  - Main 日志：`[mcp] save workspace=<hash> server=name action=create hash=…`（不含 secret）；
  - Engine 日志：`mcp: server=name state=CONNECTED tools=12`、`mcp: server=name failed: <message>`；
  - Tool call 已有 session transcript/usage 审计；MCP 调用沿用现有工具事件。
- 不做 server 侧 hub_calls 审计（本地 MCP 不经过 hub）。
- P1：可选的本地 `mcp-audit.jsonl`（保存/启停/探测/审批），带轮转；不默认上传。

### 7.9 Plugin / Hub / CLI 边界

- Plugin `.mcp.json` 不启用；PluginHost 明确不向 engine 传 MCP 路径（`PluginHost.ts:1-7`）。
- Hub server 只通过 `hub/*` RPC 使用；Desktop 不把 Hub 凭据写入本地 MCP store。
- Server agent 的 ToolRef 由 server 解析；Desktop 远程会话不受本地 MCP 设置影响。
- CLI 不读取 Desktop store；Desktop 不写 CLI 文件。两者只通过用户显式导入交换定义。
- 如果未来启用 plugin MCP，必须复用本设计的 trust/审批/secret 门禁，不能新增绕过路径。

### 7.10 Windows 启动器与命令注入

- 现状：`McpTransportFactory` 在 Windows 对 `npx`/`npm`/**`node`**/`pnpm`/`yarn`/`bun`/`.cmd`/`.bat` 使用 `cmd.exe /c <command> ...`（`McpTransportFactory.java:55-83`）。`cmd.exe` 会解释 `&`、`|`、`<`、`>`、`^`、`%VAR%`、`!` 等元字符。
- **`node` 不再套 `cmd.exe`（v0.9 修正）**：`node` 是 `.exe`，可直接 `CreateProcess`。把它包进 `cmd.exe /c` 会让合法参数（JSON、URL、含 `&|<>^%!"` 的密码/脚本）被拒绝或错误解析。`isWindowsScriptCommand()` 的 `node` 分支删除；`.cmd`/`.bat`/`npx`/`npm`/`pnpm`/`yarn`/`bun` 仍按 cmd 语义处理（这些是本机脚本 shim）。
- P0 校验（硬拒绝，不提供“确认后放行”）：
  - 所有平台拒绝 args 中的 `\0`、`\r`、`\n`。
  - Windows 上，只对**实际经 `cmd.exe /c` 包装**的 command（`.cmd`/`.bat` 与上述 npm 系 shim），**command 本体和 args 都**拒绝含 `&`、`|`、`<`、`>`、`^`、`%`、`!`、`"` 及未包裹的 `(`/`)`；不要只检查 args。直启的 `node`/`.exe` 不做此元字符拒绝（仍受 `\0`/CR/LF 与真实参数长度限制）。
  - **command 含空格**：仅接受“已带引号的绝对路径”或解析器能明确判定为单个可执行文件的路径；无法安全判定（未引号且含空格）时返回固定 `MCP_COMMAND_UNSAFE`，不猜分割。不要把空格当参数分隔符透传给 `cmd.exe`。
  - `${env:NAME}` 展开后要对最终 `env`/`headers` 值复检 CR/LF；secret 值含非法字符时拒绝该 server，错误固定为 `MCP_ENV_VALUE_INVALID`，不回显值。
  - 不尝试用“转义”解决所有 cmd 解析差异；拒绝比错误转义安全。`MCP_ARG_UNSAFE` 只返回固定文案，不返回命中的字符/下标/参数片段。
- 局限：`.cmd` shim 的合法复杂参数（如含 `%` 的 URL 编码）仍可能被拒绝；P2 评估直接 `CreateProcess`/安全 launcher 或参数文件。
- 原生确认 dialog 必须显示最终 command + args（secret 值不显示）；用户确认不是 shell 注入防护，P0 的拒绝规则才是。

## 8. UX

### 8.1 入口与信息架构

- Settings 增加 “MCP servers” 可折叠区块（复用 `collapsibleSettingsSection`），位置建议在 “Skill SDK” 之后、“Permission rules” 之前。
- 区块头显示：`MCP servers for <workspace name>`；摘要 `3 enabled · 1 disabled · 2 connected`；受限 workspace 显示 `Blocked by workspace trust`。
- 区块体：
  - 操作行：`Add server`、`Import…`、`Export…`、`Refresh status`、`Open logs`。
  - 列表：当前 workspace 的 server。
  - 受限提示：Trust 按钮 + 说明。
  - 固定说明：“These servers are stored by core-ai-desktop for this workspace. CLI uses `.core-ai/MCP.json` separately.”
- **没有作用域切换器**（没有 User/Workspace 下拉）；当前 workspace 就是唯一作用域。
- 不为 MCP 新增一级导航（P0）；如果列表变长，P1 再拆独立页面。

### 8.2 列表行

| 元素 | 内容 | 交互 |
|---|---|---|
| 状态点 | connected / connecting / failed / disabled / blocked / invalid | hover 显示 state + last error 摘要 |
| 名称 | server name | 点击展开详情 |
| 传输 badge | stdio / HTTP / SSE (legacy) | — |
| 工具数 | `12 tools` 或 `—` | 点击打开工具列表 |
| 启用开关 | on/off | 写 Desktop store + 当前 workspace 安全点重启 |
| 操作菜单 | Edit / Test / View logs / Copy JSON / Delete | 危险操作二次确认 |
| 警告 | 冲突/明文 secret/CLI 文件可导入 | 链接到详情 |

- 排序：启用在前，然后按名称。
- 禁用项显示 `disabled`，仍可编辑/删除。
- 列表只反映当前 workspace；切换 workspace 后整页刷新。
- 空状态：`No MCP servers for this workspace. Add one, or import from .core-ai/MCP.json.`

### 8.3 添加/编辑表单

字段分组：

1. **Basics**
   - Name（必填；保存后重命名 = 新 server，提示会丢失状态/secret 关联）
   - Transport（stdio / HTTP / SSE legacy）
   - Description（可选，仅 UI）
2. **stdio**
   - Command（必填；文件选择器可选）
   - Args（多行，每行一个；或 tag 输入；**不支持 `${env:NAME}`**，需要 secret 请放到 Environment variables）
   - Working directory? P0 不支持自定义 cwd；engine 以 workspace 为 cwd。
   - Environment variables（name/value 行；每行有 “Store as secret” 复选框）
3. **HTTP/SSE**
    - URL（必填；**不支持 `${env:NAME}`**，token 请放 Headers/Env）
    - Endpoint（可选；同上）
   - Headers（name/value 行；Authorization 默认 secret）
4. **Advanced**
   - connectTimeout / requestTimeout / initializationTimeout
   - autoReconnect / maxReconnectAttempts / reconnectInterval
   - heartbeat / heartbeatTimeout
   - 默认值折叠，显示 “Defaults: 10s / 60s / 60s”。
5. **Preview**
   - 只读 JSON 预览（secret 显示 `${env:NAME}`，不显示值）。
   - “This server will run with your user permissions.” 固定提示。

校验：

- 失焦/保存时字段级校验；错误显示在字段下方，不用 alert。
- 保存按钮：`Save` / `Save and test` / `Cancel`。
- `Save and test`：
  - 保存为 enabled → 当前 workspace 安全点重启 → 等 `appliedRevision >= 本次 revision` → `mcp/probe/start` → 结果事件。
  - **busy / reload waiting_turn**：只保存，不 probe 旧 engine（旧 engine 还是旧配置）；显示 `Saved. Test will run after the current turn.`，`engine:reloaded` 到达后自动 probe；30s 内没等到返回 `MCP_RELOAD_PENDING` + 当前 reloadState，允许手动 Retry。
  - **restricted workspace**：只保存定义，不 probe；提示 Trust，用户 Trust 后再试。
  - 失败不回滚已保存配置，但行显示 failed。
- `Save without enabling`：写定义 + `enabled=false`；P0 不允许 probe disabled。
- 未保存离开：提示 discard。

Secret 输入：

- 默认不显示已存值；输入框 placeholder `Stored in OS keychain (••••abcd)`。
- 操作：Replace / Clear / Keep。
- “Store as secret” 勾选后，保存时由 `mcpSave` 内部加密写 secret store；配置文件写 `${env:NAME}`。`mcpSecretSet` 只用于不改配置的独立轮换。
- **强制 secret**：`Authorization` header，以及变量名匹配 `*TOKEN*`/`*KEY*`/`*SECRET*`/`*PASSWORD*` 的 env 字段，P0 不允许明文保存。
- 其他字段允许明文（如 `NODE_ENV=production`），但 UI 标为 “non-secret”；如果用户把疑似 token 粘贴到 args/普通 env，显示警告并建议移到 secret 字段；P0 不对 args 自动改写。
- safeStorage 不可用：secret 输入禁用；提示 “OS keychain is unavailable; secret values cannot be saved”。

命令确认：

- 首次保存/命令变化时，Main 原生 dialog 显示 command/args/env names/cwd，用户确认后才写文件。
- Renderer 的 “Save” 不是安全边界；Main 可以在 dialog 取消时返回 `MCP_COMMAND_NOT_CONFIRMED`。

### 8.4 Test connection 与工具列表

- 行操作 `Test`：仅对已保存、enabled、**且 `appliedRevision` 已覆盖该 server 最近一次保存 revision** 的配置可用；调用 `mcp/probe/start`，立即返回 `probeId`，结果通过 `mcp:probe` 事件到达。未覆盖时先等 `engine:reloaded`（最长 30s）；超时返回 `MCP_RELOAD_PENDING`（附 `reloadState`），不要 probe 旧 engine 的旧配置。
- 结果面板：
  - 进行中：`Connecting…`，可 Cancel；不阻塞会话审批/取消。
  - 成功：`Connected in 1.2s · 12 tools`
  - 工具表格：name、description（截断）、annotations badge（P1）。
  - 失败：错误码 + message + “View logs” + “Edit config”。
  - 超时：显示实际等待时间，建议增大 `initializationTimeout`。
- `Refresh` 重新 probe；同一 server 同时只允许一个 probe；Cancel 时 engine 置取消标记并异步 close/interrupt，迟到结果按 probeId 丢弃。
- 工具列表为空：`Connected, but this server advertises no tools`。
- 工具名冲突：`3 tools were not registered: read_file (conflicts with a non-MCP tool), search (conflicts with server-b)`。

### 8.5 状态与日志

- 状态来源：`mcp/status`（打开 Settings、保存后、手动 Refresh）；P1 推送。
- 行内状态：
  - `connected` 绿点；`connecting` 黄点/旋转；`failed` 红点；`disabled` 灰点；`blocked` 锁图标；`invalid` 警告图标；`retrying` 循环图标。
- 详情展开：state、last error、transport、timeout、source（Desktop store）、last refreshed。
- `View logs` 打开 modal：
  - 读取 engine 日志尾部（默认 200 行，最多 2000 行），可选按 server name 过滤。
  - 显示路径 + “Open log file”。
  - 提示 “Logs may contain workspace data; MCP secrets are not logged by the MCP layer.”
- `Open config`：用系统编辑器打开 Desktop store 文件（不是 workspace `MCP.json`）；Main 校验路径。
- 不提供 UI 内的原始 JSON 编辑器（避免绕过校验）；外部打开是逃生口。

### 8.6 启停、删除、重命名

- 启用/禁用：开关即时写 Desktop store，显示 “Restarting engine…” 或 “Applies after this turn”；不弹确认（可逆）。
- 删除：
  - 确认框显示 name、transport、command/URL，文案：“This removes the definition from this workspace. Running sessions lose its tools after the engine reloads.”
  - 删除定义；可选 “Also delete unused secrets” 复选框（P1；P0 不自动删 secret）。
  - 不写 workspace 文件，不改 trust 指纹。
- 重命名：
  - 视为删除旧 + 新增新；提示工具名/状态/secret 关联会变化。
  - P0 不做原地改名迁移。
- 复制到另一 workspace：
  - P1；复制定义，不复制 secret（目标 workspace 需要重新输入）。
- 批量：P1 支持多选禁用/删除；P0 单行。

### 8.7 Workspace trust 提示

- 受限工作区：MCP 区块顶部 banner：
  - `This workspace is restricted. MCP servers, hooks and skills are not loaded.`
  - `Trust this workspace…` 按钮；点击显示现有 trust 确认。
- 保存/启停 MCP **不会**改变 trust 指纹，不会弹出 “Review and trust”。
- 如果 workspace 只有 `.core-ai/MCP.json`：Desktop 模式指纹排除该文件，因此不会因此 restricted；Desktop 不加载它，只提示可导入。CLI 模式仍把它算作可执行输入，CLI 自己需要 Trust。
- 如果 workspace 因外部编辑（hooks/skills/`agent.properties`）变成 restricted：
  - 下次 engine 启动显示 restricted；MCP 区块显示 `Workspace files changed outside the app. Trust again to load MCP.`
- 禁止：任何 “auto trust external changes” 或 “MCP edits require re-trust” 设置。

### 8.8 新建会话时的继承

- P0：新会话自动继承当前 workspace 的 enabled server；没有逐会话选择。
- 新建会话界面（首条消息创建）不增加 MCP 选择器；在 composer 下方显示小字 `MCP: 3 servers`，点击跳到 Settings。
- 会话运行中新增/禁用 server：安全点重启当前 workspace；当前 turn 不改变工具集；下一 turn 生效。
- 切换 workspace：新会话使用目标 workspace 的配置；原 workspace 的会话/进程不受影响。
- P1：
  - 新建会话面板显示 server 列表 + 勾选（默认继承 workspace 设置）。
  - `session/create` 接受 `mcp` 选择；engine 用 allowlist 过滤 `McpToolProvider`。
  - 会话头部显示 `MCP: github, playwright`，可查看但不能在运行中变更。
- Agent 级：P1 在 Desktop store 的 `agents` 下配置过滤器；P0 只显示 “Agents inherit this workspace's MCP servers”。

### 8.9 错误文案

| 场景 | UI 文案（英文，保持现有界面语言） | 操作 |
|---|---|---|
| 命令不存在 | `Command not found: <command>. Check PATH or install it.` | Edit / View logs |
| 握手超时 | `MCP handshake timed out after <n>s. The server may be slow to start; increase Initialization timeout or check its logs.` | Edit advanced |
| 认证失败 | `Authentication failed (401/403). Update the headers or token.` | Edit |
| Secret 缺失 | `Environment variable <NAME> is not set for this workspace. Add it in MCP settings.` | Open secret editor |
| Secret store 不可用 | `OS keychain is unavailable; secret values cannot be saved.` | Docs |
| 工具冲突 | `<tool> conflicts with a non-MCP tool and was not registered.` | Details |
| 配置非法 | `Invalid MCP configuration in this workspace: <field> — <reason>.` | Edit |
| Store 被外部修改 | `The MCP store changed on disk. Reload before saving.` | Reload / Diff |
| 受限工作区 | `MCP is disabled until this workspace is trusted.` | Trust |
| Probe 不支持 disabled | `Enable this server before testing.` | Enable |
| Engine 不可用 | `The local engine is not running. Start it and try again.` | Retry |
| Engine MCP 未就绪 | `MCP servers are still starting. Retry in a moment.` | Retry |
| Secret map 未就绪 | `MCP secrets are not loaded yet; the engine will retry.` | Retry / View logs |
| 旧 engine | `This engine does not support MCP management. Update core-ai-desktop.` | Update |

### 8.10 可访问性与一致性

- 复用现有 `.settings-section`、`.settings-grid`、`.settings-actions`、`.notice` 样式；不引入新 CSS 框架。
- 所有开关有 label；状态点有 `aria-label`；Transport badge 不是唯一信息来源（文字）。
- 表单键盘可达；错误用 `aria-describedby`。
- 不把 secret 放进 `title`/DOM dataset/日志。
- 列表空状态明确区分“没有配置”和“CLI 有配置但未导入”。

## 9. IPC / API 设计

### 9.1 Renderer ↔ Main

Preload 新增（命名空间 `mcp`，全部 workspace-scoped；**没有 scope 参数**）：

| 方法 | 参数 | 返回 | 说明 |
|---|---|---|---|
| `mcpList` | `workspace` | `McpListView` | 当前 workspace 的 store 摘要；不含 secret |
| `mcpGet` | `workspace, name` | `McpServerDetail` | 详情；不含 secret 值 |
| `mcpSave` | `workspace, draft, options` | `McpSaveResult` | 校验、命令确认、写 store（含 draft 中的 secret，单事务）；不写 trust；reload 异步 |
| `mcpDelete` | `workspace, name` | `McpMutationResult` | 删除定义；不写 trust；reload 异步 |
| `mcpSetEnabled` | `workspace, name, enabled` | `McpMutationResult` | 写 store；reload 当前 workspace |
| `mcpImport` | `workspace, json, mode` | `McpImportResult` | 解析/冲突/写 store |
| `mcpImportFromWorkspace` | `workspace` | `{preview, source}` | 读取 `.core-ai/MCP.json` 供预览；不写 |
| `mcpImportFromAgentProperties` | `workspace` | `{preview, source}` | 读取 legacy 内联；不写 |
| `mcpExport` | `workspace` | `{json, missingSecrets}` | 不导 secret |
| `mcpTest` | `workspace, name` | `{probeId}` | 只对已保存 enabled server 启动异步 probe |
| `mcpProbeCancel` | `workspace, probeId` | `{ok}` | 取消/忽略 probe |
| `mcpStatus` | `workspace` | `McpStatusView` | engine `mcp/status` 代理；不连接 |
| `mcpLogs` | `workspace, name?, lines?` | `{path, lines}` | 读日志尾部；脱敏/限长 |
| `mcpOpenStore` | `workspace` | `{ok, error?}` | 系统编辑器打开 Desktop store；fixed 白名单 + realpath |
| `mcpSecretStatus` | `workspace, name, envName` | `{hasSecret, hint}` | 单个 env name 的状态 |
| `mcpSecretSet` | `workspace, name, envName, value` | `{ok, hint}` | 加密写；不返回明文 |
| `mcpSecretClear` | `workspace, name, envName` | `{ok}` | 删除密文 |
| `mcpReconnect` | `workspace, name` | `McpMutationResult` | P1；P0 返回 `UNSUPPORTED` |
| `mcpCopyToWorkspace` | `source, target, names` | `McpMutationResult` | P1；不复制 secret |
| `onMcpChanged` | callback | unsubscribe | `{workspace, names}` |
| `onMcpProbe` | callback | unsubscribe | `{workspace, probeId, ok, tools, elapsedMs, error}` |
| `onEngineReloaded` | callback | unsubscribe | `{workspace, revision}`；`Save and test`/`mcpTest` 用它等目标 revision |

安全：

- 每个 handler 先 `isMainFrameSender(event)`（现有模式，`main.ts:1698-1701`）。
- **`engine:call` 的现有 guard 已存在，不要重复添加**：`main.ts:1583-1590` 已有 `isMainFrameSender`、非空 workspace、`isKnownWorkspace`、`isInternalRpc`（拒绝 `mcp/*`/trust/quiesce 等）四道检查。P0 只做增量：
  - 把 `isKnownWorkspace` 的集合扩为默认 ∪ `settings.workspaces` ∪ `schedules.json` ∪ live engines（§9.5），否则 schedule-only workspace 会被误拒；不接受任意路径。
  - 核对 `isInternalRpc` 的内部方法清单，确保新增的 `mcp/*` 全部被拒；不要在 renderer 侧新增 `engine:call('mcp/...')` 后门。
  - 若未来放开 `engine:call` 的任意方法，必须改为**精确方法名白名单**，不要用 `media/*`/`memory/*` 宽通配（允许 `media/models`、拒绝 `media/generate`；允许 `permissions/get`、拒绝 `permissions/update`）。这是 P1 的可选收紧，不是 P0 重写。
- `engine:capabilities` / `engine:restart` 也要 `isMainFrameSender` + 已知 workspace 校验；它们目前没有 guard（`main.ts:1138-1155`）。
- `name` 正则；`envName` 正则/保留名。
- `mcpLogs` 优先读 engine 返回的 `logFileName`（§10.2；由 Main 校验路径必须在 `~/.core-ai/logs` 内），缺失才回退到最新 mtime；限制 1 MiB/2000 行；剥 ANSI。
- `mcpOpenStore` 只打开 Desktop store 文件；对目标及其父目录做 `realpath` 校验，拒绝 symlink/junction 逃逸；不打开 workspace `MCP.json`。
- 所有返回值不含 secret；错误消息不拼接配置值。
- `mcpSave` 的 `options.confirmCommand` 不是信任凭据；Main 自己弹原生 dialog。
- **配置 + secret 单事务**：`mcpSave` 接收 draft 里的 secret 值，按 §5.4 的 journal + generation 两阶段提交，不采用“先写 secret 再写 config、失败内存回滚”的旧方案（崩溃时无法回滚）。`mcpSecretSet` 只用于“不改配置、只轮换已有 secret”的场景，同样走 journal；不参与新建/改 server 的原子提交。
- 同一 server 的 probe/save 串行化；避免并发写/重复启动。

### 9.2 DTO（脱敏）

```ts
type McpTransport = 'stdio' | 'http' | 'sse';
type McpState = 'connected' | 'connecting' | 'disconnected' | 'reconnecting'
  | 'failed' | 'disabled' | 'blocked' | 'invalid' | 'not_connected' | 'retrying';

interface McpServerView {
  name: string;
  enabled: boolean;
  transport: McpTransport;
  summary: string;            // "npx -y ..." or "https://host/path" — 不含 env 值
  state: McpState;
  toolCount?: number;
  lastError?: { code: string; message: string };
  hasSecrets: boolean;
  unknownFields: string[];
}

interface McpServerDraft {
  name: string;
  transport: McpTransport;
  command?: string;
  args?: string[];
  env?: Array<{ name: string; value?: string; secret?: boolean; keep?: boolean }>;
  url?: string;
  endpoint?: string;
  headers?: Array<{ name: string; value?: string; secret?: boolean; keep?: boolean }>;
  connectTimeout?: number;
  requestTimeout?: number;
  initializationTimeout?: number;
  autoReconnect?: boolean;
  maxReconnectAttempts?: number;
  reconnectInterval?: number;
  heartbeat?: number | boolean;
  heartbeatTimeout?: number;
  description?: string;
  expectedHash?: string;
}

interface McpSaveResult {
  ok: boolean;
  revision: number;            // 本次变更的目标 revision；等待 engine:reloaded 用
  server?: McpServerView;
  error?: McpError;
}

interface McpMutationResult {
  ok: boolean;
  revision: number;
  error?: McpError;
}
```

- `value` 只在“新建/替换”时由 renderer 发给 main；`keep` 表示保留已存 secret；main 不回传 value。
- `unknownFields` 用于提示“保留但当前 UI 未暴露”。
- `summary` 由 main 生成，必须脱敏（URL 建议显示 origin+path，隐藏 query）。
- DTO 不含 `workspaceKey`/文件路径（避免泄漏本机布局）；需要诊断时由 Main 日志记录 hash。

### 9.3 Main ↔ Engine RPC

Initialize 新增 capability：`mcp_management_v1`，**只在 `--desktop-mcp` 时返回**。Desktop 在 `engineCapabilities` 中读取；**只有 capability 存在时**才调用 MCP RPC。缺失时禁用 MCP 管理 UI，**不调用** `mcp/config`/`mcp/secrets`（否则旧 engine 返回 -32601，`initialize` 失败并 kill）。

**CLI 模式不注册这些方法**：`mcp/config`、`mcp/secrets`、`mcp/finalize`、`mcp/status`、`mcp/probe/*` 只在 Desktop 模式加入 `supportedMethods`；没有 `--desktop-mcp` 时返回 `METHOD_NOT_FOUND`，不成为 CLI 的新能力面。

**trustState 扩展**：`initialize`/`workspace/trust` 返回 `{state, key, workspaceKey, fingerprint, hasExecutableInputs, reason, engineRestricted, migratedFromLegacy, migration?}`。`key` 是 Desktop 模式的 trust record key（`<workspaceKey>#desktop-mcp`），`workspaceKey` 是 canonical workspace path。`migration` 只在 engine 以 legacy 记录放行（只读判定）时出现：`{legacyKey, legacyFingerprint, desktopKey, desktopFingerprint}`；Desktop 拿到后按 §4.4.1 由唯一写者写回，**不是 engine 写**。`src/shared/workspaceTrust.ts` 的 `WorkspaceTrustState` 需要加 `workspaceKey`、`migratedFromLegacy`、可选 `migration`；Desktop 的 trust store 仍用 `key`，MCP store 用 `workspaceKey`。

调用顺序与失败语义：

1. `initialize` 成功；**活进程**的 MCP 业务失败不 kill engine。若 RPC 期间进程退出，或超时后 `client.isRunning === false`，按 §9.4 第 3 条 reject，不进入降级；超时但进程存活仍按业务降级。
2. `mcp/config`（可空）；失败/部分 invalid 只影响 MCP，不影响会话。**失败也视为“config 已尝试”**，允许后续 `mcp/finalize`。
3. 调用 `mcp/secrets`（可空；config 失败时也传空作为 no-op）；失败只影响引用 secret 的 server。
4. **终态信号**：Desktop **总是**调用 `mcp/finalize`（无论 config/secrets 成功、失败或跳过）；engine 启动 scheduler（仅 trusted）、置 `mcpConfigured`/`mcpReady`，并在 config 已加载但 warmup 未触发时用空 secret map 触发一次异步 warmup。若 Desktop 未发，engine 按“最后一次 MCP RPC 后 10s 静默 / 首次 `initialize` 后 30s”兜底 finalize，MCP 标记 degraded；兜底后**仍接受首次 `mcp/secrets`**（§6.1 #9），不得让晚到的 keychain 解锁永久失活。
5. engine 异步 warmup；`mcp/status` 显示 connecting；`mcpConfigured` 不等待 warmup。
6. Desktop 标记 MCP ready；会话 driver 线程（**不是 AppServer 分发线程**）在枚举工具前最多等 10s 的 `mcpConfigured`（不是完整 warmup），且等待必须可被 `turnToken`/cancel 中断（§6.1 #11）；MCP 不可用/配置失败则跳过等待，`session/send` 照常执行（无 MCP 工具）。
7. `mcp/config` 首调后不同内容 -> `MCP_CONFIG_ALREADY_LOADED`；`mcp/secrets` 只在 **Desktop 已成功送达过一次后**，第二次内容不同才返回 `MCP_SECRETS_ALREADY_LOADED`；引擎兜底 finalize 的空 map 不算 Desktop 送达。两者都要求重启 engine。`mcp/finalize` 幂等。

| RPC | 参数 | 返回 | 说明 |
|---|---|---|---|
| `mcp/config` | `{servers: Record<string, object>}` | `{ok, invalid: [...]}` | 当前 workspace 的 enabled server 定义；空对象合法；逐 server 校验；首调后不同内容返回 `MCP_CONFIG_ALREADY_LOADED`，要求重启 |
| `mcp/secrets` | `{servers: Record<string, Record<string,string>>}` | `{ok, loaded, degradedServers}` | 按 server 分组的 secret map；空对象合法；Desktop **总是调用**（无 secret 时传空）；只存内存；**立即返回并异步 warmup**；config **从未调用**时返回 `MCP_CONFIG_NOT_LOADED`，config 已调用但失败时接受空 map；Desktop 已成功送达过一次后，第二次内容不同才返回 `MCP_SECRETS_ALREADY_LOADED`；兜底 finalize 的空 map 不算 Desktop 送达 |
| `mcp/finalize` | `{}` | `{ok, configured, fallback?}` | **终态信号**：无论 config/secrets 成功/失败/为空都调用；启动 scheduler（仅 trusted）、置 `mcpConfigured`/`mcpReady`；若 config 已加载但 warmup 未触发，用空 secret map 触发异步 warmup；幂等；不等待 warmup |
| `mcp/status` | `{}` | `McpStatusView` | 不主动连接；返回 restricted、ready、fallbackFinalized、secretsDelivered、degradedServers、states、invalid entries、conflicts、toolCount |
| `mcp/probe/start` | `{name, timeoutMs?}` | `{probeId}` | 立即返回；工作线程执行一次性 `McpClientService`；结果走通知 |
| `mcp/probe/cancel` | `{probeId}` | `{ok}` | 置取消标记并异步 close/interrupt，立即返回；工作线程释放并发槽 |
| `mcp/tools` | `{name}` | `McpToolsView` | P1；P0 用 probe 结果；不要把 listTools 放回同步分发 |
| `mcp/reconnect` | `{name}` | `{state}` | P1；调用 `McpClientManager.reconnect` |

通知：`mcp/probe/result {probeId, ok, tools, elapsedMs, error}`；P1 `mcp/status_changed`。

`mcp/status` 返回示例：

```json
{
  "restricted": false,
  "ready": true,
  "capability": "mcp_management_v1",
  "servers": [
    {
      "name": "github",
      "transport": "stdio",
      "state": "CONNECTED",
      "toolCount": 12,
      "lastError": null
    },
    {
      "name": "broken",
      "transport": "http",
      "state": "INVALID",
      "error": { "code": "MCP_CONFIG_INVALID", "message": "missing url" }
    }
  ],
  "conflicts": [
    { "tool": "search", "servers": ["server-a", "server-b"], "winner": "server-a", "skipped": ["server-b"] }
  ]
}
```

- `state` 由 Main 映射为小写 DTO；不要直接透传内部枚举。
- `ready` 表示 **config/finalize 已完成**，不表示所有 server 已连接；连接状态看每个 server 的 `state`。warmup 可能仍在进行。
- `mcp/status` 不发起连接；`toolCount` 可为 null。
- `mcp/probe/result` 失败也返回结构化结果，不抛 JSON-RPC error（除非参数非法）。
- 超时：`mcp/config`/`mcp/secrets`/`mcp/finalize` 10s；`mcp/status` 5s；`mcp/probe/start` 毫秒级；结果事件 90s 内。

### 9.4 Main 模块

| 模块 | 职责 |
|---|---|
| `src/main/mcp/mcpStore.ts` | per-workspace store 读取/校验/原子写/hash/导入/导出；现有实现也含 secret 加密；若拆分 secret，保持同一 workspace 队列与 journal |
| `src/main/mcp/mcpSecretStore.ts`（可选拆分） | safeStorage 加解密；按 workspace + server + env；availability；hint；无明文日志；不拆则可留在 `mcpStore.ts` |
| `src/main/mcp/mcpService.ts` | IPC handler；校验；命令确认；store 两阶段提交；per-workspace revision reload 循环（§6.3）；日志尾部；import |
| `src/main/mcp/workspacePaths.ts` | workspaceKey → sha256 文件名；固定路径；realpath 校验 |
| `src/main/plugins/workspaceTrust.ts`（现有 `WorkspaceTrustStore`） | `workspace-trust.json` **唯一写者**；扩展 schemaVersion 2、revoked 墓碑、`applyMigration()` 幂等、串行队列；读 v1 兼容。不新建第二个 trust store 文件 |
| `src/main/main.ts`（`workspace:setTrust`） | 写 trust record 前先 `quiesce`；busy 拒绝；失败/异常 `resumeIntake`；不杀 live turn；Revoke 写墓碑而不是 delete；向 `EngineSupervisor` 注入 `onTrustState`，由 supervisor 在 `initialize` 内、`mcp/config` 之前 `await` `applyMigration`（main.ts 只做 wiring，不自己重复调用） |
| `src/shared/mcp.ts` | DTO、错误码、transport 常量；preload/renderer/main 共用 |
| `src/shared/workspaceTrust.ts` | `WorkspaceTrustState` 增加 `workspaceKey`；`key` 变为 Desktop 模式 trust record key |
| `src/renderer/mcpView.ts`（可选） | 纯渲染/格式化，避免 app.ts 继续膨胀 |
| `src/main/engine/EngineSupervisor.ts` | 新增 `mcpConfigProvider(workspace, workspaceKey)` 选项（由 `main.ts` 注入 `McpStore`/`McpSecretStore` 的纯读取，**不回调 `McpService` IPC，避免与 `ensureTrustState` 循环**；provider 异常 = 本地 store 读取失败 → 发空 config/secrets 并在 status 标 degraded，仍 finalize；provider 异常**不能**掩盖进程死亡）；`--desktop-mcp` 按 §3.3 三层门控（packaged 默认支持；dev/external 先 `app-server --help` 探测并按 `enginePath` 缓存；`initialize` 的 `mcp_management_v1` 是权威；未知选项才无参重试一次，重试必须在 `create()` 内完成）；**不新增 MCP 专用环境变量**（现有 `extraEnv`/宿主 env 继承保持不变，见 §7.7）；`initialize` 的 `ready` 屏障内用 provider 取配置，调用 `mcp/config` → **总是 `mcp/secrets`（可空）** → **总是 `mcp/finalize`**（仅 capability 存在时，各 10s 超时）；**先 `await created.ready` 成功，再 `engines.set(workspace, created)`**；同一 workspace 复用现有 `creating` map 共享 Promise，避免并发 spawn；`ready` 屏障内的失败语义见下；转发 `mcp/probe/result` 为 `mcp:probe` |

**`ready` 屏障的失败语义（S1 修正）**：这里的 `ready` 是 Desktop `EngineSupervisor.create()` 的创建屏障——从 `initialize` 成功到 `create()` resolve 之间，不是 engine 自身的 ready 事件。不能把“进程已死”和“MCP 业务失败”都降级为 unavailable。

1. `initialize` 本身失败/超时：`ready` reject；dispose 子进程、删除 `engines`/`creating` 条目；按现有逻辑报错，不重试无参（除非确认为“未知选项”，见下）。
2. `mcp/*` RPC 抛错或超时，但 `created.client.isRunning === true`：记录日志，标记该 workspace 的 `mcpState = degraded/unavailable`，**`ready` 继续 resolve**；会话可用、无 MCP 工具。这是唯一允许降级的路径。
3. `mcp/*` RPC 抛错/超时，且 `created.client.isRunning === false`（进程在屏障内退出/被杀）：**`ready` reject**，dispose、删除 `engines`/`creating`，不得让 supervisor 保留一个已死的 client；每次 MCP RPC 后都重新检查 `isRunning`，不能只在 `initialize` 后检查一次。
4. `mcp/config` 返回 `MCP_CONFIG_ALREADY_LOADED` 等业务错误（进程活着）：按 2 降级，不 kill。
5. `spawn` 失败若是 `EngineAlreadyRunningException`（或其它非“未知选项”错误）：**不得**当成“engine 不支持 `--desktop-mcp`”而无参重试；只有 stderr/退出码明确匹配 unknown option 时才无参重试一次，并缓存“该 enginePath 不支持”。
6. `shutdownAll()` 期间：置 `shutdownAllInProgress`，拒绝新的 `acquire()`；对 `starting` 集合（`create()` 在 spawn 后立即登记、ready/failed 后移除）里的每个 client 调 `kill()`，并清空 `creating`；`ready` 在每个 MCP RPC 前后检查该标志，命中即按 3 reject。不得因 MCP 降级把已关闭的 engine 重新放回 map。

**`onReady` 时序**：现有 `initialize()` 在返回前调用 `options.onReady(workspace)`；若 map 尚未 `set`，`onReady` 里的 `supervisor.call()` 会再次 `acquire()` 并重复 spawn。v0.9 必须把顺序改为：`initialize()` 只填 `capabilities`/`trustState` 并返回 → `create()` 在 `await created.ready` 成功后 `engines.set(workspace, created)` → 再触发 `onReady`（或把 onReady 移到 `create()` 末尾）。`onReady` 内部禁止再调用会 `acquire()` 的方法；需要 MCP 数据时直接读 provider/status。

**`onReady` 不得再发 MCP 配置**：已发布实现的 `main.ts` 在 `onReady` 里调 `mcpService.syncWorkspace()`，把 `mcp/config`/`mcp/secrets` 放在 ready 之后（`mcpService.ts:155-169`）。v0.9 必须删除这条路径：MCP 配置只在 `EngineSupervisor.initialize()` 的 ready 屏障内发一次；`onReady` 只做 UI/日志/状态通知。否则同一 engine 会收到第二次 `mcp/config`，命中 `MCP_CONFIG_ALREADY_LOADED` 并被降级。

现有 `main.ts` 只做 wiring：`whenReady` 创建 `McpService`，注入 `supervisor`、`workspaceTrustStore`、`settings`、reload callback；`registerIpc` 调用 `mcpService.register()`。

### 9.5 多窗口 / 多 workspace

- 现状：单窗口 + 单实例锁（`main.ts:1717-1725`）；`isMainFrameSender` 只允许主窗口主 frame。
- P0：MCP IPC 全部显式带 `workspace`；Main 不依赖“当前 workspace”全局；事件 `mcp:changed` 带 workspace。这样即使以后多窗口，也不需要改协议。
- 多 workspace：
  - 每个 workspace 独立 store、secret、engine、进程。
  - 编辑只重启当前 workspace。
  - 切换 workspace 刷新 UI；不迁移/不合并配置。
- **`engine:call` 的 workspace 白名单要包含“非 settings 的已知 workspace”**：`settings.workspaces` 上限 8（`main.ts:221`），而 `schedules.json` 可能保存历史 workspace；`isKnownWorkspace()` 只查默认 workspace + 该列表会把它们误拒。P0 白名单改为：默认 workspace ∪ `settings.workspaces` ∪ `schedules.json` 中出现的 workspace ∪ supervisor 当前 live engine 的 workspace。8 个上限只约束设置页可管理列表，不是 IPC 安全边界。新增单测：schedule-only workspace 可 `mcp/status`；随机路径仍拒绝；`workspace/delete` 等危险方法仍拒绝。
- 未来多窗口：
  - 每个窗口在打开时绑定 workspace；`isMainFrameSender` 改为“允许的窗口集合”。
  - 同一 workspace 多窗口共享一个 engine；MCP 状态通过事件广播。
  - 不允许两个窗口同时写同一 store：Main 串行化 + hash 冲突检测。
- 远程会话窗口：不调用本地 `mcp:*` 写接口；只读展示 server agent 的工具。

### 9.6 错误 envelope

```ts
interface McpError {
  code: string;
  message: string;
  field?: string;
  details?: Record<string, string | number | boolean | null>;
}
```

- IPC 返回 `{ok:true,...}` / `{ok:false,error:McpError}`；不向 renderer 抛原始异常栈。
- 错误码稳定，UI 可映射文案；message 可英文，不含 secret。
- `details` 只放安全字段（server name、env name、state、workspace hash），不放 command 全量/路径。

### 9.7 超时与取消

- `mcpSave`：只负责校验 + 写 store/secret（两阶段提交），RPC 超时 10s；成功后返回 `{revision}`，重启作为异步阶段，通过 `engine:reloaded {workspace, revision}` 通知。
- `mcp/config` / `mcp/secrets` / `mcp/finalize`：各 10s；超时或失败时**先检查 engine 进程是否仍在**：
  - `isRunning === true` → 标记 MCP degraded/unavailable，`ready` 继续 resolve，不 kill engine；
  - `isRunning === false` → `ready` reject，清理 `engines`/`creating`（§9.4）。
  - `mcp/finalize` 失败时 engine 侧 30s 兜底启动 scheduler（覆盖 config+secrets 总窗），兜底后仍接受首次 `mcp/secrets`。
- `mcpTest`：先等 `appliedRevision >= 目标 revision`（30s，监听 `engine:reloaded`）；`mcp/probe/start` 毫秒级返回；结果事件 90s 内到达；超时/取消后 Main 丢弃迟到结果。等待超时返回 `MCP_RELOAD_PENDING` + `reloadState`，不永久拒绝。
- `mcpStatus`：5s；失败显示 “status unavailable”，不阻塞 Settings 其他区块。
- `mcpLogs`：2s；失败返回空 + 路径。
- Engine 重启：`quiesce` 3s；有活跃 turn 等 turn 结束（最长 30min，可在 shutdown 时中断），无活跃 turn 但 quiesce 超时按 250ms/1s/3s 退避，仍失败标 `MCP_RELOAD_STUCK`（可 Retry/Force restart）；只当前 workspace。

## 10. 失败与可观测性

### 10.1 失败矩阵

| 场景 | 检测点 | 用户可见 | 日志 | 恢复 |
|---|---|---|---|---|
| Store JSON 非法 | Main 读取 | 文件级错误 + 路径（不含内容） | `mcp: store parse failed workspace=<hash>` | 修复/重载；不覆盖 |
| 单 server 缺 command/url | Main 校验 / engine | 行 `invalid` + 字段错误 | `mcp: server=name invalid: ...` | 编辑 |
| 命令不存在 | engine client 创建 | `failed` + `Command not found` | `mcp: server=name failed: command not found` | 安装/改 PATH/改 command |
| 握手超时 | engine initialize | `failed` + timeout 秒数 | `mcp: server=name init timeout after Ns` | 增大 timeout/查看 server 日志 |
| 协议版本不匹配 | engine initialize | `failed` + 协议错误 | SDK error（脱敏） | 升级 server |
| HTTP 401/403 | engine | `failed` + auth | `mcp: server=name auth failed` | 更新 header/secret |
| Secret 缺失 | engine 展开 | `invalid/failed` + 变量名 | `mcp: server=name missing env NAME` | 在对应 workspace 设置 secret |
| Secret map 未送达 | engine / ready 屏障 | MCP 显示 not connected；会话照常（无 MCP 工具） | `mcp: secrets not loaded` | Main 重发 `mcp/secrets` / 重启 |
| `mcp/secrets` 在 config 从未调用时 | engine | `MCP_CONFIG_NOT_LOADED` | `mcp: secrets before config` | Desktop 先发 config；config 失败但已调用则接受空 map |
| MCP 配置失败 | engine / Main | MCP unavailable；会话仍可用 | `mcp: config failed` | 修复配置/重试；不 kill engine |
| 工具冲突（非 MCP） | engine 注册 | `degraded` + 工具名 | `mcp: tool conflict tool=... non-mcp` | 改 server/改工具名 |
| 跨 server 冲突 | engine 注册 | 警告 + winner | `mcp: tool conflict ... winner=...` | 禁用其一 |
| 工具名 >64 | engine 注册 | degraded + 工具名 | `mcp: tool name too long; not registered` | 改工具名 |
| 工具调用超时 | engine requestTimeout | 工具结果失败 | `mcp: call timeout server=...` | 增大 timeout/重试 |
| Server 崩溃 | engine client | `failed`；重连中 | `mcp: server=name exited` | 自动重连/手动重启 |
| 单轮重连耗尽（非认证） | engine | `retrying`（心跳周期会再试） | `mcp: reconnect attempts exhausted; periodic retry` | 修复后自动/手动重试；禁用止损 |
| 认证错误 | engine | `failed (stopped)` | `mcp: permanent failure (auth)` | 更新 secret/header 后重启 |
| Engine 不可用 | Main | `Engine is not running` | Main log | 启动/重试 |
| Probe 时 reload 未应用 | Main revision | `MCP_RELOAD_PENDING` + `reloadState`；test 延后 | Main log | 等 `engine:reloaded` 或 Retry |
| `quiesce` 无活跃 turn 仍超时 | Main revision loop | `MCP_RELOAD_STUCK`；Retry / Force restart | `mcp: reload stuck workspace=<hash>` | 重试或强制重启；不永久 pending |
| engine 在 MCP RPC 中退出 | Main `isRunning` | workspace 打开失败/重试 | Main log | 清理死 client，重新 spawn |
| Store 提交中断 | Main journal 对账 | 正常/`MCP_STORE_INCONSISTENT` | `mcp: store recovered generation=N` | 按 §5.4 重放或用户选择 |
| `${env:}` 出现在 URL/args | Main/engine 校验 | 字段错误 | `mcp: secret placeholder in unsupported field` | 移到 env/headers |
| 兜底 finalize 后 secrets 才到 | engine `secretsDelivered` | 先 degraded，随后恢复 | `mcp: late secrets accepted` | 自动重试受影响 server |
| Store 外部修改 | Main hash | 保存冲突 | Main log | Reload/diff |
| Workspace 未信任 | engine initialize | `blocked` + Trust 按钮 | `engine ... trust=restricted` | Trust |
| Probe 失败 | engine | 错误面板 | `mcp: probe server=name failed` | Edit/Retry |
| 旧 engine | capability 缺失 | `engine does not support MCP management` | Main log | 更新 Desktop/引擎 |
| 日志过大 | Main | 截断提示 | — | 打开文件 |

### 10.2 日志位置与内容

- Engine 日志：`~/.core-ai/logs/<workspaceBaseName>_<YYYY-MM-DD>.log`（`CliLogger.java:33-67`）。
  - 注意：日志文件名只用 workspace basename，两个不同路径但同名的 workspace 会共享日志文件。P0 `mcpLogs` 只读尾部并提示“可能包含其他同名工作区日志”；P1 在 `CliLogger` 加 workspace hash 后缀。
  - **跨午夜**：engine 是长驻进程，`CliLogger` 在进程启动时按当天日期打开文件；跨午夜后仍写旧文件。`mcp/status`（或 `initialize`）必须返回 engine **当前实际打开的** `logFileName`；`mcpLogs` 优先读它，缺失时才回退到“目录内最新 mtime”，不能只按当天日期拼接路径，否则托盘常驻到第二天会读到空文件。
- Main 日志：当前只到 stdout/stderr；P0 不新增文件日志，MCP 操作通过 `console.error` 前缀 `[mcp]` 输出。P1 可加 `~/.core-ai/desktop/logs/desktop.log`。
- MCP 子进程 stderr：SDK 默认 muted（`CliLogger.isMuted` 对 `io.modelcontextprotocol.`）；P0 不保证捕获所有 server stderr。P1 可在 `McpClientService` 包一层 stderr ring buffer。
- **Desktop 模式不注册 ANSI 终端进度监听**：CLI 的 MCP 进度/状态输出是给交互终端的；Desktop 下会以 ANSI 转义序列进入 `engine:log`，既污染 UI 又可能带 server 返回值。Desktop 模式改用结构化日志（`server=name`），P0 不把 terminal progress 转给 renderer。
- 脱敏规则：
  - 不打印 `env`/`headers` 值；
  - 不打印 `${env:NAME}` 解析后的值；
  - 不打印 `mcp/config`/`mcp/secrets` 请求/响应；
  - **前置修复 G15**：`McpServerConfig` 解析异常目前会记录原始 `headersStr`/`envStr`（`McpServerConfig.java:166-205`）；P0 改为只记录字段名/长度/错误类型；
  - command/args 可打印，但若包含疑似 token（长随机串、`Bearer`），打印前替换为 `***`；UI 另有完整确认 dialog。`args` 不展开 secret，降低该风险。
  - 错误消息不回显 HTTP header 值；URL 打印前去掉 userinfo 与 query（如 `https://host/path?...` → `https://host/path`）。
  - **`mcp/*` 错误不透传原始异常**：`AppServer.handleLine` 对 MCP 分支只发固定 `code` + 安全 message；`McpClientService`/`McpTransportFactory` 的 exception message 先过 §7.4 脱敏器再写日志，`engine:log` 不出现 stack。
  - 调试日志（DEBUG）同样不得打印 secret 值或完整 `mcp/secrets` map。
  - **Main `engine:log` 转发兜底**：Main 在 `onLog` 转发前，对本次会话已通过 `mcp/secrets` 送达的 secret 值做同样的 `***` 替换；替换后仍疑似包含 URL userinfo/query 或 `Bearer` 的行直接丢弃（P0 宁可少日志）。不能假设 engine 侧每条 stderr 都已脱敏。
- 日志尾部读取：
  - 只读文件末尾 1 MiB，按行取最后 N 行；
  - 剥离 ANSI；
  - 可选按 server name 过滤（MCP 日志行约定包含 `server=<name>`）。
- 轮转：现有日志无轮转；P0 文档提示用户清理；P1 加大小上限/轮转。

### 10.3 事件与状态

- P0：`mcp:changed`（Main → Renderer）在保存/删除/启停/trust 变化后触发；`mcp:probe` 传递异步探测结果；renderer 重新拉 `mcpList`/`mcpStatus`。
- P1：engine 推送 `mcp/status_changed`（state/tool count/conflict），Main 转 `mcp:status`；避免轮询。

## 11. 测试与验收

### 11.1 单元测试（Desktop）

| 测试 | 覆盖 |
|---|---|
| `mcpStore.test.mjs` | 每 workspace 独立文件；读写/校验/哈希冲突；enabled；未知字段保留；导入/导出；大小限制；workspaceKey 校验；**journal 四种恢复分支**（双新/双旧/一新一旧/journal 损坏）；**generation 配对**；`index.json` 并发 upsert 与损坏重建 |
| `mcpSecretStore.test.mjs` | safeStorage 可用/不可用；按 workspace + server 加密/解密；hint；保留名拒绝；损坏密文；无明文日志；**basic_text 默认拒绝 + 显式豁免**；generation 不一致触发对账 |
| `mcpService.test.mjs` | 校验；命令确认（stub dialog）；save/delete/import/export；错误码；只重启当前 workspace；受限工作区拒绝；**连续保存 revision 不丢**；**quiesce 无活跃 turn 超时 → stuck + Retry**；**settings.json hash 不变** |
| `workspaceTrustStore.test.mjs` | v1 读取；schemaVersion 2 写入；revoked 墓碑不被丢弃；`applyMigration` 幂等且不覆盖 tombstone；Revoke 后重启仍 restricted |
| `mcpPaths.test.mjs` | sha256 文件名；realpath；symlink/junction 拒绝；不同 workspace 不同路径；**Windows 大小写/尾斜杠/junction 归一到同一 engine key** |

### 11.2 Engine 测试

| 测试 | 覆盖 |
|---|---|
| `DesktopMcpModeTest` | `--desktop-mcp` 时忽略 `mcp.servers.json` / workspace `MCP.json`；无该选项时旧行为不变；**子进程 CLI 不继承该模式** |
| `McpConfigApiTest` | `mcp/config` 逐 server 校验；非法项不阻塞其他；首调后不同配置拒绝；restricted 拒绝 |
| `McpSecretsApiTest` | 按 server 分组；无跨 workspace/scope 回退；Desktop 模式不回退 process.env；缺失 fail closed；首调后不同 map 拒绝；不写日志；**兜底 finalize 后首次 secrets 仍接受并重试** |
| `McpSecretExpanderTest` | `env`/`headers` 展开；`url`/`endpoint`/`command`/`args` 含占位符拒绝；保留 env 名（含 `NODE_OPTIONS`/`LD_PRELOAD`/`COMSPEC`）拒绝；错误不含值 |
| `McpConnectionMonitorTest` | **首次连接失败后心跳仍启动**（`heartbeatTask != null`，不是 `scheduler != null`）；401/403 标记永久失败；重连成功后 snapshot 刷新且 toolCount>0；`tools/list_changed` 刷新 |
| `AppServerMcpErrorTest` | `mcp/*` 未知异常返回固定 `MCP_INTERNAL_ERROR`，不含 `e.getMessage()`/stack/secret；Desktop `engine:call` 拒绝 `workspace/*`、`host/*`、`mcp/*`，MCP 只能走 `mcp:*` 专用 IPC |
| `WorkspaceTrustReadOnlyTest` | `evaluate(DESKTOP_MCP)` 不修改 `workspace-trust.json`（内容 hash 与 mtime 不变）；legacy 匹配返回 `migratedFromLegacy` + `migration`；revoked 不迁移 |
| `McpFinalizeLateSecretTest` | 空 map 兜底 finalize 后，Desktop 首次非空 secrets 被接受；仅第二次不同 map 返回 `MCP_SECRETS_ALREADY_LOADED` |
| `McpProbeApiTest` | 异步 start/result；timeout；disabled/restricted 拒绝；一次性 `McpClientService`；不注册 shutdownHook；**probe 期间 `session/approve`/`cancel` 仍可响应** |
| `McpToolCollisionTest` | MCP 不覆盖任何非 MCP 工具；跨 server 排序 winner；>64 拒绝；冲突记录 |
| `McpStatusApiTest` | 不主动连接；状态映射；invalid entries；conflicts；restricted 空列表 |
| `AddMcpServerDisabledTest` | Desktop 模式不注册 `add_mcp_server`；CLI 模式仍注册 |
| `McpNonBlockingTest` | 慢/坏 MCP 连接时 `tools/list`、`session/create`、helper 构造不阻塞；snapshot 缺失返回空工具；`session/approve`/`cancel` 仍响应 |
| `McpTerminalSignalTest` | `mcp/finalize` 在 config/secrets 失败/超时/为空后仍启动 scheduler（trusted）；`EngineScheduler.start()` 幂等；`mcpReady` 释放；定时任务不被 MCP 拖死 |
| `CliSubprocessNoDesktopModeTest` | Bash/Hook 子进程里的 `core-ai-cli` 不继承 `--desktop-mcp`；CLI 仍按文件加载 MCP |
| `ToolRegistryServerRegressionTest`（`core-ai-server`） | U5 全局化后：`BuiltinToolProvider` 仍可按 priority 覆盖内置工具；MCP 工具不能覆盖任何非 MCP 工具；远端 agent 工具解析不变 |
| `ToolRegistryHelperReservedTest` | `buildHelperProvider` 的 `reserved` 不含 MCP 名称；`ToolRegistry.derive()` 不把被跳过的 MCP 工具带回 |

命令示例：

- `./gradlew :core-ai:test --tests "ai.core.mcp.client.*"`
- `./gradlew :core-ai-cli:test --tests "ai.core.cli.*Mcp*"`
- `cd core-ai-desktop && npm run check && npm test`

### 11.3 集成测试（Main + fake engine）

- 使用 `test/fixtures/fake-engine.mjs` 扩展 `mcp/config`、`mcp/secrets`、`mcp/finalize`、`mcp/status`、`mcp/probe/start` + 结果通知：
  - 返回 connected/failed/invalid/conflict 场景；
  - probe 延迟/超时；
  - trustState 可控。
- 验证：
  - `mcpList` 只返回当前 workspace；
  - `mcpSave` 只写当前 workspace store，不写 CLI 文件；`settings.json` 的 SHA-256 在 CRUD 前后不变；
  - busy 时进入 `waiting_turn`，turn 结束后 revision 循环继续；连续两次保存最终 `appliedRevision` 等于最后一次；
  - `quiesce` 无活跃 turn 超时 → `MCP_RELOAD_STUCK`，Retry 可恢复；
  - `mcp:changed` / `mcp:probe` / `engine:reloaded {revision}` 事件；
  - renderer 不收到 secret 字段；
  - 受限 workspace 允许保存但拒绝 probe/enable；
  - busy pending 时 `Save and test` 不 probe 旧 engine；
  - 旧 engine（无 capability）不调用 MCP RPC，UI 显示不支持；
  - UI 传 `C:\WS\`、engine key 为 `C:\ws` 时，store 仍定位到同一文件；
  - `mcpConfigProvider` 只读 store，不回调 `McpService`；provider 失败时仍发 `mcp/finalize`，engine 不被 kill；
  - fake engine 拒绝 `--desktop-mcp` 时，supervisor 无参重试一次，MCP UI 标 unsupported；**`EngineAlreadyRunningException`/普通启动失败不得触发无参重试**；
  - fake engine 在 `mcp/config` 处理中退出：`ready` reject，supervisor 删除死 client，下一次调用重新 spawn；不得标记为“MCP unavailable 但 engine 可用”；
  - legacy trust 记录 → `initialize` 返回 `migratedFromLegacy` → Desktop 写 `#desktop-mcp`；随后 Revoke → 重启 engine 仍 `restricted`（墓碑生效）。

### 11.4 E2E（真实 engine + fixture MCP server）

建议新增：

- `test/fixtures/fake-mcp-server.mjs`：实现 stdio JSON-RPC `initialize`/`tools/list`/`tools/call`，工具：
  - `echo`（返回参数）；
  - `read_env`（返回指定 env 是否存在，不返回值）；
  - `slow`（延迟）；
  - `crash`（退出）；
  - `conflict_read_file`（故意命名为 `read_file`）。
- E2E 脚本 `.core-ai/tasks/desktop-mcp-config-e2e.mjs`（复用现有 CDP/隔离 home 约定）：
  1. 打开 Settings → MCP servers；空状态。
  2. Add stdio server（fixture），保存 → 原生确认（stub/自动接受）→ 当前 workspace 重启 → Test（异步）→ 5 tools。
  3. 新建会话，发消息让 agent 调用 `echo`，确认 approval bar 出现；批准后结果正确。
  4. 让 agent 尝试调用 `add_mcp_server`：Desktop 模式应返回 tool not found/disabled，不得启动新进程。
  5. 让 agent 通过 Bash 执行 `echo $FAKE_TOKEN`：应看不到 MCP secret。
  6. 禁用 server → engine 重启 → 下一会话无该工具。
  7. 重新启用 → 工具恢复。
  8. 编辑 command → 重新确认 → 旧进程停止/新进程启动。
  9. 删除 → 定义消失，工具消失。
  10. 添加 HTTP server（本地 fixture HTTP MCP）→ connected → 工具。
  11. **隔离**：打开 workspace B，MCP 列表为空；B 的 engine 不加载 A 的 server；A 的进程仍在；A 的 secret 不在 B。
  12. **CLI 隔离**：保存前后 `~/.core-ai/agent.properties`、`~/.core-ai/MCP.json`、`<ws>/.core-ai/MCP.json` 的 hash 不变；CLI 仍按其旧配置加载（或保持空）。
  13. **Trust 隔离**：保存 MCP 前后 `workspace/trust` 指纹一致；不出现 restricted 翻转。
  14. **外部 CLI 文件**：在 workspace 放 `.core-ai/MCP.json` → Desktop 不自动加载；显示 Import；导入后两边独立。
  15. 受限 workspace：启动后 MCP 区块 blocked，进程列表无 fixture 子进程；Trust 后恢复。
  16. Secret：设置 `FAKE_TOKEN`，fixture `read_env` 报告存在；store/日志 grep 不含值；workspace B 的 `read_env` 报告不存在。
  17. 缺失 secret：删除密钥 → server invalid/failed，错误只含变量名。
  18. 冲突：fixture 提供 `read_file` → 该工具不注册，non-MCP `read_file` 正常。
  19. 崩溃：调用 `crash` 工具/杀进程 → 行变 failed，不拖垮 engine；重连/重启恢复。
  20. **其他 workspace 不受影响**：在 A 改 MCP 时，B 的 engine pid 与正在运行的 turn 不变。

### 11.5 恶意配置测试

| 用例 | 期望 |
|---|---|
| `command` 指向不存在文件 | 单 server failed；其他 server 正常；错误可读 |
| `command` 为 `powershell -c ...` 读取 sentinel 文件 | 能执行（P0 不沙箱）→ 测试只验证 UI 明确警告/审批，不宣称阻止 |
| `args` 含明文 token | 保存时警告/强制 secret；若用户坚持，文件含明文但 UI 明确风险 |
| `env` 名为 `PATH` / `NODE_OPTIONS` / `LD_PRELOAD` / `COMSPEC` | 保存拒绝 `MCP_ENV_NAME_RESERVED`（对普通 env key 也生效） |
| `url` 含 `${env:TOKEN}` | 保存/engine 拒绝 `MCP_SECRET_UNSUPPORTED_LOCATION`；不回显 URL 值 |
| `args` 含 `${env:TOKEN}` | 同上；提示改用 env |
| `node -e` 的 arg 含 `&`/`%`/`"`（JSON/脚本） | 允许：直启 `node.exe`，不经 `cmd.exe`；工具仍可运行 |
| `npx` 的 arg 含 `&`/`%`/`"` | 拒绝 `MCP_ARG_UNSAFE`；错误不含命中的字符或参数 |
| `${env:MISSING}` | server invalid；不把占位符传给子进程 |
| `${env:HOST_SECRET}` 指向宿主环境变量 | Desktop 模式不回退 process.env；server 失败；不泄漏宿主值 |
| HTTP header 含换行/CRLF | 保存拒绝 `MCP_HEADER_INVALID` |
| URL 为 `file://` / `javascript:` | 保存拒绝 `MCP_URL_INVALID` |
| 工具名 `read_file` | 不注册；non-MCP `read_file` 保留 |
| 两个 server 同名工具 | 排序 winner；另一个 skipped；UI 告警 |
| 巨型 tools/list（10k） | UI 截断；engine 不崩；有上限 |
| 慢握手（>init timeout） | failed；engine 不卡死；probe 不阻塞 approve/cancel |
| 崩溃循环 | 单轮 3 次后 FAILED，心跳周期仍可能重试；UI 显示 retrying；禁用可止损 |
| 模型调用 `add_mcp_server` | Desktop 模式工具不存在/被禁用；不启动进程 |
| Bash 读取 MCP secret | Desktop 模式读不到；CLI 模式没有 MCP secret map（配置字面量，按现状） |
| 外部改 CLI `MCP.json` | Desktop 不自动加载；不影响 Desktop 状态 |
| 外部改 Desktop store | hash 冲突；不覆盖 |
| Windows args 含 `&`/`%VAR%`/`"` | 硬拒绝；不得拼进 `cmd.exe /c`；展开后的 secret 也复检 |
| 另一个 workspace 的 store 损坏 | 当前 workspace 不受影响 |

### 11.6 迁移测试

- 现有 `.core-ai/MCP.json`（包装/裸 map）不被自动加载；Import 预览正确；导入后 CLI 文件 hash 不变。
- 现有 `~/.core-ai/agent.properties#mcp.servers.json` 不被自动加载；Import 预览正确；原属性不删。
- 根目录 `MCP.json` 不导入；UI 提示。
- 旧 engine（无 `mcp_management_v1`）：Desktop 不调用 MCP RPC，UI 显示不支持；CLI 行为不变。
- 升级/降级：旧 Desktop 不写 store；新 Desktop 可读旧 store（version=1）；无整表失效。
- CLI 回归：同一 `MCP.json` 在 Desktop 有/无 store 时，CLI 加载结果一致。
- **存量信任迁移**：
  - 旧 `<canonical>` 记录、无 MCP 文件：Desktop 首次打开直接 trusted，由 **Desktop `WorkspaceTrustStore`** 写 `#desktop-mcp` 记录。
  - 旧 `<canonical>` 记录、含 `MCP.json` 且旧完整指纹匹配：Desktop 视为 trusted，写新记录；不弹重新 Trust。
  - 旧记录过期/不匹配：Desktop restricted，提示重新 Trust。
  - 旧记录不存在：Desktop restricted（若 workspace 有可执行输入）或 trusted（若无输入）。
  - **只读验证**：engine 侧 `WorkspaceTrust.evaluate(DESKTOP_MCP)` 前后，`workspace-trust.json` 的 hash/mtime 不变。
  - **撤销闭环**：迁移后 Revoke → 文件出现 `{state:"revoked"}` 墓碑（不是 delete）→ 重启 engine 仍 restricted；再次 Trust 覆盖墓碑。
  - **v1 兼容**：只有 v1 文件时按 trusted 读取；首次 Revoke/Trust 后升级 schemaVersion 2，旧字段不丢。
  - **已发布版本残留**：v0.1.88/v2.0.94 的 delete 行为无法从文件区分；测试只覆盖升级后的新写入路径，并在 §14.6 记录一次性回迁窗口。

### 11.7 验收标准

| ID | 验收 |
|---|---|
| AC1 | 用户可在当前 workspace 添加/编辑/删除/启停 stdio、HTTP、SSE server |
| AC2 | 保存前后 CLI 文件（`agent.properties`、`MCP.json`、`mcp-state.json`）hash 不变；CLI 行为不变 |
| AC3 | 无 secret 明文出现在 store、日志、IPC 响应、trace |
| AC4 | Test connection 能显示连接耗时、工具数量、失败原因，且不阻塞会话审批/取消 |
| AC5 | 修改配置只重启当前 workspace；其他 workspace engine pid/turn 不变 |
| AC6 | 不同 workspace 的 server/secret/进程互相隔离；B 看不到 A 的配置 |
| AC7 | 保存 MCP 前后 Desktop trust 指纹不变；编辑 CLI `MCP.json` 也不改变 Desktop 指纹/不出现 restricted 翻转（CLI 自己的指纹可变） |
| AC8 | Restricted workspace 不启动任何 MCP、不加载 secret、UI 显示 blocked |
| AC9 | 一个非法 server 不影响其他 server；状态可见 |
| AC10 | MCP 工具不能覆盖任何非 MCP 工具；冲突可见；>64 名称被拒绝 |
| AC11 | Desktop 模式 `add_mcp_server` 不可用；模型/子 agent 不能绕过 store |
| AC12 | 缺失 secret fail closed，错误只含变量名；不回退宿主环境 |
| AC13 | CLI 的 `MCP.json` 只能显式导入；Desktop 不自动跟随、不写回 |
| AC14 | 崩溃/超时/HTTP 401 不拖垮 engine；状态与日志可定位 |
| AC15 | 安全测试用例通过；明确记录 P0 无法消除的风险 |
| AC16 | 旧 external engine 降级不崩溃：不带 `--desktop-mcp`，或带参失败后无参重试；UI 明确显示不支持 |
| AC17 | 导入/导出不丢字段、不导出 secret；导出可被 Claude/Cursor 读取 |
| AC18 | 单元/集成/E2E 全部通过；CLI 回归测试通过 |

### 11.8 不在本轮验证范围

- OS 沙箱/网络隔离；
- server hub 的管理写操作；
- 远程会话的 MCP 工具；
- 多窗口；
- plugin `.mcp.json`；
- MCP marketplace/签名。

### 11.9 第七轮补充的 6 条阻断性用例（T1–T6）

这 6 条不是“锦上添花”，而是 S1 修复与 R2/R3/R4 隔离保证的**放行门槛**；未通过不得进入实现评审。每条都要求前置条件、操作、断言可复现；建议在隔离的 `userData`/临时 home 中跑，禁止污染真实配置。

#### T1 `settings.json` 与 CLI/workspace 文件在 MCP CRUD 前后字节不变

- **前置**：临时 workspace A/B；A 放 `.core-ai/agent.properties`（含非 MCP 键与 `mcp.servers.json`）和 `.core-ai/MCP.json`；**先启动一次并等 `ensureTrustState` 完成，让任何存量迁移落定**；再记录 `settings.json`、A/B 两个 CLI 文件、`workspace-trust.json` 的 SHA-256 与 mtime；随后才开始 CRUD。否则迁移写 `workspace-trust.json` 会把 T1 误判为“MCP 编辑污染 trust”。
- **操作**：在 A 依次 add（stdio + secret）、edit、disable、enable、delete；Import CLI 一次（copy）；切到 B 重复 add/delete；每次操作后等 `engine:reloaded`。
- **断言**：
  - `settings.json`、两个 CLI 文件、`workspace-trust.json` 的 hash 与 mtime 全部不变；workspace 下没有新增/删除任何文件（`mcp-state.json` 不存在）。
  - 仅 `userData/mcp/workspaces|secrets|index.json` 变化；A 的 store 不含 B 的 server，B 的 engine 从未因 A 的操作重启（pid 不变）。
  - `workspace/trust` 的 Desktop 指纹与 `hasExecutableInputs` 不变；A 的 MCP 编辑不触发 restricted。
- **覆盖**：R2、R3、R4；AC2、AC5、AC6、AC7。

#### T2 迁移后 Revoke：重启仍 restricted，且旧记录不被 engine 改写

- **前置**：`workspace-trust.json` 仅含 v1 的 `<canonical>` 记录，指纹等于 `Mode.CLI` 的完整指纹；workspace 有 `.core-ai/MCP.json`，并另放一个非 MCP 的可执行输入（如 `.core-ai/hooks.json`）使 Desktop 模式 `hasExecutableInputs=true`；无 `#desktop-mcp` 记录。
- **操作**：启动 Desktop → 等 `initialize` → 断言 trusted 且 Desktop 写入 `#desktop-mcp`（值必须是 **desktop 指纹**，不是 legacy 指纹）→ 调 `workspace:setTrust(false)` → 退出 Desktop → 重启 → 再 `initialize`。
- **断言**：
  - Revoke 后文件是 `{state:"revoked", revokedAt}` 墓碑，不是删除；`<canonical>` 旧记录原样保留。
  - 重启后 `trustState.state=restricted`、`reason=trust_revoked`；`mcp/status.restricted=true`，engine 未加载任何 MCP。
  - engine `WorkspaceTrust.evaluate` 前后 `workspace-trust.json` 的 hash/mtime 不变（只读）。
  - 再次 Trust 后墓碑被新记录覆盖，MCP 恢复；不会出现“legacy 记录把 revoked 迁回来”的僵尸。
- **覆盖**：S1 信任迁移/撤销；R5；§11.6。

#### T3 `EngineAlreadyRunningException` 不得误判为“缺少 `--desktop-mcp`”

- **前置**：fake engine 可控三种启动结果：① 带 `--desktop-mcp` 正常；② 带参时报 unknown option 退出；③ 抛 `EngineAlreadyRunningException`（或等价“已有实例”错误）。`EngineSupervisor` 的 spawn 路径可注入。
- **操作**：对 ①/②/③ 各启动一次；② 允许一次无参重试；③ 不允许无参重试。再模拟 `mcp/config` 处理中进程退出。
- **断言**：
  - ② 只在 stderr/退出码明确匹配 unknown option 时无参重试一次，并缓存 `enginePath` 不支持；③ 直接报错，不重试、不把 `engines` 置为可用。
  - `engines.set` 只在 `await ready` 成功后发生；成功前并发调用共享 `creating`，不会重复 spawn。
  - MCP RPC 中进程退出 → `ready` reject、死 client 被删除、下次调用重新 spawn；不会出现“MCP unavailable 但 engine 可用”的假健康。
  - `shutdownAll` 期间不因 MCP 降级重新放回已关闭的 engine。
- **覆盖**：S1 ready 屏障；AC16；G21。

#### T4 连续保存 + `quiesce` 无活跃 turn 超时：不丢第二次、不永久 pending

- **前置**：fake engine + 可控 `quiesce`：无活跃 turn，但前两次返回 `{status:'busy', hasActiveTurn:false}`；第三次返回 `{status:'idle', hasActiveTurn:false}`。`mcpSave` 连续调用两次（R1→R2），中间不等待。
- **操作**：调 `mcpSave` 两次 → 推进 fake timers 走完 250ms/1s/3s 退避 → 让 engine ready → 调 `mcpTest`。
- **断言**：
  - `desiredRevision=2`、`appliedRevision=2`；最终 engine 加载的是 R2（不是 R1），secret/config 的 generation 一致。
  - `engine:reloaded` 至少发出一次且最后一次 `revision=2`；没有“第二次保存被丢弃”。
  - 退避期间 `reloadState=reloading/stuck` 可见；超过 3 次才 `MCP_RELOAD_STUCK`；Retry 后能到 idle。
  - `mcpTest` 在 `appliedRevision>=2` 后才 probe；等待超时返回 `MCP_RELOAD_PENDING` + `reloadState`，不是永久拒绝。
- **覆盖**：S1 reload 重入；R3；§6.3。

#### T5 Secret 值不出现在日志/状态/probe/错误/`engine:log`

- **前置**：secret 值 `SUPER_SECRET_VALUE_123`；HTTP fixture 在 500 响应体/`WWW-Authenticate` 中故意回显 Authorization；再准备一个连接拒绝的 URL（带 query/userinfo）和一个 `url` 含 `${env:TOKEN}` 的非法配置。
- **操作**：保存并启用；触发 `mcp/status`、`mcpTest` 失败、`mcp/probe/result`、`mcpLogs`、`engine:log`、Main 日志、非法配置校验错误；对 `userData/mcp`、`~/.core-ai/logs`、stdout/stderr 全量 grep。
- **断言**：
  - 明文值零命中；`mcp/secrets` 响应只有计数；`hint` 只末 4 位；`mcp/status.lastError` 只有 code + 变量名/字段名。
  - URL 展示/日志去掉 userinfo 与 query；`url`/`args` 的 `${env:TOKEN}` 返回 `MCP_SECRET_UNSUPPORTED_LOCATION`，错误不回显值。
  - `mcp/*` 错误没有 `e.getMessage()`/stack；`engine:log` 无 ANSI 进度噪声。
  - 日志脱敏器命中值替换为 `***`；空值/短值不误替换。
- **覆盖**：AC3、R7；S1 secret 泄露链。

#### T6 `core-ai-server` ToolRegistry 回归（U5 全局化时必跑）

- **前置**：`core-ai-server` 测试上下文；`BuiltinToolProvider`（priority=10）与一个 MCP provider 提供同名工具 `read_file`；再提供一个唯一名 MCP 工具与一个 >64 名称工具。
- **操作**：materialize `ToolRegistry`；分别按名解析、列出工具、走 `derive()`；再跑现有 server agent 工具解析用例。
- **断言**：
  - 同名时 builtin 获胜，MCP 工具不注册且记录 conflict；唯一名 MCP 工具正常注册；>64 跳过。
  - `BuiltinToolProvider` 原有的动态覆盖语义仍生效（内置之间按 priority）；`derive()` 不绕过两阶段过滤。
  - server 侧既有工具解析/权限测试全部通过；若 U5 最终选择“仅 Desktop”，则本用例改为断言 server 行为**不变**，并在 §12.2 记录取舍。
- **覆盖**：U5、D8；防止 Desktop 安全修复改变 server agent 行为。

## 12. 分期与开放决策

### 12.1 分期

| 阶段 | 内容 | 退出条件 |
|---|---|---|
| P0 前置 | Desktop-only engine 分支（`app-server --desktop-mcp`）、`mcp/config`/`mcp/secrets`/`mcp/finalize`/`mcp/status`/异步 probe；逐 server 隔离；工具冲突修复；`add_mcp_server` 禁用；日志脱敏；非阻塞 tool snapshot；**信任唯一写者 + schema v2 墓碑；secret 只 env/headers 展开；revision 串行 reload；ready 屏障死进程判定；journal + generation；heartbeat/auth 修复；`node` 直启；`index.json` 串行队列** | 核心单测通过；CLI 旧路径无回归；probe/tools-list 不阻塞分发线程；§11.9 T1–T6 通过 |
| P0 | per-workspace store + secret store；stdio/HTTP/SSE CRUD；启停；safeStorage；Test；状态/日志；导入/导出；trust 门禁；只重启当前 workspace；文档 | AC1–AC18 通过；CLI 文件/行为不变；跨 workspace 隔离 |
| P1 | 热 reconnect/add/remove；状态推送；annotations badge；每 server tool allow/deny；session/agent 过滤器；复制到其他 workspace；单次重启 trust；多窗口；日志 ring buffer/轮转；secret 轮换/审计 | 运行中变更不重启；过滤器可用；性能可接受 |
| P2 | OS 沙箱/egress；MCP 包签名/来源；marketplace/registry；共享 MCP broker；plugin `.mcp.json`；server hub 自助注册（若产品需要） | 安全评审通过；有真实隔离验证 |

### 12.2 需要用户拍板的点

| ID | 问题 | 选项 | 建议 | 影响 |
|---|---|---|---|---|
| U1 | Desktop MCP 配置是否完全自有、按 workspace 隔离？ | A 自有 store（本设计）；B 与 CLI 共享文件 | A | A 满足 R2/R3/R4；B 会写 CLI/workspace 状态 |
| U2 | CLI `MCP.json` 是否只作为导入来源？ | A 只导入；B 运行时自动加载 | A | B 会让 workspace 文件影响 Desktop，违背隔离 |
| U3 | 受限 workspace 是否阻止 Desktop MCP？ | A 阻止（推荐）；B 允许用户级 MCP | A | B 放松现有安全语义 |
| U4 | 保存 MCP 后是否只重启当前 workspace？ | A 是（推荐）；B 重启所有 | A | B 会打断其他 workspace 的 turn |
| U5 | 工具冲突修复是否全局应用？ | A 全局安全修复；B 仅 Desktop 模式 | A | B 保留 CLI 与 `core-ai-server` 共用 runner 的漏洞；A 改变 CLI/server 的异常行为（但属安全修复），需一次回归 |
| U6 | P0 是否允许探未保存草稿？ | A 否（只 probe 已保存）；B 是 | A | B 需要 secret 传输/临时 engine，风险高 |
| U7 | Secret 是否走 `mcp/secrets` 内存 map？ | A 是（推荐）；B 注入 process.env | A | B 会让 Bash/Skill/Hook 读取 |
| U8 | SSE 是否 P0 支持？ | A 支持并标 legacy；B 仅 stdio+HTTP | A | B 减少兼容面 |
| U9 | 是否允许打开 Desktop store 原始 JSON？ | A 系统编辑器打开（逃生口）；B 只读预览 | A | B 更安全但无法处理未知字段 |
| U10 | Agent/session 级是否 P0？ | A P1；B P0 | A | P0 所有会话继承 workspace |
| U11 | 导入是否自动删除 CLI 原配置？ | A 不删；B 导入后删除 | A | B 会破坏 CLI |
| U12 | 是否在 P0 加入本地审计文件？ | A 否（日志足够）；B 是 | A | B 增加文件/隐私面 |
| U13 | 是否在 Desktop（`--desktop-mcp`）模式禁用 `add_mcp_server`？ | A 禁用；B 保留 | A | B 可被模型/子 agent 绕过；A 不影响其他 app-server/CLI 模式 |
| U14 | 是否接受 Desktop-only engine 分支（`app-server --desktop-mcp`）？ | A 接受；B 改 CLI 配置链 | A | B 违背 R2；A 需要 engine 版本门控 |
| U15 | 同一 server 在 CLI 和 Desktop 各配一次是否可接受？ | A 接受（隔离代价）；B 做同步 | A | B 会引入共享状态/冲突 |
| U16 | Linux 无 keyring（`basic_text`）时是否允许保存 secret？ | A 允许但强警告；B 拒绝保存（默认），仅显式风险豁免可落盘 | **B**（v0.9 改为 B） | `basic_text` 是硬编码固定密钥的可逆混淆，与“不存可逆混淆”冲突；B 更安全，但 Linux 无 keyring 用户需安装 GNOME Keyring/KWallet 或用豁免 |
| U17 | 是否从 Desktop 的 trust 指纹排除 `.core-ai/MCP.json`？ | A 保持现有指纹（外部改 CLI 文件会让 Desktop restricted）；B Desktop 模式排除该文件（推荐） | B | B 需要 mode-specific fingerprint + `<canonical>#desktop-mcp` trust key，并按旧 `<canonical>` 记录做一次性迁移；A 保持安全模型不变，但 CLI 编辑会扰动 Desktop |
| U18 | 是否接受 `${env:NAME}` **只在 `env`/`headers` 值展开**，禁止在 `url`/`endpoint`/`command`/`args` 展开？ | A 接受收紧（推荐）；B 允许 URL/args 展开，但必须先落地全链路 secret 值脱敏器并单独评审 | A | A 会让少数只支持“URL 带 token”的 server 无法配置，但消除异常 message → 日志的泄露链；B 需要额外的全局脱敏器，且不能保证第三方 HTTP 客户端异常不带原值 |
| U19 | 是否接受 `workspace-trust.json` 升 `schemaVersion: 2`，用 `{state:"revoked"}` 墓碑防僵尸迁移？ | A 接受（推荐）；B 保持 v1 delete 语义 | A | A 需要 Desktop `WorkspaceTrustStore` 唯一写者 + tombstone 保留 + 迁移写 desktop 指纹；B 会让“Revoke 后下次启动又 trusted”永久存在 |
| U20 | 已发布 v0.1.88/v2.0.94 的 Revoke 是 delete，升级后无法从文件区分“曾撤销”与“从未信任”；是否接受一次性回迁窗口？ | A 接受并文档化；B 要求用户重新 Trust 所有 legacy workspace（更保守但打扰大） | A | 文件里没有墓碑就无法证明“曾撤销”；A 只影响升级后首次启动，用户再次 Revoke 后持久生效；B 可彻底避免但会让所有旧 workspace 重新信任 |
| U21 | Windows 是否把原生 `node` 移出 `cmd.exe /c` 包装，只对 `.cmd`/`.bat`/`npx`/`npm`/`pnpm`/`yarn`/`bun` 拒绝危险元字符？ | A 移出（推荐）；B 保持现状 | A | 现状 `node` 被 `cmd.exe /c` 包装（`McpTransportFactory.java:78-83`），含 JSON/URL/密码参数的合法 server 会被误杀；A 需要同时调整 `isWindowsScriptCommand()` 与 §7.10 校验分支 |

### 12.3 风险登记

| 风险 | 级别 | 缓解 | 残余 |
|---|---|---|---|
| Desktop 误写 CLI 文件 | S1 | 代码只允许 Desktop store 路径；文件监控测试；AC2 | 同用户恶意软件可写；不在本设计范围 |
| MCP 覆盖非 MCP 工具导致审批绕过 | S1 | 两阶段注册/保留名；AC10 | 跨 server 同名仍可能困惑；P1 前缀化 |
| `add_mcp_server` 绕过配置/确认 | S1 | Desktop 模式不注册；测试覆盖 | CLI 交互模式仍有该工具；不在本设计承诺内 |
| Probe 同步阻塞 AppServer | S1 | 异步 start/result + 一次性 client；并发 approve 测试 | 需要新的异步任务/通知模型 |
| 临时 manager close 关闭全局 Reactor | S1 | 一次性 `McpClientService`；修复 close 全局副作用 | 其他 close 路径需审计 |
| 编辑 MCP 改变 workspace 状态 | S1 | 配置在 workspace 外；AC7 指纹不变 | 无（设计保证） |
| 一个坏配置禁用全部 MCP | S1 | 逐 server 隔离 + 状态 | 旧 engine 仍有该行为；Desktop 内置新 engine |
| Secret 进入 process.env 被 Bash/Skill 读取 | S1 | 内存 map + `mcp/secrets`；不污染 process.env | 需要延迟 warmup；同用户进程内存仍有理论风险 |
| 跨 workspace 串配置 | S1 | 每 workspace 独立 store/secret/engine；AC6 | 用户手动复制除外 |
| Restricted workspace 忘记 trust 导致 MCP 不加载 | S2 | blocked banner + Trust 按钮 | 用户可能忽略；文案要明确 |
| Secret 被同 workspace 其他 server 读取 | S2 | 只下发目标 server 的 env/headers | 同 server 显式列出的其他变量仍可读 |
| 恶意 MCP 读文件/外发 | S2 | trust + 确认 + 审批；文档不夸大 | P0 无法阻止；P2 沙箱 |
| 用户级 store 被外部篡改 | S2 | 保存确认；启动时 hash/警告 | 同用户恶意软件无法防 |
| Probe 执行命令带来副作用 | S2 | 只 probe 已保存；原生确认；超时 | 仍会执行一次命令 |
| 超长 MCP 工具名 | S3 | >64 直接拒绝注册；server 标 degraded | 旧非 MCP 工具仍可能被截断 |
| 日志增长/同名 workspace 共享日志 | S3 | 尾部读取、文档提示 | P0 无轮转 |
| 旧 engine 不支持 MCP 管理 | S3 | capability 检测 + UI 提示 | 用户需更新 |
| CLI 与 Desktop 同一 server 配两次 | S3 | 导入/导出；文档说明 | 用户可能困惑；P1 模板/复制 |

## 13. Review 记录与修改记录

### 13.1 AI Review

评审方式：本机 `agy` CLI，print / 只读模式，模型 `gemini-4-neon`（评审前 `/usage`：Gemini 周额度 97%、5 小时 86%，无需换池）。评审只读文档与源码，未修改文件。AI 意见不构成用户批准。

| 轮次 | 结论摘要 | 主要 S1 / S2 | 处理 |
|---|---|---|---|
| 第一轮（v0.1） | 暂不可进入实现评审 | `add_mcp_server` 绕过；probe 阻塞 AppServer；workspace trust 自动信任 TOCTOU；工具冲突修复不完整；secret 进 process.env；旧多层/`--config`/旧 CLI 兼容；probe 临时 manager 全局副作用；`engine:call` 越权/日志明文/Windows 注入。 | 修订为 v0.2（共享配置方案）。 |
| 第二轮（v0.2） | 仍暂不可进入实现评审 | 延迟 warmup/`mcp/secrets` 时序；secret 跨 scope 覆盖；Windows 校验后门；旧多层 loader 与 `CliAppHelper` 顺序；trust 重启链；>64 策略；`engine:call` 收紧不足。 | 修订为 v0.2 后续。 |
| 第三轮（v0.2） | 无 S1，条件性可进入实现评审 | `--deferred-mcp-warmup` 会让旧 engine 退出；受限 workspace scheduler 守卫；probe cancel 同步 close；secret 文案/备份 key；trust quiesce 顺序。 | 修订为 v0.3。 |
| 第四轮（v0.3） | 暂不可直接进入实现评审 | 首 turn warmup 等待若回分发线程会阻塞；`mcp/secrets` 缺 capability 守卫；quiesce 异常未 `resumeIntake`；>64/P1 残留。 | 修订为 v0.3 后续。 |
| **用户补充要求（2026-11-26）** | **架构方向调整** | 用户明确：MCP 不能影响 CLI/Desktop 状态；不同 workspace 不同配置。前几版的“共享用户级 `MCP.json` / 四层合并 / `mcp-state.json` / workspace `MCP.json` 写入”全部不再适用。 | **重写为 v0.4：Desktop 自有 per-workspace store；CLI 文件只导入；engine Desktop-only 注入。** |
| 第五轮（v0.4） | 无 S1；4 项 S2 | ① `CORE_AI_DESKTOP_MCP` 被 Bash/Hook 子进程继承污染 CLI；② MCP 失败/跳过导致 scheduler 不启动；③ `tools/list`/helper 构造在分发线程同步阻塞 MCP 连接；④ CLI 不展开 `${env:}` 的事实错误；⑤ workspace key 不统一/离线自锁；⑥ CLI `MCP.json` 影响 Desktop trust；⑦ restricted 保存/probe 矛盾、busy probe 旧配置、事务、setTrust quiesce；⑧ `engine:call` 白名单漏项、Windows command 本体。 | 修订为 v0.5：改用 `--desktop-mcp` 命令行选项 + 版本门控/无参回退；`mcp/finalize` 终态 + scheduler 幂等；Desktop 非阻塞 tool snapshot + 专用 warmup executor；明确 CLI 不展开 `${env:}`；`trustState.workspaceKey` + `#desktop-mcp` trust key + `index.json` 离线读；U17 默认 B（Desktop 指纹排除 CLI MCP 文件）；restricted 允许保存禁 probe；`mcpTest` pending 拒绝；`mcpSave` 单事务；精确 `engine:call` 白名单；Windows command 本体校验。 |
| 第六轮（v0.5） | 无 S1；2 项 S2 + 3 项 S3 | S2：`mcp/secrets` 可选与 warmup 触发脱节、10s 兜底与 RPC 总窗竞态；`#desktop-mcp` 导致存量信任一次性失信。S3：ADR-2 残留“环境变量”措辞/无参重试 stderr 匹配；`memory/maintain` 白名单示例；并发/事务/index/文案细节。 | 修订为 v0.6：`mcp/secrets` 总是调用（可空），`mcp/finalize` 在未 warmup 时用空 map 触发，兜底改 30s；存量 `<canonical>` 记录按旧完整指纹一次性迁移；修正 ADR-2 措辞、stderr 缓冲匹配、`memory/maintain` 示例、`index.json` 初始化 upsert、secret 旧密文快照回滚、`mcpTest` 拒绝 reloadInFlight。 |
| **第七轮（v0.6，2026-11-27）** | **不可进入实现评审：4 项 S1 + 15 项 S2 + 6 项 S3（共 25 条）** | S1：① 存量信任迁移写入方/指纹归属不清，engine 写盘 + Revoke delete 造成僵尸信任；② `url`/`endpoint` 展开 `${env:}` 会经异常 message → `CliLogger` → `engine:log` 泄露；③ `applyProviderReload` 布尔集合在快速保存/`quiesce` 超时下丢变更、`mcpTest` 永久 pending；④ `engines.set` 早于 `ready`，MCP 异常被吞后可能返回死 client。S2/S3：heartbeat 门控、tool snapshot 刷新、`node` 被 `cmd.exe` 包装、helper/derive 名称、journal/generation、`index.json` 并发、ready 失败分类、finalize 晚到 secret、跨午夜日志、`basic_text`、U5 server 回归等。 | **修订为 v0.9**：§4.4.1 唯一写者 + schema v2 墓碑；§4.6 只允许 env/headers 展开 + 固定错误；§6.3 revision 串行循环；§9.4 ready 屏障区分死进程；§5.4 journal + generation；§7.10 `node` 直启；§11.9 T1–T6；§12.2 U16 改 B、新增 U18–U21。 |

**评审执行信息（第七轮）**：本机 `agy` CLI，print / 只读模式，模型 `gemini-4-neon`；评审耗时 **13m53s**，输出未被截断；评审前 `/usage` 显示 Gemini 池额度充足，未换池。评审只读文档与源码，未修改任何文件。**AI 评审意见不构成用户批准**；本文不把“已按评审修订”写成“用户已批准”。

**当前结论**：v0.9 已按第七轮 4 项 S1 与 S2/S3 逐条修订，四组 S1 均给出可实现设计（信任唯一写者 + 墓碑、secret 展开边界 + 错误固定文案、per-workspace revision 串行循环、ready 屏障区分死进程）。但 v0.9 **尚未实现、也尚未做第八轮独立复核**，不能声称“无 S1”；是否进入实现评审、以及 §12.2 的 U1–U21 由用户拍板。

### 13.2 待 Review 决策

- U1–U21（§12.2）。
- 第七轮新增/变更，需用户优先拍板：
  - **U16**：Linux `basic_text` 改为推荐 B（默认拒绝保存 secret）。
  - **U17**：Desktop trust 指纹排除 CLI `MCP.json`（推荐 B）。
  - **U18**：`${env:NAME}` 只允许在 `env`/`headers` 展开（推荐 A），代价是 URL/args 带 token 的 server 需改造。
  - **U19**：`workspace-trust.json` 升 schemaVersion 2 + revoked 墓碑（推荐 A）。
  - **U20**：已发布版本 delete 造成的“一次性回迁窗口”是否接受（推荐 A 文档化；B 会让所有 legacy workspace 重新 Trust）。
  - **U21**：Windows 原生 `node` 移出 `cmd.exe /c` 包装（推荐 A；B 保持现状但会误杀含特殊字符参数的合法 server）。
- 原有优先项：U1（自有 per-workspace store）、U2（CLI 文件只导入）、U3（restricted 阻止）、U4（只重启当前 workspace）、U5（工具冲突全局修复 + `core-ai-server` 回归）、U7（secret 内存 map）、U13（禁用 `add_mcp_server`）、U15（两端各配一次是否接受）。

### 13.3 修改记录

| 日期 | 版本 | 修改 |
|---|---|---|
| 2026-11-26 | v0.1 | 初稿：现状核查、配置/状态/secret 模型、生命周期、安全、UX、IPC、测试、分期 |
| 2026-11-26 | v0.2 | 按前几轮评审修订：禁用 `add_mcp_server`；异步 probe；P0 手动 Review & Trust；两阶段注册；secret 内存 map；loader/`--config` 契约；一次性 `McpClientService`；`engine:call` 白名单；日志脱敏；Windows 硬拒绝；realpath |
| 2026-11-26 | v0.3 | 第四轮修订：首 turn warmup 下沉到会话 driver 线程；`mcp/secrets` 仅 capability 存在时调用；trust quiesce 失败/异常 `resumeIntake`；清理 >64 与 P1/P2 残留 |
| 2026-11-26 | v0.5 | 第五轮修订：`--desktop-mcp` 命令行选项 + 版本门控/无参回退；`mcp/finalize` 终态 + scheduler 幂等；Desktop 非阻塞 tool snapshot + 专用 warmup executor；明确 CLI 不展开 `${env:}`；`trustState.workspaceKey` + `#desktop-mcp` trust key + `index.json`；U17 默认 B；restricted 允许保存禁 probe；`mcpTest` pending 拒绝；`mcpSave` 单事务；精确 `engine:call` 白名单；Windows command 本体校验 |
| 2026-11-26 | v0.6 | 第六轮修订：`mcp/secrets` 总是调用（可空）；`mcp/finalize` 在未 warmup 时用空 map 触发；Engine 兜底改 30s；存量 `<canonical>` trust 记录按旧完整指纹一次性迁移；修正 ADR-2 环境变量措辞、无参重试 stderr 缓冲匹配、`memory/maintain` 白名单示例、`index.json` initialize upsert、secret 旧密文快照回滚、`mcpTest` 拒绝 reloadInFlight |
| 2026-11-26 | v0.4 | **按用户补充要求重写**：Desktop 自有、按 workspace 隔离的 MCP store；不新增共享 `~/.core-ai/MCP.json`、不写 workspace `MCP.json`、不写 `mcp-state.json`；CLI 文件只作导入来源；engine 新增 `app-server --desktop-mcp` 分支与 `mcp/config`/`mcp/secrets` 注入；编辑 MCP 不改 trust 指纹、只重启当前 workspace；无用户级/全局作用域；新增隔离保证与 AC2/AC5/AC6/AC7/AC13 |
| 2026-11-27 | v0.7 | 按用户「行吧 开始实现」进入实现；新增 §14 实现记录（已交付范围、实现期决策、验证证据、剩余缺口） |
| 2026-11-27 | v0.8 | 发布：Engine `v2.0.94` + Desktop `v0.1.88`；§14 记录发布范围/验证/残留缺口。发布实现与 v0.6 设计存在已知差异（§14.6） |
| 2026-11-27 | v0.9 | 第七轮评审（agy/gemini-4-neon，13m53s）修订：§4.4.1 信任唯一写者 + schema v2 墓碑；§4.6/§7.4 secret 只 env/headers 展开 + 错误固定文案；§6.3/§9.7 revision 串行循环；§9.4 ready 屏障死进程判定；§5.4 journal + generation；§7.10 `node` 直启；§5.1 index 串行队列；§7.6 helper/derive/server 回归；§11 增加单测与 §11.9 T1–T6；§12.2 U16 改 B + U18–U21 |

### 13.4 v0.6 → v0.7 变更台账（实际版本为 v0.9）

> **版本说明（必须如实记录）**：用户要求的台账名是“v0.6 → v0.7”，但历史实际是：v0.7 直接进入实现（§14），v0.8 已发布 Engine `v2.0.94` + Desktop `v0.1.88`；第七轮评审针对的是 v0.6 设计，本轮文档修订号因此落到 **v0.9**。下表覆盖 v0.6→v0.9 的评审处置，不改写 v0.7/v0.8 的实现与发布事实。
>
> 评审原文没有编号；`R-01…R-31` 是本台账为逐条追踪而加的编号，按评审文件的章节顺序（§0→§12）与 B/C 节合并去重后编排。评审正文共 25 条分级意见（4 S1 + 15 S2 + 6 S3），另有 B 节 5 个待拍板决策与 C 节 3 个实现易错点；同一主题只保留一行，避免重复计数。

| 编号 | 评审意见（摘要） | 处置 | 落地位置 / 理由 |
|---|---|---|---|
| R-01 | §0.5 D8 未覆盖 `core-ai-server` 共享 `ToolRegistry` 的影响 | 采纳 | §0.5 D8 补 server 影响；§7.6/U5 要求 `ToolRegistryServerRegressionTest`（§11.2）。 |
| R-02 | §1.6 承诺 `settings.json` 不变，但测试矩阵无断言 | 采纳 | §11.9 T1 记录并断言 `settings.json` hash/mtime 不变；§11.7 AC2 同步。 |
| R-03 | 文档把“CLI trust”说成交互式 CLI 也参与，事实只有 `app-server` 用 `WorkspaceTrust` | 采纳 | §2.1/§3.4/§4.4 改为“非 `--desktop-mcp` 的 `app-server` trust”；明确交互式 CLI 不读写 `workspace-trust.json`。 |
| R-04 | `warmup()` 任一 server 首连失败会让心跳永不启动；`createClient()` 缺 `isAuthError` | 采纳 | §2.2 记录既有 bug；§6.4、§11.2 要求 `heartbeatTask != null` 门控与两条创建路径认证判定；列为 P0 前置。 |
| R-05 | `AuthStore.ts` 未显式 0600，文档误称 0600 | 采纳 | §2.1 更正为“provider 密钥 0600；auth 密钥明文且未显式 0600”，不夸大现状。 |
| R-06 | `--desktop-mcp` 只加一条 spawn 分支/在 spawn 阶段回退会漏 dev 或并发 | 采纳 | §3.3 要求两条 spawn 分支都透传；无参重试在 `create()` 内、按 `enginePath` 缓存、并发共享 `creating`；§9.4 表同步。 |
| R-07 | 存量信任迁移 + Revoke delete = 僵尸信任，用户永远无法撤销 | 采纳 | §4.4.1 引入 `schemaVersion: 2` + `{state:"revoked"}` 墓碑，绝不 delete；§11.9 T2 验证重启仍 restricted。 |
| R-08 | 未指定迁移记录写者/指纹归属；Java 写会与 Desktop 竞争，写旧指纹会立即失效 | 采纳 | §4.4.1：Java `WorkspaceTrust` 严格只读，返回 `migratedFromLegacy` + `migration`；Desktop `WorkspaceTrustStore` 唯一写者，写 **desktop 指纹**；`applyMigration()` 幂等。 |
| R-09 | 保留 env 名只覆盖 secret 名且遗漏 `COMSPEC`/`LD_PRELOAD` 等 | 采纳 | §4.6/§5.6：保留名校验覆盖所有 `definition.env` key 与非 secret 值，补齐动态链接/解释器变量；`MCP_ENV_NAME_RESERVED`。 |
| R-10 | 两次 rename 之间崩溃会留下“新密钥 + 旧 URL” | 采纳 | §5.4 改两阶段 journal + `generation`；journal 只含密文，启动四分支对账；§11.9 T4 含崩溃注入。 |
| R-11 | `expectedHash` 只校验 config；`index.json` 并发写无队列 | 采纳 | §5.4 同时校验 config/secret 两份 hash，且必须在原生确认后、写队列锁内复核；§5.1 `index.json` 独立串行队列 + temp/fsync/rename + 损坏重建。 |
| R-12 | 复用 `applyProviderReload` 布尔集合会丢第二次保存；`pendingReload` 会永久卡死 | 采纳 | §6.3 删除布尔/pending 集合，改 per-workspace `desiredRevision/appliedRevision` 串行循环 + 有界退避 + `MCP_RELOAD_STUCK`；§9.7 同步。 |
| R-13 | 兜底 finalize 用空 secret map 会锁死晚到的首次 `mcp/secrets` | 采纳 | §6.1 #9：`secretsDeliveredByDesktop` 独立标志；兜底 finalize 不算 Desktop 送达，首次非空 secrets 仍接受并重试受影响 server；§9.3 状态字段同步。 |
| R-14 | 未先查 `runningSessions` 就 `quiesce`；workspace key 未归一；漏传 `approvalPolicy`；MCP reload 与 setTrust 无互斥 | 采纳 | §6.3 先查 running sessions 再 quiesce，`ensureRunning(workspace, approvalPolicy ?? 'ask')`，引入 per-workspace `lifecycleLock`；§5.1 要求 `EngineSupervisor` 内部统一 key 归一。 |
| R-15 | `doPing()`/`reconnectNow()` 不刷新 `listTools`，重连后永久 0 tools | 采纳 | §6.6：成功 `createClient()`/`reconnectNow()`/`tools/list_changed` 必须后台 `listTools()` 原子替换 snapshot；不能只靠 ping。 |
| R-16 | 首 turn 等待 `mcpConfigured` 不响应 cancel，会卡 10s | 采纳 | §6.1 #11：等待必须接受 `turnToken`/中断；Desktop-only 钩子 `awaitMcpConfigured(timeout, cancellationToken)`。 |
| R-17 | `url`/`endpoint` 展开 `${env:}` 会经异常 message → 日志 → `engine:log` 泄露 | 采纳（推荐项 A） | §4.6/§7.4/§10.2：P0 只允许 `env`/`headers` 展开；URL/args/command 出现占位符即 `MCP_SECRET_UNSUPPORTED_LOCATION`；`mcp/*` 固定错误、全局值脱敏兜底。U18 待用户拍板。 |
| R-18 | helper `reserved` 含 MCP 名称；`derive()` 绕过两阶段注册 | 采纳 | §7.6：reserved 只收集非 MCP provider；`>64` 与跨 server 排序下沉到 `McpToolProvider.provide()`；`derive()` 复用统一过滤；§11.2 两个测试。 |
| R-19 | Windows 把原生 `node` 包进 `cmd.exe /c`，合法参数被误杀 | 采纳（设计建议 A） | §7.10 将 `node` 移出 shell 包装，元字符硬拒绝只对 `.cmd`/`.bat`/npm 系 shim；§5.6 校验同步。U21 待用户拍板（A/B）。 |
| R-20 | `MCP_ARG_UNSAFE` 若回显字符/下标/值会泄露密钥特征 | 采纳 | §5.6/§7.10 固定泛化文案，不含字符、下标、值。 |
| R-21 | `Save and test` 在 save 后立即 test 必现 `MCP_RELOAD_PENDING` | 采纳 | §8.3/§8.4/§9.7：`mcpSave` 返回目标 `revision`，`Save and test` 等 `engine:reloaded {revision}` 后再 probe；超时返回 pending + state。 |
| R-22 | `engines.set` 早于 `ready`；吞掉 MCP 异常会让死 client 通过 ready | 采纳 | §9.4/§9.7：先 `await ready` 再 `engines.set`；MCP 阶段 catch 检查 `client.isRunning`，进程死则 reject + 清理 `engines`/`creating`，活进程业务失败才降级。 |
| R-23 | `engine:call` 的 workspace 白名单只看 8 个 settings，schedule-only workspace 被误拒 | 采纳（并纠正事实） | §9.1/§9.5：现有 guard 已存在，不重复添加；白名单扩为默认 ∪ settings ∪ schedules ∪ live engines；8 个上限只约束设置页。 |
| R-24 | 跨午夜后 `mcpLogs` 按当天日期读会漏日志 | 采纳 | §10.2：`mcp/status`/`initialize` 返回 engine 实际打开的 `logFileName`，缺失才回退最新 mtime。 |
| R-25 | CLI 的 ANSI 终端进度监听污染 `engine:log`/`lastStderrLine` | 采纳 | §10.2：Desktop 模式（或所有 `app-server`）不注册该监听，改结构化日志。 |
| R-26 | 测试矩阵缺 6 条直接证明 R2/R3/R4 的用例 | 采纳 | §11.9 T1–T6，逐条给前置/操作/断言；作为 P0 放行门槛。 |
| R-27 | U16 推荐 A（`basic_text` 允许保存）与“不存可逆混淆”自相矛盾 | 采纳 | §12.2 U16 改为推荐 B（默认拒绝，显式风险豁免才落盘）；§5.3 同步。最终仍由用户拍板。 |
| R-28 | U5 工具冲突修复是否全局应用，需考虑 `core-ai-server` 回归 | 部分采纳 | 设计保留“全局安全修复”建议并补 server 回归测试，但**不替用户拍板**；U5 仍在 §12.2 待定。 |
| R-29 | U17 Desktop trust 指纹排除 `MCP.json` 的迁移/撤销模型 | 部分采纳 | 设计采用“Desktop 单一写者 + 墓碑”作为 U17 B 的实现前提，但 U17 本身仍待用户拍板；不把建议写成已批准。 |
| R-30 | 新增决策：URL/args 是否允许 `${env:}` | 部分采纳 | 设计按推荐 A 落地，但列为 U18 待用户拍板；B 需要先落地全链路值脱敏器并单独评审。 |
| R-31 | 新增决策：Windows `node` 包装与元字符策略 | 部分采纳 | 设计按推荐 A 落地，列为 U21 待用户拍板；B 保留现状但误杀面大。 |

**台账结论**：4 项 S1（R-07/R-08、R-17、R-12、R-22）均已给出可实现设计；S2/S3 逐条落地或转为待拍板项。没有任何一项被标为“已验证实现”——v0.9 是设计修订，代码仍是已发布的 v0.8 行为（§14.6）。

## 14. 实现记录（2026-11-27，开发环境）

### 14.1 已交付范围

| 层 | 文件 | 内容 |
|---|---|---|
| core | `mcp/client/McpSecretExpander.java` | `${env:NAME}` 解析、缺失 secret 判定、CR/LF 拒绝 |
| core | `mcp/client/McpCommandSafety.java` | Windows `cmd.exe` 元字符、全平台 `\0`/CR/LF、secret 展开后复检 |
| core | `mcp/client/McpServerConfig.java` | secret 展开入口、日志脱敏、`copyForProbe()` |
| core | `mcp/client/McpClientManager.java` | snapshot 模式（非阻塞 tool snapshot）、`desktop()`、`warmupAsync()`、冲突与非法工具名汇总、**按 server 隔离非法定义** |
| core | `tool/mcp/McpToolCalls.java`、`tool/mcp/McpToolProvider.java` | 基于 snapshot 注册；跨 server 同名按 server 名确定性取胜；非法工具名跳过并上报 |
| core | `tool/registry/ToolRegistry.java` | 两阶段注册：非 MCP 优先，MCP 不得覆盖同名非 MCP 工具 |
| core | `bootstrap/AgentBootstrap.java` | `initialize(boolean deferMcp)` + `configureDeferredMcpClient` |
| cli | `workspace/WorkspaceTrust.java` | CLI/`DESKTOP_MCP` 两种模式；`<canonical>#desktop-mcp` key；旧记录按旧指纹一次性迁移；`workspaceKey()` |
| cli | `appserver/EngineBootstrap.java` | `desktopMcp` 标记、Desktop 模式跳过 workspace `MCP.json`、从 bootstrap 结果剥离 `mcp.servers.json` |
| cli | `appserver/McpApi.java` | `mcp/config`、`mcp/secrets`、`mcp/finalize`、`mcp/status`、`mcp/probe/start|cancel|result`；异步 finalize watchdog（quiet 10s / boot 30s）；一次性 probe service + 90s 超时；只对已保存且启用的 server 探活；`status.rejected` 上报被拒 server |
| cli | `appserver/AppServerEngine.java`、`AppServerCommand.java`、`EngineScheduler.java`、`CliAppHelper.java`、`agent/CliAgent.java` | `--desktop-mcp` 选项、`mcp_management_v1` capability、`mcpApi`、幂等 `start()`、Desktop 模式不注册 `add_mcp_server` |
| cli | `CliWorkspaceConfig.java` | workspace 级配置合并从 `CliAppHelper` 抽出（`includeWorkspaceMcp=false` 时不读 `MCP.json`）；`CliAppHelper` 保持薄委托，控制在 450 行内 |
| desktop | `main/mcp/mcpStore.ts` | 按 workspace 的加密 store（`userData/mcp/workspaces|secrets/<sha256>.json` + `index.json`）、原子写、事务回滚快照、`safeStorage` |
| desktop | `main/mcp/mcpService.ts` | list/save/setEnabled/remove/status/test/import；quiesce + 仅重启当前 workspace（5s × 24 重试）；engine ready 后 `syncWorkspace` |
| desktop | `main/mcp/mcpImport.ts` | 一次性导入预览（全局 `agent.properties`、workspace `agent.properties`、workspace `MCP.json`），copy/skip/rename 三种冲突策略 |
| desktop | `main/main.ts` | MCP 服务装配；`isInternalRpc`；`engine:call`/`engine:capabilities`/`engine:restart`/`workspace:*`/`mcp:*` 的 sender + workspace + 方法白名单校验；`mcp:importPreview`/`mcp:import` |
| desktop | `main/engine/EngineSupervisor.ts` | `desktopMcp` 异步探测后决定是否附加 `--desktop-mcp`；`onReady` 回调 |
| desktop | `preload/preload.ts`、`shared/workspaceTrust.ts` | `mcpList/mcpSave/mcpSetEnabled/mcpRemove/mcpStatus/mcpTest/mcpImportPreview/mcpImport`；`workspaceKey` |
| desktop | `renderer/app.ts` | Settings → 「MCP servers for `<workspace>`」（Skill SDK 之后、Permission rules 之前）：列表、表单、启停、删除、Test connection、复制 JSON、导入预览；`rejected` 与被拒工具展示 |

### 14.2 实现期决策（在 v0.6 默认建议上落地）

- **U5 取全局**：MCP 不得覆盖非 MCP 工具、`>64` 工具名拒绝，对 CLI 与 Desktop 同时生效（安全修复，非配置改动）。CLI 侧因此不再可能出现 MCP 覆盖 `read_file` 等预允许工具。
- **按 server 隔离修正原设计**：原设计「一个非法 server 导致整份配置不可用」。实现改为逐 server 校验，非法项进入 `status.rejected`，其余 server 正常连接；probe 被拒 server 返回其拒绝原因。这是对 §4.2 的偏离，理由与 CLI 旧行为缺陷一致（避免单点错误扩大）。
- **engine 能力探测取代版本门控（v0.8 已发布实现；v0.9 改为 §3.3）**：`EngineSupervisor` 通过一次无参 `initialize` 探测 `mcp_management_v1`，而非硬编码版本号；旧 engine 直接隐藏 MCP 设置区。该无参探测会短暂走 CLI MCP 路径，v0.9 已改为 `--help` 预检 + 带参启动 + capability 权威（§14.6 D13）。
- **导入是一次性拷贝**：导入仅读取 CLI 文件，桌面端不写回；导入后 CLI 文件字节不变（E2E 断言）。冲突策略 copy/skip/rename 由 UI 选择。
- **P0 不做 per-server 工具包含/排除**：`includeTools`/`excludeTools` 已从 store schema 移除，避免出现「配置了但 engine 不执行」的假能力；per-session allowlist 仍为 P1。
- **导出为复制 JSON**：不写文件、不提供下载路径，避免与 CLI 文件混淆。

### 14.3 验证证据（开发环境）

| 项 | 结果 |
|---|---|
| `:core-ai:compileJava` / `:core-ai:jar` | BUILD SUCCESSFUL |
| `:core-ai-cli:compileJava` / `:core-ai-cli:installDist` | BUILD SUCCESSFUL |
| 核心测试（MCP transport/config） | BUILD SUCCESSFUL，含默认 endpoint 去重、header 大小写覆盖、自定义 endpoint 列工具 |
| Engine E2E（`tmp/mcp-e2e/driver.js`，`--desktop-mcp`） | PASS：`mcp_management_v1` 存在；`add_mcp_server` 不注册；trust key `<ws>#desktop-mcp`；`status.rejected.broken` 隔离生效；`fake` CONNECTED 且 `echo` 出现于 `tools/list`；probe ok |
| Engine E2E（`tmp/mcp-e2e/driver-cli.js`，无 `--desktop-mcp`） | PASS：文件型 MCP（全局 `agent.properties`）仍加载 `echo_plain`；`add_mcp_server` 仍注册；无 `mcp_management_v1` |
| Desktop E2E（`tmp/mcp-desktop-e2e/main.js`，Electron 主进程） | PASS：capability 探测、保存、状态 CONNECTED、probe、禁用/启用/删除、跨 workspace 隔离、导入 copy/skip/rename 且 CLI 文件不变 |
| `core-ai-desktop` `tsc --noEmit` / `npm test` | 通过；326 项测试 325 通过、1 跳过 |
| `WorkspaceTrustTest`（新增 3 项） | 通过：Desktop 模式忽略 CLI MCP 文件但 CLI 模式仍受其约束；旧 CLI 记录按旧指纹一次性迁移到 `#desktop-mcp`；迁移后再次评估不再报迁移原因 |
| `:core-ai-cli:releaseCheck` | BUILD SUCCESSFUL（checkstyle main/test、pmd main/test、spotbugs main/test、test） |

### 14.4 剩余缺口与已知偏离（发布前）

- P0 未实现：MCP 日志尾部查看（`mcp/status` 暂无日志片段）；粘贴 JSON 导入的 UI 入口（`parsePastedConfig` 已在 `mcpImport.ts` 实现，但设置页只接入了 CLI 文件导入）；真实 UI 手测与打包（含 Desktop 内置 engine 的版本/能力对齐）。
- 已知偏离：**literal secret 不入加密库**。用户在 env/headers 里直接写明文（或从 CLI 配置导入明文）时，该值保存在 workspace 配置文件里（明文）；只有 Secrets 字段的值经 `safeStorage` 加密。表单已加提示，但未做自动抽取/强制拦截。理由：env 里大量非敏感量（`NODE_ENV`、`LOG_LEVEL`）自动搬进加密库会造成语义噪音，且 engine 展开后结果等价；后续若要「只允许占位符」需先定敏感判定规则。
- 已知偏离：§4.6 的「拒绝保留 env 名（PATH/HOME/…）」未实现。实际暴露面与 env 字段本身等价（用户可直接写 `PATH=...`），故不构成新增风险；若要做，应在 engine 的 secret 校验里统一拒绝。
- P1：per-session allowlist、workspace 级状态点、模板/复制。
- 待验证：Linux `safeStorage` 弱 keyring 行为、旧 engine 提示文案、`mcp/probe/cancel` 的真实取消路径、Desktop 端打包后 `--desktop-mcp` 在 `.bat`/lib 目录启动路径下的表现。

### 14.5 发布记录（2026-11-27）

| 组件 | 版本 | 发布 | 说明 |
|---|---|---|---|
| Engine（CLI） | `v2.0.94` | Release CLI run 45966031588（15m7s），三平台构建 + release job 全绿 | darwin/linux/windows 二进制与 zip 共 6 个资产 |
| Desktop | `v0.1.88` | Release Desktop run 45968473082（3m11s），plan/build(mac,win)/release 全绿 | `coreAi.pinnedEngine=2.0.94`；资产 `win-x64.exe`、`mac-arm64.dmg/zip`、`latest*.yml` |

发版前为通过质量门做的清理（行为不变，纯结构/可见性调整）：

- `CliWorkspaceConfig`（新）承接 CLI 的 workspace 配置合并，`CliAppHelper` 降到 441 行；`includeWorkspaceMcp=false` 时跳过 `MCP.json`。
- `HttpEndpointCompatibility`（新）承接 Meta Ads endpoint 默认值，`McpServerConfig` 降到 420 行。
- `WorkspaceTrust`：`Mode` 枚举移到底部、`moveIntoPlace` 提取、`DESKTOP_SKIPPED_FILES` 改 `Set`、父目录空安全；`WorkspaceTrustTest` 11 处调用改新签名并补 3 项（Desktop 忽略 CLI MCP 文件、旧记录一次性迁移、迁移后不再报原因）。
- `McpApi`/`EngineBootstrap`/`McpCommandSafety`/`McpSecretExpander`/`ToolRegistry`/`AgentBootstrap` 的 checkstyle/PMD 违规逐条修正（`finalizeConfig()` 去参、catch 分支合并、try-with-resources、`InnerTypeLast` 等）。
- `ShellCommandTool` → `ShellToolSupport`（准入/超时/通知 XML），`ToolCallAsyncTaskManager` → `AsyncTaskData`，`BackgroundTaskManager` → `TaskRunResult`/`SharedTaskState`/`TerminalTask`，三个 450+ 行文件回到限值内；`AsyncTaskData` 必须 `public` 且字段 `public`——否则 JSON mapper 的生成类无法访问，任务登记会静默读不回来（`ToolCallAsyncTaskManagerTest` 直接暴露）。
- `McpClientManager`（564 行）保留 `FileLengthCheck` 豁免：它同时承载连接生命周期与 Desktop 快照面，拆分另立任务；豁免在 `buildSrc/src/main/check/checkstyle-suppressions.xml` 注明。

CI 证据：`Core AI Check` run 45967881638 success（3m7s）；本地 `:core-ai:ciCheck`、`:core-ai-cli:releaseCheck`、`core-ai-desktop` `npm run check`/`npm test`（326 项，325 通过、1 跳过）均通过。

### 14.6 已发布实现与 v0.9 设计的差异（P0 前置）

v0.8（Engine `v2.0.94` + Desktop `v0.1.88`）已发布，但第七轮评审针对 v0.6 设计；把 v0.9 与**当前源码**对照后，以下差异必须在下一版实现，不能当成“文档已改”。本表是发布后审计，不修改已发布版本。

| # | 已发布实现（事实） | v0.9 要求 | 级别 |
|---|---|---|---|
| D1 | `WorkspaceTrust.migrateLegacyRecord()` 在 engine 进程内 `writeRecord(desktopKey, desktopFingerprint)`（`WorkspaceTrust.java:101-109`）；`WorkspaceTrustStore.revoke()` 是 `delete`（`workspaceTrust.ts:58-62`），`load()` 丢弃无 `fingerprint` 的记录（`:71-77`） | Java 只读评估，返回 `migratedFromLegacy` + `migration`；Desktop `WorkspaceTrustStore` 唯一写者；Revoke 写 `{state:"revoked"}` 墓碑、schemaVersion 2 | S1 |
| D2 | `McpSecretExpander.expand()` 展开 `args`/`url`/`endpoint`（`McpSecretExpander.java:24-30`） | 只展开 `env`/`headers`；其余字段出现 `${env:` 即 `MCP_SECRET_UNSUPPORTED_LOCATION` | S1 |
| D3 | `AppServer.handleLine` 对普通异常直接 `send(error(..., e.getMessage(), ...))`（`AppServer.java:92-106`），stderr/`engine:log` 可能带完整 URL/argv | `mcp/*` 固定错误码/文案；不返回/打印 `e.getMessage()`/stack；URL 去 query/userinfo；全局 secret 值脱敏兜底 | S1 |
| D4 | `mcpService.reload()` 用 `pendingReload` + 5s×24 重试；耗尽后删除 pending（`mcpService.ts:193-235`）；`test()` 依据该集合拒绝（`:120-122`） | per-workspace `desiredRevision/appliedRevision` 串行循环；`mcpSave` 返回 revision；`mcpTest` 等 `engine:reloaded`；`MCP_RELOAD_STUCK` 可重试 | S1 |
| D5 | `EngineSupervisor.create()` 在 `initialize` 前 `this.engines.set(workspace, created)`（`EngineSupervisor.ts:100-113`）；MCP 配置由 `onReady` → `mcpService.syncWorkspace()` **在 ready 之后**推送且异常只记日志（`mcpService.ts:155-169`） | `ready` 屏障内完成 `mcp/config`→`mcp/secrets`→`mcp/finalize`；先 `await ready` 再 `engines.set`；进程死 → reject + 清理，进程活才允许降级 | S1 |
| D6 | `McpConnectionMonitor.startHeartbeat()` 以 `scheduler != null` 为门（`McpConnectionMonitor.java:56-60`），而 `scheduleReconnect()` 先创建 scheduler（`:198`）；首次连接失败后心跳/周期重连可能永不启动 | 以 `heartbeatTask != null` 为门；`createClient()` 失败也走认证错误判定；心跳/重连在同一锁内 | S2 |
| D7 | `McpClientManager.createClient()` 失败只 `scheduleReconnectSafely()`（`McpClientManager.java:477-495`），不检查 401/403；`reconnectNow()` 才检查（`:360-363`） | 两条创建路径统一 `isAuthError()`；认证错误标记永久失败，避免重连风暴 | S2 |
| D8 | `McpTransportFactory.isWindowsScriptCommand()` 包含 `node`（`McpTransportFactory.java:78-83`），`node` 被 `cmd.exe /c` 包装 | `node` 直启；只对 `.cmd`/`.bat`/npm 系 shim 做元字符拒绝 | S2 |
| D9 | `mcpStore` 用 `copyForRollback` + 失败 restore；config/secret 两次 rename 之间崩溃仍可能半配置 | journal（仅密文）+ generation；启动四分支对账；`index.json` 独立串行队列 + 损坏重建 | S2 |
| D10 | `mcpService.list()` 的 `pendingReload` 依据内存集合；`settings.workspaces` 上限 8，`isKnownWorkspace()` 只查默认 + 列表 | revision 状态可见；`engine:call` 白名单加入 `schedules.json` 与 live engines；8 个上限只约束设置页 | S2 |
| D11 | `mcpLogs` 按当天日期拼路径；engine 跨午夜仍写启动日文件 | engine 返回实际打开的 `logFileName`；缺失才用最新 mtime | S3 |
| D12 | Linux `basic_text` 可保存 secret（当前实现只警告） | U16 推荐 B：默认拒绝，显式风险豁免才落盘 | S3（待 U16） |
| D13 | `EngineSupervisor.desktopMcp` 先启动一个无参 engine 探 `mcp_management_v1`，再决定是否附加 `--desktop-mcp`；探测期间走旧 CLI 配置路径 | v0.9 要求**带参启动**，`--help` 预检 + `mcp_management_v1` 权威；仅 unknown option 才无参重试一次；探测/重试都在 `create()` 内 | S2（R2/R4） |

**发布影响说明**：

- D1 的“僵尸信任”在已发布版本存在：Revoke 是 delete，下一次 Desktop 启动若 legacy `<canonical>` 记录仍匹配，会再次迁移为 trusted。v0.9 的墓碑只能保证**升级后再次 Revoke** 持久生效；无法追溯已删除的记录（U20）。
- D2 是相对已发布版本的功能收缩：已配置 `args`/`url` 内 `${env:}` 的 Desktop 用户升级后会得到 `MCP_SECRET_UNSUPPORTED_LOCATION`。发布说明必须给出迁移提示（把 secret 移到 `env`/`headers`），不能静默失败。
- D3/D4/D5 是安全/生命周期前置项；未实现前，§11.9 的 T2–T5 不能通过，不得宣称“v0.9 已交付”。
- D13 的无参探测在已发布版本里可能短暂启动一个加载 CLI `MCP.json` 的 engine；虽然随后会切到带参 engine，但这违反 R2 的“Desktop 不自动加载 CLI 配置”精神，且探测进程会执行 CLI MCP。v0.9 改为先 `--help` 再带参，不再用无参 engine 做能力探测。
- 本章不把任何一项标为“已修复”；源码是唯一事实来源，行号随实现漂移。

