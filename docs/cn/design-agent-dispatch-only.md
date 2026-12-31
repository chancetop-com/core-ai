# Agent 仅派发/调度角色（Dispatch-Only Agent）— 技术设计文档

| 项目 | 内容 |
|---|---|
| 状态 | v0.4 — 设计已按用户拍板（Q1–Q7 全部确认）实施 P0（2026-12-31）；实现落地与验证见 `docs/DESIGN_EVOLUTION.md` EVO-005 与 §12 |
| 日期 | 2026-12-31 |
| 目标文件 | `docs/cn/design-agent-dispatch-only.md` |
| 需求提出者 / 拍板人 | 用户（Q1–Q6 已拍板；Q7 业界调研已给出、推荐待确认） |
| 适用范围 | `core-ai`（能力边界原语）、`core-ai-cli`（engine/appserver 顶层会话角色）、`core-ai-desktop`（IM 渠道绑定与设置）；`core-ai-server` 已有「显式 tools + 异步 dispatch_*」的配置能力（见 §4 F14 与 §9 Q1 说明），本文只做对齐说明 |

---

## 1. 需求原文与对齐

### 1.1 用户原始陈述（原文保留）

> 「一个新课题 你按新课题研发工作流做：我希望在主agent只作为指派agent，比如我们历史会话里面那个微信会话，我不希望它做任何长任务，我只希望它做任务的派发和调度，但是只是在系统提示词，其实很难限制住，你看历史也直到，它还是经常超时，因为它会去做一些长任务，我需要你帮我从第一性原理出发调研整理并设计一个机制能让某个agent（可配）只做任务派发和调度」

### 1.2 问题本质与需求编号

现象不是「提示词写得不好」，而是**角色边界被放在了一个没有强制力的层**：系统提示词只能影响模型行为，不能改变模型的行动空间，也不能阻止长任务启动。历史微信会话反复超时，是因为微信会话（desktop channel bridge 创建的普通会话）拿到的是带 shell / 文件 / 浏览器 / 媒体 / MCP / `task` 等全部工具的默认 agent；一句「你只负责派发」的提示词在模型想「顺手把事做了」时没有任何硬约束。

因此本课题的目标不是再加一段提示词，而是给 `core-ai` 一个**可配置、由运行时强制执行的 agent 角色能力边界**。需求编号如下：

| 编号 | 需求 | 说明 |
|---|---|---|
| **R1** | **能力硬边界** | 被配置为派发角色的 agent，其执行类工具（shell、文件读写、浏览器、媒体生成、MCP、技能、同步子代理等）对模型不可见、不可调用；不是提示词劝导。 |
| **R2** | **可配置、按 agent/会话生效** | 用户可以把指定 agent / 会话设为派发角色；**所有 channel（IM 渠道）进来发起的会话默认都是与 `dispatcher` 对话**；其他会话、其他用户行为保持不变（零回归）。 |
| **R3** | **派发与调度能力保留** | 保留「发现/转交其他会话」「新建 worker 会话并派发」「观察/等待/通知」「会话级定时任务」等派发与调度原语，且这些动作必须**非阻塞、立即返回**。 |
| **R4** | **单轮时长有界** | 派发角色一轮必然在通道超时（`ChannelBridge` 10 分钟）以内结束；由工具白名单 + **墙钟 5 分钟上限**（`SessionTurnWatchdog` 覆盖）保证，**不设轮次上限**（2026-12-31 用户拍板）。 |
| **R5** | **不可自我提权、可审计、兼容** | 角色与能力只能来自用户可控配置（不能由模型、会话内容或工作区文件扩大）；旧会话升级后默认行为不变；会话列表/trace 可见当前角色与生效工具集。 |
| **R6** | **机制可复用** | 不写死「微信」或「dispatcher」：同一机制可表达其他受限角色（只读研究、只审批等）。 |

### 1.3 成功判据（可验证）

1. 把某会话设为内置 `dispatcher` 角色后，该会话每轮物化的工具定义列表**只含**派发/调度白名单工具；模型若硬报 `shell` / `write_file` 等，运行时返回 `tool not found`（`ToolOrchestration.java:190` 的既有行为）而不是执行。
2. 经 channel（微信等所有渠道）新建的会话默认角色为 `dispatcher`；收到「帮我跑测试并总结」类消息，dispatcher 用 `start_session` 新建 worker 会话并把任务转过去，一轮在 5 分钟墙钟内结束并回报「已派发到会话 xxx」，不再出现 10 分钟 `turn timed out`；worker 完成时其结果**全文直接发回原 IM 会话**（Q7 推荐，待确认）。
3. 引擎重启 / 会话恢复 / 切换模型后，会话的 `dispatcher` 角色不丢失；未配置角色的旧会话（包括非 channel 的桌面会话）行为 100% 不变。
4. 修改工作区里的 `.core-ai/agents/*.md` 不能把派发角色的工具集扩大（只能忽略或收窄）。

### 1.4 明确非目标（Non-Goals）

| 非目标 | 理由 |
|---|---|
| 只靠系统提示词 / 工具描述约束派发角色 | 已证明无效（§2、§3）；提示词只作为行为引导，不承担边界。 |
| 把派发逻辑写死到某个渠道或业务词（如微信、QQ） | 违反领域抽象；渠道绑定只是选择角色的一种配置入口。 |
| 引入新的 `dispatcher` 独立进程或新数据库表 | 优先后端复用现有 `AgentProfile`、`ToolRegistry`、会话 sidecar、channel binding；不重复建设。 |
| P0 让派发角色直接同步调用子代理（`task` 默认同步，超时 30 分钟） | `TaskTool.java:107` 超时 30 分钟且默认同步，会把派发角色重新变成长任务会话；且子代理继承父工具注册表（`TaskTool.java:333`），受限父注册表会误伤 worker 能力。 |
| 改变已有派发/会话协议（`send_session_message`、`scheduled_task`、server `dispatch_*` 语义） | 这些原语已经非阻塞、语义清晰；本课题只决定「谁能看见/调用它们」。 |

---

## 2. 第一性原理拆解

### 2.1 一个 Agent 的能力由什么决定

把 agent 拆成四个可独立约束的层：

```text
行为意图   = 系统提示词 / 角色提示词          （软约束：模型可以选择不遵守）
行动空间   = 本轮物化后模型可见的工具集合     （硬约束：模型看不到、调不到）
执行准入   = 运行时对每次工具调用/模型调用的许可与超时（硬约束：看得见也可能被拒绝/截断）
时间/成本  = 轮数上限、RunBudget 时间/Token/成本预算（硬约束：限制一轮能持续多久）
```

**第一性原理结论**：要保证「只做派发和调度」，主杠杆必须是**行动空间**（工具白名单），而不是行为意图。原因：

1. **提示词不是执行边界**：模型可能在一次「顺手帮忙」中自行把任务做了；外部内容（网页、文件、MCP 返回值）也可能诱导它调用工具。只要工具还在行动空间里，「不要用」只是概率约束。
2. **模型看不到的工具才是真限制**：`ToolRegistry.materialize()` 生成发给模型的 tool definitions，同时生成分发用的 `dispatchMap`（`ToolRegistry.java:101-117`）。二者都从同一份过滤后的工具集合产生，且未知工具调用在 `ToolOrchestration.java:190,289` 直接返回 `tool not found` —— 现有框架已经具备「不可见即不可调用」的 fail-closed 语义，只差一个**白名单**入口。
3. **预算只是兜底，不是语义边界**：即使把一轮限制在 60 秒，模型仍可在 60 秒内完成大量短工具组成的「长任务」；像 `generate_video` / `run_in_background=true` 这类**秒级返回但启动长任务**的工具也不受墙钟时间限制。因此时间预算适合做 backstop，不能单独承担「仅派发」。

### 2.2 必要条件（N1–N5）

| 编号 | 必要条件 | 第一性原理说明 |
|---|---|---|
| **N1** | **行动空间封闭（默认拒绝）** | 角色声明的允许工具是白名单：未列出的一律不进入 tool definitions 与 dispatchMap；对后注册的 MCP / 插件 / 桌面会话工具同样生效。 |
| **N2** | **派发原语非阻塞** | 派发角色保留的工具必须立即返回（`send_session_message` / `scheduled_task` / `find_sessions` / `inspect_session` / `watch_session` 等）；任何会等待执行结果的工具（同步 `task`、`async_task_output` 等待、`shell` 等）不得进入白名单。 |
| **N3** | **轮次与时长上界** | `maxTurnNumber` 与该角色的时间预算（复用 `RunBudget`/`TimeBudget`）封顶单轮时长，保证在渠道超时前给出可读答复。 |
| **N4** | **角色可配置且用户主权** | 角色定义来自用户配置（全局 profile 文件 + 内置 profile）；会话记录「当前角色」并在恢复后保持；渠道绑定可选择角色。配置不由模型写入、不被工作区文件放大（对齐 OWASP 的 untrusted workspace config 规则）。 |
| **N5** | **边界不传染、不泄漏** | 派发角色限制的是它自己的工具集；被派发的目标会话 / 未来 worker 按自身角色能力运行。子代理类型目录不能因为新增顶层角色而出现在 `task` 工具描述里（`TaskTool.java:96-104` 会枚举 profile 注册表）。 |

---

## 3. 外部调研（业界实践与规范）

| 来源 | 关键事实 | 对本设计的启示 |
|---|---|---|
| **Claude Code — Create custom subagents**（官方文档，2026-12-31 核实，code.claude.com/docs/en/sub-agents） | 子代理定义支持 `tools`（允许的工具，逗号分隔或 YAML 列表，省略则继承全部）、`disallowedTools`、`model`、`maxTurns`、`permissionMode` 等 frontmatter；若 `tools` 中没有任何条目能解析到工具，子代理会**启动失败**并报错；`--agent` / `agent` 设置可让一个子代理定义**作为主会话 agent 运行**；官方把「限制子代理可用工具」列为子代理的核心价值之一。文档还给出 hooks 作为「系统提示词让子代理拒绝写入，hook 是兜底」的示例。 | 用「定义文件 + 工具白名单」承载角色是成熟模式；顶层会话角色可以复用 subagent profile 结构；空工具/未知工具要 fail-fast 而不是静默放行；prompt + 运行时兜底的分层是行业共识。 |
| **OpenAI Agents SDK — Agents / Multi-agent**（官方文档） | 两种编排模式：*agents as tools*（manager 保持对会话与最终答复的控制，把专家 agent 当有界能力调用）与 *handoffs*（把控制权交给专家）；`tool_use_behavior`（如 `stop_on_first_tool` / `StopAtTools`）可让工具结果直接终结本轮，避免循环。 | 「主 agent 只做编排」是官方支持的一等模式；若要做到更强的一步式派发，可用「工具结果直接终结本轮」语义（方案 C）。 |
| **Anthropic — Building effective agents / How we built our multi-agent research system / Claude Cookbook** | orchestrator-workers：中心 LLM 拆解任务、委派给 worker、汇总结果；multi-agent research 中 lead agent 负责委派，subagent 有独立提示词、工具与上下文；分层/监督式架构中 supervisor 通过工具调用决定专家调用。 | 派发者与执行者的工具集、上下文应分离；派发者的职责是「拆解—委派—汇总」，不应该自己执行。 |
| **OWASP AI Agent Security Cheat Sheet**（2026 核实） | 工具安全与最小权限：授予 agent 完成任务所需的最小工具集；按信任级别使用不同工具集；「Allowlist the tools each agent may call ... and enforce the policy in the runtime」；明确「**A limit stated only in a prompt or tool description is not enforced**」；工作区/项目内提交的配置按不可信处理：**可以收窄工具权限，但不得扩大**。 | 直接支撑 N1/N4：工具白名单必须在运行时（物化/分发层）强制；角色配置的信任边界要区分用户全局配置与工作区文件。 |
| **Prompt is not a security boundary**（OWASP 生态文章：Camel「Authorizing what an AI agent may do」2026-09；KeelBase「Runtime over Prompt」） | 模型不是安全边界；提示注入无法靠提示词解决；「what the agent may do has to sit below it, on the tool call itself」；权限决策必须独立于模型，在工具执行前完成。 | 与用户观察一致：微信会话「还是会去做长任务」不是提示词质量问题，而是边界放错了层。 |

**四点结论**：

1. **能力边界放运行时**：白名单过滤发生在工具物化与分发前，不由提示词承担（N1）。
2. **profile-as-agent** 已是主流形态：同一份 agent 定义既能当子代理，也能当顶层会话角色（R2），不需要发明新概念。
3. **派发原语必须立即返回**：异步派发 + 后续事件/通知是行业做法（server 的 `dispatch_*` 也已如此，`DispatchSubAgentToolCall.java:14-15,44`）。
4. **角色配置要管信任边界**：用户全局配置可定义角色；工作区文件不可扩大权限（N4）。

### 3.1 轮数/循环上限横向调研（回应 Q5「6 轮会不会不够」）

