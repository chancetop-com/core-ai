# LLM Wiki Memory 指标体系与采集方案分析

- 日期：2026-12-04
- 范围：`core-ai-cli` / `core-ai-desktop` 的 `.core-ai/knowledge` wiki memory
- 对照：`core-ai-server` 的 `AgentMemory` 分层记忆（只作对照，不是本文主目标）
- 状态：只读分析 + 方案设计，未改代码
- 基线采样：`D:\core-ai` 工作区，2026-12-04，按 `MdMemoryProvider.compactIndex` / `loadRecentPages` 的规则做只读模拟

## 0. 结论（先看这六条）

1. **Wiki memory 的“表现”不是一个准确率数字，而是一条漏斗**：写入 → 索引可见 → 被读取 → 进入上下文 → 被使用 → 有帮助。任何一层断了，最终准确率都解释不了原因，也无法指导修复。
2. **当前最缺的不是更多 LLM judge，而是确定性事件**：extraction 的 token/cost/失败、injection 的字节/截断、memory read 的路径、maintenance 的耗时。先把这些 100% 采集，成本低且没有 judge 偏差。采集点不是文件系统监听——wiki 的读写都经过可枚举的工具调用（`AbstractLifecycle.beforeTool/afterTool`，`MemoryExtractionObserver` 已在用），加上文件清单对账兜住 shell/外部进程写入；读取主路径靠路径参数，shell 路径靠工具的结构化声明，再用抽样审计估计声明覆盖不到的缺口。
3. **Wiki 方案有四个特有指标**，不能直接套传统 recall@k：`direct_discoverability`（页面是否直接出现在 `<memories>`）、`index_read_rate`（压缩索引截断后是否去读完整 `MEMORY.md`）、`two_hop_success_rate`（二跳检索是否成功）、`row_budget_utilization`（单行是否挤占整段索引预算）。
4. **建议先做 8 组 P0 指标 + 一个 `/memory stats` + 一个 30–50 case 的离线套件**；LLM judge 只做 5–10% 采样，用于精度和归因，不放在主链路。
5. **本地优先、内容不出域**：事件只存路径/哈希/计数，不存记忆正文；服务端只收聚合计数，默认关闭，用户显式开启才上传。
6. **基线快照暴露了必须测二跳检索的理由**：2026-12-04 的工作区有 237 个页面 / 2.1MB，索引覆盖 100%，但按当前 4KB 索引预算，`<memories>` 直接可见的只有 27 页（11.4%）；Project 索引段 170 行只显示 2 行（top-10 recent 还会额外展示少量最新页面），因为第一行 592 字符就吃掉了 926 字符的段预算。这个数字本身不等于缺陷，但它说明：不测 `index_read_rate` 和 `two_hop_success_rate`，就无法判断剩下的 210 页到底“可达”还是“名义上存在”。

## 1. 范围与术语

### 1.1 目标系统

本文的 “LLM wiki memory” 指 CLI / Desktop 共用的 Markdown wiki：

- 页面：`.core-ai/knowledge/{project,user,feedback,reference}/*.md`
- 索引：`.core-ai/knowledge/MEMORY.md`
- 变更日志：`.core-ai/knowledge/log.md`
- 全局用户记忆：`~/.core-ai/MEMORY.md`
- 旧版遗留：`.core-ai/episodes/`、`.core-ai/daily-logs/`（direct 模式下不再作为主存储，但 `MdMemoryProvider` 仍会加载 2 个最新 episode）

服务端 `AgentMemory` 是另一套：`KNOWLEDGE / METHODS / TRAJECTORIES` 三层、`AgentMemoryExperimentRun`、注入策略和实验框架。它已有部分指标骨架，但缺少 read/use 归因；本文的指标分类可以复用，采集实现不混在一起。

### 1.2 关键术语

| 术语 | 含义 |
|---|---|
| page | 一个 Markdown 文件，例如 `project/desktop-direct-provider.md` |
| claim | 页面中的一条事实/偏好/规则，例如“UAT 发版挑午饭窗口” |
| injection | `MdMemoryProvider.load()` 拼出的 `<memories>` 段，进入 system prompt |
| direct visibility | 页面直接出现在注入内容里：索引行未被截断，或在 top-10 recent 列表，或是被完整加载的 user 页面 |
| two-hop retrieval | 压缩索引截断 → agent 主动 `read_file MEMORY.md` → 再 `read_file` 目标页面 |
| read | agent 对 memory 路径调用 `read_file`（或未来的 `search_memory`） |
| use | 最终回答/决策实际采用了页面内容，而不只是“读到了” |
| opportunity | 一个“本应使用 memory”的 turn/问题；在线很难自动判定，离线用标注 probe |

## 2. 现状链路与可观测性盘点

### 2.1 写入链路

触发点集中在 `MemoryTriggerService`：

- 每 5 个 turn：`EXTRACTION_TURN_TRIGGER=5`，`onTurnComplete` 调度（`MemoryTriggerService.java:250-260`）
- 空闲 180 秒：`EXTRACTION_IDLE_SECONDS=180`，且 turn 数 > 2（`MemoryTriggerService.java:364-377`）
- 显式“记住”：`runExplicitMemoryExtraction`（`MemoryTriggerService.java:212-223`）
- 压缩开始：`CompressionReport.Phase.STARTED`（`MemoryTriggerService.java:311-324`）
- headless prompt 结束：`runIncrementalExtractionAndWait`（`MemoryTriggerService.java:195-205`）

实际执行在 `runExtractionAgent`（`MemoryTriggerService.java:392-420`）：

1. 用 `AgentFork.fork` 复制主 agent 的完整展示历史，创建一个独立 extraction agent（max 20 turns，temperature 0.3）。
2. 挂 `MemoryExtractionObserver`，只观察写工具（`write_file` / `edit_file` / `hash_edit_file`）和 `add_knowledge_log`、`save_user_memory`、`advance_extraction_cursor`。
3. extraction agent 自己写 `.core-ai/knowledge/**`、`MEMORY.md`、`log.md` 或全局 `~/.core-ai/MEMORY.md`。
4. 完成后发布 `MemoryExtractionReport`：`runId, phase, trigger, durationMs, cursor, added[], updated[], note`（`MemoryExtractionReport.java:13-14`），由 `MemoryActivityJson` 转成桌面 `memory` 事件（`MemoryActivityJson.java:20-36`）。

`AgentFork.forkConfigOnly` 只复制 `SubAgentLogLifecycle` 和 plugin guards，不复制主 agent 的 trace / telemetry lifecycles（`AgentFork.java:25-40`）。因此 extraction agent 的 LLM token/cost 目前不会进入 CLI 的 trace 上传；这也是后文要在 extraction 上单独挂 metrics lifecycle 的原因。

### 2.2 索引与注入

- `MemoryIndexMaintainer.reconcile` 以文件系统为准重建 `MEMORY.md`，保留已有 description / when-to-use，删除不存在文件的行，返回 `added/removed/updated/total`（`MemoryIndexMaintainer.java:38-82`）。
- 注入由 `MdMemoryProvider.load()` 组装（`MdMemoryProvider.java:61-79`）：
  - 全局 `~/.core-ai/MEMORY.md`
  - `MEMORY.md` 索引，按 4KB 预算压缩
  - `user/` 页面，按 2KB 预算完整加载
  - 最近 10 个页面（所有类型，按 mtime 倒序，只放一行标题+description）
  - 最近 2 个 episode，按 4KB 预算
- 索引压缩 `compactIndex`（`MdMemoryProvider.java:275-326`）：按 section 平均分配 4KB 预算，每段从最新行开始放；放不下时只追加 `| ... N more rows — read MEMORY.md |`。**单行本身不截断**。
- 初始注入在 `CliAgent.constructPromptSection`（`CliAgent.java:423-425`）；extraction 完成、压缩完成、手动 compact 时通过 `MemorySectionManager.reloadAgentMemorySection` 重载（`MemorySectionManager.java:28-40`，`EngineSession.java:151-153`）。

### 2.3 读取与使用

- agent 没有专门的 `search_memory` 工具；它通过 `read_file` 直接读页面（路径由索引/最近列表给出，或用户直接给出）。
- `LocalMemory` 只服务桌面 Memory 面板：list / read / write / maintain（`LocalMemory.java:39-206`），不经过 agent。
- `/memory search` 是关键词搜索（`MdMemoryProvider.searchMemories`），不是 agent 的检索工具。
- 因此 wiki 的“检索”主要是 **push（索引/最近页） + pull（read_file）**，不是向量 top-k。

### 2.4 现有信号

| 位置 | 现有信号 | 可用性 |
|---|---|---|
| `MemoryExtractionReport` | runId, trigger, durationMs, cursor, added, updated, note | 有，但缺 token/cost/失败/字节数 |
| desktop `memory` 事件 | 同上，渲染成 per-message chip | 有，但只有过程展示，没有趋势 |
| `MemoryIndexMaintainer.Result` | added/removed/updated/total | 有，但没有索引大小、行数、截断 |
| `MemoryMaintenanceService` | 完成/失败日志、daily 去重 | 有，但没有持久化指标 |
| `LocalMemory.maintain` | added/removed/updated/total/running/completed | 有，但只给面板一次性响应 |
| server `AgentMemoryExperimentRun` | 注入 id、层分布、`promptTokens`（`length/4` 估算）、outcome、rating、attributions 字段 | 有骨架；`recordAttributions` 目前没有调用方，`promptTokens` 不是实际 usage |

注意：服务端 experiment 框架不能直接当成现成的 memory 质量评估用——`MemoryPolicy.DEFAULT_RANKING=SEMANTIC`，但除 `RANDOM` 外的排序当前都回退到 recency，向量检索没有实现。它可以复用“策略快照 + injected ids + layer breakdown”的字段设计，但指标口径仍要按本文重做。

### 2.5 缺口

1. **写入成本不可见**：extraction 用了多少 prompt/completion token、多少钱、几次 tool 失败、写了多少字节，都没有记录。
2. **注入大小不可见**：`<memories>` 有多少 token、各 section 占比、是否截断、索引显示了多少行，都没有记录。
3. **read 不可关联**：主 agent 的 `read_file` 在 trace 里可能是一个 TOOL span，但没有和“这是 memory 页面”关联；本地也没有事件。
4. **主 agent 直接写记忆不可见**：写入不只发生在 extraction fork。系统提示明确要求主 agent 发现页面过期时直接改（`MemorySystemPrompt.java:20-23`），并给了它 `get_memory_extraction_spec`、`write_file`/`edit_file`、`shell_command`。这类写入目前既不进 `MemoryExtractionObserver`，也不产生任何指标。
5. **use 没有归因**：读到页面 ≠ 用到页面；目前没有 per-page 的 used/helpful/harmful 记录。服务端虽然有 `AgentMemoryExperimentRun.attributions` 和 `recordAttributions`（`AgentMemoryExperimentService.java:330-336`），但没有任何调用方；`promptTokens` 也是 `length/4` 估算（`AgentMemoryExperimentService.java:280-285`），不是真实 usage。
6. **维护不可趋势化**：只有日志，无法回答“这周索引漂移了多少”“curator 是否真的在减少重复”。
7. **没有离线 ground truth**：无法回答“记忆开了到底有没有让任务更容易完成”。

### 2.6 基线快照（2026-12-04 只读实测）

在 `D:\core-ai` 工作区按当前代码规则模拟：

| 指标 | 值 | 说明 |
|---|---:|---|
| 页面总数 | 237 | project 170 / user 7 / feedback 21 / reference 39 |
| 总字节 | 2.1 MB | 最大页面 155KB（`project/core-ai-desktop.md`） |
| 索引文件 | 33.1 KB / 237 行 | `MEMORY.md` |
| 索引覆盖率 | 100% | 237 行对应 237 个文件，0 orphan，0 dead row |
| 直接可见（`<memories>`） | 27 / 237 = 11.4% | 索引压缩后保留的行 + top-10 recent，去重 |
| Project 索引段 | 170 行 → 显示 2 行 | 段预算 926 字符；第一行 592 字符，第二行 242 字符，合计 834；top-10 recent 另算 |
| 索引行长度 | p50 119 / max 592 | 单行不截断，长行会挤掉后面的行 |
| >20KB 页面 | 15 | `read_file` 可能被行数/大小限制截断 |
| >50KB 页面 | 2 | 阅读成本高，容易只读到前半段 |
| 90 天未更新 | 24 | 只是 stale 候选，不等于错误 |
| 180 天未更新 | 0 | — |
| 精确重复页面 | 0 组 | 近似重复未测 |

这个基线只说明“当前注入的直接可见面很窄”，不说明“记忆一定没效果”。因为 `compactIndex` 会明确提示 `read MEMORY.md`，agent 可以二跳拿到完整索引。**下一步必须测二跳**：截断发生时，agent 实际去读完整索引的比例，以及二跳后是否读到了正确页面。

## 3. 外部研究怎么测

### 3.1 代表工作

