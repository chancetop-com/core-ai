# Agent 生命周期事件订阅 Tech Design：双模型盲比记录

| 项 | 内容 |
|---|---|
| 日期 | 2026-12-21 |
| 对比对象 A（主稿） | `docs/cn/design-agent-event-subscription.md`（v0.1，主 agent 撰写，提交 `81d5cb844`；1134 行 / 约 96.7 KB） |
| 对比对象 B（agy 稿） | `docs/cn/design-agent-event-subscription-agy-carbon.md`（DRAFT v0.1，agy 独立撰写；1642 行 / 214,516 字节） |
| agy 实际模型 | `gemini-4-carbon-high`（启动前 `/usage`：Gemini 池周额度 70%、5 小时 89%） |
| agy 运行记录 | 11:22:51 启动，11:48:38 完成；`exit=0`，耗时 1547s（约 25m47s）；日志 8,047 字节，正文核对确有产出；会话库 `8dc6c567-…` 178 步 |
| 盲比隔离 | 主稿已移到 `%TEMP%\agy-compare-hidden-20261221`，本地 commit 临时回退（HEAD 回到 `origin/master 016935e0e`），知识库中本次设计内容一并回退；agy 的 brief 只含用户原文 + 五步工作流要求，不含主稿任何方案信息；围栏只允许写它自己的目标文档 |
| 恢复情况 | 原稿、原 commit（`81d5cb844`）、5 个知识库文件均按备份原样恢复（哈希比对一致）；agy 稿保留在工作区，未提交 |
| 说明 | 本记录是 AI 对比分析，不构成用户批准；两份文档都仍是 DRAFT |

> 工作区里有 3 个 Java 文件和 3 个测试/前端文件处于 modified（gateway / replay / trace 相关），是其它并发会话的改动，与本次任务无关；agy 过程库显示它只读了其中个别参考文件，没有写它们。本次未触碰这些文件。

## 1. 结论摘要

1. **两份设计在同一架构家族内独立收敛**：都选「core-ai 底层放纯 Java 事件信封 / 订阅 / 匹配 / 触发 SPI + server 用 PostgreSQL 分表持久化 + 独立 Delivery Outbox + 复用 `PgCommandQueue` 新增专用非抢占触发命令 + 至少一次投递 + 消费端幂等」，都否决了内存总线、纯轮询、外部 Kafka/Temporal 为主路径，都把流式 token 片段排除在可订阅事件之外。
2. **agy 稿在调研广度、第一性原理推导、事件分类学、防循环/防提示注入、以及会话 Task Run 接入的具体坑位上更胜一筹**；它写出了 `WAITING_FOR_INPUT` 这类高价值事件、Prompt Infection 与转义、活跃环检测 + 关联链总次数熔断、以及服务端 TaskRun 激活的三个真实陷阱（沙箱异步任务未被 `hasDeferredWork` 覆盖、空闲卸载会误发 `interrupted`、重建后 `runGeneration` 归零碰撞）。
3. **主稿在工程严密性与首期交付风险控制上更强**：枚举了 `AgentRun` 全部 9 处终态写入点并设编译期防绕过；显式处理了 core-ng「不支持嵌套事务」；同事务落状态+事件（强一致）而不是两段事务+新 Reaper；P0 只做 `AgentRun` + 两类 sink 的闭环，不提前锁定入口契约。
4. **主稿需要修一处真缺陷、合入若干 agy 优点**：主稿 §5.7.1/§5.7.3 的示例 SQL 里写了 `'PENDING'`、`'ACTIVE'` 等单引号字面量——core-ng `QueryInspector.validateSQL` 在运行期会直接拒掉含单引号的 SQL（`d:\core-ng-project\...\QueryInspector.java:70-71`），必须改成 `?` 参数 / `make_interval`；此外建议合入 agy 的 `WAITING_FOR_INPUT` 等事件类型、提示注入转义、活跃环检测与关联链预算、会话 Task Run 激活的坑位清单、Span Link、`matched_immediately` 即时回放体验。
5. **agy 稿有 1 处实质性事实错误、若干行号漂移和少量自报不一致**：把 `SessionCommandQueue` 的优先级写反（照抄了注释：代码实际是 `TASK_NOTIFICATION(0)` 在 `USER_INPUT(1)` 之前出队）；抽查约 15 个 `file:line` 约一半偏移 2–25 行；最终回复自称「14 项决策台账 D-01–D-14」，文内实际只有 `D-01`–`D-12`（验收用例 16 条，自报 15 项）。
6. **推荐**：以主稿为基线出 v0.2，按 §6 清单定向合入 agy 优点，不整篇替换；需要用户拍板的第一件事是「P0 是否要把会话/A2A 目标（需激活 server TaskRunCoordinator）也纳入」——这是两份稿最大的范围分歧。

## 2. 两份文档的一句话主张

