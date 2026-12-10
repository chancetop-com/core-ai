# Decision 模型多模态（视频 / 图片 / 音频 / 文档）Input 技术设计

> 状态：已实现（2026-12-09）。dev E2E（镜像 2.0.469）与 UAT 验收（2026-12-10，latest 镜像）均已通过：纯文本回归、图片/视频/音频/PDF block、能力感知路由、审计脱敏、白名单与负向用例、开关回滚全部实测。UAT/Prod 的 `decisionMultimodalEnabled` 仍为默认关闭；已发布 CLI 2.0.105 的端到端验收已补测通过（视频 block → `gemini-decision-1`，`has_fire` noul=0.9087）。
> 日期：2026-12-09
> 范围：`core-ai`（Decision SPI、Provider 适配器、`DecideTool`、`ToolCall`/`ToolExecutor` Trace 脱敏、模型目录能力读取）+ `core-ai-api`（Gateway 模型、Hub 决策模型与系统设置 DTO）+ `core-ai-server`（网关决策端点、校验、能力声明与路由、审计脱敏、灰度开关）+ `core-ai-cli`（Hub 决策模型目录、`CliAgent`/`LocalToolRuntime` 描述文案与 `tool describe decide` 展示）
> 关联文档：[design-decision-model-provider.md](design-decision-model-provider.md)、[note-trace-ingest-byte-budget.md](note-trace-ingest-byte-budget.md)
> 一句话结论：**在现有 `DecisionProvider` SPI 与 `POST /api/gateway/v1/decisions` / `DecideTool` 上新增与 `state` 互斥共存的标准 `input` content blocks（已拍板 D1–D6 全选 A：P0 仅支持公开/签名 HTTPS URI 与 Gemini Files API URI，严控体积与入参安全），配合模型级多模态能力声明、能力感知默认路由、Tool 级 Trace 脱敏与审计 path 短哈希摘要，以零破坏向后兼容的方式打通 Google Gemini Decision 1 多模态决策。**

---

## 1. 需求原文与背景

### 1.1 用户需求原文

> 用户问：decision 模型（Google Gemini Decision 1）是否支持视频？Core AI 怎么支持？
> 已确认：上游 Google Decisions API 支持多模态 input；Core AI 当前**只支持文本**。现在要出一份设计，把多模态 input 打通。

### 1.2 背景与目标

Core AI 已将决策模型（System One 家族 + Google Gemini Decision 1）作为独立于 Chat LLM 与 Media 模型的第三类模型能力接入（见 `docs/cn/design-decision-model-provider.md:3`），当前覆盖：

- 上游适配器：`SystemOneDecisionProvider`（Azure Foundry / TypeSafe Jev / OpenRouter）与 `GeminiDecisionProvider`（Google Decisions API）；
- 网关端点：`POST /api/gateway/v1/decisions` 与模型发现 `GET /api/hub/decision-models`；
- Agent 工具：`DecideTool`（`decide`）与 CLI/Desktop 的 `CoreAiGatewayDecisionProvider`。

Google `gemini-decision-1` 的核心差异化能力之一是在**单次 prefill 前向传播中对视频、图片、音频、PDF 文档及混合文本并行回答最多 1,000 个结构化问题（`noul`/`choice`/`score`）且输出 token 恒为 0**。但 Core AI 当前全链路把共享输入钉死为纯字符串 `state`，导致视频/图片/音频/文档输入无法进入 `GeminiDecisionProvider`。

**本设计目标：**
1. 打通 `DecideTool` / `CoreAiGatewayDecisionProvider` / `POST /api/gateway/v1/decisions` / `GatewayDecisionProvider` / `GeminiDecisionProvider` 的多模态 `input` 链路（覆盖 `text` / `image` / `audio` / `video` / `document` 五类 content block）；
2. 保证现有只传 `state` 的外部 API、Java SPI 内部调用方（`QualityDecisionGateway`、`TodoCompletionGuard`、`GatewayDecisionProbe`）与老版本 CLI **100% 向后兼容**；
3. 在不突破 core-ng 请求体上限（10 MB）与 trace ingest 字节预算（单 span ≤ 1 MB、队列 ≤ 64 MB）的前提下，补齐校验、入参侧 URL 安全与合规审计、审计/Trace 脱敏、能力感知路由、多模态 usage 透出与灰度回滚机制。

**非目标（P0 不做）：**
- 不引入新的问题类型（如 `box` 框选检测）；`DecisionType` 维持 `noul` / `choice` / `score`；
- 不在 P0 由 Core AI 网关代为接收/转存本地大视频到 Google Files API（作为 P2 演进项，见 D6）；
- 不复用基于 `CHAT_COMPLETIONS` 的 `GeminiVideoUnderstandingService` 作为决策传输底座。

---

## 2. 现状核查

以下逐条核查当前代码与环境事实，明确标注 `file:line` 与核实状态：

| # | 核查点 | 代码位置（`file:line`） | 核实结论 | 状态 |
|---|---|---|---|---|
| 1 | `DecisionRequest` 载体 | `core-ai/src/main/java/ai/core/decision/DecisionRequest.java:11-20` | `record DecisionRequest(String model, String state, List<DecisionQuestion> questions)`；第 13 行校验 `if (state == null) throw new IllegalArgumentException("decision state is required")`。无任何 content block 表达。 | **已核实** |
| 2 | `GeminiDecisionProvider` 构造与注释 | `core-ai/src/main/java/ai/core/decision/GeminiDecisionProvider.java:9-15,18,23-25,46-53` | 第 18 行 `extends SystemOneDecisionProvider`；第 23-25 行通过 `"x-goog-api-key"` + 自定义 `path` 构造；第 46-53 行 `body()` 仅执行 `body.put("input", request.state())`。**注意精确区分两处注释**：第 10 行类 Javadoc 写着 `the shared context is {@code input} and must be text`（**已过时，需修正**）；第 49 行行内注释已写 `// Google rejects a JSON object or array here: input is text or typed content blocks`，但第 50 行代码仍只发字符串 `state`。 | **已核实** |
| 3 | 网关决策控制器入参解析 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayDecisionController.java:71-79,129-133` | `decisionRequest(byte[])` 仅读取 `model` / `state` / `questions`；`state(Object)` 第 129-133 行对非字符串调用 `GatewaySupport.jsonText(value)` 转为 JSON 文本。外部传入的 `input` content block 数组**不被接受、也不会透传**。 | **已核实** |
| 4 | `DecideTool` 参数与超时 | `core-ai/src/main/java/ai/core/tool/tools/DecideTool.java:47,92-99,236-238,258-262` | 第 47 行 `MAX_STATE_LENGTH = 64_000`；第 92-99 行强制校验 `state` 非空且长度 ≤ 64,000；第 258-262 行仅声明 `state`(required) / `questions`(required) / `model`；第 236-238 行 `getTimeoutMs()` 固定返回 `60_000L`（60 秒）。另核实 `SystemOneDecisionProvider.java:26` 的 `REQUEST_TIMEOUT` 同样固定为 60 秒。 | **已核实** |
| 5 | 网关 Provider 与 CLI/Desktop 路径 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayDecisionProvider.java:22-70`<br>`core-ai/src/main/java/ai/core/decision/CoreAiGatewayDecisionProvider.java:16,37-43,60-71`<br>`core-ai/src/main/java/ai/core/decision/SystemOneDecisionProvider.java:70-72,119-125` | `GatewayDecisionProvider` 实现 `DecisionProvider`，按 `routingEngine.route(request.model(), GatewayEndpointType.DECISION)` 路由并缓存上游适配器。`CoreAiGatewayDecisionProvider` **直接继承 `SystemOneDecisionProvider`**，指向 `/decisions`（网关 `/api/gateway/v1/decisions`）。**关键约束（R-01）**：父类 `SystemOneDecisionProvider.body(DecisionRequest)` 当前为 `private`（第 119 行），子类无法覆写；必须在父类引入 `protected Map<String, Object> requestBody(DecisionRequest)` 钩子（详见 §5.4-3、ADR-07），由 `CoreAiGatewayDecisionProvider` 覆写透传 `input` blocks。 | **已核实** |
| 6 | 审计与 Trace 字节预算 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayCallAuditService.java:118-129`<br>`core-ai-server/src/main/java/ai/core/server/hub/HubCallAuditService.java:31,54-55`<br>`core-ai/src/main/java/ai/core/tool/ToolExecutor.java:157,163,167,211,319-328`<br>`core-ai/src/main/java/ai/core/telemetry/AgentTracer.java:176-178`<br>`core-ai-server/src/main/java/ai/core/server/trace/spi/LocalSpanProcessor.java:44-46`<br>`docs/cn/note-trace-ingest-byte-budget.md:39,46` | `GatewayCallAuditService.decisionArguments()` 第 122 行直接调用 `request.state().getBytes(...)`，`input`-only 请求（`state == null`）会 NPE → 500（R-02），必须按 `state != null` 判空并改为模态摘要；`HubCallAuditService` 对 `argumentsJson` 计算 SHA-256 并截断至 512 字符。**Trace 落点约束（R-03）**：`AgentTracer.traceToolCall()` 第 176-178 行是所有工具共用的 span 写入点，且 `ToolExecutor.traceToolSpan()`（第 324-328 行）当前只收 `FunctionCall`、未传 `ToolCall`（但其 3 处调用点第 163/167/211 行均持有 `ToolCall`）。`LocalSpanProcessor` 强制执行单 span 上限 `MAX_SPAN_BYTES = 1 MB`、队列上限 `INGEST_QUEUE_MAX_BYTES = 64 MB`。因此需在 `ToolCall` 新增 `sanitizeTraceArguments(String)` 扩展点并经 `ToolExecutor` 接入（见 ADR-05）。 | **已核实** |
| 7 | Decision 问题类型 | `core-ai/src/main/java/ai/core/decision/DecisionType.java:10-13` | 仅 `NOUL("noul")` / `CHOICE("choice")` / `SCORE("score")`，无 `box`。 | **已核实** |
| 8 | 现有视频理解服务 | `core-ai-server/src/main/java/ai/core/server/domain/GeminiVideoUnderstandingService.java:24,74-114` | 路由走 `GatewayEndpointType.CHAT_COMPLETIONS`（第 76 行），调 `:generateContent` 输出自由文本（第 110 行），强耦合 `UnderstandVideoTool.AttachmentOwner` 与 `GeminiFileService`。**不能直接复用作决策传输底座**（仅其中 `GeminiFilesClient` 可作为未来 P2 Files API 上传的参考）。 | **已核实** |
| 9 | 网关媒体类型检测与模型能力字段 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayProxyAttemptSupport.java:46-51,179-210`<br>`core-ai-server/src/main/java/ai/core/server/domain/GatewayModelConfig.java:38-42` | `GatewayProxyAttemptSupport` 已按 `supportsVision` 过滤携带 `image_url` / `input_image` / `image` / `video` / `video_url` 的请求。`GatewayModelConfig` 已有 `supportsVision` / `supportsVideo` / `supportsFile`，仅缺 `supportsAudio`（现有 `acceptsAudioReference` 专用于视频生成参考音轨，语义不同）。且 `PgGatewayModelStore.java:17-30` 使用 PostgreSQL JSONB 文档存储（`app.gateway_model`），新增可选字段**无需 DDL 迁移**。 | **已核实** |
| 10 | 网关 HTTP 请求体传输上限 | `core-ai-server/src/main/java/ai/core/server/media/MaskImage.java:18-20`<br>`core-ai-server/src/main/java/ai/core/server/speech/SpeechTranscriptionController.java:33-35`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayAudioController.java:40` | core-ng 传输层默认 `maxEntitySize` 为 **10 MB**（含整包 JSON/multipart）。由于 base64 膨胀约 4/3，超过 ~7 MB 的原始媒体无法以 inline base64 通过网关（会在到达 Controller 前被传输层 413 拒绝）。 | **已核实** |
| 11 | 现有 SSRF 防护与内部 Java 调用方 | `core-ai-server/src/main/java/ai/core/server/gateway/GatewayNetworkGuard.java:9-63`<br>`core-ai-server/src/main/java/ai/core/server/quality/QualityDecisionGateway.java:55`<br>`core-ai/src/main/java/ai/core/agent/todo/TodoCompletionGuard.java:164`<br>`core-ai-server/src/main/java/ai/core/server/gateway/GatewayDecisionProbe.java:31` | `GatewayNetworkGuard` 已实现 DNS 解析与私网/环回/链路本地/多播/ULA IPv6 (`fc00::/7`)/CGNAT (`100.64.0.0/10`) 拦截。内部已有 3 处非网关 Java 调用方直接 `new DecisionRequest(model, state, questions)`，必须保持 3 参构造向后兼容。 | **已核实** |
| 12 | 模型目录 `supported_endpoints` 元数据 | `core-ai/src/main/resources/model_prices_and_context_window.json:101607-101639`<br>`core-ai/src/main/java/ai/core/llm/LLMModelContextRegistry.java:72-120`<br>`core-ai-server/src/main/java/ai/core/server/gateway/DecisionProviderAdapterFactory.java:41`<br>`Makefile:68-77` | JSON 中 `"gemini/gemini-decision-1"` 写 `"supported_endpoints": ["/v1/decisions"]`，同时带有 `"supported_modalities": ["text", "image", "audio", "video"]` 及 `supports_vision`/`supports_video_input`/`supports_audio_input`/`supports_pdf_input = true`。核实 `LLMModelContextRegistry` **完全不读 `supported_endpoints`**（也暂未读 `supports_audio_input`）；实际路径由 `DecisionProviderAdapterFactory.java:41` 硬编码为 `"/v1beta/decisions"`；且 `Makefile:68-77` 的 `update-model-context` 直接覆盖该文件。 | **已核实** |
| 13 | UAT 注册配置与集群探针证据 | 代码侧支持：`DecisionProviderAdapterFactory.java:23,41,48,63-65,73`、`GatewayProviderService.java:406`、`GeminiDecisionProviderTest.java:44-45` | 代码侧已完整支持 `GEMINI_DECISIONS` 协议与 `input_tokens_by_modality` 响应样例。但 UAT 数据库当前行（`google-decision` / `gemini-decision-1` priority 200；`azure-decision` / `decision-1` priority 100）及 UAT pod 实测公开 MP4 URI 返回 HTTP 200 与本机直连报 `User location is not supported for the API use`，**本设计会话未直接连接 UAT 库或执行集群探针，沿用主 agent 提供的实测证据**。 | 代码侧**已核实**；UAT 线上数据与实测**未在本会话独立复测**（引自主 agent 实测记录） |

---

## 3. 上游契约（Google Gemini Decisions API）

以下严格区分信息来源类型（**官方文档** / **厂商博客** / **实测探针** / **第三方镜像或 SDK 佐证**）；未能从官方文档页面逐字确认的项明确标注「未找到」并附检索词。

### 3.1 端点与基础配额

- **REST 端点**（官方文档 `https://aistudio.google.com/docs/decisions-api`、`https://aistudio.google.com/api-reference/decisions/create-decision`）：
  - `POST https://generativelanguage.googleapis.com/v1beta/decisions`（Beta 版本，认证头 `x-goog-api-key`）
- **模型**（官方文档 `https://aistudio.google.com/docs/models/gemini-decision-1`）：
  - `gemini-decision-1`，上下文窗口 **262,144 tokens（256K）**（含共享 `input` + 所有问题的 `instructions`/`criteria`）；单请求最多 **1,000 个独立问题**并行评估。
- **典型延迟**（厂商博客 `blog.google`）：纯文本典型端到端延迟约 150–250 ms；视频/音频等大媒体受外部抓取与解码影响，无固定 SLA 数值（官方文档未公布视频端到端延迟上限）。

### 3.2 `input` 顶层类型与 Content Blocks Schema

