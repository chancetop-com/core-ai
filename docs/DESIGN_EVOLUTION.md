# core-ai 架构与特性演进精选账本 (Curated Design Evolution Ledger)

> **文档定位**：本文件是 `core-ai` 现行架构与新功能特性演进的**精选里程碑账本**，仅保留对当前系统有持续指导与溯源价值的核心架构决策与特性落地记录。
> 局部微调修复、纯排版改动及已被替代的早期细节通过 `git log` 与结构化 Commit Message 溯源，不在文档内冗余堆积。

---

## 核心第一性原理与架构基线（当前有效）

1. **清晰的模块分层边界**：`core-ai-api`（最小依赖公共契约）→ `core-ai`（核心框架，保持轻量、避免引入膨胀 GraalVM native-image 的重依赖如 AWT/ImageIO）→ `core-ai-cli` / `core-ai-desktop` / `core-ai-server` / `core-ai-frontend` / `sdk`。
2. **优先复用现成通用通道**：接入外部/本地能力时，先盘点既有通用协议、配置项与能力侧独立服务，只有在列出必须改代码的硬约束后才在 `core-ai` 侧引入新机制。
3. **严格遵守 `core-ng` 框架约束**：Entity/View 严禁 `Object` 与基本类型；`@DBEnumValue` 与 `@Property` 互斥（必须分建镜像枚举）；`ServerModule` 绑定顺序严格先依赖后调用方；Flyway SQL 迁移只增不改。
4. **先调研对齐、再验证落地**：新功能特性开发必须走完 [`AGENTS.md`](../AGENTS.md) 规定的课题前置流程（双查台账 → 外部调研 → 第一性原理推演 → 等深度正交方案对比 → 拍板/实验验证 → 编码），严禁未经对齐直接堆代码或美化差实验结果。
5. **质量门禁 + 真实平台 E2E 闭环**：静态检查（Checkstyle / PMD / SpotBugs / `tsc`）与单元测试是底线；所有特性改动必须跑通真实平台路径的 E2E 验证（客户端本地实测，服务端上 dev 实测，严禁 stub 掉被测平台再自证）。

---

## 演进记录

### EVO-001（2026-12-31）：引入新功能特性开发的课题工作流与变更溯源规范
- **Why / Root Cause**：新功能特性开发若跳过外部调研、第一性原理推演与候选方案权衡直接编码，容易陷入局部补丁、重复造轮子或返工；同时架构决策理由与用户长期纠偏缺乏统一的仓库级台账沉淀。
- **Goal**：参考 `ai-world` 的课题工作流，为 `core-ai` 建立强制生效的新功能特性研发前置流程（双查台账 → 外部调研 → 第一性原理对齐 → 具区分度且同等深度的正交方案对比 → 拍板与诚实实验验证 → 实质反馈落盘）与提交前溯源闭环（质量门禁 + 真实 E2E + `EVO-XXX` 登记 + 结构化 Commit Message），同时不影响现有 VitePress 文档站点构建。
- **Solution & Trade-offs**：
  - 在仓库根目录 [`AGENTS.md`](../AGENTS.md) 新增两节强制规范，使所有 AI Agent 会话默认生效；
  - 新建 [`docs/DESIGN_EVOLUTION.md`](DESIGN_EVOLUTION.md) 与 [`docs/USER_FEEDBACK.md`](USER_FEEDBACK.md) 作为 Git 跟踪的演进与反馈台账，并在 [`docs/.vitepress/config.mts`](.vitepress/config.mts) 通过 `srcExclude` 将两份内部研发台账排除出公开 GitHub Pages 构建，避免外链校验冲突或暴露内部过程记录；
  - 同步在 `.core-ai/knowledge/` 中补齐课题研究工作流与反馈信噪比过滤知识条目并索引至 `MEMORY.md`。
- **Files**：`AGENTS.md`、`docs/DESIGN_EVOLUTION.md`、`docs/USER_FEEDBACK.md`、`docs/.vitepress/config.mts`