| | 主稿（A） | agy 稿（B，carbon-high） |
|---|---|---|
| 推荐方案 | 方案 D：事件日志 + 订阅 + 投递 Outbox 三张独立表；`AgentRunLifecycleTransitions` 唯一状态转换入口同事务写事件；subject 级 advisory xact lock + 每 subject `subject_seq`；1s 周期 matcher/dispatcher | 方案 E：Event Store（流头表 `agent_event_streams` + `agent_lifecycle_events`）与 Subscription Store（`agent_event_subscriptions` + `agent_subscription_deliveries`）四表分离；流头行锁（`FOR UPDATE`）线性化发布与订阅；发布事务内即时匹配 + 订阅事务内历史回放；复用 `PgCommandQueue` 新命令 `AGENT_EVENT_TRIGGER` |
| v1 订阅目标（subject） | `agent.run`（`AgentRun`）；会话 Task Run 明确列为 P1，因为 server 当前 0 处 `openRoot`、无 `TaskRunObserver` | 两类都在 P0：有状态 `InProcessAgentSession` 的 `SESSION_TASK_RUN`（需在 4 个入口补 `openRoot` 并挂 observer）与无状态 `STATELESS_AGENT_RUN` |
| 订阅方（sink） | P0 两类都交付：`SESSION`（会话续跑回合）与 `AGENT`（新建带幂等键的 `AgentRun`） | P0 只锁定「唤醒发起订阅的主 Agent 自身会话」`SESSION_CONTINUATION`；`AGENT_DEFINITION_RUN` 预留表结构、P1 解锁 |
| 入口 | 不锁定；P0 只交付内部 service/SPI + 最小测试入口，模型工具/HTTP/A2A 适配器等 Q1 | 直接给出完整契约：4 个 core 内置工具（`subscribe_agent_event` / `unsubscribe_agent_event` / `list_agent_subscriptions` / `emit_agent_milestone`）、`core-ai-api` WebService + `@Property` mirror 枚举、`AgentHubRunRequest` 附带订阅字段 |
| 事件目录 | 开放字符串类型 + 版本；v1 只有 `agent.run.started` / `agent.run.ended` | 封闭 Java 枚举 8 类：`RUN_STARTED / STATE_CHANGED / WAITING_FOR_INPUT / STEP_COMPLETED / TOOL_FAILED / CUSTOM_MILESTONE / RUN_CANCEL_REQUESTED / RUN_ENDED`；编译期排除 18 种 `EventType` 里的流式帧 |
| 防循环 | 自订阅拒绝（AGENT 对自身 run）、`causation_depth`（由 delivery→run 反查推导）上限 8、每 owner 活跃订阅 ≤100、P0 仅 ONCE | 自订阅拒绝 + 活跃有向订阅图环检测（最多 8 层）+ `causal_depth` ≤4 + 单 `root_correlation_id` 累计触发 ≤16 + 每会话活跃订阅 ≤32；`event_trigger_active` / 深度注入信封 |
| 待拍板 | Q1–Q7（入口、ONCE、sink 范围、是否默认全量记事件、子 agent 订阅、TriggerType/列命名、P1 优先级） | Q-01–Q-06（接收方范围、到期是否提醒、真人输入优先级、因果阈值、保留期、是否加 `invoke_agent_async` 工具） |

## 3. 共识（两份独立设计一致同意的决策）

| 主题 | 一致结论 |
|---|---|
| 需求重写 | 原文三处指代歧义都要显式消歧；都需要三元解耦（subject / 创建者或 owner / subscriber），主场景是 A 调 B、B 结束唤醒 A |
| 为什么必须分开持久化 | 事件不可变 append-only、订阅有状态可取消、一对多扇出、迟到订阅要回放；事件写成功≠订阅存在 |
| 发布方 | 运行时确定性发布，不能靠目标 LLM 调 `emit_done`；「结束」不是单次 `TurnCompleteEvent`，`TaskRunEnded` 才是含后台工作与续跑的聚合终态 |
| 不可持久订阅的 | `TEXT_CHUNK` / `REASONING_CHUNK` 等流式片段明确排除 |
| 不发流控意外 | 不阻塞执行线程等事件（server 10 线程池 + `WaitCapability.DISABLED`）；触发必须是事后新执行 |
| 存储与匹配 | PostgreSQL 单库；事件与订阅物理分表；独立 delivery outbox；`SKIP LOCKED` + lease 领取；`UNIQUE(subscription_id, event_id)` |
| 触发通道 | 复用 `messaging.commands` + 新增 `CommandType.AGENT_EVENT_TRIGGER`；**不能**复用 `SEND_MESSAGE`（会 steer、会写伪 user 气泡），**不能**复用 `TASK_NOTIFICATION`（绑死 `AsyncToolTaskService`） |
| 投递语义 | at-least-once + 消费端按 `delivery_id` 幂等 CAS；不承诺端到端 exactly-once；已开始 LLM 续跑的回合崩溃后不自动重跑（防外部副作用重复） |
| 身份与权限 | 订阅方 owner-scoped；触发用订阅方自己的身份/配额，不继承目标权限；目标输出是有界不可信数据 |
| 范围克制 | v1 不做外部 Kafka/Temporal 依赖；不做任意表达式过滤；静态 DAG 仍归 Workflow 引擎；同步短调用继续用既有 subagent / 同步等待；保留既有 desktop watch、后台任务通知、`SessionCompletionNotifier` 行为 |

## 4. 关键分歧与评析

