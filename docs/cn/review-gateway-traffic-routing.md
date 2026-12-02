# 评审：Gateway 按流量平面分流（design-gateway-traffic-routing.md）

> 评审人：主 agent（deepseek-v4-flash 会话），评审对象由 agy（`gemini-4-neon`）产出
> 评审方式：逐条对照 `D:\core-ai` 当前源码复核，不采信设计文档的自述
> 评审日期：2026-12-02
> 结论：**方向正确，可进入实现；但有 2 个 Blocker 必须在动手前改掉设计，另有 5 个 Major 需要收口。**

---

## 1. 总体判断

设计提出的「Provider 池化 + 平面路由策略 + Provider 级轻量模型绑定」是正确方向：

- 用**执行位置**而不是发起人身份判定平面，符合用户需求原文，也解决了「开发者本人既跑本地 CLI、又触发服务端 Agent」的身份歧义。
- 用 `modelBindings` 复用权威 `GatewayModelConfig` 的 25+ 能力字段，确实消除了双份模型行漂移，是「减少管理负担」的核心。
- 默认 Fail-Closed、429 不跨池，方向正确；这一点比"缺模型就回落官方"的朴素实现强得多。

但文档有 2 处把「不存在的机制」当成可行方案，1 处实现路径自相矛盾，若不修正，实现阶段会卡住或写出隐蔽 bug。

---

## 2. 我已核实的现状（与设计文档一致的部分）

| 设计文档的断言 | 我的核实结果 | 证据 |
|---|---|---|
| `GatewayProxyService` 未接入 failover | **属实**：全文无 failover/retry/attempt 相关代码 | `GatewayProxyService.java`（rg 无匹配） |
| 冷却表只以 `modelId` 为键 | **属实** | `GatewayModelFailover.java:102-116`；`GatewayLLMProvider.java:221-233, 240-242` |
| `attempts()` 只沿 `fallbackModelIds` 切换 | **属实** | `GatewayLLMProvider.java:201-217` |
| `GatewayCallAuditService` 只审计 media/decision | **属实**（类注释亦如此写） | `GatewayCallAuditService.java:33-34` |
| CLI 代理 `enableTracing=false` | **属实** | `CliProxyChannelListener.java:86-95` |
| `uniqueRoute()` 同名多 Provider 返回 null | **属实** | `GatewayRouteSupport.java:13-30` |
| `IngestService` 反推 Provider | **属实** | `IngestService.java:190-212` |
| `GatewayAgentTrace` 把 upstreamModel 写入 `gen_ai.request.model`，且不写 `resolved_model` | **属实** | `GatewayAgentTrace.java:59`（无 `GEN_AI_RESOLVED_MODEL`） |
| `clearOtherMessagesFallbacks` 全局唯一 | **属实** | `GatewayModelService.java:139, 421` |
| 同 Provider 内禁止重复 modelId | **属实** | `GatewayModelService.java:298-300` |
| 三个模型目录面并存 | **属实**：`/api/gateway/v1/models`、`/api/hub/models`、`/api/gateway/models/available` | `GatewayModule.java:184`、`HubModelService.java`、`ai/core-api/.../GatewayModelWebService.java:21` |
| 服务端进程内无 HTTP 调自身 `/api/gateway/v1/*` | **属实**（仅路由注册，无客户端调用） | `rg "gateway/v1" core-ai-server/src/main` |
| 迁移号 V67 是下一个可用号 | **属实**（现有最大 V66） | `core-ai-server-db-migration/.../db/migration/` |
| 桌面端经 `EngineSupervisor` 拉起 CLI 引擎走 `/api/cli/v1` | **属实** | `core-ai-desktop/src/main/engine/EngineSupervisor.ts`、`EngineBootstrap.java:58` |

引用瑕疵（不影响结论）：`AgentHubService` 实际路径是 `ai/core/server/agenthub/AgentHubService.java`，文档写成 `hub/`；`GatewayModule` 的 `setDefaultProvider` 在 139 行而非 137 行。

---

## 3. Blocker（必须在实现前修订设计）

### B1. 「SSE 响应头回传 Provider/Pool」在当前框架下不可实现

文档 5.6.2 的「精确层」要求 `CliProxyChannelListener` 在 SSE 响应头写 `X-Core-AI-Provider-Id` 等 4-5 个头。核实结果：