| 框架 | 上限参数 | 默认值与语义 | 达到上限的行为 |
|---|---|---|---|
| **OpenAI Agents SDK**（`Runner.run(max_turns=...)`，官方文档与 `run_config.py` 核实，2026-12-31） | `max_turns` | **默认 `DEFAULT_MAX_TURNS = 10`**；一个 turn = 一次 AI/LLM 调用（同一次回复内的 tool call 算在同一 turn）；可传 `None` 关闭上限 | 抛 `MaxTurnsExceeded` 异常 |
| **Claude Code 子代理**（官方文档 `sub-agents`，2026-12-31 核实） | frontmatter `maxTurns` | **可选、无默认值**（未写即不限）；每个子代理可单独设 | 返回标记为 partial 的输出，可 resume 继续 |
| **Google ADK**（官方 `RunConfig` 文档，2026-12-31 核实） | `max_llm_calls` | **默认 500 次 LLM 调用/run**（官方注明 0/负数=不限，但不建议生产使用） | 达到上限即停止该 run |
| **LangGraph**（官方文档，2026-12-31 核实） | `recursion_limit`（super-step） | Python 1.1.4+ **默认 10007**（1.0.6–1.1.3 为 10000；LangChain `RunnableConfig` 文档仍写 25），JS **默认 25** | 抛 `GraphRecursionError` |
| **Anthropic 多 Agent Research**（官方文章，2025-06-13） | 无硬轮数上限 | lead agent 按任务复杂度做「effort scaling」prompt 引导（简单 1 个 agent、3–10 次工具调用；复杂 10+ 子代理），靠 prompt 与预算而非固定轮数 | — |

结论：

- 主流框架把**轮数上限当作安全网而不是角色语义**：OpenAI 用较小默认 10；ADK/LangGraph 给宽松默认（500 / 大数量级）；Claude Code 允许每个子代理自选、未设就不限。**没有任何框架为「派发角色」设 6 这种紧上限**。
- 对 `dispatcher` 而言，一个正常派发回合的模型调用次数（core-ai 的 `maxTurnNumber` 语义是「一次模型调用」）大致是：`start_session`/`send_session_message` 1 次 + 结果回执 1 次 + 最终答复 1 次 = 3 次；若先 `find_sessions`/`inspect_session` 再派发，约 4–5 次；若一次消息要派发 2–3 个 worker（每个 `start_session` + 可选 `watch_session`），可能到 7–9 次；再加上参数错误重试与模型多说话，**6 轮偏紧，会在还没给出最终答复前被截断**。
- **用户 2026-12-31 拍板**：`dispatcher` **不设轮次上限**、**墙钟限制 5 分钟（300 秒）**。轮次上限在不同框架里本就不是角色语义（OpenAI 默认 10、Claude Code 子代理可不设、ADK 500、LangGraph 25–10007），真正约束时长的是 `SessionTurnWatchdog` 的逐轮墙钟（§6.7）。实现：`maxTurnNumber: 0`（角色语义 = 不限）→ 构建 Agent 时译为 `Integer.MAX_VALUE`（`Agent.java:182` 的 `turns < maxTurnNumber`、`AgentCompletionGuardRunner.java:253` 的 `turns >= agent.maxTurnNumber` 在 MAX_VALUE 下永不触发）；`turnTimeoutSeconds: 300`（小于 `ChannelBridge` `TURN_TIMEOUT_MS = 10 分钟`，F12，因此到点由本会话 watchdog 先取消并给出可读结果）。

### 3.2 派发结果由谁交付给用户（回应 Q7「worker 的结果全文是否直接交付、不走 dispatcher」）

**外部调研：行业里两种模式都有，按「谁拥有用户回复」来选**

| 模式 | 代表实现（已核实） | 机制 | 何时用 |
|---|---|---|---|
| **编排者综合（orchestrator/manager synthesis）** | OpenAI Agents SDK *agents as tools*（manager 保持会话控制、汇总专家输出并给最终答复）；Anthropic multi-agent research（lead agent 收 subagent 的 findings 后综合成最终报告）；Claude Code 子代理（**子代理的 report 返回到主对话**，后台子代理的报告「arrives inside a completion notification」给主对话，由主对话再回复用户）；Google ADK `AgentTool` / coordinator 模式（专家作为工具，结果回到 coordinator）；**core-ai server 现有 `dispatch_*`**（worker run 结束的 `agent.run.ended` payload 带 `outputPreview`，截断到 2048 字符，作为 untrusted data 回给订阅的父会话，由父会话回复） | worker 结果回到编排者 → 编排者整合/精炼 → 编排者作为用户侧唯一声音回复 | 编排者是用户对话方、需要合并多个 worker、做质量把关/统一口吻 |
| **交接/专家直接答复（handoff / specialist owns the reply）** | OpenAI Agents SDK *handoffs*（「the specialist stays active until another handoff or the end of the run」，专家直接对用户说话）；Google ADK *Coordinator and dispatcher* 的 LLM transfer 与 sequential/deterministic pipeline（每个子代理输出交给下一步，**最后一步的输出就是最终响应**）；coding-agent 类产品把 PR/结果直接交用户审阅 | 控制权交给 worker；worker 的最终输出就是用户看到的响应，不经过调度者 | 调度者只是路由器、worker 自己是最懂结果的专家、希望全文无损且不额外花一次 LLM |
| **仅状态通知 / 指针（notification / pointer）** | Claude Code 后台子代理（完成通知到主对话，由主对话决定怎么用）；core-ai desktop `watch_session`（`SubscriptionService.render` 只发「运行已结束」状态文案，不带结果，F17） | 只告知「结束了」，结果留在原会话/产物里 | 用户会在桌面查看 worker 会话；不需要 IM 侧看到内容 |

**结论**：业界不是「一律走 dispatcher 过一遍」——`agents as tools`/子代理/lead-researcher 这类**把 worker 当工具**的模式会回流编排者；`handoffs` 与 pipeline 类模式则**由 worker 直接交付用户**。我们的 dispatcher 被定义为「只做派发/调度」，不是内容加工者，因此**推荐「worker 结果全文直接交付给原 IM 用户」（handoff 型，不过 dispatcher）**：

1. dispatcher 白名单里没有任何读取 worker 内容的工具（没有 `inspect_run_output`/history 之类），让它过一遍要么加工具（破坏「仅派发」边界）要么靠宿主推送；两者都比直接交付更重。
2. 过一遍 = 多一次 LLM 调用与排队延迟（可能等 worker 结束后再唤醒 dispatcher），且要新建「唤醒 dispatcher + 把 dispatcher 的回复投递回 IM」两条链路；核心事实是我们**无论如何都要新增「向原 IM 投递」的通道**（现在只有回复入站消息与 watch 状态通知两条），直接交付只需这一条。
3. 全文无损：worker 拥有任务全部上下文，它写的最终答复就是交付物；dispatcher 从未看过执行过程，转述会失真。
4. 安全边界：core-ai server 与 Claude Code 都把 worker 输出当不可信数据回流给父 agent（`EventTriggerPrompt` 的 security-boundary / 子代理报告带 header）。直接发给用户不改变这个边界，同时避免把 worker 输出灌进 dispatcher 的上下文（那会污染后续派发判断，也放大注入面）。

**推荐机制（P0，待 Q7 确认后实现）**：见 §6.10。备选「dispatcher 汇总后回复」作为 `resultDelivery: dispatcher` 的 P1/P2 选项保留（`agents as tools` 语义），供将来需要合并多个 worker 时用。



---

## 4. 现状核实台账（源码事实，file:line）

### 4.1 已核实事实

| # | 事实 | 证据 |
|---|---|---|
| F1 | **微信渠道会话用默认全量 agent 创建**：`ChannelBridge` 创建会话时只传 `title`；binding 只决定 workspace，不选择 agent/角色。 | `core-ai-desktop/src/main/channels/ChannelBridge.ts:706`；`core-ai-desktop/src/main/channels/Bindings.ts:6-13`；`core-ai-desktop/src/main/main.ts:382-390,3071-3072` |
| F2 | **engine `session/create` 只接受 title / connectionId / provider / model**，没有 agent/profile 参数。 | `core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionRegistry.java:124-158` |
| F3 | **会话级持久化配置只有模型**：`SessionModelStore` 以 `models.json` sidecar 存 `sessionId → {model, connectionId, provider}`；没有会话级角色存储。 | `core-ai-cli/src/main/java/ai/core/cli/appserver/SessionModelStore.java:27-103`；`SessionSidecars.java:5-6` |
| F4 | **工具过滤今天只有全局禁用黑名单**：`agent.properties` 的 `agent.tools.disabled` → `CliToolPolicy.disabledTools` → `EngineBootstrap.disabledTools`（engine 所有会话共享）；不具备按会话/按 agent 的白名单。 | `core-ai-cli/src/main/java/ai/core/cli/agent/CliToolPolicy.java:24`；`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineBootstrap.java:175`；`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionRegistry.java:394-409` |
| F5 | **工具物化已有过滤点**：`ToolRegistry.excludeTools` 对「之后注册的 provider 与派生的 registry」都生效，`collectPhase` 在收集时跳过被排除工具；`materialize` 同时生成 `definitions` 与 `dispatchMap`。 | `core-ai/src/main/java/ai/core/tool/registry/ToolRegistry.java:49-56,101-117,132-151,175-177` |
| F6 | **`AgentProfile.tools` 白名单能力已存在但只服务子代理**：`AgentProfile` 有 `tools` 字段；`FilesystemAgentProfileProvider` 解析 frontmatter；CLI 把 `BuiltinAgentProfileProvider` + 用户/工作区 `agents/*.md` 注册进 `AgentProfileRegistry` 仅供 `task` 子代理使用；主 agent 构建路径（`CliAgent.of`）完全不用 profile。 | `core-ai/src/main/java/ai/core/agent/profile/AgentProfile.java:18,78-85`；`core-ai-cli/src/main/java/ai/core/cli/agent/profile/FilesystemAgentProfileProvider.java:128-149`；`core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java:483-498`；`core-ai/src/main/java/ai/core/tool/tools/SubagentAgentFactory.java:70-72`；`core-ai/src/main/java/ai/core/tool/tools/TaskTool.java:186,194-197` |
| F7 | **工具白名单派生已有 API**：`ToolRegistryFactory.derive(source, names)` 从已有 registry 派生只含指定名字的工具集（支持内置工具组展开）；`AgentBuilder.toolNames` 触发它。 | `core-ai/src/main/java/ai/core/tool/registry/ToolRegistryFactory.java:45-93`；`core-ai/src/main/java/ai/core/agent/AgentBuilder.java:177`；`core-ai/src/main/java/ai/core/agent/AgentAssembler.java:170-184` |
| F8 | **未知工具调用 fail-closed**：分发时找不到工具返回 `tool not found: <name>`。 | `core-ai/src/main/java/ai/core/tool/ToolOrchestration.java:190,289` |
| F9 | **桌面会话的派发/观察工具在 agent 构建后追加**：`DesktopSessionTools.install` 调 `agent.addTools(...)` 安装 `send_session_message`、`find_sessions`、`inspect_session`、`watch_session`、`list_session_watches`、`cancel_session_watch` 等；若白名单只在构建时做一次性 derive，会漏掉这些后加工具，必须在物化层过滤。 | `core-ai-cli/src/main/java/ai/core/cli/appserver/DesktopSessionTools.java:25-43`；`core-ai/src/main/java/ai/core/agent/Agent.java:566-573` |
| F10 | **派发/调度原语已是非阻塞**：`send_session_message` 明确「Forward ... and return immediately」，只入队不等待，返回目标状态与 turn id；`scheduled_task` 创建会话级定时任务（触发时以用户消息注入当前会话，`task.sessionId = context.getSessionId()`）。 | `core-ai-cli/src/main/java/ai/core/cli/appserver/SendSessionMessageTool.java:18-30,87`；`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionMessageForwarder.java:20-39`；`core-ai/src/main/java/ai/core/tool/tools/ScheduledTaskTool.java:26,109` |
| F11 | **`task` 子代理默认同步、超时 30 分钟、且会继承父工具注册表**：`getTimeoutMs()` 返回 30 分钟；`run_in_background` 可选；子上下文 `subContext.setToolRegistry(inheritedToolRegistry(parent))`。 | `core-ai/src/main/java/ai/core/tool/tools/TaskTool.java:106-109,306-336,333,384-389` |
| F12 | **微信通道单轮超时 10 分钟**：`TURN_TIMEOUT_MS = 10 * 60 * 1000`，超时后 bridge 以 `turn timed out` 报错；且 channel 发送带 `replyOnly: true`。 | `core-ai-desktop/src/main/channels/ChannelBridge.ts:113,431-438,730` |
| F13 | **时间预算基础设施已存在但 appserver 未接线**：`RunBudget` 支持 `TimeBudget`、`admitToolCall` 截断工具超时、`arm(token)` 到点取消；`CliBudgetConfig` 从 CLI flags/properties 构造；但 `EngineSessionRegistry.agentConfig` 在 `runBudget` 位置传 `null`，appserver 会话无运行预算。 | `core-ai/src/main/java/ai/core/agent/budget/RunBudget.java:217-258,271-276`；`core-ai/src/main/java/ai/core/agent/budget/TimeBudget.java:111-121`；`core-ai-cli/src/main/java/ai/core/cli/budget/CliBudgetConfig.java:26-41`；`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionRegistry.java:394-409,408`；`core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java:523` |
| F14 | **server 侧「仅派发 agent」可由现有配置表达（本文称「已等价支持」的确切含义）**：`AgentDefinition` 有 `tools`（`ToolRef` 显式列表）、`subAgentDispatchIds`、`timeoutSeconds`、`maxTurns`；server 顶层会话的工具注册表由配置的 `tools` 解析得到，**不经过 `ToolRegistryFactory.create` 的默认全量工具**（配置为空即空 registry）；`subAgentDispatchIds` 生成 `dispatch_<name>` 工具，描述明确「returns immediately with a run id ... Do not poll」，`execute` 返回 `ToolCallResult.asyncLaunched`。**边界说明**：server 的「dispatch」目标是 detached `AgentRun`（`DetachedAgentInvocationService`），不是桌面「另一个聊天会话」；且 server 没有 desktop 的 ChannelBridge。故 server 能表达「agent 只有 dispatch_* 工具、无执行工具」，但本课题讨论的渠道会话、会话间派发、新建桌面会话都不在 server 路径上。 | `core-ai-server/src/main/java/ai/core/server/domain/AgentDefinition.java:55-63`；`core-ai-server/src/main/java/ai/core/server/agent/SubAgentAssembler.java:68-70,141-172,180-184,246-252`；`core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java:248`；`core-ai-server/src/main/java/ai/core/server/event/DispatchSubAgentToolCall.java:14-15,44,94-104` |
| F15 | **profile 注册表会被 `task` 工具枚举为子代理类型**：`TaskTool.resolveAgentTypes` 在注册表非空时用 `profileAgentTypes(profiles)` 生成 `task` 描述里的可选类型；`AgentProfileRegistry` 按 provider priority 升序、同名先到先得。 | `core-ai/src/main/java/ai/core/tool/tools/TaskTool.java:96-104`；`core-ai/src/main/java/ai/core/agent/profile/AgentProfileRegistry.java:25-52`；`core-ai/src/main/java/ai/core/agent/profile/BuiltinAgentProfileProvider.java:16-33` |
| F16 | **转发到已有会话的现成实现可直接复用于「新建会话并派发」**：`EngineSessionMessageForwarder.forward` 先 `registry.resume`，再用 `taskRuns.openRoot(turnId, turnId)` 建 Task Run，`enqueueMessage(message, ..., turnId)` 入队，返回 `Forwarded(sessionId, status, queued, turnId)`；新会话可用 `EngineSessionRegistry.create` 创建（需 `title`/可选 connection/model 参数）。 | `core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionMessageForwarder.java:20-39`；`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionRegistry.java:124-158` |
| F17 | **channel 来源的会话可注册对其它会话任务运行结束的 watch 通知**：desktop `SubscriptionService` 处理 `watch_session` 时用请求会话的 channel origin（`origins.getForSession(requesterSessionId)`），拒绝自关注（`sourceSessionId === origin.sessionId`）；当目标 session 的 `task_run.ended` 到达时向原 channel 发送通知（状态级文案，不是结果全文）。所以 channel 上的 dispatcher 会话对 `start_session` 出来的 worker 会话调用 `watch_session`，可以把「跑完了」通知回原 IM。 | `core-ai-desktop/src/main/observations/SubscriptionService.ts:38-58,60-133,190-221`；`core-ai-cli/src/main/java/ai/core/cli/appserver/WatchSessionTool.java:131-152` |

