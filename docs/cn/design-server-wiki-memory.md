# core-ai-server 采用 LLM Wiki 式记忆机制 — 技术设计文档

- **文档版本**：v0.1
- **日期**：2026-12-08
- **状态**：Tech Design（待架构评审，尚未落地代码）
- **适用模块**：`core-ai`、`core-ai-api`、`core-ai-server`、`core-ai-server-db-migration`、`core-ai-frontend`（配套展示）
- **输入依据**：
  - 仓库源码核实（基线目录 `D:/core-ai`，最新 Flyway 迁移 `V70__sandbox_events.sql`）
  - `docs/cn/design-memory-metrics.md`（v1.1，LLM Wiki Memory 指标体系与采集设计）
  - `docs/cn/analysis-memory-metrics.md`（漏斗模型与 D1–D21 决策台账）
  - `docs/cn/design-default-assistant-fork.md`（Personal Assistant 懒 Fork 与按用户隔离）
  - `docs/cn/design-autonomous-dev-agent.md`（自主开发 Agent 与持久化 Workspace 边界）
  - `docs/cn/design-mongo-decommission.md`（PostgreSQL 单存储现状）
  - `docs/cn/design-agent-publish-quality-gate.md`（发布门禁与能力投影 parity 约束）

---

## 1. 摘要、目标与非目标

### 1.1 核心结论摘要（评审速览）

1. **存储选型（D1）**：以 **PostgreSQL 虚拟 Wiki 文件系统**（`app.wiki_memory_pages` + `app.wiki_memory_page_revisions`）为唯一事实源（SoT），**不以 Workspace PVC 或对象存储为主存储**。原因：server 已完全去 Mongo/Redis 仅保留 PG，且并非所有 Agent 启用了 Workspace；Workspace 存在 15 分钟休眠、单写者 RWO PVC 租约与 Reset 删卷风险；对象存储缺乏条件写（`If-Match`）与前缀列举。PG 方案天然支持跨 Pod 强一致、乐观锁 CAS、单事务索引同步、版本历史与 30 天软删除墓碑。
2. **工具面与安全边界（D5）**：服务端 **严禁复用原始 `write_file`/`edit_file`/`read_file` 读写记忆**（无沙箱时会直读写宿主机磁盘形成任意文件读写漏洞，有沙箱时会被 `WorkspaceSandbox` 拦截改道到 `/workspace`）。服务端通过 **免沙箱拦截的专用 Wiki 工具集**（`wiki_read`/`wiki_list`/`wiki_search`/`wiki_write`/`wiki_edit`/`wiki_delete`/`save_user_memory`/`extract_memory_now`/`add_knowledge_log`/`get_memory_extraction_spec`）直接操作 PG，并强制正则路径白名单杜绝路径穿越。
3. **与既有 PG 记忆关系（D2）**：采用 **单 Agent 单引擎分阶段替代**（`MemoryEngineMode = LEGACY_PG | WIKI`），**禁止双写、禁止同 Agent 双引擎并存注入**。保留并扩展 `AgentMemoryExperimentConfig`/`Run` 以支持 `LEGACY_PG` vs `WIKI` A/B 对比；保留 `search_sessions`/`read_session` 替代 CLI 的 `episodes/`；通过一次性确定性迁移器将 `KNOWLEDGE`/`METHODS` 迁入 Wiki 页面，`TRAJECTORIES` 随 90 天保留期自然过期。
4. **作用域与多用户隔离（D3）**：采用两层模型——`AGENT` 作用域（按 `agent_id` 隔离，对应项目知识库）与 `USER` 全局作用域（按 `user_id` 隔离，对应 `~/.core-ai/MEMORY.md`）。共享系统 Agent（`systemDefault=true`）、Workflow 私有快照、Eval/Comparison 快照强制关闭记忆；非 owner 调用他人共享 Agent 时 `AGENT` 记忆仅只读、禁止写入，杜绝跨用户数据污染。
5. **注入与 Prompt Cache 保护（D4）**：将 `MdMemoryRenderer`（`compactIndex` + 预算规则）下沉至 `core-ai` 共享，新增**单行最大 220 字符硬上限**修复单行挤爆索引段的缺陷；服务端会话**默认不在会话中途原地篡改 `messages[0]`** 以保护 LLM Prefix Prompt Cache，仅在会话首轮、会话重建与压缩完成后刷新 `<memories>`。
6. **多 Pod 抽取与可观测闭环（D6、D7）**：以 PG 持久化游标（`app.wiki_memory_extraction_cursors`）+ PG 任务队列（`app.wiki_memory_jobs`，`FOR UPDATE SKIP LOCKED` + per-`agent_id` TTL 租约）替代 CLI 进程内 `WeakHashMap` 与 server 现有无锁 `AgentMemoryConsolidationJob`；抽取与维护通过真实 `Agent` + OTel `AgentTracer` 执行并保留 `agentId`/`userId`/`sessionId` 归因；复用 `design-memory-metrics.md` 全部 W/I/R/C/U/H 指标编号，落 PG 事件表 + 日聚合表。

### 1.2 目标（Goals）

1. **能力对等**：让 `core-ai-server` 上开启记忆的 Agent（Personal Assistant、用户自建 Agent、自主开发 Agent 等）具备与 CLI/Desktop 同构的 LLM Wiki 记忆能力（文件化目录视图、可由模型直接增删改、索引导航、自动抽取与 Curator 治理闭环）。
2. **多 Pod 正确性**：彻底解决跨 Pod 一致性、并发写覆盖、后台抽取重复执行、Pod 重启丢失抽取游标等问题。
3. **公共内核复用**：将存储无关的 Markdown 渲染、索引压缩/对账、路径校验、Frontmatter 解析下沉至 `core-ai`，避免 CLI 与 Server 长期分叉。
4. **可度量与可平滑演进**：通过既有实验框架可量化对比 `LEGACY_PG` vs `WIKI`，支持单 Agent 灰度切换与分钟级回滚。
5. **绝对失败隔离**：记忆子系统任意故障（DB 慢/断、抽取模型限流、指标积压）不得阻断或失败主 Agent 对话与任务执行。

### 1.3 非目标（Non-Goals）

1. **不做多租户（`tenant_id`）重构**：当前 `core-ai-server` 仅存在 `userId` 无 `tenantId`（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/domain/AgentDefinition.java:15-16`），本设计沿用现有用户归属模型，仅保留未来扩展点。
2. **不做 PG 与 Workspace PVC 的双向文件同步**：双向同步在 RWO 卷休眠/重置下必然产生脑裂；Workspace 只读导出仅作为 Phase 4 可选增强。
3. **不在 Phase 0–3 引入 `pgvector` 或外部向量数据库**：Wiki 记忆以「推（索引/最近页）+ 拉（`wiki_read`/`wiki_search`）」为主，服务端先用现有 `pg_trgm`（`D:/core-ai/core-ai-server-db-migration/src/main/resources/db/migration/V13__chat_messages.sql:22` 已启用）满足关键词搜索；是否引入语义检索留待容量曲线（`I8`）实测后再决定。
4. **不改造 `core-ai` SDK 既有向量记忆包（`ai.core.memory.Memory/MemoryStore`）**：该包服务于外部 SDK 用户，与 Wiki 记忆正交，新增接口放在独立子包 `ai.core.memory.wiki`。
5. **不给系统共享 Agent 开启记忆**：`default-assistant` 模板、`agent-builder`、`llm-call-builder`、`builtin-project-*` 保持强制关闭记忆。

---

## 2. 现状核实（源码证据与差异勘误）

本节所有事实均于 2026-12-08 在 `D:/core-ai` 源码中逐行核实。

### 2.1 与前期背景认知的关键差异（勘误表）

核实源码后发现 **6 项与早期认知/文档不一致的事实**，本设计严格以当前源码为准：

| # | 早期认知 | 源码核实结果 | 源码证据 |
|---|---|---|---|
| 1 | `AGENTS.md` 与早期设计文档仍提及 MongoDB、`ServerApp.registerMongo()`、`ServerModule.bindService()` 与 Redis | **MongoDB 与 Redis 运行时已彻底下线**。`ServerApp.verifyStoreMode()` 对非 `sys.store.mode=pg` 直接抛出 `Error`；`core-ai-server/src/main/java` 中零 `core.framework.mongo` / `org.bson` / `redis` 引用；无 `ServerModule.java`，改为 `ServerApp` 顺序加载各模块化 `*Module` | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/ServerApp.java:48-107,138-255`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/StartupDependencyCheck.java:31-65`；`D:/core-ai/core-ai-server/src/main/resources/sys.properties:71-72` |
| 2 | `AgentMemoryStoreModule` / `MemoryModule` 位于 `memory/`；`KnowledgeType` 位于 `experiment/`；`MemoryPolicy` 位于 `memory/` | 实际包路径：`AgentMemoryStoreModule` 与 `MemoryModule` 在 `ai.core.server`；`KnowledgeType` 在 `ai.core.server.memory`；`MemoryPolicy` 在 `ai.core.server.memory.experiment` | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/AgentMemoryStoreModule.java:1-18`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/MemoryModule.java:1-56`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/KnowledgeType.java:1-35`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/experiment/MemoryPolicy.java:1-28` |
| 3 | 认为 `AgentSessionManager` 与 `SessionRebuildManager` 与 `AgentRunBuilder` 注入守卫一致 | **存在既有缺陷**：`AgentRunBuilder` 检查了 `AgentMemoryService.memoryEnabled(enableMemory)`，但 `AgentSessionManager` 与 `SessionRebuildManager` 调用 `prepareAndRecord` / `prepareInjection` 前**未检查 `memoryEnabled`** | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunBuilder.java:189-191`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java:245-247`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionRebuildManager.java:275-282` |
| 4 | 认为 `AgentMemoryConsolidationJob` 受单 Pod 保障 | **存在多 Pod 竞态缺陷**：`AgentMemoryMaintenanceJob` 通过 `TaskRunner` 保证单 Pod 执行，但 `AgentMemoryConsolidationJob` 直接作为 `core.framework.scheduler.Job` 每小时触发，**无任何跨 Pod 锁、租约或事务游标声明**，多副本会并发重复抽取并覆盖游标 | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/MemoryModule.java:33-54`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryConsolidationJob.java:52-191`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryMaintenanceJob.java:19-39` |
| 5 | 认为 `AgentMemoryWebServiceImpl` 已补齐完整归属权限校验 | **存在两处权限漏洞**：`deleteMemory(agentId, memoryId)` 校验了 `agentId` 访问权但删除时未校验 `memoryId` 归属于 `agentId`；`deleteExperimentConfig` 注解为 `@PermissionsRequired(EXPERIMENT_VIEW)` 而非写权限；`listRuns`/`listConfigs` 在无 `agentId` 参数时跨全部 Agent 返回 | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryWebServiceImpl.java:161-169,207-211,231-243,256-273` |
| 6 | 认为发布质量门禁（`EffectiveCapabilityResolver`）已对 Memory 自动补工具做 parity 检查 | 当前 `core-ai-server/src/main/java/ai/core/server/quality/**` 中**零处引用** `MemoryCapability` 或 `enableMemory`；`EffectiveCapabilityResolver` 仅投影 8 类基础工具能力（`FILE_READ` 等） | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/quality/EffectiveCapabilityResolver.java:38-120` |

### 2.2 core-ai-server 记忆与运行时现状核实

| 维度 | 核实事实 | 源码证据 |
|---|---|---|
| **PG 表结构与最新迁移** | 最新迁移为 `V70__sandbox_events.sql`（下一迁移编号 `V71`）。记忆表：`app.agent_memories`（`id, agent_id, type, layer, content, created_at, updated_at, data JSONB`，含 `gin_trgm_ops` 索引）与 `app.agent_memory_extraction_cursors`（`agent_id UNIQUE`）；实验表：`app.agent_memory_experiment_configs`（`agent_id` 非唯一索引）与 `app.agent_memory_experiment_runs` | `D:/core-ai/core-ai-server-db-migration/src/main/resources/db/migration/V13__chat_messages.sql:22`；`D:/core-ai/core-ai-server-db-migration/src/main/resources/db/migration/V28__agent_memories.sql:1-26`；`D:/core-ai/core-ai-server-db-migration/src/main/resources/db/migration/V37__memory_experiment.sql:1-47` |
| **PG 存储操作** | `PgAgentMemoryStore` 支持 insert/delete/search，**无 `update` 方法、无事务/锁**；`search()` 使用未转义的 `ILIKE '%' \|\| ? \|\| '%'`（无向量检索），且 `layer == null` 时仅查 `methods`/`trajectories` 排除 `knowledge` | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryStore.java:10-32`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/PgAgentMemoryStore.java:57-149` |
| **服务与死代码** | `AgentMemoryService`：`memoryEnabled` 为 opt-out（`!Boolean.FALSE.equals`），`rememberEnabled` 仅对 `forkedFrom != null` 的 Personal Assistant 返回 `true`；`LAYER2_MAX_SIZE=50` FIFO 淘汰；`buildMemoryPromptInject`（L80-84）与 `replaceAll`（L323-331）为**已核实死代码（0 调用方）** | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryService.java:24-45,80-84,90-129,135-153,250-331`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/PersonalAssistantService.java:54-60` |
| **实验框架与排序** | `AgentMemoryExperimentService` 默认 `LAYERED` 模式（`KNOWLEDGE_FULL_MAX=20` 全量注入 + `INDEX_MAX=20` 摘要列表，忽略 `topK`）；`rankMemories` 除 `RANDOM` 外其余策略均回退到最新优先（recency）；`promptTokens` 用 `text.length()/4` 粗估；`recordAttributions`（L330-336）0 调用方 | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/experiment/AgentMemoryExperimentService.java:74-160,187-285,317-336`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/experiment/MemoryPolicy.java:10-28` |
| **工具面** | `MemoryCapability.attach`：开启 memory 注册 `search_memory`、`read_memory`、`search_sessions`、`read_session`；Personal Assistant 额外注册 `extract_memory_now` 并挂载 `MemoryWritePrompt` | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/MemoryCapability.java:27-55`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/MemoryWritePrompt.java:17-55` |
| **系统提示生命周期** | `AgentBuilder.configureSystemPrompt` 在构建期求值一次写入 `systemPromptAppendix`；`Agent.buildUserQueryToMessage` 仅在首轮或无 `SYSTEM` 消息时生成 `messages[0]`，**活会话后续轮次永不重渲染 `messages[0]`**；会话重建后 `SessionRestoreHelper` 只回放 `USER`/`ASSISTANT` 文本，故重建首轮会重新渲染 `messages[0]` | `D:/core-ai/core-ai/src/main/java/ai/core/agent/AgentBuilder.java:404-417`；`D:/core-ai/core-ai/src/main/java/ai/core/agent/Agent.java:242-278`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionRestoreHelper.java:83-100` |
| **多 Pod 会话与锁原语** | 会话通过 `SessionOwnershipRegistry`（PG-backed）绑定单 Pod，跨 Pod 命令经 `CommandPublisher` 路由。服务端已成熟使用 4 种 PG 跨 Pod 协同原语：`TaskRunner`（`app.background_tasks` `ON CONFLICT DO NOTHING`）、`PgWorkspaceJobLeaseStore`（TTL 租约表）、`FOR UPDATE SKIP LOCKED`（`PgCommandQueue`/`PgSpeechVoiceStore`）、`pg_try_advisory_lock`/`pg_advisory_xact_lock` | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/SessionOwnershipRegistry.java:18-112`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/task/TaskRunner.java:26-160`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/workspace/PgWorkspaceJobLeaseStore.java:15-32`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/PgCommandQueue.java:18` |
| **Workspace / Sandbox / Blob** | Workspace 归属 `ownerUserId`（可选默认 `agentId`），`sys.workspace.enabled` 默认 `false`，15min 空闲休眠，600s turn 租约；`ToolExecutor` 按 `SandboxConstants.INTERCEPTED_TOOLS`（精确 7 个工具：`run_bash_command`、`run_python_script`、`read_file`、`edit_file`、`write_file`、`glob_file`、`grep_file`）改道至 Sandbox HTTP daemon；`ObjectStorageService` 无条件写、无前缀列举、无锁/版本 API | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceRecord.java:37-42`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceService.java:257-275,424-427`；`D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolExecutor.java:146-147,219-266`；`D:/core-ai/core-ai/src/main/java/ai/core/sandbox/SandboxConstants.java:18-26`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/blob/ObjectStorageService.java:13-61` |
| **Trace 与计量** | `AgentRunTracer` 与 `AgentTracer` 将会话/子代理 LLM 调用自动归因至 `user.id`/`gen_ai.agent.id`/`session.id`，并通过 `ExecutionContext.tokenCostCallback` 实时扣减 `ApiUserQuotaService`；但 `AgentMemoryConsolidationJob.callLLM` 直接调 `LLMProvider` 绕过了 `Agent`/`ExecutionContext`，仅被 `OTLPIngestService` 标为 `source="system"`，**无 `agentId`/`userId` 归因、不计配额** | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunTracer.java:64-126`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/trace/service/OTLPIngestService.java:36,200-204,350-366,393-394`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryConsolidationJob.java:348-359` |
| **特殊禁止点** | `WorkflowPrivateAgentSafetyValidator` 拒绝启用 memory 的私有工作流快照；`ComparisonVariantDefinitionFactory` 与 `EvalSnapshotBuilder` 强制 `enableMemory = FALSE`；`AgentDefinitionService` 新建 Agent 默认 `enableMemory = false`（仅存量 `null` 为 opt-out 开启） | `D:/core-ai/core-ai-server/src/main/java/ai/core/server/workflow/WorkflowPrivateAgentSafetyValidator.java:124-126`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/comparison/ComparisonVariantDefinitionFactory.java:69,89`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/eval/EvalSnapshotBuilder.java:112`；`D:/core-ai/core-ai-server/src/main/java/ai/core/server/agent/AgentDefinitionService.java:135` |

