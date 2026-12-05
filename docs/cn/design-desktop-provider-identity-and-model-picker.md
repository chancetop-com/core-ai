# Core AI Desktop 直连 Provider 的身份与模型选择重构 — Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | Approved（2026-12-04，D1–D6 已决策，D4-B 合并交付 P0+P1） |
| 文档版本 | v1.1 |
| 推荐方案代号 | `Connection-First v2`（方案 C，本次一次交付 P0+P1，P2 后续增量） |
| 范围 | Desktop 本地会话的连接可见性、模型目录信息架构、命名直连 Provider 身份模型、会话/默认路由语义、与 CLI / 子代理 / sidecar 的兼容 |
| 关联文档 | 演进自 `docs/cn/design-desktop-openai-compatible-providers.md`（v0.5，2026-11-17） |
| 明确不在范围 | core-ai-server 服务端 API / 计费 / 审计改动、图片/视频/语音直连、Anthropic/原生 Gemini 协议实现、OS Keychain 加密 |

---

## 1. 需求原文与编号

### 1.1 用户原话（原文保留）

> 我加了minimax的provider，但是这个在desktop的左下角不显示吗，这会让用户无法分辨自己是否在用本地provider，另外chat底部model选择也应该切换到本地provider的model列表，你让agy从第一性原理出发看一下应该如何重构这个设计吧

### 1.2 需求编号（N1–N10）

| 编号 | 需求描述 | 来源 | 性质 |
|---|---|---|---|
| N1 | 常驻连接可见性：Desktop 左下角等常驻区域必须明确展示当前对话所走连接是本地直连 Provider 还是 core-ai-server，使用户随时可分辨凭据与流量去向 | 本次新增 | 必须 |
| N2 | 按连接收敛的模型目录：Chat 底部模型选择器必须按当前生效连接呈现对应模型列表（切到本地 Provider 时仅列该本地 Provider 的模型），避免与 server 模型混杂 | 本次新增 | 必须 |
| N3 | 命名直连身份与多端点并存：解除「一个 `LLMProviderType` 槽位仅允许一个直连配置」的限制，允许 MiniMax、DeepSeek、OpenRouter、多个自定义 OpenAI 兼容端点各自以独立命名身份共存，不再伪装成其他厂商类型 | 本次新增（第一性原理推演） | 必须（P1） |
| N4 | 预设与实例解耦：厂商预设仅作为新建时的初始模板，不得把 A 厂商的协议特性/推理参数映射静默捆绑到改写了 `baseUrl` 的 B 厂商实例上 | 本次新增（实证问题推导） | 必须（P1） |
| N5 | 清晰的切换与作用域语义：明确区分「全局默认连接」「当前会话覆盖」「空白窗口待定」三者作用域；修改默认连接不静默破坏已有会话，会话内切模型不暗中篡改全局默认 | 本次新增 | 必须 |
| N6 | 凭据与环境隔离：Desktop 与 CLI 共用 `~/.core-ai/llm-providers.json`；server 登录/切环境/登出（`auth.json`）与直连配置互不影响；API key 永不回显到 UI / RPC / 日志 / 文档 | 继承自 v0.5（N2/N3） | 硬约束 |
| N7 | 引擎生命周期安全：引擎仅在 bootstrap 阶段读取凭据文件；一次用户配置动作最多触发一次 engine reload；运行中的回合不得被静默杀掉，且需向用户如实反馈待重载状态 | 继承自 v0.5（§1.2.8） | 硬约束 |
| N8 | 媒体与服务端边界不变：不修改 core-ai-server API、计费或审计逻辑；图片、视频、语音能力继续走 server gateway | 继承自 v0.5（ADR-08） | 硬约束 |
| N9 | 兼容与可回滚迁移：兼容现有 v1 `llm-providers.json`、现有会话 sidecar `models.json`、CLI `/model` 与子代理配置；任何数据结构升级必须可回滚 | 本次硬约束 | 必须 |
| N10 | 增量可落地：提供先解决可见性与模型列表、暂不重构底层身份模型的 P0 阶段，并明确界定其撞墙条件与向 P1/P2 升级路径 | 本次硬约束 | 必须 |

---

## 2. 现状核对表

下表所有「现状」均已对照仓库源码逐行核验。

### 2.1 代码现状核对

| 编号 | 核实现状 | 源码证据（仓库相对路径:行号） | 对本次设计的约束 / 暴露的问题 |
|---|---|---|---|
| S1 | 左下角只渲染 workspace 名称、插件 footer 按钮和 server 登录账号行（`profile-server` 恒为 `hostOf(auth?.serverUrl)` 或未登录提示），无任何 provider / connection 状态；renderer 全局 `state` 也未缓存 provider 列表 | `core-ai-desktop/src/renderer/app.ts:1467-1501`；`core-ai-desktop/src/renderer/app.ts:655-725` | 已登录 UAT 且默认连接为直连 MiniMax 时，左下角仍只显示 UAT 服务器地址，直接误导用户判断 |
| S2 | Settings → Model providers 渲染 Connection 单选（`server` 与各 direct profile）、profile 列表与 Add/Edit/Test 弹窗；点击保存直接写盘并触发 engine reload | `core-ai-desktop/src/renderer/app.ts:8540-8766` | Settings 是目前唯一能看到当前默认连接的地方，但用户日常在 Chat 视图工作，不会反复打开 Settings |
| S3 | Settings 计算默认选中态与后端实际默认解析**优先级相反**：Settings 写 `defaultConnection ?? (signedIn ? 'server' : profiles[0]?.id)`（server 优先），而 Java 引擎与 `ProviderStore.fallbackConnection` 均为首个 direct profile 优先于 server | `core-ai-desktop/src/renderer/app.ts:8569`；`core-ai-cli/src/main/java/ai/core/cli/config/ProviderWiring.java:67-83`；`core-ai-desktop/src/main/providers/ProviderStore.ts:238-241` | 存在前后端状态分裂：未显式设置 `default` 且已登录+有直连时，Settings 勾选 server，引擎实际走 direct |
| S4 | Composer 底部 Model 下拉按 `providerType + model` 匹配，使用单一平铺 `<select>`；仅当列表存在「同名模型」时才在选项后追加 `(Server)` / `(provider)`，不重名时完全看不出来源 | `core-ai-desktop/src/renderer/app.ts:2521-2579`（去重/标注 `:2528-2540`，选中 `:2541-2544`） | v0.5 文档（`docs/cn/design-desktop-openai-compatible-providers.md:114,703`）原本约定按来源分组标注，实际实现退化为平铺无分组，且直接混入全部 server 模型 |
| S5 | `model/list` 已登录时先输出全部 server hub 模型（`providerType="litellm", source="server"`），再追加所有 direct profile 模型（`source="direct"`），顶层 `source` 为 `server` 或 `mixed`；未登录时回退 `modelRegistry`（`source="local"`） | `core-ai-cli/src/main/java/ai/core/cli/appserver/ModelSettingsApi.java:66-121` | 登录后下拉列表顶部被大量 server 模型占据，本地直连模型被挤在末尾，极易误选回 server |
| S6 | `model/get` 对内存中的 live session 返回其 agent 实际 provider；对未加载的持久化会话直接返回 sidecar 的 `{model, provider}`，**未校验该 provider 当前是否依然有效**；无会话时按默认连接解析 | `core-ai-cli/src/main/java/ai/core/cli/appserver/ModelSettingsApi.java:123-197`（未校验失效 sidecar 见 `:188-196`） | 若 profile 已删除但会话尚未 resume 到内存，`model/get` 仍返回已删除的 provider 名，UI 无法感知失效降级 |
| S7 | `model/set` 带 `sessionId` 时仅作用于该会话并写入 sidecar；不带 `sessionId` 时更新全部 live sessions 并持久化改写 `store.default` 与默认模型；Desktop 空白窗口暂存 `pendingModel` 待首条消息建会话后调 `model/set` | `core-ai-cli/src/main/java/ai/core/cli/appserver/ModelSettingsApi.java:199-246`；`core-ai-desktop/src/renderer/app.ts:2555-2565,2840-2844` | 会话级与全局级复用同一个 `model/set` 接口仅靠 `sessionId` 隐式区分，容易造成调用方语义混淆 |
| S8 | 默认连接解析顺序：`store.default` → legacy `active.provider` → 首个可用 direct profile → 已登录的 `LITELLM` → 首个已注册 provider | `core-ai-cli/src/main/java/ai/core/cli/config/ProviderWiring.java:63-95` | 需要作为单一权威规则下沉为共享算法，避免 main/renderer/engine 各自重写 |
| S9 | v1 身份模型将 profile ID 锁死为 `LLMProviderType` 名称，且仅允许 `deepseek / openai / openrouter` 三个槽位，同 type 只能保留一个 profile；`LLMProviders` 内部为 `EnumMap<LLMProviderType, LLMProvider>` | `core-ai/src/main/java/ai/core/llm/LLMProviderType.java:6-13`；`core-ai/src/main/java/ai/core/llm/LLMProviders.java:21-72`；`core-ai-cli/src/main/java/ai/core/cli/config/LlmProviderStore.java:33-34,175-204`；`core-ai-desktop/src/main/providers/ProviderStore.ts:8,184-217` | 无法并存多个自定义兼容端点；任何第四方厂商都必须冒用三个固定 type 之一 |
| S10 | Add Provider 弹窗默认选中 `type = 'deepseek'`，且弹窗不提供 `reasoningLevels` 编辑项；保存时 `ProviderStore.upsertProfile` 直接按 `type` 继承预设的 `reasoningLevels` 与 `reasoningEffortMap`（如 DeepSeek 的 `max -> xhigh`） | `core-ai-desktop/src/renderer/app.ts:8639,8695-8703`；`core-ai-desktop/src/main/providers/ProviderStore.ts:196,208-209` | 用户借用 `deepseek` 槽位添加 MiniMax 时，静默继承了 DeepSeek 专属的 `reasoningLevels=[low,high,max]` 与 `max->xhigh` 映射 |
| S11 | 引擎在 bootstrap 阶段一次性读取 `LlmProviderStore`，按 type 覆写/注册 `LiteLLMProvider` 并 `applyDefault`；`LiteLLMProvider.name()` 恒返回 `"litellm"` | `core-ai-cli/src/main/java/ai/core/cli/appserver/EngineBootstrap.java:186-194`；`core-ai-cli/src/main/java/ai/core/cli/config/ProviderWiring.java:19-61`；`core-ai/src/main/java/ai/core/llm/providers/LiteLLMProvider.java:189-192` | 仅靠 `provider.name()` 无法区分 server gateway 与直连实例，身份反查完全依赖 `LLMProviders` 注册表 |
| S12 | 会话级模型选择存于 workspace 下的 sidecar `models.json`，结构为 `Map<sessionId, {model, provider}>`，其中 `provider` 为 type 名称；会话重建时按 type 匹配，缺失则 warn 并保留默认 | `core-ai-cli/src/main/java/ai/core/cli/appserver/SessionModelStore.java:16-94`；`core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionModels.java:40-72` | 任何身份模型重构必须保证历史 `models.json` 中 `"provider": "deepseek"\|"litellm"\|...` 仍可读且可回滚 |
| S13 | `thinking/get\|set` 以 `type.getName()` 为前缀读写 `~/.core-ai/agent.properties` 中的 `<prefix>.request.extra_body` | `core-ai-cli/src/main/java/ai/core/cli/appserver/ModelSettingsApi.java:248-285`；`core-ai-cli/src/main/java/ai/core/cli/agent/AgentSessionRunnerHelper.java:35-58,156-175` | 同协议多端点若继续按 `type` 写 `agent.properties`，不同厂商的 thinking 设置会互相覆盖 |
| S14 | Provider 变更后：空闲 engine 立即 quiesce+restart，有运行中回合的 engine 记入 `providerPendingReload` 待回合结束后重载，最多一次动作一次重载；但 `providers:save\|delete\|setDefault` 返回体不含 `pendingReload` 状态，renderer 总是 toast「engine reloads」 | `core-ai-desktop/src/main/main.ts:476-512,1261-1310`；`core-ai-desktop/src/renderer/app.ts:8711` | 回合运行中改配置时，用户看到「已重载」提示但实际尚未生效，造成状态黑箱 |
| S15 | 空白默认模式（无 workspace）下 `refreshModelState()` 直接返回且 Model 下拉禁用；Chat 头部 `chat-header` 只显示标题与右侧 dock 按钮 | `core-ai-desktop/src/renderer/app.ts:1904,2545,3034-3037` | 未连接 workspace 时界面完全无模型/连接反馈 |
| S16 | 下游调用方耦合 `LLMProviderType`：CLI `/model` 在重名时丢弃本地条目；`ProviderConfigurator` 按 `LLMProviderType` 写 store；子代理 `CliSubagentModelResolver` 与 `CliAppHelper.parseSubAgentConfig` 按 `LLMProviderType` 解析 | `core-ai-cli/src/main/java/ai/core/cli/agent/ModelChoices.java:28-31`；`core-ai-cli/src/main/java/ai/core/cli/config/ProviderConfigurator.java:69-82,192-215`；`core-ai-cli/src/main/java/ai/core/cli/agent/CliSubagentModelResolver.java:38-80`；`core-ai-cli/src/main/java/ai/core/cli/CliAppHelper.java:299-333` | P1 升级身份模型时必须同步升级 `ModelRegistry`、CLI 与子代理的解析路径，保持向后兼容 |
| S17 | 既有设计文档 v0.5 明确把「同一 type 多个命名端点」列为非目标，留待后续身份重构 | `docs/cn/design-desktop-openai-compatible-providers.md:66-69,680,696` | 本次重构正是 v0.5 预留的 v2 演进节点 |

