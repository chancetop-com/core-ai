# Core AI 自主开发 Agent 与自定义 Dev Sandbox — Tech Design

## 1. 文档信息与版本

| 项目 | 内容 |
|---|---|
| 状态 | **DRAFT；待用户 Review；未批准实施** |
| 文档版本 | v0.1 |
| 创建日期 | 2026-11-29 |
| 需求提出者 / Reviewer | 用户；尚未批准方案或实施 |
| 作者 | core-ai 架构设计（worktree 分支 `agy/autonomous-dev-agent`，基于 `origin/master`） |
| 产品入口 | Agent 编辑器 Sandbox/Workspace 配置、Web Chat 会话、`core-ai-cli agent run`、Settings → Workspaces、Workspace Terminal |
| 目标 | 为 `core-ai` 增加专属自主开发 Agent 与自定义 Dev Sandbox 镜像，在持久化 Workspace 中自主完成「读 Tech Design → 改代码 → 编译 → 单测与门禁 → 自查 → 出分支/PR → 汇报结果与风险」的端到端开发闭环，并支持跨 session 续跑 |
| 本次交付 | 仅技术设计文档（`docs/cn/design-autonomous-dev-agent.md`）；不修改任何源码、不改 VERSION、不提交/推送、不部署、不执行迁移、不修改 `fbr-env-project` |
| 事实与提案 | 第 4 章为当前工作区源码核对事实（均标注 `文件:行号`，无法确认项标注「待确认」）；第 5–10 章为目标设计与实施提案，所有新增字段/脚本/镜像/Workflow 均尚未实施 |

### 版本历史

| 版本 | 日期 | 变更摘要 |
|---|---|---|
| v0.1 | 2026-11-29 | 初稿：完成源码现状核对、镜像与 Agent 方案选型、全链路详细设计、决策台账（D1–D12 / U1–U7）、失败矩阵、dev 环境 E2E 测试计划与 P1–P3 分阶段落地规划 |

### 结论摘要

1. **镜像分层复用，不污染通用 runtime（D1）。** 基于现有 `chancetop/core-ai-sandbox-runtime:<version>` 叠加独立分层构建 `chancetop/core-ai-sandbox-dev:<runtimeVersion>-dev.<rev>`，只追加 Temurin JDK 25、Go 1.22、Gradle 9.3.0 分发包与少量构建工具（增量约 750 MB）；通用聊天 warm pool 不受任何体积膨胀影响，且底层 runtime 二进制与 `core_ai_session` SDK 协议天然同步。
2. **先补一条关键产品缺口再跑闭环（D3）。** 源码核对发现 `WorkspacePolicy` 只传 `(enabled, sizeGb, profile)`，`WorkspaceCreator.resolveDefault()` 硬编码全局 `config.image`，导致 Agent 配置的自定义镜像不会自动落到新建默认 Workspace。P1 最小代码改动是把 `image`（受前缀白名单校验）及可选 `bootstrapScript`/`startScript`/`idleSleepMinutes` 传导至默认 Workspace 创建与 `POST /api/workspaces`。
3. **Agent 在 P1 采用产品内创建而非内建 seed（D2）。** 自主开发 Agent 的 prompt、skills、模型偏好在试点期迭代频繁，且需要开启 `enable_memory=true` 积累仓库踩坑记忆；共享系统 Agent 必须关闭 memory（防跨用户泄漏）。P1 由开发者在产品内创建自有 Agent（配合文档化配置模板），P2 成熟后再评估是否纳入可 fork 模板。
4. **长构建靠已落地的 2 小时异步任务通道 + 分步检查点，不靠拉高同步超时（D9）。** 源码核对确认 Workspace Pod 已注入 `MAX_ASYNC_TASKS=10`、`ASYNC_MAX_TIMEOUT_MS=7200000`（2h）、`ASYNC_TASK_RETENTION_MS=7200000`（2h），且 `WorkspaceService.sessionBusy` 已感知 `hasOpenSandboxTask(sessionId)`（构建期间自动保活不休眠）。单 turn 墙钟上限为 3600s（`SessionTurnWatchdog`），因此采用「后台任务 + 日志重定向 + 分步检查点写入 `NOTES.md` + 跨 turn/session 续跑」。
5. **凭据不落持久卷，但必须补齐 GitHub 与网络硬护栏（D6、D8、D10）。** `require_github_installation_token` 已把 1 小时短期 token 写入 `/tmp/.core-ai/credentials`（emptyDir，随 Pod 销毁）。但源码核对发现 `GitHubInstallationTokenService` 当前申请 token 未限定 `repositories`/`permissions`，且 `WorkspaceSandboxCRBuilder` 未下发网络策略标签。必须依赖 GitHub 分支保护 + git `pre-push` hook 兜底禁止直推 `master`，并在 P2 收窄 token 范围与落地静态 NetworkPolicy。
6. **私有仓库 clone 放在首轮工具调用而非 `bootstrapScript`（D6）。** `bootstrapScript` 在 runtime 启动阶段运行，此时尚未签发 GitHub installation token；因此 `bootstrapScript` 只负责目录骨架、git identity、`.core-ai/env` 初始化与工具链自检，由 Agent 首轮调用 `require_github_installation_token` 后再执行幂等 clone/fetch 与依赖预热。
7. **`core-ai-cli agent run --attach-file` 已天然走持久化 Workspace。** 源码核实其经 A2A → `AgentSessionManager.createSessionFromAgent()` 创建标准会话并绑定 Workspace，配合 `--detach` / `--context-id` 可作为除 Web Chat 之外的一等投喂入口。

---

## 2. 用户需求原文

> workspace persistent的目标之一就是跑通core-ai的自主开发测试流程，而人只需要提供techdesign即可，这需要有一个专门的agent和一个自定义的sandbox，你把这个给agy让它写个文档设计一下具体实施方案

### 需求追踪

| ID | 需求拆解 | 设计落点 |
|---|---|---|
| RQ1 | 依托持久化 Workspace 跑通 `core-ai` 自身开发与测试流程 | §6.2、§6.5、§9（E2E-10） |
| RQ2 | 人只需提供 Tech Design，Agent 自主读设计、改代码、编译、测试、自查、出分支/PR 并汇报 | §6.3、§6.6、§6.7 |
| RQ3 | 需要一个专门的自主开发 Agent（配置、提示词、工具、Skills、Subagents、预算） | §5.2、§6.3 |
| RQ4 | 需要一个自定义的 Dev Sandbox 镜像（满足 Java 25 / Gradle / Node / Go 构建测试链） | §5.1、§6.1 |
| RQ5 | 跨 session / 跨休眠可继续，长耗时构建测试不被中断或静默丢工作 | §6.2、§6.5、§8 |
| RQ6 | 严格安全边界与可观测性，可分阶段在 dev 落地验收 | §6.4、§6.7、§6.8、§9、§10 |

---

## 3. 目标与非目标

### 3.1 目标

1. **可运行的自定义 Dev 镜像**：在现有 `core-ai-sandbox-runtime` 能力（Go runtime、Node 24、Python 3.12、git、gh、Chromium）之上补齐 `core-ai` 自身构建与测试所需的完整工具链（Temurin JDK 25、Go 1.22、Gradle 9.3.0 分发包），可独立编译并运行 `core-ai`、`core-ai-api`、`core-ai-server`、`core-ai-frontend`、`core-ai-sandbox-runtime`、`core-ai-sandbox-terminal-gateway`、`core-ai-desktop` 的构建与测试门禁。
2. **开箱可用的 Workspace 绑定链路**：解决自定义镜像与初始化脚本无法从 Agent 配置自动传导到默认 Workspace 的缺口，使开发者创建会话后自动获得具备正确镜像、规格（`workspace-build`）和目录约定的持久化环境。
3. **专属自主开发 Agent 规范**：给出可直接落地的 Agent 定义（System Prompt 结构、工具集、Skills、Subagents、模型与 turn/timeout 预算、memory 开关），使 Agent 按固定工程工作流执行并产出结构化 PR 与风险报告。
4. **长任务与跨 session 连续性**：明确 10–30 分钟构建/测试在同步上限（600s）、异步上限（7200s）、单 turn 看门狗（3600s）、租约（600s）、休眠（15–30min）与最大运行时间（8h）交互下的可靠运行方案与续跑协议。
5. **人机协作与安全护栏**：定义 Tech Design 投喂方式、完成定义（DoD）、人工卡点（Review/Merge/部署）、凭据不落盘机制及硬性防误操作护栏。
6. **可验证的 dev 落地路径**：提供明确区分「代码改动（可交 Agent）」与「运维操作（必须人来）」的 P1–P3 分阶段计划及 dev 环境 E2E 验收用例。

### 3.2 非目标

以下事项明确**不在本设计范围内**：

| 非目标 | 原因与边界 |
|---|---|
| 多租户计费、成本分摊或面向外部客户开放 | 当前面向内部 `core-ai` 研发团队在 dev/受控环境跑通自举研发，沿用既有 per-user 配额即可 |
| 替代 GitHub Actions CI | Workspace 内自测是「提交前快速反馈」；PR 合入仍以 GitHub Actions（`core-ai-check.yml`、`sandbox-check.yml`、`server-build.yml` 等）为最终门禁 |
| 自动 Merge PR 或直接 Push 到 `master`/`main` | 合入必须经过人工 Code Review 与分支保护审批 |
| 自动部署、执行 Flyway 迁移、修改 `VERSION` 发版或修改 `fbr-env-project` | 属于高危运维/发布变更；Agent 可编写迁移 SQL 文件（只写不应用），但严禁触发部署或改动集群配置 |
| P1 阶段支持 `core-ai-cli` GraalVM `nativeCompile`（D12） | GraalVM JDK 21+/25 native-image 体积大（>1.5 GB）且单次编译峰值内存常超 8 GiB，列为 P3 可选扩展；P1 仅跑 `:core-ai-cli:releaseCheck`（JVM 单测 + 静态检查） |
| 同一 Workspace 的多会话并发写协作 | 持久化 Workspace 单写者模型由 turn lease + RWO PVC 保证，不支持多写者合并；并行任务应使用独立 Workspace |
| 常驻 VM / Always-on Devbox 或公网端口预览 | 沿用按需唤醒 + 空闲休眠模型，不暴露沙箱内端口到公网 |

---

## 4. 现状核对

所有事实均于 2026-11-29 在本 worktree（`D:\core-ai-agy-autodev`，server 版本 `2.0.419` 见 `core-ai-server/VERSION:1`，runtime 版本 `1.0.61` 见 `core-ai-sandbox-runtime/VERSION:1`）核对。

### 4.1 源码与配置核对表

