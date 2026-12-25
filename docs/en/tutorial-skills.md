---
description: Write the steps for a task in SKILL.md so an agent does it the same way every time.
---

# Skills

<span class="legacy-anchor" id="tutorial-skills-system"></span>
<span class="legacy-anchor" id="table-of-contents"></span>
<span class="legacy-anchor" id="overview"></span>
<span class="legacy-anchor" id="why-skills"></span>
<span class="legacy-anchor" id="core-concepts"></span>
<span class="legacy-anchor" id="what-is-a-skill"></span>
<span class="legacy-anchor" id="skill-md-format"></span>
<span class="legacy-anchor" id="skill-name-rules"></span>
<span class="legacy-anchor" id="progressive-disclosure-flow"></span>
<span class="legacy-anchor" id="creating-a-skill"></span>
<span class="legacy-anchor" id="step-1-create-directory-structure"></span>
<span class="legacy-anchor" id="step-2-write-skill-md"></span>
<span class="legacy-anchor" id="agent-integration"></span>
<span class="legacy-anchor" id="basic-usage"></span>
<span class="legacy-anchor" id="full-configuration-with-skillconfig"></span>
<span class="legacy-anchor" id="disabling-skills"></span>
<span class="legacy-anchor" id="multi-source-priority"></span>
<span class="legacy-anchor" id="architecture"></span>
<span class="legacy-anchor" id="lifecycle-ordering"></span>
<span class="legacy-anchor" id="key-classes"></span>
<span class="legacy-anchor" id="best-practices"></span>
<span class="legacy-anchor" id="skill-design"></span>
<span class="legacy-anchor" id="directory-organization"></span>
<span class="legacy-anchor" id="security-considerations"></span>
<span class="legacy-anchor" id="api-reference"></span>
<span class="legacy-anchor" id="skillconfig-builder"></span>
<span class="legacy-anchor" id="skillconfig-of"></span>
<span class="legacy-anchor" id="agentbuilder-skills"></span>
<span class="legacy-anchor" id="检查加载结果"></span>

A skill is a set of instructions for an agent. Put the steps, rules and scripts for one kind of task in a folder, and the agent reads and follows them when that task comes up.

Tools decide what an agent **can** do. Skills tell it **how** to do it.

<span class="legacy-anchor" id="准备目录"></span>

## Write a skill {#create}

```text
.core-ai/skills/
  weekly-report/
    SKILL.md
    scripts/collect.py
```

`SKILL.md` starts with a name and description, followed by the steps:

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

Until it uses a skill, the agent sees only the `description`. So say **when to use it**, not just what it does.

## Use a skill {#use}

| You use | Where it goes |
| --- | --- |
| CLI and desktop, all projects | `~/.core-ai/skills/` |
| CLI and desktop, one project | `<project>/.core-ai/skills/` |
| Server | Upload it in **Registry → Skills**, then select it on the agent |
| Java framework | Load it with `SkillRegistry`, shown below |

When you are signed in to Server, you can download your team's skills:

```sh
core-ai-cli skill search report
core-ai-cli skill pull <namespace>/<name>
```

<span class="legacy-anchor" id="接入-registry"></span>

## Load skills in Java {#java}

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

The last argument is the priority, and **lower numbers win**. If both places have a skill with the same name, this example uses the one in the project.

Check that the skills loaded:

```java
registry.listAll().forEach(skill ->
    System.out.println(skill.getName() + ": " + skill.getDescription()));
```

If a changed file has no effect, call `registry.invalidateCache()`.

## Write good skills {#tips}

- Cover one kind of task per skill
- Make steps specific and checkable. "Run `npm test` and continue only if everything passes" beats "check the quality"
- Put long reference material in separate files, and say when to read them
- Run the scripts yourself first

::: warning Before using someone else's skill
Scripts in a skill run on your computer. Read `SKILL.md` and the scripts before you install it.
:::

## Next steps {#next}

- [Skills you can install](/en/skills)
- [Tools](tutorial-tool-calling.md)
