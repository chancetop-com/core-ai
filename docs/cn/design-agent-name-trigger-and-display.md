# Agent 按名称触发 Run 与展示信息分离（display name）技术设计

- 基线版本：`aa0144dd2`（`origin/master`）
- 涉及模块：`core-ai-api`、`core-ai-server`（评估涉及 `core-ai-frontend`、`core-ai-cli`、`docs/cn/api-user-integration-guide.md`）
- 文档状态：设计评审稿（实施级）

---

## 1. 原始需求与设计目标

### 1.1 原始需求（逐字引用）

> 一个core-ai-server的agent的需求，1. 给trigger agent run加一个使用name来trigger的方法，现在业务侧需要先通过name查到id再去trigger run。2. 由于现在agent现在的name承载了唯一名称的底层限制，在一些情况下，而前端都是通过直连core-ai-server来展示agent卡，如果两个业务都要有agent展示叫SEO专家，但是在core-ai-server侧是两个agent，所以我们要加一个别名之类的字段让前端可以自由展示这个信息，除了name你也考虑看有没有别的信息需要

### 1.2 核心设计目标

1. **按名称一步触发异步 Run**：业务调用方无需先查名再触发，单次请求即可通过 Agent 的规范名称（`name`）触发异步 Run，完整复用既有权限白名单、配额、可执行策略、技能校验、审计日志与 `X-Subuser-Id` 委派语义。
2. **解耦标识名与展示名**：将 Agent 的「寻址/唯一性标识名（`name`）」与「面向终端用户的自由展示名（`display_name`）」彻底分离；`name` 升级为平台级全局唯一身份（D15，非 fork 定义共享同一名字空间，草稿阶段即判重），展示名可重复、不参与寻址与权限判断，规范名保持稳定以保护既有外部集成、A2A、子 Agent 工具名与 Trace 聚合口径。
3. **保持平台机制通用性**：所有能力作为 `core-ai-server` 通用原语提供，不引入业务特判，不破坏存量客户端与已发布 Agent 的兼容性。

---

## 2. 现状事实核查（基线 `aa0144dd2`）

> 本节仅陈述经源码核实的现状事实，不包含改造建议。

### 2.1 按名称触发 Run 的既有链路

1. **Run WebService 路由与 DTO**（`core-ai-api/src/main/java/ai/core/api/server/AgentRunWebService.java:22-47`）：
   - `POST /api/runs/agent/:agentId/trigger`（`202 ACCEPTED`）：请求 `TriggerRunRequest`（`input`、`attachments`，`core-ai-api/src/main/java/ai/core/api/server/run/TriggerRunRequest.java:10-16`），响应 `TriggerRunResponse`（`@NotNull run_id`、`@NotNull status`，`core-ai-api/src/main/java/ai/core/api/server/run/TriggerRunResponse.java:9-17`）。
   - `GET /api/runs/agent/:agentId/list`：`ListRunsRequest`（`status`、`limit`，`ListRunsRequest.java:8-14`）→ `ListRunsResponse`（`runs`、`total`，`ListRunsResponse.java:10-16`）。
   - `GET /api/runs/:id` → `AgentRunDetailView`（`AgentRunDetailView.java:13-111`）。
   - `POST /api/runs/:id/cancel` → `void`。
   - `POST /api/llm/:id/call`：`LLMCallRequest`（`input`、`attachments`）→ `LLMCallResponse`（`output`、`token_usage`）。
   - `POST /api/agents/:id/call`：`AgentCallRequest`（`@NotNull input`、`attachments`）→ `AgentCallResponse`（`@NotNull status`、`output`、`error`、`token_usage`、`run_id`）。
2. **Web 层认证、RBAC 与委派**：
   - `AgentRunWebServiceImpl`（`core-ai-server/src/main/java/ai/core/server/web/AgentRunWebServiceImpl.java:24-37`）声明类级 `@PermissionsRequired(PermissionCodes.AGENT_VIEW)`。`trigger` 从 `AuthContext.userId(webContext)` 获取调用者，写入 `ActionLogContext` 的 `user_id`、`agent_id`，再调用 `agentRunService.trigger(agentId, request, userId)`。
   - `PermissionInterceptor`（`core-ai-server/src/main/java/ai/core/server/web/auth/PermissionInterceptor.java:54-74`）校验 `@PermissionsRequired`；对于无浏览会话的 API Key 请求回退到 `PermissionService.has`，而 `PermissionService.has` 对 `userType == "api"` 直接返回 `true`（豁免动作权限，仅受资源白名单与配额约束，`core-ai-server/src/main/java/ai/core/server/apiuser/PermissionService.java:56-61`）。
   - `X-Subuser-Id` 委派由 `AuthInterceptor`（`core-ai-server/src/main/java/ai/core/server/web/auth/AuthInterceptor.java:112-116`）调用 `SubUserDelegationResolver`（`core-ai-server/src/main/java/ai/core/server/web/auth/SubUserDelegationResolver.java:33,49-62,85-102`）统一处理。可委派路由前缀列表为 `DELEGABLE_PREFIXES = ["/api/agents", "/api/runs", "/api/llm", "/api/sessions", "/api/async/v1"]`，因此 `/api/runs/*` 天然支持 `cmk_` 管理密钥携带 `X-Subuser-Id` 委派，并将有效 `userId` 写入 `AuthContext.USER_ID_KEY`、将 `delegated_by` 与 `key_id` 写入 `ActionLogContext`。
3. **`AgentRunService.trigger` 完整校验链与顺序**（`core-ai-server/src/main/java/ai/core/server/run/AgentRunService.java:71-87`）：

| 步骤 | 调用 | 失败条件与异常类型 | 对应 HTTP 状态 |
| --- | --- | --- | --- |
| 1 | `personalAssistantService.resolve(agentId, callerUserId)`（`PersonalAssistantService.java:72-81`） | 仅对特殊 id `default-assistant` 映射为非 API/非 system 用户的个人 fork `assistant:<userId>`（首次自动 fork）；其他 id 原样返回 | — |
| 2 | `permissionService.check(callerUserId, "agent", resolvedAgentId)`（`PermissionService.java:35-41`） | 用户配置了非空 `permissions` 白名单且未包含 `("agent", resolvedAgentId)` 时抛 `ForbiddenException` | 403 |
| 3 | `apiUserQuotaService.checkQuota(callerUserId)`（`ApiUserQuotaService.java:23-46`） | 输入或输出日配额耗尽时抛 `QuotaExceededException`（`errorCode = "QUOTA_EXCEEDED"`，`QuotaExceededException.java:17-34`） | 429 |
| 4 | `agentDefinitionStore.get(resolvedAgentId).orElse(null)` | 读取源定义（缺失时 `source = null`，交由下一步拒绝） | — |
| 5 | `AgentDependencyAccessPolicy.executableTopLevelAgent(source, callerUserId)`（`AgentDependencyAccessPolicy.java:106-108,138-150`） | `source == null`、`callerUserId` 空白、`type != AGENT`、或既非 `isOwnedEditable`（owner 且非 `systemDefault`）又无 `hasUsablePublishedConfig`（`status == PUBLISHED` + 已校验 skills + 无未解析 `systemPromptId`）时抛 `IllegalArgumentException("agent is unavailable")` | 500（未映射为 4xx 的运行时异常） |
| 6 | `requireAccessibleEditableSkills(source, definition, callerUserId)`（`AgentRunService.java:223-230`） | 仅当执行 owner live draft（`publishedConfig == null`）且含 `skillIds` 时，调用 `skillService.resolveAccessibleSkills`；存在无权访问的 skill 抛 `ForbiddenException` | 403 |
| 7 | `agentRunner.runAs(definition, input, TriggerType.MANUAL, callerUserId, request.attachments)`（`AgentRunner.java:131-188`） | 若配置了 knowledge（`requireNoKnowledgeForRun`）、skills 校验失败抛异常；若运行队列满抛 `CapacityExceededException`（429） | 429 / 400 / 500 |

   - 对比 `AgentRunService.call`（`AgentRunService.java:137-162`）：前 4 步完全一致，第 5 步调用 `executableTopLevelCallable`（额外放行 `DefinitionType.LLM_CALL`），且对 `LLM_CALL` 直接同步调用 `llmCallExecutor.execute` 并手动记账 `apiUserQuotaService.recordUsage`；对 `AGENT` 发起 `runAs` 后轮询等待最长 `min(RunTimeouts.seconds(definition) + 60, 600)` 秒。
4. **名称归一化、判重与 `getByName` 现状**：
   - `AgentNameKey.normalize`（`core-ai-server/src/main/java/ai/core/server/agent/AgentNameKey.java:6-8`）：`name == null ? "" : name.trim().toLowerCase(Locale.ROOT)`。
   - `AgentDefinitionService.create`（`core-ai-server/src/main/java/ai/core/server/agent/AgentDefinitionService.java:82-92,236-242`）：使用 `directQuery(userId, request.name)`（`scope = DIRECT`、`userId`、`name` 原值精确匹配，区分大小写且不 trim）判重，冲突抛 `RuntimeException("agent name already exists: " + request.name)`；随后把 `AgentNameKey.normalize(entity.name)` 写入 `entity.nameKey`，但判重并未利用 `nameKey`。
   - `AgentUpdateHelper.apply`（`core-ai-server/src/main/java/ai/core/server/agent/AgentUpdateHelper.java:17-21`）与 `AgentDefinitionService.update`（`AgentDefinitionService.java:306-332`）：改名时同步更新 `entity.name` 与 `entity.nameKey`，**未执行任何重名校验**。
   - `AgentDefinitionService.getByName`（`AgentDefinitionService.java:281-287`），对外暴露 `GET /api/agents/name/:name`（`AgentDefinitionWebService.java:63-65`）：仅以 `directQuery(userId, name)` 精确匹配调用者自己的 `DIRECT` agent，不包含他人共享的 `PUBLISHED` agent 与 `systemDefault` agent，找不到抛 `RuntimeException("agent not found, name=" + name)`。
   - `PgAgentDefinitionStore.scopeConditions`（`core-ai-server/src/main/java/ai/core/server/agent/PgAgentDefinitionStore.java:115-148`）：`DIRECT` 仅 `user_id = ?`；`OWNED_OR_SYSTEM` 为 `user_id = ? OR system_default = true`；`OWNED_NO_SYSTEM` 为 `user_id = ? AND system_default IS NOT TRUE`；`SHARED` 为 `user_id <> ? AND system_default IS NOT TRUE AND forked_from IS NULL`；`VISIBLE` 为上述并集。
5. **Hub 侧既有名称解析与模块依赖顺序**：
   - `AgentCatalogService`（`core-ai-server/src/main/java/ai/core/server/agenthub/AgentCatalogService.java:53-143,200-229,286-300`）：维护进程内 `volatile Snapshot`，由 `agent-hub-catalog-sync` 每 30s 刷新一次（`AgentHubModule.java:29`），并在本进程 `AgentDefinitionService` 写路径触发 `invalidate()`（`AgentHubModule.java:25`、`AgentDefinitionService.java:77-80`）。`CatalogAgent.name()`（291-294 行）在 `status == PUBLISHED && publishedName != null` 时返回 `publishedName`，否则返回 `definition.name`；`description()` 同理（296-299 行）。`lookup(userId, name)`（93-100 行）基于缓存快照过滤 `visibleRunnable`（包含 `AGENT` 与 `LLM_CALL`），按 `trim().toLowerCase(Locale.ROOT)` 比较 `CatalogAgent.name()`，**没有 `loadMissing` 回退**（仅 `find(userId, id)` 在 112 行回退直读库）。
   - `AgentHubService`（`core-ai-server/src/main/java/ai/core/server/agenthub/AgentHubService.java:80-122,401-423`）：`lookup` 在 `catalog.lookup` 基础上再过滤 `accessPolicy.canAccess`（底层即 `PermissionService.checkResource`）；`resolveUnique(userId, name)`（100-113 行）在 0 个时抛 404 `NotFoundException`，多个时抛 409 `ConflictException("ambiguous_name: " + ids)`，全仓 grep 核实**当前无任何调用方**。`AgentHubWebServiceImpl`（`AgentHubWebServiceImpl.java:31-78`）方法均标 `@PermissionsRequired(PermissionCodes.CHAT_USE)`，且 `/api/hub` 不在 `SubUserDelegationResolver.DELEGABLE_PREFIXES` 中。
   - **模块加载拓扑**（`core-ai-server/src/main/java/ai/core/server/ServerApp.java:184,216,220`）：`AgentDefinitionModule`（184 行）→ `AgentRunnerModule`（216 行，绑定 `AgentRunService`）→ `AgentHubModule`（220 行，绑定 `AgentCatalogService` 与 `AgentHubService`）。且 `AgentHubService` 注入 `AgentRunService`（`AgentHubService.java:76`）。
6. **`AgentVisibility` 与 `AgentDependencyAccessPolicy` 的差异**：
   - `AgentVisibility.isVisible`（`AgentVisibility.java:21-27`）= 非外人 fork 且（`PUBLISHED` OR `owned` OR `systemDefault`）；`isRunnable`（`29-37`）对 `LLM_CALL` 要求 `hasUsablePublishedLlmCall`，对 `AGENT` 要求 `isOwnedEditable` OR `hasUsablePublishedConfig`。
   - `AgentDependencyAccessPolicy.executableTopLevelAgent`（`106-108,138-150`）仅允许 `DefinitionType.AGENT` 且要求 `isOwnedEditable` OR `hasUsablePublishedConfig`（注意：`executableTopLevel` 本身并未显式检查 `isForeignFork`，依赖上游不传入外人 fork 或外人 fork 虽可能为 `PUBLISHED` 但 `AgentVisibility` 对其隐藏——**需在解析层明确排除外人 fork**）。

### 2.2 展示信息与发布模型的既有事实

1. **领域实体与 API 视图现状**：
   - `AgentDefinition`（`core-ai-server/src/main/java/ai/core/server/domain/AgentDefinition.java:12-100`）含 `name`、`nameKey`、`description`、`publishedName`、`publishedDescription`、`metadataHash`、`definitionRevision`、`qualityReceipt`、`updatedBy` 等字段，**无任何展示名/别名字段**。
   - `AgentDefinitionView`（`core-ai-api/src/main/java/ai/core/api/server/agent/AgentDefinitionView.java:15-154`）、`CreateAgentRequest`（`CreateAgentRequest.java:13-83`）、`UpdateAgentRequest`（`UpdateAgentRequest.java:12-81`）、`AgentHubSummary`（`AgentHubSummary.java:15-54`）、`AgentHubDetail`（`AgentHubDetail.java:13-58`）均无展示名字段。全仓 grep 核实 agent 相关包内 `displayName`/`display_name` 仅出现在 `PersonalAssistantService.displayName(User)` 私有方法，零实体/DTO 字段命中；项目内其他模块存在非唯一展示名先例，如 `GatewayModelConfig.displayName`（`core-ai-server/src/main/java/ai/core/server/domain/GatewayModelConfig.java:11`）。
