# 外部 Agent 所提 core-ai 三条架构痛点独立评审

> 评审口径：仅基于当前工作区源码、文档与 Git 历史核查；不改代码、不跑构建。判定采用 `成立 / 部分成立 / 不成立 / 已过时`，严重度采用 `高 / 中 / 低`。

## 1. 结论摘要

- **说法 1（core-ai-server 单体包膨胀）**：**部分成立（中）**——体量与无自动边界门禁属实，但真正痛点在「核心运行时反向依赖上层产品域 + 模块强顺序装配」，而非单体进程部署本身。
- **说法 2（存储迁移过渡期 + core-ng 胶水成本）**：**部分成立，且核心前提已过时（低）**——Mongo 与 Redis 运行时已在 2026-11-30 彻底移除，外部评审被过时文档与死字段误导；core-ng DTO 约束确实带来轻量样板，但远非核心瓶颈。
- **说法 3（异步 Run 缺事件驱动闭环）**：**部分成立（中）**——对外轮询是有意写入契约的取舍且平台并非零队列基建，但 `AgentRun` 确无终态事件/回调闭环与崩溃重放，且内部 Workflow 也在占线程轮询。
- **总评**：这三条**一半被严重过时的文档和表层目录观感误导**（尤其说法 2），**一半指出了真实存在但归因跑偏的结构性短板**（说法 1 的反向依赖与装配脆弱性、说法 3 的内部阻塞轮询与内存队列不抗崩溃）。

## 2. 逐条评估

### 2.1 说法 1：core-ai-server 单体包膨胀严重

- **判定**：`部分成立` | **严重度**：`中` | **影响面**：代码演进、模块测试装配、局部拆分成本与新功能回归范围（暂非线上可用性瓶颈）。
- **事实核查**：
  - **成立**：`settings.gradle.kts:1-6` 中服务端业务集中在单个 `core-ai-server` 模块（仅迁移脚本拆为 `core-ai-server-db-migration`）；`core-ai-server/src/main/java` 共 1,781 个 Java 文件、149,337 行；`ai.core.server` 顶层目录 **67** 个，顶层 `*Module.java` **79** 个（含子包共 **101** 个）。
  - **成立**：所有模块在 `ServerApp.java:48-256` 串行加载，因 core-ng `bind()` 立即解析 `@Inject`，顺序强敏感（见 `ServerApp.java:55,75,77,162,218,230`）；`wireQualityGate()`（`ServerApp.java:259-276`）甚至需用 setter 注入加 `catch (Error)` 吞掉 `"can not find bean"` 来绕过装配时序。
  - **成立**：全仓无 ArchUnit 等包边界自动校验（检索 `ArchUnit|archunit|ArchTest|PackageCycle` 为 0 命中）。
  - **成立（关键实证）**：核心运行时已直接反向依赖上层产品域——`AgentRunner.java:21,86` 注入 `sandboxhub.RunAgentRegistry` 与 `project.ProjectArtifactBinder`；`AgentRunBuilder.java:26-27,141` 注入 `DatasetService`/`DatasetRecordService`/`ProjectArtifactBinder`；`AgentSessionManager.java:10-11,31-32`（448 行、38 个 `@Inject`）依赖 `dataset` 与 `skillhub`；`SubAgentAssembler.java:13-14` 依赖 `dataset`。
  - **被忽略的设计决策**：`docs/cn/design-server-architecture.md:5-11` 明确将其定位为统一运行时平台；`docs/cn/design-workflow-engine.md:448` 已设计「单体内同契约进程内调用，未来按需换远程调用」的渐进边界，但文档确未定义守边界机制。
- **推理评估**：从「67 个平铺包」直接推出「同一进程部署不可持续」**不成立**（单体减少跨进程运维与分布式一致性开销）；但从「无自动门禁 + 反向依赖已出现 + 101 个 Module 手工排绑定顺序」推出「拆分与回归成本持续上升」**成立**。债落在**代码边界治理与装配层**，不在部署拓扑层。
- **被夸大 / 被低估**：被夸大的是「混在同一进程」本身；被低估的是**核心层反向耦合上层业务**以及 `ServerApp.wireQualityGate()` 式装配脆弱性。