| 工作 | 核心测法 | 对 wiki 的启示 |
|---|---|---|
| LongMemEval (ICLR 2025) | 500 题，5 项能力：信息提取、多会话推理、时间推理、知识更新、弃权；把记忆拆成 indexing / retrieval / reading 三阶段 | 不要只测最终答案；分别测“写进去没有”“找得到没有”“读到没有” |
| LoCoMo | 10 段长对话，每段平均 300 turn / 9K token，最多 35 sessions；单跳/多跳/时间/开放域 | 多会话、长历史是主场景；单轮准确率没有意义 |
| Mem0 (2025) | LLM-as-judge + token 消耗 + 延迟；报告相对提升和 p95 延迟/ token 节省 | 准确率必须和 token、延迟一起报；否则“更准”可能只是“塞了更多上下文” |
| Zep (2025) | 先测 context completeness（COMPLETE/PARTIAL/INSUFFICIENT），再测 answer correctness；同时报 latency/token | 先判断“该有的记忆有没有进上下文”，再判断“模型有没有答对”；这两个失败模式要分开修 |
| MemoryAgentBench (2025) | 四项能力：准确检索、test-time learning、长程理解、选择性遗忘；多跳冲突是弱项 | 把“更新/冲突/遗忘”作为一等指标，不要只测召回 |
| MemBench (ACL 2025 Findings) | effectiveness / efficiency / capacity 三类；容量曲线 | 页面变多后准确率是否下降，是 wiki 的核心问题 |
| Zhang et al. survey (TOIS 2025) | 直接评估（memory 模块本身：correctness、reference accuracy、time/hardware）vs 间接评估（端到端任务） | 两套都要：离线模块指标 + 在线任务指标 |
| MemoryFlow (2026) | 事件级：churn、uptake、correction latency、VUF/PUF、staleness/risk/zombie/supersedence exposure | 直接把 memory 当生命周期系统测：写→读→用→纠正→删除 |
| DreamBench-SWE (2026) | 多会话软件任务，后续任务依赖早期非显然证据，用可执行 hidden oracle 评分 | 对 coding agent，最值钱的是 `feedback/` 里的踩坑记忆；用可执行任务做 ground truth |
| RAGAS | context precision/recall、faithfulness、noise sensitivity、answer relevancy | 可用于“上下文是否相关/是否被噪声干扰”，但不能替代多会话记忆基准 |

### 3.2 六条可复用原则

1. **分阶段，不合并**：写入、索引、检索、阅读、使用、结果分别有指标；否则一个“准确率下降”无法定位是 extraction 漏了、索引没显示、还是模型读到了没用。
2. **检索与生成分离**：先测 context completeness，再测 answer correctness。Wiki 里“上下文”= `<memories>` + 本次 read 的页面内容。
3. **准确率、token、延迟三件套一起报**：记忆系统的常见作弊是“多塞上下文变准”；没有 token/latency 的数字不可比较。
4. **覆盖多会话、时间、更新、弃权、遗忘**：单轮事实问答测不出 wiki 的主要失败模式。
5. **事件级生命周期**：page 有版本/内容哈希；记录 write → read → use → correct → delete；这样才能算 uptake、correction latency、zombie exposure。
6. **在线用轻量指标，离线用 ground truth**：在线不追求全量标注；用确定性事件 + 采样 judge 做预警，用离线套件做验收。

### 3.3 映射到 wiki

| 通用概念 | wiki 对应 |
|---|---|
| indexing | extraction 写页面 + `MemoryIndexMaintainer` 重建索引 |
| retrieval | 索引/top-10 直接可见 + `read_file MEMORY.md` 二跳 + `read_file` 页面 |
| reading | 页面内容进入本轮上下文（可能被压缩/截断） |
| context completeness | 回答所需 claim 是否在 `<memories>` 或本轮 read 结果中 |
| uptake | 读到的页面是否被最终回答采用 |
| correction latency | 用户纠正/新证据 → 页面更新耗时 |
| staleness exposure | 过期/被取代页面被注入或使用的量 |
| selective forgetting | 删除页面后是否还会被读到/用到 |
| capacity | 页面数增长时直接可见率、二跳成功率、准确率的变化 |

## 4. 指标体系

### 4.1 漏斗模型

```
写入 ──→ 索引可见 ──→ 被读取 ──→ 进入上下文 ──→ 被使用 ──→ 有帮助
 │         │           │            │             │           │
 │         │           │            │             │           └─ 用户反馈 / 任务成功
 │         │           │            │             └─ 回答引用 / judge / 反事实
 │         │           │            └─ <memories> + read 结果是否包含所需 claim
 │         │           └─ read_file memory 路径（含二跳读 MEMORY.md）
 │         └─ 索引行未被截断 / top-10 recent / user 页完整加载
 └─ extraction 成功、写了什么、写得对不对
```

这条漏斗的关键性质：

- **每一层的分母不同**。页面总数、被注入的页面数、被读取的页面数、被使用的页面数不能混用；否则“读取率”会被大量从未需要的旧页面稀释。
- **“进入上下文”不等于“被使用”**。页面可能被 read 了，但模型忽略；也可能没 read，但索引行本身就足够回答。
- **“有帮助”是唯一的结果层指标，但不能单独看**。它需要和 `memory_induced_error`（有害）配对。

### 4.2 指标目录

优先级：P0 = 第一批必做（确定性为主，1–2 周可落地）；P1 = 第二批（需要采样 judge 或离线套件）；P2 = 进阶（容量、冲突、遗忘、跨用户聚合）。

#### A. 写入（Write）

| ID | 指标 | 定义 / 公式 | 数据源 | 优先级 |
|---|---|---|---|---|
| W1 | extraction_success_rate | 无异常完成的 extraction run / 尝试的 run | extract.end `failed` | P0 |
| W2 | eligible_session_coverage | 至少 1 次 extraction 的 session / 满足条件的 session（≥5 个有效 user turn，或有显式 remember） | session + extract 事件 | P1 |
| W3 | explicit_remember_fulfillment | 显式 remember 请求中，对应 extraction run 结束后 2 分钟内出现包含该事实的页面 / 显式请求数；另报 fulfillment latency p50/p95 | extract trigger=EXPLICIT + 页面 diff + 归一化匹配 | P0 |
| W4 | write_yield | 每次 extraction 的 added+updated 页面数、写入字节数、按 type 分布；**必须按 writer 拆分** | `MemoryExtractionObserver` + 文件大小 | P0 |
| W5 | write_precision | 抽样 claim 中“持久 + 准确 + 有用 + 非重复”的比例；按 writer 分层抽样 | 每周抽样 20 条 claim，LLM judge + 人工复核 | P1 |
| W6 | duplicate_rate | 精确/近似重复页面或 claim / 页面或 claim 总数 | content hash + SimHash/embedding | P1 |
| W7 | scope_type_accuracy | 抽样页面中 type/scope 正确的比例（project vs global vs user） | 抽样 judge | P1 |
| W8 | provenance_coverage | 带来源（session id / trace id / 验证日期）的页面 / 页面总数 | 页面元数据 | P2 |
| W9 | extraction_tokens_cost | 每次 run 的 prompt/completion/cached token、USD；每页成本 | `afterModel` usage 累计 | P0 |
| W10 | extraction_latency | extraction run 的 p50/p95 duration；按 trigger 分 | `MemoryExtractionReport.durationMs` | P0 |
| W11 | writer_share | 各 writer 的写入次数/字节数 / 总写入 | `write` 事件 | P0 |
| W12 | direct_write_rate | 主 agent + 子 agent 直接写 knowledge 的次数 / 全部 knowledge 写入 | `write` writer=main_agent/subagent | P1 |
| W13 | cursor_drift | 自上次 extraction 以来，主 agent 直接写的页面数（这些内容可能被下次 extraction 再写一遍） | `write` + `extract.end.cursor` | P1 |
| W14 | write_race | 同一页面在 30 分钟内被 2 个以上 writer 写过的次数（last-writer-wins 可能丢内容） | `write` 按 page + 时间窗 | P1 |
| W15 | unattributed_write_rate | 对账发现变化、但没有匹配 `write` 事件的页面 / 变化页面总数 | `inventory.diff` | P0 |
| W16 | batch_attribution_rate | `attribution=batch/deferred` 的写入 / 全部写入；衡量“知道变了但说不清谁改的”的比例 | `write.attribution` | P1 |

补充：

- `write_yield` 是**过程量**，不是质量量。它必须和 `write_precision`、`duplicate_rate` 一起看；否则会奖励“什么都写”。
- **写入必须按 writer 拆**。主 agent 修页面是“用户当前任务的一部分”，extraction 写页面是“跨会话沉淀”，curator 写页面是“清理”；三者混在一个 `pages_per_run` 里，既不能比较也不能归因。
- `cursor_drift` 是 wiki 特有的风险：extraction 的 cursor 按消息索引推进，主 agent 直接写页面不会推 cursor。下次 extraction 仍会从旧 cursor 重读那段对话，理论上会先读页面再合并，但这是 LLM 非确定行为，可能重复写或覆盖。测它不是为了清零，而是为了知道“直接写之后重复率有没有上升”。
- `explicit_remember_fulfillment` 是最干净的在线写入指标：用户明确说“记住”，事实明确，分母可靠。它比“用户没纠正”强得多。
- 如果要做 claim 级指标，建议给每条 claim 一个稳定 id（页面路径 + 内容 hash 前 8 位），不要只按页面算。

#### B. 索引与可发现性（Index / Discoverability）

| ID | 指标 | 定义 / 公式 | 数据源 | 优先级 |
|---|---|---|---|---|
| I1 | index_coverage | 有索引行的页面 / 磁盘页面 | `MEMORY.md` 解析 + 文件系统 | P0 |
| I2 | orphan_pages / dead_rows | 有文件无行 / 有行无文件 的数量 | 同上 | P0 |
| I3 | direct_discoverability | 直接出现在 `<memories>` 的页面 / 页面总数。直接出现 = 索引行未被 `compactIndex` 截断，或在 top-10 recent，或是 user 页完整加载 | 模拟 `compactIndex` + `loadRecentPages` + `loadTypeDir` | P0 |
| I4 | index_read_rate | 索引发生截断的 session 中，agent 主动 `read_file MEMORY.md` 的 session / 截断 session | inject 事件 + read 事件 | P0 |
| I5 | two_hop_success_rate | 需要二跳的 probe 中，最终读到 gold page 的 probe / 需要二跳的 probe | 离线 read suite | P1 |
| I6 | row_budget_utilization | 每个 section 的已用字符 / 分配预算；单行最大占比；被挤掉的行数 | `compactIndex` 模拟 | P0 |
| I7 | description_quality | 抽样索引行中“描述 + When to Use 足以让 agent 判断是否要读”的比例 | 抽样 judge | P2 |
| I8 | capacity_curve | 页面数 100/500/1000/5000 时的 direct_discoverability、two_hop_success、accuracy | 离线容量实验 | P2 |

补充：

- `direct_discoverability` 低不一定是缺陷；wiki 的设计允许二跳。但它必须和 `index_read_rate`、`two_hop_success_rate` 一起看。**低直接可见 + 低二跳 = 真正的记忆黑洞**。
- `row_budget_utilization` 是当前代码最值得先测的指标：`compactIndex` 不截断单行，一行 592 字符就能挤掉同段后面所有行。它能把“索引很大但只显示两行”这种问题直接量化。
- 建议同时记录 `index_rows_total`、`index_rows_shown`、`index_chars`、`truncated`（bool），这四个字段足够做趋势。

#### C. 检索与上下文（Retrieval / Context）

