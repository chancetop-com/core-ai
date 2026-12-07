# 直连 Provider 的 Trace 不上传 — Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | IMPLEMENTED（2026-12-07，评审修订后实现完成；`checkstyleMain`/`checkstyleTest`/`spotbugsMain` 全绿，`ai.core.cli.trace.*` 47 项测试通过） |
| 文档版本 | v1.1（v1.0 经 `gemini-4-neon` 评审，修订 S1-1~S1-5 / S2-1~S2-5 / S3-1~S3-5） |
| 范围 | CLI / Desktop 引擎侧 trace 采集与上传的准入判定；`core-ai` 仅新增一个只读访问器 |
| 关联文档 | 补充 `docs/cn/design-desktop-provider-identity-and-model-picker.md`（Connection-First v2）的旁路上报语义，并**修订该文档 §3.1**：Trace 归属从「平台账号（`ServerAccount`）」改为「平台路由（这次调用是否经过平台）」；trace 链路见 `docs/cn/design-live-trace-ingest.md` |
| 明确不在范围 | `core-ai-server` 任何改动、skill telemetry、本地 span 级记录、历史已上传数据的治理 |

---

## 1. 需求原文与编号

### 1.1 用户原话（原文保留）

> 之前做的这个desktop的provider identity的任务，我们还有一个东西要补充，就是如果用户走的direct的provider，那么它的trace就不应该上传到server

### 1.2 需求编号

| 编号 | 需求 |
|---|---|
| N1 | 会话走 direct provider 时，该 turn 的 trace 不上传到 core-ai-server |
| N2 | 会话走 server 连接时，trace 上传行为完全不变（实时 `start` + 增量 span + turn 末单条 root span） |
| N3 | 混合 turn（root 走 direct、turn 内有工具打 server）整棵树不上传，不做 span 级过滤 |
| N4 | 子代理的 trace 不得绕过父 turn 的抑制 |
| N5 | 判定依据是"这次调用是否经过平台"，不是"用户是否登录"、也不是"connectionId 叫什么" |
| N6 | 不上传不等于不可观测：本地仍能看到该 turn 的完整记录 |
| N7 | 不改动 skill telemetry 等其它旁路上报 |

---

## 2. 现状核对表（已逐条核对源码）

