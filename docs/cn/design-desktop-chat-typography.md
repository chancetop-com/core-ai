# Desktop Chat 消息排版优化设计

> 状态：已实现（2026-12-04，未发版）
> 关联代码：`core-ai-desktop/src/renderer/styles.css`（`.bubble.md` 区块）、`core-ai-desktop/src/renderer/app.ts`（`renderMarkdownInto`）、`core-ai-desktop/test/chatTypography.smoke.cjs`
> 参照：`docs/cn/design-chat-typography.md`（Web Chat 排版优化，dev `2.0.444` 已验收）

---

## 1. 用户需求原文

> 参考最近core-ai-server的chat页面的assistant的消息的UI的展示优化，我们desktop的chat消息也做一些优化

目标：让 desktop chat 的 assistant Markdown 回复具备与 Web chat 一致的阅读节奏（段落空行、标题层级、列表符号、代码 / 引用 / 表格可辨识），同时保持 desktop 的终端调色板、紧凑布局和现有流式渲染行为不变。

---

## 2. 现状核对

### 2.1 渲染链路（源码核对）

| 环节 | 位置 | 事实 |
|---|---|---|
| Markdown 解析 | `core-ai-desktop/src/renderer/app.ts:70-84` | `marked` 开启 `gfm: true, breaks: true`，输出经 `DOMPurify.sanitize` 后写入 `innerHTML` |
| 代码高亮 | `core-ai-desktop/src/renderer/app.ts:86-97` | 对 `pre code.language-*` 调用 `hljs.highlightElement`，配色走 CLI ANSI 调色板 |
| Assistant 气泡 | `core-ai-desktop/src/renderer/app.ts:5153-5161` | `.msg.assistant > .role + .bubble.md > .md-body`，正文由 `renderMarkdownInto` 渲染 |
| 流式输出 | `core-ai-desktop/src/renderer/app.ts:5273-5320` | 每 50ms 合并重绘一次 `.md-body`，DOM 结构不因排版变化 |
| 远端历史 | `core-ai-desktop/src/renderer/app.ts:4915-4930`、`10525-10530` | 远端会话复用同一个 `addMessageBubble` / `.bubble.md`，本改动自动覆盖 Server 会话 |
| 其他复用面 | `core-ai-desktop/src/renderer/app.ts:7577-7581`、`styles.css:1562-1563` | Memory 面板与文件预览也复用 `.bubble.md`，样式需保持通用、可预览 |
| 样式定义 | `core-ai-desktop/src/renderer/styles.css:775-798` | 手写 CSS（非 Tailwind），选择器统一以 `.bubble.md` 作用域限定 |

### 2.2 当前实测数据（959×897 视口，深色主题，真实 marked 输出）

测试方式：用 desktop 的 `marked@18.1.0`（与 `app.ts` 相同配置）渲染多段中文示例，在 Chromium 中加载真实 `styles.css`，读取 `getComputedStyle`。

| 元素 | 当前值 | 问题 |
|---|---|---|
| `.md-body` 正文 | `font-size: 14px`，`line-height: 21.7px`（1.55） | 长中文段落偏挤 |
| `p` | `margin: 0 0 8px` | 相邻段落视觉间隙仅 `8px`，没有“空行”感 |
| `p + p` | 无专门规则 | 段落之间仍是紧凑块 |
| `h2` | `15.5px / 20.9px`，`margin: 0 0 6px`（首元素时上边距被裁剪） | 标题与正文层级不明显，上下间距不足 |
| `h3` | `14px / 18.9px`，`margin: 10px 0 6px` | 与正文同字号，只靠橙色区分 |
| `h4` | `13px / 17.55px`，`margin: 10px 0 6px` | 比正文更小，层级倒挂 |
| `ul` / `ol` | `margin: 4px 0 8px`，`padding-left: 22px` | 列表与段落距离过近，项目符号区域偏窄 |
| `li` | `margin: 2px 0` | 多行列表项之间没有呼吸感 |
| 行内 `code` | `12px`，`padding: 0 4px`，`border-radius: 4px` | 与正文区分尚可，但左右内边距偏小 |
| `pre` | `margin: 6px 0 8px`，`padding: 8px 10px`，`line-height: 21.7px` | 代码块内外间距偏紧 |
| `blockquote` | `margin: 6px 0`，`padding: 2px 10px`，硬编码 `#8a8a8a` | 间距小，且颜色未走主题变量 |
| `table` | `font-size: 12.5px`，`margin: 6px 0`，单元格 `4px 8px` | 表头无底色，宽表格无横向滚动保护 |
| `a` | `color: var(--accent)`，浏览器默认下划线 | 下划线偏移未调，hover 无强调 |
| 气泡 | `.msg` 最大宽度 `900px`，`.bubble` 内边距 `9px 12px` | 正文 14px 时四周略贴边 |

