# Trace 独立 PostgreSQL 切库与回滚 Runbook

本文档用于指导将 `core-ai-server` 的 trace 存储从“与主库同实例（`dedicated=false`）”切换至“独立 PostgreSQL 实例（`dedicated=true`）”，以及异常时的回滚与故障处置。

> **架构前提**：trace 存储已通过 `TraceDbModule`（`NAME = "trace"`）完成数据源与连接池隔离，全部 trace 读写方均通过 `@Named(TraceDbModule.NAME)` 注入，不存在与主库业务表的跨库 JOIN。

---

## 1. 适用范围与前提

### 1.1 何时才应该切换

**不要在没有实测压力证据的情况下提前拆库。** 拆出独立 PG 会增加一套数据库实例的运维成本，以及发布期双库执行 Flyway 迁移的操作约束。仅在满足以下任一实测压力信号时才触发本 Runbook：

- 主库 PostgreSQL 持续出现明显的写入/IOPS/WAL 压力，且 `app.traces`、`app.spans`、`app.trace_payloads` 占主导；
- trace 高频写入、每日汇总或 `VACUUM` 导致主库核心业务（会话、Agent 执行、数据集等）P99 延迟抖动；
- 独立连接池（`dedicated=false`）已不足以隔离资源竞争（CPU、内存缓存命中率或磁盘 IO 争抢）。

### 1.2 `dedicated=false` 与 `dedicated=true` 的差别

配置键位于 `core-ai-server/src/main/resources/sys.properties`（`sys.trace.db.*`），由 `TraceDbModule` 解析：

| 维度 | `dedicated=false`（当前三环境默认） | `dedicated=true`（独立 trace PG） | `sys.trace.db.enabled=false`（紧急回滚） |
| --- | --- | --- | --- |
| 触发条件 | `sys.trace.db.url` 留空 | `sys.trace.db.url` 设为独立 PG JDBC URL | 显式设置 `SYS_TRACE_DB_ENABLED=false` |
| 目标数据库 | 复用主库 `sys.db.url` | 指向 `sys.trace.db.url` | 复用主库 `sys.db.url` |
| 连接池 | 独立连接池（默认 `min=1, max=4, timeout=10s`） | 独立连接池（默认 `min=1, max=4, timeout=10s`） | 共享主库连接池（直接绑定主库 `Database` bean） |
| 凭证回落 | 复用 `sys.db.user/password` | `sys.trace.db.user/password` 留空时回落 `sys.db.user/password` | 复用主库凭证 |
| 启动校验（`TraceDbCheck`） | 校验连通性、5 张表、连接预算 | 校验连通性、5 张表、连接预算 | 跳过 `TraceDbCheck` |
| 连接预算公式 | `(sys.db.pool.max + sys.trace.db.pool.max) * replicas + reserve`（默认 `118`） | `sys.trace.db.pool.max * replicas + reserve`（默认 `18`） | 不校验 |

---

## 2. 前置检查清单

切库必须在业务低峰期执行。开始前逐项核对以下 4 项检查，**全部通过才可推进**：

### 2.1 确认无超过 30 分钟的在途 `AgentRun`

`StaleRunCleanupService` 每 10 分钟扫描一次开始时间早于 `30 分钟`前（`STALE_AFTER = 30m`）且仍处于 `RUNNING` / `PENDING` 状态的 `app.agent_runs`，并通过 `traceStore.findByTraceId(run.traceId)` 核对 trace 活跃度。切库后新库不存在旧 trace，仍处于运行中的超时 run 会因查不到 trace（`trace == null`）被误判为 `run interrupted: no activity for 30m` 并标记失败。

在**主库**执行以下 SQL 检查：

```sql
-- 1. 查看当前所有未结束的 RUNNING / PENDING 任务及已运行时长
SELECT id, agent_id, user_id, status, trace_id, started_at,
       NOW() - started_at AS elapsed
FROM app.agent_runs
WHERE status IN ('RUNNING', 'PENDING')
ORDER BY started_at ASC;

-- 2. 统计已运行超过 20 分钟的高风险任务（预留 10 分钟切换窗口）
SELECT COUNT(*) AS long_running_count
FROM app.agent_runs
WHERE status IN ('RUNNING', 'PENDING')
  AND started_at < NOW() - INTERVAL '20 minutes';
```

