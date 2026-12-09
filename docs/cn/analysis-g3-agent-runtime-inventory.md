# G3 只读盘点：Agent、运行、任务

- 日期：2026-11-12
- 范围：G3 14 个集合
- 状态：只读盘点，未改代码

## 1. 数据量与索引

### dev

| 集合 | 文档数 | 大小 | 平均文档 | 索引 |
|---|---:|---:|---:|---:|
| agents | 81 | 0.5MB | 6.4KB | 9 |
| agent_versions | 1 | ~0 | 1.0KB | 2 |
| agent_schedules | 1 | ~0 | 0.4KB | 3 |
| session_schedules | 0 | 0 | - | 4 |
| agent_runs | 1,065 | 32.0MB | 30.8KB | 6 |
| background_tasks | 272 | 0.1MB | 0.4KB | 1 |
| async_tool_tasks | 不存在 | - | - | - |
| hub_calls | 382 | 0.3MB | 0.9KB | 5 |
| media_jobs | 37 | 0.1MB | 1.6KB | 13 |
| notifications | 4 | ~0 | 0.3KB | 1 |
| cost_alert_rules | 不存在 | - | - | - |
| cost_alert_events | 0 | 0 | - | 2 |
| sandbox_snapshots | 11 | ~0 | 0.5KB | 3 |
| sandbox_epochs | 106 | ~0 | 0.1KB | 1 |

### UAT

| 集合 | 文档数 | 大小 | 平均文档 | 最大文档 | 索引 |
|---|---:|---:|---:|---:|---:|
| agents | 262 | 2.9MB | 11.2KB | 76.1KB | 13 |
| agent_versions | 0 | 0 | - | - | 2 |
| agent_schedules | 8 | ~0 | 0.5KB | - | 3 |
| session_schedules | 4 | ~0 | 0.8KB | - | 4 |
| agent_runs | 8,190 | 319.5MB | 39.9KB | 523.8KB | 5 |
| background_tasks | 290 | 0.1MB | 0.5KB | - | 3 |
| async_tool_tasks | 1 | ~0 | 1.1KB | - | 1 |
| hub_calls | 9,761 | 7.5MB | 0.8KB | 1.9KB | 5 |
| media_jobs | 2,984 | 11.3MB | 3.9KB | 20.0KB | 13 |
| notifications | 68 | ~0 | 0.3KB | - | 1 |
| cost_alert_rules | 不存在 | - | - | - | - |
| cost_alert_events | 0 | 0 | - | - | 2 |
| sandbox_snapshots | 135 | 0.1MB | 0.5KB | - | 3 |
| sandbox_epochs | 1,296 | 0.1MB | 0.1KB | - | 1 |

**结论**：G3 总量约 343MB，其中 `agent_runs` 占 319.5MB；`hub_calls` 有 90 天 TTL，仅 7.5MB；其余都可视为小表。

### 关键索引

- `agents`：user_id、system_default、created_at、updated_at、status、user+system_default、tool_ids、tools、system_prompt_id、published_config.system_prompt_id、user+type+name_key+id、status+type+name_key+id
- `agent_versions`：agent_id+created_at
- `agent_schedules`：agent_id、enabled+next_run_at
- `session_schedules`：enabled+next_run_at、session_id、created_at
- `agent_runs`：agent_id、agent_id+status、started_at desc、agent_id+started_at、trace_id（UAT；dev 无 trace_id 索引）
- `background_tasks`：type、status
- `hub_calls`：created_at TTL 90 天、user+created_at、kind+group+name+created_at、kind+created_at
- `media_jobs`：provider+upstream_video、user/session/agent_run+created_at、created_at、media_type+created_at、session/user/media_type/state/completed_at、media_type+state+file_id/completed_at、media_type+state+updated_at、artifact_state+claimed_at、artifact_state+next_attempt_at
- `notifications`：仅 `_id`
- `cost_alert_events`：rule+scope+scope_value+date 唯一
- `sandbox_snapshots`：session+status+created_at、expires_at
- `sandbox_epochs`：仅 `_id`（session id 即主键）

## 2. 数据质量与形态