### 2.3 根因

desktop 的 Markdown 样式是**手写终端风格**（`.bubble.md`，见 `styles.css:775` 注释 “CLI terminal palette”），最初服务于 CLI 风格的短输出：段落只给底部 `8px`，标题只给 `10px / 6px`，列表只给 `4px / 8px`。它并不存在 Web 端 Tailwind Preflight 清空 margin 的问题，但同样没有为“多段长回复”设计阅读节奏。因此问题不是某条规则写错，而是整套垂直节奏按紧凑终端输出调的，需要一次性对齐到 Web 端的排版基准。

---

## 3. 与 Web 端对照

| 维度 | Web 端（已验收） | Desktop 当前 | Desktop 目标 |
|---|---|---|---|
| 正文字号 | `15px`（0.9375rem） | `14px` | `14px`（保持 app 基准密度） |
| 正文行高 | `1.7`（25.5px） | `1.55`（21.7px） | `1.7`（23.8px） |
| 段落间距 | 视觉约 `24px`（`p+p` 1.6em 抵消折叠） | `8px` | 视觉约 `23.8px`（`p+p` 1.7em） |
| 标题层级 | 22.5 / 19.5 / 16.9 / 15px，上大下小 margin | 17 / 15.5 / 14 / 13px，`10px / 6px` | 18 / 16.5 / 15 / 14px，扩大上下 margin |
| 列表缩进 | `padding-left: 1.625em` | `22px` | `1.7em`（约 23.8px） |
| 列表项间距 | `0.35em` | `2px` | `0.3em` |
| 行内 code | `0.875em`，浅底 + 边框 + 圆角 | `12px`，浅底 + 边框 + 圆角 | `0.86em`，加大水平内边距 |
| 代码块 | `0.85em 1em` padding，`0.5rem` 圆角 | `8px 10px`，`7px` 圆角 | `9px 11px`，`7px` 圆角，行高 1.55 |
| 链接 | 主色 + 下划线，offset 3px，hover 加粗 | 主色 + 默认下划线 | 主色 + 下划线 offset 2px，hover 加粗 |
| 引用 | 主色左边框 + 主题弱化文字 | 硬编码灰色 + `border-strong` | `var(--muted)` + `border-strong`，间距扩大 |
| 表格 | 边框 + `th` 底色 + 横向滚动 | 边框，`th` 无底色 | 保留边框，`th` 用 `--bg-elev`，表格横向滚动 |
| 阅读列宽 | 约 `676px` | `.msg` 最大 `900px` | 保持 `900px`（见决策 D13） |
| 配色 | 主题 `--color-*` tokens | CLI 终端调色板（彩色标题） | **保持 CLI 调色板**（见决策 D2） |

---

## 4. 方案与决策台账

