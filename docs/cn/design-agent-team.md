# Core-AI Agent Team 特性技术设计

## 文档信息

| 字段 | 内容 |
|---|---|
| 文档版本 | v0.3 |
| 创建日期 | 2026-12-09（v0.3 修订：2026-12-10） |
| 状态 | DRAFT v0.3（D1–D8 与 D9-B′ 用户已于 2026-12-09 拍板，见 §10.1 / §10.4；D3 改为一等公民事件、D10–D12 与 §10.3 replan 要求、§11.1 三次评审意见 R-13–R-19 已于本版 v0.3 全部落地，并新增 D13–D17 待用户拍板；等待主 agent 复核与用户最终确认，确认前保持 `DRAFT` 不进入实现） |
| 作者 | core-ai 架构师 |
| 适用模块 | `core-ai`、`core-ai-api`、`core-ai-server`、`core-ai-server-db-migration`、`core-ai-cli`、`core-ai-frontend` |
| 关联设计 | [design-subagent-model-selection.md](design-subagent-model-selection.md)、[design-agent-async-wait-barrier.md](design-agent-async-wait-barrier.md)、[design-agent-mid-turn-steering.md](design-agent-mid-turn-steering.md)、[design-a2a-remote-agent-tool.md](design-a2a-remote-agent-tool.md)、[design-session-transcript.md](design-session-transcript.md)、[design-agent-evaluation.md](design-agent-evaluation.md)、[design-decision-multimodal-input.md](design-decision-multimodal-input.md)；关联调研：[analysis-deepseek-super-agent-vs-core-ai.md](analysis-deepseek-super-agent-vs-core-ai.md)（§1.5 实测基线来源） |
| 排版约定 | 全文中文引用统一使用「」；代码与结构示例中的字符串字面量以单引号表示，实际线上 JSON 传输遵守 RFC 8259 标准 |

> 一句话架构立场：**将 Agent Team 收敛为「受控的中心化咨询（Consultation）+ 跨 Turn 持久化审批、带权限边界与产物可验证性的确定性计划执行器（Plan Executor）」。按用户拍板（§10.1 D6、§10.2 D3 改、§10.4 D9-B′），P0 基于 `ai.core.workflow.engine` 纯核与新增一等公民事件（`EventType.TEAM_CONSULTATION`、`EventType.TEAM_PLAN`）交付「团队配置 + 咨询检测/SSE + 正文白名单 `@handle` + 单层顺序 Plan 提案审批执行（含步骤授权边界、Step Artifact 可读性校验、退回重规划与 `STALE` 失效传播、崩溃 `INTERRUPTED` 及非阻塞验收对照清单）」；P1 在同一 `TeamPlanExecutor` 上解锁「并发波次（`parallel_group`）+ 显式 `depends_on` DAG + 写冲突约束」与离线对照评测，坚决不做无边界自由群聊、无权限收窄的执行委派与失控并发写入。**

---

## 用户需求原文与需求编号

### 用户需求原文

> 为core-ai增加agent team特性，用户可以组织agent team，但是每个team有一个commander/route agent，其它的agent我们称之为specialist agent，route agent在consult一个specialist agent的时候系统要能监测到，sse事件要能发出来，在正文提到specialist agent的时候也要能检测到，然后显示@specialist agent（这个可能通过提示词做），route agent会根据用户的query去咨询specialist agent，如果用户approved一个提案，route agent会按plan去交给specialist agent去做，route agent出的plan如果用户同意，则按顺序或者并发或者依赖关系执行。

术语统一：用户原文将 `commander` 与 `route agent` 视为同一角色，本文统一称为 **Commander**（同义 `route agent`）；团队中的专业成员统一称为 **Specialist**（同义 `specialist agent`）。

### 需求编号（R1–R9）

| 编号 | 需求描述 | 性质 | 设计落点 |
|---|---|---|---|
| R1 | 用户可以组织并配置 Agent Team（包含 1 个 Commander 与若干 Specialist） | 原始需求 | §4.1、§4.3、§6.3 |
| R2 | Commander 可根据用户 query 主动咨询（consult）一个或多个 Specialist | 原始需求 | §4.2、§5.1 |
| R3 | 系统必须能够可靠监测到 Commander 正在咨询 Specialist，并向客户端发出 SSE 事件 | 原始需求 | §4.4、§5.1 |
| R4 | 当 Commander 在回复正文中提及 Specialist 时，系统能够检测并在 UI 中展示为 `@specialist` 形式 | 原始需求 | §5.2、§7.2 |
| R5 | Commander 可向用户提出执行提案 / 计划（Plan），由用户显式审批（Approve / Reject） | 原始需求 | §5.3 |
| R6 | 用户同意 Plan 后，系统按 Plan 将子任务交给对应 Specialist 执行 | 原始需求 | §5.3、§5.4 |
| R7 | Plan 执行支持顺序（Sequential）、并发（Parallel）与依赖关系（DAG Dependencies） | 原始需求 | §5.3、§5.4 |
| R8 | 与现有 `core-ai` 运行时、会话重建、多端渲染、预算、追踪及 `core-ng` 约束保持兼容，不破坏老客户端 | 架构约束 | §3、§6、§7 |
| R9 | 必须可观测、成本可控、具备失败保护与离线对照评测基线，防止多 Agent 失控 | 工程约束 | §5.5、§8、§9 |

---

## §1 业界与学术现状

本节先完成外部调研（共检索并整理 18 项外部来源，覆盖产品与框架编排、学术研究与经典理论、工程事故与运维实践），另单列 1 项**本仓已完成的内部对照调研基线**（§1.5 DeepSeek Super-agent，含等负载实测读数）。所有结论均标注来源类型与证据强度，**预印本与厂商博客不作为定论**。

### 1.1 业界产品与框架编排调研

| 编号 | 名称与 URL | 类型 | 解决的核心问题 | 核心机制（一句话） | 已知失效模式 | 对本项目的借鉴与规避 |
|---|---|---|---|---|---|---|
| S1 | Anthropic Multi-Agent Research System (`https://www.anthropic.com/engineering`) | 厂商博客（证据强度：中，含内部量化基线） | 开放式深度调研中单上下文窗口不足与串行检索慢 | 采用 Orchestrator-Worker 模式：强模型 Lead Agent 规划分解并并发派发廉价模型 Subagent，子代理独立窗口检索并压缩摘要回传 | Token 消耗达普通对话 **15 倍**（单 Agent 为 4 倍）；无努力度缩放规则时会为简单问题过度派发子代理；同步等待拖尾延迟 | **借鉴**：异构模型分层（Commander 强模型、Specialist 按需选模）、子代理压缩返回、提示词写明复杂度缩放规则；**规避**：无上限并发派发与简单问题强行启团 |
| S2 | Anthropic Building Effective Agents (`https://www.anthropic.com/research/building-effective-agents`) | 厂商博客（证据强度：中） | 区分何时该用确定性工作流、何时该用自主 Agent | 归纳 Routing、Parallelization、Orchestrator-Workers、Evaluator-Optimizer 等组合模式，强调从最简可工作形态起步 | 过度引入多 Agent 抽象导致调试困难、延迟翻倍、指令漂移 | **借鉴**：咨询阶段动态路由、Plan 批准后转入确定性编排执行，不把所有控制流都交给自由对话 |
| S3 | OpenAI Agents SDK (`https://openai.github.io/openai-agents-python/`) | 开源文档（证据强度：中） | 区分「控制权移交」与「后台能力委托」两种协作语义 | 同时提供 **Handoffs**（`transfer_to_<agent>` 移交对话主控权，支持 `inputFilter` 和 `onHandoff` 回调）与 **Agents as Tools**（`agent.as_tool()` 保持主控权） | Handoff 链过长会丢失主上下文与用户全局意图；缺乏原生 DAG 并行调度原语 | **借鉴**：本需求中 Commander 必须始终掌握汇总与提案权，因此应采用 **Agents as Tools（受控咨询/委托）**，P0 不做 Handoff 交权 |
| S4 | LangGraph Supervisor (`https://github.com/langchain-ai/langgraph-supervisor-py`) | 开源文档（证据强度：中） | 有状态图上的层级监督与路由 | 以显式 StateGraph 管理中心 Supervisor 节点，现代推荐通过 tool-calling 将子代理封装为工具或触发状态转换 | 状态全量传递易造成上下文膨胀；无递归上限时 Supervisor 与 Worker 间可能来回踢皮球 | **借鉴**：把中心路由与执行状态显式建模，显式设置递归/步骤上限；**规避**：把全部历史消息无过滤塞进每个 Specialist |
| S5 | CrewAI Hierarchical Process (`https://docs.crewai.com`) | 开源文档与社区实测（证据强度：低-中） | 角色化团队的自动经理委派与复核 | 设 `Process.hierarchical` 与 `manager_llm` / `manager_agent`，底层将 Worker 封装为经理可调用的工具，循环委派并验证结果 | 官方与社区均暴露多个坑点：给 `manager_agent` 直接配工具易引发循环与语法失败；经理与成员反复「打回润色」造成高延迟、Token 膨胀与无限委派循环；底层包装黑盒难排障 | **借鉴**：Commander 聚焦路由/规划/汇总；**规避**：黑盒委派、无硬上限的「经理打回重试」循环 |
| S6 | Microsoft AutoGen / Magentic-One (`https://arxiv.org/abs/2411.04468`；`https://microsoft.github.io/autogen/`) | 预印本 + 开源文档（证据强度：中，含公开基准） | 开放式复杂多步任务中如何追踪进度并从卡死中恢复 | Orchestrator 维护双账本：**外循环 Task Ledger**（事实/假设/高层计划）与 **内循环 Progress Ledger**（每步自检是否停滞并决定下一 Specialist），停滞计数超限则重规划 | 多轮 Ledger 反思本身消耗大量 LLM 调用；长任务中若停滞判定失准仍会空转 | **借鉴**：把「Plan（高层计划）」与「Step Progress（步骤进度）」分离建模；**规避**：每步都做高成本 LLM 级自反思，P1 优先用确定性状态机推进已批准 Plan |
| S7 | Microsoft Agent Framework (`https://learn.microsoft.com/`) | 官方文档（证据强度：中） | 将研究期多 Agent 模式演进为企业生产运行时 | 融合 AutoGen 编排模式与 Semantic Kernel 的会话状态、强类型契约、遥测、审批拦截与显式 DAG/并发工作流 | 框架抽象层级较重，学习与集成成本高 | **借鉴**：显式执行图（DAG）、强类型契约、可拦截审批点与原生遥测，均需内建到运行时而非全靠 Prompt |
| S8 | Google ADK Multi-Agent (`https://google.github.io/adk-docs/`) | 开源文档（证据强度：中） | 平衡 LLM 灵活性与工业流水线可预测性 | 明确二分 **LLM Agent（非确定性推理）** 与 **Workflow Agents（`SequentialAgent`、`ParallelAgent`、`LoopAgent`，确定性编排）**，通过共享 Session State 的 `output_key` 传递数据 | 纯动态 Coordinator 路由容易在专家间「踢皮球」；并发分支共享 Session State 若未隔离 `output_key` 会互相覆盖 | **借鉴**：高度契合本项目——**咨询期用 LLM Commander 动态决策，Plan 批准后用确定性编排器按 DAG 调度 Specialist，以显式 step artifact key 传递上下游数据** |
| S9 | AWS Bedrock Multi-Agent Collaboration (`https://docs.aws.amazon.com/`) | 厂商文档（证据强度：中） | 降低简单请求在中心编排器上的额外延迟 | 提供 `SUPERVISOR`（全量分解规划）与 `SUPERVISOR_ROUTER`（简单单域请求直连专家降延迟，复杂请求再回退全量编排）双模式；强制绑定协作者固定 Alias 版本 | 依赖高质量专家描述，描述重叠时路由抖动；多跳上下文压缩可能丢细节 | **借鉴**：区分轻量咨询与复杂 Plan 执行，并要求 Team 绑定 Specialist 的已发布快照/明确能力边界 |
| S10 | Claude Code Subagents & Agent Teams (`https://docs.anthropic.com` / Claude Code 官方文档) | 官方文档（证据强度：中） | 区分轻量隔离委派与全量并行协作的适用边界 | **Subagents** 为层级单向汇报、独立窗口只返摘要；**Agent Teams**（实验性，默认关闭）启用多个完整实例 + 共享任务列表 + 成员直连通信 | 官方明确警告 Agent Teams Token 消耗成倍飙升且协调开销大，**顺序强依赖任务与修改同一文件的任务严禁用 Agent Teams** | **借鉴**：默认关闭对等自由群聊，P0–P1 坚持中心化分层；只有可并行/独立职责任务才启用多专家并发 |
| S11 | DeepSeek Harness 团队《Super-agent 设计探索：迈向更自主的 Agent 系统》+ `deepseek-ai/dsh-superagent-prototype`（`https://blog.eimoon.com/p/deepseek-super-agent-design/`，2026-10-31，MIT 研究原型） | 厂商架构文章 + 开源原型（证据强度：中低——合成负载、5 次运行、时长按 1/4 缩放；**本仓已做过专项对照调研**：`analysis-deepseek-super-agent-vs-core-ai.md`） | 常驻 agent 的「连续」与「高效」：Router 如何在不牺牲自身上下文的前提下把工作交给 Worker，并让多个任务并行推进 | Router/Worker 双层 + Thread 订阅直通 + Trigger/Eval/`Mandate` 授权模型：Router 只做分派与汇总，Worker 独立上下文执行，已归属 Worker 的 Thread 后续事件由程序直接投递、不再经过 Router | Router 单点故障（会话挂了全渠道停）、每条消息都要过一次模型、实测 token 成本为单会话的 **2–4 倍**；**核心负结果：让模型临场决定分不分工不可靠——中性提示下 5 次运行一次都没有委派** | **借鉴**：① 咨询必须做成系统级专用工具（D2），不能靠提示词自律——S11 是对此最直接的实证支撑；② Worker 独立上下文 + Router 侧预留预算，与 §5.5 预留金模型同构；③「已归属任务交给确定性执行器、不再回到 Router 决策」对应本设计「Plan 批准后由 `TeamPlanExecutor` 调度，Commander 不再逐 step 决策」。**规避**：不引入全局 LLM Router 单点、不做无授权（Mandate）的自动接活。**差异（有意为之）**：S11 的 Worker 通过 Thread 订阅长期存活并接收后续事件，本设计 Specialist 每次咨询都是全新实例、无订阅——以牺牲跨任务上下文延续换取可审计与费用可控，见 §1.5 |

### 1.2 学术研究与经典理论调研

| 编号 | 论文 / 文献与 URL | 类型与 Venue/年份 | 解决的核心问题 | 核心机制（一句话） | 已知失效模式 | 对本项目的借鉴与规避 |
|---|---|---|---|---|---|---|
| A1 | Cemri, Stoica et al., Why Do Multi-Agent LLM Systems Fail? (`https://arxiv.org/abs/2503.13657`) | 同行评审论文（**NeurIPS 2025**；证据强度：**高**） | 系统性揭示多 Agent LLM 系统高失败率的根因 | 基于 7 个主流框架的 1,600+ 条轨迹构建 **MAST 失效分类法**（14 种模式，3 大类：系统设计缺陷、Agent 间错位、任务验证缺失，人工标注一致性 Kappa = 0.88） | 主流开源多 Agent 框架实测失败率高达 **41%–86%**；仅靠简单 Prompt 调优无法根治跨 Agent 误解、上下文漂移与缺乏验证的问题 | **借鉴**：设计中必须显式建设「任务验证与验收标准」和「结构化契约传递」；**规避**：把 Team 当作纯提示词工程 |
| A2 | Kim, Liu et al. (Google Research / DeepMind / MIT), Towards a Science of Scaling Agent Systems (`https://arxiv.org/abs/2512.08296`) | 预印本 / 关联期刊研究（2025–2026；证据强度：**中高**，受控等算力实验） | 量化比较单 Agent 与四种多 Agent 拓扑在等算力下的伸缩规律 | 统一提示词、工具与固定 Token 预算，跨多个基准评测 SAS 与 Independent / Centralized / Decentralized / Hybrid 四种 MAS | **三大硬约束发现**：① 强顺序规划任务上多 Agent 性能反而**暴跌 39%–70%**；② 单 Agent 基线能力越过约 **45%** 阈值后多 Agent 收益递减甚至转负；③ 缺乏中心校验的独立多 Agent 会严重放大错误级联，重工具任务通信开销吞噬预算 | **借鉴**：仅对可并行/可分解任务启用多专家执行，必须坚持**中心化校验（Centralized）**；离线评测必须采用**等 Token 预算对照** |
| A3 | Wang et al., Mixture-of-Agents Enhances Large Language Model Capabilities (`https://arxiv.org/abs/2406.04692`) | 同行评审论文（**ICLR 2025**；证据强度：**高**） | 利用多模型协作提升回答质量 | 分层架构：每层多个提议模型生成答案，下一层聚合模型参考前层全部输出综合精炼 | 延迟按层数线性叠加，Token 成本随每层宽度倍增；在单步事实或强工具交互任务中收益有限 | **借鉴**：Commander 综合多 Specialist 咨询意见时，可吸收「独立视角 + 顶层综合」思想，但层数应严格收敛（P0 仅 1 层咨询） |
| A4 | Ong et al., RouteLLM: Learning to Route LLMs with Preference Data (`https://arxiv.org/abs/2406.18665`) | 同行评审论文（**ICLR 2025**；证据强度：**高**） | 在不显著掉点的前提下通过动态路由降低推理成本 | 基于人类偏好数据训练轻量路由器，在弱/廉价模型与强/昂贵模型间动态路由，最高可降本 35%–85% 并保留约 95% 强模型表现 | 路由分类器本身存在误判风险（错把难题派给弱模型）及领域漂移 | **借鉴**：将「模型成本分层路由」与「团队角色编排」解耦——如果只是为了省钱选模型，路由模型即可，不必重造 Team |
| A5 | Reid G. Smith, The Contract Net Protocol (`IEEE Transactions on Computers`, 1980)；H. Penny Nii, Blackboard Systems (`AI Magazine`, 1986)；Kephart & Chess, MAPE-K (`IEEE Computer`, 2003) | 经典同行评审文献（1980 / 1986 / 2003；证据强度：**高**） | 分布式 AI 与自治系统的任务分配、共享知识协作与闭环控制 | **Contract Net**：管理者招标-承包者投标契约分配；**Blackboard**：独立知识源读写共享黑板；**MAPE-K**：监控-分析-规划-执行闭环依托共享知识 | Contract Net 谈判通信开销高；Blackboard 缺乏集中控制易陷入写冲突与收敛慢 | **借鉴**：采纳 Contract Net 的「明确任务契约与验收条件」与 MAPE-K 的「规划-执行闭环」，避免自由竞标通信与无序黑板多写 |

### 1.3 工程事故与运维反方实践

| 编号 | 案例 / 报告与 URL | 类型 | 触发机制 | 事故后果与失效模式 | 对本项目的直接约束 |
|---|---|---|---|---|---|
| E1 | Cognition AI (Walden Yan), Dont Build Multi-Agents & 后续澄清 (`https://www.cognition.ai/blog`) | 工程博客（证据强度：中，来自 Devin 生产经验） | 多个并行写入型子 Agent 各自基于残缺摘要做隐式架构决策（「传话游戏」问题） | 生成代码风格、接口与假设互相冲突，集成灾难；上下文未压缩线性膨胀。作者后续修正立场：**「多 Agent 协作调研/规划有效，但实际写操作应尽量保持单线程或严控文件边界」** | 严禁在缺乏冲突隔离下让多个 Specialist 并发写同一共享可变状态（同一代码文件/同一数据记录）；咨询阶段默认只读，执行阶段需显式拆分边界 |
| E2 | 生产级四 Agent A2A 市场调研链路 4.7 万美元死循环事故（2025 底–2026 多篇工程复盘，如 dev.to / GitHub postmortem） | 工程复盘（证据强度：低-中，属公开复盘案例，具体金额为转述报道） | `Analyzer` 与 `Verifier` 通过 A2A 互相提出模糊修改建议，既无明确批准也无结构化拒绝，持续运行 264 小时（11 天） | 传统监控全绿（HTTP 200、无异常堆栈），系统「运维成功但语义死循环」，叠加完整历史重传导致二次方 Token 增长，账单飙升后才被云费用告警拦截 | ① 禁止无上限的对等互审循环（P0 `maxDepth = 1`）；② 必须设置全局 `RunBudget` + 单步硬上限 + 重复指纹熔断；③ 跨步骤传递摘要而非完整历史雪球 |

### 1.4 反方证据汇总：什么情况下**不该**用 Agent Team

综合 A1（NeurIPS 2025 MAST）、A2（Kim et al. 2025）、S1（Anthropic 15x Token）、S10（Claude Code 官方警告）与 E1/E2，**以下五类场景使用 Agent Team 反而显著劣于单 Agent**：

1. **紧密耦合的顺序推理/编辑任务**：如单模块深度调试、连续重构同一组文件。A2 实测在强顺序规划任务上多 Agent 性能下降 39%–70%，E1 指出并行写入必然产生隐式假设冲突。
2. **等预算下已达基线能力上限的常规任务**：当单个强模型配合合理提示词、技能与工具在 1–3 轮内即可完成时（A2 的约 45% 饱和阈值规律），引入 Commander + Specialist 只会增加 2×–15× Token 成本与多跳延迟。
3. **重高频工具调用的探索任务**：每次跨 Agent 传递都会损失细粒度工具上下文（文件行号、报错栈、中间状态），迫使下游 Specialist 重复读取相同资源，通信与重读开销直接吞噬预算（A2）。
4. **对延迟敏感的实时交互查询**：单次查询走「Commander 解析 → Specialist 推理 → Commander 汇总」至少增加 2 次完整 LLM 首字延迟（TTFT）与串行生成时间。
5. **缺乏客观验证标准的开放式闲聊/头脑风暴**：多 Agent 角色扮演容易互相附和或无限润色（S5、E2），既难评估增益又易放大幻觉。

### 1.5 内部调研基线：DeepSeek Super-agent 实测读数（S11）

> **修订说明**：本节已由作者在 v0.2 对照 `analysis-deepseek-super-agent-vs-core-ai.md` 原文复核并重写。

本仓 2026-11-02 已完成对 DeepSeek Harness 团队 Super-agent 架构与原型 `dsh-superagent-prototype` 的对照分析（`analysis-deepseek-super-agent-vs-core-ai.md`）。该报告的独特价值在于它给出了**同一合成负载下、含对照组的分派可靠性与成本实测读数**（引自原文 §2.4）：

| 方案 | 完成时间 p50 | 完成时间 p95 | 读缓存 token / 次 |
|---|---:|---:|---:|
| Super-agent（Router/Worker 双层 + 订阅直通） | 12.4 min | 15.7 min | 23.2 M |
| Super-agent（去掉订阅直通） | 12.6 min | 15.5 min | 31.8 M |
| 单 Session + Subagent（中性提示，类比现状 `TaskTool`） | 20.4 min | 29.5 min | 6.1 M |
| 单 Session + Subagent（提示词优先委派） | 13.8 min | 29.0 min | 10.8 M |

**实验边界（引用上述数字时不可脱离）**：合成负载约 300 条消息/次（含约 20 条工作请求），编码类任务用「只消耗时间的占位工具」模拟，每方案跑 5 次，消息到达间隔与工作时长按 1/4 缩放而模型调用时长未缩放。因此这组读数**只反映调度形状与并发隔离效应，不衡量代码质量，也不能直接等同于生产环境收益**。

对本设计的三条直接校准：

1. **分工触发必须沉入系统契约，不能寄希望于模型临场自律**：在中性提示下，单 Session + Subagent 跑了 5 次**一次都没有触发委派**，导致任务被新到达消息反复打断、p95 拖到 29.5 min；即便加上强引导提示词仍有长尾。这直接佐证了 D2 选择专用工具 `consult_specialist` 与显式系统监测机制的必要性。
2. **明确「成本换稳定性」的量化警戒线**：双层架构将 p50 从 20.4 min 降至 12.4 min（约 −39%），但代价是读缓存 token 从 6.1 M 升至 23.2 M（约 **3.8×**）。这为 §5.5-4 的硬准入阈值「Token 成本倍率 ≤ 4×」提供了实证锚点——超出 4× 说明编排开销已失控。
3. **减少编排者反复重读上下文是控本关键**：关闭订阅直通后，p50 几乎不变（12.4→12.6 min），但 Router 侧读缓存 token 暴涨 37%（23.2→31.8 M）。对应到本设计，Plan 获批后直接交由确定性 `TeamPlanExecutor` 逐波次/逐步推进，**Commander 不在每步之间反复重读上下文重新决策**，以更低实现成本取得同类控本收益。

**有意不采纳的设计取舍**：本设计不引入全局 LLM Router 单点、不隐藏一等公民 `Session`、也不做 Thread 订阅式长驻后台事件监听；在 Specialist 会话模型上按 D10（推荐 A）做两路分离——**咨询阶段**复用会话内 `SubagentThread`（`ContextPolicy.SESSION`，受线程级 token 上限与显式 reset 约束）以保留同轮/跨轮的咨询衔接，**Plan 执行阶段**则每次步骤新起隔离执行体（Server 走独立 child `AgentRun`，CLI 走隔离 `Agent` 实例），步骤间严格通过可验证的 Step Artifact 衔接，以换取并发安全、可审计与费用边界可控（服务端当前 `SubagentThread` 仅内存态的源码事实见 §3.1 与 §5.1-5）。

---

## §2 第一性原理分析

不以「业界都在做 Team」作为立项依据，本节回到任务属性、现有能力边界与工程成本，逐一拆解。

### 2.1 什么时候「拆给多个 Agent」才是必要的？

对 8 条常见候选理由逐一判定「必要 / 可选 / 伪需求」，并给出可检验判据：

| # | 候选理由 | 判定 | 第一性原理判据 |
|---|---|---|---|
| 1 | **上下文隔离** | **必要（高条件）** | 当子任务需要吞入大量噪音数据（如检索 50 份日志/代码/网页）且主会话只需要其浓缩结论时，独立上下文窗口可防止主窗口被污染或过早触发压缩。**但注意**：单纯上下文隔离用现有 `TaskTool`（单向子代理）即可实现，尚不足以单独证明需要「Team」。 |
| 2 | **专长与工具差异** | **必要（组合条件）** | 当任务跨多个领域且单 Agent 同时挂载全部工具/指令会导致工具集过大（例如 > 30–50 个工具触发选择退化、系统提示词互相冲突）时，按领域切分为不同工具集与系统提示词的 Specialist 具有真实收益。若工具总数 < 15 个且提示词无冲突，则仅为「可选」。 |
| 3 | **并行度** | **必要（核心收益源）** | 当任务天然分解为 **互不依赖、只读或写隔离的多个子任务**（如同时查数据库指标、审安全配置、拉外部舆情）时，并发执行可将端到端墙钟时间从 $\sum T_i$ 降至 $\max T_i$（A2 证实此类任务增益高达 +80.8%）。强顺序任务则完全不成立。 |
| 4 | **评审独立性** | **可选** | 独立上下文的 Critic/Reviewer 可减少「自己审自己」的确认偏误，但必须有**明确外部验证信号或硬终止轮次**，否则极易退化为 E2 的无限互改循环。多数代码/数据场景优先用确定性测试/规则检查替代 LLM 互评。 |
| 5 | **权限隔离** | **必要（安全刚需）** | 当不同子任务需要不同的最小权限边界（如「财务查询只读 Agent」vs「工单写入 Agent」，或受控企业内部 MCP/Dataset 凭据不应对主对话直接暴露）时，以独立 Agent 身份执行工具授权与审计是安全刚需（与 `design-a2a-remote-agent-tool.md` 原则一致）。 |
| 6 | **成本分层** | **伪需求（就 Team 本身而言）** | 用便宜模型做简单子任务、贵模型做复杂推理，只需 **模型路由（如 RouteLLM / `task(model=...)`）**，不需要引入 Team 概念。Team 往往因多跳协调而**推高总成本**（S1 的 15x），异构选模只是缓解 Team 成本恶化的手段，不是建 Team 的理由。 |
| 7 | **模型能力差异** | **可选** | 当不同子任务需要不同模态或专长模型（如代码专长模型 + 多模态视觉模型 + 推理模型）时有价值；但在 `core-ai` 中单 Agent 已可通过 `multiModalModel`、`DecideTool`、`task(model=...)` 调用异构模型，因此单靠此项不构成必须建 Team 的充分条件。 |
| 8 | **可解释性** | **伪需求（纯技术视角）/ 产品包装** | 向用户展示「我在咨询 `@安全专家`、然后按计划派发给 `@后端专家`」确实能提升人类对复杂长任务的心理掌控感与审计可读性，但它本身**不提升模型求解正确率**；如果底层没有真实的工具隔离与执行验证，仅靠角色切分制造的「可解释性」反而是伪装的幻觉。 |

**第一性原理结论**：纯技术上，拆给多个 Agent 真正站得住脚的必要条件只有三条的**交集**：**① 存在可并行的独立子任务，或 ② 跨领域工具/提示词规模超出单 Agent 稳定上限，或 ③ 存在硬性最小权限与上下文隔离边界**。

### 2.2 现有能力的替代方案能做到什么程度？失效边界在哪？

`core-ai` 现有能力组合：**单 Agent + 结构化系统提示词 + `Skill`（按需加载领域指令）+ `SubAgentToolCall`（服务端已发布子 Agent 作为工具）+ `TaskTool`（独立窗口/后台并发子代理）+ `write_todos`（进度清单）**。

| 需求环节 | 现有替代方案能做到的程度 | 真正失效的边界（必须引入 Team 的临界点） |
|---|---|---|
| 组织多个专家 | 已可通过 `AgentDefinition.subAgentIds`（`AgentDefinition.java:57`）把多个子 Agent 挂到主 Agent 上 | **失效边界 1（产品与配置耦合）**：用户无法把「一组专家 + 一套协作规则」作为独立一等实体复用、共享或绑定到不同会话；修改成员组合必须直接修改父 AgentDefinition。 |
| 咨询专家与可观测监测 | 主 Agent 可调用子 Agent 工具，系统会发 `tool_start` / `tool_result` | **失效边界 2（语义不可区分与并发缺陷）**：`SubAgentToolCall`（`SubAgentToolCall.java:118-147`）原地改写父 `ExecutionContext` 导致并发不安全；且系统无法把「团队专家咨询」与普通 MCP/Shell 工具在事件协议、审计指标、UI 卡片上清晰区分，也无法检测正文 `@specialist` 并防止模型自问自答。 |
| 提案与用户审批 | 现有 `PermissionGate`（`PermissionGate.java:17-72`）仅支持单次工具调用的同步内存阻断审批 | **失效边界 3（审批模型不匹配）**：① Server 会话默认 `autoApproveAll = true`（`AgentSessionManager.java:172`），工具审批根本不触发；② `PermissionGate` 收到 `DENY` 直接 cancel 整个 Turn（`PermissionGate.java:68-70`），无法「拒绝并给意见让 Commander 改 Plan」；③ 内存挂起 300s 超时且 Pod 重启即丢。 |
| 顺序/并发/依赖执行 Plan | 模型可自行调 `write_todos` + 多次 `task(run_in_background=true)` + `async_task_output(wait)` | **失效边界 4（非确定性编排与失败级联）**：依赖关系全靠 LLM 记忆维持，极易漏步、乱序、忘记等待前置依赖；`ToolOrchestration.runBatchConcurrently`（`ToolOrchestration.java:139,172`）是一刀切 fail-fast，一个分支失败会误杀无关兄弟分支；用户批准的 Plan 没有冻结哈希，执行时模型可能擅自篡改已批准步骤。 |

### 2.3 Team 的最小充分概念集（本质 vs 产品包装）

| 概念 | 判定 | 分析 |
|---|---|---|
| **Commander** | **本质（核心控制面）** | 对应 A2 证实必须存在的「中心化协调与校验者」：承接用户意图、发起咨询、产出提案、综合终局答复。 |
| **Specialist** | **本质（隔离执行面）** | 独立上下文窗口、独立工具集与最小权限边界的专业执行体（在 `core-ai` 中直接复用 `AgentDefinition` / `AgentProfile`）。 |
| **咨询（Consultation）** | **本质（只读/轻量信息收集原语）** | 提案前向 Specialist 收集事实与方案评估的受控调用；本质是带领域语义、上下文隔离与审计事件的子代理调用。 |
| **计划（Plan）** | **本质（可执行契约）** | 连接「用户意图」与「确定性多步执行」的显式数据结构（带依赖的 DAG），而非聊天文本里的非结构化 bullet list。 |
| **用户审批（Approval）** | **本质（副作用与成本门禁）** | 在高成本多步并发执行（可能消耗 5×–15× Token 或触发外部写副作用）前，把控制权交还给人类的强门禁，且必须持久化支持跨 Turn 与修改闭环。 |
| **执行图（顺序/并发/依赖）** | **本质（确定性调度器）** | 审批通过后剥离 LLM 编排的不确定性，由运行时保证拓扑顺序、有界并发、部分失败隔离与上下游产物传递。 |
| **团队记忆（Team Memory）** | **产品包装 / 非 P0 必需** | 会话内共享的 Plan 与 Step Artifacts 已满足任务态上下文传递；跨会话「团队级共享长期记忆」会引入严峻的权限串扰、记忆污染与失效一致性问题，**P0/P1 坚决不做**。 |
| **角色提示词（Persona Prompt）** | **半本质 / 易过度包装** | 明确「职责边界、可用工具、输入输出契约、禁止越权」是本质；写大段拟人化性格剧本（如 CrewAI backstory）是纯包装，浪费 Token 且降低指令遵循精度。 |

### 2.4 如果去掉「用户可组织 Team」的产品要求，纯技术上还需要 Team 吗？

**回答：纯技术上不需要一个叫「Team」的独立新概念。**
如果没有「用户可自由组织团队并显式看见 `@specialist` 协作」的产品要求，纯技术只需要在现有引擎里补齐三个底层原语即可：① 修复 `SubAgentToolCall` 的上下文隔离并允许安全并发只读委派；② 增加一个持久化的「提案审批」交互原语；③ 增加一个轻量确定性 DAG 步骤执行工具。

**「用户可组织 Team」这一产品要求带来的真实工程代价（必须提前计入成本）**：
1. **配置与权限治理面翻倍**：新增 `agent_teams` 实体、CRUD API、前端编排 UI，且每次运行 Team 必须递归校验「当前调用用户是否同时有权访问 Commander 及每一个 Specialist 及其发布态」（复用 `AgentDependencyAccessPolicy`），防止通过 Team 绕过单 Agent 权限。
2. **版本漂移与快照冻结复杂度**：团队中某个 Specialist 被作者编辑、下架或删除时，已进行的会话如何重建（`SessionRebuildManager`），正在审批的 Plan 是否失效？必须在会话创建时冻结成员快照并在执行前复核可用性。
3. **身份与命名冲突治理**：不同 Specialist 的 `AgentDefinition.name` 可能含空格、中文或重名，为支持 `@specialist` 必须引入团队内唯一的 `member_handle`（slug）及命名校验规则。
4. **多端渲染与历史一致性的长期维护税**：Web、Desktop、CLI、IM 渠道及历史记录加载都必须认识 Team 的咨询卡片、Plan 审批卡片与 `@specialist` 徽章，或具备无损降级路径。

### 2.5 架构师立场：范围收缩宣言

