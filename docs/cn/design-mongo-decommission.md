# MongoDB 下线设计（core-ai-server）

> **状态（2026-12-09 更新，以此为准）**
> - **P2 运行时解耦 + P3 代码清除已于 2026-11-30 完成**：commit `5dd11f659` 删除 Mongo 启动路径与 103 个 `SchemaMigration`，commit `3b556dad2` 删除全部 `Mongo*` 存储、实体注解、测试替身与 `core-ng-mongo` 依赖。现网 `sys.store.mode=pg` 是唯一支持值（`sys.properties:71-72`、`ServerApp.verifyStoreMode()`）。
> - **P4 数据归档与删除仍未执行**：`core-ai` database、Mongo PVC、`fbr-env-project` 中的 Mongo 引用尚未摘除，属运维动作。
> - 2026-12-09 又做了一轮「残留文本清理」：删死字段（`writeLeaseToken` / `writeLeaseExpiresAt` / `lastWriteToken`）、`mongoValue()` 改名 `storedValue()`、修正约 50 处仍声称当前使用 Mongo 的注释与用户文档、重写 `AGENTS.md` 与 autodev prompt 中的 Mongo 规则。历史决策与迁移记录一律保留原样。
> - 本文以下章节保留 2026-11-15 / 2026-11-24 的原始设计与调研记录，不再逐条回写。

> 原始状态：**Deferred / Waiting**（2026-11-15 决定：Mongo 下线延后；先完成 UAT 热 span 归档。P2–P4 暂不启动。）
> 日期：2026-11-15
> 范围：`core-ai-server` 在 dev / UAT / prod 的 MongoDB 依赖，以及 `core-ai` database 的下线与删除；当前实际执行范围仅限 **UAT 热 span 归档**
> 约束：**只做设计与只读调研**。本文不修改代码、不部署、不删除数据、不修改 env 仓库；热 span 归档是用户明确授权的一次性只读导出，**不删除 Mongo 数据**。
> 关联文档：
> - `docs/cn/design-mongo-native-postgresql-migration.md`：G1–G5 原生 PG 迁移设计
> - `docs/validation/2026-11-14-migration-completeness-audit.md`：迁移完整性审计（最终 PASS）
> - `docs/validation/2026-11-14-prod-pg-migration-plan.md`：prod 切流执行记录
> - `docs/cn/design-trace-postgresql-migration.md`：trace/span/payload 迁移细节

> **当前执行状态（更新于 2026-11-24）**
> - Mongo 下线**延后**：不 drop `core-ai` database、不移除运行时 Mongo 依赖、不执行 P2–P4。
> - P0 观察期**延长**：原 2026-12-14 不再作为 P2 触发日；新的 P2 最早日期在热 span 归档验收后重新确认（至少为归档验收通过 + 30 天）。
> - 本次只执行 **UAT 热 span 归档**（§10）；归档完成后只在本文记录位置与校验结果，Mongo 数据保持不动。
> - 2026-11-24 复核：prod `app.g2_migration_markers` 的 `spans_v1`（2026-11-14 11:23:54 UTC）已存在，27,452 条 legacy span 全部回填；PG 侧少 3,738 条是 2026-10-15…10-24 的旧 span 已过 30 天保留期、由归档任务从 PG 删除，不是漏迁。记录：`docs/validation/2026-11-24-pg-flyway-ledger-and-mongo-prep.md`。
> - 2026-11-24 已准备 prod 的 `SYS_TRACE_SPAN_MIGRATION=skip` 变更：`fbr-prod-env-project` 本地分支 `ops/prod-trace-span-skip`（commit `c8763c3`），**未 push、未部署**。
> - 2026-11-24 已将 dev/UAT 的 Flyway 账本对齐到 V53；prod 仍为 V48，只输出 runbook，未执行任何写操作。P2–P4 仍未启动，未删除任何 Mongo 数据/PVC。

## 0. 原始需求与文档约定

### 0.1 原始需求（原文）

> 设计 MongoDB 下线计划（**只做设计/只读调研，不改代码、不部署、不删数据**）。
>
> 背景：
> - dev / UAT / prod 已完成 G1–G5 + dataset 的 PostgreSQL 迁移，最终审计 PASS（`docs/validation/2026-11-14-migration-completeness-audit.md`）
> - 三个环境当前都是 `SYS_STORE_MODE=pg`，新数据写 PG
> - Mongo 中仍有：回滚数据（设计保留 ≥30 天）、`schema_versions`（core-ng 元数据）、UAT 切流前 legacy spans（已归档 Azure Blob，应用不读写）、dev `test_*` 空集合
> - 代码仍保留 `Mongo*Store` 双实现、`ServerApp.registerMongo`、Mongo URI 配置和依赖
>
> 要求：产出 `docs/cn/design-mongo-decommission.md`，覆盖目标/非目标/触发条件、现状盘点、分阶段计划、回滚点与不可逆边界、风险清单、验证与验收、时间线与工作量、文档治理。
>
> 约束：只读；可以看代码、配置、kubectl 只读查询；不要改代码、不要部署、不要删数据、不要改 env 仓库。设计要基于实际代码与数据，不要凭空假设；给出源码/文档证据。

### 0.2 需求编号与本文对应

| 编号 | 需求 | 本文位置 |
|---|---|---|
| RQ1 | 目标 / 非目标 / 触发条件：观察期、错误率、P95、数据一致性、允许开始下线的条件 | §2 |
| RQ2 | 现状盘点：集合归属、代码引用、三环境部署形态/数据量/备份 | §3 |
| RQ3 | 分阶段计划：每阶段进入/退出条件 | §4 |
| RQ4 | 回滚点与不可逆边界 | §5 |
| RQ5 | 风险清单：隐藏读写、`schema_versions`、UAT spans、配置遗漏、代码回退 | §6 |
| RQ6 | 验证与验收：连接数归零、日志无 Mongo 错误、代码无引用、E2E、最终审计 | §7 |
| RQ7 | 时间线与工作量：估时、窗口、责任划分 | §8 |
| RQ8 | 文档治理：决策记录、开放问题、变更历史 | §9 |

### 0.3 证据口径

- 所有数据截至 **2026-11-15**，通过只读 `kubectl get/exec`、`mongosh` 查询、`psql` 查询和源码扫描获得。
- Mongo 行数：`db.collection.stats().count`；大小：`db.stats().dataSize/storageSize` 和 `collStats.size/storageSize`。
- PG 行数：`count(*)`；版本：`app.flyway_schema_history`。
- "core-ai 连接数"：Mongo `$currentOp` 中 `clientMetadata.application.name = core-ai-server` 的连接数，不是集群总连接数。
- 已知数据缺口沿用 `2026-11-14-migration-completeness-audit.md` §7：dev 的 28 条 memory、1 条 agent_run 已在收尾时补捞；UAT `async_tool_tasks` 1 条 FAILED、`sandbox_snapshots` 23 条为预期差异。
- 本文不把"文档里写过"当作事实；关键结论都给出源码/配置/运行时证据。

## 1. 结论摘要

1. **下线对象不是整个 Mongo 集群，而是 `core-ai` database。** dev/UAT/prod 的 Mongo 是共享集群，除 `core-ai` 外还有 24–36 个 database、约 20+ 个 FBR 服务在用；`core-ai` 只占 74.4% / 98.0% / 38.6% 的磁盘，且只占 4 条连接。删除 StatefulSet/Service 会直接打断其他服务，**不在本次范围**。
2. **业务数据已经迁完，Mongo 剩余物只有四类**：回滚副本（G1–G5 全部集合）、`schema_versions`、UAT `spans`、dev `test_*`。`app.g2_migration_markers` 在 dev/UAT/prod 分别为 36/35/36 条，`app.migration_progress` 为空，说明回填均已收口。
3. **UAT `spans` 是最大的数据缺口，已于 2026-11-15 完成归档（§10）。** UAT 有 394,122（estimated）/ 394,315（exact）条 span / 152.6 GB，其中只有约 9,346 条在切流时刚超出 30 天归档窗口；切流后 `TraceArchiveService` 改为读写 PG store，**无法再归档或删除 Mongo 里的 span**。另发现 72 个没有 trace 文档的 orphan trace_id（1,322 条 span / 502.7 MB）。2026-11-15 已导出 16 个 BSON gzip 分片（394,315 docs / 52.36 GiB）到 Azure Blob，manifest/checksum/抽样 restore 已通过；**Mongo 数据未删除**。
4. **`sys.mongo.uri` 不只是连接串，还是 gateway secret 的 legacy 解密 key。** `SettingsModule` 用 `requiredProperty("sys.mongo.uri")` 构造 `GatewaySecretProtector` 的 legacy key；dev/UAT/prod 分别有 4/8/3 条 `apiKeyEncrypted`。**只要其中任何一条是用 legacy key 加密的**，直接删 URI 就会导致该 provider 的 key 无法解密；必须先逐条验证并重新加密（或显式保留 `SYS_GATEWAY_LEGACY_SECRET`）。
5. **代码下线的工作量远大于"删几个 Store"。** 除 66 个 Mongo Store/Repository/Persistence 绑定、29 个迁移服务、103 个 `SchemaMigrationV*`、113 个测试文件外，还有 **159 个文件** import `core.framework.mongo` 的 `@Collection/@Field/@Id/@View/@MongoEnumValue` 注解。真正删除 `core-ng-mongo` 依赖需要一次性清理这些注解，预计 26–37 人日；建议拆成"运行时解耦"和"代码/依赖清除"两阶段，先拿到零连接的可回滚里程碑。

## 2. 目标 / 非目标 / 触发条件

### 2.1 目标

| 编号 | 目标 | 验收口径 |
|---|---|---|
| G1 | `core-ai-server` 在 dev/UAT/prod **不再建立 Mongo 连接** | `$currentOp` 中 `core-ai-server` 连接数为 0，持续 7 天 |
| G2 | 应用不再读写 `core-ai` database | `schema_versions` 文档数不变；Mongo 侧无 core-ai 写入 |
| G3 | 代码中删除 Mongo 运行时路径 | 无 `registerMongo`、无 `MongoCollection` 注入、无 Mongo 迁移服务、无 `sys.mongo.uri` |
| G4 | 构建不再依赖 Mongo driver | `build.gradle.kts` 无 `core-ng-mongo`；运行时 classpath 无 `mongodb-driver-*` |
| G5 | `core-ai` database 在保留期后可安全删除 | 全量 dump + manifest + 抽样恢复通过后，`dropDatabase` |
| G6 | 整个过程可审计、可回滚 | 每个阶段有进入/退出条件、回滚动作和证据文件；区分"应用版本回滚"与"存储回滚" |

### 2.2 非目标

| 编号 | 非目标 | 原因 |
|---|---|---|
| N1 | 下线 dev/UAT/prod 的 Mongo 集群、StatefulSet、Service、PVC、快照 | 共享集群；其他 FBR 服务仍在用（见 §3.5） |
| N2 | 把其他 database 迁走或改造 | 不属于 core-ai 的边界；需要各服务 owner 单独立项 |
| N3 | 零停机 | 允许维护窗口；但本方案的大部分动作可以在线完成 |
| N4 | 重写 PG 数据模型或查询 | G1–G5 已完成，本文只做下线 |
| N5 | 删除 UAT 以外的 trace 归档 | dev/prod 的 spans 已进 PG；UAT 归档是独立动作 |
| N6 | 在本文阶段内完成自建部署的 Mongo→PG 数据迁移工具 | 自建部署的兼容策略是开放问题 D2；如需支持，另立需求 |
| N7 | 立即回收 UAT 450 GiB 的 PV 容量 | Azure Disk 不能缩容；需要重建共享集群，另立项目（见 §4.6） |

### 2.3 触发条件与观察期

#### 2.3.1 观察期

- **T0 = 2026-11-14 19:20 UTC**：prod 完成 G1–G5 切流（`docs/validation/2026-11-14-prod-pg-migration-plan.md` §12.3）。
- 原计划最短观察期 = 30 个连续自然日，即 2026-12-14 之后允许进入 P2。
- **2026-11-15 决定：Mongo 下线延后，P0 观察期延长。** 2026-12-14 不再作为 P2 触发日；新的 P2 最早日期在 UAT 热 span 归档验收后重新确认（至少为归档验收通过 + 30 天）。P2–P4 暂不启动。
- 观察期内不允许把 `SYS_STORE_MODE` 改回 `mongo`；不允许在 Mongo 上新增业务写入；不允许删除 Mongo 数据；本次热 span 归档是唯一的 Mongo 读取动作。

#### 2.3.2 指标门槛

| 指标 | 口径 | 门槛 | 数据来源 |
|---|---|---|---|
| 可用性 | core-ai-server 5xx / 总请求 | ≤ 0.5%，且不高于切流前 30 天基线 +0.2pp | 网关/应用日志、Kibana |
| P95 延迟 | 核心 API（sessions/messages/agents/traces） | ≤ 切流前 30 天基线 +10% | APM/日志 |
| P0/P1 | 事故等级 | 0 起 | 值班记录 |
| 回滚次数 | 因 PG 问题回退 Mongo | 0 次 | 发布记录 |
| 数据一致性 | 逐集合 count + `_id` 差集 | 无新增 GAP；已知差异见 §0.3 | 审计脚本 |
| Mongo 写入 | core-ai 对 `core-ai` DB 的写操作 | 无新增；仅启动时读 `schema_versions` | `$currentOp`、文档数 |
| 连接数 | `appName=core-ai-server` | 观察期允许 4 条；P2 后必须 0 | `$currentOp` |
| 错误日志 | `MongoTimeoutException`/`MongoSocketException`/`MongoWriteException` | 0 条 ERROR | Kibana |
| 迁移 marker | `app.g2_migration_markers` | dev 36 / UAT 35 / prod 36；`migration_progress` 0 行 | `psql` |
| 镜像一致性 | 三环境 release | 同一 release；Flyway 同一版本 | `kubectl get deploy`、`flyway_schema_history` |

#### 2.3.3 硬性阻断条件

以下任一未满足，**不得进入 P2**：

1. UAT `spans` 的全量归档/转储没有通过 manifest + 抽样恢复（§4.2）。**2026-11-15 已完成（§10）**；未来恢复下线时直接复用，不重复 dump。
2. prod 的最终 dump 不在持久化存储（Azure Blob），只存在本机/临时盘。
3. gateway provider 的 `apiKeyEncrypted` 没有逐条验证可用主 key 解密，或没有保留 legacy key。
4. 三环境镜像/Flyway 版本不一致（当前 dev 2.0.239/V38，UAT/prod 2.0.234/V37，见 §3.7）。
5. 仍有业务代码路径读写 Mongo（§3.4 的清单未清零）。
6. D2（是否保留自建 Mongo 支持）未决策，而 P3 又要求删除全部 Mongo 代码。

## 3. 现状盘点

### 3.1 环境、部署形态与数据量

三个环境的 Mongo 都是 **无认证** 的 3 节点副本集（`mongod` 启动参数没有 `--auth`/keyfile），跑在运营 namespace 的 StatefulSet 里，PVC 由 snapscheduler 做卷快照。

