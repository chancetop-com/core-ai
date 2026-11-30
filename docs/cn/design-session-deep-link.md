# 会话链接（Session URL / Deep Link）— Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | Draft v0.1（仅技术设计；未修改业务代码；P0/P1 范围待用户确认） |
| 文档版本 | v0.1 |
| 创建日期 | 2026-11-30 |
| 需求提出者 / Reviewer | 用户 |
| 作者 | core-ai |
| 关联模块 | `core-ai-frontend`、`core-ai-desktop`、`core-ai-server`（仅路由清单） |
| 本次交付 | 仅本设计文档；经确认后按 P0 / P1 分阶段实施 |

## 0. 原始需求

> 用户希望有一个功能，每个会话有一个url，然后他们自己的工具点击这个url可以直接跳到这个chat的session上来

需求拆解：

1. **每个会话都有稳定、可复制的 URL**：不是一次性的临时地址，刷新、重启客户端后仍能定位到同一个会话。
2. **点击即进入会话**：从外部工具（工单、笔记、IM、IDE、浏览器书签等）点击该 URL，直接打开对应 chat，而不是只看到会话列表或首页。
3. **是“进入会话”，不是“只读分享”**：用户要在该会话里继续对话；现有 `/shared/sessions/:token` 是公开只读快照，不满足这个需求，两者并存。
4. **“他们自己的工具”**：每个用户给自己的工具放链接，链接默认只对该会话所有者有效，不要求把会话公开给所有人。

## 1. 结论摘要

1. **Web / server 会话已经有现成的深链底座**：`/chat?sessionId=<id>` 在 `Chat.tsx` 中已经能 hydrate 会话（`Chat.tsx:657-670`），desktop 的远程会话也有 `Open in Web` 按钮在拼这个 URL（`remoteChat.ts:471-475`）。本设计不另造一套链接格式。
2. **但它目前不是“一等的会话 URL”**，有四个缺口：
   - hydrate 完成后立刻把 `?sessionId=` 从地址栏删掉（`Chat.tsx:666`），地址栏不能作为链接来源；
   - 未登录用户点击链接会被 catch-all 丢到 `/login`，登录后回不到目标会话（`App.tsx:219-221`、`Login.tsx:36-40`）；
   - 没有复制入口（侧栏菜单只有“公开只读分享”，`ChatSessionsSidebar.tsx:307-311`；头部只有分享按钮，`AgentSelector.tsx:293`）；
   - 目标会话不存在 / 不属于当前用户时没有任何反馈，hydrate 抛出的错误也未捕获（`Chat.tsx:663-668`）。
3. **P0（推荐先做，纯前端）**：把 `/chat?sessionId=<uuid>` 补成正式能力——地址栏保持当前会话 URL、登录后回跳、复制链接入口、失效/无权限明确提示、URL hydration 去重与错误处理。**不新增后端 API、不改数据库。**
4. **P1（可选/后续）**：桌面端**本地会话**目前没有可寻址的 URL。为它增加 `coreai://session/<sessionId>?workspace=<encoded path>` 深链，点击唤起 core-ai Desktop 并打开该本地会话。限制：只能在创建会话的那台机器上生效，且不是所有外部工具都会把自定义 scheme 当可点击链接。
5. **明确不做**：不把本地会话上传/发布到服务器；不复用公开分享 token；不做“任何有链接的人都能进入并继续对话”的 ACL；不做服务端别名表/短链映射（本设计不引入新表）。

## 2. 现状核对（源码事实）

