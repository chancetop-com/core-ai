# 沙箱长任务（Long-running Sandbox Job）— 独立架构评审报告

| 项目 | 内容 |
|---|---|
| 评审对象 | [design-sandbox-long-running-job.md](design-sandbox-long-running-job.md)（v1.1，已纳入用户决策 D1–D5） |
| 评审日期 | 2026-12-01 |
| 评审角色 | 独立架构审查者（只读源码交叉复核，不修改任何代码/配置） |
| 评审结论 | **`Needs rework`（方向正确、决策完整，但存在 4 个实现级 Blocker，需在开工前补齐具体契约，避免 MVP 上线即踩坑）** |
| 问题统计 | **Blocker: 4** · **Major: 5** · **Minor: 3**（共 12 项） |

---

## 1. 评审范围与方法

### 1.1 评审范围
- 修订后的技术设计文档 `docs/cn/design-sandbox-long-running-job.md`（v1.1，重点核查 D1–D5 决策落地后的全链路闭合性、边界条件、跨组件契约、故障恢复与回滚可行性）。
- 关联基线设计 `docs/cn/design-server-background-tasks.md` 与 UAT 事故证据 `.core-ai/tmp/uat-sandbox-timeout-evidence.md`。

### 1.2 核对方法
逐条回到代码库 HEAD 与环境配置仓库的真实源码（`file:line`）独立复核设计文档的每一项核心假设、边界条件与调用链，**不以文档自述为准**。本次直接复核的核心源码清单：
- `core-ai`: `SandboxConstants.java`、`SandboxConfig.java`、`ToolCallAsyncTaskManager.java`、`AsyncTaskData.java`、`ToolCallResult.java`、`TaskAwaitCoordinator.java`、`ToolExecutor.java`、`Agent.java`、`ShellCommandTool.java`、`PythonScriptTool.java`、`AsyncTaskOutputTool.java`、`InProcessAgentSession.java`
- `core-ai-server`: `RuntimeGovernanceModule.java`、`SandboxModule.java`、`SandboxService.java`、`SandboxManager.java`、`LazySandbox.java`、`WorkspaceSandbox.java`、`SandboxClient.java`、`SandboxRuntimeProtocol.java`、`SandboxEvictionPolicy.java`、`SandboxCleanupJob.java`、`SandboxHubBinding.java`、`AgentSandboxProvider.java`、`AgentSandbox.java`、`AgentSandboxExtensionsClient.java`、`AgentSandboxCleanupService.java`、`SandboxClaimSpecBuilder.java`、`KubernetesSandboxProvider.java`、`AsyncToolTaskService.java`、`PgAsyncTaskPersistence.java`、`IdleSessionCleanupJob.java`、`AgentSessionManager.java`、`PgOwnershipStore.java`、`InProcessCommandHandler.java`、`SandboxHubService.java`、`SandboxHubWebServiceImpl.java`、`SandboxHubCommands.java`、`SandboxHubCallCommandPayload.java`、`SandboxHubBinder.java`、`SessionTokenService.java`、`HubCallAuditService.java`、`PgHubCallStore.java`、`HubCallQueryService.java`、`HubCall.java`、`WorkspaceSandboxCRBuilder.java`、`WorkspaceDefaults.java`、`WorkspaceLeaseHeartbeat.java`、`RuntimeLimits.java`
- `core-ai-api`: `HubCallView.java`
- `core-ai-sandbox-runtime`: `main.go`、`hubproxy.go`
- 环境配置：`D:\fbr-env-project\azure\uat\kube\resource\app\ai\20-core-ai-server-sandbox-pool.yml`

---

## 2. 结论摘要

**结论：`Needs rework`（不可直接按当前稿开工；补齐 4 个 Blocker 设计契约后即可进入 MVP 实施）。**

**一句话理由**：方案 D 的分层演进方向与 D1–D5 决策组合整体成立，但源码逐行复核暴露出 **4 个致命实现断层**——`SandboxClient.pollTask` 遇传输异常直接返回 `FAILED` 终态且复用 1800s HTTP 超时会击穿容错并阻塞整 Pod 轮询、Server 重启后缺失沙箱自动 reattach 与内存 Token 兜底重签导致 2h 作业实际无法跨重启存活、D2「先汇报再等确认」缺服务端硬护栏与过期/幂等机制、以及 D3 `hub_calls` 聚合在防伪造/增量累加/挂起子调用/查询视图上存在契约缺口——若不先修补设计直接编码，2 小时作业与滚动发布场景仍会大面积失败。

---

## 3. 问题清单（按 Blocker / Major / Minor 分级）

### 3.1 Blocker（阻断开工，必须在设计补齐后才能进入实现）

