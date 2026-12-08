# Core AI Server 知识层（Knowledge Base）V1 技术设计

- **文档版本**：v0.5（2026-12-08，融合多模型 Council 裁决并重构为“先讲清、再落地”结构）
- **状态**：Tech Design（待最终确认后启动 Step 0 验证探针）
- **适用模块**：`core-ai-api`、`core-ai-server-db-migration`、`core-ai-server`、`core-ai-frontend`
- **目标读者**：
  - **产品 / 业务 / 评审人**：读 **§0–§3**（约 5 分钟），即可完整理解并向他人复述整套设计；
  - **研发工程师**：读 **§4–§5**，直接对接建表、安全边界、工具契约与分阶段落地。

---

## 0. 一页讲清楚（怎么向别人介绍这套设计）

### 0.1 30 秒口述版

> 我们不是在造一个重型向量 RAG 平台，也不是在造企业版飞书文档，而是在 `core-ai-server` 上做一层**面向 Agent 的、极薄的 Markdown 知识仓**。  
> 业务上按品牌/客户隔离成「知识空间」，里面只放两类内容：**外部同步来的只读镜像**（比如客户官网几百上千个已发布页面，用来查重和推荐内链），以及**团队维护的活文档**（品牌禁语、门店信息、营销判例）。  
> Agent 在 server 进程内用 4 个轻量工具去查、去读、去提局部修改建议（不拉起 Sandbox Pod，V1 也不接向量，直接复用现有 PostgreSQL 做词法检索）；最关键的品牌红线常驻提示词，确保主力模型 DeepSeek 绝不踩雷。运营自己可以直接改文档，Agent 提的修改建议由人点一下审批合入。  
> 开工前我们先拿真实客户语料让 DeepSeek 跑一遍探针验证检索上限，再分阶段完成落地，根据真实评测数据决定 V2 要不要加向量。

### 0.2 全局一眼看懂

```mermaid
flowchart LR
    subgraph Input["数据进入 (两条路)"]
        I1["外部已发布内容 / 官网快照"]
        I2["运营维护 (粘贴 / 编辑) 与对话纠偏"]
    end

    subgraph KB["core-ai-server 知识空间 (PostgreSQL 16)"]
        E["EXTERNAL 只读区 (/site/)"]
        N["NATIVE 活文档区 (/brand/ /locations/ /playbooks/)"]
        P["Pinned 红线 (每轮动态注入)"]
        PR["Proposals 提案箱 (Agent 局部补丁 -> 人审批合入)"]
    end

    subgraph Agent["交互式 Chat Agent (主力模型 DeepSeek)"]
        T1["knowledge_ls / grep / read"]
        T2["knowledge_propose"]
    end

    I1 -->|"batch-upsert (单调版本防回滚)"| E
    I2 -->|"Editor 直接修改留修订"| N
    E & N -->|"PG SQL 排序检索 (0 Pod 开销)"| T1
    P -->|"常驻防踩雷"| Agent
    T2 -->|"仅允许局部 Patch/追加"| PR
    PR -->|"人点 Approve (CAS 合并)"| N
```

### 0.3 别人一定会问的 4 个问题（标准回答）

1. **和平台已有的 `Skill`、`Dataset`、`Memory` 有什么区别？**

| 平台模块 | 一句话定位 | 典型内容（AI Marketing / Local SEO） | 为什么不能合并 |
|---|---|---|---|
| **Skill** | **律法（怎么干活）** | 写落地页的标准步骤 SOP（低频稳定、全量照做） | 必须跨客户复用，不能把客户 A 的地址写进 SOP |
| **Dataset** | **台账（数是多少）** | GBP 排名、广告 ROAS、点击曝光（结构化统计报表） | 需要 SQL 聚合与看板，文本系统干不了 |
| **Memory** | **个人笔记（我记得你）** | 某运营喜欢先看大纲（私有、被动沉淀、无审批） | 不能承担跨人共享、合规审计与即时撤权 |
| **Knowledge** | **团队资料仓（事实是什么）** | 品牌禁语、门店 NAP、全站 1,000 页、营销判例 | 共享、高频变化、按需检索、必须可溯源和撤权 |