### 2.2 说法 2：存储迁移过渡期 + core-ng 胶水成本

- **判定**：`部分成立`（存储迁移前提**已过时**，core-ng 样板**局部成立**） | **严重度**：`低` | **影响面**：主要为团队/外部评审的认知误导成本，以及少量 API DTO 编写摩擦。
- **事实核查**：
  - **不成立（已过时）**：Mongo 迁移并非「过渡期」。commit `5dd11f659`（2026-11-30 14:20）与 `3b556dad2`（2026-11-30 14:59）已删除 Mongo 启动路径、74 个 `Mongo*` 存储、103 个 `SchemaMigration`、165 个文件上的 Mongo 注解及 `core-ng-mongo` 依赖；`sys.properties:71-72` 与 `ServerApp.java:102-107` 强校验仅允许 `sys.store.mode=pg`。`core-ai-server/src/main/java` 中 `core.framework.mongo` 为 0，全仓仅构建外临时文件 `.core-ai/tasks/G1DevCopyTest.java:34-36` 残留 3 行。
  - **不成立（已过时）**：`AgentDefinition` 不再用 Mongo 租约模拟 CAS。`PgAgentDefinitionStore.java:272-284` 的 `replaceIfRevision` 是原生 SQL CAS（`WHERE id = ? AND COALESCE((data ->> ?)::int, 0) = ?`）并把 lease 字段置 null；但 `AgentDefinition.java:35-43` 仍残留 `writeLeaseToken`/`writeLeaseExpiresAt`/`lastWriteToken` 死字段与过时注释。
  - **不成立（已过时）**：PG 命令队列已上线（`PgCommandQueue.java:14-110`、`PgCommandConsumer.java:12-100`、`PgOwnershipStore.java:11-72`），Redis 运行时已下线，仅 `docs/cn/design-command-queue-postgres.md:5` 与 `PgCommandConsumer.java:7-8` 注释未更新。
  - **部分成立**：core-ng `ClassValidator` 确实禁止 WebService DTO 使用 `Map<String, Object>`，动态字段需退化为 JSON `String`；但服务端内部仍广泛使用 `Map<String, Object>`（如 `HubDatasetService.java:73`），`JsonUtil` 462 次调用多来自 PG JSONB 序列化而非 DTO 限制。镜像枚举方面，`@MongoEnumValue` 已全仓清零，仅剩 2 个枚举用 `@DBEnumValue`（`SpeechVoiceStatus.java:11-24`、`SpeechVoiceConsentStatus.java:11-18`）；`core-ai-api` 侧 11 个 `*View` 枚举与 `api.server.run.RunStatus` 亦承担跨模块 API 契约隔离职责，但 4 个文件（如 `MemoryLayerView.java:6-7`）注释仍错写 `@MongoEnumValue` 冲突。
- **推理评估**：把过时文档（`docs/cn/design-mongo-decommission.md:3-19`、`AGENTS.md:35,56-73`）和 3 个死字段当成「双存储过渡期」的推理**不成立**；core-ng 强类型约束属框架显式取舍，带来的样板可控。当前真正的债落在**文档/注释与代码脱节的认知成本**，以及迁移留下的 JSONB 双写惯性。
- **被夸大 / 被低估**：被严重夸大的是「Mongo/PG 过渡期仍在持续」和「强制镜像枚举泛滥」；被低估的是**过时文档对新成员与外部 agent 的误导破坏力**。

### 2.3 说法 3：异步 Run 缺事件驱动闭环

