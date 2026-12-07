# Admin Sandbox 观测与管理看板技术设计

## 1. 背景与目标

`core-ai-server` 此前仅通过 `/api/admin/runtime/stats` 暴露了聚合计数（`claimsLive`、`directCrsLive`、`createsFailedTotal` 等），Admin 后台缺少 Sandbox 实例级对账、故障根因归因及运维操作入口。

本设计在 Admin 侧栏下新增 `/admin/sandboxes` 控制台（复用 `system.manage` 权限），解决以下问题：

1. **多副本集群三方实时对账**：合并 K8s 实态（`SandboxClaim` / Direct `Sandbox` CR / `SandboxWarmPool` / 底层 `Pod`）、PostgreSQL 持久绑定（`app.sandbox_bindings`）与最新快照（`app.sandbox_snapshots`），识别 `BOUND` / `ORPHAN_CR` / `DANGLING_BINDING`。
2. **两级 OOM 与全量故障诊断**：
   - **容器/K8s 级**：解析 Pod `status.reason`、`conditions[]`、`containerStatuses[].state` & `lastState.terminated`（捕获重启前的 `OOMKilled` / `exitCode=137`）以及 K8s Namespace Events（`OOMKilling`、`Evicted`、`FailedScheduling`、`ImagePullBackOff`、`CrashLoopBackOff`），支持按 `previous=true` 拉取崩溃前日志。
   - **子进程/Runtime 级**：`core-ai-sandbox-runtime` 读取 Linux cgroup v2/v1 内存用量、上限及 `memory.events.oom_kill` 计数；在命令退出异常且 `oom_kill` 计数递增时标记 `oom_killed=true`，由 Server 落库 `SUBPROCESS_OOM_KILLED`，补齐“PID 1 存活但 Python/FFmpeg 子进程被 OOM Killer 杀死”的盲区。
   - **删除前采样落盘**：在 `LazySandbox` 触发 `REPLACING`、TTL 过期清理或管理员删除前自动采样 K8s 诊断并持久化到 `app.sandbox_events`（Flyway `V70__sandbox_events.sql`），确保资源被清理后仍可事后回溯。
3. **受控运维操作**：支持手动触发快照、延长 TTL（同步更新远端 `shutdownTime`）、安全删除（可选先快照）与带 `dryRun` 预览的孤儿资源清理，操作全部写入审计事件。

## 2. 故障分类码（`SandboxFailureCode`）

| 分类 | `failureCode` | 数据来源 |
| :--- | :--- | :--- |
| 内存 OOM | `CONTAINER_OOM_KILLED` | K8s `terminated`/`lastState.terminated.reason == OOMKilled` 或 `exitCode=137` + `OOMKilling` Event |
| 内存 OOM | `SUBPROCESS_OOM_KILLED` | Sandbox runtime cgroup `oom_kill` 增量 > 0 |
| 磁盘空间 | `DISK_FULL` | 工具失败返回 `no space left on device` |
| K8s 驱逐/调度 | `POD_EVICTED` / `POD_UNSCHEDULABLE` | Pod `status.reason == Evicted` / `PodScheduled=False` / `FailedScheduling` |
| 镜像与崩溃 | `IMAGE_PULL_ERROR` / `CRASH_LOOP` / `POD_GONE` | `ImagePullBackOff`、`CrashLoopBackOff`、Pod 404 |
| 创建与配额 | `QUOTA_EXCEEDED` / `WARM_POOL_EXHAUSTED` / `CREATE_TIMEOUT` / `PROVIDER_ERROR` | `SandboxManager` / `AgentSandboxProvider` acquire 路径 |
| 运行与快照 | `RUNTIME_TIMEOUT` / `RUNTIME_UNREACHABLE` / `SNAPSHOT_CAPTURE_FAILED` / `SNAPSHOT_RESTORE_DEGRADED` | Runtime 响应与 `SandboxSnapshotService` |
| 正常回收 | `TTL_EXPIRED` / `IDLE_EVICTED` / `MEMORY_EVICTED` / `ADMIN_RELEASED` | 生命周期策略与管理员操作 |

## 3. 核心接口（`/api/admin/sandboxes`）

- `GET /api/admin/sandboxes/overview`：集群数量拆分、Warm-Pool 余量、近 24h 按 `failureCode` 统计
- `GET /api/admin/sandboxes`：实例对账列表（支持关键字、类型、状态、仅异常、仅 OOM、仅孤儿筛选）
- `GET /api/admin/sandboxes/:id`：实例详情（Pod 容器终止态、K8s Events、Runtime `/health` 内存/磁盘/异步任务、快照历史、持久化生命周期事件流，兼容已销毁历史实例）
- `GET /api/admin/sandboxes/:id/logs`：容器日志（支持 `tailLines` 与 `previous=true` 查看崩溃前日志）
- `GET /api/admin/sandboxes/events`：全集群故障与生命周期事件流查询
- `POST /api/admin/sandboxes/:id/snapshot`：立即手动快照（复用当前会话 epoch，避免使活跃 `LazySandbox` 的后续快照失效）
- `POST /api/admin/sandboxes/:id/renew`：续期 TTL
- `DELETE /api/admin/sandboxes/:id`：删除实例（默认拒绝删除活跃 Turn/后台任务中的 Sandbox，且 `snapshotBeforeDelete=true` 时若快照失败则中止删除，除非显式传 `force=true`）
- `POST /api/admin/sandboxes/prune-orphans`：清理孤儿 CR / 悬空绑定（支持 `dryRun=true` 预览，自动跳过 `workspace` 持久化沙箱）

## 4. 可靠性与性能保障

- **子进程 OOM 精确判定**：Go Runtime 仅在命令退出码为 `137` 且 cgroup `oom_kill` 计数递增时标记 `oom_killed=true`，防止并发命令误归因。
- **不阻塞热路径**：`LazySandbox` 替换前与 `AgentSandboxCleanupService` 清理前的 K8s 诊断采样均限定在 1.5s 超时内完成，超时直接降级记录不阻塞恢复。
- **反雪崩优化**：`AdminSandboxReconciler` 一次全量拉取 `Sandbox` CR 同时拆分 Direct / Workspace，采用 4s 短 TTL 缓存复用集群视图（写操作即时失效），批量查询最新快照消除 N+1 SQL，并对列表页健康探测限定 800ms 快速超时。
- **日志安全与审计**：`/logs` 自动脱敏常见 Bearer / API Key 令牌模式，并将每次日志查看记录为 `ADMIN_ACTION` 审计事件。
