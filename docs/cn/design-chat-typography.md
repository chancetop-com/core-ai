# Web Chat 聊天回复排版优化设计

> 状态：已实现（已部署 dev `2.0.444` 并完成浅色/深色真实会话验收）
> 日期：2026-12-02
> 关联代码：`core-ai-frontend/src/pages/chat/components/ChatMessagesPanel.tsx`、`core-ai-frontend/src/pages/chat/components/chatMarkdown.css`、`core-ai-frontend/src/pages/chat/components/ChatMessagesPanel.test.tsx`

---

## 1. 用户需求原文

> 我们core AI的给的文案内容，可以适当排版一下，比如空行。不然文字看得有点累。我看其他平台都有空行的。

目标：对比 ChatGPT、Claude、Gemini 等主流产品桌面 Web 端聊天排版，针对 `core-ai-server` Web 端 Chat 的 Markdown 回复内容进行系统性排版优化，消除“无空行、无层级、阅读疲劳”的问题，同时保持现有气泡结构、流式输出、ArtifactCard、只读共享会话和浅/深色主题不回退。

---

## 2. 现状核对与根因分析

### 2.1 源码位置核对

| 模块 | 文件与行号（改造前） | 现状 |
|---|---|---|
| 正文气泡容器 | `core-ai-frontend/src/pages/chat/components/ChatMessagesPanel.tsx:283-298` | 外层气泡 `rounded-xl px-4 py-3 text-sm overflow-x-auto`；内层 wrapper 仅包含一组任意值工具类，覆盖 `pre`、`code`、`table/th/td`、`svg`，**对 `p`、`h1-h6`、`ul/ol/li`、`a`、`blockquote`、`hr` 无任何样式** |
| 气泡与列宽 | `ChatMessagesPanel.tsx:194-201`、`ChatMessagesPanel.tsx:579` | 列表容器 `max-w-4xl`（896px），消息列 `max-w-[80%]`（约 716px）；agent 气泡使用 `var(--color-bg-secondary)` + `1px solid var(--color-border)`；用户气泡使用实底 `var(--color-primary)` + `white` |
| Markdown 组件映射 | `ChatMessagesPanel.tsx:480-517` | `agentMarkdownComponents` 仅定制了 `code`（带语言标记的代码块转为 `ArtifactCard`）与 `img`（鉴权图片 / 缺失提示） |
| 样式基础与主题变量 | `core-ai-frontend/src/index.css:1-53` | 使用 Tailwind CSS v4（`@import "tailwindcss";`），定义浅色 `:root` 与深色 `.dark` 两套 `--color-*` 变量 |
| 依赖检查 | `core-ai-frontend/package.json:14-61` | 使用 `react-markdown` 10.1.0 + `remark-gfm` 4.0.1 + `rehype-raw` 7.0.0 + `rehype-sanitize` 6.0.0 + `tailwindcss` 4.2.1，**未安装 `@tailwindcss/typography`** |
| 复用场景 | `core-ai-frontend/src/pages/shared/SharedSession.tsx:136`、`core-ai-frontend/src/pages/chat/ComparisonChat.tsx:612,723` | 只读共享会话与对比视图均直接复用 `ChatMessageRow`，因此改造 `ChatMessageRow` 可一次性覆盖主聊天、共享会话与对比页 |

### 2.2 dev 环境实测数据（主 agent 实测）

测试环境：`https://core-ai-server.connexup-dev.net/chat`（959×897 视口，深色主题，包含 7 个段落的 agent 回复）：

- `p`：`font-size: 14px`，`line-height: 20px`（约 1.43），`margin-top: 0`，`margin-bottom: 0`，**相邻段落视觉间隙为 0**。
- 标题（`h1`–`h6`）：字号、字重与正文完全相同，无上下间距。
- 列表（`ul`/`ol`）：无项目符号、无编号、无左缩进。
- 行内 `code` 与链接 `a`：继承正文颜色与装饰，无法与普通文字区分。

### 2.3 根因

