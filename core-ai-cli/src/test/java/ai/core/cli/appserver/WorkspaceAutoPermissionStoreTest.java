package ai.core.cli.appserver;

import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.llm.domain.FunctionCall;
import ai.core.session.FileRuleBasedPermissionStore;
import ai.core.session.PermissionGate;
import ai.core.session.ServerPermissionLifecycle;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
}
