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

### EVO-010（2026-12-31）：方向 C / 课题 3.3 — Forked-Context 子代理与运行中子代理 Steering
- **Why / Root Cause**：`TaskTool` 只能起空白上下文子代理，无法让审查/探索子代理继承父会话上下文前缀；向正在运行的后台子代理补充指令会被直接拒绝；且 `TaskTool.buildSubContext` 漏透传父会话的 `PermissionMode`（导致 `PLAN`/`READ_ONLY` 模式在子代理中失效）。
- **Goal**：在保证父子消息完全隔离且协议合法的前提下支持 `fork_context=true` 继承父上下文前缀，支持 `steer=true` 向运行中子代理安全投递纠偏指令，并打通 `PermissionMode` 子代理透传。
- **Solution & Trade-offs**：
  - 在 `ExecutionContextApprovalBase` 新增只读 `parentMessagesSupplier` 并由 `Agent.getExecutionContext()` 注入快照；新增 `SubagentContextForker` 剥离 `SYSTEM`、裁剪父会话尾部未完成的 `ASSISTANT(tool_calls)` 及其半截 `TOOL` 结果、调用 `ToolCallPruning.dropOrphanToolMessages` 并对消息/附件/扩展字段全量深拷贝；
  - 新增 `SubagentSteering` 管理子代理 `PendingUserInputQueue` 生命周期（启动前绑定避免竞态、完成/中止路径统一关闭）：`steer=true` 时向运行中子代理投递消息（拒绝热切模型，子代理空闲时自动平滑回落为常规续跑消除 TOCTOU）；未传 `steer=true` 保持既有 `"still running"` 拒绝语义零回归；
  - `TaskTool.buildSubContext` 透传 `context.getPermissionMode()`。
- **Files**：`core-ai/src/main/java/ai/core/agent/{Agent,ExecutionContextApprovalBase}.java`、`core-ai/src/main/java/ai/core/tool/tools/{TaskTool,TaskToolPrompt,SubagentContextForker,SubagentSteering}.java`




