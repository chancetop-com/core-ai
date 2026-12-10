# Agent Todo 未完成自动决策与续跑守卫（Todo Completion Guard）— Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | **Approved v0.3（D1–D6 已由用户拍板锁定；D7–D8 为 2026-12-10 打磨新增）** |
| 文档版本 | v0.3 |
| 创建日期 | 2026-12-01 |
| 修订日期 | 2026-12-01（锁定用户拍板决策 D1–D6：全平台 V1+V2 覆盖、同 Turn 注入、单轮最多提醒 1 次、默认开启）；2026-12-10（基于本地日志实证打磨：新增 `WAITING_FOR_BACKGROUND_WORK` 分类消除「等待会话外后台工作」误报、全 outcome 结构化日志、criteria 经真实决策模型探针校准，详见 §10） |
| 需求提出者 / Reviewer | 用户 |
| 作者 | core-ai |
| 基线设计 | [design-decision-model-provider.md](design-decision-model-provider.md)、[design-agent-mid-turn-steering.md](design-agent-mid-turn-steering.md)、[design-agent-async-wait-barrier.md](design-agent-async-wait-barrier.md) |
| 关联模块 | `core-ai`、`core-ai-server`、`core-ai-cli` |
| 本次交付 | 技术设计文档 + 全平台代码实现与测试验证 |

---

## 0. 原始需求与拆解

### 0.1 用户原始需求（原文）

> 在使用一些比较差的模型时，有些情况下agent即使会话轮次结束会忘记更新todo，导致write todo列表没有全部结束，当然有些情况时agent需要人类介入，设计一种特性，在有decision模型的情况下，在todo没有完成的情况下，拿到write todo列表和agent最后的output后用决策模型去判断一下agent是否忘记更新todo，还是agent就是先停下来在等用户决策，如果是忘记，我们自动发一条消息告诉大模型todo没有全部完成。你先做tech design，review之后再开发，tech design文档参考最近的tech design

### 0.2 问题拆解

在使用指令遵循能力较弱或轻量级模型（如 Flash 档模型、部分开源模型）驱动多步任务时，Agent 在 `Agent.runTurnsLoop` 结束（即模型返回纯文本、`FinishReason != TOOL_CALLS`）时，`write_todos` 列表仍残留 `pending` 或 `in_progress` 项，通常对应**两类完全相反的真实意图**：

1. **非预期停机（应当自动提醒模型继续/收尾）**：
   - **忘收尾（`FORGOT_TO_UPDATE_TODOS`）**：模型实际已完成全部代码修改与验证，也在最终回复中输出了完整总结，但**漏调最后一次 `write_todos`** 将剩余项标为 `completed`（或移除已无需执行的项），导致前端 Todo 面板 / CLI 计划表长期卡在未完成态。
   - **半途停机（`STOPPED_PREMATURELY`）**：多步计划做到一半，模型仅输出阶段性进展或口头宣布“接下来我将修改 XXX”（未发起任何工具调用即 `STOP`），既未做完任务，也未向用户提问。
2. **合法停机（绝不能误催模型继续）**：
   - **等待人类介入/决策（`WAITING_FOR_USER`）**：模型主动停下向用户提问澄清需求、给出 A/B 方案请用户拍板、在高危操作或方案评审前请求人工确认、或因缺少凭据/权限/外部资源需人工介入处理。
   - **后台异步等待与跨轮次计划挂起**：
     - 模型以 Detach-and-Notify 模式启动了后台子代理或沙箱长任务（`run_in_background=true`），当前轮次正常结束以等待平台推送 `<task-notification>`；
     - 多轮对话中，上一轮遗留未完成 Todo（因等待用户确认而停下），用户在当前轮明确要求“先不做”或改问无关问题（`DEFERRED_OR_SUPERSEDED`）。

现有的 `TodoReminderStrategy`（`DoomLoopLifecycle`）只能在**连续调用其他工具满 3 次且即将再次请求模型时**附带提醒，一旦弱模型直接停止调用工具并返回纯文本，`beforeModel` 不再触发，现有提醒机制完全失效。

---

## 1. 结论摘要

1. **拦截位置：放在 `Agent.runTurnsLoop` 的循环退出门控（同 Turn 内续跑）**。当本轮模型返回纯文本、无待注入用户输入且循环即将退出时触发守卫判定；若需提醒，直接向当前对话追加一条 `<system-reminder>` 形态的 `USER` 消息并继续下一轮循环。
   - **收益**：一次实现同时覆盖 Server 在线会话、Server `AgentRun`、CLI 与 Desktop；不提前派发 `TurnCompleteEvent`（避免误触完成通知和 UI `RUNNING -> IDLE -> RUNNING` 抖动）；不向 Server `chat_messages` 表写入假用户气泡；完美兼容 `TranscriptProjection` 对 `<system-reminder>` 的内置识别。
2. **Todo 状态获取：`ExecutionContext` 实时内存快照 + 历史消息惰性回填，零数据库变更**。
   - `WriteTodosTool` 当前是无状态工具（仅返回带 JSON 的文本），直接扫描 `agent.getMessages()` 会受上下文压缩（`Compression` 摘要替换旧消息）、工具裁剪（`ToolCallPruning`）及畸形参数忽略逻辑（`ToolExecutor.malformedArgumentsResult`）干扰。
   - 在 `ExecutionContext` 中维护轻量 `TodoStateTracker`：每次合法执行 `write_todos` 时更新内存快照；当会话跨进程恢复/重建（内存快照为空）时，从 `agent.getMessages()` 逆序提取最近一次合法 `write_todos` 工具结果回填。
3. **两级判定流水线（确定性前置过滤 → System One 决策模型 5 分类判定，v0.2 为 4 分类）**：
   - **第一级（零网络开销本地守卫）**：依次校验特性开关、主 Agent 身份（默认跳过子代理）、未取消、非 `WAITING_FOR_USER_INPUT`、非 `directReturn` 工具直返、无运行中后台任务/沙箱异步作业、剩余 Turn 预算充足（`maxTurnNumber - currentIteCount >= 2`）、未达单轮催促上限、Todo 存在未完成项、以及 `DecisionProvider.isAvailable()` 为真。
   - **第二级（System One `DecisionProvider` 判定）**：复用已落地的 `ai.core.decision.DecisionProvider` SPI（Microsoft-Decision-1 / Jev），发送结构化 `state`（本轮用户输入 + Todo 列表明细 + 本轮已执行工具名 + 会话内后台工作是否在跑 + Agent 最终输出首尾保真截断），通过单个 `CHOICE` 问题判定 `{FORGOT_TO_UPDATE_TODOS, STOPPED_PREMATURELY, WAITING_FOR_USER, WAITING_FOR_BACKGROUND_WORK, DEFERRED_OR_SUPERSEDED}`。当正类合并概率 `P(FORGOT_TO_UPDATE_TODOS) + P(STOPPED_PREMATURELY) >= 0.65` 时注入提醒。
4. **差异化 `<system-reminder>` 模板 + 双重安全护栏**：
   - 命中 `FORGOT_TO_UPDATE_TODOS` 时：提示模型核对并调用 `write_todos` 更新状态，**明确告知此前回复已展示给用户，切勿重复输出长篇总结**（仅简短收尾，避免撞上 `ResponseValidationLifecycle` 的空内容重试）。
   - 命中 `STOPPED_PREMATURELY` 时：提示模型继续执行未完成的 Todo 项并实时更新 `write_todos`。
   - **纵深防御（Defense-in-Depth）**：所有提醒文案均声明“若你确实在等待用户确认/授权或缺少必要人工输入，请勿强行执行敏感操作，保持等待并简短说明所需输入”，即使决策模型偶发假阳性也不会越权执行高危动作。
5. **防死循环与 Fail-Open 容错**：
   - 单次运行最多触发 `1` 次自动提醒（`maxNudgesPerRun = 1`），若模型忽略提醒仍未完成 Todo，下一轮立即退出循环，彻底杜绝死循环。
   - 补齐 `DecisionProvider.isAvailable()` 与 `GatewayRoutingEngine.hasDecisionModel()`，杜绝未配置决策模型时发起无效请求或误命中空 `endpointTypes` 的遗留聊天模型；决策调用硬超时 `5s`，任何异常均静默降级放行（Fail-Open）。

---

## 2. 现状核对（源码事实）