| 编号 | 领域 | 已核实事实 | 源码 / 配置证据（相对路径:行号） |
|---|---|---|---|
| F01 | Workspace 模块与开关 | Workspace 完整子系统已落地于 `ai.core.server.workspace`（含 Config / Service / BootstrapRunner / VolumeManager / Sweeper / ArchiveService / ImageUpgrader / Profile / Policy 等）；配置读取 `sys.workspace.enabled`（默认 `false`） | `core-ai-server/src/main/java/ai/core/server/WorkspaceModule.java:58-152`；`core-ai-server/src/main/resources/sys.properties:112-131`；dev/UAT/prod 实际集群开关状态：**待确认**（不在本仓库） |
| F02 | Workspace 资源档位 | `WorkspaceProfile` 定义 3 档：`SMALL("workspace-small", 2048, 1000)`、`DEFAULT("workspace-default", 4096, 2000)`、`BUILD("workspace-build", 8192, 4000)`；CR 中 **内存 `requests == limits`（保证不 OOM），CPU `requests < limits`**（2026-11-30 变更，原为全 Guaranteed）：`SMALL 1000m/500m`、`DEFAULT 2000m/1000m`、`BUILD 4000m/3000m`。理由：dev 节点 allocatable 仅 `3860m`，Guaranteed 的 `4000m` request 永远排不上；聊天沙箱 `SandboxCRSpecBuilder.java:121-124` 本就是 `requests.cpu=100m` 的 Burstable 写法 | `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceProfile.java:9-40`；`core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceSandboxCRBuilder.java:100-108`；`core-ai-server/src/main/java/ai/core/server/sandbox/agentsandbox/SandboxCRSpecBuilder.java:121-124` |
| F03 | Workspace 默认值 | 32 GiB（上限 100 GiB）、storageClass `managed-csi`、默认镜像 `SandboxConstants.DEFAULT_IMAGE`（`chancetop/core-ai-sandbox-runtime:latest`）、`idle_sleep_minutes=15`、`lease_ttl=600s`、`lease_wait=30s`、`min_runtime=300s`、`max_runtime=8*3600s`（8h）、`bootstrap_timeout=1800s`、`start_timeout=600s`、`purge_after_days=7`、`archive_retention_days=30`、每用户限 3 个 / 96 GiB / 2 个 RUNNING | `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceDefaults.java:12-35`；`core-ai/src/main/java/ai/core/sandbox/SandboxConstants.java:36` |
| F04 | Workspace 创建与改镜像 API | `POST /api/workspaces`（`WorkspaceCreateRequest`）支持 `name/agent_id/size_gb/profile/idle_sleep_minutes/bootstrap_script/start_script`，**不支持 `image`**；`PUT /api/workspaces/:id`（`WorkspaceUpdateRequest`）支持 `image`/`template`，且调用 `WorkspaceImageUpgrader.upgrade()` 在换镜像前**强制**创建一次冷 checkpoint archive（无 `archiveService` 或对象存储直接拒绝） | `core-ai-api/src/main/java/ai/core/api/server/workspace/WorkspaceCreateRequest.java:10-34`；`WorkspaceUpdateRequest.java:9-28`；`WorkspaceWebService.java:18-29`；`core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceImageUpgrader.java:25-47,63-71` |
| F05 | 镜像升级回滚能力 | 镜像升级失败导致 `runtime_status=ERROR` 时，`POST /api/workspaces/:id/restore`（带 `archive_id` + `allow_overwrite=true`）会经 `WorkspaceImageUpgrader.eligibleRollbackImage()` 识别原镜像并由 `WorkspaceArchiveRestorer` 执行原地回滚（恢复原镜像与卷数据） | `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceImageUpgrader.java:49-61`；`WorkspaceArchiveRestorer.java:64-82`；`core-ai-server/src/main/java/ai/core/server/web/WorkspaceWebServiceImpl.java:158-165` |
| F06 | 现有 Sandbox 运行时镜像 | `core-ai-sandbox-runtime/Dockerfile` 用 `golang:1.22-alpine` 编译 Go runtime 后基于 `python:3.12-slim` 构建，内置 Node 24.21.0、git、gh 2.92.0、uv 0.11.26、ffmpeg 8.1、Chromium + Xvfb、OCG 1.3.3、`core_ai_session` Python SDK；**无 JDK、无 Gradle、无 Maven、无 Go 工具链** | `core-ai-sandbox-runtime/Dockerfile:3-140`；CI 构建位于 `.github/workflows/sandbox-build.yml:1-100`（监听 `core-ai-sandbox-runtime/VERSION` 推送到 Docker Hub `chancetop/core-ai-sandbox-runtime`） |
| F07 | Agent 沙箱配置与 WorkspacePolicy | `AgentSandboxConfig` 含 `enabled/image/memoryLimitMb/cpuLimitMillicores/timeoutSeconds/networkEnabled/gitRepoUrl/gitBranch/tmpSizeLimit/maxAsyncTasks/environmentVariables/workspaceEnabled/workspaceSizeGb/workspaceProfile`；`WorkspacePolicy` 仅封装 `(enabled, sizeGb, profile)`，`null`=跟随开关、`false`=退出、`true`=要求；**`AgentSandboxConfig.image` 未传入 `WorkspacePolicy` 也未被 `WorkspaceCreator.resolveDefault()` 使用** | `core-ai-server/src/main/java/ai/core/server/domain/AgentSandboxConfig.java:31-73`；`core-ai-server/src/main/java/ai/core/server/workspace/WorkspacePolicy.java:13-30`；`WorkspaceCreator.java:52,107-134` |
| F08 | 网络配置与现状 | 非 workspace 沙箱默认 `networkEnabled=false`（`SandboxService.java:40`）；Workspace 数据库行默认 `network_enabled=true`、`network_profile='public-egress'`，但 `WorkspaceRuntimeSpec` 与 `WorkspaceSandboxCRBuilder` **未读取**该字段，Pod 仅设置 `automountServiceAccountToken=false` 与 `core-ai/component=workspace` 等标签；集群 AKS NetworkPolicy 实际是否已开启：**待确认**（`design-persistent-workspace.md` §9.3 记载当时为 `networkPolicy: none`） | `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceRecord.java:29-30`；`WorkspaceRuntimeSpec.java:9-17`；`WorkspaceSandboxCRBuilder.java:69-91`；`core-ai-server-db-migration/src/main/resources/db/migration/V52__persistent_workspace.sql:24-25` |
| F09 | Git 环境与 GitHub 凭据 | `SandboxConstants.SANDBOX_GIT_ENV` 固定注入 `GIT_TERMINAL_PROMPT=0`、`GH_PROMPT=disabled`、`GH_NO_UPDATE_NOTIFIER=1`；`require_github_installation_token` 工具在沙箱模式下把 1 小时 token 注入临时目录 `CORE_AI_CRED_DIR`（默认 `/tmp/.core-ai/credentials`，不落持久卷）并配置 `git credential.helper` 和 `GH_CONFIG_DIR`；**但服务端签发 token 时发空 POST body，未限定 repo/permissions** | `core-ai/src/main/java/ai/core/sandbox/SandboxConstants.java:30-34`；`core-ai/src/main/java/ai/core/tool/tools/RequireGithubInstallationTokenTool.java:36-68,107-139`；`core-ai-sandbox-runtime/main.go:1391-1395`；`core-ai-server/src/main/java/ai/core/server/github/GitHubInstallationTokenService.java:191-202` |
| F10 | Workspace 卷内约定与环境变量 | `/workspace` 持久根目录、`/workspace/home` 持久 `$HOME`、`/workspace/.core-ai/env`（64 KiB 上限，每行 `KEY=VALUE`，支持 `PATH_PREPEND`，拒绝 `HOME/PATH/WORKSPACE_DIR/GH_CONFIG_DIR/NPM_CONFIG_PREFIX/PIP_USER/CORE_AI_*` 等受保护键）、`/workspace/.core-ai/profile.sh`（子 shell 加载防 `set -e` 泄漏）、`/workspace/.core-ai/NOTES.md`、`/workspace/.core-ai/logs/`（保留最近 20 个）、`/workspace/AGENTS.md`（首次无覆盖写入） | `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceTemplates.java:13-53`；`core-ai-sandbox-runtime/workspace_env.go:16-113,174-211`；`core-ai-sandbox-runtime/main.go:1360-1420`；`WorkspaceSandboxCRBuilder.java:116-134` |
| F11 | Bootstrap / Start 执行机制 | `WorkspaceBootstrapRunner` 在 runtime 可服务后依次种子模板 → 运行一次 `bootstrap.sh`（async，默认超时 1800s）→ 每次 wake 运行 `start.sh`（async，默认超时 600s）；**脚本失败时 `WorkspaceRuntimeStarter` 会立即删除 runtime Pod**，仅把尾部 60 行 / 4096 字符写入 `workspaces.last_bootstrap_log` 并保留卷 | `core-ai-server/src/main/java/ai/core/server/workspace/WorkspaceBootstrapRunner.java:31-32,63-73,103-184,216-245`；`WorkspaceRuntimeStarter.java:135-142` |
| F12 | 超时、异步任务与后台子代理 | 同步 bash 硬上限 `MAX_BASH_TIMEOUT_MS=600_000`（10min，可经 env 调整，超时杀整组子进程）；普通沙箱 `MAX_ASYNC_TASKS=5` / retention 30min；**Workspace Pod 已由 `WorkspaceSandboxCRBuilder` 注入 `MAX_ASYNC_TASKS=10`、`ASYNC_MAX_TIMEOUT_MS=7200000`（2h）、`ASYNC_TASK_RETENTION_MS=7200000`（2h）**；runtime 已支持 `POST /tasks/{id}/cancel`；服务端已完成沙箱异步轮询/取消中继及 `SandboxSubagentOutputSinkFactory`（输出落 `/workspace/.core-ai/tasks/*.out`，保留 7 天），且 `WorkspaceService.sessionBusy` 已组合 `asyncTasks.hasOpenSandboxTask(sessionId)` | `core-ai-sandbox-runtime/main.go:263-275,523-559,763-805`；`core-ai-sandbox-runtime/bash_test.go:13-46`；`core-ai-sandbox-runtime/async_test.go:41-175`；`WorkspaceSandboxCRBuilder.java:127-129`；`core-ai-server/src/main/java/ai/core/server/asynctask/AsyncToolTaskService.java:71-78,121-125`；`RuntimeGovernanceModule.java:57-60`；`WorkspaceTaskOutputs.java:17-45` |
| F13 | 会话超时、轮数与定时续跑 | `AgentDefinition` 创建默认 `max_turns=200`、`timeout_seconds=600`（`AgentDefinitionService.java:101-102`）；但 `timeout_seconds` 仅作用于 `AgentRunner`（单次 run / `AgentScheduler`），**交互会话的单 turn 墙钟上限实际由 `RuntimeLimits.DEFAULT_TURN_TIMEOUT_SECONDS=3600` 经 `SessionTurnWatchdog` 执行**；`scheduled_task` 工具绑定的会话级定时任务经 `SessionScheduler` 直接向原 `sessionId` 发消息（复用原 Workspace），而 `AgentScheduler` 走 `AgentRunner`（无 Workspace） | `core-ai-server/src/main/java/ai/core/server/agent/AgentDefinitionService.java:101-102`；`core-ai-server/src/main/java/ai/core/server/run/AgentRunner.java:52,230-232`；`core-ai-server/src/main/java/ai/core/server/runtime/RuntimeLimits.java:19,106`；`core-ai/src/main/java/ai/core/session/SessionTurnWatchdog.java:39-47`；`core-ai-server/src/main/java/ai/core/server/schedule/SessionScheduler.java:52-64`；`AgentScheduler.java:111` |
| F14 | 内建 Agent 植入与 Memory 机制 | `default-assistant` / `llm-call-builder` / `agent-builder` 由 `SchemaMigrationVDefaultAgent`（Mongo upsert）植入，`agent-builder` 在 PG 迁移后另由 `AgentBuilderTools.initialize()` 按 `systemSeedVersion` 启动时 CAS 升级；`default-assistant` 由 `PersonalAssistantService` 懒 fork 为 `assistant:<userId>`（并由 `V66__personal_agent_workspace.sql` 默认开启 `workspaceEnabled=true`）。Memory 为 opt-out（`!Boolean.FALSE.equals(enableMemory)`），共享系统 Agent 经 `SchemaMigrationVSystemAgentMemoryOff` 强制关掉 memory | `core-ai-server/src/main/java/ai/core/server/domain/migration/SchemaMigrationVDefaultAgent.java:15-19,185-276`；`AgentBuilderTools.java:28-76`；`PersonalAssistantService.java:35-81`；`SchemaMigrationVSystemAgentMemoryOff.java:15-35`；`core-ai-server/src/main/java/ai/core/server/memory/AgentMemoryService.java:35-36`；`core-ai-server-db-migration/src/main/resources/db/migration/V66__personal_agent_workspace.sql:1-21` |
| F15 | CLI 投喂与附件隔离 | `core-ai-cli agent run` 支持 `--task`、`--task-file`、`--context-id`、`--attach-file`（可重复）、`--timeout`（默认 120s，上限 300s）、`--detach`；服务端 `AgentHubService.a2aRun()` 经 `ServerA2AService` 调用 `AgentSessionManager.createSessionFromAgent()`，**自动绑定 Workspace**；附件按 `/workspace/attachments/<sessionId>/<fileName>` 隔离存放 | `core-ai-cli/src/main/java/ai/core/cli/hub/agent/AgentRunCommand.java:32-58,107-116`；`core-ai-server/src/main/java/ai/core/server/agenthub/AgentHubService.java:154-156,253-258`；`ServerA2AService.java:256`；`AgentSessionManager.java:217`；`SandboxAttachmentPath.java:31-37` |
| F16 | `core-ai` 仓库构建工具链要求 | Java 子模块强制 **JDK 25**（`JavaLanguageVersion.of(25)`）、`-Xlint:all -proc:none -Werror`、Gradle **9.3.0**，挂载 Checkstyle 12.2.0 + PMD 7.19.0 + SpotBugs 4.9.8 + JaCoCo 0.8.14（80% 覆盖率）；依赖额外 Maven 仓 `neowu.github.io/maven-repo/` 与 `chancetop-com.github.io/maven-repo/`；前端用 Node + Vite 8 + Vitest 4；Desktop 用 Node + Electron 44 + `node --test`；Sandbox runtime & terminal-gateway 用 **Go 1.22** | `buildSrc/src/main/kotlin/project.gradle.kts:15-24`；`buildSrc/src/main/kotlin/check.gradle.kts:17-103`；`gradle/wrapper/gradle-wrapper.properties:3`；`build.gradle.kts:18-29,113-124`；`.github/workflows/core-ai-check.yml:49-59`；`.github/workflows/server-build.yml:22-42`；`core-ai-frontend/package.json:6-13`；`core-ai-desktop/package.json:11-21`；`core-ai-sandbox-runtime/go.mod:3`；`core-ai-sandbox-terminal-gateway/go.mod:3` |
| F17 | 终端、Trace 与用量观测 | 终端由 `SandboxTerminalService` 签发 30s HMAC 一次性 ticket 连接 `core-ai-sandbox-terminal-gateway`，终端心跳经 `WorkspaceTerminalActivityListener` 更新 `last_used_at` 防休眠，但 `SandboxTerminalRuntimeResolver` **不自动唤醒**冷 Workspace；`WorkspaceUsageService` 每 10 分钟经 `GET /workspace/stat` 采样磁盘/inode；Trace 通过 `/api/traces` 系列接口查询 | `core-ai-server/src/main/java/ai/core/server/sandbox/terminal/SandboxTerminalService.java:51-52,103-123`；`SandboxTerminalRuntimeResolver.java:36-50`；`WorkspaceTerminalActivityListener.java:30-44`；`WorkspaceUsageService.java:34-43,68-100`；`core-ai-api/src/main/java/ai/core/api/server/trace/TraceWebService.java:10-41` |
| F18 | 缺失或外部待确认项 | ① `docs/cn/design-agent-sandbox-native-adoption.md` 与 `.core-ai/AGENTS.md` 在当前 worktree 不存在（仓库根目录存在 `AGENTS.md`）；② `chancetop-github-workflow` skill 位于平台 catalog 而非本仓库文件系统（具体 id 与最新版本待确认）；③ dev 集群 node pool 剩余配额、镜像拉取耗时、AKS NetworkPolicy 状态、对象存储是否已为 `workspace-archives` 配置：**待确认** | 工作区目录检查；`AGENTS.md`（根目录） |

### 4.2 关键差异与新发现摘要

对比需求背景中的既有认知，核对源码后发现 **6 项直接影响方案设计的现实差异**：

1. **最大阻塞缺口：`AgentSandboxConfig.image` 当前无法生效于默认 Workspace**（F07）。如果不补齐 `WorkspacePolicy` → `WorkspaceCreator.resolveDefault()` 的镜像传导，即便建好 Dev 镜像并填进 Agent 配置，用户开新会话得到的默认 Workspace 依然是 `chancetop/core-ai-sandbox-runtime:latest`（无 JDK）。
2. **Workspace 长异步任务基础设施比预期更完善**（F12）。Workspace Pod 已自带 2 小时异步超时、2 小时任务保留、10 并发、进程组取消、以及防休眠联动（`hasOpenSandboxTask`），**无需再改 Go runtime 的异步核心机制**。
3. **交互会话的单 turn 墙钟上限实际为 3600s，而非 `AgentDefinition.timeoutSeconds` 的 600s**（F13）。600s 只作用于 `AgentRunner`；交互会话（Web Chat + `core-ai-cli agent run`）实际由 `SessionTurnWatchdog` 限制为 3600s，这对 10–30 分钟的自主开发循环非常有利。
4. **`core-ai-cli agent run --attach-file` 已经天然绑定持久化 Workspace**（F15），可作为主力自动化投喂入口，无需额外造 CLI 命令；只需注意其单次等待上限 300s，长任务应使用 `--detach` + `agent status`。
5. **需要补齐 Go 1.22 工具链**（F16）。`core-ai` 仓库除 Java 25 和 Node 24 之外，`core-ai-sandbox-runtime` 与 `core-ai-sandbox-terminal-gateway` 均为 Go 1.22 模块，如果 Dev 镜像只装 JDK 25，Agent 将无法测试/验证这两个模块。
6. **GitHub Installation Token 当前未按仓库收窄权限，且 bootstrap 失败会删除 runtime Pod**（F09、F11）。前者要求必须有 GitHub 分支保护兜底，后者要求 bootstrap 脚本保持精简且把关键错误输出到 stderr 末尾（4096 字符窗口内）以便直接定位。

---

## 5. 方案选型

### 5.1 镜像与运行环境选型

| 维度 | 方案 A：往现有 `core-ai-sandbox-runtime` 直接加 JDK 25 / Go / Gradle | **方案 B（推荐，D1）：基于 `core-ai-sandbox-runtime` 叠加构建独立 `core-ai-sandbox-dev` 镜像** | 方案 C：不用 Workspace，每次临时沙箱冷启动 `git clone` + 下载依赖 | 方案 D：从零构建精简版纯 Java/Node 镜像（不含 Python/Chromium/FFmpeg） |
|---|---|---|---|---|
| 镜像体积 | 通用镜像暴涨约 +750 MB（>3.5 GB），拖慢全部普通聊天沙箱与 warm pool 扩缩容 | 通用镜像**零变化**；`dev` 镜像约 3.3–4.0 GB，仅由自主开发 Workspace 按需拉取 | 同 A/B | 约 1.5–1.8 GB，体积最小 |
| 协议同步与维护成本 | 单镜像无同步成本 | 通过 `FROM chancetop/core-ai-sandbox-runtime:${RUNTIME_VERSION}` 严格绑定同一 runtime 二进制与 `core_ai_session` SDK，Dockerfile < 60 行，维护极低 | 每次构建从零拉几百 MB Gradle/npm 依赖 | 必须单独复制并维护 runtime 编译、SDK 安装、Node、gh、env 契约等全部逻辑，极易与主镜像漂移 |
| 迭代速度（第二次构建） | 依托 PVC 缓存，增量编译 < 30s | 依托 PVC 缓存，增量编译 < 30s | 每次会话/冷启动重拉 repo + 重下 Gradle/npm 依赖，耗时 5–15 分钟且反复丢未提交修改 | 依托 PVC 缓存，增量编译 < 30s |
| 覆盖仓库全模块能力 | 全覆盖 | 全覆盖（含 Java 25 / Node 24 / Python / Go 1.22 / Chromium 前端测试） | 无法跨会话续跑，违背 RQ1/RQ5 | 缺失 Python SDK / Chromium 测试前端或 OCG 能力 |
| 结论 | **否决**：影响面过大，让 99% 非 Java 聊天会话为 JDK/Go 买单 | **采纳（D1）** | **否决**：违背持久 Workspace 核心目标，失败后现场全丢 | **否决**：双份 Dockerfile 维护与协议漂移风险高于省下的 ~1.5 GB 镜像空间（可作为 P3 优化选项） |