### EVO-005（2026-12-31）：可配置会话 Agent 角色 — 内置 `dispatcher` 只做派发与调度（运行时工具白名单强制）
- **Why / Root Cause**：微信等 channel 会话由 desktop `ChannelBridge` 以默认全量 agent 创建（`session/create` 只收 title/model），系统提示词要求「只做派发」无法限制模型顺手执行长任务，channel 会话仍频繁触发 10 分钟 `TURN_TIMEOUT_MS`；本地 engine（`core-ai-cli` appserver）缺少按会话/角色限制工具集的原语（server 侧 `AgentDefinition.tools` + `dispatch_*` 已是等价配置模型，按用户确认不在本次范围）。
- **Goal**：让「某个 agent 只做任务派发和调度」成为可配置、由运行时强制的会话角色：工具白名单 fail-closed；所有 channel 新建会话默认与 `dispatcher` 对话；`dispatcher` 能新建 worker 会话并派发首条任务（`start_session`）；worker 该轮最终答复全文自动回传原 IM；单轮墙钟 5 分钟、不设轮次上限；会话角色跨重启/恢复/切换模型保持；既有会话零回归。设计定稿见 `docs/cn/design-agent-dispatch-only.md`。
- **Solution & Trade-offs**：
  - 在四个正交候选（A 能力受限 Profile / B 运行时执行护栏 / C 一步式派发器 / D 确定性渠道路由）中选 A + 轻量时间兜底；边界落在工具物化层而不是提示词（OWASP 最小权限、prompt 不是安全边界）；
  - `core-ai`：`ToolRegistry.restrictTo(Set)` 默认拒绝白名单（`materialize()` 过滤 definitions 与 dispatchMap，覆盖后注册的 provider，含 `DesktopSessionTools.install` 之后追加的桌面工具）；`AgentProfile` 增 `kind`（`SUBAGENT`/`SESSION`，缺省 SUBAGENT）、`disallowedTools`、`turnTimeoutSeconds` 与 `effectiveTools()`；`maxTurnNumber<=0` 归一化为 `Integer.MAX_VALUE`（`AgentAssembler`）；`Agent`/`AgentBuilder` 增 `turnTimeoutSeconds`，`InProcessAgentSession` 传给 `SessionTurnWatchdog` 新增 per-session 覆盖重载；新增 `DefaultDispatcherAgent`（8 工具白名单、`maxTurnNumber: 0`、`turnTimeoutSeconds: 300`）与 `BuiltinSessionProfileProvider`（priority 200，允许用户同名文件覆盖内置）；`TaskTool` 不把 SESSION profile 列为子代理类型，`SubagentAgentFactory` 拒绝 SESSION profile；
  - `core-ai-cli`：`FilesystemAgentProfileProvider` 解析 `kind`/`disallowedTools`/`turnTimeoutSeconds`/逗号分隔 `tools`；`CliAgent.Config` 增 `sessionProfile`，`CliAgent.of` 应用 `restrictTo`、角色 prompt 段（`CliAgentRolePrompt`，identity 之后，verbatim）、`maxTurn`、`turnTimeoutSeconds`，并新增 `sessionAgentProfiles()`（只读内置 SESSION + 用户全局 agents 目录，不读工作区）；新增 `SessionAgentStore`（`agents.json` sidecar，仿 `SessionModelStore`）并接入 `SessionSidecars`/`SessionRetention`/`SessionLifecycle`/`SessionTitleResolver`（`session/list` 输出 `agent`）；`EngineSessionRegistry.create` 接受可选 `agent`，由 `SessionAgentRoles.resolve` 校验（未知角色/非 SESSION/零工具 → `AGENT_PROFILE_NOT_FOUND`/`AGENT_PROFILE_NO_TOOLS`），先写 sidecar 再 build、失败回滚；`agentConfig` 按会话解析角色并应用；新增 `StartSessionTool`（`start_session`：新建 worker 会话 + 入队首条 prompt，立即返回 `session_id`/`turn_id`/`task_run_ref`/`result_delivery`，入队失败删除新会话，经 `HostRequestBridge` 发 `deliver_result`）；`SendSessionMessageTool` 增可选 `deliver_result`；`SessionToolSupport.registerResultDelivery` 复用 host request 通道；`EngineSessionMessageForwarder.enqueue` 抽取共享；
  - `core-ai-desktop`：`ChannelBinding` 增 `agent`（`resolveBinding` 返回胜出 binding 的 workspace+agent）；`resolveBridgeAgent` 默认 `dispatcher`（binding 可覆盖，`"default"` 落回全量 agent）；`ChannelBridge` 新建会话时传 `agent`（已映射会话不改角色）；`WatchStore` 增 `result_deliveries` 表；`SubscriptionService` 处理 `deliver_result` 注册与 `onSessionEvent`（`turn_complete` 按 `turn_id` 精确匹配，`event.output` 全文经既有 `send` 通道发回原 IM；`error`/取消/空输出有回退文案；启动 reconcile 经 `lifecycle/inspect` + `session/history` 补发，旧记录过期）；`renderer/app.ts` bindings 编辑区增 agent 字段；`main.ts` 把 `session/event` 路由给订阅服务并传入默认渠道角色；
  - Trade-offs：`dispatcher` 白名单不含 `task`（默认同步 30 分钟且子代理继承受限父注册表）；worker 会话默认全量能力（可执行长任务，由桌面会话列表承载，标题默认 `[task] …`）；结果采用 handoff 直交（不唤醒 dispatcher，避免第二次 LLM 转述与上下文污染），`resultDelivery: dispatcher` 留 P1；`dispatcher` 不设轮次上限（用户拍板），5 分钟墙钟 watchdog 兜底；新增 E2E `core-ai-cli/scripts/dispatcher-e2e.py`（真实 app-server + 离线 LLM stub，旧 `appserver-e2e.py` 的 phase 2 因 2026-11-16 的 steering 变更已与当前行为不符，保持未动）。
