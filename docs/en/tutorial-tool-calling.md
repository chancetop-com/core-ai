---
description: Turn Java methods into agent tools, control risky actions, and connect MCP servers.
---

# Tools

<span class="legacy-anchor" id="function-tools-and-mcp"></span>
<span class="legacy-anchor" id="tutorial-tool-calling"></span>
<span class="legacy-anchor" id="table-of-contents"></span>
<span class="legacy-anchor" id="tool-calling-overview"></span>
<span class="legacy-anchor" id="what-is-tool-calling"></span>
<span class="legacy-anchor" id="tool-execution-mechanism"></span>
<span class="legacy-anchor" id="core-ai-tool-architecture"></span>
<span class="legacy-anchor" id="creating-custom-tools"></span>
<span class="legacy-anchor" id="_1-basic-tool-implementation"></span>
<span class="legacy-anchor" id="_2-complex-tool-implementation"></span>
<span class="legacy-anchor" id="_3-async-tools"></span>
<span class="legacy-anchor" id="json-schema-definition"></span>
<span class="legacy-anchor" id="json-schema-auto-generation-principles"></span>
<span class="legacy-anchor" id="_1-auto-schema-generation"></span>
<span class="legacy-anchor" id="_2-complex-schema-definition"></span>
<span class="legacy-anchor" id="mcp-protocol-integration"></span>
<span class="legacy-anchor" id="_1-mcp-server"></span>
<span class="legacy-anchor" id="_2-mcp-client"></span>
<span class="legacy-anchor" id="_3-mcp-tool-adapter"></span>
<span class="legacy-anchor" id="built-in-tools"></span>
<span class="legacy-anchor" id="_1-using-built-in-tools"></span>
<span class="legacy-anchor" id="_2-extending-built-in-tools"></span>
<span class="legacy-anchor" id="tool-composition-and-orchestration"></span>
<span class="legacy-anchor" id="_1-tool-chains"></span>
<span class="legacy-anchor" id="_2-conditional-tool-execution"></span>
<span class="legacy-anchor" id="_3-parallel-tool-execution"></span>
<span class="legacy-anchor" id="real-world-examples"></span>
<span class="legacy-anchor" id="example-1-data-analysis-assistant"></span>
<span class="legacy-anchor" id="example-2-devops-automation-assistant"></span>
<span class="legacy-anchor" id="example-3-api-integration-assistant"></span>
<span class="legacy-anchor" id="error-handling-and-retries"></span>
<span class="legacy-anchor" id="_1-tool-error-handling"></span>
<span class="legacy-anchor" id="_2-tool-fallback-strategy"></span>
<span class="legacy-anchor" id="tool-monitoring"></span>
<span class="legacy-anchor" id="_1-performance-monitoring"></span>
<span class="legacy-anchor" id="best-practices"></span>
<span class="legacy-anchor" id="summary"></span>
<span class="legacy-anchor" id="调试顺序"></span>

Tools let an agent do more than answer: look up an order, send an email, read a file. Annotate a Java method and it becomes a tool.

<span class="legacy-anchor" id="定义-java-函数工具"></span>

## Define a tool {#define}

```java
public static class OrderTools {
    @CoreAiMethod(name = "find_order", description = "Find an order by its number. Returns status and delivery date.")
    public String findOrder(
        @CoreAiParameter(name = "order_id", description = "Order number, for example A-1042") String orderId) {
        return "A-1042: shipped, arrives on Friday";
    }
}
```

The annotations are in the `ai.core.api.tool.function` package of `core-ai-api`. Add it next to `core-ai`, or the code does not compile:

```kotlin
dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
    implementation("com.chancetop:core-ai-api:1.4.0-SNAPSHOT")
}
```

The model sees only the names and descriptions and uses them to decide whether and how to call the tool, so be clear about:

- when to use the tool
- the format of each parameter, ideally with an example
- what it returns

Parameters are required by default. For an optional one, add `required = false`.

<span class="legacy-anchor" id="绑定到-agent"></span>

## Give it to an agent {#bind}

```java
var agent = Agent.builder()
    .name("order-agent")
    .llmProvider(provider)
    .model(model)
    .toolCalls(Functions.from(new OrderTools()))
    .build();
String answer = agent.run("Where is order A-1042?", ExecutionContext.empty());
```

`Functions` is in `ai.core.tool.function`. To expose only some of the methods, name them:

```java
Functions.from(new OrderTools(), "findOrder")
```

The agent calls the tool first, then answers from what it returned.

<span class="legacy-anchor" id="schema-与权限"></span>

## Control risky actions {#safety}

Add `needAuth = true` to tools that change data, spend money or send something outside your system:

```java
@CoreAiMethod(name = "refund_order", description = "Refund an order in full.", needAuth = true)
```

Without approval, the tool does not run and the agent's status becomes `WAITING_FOR_USER_INPUT`. Your application asks the user. If they agree, approve and run again:

```java
String question = agent.run("Refund order A-1042", context);
if (agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_INPUT && userApproved(question)) {
    agent.setAuthenticated(true);
    agent.run("Approved, go ahead", context);
    agent.setAuthenticated(false);
}
```

Approval covers every tool on this agent, so turn it off afterwards. Replying "yes" in the conversation does not approve anything by itself.

Protect the method itself too, and don't rely on the model to do it:

- check that the current user has permission
- validate the arguments, for example with a maximum amount
- make sure repeating the same request doesn't apply it twice

When something goes wrong, return a clear sentence such as "Order A-1042 was not found". The model can then try something else or tell the user.

<span class="legacy-anchor" id="mcp-的两个入口"></span>

## Use MCP servers {#mcp}

| You use | How to add one |
| --- | --- |
| Java framework | Initialize the MCP client first, then use `.mcpServers(List.of("server-name"))` on the builder |
| CLI | Add it to [`.core-ai/MCP.json`](cli.md#project-files) in the project |
| Desktop | **Settings → MCP & Tools** |
| Server | **Registry → Tools → MCP Servers** |

## When the agent doesn't call a tool {#troubleshooting}

1. Call the method directly in Java to make sure it works.
2. Check whether the description is too vague. "Find an order's status by its number" beats "Handle orders".
3. Check whether there are too many tools, or several that look alike. Try with just one.
4. Make sure the model supports tool calls.

## Next steps {#next}

- [Skills](tutorial-skills.md): write down the steps for using several tools together
- [RAG](tutorial-rag.md): let the agent search documents
- [Built-in tool source](https://github.com/chancetop-com/core-ai/tree/master/core-ai/src/main/java/ai/core/tool)