- **放行标准**：`long_running_count = 0`。若存在正在执行的长时间任务，等待其自然完成或确认可中断后再开始切换。

### 2.2 缓冲队列 drain（`MemoryTraceSpanBuffer`）

`core-ai-server` 使用有界内存缓冲队列 `MemoryTraceSpanBuffer`（默认容量 `sys.trace.ingest.queue.capacity=10000`、`sys.trace.ingest.handoff.bytes=64MB`）异步落库；Pod 优雅停机时会等待队列排空，最长等待 `sys.trace.ingest.shutdown.timeout.seconds`（默认 `10s`），超时则会打日志 `trace ingest buffer did not drain within ...` 并丢弃未刷盘记录。

在**主库**检查最近 5 分钟各 Pod 上报的缓冲水位（`app.runtime_samples`）：

```sql
SELECT pod, collected_at, span_ingest_depth, span_ingest_dropped_total
FROM app.runtime_samples
WHERE collected_at > NOW() - INTERVAL '5 minutes'
ORDER BY collected_at DESC;
```

- **放行标准**：所有活跃 Pod 的 `span_ingest_depth` 为 `0`（或持续处于极低个位数水位），且 `span_ingest_dropped_total` 无持续增长。

### 2.3 确认当月 trace 归档与日维护状态

`TraceArchivingTask`（任务类型 `TRACE_ARCHIVE`）默认保留 `30` 天热数据，按 `UPLOADED` → `DELETED` 两阶段归档到对象存储并清理旧数据；`TraceDailyMaintenanceTask` 负责生成每日统计。切库时应避免撞上正在执行中的归档或日汇总任务。

在**主库**查询最近任务记录：

```sql
SELECT id, type, status, status_text, claimed_by, started_at, completed_at, retry_count
FROM app.background_tasks
WHERE type IN ('TRACE_ARCHIVE', 'TRACE_DAILY_MAINTENANCE')
ORDER BY started_at DESC
LIMIT 10;
```

同时确认日统计表最新日期已覆盖到昨天（UTC）：

```sql
SELECT 'trace_daily_stats' AS tbl, COUNT(*) AS rows, MIN(date) AS min_date, MAX(date) AS max_date
FROM app.trace_daily_stats
UNION ALL
SELECT 'analytics_daily_stats' AS tbl, COUNT(*) AS rows, MIN(date) AS min_date, MAX(date) AS max_date
FROM app.analytics_daily_stats;
```

- **放行标准**：无处于 `RUNNING` / `UPLOADED` 中间态的 `TRACE_ARCHIVE` 任务；当月已到期的归档均已完成；日统计表已覆盖至最近一个完整 UTC 日。

### 2.4 主库全量备份确认

在切库前确认主库具备可回退的最新恢复点：

- 核对主库 CNPG `Backup` / `ScheduledBackup` 最近一次备份状态为 `completed`，且 WAL 归档正常；
- 生产环境建议在切库窗口前手动触发一次主库 on-demand CNPG `Backup`（或 `pg_dump` 快照），记录备份名称与时间点。

---

## 3. 建独立 PostgreSQL 实例

> **权责边界**：`env` 仓库（`fbr-env-project` / `fbr-prod-env-project`）中的集群定义、Secret 及环境变量变更**统一由运维执行**，本仓库仅提供 CNPG manifest 模板与参数建议。

### 3.1 CNPG `Cluster` Manifest 模板