| 编号 | 决策项 | 结论 | 理由 |
|---|---|---|---|
| D1 | 样式落点 | 继续写在 `core-ai-desktop/src/renderer/styles.css` 的 `.bubble.md` 区块，不新增 CSS 文件 | desktop 是手写全局样式表，无 Tailwind / CSS Module；新增文件要改 `build.mjs` 或额外的 `<link>`，收益为零 |
| D2 | 是否改成 Web 端中性配色 | **保留** CLI 终端调色板（h1 青 / h2 绿 / h3 橙） | 这是 desktop 与 Web 端的产品识别差异；用户要的是“展示优化”，不是把 desktop 变成 Web 皮肤。只调整字号、字重与间距 |
| D3 | 正文字号 | 保持 `14px`，行高提升到 `1.7` | desktop 全 UI 基准为 14px（`body` 定义），周边 chip / 面板为 11.5–12.5px；单独把正文提到 15px 会与整体密度脱节。中文在 14px / 1.7 下已达到可读区间 |
| D4 | 段落节奏 | `p { margin: 0.85em 0 }` + `p + p { margin-top: 1.7em }` | 相邻块 margin 折叠取较大值；只给 `0.85em` 会得到 11.9px 的间距，仍偏挤。`p+p` 取 1.7em 后折叠结果为 23.8px，接近 Web 端的 24px，形成“一整行空行”的视觉效果 |
| D5 | 标题比例 | h1 18px / h2 16.5px / h3 15px / h4 14px / h5-h6 13.5px；字重 700 / 700 / 600 / 600 / 600；margin 上大下小 | 修正当前 h3 与正文同字号、h4 比正文更小的层级倒挂；字号增幅控制在 desktop 紧凑布局内，不采用 Web 端的 22.5px h1 |
| D6 | 列表与任务清单 | `ul/ol` 缩进 `1.7em`，`li` 间距 `0.3em`，marker 用 `--muted`；任务清单用 `ul:has(> li > input[type='checkbox'])` 与 `li:has(> input[type='checkbox'])` 去符号、贴左对齐 | `marked@18` 不输出 `contains-task-list` / `task-list-item` 类名（已实测：只有裸 `<input type="checkbox">`），不能用 Web 端的类名选择器；Chromium 120 完整支持 `:has()` |
| D7 | 行内 code 与代码块 | 行内 `0.86em` + `padding: 1px 4px`；`pre` `margin: 0.85em 0`、`padding: 9px 11px`、`line-height: 1.55`、`tab-size: 2` | 行内 code 增加 1px 垂直内边距后与中文基线更协调；代码块内外间距对齐段落节奏的半档 |
| D8 | 链接 | 显式 `text-decoration: underline`、`text-underline-offset: 2px`、`text-decoration-thickness: 1px`；hover 加粗到 2px | 不依赖浏览器默认下划线位置；hover 给出明确反馈，且不引入新颜色 |
| D9 | 引用 | `border-left: 3px solid var(--border-strong)`，文字 `var(--muted)`，`margin: 0.9em 0`，首尾子元素 margin 归零 | 去掉硬编码 `#8a8a8a`，浅 / 深色都走主题变量；首尾归零避免引用块内部出现双倍留白 |
| D10 | 表格 | `display: block; overflow-x: auto; max-width: 100%`；`th` 底色 `var(--bg-elev)`、`font-weight: 600`；单元格 `5px 10px` | 宽表格在窄窗口不撑破气泡；表头底色让首行可辨识 |
| D11 | 气泡内边距 | assistant 消息 `.msg .bubble.md` 从 `9px 12px` 调到 `11px 14px`；用户气泡保持 `9px 12px` | 正文行高与字号不变的前提下，四周多 2px 可以消除文字贴边感；用户消息是纯文本、行高 1.55，不需要同步膨胀 |
| D12 | 渲染链路 | 不改 `app.ts` / `marked` 配置 / 流式重绘 | 纯 CSS 改动即可达成目标；流式渲染、代码高亮、本地图片重写都保持原路径，避免引入回归面 |
| D13 | 阅读列宽 | `.msg` 最大宽度保持 `900px` | 收窄消息列会同时影响用户气泡、Plan 卡片、工具面板与用户既有布局习惯，属于独立的布局决策；本次先对齐“文字内部的节奏”，列宽如需调整再单独评审 |
| D14 | 用户气泡是否套 Markdown | 不套 | desktop 用户消息始终以 `textContent` 渲染（`app.ts:5162-5167`），没有 Markdown 语义，也不存在 Web 端“主色实底反色”问题；保持现状 |

---