**顶层类型**（官方文档 `https://aistudio.google.com/api-reference/decisions/create-decision`）：
- `input`：**必填且不能为空**（`string | Content | Content[]`）。
- `Content` 为 5 种联合类型：`TextContent | ImageContent | AudioContent | VideoContent | DocumentContent`。

| Block `type` | 核心字段 | 可选处理参数 | 来源与核实度 |
|---|---|---|---|
| `text` (`TextContent`) | `type: "text"`, `text: string` | 无 | 官方文档 **已核实** |
| `image` (`ImageContent`) | `type: "image"`, `data`（base64）或 `uri`, `mime_type` | `resolution`: `"low" \| "medium" \| "high" \| "ultra_high"` | 官方文档 **已核实**；`ultra_high` 另有 2026-12-09 集群实测（§11.2 第 2 项） |
| `audio` (`AudioContent`) | `type: "audio"`, `data`（base64）或 `uri`, `mime_type` | `processing`: `{"type": "static", "start_offset": "10.5s", "end_offset": "30s"}` | 官方文档 **已核实** |
| `video` (`VideoContent`) | `type: "video"`, `data`（base64）或 `uri`, `mime_type` | `resolution`（见下说明）<br>`processing`: `{"type": "static", "start_offset": "10s", "end_offset": "45s", "fps": 1, "content_layers": [...]}` | 官方文档 **已核实**（见下方细节与未完全核实项） |
| `document` (`DocumentContent`) | `type: "document"`, `data`（base64）或 `uri`, `mime_type` (`application/pdf`) | `processing.page_options` / `content_layers`（如 `["page_image"]`、`["page_text"]`；默认同时发送渲染页图与提取文本） | 官方文档 **已核实** |

**Video `processing` 字段关键原文摘录与核实细节**（官方文档 `https://aistudio.google.com/api-reference/decisions/create-decision`、`https://aistudio.google.com/docs/decisions-api`）：
- `processing.type`：静态视频分析设为 `"static"`。
- `start_offset` / `end_offset`：十进制秒数 + `"s"` 后缀（如 `"10.5s"`、`"1200s"`）；`start_offset >= 0` 且 `end_offset > start_offset`。`end_offset` 超过视频总长时自动截齐到片尾；`start_offset` 超过片长时上游返回 `400 INVALID_ARGUMENT`。模型仅处理并计费裁剪区间。
- `fps`：视频抽帧密度，默认 `1 fps`，有效范围 `(0, 24]`。
- `content_layers`：可选字符串枚举数组，按层抽取并计费（视频/音频如 `"frames"` / `"audio"` / `"transcript"`；PDF 文档如 `"page_image"` / `"page_text"`）。
- **`name` 字段（部分未核实）**：检索词 `site:aistudio.google.com "VideoContent" "name" "resolution" "processing" "mime_type" "uri" "data"` 仅在 GenAI SDK / Interactions schema（GitHub 源码引用）中看到 `VideoContent.name` 作为可选资源标识；在 `aistudio.google.com/api-reference/decisions/create-decision` 页面中未能逐字核实 Decisions API 是否接受/忽略每个 block 上的 `name` 字段。**本设计在 P0 对 `name` 不作强制依赖，仅在透传白名单中待 UAT 探针确认后决定是否放行（见 §11）**。
- **`VideoContent.resolution` 不支持 `ultra_high`（2026-12-09 集群实测收敛）**：视频块只接受 `low | medium | high`；发 `ultra_high` 上游返回 `400 media resolution ULTRA_HIGH is not supported for video content; supported levels are LOW, MEDIUM, HIGH`。`ImageContent` 接受 `low | medium | high | ultra_high`（实测 `high` / `ultra_high` 均 200，image token 分别为 1080 / 2166）。因此本地校验白名单按块类型拆分：image 4 档、video 3 档（`DecisionInputBlock.IMAGE_RESOLUTIONS` / `VIDEO_RESOLUTIONS`）。

### 3.3 媒体来源、MIME 白名单与体积上限

| 维度 | 官方规范 | 来源 |
|---|---|---|
| 支持的来源 | 1. Inline base64 (`data`)<br>2. **Files API URI** (`file.uri`，含通过 `files:register` 注册的 GCS 文件)<br>3. **公开或签名 HTTPS URL** (`uri`) | 官方文档 `decisions-api` **已核实** |
| 明确**不支持**的来源 | **不支持公开 YouTube URL**；**不支持原生 `gs://` URI**（需先经 Files API 注册或提供签名 HTTPS URL） | 官方文档 `decisions-api` **已核实** |
| 体积上限 | - Inline base64：单请求总计上限 **100 MB**，其中 PDF 上限 **50 MB**<br>- 外部 HTTPS URL：单个文件上限 **15 MB**<br>- Files API URI：未在 `decisions-api` 页面单独列出数值（检索词 `site:aistudio.google.com/docs/decisions-api "Files API" "2 GB" OR "size limit"` **未找到**专属数值；Gemini Files API 通用上限为 2 GB） | 官方文档 `decisions-api` **已核实**（Files API 专属上限标注未找到） |
| MIME 要求 | **必须显式提供与实际文件一致的 `mime_type`**；拒绝泛化类型如 `application/octet-stream`，且 MIME 必须与 block `type` 匹配 | 官方文档 `decisions-api` **已核实** |
| 支持的 Image MIME | `image/png`, `image/jpeg`, `image/webp`, `image/heic`, `image/heif`, `image/gif`, `image/bmp`, `image/tiff` | 核心前 5 项官方文档直接确认；完整列表见 `decisions-api` 文档镜像摘要 |
| 支持的 Audio MIME | `audio/wav`, `audio/mp3`, `audio/mpeg`, `audio/aiff`, `audio/aac`, `audio/ogg`, `audio/flac`, `audio/m4a`, `audio/opus`, `audio/webm`, `audio/l16`, `audio/alaw`, `audio/mulaw` | `decisions-api` 文档摘要 |
| 支持的 Video MIME | `video/mp4`, `video/mpeg`, `video/mov`, `video/avi`, `video/webm`, `video/wmv`, `video/x-flv`, `video/3gpp`（另见 `video/quicktime`） | `decisions-api` 文档摘要 |
| 支持的 Document MIME | `application/pdf` | 官方文档 **已核实** |

### 3.4 Question `instructions` 与空值约束

- `questions.<id>.instructions`：**仅接受纯文本（text-only）且不能为空**，不能把图片/视频/音频块塞入单个问题的 `instructions` 中；所有多模态资产必须放在共享 `input` 中（官方文档 `decisions-api` **已核实**）。
- `input`：**必填且不能为空**（官方文档 `decisions-api` **已核实**）。

### 3.5 计费口径与 `usage` 响应形状

- **统一定价**（官方文档 `https://aistudio.google.com/docs/models/gemini-decision-1` 与 `ai.google.dev/gemini-api/docs/pricing`）：
  - Paid Tier 输入：**$0.10 / 1M input tokens**（text / image / audio / video / PDF 统一单价）；
  - 输出：**$0（output tokens 恒为 0）**；
  - 共享 `input` 无论带多少问题（最多 1,000 个）**只计费一次**，每个额外问题仅增加其自身 `instructions` 与 `criteria` 的少量文本 token。
- **模态 token 归类**（官方文档 `decisions-api` + **UAT 集群实测探针**）：
  - 文本与 PDF 提取文本 → `text` tokens；
  - 图片、**视频抽帧（video frames）**、PDF 渲染页图 → `image` tokens；
  - 音频与**视频音轨** → `audio` tokens。
- **响应 `usage` 形状**（仓库既有测试夹具 `GeminiDecisionProviderTest.java:44-45` + UAT 实测探针）：
  ```json
  "usage": {
    "total_tokens": 1824,
    "total_input_tokens": 1824,
    "total_output_tokens": 0,
    "input_tokens_by_modality": [
      {"modality": "text", "tokens": 64},
      {"modality": "image", "tokens": 1500},
      {"modality": "audio", "tokens": 260}
    ]
  }
  ```

### 3.6 区域限制对部署与探针的影响

- 官方文档 `https://ai.google.dev/gemini-api/docs/available-regions`：Gemini API 按**出口公网 IP 的 Geo-IP** 校验区域，中国大陆、香港等地区不在支持列表中，发起请求会被拒并返回 HTTP 400 `FAILED_PRECONDITION: User location is not supported for the API use`。
- **实测探针验证**（引自主 agent 实测记录）：开发者本机直连被拒；UAT 集群 Pod（出口位于受支持区域）内直连 `POST https://generativelanguage.googleapis.com/v1beta/decisions` 携带公开 MP4 URI 成功返回 HTTP 200 与 `input_tokens_by_modality`。
- **工程含义**：
  1. UAT / Prod 运行 `core-ai-server` 的节点出口 IP 必须位于 Gemini API 支持区域（或经合规支持区域出口代理）；
  2. 所有多模态 live 探针与发布验收测试**必须在集群内 Pod 执行**，不能以开发者本机直连失败误判为代码或网关故障。

---

## 4. 候选方案与对比

| 维度 | 方案 A：复载 `state` 嗅探 | 方案 B：新增独立端点与工具 | **方案 C（推荐）：统一契约新增互斥 `input`（P0 URI-only）** | 方案 D：方案 C + 网关代收大文件/转存 Files API |
|---|---|---|---|---|
| **核心做法** | 不改 `DecisionRequest` 签名，把 content blocks 序列化成 JSON 字符串塞进 `state`，适配器嗅探 JSON 数组结构 | 新增 `POST /api/gateway/v1/decisions/multimodal` 与 `decide_multimodal` 工具 | 保留 `state` 不变，同端点/同工具新增互斥 `input` content blocks；P0 仅放开 HTTPS/Files API URI；加模型能力标记与能力感知默认路由 | 在方案 C 基础上放开网关 `maxEntitySize` 或新增 multipart 上传，服务端自动上传 Google Files API 并维护缓存/生命周期 |
| **API 清晰度与无歧义性** | ❌ **差**：System One `state` 本就允许业务 JSON 数组（如订单列表），嗅探易误判 | ⚠️ 中：端点与工具分裂，混合文本+图片需切换接口 | ✅ **高**：与 Google 原生 `input` 语义对齐，`state` 与 `input` 互斥无歧义 | ✅ 高，但增加上传状态管理复杂度 |
| **向后兼容性** | ✅ 高 | ✅ 高 | ✅ **100% 兼容**：老调用方（HTTP/Java/CLI）零改动 | ✅ 高 |
| **体积 / 内存 / Trace 风险** | ❌ 高：大 base64 易打爆 10 MB `maxEntitySize` 与 1 MB `MAX_SPAN_BYTES` | ⚠️ 中：仍需单独解决体积与脱敏 | ✅ **极低**：URI 请求体 < 10 KB，不触碰 10 MB 传输上限，脱敏后审计 < 512 B、span 远小于 1 MB | ❌ **高**：需全局调大请求体、处理大文件流式上传与 48h Files API GC/配额 |
| **多供应商治理** | ❌ 弱：非 Gemini 易把 JSON blocks 当普通文本静默降级 | ⚠️ 中：需重复维护路由与审计 | ✅ **强**：协议 + 模型能力双层守卫，默认路由能力感知，显式错配明确 400 | ✅ 强 |
| **改造范围与工期** | 小（但技术债极高） | 中（重复代码多） | ✅ **中（可控，聚焦 4 模块，无 DB DDL 迁移）** | 大（涉及存储/上传/缓存/配额/GC，跨度大） |
| **后续演进能力** | 差（死胡同） | 差（长期维护两套） | ✅ **优**：天然可平滑演进至方案 D（P1 小图 inline / P2 Files API 代传） | 终态，但 P0 过度设计 |

**选型结论：采用方案 C（统一契约新增互斥 `input`，P0 URI-only + 能力感知路由 + 脱敏守卫）**；将「小体积 inline base64」与「服务端代传 Files API」保留为可插拔的 P1/P2 演进项（见 D1、D6）。

---

## 5. 推荐方案详细设计

### 5.1 领域数据结构（`core-ai` — `ai.core.decision`）

遵循仓库约束（`AGENTS.md`：Java 21 不可变 `record`、非 core-ng Entity/View，不使用裸 `Object` 字段）。

#### 1) 新增 `DecisionInputBlock`（sealed interface 或不可变 record）

推荐使用 `sealed interface DecisionInputBlock`（或带 `BlockType` 枚举的不可变 `record`），清晰表达 5 种内容块，彻底杜绝非法字段组合：

```java
public sealed interface DecisionInputBlock permits
        DecisionInputBlock.Text,
        DecisionInputBlock.Image,
        DecisionInputBlock.Audio,
        DecisionInputBlock.Video,
        DecisionInputBlock.Document {

    String type(); // "text" | "image" | "audio" | "video" | "document"

    record Text(String text) implements DecisionInputBlock { ... }

    record Image(String uri, String data, String mimeType, String resolution) implements DecisionInputBlock { ... }

    record Audio(String uri, String data, String mimeType, MediaProcessing processing) implements DecisionInputBlock { ... }

    record Video(String uri, String data, String mimeType, String resolution, MediaProcessing processing) implements DecisionInputBlock { ... }

    record Document(String uri, String data, String mimeType, DocumentProcessing processing) implements DecisionInputBlock { ... }

    record MediaProcessing(String type, String startOffset, String endOffset, Double fps, List<String> contentLayers) { ... }

    record DocumentProcessing(List<String> pageOptions) { ... }
}
```

- 构造器内做基础不变量校验：
  - `Text`: `text` 非空且非 blank；
  - `Image` / `Audio` / `Video` / `Document`: `uri` 与 `data` **严格互斥且二选一**；`mimeType` 非空且属于该模态白名单；
  - `MediaProcessing`: `type` 为空时默认 `"static"`，非空时仅允许 `"static"`；`startOffset` / `endOffset` 满足 `^\d+(\.\d+)?s$` 且 `end > start`；`fps` 在 `(0, 24]`。

#### 2) 扩展 `DecisionRequest`（向后兼容重载）

位置：`core-ai/src/main/java/ai/core/decision/DecisionRequest.java:11-20`

```java
public record DecisionRequest(String model, String state, List<DecisionInputBlock> inputs,
                              List<DecisionQuestion> questions) {
    public DecisionRequest {
        boolean hasState = state != null;
        boolean hasInputs = inputs != null && !inputs.isEmpty();
        if (!hasState && !hasInputs) {
            throw new IllegalArgumentException("decision state or input is required");
        }
        if (hasState && hasInputs) {
            throw new IllegalArgumentException("decision state and input are mutually exclusive");
        }
        if (questions == null || questions.isEmpty()) {
            throw new IllegalArgumentException("decision questions are required");
        }
        inputs = hasInputs ? List.copyOf(inputs) : null;
        questions = List.copyOf(questions);
    }

    /** 兼容既有纯文本/JSON 构造方（QualityDecisionGateway、TodoCompletionGuard、GatewayDecisionProbe、单测） */
    public DecisionRequest(String model, String state, List<DecisionQuestion> questions) {
        this(model, state, null, questions);
    }

    public static DecisionRequest ofInputs(String model, List<DecisionInputBlock> inputs,
                                           List<DecisionQuestion> questions) {
        return new DecisionRequest(model, null, inputs, questions);
    }

    public boolean hasInputs() {
        return inputs != null && !inputs.isEmpty();
    }

    public boolean hasMediaBlocks() {
        return hasInputs() && inputs.stream().anyMatch(b -> !(b instanceof DecisionInputBlock.Text));
    }

    public Set<String> requiredModalities() { ... } // 返回 {"text","image","audio","video","document"} 子集

    public DecisionRequest withModel(String model) {
        return new DecisionRequest(model, state, inputs, questions);
    }
}
```

#### 3) 扩展 `DecisionUsage`（Q8：透出 `input_tokens_by_modality`）

位置：`core-ai/src/main/java/ai/core/decision/DecisionUsage.java:6`