敢于对需求做**理性收缩**，防止 Team 变成维护黑洞：

1. **只做中心化分层（Hub-and-Spoke），不做对等群聊（Group Chat）**：所有对外交互、提案、汇总归口 Commander；P0 严格禁止 Specialist 之间互相调用（`maxDepth = 1`）。
2. **明确分离两阶段**：**阶段一（咨询与提案）**由 Commander 自主决定是否调用 `consult_specialist`（纯收集/评估，鼓励只读）；**阶段二（批准后执行）**由运行时确定性 DAG 调度器按批准的 Plan 驱动 Specialist 执行，不把复杂依赖调度留给模型自由发挥。
3. **按用户 2026-12-09 拍板的折中节奏（§10.1 D6、§10.2 D3 改、§10.4 D9-B′）收敛 P0 范围**：**P0 交付「可组织的 Team + 一等公民强类型 SSE 事件 + 可靠咨询监测 + 正文 `@handle` + 单层顺序 Plan 提案审批执行（含步骤授权边界、Artifact 可读性校验、退回重规划与 `STALE` 语义、非阻塞验收对照清单）」**（跑通 R1–R6 闭环，含 Flyway `V73`/`V74`），把「并发波次（`parallel_group`）+ `depends_on` DAG + 写冲突约束」及离线对照评测放入 **P1**，把「团队记忆、动态中途换团、多级嵌套、可视化画布拖拽、阻塞式交互验收、周期性跨天任务」放入 **P2** 或直接排除。
4. **一次性 Plan 与周期性 / 跨天任务的边界宣言（回应 R-18）**：Agent Team 的 Plan 只负责**当前会话内的一次性有界目标**（从提案到交付终结，生命周期绑定会话）。凡是「需要按 cron 反复执行、跨天保留各轮独立巡检记录、原对话归档后仍继续运行」的工作，**明确不归 P0/P1 的一次性 Plan 承载**（也不误用 `SessionScheduler` 往可能已归档的会话灌消息），而归入 **P2**——将验证成熟的 Plan 导出为静态 `Workflow` 并衔接服务端既有定时调度体系（详见 §4.1-6 与决策 D17）。

---

## §3 现状盘点（已核实源码事实）

以下每一条「现有能力」断言均经本架构师亲自读取仓库源码核实，标注精确 `file:line`；未亲自核实的事项单独列于 §3.2。

### 3.1 已核实代码事实清单

| 领域 | 核查点 | 源码位置（`file:line`） | 核实结论与对设计的约束 |
|---|---|---|---|
| **Agent 运行时** | 主循环与单轮执行 | `core-ai/src/main/java/ai/core/agent/Agent.java:72,76,120-212,429-441` | `Agent extends Node<Agent>`；`runTurnsLoop`（`:159-195`）按 `lastIsToolMsg \|\| hasPending \|\| incompleteTodos` 循环；`turn`（`:197-206`）同步拿到 `Choice` 后调 `handleFunc`（`:208-212`）→ `ToolOrchestration`；持有可变 `subAgents`（`:72`）与 `volatile SpanContext lastLLMSpanContext`（`:76`）；`doExecute`（`:124-126`）的 `authenticated` 仅服务于 `Prompts.CONFIRMATION_PROMPT`，与 Plan 审批无关。 |
| **Agent 线程安全** | `Node` 内部可变状态 | `core-ai/src/main/java/ai/core/agent/Node.java:58-63,160-166` | `Node` 持有非线程安全的 `nodeMessages`、`currentTokenUsage`、`currentCostUsd`、`systemVariables`、`agentLifecycles`。**结论：单个 `Agent` 实例严禁并发执行多个调用。** |
| **状态机** | 节点状态枚举 | `core-ai/src/main/java/ai/core/agent/NodeStatus.java:6-13` | 含 `INITED`、`RUNNING`、`WAITING_FOR_USER_INPUT`、`WAITING_FOR_ASYNC_TASK`、`COMPLETED`、`FAILED`。 |
| **身份与配置** | Profile 与服务端定义 | `core-ai/src/main/java/ai/core/agent/profile/AgentProfile.java:11-23`<br>`core-ai/src/main/java/ai/core/agent/profile/AgentProfileRegistry.java:19-67`<br>`core-ai-server/src/main/java/ai/core/server/domain/AgentDefinition.java:12-100` | `AgentProfile` 为纯内存配置（CLI 侧）；`AgentDefinition` 为 Server 持久化实体，已含 `subAgentIds`（`:57`）、`publishedConfig`（`:79`）、`definitionRevision`（`:33`）、`qualityReceipt`（`:35`）。无任何 Team 相关字段。 |
| **现有子代理 1：`TaskTool`** | 通用子代理分派工具 | `core-ai/src/main/java/ai/core/tool/tools/TaskTool.java:35-406` | `TOOL_NAME = 'task'`，超时 30 分钟（`:107-109`）；`buildSubContext`（`:310-340`）为每次调用构造**独立 `ExecutionContext`**，继承 `runBudget.childScope()`（`:325`）、`parentCallId`（`:324`）、`inheritedLifecycles`（`:67-72`）与 `inheritedToolRegistry`（`:74-85`）；通过 `SubagentThread`（`SubagentThread.java:34,119-121`）的 `AtomicBoolean running` CAS 门控防止同线程并发续跑。 |
| **现有子代理 2：`SubAgentToolCall` 与线程持久化现状** | 常驻子 Agent 工具与服务端持久化 Provider | `core-ai/src/main/java/ai/core/tool/tools/SubAgentToolCall.java:33-250`<br>`core-ai-server/src/main/java/ai/core/server/agent/SubAgentAssembler.java:97-145,245-246`<br>`core-ai-server/src/main/java/ai/core/server/session/SessionSubAgentManager.java:68-95`<br>`core-ai/src/main/java/ai/core/bootstrap/AgentBootstrap.java:89-108`<br>`core-ai/src/main/java/ai/core/persistence/PersistenceProviders.java:10-28`<br>`core-ai/src/main/java/ai/core/agent/subagent/SubagentThreadRegistry.java:108-228` | Server 通过 `SubAgentAssembler.lazySubAgentTool` 把已发布 `AgentDefinition` 懒加载包装为 `SubAgentToolCall`（`SubagentThreadKind.AGENT_TOOL`）。**两处关键源码现实**：① `SubAgentToolCall.startAndAwait`（`:118-147`）**原地修改传入父 `context` 的 `runBudget` 与 `cancellationToken`**，并发调用会产生竞态；② `SubAgentAssembler.java:245-246` 调用 `persistenceProviders.getDefaultPersistenceProvider()`，而 `AgentBootstrap.java:89-108` 从未调用 `setDefaultPersistenceProviderType(...)`，导致 `PersistenceProviders.java:18-20` 恒返回 **`null`**；因此服务端 `SubagentThreadRegistry` 的 `persist`/`persistAll`/`evictIfNeeded`/`ensureIndexLoaded`（`:108-228`）全部为 no-op，**服务端 `SubagentThread` 当前纯内存存活，无法跨 Pod 重建恢复**（决定 D10 边界）。 |
| **工具并发编排** | `ToolOrchestration` 并发语义 | `core-ai/src/main/java/ai/core/tool/ToolOrchestration.java:31-189` | 默认最大并发 10（`:32`）；仅同 `concurrencyGroup` 且 `isConcurrencySafe=true` 且非 `RuntimeWaitTool` 才并发。**关键约束**：`runBatchConcurrently`（`:137-189`）使用共享 `AtomicBoolean errored`（`:139`），任一工具失败后同批后续工具直接被 `Skipped`（`:172-174`）——属于 fail-fast，不适合容忍部分失败的多专家咨询/Plan 并发。 |
| **现有 `@mention`** | 用户侧句首提及 | `core-ai/src/main/java/ai/core/agent/atmention/AtMentionParser.java:16-43`<br>`core-ai/src/main/java/ai/core/agent/Agent.java:136-152`<br>`core-ai/src/main/java/ai/core/agent/SyntheticMessageFactory.java:32-50` | 仅匹配**整条用户消息开头**的 `^@([\w-]+)\s+(.+)$`，查 `AgentProfileRegistry` 后在第一轮伪造一个 `task` tool call。**不处理 Assistant 正文，也不接 Server `AgentDefinition`。** |
| **计划与 TODO** | `WriteTodosTool` 与 `PlanUpdateLifecycle` | `core-ai/src/main/java/ai/core/tool/tools/WriteTodosTool.java:14-100`<br>`core-ai/src/main/java/ai/core/tool/tools/WriteTodoTaskTool.java:18-33`<br>`core-ai/src/main/java/ai/core/agent/lifecycle/PlanUpdateLifecycle.java:21-83` | `PlanUpdateLifecycle` 仅在 `afterTool` 拦截 `write_todos` 并反解析出扁平 `TodoItem(content, status)`；无 specialist、无依赖、无审批；V2 `WriteTodoTaskTool`（`task_create/update`）虽有 `blocks/blockedBy`，但面向本地文件且未接 `PlanUpdateLifecycle`。 |
| **工具级审批与子代理放行** | `PermissionGate` 与 `ServerPermissionLifecycle` | `core-ai/src/main/java/ai/core/session/PermissionGate.java:17-72`<br>`core-ai/src/main/java/ai/core/session/ServerPermissionLifecycle.java:108-204`<br>`core-ai/src/main/java/ai/core/session/InProcessAgentSession.java:236-241`<br>`core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java:172`<br>`core-ai-server/src/main/java/ai/core/server/web/AgentSessionWebServiceImpl.java:186-193`<br>`core-ai-server/src/main/java/ai/core/server/messaging/InProcessCommandHandler.java:221-229` | 核实五大硬制约：① Server 创建会话传 `autoApproveAll = true`（`AgentSessionManager.java:172`），导致 `ServerPermissionLifecycle.java:179` 跳过审批；② **`ServerPermissionLifecycle.java:180` 对 `executionContext.isSubagent()` 无条件直接返回 `true`**（哪怕在 CLI `autoApproveAll=false` 也不走 `permissionStore`）——因此 R-13 步骤授权边界绝不能依赖 `ServerPermissionLifecycle`；③ `PermissionGate.respond` 收到 `DENY` 直接 `parentToken.cancel()` 强杀整轮 Turn（`PermissionGate.java:68-70`），且 `ToolCallDeniedException` 会在 `InProcessAgentSession.java:236-241` 终止整轮会话；④ 纯内存 `CompletableFuture` 300s 超时且 Pod 重启即丢；⑤ `AgentSessionWebServiceImpl.approve` 与 `handleApproveTool` 未校验审批人是否等于 `session.userId`。 |
| **事件与 SSE** | 契约、桥接、派发与多 Pod 编解码 | `core-ai-api/src/main/java/ai/core/api/server/session/EventType.java:8-45`<br>`core-ai-api/src/main/java/ai/core/api/server/session/TextChunkEvent.java:9-29`<br>`core-ai-api/src/main/java/ai/core/api/server/session/TurnCompleteEvent.java:9-54`<br>`core-ai-api/src/main/java/ai/core/api/server/session/AgentEventListener.java:6-61`<br>`core-ai/src/main/java/ai/core/session/SessionEventDispatcher.java:30-53`<br>`core-ai/src/main/java/ai/core/tool/wait/WaitEventListener.java:1-14`<br>`core-ai/src/main/java/ai/core/agent/ExecutionContext.java:74-88,308-328`<br>`core-ai-server/src/main/java/ai/core/server/web/sse/SseEventBridge.java:45-241`<br>`core-ai-server/src/main/java/ai/core/server/messaging/SseEventCodec.java:17-40`<br>`core-ai-server/src/main/java/ai/core/server/messaging/SseEventHelper.java:29-89`<br>`core-ai-server/src/main/java/ai/core/server/session/SessionEventListenerWiring.java:16-40` | `EventType` 现有 **18** 个 `@Property` 枚举值；`SseEventHelper.EVENT_CLASSES`（`:54-72`）仅映射 **17** 项，`AGENT_WAIT` 未映射 → 多 Pod 转发时被 `SseEventCodec.fromJson`（`:29-31`）静默丢弃（属既有缺陷，见 §9.2；`TYPE_MAP` `:32-49` 为 16 项因 `REASONING_COMPLETE` 与 `REASONING_CHUNK` 共用 `SseReasoningChunkEvent` 属正常）。`SessionEventDispatcher.java:30-53` 用 `switch` 派发且含 `default -> {}`，新增一等公民 `AgentEvent` 漏写分支会静默丢失。`ExecutionContext` 无通用 `dispatch`，但已有 `WaitEventListener`（`ExecutionContext.java:88`，由 `InProcessAgentSession.java:126` 绑为 `this::dispatch`），可供 `core-ai` 团队工具镜像发射一等公民事件。`TextChunkEvent` 仅含 `sessionId`/`chunk`、无 `turnId`。 |
| **历史、落盘与三端消费** | Server 持久化、CLI Transcript 与前端 | `core-ai-server/src/main/java/ai/core/server/domain/ChatMessage.java:9-102`<br>`core-ai-server/src/main/java/ai/core/server/session/ChatMessageService.java:243-368`<br>`core-ai-server/src/main/java/ai/core/server/web/SessionHistoryHelper.java:17-158`<br>`core-ai/src/main/java/ai/core/session/transcript/TranscriptRecorder.java:228-317`<br>`core-ai-frontend/src/api/session.ts:32-158,313-366`<br>`core-ai-frontend/src/pages/chat/Chat.tsx:964-1441`<br>`core-ai-frontend/src/pages/chat/utils.ts:36-85,213-250`<br>`core-ai-frontend/src/pages/chat/components/ChatMessagesPanel.tsx:307-314,523-549`<br>`core-ai-frontend/src/pages/chat/components/knowledgeCitations.ts:118-151`<br>`core-ai-frontend/src/pages/chat/markdownSanitizeSchema.ts:33-41`<br>`core-ai-cli/src/main/java/ai/core/cli/listener/BaseEventListener.java:39-310`<br>`core-ai-cli/src/main/java/ai/core/cli/appserver/EventBridge.java:36-158`<br>`core-ai-server/src/main/java/ai/core/server/channel/ChannelDispatcher.java:21-166`<br>`core-ai-server/src/main/java/ai/core/server/channel/ChannelEventBridge.java:17-97` | `ChatMessage.java:9-102`、`ChatMessageService.java:266-368` 与 `SessionHistoryHelper.java:32-60` 当前仅显式持久化 `thinking`/`tools`/`sandbox`/`compression`/`events(CustomEvent)`，新增一等公民 `EventType` 必须显式增补字段与映射；`TranscriptRecorder.java:228-317` 与 `EventBridge.java:36-158` 亦须显式覆写，否则 CLI/Desktop 重载丢失团队事件。前端 `Chat.tsx:964-1441` 对未知 `event.type` 静默忽略；已核实 Markdown 行内扩展点：`ChatMessagesPanel.tsx:307-314,523-549` + `knowledgeCitations.ts:118-151` 通过预处理转相对链接再由 `agentMarkdownComponents.a` 拦截渲染，无需改 `chatSanitizeSchema`。`BaseEventListener` 与 `ChannelEventBridge` 对未覆写事件走 `AgentEventListener` 默认空实现。 |
| **会话与存储** | PG + Flyway 与会话重建 | `core-ai-server/src/main/java/ai/core/server/domain/ChatSession.java:9-68`<br>`core-ai-server/src/main/java/ai/core/server/domain/AgentStatus.java:6-9`<br>`core-ai-server/src/main/java/ai/core/server/session/PgChatSessionStore.java:22-180`<br>`core-ai-server/src/main/java/ai/core/server/session/SessionState.java:17-71`<br>`core-ai-server/src/main/java/ai/core/server/session/SessionRebuildManager.java:129-250`<br>`core-ai-server/src/main/java/ai/core/server/SessionModule.java:51-100`<br>`core-ai-server-db-migration/src/main/resources/db/migration/` | 存储已全面迁移至 PostgreSQL（`app.chat_sessions` 同步热列 + `data jsonb`）；PG 领域枚举为**无注解裸枚举**（如 `AgentStatus.java:6-9`，全仓不存在 `@DBEnumValue`）。Flyway 最新脚本为 **`V72__async_invocations_and_kafka.sql`**，下一个可用版本为 **`V73`**；模块已拆分为 `SessionModule` 等细粒度 `core-ng` Module（而非单一 `ServerModule`）。`TurnDriver`（`TurnDriver.java:16-128`）在单虚拟线程串行执行会话 Turn。 |
| **预算、追踪、DAG 纯核与产物/调度底座** | `RunBudget`、`AgentTracer`、`workflow.engine`、`ArtifactStaging` 与调度器 | `core-ai/src/main/java/ai/core/agent/budget/BudgetLedger.java:12-81`<br>`core-ai/src/main/java/ai/core/agent/budget/TokenBudget.java:14-39,52-59,101-118`<br>`core-ai/src/main/java/ai/core/agent/budget/CostBudget.java:12-44,66-78`<br>`core-ai/src/main/java/ai/core/agent/budget/RunBudget.java:19-250`<br>`core-ai/src/main/java/ai/core/telemetry/AgentTracer.java:23-120`<br>`core-ai/src/main/java/ai/core/workflow/engine/GraphValidator.java:19,34-36`<br>`core-ai/src/main/java/ai/core/workflow/engine/NodeFactStatus.java:10-16`<br>`core-ai/src/test/java/ai/core/workflow/engine/WorkflowEnginePurityTest.java:29-42`<br>`core-ai/src/main/java/ai/core/tool/ToolResultFileSaver.java:54-66`<br>`core-ai-server/src/main/java/ai/core/server/workflow/ArtifactStaging.java:27-154`<br>`core-ai-server/src/main/java/ai/core/server/domain/ArtifactRef.java:15-55`<br>`core-ai-server/src/main/java/ai/core/server/sandbox/StagedFile.java:4`<br>`core-ai-server/src/main/java/ai/core/server/workflow/StoreAgentRunGateway.java:102`<br>`core-ai-server/src/main/java/ai/core/server/domain/AgentRun.java:11-52`<br>`core-ai-server/src/main/java/ai/core/server/schedule/AgentScheduler.java:26-95`<br>`core-ai-server/src/main/java/ai/core/server/schedule/SessionScheduler.java:24-64` | ① `TokenBudget`/`CostBudget` 预留量须显式构造（默认截顶 `16_000` / `500_000`），`BudgetLevel` 为 `NORMAL/CONSERVE/URGENT/FINAL/EXPIRED`。② **原 `ai.core.flow` 包已于 2026-12-10 删除**（commit `0a7284ab9`）；`ai.core.workflow.engine` 12 类纯核已于同日搬入 `core-ai`（`1934b59e1` + `a2916fbb3`），`WorkflowEnginePurityTest.java:29-42` 禁 IO/server 导入及 `version`/`lease`/`session`/`approval` 字段名；**`GraphValidator.java:19` 的 `NODE_ID = [A-Za-z_][A-Za-z0-9_]*` 不允许 `-` 与数字开头**，`NodeFactStatus` 仅有 4 态。③ `ToolResultFileSaver.java:54-66` 写失败静默退回内联文本且非 sandbox 写本地相对路径；Server 侧已有 `ArtifactRef` + `ArtifactStaging`（`/tmp/inputs/<srcNodeId>/<fileName>`）+ `StagedFile` 可物化到下游 `AgentRun` sandbox（`StoreAgentRunGateway.java:102`）。④ `AgentRun.java:11-52` 无 `sessionId`/resume 字段。⑤ Server 已有 `AgentScheduler`（独立 `AgentRun`、CAS `claim`、脱离会话存活）与 `SessionScheduler`（发 `SEND_MESSAGE` 回原会话）。 |

### 3.2 未核实项显式标注

以下事项在本设计阶段**未直接读取对应代码或线上环境**，已在风险与实施前置检查中登记（注：v0.1 原第 2 项 `core-ai-frontend` Markdown 行内扩展点已于 v0.2 核实，移入 §3.1）：
1. `core-ai-desktop` 前端渲染器 `app.ts` 的当前最新实现行号（仅参考了 `docs/cn/design-session-transcript.md` 的历史记录）。
2. `core-ai-cli/src/main/java/ai/core/cli/http/RemoteApiClient.java` 内部对服务端 SSE 流的逐行 JSON 解析代码（已确认类存在且 `RemoteEventListener` 继承 `BaseEventListener`，但未逐行核实反序列化容错分支）。
3. UAT / 生产环境 PG 当前实时数据规模与索引现状（仅参考了 2026-11-12 的 `analysis-g3-agent-runtime-inventory.md`）。
4. core-ai 真实业务任务集上 Team 模式相对单 Agent 的实测准确率与 Token 成本倍率（须待 P1 离线评测执行后获得）。

---

## §4 总体设计

### 4.1 团队概念模型与边界（回答 Q1–Q5）

#### 1) 三层对象关系（Q1）

Team 明确划分为三层，职责不混叠：

| 层级 | 对象 | 生命周期 | 职责 |
|---|---|---|---|
| **静态配置层** | `AgentTeam`（持久化于 PG `app.agent_teams`） | 跨会话长期存在，可编辑/归档 | 定义团队名称、描述、Commander 引用（`commanderAgentId`）、成员清单（`members[]`，含团队内唯一 `handle`、角色说明、`agentId`、咨询权限策略）、默认协作策略（并发上限、单步超时、审批策略、团队预算比例）。 |
| **会话快照层** | `TeamSessionSnapshot`（存于 `ChatSession` JSONB 与 `SessionState`） | 随 Session 创建时冻结 | 记录本会话绑定的 `teamId`、`teamRevision`、冻结后的 Commander 配置与各 Specialist 的 `handle -> published AgentDefinition` 引用，确保会话重建不因外部编辑而静默漂移。 |
| **会话运行时层** | `TeamRuntimeContext`（挂在 `ExecutionContext`） | 随内存 Session / Turn 存活，Plan 状态持久化于 PG `app.team_plans` | 持有当前 Team Roster、活跃咨询追踪表、当前 Plan 状态与 `TeamPlanExecutor` 调度句柄、咨询深度/调用链防环状态。 |

#### 2) 为什么新增 `AgentTeam` 层而不是复用 `AgentDefinition` 或 `AgentProfile`（Q2）

- **`AgentProfile` 不够**：它是无持久化能力的内存值对象（`AgentProfile.java:11-23`），主要服务于 CLI 本地文件配置，缺乏多租户归属（`userId`）、RBAC 权限校验、修订版本与发布态约束。
- **`AgentDefinition` 直接加分组字段或复用 `subAgentIds` 不够**：
  1. `AgentDefinition.subAgentIds`（`AgentDefinition.java:57`）把父子拓扑写死在单个 Agent 定义上，无法实现「用户按任务把已发布的专家自由组队」，且会污染普通单 Agent 的发布质量门禁（`design-agent-publish-quality-gate.md`）；
  2. 同一专家（如「SQL 审计专家」）可能同时加入多个不同 Team，并在不同 Team 中承担不同的角色说明（`roleDescription`）、不同的 `@handle`、不同的预算配额与咨询模式；这些属于**团队关系属性**，不属于专家自身定义。
- **正确关系**：`AgentTeam` **组合引用**现有的 `AgentDefinition`（Commander 1 个 + Specialist N 个），复用其 Prompt、Model、Tools、Skills、Sandbox、Dataset、发布快照与访问控制；CLI 离线模式则通过适配器把本地 `AgentProfile` 投影为同构的 `TeamRosterEntry`，保持核心运行时（`core-ai`）与持久化形态（`core-ai-server`）解耦。

#### 3) Session 绑定、切换与重建策略（Q3）

- **绑定基数**：1 个 `ChatSession` 最多绑定 1 个 `AgentTeam`（`ChatSession.teamId` 可空；为空时完全走原有单 Agent 会话路径，零侵入）。
- **中途切换约束**：**P0–P1 禁止在已开始的 Session 中途切换 Team 或更换 Commander**。原因：Commander 的系统提示词、对话历史中已引用的 `@handle`、已绑定的 `SubagentThread` 与历史 Plan 记录强耦合于初始团队身份，中途热切换必然引起角色幻觉与权限错配；用户需更换团队时开启新会话（P2 可按需评估「仅在会话 IDLE 且无待审批/运行中 Plan 时只读增删 Specialist」）。
- **会话重建恢复（`SessionRebuildManager`）**：
  1. `ChatSession`（`ChatSession.java:9-68`）新增 `teamId` 与 `teamSnapshot`（或由 `SessionState` 携带 `teamSnapshot` + `teamSecurityVersion`）；
  2. `SessionRebuildManager.buildStateFromDb`（`:129-170`）检测到 `meta.teamId != null` 时，读取冻结的 `teamSnapshot`（并按 `AgentDependencyAccessPolicy` 复核调用者对 Commander 及各 Specialist 的当前访问权限；若某 Specialist 已被删除或撤权，不让整个会话崩溃，而是在 Roster 中将该成员标记为 `UNAVAILABLE`，咨询时返回明确错误）；
  3. 重建 `InProcessAgentSession` 时重新挂载 `TeamRuntimeContext`、Commander 的 Team 提示词附录（`systemPromptAppendix`）与 Team 专用工具（`consult_specialist`、`propose_team_plan`，按用户拍板 D6 均随 P0 交付），并从 `app.team_plans` 恢复该会话最新的未终态 Plan 供前端展示审批卡片或断点状态。

#### 4) Commander 身份与 System Prompt 拼装（Q4）

- **身份模型**：Commander 本身是一个 `AgentDefinition`（允许用户在建 Team 时指定已有 `AgentDefinition`，或选用系统预置的只读默认 Commander 模板 `system-default-team-commander`）。
- **System Prompt 拼装（不污染原 `AgentDefinition.systemPrompt`）**：
  - Commander 原有 `systemPrompt` 保持用户/模板定义不变；
  - 由新增的 `TeamPromptBuilder` 在构建会话 Agent 时生成确定性附录，写入 `Agent.systemPromptAppendix`（`Agent.java:305-311`——核实该字段**不经过 Mustache 渲染**，天然避免专家描述中出现花括号引发模板异常）：
    1. 团队成员名录（Roster Table：`@handle`、显示名、专长边界、可用/只读说明）；
    2. 咨询规则（需要领域信息时必须真实调用 `consult_specialist`，严禁在正文自问自答冒充专家）；
    3. 提及格式约定（正文引用或提及团队专家时统一写作 `@handle`）；
    4. 复杂度缩放与提案规则（简单单步无需拉团；多步/有副作用任务先通过 `propose_team_plan` 提交结构化计划待用户批准；P0 支持单层顺序步骤，P1 开放 `parallel_group` 与 `depends_on`）。

#### 5) 与服务端静态 `Workflow`（及已退役的 `ai.core.flow`）的边界对比（Q5，回应 R-19）

> **源码同步说明**：原 `ai.core.flow` 包（`Flow.java`）已于 2026-12-10 在提交 `0a7284ab9`（`refactor(flow): remove the unused ai.core.flow orchestration package`）中彻底删除，不再作为对照物。本节改与仓内当前真实运行的静态编排体系——服务端 `Workflow`（`ai.core.server.workflow`）对比，并明确两者与已搬入 `core-ai` 的 `ai.core.workflow.engine` 纯核（D9-B′）的边界。

| 对比维度 | 服务端静态 `Workflow`（`WorkflowDefinitionService` / `WorkflowRunService`） | `AgentTeam`（本设计） |
|---|---|---|
| **拓扑定义时机** | 设计/发布期静态编排并钉死已发布版本（`WorkflowRunService.java:85-112`），节点快照内嵌于版本（`StoreAgentRunGateway.java:148-161`） | 运行时由 Commander 根据具体 query 咨询后动态产出 Plan，支持审批与退回重规划（`version + 1`） |
| **共享底座** | 与 Team Plan 共同复用 `core-ai` 内零 IO 的 `ai.core.workflow.engine` 纯核（`Planner` / `GraphValidator` / `Frontier` / `RunState`） | 同左；但 `TeamPlanExecutor` 独立于 `WorkflowAdvancer`，可在 CLI 本地无 Server 运行（D9-B′） |
| **人类介入与会话绑定** | 仅支持节点级 `HUMAN_INPUT` 暂停；运行事件不进入 Chat Session SSE（`WorkflowRunner.java:122,296,309`） | 强绑定会话流：内置「咨询 → 提案 → 跨 Turn 持久化审批/重规划 → 确定性执行 → 交付验收对照」完整协议 |
| **定位边界** | 固定 SOP、高频重复、跨天周期性、低方差的自动化流水线 | 开放式复杂问题、需要动态研判、权限边界收窄与人工拍板的一次性多专业协作 |
| **演进关系** | **互不替代**；P2 支持将验证成熟的 Team Plan 导出为静态 `Workflow` 模板承载周期性任务（见下节） | 绝不把运行时 Plan 强塞成 `WorkflowRun`（避免发布版本锁死与双 UI 割裂） |

#### 6) 一次性 Plan 与周期性 / 跨天任务的判据（回应 R-18）

用户实际使用 Team 时常见两类截然不同的工作：一类是「在当前对话里明确目标、审批后一次做完交付」，另一类是「每日巡检、周报汇总、跨天追踪进度的周期性任务」。两者在生命周期、记录隔离与归档行为上有本质差异，必须先划清判据再谈实现：

| 判断维度 | 一次性 Plan（归属 Agent Team，P0/P1） | 周期性 / 跨天持续任务（明确移出 P0/P1，归 P2 桥接） |
|---|---|---|
| **触发与次数** | 当前会话内由 Commander 动态提案，审批后执行 1 次（含最多 `maxReplans=2` 次修订） | 按 Cron / Webhook / 外部事件反复执行，可能持续数周或数月 |
| **生命周期与会话归档** | 强绑定单个 `ChatSession`；会话归档或关闭即终结 | **必须脱离原会话存活**——原对话归档后仍按计划继续执行 |
| **运行记录与进度保留** | 单份 `app.team_plans` 记录 + `execution_state` | **每轮执行必须有独立的 Run 记录**（独立状态、耗时、产物与失败归因），并支持跨轮次对比上次巡检进度 |
| **推荐承载底座** | `AgentTeam` + `TeamPlanExecutor`（`app.team_plans`） | **不另造一套 Team 专用定时器，亦不复用 `SessionScheduler`**（`SessionScheduler.java:61-62` 仅往原会话发 `SEND_MESSAGE`，会话归档或重建失败即丢触发）；**P2 路径**：通过「将成熟 Plan 导出为静态 `Workflow`（`WorkflowDefinitionService`）」，衔接服务端既有脱会话调度模型（参考 `AgentScheduler.java:64-95` 的 CAS `claim` + `ConcurrencyPolicy.SKIP` + 独立 Run 记录机制，在 `Workflow` 触发侧挂接 `TriggerType.SCHEDULE`，每轮生成独立 `WorkflowRun`） |

**反方审视与范围收缩（R-18）**：在 P0/P1 强行把定时调度、跨天进度账本与原会话归档解耦塞进 `app.team_plans`，会直接复制一套半成品 `Workflow` + `AgentScheduler`，造成两套调度器与两套 Run 视图的维护灾难。因此 **P0/P1 明确只服务「会话内一次性 Plan」**（Commander 提示词明确告知用户「周期性定时任务暂不支持在 Team Plan 内自动循环」），P2 再做「Plan → 静态 `Workflow` 导出 + 定时触发桥接」（详见决策 **D17**）。

---

### 4.2 端到端时序图（咨询 + 提案审批 + DAG 执行）

```mermaid
sequenceDiagram
    participant U as User Client
    participant S as Server API and Session
    participant C as Commander Agent
    participant T as Team Runtime and PlanExecutor
    participant SP as Specialist Agents
    participant DB as PostgreSQL

    U->>S: Send user query
    S->>C: Start Turn 1 with TeamRuntimeContext
    C->>T: Tool call consult_specialist(handle, question)
    T-->>U: SSE TEAM_CONSULTATION phase=started
    T->>SP: Run isolated subContext on SubagentThread (SESSION policy)
    SP-->>T: Specialist answer and token usage
    T-->>U: SSE TEAM_CONSULTATION phase=completed
    T-->>C: Structured consultation ToolCallResult

    Note over C,U: P0 includes sequential Plan with scope, artifact check, replan and acceptance summary; P1 adds parallel_group, depends_on and write-conflict lock

    C->>T: Tool call propose_team_plan(steps with authorization_scope)
    T->>DB: Persist team_plans status AWAITING_APPROVAL
    T-->>U: SSE TEAM_PLAN kind=PROPOSED
    T-->>C: Return proposal_submitted
    C-->>U: Stream summary mentioning @handle and Turn 1 IDLE

    U->>S: POST plan decision APPROVE with plan_hash
    S->>DB: CAS AWAITING_APPROVAL to APPROVED
    S->>T: Trigger Turn 2 deterministic TeamPlanExecutor
    loop P0 sequential wave (size 1) / P1 parallel DAG wave with ResourceLock
        T->>T: Verify upstream StepArtifactRef readability (no silent fallback)
        T->>SP: Dispatch isolated child AgentRun with TeamStepAuthorizationLifecycle
        T-->>U: SSE TEAM_PLAN kind=STEP_STARTED and STEP_COMPLETED
        alt Step calls escalate_for_replan or scope violation with ESCALATE_TO_REPLAN
            SP-->>T: NEEDS_REPLAN(reason, discovered_facts, suggested_options)
            T->>DB: Mark affected completed steps STALE and plan PAUSED_NEEDS_REPLAN
            T-->>U: SSE TEAM_PLAN kind=PAUSED_NEEDS_REPLAN
            T->>S: notifyTask wake Commander for version+1 DRAFT (never auto-redispatch)
        else Normal step completion
            SP-->>T: Step summary, verified artifacts and write verification evidence
            T->>DB: Update step status and checkpoint
        end
    end
    T->>C: Inject PlanAcceptancePackage and step results for final synthesis
    C-->>U: Stream final answer with acceptance checklist, @handle and Turn 2 COMPLETE
```

---

### 4.3 数据模型总览（PostgreSQL + Flyway V73 / V74）

遵循 `core-ai-server` 既有 PG 存储规范（参考 `PgChatSessionStore.java:17-69` 与 `design-async-agent-invocation-and-kafka.md`：过滤/排序用强类型列，非结构化/演进型嵌套字段用 `jsonb`，查询零单引号全 `?` 参数化）。按用户 2026-12-09 拍板（§10.1 D6），`V73` 与 `V74` 拆为两份迁移文件但**同属 P0 交付**：

1. **`app.agent_teams`（P0，`V73__agent_teams.sql`）**：团队配置权威表
   - 主键 `id VARCHAR(64)`
   - 强类型索引列：`user_id`、`name`、`name_key`（唯一防重：`(user_id, name_key) WHERE deleted_at IS NULL`）、`commander_agent_id`、`status`（`ACTIVE` / `ARCHIVED`）、`revision INT`（单行 CAS 版本）、`created_at`、`updated_at`、`deleted_at`
   - 成员与策略文档列：`members JSONB`（数组：`member_id`、`agent_id`、`handle`、`display_name`、`role_description`、`allow_consultation`、`max_turns_override`、`timeout_seconds_override`）、`policy JSONB`（`max_parallel_consultations`、`max_parallel_plan_steps`、`max_consultation_depth`、`require_plan_approval`、`commander_budget_reserve_ratio`、`per_step_budget_cap_ratio`）