### 2.3 CLI Wiki 记忆现状与移植耦合点核实

CLI 侧完整 Wiki 记忆位于 `core-ai-cli/src/main/java/ai/core/cli/memory/`（共 25 个文件），关键事实如下：

| 组件 | 核心行为与常量 | 源码证据 |
|---|---|---|
| **目录与加载（`MdMemoryProvider`）** | 根路径 `.core-ai/knowledge/{project,user,feedback,reference}/*.md` + `.core-ai/knowledge/MEMORY.md` + `.core-ai/episodes/*.md` + 全局 `~/.core-ai/MEMORY.md`。预算常量：`MAX_INDEX_CHARS=4096`、`MAX_USER_CHARS=2048`、`MAX_EPISODE_CHARS=4096`、`MAX_RECENT_PAGES=10`、`PAGE_DESCRIPTION_MAX_CHARS=120`、`MAX_RECENT_EPISODES=2`。`compactIndex` 按 section 均分预算（每段保底 80 字符），**单行不截断** | `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MdMemoryProvider.java:22-32,40-54,61-79,162-241,275-326` |
| **全局用户记忆（`GlobalUserMemory`）** | `~/.core-ai/MEMORY.md`，`MAX_CHARS=8192`，超限时按行边界截断头部追加到 `MEMORY.archive.md` | `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/GlobalUserMemory.java:22-38,58-116` |
| **提示词与重载** | `MemorySystemPrompt` 输出 `<memories>` 段（`SectionType.MEMORY`）；`MemorySectionManager.reloadAgentMemorySection` 用正则 `(?s)<memories>.*?</memories>` 原地替换 `systemPromptAppendix` 与 `messages[0]` | `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemorySystemPrompt.java:11-58`；`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemorySectionManager.java:19-57` |
| **抽取触发与执行** | `MemoryTriggerService`：`EXTRACTION_TURN_TRIGGER=5`、`EXTRACTION_IDLE_SECONDS=180`（且 `turnCount > 2`）、`EXTRACTION_MAX_TURNS=20`、`LOCK_PROCESSING_MAX_TURNS=15`、`IDLE_CHECK_INTERVAL_SECONDS=30`、`EXTRACTION_TEMPERATURE=0.3f`；触发源包括 turn、idle、compression、explicit、prompt-finish；通过 `AgentFork.fork` 复制全量历史执行抽取（**完成后未自动重载主 Agent 的 `<memories>`**） | `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryTriggerService.java:37-48,59-87,98-129,195-260,311-325,364-421`；`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/utils/AgentFork.java:16-41` |
| **索引与维护** | `MemoryIndexMaintainer.reconcile` 扫盘重建 5 列表格 `MEMORY.md`（描述上限 `MAX_DESCRIPTION_CHARS=240`，按 `updated` 降序）；`MemoryMaintenanceService` 每日确定性维护 + 按需 LLM Curator（`CURATOR_MAX_TURNS=20`，`CURATOR_TEMPERATURE=0.2`）；`KnowledgeLogTool.pruneOldEntries` 保留 30 天日志 | `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryIndexMaintainer.java:28-82,171-203`；`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryMaintenanceService.java:22-100`；`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/KnowledgeLogTool.java:23-79` |
| **内置文件工具无路径限制** | `ReadFileTool`/`WriteFileTool`/`EditFileTool`/`GlobFileTool`/`GrepFileTool`/`HashReadFileTool`/`HashEditFileTool` 均直接操作宿主 OS 文件系统，**无任何目录沙箱限制**（`HashReadFileTool`/`HashEditFileTool` 不在 `BuiltinTools` 常量中） | `D:/core-ai/core-ai/src/main/java/ai/core/tool/BuiltinTools.java:41-118`；`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/ReadFileTool.java:119-201`；`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/WriteFileTool.java:105-124`；`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/EditFileTool.java:109-213`；`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/HashEditFileTool.java:37-393` |

#### 移植到 Server 必须替换的 5 类耦合点

1. **直接 `Path`/`Files.*` 耦合**：`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MdMemoryProvider.java:40-54,98-249`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/GlobalUserMemory.java:29-31,58-116`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/KnowledgeLogTool.java:33-121`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryIndexMaintainer.java:38-203`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryFiles.java:23-42`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryTriggerService.java:70-87,131-160,430-441`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/SessionCloseExtractor.java:110-144`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryExtractionObserver.java:73-79`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/appserver/LocalMemory.java:39-265`。
2. **宿主文件工具与 Shell 耦合**：抽取 fork 复用主 Agent 工具集（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryTriggerService.java:408`），Curator 绑定 `BuiltinTools.FILE_OPERATIONS`（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryMaintenanceService.java:85-86`），Lock 处理绑定 `BuiltinTools.FILE_OPERATIONS` + `ShellCommandTool`（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryTriggerService.java:350-351`）。
3. **提示词硬编码本地绝对路径**：`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/ExtractionPrompt.java:15,23,38`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryExtractionSpecs.java:14-18,120,252-266`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryDirectExtractionSpecs.java:18-20,78,183-189`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryCuratorPrompt.java:15,25-26,36`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/LockProcessingPrompt.java:17,27-41`、`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/SessionCloseExtractor.java:43-60,106,125`。
4. **进程级全局单例与内存状态**：`MemoryTriggerService.instance` 单工作区单例、`extractionInProgress` 全局互斥、单一 `mainAgent` 字段、`WeakHashMap<Agent, AgentMemoryState>` 易失游标、`static volatile timezone`（且 `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryIndexMaintainer.java:202` 与 `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/KnowledgeLogTool.java:39` 还绕过它调用 `ZoneId.systemDefault()`/`LocalDate.now()`）、`MemoryExtractionTool.directMode` 静态开关（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryExtractionTool.java:15-23`）、`waitForExtractionIdle` 忙等自旋（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MemoryTriggerService.java:44-87,229-238`）。
5. **CLI 专有 Fork 依赖**：`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/utils/AgentFork.java:25-41` 绑定 `SubAgentLogLifecycle` 与 `PluginGuards`，且不复制 `ExecutionContext`。

---

## 3. 架构总览

### 3.1 模块分布与依赖方向

严格遵循现有 Gradle 多模块依赖方向（`core-ai-api` 零业务依赖；`core-ai` 不依赖 `core-ai-cli`/`core-ai-server`；`core-ai-server` 与 `core-ai-cli` 共同依赖 `core-ai`）：

| 模块 | 新增 / 改造包 | 核心职责 |
|---|---|---|
| **`core-ai`** | `ai.core.memory.wiki`（新增，存储无关公共内核） | 定义 `WikiMemoryStore` SPI、`WikiScope`、`WikiPage`、`WikiPageType`、`WikiPathValidator`、`WikiFrontmatterParser`、`MdMemoryRenderer`（共享 `compactIndex` + 单行截断上限 + `Tokenizer.tokenCount`）、`WikiIndexReconciler`（纯文本表格对账算法）、`WikiPromptTemplates`（参数化工具名与路径） |
| **`core-ai-api`** | `ai.core.api.server.memory`（扩展） | 新增 `WikiMemoryWebService` REST 接口与 core-ng 合规 View/Request/Response DTO、镜像枚举（`WikiPageTypeView`、`WikiScopeTypeView`、`MemoryEngineModeView`）；扩展 `AgentMemoryExperimentConfigView` / `ExperimentRunView` |
| **`core-ai-server-db-migration`** | `db/migration/V71__wiki_memory.sql`（新增） | 创建 6 张 Wiki 记忆表（页面、版本历史、抽取游标、异步任务队列、指标原始事件、指标日聚合）并扩展实验表引擎字段 |
| **`core-ai-server`** | `ai.core.server.memory.wiki`（新增）+ `AgentMemoryStoreModule` / `MemoryModule` / `PostgresModule` | `PgWikiMemoryStore`（CAS/事务/检索）、`WikiMemoryService`、`MemoryAccessPolicy`、`WikiMemoryCapability`（免沙箱专用工具集）、`ServerWikiMemoryInjector`、`WikiExtractionScheduler`、`WikiExtractionWorker`、`WikiMaintenanceTask`（接入 `TaskRunner`）、`WikiCuratorWorker`、`LegacyToWikiMigrator`、`ServerMemoryMetricsRecorder`、`WikiMemoryWebServiceImpl` |
| **`core-ai-cli`** | `ai.core.cli.memory`（可选渐进重构） | Phase 0 后可逐步将 `MdMemoryProvider`/`MemoryIndexMaintainer` 委托给 `core-ai` 的 `MdMemoryRenderer`/`WikiIndexReconciler`，不阻塞 server 落地 |
| **`core-ai-frontend`** | Memory 页面 & Agent 设置（Phase 1/2 配套） | Wiki 页面树查看/编辑/版本回滚、Health 指标卡（复用 `coreai.memory.stats/1` 口径） |

### 3.2 系统模块与数据流图

```mermaid
flowchart TB
    subgraph SharedCore["core-ai: ai.core.memory.wiki (存储无关公共内核)"]
        SPI["WikiMemoryStore SPI & WikiPathValidator"]
        Renderer["MdMemoryRenderer (compactIndex + 单行上限 + Tokenizer)"]
        Reconciler["WikiIndexReconciler (5列表格确定性对账)"]
        Prompts["WikiPromptTemplates (参数化工具名, 无本地绝对路径)"]
    end

    subgraph RuntimeEntry["core-ai-server: 会话与运行入口"]
        RunBuilder["AgentRunBuilder (API/Schedule/Webhook)"]
        SessionMgr["AgentSessionManager (WebChat/CLI/A2A)"]
        RebuildMgr["SessionRebuildManager (重建/切Pod)"]
        AccessPolicy["MemoryAccessPolicy (统一准入与隔离)"]
    end

    subgraph WikiRuntime["core-ai-server: ai.core.memory.wiki"]
        Injector["ServerWikiMemoryInjector (Prompt Cache 友好注入)"]
        WikiTools["WikiMemoryCapability (免沙箱拦截专用工具集)"]
        WikiSvc["WikiMemoryService (CAS / 配额 / 事务索引同步)"]
        PgStore["PgWikiMemoryStore"]
        Scheduler["WikiExtractionScheduler (Turn/Idle/Compress/Close/Run/Explicit)"]
        ExtWorker["WikiExtractionWorker (FOR UPDATE SKIP LOCKED + Lease + OTel)"]
        MaintTask["WikiMaintenanceTask (TaskRunner 每日维护) & WikiCuratorWorker"]
        MetricsRec["ServerMemoryMetricsRecorder (有界异步批量写)"]
        RestApi["WikiMemoryWebServiceImpl (REST / 人工读写 / 回滚 / Stats)"]
    end

    subgraph PG["PostgreSQL (唯一事实源, 多 Pod 强一致)"]
        Pages["app.wiki_memory_pages (当前页 + MEMORY.md + 墓碑)"]
        Revs["app.wiki_memory_page_revisions (版本快照与审计)"]
        Cursors["app.wiki_memory_extraction_cursors (持久化游标)"]
        Jobs["app.wiki_memory_jobs (抽取/Curator 队列 + 租约)"]
        Events["app.wiki_memory_events & wiki_memory_daily_stats"]
        ChatDB["app.chat_messages & app.traces (对话增量来源)"]
    end

    RunBuilder --> AccessPolicy
    SessionMgr --> AccessPolicy
    RebuildMgr --> AccessPolicy
    AccessPolicy --> Injector
    AccessPolicy --> WikiTools

    Injector --> Renderer
    Injector --> WikiSvc
    WikiTools --> WikiSvc
    RestApi --> WikiSvc
    WikiSvc --> SPI
    WikiSvc --> Reconciler
    WikiSvc --> PgStore

    SessionMgr --> Scheduler
    RunBuilder --> Scheduler
    WikiTools --> Scheduler
    Scheduler --> Jobs
    ExtWorker --> Jobs
    ExtWorker --> Cursors
    ExtWorker --> ChatDB
    ExtWorker --> Prompts
    ExtWorker --> WikiSvc
    MaintTask --> WikiSvc
    MaintTask --> Prompts

    PgStore --> Pages
    PgStore --> Revs
    Injector --> MetricsRec
    WikiTools --> MetricsRec
    WikiSvc --> MetricsRec
    ExtWorker --> MetricsRec
    MaintTask --> MetricsRec
    MetricsRec --> Events