| 项 | dev | UAT | prod |
|---|---|---|---|
| AKS cluster | `FBRDevAKSCluster` | `FBRDevAKSCluster` | `FBRProdAKSCluster` |
| Mongo namespace | `dev` | `uat` | `prod` |
| 副本集 | `fbr-dev` | `fbr-uat` | `fbr-prod` |
| 副本数 | 3 | 3 | 3 |
| 镜像 | `mongo:7.0.30` | `mongo:7.0.30` | `mongo:7.0.30` |
| CPU / 内存 limit | 500m / 1Gi | 500m / 4Gi | 1000m / 2Gi |
| PVC | 3 × 20Gi `ssd-zrs-wait` | 3 × 150Gi `csi-ssd-wait` | 3 × 50Gi `csi-ssd-wait` |
| `core-ai` DB BSON / 磁盘 | 3.44 GB / 4.73 GB | 163.73 GB / 112.67 GB | 2.74 GB / 2.50 GB |
| 集群 database 总量 | 6.35 GB | 115.16 GB | 6.51 GB |
| `core-ai` 占比 | **74.4%** | **98.0%** | **38.6%** |
| `core-ai` 文档数 | 122,905 | 600,797 | 72,065 |
| `core-ai` 集合数 | 65（含 `test_*`） | 63 | 59 |
| core-ai 连接 / 集群总连接 | **4 / 114** | **4 / 144** | **4 / 166** |
| 卷快照 | 每日 14 + 每 4 小时 12 | 同左 | 同左 |
| 逻辑 dump | 无 | 无全量（仅 trace 归档） | 755,204,096 B 本机一份 |
| Mongo 认证 | 无 | 无 | 无 |
| 对外 LB | `mongodb-external` 52.254.112.240 | `mongodb-external` 20.57.86.90 | 无 `mongodb-external`，仅 3 个内部 LB |

证据：

- dev/UAT 清单在 `D:\fbr-env-project`，prod 清单在 `D:\fbr-prod-env-project`；本文路径省略仓库前缀。
- `azure/dev/kube/resource/ops/01-mongodb.yml:2-58`、`azure/uat/kube/resource/ops/01-mongodb.yml:2-68`、`azure/prod/kube/resource/ops/01-mongodb.yml:2-56`。
- `azure/dev/kube/resource/app/ai/config/14-core-ai-server-config.yml:12`、`azure/uat/kube/resource/app/ai/config/20-core-ai-server-config.yml:12`、`azure/prod/kube/resource/app/ai/config/20-core-ai-server-config.yml:12`：`SYS_MONGO_URI` 指向 `mongodb-0/1/2`。
- `kubectl exec mongodb-0 -- mongosh --eval 'db.getSiblingDB("core-ai").stats()'`（2026-11-15）。
- `kubectl exec mongodb-0 -- mongosh --eval 'db.adminCommand({listDatabases:1})'`。
- `kubectl exec mongodb-0 -- mongosh --eval 'db.serverStatus().connections'`。
- `azure/dev/kube/resource/ops/05-snapscheduler.yml:1-35`、`azure/uat/kube/resource/ops/06-snapscheduler.yml:1-35`、`azure/prod/kube/resource/ops/06-snapscheduler.yml:1-35`。

**口径提醒**：`core-ai` 的 4 条连接来自 2 个 pod 的连接池（合计 4 条），不是 4 个业务请求。集群总连接 114–166 条来自其他服务、mongosh、exporter 和内部复制线程。UAT 还显式设置了 `--wiredTigerCacheSizeGB 1`（`azure/uat/kube/resource/ops/01-mongodb.yml:46-47`），在大批量 dump 时更容易被挤出 cache。

### 3.2 集合最终归属分类

`ServerApp.registerMongo()` 当前注册 78 条 `mongo.collection/view`，其中 **73 个 collection + 5 个 view**；三个环境实际落盘的集合数为 65/63/59（空集合不落盘）。每个集合的最终归属如下：

| 分类 | 集合 | dev | UAT | prod | 最终处置 |
|---|---|---:|---:|---:|---|
| **A. 已迁 PG，应用仍在读写** | G1–G5 + dataset 的业务集合（见下） | 61 个业务集合 | 62 个业务集合 | 58 个业务集合 | PG 是唯一事实源；Mongo 副本只作 30 天回滚，P4 随 DB 删除 |
| **B. 已迁 PG，Mongo 仅历史副本** | `trace_payload_blobs` | 30 | 20,077 | 60 | PG `app.trace_payloads` 为 30 / 20,124 / 60；Mongo 冻结 |
| **C. 已迁 PG，Mongo 冻结** | `spans`（dev/prod） | 13,008 | — | 27,452 | dev/prod 已回填；UAT 例外见 D |
| **D. 未迁 PG，需要独立归档** | `spans`（UAT only） | — | **394,122（estimated）/ 394,315（exact）** | — | **已于 2026-11-15 完成归档（§10）**：16 分片 / 394,315 docs / 52.36 GiB；Mongo 数据未删；后续下线复用该归档 |
| **E. Mongo 元数据** | `schema_versions` | 122 | 119 | 114 | 无 PG 替代；Flyway 已接管；随 DB 删除 |
| **F. 测试残留** | `test_pf` / `test_rs` / `test_write` | 0 / 0 / 0 | 不存在 | 不存在 | 无代码引用；随 DB 删除 |
| **G. A 类中的空集合 / 从未落盘** | `cost_alert_rules`、`project_report_drafts`、`user_reports`、`user_todos`、`prompt_templates`、`agent_memory_experiment_configs`、`agent_quality_rules`、`agent_quality_rule_revisions`、`agent_quality_policy_revisions`、`agent_quality_policy_heads`、`agent_quality_runs`、`agent_publication_records` | 0 | 0 | 0 | 无独立数据动作；随 DB 删除。普通集合的 PG 表已存在；6 个 quality 表仅 dev V38 已建，UAT/prod 待 V38 |

> **dev spans 的口径**：dev 部署里的 `SYS_TRACE_SPAN_MIGRATION=skip` 只表示"不再重复回填"，不是"历史未迁"。`app.g2_migration_markers` 的 `spans_v1` 已于 2026-11-13 07:00 写入，PG `app.spans` 22,614 条包含历史 13,008 条 + 切流后新增；Mongo 的 13,008 条是冻结副本。不要因为 `skip` 误判为 C 类未迁。
>
> **quality gate 集合**：`agent_quality_*` 与 `agent_publication_records` 是三环境 `registerMongo` 都注册、但 Mongo 侧均 **0 文档**的集合；dev 已执行 Flyway V38，PG 侧有 9/11/5/1/16/5 条数据；UAT/prod 仍在 V37，PG 表尚未创建。P1.1 的对账基线必须包含这 6 个集合，不能只按旧审计的 66 组。

**A 类集合清单**（按迁移组，PG 表名默认与集合名相同，例外见附录 A）：

| 组 | 集合 |
|---|---|
| G1 身份/配置/项目 | `users`, `api_keys`, `system_settings`, `system_prompts`, `service_api`, `triggers`, `gateway_model`, `gateway_provider`, `tool_registry`, `skills`, `marketplace_repos`, `channels`, `ocg_configs`, `projects`, `project_subjects`, `project_subject_attributions`, `project_subject_events`, `project_target_scans`, `project_stats`, `project_report_drafts`, `prompt_templates`, `datasets`, `dataset_records` |
| G2 会话/消息/文件 | `chat_sessions`, `chat_messages`, `file_records`, `session_feedback`, `session_notices`, `user_channel_targets`, `session_attachment_ref`, `gemini_files`, `user_reports`, `user_todos`, `session_shares` |
| G3 Agent/运行/任务 | `agents`, `agent_versions`, `agent_schedules`, `session_schedules`, `agent_runs`, `background_tasks`, `async_tool_tasks`, `hub_calls`, `media_jobs`, `notifications`, `cost_alert_rules`, `cost_alert_events`, `sandbox_snapshots`, `sandbox_epochs` |
| G4 记忆/对比/工作流/回放 | `agent_memories`, `agent_memory_extraction_cursors`, `agent_memory_experiment_configs`, `agent_memory_experiment_runs`, `agent_comparisons`, `comparison_votes`, `workflow_definitions`, `workflow_published_versions`, `workflow_runs`, `workflow_node_runs`, `replay_experiments`, `replay_runs` |
| G5 Trace/统计 | `traces`, `trace_daily_stats`, `analytics_daily_stats`, `runtime_samples`（`spans`、`trace_payload_blobs` 单列） |

**B/C/D 的关键数字**（2026-11-15 `collStats`）：

| 集合 | 环境 | docs | BSON | 磁盘 | PG 对应 |
|---|---|---:|---:|---:|---|
| `trace_payload_blobs` | dev | 30 | 5.25 MB | 5.62 MB | `app.trace_payloads` 30 |
| `trace_payload_blobs` | UAT | 20,077 | 8.11 GB | 8.17 GB | `app.trace_payloads` 20,124 |
| `trace_payload_blobs` | prod | 60 | 10.73 MB | 11.22 MB | `app.trace_payloads` 60 |
| `spans` | dev | 13,008 | 3.14 GB | 4.11 GB | `app.spans` 22,614（切流后新增） |
| `spans` | UAT | **394,122** | **152.56 GB** | **101.19 GB** | `app.spans` 2,414（切流后新增，未回填历史） |
| `spans` | prod | 27,452 | 2.50 GB | 2.30 GB | `app.spans` 27,464（切流后新增） |

**为什么 UAT spans 不能直接删**：

1. `TraceArchiveService` 在 2026-11-14 之后只依赖 `TraceStore`/`SpanStore`/`TracePayloadStore`（`core-ai-server/src/main/java/ai/core/server/trace/maintenance/TraceArchiveService.java:49-56`），UAT 这三个 store 都是 PG；它的 `deleteArchivedTraces()` 调用的是 `spanStore.deleteByTraceIds()`（同文件 `:163-193`），**不会删除 Mongo 的 span**。
2. 切流时只有约 9,346 条 span 刚超过 30 天归档窗口（`design-trace-postgresql-migration.md` §11.1），其余 38 万+ 是切流前 30 天内的热数据；切流后每日归档任务不再触碰 Mongo，因此这批数据**从未被归档**。
3. 额外发现 72 个 orphan trace_id（`spans.trace_id` 有、`traces.trace_id` 无），共 **1,322 条 span / 502.7 MB**。它们不会出现在 trace 详情页，但仍是 Mongo 数据，删除前应一并转储。
4. 仓库内原先没有 UAT spans 归档的 manifest、SHA-256、索引清单或抽样恢复记录；只有"daily archive 成功"的文字描述，不能作为删除依据。**2026-11-15 已完成 16 分片归档（§10），manifest/checksum/抽样 restore 已通过；2026-11-20 决策为只保留 Blob 归档、不回填 PG。**

### 3.3 代码层 Mongo 引用清单

统计数据来自 2026-11-15 对 `core-ai-server/src/main` 和 `src/test` 的只读扫描。

| 类别 | 位置 / 数量 | 说明 |
|---|---|---|
| **MongoConfig / URI** | `ServerApp.java:329-331`；`sys.properties:27`；dev/UAT/prod 三份 ConfigMap 的 `SYS_MONGO_URI` | `mongo.uri(requiredProperty("sys.mongo.uri"))`；URI 同时是 gateway legacy key（见下） |
| **集合注册** | `ServerApp.java:319-431`：73 条 `mongo.collection(...)` + 5 条 `mongo.view(...)` | 注册了 78 个映射；三环境实际落盘 65/63/59 个集合 |
| **启动探测** | `ServerApp.java:177`；`StartupDependencyCheck.java:29,38,71-73` | 每次启动 `ping` Mongo；连不上直接 `Error`，pod 不 ready |
| **Schema migration** | `SchemaMigrationManager.java:27,29-63`；`WebFoundationModule.java:19-20`；103 个 `SchemaMigrationV*.java`（101 个注册，2 个未注册：`SchemaMigrationVProjectStatsIndexes`、`SchemaMigrationVSpanToolCallIdIndex`） | 每次启动读 `schema_versions`；所有版本已应用时只读不写 |
| **Store 绑定** | 37 个模块、66 个 `Mongo*Store`/`Mongo*Repository`/`MongoAsyncTaskPersistence` 绑定；仓库内共 73 个 `Mongo*.java` | 73 个类里另有 7 个不是绑定：`MongoSkillProvider`、`MongoAgentRunGateway`、`MongoTraceAggregateRow`、`MongoNativeAggregation`、`MongoNativeFilter`、`MongoTraceAnalyticsReader`、`MongoTraceRollupReader` |
| **迁移服务** | 29 个 `*MigrationService` | pg 模式下仍被绑定；启动时按 marker 判断，已完成则只读 marker，不扫 Mongo |
| **Mongo repository / persistence** | `MongoSessionAttachmentRefRepository`、`MongoGeminiFileRepository`、`MongoProjectAttributionRepository`、`MongoProjectTargetScanRepository`、`MongoTracePayloadRepository`、`MongoAsyncTaskPersistence` | 与 Store 一起删除 |
| **Dataset Mongo 实现** | `MongoDatasetMetaStore`、`MongoDatasetRecordStore`、`MongoNativeDatasetRecordStore`、`MongoNativeAggregation`、`MongoNativeFilter`；`DatasetModule.java:76-85` | **独立直连路径**：`bindMongoNative()` 直接 `MongoClients.create(requiredProperty("sys.mongo.uri"))`，不经过 `MongoConfig`；P2 必须在该分支 fail-fast 或禁用，P3 B1 删除 |
| **Mongo-only reader** | `MongoTraceAnalyticsReader`、`MongoTraceRollupReader`、`MongoTraceAggregateRow` | 只被 `MongoTraceStore` 使用（`MongoTraceStore.java:309-336`） |
| **实体/视图注解** | **159 个文件** import `core.framework.mongo.{Collection,Field,Id,View,MongoEnumValue}` | 这是删除依赖的最大隐性成本：实体类本身仍用 Mongo 注解 |
| **Mongo 异常处理** | `PersonalAssistantService.java:110-117`（`MongoWriteException`）；`SandboxSnapshotSettingsService.java:111-114`（`MongoException` + `UncheckedSQLException`）；`MigrationErrors.java:17-20`（两者都处理） | `PersonalAssistantService` 在 pg 模式下未处理 PG 唯一键冲突，是潜在 bug（见 §6 R14） |
| **死代码 / Bson helper** | `AgentQueryHelper.java:21-127`、`WorkflowAgentOptionService.java:27-46`、`TraceServiceHelper.java:39-48` | 这些 Bson 方法已无调用方；删除 Store 后可一并删除 |
| **Gradle 依赖** | `build.gradle.kts:200`：`implementation("core.framework:core-ng-mongo:...")` | 传递引入 `mongodb-driver-sync`/`bson` |
| **本地/自建** | `docker-compose.local.yml:4-36,90`；`README.md:47,126`；`docs/cn/manual/index.md:100`；`docs/cn/design-server-architecture.md:412,466` | 本地 compose 仍启动 Mongo；文档把 Mongo 写成必需组件 |
| **测试** | **113 个测试文件** import 任一 Mongo 包；其中 **108 个** mock `MongoCollection`/`core.framework.mongo` | 包括 10 个 Mongo Store 测试、19 个迁移测试、79 个依赖 Mongo mock 的 wiring/服务测试；另有 `G1CopyTest` 等手工迁移测试 |

**37 个绑定模块**（按文件）：

`AgentQualityStoreModule`、`AgentComparisonStoreModule`、`ServiceApiModule`、`AgentRunStoreModule`、`AsyncToolTaskModule`、`ApiUserModule`、`BackgroundTaskStoreModule`、`AgentDefinitionStoreModule`、`AgentMemoryStoreModule`、`WorkflowStoreModule`、`ChannelStoreModule`、`AgentVersionStoreModule`、`FileStoreModule`、`CostAlertStoreModule`、`SpanStoreModule`、`TraceStoreModule`、`SmallCollectionStoreModule`、`DatasetModule`、`TraceModule`、`SkillStoreModule`、`NotificationStoreModule`、`SettingsModule`、`ToolRegistryStoreModule`、`PromptModule`、`GatewayStoreModule`、`SessionStoreModule`、`ProjectDataStoreModule`、`SessionShareModule`、`HubCallStoreModule`、`MediaJobStoreModule`、`UserStoreModule`、`TriggerModule`、`RuntimeGovernanceModule`、`ReplayStoreModule`、`AgentScheduleStoreModule`、`SandboxSnapshotStoreModule`、`SessionScheduleStoreModule`。

