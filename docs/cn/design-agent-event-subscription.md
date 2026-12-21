# Agent 生命周期事件订阅与触发（core-ai 底层 + core-ai-server）— Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | DRAFT v0.1；仅设计，未修改实现、未新增迁移；待用户 Review 关键决策 |
| 文档版本 | v0.1（2026-12-21） |
| 作者 | core-ai（主 agent 撰写） |
| 需求提出者 / 决策人 | 用户；本文中的 AI 分析与推荐不构成用户批准 |
| 事实基线 | 工作区当前源码，HEAD `a8621c424`；核对范围见 §3；未改变其他会话的改动 |
| 范围 | core-ai 底层的事件 / 订阅 / 触发原语；core-ai-server 的持久化、事件源与触发执行；暂不定“如何触发目标 agent”的入口形态 |
| 交付 | 本文；不修改运行时代码、不部署、不发送任何真实触发 |

> 阅读顺序：
> - 先看 **§0 第一性原理与需求重写**、**§4 方案与推荐**、**§9 待用户拍板项**；
> - 关心“业界/学界依据”看 §1、§2；
> - 关心“为什么能落地”看 §3 现状与 §5 详细设计（含 DDL、竞态、失败矩阵）；
> - 关心“怎么验收/怎么分期”看 §6、§7；
> - 证据边界与未核实项见 §2.3、§12。

## 0. 原始需求与文档治理

### 0.1 用户原始需求（原文保留）

> 我记得core-ai-cli/desktop已经支持built-in的agent event订阅了，就是在一个agent结束事件后trigger另一个agent，我现在希望把这个设计扩大到core-ai-server，让订阅发生在core-ai底层。需求是在主agent调用了（暂时不定什么trigger方式）一个agent，那么这个agent可以订阅它的生命周期的任意事件 至少是agent结束事件，然后当目标agent结束事件发出后trigger这个agent继续做后续动作。另外我希望在server上事件与订阅最好是分开持久化的。我需要你从第一性原理出发理解我的需求，让后给出tech design。做tech design的工作流：从第一性原理出发理解和重写需求，调研业界最佳实践，调研学界论文报告，再从第一性原理出发结合core-ai当前架构，给出多个方案，方案必须有区分度详细，同时给出推荐方案，然后用推荐方案落地tech design, 另外记住未来当要做tech design都要走这个工作流。

### 0.2 从第一性原理重写需求

**一句话本质**：让一个 agent（订阅方）能够在另一个 agent（目标）到达其生命周期中的某个事实（至少是“目标结束”）时，被运行时**异步地、可靠地**再次唤起继续做事；订阅与事件本身是两件事，分开持久化；唤起目标的那次调用方式尚未决定，也不应成为订阅机制的前置条件。

把这个目标拆成五个必须同时成立的条件（缺一不可）：

| # | 必要条件 | 说明 |
|---|---|---|
| N1 | 存在可信、可持久化的“目标已到达某生命周期事件”的事实 | 只能由运行时发布，不能由模型宣布“我做完了”，也不能靠轮询 UI 的瞬时 idle 猜测 |
| N2 | 存在独立于调用者/目标存活的“谁在关注什么、命中后做什么”的意图记录 | 订阅必须能在主 agent 回合结束、pod 重启、发起订阅的那次调用返回之后继续有效 |
| N3 | 存在确定性的匹配与触发执行机制 | 不能依赖某个订阅者的 LLM 记得回来查看；匹配与投递由程序完成，模型只在被触发后做事 |
| N4 | 唤起必须带足够的上下文与正确的主体身份，并且失败可观测、可重试、不重复生效 | 至少一次投递 + 幂等触发；不能悄悄丢、也不能悄悄重复跑一次 agent |
| N5 | 事实与意图的存储、保留期、生命周期彼此独立 | 用户明确要求 server 上“事件与订阅分开持久化”；另外还必须有第三类记录承载“匹配→触发”的执行状态 |

由此得到**需求重写（R1–R8）**：

- **R1（事件面）**：目标 agent 的生命周期事件由运行时发出。首期至少覆盖“开始”和“结束”；结束必须携带终态（completed / failed / timeout / cancelled / rejected / skipped 等）与可定位的结果引用（run id、错误摘要、可选输出预览）。事件类型集合可扩展，订阅按事件类型（及可选白名单字段，如 outcome）过滤，即“任意生命周期事件”的可演进含义。
- **R2（订阅面）**：任意 agent 执行端点（订阅方）可以订阅任意可读目标实例（subject）的事件。订阅记录订阅方、目标、事件过滤、命中后的后续指令、TTL、一次性/重复模式与状态；订阅方与目标不锁定谁是“主 agent / 被调 agent” —— 用户原句中“这个 agent / 它的生命周期 / 这个 agent 继续”存在指代歧义（见 §0.2.2），本设计用两个显式角色消歧，两种方向都成立。
- **R3（触发面）**：事件命中后，由运行时唤起订阅方继续做事：对会话型 agent 是向该会话追加一次**不抢占当前用户回合**的事件触发回合；对无状态 agent 定义是新建一次带幂等键的 run。触发入口（模型工具 / HTTP API / A2A 扩展 / 内部服务调用）**待定**，本设计只固定内部服务与 SPI，不锁定入口。
- **R4（独立持久化）**：事件日志、订阅记录、投递/触发记录三类数据分开持久化（server 上分别是独立表），保留期、状态机、写入方不同；事件既不内嵌在订阅里，也不只活在内存回调里。
- **R5（无丢唤醒）**：订阅先于事件、事件先于订阅、目标在订阅前已结束、匹配节点崩溃、多 pod 并发扫描，都不能造成“命中事件存在但永远不触发”。迟到的订阅可以通过事件日志补触发。
- **R6（至少一次 + 幂等）**：契约是 at-least-once，不承诺端到端 exactly-once；对同一 `(subscription_id, event_id)` 的重复投递不得导致订阅方被重复唤起（持久去重 + 触发目标幂等）。
- **R7（不污染执行与权限）**：订阅/触发不得改变被观察目标的行为；观察不继承目标的凭据与权限；触发以订阅方自己的主体身份与配额运行；目标输出属于不可信数据，不作为系统指令。
- **R8（core 底层，可多处复用）**：事件信封、订阅模型、匹配器、协调服务、存储/触发 SPI 放在 `core-ai`（无 server / 数据库依赖）；`core-ai-server` 提供 PostgreSQL 持久化、事件源适配、调度任务与触发 sink；CLI/desktop 后续可复用同一契约。

**成功判据**：在不修改目标 agent 定义与其 prompt 的前提下，主 agent 发起对目标 agent 的调用并登记一条订阅；目标结束（无论成功、失败、超时、取消、被拒绝；按其终态）后，在一个调度周期内，订阅方被恰好生效一次地唤起并完成后续动作；全过程可在 DB 与日志中回答“事件何时写入、哪条订阅命中、投递尝试几次、触发了哪个 run / 哪次会话命令”。

### 0.2.1 明确非目标与需要先否决的常见假设

| 假设 | 结论 | 理由 |
|---|---|---|
| “订阅要在一个内存事件回调里同步注册、同步触发” | 否决作为正确性基础；仅可作延迟优化 | 进程崩溃/跨 pod/注册竞态都会丢；见 §1、§4 方案 B |
| “模型自己记得稍后查询来发现目标结束了” | 否决 | 回合结束后没有执行者；轮询消耗 token 与延迟；且不能覆盖所有终态（§4 方案 A、反方证据） |
| “事件的粒度应是每个 token / 每个工具流式片段” | 否决 | 高频流式是传输层进度，不是可持久化的生命周期事实；订阅它会把每次进展变成一次 LLM 唤起，成本与抖动不可接受（§1.3、§2） |
| “主 agent 调用目标与订阅发生在同一个进程/同一个事务里” | 不假设 | 触发方式未定；事件源在运行时状态落盘处统一产生，与调用方是谁无关（设计约束 C6，§4.1） |
| “事件和订阅存在同一张表/同一个 JSON 字段里最简单” | 否决（用户已要求分开） | 生命周期不同（事件 append-only、订阅可变且可取消）、保留期不同、一个事件对多个订阅、迟到订阅需回放；见 §5.5 |
| “端到端 exactly-once 是必须的” | 否决为 v1 契约 | 分布式下代价过高；改以 at-least-once + 持久去重 + 触发幂等实现“恰好生效一次”的工程效果；见 §1.1 Outbox、§5.7 |

### 0.2.2 原句指代的显式消歧

用户原句“主agent调用了（暂时不定什么trigger方式）一个 agent，那么这个 agent 可以订阅它的生命周期的任意事件……当目标 agent 结束事件发出后 trigger 这个 agent 继续做后续动作”中，“这个 agent / 它 / 目标 agent”可能指代被调 agent、主 agent 或订阅方。本设计不靠猜：

- **目标（target / subject）**：一个具体 agent 执行实例（首期是 server 的 `AgentRun`，见 §8 D1）。
- **订阅方（subscriber）**：登记订阅、在命中后被唤起的 agent 端点（会话型 session 或无状态 agent 定义）。
- 两个角色都是**显式字段**，由创建订阅时的上下文（当前会话 / 当前 run / 当前 agent 定义）推导，不允许调用方随意伪造他人身份。
- 因此“主 agent 订阅它调用的子 agent”“被调 agent 订阅主 agent”“第三方 agent 订阅两者之一”都是同一模型的实例，区别只在权限与目标 subject id。

### 0.2.3 术语

| 术语 | 含义 |
|---|---|
| Subject（事件主体） | 一个可被订阅生命周期的 agent 执行实例；首期 `agent.run` = `app.agent_runs.id`；后续可扩展 `session_task_run` 等 |
| Event（事件） | 某个 subject 上由运行时产生的不可变生命周期事实（`agent.run.started` / `agent.run.ended` / …），有唯一 id、主体内单调序号、发生时间、结构化 payload |
| Subscription（订阅） | 持久化的关注意图：订阅方 + 目标 subject + 事件过滤 + 后续指令 + 模式 + TTL + 状态；与 Event 分表存储 |
| Delivery（投递） | “某条订阅命中某个事件后需要执行的一次触发”的持久执行记录（outbox 角色）；唯一 `(subscription_id, event_id)` |
| Trigger（触发） | 投递真正落地为订阅方的一次执行：向会话入队一次事件触发回合，或创建一个新的 `AgentRun`；有幂等键、可查引用 |
| Task Run | core `TaskRunCoordinator` 语义的会话级任务运行（root 输入 + required 后台工作 + 结果续跑）；当前只在 CLI/desktop 接入，server 未接入（§3.4） |

### 0.3 文档治理

- 本文为 DRAFT，仅设计，不修改运行时代码、不创建迁移、不部署。
- §4 提供有区分度的多方案；推荐方案（D）在 §5 展开为详细设计；§8 为编号决策台账，§9 为需用户拍板的未决项。
- 外部证据按“标准规范 / 厂商文档 / 预印本或同行评议 / 开源文档 / 内部设计文档”标注类型与获取日期；未获取全文或未核实的断言单独列出（§2.3），不把二手转述当依据。

## 1. 业界最佳实践调研

调研日期：2026-12-21。证据类型按：**标准规范**（多方标准文本）/ **厂商文档**（官方产品文档）/ **开源文档** / **内部设计文档**。下表只记录本轮实际访问或核对到的内容；未核实项见 §2.3。检索受工具限流影响，部分来源是直接抓取官方页面正文而非搜索结果摘要。

### 1.1 逐来源对照

| 来源（类型） | 关键机制（原文事实） | 对本案的可借鉴点 | 明确不照搬的部分 |
|---|---|---|---|
| **A2A Protocol — Life of a Task / Specification / Streaming & Async**（标准规范，Linux Foundation；2026-12-21 抓取） | `Task` 有生命周期状态：SUBMITTED / WORKING / COMPLETED / FAILED / CANCELED / REJECTED / INPUT_REQUIRED / AUTH_REQUIRED；到达终态（completed/canceled/rejected/failed）后任务不可重启，后续交互必须同 `contextId` 新建任务；支持每任务创建 **push notification config**（webhook），配置“MUST persist until task completion or explicit deletion”；服务端“MUST attempt delivery at least once”，客户端“SHOULD process notifications idempotently”，允许重复投递；多条流对同一任务必须按生成顺序广播同一事件，关闭一条流不影响其他流；另有 Polling / Streaming 两种机制 | ① 事件/状态是**任务级、有终态且终态不可变**；② 订阅是绑定到具体任务的独立配置，独立于读取它的连接；③ 明确 at-least-once + 客户端幂等；④ “终态后不可复用、续做要新任务”与我们“ended 后触发订阅方新回合/新 run”一致 | 不把订阅模型绑在协议/webhook 上；我们是进程内 agent 间订阅，目标 sink 是 agent 执行而不是 HTTP 回调；不承诺顺序广播的传输层实现 |
| **Temporal — Workflow message passing（Java SDK）**（厂商文档；2026-12-21 抓取，页面 last-updated 2026-12-17） | Workflow 提供三种消息：Query（只读）、Signal（异步、可重复、持久写入 Event History，客户端调用返回只表示服务器接受）、Update（可校验、可返回结果、可等待接受/完成）；支持 External Signal（Workflow 间）与 **Signal-With-Start**（目标未运行则启动再投递）；信号可先于等待到达并被保存 | ① 区分只读查询 / 异步通知 / 有确认的写请求；② “信号先到、后等待也能被消费”正是我们要的“事件日志先落、订阅后建也能命中”；③ Signal-With-Start 对应“对已结束目标迟到订阅立即补触发 / 对未开始订阅方按需启动” | 不引入 Temporal 运行时，也不把订阅者实现成长期挂起等待的 workflow；我们的订阅不需要占用执行线程（§4.1 C2） |
| **Restate — Signals and external events**（厂商文档；2026-12-21 抓取） | 三种 durable coordination：Signal（可多次解析，每次 await 拿下一次）、Awakeable（一次性、带唯一 ID、外部可 resolve/reject，类似 task token）、Workflow promise（一次性、同 workflow 多 handler 可读）；三者都跨越重试与进程重启；Signal 可在 invocation 开始等待前到达并被持久保存；等待时可 suspend 释放资源 | ① **Once 订阅 ≈ Awakeable**：一次性、有唯一 id、命中即消费；② **重复订阅 ≈ Signal**：可多次命中；③ 事件/命令先持久化再等待是正确顺序 | 不引入其 durable execution 运行时；不把“挂起一个 invocation 等事件”作为默认实现（server run 池只有 10 个执行槽，见 §3.3） |
| **Inngest — `step.waitForEvent()`**（厂商文档；2026-12-21 抓取） | 持久化步骤可暂停等待匹配事件或超时：指定事件名、timeout、`match`（点路径字段相等）或 CEL `if` 表达式；等待与函数执行解耦，支持跨函数协调、人类审批；文档提醒并行 race 中落败等待不会被取消 | ① 事件匹配需有**明确过滤契约与超时**；② `match` 字段等值比任意表达式便宜、可验证；③ 等待不占执行资源 | v1 不引入任意表达式/条件语言（CEL），只做事件类型 + 少量白名单等值字段；不做跨任意事件总线的触发器 |
| **AWS Step Functions — Service integration patterns: Wait for a Callback with Task Token**（厂商文档；2026-12-21 抓取） | 把 Task Token 交给外部系统并暂停，外部以 `SendTaskSuccess` / `SendTaskFailure` / `SendTaskHeartbeat` 带 token 回调后继续；可配 `HeartbeatSeconds` 超时，超时则 `States.Timeout` | ① 一次性 token/去重凭据 + 显式成功/失败；② 超时与租约必须有一等公民 | 不做轮询或 token 回调协议；server 的 `AgentRunService.call` 每秒轮询 1s、最长 600s 的同步等待恰是我们要避免的形态（§3.3） |
| **AutoGen Core**（开源文档；2026-12-21 抓取） | runtime 管理 agent 身份与生命周期；通信分 direct message 与 broadcast；broadcast 抽象为 **Topic = (topic type, topic source)**，**Subscription 把 topic 映射到 agent ID**；有 `TypeSubscription`；发布到 topic 的消息按每条订阅向每个接收者投递一次；若目标 agent 不存在 runtime 会创建它 | ① subject 级“主题”让事件与具体观察者解耦（一个事件 → 多个订阅）；② 类型化订阅允许声明式匹配；③ 与 actor 语义一致：运行时负责路由 | 不照搬“runtime 自动创建 agent”的隐式行为；我们要求订阅方必须显式存在且可执行，避免幽灵 agent |
| **LlamaIndex Workflows**（开源文档；2026-12-21 抓取） | workflow 是事件驱动步骤模型：step 接收事件、返回事件，返回的事件按类型触发下一个 step；`StartEvent` / `StopEvent` / `InputRequiredEvent` / `HumanResponseEvent`；可由 context `send_event` 动态发事件、`collect_events` 聚合；运行前校验事件图（悬空消费者/生产者、无终止） | ① 事件与步骤按**类型**绑定、可静态校验；② `InputRequiredEvent` 等把“需要后续动作”显式化；③ 事件图验证思路可借用到事件目录/测试（每个事件类型必须有生产者与消费者声明） | 我们不把订阅者实现成 workflow step，也不要求订阅关系在设计期静态成图；订阅是运行时动态意图 |
| **LangChain — Multi-agent**（开源文档；2026-12-21 抓取） | 列 Subagents / Handoffs / Skills / Router 四种模式及成本对比：subagents 每次多 1 次模型调用；有状态模式在重复请求上省 40–50% 调用；明确提示“并非每个复杂任务都需要多 agent，单一 agent + 工具/提示常可达成” | **反方证据**：同步、短小、需要立即结果的调用应继续用 subagent / 同步等待，不应为它引入持久订阅与额外唤起；订阅应留给“跨回合、长时、需事后继续”的场景 | — |
| **Akka — Actor lifecycle: Watching Actors**（开源文档；2026-12-21 抓取） | `context.watch(other)` 后，被观察 actor 永久停止时观察者收到 `Terminated` 信号；可 `watchWith` 自定义消息、`unwatch` 取消；**终止消息的生成与“注册/终止”先后顺序无关：被观察者已终止时注册也会立即收到**；重复注册可能产生重复消息，不保证恰好一条 | ① “watch 已结束目标立即得到信号”是我们迟到订阅补触发的语义依据；② 明确不承诺恰好一次（at-least-once/可能重复），消费方须幂等；③ unwatch 对应 cancel | 不引入 actor 运行时；Terminated 是内存信号，我们需持久化与跨 pod |
| **Erlang/OTP — Processes: Monitors**（开源文档；2026-12-21 抓取） | `monitor(process, Pid)` 返回 Ref，被监控进程终止（或不存在）时发送 `{'DOWN', Ref, process, Pid, Reason}`（不存在时立即 `noproc`）；monitor 是单向的、多次调用相互独立、各自产生 DOWN；`demonitor(Ref)` 取消 | 与 Akka 互证：**单向观察 + 目标已死立即通知 + 取消显式**；监视不应改变被观察者行为 | 同上，不照搬进程信号机制 |
| **Microservices.io — Transactional outbox**（厂商/模式文档；2026-12-21 抓取） | 在同一数据库事务中写业务状态与 outbox 消息，独立 relay 负责转发；事务提交则消息必发、回滚则不写；relay 可能重复发布，因此消费者必须幂等（如按消息 ID 去重） | ① **事件写入与目标 run 终态更新同事务**（§5.4）；② 匹配结果写投递表作为本地 outbox，再由调度器触发（§5.7）；③ 明确“至少一次 + 幂等”而不是 2PC | 不引入独立消息代理；server 已在 2.0.304 移除 Redis 消息后端（提交 `c5201ec7f`），Kafka 仅用于可选的外部异步调用通道，不作为本机制前置 |
| **Kubernetes API Concepts — list/watch**（标准文档；2026-12-21 抓取） | 页面列出 `resourceVersion`、watch bookmarks、`410 Gone`、不可用 resourceVersion、list-then-watch、sharded list/watch 等语义；核心思路是带版本的一致性快照 + 增量 watch + 过期后重新列取校准 | ① 订阅/事件必须有版本/序号与“历史过期后重新校准”的语义；② 我们不在 v1 暴露裸 watch 游标，而用“持久事件表 + 订阅 `after_seq` + 周期对账”实现同样的不丢事件效果（§5.7） | 不复制 Kubernetes 的 watch 协议与缓存；资源量级完全不同 |
| **CloudEvents**（标准规范；2026-12-21 抓取 cloudevents.io） | 事件通用信封规范（id/source/type/time/schema 等属性），支持多协议绑定与 SQL 查询规范 | 事件信封字段设计遵循业界通用属性：唯一 `id`、`type`、`time`、`schemaVersion`、来源 subject；留作未来导出/桥接的兼容面 | v1 不引入 CloudEvents SDK 或外部代理；内部仍用类型化 Java model + JSONB payload |

