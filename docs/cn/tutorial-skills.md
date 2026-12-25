---
description: 把做事的步骤写成 SKILL.md，让 Agent 按同样的方法完成任务。
---

# 技能

<span class="legacy-anchor" id="skills-技能包"></span>
<span class="legacy-anchor" id="教程-skills-系统"></span>
<span class="legacy-anchor" id="目录"></span>
<span class="legacy-anchor" id="概述"></span>
<span class="legacy-anchor" id="为什么需要-skills"></span>
<span class="legacy-anchor" id="核心概念"></span>
<span class="legacy-anchor" id="什么是-skill"></span>
<span class="legacy-anchor" id="skill-md-格式"></span>
<span class="legacy-anchor" id="skill-命名规则"></span>
<span class="legacy-anchor" id="渐进式披露流程"></span>
<span class="legacy-anchor" id="创建-skill"></span>
<span class="legacy-anchor" id="步骤-1-创建目录结构"></span>
<span class="legacy-anchor" id="步骤-2-编写-skill-md"></span>
<span class="legacy-anchor" id="与-agent-集成"></span>
<span class="legacy-anchor" id="基础用法"></span>
<span class="legacy-anchor" id="使用-skillconfig-完整配置"></span>
<span class="legacy-anchor" id="禁用-skills"></span>
<span class="legacy-anchor" id="多来源优先级"></span>
<span class="legacy-anchor" id="架构设计"></span>
<span class="legacy-anchor" id="lifecycle-执行顺序"></span>
<span class="legacy-anchor" id="核心类"></span>
<span class="legacy-anchor" id="最佳实践"></span>
<span class="legacy-anchor" id="skill-设计原则"></span>
<span class="legacy-anchor" id="目录组织"></span>
<span class="legacy-anchor" id="安全考虑"></span>
<span class="legacy-anchor" id="api-参考"></span>
<span class="legacy-anchor" id="skillconfig-builder"></span>
<span class="legacy-anchor" id="skillconfig-of"></span>
<span class="legacy-anchor" id="agentbuilder-skills"></span>
<span class="legacy-anchor" id="检查加载结果"></span>

技能是一份写给 Agent 的操作说明。你把一类任务的步骤、规则和脚本放进一个文件夹，Agent 遇到这类任务时会读取并照着做。

工具决定 Agent **能**做什么，技能告诉它**应该怎么**做。

<span class="legacy-anchor" id="准备目录"></span>

## 写一个技能 {#create}

```text
.core-ai/skills/
  weekly-report/
    SKILL.md
    scripts/collect.py
```

`SKILL.md` 开头写名称和说明，后面写步骤：

```markdown
---
name: weekly-report
description: Write the weekly engineering report. Use when asked for a weekly summary or status update.
---

1. Run `scripts/collect.py` to get merged pull requests from the last 7 days.
2. Group them into features, fixes and maintenance.
3. Write at most 10 bullet points. Start each with the user-visible result.
4. Save the report as `reports/<date>.md`.
```

Agent 平时只看到 `description`，据此判断要不要使用这个技能。所以要写明**什么时候用**，而不只是做什么。

## 使用技能 {#use}

| 你在用 | 放在哪里 |
| --- | --- |
| CLI 和桌面端，所有项目 | `~/.core-ai/skills/` |
| CLI 和桌面端，单个项目 | `<项目>/.core-ai/skills/` |
| Server | 在 **Registry → Skills** 上传，再在 Agent 里选择 |
| Java 框架 | 用 `SkillRegistry` 加载，见下文 |

登录 Server 后，可以把团队的技能下载到本地：

```sh
core-ai-cli skill search report
core-ai-cli skill pull <namespace>/<name>
```

<span class="legacy-anchor" id="接入-registry"></span>

## 在 Java 里加载 {#java}

```java
var registry = new SkillRegistry();
registry.addProvider(new FilesystemSkillProvider("project", "./.core-ai/skills", 0));
registry.addProvider(new FilesystemSkillProvider("user", userSkillsPath, 1));

var agent = Agent.builder()
    .name("skill-agent")
    .llmProvider(provider)
    .model(model)
    .skillRegistry(registry)
    .build();
```

最后一个参数是优先级，**数字小的优先**。两个位置有同名技能时，上面的例子会使用项目里的那份。

检查是否加载成功：

```java
registry.listAll().forEach(skill ->
    System.out.println(skill.getName() + ": " + skill.getDescription()));
```

修改文件后没有生效，调用 `registry.invalidateCache()`。

## 写好技能 {#tips}

- 一个技能只做一类任务
- 步骤写具体，可以验证。"检查质量"不如"运行 `npm test`，全部通过才继续"
- 较长的参考资料单独放成文件，在正文里说明什么时候去读
- 脚本先自己跑一遍

::: warning 使用别人的技能之前
技能里的脚本会在你的电脑上运行。安装前先读一遍 `SKILL.md` 和脚本。
:::

## 接下来 {#next}

- [可以直接安装的技能](/skills/)
- [工具](tutorial-tool-calling.md)
