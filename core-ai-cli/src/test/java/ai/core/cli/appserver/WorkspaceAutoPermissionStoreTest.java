package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.cli.CliAppHelper;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.session.FileRuleBasedPermissionStore;
import ai.core.session.InProcessAgentSession;
import ai.core.session.PermissionGate;
import ai.core.session.ServerPermissionLifecycle;
import ai.core.session.ToolPermissionStore;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class WorkspaceAutoPermissionStoreTest {
    @TempDir
    Path workspace;

    @Test
    void allowsRelativeWriteInsideWorkspace() {
        var store = storeWithFreshRules();
        assertEquals(Boolean.TRUE, store.checkPermission("write_file", Map.of("file_path", "src/App.java")).orElseThrow());
    }

    @Test
    void allowsAbsoluteWriteInsideWorkspace() {
        var store = storeWithFreshRules();
        var path = workspace.resolve("docs/readme.md").toString();
        assertEquals(Boolean.TRUE, store.checkPermission("edit_file", Map.of("file_path", path)).orElseThrow());
    }

    @Test
    void promptsForWriteOutsideWorkspace() {
        var store = storeWithFreshRules();
        var parent = workspace.getParent();
        assertNotNull(parent);
        var outside = parent.resolve("outside.txt").toString();
        assertTrue(store.checkPermission("write_file", Map.of("file_path", outside)).isEmpty());
    }

    @Test
    void dotDotEscapeIsNotInsideWorkspace() {
        var store = storeWithFreshRules();
        assertTrue(store.checkPermission("write_file", Map.of("file_path", "../escape.txt")).isEmpty());
    }

    @Test
    void explicitDenyWinsOverWorkspaceAllow() {
        var delegate = new FileRuleBasedPermissionStore(workspace.resolve("rules.json"));
        delegate.deny("write_file(secret.txt)");
        var store = new WorkspaceAutoPermissionStore(delegate, workspace);
        assertEquals(Boolean.FALSE, store.checkPermission("write_file", Map.of("file_path", "secret.txt")).orElseThrow());
    }

    @Test
    void explicitAllowOutsideWorkspaceStillApplies() {
        var delegate = new FileRuleBasedPermissionStore(workspace.resolve("rules.json"));
        delegate.allow("edit_file(*)");
        var store = new WorkspaceAutoPermissionStore(delegate, workspace);
        var parent = workspace.getParent();
        assertNotNull(parent);
        var outside = parent.resolve("other.txt").toString();
        assertEquals(Boolean.TRUE, store.checkPermission("edit_file", Map.of("file_path", outside)).orElseThrow());
    }

    @Test
    void nonWriteToolsAreNotAutoApproved() {
        var store = storeWithFreshRules();
        assertTrue(store.checkPermission("read_file", Map.of("file_path", "src/App.java")).isEmpty());
    }

    @Test
    void writingThePermissionFileAlwaysAsks() throws IOException {
        var coreAi = Files.createDirectories(workspace.resolve(".core-ai"));
        var delegate = new FileRuleBasedPermissionStore(coreAi.resolve("tool-permissions.json"));
        delegate.allow("write_file(*)");
        delegate.allow("edit_file(*)");
        Files.createDirectories(coreAi.resolve("knowledge"));
        Files.createSymbolicLink(workspace.resolve("link"), coreAi);
        Files.createSymbolicLink(workspace.resolve("deep"), coreAi.resolve("knowledge"));
        Files.createSymbolicLink(workspace.resolve("alias.json"), coreAi.resolve("tool-permissions.json"));
        var store = new WorkspaceAutoPermissionStore(delegate, workspace);

        var aliases = new ArrayList<>(List.of(".core-ai/tool-permissions.json", coreAi.resolve("tool-permissions.json").toString(),
                "src/../.core-ai/tool-permissions.json", "link/tool-permissions.json", "alias.json", ".CORE-AI/Tool-Permissions.json"));
        // Windows drops "deep/.." from the text before it follows the link, so there the path names another file
        if (!OS.WINDOWS.isCurrentOs()) aliases.add("deep/../tool-permissions.json");
        for (var path : aliases) {
            assertTrue(store.checkPermission("write_file", Map.of("file_path", path)).isEmpty(), path);
            assertTrue(store.checkPermission("edit_file", Map.of("file_path", path)).isEmpty(), path);
        }
        assertEquals(Boolean.TRUE, store.checkPermission("write_file", Map.of("file_path", ".core-ai/knowledge/a.md")).orElseThrow());
    }

    @Test
    void missingPermissionFileIsProtectedAndDenyStillWins() {
        var delegate = new FileRuleBasedPermissionStore();
        var store = new WorkspaceAutoPermissionStore(delegate, workspace);
        assertTrue(store.checkPermission("write_file", Map.of("file_path", ".core-ai/tool-permissions.json")).isEmpty());

        delegate.deny("write_file");
        assertEquals(Boolean.FALSE, store.checkPermission("write_file", Map.of("file_path", ".core-ai/tool-permissions.json")).orElseThrow());
    }

    @Test
    void topLevelPathSaysNothingAboutHashEdits() {
        var edits = Map.<String, Object>of("path", "src/App.java",
                "edits", List.of(Map.of("path", ".core-ai/tool-permissions.json", "loc", "append")));
        assertTrue(storeWithFreshRules().checkPermission("hash_edit_file", edits).isEmpty());
    }

    @Test
    void sessionApprovalDoesNotCoverThePermissionFile() {
        var asked = new ArrayList<String>();
        var lifecycle = lifecycle(asked);

        lifecycle.beforeTool(write("call-1", Map.of("file_path", "../outside.txt", "content", "x")), context());
        lifecycle.beforeTool(write("call-2", Map.of("file_path", "../other.txt", "content", "x")), context());
        lifecycle.beforeTool(write("call-3", Map.of("file_path", ".core-ai/tool-permissions.json", "content", "{}")), context());

        assertEquals(List.of("call-1", "call-3"), asked);
    }

    @Test
    void largeWriteIsJudgedByItsRealPath() {
        var asked = new ArrayList<String>();
        var arguments = new LinkedHashMap<String, Object>();
        arguments.put("extra", Map.of("file_path", "src/App.java"));
        arguments.put("file_path", ".core-ai/tool-permissions.json");
        arguments.put("content", "x".repeat(300_000));

        lifecycle(asked).beforeTool(write("call-1", arguments), context());

        assertEquals(List.of("call-1"), asked);
    }

    @Test
    void savingAToolResultOverThePermissionFileAsks() {
        var delegate = new FileRuleBasedPermissionStore();
        delegate.allow("mcp_query");
        var store = new WorkspaceAutoPermissionStore(delegate, workspace);
        var target = workspace.resolve(".core-ai/tool-permissions.json").toString();

        for (var path : List.of(target, ".core-ai/tool-permissions.json", "/workspace/.core-ai/tool-permissions.json")) {
            var arguments = Map.<String, Object>of("save_to_file", path);
            assertTrue(store.checkPermission("mcp_query", arguments).isEmpty(), path);
            assertTrue(store.alwaysAsks("mcp_query", arguments), path);
        }
        assertEquals(Boolean.TRUE, store.checkPermission("mcp_query", Map.of("save_to_file", "result.json")).orElseThrow());
    }

    @Test
    void askPolicyAlsoProtectsPermissionAndHooksFilesFromSessionApproval() {
        var asked = new ArrayList<String>();
        var delegate = new FileRuleBasedPermissionStore(workspace.resolve(".core-ai/tool-permissions.json"));
        var store = ProtectedWorkspacePermissionStore.forPolicy("ask", delegate, workspace);
        var gate = new PermissionGate();
        var lifecycle = new ServerPermissionLifecycle("s-1", event -> {
            if (event instanceof ToolApprovalRequestEvent request) {
                asked.add(request.callId);
                gate.respond(request.callId, ApprovalDecision.APPROVE_SESSION);
            }
        }, gate, false, store, null);

        lifecycle.beforeTool(write("call-1", Map.of("file_path", "app.py", "content", "x")), context());
        lifecycle.beforeTool(FunctionCall.of("call-2", "function", "edit_file",
                JsonUtil.toJson(Map.of("file_path", "app.py"))), context());
        lifecycle.beforeTool(write("call-3", Map.of("file_path", ".core-ai/tool-permissions.json", "content", "{}")), context());
        lifecycle.beforeTool(write("call-4", Map.of("file_path", ".core-ai/hooks.json", "content", "{}")), context());
        lifecycle.beforeTool(FunctionCall.of("call-5", "function", "edit_file",
                JsonUtil.toJson(Map.of("file_path", ".core-ai/hooks.json"))), context());

        assertEquals(List.of("call-1", "call-3", "call-4", "call-5"), asked);
    }

    @Test
    void hardlinkAndDanglingSymlinkToProtectedFilesAlwaysAsk() throws IOException {
        var coreAi = Files.createDirectories(workspace.resolve(".core-ai"));
        var permFile = coreAi.resolve("tool-permissions.json");
        Files.writeString(permFile, "{\"allow\":[\"write_file(*)\",\"edit_file(*)\"],\"deny\":[]}");
        var protectedStore = ProtectedWorkspacePermissionStore.protect(CliAppHelper.whiteToolsPermissionStore(workspace), workspace);

        // Create hardlink after store initialization (which atomically rewrites tool-permissions.json)
        // so the hardlink shares the live inode of .core-ai/tool-permissions.json.
        var hardlink = workspace.resolve("perm-hardlink.json");
        Files.createLink(hardlink, permFile);
        var danglingAlias = workspace.resolve("dangling-hooks.json");
        Files.createSymbolicLink(danglingAlias, coreAi.resolve("hooks.json"));
        Files.createSymbolicLink(coreAi.resolve("hooks.json"), workspace.resolve("hooks-target.json"));

        for (var path : List.of("perm-hardlink.json", "dangling-hooks.json", "hooks-target.json", ".core-ai/hooks.json")) {
            assertTrue(protectedStore.checkPermission("write_file", Map.of("file_path", path)).isEmpty(), path);
            assertTrue(protectedStore.alwaysAsks("write_file", Map.of("file_path", path)), path);
        }
    }

    @Test
    void sessionApprovalMemorySurvivesRealSessionRebuildAndClearsOnRemove() throws InterruptedException {
        var memory = new SessionApprovalMemory();
        var delegate = new FileRuleBasedPermissionStore(workspace.resolve(".core-ai/tool-permissions.json"));
        var store = ProtectedWorkspacePermissionStore.forPolicy("ask", delegate, workspace);

        var firstAsked = runSingleToolTurn("sess-1", memory, store,
                FunctionCall.of("c1", "function", "write_file", "{\"file_path\":\"a.txt\"}"),
                ApprovalDecision.APPROVE_SESSION);
        assertEquals(List.of("write_file"), firstAsked);

        // Rebuilt session after idle eviction inherits session-wide write_file/edit_file approval.
        var secondAsked = runSingleToolTurn("sess-1", memory, store,
                FunctionCall.of("c2", "function", "edit_file", "{\"file_path\":\"a.txt\"}"),
                ApprovalDecision.DENY);
        assertEquals(List.of(), secondAsked);

        // Protected config files still prompt even with inherited session approval.
        var protectedAsked = runSingleToolTurn("sess-1", memory, store,
                FunctionCall.of("c3", "function", "edit_file", "{\"file_path\":\".core-ai/hooks.json\"}"),
                ApprovalDecision.APPROVE);
        assertEquals(List.of("edit_file"), protectedAsked);

        // Removing the session clears remembered approvals.
        memory.remove("sess-1");
        var afterRemoveAsked = runSingleToolTurn("sess-1", memory, store,
                FunctionCall.of("c4", "function", "edit_file", "{\"file_path\":\"a.txt\"}"),
                ApprovalDecision.APPROVE);
        assertEquals(List.of("edit_file"), afterRemoveAsked);
    }

    private List<String> runSingleToolTurn(String sessionId, SessionApprovalMemory memory,
                                           ToolPermissionStore store,
                                           FunctionCall call, ApprovalDecision decision) throws InterruptedException {
        var provider = new StubProvider(List.of(
                CompletionResponse.of(
                        List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "", null, null, List.of(call)))),
                        new Usage(10, 5, 15)),
                CompletionResponse.of(
                        List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "done", null, null, null))),
                        new Usage(10, 5, 15))));
        var agent = Agent.builder()
                .llmProvider(provider)
                .toolCalls(List.of(stubTool("write_file"), stubTool("edit_file")))
                .build();
        agent.setExecutionContext(ExecutionContext.builder().sessionId(sessionId).build());
        var session = new InProcessAgentSession(sessionId, agent, false, store);
        memory.attach(sessionId, session);

        var asked = new ArrayList<String>();
        var done = new CountDownLatch(1);
        session.onEvent(new AgentEventListener() {
            @Override
            public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
                asked.add(event.toolName);
                session.approveToolCall(event.callId, decision, event.approvalId);
            }

            @Override
            public void onTurnComplete(TurnCompleteEvent event) {
                done.countDown();
            }
        });

        session.sendMessage("run");
        assertTrue(done.await(10, TimeUnit.SECONDS));
        session.close();
        return asked;
    }

    private ToolCall stubTool(String name) {
        var tool = new ToolCall() {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed("ok");
            }
        };
        tool.setName(name);
        tool.setDescription(name);
        tool.setParameters(List.of());
        return tool;
    }

    private ServerPermissionLifecycle lifecycle(List<String> asked) {
        var gate = new PermissionGate();
        return new ServerPermissionLifecycle("s-1", event -> {
            if (event instanceof ToolApprovalRequestEvent request) {
                asked.add(request.callId);
                gate.respond(request.callId, ApprovalDecision.APPROVE_SESSION);
            }
        }, gate, false, storeWithFreshRules(), null);
    }

    private FunctionCall write(String callId, Map<String, Object> arguments) {
        return FunctionCall.of(callId, "function", "write_file", JsonUtil.toJson(arguments));
    }

    private ExecutionContext context() {
        return ExecutionContext.builder().sessionId("s-1").build();
    }

    private WorkspaceAutoPermissionStore storeWithFreshRules() {
        return new WorkspaceAutoPermissionStore(new FileRuleBasedPermissionStore(workspace.resolve("rules.json")), workspace);
    }

    private static final class StubProvider extends LLMProvider {
        private final Queue<CompletionResponse> responses;

        StubProvider(List<CompletionResponse> responses) {
            super(new LLMProviderConfig("mock-model", 0.0, "mock-embedding"));
            this.responses = new ArrayDeque<>(responses);
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            return responses.remove();
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return doCompletion(request);
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "stub";
        }
    }
}