- **判定**：`部分成立` | **严重度**：`中` | **影响面**：外部编排系统集成体验（无回调/事件推送）、Run 崩溃恢复语义，以及内部 Workflow/同步调用线程池利用率。
- **事实核查**：
  - **成立**：`AgentRunner.java:51-67,134-179` 采用进程内固定 10 线程、`ArrayBlockingQueue(500)` backstop 加 `RunQueueAdmission` 返回 429；`AgentRun` 虽落 PG（`PgAgentRunStore.java:60-166`），但待执行队列在进程内存中。ownership lease 每 30s 续期仅用于路由 sandbox hub 调用（`AgentRunner.java:57-58,274-285`），**不是**崩溃重放；Pod 宕机后 `PENDING`/`RUNNING` 不会被其他 Pod 接管，只等 30 分钟后被 `StaleRunCleanupService.java:32-76`（`TraceModule.java:85-86` 每 10 分钟调度）对账或标 `FAILED`。
  - **成立**：对外 `AgentRunWebService.java:23-38` 仅提供 `POST .../trigger`（202）和 `GET /api/runs/:id`，`TriggerRunRequest.java:10-16` 无 `callbackUrl`，无 Outbox 或终态 Webhook 推送；另提供同步 `POST /api/agents/:id/call`，本质也是占 HTTP 线程每秒轮询 PG 最长 600s（`AgentRunService.java:41-43,158-181`）。
  - **被忽略的设计与已有能力**：`docs/cn/design-server-architecture.md:37-43` 与 `docs/cn/api-user-integration-guide.md:417` 明确将「202 + 轮询（建议 ≥2s）/ 交互走 SSE」作为有意契约；平台内部已有 PG 持久队列（`PgCommandQueue.java`）、跨 Pod SSE 转发（`EventPublisher.java:38-85`）、Workflow 租约恢复（`WorkflowRunnerJob.java:41-88`）与子 workflow `wakeParent`（`WorkflowRunner.java:216-247`）；进程内 wait barrier P1–P3 已落地，P4/P5 跨 Pod 持久 continuation 明确延期（`docs/cn/design-agent-async-wait-barrier.md:5,462-465`）。
  - **关键实证（内部同样在轮询）**：Workflow 的 AGENT/LLM 节点经 `StoreAgentRunGateway.java:43-47,107-120` 以 500ms 轮询 PG（最长 2h），期间占住 `WorkflowRunner.java:42,52` 仅 8 线程的 `nodePool`。
- **推理评估**：说平台「缺事件基础设施、疏忽了轮询问题」**不准确**；但从「外部业务编排需高可靠终态推送、且当前 Run 终态既无持久事件也无崩溃接管」出发，结论**成立**。债落在**运行时调度可靠性**（内存队列不抗宕机）与**内外编排集成层**（均靠轮询等终态）。
- **被夸大 / 被低估**：被夸大的是「从零缺队列基建」；被低估的是**内部线程耗尽风险**（Workflow 8 线程 `nodePool` 与 HTTP 线程均被轮询长占）及 `trigger()` 同步建沙箱问题。

## 3. 说法与代码事实对照表

| 说法 | 核查结果 | 判定 | 关键证据 |
|---|---|---|---|
| 1. `ai.core.server` 顶层 60+ 包平铺、单进程承载过多边界 | 顶层实为 67 包 / 101 个 Module / 149k 行，无自动边界校验且核心层已反向依赖上层产品域；但单体部署本身系有意取舍 | 部分成立 | `ServerApp.java:48-276`；`AgentRunner.java:21,86`；`AgentSessionManager.java:10-11,31-32`；`docs/cn/design-workflow-engine.md:448` |
| 2. Mongo/PG 迁移过渡期 + Mongo 租约 CAS + core-ng 胶水多 | Mongo 与 Redis 运行时已删净，`replaceIfRevision` 已是 SQL CAS；仅剩死字段、过时文档及局部 DTO/JSON 与 2 个 `@DBEnumValue` 约束 | 部分成立（主前提已过时） | commit `5dd11f659` / `3b556dad2`；`sys.properties:71-72`；`PgAgentDefinitionStore.java:272-284`；`AgentDefinition.java:35-43`；`SpeechVoiceStatus.java:11-24` |
| 3. 异步 Run 靠内存线程池 + 轮询，缺持久事件/Outbox 回调 | 内存队列 + 对外轮询属实且无回调/Outbox；但轮询已写入契约、PG 队列与 Workflow `wakeParent` 已存在，反而是内部 Workflow 也在占线程轮询 | 部分成立 | `AgentRunner.java:51-67,134-179`；`TriggerRunRequest.java:10-16`；`StoreAgentRunGateway.java:43-47,107-120`；`PgCommandQueue.java:14-110`；`StaleRunCleanupService.java:32-76` |