Tailwind CSS v4 的 Preflight（位于 `@layer base`）会主动清空所有块级元素的 `margin` / `padding`，并将 `h1`–`h6` 的 `font-size` / `font-weight` 设为 `inherit`、`ul`/`ol` 的 `list-style` 设为 `none`、`a` 的 `color` 与 `text-decoration` 设为 `inherit`。在没有引入 `@tailwindcss/typography` 或自定义 scoped Markdown 样式的情况下，`ReactMarkdown` 渲染出的标准语义标签直接落入“裸排版”状态，导致多段落紧贴成一整块文字墙，用户直觉上就是“没有空行、看得累”。

---

## 3. 竞品排版对比

> 数据来源说明：
> - **core-ai 当前**：主 agent 在 dev 环境（`core-ai-server.connexup-dev.net/chat`）实测 + 源码核对。
> - **ChatGPT**：主 agent 在公开分享会话（`https://chatgpt.com/share/690acddc-bee8-800a-ba6e-8a5063ed9d59`，桌面 Web，2026-12-02）实测。
> - **Claude / Gemini**：**未实测**，以下为公开资料、社区设计分析与常见样式分析的区间参考，不编造精确像素值。

| 维度 | core-ai 当前（实测） | ChatGPT（实测） | Claude（未实测，公开资料参考） | Gemini（未实测，公开资料参考） | core-ai 目标方案 |
|---|---|---|---|---|---|
| 正文字号 | `14px`（`text-sm`） | `16px` | 约 `15px–16px`（默认偏向编辑风格） | 约 `14px–16px`（Material / Google Sans 体系，正文多约 16px） | `15px`（`0.9375rem`） |
| 正文行高 | `20px`（`1.43`） | `26px`（`1.625`） | 约 `1.5–1.65` | 约 `1.5–1.6` | `1.7`（`25.5px`） |
| 段落间距 | `margin: 0`（间隙 `0`） | `p`：`margin: 12px 0`（实测相邻段落合计 `24px` 间隙） | 约 `0.75em–1.25em` 段落间距 | 约 `0.75em–1em` 段落间距 | `p`：`margin: 0.8em 0`（`12px`，块折叠盒间隙 `12px` + 行距 leading `10.5px` ≈ 视觉字形间隙 `22.5px–24px`） |
| 标题层级 | `inherit`（无层级） | `h1`: 32px/40px；`h2`: 24px/30px；`h3`: 18.72px/23.4px；`margin: 20px 0 12px`；`weight: 700` | 相对克制的标题比例，紧行高（约 `1.2–1.3`），上大下小 margin，字重 `500–600` | Google Sans 几何字重（`500–600`），与正文有明显字号阶梯 | `h1`: 1.5em (22.5px, 700)；`h2`: 1.3em (19.5px, 700)；`h3`: 1.125em (~16.9px, 600)；`h4`: 1em (15px, 600)；上大下小 margin |
| 列表缩进与符号 | `list-style: none`，`padding: 0` | `ul`: `margin: 12px 0`，`padding-left: 40px`，`list-style: circle`；`li`: `line-height: 26px` | 标准项目符号与缩进，列表项间距小于段落间距 | 标准项目符号与缩进，列表项紧凑排列 | `ul`/`ol`: `margin: 0.75em 0`，`padding-left: 1.625em`（~24.4px）；多级符号 `disc/circle/square` 与 `decimal/lower-alpha/lower-roman`；GFM task-list 去符号 |
| 行内 `code` | 仅 `text-[inherit]`，无底色无内边距 | 等宽字体 + 浅底色 + 圆角内边距（未测具体像素） | 等宽字体 + 浅底色 + 小号字（约 `0.875em`）+ 圆角 | 等宽字体 + 浅底色 + 圆角内边距 | `0.875em` 等宽字体，`padding: 0.15em 0.4em`，`border-radius: 0.375rem`，`var(--color-bg-tertiary)` + 1px `var(--color-border)` |
| 链接 `a` | 继承正文颜色，无下划线 | 强调色或下划线区分（未测具体色值） | 主题强调色 + 下划线 / hover 增强 | 蓝色主色 + hover 下划线 | `var(--color-primary)` + `underline`（`offset: 3px`），hover 加粗下划线；反色气泡用白色 + 半透明白下划线 |
| 引用 `blockquote` | 无边框无缩进 | 左侧竖线 + 缩进 + 弱化文字色（未测具体像素） | 左侧品牌强调色竖线 + 缩进 + 柔和文字色 | 左侧竖线 + 缩进 | `border-left: 3px solid var(--color-primary)`，`padding-left: 1em`，`var(--color-text-secondary)`，上下 `0.85em` |
| 代码块 `pre` | `bg-tertiary` + `p-2` + `rounded` + 横向滚动；带语言标记转 `ArtifactCard` | 独立圆角深/浅卡片 + 头部语言栏 + 复制按钮（未测具体像素） | 独立圆角卡片 + 较大内边距 + 横向滚动 | 独立圆角代码卡片 + 横向滚动 | 带语言标记仍转 `ArtifactCard`（并通过 `pre:where(:has(> button))` 去除多余外框）；无语言标记与只读态 `<pre><code>` 使用 `0.85em 1em` 内边距 + 圆角 + 边框 + 横向滚动 |
| 阅读列宽 | 外层 `max-w-4xl` (896px) × `80%` ≈ `716px`（扣 `px-4` 后约 `684px`） | 约 `699px`（实测） | 约 `700px–768px`（偏书页窄列） | 偏宽、流式响应桌面窗口 | 保持 `max-w-4xl` × `80%`，agent 气泡微调为 `px-5 py-3.5`，正文列宽约 `676px`（贴近 ChatGPT `699px` 与中文字宽最佳区间的 35–48 字/行） |

