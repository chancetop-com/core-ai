# Core AI Skill Namespace 转移与共享维护能力 — Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | **Draft v0.2**（已按 2026-12-16 补充需求修订；待用户确认 §8 决策台账后进入实施） |
| 文档版本 | v0.2 |
| 创建日期 | 2026-12-16 |
| 作者 | core-ai |
| 关联设计 | [design-skill-lifecycle-optimization.md](./design-skill-lifecycle-optimization.md)、[design-skill-publish-quality-gate.md](./design-skill-publish-quality-gate.md)、[design-agent-reference-health.md](./design-agent-reference-health.md)、[design-knowledge-base.md](./design-knowledge-base.md) |
| 交付边界 | 本阶段仅输出技术设计文档，不修改源码、测试、配置、迁移脚本或版本号 |

---

## 1. 原始需求、需求拆解与目标

### 1.1 用户原始需求（原文保留）

> 现在的agent在导入导出的时候 skill会带上namespace校验，所以如果一个agent绑定了多个skill，而这些skill又是不同的人维护，导入agent的人去帮忙导入skill就会有一个问题agent无法导入，所以我希望引入一个skill的namespace转移的概念，可以把一个成熟的skill转移到某一个namespace下

### 1.2 补充需求（2026-12-16，原文保留）

> 需要用户可以新建一个namespace 然后所有用户可以把自己的skill转入这个namespace 并且他自己的版本要进入这个namespace 用户own自己手动转进去 相当于一个发布的过程，那么后续相当于所有人都可以手动维护这个skill，但是我们必须补全更新人

> 就是我们要有字段来登记这个 不然无法追踪谁改了

### 1.3 需求拆解

结合原始需求与补充需求，目标能力可以拆成三个相互耦合的部分：

1. **共享 Namespace 的创建与发布（直接需求）**
   - 任意具备 `skill.manage` 的用户可以新建一个共享 namespace（记录创建人、描述等）。
   - 任意用户都可以**手动把自己拥有的 Skill 转入**一个已创建的共享 namespace；相当于一次“发布”动作，不需要管理员逐次审批。
   - 转移采用原地转移：保持 `skill.id` 不变，把该用户自己的当前版本（内容、资源、digest、版本号等）完整带入目标 namespace，新的规范名为 `targetNamespace/name`。
   - 进入共享 namespace 后，所有具备 `skill.manage` 的用户都可以手动维护（编辑）该 Skill。
2. **跨维护者 Agent 导入闭环（原始痛点）**
   - 一个 Agent 绑定多名作者维护的多个 Skill（例如 `alice/skill-a` 与 `bob/skill-b`）。
   - 当这些 Skill 被各自 owner 发布到共享 namespace（例如 `platform/skill-a`、`platform/skill-b`）后，Agent 导出/导入使用新的 `qualifiedName` 即可精确解析，不再因“代传者 namespace 不同”而丢失绑定。
   - 对于历史导出文件中的旧 `qualifiedName`，通过别名重定向继续兼容。
3. **更新人可追踪（治理要求）**
   - 当前 `SkillDefinition` 只有 `userId`（创建/归属人）与 `updatedAt`，**没有记录最后更新人**；一旦所有人都可以手动维护 Skill，就无法追踪是谁改了内容。
   - 因此必须新增持久化字段 `updatedBy`，并在上传、编辑、仓库同步、转移、层级调整、预置播种等所有写路径中补齐；API 与前端展示“Updated by”。

### 1.4 目标与非目标

**目标（Goals）：**

1. 建立轻量的共享 Namespace 注册表 `app.skill_namespaces`，支持用户自助创建与查询。
2. 提供 owner 发起的原地 Namespace 转移：保持 `skill.id` 不变，保留当前版本内容与资源，修改 `namespace` / `qualifiedName` 并递增 `revision`。
3. 转移后允许所有具备 `skill.manage` 权限的用户编辑维护，并通过 `SkillDefinition.updatedBy` 记录最后更新人。
4. 通过别名重定向兼容旧 `qualifiedName`（旧导出 Agent、旧 Hub URL、旧 CLI 标记）。
5. 补齐 `app.skills` 的 `qualifiedName` 唯一索引与发布路径的 namespace 不可变护栏，防止并发冲突与普通发布绕过转移流程。
6. 保持 `REPO`、`builtin`、质量豁免、遥测、受控检索等边界清晰。

**非目标（Non-Goals）：**

1. **P0 不建设完整组织/多租户权限中心**：不引入 namespace 成员表、namespace 角色、审批工作流或配额；命名空间创建者仅作审计记录，不因此获得对其他用户 Skill 的否决权。
2. **不支持修改 Skill 短名 `name`**：`name` 与 `SKILL.md` frontmatter 及目录名强绑定（`SkillNameIdentityRule.java:25-46`、`SkillPublishService.java:123-128`），本次只转移 `namespace`。
3. **P0 不提供完整逐次编辑历史表**：仅记录最后更新人 `updatedBy` 与 namespace 转移审计表；全量 revision 历史可作为 P1/P2 扩展。
4. **不改造 Agent 导出格式版本**：继续沿用 `core-ai-agent-export/v1`（`AgentPortService.java:33`）。
5. **不改变 Skill 共享读模型可见性策略**：`SkillHubAccessPolicy` 仍沿用当前 P0 pass-through 边界（`SkillHubAccessPolicy.java:14-18`）。

---

## 2. 现状核对与完整问题链路

> 本节区分**已核实源码事实**（附精确 `file:line`）与**本设计主张**（从 §3 起标注）。

### 2.1 痛点全链路还原（已核实源码事实）

```mermaid
flowchart LR
    A["源环境 Agent 绑定<br/>alice/skill-a (id=s1)<br/>bob/skill-b (id=s2)"]
    -->|"导出 AgentPortService.java:135-148<br/>AgentEditor.tsx:1019-1022"| B["Export Envelope<br/>skills: [{id:s1, qualified_name:alice/skill-a},<br/>{id:s2, qualified_name:bob/skill-b}]"]
    B -->|"目标环境由 charlie 代传 Skill<br/>SkillUploadController.java:38-41,70-73<br/>SkillPushCommand.java:16-22,49"| C["目标环境落地为<br/>charlie/skill-a (id=s10)<br/>charlie/skill-b (id=s11)"]
    C -->|"导入 Agent<br/>AgentPortService.java:161-193"| D["resolveSkill:<br/>1) findOrNull(s1) -> null<br/>2) findByQualifiedName(alice/skill-a) -> null"]
    D -->|"进入 unresolvedReferences 并丢弃绑定<br/>AgentPortService.java:169-172"| E["导入后 Agent 丢失跨人 Skill<br/>AgentList.tsx:191-210 告警跳过<br/>AgentEditor.tsx:975-982 预览告警"]
    E -.->|"本设计：owner 手动发布到共享 namespace<br/>+ 旧 qualifiedName 别名重定向"| F["导入恢复绑定<br/>AgentPortService.resolveSkill 命中新名或别名"]
```

补充说明（已核实）：

- Skill 上传时 namespace 强制取当前用户：`SkillUploadController.java:38-41`；CLI `skill push` 也只上传到当前账号 namespace：`SkillPushCommand.java:16-22,49`。
- Agent 导入不会因单个 Skill 缺失而整体失败，而是把缺失引用写入 `unresolvedReferences` 并丢弃该 Skill 绑定：`AgentPortService.java:161-193`；前端批量导入提示跳过：`AgentList.tsx:191-210`，编辑器预览告警：`AgentEditor.tsx:975-982`。
- 当前 `SkillDefinition` 没有任何 `updatedBy` 字段，`SkillPublishService.project` 只设置 `userId`（创建/归属人）与 `updatedAt`：`SkillDefinition.java:12-61`、`SkillPublishService.java:130-156`。因此现有系统无法追踪“谁最后修改了 Skill”。

### 2.2 现状源码核对清单（已核实源码事实）