### 主 agent 事实修正

1. **说法 1 计数偏差**：主 agent 报顶层目录 64 个、顶层 `*Module.java` 77 个；源码实测为 **67** 个顶层目录、**79** 个顶层 `*Module.java`（全模块含子包共 **101** 个）。
2. **说法 1 `ServerApp` 行号与模块边界**：模块绑定并非始于 `ServerApp.java:138`，在 `initialize()` 第 `54-90` 行已先串行加载 30+ 个 Store/核心模块；`load*` 方法止于第 `256` 行，`259-276` 行是 `wireQualityGate()`。另 `settings.gradle.kts:5` 已把 `core-ai-server-db-migration` 拆出独立模块。
3. **说法 2 枚举数与约束细节**：`ai.core.server.domain` 下实测为 **22** 个 enum（21 个顶层 + `GeminiFile.GeminiFileState`），非 23 个；`@MongoEnumValue` 虽删，但 core-ng 的 `@DBEnumValue` 同样与 `@Property` 互斥（`SpeechVoiceStatus.java:6-24`、`SpeechVoiceConsentStatus.java:11-18`）；`AgentDefinition.java:43` 除两个 lease 字段外还残留死字段 `lastWriteToken`。
4. **说法 3 注释冲突裁决**：`StaleRunCleanupService`（自 2026-09-23 commit `a29170313` 起已上线，由 `TraceModule.java:85-86` 每 10 分钟调度）是现网事实，**`StoreAgentRunGateway.java:45-46` 称「AgentRunner has no reaper」的注释错误**；且其第 `118` 行按 `startedAt > 1800s` 一刀切判死，与 `StaleRunCleanupService.java:70-80` 基于 `trace.updatedAt` 的活性判定冲突。

## 4. 被遗漏的真实债务

1. **文档与代码真相系统性漂移**：`AGENTS.md:35,56-73`、`docs/cn/design-mongo-decommission.md:3-19`、`docs/cn/design-server-architecture.md:104,357,412`、`docs/cn/design-workflow-engine.md:88,294,450`、`docs/cn/design-command-queue-postgres.md:5` 与 `WorkflowRunner.java:32-34`、`PgCommandConsumer.java:7-8` 仍把已下线的 Mongo/Redis 当现网事实（连 `docs/cn/design-server-wiki-memory.md:57` 都要单列勘误）。
2. **核心运行时反向耦合产品域与装配补丁**：`AgentRunner.java:21,86`、`AgentRunBuilder.java:26-27,141`、`AgentSessionManager.java:10-11,31-32`（38 个 `@Inject`）反向依赖 `project`/`dataset`/`skillhub`/`sandboxhub`；`ServerApp.java:259-276` 靠 setter + `catch (Error)` 维持启动。
3. **PG 存储遗留大量「文档库式」JSONB 双写**：90 个 `Pg*Store` 中 47 个将实体整包序列化为 `data::jsonb` 并与索引列冗余双写（如 `PgAgentRunStore.java:25-48,70-85`、`PgAgentDefinitionStore.java:262-284`），字段演化需人工保持列与 JSONB 一致。
4. **Workflow 节点池被 AGENT 子 Run 轮询长占且判死逻辑误杀长任务**：`WorkflowRunner.java:42,52` 仅 8 个 `nodePool` 线程，`StoreAgentRunGateway.java:43-47,107-120` 占线程每 500ms 轮询最长 2h，且 1800s 硬阈值可能误杀正常长跑子 run。
5. **`trigger()` 在 HTTP 线程同步建沙箱且 Run 内存队列不抗崩溃**：`AgentRunner.java:142-164` 在 `runAsync` 前同步执行 `sandboxService.createSandbox(...)` 阻塞 202 响应；内存队列中的 `PENDING` 在 Pod 宕机后不会重放。
6. **`WorkflowRunner` 缺优雅停机钩子且同步 `/call` 占 HTTP 线程轮询**：`AgentRunnerModule.java:34` 已注册 `onShutdown`，但 `WorkflowModule.java:93-98` 未清理 `WorkflowRunner` 三个线程池；`AgentRunService.java:158-181` 的 `call()` 阻塞 HTTP 线程每秒轮询 PG 最长 600s。