2. **为什么 V1 不直接上向量数据库？**  
   两层原因：第一，Gateway 尚未支持 Embedding/Rerank，先上向量会显著增加交付复杂度且引入黑盒调优；第二，现有 PG 16 已装 `pg_trgm` 且原生支持 `tsvector`，我们先在真实业务语料上拿 DeepSeek 实测词法检索的缺口，如果确实卡在同义表述，V2 在同一张 `sections` 表加一列向量即可，工具接口零改动。

3. **为什么不把文档直接塞进 Agent 的 Sandbox 让它用 `grep` 查？**  
   `core-ai-server` 的 Sandbox 是按需懒加载的 K8s Pod（`LazySandbox`），持久卷是单人单写（RWO）。塞进 Sandbox 会导致每次轻量写文案/问答都拉起一个 Pod（高延迟高成本），且多 Agent 无法并发共享。放在 Server 进程内提供类文件系统工具，既有 `ls/grep/read` 的手感，又 0 Pod 成本、改权即生效。

4. **为什么不把知识库做成纯只读，也不让 Agent 自动写？**  
   纯人工维护两个月必烂尾；让 Agent 自动写主库会造成幻觉自循环和目录失控。我们的折中很干净：**人类有编辑权的可以直接改（留修订记录）；Agent 只能提局部修改提案（Proposal），人点一下审批就合入**。

---

## 1. 两个真实场景：系统到底怎么用

### 场景 A：多门店品牌真相库（防幻觉、防违禁语、顺手更新）
1. 运营为客户 Acme 建一个知识空间 `acme-brand`，把相关 AM/运营加进成员表（无需公开给全公司）。
2. 把**品牌禁语**和**核心调性**（`/brand/rules.md`）勾选 `pinned`，每家门店信息放 `/locations/<city>/nap.md`（门店/活动类默认 90 天保质期）。
3. 写稿 Agent 和差评回复 Agent 挂载这个空间：
   - 对话开始时，品牌禁语作为 `pinned` 自动进入上下文，DeepSeek 不会踩红线；
   - 回复奥斯汀门店差评时，Agent 调 `knowledge_grep` 查到奥斯汀门店规则（系统约定：**门店路径优先覆盖总部通用路径**），回答末尾附上精确可点击的版本引用；
   - 运营在聊天里随口纠正：“奥斯汀店下周起不接商用单了”，Agent 调 `knowledge_propose` 提一条局部补丁提案，运营点一下 **Approve**，全团队所有 Agent 立刻生效。

### 场景 B：全站已发布内容索引（Local SEO 防蚕食与内链）
1. 离线脚本把客户官网已发布的 300–1,000 个页面整理成干净 Markdown，通过 `batch-upsert` 推入 `/site/`（标记为 `EXTERNAL` 只读镜像，带源站链接和单调版本号）。
2. SEO 写作 Agent 准备写一篇新文章时，调 `knowledge_grep`（按页面去重，不会被单篇长文挤满结果）秒查站内是否已有主题重叠页、挑出 3 个相关站内 URL 做内链。
3. 如果运营在后台看到 `/site/` 某页电话错着，界面明确显示“本页由官网同步 + 源站链接”，避免对着灰色不可编辑框困惑。

---

## 2. 核心概念：整个系统只有 5 个词

为了不制造心智负担，V1 把全部概念压缩到 5 个：

1. **Space（知识空间）**：按品牌/客户隔离的容器。可见性只有 `PRIVATE` / `PUBLIC`，通过成员表支持团队内多人协作，支持客户退租时一键彻底硬删。
2. **Document（Markdown 文档）**：带规范路径、版本号、保质期（`stale_after`）。只分两类来源：
   - `EXTERNAL`：外部同步的只读镜像（如官网 `/site/`），只能由 `batch-upsert` 更新；
   - `NATIVE`：系统内维护的活文档（如 `/brand/`、`/locations/`、`/playbooks/`、`/decisions/`），`owner / EDITOR` 可直接改，Agent 可提提案。
3. **Pinned（常驻红线）**：标记为必读的已发布文档，按优先级与字符预算动态注入每轮对话，兜底核心红线。
4. **Proposal（Agent 变更提案）**：独立于主文档的 PR 表，绑定不可变 `document_id` 与基线版本。只允许新增、追加或局部段落补丁（禁止整篇覆盖以防截断删库），由人审批合入。
5. **4 个 Agent 工具**：`knowledge_ls`（看目录）、`knowledge_grep`（词法检索，支持按页去重）、`knowledge_read`（按精确行号读当前或历史版）、`knowledge_propose`（提局部修改提案）。