2. **发布快照、漂移检测与质量哈希**：
   - `PublishCandidateBuilder.build`（`core-ai-server/src/main/java/ai/core/server/quality/PublishCandidateBuilder.java:30-57`）构造 `PublishCandidate`（`PublishCandidate.java:14-25`），读取 `entity.name`、`entity.description`，调用 `QualityHashes.metadataHash(entity.name, entity.description)`（`QualityHashes.java:25-27`，格式 `"sha256:" + sha256Hex("name=" + ... + "\ndescription=" + ...)`）。
   - `AgentPublishService.applyPublish`（`core-ai-server/src/main/java/ai/core/server/agent/AgentPublishService.java:49-61`）将 `candidate.name()`、`candidate.description()`、`candidate.metadataHash()` 写入 `publishedName`、`publishedDescription`、`metadataHash`，并将 `receipt.definitionRevision = candidate.definitionRevision() + 1`、`receipt.metadataHash = candidate.metadataHash()` 写入 `qualityReceipt`。
   - `AgentPublishDrift`（`core-ai-server/src/main/java/ai/core/server/agent/AgentPublishDrift.java:22-67`）：`hasUnpublishedChanges` 仅判断 `entity.definitionRevision > receipt.definitionRevision`；`changedFields` 在 `entity.publishedName != null` 时对比 `name`、在 `entity.publishedDescription != null` 时对比 `description` 及其他配置字段，驱动 `AgentDefinitionView.unpublishedFields`（`AgentDefinitionService.java:397-399`）。
   - `PublishQualityGateService.findExisting`（`PublishQualityGateService.java:95-98`）用 `executionCandidateHash` + `metadataHash` 校验幂等重试冲突；`WorkflowAgentSnapshotService.verifyPublishedReceipt`（`WorkflowAgentSnapshotService.java:111-126`）在捕获工作流节点快照时，用 `QualityHashes.metadataHash(publishedName ?: name, publishedDescription ?: description)` 核验 `receipt.metadataHash`（不匹配时记录 warn 日志，不阻断）。
3. **存储结构与迁移现状**：
   - `app.agents` 表（`core-ai-server-db-migration/src/main/resources/db/migration/V16__agents.sql:1-24`）采用「热点列 + `data JSONB NOT NULL` 文档列」混合模式。顶层列为 `id, user_id, name, name_key, type, status, system_default, forked_from, has_published_config, created_at, updated_at, data`；`publishedName`、`description`、`publishedDescription` 等均存于 `data` JSONB 中，无独立物理列。
   - `V16__agents.sql:17-24` 建有普通索引 `agents_user_name_idx (user_id, name)`、`agents_user_name_key_idx (user_id, name_key)`、`agents_user_type_name_key_idx (user_id, type, name_key, id)`、`agents_status_type_name_key_idx (status, type, name_key, id)` 等，**均非唯一索引**。
   - 核对 `core-ai-server-db-migration/src/main/resources/db/migration/` 目录，当前最新迁移文件为 `V74__agent_evaluation_multi_turn.sql`。
4. **核心读路径与轻量投影**：
   - `AgentViewHelper`（`core-ai-server/src/main/java/ai/core/server/agent/AgentViewHelper.java:39-49,79-116,159-167`）：`buildDetailedView` 覆写 `view.name = entity.name`、`view.description = entity.description`（编辑态实时值）并填充 `createdBy`/`updatedBy`；`buildView` / `buildListView` 通过 `catalogName` / `catalogDescription` 在 `PUBLISHED` 且已发布字段非空时优先返回 `publishedName` / `publishedDescription`。
   - `PgAgentDefinitionStore.SELECT_SUMMARY`（`PgAgentDefinitionStore.java:28-32,40-59,74-82`）通过 `data ->> ?` 参数化抽取 `publishedName`、`description`、`publishedDescription`、`model`、`definitionRevision` 等映射到 `PgAgentSummaryRow`（`PgAgentSummaryRow.java:8-44`），供 `AgentListHelper.toSummaryView` / `toPickerView` 使用（`AgentListHelper.java:36-53`）。
   - `AgentListHelper.searchAgents`（`AgentListHelper.java:152-162`）在 Java 侧大小写不敏感匹配 `agent.name` 与 `agent.description`；`AgentCatalogService.score`（`AgentCatalogService.java:171-182`）用 `ToolSearchScorer` 对 `agent.name()`、`agent.description()` 打分并叠加 `skillNames` 命中分（`SKILL_NAME_HIT_SCORE = 5`）。

### 2.3 核对源码发现的需求外既有不一致与风险

以下为本次核查发现的既有实现缺陷或不一致，供评审同步关注：

| 编号 | 位置 | 现状问题 | 对本次设计的影响与处理 |
| --- | --- | --- | --- |
| F1 | `AgentHubService.java:410-411` vs `AgentCatalogService.java:291-299` | `AgentCatalogService.CatalogAgent.name()/description()` 在 `PUBLISHED` 时优先取 `publishedName`/`publishedDescription`（用于搜索与 lookup 匹配），但 `AgentHubService.summary(...)` 却直接填了草稿实时值 `definition.name` / `definition.description` | 已发布 agent 草稿改名未发布时，Hub 按已发布名命中但响应体展示草稿名。本次新增 `display_name` 时建议让 `AgentHubService.summary` 统一消费 `CatalogAgent` 的展示方法（同时可顺带修复 `name`/`description` 口径，见 §4.3） |
| F2 | `AgentDefinitionService.java:306-332` & `AgentUpdateHelper.java:18-21` | `update` 改名时无重名校验，同一 owner 可轻易改出完全同名的多个 agent；publish（`AgentPublishService.java:53`）也不查重 | 直接破坏「name → agent」唯一前提，纳入本次全局唯一治理（§3.4 / D15） |
| F3 | `AgentDefinitionService.java:83-86,281-287` | `create` 判重使用原值 `name` 精确匹配（未用 `name_key`）、限定同 owner（`directQuery` 带 `user_id`），且重名/未找到均抛裸 `RuntimeException`（HTTP 500） | `create` 判重升级为全局 `name_key` + 已发布名 + 409 `ConflictException` 并写明兼容性变化（§3.4 / §5.1）；`getByName` 保持接口兼容不扩大范围 |
| F4 | `AgentDependencyAccessPolicy.java:138-150` | `executableTopLevel` 未检查外人 personal assistant fork（若外人 fork 处于 `PUBLISHED` 且调用方拿到 id，仅依赖外层白名单/隐藏阻断） | 按 name 解析层必须显式排除外人 fork（`forkedFrom != null && !callerUserId.equals(userId)`），不依赖下层隐式兜底 |
| F5 | `AgentDefinitionQuery.java:33` & `PgAgentDefinitionStore.java:71-104` | `AgentDefinitionQuery.excludeSystemPrompt` 字段已声明并由 `AgentCatalogService.loadSnapshot:216` 设为 `true`，但 `PgAgentDefinitionStore.find` 未消费该标志 | 与本次需求无直接冲突，记录备忘 |
| F6 | `AgentDependencyAccessPolicy.java:180-182` | `executableTopLevelAgent` 校验失败抛 `IllegalArgumentException("agent is unavailable")`，未映射为 4xx 状态码 | 按 name 解析层在进入 `trigger` 前就已过滤不可执行候选并统一返回 404/409，大幅减少外部调用方遇到 500 的概率 |

---

## 3. 建议方案一：按名称触发 Agent Run

### 3.1 API 形状选型与权限/委派策略

#### 3.1.1 候选方案对比（含零后端改动基线）

| 方案 | 接口形态 | 优点 | 缺点 / 风险 | 结论 |
| --- | --- | --- | --- | --- |
| **方案 0（最便宜：零后端改动）** | 业务方先调 `GET /api/agents/name/:name` 或 `GET /api/hub/agents/lookup?name=...` 拿 id，再调 `POST /api/runs/agent/:agentId/trigger` | 零后端开发成本 | 1) 多一次网络 RTT，正是用户明确要消除的痛点；2) `/api/agents/name/:name` 只查调用者自己的 `DIRECT` agent，查不到共享已发布 agent，且未找到返 500；3) `/api/hub/agents/lookup` 走 30s 缓存、不支持 `X-Subuser-Id` 委派、且需 `chat.use` 权限 | **放弃** |
| **方案 A（路径参数路由）** | `POST /api/runs/agent/by-name/:name/trigger` 或 `/api/runs/agent/name/:name/trigger`；请求体复用 `TriggerRunRequest` | 与 `GET /api/agents/name/:name` 风格接近，无需新请求 DTO | **致命风险**：`CreateAgentRequest.name` 仅标 `@NotNull`，无字符集与长度约束，实际名称可含 `/`、`%`、空格、中文、emoji、超长文本。含 `/` 时即使前端编码为 `%2F`，Nginx/Ingress/Undertow 常直接 400/404 或提前解码破坏路由匹配；含 `%`/特殊字符易触发双重解码与 URL 长度上限 | **放弃** |
| **方案 B（固定路径 + Body 传 `name`）** | `POST /api/runs/agent/trigger-by-name`（`202 ACCEPTED`）；请求体新增 `TriggerRunByNameRequest`（`name` + `input` + `attachments`）；响应复用 `TriggerRunResponse` | 1) 彻底规避 `%2F`/空格/中文/emoji/超长名的 URL 路由与网关编码风险；2) 4 段路径与 5 段的 `/api/runs/agent/:agentId/trigger` 零路由冲突，不占用 `:agentId` 命名空间；3) 位于 `/api/runs/` 前缀下，自动继承 `X-Subuser-Id` 委派；4) 响应与状态码完全对齐按 id 触发 | 需在 `core-ai-api` 新增 1 个轻量请求 DTO（3 个字段） | **推荐（D1）** |
| **方案 C（复用 `:agentId` 兼容 name）** | 改造 `POST /api/runs/agent/:agentId/trigger`，id 查不到时回退按 name 查 | 无新路由 | 1) 与 `default-assistant`、legacy 24-hex id、`builtin-*` 等字符串 id 存在命名空间碰撞风险；2) 仍受路径参数 `%2F`/中文编码限制；3) 模糊了「按 id 强寻址」与「按名解析」的错误语义（403 vs 404 vs 409） | **放弃** |

> 备选固定路径对比：`POST /api/runs/agent/by-name/trigger` 为 5 段路径，与 `POST /api/runs/agent/:agentId/trigger` 段数相同（依赖路由器字面量优先于 `:agentId`）；`POST /api/runs/agent/trigger-by-name` 为 4 段路径，结构上完全正交、无任何路由优先级耦合，故推荐后者。

#### 3.1.2 接口契约定义

在 `core-ai-api/src/main/java/ai/core/api/server/AgentRunWebService.java` 新增方法：

```java
@POST
@Path("/api/runs/agent/trigger-by-name")
@ResponseStatus(HTTPStatus.ACCEPTED)
TriggerRunResponse triggerByName(TriggerRunByNameRequest request);
```

新增请求 DTO `core-ai-api/src/main/java/ai/core/api/server/run/TriggerRunByNameRequest.java`：

```java
public class TriggerRunByNameRequest {
    @NotNull
    @NotBlank
    @Property(name = "name")
    public String name;

    @Property(name = "input")
    public String input;

    @Property(name = "attachments")
    public List<LLMCallRequest.Attachment> attachments;
}
```

- **响应**：完全复用 `TriggerRunResponse`（`run_id`、`status = "PENDING"`），HTTP 状态码 `202 ACCEPTED`。
- **请求/响应示例**：

```http
POST /api/runs/agent/trigger-by-name
Authorization: Bearer cmk_xxxx
X-Subuser-Id: usr_sub_001
Content-Type: application/json

{
  "name": "order-assistant",
  "input": "查询订单 SO-20260804-001 的状态",
  "attachments": []
}
```

```json
202 Accepted
{
  "run_id": "run_01J...",
  "status": "PENDING"
}
```

#### 3.1.3 权限码、`X-Subuser-Id` 委派与同步 `call` 范围

- **权限码（D2）**：继承 `AgentRunWebServiceImpl` 类级 `@PermissionsRequired(PermissionCodes.AGENT_VIEW)`，不新增权限码。内部用户需拥有 `agent.view`（或由 `agent.manage` 蕴含）；API 用户豁免动作级 RBAC，继续受资源白名单（`PermissionService.RESOURCE_TYPE_AGENT`）与日配额管控。
- **`X-Subuser-Id` 委派（D2）**：路径 `/api/runs/agent/trigger-by-name` 命中 `SubUserDelegationResolver.DELEGABLE_PREFIXES`（`"/api/runs"`，`SubUserDelegationResolver.java:33`），无需改动 `AuthInterceptor` 或 `SubUserDelegationResolver`。委派生效后，`AuthContext.userId(webContext)` 为目标子用户 id，名称解析候选过滤、白名单校验、配额检查、Run 归属与 Trace 归属全部以该子用户身份执行。
- **同步 `POST /api/agents/:id/call` 按 name 版本（D3）**：**本次不纳入（No）**。理由：
  1. 原始需求明确限定为 `trigger agent run`；
  2. 同步 `call` 同时覆盖 `AGENT` 与 `LLM_CALL`（`executableTopLevelCallable`），且受代理网关 60s 超时制约，官方接入指南（`docs/cn/api-user-integration-guide.md:368`）已建议业务长任务采用异步 `trigger`；
  3. 本次抽取的共享名称解析服务将作为独立组件，后续若需按 name 同步调用，仅需传入 `allowLlmCall = true` 即可零重复扩展。

### 3.2 名称解析语义与共享解析服务选型

#### 3.2.1 选型：新增直读 DB 的 `AgentNameResolutionService`，不复用 Hub Catalog（D4）

| 维度 | 复用 `AgentHubService.resolveUnique` / `AgentCatalogService.lookup` | 新增 `AgentNameResolutionService`（直读 `AgentDefinitionStore`） |
| --- | --- | --- |
| **模块依赖拓扑** | **不可行（循环依赖）**：`AgentRunnerModule`（`ServerApp.java:216`）早于 `AgentHubModule`（`220`）加载，且 `AgentHubService` 注入 `AgentRunService`，core-ng 立即解析 `@Inject` 会启动失败 | **干净无环**：绑定在 `AgentDefinitionModule`（`ServerApp.java:184`），早于 `AgentRunnerModule` 与 `AgentHubModule` |
| **跨 Pod 强一致性** | **不满足**：`AgentCatalogService` 内存快照每 30s 同步，写失效仅触发当前 Pod；`lookup` 无 `loadMissing` 回退，刚 create/rename/publish 的 agent 在另一 Pod 上最长 30s 无法触发或命中旧名 | **强一致**：直读 PostgreSQL `app.agents`，创建/改名/发布后跨 Pod 立即可触发 |
| **候选集与执行门槛对齐** | 混入 `LLM_CALL`，可能解析出一个无法被 `trigger` 执行的 `LLM_CALL` 并在后续报错 | 精确按 `DefinitionType.AGENT` 与 `executableTopLevelAgent` 条件筛选 |