---

## 4. 方案与决策台账

| 决策项 | 结论 | 理由 |
|---|---|---|
| **样式实现方式**：scoped CSS vs `@tailwindcss/typography` | 新建独立文件 `core-ai-frontend/src/pages/chat/components/chatMarkdown.css`，包裹在 `@layer components` 中，由 `ChatMessagesPanel.tsx` 引入 | 1. 遵循不新增依赖约束（无需改动 `package.json`）。<br>2. Tailwind v4 构建产物声明顺序为 `properties -> theme -> base -> components -> utilities`。放入 `@layer components` 可稳定覆盖 `@layer base`（Preflight），同时**不会覆盖**内嵌 React 组件（`ArtifactCard`、`GeneratedVideo`、`AuthedImage` 及 LLM HTML 卡片）身上的 Tailwind utility 类。<br>3. Chat 有专属约束（反色用户气泡、语言代码块转 `ArtifactCard`、GFM task list、复用现有 `--color-*` token），scoped CSS 比重写 `prose` 变量更直观、体积仅 ~1.2KB gzip。 |
| **Agent 气泡保留与内边距** | 保留 agent 气泡、用户气泡、头像位置与 `max-w-[80%]` 布局；仅将 agent 正文气泡内边距从 `px-4 py-3` 微调为 `px-5 py-3.5`，用户气泡保持 `px-4 py-3` | 不改变整体信息架构与视觉识别；略微增加 agent 气泡左右与上下留白（20px / 14px），匹配提升后的 15px 字号与 1.7 行高，避免文字贴边。 |
| **正文字号、行高与段落间距** | `font-size: 0.9375rem`（15px）、`line-height: 1.7`（25.5px）、`p { margin: 0.8em 0 }`（12px） | 1. **为何选 15px 而非 16px**：core-ai 聊天区周边组件（ToolsBlock、ThinkingBlock、时间戳、徽章、输入框）大量使用 12px/14px；且中文方块字在同等字号下视觉占比比拉丁字母大 ~10%，15px 中文视觉观感接近 ChatGPT 16px 英文，同时与周围 UI 协调。<br>2. **为何选 1.7 行高**：`15px × 1.7 = 25.5px`，几乎对齐 ChatGPT 的 `26px` 行步距，中文长段阅读不拥挤。<br>3. **段落间隙计算**：采用标准块流（避免 flex column 破坏内联元素或 HTML 卡片），相邻 `<p>` 垂直 margin 会折叠并取较大值——若只设 `0.8em`，盒间距会减半为 `12px`（不到半行，实测偏挤）。因此对 `.chat-markdown p + p` 设 `margin-top: 1.6em`（24px），折叠后盒间距离为 `24px`；叠加行距上下各半行距（合计 `10.5px`），字框到字框的视觉白带约 `34px`，与 ChatGPT 实测（盒间 24px + 行距 10px）一致，相当于一整行空行。`p` 与 `h1-h3`、`ul/ol` 之间仍按折叠后约 12px 保持接近性。 |
| **首尾边距裁剪** | `.chat-markdown > :first-child { margin-top: 0 }` 与 `> :last-child { margin-bottom: 0 }` | 消除气泡顶部和底部因段落/标题/列表自带 margin 产生的多余留白。利用 `:first-child` 选择器权重 `(0,2,0)` 高于普通元素规则 `(0,1,1)`，且将 `pre:has(> button)` 包装在 `:where()` 中保持 `(0,1,1)` 权重，保证首尾规则永远生效。 |
| **用户气泡反色处理** | 用户消息容器增加 `.chat-markdown--inverse` 类名与 `data-chat-markdown-variant="inverse"` 属性 | 用户气泡为实底 `var(--color-primary)` + 白字。若直接套用默认样式，链接会变成主色压主色（不可见）、引用与列表标记会变成灰字压紫底（低对比度）、`<pre>` 会出现白字压浅灰底（完全不可读）。反色变体统一采用 `#ffffff` 与不同透明度白色（`rgba(255,255,255,0.14–0.9)`），在浅色 `#6366f1` 与深色 `#818cf8` 主色底上都保持清晰可读。 |
| **浅色 / 深色主题** | 所有常规颜色严格复用 `index.css` 现有 `--color-*` 变量；深色下链接 hover 单独做对比度保护 | `index.css` 在 `.dark` 下 `--color-primary` 为 `#818cf8`，而 `--color-primary-hover` 为较暗的 `#6366f1`，在深色气泡 `#1e293b` 上对比度会下降。通过 `.dark .chat-markdown:not(.chat-markdown--inverse) a:hover` 保持 `--color-primary` 并配 `opacity: 0.85` + `2px` 下划线，同时避免覆盖反色用户气泡。 |

