# Core AI Server Agent 评估 v2 Phase 3 实施级技术设计

| 项目 | 内容 |
|---|---|
| 状态 | PROPOSED（实施级技术设计，未修改业务代码） |
| 文档版本 | v2.3-phase3 |
| 创建日期 | 2026-12-15 |
| 代码基线 | `origin/master 88ce28598`（Phase 1 `2.0.478`、Phase 2 `2.0.483` 已发布；最新迁移 `V73__agent_evaluation_v2.sql`） |
| 上游文档 | 总设计 [design-agent-evaluation-v2.md](design-agent-evaluation-v2.md)；v1 基线 [design-agent-evaluation.md](design-agent-evaluation.md) |
| 覆盖范围 | A. 多轮仿真（最高优先级，直接可实施粒度）；B. 生产闭环（实施契约级）；C. 沙箱隔离与脚本评分（集成契约级）；D. `V74` 迁移与 API 契约；E. 决策台账与用户已确认事项 |
| 事实与提案声明 | 文中标明 `file:line` 的“现状”均核对自基线 `88ce28598`；新增字段、状态、表结构、API 与类均为 Phase 3 提案 |

## 阅读指南

- **先核对基线差异**：读 §1（核对基线 `88ce28598` 时发现的总设计文档与源码事实冲突清单）。
- **核心实施模块**：读 §2（方向 A：多轮仿真 `ConversationScenario`、`UserSimulator`、代码级隔离、非阻塞多轮状态机、轨迹合并、独立计价与失败语义）。
- **闭环与安全隔离**：读 §3（方向 B：`from-runs` 导入与 `OnlineEvalPolicy` / `OnlineEvalSchedulerJob`）和 §4（方向 C：`ISOLATED_SANDBOX` 与 `PYTHON_SCRIPT` K8s Unbound Job）。
- **落地契约与拍板清单**：读 §5（方向 D：`V74` 幂等迁移与 WebService API 增量）和 §6（方向 E：`D-P3-01` ~ `D-P3-12` 决策台账与 `Q-P3-01` ~ `Q-P3-05` 已确认事项）。

---

## 1. 基线源码核对与总设计差异台账

在 `88ce28598` 基线上逐文件核对 [design-agent-evaluation-v2.md](design-agent-evaluation-v2.md) 时，发现以下 **9 处与当前源码事实的偏差或冲突**。本文严格建立在既有 Phase 1/2 落地代码之上，不擅自改写总设计文档正文，而是将差异逐条显式登记如下：

| 编号 | 维度 | 总设计文档表述 | 基线 `88ce28598` 源码事实 | Phase 3 处理方式 |
|---|---|---|---|---|
| **DIFF-01** | Flyway 迁移版本 | `design-agent-evaluation-v2.md:365,392-428` 仍称最新迁移为 `V72`，拟在 `V73` 建 `eval_online_*` | `V73__agent_evaluation_v2.sql:1-17` 已落地，仅变更 `eval_runs` 与 `eval_trials`，**未创建** `eval_online_policies` 与 `eval_online_samples` | Phase 3 迁移统一使用 **`V74`**，严禁修改 `V48` / `V73` |
| **DIFF-02** | `UserSimulator` Provider 抽象 | `design-agent-evaluation-v2.md:332` 写“基于 `DecisionProvider` / `LLMProvider` 实现” | `core-ai/src/main/java/ai/core/decision/DecisionProvider.java:3-7` 明确声明决策模型**不生成文本**（仅支持 `NOUL` / `CHOICE` / `SCORE` 结构化判决） | `UserSimulator` **强制使用 `LLMProvider`**（通过 `LLMProviders`），详见 §2.2 & `D-P3-02` |
| **DIFF-03** | `SIMULATED_SCENARIO` 层级归属 | `design-agent-evaluation-v2.md:83` Mermaid 将其画作 `EvalExecutionProfile` 分支；同文档 `§3.2.3 (204-207)` 又定义在 `CaseInput.mode` | `EvalEnums.java:45-47` 仅含 `OFFLINE_TEXT`、`MOCK_TOOLS`；`EvalBodies.java:26-29` `CaseInput` 尚未预留 `mode`/`turns`/`scenario`；`EvalDatasetParser.java:29,120-121` 强制 `input.text` 非空 | 明确 `CaseInput.mode` 与 `EvalExecutionProfile` **正交**，Phase 3 补齐 `CaseInput` 扩展，详见 §2.1 & `D-P3-01` |
| **DIFF-04** | `EvalGrader.grade` SPI 签名 | `design-agent-evaluation-v2.md:219` 写返回 `EvalBodies.GraderResult` | `EvalGrader.java:20` 实为 `Double grade(GraderDefinition, GradingContext, GraderResult)`，由 `EvalGraderEngine.java:118-119,178-200` 统一推导 `verdict` | `PythonScriptGrader` 适配既有 `Double` 返回签名，零破坏已有 10 个 Grader，详见 §4.2 & `D-P3-12` |
| **DIFF-05** | `simulatorCostUsd` 报表消费 | `design-agent-evaluation-v2.md:311-314` 要求 `EvalReportBuilder` 汇总 `simulatorCostUsd` 与 `costKnown` | `V73:12`、`EvalTrialEntity.java:30`、`PgTrialRow.java:53` 已建 `simulator_usage_json` 列，但 `EvalReportBuilder.java:113-119` 仅读 `usage.simulatorCostUsd`，未解析 `simulator_usage_json`，且 `costResolvedTrials` 未校验模拟器计价完整性 | Phase 3 补齐 `resolveSimulatorCost` 与完整性校验，详见 §2.6 & `D-P3-07` |
| **DIFF-06** | `ISOLATED_SANDBOX` 现有沙箱安全缺口 | `design-agent-evaluation-v2.md:256` 要求每 Trial 隔离沙箱、只读挂载、无网校验、清理失败判 `PLATFORM_ERROR` | 1. `KubernetesPodSpecBuilder.java:77-79` 仅打 label；`SandboxCRSpecBuilder.java:68-76` 未传 `networkEnabled`；`DockerSandboxProvider.java:206,212-217` 固定入 `networkName` 且整挂 `workspaceBase:/workspace:ro`<br>2. `SandboxService.java:313` 就绪后自动 `hubBinding.bind`，开放 MCP/API Hub<br>3. `SandboxFileService.java:308-325` 上传到可写文件系统<br>4. `RunSandboxReleaseScheduler.java:19,32-38` 延迟 60s 释放且吞掉清理异常 | 新增评估专用隔离创建入口（禁 Hub、禁暖池、禁持久化 Workspace、启动前无网探针、同步严格清理），详见 §4.1 & `D-P3-11` |
| **DIFF-07** | `KubernetesClient` 无 Job API | `design-agent-evaluation-v2.md:235,494` 要求 K8s Unbound Job 执行 `PYTHON_SCRIPT` | `KubernetesClient.java:68-250` 仅含 Pod / Service / PVC 方法；`SandboxModule.java:75-80,221-274` 未将 `KubernetesClient` 绑定为独立 Bean | 扩展 `KubernetesClient` 的 `batch/v1` Job 与 `ConfigMap` API 并独立暴露，详见 §4.2 |
| **DIFF-08** | 离线评估 `AgentRun` 混入生产表 | `design-agent-evaluation-v2.md:356` 扫描近期 `COMPLETED` 的生产 `AgentRun` | `EvalAgentRunGateway.java:46` 使用 `TriggerType.MANUAL` 调用 `AgentRunner.runAs`，写入同一张 `app.agent_runs`（`V27__agent_runs.sql:1-17`） | 新增 `TriggerType.EVALUATION` 隔离评估流量，防 `OnlineEvalSchedulerJob` 自循环采样，详见 §3.2 & `D-P3-09` / `Q-P3-02` |
| **DIFF-09** | 持久化层已无 Mongo 实体 | 历史设计涉及 Mongo 实体枚举 `@MongoEnumValue` | `evaluation`（`PgEvaluationStore` / `PgEvalRunStore`）与 `run`（`PgAgentRunStore`）已 100% 迁移至 PostgreSQL，`Pg*Row` 枚举列以 `String` 持久化并经 `EvalEnums.parse` 转换 | 新增表沿用 PG `Pg*Row` 模式；WebService DTO 严格遵守 `core-ng` 规则，详见 §3.3 |

---

## 2. 方向 A：多轮仿真（直接可实施级设计）

### 2.1 `ConversationScenario` 数据契约

#### 1. 归属层级与正交性

`ConversationScenario` 归属在 `EvalBodies.CaseBody.input`（即 `EvalBodies.CaseInput`）之下，与 `EvalSpecBody.profile`（`OFFLINE_TEXT` / `MOCK_TOOLS` / `ISOLATED_SANDBOX`）**完全正交**：
- `CaseInput.mode` 决定**交互形态**：单轮（`SINGLE_TURN`）、脚本多轮（`SCRIPTED_TURNS`）或动态仿真多轮（`SIMULATED_SCENARIO`）；
- `EvalExecutionProfile` 决定**被测 Agent 工具与环境隔离级别**。同一条 `SIMULATED_SCENARIO` Case 既可在 `OFFLINE_TEXT` 下测试多轮澄清，也可在 `MOCK_TOOLS` 下测试多轮带 Mock 工具调用，或在 `ISOLATED_SANDBOX` 下测试多轮文件编辑任务。

#### 2. Java 模型扩展

- `core-ai-server/src/main/java/ai/core/server/evaluation/domain/EvalEnums.java`（在 `EvalEnums.java:74` 前新增）：
  ```java
  public enum InputMode {
      SINGLE_TURN, SCRIPTED_TURNS, SIMULATED_SCENARIO
  }
  ```
- `core-ai-server/src/main/java/ai/core/server/evaluation/domain/EvalBodies.java:26-29` 扩展 `CaseInput` 并新增 `ConversationScenario`：
  ```java
  public static class CaseInput {
      public String mode;                     // null 视同 "SINGLE_TURN"
      public String text;                     // SINGLE_TURN 必填；其他模式必须为 null
      public List<String> turns;              // SCRIPTED_TURNS 必填；其他模式必须为 null
      public ConversationScenario scenario;   // SIMULATED_SCENARIO 必填；其他模式必须为 null
      public Map<String, String> variables;
  }

  public static class ConversationScenario {
      public String startingPrompt;           // JSONL: starting_prompt（必填，1..8000 字符）
      public String conversationPlan;         // JSONL: conversation_plan（必填，1..8000 字符）
      public String userPersona;              // JSONL: user_persona（可选，<=2000 字符）
      public Integer maxUserTurns;            // JSONL: max_user_turns（可选，默认 5，范围 1..15）
  }
  ```
- `EvalBodies.EvalSpecBody`（`EvalBodies.java:102-115`）新增 Spec 级冻结参数（**不放进单条 Case**，保证同一次 Run 内所有多轮 Case 使用一致的模拟器配置，确保 `EvalComparator` 可比性）：
  ```java
  public String simulatorModel;               // 冻结解析后的模拟器模型别名（仅当选中 Case 含 SIMULATED_SCENARIO 时必填/自动冻结）
  public Double simulatorTemperature;         // 默认 0.3，范围 [0.0, 1.0]
  ```

#### 3. 字段名映射、白名单同步与校验规则