---

## 3. V1 范围裁剪（做与不做）

> 严格执行多模型 Council 裁决：砍掉所有“看似优雅但拖慢交付”的重功能，守住安全、数据正确性与一线运营可用性。

| 维度 | V1 明确要做 | V1 明确砍掉（推至 V1.1 / V2） |
|---|---|---|
| **内容接入** | UI 直接编辑 + **粘贴自动转 Markdown**；`batch-upsert` 纯 JSON 批量接口（带 `source_version` 防乱序覆盖） | 在线爬虫/SSRF、ZIP 解压、PDF/DOCX 转换、异步导入队列、OKF Frontmatter 双向解析 |
| **协作与审批** | `owner / EDITOR` 直接编辑 `NATIVE` 立即生效（留修订）；`proposals` 专供 Agent 局部 Patch/追加与跨人建议 | 人类改一句也要走审批、`CONFLICT_ALERT` 独立状态机、后台定时 Distiller 提炼 |
| **检索与工具** | PG 原生 `tsvector` + 独立词表 `ILIKE` SQL 内排序 + **按页去重**；4 个工具；明确「门店覆盖总部」规则 | 向量/Embedding/Rerank、正则模式、`mode(terms\|phrase)` 冗余开关、`attributes` 复杂过滤 |
| **权限与安全** | `kb_members` 成员表 + 空间硬删；每轮实时鉴权；**撤权封存旧会话**；`EXTERNAL` 不可信内容防注入包裹；未接入路径全量 Fail-Closed | 文档级 ACL、企业用户组同步；Run / Schedule / Webhook / Workflow / SubAgent / Hub / MCP / 公开分享（V1 遇到知识挂载显式报错） |
| **度量与前端** | `search_logs` + `documents` 轻量读写计数；空间首页**三栏业务看板**（高频使用 / 30天僵尸 / 已过期）+ 极简编辑与审批页 | 独立 `doc_usage_daily` 遥测表与缓冲刷盘任务、成员管理复杂 UI（V1 先留 API）、独立检索测试台、复杂 Diff 编辑器 |

---

## 4. 推进路线：先探针验真，再分阶段落地

> 吸取 Council 共识：**不要等整套代码都写完才发现 DeepSeek 搜不准**。把真实验证提到第 0 步，并在检索打通阶段设硬砍线闸门。

### Step 0（开工前验证探针，先不写正式 Java 模块）
1. 导出并冻结 **1 个真实客户品牌库（50–200 篇，含禁语、旧电话、总部与门店冲突、无答案负例）+ 1 份真实站点快照（300–1,000 页）**；
2. 用极简脚本把 `grep`（按文档去重）+ `read` 接进一个单人会话，让线上主力 **DeepSeek** 跑 20 个真实营销/SEO 任务；
3. 看第一手数据：**漏查率、错引率、是否需要 `sections` 切段**——确认方案站得住再进 Phase 1。

### 分阶段实施计划（安全契约从 Phase 1 同步落地）

| 阶段 | 核心交付 | 验收与硬闸门 |
|---|---|---|
| **Phase 1：数据底座与读写** | `V71__knowledge.sql` 建表与权限（`hasInternalPermission` + `kb_members` + 硬删）；文档 CRUD / 修订 / 路径规范化 / `NATIVE & EXTERNAL` / `batch-upsert`（含 `source_version`）；前端空间、文档树与粘贴转 Markdown 编辑 | 能导入 1,000 页金标快照，编辑留修订，乱序快照不回滚，硬删彻底级联清除 |
| **Phase 2：检索与工具闭环** | `KnowledgeSearchTerms` + SQL 排序检索（含按页去重与超时）+ `ls / grep / read` 三个工具 + 精确行号引用；接通单条 Chat 会话 + 动态 `pinned`；**1,000 页并发压测（1 vCPU CNPG P95）** | **Go/No-Go 闸门**：DeepSeek 在真实品牌问题上能自主查对文档并给出准确可点击引用；若词法召回远不达标，立即暂停 `proposals` 优先攻检索 |
| **Phase 3：提案闭环与安全防线** | `knowledge_propose`（仅局部 Patch/追加）+ 审批 CAS 合入；全量 Fail-Closed 拦截（发布硬校验、撤权封存旧会话、`AgentRunner` / `Workflow` / `SubAgent` / `TaskTool` / `SessionShare`）；前端挂载、提案审批与 Chat 引用跳转 | 跨用户越权、撤权防复述、ABA 提案防错改、16K 读不全防截断删库、禁分享测试全绿 |
| **Phase 4：运营看板与评测定型** | 首页三栏运营视图（高频/僵尸/过期）+ 门店默认 90 天保质期；以 **DeepSeek** 为主基线跑冻结金标配对回放（无知识 vs 词法工具 vs 工具+pinned vs 离线向量对照）+ 运营盲测（`AgentComparison`） | 产出真实评测对比报告，客观决定 V2 是否及在哪些空间加向量 |