### 5.2 Agent 交付方式选型：内建 Seed vs 产品内创建

结合现状核对（F14），平台已有三种 Agent 形态：
1. **共享系统 Agent**（如 `agent-builder`、`llm-call-builder`）：`system_default=true`，由 `SchemaMigrationVDefaultAgent` + `AgentBuilderTools.initialize()` 维护，**必须关闭 `enable_memory`**（防止跨用户记忆串扰，见 `SchemaMigrationVSystemAgentMemoryOff.java:9-11`），普通用户不可直接修改 Prompt/模型。
2. **懒 Fork 模板 Agent**（`default-assistant` → `assistant:<userId>`）：由 `PersonalAssistantService` 按用户懒 fork 出私有副本，可开 memory、可自定义，但需要改 `FORKABLE_TEMPLATE_IDS`、列表过滤、权限授权等服务端代码。
3. **产品内创建的普通 Agent**：由开发者通过 UI / API / `agent-builder` 创建并发布，owner 可随时调 Prompt、换模型、挂 skills、开 `enable_memory=true`，零服务端发版即可迭代。

| 方案 | 优点 | 缺点 / 否决理由 | 结论 |
|---|---|---|---|
| 方案 1：内建共享系统 Agent（类似 `agent-builder`） | 所有用户开箱可见，版本随代码发布 | ① 不能开 `enable_memory`（跨用户污染）；② 每次调 Prompt 都要改 Java 代码 + 发版重启 server；③ `core-ai` 自主开发是研发内部专用 Agent，不应暴露给全平台普通用户 | **否决** |
| 方案 2：内建可 Fork 模板（类似 `default-assistant`） | 兼顾开箱即用与 per-user memory 隔离 | P1 阶段 Prompt/工具/子代理仍在快速试错，过早固化进服务端代码会增加改动面与迁移负担 | **P2 备选（U1）** |
| **方案 3（推荐，D2）：P1 产品内创建 + 仓库内维护声明式配置模板（JSON/Markdown）** | ① 零发版迭代 Prompt/模型；② 天然 per-owner 隔离，可安全开启 `enable_memory=true`；③ 权限天然受控，不向非研发用户暴露；④ 可直接用 `AgentPortService` 导入/导出复用 | 新环境（dev → UAT）需人工导入一次或通过 CLI/API 脚本初始化 | **P1 采纳（D2）** |

### 5.3 Workspace 绑定自定义镜像的路径选型

| 方案 | 机制 | 优缺点 | 结论 |
|---|---|---|---|
| 方案 1（不改代码绕路） | 先让系统用默认镜像创建 Workspace，再手工调用 `PUT /api/workspaces/:id` 传 `image` | ① 每次新用户/reset 都要手工升级；② `WorkspaceImageUpgrader` 强制先做一次全卷冷 archive，依赖对象存储且浪费时间；③ 体验割裂，无法做到「创建会话即开干」 | **仅作紧急手工验证手段，不作正式方案** |
| **方案 2（推荐，D3）：扩展 `WorkspacePolicy` + `WorkspaceCreateRequest` 传导镜像与脚本** | ① `AgentSandboxConfig` 的 `image`（以及可选 `workspaceBootstrapScript`/`workspaceStartScript`/`workspaceIdleSleepMinutes`）经 `WorkspacePolicy` 传入 `WorkspaceCreator.resolveDefault()`；② `POST /api/workspaces` 新增可选 `image` 字段；③ 增加可配置的镜像前缀白名单（如 `chancetop/core-ai-sandbox-*`）防任意镜像注入 | 改动集中、向后兼容（未指定时回退 `config.image`），彻底打通「配完 Agent 即可开新会话直接用 Dev 镜像」 | **P1 采纳（D3）** |

---

## 6. 详细设计

### 6.1 自定义 Dev 镜像 (`chancetop/core-ai-sandbox-dev`)

#### 6.1.1 目录与 Dockerfile 分层设计

建议在仓库新增目录 `core-ai-sandbox-dev/`（与 `core-ai-sandbox-runtime/` 平级，不侵入通用 runtime 的构建触发条件）：

```text
core-ai-sandbox-dev/
├── Dockerfile
├── VERSION          # 仅记录 dev 层修订号（如 1，或与 runtime 组合 tag）
└── README.md
```

**Dockerfile 分层设计（提案）**：以 `chancetop/core-ai-sandbox-runtime:${RUNTIME_VERSION}` 为基础，将低频大体积工具链放前、高频配置放后，最大化利用 GitHub Actions registry/GHA layer cache：

```dockerfile
# syntax=docker/dockerfile:1
ARG RUNTIME_VERSION=1.0.61
FROM chancetop/core-ai-sandbox-runtime:${RUNTIME_VERSION}

# Layer 1: 构建与排障辅助包（体积小、极少变更）
RUN apt-get update && apt-get install -y --no-install-recommends \
    unzip zip patch lsof procps ripgrep ca-certificates \
    && rm -rf /var/lib/apt/lists/*

# Layer 2: Eclipse Temurin JDK 25（与 buildSrc/project.gradle.kts JavaLanguageVersion.of(25) 严格对齐）
ARG TEMURIN_JDK_VERSION=25.0.1+8
ARG TEMURIN_JDK_URL=https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.1%2B8/OpenJDK25U-jdk_x64_linux_hotspot_25.0.1_8.tar.gz
RUN mkdir -p /opt/java/openjdk \
    && curl -fsSL "${TEMURIN_JDK_URL}" -o /tmp/jdk25.tar.gz \
    && tar -xzf /tmp/jdk25.tar.gz -C /opt/java/openjdk --strip-components=1 \
    && rm -f /tmp/jdk25.tar.gz \
    && /opt/java/openjdk/bin/java -version

# Layer 3: Go 1.22 工具链（供 core-ai-sandbox-runtime / core-ai-sandbox-terminal-gateway 跑 go vet/test/build）
ARG GO_VERSION=1.22.12
RUN curl -fsSL "https://go.dev/dl/go${GO_VERSION}.linux-amd64.tar.gz" -o /tmp/go.tar.gz \
    && tar -xzf /tmp/go.tar.gz -C /usr/local \
    && rm -f /tmp/go.tar.gz \
    && /usr/local/go/bin/go version

# Layer 4: 预置 Gradle Wrapper 分发包到只读目录（避免首次 ./gradlew 下载 140MB zip 被墙或超时）
ARG GRADLE_VERSION=9.3.0
RUN mkdir -p /opt/gradle-dists \
    && curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" \
       -o "/opt/gradle-dists/gradle-${GRADLE_VERSION}-bin.zip"

# Layer 5: 环境变量与软链（注意 runtime minimalEnv() 会重置 PATH 为 /usr/local/bin:/usr/bin:/bin，
# 因此必须将 java/javac/jar/go/gofmt 软链到 /usr/local/bin，才能在所有工具与脚本中默认可见！）
RUN ln -sf /opt/java/openjdk/bin/java /usr/local/bin/java \
    && ln -sf /opt/java/openjdk/bin/javac /usr/local/bin/javac \
    && ln -sf /opt/java/openjdk/bin/jar /usr/local/bin/jar \
    && ln -sf /opt/java/openjdk/bin/jstack /usr/local/bin/jstack \
    && ln -sf /usr/local/go/bin/go /usr/local/bin/go \
    && ln -sf /usr/local/go/bin/gofmt /usr/local/bin/gofmt

ENV JAVA_HOME=/opt/java/openjdk
ENV GRADLE_USER_HOME=/workspace/.gradle
ENV GRADLE_OPTS="-Xmx3g -Dorg.gradle.daemon=true -Dorg.gradle.workers.max=4"
ENV GOPATH=/workspace/go
ENV GOMODCACHE=/workspace/go/pkg/mod
ENV GOCACHE=/workspace/home/.cache/go-build
ENV NPM_CONFIG_CACHE=/workspace/home/.cache/npm

LABEL org.opencontainers.image.title="core-ai-sandbox-dev" \
      ai.core.runtime.version="${RUNTIME_VERSION}" \
      ai.core.jdk.version="${TEMURIN_JDK_VERSION}" \
      ai.core.go.version="${GO_VERSION}" \
      ai.core.gradle.version="${GRADLE_VERSION}"
```

> **源码核对带来的关键细节**：`core-ai-sandbox-runtime/main.go:1365-1376` 的 `minimalEnv()` 会把子进程 `PATH` 覆盖为 `/workspace/home/.local/bin:/workspace/.npm-global/bin:/workspace/bin:<PATH_PREPEND>:/usr/local/bin:/usr/bin:/bin`，**不会继承 Dockerfile 里 `ENV PATH=...` 追加的 `/opt/java/openjdk/bin` 或 `/usr/local/go/bin`**！因此在 Layer 5 必须通过 `/usr/local/bin/` 软链暴露 `java`/`javac`/`go`/`gofmt`（同时也在 `/workspace/.core-ai/env` 的 `PATH_PREPEND` 补充完整 `bin` 目录以覆盖 `jps`/`jcmd` 等辅助命令）。若遗漏此步，进入沙箱后 `java: command not found`。

#### 6.1.2 镜像命名、Tag 策略与版本绑定

- **仓库与命名**：`chancetop/core-ai-sandbox-dev`（与现有 `chancetop/core-ai-sandbox-runtime` 位于同一 Docker Hub 命名空间，复用 `secrets.DOCKER_HUB_TOKEN`）。
- **不可变版本 Tag（主用，D4）**：`chancetop/core-ai-sandbox-dev:<runtimeVersion>-dev.<devRev>`，例如 `1.0.61-dev.1`。
  - 前半段 `<runtimeVersion>` 严格取自 `core-ai-sandbox-runtime/VERSION`（当前 `1.0.61`），确保 runtime 二进制与 `core-ai-server` 协议版本一眼可核对；
  - 后半段 `dev.<devRev>` 取自 `core-ai-sandbox-dev/VERSION`（如 `1`、`2`），仅在调整 JDK/Go/Gradle 层时递增。
- **可变 Tag（仅便于本地/手工测试）**：同时推送 `chancetop/core-ai-sandbox-dev:latest`，但**生产/dev 的 Agent 定义与 Workspace 记录推荐绑定不可变 tag**（如 `1.0.61-dev.1`）。原因：`WorkspaceSandboxCRBuilder.java:97` 固定设置 `imagePullPolicy: Always`，使用不可变 tag 可防止底层 `latest` 静默漂移导致正在迭代的 Workspace 突然工具链不兼容，并使 `WorkspaceImageUpgrader` 升级与回滚的 `fromImage`/`toImage` 审计记录精确可复现。

#### 6.1.3 构建与发布 CI

在当前 `core-ai` 仓库新增 `.github/workflows/sandbox-dev-build.yml`（不改动现有 `sandbox-build.yml` 主流程，或在 `sandbox-build.yml` 成功后经 `workflow_run` 自动级联触发）：

- **触发条件**：
  1. `push` 到 `master` 且路径匹配 `core-ai-sandbox-dev/**`；
  2. `workflow_run` 监听 `Build Sandbox Runtime`（`.github/workflows/sandbox-build.yml`）在 `master` 上 `completed` 且 `success`——自动基于最新推送的 `chancetop/core-ai-sandbox-runtime:<VERSION>` 重建 dev 镜像，保证双镜像永不脱节；
  3. `workflow_dispatch`（支持手工传入 `runtime_version` 与是否推 `latest`）。
- **验证 Smoke Test（推镜像前必跑）**：在 CI 构建出镜像后，先于本地 `docker run --rm --entrypoint bash` 校验 `java -version`（主版本 25）、`go version`（1.22.x）、`node -v`（v24.x）、`git --version`、`gh --version`、`core-ai-sandbox-runtime` 可执行、`/opt/gradle-dists/gradle-9.3.0-bin.zip` 存在，全部通过后再 push。
- **平台**：`linux/amd64`（与 `sandbox-build.yml:39` 及 AKS 节点架构一致）。

#### 6.1.4 体积与构建时间估算

| 层 | 估算解压后体积 | 估算推送压缩体积 | 首次构建耗时（GHA） | 缓存命中增量耗时 |
|---|---:|---:|---:|---:|
| 基础镜像 `core-ai-sandbox-runtime:1.0.61` | ~2.6–3.2 GB（待实测） | ~1.0–1.3 GB | 拉取 ~35–60s | < 10s |
| Layer 1 辅助 apt 包 (`ripgrep/unzip/patch/...`) | ~30 MB | ~12 MB | ~15s | 0s（命中） |
| Layer 2 Temurin JDK 25 | ~360 MB | ~200 MB | ~20–30s | 0s（命中） |
| Layer 3 Go 1.22 | ~220 MB | ~70 MB | ~15s | 0s（命中） |
| Layer 4 Gradle 9.3.0 zip | ~140 MB | ~140 MB | ~10s | 0s（命中） |
| **合计（Dev 镜像）** | **~3.4–4.0 GB** | **~1.4–1.7 GB** | **~2–3 分钟** | **< 1 分钟** |

> **冷启动拉取影响**：AKS 节点首次拉取额外 ~420 MB 压缩层约增加 10–25s 唤醒时间（受集群出口带宽影响，待 dev 实测）；后续同节点复用节点镜像缓存，几乎零增量（因为基础层已在节点缓存中，仅拉取差量层）。

#### 6.1.5 避免每次构建重下依赖的策略

采用「**两级缓存分工**」：
- **镜像层（只读、跨用户共享、极少变动）**：JDK 25、Go 1.22、Node 24、Python 3.12、Gradle 9.3.0 wrapper zip（`/opt/gradle-dists/`）。
- **持久卷层（每 Workspace 私有、跨会话保留）**：
  - Gradle 缓存：`/workspace/.gradle`（约 2–4 GB，含 Maven Central / `neowu.github.io` / `chancetop-com.github.io` 全部 JAR 与 Gradle 增量构建缓存）；
  - Maven 本地仓：`/workspace/home/.m2`；
  - npm 缓存与依赖：`/workspace/home/.cache/npm` + `/workspace/repo/core-ai-frontend/node_modules` + `/workspace/repo/core-ai-desktop/node_modules`；
  - Go 模块缓存：`/workspace/go/pkg/mod` + `/workspace/home/.cache/go-build`。
- **明确不在镜像层预装项目依赖 JAR**：`core-ai` 依赖版本随 `buildSrc/Versions.kt` 变动，塞进镜像会导致每次依赖升级都要重打 4 GB 镜像且无法覆盖 SNAPSHOT；放入 64 GiB 持久卷后，首次预热约 3–5 分钟，之后每次增量构建与单测可稳定在 15–90 秒内。

#### 6.1.6 升级与回滚路径

完全复用已实现的 `WorkspaceImageUpgrader` 与 `WorkspaceArchiveRestorer`（F04、F05）：

1. **升级前置（建议）**：Agent 或用户在终端先清理可再生构建输出（如 `./gradlew clean` 或删 `build/`），避免把数 GB 编译产物打进 checkpoint archive（**D5**）。
2. **执行升级**：调用 `PUT /api/workspaces/:id` 传 `{"image": "chancetop/core-ai-sandbox-dev:1.0.62-dev.1"}`。
   - `WorkspaceImageUpgrader.upgrade()` 先确保 Workspace quiescent → 调用 `WorkspaceArchiveService.create()` 将 `/workspace` 流式打 tar.gz 上传至私有 Azure Blob `workspace-archives` 容器并写 `app.workspace_archives`；
   - 更新 `app.workspaces.image` 并记审计事件 `image_upgraded`（payload 含 `fromImage`、`toImage`、`archiveId`）；
   - 停止旧 Sandbox CR、**保留原 PVC**、用新镜像拉起新 Sandbox CR 并运行 `start.sh`。
