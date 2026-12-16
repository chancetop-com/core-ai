# Gateway 按流量平面分流（Traffic Plane Routing）技术设计

> 状态：**设计定稿（待实现）**（D1–D13 全部拍板完毕）
> 范围：`core-ai-server` 的 Gateway 路由引擎、共享尝试规划器（`GatewayAttemptPlanner`）、HTTP 代理与 CLI 代理链路（含首字节前 failover）、Provider/独立策略数据模型、模型目录、可观测性与对账、Settings 管理界面
> 非范围（本期不做）：排队机制（任何 `MaxQueueWait`）、`AGENT` 跨池、媒体/语音/决策端点纳入平面路由、跨池替换不同 `modelId` 或不同能力模型、月度溢出硬预算上限（Phase 2）、客户端 `X-Core-AI-Call-Id` 精确归因（Phase 2）、服务端 CLI 代理 tracing 重构（另案评估）

---

## 0. 评审修订记录

- **评审文档**：`docs/cn/review-gateway-traffic-routing.md`（2026-12-02，对照源码逐条复核）
- **Blocker 处置**：
  1. **B1（SSE 响应头回传不可实现）**：核实 `SsePreflight.Result` 无 header 通道、`core-ng` `Channel` 无 header 方法且 `PatchedServerSentEventHandler.startStream()` 在 `onConnect` 前已提交响应头。已**彻底删除**响应头回传设计，改为三层演进方案（见 §5.6.2）：本期采用 `IngestService` 按 `EXTERNAL` 平面唯一反推（多 Provider 时降级 `null` + WARN）；后续可选 `X-Core-AI-Call-Id` 关联；服务端开启 CLI tracing 另案评估。
  2. **B2（平面传递机制自相矛盾）**：核实 `LLMProvider.completionStream(...)` 为 `final`，单纯重载无法透传 plane。选定 **方案 (b)**：在 `GatewayLLMProvider` 三参重载内用 `try / finally` 作用域 `ThreadLocal` 承载 plane，`resolveRoute` 读取、缺省 `AGENT`、`finally { PLANE.remove(); }`；并记录否决 `CompletionRequest` 新增字段的理由（见 §5.2.1）。
- **已拍板决策反转与收敛**：
  1. **D3 / D11（反转）**：开发体验优先，原「默认 Fail-Closed、429 不跨池」作废；改为 `EXTERNAL` 平面遇到**配额类错误**默认跨池溢出到官方池（仅限同一逻辑 `modelId` 也存在的池），并新增溢出自身熔断保护官方容量（见 §5.3、§6）。
  2. **D8（反转）**：`GatewayProxyService` 首字节前 failover 从 Phase 2 提到**本期实现**，与 `GatewayLLMProvider` 共用 `GatewayAttemptPlanner`，避免 Claude Code 与 CLI 体验割裂。
  3. **D10（取消）**：取消一切排队 / `MaxQueueWait` 方案；快速换池或明确失败优于不可预期等待。
  4. **D12（确认）**：`AGENT` 平面**永不跨池**、固定走官方池，保障业务 Agent 可用性；官方池由此成为唯一元数据权威，使 **D6（`modelBindings`）** 成为第一期结构必要项。
- **Major / Minor 全量收口**：独立单行策略表 `app.gateway_routing_policy`（M5）、策略启用时 `pool` 为空校验与新 Provider 默认 `official`（M1）、Provider 模型管理模式显式二选一 `EXPLICIT_ROWS | BINDINGS`（M3）、绑定校验官方池存在（M4）、补齐 `GeminiVideoUnderstandingService:76` 与编译期强平面入口（M6）、订阅制 `monthlyFixedCostUsd` 月度三栏对账（M7）、5 条 Minor 及路径行号勘误均已合入正文。

---

## 1. 需求原文与解读

### 1.1 用户需求原文

> 我现在有一个需求，就是core-ai-server的gateway中，公司采购了一个coding plan的套餐neolink，现在的要求是如果是gateway进来的我们开发发起的请求都走coding plan的provider，而core-ai-server上的agent都走官方的api（或者未来公司采购的另一个provider），你分析一下如何比较好的支持这个需求，并减少我再管理的负担

### 1.2 核心诉求拆解

本需求包含三层明确诉求（含 2026-12-02 评审与拍板补充）：

1. **按流量平面（Traffic Plane）分流，且业务 Agent 与开发套餐彻底隔离**：
   - **外部开发者流量平面（`EXTERNAL`）**：开发者从本机（Claude Code、Codex、Cursor、IDE 插件、OpenAI/Anthropic SDK、以及 `core-ai-cli` / `core-ai-desktop` 本地会话）经 `core-ai-server` 发起的 LLM 对话请求，主路由走公司采购的 Coding Plan（如 `neolink`）；当 Coding Plan 出现配额/限流类错误时，**开发体验优先，默认无感溢出到官方池**（同 `modelId`、首字节前切换、带溢出熔断与告警）。
   - **服务端 Agent 流量平面（`AGENT`）**：在 `core-ai-server` 进程内运行的 Agent，**固定走官方池、永不跨池**（保障业务 Agent 的可用性、质量基线与隔离性）。
2. **最小化日常管理负担**：
   - 官方池是唯一的模型能力元数据权威（25+ 能力字段只维护 1 份）；Coding Plan 侧只维护轻量 `modelBindings`，彻底消除双份模型行漂移；
   - 加模型、换 Coding Plan 上游、Coding Plan 临时停用、接入第 N 个官方 Provider、排查单次请求路由归属、月底按套餐/按量/溢出对账等高频运维动作控制在 **≤ 1 步配置操作**，未来扩容新 Provider/新池**无需改代码**。

---

## 2. 现状核对

以下事实均已对照当前仓库源码复核；差异与缺口均以**【差异/补充】**标出。

