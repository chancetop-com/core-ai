# Core AI Server Agent 评估 v2 重构计划与 Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | PROPOSED（仅设计与重构计划，未修改业务代码） |
| 文档版本 | v2.0-draft |
| 创建日期 | 2026-12-15 |
| 基线 | v1（`V48__agent_evaluation.sql`，Dev/UAT 镜像 `2.0.332`，见 [design-agent-evaluation.md](file:///D:/core-ai/docs/cn/design-agent-evaluation.md)） |
| 行业参考 | Azure AI Foundry (`azure-ai-evaluation`) + Google Vertex AI Gen AI Eval / ADK Eval |
| 产品入口 | Experiment → Evaluations（评估） |
| 目标 | 将当前纯文本离线实验底座重构为支持工具执行、轨迹采集、多维评分（确定性 + 模型 Judge）、独立 Re-grade、多轮仿真及线上Trace闭环的真正 Agent Evaluation 平台 |
| 事实与提案声明 | 文中标明文件路径与行号的“现状”为 2026-12-15 工作区源码事实；v2 架构、SPI、DTO、表结构与阶段计划均为提案，尚未实施 |

## 阅读指南

- **架构与核心改造**：先读 §1（诊断与行业对标）、§2（v2 双平面架构）和 §3（SPI、轨迹模型、Mock/Sandbox Profile）。
- **调度与工程修复**：读 §4（非阻塞调度重构与独立 Re-grading）和 §5（连续分聚合、成本核算与多维对比）。
- **高阶能力与演进路线**：读 §6（多轮仿真 `UserSimulator` 与生产闭环）、§7（DB 增量迁移与 core-ng 契约）和 §8（Phase 1–3 分阶段重构计划）。
- **决策与边界确认**：读 §9（ADR-16 ~ ADR-23 与待确认事项 OPEN 台账）。

---

## 1. 背景、行业对标与 v1 现状诊断

### 1.1 行业范式对标：Azure AI Foundry vs Google Vertex/ADK vs core-ai v1

| 维度 | Azure AI Foundry (`azure-ai-evaluation`) | Google (Vertex AI Eval + ADK Eval) | core-ai v1 现状 | v2 重构目标 |
|---|---|---|---|---|
| **核心评估对象** | Query + Response + **Tool Calls / Conversation Trace** | **Final Response** + **Predicted Trajectory**（工具调用序列 & 多轮记录） | 仅 `String actualOutput`（纯文本） | `actualOutput` + 标准化 `EvalTrajectory`（`steps` / `toolCalls` / `artifacts`） |
| **内置 Agent 指标** | 三大支柱 + 工具细项：`IntentResolution`、`TaskAdherence`、`ToolCallAccuracy`（Selection / Input / Output Utilization / Step Efficiency） | 轨迹匹配：`Exact`、`In-Order`、`Any-Order`、Tool `Precision / Recall`；Rubric Judge（Static & Adaptive）：`final_response_quality`、`tool_use_quality`、`multi_turn_task_success`、`hallucinations`、`safety` | 仅 4 种文本/JSON 确定性规则：`EXACT`、`CONTAINS`、`REGEX`、`JSON_ASSERTION` | 保留确定性输出，新增 `TRAJECTORY_MATCH` 与基于 `DecisionProvider` 的 `LLM_RUBRIC` / `TOOL_CALL_ACCURACY` / `INTENT_RESOLUTION` / `TASK_ADHERENCE` / `GROUNDEDNESS` |
| **被测对象能力范围** | 真实多步 Agent（工具调用、RAG 上下文、策略遵循） | 带工具、多 Agent 协作与会话状态的 ADK Agent | 仅 `OFFLINE_TEXT`，`EvalSnapshotBuilder` 拒绝任何 `tools` / `skills` / `subagents` / `datasets` / `sandbox` | 策略化 `EvalExecutionProfile`：`OFFLINE_TEXT` → `MOCK_TOOLS` → `ISOLATED_SANDBOX` |
| **数据与评分器解耦** | `evaluate(data, evaluators, data_mapping)` 模板映射任意字段到 evaluator | `EvalSet` / `EvalCase` 只存任务与参考事实，`EvalConfig` 独立声明指标与阈值 | 强耦合：`EvalCase` 强制必填 `grader_refs` | `case.grader_refs` 降级为可选覆盖，默认由 `GraderSuite`（及 `tagFilter`）驱动；支持独立 Re-grade |
| **多轮与动态仿真** | Conversation / Task Simulator（基于 persona 生成多轮测试对话） | `ConversationScenario` + `UserSimulator`（只写 `starting_prompt` + `conversation_plan`） | 仅单轮 `CaseInput.text` + `variables` | 扩展 `CaseInput.mode` 支持 `SCRIPTED_TURNS` 与 `SIMULATED_SCENARIO`（`UserSimulator`） |
| **开发到生产闭环** | OpenTelemetry / App Insights 接入，支持 Continuous / Scheduled Eval | `adk web` 调试后一键保存为 Golden `.evalset.json` | 无 trace 导入，无线上抽样 | `AgentRun -> EvalCase` 一键导出 + `OnlineEvalPolicy` 异步抽样评测 |

### 1.2 v1 值得保留的工程不变量

v1 搭建的**离线实验底座**非常扎实，v2 重构必须完整继承以下工程不变量，不推倒重来：

1. **不可变版本冻结**：`DatasetRevisionEntity`、`GraderSuiteEntity`、`EvalSpecEntity`、`CandidateSnapshotEntity` 全部按 canonical JSON 计算指纹并不可变（`EvalSpecService.java`、`EvalSnapshotBuilder.java`）。
2. **分母诚实与四态分离**：严格区分 `ExecutionResult`、`GradingStatus`、`Verdict` 与 `TaskResult(SUCCESS / FAILURE / UNMEASURED)`，将未完成/基础设施故障保留在计划分母中，以 `successLowerBound / successUpperBound` 与 `measurementCoverage` 表达区间（`EvalEnums.java`、`EvalReportBuilder.java`）。
3. **统计严谨的配对比较**：`EvalComparator.java` 基于 Paired Case Bootstrap（2000 次采样）输出均值差、95% 置信区间、回归计数与 `STRICT / EXPLORATORY / INCOMPATIBLE` 三级可比性。
4. **Durable 执行与并发隔离**：PG 持久化 Trial、表级 `generation` lease fencing、幂等 `requestKey + requestHash`、Run 级并发与总预算截止时间（`EvalRunService.java`、`EvalSchedulerJob.java`）。

### 1.3 v1 源码级问题清单（2026-12-15 核对）

| 编号 | 级别 | 问题分类 | 源码事实与精确位置 | 影响 |
|---|---|---|---|---|
| **P0-1** | P0 | 被测对象锁死纯文本 | `EvalSnapshotBuilder.java:140-152`（`requireOfflineCapable`）拒绝任何配置 `tools`、`skillIds`、`subAgentIds`、`datasetConfig`、`sandboxConfig` 的 Agent；`EvalEnums.java:45-47` 仅定义 `Profile.OFFLINE_TEXT` | 生产中绝大多数带工具的 Agent 根本无法创建 Evaluation Run |
| **P0-2** | P0 | 轨迹采集完全断链 | `AgentRun.java:30-42` 已携带 `List<TranscriptEntry> transcript`、`artifacts`、`traceId`；`V48__agent_evaluation.sql:168-169` 的 `eval_trials` 表已建好 `trace_json`、`artifacts_json` 列；但 `EvalAgentRunGateway.java:78-113`（`toOutcome`）只取了 `run.output` 和 `tokenUsage`，`EvalTrialExecutor.java:95-108` 也未持久化轨迹 | 无法做工具调用准确性、轨迹匹配、幻觉溯源，也无法在 UI 诊断失败原因 |
| **P0-3** | P0 | Grader 引擎硬编码 & 模型扁平 | `EvalGraderEngine.java:78-85` 使用 `switch (kind)` 硬编码 4 种确定性规则；`EvalBodies.java:66-77` 把 `normalization`、`pattern`、`contains` 平铺在 `GraderDefinition` 顶层；`grade()` 只传入 `String output` | 无法扩展 LLM Judge、轨迹评分或自定义脚本，配置结构会快速膨胀失控 |
| **P1-1** | P1 | 数据集与 Grader 反向强耦合 | `EvalDatasetParser.java:91` 强制每条 case 必填 `grader_refs`；`EvalGraderEngine.java:42-54`（`applicable`）只运行 `graderRefs` 命中的规则 | 为既有数据集增加新的评估维度（如安全性、轨迹质量）被迫修改数据集并重新导入 |
| **P1-2** | P1 | 执行与评分绑定，缺乏独立 Re-grade | `V48__agent_evaluation.sql:206-218` 已有 `eval_gradings` 表，但 `EvalTrialExecutor.java:103-109` 将评分与执行写在同一同步方法里，`EvaluationWebService.java` 未暴露重评端点 | 优化 Judge Prompt 或切换 GraderSuite 必须重跑昂贵的被测 Agent |
| **P1-3** | P1 | 仅支持单轮输入，缺少多轮仿真 | `EvalBodies.java:26-29` `CaseInput` 仅包含 `text` 与 `variables` | 无法测试需要多轮澄清、追问、纠偏的对话型 Agent |
| **P1-4a** | P1 | 时钟冻结为空壳 | `EvalSpecService.java:111` 固化了 `defaultEvaluationClock`，`EvalDatasetParser.java:218-225` 解析了 `environment.clock`，但 `EvalTrialExecutor.java:71-74` 调用 `gateway.start(...)` 时未传入任何时钟参数 | 依赖时间上下文的任务仍取系统真实时间，baseline 与 candidate 不可复现 |
| **P1-4b** | P1 | Worker 线程池阻塞风险 | `EvalSchedulerJob.java:31-36` 定义了固定 `WORKERS = 8` 线程池；`EvalAgentRunGateway.java:44-62`（`await`）在 worker 线程内以 `Thread.sleep(500)` 轮询直到超时（最长 900s+15s） | 并发 8 个以上慢 Trial 就会把调度执行池彻底占满，引发饥饿与虚假 lease 超时 |
| **P1-4c** | P1 | 重复逻辑、漏赋值与空审计表 | `EvalTrialExecutor.java:157-169` 在 `graderEngine.grade()` 之后对非 `SUCCEEDED` 再次重写 `bundle.results`（与 `EvalGraderEngine.java:66-71` 重复）；`EvalGraderEngine.java:32` 将 `bundle.graderSuiteId` 置为 `null` 且调用方未回填；`eval_audit_events` 表（`V48:238-247`）尚无写入路径 | 评分结果缺少 suite 归属溯源，关键操作缺少审计记录 |
| **P1-4d** | P1 | 连续分与成本核算缺失 | `EvalReportBuilder.java:203-247`（`GraderAccumulator`）只统计二值 `pass/fail/passRate`，丢弃 `GraderResult.score` 与 `metrics`；`ReportBuilder` 将 `costKnown` 写死为 `FALSE`（第 95 行），未接入 `ModelPricingService` | 引入 1-5 分量表 Judge 后无法感知细微退步，也无法评估调优后的性价比变化 |
| **P2** | P2 | 缺少生产 Trace 回流与线上抽样 | 未与 `AgentRunStore`（`core-ai-server/src/main/java/ai/core/server/run/AgentRunStore.java`）建立 Golden Case 导入与线上抽样评测 | 构造数据集冷启动成本高，无法持续监控线上质量漂移 |

---

## 2. v2 总体架构演进

v2 将评估引擎解耦为 **Execution Plane（执行平面）**、**Grading Plane（评分平面）** 与 **Online Feedback Loop（生产反馈闭环）** 三部分，实现“一次执行、完整存证、多次/多维评分、线上线下联动”。

### 2.1 双平面与闭环架构

```mermaid
flowchart TD
    UI["Experiment / Evaluations UI"] --> API["EvaluationWebService (core-ai-api)"]
    API --> RunSvc["EvalRunService / Preflight"]
    API --> RegradeSvc["EvalRegradeService"]
    API --> ImportSvc["EvalDatasetImporter / From-Runs"]

    RunSvc --> Store[("PostgreSQL (eval_*)")]

    subgraph ExecPlane["Execution Plane (Non-blocking)"]
        Dispatch["EvalSchedulerJob: Dispatch"] --> Profile{"EvalExecutionProfile"}
        Profile -->|OFFLINE_TEXT| Runner["AgentRunner (Tool-free)"]
        Profile -->|MOCK_TOOLS| MockRunner["AgentRunner + EvalMockToolProvider"]
        Profile -->|ISOLATED_SANDBOX| SandboxRunner["AgentRunner + SandboxService (Isolated)"]
        Profile -->|SIMULATED_SCENARIO| MultiTurn["EvalMultiTurnRunner + UserSimulator"]
        Runner --> AgentRuns[("AgentRunStore (output + transcript + artifacts)")]
        MockRunner --> AgentRuns
        SandboxRunner --> AgentRuns
        MultiTurn --> AgentRuns
        Reconcile["EvalSchedulerJob: Reconcile (Batch Poll)"] --> AgentRuns
        Reconcile -->|"Persist actual_output + trace_json + artifacts_json"| Store
    end

    subgraph GradePlane["Grading Plane (Independent & Pluggable)"]
        GradeWorker["EvalGradingExecutor Pool"] --> Registry["EvalGraderRegistry (SPI)"]
        Registry --> Det["Deterministic: EXACT / CONTAINS / REGEX / JSON_ASSERTION"]
        Registry --> Traj["Trajectory: TRAJECTORY_MATCH"]
        Registry --> Judge["Model Judge: DecisionProvider + Route Guard"]
        Registry --> Py["Script: PYTHON_SCRIPT (K8s Unbound Job)"]
        GradeWorker -->|"Write eval_gradings + active_grading_id"| Store
        RegradeSvc --> GradeWorker
    end

    Store --> Report["EvalReportBuilder (Continuous Score + ModelPricingService Cost)"]
    Store --> Compare["EvalComparator (Paired Bootstrap: Task + Per-Grader)"]

    subgraph FeedbackLoop["Online Feedback Loop (Phase 3)"]
        AgentRuns -->|"Export Golden Case"| ImportSvc
        OnlineJob["OnlineEvalSchedulerJob"] -->|"Sample COMPLETED Runs"| AgentRuns
        OnlineJob -->|"Reference-free Graders"| Registry
    end
```

### 2.2 Trial 状态机升级

v1 中 `GRADING` 与 `EXECUTING` 强绑定在一个线程任务内；v2 将 `EXECUTION_TERMINAL` 作为明确的持久化检查点（Checkpoint），允许独立 `EvalGradingExecutor` 消费，并支持针对已终态 Trial 发起不重跑 Agent 的 Re-grading：

```mermaid
stateDiagram-v2
    [*] --> PENDING: "EvalRunService.start()"
    PENDING --> LEASED: "Dispatch claim (generation++)"
    LEASED --> PREPARING: "Load snapshot / profile / clock"
    PREPARING --> EXECUTING: "AgentRunner.runAs() returns agentRunId"
    EXECUTING --> EXECUTION_TERMINAL: "Reconcile collects output + trace + artifacts"
    LEASED --> PENDING: "Lease expired before dispatch"
    PREPARING --> PENDING: "Lease expired before agentRunId attached"
    EXECUTING --> FINAL: "Lease expired after dispatch -> OUTCOME_UNKNOWN"
    PENDING --> FINAL: "Cancel / Budget exhausted -> NOT_EXECUTED"

    EXECUTION_TERMINAL --> GRADING: "Grading worker claims trial"
    GRADING --> FINAL: "Persist EvalGradingEntity + TaskResult"
    FINAL --> GRADING: "Re-grade API (new EvalGradingEntity, immutable history)"
```

---

## 3. 核心模型与契约重构

> **core-ng 约束提醒**：以下所有新增/修改的持久化实体、JSON Payload 与 WebService DTO 必须严格遵守 `AGENTS.md` 规范——禁止 `Object` 与 `Map<String, Object>`，持久化实体禁止基本类型（使用 `Boolean`/`Integer`/`Long`/`Double`），带默认值的字段加 `@NotNull`，`@DBEnumValue` 与 `@Property` 严格分离，异构动态配置统一序列化为 `String`（`configJson` / `argsJson`）。

### 3.1 标准化轨迹与统一评分上下文 (`EvalTrajectory` & `GradingContext`)

1. **轨迹采集映射**：`EvalAgentRunGateway` 在 `toOutcome(AgentRun run)` 中除 `output` 和 `tokenUsage` 外，完整读取 `run.traceId`、`run.transcript`（`List<TranscriptEntry>`，见 `TranscriptEntry.java:8-22`）及 `run.artifacts`，转换为内部标准结构 `EvalBodies.EvalTrajectory`，写入 `eval_trials.trace_json` 和 `eval_trials.artifacts_json`。
2. **标准数据结构（`EvalBodies` 扩展）**：

```java
public static class EvalTrajectory {
    public String traceId;
    public Integer turnCount;
    public List<TrajectoryStep> steps;
    public List<ToolCallRecord> toolCalls;
}

public static class TrajectoryStep {
    public Integer stepIndex;
    public Integer turnIndex;
    public String timestamp;
    public String role;          // USER | ASSISTANT | TOOL | SYSTEM
    public String content;
    public String toolName;
    public String toolArgsJson;
    public String toolStatus;
    public String toolResult;
}

public static class ToolCallRecord {
    public Integer sequenceIndex;
    public Integer turnIndex;
    public String toolName;
    public String argsJson;
    public String status;
    public String result;
}
```

3. **脱敏与大小保护**：单条 `toolResult` / `content` 沿用 `AgentRunBuilder.MAX_TRANSCRIPT_RESULT_LENGTH`（10240 字符）截断保护，避免超大工具输出撑爆 `trace_json`；`trace_json` 与 `artifacts_json` 只存评估结果，不回传给被测 Agent。
4. **统一评分上下文 (`GradingContext`)**：

```java
public record GradingContext(
    EvalBodies.CaseBody evalCase,
    EvalBodies.CandidateSnapshotBody snapshot, // 仅脱敏元信息（systemPrompt/model/tools清单），不含凭证
    EvalEnums.ExecutionResult executionResult,
    String actualOutput,
    EvalBodies.EvalTrajectory trajectory,
    String artifactsJson,
    EvalBodies.TrialUsage usage,
    Long durationMs,
    String graderSuiteId
) {}
```

### 3.2 Dataset & EvalCase v2 兼容演进

保持 v1 JSONL 100% 向后兼容，新增字段均为可选：

1. **解耦 `grader_refs`（P1-1）**：
   - `EvalDatasetParser` 中 `grader_refs` 从“必填非空数组”改为**可选**。
   - 适用规则（`applicable(suite, caseBody)`）：
     1. 若 `case.graderRefs` 非空，按显式列表匹配 suite 中的 grader；
     2. 若 `case.graderRefs` 为空或未传，自动匹配 suite 中所有 `defaultApplicable != false` 且满足 `tagFilter`（若 grader 配置了 `tagFilter`，则要求 `case.metadata.tags` 与其有交集）的 graders。
   - `EvalSpecService.validateCoverage()` 校验每个被选中的 case 在当前 `GraderSuite` 下至少命中 1 个 `required` grader，以及该 grader 所需的 `reference` 字段（如 `EXACT` 需要 `reference.output`/`answers`，`TRAJECTORY_MATCH` 需要 `reference.trajectory`，`GROUNDEDNESS` 需要 `reference.contextDocuments` 或非空工具返回）。
2. **`CaseReference` 扩展**：
   - 新增 `List<ExpectedToolCall> trajectory`：`toolName`（必填）、`argsJson`（可选 JSON 字符串）、`argMatchMode`（`EXACT | SUBSET | IGNORE`，默认 `SUBSET`）。
   - 新增 `List<String> contextDocuments`：供 `GROUNDEDNESS` 在纯文本 RAG 场景校验幻觉。
3. **`CaseInput` 多轮扩展**（Phase 3 启用执行，Phase 1 可先预留 Schema 校验）：
   - `mode`：`SINGLE_TURN`（默认） | `SCRIPTED_TURNS` | `SIMULATED_SCENARIO`。
   - `turns`：`List<String>`（用于 `SCRIPTED_TURNS` 固定多轮输入）。
   - `scenario`：`ConversationScenario`（`startingPrompt`, `conversationPlan`, `userPersona`, `maxUserTurns`）。

### 3.3 插件化 `EvalGrader` SPI 与内置 Agent 评分器体系

#### 1. 包结构与 SPI

将 `ai.core.server.evaluation.grading` 重构为 SPI 架构：

- `EvalGrader` 接口：
  - `EvalEnums.GraderKind kind()`
  - `void validateDefinition(EvalBodies.GraderDefinition definition)`
  - `List<String> validateCaseRequirements(EvalBodies.GraderDefinition definition, EvalBodies.CaseBody evalCase)`
  - `EvalBodies.GraderResult grade(EvalBodies.GraderDefinition definition, GradingContext context)`
- `EvalGraderRegistry`：在 `EvaluationModule.initialize()` 注册全部内置 `EvalGrader` 实现，替代 `EvalGraderEngine` 的硬编码 `switch`。
- `GraderDefinition` 瘦身与兼容：
  - 公共字段：`id`, `kind`, `required`, `mode`, `failMax`, `passMin`, `metricName`, `defaultApplicable`, `tagFilter` (`List<String>`), `configJson` (`String`)。
  - 兼容读取：若 `configJson` 为空且旧字段 `normalization`/`pattern`/`contains` 存在，解析层自动归一转换，保证老 GraderSuiteRevision 无需数据迁移即可正常重跑与对比。

#### 2. 内置 Grader 矩阵（对标 Azure + Google）

| 类别 | `GraderKind` | 核心 `configJson` 参数 | 评分逻辑与输出 | 参考依赖 |
|---|---|---|---|---|
| **确定性输出** | `EXACT` / `CONTAINS` / `REGEX` / `JSON_ASSERTION` | `normalization`、`pattern`、`contains` 等 | 100% 保留 v1 逻辑与正则 ReDoS 防护 | 现有 `EvalGraderEngine` |
| **确定性轨迹** | `TRAJECTORY_MATCH` | `matchMode` (`EXACT` / `IN_ORDER` / `ANY_ORDER` / `PRECISION_RECALL`)、`defaultArgMatchMode` (`EXACT` / `SUBSET` / `IGNORE`)、`ignoredTools` (`List<String>`) | 对比 `context.trajectory().toolCalls` 与 `reference.trajectory`：<br>- `EXACT`：工具序列与参数严格一致，score 0/1<br>- `IN_ORDER`：期望工具按相对顺序全部出现（允许中间穿插额外调用）<br>- `ANY_ORDER`：忽略顺序只要期望工具集全部命中<br>- `PRECISION_RECALL`：计算 Tool F1 作为 `score`，同时输出 `metrics`（`tool_precision`、`tool_recall`、`step_count`） | Google ADK Trajectory Metrics |
| **模型 Judge（通用 Rubric）** | `LLM_RUBRIC` | `modelAlias`、`expectedRouteFingerprint`、`rubricPrompt`、`scale` (`BINARY` / `LIKERT_5`)、`useCaseRubric` (`Boolean`)、`timeoutSeconds` | 结合 `suite` 静态 rubric 与 `case.reference.rubric`，经 `DecisionProvider` 对 `input` + `actualOutput` + `trajectory` 摘要进行 1–5 分制（映射为 `0.0, 0.25, 0.5, 0.75, 1.0`）或二值评分，返回 `score`、`feedback`（Judge 理由）与 `judgeUsage` | Google `rubric_based_final_response_quality_v1` |
| **模型 Judge（工具调用质量）** | `TOOL_CALL_ACCURACY` | `modelAlias`、`expectedRouteFingerprint`、`checkOutputUtilization`、`maxRedundantCalls` | 综合 `snapshot` 中声明的可用工具列表、`input`、`trajectory.toolCalls` 与 `actualOutput`，评估：<br>1. 工具选择相关性<br>2. 参数 schema 与上下文取值正确性<br>3. 工具返回值是否被正确吸收到最终回答（Output Utilization）<br>4. 冗余/死循环调用惩罚 | Azure `ToolCallAccuracyEvaluator` + Google `rubric_based_tool_use_quality_v1` |
| **模型 Judge（意图与指令遵循）** | `INTENT_RESOLUTION` / `TASK_ADHERENCE` | `modelAlias`、`expectedRouteFingerprint`、`timeoutSeconds` | Built-in 标准化 Prompt 模板：<br>- `INTENT_RESOLUTION`：评估 Agent 是否识别并解决用户根本诉求<br>- `TASK_ADHERENCE`：将 `snapshot.systemPrompt` 与 `trajectory`/`actualOutput` 对照，检测是否越权、遗漏 SOP 或违反约束 | Azure `IntentResolution` / `TaskAdherence` |
| **模型 Judge（幻觉/依据性）** | `GROUNDEDNESS` | `modelAlias`、`expectedRouteFingerprint`、`groundingSource` (`AUTO` / `TOOL_RESULTS` / `CONTEXT_DOCS`) | 检查 `actualOutput` 中的事实陈述是否严格有 `trajectory.toolCalls[].result` 或 `reference.contextDocuments` 支撑，识别未Grounded 编造 | Google `hallucinations_v1` |
| **脚本** | `PYTHON_SCRIPT` | `entrypoint`、`timeoutSeconds`、`outputSchema` | 沿用 v1 设计中 K8s unbound Job 沙箱契约（Phase 3 交付，在此之前 preflight 明确拒绝） | v1 §4.5–§4.6 |

#### 3. 模型 Judge 的工程约束（复用 `DecisionProvider` + 路由指纹）

- **不直接调裸 `LLMProvider`**：所有模型 Judge 统一封装 `EvalDecisionJudgeGateway`，复用 `core.ai` 的 `DecisionProvider`（使用 `DecisionQuestion` 的 `NOUL` / `CHOICE` / `SCORE` 结构化响应，禁止自由文本解析失败后猜分）以及 `GatewayRoutingEngine`。
- **路由指纹防漂移（借鉴 `QualityDecisionGateway.java:81-107`）**：创建 `GraderSuite` 时记录当前 `modelAlias` 在 `GatewayEndpointType.DECISION` 下的 `expectedRouteFingerprint` 并写入 `GraderSuite.fingerprint`；执行评分时若实际路由发生漂移（`ROUTE_DRIFT`）或协议校验失败，**fail-closed 记为 `GradingStatus.ERROR`**，绝不伪装成 `FAIL` 或低分。
- **预算与并发隔离**：Judge 池与 Agent 执行池分离，受独立并发度与超时限制，防止慢 Judge 阻塞 Agent Trial 调度。

### 3.4 执行 Profile 策略化 (`EvalExecutionProfile`)

将 `EvalSnapshotBuilder` 中的硬编码校验抽象为 `EvalExecutionProfile` 策略，并分阶段开放：

1. **`OFFLINE_TEXT`**（现有）：仅无工具 `AGENT` / `LLM_CALL`，`memory = false`。
2. **`MOCK_TOOLS`**（Phase 2 重点交付，性价比最高）：
   - **Snapshot 阶段**：允许 Agent 配置 `tools` / `skillIds` / `subAgentIds`（仅冻结可见工具定义清单与 schema hash 到 `CandidateSnapshotBody.declaredTools`），**禁止**直接访问未注册 Mock 的真实外部依赖。
   - **执行拦截**：通过 `AgentRunBuilder` 为评估 Run 注入专用 `EvalMockToolProvider`（包装或替换真实工具执行器）。Mock 响应来源按优先级匹配：
     1. `case.environment.mockResponses`（Case 级精确/正则/子集参数匹配表）
     2. `dataset` 共享 Fixture Mock 规则（按 `fixtureRef` 加载）
     3. 若配置了 `strictMock = true` 且未命中 Mock 规则，返回明确错误信息给 Agent 而不是穿透到真实外部 API（严禁产生真实外部副作用）。
   - **Mock 命中情况同步记录到 `EvalTrajectory`**（标记 `toolStatus = "MOCKED"`），保证轨迹可读、可复现。
3. **`ISOLATED_SANDBOX`**（Phase 3）：
   - 复用 `SandboxService`（`core-ai-server/src/main/java/ai/core/server/sandbox/SandboxService.java`），每 Trial 独立创建隔离 Sandbox，挂载 `case.environment.fixtureRef` 对应的只读初始文件，强制校验无外网且清理失败则将 Trial 标为 `PLATFORM_ERROR / UNMEASURED`（遵循 v1 C16/C22 约束）。

### 3.5 时钟冻结打通 (P1-4a)

- 在 `EvalAgentRunGateway.start(...)` 与 `AgentRunner` / `ExecutionContext` 之间增加受控评估参数传递（例如内部变量 `ExecutionContext` 时钟字段或 `AgentRunParams` 内部属性 `evaluationClock`）。
- 优先取 `case.environment.clock`，缺省取 `spec.defaultEvaluationClock`（ISO-8601），确保 `system.time` 等时间模板变量在基准 Run 与候选 Run 中严格一致。

---

## 4. 非阻塞调度、独立 Re-grading 与执行层修复

### 4.1 消除 `Thread.sleep` 线程阻塞 (P1-4b)

将 `EvalSchedulerJob`（当前固定 8 线程 + `EvalAgentRunGateway.await` 阻塞 sleep）重塑为**无阻塞状态机调度**：

1. **Dispatch（轻量派发）**：
   - `EvalSchedulerJob` 按 `spec.agentConcurrency - activeCount` 认领 `PENDING` Trial。
   - 调用 `gateway.start(...)`（纯异步提交到 `AgentRunner`，毫秒级返回 `agentRunId`）。
   - 更新 Trial 为 `EXECUTING`（写入 `agent_run_id`、`started_at`、`lease_until = trialDeadline + grace`）后**立刻归还线程**，不再原地 `Thread.sleep`。
2. **Reconcile（批量对账）**：
   - `EvalSchedulerJob` 每次 tick 批量查询 `status = EXECUTING` 且属于活跃 Run 的 Trial（按 `agent_run_id` 批量查 `AgentRunStore`）。
   - 若 `AgentRun` 已进入终态（`COMPLETED / FAILED / TIMEOUT / CANCELLED / REJECTED`）：采集 `output`、`transcript`、`artifacts`、`tokenUsage`、`traceId` 写入 Trial 并推进至 `EXECUTION_TERMINAL`。
   - 若超过 `lease_until` 仍未终态：调用 `gateway.cancel(agentRunId)`，标记 `OUTCOME_UNKNOWN / UNMEASURED`（保留 v1 不自动重放有潜在外部副作用 Trial 的原则）。
3. **Grade（独立评分池）**：
   - 新增 `EvalGradingExecutor`（独立线程池，例如 8–16 线程专门处理 CPU/IO 型 Grader，包括 `DecisionProvider` 网络调用）。
   - Claim `status = EXECUTION_TERMINAL`（或 Re-grade 队列）的 Trial，执行 `EvalGraderRegistry`，写入 `EvalGradingEntity` 后更新 `eval_trials.grading_json`、`active_grading_id`、`task_result` 并推进 `FINAL`，触发 `runService.finalizeIfDone()`。

### 4.2 独立 Re-grading 机制 (P1-2)

- **入口**：`POST /api/evaluations/:id/runs/:runId/regrade`（请求体含 `graderSuiteId`、`requestKey`、`experimentLabel`）。
- **前置校验**：仅允许对 `run.status` 为终态（`COMPLETED` / `COMPLETED_WITH_ERRORS` / `CANCELLED` / `BUDGET_EXHAUSTED`）且存在 `EXECUTION_TERMINAL` / `FINAL` Trial 的 Run 发起。
- **不覆盖历史基线原则**：
  - 每次 Re-grade 创建一条新的派生 `EvalRunEntity`（`run_mode = 'REGRADE'`，`regrade_of_run_id = sourceRunId`，`snapshot_id = sourceRun.snapshotId`，新的 `spec_id` 对应新 `graderSuiteId`），**不修改原 Run 的 `report_json` 与原 `eval_trials` 行**，仅基于原 Trial 的不可变 `actual_output + trace_json + artifacts_json` 在 `eval_gradings` 中插入新评分记录并生成新 Run 的独立 `EvalReport`。
  - 这样做既复用 `agent_run` 结果（零 Agent 重跑成本），又天然兼容现有 `EvalComparator`（可以用同一份模型输出直接对比两套 Grader 的一致性）且绝对不破坏历史 Baseline 不可变性。

### 4.3 顺手清理的 v1 遗留缺陷 (P1-4c)

1. 移除 `EvalTrialExecutor.java:158-169` 中对非 `SUCCEEDED` Trial 的重复 `NOT_RUN_TARGET_FAILED` 结果重建，统一由 `EvalGraderEngine` / `EvalGradingExecutor` 内聚处理。
2. 补齐 `GradingBundle.graderSuiteId` 赋值（`EvalGraderEngine.java:32` 当前设为 `null`）。
3. 补齐 `eval_audit_events` 写入：在 `create`、`importDataset`、`startRun`、`cancel`、`chooseBaseline`、`regrade` 关键节点落审计记录。

---

## 5. 指标聚合、连续分统计与成本核算

### 5.1 `GraderReport` 连续分扩展 (P1-4d)

保留现有 `pass / fail / indeterminate / error / notRunTargetFailed / passRate`，在 `EvalBodies.GraderReport` 中增加连续分分布字段：

- `Double meanScore`（仅对 `COMPLETED` 且 `score != null` 的结果求均值）
- `Double p50Score`、`Double minScore`、`Double maxScore`
- `List<MetricSummary> metricSummaries`（对 `GraderResult.metrics` 按 `name` 聚合均值，如 `tool_precision`、`tool_recall`、`step_count`；DTO 使用 `List<MetricSummaryView>`，严禁使用 `Map<String, Object>`）

### 5.2 成本核算接入 `ModelPricingService`

- `EvalBodies.TrialUsage` 扩展：`model`、`resolvedModel`、`providerId`、`cachedInputTokens`、`targetCostUsd`、`judgeInputTokens`、`judgeOutputTokens`、`judgeCostUsd`、`simulatorCostUsd`。
- `EvalReportBuilder` 注入 `ModelPricingService`（`core-ai-server/src/main/java/ai/core/server/trace/service/ModelPricingService.java`）：
  - 调用 `modelPricingService.resolve(...)` 计算每个 Trial 的被测模型成本与 Judge 成本。
  - `RunReport` 分别输出 `targetCostUsd`、`judgeCostUsd`、`simulatorCostUsd`、`totalCostUsd`，以及 `costCoverage`（成功计价的 Trial 占比）。只有当所有已执行 Trial 均成功解析价格时 `costKnown = true`，否则为 `false` 并保留已测部分之和与覆盖率说明。

### 5.3 `EvalComparator` 多维配对比较

1. **主指标保持**：继续以 `TaskResult` 的 Case 级成功率为核心配对对象，输出 `meanDelta` 与 95% Bootstrap CI。
2. **新增 `graderDeltas: List<GraderDelta>`**：对基准与候选共享的每个 `graderId`，按 Case 配对计算 `baselineMeanScore`、`candidateMeanScore`、`meanDelta`、Bootstrap 95% CI 与退化 Case 数。即使 `TaskResult` 均通过（例如都超过 `passMin = 0.8`），也能直观暴露 `TOOL_CALL_ACCURACY` 从 `0.95` 降到 `0.82` 的隐性退步。
3. **可比性分级延续**：若两个 Run 使用了不同路由指纹的 Judge（`ROUTE_DRIFT`）或不同 `GraderSuite`，`EvalComparator` 明确标为 `INCOMPATIBLE` 或 `EXPLORATORY` 并给出差异列表。

---

## 6. 多轮仿真 (`UserSimulator`) 与生产闭环

### 6.1 `ConversationScenario` + `UserSimulator`（Phase 3）

对标 Google ADK 的多轮评估架构：

1. **核心组件**：
   - `ConversationScenario`：定义 `startingPrompt`（首轮开场白）、`conversationPlan`（用户目标与隐藏条件，如“先查北京天气，若下雨再问是否需要改签高铁”）、`userPersona`（用户性格/专业度，如 `IMPATIENT_NOVICE` / `EXPERT`）、`maxUserTurns`（默认 5，上限 15）。
   - `UserSimulator`：基于独立无业务工具的 `DecisionProvider` / `LLMProvider` 实现，输入为 `conversationPlan + userPersona + 截至当前的对话历史`，输出下一句真实自然语言用户输入，或在目标达成/死循环时输出结构化控制信号 `[GOAL_REACHED]` / `[ABORT]`。
2. **安全隔离边界**：
   - `UserSimulator` **严格禁止**读取 `reference.output`、`reference.trajectory`、`reference.assertions` 与 `Grader` 提示词，防止用户模拟器把标准答案“剧透”给被测 Agent。
   - 整个多轮对话的每一轮调用合并为一条连续的 `EvalTrajectory`（通过 `turnIndex` 区分轮次），供 `TRAJECTORY_MATCH`、`INTENT_RESOLUTION` 等评分器联合评估。
   - 多轮对话产生的模拟器 Token 与费用单独记入 `simulatorUsage`，与被测 Agent 成本隔离展示。

### 6.2 生产 Trace 一键导入 Golden Case（Phase 3）

效仿 Google ADK `adk web` 的会话转评估集能力：

- **接口**：`POST /api/evaluations/:id/dataset-imports/from-runs`
- **流程**：
  1. 用户在界面勾选 1 个或多个历史成功的 `agentRunIds`（来自 `AgentRunStore`，需通过当前用户对源 AgentRun 的可见性权限校验）。
  2. 平台读取 `AgentRun.input`、`AgentRun.output`、`AgentRun.transcript`，自动提取：
     - `input.text` ← `AgentRun.input`
     - `reference.output` ← `AgentRun.output`
     - `reference.trajectory` ← 从 `transcript` 过滤提取所有工具调用及参数（默认 `argMatchMode = SUBSET`）
  3. 自动生成新 `DatasetRevision`（默认 `split = DEV`，支持用户下载/编辑 JSONL 或在前端微调 `reference` 后确认入库）。

### 6.3 线上抽样 Continuous Eval（Phase 3）

对标 Azure AI Foundry 的 Continuous Evaluation：

- **独立模型 `OnlineEvalPolicy`**：绑定 `agentId`、`graderSuiteId`（preflight 强制校验仅允许 **Reference-free Grader**，如 `INTENT_RESOLUTION`、`TASK_ADHERENCE`、`TOOL_CALL_ACCURACY`、`GROUNDEDNESS`）、`sampleRate`（如 `0.05`）、`dailyBudgetUsd`（日预算熔断阈值）。
- **执行机制**：后台定时任务 `OnlineEvalSchedulerJob` 周期扫描近期 `COMPLETED` 且未抽样过的生产 `AgentRun`，按采样率写入 `eval_online_samples` 并投递到 `EvalGradingExecutor` 异步评分。
- **严密隔离**：线上抽样结果存入独立表 `eval_online_samples`，**绝不混入离线正式 `EvaluationRun` 和 Baseline**；发现低分样本时，支持在 UI 一键点击“转为离线回归 Case”，反哺离线测试集增长。

---

## 7. 数据库迁移、API 与 core-ng 契约

### 7.1 Flyway 增量迁移方案

当前最新迁移脚本为 `V72__async_invocations_and_kafka.sql`（核对自 `core-ai-server-db-migration/src/main/resources/db/migration`）。**严禁修改已应用的 `V48__agent_evaluation.sql`**，新增增量迁移脚本（拟命名为 `V73__agent_evaluation_v2.sql`，具体版本号以实施合入时为准）：

```sql
-- V73__agent_evaluation_v2.sql (Proposal)

-- 1. eval_runs 增加运行模式与 regrade 溯源
ALTER TABLE app.eval_runs
    ADD COLUMN IF NOT EXISTS run_mode TEXT NOT NULL DEFAULT 'OFFLINE',
    ADD COLUMN IF NOT EXISTS regrade_of_run_id TEXT;

CREATE INDEX IF NOT EXISTS eval_runs_regrade_idx
    ON app.eval_runs (regrade_of_run_id)
    WHERE regrade_of_run_id IS NOT NULL;

-- 2. eval_trials 增加轮次、当前有效评分指针、独立成本明细及非阻塞对账索引
-- 注: trace_json 与 artifacts_json 已在 V48 中创建，v2 直接启用读写
ALTER TABLE app.eval_trials
    ADD COLUMN IF NOT EXISTS turn_count INTEGER,
    ADD COLUMN IF NOT EXISTS active_grading_id TEXT,
    ADD COLUMN IF NOT EXISTS simulator_usage_json JSONB,
    ADD COLUMN IF NOT EXISTS judge_usage_json JSONB;

CREATE INDEX IF NOT EXISTS eval_trials_executing_agent_run_idx
    ON app.eval_trials (status, agent_run_id)
    WHERE status = 'EXECUTING';

-- 3. Phase 3 线上抽样 Continuous Eval（可单独拆至后续迁移）
CREATE TABLE IF NOT EXISTS app.eval_online_policies
(
    id               TEXT PRIMARY KEY,
    evaluation_id    TEXT             NOT NULL,
    agent_id         TEXT             NOT NULL,
    grader_suite_id  TEXT             NOT NULL,
    enabled          BOOLEAN          NOT NULL DEFAULT FALSE,
    sample_rate      DOUBLE PRECISION NOT NULL,
    daily_budget_usd DOUBLE PRECISION NOT NULL,
    updated_by       TEXT             NOT NULL,
    updated_at       TIMESTAMPTZ      NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS eval_online_policies_eval_unique
    ON app.eval_online_policies (evaluation_id);

CREATE TABLE IF NOT EXISTS app.eval_online_samples
(
    id              TEXT PRIMARY KEY,
    policy_id       TEXT        NOT NULL,
    evaluation_id   TEXT        NOT NULL,
    agent_run_id    TEXT        NOT NULL,
    grader_suite_id TEXT        NOT NULL,
    status          TEXT        NOT NULL,
    task_result     TEXT,
    grading_json    JSONB,
    judge_usage_json JSONB,
    error           TEXT,
    created_at      TIMESTAMPTZ NOT NULL,
    completed_at    TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS eval_online_samples_unique_run
    ON app.eval_online_samples (policy_id, agent_run_id);
CREATE INDEX IF NOT EXISTS eval_online_samples_eval_created_idx
    ON app.eval_online_samples (evaluation_id, created_at DESC NULLS LAST);
```

### 7.2 WebService API 扩展与 core-ng 契约检查

在 `EvaluationWebService`（`core-ai-api/src/main/java/ai/core/api/server/evaluation/EvaluationWebService.java`）新增端点：

| 方法 | 路径 | 用途 | 交付阶段 |
|---|---|---|---|
| `POST` | `/api/evaluations/:id/runs/:runId/regrade` | 对已有 Run 的不可变输出使用新 GraderSuite 重评（返回新派生 `RunView`，HTTP 202） | Phase 2 |
| `GET` | `/api/evaluations/:id/graders/catalog` | 获取内置 Grader 类型清单、默认模板与配置 JSON Schema 说明 | Phase 2 |
| `POST` | `/api/evaluations/:id/dataset-imports/from-runs` | 从生产 `agentRunIds` 提取输入与轨迹，生成 Golden `DatasetRevisionView` | Phase 3 |
| `PUT` | `/api/evaluations/:id/online-policy` | 配置/启停线上抽样策略 | Phase 3 |
| `GET` | `/api/evaluations/:id/online-policy` | 查询线上抽样策略 | Phase 3 |
| `GET` | `/api/evaluations/:id/online-samples` | 分页查询线上抽样评测结果与低分列表 | Phase 3 |

**core-ng 强约束落地清单**：
1. **DTO 命名防重**：鉴于 `2.0.330` 启动报错教训（v1 附录 D.4：`ListRunsRequest` 等简单类名冲突导致启动失败），所有新增 Request/Response/View 类一律使用 `Eval` 专属前缀（例如 `EvalRegradeRunRequest`、`EvalImportFromRunsRequest`、`EvalGraderCatalogResponse`、`EvalTrajectoryView`、`EvalToolCallView`、`EvalMetricSummaryView`）。
2. **禁止 `Object` 与基本类型**：所有 View 内部使用 `String`（如 `configJson` / `argsJson`）、`List<T>`、`Map<String, String>`；数值和布尔字段全用包装类（`Double`、`Integer`、`Long`、`Boolean`），有默认值必须加 `@NotNull`。
3. **Enum 严格分离**：DB 域枚举（如 `EvalEnums.Profile`、`EvalEnums.GraderKind`）仅用于内部实体（`@DBEnumValue`），WebService DTO 若需枚举单独定义带 `@Property(name = "...")` 的 `*View` 枚举并做显式转换。
4. **Module 绑定顺序**：在 `EvaluationModule.initialize()` 中严格按依赖顺序绑定：`ModelPricingService`（或跨模块注入）/ `DecisionProvider` → `EvalGraderRegistry` → `EvalGrader` 实现 → `EvalGraderSuiteService` → `EvalSnapshotBuilder` → `EvalReportBuilder` → `EvalRunService` / `EvalRegradeService` → `EvalGradingExecutor`。

---

## 8. 分阶段重构实施计划（Roadmap & Verification）

为控制风险并确保现有 `2.0.332` 已上线能力不回退，重构分为 3 个独立可交付的 Phase：

```mermaid
flowchart LR
    P1["Phase 1: 底座重构与轨迹打通 (1-2周)"] --> P2["Phase 2: Agent 核心评测与Mock执行 (2-3周)"]
    P2 --> P3["Phase 3: 沙箱、多轮仿真与生产闭环 (2-3周)"]
```

### Phase 1：底座重构、非阻塞调度与轨迹打通（P0，预计 1–2 周）

**改造内容**：
1. **轨迹采集落库**：扩展 `EvalAgentRunGateway.Outcome` 采集 `transcript` / `artifacts` / `traceId`，实现 `TranscriptEntry -> EvalTrajectory` 映射，写入 `eval_trials.trace_json` / `artifacts_json`；在 `TrialDetailView` 暴露轨迹数据。
2. **透传 `evaluationClock`**：将 `case.environment.clock` / `spec.defaultEvaluationClock` 经 `EvalTrialExecutor` → `EvalAgentRunGateway` → `AgentRunner` 写入 `ExecutionContext`。
3. **Grader SPI 重构**：引入 `EvalGrader` 接口、`EvalGraderRegistry`、`GradingContext` 与 `configJson`，将现有 4 种确定性 Grader 迁入 `grading/deterministic/`，保持 100% 行为与旧 JSON 兼容。
4. **解除 `grader_refs` 强绑定**：`EvalDatasetParser` 允许省略 `grader_refs`，`applicable()` 支持 suite 默认适用规则 + `tagFilter`。
5. **非阻塞调度与缺陷清理**：`EvalSchedulerJob` 拆为 Dispatch + Reconcile，移除 `EvalAgentRunGateway.await()` 的 `Thread.sleep`；新增独立 `EvalGradingExecutor`；删除 `EvalTrialExecutor.java:158-169` 重复覆盖逻辑；补写 `bundle.graderSuiteId` 与 `eval_audit_events`。

**验收标准**：
- `./gradlew :core-ai-server:test --tests "ai.core.server.evaluation.*"` 全量通过（含带 `CORE_AI_PG_TEST_URL` 的 PG 存储测试）。
- `EvaluationWebServiceContractTest` 与 `SpaRoutesTest` 通过。
- `./gradlew :core-ai-server:checkstyleMain :core-ai-server:pmdMain :core-ai-server:spotbugsMain` 通过。
- 使用 v1 原版无工具 Agent JSONL + 旧 GraderSuite 执行完整回归，报告指标与 v1 100% 一致，且 `eval_trials.trace_json` 正确记录轨迹。

### Phase 2：Agent 核心评测能力（P0/P1，预计 2–3 周）

**改造内容**：
1. **轨迹确定性评分**：实现 `TrajectoryMatchGrader`（`EXACT`、`IN_ORDER`、`ANY_ORDER`、`PRECISION_RECALL`）与 `EvalDatasetParser` 对 `reference.trajectory` 的解析。
2. **模型 Judge 体系**：实现 `EvalDecisionJudgeGateway`（基于 `DecisionProvider` + 路由指纹校验）以及 `LlmRubricGrader`、`ToolCallAccuracyGrader`、`IntentResolutionGrader`、`TaskAdherenceGrader`、`GroundednessGrader`。
3. **`MOCK_TOOLS` 执行 Profile**：扩展 `EvalExecutionProfile`、`EvalSnapshotBuilder`（允许冻结带工具 Agent 的工具清单）与 `EvalMockToolProvider`（隔离真实业务副作用）。
4. **独立 Re-grading**：落地 `V73` 迁移（`run_mode`、`regrade_of_run_id`、`active_grading_id` 等）、`EvalRegradeService` 与 `POST .../regrade` 接口。
5. **连续分、成本与前端可视化**：`EvalReportBuilder` 接入 `ModelPricingService` 与 `meanScore / p50Score` 聚合；`EvalComparator` 增加 `graderDeltas`；前端 `EvaluationDetail.tsx` / `EvaluationRun.tsx` 新增轨迹时间线展示、Tool Call 对比视图与 Grader 连续分分布。

**验收标准**：
- 端到端单测/集成测：对带工具的 Agent 运行 `MOCK_TOOLS` 评估，验证真实工具未被调用、`EvalTrajectory` 完整记录、`TRAJECTORY_MATCH` 与 `TOOL_CALL_ACCURACY` 正确打分。
- Re-grade 验收：对已有 Run 更换 `GraderSuite` 发起 regrade，断言 `AgentRunner` 调用次数为 0，原 Run 报告保持不可变。
- 路由漂移 fail-closed 单测：模拟 Judge 模型路由指纹变化，验证 `EvalDecisionJudgeGateway` 返回 `GradingStatus.ERROR` 而非低分。
- Flyway 全链迁移测试（`:core-ai-server-db-migration:flywayMigrate`）与前端 `npm run build` 通过。

### Phase 3：沙箱隔离、多轮仿真与生产闭环（P1/P2，预计 2–3 周）

> **实施级技术设计**：详见 [design-agent-evaluation-v2-phase3.md](design-agent-evaluation-v2-phase3.md)（含基线 `88ce28598` 源码核对差异、多轮仿真实施细节、生产闭环、沙箱隔离、`V74` 迁移、API 增量与 `D-P3-*` 决策台账）。

**改造内容**：
1. **`ISOLATED_SANDBOX` & `PYTHON_SCRIPT`**：对接 `SandboxService` + `StagedFile`（每 Trial 严格 reset + 无网校验）；对接 K8s unbound Job 执行受限 Python Grader。
2. **多轮仿真器**：实现 `ConversationScenario` 解析、`UserSimulator`（隔离 reference/oracle）与 `EvalMultiTurnRunner`。
3. **生产闭环**：实现 `POST .../dataset-imports/from-runs` 一键转 Golden Case，以及 `OnlineEvalPolicy` + `OnlineEvalSchedulerJob` 线上异步抽样与预算熔断。

**验收标准**：
- 多轮仿真 E2E：构造含澄清/追问计划的 `ConversationScenario`，验证 `UserSimulator` 驱动多轮对话并输出合并 `EvalTrajectory`，且不泄露参考答案。
- 沙箱隔离验收：验证文件读写变更不跨 Trial 泄漏，网络禁用生效。
- 线上抽样单测：验证达到 `dailyBudgetUsd` 后自动熔断停止抽样，且线上样本与离线 Baseline 表严格隔离。

---

## 9. 架构决策记录（ADR-16 ~ ADR-23）与待确认事项

### 9.1 新增架构决策记录（承接 v1 ADR-01 ~ ADR-15）

| ADR | 决策 | 理由 | 放弃的备选 | 影响范围 |
|---|---|---|---|---|
| **ADR-16** | `EvalGrader` SPI + `configJson` 替代扁平 `GraderDefinition` | 新增轨迹/Judge/脚本 Grader 时配置与实现高内聚，满足 core-ng 不使用 `Map<String, Object>` 的约束 | 在 `GraderDefinition` 持续堆叠可空字段 | `EvalBodies`、`grading/*`、`EvalGraderSuiteService` |
| **ADR-17** | 模型 Judge 复用 `DecisionProvider` + 路由指纹，不直连裸 `LLMProvider` | 利用结构化 `DecisionQuestion` 避免 JSON 解析脆性；通过 `expectedRouteFingerprint` 杜绝 Judge 静默漂移导致不可比 | 直接拼 Prompt 调 `LLMProvider` 并用正则解析打分 | `EvalDecisionJudgeGateway`、`EvalSpec` / `GraderSuite` 指纹 |
| **ADR-18** | `case.grader_refs` 改为可选，默认由 `GraderSuite` 驱动 | 数据集只聚焦任务输入与参考事实，新增评价维度无需重导数据集 | 延续 v1 每行强制绑定 `grader_refs` | `EvalDatasetParser`、`EvalGraderEngine`、`EvalSpecService` |
| **ADR-19** | 工具评测按 `MOCK_TOOLS` → `ISOLATED_SANDBOX` 渐进开放 | `MOCK_TOOLS` 零容器启动开销、确定性强，可覆盖 80% Tool Calling 回归；高隔离文件/代码任务再交由 Sandbox | 一步直接强推全部走 K8s Sandbox | `EvalSnapshotBuilder`、`AgentRunBuilder`、`EvalExecutionProfile` |
| **ADR-20** | Trial 调度拆分为非阻塞 Dispatch / Reconcile / Grading 三段式 | 彻底消除 `Thread.sleep` 占用工作线程问题，同时天然解耦 Agent 执行池与慢 Judge 池 | 扩大 `EvalSchedulerJob` 线程数硬扛阻塞等待 | `EvalSchedulerJob`、`EvalAgentRunGateway`、`EvalGradingExecutor` |
| **ADR-21** | Re-grading 创建 `run_mode='REGRADE'` 派生 Run，不覆写原 Run | 兼顾零成本复用已采集 Output/Trace 与历史 Baseline 报告的严格不可变性 | 原地覆盖 `eval_trials.grading_json` 和 `eval_runs.report_json` | `EvalRegradeService`、`V73` 迁移、Baseline 逻辑 |
| **ADR-22** | 保留 `TaskResult` 布尔主指标，新增按 Grader 维度的连续分均值与对比 | 既守住“不以软质量掩盖硬失败”底线，又能捕捉 1–5 分制 Judge 的渐进退步 | 用加权总分替代 `TaskResult` | `EvalReportBuilder`、`EvalComparator` |
| **ADR-23** | 线上 Continuous Eval 独立建表与独立预算，不混入离线 `EvaluationRun` | 生产流量分布随时间漂移且无固定参考集，不能充当受控回归测试基线 | 把线上抽样当成特殊 `EvalRun` 写入 `eval_runs` | `eval_online_policies`、`eval_online_samples` |

### 9.2 待确认事项（OPEN 台账）

| ID | 待确认事项 | 推荐默认值 | 状态 | 影响范围 |
|---|---|---|---|---|
| **Q-V2-01** | 模型 Judge 默认路由别名与费用归属：Judge 消耗算入触发评估的用户配额，还是平台公共评估预算？ | 算入触发 Run 的 `actorId` 配额（沿用 v1 Q5），Judge 成本在报告中单独列明 | `OPEN` | §3.3、§5.2、配额扣减 |
| **Q-V2-02** | `REGRADE` 派生的 Run 是否允许直接被选为新的 `Baseline`？ | 允许（前提是原 Execution 完整覆盖且新 GraderSuite 无 ERROR/INDETERMINATE），并在前端显式标注源自哪次历史执行 | `OPEN` | §4.2、Baseline Eligibility |
| **Q-V2-03** | `MOCK_TOOLS` 的 Mock 规则是否支持直接引用一段历史 `AgentRun` 的工具返回作为自动回放 Fixture？ | 支持“精确/子集参数匹配 Mock”为主，Phase 3 同步提供从 `AgentRun.transcript` 提取 Mock Fixture 模板 | `OPEN` | §3.4、§6.2 |
| **Q-V2-04** | 线上 Continuous Eval（Phase 3）默认采样率上限及 PII 脱敏要求 | 默认采样率上限 `10%`、单评估日预算默认 `$5.0`，复用 trace 脱敏管线后再送入 Judge | `OPEN` | §6.3、§9 隐私合规 |

---

## 附录：本次设计源码核对基线（2026-12-15）

以下路径均于 2026-12-15 在工作区核实存在，作为后续实施的精确锚点：

- 模块接线：`core-ai-server/src/main/java/ai/core/server/EvaluationModule.java`
- API 契约：`core-ai-api/src/main/java/ai/core/api/server/evaluation/EvaluationWebService.java`
- 状态与载体：`core-ai-server/src/main/java/ai/core/server/evaluation/domain/EvalEnums.java`、`EvalBodies.java`、`EvalTrialEntity.java`
- 数据解析与 Grader：`core-ai-server/src/main/java/ai/core/server/evaluation/service/EvalDatasetParser.java`、`EvalGraderSuiteService.java`、`grading/EvalGraderEngine.java`
- 执行与调度：`core-ai-server/src/main/java/ai/core/server/evaluation/service/EvalSnapshotBuilder.java`、`EvalSpecService.java`、`EvalRunService.java`、`EvalTrialExecutor.java`、`EvalAgentRunGateway.java`、`EvalSchedulerJob.java`
- 报告与对比：`core-ai-server/src/main/java/ai/core/server/evaluation/service/EvalReportBuilder.java`、`EvalComparator.java`
- 可复用基础设施：`core-ai-server/src/main/java/ai/core/server/domain/AgentRun.java`、`TranscriptEntry.java`、`run/AgentRunner.java`、`run/AgentRunBuilder.java`、`run/AgentRunStore.java`、`quality/QualityDecisionGateway.java`、`gateway/GatewayRoutingEngine.java`、`trace/service/ModelPricingService.java`、`sandbox/SandboxService.java`、`core-ai/src/main/java/ai/core/agent/ExecutionContext.java`
- 数据库基线：`core-ai-server-db-migration/src/main/resources/db/migration/V48__agent_evaluation.sql`（当前最新迁移为 `V72__async_invocations_and_kafka.sql`）