**29 个迁移服务**（其中 28 个在 pg 分支无条件绑定；`DatasetMigrationService` 只在 `SYS_DATASET_MIGRATION_ENABLED=true` 时绑定，三环境均为 false）：

`AgentDefinitionMigrationService`、`AsyncTaskMigrationService`、`AgentComparisonMigrationService`、`AgentVersionMigrationService`、`CostAlertMigrationService`、`DatasetMigrationService`、`FileRecordMigrationService`、`MediaJobMigrationService`、`HubCallMigrationService`、`AgentMemoryMigrationService`、`AgentMemoryExperimentConfigMigrationService`、`AgentMemoryExperimentRunMigrationService`、`NotificationMigrationService`、`ReplayMigrationService`、`AgentRunMigrationService`、`RuntimeSampleMigrationService`、`SandboxSnapshotMigrationService`、`AgentScheduleMigrationService`、`SessionScheduleMigrationService`、`ChatMessageMigrationService`、`ChatSessionMigrationService`、`SmallCollectionMigrationService`、`BackgroundTaskMigrationService`、`AnalyticsDailyStatsMigrationService`、`SpanMigrationService`、`TraceDailyStatsMigrationService`、`TraceMigrationService`、`TracePayloadMigrationService`、`WorkflowMigrationService`。

**`schema_versions` 的唯一运行时使用点**：`SchemaMigrationManager`（读已应用版本、写新版本）。全仓没有其他 `SchemaVersion` 查询/写入；`app.flyway_schema_history` 是 PG 侧的 schema 账本，两者不需要同步。稳态下 `schema_versions` 只读不写；只有新增 `SchemaMigrationV*` 时才会插入一行。

### 3.4 运行时实际 Mongo 流量（证据）

虽然代码里仍有 66 个 Mongo Store/Repository/Persistence 绑定，但 pg 模式下真正被实例化的 Mongo 路径很少。2026-11-15 的运行时证据：

| 路径 | 是否访问 Mongo | 证据 |
|---|---|---|
| 业务读写（session/chat/agent/trace/dataset...） | **否**，全部走 PG store | 各 `*StoreModule` 在 `sys.store.mode=pg` 时 bind `Pg*Store`；E2E 与审计已通过 |
| `SchemaMigrationManager.migrate()` | **是**：读 `schema_versions`；版本已存在时只读 | `SchemaMigrationManager.java:32-35`；`schema_versions` 122/119/114 条 |
| `StartupDependencyCheck` | **是**：启动时 `ping` Mongo | `StartupDependencyCheck.java:38,71-73`；`$currentOp` 有 4 条 core-ai 连接 |
| 29 个 `*MigrationService` | **否**（marker 已存在时只读 PG marker） | 例：`AgentRunMigrationService.java:32-49` 先查 `app.g2_migration_markers`；dev/UAT/prod markers 36/35/36，`migration_progress` 0 行 |
| `TraceArchiveService` / `TraceArchivingJob` | **否**，走 PG `TraceStore`/`SpanStore` | `TraceArchiveService.java:49-56,163-193`；`TraceArchivingTask.java:52-56` 的 "MongoDB" 是过期注释 |
| `FileStorageMigrationJob` | **否**，`FileRecordStore` 在 PG 模式下 `legacyInlineOnly` 直接 `1 = 0` | `FileStorageMigrationJob.java:45-50`；`PgFileRecordStore.java:106` |
| `DatasetMigrationService` | **否**，`SYS_DATASET_MIGRATION_ENABLED=false` | dev/UAT/prod 部署 env 均为 `false` |
| `TracePayloadStore` | **否**，PG 模式下走 `PgTracePayloadRepository` | `TraceStoreModule.java:46` |
| `MongoNativeDatasetRecordStore` | **否**，三环境 `SYS_DATASET_STORE=postgresql` | 部署 env |
| `mongoku` / `mongodb_exporter` / snapscheduler | **是**，但它们是运维组件，不是 core-ai 应用 | `azure/uat/kube/resource/ops/05-mongoku.yml`；`helmfiles/prometheus/*.yaml`；`05/06-snapscheduler.yml` |

**其他隐藏路径排查**：

- **定时任务**：全仓 `rg -l "MongoCollection"` 的清单里没有 `*Job.java`；`TraceArchivingJob`、`StaleRunCleanupJob`、`TraceDailyMaintenanceJob`、`FileStorageMigrationJob`、`AgentMemoryConsolidationJob`、`ProjectAttributionJob` 等都通过 store 访问，pg 模式下 store 是 PG。
- **健康检查**：`/health-check` 是 HTTP 探针，不查 Mongo；唯一的 Mongo 探测是启动时的 `StartupDependencyCheck`。
- **日志**：`SYS_LOG_APPENDER=log-kafka-bootstrap.*`，日志走 Kafka/ES，不写 Mongo；Kibana 只用于观察，不是数据路径。
- **手工脚本**：`G1CopyTest`、`mongoku`、`mongodb_exporter`、snapscheduler 不是应用运行时；`G1CopyTest` 只能在显式设置 `G1_COPY=1` 时运行，P3 随测试删除。

**结论**：pg 模式下 core-ai 的 Mongo 流量只有"启动 ping + 读 `schema_versions` + 4 条空闲连接"。这意味着 **P2 运行时解耦的代码改动很小**，但也意味着 `schema_versions` 是最后一个需要处理的写路径。

补充证据：把 `SchemaMigrationManager` 里 **101 个已注册** migration 的 `version()` 与三环境 `schema_versions` 逐一比对，全部存在；未注册的两个类（`SchemaMigrationVProjectStatsIndexes` 的 `20260813007`、`SchemaMigrationVSpanToolCallIdIndex` 的 `20260903001`）不在 manager 中，不会执行。因此稳态启动对 `schema_versions` 只读不写。三环境实际有 122/119/114 条记录，比 101 多出的 13–21 条是历史已删除/重命名/手工记录的旧版本；旧镜像回滚只依赖它自己的版本列表，不影响当前代码。

### 3.5 共享集群：为什么不能下线整个 Mongo

三个 Mongo 集群都不是 core-ai 独占：

| 环境 | database 数 | 除 core-ai 外的 database（示例） | 仍在连接的 FBR 服务（`$currentOp` 采样） |
|---|---:|---|---|
| dev | 33 | `local`、`crawler`、`menu-analysis`、`notification`、`product`、`seo-integration`、`square-integration`、`web-ordering-site`、`influencer-outreach` 等 | `square-integration-service`、`deliverect-integration-service`、`product-service`、`tenant-service`、`marketing-service`、`notification-service`、`gbp-integration-service`、`payment-gateway-service`、`menu-agent-service` 等 |
| UAT | 36 | `local`、`test`、`influencer-outreach`、`maps-rank-tracking`、`gbp-integration`、`seo-integration`、`square-integration`、`square-loyalty-integration`、`social_media` 等 | 同上，另有 `influencer-outreach`（PyMongo）、`maps-keyword-capture-*`（Node）、`operation-assistant-service` |
| prod | 24 | `local`、`loyalty`、`seo-integration`、`square-integration`、`square-loyalty-integration`、`notification`、`gbp-integration`、`product`、`tenant` 等 | `deliverect-integration-service`、`square-integration-service`、`tenant-service`、`marketing-service`、`product-service`、`loyalty-service`、`notification-service`、`gbp-integration-service`、`configuration-service`、`payment-gateway-service`、`web-ordering-site`、`menu-analysis-service` 等 |

证据：`db.adminCommand({listDatabases:1})`、`$currentOp` 的 `clientMetadata.application.name` 分组（2026-11-15），以及 env 仓库中 `SYS_MONGO_URI`/`MONGODB_URI` 的引用（`12-menu-agent-service.yml:49`、`47-influencer-outreach-config.yml:16`、`56-social-media.yml:7`、datauat/prod 的 `kafka-connect.yml`）。

**结论**：

- 可以下线的是 **`core-ai` database + core-ai 应用的访问路径**。
- 不能删除 StatefulSet、Service、PVC、快照、mongoku、exporter；这些是共享基础设施。
- 任何集群级动作（开认证、改 NetworkPolicy、重启、缩容、重建）都要先通知所有 database 的 owner；本设计只做 database 级操作。
- 如果未来确实要下线整个集群，前置条件是：其余 24–36 个 database 全部迁走/归档、20+ 个服务全部切走、快照/备份保留方案完成、跨团队变更窗口批准。这是至少一个跨团队季度的项目，不能挂在 core-ai 下线里。

### 3.6 备份与归档现状

| 项 | dev | UAT | prod |
|---|---|---|---|
| 卷快照 | `mongodb-daily` 14 份 + `mongodb-every-four-hour` 12 份 | 同左 | 同左 |
| 快照粒度 | 整卷（所有 database 一起），**不能按 database 恢复** | 同左 | 同左 |
| 逻辑 dump | 无 | 无全量 | 755,204,096 B，`D:\core-ai\.core-ai\backups\prod-core-ai-20261114-1636.gz` |
| dump SHA-256 | — | — | `C47667C52542E50479586B018675183A189C71E5502AFFE4BA849C8CE0339BAC` |
| dump 持久化 | — | — | **仅本机一份**；prod pod `/tmp` 已无该文件（`ls /tmp/*.gz` 为空） |
| restore 校验 | — | — | 2026-11-14 已 restore 到 `restore_check`：58 集合 / 71,789 文档，随后 drop |
| trace 归档 | 无 | `traces-archive/YYYY-MM/YYYY-MM-DD`（Azure Blob，30 天保留）；仅覆盖切流前已过期的 trace | 同左，但 prod spans 已全量进 PG，不需要额外归档 |

**关键问题**：

1. prod 的 755 MB dump 是唯一全量副本，放在开发机磁盘上；必须尽快上传到私有 Azure Blob（带 sha256 manifest），否则本机故障 = 无回滚源。
2. 卷快照不能作为 core-ai 的恢复手段：恢复整卷会覆盖共享集群里其他 database 的数据。core-ai 的恢复只能走逻辑 dump + 临时 Mongo/namespace。
3. UAT 的 daily trace 归档只覆盖"已过期 trace"；是否有额外人工归档到 Blob，仓库里没有 manifest/checksum/restore 记录。P1 必须先审计 Blob；没有证据就按"38 万条热 span 未归档"处理，不能把"daily archive 成功"当作全量归档证明。

### 3.7 现状关键发现

| 编号 | 发现 | 影响 |
|---|---|---|
| F1 | Mongo 集群是共享的，core-ai 只占 74.4%/98.0%/38.6% 磁盘、4 条连接 | 下线范围必须缩到 `core-ai` database，集群级下线不可行 |
| F2 | 业务数据已迁 PG；Mongo 只剩回滚副本、`schema_versions`、UAT spans、`test_*` | 数据层面已具备下线条件，缺口集中在 UAT spans 与备份 |
| F3 | UAT 394,122（estimated）/ 394,315（exact）条 span / 152.6 GB 在归档前未完整归档；2026-11-15 已完成 16 分片归档（§10） | 归档前是最大数据风险；现在剩余风险是抽样 restore 非全量、Blob 生命周期未锁定 |
| F4 | `sys.mongo.uri` 同时是 gateway legacy key；15 条 provider secret 中可能有依赖它的 | 删 URI 前必须逐条验证；否则相关 provider key 无法解密 |
| F5 | 159 个文件仍 import Mongo 注解；66 个 Store 绑定、29 个迁移服务、103 个 schema migration、113 个测试文件 | 代码全量删除约 26–37 人日，远大于"删 Store" |
| F6 | `PersonalAssistantService` 只捕获 `MongoWriteException`，pg 模式下并发 fork 会抛 PG 唯一键异常 | 潜在 500；删 Mongo 前必须修 |
| F7 | 三环境版本不一致：dev 2.0.239/V38，UAT/prod 2.0.234/V37 | 下线前必须统一 release，否则代码/表结构基线不一致 |
| F8 | dev/UAT 的 `mongodb-external` 是公网 LB，且 Mongo 无认证 | 独立安全风险；下线 core-ai 不会自动消除，需要单独收敛 |
| F9 | **env 仓库与线上漂移**：`fbr-env-project` 的 dev/UAT Deployment 镜像 tag 仍是 `2.0.214`，线上实际是 `2.0.239`/`2.0.234` | 直接按文档修改 env 仓库并 apply 会把服务静默降级；P1.5/P2 必须先回写对齐 |
| F10 | dev/UAT 清单在 `D:\fbr-env-project`，prod 在独立仓库 `D:\fbr-prod-env-project` | 执行团队容易在错误仓库找 prod；本文路径省略了仓库前缀 |

## 4. 分阶段计划

### 4.0 阶段总览

| 阶段 | 目标 | 建议窗口 | 预计工作量 | 退出标志 |
|---|---|---|---:|---|
| **P0 观察与冻结** | 证明 PG 是稳定唯一事实源 | 2026-11-15 → 2026-12-14（30 天） | 1–2 人日 | 30 天无回滚、无 P0/P1、指标达标 |
| **P1 最终校验与归档** | 把"可删除"变成"有证据可删除" | 2026-11-17 → 2026-12-11（可与 P0 并行） | 8–11 人日 + 归档运行 2–4h | 三环境 dump/manifest/restore 通过；UAT spans 归档通过；gateway key 预检通过 |
| **P2 运行时解耦** | core-ai 在 FBR 环境不再连接 Mongo | 2026-12-15 → 2027-01-08 | 7–10 人日 + 每环境 7 天 soak | `core-ai` 连接数 0 持续 7 天；Mongo 被 NetworkPolicy 阻断时应用正常 |
| **P3 代码与依赖清除** | 删除全部 Mongo 代码、注解、测试、依赖 | 2027-01-11 → 2027-02-19 | 26–37 人日 | 代码扫描 0；构建无 Mongo driver；E2E 通过；14 天 soak |
| **P4 数据归档与删除** | 删除 `core-ai` database | P3 prod + 30 天（预计 2027-03-22 → 2027-04-16） | 4–5 人日 + dump 运行 | 三环境 `core-ai` DB 不存在；7 天无恢复请求（30 天观察在 P6） |
| **P5 基础设施与成本** | 清理 core-ai 专属配置，核算成本 | 2027-04-19 → 2027-04-30 | 2–3 人日 | env 仓库无 core-ai Mongo 配置；成本备忘签收 |
| **P6 监控与验收** | 30 天观察 + 最终审计 | 2027-05-03 → 2027-06-04 | 2–3 人日 | 最终审计 PASS + 签收 |

> 时间线假设：P3 采用"全量代码删除"路径（D2 = 删除自建 Mongo 支持）。如果 D2 选择"保留自建 Mongo、仅 FBR 下线"，P3 可缩到 1–2 周，P4 可提前到 2027-02 中旬，整体缩短约 6 周。
>
> **2026-11-15 状态更新：P2–P6 全部 Deferred。** 上表保留为未来计划；当前只执行 §10 的 UAT 热 span 归档。P0 观察期延长，新的 P2 最早日期在归档验收后重新确认。

### 4.1 P0 观察与冻结

**进入条件**

- prod G1–G5 切流完成（2026-11-14 19:20 UTC），审计 PASS。
- 三环境 `SYS_STORE_MODE=pg`、`SYS_DATASET_STORE=postgresql`。
- 本文评审通过，P0 的监控口径和责任人确认。

**动作**