| 位置 | 事实 | 对本设计的影响 |
|---|---|---|
| `core-ai-frontend/src/App.tsx:225` | `/chat` 是受 `chat.use` 权限保护的路由 | 链接必须在登录 + 有 chat 权限时才可进入 |
| `core-ai-frontend/src/pages/chat/Chat.tsx:657-670` | 已有 `?sessionId=` → `sessionApi.getSession` → `hydrateSession` | 复用该入口，不新增路由 |
| `core-ai-frontend/src/pages/chat/Chat.tsx:666` | hydrate 成功后 `setSearchParams({}, { replace: true })`，把 `sessionId` 从地址栏抹掉 | “每个会话有 URL”的直接阻碍 |
| `core-ai-frontend/src/pages/chat/Chat.tsx:663-668` | `getSession` 没有 catch；失败时是 unhandled rejection，页面停留原状 | 失效/越权链接没有用户可见反馈 |
| `core-ai-frontend/src/pages/chat/Chat.tsx:119-137` | 页面初始化会从 `sessionStorage` 恢复上一个会话 | 从链接进入时可能先闪上一个会话，需按 URL 优先 |
| `core-ai-frontend/src/App.tsx:219-221` | 未登录时 `path="*"` 直接 `<Navigate to="/login" replace />`，丢失 `pathname + search` | 登录后无法回到目标会话 |
| `core-ai-frontend/src/pages/login/Login.tsx:19,36-40` | 登录成功只处理 `callback`，否则 `navigate('/')` | 需要新增 `returnTo` |
| `core-ai-server/src/main/java/ai/core/server/web/ChatSessionWebServiceImpl.java:75-80` | `GET /api/chat/sessions/{id}` 校验 `session.userId`，非所有者 403，不存在/已删 404 | 链接天然是“所有者可见”，不需要新鉴权；只需前端展示错误 |
| `core-ai-server/src/main/java/ai/core/server/session/AgentSessionManager.java:168,212` | 新建 server 会话用 `UUID.randomUUID().toString()` | 会话 ID 为不可枚举 UUID；放在 URL 中可接受 |
| `core-ai-server/src/main/java/ai/core/server/domain/ChatSession.java:10-11` | `ChatSession.id` 与内存会话 ID 同值 | 链接中的 ID 与运行时会话 ID 一致 |
| `core-ai-frontend/src/pages/chat/components/SessionShareModal.tsx:97-114` | 现有“Share conversation”是**公开只读**链接，可撤销、可过期 | 与“个人实时会话链接”是两种语义，UI 必须区分命名 |
| `core-ai-frontend/src/App.tsx:116-119,201-202` | `/shared/sessions/:token` 匿名可访问 | 本设计不改公开分享 |
| `core-ai-desktop/src/renderer/remoteChat.ts:471-475` | 远程会话已有 `Open in Web`，拼 `${serverUrl}/chat?sessionId=...` | P0 只需补一个复制入口，链接格式不动 |
| `core-ai-desktop/src/renderer/app.ts:2893-2937` | 本地会话通过 `openSession(sessionId)` 打开，依赖 `session/resume` + `session/history` | P1 深链最终调用同一个入口 |
| `core-ai-desktop/src/renderer/app.ts:2745-2760` | 本地会话来自 `session/list`，按 workspace 加载 | 本地会话 ID 只在某个 workspace 的 engine 中存在，链接必须携带 workspace 线索 |
| `core-ai-desktop/src/main/engine/RpcClient.ts:1-4` | 本地 engine 是 stdio JSON-RPC，没有 HTTP/端口 | 本地会话无法提供 http(s) URL，只能用自定义 scheme |
| `core-ai-desktop/src/shared/protocolSchemes.ts:20-38` | 仅注册 `coreai-artifact` / `coreai-plugin-page` / `coreai-plugin-asset` 三个特权 scheme | 没有 `coreai://` 会话 scheme |
| `core-ai-desktop/src/main/main.ts:1924-1932` | `second-instance` 只恢复并聚焦窗口，不读取 `commandLine` | P1 需要解析并转发第二个实例携带的深链 |
| `core-ai-desktop/src/main/main.ts:698-708` | `isKnownWorkspace` 只允许已记录的 workspace 启动 engine | P1 深链里的 workspace 必须过这个白名单，杜绝任意路径启动 |
| `core-ai-desktop/electron-builder.cjs:21-45` | 打包配置没有 `protocols` 声明 | P1 需要声明/注册 `coreai` scheme（mac/Linux 走打包声明，Windows 走运行期注册） |
| `core-ai-desktop/src/main/main.ts:1712-1722` | 已有 `shell:copyPath` 用 Electron `clipboard.writeText` | P1 复制链接可复用同一条主进程剪贴板路径 |
| `core-ai-server/src/main/java/ai/core/server/web/SpaRoutes.java:13-47` + `SpaRoutesTest` | 浏览器可直达的路径必须在 `PATHS` 中登记 | P0 不新增路径；若未来做 `/s/:id` 短链，必须同步登记 |