- **Files**：`core-ai/src/main/java/ai/core/{tool/registry/ToolRegistry,tool/tools/TaskTool,tool/tools/SubagentAgentFactory,agent/Agent,agent/AgentBuilder,agent/AgentAssembler,agent/profile/AgentProfile,agent/profile/AgentProfileKind,agent/profile/BuiltinSessionProfileProvider,defaultagents/DefaultDispatcherAgent,session/SessionTurnWatchdog,session/InProcessAgentSession}.java`、`core-ai-cli/src/main/java/ai/core/cli/{agent/CliAgent,agent/CliAgentRolePrompt,agent/profile/FilesystemAgentProfileProvider,appserver/SessionAgentStore,appserver/SessionAgentRoles,appserver/StartSessionTool,appserver/EngineSessionRegistry,appserver/EngineSessionMessageForwarder,appserver/SendSessionMessageTool,appserver/SessionToolSupport,appserver/DesktopSessionTools,appserver/SessionLifecycle,appserver/SessionRetention,appserver/SessionSidecars,appserver/SessionTitleResolver,acp/AcpAgentRunner,CliApp}.java`、`core-ai-desktop/src/main/{channels/Bindings.ts,channels/ChannelBridge.ts,main.ts,observations/SubscriptionService.ts,observations/WatchStore.ts}`、`core-ai-desktop/src/renderer/app.ts`、`core-ai-cli/scripts/dispatcher-e2e.py`、对应新增/更新测试（`ToolRegistryRestrictTest`、`AgentProfileTest`、`DefaultDispatcherAgentTest`、`TaskToolSessionRoleTest`、`AgentMaxTurnUnlimitedTest`、`FilesystemAgentProfileProviderTest`、`SessionAgentStoreTest`、`SendSessionMessageToolTest`、`StartSessionToolTest`、desktop `bindings/channelBridge/subscriptionService` tests）

### EVO-011（2027-01-01）：桌面端聊天本地文件链接可点击 — 工作区内文件在 Files 面板只读预览

- **Why / Root Cause**：聊天 Markdown 里的本地文件链接（如 ai-world 会话中模型写出的 `[GLOSSARY_AUDIT_BACKLOG.md](file:///D:/ai-world/docs/GLOSSARY_AUDIT_BACKLOG.md)`）被 `.md-body a` 渲染为带下划线的链接样式，但 transcript 的点击处理 `openChatLink` 只接受 `https?://`，其它目标静默 `return`；且相对路径的 `anchor.href` 会被解析到 renderer 自身所在的 `file://` 路径，导致指向当前工作区文件的链接点击没有任何反应。
- **Goal**：本地对话中指向当前打开文件夹内文件的链接（`file:///…`、原生绝对路径、工作区相对路径）点击后在右侧 Files 面板只读预览；带 `#L…` / `#section` 行号或锚点后缀的链接按同一文件打开；工作区外文件、其它非 http(s) 协议保持原样（不触发任何动作），Cloud 会话不受影响。
- **Solution & Trade-offs**：
  - 复用现有 Files 面板与 `openWorkspaceFile`（与 Changes 的 "Open in Files" 同一条路径，只读，`files:read` 已有 realpath 工作区边界校验）；不新增主进程 IPC，也不把聊天链接交给 `shell.openPath` 用系统默认程序打开（避免模型输出里的链接触发任意本机程序执行）；
  - `localPaths.ts` 新增 `localFileLinkPath(workspace, value)`：先按 `#` / `?` 截断后缀，再 `decodePathRef` 解码，再复用既有 `workspaceRelativePath`（已覆盖 `file:///`、原生路径、相对路径与工作区边界）；`app.ts` 的 transcript 点击监听把 `rawHref` 一并传给 `openChatLink`，非 http(s) 走 `openChatFileLink`；并加 `event.defaultPrevented` 守卫，避免与已自行处理点击的锚点（内联图片 artifact 的 lightbox `onclick`）重复触发；
  - Trade-offs / 已知限制：后缀只用于定位文件，不在 Files 面板滚动或高亮到指定行；二进制、PDF、HTML 仍沿用 Files 面板既有预览能力（源码或「不支持预览」提示）；工作区外 `file://` 链接仍静默不动作；
  - `test/fixtures/desktopApp.mjs` 补齐 Windows 支持（win32 写 `engine.cmd` 包装并设置 `USERPROFILE` 隔离），使该 smoke 能在 Windows 本机真实 Electron 中运行（修复前复现：点击 `file://` 链接 20s 超时无任何反应；修复后通过）。
- **Files**：`core-ai-desktop/src/renderer/{app.ts,localPaths.ts}`、`core-ai-desktop/test/{localPaths.test.mjs,chatLinks.smoke.mjs,fixtures/desktopApp.mjs}`、`core-ai-desktop/CHANGELOG.md`、`docs/{cn,en}/desktop.md`
