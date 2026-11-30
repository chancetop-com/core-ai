# Core AI AutoDev Agent Bundle

本目录存放 `core-ai` 自主开发 Agent（**Core AI AutoDev**）及其三个只读/诊断子代理的可移植定义、Dev Workspace 初始化脚本，以及一键创建/更新脚本。

对应技术设计文档：[docs/cn/design-autonomous-dev-agent.md](../../cn/design-autonomous-dev-agent.md)。

---

## 目录清单

| 文件 | 用途 |
|---|---|
| `code-explorer.json` | 只读代码探索子代理（`core-ai-agent-export/v1`） |
| `code-reviewer.json` | 独立只读审查子代理（`core-ai-agent-export/v1`） |
| `test-runner.json` | 构建/单测/静态检查诊断子代理（`core-ai-agent-export/v1`） |
| `autodev.json` | 主 Agent `Core AI AutoDev`（含完整 `sandbox_config`、`skills`、`subagents`） |
| `bootstrap.sh` | Workspace 首次 Provision 脚本（逐字内联在 `autodev.json` 的 `sandbox_config.workspace_bootstrap_script`） |
| `start.sh` | Workspace 每次 Wake 脚本（逐字内联在 `autodev.json` 的 `sandbox_config.workspace_start_script`） |
| `create-autodev.ps1` | 幂等创建并发布 4 个 Agent 的脚本（适用于 2.0.423 等尚未支持 import `sandbox_config` 的部署） |

---

## Agent 职责、模型与权限边界

| Agent | 定位 | 默认模型 / Thinking | 挂载工具（经源码核实） | 写入与安全边界 |
|---|---|---|---|---|
| `Core AI AutoDev` | 主开发 Agent（`enable_memory=true`） | `gpt-6-luna` / `high` | `builtin:builtin-all`（不含 `self-harness`） | **唯一源码与 git 写者**；禁止直推 `master`/`main`、禁止改 `VERSION` / 执行 Flyway / 改 `fbr-env-project` / 落盘密钥；默认提 Draft PR |
| `code-explorer` | 只读探索子代理（`enable_memory=false`） | `gpt-5-mini` / `medium` | `builtin:builtin-file-read-only`（`read_file`、`glob_file`、`grep_file`） | **严格只读**，无文件写入工具、无 bash 工具 |
| `code-reviewer` | 独立审查子代理（`enable_memory=false`） | `deepseek-v4-pro` / `high` | `builtin:builtin-file-read-only` + `builtin:builtin-bash` | 无 `write_file`/`edit_file` 工具；`run_bash_command` 仅限只读 `git diff`/`status`/`log`；与主 Agent 异构模型交叉审视 |
| `test-runner` | 验证诊断子代理（`enable_memory=false`） | `deepseek-v4-flash` / `low` | `builtin:builtin-file-read-only` + `builtin:builtin-bash` + `builtin:builtin-all:async_task_output` | 无 `write_file`/`edit_file` 工具；仅允许写 `/workspace/.core-ai/logs/` 日志，严禁改源码或 git 状态 |

> 子代理不单独配置 `sandbox_config`：运行时通过 `TaskTool` 自动继承主会话绑定的持久化 Dev Workspace。

---

## 部署方式一：当前环境立即可用（`create-autodev.ps1`）

当目标 server 尚未部署「`POST /api/agents/import` 恢复 `sandbox_config`」（例如 dev 2.0.423）时，使用 `create-autodev.ps1` 通过公开 `POST /api/agents` / `PUT /api/agents/:id` / `POST /api/agents/:id/publish` 幂等建好并发布 4 个 Agent：

```powershell
# 1. 本地校验 JSON 与 bootstrap.sh / start.sh 逐字一致，不发任何请求
./docs/agents/autodev/create-autodev.ps1 -DryRun

# 2. 通过环境变量注入地址与 API Key（不要把密钥写入任何文件）
$env:CORE_AI_BASE_URL = "https://<your-core-ai-host>"
$env:CORE_AI_API_KEY  = "<your-api-key>"

# 3. 幂等创建或更新并按顺序发布（先 3 个子代理，再主 Agent）
./docs/agents/autodev/create-autodev.ps1
```

可选覆盖参数：
- `-WorkspaceSizeGb 48`（或 `64`）：当环境配额已扩容时覆盖默认 `32 GiB`；
- `-MainModel "gpt-5.6-luna"`：临时覆盖主 Agent 模型；
- `-SkipSkills`：当目标环境尚未安装 `Stephen/chancetop-github-workflow` 时跳过 skill 挂载。

