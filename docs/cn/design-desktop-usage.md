# Core AI Desktop 用量统计 — Tech Design

| 项目 | 内容 |
|---|---|
| 状态 | 第 1–8 节已实现；第 9 节待定 |
| 创建日期 | 2026-12-25 |
| 范围 | Desktop 的 Usage 页面、本地用量账本、Cloud 用量读取 |

## 1. 目标

用户在 Desktop 里能看到自己用了多少 token、发了多少请求、请求是否成功，以及大概花了多少钱，并能按模型、连接、项目拆分。

## 2. 两个数据源

| | This computer | Cloud account |
|---|---|---|
| 来源 | `~/.core-ai/sessions/*/<session>.events.jsonl` | `GET /api/for-you/token-usage` |
| 覆盖 | 本机所有工作区，含 CLI 会话 | 当前登录账号 |
| 粒度 | 每个 turn：模型、连接、项目、状态、耗时、token、费用 | 每天、每个模型：token、费用；模型另有请求数 |
| 时区 | 本地 | UTC |

本地会话使用 Server 模型时，CLI 会把 trace 上报给 Server，因此同一次请求两边都有。页面一次只显示一个来源，不做合计。

## 3. 统计口径

- **请求**：一个 agent turn。`source` 不是 `user` 的（后台任务回执、agent 事件）标为 automatic，仍计入总数。
- **失败、取消、已撤销的 turn 都计入**，因为 token 已经花掉。引擎的 `usage/summary`（插件 `usage.read` 使用）描述的是会话现状，不含失败和已撤销的 turn，所以数字会更小。
- **不重复计数**：fork 继承的 turn（`inherited`）和子 agent 线程（`~sub~`）跳过；子 agent 的 token 已含在发起它的 turn 里。
- **成功率** = 完成 /（完成 + 失败），取消不算失败。
- **费用**是引擎按单价算的估值。有 token 但费用为 0 视为"没有单价"，显示 `—`，不显示 `$0`。
- 引入 transcript 之前的会话没有记录，无法统计。

## 4. 本地账本

`{userData}/usage/usage.db`（SQLite），每个 turn 一行，只存计数和元数据，不存提示词、回答或会话标题。

- transcript 只追加，所以记住每个文件读到的偏移量，每次只解析新增部分。turn 与偏移量在同一事务提交。
- 触发时机：启动 5 秒后、turn 开始或结束时、打开页面时，以及删除会话之前。
- 删除会话会删掉 transcript，但账本保留计数。

**连接归属**：transcript 只记模型，不记连接，由主进程在入账时补上：

1. 会话在 `models.json` 里选过连接，且模型一致，用该连接；
2. 会话没选过，且 turn 发生在 10 分钟内，用当前默认连接；
3. 更早的 turn，只有唯一一个直连服务商提供该模型、且未登录 Server 时才归属，否则记为"未记录"。

## 5. 代码位置

| 职责 | 文件 |
|---|---|
| 时间窗口、格式化、报表类型 | `core-ai-desktop/src/shared/usage.ts` |
| 解析 transcript | `core-ai-desktop/src/main/usage/transcriptUsage.ts` |
| 账本 | `core-ai-desktop/src/main/usage/UsageStore.ts` |
| 扫描与聚合 | `core-ai-desktop/src/main/usage/UsageTracker.ts` |
| Cloud 读取 | `core-ai-desktop/src/main/home/HomeDataClient.ts`（`tokenUsage`） |
| 页面与图表 | `core-ai-desktop/src/renderer/usage/` |

## 6. 订阅额度（Plans）

显示本机已登录的 Claude Code、Codex、Antigravity 订阅还剩多少。位于筛选条上方，因为时间范围和项目对它不生效。

**原则**：只通过各家 CLI 自己提供的接口读取，不读令牌、钥匙串或凭据文件，也不保存输出里的账号信息。Anthropic 的条款不允许第三方收集或代管 Claude.ai 凭据，所以这一条不能放松。

| 工具 | 接口 | 未登录时 |
|---|---|---|
| Claude Code | `claude -p /usage --output-format stream-json`，读 `usage_report.rate_limits` | 先用 `claude auth status --json` 判断 |
| Codex | `codex app-server`，`account/rateLimits/read` | 返回 authentication required |
| Antigravity | `agy usage --json` | stderr 提示 sign in |