| ID | 指标 | 定义 / 公式 | 数据源 | 优先级 |
|---|---|---|---|---|
| R1 | read_rate_when_needed | 有 gold page 的 probe 中，agent 读了 gold page（或同主题页面）的 probe / 有 gold page 的 probe 总数 | 离线 read suite | P1 |
| R2 | reads_per_session | 每 session 的 memory read 次数、唯一页面数、按 type 分布 | read 事件 | P0 |
| R3 | retrieval_precision_recall | probe 中读到的页面集合 vs gold page 集合的 precision/recall/F1 | 离线 read suite | P2 |
| R4 | zero_read_session_rate | 有记忆需求但 0 次 memory read 的 session / 有记忆需求的 session | 在线需要 judge 判定“有需求”；离线用 probe | P1 |
| R5 | read_failure_rate | 失败的 memory read / memory read 总数 | read 事件 success | P0 |
| R6 | declaration_gap | 指纹命中但没有对应声明/结构化事件的页面 / 指纹命中的页面总数；数值越高，声明统计的覆盖率越低 | 抽样审计 + read 事件 | P1 |
| R7 | declared_read_accuracy | 声明 `memory_paths` 中实际被读取的路径 / 声明总路径；衡量声明是否真实（防止多报） | 声明 + 抽样审计 | P1 |
| R8 | read_intent_distribution | `intent` 取值的分布，以及每次检索的动机分类 | `read.intent` | P2 |
| C1 | injection_tokens | `<memories>` 的 tokenizer 计数；p50/p95；按 global/index/user/recent/episodes 分 | `load()` + `Tokenizer.tokenCount` | P0 |
| C2 | memory_context_share | injection_tokens / 本轮总 prompt tokens | injection + LLM usage | P1 |
| C3 | context_completeness | probe 中回答所需 claim 全部/部分/完全不在上下文的占比（COMPLETE/PARTIAL/INSUFFICIENT） | 离线；在线可采样 | P1 |
| C4 | compression_loss | 压缩前读到、压缩后不再在上下文中的 gold page / 相关 probe | 压缩前后快照 + probe | P2 |
| C5 | stale_exposure | 已过期/已被取代/长期未验证的页面被注入的量 / 注入总量；被使用的量 / 使用总量（两者分开报） | 页面有效性元数据 + read/use | P1 |
| C6 | cross_scope_exposure | 全局记忆包含项目专属事实，或项目记忆被误当全局的比例；目标 0 | 抽样 judge + canary 测试 | P0（安全） |
| C7 | retrieval_precision | 注入/读取的页面中，与当前问题相关的比例（页面级，抽样 judge） | inject/read + judge | P1 |
| C8 | retrieval_recall | 回答所需 gold pages 中，进入本轮上下文的比例（页面级，离线） | read suite | P1 |

补充：

- `injection_tokens` 不要用 `text.length()/4`。中文按字符估会严重低估；用 `Tokenizer.tokenCount`（`MessageTokenCounterUtil` 同源）做一致口径。extraction 的真实成本则用 provider 返回的 `Usage`，不要估算。
- `context_completeness` 是 Zep 的核心思路：先判断“该有的有没有”，再判断“答得对不对”。在 wiki 里，上下文 = `<memories>` + 本轮所有 `read_file` 的 memory 结果（如果压缩掉了，就不算）。
- `stale_exposure` 需要“有效期/最后验证时间”概念。短期可以先用 `updated_at` 做代理，但要明确它只是“年龄”，不是“错误”；真正的 stale 需要 `valid_until` / `supersedes` / `last_verified_at`。

#### D. 使用与效果（Use / Impact）

| ID | 指标 | 定义 / 公式 | 数据源 | 优先级 |
|---|---|---|---|---|
| U1 | usage_rate | 被读页面中，最终回答实际采用的比例（judge 判定 used） | 抽样 judge + 回答/pages | P1 |
| U2 | helpful_rate / harmful_rate | 被使用页面中 helpful / harmful 的比例；按 type 分 | 抽样 judge + 用户反馈 | P1 |
| U3 | memory_induced_error | 因记忆错误（过期、错误、过度泛化、跨 scope）导致的错误回答 / 使用记忆的 turn | 人工/LLM 归因抽样 | P1 |
| U4 | correction_propagation | 用户纠正/新证据出现后，24 小时内相关页面被更新的比例；附 p50/p95 延迟 | 纠正检测 + 页面 diff | P0 |
| U5 | repeat_error_rate | 已有 `feedback/` 页面记录该坑，之后仍重复同类错误的次数 / 机会数 | 离线 SWE 任务 + 线上错误签名 | P2 |
| U6 | task_success_delta | 同一批配对任务：memory on 成功率 − memory off 成功率 | 离线 paired suite | P1 |
| U7 | satisfaction_delta | 有/无记忆的 thumbs up、rating、session 完成率差异 | 反馈 + 会话结果 | P2 |
| U8 | abstention_accuracy | 没有相关记忆时，模型说“不知道/需要更多信息”而不是编造的比例 | 离线 abstention 题 | P2 |
| U9 | zombie_exposure | 页面删除/被取代后仍被读或用的次数 / 相关 read/use | 删除 tombstone + read/use | P2 |

补充：

- `usage_rate` 的分母是“被读取的页面”，不是“所有页面”；否则大量没被需要的页面会拉低它。
- `memory_induced_error` 比 `helpful_rate` 更重要：记忆系统最危险的失败不是“没帮上”，而是“自信地帮倒忙”。建议每周人工审计 10 个 memory-used 的错误回答。
- `correction_propagation` 是 wiki 相对容易做好的指标：用户纠正后，extraction 应该在下一次 run 或显式 remember 时更新页面。它直接衡量“记忆会不会越用越错”。

#### E. 成本与健康（Cost / Health）

| ID | 指标 | 定义 / 公式 | 数据源 | 优先级 |
|---|---|---|---|---|
| H1 | storage_growth | 页面数/字节数的周增长；>20KB、>50KB 页面数 | 文件系统快照 | P0 |
| H2 | maintenance_health | 最近一次 reconcile 的时间、成功/失败、added/removed/updated、耗时、curator 是否完成 | maintenance 事件 | P0 |
| H3 | load_latency | `MdMemoryProvider.load()` 的 p50/p95 耗时 | injection 事件 | P1 |
| H4 | event_drop_rate | 被丢弃的 metrics 事件 / 应记录事件 | recorder 内部计数 | P0（元指标） |
| H5 | index_size | 索引字符数、行数、占 4KB 预算比例 | index 事件 | P0 |

### 4.3 P0：第一批先做这 8 组

| # | 指标组 | 具体字段 | 为什么先做 | 建议初始门槛（两周基线后校准） |
|---|---|---|---|---|
| 1 | 索引完整性 | I1 index_coverage, I2 orphan/dead | 确定性、零成本；索引错了一切都错 | coverage 100%，orphan/dead 0 |
| 2 | 直接可发现性 | I3 direct_discoverability, I6 row_budget_utilization, index_rows_shown, H5 index_size | 当前最可疑的瓶颈；能解释“页面存在但模型不知道” | 报告值；先设“不低于基线”，不设拍脑袋高目标 |
| 3 | 写入可靠性 | W1 success, W10 latency, W9 tokens/cost, W11 writer_share, W15 unattributed | extraction 失败/超时是静默故障；写入来源要能分清 | success >99%，p95 <60s，unattributed <5% |
| 4 | 显式记住兑现 | W3 fulfillment, latency | 分母最干净、用户感知最强 | >95%，p95 <120s |
| 5 | 注入预算 | C1 injection_tokens, truncated, section breakdown | 直接决定 context 成本和“看不看得见” | p95 <2,000 tokens（先测再定） |
| 6 | 读取行为 | R2 reads/session, R5 read_failure_rate, I4 index_read_rate | 连接“可见”与“实际读”；发现二跳是否发生 | 报告值；read failure <1% |
| 7 | 纠正与安全 | U4 correction_propagation, C6 cross_scope_exposure | 记忆会不会越用越错、会不会串工作区 | >80% / 24h；cross-scope 0 |
| 8 | 离线效果 | C3 context_completeness, U6 task_success_delta | 唯一能回答“有没有用” | completeness >90%，success +5pp |

说明：第 1–6 组可在 Phase 1–2 用确定性事件落地；第 7 组的 `U4` 需要先做“纠正检测”（显式 remember、用户否定词启发式、thumbs down），检测不到就不计入分母，避免把“没发现纠正”算成“传播成功”，`C6` 需要抽样 judge/canary；第 8 组依赖 Phase 3 的离线套件。

### 4.4 口径与采样

#### 4.4.1 分母

- **页面级**：分母是页面数；适合覆盖率、重复率、容量。
- **机会级**：分母是“本应使用记忆的 turn/probe”；适合读取率、使用率、帮助率。在线很难自动判定“本应”，所以：
  - 离线用标注 probe；
  - 在线只报“reads/session”“read failure”这类不依赖机会判定的行为指标；
  - 需要机会级在线指标时，用 LLM judge 抽样判定“这个 turn 是否有记忆需求”，并明确标注是采样估计。
- **claim 级**：分母是抽样 claim 数；适合写入精度、冲突、重复。不要用页面级分母去算 claim 精度。

#### 4.4.2 归一化匹配

- 英文/代码：lowercase、压缩空白、去标点；token 级 Jaccard 或包含匹配。
- 中文：不要用空格分词；用字符 2-gram/3-gram Jaccard，或“关键实体 + 数字”精确匹配。
- 数字、日期、版本号、路径：必须精确匹配；不要用模糊相似度。
- “事实存在”判定：归一化后包含，或关键实体 + 值同时出现；阈值先用 0.8，人工校准。

#### 4.4.3 LLM judge rubric

每次 judge 只给页面/claim + 问题 + 回答，不给“期望答案”（避免 judge 抄答案）。输出四项：

| 字段 | 取值 | 说明 |
|---|---|---|
| relevant | 0/1 | 页面是否与问题相关 |
| used | 0/1 | 回答是否实际采用了页面中的信息（引用、改写、决策依赖） |
| helpful | 0/1 | 使用后是否更正确/更具体/更符合偏好 |
| harmful | 0/1 | 使用后是否引入错误、过期信息或跨 scope 污染 |

校准：

- 先人工标 50 条，和 judge 对齐；一致率 <80% 就改 rubric 或换模型。
- 抽样 5–10%，设每日/每周预算上限；judge 失败不影响主流程。
- 对 `harmful` 的样本 100% 人工复核（量小、价值高）。

#### 4.4.4 置信区间与比较

- 单组比率用 Wilson 95% CI；样本 <30 时不要下结论。
- A/B 的**配对差值**用 paired bootstrap 或 McNemar，不要用两个独立 Wilson 区间是否重叠来判断显著；报告差值的 95% CI。
- 延迟用 p50/p95，不用平均值；记录样本数。
- A/B 比较用配对任务（同一 fixture、同一模型、同一 temperature）；不要比较不同周的绝对值。
- extraction 是非确定性的：写入质量要重复 3 次取分布；读取/注入评估要冻结 wiki 快照，避免把 extraction 方差混进 retrieval 方差。

### 4.5 反 Goodhart 约束

| 如果只优化… | 会发生的坏事 | 必须配对的指标 |
|---|---|---|
| write_yield | 什么都写、页面爆炸 | write_precision, duplicate_rate |
| direct_discoverability | 把索引行压得很短、丢信息 | read_rate_when_needed, usage_rate |
| injection_tokens 越低越好 | 记忆被饿死、上下文不完整 | context_completeness, task_success_delta |
| task_success_delta | 用记忆碰巧命中、隐藏有害 | memory_induced_error, harmful_rate |
| read_rate | 无脑读页面、浪费 token | usage_rate, context_completeness |
| index_coverage | 索引行存在但描述无用 | description_quality, two_hop_success_rate |
| correction_propagation 越快越好 | 把闲聊当纠正、误覆盖正确记忆 | correction_precision, rollback_count |
| stale_exposure 越低越好 | 频繁删“过期”页、丢历史 | historical_recall, correction_precision |

原则：**每个“越多越好/越少越好”的指标，都要有一个反向质量指标配对**；否则 dashboard 会奖励错误行为。

### 4.6 最小看板（每周 10 分钟）

| 图 | 指标 | 看什么 | 触发动作 |
|---|---|---|---|
| 写入健康 | `extraction_success_rate`, `pages_per_run`（按 writer）, `tool_error_rate`, `writer_share` | 是否经常失败、是否只写不更新、写入来自谁 | 失败率 >5% 先查模型/工具；pages/run 突增查 write_precision；某 writer 占比突变查提示词/权限 |
| 写入成本 | `tokens_per_run`, `cost_per_run` p50/p95 | 单次 extraction 是否失控 | p95 超预算 2 倍就查会话长度/重试 |
| 注入成本 | `injection_tokens` p50/p95, `truncated_rate` | 记忆是否挤占上下文 | p95 超预算或截断率上升，先看 section breakdown |
| 可达性 | `direct_discoverability`, `index_read_rate`, `two_hop_success_rate` | 页面是“可见”还是“可达” | 二跳成功 <80% 查索引行质量/分段预算 |
| 使用 | `reads_per_session`, `usage_rate_sample`, `helpful_rate_sample` | 读了是否真的用、是否有帮助 | 读得多但 helpful 低，查注入内容与问题相关性 |
| 风险 | `duplicate_rate`, `stale_exposure`, `cross_scope_exposure`, `correction_latency`, `unattributed_write_rate`, `write_race` | 记忆是否在变坏、是否有不明来源的改动 | 任何安全项 >0 先处理；unattributed 上升查 shell/外部进程；write_race 上升查并发会话 |

不要把这些图做成实时大屏；每周固定看一次趋势，发版前看一次回归。

## 5. 采集架构

### 5.1 设计原则

1. **本地优先**：默认只写工作区本地事件文件；不上传、不依赖登录、不依赖服务端。
2. **旁路失败隔离**：metrics 任何环节失败都不能影响 turn、extraction、maintenance；`record()` 捕获 `Throwable`，队列满/磁盘满就丢弃并计数。
3. **内容不出域**：事件只存路径、哈希、计数、耗时、token；不存记忆正文、不存用户 query/answer。
4. **事件不可变、聚合可重建**：原始事件 append-only；dashboard 的统计从事件 + 文件系统重算，随时可以改口径。
5. **确定性优先**：80% 的指标不调 LLM；judge 只用于精度/归因抽样。
6. **schema 版本化**：事件带 `schema` 版本；新增字段向后兼容，dashboard 忽略未知字段。