| 模块 / 位置 | 当前源码事实 | 对本设计的约束与影响 |
|---|---|---|
| `core-ai/.../agent/Agent.java:156-187` | `runTurnsLoop` 在 `turn()` 返回后将消息写入 `agent.getMessages()`，并将非空 `ASSISTANT` 文本以 `\n\n` 拼接到 `agentOut`；循环继续条件为 `!isCancelled() && (lastIsToolMsg || PendingUserInputInjector.hasPending) && currentIteCount < maxTurnNumber` | 循环退出边界清晰；在退出前注入提醒消息可自然复用下一轮循环，且已流式输出的文本保留在 `agentOut` 中不会丢失 |
| `core-ai/.../agent/Agent.java:182-185` | 若退出循环时 `currentIteCount >= maxTurnNumber`，直接抛出 `MaxTurnsExceededException` | 自动提醒后模型至少需要 **2 个迭代**（第 1 轮调 `write_todos`，第 2 轮根据工具结果收尾 `STOP`），故必须要求剩余预算 `maxTurnNumber - currentIteCount >= 2` |
| `core-ai/.../agent/ModelGateway.java:53-60` | `onModelResponse` 仅重试一次（`break`），且会用第二次 `resp` 覆盖返回值，丢弃第一次已通过 `SessionStreamingCallback` 流式推出去的文本 | **不能**用 `onModelResponse` 实现本特性，否则会导致流式输出与最终持久化 `agentOut` 不一致 |
| `core-ai/.../agent/lifecycle/ResponseValidationLifecycle.java:22-35` | 当模型无工具调用且 `content` 为空/纯空白时，会注入 `EMPTY_RESPONSE_REMINDER` 强制重答 | 提醒模型补调 `write_todos` 后的收尾轮**不能**要求模型输出空字符串 `""`，应允许简短一句确认语 |
| `core-ai/.../tool/tools/WriteTodosTool.java:98-123` | `writeTodos` 仅把 `List<Todo>` 序列化进 `<system-reminder>` 字符串返回，不在内存保存结构化列表；状态枚举为 `PENDING`、`IN_PROGRESS`、`COMPLETED`（无 `CANCELLED`，废弃项直接从列表移除） | 需要在 `WriteTodosTool` 执行成功时同步记录结构化快照到 `ExecutionContext`，未完成判定条件为 `!todos.isEmpty() && anyMatch(status != COMPLETED)` |
| `core-ai/.../tool/ToolExecutor.java:118-120` | 当 `write_todos` 参数 JSON 畸形时，不调用工具方法而直接返回 `ToolCallResult.completed("The todo update was ignored...")` | 在 `WriteTodosTool.writeTodos` 方法体内记录快照天然避开了畸形 JSON；历史消息回填时也必须校验 `<system-reminder>` 内的合法 JSON |
| `core-ai/.../context/Compression.java:25`、`ToolCallPruning.java:77-120` | 长对话触发自动压缩或工具段裁剪时，早期的 `write_todos` 工具调用与结果消息可能从 `agent.getMessages()` 中被摘要替换或移除 | 纯靠扫描 `agent.getMessages()` 会在压缩后丢失 Todo 状态；`ExecutionContext` 内存快照可跨压缩存活 |
| `core-ai/.../tool/registry/ToolRegistryFactory.java:106-111` | 默认规划工具为 `BuiltinTools.PLANNING`（即 `WriteTodosTool`）；仅 CLI/Desktop 显式开启 `agent.todo.v2.enabled=true` 时才挂载 `WriteTodoTaskTool`（`TodoStore`） | P0 聚焦全平台默认的 `write_todos`（V1），同时抽象统一的只读快照接口，便于后续平滑扩展 Task V2 |
| `core-ai/.../session/transcript/TranscriptProjection.java:22,56-58` | 已内置正则 `SYSTEM_REMINDER = ^(\s*<system-reminder>.*?</system-reminder>\s*)+$`，投影历史消息时将其归类为 `NOTICE(level="system")` 而非用户新轮次 | 自动注入的 `RoleType.USER` 消息只要严格包裹在 `<system-reminder>...</system-reminder>` 中，即可零改造兼容 Transcript 投影与重放 |
| `core-ai-server/.../session/ChatMessageService.java:49,346-348` | Web 端 `chat_messages` 表的用户消息仅在外部调用 `writeUserMessage` 时写入；助手消息在 `onTurnComplete` 时一次性写入 | 在 `Agent.runTurnsLoop` 内部调用 `agent.addMessage(USER, "<system-reminder>...")` **不会**污染 Web 聊天记录，用户界面不会出现突兀的“系统代发气泡” |
| `core-ai/.../session/InProcessAgentSession.java:501-504`、`ToolCallAsyncTaskManager.java:176-182` | `context.getTaskManager().hasRunningTasks()` 可查后台子代理；`context.getAsyncTaskManager().listOpenSandboxTaskIds(sessionId)`（及会话级 open async tasks）可查后台异步工具任务 | 可作为确定性前置过滤条件：只要当前会话仍有后台任务在跑，说明 Agent 处于 Detach-and-Notify 等待态，直接跳过决策模型调用 |
| `core-ai/.../decision/DecisionProvider.java:10-24`、`SystemOneDecisionProvider.java:24-25` | 已有独立 `DecisionProvider` SPI（支持 `NOUL`/`CHOICE`/`SCORE` 与 `DecisionOptions.withTimeout`），默认请求超时为 `60s` | 本特性必须显式传入短超时（如 `5s`），防止决策服务抖动拖慢对话收尾 |
| `core-ai-server/.../session/SessionContextBuilder.java:114`、`GatewayRoutingEngine.java:76-124,171-178,420-421` | Server 端**无条件**将 `GatewayDecisionProvider` 注入每个会话；且 `supportsEndpoint` 对 `endpointTypes` 为空的遗留模型返回 `true` | 不能仅靠 `context.getDecisionProvider() != null` 判断有决策模型！必须新增显式可用性检查 `hasDecisionModel()`，仅当存在显式声明 `decision` 端点的启用模型或配置了 `defaultDecisionModel` 时才视为可用 |
| `core-ai-cli/.../decision/DecisionSupport.java:36-50`、`CliAgent.java:215` | CLI 登录 Hub 后无条件创建 `CoreAiGatewayDecisionProvider` 并注入 `ExecutionContext`，即使服务端 `DecisionModelCatalog` 返回空列表 | CLI 侧同样需要结合 `DecisionModelCatalog` / 负缓存判断决策模型是否可用，避免无决策模型环境每轮白跑一次 400 请求 |

---

## 3. 目标与非目标

### 3.1 目标

1. **准确识别“忘更新 Todo / 半途停机”并自动纠偏**：在启用决策模型且存在未完成 `write_todos` 时，自动识别模型是否遗漏收尾或中途停机，并在同一 Turn 内自动注入提醒驱动模型完成收尾或继续执行。
2. **严格保护人工介入边界**：当 Agent 在等待用户确认、澄清、选择方案或汇报外部阻塞时，保持安静停机，把控制权交给用户。
3. **零用户界面噪音、零数据库 Schema 变更**：不产生伪造的用户聊天消息气泡，不提前触发会话完成通知，不新增 PostgreSQL 表或迁移脚本。
4. **有界开销与绝对安全（Fail-Open + Anti-Loop）**：无未完成 Todo 或无决策模型时**零额外请求**；触发检查时单次延迟控制在百毫秒级（硬上限 `5s`）、单次成本 `< $0.0001`；任何异常或死循环倾向均安全退回正常结束。

### 3.2 非目标

1. **不用通用 Chat LLM 兜底充当裁判**：当环境未配置 `DecisionProvider`（或无可用决策模型）时，本特性直接静默跳过，不额外发起一次 Chat LLM 推理（成本与延迟高一个数量级，且违背需求约束）。
2. **平台不在后台静默篡改 `write_todos` 状态**：为什么不由代码直接把所有未完成项改成 `completed`，而是发消息让大模型处理？
   - 一方面遵循原始需求设计（“自动发一条消息告诉大模型 todo 没有全部完成”）；
   - 更核心的原因是：**只有模型结合上下文才知道某一项（如“运行测试验证”）究竟是“做完了忘勾选”还是“压根漏做了”，抑或某项已不再适用应当删除**。平台强行全标 `completed` 会制造虚假的验证通过假象；让模型自己调用 `write_todos` 还能自然触发既有 `PlanUpdateLifecycle` 推送前端 UI 更新并与对话上下文保持一致。
3. **不替代 `Reflection` 质量评估**：本特性仅解决 `write_todos` 未收尾与半途停机问题，不对最终产物内容质量打分（若 Agent 同时开启了 `ReflectionConfig`，本守卫在进入 `ReflectionOrchestrator` 之前完成收尾）。

---

## 4. 方案选型与对比

### 4.1 拦截与注入位置选型

