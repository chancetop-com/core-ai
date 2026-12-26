---
description: 把 Java 方法变成 Agent 的工具，控制风险，并接入 MCP 服务。
---

# 工具

<span class="legacy-anchor" id="函数工具与-mcp"></span>
<span class="legacy-anchor" id="教程-工具调用-tool-calling"></span>
<span class="legacy-anchor" id="目录"></span>
<span class="legacy-anchor" id="工具调用概述"></span>
<span class="legacy-anchor" id="什么是工具调用"></span>
<span class="legacy-anchor" id="工具执行机制原理"></span>
<span class="legacy-anchor" id="core-ai-工具架构"></span>
<span class="legacy-anchor" id="创建自定义工具"></span>
<span class="legacy-anchor" id="_1-基础工具实现"></span>
<span class="legacy-anchor" id="_2-复杂工具实现"></span>
<span class="legacy-anchor" id="_3-异步工具"></span>
<span class="legacy-anchor" id="json-schema-定义"></span>
<span class="legacy-anchor" id="json-schema-自动生成原理"></span>
<span class="legacy-anchor" id="_1-自动-schema-生成"></span>
<span class="legacy-anchor" id="_2-复杂-schema-定义"></span>
<span class="legacy-anchor" id="mcp-协议集成"></span>
<span class="legacy-anchor" id="_1-mcp-服务器"></span>
<span class="legacy-anchor" id="_2-mcp-客户端"></span>
<span class="legacy-anchor" id="_3-mcp-工具适配器"></span>
<span class="legacy-anchor" id="内置工具"></span>
<span class="legacy-anchor" id="_1-使用内置工具"></span>
<span class="legacy-anchor" id="_2-扩展内置工具"></span>
<span class="legacy-anchor" id="工具组合和编排"></span>
<span class="legacy-anchor" id="_1-工具链"></span>
<span class="legacy-anchor" id="_2-条件工具执行"></span>
<span class="legacy-anchor" id="_3-并行工具执行"></span>
<span class="legacy-anchor" id="实战案例"></span>
<span class="legacy-anchor" id="案例1-数据分析助手"></span>
<span class="legacy-anchor" id="案例2-自动化运维助手"></span>
<span class="legacy-anchor" id="案例3-api-集成助手"></span>
<span class="legacy-anchor" id="错误处理和重试"></span>
<span class="legacy-anchor" id="_1-工具错误处理"></span>
<span class="legacy-anchor" id="_2-工具回退策略"></span>
<span class="legacy-anchor" id="工具监控"></span>
<span class="legacy-anchor" id="_1-性能监控"></span>
<span class="legacy-anchor" id="最佳实践"></span>
<span class="legacy-anchor" id="总结"></span>
<span class="legacy-anchor" id="调试顺序"></span>

工具让 Agent 做回答问题以外的事：查订单、发邮件、读文件。给一个 Java 方法加上注解，它就能成为工具。

<span class="legacy-anchor" id="定义-java-函数工具"></span>

## 定义工具 {#define}

```java
public static class OrderTools {
    @CoreAiMethod(name = "find_order", description = "Find an order by its number. Returns status and delivery date.")
    public String findOrder(
        @CoreAiParameter(name = "order_id", description = "Order number, for example A-1042") String orderId) {
        return "A-1042: shipped, arrives on Friday";
    }
}
```

注解在 `core-ai-api` 的 `ai.core.api.tool.function` 包里。它要和 `core-ai` 一起加入依赖，否则编译不通过：

```kotlin
dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
    implementation("com.chancetop:core-ai-api:1.4.0-SNAPSHOT")
}
```

模型只能看到名称和说明，据此决定用不用、怎么用，所以要写清楚：

- 什么情况下使用这个工具
- 参数的格式，最好带例子
- 返回什么内容

参数默认必填。可选参数加上 `required = false`。

<span class="legacy-anchor" id="绑定到-agent"></span>

## 交给 Agent {#bind}

```java
var agent = Agent.builder()
    .name("order-agent")
    .llmProvider(provider)
    .model(model)
    .toolCalls(Functions.from(new OrderTools()))
    .build();
String answer = agent.run("Where is order A-1042?", ExecutionContext.empty());
```

`Functions` 在 `ai.core.tool.function` 包里。只想开放其中几个方法时，把方法名列出来：

```java
Functions.from(new OrderTools(), "findOrder")
```

Agent 会先调用工具，再根据返回内容回答。

<span class="legacy-anchor" id="schema-与权限"></span>

## 控制有风险的操作 {#safety}

会修改数据、花钱或者对外发送内容的工具，加上 `needAuth = true`：

```java
@CoreAiMethod(name = "refund_order", description = "Refund an order in full.", needAuth = true)
```

没有得到授权时，工具不会执行，Agent 的状态变为 `WAITING_FOR_USER_INPUT`。你的应用负责询问用户，得到同意后放行，再运行一次：

```java
String question = agent.run("Refund order A-1042", context);
if (agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_INPUT && userApproved(question)) {
    agent.setAuthenticated(true);
    agent.run("Approved, go ahead", context);
    agent.setAuthenticated(false);
}
```

放行对这个 Agent 的所有工具都有效，所以用完要关掉。只在对话里回复"同意"不会放行。

在方法内部也要做好这几件事，不要指望模型替你把关：

- 检查当前用户有没有权限
- 校验参数，例如金额上限
- 同一个请求重复执行时，结果不会叠加

出错时返回一句清楚的说明，例如"没有找到订单 A-1042"，模型就能换一种做法，或者告诉用户。

<span class="legacy-anchor" id="mcp-的两个入口"></span>

## 使用 MCP 服务 {#mcp}

| 你在用 | 怎么添加 |
| --- | --- |
| Java 框架 | 先初始化 MCP 客户端，再在 builder 里用 `.mcpServers(List.of("服务名"))` |
| CLI | 写进项目的 [`.core-ai/MCP.json`](cli.md#project-files) |
| 桌面端 | **Settings → MCP & Tools** |
| Server | **Registry → Tools → MCP Servers** |

## Agent 不调用工具时 {#troubleshooting}

1. 直接在 Java 里调用这个方法，确认它本身没有问题。
2. 看说明是不是太笼统。"处理订单"不如"按订单号查询状态"。
3. 工具是不是太多，或者有几个很相似。先只留一个试试。
4. 确认使用的模型支持工具调用。

## 接下来 {#next}

- [技能](tutorial-skills.md)：把多个工具的使用步骤写成说明
- [RAG](tutorial-rag.md)：让 Agent 搜索文档
- [内置工具源码](https://github.com/chancetop-com/core-ai/tree/master/core-ai/src/main/java/ai/core/tool)