| 编号 | 事实 | 位置 |
|---|---|---|
| F1 | trace collector 的挂载条件是登录态：`auth.serverUrl()` 与 `auth.apiKey()` 都非空即挂载，之后**再也不看这次调用由哪个 provider 服务** | `core-ai-cli/.../agent/CliAgent.java:114-121` |
| F2 | `beforeAgentRun` 立刻发 `uploader.start()`，input 是用户 query → 服务端马上建 RUNNING trace 行 | `trace/TraceCollectorLifecycle.java:87-96` |
| F3 | `afterModel` 上传 `JsonUtil.toJson(req.messages)` 与 `resp.choices`（完整 prompt 与模型输出） | `TraceCollectorLifecycle.java:125-126` |
| F4 | `afterTool` 上传 tool arguments 与 result 全文（命令、文件内容、搜索结果） | `TraceCollectorLifecycle.java:162-163` |
| F5 | root span 带 query 与最终答案 | `TraceCollectorLifecycle.java:196-197` |
| F6 | turn 状态存放在 **static** `ThreadLocal<TurnState>`，collector 实例本身无状态 | `TraceCollectorLifecycle.java:38` |
| F7 | 连接会在 agent 生命周期内改变：`applyTo` 直接 `agent.setLlmProvider`；`applyStored`（会话重建）、`pinInitialModel`、`applyModel`（用户切换）三条路径都会调；**CLI REPL 的 `/model` 也会** | `appserver/EngineSessionModels.java:25-32, 55, 85, 132`；`agent/ModelPicker.java:128, 150, 171, 182` |
| F8 | Desktop app-server 侧 turn 运行期间禁止切模型（抛 `SESSION_BUSY`），全局切换会跳过 running session → **root turn 内主 agent 的 provider 不会变**。CLI REPL 没有 `SESSION_BUSY`，只靠 `readyForInput` 信号量阻塞普通 user turn；后台通知续跑期间信号量已释放，`/model` 可并发 `agent.setLlmProvider(...)` | `EngineSessionModels.java:63-65, 75`；`agent/AgentSessionRunner.java:369`；`agent/SessionTurnSender.java:58-60` |
| F9 | hook 能拿到当前 provider：`ModelGateway` 把 `agent.getExecutionContext()` 传给 hook，而 `Agent.getExecutionContext()` 每次都 `context.setLlmProvider(llmProvider)`；`beforeAgentRun` 由 `Node.aroundExecute` 触发并经多态调用同一方法 | `core-ai/.../agent/ModelGateway.java:50, 115`；`Agent.java:477-490`（`:482`）；`Node.java:244` |
| F10 | 子代理复制父 provider，但 `SubagentModelSelector` 可能换成另一个连接 | `core-ai/.../tool/tools/TaskTool.java:313`；`SubagentModelSelector.java:24-44, 89-101` |
| F11 | 子代理继承父的 lifecycle **实例**（除 Compression 外），builtin 与 profile 两条构建路径都用 `context.getLifecycle()` | `TaskTool.java:65-68, 316`；`SubagentAgentFactory.java:68`；`DefaultGeneralAgent.java:58` 等 |
| F12 | 子代理 `subContext` 在 **root turn 内**构建，`customVariables` 拷贝父 map 快照；`ExecutionContext.customVariables` 是可变 HashMap，`getCustomVariables()` 返回活引用 | `TaskTool.java:293-322`（`:298`）；`ExecutionContext.java:54, 98-99, 146-148` |
| F13 | `run_in_background` 的子代理提交到 taskManager 后台执行，其 `beforeAgentRun` 可能**晚于 root turn 结束** | `TaskTool.java:238-264`；`session/BackgroundTaskManager.java:143-153` |
| F14 | server 连接的 provider endpoint 是确定的：`auth.serverUrl() + "/api/cli/v1"`。**注意两处不一致**：① 首次 bootstrap 构造 provider 时走 `CliAppHelper`（剥离尾斜杠），而 `registerAuthListener` 三处（`EngineBootstrap` / `CliApp` / `AcpAgentRunner`）直接拼接，**未剥离尾斜杠** → `auth.json` 带尾斜杠时产生 `https://host//api/cli/v1`；② `RuntimeAuthConfig.serverUrl()` 存的**已经是拼过 `/api/cli/v1` 的 proxy URL**，与不含该路径的 `AuthConfig.serverUrl()` 不是同一个值 | `CliAppHelper.java:159-163`；`EngineBootstrap.java:55-68`；`CliApp.java:86-99`；`AcpAgentRunner.java:403-416`；`RuntimeAuthConfig.java:26, 48-49, 61-62` |
| F15 | `LiteLLMProvider.url` 是 private volatile、**无 getter**；构造与 `updateCredentials` 时 `stripTrailingSlashes` | `core-ai/.../llm/providers/LiteLLMProvider.java:72, 82-92, 104-107, 445-448` |
| F16 | connectionId 口径不可靠：`getProviderById("server")` 会回落到按 type 注册的 LITELLM，`getProviderId()` 会回落到 type 名 → legacy `litellm.api.base` 指向自建代理时 id 像 server、流量却不经过平台；且登录态下 `ProviderWiring` 会把自建 provider 直接注册成 `"server"`，连回落都不用 | `core-ai/.../llm/LLMProviders.java:106-131`；`config/ProviderWiring.java:24-27` |
| F17 | server provider 只在 signedIn 时注册到 `SERVER_CONNECTION_ID` | `config/ProviderWiring.java:24-27` |
| F18 | 未登录时 collector 不挂载（零开销）；登录后即使走 direct 也全量上传 | `CliAgent.java:114-121`（知识库 `project/cli-trace-collection.md:74-76` 不在本仓库，未核实） |
| F19 | `HttpTraceUploader` 把 `serverUrl` / `apiKey` 固化为 `private final`，**不监听** `RuntimeAuthConfig`；CLI REPL 的 `/server B` 会更新 provider 与 `RuntimeAuthConfig`，但 uploader 仍指向 Server A | `trace/HttpTraceUploader.java:136-137, 153-155`；`auth/AuthCommandHandler.java:201`；`auth/AuthManager.java:110-116` |
| F20 | `Agent.continueWithInjectedMessage()` 直接调 `runTurnsLoop`，**绕过 `Node.aroundExecute`**，因此后台通知续跑 turn **不会触发 `beforeAgentRun`**；但 `ModelGateway.aroundLLM` 仍会调 `beforeModel` | `core-ai/.../agent/Agent.java:429-441`；`Node.java:241-253`；`ModelGateway.java:50` |
| F21 | `Node.aroundExecute` 只 `catch (Exception e)`，**不捕获 `Error`**；外层 `InProcessAgentSession` `catch (Throwable)` 兜住后 turn-driver 线程继续存活 → `Error` 后静态 `ThreadLocal<TurnState>` 会残留 | `Node.java:249`；`session/InProcessAgentSession.java:122, 242`；`trace/TraceCollectorLifecycle.java:38` |

---

## 3. 第一性原理与不变量

### 3.1 判据是什么

Trace 不是日志，而是**把一段内容复制到平台上**。判断该不该复制，唯一有意义的标准是"这段内容是否经过平台"，而不是"用户是否登录"。

- 走 **server 连接**：模型调用本身经过 core-ai-server（`/api/cli/v1`），平台是这次调用的参与方 —— 内容它本来就知道，trace 只是把客户端视角补齐。
- 走 **direct provider**：请求从用户机器直达第三方，用用户自己的 key。平台不在环内：没付费、没路由、没审计权。