#### `[B-1]` `SandboxClient.pollTask` 异常返回终态 `FAILED` 且复用 1800s HTTP 超时，击穿 `consecutiveMisses` 容错并可拖垮整 Pod 轮询线程
- **位置**：设计文档 §6.3.2、§6.3.3、§7 #2/#9；源码 `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxClient.java:48-61, 167-179`、`AgentSandbox.java:43, 79-81`、`core-ai/src/main/java/ai/core/tool/ToolCallAsyncTaskManager.java:214-244`。
- **问题描述**：
  1. 设计文档只修了 `ToolCallAsyncTaskManager` 中 `pollCount` → `consecutiveMisses`（仅在 `poller.poll() == null` 时计数），却**遗漏了上游 `SandboxClient.pollTask()` 的真实行为**：当网络抖动、连接被拒或读超时抛出异常时，`SandboxClient.pollTask()`（`:174-178`）返回的是 **`ToolCallResult.hardFailed("Failed to poll task: ...")`**（`Status.FAILED`，`isTerminal() == true`），**而不是 `null`**！`ToolCallAsyncTaskManager.pollSandboxTask()`（`:216-228`）收到非空 `FAILED` 后，直接跳过 `if (result == null)` 容错分支，进入 `finishSandboxObservation()` 并立即将健康运行中的 2h 作业永久标记为 `FAILED` 终态！
  2. `SandboxClient.pollTask()`（`:172`）复用了 `httpClient`（其超时为 `SandboxConstants.REQUEST_TIMEOUT_SECONDS = 1800s` = **30 分钟**，`AgentSandbox.java:43`），而非 3s 短超时的 `probeClient`（`:58-61`）。如果任意一个沙箱所在节点故障造成 TCP 黑洞，单次 `pollTask` 会把单线程调度任务 `async-tool-task-poll` 卡死 **30 分钟**，连带饿死该 Server Pod 上所有其他会话的作业轮询与保活续期！
- **影响**：2 小时运行期间，单次瞬时网络抖动就会直接把作业误杀为永久 `FAILED`（`consecutiveMisses=6` 完全失效）；单个黑洞 Pod 会级联拖垮全 Pod 长作业保活。
- **建议修法**：
  1. 为 `pollTask()`（及 `cancelTask()`）配置独立的短超时 HTTP 客户端（如 `connectTimeout=2s, readTimeout=5s`），严禁复用 1800s `httpClient`；
  2. `SandboxClient.pollTask()` 捕获传输层异常或收到 502/503/504 时，必须返回 `null`（或专用非终态 `UNREACHABLE` 信号），绝不能返回 `Status.FAILED` 终态，确保全部不可达场景统一走 `consecutiveMisses` 计数路径；
  3. 仅当 runtime 明确返回 HTTP 200 JSON 终态（`completed`/`failed`/`timeout`/`cancelled`）或明确 `task not found` 时，才流转为终态。

#### `[B-2]` Server Pod 重启后缺失沙箱自动 Reattach 与 `SessionTokenService` 内存重建路径，跨重启存活与 65m Token 续签在源码上不成立
- **位置**：设计文档 §6.3.3 #2、§6.8.1 #4、§7 #2、§11；源码 `AsyncToolTaskService.java:71-74, 96-110, 158-162`、`SandboxService.java:48, 234-236, 267-278`、`SessionTokenService.java:40, 65-74`、`SandboxHubBinding.java:33-34, 77-86`、`PgOwnershipStore.java:14, 49-61`。
- **问题描述**：
  1. 设计文档 §7 #2 声称「新 Server Pod 接管 `app.async_tool_tasks`（`ownedElsewhere` 释放后）→ 通过 `PgSandboxBindingStore` reattach 到原沙箱继续轮询」。但核对 `AsyncToolTaskService.java:71-74`：`sandboxTaskPoller` 仅调用 `sandboxService.getSandbox(sessionId)`（查 Pod 本地内存 Map `sessionSandboxes`，`SandboxService.java:48`）。Server Pod 重启后（30s `PgOwnershipStore.LIVENESS_SECONDS` 过期），新 Pod 的 `sessionSandboxes` 里没有该会话，**`getSandbox()` 持续返回 `null`**，60s 后必然误杀为 `SANDBOX_TASK_LOST`——现有代码根本没有轮询侧的自动 reattach 路径，设计 §6.3.3 也未定义该路径的并发抢占控制（多副本同时看到 `ownedElsewhere == false` 会并发 poll 同一作业）。
  2. 即使补上 reattach，查看 `SessionTokenService.java:40, 65-74`：`minted` 是 **Pod 本地内存 Map**！新 Pod 上 `minted.get(sessionId)` 为 `null`，`renewIfNeeded()` 直接静默返回 `null`；同时 `SandboxHubBinding.userIds`（`:33`）也是本地内存 Map，且 `rebindIfRuntimeLost()`（`SandboxHubBinder.java:65`）只在 `hubBound() == Boolean.FALSE` 时重绑（此时 runtime 仍 `bound=true`，持有将在 65m 过期的旧 Token）。结果：**Server Pod 重启后，哪怕沙箱活下来了，Token 续签也会永久静默失效，2h 作业必在 65m（或 30m）全线 401！**
- **影响**：2 小时窗口内任何一次 Server 滚动发布或节点漂移，都将导致作业 60s 内假 `LOST`，或在 65m 处全线 401 失败。
- **建议修法**：
  1. 在 `AsyncToolTaskService.pollOpenTasks()` 对 `ownedElsewhere == false` 且本地无 Sandbox 实例的开放沙箱任务，先执行 `ownershipRegistry.claim(sessionId)`（互斥接管，防止多副本并发重复轮询），再从 `PgSandboxBindingStore` + `SessionRegistry`（读取 `userId`/`agentId`）调用新增的 `sandboxService.reattachExistingOnly(sessionId, ...)`（只 attach 存量 Claim/CR，**严禁新建空白沙箱**）；
  2. 为 `SandboxHubBinding` / `SessionTokenService` 增加 `ensureFreshBinding(sandbox, sessionId, userId, agentName, ttlSeconds)`：若本地 `minted` 无记录，通过 runtime `/health` 新增的 `token_expires_at` 判断是否过半衰期（或接管后主动重签一次 `/bind` 并回填 `minted` 与 `userIds`），彻底打通跨重启的 2h Token 续签。