---

## 5. 具体 CSS 规格

文件：`core-ai-frontend/src/pages/chat/components/chatMarkdown.css`（全量位于 `@layer components` 内）。

### 5.1 默认态（Agent 气泡及非反色场景）

| 元素 / 选择器 | 关键属性与取值 | 15px 基准换算 |
|---|---|---|
| `.chat-markdown` | `font-size: 0.9375rem; line-height: 1.7; overflow-wrap: break-word; word-break: break-word;` | `15px` / `25.5px` |
| `.chat-markdown p` | `margin-top: 0.8em; margin-bottom: 0.8em;` | `12px 0` |
| `.chat-markdown p + p` | `margin-top: 1.6em;`（相邻段落 margin 取大值，抵消折叠后的减半） | 相邻段落视觉间隙 `24px` |
| `.chat-markdown h1` | `font-size: 1.5em; line-height: 1.3; font-weight: 700; margin: 1.25em 0 0.55em; letter-spacing: -0.015em;` | `22.5px` / `29.25px`，margin `~28px 0 12.4px` |
| `.chat-markdown h2` | `font-size: 1.3em; line-height: 1.35; font-weight: 700; margin: 1.25em 0 0.5em;` | `19.5px` / `26.3px`，margin `~24.4px 0 9.75px` |
| `.chat-markdown h3` | `font-size: 1.125em; line-height: 1.4; font-weight: 600; margin: 1.15em 0 0.45em;` | `~16.9px` / `23.6px`，margin `~19.4px 0 7.6px` |
| `.chat-markdown h4` | `font-size: 1em; line-height: 1.5; font-weight: 600; margin: 1.1em 0 0.4em;` | `15px` / `22.5px`，margin `16.5px 0 6px` |
| `.chat-markdown h5, h6` | `font-size: 0.933em; line-height: 1.5; font-weight: 600; margin: 1em 0 0.35em; color: var(--color-text-secondary);` | `14px` / `21px` |
| `.chat-markdown strong / em / del` | `strong`: `font-weight: 700`；`em`: `font-style: italic`；`del`: `line-through; opacity: 0.75` | — |
| `.chat-markdown ul, ol` | `margin: 0.75em 0; padding-left: 1.625em;`；`ul` 多级 `disc -> circle -> square`；`ol` 多级 `decimal -> lower-alpha -> lower-roman` | margin `11.25px 0`，缩进 `~24.4px` |
| `.chat-markdown li` | `margin: 0.35em 0; padding-left: 0.25em;`；`::marker { color: var(--color-text-secondary); }`；嵌套列表与松散列表 `li > p` 间距 `0.35em`（首尾归零） | `~5.25px` |
| `.chat-markdown ul.contains-task-list` / `li.task-list-item` | `list-style-type: none; padding-left: 0.25em;`（嵌套任务列表 `1.25em`）；checkbox `margin-right: 0.5em; vertical-align: middle; accent-color: var(--color-primary);` | 消除多余项目符号 |
| `.chat-markdown a` | `color: var(--color-primary); text-decoration: underline; text-underline-offset: 3px; text-decoration-thickness: 1px;`；hover 加粗至 `2px`（浅色切 `--color-primary-hover`，深色保持 `--color-primary` + `opacity: 0.85`） | — |
| `.chat-markdown :not(pre) > code` | 等宽字体栈，`font-size: 0.875em; padding: 0.15em 0.4em; border-radius: 0.375rem; background: var(--color-bg-tertiary); border: 1px solid var(--color-border); color: var(--color-text);`；`a code` 继承链接色 | `~13.1px` |
| `.chat-markdown pre` | `margin: 0.85em 0; padding: 0.85em 1em; border-radius: 0.5rem; background: var(--color-bg-tertiary); border: 1px solid var(--color-border); overflow-x: auto; font-size: 0.875em; line-height: 1.55;`；内部 `pre code` 重置透明底与 0 padding | — |
| `.chat-markdown pre:where(:has(> button))` | `margin: 0.75em 0; padding: 0; background: transparent; border: 0; border-radius: 0; overflow: visible;` | `ArtifactCard` 不出现多余灰色外框 |
| `.chat-markdown blockquote` | `margin: 0.85em 0; padding: 0.25em 0 0.25em 1em; border-left: 3px solid var(--color-primary); color: var(--color-text-secondary);`（首尾子元素 margin 归零） | — |
| `.chat-markdown hr` | `margin: 1.25em 0; border: 0; border-top: 1px solid var(--color-border);` | `~18.75px` |
| `.chat-markdown table / th / td` | `border-collapse: collapse; margin: 0.85em 0; width: auto; max-width: 100%; font-size: 0.9em; line-height: 1.5;`；单元格 `1px solid var(--color-border)`、`padding: 0.45em 0.75em`；`th` 底色 `var(--color-bg-tertiary)`、`font-weight: 600` | `13.5px` 表格字号 |
| `.chat-markdown svg / img` | `svg`: `display: block; max-width: 100%; height: auto;`；`img`: `max-width: 100%; height: auto; border-radius: 0.5rem;` | 保持原 SVG 渲染行为 |
| `.chat-markdown > :first-child` / `:last-child` | `margin-top: 0` / `margin-bottom: 0` | 贴合气泡上下内边距 |