## 5. 具体 CSS 规格

文件：`core-ai-desktop/src/renderer/styles.css`，`/* ---------- markdown (assistant output, CLI terminal palette) ---------- */` 区块（约 775–798 行）。

### 5.1 正文与段落

| 选择器 | 改前 | 改后 |
|---|---|---|
| `.bubble.md .md-body` | 继承 `14px / 1.55` | 增加 `line-height: 1.7; overflow-wrap: break-word;` |
| `.bubble.md p` | `margin: 0 0 8px` | `margin: 0.85em 0`（11.9px） |
| `.bubble.md p + p` | 无 | `margin-top: 1.7em`（23.8px，折叠后生效） |
| `.bubble.md .md-body > :first-child` | `margin-top: 0` | 保留 |
| `.bubble.md .md-body > :last-child` | `margin-bottom: 0` | 保留 |

### 5.2 标题

| 选择器 | 改后 |
|---|---|
| `h1` | `font-size: 18px; line-height: 1.3; font-weight: 700; margin: 1.15em 0 0.5em; color: #5fafd7; letter-spacing: -0.01em;` |
| `h2` | `font-size: 16.5px; line-height: 1.35; font-weight: 700; margin: 1.15em 0 0.5em; color: #87d787;` |
| `h3` | `font-size: 15px; line-height: 1.4; font-weight: 600; margin: 1.05em 0 0.45em; color: #ffaf87;` |
| `h4` | `font-size: 14px; line-height: 1.45; font-weight: 600; margin: 1em 0 0.4em; color: inherit;` |
| `h5, h6` | `font-size: 13.5px; line-height: 1.45; font-weight: 600; margin: 0.95em 0 0.35em; color: var(--muted);` |
| `strong / em / del` | `strong` 700；`em` italic；`del` line-through + opacity 0.75 |

浅色主题继续使用现有覆盖：`h1 #1c6ea8`、`h2 #2f8a4e`、`h3 #b4620e`（`styles.css:1691-1698`），只跟随字号 / 间距新规则。

### 5.3 列表

| 选择器 | 改后 |
|---|---|
| `ul, ol` | `margin: 0.7em 0; padding-left: 1.7em;` |
| `ul` | `list-style-type: disc;`（嵌套 `circle` → `square`） |
| `ol` | `list-style-type: decimal;`（嵌套 `lower-alpha` → `lower-roman`） |
| `li` | `margin: 0.3em 0; padding-left: 0.15em;` |
| `li::marker` | `color: var(--muted);` |
| `li > ul, li > ol` | `margin: 0.25em 0;` |
| `li > p` | `margin: 0.3em 0;`，首尾子元素归零 |
| 任务清单 | `ul:has(> li > input[type='checkbox']) { padding-left: 0.4em; }`；`li:has(> input[type='checkbox']) { list-style: none; padding-left: 0; }`；checkbox `margin-right: 0.5em; vertical-align: middle; accent-color: var(--accent);` |

### 5.4 行内元素、代码与引用

| 选择器 | 改后 |
|---|---|
| `a` | `color: var(--accent); text-decoration: underline; text-underline-offset: 2px; text-decoration-thickness: 1px;`；hover `text-decoration-thickness: 2px;` |
| `:not(pre) > code` | 保留等宽字体与橙色，`font-size: 0.86em; padding: 1px 4px; border-radius: 4px; background: var(--bg-elev); border: 1px solid var(--border);` |
| `pre` | `margin: 0.85em 0; padding: 9px 11px; border-radius: 7px; background: var(--bg-input); border: 1px solid var(--border); overflow-x: auto; line-height: 1.55; tab-size: 2;` |
| `pre code` | 保留 `border: 0; background: transparent; padding: 0; white-space: pre;`，`font-size: 12px; line-height: inherit;` |
| `blockquote` | `margin: 0.9em 0; padding: 0.2em 0 0.2em 12px; border-left: 3px solid var(--border-strong); color: var(--muted);`；首尾子元素 margin 归零 |
| `hr` | `margin: 1.25em 0; border: 0; border-top: 1px solid var(--border);` |
| `img` | `max-width: 100%; height: auto; border-radius: 6px;` |
| `svg` | `display: block; max-width: 100%; height: auto;` |

