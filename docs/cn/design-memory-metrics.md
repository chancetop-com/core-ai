# LLM Wiki Memory 指标体系与采集系统技术设计

- 文档版本：v1.1（2026-12-04 全文自评修正，见 13.4）
- 日期：2026-12-04
- 状态：Tech Design（已自评，待架构确认；尚未落地代码）
- 输入依据：`docs/cn/analysis-memory-metrics.md`
- 适用模块：`core-ai`、`core-ai-cli`、`core-ai-desktop`（`core-ai-server` 仅保留可选聚合上报契约，不在 Phase 0–3 实施范围内）

---

## 0. 摘要、目标与非目标

### 0.1 一句话架构摘要

本设计为 CLI / Desktop 共用的 Markdown Wiki 记忆系统（`.core-ai/knowledge/**`、`MEMORY.md`、全局 `~/.core-ai/MEMORY.md`）提供一套**本地优先、零内容出域、常路径 O(1)、故障全隔离**的指标采集与分析子系统：

- **写侧**：结构化文件工具（`write_file`/`edit_file`/`hash_edit_file`）与进程内写入（`MemoryIndexMaintainer`/`SaveUserMemoryTool`/`LocalMemory`）为精确动作源；不透明工具（`run_bash_command`/`run_python_script`）与外部改动通过**窗口对账**（单工具窗口 + 多工具并发批次窗口 + 回合结束兜底）以磁盘 `(size, mtime, sha256)` 为最终事实源；所有 `write` 事件强制携带 `writer` 维度。
- **读侧**：结构化读工具（`read_file`/`hash_read_file`）路径参数为主观测面（100% 确定性）；`run_bash_command`（含 Windows PowerShell 实现）与 `run_python_script` 增加可选结构化参数 `intent` + `memory_paths` 采集显式意图；内容指纹降级为 `beforeModel` **抽样审计**（每 20 次调用或 5% 随机），索引按需构建、用完即弃，仅用于估计声明覆盖率缺口（`R6`）与声明真实性（`R7`）。
- **注入与维护侧**：在 `MdMemoryProvider` 加载、索引重建与 curator 维护边界直接采集精确字节、Tokenizer 计数、截断与段预算分布。
- **存储与展示**：事件按 `collector_id` 隔离追加写入本地 JSONL（`.core-ai/metrics/memory/`），由 `MemoryStatsService` 聚合输出至 `/memory stats` 与桌面 `memory/stats` RPC（Health 卡）。

### 0.2 目标（Goals）

1. **全漏斗可观测**：覆盖「写入（W1–W16）→ 索引可见（I1–I8）→ 读取（R1–R8）→ 上下文（C1–C8）→ 使用效果（U1–U9）→ 健康成本（H1–H5）」全链路，沿用分析文档全部指标编号，不重新编号。
2. **严格对齐 D1–D21**：落地分析文档第 9 节全部决策，并基于源码核实修正实现细节（见 0.4）。
3. **常路径 O(1)、按需付费**：默认采集路径（结构化路径匹配 + 声明字段读取）不扫描语料、不常驻倒排索引、不增加同步磁盘写；抽样审计按采样率付费。
4. **绝对失败隔离**：metrics 任一组件异常、队列满、磁盘满、只读目录或解析失败，均不得阻断、延迟或污染主 turn、extraction、maintenance 与模型调用。
5. **本地优先与隐私边界**：原始事件仅留本地工作区且不含记忆正文与用户对话原文；服务端聚合上报默认关闭。

### 0.3 非目标（Non-Goals）

1. **不做文件系统实时监听（`WatchService` / `inotify`）**：无法归因 writer、跨平台事件丢失风险高、与边界采样架构冲突（对齐 D11）。
2. **不解析 Shell / Python 命令字符串提取路径**：命令含变量、glob、管道、脚本文件，正则必然静默漏采（对齐 D15、Q1）。
3. **不向记忆正文写入固定标记来自报**：污染 `<memories>` 与 git diff，且工具描述会被 `AgentFork` 泄漏给 extraction/curator（对齐 D14）。
4. **不将内容指纹作为逐条 `read` 采集源**：指纹只证明曝光而非检索意图，且常驻索引随语料线性膨胀（对齐 D17、D19）。
5. **不改造 `core-ai-server` 的 `AgentMemory` 存储与实验框架**：仅保证指标分类一致，服务端聚合端点放 Phase 4 可选实施（对齐 D1、D3）。
6. **不默认禁止 Shell 写记忆**：D16 保持“默认测量、不强制拦截”，仅预留 `PluginGuards` 扩展点。
7. **不修改记忆页面 Markdown 格式**：有效期/验证时间等元数据采用 sidecar 或索引 `Updated` 代理（对齐 D6）。

### 0.4 已核实事实 vs 设计假设

为避免纸面设计与现有运行时脱节，本文严格区分**已核实源码事实**与**设计假设**。下列核实结果直接修正了分析文档中的若干实现细节：

#### 已核实事实（带源码位置）

| 编号 | 核实结论 | 源码引用 | 对设计的影响 |
|---|---|---|---|
| F1 | `ToolOrchestration.executeBatch` 在 `batch.size() == 1` 时直接走 `executeOne`，**不会调用 `beforeBatch` / `afterBatch`**；仅 `batch.size() > 1` 时触发 `beforeBatch` / `afterBatch` | `core-ai/src/main/java/ai/core/tool/ToolOrchestration.java:110-135, 214-230` | **关键修正**：窗口对账不能只挂 `beforeBatch/afterBatch`，必须同时支持单工具 `beforeTool/afterTool` 窗口与多工具 `beforeBatch/afterBatch` 窗口（见第 6 节） |
| F2 | `ShellCommandTool` 与 `PowershellCommandTool` 仅在命令为只读时 `isConcurrencySafe=true`；写命令返回 `false`，`ToolOrchestration.partition` 会将 `group` 置 `null` 使其单独成批；`PythonScriptTool` 未覆写 `concurrencyGroup`（保持独批） | `ShellCommandTool.java:403-412, 423`；`PowershellCommandTool.java:205-214, 226`；`ToolOrchestration.java:89-91`；`PythonScriptTool.java:311-323` | 大多数写型 Shell / Python 调用天然是单工具批（`attribution=exact`）；只有通过只读检查的并发 Shell 才会进入 `batch.size() > 1` 批次（若只读检查误判，仍由多工具批次窗口兜住） |
| F3 | **`PowershellCommandTool.TOOL_NAME` 等于 `ShellCommandTool.TOOL_NAME`（`"run_bash_command"`）**，并非 `"run_powershell"`；但其 `PowershellBuilder.build()` 独立构建参数列表 | `PowershellCommandTool.java:16, 223-237`；`ShellCommandTool.java:38, 420-439` | 观测器工具名匹配只需 `"run_bash_command"` 与 `"run_python_script"`；但声明参数 `intent`/`memory_paths` 必须在 **3 个 Builder** 中同时注册 |
| F4 | `CliAgent.constructPromptSection` 在单次 `CliAgent.of()` 中被调用 **两次**：一次在 `configureSystemPrompt`（103 行，供主 agent 的 `AgentBuilder.systemPromptSections`），一次在 `configureExecutionContext`（130→206 行，供 `ExecutionContext.promptSections` 被子 agent 继承）。两处各自新建 `MdMemoryProvider` 并调用 `load()` | `CliAgent.java:103, 130, 206, 406-429`；`SubagentAgentFactory.java:73-77`；`Agent.java:487` | **修正**：当前 `MemorySystemPrompt.inject()` 是纯函数（`MemorySystemPrompt.java:54-57`），**不存在既有双倍计数**；真实成本是启动时重复 `load()`（两次磁盘读、两份快照，主 agent 与子 agent 可能看到不同内容）。去重方案（复用同一 `List<PromptInject>`）仍然正确，但事件必须在 `constructPromptSection` 内只发一次，不能在 `inject()` 内发——否则每个子 agent 构建时都会重复计数 |
| F5 | `ReadFileTool`、`HashReadFileTool`、`WriteFileTool`、`EditFileTool` 在文件不存在/编辑不匹配/IO 异常时返回 `ToolCallResult.completed("Error: ...")`，即 `result.isFailed() == false` | `ReadFileTool.java:98-101, 183-196`；`HashReadFileTool.java:59-62, 70-74`；`WriteFileTool.java:85-89, 98-139`；`EditFileTool.java:70-74, 107-137` | 读写观测器不能仅看 `result.isFailed()`；写侧以 `afterTool` 磁盘 stat/hash 变化为准，读侧同时检查 `!resultText.startsWith("Error:")` |
| F6 | `HashEditFileTool` 的参数结构是顶层 `edits` 数组，每项含 `path`、可选 `delete`、`move`，而非单一顶层 `path`；现有 `MemoryExtractionObserver.fileArgument` 只读顶层 `file_path`/`path` | `HashEditFileTool.java:49-58`；`MemoryExtractionObserver.java:68-71` | 新的路径提取器需解析 `edits[*].path` 与 `edits[*].move` 及 `edits[*].delete=true` |
| F7 | `AgentFork.forkConfigOnly` 只挂载 `SubAgentLogLifecycle` 与 `PluginGuards`，不复制主 agent 的 lifecycles，但复用 `source.getToolCalls()` | `AgentFork.java:25-41` | 主 agent 的 observer 不会泄漏到 extraction/curator fork；但修改共享工具描述会影响 fork（进一步验证 D14） |
| F8 | Profile 子 agent 通过 `SubagentAgentFactory.buildFromProfile` 显式继承父 `context.getLifecycle()`；`ExecutionContext` 提供 `getParentCallId()`、`getTaskName()`、`isSubagent()` | `SubagentAgentFactory.java:68`；`ExecutionContext.java:51-53, 130-144` | 主 agent 挂的 `MemoryWriteObserver`/`MemoryReadObserver` 会收到子 agent 的工具回调，必须通过 `parentCallId != null || isSubagent()` 归因到 `subagent:<type>` |
| F9 | `AgentAssembler.configureToolCallPruning` 用 `addFirst` 将 `ToolCallPruningLifecycle` 放到 lifecycle 列表头部；`AgentBuilder.configureCompression` 追加 `CompressionLifecycle`；`ModelGateway.aroundLLM` 依次执行 `beforeModel` 后进入 `callWithContextRecovery`（可能在 `onModelError` 后改写 `request.messages` 并重试 `callLLM`） | `AgentAssembler.java:140-145`；`AgentBuilder.java:423-430`；`ModelGateway.java:49-90, 110-120`；`ToolCallPruningLifecycle.java:26-36` | 审计观测器挂在 lifecycle 尾部可在常规路径看到 pruning 后的消息；若要覆盖 `onModelError` 重试，需在 `ModelGateway.callLLM` 紧邻 `func.apply(request)` 前触发或仅按首次 `beforeModel` 采样（见第 7 节权衡） |
| F10 | `HashLine.xxHash32(byte[] data, int seed)` 为 **package-private**（包 `ai.core.tool.tools`） | `HashLine.java:104` | 在 `core-ai-cli` 复用需将其提升为 `public static` |
| F11 | `ToolCallParameters.ParamSpec` 无 `itemType(Class<?>)` 方法，但 `ToolCallParameter` 与 `JsonSchemaUtil` 已完整支持 `itemType` 生成 JSON Schema `array` + `items.type` | `ToolCallParameters.java:58-132`；`ToolCallParameter.java:55, 116, 182`；`JsonSchemaUtil.java:215-225` | 只需在 `ParamSpec` 增补 `itemType(Class<?>)` 并透传即可支持 `memory_paths: string[]` |
| F12 | `Usage` 已含 `promptTokens`、`completionTokens`、`promptTokensDetails.cachedTokens`；`LLMModelContextRegistry.getInstance().estimateCostUsd(model, in, out, cached)` 已内置模型单价估算 | `Usage.java:9-19, 50-68, 124-127`；`LLMModelContextRegistry.java:285-290` | `MemoryExtractionMetricsLifecycle` 可直接复用现有成本估算，无需维护第二套价格表 |
| F13 | core-ng Jackson 规则下 Java `record` 会序列化为 `{}`，`MemoryActivityJson` 采用显式 `ObjectNode` 构造 JSON | `MemoryActivityJson.java:9-37` | 事件序列化与 RPC 响应均采用显式 `ObjectNode` / 手工序列化器或符合 core-ng 约束的 DTO，不直接序列化 Java `record` |
| F14 | `LocalMemory.list` 仅扫描 `ROOTS = ["knowledge", "episodes", "daily-logs"]` 及全局 `MEMORY.md`；Desktop Memory 面板位于 `core-ai-desktop/src/renderer/app.ts:7585-7640`，通过 `call('memory/list' \| 'memory/maintain', ...)` 调用 `AppServerEngine`（`AppServerEngine.java:221-224, 279-282`） | `LocalMemory.java:34, 48-51`；`AppServerEngine.java:221-224, 279-282`；`core-ai-desktop/src/renderer/app.ts:7585-7640` | `.core-ai/metrics/` 天然不会出现在 Memory 面板文件列表中；新增 `memory/stats` RPC 与现有模式完全一致 |
| F15 | `Tokenizer.tokenCount(String)` 基于 jtokkit `CL100K_BASE`，线程安全（`ConcurrentHashMap` 缓存） | `Tokenizer.java:15, 21, 40-49` | `inject` 与 `read` 的 token 统计可直接复用 `Tokenizer.tokenCount`，口径与 `MessageTokenCounterUtil` 同源 |
| F16 | `MemoryTriggerService` 是进程级单 workspace 单例（`getInstance(Path)`），内部持有单线程守护调度器 `memory-trigger`；`clearKnowledge()` 删除 `.core-ai/knowledge`、`.core-ai/MEMORY.md`、`.core-ai/memory`，不触碰 `.core-ai/metrics` | `MemoryTriggerService.java:48, 59-68, 107-113, 147-160` | `MemoryMetricsRecorder.getInstance(workspace)` 可采用同一单例风格，且 `clearKnowledge()` 天然保留历史指标 |
| F17 | `BackgroundTaskManager` 负责本地后台命令执行（`ShellCommandTool.java:370`），并在终态回调 `publishTerminal`；`ToolCallAsyncTaskManager` 负责 `ToolCallResult.pending` 异步任务（`PythonScriptTool.java:287`），提供 `addTerminalListener` | `BackgroundTaskManager.java:124-162, 334-356`；`ToolCallAsyncTaskManager.java:98-100`；`ShellCommandTool.java:370-373`；`PythonScriptTool.java:279-290` | 后台命令的 `deferred` 对账可挂接任务终态通知与下一批次/回合边界补扫 |

#### 设计假设（Assumptions）

| 编号 | 假设内容 | 风险与校验方式 |
|---|---|---|
| A1 | 单工作区常规 wiki 规模在 50–2,000 页之间，单页平均 5–20KB；10,000 页以上视为大语料边界场景 | 第 7 节与第 9 节针对 10,000 页给出退化与采样自适应策略，第 11 节以合成 10,000 页语料验证 |
| A2 | 主流 LLM（Claude / GPT / Gemini）对工具 schema 中新增的 2 个可选字段（`intent`、`memory_paths`）在非 memory 场景能自然省略，不显著破坏调用格式 | Phase 2 离线回归套件验证工具调用格式错误率变化 < 0.1% |
| A3 | CLI 进程短生命周期场景（headless 单次 prompt）在退出前会经过 `afterAgentRun` 或 JVM shutdown hook，有 ≤500ms 窗口刷新异步事件队列 | 第 3 节 `MemoryMetricsRecorder.flush(Duration)` 在 `afterAgentRun` 尾部与 shutdown hook 均注册非阻塞限时 flush |
| A4 | 同一工作区可能存在 2–4 个并发进程（例如 1 个 Desktop AppServer + 1–2 个终端 CLI），但不会有数十个进程高频并发写 | 每进程独立 `collector_id` 文件，完全无锁追加 |
| A5 | GraalVM native-image 构建（`./gradlew :core-ai-cli:nativeCompile`）如使用反射序列化新 DTO 需补全反射配置，采用 Jackson `ObjectNode` 手动读写可规避反射注册（**待核实**现有 `reflect-config.json` 策略，列入第 13 节） | 设计优先使用 `ObjectNode` / 显式读写，避免新增反射依赖 |

---

## 1. 架构总览

### 1.1 模块分布与依赖方向

遵循现有多模块分层（`core-ai` 不依赖 `core-ai-cli`；`core-ai-cli` 依赖 `core-ai`；`core-ai-desktop` 通过 JSON-RPC 调用 `core-ai-cli` 的 `AppServerEngine`）：

- **`core-ai`（最小改动，仅基础设施）**：
  1. `ToolCallParameters.ParamSpec` 增补 `itemType(Class<?>)`（支持 `string[]` 工具参数 schema）。
  2. `ShellCommandTool`、`PowershellCommandTool`、`PythonScriptTool` 三个工具的 Builder 增补可选参数 `intent`、`memory_paths` 及工具描述声明说明。
  3. `HashLine.xxHash32` 放宽可见性为 `public static`。
  4. `BackgroundTaskManager`（可选增强）暴露只读 `addTerminalListener` 以支持后台 shell 结束时立即触发 `deferred` 补扫（若不改 `core-ai`，可仅靠回合边界 + `TaskStatusEvent` 监听触发，见第 6 节权衡）。
- **`core-ai-cli`（核心实现，新包 `ai.core.cli.memory.metrics`）**：
  - 采集层：`MemoryWriteObserver`、`MemoryReadObserver`、`MemoryContextObserver`、`MemoryExtractionMetricsLifecycle`、`MemoryBatchReconciler`、`MemoryInventory`、`MemoryPathResolver`、`DeclarationExtractor`。
  - 记录与存储层：`MemoryMetricsRecorder`、`MetricsFileWriter`、`MetricsCircuitBreaker`、`MetricsRetentionCleaner`。
  - 聚合与分析层：`MemoryStatsService`、`IndexDiscoverabilityAnalyzer`、`AuditGapEstimator`、`CorrectionTracker`（Phase 2）。
  - 展示接入层：`MemoryCommandHandler`（`/memory stats`）、`LocalMemory` & `AppServerEngine`（`memory/stats`、`memory/audit` RPC）、`MemoryActivityJson`（per-message chip 增强）。
- **`core-ai-desktop`（UI 展示）**：
  - `src/renderer/app.ts` 在 `renderMemoryPanel()` 顶部新增 Health 卡，调用 `memory/stats`（手动刷新，不轮询）；扩展 per-message memory chip 字段渲染。

### 1.2 系统模块图