| 领域 | 已核实源码事实 | 精确落点 | 对本设计的直接约束 |
|---|---|---|---|
| **Agent 导出** | 服务端导出将 `definition.skillIds` 投影为 `{id, qualifiedName, name}`；前端编辑器导出构造同类 `{id, qualified_name, name}` 结构。 | `core-ai-server/src/main/java/ai/core/server/agent/AgentPortService.java:135-148`<br>`core-ai-frontend/src/pages/agents/AgentEditor.tsx:1019-1022` | 跨环境导入依赖 `qualifiedName` 作为稳定锚点。 |
| **Agent 导入解析** | `resolveSkill` 先按 `ref.id` 查，未命中再按 `ref.qualifiedName` 查；解析失败不阻断整个 Agent 创建，而是写入 `unresolvedReferences` 并丢弃该 Skill 绑定。 | `core-ai-server/src/main/java/ai/core/server/agent/AgentPortService.java:161-193`<br>`core-ai-frontend/src/pages/agents/AgentList.tsx:191-210`<br>`core-ai-frontend/src/pages/agents/AgentEditor.tsx:975-982` | 目标环境存在精确匹配 `qualifiedName` 或别名解析到 Skill 即可无损恢复绑定。 |
| **Skill 上传与推流** | `SkillUploadController` 自动取 `user.name != null ? user.name : userId.split("@")[0]` 作为 `namespace`，表单仅读取 `skill_dir`，无目标 namespace 入口；CLI `skill push` 同样只传 `skill_dir`。 | `core-ai-server/src/main/java/ai/core/server/skill/SkillUploadController.java:38-41,70-73`<br>`core-ai-cli/src/main/java/ai/core/cli/hub/skill/SkillPushCommand.java:16-22,49` | 当前用户无法选择共享 namespace；必须新增 Namespace 注册表与转移入口。 |
| **Namespace 实体与系统保留** | `namespace` 当前仅为字符串字段，非一等实体；`User.name` 是 `@NotNull` 普通字段，`app.users` 表仅对 `email` 与 `api_key` 建唯一索引，**无 `name` 唯一约束**。`PresetSkillSeeder` 以固定 `id="skill-"+name`、`namespace="builtin"`、`userId="system"`、`tier=CORE` 播种预置技能；重启时若 `userId=="system"` 且摘要未改会覆写实体。`SkillTiers.resolve` 在 `tier==null` 时依赖 `builtin + system` 判定 `CORE`。 | `core-ai-server/src/main/java/ai/core/server/domain/User.java:15-16`<br>`core-ai-server-db-migration/src/main/resources/db/migration/V5__users.sql:16-19`<br>`core-ai-server/src/main/java/ai/core/server/skill/PresetSkillSeeder.java:68-106,108-115,128-133`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillTiers.java:25-35` | 需新增 `app.skill_namespaces` 注册表；`builtin` 必须禁止转出/转入；不能依赖 `user.name` 反查 owner。 |
| **Repo 来源 Skill** | `registerFromRepo` 从 URL 正则提取 owner 作为 `namespace`；`MarketplaceService.isInstalled` 和 `listRepoSkills` 以 `extractRepoOwner(repo.repoUrl)` 作为 `namespace` 查询；`registerFromRepo` 按 `namespace + "/" + name` 查重，而 `syncMatchedSkill` 沿用 `entity.namespace`；多根插件兄弟资源回查依赖同 `namespace` + 同 `repoUrl`。 | `core-ai-server/src/main/java/ai/core/server/skill/SkillService.java:110-114,338,364`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillRepoManager.java:114-120`<br>`core-ai-server/src/main/java/ai/core/server/skill/MarketplaceService.java:37-42,53-58`<br>`core-ai-server/src/main/java/ai/core/server/skill/ScopedSkillProvider.java:93-99` | P0 禁止转移 `REPO` 来源 Skill；否则破坏 Marketplace 安装态与多根插件解析。 |
| **发布写路径与身份校验** | `SkillPublishService.verifyImmutableIdentity` 仅校验 `name` 与 `directoryName` 不可变，**未校验 `namespace` 不可变**；`project()` 直接覆写 `entity.namespace`、`entity.qualifiedName`、`entity.userId`，并只设置 `entity.updatedAt`。 | `core-ai-server/src/main/java/ai/core/server/skill/SkillPublishService.java:92-111,123-156` | 需在 `verifyImmutableIdentity` 补齐 `namespace` 不可变；新增专用转移服务；`project()` 需写入 `updatedBy`。 |
| **更新人字段缺失（重要核查发现）** | `SkillDefinition` 没有 `updatedBy`；`SkillDefinitionView` 只有 `user_id`、`created_at`、`updated_at`，没有 `updated_by`；`SkillViewMapper.toView` 也不映射更新人。`SkillPublishRequest` 没有 actor 字段；`SkillService.updateOutcome`、`SkillPublishService.publishUpdate` 均未接收当前操作人；`SkillWebServiceImpl.update` 只把请求交给 service，没有传递 `AuthContext.userId(webContext)`。`SkillTierAdminService` 更新 tier 时只递增 revision，不记录操作人；`PresetSkillSeeder` 与 `SkillRepoSyncJob` 也没有更新人记录。 | `core-ai-server/src/main/java/ai/core/server/domain/SkillDefinition.java:12-61`<br>`core-ai-api/src/main/java/ai/core/api/server/skill/SkillDefinitionView.java:13-76`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillViewMapper.java:17-42`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillPublishRequest.java:17-42`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillService.java:258-263`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillPublishService.java:46-49`<br>`core-ai-server/src/main/java/ai/core/server/web/SkillWebServiceImpl.java:113-118`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillTierAdminService.java:82-91`<br>`core-ai-server/src/main/java/ai/core/server/skill/PresetSkillSeeder.java:86-115`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillRepoSyncJob.java:73` | 必须给实体、发布请求、所有写路径、视图与前端补齐 `updatedBy` / `updated_by`。 |
| **更新人先例（Agent）** | `AgentDefinition` 已有 `updatedBy`；`AgentDefinitionView` 已有 `updated_by`；`AgentViewHelper` 在构建视图时解析为用户名，且 `lastModifiedBy` 在 `updatedBy == null` 时回退 `userId`。 | `core-ai-server/src/main/java/ai/core/server/domain/AgentDefinition.java:99`<br>`core-ai-api/src/main/java/ai/core/api/server/agent/AgentDefinitionView.java:140-141`<br>`core-ai-server/src/main/java/ai/core/server/agent/AgentViewHelper.java:44,62-69` | Skill 侧可直接沿用“实体存 userId、视图展示解析后名称、空值回退 userId”的约定。 |
| **权限模型与编辑开放性** | `RoleRegistry` 默认 `user` 角色同时拥有 `skill.view` 与 `skill.manage`；`SkillWebServiceImpl.update/delete` 只有路由级 `@PermissionsRequired(SKILL_MANAGE)`，服务层无 owner 校验；`SkillService.updateOutcome` 不接收 caller，直接发布。平台内存在 `SkillQualityPolicyService.requireAdmin`（`role=admin && userType!=api`）与 `KnowledgeBaseService.transferOwner` 先例。 | `core-ai-server/src/main/java/ai/core/server/rbac/RoleRegistry.java:55`<br>`core-ai-server/src/main/java/ai/core/server/web/SkillWebServiceImpl.java:113-118,130-132`<br>`core-ai-server/src/main/java/ai/core/server/skill/quality/SkillQualityPolicyService.java:382-387`<br>`core-ai-server/src/main/java/ai/core/server/knowledge/KnowledgeBaseService.java:119-138,206-211` | “进入共享 namespace 后所有人都可维护”与现有 `skill.manage` 行为一致；转移动作需新增 owner 判定，不能仅靠路由权限。 |
| **存储结构与索引错配（重要核查发现）** | `app.skills` 为 `id TEXT PRIMARY KEY + data JSONB`，**无 `qualifiedName` 唯一约束**。`V9__skills.sql` 建索引使用了 snake_case 键名 `data ->> 'qualified_name'`、`source_type`、`updated_at`，而 `PgSkillStore` 经 `JsonUtil.toJson(SkillDefinition)` 实际以 **camelCase** 存写并查询 `data ->> 'qualifiedName'`、`sourceType`、`revision`。 | `core-ai-server-db-migration/src/main/resources/db/migration/V9__skills.sql:1-12`<br>`core-ai-server/src/main/java/ai/core/server/skill/PgSkillStore.java:49-53,117-120,146-149,180-186,194-199`<br>`core-ai-server/src/main/java/ai/core/server/domain/SkillDefinition.java:12-61` | 下一迁移必须补建 `(data ->> 'qualifiedName')` 唯一索引；`updatedBy` 也作为 JSONB 字段存储，无需新增表列。 |
| **对象存储与 Agent 绑定** | Agent 草稿与发布配置均存 `List<String> skillIds`；Agent 引用健康检查按 `skillId` 探测；对象存储路径为 `skills/{skillId}/resources/{sha256}`，不含 `namespace`。 | `core-ai-server/src/main/java/ai/core/server/domain/AgentDefinition.java:55`<br>`core-ai-server/src/main/java/ai/core/server/domain/AgentPublishedConfig.java:30`<br>`core-ai-server/src/main/java/ai/core/server/quality/PublishCandidateBuilder.java:33`<br>`core-ai-server/src/main/java/ai/core/server/agenthealth/AgentReferenceTracker.java:50-62`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillBlobStore.java:20-22,94-101` | 原地转移保持 `skill.id` 不变时，同环境 Agent 绑定、健康检查与对象存储零迁移成本。 |
| **活跃会话运行时（重要核查发现）** | 会话加载后缓存 `SkillMetadata`（含 `qualifiedName`）；执行 `use_skill` 与 `read_skill_resource` 时，服务端直接调用 `skillService.findByQualifiedName(...)`。 | `core-ai-server/src/main/java/ai/core/server/session/SessionSkillManager.java:191-201,306-315`<br>`core-ai-server/src/main/java/ai/core/server/skill/ServerSkillTool.java:90`<br>`core-ai-server/src/main/java/ai/core/server/skill/ScopedSkillProvider.java:71-76` | 会话存续期间发生转移会立即报 `NotFoundException`；P0 需改为优先按 `skillId` 查（别名兜底）。 |
| **Skill Hub 与受控检索** | Hub 以 `namespace/name` 寻址，经 `SkillCatalogService` 内存快照（30s 定时刷新 + 写路径 `invalidate()`）查 `id` 再读 store；`recordShow` 按 `qualifiedName` 累加；受控检索池对 `DOMAIN` 级技能按 `callerNamespace.equals(skill.namespace())` 过滤可见性；`SkillService.summaryCache` 本地 TTL 为 10s。 | `core-ai-server/src/main/java/ai/core/server/skillhub/SkillHubService.java:86-90,145-154,216-222`<br>`core-ai-server/src/main/java/ai/core/server/skillhub/SkillCatalogService.java:54-68,90-133`<br>`core-ai-server/src/main/java/ai/core/server/skillhub/SkillHubModule.java:21-30`<br>`core-ai-server/src/main/java/ai/core/server/skill/SkillService.java:33,48,65-72` | 转移后需立即 `invalidateCatalogCache()`；`recordShow` 改为按 `id`；`DOMAIN` 技能可见范围随 namespace 切换。 |
| **CLI 与 Desktop 本地托管** | 本地安装目录默认 `{ns}/{name}`，`.skill-hub.json` 同时存 `qualified_name` 与 `id`；`SkillInstallResolver` 已支持按 `id` 兜底定位本地目录，但 `SkillUpdater` 与 `SkillListCommand` 比对远程摘要时仅以 `qualifiedName` 为键。Desktop 经 `HubBridge` 复用同一套逻辑。 | `core-ai-cli/src/main/java/ai/core/cli/skill/ManagedSkillProvisioner.java:195-202`<br>`core-ai-cli/src/main/java/ai/core/cli/hub/skill/SkillHubMarker.java:25-33,69-80,111-125`<br>`core-ai-cli/src/main/java/ai/core/cli/hub/skill/SkillInstallResolver.java:37-49,96-101`<br>`core-ai-cli/src/main/java/ai/core/cli/hub/skill/SkillUpdater.java:50-77,87-98`<br>`core-ai-cli/src/main/java/ai/core/cli/hub/skill/SkillListCommand.java:51-64,94-110`<br>`core-ai-cli/src/main/java/ai/core/cli/appserver/HubBridge.java:62-83,288-306` | 服务端别名重定向可让旧 CLI `pull/show` 继续工作；P1 需按 `id` 匹配并刷新 marker。 |
| **质量门禁豁免（重要核查发现）** | `QualityExemptionAdminService` 类注释声称新条目按 subject id 固定，但实际仅 Agent 如此；**`addSkill` 实际写入 `skill.qualifiedName`**，`SkillQualityGate.evaluate` 仅用 `(candidate.qualifiedName(), candidate.name)` 匹配豁免，未使用 `skillId`。 | `core-ai-server/src/main/java/ai/core/server/quality/QualityExemptionAdminService.java:34-35,120,126-140,226-231`<br>`core-ai-server/src/main/java/ai/core/server/skill/quality/SkillQualityGate.java:87-90` | 转移后基于旧 `qualifiedName` 的豁免自动失效；推荐不自动继承并在响应中告警。 |
| **遥测与 Papercut** | `skill_runtime_stats` 主键为 `(skill_id, package_digest)`；`skill_papercuts` 按 `skill_id` 查询，`qualified_name` 为记录时快照；`recordBatch` 优先按 `skillId`、其次按 `qualifiedName` 解析技能。 | `core-ai-server-db-migration/src/main/resources/db/migration/V63__skill_telemetry_and_papercuts.sql:1-54`<br>`core-ai-server/src/main/java/ai/core/server/skill/telemetry/SkillTelemetryService.java:110-124,178-189,276-284`<br>`core-ai-server/src/main/java/ai/core/server/skill/telemetry/PgSkillTelemetryStore.java:99-130` | `skill.id` 不变则统计与工单天然连续；`recordBatch` 的 `qualifiedName` 回退接入别名解析。 |
| **Flyway 迁移版本** | 当前迁移目录最高版本为 `V75__agent_evaluation_from_runs.sql`（`V51`、`V64` 历史空缺，按 Flyway 规则不得回填）。 | `core-ai-server-db-migration/src/main/resources/db/migration/V75__agent_evaluation_from_runs.sql` | 下一可用迁移版本号为 **`V76`**。 |

---

## 3. 方案选型对比（设计主张）

> 以下对比与推荐属于**设计主张**，待 §8 决策台账确认。

| 维度 | 候选 A（最便宜）：放宽 Agent 导入解析（按裸 `name` 跨 ns 匹配 / 手动重绑） | 候选 B：复制到目标 Namespace（新 `skill.id`，原 Skill 保留） | **候选 C（推荐）：用户创建共享 Namespace + Owner 原地发布转移 + 更新人追踪** | 候选 D：仅管理员转移（上一版方案） |
|---|---|---|---|---|
| **核心思路** | 不改 Skill 归属；`AgentPortService.resolveSkill` 找不到 `qualifiedName` 时按 `name` 回退，或导入预览手动挑 Skill。 | 将 `A/x` 克隆出一份新实体 `B/x`（新 UUID、复制 blob），旧实体不动。 | 用户可创建共享 namespace；Skill owner 手动把自己的 Skill 原地转移到该 namespace，保持 `skill.id`；所有 `skill.manage` 用户可继续编辑，`updatedBy` 记录最后更新人；旧 `qualifiedName` 通过别名重定向。 | 仅平台管理员通过 `/api/admin/skills/:id/namespace` 把任意 Skill 转移到目标 namespace，不提供用户自助创建 namespace。 |
| **解决“跨人导入 Agent”痛点** | 部分解决（目标环境存在同名多份 Skill 时歧义或需人工重绑）。 | 可解决，但留下两份同名 Skill。 | **彻底解决**：owner 自行发布到共享 namespace，导出/导入使用一致的新 `qualifiedName`；旧导出文件走别名。 | 可解决，但每次都要找管理员，且无法创建团队 namespace。 |
| **解决“用户新建 namespace 并自助发布”诉求** | **无法解决**：没有 namespace 归属迁移。 | 可以发布副本，但原 Skill 与副本分裂。 | **完全满足**：自助创建 namespace、owner 手动转移、无需审批，符合“发布”心智。 | **无法满足**：用户不能创建 namespace，也不能自行转移。 |
| **同环境 Agent 绑定与遥测连续性** | 无影响。 | **断裂**：旧 Agent 仍指旧 `id`，遥测与 Papercut 分裂。 | **100% 无损保留**：`skill.id` 不变，Agent/Blob/Telemetry/Papercut/Health 零迁移。 | 无损，但流程受管理员瓶颈限制。 |
| **更新人追踪** | 无。 | 无。 | **补齐 `updatedBy`**：所有写路径记录最后更新人，API/UI 展示。 | 上一版未覆盖普通编辑的更新人字段。 |
| **工程成本与风险** | 极低（1-2 人天），但存在按裸名误绑错误 Skill 的隐患。 | 中（复制 blob、双份治理与冲突）。 | 中（`V76` 迁移 + Namespace 服务 + 转移服务 + `updatedBy` 全链路 + 前端，约 5-7 人天）。 | 中，但授权模型不符合最新需求。 |
| **选型结论** | **否决为主方案**（导入预览手动重绑可留作 P2 体验优化）。 | **否决**（违反单一事实来源，破坏遥测与 Hub 唯一性）。 | **采纳为主方案（P0）**。 | **否决**（被候选 C 取代；仅保留人类管理员兜底转移能力）。 |

---

## 4. 核心机制设计（设计主张）

### 4.1 Namespace 所有权模型与合法性规则

#### 4.1.1 Namespace 注册表（新增一等轻量实体）

当前 `namespace` 来源混杂为四类：① 用户个人空间（`user.name`，且 `app.users.name` 无唯一约束）；② 系统内置空间（`builtin`）；③ 外部仓库空间（Git repo owner）；④ 团队/共享空间（本需求核心）。

**设计主张：** 新增 `app.skill_namespaces` 注册表，只登记**用户显式创建的共享 namespace**。个人 `user.name` 与 repo owner 形成的隐式 namespace 不自动进入注册表，也不作为转移目标（避免他人向个人空间注入 Skill）。表结构见 §4.4.2。

- 任意具备 `skill.manage` 的用户都可以调用创建接口新建共享 namespace；默认 `user` 角色拥有 `skill.manage`（`RoleRegistry.java:55`）。
- 创建时记录 `created_by`（创建人）与 `created_at`；**创建者不拥有对 namespace 内 Skill 的排他控制权**，不设审批，其他用户也可以把自己的 Skill 发布进来（符合“所有用户可以把自己的 skill 转入这个 namespace”）。
- Namespace 名称全局唯一；P0 不支持重命名/删除（避免旧引用与审计记录失真），后续 P1 可增加“仅空 namespace 可由创建者/管理员删除”。

#### 4.1.2 名称校验与保留字

1. **格式规范（创建与转入共用）**
   - 先 `trim()`；禁止空串；
   - 长度 `2..64` 字符；
   - 正则建议：`^[a-z0-9][a-z0-9._-]{0,62}[a-z0-9]$`（小写字母、数字、连字符、下划线、点；严禁 `/`、空白、控制字符与 `..`，避免破坏 `qualifiedName = namespace + "/" + name` 拆段、Hub URL 路由与本地目录 `{ns}/{name}` 路径穿越）。
   - 如需兼容历史大小写 `user.name`，仅作为“源 namespace 宽容”处理（允许历史不规范源 namespace 转出）；目标 namespace 仍按新规范校验。存量用户名分布需在 D4 确认。
2. **保留字（禁止创建与转入）**
   - `builtin`、`system`、`admin`、`marketplace`、`hub`、`api`、`default`（首版硬编码常量集合 `SkillNamespaces.RESERVED`）。
   - 任何普通用户或管理员都不得创建/转入 `builtin`，保持 `builtin/*` 仅由平台发版代码播种（`PresetSkillSeeder.java:86-106`）。
3. **创建冲突检查**
   - 名称已存在于 `app.skill_namespaces` → `409 SKILL_NAMESPACE_ALREADY_EXISTS`。
   - 名称与已有 Skill 的 `namespace` 相同（`app.skills` 中已存在该 namespace，包括个人上传与 repo owner 空间）→ `409 SKILL_NAMESPACE_IN_USE`，避免把隐式个人/repo namespace 与共享 namespace 混用。
   - 名称与任何现有用户的 `user.name`（忽略大小写）相同 → `409 SKILL_NAMESPACE_CONFLICT`，避免冒充个人命名空间；例如用户 `alice` 的 `alice` 空间不能被注册为开放共享空间。
   - 以上校验在服务层完成；并发创建由 `app.skill_namespaces.name` 主键兜底（`23505` 转为 `409`）。

#### 4.1.3 `namespace`、`userId`（创建/归属人）与 `updatedBy`（更新人）的职责分离

- `SkillDefinition.userId`：Skill 的创建/归属人，**转移时不改变**。原 owner 把自己的版本发布进共享 namespace 后，仍是该 Skill 的归属人；转移请求不提供 `target_owner_user_id`，避免“发布”流程夹带 owner 变更。管理员后续如需交接归属人，可作为独立 P1 能力。
- `SkillDefinition.updatedBy`：最后修改 Skill 的用户 ID；在转移时记录执行转移的 owner（或管理员），在后续编辑时记录实际编辑者。
- `SkillNamespace.createdBy`：共享 namespace 的创建人，仅作审计与展示，不参与 Skill 权限判定。

#### 4.1.4 `REPO` 与 `builtin` 来源 Skill 的处理规则

基于 §2.2 核实事实（`MarketplaceService` 依赖 `extractRepoOwner` 作为 namespace、`registerFromRepo` 按 `repoOwner/name` 查重、`ScopedSkillProvider` 按同 `namespace` + 同 `repoUrl` 解析多根插件兄弟资源）：

- **P0 禁止转移 `SkillSourceType.REPO` 技能**，返回 `400 Bad Request`（错误码 `SKILL_TRANSFER_UNSUPPORTED_SOURCE`）。
- `namespace == "builtin"` 或 `userId == "system"` 的系统预置技能禁止转出（`400 SKILL_TRANSFER_PROTECTED_BUILTIN`）。
- 若未来需要收编外部仓库技能，P2 增加显式“解绑收编为 `UPLOAD`”流程后再转移。

---

### 4.2 授权流程、权限码与审计

#### 4.2.1 谁可以创建 Namespace / 转移 / 维护

| 动作 | 路由权限 | 服务层校验 | 说明 |
|---|---|---|---|
| **创建共享 Namespace** | `skill.manage` | 名称格式、保留字、冲突检查；记录 `created_by` | 任意默认用户可创建；不需要管理员审批 |
| **查询 Namespace 列表** | `skill.view` | 无 | 供前端下拉与展示 |
| **转移自己的 Skill** | `skill.manage` | `skill.userId.equals(actorUserId)` 或人类平台管理员 | Owner 手动发布，无需目标 namespace 创建者审批 |
| **编辑共享 Namespace 内的 Skill** | `skill.manage` | 当前无 owner 限制（保持现有行为） | 所有具备 `skill.manage` 的用户均可手动维护；`updatedBy` 记录编辑者 |
| **删除/重命名 Namespace** | — | P0 不开放 | P1 再设计（仅空 namespace 可删） |

- “人类平台管理员”判定沿用 `SkillQualityPolicyService.requireAdmin` 口径：`user != null && "admin".equals(user.role) && !"api".equals(user.userType)`（`SkillQualityPolicyService.java:382-387`）。管理员兜底允许转移任意非保护 Skill，用于治理纠错；普通用户只能转移 `skill.userId` 等于自己的 Skill。
- 编辑路径无需新增 owner 校验：现有 `SkillWebServiceImpl.update` 仅要求 `skill.manage`（`SkillWebServiceImpl.java:113-118`），而默认 `user` 角色已拥有该权限（`RoleRegistry.java:55`），天然满足“进入共享 namespace 后所有人都可以手动维护”。本设计明确保留此开放语义，并通过 `updatedBy` 补足可追踪性。
- 目标 namespace 必须是 `app.skill_namespaces` 中已注册的共享 namespace；未注册的个人/repo namespace 返回 `400 SKILL_NAMESPACE_NOT_FOUND`。

#### 4.2.2 转移原因与审计事件

- **`reason` 字段**：可选（trim 后最长 500 字符），用于记录发布/转移背景；P0 不强制，避免增加自助发布摩擦。
- **双通道审计**：
  1. **结构化 ActionLog + SLF4J 日志**（对齐 `SkillTierAdminService.auditTierChange`，`SkillTierAdminService.java:127-139`）：
     - `audit_event = "skill_namespace_transfer"`
     - `audit_actor_user_id`
     - `audit_skill_id`
     - `audit_from_namespace`、`audit_to_namespace`
     - `audit_from_qualified_name`、`audit_to_qualified_name`
     - `audit_skill_owner_user_id`、`audit_updated_by`
     - `audit_revision`、`audit_digest`、`audit_reason`、`audit_alias_created`
  2. **PostgreSQL 不可变审计表 `app.skill_namespace_transfers`**（见 §4.4.2），支持按 Skill 追溯 namespace 迁移历史。

---

### 4.3 身份不变式、更新人字段与全引用面兼容

#### 4.3.1 核心不变式

- 原地转移仅更新 `namespace`、`qualifiedName`、`revision`、`updatedAt`、`updatedBy`；不修改 `id`、`name`、`directoryName`、`content`、`resources`、`digest`、`tier`、`userId`。
- 转移后新规范名为 `targetNamespace + "/" + name`，`revision = 原 revision + 1`。

#### 4.3.2 `updatedBy` 字段与所有写路径

**实体与视图**

- `SkillDefinition` 新增 `public String updatedBy;`（存用户 ID；旧数据可能为 null，读取时回退 `userId`，与 `AgentViewHelper.lastModifiedBy` 一致）。
- `SkillDefinitionView` 新增 `@Property(name = "updated_by") public String updatedBy;`（展示名，解析失败回退用户 ID），并补充 `@Property(name = "revision") public Integer revision;` 供前端传递乐观锁版本。
- `SkillViewMapper.toView` 增加 `UserStore` 参数（或新增 `SkillViewHelper`），把 `updatedBy` 解析为用户展示名；`SkillWebServiceImpl`、`SkillTierAdminService`、`SkillUploadController` 统一使用同一映射，避免手工构造视图遗漏 `updated_by`（`SkillUploadController.java:77-88` 当前手工拼装视图需改为复用 mapper）。

**写路径补齐清单**

| 写路径 | 当前代码落点 | `updatedBy` 取值 |
|---|---|---|
| 上传新 Skill / 上传覆盖 | `SkillService.uploadOutcome`（`SkillService.java:83-99`）→ `SkillPublishService.publish` | 当前上传用户 `userId`（`request.actorUserId = userId`） |
| 手动编辑 / 保存 | `SkillWebServiceImpl.update`（`SkillWebServiceImpl.java:113-118`）→ `SkillService.updateOutcome`（`SkillService.java:258-263`）→ `SkillPublishService.publishUpdate`（`SkillPublishService.java:46-49`） | `AuthContext.userId(webContext)`；需新增 `actorUserId` 参数贯穿三层 |
| 手动 Sync from Repo | `SkillWebServiceImpl.syncFromRepo`（`SkillWebServiceImpl.java:136-138`）→ `SkillService.syncFromRepo`（`SkillService.java:274-326`） | 调用者 `AuthContext.userId(webContext)` |
| 定时 Repo Sync | `SkillRepoSyncJob`（`SkillRepoSyncJob.java:73`）→ `SkillService.syncFromRepoIfChanged` | `"system"`（系统自动更新，明确非人为） |
| Repo 首次注册 | `SkillService.registerFromRepo`（`SkillService.java:110-152`） | 注册用户 `userId` |
| Namespace 转移 | 新增 `SkillNamespaceService.transfer` | 执行转移的 `actorUserId`（owner 或管理员） |
| Tier 管理员调整 | `SkillTierAdminService.updateTier`（`SkillTierAdminService.java:82-91`） | 管理员 `actorUserId`（该动作也修改 Skill 记录） |
| 预置 Skill 播种/升级 | `PresetSkillSeeder.newPresetEntity` / `updatedPresetEntity`（`PresetSkillSeeder.java:86-115`） | `"system"` |

- `SkillPublishRequest` 新增 `public String actorUserId;`；`SkillPublishService.project` 中设置 `entity.updatedBy = request.actorUserId != null ? request.actorUserId : request.userId;`（`SkillPublishService.java:130-156`）。
- `SkillService.updateOutcome` / `SkillPublishService.publishUpdate` 增加 `actorUserId` 参数；保留旧重载时默认取 `entity.userId` 作为兜底，避免其他内部调用编译中断，但 Web 入口必须传真实操作者。
- 既有 Skill 数据通过 `V76` 回填 `updatedBy = userId`（见 §4.4.2）；即使回填失败/遗漏，读取时仍回退 `userId`。

#### 4.3.3 旧 `qualifiedName` 别名/重定向机制（对应决策 D6）

为避免转移瞬间打断历史 Agent 导出包、旧 Hub 链接和旧 CLI 缓存，引入扁平别名表 `app.skill_qualified_name_aliases`：

- **扁平直连结构**：每条记录直接存储 `qualified_name (PK) -> skill_id`，而非 `old_name -> new_name`。
  - 多跳转移（`alice/x -> team-a/x -> platform/x`）：`alice/x` 与 `team-a/x` 两条别名都直接指向同一 `skill_id`，一次查询即达最新规范名。
  - 回迁（`alice/x -> platform/x -> alice/x`）：转回 `alice/x` 时在同一事务中删除 `alice/x` 的历史别名并新增 `platform/x` 别名，无自指冲突。
- **默认占位防劫持**：`create_alias` 默认 `true`；旧 `qualifiedName` 被活跃别名占据，新上传或其他转移若企图使用被其他 `skill_id` 占用的名称，返回 `409 SKILL_ALIAS_CONFLICT`。管理员可通过显式接口释放历史别名（P1 前端管理；P0 可只保留内部/管理接口或后续补齐）。
- **删除 Skill 时级联清理**：`app.skill_qualified_name_aliases.skill_id REFERENCES app.skills(id) ON DELETE CASCADE`，`SkillService.delete` 删除后自动释放名称槽位（`SkillService.java:241-252`）。

#### 4.3.4 全链路消费方影响与兼容矩阵

| 消费方 | 转移前导出/缓存内容 | 转移后的行为与改造策略 |
|---|---|---|
| **同环境 Agent 绑定** (`AgentDefinition` / `AgentPublishedConfig` / `AgentReferenceTracker`) | 存 `skillIds` | **零影响**：`skill.id` 不变，运行、发布、引用健康检查自动指向最新 `namespace/name`。 |
| **Agent 导出** (`AgentPortService.skillRefs`, `AgentEditor.handleExport`) | 实时读取 `skill.qualifiedName` | 转移后新导出 JSON 自动携带新 `qualifiedName`（`targetNs/name`）。 |
| **Agent 导入** (`AgentPortService.resolveSkill`) | 含旧 `qualifiedName` 的历史导出 JSON，或跨环境发布后转移的 Skill | 保持顺序：① `findOrNull(ref.id)` → ② `findByQualifiedNameOrNull(ref.qualifiedName)` → ③ 新增别名解析 `findByAliasOrNull(ref.qualifiedName)`。旧导出包与新共享 namespace 包均无损命中。 |
| **Skill Hub API & Archive** (`SkillHubService`, `SkillArchiveController`) | `GET /api/hub/skills/:ns/:name` 及 `/resource`、`/archive` | 先查 `catalog.find(ns, name)`，未命中查别名表定位 `skill_id` 再查 store。返回体 `qualified_name` / `namespace` 为新规范值；`SkillArchiveController` 的 `X-Skill-Qualified-Name` 自动带新名；`SkillHubService.recordShow` 改为按 `definition.id` 计数。 |
| **Hub 搜索与裸名查找** (`SkillCatalogService.search`, `lookupByName`) | 内存目录快照 | 目录只索引当前规范实体，不索引别名，避免同一 Skill 的旧名+新名被判为 `409 AMBIGUOUS_NAME`。 |
| **活跃会话运行时** (`ServerSkillTool.java:90`, `ScopedSkillProvider.java:74`) | 会话内 `SkillMetadata` 可能缓存旧 `qualifiedName` | **P0 必须加固**：两处改为优先按 `meta.getSkillId()` 查 store，缺失时再回退 `findByQualifiedNameOrAlias`，消除会话存续期间转移导致的 404。 |
| **CLI 与 Desktop 本地安装** (`SkillHubMarker`, `SkillUpdater`, `SkillListCommand`, `HubBridge`) | `.skill-hub.json` 含 `id` + 旧 `qualified_name` | P0：旧 CLI `pull oldNs/name` 经 Hub 别名仍可用；`SkillInstallResolver` 原本按 `id` 优先匹配已安装目录，不会重复创建目录。P1：`SkillUpdater`/`SkillListCommand`/`HubBridge` 远程摘要按 `skill.id` 兜底匹配，并原地刷新 `.skill-hub.json` 的 `qualified_name`。 |
| **对象存储** (`SkillBlobStore`) | 路径 `skills/{skillId}/resources/{sha256}` | **零影响**：路径与 namespace 无关，不需搬迁对象。 |
| **质量门禁豁免** (`QualityExemptionAdminService`, `SkillQualityGate`) | 现行存 `skill.qualifiedName` | **推荐策略（D5）**：转移不自动继承旧豁免，进入新命名空间后重新接受质量门禁审视；响应 `warnings` 提示。P1 可将技能豁免改为按 `skillId` 绑定（`QualityExemptionAdminService.java:126-140`、`SkillQualityGate.java:87-90`）。 |
| **遥测与 Papercut** (`SkillTelemetryService`, `V63`) | `skill_runtime_stats` 主键 `(skill_id, package_digest)`；`skill_papercuts` 含 `skill_id` + `qualified_name` 快照 | 统计表零影响；历史 Papercut 保留当时快照；`recordBatch` 的 `qualifiedName` 回退分支接入别名解析。 |
| **受控检索池** (`SkillCatalogService.isVisibleInControlledPool`) | `DOMAIN` 仅同 `namespace` 可检索；`CORE`/`ALWAYS_ON` 全平台可检索 | 转移后 `DOMAIN` 技能立即从原 namespace 检索池移出并进入目标 namespace 检索池；`CORE`/`ALWAYS_ON` 可见性不变。 |
| **更新人展示** (`SkillDefinitionView`, `SkillViewMapper`, `SkillDetail.tsx`) | 无 | 新增 `updated_by` 字段；所有写路径更新 `updatedBy`；前端 Skill 详情与列表展示最后更新人。 |

---

### 4.4 数据写入路径、Flyway 迁移与并发控制

#### 4.4.1 专用服务与写入路径

- 新增 `SkillNamespaceService`（或拆为 `SkillNamespaceRegistryService` + `SkillNamespaceTransferService`，推荐一个服务内聚）：
  - `createNamespace(actorUserId, request)`：校验名称、保留字、冲突，写入 `app.skill_namespaces`。
  - `listNamespaces()`：读取注册表。
  - `transfer(actorUserId, skillId, request)`：权限（owner/admin）、目标 namespace 存在性、保护类型、冲突检查、事务更新 Skill + 别名 + 审计、缓存失效。
- 不复用 `SkillPublishService.publish()`：Namespace 转移不改变 `SKILL.md` 与资源文件，不应触发重新解析、重写/删除 blob，也不应因质量评审超时阻塞发布。但转移会写 `updatedBy`、`revision`、`updatedAt` 与审计记录。
- **同步加固 `SkillPublishService.verifyImmutableIdentity`**（`SkillPublishService.java:123-128`）：新增 `namespace` 不可变校验，普通发布/更新不得改写 `namespace`，只能通过转移服务变更。
- **同步加固 `SkillService.uploadOutcome` / `registerFromRepo` 的冲突检查**：新上传时检查目标 `qualifiedName` 是否被其他 Skill 的活跃别名占用，若被占用则返回 `409 SKILL_ALIAS_CONFLICT`（`SkillService.java:83-99,332-353`）。

#### 4.4.2 Flyway 数据库迁移设计（`V76__skill_namespace_transfer.sql`）

> 严格遵循 `AGENTS.md`：绝不修改已应用的 `V9__skills.sql`；当前最大版本为 `V75__agent_evaluation_from_runs.sql`，下一可用版本为 **`V76`**。

迁移包含五项变更：

1. **共享 Namespace 注册表**
   ```sql
   CREATE TABLE IF NOT EXISTS app.skill_namespaces
   (
       name        TEXT        PRIMARY KEY,
       description TEXT,
       created_by  TEXT        NOT NULL,
       created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
   );
   ```
2. **补建 `app.skills` 的 camelCase 唯一索引**（修正 V9 历史 `qualified_name` 键名错配）
   ```sql
   -- 生产部署前必须先执行重复检查 SQL（见 §4.4.4）
   CREATE UNIQUE INDEX IF NOT EXISTS uidx_skills_qualified_name
       ON app.skills ((data ->> 'qualifiedName'))
       WHERE (data ->> 'qualifiedName') IS NOT NULL;

   CREATE INDEX IF NOT EXISTS idx_skills_source_type_camel
       ON app.skills ((data ->> 'sourceType'));
   ```
3. **别名重定向表**
   ```sql
   CREATE TABLE IF NOT EXISTS app.skill_qualified_name_aliases
   (
       qualified_name TEXT        PRIMARY KEY,
       skill_id       TEXT        NOT NULL REFERENCES app.skills (id) ON DELETE CASCADE,
       namespace      TEXT        NOT NULL,
       name           TEXT        NOT NULL,
       created_by     TEXT        NOT NULL,
       created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
   );

   CREATE INDEX IF NOT EXISTS idx_skill_aliases_skill_id
       ON app.skill_qualified_name_aliases (skill_id);
   ```
4. **不可变转移审计表**
   ```sql
   CREATE TABLE IF NOT EXISTS app.skill_namespace_transfers
   (
       id                  TEXT        PRIMARY KEY,
       skill_id            TEXT        NOT NULL,
       from_namespace      TEXT        NOT NULL,
       to_namespace        TEXT        NOT NULL,
       from_qualified_name TEXT        NOT NULL,
       to_qualified_name   TEXT        NOT NULL,
       from_user_id        TEXT        NOT NULL,
       actor_user_id       TEXT        NOT NULL,
       reason              TEXT,
       alias_created       BOOLEAN     NOT NULL DEFAULT true,
       created_at          TIMESTAMPTZ NOT NULL DEFAULT now()
   );

   CREATE INDEX IF NOT EXISTS idx_skill_transfers_skill_id
       ON app.skill_namespace_transfers (skill_id, created_at DESC);
   ```
5. **回填既有 Skill 的更新人**
   ```sql
   UPDATE app.skills
   SET data = jsonb_set(data, '{updatedBy}', data -> 'userId')
   WHERE (data ->> 'updatedBy') IS NULL
     AND data -> 'userId' IS NOT NULL;
   ```

> **core-ng DB 实体约束自检**：对应的内部行映射类必须使用包装类型（`Boolean`、`Integer`、`Long`，禁止 primitive）；带默认值字段必须标注 `@NotNull`；严禁使用 `Object` 或 `Map<String, Object>`。

#### 4.4.3 单事务原子执行与 Revision CAS 流程

```mermaid
sequenceDiagram
    participant Owner as Skill Owner / 管理员 / UI
    participant Svc as SkillNamespaceService
    participant PG as PostgreSQL (Single TX)
    participant Cache as SkillService & SkillCatalogService

    Owner->>Svc: PUT /api/skills/:id/namespace
    Svc->>Svc: 1. 校验 actor 为 skill.userId 或人类平台管理员<br/>2. 校验 targetNamespace 格式/保留字/reason<br/>3. 查 app.skill_namespaces 确认已注册
    Svc->>PG: BEGIN TRANSACTION
    Svc->>PG: SELECT data FROM app.skills WHERE id = :id FOR UPDATE
    Svc->>Svc: 4. 校验非 builtin/system、非 REPO<br/>5. 校验 expectedRevision（若传入）<br/>6. 若同 namespace -> 幂等返回
    Svc->>PG: 7. 查目标 qualifiedName 是否被其他 skill 或其他 skill 别名占用
    Svc->>PG: 8. 若 targetQualifiedName 是自身旧别名 -> DELETE 该别名
    Svc->>PG: 9. UPDATE app.skills SET data=..., updated_at=now()<br/>WHERE id=:id AND COALESCE((data->>'revision')::int,0)=:expected
    Svc->>PG: 10. 若 createAlias=true -> INSERT/UPSERT app.skill_qualified_name_aliases
    Svc->>PG: 11. INSERT app.skill_namespace_transfers
    Svc->>PG: COMMIT
    Svc->>Cache: 12. skillService.invalidateCatalogCache()
    Svc->>Svc: 13. ActionLogContext + LOGGER 审计
    Svc-->>Owner: 200 OK (TransferSkillNamespaceResponse)
```

**并发与冲突语义：**

- **并发转移到同一目标 `targetNamespace/name`**：即便两个事务同时通过应用层预检，数据库唯一索引 `uidx_skills_qualified_name` 也会阻断后者（`SQLState 23505`），服务层统一捕获并转换为 `409 Conflict`（`SKILL_QUALIFIED_NAME_CONFLICT`）。
- **并发编辑与转移竞争**：若请求体传入 `expected_revision`（可选，前端推荐携带）且与锁行后的 `entity.revision` 不一致，或 `UPDATE ... WHERE revision = expected` 影响行数为 0，回滚事务并返回 `409 SKILL_STALE_REVISION`。
- **多副本缓存一致性**：写节点事务提交后同步清本节点 `SkillService.summaryCache`（10s TTL）并置 `SkillCatalogService.dirty = true`；其余副本最迟在 10s/30s 内同步；`AgentPortService.resolveSkill` 直查 PostgreSQL，跨副本零延迟。

#### 4.4.4 `V76` 上线前存量重复数据预检（防迁移失败）

```sql
SELECT data ->> 'qualifiedName' AS qualified_name, count(*) AS cnt, array_agg(id) AS ids
FROM app.skills
WHERE data ->> 'qualifiedName' IS NOT NULL
GROUP BY data ->> 'qualifiedName'
HAVING count(*) > 1;
```

若检出重复行，需先由运维人工去重或归并后再执行 `V76`，避免 `CREATE UNIQUE INDEX` 阻塞发版。

---

### 4.5 API 契约、DTO 与前端/跨端交互

> 全部 DTO 遵守 core-ng 规则：每个字段使用 `@Property(name = "...")`，必填加 `@NotNull`，无 `Object` 类型、无 `Map<String, Object>`、无 primitive。

#### 4.5.1 WebService 接口定义（`core-ai-api`）

在现有 `SkillWebService` 上新增（不放到 admin 专属接口，因为 owner 自助发布是普通用户能力）：

```java
// core-ai-api: SkillWebService
@POST
@Path("/api/skill-namespaces")
SkillNamespaceView createSkillNamespace(CreateSkillNamespaceRequest request);

@GET
@Path("/api/skill-namespaces")
ListSkillNamespacesResponse listSkillNamespaces();

@PUT
@Path("/api/skills/:id/namespace")
TransferSkillNamespaceResponse transferNamespace(@PathParam("id") String id,
                                                 TransferSkillNamespaceRequest request);
```

权限：

- `createSkillNamespace`：`@PermissionsRequired(PermissionCodes.SKILL_MANAGE)`
- `listSkillNamespaces`：`@PermissionsRequired(PermissionCodes.SKILL_VIEW)`
- `transferNamespace`：`@PermissionsRequired(PermissionCodes.SKILL_MANAGE)` + 服务层 owner/admin 校验。

#### 4.5.2 请求与响应 DTO 字段清单

```java
public class CreateSkillNamespaceRequest {
    @NotNull
    @Property(name = "name")
    public String name;

    @Property(name = "description")
    public String description;
}

public class SkillNamespaceView {
    @NotNull
    @Property(name = "name")
    public String name;

    @Property(name = "description")
    public String description;

    @NotNull
    @Property(name = "created_by")
    public String createdBy;

    @NotNull
    @Property(name = "created_at")
    public ZonedDateTime createdAt;
}

public class ListSkillNamespacesResponse {
    @NotNull
    @Property(name = "namespaces")
    public List<SkillNamespaceView> namespaces;
}

public class TransferSkillNamespaceRequest {
    @NotNull
    @Property(name = "target_namespace")
    public String targetNamespace;

    @Property(name = "reason")
    public String reason;

    @Property(name = "create_alias")
    public Boolean createAlias;        // null 默认按 true 处理

    @Property(name = "expected_revision")
    public Integer expectedRevision;   // 可选乐观锁版本号
}

public class TransferSkillNamespaceResponse {
    @NotNull
    @Property(name = "skill")
    public SkillDefinitionView skill;

    @NotNull
    @Property(name = "from_namespace")
    public String fromNamespace;

    @NotNull
    @Property(name = "to_namespace")
    public String toNamespace;

    @NotNull
    @Property(name = "alias_created")
    public Boolean aliasCreated;

    @Property(name = "warnings")
    public List<String> warnings;      // 例如旧 qualifiedName 质量豁免已不再匹配
}
```

- `SkillDefinitionView` 补充：
  ```java
  @Property(name = "revision")
  public Integer revision;

  @Property(name = "updated_by")
  public String updatedBy;
  ```
- `updatedBy` 在实体中存用户 ID，在视图中按 `UserStore` 解析为展示名（解析不到回退用户 ID）；与 Agent 视图约定一致（`AgentDefinitionView.java:140-141`、`AgentViewHelper.java:44,62-69`）。

#### 4.5.3 前端交互设计

1. **创建 Namespace**：在 Skills 页面增加 `Namespaces` 入口或 `New Namespace` 按钮，打开 `SkillNamespaceCreateModal.tsx`：输入名称与描述，实时校验格式与保留字；成功后刷新 namespace 列表。
2. **转移 / 发布 Skill**：在 `SkillDetail.tsx` 现有 `Manage Tier` 按钮旁增加 `Publish to Namespace` / `Transfer Namespace` 按钮（对 `isAdmin || user?.userId === skill.user_id` 且 `source_type === 'UPLOAD'` 且 `namespace !== 'builtin'` 可见；否则禁用并 tooltip 说明）。
3. **转移弹窗 `SkillNamespaceTransferModal.tsx`**（对标 `SkillTierModal.tsx`）：
   - 展示当前 `qualified_name`、当前 `user_id`、`updated_by`、`tier`；
   - **Target Namespace 下拉框**：选项来自 `GET /api/skill-namespaces`，提供“新建 namespace”内联入口；
   - 实时预览 `targetNamespace/name`；
   - `Reason` 可选文本框；
   - “保留旧 qualified_name 别名重定向”默认勾选；
   - 影响说明：同环境 Agent 不受影响；`DOMAIN` 技能受控检索范围切换；旧质量豁免不自动继承；
   - 提交后更新详情页 `skill` 状态并展示 `warnings`。
4. **更新人展示**：`SkillDetail.tsx` 的 `InfoCard` 增加 `Updated by`（`skill.updated_by || skill.user_id`），`SkillList.tsx` 可展示 `Updated by`；编辑保存后重新拉取详情可见最新更新人。`SkillDefinition` TypeScript 类型补充 `updated_by?: string` 与 `revision?: number`。
5. **历史与别名区块（P1）**：在 `SkillDetail.tsx` 增加可折叠的 `Namespace Aliases & Transfer History` 卡片，展示活跃别名（管理员可释放）与转移时间线。

#### 4.5.4 CLI / Desktop 影响与演进

- **P0 零破坏**：现有已发布的 `core-ai-cli` 与 `core-ai-desktop` 无需强制升级；旧命令 `skill pull oldNs/name`、`skill show oldNs/name` 经服务端别名重定向自动获取转移后的 Skill。
- **P1 客户端平滑升级**：`SkillUpdater.java:58-61,87-98` 与 `SkillListCommand.java:58,94-110` 在构建远程摘要时同时建立 `Map<String, ServerSkill> byId`（`SkillHubSummary.id` 已存在）；按 `marker.qualifiedName()` 未命中时按 `marker.id()` 命中并识别远程改名，`skill update` 原地刷新 `.skill-hub.json` 的 `qualified_name`；`HubBridge.java:288-306` 同步按 `id` 兼容摘要比对。
- **P1 可选**：为 `skill push` 增加 `--namespace <name>`，方便用户直接上传到已创建的共享 namespace（仍复用上传接口与权限校验）。

---

### 4.6 失败矩阵与回滚策略

| 场景 | 触发条件 | HTTP 状态码与错误码 | 数据库/缓存状态 | 恢复与回滚策略 |
|---|---|---|---|---|
| **目标同名 Skill 冲突** | 目标 `targetNamespace/name` 已存在另一 `skill.id`（应用层检出或唯一索引 `23505`） | `409 Conflict` / `SKILL_QUALIFIED_NAME_CONFLICT` | 事务完整回滚，原记录与缓存不变 | 管理员/owner 决定更换目标 namespace 或先处理冲突 Skill |
| **目标名被其他 Skill 别名占用** | `app.skill_qualified_name_aliases` 存在 `targetNamespace/name -> otherSkillId` | `409 Conflict` / `SKILL_ALIAS_CONFLICT` | 事务完整回滚 | 释放其他 Skill 的历史别名后重试 |
| **目标 Namespace 不存在/未注册** | `targetNamespace` 不在 `app.skill_namespaces` | `400 Bad Request` / `SKILL_NAMESPACE_NOT_FOUND` | 无写库 | 先创建共享 namespace，或选择已有 namespace |
| **创建 Namespace 冲突** | 名称已存在 / 与现有 Skill namespace 相同 / 与用户 `user.name` 冲突 / 保留字 | `409 Conflict` / `SKILL_NAMESPACE_ALREADY_EXISTS`、`SKILL_NAMESPACE_IN_USE`、`SKILL_NAMESPACE_CONFLICT`；保留字 `400 INVALID_SKILL_NAMESPACE` | 无写库 | 更换名称 |
| **非 owner 转移** | `actorUserId` 不是 `skill.userId` 且不是人类平台管理员 | `403 Forbidden` | 无写库 | 由 Skill owner 本人或管理员操作 |
| **API 用户调用** | `userType == "api"` 调用创建/转移 | `403 Forbidden` | 无写库 | 仅允许人类用户（与平台治理口径一致） |
| **源 Skill 不存在** | `skillId` 未找到 | `404 Not Found` | 无写库 | 前端刷新列表 |
| **受保护系统技能** | `entity.namespace == "builtin"` 或 `entity.userId == "system"` | `400 Bad Request` / `SKILL_TRANSFER_PROTECTED_BUILTIN` | 无写库 | 系统预置技能禁止转移 |
| **REPO 来源 Skill** | `entity.sourceType == REPO` | `400 Bad Request` / `SKILL_TRANSFER_UNSUPPORTED_SOURCE` | 无写库 | P2 解绑收编流程支持 |
| **幂等重复提交** | `targetNamespace == entity.namespace` | `200 OK`（`skill` 为当前视图，`alias_created=false`） | 无写库，不递增 revision，不写重复审计 | 直接返回当前实体视图 |
| **并发修改 / Revision 漂移** | `expectedRevision` 不匹配或 CAS 更新返回 0 行 | `409 Conflict` / `SKILL_STALE_REVISION` | 事务完整回滚 | 前端提示刷新后重试 |
| **缓存失效异常 / 多副本延迟** | 事务提交成功但本地 `invalidateCatalogCache` 异常，或集群其他节点尚未刷新 | `200 OK`（写库已成功） | PG 已一致；非写节点最多延迟 10s–30s | 捕获刷新异常记 warn；目录由定时任务自愈 |
| **业务误操作回滚** | Owner/管理员转错目标 namespace | — | 原 `skill.id` 不变，别名表与审计表留痕 | 直接再次调用转移接口转回原 namespace（自动清理旧别名），完整留痕 |

---

## 5. 影响面清单（模块与 `file:line` 级落点）

> 仅盘点影响面，不编写实现代码。注意 core-ng 绑定顺序约束：`SkillStoreModule` → `SkillQualityStoreModule` → `SkillQualityModule` → `SkillModule` → `SkillHubModule`（`ServerApp.java:172-232`）。

| 模块 | 文件路径（及关键行号） | 变更类型 | 变更内容概述 |
|---|---|---|---|
| **core-ai-server-db-migration** | `core-ai-server-db-migration/src/main/resources/db/migration/V76__skill_namespace_transfer.sql` | 新增 | 创建 `app.skill_namespaces`；补建 `(data ->> 'qualifiedName')` 唯一索引；创建 `app.skill_qualified_name_aliases`、`app.skill_namespace_transfers`；回填 `updatedBy`。 |
| **core-ai-api** | `core-ai-api/src/main/java/ai/core/api/server/SkillWebService.java` | 修改 | 新增 `createSkillNamespace`、`listSkillNamespaces`、`transferNamespace` 接口。 |
| **core-ai-api** | `core-ai-api/src/main/java/ai/core/api/server/skill/SkillDefinitionView.java:13-76` | 修改 | 新增 `revision`、`updated_by` 字段。 |
| **core-ai-api** | `CreateSkillNamespaceRequest`、`SkillNamespaceView`、`ListSkillNamespacesResponse`、`TransferSkillNamespaceRequest`、`TransferSkillNamespaceResponse`（新增 DTO） | 新增 | 遵守 core-ng `@Property`/`@NotNull` 规则。 |
| **core-ai-server（领域）** | `core-ai-server/src/main/java/ai/core/server/domain/SkillDefinition.java:12-61` | 修改 | 新增 `updatedBy` 字段。 |
| **core-ai-server（发布路径）** | `SkillPublishRequest.java:17-42`<br>`SkillPublishService.java:46-49,92-111,123-156`<br>`SkillService.java:83-99,254-263,274-382` | 修改 | `actorUserId` 贯穿上传/更新/同步；`project` 写 `updatedBy`；`verifyImmutableIdentity` 冻结 `namespace`；上传检查活跃别名冲突；新增按别名查找方法。 |
| **core-ai-server（Namespace/转移）** | `SkillNamespaceService.java`（新增）<br>`SkillNamespaces.java`（新增）<br>`SkillNamespaceStore.java` / `PgSkillNamespaceStore.java`（新增）<br>`SkillAliasStore.java` / `PgSkillAliasStore.java`（新增，或合并进 `SkillStore`） | 新增 | Namespace 创建/列表校验；转移事务、别名、审计、权限与缓存失效。 |
| **core-ai-server（存储层）** | `SkillStore.java:15-63`<br>`PgSkillStore.java:49-53,179-199` | 修改 | 新增原子转移事务方法、别名查询、按 `id` 的 show 计数。 |
| **core-ai-server（视图与控制器）** | `SkillViewMapper.java:17-42`<br>`SkillWebServiceImpl.java:107-118,130-138,264`<br>`SkillUploadController.java:77-88`<br>`SkillTierAdminService.java:65,82-91` | 修改 | 映射 `updated_by`/`revision`；注入 `UserStore` 解析展示名；WebService 新增 namespace/transfer 方法并传递 actor；上传/Tier 路径写 `updatedBy`。 |
| **core-ai-server（系统写路径）** | `PresetSkillSeeder.java:86-115`<br>`SkillRepoSyncJob.java:73` | 修改 | 预置与定时同步写 `updatedBy="system"`；手动同步传递操作者。 |
| **core-ai-server（Agent 导入）** | `AgentPortService.java:188-193` | 修改 | `resolveSkill` 在 `findByQualifiedNameOrNull` 未命中后回退别名解析。 |
| **core-ai-server（运行时加固）** | `ServerSkillTool.java:90`<br>`ScopedSkillProvider.java:71-76` | 修改 | 优先按 `skillId` 查找，缺失再回退 `findByQualifiedNameOrAlias`。 |
| **core-ai-server（Hub 与遥测）** | `SkillHubService.java:86-90,145-154,216-222`<br>`SkillTelemetryService.java:276-284` | 修改 | Hub 接入别名兜底、`recordShow` 按 `id`；遥测 `resolveSkill` 接入别名解析。 |
| **core-ai-server（模块绑定）** | `SkillStoreModule.java:16-20`<br>`SkillModule.java:36-62`<br>`ServerApp.java:172-232` | 修改 | 按依赖顺序绑定新 Store 与 `SkillNamespaceService`。 |
| **core-ai-frontend** | `src/api/client.ts`（SkillDefinition 类型与 `skills` API）<br>`src/pages/skills/SkillDetail.tsx:180-244`<br>`src/pages/skills/SkillList.tsx`<br>`src/pages/skills/SkillNamespaceTransferModal.tsx`（新增）<br>`src/pages/skills/SkillNamespaceCreateModal.tsx`（新增） | 新增/修改 | Namespace 创建、转移弹窗、`updated_by` 展示、类型补齐。 |
| **core-ai-cli（P1）** | `SkillUpdater.java:50-98`<br>`SkillListCommand.java:51-110`<br>`HubBridge.java:288-306`<br>`SkillPushCommand.java` | 修改（P1） | 远程摘要按 `id` 兜底匹配并刷新 marker；可选 `--namespace` 参数。 |
| **core-ai-desktop** | 经 `HubBridge` 复用 CLI | P0 无需改动 | 随 P1 自动获得按 `id` 识别能力。 |

---

## 6. 测试计划与验收判据

| 测试层级 | 目标测试类（参考既有文件） | 核心断言与验收判据 |
|---|---|---|
| **DB / Store 集成测试** | `PgSkillStoreTest.java` / 新增 `PgSkillNamespaceStoreTest.java` | 1. `V76` 成功应用，`uidx_skills_qualified_name` 阻断重复 `qualifiedName`（`23505`）；<br>2. 创建 `app.skill_namespaces` 记录 `created_by`；重复名称主键冲突；<br>3. 原地转移原子更新 `namespace`、`qualifiedName`、`revision+1`、`updatedBy`，写入别名与转移审计；<br>4. 连续转移 `a/s -> b/s -> c/s` 后，`a/s` 与 `b/s` 均一步解析到同一 `skill.id`；<br>5. 回迁 `a/s -> b/s -> a/s` 自动清理 `a/s` 旧别名并生成 `b/s` 别名；<br>6. 删除 Skill 级联清理别名；<br>7. 既有数据 `updatedBy` 回填为 `userId`。 |
| **Namespace / 转移服务单元测试** | 新增 `SkillNamespaceServiceTest.java` | 1. 普通用户可创建 namespace；格式/保留字/与用户 `user.name` 或已有 Skill namespace 冲突被拒绝；<br>2. Owner 可转移自己的 Skill 到已注册 namespace；非 owner 且非管理员抛 `ForbiddenException`；API 用户被拒绝；<br>3. 管理员可兜底转移任意非保护 Skill；<br>4. 目标 namespace 未注册返回 `SKILL_NAMESPACE_NOT_FOUND`；<br>5. `builtin`/`system` 拒绝转出，`REPO` 拒绝转移；<br>6. 同 namespace 幂等返回，不递增 revision；<br>7. 目标同名 Skill/他人别名冲突返回 `409`；<br>8. 转移后 `updatedBy` 等于 actor，`userId` 保持原 owner；<br>9. 转移后 `invalidateCatalogCache()` 被调用一次；旧质量豁免存在时 `warnings` 非空。 |
| **更新人字段测试** | `SkillPublishServiceTest.java`、`SkillServiceTest.java`、`SkillTierAdminServiceTest.java`、`PresetSkillSeederTest.java`、`SkillRepoSyncJobTest.java` | 1. 上传新 Skill：`updatedBy = uploader`；<br>2. 手动编辑：`updatedBy = 当前登录用户`（不同用户编辑后变化）；<br>3. 手动 repo sync：`updatedBy = 调用者`；定时 sync：`updatedBy = "system"`；<br>4. 预置播种/升级：`updatedBy = "system"`；<br>5. 旧数据 `updatedBy == null` 时视图回退 `userId`；<br>6. `SkillViewMapper` 输出 `updated_by` 为解析后用户名。 |
| **发布护栏单元测试** | `SkillPublishServiceTest.java` | 1. 更新已有 Skill 时强行传入不同 `namespace` 被 `verifyImmutableIdentity` 拒绝；<br>2. 新上传命中其他 Skill 活跃别名时抛 `409 SKILL_ALIAS_CONFLICT`。 |
| **Agent 导入导出端到端测试** | `AgentPortServiceTest.java` | 1. **新主场景**：Agent 绑定 `alice/skill-a` 与 `bob/skill-b`；目标环境创建共享 namespace `platform`，`alice` 与 `bob` 分别转移自己的 Skill 到 `platform`；导入 Agent（新导出包）后 `unresolvedReferences` 为空且两个 `skillIds` 正确绑定；<br>2. **旧导出包兼容**：导出含 `alice/skill-a` 的 Agent -> `alice` 将 Skill 转移到 `platform/skill-a` -> 导入旧包通过别名解析并绑定；<br>3. 非 owner 无法转移他人 Skill。 |
| **Hub、运行时与遥测测试** | `SkillHubServiceTest.java`、`SkillCatalogServiceTest.java`、`ScopedSkillProviderTest.java`、`SkillTelemetryServiceTest.java` | 1. 转移后 `hubService.show("oldNs", "name")` 与 `archive("oldNs", "name")` 经别名返回新规范名 Skill，`recordShow` 正确累加；<br>2. 活跃会话持有旧 `SkillMetadata` 时转移后 `ServerSkillTool` 与 `ScopedSkillProvider.readResource` 仍成功；<br>3. 转移后 `DOMAIN` 技能在 `searchControlled` 中对旧 namespace 不可见、对新 namespace 可见；<br>4. 仅携带旧 `qualifiedName` 的遥测 batch 经别名归属原 `skill.id`。 |
| **前端组件测试** | `SkillDetail.test.tsx`、`SkillNamespaceTransferModal.test.tsx`、`SkillNamespaceCreateModal.test.tsx` | 1. 非 owner 且非管理员不显示可点击转移按钮；<br>2. 非法 namespace/保留字/空名称阻止创建；<br>3. 转移成功后刷新 `namespace`、`qualified_name`、`updated_by`；<br>4. 409 冲突与 403 无权限提示正确渲染。 |
| **CLI 单元测试（P1）** | `SkillUpdaterTest` / `SkillListCommandTest` | 本地 marker 含 `id` + 旧 `qualified_name`，服务端转移后 `skill update` 按 `id` 命中并原地刷新 `qualified_name`。 |

---

## 7. 分阶段实施路线与工作量预估

| 阶段 | 范围与核心交付 | 预估工作量 | 依赖与准出条件 |
|---|---|---|---|
| **P0（核心闭环 — 首期落地）** | 1. `V76` 迁移（`app.skill_namespaces`、唯一索引、别名表、转移审计表、`updatedBy` 回填）与上线前重复数据预检；<br>2. `SkillNamespaceService`：任意用户创建 namespace、owner/管理员转移、事务 + CAS + 审计 + 缓存失效；<br>3. `updatedBy` 全链路：实体/请求/发布服务/更新服务/同步/Tier/预置/视图/API/前端展示；<br>4. `SkillPublishService` 冻结 namespace 不可变 + 上传别名冲突校验；<br>5. `AgentPortService`、`SkillHubService`、`SkillTelemetryService` 接入别名解析；<br>6. `ServerSkillTool` & `ScopedSkillProvider` 按 `skillId` 优先查；<br>7. 前端 Namespace 创建、转移弹窗、`Updated by` 展示；<br>8. 后端/前端完整测试。 | **5–7 人天** | 拍板 §8 决策；各环境完成 `app.skills` 重复 `qualifiedName` 预检。 |
| **P1（多端与体验增强）** | 1. CLI/Desktop 按 `skill.id` 兜底识别转移后的本地安装并刷新 `.skill-hub.json`；<br>2. 前端详情页历史别名管理与转移时间线；<br>3. 可选 `skill push --namespace`；<br>4. 将 `QualityExemptionAdminService.addSkill` / `SkillQualityGate` 升级为按 `skillId` 绑定豁免；<br>5. 可选逐次编辑审计/历史表。 | **2–3 人天** | P0 稳定上线。 |
| **P2（可选治理演进）** | 1. Namespace 删除/重命名（仅空 namespace）、成员/团队管理员；<br>2. 非 owner 管理员交接 `userId` 的显式接口；<br>3. `REPO` 技能显式“解绑收编为 `UPLOAD` 并转移”；<br>4. Agent 导入预览对 `unresolvedReferences` 手动重绑。 | **4–6 人天** | 视团队协作规模与治理需求启动。 |

---

## 8. 决策台账（待用户拍板）

以下决策项均已给出推荐默认值；文档处于 **Draft** 状态，**需用户逐项确认或调整后再进入代码实现**：

| 编号 | 决策主题 | 推荐方案（默认） | 备选方案 | 待用户拍板的核心问题 |
|---|---|---|---|---|
| **D1** | **谁可以创建共享 Namespace？** | **任意具备 `skill.manage` 的人类用户**（默认 `user` 角色已具备）可以创建；记录 `created_by`；不设审批。 | 备选：仅管理员可创建；或允许 API 用户创建（不推荐）。 | 是否确认任意普通用户都可以自助创建共享 namespace？ |
| **D2** | **谁可以转移 Skill？** | **Skill owner（`skill.userId == actor`）可手动转移自己的 Skill**；人类平台管理员可兜底转移任意非保护 Skill；API 用户禁止；不需要目标 namespace 创建者审批。 | 备选 A：仅 owner 可转移（管理员也不能）；<br>备选 B：仅管理员可转移（不符合自助发布需求）。 | 是否同意 owner 自助转移 + 管理员兜底？ |
| **D3** | **目标 Namespace 的范围？** | **只允许转入 `app.skill_namespaces` 中已注册的共享 namespace**；个人 `user.name` 与 repo owner 隐式空间不可作为转移目标。创建时拒绝与已有 Skill namespace/用户 `user.name` 冲突的名称。 | 备选：允许转入任意格式合法字符串；或自动把已有 namespace 注册为共享空间。 | 是否确认必须先创建共享 namespace 才能转入？存量个人/repo namespace 是否需要迁移登记？ |
| **D4** | **Namespace 命名规范** | 目标名强制小写 slug：`^[a-z0-9][a-z0-9._-]{0,62}[a-z0-9]$`；保留 `builtin`/`system`/`admin`/`marketplace`/`hub`/`api`/`default`。源 namespace 宽容历史值。 | 备选：允许大写/中文/其他字符（需兼容历史 `user.name`）。 | 存量 `user.name` 是否含大写或特殊字符？是否需要允许转移到这类历史用户名空间？ |
| **D5** | **转移后质量豁免与 `userId` 归属？** | `userId`（创建/归属人）**保持不变**；转移不自动继承旧质量豁免，响应 `warnings` 提示重新审视；P1 可改按 `skillId` 绑定豁免。 | 备选：转移时自动把旧 `qualifiedName` 豁免改写成新 `qualifiedName`；或转移时同步改 `userId`。 | 是否同意“归属人不变、豁免不自动继承”？是否需要管理员单独交接归属人？ |
| **D6** | **旧 `qualifiedName` 是否保留别名重定向？** | **是**：默认 `create_alias=true`，扁平映射 `old_qualified_name -> skill_id`，占位防劫持；管理员可释放。 | 备选 A：不做别名（旧导出包/旧 Hub URL 立即失效）；<br>备选 B：别名设 TTL 自动过期。 | 是否确认保留别名重定向并默认占位？是否需要自动过期 TTL？ |
| **D7** | **`REPO` 与 `builtin` 边界** | `builtin` 永久禁止转出/转入；P0 禁止转移 `REPO` 来源 Skill（避免破坏 Marketplace 安装态与多根插件解析）。 | 备选：允许 `REPO` 转移时同步解绑为 `UPLOAD`。 | 是否接受 P0 仅开放 `UPLOAD` 类型 Skill 转移？ |
| **D8** | **更新人字段 `updatedBy` 的范围与语义** | `SkillDefinition.updatedBy` 存最后更新人用户 ID；所有写路径（上传、编辑、手动/定时 repo sync、转移、tier 调整、预置播种）都更新；视图 `updated_by` 展示解析后的用户名；既有数据回填为 `userId`。P0 只记录最后更新人，不做逐次编辑历史表。 | 备选 A：只在上传/编辑/转移记录，repo sync/tier 不记录；<br>备选 B：额外建 `skill_revision_history` 表记录每次修改的完整历史。 | 是否确认 `updatedBy` 覆盖所有写路径？是否需要在 P0 就增加逐次编辑历史表，还是仅最后更新人即可？ |
| **D9** | **API 路径与审计表** | 创建/列表 Namespace：`POST/GET /api/skill-namespaces`；转移：`PUT /api/skills/:id/namespace`；转移审计持久化到 `app.skill_namespace_transfers`。 | 备选：放入独立 `/api/admin/...` 或 `/api/skills/:id/transfer`；审计仅写 ActionLog 不建表。 | 是否同意上述路径与审计表？ |

---

## 9. 未能核实项、源码补充核对与验证边界

### 9.1 重读源码后的补充核对（较初始 Brief 新发现）

1. **`V9__skills.sql` 索引键名与实际 JSONB 错配**：`V9__skills.sql:8,10,12` 建在 snake_case 键 `qualified_name` / `source_type` / `updated_at` 上，而 `PgSkillStore.java:51,118,147,183,195` 实际读写 camelCase 键 `qualifiedName` / `sourceType` / `revision`，当前既未命中索引也缺乏唯一性保障。
2. **更新人字段全链路缺失**：`SkillDefinition.java:12-61`、`SkillDefinitionView.java:13-76`、`SkillViewMapper.java:17-42` 均无 `updatedBy`/`updated_by`；`SkillPublishRequest.java:17-42` 无 actor；`SkillWebServiceImpl.java:113-118` 未传 `AuthContext`；`SkillService.java:258-263`、`SkillPublishService.java:46-49` 不接收操作人；`SkillTierAdminService.java:82-91`、`PresetSkillSeeder.java:86-115`、`SkillRepoSyncJob.java:73` 均不记录更新人。已纳入 §4.3.2。
3. **活跃会话运行时按 `qualifiedName` 回查风险**：`ServerSkillTool.java:90` 与 `ScopedSkillProvider.java:74` 直接以会话缓存的 `meta.getQualifiedName()` 查库，是转移时极易遗漏的运行时断链点，已纳入 P0 加固。
4. **`QualityExemptionAdminService` 注释与实现不一致**：类注释称新条目按 subject id 固定，但 `addSkill` 实际存 `skill.qualifiedName`（`QualityExemptionAdminService.java:126-140`），`SkillQualityGate.java:87-90` 仅匹配 `(qualifiedName, name)`。
5. **`REPO` namespace 隐式耦合**：`MarketplaceService.java:37-42,53-58` 依赖 `extractRepoOwner(repoUrl)` 判定安装态；`ScopedSkillProvider.java:93-99` 依赖同 `namespace` + 同 `repoUrl` 解析多根插件兄弟资源。
6. **`SkillBlobStore` 路径不含 `namespace`**：`SkillBlobStore.java:21,97` 固定为 `skills/{skillId}/resources/{sha256}`，证实原地转移零对象搬迁成本。
7. **默认 `user` 角色已拥有 `skill.manage`**：`RoleRegistry.java:55` 同时授予 `SKILL_VIEW` 与 `SKILL_MANAGE`；现有 `SkillWebServiceImpl.update` 仅做路由级权限校验，因此“转移后所有人都可以手动维护”在权限层面已成立，缺的是更新人追踪。
8. **Agent 更新人先例**：`AgentDefinition.java:99` 存 `updatedBy`，`AgentDefinitionView.java:140-141` 暴露 `updated_by`，`AgentViewHelper.java:44,62-69` 解析展示名并回退 `userId`；Skill 侧可直接复用该约定。
9. **Flyway 版本核对**：当前最高版本为 `V75__agent_evaluation_from_runs.sql`；`V51` 与 `V64` 历史空缺；下一可用迁移号为 `V76`。

### 9.2 未能核实 / 不在本仓或本环境验证范围的项

1. **生产 / UAT 数据库中 `app.skills` 是否存在重复 `qualifiedName` 脏数据**：直接关系到 `V76` 创建 `uidx_skills_qualified_name` 是否失败，必须先执行 §4.4.4 预检 SQL。
2. **生产 / UAT 存量 `app.users.name` 与 `app.skills.namespace` 的实际字符分布**：是否存在大写字母、空格、中文等，直接影响 D4 的目标 namespace 校验正则以及 D3 的创建冲突检查。
3. **生产 / UAT 是否已有名为 `platform` 等候选共享 namespace 的 Skill/用户**：上线前需确认，避免创建冲突或误判。
4. **生产 / UAT 集群副本数与反向代理行为**：确认多副本环境下 10s/30s 缓存最终一致窗口是否可接受。
5. **外部脚本 / CI / 第三方集成**：本仓之外是否存在硬编码调用 `/api/hub/skills/:ns/:name` 或离线保存历史 `.agent.json` 的外部流水线，需依赖 D6 的别名重定向兜底。
6. **未执行任何构建、测试或数据库迁移验证**：本阶段严格保持设计文档边界，所有方案与 SQL 均为静态核对与设计阶段产物。
