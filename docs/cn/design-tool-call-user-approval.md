# 工具调用用户授权（Tool Call User Approval）— 技术设计文档

| 项目 | 内容 |
|---|---|
| 状态 | DRAFT v0.5（2026-12-25 新增业务侧委托授权/商家授权正式集成模式；仅设计，不修改源码/配置/数据库/前端） |
| 文档版本 | v0.5（2026-12-25；基于用户追加场景「业务 agent 调用业务侧 api-tool 需要业务侧找商家授权」，正式确立「业务侧委托授权（Delegated Business Approval）」模式：明确平台审批门与业务侧授权两层分离、业务服务必须经 API Key 调 `decision=APPROVE`（无旁路 resume）、商家无需登录 core-ai 也不使用 `#t=` 链接；新增 `external_ref` / `decision_external_ref` 审计字段、可选 `approvalGuideUrl` 提示与 P2 Tool-Initiated Wait 候选；补充 D23、T35–T36 与信任边界风险） |
| 目标文件 | `docs/cn/design-tool-call-user-approval.md` |
| 需求提出者 / 拍板人 | 用户（Q2/Q4/Q8 已按用户明确指示拍板，Q1/Q3/Q5/Q6/Q7 仍待用户最终确认；本文其余推荐值均不构成用户批准） |
| 适用范围 | `core-ai` 宿主无关工具审批门/检查点/Harness 快照/恢复原语；`core-ai-api` 契约；`core-ai-server` 通用持久化审批底座、宿主适配器（`AgentRunner`/`AsyncInvocationWorker`/`InProcessAgentSession`/A2A/Workflow `AGENT`）、强制登录鉴权与业务侧委托授权（API Key）双模式、多令牌能力 URL、跨 Pod 恢复执行、长任务延迟授权治理与事件集成；`core-ai-frontend` 编辑器配置、待审批看板与审批页契约 |
| 事实基线 | 2026-12-25 仓库 `D:\core-ai` 只读重读核实源码（Flyway 最新迁移 `V82__agent_run_parent_session_index.sql`）；全文行号已逐条机核（含 Session/A2A/Workflow/Subagent 新增落点）；未触碰其他会话的未提交改动 |

> **阅读指南**：
> - 快速抓住本质与拍板进度：先读 **§1 第一性原理与需求重写**、**§4 方案对比与推荐**、**§7 用户拍板台账（Q1–Q8，其中 Q2/Q4/Q8 已拍板）**；
> - 查阅外部依据与反方边界：看 **§2 业界最佳实践调研** 与 **§3 学界论文/报告调研**；
> - 评估工程落地可行性、host-agnostic DDL、状态机、强制登录安全不变量、**业务侧委托授权模式（§5.9.4）**、全宿主恢复机制、长任务延迟授权专章与文件级落点：看 **§5 详细技术设计（含 §5.9.4、§5.12.3–§5.12.5 与 §5.17）** 与 **§6 决策台账（D1–D23）**；
> - 查看第 1 轮评审与各版演进记录：看 **§9 Review 记录** 与 **§11 评审未提但重读源码发现的同类缺口及 v0.3–v0.5 补充摘要**；
> - 查阅证据边界与未核实项：看 **§10 参考资料、证据分级与未能核实的项**。

---

## 1. 第一性原理与需求重写

### 1.1 用户原始需求（原文保留）

> 有一个事情 core-ai-server现在都是auto approval，我希望加入permission控制 当某个api-tool/mcp在agent配置的时候 明确要求调用需要用户授权，这个时候当agent运行调用这个tool的时候，tool先返回一个wait_user_approval，然后我们的主agent退出并给出这个事件（带上一个用于auth的url--理论上应该是有时效的有校验的不能被前端任意输入参数授权其他人的），不管是用户自己看到这个按钮去点击，还是业务服务调用这个接口去授权，这个授权动作会触发agent继续loop，你从第一性原理出发理解我的需求，让agy做设计 你review

#### 用户补充核心设计目标（原文保留，v0.3 新增硬约束）

> 设计这个的一个目标就是对于一个场任务 用户无法及时做出授权动作
>
> （按「长任务」理解：任务可能运行数小时甚至数天，用户当时在离线/睡觉/休假，无法及时看到并完成授权动作。这是硬约束，不是可选优化。）

#### 用户对 Q2 / Q4 / Q8 的明确拍板与架构澄清（原文保留，v0.4 硬决策）

> Q8我不理解，Q4这个不是core-ai-server通用能力吗 为什么跟agent run有关 Q2必须登录啊
>
> （据此确立三项不可动摇的架构边界：① **Q2=必须登录且为发起人本人**，彻底取消匿名能力持有者可批与 `require_login_match=false` 选项；② **Q4=通用能力（host-agnostic）**，审批门属于 `core-ai-server` 平台级通用设施而非 `AgentRun` 专属，P0 全量覆盖 `AgentRunner`、`AsyncInvocationWorker`、聊天会话 `InProcessAgentSession`、A2A/AgentHub 与 Workflow `AGENT` 节点，各宿主仅作适配器；③ **Q8=事件直接携带无密钥固定审批页 URL `{publicUrl}/approvals/{approvalId}`**，点开必须登录且本人，同时保留同步 `call` 与 `/auth-url` 按需签发的短时 `#t=` 能力链接作为防伪/参数绑定快捷入口，不新建跨 Pod run 级实时推送通道。）

#### 用户追加场景：业务侧外部授权（如商家授权）（原文保留，v0.5 正式集成模式）

> 有一个问题 如果说业务agent调用的是他们那边的api-tool 需要的是业务侧找商家授权呢？他们也需要调用这个approval API吗 还是说只需要触发agent继续运行 再调用api-tool（他们那一侧验证授权这次就可以正确调用了）即可？
>
> （据此确立 **「业务侧委托授权（Delegated Business Approval）」** 正式模式，详见 §5.9.4 与 D23：平台审批门与业务侧授权属于两层职责；业务服务**必须**凭 API Key + 归属校验调用统一的 `POST /api/approvals/:approvalId/decision`（`decision=APPROVE`，可附 `external_ref` 记录商家授权单号）作为唯一合法恢复信号，不存在绕过审批门的独立匿名 `resume` 旁路；商家不是 core-ai 用户，不需要登录 core-ai 也不使用 `#t=` 能力链接。）

### 1.2 从第一性原理拆解本质

**一句话本质**：当 Agent 自主决策调用一个具有外部副作用的 `API` / `MCP` 工具，且该「Agent × 工具绑定」被显式配置为需用户授权时，运行时在真实执行工具之前插入一个**可持久化的暂停—恢复安全门（Durable Human-in-the-Loop Gate）**——主执行循环立即释放线程退出，产出带防伪授权入口的等待事件，并冻结本次调用最终参数与完整执行上下文（含对话与 Harness 状态）；后续无论是终端用户点击授权页还是业务服务调用授权接口（同意或拒绝），都通过确定性状态机与跨 Pod 可认领任务触发该 Agent 从暂停点继续执行循环，绝不依赖线程阻塞等待，也不允许任意外部参数越权替他人授权。

将其拆解为 **7 个缺一不可的必要条件**：

| 编号 | 必要条件 | 第一性原理说明 |
|---|---|---|
| **N1** | **显式绑定级策略声明，默认兼容现状** | 授权策略配置在 Agent 配置的工具绑定上（默认 `AUTO`）；未配置任何需审批工具的现有 Agent 行为零变化、零额外数据库写入。 |
| **N2** | **调用前确定性拦截与最终实参冻结** | 拦截必须由运行时在完成上下文变量注入、参数归一化与必填校验之后、真实调用外部 API / MCP **之前**执行（不能靠提示词让模型“先问用户”）；拦截时工具不执行、返回一等状态 `WAIT_USER_APPROVAL`，同时冻结最终规范化参数摘要（审批所见 = 恢复所执行，防 TOCTOU 与二次注入漂移）。 |
| **N3** | **主循环无阻塞退出与宿主无关状态持久化** | 拦截后主 Agent 必须立即退出 `runTurnsLoop`（不再请求 LLM，不占住 worker 线程/并发槽/`TurnDriver`，不伪造 `TOOL` 消息），并将完整对话消息、未执行工具队列、原始任务输入、Harness 状态（evidence/guard/todo/budget/已活跃时长）、冻结定义快照持久化至统一检查点；无论宿主是 `AgentRun`、`Session` 还是 Workflow 子 Run，均进入可恢复非终态等待状态。 |
| **N4** | **强制身份认证、等待与令牌时效解耦、双通道授权** | 发出包含**无密钥固定审批页 URL**（`{publicUrl}/approvals/{approvalId}`）的等待事件并提供全宿主持久待审批收件箱；**审批等待本身默认可持续数小时乃至数天直至被决策或取消（绝不因用户离线杀死长任务）**；**人类通道必须登录平台且登录用户等于该 Run/会话的发起人（`expected_approver_id`）**，短时能力令牌（`#t=`，默认 24h、单次、哈希落库）作为参数与请求绑定强化因子但**令牌持有本身绝不足以授权**，且令牌过期 ≠ 审批失效；业务服务通道走独立的服务端 API Key 认证 + 归属校验（绝非匿名免登录）。 |
| **N5** | **授权后恢复继续循环与恰执行一次语义** | 批准后必须从冻结检查点重建 Agent（含原 query 与 Harness 状态），使用冻结参数执行该工具**恰好一次**（崩溃不静默重放外部副作用），将真实结果回喂模型并继续 loop；拒绝后不执行工具，按确定性语义将结构化拒绝结果回喂模型或终止 Run。 |
| **N6** | **跨 Pod、重启与并发安全** | 审批记录、令牌哈希与检查点全持久化在 PostgreSQL；授权请求可落到集群任意 Pod；恢复任务由跨 Pod 可认领队列（统一加锁顺序 + 共同 CAS + Lease + Epoch）驱动；并发点击、批准/拒绝/过期/取消/认领竞态均由数据库 CAS 裁决。 |
| **N7** | **凭据隔离与全链路审计** | 原始能力令牌绝不落明文库、绝不进入 LLM 上下文、绝不写入明文日志或公共事件日志；每次授权/拒绝/过期/取消/令牌签发与吊销均留存不可变审计事实。 |

### 1.3 需求编号（R1–R10）

- **R1（绑定级配置与发布快照）**：在 Agent 配置的 `ToolRef` 上支持显式声明工具审批模式（`AUTO` / `REQUIRE_APPROVAL`）及可选审批超时时间；随发布动作冻结进 `AgentPublishedConfig.tools`，并在草稿漂移检测（`AgentPublishDrift`）与前端 `AgentEditor` 中完整可见。
- **R2（多粒度工具匹配）**：支持在 API 工具（`api-app:` / `api-service:` / `api-operation:`）与 MCP 工具（整服 / `mcp-tool:{serverId}:{toolName}`）上生效；架构机制本身不写死仅支持 API/MCP，对 `BUILTIN` / `LLM_CALL` 可通过同一策略抽象扩展；若同一工具命中多个 `ToolRef` 声明，采用 **Fail-Closed（`REQUIRE_APPROVAL` 优先于 `AUTO`）**。
- **R3（工具返回 `WAIT_USER_APPROVAL` 与循环退出）**：`ToolCallResult.Status` 新增一等状态 `WAIT_USER_APPROVAL`；命中需审批策略时，运行时在完成参数解析、上下文注入、归一化与必填参数校验之后，真实执行外部调用之前拦截并返回 `WAIT_USER_APPROVAL`；不触发 `afterTool` 副作用、不向 `messages` 伪造 `TOOL` 消息、`Agent` 立即退出 `runTurnsLoop`，不触发 `CompletionGuard`，不标记 `COMPLETED`。
- **R4（完整检查点持久化）**：挂起时将 `Agent` 的完整消息序列（含最后一条 `ASSISTANT(tool_calls)` 及同轮已执行完毕的前置 `TOOL` 结果）、剩余未执行工具调用列表、原始任务输入 `original_input`、Harness 快照（evidence/guard iterations/todo/budget/stageTimings/accumulatedOutput）、已消耗轮次与活跃执行时长、运行时变量、渠道目标及冻结后的 `AgentPublishedConfig` 一并持久化。
- **R5（等待事件、无密钥固定审批页 URL、离线收件箱与按需短时能力链接——Q8 已拍板）**：宿主状态转为等待审批（`RunStatus.WAITING_APPROVAL` / `SessionStatus.WAITING_APPROVAL` / A2A `INPUT_REQUIRED` / Workflow `PAUSED`）并在同事务写入持久事件（`agent.run.waiting_for_input` / Kafka `APPROVAL_REQUIRED` / 会话 `ToolApprovalRequestEvent`），事件载荷直接携带**无密钥固定审批页 URL `approvalPageUrl`**（`{publicUrl}/approvals/{approvalId}`，不含任何 token，可安全落库与注入下游 LLM 渲染）；提供跨宿主持久待审批收件箱（`GET /api/approvals?status=PENDING`）；同步 `call` 响应当场签发一次性短时 `#t=` 能力链接（`pending_approval.auth_url`，默认 24h），异步/业务方亦可按需调幂等 `POST /api/approvals/:id/auth-url` 签发，原始 token 仍严禁落明文库/事件/日志/LLM。
- **R6（强制登录与双通道严格区分——Q2 已拍板）**：
  - **通道 A（人类用户点击固定审批页或 `#t=` 快捷链接）**：**必须已登录平台**（经 `AuthInterceptor` → `SessionIdentity.getUserIdentityOrNull()`，`SessionIdentity.java:47-55`）且登录用户严格等于该 Run/会话发起人（`expected_approver_id`）；未登录返回 `401` 重定向登录，已登录非本人返回 `403`；若携带 `#t=` 令牌则额外校验令牌哈希/时效/单次绑定（令牌过期返 `410 TOKEN_EXPIRED` 且不杀任务，已登录本人可直接改走固定页审批）。**绝不允许任何匿名点链授权。**
  - **通道 B（业务服务调用认证接口）**：属于**服务级 API Key 认证 + 归属校验**（`AuthInterceptor` 解析 `Bearer coreai_`/`ctk_`/`cmk_` + 可选 `X-Subuser-Id`，校验 `callerUserId == expectedApproverId` 或 `permissionService.ownsApiUser(callerUserId, expectedApproverId)`），按 `approvalId`（及可选 `expected_args_sha256` 二次确认）提交 `APPROVE` / `REJECT`——不依赖旧能力令牌是否过期，数天后随时可审批。
- **R7（宿主无关的跨 Pod/跨版本恢复与恰执行一次）**：决策落库后同事务置检查点为 `READY`（或 `AsyncInvocation` 回 `QUEUED`），统一由宿主无关的 `ApprovalResumeDispatcher`（及 `AsyncInvocationWorker`）按全局锁序与共同 CAS 认领，再按 `host_type` 分派至对应宿主适配器（`AgentRunner`、`AgentRunExecutionCore`、`InProcessAgentSession`/`SessionRebuildManager`、A2A 回调或子 Run 终结后唤醒父 Workflow），按冻结参数执行工具恰好一次并继续循环（支持单宿主跨天多次暂停—恢复）。
- **R8（长任务等待、拒绝、可选过期与取消的确定性语义）**：
  - **长任务等待（核心硬约束）**：审批单默认**无限期等待**（`wait_expires_at = NULL`），等待期零线程/零槽位/零租约/零 Sandbox 持有（会话宿主允许被 `cleanupIdleSessions` 正常驱逐释放内存并在批准后跨 Pod 重建），且等待时长不计入执行超时与 `TimeBudget`，清理任务严禁删除 `PENDING` 审批与等待中检查点。
  - 拒绝：不执行工具；默认（可配置）将结构化 `[USER_APPROVAL_DENIED]` 结果回喂模型继续收尾；同时支持策略配置为直接终止。
  - 可选等待超时：仅当 Agent/`ToolRef` **显式配置**了 `approvalWaitTimeoutSeconds` 时，到达 `wait_expires_at` 才由定时任务推进为 `EXPIRED` 并按配置的策略收尾（`TIMEOUT` 或喂回超时拒绝继续），默认不自动杀死长任务。
  - 取消：主动取消等待中的 Run（`/api/runs/:id/cancel`、`/api/traces/:traceId/stop`、`/api/async/v1/runs/:runId/cancel`）、聊天会话（`CANCEL_TURN` / `CLOSE_SESSION`）、A2A Task（`cancelTask`）或 `PAUSED` 父 Workflow（级联取消子 Run）时，均同步作废所有 `PENDING` 审批与关联令牌。
- **R9（`core-ai-server` 通用能力与全宿主 P0 覆盖——Q4 已拍板）**：权限审批作为 `core-ai-server` 平台级通用能力建设（host-agnostic 模型、存储、服务、API、收件箱、调度），**P0 全量覆盖全部 Agent 工具执行路径**：① 异步/同步 `AgentRun`（`AgentRunner`）；② 耐久多 Pod Worker（`AsyncInvocationWorker`/`AgentRunExecutionCore`）；③ 聊天会话 `InProcessAgentSession`（Chat UI / Desktop，替换 300s 阻塞 `PermissionGate` 为非阻塞持久审批与跨 Pod 重建恢复）；④ A2A / AgentHub（`ServerA2AService`/`AgentHubService`，映射 `INPUT_REQUIRED` 并与统一状态机打通）；⑤ Workflow `AGENT` 节点（复用 `NodeOutcome.Suspended` 暂停父 Workflow 为 `PAUSED` 并在子 Run 终结后自动唤醒）；⑥ 内联 Subagent 消除 `ServerPermissionLifecycle.java:180` 静默放行，P0 显式 Fail-Closed 阻断；自动评测（`EvalAgentRunGateway`）走防阻塞策略。Workflow 自身直接工具节点（`ApiToolExecutor`/`McpToolExecutor`）不属 Agent 配置且已有 `HUMAN_INPUT` 节点，保留为明确非目标。
- **R10（可观测与审计）**：`TranscriptEntry` 明确记录审批等待与决策结果；OTel 新增 `resumeAgentWithTrace` 使用 Span Link 串联暂停前与恢复后两段执行 Trace；每次审批动作与令牌签发/吊销均留存完整审计记录。

### 1.4 明确非目标（Non-Goals）

| 非目标项 | 理由 |
|---|---|
| 修改/编辑工具参数后再批准（Edit-before-Approve） | P0 坚持“审批所见即所执行”的不可变冻结模型，避免引入 Schema 二次校验、模型幻觉不一致与参数篡改审计复杂度（留作 P2）。 |
| 通用 RBAC / ABAC 参数级表达式引擎（如 CEL / Rego） | 用户需求是“Agent 配置工具时显式标记需用户授权”，不引入脚本/DSL 规则引擎；保持策略为结构化静态字段。 |
| “本次会话永久记住允许（APPROVE_ALWAYS）”跨 Run 记忆 | 无状态 `AgentRun` 无会话概念，跨 Run 自动放行会削弱显式配置的安全保障；P0 只做**单次调用级**授权。 |
| 覆盖 Workflow 直接工具节点（`ApiToolExecutor` / `McpToolExecutor`） | `ApiToolExecutor.java:1-68` 与 `McpToolExecutor.java:1-54` 属于 Workflow 静态编排节点，既不走 Agent 配置的 `ToolRef` 也不经过 `ToolExecutor`；Workflow 编排图已有一等 `HUMAN_INPUT (mode=approval)` 节点（`WorkflowRunService.java:43-55,263-283`），无需重复造审批门（但 Workflow 中的 `AGENT` 节点在 P0 已全量联动支持）。 |
| 新建跨 Pod run 级实时 SSE 推送通道（Q8 已拍板） | 现有 `AgentRunWebService` 无 run 级 SSE 端点；按 Q8 拍板结论，等待事件直接携带无密钥固定审批页 URL（`approvalPageUrl`），登录本人即可审批，无需额外建设跨 Pod run 级实时推送通道（会话路径复用既有 `SseEventBridge` 推送 `ToolApprovalRequestEvent`）。 |
| 匿名点链免登录审批（Q2 已拍板） | 按用户明确决策，所有人类审批入口（含带 `#t=` 能力链接）均强制登录平台并校验为发起人本人；业务服务调用走独立 API Key 认证 + 归属校验，不做免登录公开审批。 |
| 替换 CLI / Desktop 本地终端交互式审批 | CLI / Desktop 运行在用户本机且已有进程内交互循环；本设计在 `core-ai` 提供通用 SPI，但不改造 CLI/Desktop 交互形态。 |
| 端到端分布式 2PC 保证外部第三方 API 绝对不重复 | 外部 HTTP API / MCP 本身非事务资源；本设计保证“本平台绝不主动重放不确定是否已发出的调用（`EXECUTION_UNKNOWN` fail-closed）”，并对支持幂等键的工具透传 `approvalId`。 |

### 1.5 原句歧义消歧

| 原句片段 | 潜在歧义 | 本设计消歧结论 |
|---|---|---|
| “某个 api-tool/mcp 在 agent 配置的时候” | 是在工具注册表全局定义上标，还是在 Agent 引用工具时标？ | 落在 **Agent 配置的 `ToolRef` 绑定级**（同一工具在只读 Agent 可 `AUTO`，在生产操作 Agent 可 `REQUIRE_APPROVAL`）；API 定义自带的 `operation.needAuth` 在 P0 仅做前端提示（见 D2 / Q1）。 |
| “tool 先返回一个 wait_user_approval” | 是工具内部代码自己判断，还是框架拦截后产生该结果？ | **框架在 `ToolExecutor` / `ToolOrchestration` 层统一拦截并产出 `ToolCallResult.waitUserApproval(...)`**；第三方 MCP Server 与动态 API Caller 无需感知审批逻辑。 |
| “主 agent 退出并给出这个事件（带上一个用于 auth 的 url）” | 退出是指失败终止还是暂停可恢复？URL 是否放进持久事件日志？ | 退出指**退出执行循环并释放线程**，宿主进入可恢复非终态（`WAITING_APPROVAL` / `INPUT_REQUIRED` / `PAUSED`）。按 **Q8 已拍板方案**：等待事件（`app.event_log` / Kafka `app.async_outbox` / 会话 SSE / A2A metadata）直接携带**无密钥固定审批页 URL `approvalPageUrl`**（`{publicUrl}/approvals/{approvalId}`，不含任何 token，安全落库与进 LLM）；点开必须登录且本人；同时同步 `call` 响应与 `/auth-url` 按需签发带 `#t=` 的短时能力链接 `auth_url` 作为参数绑定的快捷入口（点开同样必须登录且本人）。 |
| “不管是用户自己看到这个按钮去点击，还是业务服务调用这个接口去授权” | 两种通道是否共用匿名链接？身份校验有何区别？ | **两条认证通道共享同一状态机（均非匿名，Q2 已拍板）**：① **人类用户通道 A**：点击固定审批页或 `#t=` 链接（或聊天页/收件箱按钮），强制经 `SessionIdentity` 登录平台且必须等于发起人本人；② **业务服务通道 B**：通过 `AuthInterceptor` 校验 API Key（`Bearer coreai_`/`ctk_`/`cmk_` + 可选 `X-Subuser-Id`）及归属权（`ownsApiUser`）直接调用决策接口，无需传递人类网页链接。 |
| “触发 agent 继续 loop” | 是新建一条运行记录还是原宿主原地恢复？是否仅限 `AgentRun`？ | **宿主无关的通用能力（Q4 已拍板），原宿主原地恢复**：`AgentRun` 同 `runId` 恢复（`WAITING_APPROVAL -> RUNNING -> COMPLETED`）；聊天会话/A2A 同 `sessionId` 恢复（跨 Pod 重建并续跑 turn）；Workflow `AGENT` 节点通过 `NodeOutcome.Suspended` 暂停父 Workflow，子 Run 终结后自动唤醒父 Workflow 继续推进。 |

### 1.6 成功判据

1. **零侵入兼容**：未配置 `REQUIRE_APPROVAL` 的 Agent 在所有路径上行为、延迟、DB 写入与改造前完全一致。
2. **确定性阻断与零副作用**：配置了 `REQUIRE_APPROVAL` 的 API / MCP 工具被模型调用时，目标外部端点收到 **0 次**请求；Run 状态在 1 个事务内变为 `WAITING_APPROVAL`，`agent.getMessages()` 末尾无伪造 `TOOL` 消息，工作线程立即释放。
3. **强制认证与越权防护（Q2）**：未登录点击任何审批页或 `#t=` 链接返回 `401` 重定向登录；已登录但非发起人本人（包括尝试代批的普通管理员）返回 `403`；伪造/篡改 `approvalId`/`callId`/`token` 或跨租户 API Key 调用均返回 `401/403/404/409/410`，绝不触发工具执行。
4. **全宿主跨 Pod、跨天与跨版本恢复、完整上下文延续与恰执行一次（Q4）**：无论宿主是 `AgentRun`、`AsyncInvocation`、聊天会话 `InProcessAgentSession`（含 A2A/AgentHub）还是 Workflow `AGENT` 节点，在 Pod A 触发暂停（含 `outcomeGuard` / `requiredEvidenceTools` / `RunBudget` / runtime variable 注入参数）后，经历数天等待（远超执行超时、旧能力令牌已过期、非持久 Sandbox 已释放、空闲会话已驱逐、服务端升级重启、后台清理任务多次执行），发起人登录经收件箱/固定审批页或归属业务服务经 API Key 批准后，Pod C 认领恢复并按冻结最终参数执行目标工具 **恰好 1 次**，回喂真实结果并延续原上下文完成推理。
5. **全链路可审计**：从数据库表与 Trace（含 OTel Span Link）中可完整回答：哪次 Run、哪次 ToolCall、冻结最终参数摘要是什么、何时挂起、签发过哪些令牌、由谁经哪个渠道在何时做出何种决策、工具何时执行、恢复后 Trace 指向何处。

---

## 2. 业界最佳实践调研

调研日期：2026-12-25。执行了 **13 次独立 Web 检索**，覆盖主流 Agent SDK、耐久工作流引擎、CI/CD 审批门、MCP/A2A/OAuth 协议及 W3C 能力 URL 安全规范。证据类型严格区分为：**标准规范** / **厂商文档** / **开源文档** / **工程文章**。

### 2.1 逐来源对照表

| # | 来源（证据类型） | 核心机制（核实事实） | 对本设计的可借鉴点 | 明确不照搬部分 | 链接 |
|---|---|---|---|---|---|
| 1 | **Claude Agent SDK / Claude Code — Permissions & `PreToolUse` Hooks**（厂商文档 / 第三方技术解析，2026-12-25 检索） | 工具执行前经过确定性 6 级评估管道：`PreToolUse Hooks` → `Deny Rules` → `Ask Rules` → `Permission Modes` → `Allow Rules` → `canUseTool` 回调；钩子可返回 `allow` / `deny` / `ask` / `defer`；多规则冲突时最严格优先（`deny > defer > ask > allow`）；若早被 allow 规则放行则不会触达 `canUseTool`。 | ① 策略判定必须确定性、在执行前运行；② 冲突裁决遵循 **Fail-Closed（`REQUIRE_APPROVAL` 优先于 `AUTO`）**；③ 不依赖可被全局 `autoApproveAll` 绕过的后置回调。 | 不照搬单机本地进程回调（`canUseTool` 需保活进程）与 shell 钩子脚本；服务端需持久暂停—恢复而非进程内阻塞回调。 | [Claude Docs](https://docs.anthropic.com)（检索汇总自 `claude.com` 等源，原始跳转 URL 未直接持久化，见 §10） |
| 2 | **OpenAI Agents SDK — Human-in-the-Loop (`needs_approval` / `RunState`)**（开源文档，2026-12-25 检索） | 工具标记 `needs_approval=True`（或动态函数）；命中时暂停执行并返回 `result.interruptions`（含工具名与参数）；通过 `result.to_state().to_json()` 将挂起状态序列化入库；审批后用 `RunState.from_json()` 反序列化，调用 `run_state.approve(item)` / `reject(item, reason)`，再用 `Runner.run(agent, run_state)` 恢复**同一个 run**；支持嵌套 `Agent.as_tool()` 上浮。文档特别强调：**反序列化 `RunState` 不会自动校验审批人身份，也不保证崩溃时的严格一次执行，必须由应用层做鉴权与幂等**。 | ① `RunState` 序列化检查点 + 恢复同 run 范式；② 显式区分 `approve` 与 `reject(reason)`；③ 印证应用层必须独立实现**审批人鉴权**与**工具执行前/中崩溃幂等守卫**。 | P0 不照搬嵌套 subagent 跨层检查点上浮（留 P2）；不把裸 `RunState` JSON 暴露给前端。 | [OpenAI Agents SDK Docs](https://openai.github.io/openai-agents-python/) |
| 3 | **LangGraph — `interrupt()` / `Command(resume=...)` / Checkpointer**（开源文档，2026-12-25 检索） | 依靠 `Checkpointer`（如 `AsyncPostgresSaver`）+ 稳定 `thread_id`；在工具审批节点调用 `interrupt(payload)` 挂起并持久化图状态；恢复时通过 `Command(resume=decision)` 注入决策；**关键约束：恢复时会从包含 `interrupt()` 的节点顶部重跑，节点内 `interrupt()` 之前绝不能有不可逆副作用**；拒绝时生成合成 `role=tool` 消息保持消息历史合法。 | ① 强制持久化 Checkpointer 与稳定运行标识（`runId`）；② 审批拦截点之前严禁任何外部副作用；③ 拒绝时生成合成 `RoleType.TOOL` 消息保持 LLM 对话协议完整。 | 不引入图状态机引擎；不做节点重放模型（我们直接从精确暂停点执行冻结工具，避免重跑逻辑）。 | [LangGraph Docs](https://docs.langchain.com/oss/python/langgraph/interrupts) |
| 4 | **Temporal — Durable Human Approval (Signals / Updates / Timeouts)**（厂商文档，2026-12-25 检索） | 用 `workflow.wait_condition(..., timeout=...)` 零计算资源挂起等待；外部通过异步 **Signal** 或同步确认的 **Update** 注入审批决策（含审批人、意见、时间戳）；内置超时防永久挂起；事件历史天然提供不可篡改审计追踪；支持 **Signal-With-Start** 解决到达顺序竞态。 | ① 零线程占用持久等待；② 必须有显式审批超时与清理机制；③ 区分异步事件与带确认的决策写接口（`POST .../decision` 返回确定结果）；④ 完整状态转移审计。 | 不引入 Temporal 运行时，也不采用确定性重放（LLM 调用本身非确定性，直接保存检查点快照更契合 `core-ai`）。 | [Temporal Docs](https://docs.temporal.io) |
| 5 | **GitHub Actions — Environments Manual Approval**（厂商文档，2026-12-25 检索） | 部署目标配置 Required Reviewers（最多 6 人/组）与可选禁止自我审批；触发后 job 进入 `waiting` 状态；硬编码 30 天超时且不支持自定义策略，缺少分级可观测与便捷待办治理。 | ① 审批等待状态必须是一等可见状态（`WAITING_APPROVAL`）；② 审批等待寿命与链接令牌寿命应解耦：默认允许长任务无限期等待，同时支持业务按需显式配置等待超时，并配套待审批看板与等待时长监控（而非一刀切短超时杀任务）。 | 不照搬硬编码超时，也不做多级会签/审批组（P0 为单人/单次批准）。 | [GitHub Docs](https://docs.github.com/en/actions/managing-workflow-runs-and-deployments/managing-deployments/reviewing-deployments) |
| 6 | **MCP Elicitation Specification（Form Mode vs URL Mode）**（标准规范，2026-12-25 检索） | MCP 协议将用户交互分为 **Form Mode**（结构化表单）与 **URL Mode**（跳转外部 URL 完成敏感授权）；规范强制规定：**敏感认证/授权绝不能走 Form Mode 经过客户端或 LLM 上下文，必须走 URL Mode 带外完成**；客户端必须清晰展示发起方标识、目标域名与显式拒绝/取消按钮。 | ① **带外授权（Out-of-Band URL）原则**：授权动作与令牌绝不经过 LLM；② 审批界面必须清晰呈现目标 Agent、工具来源（API/MCP）、冻结参数与明确的批准/拒绝按钮。 | 本机制由 `core-ai-server` 平台侧主导拦截（不要求下游 MCP Server 实现 elicitation 协议），同时保留未来桥接 MCP URL Mode 的兼容面。 | [MCP Specification](https://modelcontextprotocol.io/specification) |
| 7 | **PydanticAI (`DeferredToolRequests`) & Vercel AI SDK (`toolApproval`)**（开源文档，2026-12-25 检索） | PydanticAI 用 `requires_approval=True` 暂停运行返回 `DeferredToolRequests`（含 `validated_args` 与 `tool_call_id`），恢复时传入 `DeferredToolResults`；Vercel AI SDK 在调用级配置 `toolApproval`（覆盖工具定义级 `needsApproval`），返回 `'user-approval'` 并产出 `tool-approval-request` / `tool-approval-response` 消息段。 | ① **调用/绑定级覆盖定义级**的配置优先级；② 冻结 `validated_args`（校验归一化后的最终参数）而非原始字符串；③ 明确将批准与拒绝映射为结构化消息协议。 | 不照搬 Vercel 将审批请求/响应直接作为裸消息段暴露给前端拼装再回传（必须由服务端数据库持有权威检查点）。 | [PydanticAI Docs](https://ai.pydantic.dev) / [Vercel AI SDK](https://ai-sdk.dev) |
| 8 | **OAuth 2.0 / OIDC CIBA & A2A (`input-required` / `auth-required`)**（标准规范，2026-12-25 检索） | CIBA 解耦了消费设备（Agent）与认证设备（用户终端），通过带外通道展示绑定交易详情（`binding_message`）供用户确认；A2A 规范定义 `input-required` 与 `auth-required` 暂停态。 | ① 参数绑定的带外确认（用户看到的详情与实际执行参数哈希绑定）；② 与 `core-ai` 现有 A2A `TaskState.INPUT_REQUIRED` / `AUTH_REQUIRED` 语义对齐，便于 P1 统一。 | P0 不引入完整 OIDC CIBA IdP 基础设施，采用轻量自包含的能力令牌 + 既有认证体系。 | [OpenID CIBA](https://openid.net/specs/openid-client-initiated-backchannel-authentication-core-1_0.html) |
| 9 | **W3C TAG — *Good Practices for Capability URLs***（标准规范，2026-12-25 检索） | 能力型 URL 存在 Referrer 泄露、代理/服务端访问日志泄露、浏览器历史残留三大风险；规范要求：① 响应头强制 `Referrer-Policy: no-referrer`；② 服务端**只存令牌哈希**（SHA-256），绝不存明文；③ 高敏操作强制**单次使用**；④ 页面加载后立即用 `history.replaceState` 清洗地址栏；⑤ 状态变更禁止使用 `GET`。 | **全部直接落入 §5.9 安全设计**：256-bit 高熵令牌、SHA-256 落库哈希、纯 Fragment `#t=`（绝不入 URL Query）、`POST .../preview` 只读预览 + `POST .../decision` Body 单次消费、`no-referrer` + `no-store` + 前端 URL 清洗。 | 不采用把令牌放进 URL Query 或 Path 段提交（彻底杜绝代理/访问日志泄露）。 | [W3C Capability URLs](https://www.w3.org/TR/capability-urls/) |
| 10 | **本仓先例：Transactional Outbox & `design-agent-event-subscription.md`**（内部设计文档，2026-12-25 核实） | `AgentRunLifecycleTransitions` 在同一数据库事务中更新 `app.agent_runs` 与写入 `app.event_log`；`EventCatalog` 已预注册 `agent.run.waiting_for_input`（白名单过滤字段 `waitingKind`）；`AsyncInvocationWorker` 已实现 `FOR UPDATE SKIP LOCKED` + 60s 租约 + Epoch 防脑裂；`FileService` 已有 32 字节 `SecureRandom` Base64URL 分享令牌先例。 | 复用事务性事件写入、`EventCatalog` 现有事件类型与过滤字段、PostgreSQL 租约认领模式；规避 `FileService` 明文存 `share_token` 的短板（审批令牌独立建表哈希落库）。 | 绝不把原始能力令牌放进 `app.event_log.payload`（会落明文库且被 `EventTriggerPrompt` 注入下游 LLM 上下文）。 | [design-agent-event-subscription.md](file:///D:/core-ai/docs/cn/design-agent-event-subscription.md) |

### 2.2 反方证据：何时这套机制反而劣于现状

在决定推广范围与默认配置时，必须直面以下反方证据，避免“一刀切”开审批导致系统退化：

1. **审批疲劳与自动化偏见（Approval Fatigue & Automation Bias）**：学术与企业安全研究（见 §3 `Bias in the Loop` 与 `Overwhelming HITL`）表明，如果对高频、低风险的只读工具（如查询、搜索、读文件）开启人工审批，审批人会迅速产生习惯性麻木（Rubber-Stamping），不看参数直接点“同意”，反而使高危调用混在噪声中被盲批，安全性**低于**“只对高危写操作精确设门”。因此：**默认策略必须是 `AUTO`，仅对高风险/外部副作用操作显式开启 `REQUIRE_APPROVAL`**。
2. **同步短链路延迟与调用方超时**：现有同步 `POST /api/agents/:id/call` 面向秒级～分钟级返回结果的业务集成；引入异步人工审批后，单次调用墙钟时间从秒级拉长到分钟/小时级，若调用方未适配 `WAITING_APPROVAL` 状态会导致链路中断。
3. **批处理、定时调度与离线评测场景**：定时任务（`TriggerType.SCHEDULE`）和自动评测（`EvalAgentRunGateway`）在无人值守环境下运行，对必经工具配置人工审批只会导致任务批量超时堆积。
4. **状态序列化、沙箱重建与运维成本**：相比无状态 auto-approval 跑完即毁，持久检查点（含 Harness 快照）增加了存储体积、版本兼容维护成本，以及暂停期间非持久化临时沙箱文件丢失的语义约束（见 §5.12.2 / R-05）。
5. **只靠人工审批不能替代后端最小权限**：人工审批是“意图确认门”，不能替代下游 API 自身的鉴权与配额校验。

---

## 3. 学界论文与研究报告调研

### 3.1 文献对照表

| 文献 | 证据类型 / 核实程度 | 核心结论 | 对本设计的架构含义 |
|---|---|---|---|
| **Norm Hardy**, *The Confused Deputy: (or why capabilities might have been invented)*, ACM SIGOPS Operating Systems Review 22(4), 1988 | 同行评审经典论文（领域公认经典 + 检索摘要核实） | 拥有合法高权限的程序（Deputy）若未将调用者的意图/权限与自身执行能力解耦，会被低权限输入诱导滥用其权限；能力（Capability）将对象标识与授权凭据合一以消除越权。 | ① Agent 本身就是持有 API/MCP 凭据的“困惑代理人”；② 审批 URL 采用**能力模型（绑定具体 `approvalId` + `argsSha256` + 单次令牌）**，杜绝前端任意传 `runId/callId` 越权授权。 |
| **Debenedetti et al.** (Google / DeepMind / ETH Zurich), *CaMeL: Defeating Prompt Injections by Design*, `arXiv:2503.18813` (2025) | 预印本（检索摘要核实，未逐页读全文） | 即使底层 LLM 易受提示注入攻击，系统层仍可通过分离控制流与数据流、基于能力的安全策略在工具调用边界做确定性防御。 | 审批门必须做在 **Java 运行时控制面**，且授权令牌与审批决策流绝不进入 LLM 数据面。 |
| **Shi et al.** (UC Berkeley 等), *Progent: Programmable Privilege Control for LLM Agents*, `arXiv:2504.11703` (2025) | 预印本（检索摘要核实，未逐页读全文） | 针对 LLM Agent 过度授权与间接提示注入风险，在工具调用运行时强制执行细粒度确定性权限策略，在安全与可用性间取得平衡。 | 支撑将策略落点放在**单个 Agent 的具体 `ToolRef` 绑定**上，并为未来 P2 参数条件策略预留 `ToolApprovalPolicy` SPI。 |
| **Anonymous / Authors**, *Capability Gates Are Not Authorization: Confused-Deputy Failures in LLM Agent Frameworks* (`SCOPEGATE`), `arXiv:2606.28679` (2026) | 预印本（检索摘要核实，未逐页读全文） | 仅控制“模型能看到哪些工具”不足以防困惑代理人，必须对**具体工具调用及其实参值**实施 Fail-Closed 的逐次授权与幂等控制。 | 直接验证本设计的三个硬约束：① 审批必须绑定**具体单次调用的冻结最终实参摘要（`args_sha256`）**；② 策略判定与崩溃恢复默认 **Fail-Closed**；③ 每次批准对应单次幂等执行。 |
| **Authors**, *Bias in the Loop: How Humans Evaluate AI-Generated Suggestions*, `arXiv:2509.08514` (2025) | 预印本（检索摘要核实，未读全文） | 过度要求人类手动核查 AI 建议会增加认知负荷并诱发自动化偏见与盲批。 | 审批页必须高信噪比呈现冻结最终参数，且默认 `AUTO` 避免高频骚扰。 |
| **Mitchell et al.**, *AI Agents Push Humans Out of the Loop*, NeurIPS 2026 Position Paper / arXiv | 预印本/立场论文（检索摘要核实，arXiv 编号未在摘要中直接给出，记入未核实） | 长期依赖自动化 Agent 会削弱人类监督能力，粗糙的 HITL 往往沦为形式主义。 | 人工审批必须结合明确 TTL、冻结参数摘要与不可变审计复盘。 |
| **OWASP GenAI Security Project**, *OWASP Top 10 for Agentic Applications* (ASI02 Tool Misuse / ASI03 Identity & Privilege Abuse) | 行业安全规范（2026-12-25 检索核实） | 建议采用循环内**逐动作授权（per-action authorization）**与来源校验，防止跨 Agent 信任滥用。 | 支撑本设计禁止对 Subagent 静默跳过审批（修复现有 `ServerPermissionLifecycle.java:180` 隐患），并要求校验审批人归属。 |

### 3.2 未核实 / 未获取全文项（学术部分）

- 上述 `arXiv:2503.18813`、`arXiv:2504.11703`、`arXiv:2606.28679`、`arXiv:2509.08514` 及 *A Survey on Autonomy-Induced Security Risks in Large Model-Based Agents* 均仅核实了公开摘要与检索结果，**未下载并逐页核验 PDF 正文与实验表格**，仅采纳定性架构结论。
- *AI Agents Push Humans Out of the Loop* 未核实到精确 arXiv ID 与出版页码，仅作定性反方观点参考。

---

## 4. 结合 core-ai 当前架构的多方案对比

### 4.1 已核实源码事实与架构约束（基线）

以下全部文件路径与 1-indexed 行号均于 2026-12-25 重读仓库源码逐条机核：

#### 4.1.1 为什么 `core-ai-server` 当前处处都是“自动审批”

| 位置 | 已核实源码事实 | 现状影响 |
|---|---|---|
| `core-ai/src/main/java/ai/core/tool/ToolCall.java:47,111-113` & `core-ai-server/src/main/java/ai/core/server/tool/InternalApiToolLoader.java:302` | `ToolCall` 已有遗留字段 `Boolean needAuth`，且 `InternalApiToolLoader.toToolCall` 已把 `ApiDefinition.Operation.needAuth` 赋给 `.needAuth(operation.needAuth)`。 | 工具定义侧虽有 `needAuth` 标记，但运行时被完全短路。 |
| `core-ai/src/main/java/ai/core/tool/ToolExecutor.java:167-171,237-241` & `core-ai/src/main/java/ai/core/agent/Agent.java:120-122` | `ToolExecutor.validate`（`:237-241`）检查 `if (!useSandbox && !authenticated && Boolean.TRUE.equals(tool.isNeedAuth()))`，命中后设置 `NodeStatus.WAITING_FOR_USER_INPUT` 并返回 `ToolCallResult.failed(...)`；`Agent.doExecute`（`:120-122`）用 `Prompts.CONFIRMATION_PROMPT` 粗粒度置 `authenticated = true`。 | 该遗留机制① `authenticated` 为整 Agent 粗粒度开关；② 返回 `FAILED` 而非干净退出循环；③ `useSandbox` 直接绕过。**不可复用为新审批门**（见 §5.3.5）。 |
| `core-ai-server/src/main/java/ai/core/server/run/AgentRunBuilder.java:188` & `core-ai/src/main/java/ai/core/session/InProcessAgentSession.java:139` | 两条路径均硬编码 `agent.setAuthenticated(true);`。 | 彻底关闭了遗留 `needAuth` 检查。 |
| `core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java:173,213` & `core-ai-server/src/main/java/ai/core/server/session/SessionRebuildManager.java:360` & `core-ai/src/main/java/ai/core/session/ServerPermissionLifecycle.java:178-188` | 创建与重建会话均硬编码 `new InProcessAgentSession(..., true /* autoApproveAll */, ...)`；`ServerPermissionLifecycle.shouldSkipApproval`（`:178-180`）在 `autoApproveAll == true` 或 `executionContext.isSubagent()` 时直接 `return true`。 | 会话侧审批形同虚设；且即便关闭 `autoApproveAll`，`PermissionGate.waitForApproval(callId, 300_000, token)`（`PermissionGate.java:27-57`）也是**进程内内存 `CompletableFuture` 阻塞线程 5 分钟**，不支持重启与跨 Pod。 |

#### 4.1.2 核心执行路径全盘点（6 条路径）

| # | 执行路径 | 关键类与实测行号 | 当前形态与审批现状 | 本设计覆盖策略 |
|---|---|---|---|---|
| **P1** | **异步 / 同步 `AgentRun`（主路径：`trigger` / `call` / `schedule` / `webhook` / `subscription`）** | `AgentRunService.java:78-241` → `AgentRunner.java:122-289` → `AgentRunBuilder.java:162-189` | 内存线程池 `RunConcurrencyExecutor` 执行；`ExecutionContext.sessionId = "run:" + runId`、`WaitCapability.DISABLED`；无审批 lifecycle；`awaitRun` 最多等 600s（`AgentRunService.java:49,211-237`）；**无 run 级 SSE 端点**（`AgentRunWebService.java:23-57`）。 | **P0 核心支持**（持久审批 + 完整检查点 + 跨 Pod 可认领恢复 Job）。 |
| **P2** | **耐久多 Pod 异步 Worker（`/api/async/v1/*` & Kafka）** | `AsyncInvocationService.java:63-162` → `AsyncInvocationWorker.java:172-265` → `AgentRunExecutionCore.java:100-285` → `AsyncInvocationFinalizer.java:74-114` | PostgreSQL `FOR UPDATE SKIP LOCKED` 认领 + 60s 租约 + Epoch；`AgentRunExecutionCore` 返回 `SUCCEEDED/FAILED/TIMED_OUT/CANCELLED`；`AsyncLeaseReaperJob` 回收过期租约；`PgAsyncInvocationStore.finalizeWithEpoch`（`:256`）清空 `dispatch_payload`。 | **P0 核心支持**（`ExecutionOutcome` 与 `AsyncInvocationStatus` 新增 `WAITING_APPROVAL`、保留 `dispatch_payload` 并释放租约、扩展 `cancelInvocation` 与 `deadline_at` 顺延，授权后翻回 `QUEUED` 由任意 Pod 恢复）。 |
| **P3** | **交互会话（Chat UI / Desktop 服务端会话）** | `AgentSessionManager.java:173,213,231-258,368-396` → `SessionRebuildManager.java:264-370` → `InProcessAgentSession.java:116-148,220-455`；`SessionCommandQueue.java:24-160`；`ServerPermissionLifecycle.java:128-188`；`PermissionGate.java:27-57`；`AgentSessionWebServiceImpl.java:68-86,203-210`；`InProcessCommandHandler.java:166-273`；`TurnStateRegistry.java:56-120`；`SessionOwnershipRegistry.java:36-85` | 当前硬编码 `autoApproveAll=true`；`ServerPermissionLifecycle` + `PermissionGate` 内存阻塞 300s，重启/驱逐即丢现场；`SessionState.AgentConfigSnapshot.tools`（`SessionState.java:69`）已持久化 `ToolRef` 快照，支持跨 Pod 重建。 | **P0 核心支持（Q4 已拍板）**：接入统一 host-agnostic 审批服务（`host_type='SESSION'`），非阻塞退出 turn 释放线程与 `TurnStateRegistry`，支持数天空闲驱逐后跨 Pod 重建恢复，通过 `CommandMode.APPROVAL_RESUME` 续跑并流式推送 SSE。 |
| **P4** | **A2A / AgentHub（基于 `InProcessAgentSession`）** | `ServerA2AService.java:186-296`；`ServerA2AEventAdapter.java:26-85`；`A2AEventAdapter.java:78-86`；`AgentHubService.java:155-260`；（另 `core-ai` 内嵌无 server 版 `A2ARunManager.java:186-254`） | `ServerA2AService` 底层直接复用 `InProcessAgentSession`；`A2AEventAdapter.onToolApprovalRequest` 已映射 `TaskState.INPUT_REQUIRED` 并落 `A2ATaskRegistry`，但底层仍被 `PermissionGate` 阻塞 300s；`resumeLocalTask` 走内存 `approveToolCall`。 | **P0 核心支持（Q4 已拍板）**：随 `InProcessAgentSession` 切非阻塞持久审批；`INPUT_REQUIRED` metadata 附 `approval_id` + `approval_page_url`；`ServerA2AService.resumeLocalTask` 与统一 Web/API 审批共享同一数据库 CAS（零脑裂）。（独立无 server 的 `A2ARunManager` 自动继承 `core-ai` 底层原语。） |
| **P5** | **Workflow 节点（`AGENT` 节点 vs 直接工具节点）** | `AgentExecutor.java:60-81`；`StoreAgentRunGateway.java:42,107-125`；`NodeOutcome.java:64-68`；`StoreWorkflowJournal.java:91-96`；`WorkflowAdvancer.java:181-183`；`WorkflowRunner.java:214-252,293-318`；`WorkflowRunService.java:43-55,263-299`；`ApiToolExecutor.java:1-68`；`McpToolExecutor.java:1-54` | `AgentExecutor` 启动解耦子 `AgentRun`；Workflow 引擎**已原生支持 `NodeOutcome.Suspended(childRunId)`**（`NodeOutcome.java:64-68` → `StoreWorkflowJournal:91-96` 将节点置 `WAITING` → 父 Workflow 自动 `PAUSED` 零线程占用，且 `WorkflowRunner.wakeParent:214-243` 已有子 Run 终结自动唤醒先例）。而 `ApiToolExecutor`/`McpToolExecutor` 是静态编排节点，不走 Agent `ToolRef` 且已有 `HUMAN_INPUT`。 | **Workflow `AGENT` 节点纳入 P0 核心支持（Q4 已拍板，取代原 D19 阻断）**：子 `AgentRun` 进 `WAITING_APPROVAL` 时返回 `NodeOutcome.Suspended(childRunId)` 暂停父 Workflow；子 Run 终结后由 `WorkflowRunner.wakeParentFromAgentRun` 自动唤醒父 Workflow；父取消级联取消子 Run。**Workflow 直接工具节点（`ApiToolExecutor`/`McpToolExecutor`）保持非目标**。 |
| **P6** | **自动评测（Evaluation）** | `EvalAgentRunGateway.java:42-70` → `AgentRunner.runAs` | 无人值守批量执行，`EvalMockToolProvider` 替换工具注册表或真实调用；`poll` 只认终态。 | **P0 显式防护**：评测上下文（`__eval_mode=true`）禁止挂起阻塞评测队列，默认返回结构化拒绝（或按 eval 配置模拟决策）。 |
| **P7** | **Subagent（内联 `SubAgentToolCall` vs 派单 `DispatchSubAgentToolCall`）** | `SubAgentToolCall.java:89-240`；`SubAgentAssembler.java:128-199`；`AgentRunBuilder.java:272-279`；`ServerPermissionLifecycle.java:180` | 派单模式新建独立 `AgentRun`；内联模式同步嵌套在父 Agent 单次工具调用栈内；现有 `ServerPermissionLifecycle.java:180` 对 `isSubagent()` 直接放行存在困惑代理人漏洞。 | 派单模式天然随 P0 生效；**内联模式 P0 彻底移除 `isSubagent()` 静默放行，`SubAgentToolCall.getAgentResult:217` 拦截 `WAITING_FOR_USER_APPROVAL` 返回明确 Fail-Closed 错误（外部端点 0 调用）**；P1/P2 再评估嵌套检查点栈上浮（见 §5.12.5 / D15）。 |

#### 4.1.3 核实到的关键底座与约束

1. **Agent 完整消息序列化存在，但不含 Harness 状态**：`AgentPersistence.java:36-75` 与 `Node.restorePersistedState`（`Node.java:392-394`）→ `NodeMessages.restore`（`NodeMessages.java:81-97`）完整序列化/反序列化 `messages/history/status`（`Message.java:53-70`）。**两个必须规避的坑**：① `Agent.buildUserQueryToMessage` → `removeLastAssistantToolCallMessageIfNotToolResult`（`Agent.java:240-250`）会追加新 `USER` 消息并删掉末尾悬空 `ASSISTANT(tool_calls)`，因此恢复**严禁**走 `agent.run(query)` 或 `AgentRunTracer.runAgentWithTrace`；② `AgentPersistenceDomain` 不含 `RunHarnessState`（`RunHarnessState.java:56-65`）、`AgentCompletionGuardRunner`（`AgentCompletionGuardRunner.java:24-51`）、`TodoStateTracker`（`TodoStateTracker.java:132-160`）与 `RunBudget`（`RunBudget.java:39-57`），必须在检查点单独快照并在恢复时 Seed（详见 §5.3.4 / R-01）。
2. **`PgAgentRunStore` 与 `AgentRunService.isUnfinished` 的状态守卫**：`PgAgentRunStore.java:132-238` 的 `*IfUnfinished` 均写死 `WHERE status IN ('RUNNING', 'PENDING')`；`AgentRunService.isUnfinished`（`:239-241`）同时被 `awaitRun`（`:217`）与 `stopByTrace`（`:297`）共用——必须拆分谓词并按转移矩阵精准定义每条 SQL 的合法源状态（详见 §5.6.3 / R-06 / R-07）。
3. **MCP 工具命名与合并**：`ToolRefResolutionService.java:226,238,316-360` 会把同一 MCP Server 的多个 `ToolRef` 合并为一个 `McpToolProvider`；`McpToolCall.java:17-27` 仅有 `getServerLabel()`（显示名）和 package-private `serverName`（即 `McpToolProvider` 的 `lookupKey`，同时经 `McpToolCalls.java:61` 写入 `namespace`）。必须显式暴露 `McpToolCall.getServerName()` 并以 `lookupKey` 稳定匹配（详见 §5.4.2 / R-04）。
4. **事件系统与安全边界**：`EventTypes.java:13` 与 `EventCatalog.java:20,37-39` 已注册 `agent.run.waiting_for_input`（过滤字段 `waitingKind`，发射者 `AgentRunLifecycleTransitions`）。`EventTriggerPrompt.extractGenericUntrustedContent`（`EventTriggerPrompt.java:168-181`）会把 payload 除 `transcript`/`errorStack` 外的所有字段序列化进下游订阅方 LLM 的 Prompt，因此 `app.event_log.payload` **绝不能含明文令牌**。
5. **认证与双通道天然隔离底座（Q2 核实）**：`AuthInterceptor.java:96-114` 优先调用 `sessionIdentity.getUserIdentityOrNull()`（`SessionIdentity.java:47-55`），命中浏览器登录态即写入 `AuthContext.USER_ID_KEY` 与 **`AuthContext.HUMAN_SESSION_KEY = Boolean.TRUE`**（`:101-103`）；未命中时回落至 `RequestAuthenticator`（`:109`，`ctk_`/`cmk_`/`coreai_`/`cai_` + `X-Subuser-Id` 业务服务 API Key 认证）。由于 Q2 强制人类审批必须登录，**审批 API 无需加入 `AuthInterceptor.isPublicPath` 白名单**，直接受 `AuthInterceptor` 统一保护，并可通过 `HUMAN_SESSION_KEY` 精确区分「人类登录通道 A」与「业务服务 API Key 通道 B」！
6. **core-ng 框架硬约束**：实体/DTO 禁 `Object` 与基本类型；默认值字段加 `@NotNull`；DB 枚举 `@DBEnumValue` 与 View 枚举 `@Property` 互斥；Flyway 最新 `V82`，新迁移用 `V83`；`ServerApp.java` `bind(X)` 立即解析 `@Inject`，依赖顺序必须严格满足。

---

### 4.2 候选方案详细设计对比

#### 方案 A（最便宜候选）：复用 `PermissionGate` 内存阻塞 + `ServerPermissionLifecycle`

- **做法**：在 `AgentRunBuilder` 挂 `ServerPermissionLifecycle` 与内存 `PermissionGate`，工作线程调用 `waitForApproval` 同步阻塞；审批请求经 `RpcClient` 路由回原 Pod 唤醒。
- **持久化什么**：仅可选写审计日志；`Agent` 状态、消息与调用栈全在原 Pod JVM 堆内存。
- **怎么匹配/判定**：按 `callId` 查原 Pod 内存 `ConcurrentHashMap`。
- **失败怎么办**：原 Pod 重启/发布/OOM 即全丢；长等待占死 10 个并发槽导致全服拒绝服务（`CapacityExceededException`）。
- **成本**：~2–3 人日，架构风险极高。
- **结论**：**否决**（违背 N3 释放线程与 N6 跨 Pod/重启安全）。

#### 方案 B：复用 A2A `INPUT_REQUIRED` / `ServerA2AService` 会话层审批

- **做法**：把带审批工具的 Agent 统一切到 `ServerA2AService` / `InProcessAgentSession`，复用 `A2AEventAdapter.onToolApprovalRequest` 返回 `TaskState.INPUT_REQUIRED`。
- **持久化什么**：仅 A2A 快照与聊天纯文本历史；等待门底层仍是内存 `PermissionGate` 阻塞。
- **怎么匹配/判定**：依赖 `A2ATaskRegistry` 路由回会话 owner Pod。
- **失败怎么办**：重启丢现场；异步 `AgentRunner` 与 `AsyncInvocationWorker` 完全不走会话层。
- **成本**：中等改造但治标不治本。
- **结论**：**否决**（A2A 协议语义留 P1 对齐）。

#### 方案 C：无状态事件 + 新建续跑 `AgentRun`（不存检查点，拼 Prompt 续跑）

- **做法**：拦截后挂起或结束原 Run，授权后后台调工具并把“旧对话+结果”拼成新 Prompt 新建子 `AgentRun`。
- **持久化什么**：`app.tool_approvals` + 已有 `transcript`。
- **怎么匹配/判定**：按 `approvalId` 查库，新建 Run 续跑。
- **失败怎么办**：丢失精确 `ASSISTANT(tool_calls)` / `TOOL(tool_call_id)` / `reasoning_content` / Harness 证据与预算状态；单轮多工具无法续跑；`runId` 断裂破坏调用方追踪。
- **成本**：中等但协议保真度与关联成本差。
- **结论**：**否决**。

#### 方案 D（推荐方案，v0.4 升级为 host-agnostic 通用底座）：`core-ai-server` 通用持久审批底座 + 宿主适配器（Run / AsyncWorker / Session / A2A / Workflow AGENT 全 P0）+ 强制登录双通道与无密钥固定审批页 URL

- **做法**：
  1. **`core-ai` 层（宿主无关）**：新增 `ToolCallResult.Status.WAIT_USER_APPROVAL`、`NodeStatus.WAITING_FOR_USER_APPROVAL`、`ToolApprovalPolicy`、`AgentHarnessSnapshot`、`ToolApprovalPauseHandler` 与 `Agent.resumeFromApproval(...)`；拦截点位于最终参数归一化+必填校验之后、外部调用之前，主循环立即退出且不伪造 `TOOL` 消息。
  2. **`core-ai-server` 通用持久层与控制面（V83，宿主无关）**：新建 `app.tool_approvals`（以 `(host_type, host_id)` 为宿主抽象，支持 `AGENT_RUN` / `SESSION`，`run_id` 与 `session_id` 按宿主可空；冻结最终参数 `canonical_args_json`、`args_sha256`、`expected_approver_id NOT NULL`、`wait_expires_at` 默认 `NULL` 无限期等待）、`app.tool_approval_tokens`（1:N 短时能力令牌哈希表，默认 24h，过期不杀任务）、`app.tool_approval_checkpoints`（主键 `(host_type, host_id)`，完整 `AgentPersistenceDomain` + `AgentHarnessSnapshot` + 冻结配置快照 + 跨 Pod 恢复租约/Epoch）；统一 `ToolApprovalService` 与 `ApprovalResumeDispatcher`。
  3. **全宿主适配器（P0 全量落地）**：
     - **`AgentRun` / `AsyncInvocation` 宿主**：同 `runId` 原地恢复（`WAITING_APPROVAL → RUNNING → COMPLETED`）；`AsyncInvocation` 保留 `dispatch_payload` 并顺延 `deadline_at`；经 `AgentRunTracer.resumeAgentWithTrace`（OTel Span Link）执行；
     - **聊天会话 `InProcessAgentSession` & A2A/AgentHub 宿主**：非阻塞退出 turn 释放线程与 `TurnStateRegistry`（`SessionStatus.WAITING_APPROVAL` / A2A `TaskState.INPUT_REQUIRED`），支持空闲驱逐后由任意 Pod 经 `SessionRebuildManager` 重建并借 `CommandMode.APPROVAL_RESUME` 续跑；A2A `resumeLocalTask` 与 Web 审批共享同一数据库 CAS；
     - **Workflow `AGENT` 节点**：子 `AgentRun` 挂起时 `AgentExecutor` 返回原生 `NodeOutcome.Suspended(childRunId)` 令父 Workflow 进入 `PAUSED`（零线程占用），子 Run 终结后由 `WorkflowRunner.wakeParentFromAgentRun` 自动唤醒父 Workflow；
     - **内联 Subagent**：彻底移除 `ServerPermissionLifecycle.java:180` 静默放行，P0 于 `SubAgentToolCall.getAgentResult:217` Fail-Closed 阻断。
  4. **强制登录双通道与无密钥事件 URL（Q2/Q8 已拍板）**：所有审批 API 均在 `AuthInterceptor` 下认证（无免登录公开审批）；等待事件直接携带无密钥固定审批页 URL `approvalPageUrl`（`{publicUrl}/approvals/{approvalId}`），点开必须经 `SessionIdentity` 登录且等于发起人本人；同步 `call` 与 `/auth-url` 按需签发的 `#t=` 能力链接作为防伪/参数绑定快捷入口（点开同样必须登录且本人）；业务服务走独立 API Key 认证 + `ownsApiUser` 归属校验。
- **持久化什么**：宿主无关审批单 + 1:N 短时能力令牌哈希 + 宿主无关完整对话/Harness 检查点 + 无密钥事件（含 `approvalPageUrl`）。
- **怎么匹配/判定**：PostgreSQL 严格全局锁序 + 单行原子 CAS + Lease/Epoch，无单点内存状态。
- **失败怎么办**：工具执行前崩溃可安全重试；工具执行中崩溃 fail-closed 置 `EXECUTION_UNKNOWN` 绝不重放外部副作用；过期/取消与认领互斥；令牌过期返 `410 TOKEN_EXPIRED` 且不杀长任务。
- **成本**：P0 约 18–24 人日（因 Q4 纳入 Session/A2A/Workflow 全宿主闭环），无重型外部中间件引入。
- **结论**：**推荐**。

### 4.3 方案对比总览

| 维度 | 方案 A（内存阻塞） | 方案 B（复用 A2A 会话） | 方案 C（新建续跑 Run） | **方案 D（推荐：host-agnostic 通用审批底座 + 全宿主适配器）** |
|---|---|---|---|---|
| 释放执行线程/槽位 | 否（阻塞占槽） | 否（底层仍阻塞） | 是 | **是（全宿主立即退出释放）** |
| Pod 重启 / 跨 Pod 恢复 | 不可用 | 不可用 | 支持 | **原生支持（DB 共同 CAS + 租约认领 + 会话跨 Pod 重建）** |
| 覆盖 Run / AsyncWorker / Session / A2A / Workflow AGENT | 不可靠 | 仅会话内存 | 断裂且不含会话 | **P0 全宿主原生覆盖（同 runId / 同 sessionId / Workflow PAUSED）** |
| LLM 协议与 Harness 状态保真 | 保真 | 仅内存保真 | 严重失真 | **100% 保真（`AgentPersistence` + `AgentHarnessSnapshot`）** |
| 身份防越权与参数防篡改 | 弱 | 弱 | 弱 | **强（强制登录且本人 / API Key 归属 + 最终规范 JSON `args_sha256`）** |
| 长任务离线数天容灾与清理安全 | 不可用 | 不可用 | 中 | **强（等待寿命与令牌 TTL 解耦 + 零持有 + 离线收件箱 + 清理红线）** |
| 外部依赖增量 | 无 | 无 | 无 | **无（仅 PostgreSQL 3 张宿主无关新表）** |
| 综合结论 | **否决** | **否决** | **否决** | **推荐采用** |

---

## 5. 推荐方案详细技术设计（方案 D）

### 5.1 总体架构与职责分层（host-agnostic 通用能力架构）

```mermaid
flowchart TB
    subgraph Config["配置面 (AgentEditor / AgentDefinitionService / Session loadTools)"]
        UI["AgentEditor UI<br/>ToolRef 审批开关"] --> API_DEF["AgentDefinition / AgentPublishedConfig / SessionState<br/>ToolRef.approvalMode"]
    end

    subgraph Core["core-ai 宿主无关原语 (无 Server / DB 依赖)"]
        POLICY["ToolApprovalPolicy<br/>策略解析与 Fail-Closed 匹配"]
        ORCH["ToolOrchestration / ToolExecutor<br/>最终参数冻结 + 审批门拦截 + 无伪造 TOOL 消息"]
        RESULT["ToolCallResult.WAIT_USER_APPROVAL<br/>+ AgentPauseState + AgentHarnessSnapshot"]
        LOOP["Agent.runTurnsLoop / resumeFromApproval<br/>退出循环 & Seed 恢复续跑"]
        PERSIST["AgentPersistence<br/>完整 Message/History 编解码"]
        ORCH --> POLICY
        ORCH --> RESULT --> LOOP
        LOOP <--> PERSIST
    end

    subgraph ApprovalCore["core-ai-server 通用审批底座 (host-agnostic)"]
        APPROVAL_SVC["ToolApprovalService<br/>暂停建单 / 强制鉴权决策 / 多令牌签发与吊销 / 离线收件箱"]
        DISPATCHER["ApprovalResumeDispatcher<br/>跨 Pod 统一锁序 + 共同 CAS 认领 + 按 host_type 分派"]
        CLEANUP["ToolApprovalExpiryJob / ToolApprovalCleanupJob<br/>仅处理显式超时 & 终态清理(红线禁删 PENDING)"]
        DB[("PostgreSQL (V83 host-agnostic)<br/>app.tool_approvals (host_type, host_id)<br/>app.tool_approval_tokens<br/>app.tool_approval_checkpoints (host_type, host_id)")]
        APPROVAL_SVC --> DB
        DISPATCHER --> DB
        CLEANUP --> DB
    end

    subgraph Hosts["宿主适配器 (Host Adapters — P0 全覆盖)"]
        H_RUN["AgentRunHostAdapter<br/>AgentRunner + AgentRunTracer.resumeAgentWithTrace"]
        H_ASYNC["AsyncInvocationHostAdapter<br/>AsyncInvocationWorker + AgentRunExecutionCore"]
        H_SESS["SessionHostAdapter<br/>InProcessAgentSession + SessionRebuildManager<br/>+ ServerA2AService / AgentHub"]
        H_WF["WorkflowAgentNodeHook<br/>AgentExecutor(NodeOutcome.Suspended)<br/>+ WorkflowRunner.wakeParentFromAgentRun"]
        H_RUN --> LOOP
        H_ASYNC --> LOOP
        H_SESS --> LOOP
        H_WF --> H_RUN
        H_RUN --> APPROVAL_SVC
        H_ASYNC --> APPROVAL_SVC
        H_SESS --> APPROVAL_SVC
        DISPATCHER --> H_RUN
        DISPATCHER --> H_SESS
    end

    subgraph Channels["三模式强制认证入口 (均经 AuthInterceptor, 零匿名审批 / 零旁路 resume)"]
        CH_A["通道 A: 平台人类发起人登录态 (SessionIdentity + HUMAN_SESSION_KEY)<br/>固定审批页 /approvals/:id | 离线收件箱 GET /api/approvals<br/>| #t= 快捷能力链 (仍强制登录且本人) | 聊天内审批卡片"]
        CH_B1["通道 B1: 业务服务内部审批流 / A2A (API Key + ownsApiUser)<br/>POST /api/approvals/:id/decision | A2A send(taskId, approve/deny)"]
        CH_B2["通道 B2: 业务侧委托授权 (如商家授权, v0.5)<br/>商家在业务系统同意(不登录 core-ai, 不用 #t=)<br/>-> 业务服务凭 API Key 调 decision=APPROVE + external_ref"]
        CH_A --> APPROVAL_SVC
        CH_B1 --> APPROVAL_SVC
        CH_B2 --> APPROVAL_SVC
    end
```

#### 端到端暂停—强制登录授权—全宿主恢复时序

```mermaid
sequenceDiagram
    autonumber
    participant Caller as 调用方 (call / trigger / Chat UI / A2A / Workflow)
    participant PodA as Pod A (任意宿主: Run / AsyncWorker / Session)
    participant Agent as core-ai Agent
    participant DB as PostgreSQL (host-agnostic)
    participant User as 发起人 (浏览器) / 业务服务 (API Key)
    participant PodB as Pod B (ToolApprovalWebService + AuthInterceptor)
    participant PodC as Pod C (ApprovalResumeDispatcher / AsyncWorker)
    participant Tool as 外部 API / MCP

    Caller->>PodA: 发起执行 (AgentRun / Session Turn / A2A / Workflow AGENT)
    PodA->>Agent: run(input)
    Agent->>Agent: ToolExecutor 注入变量+归一化+必填校验 -> 命中 REQUIRE_APPROVAL
    Agent-->>PodA: 返回 WAIT_USER_APPROVAL + AgentPauseState + AgentHarnessSnapshot (未调 Tool, 无伪造 TOOL 消息)
    PodA->>DB: 单事务(全局锁序): 写 tool_approvals(host_type, host_id, expected_approver_id, wait_expires_at 默认 NULL) + tool_approval_checkpoints + 宿主等待态 + 事件(带无密钥 approvalPageUrl)
    PodA->>PodA: 释放线程/TurnDriver/租约/timeout/非持久沙箱（等待期零持有）; Workflow AGENT 返回 NodeOutcome.Suspended -> 父 Workflow PAUSED

    alt 同步 call 路径
        PodA-->>Caller: awaitRun 醒来 -> 当场签发 1 枚 24h 令牌 -> 返回 WAITING_APPROVAL + pending_approval(approval_page_url + auth_url#t=...)
    else 异步 / 会话 SSE / A2A / 离线数天后
        Caller->>PodB: 从事件拿到无密钥 approvalPageUrl (/approvals/{id})，或数天后登录后查 GET /api/approvals?status=PENDING
        opt 业务方需要给用户发短时快捷能力链接
            Caller->>PodB: POST /api/approvals/:id/auth-url (API Key / 登录态, 默认 rotate=false 幂等签发 24h 令牌)
            PodB-->>Caller: 返回 {publicUrl}/approvals/{id}#t={rawToken}
        end
    end

    alt 通道 A: 人类用户打开固定页 /approvals/{id} 或快捷链 /approvals/{id}#t=... (Q2 强制登录)
        User->>User: SPA 若检测到 #t= 则读入内存并立即 history.replaceState 清洗地址栏
        User->>PodB: POST /api/approvals/{id}/preview (Body 可选 token)
        PodB->>PodB: AuthInterceptor 调 SessionIdentity.getUserIdentityOrNull()
        alt 未登录
            PodB-->>User: 401 UNAUTHORIZED -> SPA 重定向登录页(相对 returnTo=/approvals/{id}, 不泄 #t=)
        else 已登录但 userId != expected_approver_id
            PodB-->>User: 403 APPROVAL_APPROVER_MISMATCH (即使持有效 #t= 亦拒绝!)
        else 已登录且为发起人本人
            alt 若携带的 #t= 已过期 (如离线超 24h)
                PodB-->>User: 410 TOKEN_EXPIRED (approval_status=PENDING, can_approve_logged_in=true; 绝不杀任务)
                User->>PodB: 固定页直接切为已登录本人视图预览并决策
            else 令牌有效或无令牌固定页
                PodB-->>User: 200 返回权威冻结参数(canonical_args_json)
            end
            User->>PodB: POST /api/approvals/{id}/decision (SessionIdentity 本人 + APPROVE + 可选 token)
        end
    else 通道 B1: 业务服务自有审批流 / A2A reply (API Key 认证, 非匿名)
        User->>PodB: POST /api/approvals/{id}/decision (Bearer API Key + ownsApiUser 校验 + expected_args_sha256; 跨天不依赖旧令牌)
    else 通道 B2: 业务侧委托授权 — 如商家授权 (v0.5, 商家不登录 core-ai 也不用 #t=)
        Note over User: 业务服务监听事件/轮询发现等待 -> 在业务系统给商家发业务授权链接/工单 -> 数小时或数天后商家在业务系统同意或拒绝
        User->>PodB: 业务服务回调 POST /api/approvals/{id}/decision (Bearer API Key + ownsApiUser + APPROVE/REJECT + external_ref="merchant_auth_...")
        Note over PodB,Tool: 平台审批门 CAS 放行并按冻结参数调用业务 api-tool -> 业务 API 自行校验商家授权状态通过后返回结果
    end

    PodB->>DB: 单事务(全局锁序): CAS PENDING->APPROVED, 消费并吊销同单全部令牌, 标记 checkpoint=READY (或 async_invocation=QUEUED)
    PodB-->>User: 200 OK (decision accepted)

    PodC->>DB: 共同 CAS 认领(全局锁序): 校验宿主仍在等待态 + checkpoint READY->CLAIMED(epoch+1, lease)
    PodC->>PodC: 按 host_type 分派适配器 (AgentRun 重注册 / Session 跨 Pod 经 SessionRebuildManager 重建 + CommandMode.APPROVAL_RESUME)
    PodC->>DB: CAS execution_state: NOT_STARTED -> EXECUTING
    PodC->>Agent: 重建 Agent + restorePersistedState + Seed HarnessSnapshot + 注入单次 ApprovedCallReceipt
    PodC->>Agent: agent.resumeFromApproval(...) (AgentRun 走 AgentRunTracer.resumeAgentWithTrace Span Link)
    Agent->>Tool: executeApprovedFrozen (跳过二次注入, 校验 args_sha256, 恰好执行一次)
    Tool-->>Agent: 返回真实结果
    PodC->>DB: 更新 execution_state = EXECUTED
    Agent->>Agent: 回喂真实 TOOL 结果, 继续 runTurnsLoop 调 LLM
    Agent-->>PodC: 返回最终输出 (Session 经 SSE 推流 + 落盘 ChatMessageService + 更新 A2A Task; Workflow 子 Run 终结后调用 wakeParentFromAgentRun 唤醒父 Workflow)
    PodC->>DB: 单事务: 宿主置终态 + checkpoint=COMPLETED + 终态事件
```

### 5.2 概念模型与核心不变量

| 不变量 | 强制定义 |
|---|---|
| **I1（零提前副作用）** | 命中 `REQUIRE_APPROVAL` 的工具在对应 `tool_approvals.status == APPROVED` 且 `execution_state` 由 `NOT_STARTED` CAS 为 `EXECUTING` 之前，外部端点绝不被调用。 |
| **I2（最终实参冻结与不可二次改写）** | 审批单冻结的是完成 `applyContextArguments + normalizeArguments + validate` 之后的最终 `canonical_args_json` 与 `args_sha256`；恢复执行走专有路径跳过二次注入并复核 `SHA256(canonical) == args_sha256`。 |
| **I3（审批单终态唯一）** | 每条 `tool_approvals` 记录只能有唯一一个决策终态：`APPROVED` / `REJECTED` / `EXPIRED` / `CANCELLED`，由数据库按标准锁序执行 `WHERE status = 'PENDING'` CAS 保证。 |
| **I4（令牌不落明文、不进模型、不入 Query）** | 原始能力令牌 `t` 永不落明文库（`app.tool_approval_tokens` 仅存 `SHA-256(t)`）、永不入 URL Query（仅走 `#t=` Fragment 与 `POST` JSON Body）、永不进入 `app.event_log` / `app.async_outbox` / `transcript` / LLM 消息历史 / 日志。 |
| **I5（单次决策消费、预览只读与多令牌共存）** | `POST .../preview` 永不消费令牌；默认多次调用 `/auth-url` 签发独立令牌行互不作废，显式 `rotate=true` 才全量吊销旧令牌；一旦决策/取消（或可选等待超时），同单全部令牌原子失效。 |
| **I6（崩溃不静默重放副作用）** | 一旦 `execution_state` 进入 `EXECUTING`，若执行 Pod 崩溃租约过期，其他 Pod 恢复时禁止再次调用该工具，必须按 `EXECUTION_UNKNOWN` fail-closed 终结 Run。 |
| **I7（配置快照与 Harness 连续性）** | 检查点冻结 `AgentPublishedConfig`、`original_input`、完整 `messages/history` 与 `AgentHarnessSnapshot`（evidence/guard/todo/budget/已耗活跃时间/累计输出），恢复后不受草稿编辑影响，也不重置任何 Harness 防护与配额。 |
| **I8（单次批准作用域受限与无伪造消息）** | 批准仅通过 `ApprovedCallReceipt` 放行精确 `(approvalId, callId, argsSha256)`，绝不放大到全局；暂停退出时 `agent.getMessages()` 末尾绝不写入伪造的 `RoleType.TOOL` 消息。 |
| **I9（单宿主至多一个活跃审批——P0，v0.4 升级宿主无关）** | P0 通过部分唯一索引 `UNIQUE (host_type, host_id) WHERE status = 'PENDING'` 保证同一 `AgentRun` 或同一 `Session` 同时至多 1 条 `PENDING` 审批（但允许同一宿主跨天先后产生多条历史审批单）。 |
| **I10（未配置零开销）** | 当 `ToolApprovalPolicy.isEmpty()` 为真时，跳过所有审批检查与检查点写入，保持现行为 100% 不变。 |
| **I11（审批等待寿命与能力令牌 TTL 严格解耦——v0.3 新增）** | 能力令牌始终有有限 TTL（默认 24h，防长期泄露）；**审批等待默认无限期（`wait_expires_at = NULL`）**，令牌过期仅令该链接返回 `410 TOKEN_EXPIRED`，**绝不改变审批 `PENDING` 状态、绝不杀死任何宿主任务**；发起人或归属业务服务数天后仍可通过固定页/收件箱/API Key 完成授权。 |
| **I12（长任务等待期零持有与清理红线——v0.3 新增，v0.4 扩至全宿主）** | 等待期间零工作线程、零并发槽、零 `TurnDriver`/租约、零 Sandbox Pod 占用（空闲会话允许被 `cleanupIdleSessions` 正常驱逐），且等待墙钟不计入执行超时/`TimeBudget`/`deadline_at`；任何清理任务（`ToolApprovalCleanupJob`、`AgentRunIdempotencyCleanupJob`、`EventCleanupJob`）**绝不可删除或终结 `PENDING` 审批、`WAITING` 检查点及其关联活跃幂等记录**。 |
| **I13（强制身份认证与归属隔离——v0.4 / Q2 已拍板）** | **不存在任何匿名审批路径**。人类通道（无论打开固定页 `/approvals/{id}`、收件箱还是 `#t=` 能力链接）必须经 `AuthInterceptor` → `SessionIdentity.getUserIdentityOrNull()` 登录平台且 `userId == expected_approver_id`（令牌持有本身绝不足以授权；管理员仅可读/取消，默认不可代批）；业务服务通道必须经 API Key 认证且满足 `callerUserId == expected_approver_id || permissionService.ownsApiUser(...)`。 |

---

### 5.3 `core-ai` 底层模型与 SPI

所有底层原语均放在 `core-ai`（包路径 `ai.core.tool.approval` 与现有 `ai.core.tool` / `ai.core.agent`），**不引入任何 `core-ai-server` 或数据库依赖**。

#### 5.3.1 一等结果状态与节点状态

1. **`ToolCallResult.Status`**（[ToolCallResult.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolCallResult.java#L359-L365)）：
   - 新增枚举值：`WAIT_USER_APPROVAL`。
   - 新增工厂方法：`ToolCallResult.waitUserApproval(String callId, String toolName, String canonicalArgsJson, String reason)` 与 `isWaitingUserApproval()`。
   - `toResultForLLM()`（`:328-336`）对 `WAIT_USER_APPROVAL` 仅提供防御性文本（正常流程不会进入 LLM）。
2. **`NodeStatus`**（[NodeStatus.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/NodeStatus.java#L6-L13)）：
   - 新增枚举值：`WAITING_FOR_USER_APPROVAL`（与旧 `WAITING_FOR_USER_INPUT` 彻底隔离，避免触发 `Agent.java:120-122` 的 `Prompts.CONFIRMATION_PROMPT` 逻辑）。
3. **`Node.aroundExecute`**（[Node.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/Node.java#L231-L244)）：
   - 在 `exec.apply(...)` 返回后，若 `getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL`，**跳过 `afterAgentRun` 回调**（避免外部生命周期钩子将暂停误判为完成），改为调用新增的默认空钩子 `afterAgentPaused(this, getExecutionContext())`。

#### 5.3.2 审批策略、最终实参冻结与拦截顺序

```java
// core-ai: ai.core.tool.approval
public enum ToolApprovalMode { AUTO, REQUIRE_APPROVAL }

public record ToolApprovalRule(String matchedRefId, Integer waitTimeoutSeconds,
                               Integer tokenTtlSeconds, String onWaitTimeout) {}

public interface ToolApprovalPolicy {
    ToolApprovalPolicy AUTO_ALL = (tool, call, providerId) -> Optional.empty();
    Optional<ToolApprovalRule> match(ToolCall tool, FunctionCall call, String providerId);
    default boolean isEmpty() { return this == AUTO_ALL; }
}

public record ApprovedCallReceipt(String approvalId, String callId, String toolName, String argsSha256) {}

@FunctionalInterface
public interface ToolApprovalPauseHandler {
    ApprovalPauseAck onPaused(Agent agent, AgentPauseState pauseState, AgentHarnessSnapshot harnessSnapshot);
}
```

- **规范化参数复用**：将 [ToolExecutor.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolExecutor.java#L53-L55) 的 `ARGUMENT_READER`（`USE_BIG_DECIMAL_FOR_FLOATS`）与 `ARGUMENT_WRITER`（`ORDER_MAP_ENTRIES_BY_KEYS`）及 `argumentSummary`（`:227-235`）抽为公共工具 `CanonicalToolArguments.canonicalize(Map<String, Object> args)` → `CanonicalArgs(String canonicalJson, String sha256Hex)`。
- **精确拦截调用链顺序（核实 [ToolExecutor.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolExecutor.java#L86-L251)）**：
  1. `ToolExecutor.execute`（`:86-101`）：执行 `parseArguments` → `applyContextArguments`（注入 `project_id` 等运行时变量）→ `normalizeArguments`（填充声明默认值）→ 写回 `functionCall.function.arguments`。
  2. `doExecuteWithCaller`（`:158-208`）：先执行 `validate(tool, args, useSandbox)`（`:167` 调用，`:237-251` 定义）校验必填参数——**缺参的非法调用直接返回 `FAILED` 让模型修正，绝不打扰用户审批**。
  3. **审批门检查（紧随 `validate` 之后、`:175` `waitRequest/useSandbox/executeWithTimeout` 之前）**：
     - 计算当前最终 `args`（含注入变量与默认值）的 `canonical = CanonicalToolArguments.canonicalize(args)`；
     - 若 `context.getToolApprovalPolicy().match(tool, functionCall, providerId)` 未命中 → 正常执行；
     - 若命中：
       - 若 `context.isSubagent()`（同步内联子 Agent）→ P0 返回 `ToolCallResult.failed("TOOL_APPROVAL_NOT_SUPPORTED_IN_INLINE_SUBAGENT: ...")`（**严禁静默跳过**）；
       - 若 `Boolean.TRUE.equals(context.getCustomVariable("__eval_mode", Boolean.class))` → 按评测策略处理（默认拒绝，绝不挂起）；
       - 否则记录 `PendingToolApproval(callId, toolName, sourceType, namespace, matchedRefId, canonical.json(), canonical.sha256(), rule.waitTimeoutSeconds(), rule.tokenTtlSeconds(), rule.onWaitTimeout())` 到 `ExecutionContext.pauseState`，调用 `statusUpdater.accept(NodeStatus.WAITING_FOR_USER_APPROVAL)`，返回 `ToolCallResult.waitUserApproval(...)`！
  4. **`ToolExecutor.execute` 对 `WAIT_USER_APPROVAL` 的 `afterTool` 隔离（R-14）**：在 `ToolExecutor.java:98-100`，`var result = executeWithoutLifecycle(...)` 返回后增加守卫：`if (!result.isWaitingUserApproval()) { lifecycles.forEach(lc -> lc.afterTool(functionCall, context, result)); }`；同时在 `ServerPermissionLifecycle.afterTool`（`ServerPermissionLifecycle.java:207-225`）对 `WAIT_USER_APPROVAL` 亦加显式识别为 `"wait_user_approval"`（纵深防御，不再归类为 `"failure"`）。
- **恢复重放防二次注入改写（R-16）**：
  - 新增 `public ToolCallResult executeApprovedFrozen(ToolCall tool, FunctionCall frozenCall, ApprovedCallReceipt receipt, ExecutionContext context)`（于 `ToolExecutor`）：
    1. 直接按 `frozenCall.function.arguments`（即 DB 中的 `canonical_args_json`）解析为 `args` Map，**显式跳过 `applyContextArguments` 与 `normalizeArguments`**（绝不用已漂移的上下文变量覆盖审批所见参数！）；
    2. 复核 `CanonicalToolArguments.canonicalize(args).sha256().equals(receipt.argsSha256())` 与 `callId/toolName` 匹配，不一致即 Fail-Closed 返回 `hardFailed("APPROVAL_ARGS_DIGEST_MISMATCH")`；
    3. 消费该一次性 `receipt` 后调用 `doExecuteWithCaller(..., skipApprovalGate = true)` 执行外部调用并正常触发 `afterTool` 与 `recordEvidence`。

#### 5.3.3 多工具并行调用与循环退出协议（含 R-14 全方法枚举）

核实 [ToolOrchestration.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolOrchestration.java#L62-L241) 与 [Agent.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/Agent.java#L159-L195)：

1. **`ToolOrchestration.partition`**（`:80-108`）：在 `:89` 将独占屏障条件扩展为 `if (!isCallConcurrencySafe(tc) || isWaitCall(tc) || requiresApproval(tc)) { group = null; }`。凡命中 `ToolApprovalPolicy` 的调用必独占长度为 1 的 batch（强制走 `executeOne`，绝不与其他工具同批并发）。
2. **`ToolOrchestration.executeOne`**（`:213-229`）：收到 `result.isWaitingUserApproval()` 时，**不调用 `AgentHelper.buildToolMessage`、不构造 `RoleType.TOOL` 消息**，直接返回空列表 `List.of()`。
3. **`ToolOrchestration.executeBatch` & `buildMessages`**（`:110-134, 231-241`）：作为防御纵深，若并发 batch 意外产出 `WAIT_USER_APPROVAL`（如动态策略命中），跳过该项的 `afterTool` 与 `buildMessages`，仅收集已完成项的消息。
4. **`ToolOrchestration.execute`**（`:62-78`）：在每个 `executeBatch(batch)` 返回后立即检查 `if (context.hasPendingApproval())`：将尚未执行的后续批次 `batches.subList(i + 1, batches.size())` 展平存入 `context.getPauseState().setRemainingCalls(...)`，立即 `break` 返回仅包含已完成前置工具的 `allMessages`！
5. **单轮示例**：LLM 输出 `toolCalls = [c1(auto), c2(approval), c3(auto)]` → `c1` 正常执行写入 `TOOL(c1->r1)` → `c2` 拦截暂停，`c3` 不执行并存入 `remainingCalls` → `Agent.turn`（`Agent.java:180-189`）仅返回 `[ASSISTANT(toolCalls=[c1,c2,c3]), TOOL(c1->r1)]` → `agent.getMessages()` 末尾**绝对没有 `c2` 的伪造 `TOOL` 消息**。
6. **退出 `Agent.runTurnsLoop`**（`Agent.java:159-178`）与 `AgentCompletionGuardRunner`（`AgentCompletionGuardRunner.java:57-125`）：
   - `messages.forEach(this::addMessage)` 之后、`guards.afterTurn(...)` 之前（`Agent.java:172`），检查 `if (getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL)`：
     - 捕获 `guards.captureHarnessSnapshot(turns, activeElapsedMs)` 写入 `ExecutionContext.pauseState`；
     - 直接 `break` 退出 `while` 循环；
   - `guards.finish(turns)`（`AgentCompletionGuardRunner.java:112-125`）检查若 `agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL`，**跳过 `MaxTurnsExceededException`、跳过 `CompletionGuard` 终态判定与 `GuardedStreamingCallback.release`**，仅调用 `agent.applyRetentionBudget()`（`Agent.java:386-397`）裁剪大内联图片后返回。
   - `Agent.doExecute`（`Agent.java:126-128`）已有 `if (isFirstExecution && getNodeStatus() == NodeStatus.RUNNING) updateNodeStatus(NodeStatus.COMPLETED);`，因此状态保持 `WAITING_FOR_USER_APPROVAL` 不会被覆写为 `COMPLETED`。

#### 5.3.4 Harness 状态快照与恢复 Seed SPI（解决 R-01 / R-10 / G4）

核实 `AgentCompletionGuardRunner.java:24-51`、`RunHarnessState.java:56-65`、`RunEvidenceCollector.java:10-37`、`TodoStateTracker.java:132-160`、`RunBudget.java:39-57`、`DoomLoopLifecycle.java:10-40`、`RepetitiveCallStrategy.java:46-80`：

- **核实结论**：`RepetitiveCallStrategy` 无状态，直接扫描 `CompletionRequest.messages`，完整消息恢复即天然延续 doom-loop 窗口；其余 5 类有状态 Harness 组件通过 `AgentHarnessSnapshot`（纯数据对象，存入 `app.tool_approval_checkpoints.harness_state_json`）做确定性快照与 Seed：

| Harness 组件 | 快照内容 | 恢复 Seed SPI（`core-ai`） |
|---|---|---|
| **原始任务输入与累计输出** | `originalQuery`（原 `runEntity.input`）、`accumulatedOutput`（非 guarded 模式 `AgentCompletionGuardRunner.output` 已累加文本） | `AgentCompletionGuardRunner.forResume(agent, snapshot)`：直接以 `originalQuery` 初始化，跳过清空逻辑，向 `output` 回填 `accumulatedOutput`。 |
| **工具证据与阶段耗时** | `List<ToolEvidenceRecord>`、`stageTimings(llmMs, mcpMs, decisionMs, outcomeGradeMs)`、`schemaRetryCount`、`nativeResponseFormatDegraded` | `RunEvidenceCollector.restore(originalQuery, records)`；`RunHarnessState.restoreFrom(snapshot)`。 |
| **CompletionGuard 迭代计数** | `guardIterationsByIndex: Map<Integer, Integer>`、`failedCriteriaByIndex: Map<Integer, List<String>>`（按冻结定义的 guard 列表下标映射） | `AgentCompletionGuardRunner.forResume` 回填 `iterations` 与 `failedCriteria` Map，防止 `maxIterations` 跨暂停重置。 |
| **Todo 追踪状态** | `currentRunSeq`、`v1Entries`、`v1Fingerprint`、`v1UpdatedRunSeq`、`v2UpdatedRunSeq`、`suppressedFingerprints`、`directReturnInCurrentRun` | `TodoStateTracker.restoreFrom(todoSnapshot)`（直接挂载至 `ExecutionContext`），跳过重新 `beginRun()` 递增或丢弃 `suppressedFingerprints`。 |
| **RunBudget 三维已耗配额** | `activeElapsedMs`（不含审批等待时间）、`promptTokens`、`completionTokens`、`cachedTokens`、`costMicros`、`mediaCostMicros` | `AgentHarnessAssembler.applyForResume(...)`：用 `max(0, maxTimeSeconds*1000 - activeElapsedMs)` 重建 `TimeBudget`；用 `TokenBudget.record(seedUsage)`（`TokenBudget.java:120`）与 `CostBudget.recordMicros(costMicros)`（`CostBudget.java:80`） / `recordMediaMicros(mediaCostMicros)` 回填已耗配额！ |

- **恢复入口 `Agent.resumeFromApproval(ApprovalResumeInput resumeInput)`**：
  1. 校验 `getMessages()` 末尾合法（存在含 `pendingCall.id` 的 `ASSISTANT(tool_calls)` 且无对应 `RoleType.TOOL` 消息），**严禁调用 `buildUserQueryToMessage`**（规避 `Agent.java:244-250` 删掉 `ASSISTANT(tool_calls)`）。
  2. 将 `setInput(snapshot.originalQuery())` 与 `updateNodeStatus(NodeStatus.RUNNING)` 复位，构造 `guards = AgentCompletionGuardRunner.forResume(this, snapshot)`（`turns = snapshot.turnsUsed()`）。
  3. 处置已决裁的 `pendingCall`：
     - **`APPROVED`**：调用 `getToolExecutor().executeApprovedFrozen(tool, frozenCall, receipt, context)`，执行前/后回调 Server 钩子更新 `execution_state`（`NOT_STARTED → EXECUTING → EXECUTED`），通过 `AgentHelper.buildToolMessage` 追加真实 `RoleType.TOOL` 消息；
     - **`REJECTED`**：不执行工具，追加 `Message.of(RoleType.TOOL, "[USER_APPROVAL_DENIED] approvalId=" + approvalId + " tool=" + toolName + " reason=" + reason + ". Do NOT retry this tool call unless the user explicitly asks.", toolName, callId, null)`。
  4. 若 `remainingCalls` 非空：交由 `ToolOrchestration.execute(remainingCalls)` 继续处理同轮剩余调用；若再次命中需审批工具，则正常保存新 `AgentPauseState` 与新 `AgentHarnessSnapshot` 并退出循环！
  5. 当本轮所有 `toolCalls` 齐备后，从 `turns = snapshot.turnsUsed()` 继续 `runTurnsLoop`（沿用剩余轮次 `maxTurnNumber - turns`）直至终结或下一轮再次触发审批。

#### 5.3.5 与遗留 `ToolCall.needAuth` / `Agent.authenticated` 的隔离

- 保持 `AgentRunBuilder.java:188` 与 `InProcessAgentSession.java:139` 的 `agent.setAuthenticated(true)`，防止误触发存在 `useSandbox` 绕过且仅返回 `FAILED` 的遗留 `ToolExecutor.validate:237-241`。
- 新审批门完全由 `ExecutionContext.toolApprovalPolicy` 驱动，与 `agent.authenticated`、`useSandbox` 无关。

---

### 5.4 配置模型（Domain / 发布快照 / API View / 前端契约）

#### 5.4.1 `ToolRef` 与 `AgentPublishedConfig`

在 [ToolRef.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/domain/ToolRef.java#L70-L115) 扩展：

| 字段名 | Java 类型 | 默认值 / 说明 |
|---|---|---|
| `approvalMode` | `ToolApprovalMode`（`AUTO`, `REQUIRE_APPROVAL`） | `null` 等价于 `AUTO`（向后兼容已有 JSONB 数据，零数据迁移）。 |
| `approvalWaitTimeoutSeconds` | `Integer` | **可选；`null` 表示无限期等待（v0.3 默认推荐，绝不因用户离线杀死长任务）**；仅当业务明确需要时才设置正整数（最小 300s，不设 7 天硬上限，例如可设为 30 天）。 |
| `approvalTokenTtlSeconds` | `Integer` | 可选；单枚能力型 URL 令牌的有效期，`null` 继承全局默认（**推荐 86400s = 24h**，允许范围 `300..604800`）。令牌过期仅令该链接失效，**不终止审批与 Run**。 |
| `onWaitTimeout` | `ApprovalWaitTimeoutAction`（`TERMINATE_TIMEOUT`, `REJECT_AND_CONTINUE`） | 可选；仅在 `approvalWaitTimeoutSeconds != null` 时生效，默认 `TERMINATE_TIMEOUT`（可改为 `REJECT_AND_CONTINUE` 让模型知晓超时拒绝后继续收尾）。 |
| `requireApprovalToolNames` | `List<String>` | 可选；挂载整组（如 `api-app:billing` 或整台 MCP Server）时，可限定只对组内指定工具名开启审批；为空且 `approvalMode == REQUIRE_APPROVAL` 时覆盖该 ref 解析出的全部工具。 |
| `approvalGuideUrl` | `String` | 可选（v0.5 新增，最长 512 字符，仅允许 `https://`）；业务方自定义的配置级说明或业务授权引导页 URL（透传至事件/详情的 `business_guide_url`），**平台不托管、不认证、不校验该地址，严禁与平台 `approvalPageUrl`/`auth_url` 混淆**。 |

> **v0.4 变更（Q2 已拍板）**：已移除旧稿中的 `requireLoginMatch` 可选开关——所有审批入口均强制登录且校验为发起人本人，不再提供匿名免登录选项。

- **兼容核实**：
  - `ToolRef.equals` / `hashCode`（`ToolRef.java:100-112`）纳入上述字段（`null` 与 `AUTO` / 空列表等价），使 `AgentPublishDrift.changedFields`（[AgentPublishDrift.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/AgentPublishDrift.java#L59)）自动识别草稿审批配置变更并标亮 `unpublished_fields: ["tools"]`。
  - `AgentExecutableConfigFactory.fromEditableDefinition`（[AgentExecutableConfigFactory.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/AgentExecutableConfigFactory.java#L10-L36)）经 `JSON.toJSON/fromJSON` 自动冻结进 `AgentPublishedConfig.tools`；`SessionState.AgentConfigSnapshot.tools`（`SessionState.java:69`）与 `SessionState.tools`（`:43`）同步自动持久化，保证会话跨 Pod 重建后审批策略零漂移。

#### 5.4.2 策略解析器 `AgentToolApprovalPolicyResolver`（修复 R-04）

核实 [McpToolCall.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/mcp/McpToolCall.java#L17-L27)、[McpToolCalls.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/mcp/McpToolCalls.java#L60-L69)、[McpToolProvider.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/mcp/McpToolProvider.java#L47-L95) 与 [ToolRefResolutionService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/tool/ToolRefResolutionService.java#L226-L360)：

1. **访问器补充**：在 `McpToolCall` 新增 `public String getServerName() { return serverName; }`，返回 `McpToolProvider` 传入的规范 `lookupKey`（与 `McpToolCalls.buildToolCall:61` 设置的 `namespace` 一致），明确与展示标签 `getServerLabel()`（`:24-27`）区分——**策略匹配只认 `getServerName()`，前端展示用 `getServerLabel()`**。
2. **统一 `lookupKey` 推导**：将 `ToolRefResolutionService.resolveMcpServerName` 与 `collectMcpSelection`（`:316-331`）中的 server `lookupKey` 推导逻辑抽为共享方法 `McpRefKeys.resolveLookupKey(ToolRef ref, Map<String, ToolRegistryEntry> tools)`，确保 ToolProvider 注册与策略解析使用**完全同一套 key**。
3. **多粒度匹配规则**：
   - `api-operation:{app}:{svc}:{op}` → 调用提升为 `public static` 的 `InternalApiToolLoader.functionCallName(app, svc, op)`（[InternalApiToolLoader.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/tool/InternalApiToolLoader.java#L323-L325)），精确匹配 `sourceType == "api"` 且 `tool.getName().equals(fnName)`。
   - `api-service:{app}:{svc}` → 匹配 `sourceType == "api"` 且 `namespace.equals(app + "/" + svc)`（叠加 `requireApprovalToolNames` 过滤）。
   - `api-app:{app}` → 匹配 `sourceType == "api"` 且 `namespace.startsWith(app + "/")`（叠加 `requireApprovalToolNames` 过滤）。
   - `mcp-tool:{serverId}:{toolName}` → 精确匹配 `tool instanceof McpToolCall mcp && lookupKey.equals(mcp.getServerName()) && toolName.equals(mcp.getName())`。即使多个单工具 ref 与整服 ref 被合并进同一个 `McpToolProvider`，单工具规则仍精准命中。
   - MCP 整服 ref（DB id / `config:{name}` / sandbox-hosted） → 匹配 `tool instanceof McpToolCall mcp && lookupKey.equals(mcp.getServerName())`（叠加 `requireApprovalToolNames` 过滤），对动态发现工具同样生效。
   - `BUILTIN` / `LLM_CALL` → 匹配对应 `providerId` 或工具名。
4. **冲突裁决**：任一规则命中 `REQUIRE_APPROVAL` 即生效（Fail-Closed）；多条规则同时命中时，`approvalTokenTtlSeconds` 取较小值、`approvalWaitTimeoutSeconds` 取非空最小值（均空仍为无限期）。

#### 5.4.3 `core-ai-api` 与前端 `AgentEditor.tsx` 契约

- `ToolRefView`（[ToolRefView.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/tool/ToolRefView.java#L11-L21)）新增：`approval_mode`（独立视图枚举 `ToolApprovalModeView`，全带 `@Property`）、`approval_wait_timeout_seconds`（可空，空即无限期等待）、`approval_token_ttl_seconds`（可空，默认 24h）、`on_wait_timeout`（独立视图枚举）、`require_approval_tool_names`、`approval_guide_url`（可选 `https://` 业务提示链接，已按 Q2 移除 `require_login_match`）。
- `AgentViewHelper.toToolRefs` / `toToolRefViews`（[AgentViewHelper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/AgentViewHelper.java#L207-L230)）、`AgentUpdateHelper`（[AgentUpdateHelper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/AgentUpdateHelper.java#L18-L78)）以及会话侧 `AgentSessionWebServiceImpl.toToolRefView` / `toToolRefs`（[AgentSessionWebServiceImpl.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/AgentSessionWebServiceImpl.java#L68-L86)）做统一双向映射与参数范围校验（`approval_token_ttl_seconds: 300..604800`，`approval_wait_timeout_seconds >= 300`）。
- 前端 [AgentEditor.tsx](file:///D:/core-ai/core-ai-frontend/src/pages/agents/AgentEditor.tsx#L1985-L2180)：在已选 MCP / Service API 工具条目增加「需用户授权」开关、可选能力链接有效期（默认 24h）与可选「等待超时（默认永不超时，支持长任务）」；对 `ApiOperationInfo.needAuth == true`（[InternalApiToolLoader.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/tool/InternalApiToolLoader.java#L258)）展示建议提示徽标。

---

### 5.5 持久化设计（Flyway V83 DDL 草案 & 实体约束）

新增迁移文件 **`core-ai-server/src/main/resources/db/migration/V83__tool_call_user_approval.sql`**（紧接 `V82__agent_run_parent_session_index.sql`）。

#### 5.5.1 DDL 草案（v0.4 升级为 host-agnostic 通用三表：支持 `AGENT_RUN` / `SESSION` 全宿主）

```sql
-- 1. 宿主无关的工具调用审批单表（不含令牌哈希；支持 AGENT_RUN / SESSION 及其上层 A2A / Workflow AGENT）
CREATE TABLE IF NOT EXISTS app.tool_approvals
(
    approval_id              TEXT        PRIMARY KEY,
    host_type                TEXT        NOT NULL
                             CHECK (host_type IN ('AGENT_RUN', 'SESSION')),
    host_id                  TEXT        NOT NULL,
    run_id                   TEXT        REFERENCES app.agent_runs (id) ON DELETE CASCADE,
    session_id               TEXT,
    invocation_id            TEXT,
    a2a_task_id              TEXT,
    agent_id                 TEXT,
    initiator_user_id        TEXT        NOT NULL,
    expected_approver_id     TEXT        NOT NULL,
    call_id                  TEXT        NOT NULL,
    tool_name                TEXT        NOT NULL,
    tool_source_type         TEXT        NOT NULL,
    tool_namespace           TEXT,
    tool_display_source      TEXT,
    matched_ref_id           TEXT,
    canonical_args_json      TEXT        NOT NULL,
    args_sha256              TEXT        NOT NULL,
    status                   TEXT        NOT NULL DEFAULT 'PENDING'
                             CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED')),
    execution_state          TEXT        NOT NULL DEFAULT 'NOT_STARTED'
                             CHECK (execution_state IN ('NOT_STARTED', 'EXECUTING', 'EXECUTED', 'SKIPPED', 'EXECUTION_UNKNOWN')),
    decided_by               TEXT,
    decided_channel          TEXT
                             CHECK (decided_channel IS NULL OR decided_channel IN ('CAPABILITY_URL_AUTHED', 'USER_SESSION', 'API_KEY', 'A2A_REPLY', 'SYSTEM_EXPIRY', 'SYSTEM_CANCEL')),
    decided_key_id           TEXT,
    decided_token_id         TEXT,
    decided_ip               TEXT,
    decision_reason          TEXT,
    decision_external_ref    TEXT,
    business_guide_url       TEXT,
    decided_at               TIMESTAMPTZ,
    execution_started_at     TIMESTAMPTZ,
    executed_at              TIMESTAMPTZ,
    execution_error          TEXT,
    wait_expires_at          TIMESTAMPTZ,
    on_wait_timeout          TEXT        NOT NULL DEFAULT 'TERMINATE_TIMEOUT'
                             CHECK (on_wait_timeout IN ('TERMINATE_TIMEOUT', 'REJECT_AND_CONTINUE')),
    created_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (
        (host_type = 'AGENT_RUN' AND run_id IS NOT NULL AND host_id = run_id)
        OR (host_type = 'SESSION' AND session_id IS NOT NULL AND host_id = session_id)
    )
);

-- P0 不变量 I9（宿主无关）：同一宿主（Run 或 Session）同时至多一条 PENDING 审批
CREATE UNIQUE INDEX IF NOT EXISTS tool_approvals_host_pending_uidx
    ON app.tool_approvals (host_type, host_id) WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS tool_approvals_host_created_idx
    ON app.tool_approvals (host_type, host_id, created_at DESC);
-- 仅索引显式配置了等待上限的审批单（默认 wait_expires_at IS NULL 永不自动过期）
CREATE INDEX IF NOT EXISTS tool_approvals_expire_idx
    ON app.tool_approvals (wait_expires_at) WHERE status = 'PENDING' AND wait_expires_at IS NOT NULL;
-- 支撑离线用户的全宿主持久待审批收件箱 GET /api/approvals?status=PENDING
CREATE INDEX IF NOT EXISTS tool_approvals_approver_pending_idx
    ON app.tool_approvals (expected_approver_id, created_at DESC) WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS tool_approvals_host_call_idx
    ON app.tool_approvals (host_type, host_id, call_id) WHERE status = 'PENDING';
-- 支撑业务侧委托授权按业务授权单号/商家ID反查审计记录 (v0.5)
CREATE INDEX IF NOT EXISTS tool_approvals_external_ref_idx
    ON app.tool_approvals (decision_external_ref) WHERE decision_external_ref IS NOT NULL;

-- 2. 能力令牌哈希表（1:N，有限 TTL 默认 24h；令牌过期仅使该链失效，绝不改变审批单与宿主任务状态；且点开仍强制登录本人）
CREATE TABLE IF NOT EXISTS app.tool_approval_tokens
(
    token_id                 TEXT        PRIMARY KEY,
    approval_id              TEXT        NOT NULL REFERENCES app.tool_approvals (approval_id) ON DELETE CASCADE,
    token_hash               TEXT        NOT NULL,
    issued_by                TEXT        NOT NULL,
    issued_channel           TEXT        NOT NULL
                             CHECK (issued_channel IN ('SYNC_CALL', 'AUTH_URL_API')),
    expires_at               TIMESTAMPTZ NOT NULL,
    consumed_at              TIMESTAMPTZ,
    revoked_at               TIMESTAMPTZ,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS tool_approval_tokens_hash_uidx
    ON app.tool_approval_tokens (token_hash);
CREATE INDEX IF NOT EXISTS tool_approval_tokens_active_idx
    ON app.tool_approval_tokens (approval_id)
    WHERE consumed_at IS NULL AND revoked_at IS NULL;
CREATE INDEX IF NOT EXISTS tool_approval_tokens_expires_idx
    ON app.tool_approval_tokens (expires_at);

-- 3. 宿主无关暂停检查点与跨 Pod 恢复认领表（含完整 Harness 快照、原输入、活跃时长、会话回合与渠道目标）
CREATE TABLE IF NOT EXISTS app.tool_approval_checkpoints
(
    host_type                TEXT        NOT NULL
                             CHECK (host_type IN ('AGENT_RUN', 'SESSION')),
    host_id                  TEXT        NOT NULL,
    run_id                   TEXT        REFERENCES app.agent_runs (id) ON DELETE CASCADE,
    session_id               TEXT,
    invocation_id            TEXT,
    a2a_task_id              TEXT,
    session_turn_id          TEXT,
    session_command_mode     TEXT,
    approval_id              TEXT        NOT NULL REFERENCES app.tool_approvals (approval_id),
    checkpoint_version       INT         NOT NULL DEFAULT 1,
    original_input           TEXT        NOT NULL,
    agent_persistence_json   TEXT        NOT NULL,
    harness_state_json       TEXT        NOT NULL DEFAULT '{}',
    definition_snapshot_json TEXT        NOT NULL,
    pending_call_json        TEXT        NOT NULL,
    remaining_calls_json     TEXT        NOT NULL DEFAULT '[]',
    runtime_variables_json   TEXT        NOT NULL DEFAULT '{}',
    attachments_json         TEXT,
    channel_target_json      TEXT,
    turns_used               INT         NOT NULL DEFAULT 0,
    active_elapsed_ms        BIGINT      NOT NULL DEFAULT 0,
    paused_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    token_input              BIGINT      NOT NULL DEFAULT 0,
    token_output             BIGINT      NOT NULL DEFAULT 0,
    token_cached             BIGINT      NOT NULL DEFAULT 0,
    cost_usd                 DOUBLE PRECISION NOT NULL DEFAULT 0,
    parent_trace_id          TEXT,
    parent_span_id           TEXT,
    resume_state             TEXT        NOT NULL DEFAULT 'WAITING'
                             CHECK (resume_state IN ('WAITING', 'READY', 'CLAIMED', 'COMPLETED', 'FAILED', 'CANCELLED')),
    resume_owner_pod         TEXT,
    resume_lease_until       TIMESTAMPTZ,
    resume_epoch             BIGINT      NOT NULL DEFAULT 0,
    resume_attempts          INT         NOT NULL DEFAULT 0,
    last_error               TEXT,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (host_type, host_id),
    CHECK (
        (host_type = 'AGENT_RUN' AND run_id IS NOT NULL AND host_id = run_id)
        OR (host_type = 'SESSION' AND session_id IS NOT NULL AND host_id = session_id)
    )
);

CREATE INDEX IF NOT EXISTS tool_approval_checkpoints_ready_idx
    ON app.tool_approval_checkpoints (updated_at ASC)
    WHERE resume_state = 'READY' AND invocation_id IS NULL;
CREATE INDEX IF NOT EXISTS tool_approval_checkpoints_lease_idx
    ON app.tool_approval_checkpoints (resume_lease_until)
    WHERE resume_state = 'CLAIMED' AND invocation_id IS NULL;
```

#### 5.5.2 core-ng 实体与 DTO 约束核查

- `PgToolApprovalRow`、`PgToolApprovalTokenRow`、`PgToolApprovalCheckpointRow` **严禁基本类型与 `Object`**（全用包装类及 `String` JSON + `JsonUtil`），带默认值的字段必须标注 `@NotNull`。
- 领域/DB 枚举（`ApprovalHostType`、`ToolApprovalStatus`、`ToolExecutionState`、`ApprovalChannel`）与 API View 枚举（`ApprovalHostTypeView`、`ToolApprovalStatusView`、`ApprovalDecisionActionView`、`ToolApprovalModeView`）严格分离，View 枚举所有常量标注 `@Property(name = "...")`。

---

### 5.6 状态机设计与守卫条件

#### 5.6.1 审批单状态机（`app.tool_approvals.status`——等待寿命与令牌 TTL 解耦）

```mermaid
stateDiagram-v2
    [*] --> PENDING : 拦截工具调用(单事务; wait_expires_at 默认 NULL)
    PENDING --> APPROVED : CAS 批准 (wait_expires_at IS NULL 或 now < wait_expires_at)
    PENDING --> REJECTED : CAS 拒绝 (wait_expires_at IS NULL 或 now < wait_expires_at)
    PENDING --> EXPIRED : Reaper CAS (仅当显式配置 wait_expires_at 且 now >= wait_expires_at)
    PENDING --> CANCELLED : Run / AsyncInvocation 取消 CAS
    APPROVED --> [*]
    REJECTED --> [*]
    EXPIRED --> [*]
    CANCELLED --> [*]
```

> **核心规则（I11 / I13）**：① `app.tool_approval_tokens.expires_at <= now()`（能力令牌过期）**绝不触发** `app.tool_approvals.status` 任何状态转移，也**绝不终止**任何宿主任务；已登录发起人可直接经固定页或通道 B 完成审批。② 任何人类决策都必须通过 `SessionIdentity` 登录且匹配 `expected_approver_id`。

| 转移 | 触发方 | SQL CAS 守卫 | 同事务连带操作（严格遵循宿主无关全局锁序） |
|---|---|---|---|
| `∅ → PENDING` | `AgentRunner` / `AgentRunExecutionCore` / `SessionApprovalHostAdapter` | 若 `AGENT_RUN`：`agent_runs: RUNNING → WAITING_APPROVAL`；全宿主受 `tool_approvals_host_pending_uidx` 约束 | 写 `tool_approvals(PENDING, host_type, host_id, expected_approver_id, wait_expires_at=NULL或显式上限)` + `tool_approval_checkpoints(WAITING)`；若 `invocation_id != null`，`async_invocation: RUNNING → WAITING_APPROVAL`（保留 `dispatch_payload`，写 `APPROVAL_REQUIRED` outbox）；若 `AGENT_RUN` 写 `event_log(agent.run.waiting_for_input, approvalPageUrl)`；若 `SESSION` 推 `ToolApprovalRequestEvent(approvalId, approvalPageUrl)` + `SessionStatus.WAITING_APPROVAL`（A2A 同步落 `INPUT_REQUIRED`）。 |
| `PENDING → APPROVED` | `ToolApprovalService.decide`（含 A2A/Session 桥接） | 先锁宿主主行（`AGENT_RUN` 校验 `WAITING_APPROVAL`）；`tool_approvals`: `WHERE approval_id=? AND status='PENDING' AND (wait_expires_at IS NULL OR wait_expires_at > now())`（若带 `#t=` 令牌则额外验 `tool_approval_tokens` 未过期未消费未吊销） | 标记已用令牌 `consumed_at=now()`，其余令牌全置 `revoked_at=now()`；若 `invocation_id IS NULL` 置 `checkpoint.resume_state='READY'`（供 `ApprovalResumeDispatcher` 跨 Pod 认领分派至 Run 或 Session 适配器）；若 `invocation_id IS NOT NULL` 置 `async_invocation.state='QUEUED'` 并顺延 `deadline_at`（+= 暂停时长）。 |
| `PENDING → REJECTED` | `ToolApprovalService.decide` | 同上 | 置 `execution_state='SKIPPED'` 并失效全部令牌；默认走上述恢复路径将拒绝结果喂回模型（若配置直接终止则直接将宿主置终态、`checkpoint=CANCELLED`）。 |
| `PENDING → EXPIRED` | `ToolApprovalExpiryJob`（仅扫描 `wait_expires_at IS NOT NULL` 行） | 先锁宿主主行；`tool_approvals`: `WHERE approval_id=? AND status='PENDING' AND wait_expires_at IS NOT NULL AND wait_expires_at <= now()` | `execution_state='SKIPPED'`；失效全部令牌；若 `on_wait_timeout == 'TERMINATE_TIMEOUT'`（默认）：`checkpoint='CANCELLED'`，`AGENT_RUN` 置 `TIMEOUT` + `agent.run.ended`（`invocation_id != null` 走 `finalizeWaitingApprovalExpired`；Workflow 子 Run 触发 `wakeParentFromAgentRun`）；`SESSION` 推 `ErrorEvent(APPROVAL_EXPIRED)` + `SessionStatus.IDLE`（A2A 置 `FAILED`）；若 `on_wait_timeout == 'REJECT_AND_CONTINUE'` 则走恢复路径喂回超期拒绝。 |
| `PENDING → CANCELLED` | `AgentRunCanceller` / `AsyncInvocationService.cancelInvocation` / `InProcessCommandHandler.handleCancelTurn` / `handleCloseSession` / `ServerA2AService.cancelTask` / `WorkflowRunner.cancelChildren` | 先锁宿主主行；`WHERE host_type=? AND host_id=? AND status='PENDING'` | `execution_state='SKIPPED'`；失效全部令牌；`checkpoint.resume_state='CANCELLED'`；`AGENT_RUN` 置 `CANCELLED` + `agent.run.ended`；`SESSION` 推 `TurnCompleteEvent(cancelled=true)` + `SessionStatus.IDLE`（A2A 置 `CANCELED`）。 |

#### 5.6.2 工具执行状态机（`app.tool_approvals.execution_state`）

| 转移 | 守卫条件 | 含义 |
|---|---|---|
| `NOT_STARTED → EXECUTING` | `WHERE approval_id=? AND status='APPROVED' AND execution_state='NOT_STARTED'` | 恢复 Worker 在真实调用外部工具前的单次执行锁；CAS 失败则中止。 |
| `EXECUTING → EXECUTED` | `WHERE approval_id=? AND execution_state='EXECUTING'` | 外部调用已返回，结果准备回喂 LLM。 |
| `EXECUTING → EXECUTION_UNKNOWN` | 租约过期回收且 `execution_state='EXECUTING'` | Worker 在外部调用返回前崩溃，副作用可能已发生；**Fail-Closed** 终结 Run，绝不静默重放。 |
| `NOT_STARTED → SKIPPED` | 决策为 `REJECTED` / `EXPIRED` / `CANCELLED` | 明确记录未执行。 |

#### 5.6.3 宿主状态扩展与 `PgAgentRunStore` 精确守卫矩阵（修复 R-06 / R-07，v0.4 补会话态）

- `core-ai-server/domain/RunStatus.java`、`core-ai-api/run/RunStatus.java`、`core-ai-api/async/AsyncInvocationStatus.java` 以及会话枚举 `core-ai-api/session/SessionStatus.java`（`:8-15`）各自新增 **`WAITING_APPROVAL`**（`@Property(name = "waiting_approval")` / `WAITING_APPROVAL`，均为非终态）。
- **严禁盲扩全部 `*IfUnfinished` SQL**，`PgAgentRunStore` 逐方法守卫矩阵如下：

| `PgAgentRunStore` 方法 | 实测行号 | 合法源状态（`WHERE status`） | 目标状态 | 理由 |
|---|---|---|---|---|
| `markRunningIfPending` | `:163` | `PENDING`（不变） | `RUNNING` | 首次启动专用 |
| `markWaitingApproval` | 新增 | **`RUNNING`** | `WAITING_APPROVAL` | 暂停挂起专用 CAS，互斥于取消/超时 |
| `claimRunningFromWaiting` | 新增 | **`WAITING_APPROVAL`** | `RUNNING` | 恢复认领共同 CAS（见 R-15） |
| `expireWaitingApproval` | 新增 | **`WAITING_APPROVAL`** | `TIMEOUT` | 审批过期专用 CAS |
| `replaceIfUnfinished` | `:132` | **保持 `RUNNING, PENDING`（不含 `WAITING_APPROVAL`！）** | 终态 | 防止迟到线程/超时回调绕过恢复流程直接覆写等待中的 Run |
| `reconcileIfUnfinished` | `:236` | **保持 `RUNNING, PENDING`（不含 `WAITING_APPROVAL`！）** | `COMPLETED/FAILED` | 防止对账任务误杀正常等待人工审批的 Run |
| `cancelIfUnfinished` | `:169` | **扩为 `RUNNING, PENDING, WAITING_APPROVAL`** | `CANCELLED` | 允许随时取消等待中的 Run |
| `failIfUnfinished` | `:229` | **扩为 `RUNNING, PENDING, WAITING_APPROVAL`** | `FAILED` | 允许不可恢复错误终结等待中的 Run |

---

### 5.7 事务边界、统一加锁顺序与竞态分析（修复 R-15，v0.4 升级宿主无关）

**全局统一行锁顺序（杜绝死锁，全宿主适用）**：所有跨表写事务（暂停挂起、决策、恢复 Claim、过期 Expiry、取消 Cancel）严格按以下顺序获取行锁：
**`app.async_invocation`（如有） → 宿主主行（`AGENT_RUN` 锁 `app.agent_runs`；`SESSION` 锁 `app.chat_sessions` 对应行） → `app.tool_approvals` → `app.tool_approval_checkpoints` → `app.tool_approval_tokens`**。

| 竞态场景 | 处理机制 | 最终确定性结果 |
|---|---|---|
| **1. 批准 vs 拒绝并发双击（含 Web 页 vs A2A reply 并发）** | 无论来自 Web 审批页、聊天卡片、API Key 还是 A2A `resumeLocalTask`，全部走同一 `ToolApprovalService.decide`，按全局锁序先锁宿主主行再 CAS `tool_approvals WHERE status='PENDING' AND (wait_expires_at IS NULL OR wait_expires_at > now())`。 | 仅 1 条返回 `affected=1` 并触发唯一恢复；另一条返回 `409 CONFLICT`（同单所有能力令牌已原子失效，零脑裂）。 |
| **2. 批准 vs 显式等待上限过期竞态** | 仅当 `wait_expires_at IS NOT NULL` 时发生；决策要求 `wait_expires_at > now()`，Reaper 要求 `wait_expires_at <= now()`，互斥且同锁宿主主行 + `tool_approvals`。 | 严格二选一，绝不分裂。 |
| **3. 恢复 Claim vs 取消 / 过期竞态（R-15）** | `ApprovalResumeDispatcher` 先非锁查最多 10 条 `resume_state='READY'` 候选 `(host_type, host_id)`，再逐条开事务按全局锁序：锁宿主主行（`FOR UPDATE SKIP LOCKED`；`AGENT_RUN` 校验 `status=='WAITING_APPROVAL'`，`SESSION` 校验会话未软删除）→ 锁 `tool_approvals` 校验 `status IN ('APPROVED','REJECTED')`（若 `APPROVED` 还校验 `execution_state=='NOT_STARTED'` 与 `args_sha256`）→ 锁 `tool_approval_checkpoints` 校验 `resume_state=='READY'` → 同事务原子推进宿主态（`AGENT_RUN` 置 `RUNNING`）与 `checkpoint→CLAIMED(epoch+1, lease=now()+60s)`。 | 若 Cancel/Expiry 先提交，Claim 校验失败立即回滚跳过，绝不会执行已取消/已过期宿主的外部工具！ |
| **4. Pause 与超时定时器并发（R-07）** | `AgentRunner.scheduleTimeout`（`:392-400`）与 `runWithTimeout` 共用 `AtomicBoolean completed`；若超时在暂停写库前触发则 `agent.cancel(TIMEOUT)`，`markWaitingApproval`（仅接受 `RUNNING`）失败回滚；若暂停先提交则 `replaceIfUnfinished`（不含 `WAITING_APPROVAL`）被拒绝。 | 严格二选一，绝不产生“既暂停又被标 TIMEOUT”的竞态。 |
| **5. 恢复 Pod 崩溃（三阶段）** | 租约到期后 Reaper 查 `tool_approvals.execution_state`：① `NOT_STARTED`（或 `REJECTED`）→ 安全翻回可认领状态（`AGENT_RUN` 回 `WAITING_APPROVAL`，`checkpoint` 回 `READY`，最多重试 3 次）；② `EXECUTING` → **Fail-Closed** 置 `EXECUTION_UNKNOWN` 终结本回合，绝不自动重放；③ `EXECUTED` → P0 保守报错收尾绝不重放工具（P1 做工具后二次检查点）。 | 外部副作用至多执行 1 次。 |
| **6. 连续多次触发审批（跨天多审批点）** | 恢复后再次命中需审批工具，按全局锁序插入新 `tool_approvals(PENDING)`（旧单已终态，不冲突 `(host_type, host_id)` 局部唯一索引），覆盖更新 `tool_approval_checkpoints`（`checkpoint_version + 1`、`resume_state = 'WAITING'`、`active_elapsed_ms` 仅累加活跃段）。 | 原生支持同一 Run 或同一 Session 跨天任意多次连续审批。 |
| **7. 能力令牌过期 vs 登录态固定页 / 通道 B 跨天直批** | 旧 `#t=` 令牌过期（`tool_approval_tokens.expires_at <= now()`）仅返回 `410 TOKEN_EXPIRED`（带 `can_approve_logged_in=true`），不写 `tool_approvals` 与宿主状态；发起人登录后经固定页 `/approvals/{id}` 或业务方经 API Key 随时推进 `PENDING → APPROVED/REJECTED`。 | 令牌时效与长任务生存彻底解耦。 |
| **8. 聊天会话等待审批期间收到用户新消息 / 空闲驱逐（v0.4 新增）** | ① `InProcessCommandHandler.handleSendMessage`（`:166-214`）先查 `(SESSION, sessionId)` 是否存在 `PENDING` 审批，有则直接拒绝返回 `409 SESSION_WAITING_APPROVAL`（引导用户先批准/拒绝或点取消，防止新 `USER` 消息破坏末尾 `ASSISTANT(tool_calls)` 协议）；② 若等待数天会话被 `cleanupIdleSessions` 驱逐或原 Pod 重启，批准后 `SessionApprovalHostAdapter` 经 `AgentSessionManager.getSession` 触发 `SessionRebuildManager` 在任意 Pod 重建会话并加载 `tool_approval_checkpoints` 续跑。 | 既保护会话 LLM 消息协议完整，又实现会话零内存持有与跨 Pod 恢复。 |
| **9. `PAUSED` 父 Workflow 取消 vs 子 `AgentRun` 批准并发（v0.4 新增）** | `WorkflowRunner.cancelChildren`（`:248-252`）对 `WAITING` 的 `AGENT` 节点调用 `agentRunGateway.cancel(childRunId)`，进入与场景 3 完全相同的 `agent_runs` 行锁 CAS：取消先提交则审批单置 `CANCELLED` 批准返 `409`；批准先提交并认领执行则取消走运行中中断并最终由 `wakeParentFromAgentRun` 安全忽略（父 Workflow 已 `CANCELLED`）。 | 父子两层状态严格一致，绝无孤儿执行。 |

---

### 5.8 失败矩阵与降级路径

| 故障场景 | 处理原则 | 具体行为 |
|---|---|---|
| **Agent 未配置任何 `REQUIRE_APPROVAL` 工具** | 零影响降级 | `ToolApprovalPolicy.AUTO_ALL`，跳过所有审批检查与写表，与现状完全一致。 |
| **审批表/检查点写入失败（DB 故障）** | **Fail-Closed** | 绝不放行执行工具；事务回滚，Run 置 `FAILED`（`APPROVAL_PERSIST_FAILED`），外部工具 0 调用。 |
| **`PublicUrlConfiguration` 未配置（空字符串）** | 相对路径安全降级（R-12） | 返回相对路径 `/approvals/{approvalId}#t={rawToken}`（**仍用 Fragment `#t=`，绝不用 `?t=`**）并打 `WARN` 日志；生产环境建议启动检查非空。 |
| **未登录或非发起人打开审批页 / `#t=` 链接（Q2 已拍板）** | **强制鉴权阻断** | 未登录返 HTTP `401`（SPA 跳转登录并回跳 `/approvals/{id}`）；已登录但 `userId != expected_approver_id` 返 HTTP `403 APPROVAL_APPROVER_MISMATCH`（即使持有有效 `#t=` 令牌也绝不放行）。 |
| **能力令牌过期（用户离线超 24h 后点击旧 `#t=` 链接，v0.3/v0.4）** | 链接失效但**不杀任务** | 在发起人本人已登录前提下返回 HTTP `410 TOKEN_EXPIRED`（Body 附 `approval_status="PENDING"`、`approval_page_url`、`can_approve_logged_in=true`）；前端直接提示“旧快捷链接已过期，任务仍在等待审批”，本人可原地切固定页视图直接审批或重签新链接。 |
| **等待数天后外部 API/MCP 工具被删除或参数不兼容（v0.3）** | **Fail-Closed** | 恢复重建 `ToolRegistry` 时校验冻结目标工具仍存在且标识一致；若已移除或不可达，绝不静默跳过或路由到其他工具，置 `execution_state=SKIPPED` 并向模型返回明确 `[TOOL_UNAVAILABLE_ON_RESUME]` 错误（详见 §5.17.4）。 |
| **等待数天后非持久化 Sandbox 已释放 / 临时文件或外部预签名 URL 过期（R-05 / v0.3）** | 平台文件重物化 + 外部过期明确报错 | 平台托管文件通过永久 `file_id` 在恢复时经 `FileService.downloadUrl`（`:379`）重签有效下载链接；重建 Sandbox 并重挂持久 `/workspace` PVC、幂等重挂 `submit_artifacts`；非持久 `/tmp` 路径或第三方短链失效时向模型返回明确可读错误（详见 §5.17.3）。 |
| **聊天会话跨 Pod 重建失败或已删除（v0.4 新增）** | **Fail-Closed** | `SessionApprovalHostAdapter` 发现会话已软删除则取消审批单；若因配置损坏无法重建则置 `checkpoint.resume_state=FAILED` 并向前端推送 `ErrorEvent`（外部工具 0 调用）。 |
| **检查点反序列化失败（跨版本升级不兼容）** | 向前兼容升级优先，仍不兼容则 **Fail-Closed** | 通过 `checkpoint_version` + 忽略未知字段 + `CheckpointUpgrader` 链保证常规版本升级无缝恢复（§5.17.4）；仅当版本跨度无法迁移时置 `resume_state=FAILED`、宿主置 `FAILED`（`CHECKPOINT_INCOMPATIBLE`）。 |
| **全局应急开关 `approval.feature.enabled=false`** | 运维熔断（Fail-Closed） | 任意宿主命中 `REQUIRE_APPROVAL` 工具直接返回工具拒绝错误（绝不静默降级为自动放行高危工具）；在途挂起审批仍可取消/过期。 |

---

### 5.9 权限与安全设计（v0.4 落实 Q2 强制登录 & Q8 固定页 URL 收口）

#### 5.9.1 两类审批 URL 形态与多令牌强化机制（Q2 + Q8 + R-08 + R-12）

按用户已拍板的 **Q2（必须登录且本人）** 与 **Q8（事件带无密钥固定页 URL + 按需短时 `#t=` 能力链接）**，系统严格区分两类 URL（**二者点开均强制登录且校验为发起人本人**）：

1. **无密钥固定审批页 URL（`approvalPageUrl`）**：`{publicUrl}/approvals/{approvalId}`（相对降级 `/approvals/{approvalId}`）
   - **不含任何秘密令牌**，可安全写入 `app.event_log`、Kafka `app.async_outbox`、聊天会话 `ToolApprovalRequestEvent`、A2A `INPUT_REQUIRED` metadata、邮件/飞书通知卡片乃至订阅方 LLM 渲染输出；
   - **永不过期**（只要审批单仍为 `PENDING`）；发起人离线数小时/数天后点开，登录平台即可直接查看冻结参数并批准/拒绝。
2. **短时能力快捷链接（`auth_url`）**：`{publicUrl}/approvals/{approvalId}#t={rawToken}`
   - 仅在同步 `call` 响应（`pending_approval.auth_url`）或认证接口 `POST /api/approvals/:approvalId/auth-url` 按需签发；
   - 令牌由 `SecureRandom` 生成 **32 字节（256-bit）** Base64URL（前缀 `cap_`），仅将 `SHA-256(token)` 写入 `app.tool_approval_tokens`（默认 TTL 24h，可配 `300..604800s`）；
   - **核心安全定位（Q2 升级）**：令牌保留时效、单次消费、绑定 `(approvalId, args_sha256)` 与防跨请求误批的作用，但**令牌持有本身绝不足以授权**——服务端必须同时校验浏览器登录会话且 `userId == expected_approver_id`！
   - **令牌永不入 URL Query**：只走 `#t=` Fragment（浏览器本地读取并立即 `history.replaceState(null, '', '/approvals/' + approvalId)` 清洗地址栏）与 `POST` JSON Body；响应头强制 `Referrer-Policy: no-referrer`、`Cache-Control: no-store, max-age=0`、`X-Robots-Tag: noindex, nofollow`；绝不接受 `GET` 触发状态变更。
   - **登录跳转安全处理**：若用户未登录直接点击 `/approvals/{id}#t=...`，SPA 先收到 `401` 后将 `#t=` 暂存同源 `sessionStorage`（不拼入登录 URL 参数，绝不发往服务端），并携带经白名单校验的同源相对路径 `returnTo=/approvals/{id}` 跳转登录页；登录返回后即使 `sessionStorage` 无令牌，已登录本人也可直接经固定页完成审批。
   - **多令牌幂等签发 vs 显式轮换（R-08）**：`/auth-url` 默认 `rotate=false` 增签独立令牌行（单审批单未过期未吊销上限 10 条，已过期行不占配额），不作废已有有效链接；`rotate=true` 全量吊销旧令牌；一旦决策/取消/显式等待超时，同单全部令牌原子作废。
   - **严禁 Open Redirect & 脱敏**：拒绝外部绝对 `redirect_uri`；`AgentRunnerModule.java:34` 及审批模块 `log().maskFields(...)` 显式脱敏 `"token"`, `"auth_url"`, `"approval_token"`。

#### 5.9.2 强制鉴权与三模式严格区分矩阵（Q2 已拍板 + v0.5 业务侧委托授权）

> **架构简化收益**：因 Q2 要求所有人类审批入口必须登录，**删除旧稿的 `PublicToolApprovalWebService` 与 `AuthInterceptor.isPublicPath` 公开白名单**！全部 `/api/approvals/*` 均直接经过标准 `AuthInterceptor`（`AuthInterceptor.java:96-114`），并依据 `AuthInterceptor` 已有的 `AuthContext.HUMAN_SESSION_KEY`（`:101-103`）清晰隔离「平台人类发起人（通道 A）」与「业务服务 API Key 认证（通道 B1 / B2）」：

| 授权模式 / 通道 | 认证落点（源码核实） | 权限 / 归属校验规则 | 是否使用 `auth_url` / 固定审批页 | 审计字段 | 典型场景 |
|---|---|---|---|---|---|
| **通道 A：平台人类发起人登录态**（固定页 / 收件箱 / 聊天卡片 / `#t=` 快捷链） | 标准 `AuthInterceptor` 优先调 `sessionIdentity.getUserIdentityOrNull()`（`SessionIdentity.java:47-55`），注入 `AuthContext.USER_ID_KEY` 与 `AuthContext.HUMAN_SESSION_KEY=true`（`AuthInterceptor.java:96-105`）。**未登录直接 401！** | ① 严格校验 **`callerUserId.equals(approval.expectedApproverId)`**（发起人本人），不匹配返 **`403 APPROVAL_APPROVER_MISMATCH`**；② 若 Body 带 `token`（来自 `#t=`），叠加校验哈希/时效/单次（过期返 `410 TOKEN_EXPIRED` + `can_approve_logged_in=true`，不杀任务）；③ 管理员（`AGENT_MANAGE`）默认仅可读/取消，不可代批。 | **是**（固定审批页、离线收件箱与 `#t=` 快捷链均专面向 core-ai 平台人类发起人）。 | `CAPABILITY_URL_AUTHED` 或 `USER_SESSION`；`decided_by = identity.userId` | 发起人点事件里的 `approvalPageUrl`、点同步 `call` 里的 `#t=` 链、离线数天后登录收件箱、聊天窗点审批按钮。 |
| **通道 B1：业务服务内部审批流 / A2A**（非匿名服务间认证） | 标准 `AuthInterceptor` 回落 `RequestAuthenticator`（`AuthInterceptor.java:109`，`Bearer coreai_`/`ctk_`/`cmk_` + 可选 `X-Subuser-Id` 委派），无 `HUMAN_SESSION_KEY`。 | 严格归属校验：仅允许 **`callerUserId.equals(approval.expectedApproverId)`** 或 **`permissionService.ownsApiUser(callerUserId, approval.expectedApproverId)`**（或管理员权限范围内对应规则，普通 Agent 定义 owner 不可跨人代批），否则 `403`；支持 `expected_args_sha256` 二次确认；跨天不依赖能力令牌。A2A `resumeLocalTask`（`ServerA2AService.java:245,254`）汇入本通道。 | **否**（直接凭 API Key 调决策接口；仅当业务想给 core-ai 发起人发快捷链接时才调 `/auth-url`）。 | `API_KEY`（`decided_by`, `decided_key_id`, `decided_ip`, `decision_external_ref`）或 `A2A_REPLY` | 业务系统工单/OA 审批流回调、A2A / AgentHub 回复。 |
| **通道 B2：业务侧委托授权 — 如商家授权（v0.5 正式模式）** | **同通道 B1**：业务服务凭标准 `AuthInterceptor` API Key / 委派身份调用 `POST /api/approvals/:approvalId/decision`。**商家本身不是 core-ai 用户，绝不访问 core-ai 任何登录/审批接口。** | 同通道 B1 归属校验（不是任意 API Key 都能批）；**必须调用 `decision=APPROVE`（或严格委托至 `decide(APPROVE)` 的同鉴权语义别名），不存在匿名或绕过审批门的独立 `resume` 旁路**；强烈建议携带 `external_ref`（业务授权单号/商家 ID）与 `expected_args_sha256` 完成双边对账。 | **绝不使用！** 业务服务不需要也不应调 `/auth-url`，更不能把 `#t=` 链接或 core-ai 固定页发给商家（商家无 core-ai 账号且无法通过 Q2 校验）。业务方自行向商家发放业务系统的授权链接/工单。 | `API_KEY` + **`decision_external_ref`**（如 `merchant_88:auth_001`）+ `decided_key_id` + `decided_ip` + `args_sha256` | 业务 Agent 调业务 `api-tool` 前需等待商家在业务侧授权同意，商家同意后由业务服务回调恢复。 |

#### 5.9.3 URL / 令牌交付与事件可见性隔离（Q8 已拍板）

| 载体 | 携带的 URL 字段 | 是否含明文 `token` | 安全说明与真实交付机制 |
|---|---|---|---|
| **`app.event_log.payload`** | **`approvalPageUrl`**（供 core-ai 发起人）+ 可选 `businessGuideUrl`（纯业务提示，非平台托管） | **严禁！** | 无密钥固定页 URL，可安全落库、分发给授权订阅者与前端渲染；点开强制登录且本人校验。业务侧委托授权场景消费事件里的 `approvalId`/`runId`/`toolName`/`argsPreview`/`argsSha256` 触发自有商家授权流程。 |
| **`app.async_outbox`（Kafka 事件）** | **`approvalPageUrl`** + 可选 `businessGuideUrl` | **严禁！** | Kafka `APPROVAL_REQUIRED` 携带 `approvalId`/`hostType`/`hostId`/`toolName`/`argsSha256`/`approvalPageUrl`/`waitExpiresAt`；业务消费方凭 API Key 直调通道 B 决策（商家授权场景**不要**调 `/auth-url`）。 |
| **会话 SSE `ToolApprovalRequestEvent` & A2A `INPUT_REQUIRED`** | **`approvalPageUrl`** | **严禁！** | 复用既有 `SseEventBridge` 与 `ServerA2AEventAdapter` 实时推送给前端聊天窗/A2A 客户端，渲染「批准/拒绝」按钮或跳转固定审批页。 |
| **`EventTriggerPrompt`（订阅方 LLM 上下文）** | 允许透传无密钥 `approvalPageUrl` 以便下游 Agent 提醒发起人 | **严禁！** | `EventTriggerPrompt.extractGenericUntrustedContent`（`EventTriggerPrompt.java:168-181`）保留敏感键黑名单（`token`/`authUrl`/`auth_url`/`approvalToken`/`approval_token`）作纵深防御。 |
| **同步 `POST /api/agents/:id/call` 响应** | `approval_page_url` + **`auth_url`（`#t=`）** | **是（当场签发 24h 令牌）** | `AgentRunService.awaitRun` 读到 `WAITING_APPROVAL` 时由已鉴权请求线程直接签发 1 枚能力令牌拼入 `AgentCallResponse.pendingApproval`（零内存 handoff，跨 Pod 幂等键可用）；点开该 `auth_url` 仍强制登录且本人（仅适用于 core-ai 发起人，不适用于外部商家）。 |
| **认证接口 `POST /api/approvals/:id/auth-url`** | **`auth_url`（`#t=`）** | **是（按需幂等签发）** | 仅面向 core-ai 平台人类发起人按需换取短时参数绑定快捷链接（默认 `rotate=false`）；业务服务通道（尤其是商家授权）不需要也不应调用该接口。 |
| **离线待审批收件箱 `GET /api/approvals?status=PENDING`** | `approval_page_url` | **无需令牌** | 面向 core-ai 发起人（及业务服务按 API Key 轮询对账）覆盖全部宿主（`AGENT_RUN` + `SESSION`），不面向外部商家。 |
| **应用日志 / OTel Span / `transcript`** | 仅记 `approval_id`、`args_sha256`、`decision_external_ref` | **严禁！** | `log().maskFields` 脱敏。 |

#### 5.9.4 业务侧委托授权集成模式（Delegated Business Approval，如商家授权，v0.5 新增）

针对业务 Agent 调用业务自有 `api-tool`、且实际需要由业务侧向外部主体（例如商家）发起授权的典型场景，架构上明确以下 5 条硬规则：

1. **两层授权职责彻底分离（绝不混淆）**：
   - **第一层：平台审批门（core-ai `REQUIRE_APPROVAL`）**——决定「被冻结的这次工具调用是否允许执行」，由平台 `app.tool_approvals` 状态机 + 数据库 CAS 强制守卫；
   - **第二层：业务侧授权（如商家在业务系统同意授权）**——是业务 `api-tool` 真正被执行时，业务 API 自身对其业务态权限/商家授权凭证的校验；**core-ai 平台不参与、不代替、也无法校验商家授权的真实性**。
2. **业务服务必须调用 `POST /api/approvals/:approvalId/decision`（`APPROVE`）触发恢复（绝无旁路 `resume`）**：
   - 该决策 API 就是触发 Agent 继续 loop 的**唯一合法信号**；严禁提供独立的、匿名的或绕过审批状态机的「仅 resume」快捷接口（否则任何外部调用都能跳过平台门）。
   - 若为方便业务语义表达需要提供一个别名端点（例如 `POST /api/approvals/:approvalId/resume`），其底层**必须**直接委托给 `decide(decision = APPROVE)`——强制经过完全相同的 `AuthInterceptor` API Key 认证、归属校验（`callerUserId == expectedApproverId || ownsApiUser(...)`）、单行 `PENDING → APPROVED` CAS 与审计落库。
   - **商家不接触 core-ai 认证体系**：商家不是 core-ai 用户，不需要也不能登录 core-ai 审批页或打开 `#t=` 能力链接；业务服务在自己系统内完成对商家的链接发放、工单流转与身份校验。
3. **端到端交互闭环（含跨天等待与拒绝分支）**：
   - **挂起与发现**：平台拦截 `api-tool` → 冻结最终参数并暂停（默认 `wait_expires_at = NULL` 无限期等待）→ 发射 `agent.run.waiting_for_input`（`waitingKind=tool_approval`，无 token，含 `approvalId`/`runId`/`toolName`/`argsPreview`/`argsSha256`/`approvalPageUrl`/`waitExpiresAt`）至 `app.event_log` / Kafka `APPROVAL_REQUIRED` outbox（业务方亦可轮询 `GET /api/runs/:runId` 或 `GET /api/approvals?status=PENDING`）。
   - **业务侧找商家授权**：业务服务捕获等待事件 → 根据 `toolName` 与 `argsPreview`/`canonical_args_json` 在业务系统生成商家授权单并向商家发送业务侧链接/通知。
   - **商家同意 → 回调恢复**：商家在业务系统点击同意（哪怕 3 天后）→ 业务服务凭归属 API Key 回调 `POST /api/approvals/:approvalId/decision`（`{ "decision": "APPROVE", "external_ref": "merchant_88:auth_001", "reason": "merchant approved", "expected_args_sha256": "..." }`）→ 平台 CAS `PENDING → APPROVED`（API Key 通道不依赖 24h 能力令牌 TTL，数天后依然成功）并触发跨 Pod 恢复 → 平台以冻结参数调用该业务 `api-tool` 恰好一次 → 业务 API 自身验证商家授权状态通过并返回真实结果 → 模型继续 loop。
   - **商家拒绝 → 回调拒绝**：商家拒绝后业务服务回调 `decision = REJECT`（附 `reason` 与 `external_ref`）→ 平台将 `execution_state` 置 `SKIPPED`（`api-tool` **0 次调用**），按 Q3 语义将结构化拒绝结果回喂模型收尾或终止任务。
4. **「需要平台挂起」与「业务工具自闭环」二选一边界**：
   - 若业务方需要「主 Agent 立刻退出释放线程 + 平台持久挂起等待数天 + `wait_user_approval` 事件」，则在该 `ToolRef` 上配置 `REQUIRE_APPROVAL`，走上述平台门 + 业务回调 `decision` 闭环；
   - 若业务 `api-tool` 自己内部即可完成交互（例如调用即刻返回「请商家先到某链接授权」的普通工具结果由模型转述给用户，不需要平台挂起退出），则**不要**给该 `ToolRef` 配置 `REQUIRE_APPROVAL`——平台不拦截、Agent 直接调工具，自然也就没有主 Agent 退出与 `wait_user_approval` 事件。两者清晰二选一，避免叠加造成双重拦截。
5. **P2 演进候选（Tool-Initiated Wait）**：未来若业务希望工具本身先执行预检（查业务库确认商家是否已授权，已授权直接成功、未授权才由工具自身动态返回 `wait_user_approval` + 业务授权链接 + 业务回调 resume），作为 **P2 候选机制（Tool-Initiated Wait）** 规划；P0 统一以声明式平台审批门为准。

---

### 5.10 事件契约（全宿主统一，含 Q8 无密钥 `approvalPageUrl` 与 v0.5 `businessGuideUrl`）

1. **事件总线 `agent.run.waiting_for_input`（核实 [EventTypes.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/event/EventTypes.java#L13) & [EventCatalog.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/event/EventCatalog.java#L20,L37-L39)）**：
   - 复用 `EventTypes.AGENT_RUN_WAITING_FOR_INPUT = "agent.run.waiting_for_input"`（`waitingKind = "tool_approval"`），由 `AgentRunLifecycleTransitions.parkForApprovalInTransaction(...)` 在暂停事务内写入 `app.event_log`（`dedupe_key = "waiting_approval:" + approvalId`）。
   - 载荷（**带无密钥 `approvalPageUrl`，严禁含明文 `token`**，`argsPreview` 仅作摘要——R-17）：

```json
{
  "waitingKind": "tool_approval",
  "approvalId": "apr_0194...",
  "hostType": "AGENT_RUN",
  "hostId": "run_...",
  "runId": "run_...",
  "agentId": "agt_...",
  "agentName": "BillingAssistant",
  "callId": "call_abc123",
  "toolName": "billing_RefundService_issueRefund",
  "toolSourceType": "api",
  "argsPreview": "{\"amount\":199.0,\"orderId\":\"ORD-991\"}",
  "argsSha256": "e3b0c442...",
  "approvalPageUrl": "https://app.example.com/approvals/apr_0194...",
  "businessGuideUrl": null,
  "waitExpiresAt": null,
  "occurredAt": "2026-12-25T14:00:00Z"
}
```

   - **权威参数与业务提示链接边界**：`argsPreview` 仅作截断摘要（≤2048 字符），审批页权威返回 `app.tool_approvals.canonical_args_json`；`businessGuideUrl` 仅在 `ToolRef.approvalGuideUrl` 配置时透传，属业务侧自定义提示链接（平台不托管不校验，绝不与平台 `approvalPageUrl`/`auth_url` 混淆）；`EventCleanupJob.java:41-50` 仅保留事件日志 14 天，权威待办以 `app.tool_approvals` 与 `GET /api/approvals?status=PENDING` 为准。
2. **Kafka 耐久异步通道**：`AsyncViewMapper.java:24-25` 新增 `EVENT_APPROVAL_REQUIRED = "APPROVAL_REQUIRED"`，在 `AsyncInvocationFinalizer.parkForApprovalWithEpoch` 同事务写入 `app.async_outbox`（带 `approvalId`、`approvalPageUrl`、`businessGuideUrl`、`waitExpiresAt`，无明文令牌）。
3. **会话 SSE 与 A2A 通道（v0.4 纳入 P0）**：
   - 扩展 [ToolApprovalRequestEvent.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/session/ToolApprovalRequestEvent.java#L10-L42) 新增可选字段：`approvalId`、`approvalPageUrl`、`argsSha256`、`waitExpiresAt`（向后兼容旧前端，无明文令牌），经既有 `SseEventBridge` 推送，并伴随 `StatusChangeEvent(sessionId, SessionStatus.WAITING_APPROVAL)`；
   - `A2AEventAdapter.onToolApprovalRequest`（[A2AEventAdapter.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/a2a/A2AEventAdapter.java#L78-L86)）在 `TaskState.INPUT_REQUIRED` 状态事件的 `metadata` 中透传 `approval_id`、`approval_page_url`、`args_sha256`、`wait_expires_at`，供 A2A / AgentHub 客户端展示或直调恢复。

---

### 5.11 API / DTO 契约（`core-ai-api`，全受 `AuthInterceptor` 统一保护）

#### 5.11.1 统一认证审批 WebService（删除旧免登录 `PublicToolApprovalWebService`；v0.5 增 `external_ref` 与语义别名契约）

| 接口 | 路径 | 鉴权（均为 `AuthInterceptor`） | 请求 / 响应契约 |
|---|---|---|---|
| `ToolApprovalWebService` | **`GET /api/approvals`**（全宿主离线收件箱） | 通道 A（登录本人）或 通道 B（API Key + `ownsApiUser`） | Query：`status`（默认 `PENDING`）、`host_type`（可选 `AGENT_RUN`/`SESSION`）、`agent_id`、`limit`（默认 50，最大 200）、`offset`；分页返回当前归属用户全部待审批（含 `approval_id`、`host_type`、`host_id`、`run_id`、`session_id`、`a2a_task_id`、`tool_name`、`created_at`、`waiting_seconds`、`wait_expires_at`、`approval_page_url`、`business_guide_url`、`decision_external_ref`）。 |
| `ToolApprovalWebService` | `GET /api/approvals/:approvalId` | 发起人本人 / 归属 API Key / 管理员只读（`AGENT_MANAGE`） | 返回审批单详情（权威 `canonical_args_json`、`args_sha256`、`host_type`、`host_id`、`wait_expires_at`、`waiting_seconds`、`sandbox_ephemeral_notice`、`business_guide_url`、`decision_external_ref`、`decided_channel`、`decided_key_id`、`can_decide`，不含明文令牌）。非本人非管理员返 `403`。 |
| `ToolApprovalWebService` | **`POST /api/approvals/:approvalId/preview`** | 通道 A（强制登录且本人） | Body `{ "token": "cap_..." }`（`token` 可选：从 `#t=` 快捷链打开时传入做二次校验，从固定页打开可省略）。未登录返 `401`；非本人返 `403`；若传入过期令牌且审批仍 `PENDING` 返 `410 TOKEN_EXPIRED`（附 `approval_status="PENDING"`, `can_approve_logged_in=true`），绝不杀任务；校验通过返回权威冻结参数且不消费令牌。 |
| `ToolApprovalWebService` | **`POST /api/approvals/:approvalId/decision`**（唯一底层决策与恢复入口） | 通道 A（强制登录且本人）或 通道 B1/B2（API Key + `ownsApiUser`） | Body `{ "decision": "APPROVE"\|"REJECT", "reason": "...", "external_ref": "..." (可选，最长 256 字符，记录业务侧授权单号/商家 ID/工单号), "token": "cap_..." (可选), "expected_args_sha256": "..." (可选) }`；校验身份归属（管理员不可代批）→ 若带 `token` 则叠加校验并消费 → 原子 CAS 推进状态、落库 `decision_external_ref` 并吊销同单全部令牌 → 触发宿主恢复。 |
| `ToolApprovalWebService` | `POST /api/approvals/:approvalId/resume`（可选语义别名，v0.5） | **同 `decision`**（绝非旁路！） | 仅作为业务方语义糖，内部严格固定委托至 `decision(APPROVE)`，接受 `{ "external_ref": "...", "reason": "...", "expected_args_sha256": "..." }`，走完全相同的 API Key 鉴权、归属校验、CAS 与审计。 |
| `ToolApprovalWebService` | `POST /api/approvals/:approvalId/auth-url` | 发起人本人 / 归属 API Key（仅面向 core-ai 人类发起人） | Body `{ "rotate": false, "token_ttl_seconds": 86400 }`（`rotate=false` 幂等增签不作废旧有效链，已过期行不占 10 条配额；`rotate=true` 全量吊销重签）；返回 `{ "auth_url": "{publicUrl}/approvals/{id}#t=...", "approval_page_url": "...", "token_id": "...", "token_expires_at": "...", "wait_expires_at": null }`。**业务侧委托授权（商家授权）场景不需要也不应调用该接口。** |
| `ToolApprovalWebService` | `GET /api/runs/:runId/approvals` & `GET /api/sessions/:sessionId/approvals` | 对应 Run / Session 归属者或管理员 | 按宿主查询全部审批历史（含 `decision_external_ref`、`decided_channel`、`decided_key_id`，跨天多审批点全记录可审计）。 |

#### 5.11.2 现有宿主接口兼容与 DTO 扩展

- **`AgentCallResponse`**（[AgentCallResponse.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/run/AgentCallResponse.java#L15-L45)）：新增 `@Property(name = "pending_approval") public PendingApprovalView pendingApproval;`（含 `approval_page_url` 与当场签发的 `auth_url`；点开仍须登录本人）。
- **`AgentRunDetailView`**（[AgentRunDetailView.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/run/AgentRunDetailView.java#L14-L75)）、**`AsyncRunView`** 与 **`SessionInfo`**（`AgentSessionWebServiceImpl.java:213`）：均新增可选 `@Property(name = "pending_approval") public PendingApprovalView pendingApproval;`（`auth_url` 恒为 `null`，提供 `approval_page_url` 与 `canonical_args_json`）。
- **现有会话审批接口桥接**（[AgentSessionWebServiceImpl.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/AgentSessionWebServiceImpl.java#L203-L210)）：`POST /api/sessions/:id/approve` 保持兼容，后端先查 `(SESSION, sessionId, callId)` 是否有持久 `PENDING` 审批，有则直接转调 `ToolApprovalService.decideByHostCall(...)`（校验当前登录用户为 session owner），不再走内存 `PermissionGate`。
- **现有 Workflow 暂停视图**（[WorkflowRunService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowRunService.java#L286-L299)）：在 `WorkflowRun` 详情中补充 `pending_tool_approvals`（汇总 `WAITING` `AGENT` 节点关联子 `AgentRun` 的 `PENDING` 审批与 `approval_page_url`）。

---

### 5.12 宿主无关恢复调度与全宿主适配器机制（v0.4 扩展 Session / A2A / Workflow / Subagent）

#### 5.12.1 跨 Pod 统一认领与分派（`ApprovalResumeDispatcher`）

- **耐久异步路径（`host_type = 'AGENT_RUN' AND invocation_id IS NOT NULL`）**：决策事务将 `app.async_invocation.state` 从 `WAITING_APPROVAL` 翻回 `QUEUED`（清空 `owner_instance`/`lease_until`，**保留 `dispatch_payload`**，并将 `deadline_at` 顺延本次暂停时长 `now() - checkpoint.paused_at`），唤醒 `asyncInvocationWorker.wakePoller()`；Worker 认领进入 `executeClaimed` 后查到关联 `tool_approval_checkpoints` 即走 `AgentRunExecutionCore.resume(...)`。
- **统一跨 Pod 恢复调度器 `ApprovalResumeDispatcher`（覆盖 `AGENT_RUN(invocation_id IS NULL)` 与全部 `SESSION`）**：
  - 挂在 `ToolApprovalRuntimeModule`（每 1s 扫描 + 决策提交后 `afterCommit` 异步唤醒）；
  - 按 **§5.7 全局锁序与共同 CAS** 认领 `app.tool_approval_checkpoints WHERE resume_state = 'READY' AND invocation_id IS NULL`（更新为 `CLAIMED(epoch+1, lease=60s)`），随后按 `host_type` 分派至对应 `ToolApprovalHostAdapter`：
    - `AGENT_RUN` → `AgentRunApprovalHostAdapter`（调用 `AgentRunner.resumeFromCheckpoint`）；
    - `SESSION` → `SessionApprovalHostAdapter`（驱动原 Pod 或跨 Pod 重建的 `InProcessAgentSession` 续跑）。

#### 5.12.2 `AGENT_RUN` 宿主恢复注册清单与 Sandbox 策略（R-05 / R-09）

`AgentRunner.resumeFromCheckpoint(checkpoint, approval)` 启动恢复执行时，完整执行以下 **6 项注册与重建**：

1. **所有权与取消路由注册**：`completions.route(runId, ownershipRegistry, timeoutScheduler)` 重新认领 `SessionOwnershipRegistry`（`finally` 中随 `completions.complete(runId)` 释放）；启动 15s 定时续租 `checkpoint.resume_lease_until`（`LOST` 时立即 `agent.cancel(...)`）。
2. **Sandbox 策略（D17）**：暂停时释放非持久临时沙箱；恢复时按冻结 `sandboxConfig` 重建沙箱（持久 Workspace PVC 自动重挂 `/workspace`），注册 `runAgents.register(runId, agent)`，`SandboxLifecycle` 幂等重挂 `submit_artifacts`（复用 `hasSubmitArtifactsTool:119`，不重复拼接系统消息）。
3. **取消器注册**：`runCanceller.register(runId, agent)`（`finally` 注销）。
4. **超时与三维预算续算（D18 / R-10）**：`effectiveTimeoutSeconds = Math.max(30, RunTimeouts.seconds(definition) - (int)(checkpoint.activeElapsedMs / 1000))`；`AgentHarnessAssembler.applyForResume(...)` 按已耗量重建 `RunBudget`。
5. **Agent 与 Harness 完整重建**：从 `checkpoint.definition_snapshot_json` 经 `AgentRunBuilder.buildAgentForResume(...)` 重建，执行 `AgentPersistence.apply`、`agent.seedTokenUsage` 与 `AgentHarnessSnapshot` Seed。
6. **Trace、工具单次执行与终态联动**：
   - 调用 `AgentRunTracer.resumeAgentWithTrace(...)`（开启 `"agent.run.resume"` Span + `addLink(parentSpanContext)` + 调 `agent.resumeFromApproval`）；
   - 工具执行前 CAS `execution_state: NOT_STARTED → EXECUTING`，走 `ToolExecutor.executeApprovedFrozen` 恰执行 1 次后置 `EXECUTED`；
   - 到达终态后同事务写终态、`checkpoint=COMPLETED/FAILED`、`agent.run.ended`；若 `channel_target_json` 非空则投递频道（G3）；**若该 `AgentRun` 属于 Workflow `AGENT` 节点的子 Run（`workflowRunId != null`），调用 `workflowRunner.wakeParentFromAgentRun(runEntity)` 自动唤醒父 Workflow（见 §5.12.4）！**

#### 5.12.3 `SESSION` 宿主（Chat UI / Desktop / A2A / AgentHub）非阻塞暂停与跨 Pod 恢复（v0.4 新增 P0 核心）

核实 `InProcessAgentSession.java`、`ServerPermissionLifecycle.java`、`PermissionGate.java`、`AgentSessionManager.java`、`SessionRebuildManager.java`、`SessionCommandQueue.java`、`InProcessCommandHandler.java`、`TurnStateRegistry.java`、`ServerA2AService.java`、`A2AEventAdapter.java` 与 `AgentHubService.java`：

1. **策略绑定（取消“全自动放行”盲区）**：
   - `AgentSessionManager.buildAgentForDefinition`（`:231-258`）与 `SessionRebuildManager.doRebuild`（`:320-366`）在构建 `Agent` 时，统一调用 `AgentToolApprovalPolicyResolver.resolve(toolRefs)` 将 `ToolApprovalPolicy` 绑定到 `context.setToolApprovalPolicy(policy)`；
   - `AgentSessionManager.loadToolRefs`（`:397-405`）动态加载工具时同步合并刷新 `context.getToolApprovalPolicy()`，且 `SessionState.tools`（`SessionState.java:43`）与 `SessionState.AgentConfigSnapshot.tools`（`:69`）已完整持久化 `ToolRef` 审批字段，重建零漂移。
   - **与遗留 `PermissionGate` 的关系**：`AgentSessionManager.java:173,213` 与 `SessionRebuildManager.java:360` 中传给 `InProcessAgentSession` 的 `autoApproveAll=true` 仅关闭遗留的 300s 内存阻塞 `PermissionGate`（避免把所有未配置的普通工具也弹阻塞框）；**所有在 Agent 工具配置中标记 `REQUIRE_APPROVAL` 的工具由 `core-ai` 的 `ToolExecutor` 审批门直接拦截，完全不受 `autoApproveAll` 影响！**
2. **非阻塞暂停（释放线程、`TurnStateRegistry` 与允许空闲驱逐）**：
   - 在 `InProcessAgentSession` 新增 `ToolApprovalPauseHandler` 回调（由 `AgentSessionManager` / `SessionRebuildManager` 注入 `SessionApprovalHostAdapter`）；
   - 当 `executeUserInput`（`:385`）、`executeTaskNotifications`（`:417`）或 `executeEventTriggers`（`:450`）中 `agent.run(...)` 返回且 `agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL` 时：
     1. 调用 `pauseHandler.onPaused(agent, pauseState, harnessSnapshot)`：在单事务内按全局锁序写 `app.tool_approvals(host_type='SESSION', host_id=sessionId, expected_approver_id=userId, a2a_task_id=...)` 与 `app.tool_approval_checkpoints(host_type='SESSION', host_id=sessionId, session_turn_id=turnId, session_command_mode=...)`；
     2. 调用 `agent.save(sessionId)` 落盘对话状态（末尾保留 `ASSISTANT(tool_calls)`，无伪造 `TOOL` 消息）；
     3. 发射 `ToolApprovalRequestEvent`（含 `approvalId`, `approvalPageUrl`, `argsSha256`, `waitExpiresAt`，无明文令牌）与 `StatusChangeEvent(sessionId, SessionStatus.WAITING_APPROVAL)`；
     4. 通过 `turnActive.compareAndSet(true, false)` 结束当前执行占用的线程（`TurnStateRegistry` 收到 `WAITING_APPROVAL` 后清除该会话的并发 turn 占用槽，避免长时间占死用户的 `inFlightTurns` 并发配额！），`finishTurn` 释放 `TurnDriver` 线程；
     5. **允许数天等待期零持有**：由于 `hasActiveWork`（`AgentSessionManager.java:273-276`）返回 `false`，`cleanupIdleSessions`（`:368-396`）可正常将长时间无活动的会话驱逐并释放内存、Sandbox 与 `SessionOwnershipRegistry` 租约，状态 100% 安全保存在 PostgreSQL 的 `tool_approvals` + `tool_approval_checkpoints`！
3. **与 `SessionCommandQueue` 的交互（[SessionCommandQueue.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/SessionCommandQueue.java#L24-L160)）**：
   - 挂起期间若用户发来新聊天消息：`InProcessCommandHandler.handleSendMessage`（`:166-214`）先查 `(SESSION, sessionId)` 是否存在 `PENDING` 审批，存在即拒绝并返回 `409 SESSION_WAITING_APPROVAL`（向 SSE 推送友好提示而非覆盖/破坏未完工具调用栈）；
   - 若用户在挂起期间点停止/取消或关闭会话：`InProcessCommandHandler.handleCancelTurn`（`:250-254`）与 `handleCloseSession`（`:256-258`）按全局锁序原子取消该会话的 `PENDING` 审批、检查点与全部令牌；
   - `SessionCommandQueue.CommandMode` 新增最高优先级 **`APPROVAL_RESUME`**（priority 低于/优于 `USER_INPUT`），专用承载已决裁的恢复指令。
4. **跨 Pod 恢复与重建**：
   - `ApprovalResumeDispatcher` 认领 `(SESSION, sessionId)` 的 `READY` 检查点后，调用 `SessionApprovalHostAdapter.resume(checkpoint, approval)`：
     - 若会话当前被另一 Pod 持有（查 `SessionOwnershipRegistry.getOwner(sessionId)`，`:58-60`）：经 `CommandPublisher` / `PgCommandQueue` 投递新命令 `CommandType.RESUME_APPROVAL`（含 `approvalId`、`resumeEpoch`）路由至 Owner Pod；
     - 若会话已被空闲驱逐或原 Pod 已重启（`getOwner == null`）：当前 Pod 直接调用 `sessionManager.getSession(sessionId, null, approval.expectedApproverId)` 触发 `SessionRebuildManager.doRebuild`（`:320-366`）重建会话（恢复 tools、policy、sandbox、listeners 与 `SseEventBridge`），随即调用 `session.enqueueApprovalResume(resumeInput)`！
   - `InProcessAgentSession.executeApprovalResume` 在 `TurnDriver` 上下文中：重新应用 `checkpoint.agent_persistence_json` 与 `AgentHarnessSnapshot`，推送 `StatusChangeEvent(RUNNING)`，执行 `agent.resumeFromApproval(resumeInput)`（CAS `NOT_STARTED→EXECUTING→EXECUTED` 恰执行冻结工具 1 次）→ 流式推送 `TextChunkEvent`/`ToolResultEvent`/`TurnCompleteEvent` 并落盘 `ChatMessageService` → 终结 `checkpoint=COMPLETED`！
5. **A2A / AgentHub 端到端对齐（[ServerA2AService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/a2a/ServerA2AService.java#L186-L296) & [AgentHubService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agenthub/AgentHubService.java#L155-L260)）**：
   - `ServerA2AService` 运行在 `InProcessAgentSession` 之上；暂停发射的 `ToolApprovalRequestEvent` 经 `A2AEventAdapter.onToolApprovalRequest`（`:78-86`）与 `ServerA2AEventAdapter`（`:63-66`）立即将任务置为 `TaskState.INPUT_REQUIRED`（metadata 含 `approval_id`、`approval_page_url`、`args_sha256`、`wait_expires_at`）、持久化到 `A2ATaskRegistry` 并立即释放同步 `future`（零 300s 线程阻塞！）；
   - **双向恢复零脑裂**：
     - 经 A2A `send(taskId, "approve"/"deny")` 或 `AgentHubService.reply` 恢复：`ServerA2AService.resumeLocalTask`（`:258-286`）在已验 `requireSessionOwner` 后不再调用旧 `permissionGate`，改为调用 **`toolApprovalService.decideByHostCall(SESSION, state.contextId, resolvedCallId, ...)`**（通道 B `A2A_REPLY`），通过同一数据库 CAS 触发恢复；
     - 经 Web 固定审批页 / 收件箱 / `#t=` 链接恢复：`SessionApprovalHostAdapter` 恢复会话执行时，若 `checkpoint.a2a_task_id != null`，先将 `A2ATaskRegistry` 中该任务翻回 `TaskState.WORKING` 并重新挂载 `ServerA2AEventAdapter` 监听，使 A2A `getTask` / `AgentHubService.status` 准确反映恢复进度与最终结果（跨 Pod/重启后同样生效）。

#### 5.12.4 Workflow `AGENT` 节点暂停与自动唤醒机制（v0.4 升级 P0，取代原 D19 阻断）

经重读源码核实，Workflow 引擎已具备原生暂停—子任务唤醒底座（[NodeOutcome.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/NodeOutcome.java#L64-L68)、[StoreWorkflowJournal.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/StoreWorkflowJournal.java#L91-L96)、[WorkflowAdvancer.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowAdvancer.java#L181-L183)、[WorkflowRunner.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowRunner.java#L214-L252)），可直接无缝对接：

1. **子 `AgentRun` 暂停 → 父 Workflow 无阻塞 `PAUSED`**：
   - `StoreAgentRunGateway.awaitResult(childRunId)`（`StoreAgentRunGateway.java:107-125`）读到 `child.status == RunStatus.WAITING_APPROVAL` 时，立即跳出轮询返回 `AgentRunResult.waitingApproval(childRunId, ...)`（顺手将 `RunStatus.REJECTED` 补入 `TERMINAL`）；
   - `AgentExecutor.execute`（`AgentExecutor.java:69-77`）识别 `result.waitingApproval()`，返回原生 **`new NodeOutcome.Suspended(child.runId())`**；
   - `StoreWorkflowJournal.recordOutcome`（`:91-96`）自动将该 `AGENT` 节点置为 `NodeRunStatus.WAITING` 并记录 `child_run_id`；`WorkflowAdvancer.classify`（`:181-183`）自动将父 `WorkflowRun` 置为 **`RunStatus.PAUSED`** 并释放 Workflow 驱动线程、节点池线程与租约（跨天等待零持有！）。
2. **子 `AgentRun` 批准恢复终结 → 自动唤醒父 Workflow**：
   - `AgentRunner` 在子 `AgentRun`（携带 `workflowRunId` / `workflowNodeId`，见 `WorkflowTraceContext`，`StoreAgentRunGateway.java:101`）到达终态（`COMPLETED`/`FAILED`/`TIMEOUT`/`CANCELLED`）后，调用新增的 **`WorkflowRunner.wakeParentFromAgentRun(AgentRun child)`**（镜像现有 `WorkflowRunner.wakeParent(WorkflowRun child)`，`:214-243`）：
     - 若子 Run `COMPLETED`：`nodeRunStore.settleWaitingChild(parentRunId, parentNodeId, COMPLETED, child.output, artifactRefs, null, now)`；
     - 若子 Run `FAILED`/`TIMEOUT`/`CANCELLED`：结算节点为 `FAILED_RETRYABLE` 并记录子 Run 错误原因；
     - 调用 `runStore.wakePaused(parentRunId, now)` 将父 `WorkflowRun` 原子从 `PAUSED → PENDING`，`WorkflowRunnerJob` 下一个 tick 自动认领并继续推进后续节点！
3. **父 Workflow 取消级联取消子 Run 与审批单**：
   - `WorkflowRunner.cancelChildren(runId)`（`:248-252`）除级联取消子 `WorkflowRun` 外，同步扫描本 Workflow 中 `status = WAITING AND node_type = 'AGENT' AND child_run_id IS NOT NULL` 的节点，调用 `agentRunGateway.cancel(childRunId)`，原子取消子 `AgentRun`、`tool_approvals(PENDING)`、检查点与全部令牌。
4. **为什么 Workflow 直接工具节点不纳入**：`ApiToolExecutor.java:1-68` 与 `McpToolExecutor.java:1-54` 是 Workflow 静态编排节点（不经过 Agent `ToolRef` 与 `ToolExecutor`），且 Workflow 本身已有原生 `HUMAN_INPUT (mode=approval)` 节点（`WorkflowRunService.java:43-55,263-283`），保持明确非目标。

#### 5.12.5 内联 Subagent P0 边界（消除 `ServerPermissionLifecycle.java:180` 静默放行）

- **彻底移除静默绕过**：现有 `ServerPermissionLifecycle.shouldSkipApproval`（`ServerPermissionLifecycle.java:180`）对 `executionContext.isSubagent()` 直接放行属于典型困惑代理人漏洞。新审批门位于 `ToolExecutor.doExecuteWithCaller` 且对 `isSubagent()` **永不静默放行**；同时 `SubAgentAssembler` 构建子 Agent 时照常解析子 Agent 自身 `ToolRef` 的 `ToolApprovalPolicy`。
- **P0 明确 Fail-Closed 机制与理由**：核实 [SubAgentToolCall.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/SubAgentToolCall.java#L214-L240)，`SubAgentToolCall.getAgentResult`（`:217`）在收到子 Agent 的 `NodeStatus.WAITING_FOR_USER_APPROVAL` 时（外部工具此时已被拦在执行前，**0 次调用**），P0 明确返回结构化失败 `ToolCallResult.failed("[SUBAGENT_APPROVAL_UNSUPPORTED_INLINE] Tool '...' requires user approval, which cannot pause inside a synchronous inline subagent. Use dispatch mode or bind the tool on the top-level agent.")`。
  - **为什么 P0 不做多层嵌套检查点栈上浮**：内联 Subagent 支持并发多子 Agent、多层嵌套（depth N）与 `SESSION` 单例线程（`SubagentThreadRegistry`），递归检查点栈复杂度极高；而派单模式（`DispatchSubAgentToolCall`）创建独立 `AgentRun` 在 P0 天然全功能支持审批。P0 坚持 **Fail-Closed 零静默绕过**，P1/P2 再按需实现嵌套检查点栈上浮。

---

### 5.13 同步 `call`、查询、取消及周边路径行为（v0.4 升级全宿主 P0）

| 路径 / 接口 | 挂起审批时的精确行为 |
|---|---|
| **同步 `POST /api/agents/:id/call` (`AgentRunService.awaitRun`)** | 核实 `AgentRunService.java:211-241`：拆分 `isUnfinished` 为 `isAwaitingCallReturn`（`PENDING/RUNNING/PAUSED`，**不含 `WAITING_APPROVAL`**）与 `isCancellable`（含 `WAITING_APPROVAL`）。暂停提交后 `completions.complete(runId)` 唤醒 `awaitRun`；`awaitRun` 读到 `WAITING_APPROVAL` 当场签发 1 枚 24h 能力令牌，返回 HTTP 200 `AgentCallResponse(status=WAITING_APPROVAL, run_id, pending_approval{approval_page_url, auth_url})`（点开 `auth_url` 仍须登录本人）。 |
| **`POST /api/runs/:id/cancel`、`POST /api/traces/:traceId/stop` 与 `POST /api/async/v1/runs/:runId/cancel`** | `stopByTrace`（`AgentRunService.java:297`）改用 `isCancellable(run.status)`；`AgentRunCanceller.cancelLocal`（`:68`）按全局锁序同事务取消 Run + 审批单 + 检查点 + 全量令牌；`AsyncInvocationService.cancelInvocation`（`:141-162`）新增 `WAITING_APPROVAL` 分支（G1）走 `finalizer.finalizeWaitingApprovalCancel`。 |
| **频道投递 (`AgentRunner.executeAsync`)** | `AgentRunner.java:234-237`：暂停时跳过 `channelDelivery().send(...)`，将 `channel` 存入 `checkpoint.channel_target_json`，待恢复终结后再发送（G3）。 |
| **定时任务防重入 (`AgentRunner.isRunning`)** | **实测陷阱（v0.3 发现）**：`AgentRunner.java:50,334-343` 中 `isRunning` 的 `STALE_RUN_THRESHOLD_SECONDS=1800` 会截断 `query.from`；必须对 `WAITING_APPROVAL` **不设 `from` 时间截断**（`PENDING/RUNNING` 保持 1800s 截断），防止跨天等待的定时任务被重复拉起。 |
| **幂等回执保护 (`AgentRunIdempotencyService` / `CleanupJob`)** | 核实 `AgentRunIdempotencyService.java:86` 默认设 `expiresAt = createdAt + 24h`，`AgentRunIdempotencyCleanupJob.java:16` 调 `PgAgentRunIdempotencyStore.deleteExpired`（`:49`）。`deleteExpired`（`:49`）与 `replaceIfExpired`（`:35`）必须加 `AND NOT EXISTS (SELECT 1 FROM app.agent_runs r WHERE r.id = app.agent_run_requests.run_id AND r.status = 'WAITING_APPROVAL')` 保护；契约同时明确业务方收到 `WAITING_APPROVAL` 后应持久化 `run_id`。 |
| **聊天会话 (`InProcessAgentSession`) & A2A / AgentHub** | **P0 全量接入（Q4 已拍板）**：非阻塞退出 turn、`SessionStatus.WAITING_APPROVAL` / A2A `INPUT_REQUIRED`（含无密钥 `approvalPageUrl`）、挂起期间新消息返回 `409 SESSION_WAITING_APPROVAL`、支持数天空闲驱逐后跨 Pod 重建恢复、A2A reply 与 Web 审批共享同一数据库 CAS（详见 §5.12.3）。 |
| **Workflow `AGENT` 节点 (`AgentExecutor` / `StoreAgentRunGateway` / `WorkflowRunner`)** | **P0 全量接入（Q4 已拍板）**：子 Run 进入 `WAITING_APPROVAL` 返回原生 `NodeOutcome.Suspended(childRunId)` 令父 Workflow 进入 `PAUSED`（零线程占用）；子 Run 恢复终结后由 `WorkflowRunner.wakeParentFromAgentRun` 自动唤醒父 Workflow；父取消级联取消子 Run 与审批单（详见 §5.12.4）。Workflow 直接工具节点（`ApiToolExecutor`/`McpToolExecutor`）保持非目标。 |
| **自动评测 (`EvalAgentRunGateway`)** | `EvalAgentRunGateway.java:42-112` 在 `mergeVariables` 注入 `__eval_mode=true`；`ToolExecutor` 拦截点遇 `__eval_mode=true` 不挂起，默认返回结构化拒绝（或按 eval 配置模拟决策）。 |
| **内联 Subagent (`SubAgentToolCall`)** | **P0 Fail-Closed（绝不静默绕过）**：移除 `ServerPermissionLifecycle.java:180` 对 `isSubagent()` 的放行；`SubAgentToolCall.getAgentResult:217` 拦截 `WAITING_FOR_USER_APPROVAL` 返回明确错误，外部工具 0 次调用（详见 §5.12.5）。 |

---

### 5.14 Transcript、Trace 与可观测性

1. **Transcript（[AgentTranscriptBuilder.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentTranscriptBuilder.java#L24-L65)）**：
   - 暂停落库时持久化截至当前的完整步骤，并在末尾追加 `TranscriptEntry(role="tool", name=toolName, args=canonicalArgsJson, status="WAIT_USER_APPROVAL", result="approvalId=" + approvalId + ", waitExpiresAt=" + (waitExpiresAt == null ? "never" : waitExpiresAt))`（不含明文令牌）。
   - 恢复完成后最终 `transcript` 保留工具真实结果（或 `APPROVAL_DENIED`）。
2. **Distributed Tracing（OTel + Langfuse）**：
   - 暂停段 `agent.run` Span 正常结束并打属性 `agent.status="WAITING_APPROVAL"`、`core_ai.approval_id`、`core_ai.approval_tool`，记录 `(traceId, spanId)` 到检查点。
   - 恢复段通过 `AgentRunTracer.resumeAgentWithTrace` 开启 `"agent.run.resume"` Span 并 **`addLink(parentSpanContext)`**，保留同一 `core_ai.run_id` 与 `session.id`。
3. **关键监控指标**：`tool_approval_created_total`、`tool_approval_tokens_issued_total{channel,rotate}`、`tool_approval_decided_total{decision,channel}`、`tool_approval_wait_duration_seconds`、`tool_approval_expired_total`、`tool_approval_execution_unknown_total`（>0 立即告警）、`agent_run_waiting_approval_gauge`、`agent_run_resume_lag_seconds`。

---

### 5.15 验收用例（可直接映射为自动化测试，共 36 项）

| 编号 | 场景 | 预期结果 |
|---|---|---|
| **T1** | 未配置审批的 API / MCP 工具调用 | 零写审批/令牌/检查点表，直接执行返回 `COMPLETED`，与现行为完全一致。 |
| **T2** | 配置 `REQUIRE_APPROVAL` 的 API Operation（异步 `trigger`） | 外部端点 0 次调用；`agent_runs=WAITING_APPROVAL`；`event_log` 写 `agent.run.waiting_for_input`（携带无密钥 `approvalPageUrl`，不含明文 token）；`agent.getMessages()` 末尾**无伪造 `TOOL` 消息**；线程立即释放。 |
| **T3** | MCP 单工具 ref + 整服 ref 合并进同一 `McpToolProvider` 且 `serverLabel != serverName`（R-04） | 仅配置了 `REQUIRE_APPROVAL` 的工具被拦截，同服未配置工具正常自动执行；整服动态工具按 `getServerName()` 准确命中。 |
| **T4** | 同步 `POST /api/agents/:id/call` 触发审批（R-03） | 不阻塞 600s，立即返回 HTTP 200 `status=WAITING_APPROVAL`、`run_id` 与 `pending_approval`（含无密钥 `approval_page_url` 与当场签发的 `auth_url#t=...`）；幂等键命中另一 Pod 挂起的 Run 同样正常返回；打开 `auth_url` 仍强制登录本人。 |
| **T5** | **通道 A：固定页 `/approvals/{id}` 与 `#t=` 快捷链强制登录校验（Q2/Q8/R-12）** | 多次 `POST /api/approvals/:id/preview` 返回权威 `canonical_args_json` 且不消费令牌；**未登录均返 `401`**；**已登录非发起人（含管理员尝试代批）均返 `403`（即使持有有效 `#t=` 令牌！）**；发起人本人首次批准恢复并恰执行工具 1 次，再次使用同一令牌返 `409/410`。 |
| **T6** | 通道 B：业务服务使用 API Key 批准 / 拒绝（非匿名） | 归属业务服务（`Bearer coreai_`/`ctk_`/`cmk_` + 可选 `X-Subuser-Id` 且满足 `ownsApiUser`）调用 `POST /api/approvals/:id/decision` 成功并审计记 `decided_channel=API_KEY`；跨租户/非归属返回 `403`；`expected_args_sha256` 不匹配返回 `409`。 |
| **T7** | 越权、跨宿主冒充与参数防篡改 | 伪造 `approvalId/hostId/callId/token` 或匿名直调任何审批 API 返回 `401/403`；篡改 DB `canonical_args_json` 导致 `args_sha256` 校验失败时恢复拒绝执行并置 `FAILED`。 |
| **T8** | 拒绝语义（`REJECT`） | 外部工具 0 次调用、`execution_state=SKIPPED`；恢复后将 `[USER_APPROVAL_DENIED]` 喂回模型并正常 `COMPLETED`（配置直终模式则直接结束）。 |
| **T9** | **能力令牌过期 vs 显式等待上限过期（v0.3/v0.4 双寿命解耦）** | **(a) 默认无限等待 + 24h 令牌过期**：模拟推进 25h，发起人本人登录后用旧 `#t=` 令牌调 `/preview` 或 `/decision` 返回 `410 TOKEN_EXPIRED`（附 `approval_status="PENDING"`, `can_approve_logged_in=true`），**审批单仍 `PENDING`、宿主任务仍等待**；本人直接经固定页（不带 token）批准或重签新链接批准后任务成功完成。<br/>**(b) 显式配 `approvalWaitTimeoutSeconds=1800`**：超时后 `ToolApprovalExpiryJob` 置 `EXPIRED` 并按 `onWaitTimeout` 终止为 `TIMEOUT` 或喂回模型继续收尾。 |
| **T10** | 挂起期间取消（覆盖 `/api/runs/:id/cancel`、`/api/traces/:traceId/stop`、`/api/async/v1/runs/:runId/cancel` 及会话 `CANCEL_TURN`/`CLOSE_SESSION`、A2A `cancelTask`） | 所有取消入口均按全局锁序将宿主、审批单置 `CANCELLED`、令牌全作废；随后提交决策返回 `409`。 |
| **T11** | 并发双击（批准 vs 拒绝 / 双批准） | 仅 1 个请求 CAS 成功，工具至多执行 1 次，落败方返回 `409`。 |
| **T12** | 跨 Pod 恢复与重启容灾（含重新注册取消器/ownership/Span Link，R-09） | Pod A 挂起 → 模拟 Pod A 销毁 → 决策落 Pod B → Pod C 认领 checkpoint 并通过 `resumeAgentWithTrace`（带 Span Link）重建完成；恢复期间调用 `cancel` 能成功中断 Pod C 执行。 |
| **T13** | 单轮多工具调用（`[auto1, approve2, approve3]`，R-14） | `auto1` 先执行；`approve2` 暂停且无伪造 `TOOL` 消息（`approve3` 未执行）；批准 `approve2` 执行后遇 `approve3` 再次暂停；批准 `approve3` 后完成 Run。 |
| **T14** | 耐久异步路径（`AsyncInvocationWorker` + Kafka，含 `deadline_at` 顺延，G2） | `AsyncInvocation` 进 `WAITING_APPROVAL`、保留 `dispatch_payload` 且不被 `AsyncLeaseReaperJob` 误收；审批等待超过原 `deadline_at` 后批准仍可成功翻回 `QUEUED` 恢复并产出 `RUN_TERMINAL`。 |
| **T15** | 恢复期工具执行中崩溃（模拟 Lease 过期） | `execution_state == EXECUTING` 时 Reaper 置 `EXECUTION_UNKNOWN` 并终结 Run 为 `FAILED`，**绝不二次调用外部工具**。 |
| **T16** | 令牌防泄露纵深检查（R-20） | 校验 `event_log`、`transcript`、`async_outbox`、LLM messages 与日志无 `cap_` 令牌；单测构造含 `auth_url` 的假 payload 断言 `EventTriggerPrompt` 渲染结果将其剔除。 |
| **T17** | **Harness 完整恢复（R-01 / G4）** | 带 `outcomeGuard` + `requiredEvidenceTools` + `TodoCompletionGuard` + `RunBudget` 的 Agent 在调用证据工具后、在后续审批工具处暂停 → 恢复后原 `query`、已记录 evidence、guard 迭代次数、已耗 token/cost/活跃时间与非 guarded 累计输出全部连续生效，`outcomeGuard` 正确判定不误判缺证据。 |
| **T18** | **Sandbox 暂停释放与恢复重建（R-05）** | 带 Sandbox 的 Agent 暂停后触发释放 → 恢复时重建 Sandbox（持久 Workspace 文件仍在）且 `submit_artifacts` 工具幂等挂载无重复、系统提示词不重复拼接。 |
| **T19** | **Pause 与 Timeout / Cancel 并发竞态（R-07）** | 模拟暂停写库与 `scheduleTimeout` / `cancel` 并发：严格二选一，绝不出现 `WAITING_APPROVAL` 被 `replaceIfUnfinished` 误覆写为终态。 |
| **T20** | **`auth-url` 幂等增签与 `rotate=true` 轮换（R-08）** | 连续两次调用 `POST /api/approvals/:id/auth-url`（默认 `rotate=false`），两次返回的 URL 均能成功预览；调 `rotate=true` 后旧 URL 全部返回 `401/410`，新 URL 有效；超上限返回 `429/400`。 |
| **T21** | **Claim 与 Cancel / Expiry 并发竞态（R-15）** | `ApprovalResumeDispatcher` 认领与用户取消/过期同时发生：共同 CAS 锁宿主主行（`agent_runs` / `chat_sessions`）保证若取消先提交则认领回滚不执行工具，若认领先提交则取消走运行中中断。 |
| **T22** | **冻结参数含 runtime variable 注入（R-16 / R-17）** | 带 `project_id` 自动注入的 API 工具触发审批：`preview` 展示的 `canonical_args_json` 包含 `project_id` 最终值，多次规范化 `args_sha256` 稳定；恢复时即使模拟上下文 `project_id` 变更，外部工具仍严格收到冻结的原始 `project_id`。 |
| **T23** | **暂停时长不耗执行超时与预算扣减（R-10）** | `timeoutSeconds=120` 的 Agent 跑 20s 后暂停等待审批 300s → 恢复后获得约 100s 剩余执行超时（不被 300s 等待饿死），`maxTurns` 从 `turnsUsed` 续算。 |
| **T24** | **带 `ChannelTarget` 的 Run 暂停与恢复延迟投递（G3）** | 带 `ChannelTarget` 的 Run 暂停进入 `WAITING_APPROVAL` 时不向飞书/Slack 发送空结果；待批准恢复并到达终态后正常投递最终结果。 |
| **T25** | **长任务等待 72 小时超 Run `timeoutSeconds` 后恢复（v0.3）** | `timeoutSeconds=300` 的 Agent 执行 40s 后触发审批暂停，期间无任何线程/租约/timeout 定时器/Sandbox 占用；模拟推进时钟 72 小时（远超 300s 与 24h 令牌 TTL），发起人登录经固定页批准后成功恢复，剩余执行超时窗口约 260s、预算与轮次正确续算并顺利 `COMPLETED`。 |
| **T26** | **跨部署版本升级检查点恢复 & 外部工具被移除（v0.3）** | ① 在旧版本 `checkpoint_version=1` JSON 中注入模拟新版本新增未知字段或缺失可选字段，新版本代码成功无损反序列化并恢复；② 等待 3 天后将对应 API/MCP 工具从注册表删除，恢复期检测目标工具缺失后 **Fail-Closed** 置 `execution_state=SKIPPED` 并向模型返回 `[TOOL_UNAVAILABLE_ON_RESUME]`（绝不调用其他工具）。 |
| **T27** | **清理任务红线与幂等回执保护（v0.3）** | 模拟推进时钟至第 30 天，运行 `ToolApprovalCleanupJob`、`AgentRunIdempotencyCleanupJob` 与 `EventCleanupJob`：断言处于 `PENDING` 的审批单（含 `AGENT_RUN` 与 `SESSION`）、`WAITING` 的检查点与关联 `WAITING_APPROVAL` Run 的 `app.agent_run_requests` 行**一行不删**；而 30 天前已终结的审批/过期令牌/大检查点 JSON 正常回收。 |
| **T28** | **离线用户收件箱发现 + 跨天多审批点 + 定时任务防重入（v0.3）** | 定时 Agent 触发 Run 在第 1 天暂停审批 A → 第 1 天 1 小时后（超过 1800s `STALE_RUN_THRESHOLD_SECONDS`）调度再次触发，`AgentRunner.isRunning` 正确判定仍在运行并跳过重入 → 第 3 天离线用户登录查 `GET /api/approvals?status=PENDING` 看到审批 A 并批准 → 执行继续后触发审批 B（第 3 天暂停）→ 第 5 天再次登录批准 B → 最终 `COMPLETED`，两次审批单与累计 `active_elapsed_ms` 均无冲突。 |
| **T29** | **无密钥固定审批页 URL（Q8）+ 强制登录全矩阵（Q2）** | 从 `app.event_log` 取出无密钥 `approvalPageUrl`：① 未登录打开返回 `401`（跳转登录页不泄露任何参数）；② 其他已登录用户打开返回 `403`；③ 管理员打开 `GET` 可只读查看但调 `POST .../decision` 返回 `403`；④ 发起人本人登录打开 `POST .../decision` 成功推进并恢复执行。 |
| **T30** | **聊天会话 `InProcessAgentSession` 非阻塞审批与并发新消息拦截（Q4）** | Chat 会话 Agent 调用 `REQUIRE_APPROVAL` 工具后立即退出 turn（不阻塞 `PermissionGate` 300s）、`TurnStateRegistry` 释放并发槽、SSE 推 `ToolApprovalRequestEvent(approvalId, approvalPageUrl)` + `SessionStatus.WAITING_APPROVAL`；等待期间用户发新消息返回 `409 SESSION_WAITING_APPROVAL`；发起人批准后通过 `CommandMode.APPROVAL_RESUME` 执行冻结工具恰好 1 次并继续流式输出落盘 `ChatMessageService`。 |
| **T31** | **聊天会话跨天驱逐 + 跨 Pod 重建恢复（Q4 + 长任务）** | Pod A 会话挂起进入 `WAITING_APPROVAL` → `cleanupIdleSessions` 驱逐该会话释放内存与 Sandbox 并模拟 Pod A 下线 → 3 天后发起人登录在 Pod B 批准 → Pod C 认领 `(SESSION, sessionId)` 检查点、调 `AgentSessionManager.getSession` 经 `SessionRebuildManager` 重建会话与审批策略、恢复 `tool_approval_checkpoints` 并恰执行工具 1 次完成回合。 |
| **T32** | **A2A / AgentHub 端到端审批与 Web/A2A 并发互斥（Q4）** | `ServerA2AService` / `AgentHubService` 调用含 `REQUIRE_APPROVAL` 工具的 Agent，立即返回 `TaskState.INPUT_REQUIRED`（metadata 含 `approval_id` 与无密钥 `approval_page_url`，不阻塞 300s）；同时并发调用 A2A `reply(approve)` 与 Web `POST /api/approvals/:id/decision(REJECT)`，数据库 CAS 保证严格二选一（一个 `200`、一个 `409`），工具至多执行 1 次且 `A2ATaskRegistry` 最终准确到达 `COMPLETED` 或按拒绝收尾。 |
| **T33** | **Workflow `AGENT` 节点原生 `PAUSED` 暂停、自动唤醒与级联取消（Q4）** | ① Workflow `AGENT` 节点派发子 `AgentRun` 命中 `REQUIRE_APPROVAL` → `AgentExecutor` 返回 `NodeOutcome.Suspended(childRunId)` → 父 Workflow 进 `RunStatus.PAUSED` 释放驱动线程与租约 → 2 天后发起人批准子 Run → 子 Run `COMPLETED` 后 `WorkflowRunner.wakeParentFromAgentRun` 自动唤醒父 Workflow 继续后续节点并 `COMPLETED`；② 另测父 Workflow 在 `PAUSED` 期间被取消时级联取消子 Run、`tool_approvals` 与全部令牌。 |
| **T34** | **内联 Subagent Fail-Closed 阻断（消除 `ServerPermissionLifecycle:180` 静默放行，Q4）** | 父 Agent 调用挂载了 `REQUIRE_APPROVAL` 工具的内联 `SubAgentToolCall`：绝不因 `isSubagent()` 放行，目标外部端点收到 **0 次**调用，`SubAgentToolCall.getAgentResult` 返回明确 `[SUBAGENT_APPROVAL_UNSUPPORTED_INLINE]` 错误。 |
| **T35** | **业务侧委托授权（如商家授权）全链路 + 跨 3 天回调 + 归属校验 + 零明文令牌（v0.5）** | ① Agent 调用配置了 `REQUIRE_APPROVAL` 的业务 `api-tool` → 平台挂起（默认无限等待，`api-tool` 0 次调用）→ 业务服务通过事件/轮询发现等待（不调用 `/auth-url`）；② 模拟推进时钟 3 天（远超 24h 能力令牌 TTL），商家在业务系统完成授权（全程未登录 core-ai）；③ 非归属 API Key 调 `POST /api/approvals/:id/decision` 返回 `403`；④ 归属业务服务凭 API Key 调 `POST /api/approvals/:id/decision(APPROVE, external_ref="merchant_88:auth_001", expected_args_sha256)`（或别名 `/resume`）→ 平台 CAS 推进并按冻结参数恰好调用该业务 `api-tool` 1 次 → 业务 API 校验商家授权通过返回成功 → 模型完成推理 `COMPLETED`；⑤ 断言 `GET /api/approvals/:id` 返回 `decided_channel="API_KEY"`、`decision_external_ref="merchant_88:auth_001"`，且 `event_log`、日志与 `transcript` 均无明文 `cap_` 令牌。 |
| **T36** | **业务侧商家拒绝授权（v0.5）** | 业务侧商家在业务系统拒绝授权 → 归属业务服务凭 API Key 调 `POST /api/approvals/:id/decision(REJECT, reason="merchant_declined", external_ref="merchant_88:deny_002")` → 平台将 `execution_state` 置 `SKIPPED`、`decision_external_ref` 落库，目标业务 `api-tool` 收到 **0 次**调用，按 Q3 语义将拒绝结果喂回模型收尾或直接终止。 |

---

### 5.16 P0 / P1 / P2 分期规划与文件级落点（v0.4 按 Q4 全宿主升入 P0）

#### 分期路线图

| 期次 | 目标范围 | 关键交付 |
|---|---|---|
| **P0（`core-ai-server` 通用全宿主闭环，Q4 已拍板）** | **宿主无关通用审批底座** + **全宿主适配器**：① 异步/同步 `AgentRun`（`AgentRunner`）；② 耐久多 Pod Worker（`AsyncInvocationWorker`）；③ 聊天会话 `InProcessAgentSession`（Chat UI / Desktop 非阻塞暂停与跨 Pod 重建恢复）；④ A2A / AgentHub（`ServerA2AService` / `AgentHubService`）；⑤ Workflow `AGENT` 节点（`NodeOutcome.Suspended` 暂停 + 子 Run 终结自动唤醒）；⑥ 内联 Subagent 消除静默绕过（Fail-Closed）与 Eval 防护；⑦ 强制登录双通道（Q2）+ 无密钥固定审批页 URL 事件与按需短时 `#t=` 链接（Q8）+ 长任务离线收件箱与清理红线。 | 见下表全部 P0 文件落点。 |
| **P1（长任务运维深化与体验增强）** | 工具执行后二次检查点（减少 `EXECUTED` 后崩溃重跑概率）；等待超 7 天检查点冷下沉对象存储；长等待阶梯提醒事件（24h/72h 温和提醒不杀任务）；内联 Subagent 多层嵌套检查点栈上浮（如需）；Workflow `pending_tool_approvals` 聚合面板优化。 | 增量扩展 `ToolApprovalCleanupJob`、`SubAgentToolCall` 与前端看板。 |
| **P2（增强治理）** | 同轮多工具合并单页批量审批；**工具自身发起等待（Tool-Initiated Wait：业务工具先预检，未获外部商家授权时动态返回 `wait_user_approval` + 业务授权链接 + 业务回调 resume）**；按参数条件触发审批；多审批人/审批组；短 TTL 沙箱保活开关；`BUILTIN`/`LLM_CALL` UI 暴露；编辑参数后再批准（Edit-before-Approve）。 | 扩展 `ToolApprovalPolicy`、工具动态等待契约与多审批批处理模型。 |

#### P0 文件级落点清单（全部 `file:line`、可见性与调用链已于 2026-12-25 逐条重读机核）

| 模块 | 文件路径与实测行号 | 改动内容与可见性/调用链核实 |
|---|---|---|
| `core-ai` | [ToolCallResult.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolCallResult.java#L52-L365) | 新增 `Status.WAIT_USER_APPROVAL`（`:359`）、`waitUserApproval(...)`、`isWaitingUserApproval()`。 |
| `core-ai` | [NodeStatus.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/NodeStatus.java#L6-L13) & [Node.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/Node.java#L231-L244) | `NodeStatus` 新增 `WAITING_FOR_USER_APPROVAL`；`Node.aroundExecute`（`private`, `:231`）遇暂停态跳过 `afterAgentRun` 改调 `afterAgentPaused`。 |
| `core-ai` | `core-ai/src/main/java/ai/core/tool/approval/*`（新增） | 宿主无关原语：`ToolApprovalMode`、`ToolApprovalPolicy`、`ToolApprovalRule`、`ToolApprovalPauseHandler`、`ApprovedCallReceipt`、`AgentPauseState`、`AgentHarnessSnapshot`、`ApprovalResumeInput`、`CanonicalToolArguments`。 |
| `core-ai` | [McpToolCall.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/mcp/McpToolCall.java#L17-L28) | 新增 `public String getServerName()` 返回 `serverName`（`lookupKey`），与 `getServerLabel()`（`:24`）清晰分离（R-04）。 |
| `core-ai` | [ExecutionContext.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/ExecutionContext.java#L50-L448) | 新增 `toolApprovalPolicy`、`pauseState` 字段及 `public` 访问器。 |
| `core-ai` | [ToolExecutor.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolExecutor.java#L53-L251) | `execute`（`public`, `:86-101`）遇 `WAIT_USER_APPROVAL` 跳过 `afterTool`（R-14）；`doExecuteWithCaller`（`private`, `:158-208`）在 `validate`（`:167`）后拦截并冻结最终 `args`（R-16，对 `isSubagent()` 绝不跳过）；新增 `public executeApprovedFrozen(...)` 跳过二次注入并复核 `args_sha256`；复用 `:53-55,227-235` 规范化序列化逻辑。 |
| `core-ai` | [ToolOrchestration.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolOrchestration.java#L62-L241) | `partition`（`private`, `:80-108`）将需审批工具标 `group=null`；`executeOne`（`private`, `:213-229`）与 `executeBatch/buildMessages`（`:110-134,231-241`）遇 WAIT 返回空列表不造 `TOOL` 消息；`execute`（`public`, `:62-78`）中断后续批次保存 `remainingCalls`（R-14）。 |
| `core-ai` | [Agent.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/Agent.java#L116-L189) & [AgentCompletionGuardRunner.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/AgentCompletionGuardRunner.java#L34-L125) | `runTurnsLoop`（`private`, `:159-178`）遇 `WAITING_FOR_USER_APPROVAL` 捕获 `AgentHarnessSnapshot` 并 `break`；`finish`（`:112-125`）跳过 `MaxTurnsExceeded`；新增 `public String resumeFromApproval(ApprovalResumeInput)` 与 `AgentCompletionGuardRunner.forResume`（R-01/G4）。 |
| `core-ai` | [RunHarnessState.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/guard/RunHarnessState.java#L56-L138) & [RunEvidenceCollector.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/guard/RunEvidenceCollector.java#L10-L37) & [TodoStateTracker.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/todo/TodoStateTracker.java#L132-L160) & [TokenBudget.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/budget/TokenBudget.java#L120) & [CostBudget.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/budget/CostBudget.java#L80) | 新增 `restore` / `restoreFrom` Seed SPI，复用 `TokenBudget.record`（`:120`）与 `CostBudget.recordMicros`（`:80`）完整恢复 evidence/guard/todo/三维预算（R-01/R-10）。 |
| `core-ai` | [SubAgentToolCall.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/SubAgentToolCall.java#L214-L240) | `getAgentResult`（`private`, `:217`）拦截 `subAgentStatus == NodeStatus.WAITING_FOR_USER_APPROVAL`，返回明确 Fail-Closed 错误（外部工具 0 调用，Q4）。 |
| `core-ai` | [InProcessAgentSession.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/InProcessAgentSession.java#L116-L148,L220-L465,L521-L526) & [SessionCommandQueue.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/SessionCommandQueue.java#L24-L160) & [ServerPermissionLifecycle.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/ServerPermissionLifecycle.java#L178-L225) & [A2AEventAdapter.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/a2a/A2AEventAdapter.java#L78-L86) | `InProcessAgentSession` 注入 `ToolApprovalPauseHandler`，`executeUserInput/TaskNotifications/EventTriggers`（`:385,417,450`）遇 `WAITING_FOR_USER_APPROVAL` 非阻塞持久化、推 `ToolApprovalRequestEvent` + `SessionStatus.WAITING_APPROVAL` 并释放 `turnActive`；`SessionCommandQueue` 新增 `CommandMode.APPROVAL_RESUME` 供 `executeApprovalResume` 调 `agent.resumeFromApproval`；`ServerPermissionLifecycle.afterTool`（`:207-225`）显式识别 `wait_user_approval`；`A2AEventAdapter.onToolApprovalRequest`（`:78-86`）在 `INPUT_REQUIRED` metadata 透传 `approval_id`/`approval_page_url`/`args_sha256`/`wait_expires_at`（Q4）。 |
| `core-ai` | [EventTriggerPrompt.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/event/EventTriggerPrompt.java#L168-L181) | `extractGenericUntrustedContent`（`private static`, `:168`）增加敏感字段黑名单过滤（`token`/`authUrl`/`auth_url` 等）作为纵深防御，保留无密钥 `approvalPageUrl`（R-20/Q8）。 |
| `core-ai-api` | [RunStatus.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/run/RunStatus.java#L8-L27) & [AsyncInvocationStatus.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/async/AsyncInvocationStatus.java#L10-L31) & [SessionStatus.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/session/SessionStatus.java#L8-L15) & [ToolApprovalRequestEvent.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/session/ToolApprovalRequestEvent.java#L10-L42) | 三处状态枚举均新增 `WAITING_APPROVAL`；`ToolApprovalRequestEvent` 新增可选 `approvalId`、`approvalPageUrl`、`argsSha256`、`waitExpiresAt`。 |
| `core-ai-api` | [ToolRefView.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/tool/ToolRefView.java#L11-L21) & [AgentCallResponse.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/run/AgentCallResponse.java#L15-L45) & [AgentRunDetailView.java](file:///D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/run/AgentRunDetailView.java#L14-L75) & `AsyncRunView` & `SessionInfo` | 扩展 `ToolRefView` 审批字段（含可选 `approval_guide_url`，无 `require_login_match`）；Run/Async/Session 视图新增可选 `pendingApproval`；新增统一认证接口 **`ToolApprovalWebService`**（含 `GET /api/approvals`、`POST .../preview`、`POST .../decision`（支持可选 `external_ref`）、可选语义别名 `POST .../resume`、`POST .../auth-url`、`GET /api/runs/:id/approvals`、`GET /api/sessions/:id/approvals`；**不再需要免登录 `PublicToolApprovalWebService`**）。 |
| `core-ai-server` | `db/migration/V83__tool_call_user_approval.sql`（新增） | 创建宿主无关三表 `app.tool_approvals`（含 `host_type`/`host_id`、可空 `run_id`/`session_id`、`decision_external_ref`、`business_guide_url`）、`app.tool_approval_tokens`、`app.tool_approval_checkpoints`（主键 `(host_type, host_id)`）及索引。 |
| `core-ai-server` | [ToolRef.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/domain/ToolRef.java#L70-L115) & [RunStatus.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/domain/RunStatus.java#L6-L22) | `ToolRef` 新增审批字段与 `equals/hashCode`（`:100`，无 `requireLoginMatch`）；`RunStatus` 新增 `WAITING_APPROVAL`。 |
| `core-ai-server` | [AgentViewHelper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/AgentViewHelper.java#L207-L230) & [AgentUpdateHelper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/AgentUpdateHelper.java#L18-L78) & [AgentSessionWebServiceImpl.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/AgentSessionWebServiceImpl.java#L68-L86,L203-L210) | 统一 `ToolRef`/`ToolRefView` 双向映射与校验（含会话侧 `toToolRefView/toToolRefs:68-86`）；`AgentSessionWebServiceImpl.approve`（`:203-210`）桥接至 `ToolApprovalService.decideByHostCall`（Q4）。 |
| `core-ai-server` | [InternalApiToolLoader.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/tool/InternalApiToolLoader.java#L323-L325) & [ToolRefResolutionService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/tool/ToolRefResolutionService.java#L200-L360) | 提升 `functionCallName`（当前 `private`, `:323`）为 `public static`；抽取 `McpRefKeys.resolveLookupKey` 与 `AgentToolApprovalPolicyResolver` 共用（R-04）。 |
| `core-ai-server` | [PgAgentRunStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/PgAgentRunStore.java#L132-L245) & [AgentRunLifecycleTransitions.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/event/AgentRunLifecycleTransitions.java#L110-L225) | 按 §5.6.3 精确守卫矩阵新增 `markWaitingApproval` / `claimRunningFromWaiting` / `expireWaitingApproval`，保持 `replaceIfUnfinished`（`:132`）与 `reconcileIfUnfinished`（`:236`）不含 `WAITING_APPROVAL`（R-07）；`parkForApprovalInTransaction` 写入带无密钥 `approvalPageUrl` 的 `agent.run.waiting_for_input`。 |
| `core-ai-server` | [AgentRunBuilder.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunBuilder.java#L162-L250) & [AgentHarnessAssembler.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentHarnessAssembler.java#L49-L160) & [SandboxLifecycle.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/sandbox/SandboxLifecycle.java#L119-L181) & [AgentTranscriptBuilder.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentTranscriptBuilder.java#L24-L65) | `buildAgent`（`package-private`, `:162`）绑定 `ToolApprovalPolicy`；新增 `buildAgentForResume` 与 `AgentHarnessAssembler.applyForResume`（R-01/R-10）；`SandboxLifecycle` 幂等工具重挂（R-05）；`AgentTranscriptBuilder` 补充 `WAIT_USER_APPROVAL` 渲染。 |
| `core-ai-server` | [AgentRunTracer.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunTracer.java#L67-L160) & [RunCompletionRegistry.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/RunCompletionRegistry.java#L27-L63) | `AgentRunTracer` 新增 `package-private resumeAgentWithTrace`（Span Link + 调 `agent.resumeFromApproval`，R-09）；`RunCompletionRegistry.route`（`:27`）供 resume 重新认领 `SessionOwnershipRegistry`。 |
| `core-ai-server` | [AgentRunner.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunner.java#L50,L178-L400) & [AgentRunCanceller.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunCanceller.java#L68-L77) | `runWithTimeout`（`private`, `:280`）识别暂停态、`finally` 取消 `timeout` 并唤醒 `completions`；`executeAsync`（`:225-238`）暂停时跳过 `channelDelivery`（G3）；`resumeFromCheckpoint` 完整注册并在 Workflow 子 Run 终结后调 `workflowRunner.wakeParentFromAgentRun`（Q4）；`isRunning`（`:50,334-343`）对 `WAITING_APPROVAL` 去掉 1800s 截断；`cancelLocal`（`:68`）联动取消审批与令牌。 |
| `core-ai-server` | [PgAgentRunIdempotencyStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/PgAgentRunIdempotencyStore.java#L35,L49) & [AgentRunIdempotencyCleanupJob.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunIdempotencyCleanupJob.java#L16-L18) & `ToolApprovalCleanupJob`（新增） | `replaceIfExpired`（`:35`）与 `deleteExpired`（`:49`）加 `NOT EXISTS` 保护跳过 `WAITING_APPROVAL` Run；新增 `ToolApprovalCleanupJob` 红线禁删任何 `PENDING`/`WAITING` 记录。 |
| `core-ai-server` | [FileService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/file/FileService.java#L286-L288,L367-L389) | 恢复重建附件/多媒体引用时按永久 `file_id` 调 `resolve`（`:286`）+ `downloadUrl`（`:379`）/`publicUrl`（`:389`）现签有效凭证。 |
| `core-ai-server` | [AgentRunService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunService.java#L78-L315) & [AgentRunViewMapper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunViewMapper.java#L21-L55) & [RunStatusViews.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/RunStatusViews.java#L12-L16) | 拆分 `isUnfinished`（`:239`）为 `isAwaitingCallReturn` 与 `isCancellable`（R-06）；`awaitRun`（`:211`）遇 `WAITING_APPROVAL` 当场签发 1 枚能力令牌组装 `AgentCallResponse`（R-03）。 |
| `core-ai-server` | [AgentRunExecutionCore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunExecutionCore.java#L163-L295) & [AsyncInvocationWorker.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationWorker.java#L172-L265) & [AsyncInvocationFinalizer.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationFinalizer.java#L74-L114) & [AsyncInvocationService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationService.java#L141-L162) & [AsyncInvocationStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationStore.java#L14-L61) & [PgAsyncInvocationStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/PgAsyncInvocationStore.java#L103-L313) & [AsyncViewMapper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncViewMapper.java#L24-L80) | 全链路支持 `WAITING_APPROVAL`：`ExecutionOutcome` 新增 `WAITING_APPROVAL` + `resume(...)`；`parkForApprovalWithEpoch` 保留 `dispatch_payload` 并写带 `approvalPageUrl` 的 `APPROVAL_REQUIRED` outbox；`requeueFromWaitingApproval` 顺延 `deadline_at`（G2）；`cancelInvocation` 补 `WAITING_APPROVAL` 分支（G1）；`AsyncLeaseReaperJob`（`:62-80`）不误收 `WAITING_APPROVAL`。 |
| `core-ai-server` | [AgentSessionManager.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java#L173,L213,L231-L258,L368-L405) & [SessionRebuildManager.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionRebuildManager.java#L264-L370) & [InProcessCommandHandler.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/InProcessCommandHandler.java#L112-L132,L166-L273) & [TurnStateRegistry.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/TurnStateRegistry.java#L56-L120) & [SessionOwnershipRegistry.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/SessionOwnershipRegistry.java#L36-L85) | `buildAgentForDefinition`/`doRebuild`/`loadToolRefs` 统一绑定 `ToolApprovalPolicy` 与 `ToolApprovalPauseHandler`；`InProcessCommandHandler` 增 `CommandType.RESUME_APPROVAL`，`handleSendMessage`（`:166`）遇 `PENDING` 审批返 `409 SESSION_WAITING_APPROVAL`，`handleCancelTurn/CloseSession`（`:250-258`）联动取消审批；`TurnStateRegistry` 收到 `SessionStatus.WAITING_APPROVAL` 释放并发 turn 槽允许 `cleanupIdleSessions` 安全驱逐并跨 Pod 重建（Q4）。 |
| `core-ai-server` | [ServerA2AService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/a2a/ServerA2AService.java#L186-L296) & [ServerA2AEventAdapter.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/a2a/ServerA2AEventAdapter.java#L63-L66) & [AgentHubService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agenthub/AgentHubService.java#L155-L175) | `resumeLocalTask`（`package-private`, `:258-286`）改走 `ToolApprovalService.decideByHostCall(SESSION, ...)` 与 Web 审批共享同一数据库 CAS；Web 审批恢复带 `a2a_task_id` 的会话时同步更新 `A2ATaskRegistry` 为 `WORKING` 并重挂 `ServerA2AEventAdapter`（Q4）。 |
| `core-ai-server` | [StoreAgentRunGateway.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/StoreAgentRunGateway.java#L42,L107-L125) & [AgentExecutor.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/executor/AgentExecutor.java#L60-L81) & [WorkflowRunner.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowRunner.java#L214-L252) & [WorkflowRunService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowRunService.java#L286-L299) | `StoreAgentRunGateway.awaitResult`（`:107-125`）遇 `WAITING_APPROVAL` 返回 `waitingApproval`（并补 `REJECTED` 至 `TERMINAL:42`）；`AgentExecutor.execute`（`:60-81`）返回原生 `NodeOutcome.Suspended(childRunId)`（`NodeOutcome.java:64-68` → `StoreWorkflowJournal.java:91-96` 置节点 `WAITING`、父 Workflow `PAUSED`）；`WorkflowRunner` 新增 `wakeParentFromAgentRun` 镜像 `wakeParent`（`:214-243`）并在 `cancelChildren`（`:248-252`）级联取消 `WAITING` `AGENT` 子 Run（Q4）。 |
| `core-ai-server` | [AuthInterceptor.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/auth/AuthInterceptor.java#L96-L114) & [SessionIdentity.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/session/SessionIdentity.java#L47-L55) & [PublicUrlConfiguration.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/artifact/PublicUrlConfiguration.java#L6-L20) | **无需修改 `AuthInterceptor.isPublicPath`！** 全部 `/api/approvals/*` 均走 `AuthInterceptor:96-114`（优先 `SessionIdentity.getUserIdentityOrNull()` 填 `HUMAN_SESSION_KEY`，回落 API Key），在 `ToolApprovalWebServiceImpl` 强校验身份与归属（Q2）；`PublicUrlConfiguration` 新增 `toolApprovalPageUrl(approvalId)`（无密钥固定页）与 `toolApprovalCapabilityUrl(approvalId, rawToken)`（`#t=` 快捷链）。 |
| `core-ai-server` | [ServerApp.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/ServerApp.java#L68,L216-L250) & [AgentRunnerModule.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/AgentRunnerModule.java#L31-L60) | `loadRunStoreModules()` 内加载 `ToolApprovalStoreModule`；`AgentRunnerModule` 与 Session/Workflow 模块前绑定通用 `ToolApprovalService`，`loadMessagingAndAsyncModules()` 后加载 `ToolApprovalRuntimeModule`（`ApprovalResumeDispatcher` / `ToolApprovalExpiryJob` / `ToolApprovalCleanupJob`）；`maskFields`（`:34`）加 `"token"`, `"auth_url"`, `"approval_token"`。 |
| `core-ai-frontend` | [AgentEditor.tsx](file:///D:/core-ai/core-ai-frontend/src/pages/agents/AgentEditor.tsx#L1985-L2180) & 新增 `pages/approvals/ApprovalPage.tsx` & `pages/approvals/PendingApprovalsPage.tsx` & 聊天消息审批卡片组件 | 工具配置区增加审批开关、链接有效期（默认 24h）与可选等待超时（默认永不超时，已移除 `require_login_match`）；审批页统一要求登录（401 跳登录页回跳 `/approvals/:id`、403 提示非发起人、410 令牌过期提示原地切固定页直接审批）；新增全宿主待审批收件箱页；聊天 UI 收到 `ToolApprovalRequestEvent` 渲染带固定审批页链接与就地批准/拒绝按钮的卡片。 |

---

### 5.17 长任务 / 延迟授权（数小时至数天）专项机制与不变量（v0.3 新增专章）

用户明确提出的核心硬约束：**「设计这个的一个目标就是对于一个场（长）任务 用户无法及时做出授权动作」**。当一个长任务跨夜、跨周末甚至跨休假等待数小时至数天时，系统不能只把「暂停-恢复」当作 30 分钟内的短挂起，而必须把「跨天等待、零资源持有、令牌过期不杀任务、跨版本恢复、离线再发现」作为一等架构原则。本节给出 7 项机制性落点与逐项源码核实。

#### 5.17.1 等待期零持有成本（全链路资源释放核实）

长任务等待数天期间，Pod 内存、线程池、并发槽位、LLM 连接与分布式租约的持有成本必须严格为 **0**，全部状态仅以 PostgreSQL 行记录存在：

| 运行时资源 | 源码位置核实 | 挂起为 `WAITING_APPROVAL` 时的释放保证 |
|---|---|---|
| **Worker 线程 & `maxConcurrentRuns` 并发槽** | `AgentRunner.java:186-205` / `AsyncInvocationWorker.java:172-240` | `Agent.runTurnsLoop` 收到 `WAIT_USER_APPROVAL` 立即 `break` 返回；`AgentRunner` 提交挂起事务后退出任务，释放执行线程与信号量；`AsyncInvocationWorker` 在 `parkForApprovalWithEpoch` 提交后结束当前轮询执行并释放并发槽。 |
| **Run 超时定时器（`ScheduledFuture`）** | `AgentRunner.java:280-296,392-400` | `runWithTimeout` 的 `finally` 块必然执行 `timeout.cancel(false)`，取消 JVM 定时器，绝不在等待数小时后触发假超时。 |
| **`RunCompletionRegistry` & `SessionOwnershipRegistry`（跨 Pod 路由租约）** | `RunCompletionRegistry.java:27-45,56-63` | 暂停落库提交后 `AgentRunner` 调用 `completions.complete(runId)`：立刻唤醒正在等待的同步 `call` 线程、取消 `renewal` 定时续租任务，并调用 `owners.release(runId)` 释放 Redis/DB 所有权租约。 |
| **`AgentRunCanceller` / `runAgents` 内存映射** | `AgentRunner.java:264-275` | `executeAgent` 的 `finally` 块自动注销 `runCanceller.unregister(runId)` 与 `runAgents.unregister(runId)`，等待期间不在任何 Pod 保留 `Agent` 对象堆引用（零内存泄漏）。 |
| **`AsyncInvocation` 租约与 `AsyncLeaseReaperJob`** | `PgAsyncInvocationStore.java:31,296` / `AsyncLeaseReaperJob.java:43,51` | `parkForApprovalWithEpoch` 将 `state='WAITING_APPROVAL'`、`owner_instance=NULL`、`lease_until=NULL`（保留 `dispatch_payload`）；Reaper 只扫描 `LEASED/RUNNING`（超租约）与 `QUEUED`（超 `deadline_at`），不触碰 `WAITING_APPROVAL`。 |
| **Sandbox 容器** | `RunSandboxReleaseScheduler.java:29-39` / `AgentRunner.java:191-197` / `AgentSessionManager.java:368-396` | Run 暂停即触发既有沙箱释放调度；会话暂停后释放 `TurnStateRegistry` 并发槽，`cleanupIdleSessions` 可按空闲阈值安全驱逐会话并释放内存、Sandbox 与 `SessionOwnershipRegistry` 租约；Workflow `AGENT` 节点经 `NodeOutcome.Suspended` 令父 Workflow 进入 `PAUSED` 并释放驱动线程与租约（零资源持有）。 |
| **定时任务防重入无 1800s 漏判** | `AgentRunner.java:50,334-343` | 核实 `isRunning` 现有 `STALE_RUN_THRESHOLD_SECONDS=1800` 会截断 `query.from`；对 `WAITING_APPROVAL` 单独取消 `from` 截断，确保跨天等待的定时任务不会被重复拉起。 |

#### 5.17.2 执行超时、预算、轮次与 Doom-Loop 同等待时间彻底解耦

1. **三类时间严禁混淆**：
   - `active_elapsed_ms`（活跃执行累计毫秒数）：仅累加每次 `RUNNING` 阶段实际消耗的时间（挂起前 `now - segmentStart`，恢复后继续累加），**彻底剔除等待审批的墙钟时间**。
   - `timeoutSeconds` & `TimeBudget`：等待 72 小时不消耗一毫秒；恢复时按 `remaining = max(30s, configuredTimeout - active_elapsed_ms)` 重设执行超时窗口并重建 `TimeBudget`。
   - `AsyncInvocation.deadline_at`：恢复翻回 `QUEUED` 时统一顺延 `now() - checkpoint.paused_at`（G2）。
2. **Token / Cost / Turn / Doom-Loop 连续性**：
   - `TokenBudget`（`TokenBudget.java:120` `record(Usage)`）、`CostBudget`（`CostBudget.java:80` `recordMicros(long)`）与 `maxTurnNumber` 从检查点保存的已耗量精准续算，既不因长等待误杀，也不因多次暂停无限重置预算。
   - 核实 `RepetitiveCallStrategy` 无时间窗口依赖、直接基于完整 `messages` 判定，随 `AgentPersistence` 恢复自动连续。

#### 5.17.3 恢复不依赖等待期存活态 & 易过期外部引用治理

等待数天后，原 Pod 内存、MCP 长连接、非持久 Sandbox `/tmp` 与各类短期预签名 URL 均已失效。检查点必须**完全自包含**并对四类外部易失效引用做显式治理：

| 外部依赖类型 | 跨天等待后的真实状态 | P0 强制治理机制 |
|---|---|---|
| **平台托管上传文件 / 产物（`FileRecord`）** | 短期对象存储预签名下载 URL 已过期，但 `FileRecord` 与对象存储 Blob 持久存在 | 检查点 `attachments_json` 与消息上下文中**只持久化永久 `file_id` / 短 ID（绝不固化预签名 URL）**；恢复期重建输入/媒体引用时统一经 `FileService.resolve(id)`（`FileService.java:286`）+ `FileService.downloadUrl(record)`（`FileService.java:379`）现签有效下载凭证（公开产物走 `publicUrl:389`）。 |
| **持久化 Workspace 文件（`/workspace`）** | 底层持久卷（PVC）保留 | 恢复重建 Sandbox 时自动重挂同一持久化 Workspace，文件完好。 |
| **非持久化临时文件（Sandbox `/tmp` 等）** | 暂停释放沙箱后已丢失 | ① 审批预览响应附带 `sandbox_ephemeral_notice` 提示；② 引导需要跨步留存产物的 Agent 启用持久化 Workspace 或先调 `submit_artifacts` 落库；③ 恢复后工具若读取已消失的 `/tmp` 路径，返回清晰可读错误由模型处理，绝不静默伪造数据。 |
| **第三方外部短期 URL / 临时 Token（由 LLM 或上游接口传入冻结参数）** | 数天后可能被外部系统回收或返回 `401/403/410` | 遵守不变量 **I2（审批所见即所执行）**：绝不擅自改写冻结参数；恢复后按冻结参数真实调用外部工具，若外部返回过期/失效错误，则将真实错误结构化回喂给模型（模型可向用户说明外部资源已过期或重新拉取）。 |
| **MCP 长连接 / API Endpoint 元数据** | 原 Pod 的 MCP Session 已断开 | 恢复 Pod 按冻结的 `definition_snapshot_json` 重新通过 `ToolRegistryService.resolveToToolRegistry` 解析并建立新 MCP 连接，不依赖原 Pod 连接池。 |

#### 5.17.4 跨部署 / 版本升级恢复与清理红线

等待数天必然跨越多次 `core-ai-server` 滚动发布与后台定时清理任务：

1. **检查点跨版本向前/向后兼容契约**：
   - `app.tool_approval_checkpoints.checkpoint_version`（默认 `1`）与 `AgentPersistence.SnapshotVersion`（`AgentPersistence.java:46`）双版本标识；
   - JSON 反序列化统一配置忽略未知属性（`FAIL_ON_UNKNOWN_PROPERTIES = false`），对 `AgentHarnessSnapshot`、`AgentPersistenceDomain` 与 `AgentPublishedConfig` 新增字段**只允许追加带合理默认值的可选字段**，严禁重命名/删除既有 JSON 键；
   - 引入 `CheckpointUpgrader` 迁移链（`v1 → v2 → ...`），在新版本发布窗口内平滑升级旧版本在途 `WAITING` 检查点；仅当结构发生不可逆破坏且无迁移器时 Fail-Closed 置 `FAILED(CHECKPOINT_INCOMPATIBLE)`。
2. **等待数天后外部工具定义漂移（被修改或删除）**：
   - **配置快照已冻结**：Agent 自身的 Prompt、模型、审批策略全部从 `checkpoint.definition_snapshot_json`（及会话 `SessionState.AgentConfigSnapshot`）读取，不受后续编辑/新发布影响；
   - **目标工具存在性与契约校验**：恢复重建 `ToolRegistry` 后，若原冻结工具（按 `tool_name` + `tool_source_type` + `tool_namespace`）在系统工具注册表/MCP Server 中已被删除或下线，**Fail-Closed**——绝不模糊匹配到其他同名工具，将 `tool_approvals.execution_state` 置 `SKIPPED`、记录 `execution_error="TOOL_UNAVAILABLE_ON_RESUME"`，并将明确错误回喂模型由其收尾。
3. **后台清理任务绝对红线（不变量 I12）**：
   - 新增 **`ToolApprovalCleanupJob`**（每日执行）：**仅允许清理**满足 `status IN ('APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED') AND updated_at < now() - retentionDays` 的终态审批单关联的大体积 `tool_approval_checkpoints` JSON 列及已过期超过保留期的 `tool_approval_tokens` 历史行；SQL 硬条件 `WHERE status != 'PENDING'` 与 `WHERE resume_state NOT IN ('WAITING', 'READY', 'CLAIMED')`，**严禁删除任何 `PENDING` 审批单（无论 `AGENT_RUN` 还是 `SESSION`）与等待中的检查点**。
   - **`AgentRunIdempotencyCleanupJob` / `PgAgentRunIdempotencyStore`**（`AgentRunIdempotencyCleanupJob.java:16`、`PgAgentRunIdempotencyStore.java:35,49`）：`replaceIfExpired`（`:35`）与 `deleteExpired`（`:49`）必须跳过关联 `app.agent_runs.status = 'WAITING_APPROVAL'` 的行。
   - **`EventCleanupJob`**（`EventCleanupJob.java:41-50`、`EventSubscriptionConfig.java:16-17`）：允许按既有 14 天策略清理 `app.event_log`，因为事件日志仅是通知投递留痕而非权威状态。

#### 5.17.5 离线发现与提醒路径（事件如何真正到达离线用户）

单个实时事件（SSE/Webhook/即时消息）无法保证离线/休假用户看到并及时点击，必须由三层互补机制兜底（与 Q2/Q8 结论完全一致）：

1. **全宿主权威持久收件箱（P0 必备）**：新增 `GET /api/approvals?status=PENDING`（基于 `tool_approvals_approver_pending_idx` 索引，覆盖 `AGENT_RUN` + `SESSION`/A2A + Workflow 子 Run）及前端「待我审批」收件箱页；Run/Session/Workflow 详情接口均同步返回 `pending_approval`。用户数小时或数天后打开平台登录，**不依赖当时是否在线、也不依赖旧 `#t=` 链接是否过期**，直接可见全部待审批并经通道 A 一键批准/拒绝。
2. **持久事件与无密钥固定审批页 URL（P0 / Q8 已拍板）**：`agent.run.waiting_for_input`、Kafka `APPROVAL_REQUIRED`、会话 `ToolApprovalRequestEvent` 与 A2A `INPUT_REQUIRED` 均携带**无密钥固定页 URL `approvalPageUrl`**（`{publicUrl}/approvals/{approvalId}`）与 `waitExpiresAt`。无论用户几小时还是几天后在邮件/飞书/Slack/聊天记录里点开该链接，登录本人即可直接审批；业务方亦可按需调 `/auth-url` 签发 24h `#t=` 快捷能力链接（过期不杀任务）。
3. **长等待提醒与运营可见性（P0 指标 + P1 阶梯提醒）**：P0 暴露 `tool_approval_waiting_age_seconds`（按 `host_type` 分维）与按等待时长排序的收件箱；P1 可基于 `app.tool_approvals` 定时发射温和提醒事件（如等待满 24h / 72h 推送一次提醒，绝不自动杀死长任务）。

#### 5.17.6 同步 `call` 与业务方跨天契约

1. **同步 `POST /api/agents/:id/call`**：长任务不可能让 HTTP 连接挂起数小时/数天。命中审批立即返回 HTTP 200 `status=WAITING_APPROVAL` + `run_id` + `pending_approval`（含首枚 24h `auth_url`），释放 HTTP 连接。
2. **业务方跨天拿最终结果**：调用方收到 `WAITING_APPROVAL` 后应持久化 `run_id`，后续通过以下任一方式获知终态：① 订阅 `agent.run.ended` 事件或 Kafka `RUN_TERMINAL`（推荐）；② 低频按 `GET /api/runs/:runId` 查询；③ 重试相同 `idempotency_key`（在 Run 处于 `WAITING_APPROVAL` 期间受清理保护，不会误建重复 Run）。
3. **业务服务跨天授权（含业务侧商家授权，v0.5）**：通道 B（`POST /api/approvals/:approvalId/decision`，可带 `external_ref` 记录业务授权单号/商家 ID）使用标准 `AuthInterceptor` API Key / 委派身份认证，**完全不依赖能力令牌有效期，也无需调用 `/auth-url`**；即使商家在业务系统 5 天后才同意，业务服务回调接口依然直接成功并唤醒宿主执行冻结工具。

#### 5.17.7 跨天多审批点长任务

同一宿主（`AgentRun` 或 `Session`）可在数天内先后触发多次审批（例如第 1 天审批数据查询、第 3 天审批外部写操作、第 5 天审批发通知）：
- 历史审批单已置终态（`APPROVED` / `REJECTED`），局部唯一索引 `tool_approvals_host_pending_uidx`（`WHERE status = 'PENDING'`）允许同一 `(host_type, host_id)` 顺序创建任意条新审批单且全历史可经 `GET /api/runs/:runId/approvals` 或 `GET /api/sessions/:sessionId/approvals` 审计追踪；
- 每次新暂停将 `app.tool_approval_checkpoints` 原地更新（`checkpoint_version + 1`、更新 `approval_id`、`resume_state = 'WAITING'`、`active_elapsed_ms` 仅叠加刚结束的活跃段时长）；
- 每张审批单的令牌在 `app.tool_approval_tokens` 按 `approval_id` 隔离，互不干扰；上一次审批决策时已作废旧单令牌，新审批单按需签发独立令牌。

---

## 6. 决策台账（D1–D23）

| 编号 | 决策主题 | 推荐选择 / 已拍板结论 | 备选方案 | 理由 |
|---|---|---|---|---|
| **D1** | 配置落点 | **`ToolRef` 绑定级**（`AgentDefinition.tools` / `AgentPublishedConfig.tools` / `SessionState.tools`） | 仅工具注册表定义级 | 同一 API/MCP 在不同 Agent 风险等级不同；贴合“在 agent 配置的时候明确要求”。 |
| **D2** | 是否自动继承 `ApiDefinition.Operation.needAuth` | **P0 仅在前端 UI 给提示，不自动强制覆盖** | 后端默认把 `needAuth=true` 的全部 API 切为强审批 | 避免上线瞬间中断存量无人值守 Agent（见 **Q1**）。 |
| **D3** | 除 API/MCP 外的其他工具类型 | **底层 SPI 统一支持所有 `ToolSourceType`，P0 UI 聚焦 API & MCP** | 写死仅支持 API/MCP | 底层按 `ToolRef` 抽象零额外成本，便于未来扩展。 |
| **D4** | 恢复形态（v0.4 升级宿主无关） | **原宿主原地恢复**（`AgentRun` 同 `runId`；`Session`/A2A 同 `sessionId`；Workflow 复用 `PAUSED` 原 `workflowRunId`） | 新建续跑子记录 | 保持调用方 ID、配额、对话/transcript、Harness 状态与跨 Pod 追踪一致性。 |
| **D5** | 暂停状态枚举值 | **`RunStatus` / `AsyncInvocationStatus` / `SessionStatus` 统一新增 `WAITING_APPROVAL`**（A2A 映射 `INPUT_REQUIRED`，Workflow 复用原生 `PAUSED`） | `AgentRun` 复用 `RunStatus.PAUSED` | 与 Workflow `HUMAN_INPUT` 的 `PAUSED` 清晰解耦，同时各宿主语义统一。 |
| **D6** | 单轮多工具并行调用处理 | **P0 串行屏障（单宿主至多 1 个活跃审批）** | 同轮一次性收集全部需审批工具做批量审批 | 保持 1 `approvalId` ↔ 1 审批动作的简洁状态机；P2 可平滑扩展。 |
| **D7** | 拒绝（`REJECT`）后的默认语义 | **将结构化拒绝消息喂回模型继续收尾**（可配直接终止） | 一律直接失败终止 | 与 LangGraph / OpenAI Agents SDK / PydanticAI 一致，用户体验自然（见 **Q3**）。 |
| **D8** | 审批 URL 令牌载体（R-12 修订） | **唯一使用 `#t={token}` Fragment + `POST` JSON Body（绝不入 Query）** | `?token=` 放 Query 并允许 `GET` 预览/批准 | 彻底消除代理/访问日志、Referrer 泄露与 IM 预取爬虫误批。 |
| **D9** | **（v0.3 重写）审批等待寿命 vs 能力令牌 TTL** | **双寿命严格解耦：① 审批等待默认无限期（`wait_expires_at = NULL`），绝不因用户离线/睡觉/休假杀死长任务；可选按工具显式配置 `approvalWaitTimeoutSeconds`（≥300s，无 7 天硬上限）及 `onWaitTimeout`（`TERMINATE_TIMEOUT` / `REJECT_AND_CONTINUE`）。② 能力令牌 TTL 始终有限（默认 24h / 86400s，可配 `300s..604800s`），令牌过期仅返 `410 TOKEN_EXPIRED` 且不杀任务，发起人登录后可直接经固定页或通道 B 完成审批。** | 统一 30 分钟 TTL，过期即杀任务 | 与「长任务用户无法及时授权」硬目标完全一致，同时保留能力链接有时效的安全属性（见 **Q6**）。 |
| **D10** | `auth_url` 能否重复查看 & 多令牌策略（R-08 / v0.3 修订） | **独立 `app.tool_approval_tokens` 表：`preview` 可重复只读；`/auth-url` 默认 `rotate=false` 幂等增签不作废旧有效链（已过期令牌不占 10 条有效配额），显式 `rotate=true` 全量吊销；决策/取消/显式等待超时全量作废** | 单列 `token_hash` 每次调用覆盖作废旧链 | 避免轮询/刷新/多端发送互相顶失效，且数天后重签永不被历史过期行堵死。 |
| **D11** | **（v0.4 / Q8 用户已拍板）事件中的 URL 与明文令牌隔离** | **等待事件（`event_log` / Kafka `async_outbox` / 会话 `ToolApprovalRequestEvent` / A2A metadata）直接携带无密钥固定审批页 URL `approvalPageUrl`（`{publicUrl}/approvals/{approvalId}`，点开必须登录且本人）；原始 `#t=` 令牌严禁入事件/日志/LLM，仅在同步 `call` 响应与 `/auth-url` 按需签发；不新建跨 Pod run 级实时推送通道。** | 令牌明文入事件 / 新建跨 Pod run 级 SSE | 既直接满足“事件带审批 URL”，又零明文令牌泄露、零额外推送设施，且离线数天依然可用（见 **Q8**）。 |
| **D12** | 事件类型选择 | **复用已注册的 `agent.run.waiting_for_input`（`waitingKind="tool_approval"`）**；会话复用 `ToolApprovalRequestEvent` | 新建 `agent.run.tool_approval_required` | `EventCatalog.java:37-39` 与 `ToolApprovalRequestEvent.java` 均已存在，与订阅与 SSE 体系零冲突。 |
| **D13** | 同步 `POST /api/agents/:id/call` 行为 | **命中审批后立即返回 HTTP 200 `WAITING_APPROVAL` + `pending_approval`（含 `approval_page_url` 与当场签发的 `auth_url`）** | 阻塞等待最多 600s / 返回 HTTP 202 | 调用方需立即拿到审批入口并释放 HTTP 连接（见 **Q5**）。 |
| **D14** | **（v0.4 / Q2 用户已拍板）人类审批登录校验与管理员边界** | **强制登录且必须为发起人本人（删除 `require_login_match` 与免登录 `PublicToolApprovalWebService`）：人类通道一律经 `AuthInterceptor` → `SessionIdentity.getUserIdentityOrNull()` 校验登录且 `userId == expected_approver_id`（未登录 `401`，非本人 `403`）；`#t=` 能力令牌仅作叠加绑定因子，持有本身绝不足以授权；管理员（`AGENT_MANAGE`）默认仅可读与取消，不可代他人批准执行工具；业务服务走独立 API Key 认证 + `ownsApiUser` 归属校验。** | 允许匿名持有能力令牌即可批准 / 允许管理员默认代批 | 严格落实用户 Q2 拍板「必须登录」，杜绝链接转发冒批与管理员代用他人凭据风险（见 **Q2**）。 |
| **D15** | 同步内联 Subagent 命中需审批工具 | **P0 彻底移除 `ServerPermissionLifecycle:180` 静默放行，于 `SubAgentToolCall.getAgentResult:217` 显式 Fail-Closed 阻断（0 外部调用）**；P1/P2 再评估嵌套检查点栈上浮 | 像现有 `ServerPermissionLifecycle:180` 一样放行 | 堵死通过子 Agent 绕过审批的困惑代理人漏洞；派单模式（`DispatchSubAgentToolCall`）P0 原生全功能支持。 |
| **D16** | 恢复期工具执行中 Pod 崩溃 | **Fail-Closed 置 `EXECUTION_UNKNOWN` 终结本回合，绝不自动重试** | 自动重新调用一次工具 | 外部写操作非幂等，自动重放会导致重复副作用。 |
| **D17** | 暂停期 Sandbox 生命周期（R-05 新增） | **P0 暂停即按现有机制释放非持久沙箱（含空闲会话驱逐），恢复时重建（持久 Workspace 自动重挂）并在审批页提示** | 暂停期间长期保活 K8s Sandbox Pod | 避免长等待耗尽集群 Sandbox 资源与引入二次跨 Pod 沙箱租约。 |
| **D18** | 暂停时长与超时/预算/轮次语义（R-10 新增） | **等待审批时长不计入执行超时与 `TimeBudget`；恢复时执行超时与三维 `RunBudget` 均按扣除已活跃消耗后的剩余量续算（超时保底 30s），`maxTurns` 从 `turnsUsed` 续算** | 恢复时全部重置或把等待时间算进执行超时 | 既不因审批等待饿死执行，也不让多次审批漏洞无限突破总预算/总轮次。 |
| **D19** | **（v0.4 / Q4 重写）Workflow `AGENT` 节点联动** | **P0 原生支持：子 `AgentRun` 进入 `WAITING_APPROVAL` 时，`AgentExecutor` 返回 `NodeOutcome.Suspended(childRunId)` 令父 Workflow 进入 `PAUSED`（零线程占用）；子 Run 终结后由 `WorkflowRunner.wakeParentFromAgentRun` 自动唤醒父 Workflow；父取消级联取消子 Run 与审批单。Workflow 直接工具节点（`ApiToolExecutor`/`McpToolExecutor`）保持非目标。** | P0 发布校验阻断 / 运行时直接失败 | 源码核实 `NodeOutcome.Suspended` 与 `WorkflowRunner.wakeParent` 底座已完备，接入成本低且与 Q4 通用能力完全一致。 |
| **D20** | 检查点 Harness 状态持久化（R-01 新增） | **检查点持久化 `AgentHarnessSnapshot`（原 query/evidence/guard iterations/todo/budget/累计输出）并在恢复时通过 Seed SPI 还原** | 仅存 `AgentPersistenceDomain`（丢弃 Harness 状态） | 防止带 `outcomeGuard`/`requiredEvidenceTools`/`RunBudget` 的 Agent 恢复后误判或绕过预算上限。 |
| **D21** | **（v0.3/v0.4）长任务离线发现、清理红线与易过期外部产物治理** | **新增全宿主 `GET /api/approvals?status=PENDING` 离线收件箱；`ToolApprovalCleanupJob` 与 `AgentRunIdempotencyCleanupJob` 硬禁止删除 `PENDING`/`WAITING`/`WAITING_APPROVAL` 记录；`AgentRunner.isRunning` 对 `WAITING_APPROVAL` 去掉 1800s 截断；检查点只存永久 `file_id` 恢复时经 `FileService.downloadUrl(:379)` 重签** | 依赖 14 天事件日志或短期预签名 URL / 用 TTL 杀死防堆积 | 确保跨天/跨周长任务全宿主离线可发现、不被定时任务误删误重入、不因预签名 URL 过期而恢复失败。 |
| **D22** | **（v0.4 / Q4 用户已拍板）`core-ai-server` 通用审批架构（host-agnostic）与 P0 全宿主覆盖** | **审批作为 `core-ai-server` 平台通用能力：`app.tool_approvals` 与 `app.tool_approval_checkpoints` 以 `(host_type, host_id)` 抽象，`run_id`/`session_id` 按宿主可空；统一 `ToolApprovalService` 与 `ApprovalResumeDispatcher`；P0 全覆盖 `AgentRunner`、`AsyncInvocationWorker`、`InProcessAgentSession`（Chat/Desktop）、A2A/AgentHub 与 Workflow `AGENT` 节点。** | 仅做 `AgentRun` 专属表，把 Session/A2A/Workflow 留到 P1 | 落实用户 Q4 拍板，避免两套割裂审批架构与重复改造。 |
| **D23** | **（v0.5 新增）业务侧委托授权（如商家授权）集成模式与恢复入口** | **平台门与业务侧授权严格分层：业务服务必须凭归属 API Key 调用 `POST /api/approvals/:id/decision(APPROVE)`（可附 `external_ref` 落库 `decision_external_ref`）触发恢复，严禁匿名/绕过审批门的旁路 `resume`（可选语义别名 `/resume` 必须内部委托至 `decision(APPROVE)`）；商家不登录 core-ai 也不使用 `#t=` 链接；不需要平台挂起的工具不配 `REQUIRE_APPROVAL`；「工具自身发起等待（Tool-Initiated Wait）」列为 P2 候选。** | 新增独立免审批 `resume` 旁路 / 把 `#t=` 链接发给外部商家 | 守住平台安全门不被旁路、避免外部商家耦合 core-ai 账号体系，同时通过 `decision_external_ref` 建立双边可审计证据链（见 §5.9.4）。 |

---

## 7. 用户拍板台账（Q1–Q8；全部已定：Q2/Q4/Q8 用户拍板，Q1/Q3/Q5/Q6/Q7 用户 2026-12-25 授权按推荐默认值实施）

| 编号 | 决策问题 | 选项 | 当前状态 / 推荐值 |
|---|---|---|---|
| **Q1** | **配置继承**：现有 Service API 定义中已有 `operation.needAuth=true` 字段，是否自动将其变成强审批，还是仅在 Agent 编辑器显式勾选才生效？ | A. 仅 Agent 配置显式开启（UI 提示 `needAuth`）<br/>B. 自动继承 `operation.needAuth=true` 为强审批 | **【2026-12-25 用户授权开始实现，按推荐默认值 A 实施：仅 Agent 配置显式开启（UI 提示 `needAuth`）】** |
| **Q2** | **“用户”身份校验强度**：点击审批链接/打开审批页时是否必须登录且为发起人本人？ | A. 允许匿名持有能力令牌即可批准<br/>B. **始终强制登录平台且必须是发起人本人（`SessionIdentity` + `expected_approver_id`）；业务服务走独立 API Key 认证 + 归属校验** | **【用户已拍板：B — 平台人类发起人必须登录且本人】**（v0.4 重构；**v0.5 补充界定**：该约束仅针对 core-ai 平台人类审批页与 `#t=` 链接，**不约束**业务服务 API Key 通道，也**不要求**业务侧外部主体如商家登录 core-ai——商家在业务系统完成授权，由归属业务服务凭 API Key 调 `decision=APPROVE` 恢复，详见 §5.9.2 / §5.9.4 / D14 / D23） |
| **Q3** | **拒绝（`REJECT`）后的行为**：拒绝该工具调用后，Agent 把“用户拒绝”喂回模型继续收尾，还是直接终止整个运行？ | A. 喂回模型继续收尾（并可配直接终止选项）<br/>B. 一律直接终止（状态 `CANCELLED` 或 `FAILED`） | **【2026-12-25 用户授权开始实现，按推荐默认值 A 实施：结构化拒绝结果喂回模型继续收尾（可配直接终止）】** |
| **Q4** | **通用能力定位与 P0 覆盖范围**：权限审批是否为 `core-ai-server` 通用能力、P0 是否同步覆盖聊天会话 / A2A / Workflow `AGENT` 节点？ | A. P0 仅做 Run + AsyncWorker，会话/A2A/Workflow 放 P1<br/>B. **作为 `core-ai-server` 宿主无关通用能力（host-agnostic），P0 全覆盖 Run、AsyncWorker、聊天会话 `InProcessAgentSession`、A2A/AgentHub 与 Workflow `AGENT` 节点** | **【用户已拍板：B — 平台通用能力，P0 全宿主覆盖】**（v0.4 已全面重构 DDL/服务/适配器/P0 落点，详见 §5.1 / §5.5 / §5.12 / D22） |
| **Q5** | **同步 `POST /api/agents/:id/call` 挂起返回码**：遇到需审批工具时立即返回 HTTP 200（`status=WAITING_APPROVAL` + `pending_approval`），还是 HTTP 202？ | A. HTTP 200 + `status=WAITING_APPROVAL`（兼容现有 `AgentCallResponse` 客户端）<br/>B. HTTP 202 Accepted | **【2026-12-25 用户授权开始实现，按推荐默认值 A 实施：HTTP 200 + `status=WAITING_APPROVAL` + `pending_approval`】** |
| **Q6** | **（v0.3 对齐长任务目标）审批等待上限与能力令牌 TTL 默认值**：审批等待与能力令牌有效期分离。默认等待是否无限期直到决策/取消？单枚能力链接默认有效多久？若业务显式设了等待超时，过期后默认终止还是把超时拒绝喂回模型？ | A. **默认审批无限期等待（`wait_expires_at = NULL`，可按工具显式设等待上限）+ 能力令牌默认 24h（过期返 `410 TOKEN_EXPIRED` 不杀任务，登录本人可直批或重签）+ 显式超时默认 `TIMEOUT`（可配喂回模型）**<br/>B. 默认审批等待 7 天（可配无限期）+ 能力令牌默认 24h<br/>C. 默认审批等待无限期 + 能力令牌默认 1 小时 | **【2026-12-25 用户授权开始实现，按推荐默认值 A 实施】** |
| **Q7** | **单轮并行多个需审批工具**：模型同轮调用两个都需要审批的工具时，P0 逐个串行审批，还是 P0 即支持单页批量审批？ | A. P0 逐个串行（1 approval ↔ 1 动作），P2 做批量<br/>B. P0 即支持单页批量审批 | **【2026-12-25 用户授权开始实现，按推荐默认值 A 实施：P0 逐个串行】** |
| **Q8** | **事件中的授权 URL 形态与推送通道**：等待事件如何给出授权 URL、是否需要新建跨 Pod run 级实时推送通道？ | A. **等待事件（`event_log` / Kafka / 会话 SSE / A2A）直接带无密钥固定审批页 URL `{publicUrl}/approvals/{approvalId}`（点开强制登录且本人）；短时 `#t=` 能力链接由同步 `call` 响应与 `/auth-url` 按需签发；不新建跨 Pod run 级实时推送通道**<br/>B. 另行立项跨 Pod run 级实时推送通道直接推送含令牌 URL | **【用户已拍板：A — 固定审批页 URL + 登录本人审批 + 按需短时能力链接，不新建跨 Pod 实时推送通道】**（v0.4 已全面落地 §5.9 / §5.10 / D11） |

---

## 8. 风险与反方挑战

| 风险 | 影响 | 缓解措施 |
|---|---|---|
| **非持久化临时 Sandbox 暂停期释放（R-05）** | 若 Agent（无论 Run 还是 Session）在暂停前将中间产物写入临时 `/tmp`（非持久化 Workspace），恢复重建沙箱后临时文件丢失 | P0 明确写入 D17 并在审批页展示提示；依赖跨步文件的场景引导开启持久化 Workspace（`/workspace` PVC 自动重挂）；P2 可选短 TTL 沙箱保活。 |
| **长任务无限期等待导致的待审批与检查点堆积（v0.3/v0.4）** | 用户长期不处理也不取消的僵尸待审批可能累积，占用 `app.tool_approval_checkpoints` 存储空间 | **严禁以自动超时杀死长任务来防堆积！** 改为四层无损治理：① 暂停前强制 `agent.applyRetentionBudget()`（`Agent.java:386-397`）裁剪大内联图、`evidenceCollector` 有界约束、单检查点设 16MB 上限；② 终态后由 `ToolApprovalCleanupJob` 按保留期（如 7 天）自动清空已终结检查点大 JSON 列，**绝不触碰 `PENDING`/`WAITING`**；③ P0 暴露 `tool_approval_waiting_age_seconds` 告警 + 收件箱支持按等待天数批量取消；④ 可配高水位软配额（仅拦截**新发起**的高危暂停，绝不杀存量长任务）；P1 可将等待超 7 天的检查点冷下沉对象存储。 |
| **跨多天等待期间代码频繁发布导致检查点反序列化失败** | 等待 3–7 天必然跨越多次 Server 发布，结构不兼容会导致长任务恢复失败 | 双版本字段（`checkpoint_version` + `AgentPersistence.SnapshotVersion:46`）+ 忽略未知字段 + 只增不删原则 + `CheckpointUpgrader` 迁移链 + CI 保留旧版检查点 Golden Fixture 回归测试；仅在不可逆不兼容时 Fail-Closed 报错不损坏状态。 |
| **等待数天后外部 API/MCP 定义被删除或第三方短期资源失效** | 用户 3 天后批准时，外部工具已下线、Sandbox `/tmp` 临时文件丢失或第三方预签名 URL 过期 | 平台托管文件只存永久 `file_id` 恢复时由 `FileService.downloadUrl`（`:379`）重签；持久化 `/workspace` 自动重挂；外部工具缺失时 **Fail-Closed** 置 `SKIPPED` 并向模型返回 `[TOOL_UNAVAILABLE_ON_RESUME]`；非持久 `/tmp` 与第三方外部短链过期返回可读错误由模型处理，并在审批页提前提示。 |
| **聊天会话挂起期间用户发新消息或跨 Pod 重建体验（v0.4 新增）** | 会话处于 `WAITING_APPROVAL` 时拒绝新聊天消息（`409 SESSION_WAITING_APPROVAL`）可能让未看到审批卡片的用户困惑；跨 Pod 驱逐重建会增加首次恢复 1–3s 延迟 | 前端聊天输入框在 `SessionStatus.WAITING_APPROVAL` 时置顶醒目审批条（含“批准 / 拒绝 / 取消本次操作”按钮），引导清晰操作；恢复期间通过 `SseEventBridge` 推送 `RUNNING` 状态与进度反馈。 |
| **P0 全宿主范围扩大带来的交付复杂度（v0.4 新增）** | Q4 纳入 Session/A2A/Workflow 后 P0 工作量升至 ~18–24 人日，涉及 `InProcessAgentSession`、`SessionRebuildManager`、`ServerA2AService` 与 `WorkflowRunner` 多子系统联调 | 架构已严格解耦为「1 套通用审批底座 + 3 个独立宿主适配器」，实现阶段可按 PR 切片分批合入测试（PR1：`core-ai` + V83 + `ToolApprovalService`；PR2：`AgentRun` + `AsyncWorker` + Workflow `AGENT`；PR3：`Session` + A2A + 前端），保证全 P0 交付但单 PR 风险可控。 |
| **管理员不可代批在极端运维场景的取舍（Q2 / D14）** | 若某员工离职或长期失联，管理员无法代其点击“批准”放行高危工具 | 符合最小权限与防越权原则（管理员仍可只读审计并调用 `cancel` 干净终止卡死任务）；如企业后续确有合规代批需求，可在 P2 增加显式双人复核/审计开关。 |
| **业务侧委托授权（商家授权）的信任边界与越权/代批风险（v0.5 新增）** | core-ai 平台信任经 API Key + `ownsApiUser` 认证的归属业务服务，无法直接核验业务系统内商家是否真实点击同意；若业务服务自身存在越权或提前误调 `decision=APPROVE`，平台审批门将被放行 | ① 明确两层防线责任边界：平台确保仅归属业务服务 API Key 可调决策（非归属返 `403`），业务服务对其商家授权流程的真实性负责，且业务 `api-tool` 实际被平台调用时必须**再次在业务 API 侧校验商家授权态**（双重纵深防御）；② 平台在 `app.tool_approvals` 不可变落库 `decided_key_id`、`decided_by`、`decided_ip`、`decision_external_ref` 与 `args_sha256`，出现争议可完整双边审计追责。 |
| **内联 Subagent / Eval 误配需审批工具** | 导致自动化任务报错或子 Agent 触发阻断 | Eval 走 `__eval_mode` 策略；内联 Subagent 在 P0 显式 Fail-Closed 阻断并提示改用 `dispatch` 模式或将高危工具绑定在顶层 Agent（杜绝 `ServerPermissionLifecycle:180` 静默放行）。 |

---

## 9. Review 记录

### 9.1 第 1 轮评审（主 agent，2026-12-25）

- 评审对象：本稿 v0.1（初稿由 agy / `gemini-4-neon` 产出，2026-12-25 14:03 完成）。
- 评审方式：**产出方 ≠ 评审方**，由主 agent 独立评审，不交回 agy 自评；对本稿正文与 §5.16 落点表引用的源码事实**全文逐条重读当前源码**核实；外部文献只做证据分级保留，本轮未重新联网核验。
- 评审结论：**方向正确、可进入修订；但存在 3 项 S1 阻断与 13 项 S2 重大缺口，修订并逐条闭环后才能进入实现评审。**
  - 推荐方案 D（持久审批门 + 完整检查点 + 同 `runId` 跨 Pod 认领恢复 + 能力令牌哈希/双通道）覆盖了 N1–N7；复用 `AgentPersistence` 完整消息序列化、`EventCatalog` 的 `agent.run.waiting_for_input` + `waitingKind`、`AuthInterceptor` 公开路径与 API Key 体系、`log().maskFields` 均核实存在，底座判断没有虚构（见 §9.1.3）。
  - 主要缺口集中在：恢复后 harness 状态/原始输入丢失；「事件带 auth url」在异步路径没有真实交付通道（设计里引用的 run 级 SSE / `ToolApprovalRequiredEvent` 不存在）；同步 `call` 响应拿到一次性 `auth_url` 的进程内交接未定义；以及若干实现落点与源码不符（如 `McpToolCall.getServerName()` 不存在）。
- 说明：本节全部为 AI 评审意见，**不构成用户批准**；文档状态保持 `DRAFT`，设计稿不提交 git。

#### 9.1.1 问题清单（R 编号；「处置方案与状态」列留给作者修订时填写）

| 编号 | 级别 | 位置 | 评审意见（源码事实依据） | 修改方向 | 处置方案与状态 |
|---|---|---|---|---|---|
| **R-01** | S1 | §5.5.1 `agent_run_checkpoints`、§5.12 第 2 步、§5.3.4 | **检查点没有保存 harness 状态与原始任务输入，恢复后 outcomeGuard / evidence / doom-loop / budget 全部重置或错乱。**<br/>`AgentCompletionGuardRunner` 构造时 `RunHarnessState.attach(context, ...)`、`state.evidenceCollector().beginRun(query)`、`budgetFactory.get()` 新建 `RunBudget` 并 `arm`（`AgentCompletionGuardRunner.java:34-51`）；`afterTurn` 里的 `DECISION_FAILURE`、`lastIsToolMsg`、`PendingUserInputInjector`、guard `evaluate`（`:57-106`）；`finish` 的 `state.confirmAssessment()` 与 `output.append(current)`（`:102-103,112-124`）；`RunHarnessState.java:55-62` 持有 evidenceCollector / stageTimings / schemaRetryCount。而 `AgentPersistenceDomain` 只有 `messages/history/status` 三个字段（`AgentPersistence.java:53-75`），`Node.seedTokenUsage` 只回填 token/cost（`Node.java:140-143`）。`DoomLoopLifecycle`（`core-ai/src/main/java/ai/core/agent/doomloop/DoomLoopLifecycle.java`）的窗口、`TodoCompletionGuard` 状态同样不在检查点里。<br/>影响：带 `outcomeGuard` 的 Agent 恢复后证据为空 → `requiredEvidenceTools` 误判、`maxIterations`/doom-loop/预算上限被重置；原 query 丢失还会让 `evidenceCollector.taskInput()` 变成恢复入口的入参。 | 1) checkpoint 增加「harness 状态快照」（原 `input/query`、evidence 记录、guard iterations、doom-loop 窗口、todo 状态、已耗 budget、turns）并在恢复时 seed；或对带 guard/todo/doom-loop 的 Agent 在暂停时显式 fail-fast（不推荐，会与 P0 覆盖面冲突）。<br/>2) 定义 `Agent.resumeFromApproval` 如何把原 query 传回 `runTurnsLoop`（不能走 `buildUserQueryToMessage`，但 `beginRun(query)` 需要原 query）。<br/>3) 增加验收用例（带 outcomeGuard + requiredEvidenceTools 的 Agent 暂停→恢复→仍正确判定）。 | **接受并修复**（v0.2）：① §5.5.1 `agent_run_checkpoints` 新增 `original_input`、`harness_state_json` 与 `active_elapsed_ms`；② §5.3.4 定义 `AgentHarnessSnapshot`（覆盖 `originalQuery`、`accumulatedOutput`、evidence、stageTimings、guard iterations/failedCriteria、todo 状态、三维 budget 已耗量）及 `RunEvidenceCollector.restore` / `RunHarnessState.restoreFrom` / `TodoStateTracker.restoreFrom` / `AgentCompletionGuardRunner.forResume` / `AgentHarnessAssembler.applyForResume` Seed SPI（同时重读核实 `RepetitiveCallStrategy` 无状态直接扫描 `messages`，完整消息恢复即自动延续 doom-loop 窗口）；③ 新增决策 D20 与验收用例 **T17**。 |
| **R-02** | S1 | §5.9.3、§5.10、§5.11、§5.1 时序图、§5.15 T4/T5 | **「事件带 auth url」在异步路径没有可实现的交付点。**<br/>① §5.9.3 声称「实时 SSE（仅推送给 `run.userId`）一次性推送 `ToolApprovalRequiredEvent`」，但 `AgentRunWebService`（`core-ai-api/src/main/java/ai/core/api/server/AgentRunWebService.java:23-57`）只有 trigger / trigger-by-name / list / get / cancel / stop-by-trace / llm-call / call，**没有任何 run 级 SSE 端点**；现有 `SseEventBridge`（`core-ai-server/src/main/java/ai/core/server/web/sse/SseEventBridge.java:120-125`）与 `ToolApprovalRequestEvent` 是**会话（sessionId）通道**，不作用于 `AgentRun`；`ToolApprovalRequiredEvent` 这个类当前仓库不存在。<br/>② 暂停发生在执行该 run 的任意 Pod，前端/SSE 连接所在 Pod 未必是同一台，没有跨 Pod 投递设计。<br/>③ `TriggerRunResponse` 只有 `runId`/`status`（`AgentRunService.java:96-99`），`event_log` 按要求不含明文 token；因此 `trigger` / `schedule` / `webhook` / `AsyncInvocation` 等**异步发起方全程拿不到 `auth_url`**，只能轮询 `GET /api/runs/:id` 发现 `WAITING_APPROVAL` 后再调 `POST /api/approvals/:id/auth-url`。<br/>这与用户原句「主agent退出并给出这个事件（带上一个用于auth的url）」存在直接偏离（本稿 Q8 已承认此取舍），但正文没有把「谁渲染按钮、链接如何到达用户」写进端到端时序与验收。 | 二选一并写进正文与验收：<br/>A. 明确 P0 不含 run 级实时推送：`auth_url` 仅出现在同步 `call` 响应（见 R-03），其余场景由已认证归属者按需调 `POST /api/approvals/:id/auth-url`（需配合 R-08 的轮换语义）；并在用户确认中把「事件本身不带 URL」说清楚。<br/>B. 定义真实的 run 级推送：新增 run 事件通道（跨 Pod 依赖 `event_log`/outbox/订阅系统或现有 session 通知），或把审批通知做成可订阅的 SESSION/AGENT sink 事件；删除对不存在 `ToolApprovalRequiredEvent`/SSE 的引用。<br/>建议把该取舍显式提成用户决策（Q8 升级为是否接受「无 URL 的等待事件 + 按需签发」）。 | **接受并修复（选方案 A）**（v0.2）：① 全文删除对不存在的 `ToolApprovalRequiredEvent` 与 run 级 SSE 的引用（§1.4 明确列为 P0 非目标）；② 在 §1.5、§5.1 时序图、§5.9.3 与 D11 明确三条真实交付路径与按钮渲染主体（同步 `call` 响应自带 `auth_url`、异步/Kafka/轮询方 API Key 直调或按需调幂等 `/auth-url`、平台 UI 已登录用户直调通道 B）；③ 升级 §7 **Q8** 请用户拍板是否接受无 URL 等待事件或另立项跨 Pod 推送通道。 |
| **R-03** | S1 | §5.11.2、§5.13、§5.15 T4 | **同步 `call` 返回的 `pending_approval.auth_url` 缺进程内交接落点。**<br/>`AgentRunService.awaitRun`（`AgentRunService.java:211-237`）是从 `agentRunStore.get(runId)` 读库后调用 `AgentRunViewMapper.toCallResponse(runId, run)`（`AgentRunViewMapper.java:21-38`），而 `toCallResponse` 只能读到 `AgentRun` 字段；按 I4，DB 不能保存明文 token。设计只说「AgentRunner 在挂起事务提交后通过 `completions.complete(runId)` 唤醒 awaitRun，立即返回 `pending_approval.auth_url`」，但没定义原始 token 怎样从暂停执行线程交到 `awaitRun` 的响应组装里（同一 Pod 的内存 handoff map？谁消费、谁清理、Pod 重启/超时后怎么办）。 | 明确一个一次性 handoff 契约：例如 `AgentRunner` 在 pause 时把 `(runId → rawToken + approvalView)` 放入带 TTL 的进程内一次性槽位，`awaitRun` 读到 `WAITING_APPROVAL` 时消费并拼进 `AgentCallResponse.pending_approval`；槽位缺失（如重启、超时）时返回 `pending_approval` 但 `auth_url=null` 并提示调用 `/auth-url`。或者把 token 签发移到 `call` 响应层（pause 只留审批 id 与状态；`call` 的响应线程在发现 `WAITING_APPROVAL` 后向 `ToolApprovalService` 申请 token）。无论哪种，都要补 `AgentRunViewMapper` 之外的数据流落点与用例。 | **接受并修复（采用「响应层当场签发」+ 多令牌表，消除内存 handoff）**（v0.2）：① 与 R-08 统一拆分 `app.tool_approval_tokens` 表，暂停时仅落库审批单不强制生成孤儿令牌；② `AgentRunService.awaitRun` 在读到 `WAITING_APPROVAL` 后，由已鉴权的请求线程当场调用 `toolApprovalService.issueCapabilityUrl(approvalId, callerUserId, SYNC_CALL)` 签发 1 枚能力令牌，经新增的 `AgentRunViewMapper.toCallResponse(runId, run, pendingApproval, authUrl)` 返回（无内存槽位泄露，即使 `idempotency_key` 命中另一 Pod 挂起的 Run 也能正常签发！）；③ 写入 §5.9.3、§5.13、§5.16 与 **T4**。 |
| **R-04** | S2 | §5.4.2 第 1 点 | **`McpToolCall.getServerName()` 不存在。**<br/>`core-ai/src/main/java/ai/core/tool/mcp/McpToolCall.java:18-27` 只有 package-private 字段 `mcpClientManager / serverName / serverLabel` 和 `public String getServerLabel()`；`ai.core.tool.approval` 包无法访问 `serverName`。且 `McpToolProvider` 用 `lookupKey`（manager key，可能是 `config:{name}` 或 opaque id）建 provider、`serverLabel` 做展示（`McpToolProvider.java:46-55,92`；`McpToolCalls.java:30-60` `from(..., serverName)` 把 manager key 作为 `serverName` 传入，label 作为 `serverLabel`），二者不是同一值。 | 用 `getServerLabel()` 或补充 public 的稳定标识方法；把 `ToolRef` 里 `mcp-tool:{serverId}:{toolName}` / `config:{name}` 解析出的匹配 key 与 `McpToolProvider` 的 `lookupKey`/`serverLabel` 对齐并写清规则；加「整服 ref + 单工具 ref + 合并 provider」的匹配测试（覆盖 `serverLabel != serverName` 的情况）。 | **接受并修复**（v0.2）：① §5.4.2 与 §5.16 明确在 `McpToolCall` 新增 `public String getServerName()`（返回规范 `lookupKey`，核实与 `McpToolCalls.java:61` 的 `namespace` 一致），明确策略匹配只认 `getServerName()`、展示用 `getServerLabel()`；② 抽取共享 `McpRefKeys.resolveLookupKey` 与 `ToolRefResolutionService` 共用；③ 新增覆盖 `serverLabel != serverName` 与合并 Provider 的验收用例 **T3**。 |
| **R-05** | S2 | §5.8、§5.12 第 2 步、§8「长时暂停外部上下文漂移」 | **暂停 = 现有代码必然释放 sandbox，不是「可能被回收」。**<br/>`AgentRunner.finishSubmission`（`AgentRunner.java:191-197`）在 executor task 结束时无条件 `sandboxReleases().schedule(run.id, ...)`；`AgentRunExecutionCore.executeAgent` 的 finally（`AgentRunExecutionCore.java:194-201`）同样 `sandboxReleases().schedule(...)`。paused 的 `executeAsync` 返回即走该路径；非持久化 sandbox 里的文件、workspace 外状态会丢。设计 §5.12 仅写「检查原 runId 沙箱是否仍在，不存在则重建」，§8 把它列为「漂移风险」。另 `SandboxLifecycle.beforeAgentRun` 会在 build 时注入 `submit_artifacts` 工具与 systemPromptAppendix（`SandboxLifecycle.java:149-181`），恢复重建会再次注入，需确认不重复。 | P0 明确 sandbox 生命周期决定：要么暂停/等待期间延后释放（checkpoint 记录 sandboxId 并续租，成本与超时回收要写），要么接受「暂停即释放、恢复时重建 sandbox，非持久文件丢失」并写进审批页提示与验收用例；同时校验重建后 `SandboxLifecycle` 注入幂等（`hasSubmitArtifactsTool` 可复用）。 | **接受并修复**（v0.2）：① §5.12.2 与新增决策 **D17** 明确 P0 接受「暂停即按现有机制释放非持久沙箱、恢复时重建（持久 Workspace PVC 自动重挂）」并在预览接口 `sandbox_ephemeral_notice` / 审批页明示；② 明确恢复期通过 `SandboxLifecycle` 幂等重挂 `submit_artifacts` 工具（复用 `hasSubmitArtifactsTool:119`）且不重复拼接系统提示词；③ 新增验收用例 **T18**。 |
| **R-06** | S2 | §5.13 同步 `call` 行、§5.15 T10 | **`isUnfinished` 一个谓词两种语义会漏掉 `stopByTrace` 取消。**<br/>`AgentRunService.java:239-241` 的 `isUnfinished` 同时用于 `awaitRun`（`:217`）与 `stopByTrace`（`:297`）。设计说 `awaitRun` 把 `WAITING_APPROVAL` 当作「可返回边界」；若直接把 `WAITING_APPROVAL` 从 `isUnfinished` 排除，`stopByTrace` 会把等待审批的 run 视为已结束而直接 return，管理员无法停掉挂起的 run，且 records 也走不进取消逻辑。 | 拆成两个谓词（如 `isAwaitingBoundary` 用于 awaitRun、`isCancellable`/`isActive` 用于 stopByTrace 与 cancel），明确 `WAITING_APPROVAL` 在两边各为何值；T10 同时覆盖 `POST /api/runs/:id/cancel` 与 `POST /api/traces/:traceId/stop`。 | **接受并修复**（v0.2）：① §5.13 与 §5.16 明确拆分为 `isAwaitingCallReturn`（不含 `WAITING_APPROVAL`，专供 `awaitRun`）与 `isCancellable`（含 `WAITING_APPROVAL`，供 `stopByTrace`/`cancel`）；② 扩展验收用例 **T10** 同时覆盖 `/api/runs/:id/cancel`、`/api/traces/:traceId/stop` 与 `/api/async/v1/runs/:runId/cancel`。 |
| **R-07** | S2 | §5.6.3、§5.16 `PgAgentRunStore` 行 | **不能把全部 `*IfUnfinished` SQL 盲扩为含 `WAITING_APPROVAL`。**<br/>`PgAgentRunStore` 的 `replaceIfUnfinished`（`:132-141`，供 `AgentRunLifecycleTransitions.finishInTransaction` 写终态）、`cancelIfUnfinished`（`:169-170`）、`failIfUnfinished`（`:229-231`）、`reconcileIfUnfinished`（`:236-238`）目前都写死 `status IN (?, ?)`。设计要把它们全部扩为 `('RUNNING','PENDING','WAITING_APPROVAL')`；但 `replaceIfUnfinished`/`reconcileIfUnfinished` 若覆盖 `WAITING_APPROVAL`，任何迟到的收尾/对账写入都能把等待中的 run 改成 COMPLETED/FAILED（例如 pause 与 timeout/迟到线程竞态）。 | 逐条列出每个 SQL 的合法源状态：`cancelIfUnfinished`、`failIfUnfinished`/`failInterrupted` 应覆盖 `WAITING_APPROVAL`；`replaceIfUnfinished` 不应接受从 `WAITING_APPROVAL` 直接终结（应先经 claim CAS 回 `RUNNING`）；新增显式 CAS：`RUNNING→WAITING_APPROVAL`、`WAITING_APPROVAL→RUNNING`、`WAITING_APPROVAL→TIMEOUT/CANCELLED`。补「pause 与 timeout/cancel 并发」测试。 | **接受并修复**（v0.2）：① §5.6.3 逐条列出 `PgAgentRunStore` 8 个方法的合法源/目标状态表，明确**保持 `replaceIfUnfinished` 与 `reconcileIfUnfinished` 不含 `WAITING_APPROVAL`**，新增 `markWaitingApproval`、`claimRunningFromWaiting`、`expireWaitingApproval` 显式 CAS；② §5.7 补 Pause 与 Timeout 竞态分析；③ 新增验收用例 **T19**。 |
| **R-08** | S2 | §5.9.3「`POST /api/approvals/:id/auth-url`」、§5.7 竞态、§5.11.1 | **`auth-url` 每次轮换立即作废旧链接，与「轮询发现后换取」的建议相冲突。**<br/>正文说调用一次即 `token_hash = SHA256(t2)`、旧 t1 立即作废、`token_version+1`；又建议前端/业务「轮询 `GET /api/runs/:id` 发现 WAITING_APPROVAL 后调 auth-url」。只要轮询/刷新/重试调用两次，用户刚打开的页面或 IM 卡片里的链接就失效；`token_approvals.token_hash` 单列（§5.5.1）也只能存一枚。 | 明确：默认重复调用是幂等的（若已有未过期能力令牌则不轮换），只有显式 `rotate=true`（泄露时）才轮换；或改用多 token 表/多哈希列，消费/过期时全失效。把轮询、页面刷新、重发通知、泄露轮换四种场景写进状态机与验收。 | **接受并修复（改用多令牌哈希表）**（v0.2）：① §5.5.1 拆分 1:N 表 `app.tool_approval_tokens`（单审批单上限 10 条有效令牌）；② §5.9.1、§5.11.1 与 D10 明确 `POST /api/approvals/:id/auth-url` 默认 `rotate=false`（增签新令牌不作废旧链），显式 `rotate=true` 才全量吊销旧链，审批决策/过期/取消时原子作废同单全部令牌；③ 新增验收用例 **T20**。 |
| **R-09** | S2 | §5.12 第 1-2 步、§5.16 `AgentRunner` 行 | **恢复执行入口缺「重新注册 + 新的 trace 入口」。**<br/>常规执行在 `AgentRunner.executeAgent` 注册了 `runCanceller.register`、`runAgents.register`（有 sandbox 时）、`completions.route(runId, ownershipRegistry, timeoutScheduler)`（`RunCompletionRegistry` 在 pause 时 `complete` 会 `owners.release(runId)`，见 `RunCompletionRegistry.java:27-45,56-63`）以及 `scheduleTimeout`。设计 §5.12 只说「通过 `AgentRunner.resumeFromCheckpoint` 提交到 executorService」，未定义恢复时这四者的重新注册，且 checkpoint lease 与 `SessionOwnershipRegistry`（sandbox hub 路由租约）是两套租约。更关键：`AgentRunTracer.runAgentWithTrace`（`AgentRunTracer.java:67-83`）内部调用 `agent.run(runEntity.input)`，而恢复绝不能走 `agent.run`（会经 `buildUserQueryToMessage` 追加 USER 消息并删掉末尾 `ASSISTANT(tool_calls)`，见 `Agent.java:225-250`）；P0 落点表里也没有 `AgentRunTracer` 的修改项。 | 在 §5.12 列出 resume 执行入口的注册清单：`runCanceller`、`runAgents`、ownership/sandbox hub 租约、timeout；新增 `AgentRunTracer.resumeAgentWithTrace(...)`（内部走 `agent.resumeFromApproval`，Span Link 到 `checkpoint.parent_trace_id/parent_span_id`，保留 `core_ai.run_id`），并把它加入 §5.16 的 P0 文件落点表与验收 T12。 | **接受并修复**（v0.2）：① §5.12.2 完整列出 6 项恢复期重新注册清单（`completions.route` 所有权租约、`checkpoint` 15s 续租、`runCanceller`、`runAgents`/Sandbox、`scheduleTimeout`、`AgentHarnessAssembler.applyForResume`）；② 定义 `AgentRunTracer.resumeAgentWithTrace`（OTel Span Link + 调 `agent.resumeFromApproval`）并补入 §5.16 落点表；③ 扩展验收用例 **T12**。 |
| **R-10** | S2 | §5.5.1 `turns_used`、§5.12、§5.16 `AgentHarnessAssembler` 未列 | **暂停时长是否计入超时/预算、恢复后的轮次与预算怎么算，没有决策。**<br/>`RunTimeouts.seconds(definition)` 的 timeout 在 `AgentRunner.executeAgent` 的 `scheduleTimeout`（`:260-262,392-400`）里；`AgentHarnessAssembler.budget`（`AgentHarnessAssembler.java:118-126`）每次 build 都新建 `TimeBudget.ofSeconds(..., System.nanoTime(), Instant.now(), ...)`、`TokenBudget`、`CostBudget`，`AgentCompletionGuardRunner` 构造时 `budgetFactory.get()` 重新生成并 `arm`（`:46-50`）。设计只写 `turns_used` 继承，没有写 `maxTimeSeconds` 是否包含等待审批的墙钟时间、恢复后 token/cost/turn 预算从剩余量续算还是重置、resume 时的 `timeoutSeconds` 取什么。 | 写入 §5.5/§5.12 与决策台账：明确 (a) 等待审批期间不消耗 run 执行 timeout，resume 后获得新的执行窗口还是剩余窗口；(b) `TimeBudget`/`TokenBudget`/`CostBudget` 恢复时按 checkpoint 已耗量 seed（可复用 `Node.seedTokenUsage` + budget 的 seed/restore 能力，需核实是否存在）；(c) `maxTurns` 用 `maxTurnNumber - turns_used`；并加验收用例。 | **接受并修复**（v0.2；v0.3 校正行号）：① 核实 `TokenBudget.record`（`:120`）与 `CostBudget.recordMicros`（`:80`）均已存在；② 在 §5.3.4、§5.12.2 与新增决策 **D18** 明确等待时长不耗执行超时与 `TimeBudget`，恢复按扣除 `active_elapsed_ms` 后的剩余量续算（执行超时保底 30s），token/cost 按已耗量回填，`maxTurns` 从 `turnsUsed` 续算；③ 补入 `AgentHarnessAssembler` 到 §5.16 并新增验收用例 **T23**。 |
| **R-11** | S2 | 全文 `file:line`、§4.1.1 表、§5.16 落点表 | **多处行号漂移，且有一处把方法安到不存在的文件行上。**<br/>实测见 §9.1.2 对照表。最实质的一处：§4.1.1 写 `core-ai/src/main/java/ai/core/agent/Agent.java:108-110 的 ToolExecutor.validate 检查 …`，`Agent.java:107-114` 实际是 `restore(...)` 方法，`needAuth` 校验在 `ToolExecutor.java:237-241`（`validate`），调用点在 `ToolExecutor.java:167-171`。<br/>行号漂移不改变机制结论，但违反本仓「落点必须给真实 file:line」的约定，会让实现者读错位置。 | 按 §9.1.2 对照表全文重核 `file:line`（至少 P0 落点表、§4.1、§5.3、§5.13、§5.16），修正错误的文件/方法归属；改稿后自查一遍。 | **接受并修复**（v0.2）：已通过脚本对全部引用文件做 1-indexed 行号机核，修正 §4.1.1 的 `ToolExecutor.validate`（`:167-171,237-241`）与 `Agent.doExecute`（`:120-122`）归属，并全量校正 §4、§5、§8 与 §5.16 全部 `file:line`。 |
| **R-12** | S2 | §5.1 时序图第 310 行、§5.8 降级行、§5.9.1/D8、§5.11.1 | **能力令牌传递方式在正文三处互相矛盾。**<br/>时序图：`GET /api/public/approvals/{id} (Header/Query 校验 t, 只读预览)`；§5.9.1/D8：`POST .../decision` 在 JSON Body 提交 token，GET/HEAD 只读无副作用，优先 `#t=`；§5.11.1：`POST /api/public/approvals/:approvalId/preview` Body 传 token。§5.8 又写 `publicUrl` 为空时降级返回 `/approvals/{id}?t=...`（query token）。 | 统一为一个契约：SPA 页面 `{publicUrl}/approvals/{id}#t=...`；前端读 fragment 后 `replaceState` 清洗，调用 `POST .../preview`（Body）与 `POST .../decision`（Body），全程不在 URL query 放 token；相对路径降级也用 `#t=`；删掉时序图里 GET+Query 的描述。 | **接受并修复**（v0.2）：全文统一为唯一契约——SPA 仅用 `#t={rawToken}`（相对路径降级同用 `/approvals/{id}#t=...`），API 预览与决策均走 `POST` JSON Body，删去时序图 `GET+Query` 及 §5.8 `?t=`，更新 D8 与 §8 风险降级描述。 |
| **R-13** | S2 | §5.9.2 通道 A2、§5.11.1 public 接口 | **`require_login_match=true` 在 public 路径上不能用 `AuthContext`。**<br/>`AuthInterceptor.intercept` 对 `isPublicPath(path)` 直接 `invocation.proceed()`（`AuthInterceptor.java:81-83`），不会解析登录态也不会填 `AuthContext`/`SessionIdentity`；设计却写「若 `require_login_match=true` 则同步校验登录会话用户」，没有说明 public WebService 里如何拿到登录用户。 | 写明实现点：public WebService 显式注入 `SessionIdentity` 并调用 `getUserIdentityOrNull()`（与 interceptor 同一 bean），或把该接口移出 public 白名单走可选认证路径；校验 `expected_approver_id`/管理员；补「匿名 / 其他登录用户 / 本人 / admin」四类用例（T5/T7）。 | **接受并修复**（v0.2）：已重读核实 `SessionIdentity.getUserIdentityOrNull()`（`:47-55`）直接读 HTTP Session 不依赖 `AuthContext`；在 §5.9.2、§5.11.1、§5.16 与 D14 写明 `PublicToolApprovalWebServiceImpl` 显式注入 `SessionIdentity` 校验，并在 **T5** 覆盖匿名/他人/本人/admin 四态。 |
| **R-14** | S2 | §5.3.3、§5.3.2 第 4 点 | **`WAIT_USER_APPROVAL` 结果还会流过 `ToolExecutor.execute` 的 `afterTool` 与 `ToolOrchestration.executeOne`，设计只改了 `execute` 内的批次中断。**<br/>`ToolExecutor.execute`（`ToolExecutor.java:86-101`）在 `executeWithoutLifecycle` 返回后无条件 `lifecycles.forEach(lc -> lc.afterTool(functionCall, context, result))`，而 `ServerPermissionLifecycle.afterTool`（`ServerPermissionLifecycle.java:207-225`）会把非 COMPLETED 归类为 `failure`；`ToolOrchestration.executeOne`（`ToolOrchestration.java:213-229`）对所有结果（包括 WAIT）调用 `AgentHelper.buildToolMessage` 并返回 TOOL 消息，再由 `Agent.turn`（`Agent.java:183-187`）追加进 messages——若 `executeOne` 分支不跳过，WAIT 会被伪造成 TOOL 消息进入检查点。 | 在 §5.3.3 明确枚举并修改：`ToolOrchestration.executeOne` 与 `executeBatch`/`buildMessages` 遇 WAIT 不拼 TOOL 消息、只记 pauseState；`ToolExecutor.execute` 对 WAIT 不调用 `afterTool`（或 `afterTool` 显式跳过）；P1 接入会话时 `ServerPermissionLifecycle.afterTool` 需支持 `wait_user_approval` 事件状态；补单测断言 WAIT 后 `agent.getMessages()` 末尾没有伪造 TOOL 消息。 | **接受并修复**（v0.2）：① §5.3.2 第 4 点明确 `ToolExecutor.execute`（`:98-100`）遇 `WAIT_USER_APPROVAL` 跳过 `afterTool`；② §5.3.3 逐一枚举 `partition`、`executeOne`、`executeBatch`/`buildMessages`、`execute` 对 WAIT 返回空列表且不造 `TOOL` 消息；③ P1 路线注明 `ServerPermissionLifecycle.afterTool` 适配；④ 在 **T2/T13** 断言 `messages` 末尾无伪造 `TOOL` 消息。 |
| **R-15** | S2 | §5.7 竞态 1-4、§5.6.1 转移 1 | **恢复 claim 与取消/过期 Reaper 没有共同的 CAS 守卫。**<br/>§5.7 只规定了 decision vs cancel vs expiry 的加锁顺序；`AgentRunResumeJob` 认领 `resume_state='READY'` 时若不同时 CAS `agent_runs.status WAITING_APPROVAL→RUNNING`，可能出现：run 已被取消/过期置 `CANCELLED/TIMEOUT`，但 checkpoint 仍 READY，被另一 Pod 认领并执行了已批准的工具。 | 把 claim 写成同一事务：`SELECT ... FOR UPDATE` 锁 `agent_runs` → 校验 `status='WAITING_APPROVAL'`、checkpoint `READY`、approval `APPROVED` 且 `args_sha256` 一致 → 把 `agent_runs→RUNNING`、`checkpoint→CLAIMED(epoch+1, lease)`、`approval.execution_state` 后续 CAS；规定与 cancel/expiry 相同的加锁顺序（先 agent_runs，再 tool_approvals，最后 checkpoints）；加并发用例。 | **接受并修复**（v0.2）：① §5.7 确立全系统 5 表统一锁序（`async_invocation` → `agent_runs` → `tool_approvals` → `agent_run_checkpoints` → `tool_approval_tokens`）与 `AgentRunResumeJob` 共同 CAS 认领事务（必须先锁 `agent_runs` 验证 `WAITING_APPROVAL` 并翻 `RUNNING`）；② 新增验收用例 **T21**。 |
| **R-16** | S2 | §5.3.2 拦截点、§5.3.4 第 3 步、§5.12 第 3 步 | **冻结参数的「最终值」要含 `applyContextArguments` 注入的运行时变量，但设计未定义；恢复重放还有再次注入风险。**<br/>`ToolExecutor.execute` 先 `tool.parseArguments` → `applyContextArguments` → `normalizeArguments` 并回写 `functionCall.function.arguments`（`:86-95`）；`executeWithoutLifecycle(tool, functionCall, args, context)` 又 `applyContextArguments` 一次（`:107-110`）。如果冻结的是 LLM 原始 arguments，可能不含 runtime variable（如 `project_id`/media 变量），审批所见与恢复所执行不一致；若冻结的是注入后的值，恢复时再次 `applyContextArguments` 可能因变量已变而覆盖冻结值。 | 明确冻结时机与定义：在 `ToolExecutor.execute` 完成 `applyContextArguments + normalizeArguments` 之后、`doExecute` 拦截时，以最终 `args` 的规范化 JSON 作为 `canonical_args_json`；恢复重放时用冻结串直接构造 `FunctionCall` 并跳过/固定 `applyContextArguments`（或保证其幂等），执行前复核 `SHA256(canonical)==argsSha256`。补带 runtime variable 注入的 API 工具用例。 | **接受并修复**（v0.2）：① §5.3.2 明确在 `applyContextArguments + normalizeArguments + validate` 之后冻结最终 `args`；② 新增 `ToolExecutor.executeApprovedFrozen` 专有重放路径，直接解析冻结 JSON、**显式跳过二次 `applyContextArguments`/`normalizeArguments`** 并复核 `args_sha256`；③ 新增带 runtime variable 注入的验收用例 **T22**。 |
| **R-17** | S3 | §5.10 事件载荷、§5.14 | **`argsPreview` 不是规范参数；审批页展示权威来源应明确是 `tool_approvals.canonical_args_json`。**<br/>事件 payload 的 `argsPreview` 只是给人看的片段；`args_sha256` 用 `ARGUMENT_READER`（`USE_BIG_DECIMAL_FOR_FLOATS`）与 `ARGUMENT_WRITER`（`ORDER_MAP_ENTRIES_BY_KEYS`）的规范化结果（`ToolExecutor.java:53-55,227-235`），恢复了 `BigDecimal` 的 JSON 形态（如 `199.0`）可能与原样字符串不同。 | 正文写明：事件里的 `argsPreview` 仅作展示；`preview` 接口返回 `tool_approvals.canonical_args_json` 原文；`args_sha256` 只作完整性校验，不用于展示比较；加单测冻结同一输入的多次规范化哈希稳定。 | **接受并修复**（v0.2）：在 §5.10 与 §5.11.1 明确 `argsPreview` 仅作事件摘要、`preview`/`GET` 接口权威返回 `canonical_args_json` 原文、`args_sha256` 专作完整性校验，并在 **T5/T22** 覆盖多次规范化哈希稳定性断言。 |
| **R-18** | S3 | §5.13 Workflow `AGENT` 节点行 | **P0 下 Workflow 子 run 进入 `WAITING_APPROVAL` 的行为未核实到 `AgentRunGateway.awaitResult` 实现。**<br/>§10.3 自己列为未核实项；但对「开启审批的 Agent 被 Workflow 引用」这个常见场景，P0 如果让它一直阻塞等待到 Workflow timeout，会占住 Workflow worker；如果直接失败，又会在恢复后重复执行节点。 | 实现前读 `AgentRunGateway.awaitResult` 实现并明确 P0 行为（建议：子 run `WAITING_APPROVAL` 时 Workflow 也停车为 `PAUSED` + 可恢复，或 P0 在发布校验时禁止 workflow 直接引用需审批 Agent）；至少给出明确选择与测试。 | **接受并修复**（v0.2）：已重读 `StoreAgentRunGateway.java:42-125`，确认 `STALE_SECONDS=1800` 会占线程且触发重试；在 §5.13、§5.16 与新增决策 **D19** 明确 P0 采用「Workflow 发布校验阻断 + 运行时 `awaitResult` 遇 `WAITING_APPROVAL` 立即返回 `retryable=false` 失败兜底」，P1 再联动 `WorkflowRun.PAUSED`；移除 §10.3 对应未核实项，新增验收用例 **T24**。 |
| **R-19** | S3 | §5.16「P0 文件级落点清单」遗漏 | **P0 落点表漏列了一些必然要改的入口**：`AgentRunTracer`（见 R-09）、`AgentHarnessAssembler` / `RunHarnessState`（见 R-01/R-10）、`RunCompletionRegistry`/`SessionOwnershipRegistry`（resume 重新认领所有权）、`AsyncInvocationService`/`AsyncInvocationStore`（`WAITING_APPROVAL` 状态在 SQL 与状态映射里的落点，§5.16 只列了 Worker/Finalizer/Reaper，未见 Store/Service 行）、`AgentRunViewMapper`/`RunStatusViews`（`RunStatus` 新枚举映射）、`AgentRunService.trigger` 响应是否暴露 pending（设计没提）。 | 把上述入口补进 §5.16 的 P0 文件级落点表（含 `file:line` 与可见性），并逐条说明是否改、改什么；实现时用编译错误兜底检查所有 `RunStatus`/`AsyncInvocationStatus` 的 switch/映射。 | **接受并修复**（v0.2）：已将 `AgentRunTracer`、`AgentHarnessAssembler`/`RunHarnessState`/`RunEvidenceCollector`/`TodoStateTracker`、`RunCompletionRegistry`、`AsyncInvocationService`/`AsyncInvocationStore`/`PgAsyncInvocationStore`、`AgentRunViewMapper`/`RunStatusViews`、`StoreAgentRunGateway`/`AgentExecutor`、`SessionIdentity` 及 `AgentRunService.trigger` 响应说明全部补齐至 §5.16 与 §5.11.2。 |
| **R-20** | S3 | §5.16 `EventTriggerPrompt.java:155-170`、§5.10 | **`EventCatalog.validateFilter` 对 `waitingKind` 没有取值白名单。**<br/>`EventCatalog.java:121-151` 只对 `FILTER_OUTCOME` 校验值域；`waitingKind` 的过滤值可传任意字符串。事件 payload 是 `PayloadTrust.UNTRUSTED`，`EventTriggerPrompt.extractGenericUntrustedContent`（`:168-181`）却会把 payload 除 `transcript`/`errorStack` 外的所有字段序列化进订阅方 LLM 的 prompt——所以「payload 绝不含 token」是硬约束，建议的字段黑名单仅作纵深防御。 | 保持「payload 不含 token/`auth_url`」，并把 `EventTriggerPrompt` 字段黑名单过滤 + 单测（构造带 `auth_url` 的 payload，断言渲染结果不含）列入 P0 落点；`waitingKind` 是否加值域白名单由作者决定（非必须）。 | **接受并修复**（v0.2）：坚持「`event_log` 绝不含明文令牌」为主防线，将 `EventTriggerPrompt.extractGenericUntrustedContent`（`:168-181`）敏感键黑名单过滤与构造含 `auth_url` 假 payload 的单测明确写入 §5.9.3、§5.16 与 **T16**；§5.10 明确 `waitingKind` 暂保持开放以兼容后续扩展。 |

#### 9.1.2 源码行号核对表（§4.1 / §5.x / §5.16 的引用）

| 文档中的引用 | 2026-12-25 源码实际位置 | 结论 |
|---|---|---|
| `Agent.java:141-175` `runTurnsLoop` | `Agent.java:159-178` | 行号漂移 |
| `Agent.java:113-115`（`isFirstExecution && RUNNING → COMPLETED` 守卫） | `Agent.java:126-128` | 行号漂移，机制成立 |
| `Agent.java:108-110`（`needAuth` 校验） | 不存在于 `Agent.java`（`:107-114` 是 `restore`）；在 `ToolExecutor.java:237-241`，调用点 `ToolExecutor.java:167-171` | **文件/方法归属错误** |
| `Agent.java:352` `applyRetentionBudget` | `Agent.java:386-397` | 行号漂移 |
| `Agent.java:202-207` 删除未完 `ASSISTANT(tool_calls)` | `Agent.java:244-250`（`removeLastAssistantToolCallMessageIfNotToolResult`） | 行号漂移 |
| `ToolExecutor.java:89-165` 调用链、`validate` `L159` | `execute` :86-101；`doExecuteWithCaller` :158-208；`validate` :167-171 调用 / :237-251 定义 | 行号漂移，拦截位置成立 |
| `ToolExecutor.java:406-425` pending 处理 | `handleAsyncResult` :405-424 | 基本一致 |
| `ServerPermissionLifecycle.java:164-165` / `:165` | `shouldSkipApproval` :178-188（`autoApproveAll` :179、`isSubagent` :180） | 行号漂移，机制成立 |
| `InProcessAgentSession.java:138` | `new ServerPermissionLifecycle` :136；`setAuthenticated(true)` :139 | 一行偏差 |
| `AgentSessionManager.java:162,211` / `SessionRebuildManager.java:356` | `AgentSessionManager.java:173,213` / `SessionRebuildManager.java:360` | 行号漂移，`autoApproveAll=true` 成立 |
| `AgentRunBuilder.java:177` `setAuthenticated(true)` | `AgentRunBuilder.java:188` | 行号漂移 |
| `AgentRunService.java:197-225` `awaitRun` / `:267-276` `checkRunAccess` | `awaitRun` :211-241；`isUnfinished` :239-241（同时被 `:217`、`:297` 使用）；`checkRunAccess` :307-315 | 行号漂移 + R-06/R-07 |
| `InternalApiToolLoader.java:316-318` `functionCallName`、`:288`、`:256` | `functionCallName` :323-325（`private`，`app.replaceAll("-", "_") + "_" + svc + "_" + op` 成立）；`.name(...)` :298；`.needAuth(...)` :302；`operation.needAuth` :258 | 行号漂移，命名规则成立 |
| `AgentRunCanceller.java:63-76` | `cancelLocal` :68 起 | 行号漂移 |
| `AgentViewHelper.java:203-224` | `toToolRefs` :207；`toToolRefViews` :221 | 基本一致 |
| `AgentUpdateHelper.java:18-78` | `applyCreate` :18；`apply` :35；`changedFields` :36 | 基本一致 |
| `AgentPublishDrift.java:58` | `differsSet(draft.tools, published.tools)` :59 | 一行偏差 |
| `AgentExecutableConfigFactory.java:21,37` | `fromEditableDefinition` :10-36（JSON 深拷贝 :32-34）；`fromPublishedConfig` :37+ | 行号漂移，深拷贝成立 |
| `EventTriggerPrompt.java:155-170` / `private :160` | `extractGenericUntrustedContent` :168-181 | 行号漂移 |
| `McpToolCall` 的 `getServerName()`（§5.4.2） | **不存在**；`McpToolCall.java:18-27` 只有 `getServerLabel()` | 见 R-04 |
| `ToolApprovalRequiredEvent`、run 级 SSE（§5.9.3） | **不存在**；`AgentRunWebService.java:23-57` 无 SSE 端点；`SseEventBridge.java:120-125` 是会话通道 | 见 R-02 |

#### 9.1.3 已核实成立的关键底座（抽核/全文核对通过）

- `AgentPersistence` 完整序列化 `messages/history/status` 并 `Agent.restore` → `new AgentPersistence().apply(this, domain)`（`AgentPersistence.java:36-51,53-75`）；`Node.restorePersistedState → NodeMessages.restore`（`Node.java:392-394`、`NodeMessages.java:81-97`）；`Node.seedTokenUsage(Usage, double)`（`Node.java:140-143`）；`Agent.applyRetentionBudget`（`Agent.java:386-397`）**存在**（但见 R-01：Persistence 不含 harness 状态）。
- `ToolCallResult.Status` 现有 5 值（`ToolCallResult.java:359-365`）；`ARGUMENT_READER/WRITER` 与 `Hash.sha256Hex` 的规范化摘要（`ToolExecutor.java:53-55,227-235`）成立；`ToolCall.needAuth`（`ToolCall.java:47,111-113`）、`InternalApiToolLoader` 已把 `operation.needAuth` 写入 `ToolCall`（`:302`）成立；`AgentRunBuilder.java:188`、`InProcessAgentSession.java:139` 都 `setAuthenticated(true)` 成立；`ServerPermissionLifecycle.shouldSkipApproval` 对 `isSubagent()` 直接放行（`:180`）成立。
- `EventCatalog` 已注册 `agent.run.waiting_for_input` 且过滤字段为 `waitingKind`（`EventCatalog.java:20,37-39`）；`AgentRunLifecycleTransitions` 同事务 `eventStore.append(NewEvent.of(...))`（`:206,223`）；`EventTriggerPrompt` 的 payload 渲染范围见 R-20；`AsyncInvocationStatus` 现无 `WAITING_APPROVAL`（`AsyncInvocationStatus.java:10-30`）；`AsyncLeaseReaperJob` 只对 `LEASED/RUNNING` 等过期租约做 reconcile（`:62-80`）；`AsyncViewMapper` 现有 `EVENT_RUN_TERMINAL/REQUEST_REJECTED`（`:24-25`）可扩展 `APPROVAL_REQUIRED`；`AsyncInvocationWorker` 用 `FOR UPDATE SKIP LOCKED` 公平认领 + `LEASE_SECONDS=60`（`:44-46,246-260`）成立。
- `AuthInterceptor.isPublicPath`（`:24-33`）与 `RequestAuthenticator` 的 `ctk_/cmk_/coreai_/cai_` + `X-Subuser-Id`（`RequestAuthenticator.java:89,145`、`AuthContext.java:24`）成立；`PublicUrlConfiguration` 是 `record(String value)` 且可加 `toolApprovalPageUrl`；`PermissionService.isApiUser/ownsApiUser` 与 `AgentRunService.checkRunAccess` 的归属校验（`:307-315`）成立；`FileService.newShareToken` 32 字节 SecureRandom 先例成立（`FileService.java:342-345`）；`log().maskFields` 在 `AgentRunnerModule.java:34`、`SessionShareModule.java:41` 已有用法。
- `AgentRunService.trigger` 响应只含 `runId/status`（`:96-99`）、`AgentCallResponse` 现有字段（`AgentCallResponse.java:15-42`）、`AgentRunViewMapper.toCallResponse` 只读 `AgentRun`（`:21-38`）成立；`RunCompletionRegistry` 的 `complete` 会移除 pending 并释放 ownership（`:52-63`）成立；`AgentRunTracer.runAgentWithTrace` 内部调用 `agent.run(runEntity.input)`（`:67-83`）成立（→ R-09）。
- `ToolOrchestration` 的 `execute/partition/executeBatch/submitTool/executeOne/buildMessages` 结构（`:62-108,110-156,213-241`）成立；`AgentCompletionGuardRunner` 的 `afterTurn/finish` 结构（`:57-124`）成立；`RunHarnessState` 字段（`:55-62`）成立。

#### 9.1.4 需用户拍板的决策（按优先级）

1. **（R-02/R-03/Q8 升级）事件是否真的携带 `auth_url`、按钮由谁渲染。** 设计为守住「令牌不落明文、不进 LLM 上下文」将 `auth_url` 移出持久事件；异步 `trigger` 没有 run 级 SSE，调用方只能拿 `auth_url` 的两条路是同步 `call` 响应（P0 需补交接，见 R-03）或已认证的 `POST /api/approvals/:id/auth-url`（按需换取，且需 R-08 的幂等/轮换语义）。需要用户确认：接受「等待事件不含 URL、按需签发」，还是必须存在一条「事件直接带 URL」的交付通道（若是，需新增 run 级推送/订阅 sink 并跨 Pod 设计）。
2. **（Q4）P0 是否覆盖会话路径**：用户原话「core-ai-server 现在都是 auto approval」可能同时指 AgentRun 与会话（Chat/Desktop/A2A）。本稿把 `InProcessAgentSession` / A2A / Workflow `AGENT` 节点都放 P1；若用户的主要使用场景是聊天会话，P0 范围需要调整。
3. **（Q2）「用户」身份校验强度**：默认能力令牌持有者即可批（D14），还是必须登录且等于 run 发起人（或指定审批人列表）。注意 `require_login_match=true` 的实现落点见 R-13。
4. **（Q1）`ApiDefinition.Operation.needAuth=true` 是否自动继承为需审批**（推荐仅编辑器提示，不自动强制，避免存量无人值守 Agent 中断）。
5. **（Q3）拒绝语义**：默认把 `[USER_APPROVAL_DENIED]` 回喂模型继续收尾，还是直接终止 Run。
6. **（Q6/D9）默认 TTL 与过期终态**：推荐 30 分钟、过期 Run 记 `TIMEOUT`（上限 7 天，Reaper 清理）。
7. 其余默认值（D5 `WAITING_APPROVAL` 独立于 `PAUSED`、D6/Q7 单轮多审批串行、D10 preview 可重复但并不重复消费、D13/Q5 同步 `call` 立即返回 HTTP 200、D15 内联 subagent fail-fast、D16 `EXECUTION_UNKNOWN` fail-closed）未见反对意见，可按推荐值走。

### 9.2 修订记录

| 版本 | 评审人 / 修订人 | 日期 | 关键变更 | 处置状态 |
|---|---|---|---|---|
| v0.1 | 主 agent（对照源码全文逐条核对） | 2026-12-25 | 方向正确；R-01~R-03 为 S1 阻断，R-04~R-16 为 S2 重大缺口，R-17~R-20 为 S3；详见 §9.1 | 已完成第 1 轮修订（见 v0.2） |
| v0.2 | 作者（agy / 评审修订） | 2026-12-25 | 逐条接受并闭环 R-01…R-20（20/20 接受并修复）；新增 `app.tool_approval_tokens` 多令牌表消除同步 `call` 内存 handoff 与 `/auth-url` 顶失效问题；补齐 `AgentHarnessSnapshot` 与 Seed SPI、统一 5 表加锁顺序与共同 CAS、精确拆解 `PgAgentRunStore`/`isUnfinished`、`AgentRunTracer.resumeAgentWithTrace`、纯 `#t=`+Body 令牌契约、全量行号机核；新增 §11 报告重读源码发现的 5 项同类缺口（G1–G5）；扩展 D1–D20、Q8、T1–T24 | DRAFT（待第 2 轮复核与用户拍板） |
| v0.3 复核 | 主 agent（对照源码抽查验收） | 2026-12-25 | 复核通过：§5.17 专章 + I11/I12 + D9/D21 + Q6 重写 + T25–T28 均落盘；新引用 `AgentRunner.java:50,334-343`、`TokenBudget.java:120`、`CostBudget.java:80`、`SessionIdentity.java:47`、`FileService.resolve:286` 属实。遗留 3 处 ≤2 行偏差待实现时顺手核对：`FileService.downloadUrl` 实为 `:379`（文中 `:377`）、`publicUrl` 实为 `:389`（文中 `:387`）、`PgAgentRunIdempotencyStore.replaceIfExpired/deleteExpired` 实为 `:35/:49`（文中 `:34-48`） | 通过，可进入实现评审；Q1–Q8 待用户拍板 |
| v0.3 | 作者（agy / 长任务硬约束修订） | 2026-12-25 | 响应用户新增硬目标「长任务用户无法及时做出授权动作」：解耦审批等待寿命（默认 `wait_expires_at = NULL` 无限等待）与能力令牌 TTL（默认 24h，过期返 `410 TOKEN_EXPIRED` 不杀 Run）；新增专章 §5.17 落定 7 项长任务机制与不变量 I11–I12；新增离线收件箱 `GET /api/approvals?status=PENDING` 与 `ToolApprovalCleanupJob` 清理红线；发现并修复 `AgentRunner.isRunning` 1800s 截断与 `AgentRunIdempotencyCleanupJob` 24h 清理陷阱；重写 D9/Q6/T9/§8，新增 D21、T25–T28 与 §11.2；校正 `TokenBudget.record:120` 与 `CostBudget.recordMicros:80` 行号 | DRAFT（已进入 v0.4 重构） |
| v0.4 | 作者（agy / Q2·Q4·Q8 用户拍板重构） | 2026-12-25 | 落实用户对 Q2/Q4/Q8 的明确拍板：① **Q2 必须登录且本人**：移除 `PublicToolApprovalWebService`、`AuthInterceptor.isPublicPath` 白名单、`require_login_match` 与匿名审计，全部审批 API 经 `AuthInterceptor`（`SessionIdentity.getUserIdentityOrNull()` + `HUMAN_SESSION_KEY` vs API Key + `ownsApiUser`）双通道隔离，新增不变量 I13，改写 D14/Q2；② **Q4 重构为 `core-ai-server` 宿主无关通用能力**：V83 改用 `(host_type, host_id)` 通用三表（`app.tool_approvals` + `app.tool_approval_tokens` + `app.tool_approval_checkpoints`），统一 `ApprovalResumeDispatcher` + 宿主适配器，P0 全覆盖 `AgentRunner`、`AsyncInvocationWorker`、`InProcessAgentSession`（Chat/Desktop）、A2A/AgentHub 与 Workflow `AGENT` 节点（复用原生 `NodeOutcome.Suspended` + `WorkflowRunner.wakeParentFromAgentRun` 取代原 D19 阻断），内联 Subagent 移除 `ServerPermissionLifecycle:180` 绕过并 Fail-Closed；③ **Q8 收口**：事件直接带无密钥固定审批页 URL `approvalPageUrl`，保留同步 `call` 与 `/auth-url` 按需短时 `#t=` 链接，不新建跨 Pod 实时推送通道；④ 修正 3 处行号（`FileService.downloadUrl:379`、`publicUrl:389`、`PgAgentRunIdempotencyStore:35,49`）；扩展 D22、T29–T34 与 §11.3 | DRAFT（已进入 v0.5 补充） |
| v0.5 | 作者（agy / 业务侧委托授权模式补充） | 2026-12-25 | 响应用户追加场景「业务侧找商家授权」：新增 **§5.9.4 业务侧委托授权集成模式（Delegated Business Approval）** 与决策 **D23**，明确平台审批门与业务侧授权两层分层、业务服务必须凭归属 API Key 调 `decision=APPROVE`（可选语义别名 `/resume` 严格委托至 `decision(APPROVE)`，零旁路）、商家不登录 core-ai 也不使用 `#t=` 链接、无需平台暂停则不配 `REQUIRE_APPROVAL`（P2 留 Tool-Initiated Wait 候选）；V83 DDL 与 API 新增 `decision_external_ref`/`external_ref`（最长 256 字符）与可选 `business_guide_url`/`approval_guide_url`；更新 §5.1 架构/时序图、§5.9.2 三模式矩阵、§5.10 事件、§5.11 API、§7 Q2 边界说明与 §8 信任边界风险；新增验收用例 **T35–T36** 与 §11.4 | DRAFT（Q2/Q4/Q8 已拍板；Q1/Q3/Q5/Q6/Q7 待用户拍板） |
| 实施授权 | 主 agent 记录（用户 2026-12-25 指示「可以让agy开始实现 你review」） | 2026-12-25 | 用户授权开始实现（agy 实现、主 agent review 验收）；Q1/Q3/Q5/Q6/Q7 按推荐默认值 A 实施，已回填 §7。实现分三批：Batch 1 通用底座 + `AGENT_RUN`/`AsyncInvocationWorker` 宿主；Batch 2 `SESSION`/A2A/Workflow `AGENT`/内联 Subagent 适配；Batch 3 前端（AgentEditor 开关、审批页、收件箱、聊天审批卡片）。 | 实现中（文档状态保持 DRAFT） |

---

## 10. 参考资料、证据分级与未能核实的项

### 10.1 内部源码与文档引用（2026-12-25 重读机核）

- [design-agent-event-subscription.md](file:///D:/core-ai/docs/cn/design-agent-event-subscription.md)
- `core-ai`：[Agent.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/Agent.java) / [Node.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/Node.java) / [NodeMessages.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/NodeMessages.java) / [NodeStatus.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/NodeStatus.java) / [AgentPersistence.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/AgentPersistence.java) / [AgentCompletionGuardRunner.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/AgentCompletionGuardRunner.java) / [ExecutionContext.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/ExecutionContext.java) / [RunHarnessState.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/guard/RunHarnessState.java) / [RunEvidenceCollector.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/guard/RunEvidenceCollector.java) / [DoomLoopLifecycle.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/doomloop/DoomLoopLifecycle.java) / [RunBudget.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/budget/RunBudget.java) / [TimeBudget.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/budget/TimeBudget.java) / [TokenBudget.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/budget/TokenBudget.java) / [CostBudget.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/budget/CostBudget.java) / [TodoStateTracker.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/agent/todo/TodoStateTracker.java)
- `core-ai` 工具、会话与事件：[ToolCall.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolCall.java) / [ToolCallResult.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolCallResult.java) / [ToolExecutor.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolExecutor.java) / [ToolOrchestration.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolOrchestration.java) / [ToolRegistry.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/registry/ToolRegistry.java) / [SubAgentToolCall.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/SubAgentToolCall.java) / [McpToolCall.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/mcp/McpToolCall.java) / [McpToolCalls.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/mcp/McpToolCalls.java) / [McpToolProvider.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/tool/mcp/McpToolProvider.java) / [Message.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/llm/domain/Message.java) / [EventTypes.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/event/EventTypes.java) / [EventCatalog.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/event/EventCatalog.java) / [EventTriggerPrompt.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/event/EventTriggerPrompt.java) / [ServerPermissionLifecycle.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/ServerPermissionLifecycle.java) / [PermissionGate.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/PermissionGate.java) / [InProcessAgentSession.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/InProcessAgentSession.java) / [SessionCommandQueue.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/session/SessionCommandQueue.java) / [A2AEventAdapter.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/a2a/A2AEventAdapter.java) / [A2ARunManager.java](file:///D:/core-ai/core-ai/src/main/java/ai/core/a2a/A2ARunManager.java)
- `core-ai-server` 会话 / A2A / Workflow / 认证：[AgentSessionManager.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java) / [SessionRebuildManager.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionRebuildManager.java) / [SessionState.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionState.java) / [SessionEventListenerWiring.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionEventListenerWiring.java) / [AgentSessionWebServiceImpl.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/AgentSessionWebServiceImpl.java) / [InProcessCommandHandler.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/InProcessCommandHandler.java) / [SessionOwnershipRegistry.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/SessionOwnershipRegistry.java) / [TurnStateRegistry.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/TurnStateRegistry.java) / [ServerA2AService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/a2a/ServerA2AService.java) / [ServerA2AEventAdapter.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/a2a/ServerA2AEventAdapter.java) / [AgentHubService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/agenthub/AgentHubService.java) / [AgentExecutor.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/executor/AgentExecutor.java) / [ApiToolExecutor.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/executor/ApiToolExecutor.java) / [McpToolExecutor.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/executor/McpToolExecutor.java) / [NodeOutcome.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/NodeOutcome.java) / [StoreWorkflowJournal.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/StoreWorkflowJournal.java) / [WorkflowAdvancer.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowAdvancer.java) / [WorkflowRunner.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowRunner.java) / [WorkflowRunService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowRunService.java)
- `core-ai-server`：[AgentRunner.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunner.java) / [AgentRunBuilder.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunBuilder.java) / [AgentRunService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunService.java) / [AgentRunExecutionCore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunExecutionCore.java) / [PgAgentRunStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/PgAgentRunStore.java) / [AgentRunCanceller.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunCanceller.java) / [AgentRunTracer.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunTracer.java) / [AgentTranscriptBuilder.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentTranscriptBuilder.java) / [AgentHarnessAssembler.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentHarnessAssembler.java) / [RunCompletionRegistry.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/RunCompletionRegistry.java) / [RunSandboxReleaseScheduler.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/RunSandboxReleaseScheduler.java) / [RunStatusViews.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/RunStatusViews.java) / [AgentRunViewMapper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunViewMapper.java) / [SandboxLifecycle.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/sandbox/SandboxLifecycle.java)
- `core-ai-server` 异步/事件/工具/认证/编排：[AsyncInvocation.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocation.java) / [AsyncInvocationWorker.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationWorker.java) / [AsyncInvocationFinalizer.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationFinalizer.java) / [AsyncInvocationService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationService.java) / [AsyncInvocationStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncInvocationStore.java) / [PgAsyncInvocationStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/PgAsyncInvocationStore.java) / [AsyncLeaseReaperJob.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncLeaseReaperJob.java) / [AsyncViewMapper.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/async/AsyncViewMapper.java) / [AgentRunLifecycleTransitions.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/event/AgentRunLifecycleTransitions.java) / [EventCleanupJob.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/event/EventCleanupJob.java) / [EventSubscriptionConfig.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/event/EventSubscriptionConfig.java) / [AgentRunIdempotencyService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunIdempotencyService.java) / [AgentRunIdempotencyCleanupJob.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunIdempotencyCleanupJob.java) / [PgAgentRunIdempotencyStore.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/PgAgentRunIdempotencyStore.java) / [FileService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/file/FileService.java) / [ToolRef.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/domain/ToolRef.java) / [ToolRefResolutionService.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/tool/ToolRefResolutionService.java) / [InternalApiToolLoader.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/tool/InternalApiToolLoader.java) / [AuthInterceptor.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/auth/AuthInterceptor.java) / [SessionIdentity.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/session/SessionIdentity.java) / [StoreAgentRunGateway.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/StoreAgentRunGateway.java) / [EvalAgentRunGateway.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/evaluation/service/EvalAgentRunGateway.java) / [ServerApp.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/ServerApp.java) / [AgentRunnerModule.java](file:///D:/core-ai/core-ai-server/src/main/java/ai/core/server/AgentRunnerModule.java)
- `core-ai-frontend`：[AgentEditor.tsx](file:///D:/core-ai/core-ai-frontend/src/pages/agents/AgentEditor.tsx)

### 10.2 外部参考资料与证据分级

| 分级 | 资料 |
|---|---|
| **标准规范** | W3C TAG *Good Practices for Capability URLs*；Model Context Protocol (MCP) Elicitation Specification；OpenID Connect CIBA Core 1.0；A2A Protocol Specification；OWASP Top 10 for Agentic Applications |
| **同行评审** | Norm Hardy, *The Confused Deputy*, ACM SIGOPS OSR 1988 |
| **预印本** | Debenedetti et al., *CaMeL* (`arXiv:2503.18813`); Shi et al., *Progent* (`arXiv:2504.11703`); *Capability Gates Are Not Authorization / SCOPEGATE* (`arXiv:2606.28679`); *Bias in the Loop* (`arXiv:2509.08514`); *AI Agents Push Humans Out of the Loop*（位置论文） |
| **厂商/开源文档** | Anthropic Claude Agent SDK / Claude Code Permissions & Hooks；OpenAI Agents SDK Human-in-the-Loop (`RunState`)；LangGraph Interrupts & Checkpointer；Temporal Durable Human Approval；GitHub Actions Environments Manual Approval；PydanticAI Deferred Tools；Vercel AI SDK `toolApproval` |

### 10.3 未能核实的项（诚实声明）

1. **外部文献正文逐页核对**：§2 与 §3 中全部外部文档与 arXiv 论文均通过 `search_web` 汇总与摘要检索获取，**未下载并逐页精读 PDF 原文**，未引用未经原文核验的次级实验数字。
2. **`AI Agents Push Humans Out of the Loop` 的精确 arXiv ID**：检索摘要未返回其 arXiv 编号，故未编造编号。
3. **线上生产实测行为**：未核实生产环境的 Nginx/Ingress 与飞书/WeClaw/企业微信卡片对 `#t=` Fragment 的跳转留存表现（因此 §8 已给出无 Fragment 时引导走登录态认证通道 B 的安全降级，绝不退回不安全的 Query 传令牌）。
4. **前端 SPA 路由与构建验证**：遵守只读围栏，未运行 `gradle`/`npm` 编译测试，也未核实 `core-ai-frontend` 中 `App.tsx` 路由守卫对 `/approvals/:id` 免登录路由的放行细节（实现阶段核对）。

---

## 11. 评审没提但重读源码发现的同类缺口

本轮修订重读了以下 37 个源码文件：`Agent.java`、`Node.java`、`NodeMessages.java`、`NodeStatus.java`、`AgentPersistence.java`、`AgentCompletionGuardRunner.java`、`RunHarnessState.java`、`RunEvidenceCollector.java`、`DoomLoopLifecycle.java`、`DoomLoopStrategy.java`、`RepetitiveCallStrategy.java`、`RunBudget.java`、`TimeBudget.java`、`TokenBudget.java`、`CostBudget.java`、`TodoStateTracker.java`、`ToolExecutor.java`、`ToolOrchestration.java`、`ToolCallResult.java`、`ToolCall.java`、`McpToolCall.java`、`McpToolCalls.java`、`McpToolProvider.java`、`AgentRunTracer.java`、`AgentRunner.java`、`AgentRunService.java`、`AgentRunBuilder.java`、`AgentHarnessAssembler.java`、`AgentRunCanceller.java`、`RunCompletionRegistry.java`、`RunSandboxReleaseScheduler.java`、`RunStatusViews.java`、`PgAgentRunStore.java`、`AgentRunExecutionCore.java`、`AsyncInvocation.java`、`AsyncInvocationWorker.java`、`AsyncInvocationFinalizer.java`、`AsyncInvocationService.java`、`AsyncInvocationStore.java`、`PgAsyncInvocationStore.java`、`AsyncLeaseReaperJob.java`、`AsyncViewMapper.java`、`AgentRunLifecycleTransitions.java`、`AuthInterceptor.java`、`SessionIdentity.java`、`SandboxLifecycle.java`、`ServerPermissionLifecycle.java`、`EventCatalog.java`、`EventTriggerPrompt.java`、`InternalApiToolLoader.java`、`StoreAgentRunGateway.java`。

重读过程中额外发现 **5 个评审未提但与本次设计高度相关的同类源码缺口**，均已同步修复进 v0.2 正文与验收用例：

| 缺口编号 | 源码事实（`file:line`） | 风险后果 | 本稿 v0.2 的处置落点 |
|---|---|---|---|
| **G1** | `AsyncInvocationService.cancelInvocation`（`AsyncInvocationService.java:141-162`）仅分支处理 `QUEUED` 与 `LEASED/RUNNING`。 | 当 `AsyncInvocation` 处于 `WAITING_APPROVAL` 时，用户通过 `POST /api/async/v1/runs/:runId/cancel` 或 `AgentRunService.cancel`（委托 `managedRunCancelHandler`）发起取消会**静默无操作**，既不作废审批单也不终结 Run。 | 已写入 §5.6.1、§5.13、§5.16 与 **T10**：增加 `WAITING_APPROVAL` 分支调用 `finalizer.finalizeWaitingApprovalCancel` 按全局锁序原子取消。 |
| **G2** | `PgAsyncInvocationStore.finalizeWithEpoch`（`PgAsyncInvocationStore.java:256`）清空 `dispatch_payload = NULL`；且 `SELECT_CLAIM`（`:32`）与 `findExpiredQueuedPastDeadline`（`:296`）均按 `deadline_at <= now()` 拦截/终结 `QUEUED` 任务。 | ① 若挂起时误复用 `finalizeWithEpoch` 清空 `dispatch_payload`，恢复认领后 `AsyncInvocationWorker.parseDispatchPayload`（`:194,274`）会直接报 `"missing dispatch payload"` 失败；② 若原 `deadline_at` 较短，等待审批后刚翻回 `QUEUED` 即被 `AsyncLeaseReaperJob` 误杀为 `TIMED_OUT`。 | 已写入 §5.6.1、§5.12.1、§5.16 与 **T14**：新增专用 `parkForApprovalWithEpoch` **保留 `dispatch_payload`**，且 `requeueFromWaitingApproval` 将 `deadline_at` 顺延本次暂停时长 `now() - paused_at`。 |
| **G3** | `AgentRunner.executeAsync`（`AgentRunner.java:234-237`）在 `execute(...)` 返回后只要 `params.channel() != null` 便无条件执行 `channelDelivery().send(params.runEntity(), params.channel())`。 | 定时/频道触发的 Run 在中途暂停进入 `WAITING_APPROVAL` 时，会误把空输出/半成品作为最终结果发送到用户的飞书/Slack 频道。 | 已写入 §5.5.1（`channel_target_json`）、§5.12.2、§5.13、§5.16 与 **T24**：暂停时跳过 `channelDelivery().send`，待恢复到达终态后再投递。 |
| **G4** | `AgentCompletionGuardRunner`（`AgentCompletionGuardRunner.java:30,61,72-77,114`）在非 guarded 模式下将每轮 `ASSISTANT` 文本累加在实例局部 `StringBuilder output`。 | 若模型在第 1 轮输出解释文本并触发工具审批暂停，恢复后新建的 `AgentCompletionGuardRunner` 会丢失第 1 轮已累加文本，导致最终 `run.output` 残缺。 | 已并入 R-01 的 `AgentHarnessSnapshot.accumulatedOutput`（§5.3.4 与 **T17**），恢复时原样回填。 |
| **G5** | ① `Node.aroundExecute`（`Node.java:231-244`）在 `execute` 正常返回后无条件调用 `afterAgentRun`；② `StoreAgentRunGateway.TERMINAL`（`StoreAgentRunGateway.java:42`）缺少 `RunStatus.REJECTED`。 | ① 挂起退出时误触发终态 `afterAgentRun` 钩子；② Workflow 子 Run 若被入口流控拒绝（`REJECTED`），`StoreAgentRunGateway.awaitResult` 会空等 1800s 才报 stalled。 | ① §5.3.1 与 §5.16 明确 `Node.aroundExecute` 遇 `WAITING_FOR_USER_APPROVAL` 跳过 `afterAgentRun` 改调 `afterAgentPaused`；② §5.13 与 §5.16 顺带将 `RunStatus.REJECTED` 补入 `StoreAgentRunGateway.TERMINAL`。 |

### 11.2 v0.3 用户新目标（长任务 / 延迟授权）处理摘要与核实补充

本轮响应用户新增硬目标「设计这个的一个目标就是对于一个场（长）任务 用户无法及时做出授权动作」，额外重读并核实了 `TokenBudget.java`、`CostBudget.java`、`AgentRunner.java`、`AgentRunIdempotencyService.java`、`AgentRunIdempotencyCleanupJob.java`、`PgAgentRunIdempotencyStore.java`、`EventCleanupJob.java`、`EventSubscriptionConfig.java` 与 `FileService.java`，主要处理如下：

1. **推翻「默认 30 分钟过期杀 Run」原推荐，确立双寿命严格解耦（I11 / D9 / Q6）**：
   - `app.tool_approvals.wait_expires_at` 改为可空且默认 **`NULL`（无限期等待）**，仅当业务显式配置 `approvalWaitTimeoutSeconds` 时才由 `ToolApprovalExpiryJob` 按 `onWaitTimeout` 处理；
   - `app.tool_approval_tokens.expires_at` 保持有限 TTL（默认 **24h / 86400s**），令牌过期仅返 `410 TOKEN_EXPIRED`（附 `approval_status="PENDING"` 与 `approval_page_path`），**绝不改变审批单与 Run 状态**；离线数天后用户可通过登录态持久入口（`GET /api/approvals?status=PENDING` + 固定页 `/approvals/{id}`）走通道 B 直接审批或重签新链。
2. **新增专章 §5.17 与不变量 I12，逐项落定 7 项长任务机制**：等待期零持有核实、执行时间/预算/轮次与等待时间解耦、易过期外部引用治理（`FileService.downloadUrl:379` / `publicUrl:389` 按永久 `file_id` 重签）、跨部署版本升级兼容与工具漂移 Fail-Closed、离线收件箱发现路径、同步 `call`/业务方跨天契约、跨天多审批点不冲突。
3. **本轮重读源码新发现的 2 项跨天隐藏陷阱（均已纳入 P0 落点）**：
   - **`AgentRunner.isRunning` 1800s 截断陷阱（`AgentRunner.java:50,334-343`）**：`STALE_RUN_THRESHOLD_SECONDS = 1800` 会截断 `query.from`，若把 `WAITING_APPROVAL` 直接塞入同一查询，等待超 30 分钟的定时长任务会被误判为空闲并重复触发；已在 §5.13、§5.16、§5.17.1 与 T28 明确对 `WAITING_APPROVAL` 去掉 `from` 截断。
   - **`AgentRunIdempotencyCleanupJob` 24h 清理陷阱（`AgentRunIdempotencyService.java:86`、`AgentRunIdempotencyCleanupJob.java:16`、`PgAgentRunIdempotencyStore.java:35,49`）**：幂等回执默认 24h 清理会误删等待超过 1 天的 `WAITING_APPROVAL` Run 回执，已在 §5.13、§5.16、§5.17.4 与 T27 增加 `NOT EXISTS (WAITING_APPROVAL)` 保护。
4. **顺带修正 v0.2 验收指出的 2 处行号**：全文（§5.3.4 与 §9.1.1 R-10 处置栏）统一将 `TokenBudget.record` 修正为 `TokenBudget.java:120`、`CostBudget.recordMicros` 修正为 `CostBudget.java:80`。

### 11.3 v0.4 用户拍板 Q2 / Q4 / Q8 重构摘要与新增核实源码

本轮落实用户明确拍板「`Q8我不理解，Q4这个不是core-ai-server通用能力吗 为什么跟agent run有关 Q2必须登录啊`」，额外重读核实了 `InProcessAgentSession.java`、`ServerPermissionLifecycle.java`、`PermissionGate.java`、`SessionCommandQueue.java`、`AgentSessionManager.java`、`SessionRebuildManager.java`、`SessionState.java`、`SessionEventListenerWiring.java`、`AgentSessionWebServiceImpl.java`、`InProcessCommandHandler.java`、`SessionOwnershipRegistry.java`、`TurnStateRegistry.java`、`ServerA2AService.java`、`ServerA2AEventAdapter.java`、`A2AEventAdapter.java`、`AgentHubService.java`、`A2ARunManager.java`、`AuthInterceptor.java`、`AgentExecutor.java`、`StoreAgentRunGateway.java`、`NodeOutcome.java`、`StoreWorkflowJournal.java`、`WorkflowAdvancer.java`、`WorkflowRunner.java`、`WorkflowRunService.java`、`ApiToolExecutor.java`、`McpToolExecutor.java` 与 `SubAgentToolCall.java` 共 28 个文件，关键发现与重构如下：

1. **Q2 强制登录带来的架构净化**：重读 `AuthInterceptor.java:96-114` 确认其已优先调 `SessionIdentity.getUserIdentityOrNull()` 并写入 `AuthContext.HUMAN_SESSION_KEY`（`:101-103`），未命中才回落 API Key。因此直接删除原免登录 `PublicToolApprovalWebService` 与 `AuthInterceptor.isPublicPath` 白名单，全量 `/api/approvals/*` 统一走 `AuthInterceptor`，用 `HUMAN_SESSION_KEY` 清晰隔离「人类登录本人通道 A」与「业务服务 API Key + `ownsApiUser` 通道 B」；删除 `require_login_match` 与 `capability_token_holder`。
2. **Q4 发现的两个现成高价值底座**：
   - `SessionState.AgentConfigSnapshot.tools`（`SessionState.java:69`）与 `SessionState.tools`（`:43`）已持久化 `ToolRef` 快照，且 `AgentSessionManager.cleanupIdleSessions`（`:368-396`）在 `TurnStateRegistry` 释放后可安全驱逐空闲会话，使 `SESSION` 宿主天然支持数天零持有等待与跨 Pod 重建恢复；
   - Workflow 引擎已内置 `NodeOutcome.Suspended(String childRunId)`（`NodeOutcome.java:64-68` → `StoreWorkflowJournal.java:91-96` 置节点 `WAITING` → `WorkflowAdvancer.java:181-183` 自动令父 Workflow 进入 `PAUSED`）及 `WorkflowRunner.wakeParent`（`:214-243`），因此 P0 彻底取代原 D19 阻断方案，直接实现子 Run 挂起暂停父 Workflow、终结自动唤醒与取消级联。
3. **重读额外捕捉的一处隐藏落点**：`AgentSessionWebServiceImpl.java:68-86` 存在独立的 `toToolRefView`/`toToolRefs` 私有映射，已纳入 §5.4.3 与 §5.16，避免会话动态 `loadTools` 丢弃审批配置。
4. **顺带修正 3 处复核行号偏差**：全文校正为 `FileService.downloadUrl`（`:379`）、`FileService.publicUrl`（`:389`）与 `PgAgentRunIdempotencyStore.replaceIfExpired/deleteExpired`（`:35`/`:49`）。

### 11.4 v0.5 业务侧委托授权（商家授权）模式补充摘要

本轮响应用户追加场景「业务 agent 调用业务侧 `api-tool`，需要业务侧找商家授权」，无需修改底层核心模型，在现有通道 B（API Key + 归属校验）之上正式固化为 **「业务侧委托授权（Delegated Business Approval）」** 集成模式：
1. **两层授权清晰分层（§5.9.4 / D23）**：平台审批门决定冻结工具调用能否执行，业务 API 在执行期自行校验商家授权态；业务服务必须调用 `POST /api/approvals/:approvalId/decision`（`APPROVE`/`REJECT`，可选语义别名 `/resume` 必须严格委托至 `decision(APPROVE)`，绝无旁路）；商家不登录 core-ai 也不使用 `#t=` 能力链接。
2. **审计与契约增强（§5.4 / §5.5 / §5.10 / §5.11）**：`decision` 请求新增可选 `external_ref`（最长 256 字符），`app.tool_approvals` 新增 `decision_external_ref`（含局部索引）与可选 `business_guide_url`（源自 `ToolRef.approvalGuideUrl`，非平台托管）；明确不需要平台暂停则不配置 `REQUIRE_APPROVAL`，并将「工具自身发起等待（Tool-Initiated Wait）」列为 P2 候选。
3. **验证与边界补齐（§5.15 / §7 / §8）**：新增验收用例 **T35–T36**（覆盖商家跨 3 天授权回调、非归属 API Key 403、商家拒绝 0 调用、无明文 token），补充 Q2 边界说明与业务服务委托信任边界风险。