### 5.2 反色态（`.chat-markdown.chat-markdown--inverse`，用户气泡）

所有子元素均基于白色与半透明白覆盖默认主题变量：
- `a`：`#ffffff` + `rgba(255, 255, 255, 0.78)` 下划线，hover 变为纯白 + `2px` 下划线；
- `:not(pre) > code`：`rgba(255, 255, 255, 0.18)` 底色 + `rgba(255, 255, 255, 0.28)` 边框 + `#ffffff` 文字；
- `pre`：`rgba(255, 255, 255, 0.14)` 底色 + `rgba(255, 255, 255, 0.26)` 边框 + `#ffffff` 文字；
- `blockquote`：`rgba(255, 255, 255, 0.65)` 左边框 + `rgba(255, 255, 255, 0.9)` 文字；
- `li::marker`：`rgba(255, 255, 255, 0.8)`；task-list checkbox：`accent-color: #ffffff`；
- `hr`、`th/td` 边框：`rgba(255, 255, 255, 0.3)`；`th` 底色：`rgba(255, 255, 255, 0.16)`；
- `h5/h6`：`rgba(255, 255, 255, 0.9)`。

---

## 6. 失败矩阵与回归风险

| 风险场景 | 潜在失效模式 | 防护措施 |
|---|---|---|
| **流式输出（SSE 增量渲染）** | DOM 后处理脚本导致闪烁、重排或吞字 | 纯声明式 CSS（无任何 JS DOM 后处理），`ReactMarkdown` 增量渲染保持原样；流式光标 `<span>` 留在 `.chat-markdown` 外侧兄弟位置，不受首尾 margin 裁剪影响 |
| **GFM 任务列表** | 恢复 `ul { list-style: disc }` 后，checkbox 左侧同时出现圆点项目符号 | 显式匹配 `remark-gfm` 输出的 `ul.contains-task-list` 与 `li.task-list-item`，设置 `list-style-type: none` 并保留嵌套缩进 |
| **表格** | 宽表格撑破气泡或回退丢失边框/表头底色 | 外层气泡保留 `overflow-x-auto`，表格保留 `border-collapse`、单元格 `1px solid var(--color-border)` 与 `th` `var(--color-bg-tertiary)` 底色 |
| **带语言标记代码块转 `ArtifactCard`** | `ReactMarkdown` 把 `<ArtifactCard>`（`<button>`）包裹在 `<pre>` 内，若无区分会在卡片外再套一层灰色边框代码框 | 新增 `.chat-markdown pre:where(:has(> button))` 去除外框与内边距；无语言标记的 `<pre><code>` 与只读会话代码块不受影响 |
| **共享会话只读态（`SharedSession.tsx`）** | 共享页样式缺失，或自定义文件下载 `<button>` / 外链 `<a>` 样式冲突 | `SharedSession.tsx` 直接复用 `ChatMessageRow`，Vite 自动随 `ChatMessagesPanel` chunk 加载 `chatMarkdown.css`；文件下载按钮带 Tailwind `underline`，外链 `<a>` 自动继承 `.chat-markdown a` / `--inverse a` |
| **用户消息（实底主色气泡）** | 链接、行内 code、引用、代码块出现深色字或浅灰底，导致对比度崩坏 | 为 `msg.role === 'user'` 挂 `.chat-markdown--inverse` 与 `data-chat-markdown-variant="inverse"`，全量提供白色/半透明白变体 |
| **内嵌组件与 LLM HTML/SVG** | 全局标签选择器（`a`、`svg`、`p`）压掉 `GeneratedVideo`、`ArtifactCard` 或 `rehypeRaw` 卡片上的 Tailwind utility 类 | 全部规则放入 `@layer components`，低于 Tailwind `@layer utilities`，显式 utility 类优先胜出 |
| **浏览器兼容性** | 旧浏览器不支持 `:has()` 时，`ArtifactCard` 外层 `<pre>` 退化为带底色容器 | Tailwind CSS v4 本身要求现代浏览器（Chrome 111+ / Safari 16.4+ / Firefox 128+），该范围内 `:has()` 已全面支持；即使极端退化也仅是多一层浅底框，不影响可点击性与功能 |