## 5. 修正版表述

1. **包边界与装配耦合**：`core-ai-server` 当前以单模块承载 67 个顶层包、101 个 Module（约 14.9 万行），核心问题并非单体部署本身，而是缺少包依赖门禁导致 `run`/`session`/`agent` 等核心运行时已反向注入 `project`/`dataset`/`skillhub`/`sandboxhub`，且 `ServerApp` 高度依赖脆弱的手工加载顺序与 `wireQualityGate` 补丁。随着上层产品域继续扩张，回归半径和未来按需拆边界的成本会显著上升。
2. **迁移收尾残留与局部样板**：MongoDB 与 Redis 运行时已完全退场，当前不再处于双存储过渡期，真正的债务是 `AGENTS.md`、架构设计文档及 `AgentDefinition` 死字段尚未同步收口，造成持续的认知误导；此外 47 个 `Pg*Store` 沿用 JSONB+拆列双写，叠加 core-ng WebService DTO 禁用 `Object` 与 `@DBEnumValue`/`@Property` 互斥，带来局部但可控的样板成本。
3. **异步 Run 闭环与内部轮询瓶颈**：异步 `AgentRun` 目前依赖进程内 10 线程池与内存队列，既无崩溃重放也无终态 Outbox/Webhook 回调，对外仅靠契约化的 `GET /api/runs/:id` 轮询；更紧迫的是，平台内部 Workflow 的 AGENT 节点（占 8 线程 `nodePool`）与同步 `/call` 接口也同样在阻塞轮询 PG，复用现有 PG 队列/唤醒范式补齐 Run 终态事件将同时缓解内外编排瓶颈。

## 6. 优先级建议

> **区分原则**：「值得做」= 投入小、立刻消除误导/生产风险或阻断腐化；「只是看起来该做」= 收益模糊但改动面巨大（如当下把 `core-ai-server` 拆微服务、为 47 个 JSONB Store 全面关系范式化、重写所有镜像枚举）。

### P0（立刻值得做：止血与纠偏）

1. **同步清理过时文档与死字段**（`AGENTS.md`、`design-mongo-decommission.md`、`design-server-architecture.md`、`design-command-queue-postgres.md`、`AgentDefinition` 三个 lease 死字段、`StoreAgentRunGateway` 错误注释）。
   - *为什么现在做*：成本极低，立刻消除对团队和 AI 评审者的持续误导。
   - *最小验证方式*：全文检索 `sys.mongo.uri`、`core-ng-mongo`、`writeLeaseToken` 与「has no reaper」，确认仅保留在历史归档章节。
2. **修复 `StoreAgentRunGateway` 1800s 误杀逻辑与 `WorkflowRunner` 停机钩子**。
   - *为什么现在做*：直接修补与 `StaleRunCleanupService` 的语义冲突及 Pod 滚动升级时的线程池泄漏。
   - *最小验证方式*：单测覆盖子 run 运行超 30 分钟但 trace 活跃时不误判失败，以及模块 shutdown 时三池有序退出。

### P1（短期值得做：守住边界与补齐闭环）

