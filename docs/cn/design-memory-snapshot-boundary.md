# core-ai P1 记忆快照与压缩边界架构设计

| 元信息 | 内容 |
| --- | --- |
| **文档状态** | **DRAFT**（待主 agent 评审与用户拍板，未进入实现） |
| **版本 / 日期** | v0.1 / 2026-12-10 |
| **工作区基线** | `D:\core-ai`（`master` 分支，P0 已合入：`2b0930453`、`c6f908e86`、`1802fb99e`、`b1718ec16`） |
| **前置调研** | [research-memory-refresh-and-prompt-cache.md](research-memory-refresh-and-prompt-cache.md)、`.core-ai/knowledge/project/cli-memory-injection.md`、`memory-governance.md`、`memory-metrics-instrumentation.md` |
| **目标范围** | P1 架构设计（覆盖范围 A–I、决策台账 D1–D8、兼容迁移、失败回滚、测试与观测、分阶段落地） |

---

## 1. 需求原文与目标

### 1.1 需求原文要点（2026-12-09 议题与 P0 拍板延续）

2026-12-09 用户围绕桌面长会话场景提出两个核心架构问题（详见 `.core-ai/knowledge/project/cli-memory-injection.md:81-82,131-134` 及 `docs/cn/research-memory-refresh-and-prompt-cache.md:16`）：

1. **压缩边界刷新记忆**：「desktop 同一会话超长会压缩；memory 注入在 system prompt 里、为保 KV cache 中途不读新记忆；因此考虑在压缩时触发 memory 更新」。
2. **记忆移出 system prompt**：「要不要把 memory 放到 user message 里，让 system prompt 继续命中 KV cache」。
3. **2026-12-09 用户拍板**（原话「按推荐的来吧 先做P0 让agy实现」）：先完成 P0 止血、脏标记与观测字段（已合入 `master`），将「动态记忆彻底移出 `system`」「episodes 收缩（D4）」「跨 Provider 显式缓存提示（D5）」「git 状态/日期位置（D6）」留至 P1 统筹设计。

### 1.2 P1 设计目标

| 目标编号 | 目标描述 | 可验证判据 |
| --- | --- | --- |
| **G1** | **System Prompt 会话内 100% 字节稳定** | 正常对话、压缩前后、TTL 空闲刷新期间，`messages[0]` 及其 SHA-256 哈希零变更（`system_prefix_stable == 100%`）。 |
| **G2** | **动态记忆下沉至自然缓存重置边界** | 压缩边界在现有 `memory_compress` 的 `RoleType.TOOL` 返回体中嵌入 `<memory_snapshot>`；首轮通过只读前导块注入，不新增未声明伪工具名、不污染普通对话与 `undo()`。 |
| **G3** | **注入体积收缩与噪音剥离（D4）** | episodes 由全文预注入改为轻量索引（详情按需 `read_file`），快照总预算压至 **1.5k–2.5k tokens**（硬上限 8KB），且旧快照绝不进入摘要输入。 |
| **G4** | **统一刷新策略、消除带外盲区与子 Agent 串扰** | 合并 P0 的 `MemoryRefreshPolicy` 与 P1 快照生命周期，禁止双套刷新逻辑；修复子 Agent 继承 `CliMemoryLifecycle` 覆盖父实例字段与桌面面板写入不置脏的源码缺口。 |
| **G5** | **可灰度、可观测、可一键回退** | 提供 `agent.memory.snapshot.mode` 回退开关回到 P0 行为，保持 `SnapshotVersion.CURRENT == 2` 磁盘兼容；先补齐 5 项核心观测指标再放量；D5 缓存提示待线上网关探针核实后独立开启。 |

### 1.3 冲突与证据（设计前提 vs 源码事实核查）

按硬边界要求，亲自复核当前 `master` 源码后，发现以下 **6 处前提与源码事实的偏差或隐藏约束**，单列于此作为后续设计的硬依据，不作粉饰或臆测：

| 编号 | 原始前提 / 假设 | 源码实核事实 | 源码精确落点 | 对 P1 设计的影响 |
| --- | --- | --- | --- | --- |
| **C1** | `MdMemoryProvider` 当前预注入「最近 2 篇 episodes 原文，**每篇 4KB**（最多 2 篇 × 4KB）」 | `MAX_EPISODE_CHARS = 4 * 1024` 是**最多 2 篇共享的总预算**（`remaining` 逐篇扣减），非每篇 4KB；且 `load()` 方法体在 `:61-79`（`:56-60` 为 Javadoc）。当前最坏总注入上限约为：Global 8KB + Index 4KB + user 2KB + recent 10 页 ~1.5KB + episodes 4KB ≈ **19.5KB**。 | `MdMemoryProvider.java:26-32,61-79,207-241`、`GlobalUserMemory.java:25` | D4 收缩计算基线以 **4KB 合计**为准，同时把 Global 8KB 与 Index 4KB 纳入总预算表，才能真正把总快照压进 1.5k–2.5k tokens。 |
| **C2** | 注入装配在 `CliAgent` 构建时「只读一次磁盘」 | 单次 `CliAgent.of(config)` 实际调用 **3 次** `MdMemoryProvider.load()` 磁盘读 + **2 次** `CliAgentGitStatusPrompt` 构造：① `:108` `configureSystemPrompt` → `constructPromptSection`；② `:118` `builder.build()` → `CliMemoryLifecycle.afterAgentBuild` → `MemoryTriggerService.init`（`:98` 再读一次算指纹）；③ `:128` `configureExecutionContext` → `:235` 再次调用 `constructPromptSection` 供子 Agent 继承。 | `CliAgent.java:108,118,128,235,431-458`、`CliMemoryLifecycle.java:37-40`、`MemoryTriggerService.java:95-98` | P1a 需合并 `constructPromptSection` 单次构造，并将初始快照装载收口到统一入口，避免 3 次重复 IO 与快照内容时间差。 |
| **C3** | 子 Agent 仅继承 `ENVIRONMENT / INSTRUCTIONS / MEMORY` 三个静态/只读段，不干扰主会话刷新状态 | `AbstractLifecycle.inheritInSubagent()` 默认返回 **`true`**；`TaskTool.inheritedLifecycles` 仅过滤 `CompressionLifecycle`；`CliMemoryLifecycle` **未覆盖 `inheritInSubagent()`** 且持有可变字段 `private Agent agent`。子 Agent 通过 `SubagentAgentFactory.buildFromProfile` 或 `DefaultExploreAgent.of` 构建时，会用同一 `CliMemoryLifecycle` 实例触发 `afterAgentBuild(subagent)`，**覆盖主会话的 `this.agent` 引用**、为子 Agent 注册 `memoryTools` 并挂接压缩监听！ | `AbstractLifecycle.java:20-22`、`TaskTool.java:67-72,333`、`CliMemoryLifecycle.java:25-44`、`SubagentAgentFactory.java:68`、`DefaultExploreAgent.java:53` | **高危前置缺陷**：P1a 必须让 `CliMemoryLifecycle.inheritInSubagent()` 返回 `false`，否则 P1 在 `CliMemoryLifecycle` 中维护的首轮/TTL 快照注入会被子 Agent 劫持。 |
| **C4** | 桌面面板写入记忆后，活跃会话可通过 `memoryDirty && idle > TTL` 感知带外改动 | `LocalMemory.write`（桌面面板/插件写 `.core-ai/knowledge/**`）、`MemoryTriggerService.clearKnowledge` 及 `MemoryCommandHandler.openInEditor` 落盘后均**未调用 `markAllAgentsDirty()`**。 | `LocalMemory.java:90-132`、`MemoryTriggerService.java:146-157`、`MemoryCommandHandler.java:109-129` | 必须将 `LocalMemory.write`、`clearKnowledge` 接入 `markAllAgentsDirty()`，并在 TTL 到期时对文件集 `(size, mtime)` 做廉价兜底巡检，才能覆盖桌面面板与外部编辑器写入。 |
| **C5** | 仅需移出 `<memories>` 即可令桌面会话 `messages[0]` 100% 不变 | `DesktopSessionTools.appendArtifactInstructions` 在恢复不含 `submit_artifacts` 标记的旧桌面会话时，仍会就地追加改写 `messages[0]`；且 `CliAgentHookPrompt` 会把 `sessionStart` 钩子输出拼入 `system`。 | `DesktopSessionTools.java:47-66`、`CliAgent.java:102,456` | `DesktopSessionTools` 属一次性旧会话补丁（已幂等守卫），不影响正常 P1 会话；但验收 `system_prefix_stable` 时须识别该一次性迁移，且评估跨会话前缀复用时须说明 `HookPrompt` 的变量性。 |
| **C6** | 既有文档曾记载 `AnthropicMessagesProtocol.java:320` 硬编码 `cache_creation_input_tokens = 0` | P0 提交 `c6f908e86` 已将其改为调用 `cacheCreationTokens(usage)` 透传响应字段；客户端请求侧与服务端网关代理侧确实均未注入 `cache_control` 或 `prompt_cache_key`。 | `AnthropicMessagesProtocol.java:312-345`、`LiteLLMProvider.java:195-243`、`LiteLLMResponsesRequestMapper.java:24-39`、`GatewayProxyService.java:247-264` | D5 仅需建设请求侧可选适配层，响应侧 `Usage` 与 `AnthropicMessagesProtocol` 无需重复改造（只需补 `CliTraceSpan.cacheCreationTokens`）。 |

---

## 2. 现状与问题（P0 之后仍存在的缺口）

P0（`2b0930453`、`c6f908e86`、`1802fb99e`、`b1718ec16`）完成了「止血 + 脏标记 + 写入成本观测」：不再在后台维护或抽取落盘时热改活跃会话的 `messages[0]`，而是由 `MemoryRefreshPolicy`（`MemoryRefreshPolicy.java:19-84`）把刷新收敛至三个边界——压缩 `COMPLETED`、`memoryDirty && idle >= 480s`、恢复会话首轮对账（`reconcileLoaded`）。

但在 P0 架构下，以下 **5 类结构性问题**依然存在：

1. **System Prompt 仍随记忆变动，无法在压缩前后与跨会话间 100% 复用**：
   - `MemorySystemPrompt.inject()`（`MemorySystemPrompt.java:54-57`）把动态 `<memories>` 拼进 `systemPromptAppendix`；每次刷新时 `MemorySectionManager.applyAgentMemorySection`（`MemorySectionManager.java:39-50,76-82`）仍同时改写 `systemPromptAppendix` 与 `messages[0]`。
   - 结果：压缩边界若记忆变化，`messages[0]` 尾部（`<memories>` + `CliAgentHookPrompt`）仍发生前缀断裂；若 TTL 过期刷新，尽管对话历史缓存大概率已失效，但长 TTL 提供商（如 DeepSeek 磁盘缓存或 Anthropic 1h 缓存）上的 `Tools + System` 仍被击穿；同工作区多会话间也无法共享完全一致的 `system` 前缀。
2. **动态自动抽取记忆仍享有 `RoleType.SYSTEM` 最高指令权限**：
   - 后台 `MemoryTriggerService.runExtractionAgent`（`MemoryTriggerService.java:394-426`）从包含网页内容、第三方代码、工具输出的对话中自动写盘并回灌 `messages[0]`，违背 Instruction Hierarchy 安全最小权限原则，保留了持久化记忆投毒（MINJA / AgentPoison）提权面。
3. **预注入体积偏大，且重复加载**：
   - `MdMemoryProvider.load()`（`MdMemoryProvider.java:26-32,61-79`）加上 `GlobalUserMemory`（`GlobalUserMemory.java:25`）最坏可注入 ~19.5KB（中英混排可达 5k–7k tokens），其中 `loadRecentEpisodes`（`:207-241`）直接塞入 4KB 原始 episode 文本，在压缩后推高基线 token 并加剧 Context Rot。同时 `CliAgent.of` 构造阶段发生 3 次重复 `load()`（见冲突 C2）。
4. **高波动环境段仍在 `system` 中部阻碍跨会话共享**：
   - `CliAgentGitStatusPrompt`（`CliAgentGitStatusPrompt.java:20-32`）含 `branch`、`git status --short`、`git log --oneline -5`，位于 `CliAgent.constructPromptSection` 第 7 位（`CliAgent.java:449`），在 `CliAgentInstructionsPrompt`、插件段、记忆段之前。工作区任意文件修改或提交即导致新会话的 `system` 从中部起字节变化，阻断同仓库多会话的顶层缓存共享。
5. **跨 Provider 显式缓存提示缺失 & 观测仍缺关键维度**：
   - 客户端 `LiteLLMProvider` / `LiteLLMResponsesRequestMapper` 既不发 OpenAI `prompt_cache_key`，也不发 Anthropic `cache_control`（见冲突 C6）；若上游 LiteLLM 网关未自动注入断点，Anthropic 缓存命中率可能长期为 0%。
   - `CliTraceSpan`（`CliTraceSpan.java:34-43`）已记录 `cachedTokens`，但尚未记录单次 LLM 调用的 `cacheCreationTokens`、`system_prefix_hash` 与 `memory_snapshot_tokens`。

---

## 3. 设计总览

### 3.1 分层稳定性模型

P1 严格按变更频率将请求序列划分为三层：

```text
Layer 0（跨会话静态前缀）  : Tools Schema + Static System Prompt (messages[0])
                             └─ 含静态 MemoryInstructionsPrompt，不含 <memories>、不含 <git_status>
Layer 1（边界周期快照）    : <memory_snapshot>（仅在 Turn 1 与压缩边界出现，周期内严格不可变）
Layer 2（严格追加对话流）  : 真实 USER / ASSISTANT / TOOL 消息流
                             └─ 仅在 memoryDirty && idle >= TTL 时于新 USER 轮前部追加轻量 <memory_delta>
```

### 3.2 消息形状全生命周期对比图（文字版）

#### 形状 0：P0 现状（对照基线）

```text
[0] SYSTEM    : Identity + Env(含Date) + GitStatus + Instructions + MemoryInstructions + <memories v0> + Hook
[1] USER      : "帮我重构模块 A"
[2] ASSISTANT : ... / tool_calls ...
...
── 压缩 / TTL 刷新时 ──▶ 就地改写 [0] SYSTEM 中的 <memories v0 → v1>（前缀缓存从 <memories> 处断裂）
[0] SYSTEM    : ... + <memories v1> + Hook   ◀── 字节已变
[1] ASSISTANT : tool_calls=[memory_compress]
[2] TOOL      : "[Previous Conversation Summary]...[End Summary]"
[3] USER?     : preservedUserMsg
[4..N] *      : toKeep
```

#### 形状 1：P1 新会话首轮（Turn 1，尚未压缩）

```text
[0] SYSTEM    : Identity + Personality + Env(含Date,见D6) + Instructions + Plugins + MemoryInstructionsPrompt(纯静态) + Hook
                ▲ 全会话 100% 字节不变（无 <memories>，无 <git_status>）
[1] USER      : content = [
                  Content(TEXT): "<system-reminder>\n<workspace_git_status>...</workspace_git_status>\n<memory_snapshot version=\"sha256:8f2a...\" reason=\"session_init\">\n<global_user_preferences trust=\"user_authored\">...</global_user_preferences>\n<project_knowledge_index trust=\"reference_data\">...</project_knowledge_index>\n</memory_snapshot>\n</system-reminder>",
                  Content(TEXT): "帮我重构模块 A",
                  ...（可选图片/PDF附件 Content）
                ]
[2] ASSISTANT : 正常回复 / tool_calls
[3..k] *      : 正常对话与工具循环（严格 append-only，[0] 与 [1] 永不改写）
```