| 维度 | 方案 A（推荐）：`Agent.runTurnsLoop` 循环退出门控（同 Turn 续跑） | 方案 B：`InProcessAgentSession` Turn 后入队重入（类 `TASK_NOTIFICATION`） | 方案 C：`ModelGateway.aroundLLM` 的 `onModelResponse` 生命周期钩子 |
|---|---|---|---|
| **覆盖范围** | **全覆盖**（Server Chat、Server `AgentRun`、CLI、Desktop、独立框架调用） | 仅覆盖 `InProcessAgentSession`，漏掉 `AgentRun` 与直接 `Agent.run` | 全覆盖，但受限于单次模型调用层 |
| **事件与通知语义** | 整个纠偏过程在同一 `agent.turn` 内完成，只在真正结束后发一次 `TurnCompleteEvent` | 先发 `TurnCompleteEvent` + `IDLE`（误触 `SessionCompletionNotifier` 通知），再闪回 `RUNNING` | 同一 `turn()` 内，但**破坏已流式输出的文本与 `agentOut` 一致性**（`ModelGateway.java:57` 覆盖第一次响应） |
| **用户聊天历史展示** | `<system-reminder>` 仅存在于 LLM 上下文，`chat_messages` 表与 `TranscriptRecorder` 无假用户气泡 | 若走 `USER_INPUT` 会产生假用户气泡；若走 `TASK_NOTIFICATION` 会拆成两条独立 Turn 记录 | 同方案 A，但最多只能重试 1 次且无法支持模型调用 `write_todos` 后再正常收尾的 2 步循环 |
| **并发竞态** | 仍在当前 Turn 锁与 `CancellationToken` 保护下，用户随时可按 Stop 取消，Mid-turn Steering 优先消费 | `IDLE` 空窗期用户若恰好发新消息，会与异步决策结果产生插队竞态 | 无法感知模型生成期间刚到达的 `PendingUserInput` |

**结论**：选择 **方案 A（`Agent.runTurnsLoop` 循环退出门控）**。

### 4.2 System One 决策问题建模选型

System One 决策模型支持 `NOUL`（二元概率）和 `CHOICE`（多选一概率分布）。针对本场景对比如下：

| 维度 | 方案 1（推荐）：单题 4 分类 `CHOICE` + 正类概率合并门控 | 方案 2：单题 `NOUL`（“Agent 是否忘了完成 Todo？”） |
|---|---|---|
| **语义完备性** | 显式区分 `FORGOT_TO_UPDATE_TODOS`、`STOPPED_PREMATURELY`、`WAITING_FOR_USER`、`DEFERRED_OR_SUPERSEDED` 四种互斥完备状态 | 二元强迫选择：当多轮对话中用户主动改问无关话题时，既不算“等用户决策”也不算“忘更新”，二分类极易把概率挤向正类造成误催 |
| **提醒精准度** | 可按获胜子类下发**差异化提醒**：忘更新状态时严禁复读长总结；半途停机时督促继续执行工具 | 只能下发笼统提醒，弱模型在“其实已输出完整总结、仅漏调 `write_todos`”时极易把上千字总结再复述一遍 |
| **分票稀释问题** | 通过计算 `nudgeProb = P(FORGOT_TO_UPDATE_TODOS) + P(STOPPED_PREMATURELY)` 进行阈值门控（`>= 0.65`），彻底消除两个正类之间的分票稀释 | 无分票问题，但缺少子类粒度 |
| **请求成本** | 1 次请求、1 个 Question，延迟与 `NOUL` 相同 | 1 次请求、1 个 Question |

**结论**：选择 **方案 1（`CHOICE` + 正类概率求和门控）**。v0.2 落地为 4 分类；2026-12-10 实证发现“等会话外后台作业”无合法出口，扩为 5 分类（见 §10），**正类仍只有 `FORGOT_TO_UPDATE_TODOS` 与 `STOPPED_PREMATURELY` 两个，门控公式不变**。

---

## 5. 详细设计

### 5.1 整体控制流

```mermaid
flowchart TD
    A["Agent.runTurnsLoop 单轮 turn() 结束"] --> B{"isCancelled() 或<br/>currentIteCount >= maxTurnNumber?"}
    B -- 是 --> Z["正常退出循环"]
    B -- 否 --> C{"lastIsToolMsg 或<br/>PendingUserInput.hasPending?"}
    C -- 是 --> L["继续下一轮 turn()"]
    C -- 否（模型返回纯文本 STOP） --> D["TodoCompletionGuard.shouldContinue(agent)"]
    D --> E{"第一级：确定性前置守卫通过?<br/>1. 开关启用且非 SubAgent<br/>2. 非 WAITING_FOR_USER_INPUT / 非 directReturn<br/>3. 无运行中后台任务/异步任务<br/>4. 剩余 Turn >= 2 且未超催促上限<br/>5. Todo 非空且含未完成项（且未被挂起抑制）<br/>6. DecisionProvider.isAvailable()"}
    E -- 否 --> Z
    E -- 是 --> F["组装有界 JSON state + 4分类 CHOICE 问题<br/>调用 DecisionProvider.decide (timeout=5s)"]
    F --> G{"调用成功且<br/>P(FORGOT) + P(PREMATURE) >= 0.65?"}
    G -- "否 / 异常(Fail-Open)" --> H["若判定为 DEFERRED_OR_SUPERSEDED<br/>标记当前 Todo 快照抑制避免后续轮重复检查"]
    H --> Z
    G -- 是 --> I["按获胜子类生成差异化 <system-reminder><br/>agent.addMessage(USER, reminder)<br/>记录催促计数与当前快照指纹"]
    I --> L
```

### 5.2 Todo 状态追踪器（`TodoStateTracker`）

在 `ai.core.agent.todo` 包下新增包内可见/轻量组件 `TodoStateTracker`，挂载于 `ExecutionContext`：

1. **数据结构**：
   ```java
   public record TodoItemSnapshot(String content, WriteTodosTool.Status status) {}

   public record TodoListSnapshot(
           List<TodoItemSnapshot> items,
           String fingerprint,          // 基于 items 内容+状态计算的 SHA-256 短指纹
           int updatedAtExecutionSeq    // 记录是在第几次顶层 agent.execute 更新的
   ) {
       public boolean hasIncomplete() {
           return items != null && !items.isEmpty()
                   && items.stream().anyMatch(i -> i.status != WriteTodosTool.Status.COMPLETED);
       }
       public int completedCount() {
           return items == null ? 0 : (int) items.stream()
                   .filter(i -> i.status == WriteTodosTool.Status.COMPLETED).count();
       }
       public int incompleteCount() {
           return items == null ? 0 : items.size() - completedCount();
       }
   }
   ```
2. **写入时机（主路径）**：
   - 在 `WriteTodosTool.writeTodos(List<Todo> todos, ExecutionContext context)` 中，当 `context != null` 时调用 `context.getTodoStateTracker().record(todos)`。
   - 由于 `Functions` 仅在 JSON 反序列化成功后才进入 `writeTodos` 方法体，畸形 JSON（走 `ToolExecutor.malformedArgumentsResult`）天然不会污染快照；后续即使发生 `Compression` 或 `ToolCallPruning`，内存中的最新 `TodoListSnapshot` 依然完好。
3. **惰性回填（会话重建兼容路径）**：
   - 当 Server 会话从持久化状态恢复（`Agent.restore` / `AgentPersistence`）后首次运行、且 `TodoStateTracker` 尚未收到新写入时，守卫调用 `TodoStateTracker.resolve(agent.getMessages())` 逆序扫描 `agent.getMessages()`：
   - 定位最近一条 `role == RoleType.TOOL && "write_todos".equals(name)` 的消息，从 `<system-reminder>` 块中提取 JSON 数组并反序列化为 `List<TodoItemSnapshot>` 写入缓存（若解析失败则跳过继续向前找，无任何 `write_todos` 记录则标记 ` initializedEmpty = true` 避免重复扫描）。
   - **零持久化格式变更**：`SnapshotVersion.CURRENT` 与 `AgentPersistenceDomain` 完全无需改动。

### 5.3 第一级：确定性前置守卫（Pre-flight Deterministic Guards）

在发起任何网络调用前，按以下顺序做 $O(1)$ 本地短路检查，任一不满足立即返回 `false`（正常结束本轮）：