### 2.2 本机真实配置实证（脱敏）

根据已核实的本机 `~/.core-ai/llm-providers.json`（key 已存在，不读取亦不输出明文）与 `auth.json` 状态：

- `llm-providers.json` 仅 1 个 profile：`id="deepseek"`、`type="deepseek"`、`label="Minimax"`、`baseUrl="https://api.minimax.cn/v1"`、`models` 为 10 个 MiniMax 模型（`MiniMax-M4` 至 `MiniMax-M2`）、`defaultModel="MiniMax-M4"`、`reasoningLevels=["low","high","max"]`，文件级 `default="deepseek"`。
- 同时 `auth.json` 已登录 core-ai-server（UAT 环境）。

这份真实配置直接暴露了 v1 设计的三重失真：
1. **槽位被劫持**：为了接 MiniMax，用户占用了 `deepseek` 槽位，导致无法再并存真正的 DeepSeek 直连配置。
2. **身份与元数据错位**：下游 sidecar、RPC、子代理、日志看到的 provider 全部是 `deepseek`，且静默继承了 DeepSeek 预设的 `reasoningLevels` 与 `reasoningEffortMap`（`max -> xhigh`）。
3. **路由不可观测**：在 Chat 主界面，左下角显示 UAT 服务器地址，底部 Model 下拉平铺混排 UAT 全部模型与 MiniMax 模型，用户无法从常驻位置确认「当前消息发往 `api.minimax.cn` 还是 UAT `core-ai-server`」。

---

## 3. 概念模型（第一性原理推导）

### 3.1 从第一性原理回答核心设计问题（Q1–Q5 推导结论）

1. **用户到底要判断什么（Q1）**
   一条消息按下回车后，底层存在四个事实：凭据来源（谁付钱）、网络端点（发给谁）、路由路径（经 server gateway 还是本机直连）、模型权重（哪个 model id）。在本产品中，**前三者严格一一绑定**：
   - 走 server gateway → 凭据固定来自 `auth.json` 当前活跃 env，端点固定为 `{serverUrl}/v1/llm-proxy`，计费与审计归属平台账号。
   - 走某直连配置 → 凭据固定来自该 profile 的本地 `apiKey`，端点固定为该 profile 的 `baseUrl`，费用与流量归属该厂商端点。
   因此，前三者在概念模型中应当合并为一个一等实体：**`Connection`（连接）**。`Model`（模型）隶属于 `Connection`。而 **`ServerAccount`（平台账号 / 环境）** 是与对话路由正交的维度：它负责 Hub、Remote Sessions、Trace、媒体网关，同时仅作为 `server` 这一个内置 Connection 的鉴权前置条件。

2. **Connection 成为一等实体与作用域分层（Q2）**
   - `Connection` 具备稳定 `connectionId`：内置 `"server"` 或用户定义的直连 slug（如 `"minimax"`、`"deepseek"`、`"vllm-local"`）。
   - 作用域严格分为两层（加一个未落盘的草稿态）：
     - **全局默认层（Default Connection）**：决定新会话与未显式改选的空白窗口默认走哪条连接及其默认模型。
     - **会话绑定层（Session Binding）**：记录单个会话实际绑定的 `(connectionId, model)`，使同一工作区下不同会话可分别使用不同连接，互不干扰。
     - **空白窗口待定态（Pending Binding）**：未发出首条消息前在 Composer 做的选择，仅在首条消息建会话时转为该会话的 Session Binding，绝不暗改全局默认。
   - 冲突优先级（高 → 低）：**有效 Session Binding > 空白窗口 Pending Binding > 全局 Default Connection > 降级解析链**。

3. **模型目录的信息架构（Q3）**
   放弃「全量平铺合并」，采用**两段式联动选择（`Connection` + `Scoped Model`）**：
   - Composer 底部先明确展示并允许切换 `Connection`，紧邻的 `Model` 下拉**只列当前 Connection 拥有的模型目录**。
   - 效果：切到 `Direct · Minimax` 时，Model 列表纯净地只显示 MiniMax 的 10 个模型；若某会话需临时切回 server，先在 Connection 选择器切到 `Server`，Model 列表随之切换为 server hub 清单，彻底消除误选跨计费域的风险与同名模型歧义。

4. **Provider 身份三层解耦（Q4）**
   打破 v1 把「协议、预设模板、实例身份」混为一谈的 `LLMProviderType` 绑定，拆分为三个正交概念：
   - **`protocol`（传输协议）**：决定底层客户端实现。当前直连均为 `"openai-compatible"`（复用 `LiteLLMProvider`）。
   - **`preset`（预设模板，可选）**：仅在新建表单时提供默认 `label / baseUrl / models / reasoningLevels / reasoningEffortMap`（如 DeepSeek、MiniMax、OpenRouter、OpenAI、Custom），创建后即脱离模板绑定，允许任意修改而不污染或继承其他厂商 quirks。
   - **`id` / `connectionId`（实例身份）**：用户级唯一标识符（slug），成为 `llm-providers.json`、运行时 `LLMProviders`、`ModelRegistry`、sidecar `models.json`、RPC 与子代理全链路的一等路由键。

5. **本地直连与 Server Gateway 的同与异（Q5）**
   - **同（路由层统一）**：两者都是 `Connection`，拥有统一的 `connectionId`、`kind ("server" | "direct")`、`label`、`endpointHost`、`status`、`models[]`、`defaultModel`。
   - **异（凭据与能力层分离）**：`server` 凭据取自 `auth.json`，且聚合多上游厂商模型（`upstreamProvider`，如 Anthropic / OpenAI），在 server 模型列表里上游厂商仅作为模型副标签展示，不可冒充连接归属；`direct` 凭据取自 `llm-providers.json`，仅承担 chat 路由，不承载媒体/Hub/Remote。

### 3.2 实体与关系模型

```mermaid
erDiagram
    SERVER_ACCOUNT ||--o| CONNECTION : "authorizes (when kind=server)"
    PROVIDER_PRESET ||..o{ DIRECT_PROFILE : "seeds initial fields"
    DIRECT_PROFILE ||--|| CONNECTION : "materializes (kind=direct)"
    CONNECTION ||--o{ MODEL_ENTRY : "exposes"
    GLOBAL_DEFAULT }o--|| CONNECTION : "points to default connectionId"
    SESSION }o--o| SESSION_BINDING : "optionally pins"
    SESSION_BINDING }o--|| CONNECTION : "routes via"
    SESSION_BINDING }o--|| MODEL_ENTRY : "selects"

    SERVER_ACCOUNT {
        string serverUrl
        string userId
        string name
        boolean loggedIn
    }
    DIRECT_PROFILE {
        string id PK
        string protocol
        string preset
        string label
        string baseUrl
        string apiKey_secret
        string defaultModel
        string reasoningEffort
    }
    CONNECTION {
        string connectionId PK
        string kind "server | direct"
        string label
        string endpointHost
        string status "ready | unauthenticated | degraded | missing"
    }
    MODEL_ENTRY {
        string connectionId FK
        string modelId
        string displayName
        string upstreamProvider
        string[] reasoningEfforts
    }
    SESSION_BINDING {
        string sessionId PK
        string connectionId FK
        string modelId
    }
```

### 3.3 核心不变量

| 编号 | 不变量 | 校验/保障手段 |
|---|---|---|
| I1 | 任意一条发出的 chat 请求，其实际路由 `(connectionId, endpointHost, model)` 必须与发送瞬间 Composer 展示的连接与模型一致 | Composer 消费同一份 `model/get` 解析结果；回合运行期间锁定连接/模型切换 |
| I2 | `connectionId` 在所有可用连接中全局唯一；保留字 `server`、`litellm`、`llm` 不可作为直连 profile 的 `id` | `ProviderStore.ts` 与 `LlmProviderStore.java` 双端校验 |
| I3 | 任一 Model 下拉展示的候选项，其 `connectionId` 必须全部等于当前选中连接的 `connectionId` | UI 按 `connectionId` 过滤；RPC `model/list` 结构化按连接分组返回 |
| I4 | `auth.json`（登录/切 env/登出）与 `llm-providers.json`（直连凭据）读写完全隔离，任何登录操作不得改写直连文件，任何直连操作不得改写 `auth.json` | 文件路径与写入模块隔离；集成测试校验文件哈希不变 |
| I5 | 有效默认连接的解析规则在 Desktop main、Desktop renderer、CLI engine 三端完全一致（单一算法） | main 计算 `effectiveDefaultConnection` 与 `defaultReason` 下发，renderer 不自行猜测优先级 |
| I6 | API key 仅存于 `~/.core-ai/llm-providers.json`（POSIX 0600），绝不出现在 IPC 视图、RPC 响应、DOM、日志或 sidecar | `ProviderProfileView` 剥离 `apiKey` 仅留 `hasApiKey/apiKeyHint`；单测断言日志与响应无明文 |
| I7 | 修改全局默认连接不篡改已有会话的既有绑定；修改单个会话的模型/连接不篡改全局默认连接 | 写入路径分离：`providers:setDefault` 写全局默认，`model/set(sessionId)` 只写会话 sidecar |

### 3.4 与既有 v0.5 设计文档的关系

| 维度 | v0.5 结论（`docs/cn/design-desktop-openai-compatible-providers.md`） | 本次重构态度 | 原因 |
|---|---|---|---|
| 三文件隔离（`llm-providers.json` / `auth.json` / `agent.properties`） | ADR-01 / N2 / N3 | **完全继承** | 事实证明隔离有效，切 env 未破坏直连配置 |
| Main 进程写 store、Engine 启动读 store、安全点重载 | ADR-04 / ADR-10 / §5.7 | **继承并增强** | 补充 `pendingReload` 状态回传与可视化反馈；P2 探索默认连接热更新 |
| 显式默认连接、登录不隐式切默认、不做 legacy 导入、纯 chat 范围、明文 0600 | ADR-03 / ADR-06 / ADR-07 / ADR-08 | **完全继承** | 仍符合产品边界与跨语言约束 |
| 复用 `LLMProviderType` 作为身份，同 type 仅一个 profile | ADR-02 / Q1（已声明为 v1 折中） | **推翻，升级为命名 `connectionId`** | 真实使用中 MiniMax 立即撞墙，引发槽位劫持与 metadata 污染 |
| 单一 Model 下拉平铺合并 server + direct，靠后缀区分 | ADR-05 / Q8 | **推翻，升级为 Connection + Scoped Model 两段式** | 合并列表导致 server 模型淹没本地模型、用户无法确认归属且易误选 |
| `thinking/set` 按 `type` 写 `agent.properties` 的 `<type>.request.extra_body` | §5.6 / ADR-09 | **演进：直连 profile 的推理档位迁入 `llm-providers.json`** | 同协议多端点按 `type` 写会互相覆盖，且进一步净化 `agent.properties` |
| 左下角与 Chat 头部路由状态展示 | v0.5 未覆盖 | **本次补齐** | 解决用户「无法分辨自己是否在用本地 provider」的核心痛点 |

