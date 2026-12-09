# Core AI Server 知识层（Knowledge Base）V1 技术设计

- **文档版本**：v0.10（2026-12-09，定稿四层渐进披露检索契约 L0–L3：自动摘要 L1 索引、诚实 AND 优先原词 `grep`、阅读时文内互链解析；同步 Phase 1–2 落地状态）
- **状态**：Tech Design（Phase 1 & Phase 2 已实现，Phase 3 待实施）
- **适用模块**：`core-ai-api`、`core-ai-server-db-migration`、`core-ai-server`、`core-ai-cli`、`core-ai-frontend`
- **目标读者**：
  - **产品 / 业务 / 评审人**：读 **§0–§4**（约 5 分钟），即可完整理解并向他人复述整套设计与治理方式；
  - **研发工程师**：读 **§5–§6**，直接对接建表、`core-ai-cli` 命令面、安全边界、工具契约与分阶段落地。

---

## 0. 一页讲清楚（怎么向别人介绍这套设计）

### 0.1 30 秒口述版

> 我们不是在造一个重型向量 RAG 平台，也不是在造“另一个飞书文档”，而是在 `core-ai-server` 上做一层**公司级通用的、极薄的 Markdown 知识底座**。  
> 它按主题/业务/团队/客户隔离成「知识空间」，核心装三类东西：**公司的业务逻辑（端到端业务流程、环节分工、业务规则与口径）**、**`core-ai-server` 上每个 Agent / Skill 的用途手册（解决哪段业务、什么时候用、上下游怎么接、有什么坑）**，以及研发规范、客户品牌红线与站内内容快照。用途手册只写注册表里没有的“业务语义”，版本、工具、权限等实时状态仍以 `core-ai-cli agent / skill / catalog` 查到的注册表为准，不复制。为了避免双写烂尾，支持**真相源分治**：研发/流程文档继续留在 Git 写并走 Git PR，合入后用 `core-ai-cli knowledge sync` 同步为只读镜像（`EXTERNAL`）；非研发运营高频改的业务/客户文档直接在平台里维护（`NATIVE`）。  
> 消费端极度统一：**线上 `core-ai-server` Chat Agent** 在进程内直调 4 个工具（0 Sandbox Pod、红线常驻）；**员工个人 PC 上的 Codex / Antigravity (AGY) / Claude Code** 不额外造 MCP 服务器，而是直接复用平台现成的 **`core-ai-cli`**（查知识走 `core-ai-cli knowledge`，查线上实时 Agent/Skill 走现成的 `core-ai-cli agent / skill / catalog`）。  
> V1 复用现有 PostgreSQL 16 原生词法检索；开工前先拿真实语料做 DeepSeek 探针验证上限，再分阶段落地，根据实测数据决定 V2 要不要加向量。

### 0.2 全局一眼看懂

```mermaid
flowchart LR
    subgraph Input["数据进入 (真相源分治，防双写)"]
        I1["Git 仓库 docs / 官网快照 (CI 或脚本 -> core-ai-cli knowledge sync)"]
        I2["非技术运营 / 团队维护 (Web UI 粘贴转 Markdown 直接改 · 一键复核/审批)"]
    end

    subgraph KB["core-ai-server 通用知识底座 (PostgreSQL 16 · 7 张表)"]
        E["EXTERNAL 只读区 (Git / 官网同步镜像)"]
        N["NATIVE 活文档区 (业务流程 / Agent·Skill 用途手册 / 品牌红线 / 判例)"]
        P["Pinned 必读红线 (Server 每轮动态注入 / CLI 显式列出)"]
        PR["Proposals 提案箱 (局部 Patch/追加 -> 人审批 CAS 合入)"]
    end

    REG["core-ai-server 注册表 (Agent / Skill 实时元数据：版本 · 工具 · 权限 · 状态)"]

    subgraph Consumers["双端统一消费 (零新增协议层)"]
        A1["core-ai-server Chat Agent (主力 DeepSeek · 进程内 0 Pod)"]
        A2["个人 PC (Codex / AGY / Claude Code) -> core-ai-cli knowledge (+ 现成 agent/skill/catalog)"]
    end

    I1 -->|"batch-upsert (单调版本防回滚)"| E
    I2 -->|"Editor 直接修改留修订"| N
    E & N -->|"PG SQL 排序检索 (按页去重)"| A1
    E & N -->|"REST API + 个人 auth.json (受 allow_cli_access 管控)"| A2
    N -.->|"手册按 agent / skill 名称关联"| REG
    REG -.->|"实时状态查注册表, 不复制"| A2
    P -->|"常驻/引导必读"| A1 & A2
    A1 & A2 -->|"propose (仅局部补丁)"| PR
    PR -->|"人点 Approve (CAS 合并)"| N
```

### 0.3 别人一定会问的 6 个问题（标准回答）

1. **和平台已有的 `Skill`、`Dataset`、`Memory` 有什么区别？`Knowledge` 和 `Skill` 怎么转化？**

| 平台模块 | 一句话定位 | 典型内容 | 为什么不能合并 |
|---|---|---|---|
| **Skill** | **程序包（怎么干活）** | 带 `Use when`、步骤 `workflow`、工具声明与 7 维 Eval 的跨业务标准能力 | 重质量门禁、低频打磨、跨业务复用，像“代码/函数库” |
| **Dataset** | **台账（数是多少）** | 业务报表、投放 ROAS、转化指标（结构化数据表） | 需要 SQL 聚合与统计看板，文本仓干不了 |
| **Memory** | **个人笔记（我记得你）** | 某员工的个人偏好与局部记忆（私有、被动沉淀、无审批） | 不能承担跨团队共享、合规审计与即时撤权 |
| **Knowledge** | **共享事实与流程仓（是什么、怎么跑、该用谁）** | 业务流程与规则、Agent/Skill 用途手册、工程规范、品牌红线与站内内容快照 | 共享、高频变化、零 Eval 门槛即改即生效、可版本溯源和撤权 |

> **Knowledge 与 Skill 的关系与转化飞轮**：  
> - **运行时是乘法**：`Agent = Skill（怎么干活的程序） × Knowledge（对谁干活的事实与业务上下文）`。Skill 的 `workflow` 可显式编排“先查哪类 Knowledge 再执行”。  
> - **演化上 Knowledge 是 Skill 的孵化池**：新总结的业务打法/判例先零摩擦落进 Knowledge 当天生效；当同一套流程在多个业务/客户里反复高频命中、且具备“触发条件 + 固定步骤 + 交付标准”时，再把业务特有参数抽离出去、补齐质量门禁与 Eval，**参数化重构晋升为 Skill**（同时把混在旧 Skill 里的特定客户事实反向剥离回 Knowledge）。

