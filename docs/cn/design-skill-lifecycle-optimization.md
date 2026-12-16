# Core AI Skill 全生命周期治理与持续优化 — Tech Design & Roadmap

| 项目 | 内容 |
|---|---|
| 状态 | Draft（v0.2 已按 §11 独立评审完成全面修订；待用户确认 §10 决策后进入阶段实施；未修改业务代码） |
| 文档版本 | v0.2（2026-11-27 按 R-01…R-25 修订；变更记录见 §0.2） |
| 创建日期 | 2026-11-27 |
| 需求提出者 / Reviewer | 用户 |
| 作者 | core-ai |
| 关联设计 | [design-skill-publish-quality-gate.md](./design-skill-publish-quality-gate.md)、[design-skill-sdk-capabilities.md](./design-skill-sdk-capabilities.md)、[design-agent-evaluation.md](./design-agent-evaluation.md)、[design-mongo-decommission.md](./design-mongo-decommission.md) |
| 外部参考 | Uber Engineering, *"How Uber Evals 1 Million Agent Skill Invocations a Month"* (2026) |
| 最近评审 | 2026-11-27 core-ai 独立评审（5 阻塞 / 11 重要 / 9 次要，见 §11）；v0.2 已逐条核验源码并闭环处置全部 25 项 |
| 范围 | Skill 分层治理（Tiered Governance）、Token 口径上下文预算与受控按需检索、跨端运行时遥测与 Papercut 闭环、分步消融评测（P3a/P3b）、多层配置合并与跨端托管协同 |
| 交付边界 | 本次仅修订本设计文档（不改代码、不改其它文档、不提交 Git）；经用户确认阶段范围后再进入代码实施 |

## 阅读指南与目录

- **决策人 / 产品负责人**：重点阅读 §0、§1、§3、§9、§10，确认分层治理口径、收窄后的 P1 范围与待拍板项（Q1–Q8）。
- **Server / Core 研发**：重点阅读 §3–§6、§8，核对四套独立 Policy Scope、受控检索与授权边界、遥测原子累加与归因、PG 唯一权威存储、RBAC/审计与失败回滚矩阵。
- **CLI / Desktop / 前端研发**：重点阅读 §3.2（多 Scope 管理页）、§5.1（客户端上报）、§7（真实优先级层次、`skills.json` 与 `.core-ai-desktop.json` 托管协议）。
- **评审复核人**：直接查看 §11 各表的“处理结果”列，逐条对照正文修订落点。