```mermaid
flowchart TB
    subgraph CoreAI["core-ai 模块（最小改动）"]
        ShellTools["ShellCommandTool / PowershellCommandTool / PythonScriptTool\n(+intent, +memory_paths 可选参数)"]
        Lifecycle["AbstractLifecycle\n(beforeTool/afterTool/beforeBatch/afterBatch/beforeModel/afterModel)"]
        HashUtil["HashLine.xxHash32 (public) & Tokenizer.tokenCount"]
    end

    subgraph Collectors["core-ai-cli: ai.core.cli.memory.metrics（采集层）"]
        W_Obs["MemoryWriteObserver\n(main_agent / subagent / curator)"]
        E_Obs["MemoryExtractionObserver (扩展)\n+ MemoryExtractionMetricsLifecycle"]
        R_Obs["MemoryReadObserver\n(read_file / hash_read_file / 声明)"]
        B_Rec["MemoryBatchReconciler\n(单工具窗口 + 多工具批次窗口 + 后台 deferred)"]
        Inv["MemoryInventory\n(stat 短路 + sha256 事实源)"]
        C_Obs["MemoryContextObserver\n(抽样审计: 按需索引, 用完即弃)"]
        InProc["进程内直采点\n(MdMemoryProvider / MemoryIndexMaintainer /\nMemoryMaintenanceService / LocalMemory / SaveUserMemoryTool)"]
    end

    subgraph Recorder["异步记录与存储层"]
        Rec["MemoryMetricsRecorder\n(单实例/workspace, 队列 1024, 全捕获, 熔断)"]
        JSONL[".core-ai/metrics/memory/\nevents-YYYY-MM-DD-collector.jsonl"]
        Sidecar[".core-ai/metrics/memory/\ninventory.json / snapshot-YYYY-MM-DD.json /\ntombstones.json / page-meta.json"]
    end

    subgraph Aggregation["聚合与展示层"]
        Stats["MemoryStatsService\n(60s 缓存, 事件归并 + 静态模拟)"]
        CLI["/memory stats [--days N] [--json]"]
        RPC["AppServerEngine: memory/stats & memory/audit"]
        Desktop["core-ai-desktop: Memory Health 卡 & Chip"]
        Upload["Optional Uploader (Phase 4, 默认关闭)"]
    end

    ShellTools --> R_Obs
    ShellTools --> B_Rec
    Lifecycle --> W_Obs
    Lifecycle --> E_Obs
    Lifecycle --> R_Obs
    Lifecycle --> B_Rec
    Lifecycle --> C_Obs
    HashUtil --> C_Obs
    HashUtil --> InProc

    B_Rec --> Inv
    C_Obs -.复用 sha256 映射.-> Inv

    W_Obs --> Rec
    E_Obs --> Rec
    R_Obs --> Rec
    B_Rec --> Rec
    Inv --> Rec
    C_Obs --> Rec
    InProc --> Rec

    Rec --> JSONL
    Inv --> Sidecar
    Stats --> JSONL
    Stats --> Sidecar
    Stats --> CLI
    Stats --> RPC
    RPC --> Desktop
    Stats -.opt-in.-> Upload
```

### 1.3 三条采集链路

1. **写入链路（双源互校，磁盘为最终事实源）**：
   - **精确动作源**：`MemoryWriteObserver`（挂主 agent 及 curator fork）、`MemoryExtractionObserver`（挂 extraction fork）、进程内直采（`MemoryIndexMaintainer.reconcile`、`SaveUserMemoryTool`、`LocalMemory.write`、`MemoryCommandHandler.clearMemory`）。工具返回后立即对目标文件 `stat` + `sha256`，确认磁盘确实变更才记 `verified=true`。
   - **窗口对账源**：`MemoryBatchReconciler` 驱动 `MemoryInventory.sweep()`，覆盖单写工具、并发多 shell 批次、后台命令延迟落盘（`deferred`）及无写工具时的外部进程改动（`external`）。
   - **一致性约束**：同一时间窗内若某 `(page, content_hash)` 已被精确 `write` 事件认领，窗口对账不再重复发 `write`；未认领的变化补发 `write(attribution=batch|deferred|external)` 并计入 `inventory.diff.unattributed`（用于 `W15`）。

2. **读取链路（确定性优先 + 结构化声明 + 抽样审计）**：
   - **L1 结构化工具（0 成本，100% 确定）**：`MemoryReadObserver` 在 `beforeTool`/`afterTool` 拦截 `read_file` / `hash_read_file`（及未来 `search_memory`），路径归一化匹配记忆根目录后产出 `read(read_mechanism="tool", declared=false)`。
   - **L2 声明字段（0 成本，依赖模型配合）**：`MemoryReadObserver` 解析 `run_bash_command` / `run_python_script` 的 `intent` 与 `memory_paths`，当 `intent="memory"` 且工具调用未在写窗口中修改该路径时，产出 `read(read_mechanism="declared", declared=true, intent="memory")`。
   - **L3 抽样审计（按采样率付费）**：`MemoryContextObserver` 在每 20 次 LLM 调用或 5% 随机采样时触发，按需构建页面指纹索引，扫描本轮最终 `request.messages` 中出现过的页面集合，与本会话已记录的 `inject` / `tool` / `declared` 集合比对，仅产出 `audit.context` 事件，**绝不污染 `read` 事件流**。

3. **注入与维护链路（构建时快照）**：
   - `MdMemoryProvider.loadForInjection()` 在拼装 `<memories>` 时同步统计各 section（`global`、`index`、`user`、`recent`、`episodes`）的字符数与 `Tokenizer.tokenCount`，以及 `compactIndex` 实际保留行数、总行数、是否截断与各 section 行预算占用，产出 `inject` 事件。
   - `MemoryIndexMaintainer.reconcile()`、`MemoryMaintenanceService.run()` / `runCurator()`、`MemoryTriggerService.runExtractionAgent()` 在起止边界直接产出 `index.reconcile`、`maintain.start/end`、`extract.start/end`。

---

## 2. 数据模型

### 2.1 统一事件 Envelope

所有落盘到 `.core-ai/metrics/memory/events-YYYY-MM-DD-{collector_id}.jsonl` 的 JSON 行共享以下顶层 envelope 字段：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `schema` | `string` | 是 | 固定 `"coreai.memory.metrics/1"` |
| `event_id` | `string` | 是 | 时间可排序唯一 ID（26 字符 ULID 或 `UUIDv7`），聚合时全局去重主键 |
| `collector_id` | `string` | 是 | 进程级唯一标识：`pid-{ProcessHandle.current().pid()}-{6位随机十六进制}` |
| `seq` | `long` | 是 | 单个 collector 内严格单调递增序号（从 1 开始），用于同毫秒排序与时钟回拨保序 |
| `ts` | `string` | 是 | 事件产生时刻的 ISO-8601 UTC 时间戳（毫秒精度，如 `"2026-12-04T08:00:01.200Z"`） |
| `workspace_id` | `string` | 是 | 优先读取 `.core-ai/workspace.id`（trim 后非空）；否则为 `ws_` + 规范化工作区绝对路径的 SHA-256 前 12 位 hex |
| `session_id` | `string` | 否 | 来自 `ExecutionContext.getSessionId()`；无会话上下文（如启动维护）时为 `null` |
| `turn_id` | `string` | 否 | 来自 `ExecutionContext.getTaskId()`；无 turn 时为 `null` |
| `type` | `string` | 是 | 事件类型枚举（见 2.2） |

**隐私硬约束**：envelope 及所有 payload 字段**严禁包含**记忆正文、用户提问、模型回答、shell 完整命令文本（仅可存 command 的 SHA-256 前 12 位 `cmd_hash` 与最多 60 字符的 `description` 截断摘要）。

### 2.2 全量事件类型与字段定义

#### (1) `extract.start` / `extract.end`

| type | 字段 | 类型 | 必填 | 说明 | 对应指标 |
|---|---|---|---|---|---|
| `extract.start` | `run_id` | `string` | 是 | 与 `MemoryExtractionReport.runId` 一致 | W1 |
| | `trigger` | `string` | 是 | `explicit \| turn \| idle \| compression \| prompt` | W3, W10 |
| | `cursor_before` | `int` | 是 | 本次 extraction 前的 history cursor（-1 表示未初始化） | W13 |
| | `total_messages` | `int` | 是 | `sourceAgent.getHistory().size()` | W2 |
| | `model` | `string` | 否 | `sourceAgent.getModel()` | W9 |
| | `focus_hash` | `string` | 否 | `trigger=explicit` 时对 `explicitRequest` 归一化后的 SHA-256 前 16 位（不存原文） | W3 |
| `extract.end` | `run_id` | `string` | 是 | 关联 `extract.start` | W1 |
| | `trigger` | `string` | 是 | 同上 | W3, W10 |
| | `cursor_after` | `int` | 是 | 本次结束后的 cursor | W13 |
| | `duration_ms` | `long` | 是 | 墙钟耗时 | W10 |
| | `pages_added` | `int` | 是 | 新增页面数 | W4 |
| | `pages_updated` | `int` | 是 | 更新页面数 | W4 |
| | `bytes_written` | `long` | 是 | 本次 extraction 写入/修改文件的最终字节增量之和（绝对值累加） | W4 |
| | `global_writes` | `int` | 是 | 写入 `~/.core-ai/MEMORY.md` 的次数 | W4 |
| | `log_entries` | `int` | 是 | `add_knowledge_log` 成功调用次数 | W4 |
| | `tool_calls` | `int` | 是 | extraction fork 总工具调用数 | W1 |
| | `tool_errors` | `int` | 是 | extraction fork 失败工具调用数 | W1 |
| | `model_calls` | `int` | 是 | extraction fork LLM 调用轮次 | W9 |
| | `prompt_tokens` | `long` | 是 | `afterModel` 累计真实 prompt tokens | W9 |
| | `completion_tokens` | `long` | 是 | `afterModel` 累计真实 completion tokens | W9 |
| | `cached_tokens` | `long` | 是 | `afterModel` 累计 cached prompt tokens | W9 |
| | `cost_usd` | `double` | 否 | 由 `LLMModelContextRegistry.estimateCostUsd` 计算；未知模型为 `null` | W9 |
| | `failed` | `boolean` | 是 | extraction fork 是否异常中止 | W1 |
| | `error_class` | `string` | 否 | 异常简单类名（如 `TimeoutException`），不含可能含敏感信息的 message | W1 |

#### (2) `write`

所有路径（工具调用、进程内写入、窗口对账）统一产出此事件，**`writer` 必填（对齐 D13）**：

| 字段 | 类型 | 必填 | 说明 | 对应指标 |
|---|---|---|---|---|
| `run_id` | `string` | 否 | extraction/curator 运行时为其 `runId`；主会话为 `null` 或 `turn_id` | W4 |
| `tool_call_id` | `string` | 否 | 精确工具调用 ID；`batch`/`external`/`index`/`manual` 时为 `null` | W11 |
| `writer` | `string` | 是 | 枚举：`main_agent`、`subagent:<type>`、`extraction`、`curator`、`index`、`manual`、`shell`、`unknown` | W4, W11–W14 |
| `page` | `string` | 是 | 规范化相对路径，如 `project/desktop-direct-provider.md`、`MEMORY.md`、`global/MEMORY.md`（若开启路径隐私脱敏则为 `sha256:<16hex>`） | W4, W14 |
| `page_type` | `string` | 是 | `project \| user \| feedback \| reference \| index \| global \| episode \| daily_log \| other` | W4 |
| `method` | `string` | 是 | `write_file \| edit_file \| hash_edit_file \| save_user_memory \| index_reconcile \| local_memory_rpc \| shell \| python \| external` | W11, W12 |
| `existed` | `boolean` | 是 | 写入前文件是否已存在 | W4 |
| `bytes_before` | `long` | 是 | 写入前字节数（新建为 `0`） | W4 |
| `bytes_after` | `long` | 是 | 写入后字节数（删除场景走 `delete` 事件） | W4 |
| `content_hash` | `string` | 否 | 写入后文件内容 `sha256:<64hex>`（失败或未验证时可为 `null`） | W6, W15 |
| `verified` | `boolean` | 是 | 是否经磁盘 stat/hash 确认变更生效 | W15 |
| `attribution` | `string` | 是 | `exact \| batch \| deferred \| external \| turn` | W15, W16 |
| `declared` | `boolean` | 是 | shell/python 场景下是否通过 `intent=memory` + `memory_paths` 声明命中 | W16 |
| `candidates` | `Candidate[]` | 否 | 仅 `attribution=batch\|deferred\|turn` 时非空；每项 `{tool_call_id, tool_name, cmd_hash, desc}` | W16 |

#### (3) `inject`

| 字段 | 类型 | 必填 | 说明 | 对应指标 |
|---|---|---|---|---|
| `reason` | `string` | 是 | `session_start \| after_extract \| compression \| compact \| maintain \| manual \| subagent` | C1 |
| `agent_scope` | `string` | 是 | `main` 或 `subagent:<type>`。主 agent 与每个子 agent 的上下文投递分开计数；聚合 `C1` 时可按 scope 拆分 | C1, C2 |
| `bytes` | `int` | 是 | `<memories>` 正文 UTF-8 字节数 | C1 |
| `tokens` | `int` | 是 | `Tokenizer.tokenCount` 计数 | C1, C2 |
| `sections` | `object` | 是 | `{global, index, user, recent, episodes}` 各段 `Tokenizer.tokenCount` | C1 |
| `section_bytes` | `object` | 是 | `{global, index, user, recent, episodes}` 各段 UTF-8 字节数 | C1 |
| `index_rows_total` | `int` | 是 | `MEMORY.md` 表格总数据行数 | I3, H5 |
| `index_rows_shown` | `int` | 是 | `compactIndex` 后实际展示的数据行数 | I3, I6 |
| `index_chars` | `int` | 是 | 原始 `MEMORY.md` 字符数 | H5 |
| `truncated` | `boolean` | 是 | `index`、`user`、`episodes` 或 `global` 任一段发生预算截断则为 `true` | I4, C1 |
| `index_truncated` | `boolean` | 是 | 专指 `MEMORY.md` 索引是否被 `compactIndex` 截断（`I4` 精确分母） | I4 |
| `direct_pages` | `int` | 是 | 本次注入直接可见的去重页面数（索引保留行 ∪ top-10 recent ∪ 完整加载的 user 页） | I3 |
| `row_budget` | `object` | 否 | 各 section 的 `{budget, used, shown, total, max_row_chars}` | I6 |
| `duration_ms` | `long` | 是 | `loadForInjection()` 耗时 | H3 |

#### (4) `read`

| 字段 | 类型 | 必填 | 说明 | 对应指标 |
|---|---|---|---|---|
| `tool_call_id` | `string` | 是 | 触发此次读取的工具调用 ID | R2 |
| `reader` | `string` | 是 | `main_agent` 或 `subagent:<type>`（复用 writer 判定逻辑，避免子 agent 读取污染主 agent 统计） | R2 |
| `page` | `string` | 是 | 规范化相对路径（同 `write.page`） | R2, I4 |
| `page_type` | `string` | 是 | 同 `write.page_type` | R2 |
| `is_index` | `boolean` | 是 | `page.equals("MEMORY.md")`（驱动 `I4 index_read_rate`） | I4 |
| `bytes` | `int` | 是 | 返回给模型的结果字节数；`declared` 场景若磁盘可读则取文件字节数，否则 `0` | R2 |
| `tokens` | `int` | 是 | `Tokenizer.tokenCount`（仅 `tool` 路径有准确返回文本；`declared` 路径可为 `-1` 表示未直接观测输出） | R2 |
| `success` | `boolean` | 是 | `!result.isFailed()` 且返回文本不以 `"Error:"` 开头 | R5 |
| `duration_ms` | `long` | 是 | 工具执行耗时 | R2 |
| `read_mechanism` | `string` | 是 | `tool \| declared`（注：系统提示注入走 `inject` 事件，不重复写 `read`） | R2, R6 |
| `intent` | `string` | 否 | `declared` 路径填写的 `intent`（`"memory"` 等）；`tool` 路径为 `null` | R8 |
| `declared` | `boolean` | 是 | `true` 表示来自 shell/python 声明参数；`false` 表示来自结构化工具路径匹配 | R6, R7 |
| `content_hash` | `string` | 否 | 读取时目标文件 `sha256`（命中 `MemoryInventory` 缓存时 O(1) 取得，不重复读盘） | U9 |

#### (5) `audit.context`（抽样审计专用，不进 `read` 流）

| 字段 | 类型 | 必填 | 说明 | 对应指标 |
|---|---|---|---|---|
| `sample_id` | `string` | 是 | 本次抽样唯一 ID | R6, R7 |
| `trigger` | `string` | 是 | `periodic \| random \| manual` | R6 |
| `model_call_seq` | `long` | 是 | 本 session 内第几次 LLM 调用 | R6 |
| `corpus_pages` | `int` | 是 | 审计时磁盘页面总数 | H1 |
| `messages_scanned` | `int` | 是 | 扫描的增量消息条数 | — |
| `bytes_scanned` | `int` | 是 | 扫描的文本总字节数 | — |
| `pages_in_context` | `AuditHit[]` | 是 | 指纹命中的页面列表 `[{page, level, tier, hit_ratio, max_consecutive_lines}]` | R6 |
| `declared_pages` | `string[]` | 是 | 同一窗口内通过 `intent=memory` + `memory_paths` 声明为读的页面集合 | R7 |
| `tool_read_pages` | `string[]` | 是 | 同一窗口内通过 `read_file`/`hash_read_file` 读的页面集合 | R6 |
| `injected_pages` | `string[]` | 是 | 最近一次 `inject` 已完整注入的页面集合（如 `user/` 全文与 `global/MEMORY.md`，自动从分母排除） | R6 |
| `gap_pages` | `string[]` | 是 | `pages_in_context − injected_pages − tool_read_pages − declared_pages` | R6 |
| `unverified_declared_pages` | `string[]` | 是 | `declared_pages − pages_in_context − written_pages`（声明读了但指纹未见，供 `R7` 估算） | R7 |
| `gap_ratio` | `double` | 否 | `gap_pages.size() / (pages_in_context − injected_pages).size()`；分母为 0 时 `null` | R6 |
| `index_build_ms` | `long` | 是 | 按需构建索引耗时 | 性能预算 |
| `scan_ms` | `long` | 是 | 扫描消息耗时 | 性能预算 |
| `duration_ms` | `long` | 是 | 审计总耗时 | 性能预算 |

#### (6) 其他生命周期与治理事件

| type | 关键字段 | 对应指标 |
|---|---|---|
| `index.reconcile` | `trigger(startup\|daily\|manual\|curator), added, removed, updated, total, index_chars, index_rows, pages, orphans, dead_rows, duration_ms` | I1, I2, H2, H5 |
| `maintain.start` | `mode(deterministic\|curator), trigger(startup\|daily\|cli\|desktop)` | H2 |
| `maintain.end` | `mode, trigger, duration_ms, completed, added, removed, updated, total, error_class` | H2 |
| `inventory.diff` | `trigger(session_start\|batch\|turn_end\|maintain_pre\|maintain_post\|stats\|deferred), scanned, added, removed, changed, unattributed, hashed, duration_ms` | W15 |
| `delete` | `writer, page, page_type, method, reason(curator\|user_clear\|tool_delete\|external), content_hash, tombstone_days` | U9（D7） |
| `manual` | `action(list\|read\|write\|edit_cli\|open\|clear\|enable\|disable\|stats), source(cli\|desktop), path, bytes` | W11 |
| `correct` | `page, signal(explicit_remember\|negation_heuristic\|thumbs_down), detected_at, updated_at, latency_ms, fulfilled`（Phase 2） | W3, U4 |
| `use` | `page, method(llm_judge\|human\|counterfactual), relevant, used, helpful, harmful, confidence, judge_model`（Phase 3） | U1, U2, U3, C6, C7 |
| `drop` | `reason(queue_full\|file_cap\|daily_cap\|circuit_open\|io_error\|oversize_event), count` | H4 |