2. **`app.chat_sessions` 扩展（P0，`V73__agent_teams.sql`）**：
   - 新增可空列 `team_id VARCHAR(64)`（加索引 `idx_chat_sessions_user_team` 便于按团队筛选会话）；
   - `teamSnapshot` 随 `ChatSession` JSONB 写入既有 `data` 列（无需额外大表关联即可重建）。
3. **`app.team_plans`（P0，`V74__team_plans.sql`）**：持久化计划与审批权威表
   - 主键 `id VARCHAR(64)`
   - 强类型列：`session_id`、`team_id`、`user_id`、`plan_hash VARCHAR(64)`、`version INT`、`status VARCHAR(32)`（`AWAITING_APPROVAL` / `APPROVED` / `EXECUTING` / `PAUSED` / `PAUSED_NEEDS_REPLAN` / `INTERRUPTED` / `COMPLETED` / `PARTIALLY_FAILED` / `FAILED` / `REJECTED` / `CANCELLED` / `SUPERSEDED` / `EXPIRED`；P2 交互验收可零改表启用 `AWAITING_ACCEPTANCE` / `ACCEPTED` / `RETURNED_FOR_REVISION`）、`replan_count INT NOT NULL DEFAULT 0`、`last_replan_reason VARCHAR(64)`、`superseded_by_plan_id VARCHAR(64)`、`approved_by`、`approved_at`、`decision_comment`、`created_at`、`updated_at`
   - 文档列：`plan_spec JSONB`（冻结后的步骤定义，含 `authorization_scope`、`verify_after_write`、`carried_over_steps`、`rerun_steps`，P1 在同一 Schema 上启用 `parallel_group`、`depends_on` 与 `resource_claims`，无需改表）、`execution_state JSONB`（每步状态含 `NEEDS_REPLAN`/`STALE`/`INTERRUPTED`、开始/结束时间、输出摘要、错误码、强类型 `artifact_refs`、写后回读证据、Token/Cost 统计与 `acceptance_package`）。

> **迁移影响评估（V73 / V74）**：R-13 至 R-18 及 D11/D12 新增的状态与字段全部被吸收进 `V74__team_plans.sql` 的强类型标量列（`replan_count`、`last_replan_reason`、`superseded_by_plan_id`）与 `plan_spec`/`execution_state` JSONB，**不新增第三张表，P1/P2 亦无需破坏性改表**。

---

### 4.4 事件契约总览（核心决策 D3（改）：新增一等公民 `EventType`，回应 R-19）

按用户 2026-12-09 追加决策 **D3（改）**（§10.2）：**Team 事件必须作为强类型一等公民 `EventType` 建模，不复用 `EventType.CUSTOM` 字符串命名空间**；同时，正文 `@handle` 检测（`TeamMentionScanner`）**不再做成 SSE 事件**，仅作服务端内部指标与审计日志（前端本地白名单预处理为唯一显示源）。

#### 1) 两个一等公民事件契约（遵守 `core-ng` 禁 `Object`/`Map<String, Object>` 约束）

| 一等公民 `EventType`（`@Property` 值） | Domain Event / SSE DTO（`core-ai-api`） | 核心字段（强类型列 + 受控 JSON 文本） | 承载生命周期与用途 |
|---|---|---|---|
| `TEAM_CONSULTATION`（`team_consultation`） | `TeamConsultationEvent` / `SseTeamConsultationEvent` | `sessionId`, `teamId`, `consultationId`, `callId`, `phase`（`STARTED` / `COMPLETED` / `FAILED`）, `specialistHandle`, `specialistAgentId`, `specialistName`, `questionPreview`（≤1KB）, `summaryPreview`（≤1KB）, `durationMs`, `inputTokens`, `outputTokens`, `errorCode`, `schemaVersion`（=1） | 实时反映 Commander 咨询 Specialist 的真实执行状态；与同 `callId` 且 `toolType='team_consultation'` 的普通工具事件去重。 |
| `TEAM_PLAN`（`team_plan`） | `TeamPlanEvent` / `SseTeamPlanEvent` | `sessionId`, `teamId`, `planId`, `planHash`, `version`, `kind`（`PROPOSED` / `APPROVED` / `REJECTED` / `STEP_STARTED` / `STEP_COMPLETED` / `STEP_FAILED` / `STEP_SKIPPED` / `STEP_NEEDS_REPLAN` / `STEP_STALE` / `STEP_INTERRUPTED` / `PAUSED` / `PAUSED_NEEDS_REPLAN` / `COMPLETED` / `PARTIALLY_FAILED` / `FAILED` / `CANCELLED`）, `executionMode`, `stepId`（可空）, `specialistHandle`（可空）, `status`, `completedSteps`, `totalSteps`, `durationMs`, `errorCode`, `summaryPreview`（≤1KB）, `payloadJson`（String：承载提案步骤清单/授权范围/验收对照等结构化 JSON，符合 `core-ng` 约束）, `schemaVersion`（=1） | 覆盖 Plan 提案、审批、逐步骤执行、`STALE`/重规划与交付验收对照全生命周期；按单事件聚合类型，避免事件枚举爆炸。 |

> **为什么收敛为 2 个而不是 5 个一等公民 `EventType`**：既满足「强类型协议 + 独立表/历史结构 + 跨端明确契约」，又把新增 `EventType` 带来的 10 处链路维护面控制在最小规模。所有文本预览字段仍硬截断至 ≤ 1KB，避免膨胀 PG `chat_messages`（参考 `SessionHistoryHelper.java:18-23` 的 UAT 761MB/782MB 存储教训）。

#### 2) `core-ai` 工具向一等公民事件的发射通道

因为不再复用 `CustomEventEmitter`（其仅能构造 `CustomEvent`），且 `ExecutionContext` 没有通用 `dispatch` 方法，本设计**镜像仓内既有 `WaitEventListener`（`ai.core.tool.wait.WaitEventListener:1-14`、`ExecutionContext.java:88`、`InProcessAgentSession.java:126`）**：
- 在 `core-ai` 新增函数式接口 `TeamEventListener`（`ai.core.agent.team.TeamEventListener`，方法 `void onEvent(AgentEvent event)`），挂在 `ExecutionContext.teamEventListener`；
- `InProcessAgentSession` 初始化时调用 `context.setTeamEventListener(this::dispatch)`；
- `ConsultSpecialistTool`、`ProposeTeamPlanTool`、`TeamPlanExecutor` 统一通过 `context.getTeamEventListener()` 发射 `TeamConsultationEvent` / `TeamPlanEvent`（无会话单测环境为 `null` 时优雅跳过），**保持 `core-ai` 零 server 依赖**。

#### 3) 一等公民事件完整 10 处触点登记清单（缺一处即静默丢事件）

除 §10.2 指出的 5 处主触点外，v0.3 复读源码后补齐另外 5 处漏改即静默丢事件的真实断口（完整 10 处）：

| # | 触点文件（已核实路径） | 必须修改内容 | 漏改后果 |
|---|---|---|---|
| 1 | `core-ai-api/.../session/EventType.java` | 新增 `TEAM_CONSULTATION`、`TEAM_PLAN`（带 `@Property`） | 编译/协议缺失 |
| 2 | `core-ai-api/.../session/` 与 `sse/` | 新增 `TeamConsultationEvent`、`TeamPlanEvent` 及 `SseTeamConsultationEvent`、`SseTeamPlanEvent` | 无法传输 |
| 3 | `core-ai-api/.../session/AgentEventListener.java` | 新增 `default void onTeamConsultation(...)` 与 `default void onTeamPlan(...)` | 监听链不可接入 |
| 4 | `core-ai/.../session/SessionEventDispatcher.java:30-53` + `ExecutionContext.java:88` + `InProcessAgentSession.java:126` | 绑定 `teamEventListener`；`SessionEventDispatcher.dispatch` 的 `switch` 补齐两分支 | **落入 `default -> {}` 全链路静默丢失** |
| 5 | `core-ai-server/.../web/sse/SseEventBridge.java` | 覆写 `onTeamConsultation`、`onTeamPlan` 并 `eventPublisher.publish` | SSE 客户端完全收不到 |
| 6 | `core-ai-server/.../messaging/SseEventHelper.java:32-49`（`TYPE_MAP`）**与** `:54-72`（`EVENT_CLASSES`） | **两张映射表同时登记**；并新增穷举单测 `EventType.values() ⊆ EVENT_CLASSES.keySet()` | **漏一处即跨 Pod 转发被 `SseEventCodec` 静默丢弃（与既有 `AGENT_WAIT` 缺陷同源）** |
| 7 | `core-ai-server/.../domain/ChatMessage.java` + `ChatMessageService.java` + `SessionHistoryHelper.java` + `core-ai-api/.../Message.java` | `ChatMessage` 与 `Message` 显式增加 `teamConsultations` / `teamPlans`（或强类型 `teamEvents`）持久化与历史还原 | 刷新页面后全部咨询/Plan 卡片消失 |
| 8 | `core-ai/.../session/transcript/TranscriptRecorder.java:228-317` + `TranscriptKinds` | 覆写 `onTeamConsultation`、`onTeamPlan` 写入 `.events.jsonl` | CLI/Desktop 会话重载丢失团队卡片 |
| 9 | `core-ai-cli/.../listener/BaseEventListener.java` + `cli/appserver/EventBridge.java:36-158` | CLI 覆写渲染；`EventBridge` 透传到 Desktop | CLI 无进度输出、Desktop 收不到事件 |
| 10 | `core-ai-frontend/src/api/session.ts` + `pages/chat/Chat.tsx` + `pages/chat/utils.ts` | 新增 TS 事件类型、`Chat.tsx` reducer 分支与 `utils.ts` 历史还原 | Web 实时流与历史页均不显示卡片 |

#### 4) 滚动升级与特性开关纪律

核实 `SseEventCodec.java:29-31`：旧版服务端 Pod 收到含未知 `EventType` 名称的 Redis 广播时，`EventType.valueOf(...)` 抛异常并返回 `null` 静默丢事件。因此改为一等公民事件后**必须遵守发布纪律**：
- 服务端引入全局/租户级特性开关 `team.enabled`（默认 `false`）；
- **先完成全部服务端 Pod 滚动升级（确认集群内 0 旧版 Pod），再开启 `team.enabled`**；
- 老 Web 前端（`Chat.tsx:964-1441`）与老 CLI（`BaseEventListener`）对未知一等公民 `EventType` 均静默忽略不报错，普通 `tool_start`/`tool_result` 与纯文本正文照常可见。

---

## §5 关键机制详解

本节逐条严格回答需求规格中的 Q6–Q24。

### 5.1 咨询（Consultation）建模、检测与并发（回答 Q6–Q10）

#### 1) 咨询建模三种候选方案对比（Q6）

| 评估维度 | 方案 A：复用 `TaskTool`（`task`）加元数据 | **方案 B（推荐）：新增专用工具 `consult_specialist`** | 方案 C：运行时结构化输出原语（非 Tool Call） |
|---|---|---|---|
| **可检测性** | 中：需解析 `task` 参数并在 `TaskTool` 中区分普通子任务与团队专家咨询，易混杂 | **极高**：独立工具名 `consult_specialist`，100% 确定性拦截与事件归类 | 低-中：依赖模型输出特定 XML/JSON 块，流式切分与格式容错脆弱 |
| **可审计性** | 中：与一般后台子任务混在同一统计口径 | **极高**：独立工具参数契约、独立 Trace 属性与咨询指标 | 差：绕过 `ToolExecutor`、`ServerPermissionLifecycle`、`ChatMessage.tools` 审计链路 |
| **上下文隔离** | 高（`TaskTool.buildSubContext` 已有独立上下文） | **高**：复用独立 `subContext` 构造逻辑，彻底规避 `SubAgentToolCall.java:118-147` 原地改写父 context 隐患 | 高（若独立起子循环），但需重造整套工具调用与取消桥接 |
| **失败处理** | 中：与 `SubagentThread` 续跑耦合，错误文案面向通用 coding subagent | **高**：明确定义 `SPECIALIST_NOT_FOUND`、`SPECIALIST_UNAVAILABLE`、`DEPTH_EXCEEDED`、`CYCLE_DETECTED`、`BUDGET_EXHAUSTED` 结构化结果 | 差：格式错误无法走标准 `tool_result` 重试纠正闭环 |
| **对模型能力要求** | 低（标准 function calling） | **低（标准 function calling，参数仅 3 个字段）** | 高（要求模型在普通回复中严守私有控制协议且不与正文混淆） |
| **实现成本** | 中（修改已有高频核心工具 `TaskTool`，回归风险高，且 Server 的 `AgentDefinition` 体系不走 `AgentProfile`） | **低-中（增量新类，不破坏 `TaskTool` 与 `SubAgentToolCall`）** | 高（改动 `Agent.runTurnsLoop` 与流式解析核心路径） |

**推荐结论：采用方案 B（`ConsultSpecialistTool`，工具名 `consult_specialist`）**。
- 工具入参：`specialist`（必填，团队成员 `handle`）、`question`（必填，咨询问题与所需输出格式）、`context`（可选，Commander 提炼的必要背景摘要，限长 8KB）；
- 底层组装：服务端复用 `SubAgentAssembler.buildSubAgent`（`SubAgentAssembler.java:131-145`）懒构建 Specialist，CLI 复用 `AgentProfile` 工厂；
- 关键实现铁律：**每次咨询必须构造全新子 `ExecutionContext`**（参考 `TaskTool.java:310-340`），设置 `parentCallId = context.getCurrentToolCallId()`、`runBudget = context.getRunBudget().childScope()`、独立子 `CancellationToken`，严禁原地修改父 `ExecutionContext`。

#### 2) 系统如何可靠识别「真咨询」并拦截「自问自答」伪咨询（Q7）

建立**两级信号优先级模型**：

| 优先级 | 信号来源 | 判定语义 | 误判 / 漏判情形与处置 |
|---|---|---|---|
| **Level 1（权威信号）** | 运行时执行 `consult_specialist` 工具，通过 `TeamRoster` 校验并启动真实 Specialist Agent | **确认发生真实咨询**，生成唯一 `consultation_id`，按真实生命周期发出 `EventType.TEAM_CONSULTATION`（`STARTED → COMPLETED/FAILED`） | **零误判**（只有真实调用才会触发）。**漏判可能**：模型懒得调工具而在正文里自己编造 `@specialist 认为……`；通过下方反自问自答策略治理。 |
| **Level 2（文本信号）** | `TeamMentionScanner` 在 Commander 正文中识别到白名单 `@handle` | **仅为文本提及（Mention）**，只触发前端 `@specialist` 徽章渲染与服务端指标/审计记录（**不再发 SSE 事件，绝不伪造咨询事件**） | 不会把正文提及误报为「系统正在咨询」；同时把 `consulted_in_turn` 布尔位写入服务端指标与审计日志，供监控与离线评测区分「已真实咨询后的引用」与「未咨询的纯提及」。 |

**防止模型「在正文里写 `@specialist` 并自问自答」的三道防线**：
1. **Prompt 硬约束**：Commander 系统附录明确指令：「在未调用 `consult_specialist` 获取真实回复前，严禁替任何 Specialist 发言、转述或猜测其意见；仅可提及拟咨询对象或转述本轮真实工具返回的结论」。
2. **UI 视觉严格分离**：真实咨询呈现为**带耗时、状态与可展开摘要的独立 Consultation Card**（由 `TEAM_CONSULTATION` 一等公民事件驱动）；正文 `@specialist` 仅呈现为**轻量行内标签**（无「已咨询」勾选态）。用户一眼就能分辨模型有没有真正去问专家。
3. **可观测告警（P1）**：若某轮服务端 `TeamMentionScanner` 检测到 `consulted_in_turn == false` 且文本包含引用/结论模式（供离线评测 Grader 抽检），计入 `unbacked_specialist_citation_rate` 指标，用于迭代 Prompt 或升级 Commander 模型。

#### 3) 咨询 SSE 事件生命周期与 `tool_start`/`tool_result` 去重（Q8，按 D3 改更新）

- **生命周期状态机与事件发射落点**：`STARTED`（`ConsultSpecialistTool.execute` 校验 `handle` 通过、即将启动 Specialist 前）→ 终态二选一：`COMPLETED`（Specialist 返回正常输出）或 `FAILED`（超时、取消、超预算、Specialist 不可用或内部异常）。**保证成对闭合**（放在 `try/finally` 中，永不出现悬空 `STARTED`）。
- **明确发射机制（镜像 `WaitEventListener`）**：`ConsultSpecialistTool`、`ProposeTeamPlanTool`、`TeamPlanExecutor` 均位于零 server 依赖的 `core-ai` 模块，统一通过 `context.getTeamEventListener()`（由 `InProcessAgentSession` 绑定为 `this::dispatch`，与 `WaitEventListener` `ExecutionContext.java:88` / `InProcessAgentSession.java:126` 同源）直接发射强类型一等公民事件 `TeamConsultationEvent` / `TeamPlanEvent`，不复用 `CustomEventEmitter`；预览摘要仍硬截断至 ≤ 1KB 控制存储与带宽体积；若运行于无会话通道的纯单元测试环境（listener 为 `null`），优雅跳过事件发射而不抛错。
- **与 `tool_start` / `tool_result` 避免 UI 出现两份的精确机制**：
  1. `ConsultSpecialistTool` 将自身 `sourceType` 设为固定值 `team_consultation`（复用 `ToolCall.getSourceType()`）；
  2. `ServerPermissionLifecycle`（`:146,222`）与 `SseEventBridge`（`:94,113`）**已经原样透传** `toolType` 到 `SseToolStartEvent` 与 `SseToolResultEvent`；
  3. 同步发射的一等公民 `TeamConsultationEvent`（`EventType.TEAM_CONSULTATION`）携带相同的 `callId`；
  4. **新版客户端（Web / Desktop / CLI）渲染规则**：当收到 `tool_type === 'team_consultation'` 的 `tool_start` / `tool_result` 时，不渲染通用工具折叠块，统一由关联同 `callId` 的 `TEAM_CONSULTATION` 事件渲染专属「咨询专家卡片」；
  5. **老版客户端降级规则**：不认识 `team_consultation` 事件类型，自动静默忽略，同时正常渲染通用 `tool_start` / `tool_result`，用户依然能看到发生了调用，绝不白屏也绝不双份展示！

#### 4) 嵌套咨询、深度上限、循环检测与预算传播（Q9）

- **深度上限**：**P0–P1 硬性限定 `maxConsultationDepth = 1`**（用户已拍板 D7=A）。**实现落点**：因为 Server 侧 Specialist 由 `SubAgentAssembler.buildSubAgent`（`SubAgentAssembler.java:131-145`）按自身 `AgentDefinition` 独立装配（不走 `TaskTool.inheritedToolRegistry` 继承父工具集），所以不能依赖 `ToolRegistry.excludeTools` 兜底；明确由 `TeamSessionAssembler` / `ServerTeamSpecialistRunner` 在装配 Specialist 的 `ToolRegistry` 时**根本不向其注入 `ConsultSpecialistTool` 与 `ProposeTeamPlanTool`**（仅在 CLI 侧若发生工具集继承时以 `excludeTools` 作二次防线）。这从根源上消灭了 E2 中的多代理互咨死循环。
- **P2 可选二级嵌套防护**：若未来开放 `maxConsultationDepth = 2`，在 `ExecutionContext` 中传递不可变 `List<String> consultationChain`（如 `['commander', 'sec-expert']`）：
  - 发起前检查：`chain.size() >= maxDepth` → 返回 `CONSULTATION_DEPTH_EXCEEDED`；
  - 环检测：`chain.contains(targetHandle)` → 返回 `CONSULTATION_CYCLE_DETECTED`。
- **预算传播**：
  - 复用 `RunBudget.childScope()`（`RunBudget.java:90-92`），与父级共享原子 `BudgetLedger`（`BudgetLedger.java:12-81`），并发调用不会超额双花；
  - 为防止单个话痨 Specialist 耗尽整团预算，新增 `TeamBudgetPolicy` 派生子上限：单次咨询最大轮次默认 `min(specialist.maxTurns, 8)`、单次咨询超时默认 `min(specialist.timeoutSeconds, 120s)`、单次咨询软上限不超过当前剩余预算的 `25%`（且永远保留 `commanderBudgetReserveRatio = 15%` 给 Commander 最终汇总）。

#### 5) 并发咨询的线程安全与运行时约束（Q10）

基于 §3.1 源码核实，得出四条硬约束：
1. **Session Turn 串行假设保持不变**：`TurnDriver`（`TurnDriver.java:32-68`）继续串行执行 Commander 的每个 Turn；并发发生在 **Commander 单次 Turn 内部**（一次发出多个 `consult_specialist` 工具调用）或 **Plan 执行器阶段**，绝不打破 `InProcessAgentSession` 的单活 Turn 不变量。
2. **Specialist 会话模型与线程安全（落地 D10 推荐 A）**：`Agent` / `Node` 持有非线程安全 `nodeMessages`（`Node.java:58`）与 `lastLLMSpanContext`（`Agent.java:76`），严禁并发操作同一 `Agent` 实例。本设计将两条路径明确分离：
   - **咨询路径（Consultation）走 `SubagentThread`（`ContextPolicy.SESSION`）**：同一会话内每个 `specialist_handle` 对应一条带标识的 `SubagentThread`（支持多轮连续追问同一专家），复用 `SubagentThread.tryStart()` CAS 门控（`SubagentThread.java:119-121`）确保对**同一 `handle` 的并发调用强制串行排队或返回 `SPECIALIST_BUSY`，不同 `handle` 之间自由并发**；为防上下文无限膨胀，增设线程级 token 硬上限（默认 `maxConsultationThreadTokens = 32_000`）与显式 reset 语义（`consult_specialist` 支持可选 `reset_thread: true`，或超限时自动归档并开启新线程）。
   - **必须明示的服务端持久化现状（源码实读核实）**：`SubAgentAssembler.java:245-246` 调用 `persistenceProviders.getDefaultPersistenceProvider()`，而 `AgentBootstrap.java:89-108` 从未调用 `setDefaultPersistenceProviderType(...)`，导致 `PersistenceProviders.java:18-20` 恒返回 **`null`**；进而 `SubagentThreadRegistry.java:108-228` 的 `persist` / `persistAll` / `evictIfNeeded` / `ensureIndexLoaded` 全为 no-op。**真实后果**：服务端当前 `SubagentThread` **仅在同 Pod 存活内存中续聊**，一旦 Pod 重启或经 `SessionRebuildManager` 重建会话，Specialist 咨询子线程上下文归零（Commander 侧聊天历史与工具摘要仍在，仅 Specialist 内部线程记忆重置）。P0 显式声明此边界、不伪装跨重启持久；P1 视业务需要再补服务端 PG `PersistenceProvider` 实现。
   - **Plan 执行路径（Execution）每次新起隔离运行体**：每个 Plan 步骤在 Server 端作为独立 child `AgentRun` 启动（复刻 `StoreAgentRunGateway.java:102` 模式），在 CLI 本地模式作为独立 `FRESH` `Agent` 实例运行；绝不复用会话 `SubagentThread`，彻底与用户新消息串行 Turn 解耦，步骤间严格靠经验证的 Step Artifact 串联（对齐 D10 与 D12-A）。
3. **严禁复用 `ToolOrchestration` 现有的 fail-fast 并发组**：核实 `ToolOrchestration.java:139,172` 中 `errored` 是 `runBatchConcurrently` 全批共享的局部 `AtomicBoolean`，只要同组有一个工具失败，其余工具即被 `Skipped`。若 Commander 同时咨询 `@db-expert` 和 `@sec-expert`，`@db-expert` 超时不该导致 `@sec-expert` 被强行跳过！
   - **最小改法落点**：在 `ToolCall`（`ToolCall.java:319-355`）新增 `private Boolean failFast = Boolean.TRUE;`、`public boolean isFailFast()` 及 `Builder.failFast(Boolean)`（默认 `true`，零影响全部既有工具）；`ConsultSpecialistTool.Builder.build()` 显式设 `.failFast(Boolean.FALSE)`；`ToolOrchestration.runBatchConcurrently`（`:137-189`）在派发前计算 `boolean batchFailFast = batch.stream().map(this::resolveTool).allMatch(t -> t == null || t.isFailFast());`，当 `batchFailFast == false` 时跳过 `errored.get()` 短路检查与 `errored.set(true)` 置位，并按 `TeamPolicy.maxParallelConsultations`（默认 3、上限 ≤ 5）控制并发度。
4. **独立 `ExecutionContext` 与 OTel Context 传播**：并发子线程中须像 `ToolOrchestration.java:163,171` 一样捕获并 `makeCurrent()` 父 OTel `Context`，确保每个并发 Specialist 的 Span 正确挂在 Commander 触发它的 LLM Span 之下。

---

### 5.2 正文 `@mention` 检测（回答 Q11–Q14）

#### 1) 本质判定与三种候选方案对比（Q11）

需求原文：「在正文提到 specialist agent 的时候也要能检测到，然后显示 `@specialist agent`（这个可能通过提示词做）」。

**架构判定**：正文 `@specialist` 本质是 **展示与引用识别层问题（Presentation + Metadata Layer）**，而不是执行协议层问题（执行协议层必须由 §5.1 的 `consult_specialist` 工具调用承载）。原因：自然语言正文天然具有歧义性（可能出现在讨论计划、转述建议、反问用户、举反例等多种语境），绝不能把正文出现 `@xxx` 当成自动触发专家执行的协议指令。

| 维度 | 方案 A：纯提示词约定 + 前端正则渲染 | **方案 B（推荐）：提示词规范 + 前端本地白名单渲染 + 服务端旁路纯观测指标** | 方案 C：结构化工具调用，正文只做展示 |
|---|---|---|---|
| **职责与一致性口径（单一渲染源）** | 仅前端渲染，无服务端观测 | **明确口径（不承诺两端逐字符共享同一规则）**：**前端本地白名单渲染是 UI 唯一显示源**（复用已核实的 `ChatMessagesPanel.tsx:307-314,523-549` Markdown 预处理扩展点，流式与历史重载同构）；服务端 `TeamMentionScanner` **仅产出内部指标与审计日志（不发 SSE 事件）**，用于统计提及频次与 `consulted_in_turn`，不驱动前端高亮，允许极端边角与前端存在轻微差异 | 强迫模型每次提名字都调工具，严重打断流畅写作并增加无谓延迟 |
| **流式体验** | 好（无额外服务端延迟） | **极好**：前端流式与完结均即时高亮，`text_chunk` 零延迟透传 | 差：正文被拆碎 |
| **可观测性与防自问自答** | 无法在服务端统计正文提及率与未咨询引用率 | **强**：服务端记录 `mentions[].consulted_in_turn` 与 `consultation_ids`，支撑防自问自答监控与离线评测 | 强但侵入正文体验 |
| **向后兼容** | 好（老端看到纯文本 `@handle`） | **极好**：老端照常看到可读的 `@handle`，新端渲染高亮徽章 + 悬浮展示专家角色与是否已咨询 | 差（老端看到怪异工具调用） |

#### 2) 前端扩展点（已核实）与流式 Chunk 边界处理策略（Q12）

流式 LLM 输出经常把 `@security-reviewer` 切成多个碎片（如 chunk1 = `建议请 @sec`，chunk2 = `urity-rev`，chunk3 = `iewer 复核`）。

**前端渲染落点（已核实 `ChatMessagesPanel.tsx` + `knowledgeCitations.ts` 既有先例）**：
- `core-ai-frontend/src/pages/chat/components/ChatMessagesPanel.tsx:307-314` 使用 `ReactMarkdown` 渲染 Agent 正文，并在入参前通过纯文本预处理函数 `linkifyKnowledgeCitations`（`knowledgeCitations.ts:118-151`）把知识库引用转为相对链接 `/knowledge/...`，再由 `agentMarkdownComponents.a`（`ChatMessagesPanel.tsx:523-549`）拦截渲染为内联交互徽章（相对路径天然通过 `rehypeSanitize` 默认白名单，无需改 `chatSanitizeSchema`）。
- **本设计直接复用同一模式**：新增 `linkifyTeamMentions(markdown, teamRoster)` 预处理函数，在跳过围栏代码块、行内反引号代码、URL、邮箱与已有 Markdown 链接目标的前提下，将命中会话 `teamRoster` 白名单的 `@handle` 转为 `[@handle](/team-member/<handle>)`；再在 `agentMarkdownComponents.a` 中拦截 `/team-member/` 前缀渲染交互式 Specialist 徽章。因为前端在流式阶段本就是将 `text_chunk` 累积到 `TextSegment.content` 后整体重渲染（`Chat.tsx:965-1002`），chunk 切碎的 `@sec` + `urity-rev` + `iewer` 在拼齐的瞬间即自动高亮，零缓冲卡顿、流式与历史重载完全同构！

**服务端纯观测扫描器 `TeamMentionScanner`（不发 SSE 事件、不参与前端渲染、不阻断 `text_chunk`）**：
1. 挂于 `InProcessAgentSession` 内的文本块观测路径，在本轮 `InProcessAgentSession.finishTurn()`（`InProcessAgentSession.java:284-300`）汇总输出结构化审计日志与观测指标（`team.mentions.total`、`unbacked_specialist_citation_rate`）并重置扫描器状态及本轮 `consultation_ids` 集合；按 **D3（改）**，不再发射 `team.mention` SSE 事件，节省传输与存储开销；
2. 维护轻量词法状态（`inFencedCodeBlock` / `inInlineCode` / `inUrlToken` / `atLineStart`）与最大长度为 `maxHandleLength + 2` 的滑动窗口缓冲 `pendingBuffer`，跨 chunk 识别封闭白名单中的 `@handle`；
3. **不依赖无来源的 `turn_id`**：因 `TextChunkEvent.java:9-29` 仅含 `sessionId` + `chunk` 且 `TurnCompleteEvent.turnId` 对 Web/CLI 客户端常为 `null`（`TurnCompleteEvent.java:51`），审计记录仅关联本轮已发生的 `consultation_ids`（`List<String>`）与布尔值 `consulted_in_turn`，服务于反自问自答监控与离线评测。
- **CLI 流式渲染说明**：终端按流式输出无法回改已打印字符，CLI 侧若需 ANSI 高亮，在 `OutputPanel` 局部遇到 `@` 时最多缓冲 `maxHandleLength + 1` 字符（遇空白/标点/非白名单前缀立即 flush），单次延迟 < 100ms 且对不以 `@` 开头的普通文本零延迟。

#### 3) 误判与防假阳性判定规则（Q13）

通过以下四条**全部为确定性**的规则组合，将误判率压至接近 0：

