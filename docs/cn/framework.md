# Java 框架上手

`core-ai` 是 Java Agent 框架，公共类型在 `core-ai-api`。Server 与 CLI 都使用这两个模块。先通过离线 Agent 理解运行和状态，再接模型、工具与 Streaming。

## 环境与依赖

源码需要 **Java 25**，使用 **Gradle Wrapper 9.3.0**。框架为 `1.4.0-SNAPSHOT`，公共 API 为 `1.3.0-SNAPSHOT`；这里不假设 SNAPSHOT 已发布。仓库内已有模块可使用：

```kotlin
dependencies {
    implementation(project(":core-ai"))
    implementation(project(":core-ai-api"))
}
```

新增模块需注册到 `settings.gradle.kts` 并遵循构建约定。独立应用使用团队确认的 Maven 制品或 composite build。

## 离线 Agent

本次 Mac 已用测试支持类 `MockLLMProvider` 执行 Agent，不访问模型服务。关键调用为：

```java
var agent = Agent.builder()
    .name("manual-demo")
    .llmProvider(provider)
    .model("mock-model")
    .compression(false)
    .maxTurn(3)
    .build();
String result = agent.run("测试", context);
```

`provider` 和 `context` 由完整样例创建。`run` 返回字符串；当前 API 不使用旧教程的 `Agent.execute` / `AgentOutput`。

本次在 Mac 上的运行结果：

```text
结果: 离线演示成功
状态: COMPLETED
调用次数: 1
模拟 token 数: 15
```

模拟 Usage 不是计费记录。

## 实际模型与工具

通用兼容端点 provider 为 `LiteLLMProvider(LLMProviderConfig, url, token)`。base、key 和模型由自己的测试环境提供。函数工具使用 `ai.core.api.tool.function` 注解，通过 `Functions.from(...)` 传入 `.toolCalls(...)`。

Streaming 使用 builder `.streaming(true)`、`.streamingCallback(...)`，回调为 `onChunk(String)` 与无参数 `onComplete()`。API 已做类型核对，真实模型和 Streaming 请求未执行。

[函数工具与 MCP](tutorial-tool-calling.md) · [记忆](tutorial-memory.md) · [RAG](tutorial-rag.md) · [Flow](tutorial-flow.md)