### 2.3 JSON 示例

#### 示例 1：`write` 事件（主 agent 精确编辑）

```json
{
  "schema": "coreai.memory.metrics/1",
  "event_id": "01JDF8N3K7M2P9Q4R6S8T0V2WX",
  "collector_id": "pid-18420-a9c3f1",
  "seq": 43,
  "ts": "2026-12-04T08:00:01.200Z",
  "workspace_id": "ws_7c4a91e0b214",
  "session_id": "s-20261204-001",
  "turn_id": "task-901",
  "type": "write",
  "run_id": null,
  "tool_call_id": "call_abc123",
  "writer": "main_agent",
  "page": "project/desktop-direct-provider.md",
  "page_type": "project",
  "method": "edit_file",
  "existed": true,
  "bytes_before": 4200,
  "bytes_after": 4680,
  "content_hash": "sha256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
  "verified": true,
  "attribution": "exact",
  "declared": false,
  "candidates": null
}
```

#### 示例 2：`audit.context` 事件（抽样审计）

```json
{
  "schema": "coreai.memory.metrics/1",
  "event_id": "01JDF8P9X1Y3Z5A7B9C1D3E5FG",
  "collector_id": "pid-18420-a9c3f1",
  "seq": 67,
  "ts": "2026-12-04T08:02:14.510Z",
  "workspace_id": "ws_7c4a91e0b214",
  "session_id": "s-20261204-001",
  "turn_id": "task-905",
  "type": "audit.context",
  "sample_id": "aud-01JDF8P9",
  "trigger": "periodic",
  "model_call_seq": 20,
  "corpus_pages": 237,
  "messages_scanned": 6,
  "bytes_scanned": 28410,
  "pages_in_context": [
    {"page": "project/deploy.md", "level": "L1", "tier": "full", "hit_ratio": 0.92, "max_consecutive_lines": 48},
    {"page": "feedback/gradle-windows.md", "level": "L1", "tier": "partial", "hit_ratio": 0.14, "max_consecutive_lines": 22}
  ],
  "declared_pages": ["project/deploy.md"],
  "tool_read_pages": [],
  "injected_pages": ["global/MEMORY.md"],
  "gap_pages": ["feedback/gradle-windows.md"],
  "unverified_declared_pages": [],
  "gap_ratio": 0.5,
  "index_build_ms": 9,
  "scan_ms": 1,
  "duration_ms": 11
}
```

### 2.4 Schema 版本策略

- **命名**：`coreai.memory.metrics/<major>`（初始为 `1`）；快照为 `coreai.memory.stats/<major>`（初始为 `1`）。
- **向后兼容演进规则（不升 major）**：允许新增可选字段、新增 `type` 枚举值、新增 `writer`/`method`/`trigger` 枚举值。读取器（`MemoryStatsService` 与 Desktop 前端）必须遵循 **容错解析（tolerant reader）**：忽略未知字段、忽略未知事件类型、缺失字段按默认值处理。
- **破坏性变更（升 major）**：删除已有必填字段、修改字段类型或改变核心语义（如 `bytes` 改为 `chars`）必须升级到 `/2`，且聚合器至少保留对 `/1` 的 90 天只读兼容（与事件保留期一致）。
- **单事件体积硬上限**：单行 JSONL 序列化后 UTF-8 字节数不得超过 `4,096` 字节（超限时截断 `candidates` 列表至前 8 项或截断 `pages_in_context` 至前 20 项并标记 `truncated_payload=true`；若仍超 4KB 则丢弃并记 `drop(reason="oversize_event")`）。

### 2.5 指标 ID 到事件源的完整映射（严格沿用 W/I/R/C/U/H 编号）

| 组 | 指标 ID | 数据源 / 计算方式 | 阶段 |
|---|---|---|---|
| Write | W1 `extraction_success_rate` | `extract.end`：`count(!failed) / count(*)` | P1 |
| Write | W2 `eligible_session_coverage` | `extract.end` + `inject`/`read` 会话聚合（≥5 user turns 或存在 `EXPLICIT`） | P2 |
| Write | W3 `explicit_remember_fulfillment` | `extract.start/end(trigger=explicit)` + `write`（2 分钟内）+ `correct` | P1/P2 |
| Write | W4 `write_yield` | `write` 按 `writer` 与 `page_type` 聚合（页数、字节）+ `extract.end` | P1 |
| Write | W5 `write_precision` | `use`/离线抽样 judge（按 writer 分层抽样 20 claim/周） | P3 |
| Write | W6 `duplicate_rate` | `MemoryInventory` `content_hash`（精确重复）+ Phase 4 SimHash（近似重复） | P1/P4 |
| Write | W7 `scope_type_accuracy` | 离线/抽样 judge | P3 |
| Write | W8 `provenance_coverage` | 静态扫描页面元数据 / `page-meta.json` | P4 |
| Write | W9 `extraction_tokens_cost` | `extract.end` (`prompt_tokens`, `completion_tokens`, `cached_tokens`, `cost_usd`) | P2 |
| Write | W10 `extraction_latency` | `extract.end.duration_ms` p50/p95（按 `trigger` 分） | P1 |
| Write | W11 `writer_share` | `write` 按 `writer` 统计次数与字节占比 | P1 |
| Write | W12 `direct_write_rate` | `write(writer=main_agent \| subagent:*) / write(*)` | P1 |
| Write | W13 `cursor_drift` | 两次 `extract.end` 之间 `write(writer=main_agent)` 去重页面数 | P2 |
| Write | W14 `write_race` | 同 `page` 30 分钟滑动窗内 `distinct(writer) >= 2` 次数 | P2 |
| Write | W15 `unattributed_write_rate` | `sum(inventory.diff.unattributed) / sum(added + changed)` | P1 |
| Write | W16 `batch_attribution_rate` | `write(attribution in {batch, deferred, turn}) / write(*)` | P1 |
| Index | I1 `index_coverage` | `index.reconcile` / 静态扫描：`indexed_pages / disk_pages` | P0/P1 |
| Index | I2 `orphan_pages / dead_rows` | `index.reconcile` / 静态扫描 | P0/P1 |
| Index | I3 `direct_discoverability` | `inject.direct_pages / disk_pages` + 静态复用 `compactIndex`/`loadRecentPages` | P0/P1 |
| Index | I4 `index_read_rate` | `inject(index_truncated=true)` 的 session 中存在 `read(is_index=true)` 的比例 | P2 |
| Index | I5 `two_hop_success_rate` | Phase 3 离线 read suite | P3 |
| Index | I6 `row_budget_utilization` | `inject.row_budget` + 静态分析 | P0/P1 |
| Index | I7 `description_quality` | Phase 3/4 抽样 judge | P4 |
| Index | I8 `capacity_curve` | Phase 4 合成大语料实验 | P4 |
| Read | R1 `read_rate_when_needed` | Phase 3 离线 read suite | P3 |
| Read | R2 `reads_per_session` | `read` 事件按 `session_id` 聚合（仅观察，不设目标，对齐 D20） | P2 |
| Read | R3 `retrieval_precision_recall` | Phase 3 离线 read suite | P3 |
| Read | R4 `zero_read_session_rate` | 离线 probe / 在线采样 judge | P3 |
| Read | R5 `read_failure_rate` | `read(!success) / read(*)` | P2 |
| Read | R6 `declaration_gap` | `audit.context` 聚合估计 + Wilson 95% CI | P2 |
| Read | R7 `declared_read_accuracy` | `audit.context`（`1 - unverified_declared / declared`）+ Wilson 95% CI | P2 |
| Read | R8 `read_intent_distribution` | `read(declared=true).intent` 分布 | P2 |
| Context | C1 `injection_tokens` | `inject.tokens` p50/p95 与 `sections` 拆分 | P1 |
| Context | C2 `memory_context_share` | `inject.tokens / afterModel.prompt_tokens` | P2 |
| Context | C3 `context_completeness` | Phase 3 离线 read suite | P3 |
| Context | C4 `compression_loss` | 压缩前后上下文快照对比（Phase 4） | P4 |
| Context | C5 `stale_exposure` | 短期 `updated_at > 90d` 代理；长期 `page-meta.json`（D6） | P2/P4 |
| Context | C6 `cross_scope_exposure` | 抽样 judge + 离线 canary 测试 | P3 |
| Context | C7 `retrieval_precision` | `use` 抽样 judge（`relevant=1`） | P3 |
| Context | C8 `retrieval_recall` | Phase 3 离线 read suite | P3 |
| Use | U1–U3 `usage/helpful/harmful/error` | `use` 抽样 judge + 人工复核 | P3 |
| Use | U4 `correction_propagation` | `correct` 事件（24h 窗口） | P2 |
| Use | U5–U8 效果与弃权 | Phase 3 离线 paired/SWE/abstention suite | P3 |
| Use | U9 `zombie_exposure` | `tombstones.json`（D7）与 `read`/`use` 交叉比对 | P4 |
| Health | H1 `storage_growth` | 文件系统快照 + `snapshot-YYYY-MM-DD.json` 趋势 | P0/P1 |
| Health | H2 `maintenance_health` | `maintain.start/end` + `index.reconcile` | P1 |
| Health | H3 `load_latency` | `inject.duration_ms` p50/p95 | P1 |
| Health | H4 `event_drop_rate` | `drop.count / (recorded + dropped)` | P1 |
| Health | H5 `index_size` | `index.reconcile.index_chars` / `inject.index_chars` | P0/P1 |

---

## 3. 新增类与职责

所有新增类位于 `core-ai-cli` 的 `ai.core.cli.memory.metrics` 包（除非标明位于 `core-ai`）。严格遵循 `AGENTS.md` 代码规范（仅类级英文 Javadoc、显式 import、无 `Object` 字段给 core-ng 验证器、事件序列化不依赖 Java record 反射）。

### 3.1 核心类清单总览

| 类名 | 模块/包 | 线程模型 | 生命周期归属 |
|---|---|---|---|
| `MemoryMetricsRecorder` | `core-ai-cli` (`...memory.metrics`) | 生产者多线程无锁入队 + 单守护消费线程写盘 | 进程级单 workspace 单例（同 `MemoryTriggerService`），JVM shutdown hook 限时 flush |
| `MemoryPathResolver` | `core-ai-cli` (`...memory.metrics`) | 无状态、不可变、线程安全 | 构造注入 `workspace` 与 `globalMemoryPath` |
| `MemoryInventory` | `core-ai-cli` (`...memory.metrics`) | `ReentrantLock` 串行化 sweep（防止并发写覆盖基线），只读查询 `ConcurrentHashMap` | 由 `MemoryMetricsRecorder` 或 `MemoryTriggerService` 持有，进程级单实例 |
| `MemoryBatchReconciler` | `core-ai-cli` (`...memory.metrics`) | 绑定单主 `Agent` 实例；并发子批次按 `ExecutionContext` 隔离状态 | 挂在主 `Agent` lifecycle（由 `CliMemoryLifecycle.afterAgentBuild` 注册） |
| `MemoryWriteObserver` | `core-ai-cli` (`...memory.metrics`) | `ConcurrentHashMap` 按 `toolCallId` 存 pre-stat | 主 agent（`writer=main_agent`）与 curator fork（`writer=curator`）各持一个实例 |
| `MemoryReadObserver` | `core-ai-cli` (`...memory.metrics`) | `ConcurrentHashMap` 按 `toolCallId` 存开始时间戳与路径；会话内已读集合 `ConcurrentHashMap` | 挂在主 `Agent` lifecycle（**绝不挂到 extraction/curator fork**） |
| `MemoryContextObserver` | `core-ai-cli` (`...memory.metrics`) | 主调用线程只做计数+不可变消息浅拷贝；审计扫描在独立低优先级守护线程异步执行 | 挂在主 `Agent` lifecycle 尾部（在 `ToolCallPruningLifecycle` 之后） |
| `MemoryExtractionMetricsLifecycle` | `core-ai-cli` (`...memory.metrics`) | 单 extraction fork 实例独享；`AtomicLong` 累计 token/tool 计数 | 每次 `MemoryTriggerService.runExtractionAgent` 新建，随 fork 销毁 |
| `DeclarationExtractor` | `core-ai-cli` (`...memory.metrics`) | 无状态工具类 | 供 `MemoryReadObserver` 与 `MemoryBatchReconciler` 复用 |
| `MemoryStatsService` | `core-ai-cli` (`...memory.metrics`) | 60s 缓存用 `AtomicReference<CachedSnapshot>` + 轻量刷新锁 | 单例/静态无状态入口，供 `/memory stats` 与 `LocalMemory.stats` 调用 |
| `IndexDiscoverabilityAnalyzer` | `core-ai-cli` (`...memory.metrics`) | 无状态纯函数 | 复用 `MdMemoryProvider` 包内逻辑，不复制 `compactIndex` 算法 |
| `AuditGapEstimator` | `core-ai-cli` (`...memory.metrics`) | 无状态纯数学计算 | 被 `MemoryStatsService` 调用计算 Wilson 95% CI |
| `CompactIntHashSet` / `LineFingerprintIndex` | `core-ai-cli` (`...memory.metrics`) | 单线程构建、只读查询、用完丢弃（不常驻） | `MemoryContextObserver` 单次审计任务局部变量 |

### 3.2 关键类公开方法签名与设计决策

#### 1. `MemoryMetricsRecorder`

```java
package ai.core.cli.memory.metrics;

public final class MemoryMetricsRecorder implements AutoCloseable {
    public static MemoryMetricsRecorder getInstance(Path workspace);
    // 测试专用工厂，绕过全局单例，支持注入独立目录与时钟
    public static MemoryMetricsRecorder createForTest(Path workspace, Path globalMemoryPath, Clock clock);

    public String collectorId();
    public String workspaceId();
    public MemoryInventory inventory();
    public MemoryPathResolver pathResolver();

    // 永远不抛异常；任何 Throwable 内部吞掉并计入 dropped 计数
    public void record(String type, ExecutionContext ctx, Consumer<ObjectNode> payloadPopulator);
    public void record(String type, String sessionId, String turnId, Consumer<ObjectNode> payloadPopulator);

    // 限时等待当前队列刷盘（用于 afterAgentRun 尾部、clearKnowledge 前、JVM shutdown hook）
    public boolean flush(Duration timeout);
    public DropStats dropStats();

    @Override
    public void close();
}
```

- **为什么用 `Consumer<ObjectNode>` 而非泛型事件 POJO / Java record**：
  - 已核实 `MemoryActivityJson.java:9-11` 说明 core-ng Jackson 配置下 Java `record` 会序列化为 `{}`，且 GraalVM native-image 对大量新 POJO 反射序列化不友好。`ObjectNode` 直接复用 `JsonUtil.OBJECT_MAPPER.createObjectNode()`，零反射、天然规避 core-ng `Object` 校验器、字段增删极易保持 schema 兼容。
  - 替代方案（每类事件建独立 DTO + 写 `reflect-config.json`）被否决：15 类事件会引入大量样板类和 native-image 维护负担，且序列化失败概率更高。

#### 2. `MemoryPathResolver`

```java
package ai.core.cli.memory.metrics;

public final class MemoryPathResolver {
    public MemoryPathResolver(Path workspace, Path globalMemoryPath, boolean dailyLogsEnabled, boolean hashPaths);

    // 无法识别为记忆路径时返回 Optional.empty()
    public Optional<ResolvedMemoryPath> resolve(String rawPath);
    public Optional<ResolvedMemoryPath> resolve(Path path);
    // 将相对/绝对磁盘路径转为规范化展示路径（或隐私模式下的 sha256:<16hex>）
    public String displayPath(ResolvedMemoryPath resolved);

    public record ResolvedMemoryPath(
            Path absolutePath,
            String canonicalRelative, // 如 "project/foo.md", "MEMORY.md", "global/MEMORY.md"
            String pageType,          // project|user|feedback|reference|index|global|episode|daily_log|other
            boolean isIndex,
            boolean isGlobal
    ) {}
}
```

- **跨平台归一化规则**：
  - 相对路径先相对于 `workspace` 解析（`workspace.resolve(rawPath).normalize()`）；`~/` 展开为 `System.getProperty("user.home")`。
  - 统一分隔符为 `/`；比较前缀时 Windows 走大小写不敏感（`Locale.ROOT` lowercase），Unix 精确匹配。
  - 若目标存在符号链接，优先尝试 `toRealPath()` 校验不逃逸 `.core-ai/` 与 `~/.core-ai/MEMORY.md`（参考 `LocalMemory.java:78-82` 的 `CanonicalPath` 防穿越模式）；文件尚不存在（新建场景）则对父目录做规范化。

#### 3. `MemoryInventory`

```java
package ai.core.cli.memory.metrics;

public final class MemoryInventory {
    public MemoryInventory(Path workspace, Path globalMemoryPath, boolean dailyLogsEnabled);

    // 启动时从 .core-ai/metrics/memory/inventory.json 加载基线；损坏或缺失时重建
    public void loadBaseline();

    // 仅 stat (size, mtime)，变更项才算 sha256；返回相对上次快照的增量 diff 并更新内存基线
    public SweepResult sweep(String trigger, ClaimedWrites claimedWrites);

    // 快速只读查询当前已知的文件 sha256（O(1)，供 ReadObserver / ContextObserver 复用）
    public Optional<FileEntry> getCached(String canonicalRelative);
    public Map<String, String> snapshotHashToPage(); // 仅拷贝小 Map，不碰盘

    // 将最新基线原子写入 inventory.json
    public void persistBaselineAsync();

    // 标记一次已由精确 hook 认领的写入（在 window 内供 sweep 对账消重）
    public void recordClaimedWrite(String canonicalRelative, String contentHash, long size, long mtimeMs);

    public record FileEntry(String canonicalRelative, String pageType, long size, long mtimeMs, String sha256) {}
    public record DiffItem(String canonicalRelative, String pageType, ChangeKind kind,
                           long bytesBefore, long bytesAfter, String sha256Before, String sha256After, boolean attributed) {}
    public enum ChangeKind { ADDED, CHANGED, REMOVED }
    public record SweepResult(String trigger, int scanned, int hashed, List<DiffItem> items,
                              int unattributedCount, long durationMs) {}
}
```

#### 4. `MemoryWriteObserver`、`MemoryReadObserver`、`MemoryBatchReconciler`

