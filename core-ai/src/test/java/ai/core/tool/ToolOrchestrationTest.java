package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.mcp.client.McpClientManager;
import ai.core.tool.mcp.McpToolCall;
import ai.core.tool.tools.HashReadFileTool;
import ai.core.tool.tools.WebFetchTool;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies semantic read-only concurrency batching, failure isolation, and per-MCP-server concurrency caps.
 *
 * @author Stephen
 */
class ToolOrchestrationTest {
    private static ToolExecutor executor() {
        return new ToolExecutor(List.of(), null, status -> { }, () -> null);
    }

    private static FunctionCall call(String id, String name, String args) {
        return FunctionCall.of(id, "function", name, args);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out waiting for concurrent execution");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static StubTool latchTool(String name, String group, CountDownLatch arrived, String output) {
        return new StubTool(name, group, args -> {
            arrived.countDown();
            awaitQuietly(arrived);
            return ToolCallResult.completed(output);
        });
    }

    @Test
    void batchesReadOnlyToolsAcrossCategoriesAndSplitsAtExclusiveBarriers() {
        var arrived = new CountDownLatch(5);
        var mcpManager = mock(McpClientManager.class);
        when(mcpManager.safeCallTool(eq("docs"), eq("mcp_get_doc"), anyString())).thenAnswer(inv -> {
            arrived.countDown();
            awaitQuietly(arrived);
            return ToolCallResult.completed("mcp-doc-ok");
        });
        var mcpReadOnly = McpToolCall.builder()
                .name("mcp_get_doc").description("read doc")
                .mcpClientManager(mcpManager).serverName("docs").readOnlyHint(Boolean.TRUE).build();
        var tools = Map.<String, ToolCall>of(
                "read_file", latchTool("read_file", ToolCall.ConcurrencyGroupType.FILE_SEARCH.getTypeName(), arrived, "read-ok"),
                "hash_read_file", latchTool("hash_read_file", HashReadFileTool.builder().build().getConcurrencyGroup(), arrived, "hash-read-ok"),
                "web_fetch", new StubWebFetchTool(args -> {
                    arrived.countDown();
                    awaitQuietly(arrived);
                    return ToolCallResult.completed("fetch-get-ok");
                }),
                "run_bash_command", latchTool("run_bash_command", ToolCall.ConcurrencyGroupType.SHELL_COMMAND.getTypeName(), arrived, "shell-read-ok"),
                "mcp_get_doc", mcpReadOnly,
                "edit_file", new StubTool("edit_file", null, args -> ToolCallResult.completed("edit-ok")),
                "read_after", new StubTool("read_after", ToolCall.ConcurrencyGroupType.FILE_SEARCH.getTypeName(), args -> ToolCallResult.completed("read-after-ok"))
        );

        var recorder = new BatchRecorder();
        var orchestration = new ToolOrchestration(tools, List.of(recorder), executor(), ExecutionContext.empty());
        var messages = orchestration.execute(List.of(
                call("c1", "read_file", "{\"file_path\":\"a.txt\"}"),
                call("c2", "web_fetch", "{\"url\":\"https://example.com\",\"method\":\"GET\"}"),
                call("c3", "hash_read_file", "{\"file_path\":\"b.txt\"}"),
                call("c4", "run_bash_command", "{\"command\":\"ls\"}"),
                call("c5", "mcp_get_doc", "{}"),
                call("c6", "web_fetch", "{\"url\":\"https://example.com\",\"method\":\"POST\",\"body\":\"x\"}"),
                call("c7", "edit_file", "{}"),
                call("c8", "read_after", "{}")
        ));

        assertEquals(1, recorder.batches.size());
        assertEquals(ToolCall.ConcurrencyGroupType.READ_ONLY.getTypeName(), recorder.batches.getFirst().group());
        assertEquals(List.of("c1", "c2", "c3", "c4", "c5"), recorder.batches.getFirst().callIds());
        assertEquals(List.of("read-ok", "fetch-get-ok", "hash-read-ok", "shell-read-ok",
                        "mcp-doc-ok", "fetch-post-ok", "edit-ok", "read-after-ok"),
                messages.stream().map(Message::getTextContent).toList());
    }