### 1.2 归纳出的实践原则（→ 落入设计）

1. **发布方是运行时，不是模型**：A2A/Akka/Erlang/Temporal 都是如此；事件是事实，不是“模型说完成了”。
2. **Once 语义是“一次性凭据”（Awakeable/task token/Terminated）**，而“重复信号 / 主题订阅”是另一档能力：v1 默认 once，重复模式作为显式选项并需要额外排序约束（§5.7）。
3. **目标已结束/事件已发生后再订阅必须能命中**：Akka/Erlang 明确“注册与终止顺序无关”；Temporal/Restate 明确“信号先到可之后消费”；落地为事件日志单独持久化 + 订阅按 `subject_seq` 从 0 开始匹配（§5.7）。
4. **事件写入与状态转换同事务（outbox）**；匹配/投递另建持久记录；转发可能重复，消费方幂等。
5. **过滤要小而确定**：事件类型 + 白名单字段等值（Inngest `match` 的极简版）；无任意表达式引擎。
6. **at-least-once + 幂等 + 不保证恰好一次**：Akka 显式写明重复可能；A2A/Outbox 要求幂等；不要对用户宣称 exactly-once。
7. **订阅有 TTL / 超时 / 租约**：Awakeable、Step Functions heartbeat、Inngest timeout 都要求；过期语义显式（已匹配但未投递的承诺不等于过期取消，§5.7）。
8. **用对账（level-triggered）而不是一次性内存回调保证正确**：Kubernetes list/watch、outbox relay 都是“周期扫描 + 唯一键去重”；即时唤醒只降低延迟，不是正确性来源。

### 1.3 反方证据：什么情况下这套机制反而更差

- **同步短调用**：主 agent 需要马上拿到结果才能继续推理时，用现有 subagent（`TaskTool`）、同步 `AgentRunService.call`、或 A2A `SendMessage` 等待更便宜、延迟更低；订阅需要“目标执行完 + 至少一个调度周期 + 订阅方再跑一轮”，多一次模型调用（LangChain 文档也给出 subagents 多 1 次模型调用的成本）；用订阅做同步等待是误用。
- **每次进展都触发**：DeepSeek Super-agent 原型的消融数据（本仓 `docs/cn/design-agent-team.md:98-99` 转录）显示去掉订阅直通后 token 从 23.2M 变为 31.8M（+37%）、墙钟几乎不变（12.4→12.6 min，合成负载、样本少、证据强度低）。该读数既说明“程序直通”可能有价值，也提醒“逐 step 唤起订阅方”成本敏感；v1 只把低频里程碑事件纳入可订阅目录，不把 token/工具流式片段做成事件（§5.1）。
- **多 agent 失败模式**：MAST（arXiv:2503.13657）在 7 个框架的 1600+ 轨迹上归纳 14 种失败模式，核心类别包括系统设计问题、**inter-agent misalignment**、task verification；增加 agent 间消息/触发会引入新的失配面。因此本设计偏向：确定性路由、显式终态、有界上下文（只传事件摘录与引用，不倾倒整份 transcript）、可追溯（subscription/delivery/trigger 链），并且默认只在“结束”这类高价值节点触发。
- **静态已知编排**：如果流程在开发期就确定（B 完必定 C、无需运行时任意订阅），已有 workflow 节点/现有编排或直接在同一 prompt 里串行调用更简单；见 §4 方案 E。
- **成本/运维**：新增三张表 + 周期任务 + 触发回合是真实成本；若只需“跑完通知一下”，桌面已有的 task-run watch 或 `SessionCompletionNotifier` 式通知更轻。本设计解决的是“唤起另一个 agent 继续做事”，不是通知本身。

## 2. 学界论文与研究报告调研

### 2.1 论文 / 报告对照（仅基于本轮取得的摘要页/文档；证据强度按公开出版形态标注）

| 文献 | 类型 / 证据强度 | 核心结论（来自摘要/正文页） | 对本设计的含义 |
|---|---|---|---|
| Cemri et al., *Why Do Multi-Agent LLM Systems Fail?* arXiv:2503.13657v3（2025） | 预印本；MAST 标注由专家人工校验（κ=0.88）；1600+ 轨迹、7 框架 | 多 agent 性能收益常有限；构建 MAST 失败分类：14 种失败模式、3 大类（system design、inter-agent misalignment、task verification）；仅靠模型协作不足以自动变好 | 订阅/触发必须由确定性运行时承担匹配与投递；触发内容要可核对（事件摘录 + 引用），不能让“另一个 agent 靠自然语言猜发生了什么”；验收必须覆盖失败/错配路径 |
| Tran et al., *Multi-Agent Collaboration Mechanisms: A Survey of LLMs* arXiv:2501.06322（2025） | 预印本综述 | 用 actors / types（cooperation, competition, coopetition）/ structures（peer-to-peer, centralized, distributed）/ strategies / coordination protocols 刻画 MAS 协作；应用覆盖多域 | 本机制是“coordination protocol / structure”层的基础原语：任意有向订阅可表达中心化（主→子）与点对点（子→主或平级）协作；机制本身不规定组织结构，结构是调用方的事 |
| Wang et al., *A Survey on Large Language Model based Autonomous Agents* arXiv:2308.11432v7（2023/2025） | 预印本综述（期刊版 DOI 10.1007/s11704-024-40231-1） | 提出 LLM autonomous agent 的统一框架（profile/memory/planning/action 等）并系统回顾 | 研究关注点仍在 agent 内部能力；跨 agent 的运行时级生命周期订阅/触发属于系统基础设施空白，需要平台层解决而非 prompt 技巧 |
| Hong et al., *MetaGPT: Meta Programming for A Multi-Agent Collaborative Framework* arXiv:2308.00352v7（2024） | 预印本（ICLR 2024 相关） | 把标准化操作流程（SOP）编码进多角色流水线，以装配线方式拆分角色与子任务，减少朴素串联导致的级联幻觉 | 角色化流水线在 LLM 多 agent 中有效，前提是显式流程与确定交接；事件订阅是“等待上游产出→唤醒下游角色”的自然底座，但交接契约要结构化 |
| Gao et al., *AgentScope: A Flexible yet Robust Multi-Agent Platform* arXiv:2402.14034v2（2024） | 预印本 | 以消息交换为核心通信机制；提供内置/可定制容错；设计 actor-based 分布式框架，可在本地与分布式部署间转换并自动并行优化 | 多 agent 平台采用 actor/消息模型是成熟路线；本设计借 actor “监视终止”的语义（Akka/Erlang）但以数据库持久化实现跨 pod，不引入 actor 运行时 |
| Eugster, Felber, Guerraoui, Kermarrec, *The Many Faces of Publish/Subscribe*, ACM Computing Surveys 35(2), 2003（DOI 10.1145/857076.857078） | 同行评议综述（**仅书目与领域既有知识，本轮未抓取全文**） | 出版-订阅在空间、时间、同步上解耦；按订阅模型分 channel / subject(topic) / content / type-based 等 | 支撑“事件与订阅解耦、一对多、时间解耦”的架构选择；也提示 content-based 过滤代价高 → 我们采用类型枚举 + 少量等值条件的受限过滤 |
| Helland, *Life Beyond Distributed Transactions: An Apostate's Opinion*, CIDR 2007 / ACM Queue 2016 | 会议立场论文 / 同行评议（PDF 可访问，本轮未抽取正文细节） | 大规模系统不应依赖跨实体分布式事务；应以单实体原子性 + at-least-once 消息 + 幂等消费实现一致性 | 不要把“触发订阅方”与“目标运行结束”放入一个跨 agent 事务；用事件日志 + outbox 投递 + 幂等触发达到工程效果 |
| Garcia-Molina & Salem, *Sagas*, SIGMOD 1987 | 同行评议（PDF 可访问，本轮未抽取正文细节） | 长事务拆成子事务序列，失败用补偿动作处理，避免长时持锁 | 多 agent 长流程需要显式状态与补偿/失败终态，而非阻塞等待；呼应“ended 带 outcome、失败也要触发/可观察” |
| Hewitt, Bishop, Steiger, *A Universal Modular ACTOR Formalism for Artificial Intelligence*, IJCAI 1973 | 会议论文（仅书目，未抓取） | Actor 模型：消息传递、封装状态、并发实体可观察彼此生命周期 | 为“agent 作为并发实体，被观察其终止并收到通知”提供概念源头（Akka/Erlang 的 watch/monitor 是其工程化） |

### 2.2 综合判断

1. **学界共识不是“多 agent 越多越好”，而是“协作结构/协议与校验决定成败”**（MAST、多-agent 协作综述）。因此本设计刻意做成**小而确定的协议原语**（事件事实 + 订阅意图 + 至少一次投递 + 幂等触发），不内置 LLM 路由器、不替用户决定团队结构。
2. **“监视终止”在并发理论上是一等公民**（actor/monitor），其工程语义（已终止也能立即收到、单向、可取消、不保证恰好一次）几乎与我们的需求逐条对应；区别在于 agent 执行可能是跨进程、长时、可持久化的，所以需要把 Akka/Erlang 的内存信号升格为**数据库中的事件日志 + 投递表**。
3. **成本与失败研究都指向“低频、结构化、可验证的触发”**：只让“结束”等里程碑事件进入持久事件目录，触发 prompt 带稳定的结构化信封与引用，默认不触发订阅方去“读另一个 agent 的全部流水”。

### 2.3 未核实 / 证据边界

- FIPA ACL / Agent Management 规范页面本轮抓取返回 403，未引用其具体条文。
- Eugster 2003、Hewitt 1973 未抓取全文，仅作为领域常识级书目引用；Helland 与 Sagas PDF 可访问但本轮未逐页抽取正文（含 PDF 转储体积过大），只作方向性引用。
- MAST、多-agent 综述、LLM agent 综述、MetaGPT、AgentScope 仅核对摘要页与公开元数据，未做全文逐条核对；具体数字（如 κ=0.88、1600+ 轨迹）来自摘要页。
- 检索工具在部分查询上触发限流，部分条目靠直接抓取官方 URL 获得；本清单不代表穷尽检索。
- 内部旧调研：`docs/cn/analysis-deepseek-super-agent-vs-core-ai.md:355` 已指出“core-ai 的差距在子代理/会话之间如何共享事件，值得补一个事件层”；`docs/cn/design-desktop-session-lifecycle-subscriptions.md` §1.2 已否决内存事件订阅（`:92`）并采用持久关注 + Outbox（`:93`、`:115-120`）。这些是内部先例，不是外部证据。

## 3. core-ai 当前架构盘点（事实基线）

核对方式：逐文件读取 + 全仓 `rg` 枚举写入点/call site；行号以 HEAD `a8621c424` 为准。本节描述的是**现状**，不是提案。

### 3.1 core-ai 里已有的三层“生命周期事件”，粒度与用途各不相同

| 层 | 代表类型与触发点 | 粒度 / 频率 | 现有消费者与持久化 | 作为订阅事件源的适用性 |
|---|---|---|---|---|
| **① Agent 执行钩子 `AbstractLifecycle`** | `beforeAgentRun` / `afterAgentRun` / `afterAgentFailed` / `beforeModel` / `afterModel` / `beforeTool` / `afterTool` / `onModelResponse` / `onModelError`（`core-ai/src/main/java/ai/core/agent/lifecycle/AbstractLifecycle.java:24-88`）；在 `Node.aroundExecute` 中围绕每次 Node 执行调用（`core-ai/src/main/java/ai/core/agent/Node.java:242-254`） | 单次 `Agent.run` / 子 agent 执行；工具事件频率高 | 进程内同步回调；CLI 用其做 memory/run budget/hook（`core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java:309-312`），server 用其挂 `SandboxLifecycle`（`AgentRunBuilder.java:210-214`）。不持久化；回调抛异常会影响执行本身 | 适合作为**执行级（execution）事件**的发射点或未来子 agent 事件源；不能单独承担跨进程/崩溃恢复语义 |
| **② 会话事件 `AgentEventListener` / `AgentEvent`** | `TextChunkEvent`、`ReasoningChunkEvent`、`ToolStartEvent`、`ToolResultEvent`、`TurnCompleteEvent`、`ErrorEvent`、`StatusChangeEvent`、`PlanUpdateEvent`、`CompressionEvent`、`TaskStatusEvent`、`AgentWaitEvent`、`CustomEvent` 等（`core-ai-api/src/main/java/ai/core/api/server/session/AgentEventListener.java:6-61`，标记接口 `AgentEvent.java:6-8`） | 逐 token / 逐工具 / 逐回合；高频 | `InProcessAgentSession.dispatch` 分发给监听器，`dispatchTerminal` 在线性化终结点发 `TurnCompleteEvent`/`ErrorEvent` + `StatusChangeEvent`（`core-ai/src/main/java/ai/core/session/InProcessAgentSession.java:613-640,744-750`）；server 在 `SessionEventListenerWiring.attach` 挂 `TurnStateRegistry`、`ChatMessageService`、`SessionCompletionNotifier`、`SseEventBridge`（`core-ai-server/src/main/java/ai/core/server/session/SessionEventListenerWiring.java:17-31`） | 是 UI/SSE/消息持久化通道，**名称 `AgentEvent` 已被占用**；高频流式事件不适合做持久订阅事件；只有回合级终态可借鉴，但“turn_complete”不等于任务完成（见 §3.2 Task Run） |
| **③ Task Run 生命周期 `TaskRunCoordinator` / `TaskRunObserver`** | `onTaskRunRegistered` / `onTaskRunChanged` / `onTaskRunEnded`（`core-ai/src/main/java/ai/core/session/lifecycle/TaskRunObserver.java:9-18`；`TaskRunEnded` record `:6-17`）；由 `TaskRunCoordinator` 在 root admission、required 后台 job settle、continuation 记账后 emit（`TaskRunCoordinator.java:557-568`） | 会话级“一次 root 输入授权的持续运行 + 必需后台工作 + 结果续跑”的聚合；低频（终态唯一） | 仅 CLI/desktop 接入：`SessionLifecycleSource implements TaskRunObserver`（`core-ai-cli/src/main/java/ai/core/cli/appserver/SessionLifecycleSource.java:24,92,134-149`）写 `LifecycleJournal` 并向 desktop 发 `session/lifecycle`；desktop `SubscriptionService` 绑定 watch 后驱动通知 | **语义上最接近“agent 结束事件”**（包含 required 后台与续跑，避免把 turn end 误当完成）；但它在 server 侧完全未接通（见 §3.4），且只有会话内有意义 |

**结论**：core 已有“结束/终态”的素材，但没有一个**跨执行单元、可持久化、可被任意订阅方消费并触发执行**的事件模型；`AgentEvent` 这个名字已被会话 UI 事件占用，新模型必须用独立命名（§5.3 采用 `AgentLifecycleEvent`）。

### 3.2 已有“结束→触发/通知”先例与它们的边界

| 先例 | 机制（源码事实） | 能复用什么 | 为什么不够 |
|---|---|---|---|
| **core 后台任务通知回合（进程内、固定父子关系）** | `BackgroundTaskManager.notifyTerminal` 在后台 task 终结时：`taskRuns.taskSettled(...)` + `notificationQueued(...)` + `commandQueue.enqueueTaskNotification(xml)`（`core-ai/src/main/java/ai/core/session/BackgroundTaskManager.java:334-368`）；`InProcessAgentSession` 以 `TASK_NOTIFICATION` 模式取出，`executeTaskNotifications` 里 `agent.injectUserMessage(xml); agent.continueWithInjectedMessage();` 触发主 agent 继续（`InProcessAgentSession.java:383-415`），`notifyTask` 同理（`:573-586`） | 证明“agent 结束事件 → 触发另一个 agent 继续一轮”在 core 内可用 `injectUserMessage + continueWithInjectedMessage` 实现；队列按 mode 隔离、不混批（`SessionCommandQueue.java:23-24`） | 仅限同一会话、进程内、无持久订阅记录；通知 xml 只由后台任务生成，不能订阅任意目标；重启即丢，跨 pod 不成立，无取消/审计/TTL |
| **desktop/CLI Task Run Watch** | 事件落 `LifecycleJournal`（CLI）；订阅/投递落 desktop SQLite（`core-ai-desktop/src/main/observations/WatchStore.ts`、`SubscriptionService.ts`）；`lifecycle/bind` 原子绑定 run；设计文档 `docs/cn/design-desktop-session-lifecycle-subscriptions.md` §1.2（`:92` 否决内存订阅、`:93` 推荐持久关注+Outbox）、§1.4（`:115-120` Query/Signal、list-watch、Outbox） | 一次性绑定具体 run、已结束立即补发、TTL 60s–7d、unique 投递去重、恢复重放 | 交付目标是**原渠道 IM 通知**（设计 §9 明确首期不强制唤醒渠道 agent）；只存在于 desktop 主进程 + 本地 SQLite，不在 core、不在 server；目标只覆盖会话 Task Run，不覆盖 server `AgentRun` |
| **server `SessionCompletionNotifier`** | 监听会话 `TurnCompleteEvent`/`ErrorEvent`，长回合结束给用户配置的渠道发消息（`core-ai-server/src/main/java/ai/core/server/session/SessionCompletionNotifier.java:29-39,83-98,100-133`） | server 已能在一个 listener 里做确定性反应 | best-effort、按会话开关、全局目标、不是“订阅方 agent 继续做事”，也没有持久投递与幂等 |
| **`AgentRunService.call` / A2A 等待** | `call` 每秒轮询 `agent_runs` 直到终态或超时（`core-ai-server/src/main/java/ai/core/server/run/AgentRunService.java:42-44,142-188`）；A2A `SendMessage` 可等待，或 `returnImmediately` 拿 taskId 后 poll | 说明 server 调用方当前只有“同步等/轮询”两种方式 | 占用 HTTP/agent 线程；超时上限 600s；没有“结束后再唤起订阅方”的持久语义 |

### 3.3 server 的 AgentRun 执行模型与终态写入点

**模型与表**：`AgentRun` 字段 `id/agentId/userId/triggeredBy/status/input/output/transcript/artifacts/tokenUsage/error/errorStack/scheduleId/traceId/startedAt/queuedAt/completedAt`（`core-ai-server/src/main/java/ai/core/server/domain/AgentRun.java:11-52`）；状态 `PENDING/RUNNING/PAUSED/COMPLETED/FAILED/TIMEOUT/CANCELLED/SKIPPED/REJECTED`（`RunStatus.java:6-22`）；触发来源 `SCHEDULE/MANUAL/API/WEBHOOK/WORKFLOW`（`TriggerType.java:6-12`）；表 `app.agent_runs` 是“投影列 + `data JSONB` 单表”结构（`core-ai-server/src/main/resources/db/migration/V27__agent_runs.sql:1-24`）。

**执行模型（与订阅架构直接相关的三个事实）**：

1. **执行槽很少且明确禁止阻塞等待**：`AgentRunner` 固定 10 个线程、队列 backstop 500（`AgentRunner.java:52-66`）；`AgentRunBuilder` 给 run 的 `ExecutionContext` 设 `waitCapability(WaitCapability.DISABLED)`，注释写明“parked run 会占住 10 个槽之一而完成生产者拿不到线程”（`AgentRunBuilder.java:242-245`）。→ 订阅/继续绝不能靠“挂起一个 run 等事件”实现，必须是事件到达后再新建执行。
2. **run 是异步、可跨 pod 重建的**：`AgentRunner.run(...)` 先 `insert` PENDING run、做准入/建 sandbox，再 `CompletableFuture.runAsync(executeAsync)`（`AgentRunner.java:131-177`）；`executeAsync` 用 `markRunningIfPending` 从 PENDING 抢到 RUNNING（`:203-219,390-397`）。调用方拿到 runId 即返回，真正执行在池线程。
3. **同步等待路径存在但受限**：`AgentRunService.call` 最多等 `min(timeout+60, 600)` 秒、1 秒轮询一次（`AgentRunService.java:42-44,166-188`），仅适合短同步调用形态。