```java
public record DecisionUsage(int inputTokens, int outputTokens, Map<String, Integer> inputTokensByModality) {
    public DecisionUsage {
        inputTokensByModality = inputTokensByModality == null || inputTokensByModality.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(inputTokensByModality));
    }

    public DecisionUsage(int inputTokens, int outputTokens) {
        this(inputTokens, outputTokens, Map.of());
    }
}
```

- `GeminiDecisionProvider.usage(Object)`（`GeminiDecisionProvider.java:40-44`）解析上游 `input_tokens_by_modality` 数组（`[{"modality":"text","tokens":64}, ...]`）写入有序 `Map<String, Integer>`；
- `SystemOneDecisionProvider.usage(Object)`（`SystemOneDecisionProvider.java:222-225`）继续走 2 参构造（`Map.of()`），零改动；
- 响应序列化层（`GatewayDecisionController.json()` 与 `DecideTool.render()`）仅在 `inputTokensByModality` 非空时追加 `"input_tokens_by_modality"` 字段（对象形式 `{"text":64,"image":1500,"audio":260}`，或保留列表形式——详见下方契约示例），文本调用响应形状零变化。

#### 4) 扩展 `DecisionModelHint`（Q7）

位置：`core-ai/src/main/java/ai/core/decision/DecisionModelHint.java:8`

```java
public record DecisionModelHint(String modelId, String displayName, String providerName,
                                String upstreamModel, List<String> inputModalities) {
    public DecisionModelHint {
        inputModalities = inputModalities == null || inputModalities.isEmpty()
                ? List.of("text")
                : List.copyOf(inputModalities);
    }

    public DecisionModelHint(String modelId, String displayName, String providerName, String upstreamModel) {
        this(modelId, displayName, providerName, upstreamModel, List.of("text"));
    }
}
```

---

### 5.2 网关 JSON 契约示例（Q1）

端点保持不变：`POST /api/gateway/v1/decisions`（`GatewayModule.java:207`）。

#### 场景 A：既有 `state` 请求（100% 向后兼容）

```json
{
  "model": "decision-1",
  "state": {"message": "checkout is down"},
  "questions": {
    "urgent": {"type": "noul", "instructions": "Is this an urgent outage?"}
  }
}
```

#### 场景 B：新增多模态 `input` 请求（视频 + 文本上下文）

- `input` 接受：
  1. `Content[]`（推荐标准形态，1..N 个 typed content block）；
  2. 单个 `Content` 对象（网关自动归一化为单元素 `List<DecisionInputBlock>`）；
  3. 字符串（兼容 Google 原生 `input: "plain text"` 习惯，**统一归一化为单条 `DecisionInputBlock.Text`**，不回落为 `state`，消除语义二义性，见 R-11）。
- **`state` 与 `input` 严格互斥**：同传或同缺均返回 HTTP 400。

```json
{
  "model": "gemini-decision-1",
  "input": [
    {
      "type": "text",
      "text": "Product unboxing video submitted for warranty claim #WC-9012."
    },
    {
      "type": "video",
      "uri": "https://cdn.example.com/claims/wc-9012-unbox.mp4",
      "mime_type": "video/mp4",
      "resolution": "low",
      "processing": {
        "type": "static",
        "start_offset": "5s",
        "end_offset": "45s",
        "fps": 1
      }
    }
  ],
  "questions": {
    "shows_damage": {
      "type": "noul",
      "instructions": "Does the video clearly show physical damage to the product?",
      "criteria": {
        "true": "Visible crack, dent, or broken component on the product",
        "false": "Product appears intact or damage is not visible"
      }
    },
    "damage_severity": {
      "type": "score",
      "instructions": "Rate the severity of the visible damage.",
      "criteria": ["none", "cosmetic", "functional", "destroyed"]
    }
  }
}
```

#### 场景 C：网关成功响应（HTTP 200）

```json
{
  "model": "gemini-decision-1",
  "answers": {
    "shows_damage": {
      "type": "noul",
      "noul": 0.96
    },
    "damage_severity": {
      "type": "score",
      "score": 2.15,
      "legend": {"0": "none", "1": "cosmetic", "2": "functional", "3": "destroyed"},
      "probabilities": {"0": 0.01, "1": 0.12, "2": 0.58, "3": 0.29},
      "confidence": 0.89
    }
  },
  "usage": {
    "input_tokens": 1824,
    "output_tokens": 0,
    "input_tokens_by_modality": {
      "text": 64,
      "image": 1500,
      "audio": 260
    }
  }
}
```

> 注：P0 **保持既有 `NOUL` 响应形状不变**（`GatewayDecisionController.java:160-161`、`DecideTool.java:220-221` 当前不输出 `noul.confidence`），不在本设计中夹带额外的对外响应契约变化（见 R-10、ADR-10）。

---

### 5.3 校验规则与错误码矩阵（Q3、Q4、Q9）

所有前置校验集中在共享校验器 `DecisionInputValidator`（`core-ai` 做结构/MIME/参数不变量校验）+ `GatewayDecisionInputGuard`（`core-ai-server` 做开关/入参侧 URL 防御/域名白名单/请求体上限校验），错误统一映射为 HTTP `400 Bad Request`（`BadRequestException(message, code)`）。

| 校验项 | 规则 | 错误码（`error.code`） | 错误提示文案示例 |
|---|---|---|---|
| 开关未开启 | `SystemSettings.decisionMultimodalEnabled != true` 且请求含媒体块 | `MULTIMODAL_DISABLED` | `multimodal decision input is currently disabled` |
| `state` / `input` 互斥 | 两者皆空 | `BAD_REQUEST` | `decision state or input is required` |
| `state` / `input` 互斥 | 两者同时存在 | `BAD_REQUEST` | `decision state and input are mutually exclusive; provide only one` |
| `input` 空数组 | `input: []` | `BAD_REQUEST` | `decision input must contain at least one content block` |
| 块数量上限 | 总块数 > 16；视频块 > 4；图片块 > 10；音频块 > 4；文档块 > 4 | `INPUT_LIMIT_EXCEEDED` | `decision input exceeds max block count (max 16 blocks, max 4 video blocks)` |
| 文本总长度 | `state` 或 `input` 内所有 `text` 块累计字符数 > `256_000`（网关）/ `64_000`（`DecideTool`） | `INPUT_LIMIT_EXCEEDED` | `decision text input exceeds max length` |
| 未知 block `type` | 不在 `{text, image, audio, video, document}` | `UNSUPPORTED_CONTENT_TYPE` | `unsupported decision input block type: <type>` |
| `data` / `uri` 互斥 | 媒体块同时传 `data` 与 `uri`，或两者皆空 | `INVALID_MEDIA_BLOCK` | `media block must specify exactly one of uri or data` |
| P0 禁用 inline `data` | D1=A：网关与 `DecideTool` 均永久/P0 拒绝任何非空 `data`（inline base64） | `INLINE_DATA_NOT_SUPPORTED` | `inline base64 data is not supported; provide a public/signed HTTPS URI or Gemini Files API URI` |
| 不支持的 URI 方案 | 非 `https://`（含 `http://`, `file://`, `data:`, `ftp://`） | `INVALID_MEDIA_URI` | `media uri must use https` |
| 明确拦截 `gs://` 与 YouTube | `gs://...` 或 host 匹配 `youtube.com` / `youtu.be` / `*.youtube.com` | `UNSUPPORTED_MEDIA_URI` | `Google Decisions API does not support gs:// or YouTube URLs; use a public/signed HTTPS URL or Gemini Files API URI` |
| 入参侧私网 / 非法地址拦截 | URI 含 `user:pass@`、host 无法解析、或本机 DNS 解析命中私网/环回/链路本地/CGNAT/ULA IPv6/metadata IP | `FORBIDDEN_MEDIA_URI` | `media uri resolves to a private or blocked network address` |
| 域名白名单（可选配置） | `decisionMultimodalAllowedUriHosts` 非空且 host 不在白名单内 | `FORBIDDEN_MEDIA_URI` | `media uri host is not in the allowed host list` |
| MIME 缺失/非法/错配 | 缺 `mime_type`、`application/octet-stream`、或 MIME 不属于该 block `type` 白名单 | `UNSUPPORTED_MIME_TYPE` | `unsupported mime_type '<mime>' for <type> block` |
| `processing` 参数非法 | `type != "static"`；`start_offset`/`end_offset` 格式非 `^\d+(\.\d+)?s$`；`end <= start`；裁剪时长 > 600s；`fps <= 0` 或 `fps > 24`；`video` 的 `resolution` 非 `{low, medium, high}`（`ultra_high` 上游不支持）；`image` 的 `resolution` 非 `{low, medium, high, ultra_high}` | `INVALID_PROCESSING_OPTION` | `invalid resolution option: unsupported resolution 'ultra_high' for video block; supported levels: low, medium, high` |
| 非多模态模型 / 非 Gemini 协议 | 显式指定的 `model`（或其 `decisionProtocol`）不支持请求中任一模态（Q4） | `MULTIMODAL_NOT_SUPPORTED` | `decision model '<model>' does not support <modality> input; use a multimodal decision model such as gemini-decision-1` |
| 省略 `model` 但无多模态候选 | 请求含媒体块、未指定 `model`，且网关无任何启用且支持该模态的 `DECISION` 模型 | `MULTIMODAL_NOT_SUPPORTED` | `no enabled decision model supports required modalities: <modalities>` |

**各模态 MIME 白名单（对齐 §3.3 官方文档）：**
- `image`: `image/png`, `image/jpeg`, `image/webp`, `image/heic`, `image/heif`, `image/gif`, `image/bmp`, `image/tiff`
- `audio`: `audio/wav`, `audio/mp3`, `audio/mpeg`, `audio/aiff`, `audio/aac`, `audio/ogg`, `audio/flac`, `audio/m4a`, `audio/opus`, `audio/webm`, `audio/l16`, `audio/alaw`, `audio/mulaw`
- `video`: `video/mp4`, `video/mpeg`, `video/mov`, `video/quicktime`, `video/avi`, `video/webm`, `video/wmv`, `video/x-flv`, `video/3gpp`
- `document`: `application/pdf`

> 注：规范化时将 `mime_type` 转为小写并去除分号后参数（如 `; charset=...`）；若 `video/quicktime` 在 UAT 实测中上游仅认 `video/mov`，在 `GeminiDecisionProvider` 内做轻量映射或按探针结果收敛白名单。

---

### 5.4 非 Gemini Provider 行为与路由能力判定（Q4、Q7）

#### 1) 模型级能力声明（`GatewayModelConfig` + `LLMModelContextRegistry`）

- 复用 `GatewayModelConfig` 既有字段（`GatewayModelConfig.java:38-42`）：
  - `supportsVision` → 对应 `image`
  - `supportsVideo` → 对应 `video`
  - `supportsFile` → 对应 `document`（PDF）
- 新增 1 个布尔字段（`GatewayModelConfig`、`GatewayModelRequest`、`GatewayModelView`、`GatewayModelService.apply/toView`、`LLMModelContextRegistry.ModelInfo`）：
  - `supportsAudio`（对应 `model_prices_and_context_window.json:101624` 的 `supports_audio_input`）
- 依托 `PgGatewayModelStore` JSONB 存储（`PgGatewayModelStore.java:17-30`），存量行 `supportsAudio == null`，无需 PG 表结构变更。

#### 2) 有效能力计算规则 `DecisionModelCapabilities.supportedModalities(GatewayProviderConfig, GatewayModelConfig)`

1. **Legacy 无注册模型兜底（R-04）**：`GatewayRoutingEngine.legacyRoute()`（`GatewayRoutingEngine.java:391,394,400`）会返回 2 参 `new GatewayRoute(provider, upstreamModel)`（`model == null`），且 `hasDecisionModel()`（`GatewayRoutingEngine.java:221-225`）允许「无注册模型 + `provider.defaultDecisionModel`」。因此当 `model == null` 时，**直接返回 `List.of("text")`**（不解引用 `model` 防止 NPE，也不按种子盲放）；若此时请求含任何媒体块，网关明确返回 400 `MULTIMODAL_NOT_SUPPORTED`（提示在 `gateway_model` 中注册多模态决策模型）；
2. 所有已注册 `DECISION` 模型恒支持 `"text"`；
3. 若解析出的 `decisionProtocol` **不是 `GEMINI_DECISIONS`**（即 `AZURE_FOUNDRY_DECISION` / `SYSTEMONE` / `OPENROUTER_DECISIONS`），返回 `List.of("text")`（协议层硬截断，防止管理员误勾 `supportsVideo=true` 后发往 Azure 报错）；
4. 若 `decisionProtocol == GEMINI_DECISIONS` 且 `model != null`（已拍板 D4=A），对每个模态按「显式模型行配置优先，为 `null` 时从 `LLMModelContextRegistry` 种子表（按 `upstreamModel` / `gemini/<upstreamModel>` 查）兜底，显式 `false` 立即阻断」计算：
   - `image` ← `model.supportsVision` ?? `seed.supportsVision()` ?? `false`
   - `video` ← `model.supportsVideo` ?? `seed.supportsVideoInput()` ?? `false`
   - `audio` ← `model.supportsAudio` ?? `seed.supportsAudioInput()` ?? `false`
   - `document` ← `model.supportsFile` ?? `seed.supportsPdfInput()` ?? `false`

#### 3) 能力感知默认路由与显式错配拦截（`GatewayDecisionProvider` + `GatewayRoutingEngine`）

- **显式指定 `model`**：照常 `routingEngine.route(request.model(), GatewayEndpointType.DECISION)`，然后校验 `DecisionModelCapabilities.supportedModalities(resolved.provider(), resolved.model()).containsAll(request.requiredModalities())`；不满足时**立即抛出 `BadRequestException(..., "MULTIMODAL_NOT_SUPPORTED")`**，**绝不静默降级或偷换模型**。
- **省略 `model`（null/blank，已拍板 D2=A）**：
  - 纯文本请求：保持现有行为，按 `priority` 选最高优先级模型（UAT 中仍是 `decision-1`）；
  - 含媒体块请求：在 `GatewayRoutingEngine` 新增 `routeDecision(String requestedModel, Set<String> requiredModalities)`，从按 `priority` 排序的启用 `DECISION` 模型中选出**第一个支持全部 `requiredModalities` 的模型**（UAT 中视频/图片请求自动命中 `gemini-decision-1`）；若无匹配（含仅有 legacy provider 无注册模型行的场景）则抛出 400 `MULTIMODAL_NOT_SUPPORTED`。
- **Adapter 层纵深防御与 `requestBody()` 钩子（R-01、R-08、已拍板 D3=A）**：
  - **可见性改造（R-01，见 ADR-07）**：`SystemOneDecisionProvider.body(DecisionRequest)` 当前为 `private`（`SystemOneDecisionProvider.java:119`），且 `GeminiDecisionProvider` 存在同名 2 参 `private body(DecisionRequest, Map<String, String>)`（`GeminiDecisionProvider.java:46`）。为避免命名混淆与 weaker-access 编译错误，在 `SystemOneDecisionProvider` 中引入 `protected Map<String, Object> requestBody(DecisionRequest request)` 钩子（`decide()` 第 71 行改为 `post(requestBody(request), options)`），`GeminiDecisionProvider` 保持原有 2 参 `body(request, questionIds)` 私有实现不变；
  - **`SystemOneDecisionProvider.requestBody(DecisionRequest)` 默认实现（R-08，见 ADR-08）**：
    - 若 `request.hasMediaBlocks()` → 抛出 `DecisionException(400, "MULTIMODAL_NOT_SUPPORTED", ...)`（绝不降级成占位文本）；
    - 若 `request.hasInputs()` 且全部为 `DecisionInputBlock.Text`（D3=A）→ 以 `\n\n` 拼接为字符串并**直接 `body.put("state", joinedText)`，跳过 `stateValue()` 的 JSON 解析**（`SystemOneDecisionProvider.java:122,156-173`），确保形如 `{"ticket":123}` 的文本块不会在 System One 侧悄然变成 JSON 对象导致跨 provider 判定漂移；仅旧路径 `request.state() != null` 保留 `stateValue(request.state())` 兼容行为；
  - **`CoreAiGatewayDecisionProvider`（R-01）**：`@Override protected Map<String, Object> requestBody(DecisionRequest request)`，当 `request.hasInputs()` 时将 `inputs` 序列化为网关 `"input": [...]` 字段（不发 `"state"`），否则委托 `super.requestBody(request)`；同时覆写 `usage(Object)` 解析网关返回的 `input_tokens_by_modality`，确保 CLI/Desktop 走 `/api/gateway/v1/decisions` 的多模态链路完整贯通。