### 3.2 不变量

> **平台只保存它自己中介过的调用记录。**

当前实现把门槛建在身份（登录态，F1/F18）上，这是错位的判据。

### 3.3 守这条不变量的三个具体后果

1. **数据边界**：F2–F5 表明上传的是整个 turn 的全文。用户用自己 key 时的心智模型是"我本地直连"，实际全文 prompt / 代码 / 工具输出进了公司服务器并按 trace retention 留存 —— 知情同意缺口。
2. **账目正确性**：ingest 链路按 `model` / `resolvedModel` 尝试定价，direct 模型不在网关注册表里（`attributeGatewayProviders` 只能 no-op）→ 归属与成本错或空，`source=cli/desktop` 的成本分析被污染。
3. **语义一致性**：这类 trace 在服务端是"半真"记录 —— 有内容、无 provider 归属、模型名对不上注册表。

---

## 4. 判定规则

### 4.1 平台流量的定义（三方一致）

一次 turn 属于平台流量，当且仅当**三个 endpoint 规范化后完全相等**：

```
provider.endpoint()            // 本次调用实际打到的地址（provider 实例上的活值）
  == RuntimeAuthConfig.serverUrl()   // 当前活跃登录的 LLM 代理地址（活值，已含 /api/cli/v1）
  == uploader 绑定的代理地址          // 挂载 collector 时从 auth.serverUrl() 派生，构造后不变
```

- **为什么必须是三方而不是两方**（评审 S1-2）：`HttpTraceUploader` 把 `serverUrl` / `apiKey` 固化为 `private final`，不监听 `RuntimeAuthConfig`（F19）。CLI REPL 里执行 `/server B` 后，provider 与 `RuntimeAuthConfig` 都指向 B，判定会放行，但 trace 全文仍用 Key A 发往 **Server A** —— 直接违反 §3.2 不变量。加第三条（uploader 绑定地址）后，运行中切服会让第二条漂移出第三条，判定 fail-closed 并提示重启/新会话生效。
- `RuntimeAuthConfig.serverUrl()` **已含 `/api/cli/v1`**（F14②），实现时**不要**再拼一次，否则全量误抑制。
- **规范化用 `java.net.URI`，不做简单字符串处理**（评审 S1-1 / S2-2）：
  - scheme / host 转小写；path 保持原大小写（只对 scheme/host 忽略大小写）；
  - 折叠 path 中连续 `/`（消除 `https://host//api/cli/v1`）；
  - 剥离尾部 `/`；
  - 默认端口归一（`http:80` / `https:443` 省略）；
  - 解析失败（无 scheme / 无 host / 语法错误）→ 视为无法判定，fail-closed。
- 根因同时修掉：三处 `registerAuthListener` 改为调用统一的 `RuntimeAuthConfig.proxyEndpoint(serverBase)`（先剥尾斜杠再拼 `LLM_PROXY_PATH`），与 `CliAppHelper` 构造 provider 的口径一致（F14①）。

### 4.2 fail-closed

以下任一情况判定为**不上传**：

| 情况 | 原因 | 日志级别 |
|---|---|---|
| `ctx` 为 null 或 `ctx.getLlmProvider()` 为 null | 无法判定 | WARN |
| provider 不是 `LiteLLMProvider` | 当前 server 连接只以 `LiteLLMProvider` 形态存在（F14/F17）；未知形态不假设它是平台 | WARN |
| provider endpoint / 活跃 endpoint / uploader endpoint 任一无法解析 | 无法判定 | WARN |
| `RuntimeAuthConfig` 未配置（登出后） | 无法判定 | WARN |
| provider endpoint ≠ 活跃 endpoint | **direct provider / legacy 自建代理** —— 这是本设计的正常目标场景 | INFO |
| 活跃 endpoint ≠ uploader 绑定 endpoint | 运行中切服，uploader 仍指向旧服（S1-2） | WARN |
| 判定过程抛任何异常 | 旁路不得影响主流程 | WARN |

**代价不对称，必须说清**：误抑制 = 永久丢失 server 侧计费/审计数据；误上传 = 现状（没有变糟）。所以「无法判定」一律 WARN 且可 grep；只有「明确是 direct provider」这一预期场景降到 INFO，避免每次 direct turn 刷 WARN。

### 4.3 判定时机与粒度