**`AgentRun` 所有状态写入点（必须全部覆盖，否则“结束事件”会漏）**：

| # | 写入点（file:line） | 转换 | 备注 |
|---|---|---|---|
| 1 | `AgentRunner.markRunning`（`AgentRunner.java:390-397`）→ `PgAgentRunStore.markRunningIfPending`（`PgAgentRunStore.java:98-101`） | PENDING → RUNNING | 发 `agent.run.started` 的锚点 |
| 2 | `AgentRunBuilder.updateRunStatus`（`AgentRunBuilder.java:316-345`）→ `PgAgentRunStore.replaceIfUnfinished`（`PgAgentRunStore.java:70-85`） | RUNNING/PENDING → COMPLETED / FAILED / TIMEOUT | 覆盖正常完成（`AgentRunner.java:285-295`）、MaxTurns 视为 COMPLETED（`:247-251`）、异常 FAILED（`:253-256`）、超时 TIMEOUT（`:409-415`）、future 兜底失败（`:163-166,317-323`）、`executeLLMCall` 失败（`:311-314`） |
| 3 | `AgentRunner.executeLLMCall` 成功分支直接 `replaceIfUnfinished`（`AgentRunner.java:297-310`） | PENDING/RUNNING → COMPLETED | 不经过 `AgentRunBuilder`，易漏 |
| 4 | `AgentRunner.cancel` → `cancelIfUnfinished`（`AgentRunner.java:334-338`、`PgAgentRunStore.java:104-107`） | RUNNING/PENDING → CANCELLED | 用户/接口取消 |
| 5 | `AgentRunner.rejectRun` → 无条件 `replace`（`AgentRunner.java:381-388`） | PENDING → REJECTED | 准入拒绝 |
| 6 | `AsyncAdmissionService.persistNewInvocation` 插入 PENDING（`AsyncAdmissionService.java:284-291`）；`AsyncInvocationWorker` 调 `markRunningIfPending`（`AsyncInvocationWorker.java:292`） | → RUNNING / 终态由 finalizer 写 | 异步调用共用 `app.agent_runs` |
| 7 | `AsyncInvocationFinalizer` 调 `cancelIfUnfinished` / `failIfUnfinished` / `syncAgentRun → replaceIfUnfinished`（`AsyncInvocationFinalizer.java:111-152,186-207`） | → CANCELLED / FAILED / 终态 | **已在 `transactionRunner.runInTransaction(...)` 内**（`PgAsyncTransactionRunner.java:19-29`） |
| 8 | `StaleRunCleanupService.reconcile` / `fail` 调 `reconcileIfUnfinished` / `failIfUnfinished`（`StaleRunCleanupService.java:119-130`；`PgAgentRunStore.java:153-166`） | 僵死 run → COMPLETED/FAILED（含 `interrupted`） | 清理任务兜底，必须也能产生 ended 事件，否则崩溃的 run 永远不触发 |
| 9 | `AgentScheduler.recordSkippedRun` 直接 `insert` SKIPPED（`AgentScheduler.java:127-140`） | 新建即终态 SKIPPED | 不经过 `AgentRunner.run(...)`，易漏 |

**工程约束（核心-ng 事实）**：`Database.beginTransaction()` 使用 ThreadLocal 连接且**不支持嵌套事务**（`d:\core-ng-project\core-ng\src\main\java\core\framework\internal\db\TransactionManager.java:47-49` 抛 `nested transaction is not supported`；`Database.execute` 在已有事务线程内自动加入同一连接，见 `TransactionManager.java:30-40`）。因此“状态更新 + 事件追加”的同事务实现必须遵守：**已被外层事务包裹的调用点（#7 及 `AsyncAdmissionService`）不能再 `beginTransaction`；没有事务包裹的调用点（`AgentRunner`/清理任务等）必须由统一 transition 入口开启事务**。这一点决定了 §5.4 的落点形状。

### 3.4 server 会话管线的现状（决定 v1 目标类型的取舍）

- 每个会话一个 `InProcessAgentSession`，挂在 `AgentSessionManager.sessions`（`AgentSessionManager.java:63`）；事件监听器装配见 `SessionEventListenerWiring.attach`（`SessionEventListenerWiring.java:17-31`），**没有** `TaskRunObserver`。
- 跨 pod 命令走 `CommandPublisher.publish`：未归属会话可本地 claim，否则写 `messaging.commands` 由 owner pod 消费（`core-ai-server/src/main/java/ai/core/server/messaging/CommandPublisher.java:28-47`）；`PgCommandQueue.claim` 已使用 `FOR UPDATE SKIP LOCKED`（`PgCommandQueue.java:15-45`）。`CommandType` 现值见 `CommandType.java:6-23`。
- `InProcessCommandHandler.handleSendMessage` 最终调用 `session.sendMessage(...)`（`InProcessCommandHandler.java:148-190`），而 `InProcessAgentSession.sendTrackedMessage` 在回合活跃时会**steer 当前回合**（`InProcessAgentSession.java:181-189`）；`handleTaskNotification` 则通过 `claimNotificationDelivery` 去重后调 `session.notifyTask(...)` 入队（`InProcessCommandHandler.java:202-222`，`InProcessAgentSession.java:573-586`）。→ 面向订阅的事件触发**必须新增独立命令类型与队列模式**，不能复用 `SEND_MESSAGE`（否则会 steer 用户当前回合）。
- **server 没有接入 Task Run admission**：全仓 `openRoot(` 调用只在 CLI（`core-ai-cli/src/main/java/ai/core/cli/appserver/SessionRunApi.java:42`、`EngineSessionMessageForwarder.java:30`、`EngineScheduler.java:358`）；`setObserver` 也只在 CLI（`SessionLifecycleSource.java:92`）。server 会话中 `TaskRunCoordinator.changeLocked` 在 `active == null` 时直接返回 null（`TaskRunCoordinator.java:500-502`），因此今天 server 会话既不会产生 `task_run.*` 注册事件，也不会有“会话任务真正结束”的聚合事实。→ 把“会话 Task Run”作为 v1 订阅目标需要先补 server 侧 admission/observer 接线（P1），v1 不能假装它已可用。

### 3.5 server 持久化与运维设施

- 数据库只依赖 PostgreSQL；最新迁移为 `V76__skill_namespace_transfer.sql`（`core-ai-server/src/main/resources/db/migration/`），且 server 启动自动执行 Flyway（提交 `5e9f2ee32`）→ 本设计新增迁移应为 **`V77__agent_event_subscription.sql`**。
- 定时任务用 core-ng `Module.schedule().fixedRate(name, bind(Job.class), Duration)` 注册（例：`core-ai-server/src/main/java/ai/core/server/AsyncInvocationModule.java:61`），模块在 `ServerApp` 中 `load(...)`（`ServerApp.java:66` 附近）。
- 实体/视图遵循 core-ng 约束：无 primitive、无 `Object` 类型字段，动态 JSON 用 `data::text` + `JsonUtil`（例：`PgAgentRunStore.java:25-47`）；数据库枚举需 `@DBEnumValue`，WebService 视图枚举需 `@Property`，两者不能混用。
- 事务边界：`PgAsyncTransactionRunner` 展示的事务形态（`core-ai-server/src/main/java/ai/core/server/async/PgAsyncTransactionRunner.java:19-29`）；`PgCommandQueue` 展示的 DB 队列/租约形态（`FOR UPDATE SKIP LOCKED`、lease/attempts/available_at）可直接作为 matcher/dispatcher 的工程范式。

### 3.6 缺口定位（一句话）

server 有**权威的 `AgentRun` 状态机与持久表**，但：① 状态转换不产生独立、可回放的领域事件；② 没有任何“订阅另一个 agent 生命周期”的持久记录；③ 没有任何把“事件命中”可靠变成“触发订阅方执行”的投递/触发机制；④ core 也没有跨执行形态的事件信封、订阅模型与协调器 SPI。§4 的方案与 §5 的设计正是围绕这四个缺口。

## 4. 结合第一性原理与 core-ai 架构的多方案对比

### 4.1 架构约束清单（方案筛选的硬条件）

| 编号 | 约束 | 依据 |
|---|---|---|
| C1 | 事件信封、订阅模型、匹配/协调逻辑、存储与触发 SPI 必须在 `core-ai` 内可复用，不能写在 desktop 或 server controller 里 | 用户要求“订阅发生在 core-ai 底层” |
| C2 | 不允许用“挂起一个 run / 线程等事件”实现订阅 | §3.3：`AgentRunner` 10 线程池 + `waitCapability DISABLED`（`AgentRunBuilder.java:242-245`） |
| C3 | server 持久化事实与队列以 PostgreSQL 为准；不依赖 Redis 消息后端，Kafka 只作为可选的外部异步通道 | 提交 `c5201ec7f` 移除 Redis 后端；PG 队列已有 `SKIP LOCKED` 范式（`PgCommandQueue.java:15-45`） |
| C4 | 不支持嵌套事务；事件追加与 run 状态更新同事务时必须加入调用方已有事务或由统一入口开启事务 | §3.3 的 `TransactionManager.java:47-49` |
| C5 | 触发目标 agent 的方式未定，订阅机制不得绑定到某个调用入口 | 用户原话“暂时不定什么trigger方式”；事件源绑定到 `AgentRun` 状态转换而非某个 API |
| C6 | 触发订阅方会话时不得 steer 用户正在进行的回合 | §3.4：`sendTrackedMessage` 在 turn active 时会 steer（`InProcessAgentSession.java:181-189`） |
| C7 | v1 订阅目标限定在已存在完整生命周期的 `AgentRun`；会话 Task Run 等 server admission 接通后再扩展 | §3.4：server 不调 `openRoot`、不设 `TaskRunObserver` |
| C8 | 不复用/不重命名现有 `ai.core.api.server.session.AgentEvent`（UI 会话事件标记）；新模型独立命名 | §3.1 |
| C9 | 匹配、投递、幂等由确定性程序完成；LLM 只决定“订什么/命中后做什么”，不参与“是否命中/是否已投递”的判定 | §1、§2；desktop 设计 §1.1（`:74-78`） |
| C10 | 多租户权限、配额、数据边界与现有 AgentRun 保持一致：订阅方以自己的身份运行，目标输出是不可信数据 | `AgentRunService.checkRunAccess`（`AgentRunService.java:254-270`）、`AgentRunService.trigger` 权限/配额步骤（`:71-87`） |

### 4.2 候选方案（按区分度给出：事件存哪、订阅存哪、怎么匹配、失败怎么办）

#### 方案 A（最便宜候选）：零新机制 —— 同步等待或 LLM/定时轮询

- **做法**：A1 调用方在同一回合内同步等待目标结果（`AgentRunService.call`、A2A 同步 `SendMessage`、`TaskTool` 子 agent、core `wait` 工具）；A2 让模型在后续回合自己调查询接口，或建定时任务每 N 秒查一次 `GET /api/runs/:id`。
- **事件/订阅存储**：无（A2 可能有定时任务配置）。
- **保证**：A1 只在调用存活且目标在等待窗口（≤600s，`AgentRunService.java:42-44,169-188`）内结束时拿到结果；A2 依赖模型记得查、周期延迟、每次消耗 token，且无法保证“恰在结束后”继续。
- **成本**：零平台代码；A1 占线程/回合；A2 持续 token 与垃圾查询。
- **适用/否决**：短同步子任务继续保留 A1；作为用户要求的“跨 agent、跨回合、结束后继续”的通用答案被否决（无法覆盖崩溃、超过 600s、调用方回合已结束、多订阅者）。

#### 方案 B：进程内事件总线 + 回调（内存订阅）

- **做法**：core 增 `AgentEventBus`，run 结束/生命周期钩子里 `publish(event)`，订阅者监听器在进程内直接调起订阅方（或入内存队列）；可选把订阅配置落 DB 但匹配与触发全在内存。
- **事件/订阅存储**：事件不落盘；订阅最多落配置表，内存注册表是事实来源。
- **保证**：零延迟；但注册与终止竞态、进程/pod 崩溃丢事件、跨 pod 不可见、无重放/审计/重试/取消后一致性；订阅先于事件还是事件先于订阅会漏一边。
- **成本**：最低（几天工作量）。
- **适用/否决**：只适合单进程 Demo 或纯 UI 进度广播；**desktop 设计已明确否决**（`design-desktop-session-lifecycle-subscriptions.md:92`）；不满足 R5/R6/R8，否决。

#### 方案 C：持久订阅 + 发射点直接匹配（“事件不单独持久化”）

- **做法**：新增 `agent_subscriptions` 表；在目标 run 终态更新事务里顺带查询 `ACTIVE` 订阅，命中则（a）在同事务写一条触发任务/或（b）调用触发 sink。事件本身不存历史；对“订阅时目标已结束”，在订阅创建时检查 `agent_runs.status` 直接生成一次投递；若将来要支持“开始/工具/阶段”等更多事件，每种事件都要有自己的历史来源或即时通知。
- **事件/订阅存储**：只有订阅（+可能的触发 outbox），没有独立事件日志。
- **保证**：能解决“一次性的结束通知/触发”，可以做到同事务不丢（若触发也写表）；但：
  - 无法回答“该目标发生过哪些事件”，迟到订阅无法对非终态事件补触发（满足不了“任意事件”的可演进要求）；
  - 每个事件源都要重复实现“创建订阅竞态/已发生补发”逻辑（没有统一事件日志可查）；
  - 事件审计、回放、独立保留期、事件与订阅解耦都不成立（用户明确要求分开持久化）；
  - 事件历史与订阅表互相耦合，未来导出到 trace/analytics 或加新订阅方需要改业务表写路径。
- **成本**：两张表以内、比 D 少一个 matcher 扫描阶段。
- **适用/否决**：若把需求收缩为“目标 run 结束时通知我一次”（桌面 watch 的最小版）可选；对当前“任意生命周期事件 + 分开持久化 + 可回放”的目标被否决，保留为 **D 的退化形态**（D 在无订阅者也记事件，因此天然覆盖 C 的能力）。

#### 方案 D（推荐）：独立事件日志 + 独立订阅记录 + 独立投递 Outbox；core 协议与协调器 + server PostgreSQL 适配

- **做法（三张表三个职责 + 一个周期协调器）**：
  1. **Event**：`app.agent_events`，append-only 生命周期事实；由事件源在**与 run 状态转换同一事务**内追加（outbox 思路）。subject 内单调 `subject_seq`（append 事务内按 subject 串行分配，见 §5.4）；唯一 `(subject_type, subject_id, dedupe_key)` 防止状态写入路径重复发同一事件。事件独立保留（默认 30 天 > 订阅最长 TTL）。
  2. **Subscription**：`app.agent_event_subscriptions`，持久关注意图：订阅方端点、owner、目标 subject、事件类型/可选 outcome 过滤、once/recurring、后续指令、TTL、状态、幂等创建键。
  3. **Delivery**：`app.agent_event_deliveries`，匹配结果与触发 outbox：唯一 `(subscription_id, event_id)`；状态 `PENDING → SENDING(lease) → DISPATCHED | FAILED | CANCELLED`；重试次数/退避/可用时间/租约/触发引用（新 runId 或会话命令 id）。
  4. **Matcher/Dispatcher**：core 内 `AgentEventSubscriptionCoordinator` 定义“候选查询 → 过滤 → 建投递 → 领取投递 → 调 `AgentTriggerSink`”的算法与不变量；server 用 PG 实现存储并提供 `Job` 周期执行（默认 1s）/ 事务内 `afterCommit` 唤醒（延迟优化）。`FOR UPDATE SKIP LOCKED` + 租约保证多 pod 安全。
  5. **Trigger sink**：core SPI；server 提供两个：`SESSION`（新命令类型经 `CommandPublisher` 跨 pod 到会话 owner，入独立队列模式，不 steer）与 `AGENT`（新建 `AgentRun`，`TriggerType.SUBSCRIPTION` + `idempotency_key = deliveryId` 唯一索引）。触发消息由 core `AgentEventTriggerPrompt` 用确定性模板渲染（指令 + 结构化事件摘录 + 引用，明确数据边界）。
- **事件/订阅存储**：三张独立表 + `app.agent_runs` 新增 `idempotency_key`；事件与订阅物理、生命周期、保留期全部独立；新增订阅者或新事件类型不需要改事件表结构。
- **保证与失败语义**：任何“事件已提交但 matcher/dispatcher/触发未完成”的状态都可由下一次周期扫描收敛；重复投递被 `(subscription_id,event_id)` 与 sink 幂等键吸收；无内存回调依赖，重启/多 pod/注册时序安全；迟到订阅能从事件日志命中已发生的 ended；at-least-once + 恰好生效一次；可观测、可取消、可过期。
- **成本**：三张表 + 一个 Job + 两个 sink + core 新包；实现量中等；但每一部分都直接对应 R1–R8，且没有外部基础设施。
- **结论**：推荐。它吸收了 A2 的过滤/超时、Akka/Erlang 的 watch-after-terminated、Temporal/Restate 的“事件先于等待仍可消费”、Outbox 的同事务与幂等、K8s 的周期校准；同时避开它们的重型运行时。

#### 方案 E：复用现有 Workflow 引擎（静态 DAG 编排）

- **做法**：把“B 结束后跑 C”写成一个 Workflow：Agent 节点 B → Agent 节点 C；依赖 workflow 的 journal/lease/重试（`core-ai-server/src/main/java/ai/core/server/workflow/` 已有 `WorkflowRunner`、`StoreAgentRunGateway`、节点 journal）。
- **事件/订阅存储**：无事件订阅；编排意图是 workflow 定义/run 状态。
- **保证**：静态流程可恢复、可重试；但无法表达运行期任意 agent 对任意目标实例的动态订阅（多个订阅者、订阅目标在运行中决定、订阅方是已有会话要继续上下文）；目标 `AgentRun` 并非 workflow 子节点时也没有接入点；会话上下文/不 steer 语义不在 workflow 模型内；不满足 R1/R2/R3。
- **适用/否决**：不拒绝 workflow 以后作为 `AgentTriggerSink` 的一种（事件触发 workflow run），但作为本机制本体否决。

#### 方案 F：外部 durable execution / 事件总线（Temporal / Restate / Kafka/NATS）

- **做法**：引入 Temporal（Signal/Update/Signal-With-Start + child workflow）、Restate（Awakeable/Signal/workflow promise）或 Kafka/NATS JetStream（主题、consumer group、offset）承载事件与订阅；订阅方以 durable workflow / consumer 形式等待。
- **事件/订阅存储**：外部系统；可能需要镜像 DB 状态。
- **保证**：成熟的重试/定时器/持久信号；但需要部署与运维新基础设施（server 当前 Kafka 仅作为可选的外部异步调用通道且默认关闭，Redis 后端已移除）；core-ai 的 agent 执行不是 durable event-sourced 模型，接入要重写执行栈；对“每 run 2 条左右生命周期事件”的量级严重过重；迁移与本地/CLI 复用也成问题。
- **适用/否决**：作为长期规模化的可替换存储/总线适配器（保持 SPI 即可）保留；v1 否决。

### 4.3 对比总览