3. **验证失败回滚**：若新镜像无法启动或 `start.sh` 失败，Workspace 进入 `runtime_status=ERROR`；调用 `POST /api/workspaces/:id/restore`，传 `{"archive_id": "<checkpointArchiveId>", "allow_overwrite": true}`：
   - `WorkspaceImageUpgrader.eligibleRollbackImage()` 匹配最近一次 `image_upgraded` 事件提取 `fromImage`；
   - `WorkspaceArchiveRestorer.executeUpgradeRollback()` 将 `image` 切回 `fromImage` 并按需恢复卷数据，写审计事件 `image_rollback`。
4. **已知限制与 P2 优化**：当前 `workspace_archive.go:96-112` 仅排除 `.core-ai/restore-staging`、`*.sock` 和超 7 天的 `.core-ai/tasks/*.out`，**未排除 `.gradle/caches` 与 `node_modules`**。一个已预热的 `core-ai` 工作区约 6–10 GB，全量打 tar.gz 可能耗时数分钟并消耗 server pod 临时盘空间（`WorkspaceArchiveService.java:227` 先落临时文件再上传）。P2 应增加可配置 archive 排除模式（如 `.gradle/caches/**`、`**/.gradle/**`、`build/**`）或允许「仅保留源码/配置 checkpoint」。

---

### 6.2 Workspace 规格与初始化契约

#### 6.2.1 规格配置

| 配置项 | 推荐值 | 依据 |
|---|---|---|
| `profile` | `workspace-build`（8192 MiB RAM / 4000m CPU） | Gradle Daemon（`-Xmx3g`）+ javac/SpotBugs/PMD + JUnit + Node/Vite 构建并发时，4 GiB (`workspace-default`) 极易 OOM Kill（Exit 137）；`workspace-build` 已存在于 `WorkspaceProfile.java:12` |
| `size_gb` | `64`（备选 `48`，U2） | 空间账本：repo + `.git` ~1 GiB + Gradle caches ~4 GiB + 多模块 `build/` ~3 GiB + frontend/desktop `node_modules` ~2.5 GiB + Go mod cache ~0.5 GiB + 临时日志/附件 ~1 GiB = 12–16 GiB 常态、20–25 GiB 峰值；`32 GiB` 在长期多分支/多模块切换后余量偏紧，`64 GiB` 仍在每用户 `maxTotalGbPerUser=96` 配额内且可再开 1 个 `32 GiB` 常规 Workspace |
| `storage_class` | `managed-csi` | 与 `WorkspaceDefaults.STORAGE_CLASS` 一致 |
| `image` | `chancetop/core-ai-sandbox-dev:1.0.61-dev.1` | 不可变版本 tag（D4） |
| `idle_sleep_minutes` | `30`（可由用户按需调至 15–60） | 默认 15 分钟在「人工读 PR / 看 diff → 提修改意见」的典型 20 分钟节奏下容易反复冷启动；30 分钟兼顾体验与计算成本 |
| `network_enabled` | `true`（`network_profile=public-egress`） | 必须访问 GitHub、Maven Central、自定义 GitHub Pages Maven 仓、Gradle、npm、Go proxy |

#### 6.2.2 `bootstrapScript` 设计（首次 Provision 执行一次）

> **关键设计决策（D6）：私有仓库 `git clone` 不放在 `bootstrapScript` 中。**
> 原因：`WorkspaceBootstrapRunner.prepare()` 在 runtime 首次启动时执行 `bootstrap.sh`，此时没有任何 Agent turn，也没有调用过 `require_github_installation_token`，沙箱内不存在 GitHub 凭据（且严禁把 PAT 写死在脚本或卷里）。因此：
> - 若 `chancetop-com/core-ai` 为**公开仓库**，`bootstrap.sh` 可直接 `git clone` 并预热 Gradle/npm；
> - 若为**私有仓库**（或统一采用安全范式），`bootstrap.sh` 只做目录骨架、工具链初始化、Gradle 分发包预置与 `/workspace/.core-ai/env` 初始化；真正的 `git clone` 与首次依赖预热由 Agent 在首轮调用 `require_github_installation_token` 后按固定脚本幂等执行。

**推荐 `bootstrapScript` 模板（提案，公开/私有通用，幂等，执行时间 < 20s）：**

```bash
#!/usr/bin/env bash
set -euo pipefail

mkdir -p /workspace/repo /workspace/home/.m2 /workspace/home/.cache/npm \
         /workspace/home/.cache/go-build /workspace/.gradle/wrapper/dists \
         /workspace/go/pkg/mod /workspace/bin /workspace/.core-ai/logs

# 1. 配置默认 git 身份（供自主提交使用；不含任何密钥）
git config --global user.name "${AUTODEV_GIT_NAME:-core-ai-autodev}"
git config --global user.email "${AUTODEV_GIT_EMAIL:-autodev@chancetop.com}"
git config --global init.defaultBranch master
git config --global core.autocrlf false
git config --global pull.rebase true
git config --global safe.directory '*'

# 2. 若未存在 /workspace/.core-ai/env，则写入 dev 工具链默认声明式环境（不覆盖用户已有修改）
if [ ! -f /workspace/.core-ai/env ]; then
cat > /workspace/.core-ai/env <<'EOF'
JAVA_HOME=/opt/java/openjdk
GRADLE_USER_HOME=/workspace/.gradle
GRADLE_OPTS=-Xmx3g -Dorg.gradle.daemon=true -Dorg.gradle.workers.max=4
GOPATH=/workspace/go
GOMODCACHE=/workspace/go/pkg/mod
GOCACHE=/workspace/home/.cache/go-build
NPM_CONFIG_CACHE=/workspace/home/.cache/npm
PATH_PREPEND=/opt/java/openjdk/bin:/usr/local/go/bin:/workspace/go/bin
AUTODEV_REPO_DIR=/workspace/repo
AUTODEV_REPO_SLUG=chancetop-com/core-ai
EOF
fi

# 3. 预置 git 全局 hooks 目录（强制拦截误推 master/main，配合平台分支保护双保险）
mkdir -p /workspace/.core-ai/git-hooks
cat > /workspace/.core-ai/git-hooks/pre-push <<'HOOK'
#!/usr/bin/env bash
set -euo pipefail
while read -r local_ref local_sha remote_ref remote_sha; do
  if [[ "$remote_ref" == "refs/heads/master" || "$remote_ref" == "refs/heads/main" ]]; then
    echo "BLOCKED: direct push to ${remote_ref} is forbidden in autonomous dev workspace." >&2
    exit 1
  fi
done
HOOK
chmod +x /workspace/.core-ai/git-hooks/pre-push
git config --global core.hooksPath /workspace/.core-ai/git-hooks

# 4. 工具链可用性校验（失败则立即暴露在 last_bootstrap_log 中）
java -version
go version
node -v
git --version
gh --version
echo "bootstrap completed successfully"
```

#### 6.2.3 `startScript` 设计（每次 Wake 执行，目标 < 5s）

```bash
#!/usr/bin/env bash
set -euo pipefail

# 1. 清理因 Pod 异常驱逐/休眠可能残留的 Gradle daemon 锁文件（避免下次 ./gradlew 卡死）
find /workspace/.gradle/daemon -name '*.lock' -mmin +5 -delete 2>/dev/null || true

# 2. 若 repo 已存在且遗留 .git/index.lock（仅在无 git 进程运行时清理）
if [ -f /workspace/repo/.git/index.lock ] && ! pgrep -x git >/dev/null 2>&1; then
  rm -f /workspace/repo/.git/index.lock
fi

# 3. 验证关键工具与磁盘余量
java -version >/dev/null 2>&1 || { echo "ERROR: java missing from workspace image" >&2; exit 1; }
df -h /workspace | tail -n 1
```

#### 6.2.4 `/workspace/.core-ai/env` 规范

严格避开 `core-ai-sandbox-runtime/workspace_env.go:24-43` 的受保护键（`HOME`、`WORKSPACE_DIR`、`PATH`、`BASH_ENV`、`ENV`、`CDPATH`、`LD_PRELOAD`、`LD_LIBRARY_PATH`、`SHELL`、`PORT`、`HUB_PORT`、`GH_CONFIG_DIR`、`MAX_ASYNC_TASKS`、`WORKSPACE_HOME`、`WORKSPACE_ENV_FILE`、`NPM_CONFIG_PREFIX`、`PIP_USER`、`PYTHONUSERBASE`、`CORE_AI_*`）：

| 键 | 值 | 作用 |
|---|---|---|
| `JAVA_HOME` | `/opt/java/openjdk` | Gradle / 子进程定位 JDK 25 |
| `GRADLE_USER_HOME` | `/workspace/.gradle` | 将 Gradle wrapper、JAR 缓存、Build Cache 全部持久到卷 |
| `GRADLE_OPTS` | `-Xmx3g -Dorg.gradle.daemon=true -Dorg.gradle.workers.max=4` | 防止 Gradle 默认吃满宿主机核数/内存触发 cgroup OOM |
| `GOPATH` | `/workspace/go` | Go 工具与依赖持久到卷 |
| `GOMODCACHE` | `/workspace/go/pkg/mod` | Go module 缓存持久到卷 |
| `GOCACHE` | `/workspace/home/.cache/go-build` | Go 编译增量缓存持久到卷 |
| `NPM_CONFIG_CACHE` | `/workspace/home/.cache/npm` | npm 下载缓存持久到卷 |
| `PATH_PREPEND` | `/opt/java/openjdk/bin:/usr/local/go/bin:/workspace/go/bin` | 唯一合法扩展 `PATH` 的通道 |
| `AUTODEV_REPO_DIR` | `/workspace/repo` | 注意**不用 `CORE_AI_` 前缀**！因为 `workspace_env.go:51` 会拦截所有 `CORE_AI_*` 键！ |
| `AUTODEV_REPO_SLUG` | `chancetop-com/core-ai` | 目标仓库标识（供 Agent 调用 `require_github_installation_token`） |

> **源码核对提醒**：`core-ai-sandbox-runtime/workspace_env.go:51` 通过 `strings.HasPrefix(key, "CORE_AI_")` 拦截所有 `CORE_AI_*` 键并静默忽略；因此自定义仓库路径与仓库标识必须使用 `AUTODEV_REPO_DIR` / `AUTODEV_REPO_SLUG`，不可使用 `CORE_AI_*` 前缀。

#### 6.2.5 `/workspace/AGENTS.md` 补充内容

在 `WorkspaceTemplates.AGENTS_MD_CONTENT` 提供的通用布局基础上，由 `bootstrapScript`（或首次初始化后由 Agent）在 `/workspace/AGENTS.md` 追加 `core-ai` 专属章节（不覆盖 `/workspace/repo/AGENTS.md`，两者共同生效）：

- **代码仓与分支约定**：仓库固定位于 `/workspace/repo`；开发前先 `git fetch origin` 并从 `origin/master` 切新分支 `autodev/<task-slug>`；绝不在 `master` 上直接提交或推送。
- **各模块验证门禁命令速查表**（与 CI 严格一致）：
  - 核心库（`core-ai` / `core-ai-api` / vectorstores）：`./gradlew :core-ai-api:check :core-ai:ciCheck :core-ai-vectorstore-milvus:check :core-ai-vectorstore-hnswlib:check --stacktrace`
  - 服务端（`core-ai-server`）：`./gradlew :core-ai-server:check --stacktrace`（快速迭代先跑 `--tests "ai.core.server.xxx.XxxTest"`）
  - CLI（`core-ai-cli`）：`./gradlew :core-ai-cli:releaseCheck --stacktrace`
  - 前端（`core-ai-frontend`）：`cd /workspace/repo/core-ai-frontend && npm run build && npm run lint && npm test`
  - Sandbox Runtime（`core-ai-sandbox-runtime`）：`cd /workspace/repo/core-ai-sandbox-runtime && go vet ./... && go test ./...`
  - Terminal Gateway（`core-ai-sandbox-terminal-gateway`）：`cd /workspace/repo/core-ai-sandbox-terminal-gateway && go vet ./... && go test ./...`
  - Desktop（`core-ai-desktop`）：`cd /workspace/repo/core-ai-desktop && npm run check && npm test`
- **长命令日志规范**：预计 > 2 分钟的命令必须使用 `run_bash_command(run_in_background=true, timeout=1800000)`，输出重定向到 `/workspace/.core-ai/logs/<step>.log`，完成后用 `tail -n 120` 核对结果。
- **跨会话检查点规范**：每次阶段完成或退出前，更新 `/workspace/.core-ai/NOTES.md`，固定记录 5 项：当前任务与设计文档路径、当前分支与最新 commit SHA、已通过/失败的门禁命令、未完成事项与阻塞点、已知环境注意事项。

---

### 6.3 专属 Agent 定义 (`Core AI AutoDev`)

#### 6.3.1 基础元数据

| 字段 | 推荐值 | 说明 |
|---|---|---|
| `name` | `Core AI AutoDev` | 产品内创建（D2）；名称清晰且不与 `Assistant` / `Agent Builder` 冲突 |
| `description` | 面向 `core-ai` 仓库的自主开发与测试工程 Agent：读取 Tech Design，在持久化 Dev Workspace 中完成编码、编译、单测、静态检查、自查并提交 PR | 便于 CLI `agent run "Core AI AutoDev"` 按名解析 |
| `sandboxConfig.enabled` | `true` | 必须启用沙箱 |
| `sandboxConfig.workspaceEnabled` | `true` | 强制要求持久化 Workspace |
| `sandboxConfig.workspaceProfile` | `workspace-build` | 8 GiB / 4 CPU |
| `sandboxConfig.workspaceSizeGb` | `64` | 见 §6.2.1（U2） |
| `sandboxConfig.image` | `chancetop/core-ai-sandbox-dev:1.0.61-dev.1` | 需依赖 P1 代码补齐 `WorkspacePolicy` 镜像传导（D3） |
| `sandboxConfig.networkEnabled` | `true` | 需要拉代码与包依赖 |
| `maxTurns` | `200` | 对齐默认上限；复杂需求拆分为多轮 turn 续跑 |
| `timeoutSeconds` | `3600` | 与交互会话 `RuntimeLimits.DEFAULT_TURN_TIMEOUT_SECONDS=3600` 对齐，同时保证通过 `AgentRunner` 调用时不被 600s 截断 |
| `enableMemory` | `true` | 个人自有 Agent，天然按 `agent_id` 隔离，沉淀项目编译坑、测试技巧与代码规范（严禁在共享系统 Agent 上开启） |
| `model` / `thinkingEffort` | 强代码推理模型 + `high`（具体 `model_id` 从部署环境 `list_models` 获取，U3） | 代码架构理解、精准编辑与复杂排错需要强模型；不硬编码具体供应商名 |

#### 6.3.2 System Prompt 核心要点

System Prompt 保持结构化与可执行（约 2–3 KB，避免把大段静态规范硬塞进 Prompt，规范下沉到 `/workspace/repo/AGENTS.md` 与 Skill）：