#### 4) 模型发现与 CLI 展示（`/api/hub/decision-models`、`tool describe decide` 与默认模型文案修复 R-06）

- `GatewayRoutingEngine.decisionModelHints()`（`GatewayRoutingEngine.java:211-218`）填充每个 `DecisionModelHint.inputModalities`；
- `HubDecisionModelView`（`HubDecisionModelView.java:11-23`）新增 `@Property(name = "inputModalities") public List<String> inputModalities;`；
- `HubDecisionModelService.models()`（`HubDecisionModelService.java:17-28`）与 CLI `DecisionModelCatalog.hints()`（`DecisionModelCatalog.java:132-141`）透传 `inputModalities`；
- `DecideTool.modelLine()`（`DecideTool.java:61-71`）渲染能力标签：
  - 示例：
    - `- decision-1 (Decision 1) — azure-decision [text]`
    - `- gemini-decision-1 (Gemini Decision 1) — google-decision [text, image, audio, video, document]`
- **消除默认模型文案与 D2-A 路由冲突（R-06）**：现状中 `core-ai-cli/src/main/java/ai/core/cli/tool/LocalToolRuntime.java:217-221` 与 `core-ai-cli/src/main/java/ai/core/cli/agent/CliAgent.java:188-193` 两处都会把 `"\n\nDefault decision model for this session: " + defaultModel` 直接拼到描述末尾（UAT 下为纯文本模型 `decision-1`），极易误导 Agent 在多模态调用时显式传 `model="decision-1"` 触发 400。修订为在 `DecideTool` 提供统一重载 `buildDescription(List<DecisionModelHint> models, String defaultTextModel)`（两处 CLI 均改为调用该方法），当 `defaultTextModel != null` 时输出无歧义文案：
  ```text
  Default text decision model for this session: <defaultTextModel>.
  For multimodal input (image/audio/video/document), omit `model` for capability-aware auto-routing, or explicitly choose a model tagged with the required modality — do NOT explicitly pass a [text]-only model.
  ```
- 因为 `ToolDescribeCommand`（`core-ai-cli/src/main/java/ai/core/cli/tool/ToolDescribeCommand.java:22-39`）、`LocalToolRuntime.buildTools()`（`LocalToolRuntime.java:217-222`）、`CliAgent.decideTool()`（`CliAgent.java:188-193`）以及 Server 侧 `ai.core.server.tool.GatewayDecisionToolEnhancer`（`core-ai-server/src/main/java/ai/core/server/tool/GatewayDecisionToolEnhancer.java:16-22`，修正 R-12 包路径）均复用 `DecideTool.buildDescription(...)`，CLI `core-ai-cli tool describe decide` 与 Server/CLI Agent 工具描述将完全一致。

---

### 5.5 `DecideTool` 参数、超时与描述设计（Q5）

位置：`core-ai/src/main/java/ai/core/tool/tools/DecideTool.java`

1. **参数表（`Builder.build()`，`DecideTool.java:258-262`）**：
   - `state`（`String.class`，**改为可选**）：`"The text or serialized JSON state being judged. Provide either state or input (mutually exclusive)."`
   - `input`（`String.class`，**新增可选**）：`"JSON array of typed content blocks for multimodal inputs (requires a multimodal decision model such as gemini-decision-1). Supported block types: {type:'text', text}, {type:'image'|'audio'|'video'|'document', uri:'https://...', mime_type:'...', processing?:{...}}. resolution is optional on image ('low|medium|high|ultra_high') and video ('low|medium|high'); processing is {type:'static', start_offset?, end_offset?, fps?, content_layers?} for audio/video and {page_options?, content_layers?} for documents. Inline base64 data, gs://, and YouTube URLs are not supported."`
   - `questions`（`String.class`，保持必填）
   - `model`（`String.class`，保持可选）
   - 说明：`ToolCall.parseArguments()`（`ToolCall.java:292-303`）对声明为 `String.class` 的参数会自动将 LLM 传入的原生 JSON 数组序列化为 JSON 字符串，与 `questions` 现有解析方式完全一致。
2. **执行逻辑（`execute()`，`DecideTool.java:86-108`）**：
   - 校验 `state` 与 `input` 互斥且二选一；
   - `input` 存在时解析为 `List<DecisionInputBlock>`，显式禁止 `data` 字段（返回可读错误提示让 Agent 改用 HTTPS/Files API URI），累计文本块字符数仍受 `MAX_STATE_LENGTH = 64_000` 保护；
   - 构造 `DecisionRequest` 后调用 `provider.decide(request, DecisionOptions.withTimeout(Duration.ofMillis(timeoutMs)))`（把超时传递到底层 HTTP 传输层，而非停留在 tool wrapper！）。
3. **动态超时（覆写 `ToolCall.getRequestedTimeoutMs(String arguments)`，`ToolCall.java:71-73`）**：
   - 文本决策（仅 `state` 或纯 `text` 块）：保持 **60,000 ms（60 秒）**；
   - 含媒体块（`video` / `audio` / `document` / `image`）：提升至 **180,000 ms（180 秒）**（视频下载 + 抽帧解码 + 256K prefill 留足裕度）；
   - `getTimeoutMs()` 默认值保持 `60_000L`（或改为 `180_000L` 供 `LocalToolRuntime.add()` 静态上限计算，同时 `getRequestedTimeoutMs` 按入参动态收窄至 60s/180s——注意 `LocalToolRuntime.java:233` 读取 `tool.getTimeoutMs()` 作为 CLI `tool describe` 展示的 `timeout_seconds` 及执行默认上限，因此建议 `getTimeoutMs()` 返回 `180_000L` 或在 `LocalToolRuntime` 侧使用 `getRequestedTimeoutMs`）。
4. **`TOOL_DESC` 更新（`DecideTool.java:31-45`）**：
   - 明确说明：纯文本优先传 `state`；视频/图片/音频/PDF 传 `input` block 数组，且只对标有对应模态的模型生效（未传 `model` 时网关会自动路由到支持模态的决策模型，但显式指定不支持的模型会失败）；仍严申不产生自由文本与副作用。

---

### 5.6 各层精确改动清单

| 模块 | 文件 | 方法 / 改动点 |
|---|---|---|
| `core-ai` | `ai/core/decision/DecisionInputBlock.java`（新增） | 5 种 content block record + `MediaProcessing` / `DocumentProcessing` + 构造不变量校验 |
| `core-ai` | `ai/core/decision/DecisionInputParser.java`（新增） | 统一 JSON → `List<DecisionInputBlock>` 解析（含字符串 `input` 统一归一化为单条 `Text`，R-11）、MIME 白名单、互检、脱敏辅助 |
| `core-ai` | `ai/core/decision/DecisionRequest.java` | 新增 `List<DecisionInputBlock> inputs`、保留 3 参兼容构造、新增 `ofInputs` / `hasInputs` / `hasMediaBlocks` / `requiredModalities` |
| `core-ai` | `ai/core/decision/DecisionUsage.java` | 新增 `Map<String, Integer> inputTokensByModality` 与 2 参兼容构造 |
| `core-ai` | `ai/core/decision/DecisionModelHint.java` | 新增 `List<String> inputModalities` 与 4 参兼容构造 |
| `core-ai` | `ai/core/decision/GeminiDecisionProvider.java` | **修正第 10 行过时 Javadoc**；2 参 `body(request, questionIds)` 支持序列化 `inputs` 为 Google content block 数组；`usage()` 解析 `input_tokens_by_modality` |
| `core-ai` | `ai/core/decision/SystemOneDecisionProvider.java` | 新增 `protected Map<String, Object> requestBody(DecisionRequest)` 钩子（R-01，原 `decide()` 第 71 行改调 `requestBody(request)`）；拒绝含媒体块的请求（抛出 400 `MULTIMODAL_NOT_SUPPORTED`）；全文本 `inputs` 拼接后直接按纯文本写入 `state` **跳过 `stateValue()`**（R-08）；`error()` 对上游回显 URL query 脱敏 |
| `core-ai` | `ai/core/decision/CoreAiGatewayDecisionProvider.java` | `@Override protected Map<String, Object> requestBody(DecisionRequest)` 透传 `input` content blocks 至 `/api/gateway/v1/decisions`（R-01）；覆写 `usage()` 解析网关返回的 `input_tokens_by_modality` |
| `core-ai` | `ai/core/tool/ToolCall.java` | 新增默认扩展点 `public String sanitizeTraceArguments(String arguments) { return arguments; }`（R-03，零影响其他工具） |
| `core-ai` | `ai/core/tool/ToolExecutor.java` | `maybeTraceToolSpan` / `traceToolSpan`（第 163/167/211/319-328 行）传入 `ToolCall tool`，调用 `tracer.traceToolCall(...)` 前执行 `tool.sanitizeTraceArguments(functionCall.function.arguments)`；第 157 行 `LOGGER.debug` 同步使用脱敏参数（R-03） |
| `core-ai` | `ai/core/telemetry/AgentTracer.java` | `traceToolCall()`（第 176-178 行）不改写其他工具 URL，仅保留通用 `INPUT_VALUE` 字节安全上限（64 KB 兜底，防任意工具突破 `LocalSpanProcessor` 1 MB 上限，R-03） |
| `core-ai` | `ai/core/tool/tools/DecideTool.java` | `Builder.build()` 调整 `state` 可选 + 新增 `input`；`execute()` 解析并透传 `DecisionOptions` 动态超时（60s/180s）；`render()` 输出 `input_tokens_by_modality`（保持 `NOUL` 响应不加 `confidence`，R-10）；新增 `buildDescription(models, defaultTextModel)` 与 `modelLine()` 模态标签（R-06）；`@Override public String sanitizeTraceArguments(String)`（R-03） |
| `core-ai` | `ai/core/llm/LLMModelContextRegistry.java` | 第 103-119 行顺带补读 `supports_audio_input` 到 `ModelInfo`（Q12） |
| `core-ai-api` | `ai/core/api/server/gateway/GatewayModelRequest.java` & `GatewayModelView.java` | 新增可选 `supportsAudio`（`Boolean`） |
| `core-ai-api` | `ai/core/api/server/hubmodels/HubDecisionModelView.java` | 新增可选 `inputModalities`（`List<String>`） |
| `core-ai-api` | `ai/core/api/server/settings/SystemSettingsRequest.java` & `SystemSettingsView.java` | 新增 `decisionMultimodalEnabled`、`decisionMultimodalAllowedUriHosts`、`decisionAuditFullMediaPath`（R-07） |
| `core-ai-server` | `ai/core/server/domain/GatewayModelConfig.java` & `SystemSettings.java` | 新增 `supportsAudio` 与多模态开关/白名单/审计路径开关字段（PG JSONB 零 DDL 迁移） |
| `core-ai-server` | `ai/core/server/gateway/GatewayModelService.java` | `apply()` / `toView()` 透传 `supportsAudio` |
| `core-ai-server` | `ai/core/server/gateway/GatewayNetworkGuard.java` | 新增 `validatePublicMediaUri(String uri, Set<String> allowedHosts)`（仅允许 `https`、禁 `userinfo`、本机 DNS 私网 IP 阻断、可选域名白名单，R-09） |
| `core-ai-server` | `ai/core/server/gateway/DecisionModelCapabilities.java`（新增） | 基于 `decisionProtocol` + `GatewayModelConfig` + `LLMModelContextRegistry` 种子计算有效 `supportedModalities`；显式处理 `model == null` 返回 `List.of("text")`（R-04） |
| `core-ai-server` | `ai/core/server/gateway/GatewayDecisionInputGuard.java`（新增） | 执行开关检查、块数量/体积限制、拒绝 inline `data`（D1=A）、禁止 `gs://`/YouTube、调用 `GatewayNetworkGuard.validatePublicMediaUri()` |
| `core-ai-server` | `ai/core/server/gateway/GatewayDecisionController.java` | `decisionRequest()` 支持互斥 `state`/`input`（字符串 `input` 统一转 `Text` block，R-11）并调用 `GatewayDecisionInputGuard`；`json()` 透出 `input_tokens_by_modality`（保持 `NOUL` 响应不变，R-10） |
| `core-ai-server` | `ai/core/server/gateway/GatewayRoutingEngine.java` | 新增 `routeDecision(requestedModel, requiredModalities)` 支持省略 `model` 时的能力感知默认路由（D2=A）；`decisionModelHints()` 写入 `inputModalities` |
| `core-ai-server` | `ai/core/server/gateway/GatewayDecisionProvider.java` | 调用 `routeDecision` + 显式模型能力校验（含 `model == null` 拦截，R-04）+ **必做超时补齐（R-05）**：当 `options.timeout() == null` 且含媒体块时构造 `DecisionOptions`（取 `max(180s, provider.timeoutSeconds)`，后者为空则 180s） |
| `core-ai-server` | `ai/core/server/gateway/GatewayCallAuditService.java` | 改造 `decisionArguments()`（第 119-129 行）：**`state_bytes` 仅在 `request.state() != null` 时写入以防 NPE（R-02）**；`input` 模式默认只记 `scheme://host` + path 8 位 SHA-256 短哈希（+ 扩展名），可读 path 仅在 `decisionAuditFullMediaPath=true` 时输出（R-07） |
| `core-ai-server` | `ai/core/server/gateway/HubDecisionModelService.java` | `models()` 映射 `inputModalities` |
| `core-ai-server` | `ai/core/server/tool/GatewayDecisionToolEnhancer.java` | 复用 `DecideTool.buildDescription(routingEngine.decisionModelHints(), ...)`（注：位于 `ai.core.server.tool`，R-12） |
| `core-ai-cli` | `ai/core/cli/decision/DecisionModelCatalog.java` | `hints()` 映射 `HubDecisionModelView.inputModalities` |
| `core-ai-cli` | `ai/core/cli/tool/LocalToolRuntime.java` | 第 217-222 行改调 `DecideTool.buildDescription(decisionSupport.models(), decisionSupport.defaultModel())` 修复默认模型误导文案（R-06）；同步确认多模态超时上限兼容 `getRequestedTimeoutMs` |
| `core-ai-cli` | `ai/core/cli/agent/CliAgent.java` | 第 188-193 行 `decideTool()` 同步改调 `DecideTool.buildDescription(decisionSupport.models(), decisionSupport.defaultModel())`（R-06） |

### 5.7 向后兼容性保障

1. **HTTP 外部调用方**：只传 `state` 的请求 100% 走原有路径，响应 JSON 仅当上游返回 `input_tokens_by_modality` 且非空时增加该可选字段；
2. **Java 内部 SPI 调用方**：`DecisionRequest`、`DecisionUsage`、`DecisionModelHint` 均保留既有构造器，`QualityDecisionGateway`、`TodoCompletionGuard`、`GatewayDecisionProbe` 无需改动即可编译运行；
3. **CLI / Server 版本错配**：老版本 CLI 不认识 `HubDecisionModelView.inputModalities` 时 JSON 反序列化忽略未知字段；新版本 CLI 连老版本 Server 时 `inputModalities` 为 null 默认回退为 `["text"]`。

---

## 6. 安全、体积与预算