```yaml
apiVersion: postgresql.cnpg.io/v1
kind: Cluster
metadata:
  name: postgresql-trace
  namespace: <target-namespace>
spec:
  instances: 1
  imageName: ghcr.io/cloudnative-pg/postgresql:16

  bootstrap:
    initdb:
      database: core_ai
      owner: core_ai
      secret:
        # 由运维在目标 namespace 提前创建，禁止将明文密码提交到仓库
        name: postgresql-trace-app-secret
      # D8 复用完整迁移集（V1..V66+）：
      # V1__dataset.sql 需要 dataset_reader 角色完成 GRANT 与 RLS；
      # V13__chat_messages.sql 需要 pg_trgm 扩展。提前创建可保证 flywayMigrateTrace 顺利跑通。
      postInitSQL:
        - "CREATE ROLE dataset_reader NOLOGIN;"
      postInitApplicationSQL:
        - "CREATE EXTENSION IF NOT EXISTS pg_trgm;"

  postgresql:
    parameters:
      max_connections: "100"
      shared_buffers: "512MB"
      effective_cache_size: "1536MB"
      work_mem: "16MB"
      maintenance_work_mem: "128MB"
      wal_compression: "lz4"
      autovacuum_vacuum_scale_factor: "0.05"
      autovacuum_analyze_scale_factor: "0.02"

  storage:
    # 建议按 30 天热 trace 体积的 2.5 倍预留（含索引与 autovacuum 膨胀空间）
    size: 200Gi
    storageClass: <high-iops-storage-class>

  resources:
    requests:
      cpu: "1000m"
      memory: "2Gi"
    limits:
      cpu: "2000m"
      memory: "4Gi"
```

### 3.2 规格与参数建议

- **实例数**：单实例（`instances: 1`）。trace 数据允许极短窗口降级，且有对象存储归档，单实例可避免同步复制延迟与双倍存储成本；如需 HA 可后续扩至 2 实例。
- **`max_connections`**：建议设为 `100`。`TraceDbModule` 在 `dedicated=true` 下默认连接预算为 `pool.max(4) * replicas(2) + reserve(10) = 18`；设为 `100` 可安全覆盖副本扩容与后续调大 `sys.trace.db.pool.max` 的空间。
- **存储与资源**：
  - dev / UAT：`50Gi` 存储，`500m / 1Gi`（request）~ `1000m / 2Gi`（limit）；
  - prod：起步 `200Gi`–`500Gi` SSD，`1000m / 2Gi`（request）~ `2000m / 4Gi`（limit），并按实际 30 天热表体积与监控水位调整。
- **Service 地址**：CNPG 自动生成读写 Service `postgresql-trace-rw.<target-namespace>.svc.cluster.local:5432`。

等待运维确认 CNPG `Cluster` 进入 `Cluster in healthy state` 后再进入第 4 节。

---

## 4. 在独立 trace PG 上执行 Flyway 迁移

### 4.1 执行 `flywayMigrateTrace`

`flywayMigrateTrace` 是专为独立 trace PG 提供的 Gradle 任务，连接参数**仅**从环境变量读取（`SYS_TRACE_DB_URL` 必填，缺失时 fail-fast；`SYS_TRACE_DB_USER` / `SYS_TRACE_DB_PASSWORD` 为空时自动回落 `SYS_DB_USER` / `SYS_DB_PASSWORD`），不读取 `flyway.properties`，也不会被 `FLYWAY_URL` 覆盖。

```bash
export SYS_TRACE_DB_URL="jdbc:postgresql://postgresql-trace-rw.<target-namespace>.svc.cluster.local:5432/core_ai"
export SYS_TRACE_DB_USER="core_ai"
export SYS_TRACE_DB_PASSWORD="<trace-db-password>"

./gradlew :core-ai-server-db-migration:flywayMigrateTrace
```

执行时日志会打印脱敏后的目标库地址（仅 `host:port/db`，不打印密码），例如：

```text
Migrating dedicated trace database: postgresql-trace-rw.<target-namespace>.svc.cluster.local:5432/core_ai
```

### 4.2 迁移结果校验