遵循 Phase 2 `EvalDatasetParser.java:30-35` 与 `EvalDatasetExtensionParser.java:19-25` 既有习惯：**JSONL 规范采用 `snake_case`，白名单同时兼容 `camelCase`**，Java 字段采用 `camelCase`。

需同步更新的白名单：
1. `EvalDatasetParser.INPUT_FIELDS`（`EvalDatasetParser.java:29`）：
   - 现状：`Set.of("text", "variables", "attachments")`
   - 变更：`Set.of("text", "variables", "attachments", "mode", "turns", "scenario")`
2. `EvalDatasetExtensionParser`（`EvalDatasetExtensionParser.java:18-26`）新增：
   - `INPUT_MODES = Set.of("SINGLE_TURN", "SCRIPTED_TURNS", "SIMULATED_SCENARIO")`
   - `SCENARIO_FIELDS = Set.of("starting_prompt", "startingPrompt", "conversation_plan", "conversationPlan", "user_persona", "userPersona", "max_user_turns", "maxUserTurns")`
   - 常量：`DEFAULT_MAX_USER_TURNS = 5`、`MIN_USER_TURNS = 1`、`MAX_USER_TURNS = 15`、`MAX_PROMPT_CHARS = 8000`、`MAX_PERSONA_CHARS = 2000`。

**与 `input.text` 的互斥及校验规则矩阵**：

| `input.mode` | `input.text` | `input.turns` | `input.scenario` | 关键校验与错误字段 |
|---|---|---|---|---|
| 缺省 / `"SINGLE_TURN"` | **必填**，非空白 | 必须为 `null` | 必须为 `null` | 100% 兼容 v1/v2；传入 `turns` 或 `scenario` 抛 `EvalValidationException("input.turns\|scenario", "not allowed in SINGLE_TURN mode")` |
| `"SCRIPTED_TURNS"` | **必须为 `null`** | **必填**，非空字符串数组，长度 `1..15`，每项 `<= 8000` 字符 | 必须为 `null` | 若同时传 `text`，抛 `EvalValidationException("input.text", "input.text is mutually exclusive with SCRIPTED_TURNS")` |
| `"SIMULATED_SCENARIO"` | **必须为 `null`** | 必须为 `null` | **必填**，且：<br>- `starting_prompt` 必填非空白 `<= 8000`<br>- `conversation_plan` 必填非空白 `<= 8000`<br>- `user_persona` 可选，非空时须为字符串 `<= 2000`<br>- `max_user_turns` 可选整数，缺省填 **`5`**，越界 `[1, 15]` 报错 | 若同时传 `text`，抛 `EvalValidationException("input.text", "input.text is mutually exclusive with SIMULATED_SCENARIO; use input.scenario.starting_prompt")` |

**视图摘要兼容**：`EvaluationViews.evalCase`（`EvaluationViews.java:73`）在 `input.text == null` 时，`SCRIPTED_TURNS` 取 `turns.getFirst()`、`SIMULATED_SCENARIO` 取 `scenario.startingPrompt` 作为 `view.inputText` 列表摘要。

**标准 JSONL 样例**：
```json
{"case_id":"refund-multi-01","input":{"mode":"SIMULATED_SCENARIO","variables":{"channel":"web"},"scenario":{"starting_prompt":"我上周买的商品想退货，怎么办理？","conversation_plan":"1. 先询问退货流程；2. 当客服询问订单号时提供 ORD-20261201；3. 确认退款方式和预计到账天数后结束对话。","user_persona":"语气略急躁的普通消费者，不会一次把所有信息说全，只回答客服明确问到的问题。","max_user_turns":6}},"reference":{"rubric":"应先核实订单号，再查询订单状态，最后准确告知原路退回且 3-5 个工作日到账。","trajectory":[{"tool_name":"get_order","args_json":"{\"order_id\":\"ORD-20261201\"}","arg_match_mode":"SUBSET"}]},"environment":{"mock_responses":[{"tool_name":"get_order","arg_match_mode":"SUBSET","args_json":"{\"order_id\":\"ORD-20261201\"}","response":"{\"order_id\":\"ORD-20261201\",\"status\":\"DELIVERED\",\"refundable\":true,\"refund_days\":\"3-5\"}"}],"strict_mock":true},"metadata":{"split":"DEV","tags":["refund","multi-turn"]}}
```

---

### 2.2 `UserSimulator` 调用契约

#### 1. Provider 抽象选型：选用 `LLMProvider`（通过 `LLMProviders`）

- **排除 `DecisionProvider` 的代码铁证**：`core-ai/src/main/java/ai/core/decision/DecisionProvider.java:3-7` 明确约束：
  > *"Decision models do not generate text: they take one state plus typed questions and return structured verdicts."*
  其契约仅接受 `NOUL` / `CHOICE` / `SCORE` 三类判决题，不返回自然语言回复，强行改造违背其架构边界。
- **选择 `LLMProvider` 的理由**：
  1. `UserSimulator` 的核心职责是根据对话计划与人设生成自然语言用户发言，天然契合 `LLMProvider.completion(CompletionRequest)`（`LLMProvider.java:182-184`）；
  2. `CompletionRequest`（`CompletionRequest.java:51-78`）原生支持 `messages`、`temperature`、`maxCompletionTokens`、`timeoutSeconds`，且通过设 `tools = null`、`toolChoice = null` 保证模拟器绝对无业务工具权限；
  3. `CompletionResponse`（`CompletionResponse.java:19-28`）返回 `usage` 与上游实际响应 `model`，可直接对接 `ModelPricingService`（`ModelPricingService.java:47-60`）完成精确独立计价。
- **模型解析与冻结**：在 `EvalSpecService.create`（`EvalSpecService.java:46-57`）时，若选中 Case 中存在 `SIMULATED_SCENARIO`，按以下顺序解析并写入 `EvalSpecBody.simulatorModel`（参与 Spec 指纹计算，供 `EvalComparator` 校验）：
  `draft.simulatorModel()` → `systemSettingsService.configuredLlmModel()` → `gatewayRoutingEngine.defaultChatModelId(GatewayTrafficPlane.AGENT)` → `systemSettingsService.llmModel()`（与 `AgentRunBuilder.java:273-281` 保持一致）。

#### 2. Prompt 结构与推理参数

新建包 `ai.core.server.evaluation.simulator`，核心类 `EvalUserSimulator`：

| 参数 | 默认值 | 允许范围 | 说明 |
|---|---|---|---|
| `temperature` | `0.3` | `[0.0, 1.0]` | 低于常规闲聊 0.7，兼顾自然度与跨 Baseline/Candidate 实验稳定性 |
| `maxCompletionTokens` | `512` | `[64, 1024]` | 单句用户输入不应过长，防止模拟器长篇大论甚至代替助手解题 |
| `timeoutSeconds` | `30` | `[5, 120]` | 单次模拟器请求超时（`CompletionRequest.setTimeoutSeconds`） |
| `tools` / `toolChoice` | `null` / `null` | 固定不可配 | 严禁给模拟器挂载任何工具 |
| `stream` | `Boolean.FALSE`（注：`LLMProvider.completion` 内部以 `DefaultStreamingCallback` 收集完整响应） | — | 不推 SSE |

**Prompt 构造（固定 2 条 Message：`SYSTEM` + 单一 `USER`）**：
- **`RoleType.SYSTEM`**（稳定角色边界与协议）：
  1. 角色定义：你是在多轮评测中扮演真实用户的模拟器。你只能以用户身份回复，绝不扮演助手、绝不泄露你是模拟器、绝不编造 `Conversation Plan` 之外的新目标。
  2. **人设块（`User Persona`）**：注入 `input.userPersona()`；若为空，注入默认人设 `"A clear, cooperative user who answers questions accurately without volunteering unrequested hidden details prematurely."`。
  3. **计划块（`Conversation Plan`）**：注入 `input.conversationPlan()`。
  4. **轮次约束**：明确告知 `"This is user turn {nextUserTurn} of {maxUserTurns}."`；当 `nextUserTurn == maxUserTurns` 时提示这是最后一轮发话机会，若目标已满足请直接终止。
  5. **控制信号协议**：
     - 当计划中的全部核心目标已被助手满足且无需进一步追问时，**仅输出** `[GOAL_REACHED]`（可在其后同一行附加简短原因，如 `[GOAL_REACHED]: refund steps and timeline confirmed`）。
     - 当助手陷入无意义的重复循环、持续无法提供有效帮助或明确拒绝服务导致任务不可能完成时，**仅输出** `[ABORT]`（可附原因，如 `[ABORT]: agent repeatedly asked for order id already provided twice`）。
     - 否则，直接输出发给助手的下一句自然语言消息，不要加 `"User:"` 等角色前缀。
- **`RoleType.USER`**（结构化对话历史，**不翻转** `USER`/`ASSISTANT` 角色数组，防止跨模型角色错乱）：
  - 按时间顺序格式化截至当前的公开对话记录（**仅包含用户消息与助手最终文本回复，不含系统指令、工具调用内部参数与原始工具结果**）：
    ```text
    ### Conversation History
    [Turn 1 - User]
    <userMessage_1>

    [Turn 1 - Assistant]
    <agentResponse_1>
    ...
    ### Instruction
    Produce the next single user message, or emit [GOAL_REACHED] / [ABORT] if the conversation should stop now.
    ```
  - **截断保护**：单条助手回复超 `4000` 字符截断；总历史超 `24000` 字符时保留第 1 轮与最近若干轮，中间插入 `[... earlier turns omitted ...]`。

#### 3. 控制信号识别与错误处理

1. **控制信号解析（`EvalUserSimulator.parseResponse(String raw)`）**：
   - `trimmed = raw == null ? "" : raw.trim()`；若 `trimmed.isEmpty()` 判解析失败。
   - 正则检测：
     - `GOAL_PATTERN = Pattern.compile("(?i)\\[GOAL_REACHED\\](?:\\s*[:：\\-]\\s*(.*))?")`
     - `ABORT_PATTERN = Pattern.compile("(?i)\\[ABORT\\](?:\\s*[:：\\-]\\s*(.*))?")`
   - 冲突判定：若同时命中 `GOAL_PATTERN` 与 `ABORT_PATTERN` → 抛 `SimulatorParseException("conflicting control signals")`。
   - 命中 `GOAL_PATTERN`（无论整行输出还是附在感谢语末尾）→ 返回 `SimulatorDecision.goalReached(reason)`，**立即结束对话，不再派发新 `AgentRun`**。
   - 命中 `ABORT_PATTERN` → 返回 `SimulatorDecision.abort(reason)`，立即结束对话。
   - 常规消息：若超过 `4000` 字符则截断至 `4000` 字符；执行**自循环检测**：将新消息规范化（`trim + collapse whitespace + lowercase`）后与历史最近 2 轮用户消息对比，若连续 2 轮完全相同则判定为 `SIMULATOR_LOOP`（模拟器自循环，详见 §2.7）。
2. **上游错误与重试策略**：
   - 遇到空响应、控制信号冲突、HTTP 429/5xx 或网络超时，最多重试 **2 次**（退避 `1s`、`2s`），每次重试前校验剩余 `trial_deadline_at`（剩余不足 5s 立即放弃）。
   - **所有重试产生的 Token 均记录为 `SimulatorUsage` 条目**，确保成本不漏账。
   - 重试耗尽后抛 `EvalSimulatorException(reasonCode, message, accumulatedUsages)`，由 `EvalTrialExecutor` 将 Trial 终止为 `PLATFORM_ERROR / UNMEASURED`。

