---
description: Let an agent remember user preferences across sessions and keep each user's data separate.
---

# Memory

<span class="legacy-anchor" id="memory-and-user-context"></span>
<span class="legacy-anchor" id="tutorial-memory-systems"></span>
<span class="legacy-anchor" id="table-of-contents"></span>
<span class="legacy-anchor" id="overview"></span>
<span class="legacy-anchor" id="memory-system"></span>
<span class="legacy-anchor" id="architecture"></span>
<span class="legacy-anchor" id="core-concepts"></span>
<span class="legacy-anchor" id="memory-attributes"></span>
<span class="legacy-anchor" id="setting-up-memory"></span>
<span class="legacy-anchor" id="memory-extraction"></span>
<span class="legacy-anchor" id="memory-retrieval-principles"></span>
<span class="legacy-anchor" id="langmem-pattern"></span>
<span class="legacy-anchor" id="memory-recall"></span>
<span class="legacy-anchor" id="userid-passing-mechanism"></span>
<span class="legacy-anchor" id="storage-interfaces"></span>
<span class="legacy-anchor" id="custom-storage-implementation"></span>
<span class="legacy-anchor" id="agent-integration"></span>
<span class="legacy-anchor" id="executioncontext"></span>
<span class="legacy-anchor" id="using-unifiedmemory-configuration"></span>
<span class="legacy-anchor" id="complete-example"></span>
<span class="legacy-anchor" id="best-practices"></span>
<span class="legacy-anchor" id="_1-proper-use-of-executioncontext"></span>
<span class="legacy-anchor" id="_2-production-storage-setup"></span>
<span class="legacy-anchor" id="_3-extraction-timing"></span>
<span class="legacy-anchor" id="_4-service-layer-encapsulation"></span>
<span class="legacy-anchor" id="summary"></span>
<span class="legacy-anchor" id="验证步骤"></span>

Memory lets an agent know, in a new session, something the user said before, such as "I prefer short answers".

It is different from conversation history. History belongs to one session, while memory belongs to a user. If a conversation is getting too long, use [context compression](tutorial-compression.md) instead.

<span class="legacy-anchor" id="配置-memory"></span>

## Turn on memory {#setup}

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

These classes are in `ai.core.memory`. With `autoRecall` on, the agent looks up related memories before each run. `maxRecallRecords` can be 1 to 20 and defaults to 5.

`InMemoryStore` keeps data in memory and loses it on restart, so use it only for development and tests.

<span class="legacy-anchor" id="用户隔离与运行"></span>

## Save and find memories {#save}

```java
store.save("alice", MemoryRecord.builder().content("Prefers short answers").build());

store.findAll("alice").size();                        // 1
store.findAll("bob").size();                          // 0, users can't see each other's data
store.searchByKeyword("alice", "short", 5).size();    // 1
```

Pass the same `userId` when you run the agent, so it finds this user's memories:

```java
var context = ExecutionContext.builder()
    .userId("alice")
    .sessionId("session-1")
    .build();
agent.run("Explain what a vector is", context);
```

## Keep memories permanently {#persist}

Implement the `MemoryStore` interface to write to your own database. The first parameter of every method is `userId`, and every query must filter by it.

`searchByVector` needs stored vectors. If you don't need semantic search yet, start with `searchByKeyword`.

## Before you go live {#checklist}

- `userId` comes from sign-in, not from the request
- You tested with two accounts, and neither sees the other's memories
- Users can view and delete what is stored about them
- Passwords, ID numbers and similar data are never saved

## Next steps {#next}

- [Context compression](tutorial-compression.md)
- [MemoryStore source](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/memory/MemoryStore.java)