| 误判场景 | 示例 | 确定性排除规则 |
|---|---|---|
| **代码注解 / 装饰器** | `@Autowired`、`@Override`、`@NotNull`、`@dataclass` | **规则 1（封闭白名单）**：仅匹配当前 Team Roster 已注册的 `handle` 集合；且团队创建校验强制 `handle` 匹配 `^[a-z][a-z0-9_-]{1,31}$`（全小写），并内置常见语言关键字/注解黑名单告警。 |
| **邮箱地址** | `alice@security.com`、`ops@db-expert.io` | **规则 2（前导边界）**：`@` 的前一个字符不得属于 `[A-Za-z0-9._%+-]`；且命中后若紧跟 `.` + 域名后缀（如 `@db.com`），当 `handle` 后紧接 `\.[a-zA-Z]{2,}` 时排除。 |
| **URL 凭据或路径** | `https://user@host/path`、`https://x.com/@db-expert` | **规则 3（词法忽略区）**：处于 `https?://\S+` 令牌内部、围栏代码块（`` ``` `` / `~~~`）内部、行内代码（`` `...` ``）内部的所有 `@` 一律跳过。 |
| **前缀重叠与历史引用** | `@db` 误匹配 `@db-expert`；`> 你刚才问了 @db-expert` | **规则 4（后继边界 + 引用标记）**：`handle` 后继字符不得为 `[A-Za-z0-9_-]`（强制完整令牌最长匹配）；位于 Markdown `> ` 引用行内的命中默认跳过（或标记 `quoted = true` 不计入本轮活跃提及）。 |

#### 4) 与现有用户侧 `AtMentionParser` 的术语统一与防干扰（Q14）

核实 `AtMentionParser.java:16-43` 与 `Agent.java:136-152`：现有机制只针对**用户输入整条消息的开头**（`^@([\w-]+)\s+(.+)$`），经 `SyntheticMessageFactory.java:32-50` 改写为对 `task` 工具的直接调用。

| 维度 | 用户侧句首指令（既有） | Assistant 正文提及（新增） |
|---|---|---|
| **统一术语** | **User Direct Mention**（用户定向指令） | **Assistant Specialist Mention**（正文专家提及） |
| **作用方向** | User → Runtime（入站路由） | Commander Assistant → Client UI（出站展示与审计） |
| **匹配范围** | 仅用户消息首字符 `^@handle\s+...` | Assistant 正文任意合法边界位置 |
| **触发效果** | 路由/定向意图 | 纯展示高亮 + 服务端内部指标/审计记录，**零执行副作用、不发 SSE** |
| **在 Team 会话中的协同** | 在 Team 会话中，为避免 `Agent.isAtMention` 误去查 CLI 的 `AgentProfileRegistry` 并伪造 `task` 调用：**当会话绑定了 Team 时，禁用 `SyntheticMessageFactory` 伪造 `task` 路径**；若用户在句首写 `@specialist_handle <问题>`，将其保留为正常用户消息送给 Commander，并附加轻量意图提示（告知 Commander 用户显式点名优先咨询该 Specialist），始终保持 Commander 汇总与审批闭环不旁路（见决策 D5）。 | 始终由 `TeamMentionScanner` 识别并供 UI 高亮。 |

---

### 5.3 计划（Plan）与用户审批机制（回答 Q15–Q17）

#### 1) Plan 数据模型与核心不变量（Q15）

**选型：采用「以扁平步骤列表 + `depends_on` 表达的有向无环图（DAG）」**（而不是嵌套的 `SequentialGroup` / `ParallelGroup` 树）。

**理由**：
1. 表达力严格更强：列表 + `depends_on` 天然覆盖纯顺序（链式依赖）、纯并发（无依赖或同前置依赖）以及任意菱形依赖（`D` 同时依赖 `B` 与 `C`），嵌套分组树无法表达菱形依赖；
2. 模型生成可靠性更高：LLM 生成扁平数组 `[{step_id, specialist, instruction, depends_on}]` 的 Schema 遵循率远高于深层递归嵌套 JSON。

**Plan 核心字段（P0 单层顺序与 P1 并发 DAG 共用同一 Schema）**：
- 顶层：`plan_id`、`version`、`plan_hash`（canonical JSON SHA-256，覆盖全部步骤、授权范围、资源声明及 `carried_over_steps` / `rerun_steps`）、`execution_mode`（P0 固定 `sequential`，P1 支持 `dag`）、`title`、`goal_summary`、`steps[]`、`max_parallelism`（P0 固定 1，P1 受团队策略上限钳制）、`replan_count`（上限 `maxReplans=2`）、`last_replan_reason`、`superseded_by_plan_id`、`carried_over_steps[]`、`rerun_steps[]`（R-15 修订版重规划显式声明）；
- 单步 `TeamPlanStep`：`step_id`（如 `s1`、`step_1`）、`title`、`specialist`（团队 `handle` 或 `commander`）、`instruction`（清晰自包含指令）、`authorization_scope`（`StepAuthorizationScope`，R-13 必填受控授权范围，默认 `READ_ONLY`）、`resource_claims`（P1 可选 `List<StepResourceClaim>`，R-17 并发写冲突声明）、`verify_after_write`（布尔，R-14 写配置/状态类步骤要求写后回读）、`parallel_group`（P1 可选波次标识；P0 恒为每步独占单成员组）、`depends_on`（`List<String>`；P0 按声明顺序隐式链式依赖 `s_{i}` 依赖 `s_{i-1}`，拒绝非顺序复杂边；P1 全面放开显式 DAG 依赖）、`acceptance_criteria`（明确验收条件，回应 MAST A1 与 R-16）、`on_failure`（三值枚举：`FAIL_BRANCH` / `CONTINUE_BEST_EFFORT` / `ESCALATE_TO_REPLAN`，默认 `FAIL_BRANCH`，落地 D11）、`status`（`PENDING` / `RUNNING` / `COMPLETED` / `FAILED` / `SKIPPED` / `CANCELLED` / `NEEDS_REPLAN` / `STALE` / `INTERRUPTED`——其中 `CANCELLED`/`NEEDS_REPLAN`/`STALE`/`INTERRUPTED` 留在 Plan 层不进入 `NodeFactStatus`）。

**强制不变量（`propose_team_plan` 校验不通过则当场返回错误让 Commander 修正，绝不推给用户审批）**：
1. `steps` 非空且数量 `1 <= steps.size() <= maxPlanSteps`（默认 20）；
2. `step_id` 满足 **`^[A-Za-z_][A-Za-z0-9_]{0,31}$`** 且在 Plan 内全局唯一（与 `ai.core.workflow.engine.GraphValidator.java:19` 的 `NODE_ID` 严格一致，禁止连字符 `-` 或数字开头，详见 §9.3）；
3. `depends_on` 中每个 ID 均存在于本 Plan 的 `steps` 且不含自环；
4. 委托 `ai.core.workflow.engine.GraphValidator` 验证**严格无环（DAG）**（多根时由校验器合成 `__plan_root__` 满足单入口不变量）；
5. 每个 `specialist` 必须是当前 Team Roster 中的可用成员 `handle`（或显式 `commander`）；
6. 每个步骤的 `authorization_scope` 合法且 `allowed_tool_names` 为目标 Specialist 可用工具子集（R-13）；若属 `version > 1` 的重规划修订版，不得把 `STALE` 步骤静默纳入 `carried_over_steps`（R-15）；
7. 审批通过后 `plan_spec`（含 `authorization_scope`、`resource_claims` 与 `carried_over_steps`/`rerun_steps`）冻结于 `plan_hash` 不可原地修改，任何修改必须生成 `version + 1` 并重新进入 `AWAITING_APPROVAL`。

#### 2) 与现有 `write_todos` / `PlanUpdateLifecycle` 的关系（Q16）

核实 §3.1：`write_todos` 是单 Agent 自由进度清单，`PlanUpdateLifecycle` 只从其参数反解析扁平 `(content, status)`。若在 Team 会话里同时暴露 `write_todos` 和 `propose_team_plan`，模型会困惑该用哪一个，UI 顶部也会出现两份互相打架的进度面板。

**明确边界与统一方案**：
1. **Team 会话中从 Commander 工具集自动排除 `write_todos` 与 `task_create/update`**（利用 `ToolRegistry.excludeTools` 既有能力，见 `TaskTool.java:80`），避免模型认知分裂；
2. **单一真相源**：`app.team_plans` 是 Team 计划的唯一权威状态；
3. **UI 单一展示位与旧端投影**：新前端按一等公民事件 `EventType.TEAM_PLAN` 渲染结构化 Plan 卡片与进度条；为了兼容未升级的 CLI 进度条，运行时可在每步状态变化时**单向投影**一份只读 `PlanUpdateEvent`（将 `step.title + (@handle)` 映射为 `TodoItem`），反向绝不回写。

#### 3) 用户审批机制设计（Q17）

基于 §3.1 核实的 `PermissionGate` 五大硬伤（`autoApproveAll=true` 跳过、`isSubagent()` 跳过、`DENY` 强杀整轮 Turn、内存 300s 超时且重启丢失、接口缺少 owner 校验），**坚决不复用 `PermissionGate` 做 Plan 审批**，改为**持久化跨 Turn 提案审批（Proposal Approval Gate）**：

1. **提交流程**：Commander 调用 `propose_team_plan` → 校验 DAG、授权范围、资源冲突与 `STALE` 不变量 → 写入 PG `app.team_plans`（状态 `AWAITING_APPROVAL`，同一会话若已有未审批旧提案则自动将旧提案置为 `SUPERSEDED`）→ 经 `TeamEventListener` 发射 `EventType.TEAM_PLAN(kind=PROPOSED)` → 工具返回 `PROPOSAL_AWAITING_USER_APPROVAL` 并提示 Commander 简洁呈现摘要（含每步授权范围）并**结束本 Turn（会话回到 IDLE）**。
2. **审批端点与并发/权限安全**：
   - 新增 `POST /api/sessions/{sessionId}/team/plans/{planId}/decision`，请求体：`{decision: 'APPROVE' | 'REJECT', plan_hash, comment?}`；
   - **归属者强校验（多端防越权）**：服务端首先执行 `readableSessionMeta(sessionId, userId, true)`（复用 `AgentSessionWebServiceImpl.java:254-267`），强制要求 `AuthContext.userId` 等于 `meta.userId`；非会话所有者一律返回 `403 Forbidden`；
   - **幂等与防并发双批**：PG 条件更新 `UPDATE app.team_plans SET status = ?, approved_by = ?, approved_at = now() WHERE id = ? AND session_id = ? AND status = 'AWAITING_APPROVAL' AND plan_hash = ?`；多端同时点击只有 1 次受影响行数为 1，其余返回 `409 Conflict`；审批后任何对步骤指令或 `authorization_scope` 的修改都会使 `plan_hash` 失效并返回 `409`，强制走 `version + 1` 重审。
3. **审批粒度**：
   - P0/P1 默认采用**整份 Plan 一次性审批**（同时批准「步骤清单 + 每步 `authorization_scope` 授权上限」）；
   - P2 可按需在 Plan 级别提供「批准全部 / 单步审批模式」选项。
4. **超时与进程重启处理**：
   - **进程重启 / Pod 漂移**：因审批状态落库 PG 且当前 Turn 已正常结束，重启后用户打开会话从 `GET /api/sessions/{sessionId}/team/plans/active` 或历史消息即可看到待审批卡片，点击「批准」后由 `SessionRebuildManager` 自动重建会话并拉起执行，**零状态丢失**；
   - **审批过期**：默认 24 小时未响应由后台清理或读时标记 `EXPIRED`（可配），不长时间阻塞任何线程；若用户在未点按钮的情况下直接发消息说「把第 2 步改一下」，Commander 读取到存在 `AWAITING_APPROVAL` 提案，自动重新生成 `version + 1` 提案替换旧提案。

#### 4) 步骤级授权边界机制（机制级设计，回应 R-13）

审批只批准「步骤集合」而不收敛「每步能做到哪一步」，会导致执行边界完全由 Specialist 自身 `AgentDefinition` 决定（用户批了只读核查，专家却直接写文件或推 PR）。与 D2「委派必须写进系统而非提示词」同源，授权边界必须由**权限层**强制收窄，绝不能只写进 prompt：

1. **状态、不变量与迁移影响**：
   - 在 `TeamPlanStep` 上增加受控强类型字段 `StepAuthorizationScope`（**禁止自由文本**），随 `plan_spec JSONB` 冻结进 `plan_hash`（V74 零新增表）：
     - `permission_mode`（封闭 3 枚举，默认 `READ_ONLY`）：`READ_ONLY`（仅只读检索/查询工具）、`WORKSPACE_WRITE`（允许工作区读写与本地测试，禁止外部系统副作用）、`EXTERNAL_ACTION`（允许调用显式白名单内的外部写工具）；
     - `allowed_tool_names`（可选 `List<String>`）：进一步收窄为 Specialist 既有工具集的显式子集；
     - `forbidden_actions`（封闭 5 枚举集）：`GIT_PUSH`、`MERGE_PR`、`DEPLOY_RELEASE`、`DELETE_EXTERNAL_DATA`、`SEND_EXTERNAL_MESSAGE`；
     - `allowed_resource_prefixes`（**P1 启用**，受控前缀列表，如 `repo:core-ai/docs/`、`dataset:sales_*`）。
   - **冻结不变量**：任何放宽或修改 `authorization_scope` 的行为都必须产生 `version + 1` 新提案并经用户重新批准，原 `plan_hash` 立即失效。
2. **谁执行、在哪执行（模块边界与源码落点）**：
   - 全部落于 `core-ai` 的 `ai.core.agent.team.plan`（满足 CLI 本地执行 D9，且零触碰 `ai.core.workflow.engine` 纯核）。
   - **为什么不能依赖 `ServerPermissionLifecycle`**：实读核实 `ServerPermissionLifecycle.java:179-180` 不仅对 `autoApproveAll=true` 放行，更对 **`executionContext.isSubagent()` 无条件返回 `true`**（哪怕 CLI 关掉 `autoApproveAll` 也不查 `permissionStore`）。因此必须设立**两道不可旁路的独立权限层**：
     - **第一道（装配期收窄，`TeamStepToolFilter`）**：构建步骤 Specialist 的 `ToolRegistry` 时，按 `permission_mode`、`allowed_tool_names` 与 `forbidden_actions` 直接剔除超范围工具（例如 `READ_ONLY` 根本不装配 `write_file`/`edit_file`/`run_command` 写工具或非只读 MCP 工具，从源头杜绝调用）；
     - **第二道（执行期门禁，`TeamStepAuthorizationLifecycle extends AbstractLifecycle`）**：直接挂在步骤 Specialist 的 `Agent` 生命周期链上，在 `beforeTool(FunctionCall, ExecutionContext)` 中对工具名、命令动词与目标资源参数做确定性复核（例如拦截通过 shell/通用工具试图执行的 `git push` 或越界路径写），**无条件不跳过 `isSubagent()` 与 `autoApproveAll`**。实读确认 `ToolOrchestration.java:118-120` 在 `runBatchConcurrently` 前串行跑完同批全部 `beforeTool`，保证越界调用在批内任意工具执行前被截断。
3. **失败与越界语义**：
   - `TeamStepAuthorizationLifecycle.beforeTool` 检测到越界时，抛出专用受检/运行期异常 `StepScopeViolationException(stepId, toolName, target, allowedScope)`（**不抛 `ToolCallDeniedException`**，防止在 `InProcessAgentSession.java:236-241` 误杀整条 Commander 会话 Turn）；
   - `TeamPlanExecutor` 捕获 `StepScopeViolationException`，写入审计事件与结构化错误码 `STEP_SCOPE_VIOLATION`：若该步 `on_failure == ESCALATE_TO_REPLAN` 则置 `NEEDS_REPLAN` 并携带 `reason = SCOPE_INSUFFICIENT` 唤醒 Commander 起草放权修订提案；否则直接置 `FAILED`，**严禁静默降级或绕过放行**。
4. **可验收判据**：写入 §8.2 P0（`READ_ONLY` 步骤尝试写文件/执行被禁动作时被双层权限拦截并落盘 `STEP_SCOPE_VIOLATION`；审批后篡改步骤 `authorization_scope` 导致 `plan_hash` 校验失败返回 `409`）。
5. **反方与范围收缩**：若在 P0 引入复杂正则/表达式 ACL 语言（如给每个 API 参数写自定义策略），模型生成合法 Plan 的失败率会显著上升，用户审阅成本也过高；因此 **P0 严格收缩为「3 档 `permission_mode` + 5 项封闭 `forbidden_actions` + 可选工具白名单」**，细粒度 `allowed_resource_prefixes` 延至 P1（详见决策 **D13**）。

#### 5) 结果交付后的验收阶段（机制级设计，回应 R-16）

事前批准 Plan ≠ 事后验收结果；仅靠 §5.5-1 的「如实报告失败」无法回答「每条 `acceptance_criteria` 到底有没有证据支撑、哪些项尚未验证」。

1. **状态、不变量与分期切分**：
   - 定义确定性数据结构 `PlanAcceptancePackage`（落库于 V74 `app.team_plans.execution_state.acceptance_package`，无需新表）：包含 `planId`、`version`、`criteriaResults[]`（`{stepId, criterion, status: VERIFIED | UNVERIFIED | FAILED, evidenceRefs[], note}`）与显式 `unverifiedItems[]`。
   - **不变量**：任何声明了 `acceptance_criteria` 却缺少对应产物/回读/测试证据的步骤，**只能标为 `UNVERIFIED`（绝不默认标为 `VERIFIED`）**；处于 `FAILED`/`SKIPPED`/`STALE`/`INTERRUPTED` 的步骤强制落入 `FAILED` 或 `UNVERIFIED`。
   - **分期边界（写入 §8.1 与决策 D15）**：
     - **P0（非阻塞结构化验收对照）**：所有可运行步骤终结后，`PlanAcceptanceBuilder` 确定性生成 `PlanAcceptancePackage` 注入 Commander 汇总上下文，**强制 Commander 最终回复包含「验收对照与未验证项清单」**，并随 `EventType.TEAM_PLAN(kind=COMPLETED/PARTIALLY_FAILED)` 的 `payloadJson` 下发前端展示；不额外插入阻塞态；
     - **P1 尾 / P2（完整交互式逐项验收状态机）**：在 `app.team_plans.status` 启用 `AWAITING_ACCEPTANCE` → `ACCEPTED` / `RETURNED_FOR_REVISION`（复用 V74 `status VARCHAR(32)` 零改表），允许用户逐条接受或退回指定 `step_ids` 触发 `version + 1` 重规划或单步重跑。
2. **谁执行、在哪执行**：`PlanAcceptanceBuilder` 位于 `core-ai` 的 `ai.core.agent.team.plan`（纯确定性汇总，CLI 与 Server 共用）；P1 尾/P2 的交互式验收端点 `POST /api/sessions/{sessionId}/team/plans/{planId}/acceptance` 落于 `core-ai-server` 的 `TeamPlanWebServiceImpl`，强制复用 `readableSessionMeta(sessionId, userId, true)` 校验仅限会话所有者。
3. **失败与越界语义**：非会话所有者调用验收端点返 `403 Forbidden`；退回不存在的 `step_id` 返 `400`；退回动作不自动静默重跑带副作用步骤，而是复用 replan 状态机产出修订提案经用户确认。
4. **可验收判据**：写入 §8.2 P0（构造缺少证据的步骤 → `PlanAcceptancePackage.unverifiedItems` 非空，前端与 Commander 汇总均显式展示未验证项）与 P2（交互式退回指定步骤进入修订闭环）。
5. **反方与收缩**：对简单 2–3 步顺序任务强插「事前审批 + 事后点击确认验收」两道阻塞门会明显增加交互摩擦；因此 **P0 收缩为「非阻塞强制结构化验收对照 + 未验证项清单」**，把阻塞式 `AWAITING_ACCEPTANCE` 留给复杂交付场景的 P1 尾/P2（见决策 **D15**）。

---

### 5.4 审批后执行图调度、步骤上下文与中途插话（回答 Q18–Q20）

#### 1) 单层顺序模式（P0）与并发/依赖 DAG 模式（P1）的统一执行器设计（Q18）

审批通过后，由服务端注入一个受控的执行触发命令进入会话 `TurnDriver`（确保仍受会话单活 Turn 语义、SSE 通道与 `TurnStateRegistry` 管辖），交由确定性组件 **`TeamPlanExecutor`** 推进。

**执行器落点与引擎复用（D9 已拍板，2026-12-09，见 §10.4）**：`TeamPlanExecutor` 位于 `ai.core.agent.team.plan`（`core-ai` 模块内）。选择该落点的直接原因：用户要求 **Plan 执行必须能在 CLI 本地跑**，而 `core-ai-cli` 只依赖 `core-ai`（`build.gradle.kts:254`），不依赖 `core-ai-server`；`core-ai` 反向也不能依赖 `core-ai-server`。因此复用 server 的 DAG 纯核只能靠**把纯核搬进 `core-ai`**，不能在 `core-ai` 里 `import ai.core.server.workflow.engine`。搬迁边界：仅 `workflow/engine` 纯核（`WorkflowGraph`/`WorkflowNode`/`WorkflowEdge`/`Planner`/`Frontier`/`RunState`/`NodeFact`/`NodeFactStatus`/`EdgeVerdict`/`OutcomeKind`/`GraphValidator`/`DominatorValidator`，当前仅依赖 `java.util`）进入 `core-ai`；`WorkflowAdvancer`、`WorkflowJournal`、`WorkflowRun`/`WorkflowNodeRun` 与全部 executor 留在 server，**不做 Advancer 级 Full 泛化**（`TeamPlanAdvancer` 自建 `app.team_plans` 步骤日志）。

- **Plan 特有状态留在 Plan 层**：`CANCELLED` / `NEEDS_REPLAN`（§10.3 D11）/ `STALE`（R-15）/ `INTERRUPTED`（§9.2 崩溃恢复）均**不进入 `NodeFactStatus`**（维护 `WorkflowEnginePurityTest.java:29-42` 纯核不变量）。`TeamPlanAdvancer` 在纯核 fold 之外统一处置这些状态（取消短路、replan 停止派发、`STALE` 依赖失效传播、崩溃中断标记），保证纯核仍只认 `RUNNING` / `COMPLETED` / `SKIPPED` / `FAILED` 四态。
- **多根步骤需合成单一虚拟根**：`GraphValidator.validate` 要求图恰好有一个无入边节点（`GraphValidator.java:34-36`），而 Plan 在 P1 允许存在多个互不依赖的根步骤。`TeamPlanAdvancer` 在 fold 前须合成 `__plan_root__` 并连到全部无依赖步骤，不改动 `GraphValidator` 的单入口不变量。

**关键架构复用（按用户拍板 D6）**：P0 的「单层顺序模式」不另写一套独立执行器，而是 **P1 并发 DAG 模式的确定性退化形式**——复用同一个 `TeamPlanExecutor` 代码路径：
- **P0 退化约束**：`TeamPlanValidator` 在 P0 模式下将 `steps[0..n-1]` 规范化为严格线性链（`s_i` 仅依赖 `s_{i-1}`，`parallel_group` 恒为单成员，有效并发度 `effectiveMaxParallel = 1`），`TeamPlanExecutor` 每轮仅从 `readyQueue` 取出 1 个步骤执行完毕并落库后再推进下一步；
- **P1 能力解锁**：放开显式 `depends_on` 边与同波次 `parallel_group`，并将 `effectiveMaxParallel` 提升至 `min(plan.maxParallelism, teamPolicy.maxParallelPlanSteps)`（默认 3），同时启用 §5.4-5 的并发写冲突校验与 `StepResourceLockTable`，无需推翻或重写 `TeamPlanExecutor` 骨架与 `app.team_plans` 表结构。

| 模式 / 维度 | 确定性执行语义 |
|---|---|
| **就绪判定（依赖执行，P0 链式 / P1 任意 DAG）** | 委托 `ai.core.workflow.engine.Planner` 计算就绪前沿：当某 `PENDING` 步骤的所有 `depends_on` 均进入 `COMPLETED`（且非 `STALE`）时，进入就绪队列 `readyQueue`。 |
| **顺序执行（P0 交付）** | 若 `B depends_on [A]`（P0 声明顺序即隐式链式依赖），严格等 `A` 进入 `COMPLETED` 后才派发 `B`；若 `A` 进入 `FAILED`：按 `A.on_failure` 决定——默认 `FAIL_BRANCH` 将直接/间接下游级联标为 `SKIPPED`（`UPSTREAM_FAILED:A`）；`CONTINUE_BEST_EFFORT` 仅记失败并继续下游；`ESCALATE_TO_REPLAN` 转 `NEEDS_REPLAN` 并进入 §5.4-4 重规划闭环。瞬时故障（如 429/网络抖动）仅对 `permission_mode == READ_ONLY` 步骤允许最多 **1 次有界重试**。 |
| **并发波次执行（P1 交付）** | 从 `readyQueue` 按 `Semaphore(effectiveMaxParallel)`（默认 3，受 Team Policy 与全局槽位双上限约束）**并在 `StepResourceLockTable`（§5.4-5）获取读/写锁通过后**，并发提交到虚拟线程池；**无 fail-fast 误杀**——分支 1 失败不会中断无关分支 2，除非触发 `planCancellationToken` 或整份 Plan 进入 `PAUSED_NEEDS_REPLAN`。 |
| **取消传播与崩溃恢复（P0 交付）** | 用户按 Stop / 会话关闭 → 取消 `planCancellationToken` → 所有运行中 Specialist 的子 `CancellationToken` 同步取消，`PENDING` 步骤标 `CANCELLED`，PG 落盘 `CANCELLED`。**进程/Pod 崩溃重启语义（§9.2 落定）**：重启扫到仍处 `EXECUTING` 的 Plan 及未终结的 `RUNNING` 步骤时，一律标记为 **`INTERRUPTED`**，**绝不自动重跑未知副作用步骤**，需用户显式决定重跑或基于既有成果开修订版。 |
| **跨步骤数据传递（P0 交付）** | 每步完成后产出结构化 `StepExecutionResult(stepId, specialistHandle, status, summary, artifactRefs, writeVerificationEvidence, tokenUsage, durationMs)` 并持久化到 `app.team_plans.execution_state`。下游启动前必须先通过 `ArtifactHandoffVerifier`（§5.4-2）逐项验证上游 `artifactRefs` 可读性，仅注入直接上游摘要与已验证产物路径，绝不注入全量对话历史。 |

#### 2) 步骤执行主体、Step Artifact 交接可验证性与写后回读（Q19，机制级回应 R-14）

- **执行主体（对齐 D10 / D12-A）**：每步由 `step.specialist` 指定的 **独立隔离运行体**执行（Server 走独立 child `AgentRun`，CLI 走独立 `FRESH` `Agent`；若步骤标为 `commander` 则由 Commander 负责）；全部可运行步骤进入终态后，调度器连同 `PlanAcceptancePackage`（§5.3-5）一并回灌给 Commander 生成最终综合答复。
- **参数构造**：`TeamPlanExecutor` 为每个步骤构造固定模板输入：`[Team Goal] + [Current Step Instruction, Authorization Scope & Acceptance Criteria] + [Verified Upstream Dependencies Outputs & Artifact Paths]`，避免模型二次转述失真。
- **Step Artifact 三段可验证交接与写后回读机制（回应 R-14，堵住静默降级漏洞）**：
  1. **状态、不变量与迁移影响**：
     - 定义强类型 `StepArtifactRef(artifactId, stepId, kind, fileName, uri, sha256, byteSize, storageTier)`（`storageTier`: `LOCAL_WORKSPACE` / `SERVER_BLOB` / `SANDBOX_STAGED`），持久化于 V74 `execution_state JSONB`（零新增表）。
     - **三段独立确认不变量**：① **写入确认**（产出写入存储并计算 `sha256` 与 `byteSize`）；② **引用传递**（仅传递已落盘的 `StepArtifactRef`，超长正文截断至前 3,500 字符时**强制附加显式截断头** `[TRUNCATED: kept 3500/<total> chars; full content MUST be read from artifact <artifactId> at <path>]`，下游系统提示词明确声明「摘要不完整，涉及细节必须读取 artifact」）；③ **接收方可读确认**（下游步骤启动前运行可读性探针，确保目标执行环境真的能读到该字节流）。
     - **写后回读不变量**：当步骤声明 `verify_after_write = true`（如修改配置、写入外部文档/工单、更新规则开关）时，步骤完成前必须执行一次独立回读检查并产出 `write_verification_evidence(target, expectedDigest, actualDigest, matched)`；`matched == false` 或缺失回读证据均不允许标为 `COMPLETED`。
  2. **谁执行、在哪执行（模块边界与既有底座复用）**：
     - 在 `core-ai` 的 `ai.core.agent.team.plan` 定义 SPI **`StepArtifactStore`** 与门禁 **`ArtifactHandoffVerifier`**（不进 `ai.core.workflow.engine` 纯核，满足 CLI 本地执行）：
       - **CLI 本地适配器 `LocalWorkspaceArtifactStore`**：写入会话工作区确定目录（`.core-ai/sessions/<sessionId>/artifacts/<planId>/<stepId>/`），彻底规避 `ToolResultFileSaver.java:65-66` 依赖相对 cwd 漂移的问题；
       - **Server 端适配器 `ServerStepArtifactStore`**：上传产物到服务端 Blob/RunArtifact 生成 `ArtifactRef`（`ArtifactRef.java:15-55`），并在启动下游 child `AgentRun` 前**直接复用既有 `ArtifactStaging`（`ArtifactStaging.java:27-154`）+ `StagedFile`（`StagedFile.java:4`）**，通过 `StoreAgentRunGateway.java:102` 的 `WorkflowRunContext(traceContext, stagedFiles)` 将文件物化到下游 sandbox 的 `/tmp/inputs/<stepId>/<fileName>`；**严禁使用 `ToolResultFileSaver.java:54-56` 的写失败静默内联降级**。
  3. **失败与越界语义**：
     - 下游步骤启动前执行 `ArtifactHandoffVerifier.verifyReadable(step.dependsOn, upstreamRefs, targetEnv)`（核对存在性、读取权限、`byteSize` 与 `sha256`，Server 侧同时确认 sandbox staging 成功）；
     - 任一上游产物不可达、无权限或校验损坏，**立即阻断该下游步骤（不启动 LLM）**，落盘显式错误码 **`ARTIFACT_UNREADABLE(artifactId, reason)`**（按 `on_failure` 转 `FAILED` 或 `ESCALATE_TO_REPLAN`），**绝不允许静默退化为「只用 3,500 字摘要继续执行」**；
     - `verify_after_write = true` 的步骤若回读失败或无回读证据，强制落盘 `FAILED(WRITE_VERIFICATION_FAILED)`（或 `ESCALATE_TO_REPLAN`）。
  4. **可验收判据**：写入 §8.2 P0（注入缺失/无权/哈希损坏的 `StepArtifactRef` → 下游零 LLM 调用直接返 `ARTIFACT_UNREADABLE`；超长输出摘要必含 `[TRUNCATED...]` 标记；`verify_after_write=true` 回读不匹配显式失败）。
  5. **反方与范围收缩**：对 ≤ 4,000 字符且未声明文件产物的短文本步骤，如果强行走 Blob 落盘 + SHA-256 探针纯属无谓 IO 开销；因此**仅当步骤输出超过 4,000 字符发生截断，或步骤显式声明产出文件/报告类 Artifact 时，才触发三段外置与可读性探针**；短文本完整内联传递（无截断、零额外 IO）。总汇总回灌给 Commander 仍遵守 24KB 上限（「失败/`STALE` 详情优先 + 叶子节点优先 + 中间节点折叠」）。

#### 3) 执行中途用户插话 / 否决 / 修改 Plan 的语义（Q20）

衔接既有 `design-agent-mid-turn-steering.md`（`PendingUserInputQueue` 与 `ExecutionContext.hasWaitingUserInput()`）：

- **场景 A：用户在 Plan 执行期间点击 Stop / 取消**：立即触发 `planCancellationToken`，中断当前运行中的 Specialist（复用 `ToolExecutor` 中断语义），Plan 终态落盘为 `CANCELLED`，已完成的步骤成果保留在 `execution_state` 中，下一轮用户可基于已有成果继续。
- **场景 B：用户在 Plan 执行期间发送新文本消息（Mid-turn Steering）**：
  - 核实 `design-agent-mid-turn-steering.md:155-162` 指出普通单步工具会被 100ms 抢占取消；但对于**多专家并行 Plan**，粗暴强杀多个已执行一半的 Specialist 极易留下脏状态。
  - **推荐「步骤边界安全点抢占（Step-Boundary Steering）」**（借鉴 `ToolOrchestration.java:70-75` 的 wait-boundary 检查）：
    1. 用户消息进入 `PendingUserInputQueue`，`TeamPlanExecutor` 在**每批已派发步骤收尾 / 派发下一批新就绪步骤前**检查 `context.hasWaitingUserInput()`；
    2. 一旦检测到用户新消息：**立即停止派发剩余未开始的 `PENDING` 步骤**，将 Plan 状态置为 `PAUSED`，等待当前已在跑的步骤快速收尾（或若用户显式带「停止/取消」意图则立即取消），把「已完成步骤结果 + 剩余未执行步骤 + 用户插话内容」交回 Commander；
    3. Commander 读取用户意图后，可选择直接终止剩余任务、回答用户问题，或调用 `propose_team_plan` 提出修订版 Plan（`version + 1`）供用户重新确认。

#### 4) 退回重规划（Replan Escalation）与已完成步骤 `STALE` 语义（机制级落地 D11/D12 + R-15）

落实 §10.3 退回重规划硬要求与 R-15 对「前提失效后已完成步骤是否仍可信」的状态补齐：

1. **状态、不变量与迁移影响**：
   - `on_failure` 扩为三值枚举：`FAIL_BRANCH` / `CONTINUE_BEST_EFFORT` / `ESCALATE_TO_REPLAN`（默认仍 `FAIL_BRANCH`）；
   - 步骤状态增 `NEEDS_REPLAN`（步骤级退回）与 **`STALE`**（既往已完成步骤因前提推翻或上游结论变更而失效）；Plan 级增 `PAUSED_NEEDS_REPLAN` 与 V74 列 `replan_count`、`last_replan_reason`、`superseded_by_plan_id`（不新增表）；`NEEDS_REPLAN`/`STALE` 均留在 Plan 层、不进 `NodeFactStatus`；
   - 新增受控工具 **`escalate_for_replan`**（`TOOL_NAME = 'escalate_for_replan'`，`failFast = false`，参数：`step_id`、`reason` 封闭枚举 `BUDGET_INSUFFICIENT | ACCOUNT_UNAUTHORIZED | PREMISE_INVALID | ARTIFACT_UNREADABLE | SCOPE_INSUFFICIENT`、`discovered_facts`、`suggested_options`、`invalidated_step_ids?`）。**硬不变量**：该工具**仅注入 Plan 执行路径的步骤 Specialist，绝不注入咨询路径**（防止只读咨询误触发重规划）；
   - **重规划次数上限与绝不自动重派红线**：每条 Plan 链 `maxReplans = 2`，超限直接终结为 `FAILED(REPLAN_LIMIT_EXCEEDED)` 交人工；Commander 被唤醒后**仅允许输出汇报文本或调用 `propose_team_plan` 起草 `version + 1` DRAFT（进入 `AWAITING_APPROVAL`），绝不自动审批或自动重新派发执行**；
   - **`STALE` 传播与修订版显式声明不变量（回应 R-15）**：进入 `PAUSED_NEEDS_REPLAN` 时，对 `invalidated_step_ids`（以及 `reason == PREMISE_INVALID` 时触发步关联的依赖子图）的所有直接/间接已 `COMPLETED` 下游确定性标为 **`STALE`**。Commander 产出 `version + 1` 提案时，必须在 `plan_spec` 显式声明互斥的 `carried_over_steps[]`（仍被采信的未失效已完成步骤）与 `rerun_steps[]`（需重跑的 `STALE`/已完成步骤），全部冻结进 `plan_hash` 交用户审批——**重跑任何曾经完成过（尤其含写副作用）的步骤，必须经用户在该修订提案中显式批准**，系统绝不静默重跑；
   - **续跑边界（落地 D12 推荐 A）**：因核实 `AgentRun.java:11-52` 无 `sessionId`/resume 字段，replan 批准后的续跑/重跑步骤一律新起隔离执行体，通过 escalation payload（`discovered_facts` + `suggested_options`）与已验证 Step Artifacts 衔接，**明确不承诺沿用原 Specialist 对话会话续跑**。
2. **谁执行、在哪执行**：
   - `EscalateForReplanTool` 与 `StalePropagationCalculator`（纯图遍历，仅读取 `WorkflowGraph` 边集、零改纯核）位于 `core-ai` 的 `ai.core.agent.team.plan`；
   - 唤醒 Commander 复用既有跨 Pod 通道：`InProcessAgentSession.notifyTask(...)`（`:572-585`，跨 Pod 走 `CommandType.TASK_NOTIFICATION` → `InProcessCommandHandler:212`），且同窗口多步骤并发 escalate 时按 `plan_id` 防抖合并只唤醒 Commander 一次；
   - 汇总阶段 `PlanAcceptanceBuilder` 强制将任何未重跑的 `STALE` 步骤写入独立警示块，禁止 Commander 把 `STALE` 结论当作有效已完成成果交付。
3. **失败与越界语义**：`replan_count >= maxReplans` 时拒绝再次重规划直接转 `FAILED`；若 Commander 起草 `version + 1` 时试图把 `STALE` 步骤未经处置直接塞进 `carried_over_steps`，`TeamPlanValidator` 当场拒绝要求将其移入 `rerun_steps` 或显式 `acknowledged_stale_steps`（由用户在审批卡片看见并确认）。
4. **可验收判据**：写入 §8.2 P0（`escalate_for_replan` 仅执行步可见；触发后置 `PAUSED_NEEDS_REPLAN` 且绝不自动派发；`maxReplans=2` 拦截第 3 次；前置前提推翻后受影响已完成步标 `STALE`、重跑须 `version+1` 审批、汇总显式标 `STALE`）。
5. **反方与收缩**：普通 2–3 步短 Plan 遇到确定性小错若频繁走重规划会徒增往返；因此 `on_failure` 默认保持 `FAIL_BRANCH`，仅步骤显式声明 `ESCALATE_TO_REPLAN` 或调用 `escalate_for_replan` 才进入重规划闭环（详见决策 **D14**）。

#### 5) P1 并发波次写冲突约束机制（机制级设计，回应 R-17）

仅靠 `Semaphore(effectiveMaxParallel)` 无法兑现 §2.1「只对写隔离任务并行」与 §1.3 E1 的反方约束，模型也不会自动避免让两个专家同时改同一文件或同一外部记录。因此 P1 开放并发波次时，必须同步上线系统级写冲突约束：

1. **状态、不变量与分期切分**：
   - `TeamPlanStep` 增加可选受控字段 `resource_claims: List<StepResourceClaim>`，每项为 `(mode: READ | WRITE, resourceKey: String)`，`resourceKey` 须符合受控前缀语法 `<namespace>:<path_or_id>`（如 `repo:core-ai/src/foo/`、`dataset:orders`、`ticket:JIRA-123`、`external:notion/doc_1`）；随 V74 `plan_spec JSONB` 落库（零改表）。
   - **P0 vs P1**：P0 恒为单步串行（`effectiveMaxParallel = 1`），天然无同波次写冲突；**P1 启用并发波次时强制激活以下两条写隔离不变量**：
     - **显式冲突规则**：若两步骤在 DAG 中无先后偏序关系（可能落入同一并发波次），且至少一方声明 `WRITE`，且两者的 `resourceKey` 相等或存在路径前缀包含关系（如 `repo:core-ai/src/` 与 `repo:core-ai/src/Agent.java`），则严禁并发执行；
     - **未声明写步骤保守规则**：若步骤 `authorization_scope.permission_mode != READ_ONLY` 且未显式声明 `resource_claims`，系统保守赋予其全局写声明 `WRITE workspace:*`，自动禁止它与任何其它写步骤并发（宁可串行也不赌模型自律）。
2. **谁执行、在哪执行（双道防线，落于 `core-ai`）**：
   - 全部落于 `core-ai` 的 `ai.core.agent.team.plan`（不进 `ai.core.workflow.engine` 纯核，满足 CLI 本地运行）：
     - **第一道（Plan 校验期，`TeamPlanValidator`）**：扫描全部无偏序关系步骤对的 `resource_claims`。检测到写冲突时，按决策 **D16** 处置——**推荐策略（D16-A）**：自动按步骤声明顺序插入隐式串行依赖边（降级为串行），并在 `EventType.TEAM_PLAN(kind=PROPOSED)` 审批卡片上显式标注「因同写资源 `<key>` 已自动串行化」，避免反复打回模型重画 DAG（也可由策略切为 D16-B 直接拒绝提案要求重拆）；
     - **第二道（执行期兜底，`StepResourceLockTable`）**：`TeamPlanExecutor` 派发就绪步骤前，尝试在 `StepResourceLockTable` 原子获取该步的全部 `READ`/`WRITE` 锁（多读兼容、写互斥）；未拿到锁的就绪步骤自动延后至锁释放再派发；若步骤运行期在 `TeamStepAuthorizationLifecycle.beforeTool` 中被检测到触碰了其它活跃步骤正持有的写资源前缀，立即抛出冲突异常。
3. **失败与越界语义**：校验期写冲突绝不静默放行；执行期声明内锁竞争自动排队串行，执行期未声明动态碰撞直接拦截并落盘显式错误码 **`RESOURCE_WRITE_CONFLICT(resourceKey, conflictingStepId)`**（转 `FAILED` 或 `ESCALATE_TO_REPLAN`），绝不放任覆盖写。
4. **可验收判据**：写入 §8.2 P1（两个无依赖步骤同声明 `WRITE repo:core-ai/src/foo.java` → 校验期被拒或自动串行化且并发重叠度 = 0；两个未声明 `resource_claims` 的 `WORKSPACE_WRITE` 步骤 → 保守自动串行化，并发重叠度 = 0）。
5. **反方与收缩**：做文件行级/AST 符号级或外部数据库行级细粒度锁收益极低、维护成本极高；因此只做**命名空间/路径前缀级粗粒度声明 + 未声明写步骤保守串行**，并明确写操作优先串行或拆独立目录/worktree，宁可牺牲少量并发度也绝不引发 E1 集成灾难（见决策 **D16**）。

---

### 5.5 失败、成本、可观测性与离线评测（回答 Q21–Q24）

#### 1) 错误传播与防编造（Q21）

- **Commander 看到的失败与失效结构**：无论在咨询阶段还是 Plan 汇总阶段，Specialist 异常、越权、产物不可达或失效均以显式结构化块回传：`[SPECIALIST_STEP_NON_COMPLETED] handle=@xxx, step_id=s2, status=FAILED|SKIPPED|CANCELLED|NEEDS_REPLAN|STALE|INTERRUPTED, error_code=TIMEOUT|BUDGET_EXHAUSTED|UNAVAILABLE|STEP_SCOPE_VIOLATION|ARTIFACT_UNREADABLE|WRITE_VERIFICATION_FAILED|RESOURCE_WRITE_CONFLICT|REPLAN_LIMIT_EXCEEDED|EXECUTION_ERROR, detail=<截断错误原因>, partial_output=<若有则标注 UNVERIFIED>`。
- **防编造四项机制**：
  1. **系统硬规则**：Commander 附录强制声明——「任何状态为 `FAILED` / `SKIPPED` / `CANCELLED` / `STALE` / `INTERRUPTED` 的步骤都代表**该工作未完成或结论已失效**，回答时必须显式列出失败/失效步骤及原因，绝不允许臆测补全或把 `STALE` 步骤当有效成果」；
  2. **UI 独立事实呈现**：前端 Plan 进度条与咨询卡片直接消费一等公民 `TEAM_PLAN` / `TEAM_CONSULTATION` 事件，真实呈现 `FAILED` / `SKIPPED` / `STALE` / `INTERRUPTED` 徽章；
  3. **P0 结构化验收对照与未验证项清单（R-16）**：由运行时 `PlanAcceptanceBuilder` 确定性生成 `PlanAcceptancePackage` 注入 Commander，无证据支撑的 `acceptance_criteria` 强制标 `UNVERIFIED` 并单独列出；
  4. **证据引用要求（P1）**：每条关键结论要求标注来源句柄（如 `依据 @db-expert [step:s1]`），离线评测 Grader 校验「结论是否引用了失败/未执行/`STALE` 步骤」。

#### 2) 团队预算分配、回收与降级（Q22）

复用 `core-ai/src/main/java/ai/core/agent/budget/` 的 `RunBudget`、`BudgetLedger`、`TokenBudget`、`CostBudget`、`TimeBudget`：

- **分配模型（共享总池 + 显式构造预留金 + 单步封顶）**：
  - 每次 Team Turn（或每次 Approved Plan Run）持有一个顶层 `RunBudget` 与单一原子 `BudgetLedger`（`BudgetLedger.java:12-81`）；
  - **Commander 预留金（Reserve，须显式构造）**：核实 `TokenBudget.java:20-39,52-59,101-103` 与 `CostBudget.java:17-44,66-68`——预留量不是 `subagentView` 自动凭空产生的，而是构造参数（且默认工厂 `TokenBudget.of` 带有 `DEFAULT_MAX_RESERVE_TOKENS = 16_000` 截顶，若不显式传入或传 0 就等于无预留）。因此，**创建 Team Run 的 `RunBudget` 时必须显式传入 `reserveTokens = Math.round(limitTokens * commanderBudgetReserveRatio)`（默认 15%）与 `reserveMicros = Math.round(limitMicros * commanderBudgetReserveRatio)`**；Specialist 经 `runBudget.childScope()` 获得 `subagentView = true` 后，`RunBudget.resolveMaxOutput`（`RunBudget.java:171`）与 `admitToolCall`（`:245`）读取 `softRemainingTokens() = remainingTokens() - reserveTokens`，预留金保护方能生效（实现时须补一条专项单测验证 Specialist 无法侵占 Commander 的 15% 预留金）；
  - **单步硬上限（Cap）**：每个 Specialist 调用被赋予独立子上限 `cap = min(totalBudget * perStepCapRatio, remainingSoftBudget)`（默认 `perStepCapRatio = 0.30`），防止单一专家死循环拖垮全队；
  - **自动回收**：因为底层共享同一个 `BudgetLedger`，某 Specialist 实际仅消耗其上限的 20% 时，剩余 80% 无需显式归还计算，在 `ledger.settle()`（`BudgetLedger.java:41-50`）释放预留后自动回流总池供后续步骤使用。
- **超预算分级降级策略（对齐 `TokenBudget.java:110-118` 真实 `BudgetLevel` 枚举）**：
  1. `BudgetLevel.CONSERVE` / `URGENT`（剩余降至 50% / 25% 以下）：向新启动 Specialist 注入收紧提示（限制输出字数与探索轮次）；
  2. `BudgetLevel.FINAL`（`remaining <= reserveTokens`，触达预留线）：拒绝启动新的 `consult_specialist` 或新的 `PENDING` Plan 步骤（返回 `BUDGET_EXHAUSTED`），强制进入 Commander 预留金汇总阶段，把已完成结果交付用户；
  3. `BudgetLevel.EXPIRED`（100% 耗尽）：立即取消活跃子任务，由运行时直接产出确定性账单与部分完成报告，不再调用 LLM。

#### 3) 可观测性设计（Q23）

- **OTel Trace Span 树结构**（复用 `AgentTracer.java:23-120` 与 `Agent.lastLLMSpanContext` `Agent.java:76`）：
  ```text
  agent.turn [commander, team.id=..., team.role=commander]
    ├── llm.completion [commander planning/routing]
    ├── tool.call [consult_specialist, team.consultation_id=c1, team.specialist=db-expert]
    │     └── agent.turn [specialist=db-expert, team.role=specialist, team.depth=1]
    │           ├── llm.completion
    │           └── tool.call [query_metrics]
    └── team.plan.execute [plan.id=p1, plan.version=1, plan.steps=4]
          ├── team.plan.step [step.id=s1, specialist=db-expert, parallel_group=wave-1]
          │     └── agent.turn [specialist=db-expert]
          ├── team.plan.step [step.id=s2, specialist=sec-expert, parallel_group=wave-1]
          │     └── agent.turn [specialist=sec-expert]
          └── team.plan.step [step.id=s3, specialist=report-writer, depends_on=s1,s2]
                └── agent.turn [specialist=report-writer]
  ```
- **核心运维指标（Metrics）**：
  - `team.consultations.total`（标签：`team_id`, `specialist_handle`, `outcome=completed|failed|rejected`）
  - `team.consultation.duration_ms`（直方图）
  - `team.consultation.duplicate_ratio`（同一 Turn 内对同一 Specialist 重复咨询率——检测踢皮球/卡死）
  - `team.plan.decisions.total`（标签：`decision=approved|rejected|expired`——衡量提案质量）
  - `team.plan.step.outcomes.total`（标签：`status=completed|failed|skipped|cancelled|needs_replan|stale|interrupted`）
  - `team.plan.replans.total`（标签：`reason`）与 `plan.first_pass_rate`（一次审批通过并完成率，对齐 §10.3）
  - `team.plan.violations.total`（标签：`kind=scope_violation|artifact_unreadable|write_verification_failed|write_conflict`）
  - `team.mentions.total` 与 `unbacked_specialist_citation_rate`（纯服务端内部指标，替代原 `team.mention` SSE）
  - `team.token.multiplier`（Team Turn 总 Token / Commander 自身 Token 比例，监控成本膨胀）
- **结构化日志（MDC / ActionLogContext）**：统一记录 `team_id`、`consultation_id`、`plan_id`、`step_id`、`specialist_handle`、`consultation_depth`。

#### 4) 离线对照评测方案（Q24）

直接复用 `docs/cn/design-agent-evaluation.md` 的离线评估体系（`Evaluation`、`EvalDatasetRevision`、`GraderSuite`、`BaselineSelection`），并严格吸收 A2（Kim et al. 2025）的方法论——**控制等 Token 预算作为核心混杂因子**：

- **对照组设置（同一 `EvalDatasetRevision`、同一 `GraderSuite`、同一固定 `RunBudget`）**：
  - **Baseline A（单 Agent 全工具）**：单个强模型 Agent 挂载 Team 内全部 Specialist 的工具与合并指令；
  - **Baseline B（单 Agent + 现有 `SubAgentToolCall`）**：无 Team 协议与 DAG 调度器，仅把专家作为普通子工具挂接；
  - **Candidate C（Agent Team）**：本设计 Commander + Specialists + 咨询/DAG 执行器（离线评测模式支持 `autoApprovePlan = true` 评测执行器，并另设独立用例评测 Plan 合法性与拒绝修订能力）。
- **四分层评测任务集（建议首期 60–80 条 case）**：
  1. **并行多域调研类（20 条）**：需同时跨 2–3 个独立数据源/领域采集并综合（预期 Team 在准确率与墙钟耗时上显著领先）；
  2. **跨权限/专长分工类（20 条）**：工具数 > 30 或提示词角色冲突明显（验证上下文与工具隔离收益）；
  3. **强顺序耦合反例集（15 条）**：单文件连续修改/强顺序推理（验证 Commander 遵循缩放规则不过度拉团，性能回退 < 5%）；
  4. **简单单步回归集（15 条）**：常识或单工具问答（验证零不必要咨询、Token 倍率 ≤ 1.3×）。
- **验收判据与观测指标（据 §1.5 S11 实测读数校准，拆分为收益目标臂、观察指标与三条硬准入项）**：
  1. **三条硬性准入门槛（不达标不放量）**：
     - 反例集（分层 3 强顺序耦合 + 分层 4 简单单步）成功率不显著劣化（相对 Baseline A 下降 **≤ 3%**）；
     - 未咨询自问自答率 **< 1%**；
     - 整体 Token 成本倍率 **≤ 4×**（由 §1.5 S11 实测 3.8× 校准，超出即判定编排成本失控）。
  2. **墙钟收益目标臂（必须绑定明确基线）**：在分层 1（多域并行/可并发任务）上，相对「**单 Agent 且允许并发新消息/任务打断**」的现状基线，墙钟 P50 耗时下降 **≥ 25%**（对应 S11 实测 p50 从 20.4→12.4 min 约 −39% 的隔离效应；若脱离该打断基线，仅比较单条无打断请求则 −25% 无意义）。
  3. **成功率臂（降为观察指标，不设阻断门槛）**：如实记录 Candidate C 相对 Baseline A/B 在各分层上的成功率差值与失败归因（公开等预算文献中尚无「+10pp」的稳健先例，不以未经验证的假设否决实测结果）。

---

## §6 接口与数据结构变更清单

严格遵守 `AGENTS.md` 与 `core-ng` 约束：
- `core-ai-api` 所有公开 DTO/View 与 Enum 禁止使用 `Object` 与 `Map<String, Object>`；异构配置序列化为 `String`（JSON 文本）；
- PG 领域枚举保持**无注解裸枚举**（如 `AgentStatus.java:6-9` 为 `DRAFT, PUBLISHED`，本仓不存在 `@DBEnumValue` 注解）；WebService 视图/DTO 枚举仍必须为每个枚举值标注 `@Property(name = ...)`，领域枚举与视图枚举保持为独立类；
- 数据库实体/视图禁止使用 primitive 类型，带默认值字段加 `@NotNull`；
- `core-ng` 托管 Bean 最多 1 个 public 构造器且参数 ≤ 1（依赖走 `@Inject`）；按依赖顺序绑定在 `SessionModule` / 新增 `TeamModule`。

### 6.1 `core-ai` 模块（核心运行时，零 server/db 依赖）

| 类名（拟新增 / 修改） | 包路径 | 关键字段 / 方法 | 说明 |
|---|---|---|---|
| `TeamMemberSpec`（新 record） | `ai.core.agent.team` | `String memberId, String agentId, String handle, String displayName, String roleDescription, boolean allowConsultation, Integer maxTurnsOverride, Integer timeoutSecondsOverride, boolean available` | 不可变团队成员元数据（Server 与 CLI 共用） |
| `TeamPolicy`（新 record） | `ai.core.agent.team` | `int maxConsultationDepth, int maxParallelConsultations, int maxParallelPlanSteps, int maxPlanSteps, boolean requirePlanApproval, double commanderBudgetReserveRatio, double perStepBudgetCapRatio` | 团队安全与预算治理策略，提供保守默认值 |
| `TeamRuntimeContext`（新） | `ai.core.agent.team` | `String teamId, List<TeamMemberSpec> roster, TeamPolicy policy, TeamSpecialistRunner runner, TeamPlanStore planStore, List<String> consultationChain` | 挂于 `ExecutionContext` 的会话级团队上下文 |
| `TeamSpecialistRunner`（新接口） | `ai.core.agent.team` | `SpecialistRunResult run(TeamMemberSpec member, String instruction, ExecutionContext subContext)` | 解耦 `core-ai` 与宿主（Server 用 `SubAgentAssembler`，CLI 用 `AgentProfile`） |
| `TeamPromptBuilder`（新） | `ai.core.agent.team` | `String buildCommanderAppendix(List<TeamMemberSpec> roster, TeamPolicy policy, boolean planEnabled)` | 生成写入 `Agent.systemPromptAppendix` 的确定性团队附录 |
| `TeamEventListener`（新接口，P0） | `ai.core.agent.team` | `void onEvent(AgentEvent event)` | 镜像 `WaitEventListener`，由 `InProcessAgentSession` 绑定为 `this::dispatch`，供 `core-ai` 团队工具零 server 依赖发射一等公民 `TeamConsultationEvent` / `TeamPlanEvent` |
| `ConsultSpecialistTool`（新，P0） | `ai.core.agent.team` | `TOOL_NAME = 'consult_specialist'`, `sourceType = 'team_consultation'`, `concurrencyGroup = 'team_consultation'`, `failFast = false`; 入参 `specialist`, `question`, `context`, `reset_thread?` | P0 咨询工具，独立 `subContext`、走 `SubagentThread`（`ContextPolicy.SESSION` + token 上限与 reset）、经 `TeamEventListener` 发射一等公民 `TeamConsultationEvent` |
| `TeamMentionScanner`（新，P0） | `ai.core.agent.team` | `void onChunk(String chunk)`, `List<TeamMentionHit> finishTurnAndReset()` | 旁路词法状态机 + 封闭白名单 `@handle` 纯观测扫描器（在 `InProcessAgentSession.finishTurn` 输出指标/审计日志并重置，**不发 SSE 事件**） |
| `ai.core.workflow.engine` 纯核（12 类，**2026-12-10 已搬入完成**） | `ai.core.workflow.engine` | `WorkflowGraph` / `Planner` / `Frontier` / `RunState` / `GraphValidator` 等（提交 `1934b59e1` + `WorkflowEnginePurityTest` `a2916fbb3`） | 零 IO / 零 server 依赖纯核，满足 CLI 本地 Plan 执行（D9-B′）；Team 扩展状态绝不渗入纯核 |
| `TeamPlanSpec` / `TeamPlanStep` / `StepAuthorizationScope` / `StepResourceClaim` / `TeamPlanValidator`（新，P0/P1） | `ai.core.agent.team.plan` | `step_id` 强匹配 `^[A-Za-z_][A-Za-z0-9_]{0,31}$`（对齐 `GraphValidator:19`）、`authorization_scope` 校验、`canonicalHash()`；P0 规范化线性链，P1 开放 `parallel_group`、`depends_on` 与写冲突校验 | 结构化计划模型与不变量验证器 |
| `TeamStepToolFilter` / `TeamStepAuthorizationLifecycle` / `StepScopeViolationException`（新，P0） | `ai.core.agent.team.plan` | 装配期按 `permission_mode` / `allowed_tool_names` / `forbidden_actions` 过滤工具；执行期 `beforeTool` 强拦截且**绝不跳过 `isSubagent()` / `autoApproveAll`** | 机制级落地 R-13 步骤授权边界（绕开 `ServerPermissionLifecycle:179-180` 放行缺陷） |
| `StepArtifactRef` / `StepArtifactStore` / `LocalWorkspaceArtifactStore` / `ArtifactHandoffVerifier`（新，P0） | `ai.core.agent.team.plan` | 强类型产物引用（含 `sha256` / `byteSize` / `storageTier`）、写后回读校验、`verifyReadable()` 探针失败显式返 `ARTIFACT_UNREADABLE` | 机制级落地 R-14 三段交接可验证性（堵住 3,500 字摘要静默降级） |
| `ProposeTeamPlanTool` / `EscalateForReplanTool`（新，P0） | `ai.core.agent.team.plan` | `propose_team_plan` 校验落库并经 `TeamEventListener` 发 `TeamPlanEvent(PROPOSED)`；`escalate_for_replan`（`failFast = false`，**仅执行路径注入，绝不注入咨询路径**）触发 `NEEDS_REPLAN` | P0 提案工具与 D11 退回重规划工具 |
| `StalePropagationCalculator` / `PlanAcceptanceBuilder`（新，P0） | `ai.core.agent.team.plan` | 依赖图遍历标 `STALE`（R-15）；按步骤结果 + 产物 + 写后回读证据确定性装配 `PlanAcceptancePackage` 与 `unverifiedItems`（R-16） | 纯确定性机制，不依赖模型自评 |
| `StepResourceLockTable`（新，P1） | `ai.core.agent.team.plan` | 按 `resource_claims` 维护读写锁（多读兼容、写互斥），未声明写步骤保守持全局写锁 | P1 并发波次执行期写冲突兜底（R-17） |
| `TeamPlanExecutor`（新，P0 顺序 / P1 并发 DAG） | `ai.core.agent.team.plan` | `TeamPlanExecutionSummary execute(TeamPlanRecord plan, TeamRuntimeContext teamCtx, ExecutionContext parentCtx)` | 统一确定性调度器：P0 以单成员波次（`effectiveMaxParallel=1`）串行推进，P1 放开并发波次、`depends_on`、`StepResourceLockTable` 及步骤边界 Steering；复用 `ai.core.workflow.engine` 纯核，不引用任何 `ai.core.server.*` |
| `ToolCall` & `ToolOrchestration`（修改，P0） | `ai.core.tool` | `ToolCall` 新增 `private Boolean failFast = Boolean.TRUE` 与 `isFailFast()` / `Builder.failFast(Boolean)`；`ToolOrchestration.runBatchConcurrently` 按批内工具 `allMatch(ToolCall::isFailFast)` 决定是否启用 `errored` 短路 | 明确最小改动落点，解决 `ToolOrchestration.java:139,172` 并发咨询误杀问题 |
| `ExecutionContext` / `InProcessAgentSession` / `SessionEventDispatcher` / `TranscriptRecorder`（修改，P0） | `ai.core.agent` / `ai.core.session` | `ExecutionContext` 新增 `teamContext` 与 `teamEventListener`；`InProcessAgentSession` 绑定 `this::dispatch`；`SessionEventDispatcher.java:30-53` 补齐 `TeamConsultationEvent` / `TeamPlanEvent` 分支；`TranscriptRecorder.java:228-317` 补齐落盘方法 | 打通一等公民事件核心派发与 CLI/Desktop 落盘恢复（补齐漏改即静默丢失断口） |
| `Agent`（修改） | `ai.core.agent` | `isAtMention`（`Agent.java:146-148`）在 `teamContext != null` 时返回 `false` | 避免与用户侧 `AtMentionParser` 伪造 `task` 路径冲突 |

### 6.2 `core-ai-api` 模块（公开 REST DTO、事件契约与 WebService）

> 所有枚举值均标注 `@Property(name = ...)`，无 `Object` / `Map<String, Object>`。

| 类名（拟新增 / 修改） | 包路径 | 关键字段 / 端点 |
|---|---|---|
| `EventType`（修改，P0，D3 改） | `ai.core.api.server.session` | 新增 `@Property(name = 'team_consultation') TEAM_CONSULTATION` 与 `@Property(name = 'team_plan') TEAM_PLAN` |
| `TeamConsultationEvent` / `TeamPlanEvent`（新，P0） | `ai.core.api.server.session` | 实现 `AgentEvent`，承载强类型咨询与计划全生命周期字段（`payloadJson` 为 `String`） |
| `SseTeamConsultationEvent` / `SseTeamPlanEvent`（新，P0） | `ai.core.api.server.session.sse` | 继承 `SseBaseEvent`，字段全标注 `@Property` |
| `AgentEventListener`（修改，P0） | `ai.core.api.server.session` | 新增 `default void onTeamConsultation(TeamConsultationEvent event)` 与 `default void onTeamPlan(TeamPlanEvent event)` |
| `Message`（修改，P0） | `ai.core.api.server.session` | 历史消息 DTO 新增强类型 `teamConsultations` / `teamPlans`（或 `teamEvents`）列表，供刷新页面还原卡片 |
| `AgentTeamWebService`（新接口） | `ai.core.api.server.team` | `POST /api/teams`、`GET /api/teams`、`GET /api/teams/:id`、`PUT /api/teams/:id`、`DELETE /api/teams/:id` |
| `TeamView` / `CreateTeamRequest` / `UpdateTeamRequest` / `ListTeamsResponse`（新） | `ai.core.api.server.team` | `id`、`name`、`description`、`commanderAgentId`、`status`（`TeamStatusView` 枚举）、`revision`、`members: List<TeamMemberView>`、`policy: TeamPolicyView`、`createdAt`、`updatedAt` |
| `TeamMemberView`（新） | `ai.core.api.server.team` | `memberId`、`agentId`、`handle`（必填，正则校验）、`displayName`、`roleDescription`、`allowConsultation`、`maxTurnsOverride`、`timeoutSecondsOverride` |
| `TeamPolicyView`（新） | `ai.core.api.server.team` | `maxConsultationDepth`、`maxParallelConsultations`、`maxParallelPlanSteps`、`maxPlanSteps`、`maxReplans`、`requirePlanApproval`、`commanderBudgetReserveRatio`、`perStepBudgetCapRatio` |
| `CreateSessionRequest`（修改） | `ai.core.api.server.session` | 新增可选 `@Property(name = 'team_id') public String teamId`（与 `agentId` 互斥，传 `team_id` 时按 Team Commander 创建会话） |
| `SessionInfo` / `CreateSessionResponse`（修改） | `ai.core.api.server.session` | 新增可选 `teamId`、`teamName`、`teamRoster: List<TeamMemberView>`（供前端初始化 `@handle` 白名单高亮与成员面板） |
| `TeamPlanWebService`（新接口，P0；验收端点 P2） | `ai.core.api.server.team` | `GET /api/sessions/:sessionId/team/plans/active`、`POST /api/sessions/:sessionId/team/plans/:planId/decision`、`POST /api/sessions/:sessionId/team/plans/:planId/cancel`；P2 扩展 `POST /api/sessions/:sessionId/team/plans/:planId/acceptance` |
| `TeamPlanDecisionRequest` / `TeamPlanDecisionView` / `TeamPlanView`（新，P0） | `ai.core.api.server.team` | `decision`（枚举 `APPROVE` / `REJECT`）、`planHash`、`comment`；`TeamPlanView` 返回 `planId`、`version`、`planHash`、`executionMode`、`replanCount`、`status`（`TeamPlanStatusView`）、`carriedOverSteps`、`rerunSteps`、`steps: List<TeamPlanStepView>`（含 `authorizationScope` 与 `resourceClaims`）、`acceptancePackage` |

### 6.3 `core-ai-server` 与 `core-ai-server-db-migration` 模块

| 类名 / 文件 | 模块 / 路径 | 职责与改动要点 |
|---|---|---|
| `V73__agent_teams.sql` & `V74__team_plans.sql`（新，均属 P0） | `core-ai-server-db-migration/src/main/resources/db/migration/` | 两文件同随 P0 交付：`V73` 建 `app.agent_teams` + `app.chat_sessions.team_id`；`V74` 建 `app.team_plans`（含 `replan_count`、`last_replan_reason`、`superseded_by_plan_id` 列与承载授权/资源/产物/验收的 `plan_spec`/`execution_state` JSONB） |
| `SseEventBridge` & `SseEventHelper`（修改，P0，D3 改） | `ai.core.server.web.sse` / `ai.core.server.messaging` | `SseEventBridge` 覆写 `onTeamConsultation` / `onTeamPlan`；`SseEventHelper` 在 **`TYPE_MAP` 与 `EVENT_CLASSES` 两处同时登记** `TEAM_CONSULTATION` 与 `TEAM_PLAN`；新增穷举单测 `EventType.values() ⊆ EVENT_CLASSES.keySet()` |
| `ChatMessage` / `ChatMessageService` / `SessionHistoryHelper`（修改，P0，D3 改） | `ai.core.server.domain` / `session` / `web` | `ChatMessage` 新增强类型团队事件持久化列表；`ChatMessageService` 覆写 `onTeamConsultation` / `onTeamPlan` 落库；`SessionHistoryHelper.toMessages` 映射到 `Message` |
| `AgentTeam` / `TeamStatus`（新领域对象与无注解裸枚举） | `ai.core.server.domain` | 领域实体与裸枚举（无 `@Property` 注解，与 `core-ai-api` 视图枚举分离） |
| `AgentTeamStore` / `PgAgentTeamStore`（新，P0） | `ai.core.server.team` | PG CRUD + 单行 `revision` 乐观锁更新 + `user_id` 隔离查询 |
| `AgentTeamService`（新，P0） | `ai.core.server.team` | 团队校验（`handle` 唯一与格式、Commander 与 Specialist 权限校验 `AgentDependencyAccessPolicy`、成员数量上限 ≤ 12）、快照构建、特性开关 `team.enabled` 门控 |
| `ServerTeamSpecialistRunner` & `ServerStepArtifactStore`（新，P0） | `ai.core.server.team` | 实现 `TeamSpecialistRunner`（咨询走 `SubagentThread`，Plan 步骤走独立 child `AgentRun` + `TeamStepToolFilter` + `TeamStepAuthorizationLifecycle`，装配时绝不注入团队工具，仅执行步注入 `escalate_for_replan`）；实现 `StepArtifactStore` 复用 `ArtifactRef` + `ArtifactStaging` + `StagedFile` 物化到 `/tmp/inputs/<stepId>/<fileName>` |
| `AgentTeamWebServiceImpl`（新，P0） | `ai.core.server.web` | 暴露 Team CRUD，强制用户归属校验 |
| `ChatSession` / `PgChatSessionStore`（修改，P0） | `ai.core.server.domain` / `ai.core.server.session` | 增加 `teamId` 与 `teamSnapshot` 字段，同步 `team_id` 列写入 |
| `SessionState` / `SessionRebuildManager` / `SessionCreateHelper` / `AgentSessionManager`（修改，P0） | `ai.core.server.session` / `ai.core.server.web` | 支持 `createSessionFromTeam`、`SessionState.teamSnapshot` 持久化与无损重建（把 Team 装配委托给 `TeamSessionAssembler`，不把大段逻辑塞进已达 28KB 的 `AgentSessionManager`） |
| `TeamModule`（新 `core-ng` Module，P0） | `ai.core.server` | 严格按 `Store -> Service -> TeamSessionAssembler -> WebService` 顺序绑定，在 `SessionModule` 之前加载 |
| `PgTeamPlanStore` / `TeamPlanService` / `TeamPlanWebServiceImpl`（新，P0） | `ai.core.server.team` | Plan 持久化、所有权校验、CAS 审批状态机、启动崩溃恢复将残留 `EXECUTING`/`RUNNING` 标 `INTERRUPTED`、通过 `CommandPublisher` 派发 `EXECUTE_TEAM_PLAN` 与 `TASK_NOTIFICATION` 唤醒 Commander |

### 6.4 `core-ai-cli` 与 `core-ai-frontend` 模块

- **`core-ai-cli`**：
  - `BaseEventListener`（`BaseEventListener.java:39-310`）：覆写 `onTeamConsultation` 与 `onTeamPlan`，渲染咨询进度与 Plan 步骤进度（并忽略 `tool_type == 'team_consultation'` 的重复普通工具行）；
  - `cli/appserver/EventBridge`（`EventBridge.java:36-158`）：覆写 `onTeamConsultation` 与 `onTeamPlan` 透传到 Desktop 端；
  - `OutputPanel`：可选支持白名单 `@handle` ANSI 着色。
- **`core-ai-frontend`**：
  - 新增 `src/api/team.ts` 与团队管理页（Team 列表 + 创建/编辑：选 Commander + 添加 Specialists 并设 `@handle` 与职责）；
  - `src/api/session.ts`：扩展 `CreateSessionOptions`（`team_id`）、`SessionInfo`（`team_id`, `team_roster`），并新增一等公民事件类型 `team_consultation`、`team_plan` 及 `Message` 历史字段类型；
  - `src/pages/chat/Chat.tsx`、`utils.ts`、`components/ChatMessagesPanel.tsx`：
    - `Chat.tsx` SSE reducer 新增 `case 'team_consultation'` 与 `case 'team_plan'` 处理分支；`utils.ts` 新增从历史 `Message.teamConsultations` / `Message.teamPlans` 还原片段的逻辑（不再挂 `customEventSegments`）；
    - `Chat.tsx` 对 `tool_type === 'team_consultation'` 的工具事件去重折叠；
    - 复用 `ChatMessagesPanel.tsx:307-314,523-549` + `knowledgeCitations.ts:118-151` 既有模式，新增 `linkifyTeamMentions(markdown, teamRoster)` 预处理并在 `agentMarkdownComponents.a` 拦截 `/team-member/<handle>` 渲染交互式 Specialist 徽章（唯一 UI 渲染源）；
    - P0 新增顺序 Plan 审批卡片组件（展示步骤清单、每步 `authorization_scope` 徽章、「批准执行」「拒绝并填写修改意见」按钮、实时步骤状态含 `NEEDS_REPLAN`/`STALE`/`INTERRUPTED` 与交付验收对照/未验证项面板），P1 扩展展示并发波次、依赖连线与自动串行化提示。

---

## §7 兼容性与迁移

### 7.1 数据库迁移策略

- 沿用 `core-ai-server-db-migration` Flyway 规范（绝不修改已应用的 `V1`–`V72`），按用户拍板 D6 **两份迁移文件均随 P0 交付**：
  - 新增 `V73__agent_teams.sql`：新建 `app.agent_teams`（含 `idx_agent_teams_user` 与部分唯一索引 `uq_agent_teams_user_name_key`）、向 `app.chat_sessions` 增量 `ADD COLUMN IF NOT EXISTS team_id VARCHAR(64)`（可空，无需锁表重写历史数据）；
  - 新增 `V74__team_plans.sql`：新建 `app.team_plans`（含 `idx_team_plans_session_status` 与 `replan_count` / `last_replan_reason` / `superseded_by_plan_id` 列；`plan_spec` 与 `execution_state` JSONB 同时覆盖 P0 顺序/授权/产物/重规划/`STALE`/验收对照与 P1 并发/依赖/写冲突字段，P1/P2 无需再改表）。
- 回滚安全：老版本服务端完全忽略 `chat_sessions.team_id` 与新表，支持零停机滚动升级与安全回滚。

### 7.2 三端渲染改动与降级矩阵（回答 Q25，按 D3 改更新）

| 客户端 / 渠道 | 涉及代码位置 | `TEAM_CONSULTATION` 渲染 | 正文 `@specialist` 渲染 | `TEAM_PLAN` 审批、进度与验收对照渲染 | 降级策略 |
|---|---|---|---|---|---|
| **Web 前端** | `core-ai-frontend/src/pages/chat/Chat.tsx`、`utils.ts`、`api/session.ts`、`components/ChatMessagesPanel.tsx`、新建 `TeamConsultationCard` / `TeamPlanCard` | 专属专家咨询卡片（按 `callId` 折叠同源 `tool_start`/`tool_result`） | 经 `linkifyTeamMentions` + `agentMarkdownComponents.a` 拦截 `/team-member/<handle>` 渲染白名单高亮徽章（UI 唯一渲染源） | P0 渲染顺序步骤审批卡片（含每步 `authorization_scope`、`carried_over_steps`/`rerun_steps`）、批准/拒绝按钮、步骤状态与验收对照/未验证项清单；P1 扩展并发波次与依赖视图 | 老前端 `Chat.tsx:964-1441` 静默忽略未知 `event.type`，退回普通工具条 + Commander 文本摘要 + 纯文本 `@handle`，零崩溃 |
| **Desktop 端** | `core-ai-cli/src/main/java/ai/core/cli/appserver/EventBridge.java:36-158` 透传 + `TranscriptRecorder.java:228-317` 落盘 | 接收强类型 `team_consultation` 渲染咨询卡片，重载从 `.events.jsonl` 还原 | 白名单高亮徽章 | 接收强类型 `team_plan` 渲染 Plan 审批卡片、进度与验收对照 | 未升级 Desktop 端对未知事件静默忽略，普通工具行与正文 `@handle` 照常显示 |
| **CLI 终端** | `core-ai-cli/src/main/java/ai/core/cli/listener/BaseEventListener.java`、`CliEventListener.java`、`RemoteEventListener.java` | 单行状态提示 `[Team] Consulting @handle ... Done (1.2s)` | 纯文本 `@handle` 或 ANSI 高亮（无回写冲突） | 终端编号展示步骤、授权级别与依赖，本地支持交互审批 `[Approve / Reject]`（D9-B′ 本地执行） | 老 CLI 走 `AgentEventListener` 默认 no-op，展示标准 `toolStart` + 纯文本 `@handle` |
| **IM / Channel（Slack / Telegram / WeClaw 等）** | `core-ai-server/src/main/java/ai/core/server/channel/ChannelDispatcher.java:21-108`、`ChannelEventBridge.java:17-97` | P0 不刷屏中间状态（或仅在长耗时时发一条汇总提示） | **纯文本降级**：原样输出 `@handle`（或按渠道转义为 `` `@handle` ``，**防止触发 Slack/Telegram 真实群成员的 `@用户名` 误通知！**） | P1 发编号计划文本摘要（含每步权限档位），复用 `ChannelDispatcher.java:23-24` 既有模式扩展 `approve plan <id>` / `reject plan <id> <理由>` | 天然纯文本降级，绝不因缺富卡片阻断流程 |

> **关键细节（IM 渠道防误 @ 提醒）**：在 Slack、飞书、Telegram 等群聊渠道中，直接输出裸 `@handle` 可能意外触发平台真实成员提醒或无效提及高亮。`ChannelEventBridge` 对 Team 会话文本输出时，应将命中白名单的 `@handle` 转义包裹为行内代码 `` `@handle` `` 或 `[@handle]`。

### 7.3 老客户端向后兼容、滚动升级纪律与事件版本化（回答 Q26，按 D3 改更新）

经 §3.1 逐一核实源码：
1. **Web 前端**：`session.ts:342-353` 用 `JSON.parse` 解析，`Chat.tsx:964-1441` 对未知 `event.type` 静默忽略（不报错、不崩溃），老前端依然看到原始 `tool_start`/`tool_result` 与 Commander 回复文本。
2. **Server 多 Pod 滚动升级硬纪律（关键变更）**：核实 `SseEventCodec.java:22-36` 使用 `EventType.valueOf(...)` 反序列化 Redis 跨 Pod 事件，混部期间老 Pod 收到新 `TEAM_CONSULTATION` / `TEAM_PLAN` 会抛异常并静默丢弃。按 **D3（改）**，不再以 `CUSTOM` 规避，改为明确发布纪律：**默认关闭 `team.enabled` 特性开关 → 全量服务端 Pod 完成新版本 rollout（确认集群内 0 旧版 Pod）→ 再开启 `team.enabled`**；同时以穷举单测 **`EventType.values() ⊆ SseEventHelper.EVENT_CLASSES.keySet()`** 锁死编解码完整性，杜绝再次出现 `AGENT_WAIT` 式静默漏映射。
3. **CLI 与 IM 渠道**：`BaseEventListener` 与 `ChannelEventBridge` 实现 `AgentEventListener`（新增 `onTeamConsultation`/`onTeamPlan` 均提供 `default` 空实现），老端零异常。
4. **事件版本化**：`TeamConsultationEvent` 与 `TeamPlanEvent` 均携带显式整数 **`schemaVersion = 1`**（`payloadJson` 内同步携带 `schema_version: 1`）。同主版本内只增不删可选字段，破坏性变更须升主版本。

### 7.4 既有会话重建与数据迁移

- 历史 `app.chat_sessions` 中 `team_id IS NULL` 的所有老会话完全不受影响；
- 新建 Team 会话在 `SessionState` 与 `ChatSession` 同时保存 `teamSnapshot`；若重启后某 Specialist 已被删除或取消发布，重建不抛异常，仅在 Roster 标 `available = false`，历史消息、历史咨询卡片与已完成 Plan 仍可完整回看。

---

## §8 分阶段实施计划（回答 Q27）

本设计严格执行渐进式交付，控制每个批次的变更半径与验证闭环。

### 8.1 分阶段范围与「明确不做」清单

| 阶段 | 核心交付范围 | 明确不做（Out of Scope） | 预计改动规模 |
|---|---|---|---|
| **P0：团队配置 + 一等公民 SSE + 可靠咨询 + 正文 `@handle` + 单层顺序 Plan 闭环（含授权边界/产物校验/重规划/验收对照）**<br>（2–3 个实现批次，按 D6、D3 改、D9-B′ 与 R-13–R-16） | 1. Flyway `V73`（`app.agent_teams` + `chat_sessions.team_id`）与 **`V74`（`app.team_plans` 含 `replan_count`/`last_replan_reason`/`superseded_by_plan_id`）两份迁移同属 P0**<br>2. Team CRUD API + 权限与命名校验 + 特性开关 `team.enabled` + 基础前端团队配置页<br>3. `CreateSessionRequest.teamId` + `TeamSessionAssembler` + `SessionRebuildManager` 重建支持<br>4. **一等公民事件全 10 处触点（D3 改）**：新增 `EventType.TEAM_CONSULTATION` 与 `EventType.TEAM_PLAN`、`TeamEventListener`、`SessionEventDispatcher`、`SseEventBridge`、`SseEventHelper`（`TYPE_MAP` 与 `EVENT_CLASSES` + 穷举单测）、`ChatMessage`/`ChatMessageService`/`SessionHistoryHelper`、`TranscriptRecorder`、CLI `BaseEventListener`/`EventBridge`、Web `Chat.tsx`/`utils.ts`/`session.ts`<br>5. `ConsultSpecialistTool`（咨询走 `SubagentThread` + token 上限与 reset，明示当前服务端纯内存态边界；`maxDepth=1` 装配时不注入团队工具；显式 15% `reserveTokens`；`ToolCall.failFast=false`）<br>6. `TeamPromptBuilder` + Web 端 `linkifyTeamMentions` 白名单高亮（唯一显示源）+ 服务端 `TeamMentionScanner` 纯观测指标（不发 SSE）+ IM 渠道 `@handle` 转义<br>7. **单层顺序 Plan 闭环（复用已搬入 `core-ai` 的 `ai.core.workflow.engine` 纯核，支持 CLI 本地跑）**：`ProposeTeamPlanTool` + 跨 Turn 持久化审批（owner 校验 + `plan_hash` CAS）+ **步骤授权边界**（P0：`permission_mode` 3 档 + `forbidden_actions` 5 项 + 工具白名单，装配过滤 + `TeamStepAuthorizationLifecycle` 双层拦截，R-13）+ **Step Artifact 三段可读性校验与写后回读**（Server 复用 `ArtifactStaging`，禁静默降级为摘要，R-14）+ **退回重规划与 `STALE` 语义**（`escalate_for_replan` 仅执行步注入、`maxReplans=2`、`carried_over_steps`/`rerun_steps`、不自动重派、D12-A 隔离续跑，D11/D12/R-15）+ **崩溃恢复 `INTERRUPTED` 不自动重跑**（§9.2）+ **非阻塞结构化验收对照与未验证项清单**（`PlanAcceptanceBuilder`，R-16） | - **不做** 并发波次（`parallel_group`）、显式 `depends_on` DAG 与写冲突锁定（移入 P1）<br>- **不做** R-13 细粒度 `allowed_resource_prefixes` 路径门禁（移入 P1）<br>- **不做** Plan 执行中途步骤边界 Steering（移入 P1）<br>- **不做** IM 渠道 Plan 审批交互适配（移入 P1）<br>- **不做** 阻塞式交互逐项验收状态机 `AWAITING_ACCEPTANCE`（移入 P1 尾/P2，减少首版摩擦，详见 D15）<br>- **不做** 周期性 / 跨天任务调度（移入 P2 桥接静态 `Workflow`，详见 §4.1-6 与 D17）<br>- **不做** Specialist 嵌套咨询（`maxDepth > 1`）、中途切换 Team / Commander、跨会话团队记忆、拖拽画布 | ~32–40 个新类/组件，~18 个既有文件修改（含一等公民事件 10 处触点），2 份 Flyway SQL（V73 + V74） |
| **P1：并发波次 + `depends_on` DAG + 写冲突约束 + Steering + 多端 + 评测**<br>（1–2 个实现批次） | 1. 在同一 `TeamPlanExecutor` 上解锁并发波次（`parallel_group` + `Semaphore` 有界并发）与显式 `depends_on` DAG 拓扑调度（委托 `ai.core.workflow.engine` 纯核 + `__plan_root__` 合成根）<br>2. **P1 并发写冲突约束（R-17）**：步骤 `resource_claims`、校验期写冲突自动串行化/拒绝（D16）+ 执行期 `StepResourceLockTable` + 未声明写步骤保守串行化<br>3. 扩展 R-13 细粒度 `allowed_resource_prefixes` 资源前缀门禁；按需补齐服务端 PG `PersistenceProvider` 解决咨询 `SubagentThread` 跨重启持久化（D10）<br>4. Web 端 Plan 卡片升级支持并发波次、依赖连线与自动串行化标注；步骤边界 Mid-turn Steering；IM 渠道 Plan 审批适配<br>5. 基于 `design-agent-evaluation.md` 的 4 分层等预算离线对照评测套件（三条硬准入 + 墙钟目标臂 + 成功率观察臂） | - **不做** 周期性 / 跨天任务调度（移入 P2）<br>- **不做** 跨 Pod 运行中 Plan 热迁移（保持 `INTERRUPTED` 不自动重跑语义）<br>- **不做** 二级以上嵌套咨询 | ~12–16 个新类/组件，~7 个既有文件修改，**0 份 DB 迁移**（复用 V74 表） |
| **P2：交互验收、周期任务桥接与高级治理**<br>（按 P1 评测与真实使用反馈定界） | 1. **完整交互式逐项交付验收阶段（R-16）**：启用 `AWAITING_ACCEPTANCE` → `ACCEPTED` / `RETURNED_FOR_REVISION`（零改表）及 `POST /acceptance` 端点，支持按步骤退回重规划/单步重跑<br>2. **周期性 / 跨天任务桥接（R-18）**：将验证成熟的 Team Plan 导出为静态 `Workflow`（`WorkflowDefinitionService`），衔接服务端定时调度（`AgentScheduler` CAS `claim` 模式 / `WorkflowRun` 独立每轮记录，会话归档后继续）<br>3. 可控二级嵌套（`maxDepth=2` + 链式环检测）<br>4. 单步审批模式与失败单步手动重试 UI<br>5. 会话 IDLE 时受控增删 Specialist | - 仍不做无边界自由群聊、共享可变团队长期记忆，也不另造独立 Team 定时器 | 视 P1 真实使用反馈定界 |

### 8.2 可执行验收标准（非主观感受）

#### P0 验收检查项（全部自动化测试 + 端到端冒烟通过方可合入）
- [ ] **CRUD、权限与开关**：用户 A 创建 Team 引用用户 B 未公开的 Specialist → 返回 `403/400`；非法 `handle` 或重名 → 返回 `400`；`team.enabled=false` 时关闭 Team 创建/会话入口以保障滚动升级安全。
- [ ] **一等公民事件穷举单测与多端贯通（D3 改 / R-19）**：新增穷举单测断言 `EventType.values() ⊆ SseEventHelper.EVENT_CLASSES.keySet()` 通过；`SseEventCodec` 往返测试覆盖 `TEAM_CONSULTATION` 与 `TEAM_PLAN`；`SessionEventDispatcher`、`SseEventBridge`、`ChatMessageService`/`SessionHistoryHelper`、`TranscriptRecorder`、`EventBridge` 全部打通——Web 刷新 `/history` 与 CLI/Desktop 重载 `.events.jsonl` 后咨询卡片与 Plan 卡片完整保留，老端遇未知事件零报错。
- [ ] **真实咨询检测与去重**：Commander 触发 `consult_specialist` 时，经 `TeamEventListener` 按序发出 `TEAM_CONSULTATION(STARTED → COMPLETED)`，携带同 `callId` 且摘要 ≤ 1KB；Web UI 仅渲染 1 张咨询卡片（与 `tool_type='team_consultation'` 的普通工具折叠条去重）。
- [ ] **反自问自答边界与纯观测口径**：Commander 仅输出正文 `@sec-expert 认为没有风险` 而不调工具 → **0 条** `TEAM_CONSULTATION` 事件、**0 条** `team.mention` SSE 事件；服务端 `TeamMentionScanner` 指标与审计日志准确记录 `consulted_in_turn = false` 与 `consultation_ids = []`。
- [ ] **咨询会话模型、并发容错与 `maxDepth=1`（D10）**：同轮并发咨询 3 个不同 Specialist，注入第 1 个超时失败 → 因 `ConsultSpecialistTool.failFast = false`，其余 2 个正常完成；对同一 `handle` 的并发咨询受 `SubagentThread.tryStart()` 串行保护，同会话跨轮追问延续同线程且触达 token 上限/显式 `reset_thread` 时正确重置；Specialist 工具集中不包含 `consult_specialist`、`propose_team_plan` 与 `escalate_for_replan`（咨询路径不注入 `escalate_for_replan`）。
- [ ] **预算预留金单测**：构造 Team Run `RunBudget` 显式设置 `reserveTokens = 15%` → 单测验证 Specialist（`subagentView=true`）触及 `softRemainingTokens()` 即被拒绝，Commander 的 15% 预留金不可被侵占。
- [ ] **正文 `@mention` 前端渲染边界与误判**：`linkifyTeamMentions` 单测 + `ChatMessagesPanel` 组件测试验证流式分 3 个 chunk 拼齐 `@sec-expert` 后正确渲染徽章；`@Autowired`、`ops@sec-expert.com`、围栏/行内代码内 `@sec-expert`、`https://a.com/@sec-expert` 全部 **0 误报**。
- [ ] **步骤授权边界与防篡改（R-13）**：单测/集成测试验证 ① `permission_mode = READ_ONLY` 步骤尝试调写文件工具在装配层已被移除，尝试通过通用工具执行 `forbidden_actions`（如 `GIT_PUSH`）被 `TeamStepAuthorizationLifecycle.beforeTool` 拦截（即便 `isSubagent()=true` 且 `autoApproveAll=true`）并落盘 `STEP_SCOPE_VIOLATION`；② 审批后篡改任一步骤的 `authorization_scope` 导致 `plan_hash` 校验返回 `409`，必须提交 `version + 1` 重新审批。
- [ ] **Step Artifact 可读性校验与写后回读（R-14）**：① 注入被删除、无权限或 SHA-256 不匹配的上游 `StepArtifactRef` → 下游步骤**不启动 LLM**，直接显式失败返回 `ARTIFACT_UNREADABLE`（绝不静默降级为 3,500 字摘要）；② 超过 4,000 字符的步骤摘要必含 `[TRUNCATED...]` 标记与完整 artifact 引用；③ `verify_after_write = true` 的步骤回读不匹配或缺失回读证据 → 显式返回 `WRITE_VERIFICATION_FAILED`。
- [ ] **退回重规划与 `STALE` 传播（D11 / D12 / R-15）**：① 执行步骤调用 `escalate_for_replan` → Plan 置 `PAUSED_NEEDS_REPLAN`、停止派发剩余步骤、`notifyTask` 唤醒 Commander，验证 Commander **绝不自动审批或自动派发**；② `maxReplans = 2` 下第 3 次 escalate 确定性转 `FAILED(REPLAN_LIMIT_EXCEEDED)`；③ 前置步骤结论推翻后，受影响的已 `COMPLETED` 下游自动标 `STALE`，`version + 1` 未显式处置 `STALE` 步骤会被 `TeamPlanValidator` 拒绝，重跑已完成步骤须经用户审批，Commander 汇总强制标注 `STALE` 步骤；④ 续跑步骤以隔离运行体启动并收到 `discovered_facts`/`suggested_options`。
- [ ] **P0 端到端顺序 Plan 闭环 + 崩溃 `INTERRUPTED` + 非阻塞验收对照（R-16 / §9.2）**：① Commander 提交 3 步顺序 Plan（`step_id` 合规 `^[A-Za-z_][A-Za-z0-9_]{0,31}$`）→ 落库 `AWAITING_APPROVAL` → 非所有者审批返 `403`、并发双批 1 成 1 返 `409` → 批准后在 Server 与 CLI 本地均能经 `TeamPlanExecutor` 严格按 1→2→3 串行执行并由 Commander 输出含「验收对照与未验证项清单」（缺失证据步骤强制标 `UNVERIFIED`）的汇总；② 模拟进程在步骤 2 `RUNNING` 时崩溃重启 → 重启恢复后步骤 2 与 Plan 落 `INTERRUPTED` 且**不自动重跑**。