### EVO-002（2026-12-31）：方向 A / 课题 1.1 — Prompt Cache 稳定性与工具确定性排序底座
- **Why / Root Cause**：`ToolRegistry` 使用 `ConcurrentHashMap` 且仅按 `priority` 排序，`BuiltinToolProvider` 与 `ToolMaterialization` 使用 `Map.copyOf(...)`（JVM 级随机迭代序），`McpToolProvider` 未按 server/tool 排序，导致多轮/多会话间 `tools[]` 定义顺序非确定性漂移并击穿 Prompt Cache；OpenAI `/responses` 请求未透传 `prompt_cache_key`；`AgentAssembler` 拼接 `PromptInject` 时无静态/动态分区保护；CLI `CliMemoryLifecycle` 漏覆写 `inheritInSubagent()` 导致子代理污染父会话实例状态。
- **Goal**：在不破坏既有 provider 兼容性与调用方相对顺序的前提下，消除工具定义与系统提示词前缀的非确定性抖动，打通 `/responses` 会话级缓存路由，并修复子代理记忆生命周期串台缺陷。
- **Solution & Trade-offs**：
  - `ToolRegistry` 按 `priority -> provider.id` 排序，对非 `SequencedMap` 工具表按工具名稳定排序；`BuiltinToolProvider` 与 `ToolMaterialization` 改用 `Collections.unmodifiableSequencedMap`；`McpToolProvider` 在实连与快照双模式均按 server 名与工具名稳定排序并统一采用“先排序 server 胜出 + `recordToolConflict`”语义；
  - 在 `LiteLLMResponsesRequestMapper` 透传 `prompt_cache_key = sessionId` 并移除 `ChatGptPlanRequest` 重复赋值（故意不往通用 `/chat/completions` 塞未知字段，避免第三方 OpenAI 兼容网关返回 400）；
  - 为 `PromptInject` 增加 `volatileSection()` 默认契约（`MEMORY`/`HOOK` 默认为易变，`CliAgentGitStatusPrompt` 显式标记易变），`AgentAssembler` 稳定分区将非易变段置于易变段之前；`CliMemoryLifecycle.inheritInSubagent()` 返回 `false`。
- **Files**：`core-ai/src/main/java/ai/core/tool/registry/{ToolRegistry,BuiltinToolProvider,ToolMaterialization}.java`、`core-ai/src/main/java/ai/core/tool/mcp/McpToolProvider.java`、`core-ai/src/main/java/ai/core/llm/providers/{LiteLLMResponsesRequestMapper,ChatGptPlanRequest}.java`、`core-ai/src/main/java/ai/core/prompt/PromptInject.java`、`core-ai/src/main/java/ai/core/agent/AgentAssembler.java`、`core-ai-cli/src/main/java/ai/core/cli/agent/CliAgentGitStatusPrompt.java`、`core-ai-cli/src/main/java/ai/core/cli/memory/CliMemoryLifecycle.java`

### EVO-003（2026-12-31）：方向 A / 课题 1.2 — `FinishReason.LENGTH` 截断恢复与 `/responses` 链路容错对齐
- **Why / Root Cause**：`LLMProvider.postprocess` 与 `LiteLLMResponsesStreamState` 将被 `max_tokens` 截断的工具调用覆盖为 `TOOL_CALLS`，核心 Loop 对 `FinishReason.LENGTH` 零处理导致长文本静默截断或残缺工具参数被直接执行报错；同时 `LiteLLMResponsesBridge` 缺失 `OutputTrackingCallback`、`enrichAndThrow`（400 上下文超限丢失错误体导致 `CompressionLifecycle.onModelError` 失效）、流终止完整性检查与取消感知退避，且对 400/401/403 盲目重试。
- **Goal**：为文本输出与工具调用截断建立有界、协议合法的自动恢复机制，并将 `/responses` 传输层可靠性完全拉齐至 `/chat/completions` 基座。
- **Solution & Trade-offs**：
  - 仅在 `finishReason` 为 `STOP`/`null` 时归一化为 `TOOL_CALLS`，完整保留 `FinishReason.LENGTH`（含 `/responses` 的 `status=incomplete`）；
  - 在 `Agent` 与 `AgentCompletionGuardRunner` 中引入有界续写策略（连续上限 `MAX_LENGTH_CONTINUATIONS = 3`，普通轮次归零）：文本截断保留已生成内容并无缝拼接续写（guarded 模式下缓冲拼接后再跑 `CompletionGuard`）；工具调用截断拒绝执行残缺 JSON，为每个 `toolCall.id` 补齐协议合法的 `RoleType.TOOL` 错误反馈提示模型拆分写入并继续循环；
  - 将 `enrichAndThrow`、`waitBeforeRetry`（指数退避 + 抖动 + 取消感知休眠）与 `isServerEndpoint` 收敛至 `LLMRetrySupport`，由 `LiteLLMProvider` 与 `LiteLLMResponsesBridge` 共享，并为 `LiteLLMResponsesBridge` 补齐 `OutputTrackingCallback`、`terminated()` 检查、不可重试错误立即失败及 `JsonEOFException` 映射。