| 维度 | A 同步/轮询（最便宜） | B 内存总线 | C 持久订阅+直发（无事件日志） | **D 事件日志+订阅+投递（推荐）** | E Workflow 静态编排 | F 外部 durable/总线 |
|---|---|---|---|---|---|---|
| 新增持久化 | 0 | 0~1 表 | 1~2 表 | 3 表 + 1 列 | 0（复用 workflow 表） | 外部系统 |
| 事件与订阅分开持久化（R4） | ✗ | ✗ | 部分（无独立事件） | ✓ | ✗ | 视实现 |
| 任意/可扩展事件类型（R1） | ✗ | 仅在线 | 仅能逐事件源硬编码补发 | ✓ 事件目录扩展不改表 | ✗ | ✓ |
| 迟到订阅可命中已发生事件（R5） | ✗ | ✗ | 仅终态特判 | ✓ 由事件日志匹配 | ✗ | 取于保留期配置 |
| 跨 pod / 崩溃恢复（R5/R6） | ✗ | ✗ | 部分（直发若在发射 tx 内写 outbox 可） | ✓ 周期对账 + lease | ✓（workflow 内） | ✓ |
| 重复投递不重复生效（R6） | n/a | ✗ | 需自建 | ✓ 唯一键 + sink 幂等 | 部分 | ✓（需幂等） |
| 不占执行线程（C2） | ✗ 同步等 | ✓ | ✓ | ✓ | ✓ | ✓ |
| 不 steer 用户回合（C6） | n/a | n/a | 取决于实现 | ✓ 独立命令/队列模式 | n/a | n/a |
| core 底层可复用（C1/R8） | ✗ | 可 | 部分（逻辑耦合事件源） | ✓ core 模型+SPI+协调器 | 仅 server workflow | ✗ 绑外部 |
| 复杂度/运维 | 极低 | 低 | 中 | 中 | 中（但模型不匹配） | 高 |
| 结论 | 保留给同步短任务 | 否决 | 否决不满足目标；为 D 退化 | **推荐** | 仅作未来 sink/消费方 | 留作未来 SPI 适配 |

### 4.4 推荐结论

选择 **方案 D**，理由压缩为四句：

1. 它是唯一同时满足 **R1–R8** 且不引入新基础设施的方案（PG 单库、core 无依赖、无阻塞运行）。
2. 它把“正确性”放在 **持久事实 + 周期对账 + 唯一键** 上，而不是内存回调或事件发射顺序；即使订阅与事件并发提交、pod 崩溃、多 pod 同扫，也不会漏或重复生效（§5.7 有逐条竞态分析）。
3. 它天然支持用户强调的 **事件与订阅分开持久化**：事件保留期、订阅状态机、投递执行记录三者互不耦合，迟到订阅/多订阅者/审计/未来导出都成立。
4. 它是“薄原语”：匹配和触发都在程序里，不引入 LLM 路由或外部引擎；未来可以把 sink 扩展成更多类型（workflow、A2A、desktop），把存储适配成 Kafka/Temporal，而不改变语义。

下面 §5 用方案 D 落地完整设计。

## 5. 推荐方案（D）详细设计

本章内的类名、表名、字段名、配置名均为**提案**，实现时可按仓库规范微调；语义与不变量是契约。

### 5.1 总体架构与职责分层

```text
┌────────────────────────────── core-ai（纯 Java，无 server / DB 依赖） ──────────────────────────────┐
│  ai.core.event                                                                                    │
│    AgentLifecycleEvent（信封）/ AgentLifecycleEventTypes（类型常量）/ NewAgentEvent                   │
│    AgentEventSubscription / SubscriptionMode / SubscriptionState / AgentEventFilter（纯函数匹配器）  │
│    AgentEventSubscriptionCoordinator（match/dispatch 算法与不变量，经 SPI 访问存储）                  │
│    AgentEventTriggerPrompt（确定性触发消息渲染：事件摘录 + 订阅指令，数据/指令边界）                     │
│    SPI: AgentLifecycleEventStore / AgentEventSubscriptionStore / AgentEventDeliveryStore /         │
│         AgentTriggerSink                                                                          │
│    （可选）AgentLifecycleEventLifecycle extends AbstractLifecycle：给 Agent.run 级事件源用；v1 server │
│              不启用，避免与 AgentRun 事件重复（§5.4）                                                  │
└───────────────────────────────────────────────────────────────────────────────────────────────────┘
                 ▲ 实现 SPI / 定时驱动                                    ▲ 调 core coordinator 的语义
┌──────────────────────────────────────────── core-ai-server ─────────────────────────────────────────┐
│  ai.core.server.event                                                                              │
│    AgentRunLifecycleTransitions —— AgentRun 的唯一状态转换入口（状态更新 + 事件同事务）                 │
│    PgAgentLifecycleEventStore / PgAgentEventSubscriptionStore / PgAgentEventDeliveryStore（PG 表）   │
│    AgentEventSubscriptionService（订阅创建/取消/查询 + 权限、TTL、幂等校验）                            │
│    AgentEventDispatchJob（fixedRate，默认 1s：matching → claim → trigger → recover/expire）           │
│    SessionAgentTriggerSink → CommandPublisher(CommandType.AGENT_EVENT_TRIGGER)                       │
│        → InProcessCommandHandler → session.enqueueEventTrigger(...)   [core 新 CommandMode.EVENT_TRIGGER]│
│    AgentRunTriggerSink → AgentRunService.triggerFromSubscription(...)                                 │
│        → AgentRunner.runAs(..., TriggerType.SUBSCRIPTION, idempotencyKey = deliveryId)                │
│    Flyway V77 + AgentEventStoreModule（ServerApp load）                                               │
└───────────────────────────────────────────────────────────────────────────────────────────────────┘
        ▲ 读取/写入 app.agent_runs                                      ▲ messaging.commands（跨 pod 会话命令）
        │                                                               │
   目标 AgentRun 的状态转换（AgentRunner / AsyncInvocationFinalizer / 清理任务 / Scheduler 等，§3.3 表）
```

| 组件 | 负责 | 禁止承担 |
|---|---|---|
| core `AgentEventSubscriptionCoordinator` | 纯匹配（事件类型/outcome/afterSeq）、once 消费、按订阅有序投递、租约/重试状态机的算法与不变量；经 SPI 做出所有决策 | 不直接连 DB/HTTP；不渲染或调用具体 agent 执行器 |
| core `AgentEventTriggerPrompt` | 将（订阅指令 + 事件信封 + 有界摘录）确定性渲染为触发消息（用于会话回合或新 run 输入），明确 system-generated 数据边界 | 不做 LLM 调用；不把目标完整 transcript/tool 参数塞入 |
| server `AgentRunLifecycleTransitions` | 所有 `AgentRun` 状态转换的唯一入口；在事务内更新状态并追加对应事件（dedupe）；返回是否抢到转换 | 不承载业务逻辑；不允许绕过它直接写终态（§5.4 测试守门） |
| server PG stores | 三张表的读写、`subject_seq` 分配（subject 级互斥）、候选查询、lease claim（`SKIP LOCKED`） | 不在 SQL 里写业务状态机判断（匹配规则在 core `AgentEventFilter`） |
| server `AgentEventSubscriptionService` | 身份推导（从当前执行上下文而非调用方任意参数）、目标可读校验、TTL/幂等/过滤校验、调用 store | 不做匹配/投递；不把订阅登记在目标 run 上 |
| server `AgentEventDispatchJob` | 周期驱动 coordinator：建投递、领取并调用 sink、恢复过期租约、过期订阅/历史清理 | 不在内存里保存“待触发”事实；不依赖即时回调保证正确 |
| `SessionAgentTriggerSink` | 生成会话触发命令并经 `CommandPublisher` 路由到 session owner pod；消息体带 `deliveryId`/事件元数据/确定性 prompt | 不直接 `session.sendMessage`（会 steer）；不直接跨 pod 调内存对象 |
| `AgentRunTriggerSink` | 以订阅方 owner 身份校验并创建新 `AgentRun`（`TriggerType.SUBSCRIPTION`，幂等键） | 不绕过权限/配额；不继承目标的身份或 sandbox |

### 5.2 概念模型与不变量

**身份**：

- `event_id`：`evt_<uuid>`；信封 `schema_version` 从 1 起；`type` 为带命名空间与版本化语义的字符串（如 `agent.run.started`、`agent.run.ended`）。
- subject：`subject_type` + `subject_id`（v1 仅 `agent.run` / `AgentRun.id`，见 D1）；同一 subject 的事件由 `subject_seq`（从 1 递增）严格排序。
- 订阅方：`subscriber_kind ∈ {SESSION, AGENT}`；`SESSION` 时 `subscriber_id = sessionId` 且 `owner_user_id` 为会话 owner；`AGENT` 时 `subscriber_id = agentId` 且 `owner_user_id` 为触发 run 的发起用户（由服务端从当前执行上下文推导，见 §5.6）。
- 订阅：`subscription_id = sub_<uuid>`；创建幂等键 `(owner_user_id, idempotency_key)` 唯一（为空不参与）。
- 投递：`delivery_id = dlv_<uuid>`；唯一 `(subscription_id, event_id)`；触发引用 `trigger_kind ∈ {SESSION_COMMAND, AGENT_RUN}` + `trigger_ref`。

**不变量**：

| 编号 | 不变量 |
|---|---|
| I1 | 生命周期事实只由运行时（事件源）发布；模型不能发布/改写 `agent.run.started` / `agent.run.ended`。 |
| I2 | 事件是不可变事实：只追加不更新；同一 `(subject_type, subject_id, dedupe_key)` 至多一条；一个 `AgentRun` 至多一条 `agent.run.ended`。 |
| I3 | 事件追加与该 `AgentRun` 产生该事实的状态转换处于同一 DB 事务：状态提交 ⇔ 事件已写入；无“状态变了但没事件”或“有事件但状态回滚”。 |
| I4 | 匹配只读取已持久化的 `Event` 与 `Subscription`（加投递去重表）；不依赖内存注册表或事件发射时的即时查询。→ 注册顺序无关、崩溃可恢复。 |
| I5 | 订阅针对的是一个具体 subject 实例，默认 `after_seq = 0`，覆盖事件日志保留范围内该 subject 的全部事件（含订阅提交之前已发生的事件）；`from_now=true` 时在 subject 级互斥下取当时最大 `subject_seq` 作为 `after_seq`（§5.7.2）。 |
| I6 | `ONCE` 订阅至多产生一条投递：命中第一个匹配事件（按 `subject_seq`）时 `ACTIVE→MATCHED`（CAS），之后不再匹配；`RECURRING` 订阅保持 `ACTIVE`，每个匹配事件至多一条投递，且同一订阅同时最多一条未完成投递（保证按 `subject_seq` 顺序触发，§5.7.4）。 |
| I7 | 投递至少一次：`PENDING` 行在租约到期后可被重领；对同一投递的重复触发由 sink 幂等键吸收；不承诺端到端 exactly-once。 |
| I8 | 订阅过期/取消只阻止**未来匹配**与**尚未开始的投递**；已经写入的 `PENDING` 投递若未被显式取消，则属于已承诺的触发，继续投递（避免“命中后刚好过期就静默丢失”）。 |
| I9 | 触发以订阅方自己的主体身份与配额执行：`SESSION` 用会话 owner 的 userId 发命令；`AGENT` 用订阅登记的 `owner_user_id` 走 `AgentRunService` 同等校验。观察不授予任何目标权限。 |
| I10 | 触发消息中目标输出/错误是**不可信数据**（有界、截断、分隔），订阅指令才是“要做什么”；触发链有因果深度上限与自触发保护（§5.9）。 |

### 5.3 core-ai 底层设计（`ai.core.event`，提案）

#### 5.3.1 事件信封与类型

```java
package ai.core.event;

public record NewAgentEvent(
        String type,
        String subjectType,
        String subjectId,
        String dedupeKey,
        int schemaVersion,
        Instant occurredAt,
        Map<String, Object> payload) {
}

public record AgentLifecycleEvent(
        String eventId,
        String type,
        String subjectType,
        String subjectId,
        long subjectSeq,
        String dedupeKey,
        int schemaVersion,
        Instant occurredAt,
        Map<String, Object> payload) {
}

public final class AgentLifecycleEventTypes {
    public static final String AGENT_RUN_STARTED = "agent.run.started";
    public static final String AGENT_RUN_ENDED = "agent.run.ended";
    public static final String AGENT_RUN_PREFIX = "agent.run.";
    private AgentLifecycleEventTypes() {}
}
```

- 新模型使用 `AgentLifecycleEvent` 而非 `AgentEvent`，避开已存在的 UI 会话事件标记接口（`core-ai-api/.../AgentEvent.java:6-8`）。
- core 模型允许 `Map<String, Object> payload`（core 不是 DB entity/view）；**server 的 Pg 行实体不得出现 `Object`/`Map<String,Object>`**，payload 以 `data::text` 的 JSON 字符串存取后映射（§5.5.3）。
- 类型常量 + 前缀通配（`agent.run.*`）支持；v1 目录见 §5.4.4，流式 token/工具片段不进入事件目录。

#### 5.3.2 订阅模型与过滤器

```java
package ai.core.event;

public enum SubscriberKind { SESSION, AGENT }
public enum SubscriptionMode { ONCE, RECURRING }
public enum SubscriptionState { ACTIVE, MATCHED, CANCELLED, EXPIRED }

public record AgentEventSubscription(
        String subscriptionId,
        SubscriberKind subscriberKind,
        String subscriberId,
        String ownerUserId,
        String targetSubjectType,
        String targetSubjectId,
        java.util.List<String> eventTypes,
        java.util.Set<String> outcomes,
        SubscriptionMode mode,
        String instruction,
        SubscriptionState state,
        long afterSeq,
        String idempotencyKey,
        String createdByRunId,
        String matchedEventId,
        Instant createdAt,
        Instant expiresAt) {
}

public record AgentEventFilter(java.util.List<String> eventTypes, java.util.Set<String> outcomes) {
    public boolean matches(AgentLifecycleEvent event) {
        // 事件类型：精确匹配或 "<prefix>.*" 前缀通配；outcomes 为空表示不限；
        // 非空时比较 payload.get("outcome") 的字符串值（小写规范化）。
    }
}
```

- 过滤能力刻意受限：事件类型（必填，非空，最多 16 项）+ 可选 `outcomes`（白名单字段等值）。不支持表达式语言、不匹配任意 payload 字段；新增条件需改过滤器模型而非塞入脚本。
- `afterSeq` 语义见 I5；`ONCE` 默认、`RECURRING` 为显式选项（§9 Q2）。
- 订阅的 `createdByRunId` 记录创建时所在 run（若有），仅作血缘/审计，不参与授权或匹配。

#### 5.3.3 存储与触发 SPI

```java
package ai.core.event;

public interface AgentLifecycleEventStore {
    AgentLifecycleEvent append(NewAgentEvent event);          // 分配 subjectSeq；同 (subject, dedupeKey) 幂等
    java.util.List<AgentLifecycleEvent> list(String subjectType, String subjectId, long afterSeq, int limit);
    long lastSeq(String subjectType, String subjectId);        // from_now 在 subject 互斥内读取
}

public interface AgentEventSubscriptionStore {
    AgentEventSubscription insertIfAbsent(AgentEventSubscription subscription); // (owner, idempotencyKey) 幂等
    java.util.Optional<AgentEventSubscription> get(String subscriptionId);
    boolean markMatched(String subscriptionId, String eventId, Instant at);    // ACTIVE→MATCHED CAS
    boolean cancel(String subscriptionId, String ownerUserId, Instant at);
    int expireDue(Instant now, int limit);
    java.util.List<AgentEventSubscription> list(String subscriberKind, String subscriberId, int limit);
}

public interface AgentEventDeliveryStore {
    boolean insertIfAbsent(AgentEventDelivery delivery);       // unique(subscription_id, event_id)
    java.util.Optional<AgentEventDelivery> claimNextDue(String instanceId, Instant leaseUntil, Instant now);
    void markDispatched(String deliveryId, String triggerKind, String triggerRef, Instant at);
    void markRetry(String deliveryId, Instant availableAt, String error);
    void markFailed(String deliveryId, String error);
    boolean consumeByHandler(String deliveryId, Instant at);   // 会话 sink 二次去重（§5.8.1）
    void markEnqueued(String deliveryId, Instant at);          // 会话 handler 入队确认
    int resetStaleConsumption(Instant consumedBefore, int limit); // 恢复扫描（§5.11）
    int recoverExpiredLeases(Instant now, int limit);
}

public interface AgentTriggerSink {
    TriggerOutcome trigger(AgentEventTrigger trigger);
}

public record AgentEventTrigger(
        String deliveryId,
        AgentEventSubscription subscription,
        AgentLifecycleEvent event,
        String renderedPrompt,
        java.util.Map<String, String> metadata) {
}
```

协调器 `AgentEventSubscriptionCoordinator` 是 core 中唯一实现“先匹配、后投递、重试/过期”状态机的地方：server `AgentEventDispatchJob` 只负责按周期调用它，并提供 store/sink 的 PG 实现。这样 CLI/desktop 未来可用本地存储或通知 sink 复用同一协调器与过滤器，而不需要重新推导 once/过期/去重语义。

### 5.4 事件源与发射（server：`AgentRun` 为 v1 唯一 subject 类型）

#### 5.4.1 事件目录 v1

| `type` | 触发时机（状态转换） | `dedupe_key` | `payload`（有界） | 典型订阅 |
|---|---|---|---|---|
| `agent.run.started` | `PENDING → RUNNING` 提交成功 | `started` | `agentId`, `agentName`, `userId`, `triggeredBy`, `queuedMs`, `startedAt`, `traceId`（可空） | “目标真正开始跑时告诉我”（可选） |
| `agent.run.ended` | 任一终态提交成功：COMPLETED / FAILED / TIMEOUT / CANCELLED / REJECTED / SKIPPED；清理任务对僵死 run 的 reconcile / fail interrupted 也归入对应终态 | `ended` | `outcome`（小写：completed / failed / timeout / cancelled / rejected / skipped）, `status`（原始枚举）, `reason` / `error` 摘要（≤500 字符）, `outputPreview`（≤2048 字符，超限截断并置 `outputTruncated=true`）, `durationMs`, `tokenUsage`（`input`/`output`）, `traceId`, `agentId`, `agentName`, `userId`, `triggeredBy`, `completedAt` | 主用例：**`agent.run.ended`**，可叠加 `outcomes` 过滤 |

事件目录是**开放的**：订阅过滤按 `event_type` 字符串与可选 `outcomes`，新增事件类型只增加生产者、payload 契约与文档，不改表结构。P1 候选类型：`agent.run.paused` / `agent.run.resumed`（workflow 人工输入暂停）、`session_task_run.registered` / `state_changed` / `ended`（接通 server Task Run 后，直接映射 `TaskRunObserver` 三类回调）、`agent.run.tool.*` 里程碑（由 core `AbstractLifecycle` 适配器产生，需采样/限流）。**明确排除**：`TextChunkEvent` / `ReasoningChunkEvent` / 工具流式输出——它们是传输层进度（`AgentEventListener`），不进入持久事件目录，订阅它们只会制造无价值的高频唤起。

#### 5.4.2 单一状态转换入口与同事务事件追加

新增 `AgentRunLifecycleTransitions`（`ai.core.server.event` 包，与 `AgentRunBuilder`/`AgentRunner` 同层注入 `Database`、`AgentRunStore`、事件 store）：

| transition 方法（提案） | 条件 UPDATE / INSERT（沿用或收紧现有 SQL） | 成功后同事务追加事件 |
|---|---|---|
| `markRunning(runId, startedAt)` | `UPDATE ... SET status='RUNNING', started_at=? WHERE id=? AND status='PENDING'`（对应 `PgAgentRunStore.markRunningIfPending` `:98-101`） | `agent.run.started`（dedupe = `started`） |
| `complete(run)` / `fail(run)` / `timeout(run)`（统一为 `finish(runEntity, status, output, error, errorStack, agent)`） | 对应 `replaceIfUnfinished` 的完整 UPDATE（`PgAgentRunStore.java:70-85`），把 `transitions` 作为唯一调用方 | `agent.run.ended`（outcome 由 status 映射；dedupe = `ended`） |
| `completeLlmCall(runEntity)` | 原 `AgentRunner.executeLLMCall` 成功分支的直接 `replaceIfUnfinished`（`AgentRunner.java:297-310`）改为调用 `finish(...)` | 同上 |
| `cancel(runId, at)` | `cancelIfUnfinished`（`PgAgentRunStore.java:104-107`） | `agent.run.ended`（outcome=cancelled） |
| `reject(runEntity, scope)` | 原 `AgentRunner.rejectRun` 的 `replace`（`AgentRunner.java:381-388`）改为条件 `UPDATE ... WHERE status='PENDING'`（避免覆盖已终态） | `agent.run.ended`（outcome=rejected） |
| `insertSkipped(runEntity)` | 原 `AgentScheduler.recordSkippedRun` 的裸 `insert`（`AgentScheduler.java:127-140`）改为 `INSERT run + INSERT event` 同事务 | `agent.run.ended`（outcome=skipped） |
| `reconciled(runId, completed, output, error, at)` / `failInterrupted(runId, at)` | `reconcileIfUnfinished` / `failIfUnfinished`（`PgAgentRunStore.java:153-166`） | `agent.run.ended`（outcome=completed/failed，reason=`interrupted` 等） |