| 维度 | 主稿（A） | agy 稿（B） | 评析 / 倾向 |
|---|---|---|---|
| **P0 订阅目标** | 仅 `AgentRun`；会话 Task Run 归 P1（需先补 server `openRoot`/observer） | 两类都进 P0：改造 `InProcessCommandHandler.handleSendMessage`、`ServerA2AService.createTask` 等入口调 `openRoot`，并挂 `ServerSessionLifecycleBridge` | B 更贴合「主 agent 调一个 agent」最可能走的 A2A / hub 会话路径；A 的首期更小、风险更低。**这是最需要用户拍板的范围题**：若主用例是会话型调用，只交 `AgentRun` 可能打不中；若坚持小步快跑，先 `AgentRun` 再 P1 会话 |
| **事件列表** | 开放类型 + 版本，v1 只有 started / ended（可叠加 outcome 过滤） | 8 类封闭枚举，含 `WAITING_FOR_INPUT`、`CUSTOM_MILESTONE`、`TOOL_FAILED` 等 | B 的目录对「任意生命周期事件」更有说服力，尤其 `WAITING_FOR_INPUT`（目标卡在待输入时唤醒编排方）；A 的开放字符串更易扩展。**合入 B 的事件类型，保留 A 的开放契约**（枚举常量 + 允许前缀通配，新增类型不改表） |
| **存储结构** | 3 张表（events / subscriptions / deliveries）+ `agent_runs.idempotency_key` | 4 张表：多一张流头 `agent_event_streams`（`stream_key` 主键、`last_seq`、`terminal` 栅栏） | B 的流头行既是锁锚点又是序号发生器与终态封口栅栏，比 A 的 advisory lock 更可审计、无哈希碰撞顾虑；代价是每次发事件多写/锁一行。A 更省，且 64 位 `hashtextextended` 碰撞概率可忽略。可把「流头表 / terminal 栅栏」作为 v0.2 的增强项评估，不必须否掉 A |
| **线性化原语** | `pg_advisory_xact_lock(hashtextextended(subject_type||':'||subject_id,0))`；`subject_seq = max+1` | `INSERT ... ON CONFLICT DO NOTHING` 再 `SELECT ... FOR UPDATE` 流头行 | 两者都能把「append ↔ 订阅创建（尤其 `fromNow`）」串行化；B 的方案更直观且顺带持久化 `last_seq`；A 的方案无额外写放大。均成立 |
| **事件与业务状态事务** | **同事务**（`AgentRun` 状态 UPDATE + 事件 INSERT），core-ng 不支持嵌套事务，复用外层或由 transitions 开启 | **两段短事务**：`T_biz` 先提交，`T_pub` 独立短事务写事件+匹配；靠 `AgentEventStreamReaperJob` 补「T_biz 已提交、T_pub 前 1ms 断电」的窗口 | A 是经典 transactional outbox 保证（状态提交⇔事件写入），实现简单且对 9 处写入点全覆盖；B 让「花钱跑完的 run 结果」不被事件表故障反噬，但新增了必须可信的对账 Reaper 与会话流存活判定。**倾向 A**（同一 PG 内一条 insert，极低概率失败；A 的 §5.10 也留了 StaleRunCleanupService 兜底）。B 的 reaper 思路可留作 P1 会话 Task Run 的补充 |
| **匹配时机** | 周期 matcher（默认 1s tick）扫「ACTIVE 订阅 × 历史事件」建 delivery；`afterCommit` 唤醒只是延迟优化 | 发布事务内即时匹配已存 ACTIVE 订阅；订阅事务内即时回放历史事件并返回 `matched_immediately=true` | B 延迟更低（声称 <10ms）、对迟到订阅给出即时反馈；代价是发布路径要锁订阅行、订阅创建路径卷入匹配逻辑。A 更简单、正确性由周期对账兜底，但迟到订阅最多等 1 个 tick 才有反馈。**可合入**：保留 A 的周期 matcher 作为正确性主干，在订阅创建返回前同步触发一次该订阅的匹配以回传 `matched_immediately`，并在事件提交后唤醒 matcher（而非只等 tick） |
| **状态机** | 订阅 4 态（ACTIVE/MATCHED/CANCELLED/EXPIRED）；投递 5 态（PENDING/SENDING/DISPATCHED/FAILED/CANCELLED）；P0 仅 ONCE | 订阅 4 态（ACTIVE/COMPLETED/CANCELLED/EXPIRED）；投递 7 态（+LEASED/RETRY_WAIT/ABANDONED/DEAD_LETTER，且区分 DISPATCHED→DELIVERED 消费确认）；`ONCE` / `UNTIL_TERMINAL` | B 多了 `DELIVERED` 消费确认状态与死信态，运维语义更完整；A 用 `consumed_at`/`enqueued_at` 标记 + FAILED 终态近似。可把 `DEAD_LETTER` 概念合入 A 的 FAILED 细分 |
| **重复触发窗口** | SESSION：`consumed_at` CAS + `enqueued_at` 确认 + 30s 恢复扫描；AGENT：`idempotency_key=deliveryId` 唯一索引 | 消费端在注入队列前把 delivery 由 `DISPATCHED/LEASED` 原子 CAS 为 `DELIVERED`；重复命令影响行数 0 即丢弃 | 等价，B 更简洁（一个状态转换完成确认）；A 的两列标记对「claim 后未入队崩溃」多一次恢复重发，也诚实披露了 at-least-once 边界 |
| **取消语义** | 取消订阅会把 `PENDING` 投递置 CANCELLED；已交给 sink 的不回滚 | 取消订阅把 PENDING 置 CANCELLED；已 `DISPATCHED` 的命令在 handler CAS 时因订阅已取消被拦截；已 `DELIVERED` 不回滚 | 基本一致；B 多堵了「已 DISPATCHED 飞行中」这一段的取消，值得合入 A |
| **过期语义** | 过期只禁未来匹配；过期前已建的 `PENDING` 投递继续投递（I8） | 过期未触发即 `EXPIRED`，可选 `notify_on_expiry` 提醒 | 两者不冲突，B 多一个产品开关；A 的「命中后刚好过期不静默丢」是重要不变量，保留 |
| **崩溃恢复** | 9 处 AgentRun 终态写入点统一走 `AgentRunLifecycleTransitions`（含 cancel/reject/SKIPPED/`executeLLMCall`/清理任务），编译期收窄 store 防绕过；Reaper 靠既有 `StaleRunCleanupService` 转调 transitions | 新 `AgentEventStreamReaperJob` 扫 `terminal=false` 的流，`STATELESS_AGENT_RUN` 对账 `agent_runs`/`async_invocation`，`SESSION_TASK_RUN` 查 `messaging.pods` 心跳；但发射点只列了 `AgentRunner` 主路径与 `AgentRunExecutionCore`/`AsyncInvocationFinalizer` | **A 的终态覆盖更完备**：B 未列 `cancel`、`reject`、`SKIPPED`、`StaleRunCleanupService.reconcile/fail`、`executeLLMCall` 直接 `replaceIfUnfinished` 等路径；B 的 reaper 更适合作为会话 Task Run 的补充，不能替代对 `AgentRun` 写入点的穷举 |
| **core-ng 嵌套事务** | 明确指出 `TransactionManager.java:47-49` 禁止嵌套事务，规定 transitions 不自行 `beginTransaction`，被 `AsyncInvocationFinalizer` 等外层事务调用时自动加入 | 未提及此约束；用「T_biz 提交后再开 T_pub」回避，但没有说明 `AsyncInvocationFinalizer` 已在 `runInTransaction` 内时如何再开 `T_pub` | A 更贴合框架现实；若采 B 的两段事务，`AsyncInvocationFinalizer` 路径反而需要重构事务边界 |
| **runtime SQL 单引号** | 示例 SQL 中出现 `'PENDING'`、`'ACTIVE'` 等字面量（**缺陷**） | 专门列出 `QueryInspector` 零单引号约束，全部 `?` 参数 / `make_interval(secs => ?)` | **B 正确、A 需修**（已核实 `QueryInspector.java:70-71` 会抛 `sql must not contain single quote`） |
| **防循环** | 3 道：自订阅（仅 AGENT 对自身 run）、delivery→run 反推的 `causation_depth` ≤8、每 owner 活跃订阅 ≤100；P0 仅 ONCE | 4 道：自订阅、活跃有向订阅图环检测（≤8 层 DFS）、`causal_depth` ≤4、单 `root_correlation_id` 累计触发 ≤16、每会话活跃 ≤32；depth/correlation 随 `ExecutionContext` 传递 | B 更完整，尤其能拦「动态展开的乒乓链」与「一个根任务扇出风暴」；A 的 depth 推导不需要新上下文列，但无法拦会话级动态环。**建议合入**：活跃环检测 + 关联链总触发预算 + 续跑回合注入 `causal_depth/event_trigger_active` |
| **提示注入防御** | 有界 `outputPreview` 2048 字符 + 错误摘要 500；`BEGIN/END UNTRUSTED EVENT DATA` 区块；指令在数据之后 | `<agent-lifecycle-event>` XML 信封；`<untrusted-target-output trust="untrusted_peer_output">`；对 `<`/`>` 闭合标签逃逸统一转义为 `&lt;`/`&gt;`；4000/2000 字符上限；引用 Prompt Infection 论文；`security-boundary` 说明 | B 的转义与结构化信封更防「伪造闭合标记逃逸」，**建议合入**；A 的纯文本分隔符理论上可被目标输出里出现 `END UNTRUSTED EVENT DATA` 字样伪造 |
| **入口契约** | 不锁定，只给内部 service/SPI；Q1 待定 | 给出 4 个内置工具 + REST WebService + mirror 枚举 + `AgentHubRunRequest`/CLI 附带订阅字段；把 `invoke_agent_async` 列为 Q-06 | 用户明确「暂时不定什么 trigger 方式」。B 给出了可讨论的完整接口草案（有参考价值），但把工具名、DTO、CLI 参数写进 P0 偏早、易返工；**倾向 A**：入口形态留待用户拍板，B 的工具契约可作为附录候选 |
| **可观测性** | 指标名、配置默认值、日志规范、清理任务、恢复扫描；未提 OTel Span Links | 同样给全指标/配置，另加 OTel 跨异步 `Span Link`（续跑 Span 链接到目标 trace） | B 的 Span Link 是低成本高价值项，**可合入 A** |
| **分期** | P0 小闭环（`AgentRun` + ONCE + 会话/AGENT 两类 sink + transitions 收口）；P1 加 RECURRING、会话 Task Run 源、入口、限速；P2 外部 sink/存储适配 | P0 很大（双源激活 + 4 工具 + 4 表 + worker + 2 个新 Job + 环检测 + 幂等）；P1 附带订阅/无状态 sink/里程碑/前端；P2 对齐 CLI/Desktop 与审计旁路 | A 的首期切片更可控、可灰度；B 的 P0 在单个 PR 里同时改会话 admission、空闲卸载、沙箱任务联动，回归面偏大 |
| **工作区/仓库对齐** | 扫了 docs/cn 既有设计并逐条对源码；核对了 CLI 的 `openRoot` 调用点、`AgentRunService.call` 轮询、`SessionCompletionNotifier` | 对齐 7 份 docs/cn；不引用 `SessionCompletionNotifier`；引用 `TriggerService`、`AgentHubService`、`IdleSessionCleanupJob`、`PgAsyncOutboxStore` 等更多 server 组件 | B 覆盖的 server 组件更广；两者都声明「提案≠现状」 |