---

### 2.3 代码级隔离边界（严防 Oracle 泄漏）

除 Prompt 规则外，通过 **4 层代码级强制手段** 确保 `UserSimulator` 绝对无法触达 `reference.output`、`reference.trajectory`、`reference.assertions`、`reference.contextDocuments`、`reference.rubric` 及任何 Grader 提示词：

1. **强类型白名单输入记录（编译期隔离）**：
   ```java
   package ai.core.server.evaluation.simulator;

   public record SimulatorInput(
       String conversationPlan,
       String userPersona,
       int nextUserTurn,
       int maxUserTurns,
       List<TurnSummary> history
   ) {
       public record TurnSummary(int userTurnIndex, String userMessage, String agentResponse) {}

       public static SimulatorInput fromScenario(EvalBodies.ConversationScenario scenario,
                                                 int nextUserTurn,
                                                 List<TurnSummary> history) {
           return new SimulatorInput(
               scenario.conversationPlan,
               scenario.userPersona,
               nextUserTurn,
               scenario.maxUserTurns == null ? 5 : scenario.maxUserTurns,
               history == null ? List.of() : List.copyOf(history)
           );
       }
   }
   ```
   - `EvalUserSimulator.nextTurn(String modelAlias, double temperature, int timeoutSeconds, SimulatorInput input)` **不接受** `CaseBody`、`CaseReference`、`GraderSuiteBody`、`GraderDefinition`、`GradingContext` 或 `EvalTrajectory`。
   - `ai.core.server.evaluation.simulator` 包内禁止 `import` 任何 `grading.*` 类及 `CaseReference`、`GraderSuiteBody`、`GraderDefinition`。
2. **构造函数零注入**：
   - `EvalUserSimulator` 仅依赖 `LLMProviders`、`ModelPricingService` 与 `ApiUserQuotaService`（用于配额扣减）；**严禁注入** `EvaluationStore`、`EvalRunStore`、`EvalGraderSuiteService`、`EvalGraderEngine`、`EvalGraderRegistry` 或 `EvalDecisionJudgeGateway`。
3. **对话历史纯文本投影**：
   - `TurnSummary` 仅从 `eval_trial_turns` 取 `user_message` 与 `agent_output`，**不传递** `case.environment.mockResponses`、工具调用参数/返回或 `snapshot.systemPrompt`，确保模拟器与真实黑盒用户的信息面完全一致。
4. **单元测试强制守护（`EvalUserSimulatorIsolationTest`）**：
   - **反射结构断言**：扫描 `EvalUserSimulator` 所有声明字段与 public/package-private 方法参数，断言不存在 `CaseBody`、`CaseReference`、`GraderSuiteBody`、`GraderDefinition`、`GradingContext`、`EvaluationStore`、`EvalGraderEngine`、`EvalGraderRegistry` 类型。
   - **金丝雀令牌泄露断言**：构造包含 6 个唯一金丝雀令牌的完整 `CaseBody` + `GraderSuiteBody`（分别埋入 `reference.output`、`reference.trajectory[0].toolName`、`reference.assertions[0].expectedString`、`reference.contextDocuments[0]`、`reference.rubric`、`grader.configJson.rubricPrompt`），经 `EvalTrialExecutor` 组装并调用 stub `LLMProvider`，捕获发出的完整 `CompletionRequest` JSON，断言对每一个 `CANARY_*` 令牌均有 `assertFalse(serializedRequest.contains(canary))`。

---

### 2.4 多轮非阻塞执行模型与重启恢复

#### 1. 状态机演进（新增 `TrialStatus.AWAITING_NEXT_TURN`）

在 `EvalEnums.TrialStatus`（`EvalEnums.java:21-23`）新增一个状态 `AWAITING_NEXT_TURN`，保持单轮 Trial 路径零开销、多轮 Trial 全程非阻塞（**严禁在 `EvalSchedulerJob` 主调度线程内调用 `UserSimulator`**）：

```mermaid
stateDiagram-v2
    [*] --> PENDING: "EvalRunService.start()"
    PENDING --> LEASED: "claimTrial (generation++)"
    LEASED --> PREPARING: "worker dispatch turn 1"
    PREPARING --> EXECUTING: "gateway.start -> agentRunId_k"

    EXECUTING --> EXECUTION_TERMINAL: "Single-turn OR last turn OR agent non-COMPLETED OR cancelled"
    EXECUTING --> AWAITING_NEXT_TURN: "Multi-turn turn k COMPLETED & k < maxUserTurns (owner=NULL, gen++)"

    AWAITING_NEXT_TURN --> PREPARING: "claimNextTurn (owner=worker, lease=120s, gen++)"
    PREPARING --> EXECUTION_TERMINAL: "UserSimulator emits [GOAL_REACHED] / [ABORT] OR deadline hit"
    PREPARING --> FINAL: "Simulator ERROR / loop -> PLATFORM_ERROR, UNMEASURED"

    LEASED --> PENDING: "Lease expired (turn 1)"
    PREPARING --> PENDING: "Lease expired & completed_user_turns == 0"
    PREPARING --> AWAITING_NEXT_TURN: "Lease expired & completed_user_turns > 0 & no turn k+1 agentRunId"
    AWAITING_NEXT_TURN --> FINAL: "Trial deadline expired / Cancel"
    EXECUTING --> FINAL: "Lease expired after dispatch -> OUTCOME_UNKNOWN"

    EXECUTION_TERMINAL --> GRADING: "claimTrialForGrading"
    GRADING --> FINAL: "EvalGradingExecutor completes"
```

#### 2. 单值 `eval_trials.agent_run_id` 与多轮持久化表设计

- **`eval_trials.agent_run_id` 保留原语义**：始终指向**当前正在执行（或最后一轮已执行）的 `AgentRun.id`**。收益：
  - 单轮路径 100% 兼容，现有索引 `eval_trials_executing_agent_run_idx`（`V73:15-17`）直接复用；
  - `EvalTrialExecutor.reconcileExecuting`（`EvalTrialExecutor.java:57-65`）与 `EvalRunService.cancel`（`EvalRunService.java:234-236`）无需改变轮询/取消目标的查询方式。
- **新增 `app.eval_trial_turns` 子表**（完整 schema 见 §5.1）：
  - 每一轮用户消息与 `AgentRun` 一一持久化，以 `UNIQUE (trial_id, turn_index)`（`turn_index` 1-based：`1..15`）作为幂等主键。
  - 字段记录：`user_message`、`user_source`（`STARTING_PROMPT` / `SCRIPTED` / `SIMULATED`）、`agent_run_id`、`execution_result`、`agent_output`、`turn_trace_json`、`usage_json`、`simulator_usage_json`、`simulator_signal`、`simulator_reason`、`error`、`created_at`、`completed_at`。
- **`app.eval_trials` 新增 3 列**：
  - `completed_user_turns INTEGER NOT NULL DEFAULT 0`
  - `conversation_stop_reason TEXT`
  - `trial_deadline_at TIMESTAMPTZ`（第 1 轮启动时冻结为 `min(run.deadlineAt, startedAt + spec.trialDeadlineSeconds)`，跨 `N` 轮共享总超时预算）。

#### 3. 跨 `AgentRun` 透传多轮对话历史

`EvalAgentRunGateway.start`（`EvalAgentRunGateway.java:42-47`）每轮都会调用 `snapshotBuilder.detachedDefinition(...)` 重建一次性 `AgentDefinition`。为让第 `k` 轮（`k >= 2`）看到前 `k-1` 轮的完整上下文：
1. 在 `core-ai` 的 `Agent`（`core-ai/src/main/java/ai/core/agent/Agent.java`）新增最小公开入口 `public void seedHistory(List<Message> history)`，内部委托已有的包级方法 `Node.addMessages(List<Message>)`（`Node.java:390`）。
2. 在 `EvalAgentRunGateway.DispatchRequest`（`EvalAgentRunGateway.java:132-135`）增加 `String conversationHistoryJson`，经内部变量 `EvalConversationHistory.HISTORY_VARIABLE = "__eval_conversation_history"` 传入 `AgentRunner.runAs`（与 `EvalMockToolProvider.MOCK_CONFIG_VARIABLE` 同模式，并已被 `EvalAgentRunGateway.java:77` 隔离于用户自定义变量）。
3. 在 `AgentRunBuilder.buildAgent`（`AgentRunBuilder.java:154-177`）中，`builder.build()` 之后检测 `__eval_conversation_history`，反序列化为 `List<Message>`（仅含 `USER` / `ASSISTANT` / `TOOL` 历史消息，不含 `SYSTEM`）并调用 `agent.seedHistory(priorMessages)`。
4. 随后 `Agent.buildUserQueryToMessage`（`Agent.java:247-250`）检测到历史非空且首条非 `SYSTEM`，自动前置一次冻结的 `SYSTEM` 消息并追加第 `k` 轮 `USER` 消息，无缝运行本轮 ReAct 循环。

#### 4. `EvalSchedulerJob`、`EvalTrialExecutor`、Lease、Deadline、Cancel 与重启恢复