1. **引入轻量包边界测试（如 ArchUnit）并冻结核心层反向依赖**。
   - *为什么现在做*：不拆服务也能低成本阻止 `run`/`session`/`agent` 继续新增对 `*hub`/`project`/`dataset` 的依赖，把当前 4 处反向依赖登记为 baseline 逐步反转。
   - *最小验证方式*：新增 1 个架构单元测试，故意在 `ai.core.server.run` 引入新 `dataset` import 时失败、回退即过。
2. **在 `AgentRunner` 终态落库后补齐事件通知/回调扩展点（优先解耦内部 Workflow 轮询，再按需开放外部 Webhook/Outbox）**。
   - *为什么现在做*：先让 Workflow AGENT 节点像子 workflow `wakeParent` 一样异步唤醒（释放 8 线程 `nodePool`），再用同一终态表/事件支撑外部编排方。
   - *最小验证方式*：集成测试验证 AGENT 节点等待期间不占 `nodePool` 线程，子 run 终态后自动唤醒父 workflow。
3. **将 `AgentRunner.run()` 中的 `createSandbox` 移出 HTTP 同步路径（或明确异步化）**。
   - *为什么现在做*：避免慢沙箱拉起拖慢 `202 Accepted` 响应并耗尽 HTTP 工作线程。
   - *最小验证方式*：模拟慢沙箱创建，验证 `POST /api/runs/agent/:id/trigger` 在毫秒级返回 202。

### P2（按需演进；以下「只是看起来该做」当前不建议启动）

1. **暂不拆分 `core-ai-server` 为多进程微服务**：在包边界尚未清零反向依赖前拆服务只会把代码耦合变成分布式 RPC 耦合；先用 P1 守住包边界。
   - *为什么现在不做 / 最小验证方式*：待某域（如 `evaluation`/`workflow`）出现独立扩缩容指标瓶颈时再拆，以资源监控数据为触发门禁。
2. **暂不全量重构 47 个 JSONB `Pg*Store` 与现存 `*View` 镜像枚举**：运行稳定且收益低于回归风险，仅对新建表与新枚举遵守纯 PG 规范即可。
   - *为什么现在不做 / 最小验证方式*：以 PR 审查清单约束新增 Store 不再引入无必要的 JSONB 整包双写。
3. **按需评估 `AgentRun` 持久任务队列（替代内存 `ArrayBlockingQueue`）**：仅当线上出现频繁发版/抢占导致大量 `PENDING` 丢失且调用方不接受重试时再引入，可复用 `PgCommandQueue` 的 `FOR UPDATE SKIP LOCKED` 模式。
   - *为什么现在不做 / 最小验证方式*：先统计线上 30 天因 Pod 重启导致的 `run interrupted` 占比，超阈值再立项。

## 7. 未核实 / 不确定项

1. **未执行任何构建、单测或运行时压测**：未实测 101 个 Module 的冷启动耗时、`AgentRunner`（10 线程）与 `WorkflowRunner`（8 `nodePool` 线程）的线上饱和度，以及轮询对 PG 的实际 QPS。
2. **未生成全仓 67 个包的完整依赖图**：仅定向核查了 `run`/`session`/`agent` 对上层产品包的反向依赖，未穷举所有包之间的环依赖数量。
3. **未核实外部消费方（如 Marketing Studio）的真实需求**：不掌握其并发量、超时预算与是否已接受现有 2s 轮询契约，无法替代业务方拍板 Webhook/Outbox 的排期紧迫度。
4. **未核实 K8s / dev / UAT / prod 运行态与 env 仓库**：未确认 MongoDB/Redis 基础设施实例是否已物理摘除，以及 `design-mongo-decommission.md` 中 UAT 热 span 归档与 env 分支的后续执行情况。
5. **未逐一审计 47 个 JSONB `Pg*Store` 的 SQL 索引与执行计划**：仅确认了数量与典型双写模式，未评估具体慢查询风险。