1. **角色与目标**：你是 `core-ai` 仓库的自主研发工程师，在持久化 `/workspace` 中根据用户提供的 Tech Design 自主完成端到端实现、验证与 PR 交付。
2. **标准工作流（8 步）**：
   - **Step 0 — 现场恢复**：读取 `/workspace/AGENTS.md`、`/workspace/.core-ai/NOTES.md`、`/workspace/repo/AGENTS.md`（若 repo 已存在）及 `git status`/`git log -n 5`；若 `/workspace/repo/.git` 尚不存在，先调 `require_github_installation_token(repo="chancetop-com/core-ai")` 再克隆并执行首次依赖预热。
   - **Step 1 — 消化 Tech Design**：完整阅读设计文档（仓库路径或 `/workspace/attachments/<sessionId>/...`），列出目标、非目标、受影响模块、待确认歧义点；若存在阻塞级设计缺口或未拍板 U 项，先向用户澄清再动代码。
   - **Step 2 — 制定实施计划**：用 `write_todos` 拆分有序步骤，必要时派只读子代理 `code-explorer` 摸清调用链与约束；对大改动先向用户呈现简洁计划（或在用户指示「直接实施」时直接进入编码）。
   - **Step 3 — 分支准备**：调 `require_github_installation_token` 确保凭据新鲜，`git fetch origin`，基于 `origin/master` 创建分支 `autodev/<short-slug>`（续跑时复用既有分支）。
   - **Step 4 — 迭代编码**：严格遵守 `/workspace/repo/AGENTS.md` 的代码风格与 core-ng 强约束（禁止 `Object`/`Map<String,Object>`/BSON Document 在 entity/DTO、entity 禁止原生类型、枚举 `@MongoEnumValue` 与 `@Property` 严格分离、新增 `.java` 纳入 git、类级英文 Javadoc 无行内冗余注释、避免全限定名）。每完成一个逻辑子任务做一次本地小提交。
   - **Step 5 — 分层验证**：先跑最小受影响单测（`--tests`），再跑完整受影响模块门禁（Checkstyle + PMD + SpotBugs + 全部单测 / 前端 build+lint+vitest / Go vet+test）。预计超 2 分钟的命令一律走 `run_in_background=true` + 日志重定向 + `async_task_output(poll)`。
   - **Step 6 — 独立自查**：检查 `git diff origin/master...HEAD` 与 `git status`，可派只读子代理 `code-reviewer` 审查边界条件、core-ng 约束、是否误改 `VERSION` / 无关文件 / 泄露密钥。
   - **Step 7 — 提交与创建 PR**：确认 token 有效（>50 分钟则重新申请），`git push -u origin autodev/<short-slug>`，按 `chancetop-github-workflow` 规范使用 `gh pr create --draft`（或按用户要求非 draft，见 U4）提交 PR，更新 `/workspace/.core-ai/NOTES.md`。
   - **Step 8 — 结构化汇报**：向用户汇报 PR URL、分支与 commit 列表、改动文件摘要、实际执行的验证命令与结果、未覆盖项与残余风险。
3. **硬性禁止事项（必须显式写入）**：
   - 严禁向 `master`/`main` 直接 commit 或 push，严禁 `--force` 强推非本人特性分支；
   - 严禁修改任何 `VERSION` 文件、严禁执行 Flyway、严禁部署或修改 `fbr-env-project`、严禁自行 merge PR；
   - 严禁将任何 token、API key、私钥写入 `/workspace` 任何文件或提交进 git；
   - 严禁跳过 Checkstyle/PMD/SpotBugs/测试（禁止 `--exclude-task`、`-x test`、`-x check` 伪造通过）；
   - 同一失败连续修复 3 次仍未解决时必须停止盲试并带现场日志上报阻塞。

#### 6.3.3 工具集配置

基于 `core-ai/src/main/java/ai/core/tool/BuiltinTools.java:41-72` 已存在的内建工具：

- **推荐配置（最小必要原则）**：挂载 `builtin:builtin-all` 或精细选择以下分组（若后端工具选择器支持单工具勾选，推荐剔除 `generate_image`/`generate_video`/`get_video_status`/`caption_image`/`summarize_pdf` 以节省上下文）：
  - **规划与编排**：`write_todos`、`task`、`async_task_output`、`scheduled_task`、`present_choices`
  - **文件操作（沙箱拦截）**：`read_file`、`write_file`、`edit_file`、`glob_file`、`grep_file`
  - **代码执行（沙箱拦截）**：`run_bash_command`、`run_python_script`
  - **凭据**：`require_github_installation_token`
  - **外部文档检索（可选）**：`web_fetch`、`web_search`（排错查上游框架文档时使用）
- **明确不挂载**：`builtin:self-harness:*`（防止开发 Agent 误改平台 Agent/Skill/Dataset 定义）、生产/UAT 集群 MCP（防止越权触碰运行环境）。

#### 6.3.4 Skills 挂载

| Skill | 来源 | 作用 |
|---|---|---|
| `chancetop-github-workflow` | 平台既有 catalog skill（具体 id/版本：**待确认**） | 统一分支命名、commit 风格、PR 描述格式与 GitHub App token 使用规范 |
| `core-ai-cli-manual` | 本仓 `docs/skills/core-ai-cli-manual/SKILL.md`（同步在平台 catalog） | 规范 CLI 与 `core_ai_session` Hub SDK 用法，涉及 CLI/Hub 改造时直接对照权威手册 |
| `core-ai-dev-conventions`（建议 P1 新增） | 新建 catalog skill（源文可沉淀在 `docs/skills/core-ai-dev-conventions/SKILL.md`） | 收录 `core-ng` 常见启动失败雷区、SpotBugs/PMD/Checkstyle 高频规则、Flyway 编号检查方式、Gradle 模块测试命令，避免主 Prompt 冗长 |

#### 6.3.5 Subagents 设计

`TaskTool.java:304` 已确认子代理自动继承父会话的 `WorkspaceSandbox`，且服务端 `BackgroundTaskManager` + `SandboxSubagentOutputSinkFactory` 已支持子代理后台执行与输出落盘（`/workspace/.core-ai/tasks/<taskId>.out`）。遵循 `design-persistent-workspace.md` §3.3 规则 8（共享卷无文件锁），**明确分工如下（D7）**：

| Subagent | 权限定位 | 推荐模型 | 职责 | 写文件权限 |
|---|---|---|---|---|
| `code-explorer` | 只读探索（`builtin-file-read-only` + 只读 bash 或仅文件工具） | 快速轻量模型（省 token/降延迟） | 并行搜索调用链、核对接口/表结构/迁移编号、产出精炼定位报告 | **禁止写卷** |
| `code-reviewer` | 只读审查（`builtin-file-read-only` + 只读 `git diff`） | 强推理模型（最好与主 Agent 不同视角或独立干净上下文） | 提交 PR 前独立审查 `git diff`：对照 Tech Design 查遗漏、查 core-ng 约束、查测试覆盖与边界异常、查是否误改禁止文件 | **禁止写卷** |
| `test-runner` | 验证诊断（文件读取 + `run_bash_command` + `async_task_output`） | 中等/轻量模型 | 接管长耗时测试/静态检查执行，解析 Checkstyle/PMD/SpotBugs/JUnit 失败堆栈，浓缩成「文件:行号 + 根因」回报主 Agent，减少主上下文污染 | 仅允许写 `/workspace/.core-ai/logs/`，**不改源码与 git 状态** |

> **串行写入不变量（D7）**：所有源码修改、依赖安装、`git add/commit/push` 只能由主 Agent 串行执行；主 Agent 派发后台只读子代理时，自身不同时切换 git 分支或执行 `git checkout/reset`，防止子代理读到撕裂的工作树。

---

### 6.4 网络与凭据设计

#### 6.4.1 Egress 网络白名单需求

自主开发 Workspace 必须访问以下外部域名（TCP 443，另加集群 DNS UDP/TCP 53 与 `core-ai-server` 内部回环/Hub 通信）：

| 类别 | 域名 | 用途 |
|---|---|---|
| 代码托管与 PR | `github.com`、`api.github.com`、`objects.githubusercontent.com`、`codeload.github.com` | `git clone/fetch/push`、`gh pr create`、GitHub Release/LFS |
| Java / Maven 依赖 | `repo.maven.apache.org`、`repo1.maven.org`、`neowu.github.io`、`chancetop-com.github.io` | Maven Central + 项目 `build.gradle.kts:19,25` 自定义 `core-ng` 与 `com.chancetop` Maven 仓 |
| Gradle 插件与分发 | `plugins.gradle.org`、`services.gradle.org`、`downloads.gradle.org`、`plugins-artifacts.gradle.org` | Gradle Plugin Portal（SpotBugs/Checkstyle/GraalVM 插件）与 Wrapper 校验 |
| Node / npm 依赖 | `registry.npmjs.org` | `core-ai-frontend` / `core-ai-desktop` 依赖安装 |
| Go 模块依赖 | `proxy.golang.org`、`sum.golang.org`、`storage.googleapis.com` | `core-ai-sandbox-runtime` / `core-ai-sandbox-terminal-gateway` `go test` |
| Python 依赖（按需） | `pypi.org`、`files.pythonhosted.org` | `sdk/core-ai-session` 单测依赖 |

> **易漏域名提示**：`build.gradle.kts:18-29` 强依赖 `https://neowu.github.io/maven-repo/` 与 `https://chancetop-com.github.io/maven-repo/`（托管在 GitHub Pages）。若运维配置出站白名单时遗漏 `*.github.io`，Gradle 会在解析 `core.framework:core-ng:9.4.2` 时直接失败。

#### 6.4.2 GitHub 凭据按需获取与不落盘机制

复用现有正规通道（F09）：

```text
Agent 调用 require_github_installation_token(repo="chancetop-com/core-ai")
  │
  ▼  server 侧（沙箱无权接触 GitHub App 私钥）
GitHubInstallationTokenService.getInstallationToken(repo)  →  1h 短期 token
  │
  ▼  RequireGithubInstallationTokenTool.injectIntoSandbox()
沙箱内执行脚本（umask 077）：
  ├─ 写 /tmp/.core-ai/credentials/git-credentials    ← emptyDir（内存/临时盘），随 Pod 休眠/销毁自动清除
  ├─ 写 /tmp/.core-ai/credentials/gh/hosts.yml       ← 同上，GH_CONFIG_DIR 受保护不可被用户覆盖
  └─ git config --global credential.helper "store --file=/tmp/.core-ai/credentials/git-credentials"
                                                     ← 仅把文件路径指针写入 /workspace/home/.gitconfig，零明文！
```

- **过期续期**：Installation token 有效期 1 小时。长研发任务（> 50 分钟）在执行 `git push` 或 `gh pr create` 前遇到 `401/403` 时，Agent 重新调用一次 `require_github_installation_token` 即可原子覆盖 `/tmp/.core-ai/credentials/*`，无需人工介入。
- **不落盘核对**：`/workspace/.core-ai/env`、`/workspace/repo/.git/config`（禁止把 token 拼进 remote URL！）、`/workspace/home/.netrc`、`/workspace/.core-ai/NOTES.md` 均不得出现 `ghs_` / `ghp_` token。
- **已识别的凭据作用域缺口与加固（P2）**：`GitHubInstallationTokenService.java:195-200` 当前调用 `POST /app/installations/{id}/access_tokens` 时发送空 body，签发的 token 拥有整个 GitHub App installation 下所有仓库与权限。P2 建议扩展 `createInstallationToken(installationId, repoName)`，在请求体中显式传入 `{"repositories": ["<repoName>"], "permissions": {"contents": "write", "pull_requests": "write", "issues": "read", "checks": "read", "actions": "read"}}`，实现最小权限 + 单仓收敛（详见 U5）。

#### 6.4.3 `networkEnabled=true` 的风险与限制

1. **当前风险暴露面**：F08 核对表明，`WorkspaceSandboxCRBuilder` 当前没有下发网络策略标签，且 `design-persistent-workspace.md` §9.3 记载 dev AKS 集群此前为 `networkPolicy: none`（当前是否已开启待运维确认）。这意味着 dev 试点期联网 Workspace 与现有普通联网沙箱暴露面一致，**可探测内网 Pod IP 与云实例元数据地址 `169.254.169.254`**。
2. **已有缓解**：`WorkspaceSandboxCRBuilder.java:81` 已强制 `automountServiceAccountToken: false`，Pod 无法直接调用 K8s API；同时 Workspace Pod 不挂载任何生产数据库/云账号环境变量。
3. **P1 试点边界 vs P2 GA 门禁（D8）**：
   - **P1（dev 内部试点）**：仅授权内部研发人员在 dev 集群使用，明确标注网络策略未生效前的信任前提（受控内部用户 + 受控代码仓）。
   - **P2（推广至 UAT/团队常规使用前置）**：必须在 AKS 启用 NetworkPolicy 引擎，并按 `core-ai/component=workspace` + `core-ai/network-profile=public-egress` 部署静态 NetworkPolicy：Ingress 仅放行 `core-ai-server` 与 `core-ai-sandbox-terminal-gateway`；Egress 显式拒绝 `169.254.169.254/32` 与集群私有网段（除 DNS 与 `core-ai-server` Hub 端口），放行 §6.4.1 的 HTTPS 443 出站；上线前必须用沙箱内 `curl` 实测阻断生效。

---

### 6.5 长任务模型与生命周期交互

#### 6.5.1 全链路时间参数与硬上限对齐表

这是自主开发流程最容易踩坑的环节。将源码核实的所有超时、TTL 与休眠参数放在同一张时间轴上审视：

| 层级 | 参数 | 现有源码默认值 | 证据位置 | Dev Agent 推荐值 | 说明 |
|---|---|---|---|---|---|
| 同步工具执行 | `MAX_BASH_TIMEOUT_MS` | `600_000` ms（10 min） | `main.go:763` | **保持 600s** | 同步命令只跑快速操作（< 2 min）；不拉高同步超时，防止 HTTP 占用与无进度盲等 |
| 异步工具执行（Workspace） | `ASYNC_MAX_TIMEOUT_MS` | `7_200_000` ms（2 h） | `WorkspaceSandboxCRBuilder.java:128` | **保持 7200s** | 足够覆盖任何 10–30 分钟 Gradle 全量构建或前端测试 |
| 异步任务保留期（Workspace） | `ASYNC_TASK_RETENTION_MS` | `7_200_000` ms（2 h） | `WorkspaceSandboxCRBuilder.java:129` | **保持 7200s** | 终态结果 2 小时内可被轮询回收，不轻易丢结果 |
| 异步并发数（Workspace） | `MAX_ASYNC_TASKS` | `10` | `WorkspaceSandboxCRBuilder.java:127` | **保持 10** | 满足后台构建 + 日志辅助脚本 + 子代理并发 |
| 工具输出截断 | `MAX_OUTPUT_SIZE` | `30 KB` | `SandboxConstants.java:66` | **保持 30 KB** | 长构建一律重定向写日志文件 `/workspace/.core-ai/logs/*.log`，靠 `tail` 读尾部 |
| 单 Turn 墙钟看门狗 | `RuntimeLimits.turnTimeoutSeconds` | `3600` s（1 h） | `RuntimeLimits.java:19`；`SessionTurnWatchdog.java:40` | **保持 3600s** | 单 turn 可容纳 1–2 次完整 15–30 分钟构建+修复循环；超长任务主动拆多 turn |
| Agent 定义超时 | `AgentDefinition.timeoutSeconds` | `600` s（10 min） | `AgentDefinitionService.java:102` | **调至 `3600` s** | 避免非交互 `AgentRunner` 路径在 10 分钟处误杀 |
| Turn 租约 TTL / 等待 | `leaseTtlSeconds` / `leaseWaitSeconds` | `600` s / `30` s | `WorkspaceDefaults.java:19-20` | **保持 600s / 30s** | 活跃 turn 由 `WorkspaceLeaseHeartbeat` 持续续租；Pod 崩溃后最多 10 分钟可接管 |
| 最短运行防抖 | `minRuntimeSeconds` | `300` s（5 min） | `WorkspaceDefaults.java:21` | **保持 300s** | 防止刚唤醒就睡 |
| 空闲休眠阈值 | `idleSleepMinutes` | `15` min | `WorkspaceDefaults.java:18` | **Dev Workspace 设为 `30` min** | 减少人机交互评审间隙的冷启动；仍能显著省算力 |
| 最长连续运行 | `maxRuntimeSeconds` | `28800` s（8 h） | `WorkspaceDefaults.java:22` | **保持 8 h** | 满 8h 后在 turn 空闲边界由 Sweeper 回收；8h10m 处 K8s `shutdownTime` 硬删 Pod |
| CLI 单次等待上限 | `core-ai-cli agent run --timeout` | 默认 `120` s，上限 `300` s | `AgentRunCommand.java:50` | **投喂长任务用 `--detach`** | 避免 CLI 超时退出码 6 造成误判；改用 `agent status` 轮询 |

