# 声音克隆（Voice Cloning）技术设计

> 文档状态：Draft（仅设计，未编码）
> 日期：2026-12-03
> 范围：`core-ai` / `core-ai-api` / `core-ai-server` / `core-ai-server-db-migration` / `core-ai-cli`
> 关联文档：
> - [语音转写（Speech-to-Text）设计](design-speech-transcription.md)
> - [MongoDB 下线设计](design-mongo-decommission.md)
> - `docs/skills/core-ai-cli-manual/references/hub.md`

---

## 0. 用户需求原文

> 「你看看core-ai-server有没有支持声音拷贝 我希望在core-ai-cli的hub指令上支持voice cloning」
>
> 随后补充：「如果不支持就让agy做tech design」

用户给出的 Azure 参考代码要点（仅用于说明目标能力，不作为实现照抄依据）：

```python
endpoint_url = "https://fbruatai.cognitiveservices.azure.com/"
speech_config = speechsdk.SpeechConfig(subscription=speech_key, endpoint=base_endpoint)
speech_config.speech_synthesis_voice_name = "en-US-Ethan:MAI-Voice-2"
speech_synthesizer = speechsdk.SpeechSynthesizer(speech_config=speech_config)
result = speech_synthesizer.speak_text_async(text).get()
```

**需求澄清**：上述示例本质上是使用 Azure **预置音色** `en-US-Ethan:MAI-Voice-2` 做 TTS 合成（dev 环境当前已可通过 `POST /api/speech/synthesis` 传入 `model=azure-speech`、`voice=en-US-Ethan:MAI-Voice-2` 直接调通并返回 200 / `audio/mpeg`），但并不包含克隆能力。用户真正诉求是 **Voice Cloning（声音克隆）**：上传本人授权录音与声音样本，在服务端创建可复用的个人音色档案，并在 `core-ai-cli` 的 Hub 风格命令下完成管理与语音合成。

---

## 1. 现状核对（以源码为准）

以下事实均已逐文件核对当前仓库源码。与任务 brief 不一致之处已明确标注 **【源码纠偏】**。

### 1.1 服务端 TTS 与语音基础设施现状

| 模块 / 文件 | 源码位置 | 核实事实 |
|---|---|---|
| `core-ai-server/.../speech/SpeechSynthesisService.java` | L28, L67–88, L126–130 | `AZURE_SPEECH_MODEL = "azure-speech"`；`synthesize()` 对 `azure-speech` 走内置 `AudioProvider`，其余走 `GatewaySpeechSynthesisProvider`；L77 构造 `new TtsSpec(request.text, request.voice, null, null, request.speed, null, normalizedLanguage(request.language))`；`azureConfigured()` 仅校验 `azureSpeechKey` 与 `azureSpeechRegion` 非空。 |
| `core-ai-server/.../audio/AzureSpeechAudioProvider.java` | L34–54, L72–93, L154–164 | 纯 REST 实现（未引 Azure Speech SDK）；TTS 固定请求 `https://{region}.tts.speech.microsoft.com/cognitiveservices/v1`，输出 `audio-48khz-96kbitrate-mono-mp3`；**当前未使用 `azureSpeechEndpoint`**；`ssml()` 仅生成 `<voice name='...'>`，无 `<mstts:ttsembedding speakerProfileId='...'>`，且命名空间写为 `xmlns:mstts='https://www.w3.org/2001/mstts'`；所有非 2xx 统一抛 `BadRequestException`（HTTP 400）。 |
| `core-ai/.../media/audio/TtsSpec.java` | L6–7 | `record TtsSpec(String text, String voiceId, String ssml, String style, Double speed, Double pitch, String locale)`，无 `speakerProfileId` 字段。 |
| `core-ai-server/.../RenderModule.java` | L34 | `bind(AudioProvider.class, bind(AzureSpeechAudioProvider.class))`，在 `ServerApp.loadPlatformInfrastructure()` 阶段加载，早于 `PlatformApiModule`。 |
| `core-ai-server/.../speech/SpeechSynthesisController.java` | L29–86 | `POST /api/speech/synthesis`，`@PermissionsRequired(PermissionCodes.CHAT_USE)`；JSON body，返回音频字节与响应头 `x-speech-model` / `x-speech-provider` / `x-speech-voice`（L63–65）；接入 `GatewayCallAuditService`（`kind=media`, `operation=synthesize_speech`）。 |
| `core-ai-server/.../speech/SpeechTranscriptionController.java` | L31–59 | `POST /api/speech/transcriptions`，`@PermissionsRequired(PermissionCodes.CHAT_USE)`；受 core-ng 默认 10 MB 请求体上限约束，设置 `MAX_AUDIO_BYTES = 9 * 1024 * 1024`。 |
| `core-ai-server/.../gateway/GatewayAudioController.java` | L38–129 | OpenAI 兼容端点 `POST /api/gateway/v1/audio/transcriptions` 与 `POST /api/gateway/v1/audio/speech`（L86–117），`@PermissionsBypass`，同样设 `MAX_AUDIO_BYTES = 9 * 1024 * 1024`。 |
| `core-ai-server/.../PlatformApiModule.java` | L27–43 | 绑定 `SpeechTranscriptionService`、`SpeechSynthesisService`、`SpeechWebServiceImpl` 并注册上述 4 条语音 HTTP 路由（L35–42）。 |
| `core-ai-api/.../speech/SynthesizeSpeechRequest.java` | L8–29 | 字段仅含 `text`、`model`、`voice`、`language`、`format`、`speed`、`instructions`。 |
| `core-ai-server/.../web/SpeechWebServiceImpl.java` | L24–83 | **【源码纠偏】** 实际包路径为 `ai.core.server.web`（不在 `ai.core.server.speech`）；L47–53 `tokenUrl()` 优先使用 `azureSpeechEndpoint`，未配时回退 `https://{region}.api.cognitive.microsoft.com/sts/v1.0/issueToken`。 |
| `core-ai-server/.../domain/SystemSettings.java` & `settings/SystemSettingsService.java` | `SystemSettings` L57–61；`SystemSettingsService` L138–142, L306–319 | 已完整支持 `azureSpeechKey`（经 `GatewaySecretProtector` 加密）、`azureSpeechRegion`、`azureSpeechEndpoint`。 |
| `core-ai-server/.../rbac/PermissionCodes.java`、`RoleRegistry.java`、`web/auth/PermissionInterceptor.java`、`apiuser/PermissionService.java` | 全文 | `PermissionInterceptor` 为 fail-closed，所有 `/api/*` 路由必须声明 `@PermissionsRequired` 或 `@PermissionsBypass`；`admin` 隐式拥有 `*`；`user`/`member` 默认拥有 `chat.use`；高敏/受控能力（如 `plugin.manage`、`media.compare`、`evaluation.*`）通过独立权限码控制，默认不授给 `user`/`member`。`PermissionService.has()`（L59）对 `userType="api"` 的用户豁免 action 级权限检查。 |
| `core-ai-server/.../ServerApp.java` & `PostgresModule.java` & `build.gradle.kts` | `ServerApp` L53–54, L98–107；`build.gradle.kts` L168–226 | **【源码纠偏】** `core-ai-server` **已完全移除 MongoDB 运行时存储**，`ServerApp.verifyStoreMode()` 强制要求 `sys.store.mode=pg`（"PostgreSQL is the only supported store"），已不存在 `ServerApp.registerMongo()`，`build.gradle.kts` 无 `core-ng-mongo` 依赖。表结构通过 `core-ai-server-db-migration/src/main/resources/db/migration/` 下的 **Flyway SQL** 管理（当前最新为 `V68__normalize_blank_agent_system_prompt_id.sql`）。 |
| `core-ai-server/.../gateway/GatewayImageController.java` | L104–111 | **【核实补充】** core-ng 的 `request.files()` 返回 `Map<String, MultipartFile>`，同一字段名不可重复；仓库既有做法是用唯一 key 前缀区分多文件（如 `mask` + `image*`）。 |

全仓搜索 `customvoice` / `personalvoices` / `speakerProfileId` / `voice.?clon` 无业务代码命中，确认服务端目前完全不支持声音克隆。

### 1.2 CLI 现状

| 文件 | 核实事实 |
|---|---|
| `core-ai-cli/.../speech/SpeechCommand.java` | `speech` 子命令仅注册 `transcribe`、`synthesize`、`models`。 |
| `core-ai-cli/.../speech/SpeechClient.java` | 封装 `models()`、`synthesisModels()`、`synthesize(...)`、`transcribe(...)`；走 `RemoteApiClient`；`MAX_AUDIO_BYTES = 9 MB`；`TRANSCRIBE_TIMEOUT = 10 min`，`MODEL_TIMEOUT = 8s`；支持 `wav/mp3/m4a/mp4/ogg/opus/webm/flac/aac` 的 Content-Type 映射。 |
| `core-ai-cli/.../speech/SpeechSynthesizeCommand.java` | 继承 `HubCommandBase`；支持 `--model`、`--voice`、`--language`、`--format`、`--speed`、`--output`；支持 `--json` 输出元数据。 |
| `core-ai-cli/.../speech/SpeechModelsCommand.java` | 继承 `HubCommandBase`；`--synthesis` 列出 TTS 模型与默认模型。 |
| `core-ai-cli/.../http/RemoteApiClient.java` | L204–214 已有 `postMultipartRequired(String path, Map<String, String> fields, Map<String, MultipartFile> files)`；注意 `files` 参数为 `Map`，与服务端 `request.files()` 一样要求字段名唯一。 |
| `core-ai-cli/.../hub/HubCommandBase.java` & `HubExitCodes.java` | 统一提供 `--json`、`--quiet`、`--server`、`--api-key`、`--insecure`、统一 JSON 错误包 `{"error":{"code","message","status"}}` 与稳定退出码：`0` 成功、`1` 工具/服务端错误、`2` 用法/参数错误、`3` 未认证（401）、`4` 无权限（403）、`5` 不存在（404）、`6` 超时（504/client timeout）。 |
| `core-ai-cli/.../hub/HubInstructions.java` | L14–41 `BODY` 目前覆盖 `mcp`、`api-tool`、`skill`、`agent`、`model`，**尚无 `speech` 段落**。 |
| `docs/skills/core-ai-cli-manual/references/hub.md` | L308–333 仅记录 `speech models` / `speech transcribe`，未涵盖 `synthesize` 与未来的 `voice`。 |

### 1.3 开发环境与 Azure 侧基线事实

- **开发环境**：`core-ai-server.connexup-dev.net` 已配置 `speech_synthesis_model=azure-speech`、`azure_speech_region=eastus2`、`azure_speech_endpoint=https://fbruatai.cognitiveservices.azure.com/`，预置 `en-US-Ethan:MAI-Voice-2` 实测可用（HTTP 200、`audio/mpeg`、24,768 bytes）。
- **dev Azure 资源核对（2026-12-03，只读探针，未创建任何资源）**：

  | 检查项 | `fbruatai`（dev 当前使用） | `fbr-sweden-central-resource`（备选） |
  |---|---|---|
  | 区域 | `eastus2` | `swedencentral` |
  | SKU / Kind | `S0` / `AIServices` | `S0` / `AIServices` |
  | 官方 Personal Voice 区域支持 | 支持 | 支持 |
  | `GET /customvoice/projects?api-version=2026-01-01` | `200`，已存在 `firstProject_PersonalVoice` | `200`，空列表 |
  | 资源级 Personal Voice 门禁 | 已通过（不存在 id 返回 `404 NotFound`，而非 `403`） | 已通过（同左） |

  结论：**dev 不需要切换 Speech 资源**。`fbr-sweden-central-resource` 仅作为未来 EU 数据驻留或同区部署的备选。切换资源的代价是 `azure_speech_key`、`azure_speech_region`、`azure_speech_endpoint` 必须三个一起换（key 与区域绑定），并重新验证预置音色与转写。