#### P1 验收检查项
- [ ] **DAG 校验不变量**：含环 Plan（`s1 -> s2 -> s1`）、不存在的 `depends_on`、非法 `step_id`（如 `step-1`）、不存在的 `specialist` → `propose_team_plan` 全部确定性拒绝不落库。
- [ ] **并发波次、`depends_on` 与写冲突约束（R-17）**：① 4 步菱形 DAG（`s1` → 并发波次 `s2, s3` → 汇合 `s4`，只读/写隔离）在 `TeamPlanExecutor`（含 `__plan_root__` 合成根）下 `s2, s3` 实际并发重叠执行且局部失败不误杀独立分支；② 构造两无依赖步骤同声明 `WRITE repo:core-ai/src/foo.java` → 校验期按 D16 自动降级串行（或拒绝）且实测并发重叠度 = 0；③ 构造两未声明 `resource_claims` 的 `WORKSPACE_WRITE` 步骤 → 保守自动串行化，实测并发重叠度 = 0；④ 执行期注入动态同资源写碰撞 → 显式拦截 `RESOURCE_WRITE_CONFLICT`。
- [ ] **步骤边界 Mid-turn Steering**：Plan 执行中途用户发新消息 → 未开始步骤暂停派发、Plan 置 `PAUSED`，控制权交回 Commander。
- [ ] **IM 渠道适配**：IM 渠道支持 Plan 编号文本展示与 `approve plan <id>` / `reject plan <id>` 审批命令。
- [ ] **离线对照评测**：在 §5.5-4 评测集完成等预算对照跑分，满足三条硬准入（反例集劣化 ≤ 3%、自问自答率 < 1%、成本倍率 ≤ 4×），并产出含并发打断基线墙钟收益与成功率观察数据的基线报告。