## 3. 目标与非目标

### 3.1 目标

- server 会话在任意时间、任意客户端复制出的链接**指向同一会话**；desktop 本地会话在同一台机器内指向同一会话。
- 未登录 → 登录 → 自动回到目标会话。
- 会话不存在、已删除、属于其他账号时，**明确告知**，不静默失败。
- 复制入口清晰区分“实时会话链接”和“公开只读分享”。
- 外部工具可以直接把 URL 当普通链接使用，无需调用 API。
- 本地 desktop 会话（P1）点击链接可唤起应用并打开会话，不自动发送任何消息。

### 3.2 非目标

- 不做“有链接的人都能进入并继续对话”的授权模型；这是 ACL/协作功能，另立设计。
- 不把本地会话同步到服务器，不做跨设备打开本地会话。
- 不做服务端短链、别名、链接统计、访问审计（P0/P1 都不需要新表）。
- 不改变现有 `/shared/sessions/:token` 语义与生命周期。
- 不把会话 ID 换成可读 slug（UUID 已足够短且不可枚举）。

## 4. 链接格式与生命周期

### 4.1 Server 会话（P0，http 链接）

| 项 | 值 |
|---|---|
| 格式 | `https://<core-ai-server>/chat?sessionId=<session UUID>` |
| 生成方 | 前端 `window.location.origin` + 当前 `sessionId`（desktop 的远程会话用 `serverUrl` + 当前 sessionId） |
| 鉴权 | 浏览器登录态 + `chat.use` 权限 + 会话所有者校验（`ChatSessionWebServiceImpl:75-80`） |
| 稳定性 | 只要会话未删除，UUID 不变；刷新/重启浏览器均可重新 hydrate |
| 不公开 | 链接本身不包含 API key、token 或分享 token，仅含会话 UUID |

### 4.2 Desktop 本地会话（P1，自定义 scheme）

| 项 | 值 |
|---|---|
| 格式 | `coreai://session/<sessionId>?workspace=<url-encoded absolute path>` |
| 生成方 | desktop 主进程（它知道当前 workspace），写入系统剪贴板 |
| 鉴权 | 无网络鉴权；本机应用即可处理。workspace 必须命中 `isKnownWorkspace` 白名单 |
| 稳定性 | 只在同一台机器、同一 workspace 数据目录有效；会话被删除后失效 |
| 限制 | 不是所有外部工具都能识别自定义 scheme 为可点击链接；跨设备无效 |

### 4.3 URL 状态机（P0）

| 页面状态 | 地址栏 | 说明 |
|---|---|---|
| 空白新会话 | `/chat` | 尚未创建 sessionId |
| 首条消息创建会话后 | `/chat?sessionId=<id>` | 用 `replace` 写入，不产生额外历史记录 |
| 从侧栏/列表打开会话 | `/chat?sessionId=<id>` | 同上，用 `replace` |
| 从外部链接进入 | `/chat?sessionId=<id>` | hydrate 成功后**保留**该参数 |
| 点击 New Chat | `/chat` | 清空参数 |
| 删除当前会话 | `/chat` 或回到可用的会话 | 清空参数，避免指向已删会话 |
| 会话不可用 | 保留原 URL | 仅展示错误态，方便用户修正/重试；不自动改写 |

> 选择 `replace` 而不是 `push`：P0 只要求地址栏反映当前会话，不引入会话级浏览历史；避免把每一次 hydrate 变成一条浏览器历史。后续若需要“后退回上一个会话”，再单独评估。