### 4.2 缺口归纳

| # | 缺口 | 后果 |
|---|---|---|
| G1 | 顶层会话 agent 没有按会话/按 agent 的能力配置（只有全局 `agent.tools.disabled` 黑名单） | 无法把某个会话变成「仅派发」而不影响其他会话；把全局禁用设成只留派发工具会让所有会话残废。 |
| G2 | 渠道绑定只选 workspace，不选角色；IM 新会话总是默认全量 agent | 微信会话天生可以执行长任务，且模型「顺手做了」时通道 10 分钟后超时。 |
| G3 | `AgentProfile.tools` 只用于子代理，未接入顶层会话构建；且若直接把顶层角色塞进同一 registry 会污染 `task` 的子代理类型列表（F15） | 复用 profile 时需要区分「顶层会话角色」与「子代理类型」的可见性。 |
| G4 | 会话 sidecar 只有模型；没有会话角色持久化与 `session/create` 入参 | 角色无法跨恢复/重启保持，也没有配置入口。 |
| G5 | 没有「创建新会话」的派发工具；`send_session_message` 只能发给已存在会话（不存在则报 `SESSION_NOT_FOUND`） | 派发角色只能把任务转给预先存在的会话。**2026-12-31 用户明确：必须能新建会话，且所有 channel 发起的新会话都默认与 dispatcher 对话** → P0 新增 `start_session` 工具（§6.5.1），channel 新建会话默认 `agent=dispatcher`（§6.4）。 |
| G6 | appserver 会话 `runBudget` 传 `null` | 时间预算兜底尚未对桌面会话生效；需要按角色构造每会话预算。 |

---

## 5. 正交决策轴与候选方案

### 5.1 正交决策轴

| 轴 | 选项 | 说明 |
|---|---|---|
| **A. 拦截层** | A1 工具集白名单（物化/分发）／ A2 运行时时间与工具类闸门 ／ A3 执行结构（单步 action，无通用工具循环）／ A4 无 LLM 的确定性路由 | 决定「靠什么拦住长任务」：行动空间、执行准入、控制流结构、还是根本不用 LLM。 |
| **B. 作用对象** | B1 顶层会话 agent ／ B2 子代理（`task` workers） ／ B3 渠道层（ChannelBridge） | 决定角色落在哪一层：会话本身可配置最通用；子代理方案会受 `task` 同步/继承语义限制（F11）；渠道层只覆盖 IM。 |
| **C. 角色载体** | C1 `AgentProfile` 定义文件（frontmatter） ／ C2 会话 sidecar（`sessionId → role`） ／ C3 channel binding 字段 | 三者可组合：定义放 C1，会话状态放 C2，渠道默认由 C3 选择。 |
| **D. 派发目标** | D1 其他会话（`send_session_message` / `find_sessions`）／ D2 子代理（`task`）／ D3 server `dispatch_*` / A2A 远程 agent | 决定「派发」这个动作最终指向谁；本地桌面场景下 D1 是与用户现有工作流（转发给另一个会话/进程）最贴合的路径。 |

### 5.2 候选方案（同等深度对比）

#### 候选 A｜能力受限的 Agent Profile（Capability-Scoped Agent Profile）

**核心机制与精确落点**

- 在 `core-ai` 给 `ToolRegistry` 增加**默认拒绝的 allowlist**（如 `restrictTo(Set<String> names)`，与现有 `excludeTools` 同机制、可叠加）：`materialize()` 在收集完 provider 后过滤「未在白名单内」的工具，`definitions` 与 `dispatchMap` 同步缩减；因为过滤在物化层，构建后追加的桌面会话工具（F9）、MCP、插件、技能工具同样被过滤；调用未列出工具命中原有 `tool not found`（F8）。
- 把已存在的 `AgentProfile`（`core-ai/src/main/java/ai/core/agent/profile/AgentProfile.java`）扩展为**可选顶层会话角色**：沿用 `name / description / systemPrompt / model / temperature / maxTurnNumber / tools`，新增可选的 `disallowedTools` 与 `turnTimeoutSeconds`；`FilesystemAgentProfileProvider` 补解析这两个字段（兼容逗号分隔与 YAML 列表）。用 `kind`（或独立 provider / 注册表视图）区分「会话角色」与「子代理类型」，避免污染 `task` 工具描述（F15）。
- `core-ai-cli` 引擎：`CliAgent.Config` 增加解析后的 `agentProfile`；`CliAgent.of` 在构建 `toolRegistry` 后应用 `restrictTo(profile.tools)`，把 profile 的 `systemPrompt` 作为角色提示段注入（`PromptInject`，放在 identity 之后），并用 `profile.maxTurnNumber` 覆盖默认 `maxTurn`。内置一个 `dispatcher` 角色（只放白名单工具）。
- `core-ai-cli` appserver：`session/create` 接受可选 `agent`（profile 名）；新增 `SessionAgentStore`（仿 `SessionModelStore` 的 `agents.json` sidecar，key 为 `sessionId`，值 `{agent}`）并接入 `SessionSidecars`/`SessionRetention`；`EngineSessionRegistry.agentConfig(sessionId)` 读取它构造 `CliAgent.Config`；`session/list` 返回 `agent` 供 UI 展示；角色变更只允许通过宿主 RPC（不暴露给模型工具）。会话恢复、模型切换、重启后角色不变。
- `core-ai-desktop`：`ChannelBinding` 增加可选的 `agent?: string`；**所有 channel（IM 渠道）新建的会话默认 `agent = "dispatcher"`**（未配置绑定或未配置 `agent` 时也走 dispatcher）；binding 的 `agent` 仅用于覆盖默认（显式 `"default"` 表示落回普通全量 agent）；`Bindings.ts` 的解析返回 `{workspace, agent}`（保持现有 workspace 打分逻辑不变，agent 只取胜出 binding 的值）；`ChannelBridge.resolveSession` 创建新会话时把解析出的 `agent` 作为 `session/create` 的 `agent` 参数；已映射的旧会话保持自身角色（绑定只影响新建会话，历史会话切换角色见 Q4 的 P1 入口）；设置页 bindings 编辑器增加 Agent 下拉（默认 `dispatcher`，可选其他 SESSION 角色或「default」）。
- `core-ai-cli` appserver 新增 `start_session` 工具（`DesktopSessionTools.install` 注册，§6.5.1）：dispatcher 可新建一个 worker 会话（默认无角色=全量能力 agent，可选 `agent` 参数指定 SESSION 角色）并把首个任务消息直接派发过去；这样「所有 channel 发起的会话都是与 dispatcher 对话，真正干活的是 dispatcher 新建出的 worker 会话」。
- 配置信任边界：顶层角色只从用户全局 `~/.core-ai/agents/*.md` 与内置 profile 读取；工作区 `.core-ai/agents/*.md` 不参与顶层角色选择（P2 若要支持，只能收窄不能扩大）。

**运行时效果 / API / UX 示例**

```markdown
<!-- ~/.core-ai/agents/dispatcher.md（用户可自定义；内置同款为默认值） -->
---
name: dispatcher
kind: session
description: Dispatch and schedule only; never executes the work itself
tools:
  - find_sessions
  - inspect_session
  - start_session
  - send_session_message
  - watch_session
  - list_session_watches
  - cancel_session_watch
  - scheduled_task
maxTurnNumber: 0        # 0 = 不设轮次上限
turnTimeoutSeconds: 300 # 5 分钟墙钟上限
---
You are the dispatch and scheduling agent for this session. Hand work to other sessions
and reply with a brief acknowledgement; never do the work yourself.
```

```jsonc
// desktop settings.json（示意：默认无需任何 binding 配置，所有 channel 新建会话自动是 dispatcher）
{
  "channelBindings": [
    {
      "match": { "channel": "qqbot" },
      "workspace": "D:\\other-workspace",
      "agent": "default"          // 例外：该渠道想看普通 agent 才显式覆盖
    }
  ]
}
```

- 微信消息「帮我跑一遍后端测试并总结」→ 该会话物化出的工具只有 8 个（无 shell / 文件 / 浏览器 / 媒体 / MCP / 技能 / `task`）；模型调用 `start_session(prompt=…)` 新建 worker 会话（返回 `session_id` / `task_run_ref` / `result_delivery=registered`），必要时调用 `watch_session` 注册完工通知，随后文本答复「已派发到会话 cli-…」；worker 完成后其结果全文由宿主直接发回微信（Q7 推荐，§6.10）。
- 已有目标会话时，模型调用 `find_sessions` → `send_session_message(session_id=cli-…, message=…)`，返回 `Message forwarded to session … status: idle queued: false turn_id: …`。
- 模型若发起 `shell` / `write_file`：`tool not found`；轮次不限制但 `turnTimeoutSeconds=300` 墙钟封顶，远低于 10 分钟通道超时。

**优势**

1. 硬边界：工具从行动空间消失，不是「请不要用」；对提示注入同样有效（OWASP 最小权限原则）。
2. 复用现有原语：`AgentProfile`、`AgentProfileRegistry`、`ToolRegistry.excludeTools` 模式、`SessionModelStore` sidecar 模式、`EngineSessionMessageForwarder`/`SubscriptionService` 既有路径，概念增量小（符合奥卡姆剃刀）。
3. 与主流实践同构：Claude Code `--agent` + `tools` / `disallowedTools`、OpenAI「agents as tools」、OWASP 运行时工具白名单。
4. 通用可配置：同一机制可定义只读研究、只审批等角色（R6）；server 侧 `AgentDefinition.tools` 已可表达「只有 dispatch_* 工具」（F14），语义可对齐。
5. 成本低、可测试：白名单过滤是纯函数式物化逻辑；无需新 DB 表，改动集中在三个模块。

**代价与失效模式**

1. **白名单需要维护**：新增内置工具默认不可见（安全），但角色若要使用新工具必须显式加名；内置 `dispatcher` 列表需要随工具演进维护。漏列 `find_sessions` 会导致模型只能向用户索要 session id。
2. **语义只到「能调什么工具」**：模型仍可能「不派发、只回一句话」或派发描述含糊；这是提示词与评测要改善的行为质量，不是边界问题（不会超时做长任务）。
3. **不能把 `task` 放进内置 `dispatcher`**：`TaskTool` 默认同步 30 分钟（F11），且子代理继承受限父注册表；要支持子代理派发需额外设计「worker 按自身能力构建」的规则（本文不纳入 P0）。
4. **会话角色生命周期要处理**：已有会话不会自动换角色（需明确策略，见 Q4）；`session/delete`、`SessionRetention` 要清理 sidecar；session model 切换重建 agent 时要保留角色；`session/list`/前端要展示角色。
5. **误配置风险**：用户若把 `shell` 写进自定义角色的 `tools`，机制不会阻止（白名单是用户主权配置，符合预期）；空列表/未知 profile 必须在创建会话时 fail-fast，避免静默退化成「无工具」或「全工具」。
6. **worker 会话的沉淀与回传**：每次 `start_session` 都会在桌面会话列表新增一个 worker 会话；需统一标题前缀（如 `[task] …`）便于识别；结果全文不在本机制自动回传 IM（watch 只发状态级通知），见 §9 Q6。

---

#### 候选 B｜运行时执行护栏（Runtime Execution Guard：时间预算 + 长工具闸门）

**核心机制与精确落点**