- `agents`：UAT 无重复 `(user_id, name)`，无 null user/name；最大文档 76KB，主要是 prompt/published config。
- `agent_runs`：UAT 状态 `COMPLETED 7758 / FAILED 190 / TIMEOUT 82 / SKIPPED 155 / CANCELLED 8`；started_at 均非空；最大文档 524KB，主要是 transcript/output/artifacts。
- `media_jobs`：存在 legacy 无 `media_type` 的记录，语义按 video 处理；状态以 `image/completed 2825`、`video/completed 120` 为主，另有 11 failed、3 processing、3 video failed、1 submitted。
- `hub_calls`：UAT 全部 `success` 为 boolean；kind `mcp_tool 5118 / sandbox_tool 3996 / api_tool 529 / agent 81 / media 45`；最老 2026-09-08，TTL 90 天。
- `notifications`：UAT 68 条，`AGENT/UNREAD 19 + SYSTEM/UNREAD 49`，没有已读数据。
- `background_tasks`：UAT `SUCCESS 263 / FAILED 28 / RUNNING 1`。
- `sandbox_snapshots`：UAT `AVAILABLE 117 / UPLOADING 13`，有 expires_at 清理逻辑。
- `cost_alert_rules` 在 dev/UAT 都不存在；`cost_alert_events` 存在但为空。两者仍需建表，供功能首次使用。

## 3. 调用面盘点

引用数指生产代码中直接声明 `MongoCollection<T>` 的文件数，不代表查询复杂度。

### 3.1 AgentDefinition（33 个引用，G3 最关键）

主要调用方：

- `AgentDefinitionService`：创建、更新、删除、按 id/name 查询、列表 count
- `AgentListHelper` / `AgentQueryHelper`：可见性过滤（own/shared/system default/fork）、分页、搜索、favorites
- `PersonalAssistantService`：模板读取、个人 assistant fork、按 user+name 去重
- `AgentPortService`：导入/导出按 name_key / name 查重
- `AgentCatalogService`：启动/刷新时**全量加载** agents 到内存快照（投影排除大字段）
- `SubAgentAssembler` / `UserIdentityPrompt` / `SessionRestoreHelper` / `SessionRebuildManager` / `SessionAgentSnapshotSecurity`：按 id 读 agent 配置
- `WorkflowPortService` / `WorkflowAgentSnapshotService` / `WorkflowAgentOptionService` / `WorkflowPrivateAgentSafetyValidator`：workflow 引用 agent、选项列表、快照
- `ProjectAttributionStage` / `ProjectPlaybookService` / `ProjectReportQueryService` / `ProjectService` / `ProjectSubjectAnalysisStage` / `ProjectAnalysisService` / `ProjectMemberQueryService`：项目按 agent 成员、名称、选项
- `AgentScheduler` / `AgentRunService` / `AgentRunBuilder` / `AgentRunner`：执行前读定义
- `ComparisonAdoptionService` / `AgentVersionService` / `AgentComparisonService` / `ComparisonViewAssembler`：版本/对比
- `RunAgentAction`、`AgentMemoryWebServiceImpl`、`AgentMemoryConsolidationJob`、`AgentScheduleWebServiceImpl`

查询形态：

- 按 id `get`（最多）
- 按 `user_id + name` / `user_id + name_key` 查重
- 可见性列表：`user_id = caller OR system_default = true`，排除 template / 其他用户 fork，`type`、`ids` 过滤
- 排序：`updated_at` 或 `created_at` 降序
- 分页：skip/limit 或 page/limit；total=count(filter)
- 关键词搜索：Mongo 无法用索引做无锚点 regex，当前是**先按索引取候选、Java 内存过滤**
- 全量快照：AgentCatalogService 一次 `find` 全表（带 projection）
- 写入：insert / replace / delete；导入为 upsert 语义

建议：

- `AgentDefinitionStore` 必须支持 `get`、`find(query)`、`count(query)`、`insert`、`replace`、`delete`
- `query` 用结构化条件（userId、visibility、systemDefault、type、ids、forkedFrom、sort、skip/limit），不要把 Bson 泄漏到 store
- 关键词搜索继续在内存过滤，或后续引入 pg_trgm
- AgentCatalogService 的全量快照要在迁移完成后重新加载；启动迁移必须先于 catalog 初始化
- 这是 33 个消费方的核心依赖，必须**单独一批**先做，不能和 AgentRun 混在一起

### 3.2 AgentVersion（2 个引用）

- `AgentVersionService`、`AgentComparisonService`
- 按 `agent_id` 列出，`created_at` 降序；按 id get；insert/replace
- 数据量极小，类型化 `agent_id + created_at` + `config jsonb`

### 3.3 AgentSchedule（4 个引用）

- `AgentScheduleService`：按 agent_id 列出、全量列出
- `AgentScheduler`：`enabled=true AND next_run_at <= now` 扫描，按 next_run_at 条件更新做抢占
- `AgentScheduleWebServiceImpl`、`ProjectArtifactBinder`
- 关键字段：agent_id、user_id、enabled、next_run_at、cron/timezone、input/variables、project/subject、channel target
- 类型化 `agent_id`、`user_id`、`enabled`、`next_run_at`，其余 jsonb；索引 agent_id、enabled+next_run_at