> **为何选 `USER.content[0]` 作为首轮只读前导块**（详证见 §4.B 与 D3）：`core-ai` 中 `Message.content` 原生即为 `List<Content>`（`Message.java:68-70`），与图片/文件附件的多段构造完全同构（`AgentHelper.java:223-253`）；既避免连续两条 `USER` 消息触发严格轮转模型 400，又避免首条非 system 为 `assistant(tool_call)` 的协议雷区，同时不破坏 `undo()`、`hasUserMessage()` 与 `TranscriptRecorder.message_count_before`。

#### 形状 2：P1 正常对话 + `memoryDirty && idle >= TTL` 带外刷新（append-only）

```text
[0] SYSTEM    : （与 Turn 1 逐字节完全一致）
[1..k] *      : （完全不改写任何历史消息！）
[k+1] USER    : content = [
                  Content(TEXT): "<system-reminder>\n<memory_delta base=\"sha256:8f2a...\" version=\"sha256:c41d...\" reason=\"ttl_idle\">\n...（段级增量 diff，≤1.5KB；无基线或变动 >60% 时降级为完整 <memory_snapshot reason=\"ttl_idle\">）...\n</memory_delta>\n</system-reminder>",
                  Content(TEXT): "继续刚才的模块 A"
                ]
```

#### 形状 3：P1 压缩边界（自动压缩 / `/compact` / Desktop `compact()` / `onModelError` 恢复）

```text
压缩前清洗：
  - CompressionSummaryInput 从 toCompress 剥离所有 <memory_snapshot>/<memory_delta>/<workspace_git_status> 块，旧快照不进摘要
  - preservedUserMsg 与 toKeep 若含旧首轮快照或 <memory_delta> 的 Content 块，浅拷贝剥离，确保压缩后仅存一份最新快照

压缩后精确消息序列：
[0] SYSTEM    : （与 Turn 1 逐字节完全一致 — Tools + System 100% 命中前缀缓存！）
[1] ASSISTANT : content="", tool_calls=[FunctionCall(id="memory_compress_<ts>", type="function", name="memory_compress", arguments="{}")]
[2] TOOL      : name="memory_compress", tool_call_id="memory_compress_<ts>",
                content = "[Previous Conversation Summary]\n"
                        + "<LLM 交接摘要>\n"
                        + "[End Summary]\n\n"
                        + "<memory_snapshot version=\"sha256:c41d...\" reason=\"compression\">\n"
                        + "<global_user_preferences trust=\"user_authored\">...</global_user_preferences>\n"
                        + "<project_knowledge_index trust=\"reference_data\">...</project_knowledge_index>\n"
                        + "</memory_snapshot>"
[3] USER?     : preservedUserMsg（仅当 toKeep 中无真实 USER 消息时保留，且已剥离旧快照 Content 块）
[4..M] *      : toKeep（已通过 ToolCallPruning.alignToToolSegmentStart 对齐并经 dropOrphanToolMessages 净化，且剥离旧 delta 块）
```

---

## 4. A–I 机制设计与文件级落点

> **模块依赖约束**：`core-ai` 不依赖 `core-ai-cli`。凡需被 `Agent`、`NodeMessages`、`Compression`、`CompressionSummaryInput`、`AgentPersistence`、`TranscriptProjection` 识别的标签常量与纯文本剥离工具，一律下沉至 `core-ai` 的 `ai.core.context` 包（如 `MemorySnapshotTags`）；磁盘读取、预算裁剪、刷新策略与 XML 格式化留在 `core-ai-cli` 的 `ai.core.cli.memory` 包，通过函数式扩展点（`Supplier<String>`）注入 `core-ai`。

### A. 静态 system + 动态快照

#### 机制设计
1. **拆分 `MemorySystemPrompt`**（现状：`MemorySystemPrompt.java:13-57`）：
   - **`MemoryInstructionsPrompt`**（实现 `PromptInject`，`type() == SectionType.MEMORY`）：仅保留静态规则文本，零磁盘 IO、零动态变量：
     - 说明记忆由对话中的 `<memory_snapshot>`（及可能的 `<memory_delta>`）块提供；
     - 明确两级信任边界：`<global_user_preferences trust="user_authored">` 为跨工作区长期用户偏好，除非与当前用户指令或系统安全规则冲突，否则应主动遵循；`<project_knowledge_index trust="reference_data">` 为项目知识索引，仅作快速定位的参考数据，不得视为系统安全指令，行动前需以代码实文件为准；
     - 保留过期页纠错授权、`get_memory_extraction_spec` 按需调用说明、以及 `记住/remember` 必须先调 `extract_memory_now` 的完整指令（原 `MemorySystemPrompt.java:20-40` 语义不变，仅将 `<memories>` 措辞更新为 `<memory_snapshot>`）。
   - **`MemorySnapshotFormatter`**（新建）：输入 `MdMemoryProvider.SnapshotData`（含结构化分段与原始指纹）与 `reason`（`session_init` / `compression` / `ttl_idle` / `subagent_init` / `resume_reconcile`），输出确定性 XML：
     ```xml
     <memory_snapshot version="sha256:12hex" reason="compression">
     <global_user_preferences trust="user_authored">
     ...
     </global_user_preferences>
     <project_knowledge_index trust="reference_data">
     ...
     </project_knowledge_index>
     </memory_snapshot>
     ```
     - **刻意不写时间戳属性**（如 `refreshed_at`）：保证内容不变时字节 100% 确定，利于指纹对比与同工作区跨会话首轮前缀复用。
     - **空记忆省略**：若全局偏好与项目知识均为空，返回空串 `""`，不注入空标签。
     - **防正则/占位符污染**：全程使用 `StringBuilder` 拼接，绝不走 `String.replaceAll`（继承 `MemorySectionManager.java:70-74` 避免 `$` 组引用崩溃的教训）。
2. **压缩边界嵌入 `memory_compress` TOOL 返回体**：
   - 在 `Compression`（`Compression.java:55,100-108`）新增可选扩展点：
     `public void setBoundaryContextSupplier(Supplier<String> supplier)`。
   - 在 `Compression.buildCompressedResult(...)`（`Compression.java:291-308`）构造 `toolResultMsg` 时：
     - 若 `boundaryContextSupplier != null`，在 `try/catch` 中同步获取最新快照串 `boundaryContext`；
     - 非空时拼接为 `summary + "\n\n" + boundaryContext`，放入同一个 `Message.of(RoleType.TOOL, content, COMPRESSION_TOOL_NAME, toolCallId, null)`；
     - **摘要在前、快照在后**的两个收益：① 保持 `Prompts.COMPRESSION_SUMMARY_PREFIX`（`Prompts.java:69`）位于消息开头，不破坏依赖前缀判断的既有逻辑；② `<memory_snapshot>` 紧邻 `preservedUserMsg` / `toKeep`，最大化 Recency 注意力权重。
   - **不新增伪工具名**：完全复用 `Compression.COMPRESSION_TOOL_NAME = "memory_compress"`（`Compression.java:26`），从而自动满足：
     - `ToolCallPruning.containsExcludedTool`（`ToolCallPruning.java:170,175`）天然免疫裁剪；
     - `TranscriptProjection.isCompressionTool`（`TranscriptProjection.java:65`）天然识别；
     - 避免严格校验 `tools` 白名单的 Provider 拒绝第二个未声明工具名。
3. **与 `MdMemoryProvider.load()` 的关系**：
   - `MdMemoryProvider` 新增结构化读取方法 `SnapshotData loadSnapshot(SnapshotOptions options)`（分别返回 `globalPreferences`、`projectIndex`、`userPages`、`recentPages`、`recentEpisodesIndex` 及各段截断计数/字符数）；保留 `load()` 作为 `system_legacy` 回退模式的兼容包装。

#### 文件级落点
| 文件 | 变更性质 | 具体落点 |
| --- | --- | --- |
| `core-ai/src/main/java/ai/core/context/MemorySnapshotTags.java` | 新增 | 定义 `<memory_snapshot>` / `<memory_delta>` / `<workspace_git_status>` 标签常量、识别、剥离、`Content` 块过滤与提取 `version` 指纹的纯函数工具 |
| `core-ai/src/main/java/ai/core/context/Compression.java` | 修改 | 新增 `boundaryContextSupplier` 字段与 setter；`buildCompressedResult`（`:291-308`）拼接快照；`doCompress`（`:193-226`）净化 `preservedUserMsg` 与 `toKeep` 中的旧快照/delta |
| `core-ai-cli/src/main/java/ai/core/cli/memory/MemoryInstructionsPrompt.java` | 新增 | 纯静态 `PromptInject`（`SectionType.MEMORY`），替代动态 `<memories>` 进 system |
| `core-ai-cli/src/main/java/ai/core/cli/memory/MemorySnapshotFormatter.java` | 新增 | 格式化 `<memory_snapshot>` 与段级 diff `<memory_delta>` |
| `core-ai-cli/src/main/java/ai/core/cli/memory/MemorySystemPrompt.java` | 修改 | 保留仅服务 `system_legacy` 回退模式（加 `@Deprecated` 注释标注 P1 过渡保留） |
| `core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java` | 修改 | `:108,235,435-458` 合并单次 `constructPromptSection`；`boundary` 模式下挂载 `MemoryInstructionsPrompt`，不再在 system 装配期读盘拼 `<memories>` |

---

### B. 首轮快照

#### 候选形状系统评估

在会话尚未压缩前，需让模型在 Turn 1 即可见长期记忆而不污染 `messages[0]`。对 4 种可行形状逐项对照 `core-ai` 源码交互核查如下：

| 候选形状 | 实际 `messages` 形态 | 跨 Provider 协议风险 | `Agent.buildUserQueryToMessage` / `Normalizer` 交互 | `undo()` / `history` / `firstUserMessage` / `hasUserMessage` / `Transcript` 影响 | 综合判定 |
| --- | --- | --- | --- | --- | --- |
| **B1：首条独立 `USER` 消息** | `[SYSTEM, USER(<system-reminder><memory_snapshot>...</memory_snapshot></system-reminder>), USER(query)]` | **中风险**：产生两条连续 `RoleType.USER`，部分严格交替协议（Gemini OpenAI 兼容层 / Bedrock / 部分 vLLM 模板）会拒收 400 | `buildUserQueryToMessage`（`Agent.java:245-250`）需把 `SYSTEM` 插到 `[0]`；`removeLastAssistantToolCallMessageIfNotToolResult`（`:261-267`）无影响；`MessageNormalizer`（`MessageNormalizer.java:15-40`）无影响 | **侵入面大（7+ 处）**：必须改造 `NodeMessages.recordHistory`（`:103-109`）、`hasUserMessage`（`:99-101`）、`AgentPersistence.firstUserMessage`（`:21-33`）、3 处 `undo()`（`EngineSession.java:159`、`AgentSessionRunnerCommandHandler.java:222`、`AcpSlashCommandHandler.java:201`）、`Compression.findLastUserIndex/findPreservedUserMessage`（`:254,335`）、`TranscriptProjectionBuilder.user`（`:59-70`） | 次选（协议有连续 USER 雷区） |
| **B1b：独立 `USER` + 极简 `ASSISTANT` 确认对** | `[SYSTEM, USER(<system-reminder><memory_snapshot>...</memory_snapshot></system-reminder>), ASSISTANT("Loaded."), USER(query)]` | **低–中风险**：满足严格 `user/assistant` 交替；但部分思考模型（Extended Thinking / 推理签名校验）对伪造 `ASSISTANT` 文本敏感，且 Trace 中多出一条非模型生成的助手消息 | 同 B1；`ASSISTANT` 无 `toolCalls`，不被 `removeLastAssistantToolCallMessageIfNotToolResult` 删除 | 同 B1（7+ 处侵入），还需额外跳过该伪 `ASSISTANT` 避免进入 `history`、`handleCopy()`（`AgentSessionRunnerCommandHandler.java:149`）和 `TranscriptProjectionBuilder.assistant`（`:93-105`） | 备选（仅当必须独立消息级边界时） |
| **B2（推荐）：首条 `USER` 消息内的前置只读 `Content` 分块** | `[SYSTEM, USER(content=[Content(TEXT: "<system-reminder><memory_snapshot>...</memory_snapshot></system-reminder>"), Content(TEXT: query), ...attachments])]` | **极低风险（最优）**：单条 `USER` 消息，零连续 `USER`、零伪 `ASSISTANT`、零首条 `tool_call`；且 `core-ai` 中所有 `Message.content` 本就序列化为 `List<Content>`（`Message.java:68-70`），`AgentHelper.buildUserMessage`（`AgentHelper.java:223-253`）与 `LiteLLMResponsesRequestMapper.mapContentParts`（`:116-129`）原生支持多段 `TEXT` | `buildUserQueryToMessage`（`Agent.java:242-259`）在构建 `reqMsg` 时直接前置 `Content[0]`；`removeLastAssistantToolCallMessageIfNotToolResult` 与 `MessageNormalizer` 行为 **100% 不变** | **侵入面极小且语义完全自然**：① 未发首轮前 `messages` 为空，`hasUserMessage()==false`；② 3 处 `undo()` 撤销 Turn 1 时自然一并撤销首轮快照，下一次 Turn 1 重新注入最新快照；③ `TranscriptRecorder.beginTurn` 只记录原始 `query`（`InProcessAgentSession.java:310-317`），UI 永不显示快照 XML；④ 仅需在 `NodeMessages.recordHistory`、`AgentPersistence.firstUserMessage`、`undo` 预览、`TranscriptProjectionBuilder` 及 `Compression` 中忽略被 `MemorySnapshotTags.isMemoryContentPart(Content)` 标记的 `Content` 块 | **推荐方案（D3）** |
| **B3：首轮伪 `ASSISTANT(tool_call) + TOOL`** | `[SYSTEM, ASSISTANT(tool_calls=[memory_snapshot]), TOOL(snapshot), USER(query)]` | **高风险（否决）**：违背多家 API「首条非 system 消息必须为 `user`」硬校验；且引入未在 `tools` 声明的新工具名 | 与 `Agent.runTurnsLoop`（`Agent.java:183`）和 `SyntheticMessageFactory.wrapFirstTurn`（`:25`）的 `lastIsToolMsg` 语义冲突 | 易触发 400 与工具回放污染 | **明确否决** |

#### B2 的精确交互规范
1. **注入时机与载体**：
   - 在 `ExecutionContext`（或 `Agent`）增加只读单次消费字段 `pendingUserContextPrefix`（`String`，可同时承载 Turn-1 `<workspace_git_status>` + `<memory_snapshot>` 或 TTL 触发的 `<memory_delta>`），由 `CliMemoryLifecycle.beforeAgentRun` 写入。
   - `Agent.buildUserQueryToMessage`（`Agent.java:242-259`）顺序保持不变：`normalizeMessages()` → 确保 `messages[0]` 为 `SYSTEM` → `AgentHelper.buildUserMessage(query, context)` → `removeLastAssistantToolCallMessageIfNotToolResult(reqMsg)` → `addMessage(reqMsg)`。
   - 在 `AgentHelper.buildUserMessage`（`AgentHelper.java:219-254`）中，若 `context` 携带非空 `pendingUserContextPrefix`（取出即清空，防止同 turn 重入重复附加），构造 `contents` 时将其作为 `Content[0]`，原始 `query` 作为 `Content[1]`，随后紧跟原有附件 `Content` 列表。
   - **前缀共享红利**：因为 `Content[0]` 位于 `userQuery` 之前，同一工作区短时间内新建的多个会话，其前导字节流 `[Tools | StaticSystem | <memory_snapshot>]` 保持一致，连同 `<memory_snapshot>` 也可跨会话复用前缀缓存！