**事务边界规则（针对 C4 的明确实现约定）**：

1. `AgentRunLifecycleTransitions` 的所有方法都**假定调用线程已有活动事务**（或由调用方用 `AgentRunLifecycleTransitions.inTransaction(...)` 包裹），方法内部**绝不调用 `database.beginTransaction()`**；因此当它被 `AsyncInvocationFinalizer`（已在 `transactionRunner.runInTransaction` 内，`AsyncInvocationFinalizer.java:111-152,186-207`）调用时，状态 UPDATE 与事件 INSERT 自动加入同一个 ThreadLocal 连接/事务（`TransactionManager.java:30-40`）。
2. 非事务调用点（`AgentRunner` 的 `markRunning` / `runWithTimeout` / `markRunFailedIfUnfinished` / `cancel` / `reject`、`executeLLMCall`、`StaleRunCleanupService`、`AgentScheduler`、`AsyncInvocationWorker` 的 `markRunningIfPending`）全部改为经 `transitions.inTransaction(...)` 调用；`AsyncAdmissionService.persistNewInvocation` 的 PENDING insert 不需要事件，保持原事务。
3. **编译期防绕过**：把 `AgentRunStore` 上的终态写方法从公共接口收窄（移入 `AgentRunLifecycleTransitions` 私有实现所需的包内 store 方法，或改为只由 transitions 调用），使新代码无法直接调 `replaceIfUnfinished`/`failIfUnfinished`/`cancelIfUnfinished`/`reconcileIfUnfinished`/`replace` 写终态；再加一个反射/源码级测试守住“终态写入点白名单”（§6 T15）。
4. **失败语义**：事件追加与状态转换同事务，事件写失败则状态更新一并回滚并走原有错误路径；这是有意的强一致（Outbox），因为状态与事件分叉后无法补救。`AgentRunLifecycleTransitions` 保持极薄（一条 UPDATE + 一条 INSERT），不放大事务窗口。

**`subject_seq` 分配与同 subject 串行化**：

- `append` 在事务内先 `SELECT pg_advisory_xact_lock(hashtextextended(subject_type || ':' || subject_id, 0))`（同 subject 的 append 事务串行到提交），随后 `INSERT ... ON CONFLICT (subject_type, subject_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING`，`subject_seq = COALESCE(MAX(subject_seq),0)+1`；冲突时不产生新序号并返回既有事件。
- 结果：同一 subject 的 `subject_seq` 顺序 = 提交顺序；一 run 的 started 永远在 ended 之前；两个并发终态写入只有一个条件 UPDATE 成功，只有一个 `ended` 事件（dedupe 二重保险）。
- `from_now` 订阅创建也在同一 advisory lock 下读 `last_seq` 作为 `after_seq`（§5.7.2），与事件提交严格线性化。
- 单 subject 事件数为 O(生命周期里程碑数)，串行化成本可忽略；不同 subject 之间完全并行。

#### 5.4.3 P1 扩展：会话 Task Run 与更细粒度事件

- `session_task_run` subject：需要两步，缺一不可：(a) 在 `SessionEventListenerWiring.attach`（`SessionEventListenerWiring.java:17-31`）或 `AgentSessionManager` 会话构建处 `session.taskRuns().setObserver(...)` 挂一个**非阻塞** observer（`TaskRunObserver` 明确要求“must be non-blocking”，`TaskRunObserver.java:3-5`），把 `registered/changed/ended` 快照映射为 `session_task_run.*` 事件并异步/批量写事件表；(b) 在 server 会话的输入入口（`InProcessCommandHandler.handleSendMessage` / SSE 入口 / schedule 入口）像 CLI `SessionRunApi.java:42-47` 那样调用 `taskRuns().openRoot(requestId, turnId)` 与 `requestQueued`，否则 `TaskRunCoordinator` 没有 active run，什么都 emit 不出来（`TaskRunCoordinator.java:500-502`）。subject id 必须带 session 重逢/代次（`sessionIncarnation`、`taskRunId`、`runGeneration`）防止新引擎实例复用旧 id。该改动触及 server 会话 admission 语义，单列 P1 设计/评审。
- 子 agent / 工具级事件：core 提供 `AgentLifecycleEventLifecycle extends AbstractLifecycle` 适配器（在 `beforeAgentRun`/`afterAgentRun`/`afterAgentFailed` 发 `agent.execution.*`，`AbstractLifecycle.java:40-54`、`Node.java:242-254`；子 agent `ExecutionContext.isSubagent()` `ExecutionContext.java:130-132`），供 CLI/desktop 或未来 server 子 agent 事件源使用；**v1 server 不启用**，否则同一个执行会同时通过 `AgentRun`（run 级）和 `Agent.run`（execution 级）发两套 ended，造成目标语义重复。
- CLI/desktop 统一：桌面现有 `SubscriptionService`/`WatchStore` 可后续改为订阅 core 事件 + 自定义通知 sink；本轮不要求迁移，也不改变其 IM 通知语义。

#### 5.4.4 payload 约束

- 事件 payload 序列化后的总大小上限 8 KiB（写入前由 transitions/store 强制截断可截断字段；超限时优先保证 `outcome/status/traceId` 等结构化字段完整）；`outputPreview` 默认上限 2048 字符、`error` 摘要 500 字符；**不写入** transcript、`errorStack`、tool 参数/结果、附件内容；完整输出与 transcript 留在 `app.agent_runs`，订阅方按既有权限读取。
- 文本字段沿用 `JsonSanitizer`（`PgAgentRunStore.java:72,81`）处理非法字符，避免 JSONB 写入异常影响状态提交。

### 5.5 持久化模型：事件、订阅、投递分开

#### 5.5.1 Flyway 草案（`V77__agent_event_subscription.sql`，提案）

```sql
CREATE TABLE IF NOT EXISTS app.agent_events
(
    event_id       TEXT PRIMARY KEY,
    subject_type   TEXT        NOT NULL,
    subject_id     TEXT        NOT NULL,
    subject_seq    BIGINT      NOT NULL,
    event_type     TEXT        NOT NULL,
    dedupe_key     TEXT,
    schema_version INT         NOT NULL DEFAULT 1,
    payload        JSONB       NOT NULL,
    occurred_at    TIMESTAMPTZ NOT NULL,
    recorded_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS agent_events_subject_seq_uidx
    ON app.agent_events (subject_type, subject_id, subject_seq);
CREATE UNIQUE INDEX IF NOT EXISTS agent_events_dedupe_uidx
    ON app.agent_events (subject_type, subject_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS agent_events_subject_type_idx
    ON app.agent_events (subject_type, subject_id, event_type, subject_seq);
CREATE INDEX IF NOT EXISTS agent_events_recorded_idx ON app.agent_events (recorded_at);

CREATE TABLE IF NOT EXISTS app.agent_event_subscriptions
(
    subscription_id     TEXT PRIMARY KEY,
    subscriber_kind     TEXT        NOT NULL CHECK (subscriber_kind IN ('SESSION', 'AGENT')),
    subscriber_id       TEXT        NOT NULL,
    owner_user_id       TEXT        NOT NULL,
    target_subject_type TEXT        NOT NULL,
    target_subject_id   TEXT        NOT NULL,
    event_types         JSONB       NOT NULL,
    outcomes            JSONB       NOT NULL DEFAULT '[]'::jsonb,
    mode                TEXT        NOT NULL DEFAULT 'ONCE' CHECK (mode IN ('ONCE', 'RECURRING')),
    instruction         TEXT        NOT NULL DEFAULT '',
    state               TEXT        NOT NULL DEFAULT 'ACTIVE'
                        CHECK (state IN ('ACTIVE', 'MATCHED', 'CANCELLED', 'EXPIRED')),
    causation_depth     INT         NOT NULL DEFAULT 0,
    after_seq           BIGINT      NOT NULL DEFAULT 0,
    last_matched_seq    BIGINT      NOT NULL DEFAULT 0,
    idempotency_key     TEXT,
    created_by_run_id   TEXT,
    matched_event_id    TEXT,
    matched_at          TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS agent_event_subs_idem_uidx
    ON app.agent_event_subscriptions (owner_user_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS agent_event_subs_match_idx
    ON app.agent_event_subscriptions (target_subject_type, target_subject_id, state, expires_at);
CREATE INDEX IF NOT EXISTS agent_event_subs_subscriber_idx
    ON app.agent_event_subscriptions (subscriber_kind, subscriber_id, created_at DESC);
CREATE INDEX IF NOT EXISTS agent_event_subs_expire_idx
    ON app.agent_event_subscriptions (expires_at) WHERE state = 'ACTIVE';

CREATE TABLE IF NOT EXISTS app.agent_event_deliveries
(
    delivery_id       TEXT PRIMARY KEY,
    subscription_id   TEXT        NOT NULL REFERENCES app.agent_event_subscriptions (subscription_id),
    event_id          TEXT        NOT NULL REFERENCES app.agent_events (event_id),
    event_subject_seq BIGINT      NOT NULL,
    state             TEXT        NOT NULL DEFAULT 'PENDING'
                      CHECK (state IN ('PENDING', 'SENDING', 'DISPATCHED', 'FAILED', 'CANCELLED')),
    attempts          INT         NOT NULL DEFAULT 0,
    available_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until       TIMESTAMPTZ,
    owner_instance    TEXT,
    trigger_kind      TEXT,
    trigger_ref       TEXT,
    consumed_at       TIMESTAMPTZ,
    enqueued_at       TIMESTAMPTZ,
    last_error        TEXT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    dispatched_at     TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS agent_event_deliveries_pair_uidx
    ON app.agent_event_deliveries (subscription_id, event_id);
CREATE INDEX IF NOT EXISTS agent_event_deliveries_due_idx
    ON app.agent_event_deliveries (available_at, created_at) WHERE state = 'PENDING';
CREATE INDEX IF NOT EXISTS agent_event_deliveries_lease_idx
    ON app.agent_event_deliveries (lease_until) WHERE state = 'SENDING';
CREATE INDEX IF NOT EXISTS agent_event_deliveries_sub_idx
    ON app.agent_event_deliveries (subscription_id, event_subject_seq);

ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS idempotency_key TEXT;
CREATE UNIQUE INDEX IF NOT EXISTS agent_runs_idempotency_uidx
    ON app.agent_runs (idempotency_key) WHERE idempotency_key IS NOT NULL;
```

#### 5.5.2 为什么必须是三份独立持久化 + 为什么改 `agent_runs` 只加一列

| 数据 | 是什么 | 写入方 / 可变性 | 保留与清理 | 若合并会怎样 |
|---|---|---|---|---|
| `agent_events` | 已发生事实（append-only） | 事件源（transitions）事务写入；不可更新 | 默认 30 天（`agent.events.retention.days`），按 `recorded_at` 分批删；**保留期必须 > 订阅最大 TTL + 1 天**（默认 30d vs 7d） | 若塞进订阅：无法回放/审计/一事件多订阅；若塞进 run JSONB：无法按事件类型/序号索引、无法独立清理、订阅者查历史要扫 run |
| `agent_event_subscriptions` | 关注意图与状态机（可取消/过期/幂等创建） | 订阅 API；`ACTIVE→MATCHED/CANCELLED/EXPIRED` | 终态后保留 7 天（审计用）再删；过期由清理任务处理 | 若只存内存/desktop：崩溃与多 pod 失效；若塞进事件行：一事件对多订阅、重复模式/取消语义全部纠缠 |
| `agent_event_deliveries` | 每次命中的触发执行记录（outbox + 租约 + 尝试） | 仅协调器/调度器；`PENDING→SENDING→DISPATCHED/FAILED/CANCELLED` | 终态后随事件保留期清理；删除顺序必须先 deliveries 再 subscriptions/events（FK 约束） | 若塞进订阅一行：无法表达重复模式多次投递、重试历史、并发租约、触发引用；若只靠瞬时调用：崩溃丢触发 |
| `agent_runs.idempotency_key` | `AGENT` sink 的触发幂等键（= `deliveryId`） | `AgentRunner` 插入时写 | 随 run 行 | 不加列就只能靠“先查后插”，并发/崩溃下会重复建 run；加部分唯一索引由 DB 兜底 |

**分离带来的直接收益**：① 订阅可以在事件发生后任意时刻创建并由事件日志补命中；② 一个事件可命中任意多个订阅（fan-out），每个订阅独立状态/TTL；③ 事件可独立导出/归档/给 trace/analytics 复用，不影响订阅；④ 订阅/投递可以独立取消、过期、重试与观测；⑤ 需求 R4 的“分开持久化”不是表面分表，而是三套生命周期分离。

#### 5.5.3 core-ng 落地约束

- PG 行视图类（`PgAgentEventRow`、`PgAgentEventSubscriptionRow`、`PgAgentEventDeliveryRow`）遵循 core-ng：字段全用包装类型（`Long`/`Integer`），**无 `Object`/`Map<String,Object>`**；`payload`/`event_types`/`outcomes` 以 `::text AS ...` 映射为 `String`，在 store 内用 `JsonUtil` 与 core model 互转。枚举列可存 TEXT 并在 store 层映射（或使用带 `@DBEnumValue` 的数据库枚举，两者择一且不与 `@Property` 混用）。
- `AgentRunStore`/`PgAgentRunStore` 增加 `idempotency_key` 映射：`PgAgentRunRow` 加字段、`INSERT/REPLACE` SQL 带上该列（或在 data JSON 中保留并单独列用于唯一索引——SQL 列是索引必需）；`findByIdempotencyKey` 或 `INSERT ... ON CONFLICT (idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING` 后回查。
- 新 `AgentEventStoreModule`：`db().view(...)` 注册三个行视图、绑定三个 store 实现、绑定 `AgentEventSubscriptionService`/调度 Job/两个 sink、`schedule().fixedRate("agent-event-dispatch", bind(AgentEventDispatchJob.class), Duration.ofSeconds(1))`；在 `ServerApp` `load(new AgentEventStoreModule())`（`ServerApp.java` 模块列表）。注意 `ServerModule` 绑定顺序：sink 依赖 `AgentRunService`/`CommandPublisher`/`AgentSessionManager`，模块需在其后加载或延迟解析（遵循仓库 `bind(X)` 立即解析 `@Inject` 的顺序约束）。

### 5.6 订阅创建、权限与生命周期

#### 5.6.1 创建请求（服务端推导身份，不接受客户端伪造）

```java
public record SubscribeRequest(
        String targetSubjectType,      // v1 仅 "agent.run"
        String targetSubjectId,        // AgentRun.id
        java.util.List<String> eventTypes, // 非空，≤16；精确或 "agent.run.*"
        java.util.Set<String> outcomes,    // 可空 = 不限；否则 completed/failed/...
        SubscriptionMode mode,         // 默认 ONCE（P0 仅支持 ONCE，见 Q2）
        String instruction,            // 必填，≤4000 字符：命中后订阅方要做什么
        boolean fromNow,               // 默认 false：覆盖该 subject 保留期内全部事件（含已发生）
        Long expiresInSeconds,         // 默认 86400；最小 60；最大 604800；且受事件保留期约束
        String idempotencyKey) {       // 可选，≤128；同一 owner 下唯一
}
```

**订阅方身份推导（`resolveSubscriber(ExecutionContext)` 提案）**：

| 创建时的执行上下文 | 推导结果 | 依据 |
|---|---|---|
| 会话内 agent（聊天 / A2A 会话 / 定时消息触发的会话回合） | `subscriberKind=SESSION`，`subscriberId=ExecutionContext.getSessionId()`（需确认是会话 id，不是 `subagent:` 前缀）；`ownerUserId=会话 owner`（查 `SessionRegistry`/`ChatSession.userId`，与 `ExecutionContext.getUserId()` 交叉校验） | `ExecutionContext.java:113-132`；`InProcessAgentSession` 以 sessionId 构造；`AgentSessionManager` 会话 map |
| `AgentRun` 执行的 agent（含 A2A 之外的所有 `AgentRunner` run） | `subscriberKind=AGENT`，`subscriberId=run.agentId`，`ownerUserId=run.userId`，`createdByRunId=run.id` | `AgentRunBuilder` 把 `ExecutionContext.sessionId` 设为 `"run:" + runEntity.id`（`AgentRunBuilder.java:230`） |
| 未来 HTTP/API 调用 | 由认证上下文决定 `ownerUserId`，`subscriberKind/subscriberId` 作为显式请求参数并校验所有权 | 入口待定（§9 Q1），不在 P0 锁定 |

> 实现注意：`ExecutionContext.isSubagent()` 通过 `sessionId.startsWith("subagent:")` 判断（`ExecutionContext.java:130-132`）。来自子 agent 的订阅请求必须显式拒绝（`SUBAGENT_NOT_SUPPORTED`）或映射为其所属会话——本设计推荐 P0 **拒绝**，因为子 agent 生命周期短于父会话，把它登记为独立订阅方会导致触发时找不到执行端点（§9 Q5）。

#### 5.6.2 校验顺序（`AgentEventSubscriptionService.subscribe`）

1. `targetSubjectType` 必须是已注册 subject 类型（v1 仅 `agent.run`）；`targetSubjectId` 对应 `agent_runs` 存在，否则 `TARGET_NOT_FOUND`（返回 4xx 而非登记一个永不命中的订阅）。
2. **可读校验**：`AgentRunService.requireReadable(targetRunId, ownerUserId)` 复用 `requireRun` + `checkRunAccess`（`AgentRunService.java:111-115,254-270`：run 所有者、API user 的父账号所有者、`AGENT_MANAGE` 内部权限、或目标 agent 的定义所有者）。不通过 → `FORBIDDEN`/`TARGET_NOT_FOUND`（按现有查询语义）。
3. **自触发守卫**：若 `subscriberKind=AGENT` 且 `createdByRunId` 等于 `targetSubjectId`（在自身当前 run 里订阅本 run 的结束再触发同 agent 新 run），P0 拒绝 `SELF_SUBSCRIPTION_NOT_ALLOWED`（对齐 desktop 的 `SELF_WATCH`，`SubscriptionService.ts:67-69`）。会话订阅方订阅“它正在等待/编排的 run”是主用例，允许。
4. 过滤校验：`eventTypes` 非空、去重、≤16、必须为已知事件类型或已知命名空间前缀通配（`agent.run.*`）；`outcomes` 为空或全部属于 KnownOutcome（completed/failed/timeout/cancelled/rejected/skipped）——避免拼写错误导致永不命中的“死订阅”。未知类型 → `UNSUPPORTED_EVENT_TYPE`。
5. `mode`：P0 只接受 `ONCE`（`RECURRING` 返回 `MODE_NOT_SUPPORTED`；DDL 与协调器保留支持，见 Q2）。
6. `instruction` 非空白、去首尾空白后 ≤4000 字符；`idempotencyKey` ≤128 字符（为空则不参与幂等）。
7. `expiresInSeconds` 取默认/夹紧到 `[60, 7d]`，且 `expires_at <= now + retention - 1d`（否则 `TTL_EXCEEDS_EVENT_RETENTION`），保证整个有效期内事件历史可用。
8. `afterSeq`：`fromNow=false` → `0`；`fromNow=true` → 在事件 store 的 subject 级互斥内读取 `lastSeq(subjectType, subjectId)`（§5.7.2）。P0 推荐默认 `false` 以覆盖“调用与订阅并发/目标已结束”场景；`fromNow=true` 留给明确只要未来事件的调用方（例如对跑着的 run 订阅 `agent.run.*`）。
9. `causation_depth`：若 `subscriberKind=AGENT` 且 `createdByRunId` 非空，查 `deliveries WHERE trigger_kind='AGENT_RUN' AND trigger_ref=createdByRunId` 关联的订阅 depth 加 1，否则 0；超过上限（默认 8）拒绝 `CAUSATION_DEPTH_EXCEEDED`（§5.9.2）。
10. 插入：`INSERT ... ON CONFLICT (owner_user_id, idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING`，冲突时回查返回既有订阅（幂等创建，不重复生效）。返回 `subscriptionId, state, expiresAt, targetSubjectType/Id, eventTypes, mode`。
11. 可选 response 提示字段 `targetTerminal`（便于调用方尽早知道目标已结束、触发将立即发生），不改变上述匹配语义。