- **逐 turn 判定，不在挂载时判定**：同一 agent 实例内连接可被 `applyModel` / `applyStored` / `/model` 改变（F7），挂载时判一次必然错。
- **在 `beforeAgentRun` 发 `start` 之前判定**（F2）：一旦 `start` 发出，服务端已建 RUNNING 行，30 分钟后会被 `StaleRunCleanupService` 标成 `run interrupted` —— 制造一条污染记录，比上传更糟。
- **turn 内主 agent 的 provider 不会变**（F8，限 Desktop app-server 与 CLI 普通 user turn），所以 root 判定一次即可覆盖整棵树。
- **判定前必须无条件 `TURN.remove()`**（评审 S1-3）：`Node.aroundExecute` 不捕获 `Error`（F21），`Error` 后静态 `ThreadLocal<TurnState>` 会残留；下一 turn 若走 direct 且抑制分支直接 return，残留 state 会让 `afterModel` / `afterTool` 把 direct 内容写进上一个 server turn 的 trace。
- **续跑 turn 在 `beforeModel` 补判定**（评审 S1-4）：`Agent.continueWithInjectedMessage()` 绕过 `beforeAgentRun`（F20），后台通知续跑 turn 派生的子代理会读到**上一 turn 的陈旧标记**（既可能泄露也可能误抑制）。`ModelGateway.aroundLLM` 仍会调 `beforeModel`，因此在 `beforeModel` 里当 `TURN.get() == null && ctx != null && ctx.getTaskId() == null` 时重算并**覆写** root 标记；仅当结果与已存标记不同时打 WARN（避免每轮 LLM 调用刷日志）。无需改动 `core-ai`。

### 4.4 子代理继承（D1 的细化）

子代理是独立 trace、独立发 `start()`，且跑在 worker 线程（F6/F11）。抑制条件：

```
抑制 = 父 turn 已抑制（从 ctx 标记读） || 自身不满足 §4.1 三方一致
```

这比"整棵树按 root 判"更严格一处：**root 走 server、子代理走 direct 时，子代理的 trace 也不上传**。理由是子的调用平台并未中介，按 §3.2 不变量本就不该进平台库；而 root 走 server 时子的 prompt 是父对话派生，不新增泄露面。

### 4.5 父判定如何传给子代理（含后台时序）

不用 collector 实例字段（后台子代理的 `beforeAgentRun` 可能晚于 root turn 结束，F13，实例标志若被下一 turn 覆盖就会漏），改用 **ctx 标记**：

- 标记键必须是 `ExecutionContext.INTERNAL_VARIABLE_PREFIX + "trace.suppressed"`（即 `"__trace.suppressed"`）——`Function` / `ToolCallParameterUtil` 只跳过 `"__"` 开头的键，其它键会被注入工具参数并发给模型（评审 S2-1）。
- 每个 turn（root 或子代理）在 `beforeAgentRun` 算出 `suppressed`，**无条件覆写**进自己 `executionContext.getCustomVariables()` 的该键（F12），使后代继承。
- `TaskTool.buildSubContext` 在 **root turn 内**拷贝父 map 快照（F12），因此后台子代理无论何时启动，读到的都是**它所属那个 turn** 的判定结果。
- 写入只发生在各自 turn 的 `beforeAgentRun`（turn 线程，早于该 turn 任何工具执行）；子代理线程读的是自己的拷贝 → 无并发写同一 map 实例。

**必须识别 root 并重置标记**：root 的 `ExecutionContext` 实例**跨 turn 复用**（`Agent.getExecutionContext()` 每次返回同一对象，只做字段刷新，F9），所以上一 turn 写入的标记会被下一 turn 误读成"父已抑制"。规则：

```
isRoot      = ctx.getTaskId() == null            // TaskTool 为子代理设置 taskId（F12）
parentFlag  = isRoot ? false : (ctx 标记 == 抑制)  // root 忽略并覆盖陈旧标记
suppressed  = parentFlag || !gate.decide(ctx).allowed()
写入 ctx 标记 = suppressed                        // 两种结果都必须写，禁止"不抑制时不写"
```

**"不抑制时不写"是错误选项**（评审 S1-5）：root ctx 跨 turn 复用，若先跑 direct turn（写 `true`）再跑 server turn 且"不抑制时不写"，陈旧 `true` 会被 `TaskTool.buildSubContext` 拷给子代理，导致 server 子代理被误抑制。

`taskId` 是子代理的语义标记（`TaskTool.java:305`），比 `sessionId` 前缀更可靠。**前置约束**：`isRoot = ctx.getTaskId() == null` 依赖 CLI 只通过 `TaskTool` 派生子代理；核心框架另一套 `SubAgentToolCall` 直接把父 `ExecutionContext` 原对象传给子代理（`taskId` 仍为 null，且并发读写同一 HashMap），当前 CLI 未挂载它，若将来挂载必须先改造（评审 S2-4）。

---

## 5. 设计方案

### 5.1 改动清单