2. **为什么个人 PC 的 Codex / AGY / Claude Code 直接走 `core-ai-cli`，而不另建 MCP Server？**  
   四个直接收益：  
   - **架构零割裂**：`core-ai-cli/hub/` 本来就已经是 `agent / skill / dataset / mcp / catalog` 的统一入口，`knowledge` 并列接入即可复用全部登录态（`core-ai-cli --login`）、错误码与输出渲染；  
   - **消灭双份真相源**：本机 Agent 查“线上有哪些我有权的 Agent/Skill”，直接调现成的 `core-ai-cli agent / skill / catalog`（100% 实时且含自己私有资产），**完全不需要把数据库抄成静态 Markdown 放进知识库**；  
   - **零配置、0 常驻 Token 开销**：Codex / AGY / Claude Code 全都有 Shell 能力，装一个极薄通用 Skill 教它们调 `core-ai-cli` 即可三端通用，不用在三个客户端分别配 MCP、不每轮空耗上千 Tool Schema Token；  
   - **白捡 Git CI 同步**：`core-ai-cli knowledge sync` 一行命令把 Git 仓库文档推入 `EXTERNAL`，打破双写。  
   *(仅当未来需接入无 Shell 的纯云端客户端如网页版 Claude.ai 时，V2 再薄包一层 MCP 转发)*。

3. **为什么 V1 不直接上向量数据库？**  
   Gateway 尚未支持 Embedding/Rerank，先上向量会显著增加交付复杂度且引入黑盒调优；现有 PG 16 已装 `pg_trgm` 且原生支持 `tsvector`。我们先拿真实语料在 DeepSeek 上实测词法检索缺口，若确实卡在同义表述，V2 在同一张 `sections` 表加一列向量即可，Server 工具与 CLI 接口零改动。

4. **为什么不把文档塞进 Agent Sandbox 让它用 `grep` 查？**  
   `core-ai-server` 的 Sandbox 是懒加载 K8s Pod（`LazySandbox`），持久卷为单人单写（RWO）。塞进 Sandbox 会让每次轻量查询拉起 Pod 且无法多端并发共享。Server 进程内直接查 PG 既保留 `ls/grep/read` 手感，又 0 Pod 成本、改权即生效。

5. **为什么人类直接编辑，而 Agent 走 Proposal 审批？**  
   让运营改一句也走 PR 太重；让 Agent 自动写主库会造成幻觉自循环和目录失控。**有编辑权的人直接改 `NATIVE` 文档（自动留修订）；Agent 只能提局部修改提案（Proposal），人点一下 Approve 即时全公司生效**。

6. **为什么不用 LLM Wiki 的方式（让 LLM 自己写和维护整个知识库）？**  
   [LLM Wiki](../en/llm-wiki.md) 的做法是：原始资料只读，中间的 Wiki 页面完全由 LLM 编写，每来一份新资料就改写相关的十几个页面，人只负责挑资料、提问题。我们**借了它的形式**：Markdown 载体、不上向量库、Agent 用 `ls / grep / read` 自己翻资料、目录与流水账（`list_spaces` / `ls`、修订历史与检索日志）、定期体检（三栏看板、零命中词榜）、把好答案写回（`propose`）。个人层的 CLI / Desktop Memory 本身就是 LLM Wiki 的做法。  
   **只在一点上不跟：主文档不交给 LLM 写**，人或 Git 是真相源，LLM 只能提局部补丁、人批准才合入。原因：
   - **场景不同**：LLM Wiki 是一个人盯着每次修改；我们是多团队、多客户共用，线上 Agent 直接读这些文档干活，多数修改没人在旁边看。
   - **存的是规定而不是笔记**：品牌禁语、业务规则、Agent 适用边界写错就是线上事故；LLM 改写综合页会悄悄漂移，还会读着自己写的页面继续推导，错误不断累积。
   - **主力模型撑不住整页重写**：DeepSeek-flash 单次只读 16K 字符，整页改写容易截断、丢内容，所以只允许追加和局部替换。
   - **每条内容要有负责人**：流程归业务负责人、手册归 Agent / Skill 负责人，LLM 写的综合页说不清“这条是谁定的”。
   - **跨资料融合会破坏隔离与删除**：把客户 A 的信息揉进共享总结页，空间隔离失效，客户退租时衍生页面也删不干净；我们坚持“一篇文档一个来源、按空间隔离、级联删除”。
   - **资料本身已经整理好**：Git 规范、业务流程、用途手册本身就是“Wiki”，再让 LLM 编一层等于造双份真相源；千页站点每次同步都改十几页，成本高、修改多到审不过来。

   LLM Wiki 的做法会放在不影响权威内容的地方接入：V1.1 会话提炼任务按它的方式提炼知识，但产出一律进提案箱；需要时可设单独的 `/synthesis/` 区放 AI 生成的跨文档总结，明确标注“仅供参考”，不能设为必读红线；个人 Memory 里成熟的笔记再通过提案升到团队知识库。

### 0.4 知识库里放什么（内容地图）

知识库不是什么都装，它装的是**注册表和代码里读不出来、但人和 Agent 做事必须知道的“业务语义”**：

| 内容类型 | 回答什么问题 | 建议路径（`doc_type`） | 真相源与维护人 | 典型消费者 |
|---|---|---|---|---|
| **业务流程与业务规则** | 某项业务端到端怎么跑？每个环节谁负责、由哪个 Agent/Skill 承担？口径、审批、例外怎么定？ | `/processes/<业务线>/<流程>.md`（`Process`）、`/rules/`（`Rule`） | 业务负责人在平台直接维护（`NATIVE`）；和代码一起演进的流程放 Git，CI `sync` 成 `EXTERNAL` | 两端都用：Server 业务 Agent 按流程执行，PC 端研发/PM 查流程做需求 |
| **Agent 用途手册** | 这个 Agent 解决哪段业务？什么时候该用、什么时候不该用？吃什么输入、产出什么？上下游接谁？有哪些已知坑？ | `/agents/<agent-name>.md`（`Guide`） | Agent 的 owner 维护（`NATIVE`，或随 Agent 配置仓 Git 同步） | 选型与复用：“退款这一步该调哪个 Agent？” |
| **Skill 用途手册** | 这个 Skill 提供什么能力？适用于哪些业务场景？被哪些 Agent 挂载？对应流程里哪个环节？ | `/skills/<skill-name>.md`（`Guide`） | Skill 作者维护 | 写新 Agent 时找可复用能力，避免重复造 Skill |
| **研发规范与架构决策** | 服务怎么约定？为什么这么设计？怎么排障？ | `/eng/`、`/adr/`（`Reference` / `Decision`） | 留在 Git，CI `sync` | 主要是 PC 端 Codex / AGY / Claude Code |
| **客户 / 品牌事实与站点快照** | 品牌红线是什么？各门店差异？站内已有哪些页面？ | `/brand/`、`/locations/`、`/site/` | 运营维护或离线脚本 `sync`；放私有空间，默认关闭 CLI | 主要是 Server 业务 Agent |