---

## 7. 验证记录

### 7.1 自动化测试

- 新增 5 项回归测试于 `core-ai-frontend/src/pages/chat/components/ChatMessagesPanel.test.tsx`，覆盖：
  1. agent 多段落回复带 `.chat-markdown`（非 `--inverse`，`data-chat-markdown-variant="default"`）并渲染预期 `<p>` 数量；
  2. 标题（`h1`–`h3`）、无序列表及嵌套列表、有序列表、GFM 任务列表（`ul.contains-task-list` / `li.task-list-item input[type="checkbox"]`）、行内 `code`、链接 `a[href]`、引用 `blockquote`、分隔线 `hr`、无语言标记 `pre > code`、GFM 表格（`table/th/td`）结构完整；
  3. 用户消息在常规模式与共享只读模式（`readOnly={true}`）均带 `.chat-markdown--inverse` 与 `data-chat-markdown-variant="inverse"`；
  4. 流式输出（`isStreamingLast={true}`）保持 `.chat-markdown` 正常渲染；
  5. `ChatMessagesPanel` 中带语言标记的代码块仍正确渲染为 `ArtifactCard`（`pre > button`）。
- **关于 jsdom 计算样式的说明**：项目 `vitest.config.ts` 未开启 `css: true`，且 jsdom 不完整评估 Tailwind v4 的 `@layer` 级联样式表，因此 `getComputedStyle(p).marginTop` 在 jsdom 中不可靠；此处未编写虚假的计算样式断言，实际像素盒模型与视觉间距留待 dev 环境真实浏览器验收。