1. **确认 `flyway_schema_history` 已到达最新版本且无失败记录**（当前仓库基线最新为 `V66`，以当前发布分支最高版本为准）：

   ```sql
   SELECT version, description, success, installed_on
   FROM flyway_schema_history
   ORDER BY installed_rank DESC
   LIMIT 5;

   SELECT COUNT(*) AS failed_migrations
   FROM flyway_schema_history
   WHERE NOT success;
   ```

   要求最新 `version` 与主库一致，且 `failed_migrations = 0`。也可以临时用 `FLYWAY_URL` 运行 `flywayInfo` 核对：

   ```bash
   FLYWAY_URL="$SYS_TRACE_DB_URL" \
   FLYWAY_USER="$SYS_TRACE_DB_USER" \
   FLYWAY_PASSWORD="$SYS_TRACE_DB_PASSWORD" \
   ./gradlew :core-ai-server-db-migration:flywayInfo -Dflyway.defaultSchema=public
   ```

   > **必须带 `-Dflyway.defaultSchema=public`**：`V1__dataset.sql` 会执行 `ALTER ROLE core_ai SET search_path = app, dataset`，此后连接的 `current_schema()` 变成 `app`。Flyway 在未声明 schema 时以 `current_schema()` 作为默认 schema，会去找并不存在的 `app.flyway_schema_history`，从而报 `Empty Schema`（`info`）或 `Found non-empty schema(s) "app" but no schema history table`（`migrate`）。`flywayMigrateTrace` 任务内部已经把 `defaultSchema` 固定为 `public`，只有手工跑通用任务时才需要显式传这个参数。

2. **确认 `TraceDbCheck` 校验的 5 张核心表全部存在**：

   ```sql
   SELECT table_schema || '.' || table_name AS full_name
   FROM information_schema.tables
   WHERE table_schema = 'app'
     AND table_name IN (
       'traces',
       'spans',
       'trace_payloads',
       'trace_daily_stats',
       'analytics_daily_stats'
     )
   ORDER BY table_name;
   ```

   必须返回完整 5 行：
   - `app.analytics_daily_stats`
   - `app.spans`
   - `app.trace_daily_stats`
   - `app.trace_payloads`
   - `app.traces`

3. **`TraceDbCheck` 端到端校验**：在第 6 节切换发布时由服务启动钩子自动执行（见第 7 节日志验证）。

---

## 5. 一次性同步日统计表

历史原始 `app.traces` / `app.spans` 不需要搬迁（保留在主库自然过期即可），但以下两张预聚合日统计表**必须**一次性同步到独立 trace PG：

- `app.trace_daily_stats`（用户/Agent 历史用量趋势，以及 `TraceArchiveService` 归档前置安全检查的依据）
- `app.analytics_daily_stats`（Admin Analytics 历史报表数据源）

### 5.1 执行顺序与幂等导入命令

**顺序要求**：必须在第 4 节 `flywayMigrateTrace` 完成之后、第 6 节切流量之前执行。

```bash
# 环境变量示例（按实际连接串替换）
export MAIN_PG_URI="postgresql://core_ai:<main-password>@<main-pg-host>:5432/core_ai"
export TRACE_PG_URI="postgresql://core_ai:<trace-password>@<trace-pg-host>:5432/core_ai"

# 1. 从主库仅导出这两张表的数据（使用 --data-only + --on-conflict-do-nothing 保证导入幂等、可安全重跑）
pg_dump "$MAIN_PG_URI" \
  --data-only \
  --no-owner \
  --no-privileges \
  --column-inserts \
  --on-conflict-do-nothing \
  --table=app.trace_daily_stats \
  --table=app.analytics_daily_stats \
  --file=trace_daily_stats_sync.sql

# 2. 导入独立 trace PG（遇错即停）
psql "$TRACE_PG_URI" \
  -v ON_ERROR_STOP=1 \
  -f trace_daily_stats_sync.sql
```

> **大表备选方案**：若两张日统计表总行数极大（例如超过数十万行），`--column-inserts` 导入会较慢。可在独立 trace PG **尚未接入写流量**前，改用 `COPY` 模式并显式保证幂等（先清空空目标表再导入）：
>
> ```bash
> pg_dump "$MAIN_PG_URI" --data-only --no-owner --no-privileges \
>   --table=app.trace_daily_stats --table=app.analytics_daily_stats \
>   --file=trace_daily_stats_copy.sql
>
> psql "$TRACE_PG_URI" -v ON_ERROR_STOP=1 \
>   -c "TRUNCATE TABLE app.trace_daily_stats, app.analytics_daily_stats;" \
>   -f trace_daily_stats_copy.sql
> ```