```java
public final class MemoryWriteObserver extends AbstractLifecycle {
    public MemoryWriteObserver(String defaultWriter, String runId, MemoryMetricsRecorder recorder);
    // beforeTool: 对 write_file/edit_file/hash_edit_file/save_user_memory 记录 pre-stat (existed, bytesBefore, mtimeBefore)
    // afterTool: stat 校验磁盘变化，计算 sha256，解析 writer (main_agent vs subagent:<type>)，
    //            调用 recorder.inventory().recordClaimedWrite(...) 并发出 write / delete 事件
}

public final class MemoryReadObserver extends AbstractLifecycle {
    public MemoryReadObserver(MemoryMetricsRecorder recorder, SessionMemoryTracker sessionTracker);
    // beforeTool: 拦截 read_file/hash_read_file (记录 startTime+path) 及 run_bash_command/run_python_script (解析 intent/memory_paths)
    // afterTool: 产出 read(read_mechanism="tool") 或 read(read_mechanism="declared")，
    //            同时更新 sessionTracker 供 MemoryContextObserver 对齐
}

public final class MemoryBatchReconciler extends AbstractLifecycle {
    public MemoryBatchReconciler(MemoryMetricsRecorder recorder, SessionMemoryTracker sessionTracker);
    // beforeBatch(group, tools, ctx): 多工具批次入口（batch.size() > 1）
    // afterBatch(group, tools, ctx): 多工具批次对账出口
    // beforeTool(call, ctx) / afterTool(call, ctx, result): 仅在 !inMultiBatch 时处理单工具写窗口（batch.size() == 1）
    // afterAgentRun(query, result, ctx): 兜底对账（捕获外部改动与后台命令 deferred 落盘）
    // onBackgroundTaskCompleted(String taskId, ExecutionContext ctx): 后台任务终态补扫入口
}
```

- **为何拆分为 3 个独立 Lifecycle 而非合并成 1 个大 Observer**：
  - 挂载范围不同：`MemoryWriteObserver` 同时挂在主 agent（`writer=main_agent`）与 curator fork（`writer=curator`）；`MemoryReadObserver` 与 `MemoryBatchReconciler` 只挂在主 agent（不挂 extraction/curator fork，避免内部读写污染用户检索统计）。
  - 职责清晰、易于分阶段落地（Phase 1 先上 `MemoryWriteObserver` + `MemoryBatchReconciler`，Phase 2 再挂 `MemoryReadObserver` + `MemoryContextObserver`）。

#### 5. `MemoryExtractionMetricsLifecycle`

```java
public final class MemoryExtractionMetricsLifecycle extends AbstractLifecycle {
    public MemoryExtractionMetricsLifecycle(String runId, MemoryExtractionReport.Trigger trigger,
                                            int cursorBefore, int totalMessages, String initialModel,
                                            MemoryMetricsRecorder recorder);
    // afterModel: 累加 prompt/completion/cached tokens 与 modelCalls，记录实际 model 名
    // afterTool: 累加 toolCalls；isFailed() 或 "Error:" 开头计入 toolErrors
    // afterAgentFailed: 记录 failed=true 与 errorClass
    // finishAndRecord(int cursorAfter, MemoryExtractionObserver observer, long durationMs):
    //   在 runExtractionAgent 的 finally 块中调用，计算 cost_usd 并发出 extract.end
}
```

#### 6. `MemoryContextObserver`（抽样审计）

```java
public final class MemoryContextObserver extends AbstractLifecycle {
    public MemoryContextObserver(MemoryMetricsRecorder recorder, SessionMemoryTracker sessionTracker,
                                 AuditConfig config);
    // beforeModel(request, ctx): O(1) 递增 modelCallSeq 并判断抽样；命中时浅拷贝消息文本快照并提交异步审计线程
    // triggerManualAudit(List<Message> messages, String sessionId): 供 Desktop 面板手动触发一次全量审计
    public record AuditConfig(int sampleEveryNCalls, double randomSampleRate,
                              int maxScanBytes, int maxPagesForFullIndex,
                              int consecutiveFailureBackoffThreshold) {
        public static AuditConfig defaults() {
            return new AuditConfig(20, 0.05, 512 * 1024, 2_000, 3);
        }
    }
}
```

#### 7. `SessionMemoryTracker`（会话内内存关联器）

```java
public final class SessionMemoryTracker {
    // 维护单 session 内最近一次 inject 的完整注入页集合、本会话已 tool-read 页、已 declared-read 页、已写页、已扫描消息游标
    public void onInject(String sessionId, Set<String> fullInjectedPages, boolean indexTruncated);
    public void onToolRead(String sessionId, String canonicalPage);
    public void onDeclaredRead(String sessionId, String canonicalPage);
    public void onWrite(String sessionId, String canonicalPage);
    public int getLastAuditedMessageIndex(String sessionId);
    public void setLastAuditedMessageIndex(String sessionId, int index);
    public SessionAuditSnapshot snapshotForAudit(String sessionId);
    public void evictSession(String sessionId); // 有界 LRU（最多保留 32 个 session，防内存泄漏）
}
```

#### 8. `MemoryStatsService` & `MdMemoryProvider` 扩展

```java
// MdMemoryProvider 新增公开方法（旧 load() 委托给它，保持向后兼容）
public InjectionResult loadForInjection();
public record InjectionResult(String content, InjectionStats stats) {}
public record InjectionStats(int bytes, int tokens, Map<String, Integer> sectionTokens,
                             Map<String, Integer> sectionBytes, int indexRowsTotal, int indexRowsShown,
                             int indexChars, boolean truncated, boolean indexTruncated,
                             int directPages, Set<String> fullInjectedPages,
                             Map<String, SectionBudget> rowBudget, long durationMs) {}
public record SectionBudget(int budget, int used, int shown, int total, int maxRowChars) {}

// MemoryIndexMaintainer.Result 扩展（保留旧 4 参工厂/构造兼容单测）
public record Result(int added, int removed, int updated, int total,
                     int indexChars, int indexRows, int diskPages, int orphans, int deadRows, long durationMs) { ... }

// MemoryStatsService
public final class MemoryStatsService {
    public static ObjectNode snapshot(Path workspace, int windowDays, boolean forceRefresh);
    public static void invalidateCache(Path workspace);
}
```

---

## 4. 采集点逐条落位

下表逐条给出每个采集点的精确文件、方法、已核实行号、挂载方式、产出事件及特殊防坑处理：

| # | 文件与已核实行号 | 方法 | 挂载 / 改造方式 | 产出事件 | 防坑要点 |
|---|---|---|---|---|---|
| 1 | `core-ai-cli/.../agent/CliAgent.java:103, 130, 206, 406-429` | `of()`, `constructPromptSection()` | 改为在 `CliAgent.of` 内只调用一次 `constructPromptSection(config, hookOutput, /*emitInject=*/true)`，并将结果复用于 `builder.systemPromptSections(sections)` 与 `execCtx.promptSections(sections)`；内部调 `MdMemoryProvider.loadForInjection()`；`inject(reason="session_start", agent_scope="main")` 在此处只发一次 | `inject` | **修正 F4**：现状是重复 `load()`（两次磁盘读 + 两份快照），不是既有双倍计数；复用列表同时消除重复读与未来事件重复风险。子 agent 的投递由 8b 单独采集 |
| 2 | `core-ai-cli/.../memory/MemorySectionManager.java:28-40` | `reloadAgentMemorySection()` | 新增重载 `reloadAgentMemorySection(Agent, MdMemoryProvider, String reason)`；旧 2 参方法保留并默认 `reason="unknown"`；内部调用 `loadForInjection()` 并同步更新 `SessionMemoryTracker.onInject` | `inject(reason=...)` | 保持旧签名二进制/源码兼容，不破坏已有调用方和单测 |
| 3 | `core-ai-cli/.../memory/MemoryTriggerService.java:319, 336` | `attachCompressionListener()`, `processLockFiles()` | 传入 `reason="compression"` 与 `reason="startup_lock"` 调用重载后的 `reloadAgentMemorySection` | `inject` | 区分不同重载诱因 |
| 4 | `core-ai-cli/.../appserver/EngineSession.java:151-153` | `compact()` | 传入 `reason="compact"` 调用 `reloadAgentMemorySection` | `inject(reason="compact")` | — |
| 4b | `core-ai-cli/.../agent/AgentSessionRunnerCommandHandler.java:210-212` | `compactSession()`（CLI `/compact`） | 同一路径：压缩后调用 `reloadAgentMemorySection`，必须传 `reason="compact"`；漏改会落成 `reason="unknown"` | `inject(reason="compact")` | 与第 4 行是两条独立路径（Desktop RPC vs CLI 命令），只改一处会漏采 |
| 5 | `core-ai-cli/.../memory/MemoryMaintenanceService.java:51-53` | `run()` | 传入 `reason="maintain"` 调用 `reloadAgentMemorySection` | `inject(reason="maintain")` | — |
| 6 | `core-ai-cli/.../memory/MemoryTriggerService.java:392-421` | `runExtractionAgent()` | 开始处发 `extract.start`；在 `agent.addLifecycle(observer)`（409 行）之后挂 `MemoryExtractionMetricsLifecycle`；`catch` 块标记异常类；`finally` 块调 `metricsLifecycle.finishAndRecord(...)` 发 `extract.end`；完成后若 `added/updated` 非空则重载 memory section 时标 `after_extract` | `extract.start`, `extract.end` | **已核实**：412 行 `catch (Exception e)` 吃掉异常后仍发布 `Phase.COMPLETED`；metrics 必须独立捕获 `failed=true` + `error_class`，不可只看 `Phase.COMPLETED` |
| 7 | `core-ai-cli/.../memory/MemoryExtractionObserver.java:87-181` | `beforeTool()`, `afterTool()`, `recordWrite()`, `recordUserMemory()` | 构造可注入可选 `MemoryMetricsRecorder` 与 `runId`；`beforeTool` 增加记录 `bytesBefore`；`afterTool` stat 目标文件计算 `bytesAfter` + `sha256`、支持 `hash_edit_file` 的 `edits[*].path`/`move`/`delete`（修正 F6）、并向 `MemoryInventory.recordClaimedWrite` 登记消重 | `write(writer="extraction")`, `delete(writer="extraction")` | 避免 `recordWrite` 在 `edit_file` 返回 `"Error: ..."` 时误记（修正 F5） |
| 8 | `core-ai-cli/.../memory/CliMemoryLifecycle.java:35-55` | `afterAgentBuild()`, `beforeAgentRun()`, `afterAgentRun()` | `afterAgentBuild` 内向主 `agent` 注册 `MemoryWriteObserver("main_agent")`, `MemoryReadObserver`, `MemoryBatchReconciler`；并把 `MemoryContextObserver` 挂到 `agent` 尾部（在 `CliAgent.of` 调 `builder.build()` 之后、或由 `CliMemoryLifecycle` 通过 `agent.addLifecycle` 追加确保在 `ToolCallPruningLifecycle` 之后）；`beforeAgentRun` 触发 session 启动首次 `inventory.sweep("session_start")`；`afterAgentRun` 触发 `inventory.sweep("turn_end")` 与 `recorder.flush(50ms)` | `inventory.diff`, `write`, `read`, `audit.context` | `AgentBuilder.java:393` 调 `afterAgentBuild` 时，`ToolCallPruningLifecycle` 已由 `AgentAssembler.java:143` 插入头部；在 `afterAgentBuild` 内 `agent.addLifecycle(contextObserver)` 会排在尾部，必然在 pruning 之后执行 |
| 8b | `core-ai/.../tool/tools/SubagentAgentFactory.java:73-77`（以及 `DefaultGeneralAgent` / `DefaultExploreAgent` / `DefaultCodeSimplifierAgent` / `DeepResearchAgent` 中同名注入点） | `buildFromProfile()` 等 | 子 agent 会继承 `context.getPromptSections()` 中的 `MEMORY` 段并再次调用 `inject()`。必须在子 agent 构建点发一条 `inject(reason="subagent", agent_scope="subagent:<type>")`（复用同一份内容，不重复读盘）；否则 `C1` 会系统性漏计所有子 agent 的上下文投递 | `inject` | 只在 `constructPromptSection` 发一次事件不够：`Agent.java:487` 把父 lifecycle 与 prompt sections 一并传给子 agent，子 agent 每次构建都会真实注入一次记忆 |
| 9 | `core-ai-cli/.../memory/MemoryMaintenanceService.java:43-100` | `run()`, `runCurator()` | `run()` 起止发 `maintain.start/end(mode="deterministic")` 及前后 `inventory.sweep`；`runCurator()` 在 `AgentFork.forkConfigOnly`（87 行）之后为 curator 挂 `MemoryWriteObserver("curator", runId, recorder)` 并起止发 `maintain.start/end(mode="curator")` | `maintain.start/end`, `write(writer="curator")` | `runCurator` 最后会调用 `run()`（99 行），注意将内部 `run()` 标记为 `trigger="curator"` 而非重复上报两次独立维护 |
| 10 | `core-ai-cli/.../memory/MemoryIndexMaintainer.java:38-82` | `reconcile()` | 统计 `orphans`（`added` 对应此前无行有文件）、`deadRows`（`removed` 对应有行无文件）、`indexChars`、`indexRows`、`diskPages`、`durationMs`；若实际重写了 `MEMORY.md`（77-80 行），额外记一条 `write(writer="index", method="index_reconcile", page="MEMORY.md")` 并调用 `recordClaimedWrite` | `index.reconcile`, `write(writer="index")` | 必须向 `MemoryInventory` 登记，防止紧随其后的 `sweep` 把索引重建误算成 `unattributed` |
| 11 | `core-ai-cli/.../memory/SaveUserMemoryTool.java:31-49` | `execute()` | 不直接侵入工具类发事件（保持工具纯洁），而是由 `MemoryWriteObserver` 与 `MemoryExtractionObserver` 在 `afterTool` 中匹配 `SaveUserMemoryTool.TOOL_NAME` 统一产出 `write(page="global/MEMORY.md", method="save_user_memory")` 并登记 `recordClaimedWrite` | `write(page="global/MEMORY.md")` | 避免在工具内和 observer 内重复双写事件；且在主 agent / subagent / extraction 下自动继承正确 `writer` |
| 12 | `core-ai/.../tool/tools/ShellCommandTool.java:424-435` | `Builder.build()` | 新增可选参数 `intent`（enum）与 `memory_paths`（`List<String>`）及描述说明 | 供 `MemoryReadObserver` / `MemoryBatchReconciler` 消费 | 工具执行逻辑 `execute()` 本身忽略这两个声明参数，零运行时副作用 |
| 13 | `core-ai/.../tool/tools/PowershellCommandTool.java:227-233` | `PowershellBuilder.build()` | 同上，独立补齐 `intent` 与 `memory_paths`（修正 F3） | 同上 | 遗漏此 Builder 会导致 Windows 环境声明完全失效 |
| 14 | `core-ai/.../tool/tools/PythonScriptTool.java:314-319` | `Builder.build()` | 同上，补齐 `intent` 与 `memory_paths` | 同上 | — |
| 15 | `core-ai-cli/.../appserver/LocalMemory.java:90-206` | `write()`, `maintain()` | `write()` 成功后发 `write(writer="manual", method="local_memory_rpc")` + `manual(action="write", source="desktop")` 并向 `MemoryInventory` 登记；`maintain()` 发 `manual(action="maintain", source="desktop")`；新增 `stats(Path workspace, ObjectNode params)` 与 `audit(Path workspace, ObjectNode params)` | `write(writer="manual")`, `manual` | `LocalMemory.write` 已有原子写逻辑（134-147 行），可在写前 stat 取 `bytesBefore` |
| 16 | `core-ai-cli/.../appserver/AppServerEngine.java:221-224` | `handlers()` | 新增 `"memory/stats"` 与 `"memory/audit"` 只读 RPC 路由 | — | 与 `memory/list`、`memory/maintain` 同层，无需 `requireTrusted` 写门禁 |
| 17 | `core-ai-cli/.../command/MemoryCommandHandler.java:37-71, 186-205` | `handle()`, `clearMemory()` | 新增 `/memory stats [--days N] [--json]` 分支；`clearMemory()` 在删除前枚举旧页写入 `tombstones.json` 并发 `delete(reason="user_clear")` + `manual(action="clear")` | `delete`, `manual` | `clearKnowledge()`（`MemoryTriggerService.java:147-160`）不删 `.core-ai/metrics/`，历史事件安全保留 |
| 18 | `core-ai-cli/.../memory/MemoryTriggerService.java:212-223` & `ExtractMemoryNowTool.java:33-49` | `runExplicitMemoryExtraction()` | 透传 `explicitRequest` 归一化 hash 给 `extract.start`，在 Phase 2 由 `CorrectionTracker` 追踪 2 分钟内是否出现匹配变更以产出 `correct`（驱动 `W3`、`U4`） | `correct` | 不存用户请求明文，仅存归一化特征/hash 与匹配结果 |

---

## 5. 声明参数设计

### 5.1 适用范围与工具 Schema

严格遵循 **D17 / D18**：**仅**为不透明执行工具添加声明参数，不污染 `read_file`、`write_file`、`edit_file`、`hash_read_file`、`hash_edit_file`（这些结构化工具的路径参数本身就是 100% 确定性声明）。

需同步更新的三个 Builder（已核实 F3）：
1. `ShellCommandTool.Builder.build()`（`ShellCommandTool.java:424-435`）
2. `PowershellCommandTool.PowershellBuilder.build()`（`PowershellCommandTool.java:227-233`）
3. `PythonScriptTool.Builder.build()`（`PythonScriptTool.java:314-319`）

前置基础设施改动（1 处，已核实 F11）：在 `ToolCallParameters.ParamSpec`（`ToolCallParameters.java:58-132`）新增 `public ParamSpec itemType(Class<?> itemType)` 并在 `ToolCallParameters.of(ParamSpec...)`（37-55 行）透传 `parameter.setItemType(spec.getItemType())`。经核实，`JsonSchemaUtil.java:215-225` 会自动将该参数序列化为 `{"type":"array","items":{"type":"string"}}`。

#### 参数定义表

| 参数名 | Java / JSON Schema 类型 | 必填 | 允许取值 | 说明 |
|---|---|---|---|---|
| `intent` | `String` (`enum`) | **否** | `["memory", "code", "data", "other"]` | 可选意图分类；当命令读取或修改 `.core-ai/knowledge/**` 或 `~/.core-ai/MEMORY.md` 时设为 `"memory"` |
| `memory_paths` | `List<String>` (`array<string>`) | **否** | 记忆相对路径或绝对路径数组（如 `["project/deploy.md", "MEMORY.md"]`），最多 32 项 | 当 `intent="memory"` 时列出涉及的记忆页面路径 |

#### 工具描述增补文案（简短、低 token 成本）

在三个工具的 `TOOL_DESC` 末尾追加 3 行（约 45 tokens，避免膨胀 prompt）：

> `- Memory transparency (optional): when a command reads or modifies wiki memory files (.core-ai/knowledge/** or ~/.core-ai/MEMORY.md), set intent="memory" and list the affected files in memory_paths (e.g. ["project/deploy.md"]). Leave both omitted for normal non-memory commands.`

### 5.2 校验、归一化与缺省语义

`DeclarationExtractor.extract(FunctionCall call, MemoryPathResolver resolver)` 的规则：