---

## 4. 问题清单与根因

按**数据模型**、**信息架构**、**状态同步**三类归因：

| 类别 | 症状 | 根因 | 源码 / 实证锚点 |
|---|---|---|---|
| **数据模型** | 加 MiniMax 必须占用 `deepseek` 槽位，无法同时保留 DeepSeek；不支持第 4 个自定义端点 | 把 `LLMProviderType` 固定枚举当成了实例主键，`LLMProviders` 用 `EnumMap` 存储，v1 强制 `id == type` | `LLMProviderType.java:6-13`；`LLMProviders.java:21`；`LlmProviderStore.java:188-193`；`ProviderStore.ts:195-215` |
| **数据模型** | MiniMax 静默继承了 DeepSeek 的 `reasoningLevels=[low,high,max]` 和 `max->xhigh` 映射 | 弹窗默认选中 `deepseek` 且未剥离模板与实例关系，`upsertProfile` 直接继承 `preset(type)` 的 quirks 字段 | `app.ts:8639,8695-8703`；`ProviderStore.ts:196,208-209`；本机实证配置 |
| **数据模型** | 多直连端点若使用同一协议，无法各自独立保存 Thinking 档位；子代理/日志里直连厂商失去真实身份 | `thinking/set` 按 `type` 写 `agent.properties`；`LiteLLMProvider.name()` 恒返回 `"litellm"` | `ModelSettingsApi.java:265-271`；`LiteLLMProvider.java:189-192` |
| **信息架构** | Desktop 左下角看不到任何本地 Provider 信息，已登录时永远只显示服务器域名 | `renderSidebarFooter` 把平台账号行当成唯一底部状态展示，没有为「对话路由连接」分配常驻位置 | `app.ts:1467-1501` |
| **信息架构** | 默认连接切到本地 MiniMax 后，Chat 底部 Model 下拉仍展示全部 server 模型，且不重名时看不出 server/direct | `model/list` 返回平铺合并数组，Composer 用单一 `<select>` 渲染且仅对重名模型追加来源括号 | `ModelSettingsApi.java:66-105`；`app.ts:2521-2540` |
| **信息架构** | 打开一个绑定了 server 的历史会话时，无法快速区分「全局默认是本地」与「本会话覆盖走了 server」 | 界面未建立全局默认与会话覆盖的层级展示；`chat-header` 无任何例外覆盖提示 | `app.ts:3034-3037` |
| **状态同步** | 未设 `default` 且已登录+有直连时，Settings 显示选中 server，实际引擎默认走直连 | `app.ts:8569` 自行硬编码 `signedIn ? 'server' : profiles[0]`，与 `ProviderWiring.java:73-81` 规则相反 | `app.ts:8569` vs `ProviderWiring.java:67-83` |
| **状态同步** | 删除 profile 后，打开尚未 resume 到内存的历史会话，UI 仍短暂显示已删除的 provider | `ModelSettingsApi.sessionModel()` 读取 sidecar 时未检查该 provider 当前是否已注册 | `ModelSettingsApi.java:188-196` |
| **状态同步** | 回合运行期间修改/保存 provider 时，toast 提示「engine reloads」，但实际延迟到回合结束后才重载，界面无任何 pending 指示 | `main.ts` 的 `providers:save\|delete\|setDefault` 未返回 `reloadState`，renderer 也未订阅或展示 pending reload | `main.ts:505-512,1262-1310`；`app.ts:8711` |
| **状态同步** | 无 workspace 的默认空白模式下，左下角和 Composer 均无连接与模型信息 | `refreshModelState()` 强依赖 `state.workspace` 与 engine RPC，renderer 启动时不读取 `providers:list` | `app.ts:1904,2545` |

---

## 5. 方案空间与取舍

| 维度 | 方案 A：最小补丁（仅 UI + 解析修正，沿用 v1 身份） | 方案 B：适配层旁路命名（CLI/Desktop 引入旁路表，不改 `core-ai`） | 方案 C：一等 Connection 全栈重构 + 分阶段交付（推荐） |
|---|---|---|---|
| **核心思路** | 不改 `llm-providers.json` v1 和 `LLMProviders`，仅在 Desktop 增加左下角连接展示、Composer 改为两段式（键仍为 `providerType`），并修复 S3/S6/S14 | `llm-providers.json` 升级 v2 支持命名 `id`，在 `core-ai-cli` 新建 `NamedProviderRegistry` 旁路管理直连，`core-ai` 的 `LLMProviders` 保持 `EnumMap` 不变 | 在 `core-ai` 的 `LLMProviders` 上做向后兼容的命名 ID 扩展，使 `connectionId` 贯穿 `core-ai` / `core-ai-cli` / `core-ai-desktop`；按 P0（即方案 A）→ P1（v2 身份）→ P2（热切换与跨端打磨）分期交付 |
| **解决 N1/N2（可见性与目录归属）** | 完全解决 | 完全解决 | P0 即完全解决 |
| **解决 N3/N4（多端点与 MiniMax 伪装）** | 不解决（撞墙） | 解决 | P1 完全解决 |
| **改动面** | 小：Desktop renderer/main + `ModelSettingsApi.java` 少量改动 | 中大：Desktop + CLI 全量路由层（需在 `LLMProviders` 与旁路表间处处桥接） | P0 小；P1 跨 `core-ai`（极小兼容扩展）/ `core-ai-cli` / `core-ai-desktop`；P2 中小 |
| **主要风险** | 无法并存 MiniMax + DeepSeek；MiniMax 持续伪装为 `deepseek` 并继承错误 `reasoningEffortMap` | 双轨注册表长期割裂：`getDefaultProvider()`、子代理、`CliApp`、ACP、测试夹具出现不一致隐患 | P1 涉及 schema v1→v2 迁移及 Desktop `pinnedEngine` 同步升级（可通过严格双读兼容控制） |
| **可逆性** | 高（纯 UI/RPC 兼容扩展，零磁盘变更） | 中（CLI 内部双轨代码难以半途回退） | 高：P0 独立可回滚；P1 采用 v2 向下兼容格式 + 保留 v1 备份，可安全回滚 |
| **结论** | 仅适合作为 **P0 止血里程碑**，不能作为终态 | 否决：引入长期架构债却没有显著减少工作量 | **推荐**：兼顾短期止血（P0）与第一性原理终态（P1/P2） |

**P0 何时会撞墙（触发升级 P1 的硬条件）**：
只要出现以下任一场景，方案 A（P0）立即失效，必须进入 P1：
1. 用户需要在保留 MiniMax 的同时配置真正的 DeepSeek（或添加第 2 个任意自定义 OpenAI 兼容端点，如 Qwen / GLM / Ollama / 公司内网网关）；
2. 某非 DeepSeek 厂商因借用 `deepseek` 槽位继承了 `max -> xhigh` 映射导致接口 400 报错；
3. 用户需要在不同自定义端点之间设置不同的 Thinking 档位或子代理路由（如 `agent.sub.coder.provider=minimax`）。

---

## 6. 推荐设计（`Connection-First v2`）

### 6.1 数据模型

#### 6.1.1 `~/.core-ai/llm-providers.json` v2 Schema

```json
{
  "version": 2,
  "default": "minimax",
  "serverModel": "claude-sonnet-4",
  "profiles": [
    {
      "id": "minimax",
      "protocol": "openai-compatible",
      "preset": "minimax",
      "label": "MiniMax",
      "baseUrl": "https://api.minimax.cn/v1",
      "apiKey": "<secret: omitted in views/logs>",
      "models": [
        "MiniMax-M4",
        "MiniMax-M3.1-Flash",
        "MiniMax-M2.7"
      ],
      "defaultModel": "MiniMax-M4",
      "reasoningLevels": ["low", "high", "max"],
      "reasoningEffortMap": {},
      "reasoningEffort": null,
      "legacyAliases": ["deepseek"]
    }
  ]
}
```

| 字段 | 类型 | 语义与校验规则 |
|---|---|---|
| `version` | `integer` | `2`（P0 保持 `1`，P1 升级为 `2`；读取器同时支持 `1` 与 `2`，遇到更高版本保留未知字段且不静默清空） |
| `default` | `string \| null` | 全局默认 `connectionId`：`"server"` 或任一 profile 的 `id`；`null` 表示交由统一解析链决定 |
| `serverModel` | `string \| null` | 切到 `server` 连接时的默认模型（沿用 v1） |
| `profiles[].id` | `string` | 连接实例主键（slug）。规则：小写字母/数字开头，仅含 `a-z0-9_-`，长度 1–64；**禁止保留字** `server`、`litellm`、`llm`；全局唯一 |
| `profiles[].protocol` | `string` | 传输协议。v2 仅允许 `"openai-compatible"`（未来可扩展 `"anthropic"` 等） |
| `profiles[].preset` | `string \| null` | 可选，记录创建来源模板（`"deepseek" \| "minimax" \| "openrouter" \| "openai" \| "custom"`），仅用于 UI 提示与图标，**不参与运行时路由与强制 quirks 注入** |
| `profiles[].label` | `string` | 面向用户的显示名（如 `"MiniMax"`、`"DeepSeek"`、`"公司内网 vLLM"`），不可为空 |
| `profiles[].baseUrl` | `string` | API 根路径，须以 `http://` 或 `https://` 开头，自动去除尾部 `/`，禁止包含 `/chat/completions` |
| `profiles[].apiKey` | `string \| null` | 本地凭据（可为空，如本地 Ollama）；视图层永不返回明文 |
| `profiles[].models` | `string[]` | 该连接暴露的模型清单（去空去重，保序） |
| `profiles[].defaultModel` | `string \| null` | 切到该连接时的首选模型；若为空取 `models[0]`，再为空取协议静态兜底 |
| `profiles[].reasoningLevels` | `string[]` | 该连接支持的内部推理档位（如 `["low","high","max"]` 或 `[]`） |
| `profiles[].reasoningEffortMap` | `Record<string,string>` | 内部档位到请求体字段值的映射（仅在新建选择特定模板如 DeepSeek 时预填，切换 `baseUrl` 到其他域名时前端主动清空或提示确认） |
| `profiles[].reasoningEffort` | `string \| null` | 该连接当前选定的默认推理档位（`"off"` 或 `reasoningLevels` 内值），取代按 `type` 写 `agent.properties` |
| `profiles[].legacyAliases` | `string[]` | 可选，仅在用户主动重命名/整理 v1 伪装 profile 时写入（例如把 `id="deepseek", label="Minimax"` 整理为 `id="minimax"` 后记录 `legacyAliases: ["deepseek"]`），用于历史 sidecar 仅在没有名为 `"deepseek"` 的活跃 profile 时透明命中 |

#### 6.1.2 v1 → v2 迁移规则（含本机 MiniMax 实证场景）

1. **自动只读兼容（零破坏）**：
   - v2 读取器加载 `version: 1` 文件时，在内存中将每个 profile 映射为：`id = profile.id || profile.type`、`protocol = "openai-compatible"`、`preset = profile.type`、`reasoningEffort = null`（仍回退读取一次 `agent.properties` 中的 `<type>.request.extra_body` 以保留旧 thinking 设置）。
   - **重要**：不强行改写用户的 `id`！因此本机现有 `id="deepseek", label="Minimax"` 在升级后仍保持 `id="deepseek"`，所有历史会话的 sidecar `models.json`（`"provider": "deepseek"`）与 `default="deepseek"` 100% 无缝继续工作。
