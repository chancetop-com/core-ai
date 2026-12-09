# DeepSeek Super-agent 与 core-ai-cli/desktop 架构对比分析

> 日期：2026-11-02
> 对比对象：DeepSeek Harness 团队《Super-agent 设计探索：迈向更自主的 Agent 系统》（2026-10-31）及 `dsh-superagent-prototype`；core-ai-cli / core-ai-desktop（必要时对照 core-ai-server）
> 结论先行：**DeepSeek 的文章不是模型论文，而是一篇 agent 系统架构设计文章 + 一个研究原型。它真正提出的不是“更强的 agent”，而是“把会话管理从人手里移到系统里”。core-ai 的底层零件（多会话、子代理线程、后台任务、steering、沙箱、定时任务、渠道桥、审批与治理）大多已经具备；缺的是把这些零件组织成“持续在线的同事”的三层上层建筑——Task/Thread 领域对象、intake 研判层、全局上下文所有者。这三层里，前两层可以低成本补，第三层需要谨慎，因为 core-ai 的产品优势恰恰是“可检查、可审计、可接管”。**

---

## 0. 结论摘要

1. **DeepSeek 的四个特征（连续、高效、主动、持久）对应五个模块（双层架构、事件驱动、面向人的交互、计算/状态/环境分离、Watchdog）。** 其中最具结构性的是三个选择：Router/Worker 分层、Thread 订阅直通、系统级状态与执行环境解耦。其余（Inline & Spill、投机执行、异步 ReAct）是围绕这三个选择的优化。

2. **core-ai 与 Super-agent 的分歧不在“能力清单”，而在“谁来做路由”。** DeepSeek 把路由交给一个常驻的 LLM Router 会话；core-ai 把路由交给确定性 bindings（OCG 渠道桥）+ 用户自己（会话列表）。前者换来主动性与跨信道连续，后者换来可预测、可审计、低成本和离线可用。

3. **core-ai 的会话模型是“产品的一等对象”，Super-agent 的会话模型是“系统的实现细节”。** 这不是简单的先进/落后：core-ai 的 transcript、diff、审批、replay、产物、权限都挂在 session 上，隐藏 session 会同时隐藏这些可检查性。更合适的目标是“默认以 Task 呈现，随时可下钻到 Session”，而不是取消 Session。

4. **core-ai 已经具备 Super-agent 的大部分“执行面”零件：** 每 workspace 一个引擎、多会话并行、子代理线程持久化、回合内 steering、后台任务、定时任务、OCG 渠道桥、通知回复上下文、服务端沙箱、配额与背压、time/token/cost 预算。差距集中在“调度面”和“记忆面”。

5. **最值得补的三件事，按投入产出排序：**
   - **Task 视图 + 会话索引**（P0，低风险）：把“一次请求及其后续”聚合为 Task，给 intake 和主 agent 一个跨会话检索/读取工具；
   - **observe-first 的 intake 研判层**（P0/P1）：先只记录“系统本会接哪些活”，再逐步放开自动接单；
   - **语义 Watchdog**（P1）：用定时任务 + 只读巡检实现，先报告不自动修。

6. **不建议照搬的三件事：** 用单个全局 LLM 会话取代 desktop main 的确定性路由；把 session 完全隐藏；在没有 Mandate/Policy 的情况下让主动任务自动执行。这三点都会削弱 core-ai 现有的安全与可审计优势。

---

## 1. 对象与事实边界

### 1.1 DeepSeek 这篇文章是什么

- **发布时间与形态**：2026-10-31 晚间，DeepSeek Harness 团队在官方公众号/知乎发布《Super-agent 设计探索：迈向更自主的 Agent 系统》；同日开源 `deepseek-ai/dsh-superagent-prototype`（MIT，TypeScript）。
- **作者与定位**：文章由 Yujia Qiao 执笔并完成系统实现，团队共同实践；文中明确说明这是“面向工程实践的架构思路探讨，并非对现有产品功能的介绍”。
- **原型与文章的差异**：仓库 README 明确写明“研究原型，不是 DeepSeek 官方产品”，且为了公开发布做过适配，**与内部版本、文章描述的实现在细节上并不完全一致**；文章中的部分设计尚未在原型中实现。
- **实验的边界**：约 300 条消息/次、其中约 20 条工作请求，编码工作用“只消耗时间的工具”替代，每种方案跑 5 次；消息间隔与工作时长按 1/4 缩放，模型调用时间未缩放。**它测的是调度与协作，不是代码质量，也不是生产性能。** 文章自己也称结果为“初步参考”。

因此，本文把它当作**架构参照**，而不是“经过验证的结论”。引用其数字时会同时标注实验边界。

### 1.2 core-ai 的对比对象

core-ai 不是单一产品，而是三个执行面：

| 执行面 | 形态 | 关键事实 |
|---|---|---|
| core-ai-cli | 本地 agent 引擎（GraalVM 原生二进制） | `InProcessAgentSession` + `AgentEventListener`；逐轮持久化 `.data`；审批走 `ServerPermissionLifecycle`；子代理线程、后台任务、定时任务、memory、skills、MCP、A2A |
| core-ai-desktop | Electron 壳 + 每 workspace 一个引擎进程 | 引擎通过 stdio JSON-RPC 暴露 `session/*`；renderer 不做 agent loop；main 负责 supervisor、OCG 渠道桥、定时唤醒、浏览器/computer use |
| core-ai-server | 平台运行时 | 共享 JVM 编排 + MongoDB 状态 + 每会话沙箱 Pod；会话/运行/调度/渠道/SSE/配额/追踪 |

本文以 **CLI/desktop 的产品形态**为主，server 作为“执行面/资源面”的必要对照。原因是：Super-agent 主要解决“个人/小团队的常驻 agent”，这与 desktop 的定位最接近；server 的多租户与沙箱治理则是另一个维度。

### 1.3 方法与局限

- **方法**：阅读原文与原型 `000/001/003/007` 四份文档；对照本仓库的 desktop/CLI/session/渠道/沙箱/治理设计文档；对关键事实做代码抽查（如默认 workspace、`search_sessions` 的分布、会话/引擎结构）。
- **没有做的事**：没有运行 `dsh-superagent-prototype`，没有做端到端 benchmark，没有在生产环境验证 core-ai 的并发/成本数字。**因此本文的架构判断置信度高，性能判断置信度低。**
- **文档可能滞后于代码**：core-ai 的部分能力（云续跑、A2A 持久 Thread、desktop 渠道桥）处于设计/分期落地状态，文中用“设计中/部分具备”标注；具体以代码为准。
- **原型的数字不是生产结论**：如前所述，合成负载、编码工具替代、5 次运行、时间缩放，决定了它只能用于比较“调度形状”，不能用于估算真实收益。

---

## 2. Super-agent 拆解

### 2.1 四个特征与五个模块