#### `[B-3]` D2「`BUDGET_EXHAUSTED` 先汇报再等用户确认续跑」缺少服务端硬护栏、路由、过期与重复确认幂等契约
- **位置**：设计文档 §6.3.3 #4、§6.6.1、§6.8 Walkthrough 场景 B、§6.9.1、§10.2 D2；源码 `InProcessAgentSession.java:568-577`、`InProcessCommandHandler.java:189-218`。
- **问题描述**：
  1. **缺少服务端执行护栏**：文档仅通过 `<task-notification>` 中的 `require_user_confirmation=true` 和 `next_action_hint` 文本约束模型“不要自动续跑”。但在通知唤醒的 `Turn N+k` 中，模型依然可以自由调用 `run_bash_command`；轻量模型（如事故中的 `deepseek-flash`）在看到 `checkpoint_path` 后极易忽视 XML 提示直接重拉脚本，使 D2 沦为一纸空文。
  2. **等待确认期间的 Warm-Pool 断点静默失效（过期语义缺失）**：作业进入 `BUDGET_EXHAUSTED` 后即成为终态，`hasOpenSandboxTask` 立即变 `false`。若用户 65 分钟后才看到汇报并回复“确认继续”，此时 `IdleSessionCleanupJob`（60m）已关闭会话并释放 Warm-Pool 沙箱，本地 `/workspace/.core-ai/jobs/<jobId>/checkpoint.json` 可能已销毁（且快照是否包含 `.core-ai/jobs/` 未定义）；`ASYNC_TASK_RETENTION_MS`（2h）后 runtime 侧元数据也会被清理。设计完全未定义「确认过期时间（TTL）」与「过期确认的错误码与处理路径」。
  3. **多作业路由与重复确认幂等缺失**：用户确认走的是普通自然语言消息（`handleSendMessage`），而非 `handleApproveTool` 结构化审批。若同一会话先后有两个 `BUDGET_EXHAUSTED` 作业，用户说“继续”，或因前端/通道重试发了两条“确认继续”，MVP 阶段（无 `commandHash` 去重、无 `resumedByJobId` 消费锁）会导致续跑错目标或并发拉起两份重复回填作业。
- **影响**：D2 违约自动烧费；延迟确认时断点消失造成不可恢复；重复确认导致数据双写污染。
- **建议修法**：
  1. **服务端硬护栏**：在 `AsyncTaskData` 增加 `resumeConfirmationState`（`PENDING` / `CONFIRMED` / `CONSUMED` / `EXPIRED`）、`confirmationExpiresAtMs`、`resumedByJobId`。在 `JOB_BUDGET_EXHAUSTED` 唤醒的同一个 Turn 内（`autoResume.enabled=false` 时），服务端在 `ToolExecutor` / `SandboxClient` 层对新提交的后台作业施加拦截（直到会话收到至少一条新的真实 `USER` 消息），若模型尝试在通知 Turn 内直接续跑，直接返回 `RESUME_CONFIRMATION_REQUIRED` 错误；
  2. **断点归档与过期语义**：Warm-Pool 沙箱作业进入 `BUDGET_EXHAUSTED` 且 `checkpoint_exists=true` 时，立即触发一次 `captureBeforeRelease`/checkpoint 归档（明确把 `/workspace/.core-ai/jobs/*/checkpoint.json` 纳入快照范围），并在汇报中告知用户确认有效窗口；确认时若断点/沙箱已过期，明确返回 `RESUME_CHECKPOINT_EXPIRED`；
  3. **确认幂等与路由**：续跑提交时通过 `AsyncTaskData` 原子标记 `resumedByJobId`（CAS），防止同一断点被二次续跑；当会话存在 >1 个 `PENDING` 待确认作业时，要求明确指定目标 `job_id`。