**三条约定，让业务逻辑和 Agent/Skill 连成一张图：**

1. **用途进知识库，状态查注册表**：手册只写注册表里没有的东西（业务用途、选型理由、组合方式、坑）；版本、挂载的工具、权限、发布状态、是否在线，一律以 `core-ai-cli agent show` / `skill show` / `catalog` 和平台注册表实时结果为准，**不复制、不手抄**。手册头部写明 `agent:` / `skill:` 注册名，人和 Agent 都能据此联查。
2. **流程与能力双向链接**：流程文档在每个环节注明“由哪个 Agent / Skill 承担”并链接到对应手册；手册反过来写明“所属流程”。这样既能从业务找到能力（“这个流程每一步用什么”），也能从能力反查业务（“改这个 Skill 会影响哪些流程”）。
3. **跟着可见性放空间**：`PUBLIC` 的 Agent/Skill 手册和公司级流程放公共空间（如 `platform-guide`、`biz-processes`）；团队私有 Agent 的手册放团队私有空间，避免通过知识库泄露私有资产的存在。

用途手册模板（保持短小，宁可一页说清楚）：

```markdown
# <Agent 名称> 用途手册
- agent: <注册名>　owner: <负责人>　所属流程: /processes/order/refund.md

## 解决什么业务问题
## 什么时候用 / 什么时候不要用
## 输入与产出
## 上下游（前接谁、后接谁）
## 已知限制与踩坑
```

> 典型查询链路：PC 端问“订单退款这一步该用哪个 Agent？” → `knowledge grep` 命中 `/processes/order/refund.md` → 顺着链接读 `/agents/refund-assistant.md` 了解用途和坑 → `core-ai-cli agent show refund-assistant` 确认它当前在线、版本和权限。

---

## 1. 三个典型场景：系统到底怎么用

### 场景 A：研发 / PM 用个人 PC（Codex / AGY / Claude Code）查业务流程与平台玩法
1. 公司业务流程放在公共空间 `biz-processes`：和代码一起演进的流程留在 Git，合并 `main` 后 CI 执行 `core-ai-cli knowledge sync biz-processes ./docs/processes` 同步进只读区；业务方维护的流程和 Agent/Skill 用途手册（`/agents/`、`/skills/`）放在 `NATIVE` 区直接编辑。
2. 研发在本机跑过一次 `core-ai-cli --login`，在 Codex / AGY / Claude Code 里提问：“订单履约流程怎么走的？每一步线上有哪些 Agent 和 Skill 可以直接复用？”
   - 本地 Agent 调 `core-ai-cli knowledge grep biz-processes "订单 履约"` + `read` 拿到流程文档，流程每个环节标注了负责的 Agent/Skill；
   - 顺着链接读 `/agents/<name>.md`、`/skills/<name>.md`，了解每个能力的用途、适用边界和已知坑；
   - 再调现成的 `core-ai-cli agent show` / `skill show` / `catalog` 确认这些 Agent/Skill 当前在线、版本和权限（实时状态以注册表为准）；
   - 若发现手册或流程有遗漏，可调 `core-ai-cli knowledge propose` 提局部补丁（审批后生效）；若发现 Git 同步文档有误，直接改 Git 提 PR 走原生代码评审。

### 场景 B：多门店 / 品牌真相库（Server Chat 防幻觉、防违禁语、顺手纠偏）
1. 运营为客户 Acme 建私有空间 `client-acme`（默认关闭 `allow_cli_access`，高敏数据仅限 `core-ai-server` 进程内受控会话访问），把相关 AM/运营加进 `kb_members`。
2. 品牌禁语（`/brand/rules.md`）勾选 `pinned`，门店差异放 `/locations/<city>/nap.md`（空间可配 `default_stale_days = 90`）。
3. 写稿/回复 Agent 挂载该空间：红线每轮常驻防 DeepSeek 踩雷，回复门店问题遵循**具体路径优先覆盖通则**并附可点击版本引用；对话纠偏时 Agent 调 `knowledge_propose` 提局部补丁，运营一键 Approve 立即生效；客户退租时管理员一键级联物理硬删。

### 场景 C：大批量外部内容索引（如官网 300–1,000 页 SEO 防蚕食与内链）
1. 离线脚本把已发布页面整理成干净 Markdown，通过 `core-ai-cli knowledge sync`（底层调用 `batch-upsert`，带 `source_url` 与单调 `source_version`）推入 `/site/`（`EXTERNAL` 只读镜像）。
2. Agent 调 `knowledge_grep`（默认按文档去重 + `exclude_doc_id`）秒查主题重叠与推荐内链；后台浏览外部文档时清晰展示“同步时间 + 源站直链”，不让运营面对不可编辑灰框发懵。

---

## 2. 核心概念：整个系统只有 5 个词

1. **Space（知识空间）**：按业务线、研发团队或客户隔离的容器。可见性为 `PRIVATE` / `PUBLIC`，通过成员表协作，带 `allow_cli_access` 开关（控制是否允许个人 PC CLI 读取，保护高敏私有库）、可选默认保质期天数（`default_stale_days`），支持彻底物理硬删。
2. **Document（Markdown 文档）**：带规范路径、版本号、通用类型（`Process / Guide / Rule / Reference / Decision / Note`）与可选保质期（`stale_after`）。只分两类来源：
   - `EXTERNAL`：Git CI 或离线脚本同步的只读镜像（如仓库 `docs/`、官网快照）；
   - `NATIVE`：系统内维护的活文档（非研发维护的业务流程、Agent/Skill 用途手册、品牌红线、团队判例），`owner / EDITOR` 可直接改，Agent 可提提案。
3. **Pinned（必读红线）**：仅空间 `Owner / ADMIN` 可标记的必读已发布文档（受 `pinned_budget` 硬上限防滥用）。Server Chat 每轮动态注入；CLI `spaces` 命令显式列出 `pinned_paths`。
4. **Proposal（Agent 变更提案）**：独立于主文档的 PR 表，绑定不可变 `document_id` 与基线版本。只允许新增、追加或局部段落补丁（禁整篇覆写防截断删库），由人审批 CAS 合入。
5. **一套核心操作，两种形态暴露**：
   - **Server Chat 进程内 4 工具**：`knowledge_ls`、`knowledge_grep`、`knowledge_read`、`knowledge_propose`；
   - **本地 PC & CI 统一 CLI**：`core-ai-cli knowledge <spaces | ls | grep | read | propose | sync>`（并列复用现有 `core-ai-cli agent / skill / dataset / catalog`）。

---

## 3. 知识库治理与管理（防三个月烂尾）

> 不依赖“运营每周通读文档打扫卫生”，靠**真相源分治 + 数据驱动待办队列 + 极简角色**把人工维护成本压到最低。