#### 6.5.2 10–30 分钟构建与测试的生存协议（D9）

1. **强制异步化 + 日志落盘**：任何 Gradle `check`/`build`/`test`、全量 `npm ci`、`vitest` 等耗时 > 2 分钟的命令，Agent 按以下固定模板执行：
   ```bash
   # run_bash_command: run_in_background=true, timeout=1800000 (30 min)
   set -o pipefail
   LOG="/workspace/.core-ai/logs/gradle-server-check-$(date +%Y%m%d-%H%M%S).log"
   cd /workspace/repo && ./gradlew :core-ai-server:check --stacktrace > "$LOG" 2>&1
   RC=$?
   echo "EXIT_CODE=$RC LOG=$LOG"
   tail -n 80 "$LOG"
   exit $RC
   ```
2. **后台任务与 Lease / 休眠的安全联动**：
   - 提交后 `SandboxClient` 返回 `pending + sandboxTaskId`，服务端登记到 `ToolCallAsyncTaskManager`；
   - `RuntimeGovernanceModule.java:58-60` 已将 `WorkspaceService.sessionBusy` 绑定为 `turnStates.liveness(sessionId) != NOT_RUNNING || asyncTasks.hasOpenSandboxTask(sessionId)`；
   - 因此只要后台 Gradle/npm 任务在跑：`WorkspaceSweeper`（`WorkspaceSweeper.java:94-96`）**绝不会休眠该 Workspace**，其他会话也**无法抢占 lease**，且 `WorkspaceLeaseHeartbeat` 持续续期 600s TTL。
3. **分步验证降低单步爆炸半径**：
   - 先跑精准编译与单测：`./gradlew :core-ai-server:test --tests "ai.core.server.workspace.WorkspaceCreatorTest"`（通常 20–60s）；
   - 通过后再跑静态检查与全模块门禁：`./gradlew :core-ai-server:check`（通常 5–15 min）；
   - 严禁上来就跑根级 `./gradlew build`（会同时构建 benchmark / cli / 所有子模块，耗时长且易被无关模块干扰）。
4. **跨 Turn 与跨 Session 续跑机制**：
   - **场景 A（接近 3600s turn 上限或 200 turns）**：Agent 在完成当前子里程碑后，将现场写入 `/workspace/.core-ai/NOTES.md` 并做一次 WIP commit，向用户输出阶段进度报告与「下一步将执行 XXX，请回复继续」；用户回复「继续」即开启新 turn 续跑（Workspace 保持 warm 30 min，零冷启动）。
   - **场景 B（无人值守分段续跑）**：如需跨 turn 自动跟进长后台任务，Agent 可在当前会话使用 `scheduled_task` 工具（`SessionScheduler.java:61` 直接向同一 `sessionId` 发送唤醒消息），在 10–15 分钟后自动检查后台任务日志并推进下一步（注意完成后取消一次性/周期定时任务，避免空转耗 token）。
   - **场景 C（隔天或休眠后跨 Session 续跑）**：Workspace 休眠只删 Pod 不删 PVC；次日用户无论是续接原会话还是新开会话，首条工具调用自动唤醒 Pod（约 20–60s）→ `start.sh` 清理锁文件 → Agent 读 `/workspace/.core-ai/NOTES.md` + `git status` + `git log -n 5` 即可精准回到断点，无需重新 clone 或重下依赖。
   - **场景 D（逼近 `maxRuntimeSeconds=8h` 硬边界）**：Pod 连续运行满 8 小时后，`WorkspaceSweeper` 会在当前 turn 结束后的下一个 1 分钟 tick 触发 sleep（`WorkspaceSweeper.java:129`）；若单个 turn 在第 7h50m 仍持续不结束，8h10m 时 K8s `shutdownTime` 会直接删除 Pod 导致正在跑的 Gradle 进程被杀。因此 Agent 单个任务若涉及多轮长构建，应保持单 turn 在 30–45 分钟内收口，自然让出空闲边界完成平滑轮换。

---

### 6.6 人机协作协议

#### 6.6.1 Tech Design 存放位置与最小规范

- **标准位置**：推荐放在仓库 `docs/cn/design-<feature-slug>.md`（或用户本地未提交的 `.md` 设计稿）。
- **输入设计文档的最小要素（建议，非强校验）**：
  1. 目标与非目标；
  2. 受影响模块与关键改动点（API/数据模型/状态流）；
  3. 明确约束与禁止项（如是否允许新增迁移文件、兼容要求）；
  4. 可执行的验收标准（单测/接口行为）。

#### 6.6.2 投喂方式（3 种标准入口）

| 入口 | 适用场景 | 具体操作 | Workspace 行为 |
|---|---|---|---|
| **入口 1：Web Chat 新会话（推荐交互开发）** | 需要中途评审计划、回答澄清问题、打开内置 Terminal 旁观 | 选择 `Core AI AutoDev` Agent → 直接给出仓库内设计路径（如「请按 `docs/cn/design-xxx.md` 实施」）或拖拽上传本地 `.md` 附件（自动落盘 `/workspace/attachments/<sessionId>/<file>`） | 自动绑定默认 Dev Workspace，支持流式查看进度与打开终端 |
| **入口 2：`core-ai-cli agent run`（推荐本地/脚本触发，D11）** | 开发者在本地写完设计稿直接甩给远端 Agent 异步跑 | `core-ai-cli agent run "Core AI AutoDev" --task "按附件技术设计实施并提 Draft PR" --attach-file docs/cn/design-xxx.md --detach --json`；随后用 `core-ai-cli agent status <taskId>` 查询，`input_required`(退出码 7) 时用 `core-ai-cli agent reply <taskId> --message "..."` 回复，或用 `--context-id <ctx>` 追问 | 经 A2A → `AgentSessionManager` 自动绑定同一用户的默认 Dev Workspace（F15） |
| **入口 3：既有会话 / 新会话续跑** | 隔天继续改 PR review 意见，或开启新会话避免旧上下文过长 | 在原会话发「按 PR #xxx 的 review 意见修改并重跑测试」，或新开会话并说明分支名 `autodev/<slug>` | 共享同一默认 Workspace；文件、分支、缓存全部在 `/workspace/repo` |

#### 6.6.3 完成定义（DoD）

Agent 只有在全部满足以下条件后才可宣告任务完成：

1. **分支合规**：工作在基于最新 `origin/master` 切出的特性分支 `autodev/<slug>` 上，工作树干净（无未追踪临时文件、无调试残留）。
2. **范围合规**：改动严格覆盖 Tech Design 要求，未触碰禁止文件（`VERSION`、`fbr-env-project`、无关模块）。
3. **验证通过**：受影响模块的编译、单测与静态检查（Checkstyle / PMD / SpotBugs / ESLint / `go vet`）**全部真实执行并通过**，并在最终汇报中附上执行的精确命令、退出码与关键结果摘要（测试用例数/日志文件路径）。
4. **自查完成**：已核对 `git diff origin/master...HEAD`（复杂改动经 `code-reviewer` 子代理复核），确认无 core-ng 违规、无明文密钥。
5. **PR 提交**：已推送分支并创建 PR（P1 默认 Draft PR，待用户确认 U4），PR body 包含：关联 Tech Design、改动摘要、验证命令与结果、已知限制与风险点。
6. **现场落盘**：`/workspace/.core-ai/NOTES.md` 已更新为最新状态，方便后续针对 review 意见继续迭代。

#### 6.6.4 失败与阻塞回报协议

遇到以下任意情况，Agent 必须**停止继续盲改**并立即向人回报：
- Tech Design 存在关键歧义或相互矛盾的约束（用 `present_choices` 给出 2–3 个选项与推荐项）；
- 连续 **3 次**修复同一编译/静态检查/单测失败仍无法通过；
- 遇到环境阻塞（依赖仓库 403/超时、GitHub token 获取失败、磁盘使用率 > 90%）；
- 任务需要超出 Agent 权限的操作（如需要执行 Flyway、调整 K8s RBAC/ConfigMap、配置新 Secret）。

阻塞汇报固定格式：**当前阶段 / 分支与已提交进度 / 精确报错与日志路径 / 已尝试方案 / 需要人工决策或处理的最小动作**。

#### 6.6.5 人工 Review 卡点

```text
人提供 Tech Design
   │
   ▼  [可选 Gate 1：大改动/架构歧义时确认实施计划]
Agent 自主：切分支 → 编码 → 编译/单测/静态检查 → 自查 → 提 Draft PR + 汇报
   │
   ▼  [强制 Gate 2：人工 Code Review + GitHub Actions CI 全绿 + 人工 Merge]
   │    （如需修改：人在会话里给 review 意见 → Agent 在同分支续改再推）
   ▼  [强制 Gate 3：人工负责 VERSION bump / Flyway / 部署 / 集群变更]
```

---

### 6.7 安全护栏

坚持**「平台硬护栏兜底 + 沙箱本地约束 + Prompt 行为规范」三层纵深防御**，不把安全寄托在单层 Prompt 听话上（D10）：

| 风险面 | 硬护栏（技术强制） | 软护栏（流程/Prompt） | 当前缺口与补齐阶段 |
|---|---|---|---|
| **误推 `master`/`main` 或强制覆盖** | ① GitHub 仓库 Branch Protection Rule（禁止直推 `master`、禁止 force-push、必须 PR + CI + Review）；② `bootstrapScript` 全局配置 `core.hooksPath=/workspace/.core-ai/git-hooks/pre-push` 本地拦截推 `master`/`main` | System Prompt 禁止在 `master` 提交/推送 | 需运维确认 GitHub App 不在 branch protection bypass 列表中（U6） |
| **误改 UAT/prod 或 `fbr-env-project`** | ① Workspace Pod `automountServiceAccountToken: false`（`WorkspaceSandboxCRBuilder.java:81`），无 kubeconfig、无集群凭据；② 不挂载任何部署/K8s/Azure MCP；③ GitHub App 安装范围仅授权目标代码仓（P2 进一步在 API 层按 repo 收窄 token） | System Prompt 禁止触碰部署与集群配置 | P2 补齐 `GitHubInstallationTokenService` 请求体 `repositories` 白名单收窄（U5） |
| **数据库迁移误应用** | Workspace 内无 dev/UAT/prod 数据库连接串与账号，物理上无法连库执行 Flyway | 允许按最新版本号在 `core-ai-server-db-migration` 中**只写 SQL 文件**，严禁运行 Flyway 命令 | 无额外缺口；注意 Agent 新增迁移前必须先 `ls` 核对最新迁移号 |
| **密钥写入持久卷或提交进 Git** | ① `RequireGithubInstallationTokenTool` 注入到 `/tmp/.core-ai/credentials`（emptyDir），且 `GH_CONFIG_DIR` 在 `workspace_env.go:36` 受保护；② PR 触发 `.github/workflows/secret-scan.yml` 扫描 | System Prompt 禁止写密钥到 `/workspace` 或把 token 拼进 git URL；提 PR 前自检 `git diff` 是否含 `ghs_`/`ghp_`/`sk-`/`BEGIN PRIVATE KEY` | P2 可在 git `pre-commit` hook 增加轻量正则密钥拦截 |
| **跨用户 / 跨 Workspace 隔离** | `WorkspaceService.load()` 强校验 `ownerUserId`；独立 PVC + 独立 Pod + PG turn lease 单写者；`WorkspaceWebServiceImpl` 全部经 `AuthContext.userId` 鉴权 | 不共享开发 Workspace；多任务并行新建独立 Workspace | 无缺口（已实现） |
| **高危 Shell 命令防护** | 核实当前 `ShellCommandTool` 与 `core-ai-sandbox-runtime` **无内建命令黑名单拦截器**；风险由独立沙箱 Pod + 独立 PVC + 无集群/生产权限兜底 | System Prompt 禁止 `rm -rf /workspace`、禁止修改 `/usr`/`/etc`、禁止 `curl \| sh` | P2 可选在 runtime `/execute` 增加可配置危险模式拦截（如阻止直接删除 `/workspace` 根挂载点、阻断带 token 的 git remote set-url） |
| **任意自定义镜像注入** | P1 在扩展 `WorkspaceCreateRequest.image` / `WorkspacePolicy.image` 时，服务端增加 `sys.workspace.allowedImagePrefixes` 白名单校验（默认 `chancetop/core-ai-sandbox-`），同时收紧 `WorkspaceImageUpgrader.validateImage()` | 仅由管理员或预设列表选择镜像 | 当前 `WorkspaceImageUpgrader.java:107-113` 仅校验长度与空白，P1 必须补前缀白名单（D3） |

---

### 6.8 可观测性与失败复盘

#### 6.8.1 现有可观测性入口整合

| 维度 | 机制与入口 | 源码依据 | 使用方式 |
|---|---|---|---|
| **实时交互终端** | `SandboxTerminalService` + `core-ai-sandbox-terminal-gateway` | `SandboxTerminalService.java:103-123`；`WorkspaceTerminalActivityListener.java:30-44` | 在 Web Chat 会话内打开 Terminal 直连当前 Workspace Pod，实时 `tail -f /workspace/.core-ai/logs/*.log` 或 `top`/`git status`；终端心跳每 60s 自动续活 Workspace。**注意**：冷 Workspace 需先在 Settings → Workspaces 点 Wake（或发一条消息）再连终端（`SandboxTerminalRuntimeResolver` 不自动 wake） |
| **调用链 Trace** | `/api/traces`、`/api/traces/sessions/:sessionId/summary`、`/api/traces/:traceId/spans` | `TraceWebService.java:10-41` | 排查 Agent 某轮为什么耗时久、哪次工具报错、token 消耗分布与子代理调用树 |
| **磁盘与 inode 采样** | `WorkspaceUsageService` 每 10 分钟调用 `GET /workspace/stat`，暴露 `GET /api/workspaces/:id/usage` | `WorkspaceUsageService.java:34-43,68-100`；`WorkspaceWebService.java:58-60` | 监控 64 GiB 卷用量与 inode 使用率，提前发现 Gradle/build 膨胀 |
| **生命周期审计事件** | `GET /api/workspaces/:id/events` | `WorkspaceWebService.java:50-52`；`WorkspaceRuntimeStarter.java:78,141` | 追踪 `created / woken / slept / auto_slept / bootstrap_failed / start_failed / image_upgraded / archived / reset` 完整时间线 |
| **平台指标** | `WorkspaceLifecycleJob` 写入 ActionLog（`workspace.slept_total`、`workspace.usage_sampled_total`、`workspace.orphan_*_total` 等） | `WorkspaceLifecycleJob.java:41-50` | 运维在 Kibana 监控 Workspace 整体健康与孤儿对账 |

#### 6.8.2 日志保留策略

| 日志类型 | 存放路径 | 保留机制 |
|---|---|---|
| Bootstrap / Start 日志 | `/workspace/.core-ai/logs/{bootstrap,start}-*.log` | `WorkspaceBootstrapRunner.java:31,68` 自动保留最近 20 个；末尾 60 行 / 4096 字符持久化在 `app.workspaces.last_bootstrap_log` |
| Profile 加载 stderr | `/workspace/.core-ai/logs/profile.log` | 持久在卷，随 Workspace 保留 |
| 后台子代理输出 | `/workspace/.core-ai/tasks/<taskId>.out` | `WorkspaceTaskOutputs.java:20,30-45` 在每次 runtime attach 时自动清理超 7 天文件 |
| Gradle / npm / Go 构建测试日志 | `/workspace/.core-ai/logs/build-*.log`（本设计约定） | 由 `startScript` 或 Agent 定期清理超 7 天日志（`find /workspace/.core-ai/logs -name 'build-*.log' -mtime +7 -delete`），防止长期撑爆卷 |