## 5. P0：Web / server 会话链接

### 5.1 地址栏保持当前会话

- `Chat.tsx` 的 URL hydrate effect 不再在成功后清空 `sessionId`。
- 新增“同步地址栏”的调用点：
  - 首条消息创建会话（`Chat.tsx` 中 `ensureSession` 拿到新 sessionId 的分支）用 `replace` 写入 `?sessionId=`；
  - 非 URL 来源的 hydrate（例如对比会话打开）完成后用 `replace` 写入并跳过下一次 URL effect；
  - `handleNewChat` 用 `replace` 清空参数；
  - URL hydrate 本身不改写参数（保持链接原样）。
- **单一路由来源**：侧栏/列表点击会话时，handler **只更新 URL**（`setSearchParams(..., { replace: true })`），由 URL effect 统一执行 hydrate；不要同时在 handler 里再调 `hydrateSession`。其他非 URL 来源（首条消息创建会话、对比会话打开）在 hydrate 后用 ref 标记“下一次 URL effect 跳过”，避免自触发二次 hydrate。
- 推荐把“同步地址栏”做成独立 helper，避免放进 `hydrateSession` 内部产生隐式副作用。
- **防重复 hydrate**：URL effect 至少满足以下条件才发起加载：
  - `urlSessionId` 与当前 `sessionId` 不同，或当前会话尚未加载；
  - 没有正在进行的同一 session hydrate（用 ref/请求序号去重）。
  现有 guard `sessionId === urlSessionId && messages.length > 0` 在“刚设置 sessionId、消息尚未返回”的窗口内会误触发第二次 hydrate（`Chat.tsx:661`），P0 必须修正，否则侧栏打开会话会出现重复请求/状态抖动。
- **缓存优先级**：地址栏带 `sessionId` 时，不再从 `sessionStorage` 恢复上次会话的 messages/sessionId（`Chat.tsx:119-137`）；缓存只用于“无 URL 的刷新恢复”。否则从链接打开时会先渲染上一个会话再被替换，产生闪屏和错误的 SSE 状态。

### 5.2 登录后回跳（returnTo）

- 未登录的 catch-all（`App.tsx:219-221`）改为跳 `/login?returnTo=<encodeURIComponent(pathname + search)>`。
- `/login` 路由在用户已登录时也识别 `returnTo`；`Login.tsx` 登录成功后：
  1. 若有 OAuth `callback`，保持现有优先级：先走 `/authorize?callback=...`；
  2. 否则若有合法 `returnTo`，`navigate(returnTo)`；
  3. 否则回到默认首页。
- **开放重定向防护**：`returnTo` 只接受同源、以单个 `/` 开头、不以 `//` 或 `/\` 开头的站内路径，并拒绝 `/login` 自身以免循环；其余一律丢弃。
- `/register` 暂不纳入回跳（新账号需要管理员审批，审批后无法可靠保留会话上下文）；在设计上记录为已知限制。

### 5.3 复制链接入口

| 入口 | 行为 | 说明 |
|---|---|---|
| 会话头部（`AgentSelector` 附近） | 仅当 `sessionId` 存在时显示 `Link2` 图标按钮，点击复制 URL 并 toast “Link copied” | 当前会话最直接的入口 |
| 侧栏会话行 “···” 菜单（`ChatSessionsSidebar.tsx:298-317`） | 在 Rename 之后、Share conversation 之前增加 “Copy link” | 对列表里任意会话复制，不必先打开 |
| Desktop 远程会话头部（`remoteChat.ts:471-475`） | 在 `Open in Web` 旁增加 “Copy link”，复制同一个 URL | 与 Web 端格式一致 |
| 现有 `Share conversation` | 保持打开公开只读分享弹窗 | 文案区分：Copy link = 个人实时链接；Share conversation = 他人只读快照 |

- 复制实现复用现有 `navigator.clipboard.writeText` 模式（`SessionShareModal.tsx:49-56`）；失败时提示用户从只读输入框复制，不静默。
- 复制出的 URL 只含 `sessionId`，不带 `agentId`、token、workspace 等实现细节。

### 5.4 失效 / 无权限 / 已删除

- URL hydrate 捕获错误，新增会话不可用状态：
  - 404（不存在/已删除）与 403（非所有者）**使用同一句用户文案**：`This conversation is unavailable or you don't have access to it.`，避免向无关用户泄露会话是否存在；
  - 提供 “New chat” 操作；侧栏仍可用；
  - 不自动创建新会话、不自动发送消息、不把错误静默吞掉；
  - 保留原 URL，刷新可重试。