| 特征 | 含义 | 支撑模块 | 关键机制 |
|---|---|---|---|
| 连续 | 用户在 IM、GitHub 评论等熟悉界面交互，感觉始终只有一个 agent | 双层架构 + 事件路由 | Router 汇总全局上下文；Worker 隔离执行；Thread 订阅把后续事件直通给 Worker |
| 高效 | 交互响应快，同时并行推进多个复杂任务 | 双层架构 + 异步 ReAct | Router 不执行具体任务；Worker 并行；工具 `start()/stop()` 不阻塞前台 |
| 主动 | 无需逐条指令，持续观察环境并推进值得处理的事项 | 事件驱动 | Trigger + 程序/模型两级过滤 + 订阅直通 + 投机执行 |
| 持久 | 始终在线，接入真实工作环境，异常可自愈 | 存算分离 + Watchdog | 云端无状态 Loop + 数据库状态 + 端侧 daemon；独立 Watchdog 会话 |

一句话概括：**Router 负责“连续”，Worker 负责“高效”，Trigger/Thread 负责“主动”，存算分离/Watchdog 负责“持久”。**

还有一个容易被忽略、但很关键的选择是**模型分工**：Router 只做交互与分派，实践中用较轻量的模型往往就够；Worker 直接决定任务结果与代码质量，通常配最强的模型。这把“路由成本”和“执行质量”拆开了——也是 Super-agent 能用更多 token 换稳定性、却不至于让成本完全失控的原因之一。

### 2.2 领域模型：原型比文章更具体

文章讲的是设计原则，原型 `docs/001-domain.md` 则给出了可落地的领域模型。理解这套模型，比记住“双层架构”四个字更重要：

```text
Source（事件流）
  └─ Trigger（不可变事件）
       ├─ Thread（同一 PR / IM 话题 / 邮件串下的 Trigger 序列）
       │    ├─ Subscription（Ticket 对 Thread 的订阅，多对多）
       │    ├─ Eval（一次批量研判：gate + assessment）
       │    │    └─ Decision（accept / stop / ignore / unavailable）
       │    │         └─ accept ──> Ticket（获得授权的工作单元）
       │    │                        ├─ Mandate（授权：来源、范围、强度、规则版本）
       │    │                        └─ Assignment（Ticket 与一个 Executor 的绑定）
       │    └─ Channel（回写侧：IM 回复、GitHub 评论、PR）
       └─ Correlation（Thread 之间的关联，只加上下文，不路由）
```

几个关键设计点：

- **Trigger 是不可变的审计与幂等单位。** 同一个 Trigger 被接受两次只会创建一个 Ticket。
- **Thread 是 Eval 的串行单位。** 同一 Thread 同时只跑一个 Eval；期间到达的 Trigger 合并到下一批。
- **Eval 分两层：gate（确定性准入）+ assessment（模型研判）。** gate 决定“谁有资格发起工作、强度是 explicit 还是 inferred”；assessment 决定“这件事是否值得做”。
- **Mandate 是“为什么可以做、能做到什么程度”的凭证。** 它是不可变的；只有人能撤销，或 Policy 不再成立时在重新校验中被撤销；Ticket 结束不结束 Mandate。Policy 变更不会立刻撤销活跃 Mandate，而是把变更作为 Input 送给受影响的 Ticket，并在恢复前重新校验。
- **Subscription 是多对多。** 一个 Worker 可以订阅多个 Thread；一个 Thread 可以被多个 Worker 订阅；同一 PR 上的多个 Worker 通过共享事件自行发现冲突，而不需要点对点通信。
- **Executor 在领域之外。** 原型用 DeepSeek Harness 的 Session + 每个 Ticket 一个目录来实现；引擎只通过 Assignment/Report 与它交互。

这套模型的本质是：**把“聊天”换成“工单系统 + 事件总线 + 授权模型”。** 它不是 prompt 工程，而是领域建模。

### 2.3 关键机制

**（1）两级过滤（Fast Path / Slow Path）**

程序层先按来源、群组、发送者/机器人白名单过滤；通过后再交给 LLM，按提示词策略判断是否需要行动。程序层滤掉大部分噪音，模型层只处理“需要语义理解”的候选。原型进一步把准入做成 admission table：`addressed`（明确点名）、`followup`（Thread 上的后续）、`admission`（准入表规则）、`bot`（受信机器人）。主动工作还有三种 accept 模式：`off` / `observe` / `auto`，默认 `observe`——**新装系统先只看不动**。

**（2）订阅与直通（Subscription / Pass-through）**

Router 只负责“新任务的冷启动”和“跨任务协调”；已经归属某个 Worker 的 Thread，后续事件由程序直接投递给订阅者。去掉直通的对照实验里，完成时间基本不变，但 Router 的决定数增加约 30%，读缓存 token 从 2323 万增加到 3177 万（+37%）。**直通不提升速度，但为 Router 省下可观的 token 与推理开销。**

**（3）Inline & Spill + 链式召回**

把上下文窗口当 Cache 管理：近期高概率用到的信息直接内联；超出预算的完整内容留在窗口外，只保留引用/摘要，模型按需读取。再给 Trigger、Thread、Worker Session 等对象唯一 ID，注入时内联相邻对象的 ID，形成一张引用图；模型可以沿着引用逐跳召回。这解决的是“Router 不能把所有任务全量历史放进窗口，又要在用户提起旧任务时找回来”的矛盾。

**（4）投机执行（Speculative Execution）**

在结果是否被采用还不确定时，先根据环境信号在后台尝试。典型例子：收到会议邀约先查日程冲突、准备回复草稿；群里有人报 bug，先在后台复现并找修复方案，确认后再交付，否则保持安静。用额外后台算力换人的等待时间。

**（5）异步 ReAct Loop**

把耗时的命令/子任务从同步 `run()` 改成 `start()` / `stop()`：模型调用 `start()` 后立即收到 “Started”，循环继续；后台完成后结果作为新事件投递回会话；模型也可以 `stop()` 终止过长任务。效果是前台对话不被后台工具阻塞。文章说明该机制已在 DeepSeek Harness 中实现，但尚未默认开启。

**（6）计算、状态与环境的分离**

- 计算与状态分离：Agent Loop 做成无状态，放进云端弹性容器；Session 等状态存数据库。
- 计算与执行环境分离：真实工作环境（未提交的本地修改、私有凭据、内网服务、特定工具链）留在原地，端侧只放一个不保存会话状态的轻量 daemon，负责执行命令、返回结果。
- 支持 BYOM（Bring Your Own Machine）、云端托管机器、按需创建的环境；甚至支持间歇在线的设备重新上线后补做任务。

**（7）Watchdog**

在主系统之外放一个独立的 Watchdog Session，用定时消息驱动。它不只检查进程存活/接口报错，还用模型判断各个 Worker 是否有实质进展、方向是否偏离目标；发现异常就介入修复。因为 Watchdog 本身也是一个有完整工具能力的 Session，维护者可以用自然语言问它故障原因，也可以让它在线改提示词、调触发规则。