### 3.4 SessionSchedule（2 个引用）

- `MongoScheduledTaskStore`：按 session_id 列表、`enabled+next_run_at` 扫描、条件更新抢占
- `AgentScheduleWebServiceImpl`：全量 count/list
- 类型化 session_id、user_id、enabled、next_run_at、created_at；索引 session_id、enabled+next_run_at

### 3.5 AgentRun（20 个引用，G3 最大）

主要调用方：

- `AgentRunService`：按 agent_id + status + user_id 列表，started_at 降序，count
- `AgentRunner` / `AgentRunBuilder` / `AgentRunTracer`：insert/replace；按 agent+schedule+status+started_at 查并发；trace_id 条件更新
- `AgentScheduler`：insert run
- `AgentRunArtifactSink`：get + replace artifacts
- `ProjectQueryService`：agent_id 范围 + status/id 过滤 + started_at 排序 + count
- `ProjectAttributionStage`：agent_id + started_at 游标，升/降序
- `ProjectAnalysisMaterialLoader` / `ProjectPlaybookService` / `ProjectReportQueryService` / `ProjectReportStage` / `ProjectStatsQueryService`：按 agent/时间取 run、trace_id 聚合、artifact
- `SelfHarnessApiCaller`：agent_id + since + attribution 过滤
- `MongoAgentRunGateway` / `WorkflowRunViewSupport` / `WorkflowWebServiceImpl`：子 run 按 id
- `StaleRunCleanupService`：`status IN (RUNNING,PENDING) AND started_at < cutoff`，升序，批量更新
- `OTLPIngestService`：按 run id + trace_id 空条件更新
- `AgentRunner`：按 agent+schedule+status+started_at 查重复运行

查询形态：

- 按 id get
- `agent_id` + `status` + `user_id` 列表，`started_at DESC`，count
- `agent_id` + `started_at` 游标（升/降）
- `status IN` + `started_at <` 清理
- `agent_id` + `schedule_id` + `status IN` + `started_at >=` 并发检查
- 按 ids 批量取
- trace_id 条件更新
- 写入 insert / replace（transcript、artifacts、token usage、status 全量替换）

建议：

- **不要在第一版分区**。UAT 8,190 条 / 320MB，单表完全可承受；`get(id)` 无需带时间键。分区会让主键和按 id 读取复杂化。等 prod 数据量或保留策略明确后再分区。
- 类型化列：id、agent_id、user_id、status、triggered_by、schedule_id、trace_id、started_at、queued_at、completed_at
- jsonb：input/output/transcript/artifacts/token_usage/error/error_stack
- 索引：agent_id+started_at、agent_id+status+started_at、status+started_at、trace_id
- 写入用 `insert` / `update(id, mutator)`；transcript/artifacts 大字段在 JSONB 内，更新整文档可能较重，需评估 JSONB 局部更新或保持整文档替换
- 迁移最后做，先用 dev 复制 + 抽样 transcript hash 对比

### 3.6 MediaJob（2 个引用，但生命周期复杂）

- `MediaJobService`：insert、get、按 handle 解析、findLatestCompleted（state/media_type/session/user + completed_at desc）、list（media_type/cost_source/user + created_at desc + count）、状态更新、定价更新
- `MediaJobArtifactStore`：claim（state/media_type/file_id/artifact_state/attempts/next_attempt_at 条件更新）、markStored/Poster/Expired/failed/retry、poster 扫描、stale processing 扫描
- 13 个索引说明查询面很宽；legacy `media_type` null 按 video 处理

建议：

- 类型化列覆盖所有过滤/排序字段：state、media_type、user_id、session_id、agent_run_id、provider_id、upstream_video_id、file_id、artifact_state、artifact_attempts、artifact_next_attempt_at、artifact_claimed_at、poster_attempted_at、created_at、updated_at、completed_at
- 其余（prompt、inputs、request/response 参数、cost 字段）jsonb
- 保留关键索引；`media_type` 的 null→video 语义需要统一为显式 `media_type` 或在 PG 查询用 `IS NULL OR = 'video'`
- claim/update 条件必须用原子 SQL，不能整文档读改写

### 3.7 HubCall（2 个引用）

- `HubCallAuditService`：insert，按 id 分段更新 success/status/error/task/context/tokens
- `HubCallQueryService`：created_at 范围、user_id、source、kind、success（true/false/null）、created_at desc
- TTL 90 天

建议：