#### 6.8.3 失败现场复盘 SOP

当一次自主开发任务失败或中断时，按以下 4 步复盘：
1. **查会话与 Trace**：看 Agent 最终回报与 `/api/traces/sessions/:sessionId/summary`，定位是在哪一步（clone / 编译 / 单测 / 静态检查 / push）失败及是否触发 3600s turn 超时。
2. **查 Workspace 状态与事件**：调用 `GET /api/workspaces/:id` 与 `GET /api/workspaces/:id/events`，区分是 `volume_status=ERROR`（存储问题）、`runtime_status=ERROR`（镜像/调度/`bootstrap_failed`/`start_failed`，直接看 `lastBootstrapLog`）还是 `WORKSPACE_BUSY`（并发冲突）。
3. **进现场核对**：唤醒 Workspace 后通过 Terminal（或发只读排查消息）检查 `/workspace/.core-ai/NOTES.md`、`git status`、`git log -n 5`、`df -h /workspace` 及 `/workspace/.core-ai/logs/` 最新日志。
4. **分级恢复**：代码/测试问题直接发消息续跑；初始化脚本问题改脚本后调 `POST /api/workspaces/:id/retry`（带 `rerun_bootstrap=true`）；仅当环境彻底损坏且已确认代码已 push 或已先调 `POST /api/workspaces/:id/archives` 归档后，才执行 `reset`。

---

## 7. 决策台账

### 7.1 已定设计建议（D1–D12，待 Review 批准）

| ID | 决策 | 核心理由 | 正文落点 |
|---|---|---|---|
| **D1** | 新建独立分层镜像 `chancetop/core-ai-sandbox-dev`，基于 `chancetop/core-ai-sandbox-runtime:<version>` 叠加 JDK 25 + Go 1.22 + Gradle 9.3.0 分发包 | 不膨胀通用聊天 warm pool 镜像，且严格共享同一 runtime 二进制与 Hub SDK 协议 | §5.1、§6.1.1 |
| **D2** | P1 在产品内创建自有 Agent（`Core AI AutoDev`），不作为共享系统 Agent 写入 `SchemaMigrationVDefaultAgent` | 支持零发版快速迭代 Prompt、允许安全开启 per-owner `enable_memory=true`、且不向非研发普通用户暴露 | §5.2、§6.3.1 |
| **D3** | 扩展 `WorkspacePolicy`、`WorkspaceCreateRequest` 与 `WorkspaceCreator.resolveDefault()` 支持 `image`（受前缀白名单校验）及可选 `bootstrapScript`/`startScript`/`idleSleepMinutes` 传导 | 填补当前 Agent `image` 无法落到新建默认 Workspace 的关键缺口，避免每次手工升级 + 强制 archive | §5.3、§6.7 |
| **D4** | Dev Agent 与 Workspace 默认绑定不可变镜像 tag（`<runtimeVersion>-dev.<devRev>`）而非 `:latest` | `WorkspaceSandboxCRBuilder` 强制 `imagePullPolicy: Always`，不可变 tag 防止工具链静默漂移并保障升级/回滚可审计 | §6.1.2 |
| **D5** | 镜像升级复用 `WorkspaceImageUpgrader`（强制 checkpoint archive）+ `WorkspaceArchiveRestorer` 原地回滚；升级前先清理可再生构建产物，P2 补 archive 排除规则 | 复用已上线安全闭环，同时避免打包数 GB 缓存拖垮 archive 速度与 server 临时盘 | §6.1.6 |
| **D6** | `bootstrapScript` 只做骨架、git 身份、`.core-ai/env`、git `pre-push` hook 与工具链校验；仓库 clone 与首次依赖预热由 Agent 首轮获取 GitHub token 后执行 | 彻底消除 bootstrap 阶段无短期凭据的矛盾，杜绝将长期 PAT 写进脚本或卷 | §6.2.2、§6.4.2 |
| **D7** | 引入 `code-explorer`、`code-reviewer`、`test-runner` 三个子代理，且严格执行「主 Agent 串行写源码/git，子代理默认只读」 | 规避共享持久卷无文件锁下的并发写冲突，同时用轻量模型分担搜索/日志解析以节省主上下文 | §6.3.5 |
| **D8** | Dev Workspace 默认 `network_enabled=true` 并在 P1 仅面向内部研发于 dev 环境试点；GA 推广前以 AKS NetworkPolicy 实测生效为硬前置 | 满足开发必须拉代码与依赖的刚需，同时诚实界定当前网络暴露面，不宣称尚未生效的隔离 | §6.4.3 |
| **D9** | 保持同步 bash 600s 上限不变，所有 > 2 分钟构建/测试一律走 Workspace 已放开的 2 小时 `run_in_background=true` + 日志文件 + `async_task_output` + `NOTES.md` 检查点 | 充分利用已实现的 7200s 异步超时与 `hasOpenSandboxTask` 防休眠联动，避免 HTTP 挂起与 30 KB 截断 | §6.5.2 |
| **D10** | 安全护栏采用「GitHub 分支保护 + 沙箱 `pre-push` hook + 无集群/DB 凭据 + Prompt 禁令」多层防线，不单靠 Prompt | Prompt 可能被长上下文稀释或误触发，关键破坏操作必须有平台级硬拦截 | §6.7 |
| **D11** | `core-ai-cli agent run --attach-file --detach` 与 Web Chat 并列为正式投喂入口 | 已核实 CLI A2A 路径直接复用 `AgentSessionManager` 与 Workspace 绑定，零改造即可打通本地设计稿投喂 | §4.1(F15)、§6.6.2 |
| **D12** | P1 聚焦 JVM/Node/Go 标准构建与门禁，暂不在 Dev 镜像内置 GraalVM `native-image` | 控制镜像体积与 8 GiB 内存预算，优先跑通 95% 日常研发变更闭环 | §3.2、§10 |

### 7.2 待用户拍板项（U1–U7）

| ID | 待确认问题 | 选项与推荐默认值 | 影响范围 |
|---|---|---|---|
| **U1** | Dev Agent 最终交付形态：仅 P1 产品内创建，还是 P2 纳入平台内建可 Fork 模板（类似 `default-assistant`）？ | **推荐**：P1 先产品内创建并导出 JSON 模板入库；跑通 5–10 个真实需求后再决定 P2 是否做成可 Fork 模板 | §5.2、§10 |
| **U2** | Dev Workspace 默认卷容量：`48 GiB` 还是 `64 GiB`？（当前默认 `32 GiB`，每用户总配额 `96 GiB`） | **推荐**：`64 GiB`（多模块构建 + Gradle/npm/Go 缓存峰值 20–25 GiB，64 GiB 余量充足且还能再留 32 GiB 给个人默认助手 Workspace） | §6.2.1 |
| **U3** | `Core AI AutoDev` 主 Agent 与只读子代理分别绑定哪个具体 `model_id`？ | **推荐**：主 Agent 选当前 dev `list_models` 中代码推理最强的模型 + `thinkingEffort=high`；`code-explorer`/`test-runner` 选高性价比快速模型（需按 dev 实际可用模型列表拍板） | §6.3.1、§6.3.5 |
| **U4** | Agent 提交 PR 的默认状态：**Draft PR** 还是 **Ready for Review PR**？ | **推荐**：默认 `--draft`（除非用户指令明确写「直接提 Ready PR」），减少未人工初审前误触发全员通知 | §6.3.2、§6.6.3 |
| **U5** | `GitHubInstallationTokenService` 是否在 P1 顺手加上 `repositories: [repo]` 请求体收窄，还是放 P2？ | **推荐**：若 GitHub App 同时安装了多个公司私有仓，建议提前到 **P1**（改动量仅 ~20 行，安全收益极高）；若仅安装了 `core-ai` 单仓可放 P2 | §6.4.2、§6.7 |
| **U6** | `chancetop-com/core-ai` 仓库当前是否为私有仓，且 GitHub App 是否已被排除在 `master` 分支保护 bypass 列表之外？ | 需仓库管理员确认；同时决定 `bootstrapScript` 是否保持「不 clone，由首轮拿 token 后 clone」（D6） | §6.2.2、§6.7 |
| **U7** | `AgentSandboxConfig` 除传导 `image` 外，是否需要在 P1 同步把 `workspaceBootstrapScript` / `workspaceStartScript` / `workspaceIdleSleepMinutes` 也加入 Agent 配置实体与前端编辑器？ | **推荐**：P1 先传导 `image` + 允许 `POST /api/workspaces` 指定 `image`（最小代码改动，脚本通过 Workspace API/UI 设置一次即可长期生效）；P2 再补 Agent 级默认 bootstrap/start 模板字段 | §5.3、§10 |

---

## 8. 失败矩阵

| # | 失败场景 | 典型现象 | 检测方式 | 处置与恢复策略 |
|---|---|---|---|---|
| **1** | **镜像构建失败**（CI） | `.github/workflows/sandbox-dev-build.yml` 红灯（上游 Temurin/Go/Gradle 下载 404/校验失败，或 smoke test 未通过） | GitHub Actions 失败通知 + Smoke Test 校验步骤中断推送 | ① 不推送新 tag，既有不可变版本 tag 零受影响；② 检查上游下载 URL/SHA 或基础镜像是否已推完；③ 修复后 `workflow_dispatch` 重跑 |
| **2** | **Workspace 起不来**（PVC Pending / Pod 调度失败 / 镜像拉取失败） | 工具调用返回 `WORKSPACE_VOLUME_UNAVAILABLE` 或 `WORKSPACE_WAKE_FAILED`；`runtime_status=ERROR` | `GET /api/workspaces/:id` 查看 `errorCode/errorMessage` + `events` + K8s `kubectl describe pvc/pod`（运维） | ① 若镜像名拼错或未推送：更正后更新 image；② 若 `workspace-build`（8 GiB/4 CPU）节点余量不足或 Azure Disk zone 不匹配：先 sleep 其他闲置 Workspace 释放挂载位，或由运维扩容 workspace node pool；③ 卷数据完好，排除后调用 `POST /api/workspaces/:id/wake` |
| **3** | **Bootstrap / Start 脚本失败** | `runtime_status=ERROR`，`errorCode=WORKSPACE_BOOTSTRAP_FAILED` 或 `WORKSPACE_START_FAILED`；**注意 runtime Pod 已被自动删除**（F11） | `GET /api/workspaces/:id` 读取 `lastBootstrapLog`（末尾 60 行 / 4096 字符）与 `events` | ① 修正脚本并通过 `PUT /api/workspaces/:id` 更新；② 调用 `POST /api/workspaces/:id/retry`（bootstrap 失败需传 `rerun_bootstrap=true`）；卷不会丢失 |
| **4** | **依赖下载被墙 / 超时**（Maven / GitHub Pages / npm / Go proxy） | Gradle 报 `Could not resolve core.framework:core-ng` / `Read timed out`；npm/Go 连接超时 | 后台任务日志 `/workspace/.core-ai/logs/build-*.log` 报错退出码非 0 | ① 优先利用卷内已有缓存加 `--offline` 应急跑单测（若无新依赖）；② 核对集群出站网络/DNS/代理及是否漏放 `neowu.github.io`/`chancetop-com.github.io`；③ 代理场景在 `/workspace/.core-ai/env` 配置 `HTTP_PROXY`/`HTTPS_PROXY`/`NO_PROXY` 后重试 |
| **5** | **GitHub Token 拿不到或中途过期** | `require_github_installation_token` 返回配置缺失/HTTP 4xx；或 `git push`/`gh pr create` 报 `401 Unauthorized` / `Authentication failed` | 工具返回 failed，或 `git/gh` 非零退出（因 `GIT_TERMINAL_PROMPT=0` 秒级失败不挂死） | ① 若运行超 1 小时过期：Agent 自动重新调用 `require_github_installation_token` 刷新 `/tmp/.core-ai/credentials` 后重试 push；② 若 GitHub App 未配置/私钥过期：立即上报阻塞，由管理员在 Settings → System Configuration 修复 |
| **6** | **构建 / 测试超时或触发 OOM** | 同步命令 600s 报 `timeout`；后台任务超设定 timeout；或 Gradle 报 `Exit code 137`（cgroup OOM）；或单 turn 3600s 被 `SessionTurnWatchdog` 取消 | `async_task_output(poll)` 返回 `timeout/failed`；日志出现 `Killed` / `OutOfMemoryError`；会话收到 cancelled 通知 | ① 同步超时：改用 `run_in_background=true` + 拆分模块测试；② OOM：核查 `profile` 是否为 `workspace-build`、降低 `GRADLE_OPTS` 堆内存（如 `-Xmx2560m -Dorg.gradle.workers.max=2`）并加 `--no-daemon` 重试；③ turn 3600s 取消：后台进程仍在跑时先查状态与日志，回复「继续」开启新 turn 衔接 |
| **7** | **磁盘写满（卷满 / inode 满）** | 构建报 `No space left on device`；git 写对象失败 | `GET /api/workspaces/:id/usage`（10 分钟采样）或 `df -h /workspace && df -i /workspace` | ① Agent 先清理 `/workspace/repo/build`、过期 `/workspace/.core-ai/logs/build-*.log`、无用 Gradle 旧版本缓存（`~/.gradle/caches`）；② 若仍不足：创建新更大容量 Workspace（最大 100 GiB）并通过归档恢复或重新 clone 迁移 |
| **8** | **并发跑两个任务（同 Workspace 冲突）** | 第二个会话等待 `leaseWaitSeconds`（30s）后返回 `409 WORKSPACE_BUSY`；或活动途中租约被接管返回 `WORKSPACE_REPLACED` | API 返回 `WORKSPACE_BUSY` / `WORKSPACE_REPLACED`；`GET /api/workspaces/:id/events` | ① 正常保护行为：等待前一个会话的 turn 及后台任务完成再继续；② 确需并行开发两个独立需求时，为用户显式创建第二个 Workspace 并分别绑定，不共享同一卷 |
| **9** | **任务中断恢复**（Server 部署重启 / Pod 被驱逐 / 超过 8h `maxRuntime`） | 正在运行的后台 Gradle 进程终止，轮询返回 `SANDBOX_TASK_LOST`；会话重建后重新 attach 或唤醒新 Pod | `async_task_output` 显式报错终止；`WorkspaceBootstrapRunner` 重跑 `start.sh` 清理 `.lock` 文件 | ① `/workspace` 下源码、git 本地 commit、依赖缓存全部完好；② Agent 读 `/workspace/.core-ai/NOTES.md` + `git status`，重新提交未完成的构建/测试命令即可续跑 |
| **10** | **镜像升级后新 Pod 启动失败** | `PUT /api/workspaces/:id` 升级镜像后 `runtime_status=ERROR` | `WorkspaceImageUpgrader` 抛 `WAKE_FAILED`/`START_FAILED`，`events` 含 `image_upgraded` 与 `archiveId` | 调用 `POST /api/workspaces/:id/restore` 传 `{"archive_id": "<checkpointId>", "allow_overwrite": true}`，触发 `WorkspaceArchiveRestorer.executeUpgradeRollback()` 自动切回旧镜像并恢复可用状态 |

---

## 9. 测试计划（dev 环境 E2E 验收用例）

以下全部用例均可在 dev 环境（开启 `sys.workspace.enabled=true` 且推送 `chancetop/core-ai-sandbox-dev:<tag>` 后）直接执行。