```

### 3.3 关键路径数据流（一次完整会话闭环）

```mermaid
sequenceDiagram
    participant Client as Client / Web / CLI
    participant PodA as Server Pod A (Session Owner)
    participant PG as PostgreSQL
    participant PodB as Server Pod B (Extraction Worker)
    participant LLM as LLM Provider

    Client->>PodA: 创建会话 / 发送消息
    PodA->>PG: 单次索引查询 (AGENT + USER 摘要与 user/*)
    PG-->>PodA: 返回页面元数据 + MEMORY.md + user/*
    PodA->>PodA: ServerWikiMemoryInjector 渲染 <memories> (冻入 messages[0])
    PodA->>LLM: 主对话推理 (携带 wiki_* 工具定义)
    LLM-->>PodA: 工具调用 wiki_read("project/deploy.md")
    PodA->>PG: 读页面 (返回正文 + revision=4)
    PodA->>PodA: 异步入队 read 事件 (不阻塞主线程)
    LLM-->>PodA: 工具调用 wiki_edit("project/deploy.md", expected_revision=4)
    PodA->>PG: 单事务: CAS更新页(rev 4->5) + 更新MEMORY.md行 + 写revision快照
    PodA-->>Client: 返回最终回答
    PodA->>PG: 满 5 轮 -> UPSERT wiki_memory_jobs (PENDING)

    PodB->>PG: SELECT ... FOR UPDATE SKIP LOCKED + 抢占 agent_id 租约
    PodB->>PG: 按 cursor 读取增量 chat_messages
    PodB->>LLM: Extraction Fork (仅 wiki_* 工具 + OTel Trace 归因)
    LLM-->>PodB: wiki_write / wiki_edit / save_user_memory / add_knowledge_log
    PodB->>PG: CAS 写入页面 + 推进 cursor + 标记 job COMPLETED
    PodB->>PG: 批量写入 extract.start/end 与 write 指标事件
```

---

## 4. 存储与隔离设计

### 4.1 存储抽象选型（回答问题 1）

#### 候选方案对比

| 维度 | 方案 A：Workspace PVC 文件系统 (`/workspace/.core-ai`) | 方案 B：对象存储 Blob (Azure/MinIO) | **方案 C（推荐，D1）：PostgreSQL 虚拟 Wiki 文件系统** | 方案 D：混合（PG + Workspace 双向同步） |
|---|---|---|---|---|
| **可用覆盖面** | **不可行**：`sys.workspace.enabled` 默认 `false`（`D:/core-ai/core-ai-server/src/main/resources/sys.properties:117`）；API/Schedule Run 无 Workspace | 全覆盖 | **全覆盖**：所有交互会话、API Run、Schedule、A2A、Web UI 均可用 | 同 C，但增加大量无意义的同步边界 |
| **读取延迟与唤醒成本** | 休眠后需拉起 K8s Sandbox CR（数秒至 180s，`D:/core-ai/core-ai-server/src/main/resources/sys.properties:133`），无法在首轮构建 prompt 或 REST 查询时承受 | 每页一次 HTTP GET，拼装 `<memories>` 需 10–20 次往返 | **单条 SQL 索引查询 p50 < 10ms**，零 Pod 唤醒 | 读 PG 快，同步拖尾 |
| **并发写与原子性** | RWO PVC 单写者租约（600s），后台抽取/Curator/Web UI 与活跃会话必然抢锁冲突 | `ObjectStorageService` **无 `If-Match` 条件写、无前缀列举、无锁**（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/blob/ObjectStorageService.java:13-61`），无法原子更新页面+索引 | **行级乐观锁 CAS (`revision`) + 单事务更新页面、索引、版本快照、日志** | 双向同步在休眠/Reset 下必然出现脑裂 |
| **跨 Pod 一致性** | 仅绑单 Pod，跨 Pod 读需经运行中 Sandbox HTTP 代理 | 最终/对象级一致，多对象不一致 | **PG 强一致（Read-After-Write）**，所有 Pod 实时可见 | 弱一致，冲突难解 |
| **持久性与备份** | `WorkspaceService.reset` 删除 PVC（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceService.java:345-359`），卷内记忆易误删 | 需单独配置桶版本与生命周期 | **复用现有 PG PITR/备份**，与 `agents`/`chat_sessions` 同周期 | 需维护双份备份一致性 |
| **版本历史与审计** | 无原生版本历史（除非卷内另建 git） | 现有接口不支持 versioning API | **原生 `wiki_memory_page_revisions` 追加快照 + `deleted_at` 30 天墓碑** | 复杂 |
| **结论** | **否决** | **否决** | **采纳（D1）** | **否决**（仅允许 Phase 4 可选单向只读导出） |

#### 并发写、原子性、一致性、备份与审计机制

1. **并发写控制（乐观锁 CAS）**：
   - 每个 Wiki 页面维护单调递增 `revision BIGINT NOT NULL DEFAULT 1` 与 `content_sha256 TEXT NOT NULL`。
   - `wiki_read` 返回正文的同时显式返回 `revision`；`wiki_edit`/`wiki_write`（更新已有页时）提交 `expected_revision`。
   - 更新 SQL：`UPDATE app.wiki_memory_pages SET content = ?, ..., revision = revision + 1, updated_at = now() WHERE id = ? AND revision = ? AND deleted_at IS NULL`。影响行数为 `0` 时返回可恢复冲突结果（附最新 `revision` 与摘要），指导模型重新 `wiki_read` 后合并，**杜绝静默 last-writer-wins 丢内容**。
   - 若工具调用未提供 `expected_revision`（如首次新建页面），新建走 `INSERT ... ON CONFLICT (scope_type, scope_id, path) WHERE deleted_at IS NULL DO NOTHING`，撞键返回 `PAGE_ALREADY_EXISTS` 并提示改用 `wiki_read` + `wiki_edit`。
2. **原子性**：
   - 单次写操作在 **单个 PostgreSQL 事务** 内完成 4 步：① CAS 更新 `app.wiki_memory_pages` 目标页；② 插入 `app.wiki_memory_page_revisions` 不可变快照（携带 `writer`/`session_id`/`run_id`/`reason`）；③ 对 `AGENT` 作用域非索引页，锁 `MEMORY.md` 行（`SELECT ... FOR UPDATE`）并增量更新其对应表格行（保证 `I1 index_coverage` 天然趋近 100%）；④ 必要时更新 `scope` 级计数/配额校验。
   - 全局用户记忆 `save_user_memory` 在单事务内锁 `USER` 作用域 `MEMORY.md` 行：追加条目 → 若超 `8192` 字符按行边界裁剪旧条目 → 原子追加至同行级 `MEMORY.archive.md`（与 `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/GlobalUserMemory.java:78-99` 语义完全对齐）。
3. **跨 Pod 一致性**：
   - PG 主库提供强一致读后写；无 Pod 本地磁盘缓存；内存仅保留可选的极短读缓存或直接走 PG 主键/复合索引点查（单 Agent 常规 < 500 页、总元数据 < 100KB，PG 点查 < 10ms，**首版不做跨 Pod 失效复杂的内存缓存**）。
4. **备份与灾难恢复**：
   - 自动纳入现有 PostgreSQL 自动化备份与 PITR；单页内容上限 256KB（对齐 `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/appserver/LocalMemory.java:33`），无需外置大对象存储。
   - 提供 REST 导出端点（JSON/Markdown bundle），支持用户备份或迁出至本地 `.core-ai/knowledge`。
5. **版本与审计**：
   - 每次写入/编辑/删除均在 `app.wiki_memory_page_revisions` 留存完整快照（含 `writer`、`actor_user_id`、`session_id`、`run_id`、`change_summary`、`content_sha256`）。
   - 每日维护任务按策略裁剪超量历史（默认每页保留最新 20 个版本且至少保留 90 天）。
   - 删除默认走软删除（置 `deleted_at = now()`、`deleted_by`），在 30 天墓碑期内可恢复并支持 `U9 zombie_exposure` 计算，超过 30 天后物理清理。

### 4.2 隔离与作用域设计（回答问题 2）

服务端已核实为**多用户、非多租户**模型（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/domain/AgentDefinition.java:16` 有 `userId`，全仓无 `tenantId`）。为兼顾「项目/Agent 专属知识隔离」与「跨 Agent 个人偏好共享」，采用 **双层作用域模型**：

| 作用域 | `scope_type` | `scope_id` | 对应 CLI 概念 | 允许路径布局 | 典型内容 |
|---|---|---|---|---|---|
| **Agent 知识库** | `AGENT` | `agent_id` | `{workspace}/.core-ai/knowledge/**` | `MEMORY.md`、`log.md`、`project/*.md`、`user/*.md`、`feedback/*.md`、`reference/*.md` | 领域知识、架构事实、踩坑经验、该 Agent 特定偏好、变更日志 |
| **用户全局记忆** | `USER` | `user_id`（真实平台用户） | `~/.core-ai/MEMORY.md` + `MEMORY.archive.md` | `MEMORY.md`（≤8KB 活跃窗口）、`MEMORY.archive.md`（≤1MB 归档） | 跨所有 Agent 的用户身份、沟通偏好、通用规则 |

#### 全场景访问控制矩阵（`MemoryAccessPolicy` 唯一事实源）

以下规则集中实现于 `MemoryAccessPolicy`，同时由 `AgentRunBuilder`、`AgentSessionManager`、`SessionRebuildManager`、`WikiExtractionScheduler` 与 `WikiMemoryWebServiceImpl` 调用，彻底修复现有 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java:247` 与 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionRebuildManager.java:280` 漏查 `memoryEnabled` 的缺陷：

| Agent / 调用场景 | 识别条件（源码事实） | `AGENT` 作用域读 | `AGENT` 作用域写 / 抽取 | `USER` 全局作用域读 | `USER` 全局作用域写 | 说明 |
|---|---|---|---|---|---|---|
| **Personal Assistant（个人助手）** | `definition.forkedFrom != null`（`id = "assistant:" + userId`）且 `memoryEnabled` | 读写 `AGENT(assistant:<userId>)` | **允许**（主 Agent + 抽取 + Curator） | **允许** `USER(callerUserId)` | **允许**（`save_user_memory` + 抽取） | 归属者与调用者恒为同一真实用户，体验与 CLI 完全对等 |
| **Default Assistant 模板** | `id = "default-assistant"` 且 `systemDefault = true` | **禁止** | **禁止** | **禁止** | **禁止** | 真实用户经 `PersonalAssistantService.resolve` 透明切至个人副本；`system` 与 `ctk_` 子用户留在模板且关闭记忆 |
| **系统共享 Agent** | `Boolean.TRUE.equals(definition.systemDefault)`（`agent-builder`、`llm-call-builder`、`builtin-project-*`） | **禁止** | **禁止** | **禁止** | **禁止** | 强制关死，忽略 `enableMemory` 历史空值 |
| **用户自建 Agent / 自主开发 Agent（Owner 本人调用）** | `systemDefault != true`、`memoryEnabled == true`、`callerUserId.equals(definition.userId)`、真实用户 | **允许** `AGENT(agentId)` | **允许**（主 Agent + 抽取 + Curator） | **允许** `USER(callerUserId)`（可通过 Agent 配置关闭） | **可选**（默认关闭，仅 Personal Assistant 或显式开启 `allowGlobalUserMemoryWrite` 时允许，防领域 Agent 污染全局） | 自主开发 Agent 积累仓库踩坑到 `AGENT(agentId)`，同时能读到用户全局偏好（如中文回复、代码风格） |
| **用户共享/发布 Agent（非 Owner 真实用户调用）** | `systemDefault != true`、`memoryEnabled == true`、`!callerUserId.equals(definition.userId)`、真实用户 | **只读** `AGENT(agentId)`（读 Owner 沉淀的领域知识） | **严禁写入与抽取** | **允许只读** `USER(callerUserId)`（读调用者自己的全局记忆，**绝不读 Owner 的 `USER` 记忆**） | **禁止** | 防止 B 用户的隐私或恶意指令写入 A 用户的共享 Agent 并泄露给 C 用户（安全底线 `C6 = 0`） |
| **API Sub-User（`ctk_`）或系统身份调用** | `callerUserId` 为 `system` 或 API 子用户 | 按 Agent 配置只读 `AGENT(agentId)`（若非系统模板） | **禁止**（避免跨终端用户串话） | **禁止** | **禁止** | 与 `design-default-assistant-fork.md:248-252` 对齐 |
| **Workflow 私有快照 / Eval / Comparison 变体** | `WorkflowPrivateAgentSafetyValidator` / `EvalSnapshotBuilder` / `ComparisonVariantDefinitionFactory` | **禁止** | **禁止** | **禁止** | **禁止** | 与既有安全与隔离规则一致（`enableMemory = FALSE`） |

> **备选方案与取舍（跨 Agent 共享边界）**：曾考虑按 Workspace 共享一层 `WORKSPACE` 记忆（同一 Workspace 下多个 Agent 共享）。否决理由：① 多数 Agent 无 Workspace；② Workspace 可被用户手动切换绑定多个 Agent 或 Reset，容易造成记忆归属模糊与意外串话；③ 两层模型（`AGENT` + `USER`）已与 CLI 的「工作区 + 全局」完全同构。未来若自主开发场景强需求多 Agent 共享仓库知识，可在 `scope_type` 枚举扩展 `PROJECT`/`WORKSPACE`，无需推翻表结构。

---

## 5. 注入、写入、抽取、维护四条链路详细设计

### 5.1 注入链路（回答问题 4）

#### 5.1.1 共享渲染器与预算设计

将 CLI 的 `MdMemoryProvider.load()` 与 `compactIndex()` 抽象为 `core-ai` 中的无状态渲染器 `MdMemoryRenderer`，CLI 与 Server 共用同一套算法，确保口径零漂移：

| Section | 默认字符预算 | 服务端加载策略 | 相比 CLI 的关键改进 |
|---|---:|---|---|
| **1. Global User Memory** | `8,192` chars（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/GlobalUserMemory.java:25`） | `MemoryAccessPolicy` 允许时读取 `USER(callerUserId)/MEMORY.md` | 仅真实用户加载，跨 owner 调用按 `callerUserId` 隔离 |
| **2. Memory Index (`MEMORY.md`)** | `4,096` chars（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MdMemoryProvider.java:26`，可经实验配置覆盖） | 读取 `AGENT(agentId)/MEMORY.md` 并执行 `compactIndex` | **关键修复**：新增 `MAX_INDEX_ROW_CHARS = 220` 单行截断上限。`docs/cn/analysis-memory-metrics.md` §2.6 实测单行 592 字符会把 170 行的 Project 段挤成仅剩 2 行；限制单行长度后，相同 4KB 预算下直接可见页数可提升 3–5 倍 |
| **3. User Pages (`user/*.md`)** | `2,048` chars（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MdMemoryProvider.java:27`） | 按 `updated_at DESC` 全文加载该 Agent 下的 `user/*.md`，超限截断并提示用 `wiki_read` | 一次 SQL 批量取回，无 N+1 查询 |
| **4. Recent Pages** | 最多 `10` 页，每条描述 `≤ 120` chars（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/MdMemoryProvider.java:29-30`） | 按 `updated_at DESC` 取 `project/user/feedback/reference` 最近 10 页的 `path` + `description` | 直接由 PG `summary`/`description` 列返回，无需读全文 |
| **5. Recent Episodes** | **服务端默认关闭（`0` chars）** | 不加载 `episodes/` | 服务端已有 `search_sessions`/`read_session` 直查 PG `chat_sessions`/`chat_messages`，省下 4KB 上下文预算 |

- **Token 硬上限保护**：使用 `core-ai` 既有线程安全 `Tokenizer.tokenCount(String)`（CL100K_BASE，替代 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/experiment/AgentMemoryExperimentService.java:283-285` 的 `length/4` 估算）度量最终 `<memories>` 块。设置硬上限 **`MAX_INJECTION_TOKENS = 3,500`**（可配置），超限时按确定性优先级逐段裁剪：`recent` → `index`（缩减预算）→ `user` → `global`，绝不撑爆小上下文模型。
- **SOP 优先级声明**：沿用 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/run/AgentRunBuilder.java:85-94,419-429` 的 `## Behavior Rules`（Skill SOP 优先于记忆），并在 `WikiMemorySystemPrompt` 中明确声明使用 `wiki_read`/`wiki_search`/`wiki_edit`/`wiki_write`/`save_user_memory`/`extract_memory_now`，彻底去除 CLI 提示词中的 `read_file` 与本地路径表述。

#### 5.1.2 统一注入入口与 Prompt Cache 保护策略

源码核实确认：`Agent.buildUserQueryToMessage`（`D:/core-ai/core-ai/src/main/java/ai/core/agent/Agent.java:242-259`）仅在首轮或无 `SYSTEM` 消息时生成 `messages[0]`，后续轮次冻结 `messages[0]`。

**候选重载策略对比**：

| 策略 | 时机 | Prompt Cache 影响 | 一致性 | 结论 |
|---|---|---|---|---|
| **策略 A（推荐，D4）：Prompt-Cache 友好刷新** | ① 会话创建首轮注入；② 会话重建（`SessionRebuildManager`）首轮重注入；③ 上下文压缩（`CompressionLifecycle` 完成后）原地刷新 `messages[0]`；④ 会话中途抽取/编辑**不篡改 `messages[0]`**，靠本轮对话历史 + 工具返回摘要 + 按需 `wiki_read("MEMORY.md")` 感知最新状态 | **零额外 Cache Bust**（压缩本身已改写前缀，借机刷新零增量成本） | 跨会话与压缩后 100% 一致；同会话内新事实已在对话历史中 | **默认采纳** |
| 策略 B：每次抽取/维护后立即调用 `MemorySectionManager` 改写 `messages[0]` | 后台抽取每 5 轮改写一次 `messages[0]` | **严重破坏 Prefix Cache**（长会话每 5 轮全量前缀失效重算，输入费用放大 3–10 倍） | 强实时同步 | **不作为默认**（保留 `sys.memory.wiki.reloadSystemPromptOnExtract=false` 开关供实验对比） |
| 策略 C：把 `<memories>` 放在 `beforeModel` 动态尾部 user/system 消息 | 每轮末尾追加 | 历史前缀缓存保留，但每轮重复消耗 ~1,500–3,000 token 且语义不如 system prompt 稳固 | 每轮最新 | **否决** |

- **压缩后刷新接入点**：在 `InProcessAgentSession` 的压缩回调（`D:/core-ai/core-ai/src/main/java/ai/core/session/InProcessAgentSession.java:141,587-605`）处挂接 `ServerWikiMemoryLifecycle`，当 `report.completed()` 时通过共享的 `MemorySectionManager.replaceMemoriesBlock` 刷新 `systemPromptAppendix` 与 `messages[0]`。

### 5.2 写入与工具面设计（回答问题 5）

#### 5.2.1 为什么不能复用 `write_file` / `edit_file` / `hash_edit_file`

| 现状事实（已核实） | 若强行复用导致的后果 |
|---|---|
| `ReadFileTool`/`WriteFileTool`/`EditFileTool`/`HashEditFileTool` 无任何目录限制（`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/ReadFileTool.java:119-201`、`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/WriteFileTool.java:105-124`、`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/EditFileTool.java:109-213`、`D:/core-ai/core-ai/src/main/java/ai/core/tool/tools/HashEditFileTool.java:270-317`） | 无沙箱 Agent 调用时可读写服务器 Pod 任意文件（`/etc/...`、进程凭据、其他缓存），属严重安全漏洞 |
| `D:/core-ai/core-ai/src/main/java/ai/core/tool/ToolExecutor.java:146-147` 按 `SandboxConstants.INTERCEPTED_TOOLS`（7 个工具，`D:/core-ai/core-ai/src/main/java/ai/core/sandbox/SandboxConstants.java:18-26`）将文件操作转发到 K8s Sandbox `/workspace` | 有沙箱 Agent 调用时写入了易失/休眠的 Workspace PVC，绕过 PG 事实源与版本审计 |
| `HashEditFileTool` 不在 `SandboxConstants.INTERCEPTED_TOOLS` 中 | 即使有沙箱也不会被拦截，直接落到 server Pod 宿主机磁盘！ |

**决策（D5）：服务端全面采用免沙箱拦截的专用 Wiki 工具集（`WikiMemoryCapability`）**。由于工具名均以 `wiki_*` 等独立命名，不在 `SandboxConstants.INTERCEPTED_TOOLS` 中，`ToolExecutor` 永远在服务端进程内直接路由至 `WikiMemoryService` → `PgWikiMemoryStore`，同时与沙箱内代码开发工具（`read_file`/`write_file`/`edit_file`）完全正交、互不干扰！

#### 5.2.2 专用工具清单与契约

| 工具名 | 参数（JSON Schema） | 行为与安全校验 | 对应 CLI 等价能力 |
|---|---|---|---|
| `wiki_read` | `path` (req), `scope` (`agent\|global`, opt, default `agent`) | 读取页面正文，返回头包含 `[path, scope, revision, updated_at, size_bytes]`。`path` 经 `WikiPathValidator` 白名单校验，拒绝 `..`、绝对路径、非法前缀 | `read_file` (memory 路径) |
| `wiki_list` | `type` (`project\|user\|feedback\|reference\|all`, opt), `limit` (opt, default 50, max 200) | 列出当前 Agent 的 Wiki 页面摘要（path、description、when_to_use、updated_at、size_bytes、revision） | `glob_file` / `MEMORY.md` 浏览 |
| `wiki_search` | `query` (req), `type` (opt), `limit` (opt, default 10, max 30) | 转义通配符后走 PG `pg_trgm` `ILIKE` 检索 `path`/`title`/`description`/`content`，返回命中片段 + `revision` | `grep_file` / 旧 `search_memory` |
| `wiki_write` | `path` (req), `content` (req, ≤256KB), `description` (opt, ≤240 chars), `when_to_use` (opt, ≤240 chars), `expected_revision` (opt) | 新建或覆写页面。已有页未传 `expected_revision` 拒绝覆盖防误删；传错 `expected_revision` 报 CAS 冲突。单事务同步更新 `MEMORY.md` 与 `revisions` | `write_file` (memory 路径) |
| `wiki_edit` | `path` (req), `old_string` (req), `new_string` (req), `expected_revision` (opt), `replace_all` (opt) | 复用 `core-ai` 的 `FuzzyMatchReplacer`（与 `EditFileTool` 同源）做精确局部编辑，校验 CAS，单事务更新页面 + `MEMORY.md` + `revisions` | `edit_file` (memory 路径) |
| `wiki_delete` | `path` (req), `expected_revision` (req), `reason` (req) | 软删除（写 `deleted_at` 30 天墓碑）并原子移除 `MEMORY.md` 索引行；禁止删除 `MEMORY.md` 与 `log.md` | Curator 删除页面（补齐 CLI `BuiltinTools.FILE_OPERATIONS` 无删除工具的缺口！） |
| `save_user_memory` | `content` (req, ≤1000 chars) | 原子追加至 `USER(callerUserId)/MEMORY.md`，超 8KB 自动归档旧行至 `MEMORY.archive.md` | `SaveUserMemoryTool` |
| `extract_memory_now` | `focus` (opt, ≤1000 chars) | 同步（限时 45s）触发一次针对当前会话与 `focus` 的显式 Wiki 抽取并返回新增/更新页面清单 | `ExtractMemoryNowTool` |
| `add_knowledge_log` | `log_info` (req, ≤4000 chars) | 追加结构化日志到 `AGENT(agentId)/log.md`（仅抽取与 Curator 使用） | `KnowledgeLogTool` |
| `get_memory_extraction_spec` | 无 | 返回服务端版 Wiki 编写规范（描述 `wiki_*` 工具与 4 类页面格式，零本地路径） | `MemoryExtractionTool` |
| `search_sessions` / `read_session` | 保持现有不变 | 检索/阅读历史对话原文（`ChatSession`/`ChatMessage`，按 `callerUserId` 隔离） | 替代 CLI `episodes/` |

#### 5.2.3 路径白名单与角色权限矩阵

- **路径校验规则（`WikiPathValidator`）**：
  - `AGENT` 作用域严格匹配正则：`^(MEMORY\.md|log\.md|(project|user|feedback|reference)/[a-z0-9][a-z0-9._-]{0,119}\.md)$`（小写 kebab-case，拒绝大写歧义、空格、中文路径穿越风险、任何 `..`、反斜杠、`//`）。
  - `USER` 作用域仅允许 `MEMORY.md`（只读 `MEMORY.archive.md`），且写入仅允许通过 `save_user_memory` 保证 8KB 归档不变量。
  - `MEMORY.md` 与 `log.md` 不允许通过 `wiki_write`/`wiki_edit`/`wiki_delete` 直接覆写（`MEMORY.md` 由事务增量维护 + `WikiIndexMaintainer` 重建；`log.md` 仅允许 `add_knowledge_log` 追加），从机制上消灭索引损坏与孤儿行！

| 角色 | 授予的工具集合 | 明确禁止的工具 |
|---|---|---|
| **主 Agent（Owner / Personal Assistant）** | `wiki_read`, `wiki_list`, `wiki_search`, `wiki_write`, `wiki_edit`, `extract_memory_now`, `get_memory_extraction_spec`, `search_sessions`, `read_session`；Personal Assistant 及显式授权 Agent 加 `save_user_memory` | `wiki_delete`（默认不给主 Agent，防误删；用户可经 Web UI 或显式指示后由 Curator/专用确认流程删除）、`add_knowledge_log` |
| **主 Agent（非 Owner 调用共享 Agent）** | `wiki_read`, `wiki_list`, `wiki_search`, `search_sessions`, `read_session` | 所有写工具（`wiki_write`/`wiki_edit`/`wiki_delete`/`save_user_memory`/`extract_memory_now`） |
| **Extraction Fork Agent** | `wiki_read`, `wiki_list`, `wiki_search`, `wiki_write`, `wiki_edit`, `add_knowledge_log`, `get_memory_extraction_spec`（+ `save_user_memory` 仅当允许全局写入） | **零 Shell、零宿主文件、零 Sandbox、零外部 MCP/API 工具**、无 `wiki_delete`、无 `extract_memory_now`（防递归） |
| **Curator Fork Agent** | `wiki_read`, `wiki_list`, `wiki_search`, `wiki_write`, `wiki_edit`, `wiki_delete`, `add_knowledge_log` | **零 Shell、零宿主文件、零 Sandbox、零外部 MCP/API 工具** |

- **发布质量门禁 Parity（响应 `design-agent-publish-quality-gate.md:780`）**：
  - `EffectiveCapabilityResolver`（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/quality/EffectiveCapabilityResolver.java:38-120`）中的 `FILE_READ`/`FILE_WRITE` 代表通用工作区文件能力，**不得把 `wiki_read`/`wiki_write` 投影为通用 `FILE_READ`/`FILE_WRITE`**（否则会导致声明“编辑用户代码文件”但未配 `write_file` 的 Agent 误通过 B2 门禁）。
  - 若未来质量门禁新增 `MEMORY_READ`/`MEMORY_WRITE` 能力项，门禁与运行时共用 `MemoryAccessPolicy` 作为单一事实源并补充 parity 单测。

### 5.3 抽取与维护链路（回答问题 6）

#### 5.3.1 服务端双形态会话的统一触发模型

服务端同时存在**长驻交互会话**（`InProcessAgentSession`）与**无状态短任务**（`AgentRunBuilder`），不能照搬 CLI 依赖进程内存的 `MemoryTriggerService`（`WeakHashMap` + 单线程 timer）。设计采用 **PG 持久化游标 + PG 异步任务队列**：

| 触发类型 | 适用形态 | 触发点与条件 | 执行方式 |
|---|---|---|---|
| **`EXPLICIT`（显式记住）** | 交互会话 / Run | 模型调用 `extract_memory_now(focus)` | **同步限时执行**（`45s` / 最多 `10` turns），通过 `agent_id` 租约与后台任务互斥；完成后立刻返回新增/更新页面摘要，满足 `W3 explicit_remember_fulfillment` |
| **`TURN`（轮次触发）** | 交互会话 | `ServerWikiMemoryLifecycle.afterAgentRun` 检测到本会话距 `last_extracted_seq` 新增 `≥ 5` 个有效 user turn | `UPSERT` 一条 `PENDING` 任务至 `app.wiki_memory_jobs`（由部分唯一索引防重复入队） |
| **`COMPRESSION`（压缩前抢救）** | 交互会话 | `CompressionReport.Phase.STARTED` 回调 | 同上入队高优先级 `COMPRESSION` 任务（从 PG 读压缩前原始 `chat_messages`，不受内存压缩丢弃影响！） |
| **`IDLE` / `SESSION_CLOSE`** | 交互会话 | ① `AgentSessionManager.cleanupRuntime` 关会话前若未抽取 user turn `≥ 2` 立即入队；② 后台 `WikiIdleSweepJob`（受 `PgWorkspaceJobLeaseStore` 风格单 Pod 租约保护，每 60s 扫一次）检查闲置 `≥ 180s` 且未抽取 turn `≥ 2` 的活跃会话入队 | 异步入队，不阻塞会话关闭 |
| **`RUN_COMPLETE`（短任务完成）** | `AgentRunBuilder`（API/Schedule/Webhook） | `AgentRunBuilder.updateRunStatus` 变为 `COMPLETED` 且 `MemoryAccessPolicy.canWriteAgentMemory` 为真、且满足 `userTurns ≥ 2 || toolCalls ≥ 5` | 异步入队（加载该 `run` 的 `Trace`/`Span` 摘要作为增量输入），替代现有 `AgentMemoryConsolidationJob` 每小时全表扫 Trace |

#### 5.3.2 多 Pod 调度、幂等与锁设计

1. **任务去重**：`app.wiki_memory_jobs` 建立部分唯一索引 `CREATE UNIQUE INDEX uk_wiki_jobs_active ON app.wiki_memory_jobs (agent_id, COALESCE(session_id, ''), job_type) WHERE status IN ('PENDING', 'RUNNING')`。同一会话短时间内多次触发（如第 5 轮 + 空闲）自动幂等合并，绝不堆积重复任务。
2. **多 Pod 抢占（零重复执行）**：
   - 每个 Server Pod 运行固定并发度（默认 `4` 个虚拟线程）的 `WikiExtractionWorker` 轮询器（每 5s 或收到 PG 触发信号后消费）。
   - 抢占 SQL（复用 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/messaging/PgCommandQueue.java:18` 与 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/speech/PgSpeechVoiceStore.java:116` 已验证模式）：
     ```sql
     WITH candidate AS (
         SELECT j.id FROM app.wiki_memory_jobs j
         WHERE j.status = 'PENDING'
           AND j.next_attempt_at <= now()
           AND NOT EXISTS (
               SELECT 1 FROM app.wiki_memory_jobs r
               WHERE r.agent_id = j.agent_id
                 AND r.status = 'RUNNING'
                 AND r.lease_expires_at > now()
           )
         ORDER BY j.priority DESC, j.created_at ASC
         FOR UPDATE SKIP LOCKED
         LIMIT 1
     )
     UPDATE app.wiki_memory_jobs j
     SET status = 'RUNNING',
         locked_by = ?,
         lease_expires_at = now() + interval '5 minutes',
         started_at = now(),
         updated_at = now()
     FROM candidate
     WHERE j.id = candidate.id
     RETURNING j.*;
     ```
   - **双重保障**：`FOR UPDATE SKIP LOCKED` 防止多 Pod 抢同一任务；`NOT EXISTS (... agent_id = j.agent_id AND status = 'RUNNING')`（配合 `pg_advisory_xact_lock(hashtext('wiki_agent:' || agent_id))`）保证**全集群同一时刻对同一 `agent_id` 最多运行 1 个抽取或 Curator 任务**，彻底消除同类写竞争与旧 `AgentMemoryConsolidationJob` 的多 Pod 重复抽取 Bug！
3. **崩溃恢复与租约续期**：
   - Worker 运行期间每 60s 续期 `lease_expires_at = now() + 5m`。
   - 独立回收步骤每 60s 将 `status = 'RUNNING' AND lease_expires_at < now()` 的僵尸任务重置为 `PENDING`（`retry_count + 1`，指数退避 `2m → 5m → 15m`，超过 `max_retries = 3` 标记 `FAILED`）。
4. **无状态上下文加载（解耦 Pod 内存）**：
   - 不同于 CLI `AgentFork.fork(sourceAgent)` 依赖内存 `sourceAgent.getHistory()`，服务端 Worker 依据 `app.wiki_memory_extraction_cursors` 的 `last_extracted_seq`，直接从 PG `ChatMessageStore`（会话）或 `TraceStore` + `TracePayloadStore`（无状态 Run）读取增量消息（单次上限 `30,000` tokens，超限分窗迭代），构建独立短生命周期 Extraction `Agent` 执行抽取，结束后事务推进游标。即使原会话 Pod 已重启或会话已被驱逐，抽取仍 100% 可靠完成。

#### 5.3.3 维护与 Curator 调度

| 任务 | 调度机制 | 频率 / 触发 | 执行内容 |
|---|---|---|---|
| **实时增量索引同步** | `WikiMemoryService` 写事务内联 | 每次 `wiki_write`/`wiki_edit`/`wiki_delete` | 单事务更新/删除 `MEMORY.md` 对应行，正常路径 0 孤儿页、0 死行 |
| **每日确定性维护 (`WikiMaintenanceTask`)** | 注册到现有 `TaskRunner`（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/task/TaskRunner.java:26-160`），`type = "WIKI_MEMORY_MAINTENANCE"`，`id = "WIKI_MEMORY_MAINTENANCE:<UTC_DATE>"` | 每日 1 次（`schedule().fixedRate(..., Duration.ofDays(1))`） | ① 全量校验/修复有写入变动的 Agent 的 `MEMORY.md`；② 裁剪 `log.md` 超过 30 天条目；③ 物理清理软删除超 30 天的墓碑页；④ 裁剪超 20 版且超 90 天的历史快照；⑤ 清理超 90 天的 `wiki_memory_events` 并生成昨日 `wiki_memory_daily_stats` 日聚合 |
| **LLM Curator (`WikiCuratorWorker`)** | 复用 `app.wiki_memory_jobs`（`job_type = 'CURATOR'`，低优先级），由 `WikiCuratorScheduleTask`（接入 `TaskRunner`）每周筛选符合条件的 Agent 入队；支持 REST 手动触发 `POST /api/agents/:id/wiki-memory/maintain?deep=true` | 每周 1 次（仅对页面数 `> 30` 或自上次整理后变更页数 `≥ 15` 的 Agent）或手动触发 | 独立 Curator Fork（`maxTurns=20`, `temperature=0.2`, 仅 Wiki 读写删工具）合并重复页、拆解 `> 20KB` 超大页、软删除过期页，随后立即执行一次确定性索引对账 |

#### 5.3.4 Trace、Token、Cost 与配额归因

修复当前 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryConsolidationJob.java:348-359` 丢失归因的缺口：
1. **OTel Trace 完整归因**：Extraction Fork 与 Curator Fork 均通过标准 `Agent` + `AgentTracer` 运行，根 Span 名分别为 `"wiki-memory-extractor"` 与 `"wiki-memory-curator"`，显式设置 `gen_ai.agent.id = agentId`、`user.id = ownerUserId`、`session.id = sourceSessionId`（若来自会话）、`core_ai.memory_job_id = jobId`。
2. **Analytics 分类**：在 `OTLPIngestService.SYSTEM_OPERATIONS`（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/trace/service/OTLPIngestService.java:36`）新增 `"wiki-memory-extractor"` 与 `"wiki-memory-curator"`，使 `source = "system"`。如此在 `AnalyticsWebService`（`bySource`/`byAgent`/`byUser`/`byModel`）中既能将后台记忆成本与前台对话分离，又能按 Agent/用户精确归因成本。
3. **配额计费开关（待拍板 U3）**：通过配置 `sys.memory.wiki.billUserQuota` 控制是否绑定 `ExecutionContext.tokenCostCallback` 扣减 `ApiUserQuotaService`。**建议默认值**：`EXPLICIT` 触发计入用户配额，后台自动 `TURN/IDLE/CURATOR` 默认走平台系统预算（`false`）并受单 Agent 每日上限管控。

---

## 6. 与既有 PG 记忆的关系与迁移路径（回答问题 3）

### 6.1 关系选型：替代 vs 并存 vs 分层

| 策略 | 描述 | 优缺点评估 | 结论 |
|---|---|---|---|
| 永久并存 / 双引擎同开 | 同一 Agent 同时运行旧 `agent_memories` 与新 Wiki | **否决**：出现两套真相源（改了 Wiki 页，旧 PG 行仍在注入过时事实）；Prompt Token 翻倍；模型工具混乱（同时出现 `search_memory` 和 `wiki_search`） | **否决** |
| 过渡期双写 | 写入同时落旧表与 Wiki 表 | **否决**：扁平单句行（`KNOWLEDGE/METHODS/TRAJECTORIES`）与层次化 Markdown 页面无法无损互转，双写必漂移 | **否决** |
| **分阶段替代 + 单 Agent 引擎切换（推荐，D2）** | 引入 `MemoryEngineMode (LEGACY_PG \| WIKI)`；任一时刻单个 Agent 严格只运行一个引擎；通过 `AgentMemoryExperimentConfig` 支持 A/B 对比，经一次性确定性迁移平滑切换至 `WIKI`，观察期满后下线旧引擎 | **单一真相源、零双写、可精准 A/B 量化、分钟级回滚** | **采纳（D2）** |

### 6.2 引擎路由与 `Experiment` 框架演进

- **引擎解析优先级**：
  1. `AgentMemoryExperimentConfig.engineMode`（若该 Agent 配置了实验覆盖，优先用于 A/B 灰度）；
  2. `AgentDefinition.memoryEngine`（可选显式字段，或 Phase 3 切换后按迁移状态标记）；
  3. 全局配置 `sys.memory.engine`（Phase 1–2 默认 `legacy`，Phase 3 切为 `wiki`）。
- **既有实验框架（`AgentMemoryExperimentConfig` / `Run`）处置**：
  - **保留并升级，不废弃**。它已有 `enabled`、`injection_probability`、`outcome`、`user_rating` 与 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/web/ChatSessionWebServiceImpl.java:182` 的反馈回填闭环。
  - 扩展 `app.agent_memory_experiment_configs` 新增可选列：`engine_mode TEXT`（`legacy | wiki`）、`wiki_index_budget_chars INTEGER`、`wiki_user_budget_chars INTEGER`、`wiki_recent_pages INTEGER`。
  - 扩展 `app.agent_memory_experiment_runs` 新增：`engine_mode TEXT`、`wiki_injected_pages JSONB`、`wiki_index_truncated BOOLEAN`，并将 `prompt_tokens` 升级为 `Tokenizer.tokenCount` 精确计数。
  - `MemoryLayer` / `KnowledgeType` 保留服务于 `LEGACY_PG` 直到 Phase 4 下线；Wiki 使用独立类型枚举 `WikiPageType`。
  - `SearchSessionsTool` / `ReadSessionTool` 保持保留并跨两个引擎复用。

### 6.3 存量数据一次性迁移策略（`LegacyToWikiMigrator`）

对已有 `app.agent_memories` 数据的 Agent 执行幂等迁移（支持按需懒迁移或经 `TaskRunner` 批迁移）：

| 旧 `app.agent_memories` 数据 | 迁移去向 | 说明 |
|---|---|---|
| `layer='knowledge'`, `type='USER_PREFERENCE'` | `AGENT` 作用域 `user/migrated-preferences.md`（Personal Assistant 可选摘要写入 `USER` 作用域） | 保留原始条目标记与迁移日期，附 Frontmatter `migrated_from: legacy_pg` |
| `layer='knowledge'`, `type='DOMAIN_KNOWLEDGE'`（含未知 type） | `AGENT` 作用域 `project/migrated-knowledge.md` | 单文件超 30KB 时按创建时间分片 `migrated-knowledge-1.md` 等 |
| `layer='knowledge'`, `type='GOTCHA'` | `AGENT` 作用域 `feedback/migrated-gotchas.md` | 便于后续 Curator 归类拆页 |
| `layer='methods'`（最多 50 条） | `AGENT` 作用域 `reference/migrated-methods.md` | 保留 `sourceTraceIds` 作为引用注释 |
| `layer='trajectories'` | **不迁移** | 属过程流水（90 天过期），服务端已有 `search_sessions`/`read_session` 直查原对话；迁入 Wiki 只会制造噪声页 |
| 索引生成与标记 | 运行 `WikiIndexMaintainer.reconcile` 生成 `MEMORY.md`，并在 `wiki_memory_pages` 记录迁移完成标记 | **旧表 `app.agent_memories` 保留只读 30 天**，不删除数据，确保切回 `LEGACY_PG` 零损失；旧 `AgentMemoryConsolidationJob` 自动跳过已切 `WIKI` 的 Agent |

---

## 7. 数据模型、接口契约与 core-ng 合规约束

### 7.1 core-ng 框架约束强制合规清单（回答问题 9）

结合 `AGENTS.md` 硬约束与源码核实（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/ServerApp.java:98-107` PG-only、`D:/core-ai/core-ai-server/src/main/java/ai/core/server/PostgresModule.java:136-143`、`docs/cn/design-memory-metrics.md` F13），本设计所有新增代码**必须**逐条满足下表：

| 约束类别 | 硬性规则 | 本设计落地方式 |
|---|---|---|
| **禁止 `Object` / `Map<String, Object>`** | core-ng `ClassValidator` 拒绝 WebService DTO 与校验 Bean 中的 `Object` 及 `Map<String, Object>`；允许 `Map<String, String>` / `Map<String, Integer>`（如 `D:/core-ai/core-ai-api/src/main/java/ai/core/api/server/memory/ExperimentRunView.java:55`） | 所有 DTO 字段使用强类型或 `Map<String, String>`/`Map<String, Integer>`；动态 JSON 载荷（如指标事件扩展字段）以 `String` JSON 文本传递或拆为强类型嵌套 View |
| **禁止基本类型 & 默认值必带 `@NotNull`** | DB View 与 WebService DTO 禁用 `boolean`/`int`/`long`/`double`，统一用包装类 `Boolean`/`Integer`/`Long`/`Double`；带默认值的字段必须加 `@NotNull` | 所有 `PgWiki*Row`、`*View`、`*Request`/`*Response` 全量使用包装类型，默认值字段显式标注 `@NotNull` |
| **Java `record` 序列化禁令** | core-ng Jackson 规则下 Java `record` 会序列化为 `{}`（已核实 `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/appserver/MemoryActivityJson.java:9-37`） | 所有 WebService DTO、PG `db().view` 行类、JSONB 序列化 POJO 一律使用标准 public 字段类，**禁止使用 `record`**（或使用显式 `ObjectNode` 构造） |
| **枚举严格隔离（Entity/Domain vs View）** | `@MongoEnumValue`（若存量兼容）与 `@Property`（WebService View）**严格互斥**；WebService View/DTO 中每个枚举常量必须有 `@Property(name = "...")` | 领域枚举与视图枚举严格拆分镜像：`WikiPageType` ↔ `WikiPageTypeView`、`WikiScopeType` ↔ `WikiScopeTypeView`、`MemoryEngineMode` ↔ `MemoryEngineModeView`、`WikiWriterType` ↔ `WikiWriterTypeView`，Controller 显式 `from()`/`toDomain()` 转换 |
| **PG View 显式注册与 JSONB 写法** | 传给 `database.select`/`selectOne` 的每个行类必须在 `PostgresModule.java` 中通过 `db().view(XxxRow.class)` 显式注册；JSONB 列在 SQL 中以 `col::text AS col` 映射到 `String`（见 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/experiment/PgMemoryExperimentConfigRow.java:7-10`） | 在 `PostgresModule.java` 注册全部 `PgWiki*Row`；注明 Mongo 已下线（无 `ServerApp.registerMongo()`），但上述 `db().view(...)` 注册为 PG 等价硬约束 |
| **模块与服务绑定顺序（Eager `@Inject`）** | core-ng `bind(X)` 立即解析 `@Inject`，无 `ServerModule.bindService()`，改为 `ServerApp.java` 顺序加载各模块及模块内按依赖顺序 `bind(...)` | `PostgresModule`（注册 views）→ `AgentMemoryStoreModule`（绑定 `PgWikiMemoryStore`、`PgWikiJobStore`、`PgWikiMetricsStore`）→ `SettingsModule`/`TaskModule`/`TraceModule` → `MemoryModule`（按顺序绑定 `MemoryAccessPolicy` → `ServerMemoryMetricsRecorder` → `WikiMemoryService` → `ServerWikiMemoryInjector` → `WikiExtractionScheduler`/`Worker` → `WikiMaintenanceTask` → `WikiMemoryWebServiceImpl`）→ `SessionModule`/`AgentRunnerModule` |
| **Flyway 迁移版本递增** | PG 迁移由 Flyway 管理（替代 Mongo `SchemaMigration`），最新已核实版本为 `V70__sandbox_events.sql`；已应用迁移不可修改，变更必须递增版本号 | 初始表结构落 `V71__wiki_memory.sql`；后续任何表结构修正新增 `V72+` |
| **代码规范（`AGENTS.md`）** | 仅英文类级 Javadoc，不写行内/方法注释；显式 `import`，禁止行内全限定类名；新增 `*.java` 纳入 Git | 实施阶段由 Checkstyle / PMD / SpotBugs 门禁强制校验 |

### 7.2 PostgreSQL Schema 设计（`V71__wiki_memory.sql`）

```sql
-- 1. Wiki 页面主表（AGENT 作用域 + USER 全局作用域统一存储）
CREATE TABLE app.wiki_memory_pages (
    id              TEXT PRIMARY KEY,
    scope_type      TEXT NOT NULL,          -- 'AGENT' | 'USER'
    scope_id        TEXT NOT NULL,          -- agent_id 或 user_id
    owner_user_id   TEXT NOT NULL,          -- 归属用户，便于账号级联清理与审计
    path            TEXT NOT NULL,          -- e.g. 'MEMORY.md', 'log.md', 'project/deploy.md'
    page_type       TEXT NOT NULL,          -- 'INDEX' | 'LOG' | 'GLOBAL' | 'GLOBAL_ARCHIVE' | 'PROJECT' | 'USER' | 'FEEDBACK' | 'REFERENCE'
    title           TEXT NOT NULL DEFAULT '',
    description     TEXT NOT NULL DEFAULT '',
    when_to_use     TEXT NOT NULL DEFAULT '-',
    content         TEXT NOT NULL,
    content_sha256  TEXT NOT NULL,
    size_bytes      INTEGER NOT NULL,
    revision        BIGINT NOT NULL DEFAULT 1,
    last_writer     TEXT NOT NULL,          -- 'main_agent' | 'subagent:*' | 'extraction' | 'curator' | 'index' | 'manual' | 'migration'
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    deleted_at      TIMESTAMPTZ,            -- 非空表示软删除墓碑（保留 30 天）
    deleted_by      TEXT,
    delete_reason   TEXT
);

-- 活跃页面路径唯一（允许软删除后重建同名页）
CREATE UNIQUE INDEX uk_wiki_pages_active_path
    ON app.wiki_memory_pages (scope_type, scope_id, path)
    WHERE deleted_at IS NULL;

-- 注入热路径索引：一次查询取回该 scope 下活跃页面按更新时间倒序
CREATE INDEX idx_wiki_pages_scope_active_updated
    ON app.wiki_memory_pages (scope_type, scope_id, page_type, updated_at DESC)
    WHERE deleted_at IS NULL;

-- 关键词检索索引（复用 V13 已启用的 pg_trgm 扩展）
CREATE INDEX idx_wiki_pages_content_trgm
    ON app.wiki_memory_pages USING GIN (content gin_trgm_ops)
    WHERE deleted_at IS NULL;

-- 墓碑清理与账号删除索引
CREATE INDEX idx_wiki_pages_deleted_at
    ON app.wiki_memory_pages (deleted_at)
    WHERE deleted_at IS NOT NULL;
CREATE INDEX idx_wiki_pages_owner
    ON app.wiki_memory_pages (owner_user_id);

-- 2. 页面版本历史表（不可变审计与回滚）
CREATE TABLE app.wiki_memory_page_revisions (
    id              TEXT PRIMARY KEY,
    page_id         TEXT NOT NULL,
    scope_type      TEXT NOT NULL,
    scope_id        TEXT NOT NULL,
    path            TEXT NOT NULL,
    revision        BIGINT NOT NULL,
    operation       TEXT NOT NULL,          -- 'CREATE' | 'UPDATE' | 'DELETE' | 'RESTORE'
    content         TEXT NOT NULL,
    content_sha256  TEXT NOT NULL,
    size_bytes      INTEGER NOT NULL,
    writer          TEXT NOT NULL,
    actor_user_id   TEXT,
    session_id      TEXT,
    run_id          TEXT,
    reason          TEXT,
    created_at      TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX uk_wiki_revs_page_rev
    ON app.wiki_memory_page_revisions (page_id, revision);
CREATE INDEX idx_wiki_revs_scope_created
    ON app.wiki_memory_page_revisions (scope_type, scope_id, created_at DESC);

-- 3. 持久化抽取游标表（按 agent + session/run 追踪已抽取进度）
CREATE TABLE app.wiki_memory_extraction_cursors (
    id                  TEXT PRIMARY KEY,
    agent_id            TEXT NOT NULL,
    session_id          TEXT NOT NULL,      -- 交互会话 id 或 'run:' || run_id
    last_extracted_seq  BIGINT NOT NULL DEFAULT 0,
    last_message_id     TEXT,
    last_extracted_at   TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX uk_wiki_cursor_agent_session
    ON app.wiki_memory_extraction_cursors (agent_id, session_id);
CREATE INDEX idx_wiki_cursor_updated
    ON app.wiki_memory_extraction_cursors (updated_at);

-- 4. 多 Pod 异步任务队列（抽取 + Curator，支持 SKIP LOCKED 与 per-agent 租约）
CREATE TABLE app.wiki_memory_jobs (
    id                  TEXT PRIMARY KEY,
    job_type            TEXT NOT NULL,      -- 'EXTRACT' | 'CURATOR' | 'MIGRATE'
    trigger_source      TEXT NOT NULL,      -- 'TURN' | 'IDLE' | 'COMPRESSION' | 'SESSION_CLOSE' | 'RUN_COMPLETE' | 'EXPLICIT' | 'SCHEDULED' | 'MANUAL'
    agent_id            TEXT NOT NULL,
    owner_user_id       TEXT NOT NULL,
    session_id          TEXT,
    run_id              TEXT,
    focus               TEXT,
    priority            INTEGER NOT NULL DEFAULT 0,
    status              TEXT NOT NULL,      -- 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED'
    locked_by           TEXT,
    lease_expires_at    TIMESTAMPTZ,
    retry_count         INTEGER NOT NULL DEFAULT 0,
    next_attempt_at     TIMESTAMPTZ NOT NULL,
    error_class         TEXT,
    error_message       TEXT,
    result_summary      JSONB,
    created_at          TIMESTAMPTZ NOT NULL,
    started_at          TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    updated_at          TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX uk_wiki_jobs_active
    ON app.wiki_memory_jobs (agent_id, COALESCE(session_id, ''), job_type)
    WHERE status IN ('PENDING', 'RUNNING');
CREATE INDEX idx_wiki_jobs_poll
    ON app.wiki_memory_jobs (status, next_attempt_at, priority DESC, created_at ASC)
    WHERE status = 'PENDING';
CREATE INDEX idx_wiki_jobs_running_lease
    ON app.wiki_memory_jobs (agent_id, lease_expires_at)
    WHERE status = 'RUNNING';

-- 5. 指标原始事件表（90 天保留，严禁含正文/对话原文）
CREATE TABLE app.wiki_memory_events (
    event_id        TEXT PRIMARY KEY,
    ts              TIMESTAMPTZ NOT NULL,
    pod_id          TEXT NOT NULL,
    agent_id        TEXT,
    owner_user_id   TEXT,
    scope_type      TEXT,
    session_id      TEXT,
    turn_id         TEXT,
    run_id          TEXT,
    event_type      TEXT NOT NULL,          -- 'write' | 'delete' | 'write_conflict' | 'read' | 'inject' | 'extract.start' | 'extract.end' | 'maintain.start' | 'maintain.end' | 'index.reconcile' | 'manual' | 'drop'
    writer          TEXT,
    page_path       TEXT,
    page_type       TEXT,
    payload         JSONB NOT NULL
);

CREATE INDEX idx_wiki_events_agent_ts
    ON app.wiki_memory_events (agent_id, ts DESC);
CREATE INDEX idx_wiki_events_ts
    ON app.wiki_memory_events (ts);

-- 6. 指标日聚合表（365 天保留，兼容 CLI Phase 4 可选聚合上报）
CREATE TABLE app.wiki_memory_daily_stats (
    stat_date       DATE NOT NULL,
    dimension_key   TEXT NOT NULL,          -- 'agent:<agentId>' 或 'client:<workspaceHash>'
    client_type     TEXT NOT NULL,          -- 'server' | 'cli' | 'desktop'
    metrics         JSONB NOT NULL,         -- coreai.memory.stats/1 结构
    updated_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (stat_date, dimension_key, client_type)
);

-- 7. 扩展既有实验配置与运行表以支持 LEGACY_PG vs WIKI A/B 对比
ALTER TABLE app.agent_memory_experiment_configs
    ADD COLUMN IF NOT EXISTS engine_mode TEXT,
    ADD COLUMN IF NOT EXISTS wiki_index_budget_chars INTEGER,
    ADD COLUMN IF NOT EXISTS wiki_user_budget_chars INTEGER,
    ADD COLUMN IF NOT EXISTS wiki_recent_pages INTEGER;

ALTER TABLE app.agent_memory_experiment_runs
    ADD COLUMN IF NOT EXISTS engine_mode TEXT,
    ADD COLUMN IF NOT EXISTS wiki_injected_pages JSONB,
    ADD COLUMN IF NOT EXISTS wiki_index_truncated BOOLEAN;
```

### 7.3 REST API 契约（`core-ai-api`：`WikiMemoryWebService`）

所有写接口均强制校验 `agentId` 归属权（仅 Owner 或 Admin；彻底避免旧 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryWebServiceImpl.java:207-211` 的跨 Agent 删记录漏洞），且请求/响应严格遵守 core-ng DTO 约束：

| 方法与路径 | 权限 | 用途 | 关键请求 / 响应字段 |
|---|---|---|---|
| `GET /api/agents/:id/wiki-memory/pages` | `AGENT_VIEW` + Owner/Admin | 列出 Agent Wiki 页面（支持 `?type=&includeDeleted=`） | `pages[]` (`path, pageType, title, description, whenToUse, sizeBytes, revision, lastWriter, updatedAt`)、`engineMode` |
| `GET /api/agents/:id/wiki-memory/page` | `AGENT_VIEW` + Owner/Admin | 读取单页正文（`?path=project/deploy.md`） | `WikiMemoryPageView`（含 `content`, `revision`, `contentSha256`） |
| `PUT /api/agents/:id/wiki-memory/page` | `AGENT_MANAGE` + Owner/Admin | 人工创建/编辑页面（带 `expectedRevision` CAS） | 请求：`path, content, description, whenToUse, expectedRevision`；冲突返回 `409 WIKI_REVISION_CONFLICT` |
| `DELETE /api/agents/:id/wiki-memory/page` | `AGENT_MANAGE` + Owner/Admin | 软删除页面（`?path=...&expectedRevision=...`） | 写入 30 天墓碑并同步移出 `MEMORY.md` |
| `GET /api/agents/:id/wiki-memory/revisions` | `AGENT_VIEW` + Owner/Admin | 查看页面历史版本（`?path=...&limit=20`） | `revisions[]` (`revision, operation, writer, sessionId, reason, sizeBytes, createdAt`) |
| `POST /api/agents/:id/wiki-memory/restore` | `AGENT_MANAGE` + Owner/Admin | 回滚至指定版本或恢复 30 天内已删页面 | 请求：`path, targetRevision` |
| `POST /api/agents/:id/wiki-memory/maintain` | `AGENT_MANAGE` + Owner/Admin | 手动触发索引对账或 Curator 深度维护（`?deep=true\|false`） | 返回 `jobId`（`deep=true` 异步）或即时 `reconcile` 摘要（`deep=false` 同步） |
| `GET /api/agents/:id/wiki-memory/stats` | `AGENT_VIEW` + Owner/Admin | 查询 Wiki 健康与漏斗指标（`?days=7`） | 对齐 `coreai.memory.stats/1` 的强类型 `WikiMemoryStatsView` |
| `GET /api/users/me/wiki-memory` | 登录用户本人 | 读取个人全局 `USER` 记忆（`MEMORY.md`） | `WikiMemoryPageView`（含 `archiveBytes`） |
| `PUT /api/users/me/wiki-memory` | 登录用户本人 | 人工编辑个人全局 `USER` 记忆（带 CAS） | 同上，超 8KB 返回 `400` 或按确认触发归档 |

---

## 8. 指标与可观测设计（回答问题 7）

### 8.1 与 `docs/cn/design-memory-metrics.md` 的复用与服务端简化

完全复用 `design-memory-metrics.md` v1.1 的 **六段漏斗（Write → Index → Read → Context → Use → Health）**、**全部指标编号（W1–W16 / I1–I8 / R1–R8 / C1–C8 / U1–U9 / H1–H5）** 与 **事件 Envelope 契约（`coreai.memory.metrics/1`）**。

因为服务端全部 Wiki 读写均经受控工具与 `PgWikiMemoryStore` 完成（无 Shell 绕过、无外部编辑器写盘、无多进程本地锁竞争），**CLI 中最复杂的 3 个补偿模块在服务端直接归零**：

| CLI 侧机制（`design-memory-metrics.md`） | 服务端处置 | 对指标的影响 |
|---|---|---|
| `MemoryInventory.sweep()` + `MemoryBatchReconciler`（磁盘窗口对账） | **服务端不需要** | `W15 unattributed_write_rate = 0%`，`W16 batch_attribution_rate = 0%` |
| Shell/Python `intent` + `memory_paths` 声明 + `MemoryContextObserver`（抽样指纹审计） | **服务端不需要**（Wiki 页不在沙箱磁盘，Shell 无法 `cat` 到 PG） | `R6 declaration_gap = 0%`，`R7` 退化为 100% 确定性工具采集 |
| 进程独立本地 JSONL（`.core-ai/metrics/memory/events-*.jsonl`） | **替换为 PG `app.wiki_memory_events` + `app.wiki_memory_daily_stats`** | 解决多 Pod 聚合问题；单 Pod 无本地磁盘状态 |
| `W14 write_race`（30 分钟同页多 writer 推算） | **升级为精确观测** | 除保留 30 分钟多 writer 统计外，直接采集 `write_conflict`（CAS 冲突次数） |

### 8.2 服务端采集点映射

| 采集点类 | 产出事件 `event_type` | 驱动核心指标 |
|---|---|---|
| `ServerWikiMemoryInjector.prepare` | `inject`（含 `reason`, `agent_scope`, `bytes`, `tokens`, `sections`, `index_rows_total/shown`, `index_truncated`, `direct_pages`, `row_budget`, `duration_ms`, `degraded`） | `I3`, `I4`(分母), `I6`, `C1`, `C2`, `H3`, `H5` |
| `WikiMemoryCapability` (`wiki_read`/`wiki_search`/`wiki_list`) | `read`（含 `tool_call_id`, `reader`, `page`, `page_type`, `is_index`, `bytes`, `tokens`, `success`, `duration_ms`, `read_mechanism="tool"`） | `I4`(分子), `R2`, `R5` |
| `PgWikiMemoryStore` (`write`/`edit`/`delete`/CAS 冲突) | `write`（必填 `writer`、`existed`、`bytes_before/after`、`content_hash`、`revision`）、`delete`（带墓碑 30 天）、`write_conflict` | `W4`, `W6`, `W11`, `W12`, `W13`, `W14`, `U9` |
| `WikiExtractionWorker` | `extract.start` / `extract.end`（含 `run_id`, `trigger`, `duration_ms`, `pages_added/updated`, `model_calls`, 真实 `Usage` tokens & `cost_usd`, `failed`, `error_class`） | `W1`, `W2`, `W3`, `W9`, `W10` |
| `WikiMaintenanceTask` & `WikiCuratorWorker` | `maintain.start/end`, `index.reconcile`（`added/removed/updated/orphans/dead_rows`） | `I1`, `I2`, `H1`, `H2`, `H5` |
| `ServerMemoryMetricsRecorder` | `drop`（每 60s 汇总入队丢弃/熔断计数） | `H4 event_drop_rate` |

### 8.3 异步落库与聚合策略

- **写入链路**：每 Pod 单例 `ServerMemoryMetricsRecorder` 持有有界 `ArrayBlockingQueue<>(4096)`，生产者线程非阻塞 `offer()`（< 0.05ms）；单守护线程每 `2s` 或攒满 `100` 条批量 `INSERT` 至 `app.wiki_memory_events`（单事件 JSONB 上限 4KB，超限截断/丢弃记 `drop`）。
- **查询聚合**：`GET /api/agents/:id/wiki-memory/stats?days=7` 优先合并 `app.wiki_memory_daily_stats`（历史天）+ `app.wiki_memory_events`（当日实时）+ `app.wiki_memory_pages`（实时库存与静态 `directDiscoverable` 模拟），结果按 `(agentId, days)` 缓存 60s（人工写/维护时主动失效）。
- **隐私红线**：`app.wiki_memory_events` **严禁落库页面正文、用户提问、模型回答**；仅存 `page_path`、`content_sha256`、计数、Token 与耗时。

---

## 9. 失败隔离与性能预算（回答问题 8）

### 9.1 性能与成本硬预算

| 路径 | 线程 / 执行面 | p50 目标 | p99 上限 | 硬超时 | 超限 / 故障降级策略 |
|---|---|---:|---:|---:|---|
| **注入加载 (`ServerWikiMemoryInjector`)** | 会话构建 / 压缩刷新线程 | `< 10 ms` | `< 30 ms` | **`500 ms`** | **Fail-Open**：返回空 `<memories>`，记录 warn 与 `inject(degraded=true)`，主会话正常启动 |
| **Wiki 工具调用 (`wiki_read/write/edit/search`)** | 工具执行线程 | `< 15 ms` | `< 50 ms` | **`2,000 ms`** | 返回 `ToolCallResult.completed("Memory service temporarily unavailable; proceed without memory.")`，绝不抛未捕获异常打断 turn |
| **显式抽取 (`extract_memory_now`)** | 当前工具调用线程 | `< 8 s` | `< 25 s` | **`45 s`** / `10` turns | 超时则保留已落盘页并转交后台队列补抽，向模型返回 `"Memory save queued asynchronously"` |
| **后台异步抽取 (`WikiExtractionWorker`)** | 独立虚拟线程池（每 Pod 信号量 `4`） | `< 12 s` | `< 45 s` | **`120 s`** / `15` turns / `30K` in-tok / `$0.15` | 释放租约，退避重试（`2m→5m→15m`，上限 3 次）；单 Agent 冷却 `60s`、日上限 `20` 次自动抽取防死循环烧钱 |
| **Curator 维护 (`WikiCuratorWorker`)** | 独立虚拟线程池（每 Pod 信号量 `2`） | `< 30 s` | `< 90 s` | **`180 s`** / `20` turns | 中止本次 Curator，仍保证确定性索引对账不受影响；单 Agent 日上限 `1` 次 |
| **指标入队 (`ServerMemoryMetricsRecorder`)** | 任意调用线程 | `< 0.02 ms` | `< 0.2 ms` | 非阻塞 | 队列满（`4096`）立即丢弃计 `drop(queue_full)`；全链路 `catch (Throwable)`（除 `VirtualMachineError`） |

### 9.2 存储与规模配额（防失控膨胀）

| 配额项 | 默认上限（可配置） | 超限行为 |
|---|---:|---|
| 单页大小 | `256 KB`（对齐 `D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/appserver/LocalMemory.java:33`） | `wiki_write`/`wiki_edit` 拒绝并提示拆分为多页 |
| 单 Agent 活跃页数 | `500` 页 | 达 `80%`（400 页）自动触发 Curator 入队；达 `100%` 拒绝新建（允许编辑已有页） |
| 单 Agent 总字节数 | `20 MB` | 同上 |
| 单用户 `USER` 全局活跃记忆 | `8 KB`（`D:/core-ai/core-ai-cli/src/main/java/ai/core/cli/memory/GlobalUserMemory.java:25`） | 自动按行归档至 `MEMORY.archive.md`（归档上限 `1 MB`，超限按 FIFO 截断最旧归档） |
| 历史版本保留 | 每页保留最新 `20` 版且至少 `90` 天 | 每日 `WikiMaintenanceTask` 异步清理 |

### 9.3 三路独立熔断器

```mermaid
stateDiagram-v2
    [*] --> CLOSED: 正常运行
    CLOSED --> OPEN: 30s 内连续 5 次故障 / 超时 / 429
    OPEN --> HALF_OPEN: 冷却到期 (DB 60s / LLM 5m / Metrics 10m)
    HALF_OPEN --> CLOSED: 单次探测成功
    HALF_OPEN --> OPEN: 探测失败, 重置冷却
```

1. **PG 读写熔断器**（按子系统，冷却 60s）：跳闸期间注入直接返回空块、工具直接返回降级文本，防止 PG 抖动拖垮会话线程池。
2. **抽取 LLM 熔断器**（按提取模型，冷却 5m）：跳闸期间 Worker 暂停拉取新任务，已有任务留在 `PENDING` 待恢复后平滑消化。
3. **Metrics 写入熔断器**（冷却 10m）：跳闸期间停止写 `wiki_memory_events`，仅在内存累计 `drop(circuit_open)`，恢复后补写汇总 `drop` 事件。

---

## 10. 测试计划

本设计文档阶段不执行构建或测试；落地实施必须交付以下 5 层验证矩阵：

| 测试层级 | 核心用例与验证重点 |
|---|---|
| **1. `core-ai` 公共内核单测** | `MdMemoryRenderer` 与 CLI `MdMemoryProvider` 在关闭单行上限时输出**逐字节一致**；开启 `MAX_INDEX_ROW_CHARS=220` 时 592 字符超长行不挤垮 Project 段；`WikiPathValidator` 覆盖 `../`、反斜杠、空字节、大写、超长文件名、尝试写 `MEMORY.md`/`log.md` 拒绝；`WikiIndexReconciler` 保留已有 `description`/`when_to_use` 并清除死行 |
| **2. PG 存储与并发 CAS 集成测试** | 两个线程并发 `wiki_edit` 同一页面同 `expected_revision` → 精确 1 成功 1 返回 `WIKI_REVISION_CONFLICT`；页面写入与 `MEMORY.md` 索引更新 + `revisions` 快照同事务原子回滚验证；`save_user_memory` 跨 8KB 边界原子归档且不撕裂中文行；软删除 30 天墓碑 + 恢复 + 同名重建唯一索引行为 |
| **3. 多 Pod 调度与隔离集成测试** | 模拟 4 个并发 Worker 争抢同一 `agent_id` 的 `PENDING` 任务 → `FOR UPDATE SKIP LOCKED` + per-agent 租约保证同一时刻最多 1 个执行且零重复抽取；模拟 Worker 崩溃租约超时后自动回收重试；`MemoryAccessPolicy` 全矩阵权限测试（系统 Agent、Personal Assistant、非 Owner 共享 Agent 只读、API `ctk_` 子用户、Workflow 私有快照），验证跨用户零泄露（`C6 = 0`） |
| **4. core-ng 启动与契约测试** | `ServerApp` 模块接线测试验证 `PostgresModule` view 注册、eager `@Inject` 绑定顺序；core-ng `ClassValidator` 校验全部新增 WebService DTO/枚举（无 `Object`/`Map<String,Object>`/基本类型/Java `record`）；REST 归属越权测试（A 用户无法读/写/删/看统计 B 用户的 Agent Wiki） |
| **5. 失败注入与 A/B 效果验证** | 注入 PG 延迟 > 500ms / 连接中断 → 主会话仍正常回复且无未捕获异常；注入抽取模型 429/超时 → 熔断器跳闸且主会话延迟零抖动；Prompt Cache 验证（长会话中途触发后台抽取后 `messages[0]` 字节不变）；Phase 3 跑 `LEGACY_PG` vs `WIKI` 配对离线/线上实验（参考 `analysis-memory-metrics.md` §6 40+ case 题集，验证 `W1 > 99%`、`W3 > 95%`、`I1 = 100%`、`C6 = 0`） |

---

## 11. 分阶段实施与决策台账（回答问题 10、11）

### 11.1 分阶段实施计划（Phase 0..4）

| 阶段 | 预估周期 | 涉及模块 | 核心交付 | 独立验收标准 | 与 CLI 侧并行关系 | 风险与回滚方式 |
|---|---|---|---|---|---|---|
| **Phase 0：公共内核抽取与存量缺陷修复** | 1 周 | `core-ai`、`core-ai-server` | ① `core-ai` 新增 `ai.core.memory.wiki`（SPI、渲染器、路径校验、索引对账、提示词模板）；② 修复 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java:247`、`D:/core-ai/core-ai-server/src/main/java/ai/core/server/session/SessionRebuildManager.java:280` 漏查 `memoryEnabled`；③ 修复 `D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryWebServiceImpl.java:207-211,269` 归属/权限缺陷 | `core-ai` 单测全绿，`MdMemoryRenderer` 与 CLI 输出逐字节一致；server 既有行为零回归 | **可与 CLI Metrics Phase 0–1 完全并行**（无需等 CLI 重构即可供 Server 使用） | 风险极低（纯新增类 + 小范围 Bugfix）；直接 git revert |
| **Phase 1：PG 存储 + Wiki 工具面 + 注入 + REST** | 2 周 | `core-ai-api`、`core-ai-server-db-migration`、`core-ai-server`、`core-ai-frontend`（基础查看） | ① `V71__wiki_memory.sql`；② `PgWikiMemoryStore`、`WikiMemoryService`、`MemoryAccessPolicy`；③ `WikiMemoryCapability` 与 `ServerWikiMemoryInjector`（默认 `LEGACY_PG`，通过 `engine_mode=wiki` 开关开启）；④ `WikiMemoryWebServiceImpl` REST API | 开启 `engine_mode=wiki` 的测试 Agent 可完成读/写/改/搜/回滚/全局记忆；CAS 并发测试通过；PG 故障 Fail-Open 测试通过；跨用户隔离测试 `C6=0` | **完全独立于 CLI，100% 并行** | 风险：新表与注入路径 bug；回滚：`sys.memory.engine=legacy` 或删除实验 `engine_mode=wiki` 立即切回旧引擎，零影响 |
| **Phase 2：多 Pod 异步抽取 + 维护 + Curator + 指标闭环** | 2 周 | `core-ai-server` | ① `WikiExtractionScheduler` + `WikiExtractionWorker`（`SKIP LOCKED` + 租约 + OTel 归因）；② `WikiMaintenanceTask`（接入 `TaskRunner`）+ `WikiCuratorWorker`；③ `ServerMemoryMetricsRecorder` + 日聚合 + `GET .../stats` | 2+ Pod 压测零重复抽取；崩溃租约自动恢复；`AnalyticsWebService` 可按 `agent`/`user`/`source=system` 查看抽取成本；`stats` 接口输出完整 `W/I/R/C/H` 指标 | **与 CLI Metrics Phase 2 并行**，共用 `coreai.memory.metrics/1` 与 `stats/1` 契约 | 风险：抽取模型调用量/成本突增；回滚：关停开关 `sys.memory.wiki.extraction.enabled=false` + 熔断/日上限保护 |
| **Phase 3：存量迁移 + A/B 灰度 + 默认切换** | 2 周 | `core-ai-server`、`core-ai-frontend`（Health 卡） | ① `LegacyToWikiMigrator`（一次性确定性迁移）；② 通过 `AgentMemoryExperimentConfig` 对 Personal Assistant 与自主开发 Agent 跑 `LEGACY_PG` vs `WIKI` 灰度（内部 dogfood → 10% → 50% → 100%）；③ 切默认 `sys.memory.engine=wiki` | `W1 > 99%`、`W3 > 95%`、`I1 = 100%`、`C6 = 0`、`C1 p95 ≤ 3500 tok`；用户满意度与任务结果不低于 `LEGACY_PG` | **参考 CLI Metrics Phase 3 离线题集做评测对齐，但不硬阻塞 Server 灰度** | 风险：旧迁移数据格式引起召回波动；回滚：切回 `sys.memory.engine=legacy`，旧表只读保留 30 天零数据丢失 |
| **Phase 4：旧引擎下线与进阶能力** | 后续 | `core-ai-server`、`core-ai-cli`（可选） | ① 下线 `AgentMemoryConsolidationJob` 与 `LEGACY_PG` 代码分支（确认 30 天无回滚后归档/删旧表）；② 可选接入 CLI `POST /api/memory/metrics` 聚合上报至 `wiki_memory_daily_stats`；③ 按需评估 Workspace 只读导出或 `pgvector` 混合检索 | 旧 Job 停止后零遗留引用；新表查询延迟与容量曲线达标 | **仅 CLI 聚合上报端点需等 CLI Metrics Phase 4，其余独立** | 低风险；下线旧代码前先停 Job 观察 1 个发布周期 |

### 11.2 关键架构决策台账（D1–D14）

| ID | 决策项 | 采纳方案 | 主要备选方案 | 选择理由 | 影响面 | 状态 |
|---|---|---|---|---|---|---|
| **D1** | 主存储后端 | **PostgreSQL 虚拟 Wiki 文件系统**（`wiki_memory_pages` + `revisions`） | Workspace PVC；ObjectStorage Blob；PG+PVC 双向同步 | 覆盖无 Workspace 的 Agent/Run；无休眠延迟；支持强一致、CAS、单事务索引同步、版本历史与墓碑；零新增基础设施 | DB、Store、所有运行时 | **已定** |
| **D2** | 与旧 PG 记忆关系 | **单 Agent 单引擎分阶段替代**（`LEGACY_PG \| WIKI`），一次性确定性迁移，不双写 | 永久分层并存；双写过渡 | 单一真相源，避免过时冲突与 Token 翻倍；支持 A/B 对比与分钟级回滚 | 注入、工具、实验框架、迁移 | **已定** |
| **D3** | 作用域与非 Owner 共享隔离 | **`AGENT` + `USER` 双层作用域**；系统 Agent 全关；非 Owner 调共享 Agent 时 `AGENT` 只读、不抽取、`USER` 仅读调用者自身 | 仅 `AGENT` 单层；允许非 Owner 写入共享 Agent；增设 `WORKSPACE` 层 | 跨 Agent 复用个人偏好同时守住 `C6 = 0` 安全底线，防跨用户投毒与泄露 | `MemoryAccessPolicy`、工具、抽取 | **待拍板**（见 U1） |
| **D4** | 多轮会话重载与 Prompt Cache | **Prompt-Cache 友好刷新**：会话首轮/重建/压缩后刷新 `messages[0]`；中途抽取默认不改 `messages[0]` | 每次抽取原地改 `messages[0]`；每轮末尾追加动态消息 | 避免长会话每 5 轮打爆 Prefix Cache 导致输入成本暴增 3–10 倍 | 注入、压缩回调、成本 | **已定**（保留实验开关） |
| **D5** | 服务端工具面 | **免沙箱拦截的专用 `wiki_*` 工具集**（正则路径白名单 + CAS） | 复用 `write_file`/`edit_file`/`hash_edit_file` | 杜绝无沙箱宿主文件 RCE；避免被 `WorkspaceSandbox` 误拦截；禁止直接覆写 `MEMORY.md`/`log.md` | 工具、Prompt、安全 | **已定** |
| **D6** | 多 Pod 异步抽取调度 | **PG 游标 + `wiki_memory_jobs`（`FOR UPDATE SKIP LOCKED` + per-`agent_id` TTL 租约）+ 从 PG 读增量消息** | 复用无锁 `@Job`；进程内 `WeakHashMap` + `AgentFork`；引入外部 MQ | 彻底解决多 Pod 重复抽取、Pod 重启丢游标与休眠会话无法抽取；复用既有 PG 锁模式 | Worker、DB、运维 | **已定** |
| **D7** | 服务端指标存储与采集 | **PG `wiki_memory_events`（异步批量，90d）+ `wiki_memory_daily_stats`（365d）**，复用 `design-memory-metrics.md` 全部 ID，去掉磁盘对账与指纹审计 | 每 Pod 本地 JSONL；接入独立时序库 | 多 Pod 无法聚合本地 JSONL；受控工具使 `W15/W16/R6` 天然归零，大幅降复杂度 | Metrics、DB、UI | **已定** |
| **D8** | 索引单行预算修复 | `compactIndex` 增加 **`MAX_INDEX_ROW_CHARS = 220`** 硬截断 | 沿用 CLI 单行不截断 | 解决单条 592 字符行挤垮整段索引的已实测瓶颈（`analysis-memory-metrics.md` §2.6） | `core-ai` 共享渲染器 | **已定** |
| **D9** | `episodes/` 处置 | **服务端不移植 `episodes/` 与 `daily-logs/`**，保留现有 `search_sessions`/`read_session` | 同步移植 `episodes/` + `.lock` 机制 | 服务端 PG 已有完整 `chat_sessions`/`chat_messages` 检索，省去 4KB 注入预算与 `.lock` 复杂度 | 注入、工具、Prompt | **已定** |
| **D10** | 抽取模型与配额计费 | 抽取支持独立配置模型（需强工具调用能力）；`EXPLICIT` 计用户配额，后台自动抽取默认走平台预算（可配置开关） | 沿用 `deepseek-v4-flash` 固定不变；全部扣减用户配额 | Wiki 抽取依赖多轮精准 `wiki_read`/`wiki_edit` 工具调用，需验证模型能力；后台成本默认不意外耗尽用户配额 | 成本、配额、Analytics | **待拍板**（见 U2、U3） |
| **D11** | `wiki_delete` 对主 Agent 开放度 | **默认仅授予 Curator**，主 Agent 暂不开放 `wiki_delete` | 默认授予主 Agent | 降低模型幻觉误删高价值知识页的风险；用户仍可经 UI 删除或由 Curator 清理 | 工具权限、UX | **待拍板**（见 U4） |
| **D12** | 自主开发 Agent 与 Workspace 文件可见性 | **P1–P3 仅走 PG 专用 `wiki_*` 工具**，不往 `/workspace` 落盘；P4 按需评估单向只读导出 | 双向同步到 `/workspace/.core-ai/knowledge` | 避免与 RWO PVC 休眠/重置产生脑裂，保证所有 Agent 一致心智模型 | 自主开发 Agent、Workspace | **已定** |
| **D13** | 既有 `TRAJECTORIES` 迁移 | **不迁入 Wiki 页面**，留原表自然 90 天过期 | 全量迁移为 `reference/` 页面 | 避免把大量低密度会话流水变成 Wiki 噪声页，污染索引预算 | 迁移、索引质量 | **已定** |
| **D14** | 质量门禁 Parity 边界 | `wiki_read`/`wiki_write` **不计入** `EffectiveCapabilityResolver` 的通用 `FILE_READ`/`FILE_WRITE` | 计入通用文件能力 | 防止需要代码文件工具的 Agent 因开启记忆而误通过 B2 门禁 | Quality Gate | **已定** |

---

## 12. 风险、未决项与待核实清单（回答问题 12）

### 12.1 核心风险与缓解措施

| 风险 | 严重度 | 缓解措施 |
|---|---|---|
| **抽取模型工具调用稳定性不足**：Wiki 抽取是 5–15 轮多步工具调用 Agent（先 `wiki_list`/`wiki_read` 再 `wiki_edit`/`wiki_write`），远比旧 `MemoryConsolidationPrompt` 单次 JSON 输出复杂，弱模型易死循环或写乱格式 | 高 | ① 抽取工具内建路径白名单与 CAS 报错自愈提示；② 严格限制 `maxTurns=15`、单次 `$0.15`、单 Agent 日上限 20 次；③ Phase 2 落地前必须做目标抽取模型离线工具调用回归测试 |
| **长会话不刷新 `messages[0]` 导致用户体感“刚记住但没看到”** | 中 | `extract_memory_now` 工具返回明确的新增/更新页摘要进入当前对话上下文，模型当轮立即可见；若产品实测发现跨多轮极长会话仍有感知缺口，可对 `EXPLICIT` 触发单独开启一次轻量 `<memory-delta>` 提示或启用可选重载开关 |
| **PG 写放大（事件表 + 版本表 + 任务轮询）** | 中 | ① `wiki_memory_events` 异步批量写入（2s/100 条）+ 90 天自动裁剪；② `wiki_memory_jobs` 部分索引仅索引 `PENDING`/`RUNNING` 行，空队列轮询毫秒级；③ 预留评估是否将 `wiki_memory_events` 指向独立 Trace PG 库（`sys.trace.db.*`） |
| **共享 Agent 的知识边界误解**：团队期望多人共同训练一个共享团队 Agent 的 Wiki | 中 | 首版出于安全底线（防投毒与隐私泄漏）默认仅 Owner 可写；若产品明确需要“团队协作知识库”，需在后续阶段引入显式 `collaborator` 角色授权与审核队列 |

### 12.2 待产品 / 架构拍板的未决项（U1–U7）

| ID | 未决问题 | 本设计默认建议 | 拍板方 |
|---|---|---|---|
| **U1** | **非 Owner 调用共享自定义 Agent 时，`USER` 全局记忆与 `AGENT` 记忆的读写策略**：是否允许非 Owner 读取自己的 `USER` 全局记忆？是否需要“协作者可写入共享 Agent Wiki”的模式？ | 首版：`AGENT` 只读、`USER` 仅读调用者本人（API `ctk_` 子用户关闭）；协作者写共享库放后续版本 | 产品 + 架构 |
| **U2** | **服务端 Wiki 抽取默认模型选型**：继续沿用现有 `deepseek/deepseek-v4-flash`（`D:/core-ai/core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryConsolidationJob.java:62`），还是为主力 Wiki 抽取指定工具调用更稳的模型（或跟随 Agent 主模型）？ | 建议在 Phase 2 前用 20 个真实对话样本实测 `deepseek-v4-flash` 与候选模型在 `wiki_read`/`wiki_edit` 工具调用上的成功率（`W1`）与单次成本（`W9`）后再定默认模型 | 架构 |
| **U3** | **后台抽取与 Curator 的 Token/Cost 计费归属**：是否计入用户的 `ApiUserQuotaService` 配额？ | 建议：`EXPLICIT`（用户主动要求记住）计入用户配额；后台自动抽取与 Curator 默认归入平台系统预算（`sys.memory.wiki.billUserQuota=false`），同时在 Trace/Analytics 按 `userId`/`agentId` 完整可见 | 产品 + 商业化 |
| **U4** | **主 Agent 是否开放 `wiki_delete`**：用户明确说“忘掉我之前说的 X”时，是让主 Agent 调 `wiki_delete` 软删除，还是仅用 `wiki_edit` 划除/标记过期？ | 建议首版主 Agent 仅用 `wiki_edit` 修正或清空该条目，不开放 `wiki_delete`；若产品强调“一键彻底遗忘”体验，再开放带 `reason` 的软删除 | 产品 |
| **U5** | **普通自建 Agent 是否允许写 `USER` 全局记忆**：除 Personal Assistant 外，普通用户自建 Agent（如自主开发 Agent）默认能否调用 `save_user_memory` 写跨 Agent 全局偏好？ | 建议默认只读 `USER` 全局记忆，仅 Personal Assistant 或显式勾选开关的 Agent 可写，避免专用工具型 Agent 污染全局记忆 | 产品 |
| **U6** | **`wiki_memory_events` 落主库还是 Trace 专用库**：`D:/core-ai/core-ai-server/src/main/resources/sys.properties:86-96` 已支持独立 `sys.trace.db.*` 连接池，指标原始事件表是放主业务 PG 还是放 Trace PG？ | 建议 Phase 2 先落主库（零跨库 join，便于与 `wiki_memory_pages` 同库聚合），日事件量超 100 万条时再评估迁入 Trace PG | 架构 + 运维 |
| **U7** | **用户账号删除与 Agent 删除的级联清理策略**：删除自定义 Agent 时是立即软删还是物理清空其 `wiki_memory_pages`/`revisions`/`events`？ | 建议删除 Agent 时异步清理其 `AGENT` 作用域页面与游标（保留聚合统计）；账号删除时一并清理 `owner_user_id` 下全部 `USER` 与 `AGENT` 页面（对齐 `design-default-assistant-fork.md:246`） | 架构 + 合规 |

### 12.3 实施前待核实清单（V1–V7）

以下信息不在本次静态源码核实范围内，**Phase 1 动工前必须实测确认**：

| ID | 待核实项 | 核实方法 | 影响范围 |
|---|---|---|---|
| **V1** | 生产 / UAT 环境 `app.agent_memories` 实际数据规模（总行数、有记忆的活跃 `agent_id` 数量、单 Agent 最大行数与字节数） | 在 UAT/prod PG 只读查询统计 | 决定 Phase 3 `LegacyToWikiMigrator` 采用全量批迁移还是懒迁移 |
| **V2** | 生产 / UAT 环境主 PG 实例连接池余量（`sys.db.*` pool size × 副本数）与表膨胀/VACUUM 负载 | 查看集群 ConfigMap 与数据库监控 | 决定 `WikiExtractionWorker` 每 Pod 轮询间隔、并发信号量与 `wiki_memory_events` 是否分库（U6） |
| **V3** | `core-ai-frontend` 现有 Memory 管理页面的具体路由、API 调用点与组件结构（本次未逐行核实前端目录） | 读取 `core-ai-frontend/src/` 下引用 `/api/agents/:id/memories` 的页面 | 评估 Phase 1–3 前端改造工时与新旧 UI 切换方案 |
| **V4** | `core-ai-cli` 的 `agent.memory.extraction.model` / 服务端 `SystemSettingsService.memoryExtractionModel()` 在 dev/UAT/prod 实际配置的模型 ID 及其 `wiki_edit` 工具调用成功率 | 检查三环境配置并跑 20 条离线抽取 fixture | 直接决定 U2 抽取默认模型 |
| **V5** | 账号删除（User deletion）与 Agent 删除（`AgentDefinitionService.delete`）当前是否已级联删除 `app.agent_memories` 与游标 | 读取 `AgentDefinitionService.java` 与 `UserService` 删除逻辑 | 补齐 Wiki 记忆级联清理钩子（U7） |
| **V6** | `InProcessAgentSession` 中压缩完成回调能否安全并发修改 `agent.getMessages().getFirst()`（需核对 `CompressionLifecycle` 与 `Agent` 内部消息列表锁/线程模型） | 读取 `CompressionLifecycle.java` 与 `Agent.java` 消息列表访问路径 | 确保 Phase 1 压缩后刷新 `<memories>` 无 `ConcurrentModificationException` |
| **V7** | `ServerA2AService` / Channel / Trigger / Schedule 入口传入 `AgentRunBuilder` 与 `AgentSessionManager` 时，`callerUserId` 与 `definition.userId` 在各类身份（平台用户、API manager、`ctk_` sub-user、`system`）下的精确取值约定 | 核对 `CallerContexts.java`、`AgentRunService.java`、`ChannelModule` 入口 | 确保 `MemoryAccessPolicy` 的权限矩阵无边缘漏判 |