---

## §9 风险、未决问题与源码新发现缺口（回答 Q28）

### 9.1 分级风险清单

| 编号 | 级别 | 风险描述 | 触发条件 | 缓解与兜底方案 |
|---|---|---|---|---|
| **RK-1** | **S1 阻断** | 并发咨询改写共享 `ExecutionContext` 或并发操作同一 `Agent` 实例导致状态损坏 / NPE | 直接复用 `SubAgentToolCall.startAndAwait` 或并发进入同一 `SubagentThread` | `ConsultSpecialistTool` 每次构造独立 `subContext` 并沿用 `SubagentThread.tryStart()` CAS 串行化同 `handle`；Plan 步骤强制隔离 child `AgentRun` / `FRESH` `Agent`。 |
| **RK-2** | **S1 阻断** | 审批越权、并发双批或审批后篡改授权范围导致越界执行/双倍扣费 | 沿用未验 owner 的 `approve` 路径，或未把 `authorization_scope` 纳入 `plan_hash` | 审批端点强制 `readableSessionMeta(sessionId, userId, true)`；`authorization_scope` 与 `carried_over_steps`/`rerun_steps` 全量入 `plan_hash` 并由 PG 原子 CAS 抢占。 |
| **RK-3** | **S1 阻断** | 多 Agent 递归互咨、无限 replan 或权限层被 `isSubagent()` 放行导致费用失控/越界写 | 开放嵌套咨询、无 `maxReplans` 上限、或误以为 `ServerPermissionLifecycle` 会拦住子代理 | P0 硬锁 `maxDepth = 1` + `maxReplans = 2` + `RunBudget` 15% 预留金；R-13 授权边界由独立 `TeamStepToolFilter` + `TeamStepAuthorizationLifecycle` 执行，绝不依赖 `ServerPermissionLifecycle`。 |
| **RK-4** | **S1 阻断** | 一等公民 `EventType` 滚动升级混部丢事件，或 10 处触点漏改一处导致静默黑洞 | 旧 Pod 未下线即开启 `team.enabled`，或漏改 `SessionEventDispatcher` / `SseEventHelper.EVENT_CLASSES` / `TranscriptRecorder` | 强制「全量 rollout 后再开 `team.enabled`」发布纪律；新增穷举单测 `EventType.values() ⊆ EVENT_CLASSES.keySet()` 与全链路集成测试锁死 10 处触点。 |
| **RK-5** | **S2 重大** | `ToolOrchestration` 既有 fail-fast 机制导致单个专家失败连带取消同批其他专家 | 直接把 `consult_specialist` 设为普通并发组而不改 `errored` 短路逻辑 | 在 `ToolCall` 新增 `failFast` 字段（默认 `true`，`ConsultSpecialistTool` 与 `EscalateForReplanTool` 设 `false`），`ToolOrchestration.runBatchConcurrently` 按批内工具策略决定是否短路。 |
| **RK-6** | **S2 重大** | 服务端 `PersistenceProviders.getDefaultPersistenceProvider()` 恒返回 `null` 导致咨询 `SubagentThread` 跨 Pod 重启失忆 | 未补服务端 PG `PersistenceProvider` 却假设咨询子对话可跨重启恢复 | P0 明确向产品与文档声明「咨询 `SubagentThread` 当前仅同 Pod 存活会话内续聊，重建后仅保留 Commander 侧摘要」，P1 视评测决定是否接 PG 持久化。 |
| **RK-7** | **S2 重大** | Step Artifact 跨 Pod / 跨 Sandbox 不可达或写后回读缺失，引发隐式错误传播 | 依赖 `ToolResultFileSaver` 本地相对路径或静默降级为 3,500 字摘要 | 启用 `StepArtifactStore` + `ArtifactHandoffVerifier`（Server 复用 `ArtifactStaging` 物化到 `/tmp/inputs/`），不可达直接显式 `ARTIFACT_UNREADABLE` 阻断；`verify_after_write` 强制回读校验。 |
| **RK-8** | **S2 重大** | 简单查询被 Commander 过度拆解与频繁咨询，或并发波次出现同文件写冲突 | 缺乏复杂度缩放规则或缺少写隔离校验 | `TeamPromptBuilder` 明确简单问题不拉团；P1 通过 `resource_claims` + `StepResourceLockTable` + 未声明写步骤保守串行化杜绝并发写冲突；P1 反例评测集把关。 |
| **RK-9** | **S2 重大** | 团队成员的 `AgentDefinition` 被作者事后删除、撤权或破坏性修改 | 长期保留的 Team 或重建中的历史 Session | 创建会话时冻结 `teamSnapshot`；执行前实时复核权限与可用性，失效成员优雅降级为 `UNAVAILABLE` 报错而不整会话崩溃。 |
| **RK-10** | **S2 重大** | IM 群聊渠道直接输出裸 `@handle` 触发真实群成员误通知 | Team 接入 Slack / Telegram / 飞书等群组通道 | `ChannelEventBridge` 对白名单 `@handle` 做行内代码/括号转义降级。 |
| **RK-11** | **S3 建议** | 新增代码继续堆砌进已达 28KB 的 `AgentSessionManager` 导致可维护性恶化 | 直接在 `AgentSessionManager` 中写 Team 装配与 Plan 调度 | 抽出独立 `TeamSessionAssembler`、`TeamModule` 与 `TeamPlanService`，对 `AgentSessionManager` 仅做最小委托入口。 |
| **RK-12** | **S3 建议** | 模型在文本中出现未咨询的 `@specialist` 自问自答，或汇总淡化 `STALE`/未验证项 | 弱模型指令遵循不佳 | UI 严格区分咨询卡片与正文标签；`PlanAcceptanceBuilder` 强制确定性列出 `UNVERIFIED` 与 `STALE` 步骤；离线评测纳入 `unbacked_specialist_citation_rate`。 |

### 9.2 未决问题与前置核查项

1. **未核实项前置确认（实现前补齐）**：核对 `core-ai-cli` 的 `RemoteApiClient.java` SSE 解析对新增一等公民 `EventType`（`team_consultation`、`team_plan`）的容错与解析分支；确认 `core-ai-desktop` 前端 `app.ts` 同步适配版本。
2. **Commander 默认系统模板内容**：若用户建 Team 时不想手写 Commander，需要产品与架构共同确认系统默认 `system-default-team-commander` 的模型选择与基础提示词。
3. **跨 Pod 运行中 Plan 崩溃语义（v0.3 已落定）**：采纳建议——进程/Pod 重启扫描到残留 `EXECUTING` Plan 与未终结 `RUNNING` 步骤时，一律标为 **`INTERRUPTED`** 且**不自动重跑**（遵循 `design-async-agent-invocation-and-kafka.md` 不变量，避免未知外部写副作用重复执行），由用户显式确认重跑或基于既有成果开修订版（已写入 §4.3、§5.4-1 与 §8.2）。
4. **既有独立缺陷（`AGENT_WAIT` 漏映射，单列修复）**：`EventType.java:8-45` 共 18 个枚举值，`SseEventHelper.EVENT_CLASSES`（`:54-72`）仅映射 17 项，缺 `AGENT_WAIT` 导致多 Pod 转发被 `SseEventCodec.fromJson` 静默丢弃。按 §10.2 要求在 P0 新增穷举单测 **`EventType.values() ⊆ SseEventHelper.EVENT_CLASSES.keySet()`** 时将同步暴露该既有缺口，需在合入单测前顺带补齐 `SseAgentWaitEvent` 映射或清理 `AGENT_WAIT`（单列独立 commit，不混入业务逻辑）。

### 9.3 v0.3 复读源码新发现的既有缺口（未在 R-13–R-19 中点名，单独登记）

本轮重读目标模块源码时，额外发现 5 处「若不提前堵住、实现时必然撞毁在旧代码上」的真实缺口（均经源码实读确认，不混入 R 条目）：

| # | 发现缺口 | 源码证据（`file:line`） | 撞毁后果与本版已给出的对策 |
|---|---|---|---|
| **G-1** | **`ServerPermissionLifecycle` 对所有子代理无条件放行** | `core-ai/src/main/java/ai/core/session/ServerPermissionLifecycle.java:178-188`（`:179 autoApproveAll`、**`:180 if (executionContext.isSubagent()) return true;`**） | 即使在 CLI 关闭 `autoApproveAll`，`ServerPermissionLifecycle` 也不会对任何 Specialist 执行权限拦截；且若借抛 `ToolCallDeniedException` 拦截，会在 `InProcessAgentSession.java:236-241` 强杀整条 Commander 会话。**对策**：R-13 在 §5.3-4 设计独立的 `TeamStepToolFilter` + `TeamStepAuthorizationLifecycle`（抛专用 `StepScopeViolationException` 由 `TeamPlanExecutor` 局部捕获）。 |
| **G-2** | **`GraphValidator.NODE_ID` 正则与原文档 `step_id` 冲突** | `core-ai/src/main/java/ai/core/workflow/engine/GraphValidator.java:19`（`Pattern.compile('[A-Za-z_][A-Za-z0-9_]*')`）对比原稿 §5.3-1（`^[a-zA-Z0-9_-]{1,32}$`） | 模型一旦生成 `step-1` 或 `1_fetch` 形式的 `step_id`，传入 `ai.core.workflow.engine.GraphValidator` 立刻触发 `invalid node id` 校验失败。**对策**：§5.3-1 已将 `step_id` 强制收紧为 `^[A-Za-z_][A-Za-z0-9_]{0,31}$`，与纯核 100% 对齐，避免双向映射 bug。 |
| **G-3** | **服务端默认 `PersistenceProvider` 恒为 `null`** | `core-ai/src/main/java/ai/core/bootstrap/AgentBootstrap.java:89-108`（从未调用 `setDefaultPersistenceProviderType`）；`PersistenceProviders.java:18-20`；`SubAgentAssembler.java:245-246`；`SubagentThreadRegistry.java:108-228` | 服务端 `SubagentThreadRegistry` 的 `persist` / `persistAll` / `evictIfNeeded` / `ensureIndexLoaded` 当前全部是 no-op，D10 若不说明此事实会让实现方误以为 `SubagentThread` 在服务端已自带跨重启持久化与内存驱逐。**对策**：已在 §3.1 与 §5.1-5 显式标明服务端当前纯内存态边界（并列为 RK-6 与 P1 增强项）。 |
| **G-4** | **一等公民事件（D3 改）除 §10.2 的 5 处外，还有 5 处静默丢事件断口** | `SessionEventDispatcher.java:30-53`（`default -> {}`）；`ExecutionContext.java:88`（无通用 `dispatch`，仅有 `WaitEventListener`）；`TranscriptRecorder.java:228-317`；`cli/appserver/EventBridge.java:36-158`；`ChatMessage.java:9-102` + `SessionHistoryHelper.java:32-60` | 仅改 §10.2 提到的 5 处而不补这 5 处：① `core-ai` 工具根本发不出新事件；② `SessionEventDispatcher` 会把事件全部扔进 `default -> {}`；③ CLI/Desktop 的 `.events.jsonl` 与 `EventBridge` 静默丢失；④ `/history` 缺 DTO 映射。**对策**：§4.4-2 与 §4.4-3 已镜像 `WaitEventListener` 补齐 `TeamEventListener` 并把完整 10 处触点写入清单与 §8.2 验收。 |
| **G-5** | **`ToolResultFileSaver` 写失败静默降级且写本地相对路径** | `core-ai/src/main/java/ai/core/tool/ToolResultFileSaver.java:54-66`（写错 log WARN 退回内联文本；非 sandbox 用 `Path.of(localPath)` 写相对 cwd） | 无法支撑 R-14 跨 Pod / 跨 child `AgentRun` sandbox 的可验证交接。**对策**：§5.4-2 改为独立 `StepArtifactStore` SPI，CLI 落地确定工作区路径，Server 端直接复用既有 `ArtifactRef` + `ArtifactStaging`（`ArtifactStaging.java:27-154`）+ `StagedFile`（`StagedFile.java:4`）物化至 `/tmp/inputs/<stepId>/<fileName>`。 |

---

## §10 决策台账（D1–D17）

以下每一条均可供用户直接拍板（标明「需拍板」的建议在进入编码前逐条确认）：

| 编号 | 决策问题 | 候选选项 | 推荐 | 一句话理由 | 是否需用户拍板 |
|---|---|---|---|---|---|
| **D1** | **Team 配置的归属形态** | **A**：新增独立持久化实体 `AgentTeam`（PG `app.agent_teams`），组合引用现有 `AgentDefinition`<br>**B**：不建新表，仅在 `AgentDefinition` 上扩展分组与 `subAgentIds` 元数据 | **推荐 A** | 允许同一 Specialist 复用于多团队且拥有独立的 `@handle`/角色/预算策略，不污染单 Agent 发布门禁。 | **是** |
| **D2** | **咨询（Consultation）的底层机制** | **A**：新增专用工具 `consult_specialist`（独立 `subContext` + 复用 `SubAgentAssembler`）<br>**B**：复用 `TaskTool`（`task`）加元数据字段<br>**C**：不走 Tool Call，用自定义结构化输出协议 | **推荐 A** | 100% 确定性可检测、独立审计与并发安全，且零破坏现有 `TaskTool` 与 `SubAgentToolCall`。 | **是** |
| **D3** | **Team SSE 事件通道选型** | **A**：P0–P1 复用 `EventType.CUSTOM`（`team.*` 命名空间 + `schema_version: 1`），并用 `tool_type` 去重<br>**B**：直接新增多个一等公民 `EventType` | **推荐 A** | 零多 Pod 滚动升级丢事件风险（`SseEventCodec` 兼容）、免费获得 `ChatMessageService` 历史持久化与老端安全降级。 | **是** |
| **D4** | **Plan 审批机制选型（P1）** | **A**：跨 Turn 持久化提案审批（`propose_team_plan` 落库后结束当前 Turn，用户随时批准/拒绝触发下一 Turn）<br>**B**：复用 `PermissionGate` 内存阻塞当前 Turn 等待审批 | **推荐 A** | 彻底规避 `autoApproveAll=true`、`DENY` 强杀 Turn、300s 超时与 Pod 重启丢状态四大源码级缺陷。 | **是** |
| **D5** | **Team 会话中用户输入句首 `@handle` 的语义** | **A**：禁用 `AtMentionParser` 伪造 `task` 路径，把句首 `@handle` 作为带定向提示的用户消息送给 Commander 处理<br>**B**：保留直连路由，直接跳过 Commander 由该 Specialist 回复 | **推荐 A** | 保持 Commander 单一协调与提案审批闭环，防止旁路导致上下文割裂与 Plan 状态失步。 | **是** |
| **D6** | **P0 交付边界与 Flyway 迁移拆分** | **A**：P0 交付「Team 配置 + 咨询检测/SSE + 正文 `@handle`」，P1 交付「DAG Plan 审批与调度」（分 V73 / V74 两张迁移）<br>**B**：P0 一次性同时交付咨询与完整 DAG Plan 审批调度 | **推荐 A** | 把 P0 控在 1–2 个实现批次内快速验证真实价值，避免一次性铺开 6 个模块与高复杂度状态机。 | **是** |
| **D7** | **Specialist 嵌套咨询策略** | **A**：P0–P1 严格限制 `maxDepth = 1`（禁止 Specialist 再咨询他人），P2 再评估 `maxDepth = 2`<br>**B**：首期即允许任意深度嵌套咨询 | **推荐 A** | 从架构上杜绝生产级多代理无限互咨与费用雪崩风险（回应 MAST 与 E2 事故）。 | 建议默认采纳（用户有异议再改） |
| **D8** | **Team 会话中途是否允许切换 Team / Commander** | **A**：P0–P1 禁止中途切换（换团开新会话）<br>**B**：允许任意时刻热切换 Team 与 Commander | **推荐 A** | 避免历史上下文角色漂移、已生成 Plan 与成员权限失配，大幅降低 `SessionRebuildManager` 复杂度。 | 建议默认采纳（用户有异议再改） |
| **D9** | **Plan 的 DAG 执行底座与纯核所属模块** | **A**：把 Plan 提交成真正的 `WorkflowRun`（复用 `Planner`/`WorkflowAdvancer` 全链路）<br>**B**：只复用 `workflow/engine` 纯核心（`Planner`/`GraphValidator`/`Frontier`/`RunState`），自建 `app.team_plan_steps` 日志 + `TeamPlanAdvancer`<br>**B′（B 的必要前置，最终采纳）**：把 `workflow/engine` 纯核从 `core-ai-server` 原样搬入 `core-ai`（`ai.core.workflow.engine`），`TeamPlanExecutor` 留 `ai.core.agent.team.plan`<br>**C**：完全自研调度器，不复用 workflow 包 | **采纳 B′** | Server 已有生产级 DAG 纯核（含环检测、并发扇出、join、skip 传播），重写调度器是重复造轮子；但把 Plan 做成 WorkflowRun 会引入「发布版本钉死 + 快照 agent + 两套 UI」的成本，得不偿失。用户 2026-12-09 在 `cli-20261209-205102-s3cq` 拍板 **Plan 执行必须能在 CLI 本地跑**：`core-ai` 不能依赖 `core-ai-server`，故只能搬纯核而非 import server 包。搬迁范围仅 `workflow/engine` 12 个类；`WorkflowAdvancer`/`WorkflowJournal`/`WorkflowRun`/`WorkflowNodeRun`/executor 留 server，**不做 Full 泛化** | **已拍板（2026-12-09）** |
| **D10** | **Specialist 的会话模型** | **A**：咨询复用 session 内 `SubagentThread`（`ContextPolicy.SESSION`，跨 Turn 继续同一子对话）；Plan 步骤每次新起 child `AgentRun`<br>**B**：所有 Specialist 调用一律每次新起（现状设计稿写法）<br>**C**：每个 Specialist 一个独立 Chat Session，由 Commander 关联 | **推荐 A** | 代码默认就是 A 的一半：`SubAgentToolCall` 默认 `ContextPolicy.SESSION`，`SubagentThreadRegistry` 已按 `sessionId~sub~taskId` 持久化完整消息并在重建后 rehydrate；Plan 步骤跨 Turn 后台执行，必须与用户新消息解耦，故走 child `AgentRun`。 | **是** |