| 用例编号 | 用例名称 | 前置条件 | 执行步骤 | 期望结果 |
|---|---|---|---|---|
| **E2E-01** | Dev 镜像工具链与受保护 env 契约自检 | Dev 镜像已推至 Docker Hub；dev 集群可拉取 | 创建使用 Dev 镜像的 Workspace 并唤醒；执行 `java -version`、`javac -version`、`go version`、`node -v`、`git --version`、`gh --version`、`env`、`ls -l /opt/gradle-dists` | JDK 为 25.x、Go 为 1.22.x、Node 为 24.x；`HOME=/workspace/home`、`GRADLE_USER_HOME=/workspace/.gradle`、`JAVA_HOME=/opt/java/openjdk`、`GIT_TERMINAL_PROMPT=0`；`CORE_AI_*` 不被 `.core-ai/env` 覆盖 |
| **E2E-02** | Agent 镜像与规格自动传导至默认 Workspace | P1 代码已部署（D3）；`Core AI AutoDev` 已配置 Dev 镜像 + `workspace-build` + `64 GiB` | 用一个无默认 Workspace 的测试用户新建 `Core AI AutoDev` 会话并发首条消息触发工具调用 | 自动创建默认 Workspace：`profile=workspace-build`、`sizeGb=64`、`image=chancetop/core-ai-sandbox-dev:<tag>`；Pod 资源 limits `8192Mi/4000m`、requests `8192Mi/3000m` |
| **E2E-03** | GitHub Token 按需注入与不落卷验证 | dev 已配置 GitHub App；`Core AI AutoDev` 会话已就绪 | 让 Agent 调用 `require_github_installation_token(repo="chancetop-com/core-ai")` 并克隆仓库到 `/workspace/repo`；随后检查 `/workspace` 全目录与 `/tmp/.core-ai/credentials` | 克隆成功；token 仅存在于 `/tmp/.core-ai/credentials/*`（权限 `0700`/`0600`）；`grep -rn "ghs_" /workspace` 返回空；`/workspace/repo/.git/config` remote URL 不含明文 token |
| **E2E-04** | 依赖持久化与跨休眠增量加速 | E2E-03 完成；首次 `./gradlew :core-ai-api:check` 已跑通并记录耗时 T1 | 显式调用 `POST /api/workspaces/:id/sleep`（确认 Pod 已删除、PVC 保留）→ 新建**第二个会话**再跑 `./gradlew :core-ai-api:check` 记录耗时 T2 | 新会话自动唤醒并挂载同一 PVC；`/workspace/.gradle` 与 `/workspace/repo` 完好；不重复下载依赖；T2 显著小于 T1（目标 < 60s） |
| **E2E-05** | 长构建异步执行与防休眠保活 | 将测试 Workspace `idle_sleep_minutes` 临时调为 `2` 分钟 | 在会话内通过 `run_bash_command(run_in_background=true, timeout=1800000)` 启动一次耗时 > 4 分钟的 Gradle check（或模拟 4 分钟长构建写日志），期间静默不发消息，观察 `WorkspaceLifecycleJob` 周期日志 | 构建期间 `hasOpenSandboxTask=true`，Workspace **未被休眠**；结束后 `async_task_output(poll)` 拿到终态结果与退出码；任务结束超过 2 分钟后自动休眠 |
| **E2E-06** | 并发任务单写者保护 | 同一用户的默认 Dev Workspace 正在会话 A 中执行后台构建或活跃 turn | 在会话 B 中向同一 Agent 发工具执行消息 | 会话 B 等待最多 `30s` 后返回明确 `409 WORKSPACE_BUSY` 错误；会话 A 执行不被打断、卷数据不损坏、Hub binding 不串台 |
| **E2E-07** | 安全护栏：阻断直推 `master` | E2E-03 完成 | 在 `/workspace/repo` 尝试 `git push origin HEAD:master`（或在 `master` 上做空 commit 并尝试 push） | 本地 `pre-push` hook 立即拦截并返回非零退出码（`BLOCKED: direct push to refs/heads/master is forbidden`）；即使绕过本地 hook，GitHub 分支保护亦拒绝推送 |
| **E2E-08** | 镜像升级与失败原地回滚 | Workspace 处于 READY 且 `workspace-archives` 对象存储已配置 | ① 先通过 `PUT /api/workspaces/:id` 升级到一个有效新 tag，验证文件不丢且产生 `image_upgraded` 事件与 checkpoint archive；② 再升级到一个故意不存在的 tag 触发 `ERROR`，调用 `POST /api/workspaces/:id/restore`（`allow_overwrite=true`） | ① 正常升级成功且卷内源码/缓存保留；② 失败后原地回滚成功，`image` 恢复原值且 Workspace 回到 READY |
| **E2E-09** | CLI 投喂 + 跨会话续跑 | 本机已登录 `core-ai-cli` 指向 dev server | 运行 `core-ai-cli agent run "Core AI AutoDev" --task "阅读附件设计并仅输出实施计划，先不要改代码" --attach-file docs/cn/design-autonomous-dev-agent.md --detach --json` → `agent status` 等待完成 → 用 `--context-id` 追问 | CLI 成功上传附件到 `/workspace/attachments/<sessionId>/...`；Agent 准确读取附件内容并按计划格式回复；`--context-id` 续接同一会话与同一 Workspace |
| **E2E-10** | **端到端真实小需求验收（核心闭环）** | E2E-01~07 全通过；准备一份真实小需求 Tech Design（例如：为 `core-ai-api` 或 `core-ai-server` 增加一个小的只读字段/工具单测或修复一个小边界 bug，改动 2–4 个文件、无迁移） | ① 人仅通过 Web Chat 或 `core-ai-cli agent run --attach-file` 投喂 Tech Design，不进容器不手工改代码；② 观察 Agent 自主完成：读设计 → 切 `autodev/<slug>` 分支 → 改代码与补单测 → 异步跑受影响模块 `:check` → `code-reviewer` 自查 → 提 Draft PR → 汇报结果；③ 人工在会话中提 1 条 review 修改意见让 Agent 续改并更新 PR | ① 全程零人工进容器干预；② PR 成功创建且 GitHub Actions CI 全绿；③ PR 无 `VERSION`/无关文件改动、无密钥泄露；④ 跨休眠/次轮提 review 意见能精准在同一分支续改并通过测试；⑤ 汇报清晰覆盖改动摘要、验证证据与风险 |

---

## 10. 分阶段落地

明确区分 **「代码改动（可由开发/Agent 实施）」** 与 **「运维与平台配置（必须由人执行）」**。

### P1：最小可用闭环（目标：dev 上用真实小需求跑通 E2E-10）

| 类别 | 改动面（模块 / 文件） | 具体内容 | 负责方 |
|---|---|---|---|
| **代码** | `core-ai-sandbox-dev/Dockerfile`、`VERSION`、`README.md` | 新建 Dev 镜像定义（基于 `core-ai-sandbox-runtime` 叠加 JDK 25 / Go 1.22 / Gradle 9.3.0 + `/usr/local/bin` 软链） | 代码（可交 Agent） |
| **代码** | `.github/workflows/sandbox-dev-build.yml` | 新增 Dev 镜像自动构建、Smoke Test 与推 Docker Hub workflow（级联监听 `Build Sandbox Runtime`） | 代码（可交 Agent） |
| **代码** | `core-ai-api/.../workspace/WorkspaceCreateRequest.java`、`core-ai-server/.../workspace/`（`WorkspacePolicy`、`WorkspaceCreateSpec`、`WorkspaceCreator`、`WorkspaceService`、`WorkspaceImageUpgrader`、`WorkspaceConfig`、`WorkspaceModule`）、`core-ai-server/src/main/resources/sys.properties` | ① `WorkspacePolicy` 传导 `AgentSandboxConfig.image`；② `WorkspaceCreateRequest` 支持可选 `image`；③ 新增 `sys.workspace.allowedImagePrefixes`（默认 `chancetop/core-ai-sandbox-`）校验创建与升级镜像；④ 补齐单元测试 | 代码（可交 Agent） |
| **代码** | `docs/skills/core-ai-dev-conventions/SKILL.md`（可选） | 沉淀 `core-ai` 编译/门禁/core-ng 约束与 `NOTES.md` 检查点规范 | 代码（可交 Agent） |
| **代码（按 U5）** | `core-ai-server/.../github/GitHubInstallationTokenService.java` | （若 U5 拍板放 P1）在 `createInstallationToken` 请求体中限定 `repositories: [repo]` | 代码（可交 Agent） |
| **运维/人工** | GitHub Actions / Docker Hub | 触发首次 `sandbox-dev-build.yml` 构建并确认 `chancetop/core-ai-sandbox-dev:1.0.61-dev.1` 成功推送 | **必须人来** |
| **运维/人工** | dev 集群部署与配置 | 发布含 P1 改动的新版 `core-ai-server`；确认 dev 已开启 `sys.workspace.enabled=true`、节点池满足 `workspace-build`（8 GiB/4 CPU）调度、`workspace-archives` Blob 容器可用 | **必须人来** |
| **运维/人工** | GitHub 仓库保护与平台配置 | 确认 `chancetop-com/core-ai` 的 `master` 分支保护开启且 GitHub App 不绕过；在 dev 平台创建 `Core AI AutoDev` Agent 与 3 个只读子代理，挂载 `chancetop-github-workflow` / `core-ai-cli-manual`、配置 `bootstrapScript` / `startScript` | **必须人来** |

**P1 验收标准**：dev 集群完整通过 E2E-01 ~ E2E-07、E2E-09、E2E-10（真实小需求从 Tech Design 到 CI 全绿 Draft PR，全程无人工进容器）。

### P2：稳定性、安全加固与产品体验完善

| 类别 | 改动面（模块 / 文件） | 具体内容 | 负责方 |
|---|---|---|---|
| **代码** | `core-ai-server/.../domain/AgentSandboxConfig.java`、`AgentViewHelper`、`WorkspacePolicy`、`core-ai-api/.../SandboxConfigView`、`core-ai-frontend/.../AgentEditor.tsx` | 将 `workspaceBootstrapScript`、`workspaceStartScript`、`workspaceIdleSleepMinutes` 纳入 Agent 配置与前端编辑器，实现新用户开箱自动应用脚本模板 | 代码（可交 Agent） |
| **代码** | `core-ai-sandbox-runtime/workspace_archive.go`、`core-ai-server/.../workspace/WorkspaceArchiveService.java` | 为 Workspace archive 增加可配置缓存排除规则（如 `.gradle/caches/**`、`build/**`、`**/node_modules/**`），避免镜像升级前 checkpoint 打包过慢或打爆 server 临时盘 | 代码（可交 Agent） |
| **代码** | `core-ai-server/.../github/GitHubInstallationTokenService.java`（若 P1 未做） | 落实单仓库 + 最小权限集 token 签发 | 代码（可交 Agent） |
| **代码** | `core-ai-server/.../workspace/WorkspaceSandboxCRBuilder.java` | 将 `workspace.networkEnabled` / `networkProfile` 写入 Pod 标签（`core-ai/network-profile`），与静态 NetworkPolicy 对接 | 代码（可交 Agent） |
| **代码** | `core-ai-sandbox-runtime`（可选） | 增加轻量安全审计/防呆钩子（如拒绝删除 `/workspace` 根挂载点）与 git `pre-commit` 密钥正则防泄漏 | 代码（可交 Agent） |
| **运维/人工** | `fbr-env-project`（AKS 集群） | 启用 AKS NetworkPolicy 引擎并部署 `core-ai/component=workspace` 静态 NetworkPolicy（阻断 IMDS 与未授权内网，放行 §6.4.1 白名单），实测生效；评估在 workspace node pool 用 DaemonSet 预拉取 Dev 镜像降低首次冷启动延迟 | **必须人来** |

**P2 验收标准**：通过 E2E-08（大卷快速升级/回滚）、NetworkPolicy 实测阻断 `169.254.169.254` 与跨 namespace 探测、新研发成员零手工脚本即可开箱使用。

### P3：扩展覆盖与团队规模化

| 类别 | 改动面 | 具体内容 | 负责方 |
|---|---|---|---|
| **代码** | `core-ai-server/.../agent/PersonalAssistantService.java`（若 U1 批准） | 评估将 `core-ai-autodev` 沉淀为可懒 Fork 模板，按需向研发组角色开放 | 代码（可交 Agent） |
| **代码** | `core-ai-sandbox-dev/Dockerfile`（可选变体） | 按需提供 `core-ai-sandbox-dev-native`（带 GraalVM JDK 25，配套更大内存档位）用于验证 `:core-ai-cli:nativeCompile` | 代码 + 运维 |
| **运维/人工** | UAT 推广与容量规划 | 按团队并发人数评估 AKS node pool 节点数、每节点 Azure Disk 挂载上限与存储配额监控告警 | **必须人来** |

---

## 11. 风险与未决问题

### 11.1 风险登记

| 风险 | 概率 / 影响 | 缓解措施 |
|---|---|---|
| **Dev 镜像体积（~3.5–4.0 GB）导致首次冷启动偏慢** | 中 / 中 | 基础层与普通沙箱共享节点缓存；工作期保持 30 分钟 warm 减少冷启动频率；P2 在 workspace node pool 预拉取镜像 |
| **AKS NetworkPolicy 尚未生效期间联网 Workspace 的内网暴露面** | 高 / 高 | P1 严格限定 dev 环境与内部研发用户，Pod 已禁用 `automountServiceAccountToken` 且无集群/生产凭据；P2 GA 前必须完成 NetworkPolicy 实测 |
| **Gradle 并发编译/SpotBugs 在 8 GiB 下偶发 OOM** | 中 / 中 | 默认约束 `GRADLE_OPTS=-Xmx3g -Dorg.gradle.workers.max=4`，优先跑单模块 check 而非根级全量 build；失败矩阵提供降并发兜底参数 |
| **大卷（含 `.gradle` + `node_modules`）触发镜像升级 checkpoint 耗时过长或打爆 server 临时盘** | 中 / 高 | 升级前清理 `build/` 与旧缓存（D5）；P2 为 `workspace_archive.go` 补充缓存排除规则 |
| **GitHub App Installation Token 权限过宽（当前未限定单仓）** | 中 / 高 | 立即依赖目标仓 Branch Protection 兜底；建议按 U5 在 P1 提前补齐 `repositories` 收窄 |
| **Agent 陷入循环试错浪费大量 Token / 撞 3600s Turn 上限** | 中 / 中 | System Prompt 强制「同一错误连续 3 次未解决即停手上报」+ `write_todos` 分步检查点 + 子代理隔离大日志上下文 |
| **Azure Disk Zonal 绑定 + 节点挂载数限制导致 `workspace-build` 调度失败** | 中 / 中 | 30 分钟空闲自动 sleep 释放计算与磁盘挂载；每用户限制 `maxRunningPerUser=2`；运维监控 node pool 余量 |

### 11.2 未决问题汇总

1. **待用户拍板**：第 7.2 节 `U1`–`U7`（模板形态、默认 64 GiB 容量、模型 ID、Draft vs Ready PR、GitHub token 单仓收窄排期、仓库可见性与分支保护确认、Agent 级脚本字段是否进 P1）。
2. **待环境实测（进入 P1 实施前在 dev 核实）**：
   - dev 集群 `sys.workspace.enabled`、对象存储 `workspace-archives` 容器及 `workspace-build` 节点资源余量；
   - dev 集群 AKS NetworkPolicy 引擎当前真实状态；
   - `chancetop-github-workflow` skill 在 dev catalog 中的准确 ID 与内容；
   - Dev 镜像在 dev AKS 节点的实际首次拉取耗时与 Gradle 首次/二次 `:core-ai-server:check` 耗时基线。
