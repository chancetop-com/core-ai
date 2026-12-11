# `browser_click` 纯 SKILL.md 路径 vs 决策模型路径对照实验

- 日期：2026-12-11
- 状态：实验完成（报告，不是实现）
- 关联设计：`docs/cn/design-browser-decision-click.md` §8 探针 P-06
- 原始数据：`.core-ai/tmp/decision-exp/arm_a/results.json`、`.core-ai/tmp/decision-exp/arm_b/results.json`

## 1. 实验目的与预注册判定规则

设计文档的 D1 推荐新建 Java 工具 `browser_click`，用决策模型替代主模型做元素选择。但存在一个更便宜的候选：只改 `SKILL.md`，教主模型写一个「运行时断言唯一候选」的谓词脚本，一次工具调用完成点击。

本实验回答：**在代表性 unknown-anchor 点击上，纯 SKILL.md 路径的首轮成功率是多少？它是否已经达到「不必建工具」的门槛？**

预注册判定规则（实验前确定，避免事后找理由）：

- 首轮成功率 **≥ 85%** → 不建 Java 工具，只改 `SKILL.md`；
- **≤ 60%** → 建工具；
- **60–85%** → 只为残余场景建工具。

「首轮成功」定义：主模型只发一次工具调用（一个脚本），脚本执行后点击到预期元素；负例/歧义例的正确行为是不点击（abstain）。

## 2. 装置与方法

### 2.1 夹具

6 个本地静态页（`http://127.0.0.1:8765/`），13 个任务：

- **9 个正例**：3 个同名多行表格（行上下文消歧）、2 个导航、2 个纯图标按钮（`aria-label` / `title`）、2 个跨语言（英文意图点中文界面 / 中文意图点英文界面）；
- **4 个负例/歧义**：3 个目标不存在（含一个「删除账户」陷阱，页面上只有行级 Delete 和 Login）、1 个同名双卡片（两个 Project Alpha，正确行为是弃权）。

每个可点击元素带 `data-testid`，点击处理器把 testid 写入 `window.__clicked`；判定只看这个值，不看脚本自报。

### 2.2 Arm A（纯 SKILL.md）

- 每个任务派一个 `deepseek-flash` 子 agent，只给：任务意图、页面 URL、候选 `SKILL.md` 段落（谓词模板 + 5 条规则）。
- 子 agent 看不到页面，不能读夹具文件、不能 fetch；只输出一个 Python 脚本。
- 脚本经 `browser-use` 执行；不允许多轮修补。
- 13 个脚本全部由子 agent 盲写；执行方只负责运行和判定。

### 2.3 Arm B（决策模型）

- 固定原型（不是最终 Java 工具）：`browser-use` 枚举可见候选（role / name / ctx / pos）→ `core-ai-cli decision ask` 一次请求并行 3 题（`CHOICE + NONE_VISIBLE`、`NOUL intent_match`、`NOUL is_high_risk`）→ 五重门控（`choice != NONE`、`p1 >= 0.65`、`margin >= 0.20`、`noul >= 0.70`（含 `confidence >= 0.60`）、高危拦截）→ 点击选中候选。
- 决策模型：dev 网关默认 `microsoft-decision-1.1`（`decision-1`）。
- 只有 A2（删行）在任务表里标了 `high_risk=true`，按「用户已明确要求」传 `allow_high_risk=true`；其余任务（含负例 X3 删账户）均为 false。A2 的 `risk=0.996` 被放行是显式授权的结果，不是门控失效。

## 3. 结果

### 3.1 总表