---

## 5. 工程规格参考（供研发实现直接对照）

### 5.1 数据库 Schema（`V71__knowledge.sql`）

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
    id             TEXT PRIMARY KEY,
    name           TEXT        NOT NULL,
    description    TEXT,
    owner_user_id  TEXT        NOT NULL,
    visibility     TEXT        NOT NULL DEFAULT 'PRIVATE',    -- PRIVATE | PUBLIC
    pinned_budget  INTEGER     NOT NULL DEFAULT 4000,
    status         TEXT        NOT NULL DEFAULT 'ACTIVE',     -- ACTIVE | ARCHIVED
    created_at     TIMESTAMPTZ NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_kb_owner ON knowledge.knowledge_bases (owner_user_id, updated_at DESC);
CREATE UNIQUE INDEX ux_kb_owner_name ON knowledge.knowledge_bases (owner_user_id, name) WHERE status = 'ACTIVE';

-- 2. 空间成员
CREATE TABLE knowledge.kb_members (
    kb_id          TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    user_id        TEXT        NOT NULL,
    role           TEXT        NOT NULL,                      -- VIEWER | EDITOR | ADMIN
    created_by     TEXT        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (kb_id, user_id)
);
CREATE INDEX ix_kb_members_user ON knowledge.kb_members (user_id, kb_id);

