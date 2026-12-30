# Trace 持久化接入：不丢写入、轻量对象存储引用与可选独立 PG — Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | DRAFT v0.6（v0.5 终审 + v0.6 复核补丁：对象键月份冻结、GC 接口/顺序契约、VACUUM 与 Lifecycle 风险）；**§5.7 独立 trace PG 已于 2026-12-01 实施并在 dev 完成切库（见附录 D），其余章节（WAL spool、轻量对象引用）仍是提案** |
| 文档版本 | v0.6 |
| 创建日期 | 2026-11-25 |
| 作者 | core-ai |
| 关联问题 | 本文覆盖 Q9（trace 写入如何做到“不丢”）、Q10（trace 存储独立 PG 如何做到可配、默认仍是一套 PG）以及 **PG 体积治本（Trace/Span 只保留轻量对象存储引用）**；接口依赖 Q5（span ingest 字节预算）、Design B（trace payload 边界）、Design C（运行时度量语义） |
| 关联证据 | `docs/cn/note-trace-ingest-byte-budget.md`；`docs/cn/design-trace-payload-boundary.md`；`docs/cn/design-mongo-decommission.md` §198；`docs/validation/2026-11-23-uat-pg-oom-analysis.md` §0 / §3.2 / §3.3 / §4 / §7；`docs/validation/2026-11-24-uat-runtime-metrics-and-heap-review.md` P1 / P2 / P3 |
| 目标 | 双向切断 trace 写入与主流程在连接池、线程、堆、主库读取和 PG 资源上的耦合；**让 PG 只存 Trace/Span 元数据与轻量对象存储引用**，将图片与大文本卸载到已有对象存储；默认部署只维护一套 PG；用与真实流量特征匹配的简单可靠机制，把“丢”变成有界、可见、可回滚的行为 |
| 本次交付 | 仅技术设计；不修改业务实现、不建表、不迁移、不部署 |
| 事实与提案 | 附录 B 为设计时核对的源码事实；正文的 `TraceSpanBuffer`、`trace.db.*`、`trace.spool.*`、`trace.ingest.*`、`trace.payload.*`、D1–D16 均为提案，不代表当前已实现 |

## 结论摘要

1. **先看物理事实再设计**：UAT 实测 `app.spans` 为 19 GB / 181,702 行 / 9 天（**平均仅 ~0.23 spans/s，单行均值 ~105 KB**），`app.trace_payloads` 为 **~10 GB / ~20,124+ 行（单行均值 ~450 KB Base64 图片）**，`app.traces` 为 1.8 GB；所有业务表合计不足 1 GB，**Trace 占了主 PG 体积的 97%+**。这不是高 QPS 事件流问题，而是**低频、超大 Payload（图片按 `trace_id` 跨轮重复存储 + Base64 不可压缩 + 大文本内联）、长 RTT 同步写入、共享 PG 故障域与容量膨胀**问题。
2. **明确区分“历史事故”的真实根因**：
   - **P3（10-28 ~ 11-04）**：无字节上限的内存队列把 4 GiB 堆顶到 99.83%；11-04 加上字节预算后，队列峰值仅 24。
   - **UAT 11-23 12:03 PG OOM + 16s Failover**：2 GiB 容器容量不足，Trace 大表与大连接数共同吃紧内存；failover 期间出现 16s `08001`。
   - **UAT 11-23 19:38 的 19 条 `08006`**（含 7 条 `/api/traces/ingest`）：根因是 `app.users` 人为行锁 + 配额同步 `SELECT ... FOR UPDATE` 触发 15s 超时，**并非 trace 连接池耗尽拖垮主流程**；但同期在 19 GB `spans` 上非 `CONCURRENTLY` 建索引的 SHARE lock 证明了大表 DDL 共享库的风险。
3. **治本优于加库：Trace/Span 在 PG 中只保留轻量对象存储引用（§5.6）**：
   - **第一层（图片外置 + 跨 Trace 去重）**：图片解码为**原始二进制**（立省 25% Base64 膨胀）存入已有 `ObjectStorageService`，按月内容寻址键 `{prefix}/trace-blobs/{YYYY-MM}/{object_hash}` 实现**跨 Trace / 多轮会话全局去重**；Span/Trace 仅保留 `coreai-image://<ref_hash>`，PG 引用表仅存 ~150 B/行轻量元数据用于鉴权防越权（10 GB → **~3 MB**，降 **3,000×**）。
   - **两个哈希域必须分开**：`ref_hash = sha256(dataUrl)`（`coreai-image://`、`trace_payloads.blob_hash`、`TracePayloadController` 的现有契约）与 `object_hash = sha256(rawBytes)`（对象存储 CAS 键）；PG 行保存两者的映射。不得用 rawBytes 哈希生成 ref。
   - **共享 CAS 的回收由 PG 归档直接驱动（无需 `listObjects`）**：对象可能在本月初写入、被月末 trace 引用，禁止按 `LastModified + retention` 删除。`TraceArchiveService.deleteArchivedTraces()` 删 `app.trace_payloads` 时用 `DELETE ... RETURNING storage_key` 获取候选键，按 **`WHERE storage_key = ? LIMIT 1`** 确认零剩余引用后直接调现有 `objectStorage.deleteObject`；极少量崩溃孤儿对象交给 68 天原生 Lifecycle 兜底。
   - **第二层（大文本阈值外置，可选开启）**：大于阈值（默认 16 KB）的 `span.input`/`output` 经 gzip 压缩存入 `{prefix}/trace-bodies/{YYYY-MM}/{traceId}/{spanId}.{in|out}.json.gz`，卸载前先调用 `TracePreviewExtractor.extract(rawInput)` 生成**语义预览**（保留最后一条 user 消息，而非截断 system prompt）存入 `$coreai_blob_ref.preview`（19 GB → **<1 GB**，降 **95%+**）。
   - **历史 10 GB 需回填 + 物理缩容**：增加有界、可暂停、可断点续跑的回填 job（~20k 行：`content` 解码 → CAS PUT → 写 `storage_key`/清 `content`），**并在回填完成后于低峰期执行 `VACUUM FULL app.trace_payloads`（或 `pg_repack`）才能真正将 10 GB 磁盘空间归还 OS**。
   - **体验用户零门槛**：未配置对象存储时自动回退 PG 内联；Mongo trace store 也回退内联（对象引用仅支持 PG）；旧数据无痛双读。
4. **“不丢”必须按失败模式诚实定义，先修掉当前两大静默丢失放大器**：没有外部持久系统时不存在绝对零丢失。本设计区分 `accepted`（进入缓冲）与 `delivered`（落盘/入库提交）；优先修掉当前两大真实丢失源：**HTTP 异常全返 400（阻断 OTel exporter 重试）+ CLI 不重试**，以及 **`TracePayloadStore.store()` 吞掉 DB 异常导致图片被静默替换为 `[image omitted]`**。
5. **默认部署只维护一套 PG，但必须“双向解耦”且不膨胀总连接数**：
   - 用 core-ng 命名 datasource `db("trace")` 指向同一 JDBC URL，隔离连接池、timeout 与指标；**主池默认保持 50，trace pool 用 2..4**；按环境做连接预算校验（`expectedReplicas × (mainMax + traceMax) + reserve ≤ max_connections`），Dev 通过显式配置（如主 45 / trace 4）而不是把 `25` 写成代码默认。
   - **切断反向耦合**：解耦 `OTLPIngestService` 热路径对主库的同步读/写（`modelPricingService` 缓存、`session.source` 生产端带入、`claimTraceId` best-effort），避免主库抖动卡死 trace 或 trace 重试反打主库。
   - 补齐 3 个继承主库事务 `PagedBackfill` 的 trace 迁移服务与 `StartupDependencyCheck`，杜绝 core-ng `TransactionManager` static ThreadLocal 跨库串库。
6. **默认增强版 `memory`，显式卷 opt-in 单批文件 `disk` spool；HTTP ingest 全异步**：
   - **新默认（`memory`）**：有界内存队列（64 MiB）+ 指数退避重试 + `ShutdownHook.STAGE_5` 优雅关闭 drain（早于 `DBConfig` `STAGE_6`）。在 0.23 spans/s 量级下，足以无损吸收 CNPG failover（几十秒）与滚动发布；不再默认写 K8s 容器重启即失的 `/tmp`。
   - **HTTP OTLP/CLI 也一律入 buffer**：HTTP 线程只做解析 + 入队，入队成功即 200/202；满/不可用才 503。**默认 `memory` 也不得在 HTTP 线程同步写 PG**，否则 PG 抖动会占住 web worker，仍会伤 agent API。trace 查询接受秒级最终一致，不再保留“200 = 已提交 PG”的强读己之写契约。
   - **可选 `disk`（显式挂载 `emptyDir`/PVC 时开启）**：放弃自研多记录二进制 WAL segment + byte-offset checkpoint + truncate，改为**每批一个独立文件（`tmp` 原子 rename 到 `meta/`/`data/`，PG 提交后直接 `unlink`）**——实现极简、坏 1 文件不波及整段、天然支持 `TRACE_STARTED` 优先与单文件 poison 隔离。
7. **天然幂等 + 真批量分片消费**：`span` 用 `INSERT ... ON CONFLICT DO NOTHING`；`app.traces` token/cost 汇总改为**批末按去重 `trace_id` 从 `app.spans` 幂等重算**（彻底消灭 `inserted` 门控、欠计窗口、对账 job 与跨 DB 事务）；`upsertTrace`/`linkAgentRun` 不门控；默认 **2 个按 `traceId` 分片的真批量 consumer**，消除单线程 20–30 spans/s 瓶颈与跨 trace HOL blocking。`handoff.bytes=64 MiB` / `maxRecordBytes=9 MiB`（必须 ≤ core-ng HTTP `maxEntitySize=10 MB`；更大请求由 CLI/OTLP 拆分，或显式提高 HTTP 上限并单独评估堆峰值）。
8. **专用 PG 仍作为可选配置（P2）**：通过 `SYS_TRACE_DB_*` 纯配置切换，完整覆盖 8+ 下游读方影响面，切库时一次性同步极小的日统计表并保护在途 `AgentRun`。
9. **分阶段落地**：P0 止血（503 + 轻量 `MemoryTraceSpanBuffer` 支撑 HTTP 全异步入队与 9 MiB 上限 + CLI 重试 + `TracePayloadStore` 异常传播 + 幂等聚合 + `STAGE_5` drain + `memory` 重试）→ P1 隔离、批处理与轻量对象存储引用（命名 pool + 主库解耦 + **图片/大文本对象存储引用 + 历史回填与缩容 + PG 驱动 GC** + 分片真批量 consumer + opt-in 单批文件 `disk` spool）→ P2 专用 PG（可选，仅在对象存储卸载后 PG 仍遇瓶颈时启用）→ P3 外部队列（条件触发）。
10. **默认可回滚**：`sys.trace.ingest.mode=memory`、`sys.trace.payload.storage=db`、清空 `sys.trace.db.url` 均可按开关独立回滚，且读路径始终兼容新旧两代格式。

## 阅读指南与目录

- 产品 / Reviewer：先读 §1–§2、§5.6（对象存储轻量引用）、§5.7.2（切专用 PG 影响面）、§9、§11。
- 后端 / SRE：读 §3–§6、§9–§10，重点关注命名 pool 与主池配额、主库解耦、`PagedBackfill` 串库防护、单批文件 spool、对象存储写入顺序不变量与幂等汇总。
- 测试：读 §7，验收矩阵和不变量断言是硬约束。
- 安全 / 合规：读 §5.3.5（spool PII）、§5.6.3（对象存储鉴权防越权与生命周期）、§10。