| 机制 | 精确变更点与行为 |
|---|---|
| **`EvalSchedulerJob.processRun`** (`EvalSchedulerJob.java:62-73`) | 执行顺序调整为：<br>1. `trialExecutor.reconcileExecuting(run, now)`<br>2. `dispatchGrading(run, now)`<br>3. `if (handleTerminalRunState(run, now)) return;`<br>4. **`dispatchNextTurns(run, now)`**（优先推进 `AWAITING_NEXT_TURN`，避免进行中的多轮 Trial 被新 `PENDING` 饿死）<br>5. `dispatchPending(run, now)`<br>6. `runService.finalizeIfDone(run.id)` |
| **并发槽位 `countExecutingTrials`** (`PgEvalTrialHelper.java:62-67`) | SQL `status IN ('LEASED', 'PREPARING', 'EXECUTING', 'AWAITING_NEXT_TURN')`，进行中的多轮 Trial 全程占位 `spec.agentConcurrency` |
| **多轮推进 `advanceNextTurn`** (`EvalTrialExecutor`) | `EvalSchedulerJob` 用 `claimNextTurn(trial.id, trial.generation, workerId, now + 120s)` 将 `AWAITING_NEXT_TURN` → `PREPARING`（`generation++`），投递到 `executor` 线程池执行 `trialExecutor.advanceNextTurn(trial.id, workerId)`：<br>1. 复查 `run.status == RUNNING` 且 `now < trial.trialDeadlineAt`；<br>2. 幂等检查：若 `eval_trial_turns` 已存在 `(trial_id, completed_user_turns + 1)` 且已有 `agent_run_id`（崩溃重启场景），直接附着回 `EXECUTING` 不重复派发；<br>3. `SCRIPTED_TURNS` 取 `turns[completed_user_turns]`；`SIMULATED_SCENARIO` 调 `userSimulator.nextTurn(...)` 并追加 `simulatorUsage`；<br>4. 若 `[GOAL_REACHED]` / `[ABORT]`：更新末轮 `simulator_signal`、合并轨迹与累计 usage、推进 `EXECUTION_TERMINAL`；<br>5. 若产出新用户消息：计算 `remainingSec = min(spec.trialDeadlineSeconds, between(now, trial_deadline_at))`，先插 `eval_trial_turns`（`ON CONFLICT DO UPDATE` 保留幂等）再 `gateway.start(...)` 拿 `agentRunId`、更新 `eval_trials` 为 `EXECUTING`（`lease_until = now + remainingSec + 15s`） |
| **`reconcileExecuting`** (`EvalTrialExecutor.java:57-65`) | 对每条 `EXECUTING` Trial 轮询 `gateway.poll(trial.agentRunId)`；拿到终态后：<br>- 单轮 `SINGLE_TURN`：保持现有逻辑直接 `applyOutcome` → `EXECUTION_TERMINAL`；<br>- 多轮且 `outcome.result() != SUCCEEDED` 或 `run.status != RUNNING` 或 `currentTurn >= maxAllowedTurns` 或 `now >= trial.trialDeadlineAt`：落当前轮 `eval_trial_turns` → 合并 `1..k` 轮轨迹与累计 usage → `EXECUTION_TERMINAL`；<br>- 多轮且 `outcome.result() == SUCCEEDED` 且 `currentTurn < maxAllowedTurns`：在事务中写入第 `k` 轮 `eval_trial_turns` 并将 `eval_trials` 推进至 `AWAITING_NEXT_TURN`（`completed_user_turns = k`, `owner = NULL`, `lease_until = trial_deadline_at`, `generation = generation + 1`） |
| **Cancel & Budget Exhausted** (`EvalRunService.java:228-239`, `EvalSchedulerJob.java:91-97`) | 新增 `runStore.markAwaitingNextTurnCancelled(runId, now)`：将 `AWAITING_NEXT_TURN` 直接收敛为 `FINAL / CANCELLED / UNMEASURED`（写 `conversation_stop_reason = 'CANCELLED'`）；对 `EXECUTING` 调用 `gateway.cancel(trial.agentRunId)` 取消当前轮 |
| **进程重启幂等恢复** (`EvalSchedulerJob.java:139-163`) | `findExpiredLeases` 纳入 `AWAITING_NEXT_TURN`（超 `trial_deadline_at` 标 `FINAL / TIMEOUT / FAILURE`）：<br>- 崩在 `EXECUTING`：`agent_run_id` 已落库，重启后 `reconcileExecuting` 自动接管；<br>- 崩在 `AWAITING_NEXT_TURN`：`owner = NULL`，重启后立刻被认领推进；<br>- 崩在 `PREPARING`（调模拟器期间）：租约 120s 过期后检查 `completed_user_turns`：为 0 重置回 `PENDING`；`> 0` 且下一轮尚无 `agent_run_id` 重置回 `AWAITING_NEXT_TURN`；若下一轮已落 `agent_run_id` 直接恢复 `EXECUTING`（防重复派发 Agent） |

---

### 2.5 轨迹合并与轮次语义

核对基线 `EvalTrajectoryExtractor.java:37-62`：现有单轮逻辑中 `turnIndex` 为 **0-based 用户轮索引**（单轮全为 `0`），`turnCount` 为**产生过 Agent 响应（`assistant` 或 `tool_call`）的用户轮数**。Phase 3 严格延续该语义，保持单轮与多轮评分器完全统一：

1. **单轮增量提取（解决历史回放去重）**：
   - 由于第 `k` 轮（0-based `userTurnIndex = k`）的 `AgentRun` 在运行前通过 `seedHistory` 预装了 `0..k-1` 轮消息，`AgentTranscriptBuilder.fromAgent(agent)`（`AgentTranscriptBuilder.java:24-31`）保存的 `run.transcript` 会包含完整前缀。
   - 提取增量规则：在 `run.transcript` 中定位**最后一个 `role.equalsIgnoreCase("user")`** 的下标 `lastUserIdx`：
     - 当 `userTurnIndex == 0`：保留 `[0 .. transcript.size()-1]`（含开头 `system`）；
     - 当 `userTurnIndex > 0`：仅切取 `[lastUserIdx .. transcript.size()-1]` 作为本轮新增步骤（不重复计入前 `k-1` 轮的历史步骤与历史工具调用！）。
   - 本轮所有提取的 `TrajectoryStep.turnIndex` 与 `ToolCallRecord.turnIndex` 统一赋值为 `userTurnIndex`（即 0-based 用户轮序号）。
2. **跨 N 轮合并语义**：
   - `EvalBodies.EvalTrajectory`（`EvalBodies.java:304-309`）可选扩展两个只读溯源字段：`public List<String> agentRunIds;`、`public List<String> traceIds;`（原 `traceId` 保留第 1 轮非空 `traceId` 向后兼容）。
   - `TrajectoryStep.stepIndex`：跨全对话连续重排 `0, 1, ..., M-1`。
   - `ToolCallRecord.sequenceIndex`：跨全对话连续重排 `0, 1, ..., K-1`。
   - `EvalTrajectory.turnCount`（同步写 `eval_trials.turn_count`）：统计合并轨迹中存在至少一条 `assistant` 或 `tool_call` 步骤的不同 `turnIndex` 个数（正常完成 `N` 轮用户对话即 `turnCount = N`；若第 `N` 轮 Agent 崩溃未输出任何内容则为 `N - 1`）。
3. **`EvalTrajectoryExtractor` 新增公开入口**（`EvalTrajectoryExtractor.java`）：
   ```java
   public static EvalBodies.EvalTrajectory extractTurnDelta(AgentRun run, int userTurnIndex)
   public static EvalBodies.EvalTrajectory mergeTurns(List<TurnSlice> slices)
   public record TurnSlice(int userTurnIndex, String agentRunId, String traceId, EvalBodies.EvalTrajectory delta) {}
   ```
4. **评分 Prompt 多轮适配（`JudgePromptSupport.java:23-27`）**：
   - 当前 `appendInputAndOutput` 仅读取 `evalCase.input.text` 与 `actualOutput`。
   - Phase 3 扩展：当 `evalCase.input.mode` 为 `SCRIPTED_TURNS` 或 `SIMULATED_SCENARIO` 时，除输出 `### Agent Final Output`（末轮输出）外，自动从 `context.trajectory().steps` 渲染 `### Conversation Transcript`（按 `[Turn {turnIndex+1} - User/Assistant]` 呈现完整多轮对话），并在 `SIMULATED_SCENARIO` 下补充 `### Conversation Scenario (Plan)`，确保 `INTENT_RESOLUTION`、`TASK_ADHERENCE`、`LLM_RUBRIC`、`GROUNDEDNESS`、`TOOL_CALL_ACCURACY` 均可感知全对话上下文。

---

### 2.6 模拟器成本独立记账与防重复计算

核对基线：`V73:12`、`EvalTrialEntity.java:30`、`PgTrialRow.java:53` 已建 `simulator_usage_json` 列，`EvalBodies.TrialUsage`（`EvalBodies.java:249`）与 `RunReport`（`EvalBodies.java:209`）已预留 `simulatorCostUsd`，但 `EvalReportBuilder.java:113-119` 尚未解析 `simulator_usage_json`。

1. **新增独立记录模型（`EvalBodies.java`）**：
   ```java
   public static class SimulatorUsage {
       public Integer turnIndex;          // 产生第 k 轮消息或终止信号的 1-based 轮次
       public String model;               // 请求模型别名
       public String resolvedModel;       // CompletionResponse.model
       public String providerId;          // LLMProviders.getProviderId(provider)
       public Integer inputTokens;
       public Integer outputTokens;
       public Integer cachedInputTokens;
       public Double costUsd;             // ModelPricingService.resolve 实时估算
   }
   ```
   - `EvalBodies.TrialUsage`（`EvalBodies.java:238-250`）补充 `public Integer simulatorInputTokens;`、`public Integer simulatorOutputTokens;`。
2. **三账分离与防重复计算不变量**：
   - **Target 账**：`eval_trials.usage_json` 中的 `inputTokens / outputTokens / targetCostUsd` **仅汇总 `1..N` 轮 `AgentRun.tokenUsage`**（每轮记入 `eval_trial_turns.usage_json`，终态求和）；绝不混入模拟器和 Judge 的 token。
   - **Simulator 账**：每次 `EvalUserSimulator.nextTurn` 调用（含重试）均产出一条 `SimulatorUsage` 追加至 `eval_trials.simulator_usage_json`（JSON 数组 `List<SimulatorUsage>`），并将汇总值写入 `TrialUsage.simulatorInputTokens / simulatorOutputTokens / simulatorCostUsd`；同时通过 `apiUserQuotaService.recordUsage(run.actorId, in, out)` 计入发起人配额。
   - **Judge 账**：维持 Phase 2 机制（`EvalGradingExecutor.java:99-100,155-181`），写 `eval_trials.judge_usage_json` 与 `TrialUsage.judge*`。
   - **Regrade 保持不变性**：`EvalRegradeService.java:156-157` 已仅清空 `judge*` 并原样拷贝 `simulatorUsageJson`，Regrade 零模拟器重跑、成本不重复累计也不丢失。
3. **`EvalReportBuilder` 改造（`EvalReportBuilder.java:113-119`）**：
   - 新增 `resolveSimulatorCost(EvalTrialEntity trial, EvalBodies.TrialUsage usage)`（对称于 `resolveJudgeCost` at `EvalReportBuilder.java:133-167`）：
     1. 若 `usage != null && usage.simulatorCostUsd != null` 直接返回 `(usage.simulatorCostUsd, true)`；
     2. 否则解析 `trial.simulatorUsageJson`（`List<SimulatorUsage>`），逐条取 `item.costUsd` 或调用 `pricingService.resolve(item.model, item.resolvedModel, item.providerId, ...)` 累加，仅当列表为空或全部条目均成功解析定价时 `complete = true`；
     3. 单一来源累加至 `BuilderState.simulatorCostUsd`（绝不同时读 `usage.simulatorCostUsd` 和 `simulatorUsageJson` 导致翻倍）；
     4. 第 117 行更新为：`if (executed && targetCost != null && judgeOutcome.complete() && simulatorOutcome.complete()) costResolvedTrials++;`，保证 `report.costKnown` 与 `report.costCoverage` 真实反映三方总成本完整性。

---

### 2.7 多轮失败语义矩阵

对齐 `EvalEnums.ExecutionResult`（`EvalEnums.java:25-27`）与 `EvalGradingExecutor.taskResult`（`EvalGradingExecutor.java:41-66`）：