#### 3.2.2 匹配规则、候选集与歧义收敛语义（D5）

> **前提更新（D15，2026-12-17 用户拍板）**：`name` 已升级为全局唯一身份（规则见 §3.4），正常写入路径下本节的候选集至多命中 1 条。下面的 409 歧义分支仅作为**历史遗留重名、并发写入绕过应用层校验、或个人助手 fork 同名**等残余情形的 fail-closed 兜底保留；候选过滤顺序（防枚举、白名单收敛）依然适用。

1. **名称归一化**：
   - 先验非空：`request.name == null || request.name.isBlank()` → `400 BadRequestException("agent name is required", "INVALID_AGENT_NAME")`（DTO `@NotBlank` 与服务层双重守卫）。
   - 归一化复用 `AgentNameKey.normalize(name)`（`name.trim().toLowerCase(Locale.ROOT)`）。不做去标点、繁简转换或 Unicode NFKC 变形，与 `app.agents.name_key` 及现有导入/Hub 语义保持完全一致。
2. **匹配对象与草稿/发布分叉处理**：
   - **仅匹配规范名，绝不匹配 `display_name`**（展示名不唯一且随时可变，不得用于寻址）。
   - **按调用者执行视角决定生效规范名**，避免「已发布 Agent 草稿改名但未发布」导致的分叉错误：
     - 当调用者满足 `AgentDependencyAccessPolicy.isOwnedEditable(def, callerUserId)`（即该 agent 的 owner 且非 `systemDefault`）：运行的是 live draft，生效规范名为 `def.name`，匹配条件 `AgentNameKey.normalize(def.name).equals(targetKey)`。
     - 否则（非 owner 调用他人已发布 agent，或调用 `systemDefault`）：运行的是 published snapshot，生效规范名为 `effectiveName = def.publishedName != null ? def.publishedName : def.name`，匹配条件 `AgentNameKey.normalize(effectiveName).equals(targetKey)`。
   - **存储层查询**：在 `AgentDefinitionStore` 新增定向查询方法 `List<AgentDefinition> findByCanonicalNameKey(String nameKey, DefinitionType type)`，SQL 为：
     ```sql
     SELECT ... FROM app.agents
     WHERE type = ?
       AND (
         name_key = ?
         OR (status = 'PUBLISHED' AND has_published_config = true
             AND lower(btrim(data ->> ?)) = ?)
       )
     ORDER BY id ASC
     ```
     其中 JSON 键 `"publishedName"` 按 core-ng 约定以 `?` 参数绑定（避免 SQL 字面量引号被框架拦截）。这样既命中 `name_key` 现有索引，又不遗漏草稿改名后 `publishedName != name` 的已发布记录。
3. **候选集过滤与防枚举顺序（伪步骤）**：

```text
输入: rawName, callerUserId
步骤 1 [入参校验]:
  若 rawName == null || rawName.isBlank():
    抛出 400 BadRequestException("agent name is required", "INVALID_AGENT_NAME")
  targetKey = AgentNameKey.normalize(rawName)

步骤 2 [拉取候选]:
  rows = agentDefinitionStore.findByCanonicalNameKey(targetKey, DefinitionType.AGENT)

步骤 3 [逐条过滤，按严格顺序]:
  candidates = []
  遍历 def in rows:
    a) 排除外人个人助手 fork:
       若 def.forkedFrom != null && !callerUserId.equals(def.userId): continue
    b) 排除“已被当前用户的个人助手 fork 替代的模板”冗余命中:
       若 PersonalAssistantService.isForkableTemplate(def.id)
          && personalAssistantService.findPersonalAssistant(callerUserId) != null:
          continue   // 防止模板改名后与个人 fork 产生重复候选
    c) 可执行门槛对齐 (与 executableTopLevelAgent 完全一致):
       ownedEditable = AgentDependencyAccessPolicy.isOwnedEditable(def, callerUserId)
       若 !ownedEditable && !AgentDependencyAccessPolicy.hasUsablePublishedConfig(def):
          continue
    d) 按调用者视角二次校验生效规范名:
       effectiveName = ownedEditable
           ? def.name
           : (def.publishedName != null ? def.publishedName : def.name)
       若 !targetKey.equals(AgentNameKey.normalize(effectiveName)):
          continue
    e) 资源白名单过滤（防枚举 + API user 跨业务同名自动收敛）:
       若 !permissionService.checkResource(callerUserId, RESOURCE_TYPE_AGENT, def.id):
          continue
    candidates.add(def)

步骤 4 [唯一性判定]:
  若 candidates.size() == 0:
    抛出 404 NotFoundException("agent not found, name=" + rawName.trim(), "AGENT_NOT_FOUND")
  若 candidates.size() > 1:
    ids = candidates.stream().map(d -> d.id).sorted().toList()
    抛出 409 ConflictException("ambiguous agent name: " + rawName.trim() + ", candidates=" + ids,
                               "AMBIGUOUS_AGENT_NAME")
  返回 candidates.get(0).id
```

4. **关键边界场景与 HTTP 状态码矩阵**：

| 场景 | 解析后 `candidates` | 返回 HTTP 状态与错误码 | 安全性/正确性说明 |
| --- | --- | --- | --- |
| `name` 为 `null` / 空串 / 纯空白 | 未查库 | `400` (`INVALID_AGENT_NAME`) | DTO 校验 + 服务层校验 |
| 系统中不存在该名称 | 0 | `404` (`AGENT_NOT_FOUND`) | 明确资源不存在 |
| 仅存在同名 `LLM_CALL` | 0 | `404` (`AGENT_NOT_FOUND`) | `trigger` 不支持 `LLM_CALL` |
| 存在同名他人未发布草稿 / 不可用快照 / 外人 fork | 0 | `404` (`AGENT_NOT_FOUND`) | 不返回 403，防止枚举他人私有 Agent |
| 存在 1 个或多个同名 Agent，但调用者（API user）白名单均未授权 | 0 | `404` (`AGENT_NOT_FOUND`) | 不泄漏未授权 Agent 的存在性与 id |
| 存在多个同名 Agent（仅历史遗留重名/并发绕过），但调用者白名单仅授权其中 1 个 | 1 | `202`（正常触发） | 通过白名单自然收敛 |
| 存在多个同名 Agent（仅历史遗留重名/并发绕过/个人 fork 同名），且调用者对 ≥ 2 个均有权访问（如非受限用户或多个均在白名单内） | ≥ 2 | `409` (`AMBIGUOUS_AGENT_NAME`) | 响应消息仅列出调用者有权访问的候选 id，不静默猜测，避免误触发 |
| 解析唯一命中，但调用者配额耗尽 | 1 | `429` (`QUOTA_EXCEEDED`) | 由复用的 `AgentRunService.trigger` 拦截 |
| 解析唯一命中（owner live draft），但引用了不可访问的 skill | 1 | `403` | 由 `requireAccessibleEditableSkills` 拦截 |
| 解析唯一命中，但运行队列已满 | 1 | `429` (`CapacityExceededException`) | 由 `AgentRunner.rejectWhenRunQueueFull` 拦截 |

- **关于 `default-assistant` 特殊 id 的隔离**：`default-assistant` 是模板记录的 `id` 而非默认寻址名；按 name 触发不会把入参 `name` 当 id 送进 `PersonalAssistantService.resolve`。仅当某条记录的规范名真的匹配 `rawName` 且解析出的 `id` 恰为 `default-assistant` 时，后续委托给 `AgentRunService.trigger` 才会触发正常的 `personalAssistantService.resolve`；并且步骤 3(b) 保证了已拥有个人 fork 的用户不会因模板与个人 fork 同名而误触 409。

### 3.3 复用触发链与审计可观测性（D6）

1. **复用方式**：`AgentRunService` 新增方法：
   ```java
   public TriggerRunResponse triggerByName(TriggerRunByNameRequest request, String callerUserId)
   ```
   内部步骤：
   - 调用 `agentNameResolutionService.resolveUniqueForTrigger(request.name, callerUserId)` 得到唯一 `resolvedAgentId`；
   - 将解析结果写入 `ActionLogContext.put("agent_id", resolvedAgentId)`；
   - 构造内部 `TriggerRunRequest`（透传 `input`、`attachments`），直接调用既有 `trigger(resolvedAgentId, triggerRequest, callerUserId)`；
   - 将 `response.runId` 写入 `ActionLogContext.put("run_id", response.runId)` 后返回。
2. **校验完整性保证**：`trigger(resolvedAgentId, ...)` 内部的全部 7 步（`personalAssistantService.resolve` → `permissionService.check` → `apiUserQuotaService.checkQuota` → `agentDefinitionStore.get` → `executableTopLevelAgent` → `requireAccessibleEditableSkills` → `agentRunner.runAs`）100% 复用，无任何遗漏或重复实现。`TriggerType.MANUAL` 保持不变。
3. **ActionLogContext 与 Run/Trace 记录约定**：
   - `AgentRunWebServiceImpl.triggerByName` 入口先写：`user_id`、`requested_agent_name`（入参 `request.name`）。
   - 解析成功后在 `AgentRunService.triggerByName` 补写：`agent_id`（解析后的真实 `resolvedAgentId`）、`run_id`。
   - 解析失败（400/404/409）时，ActionLog 保留 `user_id`、`requested_agent_name` 与异常 `errorCode`，不写伪造的 `agent_id`。
   - `AgentRun` 持久化表与 OpenTelemetry span 的 `gen_ai.agent.id` / `gen_ai.agent.name` 均写入解析后的 `definition.id` / `definition.name`，不把 `requested_agent_name` 写入 `app.agent_runs`（避免无谓表结构变更）。

### 3.4 名称全局唯一性治理（D15；取代原 D7 的 per-owner 增量方案）

**决策**：2026-12-17 用户拍板方案 A——`name` 从「per-owner 判重（现状还有漏洞）」升级为**平台级全局唯一身份**，`display_name` 承担跨业务重复展示。采用**草稿阶段即全局判重**：`create` / `update` / `publish` 都校验，而不是只在 publish 时校验（否则「我的草稿名 = 别人已发布名」仍会留到触发期才 409，唯一性前提没有恢复）。

#### 3.4.1 唯一性规则

1. **名字空间与约束对象**：`app.agents` 中所有 **`forked_from IS NULL` 的记录**（`AGENT` 与 `LLM_CALL` 共用同一名字空间）。原因是 `AgentCatalogService.visibleRunnable` 与 `/api/hub/agents/lookup` 本就同时返回两类定义；若只约束 `AGENT`，`AGENT` 与 `LLM_CALL` 跨 owner 同名仍会破坏 lookup / CLI 按名寻址。`system` 的内置 Agent（`project-attributor`、`project-report-renderer` 等）与 `systemDefault` 记录同样占名。
2. **占用的名字（reserved key）**：对每条非 fork 记录 R：
   - **草稿名**：`AgentNameKey.normalize(R.name)`（落库列 `name_key`），创建/改名即刻占用；
   - **已发布名**：`R.status == PUBLISHED && R.publishedName != null` 时，`AgentNameKey.normalize(R.publishedName)` 同样占用。已发布 Agent 草稿改名后，**旧名仍被它自己的 `publishedName` 占用，直到 publish 新名成功才释放**。
3. **冲突判定**：写入或发布的目标 key 命中任何其他记录（`id <> self`）的任一 reserved key 即冲突，抛 `ConflictException("agent name is already in use: " + name, "AGENT_NAME_CONFLICT")`（HTTP 409）。冲突消息**不返回占用者 id / owner / type**，避免跨租户枚举私有记录或 fork；与版本 CAS 冲突（`AgentDefinitionService.java:311,325` 的既有文案）通过 `errorCode` 区分。
4. **个人助手 fork（例外，不占用全局名）**：`forked_from != null` 的记录是私有副本，不参与全局保留名占用，不同用户的 fork 可以同名（都按 `<displayName>'s Assistant` 生成）；但 fork 命名 `PersonalAssistantService.assistantName` / `nameExists` 的判重范围要从「仅同 owner」扩为「全局非 fork 记录 + 本人记录」，避免新 fork 与已存在的全局名撞名导致所有者按名触发 409。非 fork 写入的冲突检查**覆盖所有记录（含 fork）**，保证新建非 fork 名不会撞上任何人的私有 fork 名；命中时只返回通用 409 文案，不泄露 fork 存在性。
5. **其余写入口**：`AgentBuilderTools` seed 升级与 `ProjectAnalysisService.resetBuiltinAgents` 只更新既有 id、不改 `name`，无需额外检查；未来新增写入口必须复用同一检查。

#### 3.4.2 各写入路径改造

| 路径 | 现状（源码位置） | 本次改造 |
| --- | --- | --- |
| 创建 Agent | `AgentDefinitionService.create:82-125` + `directQuery:236-242`：同 owner 原值 `name` 精确判重，抛裸 `RuntimeException`（500） | `name` 空白 → 400 `INVALID_AGENT_NAME`；`nameKey = AgentNameKey.normalize(name)`；调用统一全局冲突检查（无自身可排除）命中 → 409 `AGENT_NAME_CONFLICT`；兼容性变化见 §5.1 |
| 更新 / 改名 | `AgentDefinitionService.update:306-332` + `AgentUpdateHelper.apply:18-21`：改名完全不判重 | 仅当 `request.name != null` 且新 `nameKey` ≠ 当前 `entity.nameKey` 时做全局冲突检查（排除自身 id）；空白 → 400，冲突 → 409。**key 未变时跳过检查**：既兼容前端回传同名，也避免历史重名记录连改 `description` 都被 409 锁死 |
| 发布 | `AgentPublishService.publish:30-62`，`applyPublish:53` 只写 `publishedName`，不查重 | 对 `entity.name` 的归一化 key 做全局冲突检查（排除自身 id，fork 跳过）后再 evaluate / 发布；覆盖历史重复与并发绕过，并保证新发布名不会抢占别人的占用名；发布成功后 `publishedName` 成为新的占用名、旧发布名释放 |
| 导入 | `AgentPortService.uniqueName:243-256` + `importAgent:118-120`：同 owner 原值 `name` 判重追加 ` (N)` | `uniqueName` 改调全局冲突检查，按全局占用名追加 ` (N)`；`create` 仍会复检兜底 |
| 个人助手 fork | `PersonalAssistantService.assistantName/nameExists:291-306`：同 owner 原值判重 | `nameExists` 改查「全局非 fork + 本人记录」；fork 本身（`forkedFrom != null`）不占全局名、写入不做全局检查 |
| 对比采纳 | `ComparisonAdoptionService.applyConfigAndPublish:65-88`：不改 `name`，`replace` 后调 `agentDefinitionService.publish` | 自动经过 publish 检查，无额外改动 |
| 清理旧 owner 判重 | `AgentPortService`、`AgentDefinitionService.create` 原 `directQuery` 判重 | 统一收敛到新的全局冲突检查，避免两套口径 |