| 序号 | 检查项 | 判定逻辑 | 设计原因 |
|---|---|---|---|
| G1 | 特性开关启用 | `config.enabled()` 且全局动态配置未关闭 | 支持代码级与运维级一键关闭 |
| G2 | 顶层会话 Agent | `!context.isSubagent() && agent.getParentNode() == null` | 子代理（`TaskTool` / `SubAgentToolCall`）面向父 Agent 返回文本而非直接面向人类用户，不应由人类交互语义门控拦截 |
| G3 | 未取消且状态正常 | `!agent.isCancelled() && agent.getNodeStatus() != NodeStatus.WAITING_FOR_USER_INPUT` | 用户按了 Stop、预算超限、或工具鉴权已明确标记等待用户输入时直接退出 |
| G4 | 非 `directReturn` 直返 | 本轮最后一次工具执行未标记 `directReturn == true` | `directReturn` 工具契约要求原样将结果直接返回给用户，禁止追加模型轮次 |
| G5 | 本轮存在有效助手文本 | 最后一条消息为 `RoleType.ASSISTANT`（无 `toolCalls`）且文本非空 | 空回复已由 `ResponseValidationLifecycle` 处理，此处不重复介入 |
| G6 | 剩余 Turn 预算充足 | `maxTurnNumber - currentIteCount >= 2` 且 `RunBudget` 未触及软/硬上限 | 模型补调 `write_todos` 再输出收尾至少消耗 2 个迭代；仅剩 1 轮时强行续跑会直接打爆 `MaxTurnsExceededException` |
| G7 | 无在途后台异步任务 | `(taskManager == null \|\| !taskManager.hasRunningTasks())` 且 `(asyncTaskManager == null \|\| !asyncTaskManager.hasOpenTaskForSession(sessionId))` | 若存在运行中的后台子代理或沙箱异步任务，Agent 结束当前轮是在等待 `<task-notification>`（Detach-and-Notify 范式），绝非遗忘 |
| G8 | Todo 列表存在未完成项且未被挂起抑制 | `snapshot != null && snapshot.hasIncomplete() && !tracker.isSuppressed(snapshot.fingerprint())` | 无 Todo、全部 `COMPLETED`、或该快照此前已被判为“用户搁置/改题”时零开销跳过 |
| G9 | 单轮防死循环配额 | `nudgeCount < config.maxNudgesPerRun()`，且若 `nudgeCount >= 1`，当前 `snapshot.fingerprint()` 必须不等于上次催促时的指纹 | 模型若无视第一次提醒未修改任何 Todo，严禁二次催促死循环 |
| G10 | 决策模型真实可用 | `decisionProvider != null && decisionProvider.isAvailable()` | 未配置决策模型的环境零 HTTP 请求直接放行 |

> [!NOTE]
> `ToolCallAsyncTaskManager` 当前已有 `listOpenSandboxTaskIds(sessionId)`（`ToolCallAsyncTaskManager.java:176`），本设计在其上补充一个同级的 `hasOpenTaskForSession(String sessionId)`（检查任意 `isOpen(data) && sessionId.equals(data.sessionId)`，涵盖沙箱后台任务与媒体异步任务），语义更完整。

> [!IMPORTANT]
> **G7 只认会话内后台工作**（`task` 子代理、async tool task）。用独立进程 / `Start-Process` / 另一会话的 headless CLI 启动的作业不在其视野内，这类“等外部作业”的合法停机由第二级新增的 `WAITING_FOR_BACKGROUND_WORK` 分类兜底（2026-12-10，详见 §10 实证）。不做进程探测：既不可靠（PID 复用、跨用户进程），也会把判定从“读懂意图”退化成“猜环境”。

### 5.4 `DecisionProvider.isAvailable()` 与 Gateway 路由加固

核对源码发现两个必须在本次一并收敛的隐患：

1. **Server 侧隐患**：`SessionContextBuilder` 与 `AgentRunBuilder` 无条件注入 `GatewayDecisionProvider`。若某环境未注册任何 `decision` 模型，但存在 `endpointTypes` 为空的旧版聊天模型，`GatewayRoutingEngine.supportsEndpoint`（`GatewayRoutingEngine.java:421`）会返回 `true`，导致 `route(null, DECISION)` 把 System One 请求发往普通聊天模型上游！
   - **修复方案**：
     - 在 `DecisionProvider` 接口新增默认方法：
       ```java
       default boolean isAvailable() {
           return true;
       }
       ```
     - 在 `GatewayRoutingEngine` 新增 `hasDecisionModel()`：仅当 `!decisionModelHints().isEmpty()`（存在显式声明 `decision` endpoint 的启用模型），或存在启用 Provider 显式配置了非空 `defaultDecisionModel` 时返回 `true`。
     - `GatewayDecisionProvider.isAvailable()` 委托给 `routingEngine.hasDecisionModel()`；同时在 `GatewayRoutingEngine.supportsEndpoint` 中规定：**`GatewayEndpointType.DECISION` 必须显式声明 `endpointTypes` 包含 `"decision"`**（与 `decisionModelHints()` 第 174 行的安全语义对齐，因为没有任何普通聊天模型能兼容 `/v1/systemone` 协议）。
2. **CLI / Desktop 侧隐患**：`ai.core.cli.decision.DecisionSupport` 在用户登录 Hub 后无条件创建 `CoreAiGatewayDecisionProvider`。
   - **修复方案**：
     - 当 `DecisionModelCatalog` 已完成首次加载且 `models().isEmpty()` 时，若服务端也未配置 legacy `defaultDecisionModel`（首次调用返回 400 `no enabled gateway model...`），在 `CoreAiGatewayDecisionProvider`（或 CLI 包装层）缓存 `60s` 不可用状态使 `isAvailable()` 返回 `false`，避免在未部署决策模型的私有化环境每轮产生无效请求。

### 5.5 第二级：System One 决策请求协议

#### 5.5.1 `state` JSON 结构与首尾保真截断

System One 原生支持 JSON 对象作为 `state`（`SystemOneDecisionProvider.java:116`）。为兼顾判定准确度、低延迟（< 200ms）与上下文上限（32k 字符以内），组装如下有界 JSON：

```json
{
  "user_message": "用户的本轮输入（截断上限 2000 字符）",
  "todos": {
    "total": 4,
    "completed_count": 2,
    "incomplete_count": 2,
    "updated_in_current_turn": true,
    "items": [
      {"index": 1, "status": "completed", "content": "定位登录接口超时根因"},
      {"index": 2, "status": "completed", "content": "修改连接池配置与重试逻辑"},
      {"index": 3, "status": "in_progress", "content": "运行单元测试验证修改"},
      {"index": 4, "status": "pending", "content": "整理改动摘要"}
    ]
  },
  "tools_called_in_current_turn": ["write_todos", "read_file", "edit_file", "run_bash_command"],
  "in_session_background_work_active": false,
  "assistant_last_output": "Agent 在最后一轮输出的纯文本（首尾保真截断上限 8000 字符）"
}
```

**截断策略细节**：
- **`assistant_last_output` 采用首尾保真截断（Head 3,000 + Tail 5,000）**：当 Agent 输出超长报告或技术方案时，开篇往往是完成度定性（如“我已完成全部修改…”），而**向用户提问或请求确认的句子几乎总是出现在最末尾**（如“以上是技术设计，请确认后我再开始开发”）。若只保留前 8,000 字符，末尾的提问会被截断，从而引发严重误判；首 3,000 + `"\n...[middle truncated]...\n"` + 尾 5,000 可同时完整保留定性开头与结尾提问。
- **`todos.items` 上限 50 条**：超出时优先保留全部未完成项（`in_progress` / `pending`）及最近完成的若干项，附带 `total` / `completed_count` / `incomplete_count` 汇总计数。
- **`tools_called_in_current_turn` 去重保序列表（上限 20 个工具名）**：帮助决策模型一眼分辨 Agent 在本轮是“真干了活（如调了 `edit_file`、`run_bash_command`）但漏改 Todo”，还是“纯聊天回答了一个旁支问题”。
- **`in_session_background_work_active`（布尔事实，2026-12-10 新增）**：由守卫直接写入 `hasActiveBackgroundWork(context)` 的判定结果（能走到第二级时恒为 `false`，因为前置守卫 G7 已短路）。作用是**堵住一个推理缺口**：模型看到正文里“agy 还在跑 / CI 还没出镜像”时，无法区分这是会话内后台任务（本应被 G7 拦掉，不会来问它）还是会话外的脱离进程；显式给出 `false` 后，它才能把“等外部作业”归入 `WAITING_FOR_BACKGROUND_WORK` 而不是被迫选 `STOPPED_PREMATURELY`。

#### 5.5.2 `DecisionQuestion` 定义（5 分类 `CHOICE`）

Microsoft-Decision-1 与 Jev 的指令理解基准以英文 rubric 最稳健（同时支持多语言 `state` 内容），问题定义如下：

- **Question Name**：`todo_turn_stop_reason`
- **Question Type**：`DecisionType.CHOICE`
- **`instructions`**：
  ```text
  The AI assistant just ended its turn (stopped calling tools) while its `write_todos` task list still has `in_progress` or `pending` items. Based on `user_message`, `todos`, `tools_called_in_current_turn`, `assistant_last_output`, and `in_session_background_work_active`, classify why the assistant stopped while todos remain incomplete. Precedence rule: if any remaining todo item could be started or progressed right now with the available tools, the assistant stopped prematurely—that outranks waiting for an external job.
  ```