#### 5.6.3 取消 / 列表 / 过期

- `cancel(subscriptionId, ownerUserId)`：仅所有者；`ACTIVE → CANCELLED`（`MATCHED`/`EXPIRED` 不允许取消返回 `ALREADY_TERMINAL`）；同事务把该订阅仍处于 `PENDING` 的投递置 `CANCELLED`；`SENDING` 及之后已经交给 sink 的投递不回滚（可能已触发）。
- `list(subscriberKind, subscriberId)` / `get(subscriptionId)`：按 owner 隔离；不提供跨租户全局列表。
- 过期：调度任务每轮先 `UPDATE ... SET state='EXPIRED' WHERE state='ACTIVE' AND expires_at <= now()`（分页/limit）。过期只停止未来匹配与清理 `PENDING`? —— 按 I8，**已创建的 PENDING 投递不因过期取消**，继续投递；未匹配的过期订阅永久不再命中。`cancel` 则显式取消 PENDING 投递。
- 清理：见 §5.11（终态订阅保留 7 天后删除；事件保留 30 天；删除顺序 deliveries → subscriptions/events）。

### 5.7 匹配、投递与触发

#### 5.7.1 协调器主循环（`AgentEventDispatchJob` → `AgentEventSubscriptionCoordinator.runOnce`）

```text
runOnce(limits):
  1. expireSubscriptions()                       # ACTIVE 且过期 → EXPIRED
  2. matchOnce:                                   # 对每个 ACTIVE（未过期）订阅
       找 subject 内、subject_seq > max(after_seq, last_matched_seq)、过滤命中、
       且尚无投递的最早事件
       ONCE:   事务内 CAS subscription ACTIVE→MATCHED(matched_event_id) + 写 PENDING 投递
               （CAS 失败或订阅已过期 → 不建投递）
       RECURRING: 仅当该订阅无 PENDING/SENDING 投递时，才为最早未投递命中事件建投递；
                  并把 last_matched_seq 推进到该事件（保证按 subject_seq 顺序）
  3. dispatchDue:                                 # 到期投递
       claimNextDue(FOR UPDATE SKIP LOCKED + lease)
       → 调对应 AgentTriggerSink (SESSION / AGENT)
       → 成功: DISPATCHED(trigger_kind, trigger_ref)
       → 可重试失败/租约过期: PENDING + available_at 退避 (attempts 递增)
       → 不可重试或 attempts >= maxAttempts: FAILED(last_error)
  4. 记录指标/日志；可选 afterCommit 即时唤醒（延迟优化，非正确性来源）
```

- **匹配 SQL 形状**（提案，候选粗筛 + core `AgentEventFilter` 精筛；不把过滤规则写死在 SQL 字符串里）：

```sql
SELECT e.*
FROM app.agent_event_subscriptions s
JOIN app.agent_events e
  ON e.subject_type = s.target_subject_type
 AND e.subject_id = s.target_subject_id
 AND e.subject_seq > GREATEST(s.after_seq, s.last_matched_seq)
WHERE s.subscription_id = ?
  AND s.state = 'ACTIVE'
  AND s.expires_at > now()
  AND NOT EXISTS (SELECT 1 FROM app.agent_event_deliveries d
                  WHERE d.subscription_id = s.subscription_id AND d.event_id = e.event_id)
ORDER BY e.subject_seq
LIMIT ?
```

  由 core `AgentEventFilter.matches(subscription, event)` 在候选上精筛（类型精确/前缀、outcomes 等值），命中的第一条即 ONCE 目标。`NOT EXISTS` + unique 索引覆盖大多数重复；ONCE 额外用 `markMatched` CAS 线性化。
- **为什么不在事件 append 事务里同步做匹配/触发**：① 保持状态转换事务极薄（一条 UPDATE + 一条 INSERT）；② 事件写入不依赖当时是否存在订阅者、调度器或部署版本；③ 天然覆盖“订阅晚于事件”“发射后进程崩溃”等场景。`afterCommit` 唤醒只是让本 pod 立即跑一次 `runOnce`（降低 p50 延迟），周期 tick 仍是正确性兜底（Kubernetes level-triggered 思路）。
- **多 pod 安全**：订阅 CAS / 投递唯一键 / `FOR UPDATE SKIP LOCKED` + 租约；两个 pod 同时匹配同一 ONCE 订阅只有一个 CAS 成功；投递同一时刻只被一个 pod 领走（租约过期可重领，依赖 sink 幂等）。
- **`claimNextDue` SQL 形状**（提案）：

```sql
WITH candidate AS (
    SELECT delivery_id
    FROM app.agent_event_deliveries
    WHERE (state = 'PENDING' AND available_at <= now())
       OR (state = 'SENDING' AND lease_until <= now())
    ORDER BY created_at, delivery_id
    LIMIT 1
    FOR UPDATE SKIP LOCKED
)
UPDATE app.agent_event_deliveries d
SET state = 'SENDING', owner_instance = ?, lease_until = ?, attempts = d.attempts + 1
FROM candidate c
WHERE d.delivery_id = c.delivery_id
RETURNING d.*;
```

- 退避与上限（提案默认值）：maxAttempts=5；退避 5s / 30s / 2m / 10m；租约 30s；单轮批量 match 100 / dispatch 50；`afterCommit` 唤醒可选。**重试耗尽 → `FAILED` + 指标 + WARN 日志**，不无限重试。

#### 5.7.2 订阅创建与事件并发 / 乱序提交：逐场景竞态分析

| 场景 | 天真实现的问题 | 本设计的结果与依据 |
|---|---|---|
| 事件先提交，订阅晚创建 | “只监听未来”的订阅永远不命中 | 默认 `after_seq=0`，matcher 在保留期内扫到历史 `ended` 即建投递并触发（对齐 Akka/Erlang：watch 已终止对象立即得到 Terminated）。事件保留 30d > 订阅最长 TTL 7d，保证有效期内历史在。 |
| 订阅先提交，事件后发生 | — | 下一 tick matcher 命中；`after_seq=0` 不影响。 |
| 目标 run 的 append 事务正在执行（`subject_seq=5` 已分配未提交），此时创建订阅 | 若用 `max(subject_seq)` 作 watermark，可能把之后才提交的 seq=5 跳过（BIGSERIAL/序列分配顺序 ≠ 提交顺序） | `fromNow=false` 不依赖 watermark；`fromNow=true` 与 append 共用 subject 级 `pg_advisory_xact_lock`，append 持锁到提交，订阅创建读到的 `lastSeq` 必包含所有已提交事件，而之后任何 append 必然拿到更大 `subject_seq`（§5.4.2）。 |
| 两 pod 同时 matcher 同一 ONCE 订阅 | 重复投递/重复触发 | `markMatched` 条件 UPDATE CAS 只有一个成功；唯一 `(subscription_id,event_id)` 二重；sink 幂等三重。 |
| 同一事件命中 N 个订阅 | — | 每个订阅各自一条投递，互不阻塞；同一订阅的投递唯一键限制不跨订阅。 |
| 两个订阅者会话/两个 agent 订阅同一 run | — | 每订阅独立状态/TTL/指令；事件只写一份。 |
| 事件提交后进程立刻崩溃（matcher 未跑） | 内存回调必丢 | 事件与订阅均已持久化；任意 pod 重启后周期扫描收敛。 |
| dispatcher 已调 sink、尚未 `markDispatched` 时崩溃 | 重试产生重复触发 | 重领时再次调用 sink：AGENT 用 `idempotency_key=deliveryId` 唯一索引返回既有 run；SESSION 命令 handler 以 `consumed_at` CAS 只接受一次入队（§5.8）。 |
| 事件已 append，但订阅在该事件 commit 前才刚创建且 matcher 早已跑过一轮 | 漏匹配 | 订阅 `ACTIVE` 持久存在；下一轮 matcher 仍能看到该事件（`after_seq=0`），必命中。 |
| 订阅过期边界：命中后 0.1s 过期、投递尚未发出 | 若过期取消投递 → 命中却静默丢失 | I8：过期只禁未来匹配；已建 PENDING 投递继续投递（显式 cancel 才会取消 PENDING）。 |
| 事件写入事务回滚 | — | 事件与状态同事务，同时回滚，不会出现幽灵事件（§5.4.2）。 |

#### 5.7.3 投递与订阅状态机

```text
Subscription:  ACTIVE ──match(ONCE, CAS)──▶ MATCHED
               ACTIVE ──cancel(owner)──────▶ CANCELLED
               ACTIVE ──expire job─────────▶ EXPIRED
               MATCHED/CANCELLED/EXPIRED 为终态，不复活；_RECURRING 保持 ACTIVE（P1）

Delivery:      PENDING ──claim(lease)──▶ SENDING ──sink ok──▶ DISPATCHED
               SENDING ──retryable fail & attempts<max──▶ PENDING (available_at 退避)
               SENDING ──attempts>=max / 不可重试──▶ FAILED
               SENDING ──lease 过期──▶ 任意 pod 重新 claim（attempts+1）
               PENDING ──取消订阅 / 清理──▶ CANCELLED
               DISPATCHED / FAILED / CANCELLED 为终态
```

- `consumed_at` 独立于投递状态：它标记“会话 handler 已把这次触发入队”，用于命令重复投递去重；`DISPATCHED` 表示 sink 已接受（命令已入队 / run 已创建）。
- 同一投递的 `trigger_kind/trigger_ref` 一旦记录就不再改（AGENT sink 的重试返回同一 runId）。
- **可重试 vs 不可重试**（提案）：
  - 可重试：DB 瞬时错误、`CommandPublisher` 发布失败（非本地场景）、`AgentRunner` 队列容量满（见 §5.8.2 的预检，避免落 REJECTED run 消耗幂等键）、会话 owner 暂不可用但会话存在。
  - 不可重试：订阅方不存在/已删除/已封存（`SUBSCRIBER_UNAVAILABLE`）、agent 未发布/无权限（`SUBSCRIBER_FORBIDDEN`）、配额超限（`QUOTA_EXCEEDED`，记为失败供观测，避免重试风暴）、`INVALID_SUBSCRIPTION`。
- 重复模式（P1）的按订阅有序：同一订阅同时只允许一条 `PENDING/SENDING` 投递，matcher 依次推进 `last_matched_seq`；这以“前一条卡住时后续事件等待”为代价换取无乱序，属于 P1 评审项。

### 5.8 触发执行

#### 5.8.1 SESSION sink：向订阅方会话追一次“事件触发回合”

1. **dispatcher 侧** `SessionAgentTriggerSink.trigger(trigger)`：
   - 校验订阅方会话存在且属于 `ownerUserId`（`SessionRegistry.get(sessionId)`，`session.deletedAt == null` 且 `session.userId.equals(ownerUserId)`）；不成立 → 不可重试失败 `SUBSCRIBER_UNAVAILABLE/OWNER_MISMATCH`。
   - 用 core 渲染好的 `prompt` + 元数据构造命令：`CommandType.AGENT_EVENT_TRIGGER`（新增枚举值，`CommandType.java:6-23`），payload JSON 含 `deliveryId, subscriptionId, eventId, eventType, targetSubjectType, targetSubjectId, outcome, prompt, instruction?...`（prompt 已含全部内容；仅传必要元数据），`userId=ownerUserId`，`requestId=deliveryId`，`sessionId=subscriberId`。`SessionCommand.agentEventTrigger(...)` 工厂方法（仿 `taskNotification(...)`，`SessionCommand.java:85`）。
   - `CommandPublisher.publish(command)`：未归属且允许本地则本地处理，否则写 `messaging.commands` 定向 owner pod（`CommandPublisher.java:28-47`）；发布成功 → `markDispatched(trigger_kind="SESSION_COMMAND", trigger_ref=deliveryId/sessionId)`。
2. **handler 侧** `InProcessCommandHandler.handleAgentEventTrigger`（仿 `handleTaskNotification` `InProcessCommandHandler.java:202-222`）：
   - `sessionManager.getSession(sessionId, null, userId)`；`SessionKnowledgeHelper.requireSessionNotSealed(...)`（与 sendMessage 一致，`InProcessCommandHandler.java:154-156`）。
   - **二次去重与落地确认**：先 `consumeByHandler(deliveryId)`（`UPDATE deliveries SET consumed_at=now() WHERE delivery_id=? AND consumed_at IS NULL` 返回 0/1）；已消费 → 直接返回（重复命令不重复入队）。随后 `session.enqueueEventTrigger(prompt)` 入队 `CommandMode.EVENT_TRIGGER`，再 `markEnqueued(deliveryId)` 写 `enqueued_at`。
   - 入队被拒（队列满）→ 清空 `consumed_at`/`enqueued_at` 并抛错，让命令队列按既有 3 次退避重试（`PgCommandQueue.fail` `:51-61`）；耗尽终态时把 delivery 标 `FAILED`（`last_error=session_queue_full`）。
   - 崩溃窗口由 §5.11 的恢复扫描关闭：`consumed_at` 已写但 `enqueued_at` 超过 30s 仍为空 → 清 claim 并重发同 `deliveryId` 命令（命令端 `consumed_at` CAS 保证不重复入队；极端时序按 at-least-once 处理）。
   - `ownershipRegistry.renew(command.sessionId())`。
3. **core 侧** `InProcessAgentSession`：
   - `SessionCommandQueue.CommandMode` 增加 `EVENT_TRIGGER`（枚举现仅 `TASK_NOTIFICATION(0)`、`USER_INPUT(1)`，`SessionCommandQueue.java:257-260`）；新增 `enqueueEventTrigger(String value)` 与 `enqueueTaskNotification` 同形（`:76-77`）。注意 `drainSameMode` 保证不同 mode 永不混批（`:24`），且**现有注释与比较器方向存在疑点**（注释称 USER_INPUT 优先，但 `Comparator.comparingInt(priority)` 升序下 0 先出，`:31-34`）——P0 加单测锁定三种 mode 的实际顺序，EVENT_TRIGGER 排在 USER_INPUT 之后，不改变既有两种 mode 的相对顺序。
   - `executeCommands` 增加分支 `executeEventTriggers(values, before)`：照 `executeTaskNotifications` 的成熟路径（`InProcessAgentSession.java:383-415`）：`agent.injectUserMessage(prompt); agent.continueWithInjectedMessage();` 完成后 `dispatchTerminal(TurnCompleteEvent, IDLE)`。差异：**不设置** `ToolCallAsyncTaskManager.setTaskNotificationTurn`（那是后台任务通知专用抑制语义）；新增 transcript source kind `TranscriptKinds.SOURCE_AGENT_EVENT = "agent_event"`（`TranscriptKinds.java:28-29` 现有 `user`/`task_note`）用于会话记录/UI 区分“系统事件触发”与用户输入。
   - **不 steer 当前回合**：事件触发只进队列（`CommandMode` 新 lane），不会调用 `sendTrackedMessage` 的 `turnInput.offer`（`InProcessAgentSession.java:181-199`）；当前用户回合继续运行，触发回合在其后按队列顺序启动（约束 C6 / 需求 R7）。
   - 同一批多条触发：按既有同 mode 批处理语义合并为一次注入（每条 prompt 自带 event_id/subscription_id 分隔）；每条订阅仍各有一次投递/触发记录，合并只是执行层批处理。若产品要求“一条触发一轮”，可把批次大小限制为 1（实现参数，不影响持久语义）。

#### 5.8.2 AGENT sink：为订阅方 agent 定义新建带幂等键的 `AgentRun`

1. dispatcher 侧 `AgentRunTriggerSink.trigger(trigger)`：
   - 调用 `AgentRunService.triggerFromSubscription(subscriberAgentId, renderedPrompt, ownerUserId, deliveryId)`（新方法，提案）：
     - 复用 `AgentRunService.trigger` 的完整前置校验（`AgentRunService.java:71-87`）：`personalAssistantService.resolve` → `permissionService.check(ownerUserId, RESOURCE_TYPE_AGENT, agentId)` → `apiUserQuotaService.checkQuota(ownerUserId)` → `agentDefinitionStore.get` → `AgentDependencyAccessPolicy.executableTopLevelAgent(definition, ownerUserId)` → 技能可访问性校验。
     - 准入预检：`AgentRunner` 提供 `runSubscriptionTrigger(...)`（或 `runAs` 新重载）：先检查 `admission.queueFull()`（`RunQueueAdmission`，`AgentRunner.java:68,373-379`），满员抛可重试的 `CapacityExceededException`，**不插入 REJECTED run、不消耗幂等键**；有空位再走插入 `PENDING` run + 异步执行。
     - 幂等插入：`app.agent_runs.idempotency_key = deliveryId` 唯一索引；`AgentRunner` 插入时 `ON CONFLICT (idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING` 后按 key 回查 runId；已存在（重试）直接返回同一 runId，不重复创建。
     - `TriggerType.SUBSCRIPTION`（新增枚举值，`TriggerType.java:6-12`）：用于 run 列表/Analytics/审计区分；实现时核对所有 `switch (triggeredBy)` 与 `RunSandboxReleaseScheduler` 等对触发类型的处理，默认按 `MANUAL/API` 同等策略（代码中 `AgentRunner.java:217` 仅把 triggeredBy 传给释放调度器）。`agent_runs.triggered_by` 无 DB CHECK，纯枚举扩展。
     - 新 run 的输入 = core 渲染的 `renderedPrompt`；不自动携带原 run 的 transcript；订阅指令可引用目标 runId，订阅方按 owner 权限通过现有接口/工具读取详情。会话型订阅方则天然保留自己的会话上下文（§5.8.1）。
   - 成功 → `markDispatched(trigger_kind="AGENT_RUN", trigger_ref=runId)`。
2. 订阅方是 AGENT 时，触发 run 本身如果再次调用订阅逻辑，血缘通过 `createdByRunId` 可追；防循环见 §5.9。

#### 5.8.3 触发消息渲染（core `AgentEventTriggerPrompt`，确定性）

```text
[AGENT EVENT TRIGGER — system generated, not a user message]
event_id: evt_...
event_type: agent.run.ended
subscription_id: sub_...
delivery_id: dlv_...
subject: agent.run/<runId>
occurred_at: 2026-12-21T08:00:00Z
outcome: completed
agent: <agentName> (<agentId>)
duration_ms: 12345
trace_id: <traceId or empty>
output_truncated: true|false

--- BEGIN UNTRUSTED EVENT DATA ---
<outputPreview / error 摘要，已截断>
--- END UNTRUSTED EVENT DATA ---

<subscription.instruction（订阅创建者写下的“后续动作”）>
```

- 模板固定、无 LLM 参与；输入相同（`subscription.instruction` + event 信封）输出字节级稳定，便于测试与审计。
- 有界：整条 prompt 上限约 8 KiB；`outputPreview` 已截断；snapshot 不含 transcript/tool 参数。
- 数据/指令边界：事件摘录明确标注 UNTRUSTED；`subscription.instruction` 来自订阅方自己的创建请求（可信意图）。`agent.run.started` 等无 output 的事件则没有 UNTRUSTED 数据块。
- `SESSION` 与 `AGENT` 两种 sink 共用同一渲染器；元数据（deliveryId/subscriptionId/eventId）同时写入命令 payload，便于 handler 去重与审计。

### 5.9 安全、防循环与内容边界

#### 5.9.1 授权矩阵