- 不引入工具白名单；给会话/agent 增加 `executionMode=dispatch_only`（存会话 sidecar 或 profile），由运行时在**每次工具调用前**做角色准入：
  - 在 `ToolExecutor` / `RunBudget.admitToolCall` 之前加 role gate：按工具的 `BudgetProfile`（`BudgetClass`、估算输出/成本）与 `getTimeoutMs()` 分类，拒绝执行类/长耗时工具（shell、同步 `task`、媒体生成、浏览器等），返回结构化 `ToolCallResult.failed("ROLE_LIMIT: ...")` 让模型改道；
  - 并在 agent turn 启动时按角色构造 `RunBudget`（例如 `TimeBudget.ofSeconds(90)`），接上 `RunBudget.arm(cancellationToken)` 与 `admitToolCall` 的超时截断；也可选择在既有 `SessionTurnWatchdog` 上做角色级覆盖来实现同样的逐轮墙钟上限（`RunBudget`/`TimeBudget` 基础设施已存在，F13，只差 appserver 接线 G6）；
  - 降低 `maxTurnNumber`；把违规尝试落入 trace/指标。
- 落点：`core-ai` 的 `ToolExecutor` / `RunBudget` / `AgentHarnessOptions` / `ExecutionContext`（角色字段）、`core-ai-cli` 的 `EngineSessionRegistry.agentConfig`（构造预算与会话角色）、`core-ai-desktop` 的渠道绑定（同候选 A 的角色入口，但语义是模式开关）。

**运行时效果 / API / UX 示例**

- 同一微信消息：模型仍能看见全部工具（tool definitions 不变）；它尝试 `shell` → 返回 `ROLE_LIMIT: dispatcher role may not run shell commands`；它改调 `send_session_message` 成功；即便它开始 `web_search`（快工具）也不会被拦；整轮在 90 秒预算到点被 `CancellationToken` 取消并答复「本轮已到派发时限」。
- 配置示例：profile 只写 `mode: dispatch_only`、`turnBudgetSeconds: 90`，不列举工具。

**优势**

1. **不必枚举工具**：对未知/新接入的 MCP、插件工具按声明的时间/成本档位统一处理；不会因内置工具新增而漏配。
2. **防失控/防超时泛化能力强**：任何角色都能挂时间上限，防止 doom loop / 模型反复调工具拖垮通道；是对候选 A 的天然纵深防御。
3. **可观测**：所有拒绝都是运行时结构化事件，便于统计「派发角色试图违规」；对模型也给出明确下一步引导。
4. 与现有 `RunBudget`/`TimeBudget`/`ToolExecutor` 体系同轴，不新增平行模块。

**代价与失效模式**

1. **语义不保证「只做派发」**：墙上时间只限制「一轮多久」，不限制「做什么」——`generate_video`、`task run_in_background`、`generate_image` 等**秒级返回却启动长任务**的工具会放行；模型仍可用 90 秒内的多个短工具把任务做了。对用户目标来说，这是根本缺口。
2. **依赖工具自身声明**：许多 `ToolCall` 没有明确 `BudgetProfile`/超时（默认值不可靠），分类会变成脆弱的名单制，最终滑向「带额外步骤的黑名单」。
3. **取消语义复杂**：中途取消正在执行的工具可能留下副作用/子进程；线程中断、清理、事件一致性都要补测试。
4. **体验困惑**：模型看得到却调不动，会浪费轮次/token 反复尝试；用户也不易理解为什么某个看似无害的工具被拒。
5. **仍是提示词依赖**：不把工具拿掉，就要持续承担模型「想合规执行」的推理成本。

---

#### 候选 C｜一步式派发器（One-Step Structured Dispatch）

**核心机制与精确落点**

- 对派发角色会话不跑通用工具循环，而只允许**一次模型调用**产出一个封闭 action 集合（结构化输出或唯一 `dispatch` 工具）：例如 `send_to_session {session_id, message}`、`schedule {cron, input}`、`reply {text}`、`clarify {question}`；运行时在代码里执行该 action（复用 `EngineSessionMessageForwarder` / `ScheduledTaskStore`）后立即结束本轮，不把结果喂回模型继续循环。
- 实现路径（二选一）：
  - (i) `core-ai` 给 `Agent` 增加 harness 选项「首工具即终结」（对齐 OpenAI `tool_use_behavior=stop_on_first_tool`）：`maxTurns=1` + 工具结果直接作为最终输出，配一个聚合的 `dispatch` 工具；
  - (ii) `core-ai-desktop` 在 `ChannelBridge` 侧对 IM 增加专用路由 RPC（engine 暴露 `dispatch/route`），一次 LLM 调用 + 代码执行，不创建通用 `AgentSession` 的循环（会话仍可保留记录）。
- 落点：`core-ai`（Agent harness/loop 终结语义）或 `core-ai-cli` appserver（专用 `dispatch/route` RPC）+ desktop `ChannelBridge` 调用。

**运行时效果 / API / UX 示例**

- 微信消息「帮我跑后端测试并总结」→ 一次模型调用返回 `{action: "send_to_session", session_id: "cli-…", message: "跑后端测试并总结"}` → 代码转发 → 立即回复「已派发给 cli-…」。本轮耗时 = 1 次 LLM 延迟 + 毫秒级转发，天然不可能超过通道超时；没有工具循环、无 doom loop 风险。
- `dispatch` 工具参数 schema 由运行时代码固定，模型无法发明新动作。

**优势**

1. **最强上界**：轮次固定为 1 次模型调用 + 非阻塞动作，真正做到「派发角色不可能变长任务」；token 成本最低，trace 最简。
2. **完全消除循环不确定性**：没有通用工具循环，也就不需要靠 maxTurns / 时间预算兜底。
3. **符合「路由是 workflow 而不是 agent」的架构区分**（Anthropic 的分类）：如果派发规则简单，结构化 action 比开放式 agent 更可靠。

**代价与失效模式**

1. **多步派发表达力不足**：真实派发常需要「先 `find_sessions` 找会话 → 再 `send_session_message`」或「先 `inspect_session` 看状态 → 决定继续/派发」；单步需要多轮对话（用户再说一次）或把查询做成 action（schema 复杂化、实际上又回到有界循环）。
2. **与现有会话运行时语义分叉**：脱离普通 `AgentSession` 后，transcript、steering、approval、后台通知、会话恢复等都要单独适配；若保留会话则又需要维护两套执行路径。
3. **角色只能用于 IM 或专用入口**：桌面新聊天、CLI 会话的「可配 agent」仍需要一个角色载体；最终仍要回到候选 A 的 profile/会话配置，C 只是执行策略变体。
4. **长期调度与事件驱动（等结果→再派发→通知）超出单步能力**，需要事件/订阅体系配合，工程面最大。

---

#### 候选 D｜渠道/会话确定性路由（无 LLM 的 Dispatcher）

**核心机制与精确落点**

- 不设「派发 LLM」：`ChannelBridge` 的 binding 直接指定目标 worker 会话（或按 channel/peer 映射的固定会话/模板），收到 IM 消息后由代码直接 `callEngine('session/send', …)` 转发（等价于 `send_session_message` 的内部路径），并回复一句固定回执；调度用配置文件/cron 规则，不经过模型。
- 落点：`core-ai-desktop` 的 `Bindings.ts` / `ChannelBridge.ts` / `main.ts`；`core-ai` 不需要新原语（复用 `send_session_message` 的 forwarder 语义或新增一个 engine RPC）。

**运行时效果 / API / UX 示例**

- binding 配 `{channel:"openclaw-weixin", targetSession:"cli-2026…"}`：微信消息直接进入目标会话，bridge 回执「已转给会话 cli-2026…」；微信侧根本不产生带工具的 agent turn，不可能超时。
- 无目标会话时按模板新建（P1）。

**优势**

1. **零模型成本、零超时、行为 100% 可预测可测**；最贴合用户「channel 只负责转发」的既有习惯，实现面也最小。
2. 不需要给 core-ai 引入新机制（符合 FB-002 复用优先原则）；只在桌面渠道层改动。

**代价与失效模式**

1. **没有智能**：不能根据消息内容选会话、拆任务、追问澄清或汇总多个 worker 的结果；绑定规则由用户手工维护。
2. **不是「可配的 agent」**：无 agent 角色与提示词，不满足 R2/R6 的一般化诉求；也不覆盖非 IM 的会话（CLI / 桌面新聊天）。
3. **回传链路仍是难点**：worker 的结果如何回到微信（bridge 只把本轮输出回复给对应入站消息）需要额外的订阅/通知机制；这与 A 方案的痛点相同，但 D 没有派发 agent 来编排。

---

### 5.3 对比总览与显式推荐

| 维度 | A 能力受限 Profile | B 运行时护栏 | C 一步式派发器 | D 确定性渠道路由 |
|---|---|---|---|---|
| 能保证「不做长任务」 | **强**（执行类工具不存在） | 弱（只限单轮时长，秒级返回的长任务工具会漏） | 强（结构上只有一步） | 强（无 LLM turn） |
| 能保证单轮不超时 | 强（白名单 + maxTurns；时间预算可加） | **强**（硬预算） | **最强**（1 次调用） | **最强**（无模型） |
| 多步派发（找会话→转交→观察） | 支持 | 支持 | 弱（单 action，多轮需多次触发） | 不支持（固定路由） |
| 通用「可配 agent」角色 | **强**（profile 可复用） | 中（只是模式开关） | 中（需另设角色载体） | 弱（只有渠道配置） |
| 改动面 | 中（3 模块，复用现有原语） | 中（执行链 + 预算接线） | 大（新执行路径） | 小（仅 desktop） |
| 失效模式 | 白名单漏配/不派发 | 语义漏防、取消副作用 | 表达力不足、运行时双轨 | 不智能、需手工规则 |
| 与现有 server 语义 | **一致**（AgentDefinition.tools/dispatch_*） | 一致 | 偏离 | 无关 |

**推荐：候选 A 为主，叠加候选 B 的轻量兜底（角色级 `maxTurnNumber` + 可选 `turnTimeoutSeconds` 预算）**。

理由：

1. 用户的核心诉求是「这个 agent 只能派发和调度，不要做长任务」——这本质是**能力集合问题**，只有 A 直接在行动空间上解决；B 单独做不到（秒级启动长任务的工具、短工具拼长任务都会漏），C/D 可以用但代价更大或限制更强。
2. A 的增量概念最少：已有 `AgentProfile.tools`、`ToolRegistry` 过滤点、sidecar 模式、`session/create` 入参、channel binding 都可以直接扩展；server 侧已经是同一模型（`AgentDefinition.tools` + `dispatch_*`），可保持双端语义一致。
3. A 解决后，微信会话的「模型能不能超时做长任务」问题从根上消失：不是模型愿不愿意派发，而是它除了派发/调度工具之外**没有别的工具可调**。B 的时间预算作为可选 profile 字段，作为模型反复调工具或模型调用很慢时的最后保险。
4. C 可在未来作为「严格 IM 路由模式」的增强（若要求单轮必定 1 次模型调用），D 可作为无 LLM 固定转发的轻量方案；两者都不需要现在引入。

---

## 6. 推荐方案详细设计（候选 A + 轻量时间兜底）

### 6.1 概念模型

**Agent 角色（Session Agent Profile）**：一份 `AgentProfile` 定义，标记 `kind = SESSION`，声明该角色：

| 字段 | 必填 | 语义 |
|---|---|---|
| `name` | 是 | 角色名（如 `dispatcher`） |
| `description` | 是 | 人读描述（也可用于设置页展示） |
| `tools` | **是（顶层角色）** | **白名单**（fail-closed）：只有列出的工具进入行动空间；缺省/为空 → 创建会话时报错，不允许静默继承全量工具 |
| `disallowedTools` | 否 | 可选附加黑名单（在白名单内再剔除，便于复用列表） |
| `systemPrompt` | 否 | 角色提示词，作为 `PromptInject` 段追加在 identity 之后（不替换环境/指令/记忆等基础段） |
| `maxTurnNumber` | 否 | 覆盖会话默认 `maxTurn`（模型调用次数）；`0` = 不设上限（`dispatcher` 内置 `0`，2026-12-31 用户拍板：轮次不限制） |
| `turnTimeoutSeconds` | 否 | 可选单轮墙钟上限（`dispatcher` 内置 `300` 秒 = 5 分钟，2026-12-31 用户拍板）；用于 `SessionTurnWatchdog` 兜底 |
| `model` / `temperature` | 否 | 可选模型/温度覆盖（沿用现有 `AgentProfile` 语义） |

**对现有 `AgentProfile` 的兼容扩展**：

- 新增 `kind` 字段，默认 `SUBAGENT`：现有内置与用户 `agents/*.md` 全部保持子代理语义，零回归；顶层角色用 `kind: session`（或目录约定 `~/.core-ai/agents/session/*.md`，二者取其一；§9.2 推荐前者）。
- `TaskTool.resolveAgentTypes` 与展示用的 `profileAgentTypes` 只列出 `SUBAGENT` 角色（`TaskTool.java:96-104`），避免顶层角色出现在 `task` 工具的子代理类型里（F15）。
- `AgentProfileRegistry` 的查找保持按名字；顶层角色只从**用户全局目录 + 内置 provider**读取（不读工作区 `.core-ai/agents`，或工作区只允许收窄不允许扩大，见 N4/OWASP）。

**角色解析时机**：

- 会话创建（`session/create` 带 `agent`）或恢复（sidecar 记录的 agent）时解析为 `AgentProfile`；解析失败 / 角色不存在 / 白名单解析后零工具 → 创建/恢复失败并给出明确错误码（`AGENT_PROFILE_NOT_FOUND` / `AGENT_PROFILE_NOT_AVAILABLE` / `AGENT_PROFILE_NO_TOOLS`）。
- 会话运行期间不改角色：角色只能由宿主 RPC（用户操作）变更；不暴露给任何模型工具。