- **Azure Custom Voice / Personal Voice REST API（`api-version=2026-01-01`）**：
  1. **准入与区域**：要求 Azure Speech 资源通过 Limited Access Review（Custom Neural Voice / Personal Voice），不支持 F0 免费层；支持区域以官方 Speech regions 表（`tts` 页签）为准，2026-12-03 核对包括 `westeurope`、`eastus`、`eastus2`、`westus2`、`southeastasia`、`eastasia`、`swedencentral`。区域列表是 Azure 侧事实，代码只保留默认白名单并在错误信息中引用同一列表，不据此推导其他区域不可用。
  2. **资源层级与流程**：
     - `PUT {endpoint}/customvoice/projects/{projectId}?api-version=2026-01-01`（JSON：`{"kind":"PersonalVoice","description":"..."}`）
     - `POST {endpoint}/customvoice/consents/{consentId}?api-version=2026-01-01`（multipart：`projectId`、`voiceTalentName`、`companyName`、`locale`、`description`、`audiodata`）
     - `POST {endpoint}/customvoice/personalvoices/{personalVoiceId}?api-version=2026-01-01`（multipart：`projectId`、`consentId`、一个或多个 `audiodata`，单文件上限 30 MB，样本总时长 5–90 秒；响应直接返回 `speakerProfileId` 与初始 `status: "NotStarted"` 及 `Operation-Location` 头）
     - `GET {endpoint}/customvoice/personalvoices/{personalVoiceId}?api-version=2026-01-01` 查询异步处理状态（`NotStarted` / `Running` / `Succeeded` / `Failed`；失败原因如 `SpeakerVerificationFailed`）
     - `DELETE` 级联删除 `personalvoices/{id}` → `consents/{id}`；**不删除** `projects/{projectId}`（project 由部署共享，见 D7/§5.4）
     - 鉴权头：`Ocp-Apim-Subscription-Key`。管理面基址**必须**是 `https://{resource}.cognitiveservices.azure.com`（即 `SystemSettings.azureSpeechEndpoint` 的值），不得回退到 `https://{region}.api.cognitive.microsoft.com`：后者是旧版通用 host，官方 Custom Voice 示例全部使用资源级 host。因此 `azureSpeechEndpoint` 是克隆功能的**硬前置**，缺失时返回 `VOICE_CLONING_ENDPOINT_REQUIRED`，而不是猜测一个 host 发请求。
  3. **合成 SSML**：
     ```xml
     <speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='http://www.w3.org/2001/mstts' xml:lang='en-US'>
       <voice name='MAI-Voice-2'>
         <mstts:ttsembedding speakerProfileId='your-speaker-profile-id'>要朗读的文本</mstts:ttsembedding>
       </voice>
     </speak>
     ```
     支持的 base model：`MAI-Voice-2`、`DragonLatestNeural`、`DragonHDOmniLatestNeural`、`PhoenixLatestNeural`。Personal Voice 跨语种自动识别，无需按语言重建音色。
  4. **合规红线**：Azure 强制要求真人录制同意声明（consent audio），后端自动比对 consent 与 sample 声纹一致性（不一致报 `SpeakerVerificationFailed`），"No unlicensed voice cloning is possible"。
  5. **同意声明文稿与语种**：必须以官方 [verbal-statement-all-locales.txt](https://github.com/Azure-Samples/Cognitive-Speech-TTS/blob/master/CustomVoice/script/verbal-statement-all-locales.txt) 为唯一来源，不得自行撰写。本文用到的两条：
     - `zh-CN`：`我（填入你的姓名）确认我的声音将会被（填入公司名称）使用于创建合成版本语音。`
     - `en-US`：`I [state your first and last name] am aware that recordings of my voice will be used by [state the name of the company] to create and use a synthetic version of my voice.`
     - 官方要求**同意声明语种必须与训练样本语种一致**；`locale` 因此同时约束 consent 与 sample，CLI 必须显式提示"consent 与 sample 用同一语言录制"。
  6. **consent 是异步资源**：`POST /customvoice/consents/{id}` 返回 `status: "NotStarted"` 与 `Operation-Location`；只有当 `GET /customvoice/consents/{id}` 返回 `Succeeded` 后才能创建 personal voice。`GET /customvoice/projects/{id}`、`GET /customvoice/consents/{id}`、`GET /customvoice/personalvoices/{id}` 均存在。

---

## 2. 目标与非目标

### 2.1 目标（v1）

1. **服务端声音克隆管理面**：新增 `/api/speech/voices` CRUD 能力，基于 Azure Personal Voice REST API 完成 `project → consent → personalvoice` 编排、异步状态同步、持久化归属管理与级联清理。
2. **服务端合成无缝集成**：扩展 `POST /api/speech/synthesis`，支持按服务端音色档案 ID（`voiceProfileId`）调用 Azure Personal Voice 合成，同时保证现有预置音色零回归。
3. **CLI Hub 风格完整闭环**：在 `core-ai-cli speech` 下新增 `voice create | list | show | delete | consent-text` 子命令，并扩展 `speech synthesize --voice-profile <id>`，完整遵守 `HubCommandBase` 的 `--json`、退出码与凭据规范。
4. **安全、隐私与合规**：服务端隔离声纹归属、禁止透传原始 `speakerProfileId`、不留存用户原始录音音频、全链路写入 `hub_calls` 审计日志、CLI 明确提示授权声明文案。
5. **可发现性**：在 `HubInstructions` 中补充 `speech` 用法提示，便于外部编码 Agent 自动发现并调用。

### 2.2 非目标（v1）

1. **不做 Web 前端与 Desktop UI**（D12）：v1 聚焦 Server + CLI，前端/桌面作为 v2 扩展点（见 §10）。
2. **不改 OpenAI 兼容端点 `/api/gateway/v1/audio/speech`**（D10）：保持 OpenAI 协议纯度，v1 仅在 `/api/speech/synthesis` 支持 `voiceProfileId`。
3. **不做多厂商克隆适配器**：v1 仅接入 Azure Personal Voice，但数据库 schema 与 DTO 预留 `provider` 字段，便于后续扩展 ElevenLabs / CosyVoice / Fish Speech 等。
4. **不做流式 TTS 与 SSML 透传接口**：延续现有整段合成返回 `audio/mpeg` 字节的契约。
5. **不做细粒度按字符计费账本**：复用现有 `hub_calls` 记录 `characters` 与 `output_bytes`，完整成本核算并入 media cost 体系单独演进。
6. **不支持跨用户/团队共享音色**：v1 严格按 `owner_user_id` 私有隔离（管理员可全局查看/管理），团队共享留作 v2。

---

## 3. 总体架构

### 3.1 组件结构图

```text
+---------------------------------------------------------------------------------+
| core-ai-cli (HubCommandBase: --json / exit codes / credentials)                 |
|                                                                                 |
|  speech voice consent-text   speech voice create|list|show|delete               |
|  speech synthesize --voice-profile <id>                                         |
|            │                                       │                            |
|            └───────────────► SpeechClient ◄────────┘                            |
|                                  │ (RemoteApiClient: JSON / Multipart / Bytes)  |
+----------------------------------┼──────────────────────────────────────────────+
                                   ▼
+---------------------------------------------------------------------------------+
| core-ai-server (PlatformApiModule + PermissionInterceptor + GatewayCallAudit)   |
|                                                                                 |
|  SpeechVoiceController              SpeechSynthesisController                   |
|  - POST   /api/speech/voices        - POST /api/speech/synthesis                |
|  - GET    /api/speech/voices                                                    |
|  - GET    /api/speech/voices/:id           │                                    |
|  - DELETE /api/speech/voices/:id           │                                    |
|            │                               ▼                                    |
|            │                     SpeechSynthesisService                         |
|            ▼                       ├─ voiceProfileId != null                    |
|  SpeechVoiceService ◄──────────────┤    (resolve + ownership + READY check)     |
|    │                │              │    -> TtsSpec(..., voiceProfileRef)         |
|    │                │              └─ voice only -> existing path (unchanged)   |
|    ▼                ▼                               │                           |
| SpeechVoiceStore  AzureCustomVoiceClient            ▼                           |
| (PostgreSQL:      (pure REST, api-version     AudioProvider                     |
|  app.speech_voices) 2026-01-01)               (AzureSpeechAudioProvider)        |
|    │                │                           └─ ssml(): branch on            |
|    │                │                              voiceProfileRef              |
+----┼----------------┼-------------------------------┼────────────────-----------+
     ▼                ▼                               ▼
[PostgreSQL]   [Azure Custom Voice API]        [Azure Speech TTS REST]
app.speech_    {endpoint}/customvoice/         https://{region}.tts.speech.
voices         projects|consents|personalvoices microsoft.com/cognitiveservices/v1
```

### 3.2 创建与轮询时序（INSERT 先行 + consent 异步两段状态机）

Azure 的 consent 是异步资源，必须在 `Succeeded` 之后才能创建 personal voice。同时，任何"先调 Azure 再落库"的顺序都会在进程崩溃/超时时留下无法归属的云端孤儿。因此 v1 的顺序固定为 **先落库、后调 Azure、失败可重入**。

```text
CLI (speech voice create)        SpeechVoiceController / Service        PostgreSQL              Azure Custom Voice API
  │                                        │                              │                             │
  ├─ 本地预校验（存在/格式/总大小/语种） ──┤                              │                             │
  ├─ POST /api/speech/voices (multipart) ─►│                              │                             │
  │                                        ├─ 权限/配额/区域/endpoint 预检 │                             │
  │                                        ├─ 生成 vp_xxx + 确定性 Azure id（project/consent/pv 均由 vp_xxx 派生）
  │                                        ├─ INSERT status=CREATING_CONSENT ──►│                        │
  │                                        ├─ ensureProject（PUT 幂等） ──┼────────────────────────────►│ PUT /projects/{pid}
  │                                        ├─ uploadConsent ──────────────┼────────────────────────────►│ POST /consents/{cid}
  │                                        │◄─ 201/202 NotStarted + Operation-Location ────────────────┤
  │                                        ├─ UPDATE consent_status=RUNNING ───►│                        │
  │◄─ 202 Accepted {id, status:CREATING_CONSENT} ─┤                              │                       │
  │                                        │                              │                             │
   │                                        ├─ 轮询 consent（≤30s，每 2s）─┼────────────────────────────►│ GET /consents/{cid}
   │                                        │◄─ Succeeded / Failed / Running ───────────────────────────┤
   │                                        ├─ Succeeded：POST /personalvoices（同一 pv id，可重入）
   │                                        │                              │                             ├─► POST /personalvoices/{pvid}
   │                                        │◄─ speakerProfileId + NotStarted ──────────────────────────┤
   │                                        ├─ UPDATE status=CREATING_VOICE, consent_status=SUCCEEDED ──►│
   │                                        ├─ 丢弃内存音频字节（不落盘、不存 Blob）                     │
   │                                        ├─ status=CREATING_VOICE ──────┼────────────────────────────►│ GET /personalvoices/{pvid}
   │                                        │◄─ Succeeded / Failed / Running ───────────────────────────┤
   │                                        ├─ UPDATE status=READY / FAILED ────►│                        │
   │◄─ 202 Accepted {id, status:CREATING_VOICE|READY|FAILED} ─┤                 │                        │
   │                                        │                              │                             │
   │  [若 --wait=true（默认 300s），每 2s 轮询]│                              │                             │
   ├─ GET /api/speech/voices/{id} ──────────►├─ SELECT row（只观察/推进 CREATING_VOICE，不再创建）       │
   │                                        ├─ status=CREATING_VOICE ──────┼────────────────────────────►│ GET /personalvoices/{pvid}
   │                                        │◄─ Succeeded / Failed / Running ───────────────────────────┤
   │                                        ├─ UPDATE status=READY / FAILED ────►│                        │
   │◄─ 200 OK {id, status:READY|FAILED} ─────┤                              │                             │
```

关键约束：

1. **确定性 Azure ID**：`azure_project_id` 由部署配置固定（默认 `core-ai-personal-voice`）；`azure_consent_id` 与 `azure_personal_voice_id` 由本地 `id` 派生（如 `vp_01jfk9x2m4n8p3q7` → `vp-01jfk9x2m4n8p3q7-consent` / `vp-01jfk9x2m4n8p3q7`）。Azure 资源 ID 允许 `[A-Za-z0-9][A-Za-z0-9._-]{1,62}[A-Za-z0-9]`，派生规则必须满足长度与字符集。同一 `id` 重试时对同一 Azure 资源做幂等 PUT/POST，不会重复创建。
2. **两段状态分流**：`CREATING_CONSENT` 阶段只查 consent；`CREATING_VOICE` 阶段只查 personal voice。任何一步 `Failed` 都转 `FAILED` 并记录 `failure_code` / `failure_message`；consent 失败时同时把 `consent_status=FAILED`、`consent_failure_code` 写入。
3. **创建窗口**：原始音频不落库（§5.3），personal voice 只能由仍持有样本的 create 请求创建，因此 `POST` 在请求内同步等待 consent（默认 15×2s = 30s），通过后立即 `POST /personalvoices` 并落 `CREATING_VOICE`，随后返回 `202`；超时转 `FAILED` + `CONSENT_VERIFICATION_TIMEOUT`（音频已丢弃，需重新上传）。`GET /:id` 与 §4.7 对账任务只**观察或失败**已存在的行，绝不再发起创建。
4. **刷新节流**：同一行距上次上游查询不足 5 秒时，`GET /:id` 直接返回库内状态，避免客户端高频轮询放大 Azure QPS。

### 3.3 合成时序

```text
CLI (speech synthesize --voice-profile vp_xxx)   SpeechSynthesisController   SpeechSynthesisService   AzureSpeechAudioProvider
  │                                                       │                           │                          │
  ├─ POST /api/speech/synthesis {text, voiceProfileId} ──►│                           │                          │
  │                                                       ├─ synthesize(req, userId) ►│                          │
  │                                                       │                           ├─ 校验 voice/profile 互斥  │
  │                                                       │                           ├─ SpeechVoiceService.resolveForUse(id, userId)
  │                                                       │                           │  (存在 + 归属 + READY + 同区域/资源)
   │                                                       │                           ├─ TtsSpec(..., baseModel, ..., voiceProfileRef)
  │                                                       │                           ├─ synthesize(spec) ──────►│
  │                                                       │                           │                          ├─ 生成 <mstts:ttsembedding> SSML
  │                                                       │                           │                          ├─ POST Azure TTS REST
  │                                                       │                           │◄─ mp3 bytes ─────────────┤
  │◄─ 200 audio/mpeg + x-speech-voice-profile-id ─────────┴───────────────────────────┘                          │
```

---

## 4. 协议与数据模型

### 4.1 PostgreSQL 表结构与 Flyway 迁移

> **【存储架构纠正】**：`core-ai-server` 已全面迁移至 PostgreSQL（见 `ServerApp.java:98-107`），MongoDB 运行时已移除。不再创建 Mongo 集合或 `@MongoEnumValue`，而是新增 Flyway 迁移脚本 `core-ai-server-db-migration/src/main/resources/db/migration/V69__speech_voices.sql`（版本号按合入时的最新迁移号顺延）。

```sql
CREATE TABLE IF NOT EXISTS app.speech_voices
(
    id                      TEXT PRIMARY KEY,
    owner_user_id           TEXT        NOT NULL,
    display_name            TEXT        NOT NULL,
    description             TEXT,
    provider                TEXT        NOT NULL,
    azure_region            TEXT        NOT NULL,
    azure_endpoint          TEXT,
    azure_project_id        TEXT        NOT NULL,
    azure_consent_id        TEXT        NOT NULL,
    azure_personal_voice_id TEXT,
    speaker_profile_id      TEXT,
    consent_status          TEXT,
    consent_failure_code    TEXT,
    base_model              TEXT        NOT NULL,
    locale                  TEXT        NOT NULL,
    voice_talent_name       TEXT        NOT NULL,
    company_name            TEXT        NOT NULL,
    sample_count            INTEGER     NOT NULL,
    sample_total_bytes      BIGINT      NOT NULL,
    status                  TEXT        NOT NULL,
    failure_code            TEXT,
    failure_message         TEXT,
    last_refreshed_at       TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL,
    updated_at              TIMESTAMPTZ NOT NULL,
    deleted_at              TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS speech_voices_owner_active_idx
    ON app.speech_voices (owner_user_id, created_at DESC)
    WHERE deleted_at IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS speech_voices_owner_name_active_uq
    ON app.speech_voices (owner_user_id, lower(display_name))
    WHERE deleted_at IS NULL AND status <> 'FAILED';

CREATE INDEX IF NOT EXISTS speech_voices_status_updated_idx
    ON app.speech_voices (status, updated_at)
    WHERE deleted_at IS NULL AND status IN ('CREATING_CONSENT', 'CREATING_VOICE', 'DELETING');
```

**字段与设计要点**：
- **主键 `id`**：服务端生成带可读前缀的短 ID（如 `vp_` + 16 位随机 base32/base36），避免与 Azure 侧 ID 耦合；Azure 侧 `consentId` / `personalVoiceId` 由该 ID 确定性派生，只用于幂等重试。
- **`azure_personal_voice_id` 与 `speaker_profile_id` 必须可空**：consent 通过前二者尚不存在。它们只在 `CREATING_VOICE` 阶段写入，`READY` 时必须两者都非空（由服务层断言，不依赖数据库约束）。
- **`consent_status` / `consent_failure_code`**：单独记录 Azure consent 的异步状态（`NOT_STARTED` / `RUNNING` / `SUCCEEDED` / `FAILED`），与整体 `status` 分离。consent 失败时整体转 `FAILED`，但保留 consent 侧原因，便于 `voice show` 给出可执行提示。
- **`last_refreshed_at`**：刷新节流与对账任务的判据（§3.2、§4.7）。
- **`azure_region` & `azure_endpoint`**：记录创建该音色时所用的 Azure 资源/区域。若管理员日后更换了 System Settings 中的 Azure Speech 资源/区域，合成时即时检测不匹配并给出明确报错，而不是返回模糊的 Azure 404/400。
- **软删 + 终态**：删除时先标记 `status = 'DELETING'`，调用 Azure 级联删除成功后再设置 `deleted_at = now()`、`status = 'DELETED'`、`speaker_profile_id = NULL`、`azure_personal_voice_id = NULL`（清掉声纹句柄，保留最小审计元数据）。
- **`status` 状态机**：`CREATING_CONSENT` → `CREATING_VOICE` → `READY`；`CREATING_CONSENT` / `CREATING_VOICE` / `READY` / `FAILED` → `DELETING` → `DELETED`。任何非 `DELETED` 状态都不得跳过 `DELETING`。

### 4.2 core-ng 实体、Row 与 DTO 约束清单

开发实现时必须严格遵守 `core-ng` 静态校验（`ClassValidator`）与模块装配规则：

1. **PG 投影类（`PgSpeechVoiceRow` / `PgSpeechVoiceCountRow`）**：
   - 必须在 `PostgresModule.initialize()` 中显式调用 `db().view(PgSpeechVoiceRow.class)` 与 `db().view(PgSpeechVoiceCountRow.class)`（漏注册会导致运行时 500）。
   - 所有字段必须使用包装类型（`Integer`、`Long`、`Boolean`、`ZonedDateTime`、`String`），**禁止**使用原始类型（`int`、`long`、`boolean`、`double`）及 `Object` / `Map<String, Object>`。
   - 列名通过 `@Column(name = "...")` 显式映射。
2. **WebService / Controller DTO（位于 `core-ai-api` 的 `ai.core.api.server.speech` 包）**：
   - 禁止 `Object` 和 `Map<String, Object>`；动态扩展字段如需支持统一用 `String`（JSON 文本）。
   - 枚举必须分离：PG 行/领域枚举 `SpeechVoiceStatus` 的每个值带 `@DBEnumValue("...")`（且不能带 `@Property`，否则 `DatabaseClassValidator` 报 "db enum must not have json annotation"）；WebService 视图枚举 `SpeechVoiceStatusView` 每个值带 `@Property(name = "...")`；在 Store/Controller 中显式转换。**不要**把带 `@Property` 的枚举直接放进 `PgSpeechVoiceRow`。
   - `SpeechVoiceStatus` 与 `SpeechVoiceStatusView` 的取值必须一一对应：`CREATING_CONSENT`、`CREATING_VOICE`、`READY`、`FAILED`、`DELETING`、`DELETED`。外部契约只暴露这些状态，不暴露 `consent_status` 的 Azure 细节（`consentFailureCode` 可作为可选只读字段）。
   - 带默认值的字段必须加 `@NotNull`。
   - 原始 HTTP Controller（`http().route(...)`）返回的 Bean 类型必须在 `PlatformApiModule` 中调用 `http().bean(...)` 注册（如 `SpeechVoiceView`、`ListSpeechVoicesResponse`、`SpeechVoiceConsentTextView`）。
   - `SpeechVoiceView` **不得**包含 `azureProjectId`、`azureConsentId`、`azurePersonalVoiceId`、`speakerProfileId` 任何字段；这些字段只存在于 `PgSpeechVoiceRow` 与内部领域对象。
3. **模块绑定顺序与权限注解**：
   - `PlatformApiModule` 中 `bind()` 立即解析 `@Inject`，顺序必须为：`SpeechVoiceStore`（`PgSpeechVoiceStore`）→ `AzureCustomVoiceClient` → `SpeechVoiceService` → `SpeechSynthesisService` → `SpeechVoiceController` & `SpeechSynthesisController`。
   - 所有 `/api/speech/voices*` 路由方法必须带 `@PermissionsRequired(...)`（`PermissionInterceptor` 默认 fail-closed）。

### 4.3 服务端 HTTP API 设计

所有端点均位于 `/api/speech/voices` 命名空间，与现有 `/api/speech/synthesis`、`/api/speech/transcriptions`、`/api/speech/models` 保持一致。

#### 4.3.1 获取同意声明模板：`GET /api/speech/voices/consent-template`

- **用途**：供 CLI（及未来前端）在录音前展示合规的口头同意文稿，避免用户录错句子导致 Azure 拒审。
- **Query 参数**：`locale`（可选，默认 `zh-CN`；v1 支持 `zh-CN`、`en-US`，其余 locale 返回 400）、`talentName`（可选，用于预览替换）、`companyName`（可选，默认读取系统配置或占位符 `{companyName}`）。
- **权限**：`@PermissionsRequired(PermissionCodes.SPEECH_VOICE_MANAGE)`（或与 list 一致的查看/使用权限，见 D3）。
- **响应（200 OK）**：
  ```json
  {
    "locale": "zh-CN",
    "template": "我（填入你的姓名）确认我的声音将会被（填入公司名称）使用于创建合成版本语音。",
    "rendered": "我，张三，确认我的声音将会被 Acme Corp 使用于创建合成版本语音。",
    "languageRequirement": "consent audio and voice sample must be recorded in the same language",
    "supportedBaseModels": ["MAI-Voice-2", "DragonLatestNeural", "DragonHDOmniLatestNeural", "PhoenixLatestNeural"],
    "defaultBaseModel": "MAI-Voice-2",
    "maxTotalUploadBytes": 9437184,
    "sampleDurationSecondsMin": 5,
    "sampleDurationSecondsMax": 90,
    "audioFormats": {
      "consent": ["wav (16/24/44.1/48 kHz, 16/24/32-bit)", "mp3 (16/24/44.1/48 kHz, 128/192/256/320 kbps)"],
      "sample": ["wav", "mp3"]
    }
  }
  ```
- **文稿来源**：`template` 必须逐字取自官方 `verbal-statement-all-locales.txt`，禁止改写；`rendered` 只做占位替换（中文用 `我，{姓名}，确认...` 的表述是可朗诵形式）。`supportedBaseModels` 的默认值来自 `SystemSettings`（未配置时用上述四个），不得在多处硬编码。

#### 4.3.2 创建克隆音色：`POST /api/speech/voices`（`multipart/form-data`）

- **权限**：`@PermissionsRequired(PermissionCodes.SPEECH_VOICE_MANAGE)`。
- **Multipart 文本字段**：

| 字段 | 必填 | 说明 |
|---|---|---|
| `displayName` | 是 | 音色显示名，1–64 字符，同一用户活跃音色下大小写不敏感唯一 |
| `voiceTalentName` | 是 | 朗读者姓名（须与 consent 录音中念出的姓名一致） |
| `companyName` | 是 | 授权使用方/公司名（须与 consent 录音中念出的机构名一致） |
| `locale` | 否 | 同意声明与样本的录制语种 BCP-47，默认 `zh-CN`。**必须与 `sample` 实际语种一致**，否则 Azure 拒绝或产生不可用的音色；合成时的语言不受此字段限制 |
| `baseModel` | 否 | 基础神经语音模型；白名单 `MAI-Voice-2`（默认）、`DragonLatestNeural`、`DragonHDOmniLatestNeural`、`PhoenixLatestNeural` |
| `description` | 否 | 备注描述，最长 256 字符 |

- **Multipart 文件字段**（受 core-ng `request.files()` 为 `Map<String, MultipartFile>` 约束，字段名必须唯一）：

| 字段名 | 必填 | 说明 |
|---|---|---|
| `consent` | 是 | 同意声明录音。**仅允许 `wav` / `mp3`**；wav 需 16/24/32-bit，mp3 需 128/192/256/320 kbps，采样率 16/24/44.1/48 kHz（Azure consent 格式白名单） |
| `sample` 或 `sample_0`, `sample_1`, ... | 是（至少 1 个，最多 5 个） | 干净人声样本，**仅允许 `wav` / `mp3`**；服务端按 `key.equals("sample") \|\| key.startsWith("sample_")` 收集；样本总时长 5–90 秒，且语种必须与 `locale` 一致 |

- **大小预算与超限处理**：
  - core-ng 默认 `maxEntitySize = 10 MB`（未在 `WebFoundationModule` 覆写），整份 multipart（`consent` + 所有 `sample*` + 表单开销）总上限设为 **`MAX_TOTAL_UPLOAD_BYTES = 9 * 1024 * 1024`（9 MB）**。
  - **体积估算**：90 秒 44.1 kHz 16-bit 立体声 WAV 约 15.9 MB（超限），但 **16 kHz 单声道 16-bit WAV 仅 2.88 MB**，**64 kbps MP3 仅 0.72 MB**。
  - 客户端（CLI）在上传前本地校验总大小；超限时直接给出可执行压缩建议：
    `ffmpeg -i input.wav -ac 1 -ar 16000 -c:a pcm_s16le sample_16k.wav`（或转 MP3 `-b:a 64k`）。
  - 若后续业务确需支持单次上传 >9 MB，可独立评估是否通过 `http().maxEntitySize(35_000_000)` 放宽全站上限，但会放大网关内存占用，**v1 建议维持 9 MB 预算 + CLI 本地压缩提示**（见 D4）。

- **响应**：**`202 Accepted`**（推荐，见 D4），返回 `SpeechVoiceView`：
  ```json
  {
    "id": "vp_01jfk9x2m4n8p3q7",
    "displayName": "stephen-cn",
    "description": "个人演示旁白音色",
    "provider": "azure-speech",
    "region": "eastus2",
    "baseModel": "MAI-Voice-2",
    "locale": "zh-CN",
    "voiceTalentName": "Stephen",
    "companyName": "ChanceTop",
    "sampleCount": 1,
    "status": "CREATING_CONSENT",
    "consentFailureCode": null,
    "failureCode": null,
    "failureMessage": null,
    "ownerUserId": "u_123",
    "createdAt": "2026-12-03T17:10:00Z",
    "updatedAt": "2026-12-03T17:10:02Z"
  }
  ```
  > 注意：**响应中绝不返回 `speakerProfileId`、Azure `projectId`、`consentId`、`personalVoiceId`**，防止客户端绕过服务端或耦合云厂商内部标识。
  > 请求内的时序是：INSERT → `ensureProject` → `createConsent` → 轮询 consent（≤30s，15×2s）→ `createPersonalVoice` → 一次 personal voice 轮询 → 返回 `202`。因此 `202` 时状态通常已是 `CREATING_VOICE`，consent 极快时也可能是 `READY`；consent 校验超时则返回 `202` + `status=FAILED`（`CONSENT_VERIFICATION_TIMEOUT`，音频已丢弃，必须重新上传）。若 consent 上传本身失败（网络/4xx/5xx），本地行保留 `CREATING_CONSENT` 并把 `failure_message` 写入，返回 `502`/`503`，客户端可用同一请求重试（幂等）。

- **并发与内存**：`POST` 会在内存中构造 multipart body（≤9 MB），并受 `Semaphore(2)` 限制同时向上游发起的创建请求数，峰值额外堆占用约 18 MB；这是 v1 的明确取舍（见 D16），不做流式上传。

#### 4.3.3 查询音色列表：`GET /api/speech/voices`

- **权限**：`@PermissionsRequired(PermissionCodes.CHAT_USE)`（允许任何具备语音合成权限的用户查看自己名下的音色；管理员可传 `?all=true` 查看全部用户音色）。
- **Query 参数**：`status`（可选：`CREATING_CONSENT` / `CREATING_VOICE` / `READY` / `FAILED`）、`all`（可选布尔，仅 `admin` 生效；非管理员传 `all=true` 返回 403）。
- **响应（200 OK）**：`ListSpeechVoicesResponse`（含 `voices: List<SpeechVoiceView>`、`defaultBaseModel`、`supportedBaseModels`、`azureConfigured`、`voiceCloningSupportedRegion`）。
- **懒刷新约束**：`list` 接口只读 PostgreSQL，不批量触发 Azure 上游查询，避免 N+1 放大与限流；对仍处于 `CREATING_*` 的条目，由 `GET /api/speech/voices/:id` 触发单条状态刷新。

#### 4.3.4 查询单个音色详情（含状态刷新）：`GET /api/speech/voices/:id`

- **权限**：`@PermissionsRequired(PermissionCodes.CHAT_USE)`；服务层校验归属（`owner_user_id == currentUserId || isAdmin`），非本人且非管理员统一返回 `404` 或 `403`（见 §7 失败矩阵）。
- **状态同步逻辑**：按 `status` 分阶段推进，且受 5 秒刷新节流（`last_refreshed_at`）约束：
  1. **`CREATING_CONSENT`** → 调用 `AzureCustomVoiceClient.getConsent(consentId)`（只观察，不再创建 voice）：
     - `Failed` → 更新 `status = FAILED`、`consent_status = FAILED`、`consent_failure_code`、`failure_code = CONSENT_VERIFICATION_FAILED`、`failure_message`；随后异步尝试删除该 consent（失败留给对账任务）。
     - `Succeeded` 且该行仍在 `CREATING_CONSENT` 超过 2 分钟（说明 create 请求已结束、内存中的样本已丢弃）→ `FAILED` + `VOICE_SAMPLE_UNAVAILABLE`，提示重新上传。
     - `Succeeded` 但仍在 2 分钟内 → 保持 `CREATING_CONSENT`（create 请求正在收尾创建 personal voice）。
     - `NotStarted` / `Running` → 保持 `CREATING_CONSENT`，只更新 `last_refreshed_at`。
  2. **`CREATING_VOICE`** → 调用 `AzureCustomVoiceClient.getPersonalVoice(personalVoiceId)`：
     - `Succeeded` → 更新 `status = READY`、`updated_at = now()`（若 `speaker_profile_id` 仍为空则一并回填）。
     - `Failed` → 解析失败码与原因（如 `SpeakerVerificationFailed`），更新 `status = FAILED`、`failure_code`、`failure_message`。
     - `NotStarted` / `Running` / `Disabling` → 保持 `CREATING_VOICE`。
  3. **`READY` / `FAILED` / `DELETING` / `DELETED`**：不触发上游查询，直接返回库内状态。
  4. **上游异常**：429 透传 `TooManyRequestsException`（保持本地状态不变）；其余 5xx / 网络错误抛 `RemoteServiceException`（502），不改本地状态。**注意**：`AzureCustomVoiceClient` 的 401/403 必须分别映射为 `AZURE_SPEECH_AUTH_FAILED` 与 `AZURE_VOICE_CLONING_NOT_APPROVED`，不能笼统 400。
- **响应的 `status`** 直接取本地状态；`voice show` 在 `CREATING_*` 时附带 `retryAfterSeconds`（建议 CLI 的轮询间隔，固定 2s）。
- **响应（200 OK）**：`SpeechVoiceView`。

#### 4.3.5 删除音色：`DELETE /api/speech/voices/:id`

- **权限**：`@PermissionsRequired(PermissionCodes.SPEECH_VOICE_MANAGE)`（用户可删自己的音色，管理员可删任意音色）。
- **执行流程（幂等级联删除）**：
  1. 校验存在且未删 + 归属权限；将行标记为 `status = DELETING`（`update ... where status in (...)` 保证并发删除只有一个赢家）。
  2. 若 `azure_personal_voice_id` 非空 → `deletePersonalVoice`（404 视为已删除）；若为空（consent 尚未通过）跳过。
  3. `deleteConsent(azureConsentId)`（404 视为已删除；必须在 personal voice 删除之后执行）。若 Azure 返回 409（资源仍在处理），保留 `DELETING` 并返回 `202`，由对账任务重试。
  4. **不删除共享的 `azureProjectId`**（避免影响同环境其他音色）。
  5. 全部成功后更新本地行 `status = DELETED`、`deleted_at = now()`、`speaker_profile_id = NULL`、`azure_personal_voice_id = NULL`。
  6. 若步骤 2 或 3 因 5xx/网络超时失败：保留 `status = DELETING` 并返回 `502`，允许调用方重试 `DELETE /api/speech/voices/:id` 直到彻底清理。
- **`CREATING_CONSENT` / `CREATING_VOICE` 时删除**：允许删除，但语义是"标记撤回 + 尽力清理"，不做同步等待。返回 `202`，`status = DELETING`；对账任务在 Azure 资源进入稳定状态后完成级联删除。**不允许**出现"本地删除成功但 Azure 仍有 consent/voice"的窗口。
- **`FAILED` 行**：如果 `consent_status = FAILED` 且 consent 仍存在，删除流程只需清理 consent；若 `consent_status = SUCCEEDED` 但 personal voice 创建失败，则按普通级联删除处理。
- **响应**：返回 `200 OK` + `{"id":"vp_...","status":"DELETED"}`；未完成时返回 `202 Accepted` + `{"id":"vp_...","status":"DELETING"}`。CLI 在 `--wait` 时轮询到 `DELETED` 或超时。

#### 4.3.6 合成接口扩展：`POST /api/speech/synthesis`

- **`SynthesizeSpeechRequest` 新增字段**：
  ```java
  @Property(name = "voiceProfileId")
  public String voiceProfileId;
  ```
- **服务方法签名（保持不变式）**：
  ```java
  // 保留原签名，内部委托；现有调用点零改动
  public SpeechSynthesis synthesize(SynthesizeSpeechRequest request) {
      return synthesize(request, null);
  }
  // 新增重载，只有 /api/speech/synthesis 传入 userId
  public SpeechSynthesis synthesize(SynthesizeSpeechRequest request, String userId) { ... }
  ```
  `GatewayAudioController`（`@PermissionsBypass`）继续调用 `synthesize(request)`，因此 `userId == null`。服务层必须显式拒绝"`userId == null` 且 `voiceProfileId` 非空"的请求（`400 VOICE_PROFILE_REQUIRES_USER`），避免 OpenAI 兼容面被绕过归属检查。
- **解析与校验规则**：
  1. **互斥校验**：若 `voice` 与 `voiceProfileId` 同时非空 → `400 BadRequestException`（`CONFLICTING_VOICE_PARAMETERS`："specify either voice or voiceProfileId, not both"）。
  2. **无 `voiceProfileId`**：100% 走现有逻辑，零行为变化。
  3. **有 `voiceProfileId`**：
     - 显式传了 `model` 且不等于 `azure-speech` → `400`（`VOICE_PROFILE_MODEL_MISMATCH`）。
     - 省略 `model` → 自动强制路由到 `azure-speech`（不受网关默认 TTS 模型影响）。
     - 校验 `format`：仍仅允许空或 `mp3`（否则 `SPEECH_UNSUPPORTED_FORMAT`）。
     - 调用 `SpeechVoiceService.resolveReadyVoice(voiceProfileId, userId)`：
       - 若记录不存在或已删除 → `404`（`VOICE_PROFILE_NOT_FOUND`）。
       - 若不属于当前用户且非管理员 → `403`（`VOICE_PROFILE_FORBIDDEN`）。
       - 若 `status` 属于 `CREATING_CONSENT` / `CREATING_VOICE` → 做一次带节流的懒刷新；若仍非 `READY` → `409`（`VOICE_PROFILE_NOT_READY`）。
       - 若 `status == FAILED` → `400`（`VOICE_PROFILE_FAILED`），附带 `failureCode`。
       - 若记录的 `azure_region` / `azure_endpoint` 与当前系统设置不一致 → `400`（`VOICE_PROFILE_REGION_MISMATCH`）。
        - `profile.speakerProfileId` 为空视为内部错误（500），不得带着 null 去合成。
      - 构造 `new TtsSpec(request.text, profile.baseModel, null, null, request.speed, null, normalizedLanguage(request.language), profile.speakerProfileId)`（第 8 个位置参数即 `voiceProfileRef`）。
- **响应头**：
  - `x-speech-model: azure-speech`
  - `x-speech-provider: Azure Speech`
  - `x-speech-voice: <profile.displayName>`
  - 新增 `x-speech-voice-profile-id: <profile.id>`
  - 错误响应按 §7 的状态码与 `errorCode`。`GatewayCallAuditService.failureStatus()` 需补 `ConflictException → 409`、`RemoteServiceException → status.code`，否则审计会把 409/502 记成 500。

### 4.4 `TtsSpec` 与 `AzureSpeechAudioProvider.ssml()` 变更设计

- **`TtsSpec`（`core-ai` 模块）**：新增字段使用供应商中立的命名 `voiceProfileRef`，由 `AzureSpeechAudioProvider` 解释为 `speakerProfileId`；不要把 Azure 专有名词写进核心 SPI。
  ```java
  public record TtsSpec(String text, String voiceId, String ssml, String style,
                        Double speed, Double pitch, String locale, String voiceProfileRef) {
      public TtsSpec(String text, String voiceId, String ssml, String style,
                     Double speed, Double pitch, String locale) {
          this(text, voiceId, ssml, style, speed, pitch, locale, null);
      }
  }
  ```
  7 参构造器保留，所有既有调用点（`SpeechSynthesisService`、`GatewaySpeechSynthesisProvider` 等）零改动。
- **`AzureSpeechAudioProvider.ssml(TtsSpec spec)`**：
  - `spec.ssml()` 非空 → 原样返回。
  - `spec.voiceProfileRef()` 非空 → 走 Personal Voice 分支：
    ```xml
    <speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xmlns:mstts='http://www.w3.org/2001/mstts' xml:lang='{localeOrEnUs}'>
      <voice name='{escapeXml(baseModel)}'>
        <mstts:ttsembedding speakerProfileId='{escapeXml(voiceProfileRef)}'>{escapeXml(text)}</mstts:ttsembedding>
      </voice>
    </speak>
    ```
    - `baseModel` 若为空回退 `MAI-Voice-2`；并对 `baseModel` 与 `voiceProfileRef` 做严格字符集校验 + XML 转义。
    - `xml:lang` 默认取 `spec.locale() != null ? spec.locale() : "en-US"`（Personal Voice 实际自动检测语句语种）。
    - **`speed` / `pitch` 在 v1 的克隆分支不保证生效**：官方示例只展示 `ttsembedding` 直接包裹文本，`<prosody>` 嵌在它内部属于未验证结构。实现时先把 `<prosody>` 放在 `mstts:ttsembedding` 外层，并在 dev E2E 实测；若 Azure 拒绝或忽略，则克隆分支直接忽略 `speed`/`pitch`，在 `voice show` / CLI 帮助中说明"克隆音色暂不支持变速变调"。**不得**为了支持这两个参数牺牲预置音色路径。
    - 现有预置音色分支（`voiceProfileRef == null`）保持原逻辑不动，包括其 `xmlns:mstts='https://www.w3.org/2001/mstts'`（线上已验证可用，v1 不改，避免无谓回归）；克隆分支按官方规范使用 `http://`。

### 4.5 CLI UX 设计（Hub 风格）

#### 4.5.1 命令树

```text
core-ai-cli speech
├── models [--synthesis] [--json]                        (已有)
├── transcribe <audio-file> [...]                        (已有)
├── synthesize <text> [--model] [--voice] [--voice-profile <id>]
│              [--language] [--format] [--speed] [--output] [--json]   (扩展)
└── voice                                                (新增)
    ├── consent-text [--locale zh-CN] [--talent-name ...] [--company ...] [--json]
    ├── create --name <displayName> --consent <file> --sample <file> [--sample <file>...]
    │          --talent-name <name> --company <name>
    │          [--locale zh-CN] [--base-model MAI-Voice-2] [--description ...]
    │          [--no-wait] [--timeout-seconds 300] [--json]
    ├── list [--status CREATING_CONSENT|CREATING_VOICE|READY|FAILED] [--all] [--json]
    ├── show <voice-profile-id> [--json]
    └── delete <voice-profile-id> [--yes] [--no-wait] [--json]
```

#### 4.5.2 关键交互细节

1. **同意声明提示（`consent-text` 与 `create` 帮助文案）**：
   - 运行 `core-ai-cli speech voice consent-text --locale zh-CN --talent-name "张三" --company "ChanceTop"` 立即打印需朗读并录制的**官方**同意文稿、音频规格（5–90 秒，16 kHz 单声道 WAV 或 MP3，总包 ≤ 9 MB）、以及"consent 与 sample 必须用同一语言"的提示和下一步 `create` 示例命令。
   - `speech voice create --help` 中明确说明 `--consent` 必须是朗读者本人录制的授权声明，`--sample` 必须为同一人、同一语言、安静环境。
2. **多样本参数与本地预检**：
   - `--sample` 支持重复传入（picocli `List<Path> samples`，1–5 个），`SpeechClient` 映射为 multipart key `sample_0`、`sample_1`...，`consent` 映射为 `consent`。
   - 上传前本地校验：文件均存在、**扩展名仅 `wav`/`mp3`**、`consent + all samples <= 9 MB`；否则退出码 `2`（`USAGE`）并打印 `ffmpeg` 转码命令（`-ac 1 -ar 16000 -c:a pcm_s16le` 或 `-b:a 128k`）。
3. **默认等待（`--wait` 默认 `true`，提供 `--no-wait`）**：
   - `create` 发起 `POST /api/speech/voices` 后，在 stderr 打印 `voice profile created (id=vp_..., status=CREATING_CONSENT), waiting for Azure consent verification...`（`--json` / `--quiet` 时静默）。
   - 每 2 秒轮询 `GET /api/speech/voices/{id}`，直到 `READY`（退出码 `0`）、`FAILED`（退出码 `1`，打印 `failureCode` + `failureMessage`，consent 失败时打印 `consentFailureCode`）或超过 `--timeout-seconds`（默认 **300s**，退出码 `6`，提示用 `speech voice show <id>` 续查）。300s 覆盖"consent 排队 + personal voice 训练"两段异步，120s 不够。
4. **`--json` 输出形状**：
   - `voice create --json` / `voice show --json`：直接输出 `SpeechVoiceView` JSON。
   - `voice list --json`：直接输出 `ListSpeechVoicesResponse` JSON。
   - `voice delete --json`：输出 `{"id":"vp_...","status":"DELETED"}`；未完成时输出 `DELETING`。
   - `synthesize --voice-profile vp_xxx --json`：在现有字段基础上追加 `"voiceProfileId": "vp_xxx"`。
   - 失败时沿用 `HubCommandBase` 统一输出 `{"error":{"code","message","status"}}`。
5. **删除确认**：`delete` 默认要求 `--yes`（Agent/人误删已通过审核的声纹成本高）；未传时退出码 `2` 并提示补 `--yes`，不阻塞读 stdin。`--json` 不改变该规则。
6. **`HubInstructions.java` 与 `hub.md` 更新**：
   - 在 `HubInstructions.BODY` 增加简洁 4 行 `Speech:` 指引：
     ```text
     Speech: core-ai-cli speech models [--synthesis] --json
             core-ai-cli speech transcribe <audio-file> [--language zh-CN] --json
             core-ai-cli speech synthesize "<text>" [--voice <id> | --voice-profile <id>] [--output out.mp3] --json
             core-ai-cli speech voice list|show|create|delete|consent-text --json
     ```
   - 同步补齐 `docs/skills/core-ai-cli-manual/references/hub.md` 的 `speech` 章节（涵盖转写、合成与声音克隆）。

### 4.6 审计设计

复用 `GatewayCallAuditService` + `HubCallAuditService.KIND_MEDIA`（表 `hub_calls`）：

| 操作 | `operation` | `group` | `target` | `argumentsJson`（严禁记录音频字节与 `speakerProfileId`） |
|---|---|---|---|---|
| 创建克隆音色 | `create_voice_profile` | `audio` | `azure-speech` | `{displayName, baseModel, locale, sampleCount, totalBytes}` |
| 删除克隆音色 | `delete_voice_profile` | `audio` | `azure-speech` | `{voiceProfileId}` |
| 克隆音色合成 | `synthesize_speech` | `audio` | `azure-speech` | `{model, voiceProfileId, baseModel, language, format, characters}` |

### 4.7 对账与清理任务（兜底）

新增 `SpeechVoiceReconciliationJob implements core.framework.scheduler.Job`，在 `PlatformApiModule` 中注册：

```java
schedule().fixedRate("speech-voice-reconcile", bind(SpeechVoiceReconciliationJob.class), Duration.ofMinutes(5));
```

每轮处理（每类最多 20 行，多 Pod 用 `SELECT ... FOR UPDATE SKIP LOCKED` 取行，避免重复推进）：

1. `CREATING_CONSENT` 且 `last_refreshed_at < now() - 10min` → 查 consent；`Failed` 走失败与清理；`Succeeded` 且已超出 create 请求窗口 → `FAILED` + `VOICE_SAMPLE_UNAVAILABLE`（音频不落库，后台无法补建 voice）。
2. `CREATING_VOICE` 且 `last_refreshed_at < now() - 10min` → 查 personal voice，按 §4.3.4 流转。
3. `DELETING` 且 `updated_at < now() - 5min` → 重试级联删除；连续失败超过 24h 标记 `failure_code = AZURE_CLEANUP_FAILED` 并打 `WARN`，等待人工介入，不静默丢弃。
4. `FAILED` 且 `consent_status = FAILED` 且 consent 未清理 → 删除 consent（404 视为完成）。
5. **元数据匿名化**：`status = 'DELETED'` 且 `deleted_at < now() - 180 days` 且 `voice_talent_name` / `company_name` 非空 → 将两者置为空字符串（保留主体 ID、时间戳与状态），每轮最多 20 行。
6. 任何分支抛异常只记录日志并继续下一行；单轮失败不影响下一轮。
7. **不允许**后台任务发起"创建 consent"；它只推进已经 INSERT 过的行，避免把对账变成第二个创建入口。

---

## 5. 方案选型（含否决理由）

### 5.1 克隆客户端形态：新建纯 REST `AzureCustomVoiceClient` vs 引入 Azure Speech SDK vs 塞入 `AzureSpeechAudioProvider`

- **选定方案**：在 `core-ai-server` 的 `ai.core.server.audio`（或 `ai.core.server.speech`）包下新建纯 REST 客户端 `AzureCustomVoiceClient`，与 `AzureSpeechAudioProvider` 并列，共用 `SystemSettingsService` 凭据解析；仅在 `AzureSpeechAudioProvider` 中做 `ssml()` 的 `<mstts:ttsembedding>` 最小扩展。
- **否决方案 A（引入 Microsoft Cognitive Services Speech Java SDK）**：
  1. Azure Speech Java SDK 依赖平台相关 JNI/native 动态库（Linux glibc/musl、Windows、macOS 分别打包），体积数十 MB，增加 Docker 镜像与 CI 构建复杂度，与容器化轻量部署背道而驰。
  2. Custom Voice 管理面（projects / consents / personalvoices）官方本身就是 REST API，SDK 并不提供比 REST 更轻量的抽象。
  3. 现有 `AzureSpeechAudioProvider` 已经验证纯 REST + `core.framework.http.HTTPClient` 稳定可靠，无需引入重型 SDK。
- **否决方案 B（把克隆 CRUD 全部放进 `AudioProvider` SPI）**：
  1. `AudioProvider` 定义在 `core-ai` 核心模块（`ai.core.media.audio.AudioProvider`），职责是通用的 `synthesize` / `transcribe` 推理 SPI，被多模块依赖。
  2. Voice Cloning 的 `project / consent / personalvoice` 是强耦合 Azure 合规模型的管理面长流程，放进 `AudioProvider` 会污染核心 SPI；放在 server 侧 `AzureCustomVoiceClient` 职责清晰、易于单测和未来多厂商替换。

### 5.2 合成接口标识：服务端 `voiceProfileId` vs 客户端透传 raw `speakerProfileId`

- **选定方案**：`SynthesizeSpeechRequest` 只接受服务端托管的 `voiceProfileId`，由服务端查库验证归属和状态后再映射为 `speakerProfileId`。
- **否决方案（允许客户端直接传 `speakerProfileId`）**：
  1. **严重越权风险**：一旦泄露任意 UUID，任意拥有 `chat.use` 的用户即可盗用他人声纹合成语音，突破多用户隔离与合规撤销边界。
  2. **破坏删除语义**：即使在本地删除音色，若上游存在延迟或历史 ID 泄露，无法在服务端入口即时阻断。
  3. **绑定云厂商**：`speakerProfileId` 是 Azure 专有概念，暴露到公有 API 后未来切换或扩展其他克隆引擎时无法平滑迁移。

### 5.3 原始音频（consent & sample）留存策略：不留存 vs 存入对象存储（Azure Blob）

- **选定方案**：服务端**不持久化**用户上传的 consent 与 sample 音频；读取后直接转发至 Azure Custom Voice API，请求结束后由 core-ng 临时上传文件机制立即清理，内存中不缓存。
- **否决方案（持久化到 Azure Blob / `FileService`）**：
  1. 声音样本与同意录音属于高敏生物识别/个人隐私数据，多存一份即多一份泄露面与合规留存/删除负担。
  2. Azure Custom Voice 侧已保存 consent 记录与声纹特征，core-ai 侧无需保留原始音频即可完成全部合成与删除闭环；元数据（`voiceTalentName`、`companyName`、`locale`、`sampleCount`、`sampleTotalBytes`、`createdAt`）与 `hub_calls` 审计记录已足够满足合规追溯。

### 5.4 Azure Project 粒度：全部署共享 1 个 `PersonalVoice` Project vs 每用户 / 每音色建 1 个 Project

- **选定方案**：每个环境/部署共享一个固定命名的 `PersonalVoice` Project（如 `core-ai-pv` 或可配 `azure_custom_voice_project_id`，默认 `core-ai-personal-voice`），在首次创建时通过 `PUT /customvoice/projects/{id}` 幂等创建；进程内"已存在"缓存只是减少一次往返的优化，不作为正确性依赖（多 Pod 各 PUT 一次是安全的）。删除音色时只删 `personalvoice` 与 `consent`，不删 `project`。
- **否决方案（每音色建 1 个 Project）**：
  1. 每次创建多 1 次网络往返、删除多 1 次级联清理，失败组合呈指数增加。
  2. 易触碰 Azure Speech 资源的 Project 数量上限。
  3. 仅一个共享 Project 即可承载不同 `locale` 的 consent 和不同用户的 personalvoice，归属隔离由 `core-ai-server` PostgreSQL 层强制保障。

### 5.5 OpenAI 兼容端点 `/api/gateway/v1/audio/speech` 是否支持克隆音色

- **选定方案（v1 不支持）**：`GatewayAudioController` 保持纯 OpenAI 协议语义，仅走现有 `voice` 预置音色。
- **否决理由**：
  1. OpenAI 官方 `/v1/audio/speech` 没有 `voiceProfileId` 字段；如果硬加私有字段，标准 OpenAI SDK 需要通过 `extra_body` 才能传。
  2. `GatewayAudioController` 标注了 `@PermissionsBypass`（针对外部 API Key / SDK 网关流量），与 `/api/speech/*` 的内部用户 RBAC / 音色归属隔离模型存在差异，v1 贸然打通会增加权限边界复杂度。
  3. **v2 扩展路径**：若后续有外部 SDK 诉求，可约定 `voice = "profile:<voiceProfileId>"` 并在 `GatewayAudioController` 中显式执行归属校验。

### 5.6 权限模型：新增 `speech.voice.manage` vs 复用 `chat.use`

- **选定方案**：新增 `PermissionCodes.SPEECH_VOICE_MANAGE = "speech.voice.manage"`：
  - **创建 / 删除 / 查看 consent 模板**：要求 `speech.voice.manage`。
  - **列出 / 查看 / 合成使用自己名下已就绪音色**：仅要求 `chat.use`（允许管理员先替普通成员或给特定角色开放克隆，或用户被回收克隆权限后仍可使用已创建音色）。
  - **默认角色分配**：遵循 `RoleRegistry.java` 中 `plugin.manage` / `media.compare` / `evaluation.*` 的先例——`admin` 隐式拥有，`DEFAULT_ROLES` 中 `user` 和 `member` **默认不授予**，管理员可在 Roles UI 按需勾选。
  - **必须注册进 `PermissionCodes.ALL`**：否则 RBAC 配置校验与 Roles UI 复选框都不会识别该权限码。
  - **API 用户禁止创建/删除**：`PermissionService.has()` 对 `userType="api"` 豁免 action 级权限检查，因此 `SpeechVoiceService.create()` / `delete()` 必须额外校验 `permissionService.isApiUser(userId)` 并返回 `403`（`VOICE_CLONING_API_USER_FORBIDDEN`）。

---

## 6. 决策台账（D1–D17）

| 编号 | 议题 | 候选方案 | 推荐方案 | 状态 |
|---|---|---|---|---|
| **D1** | 克隆客户端位置与形态 | A. 新建纯 REST `AzureCustomVoiceClient` + 最小扩展 `AzureSpeechAudioProvider.ssml()`<br>B. 引入 Azure Speech Java SDK<br>C. 全部扩展进 `AudioProvider` SPI | **A**：零 native 依赖、不污染 `core-ai` 通用 SPI、与现有 REST 架构一致 | 已确认（2026-12-03 按推荐方案实施） |
| **D2** | 持久化存储引擎与表模型 | A. PostgreSQL 关系表 `app.speech_voices`（Flyway `V69__speech_voices.sql`）<br>B. `PgDocumentStore` 纯 JSONB 表<br>C. MongoDB 集合（**已不可行**：`ServerApp` 已移除 Mongo 运行时） | **A**：与当前 PG 架构完全一致，支持归属索引、重名唯一约束与状态筛选 | 已确认（架构约束） |
| **D3** | 多用户隔离与 RBAC 权限 | A. 按 `owner_user_id` 私有隔离 + `admin` 可见全部；新增 `speech.voice.manage`（默认仅 `admin`，Roles UI 可授予 `user`），合成/查看用 `chat.use`<br>B. 全部直接挂在 `chat.use`，所有登录用户均可克隆<br>C. 仅 `admin` 可创建/删除，禁止 `api` 用户创建 | **A**（含 `create`/`delete` 禁止 `userType=api`）：兼顾合规风险可控与后续自助放开；若团队希望 dev/全员开箱即用，可在 Roles UI 把 `speech.voice.manage` 授予对应角色，无需改代码 | 已确认（2026-12-03 按推荐方案实施） |
| **D4** | 创建接口同步/异步与上传上限 | A. `POST /api/speech/voices` 返回 `202 Accepted` + `GET /:id` 懒刷新 + CLI 默认 `--wait` 轮询（默认 300s）；总上传上限 9 MB + CLI 压缩提示<br>B. 服务端同步阻塞等 Azure 完成后返回 200<br>C. 调大 core-ng 全站 `maxEntitySize` 至 35 MB | **A**：避免 Ingress 60s 超时、无后台状态机线程、多 Pod 无状态；9 MB 足够承载 90s 16kHz WAV（~2.9 MB）或 MP3（~0.7 MB） | 已确认（2026-12-03 按推荐方案实施） |
| **D5** | 合成参数与默认 Base Model | A. `SynthesizeSpeechRequest` 新增 `voiceProfileId`，与 `voice` 互斥；省略 `model` 时自动路由 `azure-speech`；默认 base model = `MAI-Voice-2`（可按音色在创建时指定，也支持 `SystemSettings` 覆写全局默认）<br>B. 允许透传 raw `speakerProfileId`<br>C. 默认 base model = `DragonLatestNeural` | **A**：默认 `MAI-Voice-2` 与用户示例一致且为最新一代；如需兼容无 MAI 权限的区域/订阅，创建时可通过 `--base-model DragonLatestNeural` 覆盖。`MAI-Voice-2.1` 为 preview，v1 不作为默认 | 已确认（2026-12-03 按推荐方案实施） |
| **D6** | CLI 命令形态与删除确认 | A. `core-ai-cli speech voice consent-text\|create\|list\|show\|delete` + `speech synthesize --voice-profile <id>`；`delete` 强制 `--yes`（不阻塞 stdin）；同步更新 `HubInstructions` | **A**：完全遵循 `HubCommandBase` 规范；`--yes` 防止 Agent/人误删已通过审核的声纹 | 已确认（2026-12-03 按推荐方案实施） |
| **D7** | 生命周期、级联删除与音频留存 | A. 共享 1 个 Azure `PersonalVoice` Project；删除音色级联删 Azure `personalvoice` + `consent`（不删 project），本地软删并清空 `speaker_profile_id`；原始音频不存 Blob/不落盘<br>B. 每音色独立 Project<br>C. 备份原始音频到 Azure Blob | **A**：数据最小化、符合隐私与 Responsible AI 要求、清理路径最短且可重试 | 已确认（2026-12-03 按推荐方案实施） |
| **D8** | 错误映射粒度 | A. 细粒度映射（400/403/404/409/429/502/503）+ 明确 errorCode 与可执行修复建议<br>B. 沿用现有 `AzureSpeechAudioProvider` 全部映射为 400 | **A**：CLI 与 Agent 依赖 HTTP 状态码映射 `HubExitCodes`（403→4、404→5、429/502→1），必须区分鉴权/权限/配额/校验失败 | 已确认（2026-12-03 按推荐方案实施） |
| **D9** | 成本、配额与限流 | A. 每用户活跃音色数上限（默认 5 个，管理员可配/豁免）+ 创建速率限制（每用户 5 次/小时，PG 计数）<br>B. 不设应用层配额，完全依赖 Azure 侧上限 | **A**：Azure Personal Voice 创建不收训练费，但**按 profile 数量收存储费**、合成按字符计费（高于标准 Neural），且 Limited Access 账号有滥用封禁风险。`@LimitRate` 只能按 `group + clientIP`，不能按用户，必须在 PG 层实现配额与速率窗口（见 D15） | 已确认（2026-12-03 按推荐方案实施） |
| **D10** | 兼容性与 OpenAI 端点范围 | A. 现有 `voice` 预置音色 100% 兼容；v1 不在 `/api/gateway/v1/audio/speech` 暴露 `voiceProfileId`<br>B. 同步在 `/api/gateway/v1/audio/speech` 支持 `voice=profile:<id>` | **A**：保持 OpenAI 兼容面协议纯度与安全边界，v2 再按需扩展 | 已确认（2026-12-03 按推荐方案实施） |
| **D11** | Azure Endpoint 解析一致性 | A. `AzureCustomVoiceClient` **必须**使用 `SystemSettings.azureSpeechEndpoint`（`https://{resource}.cognitiveservices.azure.com`）；缺失时直接报 `VOICE_CLONING_ENDPOINT_REQUIRED`，不回退 region host。TTS 合成仍走现有 `https://{region}.tts.speech.microsoft.com` | **A**：官方 Custom Voice 管理面示例使用资源级 host；region host 回退会制造"配置看似可用、实际 404"的假象 | 已确认（2026-12-03 按推荐方案实施） |
| **D12** | 前端与 Desktop 范围 | A. v1 仅 Server + CLI，Web 前端与 Desktop 留作 v2<br>B. v1 同步做 Web 管理页与录音界面 | **A**：聚焦用户核心诉求，快速交付闭环，接口设计对未来 Web/Desktop 零改造成本 | 已确认（2026-12-03 按推荐方案实施） |
| **D13** | `speech voice delete` 并发/孤儿处理 | A. 状态先置 `DELETING`，上游删成功后置 `DELETED`；上游失败保留 `DELETING` 支持重试<br>B. 先本地删除，上游异步尽力清理 | **A**：避免本地已删但 Azure 仍残留声纹（违反用户撤回同意的合规要求） | 已确认（2026-12-03 按推荐方案实施） |
| **D14** | `consent` / `sample` 录制语种与合成语种策略 | A. `locale` 必填/默认 `zh-CN`，同时约束 consent 与 sample 的录制语种（二者必须一致）；合成时允许不传 `language` 或传任意语种（发挥 Personal Voice 跨语言能力）<br>B. `locale` 只约束 consent | **A**：官方明确"同意声明语种必须与训练数据语种一致"，只约束 consent 会让用户在 sample 用另一语言时踩坑 | 已确认（2026-12-03 按推荐方案实施） |
| **D15** | 配额与速率限制的实现位置 | A. PG 层原子实现（`count active voices` + `insert` 放在同一事务；速率窗口用 `hub_calls` 或 `speech_voice_creations` 计数）<br>B. `@LimitRate` 注解 | **A**：core-ng `LimitRateInterceptor` 的 key 是 `group + clientIP`，且是单 Pod 内存计数，无法表达"每用户 5 个/5 次每小时" | 已确认（按 A 实施） |
| **D16** | multipart 上传体的构造方式 | A. 复用现有 `AzureSpeechAudioProvider.multipart()` 的内存拼接模式（≤9 MB），配 `Semaphore(2)` 限制并发创建<br>B. JDK HttpClient 流式上传 `MultipartFile.path`<br>C. 引入 HttpComponents | **A**：与仓库现有 ASR multipart 实现一致；9 MB × 2 的瞬时堆开销可接受，且避免第二套 HTTP 栈。流式方案留待 v2 若真需要 >9 MB | 已确认（按 A 实施） |
| **D17** | 异步 consent 的推进方式 | A. `GET /:id` 懒推进 + `schedule().fixedRate` 对账任务兜底（`FOR UPDATE SKIP LOCKED`）<br>B. `POST` 内同步阻塞等待 consent<br>C. 独立消息队列/后台 worker | **A**：无客户端轮询也能收敛；不引入新中间件；多 Pod 安全。B 会触碰 Ingress 超时，C 超出 v1 范围 | 已确认（按 A 实施） |

---

## 7. 失败矩阵

| 场景 | 触发条件 / 上游信号 | 服务端 HTTP 状态码 | 服务端 `errorCode` | 用户可读提示（摘要） | CLI `HubExitCodes` |
|---|---|---|---|---|---|
| Azure Speech 未配置 | `azureSpeechKey` 或 `azureSpeechRegion` 为空 | `400` | `SPEECH_NOT_CONFIGURED` | Azure Speech is not configured on this server | `1` (TOOL_ERROR) |
| 管理面 endpoint 缺失 | `azureSpeechEndpoint` 为空 | `400` | `VOICE_CLONING_ENDPOINT_REQUIRED` | set the Azure Speech endpoint (`https://<resource>.cognitiveservices.azure.com`) before using voice cloning | `1` |
| 区域不支持 Personal Voice | `azureSpeechRegion` 不在支持列表（`westeurope`/`eastus`/`eastus2`/`westus2`/`southeastasia`/`eastasia`/`swedencentral`） | `400` | `VOICE_CLONING_REGION_UNSUPPORTED` | Azure region `<r>` does not support Personal Voice (supported: ...) | `1` |
| 未开通 Limited Access 或 F0 免费层 | Azure 返回 `403`（含 `Forbidden` / `AccessDenied` / `Free tier` / `LimitedAccess`） | `403` | `AZURE_VOICE_CLONING_NOT_APPROVED` | Azure Speech resource is not approved for Personal Voice (Limited Access required, F0 tier unsupported) | `4` (FORBIDDEN) |
| Azure key 无效或区域不匹配 | Azure 返回 `401` / `401 Unauthorized` | `502` | `AZURE_SPEECH_AUTH_FAILED` | Azure Speech rejected the configured key; check the key and region pair | `1` |
| 无权限创建/删除音色 | 用户无 `speech.voice.manage` 权限 | `403` | `FORBIDDEN` | permission required: speech.voice.manage | `4` (FORBIDDEN) |
| API 用户尝试克隆 | `userType=api` | `403` | `VOICE_CLONING_API_USER_FORBIDDEN` | voice cloning is not available to API-key users | `4` |
| 越权使用/查看/删除他人音色 | `owner_user_id != currentUserId` 且非 `admin` | `403` | `VOICE_PROFILE_FORBIDDEN` | you do not have access to this voice profile | `4` (FORBIDDEN) |
| `voiceProfileId` 不存在或已删除 | 库中无活跃记录 | `404` | `VOICE_PROFILE_NOT_FOUND` | voice profile not found: `<id>` | `5` (NOT_FOUND) |
| 音色尚在创建中（未就绪） | 合成时状态为 `CREATING_CONSENT` / `CREATING_VOICE`（懒刷新后仍非 `READY`） | `409` | `VOICE_PROFILE_NOT_READY` | voice profile `<id>` is still being created; retry after status becomes READY | `1` |
| 音色创建已失败 | 合成时状态为 `FAILED` | `400` | `VOICE_PROFILE_FAILED` | voice profile `<id>` failed: `<failureCode>: <failureMessage>` | `1` |
| 声纹校验失败 | Azure 轮询返回 `Failed` + `SpeakerVerificationFailed` | `200`（`GET` 状态体中 `status=FAILED`）；CLI `--wait` 报失败 | `SPEAKER_VERIFICATION_FAILED` | Speaker verification failed: consent audio and voice sample(s) must be recorded by the same speaker in a quiet environment | `1` |
| 同意声明校验失败 | consent 轮询返回 `Failed`（文本不符/噪音过大/语种不匹配） | `200`（`GET` 状态体中 `status=FAILED` + `consentFailureCode`） | `CONSENT_VERIFICATION_FAILED` | Consent audio verification failed; run `core-ai-cli speech voice consent-text` and re-record in the same language as the sample | `1` |
| consent 尚未完成 | `CREATING_CONSENT` 时合成 | `409` | `VOICE_PROFILE_NOT_READY` | consent verification is still running; poll `voice show <id>` | `1` |
| 样本时长/格式/大小不符 | 缺少 `consent` 或 `sample`；扩展名不是 wav/mp3；总大小 >9 MB；或 Azure 400（<5s 或 >90s / 损坏音频） | `400` | `INVALID_VOICE_AUDIO` / `AUDIO_TOO_LARGE` | 明确指出大小上限 9 MB（附 `ffmpeg` 转码命令）或 Azure 要求 5–90 秒干净人声 | `2`（本地预检）/ `1`（服务端） |
| `voice` 与 `voiceProfileId` 冲突 | 合成请求同时传了两个字段 | `400` | `CONFLICTING_VOICE_PARAMETERS` | specify either voice or voiceProfileId, not both | `1` / `2`（CLI 本地预检为 `2`） |
| `voiceProfileId` 与 `model` 不匹配 | 传了 `voiceProfileId` 且显式传 `model != azure-speech` | `400` | `VOICE_PROFILE_MODEL_MISMATCH` | voiceProfileId is only supported with model 'azure-speech' | `1` |
| 网关侧带 `voiceProfileId` | `userId == null`（`/api/gateway/v1/audio/speech`） | `400` | `VOICE_PROFILE_REQUIRES_USER` | voiceProfileId is not supported on the OpenAI-compatible endpoint | `1` |
| 音色区域/资源与当前配置漂移 | `profile.azureRegion != currentRegion` 或 `profile.azureEndpoint != currentEndpoint` | `400` | `VOICE_PROFILE_REGION_MISMATCH` | voice profile was created in region `<old>`, but server is now configured for `<new>` | `1` |
| 音色重名 | 活跃音色同名（数据库唯一索引冲突） | `409` | `VOICE_NAME_DUPLICATE` | a voice profile with this name already exists; choose another `--name` | `1` |
| 超出个人配额 | 活跃音色数达到每用户上限（5） | `429` | `VOICE_QUOTA_EXCEEDED` | voice profile quota exceeded (5 active profiles per user); delete an unused profile first | `1` |
| 创建频率超限 | 每用户 5 次/小时窗口超限 | `429` | `VOICE_CREATION_RATE_LIMITED` | too many voice creation attempts; retry later | `1` |
| Azure 429 限流 | 上游返回 HTTP 429（透传 `Retry-After` 提示） | `429` | `AZURE_SPEECH_RATE_LIMITED` | Azure Speech rate limit exceeded; retry after `<N>`s | `1` |
| Azure 5xx / 网络错误 | 上游返回 5xx 或连接异常 | `502` | `AZURE_SPEECH_UPSTREAM_ERROR` | Azure Speech upstream error (HTTP `<code>`), please retry later | `1` |
| 落库后上游调用失败 | INSERT 成功、consent/voice 调用失败 | `502`（本地行保留 `CREATING_*` + `failure_message`） | `AZURE_SPEECH_UPSTREAM_ERROR` | request is recorded as `<id>`; retry the same request or `voice show <id>` | `1` |
| DB 写入失败 | INSERT/UPDATE 抛 SQL 异常 | `500` | `INTERNAL_ERROR` | internal error, no Azure resource was created | `1` |
| CLI `--wait` 轮询超时 | 超过 `--timeout-seconds`（默认 300s）仍为 `CREATING_*` / `DELETING` | N/A（客户端超时） | `timeout` | timed out waiting for voice profile `<id>`; check later with `core-ai-cli speech voice show <id>` | `6` (TIMEOUT) |

> **注意**：core-ng 的 `HTTPErrorHandler` 用 `@ResponseStatus` 或 `RemoteServiceException.status` 决定状态码，`ConflictException` 自带 409。`GatewayCallAuditService.failureStatus()`（L160–167）目前只覆盖 400/401/403/404/429/500，必须补 `ConflictException → 409` 与 `RemoteServiceException → status.code`，否则审计把 409/502 记成 500。CLI 侧 `HubCommandBase.apiCodeFor()` 对 409 落到默认分支（`bad_request`）、对 502/503 映射 `server_unavailable`；若要给 409 单独文案，需在该方法补一行，不改变退出码（仍为 1）。

---

## 8. 成本、配额与合规考量

1. **Azure 计费机制**：
   - **创建 + 声纹存储**：创建 personal voice 本身不收训练费，但**按保存的 voice profile 数量收取存储费**（官方按"每 1,000 个 profile / 月"计价；第三方资料约 $600/1,000 profiles/月，即约 $0.6/profile/月，最终以合同价为准）。因此 `FAILED` 行、创建后不用的音色、以及删除后未清理的 Azure 资源都会持续产生费用，配额与对账不是可选项。
   - **合成推理计费**：按合成字符数计费，Personal Voice / 高级神经基础模型（如 `MAI-Voice-2`、`DragonLatestNeural`）单价高于标准 Neural TTS（具体费率以 Azure 对应区域最新价目表为准）。
2. **风险与防滥用控制**：
   - **权限收敛**：默认仅 `admin` 持有 `speech.voice.manage`，普通用户由管理员按需在 Roles UI 授予；`api` 用户禁止创建/删除。
   - **数量配额**：每用户默认最多保留 **5 个**活跃音色（`CREATING_CONSENT` + `CREATING_VOICE` + `READY`），在 PG 里用"计数 + 插入"同一事务原子实现；`FAILED` 不计入配额（鼓励清理），但不得无限堆积。
   - **频率限制**：每用户 **5 次创建/小时**，用 `hub_calls` 中 `create_voice_profile` 的时间窗口计数或独立计数表实现；`@LimitRate` 只能按 IP，不适用。
   - **失败清理**：`FAILED` 行留下的 consent 由对账任务删除；`DELETING` 行由对账任务重试，避免"已不用但仍在计费的 Azure 资源"。
   - **合规自证**：`app.speech_voices` 记录 `owner_user_id`、`voice_talent_name`、`company_name`、`locale`、`created_at` 与 `deleted_at`，配合 `hub_calls` 审计记录，可完整回溯"谁在何时为谁创建/使用/删除了哪条音色"。
3. **数据留存**：
   - 原始 consent / sample 音频**不留存**（§5.3）。
   - `voice_talent_name` / `company_name` 属于合规追溯所需的元数据：软删后保留；**180 天**后由维护任务清空这两个字段（保留 `owner_user_id`、时间戳与 Azure 侧同意记录），避免无限期保留个人身份信息。v1 先落地字段与清理路径，任务可与对账任务共用调度。

---

## 9. 兼容性与回归防护

1. **现有预置音色合成零回归**：
   - 未传 `voiceProfileId` 时，`SpeechSynthesisService.synthesize(request)`、`TtsSpec` 7 参构造器、`AzureSpeechAudioProvider.ssml()` 原路径逻辑完全不变；`model=azure-speech` + `voice=en-US-Ethan:MAI-Voice-2` 行为保持一致。
   - 新增 `synthesize(request, userId)` 重载，原 1 参签名保留并委托；`GatewayAudioController.java:103` 与 `SpeechSynthesisController.java:57` 两个调用点都不需要改签名，避免编译期回归。
2. **现有 CLI 参数与脚本零破坏**：
   - `core-ai-cli speech models`、`speech transcribe`、`speech synthesize "<text>" --voice ...` 的既有参数、stdout/stderr 约定、退出码与 JSON 字段全部保持向后兼容。
   - `speech synthesize` 仅在显式使用 `--voice-profile` 时在 `--json` 输出追加 `voiceProfileId` 字段。
3. **OpenAI 兼容面隔离**：
   - `/api/gateway/v1/audio/speech` 不新增字段、不改协议；`GatewayAudioController` 调 `synthesize(request)` 时 `userId == null`，若透传了 `voiceProfileId` 则服务层直接拒绝（`VOICE_PROFILE_REQUIRES_USER`），不会出现"绕过归属检查"的路径。

---

## 10. 测试与验证计划

### 10.1 单元测试（全本地、无外网依赖）

| 模块 | 测试类 | 覆盖要点 |
|---|---|---|
| `:core-ai` | `TtsSpecTest` | 7 参旧构造器向后兼容（`voiceProfileRef == null`）；8 参构造器保留值。 |
| `:core-ai-server` | `AzureSpeechAudioProviderTest`（扩展现有） | ① `voiceProfileRef == null` 时 SSML 与现状逐字一致；② `voiceProfileRef != null` 时生成 `<voice name='MAI-Voice-2'><mstts:ttsembedding speakerProfileId='...'>`；③ `speed` / `pitch` 的 `<prosody>` 位于 `<mstts:ttsembedding>` 外层（不嵌套）；④ XML 特殊字符转义防注入；⑤ `spec.ssml()` 优先级最高。 |
| `:core-ai-server` | `AzureCustomVoiceClientTest` | 使用本地 stub HTTP server 覆盖：`PUT project` 幂等与缓存、`POST consent` multipart 构造、`GET consent` 状态解析（`NotStarted`/`Running`/`Succeeded`/`Failed`）、`POST personalvoice` 多 `audiodata` 分段构造与解析 `speakerProfileId`、`DELETE` 404 幂等、403（Limited Access/F0）/401/429/5xx 错误映射、**缺失 `azureSpeechEndpoint` 时直接失败且不回退 region host**。 |
| `:core-ai-server` | `SpeechVoiceServiceTest` | ① 区域白名单与 endpoint 前置校验；② **两段状态机**：`CREATING_CONSENT → CREATING_VOICE → READY`，consent `Failed` 落到 `FAILED` + `consentFailureCode`；③ **INSERT 先行幂等**：同一 `id` 重试不重复调用 Azure；④ 重名（唯一索引冲突 → `VOICE_NAME_DUPLICATE`）；⑤ 配额与速率（PG 原子计数；并发 6 个只成功 5 个）；⑥ 跨用户越权（非本人 403、admin 允许）；⑦ 删除单赢家与级联顺序（先 `personalvoice` 后 `consent`，不删 `project`），上游失败保持 `DELETING` 可重试；⑧ 对账任务只挑 `CREATING_*` / `DELETING` 超时行，`FOR UPDATE SKIP LOCKED` 不重复处理。 |
| `:core-ai-server` | `SpeechSynthesisServiceTest`（扩展现有） | ① `voice` 与 `voiceProfileId` 同时传入报错；② 仅传 `voiceProfileId` 自动路由 `azure-speech`（即便默认模型为网关模型）；③ `voiceProfileId` + 非 `azure-speech` 模型报错；④ 音色 `CREATING_CONSENT` / `CREATING_VOICE` 返回 `VOICE_PROFILE_NOT_READY`（409），`FAILED` / 区域漂移 / 越权各自报错；⑤ `userId == null` 且带 `voiceProfileId` 返回 `VOICE_PROFILE_REQUIRES_USER`；⑥ 正常走 `TtsSpec(..., voiceProfileRef)`。 |
| `:core-ai-server` | `SpeechVoiceControllerTest` & `SpeechSynthesisControllerTest` | multipart 多文件解析（`consent` + `sample_0`/`sample_1`）、非 wav/mp3 与 9 MB 总上限拦截、响应隐藏 `azure*Id` / `speakerProfileId` / consent 阶段字段、响应头 `x-speech-voice-profile-id`、审计参数不含音频字节与 `speakerProfileId`、409/502 的状态码与审计 `failureStatus()` 映射、`@PermissionsRequired` 注解存在性。 |
| `:core-ai-cli` | `SpeechClientTest`（扩展现有） & `SpeechVoiceCommandTest` | 本地 9 MB 预检与压缩提示、`consent` + 多 `--sample` multipart 编码、`--wait` 轮询收敛（`CREATING_CONSENT → CREATING_VOICE → READY` / `FAILED` / 超时退出码 6，默认 300s）、`--no-wait` 立即返回、`synthesize` 同时传 `--voice` 与 `--voice-profile` 本地报错（退出码 2）、`--json` 输出形状与错误包。 |

### 10.2 真实 Azure dev 环境手工 E2E 验证步骤

前置条件：dev 资源已用只读探针验证为 `fbruatai`（`eastus2`，`S0`，`AIServices`）：`GET /customvoice/projects` 可读（含 `firstProject_CNV` / `firstProject_PersonalVoice`），`GET /customvoice/personalvoices/probe-nonexistent` 返回 `404 NotFound` 而非 `403`，说明 Limited Access 已生效。还需确认 `SystemSettings.azureSpeechEndpoint` 指向 `https://fbruatai.cognitiveservices.azure.com/`；为空会直接报 `VOICE_CLONING_ENDPOINT_REQUIRED`。**本次 E2E 同时是 `GET /customvoice/consents/{id}` 状态轮询的首次实测。**

1. **查看同意声明模板**：
   ```bash
   core-ai-cli speech voice consent-text --locale zh-CN --talent-name "Stephen" --company "ChanceTop"
   ```
2. **准备两条本人清晰录音**（同一说话人、安静环境），如超 9 MB 用 ffmpeg 转 16 kHz 单声道 WAV：
   ```bash
   ffmpeg -i consent_raw.m4a -ac 1 -ar 16000 -c:a pcm_s16le consent.wav
   ffmpeg -i sample_raw.m4a  -ac 1 -ar 16000 -c:a pcm_s16le sample.wav
   ```
   确认 `sample.wav` 时长在 10–30 秒之间，且 `consent.wav + sample.wav <= 9 MB`。
3. **创建克隆音色并等待就绪**：
   ```bash
   core-ai-cli speech voice create \
     --name "stephen-test" \
     --consent consent.wav \
     --sample sample.wav \
     --talent-name "Stephen" \
     --company "ChanceTop" \
     --locale zh-CN \
     --base-model MAI-Voice-2 \
     --json
   ```
   预期：服务端在请求内完成 consent 上传与校验（≤30s），随后立即创建 personal voice；返回 `202` 时 `status` 通常已是 `CREATING_VOICE`，consent 极快时也可能是 `READY`。`--wait` 默认 300s 内轮询到 `status: "READY"` 与 `id: "vp_..."`，输出中不包含 `speakerProfileId`。若 consent 校验超过 30s，预期 `status: "FAILED"` + `failureCode: "CONSENT_VERIFICATION_TIMEOUT"`（此时需重新上传，音频不落库）。
   
   若想观察两段状态，可另开一条 `--no-wait` 创建后在 5–15 秒内执行：
   ```bash
   core-ai-cli speech voice show vp_xxx --json
   ```
   确认 `status` 从 `CREATING_CONSENT` 变为 `CREATING_VOICE`（此时 `consentStatus: "Succeeded"`、`speakerProfileId` 在服务端已写入但不下发），最后变为 `READY`。若 consent 语种与 sample 不一致，预期 `status: "FAILED"` 且 `consentFailureCode` 有值。
4. **验证列表与详情**：
   ```bash
   core-ai-cli speech voice list --json
   core-ai-cli speech voice show vp_xxx --json
   ```
5. **用克隆音色合成中英文测试音频并试听**：
   ```bash
   core-ai-cli speech synthesize "你好，这是通过 core-ai 克隆的声音测试。" --voice-profile vp_xxx --output test_cn.mp3 --json
   core-ai-cli speech synthesize "Hello, this is a cross-lingual test with my cloned voice." --voice-profile vp_xxx --output test_en.mp3 --json
   ```
   预期：返回 `audio/mpeg`、试听音色与本人一致；同时验证现有预置音色不回归：
   ```bash
   core-ai-cli speech synthesize "Preset voice regression check." --model azure-speech --voice "en-US-Ethan:MAI-Voice-2" --output preset.mp3
   ```
6. **验证负向用例**：
   - 用他人声音做 `sample.wav` → 预期最终 `status: "FAILED"` 且 `failureCode: "SPEAKER_VERIFICATION_FAILED"`。
   - 用英文同意书 + 中文 sample（或反之）→ 预期 `status: "FAILED"` 且 `consentFailureCode: "CONSENT_VERIFICATION_FAILED"`。
   - 用另一账号调 `speech synthesize --voice-profile vp_xxx` → 预期 `403`（退出码 `4`）。
   - 同一用户连续创建第 6 个活跃音色 → 预期 `429`，`errorCode: "VOICE_QUOTA_EXCEEDED"`。
   - 在 `status` 仍为 `CREATING_*` 时合成 → 预期 `409`，`errorCode: "VOICE_PROFILE_NOT_READY"`；同时检查 `action-*` 日志里该请求的状态码不是 500。
7. **验证删除与清理**：
   ```bash
   core-ai-cli speech voice delete vp_xxx --yes --json
   core-ai-cli speech synthesize "Should fail" --voice-profile vp_xxx
   ```
   预期：删除先返回 `DELETING` 并在 `--wait` 内变为 `DELETED`（若 Azure 删除较慢，`--no-wait` 后 `show` 仍应逐步收敛），再次合成返回 `404`（退出码 `5`）；在 Azure `GET /customvoice/personalvoices/{id}` 与 `GET /customvoice/consents/{id}` 确认均已 404，且本地行 `speaker_profile_id` 已清空。

---

## 11. 后续演进（v2+ 扩展点）

1. **Web 前端与 Desktop UI**：
   - 利用本设计已提供的 `GET /consent-template` + `POST /api/speech/voices`（`202`）+ `GET /api/speech/voices/:id` 轮询协议，在 Web/Desktop 复用现有 WAV 16 kHz 录音器（见 `design-speech-transcription.md` §2.5）提供"读同意书 → 录样本 → 试听 → 管理"向导，服务端无需改协议。
2. **多 Provider 声音克隆**：
   - `app.speech_voices.provider` 已预留，未来接入 ElevenLabs / CosyVoice / Fish Speech 时，在服务端抽象 `VoiceCloningProvider` 接口，按 `provider` 分发即可。
3. **Agent Builtin Tool 与团队共享**：
   - 为 Agent 提供 `synthesize_speech` 内置工具，允许引用用户/项目授权的 `voiceProfileId`。
   - 为 `app.speech_voices` 增加 `visibility`（`private | project | org`）与 `project_id`，支持团队共用品牌播报音色。
4. **字符级成本计量**：
   - 将 `hub_calls` 中 `synthesize_speech` 的 `characters` 与 `baseModel` 接入统一 media cost 账本。
5. **OpenAI 兼容面按需打通**：
   - 若外部 SDK 有调用克隆音色诉求，可在 `GatewayAudioController` 增加 `voice = "profile:<id>"` 解析与归属检查。