#### 3.4.3 存储层查询与归一化边界

- `AgentDefinitionStore` 新增冲突查询（可返回轻量投影，方法名如 `findNameConflicts(String nameKey, String excludeId, boolean includeForks, String ownerUserId)`）；SQL 中 JSON key `publishedName` 按 core-ng 约定参数绑定：

```sql
SELECT id, user_id, name, name_key, type, status, data ->> ? AS published_name
FROM app.agents
WHERE id <> ?
  AND (
    name_key = ?
    OR lower(btrim(name)) = ?
    OR (status = 'PUBLISHED' AND data ->> ? IS NOT NULL
        AND lower(btrim(data ->> ?)) = ?)
  )
ORDER BY id ASC
```

- SQL 只是粗筛：`lower(btrim())` 与 Java `AgentNameKey.normalize` 对非常规空白 / collation 并非严格等价（见 R5），`OR lower(btrim(name))` 兜底历史 `name_key` 为空的行；取回候选后在 Java 侧用 `AgentNameKey.normalize` 对 `name` / `publishedName` 复核。封装为无状态工具（如 `AgentNameUniqueness`，入参 `AgentDefinitionStore`）供上述写入口复用；fork 命名检查追加 `(forked_from IS NULL OR user_id = ?)`，非 fork 检查不加该条件（覆盖 fork）。
- **不建 DB 唯一索引**（沿用 D13「本次无 Flyway 迁移」）：唯一性跨 `name_key` 列与 JSONB 内 `publishedName` 两个键，单个唯一索引无法覆盖，且存量重复会让建索引失败；应用层 409 + 触发期 409 fail-closed，后续数据清洗后再评估物理列 / 触发器 / 表达式索引。并发窗口见 §5.3。
- **存量历史重名不自动清洗**：上线前先执行 §5.5 的只读查询评估；若存在重复，相关记录在**改名（目标 key 仍被其他记录占用）**或**重新 publish（当前 key 与其他记录冲突）**时会收到 409，需要管理员查清后改名到未被占用的 key；不改 name 的普通编辑不受影响（见上表 update 行）。

### 3.5 接口、文档与 `core-ng` 约束检查点

- **`core-ai-api` 变更**：新增 `TriggerRunByNameRequest`，`AgentRunWebService` 新增 `triggerByName` 方法。所有字段均为具体类型（`String`、`List<LLMCallRequest.Attachment>`），无 `Object` 或 `Map<String, Object>`，符合 core-ng `ClassValidator` 约束。
- **服务绑定顺序检查**：
  - `AgentNameResolutionService` 绑定于 `AgentDefinitionModule`（`ServerApp.java:184`），紧跟 `AgentCallAccessPolicy` 之后（依赖 `AgentDefinitionStore`、`PermissionService`、`PersonalAssistantService`，均已在其之前绑定）。
  - `AgentRunnerModule`（`ServerApp.java:216`）中的 `AgentRunService` 注入 `AgentNameResolutionService`，依赖方向单向无环。
  - 全局唯一性检查工具 `AgentNameUniqueness` 建议做成**无状态静态工具**（入参 `AgentDefinitionStore`），这样 `PersonalAssistantService`（`AgentDefinitionModule.java:25` 首个绑定）与 `AgentPublishService` 无需调整绑定顺序；若做成 `@Inject` 服务，则必须绑定在 `PersonalAssistantService` 之前。
- **外部接入文档更新**：在 `docs/cn/api-user-integration-guide.md` 第 4.2 节（`370-388` 行）补充 `POST /api/runs/agent/trigger-by-name` 的请求/响应示例、名称匹配规则（大小写/首尾空格不敏感、只认规范名不认展示名、白名单收敛）、以及 404/409 错误处理建议。
- **CLI 影响**：`core-ai-cli` 当前通过 `/api/hub/agents/*`（`AgentHubClient` + `AgentNameResolver`）工作，不调用 `/api/runs/agent/*`，本次无需改动。

---

## 4. 建议方案二：展示信息分离（`display_name`）

### 4.1 方案选型与字段语义（含零后端改动基线）

#### 4.1.1 候选方案对比

| 方案 | 做法 | 优点 | 缺点 / 风险 | 结论 |
| --- | --- | --- | --- | --- |
| **方案 0a（最便宜：零后端改动，前端自维护映射）** | 各业务前端按 `agent.id -> 显示名` 自行维护映射配置 | 零后端开发与维护成本 | 违背用户「前端直连 `core-ai-server` 展示 agent 卡」架构前提；多端配置分散、改展示名需跨业务发布、无法在平台控制台统一管理 | **放弃** |
| **方案 0b（最便宜：零后端改动，复用 `description` 或 `publishedName`）** | 把卡片标题塞进 `description`，或直接展示 `publishedName` | 零字段新增 | `description` 兼作卡片副标题与 LLM 工具描述，不适合作标题；`publishedName` 绑定唯一规范名 `name`，一旦为展示改 `name` 并发布就会破坏外部按 `name` 触发 | **放弃** |
| **方案 1（可寻址第二 key `alias`）** | 新增 `alias` 字段并支持按 `alias` 查找/触发 | 似乎同时满足展示和寻址 | 展示名天然要求允许跨业务重复，一旦允许寻址就会重新把展示层与标识层耦合，产生大量 409 歧义，违背「展示与寻址分离」的本质 | **放弃** |
| **方案 2（纯展示字段 `display_name`）** | 新增可选、非唯一、纯展示的 `display_name` 字段，不参与寻址/权限/唯一性 | 1) 彻底解耦「唯一规范标识 `name`」与「自由展示文案 `display_name`」；2) 允许多个 Agent 共用相同展示名；3) 零破坏存量契约 | 需同步补齐编辑、发布快照（若选方案 B）、列表/Hub 读路径与前端表单 | **推荐（D8）** |

#### 4.1.2 字段命名、校验与返回语义（D8）

- **字段命名**：
  - 领域模型与 Java DTO 字段：`displayName`（若采用发布快照方案，配套 `publishedDisplayName`）。
  - JSON 序列化名（`core-ai-api`）：`@Property(name = "display_name")`（配套 `@Property(name = "published_display_name")`）。遵循 `core-ai-api` agent/agenthub 包全量 snake_case 惯例，参考项目内 `GatewayModelConfig.displayName` 等既有命名。
- **语义边界**：
  - **可选（nullable）**、**不唯一（无索引、无判重）**、**纯展示用途**。
  - **绝不参与**：按 name 触发解析、`/api/agents/name/:name`、`/api/hub/agents/lookup`、资源权限白名单、子 Agent 导入引用解析、A2A 协议标识、Trace 聚合标识。
- **归一化与校验规则**（封装为共享工具如 `AgentDisplayName.normalizeAndValidate(String raw)`）：
  1. `raw == null` → 返回 `null`（在 `update` 中语义为「未传该字段，保持原值不变」）。
  2. `trimmed = raw.trim()`；若 `trimmed.isEmpty()` → 返回 `null`（在 `update` 中传 `""` 或纯空白即**清空**已设置的 `display_name`，与 `AgentUpdateHelper.java:24,26` 对 `systemPromptId`/`multiModalModel` 的清空约定一致）。
  3. 长度上限：`trimmed.length() > 128`（按 UTF-16 code units 或 code points 校验，建议按 `codePointCount` 或 `length() <= 128`）→ 抛 `400 BadRequestException("display_name must not exceed 128 characters", "INVALID_DISPLAY_NAME")`。
  4. 字符集：允许中文、英文、数字、空格、标点与 emoji；**禁止 ASCII 控制字符**（`[\u0000-\u001F\u007F]`，含 `\r`、`\n`、`\t`），命中则抛 `400 BadRequestException("display_name must not contain control characters", "INVALID_DISPLAY_NAME")`。
- **后端返回原始可空值 vs 已回退值**：
  - **推荐：后端返回可空的原始 `display_name`，同时保持 `name` 始终为规范名；消费端按 `agent.display_name || agent.name` 回退。**
  - 理由：
    1. 保持 `name` 字段始终代表规范标识名，零破坏所有把 `name` 用作触发参数、导出文件名、日志键值的既有客户端；
    2. 后端不把 `name` 自动回填进 `display_name`，使编辑器能够准确区分「未设置展示名（留空，跟随 `name` 变化）」与「显式设置了与 `name` 同文本的展示名」；
    3. 直连前端只需一行 `const title = agent.display_name || agent.name`，清晰且无歧义。

### 4.2 除 `name` 外其他展示字段评估（D9）

| 候选字段 | 现状能力 | 评估分析 | 结论 |
| --- | --- | --- | --- |
| **`display_description`**（展示简介） | 现有 `description` 已是非唯一自由文本，可自由重复 | **双重职责权衡**：`description` 目前既用于卡片副标题与搜索（`AgentList.tsx:462`、`AgentCatalogService.score:172`），又注入给 LLM 作为子 Agent 工具描述（`SubAgentAssembler.java:122`）及 A2A Card 描述（`ServerA2AAgentCardFactory.java:20`）。当一个 Agent 同时作为子 Agent 被模型路由、又作为独立卡片展示给业务终端用户时，两类受众文案可能不同；但大多数直连展示的顶层 Agent 并不作为子 Agent 挂载。若无明确双文案需求就强制新增，会增加编辑器认知负担与双份维护成本 | **暂不纳入 P0（延后 / 列入待用户确认）** |
| **`icon` / `avatar`**（图标/头像） | 无 | 涉及图标枚举规范或图片上传托管、URL 安全校验（XSS/SSRF/死链）与前端渲染适配，超出本次问题域 | **本次不做（延后）** |
| **`tags` / `category`**（标签/分类） | 无 | 涉及标签词表治理、过滤筛选与跨业务分类模型，与「同名展示」正交 | **本次不做（延后）** |
| **发布者/归属信息** | `AgentDefinitionView` 已有 `created_by`/`updated_by`；`AgentHubSummary` 已有 `owner_is_me`/`system_default`/`status`/`published_at` | 已具备卡片所需的归属与状态元信息 | **无需新增** |

### 4.3 与发布模型的关系（关键决策：D10）

对比两种设计路径：

| 对比维度 | 方案 A：实时生效（不入发布快照） | 方案 B：参与发布快照（新增 `publishedDisplayName`，与 `name`/`description` 对齐） |
| --- | --- | --- |
| **对外生效时机** | 保存草稿即刻对所有可见者生效，无需 publish | 编辑修改草稿 `displayName`，执行 publish 后冻结写入 `publishedDisplayName` 并对目录/Hub 生效 |
| **与既有发布契约一致性** | **割裂**：`AgentDefinition.java:25` 明确约定目录可见元数据由发布冻结；改 `name`/`description` 需发布，改 `displayName` 却立即穿透到线上卡片 | **完全一致**：目录卡片的 `name`、`display_name`、`description` 遵循统一的「草稿编辑 → 发布生效」生命周期 |
| **对 `AgentPublishDrift` 的影响** | **存在冲突**：`update` 必然递增 `definitionRevision`（`PgAgentDefinitionStore.java:274`），导致 `hasUnpublishedChanges` 变为 `true`，但 `unpublished_fields` 不含 `displayName` 而为空列表，前端会显示「有未发布变更」却无变更字段 | **自洽**：`changedFields` 纳入 `"displayName"`，清晰告知作者草稿展示名与已发布版有差异 |
| **对 `QualityHashes.metadataHash` 与 `WorkflowAgentSnapshotService` 的影响** | 无改动 | 见下方**零破坏向后兼容方案**：`displayName == null` 时哈希与旧算法逐字节一致，存量已发布 Agent 的 `receipt.metadataHash` 校验 100% 通过 |
| **运营修改便捷度** | 改个展示名立即生效，不走质量门禁 | 需点击一次发布（若配置了质量门禁会走门禁；若仅元数据变更门禁结果可复用或快速通过） |

**推荐：采用方案 B（参与发布快照，新增 `publishedDisplayName`）（D10）**，同时将方案 A/B 权衡列入「待用户确认」。

#### 方案 B 关键实现细节（避坑指南）

1. **正确区分「已发布态展示名为空」与「草稿/老记录」**：
   - 不能写成 `status == PUBLISHED && publishedDisplayName != null ? publishedDisplayName : displayName`，否则当一个已发布 Agent 原本无展示名（`publishedDisplayName == null`），作者在草稿里新填了 `displayName` 但**尚未发布**时，目录读路径会错误泄露草稿值！
   - 正确写法（`AgentViewHelper.catalogDisplayName` 与 `AgentCatalogService.CatalogAgent.displayName()`）：
     ```java
     static String catalogDisplayName(AgentDefinition entity) {
         return entity.status == AgentStatus.PUBLISHED && entity.publishedName != null
             ? entity.publishedDisplayName : entity.displayName;
     }
     ```
     原理：任何通过发布快照流程发布过的记录，`publishedName` 必非 `null`，此时以 `publishedDisplayName`（即使为 `null`）为准；未发布草稿或 pre-snapshot 老记录（`publishedName == null`）则读取 `entity.displayName`。
2. **`AgentPublishDrift.changedFields` 判断**：
   ```java
   if (entity.publishedName != null && !Objects.equals(entity.displayName, entity.publishedDisplayName)) {
       changed.add("displayName");
   }
   ```
   可准确覆盖「`null` → 非空」、「非空 → `null`（清空）」、「A → B」三种变更。
3. **`QualityHashes.metadataHash` 向后兼容签名**：
   ```java
   public static String metadataHash(String name, String description) {
       return metadataHash(name, description, null);
   }

   public static String metadataHash(String name, String description, String displayName) {
       var payload = "name=" + nullToEmpty(name) + "\ndescription=" + nullToEmpty(description);
       if (displayName != null) {
           payload += "\ndisplayName=" + displayName;
       }
       return "sha256:" + Hash.sha256Hex(payload);
   }
   ```
   - 所有存量已发布 Agent 的 `publishedDisplayName` 均为 `null`，`WorkflowAgentSnapshotService.verifyPublishedReceipt` 传入 `agent.publishedDisplayName` 时算出的哈希与既有 `receipt.metadataHash` **逐字节完全一致**，零误报警。
   - 新发布且设置了 `displayName` 的 Agent，其 `metadataHash` 覆盖 `displayName`，`PublishQualityGateService.findExisting` 的幂等冲突校验同步生效。