### 7.2 命令与结果（主 agent 复核）

1. **生产构建**
   - 命令：`npm --prefix core-ai-frontend run build`（`tsc -b && vite build`）
   - 结果：**通过**（exit code `0`，产出 `build/dist/assets/ChatMessagesPanel-C80QWXZ-.css` `5,201 B`）。
   - 产物层级核对：`ChatMessagesPanel-*.css` 全量位于 `@layer components`，声明顺序在 `index-*.css` 的 `@layer utilities` 之前。
2. **前端单测**
   - 命令：`npm --prefix core-ai-frontend test -- src/pages/chat/components/ChatMessagesPanel.test.tsx`
   - 结果：**8 passed (8)**，耗时 `588ms`。
   - 全量套件：Windows 下若干与本次改动无关的页面测试（`WorkspaceDetail`、`SharedSession`、`Chat.recovery`、`DatasetList`、`App.sandbox-settings`、`GatewayProviders` 等）存在 CPU 争抢导致的 5000ms 超时抖动。实测证据：
     - 未改动的 master 基线（默认并发）：**22 failed / 389 passed**；
     - 本分支（`--maxWorkers=2`）：**4 failed / 407 passed**，失败项均为上述无关页面；
     - 这 4 个文件单独串行运行时 **21 passed (21)** 全绿。
   - 结论：这些失败是仓库既有的测试稳定性问题，与本次排版改动无因果关系；`ChatMessagesPanel.test.tsx` 在所有运行中 8/8 通过。
3. **部署后真实浏览器验证（dev，`2.0.444`，无注入）**
   - dev 环境 `core-ai-server` 滚动到镜像 `chancetop/core-ai-server:2.0.444`，2/2 Ready；页面加载的样式分包为 `ChatMessagesPanel-CkMCAQ9h.css`（与本地构建产物同名同哈希）。
   - 真实会话（`/chat?sessionId=deb560d6-…`）实测计算样式：
     - 正文 `15px` / `line-height 25.5px`；
     - 相邻 `<p>` 视觉间隙 `24px`（改前为 `0`）；
     - 列表 `list-style: disc`、`padding-left: 24.375px`，三级嵌套层级正常；
     - 行内 code 有底色（深色主题 `rgb(51, 65, 85)`，浅色主题 `rgb(241, 245, 249)`）；
     - 用户消息（主色实底）内的段落、列表与行内 code 反色可读（正文 `#fff`）。
   - 深色与浅色主题各截图核对：agent 多段落回复、嵌套列表、行内 code 层级清晰，段落之间有整行空行感，无文字贴边。