### 6.2 运行时强制：`ToolRegistry` 的默认拒绝白名单（core-ai）

```java
// ToolRegistry（新增，与 excludeTools 同风格）
private volatile Set<String> allowedToolNames;   // null = 不限制；非 null = 只允许这些（大小写不敏感）

public void restrictTo(Set<String> toolNames) { ... }

private boolean isAllowed(String toolName) {
    var allowed = allowedToolNames;
    return allowed == null || allowed.contains(toolName.toLowerCase(Locale.ROOT));
}

// collectPhase: if (!isAllowed(name) || isExcluded(name)) continue;
```

关键不变量：

1. **I1（物化即边界）**：`materialize()` 仅把通过 `isAllowed && !isExcluded` 的工具放进 `dispatchMap` 与 `definitions`（`ToolRegistry.java:101-117`）；未列出工具对模型不可见，即使模型硬报名字也会走 `ToolOrchestration.java:190` 的 `tool not found`。
2. **I2（对所有 provider 生效）**：限制保存在 registry 实例上，对后注册的 provider 同样生效；`ToolRegistryFactory`/`CliAgent` 构建顺序无关，`DesktopSessionTools.install` 在 `agent.addTools` 追加的工具（F9）会被同一过滤器过滤；`ToolActivationTool` 激活 DEFERRED 工具也无法绕过（物化时仍被过滤）。
3. **I3（未知名字告警）**：白名单里解析不到的名字只告警一次（如 CLI 会话里没有桌面工具）；若过滤后工具集为空 → 会话创建失败（对齐 Claude Code 的 zero-tools launch error 语义）。
4. **I4（派发边界不传染）**：白名单是实例属性，不自动改变被派发目标会话/未来 worker 的能力；`TaskTool.inheritedToolRegistry` 的既有继承行为保持不变（因此 `dispatcher` P0 不含 `task`）。

### 6.3 顶层会话角色：engine/appserver 持久化与 API（core-ai-cli）

1. **`session/create` 新增可选参数 `agent`**（角色名，字符串）：`EngineSessionRegistry.create` 在分配 sessionId 前校验角色存在且可用（白名单非空）；创建成功后写入会话角色 sidecar；返回体保持兼容（可加 `agent` 字段，旧客户端忽略）。
2. **新增 `SessionAgentStore`**（仿 `SessionModelStore.java:27-103` 的 `agents.json`，路径与 `models.json` 同目录）：`sessionId → {agent}`；接入 `SessionSidecars` 供 `SessionLifecycle` 删除/清理、`SessionRetention` 保留活跃会话、`session/list` 输出 `agent`（未设置时省略/`default`）。**不新建数据库表、不改会话持久化格式**。
3. **构建会话时应用角色**：`EngineSessionRegistry.agentConfig(sessionId)`（`EngineSessionRegistry.java:394-409`）读取角色，传给扩展后的 `CliAgent.Config`：
   - `CliAgent.of` 在构建 `toolRegistry`（含后加桌面工具安装只需在物化层过滤，无需改顺序）后调用 `toolRegistry.restrictTo(profile.tools())`；
   - `configureSystemPrompt` 在 identity 段之后追加 `AgentProfilePrompt(profile.systemPrompt())`（`PromptInject`，`SectionType.CUSTOM`/`INSTRUCTIONS`，verbatim 不经过 Mustache，避免 profile 文本中的 `{{` 被当模板）；
   - `maxTurn` 取 `profile.maxTurnNumber() != null ? ... : config.maxTurn`；
   - `turnTimeoutSeconds` 作为 `InProcessAgentSession` 的单轮 watchdog 覆盖值（见 §6.7）。
4. **恢复 / 模型切换**：`EngineSessionRegistry.build(sessionId, load)` 读 sidecar 应用同一角色；模型切换触发的 `changeAgent` 重建（`EngineSessionRegistry.java:318-328`）走同一 `agentConfig(sessionId)`，角色自动保留；`session/resume` 对旧会话无角色 → 默认全量 agent，行为不变。
5. **CLI 交互入口（P1）**：`--agent <name>` flag 与 `/agent` 命令复用同一解析与 sidecar；P0 先保证 appserver（桌面）路径，因为微信会话经 desktop bridge 创建。
6. **校验与错误**：未知角色、`kind` 非 SESSION、白名单为空/全部不可用 → 在 `session/create` 直接返回 `RpcException.business(...)`，通道侧收到明确错误而不是「静默变回全能 agent」。

### 6.4 桌面 IM 渠道绑定（core-ai-desktop）

0. **默认规则（2026-12-31 用户拍板）**：**所有 channel（微信/QQ/Telegram/…）进来发起的新会话，默认与 `dispatcher` 对话**——不依赖用户先配置 binding，`ChannelBridge.resolveSession` 新建会话时缺省的 `agent` 值就是 `dispatcher`。binding 的 `agent` 只是例外覆盖（要某个渠道恢复普通全能 agent 时显式配 `"default"`）。
1. `ChannelBinding` 增加可选 `agent?: string`（`Bindings.ts:6-13`）：匹配/打分逻辑不变（channel/accountId/peer 的分数规则原样保留），解析函数在返回 workspace 的同时返回命中的 `agent`（`resolveBinding`）；未配置时 `null`（由 bridge 落回默认 `dispatcher`）。
2. `main.ts:3071-3091` 构造 `ChannelBridge` 时传入 `agent: (message) => resolveBridgeAgent(message) ?? DEFAULT_CHANNEL_AGENT`（`DEFAULT_CHANNEL_AGENT` 可放 settings 全局覆盖，默认字符串 `"dispatcher"`）；`ChannelBridge.resolveSession`（`ChannelBridge.ts:688-712`）：
   - 已有映射（`existing` 命中且 resume 成功）→ 维持目标会话现有角色，不因 binding 变化而中途换能力；
   - 新建会话 → `session/create` 参数加 `{ title, agent }`（`agent` 恒为解析结果或默认 `dispatcher`；对旧 engine 若返回 `AGENT_PROFILE_NOT_FOUND`/参数未知则按错误回复，不要静默降级为全能 agent）；
   - 角色不存在/engine 返回错误 → 按现有错误路径回复「处理失败：…」并记录。
3. 设置页 bindings 编辑器（`renderer/app.ts:14216-14221` 附近）增加 Agent 下拉（默认 `dispatcher`，可选其他 SESSION 角色或 `default`）；保存到 `settings.channelBindings`，主进程无需额外迁移（旧 settings 无该字段即默认 dispatcher）。另可放一个全局「渠道默认 Agent」设置（P1 可选）。
4. 旧会话迁移策略（Q4 按推荐）：默认**不自动换角色**；用户可通过「删除该渠道映射让 bridge 重建会话」或 P1 的「修改会话角色」操作显式切换。历史那个微信会话在切换前仍是普通全能会话。

### 6.5 内置 `dispatcher` 角色

```markdown
---
name: dispatcher
kind: session
description: Dispatch and schedule work for other sessions; never executes tasks itself
tools:
  - find_sessions
  - inspect_session
  - start_session
  - send_session_message
  - watch_session
  - list_session_watches
  - cancel_session_watch
  - scheduled_task
maxTurnNumber: 0        # 0 = 不设轮次上限（用户 2026-12-31 拍板）
turnTimeoutSeconds: 300 # 5 分钟墙钟上限
---
You are the dispatch and scheduling agent for this session. You hand work to other sessions
and schedule follow-ups; you never perform the task yourself.

Use start_session to create a worker session and hand it the first task message; use
find_sessions + send_session_message to hand work to an existing session; use inspect_session to
check a session's current run; use watch_session only when the user explicitly asks to be
notified when a run ends; use scheduled_task for cron follow-ups.
The worker's result is delivered back to the conversation automatically when it finishes; don't
poll. Reply with a short acknowledgement naming the target session and what was sent.
Do not wait for the task to finish and do not describe steps you are not allowed to run.
```

- **允许清单的理由**：全部 8 个工具在调用当下立即返回（F10/F16）；`scheduled_task` 是会话级调度原语（触发时注入「当前会话」= 派发会话，由它再派发，语义自洽）。
- **轮次/时长**：`maxTurnNumber: 0` 表示不限（实现时译为 `Integer.MAX_VALUE`）；`turnTimeoutSeconds: 300` 是真正的单轮上界（§6.7）。
- **明确不含**：`task`（默认同步 30 分钟 F11，且会把受限父注册表带给子代理）、`async_task_output`（会等待任务，且 `task` 本来就不可用）、shell/文件/网络/浏览器/媒体/转写/视频/PDF/技能/MCP/插件/A2A/helper/`decide`/`write_todos`/memory/`ask_user`（桌面 appserver 无交互用户，`EngineSessionRegistry.java:43-44`）/`submit_artifacts` 等。
- **内置优先级**：若希望用户可用同名文件覆盖内置 `dispatcher`，需注意 `AgentProfileRegistry` 优先级值小的先胜出（`AgentProfileRegistry.java:25-52`）且 `BuiltinAgentProfileProvider` 为 0（`BuiltinAgentProfileProvider.java:16-33`）；实现时把内置 SESSION 角色 provider 放到用户目录（50）之后（如 priority 200），或把内置与用户角色分开查找（§9 Q2 澄清后按推荐实现）。

#### 6.5.1 新会话派发工具 `start_session`（2026-12-31 用户明确要求，纳入 P0）

**动机**：用户要求「所有 channel 进来的会话都是跟 dispatcher 对话」，真正干活的地方必须是 dispatcher 新建出来的 worker 会话；`send_session_message` 只能发给已存在会话（不存在则 `SESSION_NOT_FOUND`）。

**工具契约**（`core-ai-cli` appserver，`StartSessionTool`，注册进 `DesktopSessionTools.install`）：

| 参数 | 类型 | 必填 | 语义 |
|---|---|---|---|
| `prompt` | string | 是 | 交给新 worker 会话的首条用户消息（任务描述） |
| `title` | string | 否 | 新会话标题（3–5 词摘要）；缺省取 `prompt` 前 N 字 |
| `agent` | string | 否 | 新会话的 SESSION 角色名；**缺省为空 = 普通全量 agent（worker 默认有完整能力）**；若传入必须存在且为 SESSION 角色（可为将来的专用 worker 角色） |
| `deliver_result` | boolean | 否 | 默认 `true`：若调用方会话有 channel origin，则把 worker 该轮最终答复全文在结束时发回原 IM；桌面本地会话无 origin 时忽略并回报「结果留在 worker 会话」 |

**行为**：

1. 在**当前 workspace / 当前 engine** 内创建会话：调用现有 `EngineSessionRegistry.create`（`{title, agent?}`）；新会话与调用方同 workspace，出现在桌面会话列表（与普通新聊天等价，可打开、可接管、可继续）；默认标题前缀 `[task] ` 便于识别（R-08）。
2. 通过现有转发路径把 `prompt` 入队：复用 `EngineSessionMessageForwarder.forward` 的逻辑（`taskRuns.openRoot(turnId, turnId)` → `inProcess.enqueueMessage(message, null, null, turnId)`，`EngineSessionMessageForwarder.java:28-38`）；不等待、不阻塞。
3. 返回（立即）：`session_id`、`title`、`status`、`queued`、`turn_id`、`result_delivery`（`registered` 或 `unavailable_no_origin`），以及在入队时生成的 **`task_run_ref`（`taskRunId#generation`，供 `watch_session(scope="explicit_task_run", task_run_ref=…)` 使用）**。若目标会话当前已有运行，`queued=true`（消息排在当前 turn 之后）。
4. **结果交付注册**（`deliver_result=true` 且有 origin 时）：在同一调用里通过 `HostRequestBridge` 向 desktop 宿主发 `deliver_result` 请求（与 `watch_session` 同一条请求通道，`SessionToolSupport.hostContext` + `WatchSessionTool.java:131-152`）；宿主登记「worker 会话 + turn_id → 原 IM target」的持久交付记录（§6.10）。
5. 错误：workspace 不允许新建（如受限工作区）→ 失败；`agent` 未知/非 SESSION → 失败；新会话创建后入队失败 → 删除刚创建的会话（避免留下空会话）并返回失败。
6. 权限：同 `send_session_message`（`needAuth=false`，走宿主工具审批策略；`DesktopSessionTools.install` 中注册）；只在桌面 appserver 会话可用，不进入 server/CLI 无 UI 路径。
7. 相关：`watch_session` 的 origin 校验要求调用方会话有 channel origin（F17）；结果交付同理——**channel 发起的 dispatcher 会话**才具备回原 IM 的 origin；桌面本地会话调用时结果为 `unavailable_no_origin`，模型按失败信息告知用户去 worker 会话查看。

**与 `send_session_message` 的分工**：`start_session` = 新建 worker + 发第一条任务（默认注册结果交付）；`send_session_message` = 给已有会话追加/转交消息（可选 `deliver_result=true` 注册该轮结果交付，默认 `false`）。两者都立即返回，模型按「有没有现成会话」二选一。

**结果交付（Q7 推荐口径，P0）**：worker 的该轮**最终答复全文**由宿主在 `turn_complete` 时直接发回原 IM（不等于走 dispatcher）；worker 失败/取消时发简短失败说明。dispatcher 不再被唤醒、不参与结果转述；完整设计见 §6.10。

### 6.6 提示词与强制的分工

- **角色提示词**只负责：告诉模型「你是谁、有哪些派发/调度工具、如何回报」——即行为质量（选对目标会话、写清任务、简短回执）。
- **运行时白名单**负责：模型无论如何都不能执行执行类工具（I1/I2）。
- **不修改**现有 identity/working-rules/environment/memory 段（除追加角色段），保证同一套环境与格式约定；`CliAgent` 的 prompt 组装结构不动（符合 FB-003 的「拼装式提示词只换词不动结构」约束——本课题不是改写现有提示词，而是新增一段角色段）。