4. **顺带修复 `AgentHubService.summary` 既有不一致（F1）**：
   - `AgentHubService.summary`（`AgentHubService.java:410-411`）当前直接读 `definition.name` / `definition.description`，与 `AgentCatalogService.CatalogAgent.name()/description()`（优先 `publishedName`/`publishedDescription`）不一致。
   - 新增 `summary.displayName = agent.displayName()` 时，建议同步将 `summary.name = agent.name()`、`summary.description = agent.description()` 统一为 `CatalogAgent` 口径（`ownerIsMe` 编辑草稿态时因 `status == DRAFT`，`CatalogAgent` 仍返回草稿值；`PUBLISHED` 时返回已发布快照值，与 `AgentViewHelper.buildListView` 和 `CatalogAgent.search/lookup` 完全对齐）。

### 4.4 全仓读写 / 复制 / 派生路径影响清单（D11, D12）

#### 4.4.1 写、复制与派生路径

| 路径 | 源码位置 | 当前行为 | 本次是否改 | 改动内容 / 不改理由 |
| --- | --- | --- | --- | --- |
| 创建 Agent | `core-ai-server/src/main/java/ai/core/server/agent/AgentDefinitionService.java:82-125` + `CreateAgentRequest.java:13-83` | 仅写 `name`/`nameKey`/`description` | **改** | DTO 新增 `display_name`；`create` 校验并归一化写入 `entity.displayName` |
| 更新 Agent | `core-ai-server/src/main/java/ai/core/server/agent/AgentUpdateHelper.java:17-49` + `UpdateAgentRequest.java:12-81` | 仅更新 `name`/`nameKey`/`description` | **改** | DTO 新增 `display_name`；`request.displayName != null` 时校验归一化（空白转 `null` 支持清空）写入 `entity.displayName` |
| 构建发布候选 | `core-ai-server/src/main/java/ai/core/server/quality/PublishCandidate.java:14-25` & `PublishCandidateBuilder.java:52-56` | 携带 `name`/`description` 并计算 `metadataHash` | **改**（方案 B） | 新增 `displayName` 字段；调用 3 参兼容 `QualityHashes.metadataHash` |
| 提交发布 | `core-ai-server/src/main/java/ai/core/server/agent/AgentPublishService.java:49-61` | 写 `publishedName`/`publishedDescription`/`metadataHash` | **改**（方案 B） | 写入 `entity.publishedDisplayName = candidate.displayName()` |
| 发布漂移检测 | `core-ai-server/src/main/java/ai/core/server/agent/AgentPublishDrift.java:36-67` | 对比 `name`/`description` 等 | **改**（方案 B） | 新增对比 `displayName` 与 `publishedDisplayName`，差异时输出 `"displayName"` |
| 导出 / 导入 | `core-ai-server/src/main/java/ai/core/server/agent/AgentPortService.java:77-122,258-314` + `ExportAgentResponse.java` + `AgentImportConfigView.java` | 导出/导入 `name`/`description`；`uniqueName` 冲突追加 ` (1)` | **改** | `ExportAgentResponse` 与 `AgentImportConfigView` 新增 `display_name`；导出透传 `definition.displayName`，导入透传到 `CreateAgentRequest.displayName`（**不做重名后缀改写**，因为展示名允许重复；老导出文件缺此字段默认 `null`）；sub-agent 导入解析（`224-235` 行）**不改**，仍只按 `id` 或规范 `nameKey` 匹配 |
| 个人助手 Fork | `core-ai-server/src/main/java/ai/core/server/agent/PersonalAssistantService.java:128-179` | 生成 `<user>'s Assistant` 作为 `fork.name`；`applyForkGate` 写 `publishedName`/`publishedDescription` | **改** | `buildFork` **显式置 `fork.displayName = null`**（不继承模板展示名，保留个人专属命名）；`applyForkGate` 同步写 `fork.publishedDisplayName = candidate.displayName()`（即 `null`） |
| 项目内置 Agent 构造与重置 | `core-ai-server/src/main/java/ai/core/server/project/ProjectBuiltinAgents.java:204-244` & `ProjectAnalysisService.java:219-242` | 构造系统内置 `AGENT`/`LLM_CALL` 并走门禁发布 | **改** | `ProjectBuiltinAgents` 显式保持 `displayName = null`；`applyBuiltinQualityGate` 同步写 `definition.publishedDisplayName = candidate.displayName()` |
| Agent Builder 启动升级 | `core-ai-server/src/main/java/ai/core/server/agentbuilder/AgentBuilderTools.java:36-75` | 原地升级 `description`/`systemPrompt`/`tools` | **不改** | 不覆写管理员可能自定义设置的 `displayName` |
| 执行态瞬时 Agent 构造 | `AgentDependencyAccessPolicy.java:91-103,157-174`、`StoreAgentRunGateway.java:51-61`、`ComparisonVariantDefinitionFactory.java:36-49`、`EvalSnapshotBuilder.java:128-155` | 构造仅用于执行的临时 `AgentDefinition` | **不改** | 运行时/评测/实验执行态不消费展示名，无需拷贝 |
| A/B 对比版本快照 | `core-ai-server/src/main/java/ai/core/server/comparison/domain/AgentVersion.java:13-29` & `AgentVersionService.java:55-74` | `app.agent_versions` 冻结 `AgentPublishedConfig` 与 `agentName` | **不改** | `AgentVersion` 只冻结可执行配置快照，不承载展示元数据 |

#### 4.4.2 读路径与搜索路径

| 路径 | 源码位置 | 当前消费 `name`/`description` 方式 | 本次是否改 | 改动内容 / 不改理由 |
| --- | --- | --- | --- | --- |
| Agent 详情视图 | `core-ai-server/src/main/java/ai/core/server/agent/AgentViewHelper.java:39-49` + `AgentDefinitionView.java:15-154` | 覆写实时 `name`/`description`，返回 `published_name`/`published_description` | **改** | 视图新增 `display_name`、`published_display_name`；`buildDetailedView` 填草稿 `entity.displayName` 与 `entity.publishedDisplayName` |
| Agent 列表完整视图 / 收藏列表 | `core-ai-server/src/main/java/ai/core/server/agent/AgentViewHelper.java:79-116` & `AgentListHelper.java:187-217` | `applyIdentity` 填 `catalogName`/`catalogDescription` | **改** | `applyIdentity` 填 `view.displayName = catalogDisplayName(entity)`，`buildView` 填 `view.publishedDisplayName = entity.publishedDisplayName` |
| Summary / Picker 轻量视图 | `AgentListHelper.java:36-53`、`PgAgentDefinitionStore.java:28-59,74-82`、`PgAgentSummaryRow.java:8-44` | `SELECT_SUMMARY` 通过 `data ->> ?` 投影 `publishedName`/`description`/`publishedDescription` | **改** | `SELECT_SUMMARY` 增加 `data ->> ? AS display_name, data ->> ? AS published_display_name`；`PgAgentSummaryRow` 与 `toSummary` 映射；`toSummaryView` / `toPickerView` 填 `view.displayName = AgentViewHelper.catalogDisplayName(entity)` |
| 列表关键词搜索 | `core-ai-server/src/main/java/ai/core/server/agent/AgentListHelper.java:152-162` | 匹配 `agent.name` 或 `agent.description` | **改（D11）** | 额外匹配 `AgentViewHelper.catalogDisplayName(agent)`（及草稿态 `agent.displayName`），让用户可用展示名搜到卡片 |
| Hub Catalog 快照与搜索 | `core-ai-server/src/main/java/ai/core/server/agenthub/AgentCatalogService.java:171-182,286-300` | `CatalogAgent.name()`/`description()`；`score()` 对 `name`/`description`/`skillNames` 打分 | **改（D11）** | `CatalogAgent` 新增 `displayName()`；`score()` 纳入 `agent.displayName()` 匹配与加分（与 `name` 同级或略低权重，token 命中 `displayName` 计为有效命中） |
| Hub Catalog 精确查名 | `core-ai-server/src/main/java/ai/core/server/agenthub/AgentCatalogService.java:93-100` | 按 `trim().toLowerCase()` 匹配 `CatalogAgent.name()` | **明确不改（D11）** | `/api/hub/agents/lookup` 用于程序/CLI 按规范名寻址，若匹配非唯一 `displayName` 会引入大面积歧义 |
| Hub Summary / Detail 视图 | `AgentHubService.java:124-145,405-423`、`AgentHubSummary.java:15-54`、`AgentHubDetail.java:13-58` | `summary` 填 `name`/`description`（实时值，见 F1） | **改** | `AgentHubSummary` 与 `AgentHubDetail` 新增 `@Property(name = "display_name") String displayName`，填 `agent.displayName()`；同步建议将 `summary.name`/`description` 统一为 `agent.name()`/`agent.description()` |
| 桌面端会话 Agent 列表 | `core-ai-server/src/main/java/ai/core/server/web/ConversationWebServiceImpl.java:150-159` | 透传 `agentHubService.search` 返回的 `List<AgentHubSummary>` | **自动受益** | 复用 `AgentHubSummary`，无需改控制器即透出 `display_name`；`create`/`snapshot`/`toSummary`（`210,229,382` 行）中的 `agentName` 保持规范名不改 |
| Hub 聚合目录 | `core-ai-server/src/main/java/ai/core/server/cataloghub/HubCatalogService.java:118-130` | `view.name = agent.name()`、`view.path = agent.name()` | **明确不改** | 面向统一工具调用索引（`path` 作为可寻址路径），必须保持规范名 |
| A2A Agent Card | `core-ai-server/src/main/java/ai/core/server/a2a/ServerA2AAgentCardFactory.java:17-63` | `card.name = definition.name`、`primary.name = definition.name` | **明确不改** | A2A 协议卡片名称为外部协议级标识，应保持规范名稳定性 |
| 子 Agent 工具装配 | `core-ai-server/src/main/java/ai/core/server/agent/SubAgentAssembler.java:53-55,119-145` | `normalizedAgentName(definition.name)` 作 LLM 工具名，`definition.description` 作工具描述 | **明确不改** | 暴露给 LLM 的 tool name 需唯一且符合函数名字符约束，绝不能用可重复、含中文/emoji 的 `display_name` |
| 运行时节点与 Trace 聚合 | `AgentRunBuilder.java:77-80,431`、`AgentRunTracer.java:116`、`OTLPIngestService.java:124,281,308`、`PgTraceStore.java`、`PgTraceAnalytics.java` | `safeNodeName(definition)` 与 `gen_ai.agent.name = definition.name` | **明确不改** | Trace/Analytics 按 `agent_name` 做跨时段指标聚合与排障，必须保持唯一规范名，不可因展示文案调整或重名导致指标混淆 |
| Workflow 节点配置与快照校验 | `AgentExecutor.java:37`、`StoreAgentRunGateway.java:54`、`WorkflowAgentSnapshotService.java:111-126` | 节点配置读 `agent_name`；`verifyPublishedReceipt` 校验 `metadataHash` | **仅改校验调用** | 节点配置 `agent_name` 保持规范名不改；`verifyPublishedReceipt` 同步改为调用 3 参 `QualityHashes.metadataHash(..., agent.publishedDisplayName)` |
| CLI 渲染与寻址 | `core-ai-cli/src/main/java/ai/core/cli/hub/agent/AgentNameResolver.java:30-52` & `RunResultRenderer.java:30-67` | 按 `name` lookup 与渲染 | **本次不改** | CLI 面向开发者命令行寻址，需展示真实可输入的规范 `name`；后续可在 `detailText` 补充显示 `displayName` |

### 4.5 存储与数据库迁移（D13）

- **现状核实**：`app.agents` 表结构见 `core-ai-server-db-migration/src/main/resources/db/migration/V16__agents.sql:1-24`，完整 `AgentDefinition` 序列化存储于 `data JSONB NOT NULL` 列；`publishedName`、`description`、`publishedDescription` 均无独立表列。当前最新 Flyway 脚本编号为 **`V74__agent_evaluation_multi_turn.sql`**。
- **迁移结论**：**本次无 Flyway 迁移（No migration）**。
  - 原因 1：`displayName` 与 `publishedDisplayName` 不参与唯一约束、不参与 SQL `WHERE`/`ORDER BY`，作为 `AgentDefinition` 的新属性自动随 JSONB 持久化；历史数据缺省该键，Jackson 反序列化自然为 `null`。
  - 原因 2：轻量列表 `PgAgentDefinitionStore.SELECT_SUMMARY` 已采用 `data ->> ?` 参数化抽取，新增两个 JSONB 键零表结构改动。
  - 原因 3：按 name 触发查询主要命中已有索引 `agents_user_name_key_idx` / `agents_status_type_name_key_idx`；对于极少数「已发布且草稿改名导致 `publishedName != name`」的分支，若未来 `app.agents` 行数增长至上万级出现慢查询，可按需追加 `V75__agents_published_name_idx.sql`（幂等表达式索引）：
    ```sql
    CREATE INDEX IF NOT EXISTS agents_published_name_key_idx
        ON app.agents ((lower(btrim(data ->> 'publishedName'))))
        WHERE status = 'PUBLISHED' AND has_published_config = true;
    ```
    P0 阶段无需引入该迁移。

### 4.6 `core-ai-frontend` 影响评估（只评估，不改代码，D14）

| 前端文件与位置 | 现状 | 建议改造内容 | 建议阶段 |
| --- | --- | --- | --- |
| `core-ai-frontend/src/api/client.ts:680-780` | `AgentDefinition`、`AgentExportView`、`AgentImportConfig` 无 `display_name` 字段 | 新增 `display_name?: string | null`、`published_display_name?: string | null` | P0 |
| `core-ai-frontend/src/pages/agents/AgentEditor.tsx:22-32,92-117,690,1003-1039,1057,1260,2413` | 仅可编辑 `name`/`description`；详情展示 `published_name \|\| agent.name`；导出文件名用 `a.name` | 表单新增可选 `Display Name` 输入框（留空提示跟随 `name`）；`NEW_AGENT_SKELETON` / `agentUpdatePayload` / `handleSave` / `handleExport` 透传 `display_name`；右侧发布信息栏增加 `Published display name`（若选方案 B）；**导出文件名（line 1036）保持使用 `a.name`** | P0 |
| `core-ai-frontend/src/pages/agents/AgentList.tsx:168,420,462` | 卡片标题展示 `a.name`，副标题展示 `a.description`；导出文件名用 `toExport[0].name` | 卡片主标题展示 `a.display_name \|\| a.name`，当 `a.display_name && a.display_name !== a.name` 时副标显示规范 `a.name` 便于区分；**导出文件名（line 168）保持使用 `name`** | P0 |
| `core-ai-frontend/src/pages/agents/unpublishedChanges.ts:1-22` | `FIELD_LABELS` 映射未发布变更字段名 | 若选方案 B，新增 `displayName: 'display name'` | P0 |
| `core-ai-frontend/src/pages/chat/components/AgentSelector.tsx:152` | 下拉行展示 `agent.name` | 改为 `agent.display_name \|\| agent.name` | P1 |
| 其他只读下拉页（`Channels.tsx`、`TriggersWebhook.tsx`、`Scheduler.tsx`、`ArtifactList.tsx`） | 消费 `AgentDefinition.name` | 零破坏兼容，后续按需逐步切为 `display_name \|\| name` | P1 |