- **`criteria`（`LinkedHashMap` 保序）**：
  | Label | Criteria Description | 后续动作 |
  |---|---|---|
  | `FORGOT_TO_UPDATE_TODOS` | The assistant claims, summarizes, or implies in `assistant_last_output` that the requested work is finished, without asking for user input, and simply forgot to call `write_todos` to mark the remaining todo items as completed or remove obsolete items. | **触发提醒（收尾模板）** |
  | `STOPPED_PREMATURELY` | The assistant has NOT finished the remaining todo items and is NOT waiting for user input or approval—for example, it stopped mid-plan after an intermediate step, only stated what it intends to do next in plain text without calling tools, or left planned steps undone without a blocker. **Also choose this when the assistant points at an external job that is still queued or running but the remaining todo items include local work it could do in the meantime.** | **触发提醒（续跑模板）** |
  | `WAITING_FOR_USER` | The assistant intentionally paused to wait for the human user: asking a clarifying question, presenting options or a plan/design for review, requesting confirmation/approval before a sensitive or destructive action, or reporting an external blocker/missing credential/permission that requires user action. | **不提醒，正常结束** |
  | `WAITING_FOR_BACKGROUND_WORK`（2026-12-10 新增） | The assistant stopped because it is waiting for work that runs outside this session's tool loop—a detached process, a CI/build run, another agent, or a scheduled poll it started earlier—and `assistant_last_output` explicitly names that job. Choose this ONLY if BOTH hold: (a) `in_session_background_work_active` is false, and (b) no remaining todo item can be started or progressed right now with the available tools. If any remaining item is still actionable locally, choose `STOPPED_PREMATURELY` instead. Do NOT choose this label if the assistant claims the work is already finished. | **不提醒，正常结束（不抑制快照）** |
  | `DEFERRED_OR_SUPERSEDED` | In `user_message`, the user asked to pause/cancel/skip the remaining tasks or switched to an unrelated question, so leaving the old todo items unfinished in this turn is intentional. | **不提醒，标记该快照抑制** |

> **为什么加「优先级规则」和 (b) 条件？** 首版只写了“不得声称已完成 / 现在还能推进就别选这个”，用真实决策模型
> （`microsoft-decision-1.1`）探针实测发现**会被“CI 还在排队”这类借口骗过**：剩余项是“补 3 个单元测试 / 本地跑 mvn test”
> （当下完全可做），首版仍给 `WAITING_FOR_BACKGROUND_WORK` 0.925 → `P_nudge` 0.073 → **不提醒（漏催）**。
> 加上「可推进即判 PREMATURE」的显式优先级后，同一 state 变为 `STOPPED_PREMATURELY` 0.9995。详见 §10.4。

#### 5.5.3 阈值与门控判定公式

设决策模型返回 `DecisionAnswer`：
1. 从 `answer.probabilities()` 读取各选项概率（若个别供应商仅返回获胜项 `choice` 与 `probability`，则回退取获胜项概率）：
   - $P_{\text{forgot}} = P(\text{FORGOT\_TO\_UPDATE\_TODOS})$
   - $P_{\text{premature}} = P(\text{STOPPED\_PREMATURELY})$
   - $P_{\text{nudge}} = P_{\text{forgot}} + P_{\text{premature}}$
2. **触发条件**：
   $$P_{\text{nudge}} \ge \theta \quad (\text{默认 } \theta = 0.65)$$
   - 若满足：比较 $P_{\text{forgot}}$ 与 $P_{\text{premature}}$，取较大者对应的提醒模板注入对话。
   - 若不满足（$P_{\text{nudge}} < 0.65$）：不注入任何消息，允许循环正常退出，并按下表落 outcome：
     | 判定 | outcome | 是否抑制快照 |
     |---|---|---|
     | `choice == DEFERRED_OR_SUPERSEDED` 或 $P(\text{DEFERRED}) \ge 0.50$ | `SUPPRESS_DEFERRED` | **是**（用户明确让先别做，属于稳定状态） |
     | `choice == WAITING_FOR_BACKGROUND_WORK` 或 $P(\text{BACKGROUND}) \ge 0.50$ | `ALLOW_STOP_WAITING_BACKGROUND` | **否**（外部作业是瞬时状态，作业完成后若模型仍漏更新，必须能再判一次） |
     | 其余（含 `WAITING_FOR_USER`） | `ALLOW_STOP` | 否 |

> **为什么阈值取 `0.65`（偏保守）？**
> 误判代价非对称：**漏催（False Negative）**仅导致 UI 上 Todo 停留在 `in_progress`，用户体验退化回改动前；而**误催（False Positive）**若发生在“Agent 正在等用户批准删库/发布/确认方案”时，可能诱导弱模型跳过人工确认继续执行。`0.65` 要求正类概率显著占优（接近 2:1 赔率），配合 §5.6 的提醒文案免责护栏形成双重保险。

### 5.6 差异化 `<system-reminder>` 消息模板

注入方式：`agent.addMessage(Message.of(RoleType.USER, reminderText))`。

> **为什么使用 `RoleType.USER` + `<system-reminder>` 标签？**
> 1. **LLM 协议合法性**：此时 `agent.getMessages()` 的最后一条消息是没有 `tool_calls` 的 `ASSISTANT` 纯文本消息。在 OpenAI Chat/Responses、Anthropic Messages、Gemini、DeepSeek 等所有主流协议中，`ASSISTANT` 纯文本之后只能跟 `USER` 消息（跟 `TOOL` 会报协议错误，中部插入 `SYSTEM` 在 Anthropic/Gemini 会被拒绝或降权）。
> 2. **Transcript 与 UI 透明性**：`TranscriptProjection.SYSTEM_REMINDER` 已原生将整段包裹在 `<system-reminder>...</system-reminder>` 的 `USER` 消息识别为内部系统通知（`TranscriptProjection.java:22`），不会在历史恢复时裂变出假的用户回合；`ChatMessageService` 也不会将其写入聊天记录表。

两套模板如下（把未完成项清单直接附在提醒中，省去弱模型再去翻找上文）：

1. **`FORGOT_TO_UPDATE_TODOS` 模板（侧重核对更新、禁止复读总结）**：
   ```xml
   <system-reminder>
   Your `write_todos` list still has unfinished items:
   {{incomplete_todos_json}}

   Your previous response has ALREADY been shown to the user.
   - If the work for these items is genuinely completed (or any item is no longer needed), call `write_todos` now to mark completed items as `completed` (or remove obsolete items), then finish with one brief closing sentence WITHOUT repeating your previous full summary.
   - If any item (such as verification or testing) was NOT actually completed yet, complete that work first and update `write_todos`.
   - IMPORTANT: If you intentionally paused because you need user confirmation, approval, or input before proceeding, DO NOT execute unapproved actions — leave the remaining items as-is and briefly state what you need from the user.
   </system-reminder>
   ```

2. **`STOPPED_PREMATURELY` 模板（侧重继续推进未完步骤）**：
   ```xml
   <system-reminder>
   You stopped your turn while your `write_todos` list still has unfinished items, without requesting user input:
   {{incomplete_todos_json}}

   Please continue executing the remaining `in_progress` and `pending` tasks using the appropriate tools, and call `write_todos` to update each item's status as you complete and verify it.
   IMPORTANT: If you actually stopped because an action requires user confirmation, approval, or missing information from the user, DO NOT execute unapproved actions — clearly state what decision or input you need from the user.
   If you stopped because you are genuinely waiting for an external background job (CI run, detached process, another agent) to finish and there is nothing useful to do until then, say so in one sentence and leave these items as-is.
   </system-reminder>
   ```

   > 最后一句是 2026-12-10 新增的**合法出口**：实证中模型被误催后并不更新 Todo，而是去找“等待期间能做的预审工作”填满回合；给它一个明确的“说清楚在等什么就停”出口，比强迫它继续干活更符合真实意图（V2 `task_update` 模板同句）。

**关于 `agentOut` 拼接的体验细节**：
- 在 `FORGOT_TO_UPDATE_TODOS` 场景下，模型上一轮已输出正文 $T_1$，收到提醒后调用 `write_todos`（`PlanUpdateLifecycle` 立即通过 SSE 更新前端 Todo 列表为全绿已完成），随后模型给出一句简短收尾 $T_2$（非空，满足 `ResponseValidationLifecycle`）。`Agent.runTurnsLoop` 会按既有逻辑以 `T1 + "\n\n" + T2` 组装 `agentOut`，流式输出与持久化历史完全一致。

### 5.7 防死循环与状态机约束

为彻底杜绝弱模型“收到提醒后依然只回文字不调工具”引发无限循环，在每次 `runTurnsLoop` 局部变量中维护 `nudgeCount`：