### 2.4 实验读数与边界

| 方案 | 完成时间 p50 | 完成时间 p95 | 读缓存 token/次 |
|---|---:|---:|---:|
| Super-agent | 12.4 min | 15.7 min | 23.2 M |
| Super-agent 去掉直通 | 12.6 min | 15.5 min | 31.8 M |
| 单 Session + Subagent（中性提示） | 20.4 min | 29.5 min | 6.1 M |
| 单 Session + Subagent（优先委派提示） | 13.8 min | 29.0 min | 10.8 M |

Router 批处理压测：Trigger 到达速率从约 1 条/分钟升到约 40 条/分钟，平均 batch 从 1.0 升到 2.8，单次请求耗时从 2.5s 升到 3.9s，单个决定分摊的推理时间从 6.4s 降到 1.6s。

**怎么读这组数字：**

- Super-agent 用更多 token 换更短、更稳定的完成时间；这是明确的 trade-off，不是“全面更优”。
- 单 Session + Subagent 的表现高度依赖提示词：中性提示下 5 次运行一次都没委派，全部工作被新消息打断，p95 达到 29.5 分钟；优先委派提示下 4/5 次委派，但仍有长尾。**这说明“让模型临场决定分不分工”不可靠，双层架构的价值在于把分工写进系统，而不是写进提示词。**
- 实验的编码工作是“只消耗时间的工具”，所以数字只说明调度与协作，不说明代码质量；消息间隔与工作时长按 1/4 缩放，模型调用未缩放，绝对分钟数不能当生产估计。

---

## 3. core-ai 架构现状

### 3.1 三个执行面，三种“谁在跑 agent”

```text
┌────────────────────────── core-ai-desktop (Electron) ──────────────────────────┐
│ Renderer：会话 / 产物 / 技能 / 记忆 / 设置（只做 UI，不做 agent loop）           │
│ Main：EngineSupervisor / OCG ChannelRouter / ScheduleWaker / 浏览器 / CU        │
└───────────────┬─────────────────────────────────────────────────────────────────┘
                │ stdio JSON-RPC（newline-delimited）
                ▼
    core-ai-cli app-server（每 workspace 一进程，多会话并存）
    ├── InProcessAgentSession：每会话一个 TurnDriver + 串行命令队列
    ├── AgentEventListener → JSON 事件 → renderer
    ├── ServerPermissionLifecycle：审批 + 规则文件
    ├── .data / .events.jsonl：会话快照 + 追加式记录
    ├── 子代理线程 / 后台任务 / 定时任务 / memory / skills / MCP / A2A
    └── 本地工具：shell / 文件 / 浏览器 / computer use / 媒体
                │
                ▼
    core-ai-server（资源侧 + 平台侧）
    ├── 共享 JVM：会话编排 / 工具编排 / LLM 调用 / SSE / 配额
    ├── MongoDB：chat_sessions / chat_messages / agent_runs / schedules / traces
    ├── Sandbox Runtime Pod：每会话一个，懒加载，网络默认关闭
    └── 渠道 / 通知 / RBAC / 项目 / 工作流 / Replay
```

**关键差异：** Super-agent 把“Router”做成一个常驻的 LLM Session；core-ai 把“路由”拆成了两层——desktop main 的确定性 `ChannelRouter`，以及每个会话自己的 agent loop。**core-ai 没有全局的 LLM 调度者，用户/调用方是事实上的调度者。**

### 3.1.1 CLI 与 desktop 在 Super-agent 视角下的位置

虽然本文把 CLI/desktop 放在一起对比，但它们与 Super-agent 的距离并不相同：

| 维度 | core-ai-cli | core-ai-desktop | core-ai-server |
|---|---|---|---|
| 常驻形态 | 进程在跑才在（REPL/`--prompt`） | 托盘/后台可常驻，引擎按 workspace 懒拉起 | 服务常驻，多租户 |
| 渠道接入 | 无内建渠道桥；靠 skill/agent 自己轮询 | OCG 渠道桥是一等能力（微信/QQ/…），默认 `autoReply=false` | 平台渠道 + 通知 |
| 定时任务 | REPL 的 tick 只处理当前会话；app-server 有 `EngineScheduler` | 引擎 30s tick + `ScheduleWaker` + 托盘 | `session_schedules` + 平台 Job |
| 多会话 | 同一进程内多会话 | 每 workspace 一个引擎，多会话 | 多租户、跨 pod 重建 |
| 与 Super-agent 的距离 | **最远**：单机、单用户、用户驱动 | **最近**：已有常驻、渠道、定时、浏览器/CU；缺 Task/intake | **中间**：有存算分离与调度，但多租户、非个人环境 |

这个表说明：**如果 core-ai 要往 Super-agent 演进，desktop 是最合适的试验田**——它已经具备“常驻 + 多渠道 + 定时 + 本地执行”的骨架，缺的是 Task/Thread 与 intake；CLI 更适合作为“单任务、可脚本化”的入口；server 则适合承担“隔离执行 + 长任务 + 多租户”的后端角色。

### 3.2 会话模型

- **Session 是产品的一等对象。** CLI 有 `/resume`、会话列表、`.data`；desktop 有会话列表、标题、模型、产物、transcript；server 有 `chat_sessions` 和 `chat_messages`。用户看到的“一个会话”对应一个 agent 上下文。
- **会话内串行，会话间并行。** `InProcessAgentSession` 每会话一个 `TurnDriver` + `SessionCommandQueue`，一个 turn 跑完才取下一个；不同会话各有 driver 线程，可以并行。desktop 的 OCG 桥也明确利用这一点：“不同会话可并行；同一路由键串行；全局并发默认 3”。
- **回合内 steering。** 用户在工具链执行期间发的消息，会在**下一次 model call 之前**注入当前 turn，不打断正在进行的 model stream 或 tool；如果模型刚返回纯文本，`hasPendingUserInput()` 会让循环再跑一次，仍是同一个 turn。这比“等 turn 结束再处理”更接近全双工，但仍不抢占。
- **后台任务与子代理线程。** `run_in_background` + `async_task_output` 让长命令/子代理不阻塞前台；`SubagentThreadRegistry` 让子代理的上下文按 `task_id` 持久化、可续问，默认每会话 8 条活跃线程，LRU 转 dormant。
- **持久化。** `.data` 是 LLM 上下文的快照，`.events.jsonl` 是 append-only 的会话记录（transcript）；两者分开：transcript 负责 live 与重载同构，`.data` 继续承担模型上下文。写入使用临时文件 + fsync + `ATOMIC_MOVE`，会话级锁 + engine 单写者。

### 3.3 事件与主动性

core-ai 目前的“事件源”有四类：