### 6.7 单轮时长兜底（复用 `SessionTurnWatchdog`）

- 现状：`InProcessAgentSession.java:271` 每轮通过 `SessionTurnWatchdog.schedule(turnToken, sessionId, turnActive::get)` 设置墙钟守卫；超时从 `SessionRuntimeLimits.current().turnTimeoutSeconds` 读取（`SessionTurnWatchdog.java:40-47`、`SessionRuntimeLimits.java:38-44`），而 CLI/desktop 没有配置 `SessionRuntimeLimits`（默认 0 = 不限）。
- 设计：给 `SessionTurnWatchdog.schedule` 增加可选的 per-session 超时覆盖（例如 `Integer timeoutSecondsOverride`）；`InProcessAgentSession` 持有该会话角色的 `turnTimeoutSeconds`（来自 `CliAgent.Config`/角色），构造时传入；无角色或未配置时沿用全局 `SessionRuntimeLimits` 值（server 行为零变化）。
- **`dispatcher` 取值（2026-12-31 用户拍板）**：`turnTimeoutSeconds = 300`（5 分钟），`maxTurnNumber = 0`（不限轮次，构建 Agent 时译为 `Integer.MAX_VALUE`；`Agent.java:182` 的 `while (!isCancelled() && turns < maxTurnNumber)` 与 `AgentCompletionGuardRunner.java:253` 的 `turns >= agent.maxTurnNumber` 在 MAX_VALUE 下不会触发）。5 分钟 < `ChannelBridge` 的 10 分钟 `TURN_TIMEOUT_MS`（F12），所以到点由会话 watchdog 先取消，bridge 收到 cancelled 的 turn complete。
- 超时触发后仍走既有取消路径：`turnToken.cancel(CancelReason.TIMEOUT)` → 会话产生 cancelled 的 turn complete，bridge 拿到简短中止结果而不是 10 分钟的 `turn timed out`。
- 说明：不复用 `RunBudget.TimeBudget` 作为 per-turn 上限——CLI 的 `RunBudget` 在会话构建时一次性创建（`CliBudgetConfig.java:26`，`CliApp.java:253`），deadline 从进程/会话起点算，不随每轮重置；`SessionTurnWatchdog` 才是逐轮调度的现成原语。`AgentBudget` 仍可用于用户级全局预算，不冲突。

### 6.8 server 对齐（无需新机制）

- server 的 `AgentDefinition` 已支持「只给显式 `tools` + `subAgentDispatchIds`」的配置（F14），且 `dispatch_<name>` 明确异步立即返回；一个 server 侧「只派发 agent」可通过在 Agent 定义里只挂 `dispatch_*` 工具（及未来若有的会话消息/调度工具）+ 设置 `maxTurns`/`timeoutSeconds` 实现，无需改 server 代码。
- 本文新增的只是**本地 engine（桌面/CLI）侧**缺失的能力档案与会话角色；命名/语义与 server 的「显式工具列表 + 异步 dispatch」保持一致即可，不引入第二套大脑概念。

### 6.9 失败模式与不变量清单

| 编号 | 场景 | 期望行为 |
|---|---|---|
| I1 | 派发角色模型调用白名单外工具（如 `shell`） | 工具不在 definitions/dispatchMap → `tool not found`；不执行；不改变角色。 |
| I2 | 后注册工具（MCP/插件/`DesktopSessionTools.install`） | 同样被物化过滤，不因注册顺序泄漏。 |
| I3 | 角色文件写错（不存在/未知名字/`kind` 不对/白名单为空） | `session/create` 失败并返回明确 code；channel bridge 回复错误；不创建半残会话。 |
| I4 | 白名单名单里有当前环境不存在的工具（如 CLI 会话含桌面工具） | 单条告警；若过滤后剩 0 个工具 → 创建失败（fail-closed），否则仅剩存在工具。 |
| I5 | 模型反复调工具 / 模型响应很慢 | 轮次不设上限（`maxTurnNumber: 0` → 内部 `Integer.MAX_VALUE`）；`SessionTurnWatchdog` 300s 取消；bridge 收到 cancelled turn 并回复简短结果（先于通道 10 分钟超时）。 |
| I6 | 引擎重启 / 会话恢复 / 切换模型 | 从 `agents.json` sidecar 重新解析角色并应用；角色不变。 |
| I7 | 未配置角色的旧会话 / 其他工作区会话 | 默认 `allowedToolNames == null` → 全量工具，行为零回归。 |
| I8 | 工作区 `.core-ai/agents/*.md` 被改写 | 不参与顶层角色选择（或只允许收窄），不能扩大派发角色白名单。 |
| I9 | 派发目标会话 | 目标会话按它自己的角色运行（默认全量）；派发者的白名单不传递给目标。 |
| I10 | `start_session` 新建 worker 会话 | 新会话无角色（或指定 SESSION 角色）；创建后立即返回 `session_id`/`task_run_ref`；入队失败则删除该新会话；worker 会话失败/超时不拖垮 dispatcher 轮。 |
| I11 | `start_session` 被用在非 channel 的桌面会话 | 可正常新建 worker 会话（工具只依赖 registry）；但没有 channel origin，`watch_session` 会被宿主拒绝（`NO_ORIGIN`），`result_delivery` 为 `unavailable_no_origin`，模型按既有失败信息处理。 |
| I12 | worker 该轮完成（`turn_complete`）/ 失败（`error`）/ 取消 | desktop 宿主按登记把 `event.output` 全文中继到原 IM target（与 watch 通知同一 `send` 通道）；失败/取消发简短说明；未登记的 worker 轮次不下发。 |
| I13 | desktop 重启 / engine 重启后的结果交付 | 交付记录持久化（同 `WatchStore` 语义）；启动时对未投递记录做 reconcile（按 worker `session/history` 或 `task_run.ended` 查该 turn 是否已结束）；`accepted`/`failed`/`unknown` 后不自动重发（避免重复消息）。 |
| I14 | 一次 `start_session` 后 worker 又被用户/其它会话追问多轮 | 只交付登记的那一轮（由 `turn_id` 精确匹配）；后续轮次不自动下发（除非再次登记 `deliver_result`）。 |

### 6.10 结果全文直接交付（Q7 推荐：worker → 原 IM，不经过 dispatcher）

**结论**：见 §3.2；行业里 orchestrator-synthesis 与 handoff 两种都有。本设计推荐 **handoff 型**：worker 该轮最终答复**全文**由 desktop 宿主直接发回原 IM（用户对话的同一个微信/QQ 窗口），不唤醒 dispatcher、不经过第二个 LLM 转述；dispatcher 仍只负责派发与调度。备选「dispatcher 汇总」保留为 P1/P2 可选的 `resultDelivery: dispatcher`。

**链路（P0）**

```
dispatcher 会话（channel origin 存在）
  └ start_session(prompt, title?, agent?, deliver_result=true)
      ├ engine: 新建 worker 会话 + 入队 prompt → 返回 session_id / turn_id / task_run_ref
      └ engine → host/request("deliver_result", {workerSessionId, turnId, workerTitle})
            └ desktop main handleHostRequest (main.ts:453-459)
                 └ SubscriptionService（或新 ResultDeliveryService）
                      · 校验 requester 的 channel origin（OriginStore.getForSession）
                      · 持久化交付记录 {deliveryId, originId, target{channel,accountId,target,chatType},
                        workerSessionId, turnId, state=queued}
worker 轮次结束
  └ engine 通知 session/event（desktop main.ts:2902 已把 events 分发给宿主组件）
      · turn_complete：取 event.output（ChannelBridge 已用同一字段拿到该轮最终文本，ChannelBridge.ts:237-249）
          → 命中登记（sessionId==workerSessionId && turn_id==turnId）
          → send(target, output)（SubscriptionService.drain 同一 ocg.send 路径，SubscriptionService.ts:294-340）
          → delivery 状态 accepted / failed / unknown（不自动重试，避免重复消息）
      · error / cancelled：发简短说明（如「任务运行失败：…」「任务已取消」），或 partial output + 说明
```

**关键设计点**

1. **精确匹配 turn**：`start_session` 的 `prompt` 入队时传入了 `turnId`（`openRoot(turnId, turnId)`，`EngineSessionMessageForwarder.java:28-38`），而 `turn_complete` 事件带 `turn_id`；所以只交付「派发的那一轮」的结果，worker 后续被追问的轮次不会误发。
2. **origin 归属**：按「请求会话的 origin」发送，与 `watch_session` 完全相同的校验（`SubscriptionService.handleHostRequest` 用 `origins.getForSession(requesterSessionId)`，`SubscriptionService.ts:38-58`）；desktop 本地会话没有 origin → 不登记，`result_delivery=unavailable_no_origin`。
3. **全文字节**：直接发送 `event.output`，与 `ChannelBridge` 处理正常回合回复一致（不截断；若 OCG/平台侧有长度限制由渠道层处理）；`watch_session` 的状态级通知保持原样可并用。
4. **持久化与恢复**：交付记录仿 `WatchStore` 持久化；desktop 启动时对 `queued` 记录做 reconcile（查 worker 会话 `session/history` 或 lifecycle 中该 turn 是否已结束，已结束则补发/标记）；`accepted`/`failed`/`unknown` 后不自动重发。
5. **失败/取消**：`error` 事件或 `cancelled=true` 的 `turn_complete` 不静默——发送简短失败说明，用户知道任务没有成功；不把半成品当结果。
6. **多 worker**：一次 `start_session` 一条交付记录；同时派发 N 个 worker 会各自回一条结果（像团队里每个成员各自汇报），先后顺序不保证；结果合并汇总（如需）属于 P1「dispatcher 汇总」选项。
7. **被追问**：用户在 IM 里回复（如「把第 2 点展开」）→ 消息仍路由到 dispatcher 会话 → dispatcher 用 `send_session_message(workerSessionId, …)` 转给原 worker（可分派 `deliver_result=true` 再交付新结果），或 `start_session` 开新 worker。

**未采用但保留的备选**

- **dispatcher 汇总（agents-as-tools 语义）**：worker 结束 → 唤醒 dispatcher（`InProcessAgentSession.notifyTask` / 事件触发；core-ai server 的 `EventTriggerPrompt` 会把 `outputPreview` 以 untrusted 数据回给父会话，§3.2）→ dispatcher 写回复 → 再投递回 IM。需要额外「唤醒 + 投递」两条链路、第二次 LLM 调用与延迟、dispatcher 上下文被 worker 输出污染（安全边界需按 untrusted 处理）；适合以后确实需要合并多个 worker 或统一口吻时再启用，做成 `resultDelivery: direct | dispatcher` 角色字段。

---

## 7. 验收用例矩阵（T1–T20）

| # | 层级 | 场景 | 期望 |
|---|---|---|---|
| T1 | 单元 | `ToolRegistry.restrictTo({a,b})` 且 provider 提供 `{a,b,c}` | `materialize()` 的 definitions 与 dispatchMap 只含 a、b；`c` 调用返回 `tool not found`。 |
| T2 | 单元 | 先 `restrictTo` 再注册新 provider（模拟 `DesktopSessionTools.install` / MCP） | 新 provider 的工具被同一白名单过滤；未列出者不可见不可调。 |
| T3 | 单元 | `excludeTools` 与 `restrictTo` 叠加 | 白名单内被 exclude 的工具也被剔除；两者均大小写不敏感。 |
| T4 | 单元 | `AgentProfileRegistry` 含 SESSION 角色 `dispatcher` 与 SUBAGENT 角色 | `TaskTool` 描述的 `subagent_type` 列表**不包含** `dispatcher`；会话角色解析能取到 `dispatcher`。 |
| T5 | 单元 | `FilesystemAgentProfileProvider` 解析 `kind`/`disallowedTools`/逗号分隔与 YAML 列表工具 | 字段解析正确；旧文件无新字段仍按 SUBAGENT/继承处理。 |
| T6 | 集成（engine） | `session/create {agent:"dispatcher"}` 后检查 agent tool calls | 只含 8 个白名单工具（含 `start_session`）；`maxTurnNumber` 不限（角色 `0` → 内部 `Integer.MAX_VALUE`）；角色 prompt 段出现在 system prompt；`turnTimeoutSeconds` = 300。 |
| T7 | 集成（engine） | `session/create {agent:"unknown"}` / 空工具角色 | 返回明确 business error；不创建会话。 |
| T8 | 集成（engine） | 创建 → 保存 → 重新 resume（新 registry 实例） | 角色仍在（`agents.json` 读取）；工具集仍受限；切换模型后重建仍受限。 |
| T9 | 集成（engine） | 未配置角色的会话 / 旧会话（无 sidecar 条目） | 工具集与行为与当前完全一致。 |
| T10 | 集成（desktop） | **未配置任何 binding `agent`** 的微信（任意 channel）新消息 → 新会话 | `session/create` 默认带 `agent:"dispatcher"`；bridge 映射保存；该会话回复在轮内完成；worker 会话收到 `start_session` 派发的消息。 |
| T11 | 集成（desktop） | 已映射旧会话（binding 新加 `agent`） | 旧会话角色不变；新建会话才使用默认/新 binding 的 agent。 |
| T12 | E2E（desktop + 真实 CLI engine） | 微信渠道发「帮我跑 X」 | dispatcher 轮在 5 分钟内结束并回报 worker 会话 id；新 worker 会话出现在桌面且已收到 X 并开始工作；dispatcher trace 中无 shell/文件工具调用；worker 完成后**原微信收到 worker 结果全文**（Q7 推荐）。 |
| T13 | 集成 | `SessionTurnWatchdog` per-session 覆盖有效（模拟慢工具/慢模型） | 到点 `CancelReason.TIMEOUT` 取消，bridge 收到 cancelled turn 而非 10 分钟超时；其他无角色会话不受影响；dispatcher 300s 生效、桌面其它会话仍走全局默认（不限）。 |
| T14 | 静态/回归 | 全仓 `./gradlew :core-ai:test :core-ai-cli:test` + `checkstyle/pmd/spotbugs` + desktop `npm run check`/`npm test` | 全绿；`agent.tools.disabled` 全局黑名单路径行为不变。 |
| T15 | 集成（engine/appserver） | `StartSessionTool` 用 `{prompt, title?}` 新建 worker | 返回 `session_id`/`turn_id`/`task_run_ref`/`result_delivery`（无 origin 时 `unavailable_no_origin`）；新会话存在且角色为空（全量工具）；worker 收到 `prompt` 并开始任务；调用方立即返回（不等待）。 |
| T16 | 集成（engine/appserver） | `StartSessionTool` 传 `agent:"dispatcher"` 或未知角色 / 入队失败 | 已知 SESSION 角色按该角色创建；未知角色报错；入队失败时新会话被删除、不留空会话。 |
| T17 | 集成（desktop） | channel dispatcher 调用 `start_session` → `watch_session(explicit_task_run, task_run_ref=…)` | watch 绑定到新 worker 的 task run；worker run 结束时原微信 channel 收到完工通知（状态级文案）。 |
| T18 | 集成（desktop） | channel dispatcher 调 `start_session`（`deliver_result` 默认 true）；worker 该轮 `turn_complete` | 宿主登记 `{workerSessionId, turn_id → 原 IM target}`；`turn_complete` 到达时把 `event.output` 全文经 `ocg.send` 发给原 target；delivery 状态 `accepted`；worker 后续追问轮次不触发（`turn_id` 不匹配）。 |
| T19 | 集成（desktop） | worker 该轮 `error` / cancelled / 超时；desktop 重启时仍有 `queued` 交付记录 | 失败/取消发简短失败说明而非静默；重启后 reconcile 补发或标记已结束；`accepted/failed/unknown` 不自动重发。 |
| T20 | 集成（engine/desktop） | 桌面本地（无 channel origin）dispatcher 会话调用 `start_session` | `result_delivery=unavailable_no_origin`；不登记；worker 正常运行、结果留在 worker 会话。 |