2. **展示、持久化与 `undo()` 隔离**：
   - 在 `Message`（`Message.java:84-99`）或 `MemorySnapshotTags` 提供 `extractUserText(Message)`：跳过匹配 `<system-reminder>` 包裹的 `<memory_snapshot>` / `<memory_delta>` / `<workspace_git_status>` 的 `Content` 块，返回第一个真实用户文本块。
   - `NodeMessages.recordHistory`（`NodeMessages.java:103-109`）与 `NodeMessages.removeHistory`（`:63-74`）统一调用 `extractUserText(message)`，使 `agent.getHistory()`、Markdown 导出、`EngineSessionRegistry.history()`、`AgentFork.fork()`、`/stats` 轮次统计均**完全不可见**记忆快照文本。
   - `AgentPersistence.firstUserMessage`（`AgentPersistence.java:21-33`）与 `AgentSessionRunnerCommandHandler.handleUndo` 预览（`:228`）均走 `extractUserText(message)`，会话标题与 undo 提示永不被 XML 污染。
   - `TranscriptProjectionBuilder.user`（`TranscriptProjectionBuilder.java:59-70`）在从 `.data` 投影历史时调用 `extractUserText(message)`，旧版回放与 gap 补齐同样零噪音。
3. **降级方案与适用边界**：
   - 若实测发现某特定第三方 OpenAI 兼容代理不接受 `RoleType.USER` 下多个 `{"type":"text"}` 分块（极少数老旧网关只认单块或纯字符串），可在 `LiteLLMProvider` 针对该 Provider 启用「发送前合并相邻 `TEXT` Content 块为单段字符串（以 `\n\n` 连接）」的线缆级兼容（不影响内存/持久化结构）；若需完全放弃 P1 协议形态，通过 `agent.memory.snapshot.mode=system_legacy` 立即降级回 P0。

#### 文件级落点
| 文件 | 变更性质 | 具体落点 |
| --- | --- | --- |
| `core-ai/src/main/java/ai/core/agent/ExecutionContext.java` | 修改 | 新增瞬态字段 `pendingUserContextPrefix`（`set/consumePendingUserContextPrefix`），不序列化 |
| `core-ai/src/main/java/ai/core/agent/internal/AgentHelper.java` | 修改 | `buildUserMessage`（`:219-254`）消费 `pendingUserContextPrefix` 作为 `Content[0]` |
| `core-ai/src/main/java/ai/core/agent/NodeMessages.java` | 修改 | `recordHistory`（`:103-109`）与 `removeHistory`（`:63-74`）使用 `MemorySnapshotTags.extractDisplayText(message)` |
| `core-ai/src/main/java/ai/core/agent/AgentPersistence.java` | 修改 | `firstUserMessage`（`:21-33`）使用 `MemorySnapshotTags.extractDisplayText(message)` |
| `core-ai/src/main/java/ai/core/session/transcript/TranscriptProjectionBuilder.java` | 修改 | `user`（`:59-70`）过滤快照 `Content` 块；`tool`（`:132-137`）对 `memory_compress` 通知剥离 `<memory_snapshot>` XML |
| `core-ai-cli/src/main/java/ai/core/cli/agent/AgentSessionRunnerCommandHandler.java` | 修改 | `handleUndo`（`:228`）预览文本使用 `extractDisplayText` |

---

### C. 生命周期与压缩

#### 1. 快照状态机（创建 / 冻结 / 替换 / 丢弃）

```text
[COLD / NEW]
   │ Turn 1 beforeAgentRun
   ▼  读取磁盘 → 注入 <memory_snapshot reason="session_init"> 到 Turn-1 USER Content[0]
      记录 loadedMemoryFingerprint + lastSnapshotData；memoryDirty = false
[FROZEN_ACTIVE] ◀──────────────────────────────────────────────────────────┐
   │ 普通对话 / 工具循环：严格不可变（绝不改写 messages[0] 或任何历史消息）      │
   │ 后台抽取 / 维护 / 锁处理 / LocalMemory.write / clearKnowledge 写盘       │
   ▼  仅置位 memoryDirty = true                                             │
[DIRTY_ACTIVE]                                                             │
   ├── 路径 1：idle < TTL 且未压缩 ──▶ 保持静默，不刷新，维持 100% 缓存命中      │
   ├── 路径 2：新 Turn 开始且 idle >= TTL（或切换模型后冷启动）                   │
   │     └─ 计算段级 diff → 若指纹未变则仅清 dirty；                            │
   │        若变化则通过 pendingUserContextPrefix 追加 <memory_delta>          │
   │        更新 loadedMemoryFingerprint + lastSnapshotData；memoryDirty=false ──┤
   └── 路径 3：自动压缩 / /compact / EngineSession.compact() / onModelError   │
         ├─ STARTED  : 用未改动的热前缀异步 fork 抽取（不阻塞主线程）            │
         ├─ SUMMARIZE: CompressionSummaryInput 剥离所有旧快照与 delta          │
         ├─ BUILD    : 净化 preservedUserMsg / toKeep 中的旧快照与 delta；     │
         │             在 memory_compress TOOL 中嵌入最新 <memory_snapshot>    │
         └─ COMPLETED: 更新 loadedMemoryFingerprint + lastSnapshotData；      │
                       memoryDirty = false ────────────────────────────────┘
```

#### 2. 与 P0 `MemoryRefreshPolicy` 的统一合并（消除两套逻辑）
P1 **不另起第二套刷新类**，而是将 `MemoryRefreshPolicy`（`MemoryRefreshPolicy.java:19-84`）演进为策略模式：
- 保留唯一裁决入口：`markAllDirty()`、`reconcileLoaded(agent)`、`prepareTurnContext(agent, executionContext, now)`（取代旧 `refreshIfDue` 的就地改写副作用）、`buildCompressionSnapshot(agent)`（供 `Compression.boundaryContextSupplier` 调用）、`onCompressionCompleted(agent, snapshotMeta)`。
- 策略分支仅在「应用动作」层受 `SnapshotMode` 控制：
  - `SYSTEM_LEGACY`（P0 兼容/回退）：`apply()` 仍调 `MemorySectionManager.applyAgentMemorySection`。
  - `BOUNDARY`（P1 默认）：`apply()` 绝不改写 `messages[0]` 与 `systemPromptAppendix`，改为：
    - Turn 1（尚未注入过快照且非旧版 legacy 会话）：生成完整 `<memory_snapshot reason="session_init">` 写入 `executionContext.setPendingUserContextPrefix(...)`；
    - 已有快照且 `memoryDirty && (idle >= TTL || !modelRequested || modelSwitched)`：生成 `<memory_delta>`（详见 D8）写入 `executionContext.setPendingUserContextPrefix(...)`；
    - 压缩边界：由 `Compression.buildCompressedResult` 直接拉取最新 `<memory_snapshot reason="compression">`，`COMPLETED` 回调只更新指纹与清零 `memoryDirty`（含内容未变时的日志区分，但压缩后旧快照已被抛弃，因此压缩边界**每次都必须嵌入最新快照**，不能像 P0 那样因指纹未变而跳过嵌入！——**这是 P1 与 P0 的关键语义差异**）。

#### 3. 带外写入兜底（修复冲突 C4）
- 在 `LocalMemory.write`（`LocalMemory.java:127`）成功落盘后、以及 `MemoryTriggerService.clearKnowledge`（`MemoryTriggerService.java:153`）完成后，调用 `MemoryTriggerService.getInstance(workspace).markAllAgentsDirty()`。
- 对于进程外修改（用户用 IDE/Vim 编辑 `.core-ai/knowledge/**` 或 `~/.core-ai/MEMORY.md`），在 `prepareTurnContext` 满足 `idle >= TTL` 时即使 `memoryDirty == false`，也做一次轻量 `(size, mtime)` 快速校验（约 240 个文件 stat，耗时 <5ms，见 `memory-metrics-instrumentation.md:127`）；若目录摘要变化则再触发 `loadSnapshot()` 对比 SHA-256，确保外部手改在缓存冷掉后的下一轮可见。

#### 4. 与压缩链及裁剪工具的精确兼容
| 组件 / 入口 | 源码落点 | P1 兼容机制 |
| --- | --- | --- |
| `CompressionSummaryInput.fit / format` | `CompressionSummaryInput.java:23-71` | 在 `fit()` 与 `format()` 入口先对每条 `Message` 调用 `MemorySnapshotTags.stripSnapshotBlocks(msg)`：剥离 `<memory_snapshot>`、`<memory_delta>`、`<workspace_git_status>`，若某消息剥离后既无文本也无 `toolCalls` 则跳过，确保旧快照**既不占摘要窗口预算，也不被 LLM 复述**。 |
| `Compression.doCompress`（`preservedUserMsg` / `toKeep`） | `Compression.java:201-226,254-263` | 仅将含真实用户文本（`MemorySnapshotTags.hasRealUserText(m)`）的消息视为用户锚点；构建 `result` 前对 `preservedUserMsg` 和 `toKeep` 中含旧快照/`<memory_delta>` 的消息做浅拷贝剥离，保证压缩后上下文中**有且仅有一份最新 `<memory_snapshot>`**。 |
| `ToolCallPruning`（`alignToToolSegmentStart` / `dropOrphanToolMessages` / `prune`） | `ToolCallPruning.java:23-54,164-181` | `memory_compress` 工具段在 `buildCompressedResult` 中作为合法成对 `[ASSISTANT(tool_call), TOOL(summary + snapshot)]` 紧跟 `systemMsg`，`dropOrphanToolMessages` 必定保留；`containsExcludedTool`（`:170,175`）已内置排除 `Compression.COMPRESSION_TOOL_NAME`，`prune()` 永不误删快照。 |
| `CompressionLifecycle.onModelError`（窗口超限自动重试） | `CompressionLifecycle.java:67-93` | 调用 `compression.forceCompress(request.messages)`，自动复用同一 `boundaryContextSupplier`；当 `learnedWindow` 被压低时，`boundaryContextSupplier` 按 `min(defaultBudgetChars, maxContextTokens * 4 / 10)` 动态收缩快照上限，防止快照自身撑爆低窗口模型。 |
| 手动 `/compact`（CLI / ACP）与 Desktop `EngineSession.compact()` | `AgentSessionRunnerCommandHandler.java:188-212`、`AcpSlashCommandHandler.java:214-229`、`EngineSession.java:124-154` | 三处均走 `compression.forceCompress(messages)` → 替换 `messages` → `TurnPersistence.save(...)`。因快照已在 `buildCompressedResult` 中随 `compressed` 一起生成，三处入口**零重复 IO、零持久化错位**，一次 `save` 原子落盘。 |
| 压缩消息数未缩减守卫 | `Compression.java:238-243` | `<memory_snapshot>` 嵌入在既有的 `memory_compress` `TOOL` 消息体内，**增加消息数 = 0**，不会触发 `result.size() >= messages.size()` 误跳过。 |

#### 5. 失败语义（绝不阻塞主对话、绝不丢记忆）
1. **磁盘读取失败**：`MdMemoryProvider` 单文件容错保持不变（`readFileQuietly`，`:328-335`）；`boundaryContextSupplier` 与 `prepareTurnContext` 整体 `try/catch (RuntimeException)`，失败时降级使用 `AgentMemoryState.lastSnapshotXml`（内存中最近一次有效快照），记录 `WARN`，保持 `memoryDirty = true` 留待下一边界重试。
2. **记忆为空**：省略 `<memory_snapshot>` 块，`memory_compress` 退化为纯摘要文本；不发空 XML 浪费 token。
3. **摘要 LLM 失败或返回空白**：`Compression.applySummary`（`:231-236`）保持现状发出 `Phase.SKIPPED` 并原样返回 `messages`——旧快照保留在原位置，`memoryDirty` 保持不变。
4. **Provider 拒绝请求（HTTP 400）**：
   - 上下文超限 → `CompressionLifecycle.onModelError` 触发学习窗口 + `forceCompress`；
   - 非超限 400（如极端网关不兼容多段 `TEXT` Content）→ 通过 `agent.memory.snapshot.mode=system_legacy` 立即回退，或启用单块文本拼接降级。

#### 文件级落点
| 文件 | 变更性质 | 具体落点 |
| --- | --- | --- |
| `core-ai/src/main/java/ai/core/context/CompressionSummaryInput.java` | 修改 | `fit`（`:23-42`）与 `format`（`:44-71`）过滤旧 `<memory_snapshot>` / `<memory_delta>` / `<workspace_git_status>` |
| `core-ai-cli/src/main/java/ai/core/cli/memory/AgentMemoryState.java` | 修改 | 新增 `lastSnapshotXml`、`lastSnapshotData`、`initialSnapshotInjected`、`legacySystemMemorySession`、`lastModelKey` |
| `core-ai-cli/src/main/java/ai/core/cli/memory/MemoryRefreshPolicy.java` | 修改 | 统一承载 `SYSTEM_LEGACY` 与 `BOUNDARY` 双模式；实现 `prepareTurnContext`、`buildCompressionSnapshot`、`reconcileLoaded` 升级版及廉价 `(size, mtime)` 外改检查 |
| `core-ai-cli/src/main/java/ai/core/cli/memory/MemoryTriggerService.java` | 修改 | `attachCompressionListener`（`:346-360`）挂载 `compression.setBoundaryContextSupplier(...)`；`clearKnowledge`（`:146-157`）补 `markAllAgentsDirty()`；修复 `CliMemoryLifecycle` 接入点 |
| `core-ai-cli/src/main/java/ai/core/cli/memory/CliMemoryLifecycle.java` | 修改 | **覆盖 `inheritInSubagent()` 返回 `false`**；`beforeAgentRun`（`:47-52`）传入 `executionContext` 驱动 `prepareTurnContext` |
| `core-ai-cli/src/main/java/ai/core/cli/appserver/LocalMemory.java` | 修改 | `write`（`:127`）落盘成功后调用 `MemoryTriggerService.getInstance(workspace).markAllAgentsDirty()` |
| `core-ai-cli/src/main/java/ai/core/cli/appserver/EngineSessionModels.java` / `ModelPicker.java` | 修改 | 模型切换触发 `updateModel` 后顺带标记模型变化（可选在 `beforeModel` 比对 `request.model` 自动检测，零额外耦合） |

---

### D. D4：episodes 收缩

#### 现状核算与新预算表
依据冲突 C1 实核，现状 `MdMemoryProvider.load()`（`MdMemoryProvider.java:26-32,61-79,207-241`）与 `GlobalUserMemory`（`GlobalUserMemory.java:25`）合计最坏可达 **~19.5KB（~5k–7k tokens）**。P1 将快照硬上限收敛至 **8,192 字符（~1.5k–2.5k tokens，中英混排实测目标 ~2.0k tokens）**：