1. **冻结**：观察期内不改 store 模式、不回退 Mongo、不新增 Mongo 业务写入；**禁止新增 `SchemaMigrationV*`**（否则启动会写 `schema_versions`）；只允许前进式修复。由于 Mongo 是共享集群且未启用认证，**无法做 database 级只读**；冻结靠"不部署新的写路径 + 每日 `$currentOp`/opcounters 检查 + P2 的 NetworkPolicy 兜底"实现，而不是数据库层的 read-only 开关。
2. **基线**：记录切流前 30 天的 5xx、P95、P0/P1、核心 API 成功率，作为 §2.3.2 的对比基线。
3. **每日检查**（建议脚本化，输出到 `docs/validation/mongo-decommission/`）：
   - 三环境 `kubectl get deploy core-ai-server` 的 image、`SYS_STORE_MODE`、`SYS_TRACE_SPAN_MIGRATION`。
   - `psql`：`app.g2_migration_markers` 条数、`app.migration_progress` 行数、关键表 count。
   - `mongosh`：`db.getSiblingDB("core-ai")` 的 `schema_versions` count；`$currentOp` 中 core-ai 连接数；`db.stats()` 的 `dataSize/storageSize`。
   - Kibana：`service: core-ai-server AND (MongoTimeoutException OR MongoSocketException OR MongoWriteException)` 的 ERROR 数。
   - 数据一致性：跑一次只读对账（count + `_id` 差集），记录新增 GAP。
4. **确认隐藏路径**：逐个核对 §3.4 清单；对每个 `*MigrationService` 确认 marker 存在；对 `FileStorageMigrationJob`、`TraceArchiveService`、`DatasetMigrationService` 确认不会读 Mongo。
5. **准备 P1**：申请 Azure Blob 私有容器、临时 Mongo/namespace、`mongodump`/`mongorestore` 版本；确认 UAT 有足够临时空间。

**退出条件**

- 连续 30 天满足 §2.3.2 全部门槛。
- 无回滚、无 P0/P1、无新增数据 GAP。
- 每日检查记录完整，异常都有解释。
- 在观察期第 28–30 天再做一次"封口对账"（count + `_id` 差集 + 关键抽样），以最后一次结果作为 P0 退出的最终依据。
- 三环境镜像/Flyway 差异已记录并安排修复（F7/F9）。

**回滚**

- P0 不改任何东西，无需回滚。若观察期内出现严重 PG 问题，**存储回滚到 Mongo 只能在 T0 后很短的窗口内使用**（Mongo 停在 T0，切回会丢失 T0 之后的 PG 写入）；超过窗口应以向前修复为主。P0 计时重置。

### 4.2 P1 最终校验与归档

**进入条件**

- P0 已开始（P1 可与 P0 并行，不等待 30 天）。
- 已拿到 Blob 容器、临时 Mongo 资源和变更窗口。

**动作**

#### P1.1 三环境逐集合对账

- 以 `ServerApp.registerMongo()` 的 **73 个 collection** 为基线；`2026-11-14-migration-completeness-audit.md` §4 的 66 组是 V38 之前的旧基线，必须补上 6 个 `agent_quality_*` / `agent_publication_records` 集合（Mongo 三环境均 0 文档）以及 dev 的 V38 PG 表。重新跑：
  - Mongo `countDocuments({})` vs PG `count(*)`。
  - 对差异集合做 `_id` 级差集（Mongo 有、PG 无；PG 有、Mongo 无）。
  - 对高价值集合（`users`、`agents`、`chat_messages`、`traces`、`spans`）抽样 1%（最少 20、最多 1,000）做 canonical JSON hash 对比。
- 判定：
  - 追加型集合：PG ≥ Mongo（切流后新增）。
  - 冻结型集合：PG == Mongo（允许已知 GC 差异）。
  - 新增 GAP 必须逐条解释并补捞，否则不得进入 P4。

#### P1.2 UAT spans 独立归档

> **2026-11-15 已完成（§10）**：16 分片 / 394,315 docs / 52.36 GiB 已上传 Azure Blob，manifest/checksum/抽样 restore 已通过。**2026-11-20 决策：只保留该 Blob 归档，不回填 PostgreSQL**；P1.2 关闭，未来恢复 P1.2 时直接复用该归档，不要重新 dump。

- **先审计 Blob，不要假设**：列出 `traces-archive/` 前缀下的对象、manifest、checksum 和抽样恢复记录。如果已有覆盖 394,122 条 span / 19,773 个 trace_id 的完整归档（含 checksum 和 restore 证据），可以直接复用并只做抽样复核；如果没有，按"未归档"处理，执行下面的 dump。
- 目标：把 UAT `core-ai` 的 `spans`（394,122 条 / 152.56 GB）以及 `traces`、`trace_payload_blobs` 完整落到 Azure Blob，形成可恢复归档。
- 推荐方式：`mongodump --db=core-ai --gzip --archive=<file>` 全库 dump；如果空间/时间不允许，至少 `--collection=spans` + `--collection=traces` + `--collection=trace_payload_blobs` 三个集合。
- 归档位置：私有容器，前缀 `mongo-decommission/uat/2026-12/`；不要放在公开 artifact 容器。
- **对共享集群的保护**：UAT Mongo 只有 4Gi 内存 / 1GB WiredTiger cache，且承载 36 个 database；`mongodump` 必须走 secondary 或 hidden member（`--readPreference=secondary`）、`--numParallelCollections=1`、低峰窗口执行，并在期间监控 `rs.printSecondaryReplicationInfo()`、内存水位和 IOPS。不要把 152GB 直接写到 pod 本地盘；使用临时 PVC 或流式上传 Blob。
- Manifest 必须包含：
  - 环境、日期、operator、`mongodump` 版本、源 URI（脱敏）。
  - 每个归档文件的 SHA-256、字节数、gzip 后大小。
  - 集合列表、每集合 docs / dataSize / storageSize、索引列表（`db.collection.getIndexes()`）。
  - `spans` 的 `min(_id)`/`max(_id)`、distinct `trace_id` 数（19,773）、orphan trace_id 数（72）/ orphan span 数（1,322）。
- 抽样恢复：
  - 在临时 Mongo（独立 namespace 或独立 pod）执行 `mongorestore --gzip --archive=... --nsFrom='core-ai.spans' --nsTo='restore_check.spans'`。
  - 随机抽 1,000 条 span、10 条 trace，按 `_id` 排序后做 canonical JSON hash，与源库对比。
  - 如果全量恢复空间不够，至少做"manifest count + 1,000 条抽样 + 索引清单"；全量恢复作为可选加分项。
- 通过标准：manifest count 与实际一致；SHA-256 一致；抽样 hash 100% 一致；归档可被 `mongorestore --dryRun` 读取。

#### P1.3 prod / dev dump 持久化

- prod：把本机 `D:\core-ai\.core-ai\backups\prod-core-ai-20261114-1636.gz`（755,204,096 B，SHA-256 `C476...39BAC`）上传到私有 Blob；再做一次 `mongorestore` 到临时 DB，核对 dump 内的集合/文档数与 manifest。
- dev：数据量小（4.73 GB），做一次全库 dump；确认 `test_*` 也在 dump 中（便于审计）。
- 所有 dump 都要有 manifest + SHA-256；不要只留一个文件名。

#### P1.4 Gateway secret 预检与重新加密

- 对 dev/UAT/prod 的 `app.gateway_provider` 中 `apiKeyEncrypted` 逐条验证：
  - 先用当前 `SYS_GATEWAY_SECRET_KEY` 解密；当前 `sys.properties` 默认是 `change-me`，ConfigMap 未覆盖，但 Secret 是否覆盖需在 P1 确认；
  - 失败则用 legacy key（`sys.mongo.uri`）解密；
  - 记录每条 provider 用的是哪把 key，不记录明文。
- 目标状态：所有 secret 都能用**显式的新 key** 解密；推荐：
  - 在 Secret 中设置强随机 `SYS_GATEWAY_SECRET_KEY`；
  - 用一次性管理接口/脚本把 15 条 provider secret 重新 `protect()`；
  - 验证每个 provider 的 `test connection` 或一次真实模型调用；
  - 删除对 `sys.mongo.uri` 的 legacy 依赖。
- 如果无法在 P1 完成重新加密，则必须在 P2 保留 legacy key，并把该 Secret 标记为临时；P4 删除 DB 前再次尝试移除。
- **属性命名约束**：core-ng 的环境变量映射只把 `.` 转 `_`、转大写，不会在驼峰处插下划线（例如 `sys.sandbox.terminal.ticketSecret` → `SYS_SANDBOX_TERMINAL_TICKETSECRET`）。因此新属性必须用全小写点分 `sys.gateway.legacy.secret` → `SYS_GATEWAY_LEGACY_SECRET`；`sys.gateway.legacySecret` 会映射成 `SYS_GATEWAY_LEGACYSECRET`，而且未在 `sys.properties` 声明的 key 不会读取环境变量。P2 必须在 `sys.properties` 里显式声明 `sys.gateway.legacy.secret=`（空值），并让 `SettingsModule` 无条件读取它，否则 `PropertyValidator` 会因"声明但未读取"启动失败。

#### P1.5 镜像与 schema 基线统一

- 把 dev/UAT/prod 统一到同一个 release（建议 2.0.240 或下一个 patch），确保 UAT/prod 执行 Flyway V38。
- 验证三环境 `app.flyway_schema_history` 最大版本一致；`sys.store.mode=pg` 一致。
- **先对齐 env 仓库与线上**：`fbr-env-project` 的 dev/UAT Deployment 目前写的是 `2.0.214`，线上实际是 `2.0.239`/`2.0.234`；直接 apply 会静默降级。必须先把 image tag、`JAVA_OPTS`、memory limit、env/secret 引用回写对齐，并用 `kubectl diff` 确认。未对齐不得进入 P2。
- 这项是 P2 的前置，不是 Mongo 数据动作。

**退出条件**

- 三环境对账报告 PASS；新增 GAP 已解释/补捞。
- UAT spans 归档 + manifest + 抽样恢复通过；prod/dev dump 已上传 Blob 并校验。
- 15 条 gateway secret 全部可用主 key 解密（或已保留 legacy secret 并有移除计划）。
- 三环境 release/Flyway 基线一致。

**回滚**

- P1 只做只读查询和新增 dump，不删除任何东西；失败就重做，不影响线上。
- 如果 dump 上传失败，保留本机文件并重试；不得进入 P4。

### 4.3 P2 运行时解耦

**进入条件**

- P0 退出（30 天观察达标）。
- P1 退出（归档/备份/gateway key/镜像基线）。
- D2（是否保留自建 Mongo）已决策；D5（gateway legacy key）已决策。
- P2 的 PR 必须**同时**包含 `registerMongo()` 条件化、`SchemaMigrationManager`/`StartupDependencyCheck` 条件化、以及 28 个 `*MigrationService` 解绑；只做前几项会在启动时因缺少 `MongoCollection` bean 崩溃（R18）。
- 变更评审通过，回滚 runbook 已演练。

**动作（release A，小改动、可回滚）**

1. **条件化 `registerMongo()`**：只在"确实需要 Mongo"时配置 `MongoConfig`，例如：
   - `sys.store.mode=mongo`；
   - 或 `sys.dataset.store` 为 `mongo`/`mongo-native`；
   - 或 `sys.trace.store.mode=mongo`、`sys.trace.span.store.mode=mongo`、`sys.runtime.store.mode=mongo`。
   FBR 三环境全部为 `pg`/`postgresql`/auto→pg，因此不会创建 `Mongo` bean。
   注意 `DatasetModule.bindMongoNative()` 是独立直连（`MongoClients.create(sys.mongo.uri)`），不经过 `MongoConfig`；该分支必须在没有 URI 时 fail-fast，并在 P3 B1 删除。
2. **条件化 `SchemaMigrationManager`**：只在 Mongo 模式下绑定和 `onStartup`；pg 模式不再读 `schema_versions`。
3. **条件化 `StartupDependencyCheck`**：Mongo 探测改为可选；pg 模式只探测 Redis（并新增 PG 探测，见下）。`ServerApp.verifyStartupDependencies()` 不能在 Mongo 关闭时调用 `bean(Mongo.class)`——core-ng 会直接抛 `can not find bean`；改为按模式条件获取，或把 `Mongo` 参数改为可选/null-safe。
4. **解绑 28 个 `*MigrationService`**：在 PG 分支移除 `bind(*MigrationService.class)` 与 `onStartup(...)`（类保留到 P3 B2 删除）。这 28 个不含 `DatasetMigrationService`（它只在 `SYS_DATASET_MIGRATION_ENABLED=true` 时绑定，三环境均为 false）。这些类都 `@Inject MongoCollection`；如果只条件化 `registerMongo()` 而不解绑，core-ng 会在 `bind()` 时急切解析并因缺少 `MongoCollection` bean 启动失败。解绑前确认三环境 markers（dev 36 / UAT 35 / prod 36）齐全，否则未完成回填的环境会失去迁移能力。
5. **替换 URI 的 legacy key 用途**：`SettingsModule` 改为 `property("sys.gateway.legacy.secret")`；`sys.mongo.uri` 不再被 `requiredProperty`。注意属性名必须是全小写点分（见 §4.2 P1.4 的 core-ng 映射规则），并在 `sys.properties` 中声明空值。
6. **保留 `sys.mongo.uri` 声明但无条件读取**：P2 期间仍在 `sys.properties` 保留 `sys.mongo.uri=`，并在 `ServerApp`/`SettingsModule` 无条件 `property("sys.mongo.uri")` 读取一次（即使 pg 模式不使用），否则 `PropertyValidator` 会因"声明但未读取"启动失败。FBR ConfigMap 可以删除 `SYS_MONGO_URI`（属性为空值即可）；P3 B4 删除 Mongo 代码时再移除该 key。
7. **新增 PG 启动探测**：`StartupDependencyCheck` 增加 `SELECT 1`，避免"Mongo 不再探测后，PG 不可用却启动成功"。
8. **加 NetworkPolicy（建议 dev 先行）**：在 `dev-ai`/`uat-ai`/`prod-ai` 拒绝到 Mongo namespace 27017 的 egress。若 CNI 不生效，退化为"删除 URI + 代码审计 + 日志监控"。
9. **发布顺序**：dev → 观察 7 天 → UAT → 观察 7 天 → prod → 观察 7 天。
10. **验证**：
   - 用 §7.2 的 `$currentOp` 聚合确认 core-ai 连接数 0。
   - `db.getSiblingDB("core-ai").schema_versions.countDocuments({})` 不变。
   - 应用启动日志出现 "mongo disabled"（新增日志），无 Mongo 异常。
   - 把 Mongo Service 临时指向一个不存在的 IP（或在 dev 用 NetworkPolicy 拒绝），应用仍能启动并完成 E2E。
   - 全量 E2E（§7.4）。

**退出条件**

- 三环境各连续 7 天：core-ai 连接数 0、无 Mongo ERROR、E2E 通过、P95/5xx 达标。
- 28 个 `*MigrationService` 已不在 PG 分支绑定；启动不再依赖 `MongoCollection` bean。
- 在 Mongo 被阻断的情况下，应用能正常启动和完成核心 E2E。
- `schema_versions` 文档数不变；没有新的 Mongo 写入。
- 回滚演练通过（见下）。

**回滚**

- **应用版本回滚**：部署 release A-1（仍含 `registerMongo`/`SchemaMigrationManager`），恢复 `SYS_MONGO_URI` + legacy secret 只为让旧代码能启动；`SYS_STORE_MODE=pg` 保持不变，业务数据仍读 PG。
- 预计 <30 分钟；Mongo 连接会恢复，但 Mongo 数据停在 T0，**不要**通过删除 `SYS_STORE_MODE` 把业务切回 Mongo——那会丢失 T0 之后的全部 PG 写入。
- 如果确实需要存储回滚（PG→Mongo），只能在 T0 后很短的窗口内、并由产品/业务书面接受增量丢失；P2 开始后不应再使用。
- 回滚后 P0 计时重置，重新观察 30 天。