## 5. agy 稿明显更好的地方（建议合入主稿 v0.2）

| # | agy 的优点 | 证据 / 位置（agy 稿） | 合入主稿的方式 |
|---|---|---|---|
| 1 | 调研厚度：12 个业界来源 + 反方证据专节（含 Fowler「Event Notification 隐式控制流」、Anthropic 多 agent 15× token、Cognition 不要造多 agent、AWS Lambda 16 跳递归熔断、Claude Code `stop_hook_active`）+ 8 条学术条目（含 HiPAC 的 ECA 事务耦合模式、Prompt Infection、AIOS、Scaling Agent Systems） | §2.2、§2.3、§3.1 | 把 HiPAC「E/E→C 同事务、C→A 解耦」、`stop_hook_active` 类防环位、Prompt Infection 转入主稿 §1/§2；外部条目按其自报的未核实边界谨慎引用 |
| 2 | 第一性原理更完整：三维解耦（时间/空间/控制流）、事件/订阅的本体对立、5 条必要条件、7 条错误假设、5 套既有机制失效边界、FR/NFR/NG/SC 编号需求 | §1.1–§1.7 | 把「7 个错误假设」「5 套既有机制失效边界」「成功判据」并入主稿 §0.2/§3.2；主稿原有 R1–R8 保留 |
| 3 | 事件分类学：8 类离散事件（含 `WAITING_FOR_INPUT`、`CUSTOM_MILESTONE`、`TOOL_FAILED`、`STEP_COMPLETED`、`STATE_CHANGED`、`RUN_CANCEL_REQUESTED`）；`outcomes` 未指定默认匹配全部终态 | §5.2.1、§5.2.2 | 主稿事件目录 v1 扩为「started/ended + WAITING_FOR_INPUT（优先）/…」；`ended.outcomes` 为空=全终态，保留 |
| 4 | 明确分析 `READ COMMITTED` 下的写偏序双漏（方案 C），并用流头行锁给出线性化证明 | §4.3 方案 C、§5.6.2 场景 1 | 主稿 §4.2 方案 B/C 的否决理由可引用该论证；锁原语可评估换成流头表 |
| 5 | `matched_immediately`：订阅创建事务内历史回放命中后立即返回「已排入下一轮」 | §5.5.1、§5.6.1 路径 2 | 主稿 `subscribe` 响应增加 `matchedImmediately`；matcher 支持按订阅即时跑一次 |
| 6 | 防循环：活跃有向订阅图环检测（≤8 层）+ 单 `root_correlation_id` 累计触发 ≤16 + `causal_depth` 随续跑回合传递、回合后恢复原值、不污染真人消息 | §5.8.2、§5.6.3 | 合入主稿 §5.9.2；把 `causalDepth/rootCorrelationId` 写入触发 payload 与续跑回合上下文 |
| 7 | 提示注入：闭合标签转义（`<`/`>`→`&lt;`/`&gt;`）、`<untrusted-target-output trust="untrusted_peer_output">` 信封、`security-boundary` 说明、`security-boundary: outcome=SUCCEEDED 仅表示执行结束` | §5.8.3 | 替换主稿 §5.8.3 的纯文本分隔符，保留主稿更小的上限（或协商统一） |
| 8 | 会话 Task Run 激活的真实坑位：① `InProcessAgentSession.hasDeferredWork` 未包含 `asyncToolTaskService.hasOpenSandboxTask`（`AgentSessionManager.hasActiveWork` 已包含）；② `close()` 无条件 `taskRuns.interrupt("session_closed")`，空闲卸载会误发 `INTERRUPTED`；③ 重建会话用随机 incarnation/runGeneration 归零会撞旧流 | §4.2.1、§5.4.1 | 写进主稿 §5.4.3 P1 的必改清单；已核实 ① 与 ② 属实（见 §7） |
| 9 | Worker 路由细节：不调 `CommandPublisher.claimAndProcessLocally`（无主会话会在 worker 线程同步拉沙箱阻塞批次）；直接 `pgQueue.publish(command, owner)`；所有权漂移用 `retryLater` | §5.6.2 场景 4 | 合入主稿 §5.8.1；主稿目前写的是调 `CommandPublisher.publish` |
| 10 | 可观测性：OTel `Span Link` 把续跑回合链接回目标 trace | §5.9.3 | 主稿 §5.11 增加一条 |
| 11 | core-ng 运行时 SQL 零单引号纪律写进设计约束表 | §4.2.2、§5.3.2 | 修正主稿示例 SQL（见 §6） |
| 12 | `core-ai` 提供 `InMemoryAgentSubscriptionRuntime` 参考实现，纯 `core-ai` 单测即可跑 AC-01 闭环 | §4.3、§5.1.1、AC-01 | 主稿 P0 core 包增加内存实现与单测要求 |