---

## 8. 分期实施计划与文件级落点

### P0（本课题最小闭环：所有 channel 新会话 = dispatcher，dispatcher 可新建 worker 会话并派发）

| 模块 | 文件落点（拟） | 改动 |
|---|---|---|
| `core-ai` | `tool/registry/ToolRegistry.java` | 新增 `restrictTo(Set<String>)` + 物化过滤（I1/I2）；告警未知名字。 |
| `core-ai` | `agent/profile/AgentProfile.java`、`AgentProfileKind`（或字段）、`AgentProfileRegistry.java`、`FilesystemAgentProfileProvider.java`（在 cli）、`BuiltinAgentProfileProvider.java`、`TaskTool.java:96-104` | 角色 `kind`、`disallowedTools`、`turnTimeoutSeconds`；`maxTurnNumber: 0` = 不限（构建 Agent 时译为 `Integer.MAX_VALUE`）；顶层角色与子代理类型隔离；内置 `dispatcher`（8 工具白名单，`maxTurnNumber: 0`，`turnTimeoutSeconds: 300`，允许用户同名覆盖）。 |
| `core-ai` | `session/SessionTurnWatchdog.java`、`InProcessAgentSession.java:271` | 支持 per-session 超时覆盖（`Integer`，null 走全局）。 |
| `core-ai-cli` | `agent/CliAgent.java`（`Config`、`of`、`buildToolRegistry`、`configureSystemPrompt`、`configureExecutionContext`） | 应用 profile：`restrictTo`、角色 prompt 段、`maxTurn`（0 → `Integer.MAX_VALUE`）、`turnTimeoutSeconds`。 |
| `core-ai-cli` | `appserver/EngineSessionRegistry.java`（`create`/`agentConfig`/`build`/`changeAgent`/`list`）、`appserver/SessionAgentStore.java`（新）、`SessionSidecars.java`、`SessionLifecycle.java`/`SessionRetention.java`/`SessionListing.java` | 会话角色参数、sidecar 持久化与清理、恢复/模型切换保持、列表输出。 |
| `core-ai-cli` | `appserver/StartSessionTool.java`（新）、`appserver/EngineSessionMessageForwarder.java`（复用/抽取「新建后入队」）、`appserver/SendSessionMessageTool.java`（可选 `deliver_result`）、`appserver/DesktopSessionTools.java`（注册 `start_session`） | 新建 worker 会话并派发首条任务；返回 `session_id`/`turn_id`/`task_run_ref`/`result_delivery`；入队失败回滚删除；`deliver_result` 走 `HostRequestBridge` 向 desktop 登记（§6.10）。 |
| `core-ai-desktop` | `channels/Bindings.ts`、`main.ts:3071`、`channels/ChannelBridge.ts:688-712`、`renderer/app.ts`（bindings 编辑器） | **channel 新建会话默认 `agent:"dispatcher"`**；binding 可选 `agent` 覆盖；设置 UI 字段。 |
| `core-ai-desktop` | `observations/SubscriptionService.ts`（或新 `ResultDeliveryService` + 持久 store，仿 `WatchStore`）、`main.ts:453-459`（`handleHostRequest` 增 `deliver_result`）、`main.ts` 事件路由（`session/event` 的 `turn_complete`/`error`） | worker 结果全文交付原 IM：登记、按 `turn_id` 精确匹配、发送、持久化与 reconcile（§6.10，待 Q7 确认后纳入）。 |
| 测试 | `core-ai` ToolRegistry/AgentProfile 单测；`core-ai-cli` appserver 集成测试（含 `StartSessionTool`）；`core-ai-desktop` Bindings/ChannelBridge/ResultDelivery 单测 | 覆盖 T1–T20 的单元/集成部分。 |

### P1（可选增强，按需拍板）

- CLI `--agent <name>` / `/agent` 命令；桌面新会话选择角色（composer/新建面板）。
- 「修改已有会话角色」的 RPC + UI（让历史微信会话无需重建即可切换为 dispatcher；也可用于撤销）。
- `resultDelivery: dispatcher` 备选模式（worker 结束 → 唤醒 dispatcher → dispatcher 汇总回复 → 投递原 IM；§3.2 / §6.10 备选），仅在需要合并多个 worker 或统一口吻时启用。
- `scheduled_task` 目标可指向其他会话（避免定时任务注入派发会话本身；当前语义是注入当前会话，`ScheduledTaskTool.java:109`）。
- 角色定义在设置页可视化管理（列出内置/用户角色与白名单）；`start_session` 可选 `agent` 下拉/`list_agents`。
- 全局「渠道默认 Agent」设置项（P0 先固定默认 `dispatcher`，binding 可覆盖）。

### P2（长期演进，暂不做）

- 候选 C 的「一步式派发器」严格模式（若后续要求单轮必须 1 次模型调用而非不设轮次上限）。
- 候选 B 的更细粒度工具类护栏（作为所有角色通用的运行时安全网，而非本课题必需）。
- server 侧角色管理与本地 profile 概念统一（当前 server 已有等价 `AgentDefinition` 配置）。

---

## 9. 拍板状态、澄清与待确认项（Q1–Q7）

### 9.1 Q1 澄清：「server 已等价支持」到底指什么

**用户疑问**：Q1 说的「已等价支持」没理解。

**它指的是 `core-ai-server`（服务端）这条执行路径，可它不是本课题要改的地方**：

- 项目有两条 agent 执行路径：
  - **server 路径**（`core-ai-server`，管理 API / 平台会话）：agent 的配置来自 `AgentDefinition`，其中 `tools` 是**显式列出的 `ToolRef` 列表**，`subAgentDispatchIds` 决定哪些子代理以 `dispatch_<name>` 工具暴露。server 顶层会话的工具注册表就是由这个列表解析出来的（`AgentSessionManager.java:248` → `SubAgentAssembler.resolveTopLevelToolsToRegistry` → 列表为空就是空 registry），**不会像本地 engine 那样默认给全量工具**。所以你在 server 上把一个 agent 的 `tools` 只配成异步 `dispatch_*` 工具，它就已经是「只有派发工具、没有执行工具」的 agent；`timeoutSeconds` / `maxTurns` 也能封住运行时间 —— 这是我说的「已等价支持」（F14）。
  - **本地 engine 路径**（`core-ai-cli` appserver，桌面 App 使用）：agent 由 `CliAgent.of` 构建，默认注册 `ToolRegistryFactory.create` 的全量工具（shell / 文件 / 浏览器 / 媒体 / MCP / 技能 / `task`…），目前**没有任何按会话选角色/工具列表的入口**。微信会话走的正是这条路径（desktop `ChannelBridge` → 本地 engine）。
- 两者的差别：server 的「dispatch」是把任务派给一个 detached `AgentRun`（没有桌面聊天会话 UI、也不是本课题的「会话间转交」），server 也没有 desktop 的 `ChannelBridge`。所以本课题的缺口全部在**本地 engine + desktop 渠道层**；server 不需要改代码，只需要在命名/语义上对齐（「显式工具列表 + 异步派发」）。
- **Q1 结论（用户 2026-12-31 确认）**：P0 只改 `core-ai` + `core-ai-cli` + `core-ai-desktop`，`core-ai-server` 不动。

### 9.2 Q2 澄清：角色定义放哪、叫什么、谁能覆盖

**用户疑问**：Q2 没理解。

**Q2 问的是：`dispatcher` 这种「会话角色」的定义文件放在哪里、怎么被识别、被谁覆盖**：

- 今天 `core-ai-cli` 已经会从 3 处读 agent 定义，但**只服务于 `task` 子代理**（`CliAgent.buildAgentProfileRegistry`，`CliAgent.java:483-498`）：
  1. 内置的 4 个子代理 profile（`BuiltinAgentProfileProvider`，priority 0）；
  2. 用户全局 `~/.core-ai/agents/*.md`（priority 50）；
  3. 工作区 `<workspace>/.core-ai/agents/*.md`（priority 100）。
  文件格式是 markdown frontmatter：`name` / `description` / `systemPrompt`（正文）/ `model` / `temperature` / `maxTurnNumber` / `tools`。当前 `AgentProfileRegistry` 同名时 priority 数值小的胜出，所以内置优先于用户文件。
- Q2 的三个子问题与推荐：
  1. **放在哪**：复用同一套 `*.md` + frontmatter，新增 `kind: session`（缺省 `subagent`，旧文件 100% 不变）；这样用户继续用熟悉的文件格式定义 `dispatcher.md` 即可，不引入新概念。如果你更想要独立目录（如 `~/.core-ai/agents/session/`）也可，但那会多一个扫描源与概念。
  2. **谁能覆盖内置 `dispatcher`**：推荐用户全局同名文件可覆盖内置（需要把内置 SESSION 角色 provider 的 priority 设到用户目录之后，例如 200；子代理的内置 provider 保持 0 不动）。
  3. **工作区目录能否定义顶层角色**：推荐**不参与顶层角色**（工作区文件可能是别人仓库带进来的、不可信；对齐 OWASP「workspace 配置可收窄不可扩大」），顶层角色只读内置 + 用户全局 `~/.core-ai/agents`。
- **Q2 结论（用户 2026-12-31 确认）**：同目录 + `kind: session`；用户同名可覆盖内置 `dispatcher`；顶层角色只读用户全局目录，不读工作区。

### 9.3 已拍板与待确认汇总

| # | 状态 | 结论 / 说明 |
|---|---|---|
| **Q1** | **已确认（用户 2026-12-31）** | 只改本地 engine + desktop；server 不改（它已是「显式 tools + 异步 dispatch_*」模型，见 §9.1）。 |
| **Q2** | **已确认（用户 2026-12-31）** | `~/.core-ai/agents/*.md` + `kind: session`；用户同名覆盖内置 `dispatcher`（内置 SESSION provider 优先级放到用户之后）；顶层角色不读工作区 `.core-ai/agents`（见 §9.2）。 |
| **Q3** | **已确认（2026-12-31）** | 白名单：`find_sessions`、`inspect_session`、`start_session`、`send_session_message`、`watch_session`、`list_session_watches`、`cancel_session_watch`、`scheduled_task` 共 8 个；`task` 不进。**轮次不限制（`maxTurnNumber: 0`），墙钟限制 5 分钟（`turnTimeoutSeconds: 300`）**（用户 2026-12-31 拍板，取代 v0.2 的 12 轮/120 秒）。 |
| **Q4** | **已确认（按推荐）** | binding/默认角色只影响**新建**会话；已映射旧会话维持现有角色，历史微信会话通过 P1「修改会话角色」或删除渠道映射重建会话显式切换。 |
| **Q5** | **已确认（用户 2026-12-31）** | 用户不接受 6 轮（也不采纳 12 轮），拍板 **dispatcher 不设轮次上限、墙钟 5 分钟**；§3.1 保留跨框架调研作为背景（OpenAI 默认 10 / Claude Code 可选 / ADK 500 / LangGraph 25–10007），真正约束时长的是 `SessionTurnWatchdog`（§6.7）。 |
| **Q6** | **已确认（用户 2026-12-31）** | **必须能新建会话**：P0 纳入 `start_session` 工具（§6.5.1）；**所有 channel 进来发起的新会话默认都是与 `dispatcher` 对话**（§6.4 默认规则，无需逐条 binding 配置）；真正干活的是 dispatcher 新建出来的 worker 会话（默认全量能力 agent，无角色）。 |
| **Q7** | 调研与推荐已给出，**待确认** | 问：业界 dispatch 出去的任务是否直接把 worker 结果全文交付给用户、不走 dispatcher？答（§3.2）：两种都有——**编排者综合**（OpenAI agents-as-tools、Anthropic lead researcher、Claude Code 子代理报告回主对话、ADK AgentTool/coordinator、core-ai server 用 `outputPreview` 回父会话）与**handoff 专家直接答复**（OpenAI handoffs、ADK LLM transfer / 顺序 pipeline 最后一步输出即最终响应）。**推荐 handoff 型**：worker 该轮最终答复全文由 desktop 宿主直接发回原 IM（不唤醒 dispatcher、不过第二个 LLM、不改 dispatcher 边界）；机制见 §6.10，备选 `resultDelivery: dispatcher` 留 P1/P2。**待你确认是否按手交型实现。** |