| 事件源 | 机制 | 主动性 |
|---|---|---|
| 用户消息 | CLI/desktop 输入、server `sendMessage` | 被动 |
| 定时任务 | `scheduled_task` + `~/.core-ai/schedules.json`；引擎 30s tick；desktop `ScheduleWaker` 提前拉起引擎；server `session_schedules` | 定时，非事件 |
| IM 渠道 | OCG daemon 邮箱 + desktop main 消费；`autoReply` 默认关闭；群聊 `mention-only`；超过 180 分钟的积压只通知不跑 | 半主动（默认需人工点“处理”） |
| 平台触发 | server 的 schedule / webhook / channel / run API | 被动/定时 |

**缺的是“这条环境事件是否值得行动”的语义判断。** OCG 桥的过滤是确定性的（授权、autoReply、群聊 @、积压年龄、去重），没有 LLM 研判层；也没有“候选事件”与“决策记录”的概念。所有进入会话的消息都会跑一轮，所有没进入的消息都只通知。**这相当于只有 Fast Path，没有 Slow Path。**

### 3.4 渠道与跨端连续性

core-ai 的 OCG 集成已经是一个相当完整的“渠道桥”：

```text
OCG daemon（唯一持有渠道凭证 / 连接 / 邮箱 / 扫码）
  └─ loopback HTTP + token
       └─ desktop main（ChannelRouter / SessionRouter / TurnBridge）
            └─ engine JSON-RPC（session/send + session/event）
```

- **授权与路由分离**：OCG 的 `dmPolicy` / `allowFrom` / pairing 决定“能不能进来”；desktop 的 bindings 决定“谁来答”（workspace / agent / model）。bindings 不承担授权。
- **会话身份由 OCG 计算**：`sessionKey`（`per-channel-peer` 等）原样使用，desktop 不重算、不解析。
- **同一路由键串行，不同会话并行，全局并发默认 3**；回合与回复通过 `turnId` + Journal 绑定，崩溃后按 Journal 恢复，避免重复回复。
- **通知回复上下文（server 侧）**：会话完成通知会落 `session_notices`；用户直接在 QQ/微信回一句“发布”时，渠道会话会看到“未回应通知”的指针，并可用 `read_session` 读取原会话。**这是“指针”，不是“路由回原会话”**——平台明确不做回复归属判断，也不把消息追加进原会话。

这已经解决了 Super-agent 所说的“连续”的一部分：**同一渠道的后续消息会回到同一个会话；跨渠道可以通过 bindings 指向同一个 workspace/agent。** 但它没有解决“同一个 chat 里多个话题如何分派到不同 Worker”，也没有“Thread 多对多订阅”。

### 3.5 执行环境与治理

- **本地执行**：CLI/desktop 的工具在用户机器上跑，审批沿用 5 档决策 + 规则文件；desktop 不做本地 VM 沙箱，需要强隔离时走 server K8s 沙箱。
- **服务端沙箱**：每会话一个 Sandbox Runtime Pod，懒加载；温池 claim / direct CR 两条 provisioning 路径；网络默认关闭；`/tmp` 在 prod 温池是内存 100Mi；自愈会重建 Pod，但**不保留工作状态**。
- **资源治理**：L0–L5 分层——入口准入、会话队列上限、轮次墙钟上限（默认 3600s）、per-user 会话上限、run 有界池（500）、沙箱配额、429 + `Retry-After`、观测与 HPA。还有 time / token / cost 预算。
- **多代理**：本地 `task` 子代理线程、server 固定团队子代理、A2A remote agent / helpers、hub agent。**这部分比 Super-agent 的原型更丰富**：core-ai 已经有跨实例/跨平台的 agent 调用，而 Super-agent 把 A2A 列为开放问题。

### 3.6 一个容易被忽略的事实

core-ai 的 desktop 默认 workspace 是 `~/.core-ai/workspaces/YYYY-MM-DD`（按天）。这意味着“昨天的会话”和“今天的会话”天然在不同的 workspace/引擎里。Super-agent 的 Router 恰恰是为了消除这种“用户要记住东西在哪”的负担。**core-ai 目前把这种负担留给了用户，这是产品选择，也是差距。**

---

## 4. 逐维度对比

### 4.1 总表

| 维度 | DeepSeek Super-agent | core-ai-cli/desktop | 判断 |
|---|---|---|---|
| 基本单位 | Trigger → Thread → Ticket；Session 是实现细节 | Session（对话 + 上下文）；Task 只存在于用户心智 | core-ai 缺 Task/Thread 层 |
| 全局协调者 | 常驻 Router Session（LLM） | desktop main 确定性路由 + 用户 | 路线不同，各有代价 |
| 并发模型 | Router 单会话 + Worker 多会话并行 | 会话间并行、会话内串行；子代理/后台任务 | 执行面已具备，调度面不足 |
| 事件驱动 | Source/Trigger + 两级过滤 + 订阅直通 | 用户消息 / 定时 / IM / webhook | 缺语义研判与订阅 |
| 主动性 | 规则 + 投机执行 + observe/auto | 定时任务 + 通知；无主动候选 | 明显差距 |
| 上下文组织 | Inline & Spill + 链式召回 + 引用图 | 全量 transcript + 压缩 + 工具截断 + memory wiki + 会话检索 | 单任务强，多任务弱 |
| 跨信道连续 | Router 作为全局序点/记忆；Thread 订阅 | OCG sessionKey 1:1 映射；通知指针 | 身份连续，任务不连续 |
| 持久化/恢复 | 云端 Loop + DB 状态 + 端侧 daemon + Watchdog | 本地 `.data`/transcript + server Mongo/Redis/沙箱自愈 | 单机强，跨设备弱 |
| 执行环境 | BYOM：云端 Loop + 本地 daemon | 本地机器；server 沙箱；云续跑单向导入 | 缺“云端调度 + 本地执行” |
| 人机交互 | IM/GitHub 信道定制，100 词限制 | GUI 会话、审批、diff、产物、ask_user/choices；IM 桥 | core-ai 更丰富，Super-agent 更“安静” |
| 多代理 | Worker 内可再开 Subagent；Worker 间不直接通信 | 子代理线程、server 子代理、A2A、hub | core-ai 更丰富 |
| 治理/安全 | Policy/Mandate/admission；原型本身较宽松 | 审批、沙箱、RBAC、配额、trace、预算 | core-ai 控制面更强；Super-agent 任务授权更强 |
| 部署形态 | 云端常驻 + 端侧 daemon | 本地优先 + 平台资源 | 定位不同 |

### 4.2 连续 vs 并发：两种不同的取舍

Super-agent 的核心 trade-off 是：

- 所有事件进一个 Session → 上下文最连续，但单 ReAct Loop 串行，吞吐低，多任务细节互相污染；
- 每个事件开新 Session → 吞吐最高，但缺全局上下文，多个 Session 各自回复造成混乱。

它的解法是**把“维护全局连续性”和“高并发执行”拆到两层**：Router 保连续，Worker 保吞吐。