## 6. 主稿更好的地方（保留 & 警惕 agy 稿的弱点）

| # | 主稿优势 | agy 稿对应弱点 |
|---|---|---|
| 1 | **`AgentRun` 终态写入点穷举 9 处**（`markRunning`/`updateRunStatus`/`executeLLMCall` 直接 `replaceIfUnfinished`/`cancel`/`reject`/`AsyncInvocationWorker` 起跑/`AsyncInvocationFinalizer` 三方法/`StaleRunCleanupService` 两方法/`AgentScheduler` SKIPPED），并要求编译期收窄 store 防绕过 | 发射点只列 `AgentRunner` 的主路径 + `AgentRunExecutionCore`/`AsyncInvocationFinalizer`；`cancel`/`reject`/`SKIPPED`/清理任务 reconciled/fail 未提；`executeLLMCall` 不经 `updateRunStatus` 这一点未提 |
| 2 | **显式遵守 core-ng 无嵌套事务**（`TransactionManager.java:47-49`）：transitions 不自己开事务；外层事务调用点自动加入 | 未提该约束；两段事务方案遇到 `AsyncInvocationFinalizer` 已有 `runInTransaction` 会卡住，需要重构 |
| 3 | **同事务写入状态+事件**：不出现「状态变了事件没写」或「事件写了状态回滚」；崩溃恢复复用既有 `StaleRunCleanupService`→transitions 即可 | 默认接受 `T_biz` 提交后 `T_pub` 可能丢的窗口，需要新建 `AgentEventStreamReaperJob` + 判定会话 owner 心跳，链路更长、依赖更多；其「数学级零竞态」「100% 零漏发」是过度宣称——窗口仍在，只是被最终对账闭掉 |
| 4 | **示例 SQL 的单引号缺陷**（主稿 §5.7.1/§5.7.3） | agy 的零单引号纪律更严——主稿 v0.2 必须把 runtime SQL 全部改成 `?` 参数与 `make_interval`；这一点以 agy 为准 |
| 5 | **保留期与 TTL 的联动校验** `expires_at ≤ now + retention − 1d`；`fromNow` 与 append 共用 subject 锁 | agy 未把 retention 与 TTL 绑成创建期校验（若运维调小 retention，最长 7d 的迟到订阅可能查不到历史并被静默视为未命中） |
| 6 | **订阅创建幂等键** `(owner_user_id, idempotency_key)` 部分唯一索引、`createdByRunId` 血缘 | agy 有 `UNIQUE(owner_user_id, idempotency_key)`，相当；但 agy 未设 `fromNow` 选项（其订阅总是回放全部历史，语义等同主稿默认 `fromNow=false`，更简单） |
| 7 | **入口不锁定**，把用户明说「暂时不定」的触发方式留给 Q1，不提前写工具名/DTO/CLI 参数 | agy 在 P0 直接锁定 4 个工具名、REST 路径、WebService DTO、`AgentHubRunRequest.subscribeEvents`、CLI 参数；一旦用户对入口另有想法需返工，且新增 `core-ai-api` 契约面 |
| 8 | **P0 分期更稳**：只做 `AgentRun` + 两类 sink + 3 表；会话 Task Run / RECURRING / 入口 / 限速都放 P1，并给出原因（server 当前无 `openRoot`/observer） | agy 的 P0 同时改会话 admission、空闲卸载语义、沙箱异步追踪、加 2 个 Job + 4 表 + 4 工具 + 环检测 + API，首期回归面与评审面偏大 |
| 9 | **发现 `SessionCommandQueue` 注释与实现相反**，要求先加单测锁定实际出队顺序再新增 mode | agy 照抄注释写「`USER_INPUT` 优先级 0 高于 `TASK_NOTIFICATION` 优先级 1」，与枚举 `TASK_NOTIFICATION(0)/USER_INPUT(1)` + 升序比较器相反（**事实错误**），并据此说「复用优先级低于 USER_INPUT 的后台通知通道」 |
| 10 | **两类 sink 都在 P0**（会话续跑 + 无状态 `AgentRun` 幂等触发），覆盖「订阅方是 agent 定义」的通用情形 | agy P0 只唤醒发起订阅的主会话；`AGENT_DEFINITION_RUN` 推 P1 |
| 11 | 退货语义诚实：明确 at-least-once 的窄窗口、单列失败矩阵/未核实项 | agy 同样有失败矩阵与未核实清单，但多处「100% / 数学级 / 零漏发」措辞过度 |
| 12 | 自报一致：决策台账 D1–D15、验收用例 T1–T18 与文内数量一致 | agy 最终回复称「14 项决策 D-01–D-14」「15 项验收矩阵」，文内实为 D-01–D-12、AC-01–AC-16 |