### 5.2 同步后核对

在主库与独立 trace PG 分别执行以下 SQL，确认行数与日期范围完全一致：

```sql
SELECT 'trace_daily_stats' AS tbl, COUNT(*) AS rows, MIN(date) AS min_date, MAX(date) AS max_date
FROM app.trace_daily_stats
UNION ALL
SELECT 'analytics_daily_stats' AS tbl, COUNT(*) AS rows, MIN(date) AS min_date, MAX(date) AS max_date
FROM app.analytics_daily_stats;
```

确认一致后清理本地临时导出文件 `trace_daily_stats_sync.sql`。

---

## 6. 执行切换（滚动发布）

由运维在对应 `env` 仓库中更新 `core-ai-server` 配置并触发滚动发布：

1. **注入独立 trace PG 环境变量**：

   ```yaml
   env:
     - name: SYS_TRACE_DB_ENABLED
       value: "true"
     - name: SYS_TRACE_DB_URL
       value: "jdbc:postgresql://postgresql-trace-rw.<target-namespace>.svc.cluster.local:5432/core_ai"
     - name: SYS_TRACE_DB_USER
       value: "core_ai"
     - name: SYS_TRACE_DB_PASSWORD
       valueFrom:
         secretKeyRef:
           name: postgresql-trace-app-secret
           key: password
     # 保留跳过历史 span 迁移开关，切库不做存量 span 搬迁
     - name: SYS_TRACE_SPAN_MIGRATION
       value: "skip"
   ```

   可选核对项（若副本数或连接池与默认值不同，一并显式配置）：
   - `SYS_TRACE_DB_POOL_MIN`（默认 `1`）、`SYS_TRACE_DB_POOL_MAX`（默认 `4`）
   - `SYS_TRACE_DB_CONN_BUDGET_REPLICAS`（默认 `2`，建议与实际 Deployment 副本数一致）
   - `SYS_TRACE_DB_SCHEMA_CHECK`（默认 `true`，切库期必须保持 `true`）

2. **滚动发布并观察 Pod 切换**：
   - 执行常规滚动发布，等待新 Pod 通过 readiness probe；
   - 观察旧 Pod 停机日志，确认无 `trace ingest buffer did not drain within ...` 警告。

---

## 7. 切换后验证清单

### 7.1 启动日志核对

检查所有新启动 `core-ai-server` Pod 的启动日志，必须依次出现以下 4 条日志（来自 `TraceDbModule` 与 `TraceDbCheck`）：

```text
trace datasource configured, dedicated=true, pool=1..4, timeout=10s
trace database verified
trace database schema verified, tables=5
trace connection budget verified, planned=<N>, maxConnections=<M>
```

### 7.2 端到端写入与读回验证

1. **写入一条测试 trace**：
   - 在界面发起一次简单会话/Agent 调用，或使用有效 Bearer Token 调用 `POST /api/traces/ingest`（或 OTLP `POST /v1/traces`）上报一条测试 trace；
2. **通过 API / UI 读回**：
   - 调用 `GET /api/traces`（或在 Trace 列表页刷新），确认新 trace 出现在列表顶部；
   - 调用 `GET /api/traces/:traceId` 与 `GET /api/traces/:traceId/spans`（或点开详情页），确认 trace 元数据与 span 树完整可读；
3. **直查独立 trace PG 落库确认**：

   ```sql
   SELECT trace_id, status, started_at, updated_at
   FROM app.traces
   ORDER BY started_at DESC
   LIMIT 5;
   ```

   确认刚刚生成的 `trace_id` 已写入 `postgresql-trace`（而非主库）；
4. **验证历史报表**：
   - 打开 Admin Analytics 历史视图与 ForYou 用量统计，确认切库前的历史日统计数据正常展示、无断档。

---

## 8. 回滚步骤与可见性说明

### 8.1 回滚操作

视故障情况选择以下两种方式之一（由运维修改 `env` 仓库配置并滚动重启 `core-ai-server`）：