| 输入组合 | 处理规则 | 产出行为 |
|---|---|---|
| `intent` 缺省且 `memory_paths` 缺省 | 常规非记忆命令（99% 场景） | 不产生声明事件；写侧仍由窗口对账兜底；读侧漏声明由抽样审计 `R6` 估出 |
| `intent="memory"` 且 `memory_paths` 非空 | 逐项通过 `MemoryPathResolver.resolve()` 归一化，去重，上限 32 条；无法解析为合法记忆路径的项静默丢弃并记 debug 日志（**绝不阻断工具执行**） | 参与写侧批次拆分与读侧 `read(read_mechanism="declared")` 产出 |
| `intent="memory"` 但 `memory_paths` 为空/缺失 | 合法降级声明（例如模型运行 `find .core-ai/knowledge` 不确定具体文件） | 不伪造单页 `read`；写侧对账命中时可将 `declared=true`；计入 `R8 read_intent_distribution` |
| `intent` 缺省或为 `"code"/"data"/"other"`，但 `memory_paths` 非空 | 视为隐式记忆声明（宽容解析） | 仅当 `memory_paths` 经 `MemoryPathResolver` 命中有效记忆路径时，视同 `intent="memory"` 处理 |
| `intent` 为非法枚举值（如 `"wiki"`） | 静默忽略为 `null`，不返回工具错误 | 保证绝不因声明字段导致模型工具调用失败 |

**硬性约束**：`ShellCommandTool.execute`、`PowershellCommandTool.execute`、`PythonScriptTool.execute` **不校验、不拒绝** `intent` / `memory_paths` 的任何取值；两字段纯属观测元数据，零执行副作用。

### 5.3 声明与写侧 Attribution 及读侧统计的联动

1. **读写消歧（防止一次 shell 写入被重复算成一次 read）**：
   - 若某次 shell/python 调用声明了 `intent="memory", memory_paths=[P]`：
     - 若窗口对账发现 `P` 的磁盘 `(size, mtime, sha256)` 发生变更 → 归类为 **写**（产出 `write(page=P, method=shell|python, declared=true, attribution=exact)`），**不**额外产出 `read` 事件。理由：为保持 O(1) 不扫工具输出，"磁盘变了就是写"是唯一可预测的规则；同一调用既读又写同一页时按写计，是可接受的简化。
     - 若窗口对账发现 `P` 未发生磁盘变更，且命令本身执行成功 → 归类为 **读**（产出 `read(page=P, read_mechanism="declared", declared=true, intent="memory", success=true)`）。
2. **多 Shell 并发批次归因升级（`batch` → `exact`）**：
   - 当 `batch.size() > 1` 时，若对账发现变化集合为 $D$，且批内某单条调用 $c_i$ 声明的 `memory_paths` 包含页 $p \in D$，同时批内没有其他调用声明 $p$，则 $p$ 的 `write` 事件从 `attribution="batch"` 升级为 `attribution="exact", tool_call_id=c_i.id, declared=true`（见第 6 节算法）。
3. **与 `R6` / `R7` / `D20` 的关系**：
   - 漏填声明 → `audit.context` 捕获为 `gap_pages` → 推高 `R6 declaration_gap`。
   - 虚报 `memory_paths`（填了没读也没写）→ `audit.context` 捕获为 `unverified_declared_pages` → 拉低 `R7 declared_read_accuracy`。
   - 遵守 **D20**：`R2 reads_per_session` 与 `W12 direct_write_rate` 仅作观测，不设 KPI 门槛，防止激励模型虚报声明。

### 5.4 选型理由与被否决的替代方案

- **为什么选择「仅在 Shell/Python 增加可选参数 + 简短描述」**：
  - 常规路径（`read_file`/`write_file`）零 schema 变动，不影响主路径 prompt 缓存；
  - 仅在真正不透明的 2 个工具名（3 个 Builder）上加 2 个可选字段，结构化可枚举、成本 O(1)，且在 trace/桌面面板里可直接展示读取意图。
- **被否决方案 1：仅在工具描述写散文要求模型在 `description` 字段注明** → 散文在长上下文下静默腐烂且难以结构化解析，违背 D18。
- **被否决方案 2：将 `intent` 设为 `required`** → 每条 `git status`/`ls`/`pytest` 都要多生成 JSON 字段，浪费输出 token 且小模型容易漏填导致 `ToolExecutor.validate`（`ToolExecutor.java:197-202`）拒绝执行，直接破坏主流程。
- **被否决方案 3：新增专用 `write_memory_page` / `read_memory_page` 工具并封禁通用工具** → 改动面过大且需更改全部系统提示与 extraction 提示词；按 D14/D16 留作未来可选演进，首版不强行收口。

---

## 6. 批次窗口对账算法

### 6.1 问题定义与源码约束

基于已核实事实 **F1、F2、F17**，写能力工具的执行存在 4 种真实路径：
1. **单工具同步批（`batch.size() == 1`，不触发 `beforeBatch/afterBatch`）**：包括所有 `write_file`/`edit_file`/`hash_edit_file`、所有非只读 `run_bash_command`、所有同步 `run_python_script`。
2. **多工具并发批（`batch.size() > 1`，触发 `beforeBatch/afterBatch`）**：当多个工具共享非空 `concurrencyGroup` 且 `isConcurrencySafe == true`（例如并发的 `run_bash_command`）。虽然 `BashReadOnlyChecker`/`PowershellReadOnlyChecker` 试图过滤写命令，但复杂管道/脚本/子进程仍可能绕过只读检查产生磁盘写入，因此多工具并发批**必须**纳入窗口对账。
3. **后台异步命令**：`run_bash_command(run_in_background=true)`（返回 `ToolCallResult.Status.ASYNC_LAUNCHED`，由 `BackgroundTaskManager` 异步运行）或 `run_python_script(async=true)`（返回 `ToolCallResult.Status.PENDING`，由 `ToolCallAsyncTaskManager` 异步运行）。其磁盘落盘发生在 `afterTool`/`afterBatch` 之后。
4. **窗口外变更**：用户手改、IDE、git checkout、另一终端 CLI 进程。

### 6.2 写能力工具判定

```java
// 常量集合（均使用工具类公开常量）
Set<String> STRUCTURED_WRITE_TOOLS = Set.of(
    WriteFileTool.TOOL_NAME,        // "write_file"
    EditFileTool.TOOL_NAME,         // "edit_file"
    HashEditFileTool.TOOL_NAME,     // "hash_edit_file"
    SaveUserMemoryTool.TOOL_NAME    // "save_user_memory"
);
Set<String> OPAQUE_EXEC_TOOLS = Set.of(
    ShellCommandTool.TOOL_NAME,     // "run_bash_command" (含 PowershellCommandTool)
    PythonScriptTool.TOOL_NAME      // "run_python_script"
);
```

只有批次（或单工具调用）中包含至少一个 `OPAQUE_EXEC_TOOLS` 时，才执行窗口前后 `MemoryInventory.sweep()`。
- **为什么纯结构化写工具（`write_file`/`edit_file`/`hash_edit_file`）不触发全目录窗口 sweep？**
  - `MemoryWriteObserver` 已对目标单文件执行 O(1) `stat` + `sha256` 并登记到 `MemoryInventory.recordClaimedWrite`；单次 `edit_file` 若再扫描 240+ 个文件属于多余 IO。若有异常绕过（如 `hash_edit_file` 解析漏路径），回合结束的 `afterAgentRun` sweep 会 100% 兜底并暴露在 `W15 unattributed_write_rate`。
- **为什么纯读批次（如并发 5 个 `read_file`）完全跳过？**
  - 不含任何 `OPAQUE_EXEC_TOOLS`，直接 O(1) 返回，零磁盘 IO。

### 6.3 完整伪代码（双路径状态机 + 并发拆分 + 后台追踪）

```text
STATE per MemoryBatchReconciler (scoped to one main Agent):
    inMultiBatch: ThreadLocal<BatchState> (or ConcurrentHashMap<ContextKey, BatchState>)
    pendingSingleOpaque: ConcurrentHashMap<toolCallId, SingleWindowState>
    pendingBackground: ConcurrentHashMap<taskId, BackgroundTaskRef>  // {taskId, toolCallId, toolName, writer, cmdHash, desc, declaredPaths, launchedAt}
    degradedToTurnMode: AtomicBoolean = false
    slowSweepStreak: AtomicInteger = 0
    SLOW_SWEEP_THRESHOLD_MS = 50
    SLOW_STREAK_TO_DEGRADE = 3

FUNCTION resolveWriter(ctx):
    if ctx != null and (ctx.getParentCallId() != null or ctx.isSubagent()):
        type = nonBlank(ctx.getTaskName(), "unknown")
        return "subagent:" + type
    return "main_agent"

FUNCTION hasOpaqueTool(tools):
    return any(tc.function.name in OPAQUE_EXEC_TOOLS for tc in tools)

// === 路径 A：多工具并发批次 (ToolOrchestration.executeBatch, batch.size() > 1) ===
ON beforeBatch(group, tools, ctx):
    if degradedToTurnMode.get() or not hasOpaqueTool(tools):
        return
    try:
        // 先清算上一窗口到本批次前可能发生的外部/后台变化，避免污染本批归因
        preSweep = inventory.sweep("batch_pre", claimedWrites)
        emitSweepDiffs(preSweep, defaultAttribution = pendingBackground.isEmpty() ? "external" : "deferred", ctx)
        batchState = new BatchState(group, tools, writer = resolveWriter(ctx),
                                    declarations = extractDeclarations(tools))
        inMultiBatch.put(contextKey(ctx), batchState)
    catch Throwable t:
        recorder.recordInternalError("beforeBatch", t)

ON afterBatch(group, tools, ctx):
    batchState = inMultiBatch.remove(contextKey(ctx))
    if batchState == null:
        return
    try:
        postSweep = inventory.sweep("batch_post", claimedWrites)
        checkSlowAndMaybeDegrade(postSweep.durationMs)
        reconcileOpaqueWindow(postSweep, batchState.tools, batchState.declarations, batchState.writer, ctx)
    catch Throwable t:
        recorder.recordInternalError("afterBatch", t)

// === 路径 B：单工具执行 (batch.size() == 1, ToolOrchestration.executeOne) ===
ON beforeTool(call, ctx):
    if inMultiBatch.containsKey(contextKey(ctx)):
        return  // 多工具批已由 beforeBatch 接管
    if degradedToTurnMode.get() or call.function.name not in OPAQUE_EXEC_TOOLS:
        return
    try:
        preSweep = inventory.sweep("tool_pre", claimedWrites)
        emitSweepDiffs(preSweep, defaultAttribution = pendingBackground.isEmpty() ? "external" : "deferred", ctx)
        pendingSingleOpaque.put(call.id, new SingleWindowState(call, resolveWriter(ctx),
                                                               extractDeclaration(call)))
    catch Throwable t:
        recorder.recordInternalError("beforeTool_reconcile", t)

ON afterTool(call, ctx, result):
    // 先检测是否启动了后台任务（无论单批还是多批都要登记）
    if call.function.name in OPAQUE_EXEC_TOOLS and isBackgroundLaunched(call, result):
        registerPendingBackground(call, result, resolveWriter(ctx), extractDeclaration(call))
        pendingSingleOpaque.remove(call.id)
        return

    singleState = pendingSingleOpaque.remove(call.id)
    if singleState == null:
        return  // 在 multi-batch 中或非 opaque 工具
    try:
        postSweep = inventory.sweep("tool_post", claimedWrites)
        checkSlowAndMaybeDegrade(postSweep.durationMs)
        reconcileOpaqueWindow(postSweep, [call], {call.id -> singleState.decl}, singleState.writer, ctx)
    catch Throwable t:
        recorder.recordInternalError("afterTool_reconcile", t)

// === 核心对账与归因升级算法 ===
FUNCTION reconcileOpaqueWindow(sweep, tools, declarationsByCallId, writer, ctx):
    opaqueCalls = [tc for tc in tools if tc.function.name in OPAQUE_EXEC_TOOLS]
    candidates = [toCandidate(tc) for tc in opaqueCalls]  // {tool_call_id, tool_name, cmd_hash, desc}
    writtenPages = new Set()

    for item in sweep.items:
        if item.attributed:
            continue  // 已被结构化写工具精确认领，跳过
        writtenPages.add(item.canonicalRelative)

        if item.kind == REMOVED:
            emitDelete(item, writer, method = inferMethod(opaqueCalls), reason = "tool_delete", ctx)
            continue

        // 判定归因精度
        matchingDeclCalls = [tc for tc in opaqueCalls
                             if item.canonicalRelative in declarationsByCallId[tc.id].memoryPaths]

        if opaqueCalls.size() == 1:
            tc = opaqueCalls[0]
            emitWrite(item, writer, method = methodOf(tc), toolCallId = tc.id,
                      attribution = "exact", declared = !matchingDeclCalls.isEmpty(), candidates = null, ctx)
        else if matchingDeclCalls.size() == 1:
            // 多 shell 并发，但声明路径唯一指认了该调用 -> 升级为 exact
            tc = matchingDeclCalls[0]
            emitWrite(item, writer, method = methodOf(tc), toolCallId = tc.id,
                      attribution = "exact", declared = true, candidates = null, ctx)
        else:
            // 多 shell 并发且无法唯一指认 -> 诚实标 batch + 候选列表
            emitWrite(item, writer, method = inferMethod(opaqueCalls), toolCallId = null,
                      attribution = "batch", declared = !matchingDeclCalls.isEmpty(), candidates = candidates, ctx)

    // 读写消歧：把已写页面回传给 ReadObserver / SessionMemoryTracker，
    // 仅对“声明了 memory_paths 但未出现在 writtenPages 中”的成功调用产出 read(read_mechanism="declared")
    for tc in opaqueCalls:
        decl = declarationsByCallId[tc.id]
        if decl.isMemoryIntent():
            for path in decl.memoryPaths:
                if path not in writtenPages and toolSucceeded(tc):
                    emitDeclaredRead(tc, path, decl.intent, writer, ctx)

    emitInventoryDiff(sweep, ctx)

// === 路径 C：回合结束与后台任务完成补扫 ===
ON afterAgentRun(query, result, ctx):
    try:
        sweep = inventory.sweep("turn_end", claimedWrites)
        if degradedToTurnMode.get():
            attr = "turn"
        else if not pendingBackground.isEmpty():
            attr = "deferred"
        else:
            attr = "external"
        emitSweepDiffs(sweep, defaultAttribution = attr, ctx)
        pruneCompletedBackgroundTasks(ctx)
        inventory.persistBaselineAsync()
    catch Throwable t:
        recorder.recordInternalError("afterAgentRun_reconcile", t)

ON onBackgroundTaskCompleted(taskId, ctx):
    ref = pendingBackground.remove(taskId)
    if ref == null:
        return
    try:
        sweep = inventory.sweep("deferred", claimedWrites)
        emitSweepDiffs(sweep, defaultAttribution = "deferred",
                       candidates = [ref.toCandidate()], overrideWriter = ref.writer, ctx)
    catch Throwable t:
        recorder.recordInternalError("deferred_reconcile", t)
```

### 6.4 复杂度分析与退化机制

| 步骤 | 时间复杂度 | 空间复杂度 | 237 页实测估算 | 10,000 页估算 |
|---|---|---|---|---|
| `MemoryInventory.sweep()`（无文件变更） | $O(N_{\text{pages}})$ 次 `stat`（`Files.walkFileTree` + `BasicFileAttributes`） | $O(N_{\text{pages}})$ 内存表（每项 ~160B，1 万页 ~1.6MB） | 2–5 ms | 60–150 ms |
| `MemoryInventory.sweep()`（$k$ 页变更） | $O(N_{\text{pages}}) \text{ stat} + O(\sum_{i=1}^k B_i) \text{ sha256}$ | $O(k)$ 增量 diff | 3–8 ms（$k \le 5$） | 65–160 ms |
| 归因拆分与消歧 | $O(k \cdot M_{\text{calls}})$（$M_{\text{calls}} \le 10$） | $O(k + M_{\text{calls}})$ | < 0.1 ms | < 0.1 ms |

**自动降级策略（应对大语料或慢磁盘/网络盘）**：
- 若连续 3 次窗口内 `sweep()` 耗时超过 `50 ms`（`SLOW_SWEEP_THRESHOLD_MS`），自动置位 `degradedToTurnMode = true`：
  - 关闭 `beforeBatch`/`afterBatch` 与单工具 `beforeTool`/`afterTool` 窗口扫盘；
  - 仅保留 `afterAgentRun` 回合级扫盘，未认领变化统一标 `attribution="turn"`；
  - 每隔 20 个 turn 或下次 session 启动时允许探测一次恢复（单次 `sweep < 20ms` 恢复批次模式）。
- **设计理由**：宁可牺牲少量 shell 写入的调用级粒度（从 `exact/batch` 降为 `turn`），绝不允许窗口对账拖慢每轮工具执行。

### 6.5 并发子 Agent 与后台命令边界处理

1. **主 Agent 与子 Agent 并发执行**：
   - `MemoryInventory.sweep()` 内部持有 `ReentrantLock`，确保不会出现两个线程交错读写基线表导致漏检或重复报变更。
   - 若子 agent（`parentCallId != null`）与主 agent 并行跑 shell，窗口可能交叠；这种情况下由于 `inMultiBatch` 按 `contextKey(ctx)`（`sessionId + ":" + parentCallId`）隔离，任一先完成的窗口扫到的变化都会被记录，且跨会话并发修改同一页面时由 30 分钟窗口聚合出 `W14 write_race`。
2. **后台任务终态接入**：
   - `ShellCommandTool` 后台任务通过 `ToolCallResult.Status.ASYNC_LAUNCHED`（`ShellCommandTool.java:371`）与 `result.getTaskId()` 识别；`PythonScriptTool` 通过 `ToolCallResult.Status.PENDING`（`PythonScriptTool.java:287`）与 `result.getTaskId()` 识别。
   - **优先方案**：在 `ToolCallAsyncTaskManager.addTerminalListener`（已存在，`ToolCallAsyncTaskManager.java:98`）及 `BackgroundTaskManager` 新增只读 `addTerminalListener` 上挂接 `onBackgroundTaskCompleted`，并保留 `pendingBackground` 2 小时 TTL 清理防止泄漏。
   - **被否决方案**：单独开定时轮询线程每 5 秒检查后台任务与磁盘状态 → 违背无轮询原则且增加空转 IO；用事件驱动 + 回合边界兜底完全足够。

---

## 7. 抽样审计算法

### 7.1 定位与硬约束（对齐 D19）

`MemoryContextObserver` **不是**读取主采集通道，它唯一的职责是**审计声明体系的诚实度**：
1. 估计有多少“记忆页面字节确实进入本轮 LLM 上下文”的读取未被结构化工具或 `intent/memory_paths` 声明覆盖（`R6 declaration_gap`）。
2. 反向校验有多少被声明的 `memory_paths` 在上下文中根本没有对应字节且无写入（`R7 declared_read_accuracy`）。
3. **不产出 `read` 事件**，只产出 `audit.context` 采样事件；索引**按需构建、用完即弃、绝不常驻内存**。