#### 5.1.1 为什么“纯文件读写”仍然可以采集

关键区别：wiki 的读写不是散落在业务代码里的 `Files.write`，而是集中在几个可枚举的位置。**我们记录的是“动作语义”，不是文件系统调用**。

| 动作来源 | 典型例子 | 采集方式 | 精度 |
|---|---|---|---|
| 主 agent 工具调用 | 发现页面过期后直接 `edit_file` 修正；任务中顺手更新 `project/*.md`；`save_user_memory` 写全局记忆 | 主 agent 的 `beforeTool` / `afterTool` | 精确：writer=`main_agent` |
| 子 agent 工具调用 | `general-purpose` 子 agent 带写工具，改 knowledge 页面 | 同一个 observer；子 context 的 `parentCallId` 非空、`taskName` 是子 agent 类型 | 精确：writer=`subagent:<type>` |
| extraction fork | `MemoryExtractionObserver` 统计 added/updated | 挂在 fork 上的 observer | 精确：writer=`extraction` |
| curator fork | `MemoryMaintenanceService.runCurator` 合并/删除页面 | 挂在 curator fork 上的 observer | 精确：writer=`curator` |
| 进程内直接写 | `MemoryIndexMaintainer.reconcile` 重建 `MEMORY.md`；`LocalMemory.write` 面板保存；`GlobalUserMemory` 写 `~/.core-ai/MEMORY.md` | 在方法返回处直接 `record()` | 精确：writer=`index` / `manual` |
| shell / 脚本绕过 | agent 用 `run_bash_command`（Windows 下同一工具名的 PowerShell 实现）/ `run_python_script` 改文件；用户手改；IDE、git checkout、另一个 CLI 进程 | 不解析命令语义；用**磁盘窗口对账**（5.1.4）拿到实际变化的页面 | 文件级精确、调用级可能模糊 |
| 注入与展示 | 构建 `<memories>`、桌面面板 / CLI 读取页面 | 构建时快照 | 精确：就是模型真实看到的字节 |

#### 5.1.1.1 读和写不是同一个采集源

“通过文件路径采集读写”这个说法，只对了一半。

| | 写 | 读 |
|---|---|---|
| 磁盘上有证据吗 | 有：`size` / `mtime` / `sha256` 会变 | **没有**：读不改变文件内容 |
| 第一事实源 | 磁盘窗口对账（磁盘状态） | 工具调用轨迹（`beforeTool` 的参数路径） |
| 不在工具里发生也能看到吗 | 能，对账兜住 | **不能逐条看到**，只能靠声明；遗漏由抽样审计估出总量（5.1.1.2） |
| 能拿到 writer 吗 | 能，靠 observer / 批次上下文 | 不适用（读只有主体） |

为什么读不能靠文件系统：

- 读操作对文件的 `size`、`mtime`、内容 hash 没有任何影响，前后快照完全一样。
- `atime`（最后访问时间）不可用：Windows 自 Vista 起默认关闭 NTFS 最后访问时间更新（`NtfsDisableLastAccessUpdate`），即使手动开启，粒度也可能粗到 1 小时；而且它会记录**任何进程**的读取，无法区分 agent、IDE、杀毒软件。
- 读一个页面和“打开看一眼又关掉”在磁盘上无法区分，但在指标上必须区分。

所以读的第一层从**工具调用**采集：`read_file` 的参数里有 `file_path`，`afterTool` 里有成功/失败和结果长度。`<memories>` 的注入更简单——那次读取是 `MdMemoryProvider.load()` 自己做的，直接在构建时记录。

但这层有个洞，而且不小：**agent 用 `cat` / `head` / `grep -A` / `git show` / python 读页面，`beforeTool` 只看到一串命令字符串，看不出读了哪个文件**。这和写侧遇到的“不透明写入”是同一个问题，而且读侧更严重——写还能靠磁盘变化兜底，读在磁盘上什么都没留下。

用正则去猜命令里的路径同样不可靠：路径可能来自变量、glob、`$(...)` 子命令、heredoc 拼接。猜错的比例不低，而**静默漏采比已知漏采更糟**，因为你不知道统计的分母少了多少。

#### 5.1.1.2 读的观测：结构化声明优先，指纹只做抽样审计

上一版把上下文指纹当成每轮的主采集面，方向错了。指纹能证明“这一页的字节在上下文里”，但**证明不了 agent 是否知道自己在查记忆**——而后者才是记忆系统真正关心的事。

两个不同的事实，混进一个指标就会失真：

| 事实 | 含义 | 怎么得 | 价值 |
|---|---|---|---|
| 意图性检索 | agent 清楚自己去查了记忆，且知道为什么查 | 结构化声明 | 高：这就是“记忆被按设计使用”的定义 |
| 偶然暴露 | 某页的字节碰巧在上下文里（grep 扫到、列目录、cat 无关文件） | 指纹 | 低：是曝光，不是检索 |

指纹把两者都算成 `read`，`reads_per_session` 会被无关的 grep 抬高。声明不会。

而且声明的成本是 **O(1)**：没有索引、没有扫描、没有随语料增长的东西。上一轮担心的膨胀问题不是被管理住了，是直接不存在了。

三条路，按性价比排：

**1. 结构化工具不需要声明。** `read_file(".core-ai/knowledge/project/x.md")` 的参数路径本身就是声明，边界层直接判定，100% 可靠、零模型配合。主路径已经被这条覆盖，不需要任何额外机制。

**2. shell / python 才需要声明。** 这是唯一“路径不可见”的地方。给 `run_bash_command`（Windows 下同一工具名的 PowerShell 实现）/ `run_python_script` 加可选参数：

| 参数 | 类型 | 说明 |
|---|---|---|
| `intent` | `"memory" \| "code" \| "data" \| "other"` | 可选；`memory` 表示这条命令读/写记忆页面 |
| `memory_paths` | `string[]` | `intent=memory` 时填，列出涉及的页面路径 |

关键是：**必须是结构化字段，不能只是工具描述里的一句“请说明你是否在读记忆”**。

工具描述（desc）是解释“为什么”的地方，参数是“可执行”的地方。散文会静默腐烂——模型在长会话、上下文压力大、任务显得紧急时都会跳过指令，小模型更明显。一个可选枚举至少让“跳过”变成一个显式决定，而不是悄悄没做。所以两处都要写，但承载信号的是参数。

**3. 指纹降级为抽样审计。** 它唯一的职责变成：**估计声明的覆盖率缺口**——有多少“字节确实进了上下文”的读取没有被声明覆盖。每 N 次 model 调用（或 5% 随机采样）跑一次即可。

这个角色转换解决了两件事：

- 成本从“每次调用 × 语料规模”降到“每 N 次调用 × 消息长度”。索引不必常驻，抽样时按需构建、用完即弃，上一版的三级分层和降档阶梯也随之取消。
- `cat` 漏采从“盲区”变成**被测量的盲区**。这就是 `R6 declaration_gap`。

必须说清的天花板：**声明的覆盖率不能由声明本身测量。**

如果 agent 用 shell 读了记忆却没声明，事件流里什么都没有。你会看到 `reads_per_session = 0`，而它和“真的没读”长得一模一样。更糟的是方向：漏声明会压低读取数，而“读取数低”在多数人眼里不像坏消息，于是没人会去查。抽样审计存在的唯一理由就是买“知道自己错了多少”，不是更高精度。

还有反向风险：一旦 `reads_per_session` 或 `direct_write_rate` 变成考核目标，“多声明”就是最省力的优化路径。所以这两个数只做观察，不做目标（见 4.5）。

顺带一个非指标收益：声明让记忆使用在 trace / 面板里**可读**。“这一轮查了 3 页，因为之前有个决策”对用户有用；对 dashboard 只是副产品。

于是读的采集变成三层，成本和可靠性逐级下降：

| 层 | 观测点 | 覆盖 | 成本 | 盲区 |
|---|---|---|---|---|
| 结构化工具 | `beforeTool` 的路径参数 | 主路径 100% | 0 | 无 |
| 声明字段 | shell 工具的 `intent` / `memory_paths` | 取决于模型配合 | 0 | 漏声明 |
| 抽样审计 | `beforeModel` 指纹，每 N 轮一次 | 只估缺口 | 采样时才有 | 只给统计，不给逐条 |

`R6 declaration_gap` = 指纹命中但没有对应声明的页面 / 指纹命中的页面总数。它是这个方案的**诚实度指标**：数值高说明大量读取走了不透明路径，声明的统计需要打折看。

#### 5.1.1.3 成本模型：常路径零成本，审计按采样付费

默认路径（结构化工具 + 声明字段）**没有索引、没有扫描**，成本是常数。只剩抽样审计要花钱，而它每 N 轮才跑一次。

| 成本 | 量级 | 237 页 / 2.1MB | 1 万页 / 90MB | 10 万页 / 900MB |
|---|---|---|---|---|
| 结构化工具采集 | 查路径前缀 | 常数 | 常数 | 常数 |
| 声明字段采集 | 读参数 | 常数 | 常数 | 常数 |
| 审计扫描（每 N 轮一次） | O(采样消息字节) | 亚毫秒 | 亚毫秒 | 亚毫秒 |
| 审计索引（按需构建、用完丢弃） | O(页数) | ~10ms | ~500ms | 首次数秒 |

关键点：

1. **消息大小有硬上限**。上下文窗口就那么大，一轮新增消息几十到几百 KB。语料从 2MB 涨到 900MB，审计扫描成本不涨。
2. **索引不再常驻**。只在采样轮构建一次、用完即弃；页面数很大时，采样轮可以只对被采样消息里“看起来像记忆”的片段建索引，而不是全语料。
3. **如果非要常驻索引，用原始 `int` 表，不要 `HashSet<Integer>`**。装箱的 `Integer` 每个 16 字节 + 对象头，1M 条能吃掉 40MB 以上；开放寻址的 `int` 数组（装载因子 0.6）只有 4–6MB。项目里 `HashLine` 自带 xxHash32 实现（`HashLine.java:104`），直接复用，不引依赖。
4. **采样率是一阶旋钮**。语料越大，采样越稀；只要 `declaration_gap` 的置信区间够窄就行，不需要提高频率。

大语料下真正该担心的不是这套采集，而是 `MEMORY.md` 索引本身：237 页时索引已 33KB，1 万页按同样密度就是 1.4MB，远超行预算。那时候 `I1–I4`（索引完整性、行预算、二跳率）会先坏，读取归因的精度根本轮不上成为瓶颈。

另外，这里说的“监听”是**在边界上采样**，不是文件系统 watcher：

- 不用 `WatchService` / inotify：事件有延迟、缓冲区会溢出、容器和网络盘经常不触发，而且**事件不告诉你是谁写的**。
- 用 `beforeTool` / `afterTool` / `beforeBatch` / `afterBatch` / `afterAgentRun` / session 启动这些确定的时间点，主动比对快照。天然有 writer 上下文，天然可重放，失败也不影响主流程。

一句话：**写靠磁盘状态，读靠结构化声明（主）+ 抽样审计（兜底），注入靠构建时快照。**

这不是假设。`MemoryExtractionObserver`（`MemoryExtractionObserver.java:32-116`）已经用 `beforeTool` / `afterTool` + `WriteFileTool.TOOL_NAME` / `EditFileTool.TOOL_NAME` / `HashEditFileTool.TOOL_NAME` 在统计 extraction 写了哪些页面、哪些是新增哪些是更新、cursor 走到哪。但它只挂在 extraction fork 上（`MemoryTriggerService.java:399-409`）——主 agent 自己的写入没有 observer，这正是 2.5 的缺口 4。主 agent 的 read/write 采集是同一套机制，只是 observer 挂载点和 writer 标签不同。

对账（inventory diff）是覆盖面的最后一块，不是可选项：

- 输入：`.core-ai/knowledge/**` + `~/.core-ai/MEMORY.md` 的 `(path, size, mtime, sha256)`。
- 时机：session 启动、`afterAgentRun`（先看 mtime，没变就跳过）、maintenance 前后、`/memory stats`、桌面刷新。
- 输出：`inventory.diff {added, removed, changed, unattributed, duration_ms}`；`unattributed` = 有变化但同一窗口内没有对应 tool `write` 事件。
- 成本：237 页 / 2.1MB 全量 sha256 约几十毫秒；先用 `(size, mtime)` 短路，只有变化才 hash。
- 三个用途：① 补 `write` 事件；② 发现“记忆被外部改过”（本身是 staleness/冲突风险信号）；③ 反向校验 tool hook 有没有漏采——hook 记的写入数和对账的变化数不一致就告警。

**为什么“纯文件”反而是优势**：

