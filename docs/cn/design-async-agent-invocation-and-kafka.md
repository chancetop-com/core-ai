# 业务后端异步调用 Agent / LLM 与 Admin 全局可配置 Kafka — 技术设计

| 项目 | 内容 |
|---|---|
| 状态 | REVIEW v1.0（融合定稿，2026-12-09） |
| 源码基线 | `core-ai-server`（已合入 P0 隔离与产物原子追加 `0b40d2d90`）；Flyway 最新 `V71`；Java 25；`core-ng 9.4.2`；`kafka-clients 4.1.1` |
| 涉及模块 | `core-ai-api`、`core-ai-server`、`core-ai-server-db-migration`、`core-ai-frontend` |
| 已锁定产品决策 | ① 双模式（HTTP 触发 + Kafka 回结果，及 Kafka 双向收发）；② Kafka 为 **Admin 全局热开关**（默认关闭，免重启多 Pod 生效）；③ **全局一对默认 Topic**（业务方通过 Kafka Header 按 `business_id` / `agent_id` 过滤，底层 Outbox 保留目标 Topic 列供未来按需覆写）；④ 请求 Topic 采用**公司内部互信**模式 |

---

## 结论摘要

1. **PostgreSQL 权威层 + 可热开关 Kafka 通道**：HTTP 和 Kafka 两个入口进入同一套受理与执行内核。受理承诺以 **PG 事务提交** 为边界；长任务（秒到分钟级）完全由多 Pod PG Worker 领取执行，绝不占 Kafka 消费线程；结果通过**同事务 Outbox** 至少一次投递到 Kafka，HTTP 补查始终作为兜底。
2. **薄封装 `kafka-clients 4.1.1`，不用 `core-ng` 内置 `kafka()`**：经核查 `core-ng 9.4.2` 源码，其内置 `KafkaConfig` 仅支持启动期静态绑定（无法 Admin 热开关）、入站异常后仍 `commitAsync()`（PG 抖动会丢消息）、出站 `publish()` 返回 `void` 无 ACK（无法可靠推进 Outbox）。在 `core-ai-server` 显式声明 `kafka-clients:4.1.1` 做薄适配器，且**不复用 `sys.kafka.uri`** 以免误触 `SystemModule` 自动装配。
3. **全局一对默认 Topic 大幅降低运维复杂度**：Admin 页面只需配 **开关 + Broker/凭据 + 1 个请求 Topic + 1 个结果 Topic**，无需每接一个业务就建 Topic、配 ACL、维护路由迁出状态机。结果消息在 Kafka Record Header 写入 `x-coreai-business-id` 和 `x-coreai-target-id`，业务消费方零反序列化直接过滤；底层 `async_outbox.destination` 仍存具体目标 Topic，未来若接入敏感业务，可平滑增加单业务 Topic 覆写而不推翻核心表。
4. **两条必须与业务方对齐的交付语义**：
   - 结果消息为**至少一次投递**，业务消费端以 `event_id` 做幂等去重；
   - 执行阶段（模型/工具已派发后）若 Pod 失联且无法通过 Trace 确认结果，调用以 `UNKNOWN` 终结，**默认不自动重跑**，防止重复扣费或重复外部写入。

---

## 目录