### 7.2 采样策略与触发位置

#### 采样规则（双重触发取先 + 自适应退避）

- 每个 `session_id` 维护单调递增 `modelCallSeq`（从 1 开始）。
- 每次 `beforeModel` 满足以下任一条件即触发一次抽样（取先）：
  1. `modelCallSeq % effectiveInterval == 0`（默认 `effectiveInterval = 20`）；
  2. `ThreadLocalRandom.current().nextDouble() < effectiveRandomRate`（默认 `effectiveRandomRate = 0.05`）。
- **大语料自适应降频**：若当前 `corpusPages > 2,000`，自动将 `effectiveInterval` 放大为 `max(20, corpusPages / 100)`（例如 10,000 页时每 100 次调用抽 1 次），`effectiveRandomRate = 1.0 / effectiveInterval`。只要统计周期内累计样本数 $\ge 30$，Wilson 区间即足够收敛，无需高频抽样。
- **连续失败退避**：若审计任务连续失败 $\ge 3$ 次（异常或超时 > 2,000ms），`effectiveInterval` 指数加倍（上限 200），并发出 `drop(reason="audit_error")`；下次成功执行后重置。
- **手动触发**：Desktop 面板（或调试命令）可通过 `memory/audit` RPC 手动触发一次全量上下文审计（`trigger="manual"`），不受采样率限制，但不改变常规采样状态。
- **只采样主 agent 的 `beforeModel`**：`Agent.java:487` 把父 agent 的 lifecycle 列表注入 `ExecutionContext`，子 agent 运行时会复用同一批 lifecycle 实例，因此子 agent 的 LLM 调用也会触发本 observer。审计仅处理 `ctx.getParentCallId() == null` 的调用，避免把子 agent 的独立上下文混进 `R6`/`R7` 的页面集合；若未来要审计子 agent，必须新增 `agent_scope` 字段后再单独统计。

#### 挂载位置与 `ToolCallPruningLifecycle` / `ModelGateway` 权衡

- **已核实事实 F9**：
  - `AgentAssembler.configureToolCallPruning`（`AgentAssembler.java:143`）调用 `builder.agentLifecycles.addFirst(new ToolCallPruningLifecycle(...))`，将 pruning 放在 lifecycle 列表最前；
  - `ModelGateway.aroundLLM`（`ModelGateway.java:50`）按列表顺序执行全部 `beforeModel`，再进入 `callWithContextRecovery`（`ModelGateway.java:51, 71-89`）。
- **设计选择**：在 `CliMemoryLifecycle.afterAgentBuild(agent)` 内部通过 `agent.addLifecycle(contextObserver)` 追加到 lifecycle **尾部**，并在 `beforeModel(request, ctx)` 内执行极轻量的同步采样判断与消息文本引用浅拷贝（只提取 `role != SYSTEM` 的新增消息文本字符串列表，受 `maxScanBytes = 512KB` 封顶），随后提交至单线程低优先级守护线程池 `memory-audit` 异步跑指纹匹配。
- **为什么不修改 `ModelGateway.callLLM` 新增专用钩子？**
  - `ModelGateway` 位于核心模块 `core-ai` 且属于全平台 LLM 网关热路径；修改它仅为了覆盖极少数 `onModelError` 触发上下文收缩重试的边缘轮次，收益低且扩大 `core-ai` 变更面。
  - 在 `beforeModel` 尾部采样已 100% 看到 `ToolCallPruningLifecycle` 裁剪后的最终消息，主线程开销 < 0.2ms（仅原子计数 + 浅拷贝引用），零风险。

### 7.3 按需索引构建与三级分层匹配

由于索引只在抽样轮的异步审计线程内构建、任务结束立即释放引用供 GC 回收，常规内存占用为 **0 字节**。

#### 消息预处理（排除噪音源）

1. **跳过 `RoleType.SYSTEM` 消息**：系统提示本身包含 `<memories>`（索引与 `user/` 全文及 `global/MEMORY.md`），不参与“非注入读取”审计；已完整注入的页面清单从 `SessionMemoryTracker.snapshotForAudit()` 读取并放入 `injected_pages`。
2. **仅扫增量消息**：利用 `SessionMemoryTracker.getLastAuditedMessageIndex(sessionId)`，从上次审计游标（或最近 20 条消息，取更靠后者）开始扫描新增的 `TOOL` / `USER` / `ASSISTANT` 消息文本，受 `maxScanBytes = 512KB` 截断上限约束。
3. **行规范化**：统一 `\r\n` → `\n`，去除首尾空白，过滤长度 `< 16` 字符的短行（如 `---`、空行、通用 markdown 标题 `## Notes`），降低跨页误撞。

#### 三级指纹索引（按需构建、用完即弃）

| 层级 | 索引数据结构 | 构建方式 | 适用规模 | 命中语义 |
|---|---|---|---|---|
| **L0 整页匹配** | `Map<String, String>`（`sha256 -> page`） | **直接复用** `MemoryInventory.snapshotHashToPage()`（0 磁盘读） | 任意规模 | 对整条 tool 输出做去行号前缀清洗后算 sha256，命中即 `tier="full", hit_ratio=1.0` |
| **L1 锚点索引** | `CompactIntHashMap`（`int lineHash -> int pageId`） | 每页均匀抽样 10 条“高信息量长行”（长度 ≥ 24 且含字母/数字，去重）；用 `HashLine.xxHash32(utf8, 0)`（已核实 F10，提升为 `public static`）计算 32-bit hash | `corpusPages <= 2,000` 全量构建；`> 2,000` 时仅对消息中出现过 `.md` 路径提示或最近活跃 500 页构建 | 消息中同一 `pageId` 命中 ≥ 2 个锚点进入 L2 精验 |
| **L2 候选页精验** | 仅对 L0 未命中但 L1 触发候选的少数页面（通常 1–5 页）构建 `CompactIntHashSet`（全量规范化有效行 xxHash32） | 按需读该候选页磁盘文件，算全部有效行哈希，用完丢弃 | 仅候选页（与总语料无关） | 计算 `hit_ratio = matchedUniqueLines / pageEffectiveLines` 与 `max_consecutive_lines` |

#### 原始 `int[]` 开放寻址哈希表（规避装箱膨胀）

依据分析文档 5.1.1.3，审计索引禁止使用 `HashSet<Integer>` / `HashMap<Integer, Integer>`：
- `CompactIntHashSet`：底层单个 `int[] table`（容量为 2 的幂，装载因子上限 `0.6`，线性探测，保留哨兵值 `0` 通过 `hasZero` 布尔单独标记）。每个元素仅占 **4 字节**（装箱 `HashSet<Integer>` 约 48 字节/元素，节省 >10× 堆内存与 GC 压力）。
- `CompactIntHashMap`：底层平行双数组 `int[] keys` + `int[] values`（8 字节/项）。若多页共享同一行哈希（碰撞/重复样板行），标记 `values[slot] = MULTI_PAGE_SENTINEL (-1)` 丢弃该公共行，天然过滤跨页样板噪声！

#### 命中判读分档

对每个通过 L0 或 L2 验证的页面，按以下阈值判读：

| 档位 `tier` | 判定条件 | 是否计入 `pages_in_context` |
|---|---|---|
| `full` | L0 命中，或 `hit_ratio >= 0.70` | **是** |
| `partial` | `hit_ratio >= 0.05` 且 `matchedUniqueLines >= 3`；**或** `max_consecutive_lines >= 20`（覆盖大页截断只读前半段场景） | **是** |
| `none` | 未达上述阈值 | 否 |

*注：`read_file` 输出带有 `"%6d -> "` 行号前缀（已核实 `ReadFileTool.java:222`），`hash_read_file` 带有 `"N#XX:"` 前缀（`HashLine.java:27-28`）；扫描前统一剥离这两类行首前缀再计算行哈希，确保与磁盘原文一致。*

### 7.4 `R6` / `R7` 缺口估计与 Wilson 95% 置信区间

记统计窗口（如近 7 天）内所有 `audit.context` 样本的集合为 $S$：

1. **窗口内观测到的非注入上下文曝光总页次**：
   $$N_{\text{exp}} = \sum_{s \in S} \left| \text{pages\_in\_context}(s) \setminus \text{injected\_pages}(s) \right|$$
2. **未声明缺口页次**：
   $$K_{\text{gap}} = \sum_{s \in S} \left| \text{gap\_pages}(s) \right|$$
3. **声明覆盖率缺口 `R6 declaration_gap` 点估计**：
   $$\hat{p}_{\text{gap}} = \frac{K_{\text{gap}}}{N_{\text{exp}}}$$
4. **声明真实率 `R7 declared_read_accuracy` 点估计**：
   记窗口内抽样覆盖的声明读总页次 $N_{\text{decl}} = \sum_{s \in S} |\text{declared\_pages}(s)|$，未验证页次 $K_{\text{unver}} = \sum_{s \in S} |\text{unverified\_declared\_pages}(s)|$：
   $$\hat{p}_{\text{acc}} = 1 - \frac{K_{\text{unver}}}{N_{\text{decl}}}$$
5. **Wilson 95% 置信区间（$z = 1.959964$）**：
   对于任意二项比例 $(k, n)$（$\hat{p} = k / n$）：
   $$\text{center} = \frac{\hat{p} + \frac{z^2}{2n}}{1 + \frac{z^2}{n}}, \quad \text{half} = \frac{z \sqrt{\frac{\hat{p}(1-\hat{p})}{n} + \frac{z^2}{4n^2}}}{1 + \frac{z^2}{n}}$$
   $$\text{CI}_{95\%} = [\max(0, \text{center} - \text{half}),\; \min(1, \text{center} + \text{half})]$$
6. **小样本保护（对齐分析 4.4.4）**：
   - 当有效分母 $n < 30$ 时，输出字段增加 `"insufficientSample": true`，仅展示 `(k, n)` 与区间宽度，UI 与 CLI 显式提示“样本不足（<30），暂不下结论”，不触发任何告警。

### 7.5 为什么放弃常驻倒排索引 / 降档阶梯

- 分析文档 5.1.1.2 与 D19 已定调：声明体系接管常规路径后，审计每 20 轮才跑一次，237 页下按需构建 L1 锚点索引仅需 ~10ms（且在后台守护线程跑，0 主线程延迟）。常驻内存索引需要维护增量更新、删除失效、并发读写锁与额外堆内存，复杂度远大于收益；因此彻底取消常驻索引，改为“按需构建、用完即弃”。

---

## 8. 存储布局与读写

### 8.1 目录结构与文件命名

全部持久化文件位于工作区 `.core-ai/metrics/memory/`（与 `.core-ai/knowledge/` 同级，绝不混入 `knowledge/`，已核实 `LocalMemory.java:34` 不会将其暴露到 Memory 面板文件列表；已核实 `MemoryTriggerService.java:147-160` 的 `clearKnowledge()` 不会删除此目录）：

```text
<workspace>/.core-ai/metrics/memory/
├── events-2026-12-04-pid-18420-a9c3f1.jsonl      # 进程专属当日原始事件（UTC 日切）
├── events-2026-12-04-pid-18420-a9c3f1.1.jsonl    # 单文件达 10MB 时轮转分片（同 collector）
├── events-2026-12-04-pid-22091-f4e8b2.jsonl      # 另一并发 CLI/Desktop 进程独立文件
├── inventory.json                                 # 最新文件清单基线 (path, type, size, mtime, sha256)
├── snapshot-2026-12-04.json                       # 日级聚合快照（本地日期或 UTC，含 generatedAt）
├── tombstones.json                                # 已删页面墓碑表（保留 30 天，支持 U9 zombie_exposure）
└── page-meta.json                                 # 可选 sidecar 元数据（last_verified_at / valid_until，D6）
```

### 8.2 原子写、轮转与上限保护

| 文件类 | 写入方式 | 硬上限与轮转 | 保留期 |
|---|---|---|---|
| `events-*.jsonl` | 单守护线程顺序追加（`BufferedWriter` + UTF-8 + `\n`，每批或每 500ms `flush()`） | 单事件 $\le 4\text{ KB}$；单文件达到 `10 MB` 自动滚动 `.1.jsonl` / `.2.jsonl`；**单日工作区所有 `events-YYYY-MM-DD-*.jsonl` 总计达到 `50 MB`** 停止当日写入并记录内存 `drop(reason="daily_cap")` | **90 天**（进程启动维护时异步清理超过 90 天的事件文件） |
| `inventory.json` | 原子写：写同目录 `.inventory-<rand>.tmp` → `Files.move(..., REPLACE_EXISTING, ATOMIC_MOVE)`，不支持原子 move 时降级为 `REPLACE_EXISTING`（复用 `LocalMemory.java:134-147` 成熟模式） | 单文件预期 < 5MB（1 万页约 1.8MB） | 仅保留最新 1 份 |
| `snapshot-YYYY-MM-DD.json` | 同上原子写 | 每天 1 份（~10KB） | **365 天** |
| `tombstones.json` | 同上原子写；按 `deleted_at` 裁剪 | 最多保留 5,000 条（FIFO） | **30 天**（对齐 D7） |
| `page-meta.json` | 同上原子写（Phase 4 / D6 确认后启用） | 最多与页面数一致 | 跟随页面生命周期 |

### 8.3 多进程并发模型与读取去重

- **无共享追加锁**：每个进程启动时生成唯一 `collector_id = "pid-" + pid + "-" + random6Hex`，只写自己的 `events-YYYY-MM-DD-{collector_id}.jsonl`，从根本上消灭 Windows / Unix 跨进程文件锁冲突与半行交错撕裂（aligned with D2）。
- **JSONL 半行容错**：若进程被强杀（`SIGKILL` / 断电）导致最后一行 JSON 截断，聚合器按行读取时 `catch (JsonProcessingException)` 静默跳过损坏行并计入诊断计数 `corruptLinesSkipped`，绝不让单行损坏导致整个统计不可用。
- **跨文件有序归并**：`MemoryStatsService` 读入窗口内所有 `events-*.jsonl` 时：
  1. 以 `event_id` 放入 `HashSet<String>` 去重；
  2. 按 `(ts, collector_id, seq)` 排序（时钟回拨时同 collector 内仍按 `seq` 保持因果顺序）；
  3. 事件存储日切严格用 **UTC**，报表展示窗口可按 `MemoryTriggerService.getTimezone()`（`MemoryTriggerService.java:46-56`）映射到本地时区。
- **sidecar 文件多进程竞争**：`inventory.json`、`tombstones.json`、`snapshot-*.json` 全部采用“临时文件 + 原子覆盖”写，读侧永远看到完整 JSON（不会读到半写文件）；极端并发下采用 last-writer-wins，不影响事件流事实源（`snapshot` 随时可从事件流 + 磁盘重算）。

### 8.4 隐私脱敏与 `.gitignore` 建议

- 默认本地事件存相对路径（如 `project/deploy.md`），**不含正文**。
- 提供可选配置 `agent.memory.metrics.hash_paths=true`（适用于工作区会被打包分享给第三方的场景）：启用后 `MemoryPathResolver.displayPath()` 将所有 `page` 替换为 `sha256:<16hex>`，仅保留 `page_type` 与 `is_index`。
- `.core-ai/metrics/` 应在文档中明确不建议提交到业务 git 仓库（若 `.core-ai/.gitignore` 存在，建议列入忽略项，但本设计不自动篡改用户 `.gitignore`）。

---

## 9. 失败隔离与性能预算

### 9.1 性能预算（硬指标）

以下预算均针对单工作区常规规模（≤ 1,000 页）定义；超 2,000 页自动启用自适应降频/降级：

| 操作路径 | 执行线程 | 复杂度 | p50 预算 | p99 硬上限 | 超限降级动作 |
|---|---|---|---|---|---|
| `MemoryReadObserver.beforeTool/afterTool`（结构化读/声明） | 主工具线程 | $O(1)$ 路径归一化 + Map 读写 | < 0.05 ms | **< 0.5 ms** | 无阻塞 IO；Tokenizer 仅对单页文本运行（>256KB 截断前 256KB 估算或跳过） |
| `MemoryWriteObserver.beforeTool/afterTool`（单页 stat + sha256） | 主工具线程 | $O(\text{单页字节})$ | < 0.5 ms | **< 3 ms** | 单页 > 1MB 时 `afterTool` 仅记 size+mtime，sha256 延迟到异步对账 |
| `MemoryMetricsRecorder.record()` 入队 | 调用线程 | $O(1)$ 有界 `ArrayBlockingQueue.offer` | < 0.02 ms | **< 0.2 ms** | 队列满（1024）立即丢弃 + `AtomicLong` 计 `drop(queue_full)`，**绝不阻塞** |
| `MemoryBatchReconciler` 窗口 `sweep()`（仅含 opaque 工具） | 工具批线程 | $O(N_{\text{pages}})$ stat + $O(\Delta B)$ hash | 3 ms（237 页） | **< 50 ms** | 连续 3 次 > 50ms 自动降级 `attribution=turn`（关闭批级扫盘） |
| `MemoryContextObserver.beforeModel()` 同步段 | 主 LLM 线程 | $O(1)$ 计数 + 新增消息引用拷贝 | < 0.05 ms | **< 0.5 ms** | 超过 `maxScanBytes(512KB)` 截断；审计异步线程队列上限 4，满即丢样本 |
| `MemoryContextObserver` 异步审计全过程 | 守护线程 `memory-audit` | $O(N_{\text{pages}})$ 构建 + $O(B_{\text{msg}})$ 扫描 | 12 ms（237 页） | **< 200 ms**（≤1k 页） | 单次 > 2,000ms 或异常连续 3 次 → 采样间隔指数退避至 200 |
| `MdMemoryProvider.loadForInjection()` 新增统计开销 | 启动/重载线程 | $O(\text{注入字节})$ | 1–3 ms | **< 10 ms** | `Tokenizer` 异常时降级为 `bytes / 4` 并标记 `tokens_estimated=true` |
| `MemoryStatsService.snapshot()`（无缓存冷读 7 天） | CLI 命令 / RPC 线程 | $O(E_{\text{7d}} + N_{\text{pages}})$ | 30 ms | **< 300 ms** | 60 秒内存缓存；单次读取事件数上限 200,000 条（超限采样并标记 `truncated_events=true`） |

### 9.2 失败隔离与熔断机制

```mermaid
stateDiagram-v2
    [*] --> CLOSED: 正常记录
    CLOSED --> CLOSED: offer 成功 / 队列满丢弃计 drop(queue_full)
    CLOSED --> OPEN: 磁盘满 / 只读目录 / 连续 5 次 IOException
    OPEN --> OPEN: 10 分钟内所有 record() 直接丢弃计 drop(circuit_open)
    OPEN --> HALF_OPEN: 冷却 10 分钟到期或新 session 启动
    HALF_OPEN --> CLOSED: 探针写入成功，补记累计 drop 事件
    HALF_OPEN --> OPEN: 探针写入再次失败，重置 10 分钟冷却
```