    @Test
    void isolatesFailuresWithinReadOnlyBatches() {
        var failedFirst = new CountDownLatch(1);
        var failingRead = new StubTool("read_missing", ToolCall.ConcurrencyGroupType.FILE_SEARCH.getTypeName(), args -> {
            failedFirst.countDown();
            return ToolCallResult.failed("file not found");
        });
        var siblingRead = new StubTool("read_ok", ToolCall.ConcurrencyGroupType.FILE_SEARCH.getTypeName(), args -> {
            awaitQuietly(failedFirst);
            return ToolCallResult.completed("sibling-file-content");
        });
        var siblingWeb = new StubTool("web_search", ToolCall.ConcurrencyGroupType.WEB_QUERY.getTypeName(), args -> {
            awaitQuietly(failedFirst);
            return ToolCallResult.completed("search-results");
        });

        var orchestration = new ToolOrchestration(
                Map.of("read_missing", failingRead, "read_ok", siblingRead, "web_search", siblingWeb),
                List.of(),
                executor(),
                ExecutionContext.empty());

        var messages = orchestration.execute(List.of(
                call("c1", "read_missing", "{}"),
                call("c2", "read_ok", "{}"),
                call("c3", "web_search", "{}")
        ));

        assertEquals(3, messages.size());
        assertTrue(messages.get(0).getTextContent().contains("file not found"));
        assertEquals("sibling-file-content", messages.get(1).getTextContent());
        assertEquals("search-results", messages.get(2).getTextContent());
    }

    @Test
    void keepsCustomGroupsSeparateAndPreservesFailFastBehavior() {
        var firstFailed = new CountDownLatch(1);
        var blockersStarted = new CountDownLatch(9);
        var executed = new AtomicInteger();

        var groupATool = new StubTool("group_a_tool", "groupA", args -> {
            int rank = executed.incrementAndGet();
            if (rank == 1) {
                awaitQuietly(blockersStarted);
                firstFailed.countDown();
                return ToolCallResult.failed("boom");
            }
            blockersStarted.countDown();
            awaitQuietly(firstFailed);
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ToolCallResult.completed("ok");
        });
        var groupBTool = new StubTool("group_b_tool", "groupB", args -> ToolCallResult.completed("b-ok"));

        var recorder = new BatchRecorder();
        var orchestration = new ToolOrchestration(
                Map.of("group_a_tool", groupATool, "group_b_tool", groupBTool),
                List.of(recorder),
                executor(),
                ExecutionContext.empty());

        var calls = new ArrayList<FunctionCall>();
        for (int i = 0; i < 11; i++) {
            calls.add(call("a" + i, "group_a_tool", "{}"));
        }
        calls.add(call("b1", "group_b_tool", "{}"));
        calls.add(call("b2", "group_b_tool", "{}"));

        var messages = orchestration.execute(calls);

        assertEquals(13, messages.size());
        assertEquals(2, recorder.batches.size());
        assertEquals("groupA", recorder.batches.get(0).group());
        assertEquals("groupB", recorder.batches.get(1).group());
        long skippedCount = messages.subList(0, 11).stream()
                .filter(m -> m.getTextContent().contains("Skipped: previous tool in group 'groupA' failed"))
                .count();
        assertEquals(1, skippedCount);
        assertEquals(10, executed.get());
        assertEquals("b-ok", messages.get(11).getTextContent());
        assertEquals("b-ok", messages.get(12).getTextContent());
    }

    @Test
    void capsConcurrentMcpCallsPerServerWhileAllowingCrossServerParallelism() {
        var serverACurrent = new AtomicInteger();
        var serverAMax = new AtomicInteger();
        var mcpManager = mock(McpClientManager.class);
        when(mcpManager.safeCallTool(eq("server-a"), eq("mcp_a"), anyString())).thenAnswer(inv -> {
            int inFlight = serverACurrent.incrementAndGet();
            serverAMax.accumulateAndGet(inFlight, Math::max);
            try {
                Thread.sleep(60);
                return ToolCallResult.completed("a-ok");
            } finally {
                serverACurrent.decrementAndGet();
            }
        });

        var mcpA = McpToolCall.builder()
                .name("mcp_a")
                .description("read a")
                .mcpClientManager(mcpManager)
                .serverName("server-a")
                .readOnlyHint(Boolean.TRUE)
                .build();

        var orchestration = new ToolOrchestration(
                Map.of("mcp_a", mcpA),
                List.of(),
                executor(),
                ExecutionContext.empty());

        var calls = new ArrayList<FunctionCall>();
        for (int i = 0; i < 8; i++) {
            calls.add(call("a" + i, "mcp_a", "{}"));
        }
        var messages = orchestration.execute(calls);

        assertEquals(8, messages.size());
        assertTrue(serverAMax.get() <= ToolOrchestration.DEFAULT_MAX_MCP_SERVER_CONCURRENCY,
                "expected <= 4 concurrent calls per server, got " + serverAMax.get());
        assertTrue(serverAMax.get() >= 2, "expected concurrent execution, got max " + serverAMax.get());
    }