2. **显式写时升级与备份**：
   - 仅当用户在 v2 版本首次执行写入（保存/删除/设默认）时，先将旧文件拷贝一份 `~/.core-ai/llm-providers.v1.bak`（仅首次不存在时），再以 `version: 2` 原子写入。
3. **伪装 Profile 的显式整理引导（设计判断）**：
   - 当检测到某 profile 的 `id` 与内置模板名一致（如 `deepseek`）但 `baseUrl` 域名明显不匹配（如 `api.minimax.cn`），Settings 在该卡片下方显示温和提示条：「此配置使用 `deepseek` 标识指向 `api.minimax.cn`，可能继承了 DeepSeek 的推理参数映射」，提供一键「整理为独立连接（`minimax`）」操作：
     - 将 `id` 改为 `minimax`（冲突时自动加后缀），保留 `apiKey`/`models`/`defaultModel`；
     - 清除 DeepSeek 专属 `reasoningEffortMap`（`max->xhigh`）；
     - 若原 `default == "deepseek"` 则同步更新为 `"minimax"`；
     - 可选写入 `legacyAliases: ["deepseek"]`（当用户后续添加真正的 `id="deepseek"` 时，精确匹配优先，不再触发别名）。

#### 6.1.3 会话 Sidecar `models.json` 兼容演进

现有结构（`SessionModelStore.java:90-93`）：
```json
{
  "cli-xxx": { "model": "MiniMax-M4", "provider": "deepseek" }
}
```
v2 兼容结构（双字段写，向后兼容旧版引擎）：
```json
{
  "cli-xxx": {
    "connectionId": "minimax",
    "model": "MiniMax-M4",
    "provider": "minimax"
  }
}
```
- **读规则**：优先读 `connectionId`，缺失则读 `provider`；若值为 `"litellm"`（不区分大小写）则归一化为 `"server"`。
- **写规则**：同时写入 `connectionId` 和 `provider`（当 `connectionId == "server"` 时 `provider` 写 `"litellm"` 兼容旧版；直连时两者同为 `connectionId`）。
- **旧版回滚安全性**：旧版 `SessionModelStore` 反序列化忽略未知字段 `connectionId`；若 `provider` 为旧版不认识的新 slug，旧版 `EngineSessionModels.java:66-70` 仅 warn 并回落默认模型，绝不崩溃。

---

### 6.2 引擎解析与 RPC 契约

#### 6.2.1 `LLMProviders` 与 `ProviderWiring` 的兼容扩展（P1）

- 在 `core-ai` 的 `LLMProviders`（`core-ai/src/main/java/ai/core/llm/LLMProviders.java`）中：
  - 新增 `Map<String, LLMProvider> providersById = new LinkedHashMap<>()`、`String defaultProviderId`、`Map<LLMProvider, String> providerIds = new IdentityHashMap<>()`。
  - 原有 `addProvider(LLMProviderType type, LLMProvider provider)` 同时写入 `providers`（EnumMap）和 `providersById.put(canonicalId(type), provider)`（其中 `LITELLM` 同时关联 `"server"` 与 `"litellm"` 别名查找）。
  - 新增 `addProvider(String connectionId, LLMProvider provider)`、`getProviderById(String connectionId)`、`getProviderId(LLMProvider provider)`、`getDefaultProviderId()`、`setDefaultProviderId(String connectionId)`、`getProviderIds()`。
  - 既有 `getProvider(LLMProviderType)`、`getProviderTypes()`、`Flow` 节点（`OpenAIFlowNode` / `DeepSeekFlowNode` 等）**保持 100% 二进制与源码兼容**。
- `ProviderWiring`（`core-ai-cli/src/main/java/ai/core/cli/config/ProviderWiring.java`）：
  - 遍历 `store.profiles()`，按 `profile.id` 注册 `LiteLLMProvider`，不再强转 `LLMProviderType`。
  - 统一默认连接解析链（TS `ProviderStore.ts` 与 Java `ProviderWiring.java` 同构，消除 S3 分歧）：
    1. 显式 `store.default`（若为 `"server"` 且已登录/已注册 `LITELLM`，返回 `"server"`；若命中某 profile 的 `id`，返回该 `id`）；
    2. Legacy `agent.properties` 中的 `active.provider`（仅引擎侧有效；Desktop main 若不读 `agent.properties` 则在未设置 `store.default` 时标明 `defaultReason="auto"` 并以 engine `model/get` 为准）；
    3. 首个已配置的 direct profile（`store.profiles().getFirst().id`）；
    4. 已登录时的 `"server"`；
    5. 引擎中首个已注册的 legacy provider；
    6. `null`（无任何可用连接）。

#### 6.2.2 精确 RPC 与 IPC 契约

所有字段变更均严格向后兼容（仅追加新字段，保留旧字段供过渡期消费）：

**1. `model/list`（Engine RPC，响应升级）**

```json
{
  "source": "mixed",
  "defaultConnectionId": "minimax",
  "connections": [
    {
      "connectionId": "minimax",
      "kind": "direct",
      "label": "MiniMax",
      "endpointHost": "api.minimax.cn",
      "status": "ready",
      "defaultModel": "MiniMax-M4",
      "models": [
        {
          "model": "MiniMax-M4",
          "displayName": "MiniMax-M4",
          "connectionId": "minimax",
          "source": "direct",
          "reasoningEfforts": ["low", "high", "max"]
        }
      ]
    },
    {
      "connectionId": "server",
      "kind": "server",
      "label": "core-ai server",
      "endpointHost": "uat.core-ai.example.com",
      "status": "ready",
      "defaultModel": "claude-sonnet-4",
      "models": [
        {
          "model": "claude-sonnet-4",
          "displayName": "Claude Sonnet 4",
          "connectionId": "server",
          "source": "server",
          "upstreamProvider": "Anthropic",
          "reasoningEfforts": ["low", "high"]
        }
      ]
    }
  ],
  "models": [
    {
      "model": "MiniMax-M4",
      "connectionId": "minimax",
      "providerType": "minimax",
      "provider": "MiniMax",
      "source": "direct",
      "reasoningEfforts": ["low", "high", "max"]
    }
  ]
}
```

说明：
- 新增一等字段 `connections[]` 与 `defaultConnectionId`，Desktop UI 直接按 `connections` 驱动两段式选择器，**不再自行拼凑来源分组**。
- `connections[]` 排序约定：当前默认连接置顶，其余直连按配置顺序排列，已登录的 `server` 排在固定位置（或按默认优先，其余保持稳定顺序）。
- 保留扁平 `models[]`（补齐 `connectionId` 字段），兼容旧客户端与脚本。
- 若 `server` 已登录但拉取 `/models` 超时/失败，`connections` 中仍保留 `server` 项并标 `status: "degraded"`、`error: "..."`，不隐藏也不影响直连列表。

**2. `model/get`（Engine RPC，请求 `{ sessionId? }`）**

```json
{
  "connectionId": "minimax",
  "kind": "direct",
  "label": "MiniMax",
  "endpointHost": "api.minimax.cn",
  "model": "MiniMax-M4",
  "scope": "session",
  "isOverride": false,
  "modelListed": true,
  "stale": false,
  "provider": "minimax",
  "source": "direct"
}
```

当历史会话 sidecar 指向已删除/未登录连接时（修复 S6）：
```json
{
  "connectionId": "server",
  "kind": "server",
  "label": "core-ai server",
  "endpointHost": "uat.core-ai.example.com",
  "model": "claude-sonnet-4",
  "scope": "fallback",
  "isOverride": false,
  "stale": true,
  "staleReason": "connection_missing",
  "requestedConnectionId": "old-minimax",
  "requestedModel": "MiniMax-M4",
  "provider": "litellm",
  "source": "server"
}
```

说明：
- 即使 session 尚未 resume 到内存，`ModelSettingsApi.sessionModel()` 也必须校验 `stored.connectionId` 是否存在于当前 `LLMProviders`；若不存在，立刻返回降级后的有效连接+模型，并置 `stale: true`。
- `isOverride`：`true` 当且仅当当前会话实际 `connectionId` 与 `defaultConnectionId` 不同，直接驱动 Session Header 例外徽章。

**3. `model/set`（Engine RPC，请求与响应）**

请求：
```json
{
  "sessionId": "cli-xxx",
  "connectionId": "minimax",
  "model": "MiniMax-M3",
  "provider": "minimax",
  "scope": "session"
}
```
- 校验规则：
  - 优先读 `connectionId`，缺省读 `provider`（兼容旧客户端）。
  - 当传入 `sessionId` 时：强制仅作用于该会话并写 sidecar，**绝不修改全局默认**；若该会话正在运行回合，返回业务错误 `SESSION_BUSY`（`cannot switch model while a turn is running`），防止中途篡改 live agent。
  - 当不传 `sessionId` 且 `scope === "default"`（或旧客户端不传 `sessionId`）：持久化更新全局默认连接与默认模型。
  - 若 `model` 不在 `connectionId` 对应的 `models` 清单中：允许生效（支持手动模型名），返回 `warn` 与 `modelListed: false`。

**4. `provider/setDefault`（Engine RPC，P2 可选热更新）**

- 请求 `{ connectionId: "minimax" | "server" }`：若该 `connectionId` 已在引擎 `LLMProviders` 中注册，直接在内存中执行 `setDefaultProviderId(connectionId)` 并返回最新默认连接与默认模型，**无需重启引擎**。
- 若该连接尚未加载（如刚新建的 profile），返回 `reloadRequired: true`，回退走 main 进程安全点重启。

**5. `thinking/get` 与 `thinking/set`（Engine RPC）**

- 请求支持 `connectionId`（优先于 `provider`）与 `sessionId`。
- 对直连 profile 读写 `llm-providers.json` 中对应 profile 的 `reasoningEffort`；对 `server` 连接继续读写 `litellm.request.extra_body`（或 `store.serverReasoningEffort`）。本次合并交付不保留按 `providerType` 写 `agent.properties` 的中间态。

**6. Desktop Main IPC `providers:*`（`core-ai-desktop/src/main/main.ts`）**

| IPC 方法 | 变更内容 |
|---|---|
| `providers:list` | 返回体新增：`effectiveDefaultConnection`（采用与 `ProviderWiring` 一致的权威解析结果）、`defaultReason`（`"explicit" \| "first_direct" \| "signed_in_server" \| "none"`）、`activeServerHost`、`pendingReloadWorkspaces: string[]`、每个 profile 的 `endpointHost` 与 `presetMismatch?: boolean`（用于检测伪装 profile） |
| `providers:save` | 支持 `profile.id`（新建可选，自动从 label 生成唯一 slug；编辑锁定或通过显式 rename 变更）、`profile.protocol`、`profile.preset`、`profile.reasoningLevels`、`profile.reasoningEffortMap`；响应新增 `reloadState: "reloaded" \| "pending" \| "no_engine"` |
| `providers:delete` | 参数为 `id`（即 `connectionId`）；响应新增 `reloadState` |
| `providers:setDefault` | 参数为 `connectionId`；响应新增 `reloadState`；P2 优先走 `provider/setDefault` 热更新（返回 `reloadState: "hot"`） |
| `providers:rename`（P1 新增） | 用于伪装 profile 一键整理（如 `deepseek` → `minimax`），原子更新 `id`、清理错配的 `reasoningEffortMap`、更新 `default` 与可选 `legacyAliases`，触发一次安全点重载 |
| 新增事件 `providers:changed` | main 在 `providers:save\|delete\|setDefault\|rename\|reset` 及 `auth:login\|switch\|logout` 后主动推送给 renderer，确保左下角、Composer、Settings 多处 UI 实时同步，无需手动刷新 |

---

### 6.3 Desktop UI 设计（最小充分集）

遵循原则：**每一块 UI 只回答一个问题，不遗漏关键路由信息，也不在多处机械重复**。

#### 6.3.1 四处 UI 职责与视觉规范