- 类型化列：id、kind、user_id、source、group、name、success、created_at
- jsonb：target/ref/sandbox/task/context/tokens/preview/error 等
- 索引：created_at、user+created、kind+group+name+created、kind+created
- PG 无 TTL：用定时删除 `created_at < now()-90d`，或按月分区 drop；数据量小，先定时删除
- success 有 true/false/null 三态，不能用 primitive

### 3.8 BackgroundTask（1 个引用）

- `TaskRunner`：id = `type:date`；retry 条件更新 FAILED→RUNNING；list by type + `_id DESC`
- 类型化 type/status/claimed_by/started_at/completed_at/retry_count；logs/task_state jsonb
- 索引 type、status；主键 id

### 3.9 AsyncToolTaskRecord（1 个引用）

- `MongoAsyncTaskPersistence`：save=replace、load=get、delete ids、clear all、listIds prefix regex
- id 是任务 key；data 是序列化任务
- PG 表：id、data text、updated_at；prefix 用 `id LIKE ?`
- 数据量极小

### 3.10 Notification（1 个引用）

- `NotificationService`：insert、按 user+category+status 列表 created_at desc、count、mark read/all read
- 类型化 user_id/category/type/status/created_at/read_at/agent_id/session_id；title/message text
- 索引 user+created_at、user+status、user+category+status

### 3.11 CostAlertRule / CostAlertEvent（各 2 个引用）

- 规则：全量 `find(new Query())` 后 Java 过滤 enabled；管理端列表/CRUD
- 事件：`rule_id`/date 范围查询 created_at desc；唯一 `rule_id+scope+scope_value+date`；insert duplicate → skip
- dev/UAT 目前无规则数据，但功能必须保留
- PG：规则表类型化 name/enabled/metric/scope/scope_value/threshold；events 唯一索引 + date 索引

### 3.12 SandboxSnapshotDoc / SandboxEpochDoc（各 1 个引用）

- `SandboxSnapshotService`：
  - epoch：按 session id 条件更新 `epoch=current`，读 epoch
  - snapshot：insert、按 id+status 条件更新 AVAILABLE、按 expires_at 删除、按 session_id 列表、按 session+AVAILABLE+created_at desc、按 id 删除标记
- PG：epoch id=session_id, epoch bigint；snapshot 类型化 session/user/epoch/status/blob_key/created_at/expires_at，其余 jsonb
- 索引 session+status+created_at、expires_at

## 4. 建议分批

### G3a：Agent 配置与调度

- AgentDefinition
- AgentVersion
- AgentSchedule
- SessionSchedule

风险最高的是 AgentDefinition（33 个消费方、全量 catalog 快照）。必须先做 store 和所有调用方，再切 dev。

### G3b：任务与通知

- BackgroundTask
- AsyncToolTaskRecord
- Notification
- CostAlertRule
- CostAlertEvent
- SandboxSnapshotDoc
- SandboxEpochDoc

都是小表，可一次迁移；注意条件更新的原子性。

### G3c：媒体与 Hub 审计

- MediaJob
- HubCall

MediaJob 生命周期更新多；HubCall 有 90 天 TTL，需要 PG 保留策略。

### G3d：AgentRun

- AgentRun

最后做，数据最大、写入 replace 最重，需要单独评估 JSONB 大字段更新和迁移耗时。

## 5. 待确认

1. **AgentRun 是否分区**：建议第一版不分区，prod 数据量再评估。
2. **AgentDefinition 关键词搜索**：继续内存过滤，还是引入 pg_trgm。
3. **AgentCatalogService 快照**：迁移后如何触发刷新，是否需要版本号/失效事件。
4. **AgentDefinition 写入并发**：当前 replace 可能覆盖并发编辑，PG 是否用行锁/版本号。
5. **HubCall 保留策略**：定时 DELETE 还是月分区 DROP。
6. **MediaJob legacy media_type null**：PG 查询统一兼容，还是迁移时回填为 video。
7. **迁移顺序**：AgentDefinition 必须先于 AgentRun、Project、Workflow 等消费者；store 绑定要早于 ProjectAttributionModule / SessionModule / WorkflowModule。
8. **数据复制**：AgentDefinition/AgentRun 是否沿用 G2 的启动迁移 + marker；AgentRun 320MB 可接受，但 prod 需评估。

## 6. 下一步

先做 **G3a 的 AgentDefinition 调用面细化**：

- 把 33 个文件按「按 id 读 / 列表过滤 / 名称查重 / 全量快照 / 写入」分类
- 定义 `AgentDefinitionQuery` 和 `AgentDefinitionStore`
- 先接 Mongo/PG 双实现和单测，不改切流
- 再处理其余三个配置集合