| 章节 | 内容 |
|---|---|
| [1. 目标、非目标与核心不变量](#_1-目标、非目标与核心不变量) | 适用范围与 6 条验收红线 |
| [2. 总体架构与模块集成](#_2-总体架构与模块集成) | 组件职责、`core-ng` 选型边界、与 `AgentRunner` / `StaleRunCleanupService` 的衔接 |
| [3. Admin 全局 Kafka 配置与多 Pod 热启停](#_3-admin-全局-kafka-配置与多-pod-热启停) | 配置项、凭据安全、连接测试、前端面板、开关切换在途语义 |
| [4. PostgreSQL 数据模型与 Flyway DDL](#_4-postgresql-数据模型与-flyway-ddl) | `V72` 建表草案、状态机、领取/续租/代次保护与取消机制 |
| [5. 对外契约设计](#_5-对外契约设计) | HTTP API、Kafka Header 与 `core-ai-api` 共享 DTO、幂等冲突与错误码 |
| [6. 关键故障边界与安全矩阵](#_6-关键故障边界与安全矩阵) | 崩溃恢复、坏消息隔离、大附件/大输出、过载与配额 |
| [7. 可观测性、回滚与分阶段验收](#_7-可观测性、回滚与分阶段验收) | 指标告警、4 个 PR 拆分与双 Pod 故障注入验收表 |

---

## 1. 目标、非目标与核心不变量

### 1.1 目标与范围

| 接入模式 | 行为 |
|---|---|
| **纯 HTTP（无 Kafka）** | `POST /api/async/v1/runs` 返回 `202` + `run_id`，任意 Pod 可按 `run_id` 或 `request_id` 查询与取消；无 Kafka 环境零依赖运行 |
| **模式 A：HTTP 提交 + Kafka 收结果** | 提交时选择 `notify_mode=KAFKA`（或随全局开启自动生效），完成后由 Outbox 推送到全局结果 Topic，HTTP 查询始终可用 |
| **模式 B：Kafka 请求 + Kafka 收结果** | 业务往全局请求 Topic 发消息（携带 `business_user_id`、`request_id`），从全局结果 Topic 按 Header 过滤接收成功、失败、取消、未知或拒绝回执 |
| **支持目标** | 已发布、通过发布校验且业务有权限调用的 `AGENT` 与 `LLM_CALL`（均支持附件） |
| **Admin 控制面** | 在管理后台配全局开关、入站/出站子开关、Broker/认证、默认请求与结果 Topic，一键测试连接，实时查看各 Pod 生效版本与积压/死信 |

**非目标**：原始模型代理 Gateway（`/api/gateway/v1/*`）；多轮交互 Session/SSE 与人工工具审批（`input_required`）；跨物理 Kafka 集群多活；自动重跑副作用未知的调用。现有 `/api/agents/:id/call` 与 `/api/runs/*` 保持向后兼容。

### 1.2 六条核心不变量

1. **业务幂等唯一**：同一 `(business_user_id, effective_user_id, request_id)` 在幂等窗口内只绑定一种规范化请求内容，最多生成一条 `run_id`；同键异内容必返回 `409` / `IDEMPOTENCY_CONFLICT`。
2. **受理与提交边界清晰**：HTTP 202 必须在 PG 事务提交后返回；Kafka 入站必须在 PG 事务提交（受理、去重、拒绝或坏消息隔离）后才推进该分区的连续 offset。
3. **执行与通知解耦**：每个受理调用有且只有一个权威终态；Kafka 故障绝不把已成功的执行改成失败，终态与 Outbox 在同一 PG 事务落库，且 Outbox 必须取得 broker ACK 才标记 `SENT`。
4. **代次（`epoch`）防并发写回**：Worker 领取时递增 `epoch`；续租、挂接产物、终态写入、Outbox 写入全部校验 `WHERE id = ? AND epoch = ?`，旧 Worker 恢复后写入影响行数为 0。
5. **先抢槽位再建 Sandbox**：提交阶段零 Sandbox 分配，只有 Worker 拿到本 Pod 空闲执行槽位后才创建 Sandbox。
6. **热关闭不丢在途数据**：关闭 Kafka 开关时，默认启动与关闭态零 broker 探测；PG 中已受理任务照常完成，未送达 Outbox 留在 PG 暂停投递，Consumer 停拉且不推进未落库 offset。

---

## 2. 总体架构与模块集成

### 2.1 架构总览

```mermaid
flowchart TB
    subgraph Admin["Admin 管理面（Admin → System → Kafka）"]
        UI["Kafka 设置页<br/>全局/入站/出站开关 · Broker · 默认一对 Topic<br/>测试连接 · Pod 状态 · 死信重投"]
        AdminAPI["AdminKafkaWebService<br/>/api/admin/async/kafka/*"]
        UI --> AdminAPI
    end

    subgraph Ingress["双入口（共用 AsyncAdmissionService）"]
        HTTP["HTTP API<br/>POST /api/async/v1/runs<br/>GET /api/async/v1/runs/:runId<br/>GET /api/async/v1/requests/:requestId<br/>POST /api/async/v1/runs/:runId/cancel"]
        KIn["KafkaIngressRunner<br/>订阅全局 request_topic<br/>PG 提交后按分区连续提交 offset"]
    end

    subgraph PG["PostgreSQL 主库（权威状态与事务边界）"]
        CTL[("async_kafka_control<br/>async_kafka_pod<br/>async_config_audit")]
        REQ[("async_invocation<br/>权威状态 · 排队 · 租约 · epoch")]
        RUN[("agent_runs<br/>兼容投影 · Trace · 产物")]
        INB[("async_inbox<br/>物理坐标去重 · 坏消息隔离")]
        OUT[("async_outbox<br/>终态与拒绝事件 · destination")]
    end

    subgraph Runtime["多 Pod 执行与交付"]
        Sup["KafkaRuntimeSupervisor<br/>每 5s 检查 revision 热启停"]
        Worker["AsyncInvocationWorker<br/>按业务轮转 SKIP LOCKED<br/>抢槽位后建 Sandbox + 15s 续租"]
        Core["AgentRunExecutionCore<br/>复用 AgentRunBuilder / LLMCallExecutor"]
        Reaper["AsyncLeaseReaperJob<br/>租约过期回收"]
        Disp["AsyncOutboxDispatcher<br/>批量发送 + 等 broker ACK + 退避"]
        KOut["KafkaOutboundSender<br/>写 Header + 等 RecordMetadata"]
    end

    AdminAPI --> CTL
    CTL -.->|"5s 检查 revision"| Sup
    Sup --> KIn
    Sup --> KOut

    HTTP -->|"T1 受理事务"| REQ
    HTTP --> RUN
    KIn -->|"T1 受理/拒绝/隔离"| REQ
    KIn --> INB
    KIn -.->|"拒绝回执"| OUT

    REQ -->|"SKIP LOCKED"| Worker
    Worker --> Core
    Worker -->|"T2 终态事务"| REQ
    Worker -->|"T2 终态事务"| RUN
    Worker -->|"T2 终态事务"| OUT
    Reaper --> REQ
    Reaper --> OUT

    OUT --> Disp
    Disp --> KOut
    KOut -->|"全局 result_topic + Header"| Broker[["公司 Kafka 集群"]]
    Broker -->|"全局 request_topic"| KIn
```

### 2.2 为什么不用 `core-ng 9.4.2` 内置 `kafka()`

| 限制 | `core-ng 9.4.2` 源码事实 | 本方案处理 |
|---|---|---|
| **无法运行时热开关** | `KafkaConfig` 必须在 `App.initialize()` 静态注册 URI、Topic 与 Handler | 在 `core-ai-server` 显式引入 `org.apache.kafka:kafka-clients:4.1.1`（与 core-ng 9.4.2 运行时一致），由 `KafkaRuntimeSupervisor` 托管生命周期 |
| **入站异常仍提交 offset** | `MessageListenerThread` 在 `catch (Throwable)` 后仍调 `commitAsync()` | 原生 `KafkaConsumer<byte[], byte[]>` 禁用 auto commit，按分区跟踪连续已落库 offset 手动 `commitSync` |
| **出站无 ACK 保证** | `MessagePublisher.publish()` 返回 `void`，异步失败仅记日志 | 原生 `KafkaProducer` 配 `acks=all` + `enable.idempotence=true`，拿到 `RecordMetadata` 才标 `SENT` |
| **配置键冲突** | `SystemModule` 会自动读取 `sys.kafka.uri` | 不使用 `sys.kafka.uri`，全部通过 PG `app.async_kafka_control` 管理 |

### 2.3 与现有代码的集成改造点

1. **从 `AgentRunner` 抽出 `AgentRunExecutionCore`**：抽出“给定已有 `run_id`、冻结的 `AgentDefinition` 快照、输入、附件、取消句柄，同步执行一次”的纯执行入口，不再生成随机 `run_id`、不再进入 `AgentRunner` 内存线程池、不再提交前建 Sandbox。`AGENT` 走现有 `AgentRunBuilder` + `SandboxService` + `AgentRunTracer`，`LLM_CALL` 走 `AgentRunTracer.runLLMCallWithTrace`（已支持附件透传）并把 token 用量写回结果。
2. **保护旧路径不误伤受管 run**：
   - `StaleRunCleanupService`（30 分钟清理）在 SQL 中排除已被 `app.async_invocation` 托管的 run，避免与新租约回收器冲突；
   - 旧 `GET /api/runs/:id` 与 `POST /api/runs/:id/cancel` 识别受管 run 时，取消走统一取消入口，详情对 API User 保持不泄露 `error_stack` 与不自动调用 `fileService.share()` 公开分享（新接口用受鉴权下载）。
3. **跨 Pod 取消复用现有 RPC**：在 `CommandType` 新增 `CANCEL_INVOCATION`，复用 `InternalRpcController` + `PodRegistry` 通知 `owner_pod` 毫秒级调 `agent.cancel(USER_CANCELLED)`；同时保留 15s 续租心跳检查 `cancel_requested_at` 作兜底。
4. **复用 `SubUserDelegationResolver` 与 `AdmissionInterceptor`**：将 `"/api/async/v1"` 加入 `SubUserDelegationResolver.DELEGABLE_PREFIXES`，延续现有 `cmk_ + X-Subuser-Id` 委派体验；同步补齐 `AdmissionInterceptor` 路由覆盖。
5. **严格遵守 `core-ng` 约束**：所有新增运行时 SQL 零单引号（全 `?` 参数化、`make_interval(secs => ?)`、`?::jsonb`、`db().view(...)` 注册行类）；所有公开 DTO/Enum 遵守 `AGENTS.md`（无 `Object` / `Map<String, Object>`，wire enum 标 `@Property`）。

---

## 3. Admin 全局 Kafka 配置与多 Pod 热启停

### 3.1 配置模型（独立专表，不混入 `app.system_settings`）

避免整表覆盖 `PUT /api/admin/settings` 误清空凭据的风险，使用独立表 `app.async_kafka_control`（单例行 `singleton = 1`）：

| 字段 | 必填 | 默认值 | 说明 |
|---|---|---|---|
| `enabled` | 是 | `false` | 全局总开关；`false` 时不连 broker、不启 consumer/producer |
| `inbound_enabled` | 否 | `false` | 入站消费开关（消费 `request_topic`）；可先关着只上模式 A |
| `outbound_enabled` | 否 | `true` | 出站投递开关（推送 `result_topic`） |
| `bootstrap_servers` | 开启时必填 | `null` | Broker 地址列表，如 `kafka-0:9092,kafka-1:9092` |
| `security_protocol` | 开启时必填 | `PLAINTEXT` | `PLAINTEXT` / `SSL` / `SASL_PLAINTEXT` / `SASL_SSL` |
| `sasl_mechanism` | 启用 SASL 时必填 | `null` | `PLAIN` / `SCRAM-SHA-256` / `SCRAM-SHA-512` |
| `sasl_username` | 启用 SASL 时必填 | `null` | SASL 用户名（支持 Event Hubs `$ConnectionString`） |
| `sasl_password_enc` | 启用 SASL 时必填 | `null` | 经专用 AES-GCM 加密存库（拒绝客户端提交伪 `enc:v1:` 密文），写操作用显式枚举 `KEEP` / `REPLACE` / `CLEAR` |
| `request_topic` | 开启入站时必填 | `null` | 全局请求 Topic，如 `core-ai.dev.async.requests` |
| `result_topic` | 开启出站时必填 | `null` | 全局结果 Topic，如 `core-ai.dev.async.results` |
| `consumer_group_id` | 自动生成 | `core-ai-server-async-v1` | 固定稳定消费组名，不允许随配置版本变化 |
| `cluster_id` | 自动采集 | `null` | 测试连接或首次激活时从 broker 采集并锁定，防误连其他集群 |
| `default_max_pending_per_biz` | 否 | `200` | 单业务默认排队上限 |
| `default_max_inflight_per_biz` | 否 | `10` | 单业务默认并发执行上限 |
| `revision` | 系统维护 | `0` | 每次保存原子 `+1`，配合 `expected_revision` 实现乐观锁防并发覆盖（冲突返 `409`） |

> **未来按业务扩展口子**：`async_outbox.destination` 每条记录都存具体目标 Topic。当前默认填全局 `result_topic`；未来若某个业务需要独立隔离 Topic，只需增加一张可选的覆写表并在受理时解析 `overrideTopic != null ? overrideTopic : control.resultTopic`，核心队列与投递器无需改动。

### 3.2 Admin REST API（双检：内部管理员角色 + `system.manage`）

| Method & Path | 行为与安全约束 |
|---|---|
| `GET /api/admin/async/kafka` | 返回期望配置、`revision`、`has_sasl_password`、`cluster_id`（绝不返回明文或密文密码） |
| `PUT /api/admin/async/kafka` | 必填 `expected_revision`（不匹配返 `409 CONFIG_VERSION_CONFLICT`）；密码操作走 `password_action = KEEP \| REPLACE \| CLEAR`；开启前校验必填项与 Topic 合法性；写入 `async_config_audit` 脱敏差异日志 |
| `POST /api/admin/async/kafka/test` | 接受未保存草稿（可显式复用已存密码），用短生命周期 `AdminClient`（总超时 5s）校验连通性、`cluster_id`、以及填写的 `request_topic` / `result_topic` 是否存在及其分区数，返回分项检查报告；不保存配置、不改开关 |
| `GET /api/admin/async/kafka/status` | 返回各存活 Pod 的 `applied_revision`、阶段（`OFF` / `STARTING` / `RUNNING` / `DEGRADED` / `DRAINING`）、脱敏错误码、心跳时间，以及 Outbox `PENDING` / `BLOCKED` 数、最老待发年龄、入站坏消息隔离数 |
| `POST /api/admin/async/outbox/redrive` | 按 `event_id` 或批量将 `BLOCKED`（死信）事件重置为 `PENDING`，保持原 `event_id` 与 `destination`，绝不重跑 Agent |
| `GET /api/admin/async/inbox/quarantine` | 分页查看不可解析坏消息的坐标（`topic / partition / offset`）、错误原因与长度摘要，供排障 |

### 3.3 多 Pod 热启停状态机与在途语义

每个 Pod 上的 `KafkaRuntimeSupervisor` 每 **5 秒（加抖动）** 查询 `async_kafka_control.revision`，版本号变化时执行状态切换，并每 10 秒向 `async_kafka_pod` 上报心跳：

```mermaid
stateDiagram-v2
    [*] --> OFF
    OFF --> STARTING: revision 变更且 enabled=true
    STARTING --> RUNNING: broker 连通 & cluster_id 校验通过
    STARTING --> DEGRADED: broker 不可达或认证失败（退避 5s→60s 重试）
    DEGRADED --> STARTING: 退避到期或 revision 再次变更
    DEGRADED --> OFF: Admin 关闭 enabled=false
    RUNNING --> DRAINING: revision 变更 / 关闭开关 / Pod 优雅停机
    DRAINING --> STARTING: 仍是 enabled=true（重建新代 client）
    DRAINING --> OFF: enabled=false 或停机完成
```

**开关切换与故障时的在途数据保证**：

| 操作 / 故障 | 入站、在途任务与结果通知的行为 |
|---|---|
| **默认关闭（`enabled=false`）** | 零 Kafka 连接与探测；HTTP `POLL_ONLY` 完整可用；显式要求 `notify_mode=KAFKA` 的新提交返 `503 KAFKA_DISABLED` 且不入库 |
| **运行中关闭总开关（`true → false`）** | Consumer 由 `wakeup()` 唤醒并在所属线程结束当前批，**仅提交已落库 PG 的连续 offset** 后关闭；PG 中已在排队/执行的任务照常跑完并落终态；未发出的 Outbox 保留为 `PENDING` 暂停投递，调用方随时可 HTTP 补查 |
| **只关入站（`inbound=false, outbound=true`）** | 停收新 Kafka 请求，继续排空已有任务并把结果推完（适合运维维护或止血） |
| **重开总开关（`false → true`）** | Consumer 从原消费组已提交 offset 续读（运行期配 `auto.offset.reset=none`；若关停太久超出 broker retention 导致位点消失，暂停该分区并告警人工对账，**绝不静默跳 `latest`**）；Outbox 自动补投积压结果 |
| **Broker 临时不可达** | Supervisor 进入 `DEGRADED` 退避重连，HTTP API 与 Agent 执行完全不受影响；Outbox 在 PG 中保底缓冲 |

### 3.4 前端交互（Admin 控制面 + Agent 详情页 `API Usage`）

1. **Admin 控制面（左侧栏 `Admin` → `/admin/system?tab=kafka`，仅内部 Admin 可见）**：
   - **顶部集群同步条**：展示 `期望版本 vN · 2/2 Pod 已同步 RUNNING`（某 Pod 异常时红字展示脱敏错误码）及待发 Outbox / 死信 / 隔离消息计数。
   - **连接与开关表单**：总开关 + 入站/出站子开关 + Broker / 安全协议 / SASL（密码框显示 `已配置`，默认留空为 `KEEP`，支持单独点清空）+ `request_topic` / `result_topic` + 默认限流参数 + **「测试连接」**与**「保存」**按钮（关闭前弹确认提示当前在排与待发条数；保存 409 时提示刷新）。
   - **死信与隔离表**：支持查看 `BLOCKED` Outbox 一键重投，查看坏消息隔离记录。

2. **Agent 详情页 `API Usage` 卡片（`AgentEditor.tsx`）**：
   - 在现有 `GET /api/capabilities` 中增加非敏感的 `async_kafka` 摘要：`{ enabled, inbound_enabled, outbound_enabled, request_topic, result_topic }`（**绝不暴露 broker 密码或连接凭据**）。
   - 当 `async_kafka.enabled === true` 时，右侧 `API Usage` 卡片对已发布的 `AGENT` 和 `LLM_CALL` 自动多出一个 **`Kafka` Tab**（关闭时不显示），自动填入当前 `agentId`、`target_type` 以及当前环境配置的真实 `request_topic` / `result_topic`，一键复制即可发给后端对接：
     - **模式 A**：`POST /api/async/v1/runs`（带 `"notify_mode": "KAFKA"`）的 curl 示例；
     - **模式 B**（`inbound_enabled=true` 时展示）：发往 `request_topic` 的请求 JSON 模板；
     - **消费结果**：从 `result_topic` 按 Kafka Header（`x-coreai-business-id` + `x-coreai-target-id == <当前 agentId>`）过滤与 `event_id` 去重示例。
   - 同时同步更新 `Trigger (Async)` Tab 到 `/api/async/v1/runs`（含 `request_id` 与补查示例），并在 `Recent Runs` 中继续展示通过 HTTP/Kafka 触发的运行记录与 Trace。

---

## 4. PostgreSQL 数据模型与 Flyway DDL

> 迁移文件：`core-ai-server-db-migration/src/main/resources/db/migration/V72__async_invocations_and_kafka.sql`（合入前如 `V72` 已占用则顺延）。以下 Flyway SQL 可用单引号；Java 运行时 SQL 严格遵循 `QueryInspector` 全 `?` 参数化规范。

### 4.1 DDL 草案

```sql
CREATE TABLE IF NOT EXISTS app.async_kafka_control (
    singleton                   SMALLINT    PRIMARY KEY CHECK (singleton = 1),
    revision                    BIGINT      NOT NULL DEFAULT 0,
    enabled                     BOOLEAN     NOT NULL DEFAULT false,
    inbound_enabled             BOOLEAN     NOT NULL DEFAULT false,
    outbound_enabled            BOOLEAN     NOT NULL DEFAULT true,
    cluster_id                  TEXT,
    bootstrap_servers           TEXT,
    security_protocol           TEXT        NOT NULL DEFAULT 'PLAINTEXT',
    sasl_mechanism              TEXT,
    sasl_username               TEXT,
    sasl_password_enc           TEXT,
    request_topic               TEXT,
    result_topic                TEXT,
    consumer_group_id           TEXT        NOT NULL DEFAULT 'core-ai-server-async-v1',
    default_max_pending_per_biz INT         NOT NULL DEFAULT 200 CHECK (default_max_pending_per_biz > 0),
    default_max_inflight_per_biz INT        NOT NULL DEFAULT 10 CHECK (default_max_inflight_per_biz > 0),
    updated_by                  TEXT,
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO app.async_kafka_control (singleton) VALUES (1) ON CONFLICT DO NOTHING;

CREATE TABLE IF NOT EXISTS app.async_config_audit (
    revision        BIGINT      PRIMARY KEY,
    actor_id        TEXT        NOT NULL,
    change_kind     TEXT        NOT NULL,
    safe_diff       JSONB       NOT NULL,
    changed_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS app.async_kafka_pod (
    pod_instance        TEXT        PRIMARY KEY,
    desired_revision    BIGINT      NOT NULL DEFAULT 0,
    applied_revision    BIGINT      NOT NULL DEFAULT 0,
    inbound_phase       TEXT        NOT NULL, -- OFF|STARTING|RUNNING|DEGRADED|DRAINING
    outbound_phase      TEXT        NOT NULL, -- OFF|STARTING|RUNNING|DEGRADED|DRAINING
    safe_error_code     TEXT,
    heartbeat_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS app.async_invocation (
    id                  TEXT        PRIMARY KEY,
    business_user_id    TEXT        NOT NULL,
    effective_user_id   TEXT        NOT NULL,
    source              TEXT        NOT NULL CHECK (source IN ('HTTP', 'KAFKA')),
    request_id          TEXT        NOT NULL,
    request_hash        TEXT        NOT NULL,
    correlation_id      TEXT,
    target_type         TEXT        NOT NULL CHECK (target_type IN ('AGENT', 'LLM_CALL')),
    target_id           TEXT        NOT NULL,
    notify_mode         TEXT        NOT NULL CHECK (notify_mode IN ('POLL_ONLY', 'KAFKA')),
    result_topic        TEXT,
    run_id              TEXT        UNIQUE REFERENCES app.agent_runs(id),
    trace_id            TEXT,
    state               TEXT        NOT NULL CHECK (state IN (
                            'QUEUED', 'LEASED', 'RUNNING', 'CANCEL_REQUESTED',
                            'SUCCEEDED', 'FAILED', 'TIMED_OUT', 'CANCELLED', 'UNKNOWN', 'REJECTED'
                        )),
    state_version       INT         NOT NULL DEFAULT 1,
    epoch               BIGINT      NOT NULL DEFAULT 0,
    owner_instance      TEXT,
    lease_until         TIMESTAMPTZ,
    attempts            INT         NOT NULL DEFAULT 0,
    available_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    deadline_at         TIMESTAMPTZ,
    execution_started_at TIMESTAMPTZ,
    cancel_requested_at TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    output              TEXT,
    output_file_id      TEXT,
    output_truncated    BOOLEAN     NOT NULL DEFAULT false,
    error_code          TEXT,
    error_message       TEXT,
    retryable           BOOLEAN,
    effects_may_have_occurred BOOLEAN NOT NULL DEFAULT false,
    token_input         BIGINT,
    token_output        BIGINT,
    metadata_json       JSONB,
    artifacts_json      JSONB,
    dispatch_payload    JSONB,      -- 冻结执行快照（含 definition/input/attachments），进终态后置 NULL
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    retain_until        TIMESTAMPTZ NOT NULL DEFAULT now() + INTERVAL '90 days',
    CHECK ((run_id IS NULL) = (state = 'REJECTED')),
    CHECK ((owner_instance IS NULL) = (lease_until IS NULL))
);

CREATE UNIQUE INDEX IF NOT EXISTS async_invocation_idempotency_uidx
    ON app.async_invocation (business_user_id, effective_user_id, request_id);
CREATE INDEX IF NOT EXISTS async_invocation_ready_idx
    ON app.async_invocation (business_user_id, state, available_at, created_at)
    WHERE state = 'QUEUED';
CREATE INDEX IF NOT EXISTS async_invocation_lease_idx
    ON app.async_invocation (lease_until)
    WHERE state IN ('LEASED', 'RUNNING', 'CANCEL_REQUESTED');
CREATE INDEX IF NOT EXISTS async_invocation_corr_idx
    ON app.async_invocation (business_user_id, correlation_id, created_at DESC)
    WHERE correlation_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS async_invocation_active_biz_idx
    ON app.async_invocation (business_user_id, state)
    WHERE state IN ('QUEUED', 'LEASED', 'RUNNING', 'CANCEL_REQUESTED');

CREATE TABLE IF NOT EXISTS app.async_inbox (
    cluster_id      TEXT        NOT NULL,
    topic_name      TEXT        NOT NULL,
    partition_no    INT         NOT NULL,
    record_offset   BIGINT      NOT NULL,
    business_user_id TEXT,
    request_id      TEXT,
    disposition     TEXT        NOT NULL, -- ACCEPTED|DUPLICATE|REJECTED|CANCELLED|QUARANTINED
    safe_error_code TEXT,
    payload_hash    TEXT,
    payload_preview TEXT,
    recorded_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (cluster_id, topic_name, partition_no, record_offset)
);
CREATE INDEX IF NOT EXISTS async_inbox_quarantine_idx
    ON app.async_inbox (recorded_at DESC) WHERE disposition = 'QUARANTINED';

CREATE TABLE IF NOT EXISTS app.async_outbox (
    event_id        TEXT        PRIMARY KEY,
    dedupe_key      TEXT        NOT NULL UNIQUE,
    invocation_id   TEXT        NOT NULL,
    business_user_id TEXT       NOT NULL,
    target_type     TEXT        NOT NULL,
    target_id       TEXT        NOT NULL,
    destination     TEXT        NOT NULL, -- 冻结的目标 result_topic（未来支持按业务覆写）
    partition_key   TEXT        NOT NULL, -- correlation_id 或 request_id
    event_type      TEXT        NOT NULL, -- RUN_TERMINAL | REQUEST_REJECTED
    status_label    TEXT        NOT NULL,
    payload_json    JSONB       NOT NULL,
    state           TEXT        NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'SENDING', 'SENT', 'BLOCKED')),
    epoch           BIGINT      NOT NULL DEFAULT 0,
    owner_instance  TEXT,
    lease_until     TIMESTAMPTZ,
    attempts        INT         NOT NULL DEFAULT 0,
    available_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    broker_partition INT,
    broker_offset   BIGINT,
    safe_error_code TEXT
);
CREATE INDEX IF NOT EXISTS async_outbox_ready_idx
    ON app.async_outbox (available_at, created_at) WHERE state = 'PENDING';
CREATE INDEX IF NOT EXISTS async_outbox_lease_idx
    ON app.async_outbox (lease_until) WHERE state = 'SENDING';
```

### 4.2 状态机与并发防线

```mermaid
stateDiagram-v2
    [*] --> QUEUED: T1 受理事务（同步插 agent_runs 兼容投影）
    [*] --> REJECTED: Kafka 入站确定性拒绝（同事务写 REQUEST_REJECTED Outbox）
    QUEUED --> LEASED: Worker 短事务 SKIP LOCKED 领取（epoch+1, lease=60s）
    QUEUED --> CANCELLED: 执行前取消（同事务写 Outbox）
    QUEUED --> TIMED_OUT: 超过 deadline_at 未开跑（同事务写 Outbox）
    LEASED --> RUNNING: 持久化 execution_started_at 后再建 Sandbox 并调模型
    LEASED --> QUEUED: 尚未派发外部调用且租约过期 → 安全重领
    RUNNING --> RUNNING: 每 15s 续租（校验 owner + epoch）
    RUNNING --> CANCEL_REQUESTED: 收到取消 → 持久化意图 + RPC 通知 owner_pod
    RUNNING --> SUCCEEDED: T2 终态事务（校验 epoch + 清 dispatch_payload + 写 Outbox）
    RUNNING --> FAILED: 确定性错误 / MAX_TURNS_EXCEEDED
    RUNNING --> TIMED_OUT: 超过执行超时
    CANCEL_REQUESTED --> CANCELLED: 执行侧确认停止后 T2 落终态
    CANCEL_REQUESTED --> UNKNOWN: 租约过期且无法确认外部副作用
    RUNNING --> UNKNOWN: 租约过期且 Trace 无法确认结果（不自动重跑）
```

**关键并发细节**：
- **按业务轮转领取**：Worker 有空闲执行槽时按活跃 `business_user_id` 轮转领取，校验该业务当前在跑数 `< default_max_inflight_per_biz`，防止大客户占满全平台槽位。
- **双保险取消**：取消请求落到任意 Pod，若状态为 `QUEUED` 直接原子改 `CANCELLED` 并写 Outbox；若为 `LEASED`/`RUNNING`，原子改 `CANCEL_REQUESTED` 后经 `InternalRpcController` 通知 `owner_pod` 立即调 `agent.cancel(USER_CANCELLED)`，同时 Worker 每 15s 续租时若发现状态为 `CANCEL_REQUESTED` 也主动中断。
- **终态清理**：T2 事务提交成功时将 `dispatch_payload` 置 `NULL`，避免历史调用表长期膨胀。

---

## 5. 对外契约设计

### 5.1 HTTP API（`/api/async/v1`）

认证复用现有 `cmk_`（可选 `X-Subuser-Id`）与 `ctk_`（严格遵循 P0 跨业务隔离规则）：

| 接口 | 说明 |
|---|---|
| `POST /api/async/v1/runs` | 请求体带 `request_id`（若同时传 `Idempotency-Key` 头须一致）；首次受理与同内容重试均返回 `202 {invocation_id, request_id, run_id, status, notify_mode}`；同键异内容返 `409 IDEMPOTENCY_CONFLICT` |
| `GET /api/async/v1/runs/:runId` | 返回 `AsyncRunView`（含执行状态 `status`、结果 `result`、错误 `error`、通知状态 `notification_status = NOT_REQUESTED \| PENDING \| SENT \| BLOCKED`）；跨业务或不存在统一返 `404` |
| `GET /api/async/v1/requests/:requestId` | 按当前业务（及有效用户）用业务自己的 `request_id` 补查，覆盖 HTTP 回包丢失、Kafka 提交尚无 `run_id`、或业务拒绝回执 |
| `GET /api/async/v1/runs?correlation_id=...&status=...&limit=20` | 按业务关联单号（如订单号）分页查历史调用 |
| `POST /api/async/v1/runs/:runId/cancel` | 幂等取消，返回 `202` 与最新状态（`CANCELLED` / `CANCEL_REQUESTED` / 已有终态） |

**`target_id` 与 `target_name` 二选一（HTTP 提交）**：`POST /api/async/v1/runs` 的目标既可按 `target_id` 也可按 `target_name` 指定（不能同时传，也不能都不传，否则 `400 INVALID_REQUEST`）。`target_name` 仅支持 `target_type = AGENT`，复用门 1（`POST /api/runs/agent/trigger-by-name`）的 `AgentNameResolutionService` 解析：以有效调用者身份（含 `X-Subuser-Id` 委派后的子用户）匹配规范名，大小写/首尾空格不敏感，不匹配展示名；0 命中 `404 AGENT_NOT_FOUND`，多命中 `409 AMBIGUOUS_AGENT_NAME`。解析出的 `target_id` 写入调用记录的 `target_id`、事件头的 `x-coreai-target-id` 与结果消息体，因此名称触发与 id 触发共用同一条 Kafka 回调链路，且同一 `request_id` 不论用 `target_name` 还是解析后的 `target_id` 提交、只要最终目标与内容一致即视为同一请求（幂等哈希按解析后的 `target_id` 计算）。Kafka 请求消息仍只认 `target_id`。

### 5.2 Kafka Record Header 过滤约定与 `core-ai-api` 共享 DTO

在 `core-ai-api` 新增 `ai.core.api.server.async` 包，所有 DTO 遵守 `core-ng` `@Property` / `@NotNull` / 无 `Object` 约束，供内部 Java 后端直接依赖。

**1. 结果 Topic（全局 `result_topic`）标准 Record Headers（业务方免反序列化过滤）**：

| Header Key | 值示例 | 业务方用法 |
|---|---|---|
| `x-coreai-schema-version` | `1` | 协议版本 |
| `x-coreai-business-id` | `api:75cd...` | **首选过滤键**：不等于本业务 ID 直接跳过，无需解析 JSON |
| `x-coreai-target-id` | `order-assistant` | **二次过滤键**：同业务下有多个消费服务时按 Agent/LLM ID 分流 |
| `x-coreai-target-type` | `AGENT` / `LLM_CALL` | 目标类型 |
| `x-coreai-event-type` | `RUN_TERMINAL` / `REQUEST_REJECTED` | 事件类型 |
| `x-coreai-status` | `SUCCEEDED` / `FAILED` / `REJECTED` … | 状态速览 |

**2. 请求消息 `AsyncInvocationRequestMessage`（发往全局 `request_topic`）**：
- `schema_version`（`Integer`，必填 `1`）
- `command`（`String`：`SUBMIT` | `CANCEL`，默认 `SUBMIT`）
- `business_user_id`（`String`，必填，内部互信模式下声明发起业务主体 ID，服务端校验其为 active 的 API manager）
- `sub_user_id`（`String`，可选，等效 `X-Subuser-Id`，服务端校验确为该业务主体名下 active 子用户）
- `request_id`（`String`，必填，1–128 字符业务幂等键；`CANCEL` 时填原 `request_id`）
- `correlation_id`（`String`，可选，业务单号如订单号，原样回显并作结果分区 key）
- `target_type`（`String`：`AGENT` | `LLM_CALL`，`SUBMIT` 必填）
- `target_id`（`String`，`SUBMIT` 必填）
- `input`（`String`，与 `attachments` 至少一项非空）
- `attachments`（`List<AsyncAttachmentRef>`：仅允许已上传 `file_id` 或受信任 URL，禁止大 Base64）
- `timeout_seconds`（`Integer`，可选）
- `deadline_at`（`ZonedDateTime`，可选，排队截止时间）
- `metadata`（`Map<String, String>`，可选，最多 16 个键值）

**3. 结果消息 `AsyncResultEventMessage`（发往全局 `result_topic`）**：
- `schema_version`（`Integer`，`1`）、`event_id`（`String`，重试不变，消费端唯一去重键）
- `event_type`（`RUN_TERMINAL` | `REQUEST_REJECTED`）、`state_version`（`Integer`）
- `business_user_id`、`effective_user_id`、`invocation_id`、`run_id`（拒绝时可为空）、`request_id`、`request_hash`、`correlation_id`
- `target_type`、`target_id`、`status`、`occurred_at`
- `result`（`AsyncResultView`：`output`、`output_truncated`、`output_file_id`、`artifacts: List<AsyncArtifactRef>`、`usage: TokenUsageView`）
- `error`（`AsyncErrorView`：`code`、`message`、`retryable`、`retry_after_seconds`、`effects_may_have_occurred`）
- `metadata`（`Map<String, String>`）

### 5.3 幂等与核心错误码

- **规范化哈希**：对 `schema_version + target_type + target_id + input + attachments + timeout_seconds + notify_mode + correlation_id` 计算 SHA-256（字段顺序无关，保留 `input` 原文空白）；HTTP 以 `target_name` 提交时，`target_id` 取按名解析后的真实 id。受理顺序严格为 **身份校验 → 查原记录（去重先于扣额度）→ 比哈希 → 新请求准入**。
- **关键错误码**：`INVALID_REQUEST`（400）、`UNAUTHORIZED`（401）、`FORBIDDEN` / `TARGET_NOT_ALLOWED`（403）、`NOT_FOUND`（404）、`IDEMPOTENCY_CONFLICT`（409）、`QUOTA_EXCEEDED` / `CAPACITY_EXCEEDED`（429 + `retry_after_seconds`）、`KAFKA_DISABLED`（503）、以及终态码 `MAX_TURNS_EXCEEDED`（标 `FAILED`，不再误标成功）、`DEADLINE_EXCEEDED`（`TIMED_OUT`）、`EXECUTION_FAILED`（`FAILED`）、`EXECUTION_OUTCOME_UNKNOWN`（`UNKNOWN`，`effects_may_have_occurred=true`）。

---

## 6. 关键故障边界与安全矩阵

| 场景 | 必须落地的处理策略 |
|---|---|
| **内部互信下的权限与配额兜底** | 虽然共用请求 Topic 信任消息里的 `business_user_id`，服务端仍强制校验：① 该用户存在、active、且确为 API User；② 若带 `sub_user_id`，确属该业务名下且 active；③ 目标定义已发布、通过技能校验且命中该用户的资源白名单（注意：新接口中业务若配置了白名单严格校验，且按有效用户记账 token 用量）。 |
| **PG 提交后、offset 提交前崩溃** | 重启后重读该分区消息，命中 `async_inbox` 唯一主键直接跳过重复处理并推进 offset；若同键已受理，按幂等返回原记录。 |
| **PG 临时不可写** | Consumer 不提交 offset，`pause(assignedPartitions)` 保持心跳不触发无谓 rebalance，退避重试直到 PG 恢复后 `resume`。 |
| **Kafka 确定性业务拒绝** | 消息可解析且有合法 `business_user_id` 与 `request_id`，但无权限、目标未发布、同键异内容、超配额时：在同一 PG 事务写 `async_inbox(REJECTED)` + `async_outbox(REQUEST_REJECTED)`，发回全局 `result_topic`（带该业务 Header），再推进 offset——调用方必获回执，不卡分区。 |
| **不可解析坏消息（Poison Pill）** | JSON 畸形、缺 `business_user_id` 或 `request_id` 时：写 `async_inbox(QUARANTINED)`（保存坐标、hash、长度与截断预览）后推进 offset；若连隔离写入本身都失败，则暂停分区绝不越位提交。 |
| **Pod 执行中崩溃** | `LEASED`（尚未写 `execution_started_at`）租约过期 → 安全重回 `QUEUED`；`RUNNING` 租约过期 → 先查 OTel Trace 是否已终结，无法确认则写 `UNKNOWN`（`effects_may_have_occurred=true`）并写 Outbox，禁止自动重跑；旧 Pod 恢复后因 `epoch` 不匹配写回 0 行。 |
| **大附件与大输出** | Kafka 消息单条上限 512 KiB，文本内联上限 128 KiB，附件在 Kafka 中只传 `file_id` 或 URL（不传大 Base64），`LLM_CALL` 仅放行 IMAGE/PDF。结果 `output` 超 128 KiB 时将全文写入现有对象存储记 `output_file_id`，Kafka 内联前 128 KiB + `output_truncated=true`，调用方凭 `run_id` / `output_file_id` 经鉴权 HTTP 接口拉取全文。 |
| **Outbox 发送成功、写 `SENT` 前崩溃** | 恢复后以**相同 `event_id`** 重投一次；业务消费者把 `event_id` 唯一去重与自身业务更新放在同一事务即可实现端到端精确一次效果。 |

---

## 7. 可观测性、回滚与分阶段验收

### 7.1 监控指标与告警
- **配置收敛**：`desired_revision` vs 各 Ready Pod `applied_revision`（超过 30s 未对齐告警并标出具体 Pod）。
- **队列健康**：按业务统计 `QUEUED` 深度与最老排队年龄、`RUNNING` 并发、租约回收数、新增 `UNKNOWN` 数（任意新增可按 `invocation_id` 定位对账）。
- **Kafka 适配**：各分区 lag（断连时标 `unknown` 不画 0）、Outbox `PENDING`/`BLOCKED` 数与最老待发年龄（开启态超 60s 告警）、`QUARANTINED` 坏消息增量。
- **结构化日志串联**：统一带 `business_user_id`、`request_id`、`invocation_id`、`run_id`、`event_id`、`epoch`、`pod_instance`。

### 7.2 回滚方案
1. **Kafka 故障一键止血（秒级，零重启）**：Admin 页面关闭 `inbound_enabled`（停新请求、排空结果）或关闭总开关 `enabled=false`（全退回纯 HTTP 轮询，所有数据与 offset 原样保留）。
2. **代码回滚**：旧 `/api/agents/:id/call` 与 `/api/runs/*` 完整保留；Flyway 增量表不做删表回滚；PR1 已包含对旧 `StaleRunCleanupService` 的兼容排除，回退下限为 PR1。

### 7.3 分阶段 PR 拆分与双 Pod 验收计划

| PR | 交付范围 | 验收放行标准（双 Pod + 真实 PG / Kafka） |
|---|---|---|
| **PR 1：PG 持久化队列 + HTTP 异步 API** | Flyway `V72`、`core-ai-api` 共享 DTO、`AgentRunExecutionCore` 拆分、旧 `StaleRunCleanupService` 兼容排除、`AsyncAdmissionService`、`AsyncInvocationWorker`、`AsyncLeaseReaperJob`、跨 Pod `CANCEL_INVOCATION` RPC、`/api/async/v1/*` | ① 无 Kafka 环境下两 Pod 正常启动；<br>② 并发重复提交同 `request_id` 仅执行 1 次，异内容返 `409`；<br>③ 受理后开跑前杀 Pod A，Pod B 接管完成；`RUNNING` 中途杀 Pod A，租约过期落 `UNKNOWN` 不重跑；<br>④ 取消请求落到非 owner Pod，秒级中断并终态 `CANCELLED`；<br>⑤ `AGENT` 与 `LLM_CALL`（含图片附件）均跑通，`MAX_TURNS_EXCEEDED` 标 `FAILED` |
| **PR 2：Admin 全局 Kafka 控制面（后端 + 前端）** | `/api/admin/async/kafka/*`、凭据 AES-GCM 加密与防伪密文、`AdminClient` 连接与 Topic 预检、`KafkaRuntimeSupervisor`、Pod 心跳表、`/api/capabilities` 非敏感 Kafka 摘要、React `/admin/system?tab=kafka` 页面、Agent 详情页 `API Usage` 新增 `Kafka` Tab | ① 默认关闭时零 Kafka 探测，Agent 详情页不显示 `Kafka` Tab；<br>② 填 dev Kafka + 测试连接通过 + 打开开关，2 Pod 5s 内对齐 `revision`，Agent `API Usage` 自动出现带真实 Topic 和 `agentId` 的 `Kafka` Tab；<br>③ 故意填错密码进入 `DEGRADED` 不影响 HTTP，换回正确密码自动恢复；<br>④ 双管理员并发保存触发 `409`；关闭开关后两 Pod 均报 `OFF` |
| **PR 3：Kafka 出站结果投递（模式 A 投产）** | `AsyncOutboxDispatcher`、`KafkaOutboundSender`（Header 写入 + 等 `RecordMetadata` ACK + 指数退避 + `BLOCKED` 死信与 Admin 重投） | ① HTTP 提交业务 A、B，结果均带正确 `x-coreai-business-id` / `x-coreai-target-id` Header 发往全局 `result_topic`；<br>② 关开关或停 broker 期间任务照常完成且 HTTP 可查，恢复后自动补投且 `event_id` 不变；<br>③ 模拟 broker ACK 后写 `SENT` 前杀 Pod，重投保持同一 `event_id` |
| **PR 4：Kafka 入站消费（模式 B 投产）** | `KafkaIngressRunner`（手动逐分区连续 offset、PG 异常 pause/resume、`auto.offset.reset=none`）、`async_inbox`、拒绝直写 Outbox、坏消息隔离与 Admin 查看、`CANCEL` 命令消费 | ① 业务发 `SUBMIT` 到全局 `request_topic`，PG 落库后提交 offset，完成后 `result_topic` 收到结果；<br>② 权限不足/同键冲突消息必在 `result_topic` 收到 `REQUEST_REJECTED`；<br>③ 投畸形 JSON 进 `async_inbox(QUARANTINED)` 不阻塞同分区后续有效消息；<br>④ 同 `request_id` 从 HTTP 与 Kafka 并发提交只执行 1 次；<br>⑤ 模拟 PG 短暂断连，Consumer pause 不丢消息，恢复后无缝续读 |