core-ai 的解法不同：**连续性放在 Session 层，吞吐放在多 Session + 子代理层。** 一个微信联系人始终映射到同一个会话（连续），不同联系人/不同 workspace 的会话并行（吞吐），子代理线程承担“一个方向”的深上下文。用户自己决定什么时候开新会话、什么时候继续旧会话。

这带来两个相反的结果：

| | Super-agent | core-ai |
|---|---|---|
| 强项 | 同一 chat 里多个话题可以分派到不同 Worker，互不污染；Router 记得全局 | 一个长任务的上下文完整、可检查、可恢复；会话边界清晰 |
| 弱项 | Router 是单点，token 成本高；Router 上下文过长时需要切分 | 同一 chat 里多个话题混在一个 Session；用户要手动管理会话；跨会话记忆弱 |

**结论：** core-ai 不是“缺并发”，而是“缺任务隔离 + 全局索引”。前者可以用 Task/Thread 层补，后者可以用会话索引 + `read_session` 补；不一定需要把 Router 做成一个常驻 LLM 会话。

### 4.3 主动性：事件驱动 vs 定时驱动

Super-agent 的主动性来自三个机制：

1. **Trigger**：环境事件（群聊、邮件、CI、PR 评论）是主要输入，而不是用户逐条输入；
2. **两级过滤**：程序层挡噪音，模型层判断“是否值得行动”；
3. **准入策略**：`addressed` / `followup` / `admission` / `bot`，加上 `observe` 模式先观察后放开。

core-ai 的主动性主要来自 `scheduled_task`：到点触发、在原会话里继续执行。IM 桥虽然有入站事件，但默认 `autoReply` 关闭、群聊 `mention-only`、积压超过 180 分钟只通知——**它更像“消息收件箱”，不是“主动同事”**。

这不是简单的功能缺失，而是安全模型的选择：core-ai 的默认姿态是“用户明确要求才执行”，因为它的工具能写文件、跑命令、发消息、操作浏览器。Super-agent 的默认姿态是“在写好的规则内可以主动行动”，因为它的场景被限制在一个 GitHub repo + 一个 IM 群。

**如果要补主动性，必须同时补三件事：** 候选事件记录（observe）、任务级授权（Mandate/Policy）、以及“不值得行动就保持安静”的输出策略。否则主动能力会变成噪音和风险。

### 4.4 上下文：窗口管理 vs 会话隔离

Super-agent 把上下文当 Cache：

- **Inline**：近期高概率用到的信息直接塞进窗口，省掉工具往返；
- **Spill**：超出预算的内容留在窗口外，只留引用/摘要；
- **Chain of Recall**：对象之间用 ID 连成引用图，模型逐跳召回。

core-ai 的上下文策略是另一套：

- **全量 transcript + 压缩**：会话内消息尽量保留，超限时压缩/摘要；
- **工具结果截断**：单结果 30KB 上限，超出落盘；
- **memory wiki**：跨会话的知识（项目事实、用户偏好、反馈）经提炼后写入，按索引加载；
- **session recall**：server 有 `search_sessions`（关键词，无 embedding），desktop 目前没有等价的跨会话检索工具；
- **skills / prompts**：能力与指令按需注入，不占常驻窗口。

两者的差别在于：**Super-agent 的上下文是“为调度服务的索引”，core-ai 的上下文是“为执行服务的记录”。** 前者强在“知道有哪些任务、它们之间有什么关系”；后者强在“一个任务内部发生了什么、为什么”。core-ai 的 memory wiki 补了“知识”，但没有补“任务索引”。

### 4.5 持久与恢复：单机文件 vs 存算分离

Super-agent 的持久化假设是“云端常驻”：计算无状态、状态进 DB、执行环境在端侧 daemon。它要解决的是“笔记本合盖/断网后 agent 还在跑”。

core-ai 的持久化假设是“本地优先”：

- CLI/desktop：`.data` 快照 + `.events.jsonl` + 原子写 + 会话锁；崩溃后能恢复，但**引擎不在时 agent 不会跑**（定时任务靠 desktop 托盘/唤醒兜底）；
- server：Mongo 会话状态 + Redis 会话认领 + 沙箱 Pod 自愈；**跨 pod 能重建**，但沙箱重建会丢 `/tmp` 工作状态；
- 云续跑：本地会话可以导入 server 继续跑，但这是**单向的一次性迁移**，不是“云端 Loop 持续操作本地环境”。

所以，core-ai 在“单机会话持久性”上有一套明确设计（原子写、锁、transcript、崩溃恢复）；Super-agent 原型的持久化重心在“任务/效果队列”（SQLite 单写者、Outbox、Effects），两者侧重不同。真正拉开差距的是“跨设备常驻”：core-ai 弱于 Super-agent 的愿景。**这不是同一个问题的不同答案，而是两个不同的问题。**

### 4.6 安全与治理：审批 vs 准入

| 面 | Super-agent | core-ai |
|---|---|---|
| 任务授权 | Mandate：来源、范围、强度、规则版本；Policy 变更作为 Input 送达，恢复前重新校验 | 工具审批 + 规则文件 + RBAC；没有“任务级授权”对象 |
| 事件准入 | 两级过滤 + admission table + 允许列表 + 机器人列表 | OCG 授权 + bindings + autoReply/mention/backlog 过滤 |
| 执行隔离 | 原型在操作员机器上跑，无沙箱；文章把安全/隐私列为开放问题 | 本地审批；server 每会话沙箱、网络默认关闭、配额 |
| 凭据 | 文章明确说“凭据可能进入模型上下文”，需要“agent 不接触凭据也能使用凭据” | 本地 keychain + `auth.json`；沙箱注入 GitHub token；仍有改进空间 |
| 审计 | Decision/Ticket/Assignment 全记录 | transcript + trace + action log + 审批记录 |

**判断：** core-ai 的“执行侧安全”更强，Super-agent 的“任务侧授权”更强。如果要引入主动任务，core-ai 需要补的不是沙箱，而是 **Mandate/Policy**：这条主动工作是谁授权的、范围多大、依据哪条规则、规则变了怎么办。

### 4.7 多代理：Super-agent 的“Worker 内子代理” vs core-ai 的“多层代理”

Super-agent 的 Worker 内部可以再开 Subagent 或 Agent Team，对 Router 透明。core-ai 在这条路上走得更远：

- **本地子代理线程**：`task` 工具 + `task_id` 续问 + 持久化 + LRU；子代理有自己的上下文，主 agent 只拿结果；
- **server 子代理**：固定团队/工厂模式；
- **A2A / helpers**：把远程 agent 当工具调用，支持持久 Thread（设计中）；
- **hub agent**：平台上的 agent 作为资源被发现和调用。

**core-ai 的差距不在“能不能开子代理”，而在“子代理/会话之间如何共享事件”。** Super-agent 用 Thread 订阅让多个 Worker 看到同一个 PR 的后续事件，从而自行发现冲突；core-ai 的会话之间是隔离的，跨会话协作要靠 A2A/hub 或人转发。这是一个值得补的“事件层”。