### 6.1 请求体与内存预算

| 环节 | 现有硬上限 | 本设计控制策略 |
|---|---|---|
| core-ng HTTP 传输层 | `maxEntitySize = 10 MB`（`MaskImage.java:18`、`SpeechTranscriptionController.java:33`） | 已拍板 D1=A（P0 仅 URI），单次决策请求体在 1–64 KB 级，硬限 `GatewayDecisionController` 解析前 `body.length <= 1 MB`，不调大 core-ng `maxEntitySize`。 |
| 上游 Google 外部 URI 抓取 | 单文件 **15 MB**（官方文档） | 网关不代下载外部文件（防内存/带宽放大）；透传上游 400/413 错误并附上友好指引（建议裁剪 `start_offset`/`end_offset` 或改用 Gemini Files API URI）。 |
| `DecideTool` 文本预算 | `MAX_STATE_LENGTH = 64_000`（`DecideTool.java:47`） | `state` 与 `input` 中所有 `text` 块总字符数共享 64,000 上限；`DecideTool` 永不接受 inline `data`，防止污染 LLM 上下文窗口。 |

### 6.2 审计脱敏与空值安全（`GatewayCallAuditService` — Q6、R-02、R-07）

`GatewayCallAuditService.decisionArguments(DecisionRequest)`（`GatewayCallAuditService.java:119-129`）改造要求：

1. **空值安全（R-02）**：现状第 122 行直接调用 `request.state().getBytes(...)`，`GatewayDecisionController.java:41-42` 在路由之前执行审计，故必须改为仅在 `request.state() != null` 时写 `state_bytes`；`input`-only 请求写 `input_mode: "blocks"` 与模态统计，绝不触发 NPE。
2. **默认 path 短哈希脱敏（R-07，见 ADR-09）**：由于部分 CDN/对象存储将签名或可枚举业务 ID 放进 URI path，默认**不落盘可读 path**，仅记录 `scheme://host` + path 的 8 位 SHA-256 短哈希（若 path 末尾有合法扩展名则保留扩展名以便排障）；仅当管理员显式开启 `SystemSettings.decisionAuditFullMediaPath = true`（默认 `false`）时，才记录去 query/fragment 后的可读 `scheme://host/path`。

默认模式输出示例：

```json
{
  "model": "gemini-decision-1",
  "input_mode": "blocks",
  "block_count": 2,
  "blocks_by_type": {"text": 1, "video": 1},
  "text_bytes": 62,
  "media_uris": ["https://cdn.example.com/#a3f91c2b.mp4"],
  "questions": {"shows_damage": "noul", "damage_severity": "score"}
}
```

硬性规则：
1. **绝不落盘**：`state` 原文、`text` 块原文、任何 `data`（base64）、任何 URI 的 `?query` 与 `#fragment`（防 SAS/S3/GCS 签名 token 泄漏）；默认模式亦不落可读 URI path；
2. `media_uris` 最多记录前 4 条摘要（开启 `decisionAuditFullMediaPath` 时单条亦截断 ≤ 120 字符），整段 `argumentsJson` 控制在 512 字符以内，完整落入 `HubCallAuditService.PREVIEW_MAX_CHARS`（`HubCallAuditService.java:31`）不截断关键字段。

### 6.3 Trace 字节预算与 Tool 级脱敏（`ToolCall` + `ToolExecutor` + `LocalSpanProcessor` — Q6、R-03）

- 现状约束：`LocalSpanProcessor.java:44-46` 与 `docs/cn/note-trace-ingest-byte-budget.md:39,46` 规定单条 span 上限 `MAX_SPAN_BYTES = 1 MB`、ingest 队列总字节预算 `INGEST_QUEUE_MAX_BYTES = 64 MB`；`LLMTracer.java:263` 将单条 LLM span 输入限在 `256 KB`。
- 根因与落点修正（R-03）：`AgentTracer.traceToolCall()`（`AgentTracer.java:176-178`）是所有工具共享的 span 写入点，不可在 `AgentTracer` 中全局剥离 URL query（否则会破坏 `web_fetch` 等工具的正常 trace 调试信息）；同时 `ToolExecutor.traceToolSpan()`（`ToolExecutor.java:324-328`）当前未接收 `ToolCall`，而其全部 3 处调用方（`ToolExecutor.java:163, 167, 211`）均已持有 `ToolCall tool`。
- 防护措施（同步 ADR-05）：
  1. 在 `ToolCall` 新增 `public String sanitizeTraceArguments(String arguments) { return arguments; }`；
  2. 在 `ToolExecutor.maybeTraceToolSpan` / `traceToolSpan`（`ToolExecutor.java:163, 167, 211, 319-328`）传入 `ToolCall tool`，先调用 `tool.sanitizeTraceArguments(functionCall.function.arguments)` 再交给 `tracer.traceToolCall(...)`（第 157 行 `LOGGER.debug` 同步复用该脱敏结果）；
  3. 仅 `DecideTool` 覆写 `sanitizeTraceArguments(String)`：
     - 将入参中媒体块 `uri` 的 `?query` / `#fragment` 剥离为 `https://host/path?<redacted>`（或按需同 R-07 哈希 path）；
     - 将任何 `"data":"..."` 字段值替换为 `"<omitted:N chars>"`；
     - 整体截断上限设在 **32 KB**；
  4. `AgentTracer.traceToolCall()` 保持对其他工具 URL 零改动，仅加通用 `INPUT_VALUE` 字节安全上限（如 64 KB 兜底），确保绝不触发 `LocalSpanProcessor` 的 `dropped_oversize`；
  5. 异常日志与 `SystemOneDecisionProvider.error()` 消息中若包含上游回显的 URI，同样剥离 query string 中的敏感参数（`sig` / `signature` / `X-Amz-Signature` / `X-Goog-Signature` / `token` / `key`）。

### 6.4 外部 URI 入参侧防御与合规审计（Q9、R-09）

1. **定位界定（R-09）**：由于媒体实际由 Google 服务端抓取而非 Core AI 本机抓取，`GatewayNetworkGuard.validateOutboundUrl`（`GatewayNetworkGuard.java:22-41`）的本机 DNS 解析与私网 IP 判定**不能替代出口 egress 策略，也不能防范 split-horizon DNS 下上游按公网 IP 抓取**。它在网关侧的真实定位是**入参侧防御与合规审计**：防止攻击者把内网 hostname / 云元数据地址泄露给外部供应商、拦截明显内网/非法 scheme URL，并为未来可能的网关侧预检建立统一入口；
2. 复用 `GatewayNetworkGuard`（`GatewayNetworkGuard.java:22-63`）扩展 `validatePublicMediaUri`：
   - 仅允许 `https`（拒 `http` / `file` / `gs` / `data`）；
   - 禁止 URI `userInfo`（`https://user:pass@host`）；
   - 本机 DNS 解析所有 A/AAAA 记录，任一命中 loopback / site-local / link-local（含 `169.254.169.254`）/ multicast / `fc00::/7` / `100.64.0.0/10` 一律 400 拒绝；
   - 可选 `SystemSettings.decisionMultimodalAllowedUriHosts` 域名白名单（已拍板 D5=A：默认空以利开发/UAT，**Prod 首发建议直接配置白名单收口**，见 §8.2）。
3. **签名 URL 过期**：提示调用方为视频/PDF 签名 URL 预留 ≥ 5 分钟有效期；上游抓取报 403/404 时透传清晰错误码，不自动重试。

### 6.5 超时链路对齐（R-05）

| 层级 | 现状（已核实源码） | 多模态目标（必做） | 代码位置 |
|---|---|---|---|
| `DecideTool` | 固定 60s（`getTimeoutMs()` 返回 `60_000L`） | 纯文本 60s；含媒体块动态提升至 **180s**（经 `getRequestedTimeoutMs()` + `DecisionOptions.withTimeout(180s)` 透传至传输层） | `DecideTool.java:236-238`、`ToolCall.java:71-73` |
| `CoreAiGatewayDecisionProvider` | 固定 60s（继承 `SystemOneDecisionProvider.REQUEST_TIMEOUT`） | 透传调用方 `DecisionOptions.timeout()`（多模态 180s） | `SystemOneDecisionProvider.java:26,91` |
| `GatewayDecisionProvider` → 上游 | **固定 60s**（HTTP 入口走 1 参 `decide(request)` → `DecisionOptions.none()`，且 `GatewayDecisionProvider` 与 `DecisionProviderAdapterFactory` 现状**均不读取 `provider.timeoutSeconds`**，见 R-05） | **必做**：`GatewayDecisionProvider.decide(request, options)` 当 `options.timeout() == null` 且请求含媒体块时，自行构造 `DecisionOptions` 取 `max(180s, provider.timeoutSeconds)`（若 `provider.timeoutSeconds == null` 则 180s）；彻底消除 HTTP 路径 60s vs Tool 路径 180s 分裂 | `GatewayDecisionProvider.java:48-70`、`DecisionProviderAdapterFactory.java:69-75`、`GatewayProviderConfig.java:56` |
| 网关 HTTP 入口 / Ingress | 未在本会话核实（需运维确认 UAT/Prod Ingress `proxy-read-timeout`） | 确保 Ingress `proxy-read-timeout >= 180s`，避免视频决策先在 Ingress 层 504 | 集群 Ingress 配置（见 §11.2） |

---

## 7. 测试与验收清单（Q10）

### 7.1 单元测试

- **`core-ai`**：
  - `DecisionInputBlockTest` / `DecisionInputParserTest`（新增）：5 类 block 解析、单块对象与数组归一化、字符串 `input` 统一归一化为单条 `Text`（R-11）、`state` XOR `input`、`data` XOR `uri`、MIME 白名单与类型错配、`start_offset`/`end_offset` 格式与大小关系、`fps` 边界（`0` 拒、`0.5` 过、`24` 过、`24.1` 拒）、`gs://` 与 YouTube URL 拦截。
  - `GeminiDecisionProviderTest`（扩展既有 `GeminiDecisionProviderTest.java:69-164`）：
    - 多模态 `input` 数组（text + image + audio + video with `processing`/`resolution` + document）wire body 断言；
    - `usage.input_tokens_by_modality`（含 `text` / `image` / `audio`）解析断言；
    - **回归用例**：既有 `state` 纯文本发送、question ID 非法字符清洗与碰撞加 `_2` 后缀、`noul` criteria `true`/`false`/`yes`/`no` → `true_description`/`false_description` 映射及未知 label 丢弃。
  - `SystemOneDecisionProviderTest`（扩展）：
    - 含媒体块抛出 400 `MULTIMODAL_NOT_SUPPORTED`；
    - **纯文本 `inputs` 边界测试（R-08）**：`input: [{type:"text", text:"{\"ticket\":123}"}]` 经 `requestBody()` 拼接后，wire body 中 `"state"` 必须是 JSON 字符串 `"{\"ticket\":123}"` 而**非** JSON 对象（验证跳过 `stateValue()`）；
    - 既有 `state` JSON 对象/数组透传回归。
  - `CoreAiGatewayDecisionProviderTest`（扩展，R-01）：
    - **wire-body 断言**：发起 `input`-only 多模态 `DecisionRequest` 时，发往 `/decisions` 的 HTTP 请求体包含 `"input": [...]` 且**不包含 `"state"`**（验证 `requestBody()` 钩子生效）；同时断言解析网关返回的 `input_tokens_by_modality`。
  - `DecideToolTest`（扩展既有 `DecideToolTest.java:25-115`）：
    - `input` JSON 数组解析、`state` XOR `input` 报错、拒绝 inline `data`；
    - **Tool 路径超时断言（R-05）**：纯文本请求 60s vs 含媒体块请求向 `provider.decide(request, options)` 传入 `180s` `DecisionOptions`；
    - **描述文案断言（R-06）**：`buildDescription(models, "decision-1")` 输出显式区分「text 默认模型」与「含媒体块时自动选择或勿显式传 `[text]`-only 模型」；
    - **Tool 级 Trace 脱敏测试（R-03）**：`DecideTool.sanitizeTraceArguments()` 剥离签名 query/fragment、替换 `data`、截断 ≤ 32 KB；同时在 `ToolExecutorTest` 断言 `DecideTool` 经 `ToolExecutor` 写入 span 的参数已脱敏，而其他工具（如 `web_fetch`）的 URL 参数**保持原样未被改写**。
- **`core-ai-server`**：
  - `GatewayDecisionControllerTest`（扩展既有 `GatewayDecisionControllerTest.java:33-146`）：
    - `input` 数组 / 单对象 / 字符串解析（字符串归一化为 `Text` block，R-11）、既有 `state` 回归；
    - 全部 400 错误码矩阵（开关关闭、入参侧私网 IP、`http://`、`gs://`、YouTube、超块数、非法 MIME、inline 禁用）；
    - 响应透出 `input_tokens_by_modality` 且 `NOUL` 响应保持既有字段不变（R-10）；
    - **input-only 审计行不 NPE（R-02）+ path 短哈希脱敏（R-07）**：传 `state == null` 的多模态请求进入 `controller.decide(Request)`，`gatewayCallAudit.begin()` 正常执行且无 NPE；默认 `decisionAuditFullMediaPath=false` 时审计 JSON 不含 `state_bytes`、不含可读 path/query、仅含 `scheme://host/#<8位hash>.<ext>` 且长度 ≤ 512 字符；开关打开后输出去 query 的可读 `scheme://host/path`。
  - `GatewayDecisionProviderTest`（扩展既有 `GatewayDecisionProviderTest.java:31-104`）：
    - 省略 `model` + 纯文本 → 路由高优先级 `decision-1`；
    - 省略 `model` + video → 能力感知自动路由 `gemini-decision-1`；
    - 显式 `model="decision-1"` + video → 400 `MULTIMODAL_NOT_SUPPORTED`（上游不被调用）；
    - 显式 `model="gemini-decision-1"` + video → 200 成功；
    - **Legacy 无注册模型路径（R-04）**：仅配 `provider.defaultDecisionModel`、无 `gateway_model` 行（`GatewayRoute.model() == null`）时，纯文本正常通过，含媒体块返回 400 `MULTIMODAL_NOT_SUPPORTED` 且**不抛 NPE**；
    - **HTTP 路径超时断言（R-05）**：调用 1 参 `gatewayDecisionProvider.decide(multimodalRequest)`（模拟 HTTP 入口 `DecisionOptions.none()`）时，传递到上游 `DecisionProvider.decide(req, options)` 的 `options.timeout()` 等于 `Duration.ofSeconds(180)`（或当 `provider.timeoutSeconds > 180` 时取较大值），而纯文本请求保持原默认。
  - `HubDecisionModelServiceTest` & `DecisionModelCatalogTest`（CLI）：`inputModalities` 端到端透传；CLI `LocalToolRuntime` / `CliAgent` 描述文案断言（R-06）。

### 7.2 契约测试（Wire Stub）

- 使用本地 `com.sun.net.httpserver.HttpServer` 模拟 Google `/v1beta/decisions`，校验从 `DecideTool` → `CoreAiGatewayDecisionProvider` → `GatewayDecisionController` → `GatewayDecisionProvider` → `GeminiDecisionProvider` 整条链路的 JSON 契约与 Google 官方 schema 逐字段一致（含 5 种 block、`processing`、`resolution`、`usage.input_tokens_by_modality`）。

### 7.3 UAT 集群内 Live 探针与验收清单（可执行）