- **Files**：`core-ai/src/main/java/ai/core/agent/{Agent,AgentCompletionGuardRunner}.java`、`core-ai/src/main/java/ai/core/agent/lifecycle/ResponseValidationLifecycle.java`、`core-ai/src/main/java/ai/core/prompt/Prompts.java`、`core-ai/src/main/java/ai/core/llm/LLMProvider.java`、`core-ai/src/main/java/ai/core/llm/providers/{LLMRetrySupport,LiteLLMProvider,LiteLLMResponsesBridge,LiteLLMResponsesStreamState,ResponsesStream}.java`

### EVO-004（2026-12-31）：方向 A / 课题 1.3 — 缓存友好的零成本微压缩与 `forceCompress` 兜底降级
- **Why / Root Cause**：原有上下文压缩仅有 80% 阈值的重型 LLM 有损摘要（无轻量旧工具结果清理层），且 `CompressionLifecycle.onModelError` 在 `forceCompress` 无法缩小消息数时直接返回 `false` 导致单条超大消息或短对话溢出场景恢复失败。
- **Goal**：在不破坏热 KV/Prompt Cache 前缀的前提下，先以零 LLM 成本离散批次清理陈旧臃肿工具结果；并在上下文溢出且摘要压缩无效时提供确定性兜底缩容，同时不令 `Compression.java` 突破 450 行门禁。
- **Solution & Trade-offs**：
  - 新增 `ToolResultMicroCompactor`：仅在 Token 达到 `min(0.70, triggerThreshold)` 且可回收量达到 `clearAtLeastTokens` 门槛时以离散批次触发（低水位零修改保护缓存），保留最近 6 条工具结果、受保护摘要与多模态内容，未落盘输出经 `SessionSpillStore` 落盘后再替换为不可变副本占位符（仅按真实 Spill 头解析既有路径防误判）；
  - 新增 `EmergencyContextShrinker` 并在 `CompressionLifecycle.onModelError` 中串联：当 `forceCompress` 无效或仍超 `learnedWindow` 时，按 Stage 1（清空臃肿工具结果）→ Stage 2（剥离超长 `reasoningContent` + 头尾截断并落盘）确定性缩容，并以严格 Token 下降而非仅消息条数下降作为恢复成功判据。
- **Files**：`core-ai/src/main/java/ai/core/context/{ToolResultMicroCompactor,EmergencyContextShrinker,CompressionLifecycle}.java`