- 无 `chat.use` 权限时保持现有 `RequirePermission` 行为（跳 `/for-you`，`RequirePermission.tsx:11-13`），P0 不额外改造权限页。
- 会话被删除时，侧栏的删除回调清除当前 URL；若用户仍停留在已删会话，下一次刷新进入错误态。

### 5.5 与现有深链使用方兼容

- `TraceInspector.tsx:261`、`TraceList.tsx:430/451`、`ForYou.tsx:254` 已经在用 `/chat?sessionId=`；P0 保留该格式与行为，不破坏这些入口。
- `SpaRoutes.java` 已有 `/chat`，query 参数不参与路径匹配；P0 **不需要**改服务端路由。
- 公开分享、trace 跳转、desktop 的 Open in Web 均不受影响。

## 6. P1：Desktop 本地会话深链

> 仅当用户确认“桌面本地会话也必须可链接”时实施。P1 不改变 P0 的 Web 链接。

### 6.1 注册 `coreai` scheme

- macOS：在 `electron-builder.cjs` 增加顶层 `protocols` 声明，builder 会写入 `CFBundleURLTypes`（`app-builder-lib/out/electron/electronMac.js:143-145`）。
- Linux：同一份 `protocols` 声明会进入 deb/rpm 的 desktop entry（`app-builder-lib/out/targets/LinuxTargetHelper.js:288`）。
- Windows：electron-builder 的 NSIS 目标**不会**自动写协议注册表（源码只在 mac/Appx/Linux 使用 `protocols`），因此由主进程在每次启动时调用 `app.setAsDefaultProtocolClient('coreai')` 完成用户级注册；开发模式需额外传入当前 Electron 可执行文件与入口参数。
- 注册失败不阻塞应用启动；未注册时点击链接无反应，属于可接受的降级（用户可重新启动一次应用修复）。
- 与现有内部 scheme（`coreai-artifact` 等）隔离：`coreai` 是操作系统级协议，不加入 `PRIVILEGED_SCHEMES`。

### 6.2 主进程解析与校验（信任边界）

新增纯函数模块（例如 `src/main/sessionLink.ts`），由主进程解析，renderer 不直接解析 URL：

- 只接受 `protocol === 'coreai:'`、host/path 匹配 `/session/<id>` 的链接；
- `sessionId` 必须匹配安全字符集（与现有 `transcript:openBlob` 的 `^[A-Za-z0-9._-]+$` 一致，并限制长度）；
- `workspace` 参数必须能通过 `isKnownWorkspace`（`main.ts:698-708`），否则拒绝并提示；
- 拒绝任何 `send` / `prompt` / `command` 类参数——**深链只能打开会话，不能代用户发消息或执行工具**；
- 限制 URL 总长度；Windows 上从 `commandLine` 中只取第一个合法的 `coreai://` 参数；
- 解析失败只提示，不改变当前窗口状态。

### 6.3 唤起路径

| 场景 | 行为 |
|---|---|
| 应用未运行（Windows/Linux） | `process.argv` 中解析链接；待窗口/renderer ready 后转发 |
| 应用未运行（macOS） | `open-url` 事件可能早于 `ready`，先入 pending 队列，ready 后转发 |
| 应用已运行 | `second-instance` 读取 `commandLine`（`main.ts:1927`），聚焦/恢复窗口，再转发链接 |
| renderer 尚未 ready | preload 缓冲 pending 事件，第一个 listener 注册后 flush |
| 目标 workspace 与当前不同 | 先走现有 `connect(workspace)`（`app.ts:2654-2698`），完成后再 `openSession(sessionId)` |
| 目标 workspace 相同 | 直接 `openSession(sessionId)` |
| 会话不存在 | `session/resume` 失败时 toast “Conversation not found in this workspace”，留在当前视图，不切换到空会话 |