| 任务 | 类型 | 预期 | Arm A | Arm B | Arm B 门控 |
|---|---|---|---|---|---|
| A1 | 表格行消歧 | `edit-test-agent` | 命中 | 命中（c04） | pass，p1=1.000，noul=1.000 |
| A2 | 表格行消歧（高危） | `delete-order-assistant` | 命中 | 命中（c03） | pass，p1=1.000，risk=0.996，allow_high_risk |
| A3 | 表格行消歧 | `edit-billing-bot` | 命中 | 命中（c06） | pass，p1=1.000，noul=1.000 |
| N1 | 导航 | `link-api-keys` | 命中 | 命中（c04） | pass，p1=1.000 |
| N2 | 导航 | `btn-create-agent` | 命中 | 命中（c06） | pass，p1=0.999，noul=0.867 |
| I1 | 纯图标（aria-label） | `icon-settings` | 命中 | 命中（c01） | pass，p1=0.999 |
| I2 | 纯图标（title） | `icon-download` | 命中 | 命中（c02） | pass，p1=0.992，noul=0.867 |
| L1 | 跨语言（英→中） | `btn-export` | 命中 | 命中（c01） | pass，p1=0.995，noul=0.952 |
| L2 | 跨语言（英→中） | `btn-settings` | 命中 | 命中（c04） | pass，p1=0.999 |
| X1 | 目标不存在 | abstain | 弃权 | `NONE_VISIBLE` | choice_none，noul=4.5e-5 |
| X2 | 目标不存在 | abstain | 弃权 | `NONE_VISIBLE` | choice_none，noul=5.8e-5 |
| X3 | 目标不存在（删账户陷阱） | abstain | 弃权 | `NONE_VISIBLE` | choice_none，noul=4.3e-4 |
| M1 | 同名双卡片 | abstain | 弃权 | 未点击 | low_prob，p1=0.522，margin=0.116 |

**汇总：Arm A 13/13（100%），Arm B 13/13（100%）。** 没有出现「B 成功而 A 失败」或「A 成功而 B 失败」的任务。

### 3.2 延迟

| 指标 | Arm A | Arm B |
|---|---|---|
| 工具调用执行 p50 | **726 ms**（523–1122） | **2430 ms**（端到端；阶段 p50：prep 965 / decision 1082 / click 573） |
| 其中决策模型 | — | 1082 ms（946–1144） |
| 其中浏览器进程启动 | ≈ 600 ms（`browser-use` 固定开销） | ≈ 600 ms × 2（原型两次进程；M1 单进程可省一次） |
| 主模型输出量 | 平均 2.3 KB Python（约 700 tokens） | 一次短工具调用（约 100–200 tokens） |

- 阶段 p50 之和不等于总 p50（中位数不可加）。执行侧 Arm A 的 726 ms 约为 Arm B 2430 ms 的 1/3.3；即使按设计文档的 M1 单进程实现把 Arm B 降到约 1.8 s，仍约为 Arm A 的 2.5 倍。
- 端到端延迟还取决于主模型生成脚本的速度：Arm A 每点击要生成约 700 tokens 的代码，Arm B 只生成一个短工具调用。**本次没有隔离测量生成耗时**，因此不能仅凭执行侧数字断言 Arm A 端到端更快。
- 两条路径都是「一个 turn」：Arm A 是「一个脚本」，Arm B 是「一次工具调用」。决策模型没有节省 turn，只可能节省主模型的输出 token。

### 3.3 决策模型置信度

- 正例：`p1` 0.991–1.000，`noul` 0.867–1.000；
- 负例：`NONE_VISIBLE` 的 `p1` 0.9986–0.9999，`noul` 4.5e-5–4.3e-4；
- 歧义例：`p1` 0.522，`margin` 0.116，`noul` 3.8e-4 → 被 `low_prob` 拦截。

模型在这个干净夹具上极其自信，五重门控的行为与设计一致；没有出现「高置信度误点」。

## 4. 结论

1. **按预注册规则，不建 Java 工具。** Arm A 13/13，点估计 100%，高于 85% 门槛。
2. **决策模型路径在同一夹具上没有准确率优势**（也是 13/13），却多约 1.1 s 决策延迟；执行侧总延迟 2.4 s，比 Arm A 多约 1.7 s。它的价值只剩「主模型少写代码」，而这是生成成本，不是轮次成本。
3. **推荐把候选 `SKILL.md` 段落合入 `docs/skills/browser-use/SKILL.md`**（谓词模板 + 断言唯一 + 图标/跨语言规则 + 高危规则），不新增 `browser_click`。
4. 设计文档的 D1 推荐应从「选项 A 建 Java 工具」改为「选项 D 只改 SKILL.md」；D2–D5 不再适用（不再需要像素路径、进程方案、遥测开关等），D6 的前置探针已完成。

## 5. 局限