| 层 | 文件 | 改动 |
|---|---|---|
| `core-ai` | `llm/providers/LiteLLMProvider.java` | 新增只读 `endpoint()`（返回 `url`），不改任何行为 |
| `core-ai-cli` | `auth/RuntimeAuthConfig.java` | 新增静态 `proxyEndpoint(String serverBase)`：先剥尾斜杠再拼 `LLM_PROXY_PATH` |
| `core-ai-cli` | `appserver/EngineBootstrap.java`、`CliApp.java`、`acp/AcpAgentRunner.java` | 三处 `registerAuthListener` 改用 `RuntimeAuthConfig.proxyEndpoint(auth.serverUrl())`，消除 `//api/cli/v1`（S1-1 根因） |
| `core-ai-cli` | 新增 `trace/PlatformTraceGate.java` | 三方一致判定 + URI 规范化 + fail-closed；返回 `Decision(allowed, reason, unexpected)`，自身不写 ctx |
| `core-ai-cli` | `trace/TraceCollectorLifecycle.java` | 构造增加 gate（必填）；`beforeAgentRun` 先 `TURN.remove()` 再判定，抑制则不建 `TurnState`、不调 `uploader.start()`；root / 子代理都**无条件覆写** ctx 标记；`beforeModel` 在续跑 turn 上补判定 |
| `core-ai-cli` | `agent/CliAgent.java` | 挂载时传入 gate（活跃 endpoint 取 `RuntimeAuthConfig` 活值，uploader endpoint 由 `auth.serverUrl()` 派生） |
| `core-ai-cli` | `trace/TraceCollectorLifecycleTest.java`、新增 `trace/PlatformTraceGateTest.java` | 存量 10 个用例改传真实平台 `ExecutionContext`（原 `ctx = null` 在 fail-closed 下会全部被抑制）；新增抑制 / 规范化 / 三方漂移 / 续跑刷新用例 |

服务端零改动；旧客户端行为不变（不发就没有）。

### 5.2 抑制后的行为

`beforeAgentRun` 不建 `TurnState` 也不发 `start` → 后续 `beforeModel` / `afterModel` / `beforeTool` / `afterTool` / `finish` 全部因 `state == null` 提前 return —— 这是现有代码已有的形状（`TraceCollectorLifecycle.java:104, 113, 143, 153, 187`），改动面很小。

`HttpTraceUploader` 的进程级队列、`flush()`、desktop 关闭时的 `flush(3s)` 都不需要改：没有 offer 就没有待发记录。

### 5.3 为什么不按 span 过滤

root span 的 input/output 就是用户 query 与最终答案，tool span 的 output 是 direct 模型写出来的东西 —— 按 span 过滤必然漏内容。混合 turn（N3）因此只能整棵树不传。代价是 turn 内打 server 的工具（remote agent / hub MCP / server 媒体 / decide / summarize_pdf）失去客户端视角的 span；它们在服务端有自己的 span，影响有限。

### 5.4 本地可观测（N6）

不上传不等于不可观测。现状已足够：

- 位置：`~/.core-ai/sessions/<workspace-dir>/<sessionId>.events.jsonl`（+ 同名 `.blobs/` 存大字段），append-only，每行一个 `TranscriptRecord`。
- 覆盖：`turn_start`（inputs / model / thinking_level）、`assistant_text`（输出全文）、`reasoning`、`tool_start`（arguments / diff）、`tool_result`（result 全文 / status / durationMs）、`turn_complete`（output / duration_ms / input·output·cached tokens / cost_usd）、`error`、`steer`、`compression`、`plan_update`、`task_status`、`rewind`。
- **适用范围（评审 S3-2）**：CLI 与 Desktop app-server 成立。**ACP 模式不成立** —— `AcpAgentRunner` 未接入 `TranscriptRecorder`，不写 `.events.jsonl`，只有 `TurnPersistence` 会话快照。

本期不补 span 级本地记录（ttft / firstContentMs、上游回显 resolvedModel、逐次调用 token 细分、span 父子树），列为后续增量。

---

## 6. 失败路径与边界用例

| 用例 | 期望行为 |
|---|---|
| root direct，已登录 | 零上传（无 start / span / final）；本地 jsonl 完整；INFO 一条 |
| root server，全局默认 direct | 正常上传 |
| root direct + 子代理 server | 子代理零上传（父标记） |
| root server + 子代理 direct | 子代理零上传（自身 provider 非平台） |
| root direct + `run_in_background` 子代理（跨 turn 才启动） | 零上传（ctx 快照） |
| 同一 session 先 direct turn 再切 server turn | 逐 turn 判定：前者不传、后者传（root 必须重置上一 turn 的陈旧标记，见 §4.5） |
| root server turn 之后再跑 direct turn（同一 ctx 实例） | 后者不传；不得因陈旧标记反向影响前者 |
| `auth.json` 的 `server_url` 带尾斜杠（`https://host/`） | 正常上传（三处拼接点已剥尾斜杠 + URI 折叠 `//`） |
| `https://host:443/api/cli/v1` vs `https://host/api/cli/v1` | 视为相等（默认端口归一） |
| CLI REPL 运行中 `/server B` | 零上传 + WARN（uploader 仍绑 Server A，三方不一致）；重启/新会话后恢复 |
| 上一 server turn 抛 `Error`（非 `Exception`）后跑 direct turn | 零上传（`beforeAgentRun` 无条件 `TURN.remove()`，残留 state 不得串写） |
| 后台任务完成触发续跑 turn（绕过 `beforeAgentRun`），该 turn 再派生子代理 | 子代理按**续跑 turn 的实际连接**判定（`beforeModel` 刷新标记），不得继承上一 user turn 的陈旧值 |
| 同一 ctx：direct turn → server turn → server turn 派生子代理 | 子代理必须上传（标记被覆写为 `false`） |
| 3 层嵌套：`root server → sub1 direct → sub2 server` | sub1、sub2 均零上传 |
| turn 运行中尝试切模型 | 现状不变（Desktop `SESSION_BUSY`），root 判定不受影响 |
| legacy `litellm.api.base` 指向自建代理（id 仍像 `server`） | 零上传（endpoint 不等） |
| provider 为 null / 非 `LiteLLMProvider` / `ctx` 为 null / 活跃 endpoint 未配置 / URL 无法解析 / 判定抛异常 | 零上传 + WARN |
| 未登录 | collector 不挂载，行为不变 |
| Desktop 切服 | `auth:switch` / `auth:login` / `auth:logout` 均 `shutdownAll()` 重启引擎，进程内 uploader 绑定不会漂移 |
| 抑制后服务端 | 无残留行（未发 `start`），不会产生 `run interrupted` 污染记录 |

