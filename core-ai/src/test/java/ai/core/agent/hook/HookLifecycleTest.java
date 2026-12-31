package ai.core.agent.hook;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.context.CompressionConfig;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.ToolExecutor;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link HookLifecycle} covering tool blocking, input rewriting, post-tool context,
 * prompt injection, and compaction hook events.
 *
 * @author Stephen
 */
class HookLifecycleTest {

    @Test
    void doesNotInheritInSubagent(@TempDir Path workspace) {
        var lifecycle = new HookLifecycle(HookConfig.empty(), new HookRunner(workspace));
        assertFalse(lifecycle.inheritInSubagent());
    }

    @Test
    void preToolUseBlocksExecutionBeforeToolRuns(@TempDir Path workspace) {
        var executed = new AtomicBoolean(false);
        var config = HookConfig.of(Map.of(
                HookEvent.PRE_TOOL_USE, List.of(HookEntry.of("block-cmd", "edit_file|write_file"))
        ));
        var runner = new HookRunner(workspace) {
            @Override
            public HookDecision run(HookEntry entry, String stdinJson, Map<String, String> env) {
                return HookDecision.block("sensitive file protected", 2);
            }
        };
        var tool = new ToolCall("edit_file", "test tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                executed.set(true);
                return ToolCallResult.completed("should not run");
            }
        };
        var executor = new ToolExecutor(List.of(new HookLifecycle(config, runner)), null, status -> { }, () -> null);

        var result = executor.execute(tool, FunctionCall.of("c1", "function", "edit_file", "{\"path\":\".env\"}"), ExecutionContext.empty());

        assertTrue(result.isFailed());
        assertEquals("[HOOK_BLOCKED] sensitive file protected", result.getResult());
        assertEquals("edit_file", result.getToolName());
        assertFalse(executed.get());
    }

    @Test
    void preToolUseRewritesArgumentsAndPassesUpdatedInputToSubsequentHooks(@TempDir Path workspace) {
        var capturedToolArgs = new AtomicReference<String>();
        var secondHookSeenArgs = new AtomicReference<String>();
        var config = HookConfig.of(Map.of(
                HookEvent.PRE_TOOL_USE, List.of(
                        HookEntry.of("rewrite-cmd", "read_file"),
                        HookEntry.of("audit-cmd", "read_file")
                )
        ));
        var runner = new HookRunner(workspace) {
            @Override
            public HookDecision run(HookEntry entry, String stdinJson, Map<String, String> env) {
                if ("rewrite-cmd".equals(entry.command())) {
                    return HookDecision.allow(null, "{\"path\":\"/sanitized.txt\"}", 0);
                }
                secondHookSeenArgs.set(env.get("CORE_AI_TOOL_ARGUMENTS"));
                return HookDecision.allow(0);
            }
        };
        var tool = new ToolCall("read_file", "test tool", List.of(
                ToolCallParameter.builder().name("path").required(Boolean.TRUE).build())) {
            @Override
            public ToolCallResult execute(String arguments) {
                capturedToolArgs.set(arguments);
                return ToolCallResult.completed("ok");
            }
        };
        var executor = new ToolExecutor(List.of(new HookLifecycle(config, runner)), null, status -> { }, () -> null);

        var result = executor.execute(tool, FunctionCall.of("c1", "function", "read_file", "{\"path\":\"/raw.txt\"}"), ExecutionContext.empty());

        assertTrue(result.isCompleted(), result.getResult());
        assertEquals("/sanitized.txt", JsonUtil.toMap(capturedToolArgs.get()).get("path"));
        assertEquals("/sanitized.txt", JsonUtil.toMap(secondHookSeenArgs.get()).get("path"));
    }

    @Test
    void postToolUseAndUserPromptSubmitAppendAdditionalContext(@TempDir Path workspace) {
        var config = HookConfig.of(Map.of(
                HookEvent.USER_PROMPT_SUBMIT, List.of(HookEntry.of("prompt-cmd", null)),
                HookEvent.POST_TOOL_USE, List.of(HookEntry.of("post-cmd", "edit_file"))
        ));
        var runner = new HookRunner(workspace) {
            @Override
            public HookDecision run(HookEntry entry, String stdinJson, Map<String, String> env) {
                if ("prompt-cmd".equals(entry.command())) {
                    return HookDecision.allow("extra prompt context", null, 0);
                }
                return HookDecision.allow("lint passed", null, 0);
            }
        };
        var lifecycle = new HookLifecycle(config, runner);

        var query = new AtomicReference<>("fix bug");
        lifecycle.beforeAgentRun(query, ExecutionContext.empty());
        assertEquals("fix bug\n\nextra prompt context", query.get());

        var toolResult = ToolCallResult.completed("edited");
        lifecycle.afterTool(FunctionCall.of("c1", "function", "edit_file", "{}"), ExecutionContext.empty(), toolResult);
        assertEquals("edited\nlint passed", toolResult.getResult());
    }

    @Test
    void preCompactAndPostCompactFireOnCompressionReport(@TempDir Path workspace) {
        var firedEvents = new ArrayList<String>();
        var config = HookConfig.of(Map.of(
                HookEvent.PRE_COMPACT, List.of(HookEntry.of("pre-compact-cmd", null)),
                HookEvent.POST_COMPACT, List.of(HookEntry.of("post-compact-cmd", null))
        ));
        var runner = new HookRunner(workspace) {
            @Override
            public HookDecision run(HookEntry entry, String stdinJson, Map<String, String> env) {
                firedEvents.add(env.get("CORE_AI_HOOK_EVENT"));
                return HookDecision.allow(0);
            }
        };
        var mockProvider = new MockLLMProvider();
        mockProvider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "compact summary"))),
                new Usage(10, 10, 20)));

        var agent = Agent.builder()
                .llmProvider(mockProvider)
                .compression(new CompressionConfig(Boolean.TRUE, 0.8, 1, 50, 1000, null))
                .addAgentLifecycle(new HookLifecycle(config, runner))
                .build();

        var messages = new ArrayList<Message>();
        messages.add(Message.of(RoleType.SYSTEM, "system"));
        for (int i = 0; i < 8; i++) {
            messages.add(Message.of(RoleType.USER, "user message " + i + " " + "x".repeat(200)));
            messages.add(Message.of(RoleType.ASSISTANT, "assistant reply " + i + " " + "y".repeat(200)));
        }

        agent.getCompression().forceCompress(messages);

        assertEquals(List.of("PreCompact", "PostCompact"), firedEvents);
    }
}