### EVO-005（2026-12-31）：方向 B / 课题 2.1 — 核心层工具拦截缝隙与 Doom-Loop 分级熔断
- **Why / Root Cause**：原有 `DoomLoopLifecycle` 仅在 `beforeModel` 原地拼接软警告，模型无视后会一直空转烧完预算；`ToolCallFingerprint` 对原始参数串哈希易被 JSON 键序/空白绕过；默认 `windowSize = 4` 无法捕获 3 步循环；且缺失针对“参数微调但连续报同类错”的 Error-Streak 检测。同时核心 `AbstractLifecycle` 缺少在人工审批/事件派发前拦截或改写工具参数的非交互缝隙。
- **Goal**：在 `AbstractLifecycle` 建立统一的非交互工具拦截缝隙 `interceptTool`，并将 Doom-Loop 防护升级为「规范化指纹 + 3 步周期 + 连续错误检测 + Warn → Block 二级熔断」。
- **Solution & Trade-offs**：
  - 在 `AbstractLifecycle` 新增默认 `interceptTool(FunctionCall, ExecutionContext)`，由 `ToolCallChecks.refusal` 先于 `beforeTool` 执行（阻断调用不浪费审批弹窗、不留孤儿 `ToolStartEvent`）；`ToolExecutor.execute` 感知参数改写后自动重新解析并归一化；
  - `ToolCallFingerprint` 接入 `CanonicalToolArguments.canonicalizeJson`（非 JSON 优雅回落）；
  - `RepetitiveCallStrategy` 默认窗口升至 `6` 并支持 `blockThreshold = threshold + 2` 连续/循环熔断；新增 `ErrorStreakStrategy` 捕获同工具跨参数连续报错（忽略 `WAIT_TIMEOUT:`），与 `DoomLoopLifecycle`（`inheritInSubagent() = false` + 不可变警告追加）联动实现二级熔断并在新回合/成功调用后重置。
- **Files**：`core-ai/src/main/java/ai/core/agent/lifecycle/AbstractLifecycle.java`、`core-ai/src/main/java/ai/core/tool/{ToolCallChecks,ToolExecutor}.java`、`core-ai/src/main/java/ai/core/agent/internal/ToolCallFingerprint.java`、`core-ai/src/main/java/ai/core/agent/doomloop/{DoomLoopLifecycle,DoomLoopStrategy,RepetitiveCallStrategy,ErrorStreakStrategy}.java`、`core-ai/src/main/java/ai/core/agent/{AgentBuilder,AgentAssembler}.java`

### EVO-006（2026-12-31）：方向 B / 课题 2.2 — 核心层可阻断/可改写声明式 Hook 协议与 CLI 迁移
- **Why / Root Cause**：原有 `ScriptHookLifecycle` 仅存在于 `core-ai-cli`，`PreToolUse` 丢弃 stdout 与退出码无法阻断或改参，`ScriptHookRunner` 硬编码 `sh -c` 在 Windows 不可用，`HookConfig.resolveCommand` 会把普通 shell 命令错拼成工作区路径，且缺失 `Stop`、`PreCompact`/`PostCompact` 事件。
- **Goal**：将声明式 Hook 协议下沉至 `core-ai` 核心层，兼容 Claude Code 风格 `stdin JSON → stdout 决策 JSON + exit code 2 阻断` 协议与跨平台子进程执行，在不破坏 CLI 实时流式吐字的前提下支持确定性 `PreToolUse` 与 `Stop` 门禁。
- **Solution & Trade-offs**：
  - 在 `core-ai/agent/hook/` 新建 `HookEvent`、`HookEntry`、`HookConfig`（修复命令路径解析与 `|` 匹配）、`HookDecision`（支持 `decision`/`updatedInput`/`additionalContext`/`hookSpecificOutput` 及 exit code 2 确定性阻断，非 0/2 故障开放）、`HookRunner`（Windows `cmd.exe /c` / POSIX `sh -c`、虚拟线程并发排空 stdout/stderr、超时销毁整棵进程树）、`HookLifecycle`（`PreToolUse` 走 `interceptTool` 阻断与改参，`PreCompact`/`PostCompact` 挂接 `CompressionListener`）与 `StopHookCompletionGuard`（有界 `maxStopHookRetries = 3`）；
  - 在 `CompletionGuard` 增加 `requiresBufferedOutput()`（`TodoCompletionGuard` 与 `StopHookCompletionGuard` 返回 `false`），确保挂接 `Stop` Hook 时不触发 `GuardedStreamingCallback` 吞掉实时流式输出；
  - 将 `core-ai-cli/hook/` 迁移委托至核心层，并在 `CliAgent` 中按需装配 `StopHookCompletionGuard`。