- `SsePreflight.Result` 只有 `status` 与 `body`，没有 header 通道：`core-ai/src/main/java/ai/core/sse/SsePreflight.java:17-25`。
- `core-ng` 的 `Channel` 接口只有 `send/context/close/join/leave`，没有 header 方法：`d:\core-ng-project\core-ng\src\main\java\core\framework\web\sse\Channel.java`。
- `PatchedServerSentEventHandler.startStream()` 在调用 `listener.onConnect(...)` **之前**就执行了 `exchange.getResponseChannel()` 并 `sink.flush()`：`PatchedServerSentEventHandler.java:160-167` 与 `251-253`。响应头此时已提交，`onConnect` 里再写头无效。
- 而 Provider 只有在 `onConnect` 解析请求体之后才能确定，preflight 阶段拿不到 body（`SsePreflight.Request` 只有 method/path/host/headers/queryParams）。

**结论**：要么改 `core-ai` 的 SSE handler 增加「响应开始前可写 header」的钩子（改动面不小，且 preflight 仍看不到 body，需要把 body 预读加进去），要么放弃响应头方案。

**建议替代（按推荐顺序）**：

1. **本期只做兼容层**：`IngestService` 按 `EXTERNAL` 平面解析 `uniqueRouteForPlane`。只要 coding 池内同一模型只有一个 Provider（上线初期的实际形态），归因 100% 准确；池内多 Provider 时显式降级为 `provider_id=null` 并记一条 WARN，不猜。
2. 若必须精确到多 Provider：客户端在请求头带一个自生成的 `X-Core-AI-Call-Id`，服务端在 `CliProxyChannelListener` 里把 `(call_id → provider/pool)` 写入带 TTL 的轻量记录（PG 或 Redis），客户端把同一 id 写进自己的 span，`IngestService` 按 id 关联。这需要 CLI/Desktop 配合发版，但不需要改 SSE 框架。
3. 把「服务端为 CLI 代理开启 tracing」重新拿出来评估：由服务端产出唯一 LLM span（天然带 provider），再解决与客户端 span 的去重。改动比方案 2 小，但要动 trace 去重逻辑。

### B2. 平面传递机制自相矛盾，实现时会走错

文档 5.2.1 同时声称：

- 「零 ThreadLocal 泄漏、零侵入 `core-ai` 模块」；
- `GatewayLLMProvider` 覆盖的标准 `doCompletionStream(request, callback)` 默认用 `AGENT`；
- `CliProxyChannelListener` 调用 `gatewayLLMProvider.completionStream(completionRequest, callback, GatewayTrafficPlane.EXTERNAL)`。

但基类 `LLMProvider.completionStream(...)` 是 **final**（`core-ai/src/main/java/ai/core/llm/LLMProvider.java:194-221`），`GatewayLLMProvider` 增加的同名三参方法只是一个新重载，若它转调 `super.completionStream(...)`，plane 在进入 `doCompletionStream` 前就丢了。文档没有写出这个衔接机制。

两条可行路径，必须二选一并写进设计：

- **(a) 给 `CompletionRequest` 加 plane 字段**（改 `core-ai`）。**注意**：`CompletionRequest.withMessages()`（`CompletionRequest.java:115-138`）是逐字段手工拷贝，`MediaHydrator` 会用它换掉消息列表（`MediaHydrator.java:35-36`）；漏拷字段会让 plane 在每次 hydrated 请求上静默丢失——这正是本项目 2026-12-01「渲染文本夹具」事故的同类隐蔽 bug。
- **(b) 在 `GatewayLLMProvider` 的三参重载里用 `try/finally` 作用域 ThreadLocal**，`resolveRoute` 读取它，缺省 `AGENT`。路由发生在调用线程内、同步完成，流式回调不参与路由，不存在跨线程泄漏；这不是文档所说的「ThreadLocal 泄漏」，反而是最小改动。

我的建议是 **(b)**，并在文档里明确写出 `finally { PLANE.remove(); }` 与「只有 `CliProxyChannelListener` 显式设置 EXTERNAL，其余一律 AGENT」的规则。

---

## 4. Major（需要收口，否则有回归或范围风险）

### M1. 启用策略时「Provider 漏标 pool」会让模型凭空消失

文档只在「策略关闭」时保证零配置兼容；策略一旦开启，`pool=null` 的 Provider 不属于任何 `primaryPools`，其模型在两个平面都不可达，且错误信息只会说「模型不在池里」。