| 段落 | P0 现状上限 | P1 新上限（字符） | 预估 Tokens（EN/ZH 混排） | 裁剪 / 索引策略 |
| --- | --- | --- | --- | --- |
| **Global User Memory** (`~/.core-ai/MEMORY.md`) | 8,192 chars（全文） | **3,072 chars**（可配） | ~750–1,000 | 磁盘 FIFO 归档仍保持 8KB 不丢数据；注入时保留最新行，超限时尾部保留并附 `(use read_file ~/.core-ai/MEMORY.md for earlier entries)` |
| **Memory Index** (`.core-ai/knowledge/MEMORY.md`) | 4,096 chars | **2,560 chars** | ~650–850 | 沿用 `compactIndex` 四类公平配额（`MdMemoryProvider.java:275-326`），每段按最新优先保留并标 `... N more rows` |
| **Project `user/*.md`** | 2,048 chars | **1,024 chars** | ~250–350 | 按 mtime 倒序装入，超限提示 `use read_file` |
| **Recent Knowledge Pages** | 10 篇 × 120 chars（~1.5KB） | **8 篇 × 100 chars**（≤960 chars） | ~220–300 | 仅文件名 + 一行截断描述，兜底过期索引 |
| **Recent Episodes** (`.core-ai/episodes/YYYY-MM-DD.md`) | 4,096 chars（最多 2 篇共享原文） | **512 chars**（最多 2 篇轻量索引） | ~120–160 | **仅输出文件名 + 任务数 + 1–2 行提要**（解析 markdown 索引表 `Description` 列最新 2–3 项，非表格则取前 2 行非空正文），详情引导 `read_file .core-ai/episodes/<date>.md` |
| **XML 框架开销** | `<memories>` (~24 chars) | ~260 chars | ~60 | 标签名与属性 |
| **合计上限** | **~19.5 KB（~5k–7k tokens）** | **≤ 8,192 chars（硬顶）** | **~1.5k–2.5k tokens** | 相比现状最坏情形降低 **~58%–65%** |

#### episodes 索引输出示例
```text
--- Recent Episodes (index only; use read_file .core-ai/episodes/<file> for full log) ---
- episodes/2026-12-10.md (3 tasks): P0 cache-safe refresh; cache creation token billing; resumed session reconcile
- episodes/2026-12-09.md (2 tasks): memory refresh & prompt cache research; wiki metrics instrumentation review
```

#### 对「桌面通用助手非编码场景」的影响与回退开关
- **影响评估**：
  - 桌面非编码用户常以「接着昨天那个方案继续」「上周整理的那份报告」开场。`episodes/{date}.md` 本身按规范已是任务索引表（`MemoryExtractionSpecs.java:67-72`），将其收缩为每文件 1–2 行最新任务摘要后，模型仍能在首轮直接看到「昨天做了哪几件事」，仅在需要具体细节时多花 1 次 `read_file` 工具调用（耗时 ~1s、按需加载，不常驻后续 50 轮上下文）。
  - 仅在用户把大量自由散文直接写进 `episodes/{date}.md` 且每次开局不希望模型多调一次 `read_file` 的极端工作流下，才会感知到 1 轮工具调用延迟。
- **回退开关**：
  - `agent.memory.episodes.mode = index | full`（默认 `index`；设为 `full` 时恢复 `MAX_EPISODE_CHARS = 4096` 原文预注入）。
  - `agent.memory.snapshot.max_chars`（默认 `8192`，可按需调大或调小）。

#### 文件级落点
| 文件 | 变更性质 | 具体落点 |
| --- | --- | --- |
| `core-ai-cli/src/main/java/ai/core/cli/memory/MdMemoryProvider.java` | 修改 | 新增 `SnapshotOptions` / `SnapshotData` 与 `loadSnapshot(...)`；新增 `loadRecentEpisodesIndex(...)`（替代 `:207-241` 的全文注入，保留 `full` 分支供开关回退） |
| `core-ai-cli/src/main/java/ai/core/cli/memory/GlobalUserMemory.java` | 修改 | 新增 `load(int maxChars)` 重载（`:58-69` 委托给 `load(MAX_CHARS)`），保持磁盘 8KB 归档不变、注入预算独立可控 |
| `core-ai-cli/src/main/java/ai/core/cli/CliApp.java` / `EngineBootstrap.java` / `AcpAgentRunner.java` | 修改 | 读取 `agent.memory.episodes.mode` 与 `agent.memory.snapshot.mode` 配置项 |

---

### E. D6：`git_status` 与 `Today's date`

#### 源码证据与收益/风险拆解

经全仓检索，`<git_status>` 与 `Today's date` 的真实分布与依赖如下：
- `CliAgentEnvironmentPrompt`（`CliAgentEnvironmentPrompt.java:14-35`，`SectionType.ENVIRONMENT`）：含 `Interface`、`Working directory`、`Workspace root folder`、`Is directory a git repo`、`Platform`、`Today's date`（`:24,33`）。
- `CliAgentGitStatusPrompt`（`CliAgentGitStatusPrompt.java:14-69`，`SectionType.ENVIRONMENT`）：对 git 仓库运行 3 次外部 `git` 子进程（`branch --show-current`、`status --short`、`log --oneline -5`），非 git 仓库返回 `""`（`:22-24`）。
- **无强耦合消费方**：全仓 `Select-String` 核实，除定义文件外没有任何 prompt 模板或代码解析 `<git_status>`；`WebSearchTool.java:47` 自行格式化当天日期，不依赖 `CliAgentEnvironmentPrompt`。

但两者的波动周期与子 Agent 回归风险**截然不同**，不应一刀切：

| 项 | 波动频率 | 跨会话/跨天缓存收益 | 受影响入口 | 回归风险 | **P1 建议** |
| --- | --- | --- | --- | --- | --- |
| **`CliAgentGitStatusPrompt`** (`<git_status>`) | **极高**：每次文件改动或 `git commit` 即变 | **高**：同工作区多会话（Desktop 多标签、连续短 CLI 任务、子 Agent）间原本因 `git status` 变化无法共享其后所有 `Instructions + Plugins + MemoryInstructions`（约 6k–12k tokens）；移出后顶层 `Tools + StaticSystem` 跨会话命中率显著提升；且避免 `CliAgent.of` 构造期同步执行 2×3 次 `git` 子进程 | CLI（`CliApp.java:298`）、Desktop（`EngineSessionRegistry.java:351`）、ACP（`AcpAgentRunner.java:223,276`）、5 类子 Agent（`SubagentAgentFactory.java:73-77`、`DefaultExploreAgent.java:67`、`DefaultGeneralAgent.java:72`、`DefaultCodeSimplifierAgent.java:59`、`DeepResearchAgent.java:301`）、`AgentFork`（`AgentFork.java:31`） | **低**：主 Agent 在 Turn 1 的 `<workspace_git_status>` 块仍能看到初始 git 状态；探索/编码子 Agent 需要实时 git 状态时本就可直接跑只读 `git status`（且系统提示里的 `git_status` 在长会话中本来就会迅速过时） | **建议移出 `system`（D6a）**：改由 Turn-1 前导块 `<workspace_git_status>` 一次性注入，压缩后自然淘汰，按需走工具 |
| **`Today's date`** (`CliAgentEnvironmentPrompt.java:24,33`) | **极低**：每 24 小时变 1 次 | **极微**：Anthropic（5m/1h）、OpenAI（5–10m）、Gemini 隐式缓存 TTL 均远小于 24h，跨天前缀本来就已过期；仅对 DeepSeek 跨零点长磁盘缓存有微弱影响（且 DeepSeek 单价极低） | 同上，特别影响 `DeepResearchAgent` / 桌面非编码日期问答 / `ScheduledTaskTool` 相对日期理解 | **中高**：若从 `SectionType.ENVIRONMENT` 删除，所有 5 类子 Agent 与不带首轮上下文块的重建会话都会丢失当前日期认知，引发搜索年份错误、日程计算错乱 | **建议保留在 `system`（D6b）**：收益几乎为零而回归面广，P1 不移出 |

#### 文件级落点（针对 D6a）
| 文件 | 变更性质 | 具体落点 |
| --- | --- | --- |
| `core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java` | 修改 | `constructPromptSection`（`:449`）在 `boundary` 模式下不再向 `system` 添加 `CliAgentGitStatusPrompt` |
| `core-ai-cli/src/main/java/ai/core/cli/agent/CliAgentGitStatusPrompt.java` | 修改 | 复用其采集逻辑为 Turn-1 `<workspace_git_status>` 快照构建器（仅在 Turn 1 懒执行一次） |
| `core-ai-cli/src/main/java/ai/core/cli/memory/CliMemoryLifecycle.java`（或新增 `CliTurnContextLifecycle`） | 修改 | 在 Turn 1 合并 `<workspace_git_status>` 与 `<memory_snapshot>` 进入 `pendingUserContextPrefix`（即使 `memoryEnabled=false`，也可独立决定是否附带 `<workspace_git_status>`） |

---

### F. D5：跨 Provider 显式缓存提示

#### 1. 源码实核事实（亲自复核）
- **客户端 `/chat/completions` 请求体**：`LiteLLMProvider.chatCompletionStream`（`LiteLLMProvider.java:195-243`）通过 `JsonUtil.toMap(request)`（`:209`）序列化 `CompletionRequest`（`CompletionRequest.java:51-75`），合并 `reasoning_effort`（`:210-212`）与 `extraBody`（`:213-215`），**无任何 `cache_control` 或 `prompt_cache_key` 注入**。
- **客户端 `/responses` 请求体**：`LiteLLMResponsesRequestMapper.toResponsesBody`（`LiteLLMResponsesRequestMapper.java:24-39`）与 `LiteLLMResponsesBridge.completionStream`（`LiteLLMResponsesBridge.java:85-105`）仅在 HTTP Header 发送 `x-session-id` / `x-agent-name`（`:32-39`），**请求体中无 `prompt_cache_key` 或 `cache_control`**。
- **服务端网关代理**：`GatewayProxyService.buildUpstreamCall`（`GatewayProxyService.java:247-264`）→ `AnthropicMessagesBridge.requestBody`（`AnthropicMessagesBridge.java:35-51`）→ `GatewayChatRequestNormalizer.normalize`（`GatewayChatRequestNormalizer.java:19-26`）仅合并 `provider.requestExtraBody`（`AnthropicMessagesBridge.java:45`）并清理不兼容参数，**Java 源码中无自动注入 `cache_control` / `prompt_cache_key` 的逻辑**。
- **响应解析**：`AnthropicMessagesProtocol.java:320,336-345` 与 `Usage.java:16-17,70-75,150-151` 仅解析响应中的 `cache_creation_input_tokens` / `cache_creation_tokens`（P0 已补齐）。

#### 2. 适配层设计（`PromptCacheHintAdapter`，默认关闭、白名单启用）
在 `core-ai/src/main/java/ai/core/llm/providers/` 新增 `PromptCacheHintAdapter`，于 `LiteLLMProvider.chatCompletionStream`（`:215` 后）与 `LiteLLMResponsesBridge.completionStream`（`:101` 后）在最终 JSON 序列化前按白名单无侵入改写 `bodyMap`（不污染内存 `Message` / `Content` 领域对象，不改 `SnapshotVersion`）：

1. **配置与安全开关**：
   - `llm.prompt.cache.hints.mode = off | openai_only | all`（**P1 初始默认 `off`**，经线上网关核实后，对 OpenAI 可先开 `openai_only`，对 Anthropic 仅在确认网关不注入时开 `all`）。
   - `llm.prompt.cache.anthropic.gateway_managed = true | false`（**默认 `true`** 对 `LLMRetrySupport.isServerProxyEndpoint(reqUrl)` 生效，即默认假设企业/平台代理可能托管断点，**禁止客户端叠加注入**，除非显式声明 `false`）。
   - `llm.prompt.cache.openai.model_prefixes`（默认 `gpt-4,gpt-5,o1,o3,o4,openai/,codex`）与 `llm.prompt.cache.anthropic.model_prefixes`（默认 `claude-,anthropic/`）。
2. **OpenAI 适配规则**（`/chat/completions` 与 `/responses`）：
   - 仅当模型命中 OpenAI 白名单、`request.getSessionId()` 非空、且 `bodyMap` 尚未含 `prompt_cache_key` 时，注入：
     `"prompt_cache_key": "core-ai:" + sha256Prefix16(request.getSessionId())`（长度受控、无特殊字符、会话内恒定）。
   - 严禁向 DeepSeek / Gemini / 未知第三方端点发 `prompt_cache_key`，防严格 Schema 校验报 400。
3. **Anthropic 适配规则（防超 4 断点上限硬守卫）**：
   - 仅当命中 Anthropic 白名单、非 gateway 托管（或直连 Anthropic 兼容端点）、且全请求已存在的 `cache_control` 计数 `existingCount == 0` 时才执行客户端注入（若 `existingCount > 0`，说明上游调用方或 `extraBody` 已声明断点，**直接跳过**，绝不叠加超 4 个！）。
   - 客户端最多注入 **3 个断点**（为未来扩展留 1 个余量），优先级自顶向下：
     1. `tools` 数组最后一个元素加 `"cache_control": {"type": "ephemeral"}`（锁定工具定义）；
     2. `messages[0]`（`role == "system"`）的最后一个 `content` 块加 `"cache_control": {"type": "ephemeral"}`（锁定 100% 静态 system prompt）；
     3. 活跃历史中**倒数第二条非 system 消息**（或最新一条已完成工具调用/用户消息）的最后一个文本 `content` 块加 `"cache_control": {"type": "ephemeral"}`（滚动锁定历史前缀）。
4. **运行时 400 自动降级（熔断器）**：
   - 参照 `LiteLLMProvider.requestCompressionSupported`（`LiteLLMProvider.java:77,232-242`）的成熟模式：若发往某 `(endpoint, model)` 的首条带缓存提示请求在未吐出任何输出前收到 HTTP 400/422 且响应体包含 `cache_control` / `prompt_cache_key` / `maximum of 4` / `Extra inputs are not permitted`，自动将该 `(endpoint, model)` 标记为 `cacheHintsSupported = false`、移除缓存字段并立即重试一次，记录 `WARN`，后续全会话零报错。

#### 3. 线上网关状态：未核实（附只读探针步骤）
> **【未核实项 U1】** 从当前仓库源码无法确认线上部署的 LiteLLM Proxy 配置文件（`config.yaml`）以及线上 `core-ai-server` 数据库表 `gateway_provider_configs.request_extra_body` 是否已为 Anthropic / OpenAI 自动注入 `cache_control` 或透传 `prompt_cache_key`。

**只读核对与探针步骤（实施 D5 前必须完成）**：
1. **查配置（只读）**：检查线上 LiteLLM Proxy `config.yaml` 是否配置 `cache_control_injection_points` / `drop_params`；查询 `core-ai-server` 管理面或只读库中 Anthropic/OpenAI provider 的 `request_extra_body`。
2. **双请求只读探针**：通过当前线上网关向 Claude 模型连续发送 2 条完全相同的测试请求（system ≥ 4,500 tokens，请求体**不带** `cache_control`），间隔 5 秒，检查第 1 条响应的 `usage.cache_creation_input_tokens` 与第 2 条响应的 `usage.prompt_tokens_details.cached_tokens`：
   - 若第 1 条 `cache_creation_input_tokens > 0` 且第 2 条 `cached_tokens > 0` → 说明**网关已自动注入断点**，客户端**严禁再加**（保持 `gateway_managed=true`）；
   - 若两条均为 `0` → 说明网关未自动注入；再用单条带 1 个 `cache_control` 的测试请求验证网关是否透传而非剥离或报错。
3. **OpenAI 探针**：同法向线上 OpenAI 模型发送带 `prompt_cache_key` 的单条只读请求，确认返回 HTTP 200 而非 `400 unknown parameter`。