## 7. 对 agy 稿引用源码的抽查结果

抽查方法：按 agy 稿给出的 `file:line` 打开当前工作区源码核对（HEAD `81d5cb844`）。抽样不是全量。

| 抽查项 | agy 的说法 | 实际源码 | 判定 |
|---|---|---|---|
| `SessionCommandQueue` 优先级 | `USER_INPUT` 优先级 0 高于 `TASK_NOTIFICATION` 优先级 1（`SessionCommandQueue.java:25-33`） | 枚举是 `TASK_NOTIFICATION(0)`、`USER_INPUT(1)`（`:258-259`），比较器按 priority 升序（`:32`），`drainSameMode()` 取 `queue.peek().mode()`（`:127-130`）→ **实际 TASK_NOTIFICATION 先出队**；注释 `:23` 与实现相反 | **错（实质）**。主稿已点出注释/比较器疑点并要求单测锁定 |
| `TaskRunCoordinator.changeLocked` 空转保护 | `:498` | `changeLocked` 在 `:500`，`if (active == null || active.terminal()) return null;` 在 `:501` | 偏移 2–3 行 |
| `executeTaskNotifications` 区间 | `InProcessAgentSession.java:395-426` | 方法起于 `:383`，止于 `:415`；`:395` 是其 catch 里的 `return;` | **偏移 12 行以上，区间错位** |
| `hasDeferredWork` | `:491-494` | `:502` 起 | 偏移 10 行 |
| `close()` 里 `taskRuns.interrupt("session_closed")` | `:505-508` | `:526` | 偏移约 20 行 |
| `AgentSessionManager.hasActiveWork` | `:278-281` | 方法在 `:286-288` | 偏移 8 行 |
| `AgentRunner` 发射点 | `:208`（markRunning 后）、`:251,257`（updateRunStatus 后） | `:208` 是 `}`；`updateRunStatus` 调用在 `:249`、`:255`、`:290` | 行号对不上，机制方向对 |
| `ServerA2AService` 终态 TTL 30 分钟 | `:45` | `:46` | 偏移 1 行 |
| `core-ng` 运行时 SQL 禁止单引号 | 「`QueryInspector` 拦截含单引号的 SQL」 | `QueryInspector.validateSQL`：`if (sql.indexOf('\'') != -1) throw new Error("sql must not contain single quote...")`（`QueryInspector.java:70-71`） | **正确且重要**（主稿示例 SQL 需修正） |
| `hasOpenSandboxTask` 存在且只在 `hasActiveWork` 里 | 会话 `hasDeferredWork` 未覆盖沙箱异步任务 | `AsyncToolTaskService.java:177` 有 `hasOpenSandboxTask`；`AgentSessionManager.java:288` 调用了它；`InProcessAgentSession.hasDeferredWork`（`:502`）只看 `turnInput` 与 `taskManager` | **正确** |
| 空闲卸载阈值 | `IdleSessionCleanupJob` 60 分钟 | `IdleSessionCleanupJob.java:19` `Duration.ofMinutes(60)` | 正确（行号差 1） |
| `EventType` 18 种且含流式帧 | 18 种 | 枚举 18 个常量（含 `TEXT_CHUNK`/`REASONING_CHUNK`/`ENVIRONMENT_OUTPUT_CHUNK` 等） | 正确 |
| `V72` Kafka 开关默认 false | `app.async_kafka_control.enabled` 默认 false | `V72__async_invocations_and_kafka.sql:4` `enabled BOOLEAN NOT NULL DEFAULT false` | 正确 |
| `TaskRunCoordinator` server 侧 0 处 `openRoot` | server 0 处调用、未挂 observer | 全仓 `openRoot(` 只在 CLI 三处；`setObserver` 只在 CLI `SessionLifecycleSource` | 正确 |
| agy 自报 vs 文档 | 14 项决策台账 D-01–D-14、15 项验收用例 | 文内决策 D-01–D-12 共 12 条；验收 AC-01–AC-16 共 16 条 | 回复与产物不一致（轻微） |