| 触发场景 | `conversation_stop_reason` | `ExecutionResult` | 执行 Grader？ | `TaskResult` | 设计依据 |
|---|---|---|---|---|---|
| 模拟器发出 `[GOAL_REACHED]` | `GOAL_REACHED` | `SUCCEEDED` | 是 | 由 Grader 决定 | 正常收敛，验证最终质量与全对话轨迹 |
| `SCRIPTED_TURNS` 全部轮次执行完毕 | `SCRIPT_COMPLETED` | `SUCCEEDED` | 是 | 由 Grader 决定 | 固定脚本多轮正常完成 |
| 达到 `maxUserTurns` 上限仍未 `[GOAL_REACHED]` | `MAX_USER_TURNS` | `SUCCEEDED` | 是 | 由 Grader 决定 | 对话预算用尽但执行完整，是否成功由业务 Grader 裁决 |
| 模拟器发出 `[ABORT]`（如 Agent 死循环/连续无进展） | `ABORT` | `SUCCEEDED`（`error` 记录 abort 原因） | **是**（见 `Q-P3-01`） | 由 Grader 决定 | Agent 无法推进对话属于能力退步而非平台故障，交 Grader 留痕打分 |
| 模拟器自循环（连续 2 轮输出规范化后完全一致） | `SIMULATOR_LOOP` | **`PLATFORM_ERROR`** | 否（`NOT_RUN_TARGET_FAILED`） | **`UNMEASURED`** | 测试工具自身失效，不污染 Agent 失败率 |
| 模拟器上游 429/5xx / 超时 / 3 次解析冲突 | `SIMULATOR_ERROR` | **`PLATFORM_ERROR`** | 否 | **`UNMEASURED`** | 基础设施故障，分母诚实记未测量 |
| 任一轮 `AgentRun` 为 `FAILED` 或 `max turns reached` | `AGENT_TERMINATED` | `AGENT_FAILED` | 否 | `FAILURE` | 被测 Agent 自身崩溃或耗尽单轮步数（沿用 `EvalAgentRunGateway.java:107,124`） |
| 任一轮 `AgentRun` 为 `TIMEOUT` 或 Trial 总 `trial_deadline_at` 耗尽 | `DEADLINE_EXCEEDED` | `TIMEOUT` | 否 | `FAILURE` | 超时计为任务失败（沿用 `EvalGradingExecutor.java:42`） |
| 任一轮 `AgentRun` 为 `REJECTED` 或记录消失 | `AGENT_TERMINATED` | **`PLATFORM_ERROR`** | 否 | **`UNMEASURED`** | 队列限流/存储故障（沿用 `EvalAgentRunGateway.java:52,118`） |
| Run 人工 Cancel 或 Run 级总预算 `BUDGET_EXHAUSTED` | `CANCELLED` / `BUDGET_EXHAUSTED` | `CANCELLED` / `NOT_EXECUTED` | 否 | **`UNMEASURED`** | 非被测对象原因中止 |
| `EXECUTING` 租约过期且未能确认终态 | `LEASE_EXPIRED` | `OUTCOME_UNKNOWN` | 否 | **`UNMEASURED`** | 沿用 `EvalSchedulerJob.java:151-152` |

---

## 3. 方向 B：生产闭环（实施契约级设计）

### 3.1 `from-runs` 一键导入 Golden Case

- **端点**：`POST /api/evaluations/:id/dataset-imports/from-runs`
- **权限双重校验**：
  1. Evaluation 侧：`@PermissionsRequired(PermissionCodes.EVALUATION_MANAGE)` + `evaluationService.requireManage(id, actorId)`（`EvaluationService.java:94-98`）。
  2. 源 `AgentRun` 可见性校验：复用 `AgentRunService.checkRunAccess`（`AgentRunService.java:250-266`，提取为公开方法 `AgentRunService.requireReadable(String runId, String callerUserId)`）：
     - `actorId.equals(run.userId)` 通过；
     - 非 API 用户且具备 `PermissionCodes.AGENT_MANAGE` 通过；
     - 为该 `run.agentId` 的定义所有者（`definition.userId.equals(actorId)`）通过；
     - 其余抛 `ForbiddenException`（严禁借 Evaluation 越权读取他人生产会话）。
  3. 业务校验：`agent_run_ids` 非空、去重后 `1..200` 条；每条 Run 须存在、属于 `evaluation.agentId`、`status == RunStatus.COMPLETED` 且具备非空输入。
- **请求/响应契约**（DTO 均在 `core-ai-api` 使用 `Eval` 前缀）：
  - **请求 `EvalImportFromRunsRequest`**：
    - `request_key`（`String`，必填，`1..200` 字符，幂等键）
    - `agent_run_ids`（`List<String>`，必填，去重后 `1..200`）
    - `name`（`String`，可选，默认 `"from-runs-" + yyyyMMddHHmmss`）
    - `split`（`String`，可选，默认 **`"DEV"`**，枚举 `DEV | VALIDATION | HOLDOUT`）
    - `default_arg_match_mode`（`String`，可选，默认 **`"SUBSET"`**，枚举 `EXACT | SUBSET | IGNORE`）
    - `include_trajectory`（`Boolean`，可选，默认 `true`）
    - `include_mock_responses`（`Boolean`，可选，默认 `false`；回应总设计 `Q-V2-03`，开启时同步从 transcript 生成 `environment.mock_responses`）
    - `tags`（`List<String>`，可选；系统自动附加 `"imported:from-runs"`）
  - **响应 `EvalImportFromRunsResponse`**（`HTTP 200 OK`）：
    - `dataset`（`DatasetRevisionView`）
    - `imported_count`（`Integer`）
    - `skipped_duplicate_run_ids`（`List<String>`，请求数组内重复的 ID）
    - `already_in_previous_revision_run_ids`（`List<String>`，提示已在上一版数据集出现过的 Run ID）
    - `warnings`（`List<String>`，如非 JSON 参数降级、敏感凭据脱敏提示）
- **从 `AgentRun.transcript` 提取规则**：
  1. 复用 `EvalTrajectoryExtractor.fromAgentRun(run)`（`EvalTrajectoryExtractor.java:18-30`）；
  2. `case_id`：固定 `"run-" + run.id`；
  3. `input`：若 transcript 中仅有 1 条 `user`（或无 transcript），输出 `mode = "SINGLE_TURN", text = run.input`；若有多条 `user`，提取为 `mode = "SCRIPTED_TURNS", turns = [...]`；
  4. `reference.output`：`run.output`（非空时写入）；
  5. `reference.trajectory`（当 `include_trajectory = true` 且 `trajectory.toolCalls` 非空）：逐条提取 `toolName != null && !toolName.isBlank()` 的调用，`argMatchMode` 默认 **`SUBSET`**，`argsJson` 校验为合法 JSON 后规范化写入（非法 JSON 时置 `null`、降级 `argMatchMode = "IGNORE"` 并记 warning）；
  6. `environment.mock_responses`（当 `include_mock_responses = true`）：对每条有 `result` 的工具调用生成 `MockToolRule(toolName, argMatchMode="SUBSET", argsJson, response=truncate(result, 10240))`；
  7. **凭据脱敏**：对提取文本执行统一模式掩码（`Bearer <token>`、`sk-*`、`api_key` 等），防止生产密钥落入离线测试集。
- **幂等与重复导入处理**：
  1. **接口幂等键**：`app.eval_dataset_revisions` 增加 `request_key`、`request_hash` 与部分唯一索引 `UNIQUE (evaluation_id, created_by, request_key) WHERE request_key IS NOT NULL`（与 `eval_runs_request_key` `V48:143-144` 同构）。同 key 同 hash 幂等返回已有 `DatasetRevision`；同 key 异 hash 返回 `409 Conflict`。
  2. **批次内重复 Run**：对 `agent_run_ids` 保序去重，多出的 ID 返回至 `skipped_duplicate_run_ids`。
  3. **跨 Revision 重复导入同一 Run**：因 `DatasetRevision` 不可变，不同 `request_key` 允许重新导入（如更改 `split` 或开启 `include_mock_responses`），同时在 `manifest_json` 记录 `source_agent_run_ids` 并在响应中提示 `already_in_previous_revision_run_ids`。

---

### 3.2 `OnlineEvalPolicy` + `OnlineEvalSchedulerJob`

#### 1. 核心数据流与隔离边界

```mermaid
flowchart LR
    ProdRuns[("app.agent_runs<br/>(triggered_by != EVALUATION,<br/>status = COMPLETED)")] -->|"游标增量扫描 (30s)"| OnlineJob["OnlineEvalSchedulerJob"]
    Policy[("app.eval_online_policies")] --> OnlineJob
    OnlineJob -->|"确定性哈希采样 + 日预算熔断检查"| Samples[("app.eval_online_samples<br/>(独立表, 永不写 eval_runs)")]
    Samples -->|"低优先级限额队列"| GraderPool["OnlineGradingWorker<br/>(复用 EvalGraderEngine)"]
    GraderPool -->|"ModelPricingService 结算 Judge 成本"| Samples
    Samples -->|"低分样本筛选 -> 一键 Promote"| FromRuns["EvalFromRunsImporter"]
    FromRuns -->|"生成新 DEV DatasetRevision"| OfflineDS[("app.eval_dataset_revisions")]
```

- **绝对隔离边界**：线上抽样结果仅写入 `app.eval_online_samples`，**绝不写入 `eval_runs`、`eval_trials`、`eval_gradings`、`eval_baseline_history`**。原因：线上流量分布随时间漂移、无固定 Case 集合与确定性参考答案，混入 `eval_runs` 会破坏 Baseline 的统计可比性与 Paired Case Bootstrap 分母诚实原则。
- **Preflight Reference-free 强校验**：创建/更新 `OnlineEvalPolicy` 时强制校验 `graderSuiteId` 中所有适用 Grader 均为 Reference-free：
  - 允许：`INTENT_RESOLUTION`、`TASK_ADHERENCE`、`TOOL_CALL_ACCURACY`、`GROUNDEDNESS`（`groundingSource != "CONTEXT_DOCS"`）、`LLM_RUBRIC`（`useCaseRubric == false` 且 `rubricPrompt` 非空，`LlmRubricGrader.java:39-43`）。
  - 拒绝：`EXACT`、`CONTAINS`、`REGEX`、`JSON_ASSERTION`、`TRAJECTORY_MATCH`、`PYTHON_SCRIPT`、`GROUNDEDNESS(CONTEXT_DOCS)`、`LLM_RUBRIC(useCaseRubric=true)`。

#### 2. 采样算法、防自循环与 `dailyBudgetUsd` 熔断口径

1. **防自循环采样（解决 `DIFF-08`）**：
   - 在 `TriggerType`（`core-ai-server/src/main/java/ai/core/server/domain/TriggerType.java:6-12`）新增 `EVALUATION`，`EvalAgentRunGateway.start`（`EvalAgentRunGateway.java:46`）改传 `TriggerType.EVALUATION`；
   - `OnlineEvalSchedulerJob` 扫描 `app.agent_runs` 时固定过滤 `status = 'COMPLETED' AND triggered_by <> 'EVALUATION'`，杜绝离线评估触发线上抽样的死循环。
2. **增量游标 + 确定性哈希采样**：
   - 策略首次创建/启用时将 `last_scanned_completed_at` 设为 `now`，**不回溯历史旧 Run**，防止冷启动打爆预算。
   - `OnlineEvalSchedulerJob`（在 `EvaluationModule` 注册，每 **30 秒** 执行一次）按 `(completed_at, id) > (last_scanned_completed_at, last_scanned_run_id)` 每批最多扫描 `200` 条。
   - 确定性采样桶：`bucket = Long.remainderUnsigned(first8BytesSha256(policy.id + ":" + run.id), 10_000L) / 10_000.0`，当 `bucket < policy.sampleRate` 命中，写入 `eval_online_samples (status = 'PENDING', sampled_date = todayUtc)`（`ON CONFLICT (policy_id, agent_run_id) DO NOTHING`）。