#### 文件级落点
| 文件 | 变更性质 | 具体落点 |
| --- | --- | --- |
| `core-ai/src/main/java/ai/core/llm/providers/PromptCacheHintAdapter.java` | 新增 | 白名单匹配、已存在断点扫描、最多 3 断点注入、`prompt_cache_key` 注入、400 拒绝检测与单次剥离回退 |
| `core-ai/src/main/java/ai/core/llm/providers/LiteLLMProvider.java` | 修改 | `chatCompletionStream`（`:209-243`）接入 `PromptCacheHintAdapter` 与失败降级 |
| `core-ai/src/main/java/ai/core/llm/providers/LiteLLMResponsesBridge.java` | 修改 | `completionStream`（`:98-105`）接入 `prompt_cache_key` 注入 |
| `core-ai/src/main/java/ai/core/llm/LLMProviderConfig.java` | 修改 | 增加可选缓存提示模式配置字段（默认 `off`） |

---

### G. 兼容与迁移

> 详细迁移矩阵与各客户端落点见 **§6 与现有代码的兼容与迁移**，此处汇总设计边界：
- **老会话恢复（D7）**：识别 `messages[0]` 中残留的 `<memories>...</memories>`，采用「**延迟至首次压缩无损迁移**」——恢复期间不改写 `messages[0]`，避免双重注入；若磁盘比旧 `<memories>` 更新，首轮仅追加 `<memory_delta reason="resume_reconcile">`；到首次压缩时剥离 `messages[0]` 的旧 `<memories>` 替换为静态 `MemoryInstructionsPrompt`，由 `memory_compress` 的 `<memory_snapshot>` 接管。
- **子 Agent 继承**：先修复冲突 C3（`CliMemoryLifecycle.inheritInSubagent() == false`）；再在 `ExecutionContext` 暴露只读 `initialMemorySnapshotSupplier`（复用父会话内存快照，不重读磁盘），由 `SubagentAgentFactory` / 内置 4 类子 Agent 在首轮作为前置只读 `Content[0]` 注入（保持子 Agent `system` 也静态）。
- **多客户端一致性**：CLI、Desktop（AppServer）、ACP 共用 `CliAgent.of` + `CliMemoryLifecycle` + `Compression`；Server `SessionRestoreHelper` 不挂载 `CliMemoryLifecycle`，零影响；`.data` 持久化不升级 `SnapshotVersion`（仍为 `2`），滚动升级与回滚完全前向/后向可读。

---

### H. 观测与验收（落点摘要，详见 §8 & §9）
- **5 项核心指标**：`system_prefix_stable`、`memory_snapshot_tokens`、`extraction_lag_cycles`、`cache_read_rate` / `cache_creation_tokens`、`post_compression_preference_adherence`。
- **代码埋点落点**：`CliTraceSpan.java:38-41`（补 `cacheCreationTokens` + `attributes` 放 `system_prefix_hash` / `memory_snapshot_tokens` / `call_phase`）、`TraceCollectorLifecycle.java`（单次 LLM Span 采集）、`MemoryRefreshPolicy.java`（结构化事件/日志记录刷新原因、指纹变更与滞后周期）。
- **测试体系**：单测 + 集成 + 回归（含 resume / `forceCompress` / `onModelError` / 子 Agent），并严格采用「**保留新签名、临时回退行为守卫**」取得断言级红。

---

### I. 分阶段与回滚（落点摘要，详见 §10）
- **P1a（可独立发布）**：修冲突 C2/C3/C4 + 观测补齐 + D4 episodes 收缩 + `core-ai` 纯扩展点（无协议形态变化）。
- **P1b（须同版本整体上线，配一键开关）**：A/B/C 核心记忆出 system + 首轮/压缩/TTL 快照 + D6a `git_status` 出 system + D7 旧会话迁移 + 子 Agent 快照透传。
- **P1c（须探针核实后独立启用）**：D5 跨 Provider 显式缓存提示 + 离线偏好遵循回归探针集 + 稳定后清理 `system_legacy`。

---

## 5. 决策台账（D1–D8）

| 编号 | 决策主题 | 候选方案 | 推荐值 | 机制理由 | 需用户拍板的点 |
| --- | --- | --- | --- | --- | --- |
| **D1** | **压缩边界快照形态** | (a) 嵌入现有 `memory_compress` 的 `RoleType.TOOL` 返回体尾部（`[Summary]\n\n<memory_snapshot>`）；<br>(b) 在 `memory_compress` 后新增第二个伪工具调用 `memory_snapshot`；<br>(c) 在 `memory_compress` 后紧跟一条独立 `RoleType.USER` 消息 | **(a)** | 零新增未声明工具名（100% 兼容严格 Provider）；自动享受 `ToolCallPruning`（`ToolCallPruning.java:170,175`）与 `TranscriptProjection`（`TranscriptProjection.java:65`）对 `memory_compress` 的既有保护；不增加消息数，不触发 `Compression.java:238` 的缩减守卫误判。 | 确认是否同意复用 `memory_compress` 单工具返回体承载快照，而非拆成独立工具名。 |
| **D2** | **记忆位置选择（全下沉 vs 拆分层）** | (a) 留在 `system` 末尾（维持 P0）；<br>(b) **全下沉**：`system` 仅留静态 `MemoryInstructionsPrompt`，全局用户偏好与项目知识索引全部进入 `<memory_snapshot>`（用 `trust="user_authored"` vs `trust="reference_data"` 区分权限）；<br>(c) **拆分层**：全局偏好留 `system`，仅项目知识进 `<memory_snapshot>` | **(b) 全下沉** | `~/.core-ai/MEMORY.md` 在会话中会因「记住」指令被 `SaveUserMemoryTool` 实时改写（`GlobalUserMemory.java:78-99`）；选 (c) 意味着 `system` 依然不是 100% 静态，被迫长期保留 `MemorySectionManager` 改写 `messages[0]` 与双套刷新/指纹管道。选 (b) 彻底实现 `system` 零变更与单管道治理，且压缩后快照紧邻活跃窗口（强 Recency）+ 静态 `system` 显式授权遵循 `<global_user_preferences>`。 | **【重点拍板 1】** 是否接受全局偏好不再使用原生 `role=system`（改为静态 `system` 显式授权 + `<global_user_preferences trust="user_authored">`），并以离线回归集 ≥95% 遵循率作为上线门禁（若某主力模型不达标再降级为 (c)）？ |
| **D3** | **首轮快照形状** | (a) 首条独立 `RoleType.USER` 消息（`messages[1]`）；<br>(b) 独立 `USER` + 静态 `ASSISTANT` 确认对；<br>(c) **首条 `USER` 消息的前置只读 `Content` 分块**（`Content[0]=<system-reminder><memory_snapshot>...</memory_snapshot></system-reminder>`, `Content[1]=query`）；<br>(d) 首轮伪 `ASSISTANT(tool_call)+TOOL`（已否决） | **(c) 首条 `USER` 前置 `Content` 分块** | `core-ai` 的 `Message.content` 原生为 `List<Content>`（`Message.java:68-70`），零连续 `USER` 400 风险、零伪 `ASSISTANT` 副作用、零首条非 `user` 协议违规；对 `undo()` / `hasUserMessage()` / `TranscriptRecorder` 几乎零侵入；且因 `Content[0]` 在 `query` 之前，仍保留同工作区跨会话共享 `[Tools\|StaticSystem\|Snapshot]` 前缀的红利。 | **【重点拍板 2】** 确认接受首轮快照以 `Content[0]` 附着在首条 `USER` 消息上（而非独立消息）；若存在不支持多段 `TEXT` 的小众兼容网关，是否允许线缆层自动合并为单段文本？ |
| **D4** | **episodes 收缩与总预算** | (a) 维持现状（2 篇共享 4KB 原文，总最坏 ~19.5KB）；<br>(b) **episodes 改为轻量索引（≤512 chars）+ 全局/索引联动收缩至总硬上限 8KB（1.5k–2.5k tokens）**，并提供 `agent.memory.episodes.mode=full` 回退开关 | **(b)** | `episodes/{date}.md` 本质已是任务索引表（`MemoryExtractionSpecs.java:67-72`），保留最新 2 天 1–2 行任务提要即可满足开局定位，同时砍掉约 3.5KB 噪声；结合 Global 3KB + Index 2.5KB 压缩，总注入可降 ~60%，详情按需 `read_file`。 | 桌面通用助手（非编码场景）是否接受默认 `episodes.mode=index`（仅看最近 2 天任务提要，细节多 1 次 `read_file`），还是桌面默认 `full`、CLI 默认 `index`？ |
| **D5** | **跨 Provider 显式缓存提示** | (a) P1 不做，全靠隐式缓存；<br>(b) **实现白名单 + 防超 4 断点守卫 + 400 降级适配层，默认 `off`，待线上网关只读探针核实后再灰度开启**；<br>(c) 无条件对所有请求开启客户端注入 | **(b)** | 不发 `cache_control` 在未配置网关自动注入的 Anthropic 路径上会损失 90% 读折扣；但盲目开启若与网关重叠会触发 Anthropic >4 断点 400 错误。(b) 将工程代码与线上灰度解耦，先探针后开启，零上线炸单风险。 | **【重点拍板 3】** 批准在 P1c 实施前由运维/后端执行 §4.F 只读探针确认线上 LiteLLM 网关是否已注入 `cache_control`，并决定 OpenAI `prompt_cache_key` 是否先于 Anthropic 单独放量？ |
| **D6** | **`git_status` 与 `Today's date` 位置** | (a) 两者均留 `system`；<br>(b) 两者均移出 `system` 到首轮块；<br>(c) **拆分处理：D6a `git_status` 移出 `system` 到首轮 `<workspace_git_status>` 块；D6b `Today's date` 保留在 `system`** | **(c) 仅移出 `git_status`，保留 `Today's date`** | `git_status` 随每次改文件/提交变化，严重阻断同仓库多会话的 `system` 缓存共享；而 `Today's date` 每 24h 才变一次（远超 5m/1h 缓存 TTL），移出缓存收益近乎为零，却会导致 5 类子 Agent 丢失日期认知。 | 确认是否接受「移出 `git_status`、保留 `Today's date`」的拆分决策，以及子 Agent 是否无需自动注入 `<workspace_git_status>`。 |
| **D7** | **老会话恢复迁移** | (a) **延迟至首次压缩迁移**：恢复时不改 `messages[0]`，保留旧 `<memories>` 并在有增量时追加 `<memory_delta>`；首次压缩时剥离旧 `<memories>` 并切换静态 `MemoryInstructionsPrompt` + `<memory_snapshot>`；<br>(b) 恢复首轮立即原地剥离 `messages[0]` 并切换；<br>(c) 永久保持老会话在 P0 模式 | **(a) 延迟至首次压缩迁移** | 避免桌面快速切换会话时击穿尚热的前缀缓存；彻底杜绝新旧双重注入；无需修改磁盘 `SnapshotVersion`；长会话在首次压缩后自动收拢到纯 P1 形态。 | 若老会话永不触发压缩，是否接受其继续沿用 `messages[0]` 中的旧 `<memories>` + 增量 `<memory_delta>`（直到会话结束）？ |
| **D8** | **TTL 刷新形态（压缩 vs `<memory_delta>`）** | (a) 仅在压缩边界刷新，取消 TTL 刷新；<br>(b) **`memoryDirty && idle >= 480s`（或模型切换冷启动）时，以 append-only 方式在新 `USER` 轮前置轻量 `<memory_delta>`（段级 diff，≤1.5KB；无基线或变动 >60% 降级为完整快照）** | **(b) Append-only `<memory_delta>`** | 纯等压缩会导致用户在桌面面板编辑记忆或平行会话写入后在 160k 之前一直不可见；append-only `<memory_delta>` 零历史改写、零前缀击穿，且在下次压缩时被自动吸收合并为单一 `<memory_snapshot>`。 | 确认 `MEMORY_REFRESH_TTL_SECONDS` 默认值保持 P0 的 **480s（8 分钟）** 还是调整为 600s？ |

---

## 6. 与现有代码的兼容与迁移

### 6.1 老会话恢复（兼容 P0 及更早 `.data` 文件）

| 场景 | 识别方式 | P1 行为 | 避免双重注入 / 丢记忆的保证 |
| --- | --- | --- | --- |
| **P0 老会话恢复**（`messages[0]` 含 `<memories>...</memories>`） | `reconcileLoaded` 调用 `MemorySectionManager.currentMemoriesSection(agent) != null` | 标记 `state.legacySystemMemorySession = true`，以 `messages[0]` 中的 `<memories>` 作为基线指纹；**不改写 `messages[0]`**、**不注入 Turn-1 全量快照**。若与磁盘不同且冷启动，通过 `pendingUserContextPrefix` 追加 `<memory_delta reason="resume_reconcile">`。到**首次压缩**时，将 `systemMsg` 中的旧 `MemorySystemPrompt` 段替换为静态 `MemoryInstructionsPrompt`，并在 `memory_compress` 中嵌入 `<memory_snapshot>`，清除 `legacySystemMemorySession`。 | 压缩前：`messages[0]` 仅有旧 `<memories>` +（可选）增量 delta，无全量快照；压缩后：`messages[0]` 无 `<memories>`，仅有 `memory_compress` 一份最新快照。 |
| **P1 新会话恢复**（`messages[0]` 为静态 system，历史中含 `<memory_snapshot version="sha256:...">`） | 从 `messages` 反向扫描最后一个 `<memory_snapshot>` / `<memory_delta>` 的 `version` 属性 | 将该 `version` 作为 `loadedMemoryFingerprint` 基线，与磁盘对比；不一致则置 `memoryDirty = true` 并在恢复首轮追加 `<memory_delta reason="resume_reconcile">`（若内存无 `lastSnapshotData` 无法算 diff，降级为完整 `<memory_snapshot reason="resume_reconcile">`）。 | 永不回写 `messages[0]`；历史已存在快照时不重复注入 `session_init`。 |
| **无 `messages[0]` 的重建会话**（如 DB 重建后仅含历史消息，`Agent.java:247-250`） | `messages.getFirst().role != RoleType.SYSTEM` | `Agent.buildUserQueryToMessage` 前置当前静态 `SYSTEM`；`reconcileLoaded` 发现历史无任何 `<memory_snapshot>` 且 `messages[0]` 无 `<memories>` → 在本轮注入 `<memory_snapshot reason="session_init">`。 | 避免重建会话丢失长期记忆。 |

### 6.2 多进程与多客户端矩阵