> ⚠️ **前置条件**：由于 Google Gemini API 区域限制（§3.6），以下探针**必须在 UAT 集群 Pod 内**发起，不能在受限地区本机直连。
>
> **2026-12-10 UAT 验收结果（`core-ai-server.connexup-uat.net`，latest 镜像）**：验收 1（文本三路回归）、2（视频 + processing，1.8s）、3（图片/音频/PDF）、4 的路由与全部负向分支（`MULTIMODAL_NOT_SUPPORTED` / `UNSUPPORTED_MEDIA_URI` / `INVALID_MEDIA_URI` / `FORBIDDEN_MEDIA_URI` / `INLINE_DATA_NOT_SUPPORTED` / `BAD_REQUEST` / `INPUT_LIMIT_EXCEEDED`）、5（审计 `args_preview` 记 `scheme://host/#hash.ext`，query 签名与明文 path 均未落库）、7（关开关 → `MULTIMODAL_DISABLED`，纯文本不受影响）均通过。验收 6 已用已发布 CLI 2.0.105 补测通过：`tool describe decide` 输出含 `input` 参数、模态标签与多模态路由提示；agent 模式实连 UAT 发起 video block，省略 `model` 自动路由 `gemini-decision-1`，返回 `has_fire` noul=0.9087，审计行 `source=cli` 且 media URI 默认脱敏。验收 4 的 legacy 路径（无注册模型行）未在 UAT 单独演练。

- [x] **验收 1（纯文本回归）**：`POST /api/gateway/v1/decisions` 传 `state` 分别打 `decision-1` 与 `gemini-decision-1`（及省略 `model`），均返回 HTTP 200，响应结构（含 `NOUL` 字段，R-10）与改动前一致。
- [x] **验收 2（视频决策与 HTTP 路径 180s 超时，R-05）**：直接通过 HTTP `POST /api/gateway/v1/decisions` 传 `model: "gemini-decision-1"` + 公开 MP4 `video` block（含 `processing.start_offset`/`end_offset`/`fps`）+ `noul`/`score` 多问题 → 返回 HTTP 200，`usage.input_tokens_by_modality` 包含 `text`/`image`/`audio`，`output_tokens == 0`；验证 HTTP 路径与 `DecideTool` 路径均应用了 180s 超时上限。
- [x] **验收 3（图片 / 音频 / PDF 决策）**：分别用公开 `image/jpeg`、`audio/mp3`（或 `audio/wav`）、`application/pdf` URI 发起决策 → 均返回 HTTP 200 且 `input_tokens_by_modality` 统计合理。
- [x] **验收 4（能力感知默认路由、Legacy 路径与非法输入拦截，R-04）**：
  - 省略 `model` + `video` block → 自动路由 `gemini-decision-1` 返回 200；
  - 显式 `model: "decision-1"` + `video` block → 返回 400 `MULTIMODAL_NOT_SUPPORTED`；
  - `gs://bucket/a.mp4`、YouTube 链接、`http://example.com/a.mp4`、`https://169.254.169.254/latest/meta-data/` → 均返回 400 且未出站调用上游；
  - 无注册模型行（legacy `defaultDecisionModel`）+ `video` block → 返回 400 `MULTIMODAL_NOT_SUPPORTED` 无 500/NPE（单测覆盖；UAT 未单独演练）。
- [x] **验收 5（input-only 审计行与 Trace 脱敏，R-02、R-03、R-07）**：使用带虚拟路径与查询参数（如 `https://.../secret-case-99/clip.mp4?sig=dummy_test_param`）的公开 URL 发起一次网关 `input`-only 决策与一次 Agent `decide` 工具调用：
  - `hub_calls` 中成功写入 `kind=decision` 审计行（无 NPE），且 `args_preview` 中**既无 `dummy_test_param` 也无明文 `secret-case-99`**（默认仅见 `scheme://host/#<8位hash>.mp4`）；
  - Agent `decide` 工具 span 中无 `dummy_test_param` 泄漏，且同行其他工具（如 `web_fetch`）的 span URL 未被误改写；`LocalSpanProcessor` 无 `dropped_oversize` 增长。
- [x] **验收 6（CLI 工具描述文案与端到端，R-06）**：运行 `core-ai-cli tool describe decide` 确认输出包含：
  - `input` 参数说明及各模型模态标签 `[text]` / `[text, image, audio, video, document]`；
  - 默认模型提示明确区分为「`Default text decision model: decision-1`」并提示含媒体块时省略 `model` 或选用多模态模型、**勿显式传纯文本模型**；
  - 通过 `core-ai-cli` 对 UAT 发起一次视频 `decide` 调用返回结构化判定（验证 `CoreAiGatewayDecisionProvider` 透传 `input` 且 180s 超时生效）。
- [x] **验收 7（开关与回滚演练）**：将 `SystemSettings.decisionMultimodalEnabled` 置为 `false` → 立即复测视频请求返回 400 `MULTIMODAL_DISABLED`，纯文本请求不受影响。

---

## 8. 灰度、发布与回滚（Q11）

### 8.1 开关与配置项

| 配置项 | 载体 | 默认值 | 生效方式 | 作用 |
|---|---|---|---|---|
| `decisionMultimodalEnabled` | `SystemSettings` | `false`（首发关闭） | 现读即生效，无需重启 | 多模态决策全局总开关 |
| `decisionMultimodalAllowedUriHosts` | `SystemSettings` | `null`（空=允许所有公网 HTTPS；Prod 首发建议配白名单，见 D5=A） | 现读即生效 | 外部 URI 域名白名单（逗号分隔） |
| `decisionAuditFullMediaPath` | `SystemSettings` | `false`（默认仅记 host + path 8 位短哈希，R-07） | 现读即生效 | 排障开关：允许审计记录去 query 后的可读 `scheme://host/path` |
| `supportsVision` / `supportsVideo` / `supportsAudio` / `supportsFile` | `GatewayModelConfig` | `null`（按协议/种子兜底，D4=A） | 路由缓存 ≤ 5s 自动刷新（`GatewayRoutingEngine.java:36`） | 单模型、单模态细粒度开关 |

> 前三个配置项的运维入口：管理页 **System Configuration → LLM Models → Decision Models**（`core-ai-frontend/src/pages/settings/SystemSettings.tsx`），或直接 `PUT /api/admin/system-settings`（需完整 settings payload，部分字段更新会 400 `OBJECT_STORAGE_REQUIRED`）。

### 8.2 发布顺序（Server 先行，CLI 跟进）

1. **构建与镜像**：先发布 `core-ai-server` 镜像（`make server VERSION=<ver>`），再发布 `core-ai-cli` 二进制（`make release VERSION=<ver>`）。Server 完全向后兼容老 CLI 与老外部客户端。
2. **实现前集群探针门禁（2026-12-09 已执行）**：在集群 Pod 内对 §11.2 第 1、2、5 项做实测探针，收敛 `name`、`VideoContent.resolution`、`content_layers` 枚举与 `video/quicktime` MIME，再落代码校验白名单。结论：`video.resolution` 仅 `low|medium|high`（`ultra_high` 上游 400），`image.resolution` 支持 `ultra_high`；`video/quicktime` 与 `video/mov` 均接受；`name` 仍未验证（P0 解析接受但不发送）。
3. **UAT 阶段**：
   - 部署新 `core-ai-server`（此时 `decisionMultimodalEnabled = false`），先跑纯文本回归验收 1；
   - 核对 UAT `gateway_model` 中 `gemini-decision-1` 的能力标记（建议显式补齐 `supportsVision=true, supportsVideo=true, supportsAudio=true, supportsFile=true`）及 Ingress `proxy-read-timeout >= 180s`；
   - 开启 UAT `decisionMultimodalEnabled = true`，在集群 Pod 内跑完 §7.3 全部 7 项验收并观察内存/延迟/trace 指标。
4. **Prod 灰度阶段（落 D5=A 生产收口）**：
   - 确认 Prod 集群出口 IP 位于 Google Gemini API 支持区域，注册/核对 `google-decision` + `gemini-decision-1` 并执行集群内连通探针，核查 Prod Ingress `proxy-read-timeout >= 180s`；
   - 部署 Prod `core-ai-server`（默认 `decisionMultimodalEnabled = false`）→ 观察纯文本基线正常；
   - **Prod 首发先配置 `SystemSettings.decisionMultimodalAllowedUriHosts` 白名单收口**（仅放行 `generativelanguage.googleapis.com` 与企业可信对象存储/CDN 域名，符合 D5=A 拍板建议），再开启 `decisionMultimodalEnabled = true`；
   - 稳定运行观察无异常后，视业务需要再决定保持白名单收口或放宽至全公网 HTTPS。

### 8.3 回滚策略（3 级即时止损）

1. **L1 瞬时止损（秒级，零重启）**：将 `SystemSettings.decisionMultimodalEnabled` 置为 `false`；多模态请求立即返回 `400 MULTIMODAL_DISABLED`，所有纯文本决策不受影响。
2. **L2 单模态/单模型止损（≤ 5 秒）**：在 Gateway Models 管理页关闭 `gemini-decision-1` 的 `supportsVideo`（或禁用该模型行），仅切断对应模态或模型流量。
3. **L3 镜像回滚（分钟级）**：由于无 PG DDL 迁移且 JSONB 新增字段向后兼容，直接回滚 k8s Deployment 至上一版本 `core-ai-server` 镜像即可完全恢复。

---

## 9. ADR 决策台账

### ADR-01：沿用统一端点与工具，新增与 `state` 互斥的 `input` content blocks
- **背景**：上游 Google Decisions API 使用 `input` 承载文本或 content blocks，而 Core AI 既有决策契约使用 `state`（文本或 JSON 值）。
- **决策**：在 `POST /api/gateway/v1/decisions`、`DecideTool` 和 `DecisionRequest` 中新增与 `state` 严格互斥的 `input`（typed content blocks），字符串形态 `input` 统一归一化为单条 `DecisionInputBlock.Text`（R-11），保留 `state` 100% 兼容。
- **备选**：复载 `state` 嗅探 JSON 数组（与业务 JSON 数组歧义）；新开 `/decisions/multimodal` 端点（契约与工具割裂）。
- **影响**：老调用方零修改；新调用方语义清晰无歧义。

### ADR-02：P0 仅支持公网/签名 HTTPS URI 与 Gemini Files API URI，不开放 inline base64（D1=A、D6=A）
- **背景**：core-ng 默认 `maxEntitySize = 10 MB`，`LocalSpanProcessor` 单 span 上限 `1 MB`，且视频文件通常大于数 MB。
- **决策**：P0 在网关与 `DecideTool` 均仅放行 HTTPS / Files API URI，明确拒绝 `data`（inline base64）、`gs://` 和 YouTube URL；不调大 core-ng `maxEntitySize`；服务端代传 Files API 留作 P2 演进（复用 `GeminiFilesClient`）。
- **备选**：P0 同时开放小体积 inline base64（≤ 4 MB）；或调大 `maxEntitySize` 并由网关代传 Files API。
- **影响**：规避网关 OOM、413 传输截断、trace 膨胀及 Files API 48h 生命周期复杂度。

### ADR-03：显式不支持模型严格 400 拒绝，省略 `model` 时能力感知默认路由（D2=A、R-04、R-06）
- **背景**：UAT 默认决策模型为 Azure `decision-1`（priority 100，仅支持文本），`gemini-decision-1` priority 为 200；同时存在 legacy 无注册模型路由（`GatewayRoute.model() == null`）。
- **决策**：显式指定不支持对应模态的模型或命中 legacy `model == null` 时一律 400 `MULTIMODAL_NOT_SUPPORTED`（绝不降级成文本占位符）；省略 `model` 且含媒体块时自动按优先级选择第一个支持全部请求模态的启用已注册决策模型；同步更新 `LocalToolRuntime` 与 `CliAgent` 的工具描述文案（区分 text 默认模型与多模态自动路由，R-06）。
- **备选**：降级为文本描述（破坏决策概率校准语义）；或省略 `model` 时直接报错要求手填 `model`。
- **影响**：无静默精度劣化，默认多模态体验顺滑且工具描述不再误导 Agent。

### ADR-04：复用 `GatewayModelConfig` 能力字段并仅补充 `supportsAudio`（D4=A）
- **背景**：`GatewayModelConfig` 已有 `supportsVision`/`supportsVideo`/`supportsFile`，底层使用 PG JSONB 存储。
- **决策**：不另造重复的多模态布尔体系，仅补齐 `supportsAudio`；能力判定以 `GatewayModelConfig` 显式字段优先，为 `null` 时对 `GEMINI_DECISIONS` 用 `LLMModelContextRegistry` 种子兜底，显式 `false` 立即阻断，非 `GEMINI_DECISIONS` 协议或 `model == null` 一律仅 `["text"]`。
- **备选**：新增独立 JSON 列表字段 `decisionInputModalities`（双源不一致）；强显式白名单（上线前需逐环境补配置）。
- **影响**：零 DB 迁移，与 Chat/Video 能力模型风格统一。

### ADR-05：Trace 脱敏落点设在 `ToolCall.sanitizeTraceArguments` + `ToolExecutor`，不污染 `AgentTracer` 全局行为（R-03）
- **背景**：`AgentTracer.traceToolCall()`（`AgentTracer.java:176-178`）是所有工具共用的 span 写入点；`ToolExecutor.traceToolSpan()`（`ToolExecutor.java:324-328`）当前未传入 `ToolCall`，但全部 3 处调用方（第 163/167/211 行）均已持有 `ToolCall`。若在 `AgentTracer` 中全局剥离 URL query，会误改写 `web_fetch` 等其他工具的 trace 参数。
- **决策**：在 `ToolCall` 新增默认无操作扩展点 `sanitizeTraceArguments(String)`，在 `ToolExecutor` 调用 `tracer.traceToolCall(...)` 与 debug 日志前执行；仅由 `DecideTool` 覆写剥离签名 URL query/fragment、占位 `data` 与 32 KB 截断；`AgentTracer` 仅保留通用 64 KB 字节安全上限兜底。
- **备选**：在 `AgentTracer` 中全局正则剥离所有 URL query（污染无关工具）；或仅改 `GatewayCallAuditService`（漏掉 Agent 侧 `DecideTool` span 泄漏）。
- **影响**：精准隔离脱敏作用域，零影响既有工具 trace，同时满足安全与 `note-trace-ingest-byte-budget.md` 字节预算。

### ADR-06：不手改 `model_prices_and_context_window.json` 的 `supported_endpoints`（Q12）
- **背景**：该文件第 101616 行 `"gemini/gemini-decision-1"` 写的是 `"/v1/decisions"`，而实际可用端点为 `"/v1beta/decisions"`。
- **决策**：**不手改该 JSON 文件**（会被 `make update-model-context` 覆盖且 `LLMModelContextRegistry` 从未读取 `supported_endpoints`，运行时路径由 `DecisionProviderAdapterFactory.java:41` 决定）；改为顺带修正 `GeminiDecisionProvider.java:10` 过时 Javadoc，并在 `LLMModelContextRegistry` 补读 `supports_audio_input`。
- **备选**：本地 patch JSON（下次执行 `make update-model-context` 即失效）。
- **影响**：避免维护易漂移的本地 patch，实际运行时与能力识别均准确。

### ADR-07：`SystemOneDecisionProvider` 引入 `protected requestBody(DecisionRequest)` 钩子（R-01）
- **背景**：`SystemOneDecisionProvider.body(DecisionRequest)` 当前为 `private`（`SystemOneDecisionProvider.java:119`），且 `GeminiDecisionProvider` 存在同名 2 参私有方法 `body(DecisionRequest, Map<String, String>)`（`GeminiDecisionProvider.java:46`）。直接要求 `CoreAiGatewayDecisionProvider` 覆写 `body()` 无法成立，且直接把 `body` 改 `protected` 容易与 `GeminiDecisionProvider` 的 2 参 `body` 产生重载混淆。
- **决策**：在 `SystemOneDecisionProvider` 引入 `protected Map<String, Object> requestBody(DecisionRequest request)` 钩子（`decide()` 第 71 行改为调用 `requestBody(request)`）；`CoreAiGatewayDecisionProvider` `@Override protected Map<String, Object> requestBody(DecisionRequest)` 透传 `input` blocks；`GeminiDecisionProvider` 保持原有 2 参 `body(request, questionIds)` 不变。
- **备选**：直接将父类 `body(DecisionRequest)` 改为 `protected`（可行但与子类 2 参 `body` 命名重叠）。
- **影响**：编译清晰无歧义，CLI/Desktop 走网关的多模态链路可被单测直接验证。