**抽查小结**：机制类断言大多成立（`QueryInspector`、`hasOpenSandboxTask`、60 分钟空闲卸载、18 种 `EventType`、`V72` 默认关闭等均属实），且提出了主稿漏掉的有价值细节；但行号漂移普遍（2–25 行），并有一处会直接影响设计的实质错误（队列优先级倒置）。

## 8. 合并建议：以主稿为基线出 v0.2

### 8.1 立刻合入（低争议、高价值）

1. 修正主稿全部 runtime SQL 示例：去掉单引号字面量，改 `?` 参数与 `make_interval(...)`；在架构约束表补 `QueryInspector.validateSQL` 一条（来源：agy §4.2.2 / §5.3.2）。
2. 事件目录扩展：加入 `WAITING_FOR_INPUT`（v1 第二优先，目标调 `ask_user`/审批/A2A `INPUT_REQUIRED` 时发）、并把 `TOOL_FAILED`、`STEP_COMPLETED`、`STATE_CHANGED`、`CUSTOM_MILESTONE`、`RUN_CANCEL_REQUESTED` 列为事件类型常量与后续可选生产者；`ended` 默认 outcome 全集不变。
3. 提示注入：主稿 §5.8.3 改为带转义的结构化信封（`<agent-lifecycle-event>` + `<untrusted-target-output trust="untrusted_peer_output">`，对 `<`/`>` 转义，保留 `security-boundary` 说明）。
4. 防循环补两道：活跃有向订阅图环检测（有界深度）+ 单 `root_correlation_id` 累计触发上限（建议默认 16）；续跑回合把 `causal_depth`/`event_trigger_active` 传入执行上下文并在回合后恢复。
5. 订阅响应增加 `matchedImmediately`：创建后立即同步跑一次该订阅的匹配（复用周期 matcher 的同一函数），命中即返回 true 并建 PENDING 投递；事件 append 提交后除 `afterCommit` 外亦唤醒 matcher。周期 tick 仍是正确性主干（吸收 agy 的「即时回放」体验而不引入发布事务内匹配）。
6. P1 会话 Task Run 节补入 agy 的三个坑位 + `openRoot` 入口清单（`InProcessCommandHandler.handleSendMessage`、`ServerA2AService.createTask`、`SessionScheduler`、未来 `handleAgentEventTrigger`）：`hasDeferredWork` 需并入 `asyncToolTaskService.hasOpenSandboxTask`；空闲卸载与强制关闭分离（`closeIdle()` 不对已终态 run 发 `interrupted`，或让 `taskRuns.interrupt` 只对未终态 run 生效——实现前需核对 `TaskRunCoordinator.interrupt` 行为）；`runGeneration`/incarnation 从持久流续号。
7. 会话 sink 的 worker 路由：明确不调 `CommandPublisher.claimAndProcessLocally`，直接 `pgQueue.publish(command, owner)`；所有权漂移时 `retryLater`。
8. 取消订阅时对已 `DISPATCHED` 的投递也做拦截：handler 消费前检查订阅状态（或 CAS 要求订阅仍有效）。
9. 可观测性加 OTel `Span Link`；core 包加 `InMemoryAgentSubscriptionRuntime` 供纯单测闭环。
10. 失败终态细分：将「重试耗尽」的 `FAILED` 明确区分为 `DEAD_LETTER` 语义（保留 `last_error`，不阻塞其他订阅）。