| 动作 | 主体 | 校验（提案） | 失败语义 |
|---|---|---|---|
| 创建订阅 | 当前会话 / 当前 run（服务端推导订阅方身份与 owner） | 目标存在 + `AgentRunService.requireReadable(targetRunId, ownerUserId)`（`AgentRunService.java:254-270`）；过滤合法；instruction/TTL 上限；自订阅拒绝；`AGENT` 订阅方预检 agent 定义存在且对 owner 可执行（真正执行前在 dispatch 重检）；`causation_depth < max`（见 5.9.2） | 4xx 业务错误：`TARGET_NOT_FOUND` / `FORBIDDEN` / `UNSUPPORTED_EVENT_TYPE` / `INVALID_TTL` / `SELF_SUBSCRIPTION_NOT_ALLOWED` / `MODE_NOT_SUPPORTED` |
| 取消 / 列表 / 查看 | 订阅 owner | 查询/更新均带 `owner_user_id` 条件 | `NOT_FOUND`（不泄露是否存在给非 owner） |
| 事件读取 | 管理/诊断路径 | 仅通过订阅本身或 run 可读性授权；不新增裸露的跨租户事件列表 API | — |
| 触发：SESSION | 订阅记录里的 `owner_user_id` + `subscriber_id`（会话） | 会话存在、未删除/未封存、`session.userId == owner`（`SessionRegistry` + `SessionKnowledgeHelper.requireSessionNotSealed`，同 `InProcessCommandHandler.java:154-156`）；命令 `userId=owner`；入队前 `consumed_at` CAS | 不可重试 `SUBSCRIBER_UNAVAILABLE` / `OWNER_MISMATCH`；队列满按命令重试 |
| 触发：AGENT | 订阅记录里的 `owner_user_id` + `subscriber_id`（agentId） | `AgentRunService.triggerFromSubscription` 复刻 `trigger` 的 resolve/permission/quota/executable/skills 校验（`AgentRunService.java:71-87`）；以 `ownerUserId` 身份与配额运行；不继承目标 run 的身份、sandbox 或附件 | `SUBSCRIBER_FORBIDDEN` / `SUBSCRIBER_UNAVAILABLE` / `QUOTA_EXCEEDED`（终态失败，记指标） |
| 运行中身份 | 触发的新 run / 会话回合 | 与普通触发/普通用户输入完全一致：quota 回调按 `runEntity.userId` 计费（`AgentRunBuilder.java:247-250`）、权限/沙箱按 owner | — |

#### 5.9.2 防循环、防风暴

- **P0 守卫**：① 自订阅拒绝（§5.6.2）；② 只支持 `ONCE`；③ 订阅 TTL ≤ 7 天；④ `causation_depth`：订阅表新增列，创建时按“创建它的 run 若由某次投递触发（`deliveries.trigger_kind='AGENT_RUN' AND trigger_ref=createdByRunId`），取该投递所属订阅的 depth + 1，否则 0”；超过上限（默认 8）拒绝 `CAUSATION_DEPTH_EXCEEDED`——直接阻断 A→B→A… 的自动触发链无限延长（跨 agent ping-pong）；⑤ 每个 owner 的活跃订阅数上限（默认 100）与每轮调度批量上限；⑥ 触发 prompt 大小上限；⑦ 触发 run 失败/配额超限快速进 `FAILED` 不重试风暴。
- **P1 建议**：每会话单位时间事件触发回合上限（如 N 次/分钟，超出合并或拒绝并记 `attention`）；`RECURRING` 订阅默认关闭；管理面按订阅统计失败率与熔断。
- 说明：`causation_depth` 只依赖持久记录（`agent_runs.idempotency_key = deliveries.delivery_id` ⇒ `trigger_ref = runId`），不需要给 `AgentRun` 加新列；跨订阅链深度可精确计算。

#### 5.9.3 不可信数据与提示注入边界

- 目标输出/错误摘要在触发 prompt 中被显式放入 `BEGIN/END UNTRUSTED EVENT DATA` 区块；订阅指令（`instruction`）来自订阅方创建者，是可信意图。两个区块由确定性渲染器拼接，不让事件内容改变结构或追加指令。
- 事件 payload 不包含 transcript、tool 参数/结果、`errorStack`、附件内容；只含截断的 `outputPreview`（≤2048 字符）与错误摘要（≤500 字符）。被订阅的目标输出在订阅创建时已由 `requireReadable` 校验可读，不向订阅方泄露其无权限读取的数据；dispatch 时再次校验订阅方存在与权限。
- 日志/指标不打印 outputPreview 或 instruction 全文（只打印长度/哈希/id）。

### 5.10 失败矩阵与恢复语义

| 失败点 / 场景 | 系统行为 | 用户/调用方可见结果 |
|---|---|---|
| 事件追加与状态更新同事务中任一失败 | 事务回滚：run 状态保持转换前，无事件 | 原错误路径处理（重试/失败），不会出现状态与事件不一致 |
| `AgentRun` 被清理任务 reconcile/fail interrupted | 通过 `transitions.reconciled/failInterrupted` 同事务发 `agent.run.ended`（outcome=completed 或 failed，reason 含 interrupted） | 订阅命中（若过滤 outcomes 只含 completed，则按过滤） |
| 目标 `SKIPPED` / `REJECTED` | `insertSkipped` / `reject` 也发 ended 事件（outcome=skipped/rejected），dedupe 唯一 | 订阅按 `outcomes` 过滤决定是否触发 |
| 目标永远不结束 / 取消订阅 / 订阅过期 | ACTIVE 订阅到期被置 EXPIRED；没有匹配事件则永不触发 | 无“超时错误”，可由订阅查询看到 EXPIRED；取消由 owner 发起 |
| 匹配前进程崩溃/重启 | 订阅、事件已持久化；任意 pod 的下一轮 job 继续扫 | 延迟 ≤ 一个检查周期 + 重启时间 |
| dispatcher 领取投递后崩溃 | SENDING 租约（30s）过期后可被其他 pod 重领，attempts+1；sink 幂等吸收重复 | 至多一次额外尝试；最终 DISPATCHED 或 FAILED |
| AGENT sink 创建 run 时队列容量满 | `runSubscriptionTrigger` 准入预检抛可重试 `CapacityExceededException`，**不写 REJECTED run**、不消耗幂等键 | 投递退回 PENDING，退避重试 |
| AGENT sink 已建 run、`markDispatched` 前崩溃 | 重试带同一 `idempotency_key=deliveryId`，唯一索引冲突回查返回同一 runId | 不产生第二个 run |
| SESSION 命令已发布、dispatcher 未 `markDispatched` 就崩溃 | 重试再次发布同 `deliveryId` 的命令；handler 以 `consumed_at` CAS + `enqueued_at` 标记只接受一次入队；崩溃在“已 claim 未 enqueue”的窗口由恢复扫描清除过期 claim（§5.11） | 可能多一条被跳过的重复命令；不重复产生触发回合（极端崩溃窗口见下） |
| handler 入队成功但命令 ack 失败（同一命令重试） | `consumed_at` 已置位 → 直接跳过 | 不重复入队 |
| 订阅方会话被删除/封存，或 agent 被下线/无权限/配额超限 | sink 返回不可重试失败，投递 `FAILED` + WARN + 指标；不无限重试 | 订阅状态保留（ONCE 已 MATCHED；可查投递 `last_error`） |
| 投递 attempts 达上限（5） | `FAILED`，记 `last_error`；保留至清理 | 可查；人工排查/重新订阅 |
| 事件写入时 payload 超上限 | 可截断字段截断并标记 `outputTruncated`；结构化字段保持完整 | 事件仍可用，订阅方知道摘要不完整 |
| 迁移未执行/表缺失 | Flyway 启动自动迁移保证存在（提交 `5e9f2ee32`）；未执行则 server 启动失败而不是静默吞事件 | 明确启动错误 |
| 事件保留期与订阅 TTL 配置冲突 | 创建订阅时校验 `expires_at ≤ now + retention − 1d` 拒绝；缩小 retention 配置须不低于最大 TTL | 显式错误 `TTL_EXCEEDS_EVENT_RETENTION` |

**诚实边界**：在 SESSION sink 的“handler 已 claim `consumed_at` 但尚未把消息放进内存队列”的极窄窗口内发生进程崩溃时，存在一次触发丢失的可能；缓解是 `consumed_at` 与 `enqueued_at` 两道标记 + 恢复扫描（超过 30s 未 `enqueued_at` 则清除 claim 重投），若崩溃发生在 enqueue 后 enqueued_at 落库前，恢复可能导致同一条触发多入队一次（at-least-once 的正常代价，会话重建后通常只产生一次）。这是 at-least-once 跨两个持久系统（PG 投递表 + 内存会话队列）无法消除的边界，不做 exactly-once 宣称。

### 5.11 可观测性、配置与运维

| 项 | 提案默认值 / 名称 | 说明 |
|---|---|---|
| 调度开关与周期 | `agent.events.dispatch.enabled=true`；`fixedRate("agent-event-dispatch", 1s)` | 周期是延迟上限，不是正确性前提；可配置 |
| 批量 | match 每轮 100 订阅；dispatch 每轮 50 投递；claim lease 30s | 防止单轮过长 |
| 重试 | maxAttempts=5；退避 5s / 30s / 2m / 10m | 租约过期重领也计 attempts |
| 默认/最小/最大 TTL | 24h / 60s / 7d | 对齐 desktop watch 的 TTL 区间 |
| 事件保留 | `agent.events.retention.days=30`（须 > 最大 TTL + 1d） | 按 `recorded_at` 分批清理 |
| 终态订阅/投递保留 | 7 天 | 清理顺序：deliveries → subscriptions → events |
| payload 上限 | 总 8 KiB；`outputPreview` 2048 字符；错误摘要 500 字符 | 写入前截断并标记 |
| 指令/过滤上限 | instruction ≤ 4000 字符；eventTypes ≤ 16；idempotencyKey ≤ 128 | 创建时校验 |
| 防循环 | `causation_depth` 上限 8；每 owner 活跃订阅 ≤ 100 | §5.9.2 |
| 指标（提案名） | `agent_events_appended_total{type}`、`agent_event_subscriptions_active`、`agent_event_deliveries_pending`、`agent_event_delivery_attempts_total`、`agent_event_delivery_failed_total{reason}`、`agent_event_match_latency_ms`（occurred→delivery created）、`agent_event_trigger_latency_ms`（delivery created→dispatched） | P0 打点 + WARN 日志；P1 可加管理列表页 |
| 日志 | INFO：订阅创建/取消/命中、投递创建/成功、触发创建（带 subscriptionId/deliveryId/eventId/runId/sessionId）；WARN/ERROR：重试、失败、恢复扫描；**不打印 prompt/输出全文** | 与现有 logback 约定一致 |
| 清理任务 | `AgentEventCleanupJob`（每日或固定间隔，分页 delete limit 1000） | 删除顺序保证 FK 不阻塞；先删过旧 deliveries 再删终态订阅/过期事件 |
| 恢复扫描 | 在 dispatch job 内：`consumed_at < now()-30s AND enqueued_at IS NULL AND state='DISPATCHED'` → 清 `consumed_at` 并重新发布命令（重新置投递为 PENDING 或直接重发命令，提案取重发同 `deliveryId` 命令，命令端 CAS 幂等） | 关闭 §5.10 的窄窗口 |

数据写入顺序与锁顺序（避免死锁，提案）：`AgentRunLifecycleTransitions` 事务只碰 `app.agent_runs` → subject 级 advisory lock → `app.agent_events`；matcher 事务按 `app.agent_event_subscriptions` → `app.agent_event_deliveries`；dispatcher 事务只碰 `app.agent_event_deliveries`；sink 不在上述事务内执行（先提交 claim，再执行 sink，再提交结果），避免长事务/锁跨 RPC。

## 6. 需求验收矩阵与测试计划

> 下表是**实现阶段**的验收用例；本轮只做设计，未运行任何实现测试。P0 实现完成后按既定约定主动跑 dev 环境 E2E（等价于 T1/T2/T10/T11 的联调版本）。

| 用例 | 场景 | 期望结果 |
|---|---|---|
| T1 主闭环 | 主会话订阅目标 `AgentRun` 的 `agent.run.ended`（ONCE）→ 目标正常完成 | `agent_events` 有 started + ended；订阅 `MATCHED`；`deliveries` 一条 `DISPATCHED`；`AGENT_EVENT_TRIGGER` 命令入队并执行一次事件触发回合；turn transcript source=`agent_event`；再次扫描不重复触发 |
| T2 迟到订阅 | 目标已 `COMPLETED` 后再创建 ONCE 订阅 `agent.run.ended` | 下一调度周期即从事件日志命中并触发（`afterSeq=0` 补触发），不要求目标再次运行 |
| T3 终态覆盖 | 目标分别 `FAILED` / `TIMEOUT` / `CANCELLED` / `REJECTED` / `SKIPPED`，以及僵死 run 被 `StaleRunCleanupService` reconcile/fail interrupted | 每种路径都有一条 `agent.run.ended`，outcome 正确、有 reason 摘要；`outcomes` 过滤只命中匹配值；无重复 ended（dedupe） |
| T4 事件与订阅分离 | 同一事件命中两个订阅；随后取消/删除其中一个订阅 | 两个订阅各自产生独立投递；取消/删除不影响事件日志与其他订阅；事件行不被更新 |
| T5 并发注册竞态 | 目标完成与订阅创建并发（可控屏障重复 100 次；含 `fromNow=false/true` 两档） | 每个订阅在保留期内最终恰好一条有效触发（无漏、ONCE 不重复）；`fromNow=true` 不包含创建前已提交事件、不丢创建后事件 |
| T6 崩溃与租约 | dispatcher claim 后模拟崩溃（不 markDispatched，等待 lease 过期）；分别测 AGENT 与 SESSION sink | 租约过期被重领；AGENT 重试返回同一 runId（`idempotency_key` 唯一，`agent_runs` 只多一行）；SESSION 重复命令被 `consumed_at` CAS 跳过（会话只入队一次） |
| T7 多 pod 并发 | 两个 dispatcher 实例同时扫描同一批订阅/投递 | `(subscription_id,event_id)` 唯一；ONCE 的 CAS 只成功一次；每个投递只有一个 pod 执行 sink |
| T8 取消与过期 | ACTIVE 订阅 cancel；ACTIVE 订阅过期；已建 PENDING 投递后订阅过期 | cancel 把 PENDING 投递置 CANCELLED、不再触发；过期不产生新匹配；过期前已建的 PENDING 投递仍继续投递（I8） |
| T9 订阅校验与权限 | 订阅他人 run、目标不存在、未知事件类型、空事件类型、超长 instruction、非法 TTL、`idempotencyKey` 重复、自订阅 | 分别返回 `FORBIDDEN`/`TARGET_NOT_FOUND`/`UNSUPPORTED_EVENT_TYPE`/`INVALID_TTL` 等；重复 idempotencyKey 返回既有订阅不新增；`SELF_SUBSCRIPTION_NOT_ALLOWED` |
| T10 AGENT sink 身份与准入 | AGENT 订阅方触发；订阅方 agent 未发布/无权限/配额超限；队列满；dispatch 前权限被撤销 | 新 run `userId=ownerUserId`、`triggeredBy=SUBSCRIPTION`、`idempotency_key=deliveryId`；配额回调按 owner 计费；队列满为可重试且不落 REJECTED run；权限/发布失败为终态 `FAILED` 并记录 `last_error` |
| T11 会话触发不抢占 | 订阅方会话有活跃用户回合时投递事件触发 | 当前用户回合不被 steer（`sendTrackedMessage` 路径不触发）；事件触发进入独立队列 lane，在当前回合结束后作为新回合执行；既有 `TASK_NOTIFICATION`/`USER_INPUT` 相对顺序与历史一致（新增单测锁定） |
| T12 prompt 边界与有界 | 目标输出 > 上限、错误摘要含换行、输出含伪造指令文本 | 事件 payload ≤8KiB、preview 截断并 `outputTruncated=true`；prompt 中事件数据位于 UNTRUSTED 区块、instruction 在其后；日志不含输出全文 |
| T13 写入路径守门 | 枚举 `AgentRun` 终态写入点（§3.3 表 9 处）；新增直接调 store 终态写方法的反例 | 所有转换经 `AgentRunLifecycleTransitions`；编译期/测试阻止绕过；每个路径恰好一条 ended（同 subject/dedupe 冲突不重复） |
| T14 core-ng / 迁移 | 空库与已有 V76 库启动；实体/视图校验；Flyway V77 | 迁移成功、`AgentEventStoreModule` 绑定顺序正确、表名/索引存在；无 primitive/Object 字段导致启动失败 |
| T15 清理与保留 | 事件保留 30d、订阅终态 7d 的清理任务；`TTL > retention` 创建 | 清理按 deliveries → subscriptions/events 顺序分批成功无 FK 阻塞；创建被 `TTL_EXCEEDS_EVENT_RETENTION` 拒绝 |
| T16 防循环 | 构造 A run → 触发 B run → B 订阅 A 的已 ended run；订阅链 depth 递增超过 8 | depth 正确累加并可查；超过上限创建被拒 `CAUSATION_DEPTH_EXCEEDED`；owner 活跃订阅超限被拒 |
| T17 同事务原子性 | 模拟事件 INSERT 失败（约束/磁盘/故障注入） | `agent_runs` 状态更新回滚（保持原状态），无幽灵事件；原错误路径可见 |
| T18 恢复扫描 | handler 写 `consumed_at` 后不入队且不 markEnqueued，等待 30s | 恢复扫描清除过期 claim 并重发同 `deliveryId` 命令，最终入队一次（或在崩溃极限下按 at-least-once 记录重复） |

测试层次：core-ai 纯单测（`AgentEventFilter`、`AgentEventTriggerPrompt` 字节级稳定、coordinator 状态机可用内存 store fake）；server 用既有 PG 测试框架做存储/事务/并发（`SKIP LOCKED`、租约、唯一键、事务回滚）；会话层单测覆盖 `SessionCommandQueue` mode 顺序与 `executeEventTriggers`；启动校验测试覆盖 core-ng entity/view 与模块绑定。

## 7. 分期实施计划（提案）

### 7.1 P0：闭环最小可用（ONCE + Resident 事件源 AgentRun + 两类 sink）

- **core-ai**
  - 新增 `ai.core.event` 包：`AgentLifecycleEvent` / `NewAgentEvent` / 类型常量 / `AgentEventSubscription` / 枚举 / `AgentEventFilter` / `AgentEventSubscriptionCoordinator` / `AgentEventTriggerPrompt` / SPI 接口（§5.3）。
  - `core-ai/src/main/java/ai/core/session/SessionCommandQueue.java`：新增 `CommandMode.EVENT_TRIGGER`、`enqueueEventTrigger`；核对优先级比较器并补顺序单测。
  - `core-ai/src/main/java/ai/core/session/InProcessAgentSession.java`：`executeCommands` 新分支、`executeEventTriggers`、不 steer、`transcript` 标记。
  - `core-ai/src/main/java/ai/core/session/transcript/TranscriptKinds.java`：新增 `SOURCE_AGENT_EVENT`。
- **core-ai-server（迁移与持久化）**
  - `core-ai-server/src/main/resources/db/migration/V77__agent_event_subscription.sql`（§5.5.1，含 `causation_depth`、`enqueued_at` 与 `agent_runs.idempotency_key`）。
  - 新包 `ai.core.server.event`：`AgentEventStoreModule`、`PgAgentLifecycleEventStore`、`PgAgentEventSubscriptionStore`、`PgAgentEventDeliveryStore` 及行视图、`AgentEventSubscriptionService`、`AgentEventDispatchJob`、`AgentEventCleanupJob`、`SessionAgentTriggerSink`、`AgentRunTriggerSink`、`AgentRunLifecycleTransitions`。
  - `ServerApp` 加载新模块；按 `@Inject` 解析顺序放在 `AgentRunnerModule`/`SessionModule`/`MessagingRuntimeModule` 之后（具体顺序实现时按模块依赖图确认）。
- **core-ai-server（写入路径收口）**
  - `AgentRunner`（`markRunning`/`runWithTimeout`/`markRunFailedIfUnfinished`/`cancel`/`reject`/`executeLLMCall`/`scheduleTimeout`）、`AgentRunBuilder.updateRunStatus`、`AgentRunStore`/`PgAgentRunStore`/`PgAgentRunRow`、`AgentRunService.triggerFromSubscription`、`TriggerType.SUBSCRIPTION`；
  - `AsyncInvocationWorker`（`markRunningIfPending` 改走 transitions）、`AsyncInvocationFinalizer`（调用 transitions，复用已有外层事务）、`AsyncAdmissionService`（确认不嵌套事务）、`StaleRunCleanupService`（transitions）、`AgentScheduler.recordSkippedRun`（transitions.insertSkipped）。
  - `CommandType.AGENT_EVENT_TRIGGER`、`SessionCommand.agentEventTrigger(...)`、`InProcessCommandHandler.handleAgentEventTrigger`、`SessionAgentTriggerSink`。