1. **空间克制与角色清晰**：
   - 公司公共空间（`PUBLIC`）由平台管理员创建，初期控制在 2–4 个（如 `biz-processes`、`eng-handbook`、`platform-guides`）；团队/客户私有空间（`PRIVATE`）按需创建；个人碎笔记进 `Memory` 不进公共空间。
   - 三角色：`Owner / ADMIN`（实名负责、支持离职移交、**唯一有权勾选 `Pinned`**、管成员与硬删）、`EDITOR`（直编 `NATIVE` + 审提案）、`VIEWER`（查阅与检索；不默认开放无节制 `propose` 防审批箱被刷爆，提案需有提议权）。
2. **真相源分治（防双写）**：
   - 研发规范/代码侧流程留在 **Git**（Git PR 即审批，merge 后 CI 跑 `core-ai-cli knowledge sync` 同步到 `EXTERNAL`）；
   - 非技术运营高频改的业务/客户文档才直接在平台 UI 维护 `NATIVE`。
3. **事件化巡检（复用已有字段，零重型报表系统）**：
   - **待审提案箱（`proposals`）**：顺手 Review Diff 一键 Approve/Reject，超 14 天未审标黄提醒防积压；
   - **高频零命中词榜（`search_logs where hit_count = 0`）**：直接暴露大家和 Agent 最常查但库里缺失的知识盲区，只补真缺的内容；
   - **三栏健康看板（`documents`）**：高频 Top 榜（跨业务高频复现的指南评估**晋升为 Skill**）/ 已过期队列（确认未过时点一下**「确认有效 Verify」**即刷新 `verified_at` 并顺延保质期，无需伪造编辑）/ 30 天未读僵尸榜（合并或归档清噪音）；
   - **人员离职 & 客户退租**：禁用账号或移出 `kb_members` → Web、Server 旧会话封存、PC `core-ai-cli` **三端秒级同时失效**；客户退租走「归档 → 管理员级联物理硬删」。

### 3.4 前端交互架构与知识评估指标展示

为了不把知识库做成信息孤岛或重型 Confluence 仿品，前端收敛为**「1 个单屏工作区 + 2 个业务嵌入点」**：

1. **导航定位（留在 `Registry` 下，不增顶层菜单，避免多栏挤压）**：
   - 入口放在 `Registry › Knowledge`（`/knowledge`），保持现有顶层导航精简；
   - 位于空间总览（`/knowledge`）时 `Registry` 侧栏完整展开；**进入具体空间（`/knowledge/:kbId/...`）后，`Registry` 侧栏自动收起为 `48px` 图标栏**（可随时一键展开），释放完整阅读与写作宽度。
2. **统一文档工作区（读与写合一，零空仪表盘阻挡）**：
   - **左栏（目录与轻治理）**：顶部空间切换器（下拉秒切或回空间总览）+ 搜索框（支持本空间/全部空间与 `⌘K`）+ 目录树（仅对 📌 必读、🔗 Git 只读、🟡 过期打极简标）+ 底部三个轻量入口（`待处理`、`评估与洞察`、`空间设置`）。
   - **右栏（原地读与写，方案 A）**：取消常驻右栏与独立编辑页；默认居中舒适阅读，标题下按需显示一行式 `Agent/Skill` 注册表实时状态条与一行式文档评估摘要，点「编辑」原地切换为**所见即所得富文本 Markdown 编辑器**（底层仍存纯 Markdown，粘贴飞书/网页自动转 Markdown，支持 `@` 插入 Agent/Skill/文档链接，角落随时一键切「Markdown 源码」视图）；历史版本与单篇评估按需从右侧抽屉滑出，路径自动生成并折叠至文档属性。
3. **双层知识库评估指标展示（回答“哪些被用了”与“是否提升了质量”）**：
   - **单篇微观（文档抽屉）**：单篇文档（按版本 `doc@vN`）的 **L1 曝光 → L2 深读 → L3 采纳引用 → L4 人工点击核验** 四级漏斗、关联会话赞/踩与下一轮用户纠偏率、抽样 LLM 归因（`grounded` / `used` / `helpful`）、反向引用流程与差评会话直达链接。
   - **空间宏观（左栏 `评估与洞察`）**：
     - 四级使用漏斗与核心健康卡片（零命中率、引用好评/纠偏率、抽样归因、Knowledge Papercuts 摩擦事件：`ZERO_HIT_LOOP` / `READ_WITHOUT_CITE` / `STALE_CITED` / `PINNED_OVERFLOW`）；
     - **可操作问题诊断表**：自动分桶标出**毒文档（高引用高差评）**、**过期仍被引用**、**高曝光低采纳噪声文档**、**30 天零曝光僵尸文档**与**候选晋升 Skill 的跨业务高频文档**，每行直接配修复动作；
     - **知识盲区榜**（`search_logs` 高频零命中查询词，区分 `Chat`/`CLI`，支持一键从盲区词建文档）；
     - **严格因果评测区**（直接联动现有 `Evaluations` 配对回放与 `Agent Comparison` 盲测胜率，避免线上选择偏差导致的辛普森悖论）。
   - **数据演进**：零命中盲区、过期复核与深读计数复用 `V71__knowledge.sql`（`search_logs` + `documents`）；完整四级漏斗、赞踩归因与 Papercuts 在 Phase 4 增补轻量按天聚合表 `knowledge.doc_usage_daily`（复用 `app.skill_runtime_stats` 模式）。
4. **两个核心业务嵌入点**：
   - **Chat 对话内**：复用 `ResourcePicker` 挂载空间；点击引用角标在右侧滑出原文核验抽屉（复用 `ArtifactDrawer` 形态，高亮行号并计入 L4 核验）；Agent 发起 `knowledge_propose` 时在对话流内直接渲染 Diff 审批卡，有权限成员当场批准合入。
   - **AgentEditor 内**：与 Tools / Skills / Datasets 同级挂载知识空间，公开 Agent 前置置灰/禁选私有空间。

---

## 4. V1 范围裁剪（做与不做）