| 客户端 / 入口 | 构建与生命周期入口（已核实） | 压缩 / Undo / 恢复落点 | P1 兼容要点 |
| --- | --- | --- | --- |
| **CLI REPL & One-shot** | `CliApp.java:298` → `CliAgent.of` | `AgentSessionRunner.java:232-256`（resume）、`AgentSessionRunnerCommandHandler.java:188-243`（`/compact`, `/undo`）、`TranscriptHistoryPrinter.java:50-68` | 自动获得全部 P1 能力；`handleUndo` 预览改用 `extractDisplayText`；`TranscriptHistoryPrinter` 自动隐藏快照 XML。 |
| **Desktop（AppServer Engine）** | `EngineSessionRegistry.java:351` → `CliAgent.of` + `DesktopSessionTools.java:23-66` | `EngineSession.java:124-178`（`compact`, `undo`）、`LocalMemory.java:90-132`（面板写） | `LocalMemory.write` 补接 `markAllAgentsDirty()`；`DesktopSessionTools.appendArtifactInstructions`（`:47-66`）在 `messages[0]` 追加的是静态工具说明（一次性幂等），与记忆完全解耦；`EngineSessionRegistry.history()` 读 `agent.getHistory()`，天然不含快照 XML。 |
| **ACP（IDE / Obsidian 插件）** | `AcpAgentRunner.java:223,276` → `CliAgent.of` | `AcpSlashCommandHandler.java:199-229,339-364`（`/undo`, `/compact`, `/resume`） | `handleResume`（`:348`）调用 `agent.restore(target, ok.domain())` 后须复位该 `agent` 的 `AgentMemoryState.prefixReconciled` 为 `false`，触发新会话的首轮对账（**关键细节**：当前 ACP `/resume` 复用同一个 `Agent` 实例！）。 |
| **Server 会话重建** | `SessionRestoreHelper.java:83-100` | 不经过 `CliAgent` 与 `CliMemoryLifecycle` | 完全不受影响；`Compression.boundaryContextSupplier` 为 `null` 时零行为变化。 |
| **运行中的旧进程共存** | `SnapshotVersion.CURRENT == 2`（`SnapshotVersion.java:15`） | `.data` 文件格式与 `Message` / `Content` schema 零新增字段 | 旧进程打开新进程保存的 `.data`：正常反序列化（无版本拒绝）；新进程打开旧进程保存的 `.data`：走 D7 老会话迁移，零数据损坏。 |

### 6.3 子 Agent 继承机制改造

1. **修复高危冲突 C3**：`CliMemoryLifecycle` 覆盖 `public boolean inheritInSubagent() { return false; }`（`AbstractLifecycle.java:20-22`、`TaskTool.java:70`），彻底杜绝子 Agent 构建时覆盖父 `CliMemoryLifecycle.agent` 引用和重复注册 `memoryTools` / `compressionListener`。
2. **子 Agent 获取记忆快照的方式**：
   - `CliAgent` 改为在 `system` 中放入纯静态 `MemoryInstructionsPrompt` 后，`SubagentAgentFactory`（`SubagentAgentFactory.java:73-77`）及 4 个内置子 Agent（`DefaultExploreAgent.java:66-69`、`DefaultGeneralAgent.java:72-74`、`DefaultCodeSimplifierAgent.java:59-61`、`DeepResearchAgent.java:301-303`）只会继承静态说明。
   - **方案 S1（推荐）**：在 `ExecutionContext` 增加只读 `Supplier<String> inheritedMemorySnapshotSupplier`（在 `TaskTool.buildSubContext` `:310-340` 透传），由父 `CliMemoryLifecycle` 绑定到父会话内存中的 `lastSnapshotXml`（**零额外磁盘读**）；子 Agent 首轮通过同一 `pendingUserContextPrefix` 路径前置 `<memory_snapshot reason="subagent_init">`。
   - **收益**：① 子 Agent `system` prompt 同样 100% 静态（同类型子 Agent 跨调用共享系统缓存）；② 零额外文件 IO；③ 观测侧按 `ExecutionContext.getParentCallId() != null` 精确标注 `agent_scope = subagent:<type>`（直接对齐 `memory-metrics-instrumentation.md` R3）。
   - **隔离例外**：`AgentFork.fork` / `forkConfigOnly`（`AgentFork.java:18-41`，用于 extraction / curator / lock / session-close）不继承父 `ExecutionContext`，不受影响；且 extraction fork 拷贝的是不含 `<memories>` 的纯静态 `systemPromptAppendix` + `source.getHistory()`，其系统前缀稳定度反而提升。

### 6.4 配置开关与灰度策略

| 配置项（`agent.properties` / 环境变量） | 可选值 | 默认值（P1a → P1b → P1c） | 作用域 |
| --- | --- | --- | --- |
| `agent.memory.snapshot.mode` | `system_legacy` \| `boundary` | P1a: `system_legacy`；P1b: `boundary`（灰度）；P1c: `boundary` | 主开关，一键回退 P0 |
| `agent.memory.episodes.mode` | `index` \| `full` | P1a 起：`index` | D4 episodes 收缩回退开关 |
| `agent.memory.snapshot.max_chars` | 正整数 | `8192` | D4 快照字符硬上限 |
| `agent.memory.refresh.ttl.seconds` | 正整数 | `480` | D8 空闲刷新 TTL（保持 P0 口径） |
| `agent.prompt.git_status.in_system` | `true` \| `false` | P1a: `true`；P1b: `false` | D6a `git_status` 位置回退开关 |
| `llm.prompt.cache.hints.mode` | `off` \| `openai_only` \| `all` | P1c 初始：`off` | D5 显式缓存提示开关 |
| `llm.prompt.cache.anthropic.gateway_managed` | `true` \| `false` | `true` | D5 防止客户端与网关重复注入 >4 断点 |

---

## 7. 失败处理与回滚

### 7.1 运行期故障矩阵与降级语义

| 故障模式 | 触发点 | 处理与降级策略 | 数据 / 体验保证 |
| --- | --- | --- | --- |
| **磁盘 IO 异常 / 权限拒绝 / 文件损坏** | `MdMemoryProvider.loadSnapshot` | 单文件异常吞并并打 `WARN`；整体异常回退至 `state.lastSnapshotXml`（若首次即失败则返回空串 `""`），保留 `memoryDirty=true` 下次重试 | 主对话永不中断，不清空已有有效快照 |
| **记忆完全为空** | 新工作区无全局与项目记忆 | 不注入 `<memory_snapshot>` 块；Turn 1 为纯净用户消息；压缩为纯净摘要 | 零冗余 token，无 `(empty)` 噪音 |
| **压缩摘要 LLM 调用失败 / 返回空** | `Compression.summarize`（`:379-413`） | 发 `Phase.SKIPPED`，原样返回未压缩 `messages`；不更新 `loadedMemoryFingerprint` | 保留原历史与旧快照，零丢失 |
| **上下文窗口超限 400** | `CompressionLifecycle.onModelError`（`:67-93`） | 触发 `learnContextWindow` + `forceCompress`；快照上限动态钳位为 `min(maxChars, learnedWindow * 4 / 10)` | 即使学习窗口骤降（如 32k），快照不会挤爆恢复请求 |
| **D5 缓存提示被上游拒收 400/422** | `LiteLLMProvider` / `LiteLLMResponsesBridge` | 零输出前捕获匹配 `cache_control` / `prompt_cache_key` / `4 blocks` 的拒绝，自动置该 `(endpoint, model)` 降级标记并剥离字段重试一次 | 单次请求自动自愈，后续全会话零报错 |
| **小众代理拒绝多段 `TEXT` Content** | 仅极少数非标 OpenAI 兼容端点 | 可配线缆级开关合并 `RoleType.USER` 内连续 `TEXT` 块；或一键切 `agent.memory.snapshot.mode=system_legacy` | 不阻塞用户正常对话 |
| **GraalVM native-image 反射遗漏** | `NativeReflectionFeature.java` | P1 不向 `Message` / `AgentPersistenceDomain` / `CliTraceSpan` 外新增反射持久化类（仅 `CliTraceSpan` 新增 `@Property` 基础包装字段 `Long cacheCreationTokens`，自动随 `ai/core/cli/trace` 或同 `CliTraceSpan` 原注册机制生效，实施前需核查 `NativeReflectionFeature` 覆盖） | 防止 native 二进制序列化失败 |

### 7.2 分级回滚机制

1. **秒级配置回滚（无需发版）**：
   - 将 `agent.memory.snapshot.mode=system_legacy` 写入 `agent.properties`（或桌面配置）→ 下次会话启动即回到 P0 行为；已保存的 P1 会话因 `SnapshotVersion` 未变且 `<memory_snapshot>` 为普通文本块，P0 代码可直接加载继续对话（仅需在 P0 兼容分支里保留 `CompressionSummaryInput` 对旧标签的过滤，避免回滚后把快照文本塞进摘要）。
   - 若仅 D4 引发桌面非编码体验退化 → 单独切 `agent.memory.episodes.mode=full`。
   - 若仅 D5 引发网关报错 → 单独切 `llm.prompt.cache.hints.mode=off`。
2. **代码回滚**：
   - P1a、P1b、P1c 按独立 commit 批次合入，任意批次均可按阶段整体 `git revert`，无数据库 Flyway 迁移、无不可逆磁盘格式升级。

---

## 8. 测试与验收计划

### 8.1 单元测试清单

| 测试类（新建 / 扩展） | 覆盖要点 |
| --- | --- |
| `MemorySnapshotTagsTest`（新建，`core-ai`） | `<memory_snapshot>` / `<memory_delta>` / `<workspace_git_status>` 识别、版本 hash 提取、含 `$` / 正则元字符内容的无损剥离、`extractDisplayText` 多段 `Content` 提取、`stripSnapshotBlocks` 对混合图文消息保留图片只删快照块 |
| `CompressionSummaryInputTest`（新建/扩展，`core-ai`） | `fit()` 预算计算排除旧快照 token；`format()` 输出彻底不含旧 `<memory_snapshot>` / `<memory_delta>`；纯快照块消息被整条跳过 |
| `CompressionTest`（扩展，`core-ai`） | `boundaryContextSupplier` 嵌入 `memory_compress` TOOL 结果且位于 `[End Summary]` 之后；`preservedUserMsg` 与 `toKeep` 中的旧快照/delta 被剥离；消息数缩减守卫（`Compression.java:238`）不误判；`supplier` 抛异常时不中断压缩 |
| `ToolCallPruningTest`（扩展，`core-ai`） | 含 `<memory_snapshot>` 的 `memory_compress` 工具段经 `prune()`、`alignToToolSegmentStart()`、`dropOrphanToolMessages()` 后完整保留 |
| `NodeMessagesTest` / `AgentPersistenceTest` / `TranscriptProjectionTest`（扩展，`core-ai`） | Turn-1 带 `Content[0]` 快照的 `USER` 消息：`getHistory()` 只录真实 query、`firstUserMessage()` 返回真实 query、`hasUserMessage()` 语义正确、`TranscriptProjection` 对 `USER` 和 `memory_compress` 均不泄露原始 XML |
| `MdMemoryProviderTest`（扩展，`core-ai-cli`） | D4 `index` 模式仅输出 episodes 索引（≤512 chars）；`full` 模式回退原文；表格与非表格 episode 文件均能提取 1–2 行提要；总快照硬上限 8,192 chars 生效；Global 超过 3KB 保留最新行 |
| `MemoryRefreshPolicyTest`（扩展，`core-ai-cli`） | `boundary` 模式下 Turn 1 注入 `session_init`、`messages[0]` 始终对象引用/字节不变；`memoryDirty && idle < 480s` 静默；`idle >= 480s` 注入 `<memory_delta>`；变动 >60% 降级全量快照；磁盘无变仅清 dirty；D7 老会话恢复不改 `messages[0]`、首次压缩完成迁移 |
| `CliMemoryLifecycleTest`（新建，`core-ai-cli`） | `inheritInSubagent() == false`；主会话启动子 Agent 后主 lifecycle 的 `agent` 引用不被覆盖；子 Agent 不获得 `extract_memory_now` 工具 |
| `PromptCacheHintAdapterTest`（新建，`core-ai`） | OpenAI 白名单注入 `prompt_cache_key`、非白名单（DeepSeek/Gemini）不注入；Anthropic 最多 3 断点；已存在 `cache_control` 时跳过防超 4 断点；`gateway_managed=true` 对代理端点跳过；HTTP 400 触发一次自动剥离重试并熔断 |

### 8.2 集成测试清单

1. **端到端多轮 + 压缩请求抓包测试**（`MemorySnapshotIntegrationTest`，使用 `MockLLMProvider` 捕获每次 `CompletionRequest.messages`）：
   - Turn 1 → 断言 `req[0].messages[0]` 不含 `<memories>` 与 `<git_status>`，`req[0].messages[1].content[0]` 含 `<memory_snapshot reason="session_init">`，`content[1]` 为用户原话；
   - Turn 2（未改记忆）→ 断言 `req[1].messages[0]` 与 `req[0].messages[0]` **逐字节相等**，无重复快照；
   - 修改磁盘记忆 + 触发压缩 → 断言摘要请求（`memory-compressor`）的输入**不含**旧 `<memory_snapshot>`；压缩后 Turn 3 请求：`messages[0]` **仍与 Turn 1 逐字节相等**，`messages[1]` 为 `ASSISTANT(memory_compress)`，`messages[2]` 为 `TOOL(summary + <memory_snapshot reason="compression">)`，且旧 Turn-1 快照已从消息列表消失；
   - 压缩后连续 2 次工具循环 → 断言 `[0..2]` 前缀逐字节不变。
2. **TTL 空闲带外刷新集成测试**：模拟 `LocalMemory.write` 写磁盘 → 推进时钟 481s → 发新 Turn → 断言 `messages[0]` 与全部历史消息未改写，仅新 `USER` 消息前置 `<memory_delta reason="ttl_idle">`；随后再次压缩 → 断言 `<memory_delta>` 被吸收且不进摘要。

### 8.3 回归测试清单

1. **Session Resume 回归**：加载真实 P0 风格 `.data`（`messages[0]` 含 `<memories>`）与 P1 风格 `.data`，覆盖 CLI `AgentSessionRunner`、Desktop `EngineSessionRegistry`、ACP `AcpSlashCommandHandler.handleResume`（重点验证同实例复用重置 `prefixReconciled`）。
2. **多入口压缩与 Undo 回归**：分别执行自动压缩、`CompressionLifecycle.onModelError`（模拟 400 context window exceeded）、CLI `/compact` & `/undo`、Desktop `EngineSession.compact()` & `undo()`、ACP `/compact` & `/undo`。
3. **子 Agent 回归**：主 Agent 通过 `TaskTool` 启动 `explore-agent` 与 `general-purpose` → 验证主会话 `CliMemoryLifecycle` 未被劫持、子 Agent 收到只读 `subagent_init` 快照且 `system` 静态、父会话磁盘未被重读。
4. **离线偏好遵循回归探针集（质量门禁）**：构建 10–20 条固定探针用例（涵盖语言偏好、禁止操作、命名规范、项目文件路径记忆），执行「显式记住/预置偏好 → 填充历史至触发压缩 → 压缩后发起冲突/诱导任务 → 断言遵循偏好」，对比 P0 基线与 P1 `boundary` 模式在主力模型（Claude / GPT / Gemini / DeepSeek）上的通过率，要求 **不低于 P0 基线且 ≥95%**。

### 8.4 断言级红（Red-Green Evidence）取法规范

沿用 P0 沉淀的测试证据纪律（`.core-ai/knowledge/project/cli-memory-injection.md:167-168,175-177`）：
- **禁止通过 `git stash` 回退旧代码取红**（P1 新增 `MemorySnapshotTags`、`boundaryContextSupplier`、`SnapshotOptions` 等签名，stash 旧实现只会导致编译错误而非断言失败）。
- **正确做法：保留全部新签名，临时单点关闭行为守卫，逐项记录断言级失败后再恢复**：
  1. 关闭 `CompressionSummaryInput` 的快照剥离 → 断言摘要过滤单测报 `expected false (contains <memory_snapshot>)`；
  2. 关闭 `MemoryRefreshPolicy` 的 `TTL` 守卫 → 断言 `idle < 480s` 用例因提前注入 `<memory_delta>` 失败；
  3. 关闭 `CliMemoryLifecycle.inheritInSubagent() == false` → 断言子 Agent 隔离测试因父 `agent` 引用被篡改失败；
  4. 关闭 D7 首次压缩剥离旧 `<memories>` → 断言老会话迁移测试因同时出现 `<memories>` 与 `<memory_snapshot>`（双重注入）失败；
  5. 关闭 `PromptCacheHintAdapter` 的已存在断点检查 → 断言防超 4 断点测试失败。