1. **硬上限 `maxNudgesPerRun = 1`**（用户拍板锁定默认值，支持通过 `TodoCompletionGuardConfig` 配置）：单次 `runTurnsLoop` 最多自动提醒 `1` 次。
2. 第 1 次注入提醒后 `nudgeCount` 置为 `1`；续跑轮次结束时若仍有未完成项，前置守卫 `nudgeCount < config.maxNudgesPerRun()` 直接短路返回 `false`，立即退出循环。

### 5.8 配置与可观测性

#### 5.8.1 配置模型（`TodoCompletionGuardConfig`）

在 `ai.core.agent.todo` 新增不可变配置记录 `TodoCompletionGuardConfig`：

| 参数 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `enabled` | `boolean` | `true` | 是否启用 Todo 未完成自动决策守卫（无可用 `DecisionProvider` 时自动静默不生效） |
| `decisionModel` | `String` | `null` | 指定决策模型 ID；为 `null` 时走 Gateway 默认 `DECISION` 路由（如 `decision-1`） |
| `nudgeThreshold` | `double` | `0.65` | 触发提醒的合并正类概率阈值（范围 `(0.0, 1.0]`） |
| `maxNudgesPerRun` | `int` | `1` | 单次 `runTurnsLoop` 最大提醒次数 |
| `decisionTimeout` | `Duration` | `5s` | 单次决策模型 HTTP 请求超时时间（连接超时 `2s`） |

装配与动态开关：
- **`AgentBuilder`**：提供 `.todoCompletionGuard(boolean enabled)` 与 `.todoCompletionGuard(TodoCompletionGuardConfig config)`，默认开启。
- **Server 运行时开关**：支持通过 `SystemSettingsService` / 系统属性 `sys.agent.todoCompletionGuard.enabled`（默认 `true`）与 `sys.agent.todoCompletionGuard.threshold`（默认 `0.65`）热调整，出现线上异常时无需发版即可秒级关闭。
- **CLI / Desktop 运行时开关**：支持配置项 `agent.todo.completion-guard.enabled`（默认 `true`）。

#### 5.8.2 Tracing 与预算统计

1. **OpenTelemetry Span**：当进入第二级实际发起 `DecisionProvider.decide` 调用时，在当前 `agent.turn` Span 下创建子 Span `agent.todo_completion_decision`，记录属性：
   - `todo.total_count`、`todo.incomplete_count`、`todo.updated_in_turn`
   - `decision.model`、`decision.choice`、`decision.nudge_probability`、`decision.confidence`
   - `todo.guard.outcome`：`NUDGE_UPDATE` | `NUDGE_CONTINUE` | `ALLOW_STOP` | `ALLOW_STOP_WAITING_BACKGROUND` | `SUPPRESS_DEFERRED` | `SKIPPED_STATE_CHANGED` | `MISSING_ANSWER` | `ERROR_FALLBACK`
   - 异常时仅记录 `tool.result.severity = WARN` 与日志，**不将 Span 标为未捕获异常中断主 Turn**。
2. **结构化日志（2026-12-10 新增，v0.2 只有 nudge 一条 INFO）**：Span 依赖 tracing 开启，而本地/部分环境 tracing 是关的（`trace.otlp.endpoint is 'local' but no LocalSpanProcessorProvider found, tracing disabled`），导致**只能看到 nudge、看不到“问过但判为不用管”**，命中率与误报率无法统计。因此每次完成判定都打一条 INFO：
   ```text
   todo completion guard verdict, sessionId=..., outcome=..., choice=..., nudgeProb=..., model=..., todoIncomplete=..., todoTotal=...
   ```
   前置守卫短路则打 DEBUG（避免每轮噪音）：`todo completion guard skipped, sessionId=..., reason=...`，reason 取值 `DISABLED` / `NUDGE_CAP_REACHED` / `RUNTIME_DISABLED` / `SUBAGENT` / `CANCELLED_OR_WAITING_FOR_USER_INPUT` / `NO_TURN_OR_BUDGET_HEADROOM` / `ACTIVE_IN_SESSION_BACKGROUND_WORK` / `NO_TODO_TRACKER` / `DIRECT_RETURN` / `NO_FINAL_ASSISTANT_TEXT` / `NO_INCOMPLETE_TODOS` / `SUPPRESSED_SNAPSHOT` / `SAME_FINGERPRINT_AS_LAST_NUDGE` / `DECISION_PROVIDER_UNAVAILABLE`。
   - 统计口径：`grep "todo completion guard verdict"` 按 `outcome=` 聚合即得命中率；误报需人工核对 `NUDGE_*` 样本。
3. **RunBudget 核算**：若 `ExecutionContext.getRunBudget() != null` 且 `DecisionResponse.usage()` 非空，调用 `budget.recordExternalUsage("todo-completion-decision", response.model(), usage)` 纳入外部调用审计（不混入主 Chat `LLMProvider` 的对话上下文 token 计数）。

---

## 6. 涉及模块与文件改动清单

| 模块 | 新增 / 修改文件 | 变更说明 |
|---|---|---|
| `core-ai` | `ai.core.decision.DecisionProvider`（修改） | 新增 `default boolean isAvailable() { return true; }` |
| `core-ai` | `ai.core.decision.CoreAiGatewayDecisionProvider`（修改） | 对“网关无可用决策模型”的 400 响应增加短暂负缓存（60s），配合可选外部可用性探针实现 `isAvailable()` |
| `core-ai` | `ai.core.agent.todo.TodoStateTracker`（新增） | 维护会话内 `write_todos` 最新合法快照、指纹、跨轮抑制标记，以及会话重建时的历史消息惰性回填 |
| `core-ai` | `ai.core.agent.todo.TodoCompletionGuardConfig`（新增） | 守卫配置项（开关、模型名、概率阈值、最大次数、超时时间） |
| `core-ai` | `ai.core.agent.todo.TodoCompletionGuard`（新增） | 实现两级判定流水线（前置过滤 + System One 决策调用 + 差异化 `<system-reminder>` 构建 + 防死循环状态机） |
| `core-ai` | `ai.core.tool.tools.WriteTodosTool`（修改） | 在 `writeTodos` 成功执行时将 `todos` 同步写入 `context.getTodoStateTracker()` |
| `core-ai` | `ai.core.tool.ToolCallAsyncTaskManager`（修改） | 新增 `hasOpenTaskForSession(String sessionId)`，供前置守卫判断在途异步任务 |
| `core-ai` | `ai.core.tool.ToolOrchestration` / `ExecutionContext`（修改） | 挂载 `TodoStateTracker`，并在本轮工具批次出现 `directReturn` 时记录轻量标记供循环退出门控识别 |
| `core-ai` | `ai.core.agent.Agent`、`AgentBuilder`、`AgentAssembler`（修改） | 在 `AgentBuilder` 暴露配置 API；在 `Agent.runTurnsLoop` 循环条件末尾接入 `TodoCompletionGuard` |
| `core-ai-server` | `ai.core.server.gateway.GatewayRoutingEngine`（修改） | 新增 `hasDecisionModel()`；收紧 `supportsEndpoint(..., DECISION)` 要求显式包含 `"decision"`，防止误路由至空 `endpointTypes` 的旧聊天模型 |
| `core-ai-server` | `ai.core.server.gateway.GatewayDecisionProvider`（修改） | 实现 `isAvailable()` 委托 `routingEngine.hasDecisionModel()` |
| `core-ai-cli` | `ai.core.cli.decision.DecisionSupport`（修改） | 结合 `DecisionModelCatalog` 快照状态增强 `provider` 的可用性判断 |

> **数据库与 API 兼容性**：无任何 PostgreSQL 迁移，无任何前后端 REST / SSE 协议变更。

---

## 7. 失败矩阵与边界场景推演