#### `[B-4]` D3 `hub_calls` 聚合方案存在四大实现漏洞：伪造 `X-Core-AI-Job-Id` 绕过审计、Pod 重启覆写清零、破坏挂起 Hub 子调用、以及破坏 Admin 查询可读性
- **位置**：设计文档 §6.3.1、§6.3.3 #3、§6.7.3 #3、§11；源码 `SandboxHubWebServiceImpl.java:90-97, 120-127`、`SandboxHubCommands.java:27-33`、`SandboxHubCallCommandPayload.java:12-24`、`SandboxHubService.java:158-197, 233-256, 367-370`、`PgHubCallStore.java:15-87`、`HubCallQueryService.java:24-98`、`HubCallView.java:15-87`。
- **问题描述**：
  1. **防伪造边界缺失**：`X-Core-AI-Job-Id` 由沙箱内进程自行通过 HTTP Header 发给 `127.0.0.1:8081/hub`。文档仅写“服务端验证格式”，未校验该 `jobId` 是否真实属于当前 `sessionId` 且处于 `RUNNING` 状态。任意沙箱内脚本都可伪造 `X-Core-AI-Job-Id: st-<other-uuid>`，既可绕过逐条审计，甚至可能污染其他作业的聚合桶与 Job Trace！
  2. **重启覆写清零与 60s 丢数**：聚合桶存单 Pod 内存、每 60s 以固定 ID `rollup:<jobId>:<toolName>` 执行 Upsert。若会话在 2h 内发生 Server Pod 重启/迁移，新 Pod 内存计数器从 0 开始，若 Upsert 采用全量覆盖写，会**直接把重启前数万次调用的审计统计与 Token 账目覆写归零**！
  3. **挂起 Hub 子调用（`STATUS_PENDING`）回归**：看 `SandboxHubService.java:175-189, 204-212`——当脚本通过 Hub 调用一个慢工具（如视频生成/子代理）超时转 `pending` 时，返回的是 `callId`（此前由 `auditService.begin()` 生成），脚本随后轮询 `/tasks/:callId`。若带 `jobId` 跳过 `begin()` 时未解耦 `callId` 生成与 `inFlight` 追踪，慢 Hub 工具将彻底不可用。
  4. **Admin 读路径与故障排查断层**：`HubCallView.java:15-87` 与 `HubCallQueryService.java:70-98` **没有** `aggregated`/`callCount`/`errorCount`/`jobTraceId`/`errorSamples` 字段；若只往 `app.hub_calls.data` JSONB 塞字段不改 `HubCallView`，观测页面根本看不到聚合次数与 Trace 跳转链接；此外，运行中每 60s 刷盘时若把 `success` 设为 `true`/`false`，`HubCallQueryService.list` 的 `state=completed/failed` 筛选会把**运行中的作业**错误归类为已完成；最后，仅保留“前 5 条失败样本”会在前 5 次偶发抖动占满槽位后，**彻底掩盖后半程（如第 20,000 条起）的系统性故障**！
- **影响**：审计数据被伪造或重启覆写归零；慢 Hub 子调用不可用；Admin 审计页不可读；大规模后半程失败无法定位根因。
- **建议修法**：
  1. 服务端必须校验 `X-Core-AI-Job-Id` 归属当前 `sessionId` 且为真实活跃作业（内存缓存 + `AsyncToolTaskService` 校验），校验失败则丢弃该头并降级逐条审计；同步扩展 `SandboxHubCallCommandPayload` 与 `SandboxHubSession` 透传已校验的 `jobId`；
  2. `PgHubCallStore` 新增**增量累加 Upsert**（每次 flush 只提交本窗口 delta 并清零本地 delta，SQL 层执行 `call_count = COALESCE(...,0) + EXCLUDED.delta`），从根源杜绝跨 Pod 重启覆写清零；
  3. 聚合行在作业运行期间保持 `success = NULL`（与 `HubCallView.java:9` 约定一致），仅在作业终态最终 flush 时落定 `success = (errorCount == 0)`；同步在 `HubCallView` 暴露 `aggregated`、`callCount`、`errorCount`、`jobTraceId`、`errorSamples`；
  4. 错误样本改按**归一化错误签名去重 + 保留每类签名首/末样本（共最多 10 条）**，同时保持每次调用独立的 `callId` 供 `tasks` Map 追踪 `STATUS_PENDING` 子调用。

---

### 3.2 Major（高影响隐患，建议在 MVP 实现前或同步解决）

#### `[M-1]` 全局将 `TaskAwaitCoordinator.DEFAULT_MAX_MANAGED_WAIT_MS` 降至 5m（D4）会无差别波及非沙箱托管任务（渲染/组装/视频生成）
- **位置**：设计文档 §6.2.2、§6.2.3、§6.3.2 #3、§10.2 D4；源码 `TaskAwaitCoordinator.java:29, 178-197`、`AsyncToolTaskService.java:20-23`、`AsyncTaskOutputTool.java:165-167`。
- **问题描述**：
  - `TaskAwaitCoordinator.java:195-197` 对**所有 `SOURCE_MANAGED` 任务**统一施加 `DEFAULT_MAX_MANAGED_WAIT_MS = 600_000L`（10m）。而根据 `AsyncToolTaskService.java:20-23`，`SOURCE_MANAGED` 不仅包含沙箱命令，还涵盖 `clip renders / assembly / enhancement / post-process / video generation` 等服务端托管长任务。
  - 设计未评估这些既有非沙箱业务是否依赖 6–10 分钟的同步 `wait` 窗口，直接修改全局常量存在静默回归风险；此外，`AsyncTaskOutputTool.java:165-167` 的参数说明仍写着 `"Omit to wait until the task is terminal"`，与 5m 硬截断直接矛盾。
- **影响**：非沙箱视频/渲染类 Agent 在 5m 处意外收到 `WAIT_TIMEOUT` 导致流程异常或被迫多出额外 LLM 轮次。
- **建议修法**：
  - 按任务类型区分默认等待上限：`sandboxTask=true` 默认 `300_000ms`（5m，严格落实 D4），非沙箱托管任务默认保留 `600_000ms`（可通过配置项 `sys.tasks.wait.maxManagedMs` / `sys.tasks.wait.maxSandboxMs` 分别调整）；
  - 同步更新 `AsyncTaskOutputTool` 的 `timeout_ms` 参数描述，明确声明 5m 单次切片上限。