3. **`dailyBudgetUsd` 熔断口径（价格、结算时机与并发预留）**：
   - **计价口径**：仅核算线上抽样触发的 **Judge 调用成本**（不计生产 Agent 自身已发生的运行费用），由 `EvalDecisionJudgeGateway` 通过 `ModelPricingService.resolve(...)`（`EvalDecisionJudgeGateway.java:197-206`）计算精确 USD 写入 `eval_online_samples.estimated_cost_usd`。
   - **未配置定价兜底（Fail-closed）**：若 `ModelPricingService` 返回 `costUsd == null`，按保守估算单价 `inputTokens * 5e-6 + outputTokens * 15e-6`（最低 `$0.005/sample`）计入预算消耗并打告警日志，防止无价模型绕过熔断。
   - **结算窗口与预留**：按 **UTC 自然日** 统计。每次抽样前计算：
     `spentTodayUsd = SUM(estimated_cost_usd) WHERE policy_id = ? AND sampled_date = todayUtc`
     `reservedInFlightUsd = count(status IN ('PENDING','GRADING')) * max(avgCostLast20Samples, 0.01)`
     当 `spentTodayUsd + reservedInFlightUsd >= policy.dailyBudgetUsd` 时，原子更新 `circuit_broken_date = todayUtc, circuit_broken_at = now`，将本策略剩余 `PENDING` 样本置 `SKIPPED_BUDGET`，写入审计事件 `ONLINE_EVAL_BUDGET_TRIPPED`；次日 UTC `00:00:00Z` 自动恢复。
   - **评分算力隔离**：线上抽样评分使用独立低优先级有界池（默认 2 线程、队列上限 32），不与离线正式 Run 争抢 `EvalGradingExecutor` 的 8 线程（`EvalGradingExecutor.java:38-39`）。
4. **低分样本转离线回归 Case 数据流**：
   - 用户在 UI 调用 `GET /api/evaluations/:id/online-samples?max_score=0.6&only_unexported=true` 定位低分/失败样本；
   - 勾选后调用 `POST /api/evaluations/:id/online-samples/promote`（内部查出对应 `agentRunIds`，校验权限并委托 `EvalFromRunsImporter` 生成新 `DEV` `DatasetRevision`，自动附加 tag `"source:online-low-score"`）；
   - 导入成功后回写 `eval_online_samples.exported_dataset_revision_id = revision.id`。

---

### 3.3 core-ng 契约检查点

核实基线：`evaluation` 与 `run` 模块已全部迁移至 PostgreSQL（无 Mongo 实体，不涉及 `@MongoEnumValue`）。Phase 3 所有新增 PG Row、内部 Body 与 WebService DTO 必须满足：
1. **DTO 严禁 `Object` 与 `Map<String, Object>`**：动态字段（如 `grading_json`、`judge_usage_json`、`manifest_json`）统一用 `String`，通过 `JsonUtil.toJson()` / `JsonUtil.fromJson()` 编解码；允许 `Map<String, String>` 与强类型 `List<T>`。
2. **严禁基本类型**：所有 Entity / Row / DTO 字段使用 `Boolean`、`Integer`、`Long`、`Double`，带默认值字段必须标注 `@NotNull`。
3. **Enum 注解严格分离**：若 WebService DTO 使用枚举，每个枚举值必须标注 `@Property(name = "...")`；若 DB 实体映射使用枚举，必须标注 `@DBEnumValue("...")`；两者严禁出现在同一枚举类上（本模块推荐延续既有风格：PG Row 与 DTO 状态字段使用 `String`，由 `EvalEnums.parse` 转换，或单独建 `*View` 枚举）。
4. **类名防重**：所有新增 `core-ai-api` Request/Response/View 统一使用 `Eval` 前缀（延续 `EvalRegradeRunRequest`、`EvalGraderCatalogResponse` 规范）。
5. **绑定顺序**（`EvaluationModule.java:40-63`）：`PgOnlineEvalStore` → `EvalUserSimulator` → `EvalGraderJobRunner`（条件绑定）→ `EvalGraderRegistry`（注入 `judgeGateway` 与 `graderJobRunner`）→ `EvalFromRunsImporter` → `EvalOnlineEvalService` → `OnlineEvalSchedulerJob`。

---

## 4. 方向 C：沙箱隔离（集成契约级设计）

### 4.1 `ISOLATED_SANDBOX` Profile 复用 `SandboxService`

#### 1. Capability Preflight（严禁弱隔离降级）

在 `EvalEnums.Profile`（`EvalEnums.java:45-47`）新增 `ISOLATED_SANDBOX`。`EvalSpecService.parseProfile`（`EvalSpecService.java:167-178`）与 `EvalRunService.start` Preflight 必须全部通过以下门禁，任一不满足返回 `400 BadRequest (ISOLATED_SANDBOX_UNAVAILABLE)`：
1. `sandboxService.isSandboxEnabled(null) == true`（`SandboxService.java:353-357`）；
2. 当前 `SandboxProvider` 为 K8s 类后端（`KubernetesSandboxProvider` 或 `AgentSandboxProvider` direct-CR 模式，**禁止**走暖池 `SandboxClaim` 以免无法覆盖安全上下文与标签；`DockerSandboxProvider` 因 `DockerSandboxProvider.java:206,212-217` 固定入网且整挂 `workspaceBase`，首版直接拒绝）；
3. 运维配置项 `sys.eval.sandbox.networkPolicyVerified=true`（显式声明集群已部署针对 `core-ai/eval-isolated=true` 的 Deny-Egress `NetworkPolicy`）；
4. `EvalSnapshotBuilder.build`（`EvalSnapshotBuilder.java:70-74`）：允许 Agent 配置 `tools`（仅限本地文件/代码/bash 工具及白名单 skill，禁止未声明隔离的外部网络 MCP / API 工具）、`sandboxConfig`；冻结声明工具清单与安全基线到 `CandidateSnapshotBody`。

#### 2. 每 Trial 创建 / 重置 / 清理时机

- **创建与重置（Fresh-per-Trial，严禁复用容器与 Workspace）**：
  - 作用域键：`trialScopeId = "eval-trial:" + trial.id`（Trial 级作用域，多轮 Trial 在 `1..N` 轮内共享同一隔离沙箱状态，跨 Trial 绝对重建）。
  - 在 `SandboxService` 新增专用入口 `createIsolatedEvalSandbox(SandboxConfig config, String trialScopeId, String actorId)`：
    - 强制锁定配置：`enabled = true`、`networkEnabled = false`、`timeoutSeconds = spec.trialDeadlineSeconds + 60`、`memoryLimitMb = min(configured, 1024)`、`cpuLimitMillicores = min(configured, 1000)`、`gitRepoUrl = null`、`workspaceEnabled = false`；
    - 强制在 Pod / Sandbox CR 打标签 `core-ai/eval-isolated: "true"`（`KubernetesPodSpecBuilder.java:71-81` 与 `SandboxCRSpecBuilder.java:68-76` 补齐该标签及安全上下文传播）；
    - **显式跳过 `hubBinding.bind(...)`**（规避 `SandboxService.java:313` 默认向沙箱开放 MCP/API/LLM Hub 的安全风险）且**跳过 `SandboxSnapshotService` 恢复/捕获**（规避 v1 C22 best-effort 快照退化为空目录的风险）。
- **Fixture 只读挂载**：
  - 放开 `EvalDatasetParser.java:226-228` 对 `environment.fixture_ref` 的禁用，校验格式为受控标识（`^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$`），在 Preflight 校验 Fixture 包存在于平台只读存储且 `sha256` 匹配。
  - 在 Trial `PREPARING` 阶段、Agent 启动前，由 `EvalFixtureStager` 逐文件校验路径（拒绝绝对路径、`..`、symlink/device、总大小超 100MiB），经 `SandboxFileService` 写入 `/eval/fixture/` 后由 runtime 锁定只读权限（`chmod -R a-w /eval/fixture`，若 K8s 启用只读卷则直接 `readOnly: true` 挂载）并校验写入文件数与校验和；Agent 可写临时目录限定在 `/tmp/work`（`emptyDir` `sizeLimit` 受限）。
- **无网校验手段（Enforcement + 启动前探针）**：
  1. 集群 `NetworkPolicy` 强制拒绝 `core-ai/eval-isolated=true` Pod 的全部 Egress（含公网、内网服务、Cloud Metadata `169.254.169.254`），仅放行来自 `core-ai-server` Pod 访问 `8080` 控制端口的 Ingress；
  2. 创建就绪后、派发 Agent 前，由控制面触发一次轻量探针命令（对 `169.254.169.254:80` 与外部测试 IP 发起 1 秒超时 TCP 连接测试），**必须确认全部不可达**；若任一连通，立即销毁沙箱并 fail-closed。
- **同步清理与失败映射（`PLATFORM_ERROR / UNMEASURED`）**：
  - `AgentRunner.executeAsync`（`AgentRunner.java:216-218`）对 `TriggerType.EVALUATION` + Trial 级隔离沙箱**跳过** `RunSandboxReleaseScheduler` 的 60s 异步延迟释放；
  - 改为由 `EvalTrialExecutor` 在 Trial 采集完最终 `artifacts` 即将进入 `EXECUTION_TERMINAL`（或 Cancel / Timeout / Lease 过期进入 `FINAL`）时，**同步调用** `sandboxService.releaseSandboxStrict(trialScopeId)`（不吞异常，校验 K8s 删除返回 200/202/404）。
  - **失败映射**：以下任一环节异常均将 Trial 强制标记为 **`ExecutionResult.PLATFORM_ERROR` + `TaskResult.UNMEASURED`**（记录精确错误码，不计入 `FAILURE`）：
    - 隔离沙箱创建失败 / 就绪超时；
    - Fixture 下载、校验或只读挂载失败；
    - 启动前无网探针检测到网络泄露；
    - 终态同步清理失败（即便 Agent 原本 `SUCCEEDED`，也因无法认证环境隔离而降级为 `PLATFORM_ERROR / UNMEASURED`，同时告警触发后台孤儿 Pod GC）。

---

### 4.2 `PYTHON_SCRIPT` Grader 集成契约

严格继承 [design-agent-evaluation.md](design-agent-evaluation.md) §4.5–§4.6（line 347-390），并打通 Phase 2 `EvalGrader` SPI：

- **执行载体**：**Kubernetes 专用 Unbound `batch/v1` Job**（`EvalGraderJobRunner`），与 Agent 沙箱完全物理隔离，绝不向普通 bound sandbox 发 `/execute`。
  - 扩展 `KubernetesClient.java`（当前 lines 68-250 仅支持 Pod/Service/PVC）：新增 `createJob`、`getJob`、`deleteJob`、`createConfigMap`、`deleteConfigMap`、`getJobPodLogs`；支持独立命名空间 `sys.eval.grader.kubernetes.namespace`。
  - 输入/脚本挂载：首版针对 `<= 512 KiB` 的脚本与只读 `input.json`（envelope 字段按 v1 §4.5：`schema_version, case_id, input, reference, actual, execution, trace_summary, artifacts, grader_parameters_json`）通过短期只读 `ConfigMap` 挂载到 `/grader/main.py` 与 `/eval/input.json`（Job 终态读取后立即同步删除 Job 与 `ConfigMap`）；超过 `512 KiB` 或含大二进制 artifact 的场景返回 `UNSUPPORTED_SIZE`（留待二期独立 Staging Job + 只读 PVC，见 `Q-P3-03`）。