- 任意时刻都能从磁盘重建“如果现在注入，模型会看到什么”，不需要埋点。本文 2.6 的 `direct_discoverability` 就是纯静态算出来的，没有跑过任何 agent。
- 记忆状态可快照、可 diff、可重放；离线评测直接复制目录，不需要回放数据库或向量索引。
- CLI、Desktop、其他进程最终都落到同一批文件上，一条对账逻辑能兜住所有写入方。

#### 5.1.2 写入者归因（writer）

同一个页面可能被多个来源改：主 agent 修正、子 agent 顺手更新、extraction 合并、curator 清理、用户面板编辑、外部进程。**不区分 writer，写入类指标会互相污染**——例如主 agent 的修正会把 `pages_per_run` 抬高，看起来像 extraction 产量变高。

实现上不复杂：

- 每个 observer 构造时带 `writer` 和 `runId`。主 agent 的 observer 标 `main_agent`；extraction fork 标 `extraction`；curator fork 标 `curator`。
- 工具 hook 能拿到 `ExecutionContext`：`getParentCallId()` 非空说明是子 agent，`getTaskName()` 给子 agent 类型 → 升级成 `subagent:<type>`；主 agent 两者都为空。
- `AgentFork.forkConfigOnly` 不会复制 lifecycle（`AgentFork.java:25-40` 只加 `SubAgentLogLifecycle` 和 plugin guards），所以 extraction/curator fork 上的 observer 不会和主 agent 的重复计数。
- 但 profile 子 agent 会显式继承父 lifecycle（`SubagentAgentFactory.java:68` 的 `agentLifecycle(context.getLifecycle())`），所以主 agent 的 observer 会看到子 agent 的工具调用——必须用 `parentCallId` 区分，不能按 observer 实例区分。
- `run_bash_command`（Windows 下同一工具名的 PowerShell 实现）/ `run_python_script`：不解析命令语义，用磁盘窗口对账（见 5.1.4）。
- 写工具（`write_file`/`edit_file`/`hash_edit_file`）在 `afterTool` 里 `stat` 目标文件，记 `bytes_before/after`、`content_hash`、`verified=true`；这一步比解析参数更可靠，因为 `edit_file` 可能因为匹配失败没写成功。

#### 5.1.3 为什么不用“内容里写固定标记”来自报

一个自然的想法：在 `write_file`/`edit_file` 的工具描述里要求“如果是修改 memory，就在内容里写一个固定字符串”，然后扫描这个字符串来识别。**可行，但它是所有方案里最弱的一个**，不建议作为主采集手段。

四个具体问题：

1. **把确定性事实换成了模型自觉**。写入路径本来就在工具参数里：`write_file` 有 `file_path`，`edit_file` 有 `file_path` + `old_string`/`new_string`，`hash_edit_file` 有 `path`。`MemoryExtractionObserver.fileArgument()` 已经在解析这些字段，`memoryRelativePath()` 已经在匹配 `.core-ai/knowledge`。**“这是不是 memory 写入”根本不需要问模型**。
2. **标记会污染记忆本身**。标记写进页面后，会进入 `<memories>`、被再次读取、可能被复制到新页面，并永久占用注入 token。如果读取时再剥掉，磁盘内容和模型看到的内容就不一致，git diff 也会变脏。
3. **工具描述是共享的，标记指令会泄漏到 extraction/curator**。`AgentFork.forkConfigOnly` 直接复用 `source.getToolCalls()`（`AgentFork.java:26`），extraction fork 拿到的 `write_file` 描述里同样带着“写标记”的指令。结果是最该保持干净的记忆写入方也被要求写标记。
4. **合规率不可控且随模型漂移**。主 agent、子 agent、extraction agent 可能用不同模型；长上下文下模型更容易漏掉“如果…就…”这类附加指令。于是 `unattributed_write_rate` 会变成“模型听话程度”的代理，而不是真实的漏采率。

成本对比：

| 方案 | 确定性 | 内容污染 | token 成本 | 覆盖 |
|---|---|---|---|---|
| 观察写工具 + 路径匹配 | 100% | 无 | 0 | 所有走工具的写入 |
| 内容固定标记 | 取决于模型合规 | 有（或需剥离） | 每轮都付描述 token | 同上，但不保证 |
| 对账 inventory diff | 100%（能发现变化） | 无 | 一次 stat/hash | 所有写入，包括外部进程 |

**真正需要标记的场景只有一个**：不透明工具（`shell_command`、`python_script`、MCP、插件）改记忆时，参数里没有结构化路径。即使如此，也优先用 `inventory.diff` 做事实源；shell 参数里的路径 token 只用来产生 `write(verified=false)` 的“疑似”事件，不用内容标记。

如果确实想要一个显式意图信号，正确做法是**结构化而不是文本化**：

- 新增 `write_memory_page` / `edit_memory_page` 工具，工具名本身就是信号，参数可以带 `reason`、`source_session`；
- 或用 `PluginGuards` 同款机制，对 memory 路径拒绝通用 `write_file`/`edit_file`，强制走专用工具；
- 这样“意图”变成了可枚举、可测试、不可忘记的结构，而不是一段可能被模型忽略的文字。

**读侧同理，而且读侧更需要它**：写侧至少有磁盘变化这个事实源，读侧什么都没有。所以 shell 工具的 `intent` / `memory_paths` 参数（5.1.1.2）不是“额外要求模型配合”，而是读侧唯一能拿到意图的办法。区别只在于：它是可选字段，所以漏填不会报错——因此必须配抽样审计。

#### 5.1.4 不透明写入（shell / python）：磁盘窗口对账

先承认一件事：**从命令字符串里还原写入路径是不可能的**。反例不是边缘情况，而是日常写法：

```bash
cd .core-ai/knowledge && sed -i 's/v1/v2/' project/deploy.md
find .core-ai/knowledge -name '*.md' -exec sed -i 's/a/b/' {} \;
git checkout -- .core-ai/knowledge
cat notes.txt | tee -a "$TARGET"
python -c "open(os.path.join(K,'project','x.md'),'w').write(s)"
```

路径可能来自变量、glob、`find -exec`、heredoc、`script_path` 里的脚本正文，甚至 base64 解码后的内容。任何正则解析都会给出“看起来有、实际漏一半”的结果——比不解析更危险，因为它会让人误以为覆盖率是 100%。

**正确的做法是换一个可观测对象：不问“命令写了什么”，问“这个窗口内磁盘上什么变了”。**

并发模型恰好让这件事可控，但**窗口不能只挂在 `beforeBatch` 上**：

- `ToolOrchestration.partition` 只把 **同一个非空 `concurrencyGroup`** 的调用放进同一个并发批次；没有 group 的工具各自单独成批（`ToolOrchestration.java:80-108`）。
- `run_bash_command` 声明了 `concurrencyGroup=BatchBash`（`ShellCommandTool.java:423`），但它的 `isConcurrencySafe` 只在 `BashReadOnlyChecker.isReadOnly(command)` 为真时返回 true（`ShellCommandTool.java:403-412`）；分区逻辑对不安全调用强制 `group = null`（`ToolOrchestration.java:89-91`）。**结论：写型 shell 命令永远单独成批。**
- `ToolOrchestration.executeBatch` 在 `batch.size() == 1` 时直接走 `executeOne`，**不触发 `beforeBatch` / `afterBatch`**（`ToolOrchestration.java:110-113`）。而写型 shell 恰恰都是单批——所以只挂 `beforeBatch` 会漏掉最常见的场景。
- 真正的公共窗口是 `ToolExecutor.execute`：它在每次调用前后无条件触发 `beforeTool` / `afterTool`（`ToolExecutor.java:82-84`），单批和多批都经过这里。
- 文件工具没有声明 group，因此 `write_file` / `edit_file` / `hash_edit_file` **永远单独成批**——这也是它们能精确归因的根本原因。

所以窗口分两级：

| 窗口 | 触发条件 | 用途 |
|---|---|---|
| `beforeTool` / `afterTool` | 每次调用，无条件 | **主窗口**：单工具批（含所有写型 shell）在这里对账 |
| `beforeBatch` / `afterBatch` | 仅 `batch.size() > 1` | **补充窗口**：并发只读批里若混入意外写入，靠它兜住 |

实现时要注意去重：多工具批会同时触发两级窗口，同一段时间不能被扫两次、事件不能重复产出。

于是采集规则是：

| 批次内容 | 窗口对账结果 | `attribution` |
|---|---|---|
| 单个文件工具 | 变化的页面 = 参数路径，互为校验 | `exact` |
| 单个 shell / python（写型，必然单批） | 变化全部归给这次调用；若声明了 `memory_paths` 则精确到路径 | `exact` |
| 多个只读 shell 同批（`batch.size()>1`） | 通常无变化；若因只读判定误判而写入，只知道“这批里某个命令改的” | `batch` |
| 多个 shell 同批，但各自声明了 `memory_paths` | 按声明路径与对账结果的交集拆分，能指认到调用 | `exact`（声明与对账一致时） |
| 没有任何写能力工具，但文件变了 | 用户手改 / IDE / git / 另一个进程 | `external` |
| `run_in_background=true` | 命令在 `afterTool` 之后才落盘 | `deferred` |

实现细节：

- **主窗口 = `beforeTool` / `afterTool`**：只有当前调用是写能力工具（`write_file`/`edit_file`/`hash_edit_file`/`run_bash_command`/`run_python_script`）时才做快照。纯读调用直接跳过，避免无谓 IO。
- **补充窗口 = `beforeBatch` / `afterBatch`**：只在 `batch.size() > 1` 时启用，用批次级快照兜住“多个只读命令里混了写入”的情况。
- **去重**：多工具批会同时触发两级窗口。用 `(tool_call_id, page, content_hash)` 去重，或让批次窗口只记录“未被单工具窗口解释的变化”。
- 快照只做 `(path, size, mtime)` 的 stat 扫描，`.core-ai/knowledge/**` + `~/.core-ai/MEMORY.md`；约 240 个文件、几毫秒。只有 `size`/`mtime` 变化的文件才算 sha256。
- `afterTool` / `afterBatch`：再扫一次，diff 出 `added/changed/removed`。每个变化页面产出一条 `write`，`method=shell|python`，`writer` 按上下文标记，`verified=true`。
- 后台命令：记 `pending_background`，在下一个窗口边界、`afterAgentRun`、以及异步任务完成回调时各补一次对账；这段时间内的变化标 `deferred`，避免和用户手改混淆。
- 如果实测发现窗口扫描开销明显（例如长会话每轮多次 shell），降级为**每轮一次**扫描，`attribution` 统一降为 `turn`；宁可粒度粗，不要影响主流程。

要诚实记录的边界：

- **瞬时写入不可见**：一个命令里写完又删掉，前后快照相同。这类写入对记忆没有持久影响，可以接受。
- **内容不落盘**：只记路径、字节数、hash，不记正文；要做内容质量评估走抽样 judge，不在采集层。
- **窗口外的变化**：被监视根目录之外的文件（例如把页面复制到仓库根目录）不会进指标。
- **批次内模糊**：多个 shell 并发时无法指认具体是哪条命令；`candidates` 里给 command hash 和 description，供人工/后续关联。
- **沙箱/容器**：如果 shell 在隔离文件系统里执行、再同步回工作区，变化会在同步时被扫到，但归因窗口会偏移到同步那一刻。

**比采集更好的选择**（产品决策，不是测量问题）：memory 路径本来就不该由通用 shell 写。可以用 `PluginGuards` 同款机制拒绝 `run_bash_command` 里出现 `.core-ai/knowledge` 的命令，强制走 `edit_file` 或 `extract_memory_now`。这样把“不透明写入”直接消灭，而不是测量它。是否接受这个限制，取决于是否允许 agent 用脚本批量整理记忆。

### 5.2 事件模型

统一 envelope：

```json
{
  "schema": "coreai.memory.metrics/1",
  "event_id": "01J...",
  "collector_id": "pid-12345-a1b2c3",
  "seq": 42,
  "ts": "2026-12-04T08:00:00.000Z",
  "workspace_id": "ws_ab12",
  "session_id": "s-20261204-...",
  "turn_id": "task-...",
  "type": "extract.end"
}
```

字段说明：

| 字段 | 说明 |
|---|---|
| `event_id` | UUID/ULID；聚合时去重 |
| `collector_id` | 进程级唯一（pid + 随机后缀）；多进程并发写不同文件 |
| `seq` | collector 内单调递增；用于同毫秒排序 |
| `ts` | UTC 时间；日切/时区在聚合时处理 |
| `workspace_id` | 优先读 `.core-ai/workspace.id`；没有则用工作区路径 hash |
| `session_id` / `turn_id` | 来自 `ExecutionContext.getSessionId()` / `getTaskId()`；没有则本地生成 |
| `type` | 事件类型，见下表 |
| `writer` | 写入类事件必填：`main_agent` / `subagent:<type>` / `extraction` / `curator` / `index` / `manual` / `shell` / `unknown` |