```text
┌─────────────────── Sidebar ───────────────────┐ ┌──────────────────────── Chat Main ────────────────────────┐
│ ... sessions list ...                         │ │ [Chat Header]                                             │
│                                               │ │   重构 provider 设计    [Override: Server ↺]   [Dock ...] │
│ ───────────────────────────────────────────── │ │   (仅当会话连接 != 全局默认或连接失效时显示此徽章)           │
│ Workspace: core-ai                            │ │                                                           │
│ [Plugin footer actions]                       │ │   ... transcript messages ...                             │
│ ───────────────────────────────────────────── │ │                                                           │
│ ┌─ Model Connection (新增常驻块) ───────────┐ │ │ ┌──────────────────── Composer Card ────────────────────┐ │
│ │ ● Direct · MiniMax                [⇄]    │ │ │ │ Type a message...                                       │ │
│ │   api.minimax.cn                         │ │ │ │                                                         │ │
│ └──────────────────────────────────────────┘ │ │ │ [Workspace: core-ai]                                    │ │
│ ┌─ Server Account (语义收敛) ───────────────┐ │ │ │ [Route: Direct · MiniMax ▾] [Model: MiniMax-M4 ▾]      │ │
│ │ [S] stephen                               │ │ │ │ [Thinking: high ▾]                 [Permissions: ask ▾] │ │
│ │     Account · uat.example.com             │ │ │ └─────────────────────────────────────────────────────────┘ │
│ └──────────────────────────────────────────┘ │ └───────────────────────────────────────────────────────────┘
└───────────────────────────────────────────────┘
```

**1. 左下角 Sidebar Footer（全局默认连接常驻可见）**
- 在 `footer-workspace`（`app.ts:1470`）与 `profile-row`（`app.ts:1486`）之间新增 **`connection-row`（Model Connection 卡片/行）**：
  - **主文本**：
    - 有效默认为直连时：`Direct · <label>`（例如 `Direct · MiniMax`），带本地标识点（实心绿点/芯片图标）。
    - 有效默认为 server 时：`Server · <host>`（例如 `Server · uat.example.com`），带云端标识点（蓝色点/云图标）。
    - 存在 `pendingReload` 时：右侧展示紧凑状态标签 `Reload pending`。
  - **副文本**：
    - 直连时：`<endpointHost>`（例如 `api.minimax.cn`）；若 `default === "server"` 但未登录而被降级到直连，副文本显示 `api.minimax.cn · server signed out`。
    - Server 时：`Gateway · <defaultModel>`。
  - **交互**：点击打开**连接快捷弹窗（Connection Popover）**：
    - 列出 `core-ai server`（已登录显示 host，未登录显示禁用态 + Sign in 链接）与全部 Direct profiles（显示 label + endpointHost + 模型数），当前默认项高亮勾选；
    - 选中即调用 `providers:setDefault(connectionId)` 切换全局默认连接；
    - 底部提供 `Manage providers…` 直达 Settings → Model providers。
- **既有 `profile-row`（平台账号行）语义收敛**：
  - 副文本明确前缀为平台身份（例如当默认连接为 Direct 时显示 `Account · uat.example.com` 且弱化强调色，tooltip 说明「core-ai-server account for Hub, Remote, Media and Server models; current chat default is Direct · MiniMax」）。
  - 未登录但已有 Direct profile 时：账号行保持 `Not signed in` 轻量入口，不渲染错误态，避免给纯直连用户制造焦虑。

**2. Chat 底部 Composer 控制条（当前消息发送路由）**
- 将原来的单个 `Model` 下拉重构为紧邻联动的一对控件：
  - **Connection 选择器（`Route` / `Provider`）**：
    - 选项为 `model/list` 返回的 `connections[]`：
      - 直连项：`Direct · <label>`（tooltip：`<baseUrl>`）
      - Server 项：`Server (<host>)`（tooltip：`<serverUrl>`）
    - 切换 Connection 时：
      - 自动将该会话（或空白窗口 `pendingBinding`）的 model 设为目标连接的 `defaultModel`（若为空取其 `models[0]`）；
      - 若存在 `sessionId`，立即调 `model/set { sessionId, connectionId, model }`；
      - 若为空白窗口，只更新 `state.pendingBinding = { connectionId, model }`；
      - **同步刷新 Model 下拉与 Thinking 下拉**，整个过程不重启 engine、不改全局默认。
  - **Model 选择器（`Model`）**：
    - **严格只渲染当前选中 `connectionId` 下的 `models[]`**！
    - 当选中 `Direct · MiniMax` 时，下拉中只出现 MiniMax 的 10 个模型，无需任何 `(MiniMax)` 后缀 hack。
    - 当选中 `Server` 时，下拉中仅出现 server hub 模型，可按上游厂商（`upstreamProvider`）使用 `<optgroup>` 分组，提升可读性。
    - 若当前会话的 `model` 不在该连接的 `models[]` 中（例如手工配置或列表已删），在顶部插入只读/当前项 `<model> (unlisted)`，确保不丢失当前真实状态。
  - **运行中保护**：当 `state.status === 'running'` 时，禁用 Connection 与 Model 下拉，tooltip 提示「当前回合结束后可切换连接或模型」。

**3. Chat 顶部 Session Header（仅例外态提示）**
- 常规状态（当前会话的连接 == 全局默认连接，且连接有效）：**不新增任何徽章**，保持界面克制。
- 例外态 1（`isOverride === true`）：在标题旁渲染轻量胶囊，例如 `Using Server (default: Direct · MiniMax)`，带「切回默认」快捷按钮（点击将该会话切回默认连接及默认模型）。
- 例外态 2（`stale === true`）：渲染警示胶囊，例如 `原连接 <requestedConnectionId> 不可用，已切至 <label>`，点击可关闭提示或打开 Settings。

**4. Settings → Model providers**
- **Default connection 单选**：直接渲染 `providers:list` 返回的 `effectiveDefaultConnection`（修复 S3），同时展示 `defaultReason`（如「未手动指定，当前自动使用首个直连配置」）。
- **Profile 列表**：展示 `label`、`id`、`baseUrl`、模型数量、默认模型、`key hint`；若存在 `presetMismatch` 显示「整理 ID 与推理配置」按钮。
- **Add / Edit Provider 弹窗（P1）**：
  - 顶部为 **Template（预设模板）**：`DeepSeek`、`MiniMax`、`OpenRouter`、`OpenAI`、`Custom OpenAI-compatible`。
  - 切换模板仅预填下方字段（`Label`、`ID`、`Base URL`、`Models`、`Default model`、`Reasoning levels`），用户可以自由修改 `Label` 与 `ID`（ID 实时校验 slug 格式与唯一性）。
  - `Protocol` 固定展示 `OpenAI-compatible (Chat Completions)`（只读，为未来多协议预留）。
  - 当用户在基于某模板创建/编辑时修改了 `Base URL` 到不同域名，界面主动提示并允许清除不匹配的 `reasoningEffortMap`，彻底杜绝 MiniMax 继承 DeepSeek quirks。

#### 6.3.2 降级态矩阵

| 环境状态 | 左下角 Connection 块 | Composer Connection + Model | 发送行为 |
|---|---|---|---|
| 已登录 + 有 Direct（默认 Direct） | `Direct · MiniMax` / `api.minimax.cn` | `Direct · MiniMax` + MiniMax 10 个模型 | 发往 `api.minimax.cn` |
| 已登录 + 有 Direct（默认 Server） | `Server · uat.xxx` / `Gateway` | `Server (uat.xxx)` + Server 模型 | 发往 UAT server gateway |
| 未登录 + 有 Direct | `Direct · MiniMax` / `api.minimax.cn`（正常态）；账号行弱化 `Not signed in` | `Direct · MiniMax` + MiniMax 模型（无 Server 选项） | 发往 `api.minimax.cn` |
| 已登录 + 无 Direct | `Server · uat.xxx` | `Server (uat.xxx)` + Server 模型 | 发往 server gateway |
| 未登录 + 无 Direct（零 provider） | `No provider configured`（警告色，点击去 Settings） | 替换为 `Add provider` / `Sign in` 引导按钮 | 拦截发送并提示配置 provider（后端仍兜底返回 `NO_PROVIDER_CONFIGURED`） |
| 无 workspace（Default 模式） | 照常消费 `providers:list` 显示当前默认连接（不再空白） | 只读展示默认连接与默认模型（或在发首条消息建默认 workspace 时继承） | 建 workspace 并用所选连接发出首条消息 |
| 配置已保存但有运行中回合 | Connection 块显示 `Reload pending` 标签 | 保持当前运行中会话原连接并禁用切换 | 当前回合继续走旧连接不被打断；回合结束后自动重载并刷新 UI |

---

### 6.4 会话与路由状态机

#### 6.4.1 状态流转图

```mermaid
stateDiagram-v2
    [*] --> BlankWindow: 打开工作区 / 新建对话
    BlankWindow --> BlankWindow: 切换全局默认 (未手动改选时跟随默认)
    BlankWindow --> BlankPinned: 用户在 Composer 改选 Connection/Model (写入 pendingBinding)
    BlankPinned --> BlankPinned: 切换全局默认 (保留用户 pendingBinding，不覆盖)
    BlankWindow --> LiveSession_Idle: 发送首条消息 (session/create + 固化绑定到 sidecar)
    BlankPinned --> LiveSession_Idle: 发送首条消息 (session/create + model/set pendingBinding)

    LiveSession_Idle --> LiveSession_Running: session/send
    LiveSession_Running --> LiveSession_Idle: turn 结束
    LiveSession_Idle --> LiveSession_Idle: Composer 切换 Connection/Model (仅改当前会话 sidecar)
    LiveSession_Idle --> LiveSession_Idle: 全局默认变更 (不影响已绑定会话; 更新 isOverride 徽章)

    LiveSession_Running --> ReloadPending: 用户保存/删除 Provider (不杀运行中回合)
    ReloadPending --> EngineReloading: 所有运行中回合结束
    LiveSession_Idle --> EngineReloading: 用户保存/删除 Provider (空闲立即重载)
    EngineReloading --> LiveSession_Idle: engine:reloaded -> session/resume + refreshModelState

    LiveSession_Idle --> StaleFallback: 重载后原 connectionId 消失/失效
    StaleFallback --> LiveSession_Idle: 降级到当前默认并提示; 用户可重选覆写 sidecar
```

#### 6.4.2 核心操作语义表

| 用户动作 | 影响全局默认？ | 影响空白窗口？ | 影响其他已存在会话？ | 触发 Engine 重载？ |
|---|---|---|---|---|
| Settings / 左下角切换 Default Connection | **是**（写 `store.default`） | 未改选的空白窗口立即跟随；已有 `pendingBinding` 的不覆盖 | **否**（已绑定会话保持原路由；仅更新 `isOverride` 显示） | P0/P1：安全点重载（最多一次）；P2：目标连接已加载时热更新（0 重载） |
| Settings 新增 / 编辑 / 删除 Profile | 删除当前默认时自动回落 `store.default`；新增仅当当前无可用默认时设为默认 | 重载后刷新可用连接清单 | 未被删除的连接不受影响；指向被删连接的会话重载后进入 `StaleFallback` | **是**（空闲立即，忙碌标记 `pendingReload` 待回合结束后重载） |
| Composer 在已有会话中切 Connection / Model | **否** | 无关 | **否**（仅写当前 `sessionId` 的 sidecar） | **否**（内存即时切换） |
| Composer 在空白窗口中切 Connection / Model | **否** | **是**（更新 `pendingBinding`） | **否** | **否** |
| 首条消息创建新会话 | **否** | 转为正式会话并清空 `pendingBinding` | **否** | **否** |
| 登录 / 切换 Server Env / 登出 | **不改写** `llm-providers.json`；若 `default=="server"` 且登出，运行时有效连接自动降级 | 刷新 `server` 连接状态与模型列表 | 绑定 `server` 的会话随新 env/登出刷新；绑定 Direct 的会话完全不受影响 | 沿用现有 `auth:switch/logout` 的 `shutdownAll` |