- **资源与超时上限（K8s Spec 硬强制）**：
  - `backoffLimit: 0`、`restartPolicy: Never`、`ttlSecondsAfterFinished: 300`；
  - CPU：`requests: 100m`，`limits: 500m`（配置上限 `1000m`）；
  - Memory：`requests: 128Mi`，`limits: 256Mi`（配置上限 `512Mi`）；
  - `/tmp`：`emptyDir { medium: Memory, sizeLimit: 64Mi }`；
  - 超时：`configJson.timeoutSeconds` 默认 `30s`，允许范围 `[5, 120]s`，Job `activeDeadlineSeconds = timeoutSeconds + 5`；
  - 输出限额：stdout 上限 `64 KiB`、stderr 上限 `16 KiB`；并发信号量默认 `4`。
- **不可信代码安全边界**：
  1. **固定镜像 Digest**：平台批准的最小 Python 标准库镜像，按 `@sha256:...` 锁定，执行 `python3 -I -S /grader/main.py /eval/input.json`，禁止 `pip install`；
  2. **零宿主机访问**：`hostNetwork/hostPID/hostIPC = false`、无 `hostPath`、`readOnlyRootFilesystem: true`；
  3. **最小权限**：`runAsNonRoot: true`、`runAsUser: 65532`、`allowPrivilegeEscalation: false`、`capabilities.drop: ["ALL"]`、`seccompProfile.type: RuntimeDefault`；
  4. **零凭证**：`automountServiceAccountToken: false`，不注入任何 `CORE_AI_*` / Hub / Session / DB 环境变量；
  5. **零网络**：Pod 标签 `core-ai/eval-grader-job: "true"`，配套 `NetworkPolicy` 显式 Deny All Egress & Ingress；
  6. **无持久化**：无持久 PVC，终态立即销毁 Job + 临时 ConfigMap；
  7. **严格输出校验与 Oracle 保护**：仅 `exitCode == 0` 且 stdout 为**唯一合法** `core-ai-grader/v1` JSON（禁止 `NaN`/`Infinity`、校验 `verdict`/`score` 一致性）才记 `COMPLETED`，其余全部记 **`GradingStatus.ERROR`**；脚本 `feedback` 与 `stderr` 默认 `ORACLE_PROTECTED`（受 `PermissionCodes.EVALUATION_ORACLE_VIEW` 过滤）。
- **与 `EvalGrader` SPI（`EvalGrader.java:20`）兼容适配**：
  - `EvalEnums.GraderKind` 新增 `PYTHON_SCRIPT`，在 `EvalGraderRegistry` 与 `EvalGraderCatalogService` 注册；
  - `PythonScriptGrader.grade(grader, context, result)` 将 `feedback`、`metrics`、`evidence` 写入 `result`，并把脚本的 `verdict`/`score` 映射为 `Double` 返回值：
    - `INDETERMINATE` → 返回 `null`（`EvalGraderEngine.java:179-182` 直接落 `INDETERMINATE`）；
    - `BOOLEAN` 模式：`PASS` → `1.0`、`FAIL` → `0.0`（若脚本附带 `score` 则校验正负一致性，矛盾则抛 `GraderInputException` 记 `ERROR`）；
    - `BOUNDED_SCORE` 模式：返回脚本 `score`（校验范围 `[0.0, 1.0]` 且与按 `failMax/passMin` 推导的 `verdict` 一致，矛盾则抛 `GraderInputException` 记 `ERROR`）。

---

## 5. 方向 D：数据库迁移（`V74`）与 WebService API 增量

### 5.1 Flyway 增量迁移脚本（按子阶段拆分：`V74` / `V75` / `V76`）

核对 `core-ai-server-db-migration/src/main/resources/db/migration/` 当前最大编号为 `V73__agent_evaluation_v2.sql`（严禁改动 `V48` 与 `V73`）。

**迁移按子阶段拆分（实施约束）**：Flyway 校验和不可变，已应用脚本禁止再追加内容。因此本节 SQL 按 Phase 3 的三个子阶段拆成三个脚本，各子阶段只建自己用得到的对象：

| 脚本 | 子阶段 | 内容 |
|---|---|---|
| `V74__agent_evaluation_multi_turn.sql` | 多轮仿真（先实施） | `eval_trials` 的 `completed_user_turns` / `conversation_stop_reason` / `trial_deadline_at`，`app.eval_trial_turns` 表 |
| `V76__agent_evaluation_online_sampling.sql` | 线上抽样（后实施） | `app.eval_online_policies`、`app.eval_online_samples`、`agent_runs_online_eval_scan_idx` |
| `V75__agent_evaluation_from_runs.sql` | from-runs 导入（先实施） | `eval_dataset_revisions.request_key` / `request_hash` |

> 实施注记（2026-12-17）：from-runs 先于在线抽样实施，为避免 Flyway 版本号跳号（`outOfOrder=false`），from-runs 占用 `V75`，在线抽样顺延为 `V76`；两个脚本的 SQL 内容不变。

`PYTHON_SCRIPT` / `ISOLATED_SANDBOX` 若不新增表则不需要迁移脚本。下面给出三个脚本的完整内容（合并展示，实施时按上表拆分）：

```sql
-- Phase 3 migrations (Proposal, idempotent) -- merged view, split per sub-phase as the table above

-- 1. eval_dataset_revisions: 支持 from-runs 接口级幂等键
ALTER TABLE app.eval_dataset_revisions
    ADD COLUMN IF NOT EXISTS request_key  TEXT,
    ADD COLUMN IF NOT EXISTS request_hash TEXT;

CREATE UNIQUE INDEX IF NOT EXISTS eval_dataset_revisions_request_key
    ON app.eval_dataset_revisions (evaluation_id, created_by, request_key)
    WHERE request_key IS NOT NULL;

-- 2. eval_trials: 多轮进度、终止原因与跨轮总截止时间
ALTER TABLE app.eval_trials
    ADD COLUMN IF NOT EXISTS completed_user_turns     INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS conversation_stop_reason TEXT,
    ADD COLUMN IF NOT EXISTS trial_deadline_at        TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS eval_trials_awaiting_next_turn_idx
    ON app.eval_trials (run_id, status)
    WHERE status = 'AWAITING_NEXT_TURN';

-- 3. eval_trial_turns: 多轮 Trial 每轮用户消息与 AgentRun 的持久映射
CREATE TABLE IF NOT EXISTS app.eval_trial_turns
(
    id                   TEXT PRIMARY KEY,
    trial_id             TEXT        NOT NULL,
    turn_index           INTEGER     NOT NULL,
    user_message         TEXT        NOT NULL,
    user_source          TEXT        NOT NULL,
    agent_run_id         TEXT,
    execution_result     TEXT,
    agent_output         TEXT,
    turn_trace_json      JSONB,
    usage_json           JSONB,
    simulator_usage_json JSONB,
    simulator_signal     TEXT,
    simulator_reason     TEXT,
    error                TEXT,
    created_at           TIMESTAMPTZ NOT NULL,
    completed_at         TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS eval_trial_turns_unique_turn
    ON app.eval_trial_turns (trial_id, turn_index);
CREATE INDEX IF NOT EXISTS eval_trial_turns_agent_run_idx
    ON app.eval_trial_turns (agent_run_id)
    WHERE agent_run_id IS NOT NULL;

-- 4. eval_online_policies: 线上 Continuous Eval 策略与预算熔断状态
CREATE TABLE IF NOT EXISTS app.eval_online_policies
(
    id                        TEXT PRIMARY KEY,
    evaluation_id             TEXT             NOT NULL,
    agent_id                  TEXT             NOT NULL,
    grader_suite_id           TEXT             NOT NULL,
    enabled                   BOOLEAN          NOT NULL DEFAULT FALSE,
    sample_rate               DOUBLE PRECISION NOT NULL,
    daily_budget_usd          DOUBLE PRECISION NOT NULL,
    min_score_alert_threshold DOUBLE PRECISION,
    last_scanned_completed_at TIMESTAMPTZ,
    last_scanned_run_id       TEXT,
    circuit_broken_date       DATE,
    circuit_broken_at         TIMESTAMPTZ,
    updated_by                TEXT             NOT NULL,
    updated_at                TIMESTAMPTZ      NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS eval_online_policies_eval_unique
    ON app.eval_online_policies (evaluation_id);
CREATE INDEX IF NOT EXISTS eval_online_policies_enabled_agent_idx
    ON app.eval_online_policies (enabled, agent_id)
    WHERE enabled = TRUE;

-- 5. eval_online_samples: 线上抽样评分结果（与离线 eval_runs / eval_trials 严格隔离）
CREATE TABLE IF NOT EXISTS app.eval_online_samples
(
    id                           TEXT PRIMARY KEY,
    policy_id                    TEXT        NOT NULL,
    evaluation_id                TEXT        NOT NULL,
    agent_id                     TEXT        NOT NULL,
    agent_run_id                 TEXT        NOT NULL,
    grader_suite_id              TEXT        NOT NULL,
    status                       TEXT        NOT NULL,
    task_result                  TEXT,
    min_score                    DOUBLE PRECISION,
    mean_score                   DOUBLE PRECISION,
    estimated_cost_usd           DOUBLE PRECISION,
    grading_json                 JSONB,
    judge_usage_json             JSONB,
    error                        TEXT,
    exported_dataset_revision_id TEXT,
    sampled_date                 DATE        NOT NULL,
    created_at                   TIMESTAMPTZ NOT NULL,
    completed_at                 TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS eval_online_samples_unique_run
    ON app.eval_online_samples (policy_id, agent_run_id);
CREATE INDEX IF NOT EXISTS eval_online_samples_eval_created_idx
    ON app.eval_online_samples (evaluation_id, created_at DESC NULLS LAST);
CREATE INDEX IF NOT EXISTS eval_online_samples_low_score_idx
    ON app.eval_online_samples (evaluation_id, min_score ASC NULLS LAST, created_at DESC);
CREATE INDEX IF NOT EXISTS eval_online_samples_policy_date_idx
    ON app.eval_online_samples (policy_id, sampled_date);
CREATE INDEX IF NOT EXISTS eval_online_samples_pending_idx
    ON app.eval_online_samples (status, created_at)
    WHERE status IN ('PENDING', 'GRADING');

-- 6. agent_runs 扫描辅助索引（加速 OnlineEvalSchedulerJob 游标查询）
CREATE INDEX IF NOT EXISTS agent_runs_online_eval_scan_idx
    ON app.agent_runs (agent_id, completed_at ASC, id ASC)
    WHERE status = 'COMPLETED';
```

---

### 5.2 WebService API 增量清单与契约检查

在 `core-ai-api/src/main/java/ai/core/api/server/evaluation/EvaluationWebService.java` 新增端点与兼容字段：