### 4.4 P3 代码与依赖清除

**进入条件**

- P2 退出；三环境已连续 7–14 天零 Mongo 连接。
- D2 决策为"删除全部 Mongo 代码"；若选择保留自建 Mongo，则跳过本阶段或只做部分清理。
- P3 的 PR 拆分、测试计划、回滚镜像已准备。

**动作（release B，建议拆 4 个 PR）**

#### PR B1：删除 Mongo Store / Repository / Persistence

- 删除 66 个 `Mongo*Store`/`Mongo*Repository`/`MongoAsyncTaskPersistence` 类。
- 修改 37 个 Store 模块：去掉 Mongo 分支，只保留 PG 分支；删除不再使用的 import 和 `sys.store.mode` 判断（保留必要的 pg 断言）。
- 删除 `MongoNativeDatasetRecordStore`、`MongoNativeAggregation`、`MongoNativeFilter`、`MongoDatasetMetaStore`、`MongoDatasetRecordStore`。
- 删除 `MongoTraceAnalyticsReader`、`MongoTraceRollupReader`、`MongoTraceAggregateRow`。
- 重命名两个"名字带 Mongo、实际用 Store"的类：`MongoSkillProvider` → `ScopedSkillProvider`，`MongoAgentRunGateway` → `StoreAgentRunGateway`。它们注入的是 `SkillStore`/`AgentRunStore`（pg 模式即 PG），不是 `MongoCollection`；不改名会让 `rg -i mongo` 的人工复核和后续维护误判。
- 修复 `PersonalAssistantService`：用 store 中立的重复键判断（参考 `MigrationErrors` 的 `UncheckedSQLException` 分支），不要只捕获 `MongoWriteException`。
- `MigrationErrors` 删除 Mongo 分支，只保留 PG `23505`。
- `SandboxSnapshotSettingsService` 删除 `MongoException` 分支。
- 删除死代码：`AgentQueryHelper` 的 Bson 方法、`WorkflowAgentOptionService.filter`、`TraceServiceHelper.exists/spanSummaryProjection`。

#### PR B2：删除迁移服务与 schema migration

- 删除 29 个 `*MigrationService`。
- 删除 `SchemaMigrationManager`、`SchemaMigration`、103 个 `SchemaMigrationV*`、`SchemaVersion`。
- 删除 `PagedBackfill`（如果只被迁移服务使用）及其测试。
- 删除各 Store 模块里的 `onStartup(migration...)` 调用。
- 保留 `app.g2_migration_markers` / `app.migration_progress` 表作为历史审计（不影响运行），或在后续 Flyway 迁移中删除；本文建议保留，避免"删表"引入新的回滚面。

#### PR B3：删除 Mongo 注解与依赖

- 对 159 个文件做 codemod：
  - 删除 `import core.framework.mongo.{Collection,Field,Id,View,MongoEnumValue}`；
  - 删除 `@Collection(...)`、`@View(...)`、`@Field(...)`、`@Id`、`@MongoEnumValue(...)`；
  - 保留 `@NotNull` 等 core-ng 通用校验注解。
- 注意：`@Field` 的 name 是 snake_case，而 PG JSONB 用 camelCase 字段名。按现有实现 `JsonUtil` 按 Java 字段名序列化，删除注解理论上不改变输出；但这是代码阅读结论，不是保证。B3 必须先对关键实体做 `JsonUtil.toJson()` 前后快照对比，并扫描 159 个类是否含 `org.bson.*` 字段或自定义序列化；确认后再批量删除。
- 删除 `build.gradle.kts:200` 的 `core-ng-mongo` 依赖。
- 验证 `./gradlew :core-ai-server:dependencies --configuration runtimeClasspath` 不再出现 `mongodb-driver-*`/`bson`。
- 更新 113 个测试（其中 108 个 mock `MongoCollection`/`core.framework.mongo`）：删除 Mongo Store/迁移/schema migration 测试；把服务测试的 `MongoCollection` mock 改为 PG store mock；保留覆盖 PG 路径的测试；单独处理 `G1CopyTest` 等手工迁移测试。

#### PR B4：本地开发 / 自建 / 文档

- `sys.properties` 默认改为 `sys.store.mode=pg`、`sys.dataset.store=postgresql`、`sys.trace.span.migration=skip`；`sys.db.*` 变为本地默认必需。
- `docker-compose.local.yml` 用 PostgreSQL 替换 Mongo（或保留一个可选 `mongo` profile，取决于 D2）。
- 更新 `README.md`、`README.zh-CN.md`、`docs/cn/manual/index.md`、`docs/cn/design-server-architecture.md`、`docs/en/design-server-architecture.md`，删除"必须 MongoDB"的描述，补 PG 初始化步骤。
- 更新 `docs/cn/design-mongo-native-postgresql-migration.md` 的状态为"已完成，Mongo 已下线"。
- 发布 release notes，明确 breaking change：自建用户如果仍用 Mongo，需要先迁 PG（或停留在旧版本）。

**退出条件**

- `rg -n "core\.framework\.mongo|com\.mongodb|org\.bson" core-ai-server/src/main` 为 0。
- `rg -n "core\.framework\.mongo|com\.mongodb|org\.bson" core-ai-server/src/test` 为 0。
- `rg "core-ng-mongo|mongodb-driver|org\.bson" core-ai-server` 为 0。
- `rg -i "mongo" core-ai-server/src/main core-ai-server/src/test` 人工复核：只剩历史注释/测试数据名，不能把 "mongo disabled" 日志误判为失败。
- `./gradlew build` 通过；全量 E2E 通过。
- 三环境部署 release B，连续 14 天无 Mongo 相关错误、无 P0/P1。
- 回滚镜像 release A（仍支持 Mongo）仍保存在 registry。

**回滚**

- **应用版本回滚**：部署 release A（运行时解耦、仍支持 Mongo），恢复 URI/legacy secret 只为让旧代码能启动；业务仍读 PG。
- 预计 <1 小时；不需要、也不应该把业务切回 Mongo——Mongo 停在 T0，切回会丢失 T0 之后的 PG 增量。
- 若 release B 已删除注解导致无法回滚到 release A？不会：release A 是独立镜像，不依赖当前源码；只要 registry 保留即可。
- 回滚后 P3 的 14 天 soak 重置。

### 4.5 P4 数据归档与删除

**进入条件**

- P3 退出，且 prod 部署 release B 后满 **30 天**（给足回滚窗口）。
- P1 的 dump 已上传 Blob 并通过 restore 校验；P4 最终 dump 的 Blob 空间、临时 Mongo 和窗口已就绪。
- 法务/合规确认保留期（D7）。
- 变更窗口：每环境至少 2 小时；dev → UAT → prod，间隔 ≥7 天。

**动作**

1. **最终 dump**（删除前 24h 内）：
   - `mongodump --db=core-ai --gzip --archive=<env>-core-ai-final-YYYYMMDD.gz`。
   - 走 secondary/hidden member、`--readPreference=secondary`、`--numParallelCollections=1`、低峰窗口；监控复制延迟/内存/IOPS，避免冲击共享集群（同 P1.2）。
   - 生成 manifest + SHA-256；上传私有 Blob；不要覆盖 P1 的 dump（保留两个时间点）。
   - 在临时 Mongo 做 restore：核对集合数、文档数、`schema_versions`、`spans`（UAT）。
2. **删除前检查**：
   - `$currentOp` 中 core-ai 连接数 0；
   - 连续 14 天无 core-ai Mongo 写入；
   - 应用 release B 的代码扫描 0；
   - 备份任务/快照任务不在同一时间窗。
3. **drop database**：
   - `db.getSiblingDB("core-ai").dropDatabase()`；
   - 记录命令、时间、operator、前后 `listDatabases` 输出。
4. **删除后验证**：
   - `db.adminCommand({listDatabases:1})` 不含 `core-ai`；
   - `db.getSiblingDB("core-ai").getCollectionNames()` 返回空；
   - `mongodump --db=core-ai` 报 database not found 或输出 0 文档；
   - 应用 E2E 正常。
5. **顺序**：dev → UAT → prod；每环境删除后观察 7 天再下一个。
6. **保留**：
   - 逻辑 dump：prod 365 天、UAT 180 天、dev 30 天（建议值，待 D7 确认）。
   - 卷快照：保留现有 14+12 策略；core-ai 数据会在 14 天后从快照轮转中消失，逻辑 dump 是长期唯一副本。

**退出条件**

- 三环境 `core-ai` database 均不存在。
- 删除后 7 天无恢复请求、无数据丢失报告（30 天观察放在 P6）。
- 最终 dump 仍在保留期内，manifest/checksum 可查。

**回滚**

- **删除前**：可随时放弃，不影响线上。
- **删除后**：只能从逻辑 dump 恢复到临时 Mongo/namespace，预计 4–12 小时（UAT 112 GB 可能更久）；不支持"配置切回 Mongo"式回滚。
- 这是本方案的**物理删除边界**；存储回滚边界更早（T0+7 天，见 §5.2 B0）。

### 4.6 P5 基础设施与成本

**进入条件**

- P4 退出；三环境 DB 已删除（30 天观察在 P6）。
- 成本/容量核算口径确认。

**动作**

1. **env 仓库清理**：
   - 删除 core-ai ConfigMap 的 `SYS_MONGO_URI`（P2 已删，确认无残留）。
   - 删除 `SYS_TRACE_SPAN_*` 等只为 Mongo 迁移存在的注释/开关（保留必要的 pg 开关）。
   - 如果 dev/UAT 的 `mongodb-external` 没有其他消费者，评估关闭公网 LB（需安全/DBA 确认；不在 core-ai 代码范围）。
   - 不要删除共享的 `01-mongodb.yml`、`05/06-snapscheduler.yml`、`05-mongoku.yml`、Prometheus `mongodbInstances`。
2. **监控清理**：
   - 删除 core-ai 专属的 Mongo 连接/DB 告警；
   - 保留集群级 Mongo 告警（其他服务仍用）；
   - 新增 "core-ai DB 不应存在" 的断言（防止旧镜像重连后重建空 DB）。
3. **成本核算**（见下表）：
   - 记录 core-ai 删除前后的 `db.stats()`、PVC 使用量、快照数量。
   - 输出成本备忘：哪些成本真正下降、哪些只是"数据占用下降但 provisioned 不变"。

**成本结论（重要）**

| 环境 | provisioned | 删除前 core-ai 占用 | 删除后集群占用 | 直接成本变化 |
|---|---:|---:|---:|---|
| dev | 3 × 20Gi = 60Gi | 4.73 GB | ~1.63 GB | **PV 不变，账单不变** |
| UAT | 3 × 150Gi = 450Gi | 112.83 GB | ~2.33 GB | **PV 不变，账单不变**；释放 112 GB 数据占用/余量 |
| prod | 3 × 50Gi = 150Gi | 2.52 GB | ~3.99 GB | **PV 不变，账单不变** |
| 合计 | **660Gi** | 120.08 GB | ~7.95 GB | 稳态直接成本 ≈ 0 |

- 卷快照、3 个 Mongo pod、LB、mongoku、exporter 都继续存在；core-ai 不单独拥有它们。
- 表中的"删除后集群占用"是逻辑数据大小，不含 `local.oplog.rs` 和 WiredTiger 块碎片；实际磁盘释放要等快照轮转/compact 或重建集群才会体现。
- 真正的成本回收需要**重建共享集群**：例如 UAT 3×20Gi、prod 3×10Gi、dev 3×5Gi，合计 105Gi，理论上可释放 ~555Gi provisioned。但这会影响所有 database，需单独立项、单独窗口，**不属于本次下线**。
- 如果管理层要求"下线必须降本"，应在 P5 之前决定是否启动"共享 Mongo 集群收敛"项目；否则本方案的收益主要是风险消除、依赖减少和 112 GB UAT 余量。

**退出条件**

- env 仓库无 core-ai Mongo 专属配置；监控已更新；成本备忘签收。
- 共享集群的其他服务未受影响（抽 2–3 个服务做连接/读写验证）。

**回滚**

- env 仓库改动可 git revert；监控改动可回滚；无数据影响。

### 4.7 P6 监控与验收

**进入条件**

- P5 退出；从最后一次 `dropDatabase` 起进入 30 天观察。

**动作**

1. 30 天观察：无 core-ai Mongo 告警、无恢复请求、无数据丢失报告、无 E2E 回归。
2. 最终审计：按 §7.5 生成 `docs/validation/2026-XX-mongo-decommission-audit.md`。
3. 证据归档：dump manifest、SHA-256、restore 日志、`listDatabases` 前后输出、代码扫描结果、E2E 报告、回滚演练记录。
4. 签收：backend owner、DBA/数据平台、SRE、QA、安全/合规。

**退出条件**

- 最终审计 PASS；所有签字完成；文档状态改为"已上线"。

**回滚**

- 30 天后不再提供常规回滚；只能走灾难恢复（从 dump 恢复），并需要新的事故流程。

## 5. 回滚点与不可逆边界

### 5.1 回滚点

| 阶段 | 可回滚到 | 回滚动作 | 数据影响 | 预计耗时 |
|---|---|---|---|---:|
| P0 | 无变化 | 无需回滚 | 无 | — |
| P1 | 无变化（只新增 dump） | 删除错误 dump，重做 | 无 | 按 dump 大小 |
| P2 | release A-1（仍 `SYS_STORE_MODE=pg`，读 PG） | 部署 A-1；恢复 URI/legacy secret 只为让旧代码启动 | **应用版本回滚，不改数据源**；存储回滚会丢失 T0 后 PG 增量 | <30 min |
| P3 | release A（仍读 PG） | 部署 A；恢复 URI/legacy secret 只为启动 | 应用版本回滚；Mongo 数据停在 T0 | <1 h |
| P4（drop 前） | release B + PG（Mongo 仍是 T0 快照） | 放弃删除，保持现状 | 无；不要切回 Mongo | — |
| P4（drop 后） | 只能从逻辑 dump 恢复 | 新建临时 Mongo/namespace；`mongorestore`；改连接串 | 只能恢复到 dump 时点；dump 之后的 PG 数据不受影响 | 4–12 h（UAT 112 GB 可能更久） |
| P5 | env 仓库上一 commit | git revert + 重新 apply | 无数据影响 | <30 min |
| P6 | 无常规回滚 | 灾难恢复流程 | 依赖 dump 保留期 | 小时级到天级 |

### 5.2 不可逆边界

| 边界 | 触发点 | 之后还能做什么 | 不能做什么 |
|---|---|---|---|
| **B0 存储回滚边界** | T0 之后 PG 持续写入；超过可接受窗口（建议 7 天） | 应用版本回滚到 A-1/A（仍读 PG）；向前修复 | 不能无损切回 Mongo；切回会丢失 T0 之后的 PG 增量 |
| **B1 数据边界** | P4 `dropDatabase()` 成功 | 从逻辑 dump 恢复到临时 Mongo；从 Blob 读归档 | 不能把应用"切回 Mongo"继续用原数据；原 DB 已不存在 |
| **B2 归档边界** | dump 保留期到期（prod 365 天 / UAT 180 天 / dev 30 天，待 D7） | 无 | 不能再恢复任何 Mongo 数据 |
| **B3 代码边界** | registry 清理掉最后一个 Mongo-capable 镜像（release A） | 用当前代码 + 新写一个恢复工具 | 不能一键部署旧镜像回滚 |
| **B4 凭证边界** | 删除 `SYS_MONGO_URI` / legacy secret / 旧 service account | 重新申请凭证 | 旧配置无法直接复用 |

