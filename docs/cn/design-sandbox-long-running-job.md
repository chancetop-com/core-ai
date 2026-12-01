# 沙箱长任务（Long-running Sandbox Job）— 第一性原理技术设计

| 项目 | 内容 |
|---|---|
| 状态 | **决策已锁定（D1–D5 已由用户拍板）；进入架构评审阶段；未实施** |
| 文档版本 | v1.1 |
| 创建日期 | 2026-12-01 |
| 修订日期 | 2026-12-01（锁定用户 5 项决策 D1–D5，对齐 2h 上限与全链路硬约束） |
| 关联事故 | UAT Trace `119c3be5430e35884c7330e8c93bfe3f`（Agent `gbp-dataset-ingest`，Session `bc291a52-59b7-47a9-b3f2-9c7f46021308`） |
| 基线设计 | [design-server-background-tasks.md](design-server-background-tasks.md)（v0.1.1，服务端后台任务与沙箱异步轮询） |
| 目标读者 | 架构师、后端 / Runtime / Frontend 工程师、SRE、产品 |
| 本次交付 | 技术设计文档（已锁定决策）与独立架构评审报告；不改动源码、配置、环境仓库，不执行构建或测试 |

---

## 目录

1. [需求与问题陈述](#_1-需求与问题陈述)
2. [证据与现状核对](#_2-证据与现状核对)
3. [第一性原理拆解](#_3-第一性原理拆解)
4. [目标、非目标与需求追踪](#_4-目标、非目标与需求追踪)
5. [方案选型与对比](#_5-方案选型与对比)
6. [推荐方案详细设计](#_6-推荐方案详细设计)
7. [失败矩阵](#_7-失败矩阵)
8. [兼容、迁移、回滚与灰度](#_8-兼容、迁移、回滚与灰度)
9. [测试计划与分阶段验收](#_9-测试计划与分阶段验收)
10. [决策台账与已拍板决策](#_10-决策台账与已拍板决策)
11. [风险登记](#_11-风险登记)
12. [附录：源码核对清单](#_12-附录-源码核对清单)

---

## 1. 需求与问题陈述

### 1.1 用户需求原文

> 119c3be5430e35884c7330e8c93bfe3f 看看uat这个trace 它因为执行的脚本很久导致sandbox timeout，你让agy从第一性原理出一个设计方案来解决这个问题

### 1.2 问题本质

在 UAT 事故中，Agent `gbp-dataset-ingest` 需要回填 37,263 条数据集记录，经基准测试估算需时 20–25 分钟，于是编写了带月度断点文件（`fill_month_date_state.json`）的 Python 脚本，并通过 `run_bash_command(run_in_background=true, timeout=600000)` 提交到沙箱后台执行。然而整个流程连续触发了**四类结构性失配**：

1. **预算失配**：平台把「后台长作业」强行塞进「10 分钟同步工具调用上限」里，脚本在第 10 分钟整被 `SIGKILL` 强杀（仅完成 7,703/37,263 条），且没有任何优雅检查点窗口与平台级续跑契约。
2. **等待反模式**：Agent 不知道/不信任平台等待与通知语义，用 `sleep 45 / 60 / 300 / 110; tail` 做同步自旋轮询——既触发 120s 同步命令超时（产生唯一 `ERROR` span），又持续把 ~75k 上下文反复送进 LLM（采集时已达 1.11M–1.35M input tokens）。
3. **生命周期错配**：若把作业时间拉长到 30 分钟 ~ 2 小时，现有平台还有多道**隐式定时器**会中途击杀作业（60 分钟空闲会话清理、60 分钟 Turn 看门狗、65 分钟 Hub Token 过期、非 Workspace 沙箱配额驱逐、10 分钟 `wait` 硬上限、以及轮询计数 Bug 导致的误判丢失）。
4. **可观测性失控**：后台脚本通过 `core_ai_session` SDK 发起的 4,904 次 `update_dataset_record` 调用被全部挂进当前对话的同一个 Trace，直接打满 5,000-span 上限，导致 Trace 截断失明。

因此，本问题**不是**「把 `timeout` 调大」就能解决的配置问题，而是平台缺少**「沙箱长作业（Long-running Sandbox Job）」**这一独立抽象与全链路契约的架构问题。

---

## 2. 证据与现状核对

本节严格区分**已核实的事实（Fact）**、**基于事实的推断（Inference）**，以及**现场证据 / 既有设计文档与当前源码 HEAD 之间的差异**。

### 2.1 事故现场事实 vs 推断

#### 事实（Fact，来自 UAT trace/span 快照、Pod 现场与源码复核）

1. **Trace 与吞吐规模**：Trace `119c3be5430e35884c7330e8c93bfe3f` 启动于 `2026-12-01T03:14:40.57Z`（模型 `deepseek-flash`，Session `bc291a52-59b7-47a9-b3f2-9c7f46021308`）。`uat-trace.json`（`updatedAt: 03:21:26Z`）记录 `inputTokens=1,114,779`、`cachedTokens=1,107,968`、`outputTokens=5,007`；后续采集窗口（`03:26:54Z`）仍在 `RUNNING`，`inputTokens` 升至 `1,353,999`。
2. **后台脚本提交与 10 分钟强杀**：`03:15:15Z` Agent 调用 `run_bash_command(run_in_background=true, timeout=600000)` 启动 `python3 fill_month_date.py > /workspace/run1.out 2>&1`，获得服务端命名空间化任务 ID `st-a7e6cbf7-a063-41fc-b749-f9214cfbb717`（runtime 内为 `task-1`）。`03:25:16Z`（整 10 分钟）进程被 context deadline 杀死，Pod（`core-ai-sandbox-sb26c`，claim `claim-0891099b`）内 `ps` 残余 `[python3] <defunct>`；`fill_month_date_state.json` 停在 5 个月完成、`updated_total=7703`（总量 37,263）。
3. **表层错误 span**：`03:17:05.8Z` Agent 执行 `sleep 300; tail -8 /workspace/run1.out`（未传 `timeout`），在 `120,003ms` 后失败（`spanId: c30cecabe2456b8f`），返回 `ToolCallResult{status=FAILED, result='Sandbox execution timeout: \n... command timed out', stats={sandboxStatus=timeout}, taskId='null'}`。
4. **Trace 刷爆根因**：`uat-spans.json` 抽样核实，`update_dataset_record` 的 TOOL span（共 4,904 条）其 `parentSpanId` 直接指向前序 LLM span（如 `33c5954ee55c1c2e`、`52f02ef72ec23688`），叠加对话自身 span 后撞上 `TraceServiceHelper.MAX_SPANS_PER_TRACE = 5000`（`TraceServiceHelper.java:20`、`TraceService.java:251`）。
5. **UAT 沙箱池环境配置**：`D:\fbr-env-project\azure\uat\kube\resource\app\ai\20-core-ai-server-sandbox-pool.yml:20-25` 仅配置了 `HOME=/tmp` 与 `MAX_ASYNC_TASKS="5"`，**未配置** `ASYNC_MAX_TIMEOUT_MS`、`MAX_BASH_TIMEOUT_MS` 或 `ASYNC_TASK_RETENTION_MS`。

#### 推断（Inference）

1. **为何模型选择 `sleep + tail` 而非 `async_task_output(action="wait")`**：一方面 `ShellCommandTool` 工具描述未提及 `async_task_output` 的 `wait` 用法，只笼统写“you will be notified when it completes”（`ShellCommandTool.java:62, 74-76`），且 `SandboxClient.pendingResult` 仅返回裸文本 `"Async task submitted: st-..."`（`SandboxClient.java:308`）；另一方面模型在本轮仍希望主动观察进度，因此退回最熟悉的 shell 习惯 `sleep + tail`。
2. **为何出现 `[python3] <defunct>` 僵尸进程**：`core-ai-sandbox-runtime/main.go:799-806` 的 `runBounded` 对进程组发送 `SIGKILL` 后设置了 `WaitDelay = 2s`。若 `core-ai-sandbox-runtime` 在容器内以 PID 1 运行但未实现全局子进程回收（reaper），被 `bash` 派生的孙进程 `python3` 在 `bash` 先死后被孤儿托管到 PID 1，或者在 `WaitDelay` 超时返回后滞留，就会留下 `<defunct>` 条目。

### 2.2 既有实现核对与文档差异标注

> [!IMPORTANT]
> 经源码核对，既有设计文档 `docs/cn/design-server-background-tasks.md`（v0.1.1，2026-11-26）的大部分内容（含原标注为 P2/P3 的 `wait` 与 `cancel`）**已在当前代码库落地**；同时，现场证据 §5 对部分机制的描述与当前源码存在细微偏差。下文逐项标注并以源码为准。

| 维度 | 证据文档 / 旧设计说法 | 当前源码真实实现（`file:line`） | 差异与真实缺口 |
|---|---|---|---|
| **沙箱异步 `cancel`** | 旧设计 §4.6 称“首版不支持 cancel，runtime 无 `/cancel` 端点” | **已实现**：runtime 已有 `POST /tasks/{id}/cancel`（`main.go:523-559, 155-189`）；`SandboxClient.cancelTask`（`SandboxClient.java:181-201`）与 `ToolCallAsyncTaskManager.cancelSandboxTask`（`ToolCallAsyncTaskManager.java:324-343`）已接通 | 缺口在于 `runBounded` 直接发 `SIGKILL`（`main.go:801-803`），**无 `SIGTERM` 优雅退出/checkpoint 窗口** |
| **沙箱异步 `wait`** | 旧设计 §4.6 称“managed task 的 `wait` 返回 `WAIT_UNSUPPORTED`” | **已实现**：`TaskAwaitCoordinator` 已支持 `SOURCE_MANAGED`（`TaskAwaitCoordinator.java:77-79, 178-188`），由 `ManagedTaskCompletionBridge` 启动虚拟线程每 500ms 轮询（`ManagedTaskCompletionBridge.java:52-69`），且 `SessionContextBuilder:95` 已开启 `WaitCapability.ENABLED` | 缺口在于 `TaskAwaitCoordinator.DEFAULT_MAX_MANAGED_WAIT_MS = 600_000L`（10 分钟硬帽，`TaskAwaitCoordinator.java:29, 195-197`），且挂起等待期间持续占着 Turn 槽位并受 `turnTimeoutSeconds=3600` 约束 |
| **异步超时上限** | 仅提到默认 600s、需设 `ASYNC_MAX_TIMEOUT_MS` | `main.go:267-272, 761-789` 对 `run_bash_command` 生效，且 **Workspace 沙箱已配置 `ASYNC_MAX_TIMEOUT_MS=7200000`（2h）和 `ASYNC_TASK_RETENTION_MS=7200000`（2h）**（`WorkspaceSandboxCRBuilder.java:128-130`）；但 Warm-Pool 沙箱（UAT）未配，仍为 10m；同时 `ShellCommandTool` schema 硬编码 `max 600000`（`ShellCommandTool.java:41, 61, 418`），而 `run_python_script` 的 `executePythonCtx` 单位是秒且**完全未校验上限**（`main.go:884-889`） | 协议割裂：Warm-Pool vs Workspace 能力不透明；Java 工具层上限（10m）与 runtime 能力（2h）脱节；bash（ms）与 python（s）不统一 |
| **等待期间沙箱 TTL 续命** | 证据 §5 称“`async_task_output wait` 不经过沙箱，挂起等待期间可能不续 TTL” | **修正**：`LazySandbox.pollTask()` 调用了 `ensureReady()`（`LazySandbox.java:94-97`），会触发 `manager.touch()`（`:265, 275`）按半 TTL 续期 K8s `shutdownTime`；`AsyncToolTaskService` 每 10s 轮询（`AsyncToolTaskModule.java:22, 27`）也会触发 `pollTask()` | **但存在 4 个更隐蔽的真实杀手**（见 §2.3）：① `IdleSessionCleanupJob` 60m 关闭会话并释放沙箱；② `SandboxHubBinding` Session Token 30–65m 过期不续期；③ `SandboxService.sessionBusy` 漏判 `hasOpenSandboxTask` 导致配额驱逐；④ `ToolCallAsyncTaskManager` `pollCount` 逻辑 Bug 导致单次抖动即误杀 `SANDBOX_TASK_LOST` |
| **Hub SDK Trace 归属** | 证据 §5 指出 4904 条 SDK span 挂在当前 LLM span 下 | **完全证实**：`SandboxHubService.execute()`（`SandboxHubService.java:239`）调用 `agent.executeToolOutsideTurn()`（`Agent.java:212-214`），复用 `ToolExecutor` 中的 `() -> this.lastLLMSpanContext`（`Agent.java:219`、`ToolExecutor.java:380-386`），导致后台脚本的每次 SDK 调用都作为 TOOL span 挂在当前/最近一次 LLM span 下 | 后台脚本循环调用 SDK 必然打爆 `MAX_SPANS_PER_TRACE = 5000` 和 `spanIngestQueueCapacity = 10000`（`RuntimeLimits.java:26`） |

### 2.3 源码审计新发现的 6 个隐式长任务杀手

即使运维现在把 UAT 的 `ASYNC_MAX_TIMEOUT_MS` 调成 2 小时，一个 90 分钟的作业在当前代码下依然会死于以下任意一道隐式关卡：

| # | 杀手 | 源码位置 | 触发条件与后果 |
|---|---|---|---|
| **K1** | **`pollCount` 累计计数误判 Bug** | `ToolCallAsyncTaskManager.java:217-220, 235` | `data.pollCount` 在每次**成功**轮询也会 `++`（`:235`），而非只统计连续失败次数！任务运行满 30s（`pollCount >= 3`）后，**任意一次短暂 `poller.poll() == null`**（如 Pod 滚动重启/短暂重建），立刻触发 `loseSandboxTask` 标记为 `SANDBOX_TASK_LOST`，彻底丢失正在跑的进程 |
| **K2** | **空闲会话清理（60m）直接杀沙箱** | `IdleSessionCleanupJob.java:19`、`AgentSessionManager.java:290-293, 387, 394-418` | `onSessionHeartbeat` 仅在 `session.isTurnRunning()` 时调用 `touchActivity`。若 Agent 提交后台作业后结束 Turn 等待通知，60 分钟后 `IdleSessionCleanupJob` 关闭 Session 并调用 `sandboxService.releaseSandbox(sessionId)`，直接删除运行中的沙箱 |
| **K3** | **Hub Session Token 过期（30–65m）** | `SandboxHubBinding.java:25-28, 77-86`、`SandboxService.java:41, 267-278` | Token TTL 取 `defaultConfig.timeoutSeconds`（默认 3900s = 65m，若配 `sys.sandbox.timeout=1800` 则 30m）。`rebindIfNeeded()` 只在 `renewSandbox()` 被调时执行，而 `LazySandbox.pollTask()` 只调 `manager.touch()`，**不调 `renewSandbox()`**。超过 65m 的后台脚本调 SDK 必然 401 |
| **K4** | **非 Workspace 沙箱配额驱逐漏洞** | `RuntimeGovernanceModule.java:51-58`、`SandboxEvictionPolicy.java:31-38` | `WorkspaceService.sessionBusy` 组合了 `hasOpenSandboxTask(sessionId)`（`:56-58`），但 **`SandboxService.sessionBusy` 漏掉了 `hasOpenSandboxTask`**（`:51-52`）！Warm-Pool 沙箱在 Turn 结束后可被同一用户的后续新会话驱逐 |
| **K5** | **Turn 看门狗（60m）与 Wait 上限（10m）** | `RuntimeLimits.java:19`、`SessionTurnWatchdog.java:40-46`、`TaskAwaitCoordinator.java:29, 195-197` | 若 Agent 用 `wait` 阻塞等待，10 分钟必遇 `WAIT_TIMEOUT`；即使调大 `wait`，60 分钟必被 `SessionTurnWatchdog` 以 `CancelReason.TIMEOUT` 强杀整个 Turn |
| **K6** | **无优雅终止 + 30KB 内存截断** | `main.go:26, 134, 799-806`、`AsyncToolTaskService.java:40` | 进程输出仅在内存中保留并截断为 30KB（无落盘日志文件）；超时或取消时直接 `SIGKILL`，脚本无法捕获 `SIGTERM` 做 checkpoint flush |

### 2.4 既有设计（`design-server-background-tasks.md`）已解决 vs 未解决的边界

`design-server-background-tasks.md` 解决了**“从 0 到 1 让后台任务跑通”**的问题（服务端 `BackgroundTaskManager` + `SandboxTaskPoller` 轮询中继 + `st-<uuid>` 命名空间 + Workspace `sessionBusy`）。它**明确标注为非目标、尚未解决**的核心问题正是本设计的范围：

1. 超越 10 分钟（直至 2 小时+）的作业预算模型、协商机制与跨沙箱类型一致性；
2. 非 Workspace 沙箱保活、空闲会话保活、Hub Token 续期与 `pollCount` 误判修复；
3. 作业进度协议、日志文件落盘（摆脱 30KB 内存限制）与 UI/Agent 双视图；
4. 优雅中断（`SIGTERM` + grace）与平台-脚本协作的 Checkpoint / Resume 契约；
5. 长任务期间的等待范式（Detach-and-Notify vs 有界 Wait）与防 `sleep` 轮询治理；
6. 后台脚本高频 SDK 调用的 Trace 隔离与 Span 聚合治理。

---

## 3. 第一性原理拆解

### 3.1 三种执行抽象的本质区别

当前事故的根本原因，是平台把**三种生命周期、所有权与失败语义完全不同的概念**混用在了同一套 `ToolCall` 接口里：

| 维度 | 一次工具调用（Tool Call） | 一个后台任务（Background Task） | 一个沙箱长作业（Long-running Sandbox Job） |
|---|---|---|---|
| **本质** | LLM 推理循环内的同步原子步骤（RPC） | 与当前推理步骤解耦、附着于会话内存/单次沙箱的短期异步执行 | 独立于单次 Turn 的、有界预算、可观测、可优雅中断与续跑的一等工作负载 |
| **典型例** | `read_file`、`grep_file`、`git status`、`pytest -k foo` | `task(run_in_background=true)` 子代理、3–8 分钟构建/测试 | 20m–2h 数据回填、全仓编译、视频转码、大批量 ETL/推理 |
| **典型时长** | 毫秒 ~ 2 分钟（硬帽 10 分钟） | 1 ~ 15 分钟 | 10 分钟 ~ 2 小时（Workspace 可达 8 小时） |
| **生命周期锚点** | 单次 `toolCallId` & 当前 Turn | `sessionId` + 当前进程/当前沙箱实例 | `jobId`（服务端 PG 持久化）+ 作业租约（Job Lease）+ 持久化工作目录/快照 |
| **所有权与隔离** | 当前 Turn 独占 | `sessionId` 独占，随进程/沙箱销毁 | `sessionId` 归属、`userId` 配额计费；跨 Turn、跨 Server Pod 重启存活 |
| **等待模式** | 同步阻塞等待 | 短时 `wait` 或终态通知 | **默认 Detach-and-Notify（释放 Turn）**；按需无阻塞 `poll`；可选短时 `wait` |
| **失败与中断语义** | 全有或全无；立即返回给本轮 LLM | 失败即终态；丢失即 `LOST`，通常整任务重跑 | **部分完成是常态**；预算耗尽先 `SIGTERM` 落盘 checkpoint 再退出，显式可续跑（`BUDGET_EXHAUSTED`） |
| **可观测性** | 1 条 TOOL span + 完整/截断 result | 终态输出文件（sink）+ `TaskStatusEvent` | 结构化 `progress` + 落盘 `output.log` + 聚合 Trace（不污染主对话 Trace） |

> **核心判断**：我们不需要为了区分三者而在 LLM 面前发明三套互斥的工具集（会增加模型认知负担）；但必须在**服务端领域模型、Runtime 执行层、预算与保活机制、返回协议**上把 **Tool Call（同步）** 与 **Sandbox Job（异步长作业）** 彻底解耦。`run_bash_command(run_in_background=true)` 在沙箱内提交的，本质上就是一个 **Sandbox Job**（短后台任务只是它的短时长特例）。

### 3.2 系统不变量（Invariants）

任何实现与演进必须守住以下 8 条不变量：

1. **预算显式、绝不静默截断**：作业的实际时间预算 `effective_budget_ms`、环境上限 `policy_cap_ms` 必须在提交时即回显给调用方；若调用方请求值被环境上限裁剪，必须显式标记 `budget_clamped=true`。
2. **有界执行、不自动无限续预算**：所有作业必须有硬时间上限（`deadline_at`），防止死循环永久占卡/烧费；但**基础设施租约（Sandbox TTL、Hub Token、Session Idle）必须在作业合法预算内自动续期**，基础设施绝不得早于作业预算将其误杀。
3. **优雅中断优先于强杀**：平台因超时或用户取消终止作业时，必须先向进程组发 `SIGTERM` 并给予可配置的检查点宽限期（默认 30s），超时仍未退出再 `SIGKILL`，并强制回收子进程防止僵尸残留。
4. **单次 Turn 不应长期阻塞在长作业上**：超过短等待窗口（默认 5m）的作业默认以 Detach-and-Notify 模式运行，释放 Turn 并发槽位与 SSE 阻塞；Turn Watchdog（60m）与长作业寿命完全解耦。
5. **进度与日志必须落盘、结果摘要必须有界**：作业输出全量流式写入沙箱磁盘日志文件（受磁盘配额约束），不再受 30KB 内存截断限制；返回给 LLM 的任何状态/通知报文必须有界（≤ 4KB 结构化摘要 + log 路径），防止上下文膨胀。
6. **作业追踪跨 Server Pod 重启存活、且对短暂抖动容错**：区分「连续不可达次数（`consecutiveMisses`）」与「累计轮询次数（`totalPolls`）」；Server 滚动重启不得把健康运行中的沙箱作业误判为 `SANDBOX_TASK_LOST`。
7. **后台 SDK 调用不得污染主对话 Trace**：后台作业经 Sandbox Hub 发起的批量工具调用，必须与主对话的 `lastLLMSpanContext` 解耦，并进行聚合/采样治理，保证主 Trace 永远不会因后台循环调用而被 5,000-span 上限截断。
8. **终态可行动（Actionable Terminal State）**：每个失败/超时终态必须包含标准 `error_code`、`job_id`、`process_state`、最新进度、checkpoint 路径、日志路径与明确的下一步指引（续跑 / 重试 / 排查），让模型无需猜测即可自愈。

### 3.3 职责边界

- **平台负责（Infrastructure）**：预算协商与强制执行、全链路保活（Sandbox/Token/Session）、日志文件落盘、优雅 `SIGTERM` 信号、结构化进度采集与推送、跨 Turn / 跨 Pod 轮询与单次通知投递、Trace 聚合、配额治理、续跑血缘记录（`parentJobId`）。
- **脚本 / Agent 负责（Application）**：业务层幂等性、将业务断点写入平台约定的 `$CORE_AI_CHECKPOINT_FILE`、响应 `SIGTERM` 尽快 flush 当前小批次后退出、按需写入 `$CORE_AI_PROGRESS_FILE`。
- **明确不承诺**：不支持 Linux 进程级热迁移（CRIU）；不承诺非持久化（Warm-Pool）沙箱在 K8s 节点意外宕机（未触发 pre-release snapshot）时进程与未上传本地文件无损恢复（此类高可靠长作业应使用 Persistent Workspace）。

---

## 4. 目标、非目标与需求追踪

### 4.1 目标

1. **合法支持 10 分钟 ~ 2 小时+ 沙箱长作业**：Warm-Pool 沙箱（如 UAT）与 Persistent Workspace 均能通过显式预算协商合法运行长脚本，不再在 10 分钟被静默腰斩。
2. **全链路保活闭环**：作业在合法预算内运行时，不被 Sandbox TTL、K8s `shutdownTime`、Sandbox 配额驱逐、IdleSessionCleanup（60m）、Hub Token 过期（30–65m）或 `pollCount` Bug 误杀。
3. **根治 `sleep` 轮询与 Token 浪费**：确立「提交即释放 Turn + 终态自动唤醒」与「短时有界 `wait`」的双轨等待模型，并在工具描述、返回文案、运行时护栏三层引导模型放弃 `sleep` 轮询。
4. **统一进度、日志与可观测性**：stdout/stderr 自动落盘；支持标准 JSON 进度协议；UI 展示实时进度卡片；Agent 看到紧凑摘要；彻底解决后台 SDK 调用打爆 Trace 5,000-span 上限的问题。
5. **优雅中断与可续跑契约**：`SIGTERM` → 30s grace → `SIGKILL`；标准环境变量注入（`CORE_AI_JOB_ID` / `CORE_AI_PROGRESS_FILE` / `CORE_AI_CHECKPOINT_FILE`）；支持 `resume` 血缘追踪与可行动的错误码体系。

### 4.2 非目标

1. 不实现容器/进程级内存检查点与跨节点热迁移（如 CRIU）。
2. 不新建独立的分布式作业调度系统（如 Temporal / Ray / Argo Workflows）来替代现有 Sandbox Runtime（见 §5 选型理由）。
3. 不改变普通同步工具调用（`run_in_background=false`）的默认 2 分钟、上限 10 分钟语义。
4. 不在本设计中重构 `BackgroundTaskManager`（服务端进程内子代理）的跨 Pod 持久化（沿用 `design-server-background-tasks.md` 边界）。
5. 不涉及跨租户公平调度队列、作业计费账单系统（保留现有会话/用户配额模型并补充长作业并发配额）。

### 4.3 需求追踪矩阵

| ID | 核心问题 / 需求 | 对应设计章节 | 落地阶段 |
|---|---|---|---|
| **LRJ-1** | 超过 10 分钟的作业能合法协商并运行至 2h（D1：Warm-Pool 与 Workspace 默认上限统一为 2h，Workspace 可选配至 8h） | §6.2、§6.5 | MVP (P1) |
| **LRJ-2** | 修复 `pollCount` Bug、补齐非 Workspace `sessionBusy`、空闲会话与 Hub Token 保活 | §6.8 | MVP (P1) |
| **LRJ-3** | 消除 `sleep` 轮询反模式：明确 Detach-and-Notify 与 5m 短时 `wait` 边界（D4）、MVP 先做 `sleep` 软提示 | §6.2、§6.6、§6.9 | MVP (P1) |
| **LRJ-4** | 日志全量落盘（摆脱 30KB 截断）+ 优雅 `SIGTERM` 停止 + 僵尸进程清理 + `BUDGET_EXHAUSTED` 先汇报等确认续跑（D2） | §6.3、§6.7、§6.9 | MVP (P1) |
| **LRJ-5** | 后台脚本高频 SDK 调用与主 Trace 隔离、Span Rollup 及 `hub_calls` 按 `(jobId, toolName)` 聚合（D3） | §6.7.3 | MVP (P1) |
| **LRJ-6a** | 结构化进度协议（`CORE_AI_PROGRESS_FILE` / `progress.json`）Runtime 与 Server 后端解析及 `poll`/通知透传（D5） | §6.7.1–6.7.2 | MVP (P1) |
| **LRJ-6b** | 前端实时 Job 进度条卡片、日志尾抽屉与 `sleep` 硬拦截（按指标门槛评估启用，D4/D5） | §6.2.3、§6.7.2 | P2 |
| **LRJ-7** | 标准化 Checkpoint / Resume 契约（`resume_from`、预算延期 `extend`、血缘审计） | §6.2、§6.4、§6.9 | P2 |
| **LRJ-8** | 独立批处理/大作业池（Detachable Job Pod，彻底解耦会话沙箱配额） | §5.1 演进路径 | P3（按需） |

---

## 5. 方案选型与对比

### 5.1 候选方案

#### 方案 A：仅调大或去掉 `timeout`（如全局设置 `ASYNC_MAX_TIMEOUT_MS=7200000` 或取消上限）— **明确否决**

- **做法**：修改 UAT `20-core-ai-server-sandbox-pool.yml` 调大 `ASYNC_MAX_TIMEOUT_MS`（甚至设极大值），并放开 `ShellCommandTool` 的 `timeout` 参数上限。
- **否决理由（第一性原理致命缺陷）**：
  1. **治标不治本，隐式杀手仍在**：作业在 30s 后遇单次 poll 抖动会被 `pollCount` Bug 判 `LOST`（K1）；60m 会被 `IdleSessionCleanupJob` 杀沙箱（K2）；65m Hub Token 过期导致 SDK 401（K3）；Turn 结束会被 `SandboxEvictionPolicy` 驱逐（K4）。
  2. **放任资源失控**：去掉上限会让死循环/卡死脚本永久占着沙箱 Pod、内存和并发槽位；调大而不暴露预算边界，模型仍不知道自己实际拿到多少时间。
  3. **不解决等待与 Token 爆炸**：模型仍会用 `sleep + tail` 烧掉 1.35M+ tokens 并触发 120s 同步超时。
  4. **不解决 Trace 爆炸与不可续跑**：37,263 次 `update_dataset_record` 依然会把 Trace 5,000-span 上限彻底打穿；10 分钟或 2 小时到期依然直接 `SIGKILL`，无 checkpoint 与续跑能力。

#### 方案 B：外部工作流引擎（引入 Temporal / K8s Job Controller 承接长脚本）

- **做法**：当脚本预计超过 10 分钟，由 Server 将代码打包提交为独立 K8s `Job` 或 Temporal Workflow，在独立 Worker Pod 中执行，完成后回传结果到会话。
- **分析**：
  - 优点：天然与聊天沙箱隔离、支持长小时级任务、K8s 原生调度与重试。
  - 缺点：**与当前沙箱文件/环境强割裂**——Agent 在当前 `/workspace` 里刚安装的依赖、生成的中间文件、本地 git 状态、认证凭据、Workspace PVC 挂载（RWO 卷无法同时挂给两个 Pod！）都无法直接共享；引入全新重型中间件大幅增加运维与冷启动成本（30–60s）；对本次「写完脚本立即在同环境跑 25 分钟」的交互体验破坏极大。
  - 结论：**过度设计，不适合作为首版方案**；仅当未来出现大量 >4h 无状态离线批处理时作为 P3 补充。

#### 方案 C：仅依赖应用层分片（强制 Agent 把任务切成多个 <10m 小脚本手动循环）

- **做法**：保持 10 分钟硬上限不变，只改 System Prompt 要求 Agent 把所有超过 5 分钟的工作拆成按月/按批小任务，由 Agent 在循环里反复调用工具。
- **分析**：
  - 优点：平台改动几乎为零。
  - 缺点：**把基础设施职责甩给 LLM 推理循环**——每片都触发一次完整 LLM 往返（75k input tokens × 17 个月 = 再次消耗 1.3M+ tokens 且容易受模型注意力衰减、中途幻觉、上下文压缩遗忘影响）；且无法覆盖天然不可轻易分片的单步骤长任务（如单次全仓编译、大模型下载、长视频 ffmpeg 编码、大表 SQL 迁移）。
  - 结论：**只能作为最佳实践补充，不能替代平台长作业能力**。

#### 方案 D（推荐）：基于既有 `AsyncToolTaskService` + `TaskRegistry` 的「分层 Sandbox Job」演进架构

- **做法**：不推倒重来，直接建在现有 `ToolCallAsyncTaskManager` / `AsyncToolTaskService` / `TaskRegistry` 之上：
  1. **语义升级**：明确区分同步 Tool Call（≤10m）与异步 Sandbox Job（默认上限统一为 2h = `7200000ms`，Workspace 可选配至 8h，预算显式协商与回显；预算耗尽后默认先向用户汇报并等待确认续跑）；
  2. **Runtime 升级为轻量 `JobSupervisor`**：保留 `/execute` + `/tasks/{id}` 协议向后兼容，新增文件日志落盘、结构化 `progress.json` 后端解析（MVP）、`SIGTERM` 优雅停止、环境变量契约注入、子进程回收；
  3. **服务端全链路保活 + Bug 修复**：修复 `pollCount` Bug，打通 `SandboxService.sessionBusy`、`IdleSessionCleanupJob`、`SandboxHubBinding` Token 续期与 `SandboxManager.touch/renew`；
  4. **等待范式治理**：默认 Detach-and-Notify（释放 Turn），`wait` 限定为 5m 短时有界等待，作业活跃期间的 `sleep` 轮询 MVP 先做软提示、观察指标后再评估硬拦截；
  5. **Trace 隔离与审计聚合**：为带 `X-Core-AI-Job-Id` 的 Hub SDK 调用解耦主对话 `lastLLMSpanContext` 并做 Span Rollup 聚合，`hub_calls` 审计按 `(jobId, toolName)` 聚合入库。

### 5.2 方案横向对比表

| 评估维度 | 方案 A（只调大 timeout） | 方案 B（K8s Job / Temporal） | 方案 C（强制模型分片） | **方案 D（推荐：分层 Sandbox Job）** |
|---|---|---|---|---|
| 解决 10m 强杀 | 部分（仍撞 60m/65m 隐式墙） | 是 | 规避（无法处理不可分片任务） | **是（全链路保活到 2h+）** |
| 解决 `sleep` 与 Token 爆炸 | 否 | 是 | 否（每片烧一次 LLM） | **是（Detach-and-Notify 零轮询）** |
| 解决 Trace 5000-span 爆炸 | 否 | 是（天然隔离） | 否 | **是（Hub Job Trace 隔离 + 聚合）** |
| 共享 `/workspace` 与环境 | 是 | 否（RWO PVC 冲突、文件需拷贝） | 是 | **是（零拷贝、同沙箱/同卷）** |
| 优雅中断 & 断点续跑 | 否 | 中（需重新设计数据面） | 脆弱（靠模型记忆） | **是（`SIGTERM` + 标准 checkpoint 契约）** |
| 实施成本 | 极低（1 天） | 极高（4–8 周 + 新组件） | 低（改 Prompt） | **中（MVP 1.5–2 周，平滑渐进）** |
| 可运维性与回滚 | 差（无界占用风险） | 复杂（多套控制面） | 低 | **高（复用既有 PG/K8s/Flag，可一键降级）** |

---

## 6. 推荐方案详细设计

### 6.1 概念模型与状态机

#### 6.1.1 实体关系

```mermaid
flowchart LR
    U["User (Quota Owner)"] --> S["Session (sessionId)"]
    S --> T1["Turn N (Submit Job, 立即结束)"]
    S --> T2["Turn N+1 (可选: 用户追问/Poll)"]
    S --> T3["Turn N+k (Notification 唤醒/汇总/续跑)"]
    S --> SB["Sandbox (WarmPool Claim 或 Workspace Runtime)"]
    T1 -- "Tool Call (<=2s 返回)" --> J["Sandbox Job (jobId=st-uuid, 持久化于 PG)"]
    J -- "租约保活 (TTL/Token/Session)" --> SB
    J -- "1:1 映射到 runtime task-N" --> P["Sandbox Process Group (pgid)"]
    P -- "落盘" --> F["/workspace/.core-ai/jobs/<jobId>/\n(meta.json, output.log, progress.json, checkpoint.json)"]
    P -- "Hub SDK (带 X-Core-AI-Job-Id)" --> H["SandboxHubService (独立聚合遥测)"]
    J -- "终态单次通知" --> T3
```

关键关系不变量：
- **Tool Call ↔ Job**：一次 `run_bash_command(run_in_background=true)` 工具调用在 ≤2s 内**同步结束**，产出 `jobId`；Tool Call 的寿命到此为止，Job 的寿命才刚刚开始。
- **Turn ↔ Job**：多对多、完全解耦。Turn N 提交 Job 后即可正常完成；Job 运行期间允许 0 个或多个用户新 Turn；Job 终态时自动触发一个新的通知 Turn（或合入待消费队列）。
- **Job ↔ Sandbox**：Job 运行在当前绑定的 Sandbox 实例上，并持有**活动保活租约（Active Job Lease）**，阻止 Sandbox 过期、驱逐、Workspace 休眠和 Session 空闲回收。

#### 6.1.2 Job 状态机

```mermaid
stateDiagram-v2
    [*] --> SUBMITTED : runtime 接收并分配 task-N
    SUBMITTED --> RUNNING : 进程组启动 (pid/pgid 写入 meta.json)
    RUNNING --> RUNNING : 心跳/进度更新 / 预算合法延期 (extend)
    RUNNING --> STOPPING : 触发预算耗尽 / 用户取消 (发送 SIGTERM)
    RUNNING --> COMPLETED : 进程 exit 0
    RUNNING --> FAILED : 进程非 0 退出 (exitCode != 0)
    STOPPING --> BUDGET_EXHAUSTED : 预算耗尽且进程在 grace 内退出或被 SIGKILL
    STOPPING --> CANCELLED : 用户取消且进程退出或被 SIGKILL
    RUNNING --> LOST : 沙箱消失/runtime 返回 not found 或连续 N 次不可达
    SUBMITTED --> LOST : 同上
    COMPLETED --> [*]
    FAILED --> [*]
    BUDGET_EXHAUSTED --> [*] : 可基于 checkpoint 创建新 Job (resume_from)
    CANCELLED --> [*]
    LOST --> [*] : 若有持久化 checkpoint/快照可 resume_from
```

> **设计说明**：对外（`ToolCallResult.Status` 与既有 PG 记录兼容）保持 `PENDING` / `COMPLETED` / `FAILED` 三态不变；细粒度状态放在 `AsyncTaskData.jobState` 与 `errorCode` 字段中（如 `status=FAILED` + `jobState=BUDGET_EXHAUSTED` + `resumable=true`），实现**零破坏平滑演进**。

---

### 6.2 工具契约（LLM 视角）

不新增令模型困惑的新工具，**复用并精炼 `run_bash_command`、`run_python_script`、`async_task_output`** 三个既有工具的契约：

#### 6.2.1 启动长作业：`run_bash_command` / `run_python_script`

- **参数调整**：
  - `run_bash_command`：
    - `timeout`（单位 ms）：同步模式默认 `120000`（2m），上限 `600000`（10m）；**当 `run_in_background=true` 时，允许最高传入环境策略上限**（由服务端从沙箱能力透传，不再被 Java 层硬死卡在 `600000`！详见 §6.5）。
    - `run_in_background`（boolean）：语义明确为「启动异步沙箱作业」。
    - `notify`（boolean，默认 `true`）：终态自动唤醒会话。
    - `resume_from`（string，可选，P2）：指定前序 `job_id`，runtime 自动注入 `CORE_AI_RESUME=1` 并继承其 `checkpoint_file` 路径（同时校验同 session 归属）。
  - `run_python_script`：
    - 补齐 `timeout` 参数到工具 schema（文档明确单位，推荐新增 `timeout_ms` 或保持 `timeout` 秒并在 runtime 施加与 bash 一致的 `asyncMaxBashTimeout` 上限，消除当前无上限隐患 `main.go:884-889`）。
- **提交响应契约（关键改进！）**：
  取代当前干瘪的 `"Async task submitted: st-..."`（`SandboxClient.java:308`），返回**紧凑且可行动的结构化文本**：

```text
Async sandbox job started:
- job_id: st-a7e6cbf7-a063-41fc-b749-f9214cfbb717
- status: RUNNING
- effective_timeout_ms: 1800000 (30m) [requested: 1800000, policy_cap: 7200000]
- log_path: /workspace/.core-ai/jobs/st-a7e6cbf7-.../output.log
- progress_file: /workspace/.core-ai/jobs/st-a7e6cbf7-.../progress.json
- checkpoint_file: /workspace/.core-ai/jobs/st-a7e6cbf7-.../checkpoint.json
- notify: true

Guidance:
- Do NOT use `sleep` in `run_bash_command` to poll this job.
- If the job will take > 2-5 minutes, finish this turn and inform the user; you will be automatically notified when it completes (or hits budget limit).
- If you need the result in this turn and expect it shortly, call `async_task_output(action="wait", task_id="st-...", timeout_ms=300000)`.
- To inspect live progress immediately without sleeping, call `async_task_output(action="poll", task_id="st-...")`.
```

若发生预算裁剪（例如模型请求 `10800000ms`（3h），当前 Warm-Pool 策略上限 `7200000ms`（2h）），追加醒目行：
```text
WARNING [BUDGET_CLAMPED]: requested timeout 10800000ms exceeded this sandbox's policy cap (7200000ms). The job will receive SIGTERM with 30s grace at 7200000ms so your script can flush its checkpoint, and the agent will report progress and ask for user confirmation before resuming.
```

#### 6.2.2 查询、等待、取消与延期：`async_task_output`

| `action` | 行为与返回契约 |
|---|---|
| `poll` | 立即返回（不阻塞）：`status`、`job_state`、`elapsed_ms`、`remaining_budget_ms`、`progress`（MVP 即生效：若脚本写了 `progress.json` 则返回结构化进度）、`log_path`、`log_bytes`、`tail_excerpt`（日志末尾 ≤2KB）、`checkpoint_exists`（boolean）。 |
| `wait` | **定位为短时有界等待（已拍板 D4）**：单次等待上限由原 10m（`600_000ms`）下调至 **`MAX_WAIT_SLICE_MS = 300_000`（5 分钟，可配）**。任务在窗口内结束则直接消费结果并抑制自动通知；超时返回 `WAIT_TIMEOUT`，文案明确指示：**「作业仍在健康运行（附当前 progress 与 remaining_budget_ms）；如仍需较长时间，请直接结束本轮并等待自动通知，不要使用 `sleep` 轮询。」** |
| `cancel` | 触发 runtime 优雅终止（`SIGTERM` → 最多 30s grace → `SIGKILL`），返回最终状态、已落盘 checkpoint 提示与日志尾部。 |
| `extend`（P2） | 为运行中作业追加时间预算（参数 `extend_ms`），受 `policy_cap_ms` 硬上限约束；超限明确拒绝并提示走 checkpoint + 汇报确认续跑。 |

#### 6.2.3 同步超时与 `sleep` 护栏（已拍板 D4）

- **单次 `wait` 上限收紧至 5 分钟**：`TaskAwaitCoordinator` 对托管异步任务的单次阻塞等待上限下调为 `300_000ms`（5m），超过 5m 的作业强制引导至 Detach-and-Notify 模式，避免长作业占死用户 Turn 并发槽位与 60m Turn Watchdog。
- **同步超时可行动化**：当同步 `run_bash_command` 超时（如本事故 `sleep 300` 在 120s 处超时），错误响应必须明确说明：
  - `error_code: SYNC_COMMAND_TIMEOUT`
  - `process_state: TERMINATED`（已杀进程组）
  - `effective_limit_ms: 120000`（default）vs `sync_max_ms: 600000`
- **作业活跃期间的 `sleep` 轮询治理（MVP 软提示先行，Phase 2 指标达槛再评估硬拦截）**：
  - **MVP（软提示，不中断执行）**：当 `run_bash_command(run_in_background=false)` 执行的命令命中 `sleep` 轮询特征（正则匹配独立词 `\bsleep\s+\d+`）且当前 Session 存在 `open` 状态的后台沙箱作业时：
    1. 若该命令正常完成，在返回结果末尾附加非侵入式软提示：`[Hint] Active background job(s) detected: [st-...]. Prefer async_task_output(action="poll"|"wait") or finish this turn for automatic notification instead of bash sleep polling.`；
    2. 若该命令触发 120s 同步超时，在 `SYNC_COMMAND_TIMEOUT` 错误体中给出更醒目的纠偏指引；
    3. 同步埋点记录指标 `sandbox.job.sleep_poll_detected`（带 `sessionId`, `jobId`, `sleepSeconds`, `timedOut` 标签）。
  - **Phase 2（硬拦截，按观测指标门槛决定是否启用）**：MVP 上线观察 2 周后，若遥测指标显示以下任一条件持续超标，再通过 Feature Flag（`sys.sandbox.longJob.blockSleepPoll.enabled`）灰度开启硬拦截（对 `sleep >= 30s` 且非显式单次短退避的轮询命令直接返回可行动拒绝文案）：
    - 存在活跃长作业的会话中，`sleep` 轮询触发率仍 **> 10%**；或
    - 因 `sleep` 轮询导致的 `SYNC_COMMAND_TIMEOUT` 仍占全部同步超时的 **> 5%**；或
    - 单作业期间因重复 `sleep` 轮询产生的额外 LLM input tokens 中位数 **> 200k**。
  - *不直接在 MVP 硬拦截的原因*：避免误杀脚本/命令链路中合法的短退避等待（如等待本地服务端口就绪的 `sleep 5`），先用软提示 + 工具描述 + 提交 Guidance 观察实际纠偏率，再决定是否收紧。

#### 6.2.4 `WAIT_TIMEOUT` 与 Doom-Loop 检测的交互（已拍板 D6）

`wait` 被切成 5 分钟一片后，一个 2 小时作业会产出约 24 次参数完全相同的 `async_task_output(action="wait", ...)` 调用。`RepetitiveCallStrategy`（窗口 4 / 阈值 3）会把它们判定为 doom loop，并在工具结果尾部注入
`[SYSTEM WARNING] Detected doom loop: tool 'async_task_output' called 3 times consecutively with same arguments`。这条警告指向的恰恰是设计规定的正确行为，会诱导模型放弃等待甚至改用 `sleep` 轮询。

- **判定契约**：一次调用被豁免的条件是「送进模型上下文的工具结果以 `WAIT_TIMEOUT:` 开头」。注意这里必须是**渲染后的文本**：`TaskAwaitCoordinator.timeoutResult` 产出 `ToolCallResult.failed("WAIT_TIMEOUT: ...")`，而 `ToolCallResult.toResultForLLM()` 对 `FAILED` 会加 `Error: ` 前缀（`ToolCallResult.java:334`），工具消息因此是 `Error: WAIT_TIMEOUT: ...`。识别时先剥掉 `Error: ` 再匹配，否则一次都不会命中（dev E2E 实测：4 次超时仍产生 2 条告警）。豁免与工具名解耦，只看结果文本，因此 `wait` 之外的调用不会被误放行。
- **语义是「断点」而不是「跳过」**：反向扫描历史调用时遇到被豁免的等待即停止采集，窗口既不把它计入重复次数，也不会跨过它去翻更早的历史。这样既消灭重复告警，又不会把「等待之前的旧重复」重新翻出来判成 doom loop。
- **不放行 `poll`**：只有超时结果带 `WAIT_TIMEOUT:` 前缀；同一参数连续 `poll` 三次仍然照常告警（这是真正的空转）。
- **dev E2E 验证（2026-12-01）**：`async_task_output(action="wait", timeout_ms=15000)` 同参数连续 4 次，全部返回 `WAIT_TIMEOUT`，`[SYSTEM WARNING] Detected doom loop` 出现 **0** 次；对照组（4 次同参数的即时成功调用）仍产生 2 条告警，说明豁免只作用于超时等待，检测本身未被削弱。
- **只影响告警注入**：豁免不改变 `wait` 的阻塞行为与 `WAIT_TIMEOUT` 文案，也不额外触发模型调用；它只决定这条重复调用是否计入 doom-loop 判定。

---

### 6.3 服务端 / Runtime / SDK 改动边界

#### 6.3.1 `core-ai-sandbox-runtime`（Go）

1. **升级 `TaskRegistry` → 持久化文件支撑的 `JobSupervisor`**：
   - 每个异步任务分配目录 `/workspace/.core-ai/jobs/<jobId>/`（若服务端传了 `client_job_id` 则直接使用 `st-<uuid>` 作为目录名，彻底对齐服务端与沙箱内视角！否则回退 `task-<n>`）。
   - 子进程 stdout/stderr 通过 `io.MultiWriter` **流式写入 `output.log`**（单文件默认软上限 50MB，超限轮转/尾部保留），同时内存仅保留末尾 30KB 环形缓冲，摆脱内存爆涨与全量截断。
   - **环境变量契约注入**（仅注入给异步作业子进程）：
     - `CORE_AI_JOB_ID=<jobId>`
     - `CORE_AI_JOB_DIR=/workspace/.core-ai/jobs/<jobId>`
     - `CORE_AI_PROGRESS_FILE=/workspace/.core-ai/jobs/<jobId>/progress.json`
     - `CORE_AI_CHECKPOINT_FILE=/workspace/.core-ai/jobs/<jobId>/checkpoint.json`（若 `resume_from` 存在则指向继承/复制后的 checkpoint 文件，并设 `CORE_AI_RESUME=1`）
     - `CORE_AI_JOB_DEADLINE_MS=<unixEpochMs>`（让脚本自身也能感知剩余预算，主动提前收敛！）
   - **优雅停止改造 `runBounded`**：
     - Context 超时或 Cancel 时，先 `syscall.Kill(-pgid, syscall.SIGTERM)`；
     - 等待 `gracePeriod`（默认 `30s`，可通过 `JOB_TERM_GRACE_MS` 配置）；
     - 若进程组仍存活，再 `syscall.Kill(-pgid, syscall.SIGKILL)`；
     - 区分终态 `timeout`（预算耗尽）vs `cancelled`（主动取消），并记录 `graceful_exit: true/false`。
   - **容器 PID 1 僵尸进程回收**：在 `core-ai-sandbox-runtime/Dockerfile` 中安装 `tini` 并设为 `ENTRYPOINT ["/usr/bin/tini", "--", "/usr/local/bin/core-ai-sandbox-runtime"]`（M-3 修正：禁止在 Go 进程内手写 `Wait4(-1)` 防止与 `exec.Cmd.Wait` 产生 `ECHILD` 竞态），根除 `<defunct>` 僵尸进程。
   - **协议版本协商与扩展 `GET /tasks/{id}` 响应（M-5 + m-3）**：仅当请求携带 `client_job_id` 或 `X-Job-Protocol: 2` 时，runtime 在现有 4 字段（`status/result/task_id/duration_ms`）基础上返回以下扩展字段；旧 Server 未带该标识时严格保持原 4 字段，零风险兼容滚动发布。**大小写契约（m-3）**：Wire JSON 字段 `job_state` 一律使用小写 snake_case（`running`/`stopping`/`completed`/`failed`/`budget_exhausted`/`cancelled`），Java 领域模型 `AsyncTaskData.jobState` 与 `ToolCallResult` stats 统一规范化为大写枚举字符串（`RUNNING`/`STOPPING`/`COMPLETED`/`FAILED`/`BUDGET_EXHAUSTED`/`CANCELLED`/`LOST`），映射由 `SandboxResponseParser.normalizeJobState` 唯一负责：
     - `job_state`（wire 小写：`running`/`stopping`/`completed`/`failed`/`budget_exhausted`/`cancelled`）
     - `started_at_ms`、`deadline_at_ms`、`effective_timeout_ms`、`policy_cap_ms`、`budget_clamped`
     - `log_path`、`log_bytes`、`last_output_at_ms`、`tail_excerpt`（最新 2KB）
     - `progress`（解析 `progress.json` 得到的对象，解析失败静默忽略）
     - `checkpoint_path`、`checkpoint_exists`、`exit_code`、`graceful_exit`
   - **扩展 `/health` 响应**：上报 runtime 能力字段 `sync_max_timeout_ms`、`async_max_timeout_ms`、`async_default_timeout_ms`、`async_retention_ms`、`max_async_tasks`、`running_async_tasks` 与 `token_expires_at`（供 Server 跨重启判断 Token 是否过半衰期，B-2）。
   - **Hub Proxy 透传 Job 标识**：`hubproxy.go` 中检查请求头 `X-Core-AI-Job-Id`（由 Python SDK 读取 `os.environ.get("CORE_AI_JOB_ID")` 自动附带），原样转发到 `core-ai-server` 的 `/api/sandbox-hub/*`（服务端验证格式，防伪造跨会话信息）。

#### 6.3.2 `core-ai`（框架层）

1. **`ShellCommandTool` & `PythonScriptTool`**：
   - 解耦同步 `MAX_TIMEOUT_MILLISECONDS = 600_000` 与后台作业超时传递：当 `run_in_background=true` 且由 Sandbox 拦截执行时，`ToolExecutor.executeInSandbox`（`ToolExecutor.java:283-290`）不按同步耗时向 `RunBudget` 预扣整个 2 小时预算（提交调用本身耗时 <2s，应按 `BudgetProfile.cheap(10_000)` 准入），同时透传 `timeout` 给沙箱由服务端与 runtime 协商上限。
   - 更新工具描述，清晰说明同步 10m 上限与后台长作业（Detach-and-Notify / `async_task_output`）正确用法。
2. **`ToolCallAsyncTaskManager` & `AsyncTaskData`**：
   - **修复 K1 致命 Bug**：在 `AsyncTaskData` 中拆分 `pollCount`（累计）与 `consecutiveMisses`（连续不可达计数，成功 poll 时清零！）。
   - 扩展 `AsyncTaskData`（JSONB 字段，向后兼容）：`jobState`、`errorCode`、`requestedTimeoutMs`、`effectiveTimeoutMs`、`policyCapMs`、`deadlineAtMs`、`logPath`、`checkpointPath`、`progressJson`、`parentJobId`、`attempt`、`sandboxId`。
   - 扩展 `TaskSnapshot` 增加 `deadlineAtMs`、`jobState`、`progressJson`，供 UI/事件推送和保活决策使用。
3. **`TaskAwaitCoordinator`**：
   - 将 `DEFAULT_MAX_MANAGED_WAIT_MS` 调整为可配置的短等待窗口（默认 `300_000L` = 5m），超时返回带实时进度与 Detach-and-Notify 指引的结构化 `WAIT_TIMEOUT`。

#### 6.3.3 `core-ai-server`（服务端）

1. **`SandboxClient` & `SandboxRuntimeProtocol`**：
   - `/execute` 请求在 `run_in_background=true` 时由服务端预先生成 `clientJobId = "st-" + UUID` 并随请求下发，使服务端 `taskId` 与沙箱内 `/workspace/.core-ai/jobs/<jobId>/` 目录 1:1 一致。
   - 解析扩展后的 `ExecuteResponse`（预算回显、progress、logPath、checkpointExists、gracefulExit）。
2. **全链路保活闭环（修复 K2、K3、K4）**：
   - `RuntimeGovernanceModule.java:51-52`：`SandboxService.sessionBusy` 补上 `|| asyncTasks.hasOpenSandboxTask(sessionId)`。
   - `AgentSessionManager.onSessionHeartbeat` 与 `cleanupIdleSessions`：引入 `hasActiveWork(sessionId)`（`isTurnRunning() || hasDeferredWork() || asyncTasks.hasOpenSandboxTask(sessionId)`），活跃作业在 `deadlineAtMs + grace` 内阻止空闲关闭，并同步 `touchActivity`。
   - `AsyncToolTaskService.pollOpenTasks()`：每次轮询确认沙箱作业仍处于 `RUNNING`/`STOPPING` 且未超过 `deadlineAtMs + grace` 时，调用 `sandboxService.renewForActiveJob(sessionId)`（节流至每 5–10 分钟一次），统一续期：**Sandbox `shutdownTime` + Hub Session Token（`rebindIfNeeded`）+ Session Ownership**。
3. **`SandboxHubService` & Trace / 审计治理（已拍板 D3）**：
   - 识别请求头 `X-Core-AI-Job-Id`（同时在 `SandboxHubCallCommandPayload` 中透传 `jobId`，确保多副本跨 Pod RPC 不丢失该上下文）；若属于后台作业调用，执行路径不再复用 `agent.lastLLMSpanContext`（详见 §6.7.3）。
   - `hub_calls` 审计改按 `(jobId, toolName)` 聚合计数、错误数与耗时统计，定期（60s）与作业终态刷盘，不再逐条写入 3.7 万行。
4. **通知与事件（已拍板 D2 / D5）**：
   - `AsyncToolTaskService.notificationXml` 升级为包含 `error_code`、`elapsed_ms`、`effective_timeout_ms`、`progress`（MVP 即含 `progress.json` 后端解析结果）、`checkpoint_path`、`log_path`、`tail_excerpt`、`resumable`、`require_user_confirmation`、`next_action_hint` 的结构化 XML。
   - 当 `jobState=BUDGET_EXHAUSTED` 时，默认 `require_user_confirmation=true`（由 `sys.sandbox.longJob.autoResume.enabled=false` 控制），`next_action_hint` 明确指示 Agent **先向用户汇报当前进度与断点，等待用户确认后再续跑，严禁未经确认自动重拉作业**。
   - 定期（如每 15–30s 且进度变化时）通过 SSE 广播扩展后的 `TaskStatusEvent`（携带 `progress`、`elapsedMs`、`deadlineAtMs`）；后端事件流随 MVP/P2 平滑演进，前端进度条 UI 卡片在 Phase 2 消费展示（D5）。

#### 6.3.4 沙箱内 Python SDK（`core_ai_session`）

1. 自动读取 `os.environ.get("CORE_AI_JOB_ID")`，若存在则在发往 `CORE_AI_HUB` 的每个 HTTP 请求中附加头 `X-Core-AI-Job-Id: <jobId>`（零脚本改动即可生效！）。
2. 提供三组轻量辅助函数（可选使用，不强绑）：
   - `core_ai_session.report_progress(completed, total, phase=None, message=None, extra=None)`：原子写入 `$CORE_AI_PROGRESS_FILE`。
   - `core_ai_session.checkpoint_path()` / `core_ai_session.save_checkpoint(data)` / `core_ai_session.load_checkpoint()`：原子读写 `$CORE_AI_CHECKPOINT_FILE`。
   - `core_ai_session.is_stopping()` / `core_ai_session.remaining_budget_seconds()`：注册 `SIGTERM` handler 并在脚本循环中提供优雅退出判断。

---

### 6.4 数据模型与持久化

#### 6.4.1 服务端存储（零新表迁移方案，MVP）

复用现有 `app.async_tool_tasks(id TEXT PRIMARY KEY, data JSONB, updated_at TIMESTAMPTZ)`（`PgAsyncTaskPersistence.java:16-26`）。`AsyncTaskData` 新增字段全部可空，天然向后兼容：

| 字段 | 类型 | 说明 |
|---|---|---|
| `sandboxId` | `String` | 提交作业时的 Sandbox / Claim ID（用于诊断与检测沙箱是否已被替换） |
| `jobState` | `String` | `SUBMITTED` / `RUNNING` / `STOPPING` / `COMPLETED` / `FAILED` / `BUDGET_EXHAUSTED` / `CANCELLED` / `LOST` |
| `errorCode` | `String` | 标准错误码（见 §6.9） |
| `consecutiveMisses` | `int` | 连续不可达次数（成功 poll 归零，修复原 `pollCount` Bug） |
| `requestedTimeoutMs` | `Long` | 调用方请求的预算（ms） |
| `effectiveTimeoutMs` | `Long` | 实际生效预算（ms） |
| `policyCapMs` | `Long` | 当时沙箱的环境上限（ms） |
| `deadlineAtMs` | `Long` | 作业硬截止时间（Epoch ms），同时作为保活续期的上界 |
| `logPath` | `String` | 沙箱内完整日志路径 `/workspace/.core-ai/jobs/<jobId>/output.log` |
| `checkpointPath` | `String` | 约定断点文件路径 `/workspace/.core-ai/jobs/<jobId>/checkpoint.json` |
| `checkpointExists` | `Boolean` | 最近一次 poll 观测到断点文件是否存在 |
| `progressJson` | `String` | 最新结构化进度 JSON（大小上限 4KB） |
| `parentJobId` | `String` | 续跑来源的前序 `jobId`（血缘追踪） |
| `attempt` | `int` | 续跑序号（首次为 1，续跑递增） |
| `lastRenewedAtMs` | `Long` | 最近一次触发 `renewForActiveJob` 的时间（用于保活节流） |

> **P2 扩展**：若未来需要跨会话全局作业列表页（如用户查看“我所有的历史长任务”），再增加轻量索引视图或独立表 `app.sandbox_jobs`（带 `user_id`, `session_id`, `job_state`, `created_at` 索引）；MVP 阶段沿用 `app.async_tool_tasks`（终态保留期可从 24h 提升到 72h 便于续跑查证），零数据库迁移。

#### 6.4.2 沙箱内目录布局

```text
/workspace/.core-ai/jobs/<jobId>/
├── meta.json         # runtime 维护：job_id, pid, pgid, command, started_at_ms, deadline_at_ms, status, exit_code
├── output.log        # runtime 流式写入：stdout + stderr 合并日志（默认上限 50MB）
├── progress.json     # 可选，脚本/SDK 原子写入（tmp + rename）的结构化进度
└── checkpoint.json   # 可选，脚本/SDK 原子写入的业务断点（resume 时可被子作业继承）
```

清理策略：复用现有 `WorkspaceTaskOutputs` 保留期机制（默认 7 天，`SandboxModule.java:106-107`）扩展清理 `.core-ai/jobs/` 下过期终态目录。

---

### 6.5 配置与限额（已拍板 D1 / D2 / D4，默认值与环境差异）

#### 6.5.1 超时配置体系与层级关系

为消除旧实现中「Java 工具层硬编码 10m、Warm-Pool 未配置、Workspace 独立写死 2h」的割裂，明确以下三项核心超时配置的命名、默认值与优先级关系：

1. **`MAX_BASH_TIMEOUT_MS`（runtime 变量 `maxBashTimeout`，默认 `600000` = 10m）**：**仅约束同步命令**（`run_in_background=false`）。同步命令未传 `timeout` 默认 `120000ms`（2m），传入上限 `maxBashTimeout`（10m），不随长作业改动。
2. **`ASYNC_JOB_MAX_TIMEOUT_MS`（默认 `7200000` = 2h，已拍板 D1）**：**异步沙箱作业的统一默认硬上限**（同时作为 Runtime 环境变量与 Server 策略上限 `sys.sandbox.longJob.maxTimeoutMs` 的基准值）。
   - **与既有 `ASYNC_MAX_TIMEOUT_MS` 的关系**：既有代码（`core-ai-sandbox-runtime/main.go:268`、`WorkspaceSandboxCRBuilder.java:129`）已使用环境变量 `ASYNC_MAX_TIMEOUT_MS`。为保证零破坏兼容：
     - Runtime 启动解析优先级：`ASYNC_JOB_MAX_TIMEOUT_MS` > `ASYNC_MAX_TIMEOUT_MS` > 内置默认 `7200000`（2h），且保证 `asyncMaxBashTimeout = max(maxBashTimeout, resolvedAsyncCap)`；
     - 在部署清单中（如 UAT `20-core-ai-server-sandbox-pool.yml` 与 `WorkspaceSandboxCRBuilder`）统一显式配置 `ASYNC_JOB_MAX_TIMEOUT_MS="7200000"`，并保留 `ASYNC_MAX_TIMEOUT_MS="7200000"` 作为向后兼容镜像过渡期别名（待旧版 runtime 全部下线后可移除旧别名）；
     - 服务端实际下发与展示的 `policy_cap_ms = min(serverPolicyMaxTimeoutMs, runtimeHealth.asyncMaxTimeoutMs)`，防止任意一端越界。
3. **Warm-Pool 临时沙箱 vs Persistent Workspace 沙箱适用范围差异**：
   - **Warm-Pool 临时沙箱（如 UAT 聊天沙箱）**：默认硬上限 **`7200000ms`（2h）**（与 D1 锁定值一致），不建议在临时无持久卷沙箱上调高超过 2h；作业未传 `timeout` 时的默认异步超时为 `600000ms`（10m）。
   - **Persistent Workspace 沙箱（PVC 持久卷）**：默认硬上限同样为 **`7200000ms`（2h）**，按业务需求可在 Workspace 模板/策略中单独上调至最高 **`28800000ms`（8h）**（与 `WorkspaceDefaults.MAX_RUNTIME_SECONDS = 28800` 对齐）；未传 `timeout` 时的默认异步超时为 `1800000ms`（30m）。

#### 6.5.2 全量配置与限额总表

| 配置项 | 所在层 | 同步命令 | Warm-Pool 临时沙箱（如 UAT 聊天） | Persistent Workspace 沙箱 | 说明 |
|---|---|---|---|---|---|
| 同步默认超时 | Tool / Runtime | `120s`（2m） | 同左 | 同左 | 保持不变 |
| 同步硬上限 (`MAX_BASH_TIMEOUT_MS`) | Runtime (`maxBashTimeout`) | `600s`（10m） | 同左 | 同左 | 仅约束同步 RPC，不动 |
| 异步作业默认超时（未传 `timeout`，`DEFAULT_ASYNC_TIMEOUT_MS`） | Runtime | — | `600s`（10m） | `1800s`（30m） | 不传参也给合理默认，不再掉回 120s！ |
| 异步作业硬上限 (`ASYNC_JOB_MAX_TIMEOUT_MS`，兼容 `ASYNC_MAX_TIMEOUT_MS`) | Runtime / Server (`sys.sandbox.longJob.maxTimeoutMs`) | — | **`7200s`（2h，D1 锁定）** | **`7200s`（2h 默认；最高可配至 `28800s` = 8h）** | UAT `20-core-ai-server-sandbox-pool.yml` 需显式补齐此 env |
| 终态保留期 (`ASYNC_TASK_RETENTION_MS`) | Runtime / Env | — | **`7200s`（2h）** | **`7200s`（2h）** | 取代默认 30m，避免长作业刚完成或网络抖动即过期 |
| 优雅停止宽限 (`JOB_TERM_GRACE_MS`) | Runtime | `5s` | `30s` | `30s` | `SIGTERM` 后等待 checkpoint flush 的时间 |
| 预算耗尽后自动续跑开关 (`sys.sandbox.longJob.autoResume.enabled`) | Server | — | **`false`（默认关闭，D2 锁定）** | **`false`（默认关闭，D2 锁定）** | 默认必须先向用户汇报进度与断点、等待用户明确确认后才续跑（理由见下） |
| 单沙箱最大并发异步作业 (`MAX_ASYNC_TASKS`) | Runtime | — | `5` | `10` | 保持现有配置 |
| 单用户同时运行长作业（>10m）上限 (`maxLongJobsPerUser`) | Server (`RuntimeLimits`) | — | `3` | `3` | 新增配额，防止单用户 2h 长作业占满 Warm-Pool |
| 单次 `async_task_output wait` 上限 (`MAX_WAIT_SLICE_MS`) | Server / `core-ai` | — | **`300s`（5m，D4 锁定）** | **`300s`（5m，D4 锁定）** | 由原 10m 降至 5m，防止长作业长期锁死 Turn 槽位 |
| 活跃作业 `sleep` 硬拦截开关 (`sys.sandbox.longJob.blockSleepPoll.enabled`) | Server | — | **`false`（MVP 软提示先行，D4）** | **`false`（MVP 软提示先行，D4）** | Phase 2 根据遥测指标门槛评估是否开启 |
| 连续不可达丢失阈值 (`sandboxLostPolls`) | Server | — | `6` 次（约 60s） | `6` 次（约 60s） | 配合连续计数修复，容忍 Pod 滚动重启（~30–45s） |
| 单作业日志文件上限 (`JOB_MAX_LOG_BYTES`) | Runtime | — | `50 MiB` | `100 MiB` | 防止刷爆 Warm-Pool 容器可写层（m-1：建议在 `20-core-ai-server-sandbox-pool.yml` 显式挂载 `2Gi /workspace emptyDir`）或 Workspace PVC |

> **关键修正**：当前 `main.go:780-783` 中，如果 `run_in_background=true` 且调用方**未传 `timeout`**，`bashTimeoutFor(0, true)` 会返回 `defaultBashTimeoutMs = 120_000`（2 分钟）！这是极易踩坑的陷阱。本设计要求为异步作业引入独立的 `DEFAULT_ASYNC_TIMEOUT_MS`（Warm-Pool 默认 10m，Workspace 默认 30m），避免未传 `timeout` 时后台作业 2 分钟暴毙。

> **为何默认关闭 `sys.sandbox.longJob.autoResume.enabled`（已拍板 D2）**：
> 1. **成本与副作用防失控**：一个已经跑满 2 小时的作业若因逻辑死循环、下游限流或误操作（如错写数据集过滤条件）而耗尽预算，自动续跑会无人工介入地继续再烧 2 小时 LLM/API/DB 资源甚至扩大脏写半径；
> 2. **人类在环（Human-in-the-Loop）审查断点**：先向用户汇报「已完成比例、失败样本数、checkpoint 路径与预估剩余耗时」，用户可据此决定「确认续跑 / 调整参数后再跑 / 立即中止」，比盲目续跑更安全可控；
> 3. **预留配置扩展性**：仅在未来明确需要无人值守批处理 Agent（且具备严格最大续跑次数 `maxAutoResumeAttempts` 与单作业成本熔断）时，才允许按 Agent/租户维度显式开启此配置项。

---

### 6.6 完成通知与 Turn 恢复语义

#### 6.6.1 Detach-and-Notify 标准流程

1. **Turn N（提交）**：Agent 提交作业 → 收到含 `job_id` / `effective_timeout_ms` / `log_path` 的结果 → Agent 向用户汇报「作业已启动，预计耗时 X，预算上限 Y，完成后会自动通知」→ **Turn N 正常结束**（释放 `maxConcurrentTurnsPerUser` 槽位，关闭 Turn Watchdog）。
2. **后台运行期**：
   - `AsyncToolTaskService` 每 10s 轮询 runtime `GET /tasks/{id}`，刷新 `progressJson`、`checkpointExists` 并广播 SSE 进度事件（节流）。
   - 用户期间可以随时发新消息（追问进度、干别的事、或要求取消），完全不被阻塞！
3. **终态到达（`COMPLETED` / `FAILED` / `BUDGET_EXHAUSTED` / `CANCELLED` / `LOST`）**：
   - `ToolCallAsyncTaskManager` 落盘终态，通过 `AsyncToolTaskService.notifySession` 经 Redis/InProcess 命令总线发送 `TASK_NOTIFICATION`（沿用现有 `claimNotificationDelivery` 幂等占锁与指数退避重试，最多 10 次）。
   - `InProcessCommandHandler.handleTaskNotification`（`:189-208`）调用 `session.notifyTask(...)` 将 `<task-notification>` 入队 `SessionCommandQueue`。
   - **会话空闲时**：`TurnDriver` 立即拉起一个新 Turn（`Turn N+k`），将 `<task-notification>` 注入模型上下文，由 Agent 自主判断：
     - 若 `COMPLETED`：汇总最终成果给用户；
     - 若 `BUDGET_EXHAUSTED`（已拍板 D2）：无论 `checkpoint_exists` 是否为 `true`，在默认配置（`sys.sandbox.longJob.autoResume.enabled=false`）下，Agent **必须先向用户汇报当前已完成进度、断点路径与剩余预估，明确征询用户确认后再续跑，严禁自动续跑**；待用户在下一 Turn 明确回复确认后，Agent 再发起续跑作业（MVP 传 checkpoint 路径 / P2 传 `resume_from=<jobId>`）；
     - 若 `FAILED` / `LOST`：读取 `log_path` 末尾定位根因，给出可行动建议。
   - **会话正忙（用户刚好在跑另一个 Turn）时**：通知在 `SessionCommandQueue` 排队，当前 Turn 结束后自动消费，**不抢占、不覆盖用户输入**。
   - **用户离线（无 SSE 连接）时**：`Turn N+k` 依然正常执行并将结果持久化到聊天消息表（`ChatMessageService`），用户重新打开会话即可看到完整汇报（若接入 OCG/推送通道则同步推送）。

#### 6.6.2 防重复通知与已被消费抑制

- 若 Agent 在通知投递前通过 `async_task_output(action="poll"|"wait")` 已经读取到终态，调用 `markNotificationDelivered(taskId)` 抑制自动通知（现有机制保留，`AsyncTaskOutputTool.java:116`、`TaskAwaitCoordinator.java:108`）。

---

### 6.7 进度与可观测性（含 Trace 与 `hub_calls` 审计聚合治理，已拍板 D3 / D5）

> **分阶段交付边界（已拍板 D5）**：
> - **MVP 范围**：L0 日志落盘与基础指标 + **L1 `progress.json` 后端完整能力**（Runtime 解析 `$CORE_AI_PROGRESS_FILE`、Server 持久化 `progressJson`、通过 `async_task_output poll` 与终态 `<task-notification>` 暴露给 Agent）+ **Trace 隔离/Span Rollup** + **`hub_calls` 按 `(jobId, toolName)` 聚合落库（D3）**；
> - **Phase 2 范围**：L2 前端实时 Job 进度条卡片、日志尾抽屉与 UI 取消按钮（后端数据结构与 SSE 事件字段在 MVP 先行稳定，前端 UI 组件在 Phase 2 消费渲染）。

#### 6.7.1 L0 / L1 / L2 三层进度协议

- **L0（零代码要求，MVP）**：runtime 自动维护 `meta.json` 与 `output.log`，自动上报 `elapsed_ms`、`remaining_budget_ms`、`log_bytes`、`last_output_at_ms`（可用于检测「进程卡死无输出」）、`tail_excerpt`。
- **L1（结构化进度约定，后端解析进 MVP，已拍板 D5）**：脚本原子写入 `$CORE_AI_PROGRESS_FILE`（Runtime 读取解析并在 `GET /tasks/{id}` 返回，Server 存入 `AsyncTaskData.progressJson` 供 `poll` 与终态汇报直接使用）：
  ```json
  {
    "schema_version": 1,
    "phase": "backfill_2025_11",
    "completed": 7703,
    "total": 37263,
    "unit": "records",
    "percent": 20.67,
    "message": "2025-11: processing 2247 pending records",
    "checkpoint_ref": "2025-10",
    "updated_at": "2026-12-01T03:24:30Z"
  }
  ```
- **L2（平台事件流与前端卡片，前端消费在 Phase 2，已拍板 D5）**：服务端轮询读取 L0+L1，当 `jobState` 变化或距离上次推送超过 `15s` 且有新进度/新日志字节时，派发扩展后的 `TaskStatusEvent` 到会话 SSE（不写入 LLM 对话消息历史），Phase 2 由前端渲染进度条卡片。

#### 6.7.2 Agent vs UI 消费视图分离

| 视角 | 交付阶段 | 看到的内容 | 明确不看的内容 |
|---|---|---|---|
| **Agent（LLM）** | **MVP（含 L1 `progress.json`）** | 提交、无阻塞 `poll`、短时 `wait` 或终态 `<task-notification>` 时接收 ≤4KB 结构化摘要（含 `progress`、`log_path` / `checkpoint_path`） | 不接收实时进度推送流，不接收全量日志，避免污染 context window |
| **UI（前端）** | **Phase 2（前端进度条卡片）** | 固定/折叠的 Job 状态卡片：状态徽章、已耗时 / 总预算、L1 进度条（如 `7,703 / 37,263 · 20.7%`）、最新 `phase`/`message`、最近心跳时间、操作按钮（查看日志尾 / 取消） | 不把数千次 `skill_sdk_call` 刷屏到对话流（`SandboxHubService.emitCall` 对带 `jobId` 的高频调用做合并/降噪） |

#### 6.7.3 Trace 爆炸与 `hub_calls` 审计聚合治理（根治 4,904 Span 与 37k 行写放大，已拍板 D3）

**根因链（源码实证）**：
`Python 脚本` → `127.0.0.1:8081/hub`（`hubproxy.go`）→ `SandboxHubService.execute`（`SandboxHubService.java:239`）→ `agent.executeToolOutsideTurn`（`Agent.java:212`）→ `ToolExecutor.traceToolSpan`（`ToolExecutor.java:384-385`）→ 读取 `agent.lastLLMSpanContext`（`Agent.java:219`）→ 全部写入当前对话的同一个 `traceId` → 撞穿 `MAX_SPANS_PER_TRACE = 5000`（`TraceServiceHelper.java:20`）并冲击 `spanIngestQueueCapacity = 10000`（`RuntimeLimits.java:26`）；同时每次调用还会在 `SandboxHubService.call`（`:175-177, :250`）对 `app.hub_calls` 执行一次 `INSERT` + 一次 `UPDATE`，37,263 次回填将产生 **74,526 次数据库写操作与 37,263 行审计记录**。

**四层治理方案**：

1. **Trace 上下文隔离（按 `X-Core-AI-Job-Id` 分流）**：
   - `core_ai_session` SDK 自动附带 `X-Core-AI-Job-Id: <jobId>`，经 `hubproxy.go` 转发至 `SandboxHubWebServiceImpl`，并通过 `SandboxHubCallCommandPayload.jobId` 跨 Pod RPC 透传至 `SandboxHubService`。
   - 当 `SandboxHubService` 收到含 `jobId` 的调用时，**严禁挂接到 `agent.lastLLMSpanContext`**（不再污染主对话 Trace！），改为挂到该 Job 专属的独立 **Job Root Span / Job Trace**（与主 Trace 通过 OTel `SpanLink` 互相引用，UI 上点击主 Trace 中的 `run_bash_command` 提交 span 即可跳转到 Job Trace）。
2. **高频同类 SDK 调用 Span 聚合（Span Rollup + 异常全采）**：
   - 即使在独立 Job Trace 中，37,263 条同类 `update_dataset_record` span 也会压垮存储与查询。
   - 在 `SandboxHubService` 维护按 `(jobId, toolName)` 分组的内存轻量聚合器（`JobTelemetryRollup`）：
     - 前 `K` 次调用（默认 `K = 5`）记录完整样本 span，便于排查入参/出参格式；
     - 所有 **失败 / 慢调用（>5s）** 全量记录错误 span（上限如每工具 50 条，防雪崩）；
     - 其余正常调用只更新原子统计（`count`, `errorCount`, `minMs`, `maxMs`, `totalMs`, `p95Approx`），每 60s 或 Job 终态时发射 **1 条聚合 Span**（`name: "sdk.rollup.<toolName>"`, attributes 含 `calls_total`, `calls_failed`, `avg_ms`, `max_ms`）。
   - **效果**：37,263 次回填从 **37,263 条 span 骤降至 ~15 条 span**，主对话 Trace 保持清晰（仅 1 条提交 span + 1 条终态通知 span）。
3. **`hub_calls` 审计按 `(jobId, toolName)` 聚合落库（已拍板 D3）**：
   - 对**不含 `jobId` 的普通单次调用**，保持现有 `HubCallAuditService.begin/finish` 逐条写入语义不变。
   - 对**含 `jobId` 的后台长作业 Hub 调用**，**不再逐条 `INSERT`/`UPDATE` `app.hub_calls`**，改为按 `(jobId, toolName)` 维护聚合桶，以固定确定性行 ID `rollup:<jobId>:<toolName>` 定期（每 60s）及作业终态（或进程优雅退出前）执行 `UPSERT` 落盘到 `app.hub_calls`：
     - **复用既有 `app.hub_calls` 表结构（零 DDL 迁移）与扩展 JSONB 聚合字段**：

     | `app.hub_calls` 列 / `data` JSONB 字段 | 聚合写入语义 | 说明 |
     |---|---|---|
     | `id` | `rollup:<jobId>:<toolName>`（或确定性 UUIDv5） | 保证同 `(jobId, toolName)` 幂等 Upsert，不产生重复行 |
     | `kind` | `sandbox_tool`（沿用现有枚举，避免 `HubCallQueryService.KINDS` 校验拒绝） | 通过 `data.aggregated = true` 标识聚合行 |
     | `task_id` | `<jobId>`（如 `st-a7e6cbf7-...`） | 关联到对应的 Sandbox Job |
     | `session_id` / `sandbox_id` / `user_id` / `ref_id` / `name` / `tool_kind` | 对应会话、沙箱、用户、工具元信息 | 与普通 `sandbox_tool` 行保持一致，兼容现有筛选器 |
     | `duration_ms` | `totalDurationMs`（累计总耗时，ms） | 列表与统计可直接读取总耗时 |
     | `output_bytes` | `totalOutputBytes`（累计输出字节数，上限防整型溢出） | 记录总体数据吞吐量 |
     | `success` / `is_error` | `errorCount == 0` / `errorCount > 0` | 只要存在失败调用即标为异常便于审计检索 |
     | `error_message` | 最近一次失败错误摘要 + 总失败计数（≤512 字符） | 快速定位失败原因 |
     | `input_tokens` / `output_tokens` | 累计 `sum(inputTokens)` / `sum(outputTokens)` | 若脚本调用 `llm_call`/`agent` 类工具，Token 账目不丢失 |
     | `data.aggregated`（JSONB） | `true` | 明确区分聚合审计行与单次调用行 |
     | `data.jobId`（JSONB） | `<jobId>` | 显式作业 ID |
     | `data.callCount` / `data.successCount` / `data.errorCount`（JSONB） | 调用总次数 / 成功次数 / 失败次数 | D3 核心计数指标 |
     | `data.minDurationMs` / `data.maxDurationMs` / `data.avgDurationMs`（JSONB） | 最小 / 最大 / 平均耗时（ms） | 性能分布诊断 |
     | `data.firstCallAt` / `data.lastCallAt`（JSONB） | 首尾调用时间戳 | 覆盖时间窗口 |
     | `data.jobTraceId`（JSONB） | 独立 Job Trace 的 `traceId` | 从 `hub_calls` 跳转到 Job Trace 排查具体样本与错误 Span |
     | `data.errorSamples`（JSONB） | 最多保留前 5 条失败样本（含 `argsHash`、`argsPreview`、`errorMessage`、`occurredAt`） | 弥补聚合后单次调用细节的缺失 |

   - **效果**：37,263 次 `update_dataset_record` 调用在 `app.hub_calls` 中从 **37,263 行（74,526 次写）骤降至 1 行**（运行期间每 60s 刷新一次，总计 ~25 次 Upsert）。
4. **SSE 卡片节流**：
   - `SandboxHubService.emitCall`（`:276-310`）当存在 `jobId` 时，不再对每次调用发一条 `CustomEvent("skill_sdk_call")`，改为由 Job 进度聚合事件携带 `sdk_calls_summary`（如 `update_dataset_record: 7,703 ok`），彻底保护 `DEFAULT_SSE_MAX_QUEUE_DEPTH = 1000`。

---

### 6.8 沙箱 TTL / 租约与作业寿命的耦合（2h 上限对齐与全链路保活设计）

已拍板决策 D1 将 Warm-Pool 临时沙箱异步作业上限锁定为 **2 小时（`7200000ms`）**。逐条对照平台现有全部短寿命约束与硬上限（均已回到源码复核），明确每道约束是否被 2h 超出以及确切的覆盖/改造结论：

#### 6.8.1 2h 上限 vs 全链路已知短寿命约束逐条对齐表

| # | 约束 / 定时器 | 源码现值与位置 | 是否被 2h 突破？ | 覆盖方式与明确结论（无含糊） |
|---|---|---|---|---|
| **1** | **`SandboxConstants` 沙箱 TTL 上下限** | `DEFAULT_TIMEOUT_SECONDS = 1800`（30m），`MAX_TIMEOUT_SECONDS = 86_400`（24h）（`SandboxConstants.java:47,49`）；`SandboxConfig.validate()` 校验区间 `[300s, 86400s]`（`SandboxConfig.java:70-73`） | **硬上限未被突破**（2h < 24h）；但默认 30m/65m < 2h | **结论：无需扩大 `MAX_TIMEOUT_SECONDS`**；亦不把普通空闲沙箱默认 TTL 盲目拉长到 2h（避免空闲资源浪费），而是通过活跃作业周期续期覆盖 2h 寿命 |
| **2** | **Runtime `asyncMaxBashTimeout`** | 默认等于 `maxBashTimeout = 600_000ms`（10m）（`main.go:267-272, 763-769`）；UAT Warm-Pool 未配置 | **是（10m < 2h）** | **结论：扩大上限至 2h**。Runtime 支持 `ASYNC_JOB_MAX_TIMEOUT_MS`（兼容 `ASYNC_MAX_TIMEOUT_MS`），UAT `20-core-ai-server-sandbox-pool.yml` 显式配置为 `7200000`；同步 `MAX_BASH_TIMEOUT_MS` 维持 `600000` 不变；`run_python_script` 在 runtime 统一对齐同一上限 |
| **3** | **60m `IdleSessionCleanupJob`** | `IDLE_THRESHOLD = 60m`（`IdleSessionCleanupJob.java:19`）；`onSessionHeartbeat` 仅在 `isTurnRunning()` 时 `touchActivity`（`AgentSessionManager.java:290-293, 394-418`） | **是（60m < 2h）** | **结论：由活跃作业守卫豁免关闭**。`AgentSessionManager.cleanupIdleSessions` 与 `onSessionHeartbeat` 增加 `asyncToolTaskService.hasOpenSandboxTask(sessionId)` 判断（且校验 `now < deadlineAtMs + grace`），活跃作业期间跳过空闲关闭并刷新活动时间与 `SessionOwnershipRegistry`；作业终态后立即恢复 60m 空闲回收 |
| **4** | **Hub Session Token 过期（30–65m）** | Token TTL 取 `defaultConfig.timeoutSeconds`（默认 `3900s = 65m`，`SandboxService.java:41`；若配 `sys.sandbox.timeout=1800` 则 `30m`）；`SandboxHubBinding.rebindIfNeeded` 仅在 `renewSandbox()` 触发，且 `SessionTokenService.minted` 仅存本 Pod 内存（`SessionTokenService.java:40, 65-74`） | **是（30–65m < 2h）** | **结论：由活跃作业周期续签覆盖**。`AsyncToolTaskService.pollOpenTasks()` 每 5 分钟触发一次 `sandboxService.renewForActiveJob(sessionId)` → 调用 `hubBinding.rebindIfNeeded` + `hubBinding.heal` 在半衰期（~15–32.5m）自动重签并 `/bind` 到 runtime；同时要求 **Server Pod 重启/接管场景** 在 `SessionTokenService` 内存无记录时可基于 `userId` 兜底重签（`rebindOrMint`），防止 Pod 重启后 65m 处仍 401 |
| **5** | **Warm-Pool `SandboxClaim` `shutdownTime` 与 Pod 生命周期** | `AgentSandboxProvider.lifetimeSeconds` = `timeoutSeconds + 600`（默认 `3900+600 = 75m`，`AgentSandboxProvider.java:26-41`）；Warm-Pool `replicas: 3` 负责预热池，Pod 被 `SandboxClaim` 领走后脱离池管理、受 `spec.lifecycle.shutdownTime` 管控；`AgentSandboxCleanupService.claimDeadline()` 优先认 `shutdownTime`（`AgentSandboxCleanupService.java:60-69`） | **初始 75m < 2h（但支持热续期）** | **结论：支持 2h 持续热续期**。`renewForActiveJob` 调用 `SandboxManager.renew(id)` 刷新内存 `lastAccessAt` 并经 `AgentSandboxExtensionsClient.patchShutdownTime` 把 `SandboxClaim.spec.lifecycle.shutdownTime` 滚动推后（始终保持距当前至少 `lifetimeSeconds`），直至 `job.deadlineAtMs + grace`。Warm-Pool 控制器会在 Claim 领走 Pod 后自动补齐新预热 Pod，不会因单作业 2h 导致池停止补充（但仍受集群总配额与 `maxLongJobsPerUser` 约束） |
| **6** | **Warm-Pool 配额驱逐 (`SandboxEvictionPolicy`)** | `RuntimeGovernanceModule.java:51-52` 中 `SandboxService.sessionBusy` 漏判 `hasOpenSandboxTask`，导致 Turn 结束 `evictionMinIdleSeconds=600s`（10m）后即可被同用户新会话驱逐 | **是（10m < 2h）** | **结论：MVP 必须补齐守卫**。将 `SandboxService.sessionBusy` 改为 `turnStates.liveness(sid) != NOT_RUNNING \|\| asyncTasks.hasOpenSandboxTask(sid)`，活跃作业期间禁止驱逐；终态即刻恢复 |
| **7** | **非 `agent-sandbox` 的 `KubernetesSandboxProvider` 30m 硬清理** | `SandboxCleanupJob.java:40` 调用 `k8sProvider.cleanupExpiredPods(SandboxConstants.DEFAULT_TIMEOUT_SECONDS)`（**1800s = 30m**），而 `KubernetesSandboxProvider.cleanupPodIfExpired` 按 `creationTimestamp + 1800s` 无条件删 Pod 且未实现 `renew()`（`KubernetesSandboxProvider.java:44-67`） | **是（30m 硬上限 < 2h，直接冲突！）** | **结论（明确二选一落地）**：在 `KubernetesSandboxProvider`（非 Warm-Pool 直建 Pod 模式）部署中，**必须同步修复 `cleanupExpiredPods`**——在 `renew()` 时更新 Pod annotation `core-ai/shutdown-time`（或仅回收不在活跃追踪清单中的过期 Pod）并将默认上限改为读取 `effectiveConfig.timeoutSeconds`；**若某环境暂未完成该修复，则该 Provider 下必须将 `sys.sandbox.longJob.maxTimeoutMs` 显式降级为 `1500000ms`（25m），禁止对用户宣称支持 2h** |
| **8** | **Turn Watchdog（60m）与单次 `wait`（原 10m）** | `DEFAULT_TURN_TIMEOUT_SECONDS = 3600`（`RuntimeLimits.java:19`）；原 `DEFAULT_MAX_MANAGED_WAIT_MS = 600_000L`（`TaskAwaitCoordinator.java:29`） | **是（60m < 2h）** | **结论：完全解耦**。作业采用 Detach-and-Notify（提交即结束 Turn），单次 `wait` 上限收紧至 **5m（D4）**，Turn 寿命与 2h 作业寿命彻底解耦 |
| **9** | **Persistent Workspace 约束** | `IDLE_SLEEP_MINUTES = 15`、`LEASE_TTL_SECONDS = 600`、`MAX_RUNTIME_SECONDS = 28800`（8h）（`WorkspaceDefaults.java:20-28`）；`WorkspaceService.sessionBusy` 已含 `hasOpenSandboxTask`（`RuntimeGovernanceModule.java:56-58`） | **2h < 8h（兼容）** | **结论：天然兼容 2h**。确保 `WorkspaceLeaseHeartbeat` 与 `WorkspaceSweeper` 在 `hasOpenSandboxTask=true` 时持续阻止 15m 休眠与 lease 抢占，并在 `MAX_RUNTIME_SECONDS`（8h）内合法运行 |

> **统一防泄漏硬边界**：上述所有保活续期（Sandbox `shutdownTime`、Hub Token、Session Idle 豁免、Workspace 休眠阻止）均以 **`job.deadlineAtMs + JOB_TERM_GRACE_MS`（2h + 30s）** 为唯一权威上界，且必须验证 runtime 实际回报 `RUNNING`/`STOPPING`。一旦作业进入终态或超过权威上界，所有保活立即停止，K8s `shutdownTime` 与 `IdleSessionCleanupJob` 兜底回收，杜绝僵尸 Pod 永久泄漏。

#### 端到端 Walkthrough：一个 2 小时作业如何合法跑完？

以本次 UAT 场景放大版（预计耗时 **2 小时**，回填 150,000 条记录）为例，完整走查：

1. **基准估算与提交（t = 0m）**：
   - Agent 测速估算需 ~110 分钟，决定按 2 小时预算提交。
   - **环境说明**：无论在 Persistent Workspace（PVC 持久卷）还是 Warm-Pool 沙箱（D1 锁定上限均为 `7200000ms` = 2h），均可合法提交 2h 作业；若在 Warm-Pool 沙箱，提交响应中标注持久性等级（节点意外故障存在未快照文件丢失风险，高可靠大作业推荐使用 Persistent Workspace）。
   - Agent 调用 `run_bash_command(command="python3 fill_month_date.py", run_in_background=true, timeout=7200000)`。
   - 脚本使用 `$CORE_AI_CHECKPOINT_FILE` 存月度断点、使用 `$CORE_AI_PROGRESS_FILE` 写进度、捕获 `SIGTERM` 做平滑退出。
   - 服务端在 50ms 内返回 `job_id=st-xxx`、`effective_timeout_ms=7200000`、`policy_cap_ms=7200000`、`log_path=...`，并落库 `app.async_tool_tasks`（`deadlineAtMs = now + 7200s`）。
2. **释放 Turn 与零轮询等待（t = 0m05s）**：
   - Agent 不执行 `sleep`，直接回复用户：“已启动 2 小时数据回填作业 `st-xxx`，预计约 110 分钟，完成后我会自动向您汇报。” **Turn 正常结束**，并发 Turn 槽位释放，Token 消耗定格（0 额外轮询 Token）。
3. **2 小时运行期的保活与可观测（t = 0m ~ 110m）**：
   - 每 10s `AsyncToolTaskService` 轮询 runtime `GET /tasks/st-xxx`：
     - 读回 `progress.json`（如 `85,000 / 150,000, 56.7%`）并更新 `AsyncTaskData.progressJson`（MVP 后端生效；Phase 2 同步驱动前端进度条卡片）；
     - 每 5 分钟触发一次 `renewForActiveJob(sessionId)` → 延长 K8s `SandboxClaim.shutdownTime`、每 ~30m 自动续签 Hub Session Token（防止 65m 401）、刷新 Session 归属与活动时间戳（防止 60m `IdleSessionCleanupJob` 杀会话）；
     - `SandboxService.sessionBusy` 返回 `true`，阻止配额驱逐。
   - 期间 150,000 次 `update_dataset_record` SDK 调用全部携带 `X-Core-AI-Job-Id: st-xxx`，进入独立 Job Trace 聚合器与 `hub_calls` `(jobId, toolName)` 聚合桶（D3），最终仅产生 ~25 条聚合/样本 span 与 **1 条** `hub_calls` 聚合审计记录，主对话 Trace 保持干净。
   - 若 t = 45m 时用户发消息问「跑到哪了？」，新 Turn 秒级执行 `async_task_output(action="poll", task_id="st-xxx")`，立刻拿到后端解析好的 `progress`（D5）和最后 10 行日志回答用户，不干扰作业。
4. **场景 A — 110m 正常完成**：
   - 进程 `exit 0`，runtime 标记 `COMPLETED`；服务端轮询感知后，刷盘最终 `hub_calls` 聚合行，投递 `<task-notification>` 唤醒新 Turn，Agent 总结全量 150,000 条结果给用户，保活租约自动释放。
5. **场景 B — 120m 仍未跑完（预算耗尽 → 先汇报再等用户确认续跑，已拍板 D2）**：
   - t = 120m00s，runtime 向进程组发 `SIGTERM`，进入 30s grace；脚本捕获 `SIGTERM`，完成当前正在更新的 8 条并发请求后原子 flush `$CORE_AI_CHECKPOINT_FILE` 并退出（`graceful_exit=true`）。
   - runtime 标记 `BUDGET_EXHAUSTED`（`checkpoint_exists=true`，已完成 `132,000 / 150,000`）。
   - 服务端发送带 `error_code=JOB_BUDGET_EXHAUSTED`、`checkpoint_path`、`resumable=true`、`require_user_confirmation=true` 的 `<task-notification>` 唤醒 Agent。
   - **Agent 严格遵守 D2**：向用户汇报“2 小时预算已耗尽，已完成 132,000 / 150,000（88%），断点已保存至 `/workspace/.core-ai/jobs/st-xxx/checkpoint.json`，预计还需 ~15 分钟；**是否确认从断点继续执行剩余 18,000 条？**”并结束本轮，**不自动续跑**。
   - 用户回复“确认继续”后，新 Turn 中 Agent 发起续跑：`run_bash_command(..., run_in_background=true, timeout=1800000)`（MVP 传 checkpoint 路径 / P2 传 `resume_from="st-xxx"`），新作业 `st-yyy`（`parentJobId=st-xxx, attempt=2`）从断点继续，15 分钟后跑完剩余 18,000 条！

---

### 6.9 取消、超时、失败、重试、幂等与断点续跑

#### 6.9.1 统一可行动错误码契约

| 错误码 (`error_code`) | 进程状态 (`process_state`) | 用户可见状态 | 给 Agent 的 `next_action_hint` |
|---|---|---|---|
| `SYNC_COMMAND_TIMEOUT` | `TERMINATED` | 同步命令超时已终止 | 同步默认 2m/上限 10m；长命令请改用 `run_in_background=true`；若在等待已有作业，切勿 `sleep`，请用 `async_task_output` 或结束本轮等待通知 |
| `JOB_BUDGET_EXHAUSTED` | `TERMINATED` | 已达时间预算上限并暂停（等待用户确认续跑） | 作业在 `effective_timeout_ms` 处收到 `SIGTERM` 停止；**必须先向用户汇报最新 `progress`、`checkpoint_path` 与剩余预估，等待用户明确确认后再续跑（D2，默认禁止自动续跑）**；用户确认后可用 `checkpoint_path`（MVP）或 `resume_from=<jobId>`（P2）续跑 |
| `JOB_CANCELLED` | `TERMINATED` | 已取消 | 作业已按请求优雅停止；如需继续可检查 `checkpoint_path` 后续跑 |
| `JOB_EXECUTION_FAILED` | `TERMINATED` | 执行失败（退出码 N） | 用 `read_file` 查看 `log_path` 定位脚本异常，修复后再重试，不要盲目原样重跑 |
| `SANDBOX_TASK_LOST` | `UNKNOWN` | 运行环境已重置，任务中断 | 沙箱已被重建或重启；先检查 `checkpoint_path` 是否随持久卷/快照保留，再决定续跑或重跑 |
| `JOB_CONCURRENCY_LIMIT` | `NOT_STARTED` | 后台作业并发已达上限 | 先用 `async_task_output` 检查或取消已有作业，等待槽位释放后再提交 |
| `HUB_TOKEN_EXPIRED` | `ALIVE` / `TERMINATED` | 会话凭据异常 | 服务端将自动尝试 rebind；若持续失败请通知用户检查会话状态 |
| `WAIT_TIMEOUT` | `ALIVE` | 作业仍在后台运行 | 作业未被取消；附最新 `progress` 与 `remaining_budget_ms`；请结束本轮等待自动通知，不要使用 `sleep` |

#### 6.9.2 幂等与防重复提交

- **工具层防重**：在 `run_bash_command(run_in_background=true)` 提交前，服务端检查同一 `sessionId` 下是否存在 `RUNNING` 状态且 `command` 规范化哈希完全一致的作业；若存在，默认拒绝重复启动并返回现有 `job_id` 与当前进度（除非显式传 `allow_duplicate=true`），避免 Agent 在上下文压缩或异常重试时把同一个回填脚本拉起两份！
- **业务层幂等**：通过 Skill/Prompt 约定 + `core_ai_session` SDK 模板，引导长脚本做到「按主键/批次幂等更新 + 原子写 `checkpoint.json`」。

#### 6.9.3 断点续跑（Resume）协议

- **优雅停止协议**：脚本监听 `SIGTERM` → 设置停止标志 → 等待当前 in-flight 批次落库 → 原子写 `$CORE_AI_CHECKPOINT_FILE`（`tmp` + `os.replace`）→ `exit 0` 或 `exit 143`。
- **续跑注入（P2）**：当传入 `resume_from=<prevJobId>` 时：
  1. 服务端校验 `prevJobId` 属于当前 `sessionId` 且已处于终态（防止并发双跑同一 checkpoint）；
  2. 记录 `parentJobId = prevJobId`、`attempt = prev.attempt + 1`；
  3. runtime 将 `/workspace/.core-ai/jobs/<prevJobId>/checkpoint.json` 复制（或硬链接）到新作业目录的 `checkpoint.json`，注入 `CORE_AI_RESUME=1` 与 `CORE_AI_PREV_JOB_ID=<prevJobId>`。
- **MVP 降级兼容**：在 P2 `resume_from` 上线前，MVP 阶段 Agent 仍可通过读取终态通知里的 `checkpoint_path` 并传给脚本参数实现续跑（配合优雅 `SIGTERM` 已立即可用）。

---

## 7. 失败矩阵

| 故障场景 | 现象与影响 | 平台处理策略 | 数据/状态保障 |
|---|---|---|---|
| **1. 沙箱 Pod 意外 OOM / 节点宕机** | runtime 不可达或重建后 `task not found` | 连续 `sandboxLostPolls=6` 次不可达或明确 `task not found` → 终态 `LOST`（`SANDBOX_TASK_LOST`），单次通知会话 | Workspace PVC 保留最近一次原子写入的 `checkpoint.json` 与 `output.log`；Warm-Pool 仅保留上次快照（若无快照则需重跑并如实告知） |
| **2. Server Pod 滚动重启 / 崩溃** | 原持有会话的 Server Pod 消失 | Runtime 在独立沙箱 Pod 内继续运行不受影响；新 Server Pod 接管 `app.async_tool_tasks`（`ownedElsewhere` 释放后）→ 通过 `PgSandboxBindingStore` reattach 到原沙箱继续轮询；因修复了 `pollCount` Bug 且 `consecutiveMisses` 阈值=6（~60s），平滑度过重启窗口 | 作业零中断、结果不丢失、通知不重复 |
| **3. 提交作业后 Turn 正常结束** | Turn 结束，无活跃 LLM 循环 | 正常态（推荐路径）；`hasOpenSandboxTask` 保护沙箱与空闲会话不被清理；终态通过 `TASK_NOTIFICATION` 自动拉起新 Turn 汇报 | 零额外 Token 消耗 |
| **4. 作业运行中用户发新消息** | 用户追问或开启新话题 | 新 Turn 正常执行，不被作业阻塞；Agent 可 `poll` 读进度；若作业在新 Turn 运行期间完成，通知排入 `SessionCommandQueue` 待当前 Turn 结束后投递 | 互不阻塞、无消息覆盖 |
| **5. Agent 重复提交同一脚本** | 模型忘记已启动或重试拉起相同命令 | 同 Session 存在相同 `commandHash` 的 `RUNNING` 作业时拒绝重复创建，返回已有 `job_id` + 进度 | 避免双写数据污染与并发槽浪费 |
| **6. 预算耗尽导致部分完成** | 作业达到 `effective_timeout_ms` | 发 `SIGTERM` + 30s grace 落盘 checkpoint → 若未退再 `SIGKILL` → 状态 `BUDGET_EXHAUSTED` + 携带进度和 `checkpoint_path` 通知会话 | 已完成工作保留，显式可续跑 |
| **7. 触发并发/用户配额上限** | 超过 `MAX_ASYNC_TASKS` 或 `maxLongJobsPerUser` | 提交立即失败返回 `JOB_CONCURRENCY_LIMIT` 并列出当前运行中 `job_id` | 不影响已运行作业 |
| **8. 用户主动取消（UI 或对话）** | 用户点取消或让 Agent 取消 | `POST /tasks/{id}/cancel` → runtime 发 `SIGTERM` + grace → `SIGKILL` → 状态 `CANCELLED`；若由 Agent `cancel` 触发则直接返回结果并抑制重复通知 | 进程组彻底清理，无孤儿/僵尸进程 |
| **9. Server ↔ Sandbox 短暂网络闪断** | 1–5 次 poll 超时或连接失败 | `consecutiveMisses++`（<6），保持 `RUNNING` 不误杀；恢复后 `consecutiveMisses` 归零，继续跟踪 | 容忍 ~60s 瞬断，避免假 `LOST` |
| **10. 后台脚本疯狂写日志打满磁盘** | `output.log` 快速增长 | runtime 写入器强制 `JOB_MAX_LOG_BYTES`（默认 50MB）上限，超出后保留头部关键信息 + 尾部环形覆盖并写截断标记 | 保护沙箱 `/tmp` 与 Workspace PVC 不被写爆 |
| **11. 后台脚本发生死循环无任何输出** | 进程存活但长期无进展 | L0 上报 `last_output_at_ms` 与 `progress.updated_at`，UI/poll 可见「已静默 N 分钟」，最终由硬 `deadline_at` 兜底终止 | 不会永久泄漏资源 |

---

## 8. 兼容、迁移、回滚与灰度

### 8.1 向后兼容

- **数据兼容**：`app.async_tool_tasks.data` 为 JSONB，新增字段全部可空，**零数据库 Schema 迁移**；旧记录反序列化后新字段为 `null`/`0`，按原有逻辑兼容处理。
- **Runtime 混合版本兼容**：滚动发布期间可能出现「新 Server + 旧 Runtime」或「旧 Server + 新 Runtime」：
  - 新 Server 调旧 Runtime：旧 Runtime 忽略请求中的 `client_job_id`，响应不含新字段（`progress`/`log_path`/`effective_timeout_ms` 等均为 null），Server 自动降级为兼容解析；`/health` 不含能力字段时回退默认 `600s` 上限展示。
  - 旧 Server 调新 Runtime：新 Runtime 响应中的新增 JSON 字段被 `core-ng` JSON 反序列化忽略（需确认 DTO 容忍未知字段，或在未带 `client_job_id` 时仅返回兼容字段集）。
- **工具接口兼容**：`run_bash_command`、`run_python_script`、`async_task_output` 名称与既有必填参数零破坏。

### 8.2 迁移与部署顺序

1. **Step 1（Runtime 先行）**：发布新版 `core-ai-sandbox-runtime` 镜像（含日志落盘、`progress.json` 后端解析、`SIGTERM` 优雅停止、僵尸回收、`/health` 能力上报、Hub Proxy 透传 `X-Core-AI-Job-Id`、默认异步超时分离、`ASYNC_JOB_MAX_TIMEOUT_MS` 兼容 `ASYNC_MAX_TIMEOUT_MS`）。
2. **Step 2（环境配置更新）**：按环境依次更新 Warm-Pool `SandboxTemplate`（如 UAT `20-core-ai-server-sandbox-pool.yml`），显式补齐 `ASYNC_JOB_MAX_TIMEOUT_MS="7200000"`（兼配 `ASYNC_MAX_TIMEOUT_MS="7200000"` 过渡）与 `ASYNC_TASK_RETENTION_MS="7200000"`。
3. **Step 3（Server 发布 + Feature Flag 灰度）**：发布 `core-ai-server`（含 K1–K5 保活修复、Trace Rollup 隔离、`hub_calls` 按 `(jobId, toolName)` 聚合、5m `wait` 上限、`sleep` 软提示、`BUDGET_EXHAUSTED` 先汇报等确认策略、结构化响应与通知），通过开关灰度开启：
   - `sys.sandbox.longJob.enabled`（默认 `false`，dev → UAT → prod 逐步开启；关闭时保持现有 10m 上限，但 **K1 `pollCount` Bug 修复与 Trace/Audit Rollup 建议默认开启**，无副作用且纯收益）。
   - `sys.sandbox.longJob.autoResume.enabled`（默认 **`false`**，D2 锁定关闭）。
   - `sys.sandbox.hub.jobTraceRollup.enabled`（默认 `true`，可一键关停回退原 Span 与逐条审计行为）。

### 8.3 回滚策略（M-5 分层回滚说明）

- **Layer 1 — Server 侧秒级配置止血**：将 `sys.sandbox.longJob.enabled=false`（或下调 `sys.sandbox.longJob.maxTimeoutMs=600000`）并在 Server 生效后，所有**新提交**的 >10m 后台作业立即在 `SandboxClient` 入口被裁剪至 10m；`sys.sandbox.hub.jobTraceRollup.enabled=false` 可一键回退逐条审计与原 Span 路径；不涉及数据库回滚，存量 JSONB 记录完全兼容。
- **Layer 2 — Runtime env 回滚（仅影响新建 Pod）**：将 Warm-Pool `SandboxTemplate` 的 `ASYNC_JOB_MAX_TIMEOUT_MS` / `ASYNC_MAX_TIMEOUT_MS` 调回 `600000` 后，仅对**新创建**的沙箱 Pod 生效（不会热终止已运行中的 2h Claim Pod；Warm-Pool 预热 Pod 随控制器刷新替换）。已在运行中的存量 2h 作业通过 `POST /tasks/{id}/cancel` 主动中止或等待自然排空。
- **Layer 3 — 镜像独立回滚**：因 Runtime 实现 `X-Job-Protocol: 2` / `client_job_id` 协议版本协商（旧 Server 未携带时仅返回原 4 字段），Server 与 Runtime 均可独立回滚至上一稳定版本而不会引发 JSON 反序列化错误。
- **零迁移边界说明（M-5）**：MVP 阶段严格**零数据库表结构变更**（复用 `app.async_tool_tasks` 与 `app.hub_calls` JSONB 列）；若未来因规模需要按 `jobId` 检索或进一步加速启动加载，允许后续单独执行低风险 `CREATE INDEX CONCURRENTLY`。

---

## 9. 测试计划与分阶段验收

### 9.1 分阶段实施路线与验收标准

| 阶段 | 核心交付范围 | 验收退出标准（Exit Criteria） |
|---|---|---|
| **MVP（第一阶段，约 1.5–2 周）** | ① Runtime：`JobSupervisor` 文件日志落盘、**L1 `progress.json` 后端解析（D5）**、`SIGTERM`+30s grace、PID 1 僵尸回收、独立异步默认超时、`ASYNC_JOB_MAX_TIMEOUT_MS=7200000`（D1，兼容 `ASYNC_MAX_TIMEOUT_MS`）、`/health` 能力上报、Hub Proxy 透传 `X-Core-AI-Job-Id`；<br>② Server & Core：修复 `pollCount` Bug、打通 5 面全链路保活（Sandbox TTL / Hub Token / `SandboxService.sessionBusy` / `IdleSessionCleanup` / Ownership）、工具提交回显预算与防 `sleep` **软提示**（D4）、`wait` 改为 **5m** 短窗口（D4）、`BUDGET_EXHAUSTED` **先汇报再等用户确认续跑**（D2，`autoResume.enabled=false`）、标准错误码、**Hub Job Trace 隔离 + Span Rollup + `hub_calls` 按 `(jobId, toolName)` 聚合（D3）**；<br>③ Env：UAT Warm-Pool 配置 `ASYNC_JOB_MAX_TIMEOUT_MS=7200000` & `ASYNC_TASK_RETENTION_MS=7200000` | 覆盖本次 UAT 事故全链路（2h 上限内作业不死、`poll` 返回后端 `progress.json`、不触发 `sleep` 轮询或触发软提示、Trace span < 100、`hub_calls` 按 `(jobId, toolName)` 聚合为 1 行、65m+ Token 不 401、Pod 重启不误判 `LOST`、预算耗尽先汇报不自动续跑） |
| **Phase 2（增强期，约 1–2 周）** | ① **UI 实时 Job 进度条卡片（D5）**与日志尾抽屉、UI 取消操作；<br>② Python SDK 进度/checkpoint 辅助函数；<br>③ `resume_from` 一等续跑契约 & `extend` 预算延期；<br>④ 重复提交去重与单用户长作业配额；<br>⑤ **活跃作业 `sleep` 硬拦截（D4，按 MVP 遥测指标门槛评估启用）** | 2h 作业前端实时可视化进度、预算耗尽经用户确认后一键 `resume_from` 无缝续跑完成、指标驱动决定是否开启 `sleep` 硬拦截 |
| **Phase 3（演进期，按需）** | 跨会话全局 Job 管理台、独立无状态批处理池（>4h 重型离线作业）、自动成本/速率异常告警 | 按生产长作业规模驱动立项 |

### 9.2 测试矩阵

#### 单元测试（`core-ai` / `core-ai-server` / `core-ai-sandbox-runtime` Go test）
- **Go runtime**：
  - `bashTimeoutFor` 区分同步默认（2m）/同步 cap（10m）/异步默认（10m/30m）/异步 cap（`ASYNC_JOB_MAX_TIMEOUT_MS` 优先于 `ASYNC_MAX_TIMEOUT_MS`，默认 2h）；`executePythonCtx` 执行相同 cap 校验；
  - `runBounded` 优雅停止测试：捕获 `SIGTERM` 的脚本在 30s grace 内写完 checkpoint 正常退出（`graceful_exit=true`）；忽略 `SIGTERM` 的脚本在 grace 到期后被 `SIGKILL` 强杀且进程组无残留、无僵尸；
  - `output.log` 落盘与 `JOB_MAX_LOG_BYTES` 截断测试；
  - `progress.json` 合法/损坏/半写状态的容错解析测试（MVP）；
  - `hubproxy` 转发 `X-Core-AI-Job-Id` 头测试。
- **Java `core-ai` & `core-ai-server`**：
  - `ToolCallAsyncTaskManager`：`pollCount=100` 后出现 2 次 `poller==null` 不判 `LOST`，第 3 次成功 poll 后 `consecutiveMisses` 清零；连续 6 次才判 `SANDBOX_TASK_LOST`；
  - `TaskAwaitCoordinator`：验证 `wait` 单次上限收紧至 `300_000ms`（5m，D4），超时返回含 `progress` 与 Detach-and-Notify 引导的 `WAIT_TIMEOUT`；
  - `ShellCommandTool` / 同步护栏：验证活跃作业存在时执行 `sleep 60` 附加软提示且不硬拒绝（D4），同步超时附加 `SYNC_COMMAND_TIMEOUT` 与活跃作业指引；
  - `SandboxService.sessionBusy` 在 Turn 结束但存在 open sandbox task 时返回 `true`，`SandboxEvictionPolicy.isEvictable` 返回 `false`；
  - `AgentSessionManager.cleanupIdleSessions` 超过 60m 但存在活跃作业时不关闭会话；
  - `AsyncToolTaskService` 活跃轮询触发 `renewForActiveJob`（节流验证）并刷新 Hub Token；
  - `SandboxHubService` 带 `X-Core-AI-Job-Id` 时（含跨 Pod RPC 透传）不挂接 `lastLLMSpanContext`，连续 1,000 次调用仅产出 ≤10 条样本/聚合 span，且 `app.hub_calls` 按 `(jobId, toolName)` 聚合为 **1 条**记录（D3，含 `callCount=1000`、`errorCount`、`totalDurationMs`、失败样本与 `jobTraceId`）；
  - `BUDGET_EXHAUSTED` 通知构造：当 `autoResume.enabled=false` 时必带 `require_user_confirmation=true` 且提示禁止自动续跑（D2）。

#### 集成测试
- **Mock Runtime + 真实 PG**：验证 Server 重启（重建 `AsyncToolTaskService` 实例）后能从 `app.async_tool_tasks` 恢复轮询、收到终态后只通知一次；验证 `app.hub_calls` 聚合 Upsert 幂等性。
- **Hub Token 过期边界**：将测试环境 Token TTL 设为 120s，运行 5 分钟后台脚本持续调 Hub，验证 `renewForActiveJob` 自动续签（含模拟 Pod 重启后重签），全程零 401。

#### E2E 场景（必须在 Dev / UAT 复现并验收）
1. **UAT 事故复现与通过（>10 分钟作业，建议 15 分钟真实回填模拟）**：
   - Agent 写脚本通过 `core_ai_session` 循环调用工具 6,000+ 次，总耗时 >12 分钟；
   - **断言**：① Agent 提交后结束 Turn（无 `sleep` 工具调用，无 120s ERROR span）；② 跨过 10 分钟大关进程不被杀；③ 期间 `poll` 能读到 `progress.json` 后端解析结果（D5）；④ 完成后自动唤醒新 Turn 总结成果；⑤ 主对话 Trace 总 span 数 < 50（绝不撞 5,000 上限），`app.hub_calls` 该工具仅落库 **1 条聚合记录**（D3）；⑥ 总 input tokens 相比事故下降 > 80%。
2. **2 小时上限与 1h59m 边界压测（D1 必测，支持加速时钟 + 真实 2h 夜间浸泡双验证）**：
   - **真实 1h59m 边界用例（UAT 夜间浸泡）**：在 Warm-Pool 临时沙箱提交 `timeout=7200000` 的作业，脚本按固定节奏运行 **1h59m（7140s）** 并每隔 10 分钟调一次 Hub SDK + 更新 `progress.json`；
   - **断言**：① 跨过 60m（`IdleSessionCleanupJob`）、65m（Hub Token 初始 TTL）、75m（`SandboxClaim` 初始 `shutdownTime`）三个隐式死亡线均不被杀、零 401；② 1h59m 正常 `exit 0` 标记 `COMPLETED` 并自动唤醒新 Turn；③ 超出 2h（请求 `timeout=10800000`）在提交时即被显式裁剪为 `7200000` 并返回 `WARNING [BUDGET_CLAMPED]`。
3. **跨 Turn 恢复与多轮交互**：
   - 提交作业后 Turn N 结束；作业运行至 15m、45m 时用户先后发消息追问进度与处理其他话题（Turn N+1、N+2），Agent 均用 `poll` 秒级返回最新 `progress.json` 进度；作业在 Turn N+2 进行中或空闲时完成；
   - **断言**：作业不被用户新 Turn 干扰；终态通知在会话空闲或当前 Turn 结束后准确投递且仅投递一次，自动拉起恢复 Turn 汇总成果。
4. **预算耗尽 → 先汇报再人工确认续跑（D2 必测）**：
   - 启动预计耗时 4 分钟的回填作业，故意传入 `timeout=90000`（1.5 分钟），且保持默认 `sys.sandbox.longJob.autoResume.enabled=false`；
   - **断言（阶段一 — 禁止自动续跑）**：① 90s 时脚本收到 `SIGTERM` 并在 30s grace 内落盘 `checkpoint.json`（完成 ~35%）；② 会话收到 `JOB_BUDGET_EXHAUSTED` + `checkpoint_exists=true` + `require_user_confirmation=true` 通知；③ Agent 仅向用户汇报已完成比例、断点路径与剩余预估并询问是否继续，**绝不自动调用 `run_bash_command` 续跑**；
   - **断言（阶段二 — 用户确认后续跑）**：④ 用户明确回复“确认继续”后，新 Turn 中 Agent 基于 `checkpoint.json`（MVP 传参 / P2 `resume_from`）拉起续跑作业，最终完成 100% 且无重复脏写；⑤ 若用户回复“先停下”，Agent 不续跑并确认作业结束。
5. **5m `wait` 上限与 `sleep` 软提示验证（D4）**：
   - 调用 `async_task_output(action="wait", timeout_ms=600000)` 验证实际等待被裁剪为 `300000ms`（5m）并在超时后返回 `WAIT_TIMEOUT`（作业仍在运行）；
   - 在有活跃作业时执行 `run_bash_command(command="sleep 35")` 验证命令不被硬拦截，但返回结果带软提示且 `sandbox.job.sleep_poll_detected` 指标递增。
6. **Server Pod 滚动重启**：作业运行到第 2 分钟时重启 `core-ai-server` Pod，验证作业不中断，新 Pod 接管并最终送达完成通知（含 Hub Token 续签不受重启影响）。
7. **长保活加速验证**：在测试环境将 `IDLE_THRESHOLD=3m`、`sandbox.timeoutSeconds=2m`、`tokenTtl=2m`，运行 6 分钟后台作业，验证沙箱不被清理、会话不被关闭、Hub SDK 不报 401。

---

## 10. 决策台账与已拍板决策

### 10.1 架构决策台账（ADR）

| 编号 | 决策主题 | 确认方案 | 被否备选 | 核心理由 | 状态 |
|---|---|---|---|---|---|
| **ADR-1** | 架构路线与作业上限 | 方案 D：基于既有 `AsyncToolTaskService` + `TaskRegistry` 升级为分层 Sandbox Job；Warm-Pool 与 Workspace 默认异步作业上限统一为 **2h（`7200000ms`）** | 方案 A（只调大 timeout）；方案 B（Temporal/K8s Job）；方案 C（纯模型分片）；Warm-Pool 压低到 30m | 方案 A 隐式杀手多且无治理；方案 B 破坏同卷/同环境交互且运维重；方案 D 复用既有基础设施，MVP 2 周内可落地。用户已拍板：Warm-Pool 临时沙箱异步作业默认上限取 2h（7200000ms）（D1） | 已确认 |
| **ADR-2** | 预算耗尽策略与续跑审批 | **优雅检查点终止（`SIGTERM` + 30s grace → `SIGKILL` → `BUDGET_EXHAUSTED`）**；默认关闭自动续跑，必须先汇报进度与断点、等用户确认后再续跑 | 立即 `SIGKILL`；自动无限续期预算；默认允许 Agent 自动续跑 | 自动无限续期或默认自动续跑会导致死循环/误操作失控烧资源；直接 `SIGKILL` 破坏断点；优雅终止 + 人工确认兼顾成本护栏与可续跑性。用户已拍板：`BUDGET_EXHAUSTED` 后先向用户汇报进度与断点，等用户确认后再续跑，默认不允许自动续跑（D2） | 已确认 |
| **ADR-3** | 长作业等待姿势与 `sleep` 护栏 | **Detach-and-Notify 为主 + `wait` 单次上限降至 5m（`300000ms`）**；活跃作业期间的 `sleep` 轮询 MVP 先做软提示，观察指标后再决定 Phase 2 硬拦截 | `wait` 保持 10m 或无限阻塞 Turn；MVP 直接硬拒绝所有 `sleep`；放任模型 `sleep` 循环 | 阻塞 Turn 占满用户并发槽（3）并受 60m Turn Watchdog 制约；轮询循环烧百万 Token；MVP 软提示先行可避免误杀合法短退避。用户已拍板：同意 `wait` 单次上限降到 5m，活跃作业期间的 `sleep` 轮询先做软提示、观察指标后再考虑硬拦截（D4） | 已确认 |
| **ADR-4** | 进度与日志承载及 MVP 范围 | Runtime 落盘 `output.log`（50MB 上限）+ `progress.json` 后端解析进 MVP；Agent 看 ≤4KB 摘要；前端进度条卡片放 Phase 2 | 继续用 30KB 内存缓冲；把 `progress.json` 后端解析推迟到 Phase 2；首版强绑定前端 UI 阻塞发布 | 零侵入兼容存量任意命令，后端解析改动小且 MVP 即可让 Agent 读到结构化进度，前后端解耦降低发布风险。用户已拍板：按建议将 `progress.json` 后端解析进 MVP，前端进度条卡片放 Phase 2（D5） | 已确认 |
| **ADR-5** | Trace 与 `hub_calls` 审计治理 | 按 `X-Core-AI-Job-Id` 解耦 `lastLLMSpanContext` + 同类高频 SDK 调用做 Span Rollup + **`hub_calls` 按 `(jobId, toolName)` 聚合落库** | 调大 `MAX_SPANS_PER_TRACE`（如到 50,000）；`hub_calls` 继续逐条写 3.7 万行 | 调大上限治标不治本；逐条写 `hub_calls` 造成 7.4 万次 DB 写放大；按 job 聚合既保审计账目又控存储成本。用户已拍板：`hub_calls` 审计按 `(jobId, toolName)` 聚合计数与耗时，不逐条落库（D3） | 已确认 |
| **ADR-6** | 数据持久化 | MVP 复用 `app.async_tool_tasks` JSONB 与 `app.hub_calls` JSONB 扩展字段（零 DDL 迁移） | MVP 新建 `app.sandbox_jobs` / `app.hub_call_rollups` 独立表 | 零迁移风险、与现有 `ToolCallAsyncTaskManager` / `PgHubCallStore` 无缝衔接、可快速灰度回滚 | 已确认 |
| **ADR-7** | 沙箱内 `jobId` 对齐 | 服务端预生成 `st-<uuid>` 下发给 runtime 作为作业目录名与 ID | 沿用 runtime 本地 `task-1` 并在服务端映射 | 沙箱内 `/workspace/.core-ai/jobs/st-<uuid>/` 与 Agent/UI 看到的 ID 一致，排查与续跑零心智负担 | 已确认 |

### 10.2 已拍板决策（2026-12-01）

用户决策原文（原样保留，作为决策依据）：

> 1. 2H 2. 先汇报 3. 可以按job聚合 4. 可以 5. 按建议来 。

逐条正式结论与生效方式：

| 编号 | 原问题 | 正式决策结论 | 生效方式与落点 |
|---|---|---|---|
| **D1** | 原 Q1：Warm-Pool 临时沙箱异步作业上限 | **2 小时（`7200000ms`）** | Runtime 优先识别 `ASYNC_JOB_MAX_TIMEOUT_MS=7200000`（兼容既有 `ASYNC_MAX_TIMEOUT_MS=7200000`），Server 侧设 `sys.sandbox.longJob.maxTimeoutMs=7200000`；UAT `20-core-ai-server-sandbox-pool.yml` 补齐该 env 与 `ASYNC_TASK_RETENTION_MS=7200000`；同步完成 §6.8 全链路保活与硬约束对齐 |
| **D2** | 原 Q2：`BUDGET_EXHAUSTED` 后是否自动续跑 | **先汇报再等用户确认，默认不允许自动续跑** | 预留配置开关 `sys.sandbox.longJob.autoResume.enabled=false`（默认关闭，原因见 §6.5.2）；`JOB_BUDGET_EXHAUSTED` 通知必带 `require_user_confirmation=true` 及进度/断点信息，Agent 汇报后必须等待用户明确回复确认才可发起续跑 |
| **D3** | 原 Q3：`hub_calls` 审计策略 | **按 `(jobId, toolName)` 聚合落库** | 带 `X-Core-AI-Job-Id` 的后台作业 Hub 调用按 `(jobId, toolName)` 聚合调用次数、成功/失败数、耗时分布、输出字节、LLM Token 累计与前 5 条失败样本，每 60s 及终态幂等 Upsert 至 `app.hub_calls`（`id = rollup:<jobId>:<toolName>`）；无 `jobId` 的单次交互调用维持逐条落库（详见 §6.7.3） |
| **D4** | 原 Q4：`wait` 上限与 `sleep` 护栏 | **`wait` 单次上限降至 5 分钟（`300000ms`）+ 活跃作业 `sleep` 轮询先软提示、观察指标后再评估硬拦截** | `TaskAwaitCoordinator` 托管任务等待上限降至 `300_000ms`（可配）；MVP 在活跃作业期间对同步 `sleep` 命令注入非侵入式软提示并上报 `sandbox.job.sleep_poll_detected`；Phase 2 按 §6.2.3 指标门槛决定是否开启 `sys.sandbox.longJob.blockSleepPoll.enabled` |
| **D5** | 原 Q5：MVP 范围取舍 | **`progress.json` 后端解析进 MVP，前端进度条卡片放 Phase 2** | MVP 交付 Runtime 解析 `$CORE_AI_PROGRESS_FILE` + Server 持久化 `AsyncTaskData.progressJson` + `poll`/通知透传；前端实时 Job 进度条卡片与日志尾抽屉放 Phase 2 实施 |

> 以上 D1–D5 与 §10.1 的 ADR-1～ADR-7 均已确认，作为架构评审与 MVP 实施基线。

#### 10.2.1 追加决策（2026-12-01 dev E2E 后）

用户决策原文：

> 先修 doom-loop 误报

| 编号 | 触发场景 | 正式决策结论 | 生效方式与落点 |
|---|---|---|---|
| **D6** | dev E2E 中 11 分钟作业被 `async_task_output` 的 5 分钟切片反复触发重复调用告警 | **结果以 `WAIT_TIMEOUT:` 开头的调用不计入 doom-loop 重复计数，且作为历史断点** | `core-ai/src/main/java/ai/core/agent/doomloop/RepetitiveCallStrategy.java`（`extractRecentFingerprints` 反向扫描命中豁免调用即停止，`pendingWaitCallIds` 由 `toolCallId` 关联工具结果文本）；回归测试 `RepetitiveCallStrategyTest#waitTimeoutsAreNotCountedAsRepeats`、`#waitTimeoutWithAppendedWarningStillNotCounted`（旧实现下失败）、`#repeatsAfterWaitTimeoutStillDetected`、`#pollLoopWithSameArgumentsStillDetected`（防止过度抑制）；详见 §6.2.4 |

### 10.3 评审处置台账（对应 `design-sandbox-long-running-job.review.md`）

| 编号 | 结论 | 实现落点（`file:line`） | 说明 / 未做原因 |
|---|---|---|---|
| **B-1** | 采纳 | `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxClient.java:58-59, 78-85, 206-254`；`SandboxResponseParser.java:24-62` | `pollTask`/`cancelTask` 改用独立短超时客户端（`pollClient` 2s/5s、`cancelClient` 2s/10s）；传输层异常、解析异常及 HTTP 502/503/504/非 200 一律返回 `null`（交由 `consecutiveMisses` 计数），仅 HTTP 200 明确终态或 404 `task not found` 才终结任务。 |
| **B-2** | 采纳 | `core-ai-server/src/main/java/ai/core/server/asynctask/AsyncToolTaskService.java:140-175, 230-280`；`SandboxJobSupport.java:28-55`；`SandboxHubBinding.java:89-96`；`SandboxHubBinder.java`；`SessionTokenService.java:82-105`；`core-ai-sandbox-runtime/main.go:43-56, 587-615` | `pollOpenTasks` 对无主/本地缺失沙箱的开放作业先 `ownershipRegistry.claim` 互斥接管，再调 `sandboxService.reattachExistingOnly`（仅 attach `PgSandboxBindingStore` 存量绑定，严禁新建空白沙箱）；runtime `/health` 新增 `token_expires_at`，服务端新增 `ensureFreshBinding` + `ensureFreshToken` 跨 Pod 重启后主动重签 `/bind` 并回填内存态。 |
| **B-3** | 采纳 | `core-ai/src/main/java/ai/core/tool/AsyncTaskData.java`；`ResumeConfirmationGuard.java:37-143`；`ToolCallAsyncTaskManager.java:31-51, 223-239`；`SandboxJobToolGuard.java:44-96`；`InProcessAgentSession.java:340-343, 386-396` | 新增 `resumeConfirmationState`（`PENDING`/`CONFIRMED`/`CONSUMED`/`EXPIRED`）、`confirmationExpiresAtMs`（默认 24h TTL）、`resumedByJobId`；在 `TASK_NOTIFICATION` Turn 硬拦 `RESUME_CONFIRMATION_REQUIRED`，真实用户消息转 `CONFIRMED`，续跑启动后原子 CAS 写入 `resumedByJobId`（重复消费返回 `RESUME_ALREADY_CONSUMED`），超时返回 `RESUME_CHECKPOINT_EXPIRED`，多待确认作业要求显式消歧（`RESUME_TARGET_AMBIGUOUS`）。 |
| **B-4** | 采纳 | `core-ai-server/src/main/java/ai/core/server/sandboxhub/SandboxHubJobSupport.java:29-65`；`SandboxHubService.java:195-320`；`SandboxHubCallCommandPayload.java`；`SandboxHubWebServiceImpl.java`；`JobTelemetryRollup.java:59-236`；`PgHubCallStore.java:93-112`；`HubCallRollupMerger.java:23-140`；`HubCallQueryService.java`；`core-ai-api/.../HubCallView.java` + `HubCallErrorSampleView.java` | ① 服务端校验 `X-Core-AI-Job-Id` 必须归属当前 `sessionId` 且处于活跃索引（`isActiveSandboxJob`），伪造/失活头直接丢弃并降级逐条审计；跨 Pod RPC 通过 `SandboxHubCallCommandPayload.jobId` 透传；② `PgHubCallStore.upsertRollupDelta` 事务内 `SELECT ... FOR UPDATE` + 增量合并 `ON CONFLICT DO UPDATE`（杜绝重启清零）；③ 运行期间 `success=NULL`、终态 flush 落定 `success=(errorCount==0)`；④ 错误样本按归一化签名去重保留最多 10 类；⑤ 每次调用保留独立 `callId` 保障 `STATUS_PENDING`；⑥ `HubCallView` 暴露聚合字段与 `errorSamples`。 |
| **M-1** | 采纳（对齐 C2-A） | `core-ai/src/main/java/ai/core/tool/wait/TaskAwaitCoordinator.java:29-48, 88, 225-245`；`AsyncTaskOutputTool.java`；`core-ai-server/src/main/resources/sys.properties:78-79`；`AsyncToolTaskModule.java` | 区分 `sys.tasks.wait.maxSandboxMs=300000`（沙箱作业 5m）与 `sys.tasks.wait.maxManagedMs=600000`（非沙箱托管任务保留 10m），更新 `AsyncTaskOutputTool` 参数文档声明 5m 切片上限，避免误伤渲染/视频生成任务。 |
| **M-2** | 采纳 | `core-ai-server/src/main/java/ai/core/server/asynctask/AsyncToolTaskService.java:66-70, 177-205, 285-325`；`PgAsyncTaskPersistence.java:55-68`；`core-ai/src/main/java/ai/core/persistence/PersistenceProvider.java` | `AsyncToolTaskService` 维护 O(1) 内存索引 `openSandboxTasksBySession`（由 `TaskStateListener` 写穿透维护 + 每 10s `pollOpenTasks` 全量对账），`hasOpenSandboxTask` / `isActiveSandboxJob` 零 DB 查询；`PgAsyncTaskPersistence.loadAll` 改用单条批量 SQL 消除 N+1。 |
| **M-3** | 采纳 | `core-ai-sandbox-runtime/Dockerfile:136-144`；`core-ai-sandbox-runtime/job_supervisor.go:78-128`；`core-ai-sandbox-runtime/main.go:1063-1120`；`core-ai/src/main/java/ai/core/tool/tools/PythonScriptTool.java` | ① 容器 `ENTRYPOINT` 改用 `tini --` 作为 PID 1，彻底移除 Go 内 `Wait4(-1)` 竞态隐患；② `run_python_script` 统一暴露 `timeout_ms`（ms），runtime 兼容旧秒级 `timeout` 并通过 `resolvePythonTimeout` 强制受同步 10m / 异步 2h 上限约束，杜绝 83 天超时失控。 |
| **M-4** | 采纳 | `core-ai-server/src/main/java/ai/core/server/sandbox/LazySandbox.java:95-115`；`SandboxJobSupport.java:28-41` | `LazySandbox.pollTask()` 严禁调用 `ensureReady()`（未实例化返回 `null`，已 `TERMINATED/ERROR` 直接返回 `task not found`）；`SandboxJobSupport.renewForActiveJob` 显式区分 `WorkspaceSandbox` 与 `LazySandbox` 路径。 |
| **M-5** | 采纳 | `core-ai-sandbox-runtime/job_supervisor.go:130-145, 610-655`；`SandboxClient.java:42-50, 158-174`；`docs/cn/design-sandbox-long-running-job.md` §8.3 | Runtime 按请求 `client_job_id` 或 `X-Job-Protocol: 2` 协商协议版本（v1 严格返回原 4 字段）；Server 提供 `sys.sandbox.longJob.enabled` 秒级总开关；§8.3 补齐分层回滚与零迁移边界说明。 |
| **m-1** | 记录待 env 部署 | `docs/cn/design-sandbox-long-running-job.md` §6.5.2；实施报告部署清单 | 属 `D:\fbr-env-project` 环境配置仓库（本任务禁止修改），已修正 §6.5.2 说明并在部署清单明确要求为 Warm-Pool `SandboxTemplate` 挂载 `2Gi /workspace emptyDir`。 |
| **m-2** | 采纳 | `core-ai/src/main/java/ai/core/tool/SandboxJobToolGuard.java:67-168`；`ToolExecutor.java:162, 200` | 将 `sleep` 软提示、`SleepPollListener` 埋点钩子与 `SYNC_COMMAND_TIMEOUT` 文案增强挂载在 `ToolExecutor` 公共后处理层（而非 `ShellCommandTool.doExecute`），确保沙箱与本地执行路径均生效且仅作用于同步调用。 |
| **m-3** | 采纳 | `docs/cn/design-sandbox-long-running-job.md` §6.3.1, §6.3.4, §12；`SandboxResponseParser.java:278-280` | 明确 Wire 小写 vs Java 大写映射契约；修正“两个→三组辅助函数”笔误；补齐 §12 缺失的 7 项源码条目。 |
| **C1-A** | 采纳 | `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxJobSupport.java:57-62`；`AsyncToolTaskService.java`（注册 `BudgetExhaustedListener` 触发 `archiveCheckpoint`） | 作业进入 `BUDGET_EXHAUSTED` 时立即通过 `archiveCheckpoint` → `captureBeforeRelease` 归档 `/workspace`（含 `.core-ai/jobs/*/checkpoint.json`，`snapshot.go:53-59` 已默认覆盖），确认窗口 24h，不额外延长空闲 Warm-Pool Pod 占槽。 |
| **C2-A** | 采纳 | `TaskAwaitCoordinator.java:29-48, 225-245`；`sys.properties:78-79` | 仅沙箱异步作业（`sandboxTask=true`）将 `wait` 上限收紧至 `300_000ms`（5m），非沙箱托管任务保持 `600_000ms`（10m）。 |
| **C3-A** | 采纳 | `SandboxHubService.java:132-135, 196`；`SandboxHubJobSupport.java:42-48` | 普通高频工具按 `(jobId, toolName)` 聚合；`llm_call` 与 `agent` 默认豁免聚合（保留逐条审计行，仍隔离至独立 Job Trace），并支持按工具名扩展白名单。 |

---

## 11. 风险登记

| 风险 | 概率 | 影响 | 缓解措施 |
|---|---|---|---|
| **2h 长作业并发占槽导致 Warm-Pool / Pod 配额耗尽**（UAT 当前 WarmPool `replicas: 3`、`maxSandboxesPerPod=50`、`maxSandboxesPerUser=10`） | 中 | 高 | ① 引入 `maxLongJobsPerUser`（默认 3）防止单用户长时间独占槽位；② Warm-Pool 控制器在 Claim 领走后自动补池，配合监控告警观察 `activeSandboxes / maxSandboxesPerPod` 水位与 Claim 等待耗时；③ 在提交响应与文档中引导高频重型长任务迁移至 Persistent Workspace |
| **2h 长作业放大集群计算与内存资源压力**（单 Pod `2Gi / 500m`，多用户并发运行 2h 持续占满 `aiapp` 节点池） | 中 | 高 | ① 监控 `aiapp` 节点池 CPU/Memory 请求与实际利用率，结合 Cluster Autoscaler / 节点池容量基线评估扩容阈值；② `maxSandboxesPerPod` 与 `maxLongJobsPerUser` 构成双层容量护栏；③ 严格执行 2h 硬截止，禁止静默延期 |
| **单个 2h 长作业通过 Hub SDK 持续烧耗 LLM Token 或下游 API/DB 配额**（如脚本循环调用 `llm_call` / `agent` / 高频写库） | 中 | 高 | ① D2 已锁定 2h 预算耗尽后**必须人工确认**，杜绝无人值守无限续跑烧费；② `hub_calls` 聚合行累加 `input_tokens`/`output_tokens` 并接入现有 `CostAlert` 与 `ApiUserQuotaService`；③ 在 `SandboxHubService` 对带 `jobId` 的调用增加 QPS/并发观测指标与可选限流，防止单作业打垮下游 DB 或连接池 |
| **`hub_calls` 按 `(jobId, toolName)` 聚合导致单次调用细粒度审计丢失**（D3 引入的权衡：无法按单条 recordId 检索某一次具体调用的完整入参/时间） | 中 | 中 | ① 聚合行保留 `data.errorSamples`（前 5 条失败样本含 `argsHash`/`argsPreview`/`errorMessage`）与 `data.jobTraceId`（关联独立 Job Trace 中的前 K 条完整样本 Span 与全部错误/慢调用 Span）；② 脚本自身将完整业务处理明细与失败 ID 写入落盘的 `output.log` / `checkpoint.json`；③ 对合规高敏工具可配置白名单跳过聚合、强制逐条审计 |
| **保活机制失控导致僵尸作业永久续期** | 低 | 高 | 严格绑定权威上界：`renewForActiveJob` 仅在 `now < job.deadlineAtMs + grace`（2h + 30s）且 runtime 回报活跃时生效；K8s `shutdownTime` 仍作最终物理兜底 |
| **旧版本脚本不响应 `SIGTERM`** | 高 | 中 | `grace` 期（30s）后必然 `SIGKILL` 整个进程组（`-pgid`），保证 2h 预算硬边界不被突破；同时在 SDK 与 Skill 模板提供标准 `SIGTERM` 范式 |
| **Server Pod 重启后内存状态丢失（`sessionSandboxes` / `SessionTokenService.minted`）导致 2h 作业中途失联或 65m 401** | 中 | 高 | 必须在 MVP 中要求 `AsyncToolTaskService` 跨 Pod 接管时基于 `PgSandboxBindingStore` 自动 reattach 沙箱，且 `SessionTokenService` 在内存无记录时支持基于 `userId` 兜底重签（`rebindOrMint`），并纳入重启集成/E2E 必测项 |
| **Runtime 升级后 `client_job_id` 兼容问题** | 低 | 中 | 保持向后兼容：runtime 未收到 `client_job_id` 时回退 `task-<n>`；新 Server 探测 runtime `/health` 能力，平滑过渡滚动发布窗口 |
| **Detach-and-Notify 模式下模型仍习惯性 `sleep`** | 中 | 中 | 三层防线：工具描述明确禁止 + 提交响应显式 Guidance + 活跃作业 `sleep` 软提示与 `sandbox.job.sleep_poll_detected` 指标采集；若指标超阈值则在 Phase 2 开启硬拦截（D4） |
| **非 Workspace 沙箱节点驱逐导致未落盘断点丢失** | 低 | 中 | 在提交响应与文档中明确区分 Ephemeral Sandbox 与 Persistent Workspace 的持久性保证；`SandboxCleanupJob` / 驱逐前触发 `captureBeforeRelease` 快照作为尽力保护 |

---

## 12. 附录：源码核对清单

本文所有现状判断均基于以下源码位置逐行核实：

| 模块 / 文件 | 行号 | 核实事实 |
|---|---|---|
| `core-ai/src/main/java/ai/core/tool/tools/ShellCommandTool.java` | `:40-41, :61-78, :302-318, :417-425` | 默认超时 `120_000ms`、硬上限 `600_000ms`（schema 硬写 `max 600000`）；工具描述未提及 `async_task_output wait` |
| `core-ai/src/main/java/ai/core/tool/tools/PythonScriptTool.java` | `:28-29, :272-276` | 默认 60s、本地 async 600s；schema 未暴露 `timeout` 参数 |
| `core-ai/src/main/java/ai/core/tool/tools/AsyncTaskOutputTool.java` | `:21-37, :56-62, :86-135` | 已支持 `poll` / `wait` / `cancel`，终态消费时抑制重复通知 |
| `core-ai/src/main/java/ai/core/tool/wait/TaskAwaitCoordinator.java` | `:29, :77-79, :178-210` | 已支持 `SOURCE_MANAGED` 轮询等待，但硬上限 `DEFAULT_MAX_MANAGED_WAIT_MS = 600_000L`（10m） |
| `core-ai/src/main/java/ai/core/tool/ManagedTaskCompletionBridge.java` | `:52-69` | `wait` 期间起虚拟线程每 500ms 轮询 `pollTask` |
| `core-ai/src/main/java/ai/core/tool/ToolCallAsyncTaskManager.java` | `:57-59, :214-256, :296-343` | **Bug (K1)**：`data.pollCount` 在成功和失败轮询都递增，30s 后单次 `poller==null` 即误判 `SANDBOX_TASK_LOST`；`cancelSandboxTask` 已实现 |
| `core-ai/src/main/java/ai/core/tool/AsyncTaskData.java` | `:31-50` | 当前持久化 JSON 字段集合（含 `sandboxTask` / `sandboxTaskId` / `taskStatus`） |
| `core-ai/src/main/java/ai/core/tool/ToolExecutor.java` | `:174-189, :282-321, :380-386, :420-448` | Sandbox 拦截、`traceToolSpan` 使用 `llmSpanContextSupplier`、pending 任务登记 |
| `core-ai/src/main/java/ai/core/agent/Agent.java` | `:212-223` | `executeToolOutsideTurn` 复用 `ToolExecutor` 及 `() -> this.lastLLMSpanContext`（Trace 污染源头） |
| `core-ai/src/main/java/ai/core/sandbox/SandboxConstants.java` | `:18-26, :47-70` | `INTERCEPTED_TOOLS`、`DEFAULT_TIMEOUT_SECONDS=1800`、`MAX_TIMEOUT_SECONDS=86400`（`:49`）、`REQUEST_TIMEOUT_SECONDS=1800`、`MAX_OUTPUT_SIZE=30KB`、`DEFAULT_MAX_ASYNC_TASKS=5` |
| `core-ai/src/main/java/ai/core/sandbox/SandboxConfig.java` | `:70-73` | `validate()` 校验 `timeoutSeconds` 合法区间 `[300s, 86400s]` |
| `core-ai/src/main/java/ai/core/session/SessionTurnWatchdog.java` | `:39-47` | 单 Turn 墙钟看门狗（读 `turnTimeoutSeconds`，默认 3600s） |
| `core-ai/src/main/java/ai/core/session/InProcessAgentSession.java` | `:564-577` | `notifyTask` 将 `<task-notification>` 入队 `SessionCommandQueue` 并派发 `TaskStatusEvent` |
| `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxClient.java` | `:167-201, :272-316` | `pollTask`、`cancelTask` 已实现；`pendingResult` 生成 `st-<uuid>` 但文案仅 `"Async task submitted: ..."`；`timeout` 映射为无错误码 `hardFailed` |
| `core-ai-server/src/main/java/ai/core/server/asynctask/AsyncToolTaskService.java` | `:35-40, :64-125, :164-194` | `TERMINAL_RETENTION=24h`、`MAX_NOTIFICATION_RESULT_LENGTH=30KB`、`pollOpenTasks`、`hasOpenSandboxTask`、`notifySession` |
| `core-ai-server/src/main/java/ai/core/server/AsyncToolTaskModule.java` | `:22-28` | 轮询任务 `async-tool-task-poll` 默认每 10s 执行一次 |
| `core-ai-server/src/main/java/ai/core/server/asynctask/PgAsyncTaskPersistence.java` | `:16-50` | `app.async_tool_tasks(id, data, updated_at)` JSONB 存储 |
| `core-ai-server/src/main/java/ai/core/server/sandbox/LazySandbox.java` | `:87-106, :258-305` | `pollTask` 调用 `ensureReady()` → `manager.touch()`，但不触发 `SandboxService.renewSandbox` / Hub Token 续签 |
| `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxManager.java` | `:128-213, :292-325, :345-384` | 配额与驱逐、`cleanupExpired`、`renew` 与按半 TTL 节流的 `touch` |
| `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxService.java` | `:36-43, :51-53, :130-135, :267-278` | 默认 `timeoutSeconds=3900`、`evictionMinIdleSeconds=600`、`SandboxCleanupJob` 每 5m 运行、`renewSandbox` 续签 Hub Token |
| `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxEvictionPolicy.java` | `:27-39` | 依赖 `service.sessionBusy` 判定是否可驱逐 |
| `core-ai-server/src/main/java/ai/core/server/RuntimeGovernanceModule.java` | `:50-58` | **漏洞 (K4)**：`WorkspaceService.sessionBusy` 含 `hasOpenSandboxTask`，但 `SandboxService.sessionBusy` 遗漏 |
| `core-ai-server/src/main/java/ai/core/server/schedule/IdleSessionCleanupJob.java` | `:19, :26` | **漏洞 (K2)**：60 分钟空闲会话清理阈值 |
| `core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java` | `:290-293, :380-418` | `onSessionHeartbeat` 仅在 `isTurnRunning()` 续活；`cleanupIdleSessions` 超时直接 `closeSession` → `releaseSandbox` |
| `core-ai-server/src/main/java/ai/core/server/sandbox/SandboxHubBinding.java` | `:25-28, :73-96` | **漏洞 (K3 / B-2)**：Hub Session Token TTL 30–65m；已补充 `ensureFreshBinding` 支持跨重启续签 |
| `core-ai-server/src/main/java/ai/core/server/sandboxhub/SessionTokenService.java` | `:40, :65-105` | `minted` 为 Pod 本地内存 Map；已补充 `ensureFreshToken` 供重启后按 runtime `/health.token_expires_at` 主动重签回填 |
| `core-ai-server/src/main/java/ai/core/server/sandbox/agentsandbox/AgentSandboxProvider.java` | `:26-41` | Warm-Pool `SandboxClaim` 初始 `shutdownTime = timeoutSeconds + 600s` 并支持 `patchShutdownTime` 热续期 |
| `core-ai-server/src/main/java/ai/core/server/sandbox/agentsandbox/AgentSandboxCleanupService.java` | `:40-65` | 按 `SandboxClaim.shutdownTime` 清理过期 Warm-Pool 资源 |
| `core-ai-server/src/main/java/ai/core/server/sandbox/KubernetesSandboxProvider.java` | `:44-67` | 非 Warm-Pool 直建 Pod 模式：`renew()` 已同步刷新 deadline 跟踪 |
| `core-ai-server/src/main/java/ai/core/server/hub/PgHubCallStore.java` | `:15-115` | `app.hub_calls` 存储；已新增事务 `SELECT ... FOR UPDATE` + `upsertRollupDelta` 增量累加 Upsert |
| `core-ai-server/src/main/java/ai/core/server/sandboxhub/SandboxHubService.java` | `:158-197, :233-310` | 后台脚本 SDK 调用经 `agent.executeToolOutsideTurn` 执行并逐条发射 `skill_sdk_call` CustomEvent |
| `core-ai-server/src/main/java/ai/core/server/trace/service/TraceServiceHelper.java` & `TraceService.java` | `:20` / `:251` | 单 Trace 返回上限 `MAX_SPANS_PER_TRACE = 5000` |
| `core-ai-server/src/main/java/ai/core/server/runtime/RuntimeLimits.java` | `:17-26` | `DEFAULT_MAX_CONCURRENT_TURNS_PER_USER=3`、`DEFAULT_TURN_TIMEOUT_SECONDS=3600`、`DEFAULT_SSE_MAX_QUEUE_DEPTH=1000`、`DEFAULT_SPAN_INGEST_QUEUE_CAPACITY=10000` |
| `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceSandboxCRBuilder.java` | `:128-130` | Workspace 已配 `MAX_ASYNC_TASKS=10`、`ASYNC_MAX_TIMEOUT_MS=7200000`、`ASYNC_TASK_RETENTION_MS=7200000` |
| `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceDefaults.java` | `:20-28` | `IDLE_SLEEP_MINUTES=15`、`LEASE_TTL_SECONDS=600`、`MAX_RUNTIME_SECONDS=28800`（8h） |
| `core-ai-sandbox-runtime/main.go` | `:26, :75-214, :263-289, :479-586, :761-909, :1360-1454` | `maxOutputSize=30KB`、`TaskRegistry` 内存存储与 `Cancel`、`bashTimeoutFor`、`runBounded` 直接 `SIGKILL`、`executePythonCtx` 秒单位无上限 |
| `core-ai-sandbox-runtime/hubproxy.go` | `:13-91` | Loopback Hub Proxy（`127.0.0.1:8081/hub`），注入 Bearer Token 转发至 `/api/sandbox-hub/*` |
| `D:\fbr-env-project\azure\uat\kube\resource\app\ai\20-core-ai-server-sandbox-pool.yml` | `:20-25` | UAT Warm-Pool 仅设 `HOME=/tmp`、`MAX_ASYNC_TASKS="5"`，未配 `ASYNC_MAX_TIMEOUT_MS` / `ASYNC_TASK_RETENTION_MS` |