- `openSession` 当前先设置 `state.sessionId` 再 `session/resume`（`app.ts:2893-2914`）；深链调用前应先校验 resume 结果，避免链接指向不存在的会话时 UI 先切过去再失败。
- 深链切换会话不得清空另一个会话的未发送草稿：桌面端草稿按 session surface 保存（`sessionSurfaces.ts`），链接打开新会话不影响旧会话草稿。

### 6.4 复制本地会话链接

- 头部（`buildChatView` 的 `chat-header`，`app.ts:3034-3036`）在有本地 `sessionId` 时显示 “Copy link” 按钮。
- 由 renderer 调新增的 preload API（例如 `copySessionLink(workspace, sessionId)`），主进程生成 URL 并调用 `clipboard.writeText`（复用 `shell:copyPath` 的剪贴板模式，`main.ts:1712-1722`）。
- workspace 使用绝对路径并 URL-encode；这是本机链接，接受“路径会出现在 URL 中”的隐私成本；不引入 workspace 别名表。
- 会话列表行可后续增加右键/菜单入口；P1 首版只做当前打开会话的头部按钮。

### 6.5 P1 的已知限制（必须在 UI/文档中说明）

- 本地会话只存在于本机某个 workspace 的 engine 中，**换机器、换用户、清空应用数据后链接失效**。
- 自定义 scheme 在部分外部工具中不会被自动识别为链接；如果用户主要在 Jira/Notion/Slack 等只识别 http(s) 的工具里放链接，P1 不适用，应使用 P0 的 server 会话链接。
- 若未来要让本地会话也能跨端打开，需要先把会话同步到 server；那是独立的产品/架构决策，不在本设计内。
- 若要求 **server 会话链接也唤起 Desktop**（而不是打开浏览器网页端），需要额外定义 `coreai://server/<server>/session/<id>` 一类形式，并处理 Desktop 未安装/未登录该 server 的降级；本设计未包含，见 Q5。

## 7. 安全与隐私