- **方式 A（推荐，回到 `dedicated=false` 独立连接池）**：
  - 清空 `SYS_TRACE_DB_URL`（以及专属的 `SYS_TRACE_DB_USER` / `SYS_TRACE_DB_PASSWORD`）；
  - 保留 `SYS_TRACE_DB_ENABLED=true`，滚动重启；
  - 验证启动日志恢复为：`trace datasource configured, dedicated=false, pool=1..4, timeout=10s`。
- **方式 B（紧急兜底，退回共享主库连接池）**：
  - 设置 `SYS_TRACE_DB_ENABLED=false`，滚动重启；
  - 验证启动日志出现：`trace datasource disabled, trace stores share the main datasource`。

### 8.2 回滚后的可见性缺口与善后

- **trace / span 可见性缺口**：在 `dedicated=true` 期间写入独立 PG 的 `traces`、`spans`、`trace_payloads` **不会自动回流主库**。回滚后 UI 和 API 只能查到切库前主库已有的历史数据与回滚后新写入的数据，切库窗口内的新 trace 在前端不可见（原始数据仍保留在 `postgresql-trace` 中，不要立即删除集群，以便必要时离线查询或手工补导）。
- **日统计缺口**：如果切库持续跨过 UTC 零点且独立 PG 已执行 `TRACE_DAILY_MAINTENANCE`，回滚后主库的 `app.trace_daily_stats` / `app.analytics_daily_stats` 会缺少该日统计行，可按第 5 节的反向 `pg_dump --data-only --column-inserts --on-conflict-do-nothing` 将缺失日期补导回主库。
- **在途 `AgentRun` 影响**：与正切同理，回滚瞬间若存在运行超过 30 分钟且 trace 落在独立 PG 上的在途 `AgentRun`，`StaleRunCleanupService` 可能在主库查不到对应 trace 而将其标记失败。

---

## 9. 失败矩阵

| 场景 | 现象 | 判断 | 处置 |
| --- | --- | --- | --- |
| **连不上独立 PG** | Pod 启动失败，日志抛出 `IllegalStateException: trace database is not reachable, check sys.trace.db.url` | `SYS_TRACE_DB_URL` 拼写错误、目标 namespace DNS/NetworkPolicy 不通、`postgresql-trace-rw` 未 Ready 或账号密码不匹配 | 检查 CNPG Cluster 健康状态、Secret 凭证与 NetworkPolicy；若短时无法修复，立即按第 8 节清空 `SYS_TRACE_DB_URL` 或设 `SYS_TRACE_DB_ENABLED=false` 回滚 |
| **缺表** | Pod 启动失败，日志抛出 `IllegalStateException: trace database is missing app.<table_name>, run Flyway against sys.trace.db.url before starting the server` | 独立 PG 尚未跑 `flywayMigrateTrace`，或迁移在 V1（缺 `dataset_reader` 角色）/ V13（缺 `pg_trgm` 扩展）中途失败，或连接到了错误的库名 | 查独立 PG 的 `flyway_schema_history` 定位失败版本，补建前置角色/扩展并清理失败状态后重跑 `./gradlew :core-ai-server-db-migration:flywayMigrateTrace`，确认 5 张表齐备再重启 |
| **Flyway 找不到 schema history** | `flywayMigrate` 报 `Found non-empty schema(s) "app" but no schema history table`，或 `flywayInfo` 显示 `Schema version: << Empty Schema >>` 且全部 Pending | `V1__dataset.sql` 的 `ALTER ROLE core_ai SET search_path = app, dataset` 让连接的 `current_schema()` 变成 `app`，Flyway 未声明 schema 时会拿它当默认 schema，于是去找不存在的 `app.flyway_schema_history`（真实表在 `public`） | `flywayMigrateTrace` 已内置固定 `defaultSchema=public`，直接重跑即可；手工跑通用任务（`flywayInfo`/`flywayValidate`）时必须显式加 `-Dflyway.defaultSchema=public` |
| **`max_connections` 不足** | 启动日志出现 `WARN trace connection budget exceeded, planned=X, maxConnections=Y`；开启 `sys.trace.db.conn.budget.fail=true` 时直接启动失败；运行期报错 `too many clients already` | `pool.max * replicas + reserve` 超出 PG 的 `max_connections`（常见于服务扩容副本或调大 `SYS_TRACE_DB_POOL_MAX` 后未同步调大 PG 参数） | 调大 CNPG `postgresql-trace` 的 `postgresql.parameters.max_connections`（需重启 PG），或临时下调 `SYS_TRACE_DB_POOL_MAX`，并同步修正 `SYS_TRACE_DB_CONN_BUDGET_REPLICAS` |
| **日统计表没同步** | 新 trace 写入/列表正常，但 Admin Analytics 历史趋势或 ForYou 历史数据断档/归零；或归档日志出现 `archive skipped: no trace_daily_stats for <date>` | 切库时漏跑第 5 节的一次性同步，或导出导入报错被忽略 | 直接补跑第 5 节的幂等导入命令（`--data-only --column-inserts --on-conflict-do-nothing`），不会覆盖切库后新写入的统计行；核对行数和日期范围即可，无需重启服务 |
| **忘记给新迁移跑 trace DB** | 后续版本上线后 trace 写读报错 `column "..." does not exist` / `relation "..." does not exist`，或后台出现 `trace ingest failed after 3 attempts, dropping record` | 发布新版本时误用 `flywayMigrate` 只升了主库，漏跑独立 trace PG，导致两边 `flyway_schema_history` 版本不一致 | 立即配置 `SYS_TRACE_DB_URL`（及凭证）执行 `./gradlew :core-ai-server-db-migration:flywayMigrateTrace` 追平 schema 版本；事后将发布脚本统一切换为 `flywayMigrateAll` |