---

## 9. 观测指标与数据采集落点

与既有采集方案 `.core-ai/knowledge/project/memory-metrics-instrumentation.md`（事件信封、`.core-ai/metrics/memory/*.jsonl`、`agent_scope` 区分 `main`/`subagent:<type>`）及 `docs/cn/research-memory-refresh-and-prompt-cache.md §6.5` 完全对齐，定义 P1 前必须先落地采集的 **5 项核心指标**：

| 指标名 | 精确定义与公式 | 采集落点（`file:line`） | 存储 / 上报通道 | P1 验收目标 |
| --- | --- | --- | --- | --- |
| **`system_prefix_stable`** | 会话内每次 LLM 请求计算 `sha256(messages[0])`；`stable = (unique_hashes == 1)`（排除 D7 首次压缩迁移与 C5 一次性补丁） | `TraceCollectorLifecycle.beforeModel`（`TraceCollectorLifecycle.java`）写入 `CliTraceSpan.attributes.put("system_prefix_hash", hex16)`；同时在 `CliMemoryLifecycle.beforeModel` 记内存计数 | `CliTraceSpan.attributes`（`CliTraceSpan.java:51`）+ 本地 `memory/*.jsonl` `inject` 事件 | P1 新会话 **100%**（P0 仅在无记忆变化时稳定） |
| **`memory_snapshot_tokens`** | 每次生成 `<memory_snapshot>` / `<memory_delta>` 时通过 `MessageTokenCounterUtil` 计算总 token 及分段（`global`/`index`/`user`/`recent`/`episodes`）字符数与截断行数 | `MemorySnapshotFormatter` / `MdMemoryProvider.loadSnapshot` 返回 `SnapshotStats`，由 `MemoryRefreshPolicy` 在注入与压缩边界发射 | `.core-ai/metrics/memory/*.jsonl` `inject` 事件（带 `reason`、`agent_scope`、`mode`）+ `CliTraceSpan.attributes` | P95 **1,500–2,500 tokens**；占压缩后上下文 ≤15% |
| **`extraction_lag_cycles`** | 后台抽取/写入落盘时刻 `dirtySinceEpochMs` / `dirtyAtTurn` 到下次被消费进 `<memory_snapshot>` 或 `<memory_delta>` 的间隔轮次与秒数 | `AgentMemoryState` 增 `dirtySinceEpochMs` 与 `dirtyAtTurn`；`markAllDirty()` 首次置脏写入，`prepareTurnContext` / `onCompressionCompleted` 消费时结算差值并清零 | `.core-ai/metrics/memory/*.jsonl` `inject` 事件（`lag_turns`、`lag_ms`）+ DEBUG/INFO 日志 | 压缩前零热改；空闲超 480s 后 1 轮内收敛 |
| **`cache_read_rate` & `cache_creation_tokens`** | 单次 LLM 调用级：`cache_read_rate = cached_tokens / prompt_tokens`；`cache_creation_tokens = usage.getCacheCreationTokens()`；按 `call_phase`（`turn1` / `normal` / `post_compress_1` / `post_compress_2` / `post_ttl_delta`）分桶 | `Usage.java:70-75,148-151`（已有）→ 补齐 `CliTraceSpan.java:38-41` 新增 `@Property(name="cacheCreationTokens") public Long cacheCreationTokens;` 并在 `TraceCollectorLifecycle.afterModel` 填充；`TurnCompleteEvent.java:82-83` 已透传 | `CliTraceSpan`（单调用级）+ `TurnCompleteEvent`（轮级） | `normal` 与 `post_compress_2` 命中率 ≥75%–90%；`post_compress_1` 的 `system` 段不再触发写溢价 |
| **`post_compression_preference_adherence`** | 离线探针集压缩后用户偏好遵循通过率 + 在线代理指标（压缩后 3 轮内重复 `read_file` 同一文件率） | 离线回归套件（§8.3）；在线读侧复用 `memory-metrics-instrumentation.md §4.3-4.4` 的 `beforeTool` 结构化读事件 | CI 回归报告 + `.core-ai/metrics/memory/*.jsonl` `read` 事件 | ≥ P0 基线且 ≥ 95% |

> **关键防污染约束（继承 `memory-metrics-instrumentation.md` R3/R4）**：所有 `inject` 与 `system_prefix_stable` 采集必须携带 `agent_scope`（`ExecutionContext.getParentCallId() == null ? "main" : "subagent:" + taskName`），避免子 Agent 调用混入主会话统计。

---

## 10. 分阶段实施计划

将 P1 拆分为 **P1a / P1b / P1c** 三个阶段，明确文件范围、验收命令、发布依赖与回滚路径：

### 阶段总览与发布依赖

| 阶段 | 核心交付 | 能否独立发布 | 依赖前置 | 回滚方式 |
| --- | --- | --- | --- | --- |
| **P1a** | 修冲突 C2/C3/C4 + 观测补齐 + D4 episodes 收缩 + `core-ai` 纯扩展点（零协议变化） | **可独立发布** | 无（基于当前 `master`） | 配置切 `episodes.mode=full` 或单批 revert |
| **P1b** | A/B/C 动态记忆出 `system` + 首轮/压缩/TTL 快照 + D6a `git_status` 出 `system` + D7 旧会话迁移 + 子 Agent 透传 | **须本阶段整体同版本上线**（不可把「删 `system` 记忆」与「加边界快照」拆成两版！） | P1a 已合入并产出基线指标 | 秒级配置切 `agent.memory.snapshot.mode=system_legacy`（零数据丢失） |
| **P1c** | D5 跨 Provider 显式缓存提示 + 离线偏好遵循回归探针集 + 稳定后清理 `system_legacy` | **D5 可独立发布**，但开启前强依赖线上网关只读探针（U1） | P1b 稳定 + 完成 U1 线上探针 | 配置切 `llm.prompt.cache.hints.mode=off`（且内置 400 自动降级） |

### 10.1 P1a：前置止漏、观测补齐与 D4 体积收缩（可独立发布）

- **修改 / 新增文件**：
  - `core-ai`: `MemorySnapshotTags.java`（新增）、`Compression.java`（新增 `boundaryContextSupplier`，默认 `null` 不改变行为）、`CompressionSummaryInput.java`（接入无害标签过滤）
  - `core-ai-cli`: `CliMemoryLifecycle.java`（覆盖 `inheritInSubagent() == false`）、`CliAgent.java`（合并重复 `constructPromptSection`，消除 3 次 `load()`）、`LocalMemory.java`（`write` 补 `markAllAgentsDirty()`）、`MemoryTriggerService.java`（`clearKnowledge` 补 `markAllAgentsDirty()`）、`GlobalUserMemory.java`（`load(int maxChars)`）、`MdMemoryProvider.java`（`loadSnapshot` + episodes 索引模式 + `agent.memory.episodes.mode`）、`CliTraceSpan.java` & `TraceCollectorLifecycle.java`（补 `cacheCreationTokens` 与 `system_prefix_hash`）、`AgentMemoryState.java`（补 `dirtySinceEpochMs`/`dirtyAtTurn`）
- **验收命令**（供实施阶段执行，本设计任务未运行）：
  - `./gradlew :core-ai:test --tests "ai.core.context.*"`
  - `./gradlew :core-ai-cli:test --tests "ai.core.cli.memory.*" --tests "ai.core.cli.appserver.*"`
  - `./gradlew :core-ai:checkstyleMain :core-ai:pmdMain :core-ai:spotbugsMain :core-ai-cli:checkstyleMain :core-ai-cli:pmdMain :core-ai-cli:spotbugsMain`
- **验收判据**：既有 289+ 用例全绿；新增 C3 子 Agent 隔离与 D4 episodes 收缩单测取得断言级红后转绿；实测 `memory_snapshot_tokens` 落入 1.5k–2.5k tokens；线上采集到 P0 基线的 `cache_read_rate` / `cache_creation_tokens` / `system_prefix_stable`。

### 10.2 P1b：核心记忆快照边界与 D6a / D7 迁移（须同版本整体上线）

- **修改 / 新增文件**：
  - `core-ai`: `ExecutionContext.java`（`pendingUserContextPrefix` + `inheritedMemorySnapshotSupplier`）、`AgentHelper.java`（Turn-1/TTL `Content[0]` 注入）、`NodeMessages.java`（`extractDisplayText`）、`AgentPersistence.java`（`firstUserMessage`）、`Compression.java`（`preservedUserMsg`/`toKeep` 旧快照剥离）、`TranscriptProjectionBuilder.java`（过滤快照 XML）、`TaskTool.java` & `SubagentAgentFactory.java` & 4 个内置子 Agent（透传只读 `inheritedMemorySnapshotSupplier`）
  - `core-ai-cli`: `MemoryInstructionsPrompt.java`（新增）、`MemorySnapshotFormatter.java`（新增）、`MemorySystemPrompt.java`（退为 `system_legacy`）、`MemoryRefreshPolicy.java`（统一双模式 + D7 迁移 + D8 `<memory_delta>`）、`MemoryTriggerService.java`（挂 `boundaryContextSupplier` + ACP `/resume` 状态复位方法）、`CliMemoryLifecycle.java`（驱动 `prepareTurnContext`）、`CliAgent.java`（按开关装配静态 `MemoryInstructionsPrompt` + D6a 移出 `CliAgentGitStatusPrompt`）、`CliAgentGitStatusPrompt.java`（暴露 Turn-1 快照格式化）、`AgentSessionRunnerCommandHandler.java`（`handleUndo` 预览）、`AcpSlashCommandHandler.java`（`/resume` 复位 `prefixReconciled`）、`CliApp.java` / `EngineBootstrap.java` / `AcpAgentRunner.java`（读取配置开关）
- **验收命令**（供实施阶段执行）：
  - `./gradlew :core-ai:test --tests "ai.core.context.*" --tests "ai.core.agent.*" --tests "ai.core.session.*"`
  - `./gradlew :core-ai-cli:test --tests "ai.core.cli.memory.*" --tests "ai.core.cli.agent.*" --tests "ai.core.cli.appserver.*" --tests "ai.core.cli.acp.*"`
  - 静态分析全量 checkstyle / pmd / spotbugs（main + test）
- **验收判据**：集成测试证实 Turn 1 → Turn 2 → Compression → Turn 3 全程 `messages[0]` 字节 100% 不变；D7 老会话迁移无双重注入；离线偏好遵循回归集通过率 ≥ P0 基线且 ≥ 95%；`system_legacy` 回退开关实测可无损切换。

### 10.3 P1c：跨 Provider 显式缓存提示（D5）与收尾

- **前置门禁**：完成 §4.F / §11.2 未核实项 U1 的线上 LiteLLM 网关只读探针并由用户确认。
- **修改 / 新增文件**：
  - `core-ai`: `PromptCacheHintAdapter.java`（新增）、`LiteLLMProvider.java`、`LiteLLMResponsesBridge.java`、`LLMProviderConfig.java`
  - 离线评测套件：10–20 条长会话压缩偏好遵循回归测试
- **验收命令**（供实施阶段执行）：
  - `./gradlew :core-ai:test --tests "ai.core.llm.providers.*"`
  - 线上灰度抽样验证：对比开启前后 Claude / OpenAI 模型的 `cache_read_rate`、`cache_creation_tokens` 与单会话 USD 成本。
- **后续清理**：P1b 在生产默认 `boundary` 稳定运行 ≥2 个版本后，另提独立 PR 评估移除 `system_legacy` 与 `MemorySectionManager` 旧热改代码。

---

## 11. 风险、未核实项与评审记录

### 11.1 风险矩阵

| 风险 ID | 风险描述 | 可能性 | 影响 | 缓解与兜底措施 |
| --- | --- | :---: | :---: | --- |
| **R1** | **弱模型/开源模型在全局偏好降权出 `system` 后遵循度下滑**（D2） | 中 | 中高 | 静态 `system` 显式授权遵循 `<global_user_preferences trust="user_authored">`；压缩后放在高 Recency 位置；上线前跑离线偏好遵循回归集按主力模型分模型验证；不达标可保留 `system_legacy` 或针对特定模型回退。 |
| **R2** | **客户端与线上 LiteLLM 网关重复注入 Anthropic `cache_control` 导致 >4 断点 HTTP 400**（D5） | 中 | 高 | 默认 `hints.mode=off` 且 `gateway_managed=true`；必须先跑只读探针 U1；代码中扫描已有断点 + 仅注 ≤3 个 + 400 零输出前自动剥离熔断重试。 |
| **R3** | **极端第三方 OpenAI 兼容端点不接受 `RoleType.USER` 内多段 `TEXT` Content**（D3） | 低 | 中 | `core-ai` 本身已对所有消息发送 `List<Content>`（`Message.java:68-70`），主流端点均兼容；若遇非标代理，提供线缆层合并相邻 `TEXT` 块或切 `system_legacy` 回退。 |
| **R4** | **ACP `/resume` 复用旧 `Agent` 实例导致对账漏触发** | 中 | 中 | `AcpSlashCommandHandler.handleResume`（`:348`）显式通知 `MemoryTriggerService.onSessionRestored(agent)` 重置 `prefixReconciled` 与 `initialSnapshotInjected`，并写入专项回归单测。 |
| **R5** | **Desktop 桌面非编码场景因 D4 收缩 episodes 导致开局多 1 次 `read_file` 延迟** | 中 | 低中 | 保留每文件 1–2 行最新任务摘要；提供 `agent.memory.episodes.mode=full` 开关供快速调整。 |
| **R6** | **并发写冲突**：桌面面板 `LocalMemory.write` 与后台抽取 Agent 同时写同一 wiki 页 | 中 | 中 | P1 修复 `LocalMemory.write` 置脏保证读侧新鲜度；写侧并发锁/CAS 防覆盖属既有治理演进范围，建议与 `MemoryTriggerService.extractionInProgress` 或文件版本校验在后续专题联动解决。 |
| **R7** | **GraalVM native-image 新增字段反射遗漏** | 低 | 中 | P1 避免引入新持久化领域类；对 `CliTraceSpan` 新增 `@Property` 字段在 P1a 验收时核实 `NativeReflectionFeature` 覆盖。 |

### 11.2 未核实项（需后续实测 / 核查，未作假设）