**建议**：策略保存时做前置校验——存在 `enabled != false` 且 `pool` 为空的 Provider 时直接拒绝保存并列出名单；启动时对同样情况打 WARN。UI 上给新 Provider 默认填 `official`（或按当前编辑的平面预填），减少漏标。

### M2. `GatewayProxyService` 的同池 failover 是范围蔓延，建议拆期

我核实 `GatewayProxyService` 确实没有任何重试（见上表）。但「外部 HTTP 流量在同池多 Provider 间切换」不是本需求必需的：

- 外部流量走的是 `coding` 池，初期只有一个 neolink Provider，没有可切换对象；
- 给裸 HTTP 代理加流式重试，要处理「首帧前可重试、首帧后不可重试」的 SSE 语义，改动面和回归风险都不小。

**建议**：MVP 只做「分流 + 同池解析 + 冷却键隔离」，把 `GatewayProxyService` 的尝试循环放到 Phase 2。文档的失败矩阵需要相应标注哪些行为是 Phase 2 才有。

### M3. `modelBindings` 与现有 Discovery 导入会互相打架

`GatewayModelDiscoveryService` / `GatewayModelService.importModels`（`GatewayModelService.java:85, 215-221`）本来就能把某 Provider 的模型批量导入成**完整 model 行**。如果管理员对 neolink 用一次 Discovery，就会生成完整行，`modelBindings` 的设计初衷（元数据只有一份）被绕过，而且两套机制并存后「同 Provider 既有显式行又有绑定」的优先级虽然文档写了，运维人员看不出来。

**建议**：在 Provider 上显式二选一——`models managed by: explicit rows | bindings`；选择 bindings 时，Discovery 导入改为生成绑定而不是完整行（或直接禁用发现导入按钮），并在模型表里用不同图标区分 `explicit` / `bound`。

### M4. 「权威元数据行」的挑选规则会产生能力漂移

5.2.2 写「为每个 modelId 选出权威 GatewayModelConfig（优先 enabled、再按 priority 最小）」。当同一 modelId 在 official 与 coding 各有一条显式行（能力可能不同，典型是 contextWindow 或 json_schema 支持差异），这条规则会按 `priority` 任意选一条，然后把它的能力**传播到另一个池**——绑定的意义是复用元数据，但复用错的那份比不复用更危险。

**已消解**（2026-12-02，见 §10.1）：AGENT 固定走官方池，官方池即唯一权威来源，coding 侧只带 `modelBindings` 不带元数据。设计文档只需写明这一条，不需要额外的挑选规则。保留要求：保存绑定时校验逻辑 id 在官方池存在（§10.2）。

### M5. 策略配置的存储位置必须定下来

5.1.2 在同一段里给了三个方案（`SystemSettings` 的 JSON 字符串字段 / 独立 WebService / 独立单行表），没有结论。`SystemSettingsService.update()` 是全量覆盖式写入（`SystemSettingsService.java:112` 一带），把策略塞进去以后，两次并发编辑会互相覆盖。

**建议**：独立单行配置存储（`app.gateway_routing_policy`，JSONB）+ 独立 `GET/PUT /api/gateway/routing-policy`，与 `SystemSettings` 解耦。`GatewayRoutingEngine` 的快照里把它一起加载，`invalidate()` 一并失效。

### M6. 策略生效端点清单漏了 `GeminiVideoUnderstandingService`

我核对了所有直接调用 `routingEngine.route(...)` 的服务端代码：绝大多数是 media/decision/audio（本次不纳入，没问题），但 `core-ai-server/src/main/java/ai/core/server/domain/GeminiVideoUnderstandingService.java:76` 用的是 **`CHAT_COMPLETIONS`** 端点，且属于服务端 agent 的视频理解工具，必须归 `AGENT` 平面。文档的调用点清单里没有它。

**建议**：新增 `resolvePlan(model, endpoint, plane)` 后，把 `route(String, EndpointType)` 收窄为包内可见，或直接提供 `routeForAgent(...)` / `routeForExternal(...)` 两个具名入口，让「漏传 plane」变成编译错误而不是运行期漂移；同时把 `SelfHarnessDispatcher:307` 用的 `availableModels()` 也补 plane 参数。

### M7. 固定月费没有入账口径

D5 把 `SUBSCRIPTION` 的边际成本记 0，这是对的；但 coding plan 每月是有真金白银支出的。Analytics 如果只显示 0，管理层看到的「本月 LLM 成本」会偏低。