    @Test
    void allowsIndependentConcurrencyCapsAcrossDifferentMcpServers() {
        var crossServerLatch = new CountDownLatch(6);
        var mcpManager = mock(McpClientManager.class);
        when(mcpManager.safeCallTool(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            crossServerLatch.countDown();
            awaitQuietly(crossServerLatch);
            return ToolCallResult.completed("ok");
        });

        var mcpA = McpToolCall.builder()
                .name("mcp_a")
                .description("read a")
                .mcpClientManager(mcpManager)
                .serverName("server-a")
                .readOnlyHint(Boolean.TRUE)
                .build();
        var mcpB = McpToolCall.builder()
                .name("mcp_b")
                .description("read b")
                .mcpClientManager(mcpManager)
                .serverName("server-b")
                .readOnlyHint(Boolean.TRUE)
                .build();

        var orchestration = new ToolOrchestration(
                Map.of("mcp_a", mcpA, "mcp_b", mcpB),
                List.of(),
                executor(),
                ExecutionContext.empty());

        var messages = orchestration.execute(List.of(
                call("a1", "mcp_a", "{}"),
                call("a2", "mcp_a", "{}"),
                call("a3", "mcp_a", "{}"),
                call("b1", "mcp_b", "{}"),
                call("b2", "mcp_b", "{}"),
                call("b3", "mcp_b", "{}")
        ));

        assertEquals(6, messages.size());
    }

    @Test
    void classifiesHashReadFileAndWebFetchMethods() {
        var hashRead = HashReadFileTool.builder().build();
        assertEquals(ToolCall.ConcurrencyGroupType.FILE_SEARCH.getTypeName(), hashRead.getConcurrencyGroup());

        var webFetch = WebFetchTool.builder().build();
        assertTrue(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\"}"));
        assertTrue(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\",\"method\":\"GET\"}"));
        assertTrue(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\",\"method\":\"head\"}"));
        assertFalse(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\",\"method\":\"POST\",\"body\":\"x\"}"));
        assertFalse(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\",\"method\":\"PUT\"}"));
        assertFalse(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\",\"method\":\"PATCH\"}"));
        assertFalse(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\",\"method\":\"DELETE\"}"));
        assertFalse(webFetch.isConcurrencySafe("{\"url\":\"https://example.com\",\"method\":\"OPTIONS\"}"));
        assertFalse(webFetch.isConcurrencySafe("not-valid-json"));
    }

    private record RecordedBatch(String group, List<String> callIds) {
    }

    private static final class BatchRecorder extends AbstractLifecycle {
        final List<RecordedBatch> batches = new CopyOnWriteArrayList<>();

        @Override
        public void beforeBatch(String group, List<FunctionCall> tools, ExecutionContext context) {
            batches.add(new RecordedBatch(group, tools.stream().map(tc -> tc.id).toList()));
        }
    }

    private static final class StubTool extends ToolCall {
        private final Function<String, ToolCallResult> handler;

        StubTool(String name, String concurrencyGroup, Function<String, ToolCallResult> handler) {
            super(name, name, List.of());
            this.concurrencyGroup = concurrencyGroup;
            this.handler = handler;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return handler.apply(arguments);
        }
    }

    private static final class StubWebFetchTool extends WebFetchTool {
        private final Function<String, ToolCallResult> getHandler;

        StubWebFetchTool(Function<String, ToolCallResult> getHandler) {
            setName(TOOL_NAME);
            setDescription("stub web fetch");
            setParameters(List.of());
            this.getHandler = getHandler;
        }

        @Override
        public String getConcurrencyGroup() {
            return ConcurrencyGroupType.WEB_QUERY.getTypeName();
        }

        @Override
        public ToolCallResult execute(String text) {
            var method = requestMethod(parseArguments(text));
            if ("POST".equals(method)) {
                return ToolCallResult.completed("fetch-post-ok");
            }
            return getHandler.apply(text);
        }
    }
}