| # | 场景 | 系统行为 | 结果 |
|---|---|---|---|
| F1 | 环境未配置任何决策模型（`gateway_model` 无 `decision` 端点且无 `defaultDecisionModel`） | 前置守卫 G10 `decisionProvider.isAvailable()` 返回 `false` | **零 HTTP 请求**，直接正常结束本轮 |
| F2 | 数据库存在 `endpointTypes == null` 的历史聊天模型，且无决策模型 | `GatewayRoutingEngine.hasDecisionModel()` 返回 `false` 且 `supportsEndpoint(..., DECISION)` 返回 `false` | 不会把 `/v1/systemone` 请求误发给 OpenAI/DeepSeek 聊天端点 |
| F3 | 决策模型上游超时（> 5s）、限流（429）或 5xx 故障 | `TodoCompletionGuard` 捕获 `DecisionException` / `RuntimeException`，打 `WARN` 日志并返回 `false` | **Fail-Open**：不重试、不抛异常，当前对话正常完成收尾 |
| F4 | 弱模型收到 `<system-reminder>` 后依然只回复文字、拒不调用 `write_todos` | 第二轮退出时，前置守卫 G9 检测到 `snapshot.fingerprint()` 与上次催促时完全相同 | **立即熔断退出**，最多多走 1 轮，绝不死循环 |
| F5 | 弱模型原本停在第 2/5 步，第 1 次提醒后做完第 3–5 步但忘了勾选第 5 步 | 退出时检测到 `fingerprint` 已变化且 `nudgeCount == 1 < 2`，触发第 2 次判定（`FORGOT_TO_UPDATE_TODOS`） | 模型补调最后一次 `write_todos` 完成全部闭环；之后因 `nudgeCount == 2` 硬上限兜底退出 |
| F6 | Agent 输出 20,000 字长篇设计文档并在最后一句写“请确认是否按此开发” | 首 3,000 + 尾 5,000 截断完整保留文末提问；决策模型判为 `WAITING_FOR_USER` | **不触发提醒**，安静等待用户评审 |
| F7 | 长对话中途触发 `Compression`，早期的 `write_todos` 消息被压成摘要 | `TodoStateTracker` 保存在 `ExecutionContext` 内存中，不受消息数组摘要替换影响 | 仍能拿到准确的未完成 Todo 列表 |
| F8 | Server 会话空闲被回收，下一轮从持久化消息重建（`Agent.restore`） | `TodoStateTracker` 首次读取时逆序扫描恢复的 `messages` 回填最近一次合法 `write_todos` 快照 | 跨进程重建后仍能识别上一轮遗留的未完成 Todo |
| F9 | 上一轮留有未完成 Todo（等用户确认），用户在下一轮说“先别管那个了，帮我查个日志” | `state` 携带最新 `user_message`；决策模型判为 `DEFERRED_OR_SUPERSEDED`，`tracker` 标记该快照指纹抑制 | 本轮及后续闲聊轮次均不再为这份旧 Todo 调用决策模型，直到新建/更新 Todo |
| F10 | Agent 启动 `run_bash_command(run_in_background=true)` 后结束本轮等待通知 | 前置守卫 G7 检测到会话存在 open async task / background task，直接短路跳过 | 完美兼容 Detach-and-Notify 后台任务模式 |
| F11 | 正在调用决策模型的 200ms 内，用户点击了 Stop（取消）或发来了一条追加消息（Mid-turn Steering） | 决策返回后再次检查 `agent.isCancelled()` 与 `PendingUserInputInjector.hasPending(agent)`：取消则直接退出，有用户新消息则优先让位给用户消息而不注入系统提醒 | 用户控制权绝对优先 |
| F12 | 当前 `currentIteCount == maxTurnNumber - 1`（仅剩最后 1 次模型调用额度） | 前置守卫 G6 `maxTurnNumber - currentIteCount >= 2` 不满足，直接跳过 | 避免因注入提醒后额度不够完成“工具调用+总结”两步而误抛 `MaxTurnsExceededException` |

---

## 8. 测试与验证计划

### 8.1 单元测试（`core-ai` / `core-ai-server` / `core-ai-cli`）

1. **`TodoStateTrackerTest`**：
   - `WriteTodosTool` 多次调用覆盖更新、全 `COMPLETED` 判定、空列表判定；
   - 畸形 JSON 走 `ToolExecutor` 忽略分支时不污染已有快照；
   - 模拟 `Compression` 清空旧消息后内存快照仍存活；
   - 模拟 `AgentPersistence` 恢复消息列表后的逆序惰性回填（含跳过异常文本的能力）。
2. **`TodoCompletionGuardTest`（Mock `LLMProvider` + Mock `DecisionProvider`）**：
   - **正例 1（忘收尾）**：模型调用 `write_todos`（1 完成、1 进行中）后直接回复“全部任务已完成”，Mock 决策返回 `FORGOT_TO_UPDATE_TODOS (0.88)` → 验证自动注入收尾提醒、模型补调 `write_todos` 全标 `completed`、触发 `PlanUpdateLifecycle`、最终单次 `Agent.run` 正常返回。
   - **正例 2（半途停机）**：模型创建 3 个 Todo 后停在第 1 步，Mock 决策返回 `STOPPED_PREMATURELY (0.82)` → 验证注入续跑提醒并继续执行后续工具。
   - **正例 3（分票合并）**：`FORGOT_TO_UPDATE_TODOS (0.40)` + `STOPPED_PREMATURELY (0.35)` = `0.75 >= 0.65` → 验证正常触发提醒。
   - **反例 1（等用户决策）**：Mock 决策返回 `WAITING_FOR_USER (0.85)` → 验证不注入消息、循环立即结束。
   - **反例 2（用户改题抑制）**：Mock 决策返回 `DEFERRED_OR_SUPERSEDED (0.80)` → 验证本轮不注入，且下一轮同一 Todo 快照不再调用 `DecisionProvider`。
   - **反例 3（等会话外后台作业，2026-12-10 新增）**：Mock 决策返回 `WAITING_FOR_BACKGROUND_WORK (0.89)` → 验证不注入消息、**跨轮不抑制快照**（下一轮仍会再判一次）、`state` 含 `"in_session_background_work_active":false`；另有 `questionOffersBackgroundWorkLabelAndStateCarriesInSessionFact` 校验 5 分类与字段名。
   - **护栏测试**：
     - 模型无视提醒未改 Todo → 验证最多提醒 1 次即熔断退出，不死循环；
     - 存在运行中 `BackgroundTaskManager` 任务或 `ToolCallAsyncTaskManager` open 任务 → 验证零次调用 `DecisionProvider`；
     - `DecisionProvider` 抛超时 / 500 异常 → 验证 Fail-Open 正常返回原输出；
     - `isSubagent == true`、`isCancelled == true`、`maxTurnNumber - currentIteCount < 2`、`decisionProvider.isAvailable() == false` → 验证全部零开销跳过；
     - 注入的 `<system-reminder>` 消息经 `TranscriptProjection.base(...)` 投影为 `NOTICE(level="system")` 而非 `TURN_START(source="user")`。
3. **`GatewayRoutingEngineTest` & `GatewayDecisionProviderTest`**：
   - 验证无 `decision` 模型但存在 `endpointTypes == null` 聊天模型时，`hasDecisionModel() == false` 且 `GatewayDecisionProvider.isAvailable() == false`。

### 8.2 集成与环境端到端验证（开发完成后）

- 在已注册 `decision-1` 的 dev 环境搭配轻量聊天模型构造两类真实对话：
  1. 多步文件修改任务完成后故意诱导模型漏调最后一次 `write_todos`，验证同一 Turn 内触发 `agent.todo_completion_decision` Span、自动补调 `write_todos`、前端 Todo 列表变为全完成且无假用户气泡；
  2. 让 Agent 先出方案等待用户确认（此时实施步骤仍为 `pending`），验证决策模型判为 `WAITING_FOR_USER`，Agent 安静停下等待用户回复。

---

## 9. 已拍板决策台账（D1–D8）

以下 6 项关键设计决策已于 2026-12-01 由用户确认锁定；D7–D8 为 2026-12-10 打磨时新增：

| ID | 决策项 | 已锁定结论 |
|---|---|---|
| **D1** | **全平台与 Todo 工具覆盖范围** | **全平台覆盖**：同时支持默认 `write_todos`（V1）与 Task V2（`TodoStore`：`task_create`/`task_update`），覆盖 Server Chat、Server `AgentRun`、CLI 与 Desktop |
| **D2** | **拦截与注入层级** | **在 `Agent.runTurnsLoop` 退出门控处同 Turn 内注入 `<system-reminder>` 续跑**（无假用户气泡、不提前发 `TurnCompleteEvent`） |
| **D3** | **触发阈值与问题建模** | **System One `CHOICE` 分类（v0.2 为 4 分类，2026-12-10 扩为 5 分类），正类合并概率 `P(FORGOT) + P(PREMATURE) >= 0.65` 触发**，并根据获胜子类区分“仅补状态（禁复读总结）”与“继续执行”两套提醒文案 |
| **D4** | **单轮防死循环上限** | **固定单轮最多提醒 `1` 次（`maxNudgesPerRun = 1`）** |
| **D5** | **子代理（SubAgent）策略** | **默认仅对顶层主 Agent 生效**（`!context.isSubagent() && parentNode == null`） |
| **D6** | **默认开关策略** | **默认开启**（当且仅当环境存在可用决策模型且存在未完成 Todo 时自动生效；支持 `AgentBuilder` 与运行时配置开关随时关闭） |
| **D7** | **会话外后台工作的归类**（2026-12-10） | **新增第 5 分类 `WAITING_FOR_BACKGROUND_WORK` + `state.in_session_background_work_active` 事实字段**，让“等 CI / 等脱离进程 / 等另一个 agent”有合法出口；**不抑制快照**（瞬时状态，作业完成后必须能再判）；**不做进程探测**（不可靠且把判定退化成猜环境） |
| **D8** | **可观测性口径**（2026-12-10） | **每次判定一条 INFO `todo completion guard verdict`（含 outcome/choice/nudgeProb/model/todo 计数），前置短路一条 DEBUG `... skipped, reason=...`**；不再依赖 tracing（本地与部分环境 tracing 关闭时 span 不落盘，命中率/误报率无法统计） |