**建议**：在订阅型 Provider 上增加可选的 `monthlyFixedCostUsd`（或独立的「套餐费用」记录），月度视图把「固定套餐费 + 官方按量费 + 跨池溢出费」三栏并列；等值节省仍按权威单价估算。

---

## 5. Minor

1. `/api/hub/models` 过滤到 EXTERNAL 后，需要确认「CLI 选择模型帮服务端 Agent 设默认值」这类入口没有被误伤——目前 `AgentEditor` 走的是 `/api/gateway/models/available`，不冲突，但要在 UI 上把两个下拉的语义写清楚（一个给本地对话，一个给服务端 Agent）。
2. `IngestService.attributeGatewayProviders` 现在对所有缺 `provider_id` 的 LLM span 生效，不区分来源（`IngestService.java:120` 调用时不带 `source`）。改成按平面反推时必须把 `source` 传进去，并且只对客户端上报的 span 生效，否则沙箱/服务端上报的 span 会被误判成 EXTERNAL。
3. `messagesFallback` 在策略启用后若未配置平面级兜底、全局兜底又不在本池，用户会得到 400。建议 UI 在保存策略时校验「EXTERNAL 未配 messagesFallbackModelId 且全局兜底不在 coding 池」并提示。
4. 文档 5.3 提到「复用 `CostAlertService`」，需核实该类是否存在、订阅型 Provider 记 0 成本后预算告警是否仍按官方价估算触发；若不存在则改为接入现有 notification 渠道。
5. `PlaneRule.plane` 用字符串承载，保存时必须白名单校验（`external` / `agent`），否则拼写错误会静默生成一条永不命中的规则。

---

## 6. 我对决策台账的意见

| 编号 | agy 推荐 | 我的意见 |
|---|---|---|
| D1 执行位置优先 | 是 | **同意**，且这是需求原文的直接推论。 |
| D2 外部请求仅官方池模型 → 默认拒绝 | 是 | **已定（2026-12-02）**：默认 `allow-official-direct`，直走官方按量计费并标 `missing_model_direct`。`strict` 保留为可配置替代。 |
| D3 默认不跨池、429 不跨池 | 是 | **已反转**（2026-12-02 用户决策）：开发体验优先，配额类错误默认**跨池溢出到官方 API**，不再 fail-closed。详见 §9。 |
| D4 首期不区分 api 服务账号 | 是 | **同意**。前提是核实当前 `/api/gateway/v1/*` 没有生产业务方在用（建议在 dev 审计日志里按 `api` 用户类型统计一次调用来源）。 |
| D5 订阅制记 0 成本 + 等值节省 | 是 | **同意**，补 M7 的固定月费口径。 |
| D6 引入 modelBindings | 是 | **有条件同意**：如果 neolink 实际只覆盖 3-5 个模型、且团队能接受 Discovery 导入后手填能力字段，第一期可以先上「池 + 策略」（方案 A），bindings 放第二期。但这会让「减少管理负担」打折扣，取舍取决于 neolink 的模型数量，建议接入前先拉一次 `/models` 看规模再定。 |
| D7 媒体/语音/决策不纳入 | 是 | **同意**。这些端点没有 coding plan 供给，强行纳入只会阻断现有工具。 |

新增待确认：

- **D8**：`GatewayProxyService` 同池 failover 是否本期做？建议 **Phase 2**。
- **D9**：CLI/Desktop 归因方案选哪条？建议 **本期只做按平面反推的兼容层**，响应头/关联 id 方案另行评估（见 B1）。

---

## 7. 建议的最小落地顺序

1. **数据与配置**：`pool` / `poolPriority` / `billingMode` / `modelBindings` + 独立 routing policy 存储与 API（B2 之外无阻塞）。
2. **路由引擎**：`resolvePlan(model, endpoint, plane)` + 快照合并 + 冷却键改 `(providerId, modelId)`；策略关闭时走现有逻辑。
3. **平面接入**：`GatewayProxyService` 传 `EXTERNAL`；`CliProxyChannelListener` 显式传 `EXTERNAL`；`GatewayLLMProvider` 缺省 `AGENT`（B2 选定的机制）。
4. **目录与默认模型**：三个目录面按平面过滤；`defaultChatModelId(plane)`、`SystemSettingsService.enabledModel` 升级。
5. **可观测**：span 增加 plane/pool/cross_pool 字段 + `IngestService` 按平面反推（B1 的兼容层）+ `GatewayAgentTrace` 补 `resolved_model`。
6. **UI**：Providers 表单 3 个字段 + Bind Models + Traffic Routing Tab + Route Preview。
7. **暂缓**：`GatewayProxyService` 流式 failover、跨池回退运行时、响应头精确归因。