#### `[M-2]` `hasOpenSandboxTask()` 存在全表 N+1 SQL 扫描，高频接入保活/心跳/软提示且延长保留期至 72h 将引发 DB 风暴
- **位置**：设计文档 §6.4.1（终态保留期 24h → 72h）、§6.8.1 #3/#6、§6.2.3；源码 `ToolCallAsyncTaskManager.java:130-141`、`PgAsyncTaskPersistence.java:46-50`、`AsyncToolTaskService.java:121-125`、`AgentSessionManager.java:290-293`。
- **问题描述**：
  - `ToolCallAsyncTaskManager.listTasks()`（`:130-141`）先查全部 `async_task:%` 的 ID 列表，再逐条调用 `persistenceProvider.load(key)`（**N+1 次 SQL**）。
  - `AsyncToolTaskService.hasOpenSandboxTask(sessionId)`（`:121-125`）每次被调都会完整跑一遍 `listTasks()`！
  - 修订设计同时将 `hasOpenSandboxTask` 接入了 `onSessionHeartbeat`（每几秒触发）、`SandboxService.sessionBusy`、`cleanupIdleSessions` 与 `sleep` 软提示检测，又提议将终态保留期拉长 3 倍（24h → 72h）。一旦表中积压数千条终态记录，每次心跳与工具调用都将放大成数千次 SQL 查询。
- **影响**：PostgreSQL 连接池打满、CPU 飙升、会话心跳与工具执行出现秒级抖动。
- **建议修法**：
  - 在 `AsyncToolTaskService` 维护内存活跃索引（`Map<String, Set<String>> openSandboxTasksBySession`），由 `storeTask` / 终态转换写穿透更新，并由每 10s 的 `pollOpenTasks()` 全量对账刷新；`hasOpenSandboxTask(sessionId)` 走 O(1) 内存读；
  - 在 `PgAsyncTaskPersistence` 增加单条批量查询 `SELECT id, data FROM app.async_tool_tasks WHERE id LIKE ?`（或按 JSONB 状态过滤 open 任务）消除 N+1。

#### `[M-3]` 两处底层实现陷阱：Go 进程内手写 PID 1 `Wait4(-1)` 会与 `exec.Cmd.Wait` 竞态；`run_python_script` 超时单位未拍板存在 83 天失控风险
- **位置**：设计文档 §6.2.1、§6.3.1；源码 `core-ai-sandbox-runtime/main.go:853-890`、`PythonScriptTool.java:272-276`。
- **问题描述**：
  1. §6.3.1 提议在 Go `main()` 中检测到 `os.Getpid() == 1` 时起 `SIGCHLD` + `syscall.Wait4(-1, ..., WNOHANG)` 回收僵尸进程。在 Go 运行时中，全局 `Wait4(-1)` 会**抢先收割 `exec.Cmd` 正在等待的直接子进程**，导致 `exec.Cmd.Wait()` 抛出 `waitid: no child processes (ECHILD)`，破坏同步/异步命令的退出码与状态判定！
  2. §6.2.1 对 `run_python_script` 的超时单位未做最终锁定（“推荐新增 `timeout_ms` 或保持 `timeout` 秒”）。当前 `main.go:884-889` 把 `parsed.Timeout` 当作**秒**且完全无上限校验，若模型沿用 `run_bash_command` 习惯传入 `7200000`（原意 2h 毫秒），会被 runtime 解释为 **7,200,000 秒（83.3 天）**！
- **影响**：命令退出码随机错乱；Python 长脚本因单位歧义逃逸 2h 硬上限。
- **建议修法**：
  1. 僵尸进程回收**禁止在 Go 代码内手写 `Wait4(-1)`**，改为在 Dockerfile `ENTRYPOINT` 引入 `tini --`（或 `dumb-init`）作为容器 PID 1，让 `core-ai-sandbox-runtime` 以非 PID 1 运行，零竞态解决 `<defunct>`；
  2. 明确锁定 `run_python_script` 统一新增 `timeout_ms`（毫秒），runtime 对旧字段 `timeout`（秒）做兼容解析并强制施加与 bash 相同的 `asyncMaxBashTimeout`（2h）上限。

#### `[M-4]` `LazySandbox.pollTask()` 调用 `ensureReady()` 会在沙箱宕机时白白新建空白沙箱；`WorkspaceSandbox` 与 `SandboxManager.renew` 路径脱节
- **位置**：设计文档 §6.3.3 #2、§6.8.1 #5/#9；源码 `LazySandbox.java:94-97, 258-305`、`SandboxService.java:267-278`、`WorkspaceSandbox.java:113-116, 269-282`。
- **问题描述**：
  1. `LazySandbox.pollTask()`（`:94-97`）无条件调用 `ensureReady()`。当运行 2h 作业的沙箱 Pod 意外 OOM/宕机后，`doEnsureReady()`（`:280-295`）检测到 `TERMINATED/ERROR` 会**立即从 Warm-Pool 新申请一个 2Gi 空白沙箱**，再向这个全新空白沙箱调用 `pollTask(taskId)` 得到 `task not found`！每次沙箱异常挂掉都会凭空浪费一个 Warm-Pool Pod 与一次完整冷启动+快照恢复开销。
  2. `SandboxService.renewSandbox()`（`:267-278`）调用 `sandboxManager.renew(id)`，但 `WorkspaceSandbox` 的 delegate 并不注册在 `SandboxManager.activeSandboxes` 中（`SessionSandboxBuilder.java:31-35`），故对 Workspace 是空操作；同时设计未说明 Workspace 在 Server 重启接管后 `WorkspaceLeaseHeartbeat` 未启动时与 `WorkspaceSweeper` 的交互细节。