---
## 5. 差异的根因

把上面的差异归因，会发现它们不是零散的功能差距，而是四个假设不同：

| 假设 | DeepSeek Super-agent | core-ai |
|---|---|---|
| 产品定位 | 团队里的“虚拟同事”：盯 GitHub/IM，主动接活，统一对外说话 | 通用 agent 平台 + 本地客户端：人用工具完成自己的事，平台提供能力、隔离与治理 |
| 部署假设 | 云端常驻 + 端侧 daemon（BYOM） | 本地优先（CLI/desktop），server 作为资源/沙箱/多租户面 |
| 交互假设 | Session 是系统的实现细节；人只在 IM/GitHub 里看结果 | Session 是产品的一等对象；transcript、diff、审批、产物、replay 都挂在上面 |
| 组织假设 | 一个实例服务一个团队/一个 repo；上下文默认共享 | 多租户、RBAC、项目/工作流；上下文默认隔离 |

由此导出两种优化目标：

- **Super-agent 优化“人的注意力”**：能自动接的活自动接，能少说的少说，能后台做的后台做；代价是 token、Router 复杂度、单点风险。
- **core-ai 优化“能力与可控性”**：工具多、模型多、渠道多、执行面多；代价是用户要自己管理会话、自己决定何时主动。

**这不是谁对谁错，而是两个产品在不同约束下的合理解。** 但如果 core-ai 想在“个人助理/团队助手”场景里更进一步，Super-agent 指出的“注意力瓶颈”是真实存在的：一个人同时跟进 3–5 个活跃会话，再多就会漏、会乱、会忘。

---

## 6. 差距清单（按影响排序）

| # | 差距 | 现状证据 | 影响 | 优先级 |
|---|---|---|---|---|
| 1 | **缺 Task/Thread 领域对象** | core-ai 有 session/run，但没有“一次授权工作”的 Ticket，也没有“同一 PR/IM 话题下的事件序列”的 Thread；OCG 是 peer→session 1:1 | 无法表达“多任务并发 + 后续事件直通 + 任务级授权”；用户只能靠开多个会话 | P0 |
| 2 | **缺 intake 研判层** | OCG 过滤是确定性的（授权/autoReply/mention/backlog/去重）；没有候选评估、决策记录、observe/auto | 只能“全跑”或“全不跑”，无法在噪音中识别值得做的事 | P0 |
| 3 | **缺跨会话任务索引** | server 有 `search_sessions`（关键词）；desktop 没有等价工具；memory wiki 是知识，不是任务 | Router/主 agent 无法“顺藤摸瓜”找回旧任务；用户要自己记 | P0/P1 |
| 4 | **主动性只有定时，没有事件策略** | `scheduled_task` 是主要主动机制；IM 默认 autoReply=false | 无法做“群里报 bug 先复现”“收到会议邀约先备稿”这类投机执行 | P1 |
| 5 | **缺语义 Watchdog** | 有 turn timeout、健康检查、runtime stats；没有“任务是否在实质推进/是否偏航”的判断 | 长任务卡死/空转只能靠人发现；运维要盯日志 | P1 |
| 6 | **缺任务级 Mandate/Policy** | 审批是工具级；RBAC 是资源级；没有“这条主动工作依据哪条规则、范围多大、规则变了怎么办” | 主动任务一旦放开，授权边界不清；审计难 | P1 |
| 7 | **跨设备/常驻执行弱** | 本地引擎随 desktop 生命周期；云续跑是单向导入；server 沙箱不是用户真实环境 | 笔记本合盖就停；长任务要迁到 server 重搭环境 | P2 |
| 8 | **渠道出站/多模态不完整** | OCG 桥 P3 才做媒体出站；server 渠道以文本为主 | IM 场景的表达力受限 | P2 |
| 9 | **缺“注意力策略”** | 通知是可选的，但现有实现以单次通知为主，没有统一的通知预算/静默时段/聚合策略 | 主动能力一开，容易从“帮手”变“噪音源” | P2 |

**排序逻辑：** 1–3 是“没有它们就做不成 Super-agent”的结构性缺口；4–6 是“做成了但不安全/不好用”的治理缺口；7–9 是“规模化之后才痛”的体验缺口。

---

## 7. 建议

### 7.1 先明确不做什么

**（1）不要用单个全局 LLM Router 取代 desktop main 的确定性路由。**

Super-agent 的 Router 之所以成立，是因为它的场景是“一个团队 + 一个 repo + 一个 IM 群”，事件量和权限边界都可控。core-ai desktop 要面对多个 workspace、多个渠道、多个租户、离线/在线切换；把路由收进一个 LLM 会话，会带来：

- 单点故障：Router 会话挂了，所有渠道都停；
- 成本：每条消息都要过一次模型，哪怕只是“收到，谢谢”；
- 延迟：路由器排队会拖慢所有入口；
- 安全：路由器能看到所有渠道的内容，爆炸半径大。

更合适的形态是 **“确定性路由 + 可选 LLM 研判”**：bindings 继续做 Fast Path；新增一个独立的 intake agent 做 Slow Path，只处理“规则拿不准”的候选。intake agent 不取代 main，而是 main 的一个下游服务。

**（2）不要把 session 完全隐藏。**

core-ai 的差异化能力——transcript、diff、审批、replay、产物、权限——都以 session 为载体。正确的目标是 **“默认以 Task 呈现，随时可下钻到 Session”**：用户看到的是“这件事做到哪了”，需要排查时能打开底层会话看每一步。Super-agent 自己也在开放问题 8.2 里承认：“脱离 Session 之后如何与 Agent 协作”仍未解决。

**（3）不要在无 Mandate/Policy 的情况下自动执行主动任务。**

Super-agent 的原型在操作员机器上以操作员身份跑命令，靠允许列表和准入表约束；core-ai 的工具能力更强（浏览器、computer use、文件、消息），如果直接放开主动执行，风险不对称。**先 observe，再 auto；先只读，再写；先单渠道，再多渠道。**

### 7.2 建议的演进路线

#### P0：Task 视图 + 会话索引 + observe-first intake + Watchdog（低风险，复用现有设施）

**（1）Task 视图（不新增执行引擎）**

- **落点**：server 的 `chat_sessions` / `agent_runs` / `artifacts` 之上；desktop 的会话列表之上。
- **做法**：新增一个轻量 `Task` 聚合：`task_id`、`title`、`state`（queued/running/waiting/review/done/failed）、`owner`、`source`（哪个渠道/哪条消息）、`session_ids[]`、`artifact_ids[]`、`last_activity_at`。底层仍然是 session/run，不改变执行语义。
- **复用**：session 标题、transcript 统计、产物索引、通知。
- **验收**：用户可以在一个列表里看到“所有在做的事”，点进去下钻到 session；关闭 session 不影响 task 状态。
- **为什么先做**：它不改执行、不改权限、不改模型，只是把已有信息聚合起来；但它为后续的 Thread/Subscription 提供了宿主对象。