### 10.1 用户拍板记录（2026-12-09）

> 本节由主 agent 记录用户对 D1–D8 的拍板结果，属**记录性质**，不改写 §10 原始推荐与理由。用户原话：「按你推荐的来吧」。

| 决策 | 结论 | 落地要点 |
|---|---|---|
| **D1** | **采纳 A** | 新增独立 `AgentTeam` 实体（PG `app.agent_teams`），组合引用 `AgentDefinition` |
| **D2** | **采纳 A** | 新增专用工具 `consult_specialist`，不复用 `TaskTool` |
| **D3** | **采纳 A** | P0–P1 复用 `EventType.CUSTOM` + `team.*` 命名空间 + `schema_version: 1` |
| **D4** | **采纳 A** | Plan 审批跨 Turn 持久化，不复用 `PermissionGate` |
| **D5** | **采纳 A** | Team 会话句首 `@handle` 归 Commander，禁用 `AtMentionParser` 引导的直连 specialist 路径 |
| **D6** | **采纳评审折中方案（修正原推荐 A）** | **P0 交付**：Team 配置 + 咨询检测/SSE + 正文 `@handle` + **单层顺序 Plan 提案与审批执行**（步骤按声明顺序串行，每步完成后再启动下一步）。**P1 交付**：并发波次（`parallel_group`）与 `depends_on` 显式依赖调度。**理由**：原推荐 A 把「提案 → 批准 → 执行」整段留到 P1，等于第一版不交付用户需求 R5–R7（见 §11 R-01）；折中只延后 DAG 的并发/依赖部分，需求闭环在第一版成立。**Flyway 仍拆 V73 / V74 两文件，但两张迁移均随 P0 交付**。 |
| **D7** | **采纳 A** | P0–P1 严格 `maxDepth = 1`，禁止 Specialist 再咨询 |
| **D8** | **采纳 A** | P0–P1 禁止中途切换 Team / Commander，换团开新会话 |

**对设计的连带影响（修订轮必须处理）**：① §2.5 / §8.1 的 P0 范围与「明确不做」清单需按上表 D6 重写；② §5.4 调度器需补「单层顺序模式」作为 P1 并发模式的退化形式（同一 `TeamPlanExecutor`，`parallel_group` 恒为单成员即可复用同一代码路径）；③ §6.3 迁移清单需确认 V73/V74 同属 P0；④ §8.2 验收标准需补「P0 端到端：提案 → 用户批准 → 顺序执行 → 汇总」一条。

### 10.2 用户追加决策（2026-12-09 续，覆盖 v0.2 部分结论）

> 本节记录用户在二次评审后追加的三条方向，属**记录性质**。v0.2 正文与 §4.4、§5、§6、§7 的实现口径以本节为准，需由作者在 v0.3 修订轮改写。

| 决策 | 用户结论 | 对 v0.2 正文的覆盖关系 | v0.3 必改项 |
|---|---|---|---|
| **D3（改）** | **改为新增一等公民 `EventType`，不复用 `EventType.CUSTOM`**。Team 事件必须是强类型事件，不使用 `team.*` 字符串命名空间 | 覆盖 §10.1「D3 采纳 A」、§4.4 整节（D3 现结论作废）、§5.1-3、§6.1、§6.4、§7.1、§7.2、§8.2 中所有「经 `CustomEventEmitter` 发 `team.*`」的表述 | ① 定义新事件类型（建议 2 个：`TEAM_CONSULTATION` 承载 started/completed/failed，`TEAM_PLAN` 承载 proposed/approved/rejected/step_*/completed/failed）；`team.mention` **不再做成 SSE 事件**，仅作服务端指标与审计（前端本地白名单渲染即唯一显示源，与本决定一致）；② 逐项登记：`EventType`、`SseBaseEvent` 子类、`SseEventBridge`、`SseEventHelper.TYPE_MAP` **与** `EVENT_CLASSES`（缺一处即跨 Pod 静默丢事件，`AGENT_WAIT` 即此缺陷）、`ChatMessageService` 历史持久化（现有持久化只挂 `onCustomEvent`，新事件必须显式加）、前端 `Chat.tsx` reducer + `utils.ts` 历史还原；③ 补一条穷举单测 `EventType.values() ⊆ EVENT_CLASSES.keySet()`（该测试可同时把 `AGENT_WAIT` 的既有缺陷暴露出来）；④ 滚动升级说明：新事件在旧 Pod 的 `EventType.valueOf` 会失败并被 `SseEventCodec` 丢弃，需在 Team 特性开关上要求全量 rollout 后再开启，而非长期以 CUSTOM 规避 |
| **D9（新）** | **已拍板（2026-12-09，`cli-20261209-205102-s3cq`）：采纳 B′** —— `workflow/engine` 纯核（12 类）从 `core-ai-server` 原样搬入 `core-ai` 的 `ai.core.workflow.engine`；`TeamPlanExecutor` 落 `ai.core.agent.team.plan`（Plan 须能在 CLI 本地执行）；`WorkflowAdvancer` / `WorkflowJournal` / `WorkflowRun` / `WorkflowNodeRun` / executor 留 server，不做 Full 泛化 | 覆盖 §5.3–§5.4 的 `TeamPlanExecutor` 自研调度假设；同时解掉原落点矛盾：`ai.core.agent.team.plan` 属 `core-ai`，无法 import `ai.core.server.workflow.engine`，只有搬纯核才能同时满足 D9-B 与 CLI 本地执行 | **已改写 §5.4** 并补边界：`TeamPlanAdvancer` 与 `WorkflowAdvancer` 只共享纯 fold、不共享运行态；`CANCELLED` / `NEEDS_REPLAN` 不进 `NodeFactStatus`；多根 Plan 需合成 `__plan_root__` 以满足 `GraphValidator` 单入口不变量。§6.1 已补纯核搬入行与 `TeamPlanExecutor` 落点理由 |
| **D10（新）** | Specialist 是「一个 task 一条可持续子对话」还是「每次新起」还是「独立 Session」，需明确定义 | 覆盖 §1.5 末段「不做 Thread 订阅式长驻 Specialist；每次咨询启动独立 Specialist 实例」与 §5.1-3 的实现铁律 | 按用户拍板改写；若采纳 A，需在 §5.1 明确：咨询走 `SubagentThread`（`ContextPolicy.SESSION`，跨 Turn 继续），Plan 步骤走 child `AgentRun`（每次新起、靠 Step Artifact 传递），并补线程级 token 上限与显式 reset 语义 |
| **D11（新）** | **必须有退回重规划能力**（用户 2026-12-09 明确要求，参考 `marketing-studio/docs/design-docs/route-agent-architecture-proposal.md`） | 覆盖 §5.3 `on_failure` 二值枚举、§5.4 调度表、§5.5-1 失败传播整节、§6.3 工具清单、§8.2 验收项 | 详见 §10.3：`on_failure` 增 `ESCALATE_TO_REPLAN`；步骤状态增 `NEEDS_REPLAN`；新增 `escalate_for_replan` 工具（仅执行路径注入）；`TeamPlanAdvancer` 在 `NEEDS_REPLAN` 时停止派发并 `notifyTask` 唤醒 Commander；修订版 `version+1` 重新走审批，绝不自动重派；`maxReplans` 默认 2 |
| **D12（新）** | replan 后续跑是否要「带原上下文续跑」 | 覆盖 §5.4 跨步骤数据传递、§5.1-3 Specialist 实例化铁律 | 若采纳 A（推荐）：escalation payload 承载 `discovered_facts` / `suggested_options`，续跑 Agent 每次新起；正文需明确「不承诺原对话续跑」这一能力边界，不得照抄参考方案的 `coreAiSessionId` 续跑表述 |

**附：server workflow 现有能力（D9 的事实依据，均为本次实读）**

| 能力 | 实现 | 对 Team Plan 的可用性 |
|---|---|---|
| DAG 就绪集计算、并发扇出、join、skip 传播 | `workflow/engine/Planner.java:21-68`（纯函数 fold，边裁决派生不落库） | 可直接复用；无环、单调格保证死锁-free |
| 环检测、单入口、可达性校验 | `workflow/engine/GraphValidator.java:21-49,102-128` | 可直接复用为 Plan 校验 |
| 就绪队列驱动、并发派发、在途聚合 | `workflow/WorkflowAdvancer.java:59-110,124-154` | 语义可镜像；但入参是 `WorkflowRun`/`WorkflowJournal` |
| 崩溃恢复与多副本抢占 | `WorkflowRunnerJob.java:41-48`（60s fixed-rate）+ 租约 `leaseUntil`/`claimedBy` | 模式可借鉴；Plan 需要同等的「Pod 死后归属」语义 |
| 人工审批暂停/恢复 | `HumanInputExecutor` + `WorkflowRunService.resume(...):267`（`HUMAN_INPUT` → `WAITING` → `PAUSED`） | 仅节点级暂停；Plan 级审批发生在 Run 创建之前，另有语义 |
| Agent 节点 = 解耦子 Run | `executor/AgentExecutor.java:60-81` + `StoreAgentRunGateway.java:98-127`（500ms 轮询、2h 上限、1800s stale） | 正是 D10 中「Plan 步骤 = child AgentRun」的现成实现 |
| 上游输出注入下游 | `VariablePool` + <code v-pre>{{ nodes.x.output }}</code> 模板渲染 | 可对应 Step Artifact 传递 |
| **不能直接用的部分** | ① `createRun` 必须钉住已发布版本（`WorkflowRunService.java:85-112`），Plan 是运行时生成的图；② AGENT 节点要求版本内嵌 agent 快照（`StoreAgentRunGateway.java:148-161`）；③ workflow 节点事件不进入会话 SSE（`run.sessionId` 仅用于通知，`WorkflowRunner.java:122,296,309`）；④ `PAUSED` 只由 `HUMAN_INPUT` 触发，不支持「用户中途发消息打断 Plan」 | 决定了「Plan ≠ WorkflowRun」；只复用纯核心 |

> **D9 已拍板后的口径（2026-12-09）**：上表「可直接复用」的纯核已从 `ai.core.server.workflow.engine` 原样搬入 `core-ai` 的 `ai.core.workflow.engine`（2026-12-10 落地，见 §10.4），因此复用路径成立、只是包名变更；「不能直接用的部分」结论不变，`WorkflowAdvancer`/`WorkflowJournal`/executor 仍只属于 server。

### 10.3 退回重规划（Replan Escalation）— 用户追加要求（2026-12-09）

> 用户要求：**必须有退回 replan 的能力**，参考 `D:\marketing-studio\docs\design-docs\route-agent-architecture-proposal.md`（§3.2 状态机、§3.4 防退化、§4.3 `escalate_for_replan`、§5 静默 vs 唤醒）。
> v0.2 正文只有 `on_failure = FAIL_BRANCH | CONTINUE_BEST_EFFORT`（§5.3），失败只能级联 `SKIPPED` 并如实报告，**没有任何把「计划前提已失效」送回 Commander 重规划的路径**，属真实能力缺口。

**参考方案的关键机制（原文实读，非转述）**：

| 机制 | 原文位置 | 内容 |
|---|---|---|
| 步骤级退回工具 | `route-agent-architecture-proposal.md:223-232` | `Execute` Agent 标配 `escalate_for_replan`，参数 `plan_item_id` / `reason`（`BUDGET_INSUFFICIENT` \| `ACCOUNT_UNAUTHORIZED` \| `PREMISE_INVALID`）/ `discovered_facts` / `suggested_options`；调用后当前 run 挂起、`PlanItem` 置 `NEEDS_REPLAN` |
| 状态回流 | 同上 `:150-153` | `RUNNING → NEEDS_REPLAN → DRAFT`（唤醒 Route 生成修订版），而非 `FAILED` 终态 |
| 唤醒边界 | 同上 `:240-247` | 只有 `NEEDS_REPLAN` / 阶段里程碑 / 重试耗尽这三类唤醒 Route；进度心跳、商户解锁、直连微调一律静默写账本 |
| 防失控红线 | 同上 `:249-251` | Route 被唤醒后**只允许输出汇报文本或起草修订 DRAFT，绝不自动审批或自动重新派发 Execute**；同窗口多事件 debounce，只唤醒一次 |
| 目标合同而非静态脚本 | 同上 `:168-169` | 用户批准的是 What & Guardrails，Specialist 在红线内自主；越界才升级重规划 |

**core-ai 侧的落点（本次实读核实）**：

1. **唤醒 Commander 无需新机制**：`InProcessAgentSession.notifyTask(...)`（`:572-585`）把一条 `CommandMode.TASK_NOTIFICATION` 入队（`SessionCommandQueue:76`），会话空闲时自动起一个 Turn；且该路径已跨 Pod 打通（`CommandType.TASK_NOTIFICATION` → `InProcessCommandHandler:212` → `session.notifyTask`），后台步骤与唤醒方不需要同进程。优先级 `TASK_NOTIFICATION(0) < USER_INPUT(1)`（`SessionCommandQueue:257-265`），即用户消息永远排在系统唤醒之前，符合预期。
2. **系统推进 + 步骤自报**可并存：`TeamPlanAdvancer` 是确定性的（见 §10.2 D9），但步骤 Agent 需要一个**只发信号、不做决策**的出口；把它做成受控工具而不是让模型改状态，决策权留在状态机。
3. **不能自动重派**：与 D4（跨 Turn 持久化审批）天然一致——修订版 Plan 一律 `version + 1` 重新进入 `AWAITING_APPROVAL`，复用同一条审批链路，不新增第二条执行授权路径。
4. **续跑能力是缺口**：`AgentRun` 没有 `sessionId`/resume 字段（`AgentRun.java` 全 52 行实读；`TriggerType` 只有 `SCHEDULE/MANUAL/API/WEBHOOK/WORKFLOW`），`AgentRunner.run(...)` 每次新起（`:131-177`）。所以参考方案里「带原 `coreAiSessionId` 续跑」在 core-ai 的 Plan 步骤路径上**目前不成立**，必须显式选一个替代语义（见 D12）。

**新增与修改项（v0.3 必改）**：

- `on_failure` 增加第三个值 **`ESCALATE_TO_REPLAN`**（枚举变三值：`FAIL_BRANCH` / `CONTINUE_BEST_EFFORT` / `ESCALATE_TO_REPLAN`），默认仍 `FAIL_BRANCH`；
- `TeamPlanStep.status` 增加 **`NEEDS_REPLAN`**，计划级增加 `replan_count`、`last_replan_reason`、`superseded_by_plan_id`；
- 新增工具 **`escalate_for_replan`**（`ai.core.agent.team`，`TOOL_NAME = 'escalate_for_replan'`，`failFast = false`），仅注入 **执行** 路径的步骤 Agent，**绝不注入咨询路径**（咨询是只读的，没有前提失效问题，避免咨询专家误触发重规划）；
- 状态机：`RUNNING → NEEDS_REPLAN`（步骤级）→ 计划级 `PAUSED_NEEDS_REPLAN` → `notifyTask` 唤醒 Commander → 生成 `version+1` DRAFT → `AWAITING_APPROVAL` → 批准后从**未完成步骤**继续（不回滚已完成步骤，除非用户显式要求重跑）；
- 边界：**每份 Plan 的 replan 次数上限 `maxReplans`（默认 2）**，超出后置 `FAILED` 并要求用户介入，防 E2 式循环；同窗口多步骤同时 escalate 时按 `plan_id` 合并只唤醒一次；
- 度量：`team.plan.replans.total`（标签 `reason`）与 `plan.first_pass_rate`，对应参考方案 §8 Phase 2 的三项指标之一。

| 编号 | 决策问题 | 候选选项 | 推荐 | 一句话理由 | 是否需用户拍板 |
|---|---|---|---|---|---|
| **D11** | **退回重规划的触发与决策权** | **A**：步骤 Agent 用 `escalate_for_replan` 自报 + 确定性失败规则（可配 `ESCALATE_TO_REPLAN`），系统状态机置 `NEEDS_REPLAN`，唤醒 Commander 出修订版<br>**B**：只由确定性规则触发，模型不能主动升级<br>**C**：不做 replan，`FAIL_BRANCH` 后仅如实报告 | **推荐 A** | 前提失效（预算不足、账号无权限、事实与假设相反）只有执行方才知道，必须给它一个「只发信号不改状态」的出口；决策权与派发权仍留在状态机与审批环节 | **是** |
| **D12** | **replan 后续跑语义** | **A**：靠 escalation payload（`discovered_facts` + `suggested_options`）与 Step Artifact 传递关键事实，步骤 Agent 每次新起<br>**B**：为步骤新增 transcript 持久化，按（team session, specialist）续跑，接近参考方案的「带原 session 续跑」<br>**C**：把 Plan 步骤也放进 `SubagentThread`，用线程续跑 | **推荐 A（P0）**，B 视 P1 评测再定 | A 零新增存储、与 D10「Plan 步骤走 child AgentRun」一致；C 会把步骤绑回会话串行 Turn，直接冲突 | **是** |

---

### 10.4 D9 落定：引擎纯核搬迁与 Plan 执行器落点（2026-12-09）

> 用户 2026-12-09 在 `cli-20261209-205102-s3cq` 拍板：**Agent Team 的 Plan 执行要能在 CLI 本地跑**。本节是 §10.2 D9 的最终形态与实现边界。**纯核搬迁已于 2026-12-10 落地**（见本节「5）落地记录」）；Team Plan 本体仍未实现。

**1）结论与因果链**

- 采纳 **D9-B′**：`TeamPlanExecutor` 留 `ai.core.agent.team.plan`（`core-ai`），复用**同模块**的 `ai.core.workflow.engine` 纯核；`WorkflowAdvancer` / `WorkflowJournal` / `WorkflowRun` / `WorkflowNodeRun` / 全部 executor / `PgWorkflow*` / 发布与 API 全部留在 `core-ai-server`，**不做 Full 泛化**。
- **为什么必须搬，而不是 import**：Gradle 依赖单向——`core-ai-cli` → `core-ai`（`build.gradle.kts:254`），`core-ai` → `core-ai-api`（`:79`），`core-ai-server` → `core-ai`（`:191`）；`core-ai` 不能反向依赖 `ai.core.server.*`。原 v0.2 同时写「`TeamPlanExecutor` 在 `ai.core.agent.team.plan`」与「只复用 server 的 `workflow/engine`」，编译层面不成立；纯核搬入 `core-ai` 后两条同时成立，矛盾消解。
- **为什么不是 Full 泛化**：`WorkflowAdvancer` 的入参是 `WorkflowRun` + `WorkflowJournal`，泛化 drive loop 需要把租约、run 状态机、`ScopeFrame` 一并抽象成引擎级 record；当前 Team Plan 只有 `TeamPlanAdvancer` 一个潜在消费者，先付抽象税没有收益。等两边 drive loop 都落地后按重复度再评估。

**2）搬迁边界（2026-12-10 已按此执行，实际数量与下表逐条一致）**

| 项 | 数量 | 说明 |
|---|---|---|
| 搬入主代码 | 12 个类 | `core-ai-server/.../workflow/engine/` 全量；当前 import 仅 `java.util`，零 server 依赖 |
| 搬入测试 | 4 个 | `PlannerTest` / `GraphValidatorTest` / `DominatorValidatorTest` / `ResumeFromNodeEngineTest`（仅 JUnit + `java.util`） |
| server 改 import（主） | 21 个文件 / 38 行 | 全部位于 `ai.core.server.workflow` 及其 `executor` 子包（引擎包自身不计） |
| server 改 import（测试） | 18 个文件 / 37 行 | 同上 |
| 目标包 | `ai.core.workflow.engine` | 与源包同构：只改 `package` 与 `import`，类名/签名/可见性零改动 |
| 构建配置 | 0 改动 | server 已依赖 core-ai（`build.gradle.kts:191`）；纯核不引入新依赖；仓内无 `module-info.java` |

**3）验收与护栏**

1. workflow 全量测试在 server 通过（`WorkflowAdvancerTest` / `WorkflowNodeAdvancerTest` / `WorkflowExecutorTest` / `PlannerTest` 等），且搬迁 PR 无逻辑 diff（纯 move + import 重写）。
2. core-ai `ciCheck`（checkstyle/pmd/spotbugs/test，`build.gradle.kts:113-124`）通过。
3. 新增护栏单测：扫描 `ai.core.workflow.engine` 源文件，断言不出现 `ai.core.server.` 与 `java.io`/`java.nio`/`java.net`/`java.sql` 导入，且不出现 `version` / `lease` / `session` / `approval` 字段名。目的：防止纯核被第二个消费者逐步渗透成「带租约/版本/审批」的伪引擎。

**4）已知适配缺口（实现 Plan 时处理，不在搬迁中改引擎语义）**

- `GraphValidator` 要求恰好一个无入边节点（`GraphValidator.java:34-36`）；P1 多根 Plan 需在 fold 前合成 `__plan_root__`。
- `NodeFactStatus` 只有 `RUNNING` / `COMPLETED` / `SKIPPED` / `FAILED`（`NodeFactStatus.java:11-15`），`CANCELLED` / `NEEDS_REPLAN` 由 `TeamPlanAdvancer` 在 fold 外处置。
- `OutcomeKind` 只有 `NORMAL` / `BRANCH`（`OutcomeKind.java:10-11`）；`ESCALATE_TO_REPLAN` 建议表达为「失败事实 + 外部停止派发标志」，不扩引擎枚举。

**5）落地记录（2026-12-10，行为不变重构）**

| 项 | 结果 |
|---|---|
| 提交 | `1934b59e1`（纯搬迁 + import 改写）、`a2916fbb3`（护栏单测），已 ff 并入本地 `master`（无 merge commit），**未 push** |
| 改动面 | 56 个文件 = 12 主 + 4 测试搬入 + 39 个 server 文件改 import + 1 个新护栏测试；无 VERSION / build / 文档改动 |
| 纯 move 证明 | `git diff -M -U0 1934b59e1` 过滤 `package`/`import` 行后剩余差异 **0 行**；16 个文件均被识别为 rename（相似度 85%–99%） |
| 旧包残留 | 全仓 `*.java` 中 `ai.core.server.workflow.engine` **0 命中**；server 侧旧 `workflow/engine` 目录（main + test）已删除 |
| 门禁 | `:core-ai:ciCheck --rerun-tasks` 通过；`:core-ai-server:test --rerun --tests 'ai.core.server.workflow.*'` 通过（27 个测试类 / 176 测试 / 0 失败 / 4 skipped）；`:core-ai-server:checkstyleTest :pmdTest :spotbugsTest --rerun-tasks` 通过 |
| 护栏 | `ai.core.workflow.engine.WorkflowEnginePurityTest`（2 个测试）；已用临时违规文件自证会红（`import java.io.File;` + `leaseUntil`），删除后复跑转绿 |
| 未验证 | `core-ai-cli`、前端、全仓 `build` 未跑（依据：全仓 `*.java` 已无旧包名引用，影响面仅 `core-ai` 与 `core-ai-server`） |
| 新增风险 | ① `com.chancetop:core-ai`（`1.4.0-SNAPSHOT`）公共 API 面新增 12 个 public 类，未加 `package-info`；② 护栏单测用相对模块路径 `src/main/java/...`，在 Gradle 默认 cwd 下成立，外部 IDE 以仓库根运行时按设计**断言失败而非跳过** |

### 10.5 v0.3 新增待拍板决策（D13–D17）

以下 5 条由 v0.3 机制级修订（R-13、R-15、R-16、R-17、R-18）衍生，供用户拍板确认；现有 D10 / D11 / D12（见 §10 / §10.3）仍待用户一并拍板：

| 编号 | 决策问题 | 候选选项 | 推荐 | 一句话理由 | 是否需用户拍板 |
|---|---|---|---|---|---|
| **D13** | **步骤授权边界（`StepAuthorizationScope`）P0 粒度（R-13）** | **A**：P0 收窄为 3 档 `permission_mode`（`READ_ONLY` / `WORKSPACE_WRITE` / `EXTERNAL_ACTION`）+ 5 项封闭 `forbidden_actions` + 可选工具白名单，由 `TeamStepToolFilter` + `TeamStepAuthorizationLifecycle` 双层强拦截；P1 补细粒度 `allowed_resource_prefixes`<br>**B**：P0 一步到位上路径/API 参数级细粒度 ACL 规则语言<br>**C**：仅写进 prompt，不做权限层拦截 | **推荐 A** | 彻底堵住 `ServerPermissionLifecycle:180` 放行子代理的安全漏洞，同时避免 P0 引入复杂策略语法拖垮模型生成合法 Plan 的成功率。 | **是** |
| **D14** | **replan 后已完成步骤 `STALE` 处置策略（R-15）** | **A**：发生 replan 时按依赖图自动标记受影响已完成步骤为 `STALE`；`version + 1` 须显式声明 `carried_over_steps` 与 `rerun_steps` 入 `plan_hash` 交用户审批（重跑已完成步须批准），汇总强制标 `STALE`<br>**B**：一旦发生 replan，一律作废全部已完成步骤从头重跑<br>**C**：不引入 `STALE` 状态，由 Commander 在汇报文本里自行提醒 | **推荐 A** | B 会触发外部写副作用重复执行并浪费预算，C 无法阻止模型把已推翻结论当有效成果交付；A 在安全性与成本间取得最优平衡。 | **是** |
| **D15** | **结果交付后验收阶段的分期形态（R-16）** | **A**：P0 落地非阻塞结构化「验收对照与未验证项清单」（`PlanAcceptanceBuilder` 确定性生成并随终态下发）；P1 尾 / P2 再上阻塞式交互验收状态机 `AWAITING_ACCEPTANCE` 与按步骤退回接口<br>**B**：P0 即上线阻塞式点击确认验收门禁<br>**C**：不做交付验收阶段，仅靠事前审批 | **推荐 A** | 避免首版对简单 2–3 步顺序任务叠加「事前审批 + 事后点击验收」两道阻塞摩擦，同时在 P0 即确保未验证项被强制暴露。 | **是** |
| **D16** | **P1 并发波次检测到同资源写冲突时的校验期处置（R-17）** | **A**：校验期检测到无偏序同资源写冲突时，自动插入隐式串行边并在审批卡片显式标注「已自动串行化」，执行期叠加 `StepResourceLockTable` 与未声明写步骤保守串行兜底<br>**B**：校验期直接拒绝提案，打回 Commander 重新拆解<br>**C**：仅在提示词提醒模型避免同文件并发写 | **推荐 A** | 既守住 E1「严禁并发写同一共享资源」底线，又避免模型因细微路径重叠反复被打回重画 DAG 导致延迟与成本飙升。 | **是** |
| **D17** | **周期性 / 跨天任务的归属与衔接方案（R-18）** | **A**：P0/P1 明确只做会话内一次性 Plan；P2 通过「将成熟 Plan 导出为静态 `Workflow` + 衔接服务端脱会话定时触发（`AgentScheduler` CAS `claim` / 独立每轮 `WorkflowRun` 记录，会话归档后继续）」承载周期任务<br>**B**：复用 `SessionScheduler` 按 cron 往原会话发 `SEND_MESSAGE`<br>**C**：为 Agent Team 独立新建定时调度器与周期任务表 | **推荐 A** | `SessionScheduler` 依赖原会话可重建，会话归档即失效；新建定时器则与既有调度器重复造轮子；P2 导出为静态 `Workflow` 边界最清晰。 | **是** |

---

## §11 待 Review 记录

> 供主 agent 与用户填写逐条技术评审意见，未获用户显式确认前本文档保持 `DRAFT` 状态。

**评审结论（2026-12-09，主 agent 全文逐条对源码，v0.1）：不通过，需修订后二次评审。**

- 事实核验：抽核约 20 条源码断言，19 条为真，1 条为伪（R-08 的 `@DBEnumValue`）；`SubAgentToolCall` 改写父 context、`PermissionGate` 强杀、`SseEventCodec` 静默丢弃未知事件、`PromptRenderer` appendix 不过 Mustache 等关键论据均成立。
- 调研完备性：原稿漏检本仓已有的 DeepSeek Super-agent 专项调研（R-12），已由评审补入 §1.1 S11 与 §1.5，并据其读数校准 R-10。**教训：设计稿的检索必须先从 `docs/cn` 既有 analysis/research 文档开始，再走外部检索。**
- 结构与论证：§2 第一性原理推导是全文最扎实部分（明确「去掉产品要求则不需要 Team 概念」），需求 R1–R9 覆盖完整，决策台账 D1–D8 边界清晰。
- 阻断项集中在**实现落点**而非思路：3 个 S1 都是「文档说要做，但没指名挂在哪」，属既往评审中已复现过的失败模式（把不存在/未核实的能力当可复用底座）。
- 下一步：用户先就 D1–D8 与 R-01 拍板 → 把本表 R 清单 + 拍板结论发回产出该稿的 agy 会话修订 → 主 agent 二次评审。

**二次评审结论（2026-12-09，主 agent 对 v0.2 逐条对源码抽核）：通过，可进入实现；待用户最终批准后转 `APPROVED`。**

- 12 条 R 全部可验证落地：逐条 `Test-Path` / `Select-String` 复核了 `BudgetLevel` 真实枚值 `NORMAL/CONSERVE/URGENT/FINAL/EXPIRED`、`TokenBudget.DEFAULT_MAX_RESERVE_TOKENS = 16_000`（`:15`）与 `CostBudget.DEFAULT_MAX_RESERVE_MICROS = 500_000`（`:14`）、`ToolCall` 中 `failFast` **确不存在**（确认属新增 API 而非既有能力）、`ToolRegistry.excludeTools`（`tool/registry/ToolRegistry.java:37`）、`InProcessAgentSession.finishTurn`（`:284-300`）与 `toolTypeResolver`（`:761-772`）、`CustomEventEmitter.CONTEXT_KEY` 与 `SessionCustomEventEmitter:22-23` 的 256KB/1MB 预算、`EventType.java` 全 45 行 18 个枚举值、Flyway 最新脚本仍为 `V72`。
- 新增核验（v0.1 未覆盖，直接决定落点是否成立）：① `toolType` 链路由 `InProcessAgentSession.toolTypeResolver()`（`:761-772`）经 `ToolCall.getSourceType()` 解析，再经 `ServerPermissionLifecycle:146,222` → `SseEventBridge:94,113` 原样透传，因此把 `ConsultSpecialistTool.sourceType` 设为 `team_consultation` 能真实到达 SSE（R-03 落点成立）；② `ChatMessagesPanel.tsx:310` 的 `agentMarkdownComponents` **在流式与非流式路径均生效**（仅 `rehypePlugins` 受 `isStreamingLast` 门控），P0「流式拼齐徽章」验收可达成；③ `chatSanitizeSchema`（`markdownSanitizeSchema.ts:33-41`）继承 `rehype-sanitize` 默认协议白名单，相对链接 `/team-member/<handle>` 无需改 schema（R-04 成立）。
- 笔迹处置闭环：§1.5 已由作者按 `analysis-deepseek-super-agent-vs-core-ai.md` 原文复核重写，4 组读数与实验边界声明一致，顶部标注已归回作者（R-12 闭环，符合用户决策 A）。
- 过程说明（不影响结论）：agy 修订任务的会话日志中出现过旧版前端路径笔误，但交付文档内全部 6 处前端引用均指向真实文件，说明日志叙述不能当验收依据、必须以 `Test-Path`/`Select-String` 逐条取证。
- 遗留非阻断项：§9.2 所列前置核查继续在实现前完成；其中「Plan 崩溃后未终结步骤语义」建议用户先确认采用 `INTERRUPTED` 且不自动重跑，再动 `TeamPlanExecutor`。AI 评审不构成用户批准。