| # | 主题 | 源码证据（`path:line`） | 核实结论与差异/补充 |
|---|---|---|---|
| 1 | HTTP Gateway 外部入口 | `core-ai-server/src/main/java/ai/core/server/GatewayModule.java:180-202`<br>`core-ai-server/src/main/java/ai/core/server/PlatformApiModule.java:39-42`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayProxyService.java:76-93, 140-270, 400-407` | `GatewayModule` 注册 `/api/gateway/v1/models`、`chat/completions`、`responses`、`messages`、`messages/count_tokens`、`images/*`、`videos/*`、`decisions` 及 3 个 SSE 监听器。`GatewayProxyService.prepare()`（:254）与 `countMessageTokens()`（:78）直接调 `routingEngine.route()`，**不经过 `GatewayLLMProvider`**。<br>**【补充】** `PlatformApiModule.java:39-42` 注册了 `/api/gateway/v1/audio/{transcriptions,speech}`。<br>**【差异 1】** `GatewayProxyService` 当前**无 failover/retry 代码**。<br>**【差异 2】** `GatewayProxyService.response()`（:400-407）只转发 `body`/`status`/`contentType`，**丢弃了上游 `Retry-After` 等所有响应头**。 |
| 2 | CLI 与桌面端代理入口 | `core-ai-cli/src/main/java/ai/core/cli/auth/RuntimeAuthConfig.java:26`<br>`core-ai-server/src/main/java/ai/core/server/SessionModule.java:149-151`<br>`core-ai-server/src/main/java/ai/core/server/web/sse/CliProxyChannelListener.java:34-112`<br>`core-ai-desktop/src/main/engine/EngineSupervisor.ts:1-68`<br>`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineBootstrap.java:55-68`<br>`core-ai-cli/src/main/java/ai/core/cli/hub/model/ModelHubClient.java:22, 41-45`<br>`core-ai/src/main/java/ai/core/llm/providers/LLMRetrySupport.java:29-34, 49-63` | CLI、ACP（`AcpAgentRunner.java:406`）与桌面端（`EngineSupervisor` 拉起内置 `core-ai-cli app-server`，`EngineBootstrap.java:58`）统一使用 `/api/cli/v1`（保留废弃别名 `/api/litellm/v1/chat/completions`）。`CliProxyChannelListener.onConnect()`（:71-112）设置 `passthrough=true`（:79）后调 `llmProviders.getProvider().completionStream(..., false)`（:86）。CLI 的 `model` 一次性调用走 `/api/gateway/v1/chat/completions`（`ModelHubClient.java:22,44`）。<br>**【补充】** 客户端 `LLMRetrySupport.retryable()`（:57）对 429 自动重试 3 次（1s/2s/4s，共约 7s），对 402 不重试。 |
| 3 | 服务端 Agent 进程内调用 | `core-ai-server/src/main/java/ai/core/server/GatewayModule.java:121-140`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayLLMProvider.java:118-126, 327-361`<br>`core-ai/src/main/java/ai/core/llm/LLMProvider.java:186-221`<br>`core-ai-server/src/main/java/ai/core/server/agent/SubAgentAssembler.java:211`<br>`core-ai-server/src/main/java/ai/core/server/run/AgentRunBuilder.java:433`<br>`core-ai-server/src/main/java/ai/core/server/run/LLMCallExecutor.java:90, 233`<br>`core-ai-server/src/main/java/ai/core/server/agenthub/AgentHubService.java:154-156`<br>`core-ai-server/src/main/java/ai/core/server/domain/GeminiVideoUnderstandingService.java:76`<br>`core-ai-server/src/main/java/ai/core/server/web/auth/AuthInterceptor.java:88-92` | `GatewayModule` 绑定 `GatewayLLMProvider`（:137）并将其设为默认 Provider（**:139**）。所有服务端 Agent 会话、后台 Run、Workflow、定时任务、Trigger、IM 渠道、A2A、`core-ai-cli agent run`（`agenthub/AgentHubService.java:154-156`）、沙箱 `s.llm_call[...]`、Self-Harness、Replay、Memory Consolidation 等均走 `GatewayLLMProvider`。<br>**【补充 1】** `GeminiVideoUnderstandingService.java:76` 直接调用 `routingEngine.route(model, CHAT_COMPLETIONS)`，属于服务端 Agent 工具，必须纳入 `AGENT` 平面。<br>**【补充 2】** 基类 `LLMProvider.completionStream(...)` 为 **`final`**（:194-221），子类不能覆写该入口。<br>**【核实边界】** 全仓 `core-ai-server/src/main` 不存在服务端 Agent 经 HTTP 调自身 `/api/gateway/v1/*` 的代码；`AuthInterceptor.java:88-92` 阻止 sandbox token 访问 `/api/sandbox-hub` 之外任何路由。 |
| 4 | 路由算法与存储 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayRoutingEngine.java:25-33, 76-124, 293-299, 332-363`<br>`core-ai-server/src/main/java/ai/core/server/GatewayStoreModule.java:17-18`<br>`core-ai-server/src/main/java/ai/core/server/gateway/PgGatewayProviderStore.java:16-18`<br>`core-ai-server/src/main/java/ai/core/server/gateway/PgGatewayModelStore.java:16-18`<br>`core-ai-server-db-migration/src/main/resources/db/migration/V7__gateway_config.sql:1-16` | 依次尝试：精确 `modelId` → `provider.modelPrefix + modelId` → endpoint 不支持报 400 → `isDisabled()` 拒绝 → `MESSAGES` 端点的 `messagesFallback` → 注册表非空拒绝 → `legacyRoute`。5s 内存快照缓存 + `invalidate()`。Gateway 配置已持久化在 PostgreSQL JSONB 表 `app.gateway_provider`、`app.gateway_model`；当前最大 Flyway 版本为 `V66`，下一可用版本为 `V67`。 |
| 5 | 同 `modelId` 多 Provider 语义 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayRoutingEngine.java:309-322`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayModelService.java:297-301`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayLLMProvider.java:201-217` | 同 Provider 内禁止重复 `modelId`；跨 Provider 按 `priority → modelId → provider.name → model.id` 排序。<br>**【差异】** `GatewayLLMProvider.attempts()`（:201-217）只沿主行的 `fallbackModelIds`（不同 `modelId`）展开，**目前完全不支持「同一 `modelId` 跨 Provider 切换」**。 |
| 6 | 模型与 Provider 字段 | `core-ai-server/src/main/java/ai/core/server/domain/GatewayModelConfig.java:6-107`<br>`core-ai-server/src/main/java/ai/core/server/domain/GatewayProviderConfig.java:7-75`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayModelService.java:85, 138-139, 215-221, 417-423` | `GatewayModelConfig` 携带 25+ 能力/价格字段并绑定单个 `providerId`；`clearOtherMessagesFallbacks()` 全局唯一；`importModels()`（:85, 215-221）批量导入生成完整 `GatewayModelConfig` 行。 |
| 7 | 故障切换与冷却表 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayModelFailover.java:33-116, 122-290`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayLLMProvider.java:221-233` | 60s 单进程冷却、未产出输出前切换（`OutputTrackingCallback`）、`RequestSnapshot` 恢复。<br>**【关键缺陷】** `unhealthyUntil`（:102）是 `GatewayLLMProvider` 单例共享表且**仅以 `modelId` 为键**，`healthyFirst()`（:221-233）只重排不剔除——多池下不改键会导致 coding 429 污染 AGENT 模型选择且令溢出白付一次 429 往返。 |
| 8 | 管理界面 | `core-ai-frontend/src/pages/settings/GatewayProviders.tsx:58-130`<br>`core-ai-frontend/src/pages/settings/SystemSettings.tsx`<br>`core-ai-frontend/src/pages/agents/AgentEditor.tsx:258` | `GatewayProviders.tsx` 现有 `providers` / `models` 两个 Tab；`SystemSettingsService.update()`（`SystemSettingsService.java:112-133`）为全量覆盖写，不宜承载独立演进的路由策略。 |
| 9 | 模型目录接口 | `core-ai-server/src/main/java/ai/core/server/gateway/HubModelService.java:18-33`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayProxyService.java:125-138`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayModelService.java:122-126`<br>`core-ai-server/src/main/java/ai/core/server/selfharness/SelfHarnessDispatcher.java:307` | 3 个目录面：`/api/gateway/v1/models`（外部 SDK）、`/api/hub/models`（CLI/Desktop）、`/api/gateway/models/available`（Web `AgentEditor` 与 `SelfHarnessDispatcher:307`），当前均无平面过滤。 |
| 10 | 服务端 Agent 默认模型 | `core-ai-server/src/main/java/ai/core/server/settings/SystemSettingsService.java:213-221, 253-256`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayRoutingEngine.java:233-246`<br>`core-ai-server/src/main/java/ai/core/server/run/AgentRunBuilder.java:266-274`<br>`core-ai-server/src/main/java/ai/core/server/run/LLMCallExecutor.java:138-145` | 解析链：`agent.model` → `configuredLlmModel()` → `defaultChatModelId()` → `llmModel()`。`defaultChatModelId()` 与 `enabledModel()` 当前均无平面过滤。 |
| 11 | 可观测性、归因与告警 | `core-ai-server/src/main/java/ai/core/server/trace/TraceAttribute.java:8-22`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayLLMProvider.java:163-167`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayAgentTrace.java:54-65`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayCallAuditService.java:31-36`<br>`core-ai-server/src/main/java/ai/core/server/trace/service/IngestService.java:120, 190-212`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayRouteSupport.java:18-30`<br>`core-ai-server/src/main/java/ai/core/server/trace/service/ModelPricingService.java:19-35, 87-98`<br>`core-ai-server/src/main/java/ai/core/server/costalert/CostAlertService.java:31-60`<br>`core-ai/src/main/java/ai/core/sse/SsePreflight.java:17-25` | 已有 `gateway.provider.id`、`gen_ai.resolved_model` 与 `app.traces`/`app.spans` 列（`V50`/`V57`）；`GatewayCallAuditService` 只审计 media/decision；`CostAlertService` 存在且基于每日 Trace 聚合触发 `NotificationService` + `ChannelRegistry` 告警。<br>**【关键限制 1】** 请求路径上**无实时 chat 成本累加器**（`cost_usd` 仅媒体任务在 `MediaJobService.java:109,301` 落库，chat 成本在 Trace 侧事后计算）。<br>**【关键限制 2】** `PatchedServerSentEventHandler.startStream()` 在 `onConnect` 前已提交 HTTP 响应头，`SsePreflight.Result` 与 `Channel` 均不支持自定义响应头，因此 CLI 代理无法通过 SSE 响应头回传 Provider。<br>**【关键缺陷】** `IngestService:120` 调用 `attributeGatewayProviders(newSpans)` 未传 `source`，且 `uniqueRoute()` 在同模型多 Provider 时返回 `null`。 |
| 12 | 媒体 / Decision / Audio | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayMediaProvider.java:183-187`<br>`GatewayDecisionProvider.java:52`、`GatewayTranscriptionProvider.java:38`、`GatewaySpeechSynthesisProvider.java:37` | 均直调 `routingEngine.route(model, endpoint)`。Coding Plan 不覆盖这些模态，本期不纳入平面路由。 |

---

## 3. 目标、阶段划分与非目标

### 3.1 目标（Goals）

1. **确定性平面隔离与单向溢出**：按执行位置识别 `EXTERNAL` 与 `AGENT`；`EXTERNAL` 主走 `coding` 池，遇配额类错误默认**同 `modelId`、首字节前**无感溢出到 `official` 池；`AGENT` 固定走 `official` 池、**永不跨池**。
2. **官方池单一权威元数据 + 轻量绑定**：逻辑模型元数据只在官方池维护 1 份，Coding Plan Provider 仅维护 `modelBindings`（逻辑 `modelId → upstreamModel`），杜绝双份能力漂移。
3. **双代理链路一致的体验**：`GatewayLLMProvider`（CLI/Desktop）与 `GatewayProxyService`（Claude Code/SDK）**本期共同接入**共享 `GatewayAttemptPlanner` 与首字节前 failover，并修复 `Retry-After` 透传与 429/402 终局区分。
4. **容量与成本双护栏**：冷却键升级为 `(providerId, modelId)`；溢出自身配备错误熔断（保护官方池不被开发溢出拖垮影响 `AGENT`）；MVP 提供 Trace 标记 + 管理台溢出横幅 + 告警 + 一键关闭开关；月度对账三栏并列（固定套餐费 / 官方按量费 / 跨池溢出费）并按 plane 拆分。
5. **零配置兼容与 N 池无代码扩展**：策略默认关闭，存量部署行为 100% 不变；未来增减 Provider 或新池纯配置生效。

### 3.2 阶段划分（本期 MVP vs Phase 2）

| 阶段 | 包含内容 |
|---|---|
| **本期（MVP）** | Provider 池化与 `modelManagementMode`（`EXPLICIT_ROWS \| BINDINGS`）、`modelBindings`、独立单行策略表 `app.gateway_routing_policy` 与 `/api/gateway/routing-policy`、确定性平面识别与编译期强平面路由接口、共享 `GatewayAttemptPlanner`、冷却键改 `(providerId, modelId)`、`GatewayLLMProvider` 与 `GatewayProxyService` 首字节前 failover、`Retry-After` 透传与 429/402 区分、可配置配额错误关键词表、溢出自身熔断、3 个目录面按平面过滤与 `defaultChatModelId(AGENT)`、`IngestService` 按 `EXTERNAL` 平面反推兼容归因、Trace/Analytics 平面与池字段、订阅制 `monthlyFixedCostUsd` 与三栏对账、管理台横幅与一键关闭溢出、Route Preview。 |
| **Phase 2（后续演进）** | 月度溢出硬预算上限（需新建分钟级实时 chat 成本累加器）、客户端 `X-Core-AI-Call-Id` + TTL 精确归因（多 Coding Provider 场景）、外部 `api` 服务账号直走官方池的细粒度覆盖规则（D4 扩展）、主动 usage 周期探测（预标 `EXHAUSTED` 实现零 RTT 切换）。 |
| **另案评估** | 为 `CliProxyChannelListener` 开启服务端 tracing 产出唯一 LLM span 并处理客户端 span 去重（需改动 `core-ai` / Trace 去重逻辑）。 |

### 3.3 明确「本期不做」（Non-Goals）

1. **不做任何排队机制**：取消所有排队 / `MaxQueueWait` 设计（D10）。
2. **不做 `AGENT` 跨池**：`AGENT` 永不溢出到 `coding` 池或其他非官方池（D12）。
3. **不纳入媒体 / 语音 / decision 端点**：`image.*`、`video.*`、`audio.*`、`decision` 保持原路由（D7）。
4. **不做跨池换不同 `modelId` 或降级成其他能力模型**：溢出严格要求目标池存在**同一个逻辑 `modelId`**（D11）。
5. **不做跨 Pod 分布式冷却/熔断状态**：延续单 Pod 进程内内存维护。

---

## 4. 方案选型

### 4.1 候选方案简述

- **方案 A：纯 Provider Pool + 平面策略（各 Provider 各自维护完整 `GatewayModelConfig` 行）**
- **方案 B：Model 行加 `allowedPlanes` 字段（无 Pool 概念）**
- **方案 C（定选方案）：Provider 池化（Pool）+ 独立平面路由策略 + Provider 级轻量模型绑定（`modelBindings`）**
  - 官方池 Provider 以 `EXPLICIT_ROWS` 模式维护全系统唯一的逻辑模型元数据；Coding Plan 等次级/套餐 Provider 以 `BINDINGS` 模式只维护 `modelId → upstreamModel` 映射，天然满足「一次注册、按平面解析」与「官方池单一权威」。
- **方案 D：按 API Key / User 属性打标路由**

### 4.2 选型对比表

| 评估维度 | 方案 A（纯 Provider Pool） | 方案 B（Model 行加 Plane） | 方案 C（Pool + 独立策略 + `modelBindings`，**定选**） | 方案 D（API Key/User 打标） |
|---|---|---|---|---|
| **管理负担** | 中：两池各建完整模型行，25+ 能力字段重复维护、易漂移 | 高：每行必配 plane；双份行漂移；漏配易串池 | **最低**：逻辑模型只在官方池维护 1 份；coding 侧仅勾选绑定 | 极高：逐个维护人/Key 标签 |
| **与「AGENT 固定官方池」的契合度** | 中：两池都有元数据，需额外定谁是权威 | 差：无官方池概念 | **结构天然契合**：官方池 = 唯一元数据权威，coding 侧只绑定不带元数据 | 差：无法覆盖无 Key 的服务端 Agent |
| **更换/停用 Coding Plan** | 中：换上游需重建全套模型行 | 高：重建全部模型行并逐行配 plane | **最低**：停用 1 次点击；换上游 1 个 Provider + 勾选绑定 | 中 |
| **Failover 与单向溢出** | 中 | 差 | **优**：`GatewayAttemptPlanner` 统一规划「同池 Provider → 单向同 modelId 溢出」 | 差 |
| **N 池/N Provider 扩展性** | 优 | 差 | **优**：任意命名 Pool + 有序池链，纯配置扩展 | 中 |
| **迁移成本** | 低 | 最低 | **中低**：复用现有 JSONB 表 + 1 张独立单行策略表，无需拆表 | 中 |

### 4.3 否决理由与定选结论

- **否决方案 B**：策略散落于每条模型行，维护负担最高且无法表达 N 池优先级。
- **否决方案 D（主方案）**：服务端 Agent 无 API Key，且同一开发者同时使用本地 CLI（`EXTERNAL`）与服务端 `agent run`（`AGENT`），无法按身份区分；仅保留为 Phase 2 针对 `api` 服务账号的外部细粒度覆盖扩展点（D4）。
- **否决方案 A 作为最终形态**：在 D12 确立「`AGENT` 固定走官方池」后，官方池已自然成为唯一权威元数据来源；若仍让 coding 侧重复建完整模型行，不仅制造无意义维护负担，还会引发权威元数据歧义（评审 M4）。因此 **D6 定选第一期即落地 `modelBindings`（方案 C）**。

---

## 5. 详细设计

### 5.1 数据模型与配置变更

> 约束核对：遵循 core-ng `ClassValidator` 规则——实体/DTO 禁用 `Object` 与 `Map<String, Object>`，允许 `Map<String, String>`、具名类、集合与包装类型。

#### 5.1.1 `GatewayProviderConfig` 新增字段

路径：`core-ai-server/src/main/java/ai/core/server/domain/GatewayProviderConfig.java`（同步更新 `GatewayProviderRequest` / `GatewayProviderView`）

| 字段名 | Java 类型 | 默认值（含存量 `null` 语义） | 说明 |
|---|---|---|---|
| `pool` | `String` | 存量 `null`；**UI 新建默认填 `"official"`**（M1） | 所属逻辑池名，正则 `^[a-z0-9][a-z0-9-]{0,31}$`，如 `"coding"`、`"official"`、`"official-backup"`。 |
| `poolPriority` | `Long` | `100L` | 同池内多 Provider 服务同一 `modelId` 时的优先级（越小越优先）。 |
| `billingMode` | `String` | `"PAY_PER_TOKEN"` | 计费模式：`PAY_PER_TOKEN` \| `SUBSCRIPTION` \| `CREDIT`。 |
| `monthlyFixedCostUsd` | `Double` | `null` | 可选（M7）：订阅型（`SUBSCRIPTION`）Provider 的月度固定套餐费（美元），用于月度财务总览三栏并列展示。 |
| `modelManagementMode` | `String` | `"EXPLICIT_ROWS"` | **显式二选一**（M3）：`EXPLICIT_ROWS`（通过 `app.gateway_model` 管理完整模型行，官方池默认）\| `BINDINGS`（通过 `modelBindings` 复用官方池权威元数据，Coding Plan 池默认）。 |
| `modelBindings` | `Map<String, String>` | `null` / 空 Map | 仅 `modelManagementMode = BINDINGS` 时生效。key = 逻辑 `modelId`（**必须与官方池模型行完全一致**），value = 该 Provider 的 `upstreamModel`。 |

**校验规则**（`GatewayProviderService` 与 `GatewayModelService`）：
1. **模型管理模式互斥（M3）**：
   - `modelManagementMode = BINDINGS` 时：禁止在该 Provider 下新建完整 `GatewayModelConfig` 行；Discovery 发现接口改为「勾选生成 `modelBindings`」而非调用 `importModels` 写 `app.gateway_model`；若从 `EXPLICIT_ROWS` 切换到 `BINDINGS`，须先清空或一键转换其显式模型行。
   - `modelManagementMode = EXPLICIT_ROWS` 时：忽略/禁止写入 `modelBindings`。
2. **命名纪律与官方池权威校验（M4 / §6.2）**：
   - 保存 `modelBindings` 时，逐条校验每个 key（逻辑 `modelId`）在**官方池（`AGENT.primaryPools` 或标记为 `pool = official` 的 `EXPLICIT_ROWS` Provider）中存在**，不存在则直接拒绝保存（HTTP 400 并列出缺失的 `modelId`）。
   - 删除官方池的最后一条某 `modelId` 模型行时，校验是否仍有 `BINDINGS` Provider 引用该 `modelId`，有则拒绝并列出受影响的 Provider（或要求先解除绑定）。
3. **空池防呆（M1）**：
   - 在启用路由策略（`policy.enabled = true`）保存时，若存在 `enabled != false` 且 `pool` 为空的 Provider，**直接拒绝保存**并列出未标池的 Provider 名单；
   - 服务端启动加载策略时，若检测到 `policy.enabled = true` 且存在 `enabled != false`、`pool` 为空的 Provider，输出 `WARN` 日志列出名单。

#### 5.1.2 独立平面路由策略存储与 API（M5）

不再放入 `SystemSettings`（避免与 `SystemSettingsService.update()` 的全量覆盖写发生并发互盖），采用**独立单行表 + 独立 WebService**：

- **存储表**：Flyway `V67__gateway_routing_policy.sql` 创建单行 JSONB 表 `app.gateway_routing_policy (id text PRIMARY KEY, data jsonb NOT NULL, updated_at timestamptz NOT NULL DEFAULT now())`，固定 `id = "default"`。
- **管理接口**（Admin 权限）：
  - `GET /api/gateway/routing-policy`
  - `PUT /api/gateway/routing-policy`
  - `POST /api/gateway/routing-policy/preview`（路由模拟器）
  - `POST /api/gateway/routing-policy/overflow/disable`（一键紧急关闭溢出开关）
- **缓存协同**：`GatewayRoutingEngine.snapshot()` 同时加载 `providers`、`models` 与 `routingPolicy`；策略更新后调用 `routingEngine.invalidate()` 立即失效。

强类型配置模型 `GatewayRoutingPolicyConfig`：

```java
public class GatewayRoutingPolicyConfig {
    // 总开关：false 或记录缺失时，完全退回现有全表路由（零配置兼容）
    public Boolean enabled;
    // 生效端点集合，默认 ["chat.completions", "responses", "messages"]
    public List<String> scopedEndpoints;
    // 平面规则列表：保存时强制白名单校验 plane ∈ {"external", "agent"}（Minor 5）
    public List<PlaneRule> planes;
    // 可配置的配额/余额类错误体关键词（不写死，默认内置常见中英文关键词）
    public List<String> quotaErrorKeywords;
    // 溢出熔断配置（默认：连续 3 次官方池 429/配额错误 → 关闭溢出 2 分钟）
    public OverflowCircuitBreakerConfig overflowCircuitBreaker;
}

public class PlaneRule {
    public String plane;                       // 白名单校验: "external" | "agent"
    public List<String> primaryPools;          // external 默认 ["coding"]；agent 默认 ["official"]
    // 仅 plane="external" 允许为 true；plane="agent" 强制校验必须为 false（D12）
    public Boolean overflowEnabled;            // external 默认 true（D3/D11）；agent 恒为 false
    public List<String> overflowPools;         // external 默认 ["official"]；agent 恒为空
    // 溢出触发模式：QUOTA_ONLY（默认，仅配额/限流类错误）| QUOTA_AND_OUTAGE（含 5xx/超时/连断）
    public String overflowTrigger;
    // D2 已定：默认 "allow-official-direct"（仅 external 生效）；保留 "strict" 作为可配置替代
    public String missingModelPolicy;
    public String messagesFallbackModelId;     // external 专用：Claude Code /messages 未知模型兜底
    public String defaultChatModelId;          // 可选：平面默认对话模型
}

public class OverflowCircuitBreakerConfig {
    public Integer consecutiveQuotaFailures;   // 默认 3
    public Integer openMinutes;                // 默认 2
}
```

#### 5.1.3 数据库迁移（V67）

新增单份向后兼容增量迁移 `V67__gateway_traffic_routing.sql`：
1. 创建 `app.gateway_routing_policy` 单行 JSONB 表；
2. 增量添加 Trace/Span 列（均为可空 `ADD COLUMN IF NOT EXISTS`）：
   - `app.traces` 与 `app.spans`：`traffic_plane TEXT`、`routing_pool TEXT`、`requested_pool TEXT`、`cross_pool_fallback BOOLEAN`、`fallback_reason TEXT`；
   - 按需新增索引 `traces_plane_pool_started_idx (traffic_plane, routing_pool, started_at DESC)` 与部分索引 `traces_cross_pool_started_idx (started_at DESC) WHERE cross_pool_fallback = true`；
3. `app.gateway_provider` 无需 DDL 变更（JSONB 增量字段）。

---

### 5.2 流量平面识别、传递机制与路由规划

#### 5.2.1 流量平面识别与进程内传递机制（解决 Blocker B2）

**判定原则（D1 已确认）**：以 **LLM 请求的执行位置（Execution Plane）** 为准，而非发起人身份。外部入口一律 `EXTERNAL`；服务端进程内所有运行路径（含 `core-ai-cli agent run`、Web Chat、A2A、MCP、Sandbox `s.llm_call[...]`、定时任务、Trigger、Workflow、IM 渠道、Self-Harness、Replay、Memory Consolidation、`GeminiVideoUnderstandingService`）一律 `AGENT`。

**全量入口映射表（补齐 M6）**：

| 调用来源 / 入口 | 服务端代码落点 | 判定平面 |
|---|---|---|
| OpenAI/Anthropic 外部客户端（Claude Code / Cursor / SDK） | `/api/gateway/v1/{chat/completions, responses, messages, messages/count_tokens}` → `GatewayProxyService` | `EXTERNAL` |
| `core-ai-cli` / ACP / `core-ai-desktop` 本地引擎 | `/api/cli/v1/chat/completions`（含废弃别名 `/api/litellm/v1/chat/completions`）→ `CliProxyChannelListener` | `EXTERNAL` |
| `core-ai-cli model` 一次性调用 | `ModelHubClient` → `/api/gateway/v1/chat/completions` | `EXTERNAL` |
| Web 会话 / 个人助手 / IM 渠道 / A2A 服务端 | `AgentSessionManager` → `SubAgentAssembler` → `GatewayLLMProvider` | `AGENT` |
| `core-ai-cli agent run` / Desktop Helper 委派公司 Agent | `core-ai-server/src/main/java/ai/core/server/agenthub/AgentHubService.java:154-156` → A2A / `LLMCallExecutor` → `GatewayLLMProvider` | `AGENT` |
| 沙箱 `s.llm_call[...]` / 沙箱调子 Agent | `/api/sandbox-hub` → `SandboxHubService` → `LLMCallTool` → `LLMCallExecutor` → `GatewayLLMProvider` | `AGENT` |
| 定时任务 / Trigger / Workflow / Self-Harness / Replay / Memory / Draft / Digest | `AgentRunBuilder` / `LLMCallExecutor` / 各内部 Service → `GatewayLLMProvider` | `AGENT` |
| **服务端视频理解工具（M6 补齐）** | `core-ai-server/src/main/java/ai/core/server/domain/GeminiVideoUnderstandingService.java:76`（走 `CHAT_COMPLETIONS`） | `AGENT` |
| 媒体 / Decision / Audio 端点（任意来源） | `GatewayMediaProvider` / `GatewayDecisionProvider` / `GatewayTranscriptionProvider` / `GatewaySpeechSynthesisProvider` | `UNSCOPED`（D7 不纳入） |

**进程内平面传递机制（B2 定选方案 b）**：
- `LLMProvider.completionStream(...)` 为 `final`（`core-ai/src/main/java/ai/core/llm/LLMProvider.java:194-221`），无法覆写。
- 在 `GatewayLLMProvider` 内定义包级/私有作用域 `ThreadLocal<GatewayTrafficPlane> ACTIVE_PLANE`（缺省为 `GatewayTrafficPlane.AGENT`），并新增三参入口供 `CliProxyChannelListener` 调用：

```java
// GatewayLLMProvider.java
private static final ThreadLocal<GatewayTrafficPlane> ACTIVE_PLANE = new ThreadLocal<>();

public CompletionResponse completionStream(CompletionRequest request, StreamingCallback callback,
                                           GatewayTrafficPlane plane) {
    var previous = ACTIVE_PLANE.get();
    ACTIVE_PLANE.set(plane);
    try {
        return super.completionStream(request, callback, null, false);
    } finally {
        if (previous == null) ACTIVE_PLANE.remove();
        else ACTIVE_PLANE.set(previous);
    }
}

private GatewayTrafficPlane currentPlane() {
    var plane = ACTIVE_PLANE.get();
    return plane == null ? GatewayTrafficPlane.AGENT : plane;
}
```

- **安全性论证**：路由解析在调用线程内同步完成，流式回调不参与路由决策，且 `try / finally` 保证退出必清理，不存在跨线程或线程池复用的泄漏风险；**全系统只有 `CliProxyChannelListener` 显式传入 `EXTERNAL`，其余所有 `llmProviders.getProvider()` 调用零改造自动归属 `AGENT`**。
- **否决方案 (a)（给 `CompletionRequest` 加 `plane` 字段）的理由**：`CompletionRequest.withMessages()`（`CompletionRequest.java:115-138`）为逐字段手工拷贝，`MediaHydrator.hydrate()`（`MediaHydrator.java:35-36`）会用它重建请求对象；任何新增字段一旦在拷贝路径遗漏，都会在携带媒体引用的请求上静默丢失 `plane`，且会侵入 `core-ai` 基础框架模块。
- **编译期防漏传约束（M6）**：在 `GatewayRoutingEngine` 中将旧的二参 `route(String, GatewayEndpointType)` 收窄为**包内可见**（仅限非对话类 Provider 如 `GatewayMediaProvider` 在 `ai.core.server.gateway` 包内调用），对外提供具名入口 `routeForAgent(model, endpoint)`、`routeForExternal(model, endpoint)` 与 `planAttempts(model, endpoint, plane)`；同时为 `availableModels(GatewayTrafficPlane)` 与 `defaultChatModelId(GatewayTrafficPlane)` 强制传入平面参数（覆盖 `GeminiVideoUnderstandingService:76` 与 `SelfHarnessDispatcher:307`），让任何漏传 plane 的新代码在编译期直接报错。
- **绝不信任客户端 Header**：不读取任何客户端提交的 `X-Gateway-Plane` / `User-Agent` / `X-Core-AI-Client` 决定路由平面。

#### 5.2.2 快照合并视图（单一权威元数据）

在 D12 确认「`AGENT` 固定走官方池」与 M3 确认「Provider 模型管理模式互斥」后，元数据归属彻底无歧义：

1. **官方池 = 唯一元数据权威**：逻辑 `modelId` 的能力元数据（`contextWindow`、`supportsVision`、`supportsTools`、`supportsFile`、`reasoningEfforts`、`responseFormat`、`temperature`、`endpointTypes`、`fallbackModelIds`、参考单价）全部来自 `EXPLICIT_ROWS` Provider（主要是 `official` 池）上的 `GatewayModelConfig` 行。
2. **Coding 池 = 轻量绑定**：`BINDINGS` 模式的 Provider（如 `neolink`）只展开其 `modelBindings(modelId → upstreamModel)`：
   - 若该 `modelId` 在官方池权威行中已全部被禁用（`isGloballyDisabled`），跳过（**禁用模型全平面生效**）；
   - 否则构造合成候选：`provider = neolink`、`upstreamModel = bindingValue`、`model = officialCanonicalModelConfig`（只读复用），`source = PROVIDER_BINDING`。
3. **同池候选排序**：`provider.poolPriority ASC → model.priority ASC → provider.name ASC → model.id ASC`。

#### 5.2.3 共享尝试规划器 `GatewayAttemptPlanner`

为避免 `GatewayLLMProvider`（CLI/Desktop）与 `GatewayProxyService`（Claude Code/SDK）各自实现一套尝试循环而逻辑漂移，新增包内共享组件 **`GatewayAttemptPlanner`**，由 `GatewayRoutingEngine` + `GatewayModelFailover` 驱动，输出有序候选列表 `List<PlannedAttempt>`：

```java
record PlannedAttempt(
    GatewayProviderConfig provider,
    String upstreamModel,
    GatewayModelConfig modelConfig, // 来自官方池权威行（只读能力/参数）
    String pool,                    // 本次尝试所属池
    boolean crossPoolOverflow,      // 是否属于跨池溢出候选
    AttemptStage stage              // PRIMARY_POOL | IN_POOL_FALLBACK_MODEL | CROSS_POOL_OVERFLOW
) {}
```

**核心规划逻辑（单向溢出 + 同 `modelId` 约束）**：

```java
GatewayAttemptPlan plan(String requestedModel, GatewayEndpointType endpoint, GatewayTrafficPlane plane) {
    Snapshot snap = snapshot();
    if (!snap.policy.isActiveFor(endpoint)) {
        return GatewayAttemptPlan.legacy(legacyRoute(snap, requestedModel, endpoint));
    }

    PlaneRule rule = snap.policy.ruleFor(plane);

    // 1. 仅在当前平面主池内匹配（含前缀匹配，绝不跨池匹配官方前缀，防绕过）
    List<PlannedAttempt> primary = matchInPools(snap, requestedModel, endpoint, rule.primaryPools, false);

    // 2. 主池未命中时的明确分支
    if (primary.isEmpty()) {
        if (existsInPoolsAnyEndpoint(snap, requestedModel, rule.primaryPools)) {
            throw new BadRequestException("gateway model does not support endpoint in pool " + rule.primaryPools);
        }
        if (isGloballyDisabled(snap, requestedModel)) {
            throw new BadRequestException("gateway model is disabled: " + requestedModel);
        }
        // Claude Code /messages 未知模型名 → 命中本平面主池内 messagesFallbackModelId
        if (endpoint == GatewayEndpointType.MESSAGES && hasText(requestedModel)) {
            primary = resolveMessagesFallback(snap, rule);
        }
    }

    // 3. AGENT 平面：单向硬约束，永远不构造跨池候选（D12）
    if (plane == GatewayTrafficPlane.AGENT) {
        if (primary.isEmpty()) {
            throw new BadRequestException("model is not available in agent pool " + rule.primaryPools + ": " + requestedModel);
        }
        List<PlannedAttempt> agentChain = concat(primary, expandInPoolFallbacks(snap, primary, endpoint, rule.primaryPools));
        return GatewayAttemptPlan.of(plane, rule.primaryPools, orderHealthyFirst(agentChain), List.of());
    }

    // 4. EXTERNAL 平面：主池仍未命中 → 按 D2 策略决定（strict vs allow-official-direct）
    if (primary.isEmpty()) {
        if ("allow-official-direct".equals(rule.missingModelPolicy)) {
            List<PlannedAttempt> officialDirect = matchInPools(snap, requestedModel, endpoint, rule.overflowPools, true);
            if (!officialDirect.isEmpty()) {
                return GatewayAttemptPlan.of(plane, rule.primaryPools, List.of(), orderHealthyFirst(officialDirect), "missing_model_direct");
            }
        }
        throw new BadRequestException("model is not available in external pool " + rule.primaryPools + ": " + requestedModel);
    }

    // 5. EXTERNAL 平面主池命中：
    //    5a. 主池同 modelId 多 Provider 候选（按 poolPriority 排序，健康优先）
    //    5b. 同池内模型级 fallbackModelIds（如有）
    //    5c. 若开启溢出且溢出熔断器未打开：追加目标池中【同一个逻辑 modelId】的候选（D11）
    List<PlannedAttempt> inPool = orderHealthyFirst(concat(primary, expandInPoolFallbacks(snap, primary, endpoint, rule.primaryPools)));
    List<PlannedAttempt> overflow = List.of();
    if (Boolean.TRUE.equals(rule.overflowEnabled) && !overflowCircuitBreaker.isOpen()) {
        String canonicalModelId = primary.getFirst().modelConfig().modelId;
        overflow = orderHealthyFirst(matchExactModelIdInPools(snap, canonicalModelId, endpoint, rule.overflowPools, true));
    }
    return GatewayAttemptPlan.of(plane, rule.primaryPools, inPool, overflow);
}
```

> **消费端一致性**：
> - **`GatewayLLMProvider`**（CLI/Desktop 与 AGENT）：消费 `GatewayAttemptPlan`，沿用 `RequestSnapshot` + `OutputTrackingCallback` 保障未产出任何 chunk/rawData 前可切换；
> - **`GatewayProxyService`**（`/api/gateway/v1/*`，D8 本期实现）：
>   - 非流式 `proxy()`：在调用 `execute()` 外层执行尝试循环；
>   - 流式 `streamToChannel()` / `bufferedStream()`：将尝试循环套在 **`sse(call.request(), call.provider())` 外层**（`GatewayProxyService.java:185, 204, 311`）。虽然 HTTP 200 SSE 通道已对客户端提交，但尚未向客户端发送任何事件字节，此时换池对客户端只表现为 TTFT 增加 1 个 RTT（约 100–500ms），无感且不报错；**一旦向 `channel` 发送首个事件（`firstEventSent = true`），立即禁止任何重试或换池**。

---

### 5.3 错误分类、重试语义、溢出护栏与 D2 两套策略

#### 5.3.1 错误分类与重试语义表

错误分类由共享分类器 `GatewayUpstreamErrorClassifier` 统一判定（`GatewayLLMProvider` 与 `GatewayProxyService` 共用）：

| 上游信号 | 错误类别 | `EXTERNAL` 处理 | `AGENT` 处理 |
|---|---|---|---|
| `HTTP 429` | `QUOTA_OR_RATE_LIMIT` | 记 `(providerId, modelId)` 冷却 60s → 同池次选 Provider → **默认溢到官方池（同 `modelId`）** | 记 `(providerId, modelId)` 冷却 60s → 仅在官方池内切换次选 Provider / `fallbackModelIds`，**永不跨池** |
| `HTTP 400 / 402 / 403` 且响应体命中可配置额度关键词（`insufficient_quota`、`credit balance`、`quota exceeded`、`billing hard limit`、余额不足、额度不足…） | `QUOTA_OR_RATE_LIMIT` | **同上**：按配额类错误处理，触发 EXTERNAL 换池溢出 | 官方池内切换，**永不跨池** |
| `HTTP 401 / 403`（纯鉴权失败，未命中额度关键词） | `AUTH_ERROR` | **不换池**（配置/密钥错误换池无意义），直接失败 + 触发管理员告警 | **不换池**，直接失败 + 管理员告警 |
| `HTTP 404` 且 JSON 中的 `error.code` 为 `ModelNotOpen` | `MODEL_NOT_OPEN` | 仅在尚未输出时尝试同一池内、同一 `modelId` 的其他供应商，不触发冷却或跨池溢出 | 同样限制，即使配置了多个主池也只尝试当前池 |
| 其他 `HTTP 404`，或 `HTTP 400 / 413 / 422`（未命中额度关键词） | `CLIENT_ERROR` | 原样返回，不切换 | 原样返回，不切换 |
| `HTTP 5xx` / 连接重置 / DNS / TLS / 读写超时 | `OUTAGE` | 记冷却 60s → 同池内重试/切换；**跨池仅在 `overflowTrigger = QUOTA_AND_OUTAGE` 时启用**（默认仅配额类溢出，可按需开启含 outage） | 官方池内切换，**永不跨池** |
| 流已开始（已向调用方发送首个事件/chunk） | `MID_STREAM` | **不重试、不换池**，按原协议报错结束 | **不重试、不换池** |

**三个必须落地的实现要点**：
1. **配额关键词表可配置**：`GatewayRoutingPolicyConfig.quotaErrorKeywords` 在策略配置中可编辑，不写死在代码里（上游供应商文案随时可能变化），仅提供合理默认值。
2. **修复 `Retry-After` 响应头丢失**：`GatewayProxyService.response()`（`GatewayProxyService.java:400-407`）当前只转发 `body`/`status`/`contentType`，丢弃了所有上游响应头。本期必须显式透传 `Retry-After`（以及限流诊断头如 `x-ratelimit-reset-requests` / `x-ratelimit-reset-tokens`，如有）。
3. **区分「可恢复限流」与「终局配额耗尽」**：
   - CLI 客户端 `LLMRetrySupport.retryable()`（`LLMRetrySupport.java:29-34, 57`）对 `429` 自动重试 3 次（1s/2s/4s，总等待约 7s），对 `402` 不重试。
   - **可恢复**（瞬时限流，带 `Retry-After` 或溢出熔断临时打开期间）：返回 **`HTTP 429`** + 透传 `Retry-After`，允许客户端退避重试；
   - **终局**（确认配额/余额耗尽且无可用溢出池，或一键关闭了溢出且上游报余额耗尽）：返回 **`HTTP 402`** + 明确错误文案（如 `coding pool quota exhausted and no overflow pool is available`），避免客户端白等约 7 秒。

#### 5.3.2 无感体验的两层机制（取消排队，D10）

- **被动溢出（本期实现）**：上游返回配额类错误 → 记 `(neolink, modelId)` 60s 冷却 → 首字节前立即切官方池同 `modelId` 重试（仅多 1 次 RTT，约 100–500ms），冷却期 60s 内后续新请求直接绕过不健康 Provider 命中官方池（零额外往返）。
- **主动溢出（Phase 2 可选增强）**：若 Neolink 提供余额/用量查询接口，可用后台 5 分钟定时轮询在余量低于阈值时将 Provider 标为 `EXHAUSTED`，作为路由模式开关直接切流（零 RTT 额外延迟），而非在请求路径上做排队闸门。

#### 5.3.3 溢出成本与容量护栏（D13 + 熔断）

经核实，请求路径上**没有实时 chat 成本累加器**（`cost_usd` 仅媒体任务落库），因此护栏分两期务实落地：

- **本期 MVP 护栏**：
  1. **溢出自身熔断**（详述见 §6.4）：官方池在承接溢出流量时若连续 3 次返回 429/配额错误，自动熔断溢出 2 分钟，保护 `AGENT` 容量且客观上充当实时过载闸门；
  2. **可观测与即时告警**：每次溢出写 `gateway.cross_pool_fallback=true` + `gateway.requested_pool` + `gateway.fallback_reason`；首次触发溢出时通过 `NotificationService` / `ChannelRegistry`（复用 `CostAlertService` 现有通知管道）发管理员告警，并纳入每日汇总；
  3. **管理台醒目横幅 + 一键关闭**：过去 15 分钟内存在溢出请求时，`GatewayProviders.tsx` 顶部显示横幅（含近 1 小时溢出次数、触发原因与「一键关闭溢出」按钮）。
- **Phase 2 护栏**：新增分钟级 chat 成本累加器后，支持配置「月度跨池溢出硬预算上限（USD）」。

#### 5.3.4 D2 已定：`allow-official-direct`（保留 `strict` 作为可配置替代）

当策略配置 `PlaneRule.missingModelPolicy` 为以下两种模式之一时，系统行为明确切换（**均为配置项，默认值待用户最终拍板**）：

| 维度 | 方案 (a)：`strict`（严格拒绝） | 方案 (b)：`allow-official-direct`（允许直走官方按量） |
|---|---|---|
| **路由行为** | `coding` 池无该 `modelId` → 直接返回 `HTTP 400`（`model '<id>' is not available in coding pool`），绝不触碰官方池 | `coding` 池无该 `modelId` → 检查 `official` 池是否存在该 `modelId`；存在则直走官方池，并在 Trace 标记 `cross_pool_fallback=true, fallback_reason=missing_model_direct` |
| **目录展示（§5.4）** | `/api/gateway/v1/models` 与 `/api/hub/models` **只列出 `coding` 池已绑定模型** | `/api/gateway/v1/models` 与 `/api/hub/models` 列出 `coding ∪ official` 对话模型（可在 `owned_by` 或扩展元数据标明所属池） |
| **Claude Code 体验** | 若 Claude Code 发出 `neolink` 未绑定的模型名：非注册名会落入 `EXTERNAL.messagesFallbackModelId`（仍在 coding 池，有兜底）；但如果用户显式选了只在官方池注册的某模型（如 `gpt-5.4-pro`），会收到 400 | 开发者在 Claude Code / CLI / SDK 中可直接使用公司官方池里的任何已注册模型，不会因 `neolink` 未覆盖某型号而突然 400，**无感体验最好** |
| **成本影响** | **最可控**：外部开发者 100% 锁定在 Coding Plan 覆盖的模型集合内，不可能因客户端硬编码昂贵官方模型（如 `o3-pro` / `opus`）产生意外按量账单 | **存在按量成本敞口**：一旦有开发工具默认或手动选了官方独有高价模型，所有调用都直接按官方 Token 计费（虽有 Trace 与溢出横幅可见，但不会事前拦住） |
| **适用前提** | Neolink 已覆盖日常研发所需的全部主力模型，仅极少数官方模型仅供服务端 Agent 使用 | Neolink 仅覆盖主力编码模型，同时希望开发者偶发需要官方高阶模型时无需找管理员改配置 |

---

## 5.4 模型目录与可见性

| 目录接口 | 服务对象 | 过滤规则（策略开启时） | UI 与语义说明（Minor 1） |
|---|---|---|---|
| `GET /api/gateway/v1/models` | OpenAI/Anthropic SDK、Claude Code、IDE 插件 | `strict` 模式下仅返回 `EXTERNAL` 主池可达对话模型；`allow-official-direct` 模式下返回 `EXTERNAL` 主池 ∪ 溢出池对话模型 | 列表与路由同源投影，避免列表可见但调用 400 |
| `GET /api/hub/models` | `core-ai-cli` / `core-ai-desktop` 本地对话选择器 | 同上（过滤 chat/responses） | 客户端 UI 明确标注「本地对话模型（经 Gateway 开发者通道）」 |
| `GET /api/gateway/models/available` | Web 端 `AgentEditor`、`SelfHarnessDispatcher:307`、`SystemSettings` Agent 默认模型 | 强制按 `AGENT` 平面过滤（`availableModels(GatewayTrafficPlane.AGENT)`，管理端可显式传 `?plane=all` 查看全量） | 前端下拉明确标注「服务端 Agent 模型（官方池）」 |
| `GatewayRoutingEngine.defaultChatModelId(plane)` | `AgentRunBuilder`、`LLMCallExecutor`、`SubAgentAssembler`、`SelfHarnessDispatcher` | 必传 `GatewayTrafficPlane.AGENT`，只从官方池解析默认模型 | `SystemSettingsService.enabledModel()` 同步升级为 `isRoutableInPlane(model, AGENT)` |

**Claude Code `messagesFallback` 校验（Minor 3）**：
- `EXTERNAL` 平面优先使用 `PlaneRule.messagesFallbackModelId`；未配置时仅检查全局 `messagesFallback=true` 的模型是否在 `coding` 池可达，绝不静默跨池；
- UI 与服务端保存策略时校验：若 `EXTERNAL.messagesFallbackModelId` 为空且全局兜底模型不在 `coding` 池，返回明确提示告警（建议管理员为 Claude Code 选定一个 `coding` 池内兜底模型）。

---

## 5.5 管理界面设计

全部收敛在 `core-ai-frontend/src/pages/settings/GatewayProviders.tsx` 与 `SystemSettings.tsx`，不新增一级导航：

1. **顶部溢出状态横幅**（有溢出发生时展示）：显示近 1 小时 `EXTERNAL → official` 溢出次数、主因（如 `neolink 429`）以及 **「一键关闭跨池溢出」** 按钮（调用 `POST /api/gateway/routing-policy/overflow/disable`）。
2. **`GatewayProviders.tsx` 新增第 3 个 Tab：`Traffic Routing`**：
   - 总开关 `Enable Plane-based Traffic Routing`（开启保存时自动触发 M1 空池校验）；
   - **`External / Developer Traffic` 卡片**：主池（默认 `[coding]`）、跨池溢出开关（默认开）与溢出目标池（默认 `[official]`）、触发条件（`配额/限流类(默认)` / `配额 + 故障`）、缺失模型策略（D2：`strict` / `allow-official-direct`）、溢出熔断参数（默认连续 3 次 / 2 分钟）、可配置配额错误关键词列表、`/messages` 兜底模型下拉（含 Minor 3 缺失提醒）；
   - **`Server Agents` 卡片**：主池（默认 `[official]`）、固定展示不可跨池说明（「业务 Agent 固定走官方池，永不跨池」）、Agent 默认对话模型；
   - **路由模拟器（Route Preview）**：输入 `Plane + Model + Endpoint`，实时输出 `GatewayAttemptPlanner` 规划出的完整主链 + 溢出链。
3. **`Providers` Tab 表单增量（M1 / M3 / M7）**：
   - 新增：`Routing Pool`（新建默认填 `official`）、`Pool Priority`（默认 `100`）、`Billing Mode`（`Pay per token` / `Subscription` / `Credit`）、`Monthly Fixed Cost (USD)`（仅选 `Subscription` 时显示）；
   - 新增 **模型管理模式单选（M3）**：`Explicit Model Rows（维护完整模型定义，适用于官方池）` vs `Model Bindings（复用官方池模型定义，适用于 Coding Plan）`；
   - 选择 `Bindings` 模式时：隐藏原有的「导入为完整模型行」按钮，提供 **「管理绑定（Bind Models）」** 面板——左侧列出官方池全部逻辑 `modelId`，支持用上游 `/models` 发现结果自动勾选匹配并允许覆盖 `upstreamModel`（保存时按 M4 校验逻辑 id 在官方池存在）。
4. **`Models` Tab 增强（M3）**：
   - 表格展示 `Pools & Bindings` 列，用不同图标/徽标清晰区分 `explicit`（官方权威行）与 `bound`（coding 池绑定行）。

---

## 5.6 可观测性与对账

### 5.6.1 Trace / Span 属性（复用 + 增量扩展 `TraceAttribute`）

在 `core-ai-server/src/main/java/ai/core/server/trace/TraceAttribute.java` 中复用 `GATEWAY_PROVIDER_ID`、`GEN_AI_RESOLVED_MODEL`，新增 4 个常量：

| Attribute Key | 值域示例 | 写入位置 | 说明 |
|---|---|---|---|
| `gateway.provider.id`（已有） | Provider UUID | `GatewayLLMProvider`、`GatewayAgentTrace`、`IngestService`（兼容反推） | 实际服务的上游 Provider ID |
| `gen_ai.resolved_model`（已有） | `neolink/claude-sonnet-4-6` | `GatewayLLMProvider`、**补齐 `GatewayAgentTrace`** | 同步修正 `GatewayAgentTrace.java:59`：`gen_ai.request.model` 记请求别名，`gen_ai.resolved_model` 记实际应答模型 |
| `gateway.traffic.plane`（新增） | `external` \| `agent` | `GatewayLLMProvider`、`GatewayAgentTrace`、`IngestService` | 请求归属流量平面 |
| `gateway.routing.pool`（新增） | `coding` \| `official` \| `default` | 同上 | 实际服务的池名 |
| `gateway.requested_pool`（新增，溢出时写） | `coding` | `GatewayLLMProvider`、`GatewayAgentTrace` | 溢出前的原始主池 |
| `gateway.cross_pool_fallback`（新增，溢出时写） | `true` | 同上 | 是否发生跨池溢出 |
| `gateway.fallback_reason`（新增，溢出时写） | `quota_429` \| `quota_body` \| `outage` \| `missing_model_direct` | 同上 | 溢出原因码，用于告警与排障 |

### 5.6.2 修复 CLI / Desktop 归因盲区（解决 Blocker B1）

> **为什么放弃 SSE 响应头方案**：经源码核实，`SsePreflight.Result`（`core-ai/src/main/java/ai/core/sse/SsePreflight.java:17-25`）仅有 `status` 与 `body`、无 header 通道；`core-ng` `Channel`（`d:\core-ng-project\core-ng\src\main\java\core\framework\web\sse\Channel.java`）无写 header 方法；`PatchedServerSentEventHandler.startStream()`（`PatchedServerSentEventHandler.java:160-167, 251-253`）在调用 `listener.onConnect(...)` 之前即已 `getResponseChannel()` 并 `sink.flush()` 提交响应头，而 Provider 要在 `onConnect` 解析 body 后才确定（preflight 看不到 body）。因此响应头方案在当前 SSE 框架下不可行，予以删除。

改为清晰的三层演进方案（按推荐顺序）：

1. **第一层（本期实现，零客户端改动）**：改造 `IngestService.attributeGatewayProviders(newSpans, source)`（`IngestService.java:120, 192-212`）：
   - **必须传入 `source`**（Minor 2），**仅对客户端上报的 span（`source` 为 `cli` / `desktop`）生效**，避免误判服务端/沙箱 span；
   - 调用 `gatewayRoutingEngine.uniqueRouteForPlane(spanReq.model, GatewayTrafficPlane.EXTERNAL)`：
     - 当 `coding` 池内该模型由单个 Provider（如 `neolink`）提供时，100% 精准回填 `provider_id`、`routing_pool=coding`、`traffic_plane=external`；
     - 当池内存在多个 Provider 或发生溢出导致不唯一时，**显式降级为 `provider_id = null` 并记录一条 `WARN` 日志，绝不猜测错误归属**。
2. **第二层（Phase 2 可选，多 Coding Provider 精确归因）**：客户端在请求头自带随机生成的 `X-Core-AI-Call-Id`，`CliProxyChannelListener` 在路由确定后将 `(call_id → provider_id, pool, cross_pool_fallback, reason)` 写入带短 TTL（如 30 分钟）的轻量存储（PG 或 Redis）；客户端把同一个 `call_id` 写入本地 OTel span，`IngestService` 按 `call_id` 精确关联。该方案无需改 SSE 框架，仅需 CLI/Desktop 配合发版。
3. **第三层（另案评估，需改 `core-ai`）**：为 `CliProxyChannelListener` 开启服务端 tracing 产出唯一 LLM span（天然携带实际 Provider 与溢出信息），并在 `IngestService` 侧解决与客户端本地 LLM span 的去重合并。

### 5.6.3 对账与月度成本视图（D5 + M7 + 按 Plane 拆分）

1. **单次计费口径（`ModelPricingService`）**：
   - `PAY_PER_TOKEN`：沿用现有逻辑计算 `cost_usd`；
   - `SUBSCRIPTION`（如 `neolink`）：`cost_usd = 0.0`（不污染按量账单，也不误触发 `CostAlertService` 的按量预算告警），同时按官方权威模型单价计算参考等值节省 `equivalent_official_cost_usd`；
   - 跨池溢出命中官方池的请求：由于实际 serving `provider_id` 为官方 Provider（`PAY_PER_TOKEN`），`cost_usd` 自动按官方单价如实计入，并带 `cross_pool_fallback = true` 标记。
2. **月度对账视图（M7 + §6.5）**：
   - **三栏并列总览**：① **固定套餐费**（汇总已启用 `SUBSCRIPTION` Provider 的 `monthlyFixedCostUsd`） + ② **官方按量费**（`AGENT` 平面正常消耗） + ③ **跨池溢出费**（`EXTERNAL` 平面 `cross_pool_fallback = true` 产生的官方按量费），另附「Coding Plan 等值官方节省额」评估套餐 ROI；
   - **强制支持按 `traffic_plane` 维度拆分**：让管理层清晰看到 `AGENT` 全部走官方按量、`EXTERNAL` 主走套餐 + 少量溢出，避免误以为 Coding Plan 覆盖了全站用量。
3. **告警对接（Minor 4 核实）**：
   - 已核实 `CostAlertService`（`core-ai-server/src/main/java/ai/core/server/costalert/CostAlertService.java:31-60`）基于 `TraceStore` 每日聚合评估规则，通过 `NotificationService` 与 `ChannelRegistry` 投递告警。
   - 本期在 `CostAlertService` 每日检查中支持按 `cross_pool_fallback = true` 统计当日溢出费用并发出每日汇总；首次触发溢出时直接复用 `NotificationService` / `ChannelRegistry` 发送即时告警（带节流，如每小时至多 1 条即时告警）。

---

## 6. AGENT 平面设计：只走官方池，单向溢出

> 决策背景（D12，2026-12-02 确认）：业务 Agent 必须确保稳定可用与行为一致，固定走官方 API 而不走开发 Coding Plan 套餐。

### 6.1 单向分流架构

```text
EXTERNAL : coding 池  ──(配额类错误, 首字节前, 同 modelId)──▶  官方池
AGENT    : 官方池      ──(永不溢出)──╳
```

这一单向形态带来三个结构性收益：
1. **消除双向复杂度**：`AGENT` 尝试链严格限定在官方池内（`[official primary, official in-pool fallbacks]`），不允许、也不需要配置向 `coding` 池的回退；
2. **官方池成为唯一元数据权威**：彻底消解「同名模型在两个池各有一份元数据该听谁」的漂移问题（评审 M4），`coding` 侧只带 `modelBindings`；
3. **目录语义干净**：`AGENT` 模型目录与默认模型绝不会出现只在 `coding` 池存在的半可用模型。

### 6.2 命名纪律（硬约束）

- **逻辑 `modelId` 必须等于官方池的模型 `modelId`**。
- `coding` 池的 `modelBindings` 只承载「官方逻辑 `modelId` → `neolink` 上游型号名」的映射，不得为 `neolink` 另造一套逻辑 `modelId`。
- 若 `neolink` 提供的是不同版本/不同型号（例如 `neolink` 只有 `claude-sonnet-4-5` 而官方池只有 `claude-sonnet-4-20250514` 且确认并非同一模型），必须作为不同逻辑 id 处理，绝不能假装同名——否则溢出会落到能力不同的模型上或静默找不到目标。
- **保存期强校验**：在 `GatewayProviderService` 保存 `modelBindings` 时，校验每个 key 在官方池存在，不存在直接 400 拒绝，把问题拦截在配置期而不是 429 溢出时才暴露。

### 6.3 冷却键改 `(providerId, modelId)` 为硬前置

现状：`GatewayModelFailover.unhealthyUntil`（`GatewayModelFailover.java:102, 110-116`）是 `GatewayLLMProvider` 单例共享的内存表，键仅有 `modelId`；且 `healthyFirst()`（`GatewayLLMProvider.java:221-233`）只做重排序不做剔除。

**不改冷却键会直接引发三个严重故障**：
1. **静默污染 `AGENT` 模型选择**：当 `AGENT` 为某官方模型配置了 `fallbackModelIds` 时，`coding` 池的一次 429 会把该 `modelId` 打入 60s 冷却，`healthyFirst()` 随即把官方同模型排到最后——导致 `AGENT` **在无任何告警的情况下静默换成了另一个模型**，输出质量、工具调用行为与成本全部漂移；
2. **溢出请求白付延迟**：新增同 `modelId` 跨 Provider 候选后，`coding` 池 429 会把官方同模型一起标为不健康，导致冷却期内溢出请求仍然先打已死的 `coding` 池，**每次多付一次 429 往返**，直接破坏无感体验；
3. **故障域交叉感染**：官方池偶发抖动也会反过来误冷 `coding` 池。

因此，**将冷却键升级为 `record RouteHealthKey(String providerId, String modelId)`（同时覆盖 `GatewayLLMProvider` 与 `GatewayProxyService`）是本期不可跳过的硬前置**。

### 6.4 溢出自身熔断（保护 `AGENT` 官方池容量）

单向溢出引入了一个新矛盾：`AGENT` 固定在官方池，而 `neolink` 一旦配额耗尽或故障，全体研发的 `EXTERNAL` 流量会瞬间涌向同一个官方池；若两者共用官方部署/订阅配额，可能导致官方池 429，反过来拖垮业务 `AGENT`。

**本期解决方案——溢出自身熔断器（`OverflowCircuitBreaker`）**：
- 仅统计**由 `crossPoolOverflow = true` 发起并打向官方池**的请求结果；
- 若连续 **N 次（默认 3 次）** 收到官方池的 `429` / 配额类错误，立即**打开熔断器 M 分钟（默认 2 分钟）**；
- 熔断打开期间：
  - `EXTERNAL` 流量停止溢出到官方池，直接返回 `HTTP 429` + `Retry-After`（告知开发者当前受限流，而非拖垮 `AGENT`）；
  - `AGENT` 流量照常走官方池，独占官方余量；
- M 分钟到期后进入半开状态，放行 **1 个探针请求**测试官方池对溢出流量的承接能力：成功则闭合恢复溢出，失败则再开 M 分钟。
- **架构部署补充建议**：若公司官方 API 支持独立部署或独立子 Key，最佳实践是为 `AGENT` 池与 `EXTERNAL` 溢出目标池分别配置独立官方 Provider（物理隔离限流配额），溢出熔断作为第二道防线。

### 6.5 失败形态对照表（`EXTERNAL` vs `AGENT`）

| 流量平面 | 正常态 | `coding` 配额耗尽 | `coding` 大面积故障 | 官方池也限流 |
|---|---|---|---|---|
| **`EXTERNAL`** | 走 `coding` 池，边际成本 `$0` | 首字节前溢出官方池（TTFT +1 RTT；冷却期内 0 额外 RTT） | 若配 `QUOTA_AND_OUTAGE` 则溢出官方；若仅 `QUOTA_ONLY` 则同池失败后明确报错 | 溢出熔断触发 → 返回 `429 + Retry-After`（不继续冲击官方池） |
| **`AGENT`** | 走官方池，行为不变 | **无影响** | **无影响** | 官方池内 failover 或明确失败，绝不静默换模型、绝不跨到 `coding` 池 |

### 6.6 成本口径要求

`AGENT` 不享受 Coding Plan 套餐红利是保障业务可用性的有意取舍。月度报表必须提供 **`traffic_plane` 维度的成本拆分**（`AGENT` 官方实付 vs `EXTERNAL` 套餐固定费 + 溢出官方实付），否则管理层易误以为购买了 Coding Plan 就覆盖了全部 LLM 费用。

---

## 7. 管理负担分析（改造前 vs 改造后）

| 日常运维操作 | 改造前（双份模型行 + priority 凑合方案） | 改造后（方案 C：官方唯一权威 + `modelBindings` + 单向溢出） | 负担变化 |
|---|---|---|---|
| **1. 新增模型**（官方与 Coding Plan 均支持） | 官方建 1 行（10+ 字段）+ `neolink` 再建 1 行（重复 10+ 字段）+ 人工对齐能力与 `priority`（仍无法分流） | 官方注册 **1 行**模型；在 `neolink`「Bind Models」勾选绑定 **1 条映射**（能力元数据自动继承，永不漂移） | 双份重配置 → **1 次权威注册 + 1 次勾选** |
| **2. 切换 Coding Plan 上游**（如 `neolink` → 供应商 B） | 重建全部模型行并手工复制能力/fallback 配置，逐行改 `priority` | 新建 Provider B（`pool=coding`, `BINDINGS`）→ 勾选绑定 → 停用 `neolink` 或调小 `poolPriority` | N 条模型重建 → **1 个 Provider 切换，零客户端改动** |
| **3. Coding Plan 临时停用 / 止血溢出** | 逐行禁用 `neolink` 下全部模型，恢复时再逐行开启 | 停用 `neolink` 仅关 **1 个 Provider 开关**；发现溢出费用过高，点顶部横幅 **「一键关闭溢出」**（1 次点击） | 批量逐行操作 → **1 次开关** |
| **4. 新增第二个官方 Provider** | 建 Provider + 模型行 + 核算全局 `priority`，易误影响外部流量 | 新建 Provider，设 `pool=official` + `poolPriority`；与 `coding` 池隔离，不改代码 | 牵一发动全身 → **1 次池内接入，零跨平面影响** |
| **5. 排查某次请求走了哪** | Trace 缺平面/池信息；CLI 同名多 Provider 时 `provider_id` 为 `null` | Trace 展示 `plane` / `pool` / `provider` / `resolved_model` / `cross_pool_fallback` / `fallback_reason`；配合「Route Preview」秒级复现 | 盲查/靠猜 → **1 次搜索直接定位** |
| **6. 月度对账**（套餐 vs 官方按量 vs 溢出） | 混算 `costUsd`，看不出固定套餐费、Agent 费用与溢出费用 | Analytics 按 `plane` / `pool` 展示「固定套餐费 + 官方按量费 + 跨池溢出费」三栏 + 等值节省额 | 手工导表清洗 → **1 次按视图导出** |

---

## 8. 失败矩阵（含实施阶段标注）

假设配置：`EXTERNAL -> primary=[coding], overflow=[official], overflowEnabled=true (QUOTA_ONLY)`；`AGENT -> primary=[official]`（永不跨池）。

| 场景组合 | `EXTERNAL` 平面行为 | `AGENT` 平面行为 | HTTP 状态 / 响应头 | 可观测与告警 | 所属阶段 |
|---|---|---|---|---|---|
| **策略关闭 / 零配置** | 沿用现有全表路由 | 沿用现有全表路由 | 与现状一致 | `pool=default` | **本期** |
| **策略开启但存在 `pool=null` 的启用 Provider** | 保存策略时直接拒绝并列出名单（M1）；启动时打 WARN | 同左 | 管理接口 400 | 启动 WARN 日志 | **本期** |
| **模型仅在 `official` 池存在**（外部请求） | 按 D2：`strict` 拒绝（400）；`allow-official-direct` 直走官方 | 正常走 `official` | 400 或 200 | `allow-official-direct` 记 `cross_pool_fallback=true, reason=missing_model_direct` | **本期** |
| **模型仅在 `coding` 池存在** | 不允许（M4/§6.2 校验绑定逻辑 id 必须在官方池存在） | `AgentEditor` 仅列官方池，不可选 | 配置期 400 拦截 | — | **本期** |
| **模型被管理员禁用**（`enabled=false`） | 拒绝（不走 `modelBindings`，不走 `messagesFallback`） | 拒绝 | 400（`gateway model is disabled`） | 保持现有语义 | **本期** |
| **Coding Plan 返回 429 或 body 命中配额关键词**（`overflowEnabled=true`，首字节前） | 记 `(neolink, modelId)` 冷却 60s → 同池次选 → 溢出 `official` 池同 `modelId`（`GatewayLLMProvider` 与 `GatewayProxyService` 均生效） | **无影响**（冷却按 `(providerId, modelId)` 隔离） | 200（由官方池应答，TTFT +1 RTT） | `cross_pool_fallback=true`, `reason=quota_429/quota_body` + 横幅 + 告警 | **本期** |
| **Coding Plan 配额耗尽且已关闭溢出**（无可用溢出池） | 瞬时限流（带 `Retry-After`）返回 **429 + 透传 `Retry-After`**；确认余额终局耗尽返回 **402** + 明确文案 | **无影响** | **429 (+ Retry-After)** 或 **402** | 零官方溢出费用 | **本期** |
| **Coding Plan 返回 401/403（纯鉴权失败）或 400（请求非法）** | **不换池**，直接失败返回 | **无影响** | 原状态码（401/403/400） | 401/403 触发配置异常告警 | **本期** |
| **Coding Plan 返回 5xx / 超时 / 连接重置** | 同池内切换；默认 `QUOTA_ONLY` 不跨池（若管理员改为 `QUOTA_AND_OUTAGE` 则首字节前溢到官方） | **无影响** | 502/503 或 200 | 记冷却 60s；跨池时标 `reason=outage` | **本期** |
| **流式响应已向客户端发出首个事件后上游中断** | **不重试、不换池** | **不重试、不换池** | 按原协议返回流错误事件 | Span 标 `ERROR` | **本期** |
| **溢出流量连续 3 次收到官方池 429/配额错误** | **触发溢出熔断 2 分钟**：期间 `EXTERNAL` 不再打官方池，直接返回 `429 + Retry-After`；2 分钟后放 1 个探针 | **受保护**：官方余量留给 `AGENT` | 429 (+ Retry-After) | 熔断事件 WARN + 管理员告警 | **本期** |
| **外部客户端携带官方前缀**（如 `anthropic/claude-sonnet-4-6`）试图绕过 | 仅在允许池内匹配前缀；`strict` 下拒绝，`allow-official-direct` 也不允许靠前缀绕过 `coding` 池直达官方 | 正常匹配官方池 | 400 | 无绕过发生 | **本期** |
| **Claude Code 发未注册名**（如 `claude-haiku-4-5`）到 `/api/gateway/v1/messages` | 命中 `EXTERNAL.messagesFallbackModelId`（在 `coding` 池内解析，配额受限时可按该兜底 `modelId` 溢出官方） | 不走 `/messages` | 200 或 400 | 归因到实际 `modelId` | **本期** |
| **月度跨池溢出达到硬预算上限自动熔断** | 超预算后自动停溢出 | **无影响** | 402 / 429 | 预算超限告警 | **Phase 2** |
| **Coding 池多 Provider 下的 CLI/Desktop 精确归因** | 本期多 Provider 降级 `provider_id=null` + WARN；Phase 2 通过 `X-Core-AI-Call-Id` 关联 | 服务端 OTel Span 直接精确记录 | — | 本期 WARN；Phase 2 100% 精确 | **Phase 2** |

---

## 9. 测试计划（仅设计描述，不执行）

### 9.1 单元测试

1. **`GatewayRoutingEngine` & `GatewayAttemptPlanner` 单测**：
   - 策略关闭时与现有单测行为 100% 一致；
   - `EXTERNAL` 与 `AGENT` 请求同一 `modelId` 分别命中 `coding` 与 `official`；
   - `AGENT` 无论策略怎么填均拒绝跨池；`EXTERNAL` 溢出候选仅包含官方池**同一逻辑 `modelId`**；
   - D2 两种模式：`strict` 拒绝仅官方池模型，`allow-official-direct` 直走官方池并带 `missing_model_direct` 标记；
   - `modelBindings` 复用官方池权威元数据（`contextWindow`/`reasoningEfforts`/`supportsVision`/`temperature`），且全局禁用模型不被绑定绕过；
   - 前缀绕过防护：`EXTERNAL` 传官方前缀被拦截；
   - `GeminiVideoUnderstandingService` 经 `routeForAgent` 稳定命中 `AGENT` 池；非对话端点跳过平面过滤；
   - `GatewayProviderService` 保存校验：空 `pool` 拦截（M1）、`BINDINGS` 模式下逻辑 id 不在官方池拦截（M4）、`EXPLICIT_ROWS`/`BINDINGS` 互斥（M3）、`PlaneRule.plane` 白名单（Minor 5）。
2. **`GatewayUpstreamErrorClassifier`、`GatewayModelFailover` 与 `OverflowCircuitBreaker` 单测**：
   - 错误分类覆盖 429、400/402/403+可配置关键词、纯 401/403、纯 400、5xx/超时；
   - 冷却键 `(providerId, modelId)` 隔离：`coding` 429 冷却不影响 `official` 同 `modelId`，不触发 `AGENT` 静默切 `fallbackModelIds`，且 `EXTERNAL` 冷却期内直接跳官方（0 额外 429 往返）；
   - 溢出熔断器：官方池连续 3 次配额错误打开熔断 2 分钟 → 期间 `EXTERNAL` 停止溢出 → 2 分钟后放单探针恢复/续开。
3. **`ModelPricingService` 与 `IngestService` 单测**：
   - `SUBSCRIPTION` Provider 结算 `cost_usd = 0.0` 并计算等值官方节省；
   - `IngestService.attributeGatewayProviders(spans, source)` 仅对 `cli`/`desktop` source 生效，不误改服务端/沙箱 span；单 Provider 时归因准确，多 Provider 时降级 `null` + WARN。

### 9.2 集成测试

1. **`GatewayLLMProvider` 平面 ThreadLocal 传递集成（B2）**：
   - `CliProxyChannelListener` 经三参 `completionStream(..., EXTERNAL)` 走 `coding` 池，并发请求下与进程内 `AGENT` 线程零交叉、退出后 `ThreadLocal` 已清理；
   - 含 `IMAGE_REF` 经 `MediaHydrator`（调用 `withMessages()`）的请求在两个平面均保持正确平面归属。
2. **`GatewayProxyService` 首字节前 failover 与响应头透传集成（D8 / M2）**：
   - 非流式与流式 `/api/gateway/v1/{chat/completions, responses, messages}` 遇 `neolink` 429 或 body 命中配额关键词，在 `sse()` 建连阶段自动溢出到 `official` 并成功返回 200；
   - 发出首个 SSE 事件后再断流，绝不重试/不换池；
   - 无可用溢出池时：带 `Retry-After` 的 429 正确透传 `Retry-After` 头；余额终局耗尽返回 402。
3. **独立策略表与缓存一致性集成（M5）**：
   - `PUT /api/gateway/routing-policy` 与 `SystemSettingsService.update()` 并发更新互不覆盖；保存后 `GatewayRoutingEngine.invalidate()` 即刻生效。
4. **目录与默认模型集成**：
   - `/api/gateway/v1/models`、`/api/hub/models`、`/api/gateway/models/available`、以及 `SelfHarnessDispatcher:307` 均按对应平面正确过滤。

### 9.3 E2E 回归用例

1. **正常双平面分流**：`neolink`（`coding`, `SUBSCRIPTION`, `BINDINGS`）+ `official-deepseek`（`official`, `PAY_PER_TOKEN`, `EXPLICIT_ROWS`），验证 Claude Code / `core-ai-cli` / Desktop 走 `neolink`（`cost_usd=0`），Web Agent 与 `core-ai-cli agent run` 走 `official-deepseek`（`cost_usd>0`）。
2. **配额耗尽无感溢出 + AGENT 隔离**：Mock `neolink` 返回 429 → Claude Code 与 `core-ai-cli` 无感切 `official` 返回 200，Trace 标 `cross_pool_fallback=true`，管理台出现溢出横幅；同时 `AGENT` 正常走 `official` 不受任何影响。
3. **溢出熔断保护**：Mock `neolink` 与 `official` 均返回 429 → 连续 3 次溢出失败后熔断打开，`EXTERNAL` 立即收 `429 + Retry-After`，不再冲击 `official`。
4. **零配置回归**：`enabled=false` 时全部既有 Gateway 单测与媒体/决策/语音回归全绿。

---

## 10. 迁移与发布

1. **零配置兼容**：Flyway `V67` 均为新增表与可空增量列；`routing_policy.enabled` 默认 `false`，升级后行为与旧版 100% 等价，支持与旧 Pod 滚动共存。
2. **灰度上线步骤**：
   - **Step 1（暗部署）**：发版（`enabled=false`）；将现有官方 Provider 标 `pool=official, billingMode=PAY_PER_TOKEN, modelManagementMode=EXPLICIT_ROWS`；新增 `neolink`（`pool=coding, billingMode=SUBSCRIPTION, monthlyFixedCostUsd=<月费>, modelManagementMode=BINDINGS`）并勾选绑定模型；用「Route Preview」验证两平面预期结果。
   - **Step 2（UAT 开启）**：开启 `Traffic Routing`，压测验证正常分流、429 溢出、溢出熔断、`AGENT` 隔离与月度三栏对账。
   - **Step 3（生产开启）**：低峰窗口开启；24 小时内重点盯守 `coding` 命中率、溢出率、`AGENT` 错误率与官方账单变化。
3. **秒级回滚**：
   - 仅需关闭溢出的止血操作：点击顶部横幅 **「一键关闭溢出」**；
   - 全局回滚到旧路由：关闭 `Enable Plane-based Traffic Routing` 总开关（秒级生效，免发版）；
   - 镜像回滚：DB 变更全为向后兼容增量，可直接 `rollout undo`。

---

## 11. 决策台账

| 编号 | 决策问题 | 结论 / 选项 | 影响与依据 | 状态 |
|---|---|---|---|---|
| **D1** | 发起人与执行位置冲突时（如 `core-ai-cli agent run`）如何判定平面？ | **以执行位置为准**：服务端进程内一律 `AGENT`，外部代理入口一律 `EXTERNAL`。 | 保障服务端 Agent 行为一致与质量门禁稳定。 | **已确认** |
| **D2** | `EXTERNAL` 请求一个**仅存在于官方池、`coding` 池没有的模型**时如何处理？ | **默认 `allow-official-direct`**：coding 池未绑定该 `modelId` 时，若官方池存在则直走官方按量计费并标 `missing_model_direct`（详见 §5.3.4）。`strict` 保留为可配置替代。 | 与 D3「开发体验优先」一致：让模型凭空消失是最难解释的失败；成本控制前置到「把常用模型绑进 coding 池」，而非在请求路径上拒绝。 | **已确认** |
| **D3** | `EXTERNAL` 遇 Coding Plan 配额类错误是否默认跨池溢出？ | **反转确认**：开发体验优先，**默认跨池溢出到官方池**（原「429 不跨池」作废）。 | 消除开发等待与中断，配套熔断 + 横幅 + 告警 + 一键关闭控风险。 | **已确认** |
| **D4** | 首期是否区分外部 `api` 服务账号直走官方池？ | **首期不区分**，策略模型保留扩展点供 Phase 2 开启。 | 简化首期配置；上线前建议核查 dev/prod 审计日志确认 `/api/gateway/v1/*` 无外部生产服务依赖。 | **已确认** |
| **D5** | 订阅制 Provider（Neolink）的计费与对账口径？ | `cost_usd = 0.0` + 另算等值官方节省 + Provider 可选填 `monthlyFixedCostUsd`（M7），月度三栏并列展示。 | 不污染按量账单、不误触发按量预算告警、管理层可见真实总支出与套餐 ROI。 | **已确认** |
| **D6** | `modelBindings` 是否第一期就做？ | **第一期必做**。 | D12 确立官方池为唯一元数据权威后，`coding` 侧只带绑定不带元数据，已成为结构必要。 | **已确认** |
| **D7** | 媒体 / 语音 / decision 是否纳入平面分流？ | **本期不纳入**，仅作用于文本对话端点。 | Coding Plan 无此类模态供给，避免阻断现有多模态与决策工具。 | **已确认** |
| **D8** | `GatewayProxyService` 的首字节前 failover 是否本期做？ | **本期做**（与 `GatewayLLMProvider` 共用 `GatewayAttemptPlanner`）。 | 保证 Claude Code（`/api/gateway/v1/*`）与 CLI/Desktop（`/api/cli/v1/*`）溢出体验一致。 | **已确认** |
| **D9** | CLI/Desktop 多 Provider 归因方案？ | **本期只做按 `EXTERNAL` 平面反推兼容层**（多 Provider 降级 `null` + WARN）；`X-Core-AI-Call-Id` 放 Phase 2；删除 SSE 响应头方案（B1）。 | 受限于当前 SSE 框架在 `onConnect` 前已提交响应头，兼容层已 100% 覆盖单 Coding Provider 形态。 | **已确认** |
| **D10** | 是否保留排队 / `MaxQueueWait`？ | **取消**，不做任何排队。 | 排队造成不可预期等待时长，体验差且增加连接占用复杂度。 | **已确认** |
| **D11** | 溢出是否允许换到不同 `modelId` 或降级成近似模型？ | **禁止**：仅允许溢出到**同一个逻辑 `modelId` 也存在**的池。 | 绝不让开发者以为在跑模型 A 实际跑了模型 B。 | **已确认** |
| **D12** | `AGENT` 平面是否允许跨池？ | **永不跨池**，固定走官方池。 | 彻底隔离 Coding Plan 任何故障与业务 Agent。 | **已确认** |
| **D13** | 跨池溢出预算控制做到什么程度？ | **MVP**：Trace 标记 + 溢出熔断 + 管理台横幅 + 告警 + 一键关闭；**Phase 2**：月度硬预算上限。 | 源码核实请求路径无实时 chat 成本累加器，先以错误熔断 + 可视化告警务实兜底。 | **已确认** |
| **D14** | `missing_model_direct`（D2 直走官方）是否计入溢出熔断？ | **计入**（2026-12-02 已确认）。D2 直连与 429 溢出共用同一个 `OverflowCircuitBreaker`；连续 N 次官方池 429/配额错误即关闭溢出，`missingModelPolicy` 在熔断打开期间降级为 `strict` 行为。 | 否则保护只覆盖 429 路径，开发者集体使用官方独有模型打满额度时仍会拖垮 `AGENT`，违背 D12。 | **已确认** |

---

## 12. 未决问题与风险

1. **Coding Plan 服务条款（ToS）合规风险提示（非法律结论）**：接入前需向采购/法务确认公司所购 Neolink 套餐允许团队共享经企业内部 Gateway 代理；若后续有自动化生产服务调用 `/api/gateway/v1/*`，需启用 D4 扩展将其隔离至官方池。
2. **Neolink 实测接口细节（未核实）**：接入前需实测 Neolink 的 `/models` 列表格式、对 OpenAI/Anthropic 协议的原生支持程度（若仅 OpenAI，现有 `AnthropicMessagesBridge` 可直接桥接 Claude Code）、以及其配额/余额耗尽时的真实 HTTP 状态码与错误体关键词，据此校准 `quotaErrorKeywords`。
3. **官方池承载溢出时的配额竞争**：若 `AGENT` 与 `EXTERNAL` 溢出共用同一官方账号/部署，仍存在瞬时竞争；本期以溢出熔断（3 次 429 熔断 2 分钟）兜底，长期建议给 `AGENT` 与溢出池配置独立官方订阅/部署实现物理隔离。
4. **单 Pod 内存熔断与冷却**：多副本部署下每个 Pod 独立计数，最坏情况下各 Pod 分别触发一次探测/熔断；可接受且不引入 Redis 依赖。
5. **模型能力细微差异**：当 Neolink 同名模型在极少数参数（如最大上下文）上弱于官方权威行时，需在接入实测阶段确认，避免绑定不兼容型号（必要时按 §6.2 建独立逻辑 id，不强行复用）。

---

## 13. 一页摘要

- **单向分流形态**：按**执行位置**识别平面——`EXTERNAL`（`/api/gateway/v1/*`、`/api/cli/v1/*`，含 Claude Code/CLI/Desktop）主走 `coding` 池，遇配额类错误默认**同 `modelId`、首字节前**无感溢出到官方池；`AGENT`（服务端所有进程内 Agent 含 `agent run` 与 `GeminiVideoUnderstandingService`）**固定走官方池、永不跨池**；不做排队，媒体/语音/决策暂不纳入。
- **零漂移低负担**：官方池为唯一元数据权威（`EXPLICIT_ROWS`），`coding` 侧只维护轻量 `modelBindings`（`BINDINGS`）且保存时校验逻辑 id 在官方池存在；策略存独立单行表 `app.gateway_routing_policy`（与 `SystemSettings` 解耦）。
- **双链路一致与硬前置**：`GatewayLLMProvider`（`try/finally` ThreadLocal 传 plane）与 `GatewayProxyService`（套在 `sse()` 外层）本期共用 `GatewayAttemptPlanner`；冷却键必改 `(providerId, modelId)`；补齐 `Retry-After` 透传、可配置配额关键词表与 429/402 终局区分。
- **容量与成本护栏**：溢出自身熔断（官方连续 3 次配额错熔断 2 分钟）保护 `AGENT`；MVP 配管理台横幅、告警与一键关闭（硬预算上限 Phase 2）；CLI 归因本期用 `IngestService` 按 `EXTERNAL` 平面反推（已删除不可行的 SSE 响应头方案）；月度对账三栏并列（固定套餐费 / 官方按量费 / 溢出费）并按 `plane` 拆分。
- **D2 已拍板为 `allow-official-direct`**（`EXTERNAL` 请求仅官方池模型时直走官方按量，见 §5.3.4 与 §11）；实现时须保留 `strict` 配置项与路由模拟器，便于按成本敞口随时切回。

<!-- design by agy (gemini-4-neon), 2026-12-02 -->