| 维度 | V1 明确要做 | V1 明确砍掉（推至 V1.1 / V2） |
|---|---|---|
| **内容接入** | UI 直接编辑 + **粘贴自动转 Markdown**；`batch-upsert` 纯 JSON 批量接口（带 `source_version` 防回滚）+ **`core-ai-cli knowledge sync`**（覆盖 Git CI 与官网快照同步）；**业务流程与 Agent/Skill 用途手册**按 §0.4 的路径约定人工维护，手册按注册名关联注册表 | 平台 Agent/Skill 元数据的静态复制镜像（版本/工具/权限改由 `core-ai-cli agent/skill/catalog` 实时查）、在线爬虫/SSRF、ZIP 解压、PDF/DOCX 转换、异步导入队列、OKF Frontmatter 双向解析 |
| **消费入口** | **Server 进程内 4 工具**（交互式 Chat Agent，0 Pod）+ **`core-ai-cli knowledge`**（覆盖 Codex / AGY / Claude Code 与 CI，复用 `HubCredentialResolver`） | HTTP MCP Server（V2 仅在需接入无 Shell 纯云端客户端时再薄包）；Run / Schedule / Webhook / Workflow / SubAgent / Hub / 公开分享（V1 遇知识挂载显式 Fail-Closed）；外部 `api` 用户（`ctk_/cmk_`）访问 |
| **协作与审批** | `owner / EDITOR` 直编 `NATIVE` 立即生效（留修订）+ 一键「确认有效 Verify」；`proposals` 专供局部 Patch/追加 | 人类改一句也要走审批、`CONFLICT_ALERT` 状态机、后台定时 Distiller、自动把 Knowledge 转成 Skill |
| **检索与工具** | **四层渐进披露（L0–L3）**：L0 `Pinned` 动态常驻 → L1 自动摘要目录索引（`ls`，≤ 200 篇全量展示、超 200 篇顶层目录聚合）→ L2 诚实原词 `grep`（零停用词/2-gram 魔数，AND 优先 + 仅 0 命中回退 OR + 按文档去重）→ L3 精确行号 `read` + 文内互链解析；明确「具体路径优先覆盖通则」 | 向量/Embedding/Rerank、人工停用词表与 CJK 2-gram 暴力切词、正则模式、`mode(terms\|phrase)` 冗余开关、`attributes` 复杂过滤 |
| **权限与安全** | `kb_members` + `allow_cli_access` 高敏空间隔离 + 空间硬删；每轮/每次 CLI 请求实时鉴权（仅认内部用户）；**撤权封存旧会话**；`EXTERNAL` 防注入包裹（保护 Server 与本地 Shell Agent） | 文档级 ACL、企业用户组同步 |
| **度量与前端** | `search_logs`（区分 `server_chat` / `cli`）+ `documents` 轻量计数 + Phase 4 按天聚合表 `doc_usage_daily`（L1→L4 漏斗与 Papercuts）；`Registry` 下自动收起图标栏的单屏工作区（原地所见即所得/源码切换、待处理、评估与洞察、空间设置）+ Chat 引用抽屉/内联审批 + AgentEditor 绑定 | 独立检索测试台、复杂通用三方合并编辑器、多维度自定义 BI 拖拽报表 |

---

## 5. 推进路线：先探针验真，再分阶段落地

> 吸取多模型评审共识：**不要等整套代码都写完才发现 DeepSeek 搜不准**。把真实验证提到第 0 步，并在检索打通阶段设硬砍线闸门。

### Step 0（开工前验证探针，先不写正式 Java 模块）
1. 导出并冻结 **真实测试语料**：真实业务流程与工程规范样本 + 1 个客户品牌库（50–200 篇，含禁语、层级冲突、无答案负例）+ 1 份站点快照（300–1,000 页）；
2. 用极简脚本把 `grep`（按文档去重）+ `read` 接进单人会话，让线上主力 **DeepSeek** 跑 20 个真实任务；
3. 看第一手数据：**漏查率、错引率、是否需要 `sections` 切段**——确认词法方案站得住再进 Phase 1。

### 分阶段实施计划（安全契约从 Phase 1 同步落地）

| 阶段 | 核心交付 | 验收与硬闸门 |
|---|---|---|
| **Phase 1：数据底座、CRUD 与同步** | `V71__knowledge.sql` 建表与权限（`hasInternalPermission` + `kb_members` + `allow_cli_access` + 硬删 + 移交 Owner）；文档 CRUD / 修订 / 一键 Verify / 路径规范化 / `NATIVE & EXTERNAL` / `batch-upsert`（含 `source_version`）；`core-ai-cli knowledge sync`；前端 `Registry` 下空间总览、自动收起图标栏的两栏工作区、所见即所得/源码切换编辑、历史版本抽屉、空间设置与基础健康信号 | 能用 CLI 一条命令把 Git `docs/` 或 1,000 页快照同步入库，编辑留修订，乱序快照不回滚，硬删彻底级联清除 |
| **Phase 2：检索、Server 工具与 CLI 查读闭环** | `KnowledgeSearchTerms` + SQL 排序检索（按页去重与超时）+ 精确行号引用；接通 Server Chat 进程内工具（含动态 `Pinned`）与 **`core-ai-cli knowledge spaces / ls / grep / read`**（支持 `--json`）；**1,000 页并发压测（1 vCPU CNPG P95）** | **Go/No-Go 闸门**：DeepSeek 与本机 Codex/AGY/CC 均能自主查对文档并给出准确引用；若词法召回远不达标，先暂停 `proposals` 优先攻检索 |
| **Phase 3：提案闭环与全量安全防线** | `knowledge_propose`（Server Chat 与 `core-ai-cli knowledge propose` 共用，仅局部 Patch/追加）+ 审批 CAS 合入；全量 Fail-Closed 拦截（发布硬校验、撤权封存旧会话、`allow_cli_access` 隔离、`EXTERNAL` 防注入包裹、`AgentRunner` / `Workflow` / `SubAgent` / `TaskTool` / `SessionShare`）；前端提案审批与 Chat 引用跳转 | 跨用户越权、撤权防复述、高敏空间拒 CLI、外部 `api` 用户拒访、ABA 提案防错改、16K 截断防删库、禁分享测试全绿 |
| **Phase 4：评估洞察与评测定型** | 增补按天聚合表 `knowledge.doc_usage_daily` 与 Papercuts 采集；前端「评估与洞察」面板（L1→L4 四级漏斗、问题文档诊断、零命中盲区榜、单篇文档评估抽屉、联动 `Evaluations`/`AgentComparison`）；以 **DeepSeek** 为主基线跑冻结金标配对回放（无知识 vs 词法工具 vs 工具+pinned vs 离线向量对照）+ 盲测 | 产出真实评测对比报告，客观决定 V2 是否及在哪些空间加向量 |

---

## 6. 工程规格参考（供研发实现直接对照）

### 6.1 数据库 Schema（`V71__knowledge.sql`）

> 源码核实：当前最新迁移为 `V70__sandbox_events.sql`，`pg_trgm` 已在 `V13` 安装。零新增 PG 扩展、零新 Maven 依赖；手写 SQL + `@Column` 行类注册 `db().view(...)`；不绑定 JDBC 数组参数；SQL 不含单引号字面量。