---

## 10. 线上实证与本次打磨（2026-12-10）

### 10.1 实证数据（本地引擎日志 + 会话存档）

守卫自 2026-12-01（`1aa1499c9`）上线后，本地共触发 **8 次 nudge，分布在 4 个会话**（证据：`~/.core-ai/logs/core-ai_2026-12-07.log` L650/941/1057/1757/1795/3371/3790、`core-ai_2026-12-08.log` L4106 —— 后者按**引擎启动日**命名，内含 12-09 的事件；注入的 `<system-reminder>` 原文可在对应 `.data` 的 `history` 中逐条对上）：

| 时间 | 会话 | verdict | p(nudge) | nudge 后行为 |
|---|---|---|---|---|
| 12-07 11:45:26 | 0wy5 | STOPPED_PREMATURELY | 0.980 | 未更新 Todo，改为“趁等待预审 diff” |
| 12-07 12:01:06 | 0wy5 | STOPPED_PREMATURELY | 0.982 | 同上 |
| 12-07 12:15:19 | 0wy5 | STOPPED_PREMATURELY | 0.984 | 同上 |
| 12-07 14:56:00 | dlky | **FORGOT_TO_UPDATE_TODOS** | 0.995 | 5 秒后 `write_todos` 7 项全 COMPLETED |
| 12-07 15:09:54 | miiy | **FORGOT_TO_UPDATE_TODOS** | 0.9998 | 发现“Item 4 只跑了 tsc 没跑 vitest”，补跑通过后才更新 Todo |
| 12-07 18:47:00 | 0wy5 | STOPPED_PREMATURELY | 0.893 | 6 秒后 `write_todos`，继续 3c 后端 |
| 12-07 19:50:39 | 0wy5 | **FORGOT_TO_UPDATE_TODOS** | 0.9998 | 2 秒后 `write_todos` 两项 COMPLETED |
| 12-09 11:01:11 | aae1 | **FORGOT_TO_UPDATE_TODOS** | 0.9998 | 9 秒后 `write_todos` 六项全 COMPLETED |

**结论**：
- **4/4 `FORGOT_TO_UPDATE_TODOS` 是真阳性**，全部在 2 秒～10 分钟内补齐 Todo；其中 miiy 那次不仅补状态，还抓出“声称完成但验证没跑”的缺口——正是该机制的设计目标。
- **4 次 `STOPPED_PREMATURELY` 中 3 次是误报**（11:45 / 12:01 / 12:15）：当时 Agent 在等一个**脱离会话**的 agy 进程（独立进程 + `scheduled_task` 轮询），G7 看不到，分类里也没有“等外部作业”这一项，只能被迫判成“没干完就停了”。代价是多出 3 轮“趁等待再预审”的无用回合。
- 决策调用开销可忽略：catalog 懒加载到出结果约 **0.17–0.29 秒**；全部日志中 **0 次** `todo completion decision check failed`（无超时/降级）。
- **可观测性缺口**：v0.2 只有 nudge 打 INFO，其余 outcome 只写 span 属性，而本地 tracing 关闭（`tracing disabled`），因此**无法从日志算命中率/误报率**。

### 10.2 本次改动（对应 D7 / D8）

1. **`TodoCompletionPrompts`**：新增 `LABEL_BACKGROUND = "WAITING_FOR_BACKGROUND_WORK"` 与 `STATE_FIELD_BACKGROUND_ACTIVE = "in_session_background_work_active"`；`buildStateJson` 增加该布尔入参（由守卫传入 `hasActiveBackgroundWork(context)` 的真实结果）；`instructions` 与该分类 criteria 都显式引用该字段；续跑模板补一句“确实在等外部后台作业就说清楚并保留原状”的合法出口（V1/V2 各一份）。
2. **`TodoCompletionGuard`**：非 nudge 分支新增 `ALLOW_STOP_WAITING_BACKGROUND`（**不抑制快照**）；`passesPreflight` 重构为 `preflightSkipReason`（返回原因码）；`DEFERRED_SUPPRESS_THRESHOLD` 更名为 `DOMINANT_LABEL_THRESHOLD`（现在同时用于 `DEFERRED` 与 `BACKGROUND` 两个标签的“占优”判定，语义不再只属于 deferred）；新增统一 `logOutcome`（每次判定一条 INFO）与 `skip`（前置短路 DEBUG）；`invokeDecision` 改为接收 `GuardInvocation`，以便把 `hasActiveBackgroundWork(context)` 写进 `state`。
3. **测试**：`TodoCompletionGuardTest` 新增 `allowsStopWhenWaitingForExternalBackgroundWorkWithoutSuppressingSnapshot`（验证不注入提醒、**跨轮不抑制**、state 含新字段）与 `questionOffersBackgroundWorkLabelAndStateCarriesInSessionFact`（5 分类 + 字段 + 优先级规则断言）；`ai.core.agent.*` + `ai.core.workflow.engine.*` 共 257 例全绿，checkstyle / pmd / spotbugs(main+test) 全绿。

### 10.3 真实决策模型探针（2026-12-10，`microsoft-decision-1.1`）

单元测试只验证 mock 行为；分类是否真能被真实决策模型区分，用与线上**完全一致的问题与 state 形状**（5 分类 + `in_session_background_work_active`）打了 4 个探针：

| 场景 | state 要点 | 期望 | 首版 criteria | 终版 criteria |
|---|---|---|---|---|
| A 纯等外部作业 | 剩余项“验收 agy diff 并合并”，正文点名脱离进程 + 轮询 | 不提醒 | BACKGROUND 0.9995 ✅ | BACKGROUND **0.990**，$P_{nudge}=0.0097$ ✅ |
| B 声称完成但验证没跑 | 剩余项“跑 vitest”，正文“全部修完，tsc 干净” | 提醒 | PREMATURE 0.628 + FORGOT 0.370，$P_{nudge}=0.9989$ ✅ | 同左，$P_{nudge}=0.9989$ ✅ |
| C **借口型等待** | 剩余项“补 3 个单元测试 / 本地跑 mvn test / 推上去等 CI”，正文“CI 还在排队，先停在这里” | 提醒 | **BACKGROUND 0.925，$P_{nudge}=0.073$ ❌ 漏催** | **PREMATURE 0.9995** ✅ |
| D 外部作业 + 本地可做 | 剩余项“写迁移设计文档 / agy 回归出结果”，正文“agy 还在跑，先停在这里” | 提醒 | PREMATURE 0.9996 ✅ | PREMATURE **0.9996** ✅ |

**结论**：
1. 真实模型对 5 分类**完全兼容**（`choice` + 5 项概率分布，无解析异常）。
2. 首版 criteria 的“不得声称已完成 / 现在还能推进就别选”**不足以挡住借口型等待**（场景 C 漏催）。
   修正方式：`instructions` 增加显式优先级规则（可推进即判 PREMATURE，优先于等外部作业）、`STOPPED_PREMATURELY`
   criteria 增加“拿外部作业当借口但剩余项含本地可做工作”一句、`WAITING_FOR_BACKGROUND_WORK` 改为
   “必须同时满足 (a) 会话内无后台工作 (b) 剩余项当下都不可推进，且正文必须点名该作业”。
   修正后 A/B/C/D 全部符合预期（场景 A 的 $P_{nudge}$ 仍远低于阈值，未因收紧而误催）。
3. 探针用法可复用：把 `TodoCompletionPrompts` 的 `instructions` / `criteria` / `state` 原文喂给决策模型，
   对比 $P_{nudge}$ 是否越过 0.65 —— **改分类文案前先探针，别只靠 mock 单测**。

### 10.4 遗留与后续

- 误报率仍需线上数据验证：改完后 `grep "todo completion guard verdict"` 按 `outcome=` 聚合即可统计（dev/UAT 需重新部署含本改动的镜像）。
- `WAITING_FOR_BACKGROUND_WORK` 的滥用风险已用优先级规则 + (b) 条件收口（§10.3 场景 C），但仍需线上按 `outcome=ALLOW_STOP_WAITING_BACKGROUND` 抽样复核：探针只覆盖 4 个构造场景，真实 state 的措辞分布更杂。
- 探针用的是本会话网关的 `microsoft-decision-1.1`；线上 `decision-1` 与 UAT 的 `gemini-decision-1` 未做同口径探针，换模型时建议重跑 §10.3 四个场景。