- **P0 范围建议**：尽管业务卡片由外部业务前端直连渲染，但运营与研发人员仍需在 `core-ai-frontend` 的 Agent 编辑器中录入和维护 `display_name`（否则只能通过原始 API 写入），建议将上述标记为 P0 的 4 处前端改动与后端同一迭代交付，次要下拉页放 P1。

---

## 5. 非功能设计、风险与待线上确认项

### 5.1 兼容性

1. **老客户端兼容**：所有新增响应字段（`display_name`、`published_display_name`）均为可选追加字段，老客户端忽略未知 JSON 属性即可正常反序列化。
2. **存量 Agent 初始状态**：未设置 `display_name` 的存量 Agent（无论草稿还是已发布）两个字段均为 `null`，前端按 `display_name || name` 回退，展示结果与改造前完全一致，**无需数据回填**。
3. **老导出文件兼容**：导入早于本次改动导出的 `core-ai-agent-export/v1` JSON（缺少 `display_name`）时，反序列化为 `null`，导入行为零变化。
4. **已发布 Agent 首次编辑展示名**：若选方案 B，存量已发布 Agent 的 `publishedName` 非空、`publishedDisplayName` 为 `null`，在草稿里新增 `displayName` 后未发布前不会泄露给外部列表，且 `unpublished_fields` 正确提示 `["displayName"]`，发布后生效。
5. **`name` 全局唯一带来的行为变化（D15，需在发布说明/接入文档写明）**：
   - `POST /api/agents` 重名 / 改名冲突的错误由既有 `/api/agents` 创建时的裸 `RuntimeException`（HTTP 500）改为 `409 ConflictException`（`errorCode=AGENT_NAME_CONFLICT`），消息改为 `agent name is already in use: <name>`；全仓检索未发现断言旧文案的测试（仅主代码 `AgentDefinitionService.java:85` 一处）。
   - 判重范围由「同 owner 原值精确匹配」变为「全局归一化 key + 已发布名」，此前合法的**跨 owner 同名、大小写/空格变体同名、`AGENT` 与 `LLM_CALL` 同名**将被拒绝（409）。
   - 导入 `uniqueName` 的后缀追加改为全局判重，导入同名 Agent 可能得到 ` (1)` 等新后缀而非仅在同 owner 内追加。
6. **个人助手 fork**：fork 自动命名与同名 409 的交互见 §3.4.1 第 4 条；fork 仍可正常创建且不占用全局名。

### 5.2 权限与安全

1. **防名称枚举**：按 name 触发接口对「不存在」、「他人未发布草稿」、「外人个人助手 fork」、「不在 API user 白名单内的 Agent」一律返回 `404 AGENT_NOT_FOUND`，不返回 403，且 `409 AMBIGUOUS_AGENT_NAME` 仅返回调用者自身有权访问的候选 id。
2. **零权限绕过**：按 name 触发解析出 id 后全量委托 `AgentRunService.trigger`，不绕过 RBAC `@PermissionsRequired(AGENT_VIEW)`、资源白名单、日配额、`executableTopLevelAgent` 与 `requireAccessibleEditableSkills`。
3. **输入安全**：`display_name` 禁止控制字符与换行符，防止日志伪造与卡片布局破坏；长度上限 128 字符防止存储膨胀。`display_name` 不参与任何鉴权或寻址逻辑。
4. **重名冲突不泄露他人信息（D15）**：全局判重的 409 只返回通用文案与目标名称，不返回占用者 id/owner/type（尤其不暴露他人私有 fork 是否存在）；只有按名触发的歧义 409（历史遗留等残余情形）在调用者已通过可见性/权限过滤后列出其有权访问的候选 id。

### 5.3 并发与一致性

1. **同名并发 `create` / `update` / `publish`（D15）**：
   - 由于本次不加 DB 唯一约束，多个 Pod 并发写入不同记录（或 A 的 draft 改名与 B 的 publish 同时进行）时，应用层「先查后写」存在竞态窗口，可能落入重复名。
   - 缓解：单条记录更新已有 `definitionRevision` CAS（`replaceIfRevision`）；若真出现并发重名，按 name 触发会 fail-closed 返回 409 列出候选 id，不会静默跑错；结构化日志记录 `AGENT_NAME_CONFLICT` 与 `AMBIGUOUS_AGENT_NAME` 便于发现。
   - 后续如要彻底关闭窗口，需数据清洗后新增数据库层机制（物理 reserved_key 列 + 唯一索引，或触发器/登记表）；本次不做，见 §3.4.3 / D13。
2. **改名/创建/发布后瞬间按 name 触发**：
   - `AgentNameResolutionService` 直读 PostgreSQL，不受 `AgentCatalogService` 30s 内存快照延迟影响，跨 Pod 写入后立即强一致可见。
3. **与 Hub 30s 快照的关系**：
   - `AgentDefinitionService` 的 `create`/`update`/`publish`/`delete` 已有 `notifyCatalogChanged()` 回调，本 Pod 立刻失效 `AgentCatalogService` 快照，跨 Pod 最多 30s 同步展示名更新（符合 Hub 既有一致性 SLA）。

### 5.4 可观测性

- **ActionLogContext 字段**：
  - `POST /api/runs/agent/trigger-by-name` 记录：`user_id`、`requested_agent_name`、`agent_id`（解析成功后）、`run_id`（触发成功后），委派请求由 `SubUserDelegationResolver.apply` 自动记录 `delegated_by` 与 `key_id`。
- **结构化日志**：解析发生 409 歧义时记录 WARN 日志（含 `userId`、`requestedName`、`candidateIds`）；写入/发布路径触发 `AGENT_NAME_CONFLICT` 时记录 WARN（含 `userId`、`nameKey`、`operation`，不含占用者 id），便于运营快速定位命名冲突。
- **Trace 与指标**：OpenTelemetry Span 仍保持 `gen_ai.agent.id = definition.id`、`gen_ai.agent.name = definition.name`，不污染现有监控大盘。

### 5.5 无法验证 / 待线上确认项

以下事项无法从当前静态源码确认，需在上线前通过数据库只读查询或线上日志核实：

1. **线上是否已存在会违反 D15 全局唯一的历史数据**：需在生产/UAT PostgreSQL 执行只读统计（非 fork 记录按 `AgentNameKey.normalize` 口径取草稿名与已发布名的并集）：
   - 草稿 `name_key` 全局重复：`SELECT name_key, count(*), array_agg(id) FROM app.agents WHERE forked_from IS NULL GROUP BY 1 HAVING count(*) > 1;`
   - 跨 owner 已发布名重复（`status = 'PUBLISHED'`）：`SELECT lower(btrim(data ->> 'publishedName')) AS pub_key, count(*), array_agg(id) FROM app.agents WHERE forked_from IS NULL AND status = 'PUBLISHED' AND data ->> 'publishedName' IS NOT NULL GROUP BY 1 HAVING count(*) > 1;`
   - 草稿名与他行已发布名交叉重复：`SELECT a.id, b.id, a.name_key FROM app.agents a JOIN app.agents b ON a.id <> b.id AND b.forked_from IS NULL AND b.status = 'PUBLISHED' WHERE a.forked_from IS NULL AND a.name_key = lower(btrim(b.data ->> 'publishedName'));`
   用于评估上线后哪些记录在改名 / 重新 publish 时会收到 409、按名触发哪些名称仍会 409，以及是否需要先做管理员人工改名或清洗脚本（本次不自动清洗）。若重复量大，后续数据库层唯一约束的落地需先完成清洗。
2. **线上是否存在含 `/`、`%` 或超长/含控制字符的 `agent.name`（含非常规首尾空白）**：只读查询 `app.agents.name` 与 `data ->> 'publishedName'`，验证历史名称字符分布（同时也印证了方案 B 使用 Body 传 `name` 的必要性，以及 §3.4.3 SQL 粗筛的边界影响）。
3. **外部系统是否已依赖 `/api/hub/agents/lookup` 或 `GET /api/agents/name/:name`**：需查网关访问日志，确认是否有外部业务侧消费这两个接口，以及修复 `AgentHubService.summary` 使用已发布名（F1）是否影响既有 Hub 消费者预期。
4. **线上 `app.agents` 总行数与「已发布但 `publishedName != name`」比例**：评估全局冲突查询的扫描成本，以及是否需要在后续补充物理 `reserved_name_key` 列 / 表达式索引迁移（本次无迁移）。

---

## 6. 测试与验收清单

### 6.1 单元与集成测试清单

#### A. 按名称触发 Run

| 用例编号 | 场景 | 前置条件 / 输入 | 期望结果 |
| --- | --- | --- | --- |
| T-TR-01 | 触发自有草稿 Agent 成功 | Owner 调 `triggerByName`，输入精确 `name` | `202 ACCEPTED`，返回 `run_id`、`status = PENDING`，`ActionLogContext` 含 `requested_agent_name` 与 `agent_id` |
| T-TR-02 | 大小写与首尾空格归一化 | Agent `name = "Order-Assistant"`，请求 `name = "  order-assistant  "` | `202 ACCEPTED`，命中同一 `agent_id` |
| T-TR-03 | 名称含 `/`、`%`、中文、emoji | Agent `name = "ops/工单%100 🚀"`，Body 传入原值 | `202 ACCEPTED`，无 URL 编码错误 |
| T-TR-04 | 空白 / null 名称 | 请求 `name = "   "` 或缺失 | `400 BadRequestException`（`INVALID_AGENT_NAME`） |
| T-TR-05 | 名称不存在 | 无匹配记录 | `404 NotFoundException`（`AGENT_NOT_FOUND`） |
| T-TR-06 | 仅存在同名 `LLM_CALL` | 同名记录为 `DefinitionType.LLM_CALL` | `404 NotFoundException`（`AGENT_NOT_FOUND`） |
| T-TR-07 | 他人未发布草稿防枚举 | 历史遗留夹具（直接写库）：用户 B 名下存在未发布 `DRAFT` Agent `draft-x`，用户 A 触发 `draft-x` | `404 NotFoundException`（不返回 403） |
| T-TR-08 | 外人个人助手 fork 隔离 | 用户 B 拥有已发布 personal assistant fork，用户 A 按该 fork 名称触发 | `404 NotFoundException` |
| T-TR-09 | 他人已发布 Agent 正常触发 | 用户 B 发布 Agent `shared-bot`，用户 A（无白名单限制）触发 | `202 ACCEPTED`，运行 `publishedConfig` 快照 |
| T-TR-10 | 草稿改名未发布分叉 | 用户 B 已发布 `v1-name`，草稿改名为 `v2-name` 未发布 | 用户 A 触发 `v1-name` → `202`；触发 `v2-name` → `404`。用户 B（owner）触发 `v2-name` → `202`；触发 `v1-name` → `404` |
| T-TR-11 | API user 白名单自动收敛 | 历史遗留夹具：两个同名已发布 Agent（id1、id2），API user 白名单仅授权 id1 | `202 ACCEPTED`，触发 id1 |
| T-TR-12 | API user 白名单未授权防枚举 | 存在已发布 Agent id1，API user 白名单仅授权 id2 | `404 NotFoundException`（不泄漏 id1 存在） |
| T-TR-13 | 多候选均可见且有权限 | 历史遗留夹具：两个同名已发布 Agent（id1、id2），调用者均被授权 | `409 ConflictException`（`AMBIGUOUS_AGENT_NAME`），错误体仅列出 `[id1, id2]` |
| T-TR-14 | 配额耗尽 | 调用者日配额已用完，名称唯一命中 | `429 QuotaExceededException`（`QUOTA_EXCEEDED`） |
| T-TR-15 | `X-Subuser-Id` 委派触发 | 管理密钥 `cmk_` + 合法 `X-Subuser-Id`，按子用户白名单内名称触发 | `202 ACCEPTED`，`AgentRun.userId` 为子用户 id，配额扣子用户，`ActionLogContext` 含 `delegated_by` |
| T-TR-16 | `default-assistant` 隔离 | 内部用户已 fork 个人助手；按 `default-assistant` 触发或直接按 id `default-assistant` 触发 | 按 id 触发仍映射为 `assistant:<userId>`；按 name 触发不产生与模板的歧义冲突 |
| T-TR-17 | 全局唯一：同 owner 与跨 owner 创建/改名冲突（D15） | 用户 A 建 `"MyBot"` 草稿；用户 A 再建 `" mybot "`；用户 B 建 `"MYBOT"`；用户 B 建 `"other"` 后改名 `"mybot"` | 均返回 `409 ConflictException`（`AGENT_NAME_CONFLICT`），响应消息不含占用者 id/owner |
| T-TR-18 | 已发布旧名占用与释放（D15） | 用户 A 发布 `v1-name`，草稿改名 `v2-name` 未发布；用户 B 创建 `v1-name` 与 `v2-name`；随后用户 A 发布 `v2-name`，用户 B 再创建 `v1-name` | 用户 B 前两次创建均 409（`v1-name` 是 A 的 `publishedName`，`v2-name` 是 A 的草稿 `name_key`）；A 发布 `v2-name` 后，B 创建 `v1-name` → `201`，创建 `v2-name` 仍 409 |
| T-TR-19 | `AGENT` 与 `LLM_CALL` 共用名字空间（D15） | 用户 A 创建 `AGENT` 名 `shared-name`（草稿即可）；用户 B 创建 `type = LLM_CALL` 名 `SHARED-NAME`；反向顺序同理 | 均返回 `409 ConflictException`（`AGENT_NAME_CONFLICT`） |
| T-TR-20 | 导入按全局占用名去重（D15） | 用户 A 已有非 fork Agent `report-bot`；用户 B 导入 `name = "report-bot"` 的导出文件 | 导入成功，新 Agent 的 `name = "report-bot (1)"` |
| T-TR-21 | 历史重名记录的保护行为（D15） | 直接写库夹具：两条非 fork 记录同 `name_key`（历史遗留） | 按名触发 → `409 AMBIGUOUS_AGENT_NAME`；对任一记录保存未改 name 的编辑（key 不变）→ 成功；改名到新 key → 成功；重新 publish → `409 AGENT_NAME_CONFLICT` |
| T-TR-22 | 个人助手 fork 不占全局名（D15） | 用户 A、B 同名展示名生成 `"Alex's Assistant"` fork；用户 C 创建 `AGENT` 名 `"alex's assistant"`；用户 A 按 `"Alex's Assistant"` 触发 | A、B 的 fork 均创建成功且同名互不冲突；用户 C 创建返回 409（通用文案，不暴露 fork）；用户 A 按名触发唯一命中自己的 fork → `202` |
| T-TR-23 | fork 命名避开全局非 fork 名（D15） | 用户 C 已有已发布非 fork Agent 名 `"Alex's Assistant"`；用户 Alex 首次使用个人助手触发 fork | fork 名称自动追加为 `"Alex's Assistant 2"`；用户 Alex 按 `"Alex's Assistant"` 触发命中 C 的 Agent，按 `"Alex's Assistant 2"` 触发命中自己的 fork |