**关于新会话的绑定固化（D3-A，已确认）**：
- 建议在 `session/create` 创建会话（或发出第一条消息）时，把该会话初始解析出的 `(connectionId, model)` 立即写入 `models.json` sidecar。
- 理由：用户今天用 `Direct · MiniMax` 创建并聊完会话 A，明天把全局默认切回 `Server` 后重新打开会话 A 继续追问，用户预期会话 A 延续原先的 MiniMax 模型上下文，而不是被全局默认静默换成了另一个模型。
- 对历史上从未写入 `models.json` 的旧会话：加载时遵循全局默认（不回填历史），首次在 Composer 改选或按需升级后再落盘。

---

### 6.5 兼容与迁移

| 下游模块 | 现状问题 | P1 兼容改造策略 | 回滚路径 |
|---|---|---|---|
| **v1 `llm-providers.json`** | `version: 1`，无 `protocol`，`id == type` | 读取器原生支持 v1/v2；首次写 v2 前自动备份 `llm-providers.v1.bak`；不强制改写既有 `id` | 用 `llm-providers.v1.bak` 覆盖回退并重启 engine |
| **Sidecar `models.json`** | `{model, provider}`，`provider` 为 type 名 | 新增 `connectionId` 字段并同步写 `provider`；读时 `connectionId` 优先，`"litellm"` 归一 `"server"`；支持 `legacyAliases` 解析 | 旧版忽略 `connectionId`；未知 `provider` 按旧逻辑 warn 并回落默认，不崩溃 |
| **CLI `/model` 与 `ProviderConfigurator`** | `ModelRegistry` 存 `LLMProviderType`；`ModelChoices` 重名吞本地；`ProviderConfigurator` 只让选 enum | `ModelRegistry.ModelEntry` 升级为 `(model, connectionId, label)`；`ModelChoices` 改为按 `(connectionId, model)` 去重并带 `[MiniMax]`/`[Server]` 标识；CLI 新增供应商支持命名 ID 与协议模板 | 保留 `ModelEntry` 兼容访问器与 `ProviderWiring` legacy 回退 |
| **子代理（`SubAgentConfig` / `CliSubagentModelResolver`）** | `CliAppHelper.parseSubAgentConfig` 只认 `LLMProviderType.fromName`；`CliSubagentModelResolver` 按 type 查；`LiteLLMProvider.name()` 恒 `"litellm"` | `parseSubAgentConfig` 先按 `llmProviders.getProviderById(name)` 解析再回退 enum；`CliSubagentModelResolver` 按 `(model, preferredConnectionId)` 解析并返回真实 `connectionId`；父会话未指定子代理模型时直接继承父 agent 的 `LLMProvider`（天然沿用直连连接） | 兼容现有 `agent.sub.<name>.provider=deepseek\|openai\|litellm` 配置写法 |
| **ACP（`AcpAgentRunner`）** | 启动时调用 `ProviderWiring.apply/applyDefault` 与 `CliSubagentModelResolver` | 自动继承 `ProviderWiring` 与 `LLMProviders` 的命名解析，改动极小 | 与 CLI 同步回滚 |
| **遗留 `agent.properties`** | 历史用户可能仍有 `<type>.api.key` 或 `<type>.request.extra_body` | 严格继承 v0.5 ADR-07：只读兼容，不提供导入/删除入口，不写入任何 API key；P1 起直连 `thinking/set` 写入 `llm-providers.json` 而非 `agent.properties` | 删除 `llm-providers.json` 即恢复纯 legacy 行为 |

---

## 7. 失败路径与边界用例

| 编号 | 场景 | 期望显示 | 期望路由 | 恢复动作 |
|---|---|---|---|---|
| E1 | 直连 profile 被删除，打开原绑定该 profile 的历史会话 | Composer 自动切到降级后的有效连接+模型；Session Header 显示警示胶囊「原连接 `<id>` 已删除，已切至 `<fallback>`」 | 路由到当前有效默认连接及其默认模型（**不**把原模型名错发给新连接） | 用户可在 Composer 重选连接/模型覆盖 sidecar，或关闭提示 |
| E2 | 用户登出 core-ai-server，但 `default=="server"` 且存在 Direct profile | 左下角显示 `Direct · <label>`，副文本提示 `server signed out`；Settings 中 `server` 选项禁用；Composer 仅保留 Direct 连接 | 有效路由自动降级到首个 Direct profile；**不改写** `llm-providers.json` 中的 `default` | 重新登录 server 后自动恢复 `server` 默认；或用户显式将默认改为 Direct |
| E3 | 用户登出 core-ai-server，且无任何 Direct profile（零 provider） | 左下角显示 `No provider configured`（警示）；Composer 显示 `Add provider` / `Sign in` 引导 | 拦截发送；若直接调 `session/create` 引擎返回 `NO_PROVIDER_CONFIGURED` | 点击引导去 Settings 新增直连或登录 server |
| E4 | Sidecar `models.json` 损坏（非法 JSON） | 正常打开会话，按默认连接展示，无崩溃 | 沿用 `SessionModelStore.quarantine()` 移走坏文件并路由到默认连接 | 用户后续切模型时自动重建干净 sidecar |
| E5 | Sidecar 指向不存在的 `connectionId`（如手动编辑文件或跨机复制） | `model/get` 返回 `stale: true, staleReason: "connection_missing"`；UI 同 E1 展示降级警示 | 路由到有效默认连接与默认模型 | 用户在 Composer 任选一次模型即覆写修复 |
| E6 | 当前会话的 `model` 不在所属 profile 的 `models` 清单内 | Model 下拉保留该模型并标记 `(unlisted)`；若为 `model/set` 触发则 toast 展示 `warn` | 仍路由到该 `connectionId` 端点并携带该 `model` 字段 | 用户可继续使用，或在 Settings 补录该模型，或改选列表内模型 |
| E7 | 回合运行中用户保存/删除了 profile，引擎尚未重载 | `providers:save\|delete` 返回 `reloadState: "pending"`；左下角显示 `Reload pending`；Composer 锁定不许中途切模型；Toast 明确告知「配置已保存，当前回合结束后生效」 | 运行中回合继续走旧内存配置直至完成，**不被静默杀掉** | 最后一条运行中回合结束后 main 自动执行 `applyProviderReload`，发 `engine:reloaded`，UI 清除标记并刷新 |
| E8 | 跨连接同名模型（如 `deepseek-chat` 同时存在于 `Direct · DeepSeek` 与 `Server`） | 两段式选择器中分别位于各自连接下，列表内无重名冲突；CLI `/model` 与日志带 `[Direct · DeepSeek]` / `[Server]` 区分 | 严格按 `(connectionId, model)` 路由到对应端点与 key，零串台 | 无需恢复，结构性消除 |
| E9 | 已登录 server 但网络异常导致 hub `/models` 超时或 5xx | Direct 连接与模型列表完全正常可用；`Server` 连接标记 `status: "degraded"`，切到 `Server` 时显示「模型列表获取失败（可重试）」并回退上次缓存或 `serverModel` | Direct 对话完全不受影响；Server 对话若已有缓存模型仍可尝试发起 | 提供重试刷新按钮；`model/list` 60s TTL 过期后自动重拉 |
| E10 | 历史 v1 伪装 profile（`id=deepseek, label=Minimax, baseUrl=api.minimax.cn`）直接升级 | 左下角正确显示 `Direct · MiniMax`（`api.minimax.cn`），Composer 模型列表仅列 MiniMax 10 个模型；Settings 提示可一键整理 ID 与推理映射 | 继续路由至 `https://api.minimax.cn/v1`，历史 sidecar `"provider":"deepseek"` 无损命中 | 用户可点击「整理为 `minimax`」释放 `deepseek` 槽位以便同时添加 DeepSeek |
| E11 | Engine 尚未启动（Desktop 刚打开处于 Default 无 workspace 模式） | 左下角立即展示由 main 计算的 `effectiveDefaultConnection`；Composer 展示默认连接预览 | 首条消息触发创建默认 workspace 并启动 engine，读取同一份 `llm-providers.json` | 自动对齐，无需用户介入 |
| E12 | 直连端点返回 401/403/404 或断网 | 聊天气泡展示可读错误，指明失败的连接名与域名（例如 `MiniMax (api.minimax.cn): HTTP 401`），避免用户误以为是 core-ai-server 报错 | 仅本次请求失败，不影响其他连接与会话历史 | 点击错误提示中的「检查配置」跳至 Settings → Model providers |

---

## 8. 验收标准（可执行断言）

### 8.1 单元测试与集成测试断言

| 编号 | 阶段 | 测试对象 | 可执行断言 |
|---|---|---|---|
| T1 | P0 | `ProviderStore.ts` & `ProviderWiring.java` 共享夹具 | 对同一组 8 种场景（`default=null/server/direct` × `signedIn=true/false` × `profiles=empty/non-empty`），TS 与 Java 计算出的 `effectiveDefaultConnection` 100% 一致 |
| T2 | P0 | `ModelSettingsApi.java` | 删除某 profile 后，对未 resume 的历史会话调用 `model/get { sessionId }`，断言返回 `stale == true`、`connectionId == <fallback>`、`requestedConnectionId == <deleted>` |
| T3 | P0 | `ModelSettingsApi.java` | 登录 stub server + 配置直连 profile 时，`model/list` 返回 `connections` 数组长度为 2，每项的 `models[]` 中所有条目的 `connectionId` 均等于父连接 `connectionId` |
| T4 | P1 | `LlmProviderStore.java` & `ProviderStore.ts` | 同时保存 `id="minimax"`（`api.minimax.cn`）与 `id="deepseek"`（`api.deepseek.com`），往返读写后两者独立存在、互不覆盖；尝试保存 `id="server"` 或 `id="litellm"` 均抛出校验错误 |
| T5 | P1 | `LlmProviderStore.java` | 读取 v1 伪装文件（`id=deepseek, label=Minimax, baseUrl=https://api.minimax.cn/v1`），不写盘即可正常解析；首次写入前生成 `llm-providers.v1.bak`；重命名整理后 `reasoningEffortMap` 不再包含 `max -> xhigh` |
| T6 | P1 | `LLMProviders.java` & `CliSubagentModelResolver.java` | 注册 `minimax`、`deepseek`、`server` 三个连接，其中 `deepseek` 与 `server` 均含同名模型 `deepseek-chat`：分别路由后断言实际 HTTP 请求落到各自 stub 端点且携带各自 Bearer key；`agent.sub.coder.provider=minimax` 解析到 `minimax` 实例 |
| T7 | P1 | 隔离与安全断言 | 执行登录/切 env/登出前后，`llm-providers.json` 的 SHA-256 不变；执行 `providers:save\|delete\|setDefault` 前后，`auth.json` 与 `agent.properties`（不含显式 maxTurn 改动）的 SHA-256 不变；所有 IPC/RPC/日志输出正则扫描不含任何 profile 的明文 `apiKey` |

### 8.2 Dev 环境 E2E 验收场景