---

## 10. 发布期长期约束（重要）

架构决策 D8 选择在独立 trace PG 上**复用完整迁移集（`core-ai-server-db-migration/src/main/resources/db/migration/V1..V66+`）**，避免维护两套容易漂移的迁移目录。其对应约束是：

> **以后每一次新增数据库迁移（无论是否修改 trace 表），都必须在主库和独立 trace PG 两边同步执行。**

### 10.1 统一使用 `flywayMigrateAll`

切库后（以及切库前的统一脚本中），日常发布与 CI/CD **必须调用 `flywayMigrateAll`，不要再直接调用 `flywayMigrate`**：

```bash
# dev / UAT（沿用 conf/<env>/resources/flyway.properties 作为主库；配了 SYS_TRACE_DB_URL 才同步迁移 trace 库）
./gradlew :core-ai-server-db-migration:flywayMigrateAll -Penv=dev

# prod（无 conf/prod 目录：主库通过 FLYWAY_* 注入，独立 trace 库通过 SYS_TRACE_DB_* 注入）
FLYWAY_URL="jdbc:postgresql://<main-pg-host>:5432/core_ai" \
FLYWAY_USER="core_ai" \
FLYWAY_PASSWORD="<main-password>" \
SYS_TRACE_DB_URL="jdbc:postgresql://<trace-pg-host>:5432/core_ai" \
SYS_TRACE_DB_USER="core_ai" \
SYS_TRACE_DB_PASSWORD="<trace-password>" \
./gradlew :core-ai-server-db-migration:flywayMigrateAll
```

### 10.2 行为保证

- **严格顺序**：`flywayMigrateAll` 总是先完成主库 `flywayMigrate`，成功后再执行 `flywayMigrateTrace`；主库失败时不会继续动 trace 库。
- **未切库环境零侵入**：当 `SYS_TRACE_DB_URL` 未设置或为空时，`flywayMigrateAll` 只执行主库迁移，并以 `INFO` 级别打印 `trace database not configured, skipped`。因此三环境可以提前统一切到 `flywayMigrateAll`。
- **防串库隔离**：`flywayMigrateTrace` 显式排除在默认 `AbstractFlywayTask` 主库配置之外，执行时只消费 `SYS_TRACE_DB_*`（及 `SYS_DB_USER/PASSWORD` 回落），即使同进程里同时设置了 `FLYWAY_URL` 指向主库，也不会误迁到主库。