**（2）会话索引 + `read_session`**

- **落点**：desktop 引擎（本地 `~/.core-ai/sessions`）+ server `search_sessions`。
- **做法**：建一个轻量索引（session id、title、首条用户消息、最后活动时间、产物名、可选摘要），提供 `search_sessions` / `read_session` 工具；intake 和主 agent 都可以用。
- **复用**：server 已有 `SessionSearchService`；desktop 的 `titles.json`、transcript、artifact 索引。
- **验收**：在任意会话里问“上次那个 SEO 报告在哪”，agent 能定位到原会话并读出尾部内容；不需要用户复制粘贴。

**（3）observe-first intake**

- **落点**：desktop main 的 `ChannelRouter` 之后、`session/send` 之前；server 的 `ChannelDispatcher` 同理。
- **做法**：新增 `intake` 配置：`off` / `observe` / `auto`。`observe` 模式下，候选消息不跑 agent，只记录“如果按当前规则，系统会接/不会接，理由是什么”；`auto` 模式才真正创建 Task。研判可以用一个轻量 LLM（或规则 + 小模型），输入是：消息、来源、发送者、最近 Task 列表、规则；输出是 `accept / attach / ignore / ask`。
- **复用**：OCG 授权、bindings、`session/create`、`session/send`、通知。
- **验收**：observe 运行一周，人工对比“系统会接的”与“人实际处理的”，误报率/漏报率可量化；再决定是否开 auto。
- **注意**：intake 的决策要落库（candidate、decision、reason、policy_version），否则无法审计，也无法做 Super-agent 的“Eval/Decision”复盘。

**（4）Watchdog（只读巡检）**

- **落点**：`scheduled_task` + 一个专门的 watchdog 会话/agent。
- **做法**：每 N 分钟读取 Task 列表、最近事件、错误率、最后活动时间；用 prompt + 工具判断“哪些任务卡住/空转/偏航”；先只发通知/写事件，不自动修。后续再放开“允许它重启任务/改提示词”。
- **复用**：scheduled task、transcript、runtime stats、通知。
- **验收**：能在一小时内发现“turn 还在跑但没有任何工具调用/产出”的卡死任务；误报可接受。
- **为什么用 Session 实现**：Super-agent 的 Watchdog 本身就是一个有完整工具的 Session；core-ai 不需要新运行时，直接用现有 agent + 定时任务即可。区别是 core-ai 应先限制它的工具集（只读 + 通知），避免“看门狗变成第二个风险源”。

#### P1：Thread/Subscription + Mandate/Policy + 注意力策略

**（5）Thread/Subscription**

- **落点**：server 的 `chat_messages` / `channel` 层；desktop 的 OCG `sessionKey`。
- **做法**：把“同一 IM 话题 / 同一 PR / 同一邮件串”抽象为 Thread；Task 可以订阅多个 Thread；后续事件按订阅直通 Task 的 executor session，不再经过 intake。Task 可以“交回”或“取消订阅”，对应 Super-agent 的 handback/unsubscribe。
- **复用**：OCG 的 `sessionKey` 已经是一个天然的 thread key；GitHub 侧可以用 PR/issue number；server 的 channel 消息已经有 conversation id。
- **验收**：同一 PR 的 CI 失败/评论能直通到正在处理该 PR 的 Task；多个 Task 订阅同一 PR 时都能收到事件，且不会互相阻塞。

**（6）Mandate/Policy**

- **落点**：server 的 agent/run 权限层；desktop 的 approval policy。
- **做法**：为每个主动 Task 记录 `mandate`：来源（哪个渠道/哪个人）、范围（哪个 workspace/repo/工具集）、强度（explicit/inferred）、依据的规则版本。Policy 变化时，重新校验未完成的 Task；不满足就暂停/交回人。
- **复用**：现有 RBAC、工具审批、OCG 授权、`tool-permissions.json`。
- **验收**：任何一个自动创建的 Task 都能回答“谁授权、能做什么、依据哪条规则”；规则收紧后，超范围的 Task 会停。

**（7）注意力策略**

- **落点**：通知层（desktop 通知 / server channel notify）。
- **做法**：每个渠道/任务类型配置“通知预算”：只在对决策/结果/失败时通知；IM 回复限制长度（Super-agent 的 100 词规则值得借鉴）；支持静默时段、聚合摘要、升级规则（多久没响应才提醒）。
- **验收**：任务数增加时，通知数不线性增加；用户不会因为“agent 太吵”而关掉它。

#### P2：跨设备执行 + 投机执行 + Router 批处理

**（8）BYOM / remote worker**

- **落点**：A2A remote agent / helpers + 端侧 daemon。
- **做法**：把“在用户机器上执行”的能力做成一个 remote executor：云端/另一台机器上的 agent 通过 A2A 调用它，执行命令、读写文件、返回结果；会话状态仍在云端。core-ai 已有 A2A 和 helpers 的基础，可以复用。
- **验收**：笔记本合盖后，云端任务可以在另一台设备或 server 沙箱继续；重新上线后能补做需要本地环境的步骤。
- **风险**：凭据、prompt injection、跨设备权限——Super-agent 文章把这三条列为开放问题，core-ai 也必须先解决。

**（9）投机执行**

- **前提**：intake 已经能稳定识别“值得提前做”的信号，且成本可接受。
- **做法**：对高置信候选（会议邀约、bug 报告、PR 评论）在后台预跑；结果有价值才交付，没价值丢弃。
- **风险**：token 成本、隐私、错误预判；建议先在低风险场景（只读、草稿）试点。

**（10）Router 批处理**

- 如果 intake 用 LLM，批处理可以显著降低单位决策成本（Super-agent 的 6.4s → 1.6s 是真实收益）。core-ai 可以在 intake 层做“积压合并”，而不是在每个 session 里做。

### 7.3 目标架构草图

```text
Sources
  ├─ OCG（微信/QQ/Telegram/...）
  ├─ GitHub（PR/Issue/CI）
  ├─ schedule / webhook / API
  └─ desktop / CLI 用户输入
        │
        ▼
┌─────────────────────────────────────────────────────────────┐
│ Intake                                                      │
│  Fast Path：授权 / 去重 / 频率 / bindings（确定性）           │
│  Slow Path：assessment agent（observe → auto）               │
│  Candidate store：trigger / decision / reason / policy_ver   │
└──────────────────────────┬──────────────────────────────────┘
                           │ accept / attach / ignore / ask
                           ▼
┌─────────────────────────────────────────────────────────────┐
│ Task / Thread Store                                         │
│  Task：一次授权工作（mandate / state / session_ids / artifacts）│
│  Thread：IM 话题 / PR / issue / 邮件串                        │
│  Subscription：Task ↔ Thread 多对多；后续事件直通              │
└──────────────────────────┬──────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────────┐
│ Executor                                                    │
│  ├─ 本地 engine session（个人文件、浏览器、computer use）      │
│  ├─ server run / sandbox（隔离、长任务、多租户）               │
│  └─ remote worker（A2A / BYOM daemon）                        │
└──────────────────────────┬──────────────────────────────────┘
                           │
                           ▼
┌─────────────────────────────────────────────────────────────┐
│ Channels：OCG / server channel / GitHub / desktop UI         │
│ Watchdog：定时巡检 Task 进度、错误、偏航（先只读）              │
│ Index：session / artifact / task 的全局索引（链式召回）        │
└─────────────────────────────────────────────────────────────┘
```