- **影响**：沙箱故障时触发无效重建与配额/Warm-Pool 浪费；Workspace 保活代码路径语义模糊。
- **建议修法**：
  1. `LazySandbox.pollTask()` 改为**只探测现有 `delegate` 是否存活**（严禁触发 `acquire()` 创建新沙箱），若 `delegate` 已死或 provider 确认 `TERMINATED` 则直接返回 `SANDBOX_TASK_LOST`；
  2. `SandboxService.renewForActiveJob(sessionId)` 显式区分 `LazySandbox` 与 `WorkspaceSandbox` 两条路径（Workspace 侧只做 Hub Token 续签与 runtime 存活检查，不走 `sandboxManager.renew`）。

#### `[M-5]` 混合版本兼容、零迁移前提与配置回滚存在未验证前提与盲区
- **位置**：设计文档 §8.1–8.3；源码 `SandboxRuntimeProtocol.java:30-53`、`20-core-ai-server-sandbox-pool.yml:1-53`。
- **问题描述**：
  1. §8.1 称“旧 Server 调新 Runtime 时新增 JSON 字段被 `core-ng` 忽略（需确认 DTO 容忍未知字段）”，把一个决定灰度发布成败的关键前提留作「需确认」而非在设计阶段敲定防御方案；
  2. §8.3 称调低 `ASYNC_JOB_MAX_TIMEOUT_MS=600000` 可实现“分钟级配置回滚”，但 `SandboxTemplate` 环境变量变更只影响新创建的 Pod，不会终止已在运行中的 2h Claim Pod，也不明确 `agent-sandbox` 控制器更新 Template 后 Warm-Pool 预热 Pod 的刷新周期；
  3. 结合 M-2 与 B-4，若后续为了消除 `app.async_tool_tasks` 全表扫描或支持 `hub_calls` 按 `jobId` 索引查询，可能需要新增索引 DDL，设计中“完全零迁移”的承诺应加上精确边界（MVP 零表结构变更，但建议允许低风险 `CREATE INDEX CONCURRENTLY`）。
- **影响**：滚动发布期间旧 Server 可能解析新 Runtime 响应失败；故障回滚时运维预期与实际生效范围不符。
- **建议修法**：
  1. Runtime 协议加版本协商：仅当 `/execute` 或 `/tasks/{id}` 请求携带 `client_job_id` 或 `X-Job-Protocol: 2` 时，才返回扩展 JSON 字段；旧 Server 未带该标识时，Runtime 严格返回原 4 字段（`status/result/task_id/duration_ms`），100% 保证滚动发布零风险；
  2. 在 §8.3 明确回滚分层：Server 侧 `sys.sandbox.longJob.enabled=false` 秒级生效（拦截所有新 >10m 提交），Runtime env 回滚仅影响新建 Pod，存量运行中 2h 作业需通过 `cancel` 或自然结束排空。

---

### 3.3 Minor（文档一致性、边缘细节与运维卫生）

#### `[m-1]` Warm-Pool `SandboxTemplate` 未挂载 `/workspace` 卷，日志落盘实际写入容器 overlayfs 可写层而非 `/tmp`
- **位置**：设计文档 §6.4.2、§6.5.2；环境配置 `D:\fbr-env-project\azure\uat\kube\resource\app\ai\20-core-ai-server-sandbox-pool.yml:32-43`。
- **问题描述**：UAT `20-core-ai-server-sandbox-pool.yml` 仅挂载了 `/tmp`（`10Gi emptyDir`）与 `/skill`（`50Mi emptyDir`），**未挂载 `/workspace`**。文档 §6.5.2 称 `JOB_MAX_LOG_BYTES=50 MiB` 是为了“防止刷爆 10Gi `/tmp` 或 Workspace PVC”，与 Warm-Pool 实际挂载不符——`/workspace/.core-ai/jobs/*/output.log` 写的是容器可写层（受节点 ephemeral-storage 约束）。
- **影响**：多并发长作业写满容器可写层可能触发 K8s 节点级 Pod 驱逐。
- **建议修法**：为 Warm-Pool `SandboxTemplate` 显式增加 `/workspace` `emptyDir`（如 `2Gi`）或将 Warm-Pool 作业目录指向受配额管控的挂载卷，并修正 §6.5.2 描述。