| 章节 | 内容 |
|---|---|
| [0. 原始需求与文档治理](#_0-原始需求与文档治理) | 用户原始需求保留与版本修订历史 |
| [1. 背景、现状诊断与核心目标](#_1-背景、现状诊断与核心目标) | 对照当前仓库源码（`path:line`）定位 5 个关键断点 |
| [2. 总体闭环架构](#_2-总体闭环架构) | “分层准入—受控发现—遥测归因—分步消融—升降级”闭环 |
| [3. 核心设计一：四级分层治理（Tiered Governance）](#_3-核心设计一-四级分层治理-tiered-governance) | 四套独立 `skill:tier:*` 作用域、12 条规则矩阵、契约取代声明与 Repo 永久失败隔离 |
| [4. 核心设计二：Token 上下文预算与受控动态发现](#_4-核心设计二-token-上下文预算与受控动态发现) | `Tokenizer` 精确 Token 预算、常驻槽位预留、检索可见性与授权隔离 |
| [5. 核心设计三：跨端运行时遥测与 Papercut 自愈闭环](#_5-核心设计三-跨端运行时遥测与-papercut-自愈闭环) | 服务端+客户端上报协议、精确路径归因、Papercut 去重与状态机 |
| [6. 核心设计四：With/Without 消融评测（P3a / P3b）](#_6-核心设计四-with-without-消融评测-p3a-p3b) | 对齐现有评估底座、P3a/P3b 拆分与前置依赖、`SkillAblationReceipt` 失效规则 |
| [7. 核心设计五：多层配置合并、声明式同步与跨端托管](#_7-核心设计五-多层配置合并、声明式同步与跨端托管) | 真实优先级（50/75/100）与装配顺序解耦、`skills.json`、CLI/Desktop 统一托管协议 |
| [8. 存储、API、权限审计、失败回滚与隐私治理](#_8-存储、api、权限审计、失败回滚与隐私治理) | PG 权威存储、`preset-skills` 播种、RBAC/生效时机、**失败矩阵与回滚**、**隐私与保留期** |
| [9. 分阶段推进路线图与可验证验收矩阵（P1–P4）](#_9-分阶段推进路线图与可验证验收矩阵-p1–p4) | 收窄后的 P1、P3a/P3b 拆分与可执行证据 DoD |
| [10. 决策台账与待确认清单（Q1–Q8）](#_10-决策台账与待确认清单-q1–q8) | 架构决策记录（ADR）与用户待拍板项 |
| [11. 独立评审意见与修订清单（R-01…R-25）](#_11-独立评审意见与修订清单-r-01-r-25) | 完整保留评审记录与逐条源码核验处置结论 |

---

## 0. 原始需求与文档治理

### 0.1 用户原始需求（原文保留）

1. **初始调研与推进请求（2026-11-27 17:40–17:44）**：
   > 你看看https://www.uber.com/us/en/blog/optimizing-ubers-agent-skills/这个博客对我们的skill管理的借鉴意义
   >
   > 你写一个文档来推进做这个事情

2. **独立评审后修订请求（2026-11-27 19:03）**：
   > 你写的 `docs/cn/design-skill-lifecycle-optimization.md` 已被独立评审，评审意见已追加为文档 §11（R-01…R-25，含源码证据与修订要求）。
   > 任务：按 §11 修订这份设计文档，并升版本到 v0.2。只允许修改 `D:\core-ai\docs\cn\design-skill-lifecycle-optimization.md`。不改任何代码、不改其它文档、不执行 git commit。

### 0.2 版本修改记录

| 版本 | 日期 | 作者 | 修改摘要 | 状态 |
|---|---|---|---|---|
| v0.1 | 2026-11-27 | core-ai | 初稿：提出四级分层治理、描述预算与两级发现、运行时遥测与 Papercut、消融评测、声明式同步及 P1–P4 路线图 | 已评审（见 §11） |
| v0.2 | 2026-11-27 | core-ai | 按 §11（R-01…R-25）全面核对源码并修订：拆出 4 套独立 `skill:tier:*` 作用域并禁止回退 `skill:server`；显式声明取代旧版“只能加约束”条款；补齐 12 条规则矩阵与 Repo 永久失败语义；改用 `Tokenizer.tokenCount()` 口径并将 `ALWAYS_ON` 配额下调至 `≤10`；收紧检索池可见性与授权隔离；补齐客户端遥测上报、归因规则与 Papercut 去重状态机；将 P3 拆为 P3a/P3b 并注明评估侧前置依赖；对齐真实优先级（50/75/100）、`skills.json` 与 Desktop 托管协议；明确新实体以 PG 为唯一权威存储并补齐 `preset-skills` PG 播种、RBAC/审计、失败回滚矩阵与数据隐私保留期；收窄 P1 并量化可执行 DoD | 待用户 Review |

---

## 1. 背景、现状诊断与核心目标

### 1.1 为什么现在推进这件事

我们在 `core-ai` 中已经完成了 Skill 的**三层渐进式加载底座**（`SkillRegistry` + `use_skill` + `read_skill_resource`）、**服务端统一发布质量门禁**（`SkillPublishService` + `SkillQualityGate`）以及 **SDK 能力清单解析**（`SkillSdkCapabilityManifest`）。这套底座解决了“Skill 包怎么存、怎么写不漂移”的第一阶段问题。

但对标行业大规模落地实践（如 Uber 从 1 个扩充至 5,000+ Skill、月均 100 万+ 次调用的工程演进），一旦平台进入“多团队共建、成百上千个 Skill 并存、环境与工具高频演进”的第二阶段，仅靠单一静态发布卡点会出现四个典型失灵：

1. **准入过重抑制供给，或豁免过宽放任风险**；
2. **常驻描述过多撑爆首轮 Context（尤其在中文场景下），引发漏触发与误触发**；
3. **发布后缺少运行时成功率和报错观测，过期 Skill 长期静默污染会话**；
4. **缺少“挂载 vs 不挂载”的对照实验，无法区分真提效 Skill 与纯噪音 Skill**。

### 1.2 当前源码事实核对与痛点诊断

以下诊断全部基于当前工作区源码逐行复核（所有“待建”能力绝不混作现状）：

| 编号 | 现状事实（源码精确位置） | 带来的实际痛点 |
|---|---|---|
| **G1 准入二元对立与单策略硬编码** | `SkillQualityPolicyService` 硬编码单一作用域 `skill:server`（`core-ai-server/src/main/java/ai/core/server/skill/quality/SkillQualityPolicyService.java:35, 124-153, 205`），尽管底层 `SkillQualityStore.getHead(String scope)` 已按 `scope` 查询（`SkillQualityStore.java:48`）；自研上传默认执行 10 条内置规则（`SkillQualityGate.java:34-45`，其中 7 条 `BLOCK`、3 条 `WARN`）；而第三方仓库导入在 `SkillQualityGate.evaluate()` 直接 `candidate.isRepoSource() -> exemptResult` 全豁免（`SkillQualityGate.java:81`，另有 `SkillMetadataRule.java:52` 对 repo 直接放行）。平台预置技能分散在 CLI `ManagedSkillProvisioner.java:109-112`（仅 `browser-use`）、Desktop `docs/skills/catalog.json:1-53`（4 项内置）与仅限 Mongo 迁移的 `SchemaMigrationVPresetSkills.java:49-69`（7 项 `builtin/*`，PG 模式缺失播种）。 | 业务同学想沉淀一个轻量脚本经验，被“必须写满 7 维 `eval/eval.json` + 5 大章节”直接阻断；反过来外部导入仓库连最基础的路径穿越/大小包卫生和未声明 SDK 权限扫描都被跳过。平台默认技能在 Server PG、CLI、Desktop 三端各自维护。 |
| **G2 常驻上下文无 Token 预算保护** | `SkillDescriptionRule` 仅在空串或 `description.length() > 4096` 字符时失败（`SkillDescriptionRule.java:32`），未接入仓库已有的 `Tokenizer.tokenCount()`（`core-ai/src/main/java/ai/core/document/Tokenizer.java:47`）；`SkillTool.buildDescription()` 与 `ServerSkillTool.getDescription()` 将会话内全部可用 Skill 的 `<name> + <description> + <location>` 一次性拼入 `use_skill` 工具描述（`SkillTool.java:46-62`、`ServerSkillTool.java:57-60`）。 | 若会话挂载 40 个平均 800 字符的 Skill，英文场景常驻消耗约 **8,000+ tokens**，**中文场景（约 1–1.5 token/字）常驻消耗高达 24,000–35,000+ tokens**，严重抬高首字延迟与成本并稀释触发准确率。 |
| **G3 运行时表现完全盲区** | `SkillStats` 仅记录 `pullCount`、`showCount`、`lastPulledAt` 三个分发读计数（`core-ai-server/src/main/java/ai/core/server/domain/SkillStats.java:13-22`）；服务端 `ServerSkillTool` 与运行在 CLI/Desktop 本地进程的 `SkillTool` 均无触发上报、无脚本报错归因，也没有执行受阻反馈通道。 | 平台只知道哪个 Skill 被下载了，完全不知道它在实际对话中是否被触发、加载后脚本是否因环境/参数过期高频失败、作者何时需要介入修复。 |
| **G4 评测停留在静态校验且评估底座暂不支持带技能运行** | 门禁侧 `SkillEvalRule` 仅静态校验 `eval/eval.json` 的 Schema 和 7 个维度存在性（`SkillEvalRule.java:15-38`）；而评估模块当前 `EvalEnums.Profile` 仅有 `OFFLINE_TEXT`（`EvalEnums.java:45-47`），`EvalSnapshotBuilder.requireOfflineCapable()` 显式拒绝含 `tools / skills / subagents / datasets / sandbox` 的 Agent（`EvalSnapshotBuilder.java:140-152`），`EvalEnums.GraderKind` 仅有确定性断言无盲评裁判（`EvalEnums.java:57-59`），现成可复用的是配对统计器 `EvalComparator`（`EvalComparator.java:19-49`）。 | 作者为过门禁容易编写凑数静态 JSON；要跑完整的工具型 Skill 消融实验，必须分阶段推进并与评估模块的隔离沙箱 Profile 协同落地，不能假定现成可调。 |
| **G5 多端技能层级碎片化与托管双轨** | `CliAgent.skillConfig()` 实际按 `workspace=50`、`plugin / plugin-store=75`、`user=100` 装配（`CliAgent.java:266-288`、`PluginSkillRoots.java:24-42`），而面板 `LocalSkills.list()` 仅扫 `workspace` 与 `user`（`LocalSkills.java:54-61`）；Desktop 另有独立 `.core-ai-desktop.json` 托管体系（`core-ai-desktop/src/main/skills/managedSkill.ts:8`）；缺少面向用户业务仓库的声明式版本锁定文件。 | 同一业务仓库在不同开发者的 CLI、Desktop 与云端 Sandbox 中加载到的技能集合不一致；同时 CLI `.skill-hub.json` 与 Desktop `.core-ai-desktop.json` 缺少统一的升降级与离线协同规范。 |

### 1.3 核心建设目标与非目标

**核心目标：**

1. **宽进严晋（Tiered Governance）**：建立 `IMPORTED / DOMAIN / CORE / ALWAYS_ON` 四级模型与四套独立策略作用域，让业务 `DOMAIN` 技能低门槛发布，核心与全局常驻技能经严格门禁与实测晋升。
2. **Token 级预算与受控按需发现（Scalable Discovery）**：基于 `Tokenizer.tokenCount()` 将常驻单技能描述收敛至 `≤ 120 tokens` 黄金区间；严格保留 `scoped(allowedIds)` 授权不变式，为大技能池提供只读、不越权的 `search_skills` 发现通道。
3. **跨端可观测与自愈（Telemetry & Papercuts）**：打通服务端沙箱与 CLI/Desktop 托管技能的原子增量遥测，按精确能力/路径归因脚本错误，建立带去重与状态机的 Papercut 摩擦闭环。
4. **分步消融实证（P3a / P3b Ablation）**：先落地真实会话脱敏采样与纯指令配对评测（P3a），待评估侧沙箱 Profile 就绪后接通完整工具链消融与盲评（P3b）。
5. **跨端协同（Declarative Sync & Unified Managed Protocol）**：基于真实优先级体系支持业务仓库 `skills.json` 声明同步，并对齐 CLI 与 Desktop 托管技能协议。

**明确非目标：**

- **不在同步发布请求（HTTP 写入链路）中实时执行大模型评测**：评测均为异步任务，绝不阻塞日常上传与保存。
- **不破坏“未挂载技能不可被 Agent 直接执行”的安全边界**：目录检索绝不自动赋权或静默注入会话 `allowedIds`。
- **不在 MongoDB 新增任何业务集合或部署期迁移写入**：严格遵守 `design-mongo-decommission.md:99` 观察期红线，所有新增持久化表以 PostgreSQL 为唯一权威存储。
- **不赋予 Agent 自动修改线上 `SKILL.md` 的权限**：Papercut 仅产出待审核工单。

---

## 2. 总体闭环架构

```mermaid
flowchart TD
    A["作者上传 / 编辑 / 外部仓库同步"] --> B["SkillPublishService + SkillQualityGate (按 4 套 skill:tier:* 独立策略校验)"]
    B -->|"IMPORTED 基础安全检查"| I0["IMPORTED 外部技能 (仅显式挂载可用，不进检索池)"]
    B -->|"DOMAIN 基线门禁通过"| C["DOMAIN 业务技能池 (本 namespace 可检索 / 显式挂载)"]
    B -->|"CORE / ALWAYS_ON 严苛门禁"| D["CORE 核心池 & ALWAYS_ON 基线池 (≤10 项保底常驻)"]

    I0 --> E["Agent 会话运行 (Server Sandbox / CLI / Desktop)"]
    C --> E
    D --> E

    E -->|"Server 直接计数 + CLI/Desktop 批量上报"| F["PG skill_runtime_stats (原子增量 + 精确路径归因)"]
    E -->|"report_skill_papercut (会话限流 + 服务端去重)"| G["PG skill_papercuts (OPEN -> RESOLVED / IGNORED)"]

    F --> H["健康度看板 & 授权脱敏会话采样 (P3a)"]
    G --> H

    H -->|"P3a 离线配对 / P3b 沙箱消融 + 盲评"| I["EvalComparator / SkillAblationReceipt (绑定 packageDigest)"]
    I -->|"人类平台 Admin 审批"| J["等级晋升与降级治理 (DOMAIN <-> CORE <-> ALWAYS_ON)"]
    J --> D
    J --> C
```

---

## 3. 核心设计一：四级分层治理（Tiered Governance）

### 3.1 四个等级的定义、独立作用域与权限边界

针对现行 RBAC 仅存在 `skill.view` / `skill.manage` / `agent.quality.manage`（`PermissionCodes.java:20, 44-45`）且**不存在 Namespace Owner 角色实体**的源码事实，首版等级治理严格依托既有角色与人类平台管理员校验（`SkillQualityPolicyService.java:320-325`）：

| 等级（`SkillTier`） | 定位与影响半径 | 发布与等级变更权限 | 独立策略作用域（`scope`） | 运行时可见与装载边界 |
|---|---|---|---|---|
| `IMPORTED` | 第三方 Git 仓库同步或 Marketplace 安装的外部技能 | 具备 `skill.manage` 的用户导入时自动标记；不可直接晋升为 `ALWAYS_ON` | `skill:tier:imported` | **仅显式绑定后可见**；不进入跨会话检索池，不自动全局常驻 |
| `DOMAIN` | **自研默认等级**。团队或个人上传的业务工作流、脚本技能 | 具备 `skill.manage` 的作者创建与更新 | `skill:tier:domain` | 显式绑定时常驻；开启发现时仅对**同 namespace** 会话可检索 |
| `CORE` | 跨团队复用的高质量核心技能（如 `preset-skills` 7 项内置技能、跨部门标准工具流） | **仅人类平台管理员**（`@PermissionsRequired(AGENT_QUALITY_MANAGE)` + `requireAdmin`）可晋升或降级 | `skill:tier:core` | 开启发现时对全平台可检索（排序享微幅同分加权） |
| `ALWAYS_ON` | 全平台默认常驻基线技能（当前真实存量如 `browser-use`、`core-ai-cli-manual`，总数硬限 `≤ 10`） | **仅人类平台管理员**可授予或撤销 | `skill:tier:always-on` | 服务端新建会话保底常驻（预留槽位），CLI `skill sync` 默认对齐 |

### 3.2 四套独立策略矩阵与对旧门禁契约的显式取代

#### 3.2.1 架构决策：显式取代“单层策略只能增加约束”假设（响应 R-06）

在 `design-skill-publish-quality-gate.md:251-253` 中，当时仅设计了单一服务器级策略 `skill:server`，并假设“平台底线包含 `name/metadata/eval 结构`，后续组织级策略只能增加约束”。实践证明，将重型 `eval/eval.json`（7 维齐全）与 5 大固定章节作为所有草稿/业务小技能的首发硬阻断，会直接扼杀 `DOMAIN` 级技能供给，同时迫使第三方导入走向 `exempted=true` 全裸奔。

**本设计作出明确架构决策（计入 §10 D-01）：显式取代 `design-skill-publish-quality-gate.md:251` 中“全平台仅单一严苛基线且只增不减”的条款**，改为**按影响半径分层的四级基线**：
- **全平台不可放松的安全与身份真底线**（覆盖所有自研技能）：`PACKAGE_HYGIENE`、`NAME_IDENTITY`、`LINK_REACHABILITY`、`PERMISSION_DECLARATION`、`METADATA_REQUIRED`、`DESCRIPTION_TRIGGER_SCOPE`；
- **高等级质量与可回归契约**（`CORE` 与 `ALWAYS_ON` 强制 `BLOCK`、`DOMAIN` 降为显著 `WARN`）：`PROGRESSIVE_DISCLOSURE`（5 大章节完整度）、`EVAL_DATASET`、`DESCRIPTION_BUDGET` 阻断线。
- **影响面**：存量已发布技能不受破坏（下次编辑时按所属 Tier 校验）；旧 `skill:server` 头指针停用归档，不再作为运行时读取源。

#### 3.2.2 规则粒度对齐与全部 12 条内置规则默认矩阵（响应 R-01、R-17）

由于单个 `SkillQualityPolicyRevision` 中每条 `ruleId` 只能绑定唯一 `QualityEnforcement`（`SkillQualityPolicyService.java:104-109, 267-280`），原 `SkillDisclosureRule`（`SkillDisclosureRule.java:15-61`）混装了“包内断链/外链检查”与“5 大章节存在性检查”，无法在 `DOMAIN` 级同时表达“断链 `BLOCK`、缺章节 `WARN`”。因此将其拆分为两条职责单一的规则（`SKILL.LINK_REACHABILITY` + `SKILL.PROGRESSIVE_DISCLOSURE`），连同新增的 `SKILL.DESCRIPTION_BUDGET` 及既有全部内置规则（共 **12 条**）定义四套独立初始矩阵如下：

| 序号 | 规则 Key（对应实现类） | `skill:tier:imported` | `skill:tier:domain` | `skill:tier:core` | `skill:tier:always-on` |
|---|---|---|---|---|---|
| 1 | `SKILL.PACKAGE_HYGIENE` (`SkillPackageHygieneRule`) | **BLOCK** | **BLOCK** | **BLOCK** | **BLOCK** |
| 2 | `SKILL.NAME_IDENTITY` (`SkillNameIdentityRule`)* | **BLOCK**（repo 目录名差异内部转 WARN） | **BLOCK** | **BLOCK** | **BLOCK** |
| 3 | `SKILL.LINK_REACHABILITY` (*自 `SkillDisclosureRule` 拆出：断链/外链*) | **WARN** | **BLOCK** | **BLOCK** | **BLOCK** |
| 4 | `SKILL.PERMISSION_DECLARATION` (`SkillPermissionRule`) | **WARN** | **BLOCK** | **BLOCK** | **BLOCK** |
| 5 | `SKILL.PERMISSION_UNUSED` (`SkillPermissionUnusedRule`) | **SHADOW** | **WARN** | **WARN** | **WARN** |
| 6 | `SKILL.METADATA_REQUIRED` (`SkillMetadataRule`) | **WARN** | **BLOCK** | **BLOCK** | **BLOCK** |
| 7 | `SKILL.VERSION_BUMP_REPO` (`SkillVersionWarningRule`，仅 repo 生效) | **WARN** | **SHADOW**（非 repo 自动 PASS） | **SHADOW** | **SHADOW** |
| 8 | `SKILL.DESCRIPTION_TRIGGER_SCOPE` (`SkillDescriptionRule`) | **WARN** | **BLOCK** | **BLOCK** | **BLOCK** |
| 9 | `SKILL.DESCRIPTION_BUDGET` (*新增：Token 预算，见 §4.1*) | **SHADOW** | **WARN** (`>120 tok`) | P1: **WARN** / P2: **BLOCK** (`>250 tok`) | P1: **WARN** / P2: **BLOCK** (`>120 tok`) |
| 10 | `SKILL.PROGRESSIVE_DISCLOSURE` (`SkillDisclosureRule`：5 大章节完整度) | **SHADOW** | **WARN**（详情页显著横幅提示） | **BLOCK** | **BLOCK** |
| 11 | `SKILL.UNREFERENCED_REFERENCE` (`SkillUnreferencedReferenceRule`) | **SHADOW** | **WARN** | **WARN** | **WARN** |
| 12 | `SKILL.EVAL_DATASET` (`SkillEvalRule`) | **SHADOW** | **WARN**（详情页显著横幅提示） | **BLOCK** | **BLOCK** |

*\*注：`SkillNameIdentityRule.java:32` 增加与 `SkillMetadataRule.java:52` 一致的来源判断——当 `candidate.isRepoSource()` 时，非法 `name` 格式仍返回 `FAIL (BLOCK)`，而 `directoryName != name`（多根插件仓库常见布局）返回 `PASS + WARN issue`，确保合法第三方多目录技能不被目录名误杀。*

**独立头指针与安全回退规则（严禁回退 `skill:server`）：**
- 启动时 `SkillQualityPolicyService.seed()` 幂等写入 4 条 `SkillQualityPolicyRevision`（使用 `app.skill_quality_policy_revisions` 全局递增 `revision` 序号，兼容 `V44__skill_quality_rules.sql:27` 唯一索引）及 4 条 `SkillQualityPolicyHead`（`id = scope`，利用 `V44__skill_quality_rules.sql:37` 的 `skill_quality_policy_heads_scope_idx`）。
- `SkillQualityGate.evaluate(candidate)` 根据 `candidate.targetTier`（新建自研默认 `DOMAIN`，`REPO` 默认 `IMPORTED`，更新已有技能取 `existing.tier`）读取对应 `scope` 的 `ActivePolicy`。
- **回退铁律**：当单测无 Store 或运行期某 Tier 的策略头意外缺失时，**直接回退上表该 `SkillTier` 在代码内编译的默认 Enforcement 映射，严禁回退旧 `skill:server`**，彻底杜绝因回退把 `DOMAIN` 或 `IMPORTED` 卡死在最严规则上的事故。

#### 3.2.3 规则与管理面实际改造工作量（响应 R-09）

本特性**需要明确的服务端与前端配套改造**（并非零引擎改动），范围如下：
1. **门禁与规则代码**：移除 `SkillQualityGate.java:81` 对 `isRepoSource()` 的无条件豁免短路；拆分 `SkillDisclosureRule`；调整 `SkillNameIdentityRule` 对 `REPO` 目录名的处理，以及修正 `SkillMetadataRule.java:52`（当 `IMPORTED` 绑定 `WARN` 时缺字段返回可观测 WARN issue）。
2. **多 Scope 策略服务与存储**：`SkillQualityStore` 增加 `listPolicies(String scope)`；`SkillQualityPolicyService` 的 `active(String scope)`、`createPolicy(String scope, ActivateCommand, userId)`、`retireRule()`（遍历 4 个活跃 head 移除退役规则并各自生成新 revision）均改为显式接收 `scope`，每个 `scope` 独立维护 `expectedGeneration` CAS 防并发覆盖。
3. **管理 API 与前端改造**：`SkillQualityAdminWebService.policies()` 与 `activatePolicy()` 增加 `scope` 参数；前端 `core-ai-frontend/src/api/quality.ts:274-303` 与 `SkillQualityList.tsx` 顶部新增 4 个 Tier Scope 切换 Tab（`DOMAIN / CORE / ALWAYS_ON / IMPORTED`），支持按等级独立查看修订历史与调整规则 `BLOCK / WARN / SHADOW`。

### 3.3 等级晋升、保级与降级规则

1. **`DOMAIN -> CORE` 晋升校验**：
   - 仅人类平台管理员可调用 `PUT /api/admin/skills/:id/tier`；
   - 以目标等级 `CORE`（`skill:tier:core`）对当前存储内容重新构建 `SkillPublishCandidate` 并执行 `gate.evaluate()`，结果必须为 `PASSED`（若缺少 `eval/eval.json` 或 5 大章节，直接返回 `422 SKILL_QUALITY_REJECTED` 及完整缺失报告）；
   - P3b 启用消融门槛后，额外校验 `entity.lastAblationReceipt` 非空且 `receipt.packageDigest.equals(entity.digest)`（见 §6.3）。
2. **`CORE -> ALWAYS_ON` 晋升校验**：
   - 满足 `CORE` 全部条件，且在 `skill:tier:always-on` 下 `PASSED`（其中 `Tokenizer.tokenCount(description) <= 120`）；
   - 全局处于 `ALWAYS_ON` 的技能数 `< MAX_ALWAYS_ON_SKILLS`（**默认上限 `10` 个**，全局 `ALWAYS_ON` 描述总预算 `<= 1,000 tokens`），超限返回 `409 ALWAYS_ON_QUOTA_EXCEEDED`。
3. **更新保级与降级**：
   - 已处于 `CORE` 或 `ALWAYS_ON` 的技能在编辑器保存或 `skill push` 更新时，按其当前高等级 `scope` 执行门禁；不达标则拒绝本次更新，线上已验证版本保持不变。
   - 平台管理员可随时将 `ALWAYS_ON / CORE` 降级回 `DOMAIN`（需填写 `reason` 并写审计记录），新会话立即停止默认常驻。

### 3.4 `IMPORTED` 仓库同步的永久失败隔离语义（响应 R-15）

当前 `SkillRepoSyncJob`（`SkillRepoSyncJob.java:68-82`）与 `SkillRepoSyncBackoff`（`SkillRepoSyncBackoff.java:17-53`）按 `repoUrl` 粒度对任何异常做 `30m -> 4h` 退避重试。启用 `skill:tier:imported`（`PACKAGE_HYGIENE = BLOCK`、非法 `name = BLOCK`）后，若不区分异常类型，单个违规技能不仅会每 4 小时无限重试刷日志，还会连坐阻塞同一 `repoUrl` 下其余合规技能的同步。

为此在 `SkillRepoSyncJob` 与 `SkillRepoConfig` 中明确拆分两类失败语义：

1. **网络 / Git 瞬态错误（克隆超时、远端 5xx、认证临时失效）**：保留既有按 `repoUrl` 的指数退避（`30m -> 1h -> 2h -> 4h` 上限）。
2. **质量门禁确定性拒绝（捕获 `SkillQualityGateException` 且 `gateResult == REJECTED`）**：
   - **不触发 `repoUrl` 级退避**，同仓库内其他合规技能继续正常同步与安装；
   - 在该技能自身的 `SkillRepoConfig`（若首次导入即失败则记录在仓库同步结果报告中，不创建半成品无主记录；若存量技能更新失败则保留旧版可用内容）写入 `lastSyncStatus = "REJECTED"`、`lastRejectedCommitHash = commitHash`、`lastSyncError = summary(report)`；
   - **同 Commit 永久短路（零重试）**：后续调度周期内，若检测到远端该仓库最新 commit 仍等于 `lastRejectedCommitHash`，直接跳过该技能评估（计入 `permanentlyRejected` 指标，不打重复 `WARN` 日志）；
   - **恢复路径**：① 上游仓库推送新 commit 修复违规项后自动恢复评估；或 ② 平台管理员在质量白名单页面将该 `qualifiedName` 加入豁免列表后点击手动 `Sync`。

---

## 4. 核心设计二：Token 上下文预算与受控动态发现

### 4.1 基于 `Tokenizer.tokenCount()` 的描述预算规则（`SKILL.DESCRIPTION_BUDGET`）

字符长度在多语言下无法衡量真实上下文成本（如 360 个汉字在 BPE 分词下可达 250–400 tokens）。因此统一复用仓库核心模块已有的 `Tokenizer.tokenCount(String text)`（`core-ai/src/main/java/ai/core/document/Tokenizer.java:47`，基于 `jtokkit` `CL100K_BASE`，与 `TokenEstimator.java:31` 及网关计费估算口径完全一致）：

- **DoS 字符硬护栏（分词前检查）**：保留 `description.length() > 4096` 字符直接 `FAIL (DESCRIPTION_CHARS_EXCEEDED)`，防止超大恶意字符串消耗分词 CPU。
- **Token 预算分级阈值**：
  - **`<= 120 tokens`**（英文约 450–500 字符，中文约 80–120 字）：`PASS`（黄金区间，覆盖 `一句话能力 + Use when + Scope/Not for`）。
  - **`121 – 250 tokens`**：
    - `DOMAIN` / `CORE` 返回 `WARN (DESCRIPTION_VERBOSE)`，附上实测 token 数与精简建议；
    - `ALWAYS_ON` 在 P1 返回 `WARN`，P2 起返回 `FAIL (ALWAYS_ON_BUDGET_EXCEEDED)`。
  - **`251 – 500 tokens`**：
    - `DOMAIN` 返回 `WARN`；
    - `CORE` 在 P1 返回 `WARN`，P2 起返回 `FAIL (CORE_BUDGET_EXCEEDED)`。
  - **`> 500 tokens`**：P2 起对 `DOMAIN` 返回 `FAIL`（P1 期间全量仅以 `WARN / SHADOW` 运行，确保现有中文长描述技能在 P2 检索工具上线前平滑过渡，见 §9 P1 边界）。

### 4.2 常驻槽位预留、受控检索池与严格授权隔离（响应 R-02、R-04、R-19、R-20、R-24）

#### 4.2.1 常驻槽位预留与 `ALWAYS_ON` 配额自洽（响应 R-04）

严格区分 **“同名覆盖优先级（决定同名选谁，见 §7.1）”** 与 **“常驻槽位分配（决定谁进首轮 `<available_skills>`）”**：

- 设单会话内联常驻上限 **`PINNED_SKILL_CAP = 25`**，全局 **`MAX_ALWAYS_ON_SKILLS = 10`**（总常驻基线开销封顶 `<= 1,200 tokens`）。
- **常驻槽位分配顺序（仅从当前会话已授权集合 `allowedIds` / 本地有效集合中选取）**：
  1. **槽位 1–10（基线保底区）**：当前激活的平台 `ALWAYS_ON` 技能（至多 10 个，**永不被业务技能挤出**）；
  2. **槽位 11–25（会话工作区，至少 15 个槽位）**：按 `会话手动 loadSkills 添加 -> AgentDefinition 显式绑定 -> 本地 workspace / skills.json 声明 -> plugin / user` 顺序填入；
  3. **溢出区（当会话已授权技能总数 `> 25` 时）**：第 26 个及之后的**已授权技能**不内联进 `use_skill` 描述，自动转为通过 `search_skills` 在本会话已授权集合内检索后直接 `use_skill` 加载。

#### 4.2.2 跨池发现的可见性边界与“检索不产生授权”铁律（响应 R-02）

现有 `MongoSkillProvider.scoped(allowedIds)`（`MongoSkillProvider.java:14-18`）与 `SessionSkillManager.initSkillState()`（`SessionSkillManager.java:178-189`）确立了核心安全不变式：**Agent 只能加载显式挂载到当前会话的技能**；且 `SkillService.resolveAccessibleSkills()`（`SkillService.java:415-426`）并不做跨租户/用户过滤。为防止 `search_skills` 破坏该不变式，定义严格规则：

1. **默认不开启跨池发现**：普通 Agent 若未显式开启 `allowCatalogSkillSearch = true`（默认 `false`），当已挂载技能 `<= 25` 时根本不注册 `search_skills`；`> 25` 时 `search_skills` **仅检索本会话 `allowedIds` 内部溢出的已授权技能**。
2. **显式开启 Hub 目录发现时的严格范围过滤**：
   - 仅检索 **`tier == CORE` 的技能** ∪ **与当前 Agent / 会话同 `namespace` 的 `tier == DOMAIN` 技能**（同时经过 `SkillHubAccessPolicy.canView()` 校验）；
   - **`tier == IMPORTED` 技能一律禁止进入跨池检索结果**，只能由用户在配置中显式绑定后使用。
3. **检索绝不等于授权（Discovery != Grant）**：
   - `search_skills` 只从内存目录返回只读摘要：`qualifiedName`、`description`、`tier`、`attached`（布尔值，标识是否已在当前会话 `allowedIds` 中）及声明的 `requiredCapabilities`；**绝不修改 `SessionSkillState.allowedIds`，也绝不赋予任何 SDK 权限**。
   - 若命中项 `attached == true`：模型可直接调用 `use_skill(qualifiedName)` 加载正文。
   - 若命中项 `attached == false`：返回文案明确提示 `"Not attached to this session. Ask the user to attach '<qualifiedName>' before calling use_skill."`；若模型仍强行调用 `use_skill`，`ServerSkillTool` 因不在 `allowedIds` 中直接拒绝并返回**新增规划错误码 `SKILL_NOT_ATTACHED`**（*注：此为 P2 待实现提案；v0.1 误引用的 `SKILL_ASSIGNMENT_REQUIRED` 在当前源码中并不存在，已予纠正*），同时通过 `CustomEventEmitter` 向前端推送一张“请求挂载技能 `<qualifiedName>`（含依赖预览）”提示卡，必须由人类用户点击确认调用 `POST /api/sessions/:id/skills:load` 完成挂载后，下一轮方可使用。

#### 4.2.3 与 `activate_tools` 的边界、打分校准及空快照降级保护（响应 R-19、R-20、R-24）

- **与 `activate_tools` 的职责边界（R-19）**：`ToolActivationTool`（`activate_tools`，`ToolActivationTool.java:20-33`）管理的是已注册在 `ToolRegistry` 中、处于 `discoverable && !llmVisible` 状态的**可执行函数工具（`ToolCall`）**，调用后将其提升为 `ToolExposure.DIRECT`；而 `search_skills` 检索的是**操作知识包（`SKILL.md` 目录摘要）**，不触碰 `ToolRegistry` 的工具暴露状态。两者目标对象与安全模型完全正交，不可混用。
- **排序加分校准（R-19）**：对照 `ToolSearchScorer.java:24-28`（`NAME_EQUALS_QUERY = 100`、`SERVER_NAME_CONTAINS_TOKEN = 50`、`TOOL_NAME_CONTAINS_TOKEN = 10`、`DESCRIPTION_CONTAINS_TOKEN = 2`）与 `SkillCatalogService.java:35-36`（`METADATA_HIT_SCORE = 5`、`ALLOWED_TOOL_HIT_SCORE = 5`），v0.1 拟定的 `+10` 过高（会让仅正文描述命中 1 词的 `CORE` 技能压过名称精确包含关键词的 `DOMAIN` 技能）。将初始值下调为 **`CORE_TIER_BONUS = 3`**（仅在同分或单次弱描述命中时优先推荐 `CORE`，绝不压倒名称命中 `+10` 或元数据命中 `+5`），并在 P2 通过 30 组标注查询集验证 Top-3 准确率后作为可配置常量固化。
- **Namespace 分散策略（R-20）**：`search_skills(query, namespace?)` 直接复用 `SkillCatalogService.search()`（`SkillCatalogService.java:73-95`）：未指定 `namespace` 时保留每 namespace 最多 `3` 条（`MAX_SKILLS_PER_NAMESPACE = 3`）round-robin 填充至 `limit = 8`，并在返回头部附带命中 `namespaces (name, matchedCount)` 列表；当模型需在特定业务域深挖时，二次传入 `namespace` 参数即可自动放开单 namespace 条数上限（`SkillCatalogService.java:92`）。
- **目录空快照降级保护（R-24）**：当前 `SkillCatalogService.loadSnapshot()`（`SkillCatalogService.java:130-140`）在数据库查询异常时静默返回空 `Snapshot(List.of())`，会导致检索误报“无匹配技能”。P2 改造为 **Stale-While-Error + 显式降级态**：① 若内存中已有上一版非空快照，刷新失败时保留旧快照继续服务并记录 `lastRefreshFailedAt` 指标；② 若冷启动首次加载即失败且无快照可用，标记 `Snapshot.degraded = true`，`search_skills` 明确返回 `"Skill catalog is temporarily unavailable due to a server refresh error; proceed with currently attached skills."`，不再伪装成零命中。

---

## 5. 核心设计三：跨端运行时遥测与 Papercut 自愈闭环

### 5.1 服务端 + 客户端遥测链路、原子增量与精确归因（响应 R-07、R-08）

#### 5.1.1 两条采集通路（覆盖 Server Sandbox 与本地 CLI/Desktop）

由于 `ServerSkillTool` 运行在服务端，而 `SkillTool` 运行在 CLI / Desktop 本地进程（`SkillTool.java:28`），必须同时设计两条汇入通路：

1. **服务端直采通路**：`ServerSkillTool`、`ReadSkillResourceTool` 与沙箱工具执行观察器直接向本节点内存聚合器投递事件（已知确切 `skillId` 与 `digest`）。
2. **CLI / Desktop 客户端批量上报通路（新增 `POST /api/skill-hub/telemetry:batch`）**：
   - **上报范围与本地身份映射（保护纯本地隐私）**：本地技能无服务端 `skillId`。客户端仅在满足以下全部条件时才纳入上报队列：① 用户已登录且配置了 `serverUrl`（且未关闭遥测开关 `CORE_AI_SKILL_TELEMETRY=false`）；② 该技能目录存在 `.skill-hub.json`（`SkillHubMarker.java:25`）且 `normalizeServer(marker.server)` 与当前连接 Server 一致，或命中已同步的平台托管技能。上报载荷使用 **`(qualifiedName, packageDigest)`** 作为身份键，服务端接收后通过 `SkillCatalogService` 映射为 `(skillId, packageDigest)`；**用户纯本地自建、未关联 Hub 的私有技能一律不上报**。
   - **批量、重试与离线立即丢弃策略**：CLI/Desktop 在进程内存中按 `(qualifiedName, packageDigest)` 聚合计数，每 **60 秒**或会话正常结束时异步发送一次（单批最多 `50` 条汇总项，HTTP 超时硬限 `1.5s`，不阻塞 CLI 进程退出）。**未登录、离线、网络超时或返回 4xx/5xx 时立即丢弃该批内存计数，不写本地磁盘重试队列、不做跨进程重传**（遥测是统计趋势信号而非计费账单，宁可少量丢点也绝不阻塞本地终端或制造磁盘垃圾）。
   - **鉴权与幂等去重**：接口要求 `@PermissionsRequired(PermissionCodes.SKILL_VIEW)`（支持登录态与个人 API Key）；每批携带客户端生成的 `batchId`（UUIDv4）与单批增量上限校验（如单会话单技能 `invokeDelta <= 100`，防恶意刷数），服务端在 PG 轻量去重表 `app.skill_telemetry_batches (batch_id PRIMARY KEY, expires_at TIMESTAMPTZ)` 中做 `INSERT ... ON CONFLICT DO NOTHING`，24 小时内重复 `batchId` 直接幂等忽略。

#### 5.1.2 多副本安全的 PG 原子增量写入

摒弃 `PgSkillStore.recordPull()` 中 `SELECT ... FOR UPDATE` 锁整行 JSONB 的重写法（`PgSkillStore.java:187-209`），新增专用关系表 `app.skill_runtime_stats`，每个 Server 副本每 **10 秒**将本进程内存缓冲的增量通过单条无锁原子 upsert 刷入 PostgreSQL：

```sql
INSERT INTO app.skill_runtime_stats (
    skill_id, package_digest, invoke_count, resource_read_count,
    materialize_fail_count, attributed_script_calls, attributed_script_errors,
    last_invoked_at, updated_at
) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now())
ON CONFLICT (skill_id, package_digest) DO UPDATE SET
    invoke_count             = app.skill_runtime_stats.invoke_count + EXCLUDED.invoke_count,
    resource_read_count      = app.skill_runtime_stats.resource_read_count + EXCLUDED.resource_read_count,
    materialize_fail_count   = app.skill_runtime_stats.materialize_fail_count + EXCLUDED.materialize_fail_count,
    attributed_script_calls  = app.skill_runtime_stats.attributed_script_calls + EXCLUDED.attributed_script_calls,
    attributed_script_errors = app.skill_runtime_stats.attributed_script_errors + EXCLUDED.attributed_script_errors,
    last_invoked_at          = GREATEST(app.skill_runtime_stats.last_invoked_at, EXCLUDED.last_invoked_at),
    updated_at               = now();
```

#### 5.1.3 脚本与 SDK 调用的精确归因规则（响应 R-08）

一个会话可能同时挂载多个 Skill，且 Agent 也会执行与任何 Skill 无关的普通业务脚本。为避免无关报错污染技能健康度，严格定义三类归因口径（字段名由模糊的 `post_load_script_*` 修正为 `attributed_script_*`）：

1. **SDK 能力调用归因**：通过 `SkillCapability`（`SkillTool.java:172-181` / `SessionSkillManager.java:160-171`）贡献关系归因——仅当被调能力在当前会话中由对应已挂载技能声明贡献时，计入该技能的 `attributed_script_calls / attributed_script_errors`（多技能共同贡献同一能力时各自计数）。
2. **Shell / Python 脚本调用归因**：仅当 `run_bash_command` / `run_python_script` 的命令文本或执行目录**显式包含该技能的物化根路径**（服务端沙箱为 `/skill/<name>`，见 `ServerSkillTool.java:34, 111`；本地为规范化后的 `skill.getSkillDir()`）时，才归因到该技能。
3. **无法归因桶（Unattributed Bucket）**：凡不命中上述两条确定性证据的普通命令执行或报错，一律归入会话级监控指标 `session_unattributed_script_errors`，**绝不写入任何 `skill_runtime_stats` 行**。同时明确：报错率飙升仅触发技能详情页健康度告警横幅与管理员巡检提示，**绝不触发无人值守自动降级**。

### 5.2 Papercut 摩擦上报、服务端去重与状态机（响应 R-23、§11.5 Q6）

1. **采集工具 `report_skill_papercut` 与可上报范围**：
   - **支持所有已挂载技能上报（采纳 Q6 评审建议）**：只要目标 `skill_name` 存在于当前会话的有效技能集合中（包括 `ALWAYS_ON` 默认挂载、Agent 预绑定、或本会话已 `use_skill` 的技能，通过 `SkillRegistry.find(skill_name)` 校验），均允许上报；不在当前会话集合中的技能名直接拒绝。
   - 结构化参数：`skill_name`（必填）、`category`（`BROKEN_COMMAND / MISSING_PERMISSION / OUTDATED_DOC / AMBIGUOUS_STEP / PLATFORM_INCOMPATIBLE`）、`summary`（必填，`10–200` 字符）、`observed_error`（可选，`<= 1000` 字符，经服务端脱敏器清洗后存储）、`suggested_fix`（可选，`<= 500` 字符）。
   - 单会话限流：同一 `sessionId + skillId` 最多接受 **2 次**调用。
2. **服务端指纹去重（防同类报错淹没看板）**：
   - 计算去重键 `dedup_key = sha256(skillId + ":" + packageDigest + ":" + category + ":" + normalizeSummary(summary))`（归一化小写、去标点与多余空白）；
   - 若同一 `(skill_id, dedup_key)` 已存在处于 `OPEN` 状态的记录，则**不新建行**，而是原子执行 `occurrence_count = occurrence_count + 1`、更新 `last_seen_at = now()` 及最新一条 `latest_observed_error`（上限封顶 `occurrence_count` 不溢出）；若原记录已处于 `IGNORED`，保持 `IGNORED` 仅静默递增计数；若原记录为旧 `packageDigest` 的 `RESOLVED`，因新版本 `packageDigest` 不同会自动生成新 `dedup_key` 重新打开。
3. **完整状态机与操作权限边界**：
   - 状态转换：`OPEN -> RESOLVED`（已发新版本或确认修复）、`OPEN -> IGNORED`（误报或环境自身问题）、`RESOLVED | IGNORED -> OPEN`（问题复现重新打开）。
   - **谁可修改状态**：仅限 **该技能所有者（`skill.userId.equals(callerUserId)` 且具备 `skill.manage` 权限）** 或 **人类平台管理员（`role == "admin"`）**；其他普通用户具备 `skill.view` 时仅可只读查看（`observed_error` 对非作者/非管理员隐藏原始会话 ID）。

---

## 6. 核心设计四：With/Without 消融评测（P3a / P3b）

### 6.1 评估底座现状对齐与 P3a / P3b 分步演进（响应 R-03）

核查当前 `core-ai-server` 评估模块源码：
- **已就绪可复用能力**：数据集版本化存储（`PgEvaluationStore`）、异步 Trial 调度骨架（`EvalSchedulerJob`）以及配对统计对比器 **`EvalComparator`**（`EvalComparator.java:19-49`，内置 `paired-case-bootstrap/v1`、2,000 次重采样置信区间、胜/平/负与硬退步统计）。
- **尚未就绪的前置缺口**：`EvalEnums.Profile` 目前仅有 `OFFLINE_TEXT`（`EvalEnums.java:45-47`），`EvalSpecService.parseProfile()` 拒绝其它 profile（`EvalSpecService.java:168-171`），`EvalSnapshotBuilder.requireOfflineCapable()` 显式阻断携带 `tools / skills / subagents / datasets / sandbox` 的 Agent（`EvalSnapshotBuilder.java:140-152`），且 `EvalEnums.GraderKind`（`:57-59`）仅有 `EXACT / CONTAINS / REGEX / JSON_ASSERTION` 四种确定性断言，尚无盲评模型裁判。

因此删除 v0.1 中不存在的 `EvaluationMode = SKILL_ABLATION` 表述，将消融评测务实拆分为两个子阶段：

| 子阶段 | 前置依赖 | 覆盖技能类型与交付范围 | 产出价值 |
|---|---|---|---|
| **P3a：真实会话脱敏采样 + 离线文本配对评测** | **无外部阻塞**（直接基于现有 `OFFLINE_TEXT` + `EvalComparator`） | 1. **会话首轮 Prompt 脱敏采样工具**（合规边界见 §8.6），一键构建遵循“80% 真实历史输入 + 15% 边界回归 + 5% Golden”的评估集；<br>2. 针对**纯提示词/规范型技能**（如 `preset-skills` 7 项镜头/分镜提示词技能、代码审查规范技能，无脚本/MCP 依赖），将技能正文作为受测候选配置与无技能基线跑两组 `OFFLINE_TEXT` Run，直接调用 `EvalComparator.compare()` 产出确定性断言配对报告。 | 先把评测数据集从“手写假数据”升级为真实业务分布，跑通纯知识型技能的有/无增益对比。 |
| **P3b：隔离沙箱工具消融 + 去痕迹盲评器（Blind Judge）** | **强依赖 `design-agent-evaluation.md` 后续阶段落地**：<br>① 评估侧新增隔离沙箱/工具执行 Profile（放开 `EvalSnapshotBuilder.java:140-152` 的 `skills / tools / sandbox` 限制）；<br>② 评估侧新增受限模型评分器（无工具权限） | 1. 在同一冻结宿主 Agent 下自动编排 **Control Run（剔除目标 Skill）** 与 **Treatment Run（挂载目标 `Skill@packageDigest`）**；<br>2. 采集两组工具错误率、总轮数、Token 与端到端耗时差分；<br>3. **去痕迹 A/B 随机盲评**：送审前剥离轨迹中的 `use_skill` / `read_skill_resource` 调用帧与 `<skill>` 标签，随机打乱 A/B 顺序并做正反双向校验消除位置偏置；<br>4. 生成绑定 `packageDigest` 的 `SkillAblationReceipt` 联动 `CORE / ALWAYS_ON` 晋升。 | 量化证明复杂脚本/SDK 型技能的工具降错率与真实胜率，识别基座模型升级后已冗余的零增益技能。 |

### 6.2 `SkillAblationReceipt` 存储模型与 Digest 失效机制（响应 R-22）

1. **存储分层（不重复存大报告）**：
   - 完整的 Control Run、Treatment Run、逐题 Trial 轨迹与 `EvalBodies.ComparisonReport` 统一持久化在评估模块既有的 PostgreSQL 权威表（`app.eval_runs`、`app.eval_trials`，见 `PgEvalRunStore`）中；
   - `SkillDefinition.lastAblationReceipt` 仅内嵌保存轻量不可变凭证指针：
     - `baselineRunId` / `treatmentRunId`（关联 `app.eval_runs.id`，点击可在前端跳转查看逐题对比详情）
     - `packageDigest`（被测技能包精确 SHA-256 指纹）
     - `datasetFingerprint`、`pairedCases`、`meanDelta`、`ciLow`、`ciHigh`、`falseTriggerRate`、`toolErrorDeltaRatio`、`blindWinRate`、`evaluatedAt`。
2. **Digest 变更即失效（Strict Digest Binding）**：
   - 每当 `SkillPublishService.publish()` 写入新内容导致 `entity.digest` 变化时：数据库保留 `lastAblationReceipt` 字段供历史回溯，但在 API 视图 `SkillDefinitionView` 与晋升校验中动态计算 `ablationFresh = receipt != null && entity.digest.equals(receipt.packageDigest)`；
   - 一旦 `ablationFresh == false`，详情页标记凭证为 **`STALE（内容已变更，需重跑消融验证）`**；在 P3b 启用强制消融门槛后，持 `STALE` 凭证申请晋升 `CORE / ALWAYS_ON` 将返回 `422 ABLATION_RECEIPT_STALE`。
   - **P1/P2 过渡期规则**：在 P3b 上线前，晋升 `CORE / ALWAYS_ON` 仅强制校验对应 Tier 的质量门禁 `PASSED` 与配额上限，`lastAblationReceipt` 为可选加分项。

---

## 7. 核心设计五：多层配置合并、声明式同步与跨端托管

### 7.1 对齐真实代码层次：解耦“同名覆盖优先级”与“常驻装配顺序”（响应 R-10、R-04）

核查 `CliAgent.skillConfig()`（`CliAgent.java:266-288`）、`PluginSkillRoots`（`PluginSkillRoots.java:24-42`）与 `SkillRegistry`（`SkillRegistry.java:14, 27`）：`SkillRegistry` 的 `priority` **仅在两个 Provider 出现完全相同的 `qualifiedName`（或裸名回退查找）时决定谁覆盖谁（数值越小越优先）**，并不决定上下文常驻槽位谁先谁后。

因此严格在现有真实数值体系上平滑扩展，保留 `plugin` 与 Desktop `plugin-store` 层，绝不推翻既有 `50 / 75 / 100` 约定：

| `SkillRegistry` Priority | 来源标识（`source`） | 物理路径 / 注入机制 | 现状 / 新增 | 同名覆盖与基线保护语义 |
|---|---|---|---|---|
| `10` | `server-session` | `MongoSkillProvider.scoped(allowedIds)`（`MongoSkillProvider.java:125`，云端会话专用） | **已有** | 云端会话内唯一 Provider |
| `50` | `workspace` | `<workspace>/.core-ai/skills`（`CliAgent.java:271`，受 `core.ai.workspace.restricted` 控制） | **已有** | 项目手写技能覆盖插件与个人层同 `qualifiedName` 技能 |
| `60` | `repo-manifest` | `skills.json` 同步落盘的托管缓存目录 `~/.core-ai/repo-skills/<digest>/` | **P4 新增** | 低于工作区本地未提交手写目录（50），高于通用插件（75）与个人全局（100） |
| `75` | `plugin:<name>` / `plugin-store:<name>` | CLI 插件源与 Desktop 经 `CORE_AI_PLUGIN_SKILL_ROOTS` 注入的已授权插件包（`CliAgent.java:275-285`） | **已有** | 介于项目级与用户级之间；`PluginSkillRoots` 强制校验路径、64 位 hex digest 与 `grantEpoch` |
| `100` | `user` | `~/.core-ai/skills`（`CliAgent.java:273`，含 `skill pull`、Desktop 内置安装与平台 `ALWAYS_ON` 同步副本） | **已有** | 用户全局基础层 |

**平台基线技能（`ALWAYS_ON`）防覆盖保护规则（响应 R-10）：**
- 服务端 `ALWAYS_ON` 技能统一归属受保护系统命名空间（如 `builtin/*` 或管理员锁定的官方 namespace，普通非 Admin 用户禁止向 `builtin` 命名空间上传或创建同名技能）；
- 在本地 CLI / Desktop 装配时，若检测到 `workspace (50)` 或 `plugin (75)` 中存在与某 `ALWAYS_ON` 技能**完全相同的 `builtin/<name>`**，拒绝本地覆盖并打印明确安全告警；若仅裸名 `<name>` 相同但处于不同 namespace（如 `my-team/browser-use` vs `builtin/browser-use`），两者因 `qualifiedName` 不同在 `SkillRegistry` 中并存，且 `<available_skills>` 始终输出完整 `qualifiedName`（`SkillTool.java:53`），同时在 `LocalSkills` 面板提示存在同名技能需按完整限定名调用。

### 7.2 仓库级声明文件 `skills.json` 与 `.gitignore` 边界（响应 R-11）

核查本仓库 `.gitignore:55`：整行规则为 `.core-ai`（忽略整个目录本身；根据 Git 规范，父目录被忽略时仅追加 `!.core-ai/skills.json` 无法生效，除非改写父规则为 `.core-ai/*`），且 `core-ai` 自身源码仓库的官方技能源位于 `docs/skills/`（供 Desktop `npm run stage:skills` 打包，`core-ai-desktop/package.json:17`）。

**明确设计决策（计入 §10 Q8）：**
1. **声明文件标准位置定为业务仓库根目录 `core-ai-skills.json`（同时向后兼容读取未被忽略的 `.core-ai/skills.json`）**：放在仓库根 `core-ai-skills.json` 天然不受 `.core-ai` 目录级 `.gitignore` 规则屏蔽，开箱即可 `git add` 提交代码评审，同时文件名带 `core-ai-` 前缀避免与前端/通用项目配置撞名。
2. **`core-ai` 自身源码仓库不启用该文件**：本仓库内置技能继续以 `docs/skills/catalog.json` 与 `docs/skills/*/` 为唯一真源，保持 `.gitignore:55` 不变。
3. **锁定校验契约**：`core-ai-cli skill sync` 解析 `core-ai-skills.json` 中声明的 `qualifiedName` 与可选 `digest`；当指定了 `digest` 而远端 Hub 当前包的 `digest` 不匹配时（例如上游覆盖更新但仓库锁文件未升级），报明确 `DIGEST_MISMATCH` 错误并拒绝静默写入，防止供应链意外变更。

### 7.3 CLI 与 Desktop 统一托管技能协同协议（响应 R-13）

当前存在两套本地托管机制：① CLI `ManagedSkillProvisioner`（`ManagedSkillProvisioner.java:42, 165`）读写 `.skill-hub.json`（`SkillHubMarker.java:25`）并礼让 `.core-ai-desktop.json`；② Desktop `BuiltinSkills`（`BuiltinSkills.ts:1-276`）与 `CuaManager`（`CuaManager.ts:10`）通过 `managedSkill.ts:8` 在 `~/.core-ai/skills/<name>` 写入 `.core-ai-desktop.json` 管理 4 个随安装包内置的技能（`core-ai-cli-manual`、`browser-use`、`gui-automation`、`ocg`）。

为避免两套机制在引入服务端 `/api/skill-hub/always-on` 后互相踩踏，定义以下四条统一协同规则：

1. **宿主运行时绑定技能归 Desktop 权威管理，通用平台技能归 Hub 管理**：
   - `browser-use`（内嵌 CDP）、`gui-automation`（本地 `cua` 服务）、`ocg`（本地通道守护进程）与宿主二进制环境强耦合：在存在 `.core-ai-desktop.json` 时，**Desktop 打包版本始终具有本地目录所有权**，CLI `skill sync` / `ManagedSkillProvisioner` 继续严格保持 `isDesktopManaged() -> skip` 礼让逻辑（`ManagedSkillProvisioner.java:165-169`），绝不拿服务端通用版覆盖桌面端适配版。
   - 服务端下发的非宿主耦合 `ALWAYS_ON` 技能统一安装至命名空间子目录 `~/.core-ai/skills/<namespace>/<name>/`，写入 `.skill-hub.json`（新增可选字段 `"managed_by": "always_on"`），与 Desktop 顶层平铺目录 `~/.core-ai/skills/<name>/` 物理隔离，同时复用 `BuiltinSkills.coveredBy()`（`BuiltinSkills.ts:157-191`）避免重复安装。
2. **技能掉出服务端 `ALWAYS_ON` 列表时的处理**：
   - **绝不自动删除用户磁盘上的已安装目录**（防止用户已有脚本或离线任务突然断链）；
   - `skill sync` 仅移除 `.skill-hub.json` 中的 `"managed_by": "always_on"` 标记，将其平滑降级为普通已拉取的 `user` 层技能（用户可自行决定保留或执行 `skill remove`）；而在服务端新建的云端会话则立即停止自动注入该技能。
3. **本地修改保护（Never Clobber Local Edits）**：
   - 无论是 `.skill-hub.json`（比对 `LocalSkillScanner.digestOf()` 与 `marker.digest()`，`ManagedSkillProvisioner.java:172`）还是 `.core-ai-desktop.json`（比对 `hashTree()` 与 `marker.files`，`managedSkill.ts:94`），只要检测到用户手工修改了目录内文件，自动同步一律跳过覆盖，在面板展示 `modified locally` 状态，仅在用户显式点击“Restore / `--force`”时重置。
4. **未登录与离线回退**：
   - 未登录 Server 或网络不可达时：Desktop 100% 依靠安装包内置 `resources/skills` 离线可用；CLI 直接使用本地 `~/.core-ai/skills` 已有缓存副本并静默跳过远端拉取（耗时上限 `<= 2s` 快速失败，不阻塞终端启动）。

---

## 8. 存储、API、权限审计、失败回滚与隐私治理

### 8.1 存储权威性与 `core-ng` 工程约束（响应 R-05）

严格对齐 `design-mongo-decommission.md:99`（**观察期内禁止在 Mongo 上新增业务写入**）与 `EvaluationModule.java:39-44` 的先例，区分“全新业务表”与“既有双存储表”：

1. **全新实体（`skill_runtime_stats`、`skill_papercuts`、`skill_telemetry_batches`）以 PostgreSQL 为唯一权威存储**：
   - 通过 `core-ai-server-db-migration` 新增 Flyway SQL 迁移建表（关系列 + 必要索引，见 §8.3）；
   - **禁止在 `ServerApp.registerMongo()` 注册上述新集合，禁止编写任何新增 Mongo `SchemaMigration`**；
   - 在 `SkillModule` 绑定时检查 `property("sys.store.mode").orElse("mongo")`：当模式为 `"pg"`（dev / UAT / prod 标准配置）时绑定 `PgSkillTelemetryStore` 与 `PgSkillPapercutStore`；当自建环境配置为 `"mongo"` 时，参照 `EvaluationModule.java:39-41` 打印启动 `WARN` 并绑定空实现 `NoopSkillTelemetryStore` / `NoopSkillPapercutStore`（遥测查询返回空列表，`report_skill_papercut` 返回不可用提示），确保零 Mongo 新增写入且不影响主流程。
2. **既有实体扩展（`SkillDefinition`、`SkillQualityPolicy*`）**：
   - dev / UAT / prod 运行于 `SYS_STORE_MODE=pg`，由 `PgSkillStore`（`app.skills` JSONB）与 `PgSkillQualityStore`（`app.skill_quality_*` JSONB）承载全部读写；
   - 既有 `MongoSkillStore` 与 `MongoSkillQualityStore` 仅在代码层补齐新增接口方法（如 `listPolicies(String scope)`）以维持 `sys.store.mode=mongo` 自建兼容与纯内存单测编译通过，**不新增任何部署期 Mongo 迁移脚本**。
3. **`core-ng` 类型与注解铁律（适用所有 DTO 与复用 `SkillDefinition` 的内嵌类）**：
   - 严禁在任何实体或 WebService DTO 中出现 `Object`、`Map<String, Object>` 或 `org.bson.Document`；动态键值只允许 `Map<String, String>`；
   - 实体字段禁止使用 `int / long / double / boolean` 原始类型，一律使用 `Integer / Long / Double / Boolean`，带默认值的字段必须加 `@NotNull`；
   - **枚举镜像分离**：`SkillDefinition` 内嵌的 `SkillTier` 使用 `@MongoEnumValue`（兼容 `core-ng` 实体校验器），而所有 API Request/Response DTO 使用独立的 `SkillTierView`、`SkillPapercutCategoryView`、`SkillPapercutStatusView`（每个枚举值标注 `@Property(name = "...")`），在 Web 层显式映射转换；
   - `SkillModule` / `ServerModule` 中严格按被依赖方在前的顺序执行 `bind(...)`。

### 8.2 `preset-skills` 的 `CORE` 映射修正与 PG 幂等播种（响应 R-14）

核查 `SchemaMigrationVPresetSkills.java:53-68`：7 个内置预设技能（`ai-character-sheet`、`ai-scene-sheet`、`ai-contact-sheet`、`ai-camera-language`、`ai-shot-language`、`ai-lighting-looks`、`ai-cover-poster`）写入的是 `namespace = "builtin"`、`source_type = "upload"`、`user_id = "system"`，且**当前仅存在于 Mongo 迁移类中，PG 模式缺失该播种逻辑**。为此做两项修正：

1. **存量 `SkillDefinition.tier` 读取兜底与归一化规则（`SkillTiers.resolve(SkillDefinition)`）**：
   - 若 `def.tier != null`：直接返回 `def.tier`；
   - 若 `"builtin".equals(def.namespace) && "system".equals(def.userId)`：映射为 **`SkillTier.CORE`**（修复 v0.1 误落入 `DOMAIN` 的问题）；
   - 若 `def.sourceType == SkillSourceType.REPO || def.repoConfig != null`：映射为 **`SkillTier.IMPORTED`**；
   - 其余历史记录：映射为 **`SkillTier.DOMAIN`**。
2. **补齐 PG 模式启动期幂等播种器 `PresetSkillSeeder`**：
   - 与 `SkillQualityPolicyService.seed()` 同模式，在 `SkillModule` 启动时调用 `PresetSkillSeeder.seed()`（仅在 `"pg".equals(storeMode)` 时执行，不触碰 Mongo）；
   - 从 classpath 读取 `preset-skills/*.md`，补充规范化 `metadata (version, author=core-ai, tags)`，计算 `SkillDigest`，对 `id = "skill-" + name` 执行幂等 `insertIfAbsent`（若内容 digest 随发版升级且未被管理员手工改写，则按 revision CAS 更新并设 `tier = SkillTier.CORE`），确保 PG 环境开箱即具备完整的 7 项 `builtin/*` 核心技能。

### 8.3 核心表结构与 API 契约清单

#### 8.3.1 新增 Flyway SQL 表（`V54__skill_telemetry_and_papercuts.sql`，实际版本号以实施时最大版本 +1 为准）

- `app.skill_runtime_stats`：
  `skill_id TEXT NOT NULL`, `package_digest TEXT NOT NULL`, `invoke_count BIGINT NOT NULL DEFAULT 0`, `resource_read_count BIGINT NOT NULL DEFAULT 0`, `materialize_fail_count BIGINT NOT NULL DEFAULT 0`, `attributed_script_calls BIGINT NOT NULL DEFAULT 0`, `attributed_script_errors BIGINT NOT NULL DEFAULT 0`, `last_invoked_at TIMESTAMPTZ`, `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `PRIMARY KEY (skill_id, package_digest)`。
- `app.skill_telemetry_batches`：
  `batch_id TEXT PRIMARY KEY`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `expires_at TIMESTAMPTZ NOT NULL`（建 `expires_at` 索引供定时清理）。
- `app.skill_papercuts`：
  `id TEXT PRIMARY KEY`, `skill_id TEXT NOT NULL`, `qualified_name TEXT NOT NULL`, `package_digest TEXT NOT NULL`, `dedup_key TEXT NOT NULL`, `category TEXT NOT NULL`, `status TEXT NOT NULL`, `summary TEXT NOT NULL`, `latest_observed_error TEXT`, `suggested_fix TEXT`, `occurrence_count INT NOT NULL DEFAULT 1`, `reporter_user_id TEXT`, `latest_session_id TEXT`, `resolved_by TEXT`, `resolved_at TIMESTAMPTZ`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `last_seen_at TIMESTAMPTZ NOT NULL DEFAULT now()`；建索引 `(skill_id, status, last_seen_at DESC)` 与部分唯一索引 `UNIQUE (skill_id, dedup_key) WHERE status IN ('OPEN', 'IGNORED')`。

#### 8.3.2 新增与扩展 HTTP API、RBAC 权限及审计契约（响应 R-16）

| HTTP 方法与路径 | 路由 `@PermissionsRequired` | 服务层附加鉴权 | API User 策略 | 审计日志要求 |
|---|---|---|---|---|
| `PUT /api/admin/skills/:id/tier` | `AGENT_QUALITY_MANAGE` | `requireAdmin(userId)`（仅人类 `role=admin`） | **拒绝**（403） | 必记结构化审计：`actorUserId, skillId, qualifiedName, fromTier, toTier, digest, reason` |
| `GET /api/admin/skill-quality/policies?scope=...` | `AGENT_QUALITY_MANAGE` | `requireAdmin(userId)` | **拒绝**（403） | 只读免记 |
| `POST /api/admin/skill-quality/policies/activate`（含 `scope`） | `AGENT_QUALITY_MANAGE` | `requireAdmin(userId)` + `expectedGeneration` CAS | **拒绝**（403） | `SkillQualityPolicyRevision` 自身即不可变审计记录（含 `scope, activatedBy, changeReason`） |
| `GET /api/skill-hub/always-on` | `SKILL_VIEW` | 登录用户或合法 API Key | 允许（受白名单约束） | 只读免记 |
| `POST /api/skill-hub/telemetry:batch` | `SKILL_VIEW` | 校验 `batchId` 格式与批量上限（`<=50`） | 允许 | 超限或异常刷数记安全 `WARN` 日志 |
| `GET /api/skills/:id/telemetry` | `SKILL_VIEW` | `accessPolicy.canView(skill)` | 允许 | 只读免记 |
| `GET /api/skills/:id/papercuts` | `SKILL_VIEW` | `accessPolicy.canView(skill)`；非 owner/admin 脱敏隐藏 `latestSessionId` 与 `reporterUserId` | 允许 | 只读免记 |
| `PUT /api/skills/:id/papercuts/:papercutId` | `SKILL_MANAGE` | **仅限 `skill.userId == callerUserId` 或人类 `role=admin`** | **拒绝非本人创建的技能** | 记录状态变更日志（`actorUserId, papercutId, fromStatus, toStatus`） |

### 8.4 状态与配置变更生效时机契约（响应 R-21）

| 变更动作 | 本节点 Catalog 缓存 | 其它 Server 副本 Catalog | 正在运行中的存量会话（`InProcessAgentSession`） | 新建云端会话 | 本地 CLI / Desktop |
|---|---|---|---|---|---|
| 技能晋升/降级（`DOMAIN <-> CORE`） | 写入后立即调用 `catalog.invalidate()` 毫秒级生效 | `skill-hub-catalog-sync` 定时任务 **`<= 30s`** 内收敛（`SkillHubModule.java:30`） | 已挂载集合不变；后续跨池 `search_skills` 在 30s 内反映新 Tier 与排序 | 创建时立即按新 Tier 生效 | 下次 `skill list / search` 实时可见 |
| 授予或撤销 `ALWAYS_ON` | 立即失效重建 | **`<= 30s`** 内收敛 | **不热插拔、不中途移除**（保持存量会话系统提示词与 Prompt Cache 稳定） | **仅变更后新建的会话**立即按最新 `ALWAYS_ON` 集合预装常驻 | 下次执行 `skill sync` 或下次启动同步周期生效 |
| 紧急下架/删除高危技能（`DELETE /api/skills/:id`） | 立即失效 | **`<= 30s`** 内从检索池消失 | 若模型随后调用 `use_skill` 或 `read_skill_resource`，查库 `skillStore.get()` 立即未命中阻断 | 不可见 | 本地已有文件保留，Hub 状态变为 `unverified/orphaned` |
| 修改某 Tier 门禁 Policy | 写库 CAS 立即更新 `head` | 每次发布 `store.getHead(scope)` 实时读库，**`0s` 延迟立即全局生效** | 不影响运行态（门禁仅作用于写入与晋升） | 不影响 | 下次 `skill push` 立即按新策略校验 |

### 8.5 失败矩阵与回滚策略（新增专节，响应 R-16、R-01、R-07、R-15、R-24）

| 故障 / 风险场景 | 系统表现与隔离降级行为（Fail-Safe / Fail-Closed） | 观测信号 | 运维 / 研发回滚动作 |
|---|---|---|---|
| **1. 某 Tier 的 `SkillQualityPolicyHead` 缺失或未初始化** | **禁止回退旧 `skill:server`**；`SkillQualityGate` 自动回退该 `SkillTier` 编译内置的默认 Enforcement 表并打 `ERROR` 日志，保证 `DOMAIN` 不会被误阻断、`CORE` 不会被误放行 | 日志关键字 `skill quality policy head missing for scope=...` | 调用启动 `seed()` 幂等修复或通过 Admin API 重新激活对应 `scope` 策略 |
| **2. 新上线的门禁规则（如 `DESCRIPTION_BUDGET`）误杀合法发布** | 作者保存收到 `422` 及具体规则 ID；既有已发布版本完全不受影响 | `X-Skill-Quality-*` 拒绝计数上升 | 管理员在 `SkillQualityList` 对应 Tier Tab 一键将该规则切回 `WARN` 或点击历史 `Revision` 原子回滚，`0s` 生效无需发版 |
| **3. PG `skill_runtime_stats` 写入超时或连接池抖动** | 服务端异步刷盘任务捕获异常记录 `WARN` 并丢弃当前 10s 内存窗口增量；**`use_skill` 对话主链路零阻塞、零报错** | 日志 `failed to flush skill runtime stats` | 无需应用回滚；恢复数据库后后续窗口自动继续累加 |
| **4. CLI / Desktop 离线、未登录或遥测接口 5xx** | 客户端 `1.5s` 超时后静默丢弃内存批次，不落盘、不重试、不向终端输出报错栈 | 无客户端打扰；服务端网关 5xx 监控 | 服务端可通过系统配置随时关闭遥测接收或限流 |
| **5. `SkillCatalogService` 定时刷新查库失败** | 若已有内存快照则保留旧快照（Stale-While-Error）；若冷启动无快照则标 `degraded = true`，`search_skills` 返回明确暂不可用提示而非假“0 结果” | 日志 `skill catalog refresh failed` + `degraded` 标志 | 数据库恢复后下一个 `30s` 周期自动恢复健康态 |
| **6. `SkillRepoSyncJob` 遇到违反 `PACKAGE_HYGIENE` 的外部技能** | 仅将该单条技能标记为当前 `commitHash` 下 `REJECTED`（保留旧版可用内容），**不触发同 `repoUrl` 退避，不无限重试** | 技能详情/仓库页显示 `Sync rejected at commit <sha>` | 上游修复推送新 commit 自动恢复；或管理员核实无害后加入质量豁免白名单并手动点 `Sync` |
| **7. 某 `ALWAYS_ON` 技能升级后引发大面积脚本报错** | `attributed_script_errors` 与 `OPEN` Papercut 计数上升；运行中旧会话不受热改干扰 | 健康面板标红告警 | 管理员调用 `PUT /api/admin/skills/:id/tier` 一键降级回 `DOMAIN`（所有新会话立即摘除），或用旧版本内容重新发布覆盖 |

### 8.6 隐私边界、真实会话采样合规与数据保留期（新增专节，响应 R-16、R-07）

1. **客户端遥测最小化与私有技能隔离**：
   - 本地未关联当前连接 Server 的私有技能（无匹配 `.skill-hub.json`）**严禁上报名称、路径或摘要**；
   - `telemetry:batch` 仅传输聚合数字（`invokeDelta`、`errorDelta`）与公开 `qualifiedName + digest`，不包含任何用户输入、提示词、脚本参数或环境变量。
2. **Papercut 敏感信息脱敏与保留期（TTL）**：
   - 服务端在持久化 `observed_error` 与 `suggested_fix` 前，强制经过凭证脱敏流水线清洗：正则擦除 `Authorization / Bearer` 头、`sk-* / ak-* / ghp_* / glpat-* / xoxb-*` 等常见 API Token、含密码的数据库连接串（`postgres://user:pass@...`）以及本地用户主目录绝对路径（归一替换为 `~`）；
   - **保留期**：处于 `RESOLVED` 或 `IGNORED` 状态的 Papercut 记录保留 **90 天**后由后台定时清理任务物理删除；`OPEN` 记录随所属 Skill 删除而级联清除。
3. **P3a“真实历史会话采样”隐私与授权红线**：
   - **操作权限控制**：仅限具备 `@PermissionsRequired(PermissionCodes.EVALUATION_EXPORT)`（默认普通用户不持有，见 `PermissionCodes.java:58-64`）且对源 Agent 拥有管理权限的人类用户发起采样；
   - **采样范围约束**：仅允许从显式允许评估导出的工作区/Agent 会话中抽取首轮用户消息；跳过含附件二进制隐私文件或标记敏感的会话；
   - **强制脱敏与人工复核门禁**：抽出的原始文本先经 PII/密钥脱敏器（邮箱、手机号、密钥、内部 IP 掩码化）生成**待审草稿预览**，**必须由操作人逐条勾选确认后**才能正式写入不可变评估数据集（`app.eval_cases`），严禁后台无人值守全自动把线上聊天记录直接转存为共享技能包内的公开 `eval/eval.json`。
4. **遥测账本保留期**：
   - `app.skill_telemetry_batches` 去重键保留 **24 小时**后自动清理；
   - `app.skill_runtime_stats` 为按 `(skill_id, package_digest)` 聚合的常数行宽统计表（单技能单版本仅 1 行），随技能删除清理，被替换旧版本的历史统计保留 **180 天**供趋势回溯。

---

## 9. 分阶段推进路线图与可验证验收矩阵（P1–P4）

采纳独立评审 §11.5 Q1、R-03、R-05、R-09 意见，将路线图收窄并明确各阶段前置依赖与**可验证的执行证据 DoD**：

| 阶段 | 核心目标与收窄边界 | 涉及模块与关键改造项 | 可验证的完成定义（Executable DoD） |
|---|---|---|---|
| **P1：四级分层治理、多 Scope 门禁与基线播种**<br>*(首轮推荐立即启动；`DESCRIPTION_BUDGET` 仅上 `WARN/SHADOW` 不阻断)* | 解开“自研首发太严 vs 外部导入零检查”死结；落四套独立 `skill:tier:*` 策略与管理端多 Scope UI；补齐 PG `preset-skills` 播种与 Repo 永久失败隔离 | • `core-ai-api` / `core-ai-server`：`SkillTier` / `SkillTierView`；移除 `SkillQualityGate.java:81` 短路；拆分 `SKILL.LINK_REACHABILITY`；新增 `SKILL.DESCRIPTION_BUDGET`（`Tokenizer.tokenCount()`，P1 全层 `WARN/SHADOW`）；`SkillQualityPolicyService` & `Store` 改造为 4 套独立 `scope`（严禁回退 `skill:server`）；`PresetSkillSeeder`（PG 幂等播种 7 项 `builtin/*` 为 `CORE`）；`SkillRepoSyncJob` 永久失败隔离；`PUT /api/admin/skills/:id/tier` 与 `GET /api/skill-hub/always-on`<br>• `core-ai-frontend`：`SkillQualityList.tsx` 四套 Tier Scope 切换 Tab、Skill 列表/详情 Tier 徽章与缺失章节显著 WARN 横幅、Admin 升降级弹窗 | 1. **PG 真实集成测试**：配置 `CORE_AI_PG_TEST_URL` 实跑 `PgSkillStoreTest`、`PgSkillQualityStoreTest` 与新增多 Scope 策略测试，JUnit 报告确认 **`executed > 0, skipped == 0`**；<br>2. **兼容回归**：`sys.store.mode=mongo` 模式下单测全绿，且确认无新增 `ServerApp.registerMongo` 集合与部署期 Mongo 迁移；<br>3. **功能验证**：① 无 `eval.json` 的合规技能上传为 `DOMAIN` 返回 `200` 且 `X-Skill-Quality-Warn-Count > 0`；② 同一技能未补齐 `eval.json` 调晋升 `CORE` 返回 `422`；③ 超过 10 个晋升 `ALWAYS_ON` 返回 `409`；④ 含坏技能的多技能 Repo 同步时合规技能成功入库、坏技能同 commit 第二轮零重试；<br>4. **构建门禁**：`./gradlew :core-ai-server:check` 与 `core-ai-frontend npm run build` 零告警通过。 |
| **P2：跨端运行时遥测、Papercut 闭环与受控检索**<br>*(点亮线上盲区；上线 `search_skills` 后开启 `CORE/ALWAYS_ON` 描述预算 `BLOCK`)* | 采集版本级真实触发与精确归因报错；上线带去重与状态机的 Papercut；支持不越权的 `search_skills` 与常驻槽位保底 | • `core-ai` / `core-ai-cli`：`SkillTool` 本地托管技能内存聚合上报；`search_skills` 与 `report_skill_papercut` 工具；常驻槽位保底分配（10 `ALWAYS_ON` + 15 会话槽位）<br>• `core-ai-server`：Flyway 建表 `skill_runtime_stats / skill_telemetry_batches / skill_papercuts`（PG 唯一权威，`mongo` 模式绑定 Noop）；`SkillCatalogService` Stale-While-Error 与 `CORE_TIER_BONUS = 3`；将 `CORE (>250 tok)` 与 `ALWAYS_ON (>120 tok)` 的 `DESCRIPTION_BUDGET` 切换为 `BLOCK`<br>• `core-ai-frontend`：技能详情页“运行健康度 & Papercuts”面板及挂载确认卡 | 1. **PG 存储与并发测试**：`CORE_AI_PG_TEST_URL` 实跑多线程并发 `ON CONFLICT DO UPDATE` 原子累加测试（零丢数）、`batchId` 幂等重放测试与 Papercut `dedup_key` 聚合测试（`skipped == 0`）；<br>2. **授权隔离测试**：开启检索的会话搜到同 namespace 未挂载 `DOMAIN` 技能时，`IMPORTED` 技能 0 曝光，且未确认前直接调 `use_skill` 100% 返回 `SKILL_NOT_ATTACHED`；<br>3. **归因与脱敏测试**：无关 bash 报错计入 `unattributed` 而非已挂载技能错误数；含 `sk-...` 的 `observed_error` 落库前 100% 掩码化；CLI 离线时会话结束阻塞增加 `< 50ms`。 |
| **P3a：真实会话合规采样 + 离线文本配对评测**<br>*(不依赖沙箱 Profile，可紧接 P2 交付)* | 打通合规脱敏的会话首轮 Prompt 采样流程，基于现有 `OFFLINE_TEXT` + `EvalComparator` 验证纯提示词技能 | • `core-ai-server`：`EVALUATION_EXPORT` 权限保护的会话首轮输入脱敏草稿生成器；纯提示词型技能 Control/Treatment 双快照构造与 `EvalComparator` 对接<br>• `core-ai-frontend`：采样勾选复核抽屉与配对结果展示 | 1. 无 `EVALUATION_EXPORT` 权限调用采样接口返回 `403`；含手机号/API Key 的样本在草稿预览中已脱敏；<br>2. 对 `builtin/ai-camera-language` 等纯文本技能跑通有/无技能两组 `OFFLINE_TEXT` Run 并输出 `paired-case-bootstrap/v1` 置信区间报告。 |
| **P3b：隔离沙箱工具消融 + 去痕迹盲评器**<br>*(显式前置依赖：评估侧交付沙箱/工具 Profile 与受限模型评分器)* | 完整评测含脚本/MCP/SDK 的技能，产出绑定 `packageDigest` 的 `SkillAblationReceipt` 驱动晋升 | • **前置依赖**：`design-agent-evaluation.md` 完成隔离沙箱执行 Profile（解除 `EvalSnapshotBuilder.java:140-152` 限制）<br>• `core-ai-server`：双组配对编排、`<skill>` 轨迹剥离与 A/B 正反随机 `BLIND_TRAJECTORY_JUDGE`、`SkillAblationReceipt` Digest 失效校验 | 1. 盲评输入断言零 `<skill>` / `use_skill` 字样，且正反交换测试位置偏置可控；<br>2. 修改已测技能 `SKILL.md` 发布新版本后，原 `SkillAblationReceipt` 自动变为 `STALE` 并成功拦截新版本直接晋升。 |
| **P4：声明式 `core-ai-skills.json` 与跨端托管统一**<br>*(跨端研发协作体验收口)* | 支持业务仓库 `core-ai-skills.json` 版本/digest 对齐，打通 CLI 与 Desktop 统一托管协议 | • `core-ai-cli` / `core-ai-desktop`：`core-ai-skills.json` 解析、`skill sync` 命令、`repo-manifest (priority=60)` Provider、`.skill-hub.json` 与 `.core-ai-desktop.json` 协同及 `ALWAYS_ON` 降级保留逻辑 | 1. 含 `core-ai-skills.json` 的测试业务仓库执行 `skill sync` 正确拉取并校验 SHA-256 digest，篡改远端内容触发 `DIGEST_MISMATCH` 拒绝覆盖；<br>2. 含 `.core-ai-desktop.json` 的 `browser-use / gui-automation` 不被 CLI 同步覆盖；服务端撤销 `ALWAYS_ON` 后本地已有目录不被误删。 |

---

## 10. 决策台账与待确认清单（Q1–Q8）

### 10.1 已固化的架构决策记录（ADR）

| 编号 | 决策内容 | 依据与取舍理由 |
|---|---|---|
| **D-01** | **显式取代 `design-skill-publish-quality-gate.md:251` 的“全平台单一底线且只增不减”条款**，改为四套独立 `skill:tier:*` 策略作用域，严禁回退 `skill:server` | 单层严苛策略迫使业务小技能难产、外部导入全裸奔；按影响半径将重型文档与评测上移至 `CORE / ALWAYS_ON`，同时守住身份、权限与包卫生底线（R-01、R-06） |
| **D-02** | **新增遥测与 Papercut 表以 PostgreSQL 为唯一权威存储**，`sys.store.mode=mongo` 绑定 Noop，不注册新 Mongo 集合 | 严格遵守 `design-mongo-decommission.md:99` 观察期红线，与 `EvaluationModule.java:39-44` 保持一致（R-05） |
| **D-03** | **解耦“同名覆盖优先级（50/60/75/100）”与“常驻槽位分配（10 保底 + 15 会话）”**，检索结果绝不自动产生会话授权 | 消除 `ALWAYS_ON` 配额与常驻上限冲突，守住 `MongoSkillProvider.scoped(allowedIds)` 安全不变式（R-02、R-04、R-10） |
| **D-04** | **将 P3 拆分为无阻塞的 P3a 与依赖沙箱评估 Profile 的 P3b** | 尊重 `EvalSnapshotBuilder.java:140-152` 当前仅支持 `OFFLINE_TEXT` 的代码事实，避免把未建底座当现成前提（R-03） |

### 10.2 待用户拍板确认事项（Q1–Q8）

以下各项已按 §11 独立评审建议更新默认推荐方案，请确认或按编号调整：

| 编号 | 待确认问题 | v0.2 推荐默认方案 | 影响范围 |
|---|---|---|---|
| **Q1** | **首轮启动范围**：是否启动**收窄后的 P1**（四级 `SkillTier` + 四套独立 `skill:tier:*` 策略与管理 UI + `IMPORTED` 基础扫描与永久失败隔离 + PG `preset-skills` 播种；`DESCRIPTION_BUDGET` 在 P1 仅开 `WARN/SHADOW`，待 P2 `search_skills` 就绪后再切 `BLOCK`）？ | **按收窄后的 P1 立即启动**（保护现有中文长描述技能在 P1 期间平滑过渡） | P1 实施边界 |
| **Q2** | **`DOMAIN` 级放宽范围与显著提示**：`DOMAIN` 将 `eval/eval.json` 与 5 大章节（`SKILL.PROGRESSIVE_DISCLOSURE`）设为 `WARN` 并在技能详情页顶部显著展示待完善提示，晋升 `CORE / ALWAYS_ON` 时强制 `BLOCK`（显式取代旧设计 §4.3“只增不减”假设），是否认可？ | **认可** | §3.2 门禁默认矩阵 |
| **Q3** | **第三方导入（`IMPORTED`）与同步失败处理**：启用 `PACKAGE_HYGIENE (BLOCK)` + 其余基础扫描 `WARN`，且门禁拒绝时仅标记该单条技能在当前 commit 永久失败（保留旧版、不连坐同仓库其它技能、不无限重试），是否接受？ | **接受** | §3.2、§3.4 |
| **Q4** | **Token 口径描述预算阈值**：改用 `Tokenizer.tokenCount()`（`CL100K_BASE`），设 **`ALWAYS_ON <= 120 tokens`**、**`CORE` 阻断线 `<= 250 tokens`**、**`DOMAIN` 阻断线 `<= 500 tokens`**（P2 起生效阻断，P1 仅 `WARN`），是否合适？ | **合适**（彻底解决中英文字符换算失真） | §4.1 `SKILL.DESCRIPTION_BUDGET` |
| **Q5** | **`ALWAYS_ON` 全局配额上限**：将全局最多同时激活的 `ALWAYS_ON` 技能上限设为 **`10` 个**（在 `PINNED_SKILL_CAP = 25` 中预留前 10 个保底常驻槽位，总基线预算 `<= 1,000–1,200 tokens`），是否合适？ | **合适**（数学自洽，预留充足业务槽位） | §3.3、§4.2 |
| **Q6** | **Papercut 上报与去重机制**：P2 采用显式受限工具 `report_skill_papercut`，允许当前会话**所有已挂载技能**（含默认常驻技能）上报，单会话单技能限 2 次，并在服务端按 `(skillId, digest, category, summary)` 指纹自动去重累加，是否认可？ | **认可** | §5.2 |
| **Q7** | **`CORE / ALWAYS_ON` 升降级权限模型**：鉴于当前 RBAC 无 Namespace Owner 角色实体，首版将 `CORE` 与 `ALWAYS_ON` 的升降级审批统一限定为**人类平台管理员（`role = admin`）**（未来若立项组织级 Namespace RBAC 再行扩展），是否认可？ | **认可（首版仅人类平台 Admin）** | §3.1、§8.3 |
| **Q8** | **业务仓库声明文件路径**：为规避 `.gitignore` 对 `.core-ai` 目录的整体忽略，将 P4 声明文件默认定为**业务仓库根目录 `core-ai-skills.json`**，并明确 `core-ai` 自身源码仓库继续以 `docs/skills/catalog.json` 为真源、不启用该文件，是否认可？ | **认可** | §7.2 |

---

## 11. 独立评审意见与修订清单（R-01…R-25）

> **评审人**：core-ai（2026-11-27）。**方法**：对 §1.2 每条现状断言与 §2–§8 的方案逐条核对当前工作区源码（引用 `path:line`）。**结论**：闭环方向成立（分层治理 + 预算 + 遥测 + 消融 + 声明式同步），但 v0.1 **不能直接进入实现**——5 个阻塞项、11 个重要项、9 个次要项。
>
> **评审边界**：仅做静态源码核对，未编译、未跑测试、未连接 dev/UAT/prod；凡标注"不成立"的断言均给出可复核的源码位置。
>
> **作者处理要求**：逐条核对源码后在"处理结果"列填写 `已采纳` / `部分采纳（说明）` / `不采纳（说明）`；**评审意见同样可能出错**——若核实后确认评审有误，请写明"评审有误"并附源码证据，不要为了顺从而改错。处理完成后修订正文并升版本到 v0.2。

### 11.1 现状断言核验

| 文档断言 | 源码事实 | 结论 |
|---|---|---|
| 策略只支持单一作用域 `skill:server` | `SkillQualityPolicyService.java:35`；`seedHead()`、`active()`、`activatePolicy()` 全部硬编码该 scope（`:124-135`、`:137-153`、`:205`）。存储层 `SkillQualityStore.getHead(String scope)`（`SkillQualityStore.java:48-52`）本身已支持多 scope | 成立；但"只扩展 scope 即可"不成立，见 R-01、R-09 |
| 第三方导入全豁免 | `SkillQualityGate.java:81`；另有 `SkillMetadataRule.java:52`（repo 直接 pass）与 `SkillVersionWarningRule.java:25`（只对 repo 生效） | 成立 |
| 自研上传强制 10 条规则 | `SkillQualityGate.java:34-45` | 成立，但 §3.2 矩阵只覆盖 8 条，见 R-17 |
| description 仅 `>4096` 失败 | `SkillDescriptionRule.java:32` | 成立（空串也会失败） |
| `use_skill` 内联全部 name+description+location | `SkillTool.java:46-62`；`ServerSkillTool.java:57-60` 每次调用动态重算 | 成立 |
| `SkillStats` 仅 3 个分发计数 | `SkillStats.java:13-22` | 成立 |
| eval 仅静态校验，runner 独立交付 | `SkillEvalRule.java:16-37`；`design-skill-publish-quality-gate.md:1397`（§11.4） | 成立 |
| 本地只有 workspace 与 user 两层 | `SkillLocations.java:12-20` | 断言不完整：实际装配是 workspace=50、plugin=75、user=100（`CliAgent.java:266-288`），另有 Desktop plugin-store 根，见 R-10 |
| `ManagedSkillProvisioner.java:109` 硬编码默认技能 | 该列表只有 `browser-use` 一项（`:109-112`）；`preset-skills/` 由 Mongo `SchemaMigrationVPresetSkills.java:49-69` 播种（`namespace=builtin`、`source_type=upload`、`user_id=system`） | 部分成立，影响面被夸大，见 R-13、R-14 |
| 复用评估底座，`EvaluationMode = SKILL_ABLATION` | 全仓库不存在该枚举；`EvalEnums.Profile` 只有 `OFFLINE_TEXT`（`EvalEnums.java:45-47`）；`EvalSnapshotBuilder.java:140-152` 显式拒绝带 skills/tools/subagents/sandbox 的配置；`EvalSpecService.java:168-171` 拒绝其它 profile；`EvalEnums.GraderKind`（`:57-59`）无 Blind Judge | **不成立**，见 R-03 |
| `SkillCatalogService.search()` 内存毫秒级 | `SkillCatalogService.java:73-95`；每 namespace 最多 3 条（`:34`、`:92-93`）；刷新失败时快照为空（`:130-140`） | 成立，但上限与静默降级会改变"最多 8 条"的行为，见 R-19、R-25 |
| "当前用户有权限访问的其余技能" | `SkillService.resolveAccessibleSkills()` 忽略 `callerUserId`（`SkillService.java:415-426`）；`MongoSkillProvider.java:14-18` 明确要求 scoped provider 才能防止 Agent 发现未挂载技能 | **不成立**，见 R-02 |
| `.core-ai/skills.json` 随仓库 Git 托管 | `.gitignore:55` 忽略整个 `.core-ai`；本仓库技能实际位于 `docs/skills/`，Desktop 打包 `stage:skills` 也取自该目录（`core-ai-desktop/package.json:17`） | **不成立**，见 R-11 |
| `use_skill` 返回 `SKILL_ASSIGNMENT_REQUIRED` | 全仓库无此标识；`design-skill-sdk-capabilities.md` ADR-01 明确"安装 / discovery / use_skill 本身不产生新授权" | **不成立**，见 R-02 |

### 11.2 阻塞项（BLOCKERS）

| 编号 | 问题 | 证据 | 修订要求 | 处理结果 |
|---|---|---|---|---|
| **R-01** | `ALWAYS_ON` 没有独立策略作用域，§3.2 矩阵无法表达 | §3.1 把 `ALWAYS_ON` 的作用域写成 `skill:tier:core` + 额外预算硬限，但 §3.2 要求同一 `SKILL.DESCRIPTION_BUDGET` 在 CORE 为 WARN、ALWAYS_ON 为 BLOCK；一个 policy revision 里每条规则只能绑定一个 enforcement（`SkillQualityPolicyService.java:104-109`、`:267-280`）。另外"找不到 Tier 头指针就回退 `skill:server`"会把"宽进"变成"最严"：现行 server 策略对 `eval.json`、5 大章节、描述长度全部 BLOCK，DOMAIN 首发会被直接卡死 | 四个独立 scope（`skill:tier:imported` / `domain` / `core` / `always-on`），各自 seed 自己的默认矩阵并各自维护 head；回退目标改为"该 Tier 的代码内置默认矩阵"，**禁止**回退到 `skill:server` | **已采纳**。核对 `SkillQualityPolicyService.java:104-109` 与 `V44__skill_quality_rules.sql:27-37` 属实，且进一步核出 `SkillDisclosureRule.java:15-61` 混装了断链与 5 大章节，已在 §3.1–§3.2 拆为 4 个独立 `skill:tier:*` 作用域并将 `SKILL.LINK_REACHABILITY` 独立成条，规定头指针缺失时仅回退该 `SkillTier` 编译内置矩阵，严禁回退 `skill:server`（§3.2.2、§8.5）。 |
| **R-02** | "按需检索池"破坏"只有被赋权技能对 Agent 可见"的既有不变式 | `MongoSkillProvider.java:14-18` 与 `SessionSkillManager.initSkillState()`（`:178-189`）按 `allowedIds` 建 scoped provider；而 §4.2 的 Searchable Pool 是"当前用户有权限访问的全部技能"，`resolveAccessibleSkills` 又不校验用户（`SkillService.java:415-426`）。后果：任意会话可发现全平台技能；文档宣称的 `SKILL_ASSIGNMENT_REQUIRED` 在代码中不存在，`use_skill` 也看不见未挂载技能 | 明确"检索只返回目录元数据、不产生授权"；限定可检索范围（建议仅 CORE + 本 namespace DOMAIN，IMPORTED 不进检索池）；未授权命中时返回明确的"未授权，需用户添加"并定义 UI 流程；删除或标注 `SKILL_ASSIGNMENT_REQUIRED` 为待实现 | **已采纳**。核对 `MongoSkillProvider.java:14-18`、`SkillService.java:415-426` 属实。已在 §4.2.2 重写：默认关闭跨池发现；显式开启时仅检索 `CORE` + 同 namespace `DOMAIN`（`IMPORTED` 严禁入池）；检索只返回摘要不改 `allowedIds`；纠正不存在的 `SKILL_ASSIGNMENT_REQUIRED`，改用明确标注为 P2 待实现提案的 `SKILL_NOT_ATTACHED` + UI 用户手动确认挂载流程。 |
| **R-03** | P3（消融评测）的技术前提在评估侧尚不存在 | `EvalSnapshotBuilder.java:140-152` 直接拒绝带 skills 的配置（`OFFLINE_TEXT cannot execute agent capabilities: skills/...`）；`EvalSpecService.java:168-171` 只接受 `OFFLINE_TEXT`；无 Blind Judge grader。当前可真正复用的只有 `EvalComparator`（配对 case 级 bootstrap，`:13-40`）与 run/trial 调度骨架；"能跑带技能 Agent 的评估 profile"是评估设计的独立交付物 | 把 P3 拆为 P3a（真实会话采样导出 + 用现有 comparator 做配对统计）与 P3b（工具型/沙箱评估 profile + 盲评器），并显式标注 dependency：`design-agent-evaluation.md` 的 sandbox/tool profile 落地；删除不存在的 `EvaluationMode` 枚举表述 | **已采纳**。核对 `EvalEnums.java:45-59`、`EvalSnapshotBuilder.java:140-152`、`EvalSpecService.java:168-171`、`EvalComparator.java:19-49` 全部属实。已删除 `EvaluationMode = SKILL_ABLATION` 表述，在 §1.2 G4、§6.1、§9 将 P3 拆为无阻塞的 **P3a**（会话合规采样 + 纯提示词技能 `OFFLINE_TEXT` 配对 + `EvalComparator`）与强依赖评估沙箱 Profile 及受限盲评器的 **P3b**，且 P1/P2 晋升不阻塞于 P3b。 |
| **R-04** | `ALWAYS_ON` 配额、常驻上限与优先级三者自相矛盾 | §3.3/Q5 允许 30 个 `ALWAYS_ON`；§4.2 `PINNED_SKILL_CAP = 25`；§7.1 又把 `ALWAYS_ON` 的优先级设为 40（最低）。`SkillRegistry` 是"数值越小越优先"（`SkillRegistry.java:14`、`:27`），按此装配会先挤掉平台基线技能；若 `ALWAYS_ON` 必须常驻，则 30 > 25 无解 | 区分"同名覆盖优先级"与"常驻装配顺序"两个概念；给 `ALWAYS_ON` 预留固定配额（如 ≤10），不参与 40 这种数字排序；总数与常驻上限必须能同时成立 | **已采纳**。核对 `SkillRegistry.java:14, 27` 属实。已在 §3.3、§4.2.1、§7.1、§10 Q5 彻底解耦两个维度：将 `MAX_ALWAYS_ON_SKILLS` 下调为 `≤ 10`，在 `PINNED_SKILL_CAP = 25` 中预留前 10 个保底常驻槽位（剩余 `≥ 15` 槽位归会话业务技能，`10 + 15 ≤ 25` 完全自洽），且 `ALWAYS_ON` 使用受保护命名空间不参与低优淘汰。 |
| **R-05** | "新增集合必须 Mongo+PG 双实现"与当前 Mongo 下线决策冲突，且 P1 的存储 DoD 不可验证 | `design-mongo-decommission.md:99` 观察期明确"不允许在 Mongo 上新增业务写入"；§8.1 却要求 `skill_runtime_stats`、`skill_papercuts` 注册 `ServerApp.registerMongo()` 并双实现；`SkillStoreModule.java:17` 的默认仍是 `mongo`（`orElse("mongo")`）。另外仓库已有 PG 集成测试在缺少 `CORE_AI_PG_TEST_URL` 时静默跳过的先例，"双存储测试全绿"无法作为 DoD | 新实体以 PG 为唯一权威存储；Mongo 仅在 `sys.store.mode=mongo`（自建部署兼容）时可选，禁止部署期 Mongo seed；DoD 改为"PG 存储测试实际执行并给出用例数 + Mongo 模式回归通过" | **已采纳**。核对 `design-mongo-decommission.md:99`、`EvaluationModule.java:39-44` 与 `PgSkillStoreTest.java:34`（`@EnabledIfEnvironmentVariable` 静默跳过机制）完全属实。已在 §8.1 规定全新表（遥测/批次/Papercut）以 PG 为唯一权威存储，不注册新 Mongo 集合、不写部署期 Mongo 迁移，`mongo` 模式绑定 Noop；在 §9 DoD 强制要求配置 `CORE_AI_PG_TEST_URL` 实跑并核验 `executed > 0, skipped == 0`。 |

### 11.3 重要项（MAJOR）

| 编号 | 问题 | 证据 | 修订要求 | 处理结果 |
|---|---|---|---|---|
| **R-06** | 按 Tier 放松门禁与既有契约冲突 | `design-skill-publish-quality-gate.md:251` 明确首版为部署级策略、"后续组织级策略只能增加约束"；而本设计让 DOMAIN 把 `eval.json` 与 5 大章节从 BLOCK 降为 WARN，属于**放松**既有策略 | 二选一并写入决策台账：a) 显式声明本设计**取代**该约束（说明理由与影响面）；b) 保留"只能加约束"——server 策略作为基线不动，DOMAIN 的"宽进"通过**独立的轻量发布通道/subject**实现，而不是放松同一策略 | **已采纳（选方案 a）**。已在 §3.2.1 与 §10.1 D-01 / §10.2 Q2 显式声明取代 `design-skill-publish-quality-gate.md:251` 的单层“只增不减”假设，重新界定全平台不可放松的安全/身份底线与高等级质量契约，避免拆出第二套平行 Skill 存储通道。 |
| **R-07** | P2 遥测缺客户端上报链路 | `SkillTool` 运行在 CLI/Desktop 本地进程，服务端只有 `ServerSkillTool`（`ServerSkillTool.java:68-101`）；文档只写"服务端异步采集器"，没有上传端点、本地技能身份（磁盘技能无 skillId，需 `qualifiedName+digest`）、离线队列与丢弃策略；多副本下"进程内计数 + 批量 upsert"必须用原子增量，否则丢数 | 补客户端 → 服务端的遥测上报设计（端点、鉴权、批量/重试、离线丢弃、去重键、原子增量语义），并明确 CLI/Desktop 各自接入点 | **已采纳**。已在 §5.1 完整补齐 `POST /api/skill-hub/telemetry:batch`、仅针对关联当前 Server 的 `.skill-hub.json` 托管技能按 `(qualifiedName, packageDigest)` 上报（纯本地私有技能零上报）、离线/超时 `1.5s` 立即内存丢弃不落盘、`batchId` 24h 去重表及 PG `ON CONFLICT DO UPDATE` 原子累加 SQL。 |
| **R-08** | `post_load_script_*` 的归因规则未定义 | 一个会话可挂多个技能，脚本报错未必属于任何技能；按现文案实现的错误率是噪声，会驱动错误的降级决策 | 定义归因：SDK 调用复用 `SkillCapability` 归属；shell/python 仅统计引用了 `/skill/<name>` 或该技能资源路径的调用，其余不计数；同时给出"无法归因"桶 | **已采纳**。已在 §5.1.3 将字段更名为 `attributed_script_*`，明确 SDK 调用按 `SkillCapability` 贡献者归因、Shell/Python 仅在命中 `/skill/<name>` 或 `skill.getSkillDir()` 时归因，其余归入会话级 `unattributed` 桶不污染技能统计，且禁止自动降级。 |
| **R-09** | "无需新增规则引擎代码"严重低估工作量 | 除 scope 需从 service 层解硬编码外，还要：撤掉 `SkillQualityGate.java:81` 的 repo 短路、`SkillMetadataRule.java:52` 的 repo 自 pass；策略管理 API 与前端（`core-ai-frontend/src/api/quality.ts:274-299`、`pages/settings/quality/SkillQualityList.tsx`）当前都是单 scope 假设；另需多 scope 的 seed、迁移与并发（expectedGeneration）设计 | 在 P1 交付物中显式列出这些改动与工作量，并把"规则引擎零改动"的表述删掉 | **已采纳**。核对 `SkillMetadataRule.java:52`、`quality.ts:274-303`、`SkillQualityList.tsx:22-24` 属实。已删去“无需新增规则引擎代码”表述，并在 §3.2.3、§8.3.2、§9 P1 完整列出规则拆分、多 scope 存储/CAS、管理接口与前端 Tier Scope Tab 改造清单。 |
| **R-10** | §7 的五层模型与现状不符 | 优先级不是 0/10/20/30/40，实际是 workspace=50、plugin=75、user=100（`CliAgent.java:266-288`）；漏掉 plugin 与 Desktop plugin-store；`SkillRegistry` 的 priority 只决定**同名覆盖**（`SkillRegistry.java:14`、`:27`），不决定装配顺序；`ALWAYS_ON` 若取最低优先级，任何 workspace 同名技能都能静默覆盖平台基线 | 按实际层次重写（并保留 plugin 层），区分覆盖优先级与装配顺序，明确"平台基线技能禁止被本地同名覆盖"或"允许但需显式告警" | **已采纳**。核对 `CliAgent.java:266-288` 与 `PluginSkillRoots.java:24-42` 属实。已在 §7.1 严格保留 `server-session=10 / workspace=50 / repo-manifest=60 / plugin & plugin-store=75 / user=100` 真实层次，解耦覆盖优先级与常驻槽位顺序，并规定 `ALWAYS_ON` 归属受保护系统命名空间禁止同 `qualifiedName` 覆盖、裸名冲突显式告警。 |
| **R-11** | `.core-ai/skills.json` 在本仓库无法被 Git 跟踪 | `.gitignore:55` 忽略整个 `.core-ai`；Desktop 打包从 `docs/skills` stage（`core-ai-desktop/package.json:17`） | 三选一并写入决策：换到仓库根 `skills.json`；或加 `!.core-ai/skills.json` 反忽略；或明确该文件只对用户自有仓库生效、本仓库不适用 | **已采纳**。核对 `.gitignore:55` 属实（且由于 `.core-ai` 为目录级忽略，Git 规范下仅加 `!.core-ai/skills.json` 无法反忽略）。已在 §7.2 与 §10.2 Q8 明确：面向用户业务仓库采用根目录 `core-ai-skills.json`（兼容未忽略的 `.core-ai/skills.json`），且 `core-ai` 自身仓库继续以 `docs/skills/catalog.json` 为唯一真源、不启用该文件。 |
| **R-12** | Description 预算按字符计，对中文失效 | 360 字符 ≈ 90 英文 token，但中文约 250–400 token；§1.2 G5 与 Q5 的"12,000 字符 ≈ 3,000 tokens"同样只在英文成立 | 改为 token 估算口径（CJK 约 1 字/token，ASCII 约 4 字符/token），阈值按 token 定义，4096 字符硬上限仅作 DOS 防护保留 | **已采纳**。进一步核查确认仓库核心模块已有 `ai.core.document.Tokenizer.tokenCount()`（`Tokenizer.java:47`，`CL100K_BASE`）。已在 §4.1 与 §10.2 Q4 全面改用 `Tokenizer.tokenCount(description)` 精确计算 token（`ALWAYS_ON ≤ 120`、`CORE ≤ 250`、`DOMAIN ≤ 500` tokens），保留 `4096` 字符仅作分词前 DoS 防护。 |
| **R-13** | "替代 `ManagedSkillProvisioner` 硬编码"低估了实际重复建设 | CLI 侧只有 `browser-use` 一项；真正的重复在 Desktop：`core-ai-desktop/src/main/skills/managedSkill.ts:8` 自带 marker `.core-ai-desktop.json`、离线 vendored 包、`CuaManager` 安装到 `~/.core-ai/skills/gui-automation` | 定义统一托管协议：掉出 `ALWAYS_ON` 列表是否卸载、本地修改是否保留、未登录/离线如何回退、两个 marker 如何共存 | **已采纳**。核对 `managedSkill.ts:8`、`BuiltinSkills.ts`、`CuaManager.ts`、`docs/skills/catalog.json` 属实。已在 §7.3 定义完整跨端托管协议：宿主耦合技能由 `.core-ai-desktop.json` 权威管理且 CLI 继续礼让；掉出 `ALWAYS_ON` 仅去标记不删用户文件；本地修改一律保留不覆盖；未登录/离线分别回退内置包与本地缓存。 |
| **R-14** | `preset-skills` 的 Tier 判别与 PG 播种缺失 | `SchemaMigrationVPresetSkills.java:54-65` 写入 `namespace=builtin`、`source_type=upload`、`user_id=system`，按 §8.2 默认映射会落成 `DOMAIN` 而非 `CORE`；且 seed 只存在于 Mongo migration，PG 模式没有等价播种 | 明确 `namespace=builtin` 或 `user_id=system` 映射为 `CORE`；给出 PG 模式的播种方案（Flyway 或启动期 idempotent seed） | **已采纳**。核对 `SchemaMigrationVPresetSkills.java:49-70` 属实。已在 §8.2 修正存量映射（`namespace="builtin" && userId="system"` 映射为 `CORE`），并在 P1 新增仅在 PG 模式下执行的启动期幂等播种器 `PresetSkillSeeder`。 |
| **R-15** | IMPORTED 门禁与 repo sync 的失败语义缺失 | `SkillRepoSyncJob.java:66-84` 是 per-skill catch + backoff；加上 `PACKAGE_HYGIENE` BLOCK 后，永久不合规的第三方技能会无限退避重试 | 定义"永久失败"（不重试、UI 可见、需白名单或上游修复）、退避上限、告警与恢复路径 | **已采纳**。核对 `SkillRepoSyncJob.java:68-82` 与 `SkillRepoSyncBackoff.java:17-53` 发现原退避甚至按 `repoUrl` 连坐整个仓库。已在 §3.4 与 §8.5 拆分瞬态网络错误与门禁拒绝：门禁拒绝仅标记单技能当前 `commitHash` 永久 `REJECTED`（保留旧版、同 commit 零重试、不连坐同仓库其它技能）。 |
| **R-16** | 缺失败矩阵、隐私边界与权限模型（且 Q7 的前提不存在） | 文档未覆盖：遥测写失败、策略头缺失、catalog 空快照、检索降级、Papercut 脱敏与保留期、"80% 真实会话采样"的 consent 与 PII；`PUT /api/admin/skills/:id/tier` 等接口未写 RBAC code 与审计；现有 RBAC 只有 `skill.view` / `skill.manage`（`PermissionCodes.java:44-45`）与 `role=admin` 判定（`SkillQualityPolicyService.java:320-325`），**没有 Namespace Owner 角色/实体** | 新增"失败矩阵与回滚"一节；补 RBAC code、审计事件、跨团队可见性；Q7 删掉 Namespace Owner 提法或标注为需新建的权限模型 | **已采纳**。核对 `PermissionCodes.java:20, 44-45, 58-64` 与 `SkillQualityAdminWebServiceImpl.java:31` 属实。已清理 §3.1 与 §10 Q7 中的 Namespace Owner；在 §8.3.2 补齐全部接口 RBAC 注解、服务层校验与审计字段；新增 §8.5“失败矩阵与回滚策略”及 §8.6“隐私边界、真实会话采样合规与数据保留期”。 |

### 11.4 次要项（MINOR）

| 编号 | 问题 | 证据 | 修订要求 | 处理结果 |
|---|---|---|---|---|
| **R-17** | §3.2 矩阵漏 3 条内置规则 | `SkillPermissionUnusedRule`（WARN）、`SkillUnreferencedReferenceRule`（WARN）、`SkillVersionWarningRule`（WARN，仅 repo）均为 `BUILT_IN_RULES` 成员（`SkillQualityGate.java:34-45`） | 补齐三条在各 Tier 的 enforcement，或明确说明它们不进矩阵 | **已采纳**。核对三者源码元信息（`SKILL.PERMISSION_UNUSED`、`SKILL.UNREFERENCED_REFERENCE`、`SKILL.VERSION_BUMP_REPO`）后，已全部补入 §3.2.2 的 12 条完整规则矩阵。 |
| **R-18** | `ALWAYS_ON` 举例不存在 | 当前托管技能仅 `browser-use`（`ManagedSkillProvisioner.java:109-112`），无"基础诊断"类技能 | 换成真实存在的例子，或标注为规划中 | **已采纳**。已在 §3.1 替换为真实存在的 `browser-use` 与 `core-ai-cli-manual`（见 `ManagedSkillProvisioner.java:109-112` 及 `docs/skills/catalog.json:5-27`）。 |
| **R-19** | `search_skills` 与既有 `activate_tools` 形态重叠，打分校准依据不足 | `ToolActivationTool.java:21`（阈值 30）、`:24`（最多 20 条）；`CORE_TIER_BONUS = 10` 相对现有每命中 +5 的权重（`SkillCatalogService.java:35-36`、`:175-176`）明显过大 | 说明两者边界（技能 vs 工具）与复用关系；给出 `CORE_TIER_BONUS` 的校准方法与初始值 | **已采纳**。核对 `ToolActivationTool.java:20-33` 与 `ToolSearchScorer.java:24-29`（名称包含 `+10`、描述包含 `+2`）属实。已在 §4.2.3 阐明两者正交边界，并将 `CORE_TIER_BONUS` 下调为 `3`（仅破除同分或单次弱描述命中，绝不压过名称命中 `+10` 或元数据命中 `+5`）。 |
| **R-20** | "每次最多 8 条"与 catalog 的 namespace 分散策略冲突 | `SkillCatalogService` 每 namespace 最多 3 条（`:34`、`:92-93`），8 条结果可能大量来自少数 namespace | 明确 `search_skills` 是否复用 diversify、是否放开 per-namespace 上限 | **已采纳**。已在 §4.2.3 明确：未传 `namespace` 时复用 `diversify`（每 namespace 最多 3 条 round-robin 填充至 8 条）并返回命中 `namespaces` 统计，引导深挖时传入 `namespace` 参数放开单域上限。 |
| **R-21** | Tier / 托管变更的生效时机未定义 | catalog 快照 30s 刷新（`SkillHubModule.java:30`）；会话内 registry 有缓存与 `invalidateCache()` | 明确"仅新会话生效"或触发现存会话失效的路径，并写进验收 | **已采纳**。已在 §8.4 制定完整生效时机矩阵：Catalog 检索 `<=30s` 收敛；`ALWAYS_ON` 升降级仅对新建会话生效（保护存量会话上下文与 Prompt Cache 稳定）；删除高危技能在下次 `use_skill` 查库时立即阻断。 |
| **R-22** | `SkillAblationReceipt` 的失效与存储未定义 | §8.2 只列字段，没写 digest 变更后凭证失效、报告存哪里、晋升时如何校验 | 补 digest 绑定失效规则、报告存储位置与查询接口 | **已采纳**。已在 §6.2 明确：完整报告存既有 PG `app.eval_runs / app.eval_trials`，`SkillDefinition` 仅存不可变摘要指针；一旦 `entity.digest` 变更且与 `receipt.packageDigest` 不一致，立即判为 `STALE` 并在 P3b 晋升时阻断。 |
| **R-23** | Papercut 状态机、owner 校验与去重未定义 | §8.2 只有 `PUT /api/skills/:id/papercuts/:papercutId`；§5.2 只做会话限流 | 定义状态机（OPEN / RESOLVED / IGNORED）、谁能改、重复上报如何去重 | **已采纳**。已在 §5.2 与 §8.3 完整定义 `OPEN <-> RESOLVED \| IGNORED` 状态机、仅允许 `skill.userId` 所有者（持 `skill.manage`）或人类 `role=admin` 修改状态，以及按 `(skillId, packageDigest, category, normalizedSummary)` SHA-256 指纹去重累加 `occurrence_count`。 |
| **R-24** | `SkillCatalogService` 空快照静默降级会让检索"看起来正常但没有结果" | `:130-140` 刷新失败时返回空快照且只打 warn | 定义降级时 `search_skills` 的返回文案与健康指标 | **已采纳**。核对 `SkillCatalogService.java:130-140` 属实。已在 §4.2.3 与 §8.5 定义 Stale-While-Error 旧快照保留机制及冷启动失败 `degraded = true` 显式不可用文案。 |
| **R-25** | G5 与 Q5 的 token 换算只按英文口径 | §1.2 G5 "40×800 字符 ≈ 8,000 tokens"、Q5 "12,000 字符 ≈ 3,000 tokens" 均为英文假设 | 与 R-12 一并改为双口径（英文/中文），中文场景需按 2–4 倍放大 | **已采纳**（注：原文位置为 §1.2 G2 与 §10 Q5）。已在 §1.2 G2 补充中英文双口径换算（中文可达 24,000–35,000+ tokens），并将 §3.3、§4.1、§10 Q4/Q5 全部统一为 `Tokenizer.tokenCount()` 精确 token 口径。 |

### 11.5 决策建议（Q1–Q7）

| 编号 | 评审建议 |
|---|---|
| **Q1** | 启动**收窄后的 P1**：Tier 字段 + 四套 policy scope + 默认矩阵落库 + IMPORTED 基础扫描 + 管理端升降级与审计；`DESCRIPTION_BUDGET` 在 P1 只上 WARN/SHADOW，等 P2 的检索能力可用后再 BLOCK（否则中文长描述技能在 P1 期间无路可走） |
| **Q2** | 认可放宽，但"缺 5 大章节"应保留 WARN + 详情页显著提示，不能静默通过 |
| **Q3** | 接受，但必须同时定义 repo sync 的"永久失败"语义与白名单入口（R-15） |
| **Q4** | 方向对，阈值改为 token 口径（R-12）：建议 `ALWAYS_ON ≤ 120 tokens`、`CORE` 阻断线 `≤ 250 tokens` |
| **Q5** | 30 过多：建议默认 `ALWAYS_ON ≤ 10`，并给常驻层预留配额；总预算按 token 计（R-04、R-12） |
| **Q6** | 显式工具可行，但需允许"自动挂载（非 `use_skill`）的技能"上报，并加服务端去重（skill + category + summary） |
| **Q7** | 现有 RBAC 没有 Namespace Owner，首版按"平台 Admin only"最省事；同时删掉 §3.1 中"Namespace Owner 晋升 CORE"的表述，避免自相矛盾 |

### 11.6 修订清单（按章节）

- **§3**：R-01（四套 scope + 默认矩阵回退）、R-06（放松 vs 只加约束的决策）、R-16（权限模型）、R-17（补 3 条规则）。
- **§4**：R-02（检索与授权边界）、R-04（配额 vs 常驻上限 vs 优先级）、R-12（token 口径）、R-19、R-20。
- **§5**：R-07（客户端上报链路）、R-08（归因）、R-23（Papercut 状态机）。
- **§6**：R-03（P3 拆分与依赖）、R-22（凭证失效）。
- **§7**：R-10（真实层次与优先级语义）、R-11（`.core-ai` 忽略）、R-13（Desktop 托管链）。
- **§8**：R-05（PG 权威存储）、R-09（工作量与接口）、R-14（preset 播种）、R-16（RBAC/审计）、R-21（生效时机）。
- **§9**：按 §11.5 Q1 收窄 P1；DoD 改为可验证的执行证据（R-05）。
- **新增一节**：失败矩阵与回滚（遥测失败、策略缺失、检索降级、repo 永久失败、Tier 降级、离线场景）、隐私与数据保留。
- **全文**：R-24、R-25 的口径统一；删除不存在的 `SKILL_ASSIGNMENT_REQUIRED` 与 `EvaluationMode = SKILL_ABLATION` 表述（或标注为待实现）。