| 编号 | 级别（S1/S2/S3） | 涉及章节 | 评审意见原文 | 源码/事实依据 | 处置方案与状态 | 确认人 |
|---|---|---|---|---|---|---|
| R-01 | ~~S1 阻断（产品范围）~~ **用户已拍板** | §2.5、§8.1、D6 | P0 明确不做「DAG Plan 提案与调度」，而 R5–R7（提案审批、按 Plan 顺序/并发/依赖执行）恰是用户需求的核心。当前 P0 上线只交付「团队配置 + 咨询 + 正文提及」，不等于需求交付；若用户按字面理解验收，会判为未完成。 | 用户需求 R5/R6/R7；本文档 §8.1 P0「明确不做」第 1–2 条 | **已修复（v0.2）**：严格落实用户 2026-12-09 拍板折中方案（§10.1 D6）——重写文档顶部立场、§2.5 第 3 条、§4.1–§4.4、§5.3–§5.4（明确 P0 单层顺序模式为同一 `TeamPlanExecutor` 的退化形式：`parallel_group` 单成员、`effectiveMaxParallel=1`，P1 解锁并发波次与 `depends_on`）、§6.1–§6.4、§7.1–§7.2（`V73`/`V74` 同属 P0）、§8.1 范围表，并在 §8.2 补齐 P0 端到端「提案 → 审批 → 顺序执行 → 汇总」验收。二次评审通过（2026-12-09，主 agent 对源码抽核） | 用户已拍板 / 作者 v0.2 已落笔 |
| R-02 | S1 阻断（实现落点） | §4.4 `team.mention` 字段表 | `team.mention.data` 声明了 `turn_id`，但事件链路上没有 turn id 来源：`onTextChunk` 的入参只有 sessionId + chunk，`ExecutionContext` 也无 turnId；只有 `TurnCompleteEvent` 携带 `turnId`（且有带/不带 turnId 两套工厂）。扫描器无法凭空标注本轮次。 | `core-ai-api/.../session/TextChunkEvent.java:10-24`（无 turnId）；`TurnCompleteEvent.java:10-54`（`turnId` 对旧/Web/CLI 端常为 null）；`ExecutionContext.java:74-75,307-329` 无 turnId | **已修复（v0.2）**：采纳方案 ①——复核源码后，在 §3.1、§4.4 `team.mention` 字段表、§5.2-2 与 §6.1 移除无来源的 `turn_id`，改用本轮已执行的 `consultation_ids` 列表关联真实咨询；明确 `TeamMentionScanner` 状态在 `InProcessAgentSession.finishTurn()`（`InProcessAgentSession.java:284-300`）统一重置，并同步写入 §8.2 P0 验收。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-03 | S1 阻断（实现落点） | §5.1-3、§4.4 | `ConsultSpecialistTool` 如何从 `core-ai`（零 server 依赖）把 `team.consultation` 发到 SSE，文档只写「必要时由运行时直接走 dispatcher」，未指名机制。`ExecutionContext` 本身没有 dispatch 方法，含糊表述会导致实现时另造一套旁路。 | `SendCustomEventTool.java:39-43` 与 `CustomEventEmitter.java:7-18`：经 `context.getCustomVariables().get(CustomEventEmitter.CONTEXT_KEY)` 取 emitter；`SessionCustomEventEmitter.java:22-23`（256KB/事件、1MB/轮）；`ExecutionContext.java` 无 dispatch 成员 | **已修复（v0.2）**：在 §3.1、§4.4 对比表、§5.1-3、§6.1 与 §8.2 删除「必要时由运行时直接走 dispatcher」的含糊表述，明确 `ConsultSpecialistTool` / `ProposeTeamPlanTool` / `TeamPlanExecutor` 统一复用 `CustomEventEmitter`（`CustomEventEmitter.CONTEXT_KEY`，与 `send_custom_event` 同源），并规定所有预览摘要硬截断 ≤ 1KB 以满足 256KB/事件、1MB/轮配额上限。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-04 | S2 重大（一致性） | §5.2-1 与 §5.2-2 | `@mention` 存在两套判定源：服务端 `TeamMentionScanner` 产出 `team.mention`，前端又用「白名单行内渲染器」自行高亮。Java 与 TS 各写一套边界规则不可能真正「共享同一套规则」，一旦漂移就会出现「UI 有徽章但服务端无记录」或反之。 | §5.2-1 表格原称「前端共享同一套边界规则」；§5.2-2 原称前端自行白名单渲染 | **已修复（v0.2）**：采纳方案 ② 并写死单一渲染口径——在 §4.4、§5.2-1、§5.2-2、§6.4、§7.2 与 §8.2 删除「两端共享同一套规则」，明确**前端本地白名单预处理渲染是 UI 唯一显示源**，服务端 `TeamMentionScanner` 与 `team.mention` 降级为**纯观测与反自问自答审计指标**（不驱动前端渲染，允许极端边角差异）。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-05 | S2 重大（前置不确定） | §3.2-2、§7.2 | 前端 Markdown 行内节点扩展点文档自认未核实，但 P0 验收项依赖它（「Web 白名单 @handle 高亮」）。若现有渲染器不支持自定义行内 AST 节点，该验收项会落空。 | 本轮已直接核实源码：`ChatMessagesPanel.tsx:307-314,523-549`、`knowledgeCitations.ts:118-151`、`markdownSanitizeSchema.ts:33-41` | **已修复（v0.2）**：采纳方案 ①——已亲自读取 `core-ai-frontend` 源码核实成熟扩展机制（`linkifyKnowledgeCitations` Markdown 预处理转相对链接 + `agentMarkdownComponents.a` 拦截渲染内联徽章，且无需修改 `chatSanitizeSchema`），在 §3.1 补录事实、从 §3.2 未核实清单移除、在 §5.2-2 / §6.4 / §7.2 / §8.2 落地为 `linkifyTeamMentions` + `/team-member/<handle>` 拦截渲染。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-06 | S2 重大（归因不准） | §5.5-2 | 「Commander 预留 15% 靠 `subagentView` 实现」的归因不准。reserve 是 `TokenBudget` 的**构造参数**，不设置就等于没有；`subagentView` 只决定 specialist 读 `softRemainingTokens()`（= remaining − reserve）。照文档实现会得到「0% 预留」。 | `TokenBudget.java:14-39,52-59,101-118`（含 `DEFAULT_MAX_RESERVE_TOKENS = 16_000` 截顶及真实 `BudgetLevel` 枚举）；`CostBudget.java:12-44,66-78`；`RunBudget.java:171,245` | **已修复（v0.2）**：复核 `TokenBudget`/`CostBudget` 后，在 §3.1 与 §5.5-2 修正归因——明确建 Team Run 预算时须**显式传入 15% `reserveTokens` 与 `reserveMicros`**，Specialist 再通过 `subagentView=true` 读 `softRemainingTokens()` 才生效；顺带修正 §5.5-2 降级策略中不存在的 `WARNING`/`CRITICAL` 为真实枚举 `CONSERVE`/`URGENT`/`FINAL`/`EXPIRED`，并在 §8.2 P0 验收补入预算预留金专项单测。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-07 | S2 重大（实现落点） | §6.1 `ToolOrchestration` 行、RK-4 | 「支持组级 failFast 开关」没有指定机制落点。现状：`errored` 是 `runBatchConcurrently` 的局部 `AtomicBoolean`，`getGroupIndexFromMap` 只映射「工具名 → 组名」，没有任何按组存策略的结构。 | `ToolCall.java:319-355`；`ToolOrchestration.java:38-60,137-189`（`groupIndex` 仅存组名，局部 `errored` 全批共享） | **已修复（v0.2）**：在 §5.1-5、§6.1 与 §9.1 RK-4 明确最小改动落点——`ToolCall` 新增 `private Boolean failFast = Boolean.TRUE`、`isFailFast()` 与 `Builder.failFast(Boolean)`，`ConsultSpecialistTool` 设为 `false`，`ToolOrchestration.runBatchConcurrently` 按批内工具 `allMatch(ToolCall::isFailFast)` 决定是否启用 `errored` 短路。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-08 | S3 建议（事实错误） | §6 前言 | 「数据库实体枚举必须标注 `@DBEnumValue(...)`」—— 本仓不存在该注解，PG 领域枚举是**无注解裸枚举**（按 name 序列化）。照此写会引入不存在的 API。 | `core-ai-server/src/main/java/ai/core/server/domain/AgentStatus.java:6-9` 为裸枚举 `DRAFT, PUBLISHED`；全仓无 `DBEnumValue` | **已修复（v0.2）**：在 §3.1、§6 前言与 §6.3 删除不存在的 `@DBEnumValue` 约束，改为「PG 领域枚举保持无注解裸枚举，WebService 视图枚举仍须 `@Property(name = ...)`，两者分离」。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-09 | S3 建议（既有缺陷，顺手修） | §3.1 事件行 | 核实到一个文档已提及的既有缺口：`EventType` 有 18 个值，但 `SseEventHelper.EVENT_CLASSES` 只有 17 项，`AGENT_WAIT` 未映射 → 多 Pod 转发时被 `SseEventCodec.fromJson` 静默丢弃。该缺陷不属本特性，但会被 team 事件的排障掩盖。 | `EventType.java:8-45`（18 值）；`SseEventHelper.java:54-72`（`EVENT_CLASSES` 17 项，缺 `AGENT_WAIT`）；`:32-49`（`TYPE_MAP` 16 项因 `REASONING_CHUNK`/`REASONING_COMPLETE` 共用同 DTO 属正常）；`SseEventCodec.java:29-31` | **已修复（v0.2）**：在 §3.1 事件行写准 18 / 17 / 16 精确口径（不把 `TYPE_MAP` 16 项误写为漏映射），并在 §9.2 第 4 条单列为「既有独立缺陷，不属本特性，单列排期修复且不阻塞 Agent Team」。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-10 | S3 建议（验收门槛） | §5.5-4 | P1 验收要求「成功率 +10pp 或墙钟 −25%」才证明有价值，门槛偏严：多 Agent 系统的公开实测普遍是成本上升、增益仅在特定任务类型成立，按此门槛 P1 很可能被判失败。<br>**（2026-12-09 补充，据 S11 校准）** 两臂的证据强度不对称：墙钟 −25% 有先例（S11 实测 p50 从 20.4→12.4 min，计 −39%），但该增益来自「任务不再被新消息打断」的隔离效应，而非推理质量提升；**成功率 +10pp 一臂在公开文献中找不到任何等预算先例**。把无先例的一臂写成硬门槛，等于用未经验证的假设否决不达标的结果。 | A1/A2 结论本身；§1.5 S11 实测读数；§5.5-4 验收判据 | **已修复（v0.2）**：在 §5.5-4 与 §8.2 P1 验收中拆分两臂——墙钟臂（P50 −25%）保留并显式绑定「单 Agent 且允许并发新消息/任务打断」的现状基线；成功率臂降为纯观察指标；硬准入收敛为三条（反例集劣化 ≤ 3%、未咨询自问自答率 < 1%、Token 成本倍率 ≤ 4×，由 S11 3.8× 校准）。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-11 | S3 建议（实现细节） | §5.1-4 | `maxDepth=1` 依赖「Specialist 的 `inheritedToolRegistry` 剔除 `consult_specialist`」。注意 `TaskTool.inheritedToolRegistry` 是「先继承 parent 全部 provider，再用 excludeTools 过滤」，若 Specialist 由其自身 `AgentDefinition` 装配（不经 TaskTool 继承），`excludeTools` 不起作用；应保证 consult 工具根本不出现在 specialist 的工具装配列表里。 | `TaskTool.java:74-85`（继承 + `excludeTools` 过滤）；`ToolRegistry.java:37-44`；`SubAgentAssembler.java:131-145`（按自身 `AgentDefinition` 装配） | **已修复（v0.2）**：在 §5.1-4、§6.3 `ServerTeamSpecialistRunner` 行与 §8.2 明确由 `TeamSessionAssembler` / `ServerTeamSpecialistRunner` 装配 Specialist 时**根本不注入 `ConsultSpecialistTool` 与 `ProposeTeamPlanTool`**（仅 CLI 继承路径以 `excludeTools` 作二次防线）。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |
| R-12 | S2 重大（漏检内部调研） | §1、附录 B | §1 声称完成外部调研（原 17 项），但**漏掉了本仓 2026-11-02 已完成的专项对照调研** `analysis-deepseek-super-agent-vs-core-ai.md`（610 行，含 DeepSeek Super-agent 的等负载实测读数）。漏检后果不是形式问题：S11 的「中性提示下 5 次运行一次都没委派」是本设计「咨询必须做成专用工具（D2）」最强的一条实证依据，原稿却只用了定性论述（S2、S3、S10）支撑同一结论。**已由评审直接补入**：§1.1 新增 S11 行、新增 §1.5 实测读数单列、附录 B 增补、来源计数改为 18+1，并据 S11 校准 R-10。 | `analysis-deepseek-super-agent-vs-core-ai.md`（§1.1 边界、§2.4 实验读数表）；原稿 §1 漏检 | **已修复（v0.2）**：已亲自通读 `analysis-deepseek-super-agent-vs-core-ai.md` 原文并核实全部 4 组数字与实验边界，用作者自己的措辞重写 §1.5（保留全部数据与边界声明），将顶部笔迹标注更新为「本节已由作者在 v0.2 对照 `analysis-deepseek-super-agent-vs-core-ai.md` 原文复核并重写」，并同步修正附录 B 首行来源计数为 18 项外部来源 + 1 项内部对照调研基线。二次评审通过（2026-12-09，主 agent 对源码抽核） | 主 agent 复核通过（2026-12-09） |

### 11.1 三次评审意见（2026-12-10，主 agent，v0.2 → v0.3）

> 性质：**AI 评审意见，不构成用户批准**；本文档保持 `DRAFT`。意见来源：① 外部实践文章（知乎《DeepSeek的Super-agent 设计，和我们的工程实践》，2026-12-10 读；作者用 LobeHub 搭「1 主管 + 6 执行 Agent」的实际协作记录，含两处真实翻车）；② 对本文档 v0.2 的自查（与 §10.2 / §10.3 已拍板项的一致性）。
>
> **不作为依据的部分**：该文章前半段是对 DeepSeek Harness《Super-agent 设计探索》的二手转述，精度低于本仓已有的一手材料（`reference/deepseek-super-agent.md`、`docs/cn/analysis-deepseek-super-agent-vs-core-ai.md`），**不据此更新任何结论**；仅后半段的工程实践记录作为 R-13–R-18 的来源。
>
> **本轮要求（给作者）**：v0.3 逐条处置——先重读源码与本文档再动手；采纳的写进正文并给 `file:line` 落点；认为不成立的须给反驳证据，不许静默忽略；需要用户拍板的进 §10 决策台账（新增 D 编号）。§10.2 / §10.3 已列的 v0.3 必改项（D3 改、D10、D11、D12、replan、§9.2 `INTERRUPTED`、事件穷举单测）本轮必须一并落地。

| 编号 | 级别（S1/S2/S3） | 涉及章节 | 评审意见原文 | 源码/事实依据 | 处置方案与状态 | 确认人 |
|---|---|---|---|---|---|---|
| R-13 | S2 重大（授权边界） | §5.3-1、§5.3-3、§5.4-2、§6.1、§6.3 | Plan 审批批准的是「步骤集合」，没有批准「每一步允许做到哪一步」。`TeamPlanStep` 字段清单里没有任何授权上限字段；§5.3-3 只写「Specialist 内部触发平台高危工具仍服从自身权限策略」，即执行边界完全由 Specialist 自身 `AgentDefinition` 决定，与用户批准的那份提案无关。结果是用户批准「做什么」，执行方能做的远超批准范围（写文件、提交 PR、发布），且无法审计「这次授权到哪为止」。 | 文档 §5.3-1 字段清单（`:489`，无 scope/授权字段）、§5.3-3（`:519`）。外部实践：LobeHub 委派卡片显式写明目标仓库、基线 commit、涉及文件、问题证据、官方资料链接，以及「可以提交 PR，但不合并、不发布」的范围；DeepSeek Super-agent 域模型的 `Mandate`（source / scope / strength，不可变凭证，仅人或策略复核可撤销，本仓 `reference/deepseek-super-agent.md` 已收录）。文章另强调「规则要执行者遵守，实际访问限制仍由本地环境与服务端权限控制」——与本设计 D2「委派必须写进系统而非提示词」同源。 | **已采纳并修复（v0.3）**：新增 §5.3-4 机制级设计（同步更新 §4.3、§5.3-1、§5.3-3、§6.1–§6.3、§8.1–§8.2 与新增决策 D13）。实读核实 `ServerPermissionLifecycle.java:179-180` 对 `autoApproveAll` 与 `isSubagent()` 均无条件放行，故设计独立双层权限拦截：`TeamStepToolFilter`（装配期按 `permission_mode`/`allowed_tool_names`/`forbidden_actions` 剔除工具）+ `TeamStepAuthorizationLifecycle`（执行期 `beforeTool` 强拦截并抛专用 `StepScopeViolationException`，不借 `ToolCallDeniedException` 误杀 `InProcessAgentSession.java:236-241`）；全量纳入 `plan_hash` 冻结，改范围须 `version+1` 重审；P0 收缩为 3 档 `permission_mode` + 5 项封闭 `forbidden_actions` + 工具白名单，细粒度路径前缀移入 P1。 | — |
| R-14 | S2 重大（交接可验证性） | §5.4-1、§5.4-2、§5.5-1 | Step Artifact 交接只规定「写入 + 摘要留引用」，没有规定**接收方必须实际读到**。下游步骤启动时注入的是直接上游摘要与 `artifactRefs`；若引用不可达（会话产物被清理、跨 Pod / 跨 sandbox 取不到、权限不足），当前设计会静默退化为「只用摘要」，而摘要按 §5.4-2 只保留前 3,500 字符——等于把「可能不完整」当成「完整」交给下游，且失败不可见。 | 文档 §5.4-1（`:548`，只注入直接上游摘要与 Artifact 引用）、§5.4-2（`:556`，超长正文外置 `artifact_ref` + 摘要前 3,500 字符）。外部实践两处真实翻车：内容主编打不开预期的巡检父文档（工具返回 `Document not found` / `Parent not found`），只能暂存自己的 Agent Documents 并把阻塞原因写回任务评论；Lobe 助手写入独立 Verify 配置后回读显示 `not configured`，遂改配任务 Review。文章结论：「文件存好了、链接传过去了、接手的人能读到，是三个需要分别确认的环节」。 | **已采纳并修复（v0.3）**：重写 §5.4-2（同步更新 §4.3、§5.4-1、§5.5-1、§6.1、§6.3、§8.1–§8.2）。实读核实 `ToolResultFileSaver.java:54-66` 写失败静默降级内联且写本地相对路径，故设计独立 `StepArtifactStore` SPI + `ArtifactHandoffVerifier`（`core-ai`）：CLI 落确定工作区路径，Server 复用既有 `ArtifactRef`（`ArtifactRef.java:15-55`）+ `ArtifactStaging`（`ArtifactStaging.java:27-154`）+ `StagedFile`（`StagedFile.java:4`）经 `StoreAgentRunGateway.java:102` 物化到 `/tmp/inputs/<stepId>/<fileName>`；下游启动前强制 `verifyReadable()`，不可达直接阻断返 `ARTIFACT_UNREADABLE`（**严禁静默降级为 3,500 字摘要**）；摘要必带 `[TRUNCATED...]` 标记；增 `verify_after_write` 写后回读校验（失败返 `WRITE_VERIFICATION_FAILED`）；短文本（≤4KB 且无文件产物）收缩为完整内联零额外 IO。 | — |
| R-15 | S2 重大（状态语义缺口） | §10.3、§5.3-1、§5.4-1、§5.5-1 | §10.3 规定 replan 后「从未完成步骤继续（不回滚已完成步骤）」，但没有定义「已完成步骤在前提变化后是否仍然成立」。前提失效（预算不足、账号无权限、事实与假设相反）通常同时推翻已完成步骤的结论，而当前状态机只有 `COMPLETED` 终态，修订版 Plan 无法表达「s1 的结论已不可信」，Commander 汇总时会把失效结论当有效成果交付。 | 文档 §10.3 状态机（`:904`）、§5.3-1 `status` 枚值（`:489`，`PENDING / RUNNING / COMPLETED / FAILED / SKIPPED / CANCELLED`，无失效态）。外部实践：协作公约约定「上游结论变化时，重新检查受影响的下游工作」。 | **已采纳并修复（v0.3）**：新增 §5.4-4 并更新 §4.3、§5.3-1、§5.4-1、§5.5-1、§6.1、§8.1–§8.2 及新增决策 D14。在 Plan 层（不入 `NodeFactStatus`，遵守 `WorkflowEnginePurityTest.java:29-42`）增 `STALE` 状态与 `StalePropagationCalculator`；发生 replan 时按依赖图自动标记受影响已完成步骤为 `STALE`；修订版 `version+1` 强制在 `plan_spec` 声明互斥的 `carried_over_steps` 与 `rerun_steps` 入 `plan_hash` 交用户审批（重跑已完成步须经用户批准，禁止未处置 `STALE` 混入 `carried_over_steps`）；汇总阶段强制独立警示 `STALE` 步骤，绝不当作有效已完成成果。 | — |
| R-16 | S2 重大（缺交付验收阶段） | §5.3-1、§5.5-1、§8.1、§8.2 | 设计有事前审批（批准提案）与步骤级 `acceptance_criteria`，但**没有结果交付后的验收阶段**：谁把 `acceptance_criteria` 逐项对照证据、用户如何逐项接受或退回。§5.5-1 的防编造三机制只保证「如实报告失败」，不等于验收；§8.2 全部是工程验收项。批准计划 ≠ 验收结果，这是产品层面的真实缺口。 | 文档 §5.3-1（`:489`）、§5.5-1（`:577-581`）、§8.2（`:769-786`）。外部实践：LobeHub 把需求拆成检查项，附实际产品的截图、录屏和日志汇总成报告，由人逐项接受或提出修改意见（开源 `lobehub/acceptance`）。 | **已采纳并修复（v0.3）**：新增 §5.3-5 并更新 §4.3、§5.5-1、§6.1–§6.2、§8.1–§8.2 及新增决策 D15。定义 `PlanAcceptancePackage` 与确定性 `PlanAcceptanceBuilder`（无证据支撑的 `acceptance_criteria` 强制标 `UNVERIFIED`）；明确分期理由：P0 交付非阻塞强制结构化「验收对照与未验证项清单」（避免简单顺序任务叠加双重阻塞摩擦），P1 尾 / P2 启用 `AWAITING_ACCEPTANCE → ACCEPTED / RETURNED_FOR_REVISION`（复用 V74 `status VARCHAR(32)` 零改表）与 owner-only `POST /acceptance` 接口，退回指定步骤复用 replan 状态机。 | — |
| R-17 | S2 重大（并发写冲突无约束） | §5.4-1、§2.1、§1.3 E1、§8.2 | 文档自己在 §2.1 判定「并行只对互不依赖、只读或写隔离的子任务成立」，§1.3 E1 引 Cognition 的「并行写入必然产生隐式假设冲突」，但 §5.4-1 的 P1 并发派发只写了 `Semaphore(effectiveMaxParallel)` 与「无 fail-fast 误杀」，**没有任何机制阻止两个同波次步骤写同一资源**。执行器会把 §2.1 的结论当口号，模型生成的 Plan 也不会自动满足写隔离。 | 文档 §2.1 第 3 条（`:127`）、§1.3 E1（`:77`）、§5.4-1 并发波次行（`:546`）。外部实践：协作规则要求「多人同时写代码时用独立 worktree 隔离，无法隔离就先串行」。 | **已采纳并修复（v0.3）**：新增 §5.4-5 并更新 §5.3-1、§5.4-1、§6.1、§8.1–§8.2 及新增决策 D16。在 `TeamPlanStep` 增受控 `resource_claims`（`READ|WRITE` + 命名空间前缀 `resourceKey`）；P1 开放并发波次时激活双道防线：① `TeamPlanValidator` 校验无偏序同资源写冲突（推荐 D16-A 自动插入隐式串行边并在审批卡片显式标注，亦支持 D16-B 拒绝提案）；② `TeamPlanExecutor` 内建 `StepResourceLockTable` 读写锁兜底 + 未声明 `resource_claims` 的写步骤保守视为全局写锁自动串行化 + 动态碰撞显式拦截 `RESOURCE_WRITE_CONFLICT`。 | — |
| R-18 | S3 建议（判据缺失） | §2.5、§4.1、§8.1 P2 | 全文没有「一次性 Plan」与「需要反复执行、跨天保留进度的工作」之间的判据（P2 只列「成功 Plan 沉淀为静态 Workflow 模板」）。用户实际用 Team 时必然会遇到「每日巡检」这类需求，届时只能反复手动发消息，或误用一次性 Plan 承载周期性工作。 | 文档全文「定时 / 巡检 / recurring」0 命中；§8.1 P2 第 3 条（`:767`）。外部实践判据：「当前群聊里已经明确的工作 → 委派卡片；需要反复执行、跨天保留检查进度的 → 独立 Task，每轮执行有自己的记录，话题归档后仍按计划继续」。本仓 server workflow 已有 schedule 触发（见 `project/module-index.md`）。 | **已采纳并修复（v0.3）**：新增 §2.5 第 4 条、§4.1-6、更新 §8.1 P2 与新增决策 D17。明确划清「会话内一次性 Plan（P0/P1）」vs「周期性/跨天任务（P2）」判据；实读核实 `SessionScheduler.java:24-64` 仅往原会话发 `SEND_MESSAGE`（会话归档即失效），故明确不复用 `SessionScheduler` 也不另造定时器，P2 通过「成熟 Plan 导出为静态 `Workflow`」衔接脱会话定时触发（镜像 `AgentScheduler.java:64-95` CAS `claim` + `ConcurrencyPolicy.SKIP`，每轮独立 `WorkflowRun` 记录、会话归档后继续）。 | — |
| R-19 | S2 重大（已拍板决策未落地 + 文档漂移） | §4.4 整节、§5.1-3、§6.1、§6.4、§7.1、§7.2、§8.1、§8.2、§3.1、§4.1-5 | ① §10.2 已记录 **D3（改）= 新增一等公民 `EventType`**、不复用 `EventType.CUSTOM`，但 §4.4 整节仍以「复用 `EventType.CUSTOM`」为结论（含「用户已拍板 D3=A」字样），§8.1 P0「明确不做」仍列「不做新增一等公民 `EventType`」，§5.1-3 / §6.1 / §6.4 / §7.1 / §7.2 / §8.2 亦仍写「经 `CustomEventEmitter` 发 `team.*`」——实现方照 §4.4 会直接做错。② §3.1 与 §4.1-5 仍引用 `core-ai/src/main/java/ai/core/flow/Flow.java:26-160`，而 `ai.core.flow` 包已于 2026-12-10 删除，该行号证据已失效；§8.1 P2 的「沉淀为静态 Workflow/Flow 模板」同样指向已不存在的 `Flow`。 | 文档 §4.4（`:329-339`）与 §10.2 D3（改）（`:856`）直接矛盾；§8.1 P0（`:765`）「不做 新增一等公民 `EventType`」；§3.1（`:202`）、§4.1-5（`:256-261`）、§8.1 P2（`:767`）。仓库事实：`Test-Path core-ai/src/main/java/ai/core/flow` = `False`；`git log` `0a7284ab9 refactor(flow): remove the unused ai.core.flow orchestration package`。 | **已采纳并修复（v0.3）**：① 彻底落地 D3（改）覆盖顶部立场、§4.2、§4.4、§5.1-2/3、§5.2-1/2/4、§5.3-2/3、§6.1–§6.4、§7.2–§7.3、§8.1–§8.2：定义一等公民 `EventType.TEAM_CONSULTATION` 与 `TEAM_PLAN`，移除所有 `EventType.CUSTOM` / `CustomEventEmitter` / `team.mention` SSE 表述，登记完整 10 处触点（含复读源码新发现的 `TeamEventListener`、`SessionEventDispatcher:30-53`、`TranscriptRecorder:228-317`、`EventBridge:36-158`、`ChatMessage`/`SessionHistoryHelper`）、补穷举单测 `EventType.values() ⊆ EVENT_CLASSES.keySet()` 与 `team.enabled` 全量 rollout 发布纪律；② 删除 §3.1、§4.1-5、§8.1 P2 中全部失效 `ai.core.flow.Flow` 引用，在 §4.1-5 注明已于 `0a7284ab9` 退役并改与服务端真实 `Workflow` 对比。 | — |

---

## 附录 A：用户需求原文

> 为core-ai增加agent team特性，用户可以组织agent team，但是每个team有一个commander/route agent，其它的agent我们称之为specialist agent，route agent在consult一个specialist agent的时候系统要能监测到，sse事件要能发出来，在正文提到specialist agent的时候也要能检测到，然后显示@specialist agent（这个可能通过提示词做），route agent会根据用户的query去咨询specialist agent，如果用户approved一个提案，route agent会按plan去交给specialist agent去做，route agent出的plan如果用户同意，则按顺序或者并发或者依赖关系执行。

---

## 附录 B：检索来源清单

共 18 项外部独立来源 + 1 项本仓内部对照调研基线（含 11 项产品与框架实践、5 项学术论文与经典理论、2 项工程事故/反方复盘；所有 arXiv ID 与官方域名均经本次调研检索核实，无编造链接）：

| 编号 | 名称 | URL | 来源类型 |
|---|---|---|---|
| S1 | Anthropic Engineering: How we built our multi-agent research system | `https://www.anthropic.com/engineering` | 厂商博客 |
| S2 | Anthropic Research: Building effective agents | `https://www.anthropic.com/research/building-effective-agents` | 厂商博客 |
| S3 | OpenAI Agents SDK (Python / TypeScript) — Handoffs & Agents as Tools | `https://openai.github.io/openai-agents-python/` | 开源文档 |
| S4 | LangGraph Supervisor (`langchain-ai/langgraph-supervisor-py`) | `https://github.com/langchain-ai/langgraph-supervisor-py` | 开源文档 |
| S5 | CrewAI Documentation — Hierarchical Process | `https://docs.crewai.com` | 开源文档 |
| S6 | Fourney et al., Magentic-One: A Generalist Multi-Agent System & AutoGen Docs | `https://arxiv.org/abs/2411.04468` / `https://microsoft.github.io/autogen/` | 预印本 / 开源文档 |
| S7 | Microsoft Agent Framework Documentation | `https://learn.microsoft.com/` | 厂商文档 |
| S8 | Google Agent Development Kit (ADK) — Multi-Agent Systems | `https://google.github.io/adk-docs/` | 开源文档 |
| S9 | Amazon Bedrock Multi-Agent Collaboration Documentation | `https://docs.aws.amazon.com/` | 厂商文档 |
| S10 | Anthropic Claude Code — Subagents & Agent Teams Documentation | `https://docs.anthropic.com` | 厂商文档 |
| S11 | DeepSeek Harness 团队, Super-agent 设计探索：迈向更自主的 Agent 系统（2026-10-31）+ `dsh-superagent-prototype`；本仓专项调研：`analysis-deepseek-super-agent-vs-core-ai.md` | `https://blog.eimoon.com/p/deepseek-super-agent-design/` / `https://github.com/deepseek-ai/dsh-superagent-prototype` | 厂商架构文章 + 开源研究原型 |
| A1 | Cemri, Stoica et al., Why Do Multi-Agent LLM Systems Fail? (MAST, NeurIPS 2025) | `https://arxiv.org/abs/2503.13657` | 同行评审论文 |
| A2 | Kim, Liu et al., Towards a Science of Scaling Agent Systems (Google Research / DeepMind / MIT, Dec 2025) | `https://arxiv.org/abs/2512.08296` | 预印本（受控实证研究） |
| A3 | Wang et al., Mixture-of-Agents Enhances Large Language Model Capabilities (ICLR 2025) | `https://arxiv.org/abs/2406.04692` | 同行评审论文 |
| A4 | Ong et al., RouteLLM: Learning to Route LLMs with Preference Data (ICLR 2025) | `https://arxiv.org/abs/2406.18665` | 同行评审论文 |
| A5 | Smith (1980) Contract Net Protocol (`IEEE Trans. Computers`); Nii (1986) Blackboard Systems (`AI Magazine`); Kephart & Chess (2003) MAPE-K (`IEEE Computer`) | 经典期刊检索确认（IEEE / AAAI） | 同行评审论文 |
| E1 | Cognition AI (Walden Yan), Dont Build Multi-Agents & 后续澄清 | `https://www.cognition.ai/blog` | 工程博客（反方证据） |
| E2 | 生产级 4-Agent A2A 市场调研链路 4.7 万美元 264 小时死循环复盘（2025–2026 公开社区复盘，如 dev.to / GitHub postmortem） | 经网络检索多篇工程复盘交叉确认（无单一官方厂商报告 URL，标注为社区转述案例） | 工程博客（反方证据） |

---

## 修改记录

| 版本 | 日期 | 修改人 | 修改摘要 | 对应 R 编号 |
|---|---|---|---|---|
| v0.1 | 2026-12-09 | core-ai 架构师 | 初稿：完成外部调研、第一性原理分析、源码核实、总体设计、关键机制、变更清单与 D1–D8 决策台账 | — |
| v0.1（评审补录） | 2026-12-09 | 主 agent | 逐条对源码评审记录 R-01–R-12、补入 §1.1 S11 与 §1.5 DeepSeek Super-agent 实测读数、记录用户对 D1–D8 拍板（§10.1） | R-01–R-12 |
| v0.2 | 2026-12-09 | core-ai 架构师 | 按用户拍板 D6 与主 agent 评审逐条修订：① P0 纳入单层顺序 Plan 提案审批与 V73/V74 迁移，明确同一 `TeamPlanExecutor` 退化路径并补 P0 端到端验收；② `team.mention` 移除无来源 `turn_id` 改用 `consultation_ids`，明确在 `InProcessAgentSession.finishTurn` 重置；③ 明确团队工具复用 `CustomEventEmitter`（`CONTEXT_KEY`）及 256KB/1MB 预算约束；④ 统一 `@mention` 口径为「前端本地渲染唯一显示源 + 服务端纯观测指标」，并实读 `ChatMessagesPanel.tsx`/`knowledgeCitations.ts` 核实 Markdown 扩展点；⑤ 修正 `TokenBudget` 15% 预留金需显式构造（补真实 `BudgetLevel` 枚举与单测）；⑥ 明确 `ToolCall.failFast` + `ToolOrchestration` 最小改动落点；⑦ 删去不存在的 `@DBEnumValue` 约束；⑧ 写准 `EventType` 18 / `EVENT_CLASSES` 17 / `TYPE_MAP` 16 口径并单列 `AGENT_WAIT` 既有缺陷；⑨ 按 S11 校准 P1 离线评测双臂与三条硬准入；⑩ 明确 `maxDepth=1` 由 Specialist 装配时不注入团队工具保证；⑪ 复核原文重写 §1.5 并更新笔迹标注与附录 B 计数 | R-01, R-02, R-03, R-04, R-05, R-06, R-07, R-08, R-09, R-10, R-11, R-12 |
| v0.2（评审补录） | 2026-12-10 | 主 agent | 记录三次评审意见 R-13–R-19（§11.1）：步骤授权边界、Step Artifact 交接可验证性、replan 后已完成步骤的有效性语义、交付验收阶段、P1 并发写冲突约束、一次性 Plan 与周期性任务判据，以及 D3（改）未落地与 `ai.core.flow` 引用失效两处文档漂移 | R-13–R-19 |
| v0.3 | 2026-12-10 | core-ai 架构师 | 全面落实 §10.2/§10.3 必改项与三次评审意见 R-13–R-19：① 落地 D3（改）新增一等公民 `EventType.TEAM_CONSULTATION` 与 `TEAM_PLAN`、`TeamEventListener` 及完整 10 处触点、穷举单测与 `team.enabled` 全量 rollout 发布纪律，`team.mention` 彻底移除 SSE 改纯指标/审计；② 删除已退役 `ai.core.flow` 引用改与服务端 `Workflow` 对比；③ 落地 D10 咨询走 `SubagentThread`（并明示服务端 `PersistenceProviders.getDefaultPersistenceProvider()==null` 内存态边界）与 Plan 步骤走独立 child `AgentRun`；④ 落地 D11/D12 + §10.3 退回重规划（`ESCALATE_TO_REPLAN`、`NEEDS_REPLAN`、`escalate_for_replan` 仅执行步注入、`maxReplans=2`、绝不自动重派、D12-A 隔离续跑）与 §9.2 崩溃 `INTERRUPTED` 不自动重跑；⑤ 机制级补齐 R-13 步骤授权边界（`StepAuthorizationScope` + `TeamStepToolFilter` + `TeamStepAuthorizationLifecycle` 绕开 `ServerPermissionLifecycle:180` 放行）、R-14 Step Artifact 三段可读性校验与写后回读（Server 复用 `ArtifactStaging`）、R-15 `STALE` 依赖传播与 `carried_over_steps`/`rerun_steps`、R-16 交付验收对照包与分期、R-17 P1 并发写冲突校验与 `StepResourceLockTable`、R-18 一次性 Plan vs 周期任务判据；⑥ 新增 §9.3 登记复读源码新发现的 5 处既有缺口（G-1–G-5）及 §10.5 待拍板决策 D13–D17 | R-13, R-14, R-15, R-16, R-17, R-18, R-19 |

---

## 交付前自检清单

- [x] 每条「现有能力」断言都有 `file:line`，且均已亲自读取对应源码核实（v0.3 补核了 `SessionEventDispatcher`、`WaitEventListener`、`TranscriptRecorder`、`ToolResultFileSaver`、`SubagentThreadRegistry`、`AgentBootstrap`、`PersistenceProviders`、`GraphValidator`、`NodeFactStatus`、`WorkflowEnginePurityTest`、`ChatMessage`、`SessionHistoryHelper`、`ArtifactStaging`、`ArtifactRef`、`StagedFile`、`StoreAgentRunGateway`、`AgentRun`、`AgentScheduler`、`SessionScheduler` 与 `ToolOrchestration`/`ToolExecutor`）。
- [x] 没有任何编造的类名、方法名、配置项、论文或 URL（v0.3 已清理已退役 `ai.core.flow.Flow` 引用，并修正 `step_id` 正则对齐 `GraphValidator.java:19`）。
- [x] 检索来源 ≥ 10 条（实际 18 项外部来源 + 1 项内部对照调研基线），且包含专门的「反方证据」章节（§1.4）与实测读数单列（§1.5）。
- [x] 明确列出未能核实的事项（§3.2 共 4 项，并在 §9.2 登记前置核查）以及 v0.3 重读源码新发现的 5 处既有缺口（§9.3）。
- [x] 决策台账（§10 D1–D17）、用户拍板记录（§10.1–§10.4）与评审记录（§11 / §11.1）完整保留，状态保持 `DRAFT v0.3`，未将 AI 评审写成用户批准，§11.1「确认人」列留空待主 agent 复核。
- [x] P0 / P1 / P2 范围与可执行自动化验收清单（§8.1 / §8.2）均已同步 D3（改）、D9-B′、D10–D12、R-13–R-19 与 `INTERRUPTED`。
- [x] 全文没有一个直双引号字符（ASCII 双引号），统一用「」与单引号字面量。