验收基线：策略关闭时现有 gateway 全部单测/E2E 必须逐字通过；策略开启后，同一 modelId 在 EXTERNAL/AGENT 两个平面分别稳定命中 coding/official，且 429 不产生任何官方调用。

---

## 8. 给设计文档的修订清单

- [ ] 5.6.2 改为「兼容层 + 可选关联 id」，删除 SSE 响应头方案，或标为「需改 core-ai SSE handler，另行评估」。
- [ ] 5.2.1 写明 plane 传递的具体机制（B2 的 (a)/(b) 二选一）。
- [ ] 5.1.2 收敛为一个存储方案（独立单行表 + 独立 API）。
- [ ] 5.2.2 明确权威元数据的挑选规则（M4）。
- [ ] 5.2.3 / 5.4 补 `GeminiVideoUnderstandingService` 与 `availableModels(plane)`（M6）。
- [ ] 5.1.1 补「策略启用时 Provider 漏标 pool」的校验（M1）。
- [ ] 5.5 补 Discovery 与 bindings 的互斥关系（M3）。
- [ ] 5.6.3 补固定月费口径（M7）。
- [ ] 7 失败矩阵标注哪些行为属于 Phase 2（M2）。
- [ ] 引用路径修正：`agenthub/AgentHubService.java`、`GatewayModule:139`。

---

## 9. 追加：开发体验优先下的溢出策略（D10–D13）

> 触发：用户 2026-12-02 明确要求「尽量确保开发使用无感，排队体验很差，可能需要把流量路由到其他地方」。
> 本节推翻 D3 的默认值，并替换原 D10「排队闸门」方案。

### 9.1 结论

- **不做排队**。排队失败模式是「未知等待时长」，开发者无法决策；快速换池 + 明确失败优于等待。
- **EXTERNAL 平面默认允许跨池溢出**，触发条件是**配额类错误**，不是所有错误。
- **主动溢出优先于被动溢出**：用 usage 探测把 Provider 提前标成 `EXHAUSTED`，新请求直接命中官方池，连一次 429 往返都省掉。
- 溢出的代价是钱，所以必须配「可观测 + 告警 + 一键关闭」，否则 coding plan 会静默失效。

### 9.2 技术边界：溢出只能在「下游收到第一个字节之前」

- `GatewayProxyService.streamToChannel()`（`:140-179`）在流式路径上，客户端已经以 200 提交了 SSE 通道（代码注释 `:156-157` 明写「the SSE route is already committed as 200」），但**还没有发送任何事件**。此时换 Provider 对客户端表现为「TTFT 变长」，不是错误。
- `streamEvents()`（`:201-213`）/ `streamAnthropicEvents()`（`:181-199`）的 `sse(call.request(), call.provider())` 是第一处真正建立上游连接的位置，早于任何 `sendRawEvent`。把尝试循环套在 `sse(...)` 外层即可安全重试。
- CLI 代理路径走 `GatewayLLMProvider`，同理。
- **一旦发出第一个事件就不能换池**，否则客户端会收到两段拼接的输出。配额错误几乎都发生在建连阶段（429 是 HTTP 状态），所以覆盖率足够高。

### 9.3 三个前置依赖（不修就换不过去）

1. **冷却键必须改成 `(providerId, modelId)`**。现在是纯 `modelId`（`GatewayModelFailover.java:102`），coding provider 一 429 就把官方 provider 的同名模型一起冷却 60 秒——换池直接失效。
2. **尝试链必须支持「同 modelId 换 Provider」**。`GatewayLLMProvider.attempts()`（`:201-217`）只沿 `fallbackModelIds`（不同模型）走，今天根本没有同模型换 Provider 的能力。
3. **错误分类要做，不能只看 status**。Anthropic 用 `400 credit balance too low` 表达额度耗尽；部分上游用 `403` + quota 文案。只按 429 判断会漏掉最关键的「余额不足」场景。

建议抽一个共享的 `GatewayAttemptPlanner`，返回有序候选 `(provider, upstreamModel, reason)`，`GatewayLLMProvider` 与 `GatewayProxyService` 各自消费，避免两套逻辑漂移。

