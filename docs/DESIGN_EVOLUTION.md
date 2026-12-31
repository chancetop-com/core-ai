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