> **重要区分**：P2/P3 的"回滚"默认指**应用版本回滚**——部署旧镜像，但 `SYS_STORE_MODE=pg` 不变，业务仍读 PG。**存储回滚**（删掉 `SYS_STORE_MODE`、把业务切回 Mongo）从 T0 起就有时效性：Mongo 停在 T0，PG 之后的新数据不会自动回流。超过 7 天后，存储回滚应视为不可接受，只剩"从 dump 重建 Mongo"的灾难恢复路径。P4 的 `dropDatabase` 是**物理删除边界**，不是第一个数据边界。

**结论**：P2/P3 是"应用版本可回滚"；存储回滚在 T0+7 天后已不可接受。P4 的 `dropDatabase` 之后，只能从 dump 恢复到临时 Mongo。

### 5.3 如何证明"删除后不可回滚"

在 P4 删除后，把以下证据写入最终审计：

1. **数据库不存在**：
   ```js
   db.adminCommand({listDatabases: 1}).databases.map(d => d.name)
   // 不包含 "core-ai"
   db.getSiblingDB("core-ai").getCollectionNames()
   // []
   ```
2. **dump 为空 / database 不存在**：
   ```bash
   mongodump --db=core-ai --quiet --archive=/tmp/empty.gz
   # database 不存在时 mongodump 报错或输出 0 documents；二者都记录
   ```
3. **应用不再连接**：
   ```js
   db.getSiblingDB("admin").aggregate([
     {$currentOp: {allUsers: true, idleConnections: true}},
     {$match: {"clientMetadata.application.name": "core-ai-server"}},
     {$count: "n"}
   ])
   // n = 0
   ```
4. **代码不再引用**：
   ```bash
   rg -n "core\.framework\.mongo|com\.mongodb|org\.bson" core-ai-server/src/main core-ai-server/src/test
   rg "core-ng-mongo|mongodb-driver|org\.bson" core-ai-server build.gradle.kts
   # 上述包/依赖引用均为 0
   rg -i "mongo" core-ai-server/src/main core-ai-server/src/test
   # 人工复核：只剩历史注释/测试数据名
   ```
5. **唯一恢复路径是 dump**：记录 dump 的 Blob 路径、SHA-256、restore 演练结果，并声明"常规回滚不可用，恢复需走灾难恢复流程"。

> 注意：MongoDB 的 database 是惰性创建的；`dropDatabase()` 后如果旧镜像/旧脚本再次写入，可能重新创建一个空 `core-ai`。因此 P5 要加"core-ai 不应存在"的监控断言，发现重建立即告警。

## 6. 风险清单

| 编号 | 风险 | 等级 | 证据 | 缓解措施 | Owner |
|---|---|---|---|---|---|
| R1 | **UAT spans 归档**（已缓解）：2026-11-15 已导出 16 分片 / 394,315 docs / 52.36 GiB；剩余风险是只做了抽样 restore（分片 0 全量 + 分片 f 部分）、Blob 未设 immutability | 中 / 低 | §10；manifest/checksum；`spans` collStats；72 orphan trace_id / 1,322 span | 保留 manifest/checksum；需要时按分片 restore；给归档前缀加 retention/immutability；如发现新写入，重跑受影响分片 | 数据平台 + Backend |
| R2 | **Gateway legacy key 丢失**：`sys.mongo.uri` 是 gateway secret 的 legacy 解密 key；15 条 provider secret 中可能有依赖它的 | **高 / 中** | `SettingsModule.java:39-40`；`GatewaySecretProtector.java:33-36,58-66`；dev/UAT/prod `apiKeyEncrypted` 4/8/3 | P1 逐条预检；用显式新 key 重新加密；或保留 `SYS_GATEWAY_LEGACY_SECRET` 直到 P4 | Backend + Security |
| R3 | **隐藏读写路径**：`SchemaMigrationManager`、29 个迁移服务、启动 ping、定时任务、手工脚本 | 中 / 中 | §3.4 清单；`AgentRunMigrationService.java:32-49`；`StartupDependencyCheck.java:38` | P2 条件化 + NetworkPolicy 阻断 + 7 天 soak；每日 `$currentOp`/日志检查 | Backend + SRE |
| R4 | **`schema_versions` 处理不当**：删除 manager 后旧镜像回滚需要它；或误以为 PG 需要它 | 中 / 低 | `SchemaMigrationManager.java:27-63`；`SchemaVersion.java:13-24`；Flyway `app.flyway_schema_history` | P2 只条件化、不删除；P3 删除；P4 随 DB dump；不建 PG 替代表 | Backend |
| R5 | **配置遗漏/自建破坏**：删除 `sys.mongo.uri` 后本地 compose、README、自建用户启动失败 | 高 / 中 | `sys.properties:27,56`；`docker-compose.local.yml:4-36,90`；`README.md:47,126` | P3 的 B4 专门处理；release notes 明确 breaking change；D2 决策是否保留 Mongo profile | Backend + Docs |
| R6 | **共享集群误操作**：删 StatefulSet/Service/PVC、开认证、改 NetworkPolicy 影响 20+ 服务 | 高 / 低 | §3.5；`01-mongodb.yml`；`$currentOp` 多服务 | 只做 database 级操作；变更单列明影响面；DBA + 各服务 owner 会签 | SRE + DBA |
| R7 | **代码回滚失败**：release B 删除注解/依赖后，旧镜像不可用或 registry 已清理 | 中 / 低 | `build.gradle.kts:200`；159 个注解文件 | 保留 release A 镜像 ≥1 年；记录 digest；P4 前做一次回滚演练 | Backend + SRE |
| R8 | **测试/CI 大范围破坏**：113 个测试文件、66 个 Store 绑定、103 个 schema migration | 中 / 高 | §3.3 | PR 分 4 批；每批编译+测试；先删测试再删实现；保留 PG 覆盖 | Backend + QA |
| R9 | **镜像/Flyway 漂移**：dev 2.0.239/V38，UAT/prod 2.0.234/V37 | 中 / 高 | `kubectl get deploy`；`app.flyway_schema_history` | P1 统一 release；P2 前确认 V38 已在 UAT/prod | SRE + Backend |
| R10 | **Mongo 无认证 + 公网 LB**：dev/UAT `mongodb-external` 暴露；任何能连上的人可读所有 DB | **高 / 中**（独立于下线） | `01-mongodb.yml` 无 `--auth`；dev 52.254.112.240、UAT 20.57.86.90 | 单独立安全 ticket；限制 LB 到办公/VPN；评估启用 keyfile/auth（影响所有服务，需协调） | Security + DBA |
| R11 | **prod dump 单点**：755 MB 只在开发机；pod `/tmp` 已无 | **高 / 中** | §3.6；`ls /tmp/*.gz` 为空；本地 SHA-256 | P1 立即上传私有 Blob + 第二副本；restore 校验；记录 manifest | DBA + Backend |
| R12 | **迁移服务重跑**：PG marker 丢失/新环境时，迁移服务会重新扫 Mongo | 中 / 低 | `AgentRunMigrationService.java:32-49`；markers 36/35/36 | P3 删除迁移服务；在此之前把 marker 表纳入 PG 备份；P4 前确认 marker 存在 | Backend + DBA |
| R13 | **保留期/合规**：删除过早或 dump 保留不足 | 中 / 低 | 用户要求 ≥30 天；旧设计建议 90 天/1 年 | D7 决策；法务/合规签字；删除 ticket 附 retention | Product + Legal |
| R14 | **PersonalAssistant 并发 bug**：pg 模式下只捕获 `MongoWriteException`，PG 唯一键冲突会 500 | 中 / 中 | `PersonalAssistantService.java:110-117`；`PgAgentDefinitionStore` 无该异常 | P3 B1 修复；P2 前可在 pg 环境做并发 fork 测试复现 | Backend |
| R15 | **UAT 归档容量/时长**：152.6 GB BSON，临时空间/上传时间可能超窗 | 中 / 中 | `spans` collStats；UAT PVC 150Gi，已用 115.7GB | 提前演练；用专用 temp PVC/Blob 直传；分片上传；预留 2–4h | DBA + SRE |
| R16 | **env 仓库降级**：dev/UAT YAML 的 image tag 是 2.0.214，线上是 2.0.239/2.0.234；按 YAML apply 会回退 | **高 / 中** | `fbr-env-project/azure/dev/.../14-core-ai-server.yaml:43`、`uat/.../20-core-ai-server.yaml:43`；`kubectl get deploy` | P1.5 强制把 live state 回写 env 仓库并 review diff；发布前 `kubectl diff` | SRE |
| R17 | **dump 冲击共享集群**：UAT Mongo 仅 4Gi 内存/1GB cache，152.6GB 全速 dump 会挤爆 cache/IOPS，影响 30+ DB | **高 / 中** | UAT `01-mongodb.yml:37-53`；`listDatabases` 36 个 DB | 走 secondary/hidden member、`--numParallelCollections=1`、低峰窗口、监控复制延迟/内存；不要写 pod 本地盘 | DBA + SRE |
| R18 | **P2 启动崩溃**：只条件化 `registerMongo()` 但 28 个 `*MigrationService` 仍绑定并 `@Inject MongoCollection`，core-ng 急切解析会报缺 bean | **高 / 中** | `SpanMigrationService.java:37`；`SpanStoreModule.java:22`；`TraceStoreModule.java:43-47`；`AgentMemoryStoreModule.java:23-25` | P2 同一 PR 解绑 28 个迁移服务；启动 smoke；确认 markers 齐全 | Backend |

## 7. 验证与验收

### 7.1 代码验收

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 运行时无 Mongo 包引用 | `rg -n "core\.framework\.mongo|com\.mongodb|org\.bson" core-ai-server/src/main` | 0 条（P3 后） |
| 测试无 Mongo 包引用 | `rg -n "core\.framework\.mongo|com\.mongodb|org\.bson" core-ai-server/src/test` | 0 条（P3 后） |
| 无 Mongo 依赖 | `rg "core-ng-mongo|mongodb-driver|org\.bson" build.gradle.kts core-ai-server` | 0 条 |
| 运行时 classpath | `./gradlew :core-ai-server:dependencies --configuration runtimeClasspath` | 不含 `mongodb-driver-*`/`bson` |
| 构建 | `./gradlew build` | 通过 |
| 人工复核 | `rg -i "mongo" core-ai-server/src/main core-ai-server/src/test` | 逐条确认只剩历史注释/测试数据名；不能把 P2 新增的 "mongo disabled" 日志误判为 FAIL |

> 注意：`core-ng` 的 `@Field`/`@MongoEnumValue` 被删除后，`JsonUtil` 仍按 Java 字段名序列化；但这只是代码阅读结论，B3 必须先做快照对比测试（删除前后 `JsonUtil.toJson()` 对关键实体输出一致），并扫描 159 个类是否含 `org.bson.*` 字段或自定义序列化。确认后再批量删除注解。

### 7.2 运行时验收

| 检查 | 命令 / 位置 | 通过标准 |
|---|---|---|
| core-ai 连接数 | `db.getSiblingDB("admin").aggregate([{$currentOp:{allUsers:true,idleConnections:true}},{$match:{"clientMetadata.application.name":"core-ai-server"}},{$count:"n"}])` | 0，持续 7 天 |
| 连接数趋势 | Prometheus Mongo exporter / `$currentOp` 采样 | 集群总连接可保持 100+；core-ai 单独为 0 |
| 无 Mongo 错误 | Kibana：`service: core-ai-server AND (MongoTimeoutException OR MongoSocketException OR MongoWriteException)` | ERROR 0 条，持续 7 天 |
| `schema_versions` 冻结 | `db.getSiblingDB("core-ai").schema_versions.countDocuments({})` | 与 P1 记录一致 |
| Mongo 被阻断仍可用 | dev 先加 NetworkPolicy 拒绝 egress 27017 | 应用启动 + 核心 E2E 通过 |
| 启动日志 | `kubectl logs deploy/core-ai-server` | 出现 "mongo disabled"（P2 新增）；无 Mongo 连接日志 |
| 健康检查 | `/health-check` | 200；启动耗时不超过基线 +20% |

### 7.3 数据验收

| 检查 | 方法 | 通过标准 |
|---|---|---|
| 逐集合 count | Mongo `countDocuments({})` vs PG `count(*)` | 追加型 PG ≥ Mongo；冻结型 PG == Mongo（允许已知 GC） |
| `_id` 差集 | 按 `_id` 排序分页，双向差集 | 新增 GAP 0；已知 GAP 有解释 |
| 抽样内容 | 高价值集合 1%（min 20/max 1,000）canonical JSON hash | 100% 一致 |
| UAT spans 归档 | manifest count / SHA-256 / 抽样 restore | 394,122（estimated）/ 394,315（exact）；16 分片；19,773 distinct trace_id；72 orphan / 1,322 span 有记录；抽样 restore 41,363 docs 字段一致 |
| prod dump | restore 到 `restore_check` | 集合数/文档数与 manifest 一致 |
| gateway secret | 逐条 decrypt + provider test | 15 条全部可用主 key；无 legacy 依赖（或已保留并登记） |
| 删除后 | `listDatabases` / `getCollectionNames` | 不含 `core-ai`；集合列表为空 |

### 7.4 E2E 矩阵

每个阶段（至少 P2/P3/P4）在 dev、UAT、prod 各跑一遍；prod 可用只读 + 少量写入（测试账号）。

| 域 | 用例 |
|---|---|
| Auth | 登录/登出、session cookie、API key、子用户 delegation |
| Agents | 列表/搜索/创建/更新/发布/版本对比/个人助理 fork/记忆实验配置 |
| Sessions | 创建会话、发消息、历史、搜索、分享、附件、完成通知 |
| Files | 上传/下载/预签名 URL/artifact 列表/删除 |
| Gateway | provider 配置/test、模型调用、media job、成本记录 |
| Trace | ingest、trace 列表/详情、span 详情、analytics、archive job、`coreai-image://` 还原 |
| Dataset | dataset 列表/记录/查询/视图 |
| Memory | 记忆读写/检索/合并/实验排行 |
| Workflow | 定义/发布/运行/恢复/节点详情 |
| Notifications | For You、cost alert、session notice |
| Sandbox | snapshot、terminal、sandbox hub token |
| Hub | MCP/API tool catalog、hub call 审计 |

**通过标准**：无 5xx、无数据不一致、无 Mongo 异常；关键路径 P95 不高于基线 +10%。

### 7.5 最终审计与签收

新增 `docs/validation/2026-XX-mongo-decommission-audit.md`，内容至少包括：

1. 环境、镜像 digest、日期、operator。
2. 代码扫描结果（§7.1 全部命令 + 输出摘要）。
3. 运行时连接/日志证据（§7.2）。
4. 数据归档 manifest、SHA-256、restore 日志（§7.3）。
5. E2E 报告（§7.4）。
6. 回滚演练记录（P2/P3 各一次）。
7. `dropDatabase` 前后 `listDatabases` 输出。
8. 最终判定：PASS / FAIL；FAIL 必须列阻断项。
9. 签收：Backend owner、DBA/数据平台、SRE、QA、Security/Legal（按需）。

## 8. 时间线与工作量

### 8.1 工作量估算