```sql
CREATE SCHEMA IF NOT EXISTS knowledge;

-- Flyway 执行原生 SQL，绕开 core-ng validateSQL 禁止单引号字面量的限制
CREATE OR REPLACE FUNCTION knowledge.build_tsv(p_title TEXT, p_heading TEXT, p_content TEXT)
RETURNS tsvector LANGUAGE sql IMMUTABLE AS $$
    SELECT setweight(to_tsvector('english', coalesce(p_title, '')), 'A')
        || setweight(to_tsvector('simple',  coalesce(p_title, '')), 'A')
        || setweight(to_tsvector('english', coalesce(p_heading, '')), 'B')
        || setweight(to_tsvector('simple',  coalesce(p_heading, '')), 'B')
        || setweight(to_tsvector('english', coalesce(p_content, '')), 'C')
        || setweight(to_tsvector('simple',  coalesce(p_content, '')), 'C');
$$;

CREATE OR REPLACE FUNCTION knowledge.build_tsquery(p_query TEXT)
RETURNS tsquery LANGUAGE sql IMMUTABLE AS $$
    SELECT websearch_to_tsquery('english', coalesce(p_query, ''))
        || websearch_to_tsquery('simple',  coalesce(p_query, ''));
$$;

-- 1. 知识空间
CREATE TABLE knowledge.knowledge_bases (
    id                 TEXT PRIMARY KEY,
    name               TEXT        NOT NULL,
    description        TEXT,
    owner_user_id      TEXT        NOT NULL,
    visibility         TEXT        NOT NULL DEFAULT 'PRIVATE',  -- PRIVATE | PUBLIC
    allow_cli_access   BOOLEAN     NOT NULL DEFAULT FALSE,      -- PUBLIC 默认 TRUE；PRIVATE 默认 FALSE（防高敏库落盘本机）
    pinned_budget      INTEGER     NOT NULL DEFAULT 4000,
    default_stale_days INTEGER,                                 -- 可选默认保质期天数（如客户/活动空间设 90，工程/流程留空）
    status             TEXT        NOT NULL DEFAULT 'ACTIVE',   -- ACTIVE | ARCHIVED
    created_at         TIMESTAMPTZ NOT NULL,
    updated_at         TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_kb_owner ON knowledge.knowledge_bases (owner_user_id, updated_at DESC);
CREATE UNIQUE INDEX ux_kb_owner_name ON knowledge.knowledge_bases (owner_user_id, name) WHERE status = 'ACTIVE';

-- 2. 空间成员
CREATE TABLE knowledge.kb_members (
    kb_id          TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    user_id        TEXT        NOT NULL,
    role           TEXT        NOT NULL,                        -- VIEWER | EDITOR | ADMIN
    created_by     TEXT        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (kb_id, user_id)
);
CREATE INDEX ix_kb_members_user ON knowledge.kb_members (user_id, kb_id);

-- 3. 文档主表（单篇 <= 512 KB；单空间 <= 3,000 篇 / 100 MB）
CREATE TABLE knowledge.documents (
    id               TEXT PRIMARY KEY,                          -- 不可变 ID，提案与引用均绑定此 ID
    kb_id            TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    path             TEXT        NOT NULL,                      -- 规范化路径：'/' 开头、'.md' 结尾、NFC、禁 '..'
    doc_type         TEXT        NOT NULL DEFAULT 'Note',       -- Process | Guide | Rule | Reference | Decision | Note
    managed_by       TEXT        NOT NULL DEFAULT 'NATIVE',     -- NATIVE | EXTERNAL
    title            TEXT        NOT NULL,
    summary          TEXT,
    content          TEXT        NOT NULL DEFAULT '',
    content_sha256   TEXT        NOT NULL,
    version          INTEGER     NOT NULL DEFAULT 1,            -- 乐观锁
    source_version   BIGINT,                                    -- EXTERNAL 单调版本号，防乱序回滚
    source_url       TEXT,                                      -- 外部源链接（Git URL / 官网页面 URL）
    source_ref       TEXT,                                      -- 血缘：manual | cli-sync | batch-upsert | proposal:<id>
    stale_after      DATE,                                      -- 留空表示不过期；或继承空间 default_stale_days
    verified_by      TEXT,
    verified_at      TIMESTAMPTZ,
    pinned           BOOLEAN     NOT NULL DEFAULT FALSE,
    pinned_priority  INTEGER     NOT NULL DEFAULT 100,
    status           TEXT        NOT NULL,                      -- DRAFT | PUBLISHED | ARCHIVED
    char_count       INTEGER     NOT NULL DEFAULT 0,
    read_count       INTEGER     NOT NULL DEFAULT 0,            -- 轻量热度计数，支撑首页三栏看板
    last_read_at     TIMESTAMPTZ,                               -- 支撑 30 天未读僵尸文档筛选
    created_by       TEXT        NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL,
    updated_by       TEXT        NOT NULL,
    updated_at       TIMESTAMPTZ NOT NULL
);
CREATE UNIQUE INDEX ux_kb_documents_path ON knowledge.documents (kb_id, path) WHERE status <> 'ARCHIVED';
CREATE INDEX ix_kb_documents_tree ON knowledge.documents (kb_id, status, path);
CREATE INDEX ix_kb_documents_pinned ON knowledge.documents (kb_id, pinned_priority, path)
    WHERE pinned AND status = 'PUBLISHED';

-- 4. 修订历史（只追加：审计 + @vN 历史版本读取）
CREATE TABLE knowledge.document_revisions (
    document_id    TEXT        NOT NULL REFERENCES knowledge.documents (id) ON DELETE CASCADE,
    kb_id          TEXT        NOT NULL,
    version        INTEGER     NOT NULL,
    path           TEXT        NOT NULL,
    title          TEXT        NOT NULL,
    content        TEXT        NOT NULL,
    status         TEXT        NOT NULL,
    change_note    TEXT,
    source_ref     TEXT,
    changed_by     TEXT        NOT NULL,
    changed_at     TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (document_id, version)
);
CREATE INDEX ix_kb_revisions_kb ON knowledge.document_revisions (kb_id, changed_at DESC);

-- 5. 段落索引表（按标题切分，识别代码块；V2 加 embedding halfvec 列的位置）
CREATE TABLE knowledge.sections (
    id            TEXT PRIMARY KEY,
    kb_id         TEXT        NOT NULL,
    document_id   TEXT        NOT NULL REFERENCES knowledge.documents (id) ON DELETE CASCADE,
    ordinal       INTEGER     NOT NULL,
    heading_path  TEXT,
    content       TEXT        NOT NULL,
    search_text   TEXT        NOT NULL,                         -- title + heading_path + content，NFKC 小写
    search_tsv    tsvector    NOT NULL,
    start_line    INTEGER     NOT NULL,
    end_line      INTEGER     NOT NULL
);
CREATE INDEX ix_kb_sections_doc ON knowledge.sections (document_id, ordinal);
CREATE INDEX ix_kb_sections_kb ON knowledge.sections (kb_id, document_id);
CREATE INDEX ix_kb_sections_tsv ON knowledge.sections USING gin (search_tsv);
CREATE INDEX ix_kb_sections_trgm ON knowledge.sections USING gin (search_text gin_trgm_ops);

-- 6. 变更提案表（类 Git PR：绑定不可变 document_id，防 ABA 错改）
CREATE TABLE knowledge.proposals (
    id                   TEXT PRIMARY KEY,
    kb_id                TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    patch_mode           TEXT        NOT NULL,                  -- CREATE | APPEND | REPLACE_SECTION
    target_document_id   TEXT        REFERENCES knowledge.documents (id) ON DELETE CASCADE,
    target_path          TEXT        NOT NULL,
    base_version         INTEGER,                               -- 读取时的文档版本，审批时做 CAS
    heading_path         TEXT,                                  -- REPLACE_SECTION 定位段落
    old_text             TEXT,                                  -- REPLACE_SECTION 精确替换原片段
    new_text             TEXT        NOT NULL,                  -- 新增/追加/替换内容
    doc_type             TEXT        NOT NULL DEFAULT 'Note',
    title                TEXT,                                  -- CREATE 必填；更新时可选
    reason               TEXT        NOT NULL,
    evidence_ref         TEXT,                                  -- session:<id> | cli:<host/note>
    stale_after          DATE,
    status               TEXT        NOT NULL DEFAULT 'PENDING',-- PENDING | APPROVED | REJECTED
    proposed_by_user_id  TEXT        NOT NULL,
    session_id           TEXT,
    reviewed_by          TEXT,
    reviewed_at          TIMESTAMPTZ,
    review_note          TEXT,
    created_at           TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_kb_proposals_kb_status ON knowledge.proposals (kb_id, status, created_at DESC);

-- 7. 检索日志（保留 90 天，支撑零命中盲区榜与双端评测）
CREATE TABLE knowledge.search_logs (
    id            TEXT PRIMARY KEY,
    kb_id         TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    source        TEXT        NOT NULL DEFAULT 'server_chat',   -- server_chat | cli
    user_id       TEXT,
    agent_id      TEXT,
    session_id    TEXT,
    query         TEXT        NOT NULL,
    parsed_terms  TEXT        NOT NULL,
    hit_count     INTEGER     NOT NULL,
    top_doc_ids   TEXT,
    latency_ms    INTEGER     NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_kb_search_logs_time ON knowledge.search_logs (created_at);
```