三者都不产生模型调用。`usage_report` 被 Anthropic 标为实验性，格式变了会显示错误信息，不影响页面其他部分。

- **刷新**：打开页面时读取，5 分钟内复用；某个窗口过了重置时间则立即失效；失败后 1 分钟内不重试。没有后台轮询。
- **失败时**保留 1 小时内的上一次结果，并注明时间。
- **Codex 的 `ordinaryUsageAllowed`** 是服务端的最终判断，为 false 时显示 Limit reached，不用百分比推断。
- 代码在 `core-ai-desktop/src/main/plans/`、`src/shared/planQuota.ts`、`src/renderer/usage/planSection.ts`。新增一家只需在 `planReaders.ts` 加一个读取器。

## 7. 按来源和模型拆分（Models by source）

两级表格：来源 → 模型名。来源包括 core-ai 的每个连接，以及本机的 Claude Code、Codex、Antigravity。条形图是模型在**所在来源内**的占比，否则一个重度使用的工具会把其他来源压成 0。

| 工具 | 记录位置 | 取什么 | 去重 |
|---|---|---|---|
| Claude Code | `~/.claude/projects/**/*.jsonl` | `message.model`、`message.usage` | 消息 id。同一条消息按内容块写多行，取 output 最大的一行 |
| Codex | `~/.codex/sessions`、`archived_sessions` | `token_usage_record` | `response_id` |
| Antigravity | `~/.gemini/antigravity*/conversations/*.db` | `gen_metadata` 里的模型 id 和 token 数 | 会话 id + 序号 |

- **口径**：这三家的一次请求是一次模型响应，core-ai 的一次请求是一个 turn，两者不能直接比次数，token 可以比。顶部的数字和图表只含 core-ai。
- **Codex 早期版本**的用量记录不带模型名，要用它前面 `turn_context` 里的模型。带用量的记录即使缺别的字段也不能丢弃，缺模型名时记为"未记录"。
- **Antigravity 的格式没有官方文档**（SQLite 里的 protobuf）。每行都校验"输出 = 思考 + 回答"，对不上就标记为无法读取，不显示可疑数字。没人打开的库以 immutable 方式读取，不在它的目录里留下任何文件。
- **独立进程**：Codex 的记录可能有数 GB，扫描放在 utility process 里，降低优先级，按文件从新到旧读。账本是 `{userData}/usage/tools.db`，记住每个文件的读取位置，之后只读新增部分。
- 只在打开 Usage 页时扫描，两次间隔至少 1 分钟，空闲 2 分钟后进程退出。
- 选了某个项目时不显示这三家，因为它们没有按 core-ai 的项目拆分。
- 代码在 `core-ai-desktop/src/main/toolUsage/` 和 `src/renderer/usage/sourcesCard.ts`。

## 8. Cloud 按模型拆分

`GET /api/for-you/token-usage` 的返回增加 `models`：`model`、`call_count`、`input_tokens`、`output_tokens`、`total_tokens`、`cached_tokens`、`cost_usd`，按总 token 从多到少排序。

- 历史天数取自 `analytics_daily_stats`（走已有的 `(user_id, date)` 索引，不需要迁移），当天的从实时 trace 累加，与每日总量的划分方式相同。
- 没有模型名的 trace 记为 `unknown`，和每日汇总任务写入的值一致。没有产生任何用量的模型不返回。
- `analytics_daily_stats` 只在配置了 gateway 模型时才由每日任务写入，没有写入的日期会让各模型之和小于总量。
- 旧版服务端没有这个字段，桌面端会提示需要更新版本，其余内容照常显示。

## 9. 后续

- **API key 类套餐**（GLM、Kimi、MiniMax、阿里云百炼）：现有直连服务商即可接入，用量已按连接拆分；额度查询接口需逐家确认。
- **用订阅跑任务**：像 Orca 那样启动官方 CLI 作为 agent，等于新增一种运行时，需要单独设计，并核对当时的订阅条款。
- **同一工具的多账号切换**：未做。