### 9.4 错误分类表

| 上游信号 | 处理 |
|---|---|
| `429` | 配额/限流 → 记 Provider 冷却 → 换池溢出（EXTERNAL） |
| `400/403` + body 命中额度关键词（`insufficient_quota` / `credit balance` / `quota exceeded`） | 同上，按配额处理 |
| `401/403`（鉴权） | 不换池，直接失败 + 告警（配置错误，换池也没用） |
| `400`（请求非法） | 不换池（换到哪都失败） |
| `5xx` / 超时 / 连接重置 | 走 outage 语义：同池重试，跨池仅在 `OUTAGE_ONLY` 配置下启用 |
| 流已开始 | 不换池，按现有错误路径结束 |

关键词表必须是**可配置**的，不要写死——上游文案会变。

### 9.5 溢出目标不能降低语义

只允许溢出到**同一个 `modelId` 也存在**的池。绝不静默替换成「差不多」的模型：那会让开发者以为在跑 A，实际跑 B，比报错更糟。

### 9.6 无感的两层

| 层 | 机制 | 开发者感知 |
|---|---|---|
| 主动 | usage 探测（默认 5 分钟）判定余量 < 阈值 → Provider 标 `EXHAUSTED` → 新请求直接路由到官方池 | **零感知、零额外延迟** |
| 被动 | 上游 429 → 冷却 → 立即换池重试 | 一次 RTT（通常 100–500ms），表现为 TTFT 略长 |

所以 usage 轮询的正确位置是**模式开关**，不是请求路径上的闸门。这正好回答用户的问题：它防不住瞬时 429，但能让绝大多数请求根本不遇到 429。

### 9.7 失败时的行为要区分「可恢复」与「终局」

CLI 侧的 `LLMRetrySupport.retryable()`（`:57`）会对 429 自动重试 3 次（1s/2s/4s，`:29-34`）。如果网关已经确认「本月配额耗尽且无池可溢出」，再返回 429 只会让客户端盲重试约 7 秒后才报错。

- 可恢复（有 Retry-After）→ 返回 `429` 并**透传 `Retry-After`**。当前 `GatewayProxyService.response()`（`:400-407`）只转发 body/status/content-type，**丢掉了所有上游响应头**，这是一处必须补的缺陷。
- 终局（配额耗尽、无可用溢出池）→ 返回 `402`（或 `403`）+ 明确文案，`LLMRetrySupport` 不会重试，开发者立刻看到可理解的原因。

### 9.8 成本护栏

溢出让 coding plan 的省钱效果静默打折。核定结果：**请求路径上没有实时的 chat 成本累加器**——`cost_usd` 只在媒体任务上落库（`MediaJobService.java:109, 301`），chat 成本在 Trace/Analytics 侧事后计算。因此：

- **MVP**：溢出必须打 trace 字段（`gateway.cross_pool_fallback=true` + 原池/目标池/原因码）+ 管理台横幅 + 每日汇总 + 一键关闭开关。够用且便宜。
- **Phase 2**：月度溢出预算硬上限。需要新增按分钟聚合的成本计数器，不能假装本期能做。

### 9.9 决策台账增补

| 编号 | 问题 | 建议 |
|---|---|---|
| D10 | 是否保留排队？ | **取消**。最多保留 ≤1s 的微抖动吸收且默认关闭，不为它加复杂度。 |
| D11 | EXTERNAL 配额错误是否跨池？ | **默认跨池到官方池**，只限同 `modelId` 存在的情况。 |
| D12 | AGENT 平面是否也跨池？ | **已定**：不跨池，固定走官方 API。详见 §10。 |
| D13 | 溢出预算控制？ | MVP 告警 + 开关；硬上限 Phase 2（无实时成本累加器）。 |
| D8（修订） | `GatewayProxyService` failover 是否 Phase 2？ | **改为本期**：溢出能力必须两条路径同时具备，否则 Claude Code 无感而 CLI 有感知。 |

---

## 10. AGENT 平面：只走官方池，单向溢出

> 用户 2026-12-02 决策：AGENT 不跨池。理由是业务 Agent 必须确保可用，而当前判断是让它继续走官方 API 而不是套餐。

### 10.1 定下来的形态

```
EXTERNAL : coding 池  →（配额类错误）→  官方池
AGENT    : 官方池     →  不溢出
```