---

## 部署方式二：通过 Import API 迁移到新环境（推荐，需含交付 A 的 server 版本）

`Core AI AutoDev` 发布前要求三个子代理已处于 `PUBLISHED` 状态（`AgentDependencyPrecheck`）。**必须严格按以下顺序导入并发布**：

1. 导入并发布 `code-explorer.json`
2. 导入并发布 `code-reviewer.json`
3. 导入并发布 `test-runner.json`
4. 导入并发布 `autodev.json`（导入器会按名称自动解析当前用户名下的三个子代理，并按 `qualified_name` 解析 `Stephen/chancetop-github-workflow`）

以 `curl` 为例（先设置 `CORE_AI_BASE_URL` 与 `CORE_AI_API_KEY`）：

```bash
for file in code-explorer.json code-reviewer.json test-runner.json autodev.json; do
  payload=$(jq -Rs '{content: ., preview: false}' "docs/agents/autodev/${file}")
  resp=$(curl -sS -X POST "${CORE_AI_BASE_URL}/api/agents/import" \
    -H "Authorization: Bearer ${CORE_AI_API_KEY}" \
    -H "Content-Type: application/json" \
    -d "${payload}")
  agent_id=$(echo "${resp}" | jq -r '.agent.id')
  echo "Imported ${file} -> id=${agent_id}, unresolved=$(echo "${resp}" | jq -c '.unresolved_references')"
  curl -sS -X POST "${CORE_AI_BASE_URL}/api/agents/${agent_id}/publish" \
    -H "Authorization: Bearer ${CORE_AI_API_KEY}" > /dev/null
  echo "Published ${agent_id}"
done
```

> 若先想预览而不落库，可将 `"preview": true` 传给 `POST /api/agents/import`，返回中的 `config.sandbox_config` 会完整展示将要写入的镜像、规格与脚本。

---

## 如何修改模型

1. 查看目标环境可用 chat 模型列表：`GET /api/gateway/models/available`。
2. 当前 dev 已核实可用模型：`gpt-6-luna`、`gpt-5.6-luna`、`gpt-5.2`、`gpt-5-mini`、`deepseek-v4-pro`、`deepseek-v4-flash`、`deepseek-flash`、`deepseek-v4-flash-vision-exp`、`deepseek-v4.1-flash-expires-on-0910`（避免绑定带过期日期的临时模型）。
3. 改模型有三种方式：
   - **Web UI**：在 Agent 编辑器修改 `model` / `thinking_effort` → 保存 → 点击 Publish；
   - **脚本覆盖**：执行 `./create-autodev.ps1 -MainModel "gpt-5.6-luna"`；
   - **仓库受控变更**：直接修改对应 JSON 文件的 `"model"` 字段后重新运行脚本或导入。

---

## 如何在 Server 上重新导出并同步回仓库

当在 dev Web UI 中迭代过 Prompt、模型或脚本后，可将线上定义导回仓库保持单一事实源：

```bash
curl -sS "${CORE_AI_BASE_URL}/api/agents/<agent-id>/export" \
  -H "Authorization: Bearer ${CORE_AI_API_KEY}" \
  | jq 'del(.exported_at)' > docs/agents/autodev/autodev.json
```

导出后若修改了 `sandbox_config.workspace_bootstrap_script` 或 `workspace_start_script`，**必须同步更新同目录下的 `bootstrap.sh` / `start.sh`**，并运行 `./create-autodev.ps1 -DryRun` 校验逐字一致（LF 换行）。

---

## 关键决策与配额说明

### 1. 模板形态（U1）
- **决策**：采用「产品内创建 + 仓库托管可导入导出 JSON Bundle」，暂不写入服务端内建可 Fork 系统模板。
- **理由**：试点期 Prompt 与工具配置迭代频繁，走 JSON Bundle 零发版更新；个人私有 Agent 天然支持 `enable_memory=true` 而不跨用户串扰，且不对非研发用户暴露。

