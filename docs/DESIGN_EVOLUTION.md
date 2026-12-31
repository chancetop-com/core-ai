# core-ai 架构与特性演进精选账本 (Curated Design Evolution Ledger)

> **文档定位**：本文件是 `core-ai` 现行架构与新功能特性演进的**精选里程碑账本**，仅保留对当前系统有持续指导与溯源价值的核心架构决策与特性落地记录。
> 局部微调修复、纯排版改动及已被替代的早期细节通过 `git log` 与结构化 Commit Message 溯源，不在文档内冗余堆积。

---

## 核心第一性原理与架构基线（当前有效）

1. **清晰的模块分层边界**：`core-ai-api`（最小依赖公共契约）→ `core-ai`（核心框架，保持轻量、避免引入膨胀 GraalVM native-image 的重依赖如 AWT/ImageIO）→ `core-ai-cli` / `core-ai-desktop` / `core-ai-server` / `core-ai-frontend` / `sdk`。
2. **优先复用现成通用通道**：接入外部/本地能力时，先盘点既有通用协议、配置项与能力侧独立服务，只有在列出必须改代码的硬约束后才在 `core-ai` 侧引入新机制。
3. **严格遵守 `core-ng` 框架约束**：Entity/View 严禁 `Object` 与基本类型；`@DBEnumValue` 与 `@Property` 互斥（必须分建镜像枚举）；`ServerModule` 绑定顺序严格先依赖后调用方；Flyway SQL 迁移只增不改。
4. **先调研对齐、再验证落地**：新功能特性开发必须走完 [`AGENTS.md`](../AGENTS.md) 规定的课题前置流程（双查台账 → 外部调研 → 第一性原理推演 → 等深度正交方案对比 → 拍板/实验验证 → 编码），严禁未经对齐直接堆代码或美化差实验结果。
5. **质量门禁 + 真实平台 E2E 闭环**：静态检查（Checkstyle / PMD / SpotBugs / `tsc`）与单元测试是底线；所有特性改动必须跑通真实平台路径的 E2E 验证（客户端本地实测，服务端上 dev 实测，严禁 stub 掉被测平台再自证）。

---

## 演进记录

### EVO-001（2026-12-31）：引入新功能特性开发的课题工作流与变更溯源规范
- **Why / Root Cause**：新功能特性开发若跳过外部调研、第一性原理推演与候选方案权衡直接编码，容易陷入局部补丁、重复造轮子或返工；同时架构决策理由与用户长期纠偏缺乏统一的仓库级台账沉淀。
- **Goal**：参考 `ai-world` 的课题工作流，为 `core-ai` 建立强制生效的新功能特性研发前置流程（双查台账 → 外部调研 → 第一性原理对齐 → 具区分度且同等深度的正交方案对比 → 拍板与诚实实验验证 → 实质反馈落盘）与提交前溯源闭环（质量门禁 + 真实 E2E + `EVO-XXX` 登记 + 结构化 Commit Message），同时不影响现有 VitePress 文档站点构建。
- **Solution & Trade-offs**：
  - 在仓库根目录 [`AGENTS.md`](../AGENTS.md) 新增两节强制规范，使所有 AI Agent 会话默认生效；
  - 新建 [`docs/DESIGN_EVOLUTION.md`](DESIGN_EVOLUTION.md) 与 [`docs/USER_FEEDBACK.md`](USER_FEEDBACK.md) 作为 Git 跟踪的演进与反馈台账，并在 [`docs/.vitepress/config.mts`](.vitepress/config.mts) 通过 `srcExclude` 将两份内部研发台账排除出公开 GitHub Pages 构建，避免外链校验冲突或暴露内部过程记录；
  - 同步在 `.core-ai/knowledge/` 中补齐课题研究工作流与反馈信噪比过滤知识条目并索引至 `MEMORY.md`。
- **Files**：`AGENTS.md`、`docs/DESIGN_EVOLUTION.md`、`docs/USER_FEEDBACK.md`、`docs/.vitepress/config.mts`