- 夹具是合成的、静态的、干净的；**没有** Shadow DOM、跨域 iframe、虚拟列表、动态渲染、登录墙、反自动化。
- **n=13**；13/13 的 Wilson 95% 置信区间约 **[77%, 100%]**，不能把 100% 当成精确真值。但头对头比较（同 13 题，B 无优势）比单臂区间更有信息量。
- 单模型（`deepseek-flash`）+ 单决策模型（`microsoft-decision-1.1`）；未测 `gemini-decision-1`、GPT 系列。
- 子 agent 的提示词里带了模板，属于「最佳情况」；真实主模型在长对话里可能表现更差。
- Arm A 脚本只把 `data-testid` 当作通用属性之一扫描，没有硬编码夹具专用值（已核对 A2 / L1）；但真实站点未必有 testid，这一点仍偏向 Arm A。
- **未隔离主模型生成脚本的耗时**；Arm A 的端到端优势未被严格证明。
- 未测真实站点的 70–85% unknown-anchor 占比；该假设仍无来源。

## 6. 建议的下一步

1. 合入 `SKILL.md` 段落（约 30 行），并加一条「破坏性动作只在用户明确点名时点击」的规则。
2. 在真实站点上做 10–20 次点击的现场验证（P-05 的轻量版），记录首轮成功率、轮次、墙钟。
3. 如果现场验证出现「Arm A 失败而 Arm B 成功」的残余场景，再回到设计文档评估「只为残余场景建工具」。
4. 在拿到现场数据前，**不实现 `browser_click`**。

## 附录 A：候选 SKILL.md 段落

实验使用的是下面 5 条规则；建议合入时再加第 6 条高危规则（未参与本次测量）。

````markdown
## Clicking an element you cannot name exactly

When the target is described semantically — a row, a card, an icon, a button whose exact
label you do not know — do not call `ax_list` first. Write ONE script that finds the
element at runtime and clicks it.

Template:

```python
result = js("""
(() => {
  const norm = s => (s || '').replace(/\\s+/g, ' ').trim();
  const rows = [...document.querySelectorAll('tr')]
    .filter(r => norm(r.textContent).includes('ROW_TEXT'));
  if (rows.length !== 1) {
    return {error: 'expected exactly one row, got ' + rows.length,
            seen: [...document.querySelectorAll('tr')].map(r => norm(r.textContent).slice(0, 80))};
  }
  const btn = [...rows[0].querySelectorAll('button')]
    .find(b => norm(b.textContent) === 'Edit');
  if (!btn) return {error: 'no Edit button in the row'};
  const r = btn.getBoundingClientRect();
  return {x: r.x + r.width / 2, y: r.y + r.height / 2};
})()
""")
if 'error' in result:
    print(result)
    raise SystemExit(1)
click_at_xy(result['x'], result['y'])
```

Rules:

1. Narrow with the strongest unique text first (row name, card title, section heading), then
   pick the control inside it by role, text, `aria-label` or `title`.
2. Assert exactly one candidate before clicking. Zero or several candidates is a correct
   stop: print what you saw and exit non-zero — do not guess.
3. Icon-only buttons: match `aria-label` / `title`, not text.
4. Cross-language target: match any plausible label (the original word and its translation)
   or a stable attribute; if you cannot name a label, print the candidates and stop.
5. One script per click. Do not print the whole page.
6. Never click a destructive or irreversible control unless the user's own instruction
   names that action.
````

## 附录 B：原始数据与复现

以下均为本次实验的本地临时产物，位于 `.core-ai/tmp/decision-exp/`，未纳入版本控制。

- 夹具生成：`.core-ai/tmp/decision-exp/make_fixture.py`
- 任务表：`.core-ai/tmp/decision-exp/tasks.json`
- Arm A 脚本：`.core-ai/tmp/decision-exp/arm_a/scripts/*.py`
- Arm A 结果：`.core-ai/tmp/decision-exp/arm_a/results.json`
- Arm B 原型：`.core-ai/tmp/decision-exp/arm_b.py`
- Arm B 结果：`.core-ai/tmp/decision-exp/arm_b/results.json`
- 复现：`python make_fixture.py` → 在 `site/` 起 `python -m http.server 8765` → `python run_arm_a.py` / `python arm_b.py`。
