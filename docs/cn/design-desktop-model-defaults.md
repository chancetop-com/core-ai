# 桌面端默认模型与 Thinking 设计

| 项目 | 内容 |
|---|---|
| 状态 | 已实现（2026-12-26），桌面端 0.1.138；2026-12-28 起对话中途可以换进换出 Antigravity，模型和 Thinking 合成一个菜单 |
| 关联文档 | [design-desktop-provider-identity-and-model-picker.md](design-desktop-provider-identity-and-model-picker.md)，本文取代其中"默认连接"的交互 |

## 问题

"Default connection" 一个开关回答了两个不同的问题：

- 用户问的是：新对话用什么？
- 系统问的是：手机发起的对话、CLI 这些地方，用什么模型？

Antigravity（agy）只能回答第一个。Google 允许它作为完整的 Agent 运行，不允许当模型接口。系统的限制因此删掉了用户的选项，页面上也没有解释。

Thinking 有类似的错位：档位存在连接上，用户却以为自己在调眼前这个模型。

## 产品规则

1. **先有连接，再选默认**。Settings → Models & Gateway 先列连接（Server、ChatGPT、Antigravity、API key），再问新对话用什么。
2. **默认选到模型，不只是连接**，并且包含 Antigravity。
3. **一个选择管所有地方，除非它做不到**。选的是模型，手机对话和 CLI 跟着用。选的是 Antigravity，才多问一项"Everything else uses"。
4. **对话里的选择只影响这个对话**。换完可以一键设为新对话的默认。
5. **显示什么就用什么**。对话和它的模型一起创建，设不成就不创建，消息不会改发给别的模型。
6. **连接新账号不改变默认**。只连了 Antigravity 时它就是默认，之后再连别的，新对话仍然用它；断开后重连，也不会抢回默认。
7. **对话不绑定模型**。任何时候都可以换成任何模型，包括 Antigravity。换之前说过的话，新模型都知道。见[对话中途切换](#对话中途切换)。
8. **Thinking 属于模型**。每个模型只列自己支持的档位，记住自己的选择，在所有对话里一致，从下一次请求起生效。

## 架构

| 内容 | 位置 | 谁写 |
|---|---|---|
| 连接，以及每个连接的默认模型 | `llm-providers.json` 的 `profiles[].defaultModel`、`serverModel` | 桌面端、CLI |
| 其余地方用的连接 | `llm-providers.json` 的 `default`，始终是模型 | 桌面端、CLI |
| 新对话改用的 Agent | 桌面端 `settings.json` 的 `newChatAgent`，只在选了 Antigravity 时存在 | 桌面端 |
| 模型支持的档位 | `profiles[].modelReasoningLevels`，没有时用 `reasoningLevels` | 桌面端（ChatGPT 目录） |
| 用户选的档位 | `llm-providers.json` 的 `thinkingLevels[连接][模型]`，`off` 表示由模型决定 | 引擎 |

- **为什么 `newChatAgent` 不放进共用文件**：CLI 跑不了 Antigravity。放进去的话，每个读取方都要处理一个自己用不了的默认值。
- **为什么档位不放进连接配置**：连接描述"能做什么"，档位是"用户选了什么"。分开后，编辑连接不会碰到用户的选择。改连接 ID 时，档位跟着迁移。
- **即时生效**：`ModelThinking.apply` 把档位写进运行中的 `LLMProviderConfig`，请求时按模型取值。以前要重启引擎，会中断同一项目里正在运行的其他对话。
- **多个引擎**：每个项目一个引擎进程。`thinking/get` 会先重读文件再应用，所以界面显示的就是当前引擎在用的。
- **终端**：`/thinking` 改用同一份设置，两边不会互相覆盖。
- **兼容**：旧版 CLI 能读新文件，但它写入时（例如 `/model`）会丢掉 `thinkingLevels` 和 `modelReasoningLevels`。0.1.137 及更早的桌面端不传 `model`，仍走原来的按连接设置。
- **文件损坏**：`llm-providers.json` 读不出来时，引擎拒绝写入，因为里面可能还有 API key。

### Server 模型的档位

Server 只接受 none、low、high、max，再换算到模型声明的档位（`GatewayReasoningEffort`）。界面显示换算后的名字，换算不到的不列：

| 模型声明 | 界面显示 | 发送 |
|---|---|---|
| low, medium, high, xhigh | low, high, xhigh | low, high, max |
| low, medium | low, medium | low, high |
| none | 不显示 Thinking | — |

`ServerThinkingLevels` 与 Server 端的规则必须一致。两边的测试（`ServerThinkingLevelsTest`、`GatewayReasoningEffortTest`）用同一组用例，改一边要同时改另一边。

## 对话中途切换

core-ai 自己的 agent 和 `agy` 各有一份历史，切换时要把对话交过去。

| 方向 | 新的一方得到什么 | 做法 |
|---|---|---|
| 其他模型之间 | 完整历史 | 原地换 provider，和以前一样 |
| Antigravity → 其他模型 | 用户和 `agy` 说过的话 | 会话存盘后用 core-ai 的 agent 重新打开，历史里本来就有这些话 |
| 其他模型 → Antigravity | 用户和模型说过的话，最近 6 万字符 | `agy` 新开一个会话，第一条消息前带上这些话（`EarlierChat`） |

- **不带工具调用**：两边的工具不同，结果已经在项目文件里。交接说明里提醒 `agy` 先看文件的现状。
- **什么时候算交接过**：`agy` 答完第一条消息才保存它的会话 ID。中途崩溃，下一条消息会重新交接。
- **什么时候要重新交接**：别的模型开始了新的一轮，或者撤销了消息，`agy` 的旧会话就作废。只是切过去看一眼再切回来，`agy` 接着用原来的会话。
- **正在运行时不能切**：包括后台任务和生成中的视频，因为重新打开会话会中断它们。

## 模型菜单

模型和 Thinking 原来是两个系统下拉框。模型多了以后，列表比屏幕还长；Windows 的深色主题下，还是白底浅字。

- **第一页始终很短**：最多 5 个模型，然后是各个来源，最后是 Thinking。模型不到 9 个时直接全部列出。
- **位置稳定**：选过的模型留在原来的位置，来源的顺序也不随选择变化。只有选了不在第一页的模型，它才排到最前面。
- **Antigravity 的档位**：`claude-opus-5-5-low`、`-medium`、`-high` 是同一个模型，合并成一行，档位在 Thinking 里选。只对自带 agent 的连接这样做，其他来源的模型名原样显示。
- **代码**：列什么在 `modelMenu.ts`，怎么画在 `modelPicker.ts`。

## 从用户角度挑刺

| 场景 | 问题 | 处理 |
|---|---|---|
| 想一直用 agy | 每次新建都要重选 | 可设为默认 |
| 设置里找不到 agy | 没有解释 | 列出，并说明其余用什么 |
| ChatGPT 套餐想换默认模型 | 没有入口 | 默认直接选到模型 |
| 选了 agy，引擎还没读到这个连接 | 界面显示 agy，消息发给了另一家 | 对话和模型一起创建；启动中的引擎也会等它起来后重载 |
| 每天第一条消息之前 | 模型菜单是灰的，agy 完全用不了 | 可以选 |
| Server 模型选 medium | 实际得到 high | 只列能区分的档位 |
| Thinking: off | 模型其实在思考 | 改名 default |
| 改 Thinking | 同项目的其他对话被中断 | 即时生效，不重启 |
| 断开 agy | 默认指向不存在的连接，选好的模型发不出去 | 回到其余地方用的模型 |
| 先连 agy，再连 ChatGPT | 新对话悄悄换成 ChatGPT | 继续用 agy |
| 首条消息之前想多思考 | 档位是灰的 | 可以选，引擎启动后保存 |
| 刚加的服务商，其他对话还在跑 | 报未配置，像是没保存成功 | 说明要等正在运行的对话结束 |
| 退出 Server | 默认悄悄换了 | 页面说明换成了什么 |

## 已知限制

- 没有项目、也没有引擎时，只知道 Server 的默认模型，列不出其他模型，也不显示 Thinking。发出第一条消息后恢复。
- 只连了 Antigravity 时，手机对话没有模型可用，设置页会提示。