---

## 7. 验收标准

### 7.1 单元测试

`TraceCollectorLifecycleTest`（存量 10 个用例改为传真实平台 `ExecutionContext`；新增抑制用例）：

1. root 平台连接 → `start` / `span` / `upload` 调用次数与内容与现状一致（回归）。
2. root direct → 三类调用全部为 0。
3. root 平台 + 子 direct（ctx 无抑制标记）→ 子 turn 三类调用为 0。
4. root direct + 子平台（ctx 带抑制标记）→ 子 turn 三类调用为 0。
5. provider null / 非 `LiteLLMProvider` / `ctx` 为 null / endpoint 不等 / 活跃 endpoint 为空 → 抑制。
6. gate 抛异常 → 抑制且不向外抛（`safe()` 语义保持）。
7. ctx 标记**两种结果都写**（`true` / `false`），键名以 `ExecutionContext.INTERNAL_VARIABLE_PREFIX` 开头。
8. **root 重置陈旧标记**：同一 ctx 实例先跑抑制 turn、再跑平台 turn → 后者必须上传；再由该平台 turn 派生子代理 → 子代理必须上传。
9. 子代理（`taskId != null`）读取父标记：标记为抑制时，即使自身 provider 是平台连接也零上传。
10. 上一 turn 残留 state（模拟 `Error` 后未 `finish`）→ 下一 direct turn 零上传（`TURN.remove()` 生效）。
11. 续跑 turn（不调 `beforeAgentRun`，直接 `beforeModel`）→ root 标记被刷新；`start` / `span` 仍为 0（延续现状）。

`PlatformTraceGateTest`（纯判定，无生命周期）：

12. 三方一致 → allowed。
13. provider endpoint ≠ 活跃 endpoint → 抑制且 `unexpected=false`（预期 direct）。
14. 活跃 endpoint ≠ uploader 绑定 endpoint（切服漂移）→ 抑制且 `unexpected=true`。
15. 规范化：尾斜杠、`//` 折叠、默认端口、大小写、path 大小写敏感。
16. 无法解析的 URL / null / 空 → 抑制且 `unexpected=true`。
17. provider 非 `LiteLLMProvider`（含 null）→ 抑制且 `unexpected=true`。

### 7.2 Dev 环境 E2E

1. 已登录 dev + 默认连接为 direct → 发一轮含工具调用的 turn → 服务端查无新 trace；本地 jsonl 有 `turn_start` / `assistant_text` / `tool_start` / `tool_result` / `turn_complete`。
2. 同一 session 切到 server 连接 → 再发一轮 → 服务端出现 trace，span 数与内容与改动前一致。
3. root direct + `run_in_background` 子代理 → 服务端查无 trace。
4. 回归：纯 server turn 的实时上报（≤2s 出现 RUNNING、终态一致）不受影响。

---

## 8. 决策台账（ADR）

**用户原始约定（D1–D3）**：D1 = 混合 turn 不上传、不做 span 级过滤；D2 = 完全不上传、不要 metadata-only；D3 = 用 endpoint 判定而不是只看 `connectionId == "server"`。D4 = 本地已有 JSONL 即可查看记录，本期不新增本地 span 级 trace。