这是**单向**的：只有 EXTERNAL 会溢出，AGENT 永远是官方池单候选。三个直接好处：

1. 不需要通用的 `allowCrossPoolFallback` 双向机制——AGENT 的尝试链就是 `[primary]`，一行代码。
2. 官方池成为**唯一权威元数据来源**，评审 M4「权威行按 priority 挑会挑错」自动消解：coding 侧只带绑定，不带元数据。
3. 官方池缺的模型不会在 AGENT 上「半可用」，模型目录按平面过滤时语义干净。

### 10.2 命名纪律：逻辑 modelId 必须等于官方模型 id

溢出能否成立，取决于**同一个 `modelId` 在两个池都存在**。coding 侧的 `modelBindings` 只负责「逻辑 id → neolink 上游型号名」的映射，逻辑 id 本身必须与官方池的行完全一致。

如果 neolink 叫 `claude-sonnet-4-5`、官方叫 `claude-sonnet-4-20250514`，就必须**建成两个逻辑 id**，不能假装是同一个。否则溢出会静默失败（找不到同 id 的另一池），而失败形态是「429 之后才发现没得换」，正好是最难排查的那种。

建议写进设计：保存 `modelBindings` 时校验目标逻辑 id 在官方池存在，不存在直接拒绝。

### 10.3 风险一：共享冷却表会污染 AGENT 的模型选择

`GatewayModelFailover` 的 `unhealthyUntil` 是**单个 Provider 内的一张共享表**，键只有 `modelId`（`GatewayModelFailover.java:102, 110-116`），而 `GatewayLLMProvider` 是单例，两个平面共用。

`healthyFirst()`（`:221-233`）只做**重排序**，不是剔除，所以：

- AGENT 无 `fallbackModelIds` 时：单候选列表，重排后仍会尝试，**不会不可用**。
- AGENT 配了 `fallbackModelIds` 时：coding 池的一次 429 会把官方同模型排到后面，**Agent 静默换到别的模型**——质量、成本、行为都变了，而且没有任何告警。
- 本期新增跨 Provider 同模型候选后：coding 429 → 官方同模型也被标记为不健康 → 溢出请求仍然先打已死的 coding 池，**每次多付一次 429 往返**，正是「有感知」的来源。

所以冷却键改 `(providerId, modelId)` 是从「建议」升级为**硬前置**：不改，溢出要么白付延迟，要么污染 Agent 的模型选择。

### 10.4 风险二：溢出会抢占 AGENT 的官方容量

这是本次决策带来的新矛盾：AGENT 固定在官方池，而 EXTERNAL 在 coding 池故障时会**全部涌向同一个官方池**。如果两者共用同一个部署/订阅，neolink 挂掉的那一刻，Agent 会跟着被 429——恰好破坏「业务 Agent 必须可用」这个初衷。

不需要容量模型也能解，用**溢出自身做熔断**：

- 溢出流量打到官方池后，若连续 N 次（默认 3）收到 429/配额错误，则**关闭溢出** M 分钟（默认 2）。
- 关闭期间 EXTERNAL 直接返回 429 + `Retry-After`，开发者看到明确的限流，而不是把 Agent 一起拖下水。
- 冷却期结束放一个探针请求试探恢复。

这个规则只需要「数请求」和「数错误」，不需要实时成本累加器，本期就能做。它同时也替代了 §9.8 里「Phase 2 硬预算上限」的大部分保护作用——**按错误熔断比按金额熔断更贴近真实故障**。

如果官方池有独立部署或独立订阅，更好的做法是给 AGENT 和溢出各配一个 Provider 行，物理隔离配额，熔断作为第二道防线。

### 10.5 失败形态对照表（更新）

| 平面 | 正常 | coding 配额耗尽 | coding 大面积故障 | 官方池也限流 |
|---|---|---|---|---|
| EXTERNAL | coding，零额外成本 | 溢出官方，TTFT +1 RTT | 溢出官方 | 429 + Retry-After（溢出熔断后） |
| AGENT | 官方，无变化 | **无影响** | **无影响** | 明确失败，不静默换模型 |

AGENT 那一行的两个「无影响」正是这个决策买到的东西：它把 coding plan 的任何故障与业务 Agent 彻底隔离。代价是 AGENT 完全不享受套餐的成本优势，这一点在月度报表里要能看出来（plane 维度的成本拆分），否则会有人误以为套餐覆盖了全部用量。