### 8.2 需要用户/设计评审再定的大项（不建议直接合入）

| 议题 | 主稿现状 | agy 主张 | 建议 |
|---|---|---|---|
| **P0 是否包含会话 Task Run** | 仅 `AgentRun` | 两类都进 P0 | **请用户拍板**：若「主 agent 调用的 agent」主要是 A2A/hub 会话（经 `ServerA2AService`/`InProcessAgentSession`），只做 `AgentRun` 可能错过主路径。折中：P0.5 单独立项做「会话 Task Run 激活」（它本身要改 server admission，值得单独设计与验收），`AgentRun` 闭环先行 |
| **事件与状态同事务 vs 两段事务 + Reaper** | 同事务（outbox） | `T_biz` 先提交、`T_pub` 独立，Reaper 补漏 | 保留主稿同事务；若将来引入非 PG 事务的状态源再用 Reaper。把 agy 的 `terminal=false` 流头 Reaper 思想用于 P1 会话流 |
| **第 4 张流头表 / 行锁代替 advisory lock** | 3 表 + advisory xact lock | 4 表：`agent_event_streams`（`FOR UPDATE` + `last_seq` + `terminal`） | 可作为 v0.2 的一节「备选锁原语」比选；倾向先保持 3 表（少一次写放大），P1 若需 `terminal` 栅栏或会话流对账再加流头表 |
| **入口契约（工具/REST/CLI）** | 不锁定，Q1 待定 | P0 给出全部契约与字段 | 保留主稿 Q1；把 agy 的工具清单、DTO 草案、`invoke_agent_async` 作为附录候选，等用户定 trigger 方式后再选型 |
| **防循环阈值** | depth≤8、每 owner 活跃≤100 | depth≤4、单根链≤16、每会话活跃≤32 | 采纳 agy 的「单根链总触发预算」；阈值本身列为配置与 Q |

### 8.3 外部引用核查说明

- 本轮实际打开确认存在：CloudEvents Subscriptions API 规范（`github.com/cloudevents/spec/blob/main/subscriptions/spec.md`，标题 *CloudEvents Subscriptions API - Version 0.1-wip*，含 `subscription` 对象、`source/types/filters/sink/protocol` 字段与 exact/prefix 等过滤方言）——与 agy 描述一致。
- 未逐条打开核实（agy 也自报未读全文的部分）：OTel GenAI Agent Spans 页面、Temporal `ParentClosePolicy` 页、AWS Lambda 递归循环检测的 16 次阈值、Inngest `step.waitForEvent` 只匹配之后事件的原文、HiPAC DOI、AIOS、Prompt Infection、Scaling Agent Systems 的 39%–70% 等具体数值。引用时按「预印本/官方文档、未逐页核对」标注。
- agy 自报「P-01–P-08 未获取 PDF 全文」「未找到细分学术基准」，诚实披露到位。

## 9. 一句话总评

**agy carbon-high 这份稿的研究面、机制覆盖面和对抗思维明显更强，是一份高质量的独立设计；但它的 P0 范围偏大、对 `AgentRun` 终态路径与 core-ng 事务约束的工程落点不如主稿穷举得严谨，并带一处队列优先级的事实错误。** 两份独立设计在同一套架构判断上收敛，说明「事件日志 + 订阅表 + 投递 Outbox + PG 命令队列非抢占触发」方向可信；下一步应以主稿为基线做 v0.2 定向合并（§8.1），并把「P0 是否含会话 Task Run」（§8.2）交给用户拍板。