### ADR-08：D3-A 纯文本 `input` 块拼接跳过 `stateValue()`，按纯文本发送（D3=A、R-08）
- **背景**：`SystemOneDecisionProvider.java:122,156-173` 的 `stateValue(request.state())` 会将 `{...}`/`[...]` 字符串解析为 JSON 对象/数组。若将全文本 `DecisionInputBlock.Text` 数组拼接后走 `stateValue()`，形如 `{"ticket":123}` 的文本块会在 System One 上游从「一段文本」悄然变成「JSON 对象」，导致跨 provider 判定语义漂移。
- **决策**：D3-A 严格限定「全部为 `DecisionInputBlock.Text` 块」时以 `\n\n` 拼接并直接 `body.put("state", joinedText)`，**跳过 `stateValue()`**；仅原有 `request.state() != null` 路径保留 `stateValue()` 向后兼容。
- **备选**：拼接后继续走 `stateValue()`（存在语义漂移风险）；或非 Gemini 一律拒绝纯文本 `input` 数组（牺牲跨 provider 可移植性）。
- **影响**：同一纯文本 `input` 块数组在 Gemini 与 Azure/SystemOne 上保持一致的纯文本语义。

### ADR-09：审计默认仅记录 `scheme://host` + path 8 位短哈希，完整可读 path 受开关控制（R-07）
- **背景**：`HubCallAuditService.PREVIEW_MAX_CHARS = 512`（`HubCallAuditService.java:31`），且部分对象存储/CDN 会把签名或可枚举业务 ID 放进 URI path，仅剥离 query 不足以防止凭据/业务资产信息落审计库。
- **决策**：`GatewayCallAuditService.decisionArguments()` 默认仅输出 `scheme://host/#<sha256前8位>[.<ext>]`，不落可读 path；新增 `SystemSettings.decisionAuditFullMediaPath`（默认 `false`）供排障时显式开启去 query 后的可读 path。
- **备选**：始终记录完整可读 path（存在 path 签名或敏感业务 ID 泄漏风险）。
- **影响**：审计预览更紧凑、安全性更高，且保留按需排障手段。

### ADR-10：P0 保持既有 `NOUL` 响应契约不变，不顺带新增 `confidence`（R-10）
- **背景**：`GatewayDecisionController.java:160-161` 与 `DecideTool.java:220-221` 的 `NOUL` 分支当前仅输出 `type` 与 `noul`，不输出 `confidence`。
- **决策**：P0 **不修改既有 `NOUL` 响应字段**，避免在多模态 input 改造中夹带未明确要求的对外响应契约变化；后续如需补齐 `noul.confidence`，另行单独立项与验收。
- **备选**：P0 顺带在 `NOUL` 响应中输出可选 `confidence`（扩大对外契约变更面）。
- **影响**：纯文本/既有决策调用方的响应 JSON 字节级稳定，降低回归风险。

---

## 10. 已确认决策台账（D1–D6，用户 2026-12-09 拍板全选 A）

> 状态：**全部已确认（2026-12-09 用户拍板：D1–D6 均选 A）**，以下保留决策过程记录与最终落地约束，不再作为待决项。

| 编号 | 决策问题 | 候选选项（过程记录） | 最终结论 | 落地约束与联动修复 |
|---|---|---|---|---|
| **D1** | P0 网关是否允许小体积 inline base64（`data`）？ | **A**：P0 仅支持 URI（公开/签名 HTTPS + Files API URI），网关与 `DecideTool` 均拒 `data`<br>**B**：网关允许 image/audio/PDF 小体积 inline（≤ 4 MB / 总 6 MB），`DecideTool` 只允 URI<br>**C**：调大 core-ng `maxEntitySize` 放开大体积 inline | **已确认：选 A** | 网关与 `DecideTool` 均拒 `data`（400 `INLINE_DATA_NOT_SUPPORTED`）；不调大 core-ng `maxEntitySize`（10 MB）；请求体硬限 1 MB（ADR-02）。 |
| **D2** | 调用方省略 `model` 且携带媒体块时的默认路由？ | **A**：能力感知默认路由（按 priority 选第一个支持全部请求模态的启用模型）；显式指定不支持的模型一律 400 拒绝<br>**B**：严格路由全局默认 `decision-1` 并 400 拒绝 | **已确认：选 A** | `GatewayRoutingEngine.routeDecision()` 实现能力感知路由；**联动修复 R-06**：同步改造 `LocalToolRuntime.java:217-221` 与 `CliAgent.java:188-193` 工具描述文案，消除默认模型提示冲突（ADR-03）。 |
| **D3** | 纯文本的 `input` content block 数组路由到非 Gemini provider 时的行为？ | **A**：无损拼接为 `state` 透传给 System One（含任何媒体块则 400 拒绝）<br>**B**：非 Gemini provider 一律拒绝 `input` 数组 | **已确认：选 A** | **联动约束 R-08**：限定全部为 `Text` 块，拼接结果直接作为纯文本写入 `state` 并**跳过 `stateValue()` JSON 解析**，避免 JSON 形文本语义漂移（ADR-08）。 |
| **D4** | 模型多模态能力的判定口径？ | **A**：`GatewayModelConfig` 显式字段优先，为 `null` 时对 `GEMINI_DECISIONS` 用 `LLMModelContextRegistry` 种子兜底，显式 `false` 立即阻断<br>**B**：强显式白名单（必须全部显式设 `true`） | **已确认：选 A** | 非 `GEMINI_DECISIONS` 或 `GatewayRoute.model() == null`（R-04）一律返回仅 `["text"]`（ADR-04）。 |
| **D5** | 外部媒体 URI 的域名安全策略？ | **A**：默认允许任意公网 HTTPS（`GatewayNetworkGuard` 入参侧拦私网/metadata IP），辅以可选 `SystemSettings.decisionMultimodalAllowedUriHosts` 白名单<br>**B**：默认拒绝所有外部域名，仅放行白名单 | **已确认：选 A** | **Prod 首发按建议直接配置 `decisionMultimodalAllowedUriHosts` 白名单收口**（写入 §8.2 发布步骤）；文档明确其为入参侧防御而非替代出口 egress（R-09）。 |
| **D6** | 是否在 P0 支持「服务端附件 / 本地大视频（>15 MB）自动转存 Gemini Files API」？ | **A**：P0 不做，留作 P2 独立演进（复用 `GeminiFilesClient`）<br>**B**：P0 一并实现服务端代传 Files API | **已确认：选 A** | P0 保持纯 URI 契约，不耦合 `GeminiFileService` 与附件生命周期（ADR-02）。 |

---

## 11. 风险与未核实项清单

### 11.1 技术与运行风险

| 风险 | 影响 | 缓解措施 |
|---|---|---|
| Google Decisions API 区域封锁 | 出口 IP 位于受限地区的节点或开发者本机直连报 400 `User location is not supported` | 部署在受支持区域集群；所有 live 探针与验收在集群 Pod 内执行；文档明确说明。 |
| 大视频推理/抓取超时 | 外部 15 MB 视频经 Google 抓取 + 解码 + 256K prefill 可能超过现有 60s 超时或 Ingress 读超时 | `DecideTool` 与 `GatewayDecisionProvider`（含 HTTP 入口，R-05）对含媒体请求均提至 180s 超时；上线前核查 UAT/Prod Ingress `proxy-read-timeout >= 180s`；建议调用方用 `resolution: "low"` + `start_offset`/`end_offset` + `fps`。 |
| 外部签名 URL 凭据泄漏 | 签过名的 S3/Azure Blob/GCS URL（含 query 或 path 签名）进入审计日志、异常消息或 OTel span 会造成资产越权访问 | `GatewayCallAuditService` 默认仅记 host + path 8 位短哈希（R-07）；`ToolCall.sanitizeTraceArguments()` + `ToolExecutor` 精准脱敏 `DecideTool` span（R-03）；`SystemOneDecisionProvider.error()` 剥离回显 URL query。 |
| 上游 Beta API 契约变动 | Google Decisions API 当前处于 `/v1beta/decisions`，字段或枚举可能演进 | 严格隔离在 `GeminiDecisionProvider` 适配器内，响应统一归一化为 `DecisionResponse`/`DecisionUsage`，并保留契约测试与集群探针。 |
| 成本突增（高帧率/高分辨率视频） | `fps=24` + `high` 分辨率短时间内消耗接近 256K tokens | 网关限制裁剪时长与块数；文档与工具描述默认推荐 `resolution="low"`、`fps=1`；透出 `input_tokens_by_modality` 便于监控归因。 |

### 11.2 未核实项清单（实现前探针门禁与上线前核查）

> **探针门禁状态（2026-12-09）**：§11.2 第 2 项的 `resolution` 部分与第 5 项已由集群探针收敛（见各项结论）；第 1 项（`name`）与第 2 项的 `content_layers` 枚举仍未核实，不写入本地校验白名单（解析接受但不发送 / 原样透传）。

1. **【实现前探针收敛】`VideoContent` / `ImageContent` 等块上的 `name` 字段**：检索词 `site:aistudio.google.com "VideoContent" "name" "resolution" "processing" "mime_type" "uri" "data"` 仅在 SDK/Interactions 参考中出现，未在 `aistudio.google.com/api-reference/decisions/create-decision` 逐字核实 Decisions API 是否接受 `name`。**行动**：实现前 UAT 探针发一次带 `name` 的请求确认是否放行或拒收；P0 不依赖该字段。
2. **【已部分收敛，2026-12-09 集群探针】`VideoContent.resolution` 与 `processing.content_layers` 枚举**：（a）`resolution`：视频块**不支持** `ultra_high`，上游返回 `400 media resolution ULTRA_HIGH is not supported for video content; supported levels are LOW, MEDIUM, HIGH`，支持 `low|medium|high`；图片块**接受** `ultra_high`（实测 200，image token 1080→2166）。本地白名单已按块类型拆分（§3.2、§6）。（b）`content_layers` 精确枚举（`frames` / `audio` / `transcript`）**仍未单独验证**，保持原样透传，不写入白名单。
3. **Gemini Files API URI 在 Decisions API 下的单文件体积上限**：检索词 `site:aistudio.google.com/docs/decisions-api "Files API" "2 GB" OR "size limit"` 未找到专属上限数值（通用 Files API 为 2 GB，但仍受 262,144 token 窗口约束）。
4. **UAT / Prod 线上数据库模型行与 K8s Ingress 读超时配置**：本设计会话未直连 UAT/Prod 环境；上线前需确认 UAT/Prod 的 `gateway_model` 配置、节点出口区域及 Ingress `proxy-read-timeout >= 180s`。
5. **【实现前探针收敛】`video/quicktime` vs `video/mov` MIME 兼容性**：官方文档摘要同时出现两种写法，需实现前 UAT 探针实测 `video/quicktime` 是否被上游直接接受，决定保留或映射为 `video/mov`。

---

## 12. Review 记录

> 评审方：主 agent（core-ai 会话）；评审对象：本设计 v0.1（agy 初稿）。
> 评审方式：全文逐条对源码核实（每条结论均给出真实 `file:line`）；外部契约以文档 §3 已标注的来源为准，未在本机复测的区域/探针项沿用主 agent 既有实测记录。
> 评审结论：**需修改后进入实现评审**（3 个 S1、5 个 S2、4 个 S3）。S1 均为"按文档实现会在编译/运行期直接失败或静默失效"，不是风格问题。

### 12.1 已复核且成立的现状事实

以下 §2 核查项经主 agent 逐条复读源码确认成立，实现时可直接采信：`DecisionRequest` 结构（`DecisionRequest.java:11-20`）、`GeminiDecisionProvider` 的 `body()` 只发字符串与两处注释状态（`GeminiDecisionProvider.java:10,46-53`）、`GatewayDecisionController` 入参解析（`GatewayDecisionController.java:71-79,129-133`）、`DecideTool` 参数/长度/超时（`DecideTool.java:47,92-99,236-238,258-262`）、`GatewayCallAuditService.decisionArguments` 现状（`GatewayCallAuditService.java:118-129`）、`HubCallAuditService.PREVIEW_MAX_CHARS = 512`（`HubCallAuditService.java:31`）、`AgentTracer` 原样写入工具参数（`AgentTracer.java:176-178`）、`LocalSpanProcessor` 1 MB/64 MB 上限（`LocalSpanProcessor.java:45-46`）、`GatewayModelConfig` 已有 `supportsVision/supportsVideo/supportsFile`（`GatewayModelConfig.java:38-42`）、`PgGatewayModelStore` 整行 JSON 文档存储（`PgGatewayModelStore.java:15-30`）、core-ng 默认 `maxEntitySize = 10_000_000`（`core-ng HTTPServerConfig.java:19`）、`DecisionProviderAdapterFactory` 的 `/v1beta/decisions`（`DecisionProviderAdapterFactory.java:41`）、模型目录条目与 `make update-model-context` 覆盖行为（`model_prices_and_context_window.json:101607-101639`、`Makefile:68-77`）、`LLMModelContextRegistry` 不读 `supported_endpoints` 且未解析 `supports_audio_input`（`LLMModelContextRegistry.java:103-117`）。

### 12.2 S1（阻断）

| 编号 | 位置 | 证据 | 影响 | 修改方向 | 处理结果（作者填） |
|---|---|---|---|---|---|
| R-01 | §5.4-3、§5.6「CoreAiGatewayDecisionProvider」行 | `SystemOneDecisionProvider.body()` 为 **private**（`SystemOneDecisionProvider.java:119`）；`GeminiDecisionProvider` 的同名方法也是 private（`GeminiDecisionProvider.java:46`）；`CoreAiGatewayDecisionProvider` 全文未覆写 `body()` | 按文档"覆写 `body()`"实现时，子类只能新建一个永不被调用的私有方法，父类私有 `body()` 仍发送 `state`；CLI/Desktop 的 input-only 请求会向网关发出 `state: null`，在网关侧 400 静默失败 | 将父类 `body` 提升为 `protected`（`GeminiDecisionProvider` 同名方法同步改为 `protected` override，否则 weaker access 编译错误），或引入 `protected Map<String,Object> requestBody(DecisionRequest)` 钩子；补 `CoreAiGatewayDecisionProvider` 的 wire-body 断言测试 | **已修复**（§2-5、§5.4-3、§5.6、§7.1、ADR-07：`SystemOneDecisionProvider` 引入 `protected requestBody(DecisionRequest)` 钩子，`CoreAiGatewayDecisionProvider` 覆写之，避免与 `GeminiDecisionProvider` 2 参 `body` 混淆，并补 wire-body 断言测试） |
| R-02 | §2-6、§5.6「GatewayCallAuditService」行、§6.2 | `GatewayCallAuditService.java:122` `args.put("state_bytes", request.state().getBytes(StandardCharsets.UTF_8).length)`；控制器在 `decide` 之前调用 `gatewayCallAudit.begin(...)`（`GatewayDecisionController.java:41-42`） | 所有 `input`-only 请求（`state == null`）在审计阶段抛 NPE → HTTP 500，且在到达 provider 之前，等于整条多模态链路不可用 | `state_bytes` 仅在 `state != null` 时记录；把"input-only 请求能正常写入审计行"列为显式验收项 | **已修复**（§2-6、§5.6、§6.2、§7.1、§7.3 验收 5：`GatewayCallAuditService.decisionArguments()` 仅在 `request.state() != null` 时写 `state_bytes`，并将 input-only 审计落盘列为显式单测与 UAT 验收项） |
| R-03 | §5.6「DecideTool」行（"覆写 `sanitizeArgumentsForTrace()`"）、ADR-05、§6.3 | 全仓 grep `sanitizeArgumentsForTrace` / `sanitizeTraceArguments` 零命中，`ToolCall` 无此扩展点；`ToolExecutor.traceToolSpan()` 只持有 `FunctionCall`（`ToolExecutor.java:327`），拿不到 `ToolCall`；`AgentTracer.traceToolCall()` 是所有工具共用的通用路径（`AgentTracer.java:176-178`） | 二选一失败：改 `DecideTool` 覆写不存在的方法 → 脱敏从未生效；改 `AgentTracer` 全局剥离 query → 所有工具（如 `web_fetch`）的 trace URL 被改写，属未声明的全局行为变更 | 在 `ToolCall` 新增 `sanitizeTraceArguments(String)`（默认原样返回），在 `ToolExecutor` 内（`tool` 对象可用处）于 `traceToolCall` 之前调用并传入脱敏后的参数；`DecideTool` 覆写该方法（去 query/fragment、`data` 置 `<omitted>`、32 KB 截断）；`AgentTracer` 只保留通用字节上限 | **已修复**（§2-6、§5.6、§6.3、§7.1、ADR-05：`ToolCall` 新增默认扩展点 `sanitizeTraceArguments(String)`，`ToolExecutor.java:157,163,167,211,319-328` 传入 `ToolCall` 并在 `traceToolCall` 与 debug 日志前调用；仅 `DecideTool` 覆写脱敏，`AgentTracer` 仅保留通用 64 KB 上限，并补不污染 `web_fetch` 单测） |