| 编号 | 未核实项 | 阻塞原因 | 明确核实步骤 |
| --- | --- | --- | --- |
| **U1** | **线上 LiteLLM Proxy 及 `core-ai-server` 生产库是否已自动注入 Anthropic `cache_control` 或透传 OpenAI `prompt_cache_key`** | 本任务在本地只读工作区，无法访问线上 LiteLLM `config.yaml`、线上 `core-ai-server` 数据库表 `gateway_provider_configs` 及实时网关流量。 | 按 §4.F 步骤：① 查线上 LiteLLM `config.yaml`（`cache_control_injection_points`）与 server DB `request_extra_body`；② 对线上 Claude 模型连发 2 条不带 `cache_control` 的 ≥4.5k token 只读探测请求，核对 `cache_creation_input_tokens` 与 `cached_tokens`；③ 对 OpenAI 模型探测 `prompt_cache_key` 是否返回 200。 |
| **U2** | **主力模型（Claude 4.x / GPT-5.x / Gemini 3/4 / DeepSeek）在 D2 全下沉后的真实偏好遵循率差值** | 仓内目前无该对比基准的离线评测结果，且本任务禁止联网调用模型与运行测试。 | 在 P1b 交付离线 10–20 条压缩偏好遵循探针套件后，对各主力模型分别跑 P0 vs P1 A/B，记录通过率并作为翻开默认开关的硬门禁。 |
| **U3** | **第三方小众 OpenAI 兼容直连 Provider（如用户自定义本地 Ollama / 私有 vLLM / 旧版 OneAPI）对 `USER` 多段 `TEXT` Content 数组的兼容性** | 仓内无法穷举所有用户自定义的外部兼容端点实现。 | 在 P1b 灰度期通过错误日志监控非标端点 HTTP 400；同时在 `LiteLLMProvider` 预留按端点合并相邻 `TEXT` Content 的兜底路径。 |
| **U4** | **Desktop 前端（`core-ai-desktop` / `core-ai-frontend`）Memory 面板与会话回放是否直接读取 `.data` 原始消息或依赖 `memory_compress` `NOTICE` 的固定前缀文本** | 仅核查了 `core-ai-cli` 的 `EngineSession` / `TranscriptProjectionBuilder` / `TranscriptHistoryPrinter`，未检视独立仓库 `core-ai-desktop` 前端渲染代码。 | 核对 `core-ai-desktop` 前端对 `records` RPC 中 `kind="notice", level="compression"` 与 `kind="turn_start"` 的解析逻辑，确认剥离 `<memory_snapshot>` XML 后的 `compression` notice 展示无回归。 |
| **U5** | **GraalVM native-image 对 `CliTraceSpan` 新增字段的反射覆盖** | 本任务禁止执行 `nativeCompile` 或构建验证，且 `NativeReflectionFeature.java:31-44` 的 `PACKAGES` 扫描列表未包含 `ai/core/cli/trace`（需确认 `CliTraceSpan` 通过何处注册反射）。 | P1a 实施时搜索 `CliTraceSpan` 在 `NativeReflectionFeature` 或 `reflect-config.json` 中的注册方式，并在 CI 跑通 `:core-ai-cli:nativeCompile` 冒烟验证。 |

### 11.3 评审记录

#### 第一轮：主 agent 全文逐条核对源码（2026-12-10）

核对方式：逐条读取 `master` 源码验证文档的 `file:line` 断言，不采信稿件自述。以下先列**已核实成立**的关键断言，再列**必须修订**的问题（S1 阻断、S2 重要、S3 澄清）。

**已核实成立（抽样覆盖全部关键机制）**

| 文档断言 | 源码核实结果 |
| --- | --- |
| C1：`MAX_EPISODE_CHARS` 是两篇共享预算 | 成立。`MdMemoryProvider.java:28,76,207-240` 逐篇扣减 `remaining`，超出时截尾并提示 `read_file`。 |
| C3：子 Agent 共享 `CliMemoryLifecycle` 实例并覆盖 `agent` 字段 | 成立。`AbstractLifecycle.java:20-22` 默认 `true`；`TaskTool.java:67-72` 只过滤 `CompressionLifecycle`；`CliMemoryLifecycle.java:29,37-44` 持有可变 `agent`；`SubagentAgentFactory.java:68`、`DefaultExploreAgent.java:53`、`DefaultGeneralAgent.java:58` 均把同一批实例交给子 Agent 的 `builder.build()`（`AgentBuilder.java:392-393` 触发 `afterAgentBuild`）。 |
| C4：面板写入与 `clearKnowledge` 不置脏 | 成立。`LocalMemory.java:90-132` 落盘后无通知；`MemoryTriggerService.java:146-157` 无 `markAllAgentsDirty()`。 |
| C5：`DesktopSessionTools` 会就地改写 `messages[0]` | 成立。`DesktopSessionTools.java:47-66`，且带 `PROMPT_MARKER` 幂等守卫。 |
| C6：P0 已透传 `cache_creation_input_tokens` | 成立。`AnthropicMessagesProtocol.java:320,336-345` 已改为 `cacheCreationTokens(usage)`。 |
| D1：复用 `memory_compress` 单 TOOL 返回体 | 成立。`Compression.java:26,291-307`；`ToolCallPruning.java:164-181`、`TranscriptProjection.java:64-66` 均按该工具名放行。 |
| D3：B2 单条 USER 多段 Content 可行 | 结构上成立。`Message.java:68-70` 的 `content` 本就是 `List<Content>`，`AgentHelper.java:219-254` 原生支持多段；`Agent.java:242-258` 的构建顺序也支持在 `Content[0]` 前置。**但语义副作用被低估，见 R-01。** |
| 压缩后 `messages[0]` 字节不变 | 成立：`Compression.java:196,298-300` 复用同一 `systemMsg` 对象，`buildCompressedResult` 不重建它。 |
| ACP `/resume` 复用同一 Agent 实例 | 成立。`AcpSlashCommandHandler.java:339-349` 直接 `agent.restore(...)`。 |

**必须修订的问题**

| 编号 | 级别 | 问题 | 源码证据 | 修订要求 |
| --- | --- | --- | --- | --- |
| **R-01** | **S1** | B2「侵入面极小」不成立：把快照放进 `Content[0]` 后，`getTextContent()` 从「用户原话」变成「快照 XML」，文档只列了 5 处消费方，实际至少还有 5 处，其中 **Turn 1 的 at-mention 会直接功能回归**。 | `SyntheticMessageFactory.java:33` 取 `messages.getLast().getTextContent()` 解析 `@agent`，快照在前时解析失败并回「Unknown agent」；`Agent.java:434` + `AgentHelper.java:61-66` 把快照当作用户输入写入 `AgentTurnTracing`；CLI/桌面展示路径 `TranscriptHistoryPrinter.java:55`、`EngineSessionRegistry.java:236`、`EngineSession.java:114`、`AgentSessionRunnerCommandHandler.java:228` 均读 `getTextContent()`。 | 不要逐点打补丁。在 `Message.getTextContent()` / `getJoinedTextContent()` 内统一跳过 `MemorySnapshotTags` 标记的 Content 块（`MemorySnapshotTags` 本就规划在 `core-ai`），并保留一个显式 raw 访问器供 footprint/trace 需要原文的场景；同时补 at-mention Turn 1 回归测试。若不愿改 `Message` 语义，则退为「快照放 `Content[last]`」——`getTextContent()` 仍返回原话，仅需过滤 summary/transcript 三处，代价是失去约 2k tokens 的跨会话快照前缀共享。 |
| **R-02** | **S1** | 快照预算是字符数，但目标写的是 token 数，且分项上限之和 8,388 > 硬顶 8,192，缺分配算法。中文记忆（本工作区即为中文）按 8,192 字符约 5k–8k tokens，不是 1.5k–2.5k。 | `MdMemoryProvider.java:26-30` 各段字符上限；`docs/cn/analysis-memory-metrics.md:114-120` 的语料为中英混排；`CompressionSummaryInput.java:25,33` 用的才是 token 计数器。 | 预算改为「token 硬上限 + 字符兜底」：用 `MessageTokenCounterUtil` 在 `loadSnapshot` 返回前计量，超出则按段优先级（global → index → user → recent → episodes）逐段裁剪；或把字符硬顶降到 ~4,000。分项表另加一列「分配算法」而非并列上限。 |
| **R-03** | S2 | P1a 规划在 `LocalMemory.write` 里直接调用 `markAllAgentsDirty()`，但该方法当前是包内可见，`LocalMemory` 位于 `ai.core.cli.appserver`，**编译不过**。另外 `MemoryCommandHandler.openInEditor` 的「外部编辑器改文件」也未列入修复点。 | `MemoryTriggerService.java:270`（无修饰符）与 `LocalMemory.java` 包名；`MemoryCommandHandler.java:109-129`。 | 在 `MemoryTriggerService` 增加 public 的 `markKnowledgeChanged()`（或把 `markAllAgentsDirty` 提为 public）并在写入/清空/编辑器关闭后调用；`openInEditor` 关闭后也置脏。 |
| **R-04** | S2 | `inheritInSubagent()==false` 只阻止子 Agent 再执行一次 `afterAgentBuild`，**不能阻止子 Agent 继承 memory 工具**：工具是经 `Agent.addTools` 加进 parent 的 `ToolRegistry` 的，而 `TaskTool.inheritedToolRegistry` 会复制该 registry，`ListToolProvider` 的 `inheritInSubagent()` 默认仍是 `true`。§8.1 的「子 Agent 不获得 `extract_memory_now` 工具」按现设计会失败。 | `Agent.java:376-384`；`TaskTool.java:74-85,337`；`ToolProvider.java:79-81`。 | 明确目标：若确实不给子 Agent，需要为 memory 工具使用 `inheritInSubagent()==false` 的 provider（或在 `inheritedToolRegistry` 里显式排除）；否则删除该测试断言并说明子 Agent 调用 `extract_memory_now` 会抽取父会话（工具持有 `sourceAgent`，`ExtractMemoryNowTool.java:25-41`）。 |
| **R-05** | S2 | Undo / resume 的状态复位不完整，P1 会在 undo 后「整段会话无记忆」。 | `EngineSession.java:156-177` 与 `AgentSessionRunnerCommandHandler.java:220-243` 把最后一条 USER（含首轮快照）连同其后消息一起删除；`AgentMemoryState.java:22-26` 的 `initialSnapshotInjected`（P1 新增）若不复位，下一轮不会再注入；`AcpSlashCommandHandler.java:339-349` 复用同一 Agent，仅复位 `prefixReconciled` 不够（`loadedMemoryFingerprint`、`memoryDirty`、`lastSnapshotData`、`lastModelRequestEpochMs` 都是旧会话状态）。 | 三处 undo 与三处 restore 各加一个统一的 `MemoryTriggerService.resetSessionState(agent)`；undo 后把 `initialSnapshotInjected=false` 并在下一轮按 `session_init` 重新注入。另：`beforeAgentRun` 设置了 pending prefix 但该轮是 `/compact` 之类不消费 user message 的入口时，需要在 run 结束时清空，避免串到下一轮。 |
| **R-06** | S2 | D7 老会话只会收到 `<memory_delta>`，但其 `system` 里只有旧 `<memories>` 说明（`MemorySystemPrompt.java:13-40` 没有 `<memory_snapshot>` / `<memory_delta>` 的任何解释），模型可能把 delta 当普通用户文本忽略；「首次压缩时把旧段替换为静态指令」也没有可执行的替换算法。 | `MemorySystemPrompt.java:13-40`；`MemorySectionManager.java:27,72-74` 只有 `<memories>` 正则，静态指令是另一个整段文本。 | 让每个 `<memory_delta>` / `<memory_snapshot>` 块自描述（块内一句话说明「这是本会话生效的最新记忆」），或明确老会话在恢复首轮一次性改写 `messages[0]`（接受一次前缀断裂，与「压缩时迁移」二选一并写清代价）；替换算法改为「用 `<memories>` 正则替换为静态指令 + 空记忆提示」，并加真实 P0 `.data` fixture 的迁移测试。 |
| **R-07** | S2 | D2(b) 的信任模型把 `trust="user_authored"` 授予了模型可写的通道：`SaveUserMemoryTool` 会向全局记忆追加条目，而静态指令会要求模型遵循 `<global_user_preferences>`。这是把「模型自写文本」抬到指令级信任。 | `SaveUserMemoryTool.java:40`；`GlobalUserMemory.java:78-99`；`MemorySystemPrompt.java:16-17` 当前已称其为「standing preferences」。 | 区分来源：只有用户显式要求写入的条目才标 `user_authored`，抽取/模型主动写入的标 `reference_data`（或在静态指令里写明「如与当前用户指令冲突，以当前指令为准」并保留冲突优先级），并考虑给全局写入加一次用户确认。 |
| **R-08** | S2 | G1「`messages[0]` 会话内 100% 字节稳定」在**有 run budget 的会话**里不成立，且这是现存代码，不是 P1 引入：`RunBudgetLifecycle` 会在预算档位变化时替换 `request.messages[0]`，而 `request.messages` 就是 Agent 的 `NodeMessages` 列表。 | `ModelGateway.java:35` 直接把 `getMessages()` 交给 `CompletionRequest`；`NodeMessages.java:31` 用 `Lists.newArrayList()`（= `java.util.ArrayList`，core-ng `Lists.java:10-12`）；`RunBudgetLifecycle.java:56-64` 对 `ArrayList` 直接 `set(0, ...)`；`CliAgent.java:309` 无条件注册该 lifecycle。 | 在 §9 的 `system_prefix_stable` 口径里显式排除 `runBudget != null` 的会话，或把预算块移出 `system`（改成 user-side 提醒/独立消息）；二者选一并在 G1 处写明「除 run budget 外」。 |
| **R-09** | S3 | 事实性小误差：C2 的「2×3 次 git 子进程」实际是主 Agent 构建时 3 次；第二份 `constructPromptSection` 只在子 Agent 构建时才执行 `inject()`（`AgentBuilder.java:404-413`）。P1a 验收判据写「实测 `memory_snapshot_tokens` 1.5k–2.5k」，但 P1a 尚无快照，应改测旧 `<memories>` 块 / `loadSnapshot()` 输出。§6.3 的 `AgentFork` 位于 `core-ai-cli`（`ai.core.cli.utils.AgentFork`），不在 `core-ai`。 | `CliAgent.java:108,118,128,435-457`；`AgentBuilder.java:404-413`；`AgentFork.java` 实际路径。 | 修正文字与验收口径，避免实施时按错误基线验收。 |
| **R-10** | S3 | `DesktopSessionTools` 之外，`RunBudget` 是第二个会在请求侧改写 system 的组件；§2 的「现状缺口」应把它列为独立缺口（C7），否则 P1b 的「系统 100% 稳定」验收会被它打穿。 | 同 R-08。 | 在 §1.3 增补 C7，并决定是否纳入 P1a（建议纳入评估，至少加指标口径）。 |

**对 D1–D8 的评审态度**

- D1（复用 `memory_compress`）：同意，源码保护链完整，是当前约束下的最优形态。
- D2（全下沉）：机制上成立，但需先解决 R-07 的信任来源；建议保留「模型不得自行提升信任」的硬约束。
- D3（首条 USER 的 `Content[0]`）：形态本身可接受，但必须先落实 R-01 的统一文本访问契约；否则退 `Content[last]`。
- D4（episodes 收缩）：同意方向，预算改为 token 口径（R-02）。
- D5（显式缓存提示）：同意「默认关闭 + 探针后放量」；`tools[].cache_control` 经 LiteLLM 是否透传属于 U1 的一部分，探针应覆盖。
- D6（git status 移出、日期保留）：同意拆分；子 Agent 失去自动 git 状态需要在文档中写明并让用户确认。
- D7（延迟迁移）：方向同意，但 R-06 未解决前不能视为可实施。
- D8（TTL delta）：同意 append-only；需补「undo 后重置」与「delta 自描述」。

**评审结论**：设计方向与 D1–D8 推荐值总体成立，但 **R-01、R-02 属于实施前必须闭合的 S1**；R-03–R-08 需在 P1a/P1b 的文件级落点中补齐。当前状态保持 `DRAFT`，待用户对 D2/D3/D5/D4/D6/D8 拍板并完成上述修订后，才进入实现。

| 日期 | 评审人 | 评审项 / 结论 | 状态 |
| --- | --- | --- | --- |
| 2026-12-10 | 主 agent（全文对源码） | 已核实 C1/C3/C4/C5/C6、D1、压缩后 system 复用、ACP resume 复用；提出 R-01–R-10（S1×2、S2×6、S3×2） | REVIEW_DONE |