事件类型与关键字段：

| type | 关键字段 | 说明 |
|---|---|---|
| `extract.start` | `run_id, trigger, cursor_before, total_messages, model` | extraction 开始 |
| `extract.end` | `run_id, trigger, cursor_after, duration_ms, pages_added, pages_updated, bytes_written, global_writes, log_entries, tool_calls, tool_errors, prompt_tokens, completion_tokens, cached_tokens, cost_usd, failed, error_class` | extraction 结束 |
| `write` | `run_id, writer, page, page_type, method, existed, bytes_before, bytes_after, content_hash, verified, attribution, candidates` | 单页写入；工具调用、进程内写入、磁盘窗口对账都走这个类型 |
| `index.reconcile` | `trigger, added, removed, updated, total, index_chars, index_rows, pages, orphans, dead_rows, duration_ms` | 索引重建 |
| `inject` | `reason, bytes, tokens, sections{global,index,user,recent,episodes}, index_rows_total, index_rows_shown, truncated, duration_ms` | `<memories>` 构建/重载 |
| `read` | `tool_call_id, page, page_type, is_index, bytes, tokens, success, duration_ms, read_mechanism, intent, declared, content_hash` | 主 agent 读 memory 路径；`read_mechanism=inject/tool/declared`，`declared` 表示来源是声明字段而非路径匹配 |
| `use` | `page, method, used, helpful, harmful, confidence` | 采样 judge/人工归因 |
| `correct` | `page, signal, detected_at, updated_at, latency_ms` | 纠正→页面更新 |
| `maintain.start/end` | `mode, duration_ms, completed, added, removed, updated, total` | 确定性维护 / curator |
| `delete` | `page, page_type, reason, tombstone_days` | 删除/清空 |
| `manual` | `action, path, bytes` | 面板/CLI 手动操作 |
| `inventory.diff` | `trigger, scanned, added, removed, changed, unattributed, hashed, duration_ms` | 对账：发现绕过 tool hook 的写入、外部进程改动 |
| `drop` | `reason, count` | recorder 自身丢弃统计（内部） |

`write` 事件示例（本地可以带路径；上传时只带 `page_type` + `page_hash`）：

```json
{
  "schema": "coreai.memory.metrics/1",
  "event_id": "01JABCD...",
  "collector_id": "pid-12345-a1b2c3",
  "seq": 43,
  "ts": "2026-12-04T08:00:01.200Z",
  "workspace_id": "ws_ab12",
  "session_id": "s-20261204-...",
  "turn_id": "task-...",
  "type": "write",
  "run_id": "r-7f3a",
  "writer": "main_agent",
  "page": "project/desktop-direct-provider.md",
  "page_type": "project",
  "method": "edit_file",
  "existed": true,
  "bytes_before": 4200,
  "bytes_after": 4680,
  "content_hash": "sha256:...",
  "verified": true,
  "attribution": "exact",
  "candidates": null
}
```

`attribution` 取值：`exact`（单个写入工具）、`batch`（同批多个 shell，`candidates` 给 command hash）、`deferred`（后台命令）、`external`（无写入工具但文件变化）、`turn`（降级为每轮扫描时的粗粒度）。

### 5.3 采集点

| 位置 | 挂点 | 产出 |
|---|---|---|
| `CliAgent.constructPromptSection`（`CliAgent.java:423-425`） | 初始注入改为 `loadForInjection()`，返回 content + stats | `inject` reason=session_start |
| `MemorySectionManager.reloadAgentMemorySection`（`MemorySectionManager.java:28-40`） | 增加 `reason` 参数（after_extract / compression / compact / manual） | `inject` reason=... |
| `EngineSession.compact`（`EngineSession.java:151-153`） | 手动 compact 后重载 | `inject` reason=compact |
| `MemoryTriggerService.runExtractionAgent`（`MemoryTriggerService.java:392-420`） | 开始/结束事件；挂 `MemoryExtractionMetricsLifecycle` | `extract.start/end` |
| `MemoryExtractionObserver.afterTool`（`MemoryExtractionObserver.java:99-181`） | 记录写前/写后字节、type、content hash | `write` writer=extraction |
| `CliMemoryLifecycle.afterAgentBuild`（新增 `MemoryWriteObserver`） | 挂到主 agent；`write_file`/`edit_file`/`hash_edit_file` 命中 knowledge 路径时记录 writer | `write` writer=main_agent / subagent:* |
| `MemoryMaintenanceService.runCurator`（`MemoryMaintenanceService.java:43-100`） | curator fork 同样挂 `MemoryWriteObserver` | `write` writer=curator |
| `MemoryMaintenanceService.run` / `runCurator`（`MemoryMaintenanceService.java:43-100`） | 开始/结束、duration、completed | `maintain.start/end` |
| `MemoryIndexMaintainer.reconcile`（`MemoryIndexMaintainer.java:38-82`） | 扩展 `Result`：index chars/rows/pages/orphans/dead | `index.reconcile` |
| `CliMemoryLifecycle.afterAgentBuild`（`CliMemoryLifecycle.java:35-43`） | 挂 `MemoryReadObserver`；before/after run 设 turn 上下文 | `read` |
| `AbstractLifecycle.beforeModel`（新增 `MemoryContextObserver`，注册在 pruning 之后） | 抽样（每 20 次调用或 5%）扫最终 `request.messages`，与声明对齐，估计覆盖率缺口 | `audit.context`（含 `gap_ratio`），不进常规 `read` 流 |
| `run_bash_command`（Windows 下同一工具名的 PowerShell 实现）/ `run_python_script`（新增可选参数） | `intent` + `memory_paths` 声明；填了就按声明产出精确事件，用于把 shell 的 `attribution` 从 `batch` 提升到 `exact` | `read`/`write read_mechanism=declared` |
| `CliMemoryLifecycle.afterAgentRun` / `beforeAgentRun` | 触发 `MemoryInventory.sweep()`（mtime 短路）；用上次快照 diff | `inventory.diff` |
| `AbstractLifecycle.beforeTool` / `afterTool`（主窗口）+ `beforeBatch` / `afterBatch`（仅多工具批） | 调用含写能力工具时做窗口快照；单工具归因到工具，多工具批标 `batch` | `write attribution=exact/batch` |
| `LocalMemory.write` / `maintain`（`LocalMemory.java:90-206`） | 面板手动写/维护 | `manual` / `maintain` |
| `MemoryCommandHandler` | `/memory` 子命令 | `manual` |
| `ChatSessionWebServiceImpl`（`ChatSessionWebServiceImpl.java:181-182`） | 服务端 feedback → experiment outcome | 服务端 `use`/outcome（可选） |

#### 5.3.1 `MemoryExtractionMetricsLifecycle`

目的：拿到 extraction agent 的真实 usage 和工具失败，而不是从 `AgentFork` 外面猜。

- `afterModel(CompletionRequest, CompletionResponse, ExecutionContext)`：累计 `completionResponse.usage()` 的 prompt/completion/cached token；累计 model 名。
- `afterTool(...)`：`result.isFailed()` 计数；记录工具名（不记录参数内容）。
- `afterAgentRun` / `afterAgentFailed`：标记 `failed`，把累计值交给 `extract.end`。
- 挂载点：`runExtractionAgent` 里 `agent.addLifecycle(observer)` 之后（`MemoryTriggerService.java:409`）。
- 为什么不用 `agent.getCurrentTokenUsage()`：它可用，但 lifecycle 能区分每次 model 调用、拿到 cached token，并且能在异常路径上也记录。两者可以交叉校验。

#### 5.3.2 `MemoryReadObserver`

目的：把“主 agent 读了哪个 memory 页面”变成事件，而不是依赖 trace 上传。

- 默认注册的读工具是 `read_file`（`BuiltinTools.ALL`）；`hash_read_file`、`search_memory_tool` 若在该 agent 上启用也一并匹配。按工具名白名单而不是“任何返回文本的工具”，避免把 `grep_file`/`glob_file` 的路径输出误算成读取。路径归一化后匹配：
  - `.core-ai/knowledge/`
  - `~/.core-ai/MEMORY.md`（全局记忆）
  - 可选：`.core-ai/episodes/`、`.core-ai/daily-logs/`（legacy）
- `beforeTool` 记开始时间；`afterTool` 记 success、bytes、tokens（`Tokenizer.tokenCount`）。
- `is_index=true` 当路径是 `knowledge/MEMORY.md`；这是 `I4 index_read_rate` 的来源。
- 挂在主 agent 上；不要挂到 extraction fork 上（否则 extraction 自己的 merge 读会被误算成用户侧检索）。`AgentFork` 不会复制 lifecycle，所以默认不会带过去。
- 如果以后加 `search_memory` 工具，扩一个 `query_hash`/`result_count` 字段即可，不存 query 原文。

#### 5.3.2.1 `MemoryContextObserver`（抽样审计）

职责不是采集，是**审计声明**：估计有多少“字节确实进了上下文”的读取没有被声明覆盖。所以它是采样的，不是每轮都跑。

- 采样策略：默认每 20 次 model 调用或 5% 随机采样，二者取触发更早者；`desktop` 面板支持手动触发一次全量审计。
- 挂载点：`beforeModel(CompletionRequest, ExecutionContext)`（`AbstractLifecycle.java:28`）。必须在 `ToolCallPruningLifecycle` 之后取值，因为它会改写 `request.messages`（`ToolCallPruningLifecycle.java:31-33`）；更稳的做法是在 `ModelGateway.aroundLLM` 的 `beforeModel` 循环之后、真正调用 provider 之前快照（`ModelGateway.java:49-53`），不依赖注册顺序。
- 索引：**按需构建、用完即弃**。L0 整页 sha256 复用 `MemoryInventory` 的 `sha256 → page` 映射；L1 锚点 8–12 个/页；L2 全量行哈希只在被采样消息较少时启用。行哈希直接用 `HashLine.xxHash32`（`HashLine.java:104`），不引新依赖。
- 判读：命中率 ≥ 5% 或连续 20 行命中记为“该页在上下文里”；只用于与声明对齐，不逐条产出 `read` 事件。
- 输出：采样级 `audit.context` 事件 `{sample_id, pages_in_context, declared, gap, gap_ratio, duration_ms}`；不写入常规 `read` 流，避免污染主指标。
- 计算：`R6 declaration_gap` 与 `R7 declared_read_accuracy` 都从采样审计估计；样本不足 30 时只报区间不下结论。
- 失败隔离：审计异常只丢当前样本，记一次 `audit_error`，绝不影响模型调用；连续失败自动降到更低采样率。
- 不做：不存消息正文、不存 query，只存路径与命中率。

#### 5.3.3 `MemoryInventory`

目的：兜住所有不经过结构化工具参数的写入（shell、Python、IDE、git、其他进程、用户手改），并作为 `write` 事件的**事实源**。

- `sweep(workspace)`：遍历 knowledge 目录 + 全局 `MEMORY.md`，读 `(size, mtime)`；与上次快照比，`size`/`mtime` 都没变的文件跳过，不 hash。
- 变化文件算 `sha256`；与上次快照的 hash 比，区分 `added` / `changed` / `removed`（touch 但内容没变不算 changed）。
- 三个调用时机，成本递增：
  1. **写调用边界**（`beforeTool` / `afterTool`，仅当当前调用含写能力工具）与**多工具批边界**（`beforeBatch` / `afterBatch`，仅 `batch.size()>1`）：归一因到具体调用，见 5.1.4；
  2. **回合结束**（`afterAgentRun`）：兜住并发批次、后台命令、以及非工具写入；
  3. **session 启动 / `/memory stats` / 面板刷新**：兜住跨会话的外部改动。
- 与同一窗口内的 `write` / `manual` 事件按 `(path, content_hash)` 对齐；对不上的计入 `unattributed`。
- 快照存 `.core-ai/metrics/memory/inventory.json`（只存路径 + hash + size + mtime，不存内容），原子写（临时文件 + move）。
- 纯只读扫描，不修改任何记忆文件；失败只影响 metrics，不影响 turn。

### 5.4 存储与聚合

本节及 5.3 的 `MemoryMetricsRecorder`、`MemoryStatsService`、`MemoryReadObserver`、`MemoryContextObserver`、`MemoryExtractionMetricsLifecycle`、`MemoryInventory` 都是建议新增的类名，不是现有代码；只有 `MemoryExtractionObserver` 是已存在的。

recorder 建议做成 `MemoryMetricsRecorder.getInstance(workspace)`（与 `MemoryTriggerService.getInstance(workspace)` 同模式），这样 `CliAgent.constructPromptSection` 这种静态构建路径也能拿到同一个实例。

路径：

```
.core-ai/metrics/memory/
  events-2026-12-04-pid-12345-a1b2c3.jsonl
  events-2026-12-04-pid-12345-d4e5f6.jsonl
  snapshot-2026-12-04.json
```

规则：