- **Files**：`core-ai/src/main/java/ai/core/agent/hook/{HookEvent,HookEntry,HookConfig,HookDecision,HookRunner,HookLifecycle,StopHookCompletionGuard}.java`、`core-ai/src/main/java/ai/core/agent/guard/{CompletionGuard,GuardVerdict}.java`、`core-ai/src/main/java/ai/core/agent/todo/TodoCompletionGuard.java`、`core-ai/src/main/java/ai/core/agent/Agent.java`、`core-ai-cli/src/main/java/ai/core/cli/hook/{HookConfig,CliHookConfigLoader,ScriptHookRunner,ScriptHookLifecycle}.java`、`core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java`

### EVO-007（2026-12-31）：方向 B / 课题 2.3 — 统一 `PermissionMode`（含 `PLAN`/`READ_ONLY`）、Glob 修复与工作区文件级 Checkpoint/Rewind
- **Why / Root Cause**：权限档位分散在 `autoApproveAll` 布尔值与局部字符串中，缺少一等公民只读 `PLAN`/`READ_ONLY` 拦截；`PermissionRule.globMatch` 对 `**` 抛出越界异常、对 `foo*` 误裁前缀字符；会话 `REWIND` 仅回滚对话消息，无法撤回工作区磁盘文件改动。
- **Goal**：提供统一的运行期 `PermissionMode` 状态机与只读拦截策略、修复 glob 匹配且保持 shell 命令规则向后兼容，并建立可跨重启持久化、支持按回合撤回文件修改与新建的 `WorkspaceFileCheckpointer`。
- **Solution & Trade-offs**：
  - 修复 `PermissionRule.globMatch` 为安全的正则转换：含 `/` 的路径模式保持单段 `*` 与递归 `**`，不含 `/` 的命令模式（如 `git *`）允许 `*` 跨 `/` 并拒绝换行注入；
  - 新增 `PermissionMode`（`DEFAULT`/`PLAN`/`READ_ONLY`/`ACCEPT_EDITS`/`BYPASS`）与 `PermissionModePolicy`（基于只读工具白名单、非 builtin MCP 严格隔离、只读命令与 HTTP 方法检查及工作区范围校验），接入 `ExecutionContextApprovalBase`、`AgentHarnessOptions.forSubAgent`、`ServerPermissionLifecycle`（`interceptTool` 拦截）与 `InProcessAgentSession`；
  - 新增 `ai.core.session.checkpoint`（`WorkspaceFileCheckpointer`、`FileCheckpointLifecycle`、`FileCheckpointRecord`、`FileRewindReport`）：以追加 `.checkpoints.jsonl` + SHA-256 内容寻址 blob 存储每回合首次修改前快照（含新建文件标记、工作区边界校验与 10 MB 上限），支持单回合与跨回合倒序原子回滚（`rewindTurn`/`rewindFromTurn`）。
- **Files**：`core-ai/src/main/java/ai/core/session/permission/{PermissionMode,PermissionModePolicy,PermissionRule}.java`、`core-ai/src/main/java/ai/core/session/{ServerPermissionLifecycle,InProcessAgentSession}.java`、`core-ai/src/main/java/ai/core/agent/{ExecutionContextApprovalBase,AgentHarnessOptions}.java`、`core-ai/src/main/java/ai/core/session/checkpoint/{FileCheckpointRecord,FileRewindReport,WorkspaceFileCheckpointer,FileCheckpointLifecycle}.java`