#### `[m-2]` D4 `sleep` 软提示的挂载点未明确，容易错写在 `ShellCommandTool` 导致沙箱模式下完全不生效
- **位置**：设计文档 §6.2.3；源码 `ToolExecutor.java:180-186`、`ShellCommandTool.java:334-382`。
- **问题描述**：沙箱启用时，`ToolExecutor.java:180-186` 直接将 `run_bash_command` 拦截转发给 `sandbox.execute()`，**绕过 `ShellCommandTool.doExecute()`**。文档 §6.2.3 未指明软提示与指标埋点的代码挂载层，实现者极易改在 `ShellCommandTool` 里导致生产沙箱下静默失效。
- **影响**：软提示与 `sandbox.job.sleep_poll_detected` 指标在真实沙箱环境零触发。
- **建议修法**：明确要求 `sleep` 软提示检测与 `SYNC_COMMAND_TIMEOUT` 文案增强挂载在 `ToolExecutor`（沙箱与本地共享的工具调用后处理层），且严格限定仅对 `run_in_background != true` 的同步调用生效。

#### `[m-3]` 文档内部 3 处细节笔误与枚举大小写未统一
- **位置**：设计文档 §6.1.2 / §6.3.1（L375） / §6.3.4（L415） / §12。
- **问题描述**：
  1. §6.3.1 的 `GET /tasks/{id}` 中 `job_state` 写小写（`budget_exhausted`），§6.1.2 / §6.4.1 写大写（`BUDGET_EXHAUSTED`），未明文约定「Wire JSON 小写、Java 领域枚举大写」的转换规则；
  2. §6.3.4 称“提供两个轻量辅助函数”，实际列出 3 组函数；
  3. §12 源码清单未补齐 §6.8.1 新增核对的 `AgentSandboxProvider.java`、`AgentSandboxCleanupService.java`、`KubernetesSandboxProvider.java`、`SandboxConfig.java`、`SessionTokenService.java`、`PgHubCallStore.java` 及 `SandboxConstants.MAX_TIMEOUT_SECONDS`（`:49`）。
- **影响**：Go/Java 对接时可能因枚举大小写产生映射 Bug；文档追溯性略打折扣。
- **建议修法**：在 §6.3 显式声明 Wire 大小写契约，修正笔误并补全 §12 清单。

---

## 4. 高风险断言源码复核结论（逐条核验）

以下 6 项高风险断言均已逐行核对当前代码库源码，不照抄设计文档：

| # | 高风险断言 | 源码核对位置 | 独立复核结论（以源码为准） |
|---|---|---|---|
| **1** | `asyncMaxBashTimeout` 默认值与可配置方式 | `core-ai-sandbox-runtime/main.go:264-272, 761-789, 884-889` | **基本证实，且存在两个额外细节**：① 默认 `maxBashTimeoutMs = 600_000`（10m），启动时 `asyncMaxBashTimeout` 先继承 `maxBashTimeout`，仅当环境变量 `ASYNC_MAX_TIMEOUT_MS` 合法且 **大于** `asyncMaxBashTimeout` 时才覆盖提升（`:267-272`）；② 若 `run_in_background=true` 且 `requestedMs <= 0`，`bashTimeoutFor` 直接返回 `defaultBashTimeoutMs = 120_000ms`（2m，`:781-783`）；③ `executePythonCtx`（`:884-889`）单位为**秒**、默认 60s，**完全不走 `asyncMaxBashTimeout` 上限校验**。 |
| **2** | `ToolCallAsyncTaskManager` 的 polling lost 判定逻辑 | `core-ai/src/main/java/ai/core/tool/ToolCallAsyncTaskManager.java:57, 214-244`；`SandboxClient.java:167-179` | **证实存在 K1 Bug，并额外发现上游更致命的 B-1**：① `sandboxLostPolls = 3`（`:57`）注释语义是“连续不可达次数”，但 `data.pollCount++` 在 `finishSandboxObservation()` 每次**成功**轮询也会递增（`:235`）且永不归零，导致运行满 30s 后任意一次 `poller.poll() == null` 即触发 `loseSandboxTask`；② **设计未发现的上游缺陷（B-1）**：`SandboxClient.pollTask()` 在网络异常时返回的是终态 `ToolCallResult.hardFailed(...)`（`Status.FAILED`）而非 `null`，导致第一次网络抖动甚至走不到 `pollCount` 分支就已被直接终结！ |
| **3** | `TaskAwaitCoordinator` 的等待上限常量 | `core-ai/src/main/java/ai/core/tool/wait/TaskAwaitCoordinator.java:29, 178-208` | **证实，并发现波及面隐患（M-1）**：`:29` 定义 `public static final long DEFAULT_MAX_MANAGED_WAIT_MS = 600_000L`（10m），在 `effectiveTimeout()`（`:195-197`）中对所有 `SOURCE_MANAGED` 任务生效（`timeout <= 0` 或超限时裁剪为 10m，并受 `RunBudget` 剩余时间二次约束）。但 `SOURCE_MANAGED` 同时涵盖非沙箱托管任务（render/assembly/video），全局降至 5m 存在回归风险。 |
| **4** | `RuntimeGovernanceModule.sessionBusy` 是否真的漏判后台作业 | `core-ai-server/src/main/java/ai/core/server/RuntimeGovernanceModule.java:50-58`；`SandboxEvictionPolicy.java:31-38` | **100% 证实**：`:51-52` `bean(SandboxService.class).sessionBusy` 仅判断 `turnStates.liveness(sessionId) != TurnLiveness.NOT_RUNNING`，**确实遗漏了 `asyncTasks.hasOpenSandboxTask(sessionId)`**；而紧邻的 `:55-58` `WorkspaceService.sessionBusy` 已组合了 `|| asyncTasks.hasOpenSandboxTask(sessionId)`。此外，补接前必须先解决 `hasOpenSandboxTask` 的 N+1 SQL 扫描问题（M-2）。 |
| **5** | `SandboxConstants` 中沙箱 TTL 的上下限 | `core-ai/src/main/java/ai/core/sandbox/SandboxConstants.java:47, 49`；`SandboxConfig.java:70-73`；`SandboxService.java:41`；`SandboxCleanupJob.java:40`；`KubernetesSandboxProvider.java:44-67`；`AgentSandboxProvider.java:26-41` | **核实清楚**：① `SandboxConstants` 定义 `DEFAULT_TIMEOUT_SECONDS = 1800`（30m）、`MAX_TIMEOUT_SECONDS = 86_400`（24h），`SandboxConfig.validate()` 允许区间 `[300s, 86400s]`——**常量上限本身不阻断 2h**；② `SandboxService.createDefaultConfig()` 设 `timeoutSeconds = 3900`（65m），`AgentSandboxProvider` 加 `600s` 宽限（初始 75m）且支持 `patchShutdownTime` 热续期，兼容 2h；③ **真正冲突的硬上限在 `KubernetesSandboxProvider`**（非 Warm-Pool 直建 Pod 模式）：`SandboxCleanupJob.java:40` 固定传入 `1800s`（30m），按 `creationTimestamp + 1800s` 无条件删 Pod 且无 `renew()`，修订文档 §6.8.1 #7 已正确指出并给出结论。 |
| **6** | UAT pool 配置（`20-core-ai-server-sandbox-pool.yml`） | `D:\fbr-env-project\azure\uat\kube\resource\app\ai\20-core-ai-server-sandbox-pool.yml:1-53` | **100% 证实并补充挂载缺口**：① `SandboxTemplate/core-ai-sandbox`（`uat-ai`，`nodeSelector: envpool=aiapp`，`limits: 2Gi / 500m`）与 `SandboxWarmPool`（`replicas: 3`）的 `env`（`:20-25`）确实仅配置了 `HOME=/tmp` 与 `MAX_ASYNC_TASKS="5"`，未配 `ASYNC_MAX_TIMEOUT_MS` / `ASYNC_JOB_MAX_TIMEOUT_MS` / `ASYNC_TASK_RETENTION_MS`；② 额外发现 `:32-43` 仅挂了 `/tmp`（10Gi）与 `/skill`（50Mi），**未挂 `/workspace`**（见 m-1）。 |