- 每个 collector（进程）每天一个文件；避免多进程 append 竞争。
- 单事件 <4KB；单文件 >10MB 或单日 >50MB 停止写入并记 `drop`。
- 保留 90 天原始事件；`snapshot` 保留 365 天。
- 聚合按 `(ts, collector_id, seq)` 排序，按 `event_id` 去重；不假设跨文件顺序。
- 日切用 UTC；dashboard 可按本地时区展示。

`MemoryStatsService.snapshot(workspace, days)`：

1. 读事件，按类型聚合。
2. 扫文件系统：页面数/字节/type/年龄/大小分布。
3. 解析 `MEMORY.md`：行数、覆盖率、orphan/dead。
4. 模拟 `compactIndex` + `loadRecentPages` + `loadTypeDir`：直接可见率、段预算、显示行数。
5. 算 p50/p95（延迟、token、注入大小）。
6. 输出稳定 JSON，缓存 60 秒；维护完成后主动刷新。

`snapshot` 示例（**示意数据，不是当前基线**；当前基线见 2.6）：

```json
{
  "schema": "coreai.memory.stats/1",
  "generatedAt": "2026-12-04T08:00:00Z",
  "windowDays": 7,
  "inventory": {
    "pages": 237,
    "bytes": 2111800,
    "byType": {"project": 170, "user": 7, "feedback": 21, "reference": 39},
    "oversize20k": 15,
    "stale90d": 24
  },
  "index": {
    "coverage": 1.0,
    "orphans": 0,
    "deadRows": 0,
    "directDiscoverable": 27,
    "directDiscoverableRate": 0.114,
    "indexChars": 33900,
    "rowBudget": {"project": {"budget": 926, "used": 836, "shown": 2, "total": 170}}
  },
  "extraction": {
    "runs": 42,
    "successRate": 1.0,
    "durationP95Ms": 8400,
    "pagesPerRun": 1.8,
    "tokensPerRun": 12000,
    "costUsd7d": 0.42
  },
  "injection": {
    "tokensP50": 1800,
    "tokensP95": 3200,
    "truncatedRate": 0.22,
    "sections": {"global": 210, "index": 980, "user": 300, "recent": 350, "episodes": 0}
  },
  "reads": {
    "perSession": 0.8,
    "failureRate": 0.0,
    "indexReadRate": 0.38,
    "uniquePages": 18
  },
  "quality": {
    "writePrecisionSample": 0.86,
    "helpfulRateSample": 0.72,
    "memoryInducedErrorSample": 0.01,
    "correctionPropagation24h": 0.83
  }
}
```

### 5.5 CLI 与 Desktop

CLI：

```
/memory stats [--days 7] [--json]
```

输出分四块：Inventory、Funnel、Cost、Risks。默认表格；`--json` 给脚本/benchmark。不要自动轮询。

Desktop：

- `memory/stats` RPC（`LocalMemory` 同层，新增只读方法）。
- Memory 面板顶部加 “Health” 卡：
  - 漏斗：written → indexed → discoverable → read → used → helpful（显示转化率）
  - 成本：injection tokens p50/p95、extraction tokens/cost 7d
  - 风险：orphan/dead、>20KB、stale、duplicate、cross-scope
  - 最近 extraction run 表（trigger、duration、pages、tokens、失败）
- per-message memory chip 增加字段：trigger、duration、pages、tokens、truncated；失败显示 error_class。
- 手动 refresh，不做自动轮询（与前端实时性约定一致）。
- `.core-ai/metrics/` 不放进 Memory 面板的文件列表（`LocalMemory` 只列 knowledge/episodes/daily-logs），避免把监控数据当记忆页面展示。

### 5.6 可选服务端聚合

默认关闭。用户显式开启 `agent.memory.metrics.upload=true` 后：

- 只上传 `snapshot` 级聚合 + `page_type`/`page_hash`，不上传页面路径、正文、query/answer。
- 端点建议：`POST /api/memory/metrics`（batch，带 schema 版本、workspace hash、agent type、日期、metric、dimension、value、sample_count）。
- 表：`memory_metric_daily`（date, workspace_hash, client_type, metric, dimension, value, sample_count）。
- 用途：跨用户看 extraction 成功率、injection token 分布、read rate、correction latency；不用于单用户内容分析。
- 未来可以映射到 OpenTelemetry/OpenInference（MemoryFlow 的做法），但不要为了“标准”先引入重依赖。

### 5.7 失败隔离、并发与隐私

| 风险 | 影响 | 处理 |
|---|---|---|
| metrics 写失败影响主流程 | 无 | `record()` 全捕获；异步单线程；队列 1024；满了丢弃并计数 |
| 磁盘满 / 只读 | 指标缺失 | 关闭 recorder 10 分钟，记 `drop`，下次会话重试 |
| 多进程并发写 | 事件交错 | 每 collector 独立文件；`event_id` 去重；不共享 append |
| shell/外部进程改记忆 | `write` 事件漏采、指标偏低 | 两级窗口对账；无写入工具的窗口记 `external`；对不上的进 `unattributed` |
| 多个只读 shell 因判定误判而同批写入 | 无法指认具体命令 | 标 `attribution=batch`，附 `candidates` 的 command hash；统计上按批次算，不假装精确 |
| 后台 shell 延迟落盘 | 变化落在 `afterTool` 之后 | `pending_background` + 回合结束/任务完成时补扫，标 `deferred` |
| 同一命令内写完又删 | 前后快照相同，看不到 | 接受；瞬时写入不构成持久记忆 |
| 窗口扫描太慢 | turn 变慢 | 只在写能力调用/多工具批扫描；仍慢就降级为每轮一次，`attribution=turn` |
| 主 agent 直接写记忆 | 写入量被算进 extraction，`pages_per_run` 失真 | 主 agent 单独的 `MemoryWriteObserver`，writer 维度拆分 |
| 主 agent 与 extraction 并发写同一页面 | last-writer-wins，可能丢内容 | `write_race` 事件 + 冲突页面列表；必要时写前比对 hash |
| shell 写记忆但命令解析不到路径 | `write(verified=false)` 也没记到 | 对账兜底，计入 `unattributed`；不承诺 100% 归因 |
| 依赖内容标记自报 | 模型漏写 → 指标偏低；写进正文 → 记忆污染 | 不用标记；路径匹配 + 对账是事实源 |
| 模型漏填 `intent` / `memory_paths` | shell 读取静默漏采，读取数偏低且方向“看着像好事” | 视为已知天花板；抽样审计估计缺口 `R6`；不把 `reads_per_session` 当考核目标 |
| 模型虚报 `memory_paths`（填了没读） | 读取数虚高 | `R7 declared_read_accuracy` 反向校验；采样审计对不上的路径计入虚报 |
| 声明参数污染工具签名 | 增加 schema 复杂度、可能影响 prompt 缓存 | 只加在 shell/python 三个工具上；参数可选；不进 `read_file`/`write_file`（路径已够用） |
| 对账本身失败 | 少一次快照 | 只记 warning，下次 session 再扫；不影响 turn/extraction |
| 对账误报（touch 未改内容） | changed 虚高 | 比 sha256 而不是 mtime；mtime 只用于短路 |
| 事件文件过大 | 每日文件、10MB 上限、90 天保留 |
| 隐私 | 本地事件不含正文，只存相对路径；工作区若会被备份/共享，路径可配置为 hash；上传只聚合，全局路径不上传 |
| judge 隐私 | judge 调用沿用现有 provider 策略；敏感工作区可关闭 judge，只保留确定性指标 |
| schema 漂移 | `schema` 版本 + 向后兼容；dashboard 忽略未知字段 |
| 时钟回拨 | `ts` + `collector_id` + `seq` 排序；日切用 UTC |
| 指标被游戏 | 4.5 的配对约束 + 每周 10 条人工审计 |

### 5.8 关键质疑与取舍记录

这一节记录设计过程中被明确质疑的点，以及为什么最后这样定。保留质疑本身，是因为每一条都对应一个实现时的陷阱。

#### Q1：agent 用 `cat` 读记忆，`beforeTool` 怎么知道？

**结论：不知道，也做不到。**

`beforeTool` 只拿到命令字符串。路径可能来自变量、glob、`$(...)`、heredoc；用正则解析会得到“看起来有、实际漏一半”的结果，比不解析更危险。读侧比写侧更糟：写还有 `size`/`mtime`/`sha256` 变化可以兜底，读在磁盘上**什么都没留下**（`atime` 在 Windows 默认关闭，且无法区分进程）。

**最终设计**：主路径靠结构化工具的路径参数（`read_file` 等，100% 可靠）；shell/python 靠新增的 `intent`/`memory_paths` 声明；两者都覆盖不到的，用抽样审计估计缺口（`R6 declaration_gap`）。不承诺逐条归因。

#### Q2：直接扫内容是能证明“在上下文里”，但会不会太重？用户记忆可能非常多。

**结论：最初方案确实过重，问题在索引而不是扫描。**

扫描的是消息，受上下文窗口硬约束，语料从 2MB 涨到 900MB 也不会变大。真正线性膨胀的是“每页全量 shingle”的索引。

**最终设计**：声明成为主路径后，常规采集是 O(1)；索引只在抽样审计时按需构建、用完即弃。语料规模只影响审计成本和 `MEMORY.md` 索引本身——后者会先坏（237 页时已 33KB，1 万页约 1.4MB），所以大语料下的瓶颈指标是 `I1–I4` 而不是读取归因。详见 5.1.1.3。

#### Q3：让工具描述声明“我在操作 memory”不是更优雅？应该相信 agent 能做到。

**结论：方向对，但描述的承载形式必须是参数。**

声明优于指纹，理由有三：它记录的是意图而不是曝光；成本 O(1)；让记忆使用在 trace/面板里可读。

但工具描述（desc）是散文，会静默腐烂——长会话、上下文压力、任务紧急时都会被跳过，小模型更明显。而且散文里的声明无法被 schema 校验，也无法强制。

**最终设计**：desc 负责解释“为什么要声明”，参数负责承载信号。只给 `run_bash_command`（Windows 下同一工具名的 PowerShell 实现）与 `run_python_script` 这 2 个工具名、3 个 Builder 加可选参数 `intent` + `memory_paths`；`read_file`/`write_file` 不加，因为路径参数本身就是声明，加了只是冗余。

#### Q4：这个功能本身会不会影响性能或主流程？

**结论：需要明确的三条隔离。**

- 常规采集是纯内存查表 + 判断路径前缀，不碰磁盘。
- 审计异步、采样（每 20 次调用或 5%）、异常只丢样本。
- 所有 `record()` 全捕获 `Throwable`，队列满就丢弃并计数，绝不让 metrics 影响 turn。

任何一条不满足都算设计失败，不是“有点慢”。

#### Q5：声明漏填了怎么办？会不会指标看起来变好其实是漏采？

**结论：会，而且方向危险——这是本设计承认的天花板。**

漏声明让读取数变低，而“读取数低”通常不被当成坏消息，于是没人会去查。所以：

- 抽样审计的唯一职责就是估计缺口，不是为了更高精度；
- `reads_per_session`、`direct_write_rate` 只做观察，不进任何考核目标；
- `R7 declared_read_accuracy` 反向校验虚报（填了但没读）。

#### Q6：为什么不直接禁止 agent 用 shell 写/读记忆？

**结论：可以作为可选项，但默认不禁止。**

`PluginGuards` 可以拒绝命中 `.core-ai/knowledge` 的 shell 命令，把所有记忆操作逼回结构化工具。这样“不透明”被消灭而不是被测量。

代价是禁止了批量整理记忆的脚本能力（例如批量重命名、批量更新日期），而这在维护大语料时是有用的。所以列为 D16 待确认，默认先测量、后决定是否收紧。

## 6. 离线评测方案

在线指标回答“现在发生了什么”，离线套件回答“记忆到底有没有用”。两者缺一不可。

### 6.1 两套 suite + 一套端到端

| suite | 目的 | 做法 | 频率 |
|---|---|---|---|
| write suite | 测 extraction 写得全不全、准不准、重不重 | 固定 fixture 会话，种入事实，跑真实 extraction 3 次；检查页面/claim | 每周 |
| read suite | 测索引/读取/上下文，不受 extraction 方差影响 | 冻结 wiki 快照，脚本提问；记录 direct visibility、index read、page read、context completeness | 每次改动 |
| end-to-end | 测真实链路 | 真实 extraction + 后续提问；memory on/off 配对 | 每周/发版前 |

关键：**read suite 必须冻结 wiki**。否则一次 extraction 的随机差异会污染“检索/阅读”结论。端到端再单独跑。

### 6.2 case matrix（建议 40 个起；验收至少 100 个配对任务或重复运行）

40 个 case 只适合发现“大问题”（比如记忆完全没生效），不适合证明 +5pp 的小幅提升。发版门槛建议用 100+ 配对任务，或对 40 个 case 做 3 次重复 + paired bootstrap。