### 2. 卷容量与配额（U2）
- **dev 当前配额事实**：`maxTotalGbPerUser=96`、`maxWorkspacesPerUser=3`、`maxRunningPerUser=2`；当前用户已有 2 个 `32 GiB` Workspace（已占 `64 GiB`，剩余仅 `32 GiB` 与 `1` 个名额）。
- **决策**：`autodev.json` 默认配置 **`workspace_size_gb: 32`**，确保在现有 dev 配额下**无需删旧卷、无需先改集群配置即可直接建卷运行**。
- **空间评估与扩容建议**：
  - 按单模块验证（不跑根级 `./gradlew build`）与 `start.sh` 自动清理超 7 天日志估算，常态占用约 `10–14 GiB`（repo 1 GiB + Gradle 缓存 4 GiB + 单模块 build 1–2 GiB + frontend/desktop `node_modules` 2.5 GiB + Go 缓存 0.5 GiB），峰值 `18–22 GiB`，`32 GiB` 可稳定跑通 P1/P2 日常开发任务。
  - 若后续需要同时在卷内长期保留全量多模块编译产物与多套分支缓存，建议运维将 dev `sys.workspace.maxTotalGbPerUser` 调高至 **`128`（或 `160`）GiB**，再通过 `-WorkspaceSizeGb 48` 或 `64` 将 AutoDev 升级到 `48–64 GiB`。

### 3. 模型分配（U3）
- 主 Agent `Core AI AutoDev`：`gpt-6-luna` + `thinking_effort=high`（最强架构理解与多文件代码编辑）；
- `code-reviewer`：`deepseek-v4-pro` + `thinking_effort=high`（与主 Agent 异构模型，消除同源审查盲点）；
- `code-explorer`：`gpt-5-mini` + `thinking_effort=medium`（高频只读工具调用稳定、延迟与成本低）；
- `test-runner`：`deepseek-v4-flash` + `thinking_effort=low`（长构建日志摘要吞吐快、成本低）。

### 4. 默认 PR 状态（U4）
- **决策**：默认创建 **Draft PR**（`gh pr create --draft`），仅当用户明确指示「直接提 Ready PR」时才提非 Draft PR。Draft PR 照常触发 GitHub Actions CI，同时避免半成品过早打扰团队 Reviewer。

### 5. Hub Skill 现状与约定落点
- 当前 Hub 仅存在 `Stephen/chancetop-github-workflow`（`69fef306c3f86b2df70917ad`），**不存在** `core-ai-cli-manual` 与 `core-ai-dev-conventions` 的 Hub 版本。
- **决策**：`autodev.json` 仅挂载真实存在的 `Stephen/chancetop-github-workflow`，不引用不存在的 skill 名（避免导入产生 `unresolved_references` 告警和静默缺能力）；将 `core-ai` 各模块 CI 门禁命令、core-ng 强约束、长任务异步日志与 `NOTES.md` 检查点规范由 `bootstrap.sh` 幂等写入 `/workspace/AGENTS.md`，并在主 Prompt 中指引按需读取 `/workspace/repo/AGENTS.md` 与 `/workspace/repo/docs/skills/core-ai-cli-manual/SKILL.md`。
- **注意**：该 skill 的 `user_id` 是 `stephenzeng@chancetop.com`，属于个人上传的 Domain skill；其他用户导入本模板时 `skill_ids` 可能解析不到，需要在目标环境按 `qualified_name` 重新解析或先共享该 skill。

### 6. 调度容量前提（2026-11-30 更新）

**已解除阻塞：CPU request 与 limit 拆分。** `WorkspaceProfile` 现在把 CPU 请求与上限分开（`SMALL 1000m/500m`、`DEFAULT 2000m/1000m`、`BUILD 4000m/3000m`，内存仍 `requests == limits` 以保证不被 OOM Kill），因此 `workspace-build` 可以直接落在 dev 的 3860m 节点上，**不再需要**牺牲规格降到 `workspace-small`。

历史背景（2026-11-29 实测，改动前）：`workspace-build` 曾请求 `4000m / 8192Mi` 的 Guaranteed 资源，而 dev 没有任何节点 allocatable ≥ 4 核（最大 `3860m`），cluster-autoscaler 报 `NotTriggerScaleUp: Insufficient cpu`；当时只能临时降到 `workspace-small`（2 GiB，Gradle 极易 OOM）。同一时期还确认：aiapp 池从 5 节点扩到 6 节点**无法**解决该问题——瓶颈是单节点 allocatable 上限，不是集群总容量。

判断方法（仍适用）：`kubectl get pod ws-<id>-1` 看到 `FailedScheduling ... Insufficient cpu`，就是容量问题而不是 workspace 代码问题。