| 编号 | 决策 | 理由 | 主要替代方案及未选原因 | 代价 | 状态 |
|---|---|---|---|---|---|
| ADR-01 | 判定依据为"调用是否经过平台"，用 provider endpoint 与登录 server 的 cli 代理 endpoint 比对 | 唯一与不变量一致的判据；endpoint 口径能正确处理 legacy 自建代理（F16） | 1) connectionId == `server`：F16 证明会被 legacy 配置骗过；<br>2) 登录态：正是现状的错位判据 | 需在 `core-ai` 加一个只读访问器 | 已确认（用户 D3） |
| ADR-02 | 混合 turn 整棵树不上传，不做 span 级过滤 | root/tool span 的内容本身就是 direct 模型的产物（§5.3），过滤必漏 | span 级过滤：泄露面无法封闭 | turn 内打 server 的工具失去客户端视角 span（服务端仍有自己的 span） | 已确认（用户 D1） |
| ADR-03 | 完全不上传，不做 metadata-only | 用户明确"不应该上传"；model 名 + token 仍会暴露"用哪个第三方模型、用了多少" | metadata-only（token/耗时/模型）：保住用量可见性但仍有暴露 | direct turn 在 server 侧完全无用量可见性 | 已确认（用户 D2） |
| ADR-04 | 抑制判定 fail-closed；「无法判定」打 WARN，「明确是 direct」打 INFO | 误上传=现状，误抑制=永久丢数据；方向上不变量要求 fail-closed，可观测性由日志兜住。direct 是本设计的目标场景而非异常，每次 turn 刷 WARN 会淹没真正的异常 | fail-open：判不出就传，等于把不变量降级为"尽量"；全 WARN：噪声掩盖真异常 | 判定链路出 bug 时会静默少传（靠 WARN 与 E2E 发现） | 已确认（评审后收敛） |
| ADR-05 | 逐 turn 判定，判定点在 `beforeAgentRun` 发 `start` 之前，且入口无条件 `TURN.remove()` | 连接可在 agent 生命周期内改变（F7）；`start` 之后服务端已建行，会留下 `run interrupted` 污染记录；`Error` 不被 `Node.aroundExecute` 捕获会残留静态 ThreadLocal（F21） | 挂载时判一次：F7 证明必然错 | 每 turn 一次轻量判定 | 已确认（评审 S1-3 补 `TURN.remove()`） |
| ADR-06 | 子代理抑制 = 父已抑制 \|\| 自身非平台；父判定经 `ExecutionContext.customVariables` 快照传递，且 root 与子代理都**无条件覆写**标记 | 后台子代理可能跨 turn 启动（F13），实例级标志会被下一 turn 覆盖；ctx 快照在 root turn 内捕获（F12）；root ctx 跨 turn 复用，"不抑制时不写"会留下陈旧 `true`（评审 S1-5） | 1) 实例级 volatile 标志：后台时序漏；<br>2) 整棵树只按 root 判：root server + 子 direct 会把未中介的调用传上去 | root server + 子 direct 时子 trace 不上传（比 D1 字面更严格） | 已确认（评审后收敛） |
| ADR-07 | 不改 skill telemetry | 上报内容是 skill 身份/路径，不含对话内容，不在本不变量内；且自带 offline queue + replay，改动会扩大风险面 | 一并抑制：范围外 | direct turn 仍会有 skill 遥测上传 | 已确认（用户 2026-12-07） |
| ADR-08 | 本地可观测沿用现有 transcript jsonl，本期不补 span 级本地记录 | 现有 jsonl 已覆盖内容、工具调用与结果、token/成本/耗时（§5.4） | 另写一份本地 trace 文件：与 transcript 双轨，易漂移 | ttft / resolvedModel / 逐次 token / span 树在本地仍不可见；ACP 模式连 jsonl 也没有（§5.4） | 已确认（用户 D4） |
| ADR-09 | 判定要求 provider / 活跃 / uploader **三方 endpoint 一致**，漂移即 fail-closed | `HttpTraceUploader` 把目标固化为 `private final`（F19），CLI REPL 运行中 `/server B` 会让两方判定放行但实际发往旧服 —— 跨服泄露 | 1) 只比两方（v1.0）：S1-2 证明会跨服泄露；<br>2) 让 uploader 动态跟随 `RuntimeAuthConfig`：涉及 `insecure` 标志与旧队列混发，复杂度与风险更高 | 运行中切服后该会话在重启/新会话前不上传（附带 WARN 提示） | 已确认（评审 S1-2） |
| ADR-10 | 续跑 turn 在 `beforeModel` 补 root 判定 | `continueWithInjectedMessage()` 绕过 `beforeAgentRun`（F20），派生的子代理会继承上一 user turn 的陈旧标记 | 改 `core-ai` 让续跑也走 `aroundExecute`：改动面扩大到框架层 | 续跑 turn 自身仍不产生 client trace（延续现状，只修标记） | 已确认（评审 S1-4） |
| ADR-11 | endpoint 规范化用 `java.net.URI`，并同时修掉三处拼接点的尾斜杠根因 | 简单 `stripTrailingSlashes` 无法消除 path 中间的 `//`（S1-1），也漏默认端口（S2-2） | 只做字符串处理：S1-1 / S2-2 证明会误抑制 | host 含下划线等 `URI.getHost()` 返回 null 的写法会 fail-closed（极罕见） | 已确认（评审 S1-1 / S2-2） |