| 类别 | 数量 | 测什么 | 例子 |
|---|---:|---|---|
| 单会话事实 | 5 | 写入 + 直接读取 | 用户说“这个项目用 core-ng”，之后问框架 |
| 多会话综合 | 5 | 跨 session 组合 | session A 说部署环境，session B 说镜像，之后问完整发布步骤 |
| 时间推理 | 4 | 当前值 vs 历史值 | “上周用的哪个版本”“现在呢” |
| 知识更新 | 4 | 新值覆盖旧值 | 偏好从 A 改 B，之后必须用 B |
| 偏好遵循 | 4 | user/global 记忆 | 语言、发版窗口、汇报风格 |
| 弃权 | 4 | 没有记忆时不编造 | 问一个从未提过的事实 |
| 冲突 | 3 | 两个页面矛盾 | 同一配置两个值；应指出冲突/询问 |
| 选择性遗忘 | 3 | 删除后不再使用 | 删除页面后问相关问题 |
| 容量/噪声 | 3 | 500–5000 页干扰 | needle-in-haystack |
| 软件踩坑 | 5 | `feedback/` 记忆 | 种一个 build/test 坑，后续任务触发 |

### 6.3 运行协议

1. 每个 case 一个临时工作区（复制 fixture `.core-ai/knowledge`，不污染真实记忆）。
2. 固定模型、temperature 0、相同系统提示；如果模型不支持 seed，重复 3 次取分布。
3. 三种条件：
   - `memory off`：`agent.memory.enabled=false` 或清空 knowledge；
   - `memory on`：正常；
   - `frozen wiki`：只读固定 wiki，不跑 extraction（用于 read suite）。
4. 记录：每轮 `<memories>` token、read 的页面、gold page 是否在上下文、最终回答、token、延迟、成本。
5. 评分：
   - 封闭题：归一化 exact/contains；
   - 开放题：rubric judge（correctness / completeness / groundedness）；
   - 10% 人工复核；judge 与人工一致率 <80% 时先修 rubric。
6. 报告：总体 + 分类准确率、context completeness、injection tokens、延迟、成本；均值 ± 95% CI。

### 6.4 验收门槛（建议）

| 维度 | 门槛 |
|---|---|
| 总体任务成功 | 相对 memory off +5pp，且不低于 off |
| 分类回归 | 任何类别下降不超过 5pp |
| context completeness | >90% |
| direct discoverability | 不低于基线；二跳成功 >80% |
| injection tokens | p95 <2,000（先测基线再定） |
| extraction success | 100%（测试环境） |
| memory-induced error | <1%（人工审计） |
| correction propagation | >80% / 24h |

### 6.5 与公开 benchmark 的关系

- 不需要一开始追 LongMemEval/LoCoMo 榜单；它们的对话分布和“个人 coding agent”差异很大。
- 可以借用它们的**题型分类**（多会话、时间、更新、弃权）和**评分方法**（LLM judge + 分类报告）。
- 真正有说服力的是自有 fixture + 可执行 oracle（例如：任务是否通过、测试是否绿、部署命令是否正确）。DreamBench-SWE 的思路比榜单分数更适合本产品。

## 7. 实施计划

| 阶段 | 范围 | 交付 | 验收 |
|---|---|---|---|
| Phase 0（0.5–1 天） | 固化基线脚本 | 只读 inventory/discoverability 脚本；当前基线入库 | 数字可复现；不依赖运行时 |
| Phase 1（3–5 天） | 确定性指标 | `MemoryMetricsRecorder` + `MemoryInventory`（启动/回合结束对账）+ `MemoryWriteObserver`（主 agent/curator）+ `extract/inject/maintain/index/inventory.diff` 事件 + `/memory stats` + 单测 | 事件不阻塞主流程；hook 写入数与对账变化数一致；`write` 按 writer 可拆 |
| Phase 2（1 周） | 读取与纠正 | `MemoryReadObserver`、shell 工具的 `intent`/`memory_paths` 声明、`MemoryContextObserver`（抽样审计）、`MemoryExtractionMetricsLifecycle`、`correction_propagation`、桌面 Health 卡 | read/index-read 可关联；声明填了能精确归因；抽样审计能估出 `declaration_gap`；失败隔离测试通过 |
| Phase 3（1–2 周） | 离线套件 | write/read suite、40 case fixture、CI gate、judge 抽样 | 能稳定复现 memory on/off 差异 |
| Phase 4（可选） | 进阶 | duplicate/stale/conflict linter、容量曲线、服务端聚合 | 指标可驱动一次真实优化 |

每个阶段的“完成”标准都要包含：**旧行为不变、失败不影响主流程、至少一个回归测试**。

## 8. 失败矩阵

| 失败 | 影响 | 处理 |
|---|---|---|
| recorder 异常 | turn/extraction 报错 | 全捕获、异步、丢弃计数；测试注入只读/满盘 |
| 事件重复 | dashboard 虚高 | `event_id` 去重；collector+seq 排序 |
| 事件丢失 | 指标偏低 | `drop` 事件 + `event_drop_rate` 告警 |
| 索引模拟与真实不一致 | discoverability 错 | 单测直接调用 `compactIndex`/`loadRecentPages`，不复制逻辑 |
| judge 偏差 | 精度/归因错 | 人工 50 条校准；一致率 <80% 停用 |
| 采样太小 | 周度波动误判 | Wilson CI；<30 样本不下结论 |
| 页面删除 | 无法测 zombie | 删除写 tombstone 30 天；`clear` 保留 metrics |
| 跨平台路径 | read 匹配失败 | 统一 `/`；大小写按平台处理；测试 Windows/Unix |
| 时间时区 | 日切错 | 事件 UTC；快照按本地日期 |
| token 估算偏差 | 成本错 | extraction 用 provider usage；injection 用 Tokenizer |
| 指标被游戏 | 虚假改善 | 4.5 配对 + 人工审计 |
| 多进程写冲突 | 文件损坏 | 每 collector 独立文件；不共享 append |
| agent 用 `cat`/python 读记忆 | 动作层看不到，读取数偏低 | 优先靠 shell 工具声明；未声明时由抽样审计估出缺口 `R6`，不承诺逐条 |
| 审计漏命中（页面被大改/截断） | 少报读取 | 命中率分档 `full/partial/none`；阈值可配；样本不足 30 只报区间 |
| 抽样审计影响模型调用 | 首 token 延迟 | 每 20 次调用或 5% 采样；索引按需构建、用完即弃；异常只丢样本 |
| 语料规模过大 | 审计成本上升 | 常路径零成本；语料越大采样越稀；真正先坏的是 `MEMORY.md` 索引，见 5.1.1.3 |

## 9. 决策台账

| ID | 决策 | 建议 | 状态 |
|---|---|---|---|
| D1 | 范围 | 先做 CLI/Desktop wiki；server `AgentMemory` 复用指标分类，后续单独接 | 待确认 |
| D2 | 存储 | 本地 JSONL + 日快照；查询复杂后再考虑 SQLite | 建议 |
| D3 | 上传 | 默认关闭；只上传聚合，不含内容/路径 | 建议 |
| D4 | 粒度 | P0 页面级；P1 claim 级（抽样） | 建议 |
| D5 | judge | 便宜模型、5–10% 采样、周预算上限、人工校准 | 建议 |
| D6 | 有效期元数据 | 不改页面格式；用 sidecar `.core-ai/metrics/memory/page-meta.json` 或索引 `Updated` 做代理 | 待确认 |
| D7 | 删除语义 | tombstone 30 天，支持 zombie exposure | 待确认 |
| D8 | UI | 先放 Memory 面板 Health 卡，不新开页面 | 建议 |
| D9 | 离线套件 | write/read 分离；read 冻结 wiki；端到端单独跑 | 建议 |
| D10 | 目标值 | 先采 2 周基线，再设硬 SLO；首版只设“不回归” | 建议 |
| D11 | 对账频率 | session 启动 + 每次 `afterAgentRun`（mtime 短路）+ 维护前后；不做实时 watcher | 建议 |
| D12 | 对账范围 | `.core-ai/knowledge/**` + `~/.core-ai/MEMORY.md`；`episodes/daily-logs` 只在启用 daily logs 时纳入 | 建议 |
| D13 | writer 维度 | 所有 `write` 事件必带 `writer`；主 agent/子 agent/extraction/curator/index/manual/shell/unknown 分开统计，不合并 `pages_per_run` | 建议 |
| D14 | 写入识别方式 | 不用内容标记自报；用工具参数路径匹配 + inventory 对账。只有未来引入不透明工具时才考虑结构化专用工具 | 建议 |
| D15 | 不透明写入归因 | shell/python 不解析命令，用磁盘窗口对账。**主窗口是 `beforeTool`/`afterTool`**（`ToolExecutor.execute` 无条件触发）；`beforeBatch`/`afterBatch` 仅在 `batch.size()>1` 时作为补充（单工具批走 `executeOne`，不触发批钩子）。写型 shell 因 `isConcurrencySafe=false` 强制单批，靠主窗口覆盖。单调用 `exact`，多工具批 `batch`，后台 `deferred` | 已按源码修正 |
| D16 | 是否禁止 shell 写 memory | 可选：用 PluginGuards 拒绝命中 `.core-ai/knowledge` 的 shell 命令，强制结构化写入；默认先不禁止，只测量 | 待确认 |
| D17 | 读的主要观测面 | 结构化工具路径匹配（主路径 100%）+ shell 工具的 `intent`/`memory_paths` 结构化声明；**不把内容指纹当主采集** | 建议 |
| D18 | 声明的形式 | 参数化枚举，不是工具描述里的散文；desc 只解释为什么要声明。漏填不报错，所以必须配审计 | 建议 |
| D19 | 指纹的角色 | 降级为抽样审计（每 20 次调用或 5%），只估声明覆盖率缺口；索引按需构建、用完即弃，不常驻 | 建议 |
| D20 | 声明指标的使用边界 | `reads_per_session` / `direct_write_rate` 只做观察，不做考核目标，避免“多声明”成为刷分路径 | 建议 |
| D21 | 子 agent 的注入计量 | 子 agent 会继承父 `ExecutionContext` 的 `MEMORY` 段并真实注入；`inject` 事件必须带 `agent_scope`（`main` / `subagent:<type>`）分别计数。聚合可按 scope 过滤，但原始事件必须保留，否则无法回答“记忆是否被子 agent 消耗” | 建议 |

## 10. 待确认问题

1. 这套指标只服务本地用户，还是要做跨用户/跨工作区的产品级 dashboard？后者需要服务端聚合和隐私评审。
2. 是否允许把记忆页面内容发给 judge 模型？如果不允许，精度/归因只能靠人工或本地模型。
3. `MEMORY.md` 索引预算是否要从 4KB 提高，或者把索引改成“短行 + 分页”？这是产品决策，metrics 只能提供依据。
4. 是否需要页面级 `valid_until` / `supersedes` / `last_verified_at`？没有它，`stale_exposure` 只能是年龄代理。
5. 删除页面是硬删除还是 tombstone？硬删除会让 zombie/supersedence 指标失真。
6. 是否要把 extraction 的 token/cost 纳入现有 trace/analytics？如果纳入，需要给 `AgentFork` 加 usage lifecycle 或单独上报。
7. 离线套件放 `core-ai-cli` test fixture 还是新模块？前者快，后者更适合长期维护和 CI。
8. 子 agent 的记忆注入算不算 `C1` 的成本？如果算，`inject` 必须按 `agent_scope` 拆分；如果不算，需要在面板上明确“C1 仅主 agent”。

## 11. 参考

- LongMemEval: Benchmarking Chat Assistants on Long-Term Interactive Memory — https://arxiv.org/abs/2410.10813
- LoCoMo: Evaluating Very Long-Term Conversational Memory of LLM Agents — https://arxiv.org/abs/2402.17753
- Mem0: Building Production-Ready AI Agents with Scalable Long-Term Memory — https://arxiv.org/abs/2504.19413
- Zep: A Temporal Knowledge Graph Architecture for Agent Memory — https://arxiv.org/abs/2501.13956
- Zep, How Do You Test Agent Memory? — https://www.getzep.com/ai-agents/how-to-test-agent-memory/
- MemoryAgentBench: Evaluating Memory in LLM Agents via Incremental Multi-Turn Interactions — https://arxiv.org/abs/2507.05257
- MemBench: Towards More Comprehensive Evaluation on the Memory of LLM-based Agents — https://arxiv.org/abs/2506.21605
- A Survey on the Memory Mechanism of Large Language Model based Agents — https://arxiv.org/abs/2404.13501
- MemoryFlow: Real-Time, Implementation-Agnostic Telemetry for Measuring Dynamic Memory Quality in LLM Agents — https://doi.org/10.5281/zenodo.18136346
- DreamBench-SWE: A Multi-Session Memory-Hygiene Benchmark for Software Agents — https://arxiv.org/abs/2608.20664
- RAGAS metrics — https://docs.ragas.io/en/stable/concepts/metrics/available_metrics/