| 风险 | 处理 |
|---|---|
| 会话 ID 泄露 | UUID 不可枚举；链接不含 token；访问仍需登录 + 所有者校验；不把他人的会话内容放进 URL |
| 开放重定向（returnTo） | 只允许同源站内路径；拒绝 `//`、`/\`、绝对 URL、`/login` 自身 |
| 恶意深链启动任意 workspace | 主进程 `isKnownWorkspace` 白名单 + 规范化路径；拒绝未记录路径 |
| 深链自动执行动作 | 协议只允许 `session + workspace` 参数；不透传 prompt/command；打开后不自动发送 |
| 链接出现在日志/告警 | 会话 UUID 不是凭证，但避免把完整 URL 写入 trace/telemetry；P0 不新增任何上报字段 |
| 公开分享混淆 | UI 明确区分 “Copy link”（实时、需登录）与 “Share conversation”（只读、可撤销） |
| 历史会话 `userId == null` | 现有 `GET /api/chat/sessions/{id}` 对 `userId == null` 的会话不拒绝（`ChatSessionWebServiceImpl.java:79`）；链接本身不新增访问面，但上线前需核对生产数据是否存在 null owner，必要时单独收紧该分支 |
| 剪贴板权限 | Web 端沿用现有 clipboard 失败提示；desktop 用主进程 `clipboard.writeText`，不依赖 renderer 权限 |

## 8. 失败矩阵

| 场景 | 期望行为 | 不能发生 |
|---|---|---|
| 未登录点击 P0 链接 | 跳登录页并带 `returnTo`；登录后回到目标会话 | 登录后落到首页；丢失目标 |
| 已登录但无 `chat.use` | 现有权限守卫跳 `/for-you` | 白屏或无限重定向 |
| 会话 404（已删/不存在） | 统一“unavailable”错误态 + New chat | 静默停留、自动新建并发送 |
| 会话 403（他人会话） | 同上，不提示“存在但不属于你” | 泄露会话存在性 |
| 链接格式错误/非 UUID | 前端按 404 处理；desktop 深链解析失败提示 | 崩溃、路径穿越、任意 workspace 启动 |
| 复制剪贴板失败 | 显示只读链接并提示手动复制 | 无反馈 |
| 从链接进入时浏览器有旧 sessionStorage | 以 URL 的 sessionId 为准，不闪旧会话 | 先渲染上一个会话再切换 |
| 侧栏打开会话期间 URL effect 再次触发 | 去重，只发一次 hydrate | 双请求、状态互相覆盖 |
| Desktop 未安装/未注册 `coreai` | 点击无反应或系统提示；文档说明需安装新版 | 打开错误应用/任意本地文件 |
| Desktop 深链 workspace 未知 | 聚焦应用 + 明确错误提示，保持当前视图 | 自动启动任意路径 engine |
| Desktop 深链 session 不存在 | toast + 不切换 | 进入空会话、丢当前会话 |
| Desktop 应用冷启动带链接 | 窗口就绪后打开目标会话 | 链接丢失、只开首页 |
| 本地会话链接在另一台机器点击 | 因 workspace/会话不存在而失败并提示 | 误打开同 ID 的其他会话 |
| 公开分享链接 | 保持匿名只读、可撤销、可过期 | 被改成可继续对话的入口 |

## 9. 测试计划

### 9.1 P0（前端）

- 单元测试：
  - `buildSessionUrl` 生成/解析（UUID、特殊字符、重复参数）；
  - `returnTo` 校验（合法站内路径、`//evil`、`https://evil`、`/\evil`、`/login` 自身）；
  - 侧栏 “Copy link” 菜单项调用与复制失败提示；
  - 会话不可用状态：404/403 都展示统一文案，且 New chat 可用。
- 组件/集成测试：
  - Chat 在 `?sessionId=` 下 hydrate 一次，成功后 URL 仍保留；
  - 侧栏打开会话后 URL 同步且不触发第二次 hydrate；
  - 从 URL 进入时不恢复 `sessionStorage` 里的另一会话；
  - 登录页带 `returnTo` 提交后回到目标 URL（含 OAuth callback 优先级）。
- 回归：
  - `TraceInspector` / `TraceList` / `ForYou` 的 `/chat?sessionId=` 入口；
  - `SessionShareModal` 的公开分享链接与撤销；
  - `SpaRoutesTest` 仍通过（P0 不新增路径）。

### 9.2 P1（desktop）

- 主进程解析单测：合法链接、错误 scheme、缺 sessionId、非法字符、超长、未知 workspace、路径穿越、多个参数、`send` 类参数被忽略。
- 启动/单实例手工验证：
  - 应用关闭时点击链接 → 冷启动并打开会话；
  - 应用已运行且最小化 → 恢复/聚焦并打开；
  - macOS `open-url`（在 ready 前/后各一次）；
  - 未知 workspace / 已删除会话 → 错误提示且不切换。
- 打包验证：Windows 首次启动后 `HKCU\Software\Classes\coreai` 存在且指向当前安装路径（卸载残留由下次安装覆盖，必要时用 NSIS include 清理）；mac Info.plist 含 URL type；Linux desktop entry 含 `x-scheme-handler/coreai`。
- 回归：现有 `coreai-artifact` 等内部 scheme 的 fetch/渲染不受影响。

### 9.3 手工 E2E（dev 环境）

1. 在 Web 端打开会话 A，点击 Copy link，得到 `/chat?sessionId=A`。
2. 新开无痕窗口粘贴链接：先登录，登录后直接落在会话 A。
3. 用另一账号（非所有者）打开同一链接：统一 unavailable 错误态。
4. 删除会话 A 后刷新链接：404 错误态。
5. 在侧栏打开 B、再打开 A：地址栏跟随，请求不重复、不闪旧内容。
6. Desktop（P1）：复制本地会话链接 → 退出应用 → 点击链接 → 应用启动并打开该会话；重复点击已运行的应用 → 聚焦并切换。