### 6.2 工具、检索与 `core-ai-cli` 硬契约（四层渐进披露 L0–L3）

> 设计原则：**不替强模型做自作聪明的词法猜测，也不向弱模型隐藏真相**——用确定性摘要目录做语义路由，用诚实原词 `grep` 做精确查证，把拆词、换词与追链留给模型自己。

1. **L0 必读红线（`KnowledgePinnedLifecycle`）**：每轮构建系统提示前实时重查当前用户仍有权的空间，按 `pinned_priority` 在 `pinned_budget` 内注入已发布的 `Pinned` 文档并标注具体路径覆盖通则；超预算的必读路径以列表显式告知，供模型按需 `read`。
2. **L1 自动摘要索引（`ls` + `KnowledgeValues.extractSummary`）**：
   - 文档创建/更新/批量同步时若未显式提供 `summary`，自动从正文首段有效文字确定性提取 ≤ 120 字符摘要（跳过标题、围栏代码块与表格）；
   - `knowledge_ls` 与 `core-ai-cli knowledge ls` 对 ≤ 200 篇的空间直接返回全量 `path + title + summary` 目录索引，让模型一轮扫目录即可完成同义理解与快速 `NOT_FOUND` 判断；对 > 200 篇的大空间（且未传 `prefix`）先按顶层目录输出篇数分布，引导模型按目录钻取或直接 `grep`。
3. **L2 诚实原词 `grep`（`KnowledgeSearchTerms` + `KnowledgeSearchService` + `KnowledgeSearchRanker`）**：
   - **极简原词解析器（零停用词表、零 CJK 2-gram）**：仅做 NFKC 小写、引号短语整体保留、去外围标点，保留全部否定词（`"不要"` / `"禁止"` / `"not"`）与标识符（`refund-assistant`、`/processes/order.md`），最多取 8 词；
   - **AND 优先、诚实回退**：SQL 层按实时鉴权后的 `kb_id` + `status = 'PUBLISHED'` + `starts_with(d.path, ?)` 过滤，独立只读事务设 `SET LOCAL statement_timeout = 3000`；先查**所有词同时命中**（ASCII 英文词同时匹配 `search_tsv @@ knowledge.build_tsquery(?)` 与 `LIKE`，中文与标识符走 `LIKE` 精确匹配）；仅当严格全词命中为 0 时才回退到任意词命中，并在 `hint` 中如实告知；
   - **确定性排序与按文档去重**：按命中词数 → 标题/路径（+3）> 章节标题（+2）> 正文（+1）+ 完整短语加分排序；默认按文档去重（第一名文档若存在另一强命中章节可附第 2 段），支持 `exclude_doc_id` 与 `limit <= 20`，返回精确 `snippet_start_line` / `snippet_end_line`、`doc_version`、`coverage`、`citation` 与 `managed_by` / `[STALE]` 标记，并全量记录 `knowledge.search_logs`（区分 `server_chat` / `cli` / `web`）。
4. **L3 精确行号阅读与文内互链解析（`read`）**：
   - 接受 `doc_id` 或 `path` + 可选 `version`（支持读 `document_revisions` 历史版）+ `start_line / max_lines`，回显同一 `doc_version` 与带行号正文（单次 ≤ 16,000 字符，附 `next_start_line`）；
   - 自动解析正文里的站内 Markdown 链接（如 `[退款助手](/agents/refund-assistant.md)`）并批量反查返回 `links`（`doc_id`、`path`、`title`），让模型 1 跳追完“流程 → Agent/Skill 手册”；
   - 若为 `EXTERNAL` 镜像文档，外层统一包裹 `[EXTERNAL_UNTRUSTED_CONTENT]` 边界（**同时保护 Server Agent 与拥有本机 Shell 权限的 Codex / AGY / Claude Code**）；非 `WEB` 最新版阅读自动累加 `read_count` 与 `last_read_at`。
5. **`propose` 契约（Phase 3）**：仅对有写/提议权限的调用者与 `NATIVE` 文档开放（Server Chat 需同时满足挂载配置 `allowPropose = true`；CLI 需空间 `allow_cli_access = true` 且调用者具备 `EDITOR / ADMIN / owner` 或空间显式开启成员提议）；仅支持 `CREATE` / `APPEND` / `REPLACE_SECTION`，**禁止整篇覆写**；审批合入校验 `target_document_id + base_version + status='PUBLISHED'`，且字数缩水 >10% 强制人工二次确认。
6. **`core-ai-cli knowledge` 命令面**（位于 `core-ai-cli/src/main/java/ai/core/cli/hub/knowledge/`，复用 `HubCommandBase`、`HubCredentialResolver`、`HubClient`、`HubRenderer`）：
   - `core-ai-cli knowledge spaces [--json]`：列出有权且 `allow_cli_access = true` 的空间及各空间 `pinned_paths`；
   - `core-ai-cli knowledge ls <space> [--prefix <dir>] [--all] [--json]`；
   - `core-ai-cli knowledge grep <space> "<keywords>" [--prefix <dir>] [--exclude-doc <id>] [--limit 8] [--json]`；
   - `core-ai-cli knowledge read <space> <docId|path> [--version N] [--start-line 1] [--max-lines 200] [--json]`；
   - `core-ai-cli knowledge propose <space> --mode <create|append|replace_section> ... --reason "..."`（Phase 3）；
   - `core-ai-cli knowledge sync <space> <local-dir> [--prefix /docs/] [--source-url-base <url>] [--prune]`（按文件 SHA-256 增量调用 `batch-upsert` + 单调 `source_version`，供 Git CI 与离线脚本同步 `EXTERNAL` 镜像）。
   - 配一份极薄全局 Skill 给本机 Codex / AGY / Claude Code：查线上实时 Agent / Skill / Dataset 走现成 `core-ai-cli agent / skill / catalog / dataset`，查业务流程与规范走 `core-ai-cli knowledge`。