- **测试**：§6 的 T1–T18（P0 范围内；RECURRING 相关项 P1）；core-ng 启动校验；迁移在空库/已有库验证；**实现完成后按既定要求主动跑 dev E2E**（至少覆盖 T1、T2、T10、T11 与多副本调度）。
- **入口**：P0 只交付内部 service 方法 + 最小测试入口（不含最终模型工具/HTTP 契约；等 Q1 拍板再加薄适配器）。

### 7.2 P1：能力扩展（不改 P0 语义）

- `RECURRING` 模式 + 同一订阅按 `subject_seq` 有序投递（一次仅一条未完成投递）与批量/配额策略；
- 会话 Task Run 事件源：server 侧 `taskRuns().openRoot(...)`/`requestQueued` 接入（`InProcessCommandHandler.handleSendMessage`、SSE / schedule 入口）与 `SessionEventListenerWiring` 挂非阻塞 `TaskRunObserver`；subject 带 `sessionIncarnation/taskRunId/runGeneration`；事件 `session_task_run.*`；
- 事件目录扩展：`agent.run.paused/resumed`、`artifact` 里程碑、可采样的工具级事件（复用 core `AgentLifecycleEventLifecycle`）；
- 触发入口：按 Q1 结论实现模型工具（`subscribe_agent_event` 等）/ 内部 HTTP API / A2A 扩展；订阅列表/取消 API 与最小管理界面；
- 每会话事件触发速率限制、失败率熔断、指标看板；
- `causation_depth`、owner 配额等 P0 简化项加固。

### 7.3 P2：长期演进（保持同一 SPI）

- 把 sink 扩展为 workflow 触发、A2A task、desktop 渠道通知等；把事件存储/总线适配为 Kafka/Temporal 等外部实现（方案 F）；
- 子 agent 级 subject、等待多个事件（barrier）与条件聚合；
- CLI/desktop 复用 core 事件/订阅契约（desktop `WatchStore` 映射为特定 sink），不破坏既有 IM 通知行为。

### 7.4 明确不做（v1）

不把 token/工具流式片段做成持久事件；不承诺 exactly-once；不做任意表达式/脚本过滤；不把本机制当业务 workflow/DAG 引擎；不改变 `SessionCompletionNotifier`、desktop watch、后台任务通知的现有行为；不改变 `AgentRunner` 的并发与 `waitCapability DISABLED` 约束。

## 8. 决策台账（ADR 摘要）

| ID | 决策 | 推荐值 | 备选与否决理由 | 主要落点 |
|---|---|---|---|---|
| D1 | v1 的订阅目标（subject） | `agent.run` = `AgentRun.id`；会话 Task Run / 子 agent 留 P1/P2 | 同时接 session Task Run：server 当前不调 `openRoot`、无 observer，等于顺带做会话 admission 改造；子 agent 无 durable run 身份 | §3.4, §5.4, §7 |
| D2 | 事件模型命名与形态 | core `ai.core.event.AgentLifecycleEvent`；开放事件类型字符串 + `schemaVersion` + `dedupeKey` | 复用/扩展 `ai.core.api.server.session.AgentEvent`：语义冲突、破坏 UI 事件与监听器；字段写死枚举不便扩展 | §5.3.1 |
| D3 | v1 事件目录 | `agent.run.started`、`agent.run.ended`（含 outcome/reason/outputPreview/trace/token）；流式片段排除 | 仅 ended（无 started 也能用，但保留成本极低）；全量工具/流式事件（高频、成本与噪声不可控） | §5.4.1 |
| D4 | 持久化划分 | 三张独立表（events / subscriptions / deliveries）+ `agent_runs.idempotency_key`；事件 30d、TTL 24h/最大 7d | 方案 C 订阅内嵌/无事件日志：不满足 R4 独立持久化、迟到订阅无法覆盖任意事件、无回放；把订阅塞进 `agent_runs.data`：单表 JSONB 无法索引/状态机/一对多 | §5.5 |
| D5 | core / server 分层 | core 放模型、过滤、协调器、SPI、prompt 渲染；server 放 PG store、Job、两个 sink 与 transitions | 全放 server：不满足“core 底层”与 CLI/desktop 复用；全放 core 引 DB/HTTP 依赖违反模块边界 | §5.1, §5.3 |
| D6 | 匹配/投递执行架构 | 周期调度（1s）+ PG `FOR UPDATE SKIP LOCKED` + 租约；afterCommit 唤醒仅优化延迟 | 事件 append 事务内同步匹配：订阅晚于事件时漏；内存回调（方案 B）：崩溃/跨 pod 失效；外部总线（方案 F）：过重 | §5.7 |
| D7 | 事件与状态一致性 | `AgentRunLifecycleTransitions` 唯一入口，同一事务 UPDATE + INSERT；复用调用方事务，内部不 `beginTransaction` | 事务后异步补发事件：状态变而事件丢；DB trigger：逻辑藏数据库、payload 演进与测试困难（保留为备选） | §5.4.2；`TransactionManager.java:47-49` |
| D8 | 事件顺序与序号 | 每 subject 连续 `subject_seq`；append 与 `fromNow` 订阅创建共用 subject 级 advisory xact lock 串行 | 仅全局 BIGSERIAL：提交顺序≠分配顺序，`from_now` watermark 可能跳过随后提交的低序号事件 | §5.4.2, §5.7.2 |
| D9 | 默认覆盖历史 | `afterSeq=0` 默认（含订阅前已发生事件，迟到/并发安全）；`fromNow=true` 可选 | 默认 `from_now`：主用例里调用与订阅并发、目标很快结束时必漏触发 | §5.6.2, §5.7.2 |
| D10 | 模式 | P0 只支持 ONCE；RECURRING 放 P1（含按订阅有序约束） | P0 同时交付 RECURRING：需要排序/背压/失败熔断，扩大首期风险 | §5.7.3, Q2 |
| D11 | 两类触发 sink | SESSION：新 `CommandType.AGENT_EVENT_TRIGGER` + `CommandMode.EVENT_TRIGGER` 队列 lane，不 steer；AGENT：新 run，`TriggerType.SUBSCRIPTION` + `idempotency_key=deliveryId`，队列满走准入预检 | 复用 `SEND_MESSAGE`：会 steer 进行中的用户回合；复用 `TASK_NOTIFICATION`：语义与 XML/任务状态耦合，污染后台任务通知路径及相关 filter | §5.8 |
| D12 | 投递语义 | at-least-once + 唯一键 + sink 幂等键 + `consumed_at/enqueued_at` 标记；不承诺 exactly-once | exactly-once：跨 PG、命令队列、内存会话队列不可实现且成本过高；内存回调一次：不可靠 | §5.2 I7, §5.10 |
| D13 | 安全与内容边界 | owner-scoped 可读校验；触发用订阅方身份/配额；事件摘录为 UNTRUSTED 区块；输出/错误有界截断 | 把目标输出直接当指令/无界注入 prompt：提示注入与 token 爆炸；继承目标权限：越权 | §5.6, §5.9 |
| D14 | 订阅/触发入口 | 本轮不锁定；P0 只提供服务方法与最小测试入口；工具/HTTP/A2A 适配器待 Q1 | 顺手定义模型工具契约：用户明确“暂时不定什么 trigger 方式”，提前锁定会限制后续设计 | §0.2 R3, §9 Q1 |
| D15 | 与旧先例的关系 | desktop watch、core 后台任务通知、server `SessionCompletionNotifier` 均不改；新机制并行，未来可借 SPI 统一 | P0 迁移 desktop WatchStore 到 core：范围膨胀、风险高 | §3.2, §7.3 |

## 9. 待用户 Review 的关键决策（不是已批准项）

| 编号 | 问题 | 本稿推荐 |
|---|---|---|
| Q1 | 订阅入口与“触发目标 agent 的方式”仍未定：P0 是否只交付内部 service/SPI + 最小测试入口，模型工具 / HTTP API / A2A 扩展留到专门设计？ | 推荐 P0 不锁定入口；实现时提供一个内部/测试用最小入口完成 dev E2E，正式入口由用户拍板 |
| Q2 | v1 是否只做 ONCE（命中一次即 `MATCHED`），RECURRING 放 P1？ | 推荐是；DDL/模型保留 mode，不在 P0 交付重复模式 |
| Q3 | 订阅方端点 v1 是否同时交付 SESSION 与 AGENT 两类？ | 推荐两类都交付（会话保留上下文；agent 定义适用于无状态主 agent 的“继续一轮 run”）；若希望缩小首期，可先 SESSION、AGENT 后置 |
| Q4 | 事件是否对**所有** `AgentRun` 默认写入（无订阅者时也写）？ | 推荐是（每 run 约 2 行、payload 有界、保留 30 天）；否则“事件与订阅独立”与迟到订阅补触发都落空 |
| Q5 | 子 agent（`sessionId` 以 `subagent:` 开头）发起订阅如何处理？ | 推荐 P0 拒绝 `SUBAGENT_NOT_SUPPORTED` 并要求由其父会话发起；或映射到父会话（需额外上下文推导） |
| Q6 | `TriggerType` 新增 `SUBSCRIPTION` 命名、`agent_runs` 新增 `idempotency_key` 列是否接受？ | 推荐接受；命名可改（如 `AGENT_EVENT`），语义不变 |
| Q7 | P1 优先级：会话 Task Run 事件源（需接 server `openRoot`/`TaskRunObserver`） vs 工具级/里程碑事件扩展，哪个先做？ | 推荐先做会话 Task Run 源（覆盖面更大、与 desktop 语义对齐），工具级事件按需采样 |

## 10. 风险、反方与未决项

- **额外 LLM 成本**：每次触发都会让订阅方多跑一段上下文（AGENT sink 多一个新 run，SESSION sink 多一个回合）。缓解：只订阅低频里程碑、默认 ONCE、TTL 有界、instruction 有界；同步短调用继续用既有 subagent/`call`/A2A 等待（§1.3、LangChain 文档、MAST）。这不是“零成本”的功能，用户需接受其适用边界。
- **运行链的可用性耦合**：事件与 run 状态同事务意味着事件表写入失败会阻止状态提交（§5.4.2）。这是有意选择（不让状态与事件分叉），但需监控事件写入错误与表容量；迁移必须在代码上线前生效（Flyway 启动自动迁移已具备）。
- **轮询延迟**：默认 1s tick 使“结束→触发”有秒级延迟；对跨回合继续做事的场景可接受；`afterCommit` 唤醒可降低同 pod 命中延迟。若未来要求毫秒级/跨区域，再以 SPI 换外部总线（方案 F）。
- **投递重复与极窄丢失窗口**：at-least-once 允许重复投递（sink 幂等吸收）；SESSION sink 的“claim 后进程崩溃”窗口由 30s 恢复扫描与 `enqueued_at` 标记收敛，极端时序可能多入队一次，不宣称 exactly-once（§5.10）。
- **多 agent 失配风险**（MAST）：机制只保证“事件→触发”可靠，不保证订阅方对事件内容的正确理解；因此事件摘录有界、结构化、带 trace/run 引用，订阅指令来自订阅方自己，并在 prompt 中显式区分数据与指令。
- **实现复杂度**：P0 涉及 core 会话队列改动、server 9 处 AgentRun 写入路径收口、3 张表 + 1 个 Job + 2 个 sink；文件级清单见 §7.1。实现前需用户先拍板 §9 的 Q1–Q6，实现后必须跑 dev E2E。
- **未做/未核实**：本轮未修改任何代码、未建迁移、未跑实现测试/E2E；未进行独立 AI 评审（见 §11）；外部调研的未核实项见 §2.3。

## 11. Review 记录与修改记录

- **状态**：DRAFT v0.1；本文由主 agent 按用户指定的 tech design 工作流撰写。尚未经独立 AI 评审（如按既有约定交 agy `gemini-4-neon` 只读评审，需另行执行并记录实际模型），也不构成用户批准；实现前需用户确认 §9 关键决策。
- **修改记录**：
  - v0.1（2026-12-21）：初稿；含第一性原理需求重写、业界/学界调研、core-ai 现状盘点、A–F 方案对比与推荐（D）、推荐方案详细设计、验收矩阵、分期、决策台账、待拍板项与参考资料。

## 12. 参考资料与证据分级

### 12.1 外部来源（本轮 2026-12-21 访问/抓取）

| 来源 | 链接 | 证据类型 | 本轮核实程度 |
|---|---|---|---|
| A2A Protocol — Life of a Task | https://a2a-protocol.org/latest/topics/life-of-a-task/ | 标准规范 | 抓取正文：任务生命周期、终态不可变、后续交互规则 |
| A2A Protocol — Specification（Overview / Task / Push Notification / Streaming） | https://a2a-protocol.org/latest/specification/ | 标准规范 | 抓取内容：TaskState、push notification config 持久性、at-least-once、幂等、事件顺序/多流广播 |
| A2A Protocol — Streaming & Asynchronous Operations | https://a2a-protocol.org/latest/topics/streaming-and-async/ | 标准规范 | 搜索结果摘要（Push Notifications for disconnected scenarios） |
| Temporal — Workflow message passing（Java SDK） | https://docs.temporal.io/develop/java/message-passing | 厂商文档 | 抓取正文：Query/Signal/Update、External Signal、Signal-With-Start |
| Restate — Signals and external events | https://docs.restate.dev/develop/java/awakeables | 厂商文档 | 抓取正文：Signal / Awakeable / Workflow promise、跨重启、先到后消费 |
| Inngest — Wait for event | https://www.inngest.com/docs/reference/functions/step-wait-for-event | 厂商文档 | 抓取正文：`step.waitForEvent`、timeout、match/if |
| AWS Step Functions — Service integration patterns（Wait for Callback with Task Token） | https://docs.aws.amazon.com/step-functions/latest/dg/connect-to-resource.html | 厂商文档 | 抓取正文：task token、SendTaskSuccess/Failure/Heartbeat、HeartbeatSeconds |
| AutoGen Core — Agent Runtime Environments | https://microsoft.github.io/autogen/stable/user-guide/core-user-guide/core-concepts/architecture.html | 开源文档 | 抓取正文：runtime 管理 agent 身份与生命周期 |
| AutoGen Core — Topic and Subscription | https://microsoft.github.io/autogen/stable/user-guide/core-user-guide/core-concepts/topic-and-subscription.html | 开源文档 | 抓取正文：Topic=(type, source)、Subscription、TypeSubscription、投递语义 |
| LlamaIndex — Workflows Introduction | https://developers.llamaindex.ai/python/llamaagents/workflows/ | 开源文档 | 抓取正文：event-driven steps、typed events、`send_event`/`collect_events` |
| LlamaIndex — Events API Reference | https://developers.llamaindex.ai/python/workflows-api-reference/events/ | 开源文档 | 抓取正文：StartEvent/StopEvent/InputRequiredEvent/HumanResponseEvent 等 |
| LangChain — Multi-agent | https://docs.langchain.com/oss/python/langgraph/multi-agent | 开源文档 | 抓取正文：subagents/handoffs/skills/router、成本对比、反方提醒 |
| Akka — Actor lifecycle（Watching Actors） | https://doc.akka.io/libraries/akka-core/current/typed/actor-lifecycle.html | 开源文档 | 抓取正文：watch/Terminated/watchWith/unwatch、顺序无关、重复可能 |
| Erlang/OTP — Processes（Monitors） | https://www.erlang.org/doc/system/ref_man_processes.html | 开源文档 | 抓取正文：monitor/DOWN/noproc、单向、独立 monitor、demonitor |
| Microservices.io — Transactional outbox | https://microservices.io/patterns/data/transactional-outbox.html | 模式文档 | 抓取正文：同事务 outbox、relay 可能重复、消费者幂等 |
| Kubernetes — API Concepts（list/watch/resourceVersion/410） | https://kubernetes.io/docs/reference/using-api/api-concepts/ | 标准文档 | 抓取（内容较长，核对相关章节标题与语义） |
| CloudEvents | https://cloudevents.io/ | 标准规范 | 抓取首页：通用事件信封规范与多协议绑定 |
| Helland, *Life Beyond Distributed Transactions: An Apostate's Opinion*（CIDR 2007） | https://www.ics.uci.edu/~cs223/papers/cidr07p15.pdf | 同行评议/立场论文 | PDF 可访问（未逐页抽取正文） |
| Garcia-Molina & Salem, *Sagas*（SIGMOD 1987） | https://www.cs.cornell.edu/andru/cs711/2002fa/reading/sagas.pdf | 同行评议 | PDF 可访问（未逐页抽取正文） |
| Eugster et al., *The Many Faces of Publish/Subscribe*（ACM CSUR 2003） | https://dl.acm.org/doi/10.1145/857076.857078 | 同行评议 | 仅书目/领域知识，未抓取全文 |

### 12.2 学术预印本（arXiv 摘要页核对）

| 文献 | 链接 | 备注 |
|---|---|---|
| Cemri et al., *Why Do Multi-Agent LLM Systems Fail?*（arXiv:2503.13657v3） | https://arxiv.org/abs/2503.13657 | 摘要：MAST 14 模式 / 3 类、1600+ 轨迹、7 框架、κ=0.88 |
| Tran et al., *Multi-Agent Collaboration Mechanisms: A Survey of LLMs*（arXiv:2501.06322） | https://arxiv.org/abs/2501.06322 | 摘要：actors/types/structures/strategies/coordination protocols 框架 |
| Wang et al., *A Survey on Large Language Model based Autonomous Agents*（arXiv:2308.11432v7） | https://arxiv.org/abs/2308.11432 | 摘要：统一框架与综述 |
| Hong et al., *MetaGPT: Meta Programming for A Multi-Agent Collaborative Framework*（arXiv:2308.00352v7） | https://arxiv.org/abs/2308.00352 | 摘要：SOP 编码、多角色装配线 |
| Gao et al., *AgentScope: A Flexible yet Robust Multi-Agent Platform*（arXiv:2402.14034v2） | https://arxiv.org/abs/2402.14034 | 摘要：消息交换核心、actor-based 分布式框架、容错 |

### 12.3 内部事实与设计依据（源码/文档，HEAD `a8621c424`）

- 桌面观看/订阅设计：`docs/cn/design-desktop-session-lifecycle-subscriptions.md`（`:92` 否决内存事件订阅、`:93` 推荐持久关注 + Outbox、`:115-120` Query/Signal、list-watch、Outbox 借鉴；§9 首期不强制唤醒渠道 agent）。
- 旧对比调研：`docs/cn/analysis-deepseek-super-agent-vs-core-ai.md:355`（子代理/会话之间共享事件缺口）、`:431`、`:454`。
- 异步等待边界（不是跨会话订阅）：`docs/cn/design-agent-async-wait-barrier.md`。
- core 生命周期：`core-ai/.../agent/lifecycle/AbstractLifecycle.java:24-88`、`core-ai/.../agent/Node.java:242-254`、`core-ai/.../session/lifecycle/TaskRunObserver.java:9-18`、`TaskRunCoordinator.java:500-502,557-568`、`core-ai/.../session/InProcessAgentSession.java:181-199,383-415,573-586,613-640`、`core-ai/.../session/SessionCommandQueue.java:23-24,31-34,76-77,257-260`、`core-ai/.../session/transcript/TranscriptKinds.java:28-29`。
- 会话 UI 事件接口：`core-ai-api/.../session/AgentEvent.java:6-8`、`AgentEventListener.java:6-61`。
- server run：`core-ai-server/.../domain/{AgentRun,RunStatus,TriggerType}.java`、`db/migration/V27__agent_runs.sql`、`run/{AgentRunner,AgentRunBuilder,AgentRunService,PgAgentRunStore,AgentRunStore,AgentRunExecutionCore}.java`、`schedule/AgentScheduler.java:127-140`、`trace/maintenance/StaleRunCleanupService.java:119-130`、`async/{AsyncAdmissionService,AsyncInvocationFinalizer,AsyncInvocationWorker}.java`。
- server 会话/命令/持久化：`session/{SessionEventListenerWiring,AgentSessionManager,SessionCompletionNotifier}.java`、`messaging/{CommandPublisher,PgCommandQueue,InProcessCommandHandler,CommandType,SessionCommand}.java`、`AsyncInvocationModule.java:61`、core-ng `TransactionManager.java:47-49`。
- CLI Task Run 接入点：`core-ai-cli/.../appserver/{SessionRunApi.java:42,EngineSessionMessageForwarder.java:30,EngineScheduler.java:358,SessionLifecycleSource.java:24,92}`。

<!-- END -->