### 5.5 表格

| 选择器 | 改后 |
|---|---|
| `table` | `display: block; overflow-x: auto; max-width: 100%; border-collapse: collapse; margin: 0.9em 0; font-size: 12.5px; line-height: 1.5;` |
| `th, td` | `border: 1px solid var(--border); padding: 5px 10px; text-align: left; vertical-align: top;` |
| `th` | `background: var(--bg-elev); font-weight: 600;` |

### 5.6 气泡

| 选择器 | 改后 |
|---|---|
| `.msg .bubble.md` | `padding: 11px 14px;`（仅 assistant 消息气泡） |
| `.msg.user .bubble` | 不变（纯文本用户消息） |

---

## 6. 失败矩阵

| 风险场景 | 潜在失效模式 | 防护 / 验证 |
|---|---|---|
| 流式输出（50ms 合并重绘） | 新段落出现时页面跳动，或 `p+p` 规则导致光标位置抖动 | 纯 CSS、无 DOM 后处理；`p+p` 只影响块间距。用真实流式预览（逐段追加）观察滚动是否仍贴底 |
| 代码块超长 / 无换行 | 横向撑破气泡 | `pre` 保留 `overflow-x: auto`；预览覆盖 120 字符单行代码 |
| 宽表格 | 撑破 `.bubble.md` 或溢出到侧栏 | `table { display: block; overflow-x: auto; }`；预览覆盖 6 列宽表 |
| 任务清单 | `marked@18` 不输出 `contains-task-list`，沿用 Web 端的类名选择器会失效 | 已实测 DOM 为裸 `<input type="checkbox">`；改用以 `:has()` 驱动的选择器，并在预览中核对 checkbox 前无项目符号 |
| 嵌套列表 | 二级、三级符号 / 缩进错乱 | `ul ul`、`ul ul ul`、`ol ol`、`ol ol ol` 分别声明；预览覆盖三级嵌套 |
| 共享 `.bubble.md` 的其他面 | Memory 面板、文件预览被 assistant 气泡的 padding / 行高误伤 | 气泡内边距只作用于 `.msg .bubble.md`；其余规则是 Markdown 通用改进，文件预览的 `.file-preview .bubble.md` 仍重置 `background / border / padding` |
| 浅色主题 | 标题色、引用色、表格底色对比度不足 | 所有新增颜色走 `--border` / `--muted` / `--bg-elev` 变量；浅色主题截图复核 |
| 用户气泡 | 与 assistant 排版不一致 | 用户消息不渲染 Markdown，保持 `textContent` + 1.55 行高；仅 assistant 气泡增加 padding |
| 链接与行内 code 嵌套 | `a > code` 继承橙色导致与链接色冲突 | 保留 `.bubble.md a code { color: inherit; }`，链接色优先 |
| 首尾 margin 裁剪 | 首段 / 末段仍有多余上下留白 | 保留 `.md-body > :first-child` / `:last-child` 规则；预览首尾各放标题 / 段落验证 |

---

## 7. 验证计划

1. **静态检查 / 构建**
   - `npm --prefix core-ai-desktop run check`（`tsc --noEmit`）
   - `npm --prefix core-ai-desktop run build`（esbuild 产物包含更新后的 `styles.css`）
2. **回归测试**
   - `npm --prefix core-ai-desktop test`（node:test 套件；CSS 改动不影响逻辑测试，作为无回归证据）
3. **真实浏览器排版验收（无注入）**
   - 用 desktop 自带的 `marked@18.1.0` + 真实 `styles.css` 生成 assistant 气泡预览，覆盖：多段中文、h2–h4、三级列表、任务清单、行内 code、带语言代码块、表格、引用、链接、`hr`、首尾元素。
   - 读取 `getComputedStyle`：正文 14px / 23.8px；相邻 `p` 视觉间隙 ≥ 22px；列表 `padding-left` ≈ 23.8px；任务清单无 marker；表格可横向滚动；代码块 `overflow-x: auto`。
   - 深色、浅色主题各截图一张，对比改前截图。