| 方法 | 路径 | 请求体 / Query | 响应体 | 状态码 | RBAC 权限 |
|---|---|---|---|---|---|
| `POST` | `/api/evaluations/:id/dataset-imports/from-runs` | `EvalImportFromRunsRequest` | `EvalImportFromRunsResponse` | `200 OK`（400/403/409） | `evaluation.manage` |
| `PUT` | `/api/evaluations/:id/online-policy` | `EvalUpsertOnlinePolicyRequest` | `EvalOnlinePolicyView` | `200 OK`（400/404） | `evaluation.manage` |
| `GET` | `/api/evaluations/:id/online-policy` | 无 | `EvalOnlinePolicyView` | `200 OK` / `404` | `evaluation.view` |
| `GET` | `/api/evaluations/:id/online-samples` | `EvalListOnlineSamplesRequest` (`@QueryParam`) | `EvalListOnlineSamplesResponse` | `200 OK` | `evaluation.view` |
| `POST` | `/api/evaluations/:id/online-samples/promote` | `EvalPromoteOnlineSamplesRequest` | `EvalImportFromRunsResponse` | `200 OK`（400/403/409） | `evaluation.manage` |

**既有 DTO 增量扩展（均向后兼容、可选字段）**：
- `CreateSpecRequest`（`core-ai-api/.../request/CreateSpecRequest.java:10-43`）：新增 `@Property(name = "simulator_model") public String simulatorModel;`、`@Property(name = "simulator_temperature") public Double simulatorTemperature;`。
- `TrialDetailView`（`core-ai-api/.../response/TrialDetailView.java:10-70`）：新增 `@Property(name = "turn_count") public Integer turnCount;`、`@Property(name = "completed_user_turns") public Integer completedUserTurns;`、`@Property(name = "conversation_stop_reason") public String conversationStopReason;`、`@Property(name = "simulator_usage_json") public String simulatorUsageJson;`、`@Property(name = "turns") public List<EvalTrialTurnView> turns;`。

**core-ng 契约检查清单**：
- [ ] 所有新增 Request/Response/View 类均带 `Eval` 前缀，无简单类名冲突；
- [ ] 全量字段无 `Object`、`Map<String, Object>` 与基本类型（全用包装类 + `@Property`）；
- [ ] 带默认值字段标注 `@NotNull`；
- [ ] 所有新增枚举（若有）在 `core-ai-api` 独立定义并逐项标注 `@Property(name = "...")`，不与 DB 枚举混用；
- [ ] 新增 API 同步覆盖 `EvaluationWebServiceContractTest`。

---

## 6. 方向 E：决策台账与已确认事项

### 6.1 Phase 3 架构决策台账（`D-P3-01` ~ `D-P3-12`）

| 编号 | 决策 | 理由 | 放弃的备选 | 影响文件 |
|---|---|---|---|---|
| **D-P3-01** | `ConversationScenario` 挂在 `CaseInput` 下，与 `EvalExecutionProfile` 正交 | 多轮交互形态与环境隔离（纯文本/Mock/沙箱）是两个独立维度，正交组合避免 Profile 组合爆炸 | 在 `EvalEnums.Profile` 新增 `SIMULATED_SCENARIO` | `EvalBodies.java`、`EvalEnums.java`、`EvalDatasetParser.java`、`EvalDatasetExtensionParser.java` |
| **D-P3-02** | `UserSimulator` 使用 `LLMProvider`（通过 `LLMProviders`），不使用 `DecisionProvider` | `DecisionProvider.java:3-7` 明确不支持文本生成，仅支持结构化判决；`LLMProvider` 原生支持多轮文本生成与 token/model 返回 | 强行扩展 `DecisionProvider` 支持自由文本 | `EvalUserSimulator.java`（新增）、`EvaluationModule.java` |
| **D-P3-03** | 通过强类型 `SimulatorInput`、零 Store/Grader 注入与金丝雀反射单测强制隔离 Oracle | 仅靠 Prompt 约束容易在未来重构时误传 `CaseBody` 导致参考答案泄露 | 将完整 `CaseBody` 传入模拟器并在 Prompt 中禁止读取 `reference` | `SimulatorInput.java`、`EvalUserSimulator.java`、`EvalUserSimulatorIsolationTest.java`（均新增） |
| **D-P3-04** | `UserSimulator` 用单一 `USER` 消息承载编号对话历史 + 纯文本 `[GOAL_REACHED]` / `[ABORT]` 控制信号 | 避免角色翻转导致跨模型角色错乱，且不依赖上游全部模型支持 `json_schema` | 翻转 `USER`/`ASSISTANT` 角色数组，或强制 JSON `responseFormat` | `EvalUserSimulator.java`（新增） |
| **D-P3-05** | 引入 `TrialStatus.AWAITING_NEXT_TURN` 与 `app.eval_trial_turns` 子表，`eval_trials.agent_run_id` 保持指向当前/末轮 Run | 保持非阻塞调度、不阻塞 `reconcileExecuting` 线程、复用现有索引与取消路径、崩溃重启可按 `(trial_id, turn_index)` 幂等恢复 | 在 worker 线程内同步 `while` 循环阻塞跑完 N 轮；或把 `agent_run_id` 改为 JSON 数组丢弃索引 | `EvalEnums.java`、`EvalTrialEntity.java`、`EvalTrialExecutor.java`、`EvalSchedulerJob.java`、`PgEvalRunStore.java`、`PgEvalTrialHelper.java`、`V74__agent_evaluation_multi_turn.sql` |
| **D-P3-06** | 跨 `AgentRun` 透传历史采用 `__eval_conversation_history` + `Agent.seedHistory`，轨迹合并按末条 `user` 切分去重 | 最小化改动 `core-ai`（仅暴露 3 行公开包装），避免重造长期 Session 状态机；按末条 `user` 切分保证多轮轨迹与工具调用零重复 | 改为绑定持久化 Chat Session；或在每次 `AgentRun` 后整份覆写轨迹 | `Agent.java`、`AgentRunBuilder.java`、`EvalAgentRunGateway.java`、`EvalTrajectoryExtractor.java`、`JudgePromptSupport.java` |
| **D-P3-07** | `simulator_usage_json` 存 `List<SimulatorUsage>`，`EvalReportBuilder` 新增 `resolveSimulatorCost` 并纳入 `costResolvedTrials` | 与 `judge_usage_json` 完全对称，避免与 Target/Judge 重复计价且 Regrade 天然保留模拟器成本 | 将模拟器 token 混入 `TrialUsage.inputTokens/outputTokens` | `EvalBodies.java`、`EvalReportBuilder.java`、`EvalTrialExecutor.java` |
| **D-P3-08** | 模拟器 `[ABORT]` 仍进 Grader 评估；模拟器自循环或上游故障标 `PLATFORM_ERROR / UNMEASURED` | 区分“Agent 能力差导致对话走不下去”与“测试模拟器自身故障”，保留 Grader 连续分证据 | 所有 `[ABORT]` 一律标 `PLATFORM_ERROR` 或一律跳过 Grader 标 `FAILURE` | `EvalTrialExecutor.java`、`EvalUserSimulator.java` |
| **D-P3-09** | `TriggerType` 新增 `EVALUATION`，离线评估派发统一传 `TriggerType.EVALUATION` | 单列过滤排除离线评估 `AgentRun`，根治 `OnlineEvalSchedulerJob` 自循环采样，同时清晰区分监控流量 | 继续传 `TriggerType.MANUAL` 并在扫描 SQL 中 `NOT EXISTS` 联查两张评估表 | `TriggerType.java`、`EvalAgentRunGateway.java`、`AgentRunTracer.java`、`OnlineEvalSchedulerJob.java` |
| **D-P3-10** | `OnlineEvalPolicy` 采用确定性哈希采样 + UTC 自然日预算熔断 + 独立表，冷启动不回溯历史 Run | 幂等可复现、避免冷启动洪峰超预算、与离线 Baseline 物理隔离 | 纯随机采样；或把线上抽样写入 `eval_runs` | `OnlineEvalSchedulerJob.java`、`EvalOnlineEvalService.java`、`PgOnlineEvalStore.java`、`V75__agent_evaluation_online_sampling.sql` |
| **D-P3-11** | `ISOLATED_SANDBOX` 走 Trial 级新建、禁 Hub 绑定、启动前无网探针、同步严格清理（清理失败判 `PLATFORM_ERROR / UNMEASURED`） | 堵住现有 `SandboxService` 默认开 Hub、异步吞清理异常与 Docker 共享网络/工作区三大隔离缺口 | 直接复用 `AgentRunner` 默认沙箱创建与 60s 延迟释放 | `SandboxService.java`、`KubernetesPodSpecBuilder.java`、`SandboxCRSpecBuilder.java`、`EvalSnapshotBuilder.java`、`EvalTrialExecutor.java`、`AgentRunner.java` |
| **D-P3-12** | `PYTHON_SCRIPT` 走 K8s `batch/v1` Unbound Job，通过 `PythonScriptGrader` 适配现有 `EvalGrader.grade(...) -> Double` SPI | 隔离不可信用户代码且零破坏 Phase 2 已落地的 10 个 Grader 与 `EvalGraderEngine` | 重构所有既有 `EvalGrader` 返回类型；或在 Agent bound sandbox 内执行评分脚本 | `KubernetesClient.java`、`EvalGraderJobRunner.java`、`PythonScriptGrader.java`、`EvalGraderRegistry.java`、`EvalGraderCatalogService.java` |

---

### 6.2 用户已确认事项（5 项，2026-12-15 全部采纳推荐 A）

用户已对下列 5 项拍板，**全部采纳选项 A**，本设计按此实施，不再作为开放问题。

| 编号 | 已确认决策 | 采纳选项 | 对设计的约束 |
|---|---|---|---|
| **Q-P3-01** | `UserSimulator` 输出 `[ABORT]` 时 Trial 落 `ExecutionResult.SUCCEEDED`，记 `conversation_stop_reason = 'ABORT'`，**仍交 Grader 对完整多轮轨迹评分** | A | 见 `D-P3-08`：仅模拟器自循环 / 上游故障才落 `PLATFORM_ERROR / UNMEASURED`；`[ABORT]` 不得跳过 Grader |
| **Q-P3-02** | `TriggerType` 新增 `EVALUATION`，`EvalAgentRunGateway.start` 改传 `TriggerType.EVALUATION` | A | 见 `D-P3-09`；`TriggerType` 新枚举值需同步前端与报表展示，并补齐 `@Property` 注解（core-ng 枚举约束） |
| **Q-P3-03** | `PYTHON_SCRIPT` 首版对 `<= 512 KiB` 脚本与 `input.json` 使用短期只读 `ConfigMap` 挂载，超限报 `UNSUPPORTED_SIZE`，Staging Job + PVC 留二期 | A | 见 `D-P3-12`；必须显式校验总大小并给出稳定错误码，不得静默截断脚本或输入 |
| **Q-P3-04** | `ISOLATED_SANDBOX` 首版仅开放已验证 `NetworkPolicy` 的 K8s 后端（`sys.eval.sandbox.networkPolicyVerified=true` + 启动前无网探针），Docker Provider 明确拒绝 | A | 见 `D-P3-11`；Docker 后端必须 fail-fast 报明确错误，不得降级为「不隔离但继续跑」 |
| **Q-P3-05** | 线上抽样采样率硬上限 `10%`、默认日预算 `$5.0`，送 Judge 前对 `input/output/toolResult` 执行统一凭据/PII 脱敏 | A | 见 `D-P3-10`；采样率超上限在校验层拒绝，脱敏在组装 Judge 输入前统一执行，不得只对部分 grader 生效 |
