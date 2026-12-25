---
description: 让 Agent 跨会话记住用户的偏好，并按用户隔离。
---

# 记忆

<span class="legacy-anchor" id="记忆与用户上下文"></span>
<span class="legacy-anchor" id="教程-记忆系统"></span>
<span class="legacy-anchor" id="目录"></span>
<span class="legacy-anchor" id="概述"></span>
<span class="legacy-anchor" id="记忆系统"></span>
<span class="legacy-anchor" id="架构"></span>
<span class="legacy-anchor" id="核心概念"></span>
<span class="legacy-anchor" id="记忆属性"></span>
<span class="legacy-anchor" id="设置记忆"></span>
<span class="legacy-anchor" id="记忆提取"></span>
<span class="legacy-anchor" id="记忆召回"></span>
<span class="legacy-anchor" id="记忆检索原理"></span>
<span class="legacy-anchor" id="userid-传递机制"></span>
<span class="legacy-anchor" id="存储接口"></span>
<span class="legacy-anchor" id="自定义存储实现"></span>
<span class="legacy-anchor" id="与-agent-集成"></span>
<span class="legacy-anchor" id="executioncontext"></span>
<span class="legacy-anchor" id="使用-unifiedmemory-配置"></span>
<span class="legacy-anchor" id="完整示例"></span>
<span class="legacy-anchor" id="最佳实践"></span>
<span class="legacy-anchor" id="_1-正确使用-executioncontext"></span>
<span class="legacy-anchor" id="_2-生产环境存储设置"></span>
<span class="legacy-anchor" id="_3-提取时机"></span>
<span class="legacy-anchor" id="_4-服务层封装"></span>
<span class="legacy-anchor" id="总结"></span>
<span class="legacy-anchor" id="验证步骤"></span>

记忆让 Agent 在新的会话里也知道用户以前说过的事，例如"喜欢简短的回答"。

它和对话记录不同：对话记录属于某一次会话，记忆属于用户。对话太长的问题，用[上下文压缩](tutorial-compression.md)解决。

<span class="legacy-anchor" id="配置-memory"></span>

## 开启记忆 {#setup}

```java
var store = new InMemoryStore();
var memory = Memory.builder()
    .llmProvider(provider)
    .memoryStore(store)
    .build();

var agent = Agent.builder()
    .name("memory-agent")
    .llmProvider(provider)
    .model(model)
    .unifiedMemory(memory, MemoryConfig.builder()
        .autoRecall(true)
        .maxRecallRecords(5)
        .build())
    .build();
```

这些类都在 `ai.core.memory` 包里。`autoRecall` 打开后，每次运行前会自动查找相关的记忆。`maxRecallRecords` 可以设为 1 到 20，默认是 5。

`InMemoryStore` 把数据放在内存里，重启就没有了，只适合开发和测试。

<span class="legacy-anchor" id="用户隔离与运行"></span>

## 保存和查找 {#save}

```java
store.save("alice", MemoryRecord.builder().content("Prefers short answers").build());

store.findAll("alice").size();                        // 1
store.findAll("bob").size();                          // 0，不同用户互不可见
store.searchByKeyword("alice", "short", 5).size();    // 1
```

运行 Agent 时传入同一个 `userId`，它才能找到这个用户的记忆：

```java
var context = ExecutionContext.builder()
    .userId("alice")
    .sessionId("session-1")
    .build();
agent.run("Explain what a vector is", context);
```

## 持久保存 {#persist}

实现 `MemoryStore` 接口，把数据写进你的数据库。所有方法的第一个参数都是 `userId`，每次查询都要带上这个条件。

`searchByVector` 需要保存向量。暂时用不到语义搜索时，可以先实现 `searchByKeyword`。

## 上线前检查 {#checklist}

- `userId` 来自登录信息，不是请求参数
- 用两个账号测试，确认看不到对方的记忆
- 用户能查看和删除关于自己的记忆
- 不保存密码、证件号这类敏感内容

## 接下来 {#next}

- [上下文压缩](tutorial-compression.md)
- [MemoryStore 源码](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/memory/MemoryStore.java)