## 10. 决策台账

| 编号 | 决策 | 备选与否决理由 | 状态 |
|---|---|---|---|
| D1 | **P0 先做 server 会话的 http 链接；P1 再做 desktop 本地会话深链** | 直接把两类一起做：本地 scheme 的兼容性/打包/跨端限制更多，且与 Web 完全独立，捆绑会拖慢 P0 | 待用户确认 |
| D2 | 链接格式保持 `/chat?sessionId=<uuid>` | 改 `/chat/<id>` 需同步 `SpaRoutes` 和所有现有链接；收益仅是路径更短 | 采纳 |
| D3 | 地址栏保留当前 `sessionId`，统一用 `replace` 更新 | 用 `push` 可做会话后退，但会污染浏览历史并引入 popstate 同步复杂度 | 采纳（P0） |
| D4 | 链接仅会话所有者可用；403/404 统一文案 | 提供“有链接即可读”：已有公开分享；提供“有链接即可继续对话”：需要新 ACL 模型，超出本需求 | 采纳 |
| D5 | 复制入口：当前会话头部 + 侧栏行菜单 + desktop 远程会话头部 | 只在头部：列表里复制不方便；只在菜单：当前会话多一步 | 采纳 |
| D6 | 公开分享与实时链接在 UI 上分开命名 | 复用 Share 按钮：用户会误以为链接可给他人继续对话 | 采纳 |
| D7 | 不引入服务端短链/别名表 | 需要新表、迁移和清理策略，且 UUID 已足够短；短链还会引入“链接可撤销”的额外语义 | 采纳（本轮不做） |
| D8 | Desktop 深链格式 `coreai://session/<id>?workspace=<encoded path>` | 只带 sessionId：跨 workspace 无法定位；带 workspace 名称：不唯一 | 采纳（P1） |
| D9 | 深链不允许携带 prompt/command，不自动发送 | 方便“一键继续跑任务”的诱惑很大，但会引入任意本地动作触发面 | 采纳 |
| D10 | workspace 使用绝对路径并接受其在 URL 中可见 | 引入本地别名映射可避免路径泄露，但增加持久化状态和失效路径；路径本身已在桌面 UI 展示 | 采纳（P1，接受风险） |
| D11 | 登录 `returnTo` 只允许站内路径 | 允许任意 URL 会变成开放重定向；直接回首页则会丢掉深链价值 | 采纳 |
| D12 | URL 指定会话时不恢复 sessionStorage 缓存 | 保留缓存可减少闪烁，但会先渲染错误会话并触发错误 SSE 状态；URL 优先级更可靠 | 采纳 |

## 11. 待确认项

| 编号 | 问题 | 推荐 |
|---|---|---|
| Q1 | 本期是否只做 **server 会话**（P0）？还是桌面本地会话（P1）也必须同时交付？ | 先 P0；若用户主用桌面本地 chat，则 P1 升级为必做 |
| Q2 | 链接是否只允许会话所有者本人打开？如果希望同事点击后能查看，是否接受使用现有“公开只读分享”，而不是实时会话链接？ | 推荐保持所有者本人；同事查看用公开分享 |
| Q3 | 是否需要 `/s/<id>` 这类短链？ | 不需要；`/chat?sessionId=` 已可复制且不新增路由 |
| Q4 | P1 的本地会话链接是否接受“仅本机有效、workspace 路径出现在 URL 中”的限制？ | 接受则做；不接受则 P1 不做，只保留 server 链接 |
| Q5 | server 会话链接点击后，打开浏览器网页端即可，还是必须唤起 Desktop 的远程会话视图？ | 推荐打开浏览器（通用、跨设备）；必须唤起 Desktop 则需要新增 `coreai://server/...` 形式并处理未安装/未登录降级 |