---

## 5. 待用户二次确认项（由 D1–D5 新引入的 3 项架构取舍）

评审发现用户已拍板的 D2 / D3 / D4 在对接真实源码时引入了 3 项具体边界取舍，建议在补齐 Blocker 设计并开工前二次拍板：

1. **【C1 — 对应 D2】`BUDGET_EXHAUSTED` 等待用户确认期间，Warm-Pool 沙箱与断点的保留策略**：
   - 背景：作业达到 2h 预算耗尽进入终态后，若用户超过 60 分钟才回复「确认续跑」，`IdleSessionCleanupJob`（60m）会释放 Warm-Pool 沙箱导致本地 `checkpoint.json` 丢失。
   - **选项**：
     - **A（推荐）**：作业进入 `BUDGET_EXHAUSTED` 时立即把 `checkpoint.json` 纳入快照归档（支持 24h 内在新沙箱恢复断点），60m 后正常回收空闲 Pod，不额外占 Warm-Pool 槽位；
     - **B**：为待确认的 `BUDGET_EXHAUSTED` 作业额外延长 Warm-Pool Pod 保活时间（如 2h），超时未确认再回收（会增加集群占槽成本）。
2. **【C2 — 对应 D4】`wait` 上限降至 5 分钟的作用范围**：
   - 背景：`TaskAwaitCoordinator.DEFAULT_MAX_MANAGED_WAIT_MS`（10m）当前同时控制沙箱异步任务与非沙箱托管任务（clip render / drama assembly / video generation）。
   - **选项**：
     - **A（推荐）**：仅将沙箱异步作业（`sandboxTask=true`）的 `wait` 上限降至 **5m**，非沙箱渲染/视频生成任务暂维持 10m，避免既有业务静默回归；
     - **B**：所有托管任务统一降至 5m。
3. **【C3 — 对应 D3】`hub_calls` 按 `(jobId, toolName)` 聚合是否豁免高成本/高敏能力（`llm_call` / `agent`）**：
   - 背景：D3 解决了 3.7 万次数据集读写打爆 `hub_calls` 的问题；但若 2h 长脚本内循环调用了 `llm_call` 或子 `agent`，聚合后虽保留总 Token 账目，会丢失单次调用明细与时间线。
   - **选项**：
     - **A（推荐）**：默认对普通工具（`dataset` / `mcp` / `api`）按 `(jobId, toolName)` 聚合，对 `llm_call` / `agent` 等高成本能力保留逐条审计（并支持按工具名配置白名单）；
     - **B**：后台作业下全部 `sandbox_tool` 统一按 `(jobId, toolName)` 聚合，不设例外。