四条不可违背的隔离红线：
1. **全 `Throwable` 防火墙**：所有 observer 回调（`beforeTool`、`afterTool`、`beforeBatch`、`afterBatch`、`beforeModel`、`afterModel`、`beforeAgentRun`、`afterAgentRun`）以及 `MemoryMetricsRecorder.record()` 最外层均包裹 `try { ... } catch (Throwable t)`（仅对 `VirtualMachineError` 外的异常吞并并记 debug/warn 限流日志，防止刷屏）。
2. **绝不阻塞主线程**：`ArrayBlockingQueue<>(1024)` 只调用非阻塞 `offer()`，绝不调用 `put()`；异步审计线程池使用 `ThreadPoolExecutor(1, 1, ..., new ArrayBlockingQueue<>(4), new ThreadPoolExecutor.DiscardPolicy())`（守护线程、低优先级 `Thread.MIN_PRIORITY`）。
3. **磁盘异常熔断（`MetricsCircuitBreaker`）**：单写线程遇到 `IOException`（如 `No space left on device`、`AccessDeniedException`）连续 5 次（或磁盘剩余空间 `FileStore.getUsableSpace() < 50MB`）立即跳闸 `OPEN` 10 分钟，期间停止一切磁盘 IO，仅在内存中累加 `drop(reason="circuit_open")`。
4. **元指标自监督（`H4 event_drop_rate`）**：每当有丢弃且熔断器处于 `CLOSED` 状态，写线程每 60 秒或 flush 时合并写入 1 条 `drop` 汇总事件（不每丢一条写一条，防止放大风暴）；`H4 = dropped / (recorded + dropped)` 展示在 `/memory stats` 风险栏。

---

## 10. 聚合与展示

### 10.1 `MemoryStatsService` 聚合流程与一致性保障

`MemoryStatsService.snapshot(Path workspace, int windowDays, boolean forceRefresh)` 执行步骤：

1. **缓存检查**：若 `!forceRefresh` 且缓存未超过 60 秒且 `windowDays` 一致，直接返回缓存 `ObjectNode`。维护完成（`MemoryMaintenanceService.run`）、手动写入（`LocalMemory.write`）与清理（`clearKnowledge`）时主动调用 `invalidateCache(workspace)`。
2. **文件系统实时扫描**（零事件时也能完整输出 `inventory` 与 `index`）：
   - 扫描 `.core-ai/knowledge/{project,user,feedback,reference}/*.md` + `~/.core-ai/MEMORY.md`：统计 `pages`、`bytes`、`byType`、`oversize20k`、`oversize50k`、`stale90d`、`stale180d`、以及基于 `sha256` 的精确重复页组数（`W6`）。
   - 解析 `MEMORY.md`：计算 `index_coverage`（`I1`）、`orphans`、`deadRows`（`I2`）、`indexChars`、`indexRows`（`H5`）。
3. **直接可发现性静态模拟（不复制逻辑，杜绝口径漂移）**：
   - **重要设计决策**：`IndexDiscoverabilityAnalyzer` 直接调用 `MdMemoryProvider.loadForInjection()`（内部走真实 `compactIndex`、`loadTypeDir`、`loadRecentPages`），**绝不在分析器里重新抄写一份 `compactIndex` 逻辑**。
   - 原因：若未来调整 `MAX_INDEX_CHARS` 或分段预算算法，分析结果自动同步，消除分析文档第 8 节提到的“索引模拟与真实不一致”风险。
4. **事件流窗口聚合**（读取 `[todayUTC - windowDays, todayUTC]` 内的 `events-*.jsonl`）：
   - 按 `event_id` 去重，按 `(ts, collector_id, seq)` 排序；
   - 聚合 `extraction`（W1/W3/W4/W9/W10）、`writes`（W4/W11/W12/W13/W14/W15/W16 按 writer 与 attribution 拆分）、`injection`（C1/C2/H3/I4 分母）、`reads`（R2/R5/R8/I4 分子）、`audit`（R6/R7 点估计 + Wilson 95% CI + `sampleCount` + `insufficientSample`）、`maintenance`（H2）、`health`（H4 `event_drop_rate`）。
   - 分位数（p50 / p95）采用精确排序插值（nearest-rank），同时返回 `sampleCount`。
5. **可选写日快照**：当日尚无 `snapshot-YYYY-MM-DD.json` 或距离上次落盘超过 1 小时时，异步原子写一份，供 `H1 storage_growth` 算周增长。

### 10.2 `snapshot` JSON 数据契约（`schema: "coreai.memory.stats/1"`）

该 JSON 同时作为 `/memory stats --json`、Desktop `memory/stats` RPC 响应及 `snapshot-YYYY-MM-DD.json` 的统一数据契约：

```json
{
  "schema": "coreai.memory.stats/1",
  "generatedAt": "2026-12-04T08:00:00Z",
  "workspaceId": "ws_7c4a91e0b214",
  "windowDays": 7,
  "cached": false,
  "inventory": {
    "pages": 237,
    "bytes": 2111800,
    "byType": {"project": 170, "user": 7, "feedback": 21, "reference": 39},
    "oversize20k": 15,
    "oversize50k": 2,
    "stale90d": 24,
    "stale180d": 0,
    "exactDuplicateGroups": 0,
    "weeklyGrowthPages": 12,
    "weeklyGrowthBytes": 84200
  },
  "index": {
    "coverage": 1.0,
    "orphans": 0,
    "deadRows": 0,
    "directDiscoverable": 27,
    "directDiscoverableRate": 0.114,
    "indexChars": 33900,
    "indexRows": 237,
    "indexBudgetBytes": 4096,
    "rowBudget": {
      "project": {"budget": 926, "used": 834, "shown": 2, "total": 170, "maxRowChars": 592},
      "user": {"budget": 926, "used": 612, "shown": 7, "total": 7, "maxRowChars": 128}
    }
  },
  "writes": {
    "total": 58,
    "byWriter": {
      "extraction": {"count": 46, "bytes": 92400},
      "main_agent": {"count": 8, "bytes": 12100},
      "curator": {"count": 0, "bytes": 0},
      "index": {"count": 3, "bytes": 101700},
      "manual": {"count": 1, "bytes": 840}
    },
    "directWriteRate": 0.138,
    "unattributedWriteRate": 0.017,
    "batchAttributionRate": 0.034,
    "cursorDriftPages": 4,
    "writeRaceCount": 0
  },
  "extraction": {
    "runs": 42,
    "successRate": 1.0,
    "durationP50Ms": 4200,
    "durationP95Ms": 8400,
    "pagesPerRun": 1.1,
    "tokensPerRunP50": 11200,
    "tokensPerRunP95": 18500,
    "costUsdWindow": 0.42,
    "explicitRememberFulfillment": {"rate": 0.96, "fulfilled": 24, "total": 25, "latencyP95Ms": 14200},
    "recentRuns": [
      {
        "runId": "r-7f3a",
        "ts": "2026-12-04T07:55:00Z",
        "trigger": "turn",
        "durationMs": 5120,
        "pagesAdded": 1,
        "pagesUpdated": 1,
        "totalTokens": 12400,
        "costUsd": 0.011,
        "failed": false,
        "errorClass": null
      }
    ]
  },
  "injection": {
    "samples": 31,
    "tokensP50": 1800,
    "tokensP95": 3200,
    "loadLatencyP95Ms": 6,
    "truncatedRate": 0.94,
    "indexTruncatedRate": 0.94,
    "memoryContextShareP50": 0.08,
    "sectionsP50": {"global": 210, "index": 980, "user": 300, "recent": 350, "episodes": 0}
  },
  "reads": {
    "sessions": 28,
    "perSession": 0.82,
    "uniquePages": 18,
    "failureRate": 0.0,
    "indexReadRate": 0.38,
    "byMechanism": {"tool": 21, "declared": 2},
    "intentDistribution": {"memory": 2}
  },
  "audit": {
    "samples": 14,
    "declarationGap": {
      "estimate": 0.12,
      "ciLow": 0.03,
      "ciHigh": 0.36,
      "gapPages": 2,
      "exposedPages": 17,
      "insufficientSample": true
    },
    "declaredReadAccuracy": {
      "estimate": 1.0,
      "ciLow": 0.34,
      "ciHigh": 1.0,
      "verified": 2,
      "totalDeclared": 2,
      "insufficientSample": true
    }
  },
  "maintenance": {
    "lastReconcileAt": "2026-12-04T06:00:00Z",
    "lastReconcileOk": true,
    "lastReconcileDurationMs": 18,
    "lastCuratorAt": null,
    "lastCuratorCompleted": null
  },
  "quality": {
    "correctionPropagation24h": {"rate": null, "propagated": 0, "total": 0},
    "writePrecisionSample": null,
    "helpfulRateSample": null,
    "memoryInducedErrorSample": null
  },
  "health": {
    "eventDropRate": 0.0,
    "droppedEvents": 0,
    "corruptLinesSkipped": 0,
    "reconcilerDegraded": false,
    "circuitOpen": false
  }
}
```

### 10.3 CLI `/memory stats` 输出契约

命令语法（在 `MemoryCommandHandler.handle()` 新增分支）：
```text
/memory stats [--days <1..90>] [--json] [--refresh]
```
- `--days` 默认 `7`，非法值提示用法并回退 `7`；
- `--json` 直接输出 10.2 节的格式化 JSON（供脚本/CI/benchmark 消费）；
- 默认终端表格输出分四块（Inventory、Funnel、Cost、Risks），严格避免任何自动轮询：

```text
  Memory Stats (last 7d | 2026-12-04)

  [Inventory]
    Pages: 237 (2.01 MB)  | project:170  user:7  feedback:21  reference:39
    Index: 100.0% coverage (0 orphan, 0 dead) | 33.1 KB / 4.0 KB budget
    Direct discoverable: 27 / 237 (11.4%) | Project rows shown: 2 / 170 (max row 592 chars)

  [Funnel]
    Writes (7d): 58  [extraction:46  main_agent:8  index:3  manual:1]
    Extraction:  42 runs | 100.0% ok | p95 8.4s | 1.1 pages/run
    Injection:   p50 1,800 tok / p95 3,200 tok | index truncated 94.0%
    Reads:       0.82 /session (18 unique) | index_read_rate 38.0% | failure 0.0%
    Audit gap:   12.0% [3%–36%] (n=17, <30 samples — observational only)

  [Cost]
    Extraction tokens (p50/p95): 11.2k / 18.5k | 7d est. cost: $0.42
    Load latency p95: 6 ms

  [Risks]
    Oversize >20KB: 15 (>50KB: 2) | Stale >90d: 24 | Unattributed writes: 1.7%
    Write races: 0 | Event drops: 0.0%
```

### 10.4 Desktop RPC 与 Health 卡契约

1. **新增 RPC（`AppServerEngine.java:221-224` 同层）**：
   - `memory/stats`：入参 `{ "days"?: number (default 7), "refresh"?: boolean (default false) }` → 返回 10.2 节 `snapshot` 对象（外层加 `"available": bootstrap.memoryEnabled`）。
   - `memory/audit`：入参 `{ "sessionId": string }` → 触发一次手动上下文审计，返回最新 `audit.context` 摘要对象。
2. **Desktop Memory 面板 Health 卡（`core-ai-desktop/src/renderer/app.ts:7585` `renderMemoryPanel` 顶部）**：
   - 仅在面板打开或用户点击 “Refresh” / 维护完成时调用一次 `call('memory/stats', { days: 7 })`，**严禁定时轮询**。
   - 卡片分 4 区：
     1. **Funnel 条**：Written（7d）→ Indexed（`index.coverage`）→ Discoverable（`index.directDiscoverableRate`）→ Index Read（`reads.indexReadRate`）→ Reads/sess（`reads.perSession`）→ Quality（Phase 3 接 `helpfulRateSample`，此前显示 `—`）。
     2. **Cost 块**：Injection p50/p95 tokens、Extraction 7d tokens & USD。
     3. **Risks 徽标**：仅在非零或越界时高亮（`orphans/deadRows`、`oversize20k`、`stale90d`、`unattributedWriteRate`、`writeRaceCount`、`eventDropRate`、`declarationGap`（`!insufficientSample` 时））。
     4. **Recent Extraction Runs 折叠表**：直接绑定 `extraction.recentRuns`（最多最近 10 条）。
3. **per-message memory chip 扩展（`MemoryActivityJson.java:20-37`）**：
   - 在 `MemoryExtractionReport` 扩展可选指标字段（或在 `MemoryActivityJson.payload` 附带），向后兼容新增：
     - `totalTokens`（`long`，可选）
     - `costUsd`（`double`，可选）
     - `failed`（`boolean`）
     - `errorClass`（`string`，仅失败时非空）
     - `truncated`（`boolean`，关联最近一次 `inject.index_truncated`）
   - 前端对未知/缺失字段安全降级，不破坏旧版本 chip 展示。

### 10.5 可选服务端聚合上报契约（Phase 4，默认关闭，对齐 D3）

- 开关：`agent.memory.metrics.upload=true`（默认 `false`），且仅在用户已登录（`AuthConfig` 有效）时生效。
- 端点：`POST /api/memory/metrics`
- 载荷（仅聚合标量，**严禁上传页面路径、页面正文、命令摘要、用户对话**）：
  ```json
  {
    "schema": "coreai.memory.upload/1",
    "workspace_hash": "sha256:...",
    "client_type": "cli",
    "date": "2026-12-04",
    "metrics": [
      {"metric": "W1.extraction_success_rate", "dimension": "all", "value": 1.0, "sample_count": 42},
      {"metric": "C1.injection_tokens_p95", "dimension": "all", "value": 3200.0, "sample_count": 31}
    ]
  }
  ```

---

## 11. 测试计划

本任务不执行测试；以下为落地实施时必须交付的完整验证矩阵：

### 11.1 单元测试（`core-ai-cli` & `core-ai`）

| 测试类 | 覆盖重点 |
|---|---|
| `MemoryPathResolverTest` | Windows 反斜杠/大小写不敏感、Unix 大小写敏感、相对路径、`~/` 全局路径、符号链接穿越拒绝、privacy `hash_paths=true` 脱敏 |
| `MemoryMetricsRecorderTest` | `collector_id` 唯一性、`seq` 单调递增、`event_id` 唯一、队列满 1024 丢弃计 `drop(queue_full)`、单事件超 4KB 截断/丢弃、10MB 轮转、50MB 单日截断、shutdown flush |
| `MemoryInventoryTest` | mtime+size 短路不重复 hash、touch 不改内容不算 `changed`、新增/修改/删除检测、`recordClaimedWrite` 消重与 `unattributed` 计数、损坏 `inventory.json` 自愈重建 |
| `MemoryWriteObserverTest` | 主 agent vs `subagent:<type>` 归因、curator 归因、`edit_file` 返回 `"Error: ..."` 不误记（验证 F5）、`hash_edit_file` 多 `edits[].path` + `move` + `delete` 解析（验证 F6）、`save_user_memory` 写 `global/MEMORY.md` |
| `MemoryReadObserverTest` | `read_file` / `hash_read_file` 白名单匹配、`grep_file`/`glob_file` 不误计、`MEMORY.md` 标 `is_index=true`、返回 `"Error: ..."` 标 `success=false`、shell/python `intent`+`memory_paths` 解析与非法枚举静默忽略 |
| `MemoryBatchReconcilerTest` | `batch.size() == 1`（`beforeTool/afterTool` 路径，验证 F1）与 `batch.size() > 1`（`beforeBatch/afterBatch` 路径）；多 shell 并发无声明 → `attribution=batch` + `candidates`；多 shell 并发有唯一声明 → 升级 `exact`；读写消歧不重复发 `read`；后台命令 `ASYNC_LAUNCHED`/`PENDING` → `deferred`；连续 3 次慢扫降级为 `turn` |
| `MemoryContextObserverTest` | 周期 20 / 随机 5% 采样；L0 整页、L1 锚点、L2 行级（含 `read_file` 行号前缀与 `hash_read_file` 前缀剥离）；`CompactIntHashSet` 零值哨兵与高装载扩容；排除 `SYSTEM` 与 `injected_pages`；`gap_pages` 与 `unverified_declared_pages` 精确匹配 |
| `AuditGapEstimatorTest` | Wilson 95% CI 数学精度（对比 R/SciPy 标准值）、边界 $k=0$ / $k=n$ / $n=0$、$n<30$ 置 `insufficientSample=true` |
| `MdMemoryProviderStatsTest` | `loadForInjection()` 返回文本与旧 `load()` **逐字节完全一致**；`directPages`、`indexTruncated`、`rowBudget` 与真实 `compactIndex` 输出完全对齐 |
| `ToolDeclarationSchemaTest`（`core-ai`） | `ShellCommandTool`、`PowershellCommandTool`、`PythonScriptTool` 生成的 JSON Schema 均包含可选 `intent`（enum 4 值）与 `memory_paths`（`array<string>`），且 `execute()` 传入两字段时完全兼容不报错 |

### 11.2 集成测试

1. **端到端写入对账一致性**：模拟单会话内依次执行 `write_file`（主 agent）、`edit_file`（subagent）、`run_bash_command`（单命令修改）、并发双 `run_bash_command`、外部 `Files.writeString`、`MemoryTriggerService.runExtractionAgent`（mock LLM）、`MemoryIndexMaintainer.reconcile`，验证：
   - 所有写入按 `writer` 精确分离，不互相污染；
   - hook 精确写 + 对账补发之和 == 磁盘实际变更总数；
   - `CliAgent.of()` 启动只产生 **1** 条 `inject(reason="session_start")`（验证 F4 修复）。
2. **多进程并发写入与聚合**：在测试中并发启动 4 个独立 `MemoryMetricsRecorder` 实例（不同 `collector_id`）指向同一临时目录，各写 500 条事件，外加人工注入 1 条截断坏行与 2 条重复 `event_id`，验证 `MemoryStatsService.snapshot()` 精确返回 2,000 条有效事件且 `corruptLinesSkipped == 1`。
3. **CLI 与 RPC 契约回归**：测试 `/memory stats --json` 与 `LocalMemory.stats` 返回结构严格匹配 10.2 schema，且 `.core-ai/metrics/` 不出现在 `LocalMemory.list` 中。

### 11.3 失败注入测试矩阵

| 注入故障 | 预期行为 | 断言 |
|---|---|---|
| `.core-ai/metrics/memory` 设为只读目录或被普通文件占位 | `MetricsCircuitBreaker` 5 次后熔断 `OPEN` 10 分钟 | 主 turn、extraction、maintenance 100% 成功无异常抛出 |
| `MemoryMetricsRecorder` 队列强行塞满 1024 | 新事件立刻丢弃 | 调用方耗时 < 1ms，`dropStats().queueFull() > 0` |
| `MemoryContextObserver` 扫描时磁盘文件被并发删除或抛出 `RuntimeException` | 吞并异常，递增连续失败计数 | LLM 调用不受影响，连续 3 次后采样间隔翻倍 |
| `inventory.json` 写入垃圾字节 | `loadBaseline()` 捕获异常并静默全量重建 | 不抛出异常，后续 `sweep` 正常工作 |
| `MemoryInventory.sweep()` 注入 80ms 延迟 × 3 | 自动切入 `degradedToTurnMode=true` | 第 4 次 shell 批次不再扫盘，回合结束标 `attribution=turn` |