这个草图的两个关键点：

- **Intake 是一个独立的、可 observe 的层**，不是藏在 ChannelRouter 里的 if/else；它的决策要落库。
- **Task/Thread 是领域对象，Session 是执行对象**；Task 可以对应一个或多个 Session，Session 可以跨设备/跨执行面迁移。

### 7.4 度量：怎么判断这件事值不值得做

| 指标 | 定义 | 目标 |
|---|---|---|
| 人类介入次数/任务 | 用户需要回复/审批/纠正的次数 | 下降 |
| 通知数/任务 | 发出的通知条数 | 不随任务数线性增长 |
| p50/p95 完成时间 | 从请求到结果 | 下降且稳定 |
| token/任务 | 输入+输出+cache | 可接受范围内；用更多 token 换稳定性是合理的 |
| 任务恢复率 | 崩溃/重启后能继续的任务比例 | > 95% |
| observe 误报率 | observe 认为“会接”但人实际不接的比例 | 先度量，再定阈值 |
| 审批拒绝/超时率 | 无人值守场景 | 可解释、可回溯 |
| 跨会话找回成功率 | 用户提起旧任务时能定位的比例 | > 90% |

---

## 8. 结语

DeepSeek 的 Super-agent 文章，最值得 core-ai 借鉴的不是“Router + Worker”这个形状，而是三个判断：

1. **人的注意力是瓶颈，不是模型能力。** 当单任务越来越不需要人盯，系统应该接管“会话管理与上下文同步”，让人上移到目标设定与结果验收。
2. **路由应该由系统承担，而不是让模型临场决定。** 单 Session + Subagent 的实验说明：提示词让模型“自己决定分不分工”不可靠；把分工写进系统，才能稳定。
3. **主动性必须与授权、安静、可恢复一起设计。** 没有这三样，主动 agent 只会变成噪音和风险。

core-ai 已经拥有的，是 Super-agent 原型里最“重”的部分：执行隔离、审批、沙箱、配额、多模型、多代理、桌面集成、可审计的 transcript。它缺的，是把这些能力组织成“持续在线的同事”的那一层——**Task/Thread、intake、全局索引、Watchdog**。

这一层不需要推翻现有架构，也不需要把 Router 做成一个全局 LLM 会话。它可以从一个 Task 列表、一个会话索引、一个 observe 模式的 intake 开始；先让系统“看见”该做什么，再让它“被允许”去做，最后才让它“主动”去做。对 core-ai 来说，这比直接照搬 Super-agent 更稳，也更符合它已有的安全模型。

---

## 附录 A：概念映射

| Super-agent 概念 | core-ai 最近似物 | 差距 |
|---|---|---|
| Source | OCG 渠道 / schedule / webhook / GitHub（未统一） | 没有统一的 Source 抽象与读位置 |
| Trigger | 入站消息 / 定时触发 / run trigger | 没有不可变 Trigger 记录与幂等 |
| Thread | OCG `sessionKey` / PR / issue | 不是一等对象；1:1 映射，无多对多 |
| Eval | 确定性过滤（授权/autoReply/mention） | 没有 LLM assessment 与决策记录 |
| Decision | 自动回复/忽略 | 没有 accept/stop/ignore/unavailable 语义 |
| Ticket | chat session / agent run | 没有“授权工作单元”与生命周期 |
| Mandate | 工具审批 + RBAC | 没有任务级授权与规则版本 |
| Assignment | session turn / run | 没有显式派工生命周期 |
| Subscription | 会话↔渠道映射 | 1:1，无扇出 |
| Channel | OCG reply / server channel | 部分具备；媒体出站不完整 |
| Policy | 工具权限 / RBAC | 没有版本化的准入策略 |
| Outbox | desktop Journal / server channel dispatcher | 部分具备；无统一 receipt 语义 |
| Watchdog | health check / turn timeout / runtime stats | 没有语义级进度判断 |
| Inline & Spill | 工具结果截断 + 分页读取 + memory wiki | 没有引用图与链式召回 |
| Compute/State/Env 分离 | 本地引擎 / server Mongo+沙箱 / 云续跑 | 缺“云端 Loop + 本地 daemon” |

## 附录 B：主要来源

- DeepSeek Harness 团队，《Super-agent 设计探索：迈向更自主的 Agent 系统》，2026-10-31；全文镜像：https://blog.eimoon.com/p/deepseek-super-agent-design/
- `deepseek-ai/dsh-superagent-prototype`，MIT，2026-10-31：https://github.com/deepseek-ai/dsh-superagent-prototype
  - `docs/000-philosophy.md`、`docs/001-domain.md`、`docs/003-execution.md`、`docs/007-architecture.md`
- core-ai 设计文档（本仓库）：
  - `docs/cn/design-core-ai-desktop.md`（D1–D16，架构、引擎、权限、渠道）
  - `docs/cn/design-desktop-ocg-channels.md`（OCG 渠道桥、bindings、sessionKey、过滤与并发）
  - `docs/cn/design-subagent-thread.md`（子代理线程、持久化、LRU）
  - `docs/cn/design-agent-mid-turn-steering.md`（回合内 steering）
  - `docs/cn/design-session-persistence.md`（原子写、锁、恢复）
  - `docs/cn/design-session-transcript.md`（append-only transcript）
  - `docs/cn/design-desktop-scheduled-tasks.md`（定时任务、ScheduleWaker、托盘）
  - `docs/cn/design-session-completion-notify.md`、`docs/cn/design-notification-reply-context.md`（通知与回复上下文）
  - `docs/cn/design-agent-runtime-governance.md`（L0–L5 资源治理）
  - `docs/cn/design-sandbox-architecture.md`（沙箱、懒加载、自愈）
  - `docs/cn/design-agent-time-budget.md`（time/token/cost 预算）
  - `docs/cn/design-a2a-remote-agent-tool.md`、`docs/cn/design-agent-helpers.md`（A2A / helpers）
- 实验数据均引自 DeepSeek 文章第 7 节；本文按“合成负载、编码用耗时工具替代、5 次运行、间隔按 1/4 缩放”的边界引用，不视为生产性能结论。