-- 3. 文档主表（单篇 <= 512 KB；单空间 <= 3,000 篇 / 100 MB）
CREATE TABLE knowledge.documents (
    id               TEXT PRIMARY KEY,                        -- 不可变 ID，提案与引用均绑定此 ID
    kb_id            TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    path             TEXT        NOT NULL,                    -- 规范化路径：'/' 开头、'.md' 结尾、NFC、禁 '..'
    doc_type         TEXT        NOT NULL DEFAULT 'Note',     -- BrandRule | Location | WebPage | Playbook | Decision | Note
    managed_by       TEXT        NOT NULL DEFAULT 'NATIVE',   -- NATIVE | EXTERNAL
    title            TEXT        NOT NULL,
    summary          TEXT,
    content          TEXT        NOT NULL DEFAULT '',
    content_sha256   TEXT        NOT NULL,
    version          INTEGER     NOT NULL DEFAULT 1,          -- 乐观锁
    source_version   BIGINT,                                  -- EXTERNAL batch-upsert 单调版本号，防乱序回滚
    source_url       TEXT,                                    -- 外部源站链接（供 EXTERNAL 展示与内链）
    source_ref       TEXT,                                    -- 血缘：manual | batch-upsert | proposal:<id>
    stale_after      DATE,                                    -- 门店/活动类默认创建起 +90 天
    verified_by      TEXT,
    verified_at      TIMESTAMPTZ,
    pinned           BOOLEAN     NOT NULL DEFAULT FALSE,
    pinned_priority  INTEGER     NOT NULL DEFAULT 100,
    status           TEXT        NOT NULL,                    -- DRAFT | PUBLISHED | ARCHIVED
    char_count       INTEGER     NOT NULL DEFAULT 0,
    read_count       INTEGER     NOT NULL DEFAULT 0,          -- 轻量热度计数，支撑首页三栏看板
    last_read_at     TIMESTAMPTZ,                             -- 支撑 30 天僵尸文档筛选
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
    search_text   TEXT        NOT NULL,                       -- title + heading_path + content，NFKC 小写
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
    patch_mode           TEXT        NOT NULL,                -- CREATE | APPEND | REPLACE_SECTION
    target_document_id   TEXT        REFERENCES knowledge.documents (id) ON DELETE CASCADE, -- APPEND/REPLACE_SECTION 必填
    target_path          TEXT        NOT NULL,
    base_version         INTEGER,                             -- 读取时的文档版本，审批时做 CAS
    heading_path         TEXT,                                -- REPLACE_SECTION 定位段落
    old_text             TEXT,                                -- REPLACE_SECTION 精确替换原片段
    new_text             TEXT        NOT NULL,                -- 新增/追加/替换内容
    doc_type             TEXT        NOT NULL DEFAULT 'Note',
    title                TEXT,                                -- CREATE 必填；更新时可选
    reason               TEXT        NOT NULL,
    evidence_ref         TEXT,                                -- session:<id>
    stale_after          DATE,
    status               TEXT        NOT NULL DEFAULT 'PENDING', -- PENDING | APPROVED | REJECTED
    proposed_by_user_id  TEXT        NOT NULL,
    session_id           TEXT,
    reviewed_by          TEXT,
    reviewed_at          TIMESTAMPTZ,
    review_note          TEXT,
    created_at           TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_kb_proposals_kb_status ON knowledge.proposals (kb_id, status, created_at DESC);

-- 7. 检索日志（保留 90 天，支撑诊断、漏查归因与配对评测）
CREATE TABLE knowledge.search_logs (
    id            TEXT PRIMARY KEY,
    kb_id         TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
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

### 5.2 工具与检索硬契约（直接消除 DeepSeek 翻车点）

1. **独立切词器 `KnowledgeSearchTerms`**：不复用 `SessionSearchTerms`（会删 `"not"` / `"没有"` 破坏禁语检索）。保留全部否定/约束词；中文连续串切 2-gram（保留 3–4 字词），上限 12 词。
2. **`knowledge_grep` 契约**：
   - `query` 明确为**空格分隔关键词**（删掉 `mode` 开关），响应回显 `parsed_terms` 与零命中 `hint`（可用目录与改写建议）；
   - SQL 层先按实时鉴权后的 `kb_id` + `status = 'PUBLISHED'` + `starts_with(d.path, ?)` 过滤，在独立只读事务中设 `SET LOCAL statement_timeout = 3000`；
   - **默认按文档去重取页（`DISTINCT ON` / 窗口函数保留每篇最高分段落）**，支持可选 `exclude_doc_id`（查重/内链排除当前页），再按 `hit_terms DESC, tsv_rank DESC, title_hit DESC, pinned DESC, updated_at DESC LIMIT ?`（`limit <= 20`）；
   - 每条命中**直接返回所见片段的精确 `snippet_start_line` / `snippet_end_line` 与 `doc_version`**（绝不混报整段行号），并附 `managed_by`、`verified_at` 与过期标记 `[STALE]`。
3. **`knowledge_read` 契约**：接受 `doc_id` 或 `path` + 可选 `version`（支持读 `document_revisions` 历史版）+ `start_line / max_lines`，回显同一 `doc_version` 与带行号正文（单次 ≤ 16,000 字符，附 `next_start_line`）；若为 `EXTERNAL` 文档，外层包裹不可信数据边界提示（`[EXTERNAL_UNTRUSTED_CONTENT]`），防间接 Prompt Injection。
4. **`knowledge_propose` 契约**：仅 `allowPropose = true` 且调用者有提议/写权时暴露，仅允许作用于 `NATIVE` 文档；支持 `CREATE` / `APPEND` / `REPLACE_SECTION`，**禁止整篇全量覆盖**；审批合并时校验 `target_document_id + base_version + status='PUBLISHED'`，且若合并后文档字数缩水 >10% 强制人工二次确认。
5. **版本化引用格式**：`kb:<kbId>:<docId>@v<version>#L<start>-L<end>`（前端按 `docId` 渲染为人类可读标题与跳转链接，彻底规避同路径重建歧义）。
6. **层级覆盖规则**（写入 System Prompt 知识契约）：当同一空间的通用规则（`/brand/`）与具体门店规则（`/locations/<city>/`）同时命中且均有效时，**更具体路径优先**；若同级存在未解冲突，明确告知用户不得擅自承诺促销或条款。

### 5.3 安全与数据生命周期硬红线

1. **权限基座**：抽象 `KnowledgePrincipal`（预留未来 Workflow/SubAgent 扩展位，V1 仅实现内部人类用户）；严禁调用 `PermissionService.has()`（对 `api` 用户恒 `true`），全部走 `PermissionService.hasInternalPermission` + `RoleRegistry.ROLE_ADMIN`，V1 拒绝 `api` 用户。
2. **每轮实时鉴权 + 撤权封存旧会话**：每次工具调用与动态 `KnowledgePromptInject` 实时校验读权；会话记录读过的私有 `kb_id`，**续聊与 `SessionRestoreHelper` 跨 Pod 重建前复核，任一私有空间失权即封存旧会话并提示另开空上下文**，防止从落库历史消息中复述客户机密。
3. **发布硬校验**：写在 `AgentPublishService` 服务层（不依赖可被 `QualityExemptions` 跳过的质量门禁）——非个人分支 Agent 发布时挂载空间必须全为 `PUBLIC`；公开转私有存在已发布非个人 Agent 引用时直接拒绝。
4. **未接入路径全量 Fail-Closed**：`AgentRunner`（Schedule / Webhook / API Run / A2A）、`WorkflowPrivateAgentSafetyValidator`、`SubAgentAssembler`、`SessionShareService`（禁分享带知识挂载会话）、`TaskTool`（派生子 Agent 显式剥离 `KnowledgeToolProvider` 与 `KnowledgePromptInject`）、`AgentPortService`（导出剥离私有 `kbId`）。
5. **客户退租与遗忘硬删**：空间支持「归档 → 管理员硬删」，级联物理删除 `documents / document_revisions / sections / proposals / search_logs`，并同步封存引用过该空间的历史会话，满足多品牌代运营合规要求。

### 5.4 代码落点

- `core-ai-server-db-migration`：`V71__knowledge.sql`
- `core-ai-api`：`ai.core.api.server.knowledge`、`AgentKnowledgeConfigView`、`SessionConfig`
- `core-ai-server`：
  - `KnowledgeModule`（`ServerApp.loadDatasetModules()` 中 `DatasetModule` 之后加载）
  - `ai.core.server.knowledge.*`（Base / Member / Document / Proposal / Search / Paths / SectionSplitter / SearchTerms / AccessRegistry / `store/PgKnowledge*Store` / `tool/KnowledgeToolProvider & 4 Tools`）
  - `ai.core.server.session.SessionKnowledgeHelper` + `KnowledgePromptInject`
  - 边界加固：`AgentPublishService`、`SessionRestoreHelper`、`WorkflowPrivateAgentSafetyValidator`、`AgentRunner`、`SubAgentAssembler`、`SessionShareService`、`TaskTool`、`AgentPortService`、`AgentViewHelper`、`PermissionCodes`（`KNOWLEDGE_VIEW` / `KNOWLEDGE_MANAGE`）
- `core-ai-frontend`：`RegistryLayout.tsx`、`App.tsx`、`Layout.tsx`、`pages/knowledge/`（空间三栏首页、文档树 + 粘贴转 Markdown 编辑、提案审批）、`AgentEditor.tsx`、`ChatMessagesPanel.tsx` + `markdownSanitizeSchema.ts`

---

## 附录：演进与历史备忘

- **V1.1**：开放 Workflow / Runner / SubAgent（复用 `KnowledgePrincipal`）、后台定时 Distiller 离线会话提炼进 Proposal Inbox、OKF Frontmatter 导出、Sandbox 只读导出。
- **V2**：按 Phase 4 DeepSeek 配对评测数据，仅在同义召回存在稳定缺口的空间补齐 Gateway Embeddings/Rerank 并在 `knowledge.sections` 增加 `embedding halfvec(N)` 列；按需引入 Docling 解析复杂 PDF。
- **独立历史风险备忘（非本设计范围）**：核对源码发现现有 `AgentSessionWebServiceImpl.java:134-136` 对客户端传入 `datasetConfigs` 未做权限校验，且 `SessionDatasetHelper.java:130-132` 对会话级 `datasetId` 授予 `FULL`，建议单独排查加固。