4. **Electron smoke**
   - 已新增 `core-ai-desktop/test/chatTypography.smoke.cjs`，用真实 Chromium 布局断言关键指标（正文行高、段落间隙、列表缩进、任务清单、代码块、表格、链接、气泡内边距、首尾 margin，以及浅色主题）。该测试与现有 `homePage.smoke.cjs` 一样手动运行，不进入 `npm test`。

---

## 8. 验收记录

### 8.1 命令与结果

| 命令 | 结果 |
|---|---|
| `npm --prefix core-ai-desktop run check` | 通过（`tsc --noEmit` 无输出） |
| `npm --prefix core-ai-desktop run build` | 通过；`dist/renderer/styles.css` 已包含新规则 |
| `npm --prefix core-ai-desktop test` | **341 passed / 1 skipped / 0 failed**（342 项；跳过项为环境不允许创建 symlink，与本次改动无关） |
| `.\node_modules\.bin\electron.cmd test\chatTypography.smoke.cjs` | 通过（深色 + 浅色两套断言；Electron 44 / Chromium 140） |

### 8.2 真实浏览器计算样式（改后）

测试方式：desktop 自带 `marked@18.1.0`（`gfm + breaks`，与 `app.ts:70` 一致）+ 真实 `styles.css`，959×897 视口。

| 指标 | 改后实测 |
|---|---|
| `.md-body` 正文 | `font-size: 14px`，`line-height: 23.8px`（1.7） |
| 相邻 `p` 视觉间隙 | `23.796875px`（改前 8px） |
| 首个元素 `margin-top` | `0px`（`:first-child` 裁剪生效） |
| `h2` | `16.5px / 22.275px`，`margin-bottom: 8.25px`，颜色 `rgb(135, 215, 135)` |
| `h3` | `15px / 21px`，`font-weight: 600`，`margin: 15.75px 0 6.75px` |
| `ul` / `li` | `padding-left: 23.8px`；`li` `margin: 4.2px 0` |
| 任务清单 | `ul` `padding-left: 5.6px`；`li` `list-style: none`；checkbox `accent-color: rgb(110, 168, 254)` |
| 行内 `code` | `12px`，`padding: 1px 4px`，背景 `rgb(27, 33, 43)` |
| `pre` | `padding: 9px 11px`，`line-height: 18.6px`（12px × 1.55），`overflow-x: auto` |
| `blockquote` | `margin: 12.6px 0`，`padding-left: 14px`，文字 `rgb(138, 148, 163)`（主题 `--muted`） |
| `table` | `display: block`，`overflow-x: auto`，`th` 背景 `rgb(27, 33, 43)`，单元格 `5px 10px` |
| 链接 | `text-decoration: underline`，`offset: 2px`，`thickness: 1px` |
| assistant 气泡 | `padding: 11px 14px`（改前 `9px 12px`） |
| 浅色主题 | body 背景 `rgb(244, 246, 248)`，h2 颜色 `rgb(47, 138, 78)` |

### 8.3 视觉验收

- 深色主题：多段中文、三级标题、粗体 / 斜体 / 行内 code、嵌套列表、任务清单、代码块、表格、引用、链接、`hr` 均按预期呈现；段落之间有整行空行感，气泡首尾无多余留白。
- 浅色主题：标题色、引用色、表头底色、行内 code 背景对比度正常；终端调色板的层级色保持。
- 改前 / 改后截图均在真实 Chromium 中截取（`file:///C:/Users/stephen/AppData/Local/Temp/chat-typo/`，临时文件，不进入仓库）。

### 8.4 遗留事项

- desktop 当前运行实例仍加载旧版 `dist`，需重启 Desktop 后生效；本次未发版、未重启用户的运行实例。
- `.msg` 最大宽度仍为 `900px`。若后续认为宽屏下中文行宽偏长，可单独评审“收窄消息列 / 居中阅读列”的布局决策（D13），不与本次排版节奏混在一起。