### 11.4 合成大语料压测（容量基准）

- 构造合成临时工作区：**10,000 个 Markdown 页面（~90MB）** + 对应 10,000 行 `MEMORY.md`（~1.4MB）：
  - 验证常规 `read_file` / 声明采集 p99 仍 < 0.5ms（与页数无关，证明 O(1)）；
  - 验证 `MemoryBatchReconciler` 发现 `sweep > 50ms` 后自动平滑降级为 `turn` 模式，不拖慢每条 shell；
  - 验证 `MemoryContextObserver` 自动降频（100 轮 1 次）且单次异步审计内存峰值 < 30MB、用完后堆引用归零；
  - 验证 `IndexDiscoverabilityAnalyzer` 正确量化 `I1–I4` 退化趋势（作为 Phase 4 `I8 capacity_curve` 基线）。

### 11.5 与 Phase 3 离线评测套件的衔接

离线套件（`write suite` / `read suite` / `end-to-end paired suite`，40–100 case）直接复用本设计产出的本地 JSONL 事件与 `/memory stats --json`：
- 每个 case 在独立临时目录运行，跑完直接调用 `MemoryStatsService.snapshot(tempWorkspace, 1, true)` 提取 `C1 injection_tokens`、`I3 direct_discoverability`、`I4 index_read_rate`、`R2`、`W9 extraction_tokens_cost`，避免离线套件重复实现一套采集逻辑。

---

## 12. 分阶段实施与 D1–D21 对齐矩阵

### 12.1 分阶段实施计划（Phase 0–4）

每个阶段的**通用完成门禁**：① 现有功能与单测行为 100% 不变；② 失败注入测试通过（metrics 失败零影响主流程）；③ 新增对应单测与集成测试。

| 阶段 | 范围与核心交付 | 涉及模块 | 可独立验收标准 |
|---|---|---|---|
| **Phase 0**（0.5–1 天） | 静态基线固化：抽取 `IndexDiscoverabilityAnalyzer`（只读复用 `MdMemoryProvider`）与可复现 CLI/脚本，将当前工作区 237 页基线（I1/I2/I3/I6/H1/H5）固化输出 JSON | `core-ai-cli` | 零运行时侵入；重复运行输出与分析文档 2.6 基线（237 页、100% 覆盖、27/237=11.4% 直接可见、Project 2/170 行）精确一致 |
| **Phase 1**（3–5 天） | 写侧 + 注入 + 维护确定性闭环：`MemoryMetricsRecorder`（JSONL+熔断+轮转+清理）、`MemoryPathResolver`、`MemoryInventory`、`MemoryWriteObserver`（main_agent/subagent/curator）、`MemoryBatchReconciler`（单批+多批+降级）、`MemoryExtractionObserver` 扩展、`MdMemoryProvider.loadForInjection()`（修复 `CliAgent` 双调用 F4）、`MemoryIndexMaintainer` 扩展、`MemoryStatsService`（60s 缓存）、`/memory stats` 命令 | `core-ai-cli` | P0 组 1/2/3/5 指标全产出；hook 写 + 对账补发与磁盘变更 100% 一致；`write` 按 `writer` 拆分清晰；只读/满盘失败注入主流程无感 |
| **Phase 2**（1 周） | 读侧 + 声明 + 抽样审计 + 成本 + 桌面展示：`core-ai` 补 `ParamSpec.itemType` + 3 工具 Builder 加 `intent`/`memory_paths` + `HashLine.xxHash32` public；`MemoryReadObserver`、`DeclarationExtractor`、`MemoryContextObserver`（按需索引+`CompactIntHashSet`+`AuditGapEstimator`）、`MemoryExtractionMetricsLifecycle`（真实 token+`LLMModelContextRegistry` 成本）、`CorrectionTracker`（W3/U4 显式记住与纠正追踪）、`AppServerEngine` `memory/stats` & `memory/audit` RPC、`MemoryActivityJson` chip 扩展、Desktop Memory Health 卡 | `core-ai`, `core-ai-cli`, `core-ai-desktop` | P0 组 4/6/7（不含 judge 部分）落地；`read_file` 与声明读写准确区分；多 shell 并发有声明自动升 `exact`；抽样审计能稳定产出 `R6/R7` 与 Wilson CI；Desktop Health 卡手刷展示正常、不轮询 |
| **Phase 3**（1–2 周） | 离线评测与抽样 Judge：`write suite` / `read suite`（冻结 wiki）/ `end-to-end paired suite`（40 case 起，支持 3 次重复 + paired bootstrap）、LLM judge rubric（50 条人工校准 ≥80% 一致率才启用，`harmful` 100% 人工复核）、`C6 cross_scope_exposure` canary 测试 | `core-ai-cli` 或独立 `core-ai-benchmark` | P0 组 8 与 P1 质量指标（W5/W7/I5/R1/C3/C6/C7/C8/U1–U3/U6）可稳定复现 memory on/off 差异 |
| **Phase 4**（可选） | 进阶治理与服务端聚合：`tombstones.json`（U9 zombie exposure）、`page-meta.json`（C5 真实 stale）、SimHash 近似重复（W6）、10k 页容量曲线（I8）、`PluginGuards` 禁 shell 写记忆开关（D16）、默认关闭的服务端聚合上传 `POST /api/memory/metrics`（D3） | `core-ai-cli`, `core-ai-server` | 至少驱动一次真实优化（如 `compactIndex` 单行截断或索引预算调整）并用前后对比验证效果 |

### 12.2 与分析文档决策台账（D1–D21）逐条对齐表

| ID | 分析文档决策 | 本技术设计落位 | 对齐状态 | 说明 / 细化理由与影响范围 |
|---|---|---|---|---|
| D1 | 先做 CLI/Desktop wiki；server 后续单独接 | 全部核心类落 `core-ai-cli` + `core-ai-desktop` | **完全对齐** | `core-ai` 仅 3 处极小通用基础设施改动 |
| D2 | 本地 JSONL + 日快照；暂不上 SQLite | `.core-ai/metrics/memory/events-*.jsonl` + `snapshot-*.json` | **完全对齐** | 零外部依赖、天然适配 GraalVM native-image |
| D3 | 上传默认关闭，仅聚合、不含路径正文 | `agent.memory.metrics.upload=false`，Phase 4 预留契约 | **完全对齐** | — |
| D4 | P0 页面级；P1 抽样 claim 级 | 事件全部以 `page` 为主键；claim 级留 Phase 3 离线/judge | **完全对齐** | — |
| D5 | 便宜模型 5–10% 采样 judge + 预算上限 + 人工校准 | 归入 Phase 3，不进主链路 | **完全对齐** | — |
| D6 | 不改页面格式；sidecar `page-meta.json` 或 `Updated` 代理 | 短期用 mtime/Updated 代理，预留 `page-meta.json` | **完全对齐** | 仍待产品确认具体 schema（见第 13 节） |
| D7 | 删除写 30 天 tombstone 支持 U9 | 预留 `tombstones.json`（Phase 1 记录 `delete` 事件，Phase 4 启用交叉统计） | **对齐并细化** | Phase 1 即在 `clearMemory` / `hash_edit_file(delete=true)` 落 `delete` 事件，避免后期缺历史数据 |
| D8 | 先放 Desktop Memory 面板 Health 卡 | `renderMemoryPanel` 顶部 Health 卡，手刷不轮询 | **完全对齐** | — |
| D9 | 离线 write/read 分离，read 冻结 wiki | Phase 3 套件设计复用 `MemoryStatsService.snapshot` | **完全对齐** | — |
| D10 | 先采 2 周基线再定硬 SLO | 首版仅报告基线与“不回归”门禁 | **完全对齐** | — |
| D11 | 启动 + `afterAgentRun` + 维护前后对账，不做 watcher | `MemoryInventory.sweep()` 按上述时机触发 | **完全对齐** | — |
| D12 | 对账范围 `.core-ai/knowledge/**` + `~/.core-ai/MEMORY.md`；daily logs 按开关纳入 | `MemoryPathResolver` / `MemoryInventory` 接收 `dailyLogsEnabled` 参数 | **完全对齐** | — |
| D13 | 所有 `write` 必带 `writer`，分 writer 统计 | `write.writer` 必填，`MemoryStatsService` 按 `byWriter` 输出 | **完全对齐** | — |
| D14 | 不用内容标记自报，用工具路径匹配 + 对账 | 全文贯彻；已核实 F7 进一步证实标记指令会泄漏至 fork | **完全对齐** | — |
| D15 | shell/python 不解析命令，用 `beforeBatch/afterBatch` 窗口对账 | **细化修正**：同时实现 `beforeTool/afterTool` 单工具窗口（`batch.size()==1`）+ `beforeBatch/afterBatch` 多工具窗口（`batch.size()>1`） | **基于源码核实细化** | **理由**：核实 `ToolOrchestration.java:111-113` 发现 `batch.size()==1` 走 `executeOne` 不触发 `beforeBatch/afterBatch`；非只读 shell 恰恰多为单批（F1、F2）。**影响范围**：仅 `MemoryBatchReconciler` 内部实现，事件语义与指标定义完全不变 |
| D16 | 默认不禁止 shell 写 memory，先测量 | 默认只测量，保留 `PluginGuards` 未来收紧路径 | **完全对齐** | — |
| D17 | 读主观测面 = 结构化路径匹配 + shell 声明；指纹不做主采集 | `MemoryReadObserver` + `MemoryContextObserver` 分离实现 | **对齐并细化** | **细化**：核实 `PowershellCommandTool.TOOL_NAME == "run_bash_command"`（F3），因此工具名白名单是 2 个名称但改 3 个 Builder |
| D18 | 声明采用参数化枚举而非纯描述散文 | `intent`（enum）+ `memory_paths`（`array<string>`）均可选，desc 仅 3 行说明 | **完全对齐** | — |
| D19 | 指纹降级抽样审计（20 次或 5%），索引按需构建用完即弃 | `MemoryContextObserver` + 原始 `int[]` 哈希表 + `HashLine.xxHash32` | **完全对齐** | — |
| D20 | `reads_per_session` / `direct_write_rate` 仅观测不做 KPI | CLI/UI 明确标注“observational only”，不设红线告警 | **完全对齐** | — |
| D21 | 子 agent 注入单独计量 | `inject.agent_scope`（`main` / `subagent:<type>`），子 agent 构建点单独发事件（采集点 8b） | **对齐并细化** | 原始事件保留子 agent 记录，聚合可按 scope 过滤 |

---

## 13. 风险与未决项

### 13.1 「待核实」源码清单（实施前必须先确认）

| # | 待核实项 | 影响位置 | 核实方法 |
|---|---|---|---|
| V1 | `core-ai-cli` GraalVM `nativeCompile` 反射配置机制（`META-INF/native-image/`）是否会受新事件/stats 类影响 | `MemoryMetricsRecorder`、`MemoryStatsService` | 检查 `core-ai-cli/src/main/resources/META-INF/native-image/`；本文已默认采用 `ObjectNode` 规避反射风险 |
| V2 | `core-ai-desktop/src/renderer/app.ts` 中渲染 per-message `memory` custom event chip 的精确函数与行号 | Phase 2 Desktop chip 扩展 | 实施 Phase 2 时检索 `app.ts` 中处理 `customEvent` / `"memory"` 的分支 |
| V3 | `PluginGuards` 在 `core-ai-cli` 中拦截工具调用的具体机制（若未来启用 D16 禁止 shell 写 memory） | Phase 4 可选项 D16 | 阅读 `ai.core.cli.plugin.PluginGuards` |
| V4 | `PythonScriptTool` 的 `isConcurrencySafe` 是否完全继承 `ToolCall` 默认 `false`，以及沙箱模式（`ExecutionContext.getSandbox() != null`）下文件同步回宿主机工作区的确切时机 | `MemoryBatchReconciler` 沙箱窗口归因 | 检查 `ToolCall.java` 与 `Sandbox` 实现；若沙箱异步回传工作区，变化会落到 `afterAgentRun` 的 `external`/`deferred` 窗口 |
| V5 | `BackgroundTaskManager` 是否允许新增只读 `addTerminalListener` 回调，还是优先通过 `EngineSession` 的 `TaskStatusEvent` 转发给 `MemoryBatchReconciler` | 后台 shell `deferred` 对账实时性 | 若避免改 `BackgroundTaskManager`，可直接监听 `TaskStatusEvent` + `afterAgentRun` 补扫，仅实时性延迟到下一事件 |
| V6 | `CliAgent.of` 中复用的 `List<PromptInject>` 在 `ExecutionContext` 传递给 profile subagent（`SubagentAgentFactory.java:73-77`）时，是否会被子 agent 再次调用 `section.inject()` 并产生任何可变状态副作用 | `CliAgent.java:103, 206` 去重改造 | 核实 `MemorySystemPrompt.inject()`（已核实为纯只读格式化，`MemorySystemPrompt.java:54-57`），并确认其余 `PromptInject` 实现均为幂等无副作用 |

### 13.2 技术风险与缓解

| 风险 | 严重度 | 缓解策略 |
|---|---|---|
| **Windows NTFS `mtime` 粒度或秒级截断**导致同秒内修改且字节数恰巧不变的文件被 `mtime+size` 短路跳过 | 中 | `MemoryWriteObserver` 对结构化写工具直接算 `sha256` 并更新基线（不依赖 mtime 短路）；对不透明 shell 窗口，若窗口结束时间与文件 `mtime` 在 2 秒内且该文件属于声明的 `memory_paths`，强制算一次 `sha256` 绕过短路 |
| **大语料（>5,000 页）下 `MEMORY.md` 自身成为瓶颈且 `sweep` 变慢** | 中 | 连续 3 次 `sweep > 50ms` 自动降级为 `attribution=turn`；审计按 `corpusPages / 100` 自适应拉大采样间隔；通过 `I1–I6` 及早暴露索引膨胀问题 |
| **Prompt Cache 命中率微降**：在 `run_bash_command` / `run_python_script` 增加可选参数会在首次发布版本改变 tool schema hash | 低 | 一次性版本切换影响，同一版本会话内 schema 稳定不变；工具描述增补控制在 ~45 tokens 内 |
| **多模型声明配合度差异**：弱模型在长上下文下可能大量漏填 `intent`/`memory_paths` | 中 | 声明设计为纯可选且零报错；通过 `R6 declaration_gap` + Wilson CI 诚实量化漏报率，供按模型分层分析 |
| **主 Agent 与后台 Extraction 并发修改同一页面（`W14 write_race`）** | 高（业务固有风险） | 本系统先做到 100% 观测并统计 `W14 write_race` 与冲突页清单，为后续是否引入乐观锁（hash CAS）提供数据依据 |
| **CLI Headless 短进程退出过快导致队列末尾事件未落盘** | 中 | `CliMemoryLifecycle.afterAgentRun` 尾部调用 `recorder.flush(Duration.ofMillis(50))`；JVM shutdown hook 调用 `recorder.flush(Duration.ofMillis(300))` |

### 13.3 待产品/架构拍板的未决项（对齐分析文档第 10 节）

1. **是否需要跨用户服务端聚合（D3 / 分析 10.1）**：若长期仅服务单机本地用户，Phase 4 的 `POST /api/memory/metrics` 可永久裁剪。
2. **Judge 数据合规边界（D5 / 分析 10.2）**：是否允许在 Phase 3 将本地记忆页面发送给远程 judge 模型；若敏感工作区不允许，则只跑确定性指标 + 本地模型/人工复核。
3. **索引预算产品改造（分析 10.3）**：Phase 0/1 数据到位后，是否提高 `MAX_INDEX_CHARS`（当前 4KB）或改造 `compactIndex` 单行截断策略（当前单行 592 字符挤占 926 字符段预算）。
4. **页面有效性元数据是否启用 sidecar（D6 / 分析 10.4）**：是否引入 `.core-ai/metrics/memory/page-meta.json` 存储 `valid_until` / `last_verified_at` / `supersedes`，否则 `C5 stale_exposure` 长期仅能作为年龄代理。
5. **是否启用 D16 禁止 Shell 写记忆（分析 5.1.4 / Q6）**：建议 Phase 1–2 运行两周观察 `W15 unattributed_write_rate` 与 `W16 batch_attribution_rate` 后再决策是否通过 `PluginGuards` 强制收口。
6. **Extraction token/cost 是否同步进现有 Trace/Analytics（分析 10.6）**：本设计先通过 `MemoryExtractionMetricsLifecycle` 完整记录到本地 `extract.end`；若后续需进入云端 trace 账单，只需在 `AgentFork` 复用同一套 usage 回调即可。
7. **Phase 3 离线套件模块归属（分析 10.7）**：放 `core-ai-cli` test fixture（启动快、易本地跑）还是 `core-ai-benchmark`（适合 CI 独立调度与长耗时回归），建议 Phase 2 结束前定案。
8. **子 agent 注入是否计入 `C1`**：本设计默认按 `agent_scope` 分开计数（主 agent 与每个子 agent 各一条 `inject`）。若产品只关心“主 agent 上下文成本”，可在聚合时过滤 `agent_scope="main"`；但原始事件必须保留子 agent 记录，否则无法回答“记忆是否被子 agent 消耗”。

### 13.4 评审修正记录（2026-12-04，全文自评）

| # | 评审发现 | 证据 | 处理 |
|---|---|---|---|
| R1 | `F4` 原表述把“两次 `constructPromptSection`”等同于“既有双倍计数”，不准确：`MemorySystemPrompt.inject()` 是纯函数，当前没有事件 | `MemorySystemPrompt.java:54-57`；`CliAgent.java:103, 130, 206` | 已改写 F4：既有问题是重复 `load()`（两次磁盘读/两份快照），双倍计数只是新增事件后的风险 |
| R2 | 采集表遗漏 CLI `/compact` 路径：`AgentSessionRunnerCommandHandler` 压缩后也重载记忆 | `AgentSessionRunnerCommandHandler.java:210-212` | 已新增采集点 4b，要求传 `reason="compact"` |
| R3 | 子 agent 会继承 `MEMORY` 段并真实注入，但设计只在主 agent 构建时发一次 `inject`，`C1` 会系统性漏计 | `SubagentAgentFactory.java:73-77`；`Agent.java:487` | 已新增采集点 8b 与 `inject.agent_scope` 字段，子 agent 构建点单独发事件 |
| R4 | 抽样审计会收到子 agent 的 `beforeModel`（lifecycle 实例共享），可能把子 agent 上下文混入 `R6/R7` | `Agent.java:487`；`ExecutionContext.java:331-336` | 已在 7.2 明确只审计 `parentCallId == null` 的调用 |
| R5 | 每次 opaque 调用都做全目录 pre-sweep，长会话中大量只读 shell 会累积 stat 开销 | 第 6 节伪代码；`ShellCommandTool.java:403-412` | 保留现状（每窗口一次 sweep 是正确性优先），但在 9.1 预算中已设 50ms 降级阈值；实施时可用工具自身的 `isReadOnly` 结果做跳过优化，需单独评估归因风险 |