### EVO-008（2026-12-31）：方向 C / 课题 3.1 — 跨工具语义只读并发、MCP Annotations 与失败隔离
- **Why / Root Cause**：`ToolOrchestration` 原先仅将“连续且 `concurrencyGroup` 字符串完全相同”的调用并批（导致 `read_file` + `web_fetch` + `read_file` 拆成 3 批串行），且同批任一失败即通过共享 `errored` 标志连坐跳过其余调用；`McpToolCalls` 完全忽略 MCP 协议 `annotations` 导致所有只读 MCP 工具强制串行；`HashReadFileTool` 缺失并发组；`WebFetchTool` 未对 `POST`/`PUT`/`DELETE` 禁用并发安全。
- **Goal**：按只读语义统一合并并发批次并消除只读批内失败连坐，读取 MCP `readOnlyHint`/`destructiveHint` 实现只读 MCP 并发与单 server 限流，并补齐 `HashReadFileTool` 与 `WebFetchTool` 并发安全边界。
- **Solution & Trade-offs**：
  - 在 `ToolCall.ConcurrencyGroupType` 新增 `READ_ONLY("ReadOnly")`；`HashReadFileTool` 归入 `FILE_SEARCH`；`WebFetchTool.isConcurrencySafe` 仅对 `GET`/`HEAD` 返回 `true`（其余方法及非法 JSON 故障关闭为排他执行）；
  - `McpToolCalls` 提取 `tool.annotations()` 写入 `McpToolCall`，仅在 `readOnlyHint == true && destructiveHint != true` 时标记为 `READ_ONLY` 并发安全；
  - `ToolOrchestration` 将 `READ_ONLY`/`FILE_SEARCH`/`WEB_QUERY`/只读 `SHELL_COMMAND` 归一化到共享 `"ReadOnly"` 批次（保留自定义非只读组的独立批次与 fail-fast 语义），对 `"ReadOnly"` 批次取消失败连坐，并为 `McpToolCall` 增加单 server 并发信号量（上限 `4`，先于全局上限 `10` 获取以防队头阻塞与死锁）。
- **Files**：`core-ai/src/main/java/ai/core/tool/{ToolCall,ToolOrchestration}.java`、`core-ai/src/main/java/ai/core/tool/mcp/{McpToolCall,McpToolCalls}.java`、`core-ai/src/main/java/ai/core/tool/tools/{HashReadFileTool,WebFetchTool}.java`

### EVO-009（2026-12-31）：方向 C / 课题 3.2 — 统一 `ToolRegistry` 延迟发现与缓存友好工具搜索
- **Why / Root Cause**：`AgentAssembler.configureToolDiscovery` 原先在 `configureToolRegistry` 之前仅扫描 `builder.toolCalls`，完全漏掉通过 `ToolRegistry`（如 `McpToolProvider`、`BuiltinToolProvider` 或 `toolNames` 派生注册表）注入的延迟工具；`ToolActivationTool.getDescription()` 每轮动态剔除已激活工具导致 `tools[]` 前缀漂移击穿 Prompt Cache；`exposure` 与 `llmVisible` 双字段状态割裂；`executeSearch` 向 `ToolSearchScorer` 传 `serverName = null` 导致按 MCP 服务名搜不到工具。
- **Goal**：打通 `ToolRegistry` 全量延迟工具发现，消除 `activate_tools` 描述随激活变更引发的缓存失效，并补齐 MCP `serverLabel` 搜索评分与 `exposure`/`llmVisible` 一致性。
- **Solution & Trade-offs**：
  - 将 `AgentAssembler.configureToolDiscovery` 移至 `configureToolRegistry` 与 `configureModalityTools` 之后，扫描 `builder.toolRegistry.getToolCalls()`，对所有 `isDiscoverable() || exposure == DEFERRED`（且非 `HIDDEN`）工具统一同步 `exposure=DEFERRED` + `llmVisible=false` 并按需注册 `ToolActivationTool`；
  - `ToolActivationTool` 支持 `toolRegistry(ToolRegistry)`（保持 `allToolCalls` 向后兼容），`getDescription()` 改为构建期按工具名确定性排序生成后永久静态不可变（护住 Prompt Cache 前缀）；`executeActivate` 区分 `Activated tools` / `Already active` / `Tools not found`；`executeSearch` 对 `McpToolCall` 透传 `getServerLabel()` 参与 `ToolSearchScorer` 评分。
- **Files**：`core-ai/src/main/java/ai/core/agent/{AgentBuilder,AgentAssembler}.java`、`core-ai/src/main/java/ai/core/tool/tools/ToolActivationTool.java`