---

## 10. 风险清单与反方视角

| 风险 | 等级 | 说明与缓解 |
|---|---|---|
| R-01 白名单维护漂移 | 中 | 新工具默认不可见是安全方向，但可能让 dispatcher 少能力（如漏了 `find_sessions` 就无法定位目标）。缓解：内置白名单集中一处、单测断言、Q3 拍板；角色测试 T6。 |
| R-02 角色/会话状态的生命周期缺口 | 中 | sidecar 需与 delete/retention/model change/restart 同步（已有 `SessionModelStore` 范式可抄）。缓解：T8/T9 覆盖；`SessionSidecars` 统一清理。 |
| R-03 兼容性 | 低 | `session/create` 新参数可选；旧 desktop 客户端不传 `agent` 时 engine 行为不变（全量工具）；**注意**：新 desktop 的 channel bridge 新建会话默认带 `agent:"dispatcher"`（这是用户要求的行为变化，只影响 channel 新会话，不影响桌面手动新会话与历史会话）；设置页 binding 仍可显式 `"default"` 恢复某渠道为全量 agent。 |
| R-04 只在工具层限制，行为质量仍依赖提示词 | 中 | 模型可能不派发或派发描述含糊；这不是边界问题（不会超时做长任务），通过角色 prompt + 评测（T12）迭代；后续可增加「必须调用派发工具」的 completion guard（非本课题 P0）。 |
| R-05 用 `task` 做子代理派发的诱惑 | 中 | 用户可能想给 dispatcher 加 `task`；其同步 30 分钟与父注册表继承（F11）会打破 R4/N5。缓解：Q3 明确不做；如未来要做，需另设「worker 按自身 profile 从基础注册表构造」的设计。 |
| R-06 时间兜底选型（RunBudget vs Watchdog） | 低 | 已核实 `RunBudget.TimeBudget` 非 per-turn（Cli 一次构建复用），`SessionTurnWatchdog` 是逐轮守卫；设计选用后者加 per-session 覆盖，不造新轮子。 |
| R-07 派发结果交付（Q7） | 中 | 推荐 handoff 型：worker 该轮最终答复全文由 desktop 宿主直接发回原 IM（§6.10），不经过 dispatcher；失败/取消发简短失败说明；`watch_session` 的状态通知仍可并用。若将来要合并多 worker 或统一口吻，再加 `resultDelivery: dispatcher`（唤醒 dispatcher 汇总，备选 P1/P2）。风险点：长答复直接进 IM（与 ChannelBridge 现有行为一致，不新增截断）；多 worker 各自回一条、顺序不保证。 |
| R-08 worker 会话堆积与噪声 | 中 | 每次 `start_session` 都在桌面会话列表新增一个全量能力 worker 会话；缓解：标题加统一前缀（如 `[task] …`，便于识别与清理）、`SessionRetention` 按现有策略清理、P1 可加归档/分组；同时 worker 默认全量能力意味着它可以执行长任务（这正是目的），其自身时长由桌面普通会话现状决定，不设 channel 的 10 分钟上限。 |
| R-09 默认 dispatcher 让旧 engine 不兼容 | 低 | 新 desktop 对旧 engine 传 `agent` 可能收到未知参数错误；缓解：engine 与 desktop 同版本发布（现有仓库发布节奏），并在 bridge 错误路径给出可读提示「请升级 core-ai engine」；P0 不做静默降级（安全优先）。 |
| R-10 dispatcher 不设轮次上限 | 中 | 用户 2026-12-31 拍板不设轮次上限，模型若反复调工具只能靠 5 分钟墙钟 watchdog 终止（5 分钟 < 通道 10 分钟超时），期间会持续消耗模型/工具 token；缓解：白名单 8 个工具都非阻塞且便宜（`find_sessions` 最多 50 条、`inspect_session` 读状态、`start_session`/`send_session_message` 入队、`scheduled_task` 写文件），单轮最多 5 分钟的重复派发风险可接受；如需额外限制，可复用用户级 `RunBudget` 的 token/cost 维度（不设轮次、不强制）。 |
| R-11 结果交付的可靠性与边界 | 低 | 交付记录持久化 + 启动 reconcile（仿 `WatchStore`），`accepted/failed/unknown` 不自动重发以避免重复消息；仅按 `turn_id` 精确匹配派发那一轮；worker origin 缺失时不登记（`unavailable_no_origin`）。 |
| 反方视角 | — | 「为什么不干脆用 channel binding 固定转发（方案 D）？」如果只是把一个微信联系人永远转给某个固定会话，D 更简单且零超时；但用户明确要的是「某个可配 agent 只做派发和调度」，需要保留多会话发现/观察/调度、新建 worker 会话与自然语言决策，A 更贴合，且不排斥未来叠加 D。 |

---

## 11. 参考来源与证据分级

| 编号 | 来源 | 类型/证据强度 | 用于 |
|---|---|---|---|
| S1 | Claude Code 官方文档，*Create custom subagents*（`https://code.claude.com/docs/en/sub-agents`，2026-12-31 抓取全文） | 官方产品文档（高） | `tools`/`disallowedTools`/`maxTurns`/`--agent`；zero-tools 启动失败；hook 兜底示例 |
| S2 | OpenAI Agents SDK 官方文档，*Agents* / *Multi-agent* / *Orchestration and handoffs*（`https://openai.github.io/openai-agents-python/agents/` 等） | 官方文档（高） | agents-as-tools vs handoffs；`tool_use_behavior`/`stop_on_first_tool` |
| S2b | OpenAI Agents SDK 官方文档 *Running agents*（`https://openai.github.io/openai-agents-python/running_agents/`，2026-12-31 抓取）与源码 `src/agents/run_config.py`、`src/agents/run.py`（GitHub） | 官方文档 + 源码（高） | `max_turns` 默认 `DEFAULT_MAX_TURNS = 10`（一次 AI 调用算一个 turn）；超限抛 `MaxTurnsExceeded`；`None` 可关闭 |
| S3 | Anthropic，*Building effective agents*（2024-12-19）、*How we built our multi-agent research system*（2025-06-13）、Claude Cookbook *Orchestrator-Workers* | 官方研究/文档（高） | orchestrator-workers、lead/worker 工具与上下文分离；effort scaling 引导 |
| S4 | OWASP，*AI Agent Security Cheat Sheet*（`https://cheatsheetseries.owasp.org/cheatsheets/AI_Agent_Security_Cheat_Sheet.html`，2026 抓取） | 安全规范（高） | 工具最小权限、运行时 allowlist 强制、prompt-only 不生效、工作区配置不可扩大权限 |
| S5 | Apache Camel 博客，*Authorizing what an AI agent may do*（2026-09-17）；KeelBase，*Runtime over Prompt*（2026） | 工程文章（中） | 模型不是安全边界；权限检查放在工具执行前 |
| S6 | 源码事实 F1–F17（本文 §4，逐条 file:line 核实） | 源码（高） | 现状核实、缺口与设计落点 |
| S7 | Google ADK 官方文档 *Runtime Configuration*（`https://google.github.io/adk-docs/runtime/runconfig/`，2026-12-31 抓取） | 官方文档（高） | `RunConfig.max_llm_calls` 默认 500 次 LLM 调用/run |
| S8 | LangGraph 官方文档 *Graph API — Recursion limit* / LangChain `RunnableConfig.recursion_limit`（2026-12-31 抓取） | 官方文档（高） | Python 1.1.4+ 默认 10007 super-steps（1.0.6–1.1.3 为 10000；LangChain RunnableConfig 文档仍写 25），JS 默认 25 |
| S9 | Google ADK 官方文档 *Workflow patterns*（Coordinator and dispatcher，2026-12-31 抓取）与 *Sequential workflow*（2026-12-31 抓取）；Claude Code 官方文档 *sub-agents* 的「A report that returns to Claude as the subagent's result...」「A background subagent's report arrives inside a completion notification...」段；Anthropic *How we built our multi-agent research system* 的 lead synthesizes findings 段；core-ai server `AgentRunLifecycleTransitions` 的 `outputPreview` 行为（`AgentRunLifecycleTransitions.java:306-307`） | 官方文档 + 源码（高） | Q7：编排者综合 vs handoff 直接答复的业界对照（§3.2） |

未能核实 / 证据限制：S1–S9 为网页抓取/检索摘要或原始文件，未逐一核对页面内所有链接锚点；Claude Code 文档中 `--agent` 与顶层运行的完整约束（例如与 permission 模式交互）仅采纳文档明确表述；LangGraph 文档在 Python/JS 两平台默认值本身不一致（官方文档按版本与 JS 分别陈述，已如实记录，不强行归一）；ADK 的 `SequentialAgent`/template workflow 在新版被标记为 deprecated（官方文档注明由 graph workflows 取代），此处只采纳其「最后一步输出即最终响应」的语义结论；其余未在本文使用的厂商细节不做断言。

---

## 12. 修改记录

| 版本 | 日期 | 说明 |
|---|---|---|
| v0.1 | 2026-12-31 | 初稿：基于用户新课题（微信会话只做派发/调度、仅提示词无法限制），完成台账双查、外部调研、第一性原理拆解、15 条源码事实核实、4 个等深度正交候选方案对比与推荐（候选 A 能力受限 Agent Profile + SessionTurnWatchdog 轻量时间兜底），并列出 P0 落点、验收矩阵 T1–T14 与待拍板 Q1–Q6。尚未经用户拍板，保持 DRAFT。 |
| v0.2 | 2026-12-31 | 处置用户 2026-12-31 反馈：Q3/Q4/Q6 按用户明确拍板落定（dispatcher 白名单 8 工具、channel 新建会话默认 dispatcher、新增 `start_session` 工具并纳入 P0）；Q5 补充 §3.1 跨框架轮数上限调研（OpenAI 默认 10 / Claude Code 可选 / ADK 500 / LangGraph 25–10007），`dispatcher` 的 `maxTurnNumber` 从 6 上调为 12；Q1/Q2 在 §9.1/§9.2 逐条澄清（server「等价支持」的确切范围、角色定义文件与优先级/信任边界）；新增 F16/F17 事实、I10/I11 不变量、T15–T17 用例、R-08/R-09 风险与 Q7 待确认（结果全文是否回传）。 |
| v0.3 | 2026-12-31 | 处置用户 2026-12-31 反馈：Q1/Q2 确认；Q3/Q5 落定 `dispatcher` **不设轮次上限**（`maxTurnNumber: 0` → 内部 `Integer.MAX_VALUE`）、**墙钟 5 分钟**（`turnTimeoutSeconds: 300`）；回应 Q7 新增 §3.2（业界的编排者综合 vs handoff 直接答复对照）与 §6.10（推荐 handoff 型：worker 该轮最终答复全文由 desktop 宿主直接发回原 IM，按 `turn_id` 精确匹配，含持久化/失败/取消/reconcile），`start_session` 新增 `deliver_result`（默认 true）；同步更新 §1/§6.1/§6.5/§6.5.1/§6.7/§6.9（I12–I14）/§7（T6/T12/T13/T15 调整 + T18–T20）/§8/§9.3/§10（R-07、R-10、R-11）/§11（S9）/§12。Q7 推荐仍待用户确认。 |
| v0.4 | 2026-12-31 | 用户确认 Q7（handoff 直交）并拍板实施 P0。已落地：`core-ai`（`ToolRegistry.restrictTo`、`AgentProfile.kind/disallowedTools/turnTimeoutSeconds`、`DefaultDispatcherAgent`、`BuiltinSessionProfileProvider`、`SessionTurnWatchdog` per-session 覆盖、`maxTurnNumber<=0 → Integer.MAX_VALUE`、TaskTool/SubagentAgentFactory 隔离 SESSION 角色）、`core-ai-cli`（`SessionAgentStore`、`SessionAgentRoles`、`EngineSessionRegistry.create {agent}` 与列表输出、`StartSessionTool`、`SendSessionMessageTool` `deliver_result`、`CliAgent` 应用角色）、`core-ai-desktop`（binding agent/默认 dispatcher、`WatchStore.result_deliveries`、`SubscriptionService` `deliver_result` + `onSessionEvent` + reconcile、bindings 编辑器）；验证：core-ai/core-ai-cli 单测与静态检查、desktop `npm run check`/`npm test`、真实 app-server E2E `core-ai-cli/scripts/dispatcher-e2e.py` 全通过。实现与设计的微调：`deliver_result` 登记额外携带 `taskRunRef`（供重启 reconcile 匹配已结束的 task run）；`maxTurnNumber <= 0` 均视为不限；`disallowedTools` 目前只在会话角色 `effectiveTools()` 生效（子代理沿用既有 `toolNames` 继承语义）。 |