---

## 9. 风险与明确不做的事

### 9.1 风险与缓解

| 风险 | 影响 | 缓解 |
|---|---|---|
| 判定链路出 bug 导致 server turn 被误抑制 | 永久丢失 server 侧计费/审计数据，且无告警 | 「无法判定」必打 WARN（可 grep）；单测覆盖全部判定分支；dev E2E 双向验证（direct 不传 / server 传） |
| 将来 server 连接改用非 `LiteLLMProvider` 形态 | 全部 turn 被判为非平台 → 全量抑制 | 判定集中在 `PlatformTraceGate` 一处，加注释与"未知形态不假设是平台"的单测；形态变更时该处必须同步 |
| 运行中切服后长时间不上传 | 该会话的 server trace 丢失 | 漂移打 WARN 并提示重启/新会话生效（ADR-09）；Desktop 切服本身会重启引擎，不受影响 |
| 抑制后开发者误以为"本地也没记录" | 排查困难 | 文档与日志文案指向本地 jsonl 路径；ACP 例外已写明（§5.4） |
| `customVariables` 保留键与既有键冲突 / 泄漏进工具参数 | 误读标记；把内部状态发给模型 | 键名固定为 `ExecutionContext.INTERNAL_VARIABLE_PREFIX + "trace.suppressed"`，并在单测断言前缀（评审 S2-1） |
| `SubAgentToolCall`（核心框架第二套子代理封装）将来在 CLI 挂载 | `taskId == null` 判定失效 + 并发读写父 HashMap | §4.5 已写明前置约束；挂载前必须先改造（评审 S2-4） |

### 9.2 明确不做的事（Non-Goals）

1. 不改 `core-ai-server`（无 API、无 schema、无 migration）。
2. 不改 skill telemetry 及其它旁路上报。
3. 不做 metadata-only 上传模式。
4. 不补本地 span 级记录（ttft / firstContentMs / resolvedModel / 逐次 token / span 树）。
5. 不清理、不回溯历史上已上传的 direct trace（如需治理另开任务）。
6. 不改变未登录、纯 server 连接等既有路径的行为。
7. **不改 OTel `LLMTracer` 链路**（评审 S3-5）：用户在 `agent.properties` 显式配置 `trace.otlp.endpoint` 时，`AgentBootstrap` / `ProviderWiring` 会把自配 tracer 注入包括 direct 在内的所有 provider；该链路不经过 core-ai-server ingest，不在本不变量范围内。

---

## 10. 实施计划

一次交付，改动集中在 7 个文件 + 2 个测试类：

1. `core-ai`：`LiteLLMProvider` 增加只读 `endpoint()`。
2. `core-ai-cli`：`RuntimeAuthConfig.proxyEndpoint()` + 三处 `registerAuthListener` 改用（消除 `//api/cli/v1`）。
3. `core-ai-cli`：新增 `PlatformTraceGate`（三方一致 / URI 规范化 / fail-closed / 分级日志）。
4. `core-ai-cli`：`TraceCollectorLifecycle` 接入 gate（`TURN.remove()` + `beforeAgentRun` 前置判定 + 无条件覆写 ctx 标记 + `beforeModel` 续跑刷新），`CliAgent` 传入。
5. 单测更新与新增（`TraceCollectorLifecycleTest` + `PlatformTraceGateTest`）；`checkstyleMain` / `spotbugsMain` / `:core-ai-cli:test` 全绿。
6. dev E2E（§7.2 四条）。
7. 版本号 bump 并入本次功能 commit（不单独成 commit）。

---

## 11. 评审记录

| 项 | 内容 |
|---|---|
| 评审模型 | `gemini-4-neon`（agy CLI，只读 plan 模式） |
| 评审产出 | `.core-ai/tmp/agy-review-trace-suppression.log`（37,208 bytes，exit=0） |
| 结论 | 修订后可实现；5 处 S1、5 处 S2、5 条 S3 |
| 主 agent 自评 | 抽核 4 条最关键机制断言（`Agent.continueWithInjectedMessage` 绕过 `Node.aroundExecute`、`Node` 只 `catch (Exception)`、`HttpTraceUploader` 固化 `private final`、`CliAppHelper` 剥尾斜杠 vs `EngineBootstrap` 直接拼接）**全部成立**；`RuntimeAuthConfig.serverUrl()` 已含 `/api/cli/v1` 亦核实 |
| 未核实项 | `project/cli-trace-collection.md:74-76` 不在本仓库；D1–D3 原始约定未附原文（已按会话记录补入 §8）；未执行构建/测试/静态检查（评审为只读）；Desktop `AuthStore.ts` 的 `normalizeServerUrl` 细节未展开 |
| 处置 | S1-1~S1-5 全部修入设计并落到实现；S2-1~S2-5 全部采纳；S3-1~S3-5 全部采纳 |