| 阶段 | 工作 | 人日 |
|---|---|---:|
| P0 | 监控脚本、每日检查、基线记录 | 1–2 |
| P1 | 三环境对账 3–4；UAT spans dump/restore 2–3；prod/dev dump 1；gateway key 1–2；镜像基线 0.5 | 8–11 |
| P2 | 条件化 Mongo/配置改造 2–3；解绑 28 个迁移服务 1–2；测试/发布 2–3；三环境 soak 协调 2 | 7–10 |
| P3 | Store/Repository 删除 6–8；迁移/schema 删除 3–4；注解 codemod 4–6；异常/死代码 2–3；测试 6–8；文档/compose 2–3；回归 3–5 | **26–37** |
| P4 | 最终 dump/restore 2；drop 1；证据/审计 1 | 4–5 |
| P5 | env 清理、监控、成本备忘 | 2–3 |
| P6 | 30 天观察、最终审计、签收 | 2–3 |
| **合计** | | **50–71 人日** |

> 这是"全量代码删除"路径。若 D2 选择保留自建 Mongo（仅 FBR 运行时解耦），P3 可降到 6–10 人日，总工作量约 **30–44 人日**。

### 8.2 建议窗口（保守）

| 阶段 | 日期 | 说明 |
|---|---|---|
| P0 | 2026-11-15 → 2026-12-14 | 30 天观察；覆盖月末/年末，变更少，适合观察 |
| P1 | 2026-11-17 → 2026-12-11 | 与 P0 并行；UAT 归档要提前预约临时空间 |
| P2 | 2026-12-15 → 2027-01-08 | 三环境各 7 天 soak；避免 12-24/12-31 发布 |
| P3 | 2027-01-11 → 2027-02-19 | 6 周；跨春节（2027-02-06），prod 发布安排在节后 |
| P4 | 2027-03-22 → 2027-04-16 | P3 prod 满 30 天；dev→UAT→prod 间隔 ≥7 天 |
| P5 | 2027-04-19 → 2027-04-30 | 成本核算/监控清理 |
| P6 | 2027-05-03 → 2027-06-04 | 30 天观察 + 审计 |

### 8.3 最早可行窗口（激进）

如果满足以下全部条件，可压缩约 6 周：

- D2 选择"保留自建 Mongo"（P3 缩到 1–2 周）。
- P1 在 2026-12-05 前完成 UAT 归档。
- P2 在 2027-01-05 前完成 prod（dev/UAT/prod 各 7 天，串行 21 天）。
- 组织接受"P3 后 14 天即删除 Mongo"（而不是 30 天）。

最早时间线：

| 阶段 | 日期 |
|---|---|
| P0 | 2026-11-15 → 2026-12-14 |
| P1 | 2026-11-17 → 2026-12-05 |
| P2 | 2026-12-15 → 2027-01-05 |
| P3 | 2027-01-06 → 2027-02-02 |
| P4 | 2027-02-16 → 2027-03-09 |
| P5 | 2027-03-10 → 2027-03-16 |
| P6 | 2027-03-17 → 2027-04-16 |

> 不建议再压缩 P0/P1：30 天观察和 UAT 归档是防数据丢失的核心 gate。

### 8.4 责任划分

| 角色 | 职责 |
|---|---|
| Backend owner | P2/P3 代码改造、Store/迁移/注解清理、`PersonalAssistantService` 修复、单测/E2E |
| DBA / 数据平台 | P1/P4 dump、restore、manifest、`dropDatabase`、快照/保留期 |
| SRE / Infra | env 仓库、ConfigMap/Secret、NetworkPolicy、发布/回滚、监控、成本 |
| QA | E2E 矩阵、回归、验收报告 |
| Security | gateway key 轮换、Mongo 无认证/公网 LB 风险、Secret 管理 |
| Product / Legal | D2（自建支持）、D7（保留期）、UAT spans 丢失接受度 |
| On-call | 观察期值班、回滚执行、事故记录 |

## 9. 文档治理

### 9.1 决策记录（ADR）

| 编号 | 决策 | 状态 | 理由 |
|---|---|---|---|
| D1 | 下线范围 = `core-ai` database + core-ai 访问路径，不含共享集群 | **建议接受** | 集群有 24–36 个 database、20+ 服务在用；删集群会打断其他业务 |
| D2 | 是否删除全部 Mongo 代码（含自建 Mongo 支持） | **待决策** | 删除可消除长期双实现成本，但破坏自建/本地 compose；保留则 P3 缩小 |
| D3 | UAT spans 用全库/全集合 `mongodump` 作为归档，不另写导出工具 | **建议接受** | 一次 dump 覆盖 spans/traces/payloads/schema_versions；可用 `mongorestore` 抽样验证 |
| D4 | `schema_versions` 不建 PG 替代表；Flyway 已接管；随 DB 删除 | **建议接受** | 没有运行时消费者；旧镜像回滚前保持原样 |
| D5 | `sys.mongo.uri` 不再作为 gateway legacy key；改用显式 `sys.gateway.legacy.secret` / `SYS_GATEWAY_LEGACY_SECRET`，或重新加密 | **建议接受** | 连接串当密钥是隐式耦合；轮换/删除 URI 会破坏 provider。注意 core-ng 属性名必须全小写点分 |
| D6 | 不重建共享 Mongo 集群、不缩 PVC | **建议接受（本期）** | 重建影响所有 database；如要降本，另立项目 |
| D7 | dump 保留期：prod 365 天 / UAT 180 天 / dev 30 天 | **待决策** | 需法务/合规确认；用户要求 ≥30 天 |
| D8 | P2 先做"条件化 Mongo + 解绑迁移服务"，P3 再做"全量删除" | **建议接受** | 先拿到零连接的可回滚里程碑，降低一次性大改风险 |
| D9 | 观察期 30 天，不缩短 | **建议接受** | prod 切流 2026-11-14；30 天覆盖月末/月初业务高峰 |
| D10 | dev 先行验证 NetworkPolicy/阻断，再推广 UAT/prod | **建议接受** | 成本低、可回滚；能提前暴露隐藏路径 |
| D11 | **Mongo 下线延后（Deferred / Waiting）**；先完成 UAT 热 span 归档；P2–P4 暂不启动；P0 观察期延长 | **已决定（2026-11-15）** | 用户决定先保留 Mongo 一段时间，降低一次性风险；热 span 归档是当前唯一动作 |

### 9.2 开放问题

| 编号 | 问题 | 需要谁决策 | 建议 |
|---|---|---|---|
| Q1 | 共享 Mongo 集群的 owner 是谁？drop `core-ai` DB 需要谁批准/窗口？ | SRE/DBA | 在 P4 前拿到书面变更单，列明不影响其他 DB |
| Q2 | dev/UAT 的 `mongodb-external` 公网 LB 是否有外部消费者？没有就关闭 | Security/DBA | 先做连接来源审计，再决定关闭；不要与 core-ai 下线捆绑 |
| Q3 | UAT 38 万条热 span 已归档（§10）；是否允许丢失不再是阻断，归档保留期/immutability 仍需确认 | Product/合规 | 建议保留归档并设置 retention；Mongo 数据暂不删 |
| Q4 | 是否启动"共享 Mongo 集群收敛"以降本？ | 管理层/SRE | 本期不做；如要做，单独立项，预估可释放 ~555Gi provisioned |
| Q5 | 自建用户如何从 Mongo 迁到 PG？是否需要提供迁移工具/文档？ | Product | 若 D2 删除 Mongo，必须提供至少"导出/导入"指南；否则保留旧版本 |
| Q6 | `SYS_GATEWAY_SECRET_KEY` 是否要从 `change-me` 轮换为强随机值？ | Security/Backend | 建议在 P1 一并做；需要重新加密 15 条 secret 并验证 |
| Q7 | dump/归档保留期与加密要求？ | Legal/Security | 建议 AES-256 + 私有容器 + 访问审计；prod 365 天 |
| Q8 | 是否需要保留 `schema_versions` 作为审计证据？ | 审计/合规 | 建议随全库 dump 保留；不需要单独 PG 表 |
| Q9 | UAT/prod 何时升级到 2.0.239/V38？ | SRE | P1 前完成；否则 P3 的代码基线不一致 |
| Q10 | 如果 P4 后发现数据丢失，恢复 SLA 是多少？ | 业务/SRE | 建议定义 RTO 8h / RPO = dump 时点；UAT 可放宽到 24h |

### 9.3 变更历史

| 日期 | 版本 | 变更 | 作者 |
|---|---|---|---|
| 2026-11-15 | v0.1 | 初稿：只读调研、现状盘点、P0–P6 方案、风险与验收 | core-ai |
| 2026-11-15 | v0.2 | 按 AI 评审修订：补齐 6 个 quality gate 集合、UAT spans 归档审计、dev spans 口径、env 仓库漂移、gateway legacy secret 属性命名、存储回滚 vs 版本回滚、P2 解绑迁移服务、时间线/容量/验收口径 | core-ai |
| 2026-11-15 | v0.3 | 终审修订：P2 解绑 28 个迁移服务、`sys.mongo.uri` 保留声明并无条件读取、30 天观察统一到 P6；更新评审记录 | core-ai |
| 2026-11-15 | v0.4 | 状态改为 **Deferred / Waiting**；P0 延长；新增 §10 UAT 热 span 归档执行记录（16 分片 / 394,315 docs / 52.36 GiB / Azure Blob / manifest+checksum+抽样 restore；Mongo 数据未删） | core-ai |

### 9.4 Review 记录

| 日期 | 评审人/模型 | 结论 | 处理 |
|---|---|---|---|
| 2026-11-15 | gemini-4-hydrogen（AI 评审，非用户批准） | 初审：2 个 blocker、9 个 high/medium（集合漏项、legacy secret 属性映射、P2 迁移服务绑定、rollback 语义、时间线、计数口径等） | 已按意见修订；见 v0.2 变更 |
| 2026-11-15 | gemini-4-hydrogen（AI 评审，非用户批准） | 复审：原 11 条中 8 条 resolved、3 条 partially；剩余 blocker 为 P2 迁移服务绑定、`sys.mongo.uri` PropertyValidator、P4/P5 30 天观察冲突 | 已修订：P2 增加解绑 28 个迁移服务、P2 保留 `sys.mongo.uri` 并无条件读取、30 天观察移到 P6 |
| 2026-11-15 | gemini-4-hydrogen（AI 评审，非用户批准） | 终审：上述 3 条全部 resolved；无新增 blocker/high | 文档定为 v0.3；关键决策仍需用户确认（D2/D7 等） |

## 10. UAT 热 span 归档（2026-11-15 执行）

> 本章是 2026-11-15 用户决定"Mongo 下线延后、先归档 UAT 热 span"后的实际执行记录。
> 只操作 UAT Mongo 和 Azure Blob；**不删除 Mongo 数据、不碰 prod、不改业务代码**。

### 10.1 背景与目标

- UAT `core-ai.spans` 有 **394,122（`estimatedDocumentCount`）/ 394,315（按 `_id` 分段精确计数）** 条文档、152.56 GB BSON；其中约 38.5 万条是切流前 30 天内的热数据，不在既有 `TraceArchiveService` 的归档范围。
- 切流后 `TraceArchiveService` 的 `TraceStore`/`SpanStore` 都是 PG，**无法再归档或删除 Mongo span**；继续等下去不会自动补齐。
- 目标：一次性把 UAT `core-ai.spans`（含 72 个 orphan `trace_id` / 1,322 条 orphan span）导出为 BSON gzip 分片，落到 Azure Blob；生成 manifest；抽样 restore 验证；**不删除 Mongo 数据**。

### 10.2 目标存储

| 项 | 值 |
|---|---|
| 存储账户 | `fbrdevbostorage`（`FBRDev` resource group，eastus2） |
| 容器 | `mongo-archive`（2026-11-15 创建，private，Hot） |
| 前缀 | `uat/core-ai/spans/2026-11-15/` |
| 对象 | `spans-0.gz` … `spans-f.gz` + 同名 `.sha256`；`manifest.json` + `manifest.json.sha256`；`orphan-trace-ids.json`；`spans-indexes.json`；`source-stats.json`；`verification.txt`；`shard-files.tsv`；`shard-counts.csv`；`logs/{dump,gzip,restore,restore-f}.log` |
| 访问方式 | 7 天 user delegation SAS，只保存在临时 upload pod 的 Secret `mongo-archive-sas`；任务结束删除 |
| 加密 | Azure Storage SSE at rest；容器无 public access |

> 没有选择本地临时盘：归档总量约 52 GB，开发机 D 盘只有 32.7 GB 可用。使用 UAT `uat` namespace 的临时 **200Gi Azure Files premium PVC**（`mongo-span-archive`）作为 staging，最终对象全部在 Blob；PVC/pod/Secret 在任务结束后删除。

### 10.3 分片与断点续传

- 按 `_id` 的 UUID 首字符分成 **16 个互不重叠的字符串范围**：`0` … `f`；每个范围 `_id >= lo` 且 `< hi`，最后一段 `< "g"`。
- 每段一个 `queryFile`，`mongodump` 参数：
  - `--uri` 指向 `fbr-uat` 副本集，`--readPreference=secondary`；
  - `--collection=spans --queryFile=... --gzip --archive=... --numParallelCollections=1`；
  - 先写 `spans-X.gz.part`，成功后 `mv` 为 `spans-X.gz`，再写 `.sha256`；
  - 重跑时如果 `spans-X.gz` + `.sha256` 都存在就跳过，实现断点续传。
- 16 段并行度 = 1（顺序执行），避免对共享 UAT Mongo 造成额外压力；每段约 2.4–2.5 万条、3.0–3.4 GB gzip。
- 预计耗时：**约 2.5–3 小时**；实测 2026-11-15T03:27:49Z → 05:28:51Z，共 **2 小时 1 分**（每段 8–10 分钟；读取 secondary，约 30–50 docs/s）。

| 分片 | `_id` 范围 | 文档数 | gzip 字节 | SHA-256 |
|---|---|---|---:|---|
| spans-0.gz | `[0,1)` | 24,699 | 3,355,659,859 | `0a7a200a77b7bddf06c916ddfd3267d33ce8713a3d775f3c51038fcdc345f1ec` |
| spans-1.gz | `[1,2)` | 24,760 | 3,478,148,295 | `b4a06e0333618a4d42aa3c01bd2a2b3492a5c962942beb72a97b4793e6a3c3ad` |
| spans-2.gz | `[2,3)` | 24,527 | 3,434,761,921 | `3842c517d8d4bfd1acdc73ee842a19bb49305905fe3761c3553a15aece96d52f` |
| spans-3.gz | `[3,4)` | 24,689 | 3,504,383,621 | `591ac406eda29da26b076d2987b6e2c4df6d02d6e0bdcd42d024937c7303294b` |
| spans-4.gz | `[4,5)` | 24,521 | 3,618,233,741 | `551c9a2afc8b6bccb991f69c04d896088d5ebbd6102e13eef87f2f30f4f1d773` |
| spans-5.gz | `[5,6)` | 24,607 | 3,544,840,422 | `351604060c9d6d55023ffb382fff8cf117bfacae0d134756841a120bea6326f8` |
| spans-6.gz | `[6,7)` | 24,365 | 3,423,907,390 | `cf94ae9132210d0deaa7d06a12f95c9e39595e01a8c2699e5d151a2c4c1b37d0` |
| spans-7.gz | `[7,8)` | 24,609 | 3,342,898,834 | `98ca1dcebd2e7d93f7021923859109db39465d5e3103c5d06f351cdf4718575c` |
| spans-8.gz | `[8,9)` | 24,693 | 3,517,986,498 | `51f48e925f4aba22671a64465c7fb43c8fc4843afa529f5f89af42137aec40f7` |
| spans-9.gz | `[9,a)` | 24,766 | 3,551,320,543 | `8f0b7b34fdf2e41fc12394de936a0cb016dceadc8d5e45356036b8e9dbac7792` |
| spans-a.gz | `[a,b)` | 24,486 | 3,540,269,546 | `76a695f62a21c666cdb853d1b4ca06ed4751a89d83c436772f89a5835100ca19` |
| spans-b.gz | `[b,c)` | 24,915 | 3,565,562,786 | `0b57b8ea1de6da2f815f397261eba87d78fe163e772c935ba0583b28db678ddb` |
| spans-c.gz | `[c,d)` | 24,733 | 3,734,781,055 | `ed20b53a9cc24b94c2e92841bb5b892761df0807b70c7d7e7ec32fbc8357f89b` |
| spans-d.gz | `[d,e)` | 24,642 | 3,508,058,965 | `abed39025beafe57f3c161be18fd0e2c11ade0548783c29969b8fddc5285845f` |
| spans-e.gz | `[e,f)` | 24,641 | 3,433,854,842 | `431f568e65d531f43017820b021088a423d2c81d400fd18ad00c34ac5965b1e5` |
| spans-f.gz | `[f,g)` | 24,662 | 3,662,526,829 | `3778f6d021d7a2d08858b49806b6ecb79185aa7f0068a1d366483983c4ba75d4` |
| **合计** | | **394,315** | **56,217,195,147（52.36 GiB）** | |