| 编号 | 阶段 | 场景与步骤 | 可观测验收断言 |
|---|---|---|---|
| E2E-1 | P0 | 本机已登录 UAT server + 存在 MiniMax 直连（设为默认），启动 Desktop 进入空白 Chat 页 | 1. 左下角常驻区可见 `Direct · Minimax` 与 `api.minimax.cn`，与下方 UAT 账号行视觉分离；<br>2. Composer 的 Connection 显示 `Direct · Minimax`，Model 下拉选项数量精确等于 10 且全为 MiniMax 模型，不含任何 UAT server 模型 |
| E2E-2 | P0 | 在 E2E-1 基础上，点击左下角连接块将默认切到 `Server (uat)`，再打开新对话 | 1. 左下角变为 `Server · <uat-host>`；<br>2. 空白窗口的 Composer Connection 自动变为 `Server`，Model 下拉切换为 UAT server 模型清单；<br>3. 切回之前用 MiniMax 聊过的历史会话，Composer 仍显示 `Direct · Minimax`，且 Session Header 出现 `Using Direct · Minimax (default: Server)` 例外胶囊 |
| E2E-3 | P0 | 在一个空白或已有会话中，仅通过 Composer 把 Connection 从 `Direct · Minimax` 切到 `Server` 并选一个 server 模型发送消息 | 1. 该消息实际路由到 UAT server（可通过 stub/日志验证）；<br>2. 打开 Settings → Model providers 及左下角，确认全局默认连接仍是 `Direct · Minimax`（未被会话切换污染） |
| E2E-4 | P0 | 启动一个耗时 5 秒的流式回合，回合运行中在 Settings 编辑并保存 MiniMax profile | 1. 回合正常输出完成，未被中断或报错；<br>2. 保存瞬间左下角出现 `Reload pending`，Toast 提示待当前回合结束后重载；<br>3. 回合结束 3 秒内触发且仅触发一次 `engine:reloaded`，`Reload pending` 消失 |
| E2E-5 | P1 | 从 v1 伪装配置升级：执行一键整理将 `id=deepseek` 整理为 `minimax`，再新增一个真正的 `DeepSeek`（`id=deepseek`） | 1. 两个直连配置同时出现在 Settings 与 Composer Connection 选择器中，各自模型列表独立；<br>2. 分别给 MiniMax 和 DeepSeek 设不同的 Thinking 档位（如 `off` 与 `high`），抓包/stub 确认发往 MiniMax 的请求体不含 `reasoning_effort: "xhigh"`，发往 DeepSeek 的请求体含预期映射；<br>3. 历史旧会话打开不崩溃 |
| E2E-6 | P1 | 删除正在被某历史会话使用的直连 profile，然后重新打开该历史会话 | Session Header 显示连接失效降级提示，Composer 展示有效降级连接与模型，用户发消息成功走降级连接而不报错 |

---

## 9. 实施计划（D4-B：P0+P1 一次交付）

D4-B 已确认：P0 与 P1 合并为**一次发版**，不先发 P0 中间版本。实现内部仍按「引擎 → 桌面 → 联调」三个批次推进，避免跨模块契约漂移；只 bump 一次版本号，desktop `pinnedEngine` 与新 CLI 同步升级。P2（热切换与 CLI 打磨）留到后续增量。

| 批次 | 核心目标 | 主要改动面（模块与文件范围） | 完成判据 |
|---|---|---|---|
| **A：引擎身份与 RPC（core-ai + core-ai-cli）** | 落地 v2 命名连接、`model/list` 的 `connections[]`、sidecar 双字段、thinking 迁移、子代理/CLI 解析 | - `core-ai`：`LLMProviders.java`（`providersById` + `defaultProviderId`，兼容既有 API）<br>- `core-ai-cli`：`LlmProviderStore.java`（v1/v2 双读、写 v2 前备份 `llm-providers.v1.bak`、slug 与保留字校验）、`LlmProviderProfile.java`（`protocol`/`preset`/`reasoningEffort`/`legacyAliases`）、`ProviderWiring.java`（统一权威默认解析）、`ModelRegistry.java`、`SessionModelStore.java`（`connectionId` + `provider` 双写）、`EngineSessionModels.java`、`ModelSettingsApi.java`（`connections[]`、未 resume 失效 sidecar 校验、`model/set` 语义、`thinking/*`）、`CliSubagentModelResolver.java`、`CliAppHelper.java`、`ModelChoices.java`、`ProviderConfigurator.java`、`EngineBootstrap.java` | `core-ai` / `core-ai-cli` 单元测试通过；T1/T2/T3/T4/T5/T6/T7 断言可执行；v1 破坏性夹具全部覆盖 |
| **B：桌面 main 与 renderer（core-ai-desktop）** | 左下角常驻连接块、Composer 两段式选择器、Header 例外徽章、Settings 预设模板与一键整理、`reloadState` 与 `providers:changed` | - `ProviderStore.ts`（v2 schema、slug、`effectiveDefaultConnection`、`presetMismatch`）、`main.ts`（`providers:list\|save\|delete\|setDefault\|rename`、`providers:changed`、`reloadState`）、`preload.ts`<br>- `renderer/app.ts`：左下角 `connection-row` + Connection Popover、Composer `Connection + Scoped Model`、运行中锁切换、Header `isOverride`/`stale` 胶囊、`Reload pending`、修复 `app.ts:8569` 默认解析、Settings 模板与伪装 profile 整理入口 | `npm run check`、`npm test` 通过；与批次 A 的 v1/v2 fixture 联测一致 |
| **C：联调与 E2E** | 真实进程串联验证，发版准备 | desktop dev 模式使用 `build/core-ai-cli/install` 新引擎；`engine/engine.json` 与打包脚本同步；版本号并入本次功能提交 | E2E-1 ~ E2E-6 在 dev 环境可复现通过；旧 engine 的 `models[]` fallback 实测生效 |

P2 增量（后续单独立项，不阻塞本次交付）：

| 阶段 | 核心目标 | 主要改动面 |
|---|---|---|
| **P2：热切换与跨端打磨** | 切默认连接不重启 engine；CLI `/model` 支持命名直连且不吞重名模型；错误气泡附带连接名 | `provider/setDefault` 热更新 RPC、`session/create` 首消息固化、`ModelChoices.java` / `ModelPicker.java` / `ProviderConfigurator.java`、错误提示 UI |

---

## 10. 决策台账（ADR）

| 编号 | 决策 | 理由 | 主要替代方案及未选原因 | 代价 | 状态 |
|---|---|---|---|---|---|
| ADR-01 | 将「凭据来源 + 端点 + 路由目标」合并为一等概念 `Connection`，并与 `ServerAccount`（平台账号）在 UI 与概念上显式分离 | 三者在产品中严格一一对应，合并后心智最简；分离平台账号可彻底消除「登录了 UAT 就以为聊天走 UAT」的错觉 | 把直连名塞进账号行覆盖服务器域名：会破坏多 env 切换与登出入口，且未登录时概念扭曲 | 左下角增加一个紧凑连接行，占少量垂直空间 | 已确认（2026-12-04，按推荐） |
| ADR-02 | Composer 底部从单一合并下拉重构为「`Connection` + `Scoped Model`」两段式联动选择 | 满足「Model 列表切到本地 provider」诉求，彻底消除 server 模型淹没本地模型、误选跨计费域与同名模型歧义，同时保留单会话临时切连接能力 | 1) 单一下拉加 `<optgroup>`：几十个 server 模型仍在列表内干扰；<br>2) 严格只看全局默认（取消会话切连接）：跨连接对比模型必须去 Settings 重载 engine，太重 | Composer 控制栏增加一个紧凑选择器（需注意窄屏折叠） | 已确认（2026-12-04，按推荐） |
| ADR-03 | 推翻 v0.5 ADR-02，在 P1 引入命名 `connectionId`（slug）+ `protocol` + 可选 `preset`，解除与 `LLMProviderType` 枚举的绑定 | 本机 MiniMax 已证实 v1 槽位模型第一时间撞墙并引发 quirks 泄露 | 在 `LLMProviderType` 枚举中硬编码加 `MINIMAX`、`QWEN` 等：每来一家新厂商就要发版改 enum，仍无法支持同一协议多个自定义网关 | 需在 `LLMProviders`、`LlmProviderStore`、`ModelRegistry` 与 sidecar 做一轮兼容升级 | 已确认（2026-12-04，按推荐） |
| ADR-04 | 在 `core-ai` 的 `LLMProviders` 上做向后兼容的命名 ID 扩展，而非在 `core-ai-cli` 另建旁路注册表 | 保证主会话、子代理、CLI、ACP、Compression 共用单一权威注册表，避免双轨状态漂移 | 旁路 `NamedProviderRegistry`（方案 B）：维护成本翻倍且易与 `getDefaultProvider()` 失步 | 需轻微扩展 `core-ai` 核心模块（完全兼容既有 Flow/API） | 已确认（2026-12-04，按推荐） |
| ADR-05 | 仅在例外态（会话连接 ≠ 全局默认，或原连接失效降级）于 Session Header 显示轻量提示徽章；常态保持沉默 | 避免左下角、Header、Composer 三处同时重复显示同一连接名，保持高信噪比 | 常驻在 Header 也显示连接名：视觉冗余，且难以一眼区分「默认」与「覆盖」 | 需由 `model/get` 返回 `isOverride` 与 `stale` 字段 | 已确认（2026-12-04，按推荐） |
| ADR-06 | 全局默认切换不影响已存在会话；会话内切换不改全局默认；新建会话在落盘时固化其 `(connectionId, model)` | 保证历史会话模型上下文稳定可预测，防止误触全局默认或误触单会话切换引发连锁变更 | 1) 切全局默认同步改所有未覆盖会话：老会话上下文会静默换模型；<br>2) Composer 切模型同时改全局默认：用户临时试用某模型会污染后续所有新会话 | 新会话建完后用户若改全局默认，需要开新会话或点「切回默认」才能在旧会话生效 | 已确认（2026-12-04，按推荐） |
| ADR-07 | 直连 profile 的默认 Thinking 档位在 P1 迁入 `llm-providers.json`（`reasoningEffort`），不再按 `type` 写 `agent.properties` | 同协议多端点按 `type` 写必然互相覆盖；同时贯彻「`agent.properties` 尽量不承载 provider 状态」的方向 | 继续写 `agent.properties` 但改键名为 `<connectionId>.request.extra_body`：仍分散在两个文件，删除 profile 后还会留下垃圾键 | `thinking/set` 需增加对 `LlmProviderStore` 的轻量写入路径（仅写非凭据字段） | 已确认（2026-12-04，按推荐） |
| ADR-08 | v1→v2 迁移保持原 `id` 不变，对「伪装 profile」（如 `id=deepseek` 指向 `api.minimax.cn`）提供显式一键整理而非静默重命名 | 静默改 `id` 可能导致用户外部脚本或历史 sidecar 意外失配；显式整理既安全又能清理错配的 DeepSeek 映射 | 自动静默把 `id=deepseek` 改名为 `minimax`：对未预期改动的风险高于显式提示 | 需增加 `providers:rename` IPC 与一小段 Settings 提示 UI | 已确认（2026-12-04，按推荐） |
| ADR-09 | **D4-B**：不拆 P0 中间发版，P0 与 P1 合并为一次交付；实现内部按「引擎 → 桌面 → 联调」三批次推进，只 bump 一次版本号；P2 留作后续增量 | 用户明确选择一步到位：避免 P0 过渡态与随后 P1 schema 迁移造成两次回归面，同时缩短达到最终身份模型的总周期 | P0 先发止血（原推荐 A）：交付更快、单步风险更小，但需要维护一段过渡期并在 P1 再动一次 RPC/sidecar | 单次改动面更大，联调周期更长；通过内部分批与逐批验证控制回归面 | 已确认（2026-12-04，用户选 D4-B） |
| ADR-10 | 回合运行期间锁定 Composer 连接/模型切换，且 `providers:save\|delete` 返回 `reloadState` 并在左下角呈现 `Reload pending` | 防止中途修改 live agent 引发流式回合状态错乱，同时消除「toast 说已重载但实际未生效」的认知黑箱 | 允许回合中途切换并在下一轮生效：实现复杂且界面显示与当前流式输出所属模型矛盾 | 回合运行期间若想切模型需等本轮结束或先点取消 | 已确认（2026-12-04，按推荐） |

---

## 11. 决策结果（D1–D6）

2026-12-04 用户决策：

| 编号 | 决策结果 | 落地影响 |
|---|---|---|
| D1 | **A** | 左下角常驻块始终显示**全局默认连接**；会话真实路由由 Composer 显示，会话覆盖由 Header 例外徽章提示 |
| D2 | **A** | Composer 采用 `Connection + Scoped Model` 两个联动下拉，Model 仅列当前连接模型 |
| D3 | **A** | 新会话落盘时固化 `(connectionId, model)`；之后全局默认变化不影响已有会话 |
| D4 | **B** | P0 与 P1 **合并一次交付**，不先发 P0 中间版本；P2 后续增量（见第 9 节批次 A/B/C） |
| D5 | **A** | 预设模板：DeepSeek、MiniMax、OpenRouter、OpenAI、Custom OpenAI-compatible（5 个） |
| D6 | **A** | 直连 Thinking 档位存入 `llm-providers.json` 的 profile `reasoningEffort`，不再写 `agent.properties` |

下面是决策时的原始选项与推荐理由（保留备查）：