#### B. 展示信息分离（`display_name`）

| 用例编号 | 场景 | 前置条件 / 输入 | 期望结果 |
| --- | --- | --- | --- |
| T-DN-01 | 创建携带 `display_name` | `POST /api/agents` 传 `name = "biz-a-bot"`, `display_name = "  智能顾问  "` | `201 CREATED`，返回 `name = "biz-a-bot"`, `display_name = "智能顾问"` |
| T-DN-02 | 不同 Agent 允许相同 `display_name` | 同一 owner 或不同 owner 建 `biz-a-bot` 与 `biz-b-bot`，均设 `display_name = "智能顾问"` | 均 `201 CREATED`，不报重名冲突 |
| T-DN-03 | 更新与清空 `display_name` | `PUT /api/agents/:id` 先省略 `display_name`；再传 `display_name = ""` | 省略时原值保留；传 `""`（或纯空白）后返回 `display_name = null` |
| T-DN-04 | 非法字符与超长校验 | 传含 `\n` 或 129 字符的 `display_name` | `400 BadRequestException`（`INVALID_DISPLAY_NAME`） |
| T-DN-05 | 发布与未发布变更（方案 B） | 已发布 Agent 草稿修改 `display_name` 但未发布 | 详情接口：`display_name` 为新值，`published_display_name` 为旧值，`has_unpublished_changes = true`，`unpublished_fields` 含 `"displayName"`；列表/summary/picker/Hub 仍返回旧已发布展示名；执行 `publish` 后列表与详情一致且 `has_unpublished_changes = false` |
| T-DN-06 | 已发布无展示名 → 草稿新增未发布 | 已发布 Agent 原 `published_display_name = null`，草稿改 `display_name = "新标题"` 未发布 | 列表/Hub 返回 `display_name = null`（不泄露草稿），详情 `unpublished_fields` 含 `"displayName"` |
| T-DN-07 | 搜索命中但寻址不命中 | Agent `name = "biz-a-bot"`, `display_name = "智能顾问"` | `GET /api/agents?query=智能顾问` 与 `GET /api/hub/agents?query=智能顾问` 均命中；`GET /api/hub/agents/lookup?name=智能顾问` 返回空列表；`POST /api/runs/agent/trigger-by-name` 传 `name = "智能顾问"` 返回 `404` |
| T-DN-08 | 轻量视图投影 | `GET /api/agents?view=summary` 与 `view=picker` | 返回正确 `display_name` |
| T-DN-09 | 导出 / 导入与老文件兼容 | 导出带 `display_name` 的 Agent 并导入（即使 `name` 自动加 `(1)`）；另导入无 `display_name` 的老 JSON | 新导出包含 `display_name`，导入后 `display_name` 原样保留；老 JSON 导入后 `display_name = null` |
| T-DN-10 | Workflow 快照收据兼容 | 对存量已发布 Agent（`publishedDisplayName = null`）与新发布带 `displayName` Agent 分别执行工作流发布捕获 | `WorkflowAgentSnapshotService.verifyPublishedReceipt` 均无 `metadataHash` 不匹配警告 |
| T-DN-11 | 规范名不变面校验 | 对带 `display_name` 的 Agent 查 A2A Card、装配 SubAgent 工具、发起 Run 查 Trace | A2A `card.name`、SubAgent 工具名、Trace `gen_ai.agent.name` 均为规范 `name`，不受 `display_name` 影响 |

### 6.2 Dev 环境 E2E 验收路径

1. **多业务同名展示 + 按名触发端到端**：
   - 创建两个 Agent：`biz-a-advisor`（`display_name = "智能顾问"`）与 `biz-b-advisor`（`display_name = "智能顾问"`）并发布。
   - 创建两个 API user（或子用户）`sub-a`（白名单仅含 `biz-a-advisor`）与 `sub-b`（白名单仅含 `biz-b-advisor`）。
   - 用 `cmk_` + `X-Subuser-Id: sub-a` 调用 `POST /api/runs/agent/trigger-by-name` 传 `name = "biz-a-advisor"` → 期望 `202` 返回 `run_id`，轮询 `GET /api/runs/:runId` 达 `COMPLETED`；改传 `name = "biz-b-advisor"` 或 `"智能顾问"` → 期望 `404`。
   - 用直连列表/Hub 接口拉取卡片 → 两个 Agent 均返回 `display_name = "智能顾问"` 与各自唯一 `name`。
2. **多 Pod / 即时一致性验证**：创建新 Agent 后不等待 30s 直接调 `POST /api/runs/agent/trigger-by-name` → 立即 `202`。
3. **全局唯一性（D15）**：用另一账号 `POST /api/agents` 传 `name = "biz-a-advisor"`（含大小写/空格变体）→ 期望 `409`（`AGENT_NAME_CONFLICT`）；把 `biz-b-advisor` 改名为 `biz-a-advisor` → 期望 `409`；把 `biz-a-advisor` 草稿改名为 `biz-a-advisor-v2` 不发布，再以另一账号创建 `biz-a-advisor`（旧发布名仍占用）→ 期望 `409`，发布 `biz-a-advisor-v2` 后再创建 `biz-a-advisor` → 期望 `201`。

---

## 7. 决策台账与待用户确认

### 7.1 决策台账

| 编号 | 决策 | 理由 | 放弃的备选 | 影响文件 |
| --- | --- | --- | --- | --- |
| D1 | 新增固定路径 `POST /api/runs/agent/trigger-by-name`（`202`）+ 请求体 `TriggerRunByNameRequest`（`name`、`input`、`attachments`），响应复用 `TriggerRunResponse` | 彻底规避自由 `name` 含 `/`、`%`、中文、emoji 时的 URL 编码与代理路由拦截风险；4 段路径与 `:agentId` 5 段路径零冲突 | 备选 0（客户端先查再触发）；备选 A（路径参数 `/by-name/:name/trigger`）；备选 C（复用 `:agentId` 兼容 name） | `core-ai-api/.../AgentRunWebService.java`, `TriggerRunByNameRequest.java`, `core-ai-server/.../AgentRunWebServiceImpl.java` |
| D2 | 沿用 `AgentRunWebServiceImpl` 类级 `@PermissionsRequired(AGENT_VIEW)`，自然支持 `/api/runs` 前缀下的 `X-Subuser-Id` 委派 | 与按 id 触发权限模型完全一致；API user 走资源白名单与配额；无需修改 `AuthInterceptor`/`SubUserDelegationResolver` | 新增独立权限码；禁止委派 | `core-ai-server/.../AgentRunWebServiceImpl.java` |
| D3 | 同步 `POST /api/agents/:id/call` 按 name 触发**本次不纳入** | 原始需求聚焦异步 `trigger`；同步 `call` 含 `LLM_CALL` 且受网关超时限制；共享解析器已预留扩展点 | 同期新增 `call-by-name` | 无 |
| D4 | 新增直读 DB 的 `AgentNameResolutionService`（绑定在 `AgentDefinitionModule`），不复用 Hub `AgentCatalogService`/`AgentHubService.resolveUnique` | 避免 `AgentRunnerModule` 与 `AgentHubModule` 循环依赖；满足跨 Pod 强一致（新建/改名立即可触发）；候选题材与 `executableTopLevelAgent` 对齐 | 复用 `AgentHubService.resolveUnique`（存在循环依赖与 30s 缓存延迟） | `AgentNameResolutionService.java`, `AgentDefinitionModule.java`, `AgentDefinitionStore.java`, `PgAgentDefinitionStore.java` |
| D5 | 归一化复用 `AgentNameKey.normalize`；仅匹配规范名（owner 匹配草稿 `name`，非 owner 匹配已发布 `publishedName ?: name`）；候选集先过滤 `AGENT`、排除外人 fork、对齐可执行门槛、再经资源白名单过滤；0 命中返 404（防枚举），≥2 命中返 409 列出可访问候选 id。**D15 落地后 ≥2 命中仅剩历史遗留/并发绕过/个人 fork 同名等残余情形，本规则保留为 fail-closed 兜底** | 防私有 Agent 枚举、避免草稿改名未发布分叉与静默误触发；全局唯一（D15）恢复「按名至多唯一」前提后仍可防残余歧义 | 允许匹配 `display_name`；无权限返 403；多候选时 owner 优先静默收敛 | `AgentNameResolutionService.java`, `PgAgentDefinitionStore.java` |
| D6 | 解析出唯一 `resolvedAgentId` 后全量委托 `AgentRunService.trigger`，保持 `TriggerType.MANUAL`；`ActionLogContext` 记录 `requested_agent_name` + 解析后的 `agent_id` + `run_id` | 零遗漏复用全部 7 步触发校验与配额/技能保护；不污染 `AgentRun` 表结构与 Trace 聚合口径 | 在解析层重复校验；把 `requested_name` 写入 `app.agent_runs` | `AgentRunService.java`, `AgentRunWebServiceImpl.java` |
| D7 | **已被 D15 取代**（原方案：`create`/`update`/`uniqueName`/`nameExists` 按 `nameKey` 同 owner 判重并抛 409；不加 DB 唯一索引、不做历史清洗、不改 `getByName`） | 同 owner 判重无法恢复按 name 触发的前提（跨 owner 仍可同名），用户 2026-12-17 选择升级为全局唯一（D15）；「不加 DB 唯一索引、不做自动历史清洗、不改 `getByName`」三点仍沿用 | — | — |
| D8 | 新增可选、非唯一、纯展示字段 `displayName`（JSON `display_name`），`trim` 后空白转 `null`（支持清空），上限 128 字符、禁止控制字符；后端返回可空原始值，消费端按 `display_name \|\| name` 回退 | 彻底解耦展示文案与规范标识；零破坏既有消费 `name` 的客户端；不把别名做成可寻址第二 key | 方案 0a（前端自维护 id 映射）；方案 0b（复用 `description`/`publishedName`）；可寻址 `alias`；后端自动回填 `name` | `AgentDefinition.java`, `AgentDefinitionView.java`, `CreateAgentRequest.java`, `UpdateAgentRequest.java`, `AgentHubSummary.java`, `AgentHubDetail.java`, `ExportAgentResponse.java`, `AgentImportConfigView.java` |
| D9 | P0 仅新增 `display_name`，暂不新增 `display_description`、`icon`/`avatar`、`tags`/`category` | 现有 `description` 即可满足常规卡片副标题；避免编辑器过度复杂与范围蔓延 | 同步新增 `display_description` / `icon` / `tags` | 无额外模型字段 |
| D10 | `displayName` 参与发布快照（新增 `publishedDisplayName`），目录/Hub 在已发布态以 `publishedName != null` 为界读取 `publishedDisplayName`；`QualityHashes.metadataHash` 采用 `displayName == null` 字节兼容重载；顺带对齐 `AgentHubService.summary` 使用 `CatalogAgent` 已发布元数据 | 与平台既有 `publishedName`/`publishedDescription` 发布契约及 `AgentPublishDrift` 自洽；100% 兼容存量已发布收据校验 | 方案 A（实时生效不入快照，会导致 `hasUnpublishedChanges` 与 `unpublished_fields` 矛盾） | `AgentPublishService.java`, `AgentPublishDrift.java`, `PublishCandidate.java`, `PublishCandidateBuilder.java`, `QualityHashes.java`, `WorkflowAgentSnapshotService.java`, `AgentViewHelper.java`, `AgentCatalogService.java`, `AgentHubService.java` |
| D11 | 列表搜索（`AgentListHelper.searchAgents`）与 Hub 搜索（`AgentCatalogService.search`）匹配展示名；精确查名（`AgentCatalogService.lookup`）与按名触发只认规范名 | 兼顾终端用户按展示名找卡片的体验与程序按规范名无歧义寻址的可靠性 | 搜索不匹配展示名；或 lookup 也匹配展示名 | `AgentListHelper.java`, `AgentCatalogService.java` |
| D12 | `SELECT_SUMMARY` 投影 `displayName`/`publishedDisplayName`；导入保留 `display_name`；个人助手 fork 显式置 `null`；A2A Card、SubAgent 工具名、Trace `gen_ai.agent.name`、HubCatalog `path`、Workflow `agent_name` 明确保持规范 `name` 不变 | 保护所有机器协议、LLM 工具名与监控聚合口径的稳定性 | 把展示名透传到 A2A / SubAgent / Trace | `PgAgentDefinitionStore.java`, `PgAgentSummaryRow.java`, `AgentPortService.java`, `PersonalAssistantService.java`, `ProjectAnalysisService.java` |
| D13 | 本次**无 Flyway 数据库迁移**，字段存于 `app.agents.data` JSONB；D15 的全局唯一也先在应用层校验（跨 `name_key` 列与 JSONB `publishedName` 双键，单个唯一索引无法覆盖，且存量重复会使建索引失败）；预留后续 `reserved_name_key` 物理列 / 表达式索引 / 触发器方案供数据清洗后启用 | 与 `publishedName`/`description` 既有存储模式一致，旧数据自然兼容 `null`，部署零停机风险 | 立即新增物理列、触发器或唯一索引迁移 | 无迁移脚本 |
| D14 | 评估建议 `core-ai-frontend` 的类型定义、列表卡片、编辑器表单及 `unpublishedChanges` 纳入 P0 随后端同迭代交付，次要选择器页面放 P1 | 保证运营/研发可在控制台配置与预览 `display_name`，形成完整闭环 | 仅改后端不改控制台（用户无法可视化编辑展示名） | `client.ts`, `AgentEditor.tsx`, `AgentList.tsx`, `unpublishedChanges.ts` |
| D15 | **`name` 升级为平台级全局唯一身份（用户 2026-12-17 拍板「方案 A」）**：非 fork 的全部定义（`AGENT` + `LLM_CALL`）的归一化草稿名与已发布名构成全局保留名；草稿阶段即判重——`create`、`update`（改名，key 变化时）、`publish`、导入 `uniqueName` 与 fork 命名统一走全局冲突检查，冲突返回 409 `AGENT_NAME_CONFLICT`（通用文案，不暴露占用者）；个人助手 fork 不占用全局名、彼此可同名，但命名避开全局非 fork 名；不加 DB 唯一索引、不自动清洗历史数据 | 恢复「按 name 触发」的前提：任一调用者可见范围内同名至多一个，无需运行时猜；与 `display_name` 形成分工——`name` 是全局唯一身份、`display_name` 是自由展示；同时堵住 F2/F3 与跨 owner 同名 | 维持 per-owner 唯一 + 运行时 409 兜底（前提不成立）；仅在 publish 判重（「我的草稿名 = 别人已发布名」仍留到触发期 409）；立即加 DB 唯一索引（跨双键不可行 + 存量重复风险） | `AgentDefinitionService.java`, `AgentPublishService.java`, `AgentPortService.java`, `PersonalAssistantService.java`, `AgentDefinitionStore.java`, `PgAgentDefinitionStore.java`, `AgentNameUniqueness`（新，无状态工具） |