### 10.4 Manifest 规范

`manifest.json` 至少包含：

- `environment` / `source`：集群、namespace、database、collection、副本集 URI（无凭证）。
- `archive`：创建/完成时间、`mongodump` 版本、格式（mongodump archive）、压缩（gzip）、Blob 路径、publicAccess=false。
- `sourceStats`：`documentsEstimated`、`documentsExact`、BSON/磁盘字节、时间范围（`created_at`/`started_at` 的 min/max）、索引清单。
- `orphans`：72 个 orphan `trace_id` 列表、orphan span 数 1,322。
- `shards`：每片的 `name`、`prefix`、`_id` 范围、文档数、gzip 字节、SHA-256、Blob 路径。
- `totals`：分片数、总文档数、总字节。
- `verification`：dry-run、抽样 restore、临时库已删除、Mongo 数据未删除。
- `notes`：point-in-time、不删除 Mongo、分片按 `_id` 覆盖、私有容器。

### 10.5 执行步骤

1. **只读 metadata**：`countDocuments` per prefix、`getIndexes()`、`created_at`/`started_at` 范围、orphan trace_id（`spans.distinct("trace_id")` 减 `traces.distinct("trace_id")`）。
2. **创建 staging**：`uat` namespace 的 `mongo-span-archive` PVC（Azure Files premium，200Gi），`mongo-span-dump` pod（`mongo:7.0.30`）和 `mongo-span-upload` pod（`mcr.microsoft.com/azure-cli`），共享 RWX PVC。
3. **分片 dump**：顺序跑 `run-dump.sh`，日志 `/archive/dump.log`；每片结束写 `.sha256`。
4. **上传**：`run-upload.sh` 把 `spans-*.gz` + `.sha256` 上传到 `mongo-archive/uat/core-ai/spans/2026-11-15/`；已上传的用 `uploaded-*` 标记跳过。
5. **生成 manifest**：`build-manifest.ps1` 汇总分片、索引、orphan、时间范围、校验结果；上传 `manifest.json`。
6. **验证**：
   - 对 16 个分片逐个 `mongorestore --dryRun`，确认 archive 可读、无 BSON 错误。
   - 抽样 restore 分片 0 和 f 到 `restore_check.spans`（primary `mongodb-1`），核对文档数、`trace_id`/`span_id`/`started_at`/`status` 字段；验证后 `dropDatabase()`。分片 f 的恢复中途遇到一次 transient broken pipe，已恢复 16,664 条，作为部分样本记录在 §10.7。
7. **清理**：删除 `restore_check`、临时 PVC、dump/upload pod、SAS Secret；保留 Blob 归档和 manifest。

### 10.6 验收标准

| 检查 | 通过标准 |
|---|---|
| 分片完整性 | 16 个 `.gz` + 16 个 `.sha256` 均在 Blob；manifest 列出全部 |
| 文档计数 | 分片文档数之和 = 精确源计数；每片与 prefix count 一致 |
| 校验和 | 每个 `.gz` 的本地 `sha256sum` 与 Blob 同名 `.sha256`、manifest 一致 |
| 可读性 | 16 个分片 `mongorestore --dryRun` 全部通过 |
| 抽样 restore | 分片 0/f 恢复到临时库的文档数与源一致；抽样字段非空且与源匹配 |
| 临时库 | `restore_check` 已 drop，`listDatabases` 不含它 |
| Mongo 数据 | `core-ai.spans` 文档数不变；没有 delete/drop 命令 |
| 环境边界 | 只访问 UAT Mongo/Blob；prod 未触碰 |

### 10.7 执行结果

- 执行时间：2026-11-15T03:27:49Z → 2026-11-15T05:28:51Z（dump 完成）；上传完成 05:33:57Z；校验/清理约 06:30Z。
- 分片数：16；gzip 总字节：56,217,195,147（52.36 GiB）；总文档数：**394,315**。
- Manifest：`azure://fbrdevbostorage/mongo-archive/uat/core-ai/spans/2026-11-15/manifest.json`；SHA-256 `48cb3d51cb02fa05137a6f8d76d855a9ad53a9172df8299fea271409fc1c74e8`。
- `mongorestore --dryRun`：16/16 分片 metadata dry-run 完成；注意它只校验 archive metadata，不逐文档解析。
- 抽样 restore：分片 0 完整恢复 **24,699** 条；分片 f 恢复到 **16,664** 条时遇到一次 transient broken pipe（连接中断），已恢复部分字段校验通过；临时库随后 drop。样本合计 41,363 条（约 10.5%）。
- 临时库清理：`restore_check`、`restore_check_test` 均已 drop；`listDatabases` 无 `restore_check*`。
- Mongo `spans` 未删除：精确 `_id` 分段计数执行前后均为 **394,315**；`estimatedDocumentCount` 从 394,122 漂到 398,185（元数据估算，不可靠），max `created_at` 仍为 `2026-11-14T04:34:32.362Z`；`$currentOp` 未观察到 core-ai 对 `spans` 的写操作。
- 耗时：dump 2h01m；上传约 5m；gzip 校验约 16m；抽样 restore 约 25m。
- Blob 对象：44 个（16 `.gz` + 16 `.sha256` + manifest/manifest.sha256 + orphan/source/indexes + 4 个 log + verification + shard-files/shard-counts）；`test-small.gz` 已删除。
- 临时资源：`mongo-span-dump`/`mongo-span-upload` pod、200Gi PVC、SAS Secret 均已删除；UAT namespace 无残留。

### 10.8 残留风险

| 风险 | 说明 | 缓解 |
|---|---|---|
| 不是事务快照 | 16 个分片顺序 dump，跨约 3 小时；如果期间有 Mongo 写入，可能漏掉新文档 | UAT span store 已切 PG；执行前/中 `$currentOp` 无 `core-ai.spans` 写操作；记录 dump 起止时间和 max `created_at`；如发现写入，重跑受影响分片 |
| 193 条计数差 / 元数据漂移 | `estimatedDocumentCount` 执行前 394,122、执行后 398,185；按 16 个 `_id` 段精确计数前后都是 394,315 | 以精确分段计数和 restore 计数为准；manifest 同时记录 estimated/exact 并注明漂移；不要用 `estimatedDocumentCount` 判断是否有写入 |
| 只做了抽样 restore | 没有把 152.6 GB 全量恢复到共享 UAT 集群，避免占满容量 | 全量 `--dryRun` 验证可读性；抽样 restore 验证内容；如需全量恢复，使用独立临时 Mongo |
| Blob 生命周期 | 容器 private，但没有设置 immutability/legal hold | 建议在归档验收后给 `uat/core-ai/spans/2026-11-15/` 加 retention/immutability；至少保留到 Mongo 下线决定最终落地 |
| SAS 过期 | SAS 7 天过期，过期后不能再用它上传/覆盖 | 归档完成后不需要写；如需补片，重新生成 SAS |
| 临时资源成本 | 200Gi Azure Files premium PVC + 2 个 pod；忘记删除会产生费用 | 任务结束立即删除 PVC/pod/Secret；用 `kubectl get pvc,pod` 复核 |
| orphan span 不可在线查 | 72 个 orphan trace_id 没有 trace 文档，恢复后也无法从 trace 详情页访问 | manifest 单独列 orphan id；需要时按 `trace_id` 查询 `restore_check.spans` 或归档 |
| 单区域 | 只存 eastus2 的 `fbrdevbostorage` | 如合规要求，后续复制到第二个区域/账户；本期不做 |

### 10.9 与下线计划的关系

- 本归档满足 P1.2 的 UAT spans 归档前置（manifest/checksum/sample restore 通过）。
- **2026-11-20 决策（用户）：UAT spans 只保留 Azure Blob 归档，不回填 PostgreSQL。**
  P1.2 视为关闭；不向 `app.spans` 补 UAT 历史数据，PG 里的历史 trace 详情保持为空。
  需要旧 span 时，从 `azure://fbrdevbostorage/mongo-archive/uat/core-ai/spans/2026-11-15/`
  恢复；归档保留期按 UAT 的 Mongo dump 保留策略（建议 180 天，待 D7 最终确认）。
- **Mongo 下线仍是 Deferred**：不 drop `core-ai`、不移除运行时依赖、不执行 P2–P4；P0 观察期延长。
- 未来恢复下线时，优先复用本归档，不要重新 dump 394k span；除非发现归档后 Mongo 又有写入（当前预期为零）。
- 归档不改变 Mongo 数据，也不改变回滚边界；它只是把"热 span 可能丢失"的残留风险降到可接受。

## 附录 A：集合 → PG 表映射例外

除以下例外，Mongo 集合 `X` 对应 `app.X` 表：

| Mongo 集合 | PG 表 | 说明 |
|---|---|---|
| `dataset_records` | `dataset.dataset_records` | dataset schema，不是 `app` |
| `datasets` | `app.datasets` | 元数据在 `app` |
| `trace_payload_blobs` | `app.trace_payloads` | 表名不同；主键 `(trace_id, blob_hash)` |
| `spans` | `app.spans` | 列名/类型化字段不同 |
| `schema_versions` | 无 | 由 `app.flyway_schema_history` 取代 |
| `test_pf` / `test_rs` / `test_write` | 无 | 测试残留 |
| `cost_alert_rules` / `project_report_drafts` / `user_reports` / `user_todos` | `app.*` | Mongo 侧可能从未创建；PG 表存在 |

## 附录 B：只读证据命令

以下命令均为只读；输出用于本文和后续审计。

### B.1 Mongo 数据量与集合

```bash
kubectl --context FBRDevAKSCluster -n uat exec mongodb-0 -- \
  mongosh --quiet --eval 'db.getSiblingDB("core-ai").stats()'

kubectl --context FBRDevAKSCluster -n uat exec mongodb-0 -- \
  mongosh --quiet --eval 'const d=db.getSiblingDB("core-ai"); d.getCollectionNames().sort().forEach(n=>{const s=d.getCollection(n).stats(); print(n+"|"+s.count+"|"+s.size+"|"+s.storageSize)})'
```

### B.2 连接归属

```bash
kubectl --context FBRDevAKSCluster -n uat exec mongodb-0 -- \
  mongosh --quiet --eval 'db.getSiblingDB("admin").aggregate([{$currentOp:{allUsers:true,idleConnections:true}},{$group:{_id:{app:"$clientMetadata.application.name",driver:"$clientMetadata.driver.name"},n:{$sum:1}}},{$sort:{n:-1}}]).forEach(r=>print(JSON.stringify(r)))'
```

### B.3 database 列表

```bash
kubectl --context FBRDevAKSCluster -n uat exec mongodb-0 -- \
  mongosh --quiet --eval 'db.adminCommand({listDatabases:1}).databases.forEach(d=>print(d.name+"|"+d.sizeOnDisk))'
```

### B.4 PG marker / Flyway

```bash
kubectl --context FBRDevAKSCluster -n uat-ai exec postgresql-1 -c postgres -- \
  psql -U postgres -d core_ai -c "select id, completed_at from app.g2_migration_markers order by id;"

kubectl --context FBRDevAKSCluster -n uat-ai exec postgresql-1 -c postgres -- \
  psql -U postgres -d core_ai -c "select version, description, success from app.flyway_schema_history order by installed_rank desc limit 5;"
```

### B.5 代码扫描

```bash
rg -l "MongoCollection|core\.framework\.mongo|com\.mongodb" core-ai-server/src/main
rg -l "MongoCollection|core\.framework\.mongo" core-ai-server/src/test
rg -n "mongo\.(collection|view)\(" core-ai-server/src/main/java/ai/core/server/ServerApp.java
rg -n "sys\.mongo\.uri" core-ai-server/src/main/resources/sys.properties
rg -n "core-ng-mongo" build.gradle.kts
```

## 附录 C：源码 / 配置证据索引

| 证据 | 位置 |
|---|---|
| Mongo 注册与 URI | `core-ai-server/src/main/java/ai/core/server/ServerApp.java:127,177,329-431` |
| 启动 Mongo 探测 | `core-ai-server/src/main/java/ai/core/server/StartupDependencyCheck.java:29,38,71-73` |
| Schema migration | `core-ai-server/src/main/java/ai/core/server/domain/migration/SchemaMigrationManager.java:27-63` |
| `schema_versions` 实体 | `core-ai-server/src/main/java/ai/core/server/domain/migration/SchemaVersion.java:13-24` |
| Store 分支 | `TraceStoreModule.java:37-59`、`SpanStoreModule.java:19-26`、`AgentMemoryStoreModule.java:20-34`、`AgentQualityStoreModule.java:17-21` |
| URI 作为 gateway legacy key | `SettingsModule.java:39-40`、`GatewaySecretProtector.java:33-36,58-66` |
| Dataset native URI | `DatasetModule.java:78-83` |
| Gradle 依赖 | `build.gradle.kts:200` |
| 默认 store 模式 | `core-ai-server/src/main/resources/sys.properties:27,56` |
| UAT span 归档行为 | `TraceArchiveService.java:49-56,163-193`、`TraceArchivingTask.java:52-56` |
| File storage migration | `FileStorageMigrationJob.java:45-50`、`PgFileRecordStore.java:106` |
| 重复键处理 | `PersonalAssistantService.java:110-117`、`SandboxSnapshotSettingsService.java:111-114`、`MigrationErrors.java:17-20` |
| dev deployment | `azure/dev/kube/resource/app/ai/14-core-ai-server.yaml:43,54-62` |
| UAT deployment | `azure/uat/kube/resource/app/ai/20-core-ai-server.yaml:43,54-62` |
| prod deployment | `azure/prod/kube/resource/app/ai/20-core-ai-server.yaml:43,54-63` |
| Mongo StatefulSet | `azure/dev/kube/resource/ops/01-mongodb.yml`、`azure/uat/kube/resource/ops/01-mongodb.yml`、`azure/prod/kube/resource/ops/01-mongodb.yml` |
| 快照 | `azure/dev/kube/resource/ops/05-snapscheduler.yml`、`azure/uat/kube/resource/ops/06-snapscheduler.yml`、`azure/prod/kube/resource/ops/06-snapscheduler.yml` |
| mongoku / exporter | `azure/uat/kube/resource/ops/05-mongoku.yml`、`azure/prod/kube/resource/ops/05-mongoku.yml`、`helmfiles/prometheus/*.yaml` |
| 迁移审计 | `docs/validation/2026-11-14-migration-completeness-audit.md` |
| prod 切流 | `docs/validation/2026-11-14-prod-pg-migration-plan.md` §12 |
| trace/span 迁移 | `docs/cn/design-trace-postgresql-migration.md` §11 |