### 12.3 S2（重大）

| 编号 | 位置 | 证据 | 影响 | 修改方向 | 处理结果（作者填） |
|---|---|---|---|---|---|
| R-04 | §5.4-2/3 | `GatewayRoutingEngine.routeSnapshot` 的 legacy 分支返回 2 参 `new GatewayRoute(provider, upstreamModel)`（`GatewayRoutingEngine.java:391` 等），`model` 为 null；`hasDecisionModel()` 明确允许"无注册模型 + provider.defaultDecisionModel"（`GatewayRoutingEngine.java:221-225`） | `DecisionModelCapabilities(provider, model)` 若按文档直接取 `model.supportsXxx` 会 NPE；使用 provider 级默认决策模型的部署第一次多模态请求即 500 | 显式定义 `model == null` = 仅 text、含媒体块 → 400 `MULTIMODAL_NOT_SUPPORTED`；补 legacy 路径单测 | **已修复**（§5.4-2、§5.6、§7.1、§7.3 验收 4、ADR-03/04：显式定义 `model == null` 返回 `List.of("text")`，含媒体块返回 400 `MULTIMODAL_NOT_SUPPORTED`，并补 legacy 路径单测与验收） |
| R-05 | §6.5 表格第 3 行 | `GatewayDecisionProvider` 只用 `resolved.provider()` / `resolved.upstreamModel()`（`GatewayDecisionProvider.java:53-70`），从不读 `provider.timeoutSeconds`；`DecisionProviderAdapterFactory.create()` 仅传 baseUrl/apiKey/path（`DecisionProviderAdapterFactory.java:69-75`）；HTTP 入口走 1 参 `decide(request)` → `DecisionOptions.none()`（`GatewayDecisionProvider.java:48-50`）。`timeoutSeconds` 只被 `GatewayLLMProvider` / probe / discovery 使用 | 表格"现状"列写成"60s（或 provider.timeoutSeconds）"会误导实现者：现状是固定 60s，HTTP 路径不会自动获得 180s；结果是 tool 路径 180s、HTTP 路径 60s，行为分裂 | 现状改为"固定 60s"；把"`GatewayDecisionProvider` 在 `options.timeout()` 为空且请求含媒体块时自行构造 `DecisionOptions(180s)`"列为必做项；§7 增加 HTTP 与 tool 两条超时验收 | **已修复**（§5.6、§6.5、§7.1、§7.3 验收 2/6：修正 §6.5 现状列为固定 60s；将 `GatewayDecisionProvider` 对 HTTP 路径自动构造 180s `DecisionOptions` 列为必做项，并补 HTTP 与 Tool 两条独立超时单测与验收） |
| R-06 | §5.4-4、§5.5-4、D2 | `LocalToolRuntime.java:217-221` 把 `decisionSupport.defaultModel()` 拼入工具描述（"Default decision model for this session: …"）；UAT 默认是 Azure `decision-1`，而视频请求按 D2-A 会实际路由到 `gemini-decision-1` | 模型看到的"默认模型"与实际路由不一致，Agent 可能据此显式传 `model=decision-1` → 400，D2-A 的"体验顺滑"失效 | 工具描述改为"text 默认 X；含媒体块时自动选择支持该模态的模型"，或至少在描述里提示"含媒体块时勿显式传纯文本模型"；§7 增加描述文案验收 | **已修复**（§5.4-4、§5.6、§7.1、§7.3 验收 6、ADR-03：新增 `DecideTool.buildDescription(models, defaultTextModel)`，同时改造 `LocalToolRuntime.java:217-221` 与同步复核发现的 `CliAgent.java:188-193` 两处文案，并补 `tool describe decide` 文案断言） |
| R-07 | §6.2 | 审计只去 query/fragment 并保留完整 path；预览上限 512 字符（`HubCallAuditService.java:31`） | 部分 CDN/对象存储把签名或可枚举业务标识放在 path，仅去 query 不足以防凭据/资产越权 | 默认只记 `scheme://host` + path 的短哈希（或 host + 扩展名）；可读 URI 由开关控制 | **已修复**（§5.6、§6.2、§7.1、§7.3 验收 5、§8.1、ADR-09：默认仅记 `scheme://host/#<sha256前8位>[.<ext>]`，新增 `SystemSettings.decisionAuditFullMediaPath` 开关默认 `false` 控制是否输出去 query 后的可读 path） |
| R-08 | §5.4-3、D3-A | `SystemOneDecisionProvider` 的 `stateValue(request.state())`（`SystemOneDecisionProvider.java:122`）会对 state 文本做 JSON 解析 | 文本块内容若恰好是 JSON（如 `{"ticket":123}`），D3-A 拼接成 state 后语义从"一段文本"变成"JSON 对象"，跨 provider 切换时同一 input 得到不同判定 | D3-A 限定"全部为文本块"并规定拼接结果按纯文本发送（或加 rawText 标志）；文档写明该边界与测试 | **已修复**（§5.4-3、§5.6、§7.1、§10 D3、ADR-08：D3-A 拼接全文本块后在 `SystemOneDecisionProvider.requestBody()` 直接 `body.put("state", joinedText)` 跳过 `stateValue()`，并补 JSON 形文本块单测） |

### 12.4 S3（建议）

| 编号 | 位置 | 证据 | 影响 | 修改方向 | 处理结果（作者填） |
|---|---|---|---|---|---|
| R-09 | §6.4-1 | `GatewayNetworkGuard.validateOutboundUrl` 只做本机 DNS 解析与私网判定（`GatewayNetworkGuard.java:22-41`），实际抓取在 Google 侧 | 把作用描述成"SSRF 阻断"会高估：它不能阻止 split-horizon DNS 下上游按公网 IP 抓取；真实收益是"不把内网 hostname 交给上游 + 拦截明显内网 URL" | 改述为"入参侧防御与合规审计"，并说明不替代出口 egress 策略 | **已修复**（§5.3、§6.4-1、§10 D5：已改述为「入参侧防御与合规审计」，明确说明不能替代 split-horizon DNS 下的出口 egress 策略） |
| R-10 | §5.2 注 | NOUL 分支当前不输出 `confidence`（`GatewayDecisionController.java:160-161`、`DecideTool.java:220-221`） | 新增字段属于对外响应契约变化，不应以"顺带"方式夹带 | 单列小 ADR 与验收项，或 P0 不做 | **已修复**（采纳「P0 不做」：§5.2 场景 C 示例与注、§5.6、§7.1、§7.3 验收 1、ADR-10 已明确 P0 保持既有 `NOUL` 响应形状不变） |
| R-11 | §5.2 场景 B 第 3 条 | "归一化为单条 Text block 或 state" 两种落点语义不同 | 实现时二义，测试口径不一 | 统一归一化为单条 Text block，不引入第二种落点 | **已修复**（§5.2 场景 B 第 3 条、§5.6、§7.1、ADR-01：字符串形态 `input` 统一归一化为单条 `DecisionInputBlock.Text`） |
| R-12 | §5.4-4 引用 | `GatewayDecisionToolEnhancer` 实际位于 `ai/core/server/tool/`，不在 `gateway/` | 定位成本，不影响结论 | 补全包路径 | **已修复**（§5.4-4、§5.6 已补全 `ai.core.server.tool.GatewayDecisionToolEnhancer` 及准确文件路径 `core-ai-server/src/main/java/ai/core/server/tool/GatewayDecisionToolEnhancer.java:16-22`） |

### 12.5 需用户拍板的决策（主 agent 建议）

| 编号 | 建议 | 理由 |
|---|---|---|
| D1 | **A**（P0 仅 URI） | 与 core-ng 10 MB 传输上限、1 MB span 预算一致；inline 的价值可由 Files API/签名 URL 替代 |
| D2 | **A**（能力感知默认路由），但必须同时修 R-06 的描述文案 | 否则"默认模型"提示与实际路由冲突 |
| D3 | **A**（文本块拼接），但受 R-08 边界约束 | 保留跨 provider 可移植性 |
| D4 | **A**（显式配置 > 种子兜底） | 避免上线前逐环境补配置；种子表已核实包含所需布尔 |
| D5 | **A**（默认放行公网 HTTPS + 可选白名单），Prod 首发建议直接配白名单 | 兼顾开发效率与生产收口，无需改代码 |
| D6 | **A**（Files API 转存留作 P2） | 避免 P0 引入上传生命周期/配额/GC |

### 12.6 评审结论

- 方案选型（方案 C：统一契约 + 互斥 `input` + URI-only + 能力声明）成立，ADR-01/02/03/06 与源码事实一致。
- 进入实现前必须先修 R-01、R-02、R-03；否则会在编译期或首个 input 请求上直接失败。
- R-04 ~ R-08 需在实现中显式落点与测试，不接受"实现时再说"。
- 本文档 §11.2 已如实列出 5 项未核实项，评审认可该处理方式；其中第 1、2、5 项建议在实现前用 UAT 集群探针一次性收敛，避免把不确定枚举写进校验白名单。

### 12.7 修订说明（v0.2）

1. **固化用户拍板（D1–D6 全部选 A）**：§10 转为已确认决策台账，删除待确认措辞；将 Prod 首发配置 `decisionMultimodalAllowedUriHosts` 白名单收口写入 §8.2 发布步骤。
2. **修复 3 项 S1 阻断（R-01~R-03）**：`SystemOneDecisionProvider` 新增 `protected requestBody(DecisionRequest)` 钩子（ADR-07）供 `CoreAiGatewayDecisionProvider` 覆写；`GatewayCallAuditService.decisionArguments()` 判空 `state != null` 消除 input-only 请求 NPE；在 `ToolCall` 新增 `sanitizeTraceArguments(String)` 经 `ToolExecutor` 精准脱敏 `DecideTool`，不污染 `AgentTracer` 全局行为（ADR-05）。
3. **补齐 5 项 S2 重大落点与验收（R-04~R-08）**：显式定义 `GatewayRoute.model() == null`（legacy 路由）仅支持 text；修正 §6.5 超时现状并将 `GatewayDecisionProvider` HTTP 路径自动构造 180s `DecisionOptions` 列为必做项；统一改造 `LocalToolRuntime` 与 `CliAgent` 两处工具默认模型文案；审计 URI 默认改记 `scheme://host/#<8位hash>[.<ext>]` 并增 `decisionAuditFullMediaPath` 排障开关（ADR-09）；D3-A 纯文本拼接跳过 `stateValue()` 避免 JSON 解析语义漂移（ADR-08）。
4. **采纳全部 4 项 S3 建议（R-09~R-12）**：§6.4 改述为入参侧防御与合规审计；P0 维持 `NOUL` 响应不夹带 `confidence`（ADR-10）；字符串 `input` 统一归一化为单条 `Text` block；补全 `ai.core.server.tool.GatewayDecisionToolEnhancer` 包路径。
5. **前置探针门禁与验收补全**：§8.2 与 §11.2 显式标出第 1、2、5 项未核实项须在实现前经 UAT 集群探针收敛；§7 补齐 R-01~R-08 对应单测与 UAT 验收项。

---

## 13. 修改记录

| 日期 | 版本 | 作者 | 变更说明 |
|---|---|---|---|
| 2026-12-09 | v0.1 | 设计方 | 初稿：完成现状代码核查、Google Decisions API 官方契约核实、4 方案对比、推荐方案详细设计（Q1–Q12 全覆盖）、ADR-01~06 与 D1~D6 待确认决策。 |
| 2026-12-09 | v0.2 | 设计方 | 按主 agent 评审 R-01~R-12（3 S1 / 5 S2 / 4 S3 全部核实并修复）与用户拍板决策 D1–D6（全 A）修订：新增 `requestBody()` 钩子（ADR-07）、`ToolCall.sanitizeTraceArguments` + `ToolExecutor` 脱敏落点（ADR-05）、审计空值保护与 path 短哈希（ADR-09）、legacy 路由与 HTTP 180s 超时补齐、`LocalToolRuntime`/`CliAgent` 默认模型文案修复、D3-A 跳过 `stateValue()`（ADR-08）、P0 保持 `NOUL` 响应不变（ADR-10），并补齐 §7 验收、§8.2 Prod 白名单与实现前探针门禁及 §12 处置记录。 |
| 2026-12-09 | v0.3 | 设计方 | 集群实测收敛 resolution 上游契约：视频块拒绝 `ultra_high`（400，支持 LOW/MEDIUM/HIGH）、图片块接受 `ultra_high`（200，image token 1080→2166）；据此按块类型拆分校验白名单并在解析前拦截视频 `ultra_high`（`INVALID_PROCESSING_OPTION`），同步修正 §3.2、§6 校验表、§5.5 工具描述、§8.2 与 §11.2。 |
| 2026-12-10 | v0.4 | 实现方 | 记录实现完成与 dev E2E：音频块（`audio/mpeg`）200，usage text=1354/audio=18865；PDF 文档块（`application/pdf`）200，usage text=143/image=532；配置用后已全部回滚（provider/model 删除、开关关闭，hub 恢复仅 `decision-1`）。状态更新为已实现，并标注 UAT/Prod 默认关闭、环境级验收待执行。 |
| 2026-12-10 | v0.5 | 实现方 | 完成 UAT 验收并记录结果：文本三路、视频（含 `processing`）、图片/音频/PDF、能力感知路由、审计 path 短哈希脱敏、全部负向错误码与开关回滚均通过；UAT 验收后 `decisionMultimodalEnabled` 已恢复 `false`，`google-decision`/`gemini-decision-1` 保留原状。标注剩余项：CLI 需发版 2.0.105 才能使用 `input` 参数，legacy 路由未在 UAT 单独演练。 |
| 2026-12-10 | v0.6 | 实现方 | 补测验收 6：已发布 CLI 2.0.105 的 `tool describe decide` 含 `input` 参数、模态标签与多模态路由提示；agent 模式实连 UAT 发起 video block（省略 `model`）自动路由 `gemini-decision-1`，返回 `has_fire` noul=0.9087，网关审计行 `source=cli`、media URI 默认脱敏。验收 1–7 全部完成，legacy 路由仍仅由单测覆盖。 |
| 2026-12-10 | v0.7 | 实现方 | 新增管理页 UI 入口：System Configuration → LLM Models → Decision Models，暴露 `decisionMultimodalEnabled`、`decisionMultimodalAllowedUriHosts`、`decisionAuditFullMediaPath` 三项（此前只能走 `PUT /api/admin/system-settings`）；补 3 个前端单测。 |