### 7.2 待用户确认事项

以下 4 项涉及产品语义取舍，请确认后即可按表拆分实施任务（原第 3 项已随 D15 关闭）：

1. **`display_name` 是否需要经过「发布（Publish）」才对外部卡片生效？（对应 D10）**
   - **选项 A（实时生效）**：编辑保存 `display_name` 立即对所有直连前端卡片生效，不走发布与质量门禁（需特判 `AgentPublishDrift` 以避免「有未发布变更但字段列表为空」的矛盾）。
   - **选项 B（参与发布快照，新增 `published_display_name`）**：与 `name`/`description` 行为一致，草稿修改后需发布才对外部生效。
   - **推荐：选项 B** — 与 `core-ai-server` 既有的发布冻结契约和 `has_unpublished_changes` 机制完全自洽，且已设计向后兼容哈希避免破坏存量发布收据。

2. **是否同步新增 `display_description`（用于将「面向用户的卡片简介」与「面向 LLM 的子 Agent 工具描述」分离）？（对应 D9）**
   - **选项 A（P0 不加）**：继续用 `description` 作为卡片副标题，仅新增 `display_name`。
   - **选项 B（P0 一并新增 `display_description`）**：新增可选可重复的展示简介，与 `display_name` 同生命周期管理。
   - **推荐：选项 A** — 现有 `description` 已是非唯一自由文本，多数业务卡片场景已够用，避免引入双描述维护成本。

3. **（已关闭 — 2026-12-17 用户选择方案 A 后由 D15 解决）按 name 触发命中多个调用者有权访问的同名 Agent 时，如何处理？（对应 D5）**
   - 全局唯一（D15）落地后，正常写入路径下不会产生 ≥2 个同名候选；本项不再需要产品取舍。
   - 仅作为历史遗留重名 / 并发绕过 / 个人 fork 同名等残余情形的兜底，保留**严格 409**：返回 `409 AMBIGUOUS_AGENT_NAME` 并列出调用者有权访问的候选 id，不静默猜测（与既有 `AgentHubService.resolveUnique` 和 CLI 行为一致）。

4. **是否顺带修复 `AgentHubService.summary` 对已发布 Agent 返回草稿实时 `name`/`description` 的既有不一致（F1）？**
   - **选项 A（顺带修复）**：统一改为使用 `CatalogAgent.name()` / `description()` / `displayName()`（已发布态返回已发布快照值），与搜索/lookup 匹配口径一致。
   - **选项 B（仅新字段按快照，旧字段保持现状）**：仅 `display_name` 走 `CatalogAgent.displayName()`，`name`/`description` 保持原逻辑不动。
   - **推荐：选项 A** — 消除「按已发布名搜到但卡片返回草稿名」的既有自相矛盾，且改动仅两行。

5. **`core-ai-frontend` 控制台的 `display_name` 编辑与卡片展示是否纳入本次 P0 同步交付？（对应 D14）**
   - **选项 A（纳入 P0）**：同期交付 `AgentEditor` 录入表单、`AgentList` 卡片展示与 `unpublishedChanges` 映射。
   - **选项 B（仅交付后端 API）**：前端改造延后至后续迭代，初期通过 API 维护 `display_name`。
   - **推荐：选项 A** — 避免后端上线后配置人员无法在控制台填写和预览展示名。

---

## 8. 主 Agent 源码复核意见（R 列表，2026-12-17）

复核方式：以基线 `aa0144dd2` 的源码为准，逐条核对本稿 §2–§4 引用的 `file:line` 与结论；产出方与复核方分离，以下意见只代表源码层面的核对结果，**不替代用户对 §7.2 五项产品取舍的确认**。

### 8.1 复核结论

- D1–D14 所依赖的关键锚点（路由、权限码、委派前缀、模块绑定顺序、`AgentNameKey.normalize`、`AgentDependencyAccessPolicy` 两个判定、`PgAgentDefinitionStore.SELECT_SUMMARY` 与 `find`、`QualityHashes.metadataHash` 的两个存量调用方、`AgentPublishDrift.changedFields`、`CatalogAgent` 名称回退、`PersonalAssistantService.resolve`、前端 `unpublishedChanges.ts` 存在性等）均与源码一致。
- 未发现需要推翻任何一条决策的硬伤；以下 R1–R3 为实施前应写清楚的实现细节，R4–R5 为低风险补充。

### 8.2 意见明细

| 编号 | 级别 | 位置 | 复核意见（含证据） | 建议处理 | 状态 |
| --- | --- | --- | --- | --- | --- |
| R1 | 中（实现陷阱） | §4.4.2「Agent 详情视图」行、§4.3 第 1 点、T-DN-05 | `AgentViewHelper.buildView` 会先经 `applyIdentity`（`AgentViewHelper.java:79-82,112-116`）写入 `catalogDisplayName(entity)`（已发布态取已发布快照名），随后 `buildDetailedView`（`AgentViewHelper.java:39-48`）只覆写了 `view.name`、`view.description` 为草稿实时值。若实现时只在 `applyIdentity`/`buildView` 填 `displayName`，详情接口返回的是已发布展示名而不是草稿值，编辑器保存前会展示旧值，T-DN-05/T-DN-06 的「详情 `display_name` 为新值」不成立。本稿 §4.4.2 文字上要求「填草稿 `entity.displayName`」，但未写明覆写点。 | 在 `buildDetailedView` 的 `view.description = entity.description;` 之后显式补 `view.displayName = entity.displayName;`（`publishedDisplayName` 仍由 `buildView` 填），并在 §4.4.2 该行写明「`buildDetailedView` 在 `buildView` 之后覆写草稿 `displayName`」。 | 待作者补充 |
| R2 | 中（规格不完整） | §4.4.2「Hub Catalog 快照与搜索」行、D11 | `AgentCatalogService.score`（`AgentCatalogService.java:170-182`）通过共享的 `ToolSearchScorer.match(name, description, serverName, query)`（`ToolSearchScorer.java:44-75`）打分，并按 token 叠加 `SKILL_NAME_HIT_SCORE = 5`（`:45,179`）。`ToolSearchScorer` 同时服务 MCP Hub 与 `activate_tools`，不宜为此改签名或字段权重。设计稿「与 `name` 同级或略低权重，token 命中 `displayName` 计为有效命中」无法直接落成代码。 | 不改 `ToolSearchScorer`；在 `AgentCatalogService.score()` 内增加 `DISPLAY_NAME_HIT_SCORE`（建议 8，介于 `DESCRIPTION_CONTAINS_TOKEN=2` 与 `TOOL_NAME_CONTAINS_TOKEN=10` 之间）常量，逐 token 计算 `displayHit = contains(agent.displayName(), token)`，`standardHit = standardHit \|\| displayHit`，命中时 `score += DISPLAY_NAME_HIT_SCORE`；是否对 `displayName.equalsIgnoreCase(query)` 追加精确相等奖励需在文中明确（建议追加，与 `NAME_EQUALS_QUERY` 同量级或减半）。同时补充 T-DN-07 的搜索断言。 | 待作者定稿 |
| R3 | 中（缺证据/语义分叉） | §3.2.2 步骤 3(b)、D5、T-TR-16 | 跳过「已被当前用户 fork 替代的模板」的规则缺少源码依据：个人助手 fork 名为 `<user>'s Assistant`（`PersonalAssistantService.java:162-164,291-292`），与模板自身 `name` 是否会同名无法从仓库确认（迁移与 Java 中均未找到 `default-assistant` 记录的名称种子）。另一方面 `PersonalAssistantService.resolve`（`PersonalAssistantService.java:71-81`）只按 id 映射：`resolve("default-assistant", userId)` 对已有 fork 的用户返回 fork id、无 fork 时首次调用会即时 fork；步骤 3(b) 会让「有 fork 的用户按模板名触发」得到 404，而按 id 触发却能正常工作。且步骤 3(e) 白名单校验的是模板 `id`，按 id 触发实际校验的是 fork `id`，两者口径不同。 | 二选一并写入设计：(a) 删除 3(b)，解析出模板 id 后交给 `AgentRunService.trigger` 既有的 `personalAssistantService.resolve` 处理，并把 3(e) 白名单校验改为针对 `resolve` 后的有效 id；或 (b) 保留 3(b) 但先给出线上 `default-assistant` 模板实际 `name` 的查询结果作为证据，并同步修正 T-TR-16 的期望（说明与按 id 触发故意不同）。 | 待作者处理 |
| R4 | 低（兼容性说明） | §3.4 D7、§5.1、D1 错误码 | 既有 `create` 重名抛裸 `RuntimeException`（`AgentDefinitionService.java:83-86`），改抛 `ConflictException` 后 `POST /api/agents` 重名场景对外由 HTTP 500 变为 409，属于客户端可见的行为变化，§5.1 未列；`ConflictException` 是 core-ng 的 `final` 类，仅有 `(message)`、`(message, errorCode)`、`(message, errorCode, cause)` 三个构造器（`core-ng/.../ConflictException.java:14-30`），D1/§3.2.2 的 `new ConflictException(msg, code)` 写法可用。全仓检索未发现断言旧异常文案的测试（仅主代码 `AgentDefinitionService.java:85` 一处文案）。另外 `AgentDefinitionService.java:311,325` 已用同类型异常表示「版本冲突」，两个 409 需可区分。 | §5.1 增加一条「创建/改名重名由 500 改为 409」的兼容性说明；为 `AGENT_NAME_CONFLICT` 与 `AMBIGUOUS_AGENT_NAME` 明确 `errorCode` 与消息模板，确保与既有 revision 冲突 409 文案不混淆；实现时沿用现有 `import` 而非 FQN。 | 待作者补充 |
| R5 | 低（可选） | §3.2.2 存储层查询 SQL | `lower(btrim(data ->> 'publishedName')) = ?` 与 Java `AgentNameKey.normalize`（`trim()` + `Locale.ROOT` 小写）并非严格等价：`btrim` 默认只去 ASCII 空格、不去制表符等空白，Postgres `lower` 受数据库 collation 影响。草稿名分支走写入时已归一化的 `name_key` 列，不受影响；发布名分支可能漏掉极端的首尾非空格空白名称。步骤 3(d) 的 Java 侧二次校验只能过滤已取回的候选，无法补回 SQL 漏掉的行。 | 保持 SQL 作为粗筛并在文中注明该边界；或对 `publishedName` 分支改为拉取同 `name_key` 索引行加粗筛的并集后再 Java 过滤（成本可接受）。同时把「历史 `name` 含非常规空白字符」并入 §5.5 第 2 条查询。 | 待作者判断 |

### 8.3 核对通过的关键锚点（摘要）

- `POST /api/runs/agent/:agentId/trigger` 为 5 段路由，新增 4 段 `POST /api/runs/agent/trigger-by-name` 无冲突；`AgentRunWebServiceImpl` 类级 `@PermissionsRequired(PermissionCodes.AGENT_VIEW)`；`SubUserDelegationResolver.DELEGABLE_PREFIXES` 含 `/api/runs`；`AgentRunService.trigger`（`run/AgentRunService.java:71-72`）首步即 `personalAssistantService.resolve(agentId, callerUserId)`。
- 模块顺序：`AgentDefinitionModule`（`ServerApp.java:184`）内 `PersonalAssistantService`（`:25`）先于 `AgentCallAccessPolicy`（`:32`）；`PermissionService` 由更早的 `SettingsModule`（`:139`）绑定。新服务绑定在 `AgentCallAccessPolicy` 之后可行。
- `AgentCatalogService.loadSnapshot` 走 `agentDefinitionStore.find(query)` 非 summary 分支（`PgAgentDefinitionStore.java:71-104`），返回完整 `data` JSON，新增 `AgentDefinition.displayName` 后 `CatalogAgent.definition()` 自动携带，无需额外投影；只有 `SELECT_SUMMARY` 路径需要按 D12 补两列。
- `ProjectBuiltinAgents` 的名称均为小写常量（`ProjectBuiltinAgents.java:24-27`）且 `nameKey = name`（`:209-210,231-232`），`reportRendererDefinition` 为已发布 `AGENT` 且带 `publishedConfig`（`:204-223`），按 `name_key` 可被解析到，与按 id 可达范围一致；`ProjectAnalysisService.applyBuiltinQualityGate`（`:224-226`）需要补写 `publishedDisplayName`（稿中 §4.4.1 已列）。
- 前端 `core-ai-frontend/src/pages/agents/unpublishedChanges.ts` 存在；`AgentEditor.tsx` 存在 `agentUpdatePayload`（`:92`）与 `NEW_AGENT_SKELETON`（`:22`）；`AgentList.tsx:420` 直接渲染 `a.name`，`AgentEditor.tsx:2413` 渲染已发布名称。

### 8.4 备注

- 以上 R 列表由主 Agent 追加，设计作者（agy）尚未逐条回填处理结果；表中「状态」列留给作者/用户更新。R4 涉及的兼容性说明已在 §5.1 补充；R5 的归一化边界已在 §3.4.3 写明粗筛 + Java 复核。
- §7.2 的 4 项产品取舍仍未确认，确认前不进入实现阶段。

### 8.5 用户决策记录（2026-12-17）

- 针对「publish 后的 Agent 也可以重名、按 name 触发前提不成立」的质疑，主 Agent 核对源码确认：`create` 仅同 owner 原值判重（`AgentDefinitionService.java:82-86`）、`update` 不判重、`publish` 不判重（`AgentPublishService.java:53`）、`V16__agents.sql:19-22` 无唯一索引、`AgentCatalogService.java:92` 注释明确 per-owner only、`AgentHubService.java:100-113` 的 `resolveUnique` 正是为 409 准备。
- 用户选择 **方案 A：`name` 升级为平台级全局唯一身份**，由 `display_name` 承担可重复展示。已写入 §3.4 与 D15；默认采纳推荐的「草稿阶段即全局判重（`create`/`update`/`publish` 都查）」。同时将判重范围扩展到 `AGENT` + `LLM_CALL` 共用的 `app.agents` 名字空间（依据 `AgentCatalogService.visibleRunnable` 同时返回两类），如用户只希望约束 `AGENT` 需再调整。
- §7.2 第 3 项随之关闭；第 1、2、4、5 项仍待用户确认。R1–R3 仍待作者回填。