| 章节 | 内容 |
|---|---|
| [1. 背景、问题与第一性原理](#_1-背景、问题与第一性原理) | 真实流量画像、10 GB 图片成因校正、三条路径、六个耦合点 |
| [2. 目标、非目标与不变量](#_2-目标、非目标与不变量) | 本设计的硬约束 |
| [3. 现状与源码事实](#_3-现状与源码事实) | 队列、HTTP ingest、Payload 静默丢失、PG schema、对象存储能力、下游读方 |
| [4. 核心模型](#_4-核心模型) | `TraceSpanBuffer`、增强版 `memory`、单批文件 `disk`、天然幂等汇总 |
| [5. 详细设计](#_5-详细设计) | 配置、命名 pool 与主库解耦、单批文件 spool、真批处理、ack、**轻量对象存储引用**、专用 PG、失败矩阵 |
| [6. 可观测性](#_6-可观测性) | spool、对象存储、pool、写入延迟、主库解耦、告警 |
| [7. 测试与验收](#_7-测试与验收) | 单测、集成、混沌、E2E、验收矩阵 |
| [8. 备选方案与取舍](#_8-备选方案与取舍) | memory / WAL vs 单批文件 / 对象存储引用 / 专用 PG / Kafka |
| [9. 分阶段实施](#_9-分阶段实施) | P0 / P1 / P2 / P3 的退出条件 |
| [10. 风险](#_10-风险) | 连接数、跨库串库、对象存储一致性、PII、切库冲击面 |
| [11. 关键决策与未决事项](#_11-关键决策与未决事项) | 需要用户拍板的 D1–D16（v0.6） |
| [附录 A：需求与治理](#附录-a-需求与治理) | 用户原文、需求追踪、文档治理 |
| [附录 B：源码事实](#附录-b-源码事实) | 设计时核对的文件与行号 |
| [附录 C：Review 与修改历史](#附录-c-review-与修改历史) | v0.1 → v0.2 → v0.3 → v0.4 → v0.5 → v0.6 修订记录 |

## 1. 背景、问题与第一性原理

### 1.1 物理流量与存储画像（第一性原理基线）

架构选择必须服从系统的真实物理量级，而不是套用高吞吐日志系统的模板：

| 指标 | UAT 实测值（多源交叉核对） | 工程含义 |
|---|---|---|
| `app.spans` 体积与行数 | **19 GB / 181,702 行 / 9 天**（约 2.1 GB/天） | 平均仅 **~0.23 spans/s**（突发数十/s），但单行均值高达 **~105 KB**（大文本/工具输出/历史超大内联载荷） |
| `app.trace_payloads` 体积与行数 | **~10 GB / ~20,124+ 行**（Mongo 历史回填 20,077 行 / 8.11 GB + 切流新增；注：OOM 报告中的“290 行”系 `pg_stat_user_tables` 未 ANALYZE 的过期估算） | 单张图均值 **~450 KB**（非 35 MB）；真正占满 10 GB 的原因是**多轮对话按 `trace_id` 跨 Trace 反复重复存储 + Base64 文本 +33% 膨胀且 TOAST 不可压缩 + 30 天未清理** |
| `app.traces` 体积与行数 | **1.8 GB / 20,002 行** | 约 2,200 traces/天（~0.025 traces/s），单行均值 ~90 KB |
| 全部核心业务表合计 | **< 1 GB**（`chat_messages` 381 MB、`agent_runs` 184 MB、`hub_calls` 144 MB、`users` 248 KB） | **Trace 三张表占主 PG 总空间的 97%+** |
| 字节预算生效后队列深度 | 11-05 至今最大 **24** | 稳态下内存队列几乎为空，真正威胁来自大对象存储膨胀与下游抖动/宕机 |

**为什么消息里的图片能在 `app.trace_payloads` 堆出 10 GB？**
1. **跨 Trace 完全不去重**：表主键是 `PRIMARY KEY (trace_id, blob_hash)`（`V35__traces.sql:48-54`）。UAT 45.8% 的活跃会话含内联图片（均值 9.5 MB、P90 25.8 MB），且 `InlineImagePruner` 不回写 `agent.getMessages()`、`Compression` 不清 `NodeMessages.history`。多轮对话里每一轮产生新 `trace_id`，旧图片就随 `request.messages` 被再存一份完整副本。
2. **Base64 文本 +33% 且 PG TOAST 压不动**：`content TEXT` 直接存 `data:image/...;base64,...`，高熵图片经 Base64 后 pglz/lz4 几乎零压缩率，全量写 WAL、占磁盘与 page cache。
3. **全量历史回填 + 30 天留存**：切 PG 时从 Mongo 回填了 8.11 GB 历史图片，叠加浏览器截图/生图/多模态对话持续写入。

**核心推论**：
1. **把大图片（10 GB）和超大 Span 文本（19 GB）从 PG 移到已有的对象存储，PG 只留元数据与轻量引用**，是比直接买第二套 PG 更治本、成本低一个数量级的解法。
2. 针对 ~0.23 spans/s 的低频流，**复杂的多记录二进制 WAL 存储引擎不是最优解**；优先用简单机制吃掉 95% 的真实故障（503 + CLI 重试、优雅 drain、天然幂等、修复 payload 静默吞异常），再把磁盘缓冲做成极简的单批独立文件。

### 1.2 三条 trace 写入路径

| 路径 | 触发线程 | 当前行为 | 故障时发生什么 |
|---|---|---|---|
| 进程内 OTel | `span.end()` 的调用线程；`onEnd` 只做字节估算与入队 | 10,000 条 / 64 MiB / 单条 1 MiB 上限；2 个 worker 同步写 PG；无重试；`shutdown()` 不 drain | 主流程不阻塞；PG 抖动或滚动重启时直接丢 span；`TracePayloadStore` 写库失败还静默吞异常丢图 |
| OTLP HTTP | `POST /v1/traces`、`POST /api/public/otel/v1/traces` 的 HTTP 线程 | `OTLPIngestService.ingest` 在同一线程逐 span 写 PG（7–10 RTT/span）；任何异常返回 **400** | OTel exporter 把 400 当作不可重试（可重试为 429/502/503/504），整批永久丢弃 |
| CLI / SDK HTTP | `POST /api/ingest/spans`、`POST /api/traces/ingest` 的 HTTP 线程 | `IngestService.ingest` 在同一线程逐 span 写 PG；任何异常返回 **400** | CLI（`HttpTraceUploader`）只记 debug 日志、**不重试**；瞬时抖动即永久丢弃 |

源码事实：`LocalSpanProcessor.java:44-54, 256-295, 308-316`；`OTLPController.java:29-39`；`IngestController.java:38-46, 53-65`；`HttpTraceUploader.java:177-198`；`TracePayloadStore.java:227-232`。详见附录 B。

### 1.3 六个双向耦合点

| 耦合 | 方向 | 机制与后果 | 证据 |
|---|---|---|---|
| 共享连接池 | 旁路 → 主流程 | 所有 `Pg*` store 共用未命名 `Database`（默认 `5..50`、`timeout=15s` 同时作用于 query/socket/checkout）；trace 写慢会占连接 | `DatabaseImpl.java:64-75, 161-165`；`PostgresModule.java:28-34` |
| PG 存储 / IO / DDL | 旁路 → 主流程 | Trace 占主库 97%+ 体积（~31 GB，含 10 GB Base64 图片与 19 GB 大文本 Span）；19 GB `spans` 非 `CONCURRENTLY` 建索引持 SHARE lock，抢占 page cache/WAL/autovacuum 内存 | OOM 分析 §3.3、§3.4、§4.6；`design-mongo-decommission.md:198` |
| 堆与大对象放大 | 旁路 → 主流程 | 无字节上限时队列积压曾把 4 GiB 堆顶到 99.83%；字节预算已修复队列，但单条含图请求仍可达 12+ MB | Heap Review P2 / P3；`TracePayloadStore.java:36` |
| 请求线程同步写 | 旁路 → HTTP worker | 远程 OTLP/CLI ingest 在 HTTP 线程逐 span 同步写 PG，耗时随 span 数与 PG 延迟线性放大 | `OTLPController.java:29-39`；`IngestService.java:115-117` |
| **Ingest 反向依赖主库** | **主流程 → 旁路（及反向放大）** | `OTLPIngestService` 每条 span 同步读/写主库（`chatSessionStore.get`、`agentRunStore.claimTraceId`、`modelPricingService.resolve`→`gatewayModelStore`）；主库抖动会卡死 trace（即使有专用 trace PG），trace 重试又反打主库 | `OTLPIngestService.java:88-92, 388-391, 432-437` |
| 故障语义放大 | 瞬时故障 → 永久丢失 | 服务端所有异常返回 400、CLI 不重试、`TracePayloadStore.store()` 吞掉 DB 异常静默把图片换成占位符 | `OTLPController.java:36-39`；`HttpTraceUploader.java:192-194`；`TracePayloadStore.java:229-231` |

### 1.4 事故证据校正

- **P3（10-28 ~ 11-04 堆打满）**：`span_ingest_depth` 打满 10,000，与 `heap_after_gc` 相关性 `r=0.8418`，在 `sessions_active=0` 时把 4 GiB 堆顶到 **99.83%**。11-04 字节预算修复后队列峰值降至 24。
- **UAT 11-23 12:03 PG OOM（2 GiB）**：`postgresql-1` 在 2 GiB limit 下达到 99.96%，触发 CNPG failover；`04:03:06–04:03:22 UTC` 共 **16 秒 `08001 Connection refused`**。此类短时切换完全可以通过有界内存重试 + HTTP 503 吸收。
- **UAT 11-23 19:38 事件（校正说明）**：19 条 `08006` 错误（含 7 条 `http:post:/api/traces/ingest` 与 1 条 session message）的**直接根因是人为 `SELECT ... FOR UPDATE` 锁住 `app.users` 行 + `ApiUserQuotaService` 同步锁行触发 15s 超时**（OOM 分析 §4.2–§4.4），**不是 trace 连接池耗尽拖垮主流程**。但同日 19:28 在 19 GB `spans` 上旁路建索引（非 `CONCURRENTLY`）说明：若不把 31 GB 的大载荷从 PG 抽离，观测表对主库的 DDL/IO/autovacuum 串扰会持续放大。

### 1.5 按失败模式拆分：哪些会伤主流程，哪些只丢 trace

| 失败模式 | 是否伤主流程 | 今天的机制 | 本设计落点 |
|---|---|---|---|
| HTTP 请求线程阻塞 | 是 | 远程 ingest 在 HTTP 线程逐 span 写 PG | §5.4（批量）+ §5.5（503 / `disk` 异步） |
| 堆 / GC 失控 | 是 | `LocalSpanProcessor` 已有 64 MiB / 1 MiB 字节预算 | §5.1 / §5.5（保持预算，对齐多图请求上限） |
| 共享 PG pool 耗尽 | 是 | 所有 Pg store 共用默认 5–50 pool | §5.2（独立 `db("trace")` 1..4 + 启动连接预算校验） |
| 主库抖动 ↔ Trace 互相放大 | 是 | `OTLPIngestService` 同步读主库；重试会反打主库 | §5.2.4（解耦主库读取，主库写入降级） |
| PG 存储/TOAST/IO/DDL 膨胀 | 是 | Trace 占 97%+ 体积（10 GB 图片 + 19 GB 大文本 Span） | **§5.6（对象存储轻量引用）** + §5.7（可选专用 PG） |
| 短时 PG 抖动 / Failover（秒~分钟） | 共享 PG 时是 | 进程内无重试直接丢；HTTP 返 400；CLI 不重试；payload 吞异常 | §4.3（内存重试）+ §5.4 + §5.5（503 + CLI 重试） |
| 滚动重启（SIGTERM） | 否（丢 trace） | `shutdown()` 不 drain | §5.4.2（`STAGE_5` 有界 drain） |
| 容器崩溃 / OOM kill | 否（丢 trace） | 无本地持久层 | §5.3（显式挂载 `emptyDir`/PVC 开启 `disk`） |
| Pod 删除 / 节点丢失 | 否（丢 trace） | 无跨 Pod 持久层 | §4.5 / §9.4（仅在测量需要时上外部队列） |

## 2. 目标、非目标与不变量

### 2.1 目标

1. **生产端不阻塞主流程**：`LocalSpanProcessor.onEnd` 永远不做同步 PG/磁盘/对象存储写；远程 HTTP ingest 具备明确可重试失败语义（503/500），CLI 客户端补齐有限重试。
2. **PG 只存元数据与轻量引用（治本减负）**：有对象存储时，图片以原始二进制按月内容寻址（跨 Trace 去重）写入 `ObjectStorageService`，超大 Span `input`/`output` 按阈值 gzip 卸载到对象存储，PG 中仅保留轻量引用与鉴权映射；无对象存储时自动回退 PG 内联，对体验用户零门槛。
3. **默认一套 PG，双向解耦且控制连接预算**：同一 JDBC URL 上配置命名 `db("trace")` 连接池（`1..4`，主池默认保持 50 + 启动连接预算校验）；切断 ingest 热路径对主库的同步依赖。
4. **默认 `memory` 足够抗日常故障，`disk` 显式开启且极简可靠**：默认 `memory` 带字节预算 + 退避重试 + `STAGE_5` drain；配置挂载 `emptyDir`/PVC 后启用单批文件 `disk` spool 抗容器重启与长时 PG 宕机。
5. **写入天然幂等、无静默丢失**：span `ON CONFLICT DO NOTHING`；trace totals 改为按 `trace_id` 幂等重算；对象存储写入先于 PG 提交，遇瞬时异常向上传播触发重试，杜绝悬空引用与静默丢图。
6. **专用 PG 纯配置切换、影响面透明**：明确列出受影响的下游读方与最小汇总迁移方案，支持回滚。

### 2.2 非目标

- 不承诺绝对零丢失或 exactly-once；只承诺按失败模式定义清晰预算的 at-least-once + 幂等去重。
- 不做全局 span 排序；按 `traceId` 分片保证同一 trace 内顺序。
- **不做历史图片回填以外的大规模数据搬迁**：历史 10 GB 图片采用有界、可暂停、可断点续跑的回填 job 迁往对象存储（D14）；不迁移原始 `app.spans` / `app.traces` 到专用 PG，不做 dual-read / dual-write（切专用 PG 时仅建议一次性同步极小的日统计汇总表）。
- 不改变 Design B 的业务上限（256 KB/span 截断、8 MB/trace、2 MB hydrate）和对象存储归档包格式。
- 不解决 `ApiUserQuotaService` 的 `app.users` 行锁问题（由 OOM 分析单独跟进）。

### 2.3 不变量（硬约束）

1. **主路径不阻塞**：`LocalSpanProcessor.onEnd` 永远不做同步 PG、磁盘或对象存储 I/O；HTTP ingest 只做解析 + 入 buffer，入队成功即 200/202，**任何模式都不得在 HTTP 线程同步写 PG**；`disk` 模式只做有界等待落盘；任何模式均不得持有跨请求锁。
2. **资源双向隔离**：trace 有独立 `Database`、独立 pool、独立 consumer；trace pool 饱和不得借用主池；**总连接数（主池 + trace 池）不得超过当前环境基线预算**（启动期校验）；主库抖动不得导致 trace 重试风暴反打主库。
3. **有界且自洽的预算**：hand-off 队列、单记录上限、spool 字节/文件数、batch 大小、重试次数均有上限；且 **`handoff.bytes >= batch.bytes >= maxRecordBytes`，`maxRecordBytes <= 9 MiB`（core-ng `maxEntitySize=10 MB`）**；更大 HTTP 请求由客户端拆分，或显式提高 HTTP 上限并单独评估。
4. **不允许静默消失**：一条记录（含其图片与外置 body）要么完整提交（delivered），要么进入 dropped/poison 计数（带 reason 与 bytes）；**图片或大文本写入对象存储/DB 遇到可重试异常必须向上传播触发重试，不得静默降级为占位符**。
5. **先对象存储、后 PG 引用（无悬空指针）**：外置图片或 Span body 时，必须先确认 `ObjectStorageService.uploadObject` 成功，再将轻量引用写入 PG；绝不允许 PG 已落库引用但对象存储中无对应对象。
6. **哈希域不混用**：`ref_hash = sha256(dataUrl)` 只用于 `coreai-image://`、`trace_payloads.blob_hash` 与 `TracePayloadController`；`object_hash = sha256(rawBytes)` 只用于对象存储 CAS 键。禁止用 rawBytes 哈希生成 ref，或反之。
7. **共享 CAS 删除必须按 `storage_key` 引用感知**：图片对象跨 Trace 共享，禁止仅按对象 `LastModified` 删除；由归档删除 `DELETE ... RETURNING storage_key` 驱动，按 `WHERE storage_key = ? LIMIT 1` 确认零引用后才删对象（68 天 Lifecycle 仅兜底崩溃孤儿）。Layer 2 的 per-span body 随归档删 span 同步删除。
8. **鉴权不因全局去重而降级**：跨 Trace 全局去重（按对象哈希）不得允许用户越权访问他人图片；读取端必须先验 `traceAccessControl.canRead(trace, userId)`，再验 PG 轻量引用表确认 `(trace_id, blob_hash)` 归属关系。
9. **天然幂等与完整重放**：`trace_id`、`span_id`、`(trace_id, blob_hash)` 唯一；对象存储按内容寻址/确定性键幂等覆盖；trace token/cost 通过按 `trace_id` 聚合 `app.spans` 幂等重算；`upsertTrace` 与 `linkAgentRun` 不得因 `span` 已存在而被跳过。
10. **无跨 DB 事务串库**：任何事务内不得混用未命名主库与 `@Named("trace")` DB；全部 5 个 trace 迁移服务（含 3 个 `PagedBackfill` 子类）必须对齐数据源边界。
11. **单一写入者（`disk` 模式）**：每个 spool 目录由 `spool.lock` 保护，同一时刻只有一个进程拥有写权。
12. **失败隔离与可回滚**：trace DB、对象存储、spool 故障不得让 LLM 调用、session 写入、SSE 流失败；所有新开关均可独立回退且读路径保持向后兼容。
13. **对象键月份冻结**：新写入与历史回填只写当前 UTC 月的 `storage_key`；已关闭月份的 key 视为只读。引用感知 GC 只删除“已关闭月份 + PG 零引用”的对象，当月 key 一律不删（交给 Lifecycle 兜底），避免 `exists → 对象删除 → PG 写入` 的删写竞态。

## 3. 现状与源码事实

### 3.1 进程内 span 路径

| 事实 | 代码 |
|---|---|
| ingest 队列上限 10,000 条 / 64 MiB / 单 span 1 MiB；配置只能调低 | `LocalSpanProcessor.java:44-46, 63-71` |
| span（2 线程）与 trace 创建（1 线程）分属两个 `ArrayBlockingQueue` executor | `LocalSpanProcessor.java:48-54, 120-129` |
| `onEnd` 估算字节并 `reserve`，超限 drop-newest + 计数，不阻塞调用线程 | `LocalSpanProcessor.java:100-118, 256-295` |
| 写入 PG 失败仅 `LOGGER.warn`，**无重试**；`shutdown()` 只置标志、`forceFlush()` 为 no-op，**无 drain** | `LocalSpanProcessor.java:284-286, 308-316` |

### 3.2 HTTP ingest、Payload 与现有对象存储能力

- **OTLP / CLI 全部异常返 400**：`OTLPController.receive` 与 `IngestController` 统一返回 400（`OTLPController.java:29-39`；`IngestController.java:38-46, 53-65`）。OTel exporter 不重试 400；CLI `HttpTraceUploader` 收到非 200 仅记日志不重试（`HttpTraceUploader.java:191-195`）。
- **逐 span 7–10 次串行 DB RTT**：`OTLPIngestService.processSpan` 每次串行调用主库与 trace 库（`OTLPIngestService.java:74-202, 210-268`），且无重复键 catch。
- **`TracePayloadStore.store()` 吞掉 DB 异常**：`catch (RuntimeException e)` 返回 `false`，调用方 `Compactor.compact` 随即把图片永久替换为 `[image omitted from trace: ... bytes]`，导致瞬时 DB 故障变成**静默永久丢图**（`TracePayloadStore.java:227-232, 254-264`）。
- **合法多图请求体积远超 8 MiB**：`TracePayloadStore.MAX_DATA_URL_LENGTH = 12 MB`（`:36`），`IngestRequest.payloads` 可携带多张图片（`IngestRequest.java:16`）。
- **对象存储与按需读图端点已就绪**：
  - `ObjectStorageService` 已抽象 Azure Blob / MinIO，现成提供 `uploadObject(container, blobName, byte[], contentType)`、`downloadObject`、`exists`、`deleteObject`、`generateDownloadCredential`（`ObjectStorageService.java:13-52`）；
  - `ObjectStorageServiceResolver` 已统一解析 `artifactContainer()`（私有容器，被 `TraceArchiveService` 复用，`ObjectStorageServiceResolver.java:87-94`），未配置对象存储时 `resolve()` 返回 `null`；
  - `TracePayloadController` 已上线受权读图端点 `GET /api/traces/:traceId/payloads/:hash`，校验 `TRACE_VIEW` 权限与 `traceAccessControl.canRead` 后直接返回原始图片 bytes（`TracePayloadController.java:25-52`）；
  - `TraceService.spans()`（列表/时间线）本就不查 `input`/`output` 列（`TraceService.java:247-250`），仅详情页 `span()` / `getWithPayload()` 才读 payload（`:241-258`）。

### 3.3 存储、迁移与下游读取面

- **唯一索引齐备**：`spans_span_id_uidx`（`V32__spans.sql:33`）、`traces_trace_id_uidx`（`V35__traces.sql:33`）、`trace_payloads` 主键 `(trace_id, blob_hash)`（`V35__traces.sql:48-54`）。
- **5 个 Trace 迁移服务（重点隐患）**：除 `SpanMigrationService` 与 `TraceMigrationService` 外，还有 **`TraceDailyStatsMigrationService`、`AnalyticsDailyStatsMigrationService`、`TracePayloadMigrationService`**。后三者继承 `PagedBackfill`，父类注入未命名主库 `Database` 并在 `database.beginTransaction()` 内调用 trace store——若切命名 DB 时漏改它们，会直接触发 static ThreadLocal 跨库串库。
- **下游读方远不止 Trace Viewer**：除 `TraceService` / `TraceArchiveService` 外，还有 `StaleRunCleanupService`、`CostAlertService`、`AdminAnalyticsService`、`ApiUserUsageService`、`ProjectQueryService`、`ProjectStatsQueryService`、`ForYouService`、`LlmMetricsService`、`AgentMemoryConsolidationJob`、`AgentMemoryService`、`SessionShareTraceService`。

### 3.4 配置与部署事实

- `PostgresModule` 只配置未命名 `db()`；`StartupDependencyCheck` 只探测未命名 `Database`（`ServerApp.java:174`；`StartupDependencyCheck.java:36-42`）。
- core-ng 仅对 `sys.properties` 中**已声明**的 key 做环境变量覆盖；`.` 转 `_` 并大写（`PropertyManager.java:18-55`）。当前 `sys.trace.store.mode` 未在 `sys.properties` 声明。
- UAT 为 2 副本 `-Xmx4096m` / 6 GiB limit，UID 1001 运行、无 volume（`Dockerfile:7, 16`），PG `max_connections=200`（Dev 仅 `100`）。

## 4. 核心模型

### 4.1 分层

```
producer (LocalSpanProcessor.onEnd / HTTP controller)
   │  in-process: non-blocking offer()
   │  HTTP (memory): offer() → 200/202；满则 503（不在 HTTP 线程写 PG）
   │  HTTP (disk):   offerAndAwait() 等单批文件落盘（200/202 / 503）
   ▼
TraceSpanBuffer（memory [默认] | disk [显式卷 opt-in] | external [预留]）
   │  memory: 有界双优先级队列（64 MiB）+ 退避重试 + STAGE_5 drain
   │  disk:   hand-off 队列 → spool writer 原子写独立单批文件 → ack 即 unlink
   ▼
TraceIngestConsumer（默认 2 workers，按 traceId 哈希分片）
   │  1. 主库解耦 enrichment（pricing 缓存 / span attr / best-effort claim）
   │  2. ObjectStorageService 幂等 PUT（图片原始二进制 + 超阈值 span body gzip）
   │  3. PG 轻量写入：trace_payloads 轻量引用 + 批量 span INSERT ON CONFLICT（只含引用）
   │  4. PG 批末按去重 trace_id 幂等重算 trace totals + root span upsertTrace（不门控）
   ▼
ObjectStorageService（大载荷事实存储）  +  trace Database（@Named("trace")，纯元数据 + 轻量引用）
```

### 4.2 `TraceSpanBuffer`（提案）

```java
public interface TraceSpanBuffer extends AutoCloseable {
    /** In-process non-blocking offer; false means rejected (full / oversize / closed). */
    boolean offer(TraceBufferRecord record);

    /** HTTP disk mode: true only after the spool file is atomically committed (rename); false on timeout/full/error. */
    boolean offerAndAwait(TraceBufferRecord record, Duration timeout);

    /** Polls a batch up to maxRecords / maxBytes (meta priority before data); waits up to maxWait. */
    List<TraceBufferRecord> poll(int maxRecords, long maxBytes, Duration maxWait);

    /** Called only after ObjectStorage + PostgreSQL commit succeeds (or record moved to poison). */
    void ack(TraceBufferRecord record);

    /** Called on retryable failure to re-enqueue / backoff without blocking other traces. */
    void nackRetryable(TraceBufferRecord record, Duration backoff);

    /** Called on permanent failure; isolates only this record/batch. */
    void moveToPoison(TraceBufferRecord record, String reason);

    BufferStats stats();

    /** Graceful shutdown: stops accepting, drains within timeout, releases resources. */
    void drainAndClose(Duration timeout);

    @Override
    default void close() {
        drainAndClose(Duration.ofSeconds(10));
    }
}
```

`TraceBufferRecord`（提案）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | String | 内存单调 seq 或磁盘文件名，用于精确 `ack` / `nack` / `poison` |
| `priority` | `META` / `DATA` | `TRACE_STARTED` 为 `META`（优先消费），其余为 `DATA` |
| `type` | `TraceBufferRecordType` | `TRACE_STARTED` / `SPAN` / `OTLP_REQUEST` / `INGEST_REQUEST` |
| `traceId` | String | 分片路由键（保证同一 trace 落到同一 consumer worker） |
| `producedAt` | long | 生产时刻 epoch ms（仅用于 age 监控） |
| `payload` | byte[] | HTTP 原始 protobuf/JSON 或 `TRACE_STARTED` JSON；与 `span` 二选一 |
| `span` | ReadableSpan | 进程内 `SPAN`：`onEnd` 仅传引用，序列化延后到 writer/consumer 线程 |
| `authUserId` / `source` | String | 仅 `INGEST_REQUEST`：保留服务端鉴权覆盖与来源 |
| `bytes` | long | 近似字节数，用于预算扣减 |
| `attempts` | int | 重试次数（有上限或时间窗） |

### 4.3 `memory` 实现（默认推荐）

- **有界双队列**：`META`（`TRACE_STARTED`，独立 8 MiB / 2,000 条）+ `DATA`（默认 **64 MiB** / 10,000 条），drop-newest + 计数。
- **有界指数退避重试**：PG 或对象存储短时抖动/failover（如 CNPG 16s 切换）时，失败记录按指数退避（200ms → 500ms → 1s → 2s → 5s）留在内存中重试，不再直接丢弃。
- **`STAGE_5` 优雅关闭 drain**：在 `DBConfig`（`STAGE_6`）关闭前，停止接收并在 `shutdown.timeout`（10s）内尽量排空。
- **HTTP 路径语义**：HTTP OTLP / CLI 不再同步写 PG；解析后**入 buffer 成功即 200/202**（memory/disk 一致），buffer 满/不可用返回 **503** 由客户端/CLI 重试。trace 查询接受秒级最终一致，取消“200 = 已提交 PG”的强读己之写契约。
- **丢失预算**：短时抖动在 64 MiB 内（按 0.23 spans/s 可抗数十分钟）**零丢失**；滚动重启在 PG 可用时**零丢失**；SIGKILL / OOM kill / 长时宕机超 64 MiB 丢内存队列并计数。

### 4.4 `disk` 实现（显式卷 opt-in，单批独立文件模型）

**弃用 v0.1 自定义多记录二进制 WAL Segment 的原因**：日均 ~20k spans 下自研存储引擎过度设计；单文件多记录坏 1 字节就 Quarantine 整个 64 MiB 段导致丢失半径过大；且单 offset checkpoint 物理上无法支持优先消费排在后面的 `META` 记录。

**Per-Batch Independent Spool Files（每批一个独立文件）**：
- 进程内 `SPAN` 按 `flush.interval.ms`（500ms）/ `batch.size` / `batch.bytes` 聚合成单批次文件；HTTP `OTLP_REQUEST` / `INGEST_REQUEST` 与 `TRACE_STARTED` 各自落成一个独立文件。
- 写 `tmp/<seq>.tmp`（magic + version + CRC32C + header + payload）→ 按 `fsync` 策略落盘 → 原子 `ATOMIC_MOVE` 到 `meta/` 或 `data/`。
- consumer 优先扫 `meta/` 再扫 `data/`，提交成功后**直接 `Files.deleteIfExists(file)` 即完成 `ack`**——**无 checkpoint 文件、无尾部 truncate、无 compaction**；单文件损坏/永久错仅移该文件到 `poison/`。
- 仅在显式配置可写 `sys.trace.spool.dir`（如 K8s `emptyDir`/PVC）时生效，绝不默认静默写 `/tmp`。

### 4.5 `external` 实现（预留）

Kafka / Azure Event Hubs；按 `traceId` 分区；PG 提交后 commit offset；仅在 P3 触发条件全部满足时实现（§9.4）。

### 4.6 天然幂等模型

| 对象 | 幂等键 | 写入方式 | 重放 / 崩溃恢复行为 |
|---|---|---|---|
| 对象存储图片 Blob | `{prefix}/trace-blobs/{YYYY-MM}/{object_hash}` | 先查本地 LRU / `exists()`，不存在则幂等 PUT 原始二进制 | 重放完全无害；同月跨 Trace 100% 去重；`ref_hash` 仍按 dataUrl 计算 |
| 对象存储 Span Body | `{prefix}/trace-bodies/{YYYY-MM}/{traceId}/{spanId}.{in\|out}.json.gz` | 确定性键幂等 PUT gzip 字节 | 重放覆盖相同内容，无害 |
| Trace 创建 | `trace_id` | `insertIfAbsent` + `backfill` | 已存在则安全跳过或补齐空字段 |
| Span | `span_id` | `INSERT ... ON CONFLICT DO NOTHING`（批量） | 重复行静默忽略，不中断批次 |
| PG 轻量 Payload 引用 | `(trace_id, blob_hash)` | `INSERT ... ON CONFLICT DO NOTHING` | 重复写入无害 |
| **Trace token/cost 汇总** | **`trace_id`（派生自 `app.spans`）** | **批末按去重 `trace_id` 从 `app.spans` 聚合重算 `UPDATE app.traces`** | **100% 幂等！任意重放、部分崩溃结果精确一致；消灭 `inserted` 门控、对账 job 与跨 DB 事务** |
| Root span 收口（`upsertTrace`） & `linkAgentRun` | `trace_id` / `run_id` | 幂等条件更新，**不受 `spanInserted` 门控** | 即使上次在 `saveSpan` 后崩溃，重放仍能将 trace 收口为 `COMPLETED/ERROR`，不被 `StaleRunCleanupService` 误杀 |

### 4.7 丢失预算总表

| mode / 存储 | 短时 PG/Blob 抖动（≤分钟） | 长时间宕机 | 优雅重启（SIGTERM） | SIGKILL / OOM | 容器重启 | Pod 删除 | 超预算 |
|---|---|---|---|---|---|---|---|
| `memory`（**默认**） | 64 MiB 内**不丢**（退避重试） | 超 64 MiB 丢新 | 下游可用时**零丢失**（`STAGE_5` drain） | 丢内存队列 | 丢内存队列 | 丢 | drop-newest |
| `disk` + `emptyDir`（FBR 推荐开启） | **不丢** | spool 预算内**不丢** | **零丢失**（drain 或留卷重放） | ≤ hand-off（进程内） | **不丢**（重启重放） | 丢 | `stopAccepting`（不删未 ack） |
| `disk` + PVC（P2 评估） | **不丢** | spool 预算内**不丢** | **零丢失** | ≤ hand-off | **不丢** | **不丢**（新 Pod 拿锁接管） | `stopAccepting` |
| `external`（P3 预留） | **不丢** | retention 内**不丢** | **不丢** | **不丢** | **不丢** | **不丢** | lag > retention 丢 |

## 5. 详细设计

### 5.1 配置模型

#### 5.1.1 优先级与命名规则

core-ng 优先级：环境变量 > `-D` 系统属性 > `sys.properties`。**仅已在 `sys.properties` 声明的 key 才会读取环境变量**（`PropertyManager.java:18-35`），映射仅将 `.` 转为 `_` 并大写（`:44-55`）。所有新键统一使用小写点分段并预先写入 `core-ai-server/src/main/resources/sys.properties`。

#### 5.1.2 配置表（提案，v0.6）

| key | 默认值 | env | 说明 |
|---|---|---|---|
| `sys.db.pool.min` | `5` | `SYS_DB_POOL_MIN` | 主库 pool 最小连接 |
| `sys.db.pool.max` | `50`（core-ng 默认，不默认砍半） | `SYS_DB_POOL_MAX` | 主库 pool 最大连接；Dev 等 `max_connections` 小的环境用显式配置（如 45），不要改代码默认 |
| `sys.db.pool.budget.enabled` | `true` | `SYS_DB_POOL_BUDGET_ENABLED` | 启动时把主池收敛到单 pod 份额 `(max_connections - reserve) / (replicas + 1)`（见 5.2.3 的 surge 预算）；`false` 关闭收敛，完全按配置值建池 |
| `sys.trace.store.mode` | `auto` | `SYS_TRACE_STORE_MODE` | 已在代码使用但未声明；本次补声明 |
| `sys.trace.db.url` | 空 | `SYS_TRACE_DB_URL` | 空 = 继承 `sys.db.url`（同库独立 pool）；非空 = 专用 PG |
| `sys.trace.db.user` | 空 | `SYS_TRACE_DB_USER` | 空 = 继承 `sys.db.user` |
| `sys.trace.db.password` | 空 | `SYS_TRACE_DB_PASSWORD` | 空 = 继承 `sys.db.password`；生产来自 Secret |
| `sys.trace.db.pool.min` | `1` | `SYS_TRACE_DB_POOL_MIN` | trace pool 最小连接 |
| `sys.trace.db.pool.max` | `4` | `SYS_TRACE_DB_POOL_MAX` | trace pool 最大连接（0.23 spans/s 下 2..4 足够；8 属过度） |
| `sys.trace.db.timeout.seconds` | `10` | `SYS_TRACE_DB_TIMEOUT_SECONDS` | query / socket / checkout 共用 |
| `sys.trace.db.schema.check` | `true` | `SYS_TRACE_DB_SCHEMA_CHECK` | 启动检查 trace 五张表是否存在 |
| `sys.trace.db.conn.budget.replicas` | `2` | `SYS_TRACE_DB_CONN_BUDGET_REPLICAS` | 启动期连接预算校验的副本数；`(main+trace)*replicas + reserve <= max_connections`，不满足则 WARN/可配 fail |
| `sys.trace.db.conn.budget.reserve` | `10` | `SYS_TRACE_DB_CONN_BUDGET_RESERVE` | 留给 CNPG/备份/psql 的连接余量；校验失败默认 WARN（Dev 建议 fail） |
| `sys.trace.payload.storage` | **`auto`** | `SYS_TRACE_PAYLOAD_STORAGE` | `auto`（仅 PG trace store + 对象存储可用时走 `object`，否则回退 `db`）/ `object` / `db` |
| `sys.trace.payload.container` | 空 → 复用 `archiveContainer()`（私有 `artifacts` 容器） | `SYS_TRACE_PAYLOAD_CONTAINER` | 存外置图片与大文本的私有容器名（绝不可用 public 容器） |
| `sys.trace.payload.gc.mode` | **`references`** | `SYS_TRACE_PAYLOAD_GC_MODE` | `references`（默认：归档删行 `RETURNING storage_key` 后按 `storage_key` 查零引用再删，无需 `listObjects`；只删已关闭月份 key）/ `lifecycle`（关闭引用感知 GC，仅依赖 68d 原生 Lifecycle；不推荐） |
| `sys.trace.body.offload.enabled` | **`auto`** | `SYS_TRACE_BODY_OFFLOAD_ENABLED` | `auto`（随对象存储启用）/ `true` / `false`；是否外置超阈值 Span `input`/`output` |
| `sys.trace.body.inline.max.bytes` | **`16384`（16 KiB）** | `SYS_TRACE_BODY_INLINE_MAX_BYTES` | 小于此值保留在 PG 内联，超过则 gzip 存对象存储、PG 只留引用 + 预览 |
| `sys.trace.payload.retention.days` | `68`（`archive 30 + 当月最多 31 + 缓冲 7`） | `SYS_TRACE_PAYLOAD_RETENTION_DAYS` | 对象键 Lifecycle 兜底天数（`trace-blobs/`、`trace-bodies/` 前缀）；`references` 模式下只清理 GC 崩溃孤儿，不作为正常删除路径。若归档可能停摆超过 8 天，必须调大（如 98/120）或暂停 Lifecycle |
| `sys.trace.payload.backfill.enabled` | **`auto`** | `SYS_TRACE_PAYLOAD_BACKFILL_ENABLED` | `auto`（PG trace store + 对象存储可用时启用）/ `true` / `false`；历史 `content` → CAS 回填 |
| `sys.trace.payload.backfill.rate.per.second` | `20` | `SYS_TRACE_PAYLOAD_BACKFILL_RATE_PER_SECOND` | 回填限速，避免与 ingest/归档抢对象存储 |
| `sys.trace.ingest.mode` | **`memory`** | `SYS_TRACE_INGEST_MODE` | `memory`（默认）/ `disk`（显式配卷启用）/ `external`（预留） |
| `sys.trace.ingest.handoff.bytes` | `67108864`（64 MiB） | `SYS_TRACE_INGEST_HANDOFF_BYTES` | 内存/hand-off 预算；必须 `>= max.record.bytes` |
| `sys.trace.ingest.max.record.bytes` | **`9437184`（9 MiB）** | `SYS_TRACE_INGEST_MAX_RECORD_BYTES` | 单条 HTTP 请求体上限（原始/解压后均受此约束）；必须 ≤ core-ng `maxEntitySize=10 MB`，更大请求由 CLI/OTLP 拆分 |
| `sys.trace.ingest.batch.size` | `100` | `SYS_TRACE_INGEST_BATCH_SIZE` | 单批最多 span 数 |
| `sys.trace.ingest.batch.bytes` | `16777216`（16 MiB） | `SYS_TRACE_INGEST_BATCH_BYTES` | 单批写入 PG 的字节上限；必须 `>= max.record.bytes`，否则单条 9 MiB 请求永远凑不满一批 |
| `sys.trace.ingest.flush.interval.ms` | `500` | `SYS_TRACE_INGEST_FLUSH_INTERVAL_MS` | 攒批最长等待 |
| `sys.trace.ingest.consumer.threads` | `2` | `SYS_TRACE_INGEST_CONSUMER_THREADS` | 按 `traceId` 哈希分片的消费线程数 |
| `sys.trace.ingest.replay.rate.per.second` | `200` | `SYS_TRACE_INGEST_REPLAY_RATE_PER_SECOND` | 重启重放限速 |
| `sys.trace.ingest.shutdown.timeout.seconds` | `10` | `SYS_TRACE_INGEST_SHUTDOWN_TIMEOUT_SECONDS` | `STAGE_5` 优雅关闭 drain 最长等待 |
| `sys.trace.spool.dir` | 空 | `SYS_TRACE_SPOOL_DIR` | `disk` 模式必须显式指定可写挂载目录，不默认静默落 `/tmp` |
| `sys.trace.spool.max.bytes` | `1073741824`（1 GiB） | `SYS_TRACE_SPOOL_MAX_BYTES` | spool 目录总字节上限 |
| `sys.trace.spool.max.files` | `10000` | `SYS_TRACE_SPOOL_MAX_FILES` | 防止小文件撑爆 inode |
| `sys.trace.spool.fsync` | `file` | `SYS_TRACE_SPOOL_FSYNC` | `file`（默认）/ `none` |
| `sys.trace.spool.disk.full.policy` | `stopAccepting` | `SYS_TRACE_SPOOL_DISK_FULL_POLICY` | `stopAccepting`（默认，绝不删未 ack）/ `dropOldest` |

#### 5.1.3 校验与 fail-fast

| 场景 | 行为 |
|---|---|
| `sys.trace.db.*` 非空，但 trace PG store 未启用（Mongo） | 启动失败，提示需要 `sys.trace.store.mode=pg` |
| 专用 PG 配置后连不上或五张表任一缺失 | 启动失败（`StartupDependencyCheck` + `TraceDbSchemaCheck`） |
| `sys.trace.ingest.handoff.bytes < sys.trace.ingest.max.record.bytes` | 启动失败（配置不变量校验） |
| `sys.trace.ingest.batch.bytes < sys.trace.ingest.max.record.bytes` | 启动失败（单条大记录无法凑批，会永久卡队列） |
| `sys.trace.ingest.max.record.bytes > 9 MiB` | 启动失败（超过 core-ng HTTP `maxEntitySize=10 MB`，请求根本到不了 buffer） |
| `sys.trace.payload.storage=object` 但 trace store 为 Mongo 或未配置对象存储 | 启动失败（显式指定则 fail-fast；`auto` 模式则自动回退 `db` 并记 INFO） |
| `sys.trace.payload.backfill.enabled=true` 但对象存储不可用 / trace store 非 PG | 启动失败（回填前提不满足） |
| `sys.trace.ingest.mode=disk`，但 `sys.trace.spool.dir` 为空 / 不可写 / 锁冲突 | 不阻止主服务启动；记 ERROR + `trace_spool_init_failure_total` 并安全回退 `memory` |
| `sys.trace.ingest.mode=external`（P3 未实现）或非法枚举 | 启动失败 |

### 5.2 命名 datasource、连接池与主库解耦

#### 5.2.1 core-ng 能力与约束核对

- `Module.db("trace")` 创建独立 `DatabaseImpl("db-trace")`，自带独立 `Pool`、独立 `Driver`、独立指标 `pool_db-trace_total_count` / `_active_count`，通过 `@Named("trace") Database` 注入。
- **致命约束（static ThreadLocal）**：`TransactionManager.CURRENT_CONNECTION` 为 **static** ThreadLocal（`TransactionManager.java:18-20`）。在任一 `Database` 事务内调用另一 `Database` 会串用前者连接。严禁任何事务跨越主库与 trace 库。

#### 5.2.2 完整数据源切换清单

| 类 | 访问的表 | 处理 | 备注 |
|---|---|---|---|
| `PgTraceStore` | `app.traces` | `@Named("trace") Database` | |
| `PgSpanStore` | `app.spans` | `@Named("trace") Database` | |
| `PgTraceDailyStatsStore` | `app.trace_daily_stats` | `@Named("trace") Database` | |
| `PgAnalyticsStatsStore` | `app.analytics_daily_stats` | `@Named("trace") Database` | |
| `PgTraceAnalytics` | `app.traces` | `@Named("trace") Database` | |
| `PgTracePayloadRepository` | `app.trace_payloads` | `@Named("trace") Database` | |
| `SpanMigrationService` | `spans` + 迁移游标表 | `@Named("trace") Database` | 专用 PG 时默认 `skip` |
| `TraceMigrationService` | `traces` + 迁移游标表 | `@Named("trace") Database` | 专用 PG 时默认 `skip` |
| **`TraceDailyStatsMigrationService`** | `trace_daily_stats` + 迁移游标表 | **改为使用 `@Named("trace")`（脱离主库事务 `PagedBackfill`）** | 防止 static ThreadLocal 串库 |
| **`AnalyticsDailyStatsMigrationService`** | `analytics_daily_stats` + 迁移游标表 | **同上** | 同上 |
| **`TracePayloadMigrationService`** | `trace_payloads` + 迁移游标表 | **同上** | 同上 |
| **`StartupDependencyCheck`** | `SELECT 1` | **配置独立 `sys.trace.db.url` 时同步探测 trace DB** | 启动 fail-fast |
| `PgPromptTemplateStore` / `PgRuntimeSampleStore` | 共享配置 / 运行时监控 | 保持未命名（主库） | 非 trace 事件表 |

`db("trace")` 需在 `PostgresModule` 重复注册全部 trace 相关 row/view（含 `PgStartupRow`）。

#### 5.2.3 连接池容量预算（不默认收紧主池）

| 环境 | `max_connections` | 主 pool / pod | trace pool / pod | 2 pods 合计 | 余量 / 说明 |
|---|---|---|---|---|---|
| Dev | 100 | **45**（显式配置；默认仍 50） | 4 | **98** | 2 个连接留给 CNPG/psql；默认 50+4=108 会超限，Dev 必须显式配 45/4 |
| UAT | 200 | 50 | 4 | **108** | 92 余量 |
| Prod | 300 | 50 | 4 | **108** | 192 余量 |

> **原则**：不把主池默认从 50 砍到 25；trace pool 2..4 足够（0.23 spans/s）。启动期用 `(main + trace) × expectedReplicas + reserve ≤ max_connections` 校验，Dev 通过环境变量显式配置，而不是改代码默认。
>
> **专用 trace 库时主池单独校验**：`sys.trace.db.url` 非空后 trace pool 打在另一套 PG 上，启动期必须再按 `main × replicas + reserve ≤ max_connections` 校验主库预算（`TraceDbCheck` 的 `main` 预算），否则主池会绕过校验。
>
> **滚动升级要多算一个 surge pod**：`rollingUpdate.maxSurge=1` 时新旧 pod 并存，预算是 `(replicas + 1) × pool + reserve ≤ max_connections`；只有 2 副本 × 主池 50 = 100 刚好等于 Dev 的 `max_connections=100`，下一个 pod 连 Flyway 的一条连接都拿不到（`53300 remaining connection slots are reserved for roles with the SUPERUSER attribute`），滚动升级会卡在 CrashLoopBackOff。Dev 专用 trace 库时建议 `SYS_DB_POOL_MAX=30`（3 × 30 + 10 = 100）。
>
> **主池在建池前自动收敛到单 pod 份额**：只靠校验和文档约束仍然要靠部署方显式配 `SYS_DB_POOL_MAX`，部署没配就会重演上面的死锁。`PostgresModule` 因此在建池前用一条短连接读 `max_connections`，把 `sys.db.pool.max` 收敛到 `(max_connections - reserve) / (replicas + 1)`（trace pool 继承主库时再减 `sys.trace.db.pool.max`，`DbPoolBudget`）：Dev 自动得到 30 并 WARN 打出 `configuredMax/max/replicas/reserve/maxConnections`，UAT/Prod 的 `max_connections` 装得下 50 时保持 50 不变；读不到 `max_connections` 或 `sys.db.pool.budget.enabled=false` 时完全按配置值建池。`TraceDbCheck` 的 `main` 预算校验改用实际建池大小（`MainDbPool`），收敛后不再误报越预算。

#### 5.2.4 切断 Ingest 对主库的双向耦合

| 当前主库调用 | 耦合危害 | 解耦方案 |
|---|---|---|
| `modelPricingService.resolve()`（读主库 `gatewayModelStore`） | 每条 LLM span 依赖主库查询 | 加进程内短 TTL 内存缓存（如 60s，主库故障允许读 stale cache） |
| `chatSessionStore.get(sessionId)`（`resolveSource`） | 每条新 trace 查主库 `chat_sessions` | 进程内生产端直接将 `client.type`/`session.source` 写入 root span attr；外部 OTLP 缺失时 best-effort 查主库，超时降级留空并计 `trace_main_db_enrichment_failures_total`，不触发 span 重试 |
| `agentRunStore.claimTraceId(runId, traceId)` | 写主库 `agent_runs`，失败阻塞 span | 改为 best-effort（短超时 + 独立捕获），不得阻断 span 写入 trace DB |

### 5.3 单批独立文件磁盘 Spool（`disk` 模式，显式 opt-in）

#### 5.3.1 目录布局与单文件格式

```
<sys.trace.spool.dir>/
  spool.lock                         # FileChannel.tryLock，单进程写权
  tmp/                               # 未完成临时文件；启动时清空
    000000000042.tmp
  meta/                              # 高优先级：TRACE_STARTED
    000000000041-1764038400123.rec
  data/                              # 普通优先级：攒批后的 SPAN / OTLP_REQUEST / INGEST_REQUEST
    000000000042-1764038400500.rec
  poison/                            # 单文件隔离：CRC 损坏或永久错误
    000000000039-1764038399000.rec
```

文件格式：

```
magic "CAITBF02" (8B) | version u8 | recordType u8 | flags u8 | reserved u8 |
crc32c u32 | producedAt i64 |
traceIdLen u16 | traceId | authUserIdLen u16 | authUserId | sourceLen u16 | source |
payloadLen u32 | payload
```

- 权限：目录 `0700`、文件 `0600`；`crc32c` 覆盖 `version..payload`；`payloadLen > max.record.bytes` 直接拒收计数。

#### 5.3.2 写入、确认、恢复与异常处理

1. **写入（单 writer 线程）**：`TRACE_STARTED` 立即落 `meta/`；进程内 `SPAN` 按 `flush.interval.ms / batch.size / batch.bytes` 攒成单批文件落 `data/`；HTTP 请求整包落 `data/`。先写 `tmp/*.tmp` → `fsync`（默认 `file`）→ 原子 `ATOMIC_MOVE` 后唤醒 `offerAndAwait`。
2. **消费与 `ack`（sharded workers）**：优先扫 `meta/` 再扫 `data/`，按 `traceId` 哈希派发；**提交成功后直接 `Files.deleteIfExists(file)` 即 `ack`**；可重试失败保留文件并记录内存中 `nextRetryAt`，**跳过它继续消费其他 trace 的文件**（无 HOL blocking）。
3. **启动恢复**：拿 `spool.lock`（冲突则计数并回退 `memory`）→ 删 `tmp/` 孤儿文件（计 `trace_spool_orphan_tmp_cleaned_total`）→ 扫 `meta/` + `data/` 按 `replay.rate.per.second` 限速重放。
4. **损坏 / Poison / 磁盘满**：单文件 CRC 坏或 PG 永久错（重试 3 次后）**仅移动该单文件到 `poison/`**；达 `spool.max.bytes` 或 `spool.max.files` 时默认 `stopAccepting`（进程内 drop + 计数、HTTP 503），**绝不删除未 ack 文件**。
5. **K8s 生命周期约束**：不默认写 `/tmp`；FBR 环境显式挂 `emptyDir`（如 `sizeLimit: 2Gi` 配 `spool.max.bytes=1Gi`）才能覆盖容器重启。

### 5.4 真批量写、按 `traceId` 分片与天然幂等消费

#### 5.4.1 Consumer 执行流

```
dispatcher polls pending items (meta first, then data)
  → routes by hash(traceId) % consumer.threads to shard worker (default 2 workers)

worker processes a batch of records (up to batch.size / batch.bytes):
  1. 主库解耦 Enrichment（pricing 走缓存；source 优先取 span attr；claimTraceId best-effort）
  2. 外置大载荷到 ObjectStorageService（§5.6，必须在 PG 写入前完成！）：
     a. 提取图片 data:image/... → 解码为原始二进制；计算 ref_hash=sha256(dataUrl) 与 object_hash=sha256(rawBytes)
        → 按月 CAS 键幂等 PUT（本地 LRU 按 object_hash 跳过重复上传）
        → 替换为轻量引用 coreai-image://<ref_hash>
     b. 若启用 body offload 且 span.input/output > inline.max.bytes (16 KiB)
        → gzip 压缩后幂等 PUT 到 trace-bodies/... → 替换为轻量引用 + 512 B 预览
     ⚠ 对象存储可重试异常必须向上抛出触发重试，严禁静默降级为 [image omitted]！
  3. Trace 创建：对批内去重 traceId 执行 ensureTraceExists（insertIfAbsent + backfill）
  4. PG 轻量引用写入：批量写 app.trace_payloads（trace_id, blob_hash=ref_hash, object_hash, storage_key, content_type, size_bytes；content=NULL；ON CONFLICT DO NOTHING）
  5. Span 真批量写入：spanStore.bulkInsert(spans)（INSERT ... ON CONFLICT DO NOTHING）
  6. Trace 汇总天然幂等重算：对批内去重后的每个 traceId 执行一次聚合 SQL：
       UPDATE app.traces t
       SET input_tokens  = s.input_tokens,
           output_tokens = s.output_tokens,
           total_tokens  = s.input_tokens + s.output_tokens,
           cached_tokens = s.cached_tokens,
           cost_usd      = s.cost_usd,
           updated_at    = now()
       FROM (
         SELECT COALESCE(SUM(input_tokens), 0)::bigint AS input_tokens,
                COALESCE(SUM(output_tokens), 0)::bigint AS output_tokens,
                COALESCE(SUM(cached_tokens), 0)::bigint AS cached_tokens,
                COALESCE(SUM(cost_usd), 0)::double precision AS cost_usd
         FROM app.spans
         WHERE trace_id = ?
       ) s
       WHERE t.trace_id = ?
  7. Root span 收口：对本批所有 root span 执行 upsertTrace（不受 spanInserted 门控）
  8. Backfill：model / providerId 条件补齐（天然幂等）
  9. ack(record)（memory 释放字节；disk 删除文件）
```

> 若整批 `bulkInsert` 遇永久性 SQL 错，worker 自动退化为逐条写入以精准隔离单条坏记录，不误伤同批好记录。

#### 5.4.2 与现有 `LocalSpanProcessor` / Controller 的接线

| 位置 | 改动 |
|---|---|
| `LocalSpanProcessorRegistry` | 注册 `TraceSpanBuffer`（由 `TraceModule` 管理生命周期） |
| `LocalSpanProcessor.onStart` / `onEnd` | 分别构造 `META` `TRACE_STARTED` 与 `DATA` `SPAN` record 并 `offer` |
| `OTLPController` / `IngestController` | 解析错返 **400**；鉴权错 **401/403**；解析后**入 buffer**（memory/disk 一致）：成功 **200/202**、满/不可用 **503** + `Retry-After`；未预期异常 **500**；**任何模式都不在 HTTP 线程写 PG** |
| `TraceModule` | `onStartup` 启动 buffer/writer/consumer；`onShutdown`（`STAGE_5`，早于 `DBConfig` `STAGE_6`）调用 `drainAndClose(shutdownTimeout)` |

### 5.5 生产端 Backpressure、Ack 语义与 CLI 重试

1. **进程内路径**：`onEnd` 永不阻塞、永不抛异常；满则 drop-newest + 计数；`STAGE_5` 优雅关闭 drain。
2. **HTTP ack 契约**：200/202 统一表示“已进入 buffer（memory 队列 / disk 文件）”，不保证毫秒级可查；trace 查询接受秒级最终一致。前端与 E2E 按轮询断言，不得假设 200 后立即可见。
3. **CLI 补齐有限重试（P0）**：在 `core-ai-cli` 的 `HttpTraceUploader.send()` 中增加 **3 次指数退避重试**（500ms / 1s / 2s，仅对 `429/502/503/504` 与 `IOException` 重试，受现有 `FLUSH_TIMEOUT=15s` 约束），改动 <30 行。

### 5.6 Trace / Span 轻量对象存储引用方案（核心治本方案，v0.5 收口 / v0.6 复核补丁）

#### 5.6.1 为什么要分两层外置，能省多少 PG 空间？

| 载荷类型 | 现状（PG 内联） | 外置到对象存储后（PG 仅存引用） | 空间收益（以 UAT 为基准） |
|---|---|---|---|
| **Layer 1：内联图片**（`app.trace_payloads`） | Base64 `TEXT`，按 `(trace_id, blob_hash=ref_hash)` 跨 Trace 重复存，~10 GB / 20k+ 行 | **原始二进制**按月 CAS 键 `{prefix}/trace-blobs/{YYYY-MM}/{object_hash}` 存入私有容器，**跨 Trace 去重**；PG 仅存 ~150–200 B/行引用映射（`blob_hash=ref_hash` + `object_hash/storage_key`） | **PG：10 GB → ~3 MB（降 3,000×）**；对象存储因去 Base64（-25%）+ 跨多轮去重（预计 -60%~-80%），实际仅 ~1–2 GB（估算，需实测） |
| **Layer 2：超大 Span 文本**（`app.spans.input/output`） | 完整 JSON 原文内联在 PG `TEXT`，9 天 19 GB（均值 ~105 KB/行） | `<= 16 KiB` 保留内联；**`> 16 KiB` 经 gzip 压缩**存 `{prefix}/trace-bodies/{YYYY-MM}/{traceId}/{spanId}.{in\|out}.json.gz`，PG 仅存轻量引用 JSON + 512 B 预览 | **PG：19 GB → < 1 GB（降 ~95%）**；对象存储文本经 gzip 压缩率 75%–85%，实际仅 ~3–4 GB 且廉价（估算，需压测验证） |

**战略收益**：PG 从 ~31 GB 的大对象泥潭回归到 **~1–2 GB 的纯结构化元数据与索引库**，单套 PG 即可长期稳定支撑，`shared_buffers` 命中率、autovacuum、备份与索引构建全面恢复健康，显著推迟甚至消除运维第二套 PG 的必要性。

#### 5.6.2 存储布局、引用格式与 Schema 演进

**1. 对象存储路径约定（私有容器，复用 `TraceArchiveService` 环境前缀 `resolveArchivePrefix()`）**：
- 图片二进制（按月内容寻址，跨 Trace 去重）：
  `{envPrefix}/trace-blobs/{YYYY-MM}/{object_hash[0..1]}/{object_hash}`
  （`Content-Type` 设为真实 MIME，如 `image/png`、`image/jpeg`、`image/webp`）
- 超阈值 Span Body（gzip 压缩 JSON）：
  `{envPrefix}/trace-bodies/{YYYY-MM}/{traceId}/{spanId}.in.json.gz`
  `{envPrefix}/trace-bodies/{YYYY-MM}/{traceId}/{spanId}.out.json.gz`
  （`Content-Type: application/json`，`Content-Encoding` 或文件后缀标明 gzip；`YYYY-MM` 取**写入时当前 UTC 月**，不按 trace 起始月，遵守 I13 月份冻结）

> **两个哈希域（关键）**：
> - `ref_hash = sha256(dataUrl)`：`coreai-image://<ref_hash>`、`app.trace_payloads.blob_hash`、`TracePayloadController` 的查询键。**保持现状，不改变**。
> - `object_hash = sha256(rawBytes)`：对象存储 CAS 键，用于跨 Trace 去重。
> - PG 行同时保存 `blob_hash`（ref_hash）与 `object_hash`/`storage_key`；**绝不能用 object_hash 生成 `coreai-image://`，也不能用 ref_hash 当 CAS 键**。

> **为什么按 `{YYYY-MM}` 按月分桶？**
> 1. 同一个月内的多轮会话（99%+ 场景）享受 **100% 跨 Trace 全局去重**；
> 2. 跨月边界最多多存 1 份。
> 3. **但共享 CAS 不能按对象 mtime 删除**：对象可能在本月初写入、被月末 trace 引用。删除必须走引用感知 GC（见 §5.6.5），且 GC 只删**已关闭月份** key、当月 key 不删（见 §2.3 I13）；原生 Lifecycle 只能作为 `retention + 31 + 7 = 68` 天的崩溃孤儿兜底，不能当正常删除路径。

**2. PG 轻量引用表演进（向后兼容 `app.trace_payloads`，一次无锁小迁移）**：

```sql
-- Flyway 迁移提案：扩展现有 app.trace_payloads 以支持轻量对象存储引用
ALTER TABLE app.trace_payloads
    ALTER COLUMN content DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS object_hash   TEXT,
    ADD COLUMN IF NOT EXISTS storage_key   TEXT,
    ADD COLUMN IF NOT EXISTS content_type  TEXT,
    ADD COLUMN IF NOT EXISTS size_bytes    BIGINT;

CREATE INDEX IF NOT EXISTS trace_payloads_object_hash_idx
    ON app.trace_payloads (object_hash) WHERE object_hash IS NOT NULL;
CREATE INDEX IF NOT EXISTS trace_payloads_storage_key_idx
    ON app.trace_payloads (storage_key) WHERE storage_key IS NOT NULL;
```

- **新写入（`storage=object`）**：`content = NULL`，写 `(trace_id, blob_hash, object_hash, storage_key, content_type, size_bytes)`，每行约 **150–200 字节**；
- **旧数据 / 无对象存储降级（`storage=db`）**：`storage_key/object_hash = NULL`，`content` 存 Base64 `dataUrl`（与今天完全一致）。
- `blob_hash` 仍是 `ref_hash`，主键 `(trace_id, blob_hash)` 不变；`object_hash` 只用于 GC 与去重统计。
- `TracePayloadBlob` 增加 `objectHash`/`storageKey` 字段（`data` 可空）；`PgTracePayloadRepository` 的 SELECT/INSERT 同步加列。Mongo 模式不启用 object 引用（见 §5.6.7）。

**3. Span / Trace 内的轻量引用格式**：
- **图片引用（完全复用现状，零破坏）**：`coreai-image://<ref_hash>`（与现有 `TracePayloadStore.REF_PREFIX`、前端渲染、`TracePayloadController` 及 Design B 完全兼容）。
- **超大 Span Body 引用（Layer 2 提案）**：当 `span.input` 或 `span.output` 超过 `sys.trace.body.inline.max.bytes`（16 KiB）时，`app.spans.input` / `output` 存储定长小 JSON：
  ```json
  {
    "$coreai_blob_ref": "coreai-blob://uat-ai/trace-bodies/2026-11/<traceId>/<spanId>.in.json.gz",
    "encoding": "gzip",
    "rawBytes": 184320,
    "compressedBytes": 28410,
    "sha256": "<hex>",
    "preview": "<卸载前由 TracePreviewExtractor.extract(rawInput) 提取的语义摘要（最多 200 字符，如最后一条 user 消息）；output 取前 200–512 字符>"
  }
  ```
  `app.traces.input` / `output` 若超 16 KiB 同理外置（通常 trace input 仅为首条用户消息，绝大多数保持内联）。**读路径必须识别该 ref**：`TracePreviewExtractor` 读 `preview`，`TracePayloadStore.hydrate` 负责下载/解压；列表页不得解析大 body。

#### 5.6.3 写、读、鉴权、归档与生命周期全链路

| 环节 | 行为 | 关键保障 |
|---|---|---|
| **写图片（Layer 1）** | 1. 解析 `data:image/...;base64,...`，解码原始 bytes；计算 `ref_hash = sha256(dataUrl)` 与 `object_hash = sha256(rawBytes)`<br>2. 以**当前 UTC 月** `{YYYY-MM}` 查进程内有界 LRU（如 4,096 条近期 `{YYYY-MM}:{object_hash}`），命中跳过网络上传<br>3. 未命中则 `objectStorage.exists` 或幂等 `uploadObject(container, key, rawBytes, contentType)`<br>4. 写 PG `app.trace_payloads`：`blob_hash = ref_hash`、`object_hash`、`storage_key`、`content = NULL`，`ON CONFLICT DO NOTHING` | **先对象存储，后 PG**；新写入只写当前月 key（I13）；两个哈希域不混用；对象存储瞬时异常向上抛触发重试，不静默丢图 |
| **写大文本（Layer 2）** | 若 `body.length > 16 KiB`：**先调 `TracePreviewExtractor.extract(rawInput)` 提取语义预览**（`output` 取前 200–512 字符）→ gzip 压缩 → `uploadObject` 到 `trace-bodies/...` → 将 `$coreai_blob_ref`（含语义 `preview`）写入 `app.spans`/`app.traces` | 列表/搜索元数据仍在 PG；大文本零 TOAST；保留“最后一条 user 消息”预览语义不退化 |
| **读图片（`TracePayloadController`）** | 1. `@PermissionsRequired(TRACE_VIEW)` + `traceAccessControl.canRead(trace, userId)`<br>2. 按 `(trace_id, blob_hash=ref_hash)` 查 PG（校验归属，防越权枚举全局 object_hash）<br>3. `storage_key != null` → `downloadObject` 或 302 预签名 URL；否则解码旧 `content` | 100% 防越权；新旧数据双读 |
| **读详情（`TraceService.span` / `getWithPayload`）** | 1. 列表 `spans()` 不查 `input/output`，零对象存储读取<br>2. 详情：`$coreai_blob_ref` 且 `rawBytes <= 2 MB` → 下载解压，对前端透明；超过 2 MB → 返回 `preview` + 元数据，前端走 `GET /api/traces/:traceId/spans/:spanId/body?field=input\|output`（需 `TRACE_VIEW` + `canRead` + 大小上限）<br>3. `TracePayloadStore.hydrate` 增加 body ref 解析；`TracePreviewExtractor` 识别 `$coreai_blob_ref` 并读 `preview` | 详情不撑爆堆；列表预览不显示 ref JSON |
| **归档（`TraceArchiveService`）** | 30 天到期时按 `storage_key` 与 `$coreai_blob_ref` 拉取内容，水合写入 `traces-archive/.../*.json.gz`；随后删除 PG `spans`/`traces`/`trace_payloads` 轻量行 | 归档格式不变；**归档成功后才能删除对象**（见 GC） |
| **共享 CAS 回收** | 默认 `gc.mode=references`：**由 `TraceArchiveService.deleteArchivedTraces()` 直接驱动**，`DELETE FROM app.trace_payloads WHERE trace_id IN (...) RETURNING storage_key` → 对返回 key 去重并忽略 NULL，按 **`WHERE storage_key = ? LIMIT 1`** 查零剩余引用后调现有 `deleteObject`（**无需 `listObjects`**）。只删除**已关闭月份** key；当月 key 跳过，由 Lifecycle 兜底 | 零 `listObjects` 依赖；归档只删旧月 key，新写入/回填只写当前月 key，故无删/写竞态；归档成功才删、绝不删仍被引用的图片 |
| **历史回填与物理缩容** | 有界 job 按 `trace_id` 分页读取 `content` → 解码 → CAS PUT → `UPDATE` 写 `object_hash/storage_key`、清 `content`；限速、可暂停、可断点续跑；**完成后于低峰窗口执行 `VACUUM FULL app.trace_payloads`（或 `pg_repack`）回收 OS 磁盘空间** | 10 GB 在 P1 内真正收缩到几 MB，不等 30 天自然淘汰 |
| **无对象存储 / Mongo 回退** | `storage=auto` 仅在 **PG trace store + `objectStorageResolver.resolve() != null`** 时启用 object；Mongo 模式或无对象存储一律 `db` 内联，启动 INFO 记录 | 体验用户零额外依赖；不会出现“有对象存储但 Mongo 无 ref 字段”的半套状态 |

#### 5.6.4 与 Design B（`design-trace-payload-boundary.md`）的衔接

- Design B 解决**进程内 JVM 堆放大**（在 `LLMTracer` 序列化前把图片变成引用，不生成 10+ MB JSON String 进 OTel Span）；
- 本节（§5.6）解决**持久化存储层膨胀**（将 `TracePayloadStore` 底层由 PG `TEXT` 升级为 `ObjectStorageService` + PG 轻量引用，并覆盖超出 16 KiB 的文本载荷）；
- 两者共享同一个 `TracePayloadStore` 接口与 `coreai-image://<ref_hash>` 引用协议，完全正交、叠加生效；Design B 的 `compactor` 继续按 `sha256(dataUrl)` 生成 ref，§5.6 只负责把 ref 对应的行升级为对象存储引用。

#### 5.6.5 共享 CAS 与 Body 的 PG 驱动引用感知回收（无需 `listObjects`）

现有 `ObjectStorageService`（Azure SAS HTTP / MinIO）**不提供 `listObjects` 方法**；同时图片按 `{YYYY-MM}/{object_hash}` 跨月分桶共享，按 `object_hash` 查会误拦旧月副本，按对象 `LastModified` 删会误删月末 trace 仍在引用的对象。正确解法是**由 PG 归档删除直接驱动对象删除**：

0. **接口与顺序契约**：
   - `TracePayloadStore.deleteForTraces(traceIds)` 改为返回被删除行的 `storage_key` 列表（PG 实现 `DELETE ... RETURNING storage_key`；Mongo/未启用 object 时返回空列表）；忽略 `NULL`，去重后再逐个检查。
   - **PG 对象模式必须在同一个 trace-DB 事务内删除 `spans` / `traces` / `trace_payloads` 并 `RETURNING storage_key`，提交后再做对象删除**；否则“payload 行已删、trace 未删”会让下一次归档的 strict hydrate 永久失败（trace 卡死）。事务内 spans 按子批删除，避免单语句过大；若暂不做事务，至少先删 traces 再删 payload 行，并增加孤儿 payload 行清理 job。
   - `DELETE` 必须先提交（或与引用检查在同一连接/事务内完成且能看见自身删除），再做零引用查询；不要让未提交删除对另一连接不可见而误判“仍被引用”。
   - **只处理已关闭月份**的 `storage_key`（`YYYY-MM < 当前 UTC 月`）；当月 key 跳过并计 `trace_payload_gc_deferred_current_month_total`，由 Lifecycle 兜底，避免与当月新写入竞态（I13）。
   - `deleteObject` 返回 404/对象不存在视为成功；其他失败只告警并计 `trace_payload_gc_delete_failures_total`，不阻塞归档主流程，交给 Lifecycle 兜底。
1. **Layer 1（图片 CAS）由归档删除驱动**：在 `TraceArchiveService.deleteArchivedTraces()` 删 `app.trace_payloads` 时，使用：
   ```sql
   DELETE FROM app.trace_payloads
   WHERE trace_id IN (...)
   RETURNING storage_key;
   ```
   对返回集合去重后，逐个 `storage_key` 检查是否仍有其他未归档 trace 引用（走已建索引 `trace_payloads_storage_key_idx`）：
   ```sql
   SELECT 1 FROM app.trace_payloads WHERE storage_key = ? LIMIT 1;
   ```
   - 有结果 → 跳过（计 `trace_payload_gc_skipped_referenced_total`）；
   - 无结果 → 调用现有 `objectStorage.deleteObject(container, storageKey)`（计 `trace_payload_gc_deleted_total`）。
   - **天然优势**：无需 `listObjects`；归档失败时根本不会进入删除路径；8 月旧 `storage_key` 不会被 9 月同 `object_hash` 误拦；只删已关闭月份 key 时，不会与当月新写入/回填产生删写竞态。
2. **Layer 2（per-span body）随归档删 span 同步清理**：现有代码顺序是“删 spans → 删 payload 行 → 删 trace”，必须在删 spans 之前收集待删 trace/span 的 `$coreai_blob_ref`：
   - 用分页、受大小上限约束的 `SpanStore.findBodyRefs(traceIds)` / `TraceStore.findBodyRefs(traceIds)` 只查询包含 `$coreai_blob_ref` 的 `input/output`，**不得全量加载 19 GB 内联 body**；也可在 `uploadArchive` 阶段收集并持久化 pending key（若跨 task 重试）。
   - 删除 PG 行后调用 `objectStorage.deleteObject(container, bodyKey)`；body 对象同样只删除**已关闭月份** key（当月跳过，避免 replay/重试写同一 key 的竞态）；失败仅记告警/计数，交由 68 天 Lifecycle 兜底，不阻塞归档主流程。
3. **崩溃孤儿兜底（`lifecycle`）**：对于极少数“PUT 成功但 PG 写入前崩溃”导致 PG 无记录的孤儿对象，以及“payload 行已删、deleteObject 前崩溃”的候选丢失，在容器前缀 `trace-blobs/`、`trace-bodies/` 上配置 `retentionDays` 的原生 Lifecycle Policy 自动清理（绝不对整容器配置）。默认 `68` 天 = 30 + 31 + 7；**该兜底只有在归档延迟不超过 8 天时安全**；若归档可能停摆更久，必须调大 `retention.days` 或暂停 Lifecycle 并告警。

#### 5.6.6 历史 10 GB 回填与 PG 物理缩容

- 目的：让 P1 上线后 PG 体积**立即**下降，而不是等 30 天归档。
- 输入：`app.trace_payloads` 中 `content IS NOT NULL AND storage_key IS NULL` 的行（约 20k 行）。
- 步骤（每批 50–100 行）：读 `content` → 解析 `data:` → 解码 rawBytes → 计算 `object_hash` → **一律按当前 UTC 月计算 `storage_key`**（不写已关闭月份）→ CAS PUT（幂等）→ `UPDATE` 该行 `object_hash/storage_key/content_type/size_bytes`、清 `content = NULL`。`blob_hash` 保持 `ref_hash` 不变。
- 控制：`sys.trace.payload.backfill.enabled=auto|true|false`；限速 `backfill.rate.per.second`；可暂停；记录断点（最后处理的 `trace_id/blob_hash`）；失败重试；与归档 job 错峰。
- **PG 物理空间回收（关键）**：PostgreSQL 中普通 `UPDATE content = NULL` + `autovacuum` 只会将旧 TOAST 页标记为表内可复用（FSM），**不会缩小表文件大小，也不会把 10 GB 磁盘空间还给 OS**（回填期间还会产生大量 WAL）。回填完成后在低峰维护窗口执行 `VACUUM FULL app.trace_payloads`（或在线工具 `pg_repack`）。注意：`VACUUM FULL` 会重写整表并全程持 `ACCESS EXCLUSIVE` 锁，耗时取决于 dead TOAST/IO，**不能承诺 1–2 秒**；执行前必须确认至少有当前表大小（~10 GB）的临时空闲磁盘，并接受 `trace_payloads` 写入短暂阻塞（ingest buffer 吸收）。磁盘不足或无法接受锁时，优先 `pg_repack`（需扩展）或分批归档；执行后用 `pg_total_relation_size('app.trace_payloads')` 验证降至 `<20 MB`。

#### 5.6.7 Mongo / 无对象存储边界

- `sys.trace.payload.storage=object` 仅支持 **PG trace store**；`auto` 必须同时满足 `sys.trace.store.mode=pg` 与 `objectStorageResolver.resolve() != null`。
- Mongo trace store（`sys.trace.store.mode=mongo`）保持 `TracePayloadBlob.data` 内联，不写 `storage_key/object_hash`；启动 INFO 说明“object storage refs disabled for mongo trace store”。
- 无对象存储的 PG 环境：`auto` 回退 `db`；`TracePayloadBlob.data` 继续 Base64；`trace_payloads` 体积风险仍在，需在部署文档中标注“图片型体验用户建议配置对象存储”。

#### 5.6.8 Layer 2 读路径改造清单（必须与写入同批实现）

| 位置 | 改造 |
|---|---|
| `TracePreviewExtractor` | 写入卸载前先调 `extract(rawInput)` 提取语义预览（保留倒序最后一条 `role=user` 文本，而非截断开头 system prompt）写入 `$coreai_blob_ref.preview`；读取端识别 `$coreai_blob_ref` 直接返回 `preview` |
| `TracePayloadStore.hydrate(Trace/Span)` | 识别 body ref：`<=2 MB` 下载解压并替换；`>2 MB` 保留 ref（前端走 body 端点）；图片行 `content=NULL` 时也必须改走 `storage_key` 下载 |
| `TracePayloadStore.payload` / `load` | 图片行 `storage_key != null` 时从对象存储 `downloadObject` 并按 `content_type` 返回；`content` 仅用于旧数据/回退，不能对 `data=null` 直接 Base64 解码 |
| `TracePayloadStore.deleteForTraces` | 改为返回 `List<String>` 被删除的 `storage_key`；PG 用 `DELETE ... RETURNING storage_key`，Mongo/未启用 object 返回空；供归档 GC 驱动 |
| `SpanStore.findBodyRefs` / `TraceStore.findBodyRefs` | 归档删除前分页查询待删 trace/span 中包含 `$coreai_blob_ref` 的 `input/output`，只提取对象键；不得全量加载内联大 body |
| `TraceService.span` / `getWithPayload` | 详情不因 body ref 抛错；列表/时间线不 hydrate |
| 新增 `GET /api/traces/:traceId/spans/:spanId/body` | `TRACE_VIEW` + `canRead` + `field=input\|output` + 大小上限/超时；只允许读该 trace 的 span |
| `TraceArchiveStore`（PG） | 新增 `deleteArchivedBatch(traceIds)`：同一事务删 `spans`/`traces`/`trace_payloads` 并 `RETURNING storage_key`；Mongo 沿用现有 `deleteForTraces` + `deleteByIds` 路径 |
| `TraceArchiveService` | 归档时水合图片与 body ref；删除顺序：先分页收集待删 span/trace 的 `$coreai_blob_ref` → 调用 `deleteArchivedBatch`（PG 事务）→ 提交后做 Layer 1 引用感知删除与 Layer 2 body 删除；当月 key 不删 |
| `LlmMetricsService` / 分析查询 | 只读 token/cost 等结构化列，不解析 body；若某查询依赖 `input`，必须改为使用 `preview` 或明确不支持大 body |

### 5.7 专用 PG（可选）

> **触发前提**：建议先落地 **§5.6 轻量对象存储引用**。只有在 PG 去掉大图片和大文本之后，观测元数据写入/分析查询仍实测拖慢主库时，再开启专用 PG（P2）。

#### 5.7.1 Schema、迁移与启动探测

- **复用完整 Flyway 迁移集**（新增 `flyway-trace.properties` + Gradle task），零 schema 漂移。
- **启动双检查**：`StartupDependencyCheck`（探测专用 trace DB `SELECT 1`）+ `TraceDbSchemaCheck`（校验五张表存在，任一缺失启动失败）。

#### 5.7.2 切换（Cutover）影响面与安全步骤

切换专用 PG 且不迁原始 `app.traces`/`app.spans` 时，受影响的下游读方及缓解措施如下：

| 下游模块 | 切库不迁历史时的影响 | 缓解措施 |
|---|---|---|
| **`StaleRunCleanupService`** | **高危**：切库瞬间仍在运行的 `AgentRun` 在主库，新 pod 查新库 `trace == null`，会被直接误判 `fail(run)` | 切库前确认无在途长时间 `AgentRun`，或在切库窗口暂停该任务 30 分钟 |
| **`CostAlertService`** | 历史周期消费聚合归零，可能**漏报**超额告警 | 导出导入日统计表，并知会运营切换当天的告警盲窗 |
| **`AdminAnalyticsService` / `ApiUserUsageService` / `ProjectStatsQueryService` / `ForYouService`** | 历史趋势图表与统计断崖归零 | **一次性导出导入 `app.trace_daily_stats` 与 `app.analytics_daily_stats`**（通常仅数 MB） |
| **`AgentMemoryConsolidationJob`** | 切库前未巩固的近期 trace 不可见 | 切库前手动触发一次记忆巩固 |
| **`SessionShareTraceService` / `TraceService`** | 旧分享链接与 Viewer 旧 trace 不可见 | 切库前归档旧库，产品确认缺口 |

**Cutover 步骤**：建库跑迁移 → 同步极小的日统计表 → 归档旧库并确认无关键在途 `AgentRun` → drain 存量 spool → 注入 `SYS_TRACE_DB_*` 且设 `migration=skip` → 滚动发布验证。

#### 5.7.3 回滚

清空 `SYS_TRACE_DB_*` 滚动重启即回主库（切库期间写入专用 PG 的原始 trace 需先归档或接受可见性缺口）。

### 5.8 失败矩阵

| 失败场景 | `memory`（默认） | `disk`（显式挂载 `emptyDir`/PVC） | `external`（预留） | 关键指标 |
|---|---|---|---|---|
| 短时 PG 抖动 / Failover（≤分钟） | 64 MiB 内退避重试，**不丢**；HTTP 入队即 200/202（buffer 满才 503） | spool 吸收，恢复后重放，**不丢** | retention 内不丢 | `trace_db_write_failures_total` / `trace_ingest_retries_total` |
| HTTP buffer 满 | 503 + `Retry-After`；CLI 重试；HTTP 线程不写 PG | 同左 | 同左 | `trace_ingest_http_rejected_total{reason=buffer_full}` |
| **对象存储瞬时失败（超时/5xx）** | **向上抛异常触发退避重试**，不静默丢图、不写悬空 PG 引用 | 保留 spool 文件退避重试 | 不 commit offset 重试 | `trace_payload_object_upload_failures_total` |
| 长时 PG/对象存储宕机 | 超 64 MiB 后 drop-newest | spool 预算内（如 1 GiB）不丢 | retention 内不丢 | `trace_spool_bytes` / `trace_spool_oldest_age_seconds` |
| 主 PG 慢/不可用（专用 trace PG 时） | pricing 缓存 + enrichment 降级，**不卡死 trace** | 同左 | 同左 | `trace_main_db_enrichment_failures_total` |
| 优雅重启（SIGTERM） | `STAGE_5` drain；下游可用则**零丢失** | drain + 未完成留 `emptyDir`/PVC，**零丢失** | 不丢 | `trace_ingest_dropped_total{reason=shutdown}` |
| SIGKILL / OOM kill | 丢内存队列 | 仅丢未落盘 hand-off（进程内） | 不丢 | `trace_spool_replay_total` |
| 容器重启（同 Pod） | 丢内存队列 | `emptyDir`/PVC 保留并重放，**不丢** | 不丢 | `trace_spool_replay_total` |
| Pod 删除 | 丢 | `emptyDir` 丢；PVC 需 P2 接管 | retention 内不丢 | Pod 事件 + 最后 `trace_spool_bytes` |
| 单批文件损坏 / 永久错误 | 仅该记录失败/隔离 | 仅**该单文件**移入 `poison/`，其余正常 | DLQ / poison | `trace_spool_corrupt_total` / `trace_spool_poison_total` |
| spool 满 | 不适用 | `stopAccepting`（进程内 drop，HTTP 503），**不删未 ack** | 不适用 | `trace_spool_disk_full_total` |
| 合法大请求（如 9 MiB 多图 CLI） | 64 MiB 队列 / 9 MiB 单条上限正常接收 | 同左 | 视 broker 上限 | `trace_ingest_dropped_total{reason=oversize}` |
| 重复重放 / 半途崩溃重放 | 对象存储幂等覆盖 + `ON CONFLICT` + 幂等重算 totals + `upsertTrace` 正常收口 | 同左 | 同左 | `trace_ingest_duplicate_total` |
| **共享 CAS GC 误删有效对象 / 误拦旧月副本** | 不应发生；归档 `RETURNING storage_key` + `WHERE storage_key = ?` 精准判定 | 同左 | 同左 | `trace_payload_gc_skipped_referenced_total` / `trace_payload_gc_deleted_total` |
| **ref_hash/object_hash 写混** | 读图 404 或跨 trace 去重失效；`trace_payload_ref_hash_mismatch_total` 告警 | 同左 | 同左 | `trace_payload_ref_hash_mismatch_total` |
| **历史回填失败/中断** | 该行保持 `content` 旧格式，读路径双模可用；回填可续跑 | 同左 | 同左 | `trace_payload_backfill_failures_total` |
| **Mongo / 无对象存储** | `auto` 回退 `db` 内联，启动 INFO；`object` 显式配置则启动失败 | 同左 | 同左 | 启动日志 / `trace_payload_storage_fallback_total` |

### 5.9 兼容性与旧数据

- **默认体验用户不变**：无对象存储时 `sys.trace.payload.storage=auto` 自动回退 PG 内联；单 PG 默认 `memory` 模式下零新依赖。
- **旧数据零停机兼容**：`app.trace_payloads` 读路径优先读 `storage_key`（对象存储），为空则回退读 `content` 列；`app.spans` 读路径检测 `$coreai_blob_ref` 标记决定是否从对象存储拉取解压。旧 `content` 由 D14 回填，未回填的行继续按旧格式读取。
- **Mongo / 无对象存储不变**：`sys.trace.store.mode=mongo` 时对象引用强制回退 `db`；`sys.store.mode=mongo` / `sys.trace.store.mode=mongo` 时不创建 `db("trace")`。

## 6. 可观测性

### 6.1 指标

| 指标 | 类型 | scope | 用途 |
|---|---|---|---|
| `trace_ingest_accepted_total` / `_delivered_total` | counter | pod / fleet sum | 接收与送达量 |
| `trace_ingest_dropped_total{reason}` / `_bytes_total{reason}` | counter | pod / fleet sum | `handoff_full` / `spool_full` / `shutdown` / `oversize` / `closed` |
| `trace_ingest_retries_total` | counter | pod / fleet sum | 可重试失败触发的重试次数 |
| `trace_ingest_handoff_bytes` / `_capacity_bytes` | gauge | pod | 内存/hand-off 队列水位 |
| `trace_spool_files` / `trace_spool_bytes` / `trace_spool_oldest_age_seconds` | gauge | pod / fleet | 未 ack 文件数、字节与最老年龄 |
| `trace_spool_replay_total` / `trace_spool_orphan_tmp_cleaned_total` | counter | pod / fleet sum | 重放与启动临时文件清理 |
| `trace_spool_corrupt_total` / `trace_spool_poison_total{reason}` / `trace_spool_disk_full_total` | counter | pod / fleet sum | 损坏 / 毒丸 / 磁盘满 |
| `trace_spool_init_failure_total` / `trace_spool_lock_conflict_total` | counter | pod | 初始化回退 / 锁冲突 |
| `trace_payload_object_upload_total{kind}` / `_bytes_total{kind}` | counter | pod / fleet sum | `kind=image\|span_body`，对象存储卸载量 |
| `trace_payload_object_dedup_hit_total` | counter | pod / fleet sum | 跨 Trace 图片去重命中（省下的上传次数） |
| `trace_payload_object_upload_latency_ms{kind}` / `_failures_total{kind}` | hist / counter | pod / fleet sum | 对象存储上传延迟与失败 |
| `trace_db_pool_active` / `_total` | gauge | pod / fleet max | 对应 core-ng `pool_db-trace_*` |
| `trace_db_write_latency_ms{op}` | histogram | pod | `span_bulk` / `recompute_totals` / `trace_upsert` / `payload_ref` |
| `trace_db_write_failures_total{reason}` | counter | pod / fleet sum | `retryable` / `permanent` |
| `trace_main_db_enrichment_failures_total` | counter | pod / fleet sum | 主库 enrichment 降级计数 |
| `trace_ingest_duplicate_total` | counter | pod / fleet sum | 重放命中 `ON CONFLICT` 数 |
| `trace_ingest_http_enqueued_total` | counter | pod / fleet sum | HTTP 请求成功入 buffer（200/202）；取代“已提交 PG” |
| `trace_ingest_http_rejected_total{reason}` | counter | pod | HTTP 503：`buffer_full` / `storage_unavailable` |
| `trace_payload_backfill_rows_total` / `trace_payload_backfill_bytes_total` | counter | pod / fleet sum | 历史回填进度 |
| `trace_payload_backfill_failures_total{reason}` | counter | pod / fleet sum | 回填失败/跳过 |
| `trace_payload_gc_deleted_total` / `trace_payload_gc_skipped_referenced_total` / `trace_payload_gc_deferred_current_month_total` / `trace_payload_gc_delete_failures_total` | counter | pod / fleet sum | 引用感知 GC 删除/因仍被引用跳过/当月 key 推迟/对象删除失败 |
| `trace_payload_ref_hash_mismatch_total` | counter | pod | `ref_hash` 与 `object_hash` 映射异常（应为 0，告警） |
| `trace_body_ref_hydrate_total{result}` / `trace_body_ref_bytes` | counter / histogram | pod | Layer 2 详情/归档解压结果与字节 |

### 6.2 Per-pod 与 Fleet 语义

- 字节/文件/记录水位：fleet `sum`；最老 age、pool 饱和率：fleet `max`；
- Counter 增量复用 Design C 口径：`curr < prev` 视为重启，计 `curr`；延迟取 max pod p95/p99。

### 6.3 告警

| 条件 | 含义 | 建议 |
|---|---|---|
| `trace_ingest_dropped_total` 5m 增量 > 0 | trace 正在丢 | 按 reason 分级告警 |
| `trace_spool_oldest_age_seconds > 900` | 消费停滞或下游持续异常 | P1 告警 |
| `trace_spool_bytes > 80% max` 或 `trace_spool_files > 80% max` | 接近停止接收阈值 | 查 PG/对象存储/扩容 |
| `trace_payload_object_upload_failures_total` 5m 增量 > 0 | 对象存储写入异常 | 查 Azure Blob / MinIO 连通性与凭据 |
| `trace_db_pool_active / total > 0.9` 持续 5m | trace pool 饱和 | 查慢 SQL 或扩容 pool |
| `trace_spool_corrupt_total` / `poison_total` > 0 | 数据损坏或永久失败 | 人工排查 poison 单文件 |
| `trace_spool_init_failure_total > 0` | `disk` 模式回退 `memory` | 值班告警，查挂载卷权限 |
| `trace_main_db_enrichment_failures_total` 持续增长 | 主库异常且已被隔离降级 | 关联检查主库健康度 |

## 7. 测试与验收

### 7.1 单元测试

| 对象 | 断言 |
|---|---|
| `MemoryTraceSpanBuffer` | `offer` 非阻塞；`META` 优先于 `DATA`；可重试失败按退避重入不阻塞其他 trace；`drainAndClose` 优雅排空 |
| `DiskTraceSpanBuffer`（单批文件） | `tmp` 原子 rename 到 `meta/`/`data/`；`ack` 直接删文件；启动清 `tmp/`；**单文件 CRC 坏仅移该文件到 `poison/`，其余全部重放**；`stopAccepting` 绝不删未 ack 文件；文件锁防双写 |
| **对象存储轻量引用（Layer 1 & 2）** | 1. 同一张图片在不同 `trace_id` 中仅上传对象存储 1 次（按 `object_hash`），PG 各自记一条 `(trace_id, blob_hash=ref_hash)` 轻量引用；`content` 为 `NULL`<br>2. 同一图片两种 dataUrl 表示（换行/空白不同）→ 两个 `ref_hash`、一个 `object_hash`；任何路径都不得用 `object_hash` 生成 `coreai-image://`<br>3. 对象存储 `uploadObject` 抛瞬时异常时**向上抛出**，PG 不写悬空引用、Span 不写 `[image omitted]`<br>4. `>16 KiB` 多轮对话 `span.input` 卸载前调用 `TracePreviewExtractor.extract` 保留末尾 user 消息作为 `preview`（不是开头 system prompt），`<=16 KiB` 保持内联<br>5. 读路径双模兼容：新引用读对象存储，旧行读 PG `content` / 内联文本；无对象存储时 `auto` 回退 `db`<br>6. `TracePreviewExtractor` 对 `$coreai_blob_ref` 直接返回语义 `preview` |
| **PG 驱动 GC / 回填** | 1. `deleteForTraces` 返回被删行的 `storage_key`（PG）且忽略 NULL；归档删除 trace A 时 `DELETE ... RETURNING storage_key`：若 trace B 仍引用同一 `storage_key`，必须跳过不删；若 trace B 在下月引用了同 `object_hash` 的另一 `storage_key`，则旧月 `storage_key` 应正常删除；**当月 key 必须跳过不删**；删 span 前先收集 Layer 2 body key，删 span 后清理 body<br>2. 回填：`content` → CAS PUT（当前月 key）→ `storage_key/object_hash` 写回、`content=NULL`；中断后续跑不重复、不丢行；回填前后读图一致<br>3. `deleteArchivedBatch` 事务中模拟 trace 删除失败：payload 行必须随事务回滚，下一次归档 strict hydrate 仍成功，禁止出现“payload 已删、trace 还在”的永久卡死 |
| **防越权鉴权** | 用户 A 持有用户 B 图片的 `ref_hash`，但用自己的 `trace_id` 请求 `GET /api/traces/:traceIdA/payloads/:refHashB` 返回 **404**（PG 无 `(traceIdA, refHashB)` 映射） |
| 预算自洽校验 | `handoff.bytes < batch.bytes`、`batch.bytes < max.record.bytes` 或 `max.record.bytes > 9 MiB` 启动 fail-fast；9 MiB 带图 `INGEST_REQUEST` 正常通过（HTTP 上限 10 MB） |
| `TraceIngestConsumer` | 批量 `ON CONFLICT DO NOTHING`；按 `trace_id` 幂等重算 totals 多次重放结果精确不变；模拟 `saveSpan` 后崩溃，重放仍执行 `upsertTrace` 将 trace 收口为 `COMPLETED`；批内单条永久错退化隔离 |
| 主库解耦 | `modelPricingService` 命中缓存；主库 `chatSessionStore`/`agentRunStore` 抛异常时 span 仍正常写入 trace DB 并计降级指标 |
| Controller & CLI | OTLP/CLI 解析错 400、存储/缓冲不可用 503、内部错 500；CLI `HttpTraceUploader` 遇 503 退避重试 3 次，恢复后成功 |
| 跨库串库防护 | 全部 5 个 trace 迁移服务不在主库事务内调 `@Named("trace")` store |

### 7.2 集成测试

1. **默认单 PG + 连接预算**：不设 `SYS_TRACE_DB_*`，启动后存在 `db`（默认 max=50）与 `db-trace`（默认 max=4），同 URL；Dev 显式配 45/4 后总连接 ≤100。
2. **pool 隔离**：占满 `db-trace` 全部 4 条连接（`pg_sleep`），同时执行主流程 session/message 写入，主流程 P95 无回归。
3. **HTTP 全异步**：OTLP/CLI 在 PG `pg_sleep` 期间请求仍快速返回 200/202（入 buffer）；断言 HTTP 线程没有执行 PG 写；buffer 满返回 503。
4. **短时 failover（`memory` 默认模式）**：模拟 PG 拒绝连接 30s，进程内重试 + CLI 503 重试零丢失。
5. **滚动重启 drain（`memory` 模式）**：队列积压期间发 `SIGTERM`，`STAGE_5` 在 `STAGE_6` 关库前排空，零丢失。
6. **对象存储轻量引用端到端（MinIO / Azurite）**：
   - 写入 5 轮含同一张 2 MB 图片的多轮对话（5 条 `trace_id`），断言对象存储仅存 **1 份**原始二进制（~1.5 MB），PG `app.trace_payloads` 5 行合计 `<2 KB` 且 `content IS NULL`；
   - 写入 100 KB 多轮对话 `span.input`（开头为 system prompt、末尾为 user 消息），断言 PG `app.spans.input` 仅存 `$coreai_blob_ref`（`<1 KB`），列表预览准确返回末尾 user 消息，`TraceService.span()` 透明水合返回原始 100 KB；
   - `TraceArchiveService.uploadArchive()` 成功水合外置图片与 body 打出完整自包含归档包；`deleteArchivedTraces()` 归档删除前 4 条 trace 时对象保留，删除第 5 条后自动 `deleteObject` 清理图片与全部 Layer 2 body；构造当月 key 的归档场景，断言 GC 跳过不删；
   - 模拟对象存储短时故障 10s，验证 consumer 退避重试，恢复后图片完整可读，无悬空引用与静默省略；
   - 回填 + 缩容：构造 200 行旧 `content`，回填后 `content IS NULL` 且对象存在；在预留临时磁盘的维护窗口执行 `VACUUM FULL`（或 `pg_repack`）后验证表物理体积收缩；中断后续跑不重复。
7. **长时 PG 宕机（`disk` + `emptyDir`）**：停 trace PG 5 分钟，产生 10,000 条 span + 多条带图 CLI 请求；重启容器并恢复 PG，全量重放完毕无重复计数。
8. **单文件损坏 & HOL blocking 隔离**：破坏 1 个 spool 文件仅隔离该文件；trace A 持续失败不阻塞 trace B。
9. **主库故障隔离（专用 trace PG）**：断开主库，写入专用 trace PG 成功并计降级指标。
10. **专用 PG 探测、切库与回滚**：含日统计表同步与 `StaleRunCleanupService` 验证。

### 7.3 验收矩阵

| # | 场景 | 通过标准 |
|---|---|---|
| 1 | 体验用户只配一套 PG（无对象存储） | 默认 `memory` + 自动回退 PG 内联，启动成功，总连接不超 Dev 限额 |
| 2 | 生产/UAT 启用对象存储轻量引用 | 多轮会话同图跨 Trace 去重；PG 仅存元数据与轻量引用（`trace_payloads` 降 3,000×、`spans` 降 95%+）；跨用户 `ref_hash` 越权返回 404；历史回填后旧 10 GB 实际下降 |
| 3 | CNPG 30s Failover / 对象存储 10s 抖动 | 默认 `memory` 模式下退避重试 + HTTP 503 重试零丢失，无悬空引用、无静默丢图 |
| 3b | 共享 CAS 回收 | 对象仍被有效 trace 引用时绝不删除；归档失败时引用感知 GC 不清理；Lifecycle 68d 的归档延迟边界（8 天）有告警，超界时调大/暂停 |
| 4 | 滚动重启（SIGTERM） | `STAGE_5` drain 在下游可用时零丢失 |
| 5 | trace pool 占满 / 主 PG 抖动 | 双向互不拖垮 |
| 6 | 容器重启 + 5 分钟 PG 宕机（`disk` + `emptyDir`） | spool 预算内零丢失，恢复后全量重放 |
| 7 | 单批文件损坏 / 永久错 | 仅该单文件进 `poison/`，绝不整段丢弃 |
| 8 | 合法 9 MiB 多图 CLI 请求 | 正常入队落库，不因 hand-off/HTTP 上限报错 |
| 9 | 重复重放 & 半途崩溃重放 | span 行数、trace totals、trace status 精确一致 |
| 10 | 专用 PG 切换与回滚 | 日统计连续、在途 `AgentRun` 不被误杀、归档正常、回滚无阻塞 |

### 7.4 不变量断言（必须进 CI）

1. 生产端无同步 PG / 磁盘 / 对象存储写与无界阻塞；HTTP ingest 只入 buffer，不在 HTTP 线程写 PG。
2. `handoff.bytes >= batch.bytes >= max.record.bytes` 且 `max.record.bytes <= 9 MiB` 启动校验生效。
3. 对象存储上传失败必抛异常，PG 绝不出现悬空引用，图片绝不静默变成 `[image omitted]`。
4. 跨 Trace 越权读取他人 `ref_hash` 图片必返 404。
5. 同一批次重放两次、`saveSpan` 后崩溃再重放，span 行数、trace totals、trace status 精确一致。
6. 存储不可用时 OTLP / CLI controller 返回 503 而非 400；CLI uploader 对 503 自动重试。
7. 全部 5 个 trace 迁移类不在主库事务内写 `@Named("trace")` store。
8. `ref_hash != object_hash` 的映射正确：同一图片两种 dataUrl 表示 → 两个 `blob_hash`、一个 `object_hash`；不得混用。
9. 共享 CAS 删除测试：`deleteForTraces` 返回 `storage_key`；归档 `DELETE ... RETURNING storage_key` 按 `storage_key` 校验零引用后才删；跨月同 `object_hash` 不互相阻塞删除；**当月 key 跳过不删**。
10. Layer 2：`TracePreviewExtractor` 对 `$coreai_blob_ref` 返回 `preview`；`TraceService.span` 对 ≤2 MB 透明水合、>2 MB 保留 ref；列表不读对象存储。

## 8. 备选方案与取舍

| 方案 | 优点 | 缺点 | 结论 |
|---|---|---|---|
| **对象存储轻量引用（图片按月 CAS + 超阈值 Span body gzip）** | **从根源把 PG Trace 体积从 ~31 GB 压到 ~1–2 GB**；复用已有 `ObjectStorageService`；无对象存储自动回退 PG 内联 | 详情页拉大 Span 需一次对象存储读（列表页零读取） | **P1 核心治本方案** |
| 直接上第二套专用 PG（不外置载荷） | 隔离主库 IO | 31 GB Base64 图片与大文本依然塞在关系库里，只是把 TOAST/VACUUM/备份痛点搬到另一台更贵的 PG | **仅作 P2 可选**（对象存储外置后大多无需立即启用） |
| **增强版 `memory`（退避重试 + `STAGE_5` drain）** | 零本地状态、抗 CNPG failover 与滚动发布 | 抗不了容器崩溃与长时 PG 宕机 | **默认模式（P0/P1）** |
| **单批独立文件 `disk` spool（Per-Batch File）** | 代码 <200 行；无 offset checkpoint；坏 1 文件不毁整段；天然支持 `META` 优先与跳过退避 | 高 QPS（>1k/s）下文件多（本系统 0.23/s 完全无压力） | **P1 `disk` 推荐实现（显式卷 opt-in）** |
| 自定义多记录二进制 WAL Segment（v0.1） | 适合高 QPS 顺序写 | 自研存储引擎复杂；坏 1 字节丢 64 MiB；无法跨 offset 优先 `META` | **否** |
| 同 URL 独立 pool（1..4）+ 启动连接预算校验 | 零额外 PG；隔离 checkout/timeout；不贸然砍主池默认 | 不隔离 PG 服务端 IO/WAL | **P1 默认连接隔离层** |
| Kafka / Event Hubs | 跨 Pod 删除与节点故障不丢 | 运维、延迟、成本高 | **P3 条件触发** |

## 9. 分阶段实施

### 9.1 P0：高 ROI 止血（不依赖结构大改，可独立快速合入）

| 任务 | 说明 | 退出条件 |
|---|---|---|
| P0-1 声明配置键 | 在 `sys.properties` 补声明 `sys.trace.store.mode` 与本设计新键（含 `sys.db.pool.max`） | env 覆盖生效 |
| P0-2 HTTP 503 + CLI 重试 | OTLP/CLI 解析错 400、存储/缓冲故障 503、内部错 500；`HttpTraceUploader` 补 3 次指数退避重试（纳入 `FLUSH_TIMEOUT`） | 集成测试证明 503 重试恢复 |
| P0-3 轻量 `MemoryTraceSpanBuffer` + HTTP 全异步 + drain | 引入 `MemoryTraceSpanBuffer`（64 MiB / 单条 9 MiB / 有界退避重试 / `STAGE_5` drain），同时承接进程内 `LocalSpanProcessor` 与 HTTP OTLP/CLI 入队（200/202，满 503）；HTTP 线程彻底不再写 PG | `pg_sleep` 期间 HTTP 快速返回；30s PG 中断与 SIGTERM 零丢失 |
| P0-4 幂等重写 + 消除静默丢图 | `PgSpanStore.bulkInsert` / `insertIfAbsent`；**trace totals 按 `trace_id` 幂等重算**；`upsertTrace`/`linkAgentRun` 不门控；修复 `TracePayloadStore.store()` 吞异常 | 重放、半途崩溃重放、payload 失败重试全通过 |

### 9.2 P1：双向隔离 + 轻量对象存储引用 + 真批处理 + Opt-in 单批文件 Spool（默认单 PG）

| 任务 | 说明 | 退出条件 |
|---|---|---|
| P1-1 命名 trace DB + 连接预算 | 配置 `db("trace")`（2..4）；主池默认保持 50，Dev 显式配 45/4；启动期校验 `(main+trace)*replicas+reserve<=max_connections`；修正全部 5 个 trace 迁移类（含 3 个 `PagedBackfill` 子类）；补齐 `StartupDependencyCheck` | Dev/UAT 总连接可控；无跨库串库 |
| P1-2 解耦主库读取 | `modelPricingService` 内存缓存；`session.source` 生产端带入；`claimTraceId` best-effort | 主库中断时 trace 仍可写且不反打主库 |
| **P1-3 图片轻量对象存储引用（Layer 1）** | Flyway 扩展 `app.trace_payloads`（`object_hash`/`storage_key`/`content_type`/`size_bytes`，`content` 可空 + 两个索引）；`ref_hash`/`object_hash` 分离；图片原始二进制按月 CAS + 归档事务内 `DELETE ... RETURNING storage_key` 驱动 GC（无需 `listObjects`）；`TracePayloadController` 与 `TraceArchiveService` 双模兼容 | 跨 Trace 同图仅存 1 份；PG 行 `<200 B`；越权测试 404；无对象存储自动回退 |
| **P1-3b 历史回填与物理缩容** | 有界、可暂停、可断点续跑：`content` → CAS PUT（当前 UTC 月 key）→ `storage_key/object_hash` 写回、`content=NULL`；限速 `backfill.rate.per.second`，与归档错峰；**回填后低峰执行 `VACUUM FULL app.trace_payloads`（需预留约表大小的临时磁盘；优先 `pg_repack`）** | `pg_total_relation_size` 降至 `<20 MB`；中断续跑不重复/不丢行 |
| **P1-4 超大 Span Body 轻量对象存储引用（Layer 2）** | `>16 KiB` 的 `input`/`output` 先调 `TracePreviewExtractor.extract` 生成语义 `preview`，再 gzip 存 `trace-bodies/...`，PG 仅存 `$coreai_blob_ref` + 语义 `preview`；`TracePayloadStore.hydrate` 支持 body ref；新 body 端点带鉴权/大小上限；`TraceArchiveService` 归档水合并在删 span 时同步 `deleteObject` | UAT 实测 `app.spans` 增量体积降 90%+；列表语义预览/详情/归档无回归 |
| P1-5 真批量 + 分片 Consumer | 按 `traceId` 哈希分片（默认 2 workers），先对象存储 PUT → 批写 PG 引用与 `bulkInsert` → 批末去重 `trace_id` 幂等重算 | 吞吐提升且无跨 trace HOL blocking |
| P1-6 单批文件 `disk` Spool | 显式挂载 `emptyDir`/PVC 时启用；`tmp` 原子 rename + `meta/`/`data/` + `ack` 即删 + 单文件 poison；校验 `handoff >= batch >= maxRecordBytes <= 9 MiB` | 混沌测试（宕机 5m、容器重启、单文件损坏、9 MiB 多图请求）全通过 |
| P1-7 可观测与灰度 | §6 指标（含 GC/回填/hash mismatch）、Dashboard、告警；UAT 先灰度对象存储轻量引用 + 单 pod `emptyDir` `disk` 24h | 无主流程回归 |
| P1-8 架构守卫 | CI 静态测试：凡 SQL 触碰五张 trace 表的类必须走 trace store 或 `@Named("trace")`；新增读取方纳入测试 | 无未分类 trace 表访问 |

### 9.3 P2：专用 PG（可选，由实测证据触发）

> 在 P1-3/P1-4 把大图片与大文本移出 PG 后，重新观测主库 IO/CPU/容量；**仅当元数据表仍对主库造成实测压力时再启用 P2**。

| 任务 | 说明 | 退出条件 |
|---|---|---|
| P2-1 迁移与双检查 | `flyway-trace.properties` + Gradle task；`StartupDependencyCheck` + `TraceDbSchemaCheck` | 缺表/不可达均 fail-fast |
| P2-2 安全切库/回滚 Runbook | 含日统计表一次性拷贝、切库前检查在途 `AgentRun`、归档旧库 | dev 完整切库/回滚演练通过 |
| P2-3 运维与 PVC 接管（可选） | 独立备份/retention/autovacuum/分区；按需评估 PVC 接管 | DBA 签字 |

### 9.4 P3：外部 Buffer（条件触发）

仅当业务明确要求“Pod 删除丢数据不可接受”、实测丢失超预算且团队可承担 Kafka/Event Hubs 运维成本时启动。

## 10. 风险

| 风险 | 影响 | 缓解 |
|---|---|---|
| 对象存储延迟/抖动拖慢写入 | ingest 延迟升高 | 图片去重 LRU 减少重复 PUT；对象存储故障走退避重试不阻塞主路径；监控 `trace_payload_object_upload_latency_ms` |
| 对象存储孤儿对象残留（PUT 成功但 PG 写入前崩溃） | 极少量对象未被 PG 引用 | 这类对象没有 PG 行，引用感知 GC 无法发现；由 `trace-blobs/`/`trace-bodies/` 前缀的 68d Lifecycle 兜底（不能声称 GC 自动发现） |
| **共享 CAS 对象被提前删除 / 旧月删不掉** | 有效 trace 图片 404 或旧月副本残留 | 默认 `gc.mode=references`：由归档 `DELETE ... RETURNING storage_key` 驱动，按 `storage_key` 查零引用再删；只删已关闭月份 key，当月 key 跳过；68d `lifecycle` 仅兜底崩溃孤儿 |
| **Lifecycle 在归档停摆时误删有效对象** | 归档延迟超过 8 天时，68d 对象可能对应仍未归档的 trace | 监控归档延迟；调大 `retention.days`（如 98/120）或在归档异常时暂停 Lifecycle 并告警 |
| **ref_hash / object_hash 混用** | 读图 404 或跨 Trace 去重失效 | 两个字段/变量命名分离；`blob_hash=ref_hash`、`storage_key/object_hash=CAS`；`trace_payload_ref_hash_mismatch_total` 告警 + 单测 |
| 全局对象哈希去重导致越权访问 | 用户猜哈希看他人图片 | 强制走 `TracePayloadController` 校验 `canRead(trace)` + PG `(trace_id, blob_hash)` 归属映射，单测与 CI 强制断言 404 |
| 详情页读取大 Span 增加一次对象存储 RTT | 打开单条大 Span 详情多几十 ms | `<=16 KiB` 保持内联；列表/时间线零对象存储读；图片可配 `Cache-Control: private, max-age=300` 或 302 预签名 URL |
| 拆池导致连接数膨胀 | Dev（`max_connections=100`）超限或 PG 内存上涨 | 主池默认保持 50、trace pool 2..4；Dev 显式 45/4；启动期连接预算校验 |
| 历史回填后未做物理缩容 / `VACUUM FULL` 长锁 | 普通 `UPDATE` 不归还 OS 磁盘；`VACUUM FULL` 全程持 `ACCESS EXCLUSIVE`，且需要临时磁盘 | 回填后低峰执行 `VACUUM FULL` 或 `pg_repack`；执行前预留约表大小（~10 GB）临时磁盘并接受写入短暂阻塞；耗时不能承诺 1–2 秒 |
| Layer 2 ref 破坏列表预览/详情 | 列表显示 ref JSON 或详情打不开 | `TracePreviewExtractor` 读 `preview`；`TracePayloadStore.hydrate` 支持 body ref；列表不读对象存储；集成测试覆盖 |
| `PagedBackfill` 遗漏引发 static ThreadLocal 串库 | 迁移数据静默写入主库 | P1-1 改造 3 个 `PagedBackfill` 子类 + 串库单测拦截 |
| `disk` 模式误配 `/tmp` 或 HTTP 200 后暂不可见 | 容器重启丢失或 E2E 偶发 404 | 强制显式 `sys.trace.spool.dir`；文档与 E2E 明确“200 = 已入 buffer、最终一致”契约 |
| 切专用 PG 导致在途 `AgentRun` 误杀 / 报表断崖 | 任务误标 ERROR、成本告警漏报 | Runbook 强制同步日统计表 + 切库窗口保护在途 `AgentRun` |

## 11. 关键决策与未决事项

> 本文 D 编号仅用于本设计，与 `design-session-media-model.md`、`design-runtime-pressure-admission-metrics.md` 无关。

### 11.1 需要用户拍板的决策（v0.6）

| ID | 决策 | v0.6 提案 | 备选 / 变更说明 |
|---|---|---|---|
| D1 | 默认拓扑与连接预算 | 一套 PG + 命名 `db("trace")`（2..4）；**主池默认保持 50**；按环境做连接预算校验，Dev 显式配 45/4；专用 PG 显式配置 | 不把主池默认砍到 25；0.23 spans/s 不需要 8 连接 |
| D2 | 命名 DB 边界 | 5 张 trace 表 + 全部 5 个 trace 迁移服务（含 3 个 `PagedBackfill` 子类）+ `StartupDependencyCheck`；prompt/runtime 留主库 | 消除 static ThreadLocal 串库 |
| D3 | `disk` spool 存储结构 | **单批独立文件（`tmp` 原子 rename 到 `meta/`/`data/`，`ack` 即删）** | 弃用自定义多记录二进制 WAL |
| D4 | 预算与并发消费 | `handoff=64 MiB`、`maxRecord=9 MiB`（≤ HTTP 10 MB）；2 个按 `traceId` 分片的真批量 consumer | 大请求由 CLI/OTLP 拆分；不声称 15/32 MB 可过 |
| D5 | 默认 ingest mode 与 HTTP 语义 | **默认 `memory`（退避重试 + `STAGE_5` drain）；HTTP OTLP/CLI 一律入 buffer，入队即 200/202；`disk` 显式挂载卷启用** | 不默认写 `/tmp`；不再保留“200=已提交 PG” |
| D6 | 磁盘满策略 | `stopAccepting`（不删未 ack 文件，进程内 drop + 计数，HTTP 503） | ack 文件已立即删除，无需 `dropAckedOldest` |
| D7 | 幂等与一致性 | Span `ON CONFLICT DO NOTHING` + **批末按 `trace_id` 幂等重算 trace totals** + `upsertTrace` 不门控 + 修复 `TracePayloadStore` 吞异常 | 消灭对账 job 与跨 DB 事务 |
| D8 | 专用 PG schema | 复用完整 Flyway 迁移 + 独立 trace 迁移任务 | trace-only 迁移集 |
| D9 | 专用 PG 切换策略 | 先落 D13 对象存储卸载与 D14 回填，仅在实测仍需时切专用 PG；切库同步日统计表并保护在途 `AgentRun` | 完整覆盖 8+ 下游读方与 `StaleRunCleanupService` |
| D10 | HTTP ack 与 CLI 重试 | **200/202 = 已入 buffer；503 = buffer 满/不可用；400 = 解析错；500 = 内部错**；CLI 3 次退避重试 | trace 查询最终一致；不再承诺读己之写 |
| D11 | 外部 buffer | 仅在 P3 条件全部满足时做 | 直接上 Kafka/Event Hubs |
| D12 | 主库反向解耦 | P1 解耦 `modelPricingService`（缓存）、`session.source`（生产端带入）、`claimTraceId`（best-effort） | 双向故障隔离，无需改 core-ng `TransactionManager` |
| **D13** | **Trace/Span 轻量对象存储引用** | **`sys.trace.payload.storage=auto`：PG trace store + 对象存储可用时，图片原始二进制按月 CAS 外置（跨 Trace 去重，PG 存 `ref_hash`/`object_hash`/`storage_key` 轻量行），`>16 KiB` Span body 先提取语义 `preview` 再 gzip 外置** | 备选：先只上 Layer 1（图片），Layer 2 观察后再上；或全留 PG |
| **D14** | **历史 10 GB 回填与缩容** | **`backfill=auto`：有界、限速、可暂停、可断点续跑的回填；完成后低峰执行 `VACUUM FULL`（或 `pg_repack`）真正回收 10 GB 磁盘** | 备选：默认关闭，只靠 30 天归档（PG 容量风险延后） |
| **D15** | **共享 CAS / Body 回收** | **`gc.mode=references`（默认）：由归档 `DELETE ... RETURNING storage_key` 驱动按 `storage_key` 查零引用删除（无需 `listObjects`），只删已关闭月份 key，Layer 2 随删 span 同步 `deleteObject`；68d `lifecycle` 兜底崩溃孤儿/候选丢失** | 备选：Lifecycle 调到 98/120d（覆盖归档停摆 >8 天）；或仅 68d Lifecycle（不推荐） |
| **D16** | **Mongo / 无对象存储边界** | **`object` 仅支持 PG trace store；Mongo 或无对象存储一律 `db` 内联；`auto` 同时判断 store mode 与 resolver** | 备选：给 Mongo 补 `storage_key` 字段（范围翻倍，暂不做） |

### 11.2 待确认问题

1. **D13 分层范围**：P1 是 Layer 1（图片）+ Layer 2（>16 KiB Span body）一起上，还是先上 Layer 1 观察后再上 Layer 2？
2. **D14 回填**：是否接受默认 `auto` 回填（限速 20 行/s、可暂停、与归档错峰）？还是先手动跑一次 20k 行？
3. **D15 GC / Lifecycle 天数**：确认采用“归档 `DELETE ... RETURNING storage_key` 驱动删除（无需 `listObjects`）+ 68d Lifecycle 兜底”？还是把 Lifecycle 调到 **98/120d** 以覆盖归档停摆 >8 天？
4. **D10 ack 变更**：是否接受 HTTP ingest 200/202 不再代表已提交 PG（trace UI 秒级延迟）？这是消除 web worker 阻塞的关键。
5. **UAT / Prod `emptyDir` 挂载**：是否允许给 `core-ai-server` 挂 `emptyDir`（`sizeLimit: 2Gi`）以启用 `disk` 模式？
6. **Flyway 流水线**：若未来触发 P2 专用 PG，FBR 部署流水线能否增加第二个 Flyway task？

## 附录 A：需求与治理

### A.1 用户原始需求（2026-11-25）

> 1. “显然最好是不丢啊 如果有必要就单独一个PG来存，但是我希望这个是可配的 因为我不希望一个体验用户上来就要维护两套PG”
> 2. “更新文档 给出trace span只保留轻量对象存储引用的方案”

### A.2 需求追踪

| ID | 需求 | 落点 |
|---|---|---|
| R1 | 尽量不丢，按失败模式定义清晰预算 | §2.3 I4、§4.3–§4.4、§4.7、§5.8 |
| R2 | 不影响主请求流（双向隔离） | §2.3 I1–I2、§5.2.3–§5.2.4、§5.5 |
| R3 | **Trace/Span 在 PG 中只保留轻量对象存储引用，解决 PG 大载荷膨胀** | **§5.6、§5.4.1、D13/D14** |
| R4 | 默认一套 PG，对体验用户零额外运维（含无对象存储自动回退） | §5.1、§5.2、§5.6.3、D1、D5、D13、D16 |
| R5 | 专用 PG 可选、配置驱动、切库安全 | §5.1、§5.7、D8–D9 |
| R6 | 失败语义明确、可观测、可回滚 | §5.8–§5.9、§6、§9 |
| R7 | 本次只出设计，不改代码 | 全文；状态表 |

### A.3 文档治理

- 本文为 DRAFT v0.6；未批准实施；所有新增配置键、字段、类名、默认值均为提案。
- 源码事实集中在附录 B；实现前需用户确认 §11.1 的 D1–D16。

## 附录 B：源码事实

路径缩写：`...\` 表示 `d:\core-ng-project\core-ng\src\main\java\core\framework\`；`core-ai-server\...` / `core-ai-cli\...` 表示对应模块内相对路径。

| # | 事实 | 位置 |
|---|---|---|
| 1 | `Module.db(name)` 返回按 name 缓存的 `DBConfig` | `...\module\Module.java:105-111`；`...\internal\module\ModuleContext.java:114-128` |
| 2 | `DBConfig` 创建 `DatabaseImpl("db-"+name)`，绑定 `@Named` `Database`，注册 `PoolMetrics`（`pool_<name>_*`） | `...\module\DBConfig.java:37-55, 99-113`；`...\internal\resource\PoolMetrics.java:22-24` |
| 3 | `DatabaseImpl` 默认 `pool.size(5, 50)`、`timeout(15s)`（query/socket/checkout 共用） | `...\internal\db\DatabaseImpl.java:64-75, 161-197` |
| 4 | `PropertyManager` 仅对 properties 已声明的 key 做 env 覆盖；`.`→`_` 并大写 | `...\internal\module\PropertyManager.java:18-35, 44-55` |
| 5 | `TransactionManager` 的 `CURRENT_CONNECTION` / `CURRENT_TRANSACTION_STATE` 是 **static** ThreadLocal | `...\internal\db\TransactionManager.java:18-20, 30-63` |
| 6 | `Module.onShutdown` 在 `ShutdownHook.STAGE_5`；`DBConfig` 关库在 `STAGE_6` | `...\module\Module.java:28-30`；`...\module\DBConfig.java:43` |
| 7 | `LocalSpanProcessor` 队列 10,000 / 64 MiB / 1 MiB；无重试；`shutdown()` 不 drain、`forceFlush()` no-op | `core-ai-server\...\trace\spi\LocalSpanProcessor.java:44-54, 256-295, 308-316` |
| 8 | `OTLPController` / `IngestController` 任何异常统一返回 400 | `OTLPController.java:29-39`；`IngestController.java:38-46, 53-65` |
| 9 | CLI `HttpTraceUploader` 非 200 仅写 debug 日志，不重试；`FLUSH_TIMEOUT=15s` | `core-ai-cli\...\trace\HttpTraceUploader.java:35, 177-198` |
| 10 | `OTLPIngestService` 逐 span 写入，调主库 `agentRunStore`/`chatSessionStore`/`modelPricingService`，无重复键 catch；root span 先 `saveSpan` 再 `upsertTrace` | `OTLPIngestService.java:74-92, 143-202, 210-268, 380-395, 432-438` |
| 11 | `IngestService` 逐 span 写入，可携带 `payloads` 列表 | `IngestService.java:77-120, 202-260`；`IngestRequest.java:8-17` |
| 12 | `TracePayloadStore` 单图上限 12 MB、trace 8 MB、hydrate 2 MB；**`store()` 吞掉 `RuntimeException` 返回 `false`，`Compactor` 随即写入 `[image omitted ...]`** | `TracePayloadStore.java:36-40, 219-233, 248-265` |
| 13 | `ObjectStorageService` 已抽象 Azure Blob / MinIO，支持 `uploadObject(byte[])`、`downloadObject`、`exists`、`deleteObject`、`generateDownloadCredential`；`ObjectStorageServiceResolver.artifactContainer()` 提供私有容器 | `blob\ObjectStorageService.java:13-52`；`blob\ObjectStorageServiceResolver.java:36-94` |
| 14 | `TracePayloadController` 已提供受权读图端点 `GET /api/traces/:traceId/payloads/:hash`；`TraceService.spans()` 列表不查 payload 列 | `trace\web\TracePayloadController.java:25-52`；`trace\service\TraceService.java:241-263` |
| 15 | `PgSpanStore.insert` 普通 INSERT；`bulkInsert` 与 `PgTracePayloadRepository.store` 已用 `ON CONFLICT DO NOTHING` | `PgSpanStore.java:105-131`；`PgTracePayloadRepository.java:26-30` |
| 16 | 索引与表：`spans_span_id_uidx`、`traces_trace_id_uidx`、`trace_payloads` 主键 `(trace_id, blob_hash)`、daily stats 表 | `V32__spans.sql:33`；`V35__traces.sql:33, 48-54`；`V36__runtime_and_daily_stats.sql:60-109` |
| 17 | 3 个继承主库事务 `PagedBackfill` 的 trace 迁移服务 | `TraceDailyStatsMigrationService.java`；`AnalyticsDailyStatsMigrationService.java`；`TracePayloadMigrationService.java` |
| 18 | `StartupDependencyCheck` 仅检查未命名 `Database` | `ServerApp.java:172-176`；`StartupDependencyCheck.java:36-42` |
| 19 | `StaleRunCleanupService` 在 `trace == null` 时将超期未结束 `AgentRun` 标为失败 | `StaleRunCleanupService.java:63-75` |
| 20 | 其他读取 trace 表的服务 | `CostAlertService`、`AdminAnalyticsService`、`ApiUserUsageService`、`ProjectQueryService`、`ProjectStatsQueryService`、`ForYouService`、`LlmMetricsService`、`AgentMemoryConsolidationJob`、`AgentMemoryService`、`SessionShareTraceService` |
| 21 | UAT 精确体量交叉核对：`app.trace_payloads` 实际 **20,124+ 行**（Mongo `trace_payload_blobs` 回填 20,077 行 / 8.11 GB，均值 ~450 KB，OOM 报告中的 290 行系 `pg_stat` 过期估算）；`app.spans` 19 GB / 181,702 行；12:03 2Gi OOM + 16s failover；19:38 为 `app.users` 行锁 + 配额同步 15s 08006 | `docs/cn/design-mongo-decommission.md:172, 198`；`docs/validation/2026-11-23-uat-pg-oom-analysis.md:14-37, 182-198, 250-345` |
| 22 | P1/P2/P3 实测：45.8% 活跃会话含内联图片（均值 9.5 MB，P90 25.8 MB）；P3 队列字节预算生效后最大深度 24 | `docs/validation/2026-11-24-uat-runtime-metrics-and-heap-review.md:12-21, 72-98` |
| 23 | `ObjectStorageService` 无 `listObjects` 方法（Azure 实现为手拼 SAS HTTP 请求）；`TracePreviewExtractor` 倒序解析 `messages` 最后一条 `role=user` 文本（上限 200 字符）；core-ng HTTP `maxEntitySize` 默认 10 MB | `blob\ObjectStorageService.java:13-52`；`blob\AzureObjectStorageService.java:43-80`；`trace\service\TracePreviewExtractor.java:14-48`；`GatewayAudioController.java:40` |

## 附录 C：Review 与修改历史

### C.1 版本记录

| 版本 | 日期 | 作者 | 修改 |
|---|---|---|---|
| v0.1 | 2026-11-25 | core-ai | 初稿：三条写入路径、五个耦合点、`TraceSpanBuffer`、命名 pool、自定义二进制 segment WAL spool、幂等门控 + 对账、专用 PG、P0–P3 |
| v0.2 | 2026-11-25 | core-ai | 第一性原理 Review 修订：增强 `memory` 为默认、单批文件 `disk` spool、天然幂等 totals 重算、修复 `TracePayloadStore` 吞异常与 3 个 `PagedBackfill` 串库漏洞、收紧主池、解耦主库读取、补齐 CLI 重试与切库影响面 |
| **v0.3** | **2026-11-25** | **core-ai** | **更正 `app.trace_payloads` 行数口径（~20,124+ 行 / ~450 KB，修正 OOM 报告 290 行估算偏差）；新增完整的 §5.6 Trace/Span 轻量对象存储引用方案（D13）并整合进消费流水线、配置、测试与分阶段路线** |
| v0.4 | 2026-11-25 | core-ai | 修正共享 CAS 生命周期（引用感知 GC，禁止按对象 mtime 删除）、拆分 `ref_hash`/`object_hash` 两个哈希域、HTTP ingest 全异步（200/202 = 已入 buffer）、主池默认保持 50、maxRecord 9 MiB、历史回填（D14）与 Mongo/无对象存储边界（D16） |
| **v0.5** | **2026-11-25** | **core-ai** | **终审收口：GC 改为 PG 归档 `DELETE ... RETURNING storage_key` 驱动按 `storage_key` 查零引用删除（消除不存在的 `listObjects` 依赖与跨月 `object_hash` 误拦）、回填补齐 `VACUUM FULL`/`pg_repack` 物理缩容步骤、Layer 2 `preview` 对齐 `TracePreviewExtractor` 语义提取、理顺 P0 轻量 `MemoryTraceSpanBuffer` 边界并清理编号/旧文案残留** |
| **v0.6** | **2026-11-25** | **core-ai** | **复核补丁：对象键月份冻结（新写入/回填只写当前月，GC 只删已关闭月份 key，消除 delete/write 竞态）；补齐 `deleteForTraces` 返回 `storage_key`、归档删除顺序与 Layer 2 body key 收集契约；修正 `VACUUM FULL` 耗时/临时磁盘/长锁表述；明确 68d Lifecycle 的 8 天归档延迟边界；修复 §5.6.6 截断与 v0.4 残留** |
| **v0.7** | **2026-12-01** | **core-ai** | **§5.7 独立 trace PG 实施记录：`TraceDbModule`/`TraceDbCheck` 上线、`flywayMigrateTrace`/`flywayMigrateAll` 构建任务、dev `postgresql-trace` 集群切库验收与期间发现的 Flyway `defaultSchema` 陷阱（附录 D）** |

### C.2 v0.3 核心增量说明

> 以下是 v0.3 的增量原文；其中“按月 Lifecycle 回收”和 `{sha256}` 路径已被 v0.4 的引用感知 GC 与 `ref_hash/object_hash` 拆分取代，见 C.3/C.4。

1. **精确口径校正**：结合 `design-mongo-decommission.md:198`，澄清 UAT `app.trace_payloads` 为 ~20,124+ 行 / ~10 GB（均值 ~450 KB），明确膨胀根因是按 `(trace_id, blob_hash)` 跨多轮对话重复存储 + Base64 不可压缩文本 + 历史全量回填。
2. **新增 §5.6 Trace / Span 轻量对象存储引用方案（D13）**：
   - **Layer 1（图片外置）**：原始二进制按月内容寻址键 `{envPrefix}/trace-blobs/{YYYY-MM}/{sha256[0..1]}/{sha256}` 存入私有对象存储，实现跨 Trace 全局去重；PG `app.trace_payloads` 仅保留 ~150 B/行轻量引用映射用于 `TracePayloadController` 权限校验防越权（10 GB → ~3 MB）。
   - **Layer 2（大文本外置）**：`>16 KiB` 的 `span.input`/`output` 经 gzip 压缩存入 `{envPrefix}/trace-bodies/{YYYY-MM}/{traceId}/{spanId}.{in|out}.json.gz`，PG 仅保留 `$coreai_blob_ref` + 512 B 预览（19 GB → <1 GB）。
   - **一致性与兼容**：坚持“先对象存储 PUT → 后写 PG 引用”，杜绝悬空引用；按月分桶 + 容器 Lifecycle Policy 实现零竞态回收；旧数据无痛双读；无对象存储环境 `auto` 自动回退 PG 内联，对体验用户零门槛。

### C.3 v0.3 对象存储方案 Review（2026-11-25，AI 评审，非用户批准）

结论：**方向正确（原始二进制 + 内容寻址 + PG 轻量引用 + 跨 Trace 去重是图片容量问题的正解），但 §5.6 有 1 个 S1 生命周期正确性问题和 1 个 S2 哈希域兼容陷阱，修掉前不能实现。**

| ID | 级别 | 位置 | 问题 | 证据 / 示例 | 修改方向 |
|---|---|---|---|---|---|
| R9 | **S1** | §5.6.2 路径约定、§5.6.3「对象存储回收」 | 图片对象按 `{YYYY-MM}/{sha256}` 全局共享，但回收按对象 `LastModified + retentionDays + 7` 删除。对象可能在本月初写入、被月末的 trace 引用；到第 37 天对象被删，而引用它的 trace 才 7 天，仍在 30 天保留期内 → 合法 trace 的图片 404、归档 strict hydrate 失败 | 例：8/1 写入对象，8/31 的 trace 引用；9/7 对象 age=37d 被 Lifecycle 删除，trace age=7d | 不要用对象 mtime 直接删共享 CAS。改为引用感知 GC：按 `storage_key` 前缀检查 `trace_payloads` 是否仍有行（或该月 trace 是否全部归档）后才删；或把 Lifecycle 期限放宽到 `retention + 31 + 7` 天。Layer 2 的 body 对象每 span 独占，可按 mtime 删；Layer 1 不行 |
| R10 | **S2** | §5.6.3「写图片」 | 同一段里同时出现 `sha256 = SHA-256(rawBytes)`（对象键）和“与历史按 dataUrl 字符串算 hash 兼容”（`coreai-image://` 引用）。这是两个不同的哈希域；若实现时用 rawBytes 哈希生成 ref，现有按 `(trace_id, blob_hash=sha256(dataUrl))` 的查找和前端 ref 全部失效 | 现 `TracePayloadStore` 的 `blob_hash`/`coreai-image://` 是 `sha256(dataUrl)`；V35 主键 `(trace_id, blob_hash)`；`TracePayloadController` 按 ref hash 查行 | 明确命名两个域：`ref_hash = sha256(dataUrl)`（保持 `coreai-image://`/行主键不变）与 `object_hash = sha256(rawBytes)`（CAS 键）；PG 行保存两者的映射。加单测：同一图片两种 dataUrl 表示 → 两个 ref_hash、一个 object_hash |
| R11 | **S2** | §2.2 非目标、§5.6.3 | 不做历史回填，旧 10 GB 只能等 30 天归档自然淘汰；在这 30 天内 PG 仍背着 10 GB 图片和 TOAST/WAL 压力，OOM 风险没有立刻下降。用户的问题是“已经巨大”，不是“未来不再增长” | §1.1 `trace_payloads` ~10 GB；§2.2 明确“不停机回填…旧数据随 30 天归档自然淘汰” | 增加一个**有界、可暂停**的历史回填 job（约 20k 行）：按 `trace_id` 分页，读 `content` → 解 Base64 → CAS PUT → `UPDATE` 写 `storage_key`、清 `content`；失败重试、可断点续跑。放在 P1/P1.5，和归档错峰执行；若坚持不回填，必须在 §10 明确“30 天内 PG 容量风险仍在” |
| R12 | **S2** | §5.6.2 Layer 2、§5.6.3「读详情」 | `span.input/output` 被替换成 `$coreai_blob_ref` JSON 后，现有 `TracePreviewExtractor` 会把它当普通 JSON 解析，列表预览显示 ref 而不是用户内容；`TracePayloadStore.hydrate` 也只认 `coreai-image://`，不认识 body ref。设计只写了“返回 preview”，没有列具体改造点 | `TracePreviewExtractor.java:15-35` 解析 `input.messages`；`TracePayloadStore.hydrate` 只匹配 `coreai-image://` | 明确改造清单：`TracePreviewExtractor` 识别 `$coreai_blob_ref` 并读 `preview`；`TracePayloadStore` 增加 body ref 的 hydrate/read；列表查询不得解析大 body；`TraceService.span` 在 2 MB 内透明解压，超过返回 preview + 新 body 端点。补列表预览与详情 hydrate 的集成测试 |
| R13 | **S2** | §5.6.2 Schema、§5.6.3 写路径 | 该方案默认是 PG `app.trace_payloads`；Mongo trace store（`sys.trace.store.mode=mongo`）的 `TracePayloadBlob` 只有 `data`，没有 `storage_key`/`content_type`/`size_bytes` 字段，`auto` 会在 Mongo 模式下产生“对象存储可用但无法落引用”的不一致 | `TracePayloadBlob.java:15-33`；`TraceStoreModule` 的 Mongo 分支 | 明确 `sys.trace.payload.storage=object` 仅支持 PG trace store；Mongo 模式强制 `db`（或补 Mongo ref 字段与 repository）。`auto` 必须同时判断 `trace.store.mode==pg` 与 `objectStorageResolver.resolve()!=null` |
| R14 | S3 | §5.6.3「对象存储回收」 | 归档（30 天）与对象删除（37 天）没有先后保证；若归档 job 失败/积压，对象先被删，归档 strict hydrate 将永久失败。Layer 2 的 body 对象也有同样问题 | `TraceArchiveService` 在 30 天执行 strict hydrate；Lifecycle 37 天 | 增加“归档成功”作为删除门控：按 `{YYYY-MM}` 前缀，只有该月 trace 已全部归档/删除后才允许清理；或把删除交给引用感知 GC，不使用原生 Lifecycle 删除共享前缀 |
| R15 | S3 | §5.6.3「读图片」 | `sys.trace.payload.container` 默认复用 `archiveContainer()`；若对该容器配置整容器 Lifecycle，可能误删 `traces-archive/` 或其他 artifact；预签名 URL 也要确认容器私有与 TTL | `ObjectStorageServiceResolver.archiveContainer()` 同时被 `TraceArchiveService` 使用 | Lifecycle 必须按 `trace-blobs/`、`trace-bodies/` 前缀分别配置；文档写明容器复用边界与预签名 URL TTL；不要对整容器配置删除策略 |
| R16 | S3 | §5.6.2 `trace-bodies` | 对象键 `{traceId}/{spanId}.in.json.gz` 是每 span 独占，跨 trace 不去重；大文本在多轮会话中也可能重复（同一 tool result 被多次记录）。这不是错误，但“19 GB → <1 GB”的估算需要按实际 gzip 率与重复率标注为估算，不要当承诺 | §5.6.1 表 | 在 §5.6.1 标注估算口径与压测验证项；若重复率高，可考虑与 Layer 1 类似的月度 CAS（但会引入同样的生命周期问题，需引用感知 GC） |

### C.4 v0.4 对 Review 的处置（2026-11-25）

> R1–R8 来自 v0.3 前一轮外部 Review（正文未贴全文）；R9–R16 见 C.3。所有“采纳”都是 AI 设计修订，不代表用户批准。

| Review | 处置 | 落点 |
|---|---|---|
| R1 HTTP 线程同步写 PG | **采纳**：HTTP OTLP/CLI 一律入 buffer，200/202 = 已入 buffer；仅 buffer 满/不可用 503 | 结论摘要 §6、§2.3 I1、§4.3、§5.5、D5/D10、P0-3 |
| R2 `maxRecord=32 MiB` 与 HTTP 10 MB 冲突 | **采纳**：`maxRecord=9 MiB`，启动校验 ≤9 MiB；更大请求由 CLI/OTLP 拆分 | §5.1.2、§5.1.3、§7、D4 |
| R3 主池 50→25 未验证 | **采纳**：主池默认保持 50；trace pool 2..4；Dev 显式 45/4；启动连接预算校验 | 结论摘要 §5、§5.2.3、D1、P1-1 |
| R4 10 GB payload 外置优先级 | **采纳**：对象存储 Layer 1/Layer 2 进入 P1，不再放 P1.5 | §5.6、§9.2 |
| R5 下游读方缺自动化约束 | **采纳**：P1-8 CI 架构测试，trace 表只能经 trace store/`@Named("trace")` | §7.4、§9.2 |
| R6 `disk` 200 与 fsync 语义 | **采纳**：默认 `fsync=file`；`fsync=none` 仅接受进程级，不承诺节点掉电 | §5.1.2、§5.3.3 |
| R7 CLI one-shot 截断重试 | **采纳**：退出前 `flush`，重试预算纳入 `FLUSH_TIMEOUT` | §5.5、P0-2 |
| R8 `ReadableSpan` 字节低估 | **采纳**：预算估算计入 events/links/对象开销，压测校验 | §4.2、§7.1 |
| **R9 共享 CAS 按 mtime 删除** | **采纳**：默认 `gc.mode=references`；`lifecycle` 仅 `retention>=68d` 兜底；归档失败禁止清理该月 | §5.6.5、D15、§10 |
| **R10 ref_hash/object_hash 混用** | **采纳**：两域命名分离，PG 行保存映射；单测“两种 dataUrl → 两个 ref_hash/一个 object_hash” | §5.6.2、§5.6.3、§7.1、D13 |
| **R11 历史不回填** | **采纳**：D14 有界回填（auto/限速/可暂停/断点续跑），P1-3b | §5.6.6、§9.2、D14 |
| **R12 Layer 2 预览/hydrate** | **采纳**：`TracePreviewExtractor` 读 `preview`；`TracePayloadStore` 支持 body ref；新增 body 端点；列表零对象存储读 | §5.6.8、§7 |
| **R13 Mongo 模式** | **采纳**：`object` 仅支持 PG trace store；Mongo/无对象存储 `auto` 回退 `db` | §5.6.7、§5.1.3、D16 |
| **R14 归档与删除顺序** | **采纳**：归档成功是删除门控；GC 不用对象 mtime 直接删共享前缀 | §5.6.5、§10 |
| **R15 容器复用** | **采纳**：Lifecycle 仅按 `trace-blobs/`、`trace-bodies/` 前缀；不对整容器配置 | §5.6.2、§10 |
| **R16 文本估算** | **采纳**：§5.6.1 标注估算口径；压测验证 | §5.6.1、§7 |

### C.5 v0.4 终审与 v0.5 收口（2026-11-25）

| ID | 级别 | 问题 | v0.5 收口 |
|---|---|---|---|
| R17 | **S1** | §5.6.5 依赖 `listObjects`（`ObjectStorageService` 无此方法）且按 `object_hash` 查询会误拦跨月旧 `storage_key` 的删除 | 改为由 `TraceArchiveService.deleteArchivedTraces()` 的 `DELETE ... RETURNING storage_key` 直接驱动，按 `WHERE storage_key = ? LIMIT 1` 零引用后调现有 `deleteObject`；68d Lifecycle 仅兜底崩溃孤儿 |
| R18 | **S2** | §5.6.6 历史回填仅 `UPDATE content=NULL`，PG 不会自动归还 10 GB 磁盘空间给 OS | 补齐低峰 `VACUUM FULL app.trace_payloads`（或 `pg_repack`）物理缩容步骤与退出标准（`<20 MB`） |
| R19 | **S2** | §5.6.2 Layer 2 写“前 512 字符预览”，会截成 system prompt，破坏 `TracePreviewExtractor` 倒序取最后一条 user 消息的语义 | 卸载前先调 `TracePreviewExtractor.extract(rawInput)` 生成语义 `preview` 写入 `$coreai_blob_ref` |
| R20 | S3 | P0 两个 `P0-3` 重复且 HTTP 异步入队缺少承载 buffer；§1.5/§2.1/§8 残留“收紧主池”；§2.2 重复项；§2.3/§7.2 编号错乱 | P0-3 明确引入轻量 `MemoryTraceSpanBuffer`（支撑 9 MiB HTTP 入队）；全量清理旧文案与编号 |

**结论**：v0.5 收口了 R17–R20；v0.6 复核又补齐 R21–R26 的实现契约与运维边界（见 C.6），现在可进入用户决策拍板（§11.1 D1–D16）与 P0 实施。

### C.6 v0.6 复核补丁（2026-11-25，AI 复核，非用户批准）

结论：R17–R20 方向正确；但 R17 的 `DELETE ... RETURNING` 还缺落地契约，R18 的 `VACUUM FULL` 时间/空间估算过于乐观，且“当月 key 删除”存在删写竞态、先删 payload 再删 trace 会永久卡住归档。v0.6 已补：

| ID | 级别 | 问题 | v0.6 处置 |
|---|---|---|---|
| R21 | **S1** | `TracePayloadStore.deleteForTraces()` 当前返回 `void`，归档服务拿不到 `storage_key`；且 `deleteArchivedTraces()` 当前先删 spans，Layer 2 body key 会丢 | §5.6.5 步骤 0、§5.6.8：`deleteForTraces` 返回 `List<String>`；PG 用 `DELETE ... RETURNING`；先收集 body refs 再删 spans；明确删除顺序 |
| R22 | **S1** | 新写入 `exists()` 命中后跳过上传，归档 GC 若删除**当月** key，随后 PG 写入引用 → 悬空 | §2.3 I13、§5.6.2/§5.6.3/§5.6.5：对象键月份冻结；新写入/回填只写当前月；GC 只删已关闭月份 key，当月 key 跳过 |
| R23 | **S2** | `VACUUM FULL` 被描述为 1–2 秒短锁；实际全表重写、全程 `ACCESS EXCLUSIVE`、需临时磁盘 | §5.6.6、§10、P1-3b：不再承诺耗时；预留约表大小磁盘；优先 `pg_repack`；写入短暂阻塞由 ingest buffer 吸收 |
| R24 | **S2** | 68d Lifecycle 在归档延迟超过 8 天时会删除仍未归档 trace 的有效对象 | §5.1.2、§5.6.5、§10：明确 8 天 margin；建议 98/120d，或在归档异常时暂停 Lifecycle 并告警 |
| R25 | S3 | §5.6.6 末尾截断；§5.1.2 仍标 v0.4；`gc.mode`/`retention.days` 文案互相矛盾 | 已修复并统一 v0.6 |
| R26 | **S1** | 现有 `deleteArchivedTraces()` 先删 payload 行、再删 trace；若 trace 删除失败，下一次归档 strict hydrate 因 payload 缺失失败，trace 永久卡死 | §5.6.5 步骤 0：PG 对象模式在同一 trace-DB 事务内删 spans/traces/payloads 并 `RETURNING storage_key`，提交后再 GC；若不做事务，至少 traces 先于 payloads + 孤儿 payload 清理 job |

**新增待确认**：D15 的 68d Lifecycle 默认值是否改为 98/120d，以覆盖归档停摆；这是 R24 的唯一未决参数。


---

## 附录 D：独立 trace PG 实施与 dev 切库记录（2026-12-01）

本节记录 §5.7（Q10：可选独立 trace PG）从设计落到 dev 的实际结果，供 UAT/prod 复用。**只覆盖独立 PG 这一条线**，不改变本文其余章节的提案状态。

### D.1 已实现

| 组件 | 位置 | 说明 |
| --- | --- | --- |
| 命名数据源 | `ai.core.server.TraceDbModule` | `@Named("trace")`，pool `1..4`、timeout `10s`；未配置 `sys.trace.db.url` 时回退主库，回退开关 `sys.trace.db.enabled=false` |
| 启动自检 | `ai.core.server.TraceDbCheck` | 连通性 + 5 张 trace 表 + 连接预算；日志分别输出 `trace database verified` / `trace database schema verified, tables=5` / `trace connection budget verified, planned=.., maxConnections=..` |
| 迁移任务 | `buildSrc/src/main/kotlin/DBMigration.kt`、`db-migration.gradle.kts` | `flywayMigrateTrace`（只读 `SYS_TRACE_DB_URL/USER/PASSWORD`，用户密码回退 `SYS_DB_*`）、`flywayMigrateAll`（主库 + 配置了 trace URL 时同迁） |
| 切库手册 | `docs/cn/runbook-trace-db-cutover.md` | 10 节，含失败矩阵与回滚步骤 |

### D.2 dev 切库执行与验收证据

| 步骤 | 事实 |
| --- | --- |
| 独立集群 | CNPG `postgresql-trace`（`dev-ai`），1 实例，PG 16.15，`csi-ssd-wait` 10Gi，`max_connections=200`（trace pool 每副本 4，`planned=18`）；`initdb` 预建 `dataset_reader` 角色与 `pg_trgm` 扩展，否则共用迁移集会在 V1/V13 失败 |
| 迁移 | `flywayMigrateTrace` 首次执行 7m35s，`public.flyway_schema_history` 到 V66，`applied=64`、`failed=0`；重跑 1m05s 成功且 history 不变（幂等） |
| 日统计同步 | 主库 → trace 库：`app.trace_daily_stats` 1658 行、`app.analytics_daily_stats` 317 行，行数与日期区间两侧一致 |
| 配置注入 | Deployment 通过 `secretKeyRef` 引用 CNPG 生成的 `postgresql-trace-app`（`username`/`password`），仓库中不落密码明文 |
| 启动日志 | `trace datasource configured, dedicated=true, pool=1..4, timeout=10s`；`trace database verified`；`trace database schema verified, tables=5`；`trace connection budget verified, planned=18, maxConnections=200` |
| 写路径 | 通过 `/api/traces/ingest` 注入合成 trace（3 spans）：trace 库 `count=3`，主库 `count=0` |
| 读路径 | `GET /api/traces/{traceId}/spans/{spanId}/body` 返回 200 与存储在该库的 payload 正文 |

### D.3 实施中发现的坑：Flyway 默认 schema

`V1__dataset.sql` 末尾执行 `ALTER ROLE core_ai SET search_path = app, dataset`。首次迁移以创建时的 `current_schema()=public` 建立 history 表；此后连接默认 schema 变成 `app`，Flyway 未显式声明 schema 时会去找 `app.flyway_schema_history`，于是 `flywayInfo` 显示 `<< Empty Schema >>`、`flywayMigrate` 报 `Found non-empty schema(s) "app" but no schema history table`。主库历史上也留下了同样的两份 history（`public` 只有 V1，`app` 才是有效表）。

处置：`flywayMigrateTrace` 内部固定 `flywayTask.defaultSchema = "public"`；手工跑通用任务时必须显式 `-Dflyway.defaultSchema=public`。commit `ce4056052`。

### D.4 dev 的已知数据缺口（符合 §5.7.2 的取舍，未回填）

切库前主库 `app.spans` 53,827 行 / `app.traces` 487 行 / `app.trace_payloads` 19 行仍留在主库，切库后不再可见；只同步了两张预聚合日统计表，保证 Admin Analytics 与用量趋势连续。dev 接受该缺口，UAT/prod 若要保留历史需额外回填。

### D.5 本次未做

- 回滚演练（去掉 `SYS_TRACE_DB_URL` 重启验证回退到主库）未执行，仅按 runbook 第 8 节准备。
- UAT / prod 切库未执行；两者仍 `dedicated=false`。
- 主库历史 trace 行的清理/归档未执行，作为后续运维项。