7. **版本化引用格式**：`kb:<kbId>:<docId>@v<version>#L<start>-L<end>`（前端按 `docId` 与 `version` 渲染可点击角标并在 Chat 右侧 `KnowledgeCitationDrawer` 高亮原文行号，规避同路径重建歧义）。
8. **层级覆盖规则**（写入 Server System Prompt 与 CLI 说明）：同一空间内更具体路径与通用规则同时命中且均有效时，**更具体路径优先**；同级存在未解冲突时须明示用户。

### 6.3 安全与数据生命周期硬红线

1. **权限基座**：抽象 `KnowledgePrincipal`（预留 V1.1 Workflow/SubAgent/Sandbox `--session` 扩展位，V1 仅实现内部人类用户，涵盖 Web 登录态与 `core-ai-cli --login` 的个人 `coreai_/cai_` Key）；严禁调用 `PermissionService.has()`（对 `api` 用户恒 `true`），全部走 `PermissionService.hasInternalPermission` + `RoleRegistry.ROLE_ADMIN`，V1 拒绝所有外部 `api` 用户（`ctk_/cmk_`）。
2. **高敏空间与 CLI 隔离（`allow_cli_access`）**：`PUBLIC` 空间默认 `true`，`PRIVATE` 空间默认 `false`。当 `allow_cli_access = false` 时，CLI 查/读/提议请求一律返回 403，确保高敏客户私有数据不经本机 CLI 落盘或外流至个人 PC 外部模型商。
3. **每轮实时鉴权 + 撤权封存旧会话**：每次工具调用、每次 CLI 请求与动态 `KnowledgePromptInject` 均实时校验读权；Server 会话记录读过的私有 `kb_id`，**续聊与 `SessionRestoreHelper` 跨 Pod 重建前复核，任一私有空间失权即封存旧会话并提示另开空上下文**。
4. **发布硬校验**：写在 `AgentPublishService` 服务层（不依赖可被 `QualityExemptions` 跳过的质量门禁）——非个人分支 Agent 发布时挂载空间必须全为 `PUBLIC`；公开转私有存在已发布非个人 Agent 引用时直接拒绝。
5. **未接入路径全量 Fail-Closed**：`AgentRunner`（Schedule / Webhook / API Run / A2A）、`WorkflowPrivateAgentSafetyValidator`、`SubAgentAssembler`、`SessionShareService`（禁分享带知识挂载会话）、`TaskTool`（派生子 Agent 显式剥离 `KnowledgeToolProvider` 与 `KnowledgePromptInject`）、`AgentPortService`（导出剥离私有 `kbId`）。
6. **退租与遗忘硬删**：空间支持「归档 → 管理员硬删」，级联物理删除 `documents / document_revisions / sections / proposals / search_logs`，并同步封存引用过该空间的历史会话。

### 6.4 代码落点

- `core-ai-server-db-migration`：`V71__knowledge.sql`
- `core-ai-api`：`ai.core.api.server.knowledge`、`AgentKnowledgeConfigView`、`SessionConfig`
- `core-ai-server`：
  - `KnowledgeModule`（`ServerApp.loadDatasetModules()` 中 `DatasetModule` 之后加载）
  - `ai.core.server.knowledge.*`（Base / Member / Document / Proposal / Search / Paths / SectionSplitter / SearchTerms / AccessRegistry / `store/PgKnowledge*Store` / `tool/KnowledgeToolProvider & 4 Tools`）
  - `ai.core.server.session.SessionKnowledgeHelper` + `KnowledgePromptInject`
  - 边界加固：`AgentPublishService`、`SessionRestoreHelper`、`WorkflowPrivateAgentSafetyValidator`、`AgentRunner`、`SubAgentAssembler`、`SessionShareService`、`TaskTool`、`AgentPortService`、`AgentViewHelper`、`PermissionCodes`（`KNOWLEDGE_VIEW` / `KNOWLEDGE_MANAGE`）
- `core-ai-cli`：
  - `ai.core.cli.hub.knowledge.*`（`KnowledgeCommand` / `Spaces` / `Ls` / `Grep` / `Read` / `Propose` / `Sync` / `KnowledgeHubClient` / `KnowledgeRenderer`，注册至主 CLI 子命令）
- `core-ai-frontend`：`SectionLayout.tsx`（可折叠图标栏）、`RegistryLayout.tsx`、`App.tsx`、`Layout.tsx`、`api/knowledge.ts`、`pages/knowledge/`（空间总览、统一文档工作区含所见即所得/源码切换、待处理队列、评估与洞察面板、空间设置）、`AgentEditor.tsx`、`ChatMessagesPanel.tsx` + `markdownSanitizeSchema.ts`

---

## 附录：演进与历史备忘

- **V1.1**：开放 Workflow / Runner / SubAgent / Sandbox `--session` CLI 收敛（复用 `KnowledgePrincipal`）、后台定时 Distiller 离线提炼进 Proposal Inbox、**人审辅助「Knowledge → Skill 草案晋升（Promote to Skill）」**、OKF Frontmatter 导出；**Agent/Skill 用途手册保鲜**：发布 Agent/Skill 时提示 owner 补写或更新手册（可用注册表元数据生成草案，走 Proposal 由 owner 确认），并定期核对手册里的 `agent:` / `skill:` 是否仍存在，下线的自动标 `[STALE]`。
- **V2**：按 Phase 4 DeepSeek 配对评测数据，仅在同义召回存在稳定缺口的空间补齐 Gateway Embeddings/Rerank 并在 `knowledge.sections` 增加 `embedding halfvec(N)` 列；如确需接入无 Shell 的纯云端客户端，再按需薄包一层 MCP 转发；按需引入 Docling 解析复杂 PDF。
- **独立历史风险备忘（非本设计范围）**：核对源码发现现有 `AgentSessionWebServiceImpl.java:134-136` 对客户端传入 `datasetConfigs` 未做权限校验，且 `SessionDatasetHelper.java:130-132` 对会话级 `datasetId` 授予 `FULL`，建议单独排查加固。