| 编号 | 待决策问题 | 选项 | 原推荐 |
|---|---|---|---|
| **D1** | 左下角常驻连接块显示什么作用域的连接？ | **A（推荐）**：始终显示**全局默认连接**（点击可切全局默认），而当前会话的真实路由由 Composer 显示、会话覆盖由 Header 例外徽章提示；<br>**B**：跟随当前打开的会话变化（会话覆写时左下角也跟着变） | **A**（职责最清晰：左下角=全局默认，Composer=当前会话，避免把会话覆盖误认为全局默认） |
| **D2** | Chat 底部选择模型采用哪种交互形态？ | **A（推荐）**：紧邻的两个下拉 `Connection` + `Model`（Model 仅列所选 Connection 的模型）；<br>**B**：只保留一个 `Model` 下拉，强制过滤为全局默认连接的模型（要切连接必须点左下角或 Settings）；<br>**C**：单一下拉但用 `<optgroup>` 分组展示所有连接模型 | **A**（既满足模型列表切换到本地 provider，又保留单会话灵活切连接能力） |
| **D3** | 切换全局默认连接后，已经创建过的历史会话应该怎样？ | **A（推荐）**：新会话落盘时固化其 `(connectionId, model)`，之后修改全局默认**不影响**已有会话；<br>**B**：未在 Composer 手动改过模型的历史会话，随着全局默认连接一起变动 | **A**（历史会话上下文连贯、可预测；且 Header 提供一键「切回默认」） |
| **D4** | 是否同意分阶段推进（先发 P0 解决左下角可见性与模型目录，再发 P1 落地命名多端点身份重构）？ | **A（推荐）**：先发 P0 止血并验证交互，紧接着推进 P1（命名 ID + 多端点 + MiniMax 整理）；<br>**B**：不拆 P0，直接一步到位交付 P0 + P1 | **A**（风险最小、交付最快，且 P0 协议即面向 `connectionId` 设计，几乎零返工） |
| **D5** | P1 内置哪些常用直连预设模板（仅作新建表单预填）？ | **A（推荐）**：DeepSeek、MiniMax、OpenRouter、OpenAI、Custom OpenAI-compatible（5 个）；<br>**B**：仅保留 DeepSeek、OpenRouter、Custom OpenAI-compatible（3 个） | **A**（直接贴合当前真实使用场景，且模板与身份解耦后新增模板零架构负担） |
| **D6** | `thinking/set` 对直连 profile 的持久化位置（P1）？ | **A（推荐）**：存入 `llm-providers.json` 中对应 profile 的 `reasoningEffort` 字段，不再写入 `agent.properties`；<br>**B**：继续写 `agent.properties`，键名改为 `<connectionId>.request.extra_body` | **A**（彻底避免 `agent.properties` 残留无效键与跨文件分裂） |

---

## 12. 风险与明确不做的事

### 12.1 主要风险与缓解措施

| 风险 | 影响 | 缓解措施 |
|---|---|---|
| **Desktop 与 Engine 版本错配**：升级 P0/P1 后若本地仍跑旧版 `core-ai-cli` 二进制，`model/list` 不返回 `connections[]` 或引擎不认识 v2 文件 | 模型列表退化或直连模型不出现 | 1) 发布时同步更新 desktop `pinnedEngine` 并校验 `syncBundledCli()`；<br>2) P0 renderer 在 `connections` 缺失时按旧 `models[]` 自动分组回退；<br>3) P1 升级前自动保留 `llm-providers.v1.bak` |
| **Thinking / Reasoning 参数跨厂商兼容性**：即使解除 DeepSeek 预设继承，部分 OpenAI 兼容厂商仍可能拒绝未知 `reasoning_effort` 字段 | 首轮 chat 请求返回 400 | 新建非 DeepSeek 模板默认 `reasoningEffort: null`（请求体不发送 `reasoning_effort`），`reasoningEffortMap: {}`；仅在用户显式选择档位时发送 |
| **跨进程并发写 `llm-providers.json`**：Desktop 与 CLI 同时编辑同一文件（含 P1 把 `reasoningEffort` 迁入 store 后写入频次微增） | 极端并发下 last-writer-wins 丢一次编辑 | 两侧写入均保持「写前重读 + 原子替换（temp + fsync + rename）」，且 `thinking/set` 仅局部更新目标 profile 的 `reasoningEffort` 字段 |
| **Composer 控制条窄屏拥挤**：Workspace + Connection + Model + Thinking + Permissions 五组控件并排 | 窗口较窄时文字被过度截断 | Connection 与 Model 采用紧凑胶囊排版并限制最大宽度+省略号+完整 tooltip；极窄宽度下优先折叠标签文字保留图标与值 |
| **历史伪装 profile 用户未注意到整理提示**：长期停留在 `id=deepseek` 下运行 MiniMax | 直到添加真正 DeepSeek 时才遇到 ID 冲突 | 当用户新建 `DeepSeek` 预设且发现 `id="deepseek"` 已被非 DeepSeek 域名占用时，自动为新 DeepSeek 分配可用 ID（如 `deepseek-2`）或弹窗提供「先将 MiniMax 整理为 `minimax`」选项，不阻断操作 |

### 12.2 明确不做的事（Non-Goals）

1. **不修改 `core-ai-server` 后端代码、网关协议、模型目录接口、计费与审计逻辑**。
2. **不做图片生成、视频生成、语音转写/合成的直连**；多模态媒体能力继续走 core-ai-server gateway。
3. **不在本次实现非 OpenAI 协议直连**（如 Anthropic Messages 原生协议、Google Gemini 原生协议、AWS Bedrock）；v2 schema 仅通过 `protocol` 字段预留扩展位。
4. **不做自动模型能力探测**（vision / tool calling / context window 自动嗅探）与多端点自动故障转移（failover / load-balancing）。
5. **不做 OS Keychain / DPAPI 凭据加密**（Java 引擎无法解密 Electron `safeStorage`，沿用 `auth.json` 同级的本地文件 + POSIX 0600 策略）。
6. **不做从 `agent.properties` 导入或一键清理 legacy key 的入口**（延续 v0.5 用户已确认决策 ADR-07）。
7. **不做 `llm-providers.json` 文件监听热重载（fs.watch）**：凭据与端点变更仍由显式动作触发一次安全点 engine reload，避免不可控的重复重启。

---

## 13. 实施细化与自评发现（实施前置，2026-12-04）

以下是主 agent 在实施前逐条对照源码复核本设计时补充的实现约束，均需在批次 A/B 中落实：

| 编号 | 发现 | 实施要求 |
|---|---|---|
| R1 | Thinking 档位的运行期应用路径在 `ProviderWiring.applyProfiles`（`config.mapReasoningEffort(profile::wireEffort)`），而实际 `reasoning_effort` 目前由 `LLMProviderFactory.providerConfig(props, base, type.getName())` 从 `agent.properties` 的 `<type>.request.extra_body` 合并；`AgentSessionRunner.thinkingLevel()` 仅用于展示/transcript | D6-A 落地时：直连 profile 的 `reasoningEffort` 必须在 `applyProfiles` 注入 provider config 的 `extra_body.reasoning_effort`（profile 值优先于 legacy `<type>.request.extra_body`）；`thinking/get` 对直连连返回 profile 值，`thinking/set` 仅写 profile 字段并保持 `restartRequired: true`（引擎重载后生效，符合 N7） |
| R2 | 桌面空白窗口仅在用户手动改模型时才暂存 `pendingModel`；若用户直接使用默认连接+默认模型发首条消息，sidecar 不会落盘，之后改全局默认会静默切换该历史会话 | `session/create` 成功后，Desktop 必须**无条件**调用一次 `model/set { sessionId, connectionId, model }`（即使等于当前默认）；或在 `session/create` 请求中直接携带 `connectionId+model`，服务端写入 sidecar。验收需覆盖「未手动改模型的历史会话不随全局默认变化」 |
| R3 | `EngineSessionModels.applyStored` 目前按 `LLMProviderType` 枚举名匹配 sidecar 的 `provider`；v2 的直连 `provider` 是 connectionId | 读取顺序固定为 `connectionId` → `provider`（精确 connectionId）→ legacy alias → enum type 归一（`litellm`→`server`）；找不到时保持现有 warn + 默认模型，不得抛异常 |
| R4 | `providers:rename` 的 `legacyAliases` 若指向一个已存在的 connectionId，会遮蔽同名真实连接 | 解析别名时**先精确匹配 connectionId**，仅无精确匹配时才查 alias；新建/重命名时禁止产生与现有 connectionId 冲突的 alias |
| R5 | `LLMProviders` 为 `EnumMap<LLMProviderType, LLMProvider>`，多个同协议直连会互相覆盖 | 增加 `Map<String, LLMProvider> providersById` 与 `String defaultProviderId`；`getProvider(type)` 的兼容规则 = 存在 `id == type.getName()` 的连接时返回它，否则返回该 type 下最后注册/默认连接；所有新路径（RPC、sidecar、子代理、thinking）一律按 connectionId 解析，禁止再依赖 EnumMap 做多连接寻址 |
| R6 | 旧客户端（旧 Desktop）读取 `model/list.models[].providerType` 并用它调 `model/set` | 新增 `connections[]` 的同时保留扁平 `models[]`，其中直连条目的 `providerType` 填 connectionId、`source="direct"`，server 条目保持 `litellm`/`server`；`model/set` 的 `provider` 参数按 connectionId 优先解析，保证旧 renderer 不崩 |
| R7 | `LLMProviderProfile.preset(LLMProviderType)` 对 MiniMax 等非枚举类型返回 null，且 Add 弹窗默认 `type='deepseek'` | v2 预设改为独立的模板清单（id/label/baseUrl/models/defaultModel/reasoningLevels/effortMap），不再以 `LLMProviderType` 为模板键；非 DeepSeek 模板默认 `reasoningEffort: null`、`reasoningEffortMap: {}`，避免继承 `max -> xhigh` |
| R8 | 版本号与引擎产物 | 本次合并交付只 bump 一次版本（`buildSrc/src/main/kotlin/Versions.kt` 的 `CORE_AI_VERSION` 与 CLI/desktop 各自版本源保持一致），并入功能提交；`core-ai-desktop/engine/engine.json` 为本地构建产物、不入库，发布打包时由 `scripts/stage-engine.mjs` 重新生成并校验 sha256 |
| R9 | slug 校验的权威实现 | 批次 A 的 `core-ai-cli/.../config/LlmProviderValidator.java` 为权威实现：正则 `^[a-z0-9][a-z0-9_-]*$`（允许下划线，与 §6.1 一致），长度 1–64；保留字除 `server`/`litellm`/`llm` 外额外保留 `llmprovider`、`core-ai` 两个防撞词。批次 B 的 `ProviderStore.ts` 必须逐字复用该正则与保留字集合，不得只对齐到 §6.1 的最小集合 |

---

## 14. 实现修订（2026-12-05）

**ADR-02 / D2-A 已被推翻**：「Composer 底部两段式 `Connection` + `Model`」不再成立，以下修订取代其交互契约：

- 连接切换（全局默认，作用于新会话）只保留在**左下角 Sidebar Footer** 的 `connection-row` 快捷弹窗，以及 Settings → Model providers 的默认连接单选。切换成功后，Composer 的 Model 列表立即按新默认连接刷新（无 live engine 时以 provider store 的 profile 模型兜底）。
- Composer 底部**只保留 Model 下拉**，其作用域仍是当前会话的有效连接。左下角已经常驻显示并可切换 provider/server，Composer 再放一个连接选择器只是机械重复。
- 会话绑定语义不变：既有会话继续使用 `models.json` sidecar 的 pinned 连接与模型；全局默认变化不会静默重路由既有会话；会话连接与全局默认不一致时，Chat Header 继续显示 override 胶囊并提供「Use default」；原连接失效时继续走 stale 胶囊。
- 空白窗口仍遵循「全局默认 + pendingBinding」：全局默认切换后，尚未 pin 到其他连接的空白窗口让 pendingBinding 跟随新默认，不滞留旧连接。
