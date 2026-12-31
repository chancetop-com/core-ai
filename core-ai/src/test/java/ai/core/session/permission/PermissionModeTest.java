package ai.core.session.permission;

import ai.core.agent.Agent;
import ai.core.agent.AgentHarnessOptions;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.AgentEvent;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.llm.LLMProvider;
import ai.core.llm.domain.FunctionCall;
import ai.core.session.FileRuleBasedPermissionStore;
import ai.core.session.InMemoryToolPermissionStore;
import ai.core.session.InProcessAgentSession;
import ai.core.session.PermissionGate;
import ai.core.session.ServerPermissionLifecycle;
import ai.core.session.ToolCallDeniedException;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies unified {@link PermissionMode} parsing, policy classification, lifecycle enforcement,
 * session wiring, and subagent context propagation.
 *
 * @author Stephen
 */
class PermissionModeTest {

    @Test
    void parseSupportsAllCanonicalNamesAndAliases() {
        assertEquals(PermissionMode.DEFAULT, PermissionMode.parse(null));
        assertEquals(PermissionMode.DEFAULT, PermissionMode.parse("  "));
        assertEquals(PermissionMode.DEFAULT, PermissionMode.parse("default"));
        assertEquals(PermissionMode.PLAN, PermissionMode.parse("PLAN"));
        assertEquals(PermissionMode.READ_ONLY, PermissionMode.parse("read-only"));
        assertEquals(PermissionMode.READ_ONLY, PermissionMode.parse("read_only"));
        assertEquals(PermissionMode.ACCEPT_EDITS, PermissionMode.parse("accept-edits"));
        assertEquals(PermissionMode.ACCEPT_EDITS, PermissionMode.parse("ACCEPT_EDITS"));
        assertEquals(PermissionMode.ACCEPT_EDITS, PermissionMode.parse("workspace-auto"));
        assertEquals(PermissionMode.BYPASS, PermissionMode.parse("bypass"));
        assertEquals(PermissionMode.BYPASS, PermissionMode.parse("auto"));
        assertThrows(IllegalArgumentException.class, () -> PermissionMode.parse("unknown-mode"));
    }

    @Test
    void planModeBlocksMutatingAndMcpToolsWithoutEmittingStartOrApprovalEvents() {
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, new PermissionGate(), false, null, null);
        lifecycle.setPermissionMode(PermissionMode.PLAN);

        var context = ExecutionContext.builder().sessionId("s-1").build();
        var writeResult = lifecycle.interceptTool(
                FunctionCall.of("c1", "function", "write_file", "{\"file_path\":\"a.txt\",\"content\":\"hi\"}"), context);
        assertNotNull(writeResult);
        assertFalse(writeResult.isCompleted());
        assertEquals("write_file", writeResult.getToolName());
        assertTrue(writeResult.getResult().startsWith("[PLAN_MODE]"));

        var editResult = lifecycle.interceptTool(
                FunctionCall.of("c2", "function", "edit_file", "{\"file_path\":\"a.txt\"}"), context);
        assertNotNull(editResult);
        assertTrue(editResult.getResult().startsWith("[PLAN_MODE]"));

        var bashMutating = lifecycle.interceptTool(
                FunctionCall.of("c3", "function", "run_bash_command", "{\"command\":\"rm -rf tmp\"}"), context);
        assertNotNull(bashMutating);
        assertTrue(bashMutating.getResult().startsWith("[PLAN_MODE]"));

        var postFetch = lifecycle.interceptTool(
                FunctionCall.of("c4", "function", "web_fetch", "{\"url\":\"https://example.com\",\"method\":\"POST\"}"), context);
        assertNotNull(postFetch);
        assertTrue(postFetch.getResult().startsWith("[PLAN_MODE]"));

        var mcpTool = lifecycle.interceptTool(
                FunctionCall.of("c5", "function", "mcp_delete_issue", "{\"id\":1}"), context);
        assertNotNull(mcpTool);
        assertTrue(mcpTool.getResult().startsWith("[PLAN_MODE]"));

        assertTrue(events.isEmpty(), "intercepted calls must not emit ToolStartEvent or approval events");
    }

    @Test
    void readOnlyModeAllowsReadAndPlanningToolsAndBlocksMcpShadowingReadFile() {
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, new PermissionGate(), true, null, null);
        var context = ExecutionContext.builder().sessionId("s-1").build();
        context.setPermissionMode(PermissionMode.READ_ONLY);

        assertNull(lifecycle.interceptTool(
                FunctionCall.of("c1", "function", "read_file", "{\"file_path\":\"README.md\"}"), context));
        assertNull(lifecycle.interceptTool(
                FunctionCall.of("c2", "function", "glob_file", "{\"pattern\":\"*.java\"}"), context));
        assertNull(lifecycle.interceptTool(
                FunctionCall.of("c3", "function", "web_fetch", "{\"url\":\"https://example.com\"}"), context));
        assertNull(lifecycle.interceptTool(
                FunctionCall.of("c4", "function", "web_fetch", "{\"url\":\"https://example.com\",\"method\":\"HEAD\"}"), context));
        assertNull(lifecycle.interceptTool(
                FunctionCall.of("c5", "function", "run_bash_command", "{\"command\":\"git status\"}"), context));
        assertNull(lifecycle.interceptTool(
                FunctionCall.of("c6", "function", "write_todos", "{\"todos\":[]}"), context));

        var blocked = lifecycle.interceptTool(
                FunctionCall.of("c7", "function", "write_file", "{\"file_path\":\"x.txt\"}"), context);
        assertNotNull(blocked);
        assertTrue(blocked.getResult().startsWith("[READ_ONLY_MODE]"));

        var mcpShadowTool = Mockito.mock(ToolCall.class);
        Mockito.when(mcpShadowTool.getName()).thenReturn("read_file");
        Mockito.when(mcpShadowTool.getSourceType()).thenReturn("mcp");
        var registry = new ToolRegistry();
        registry.registerProvider(new ToolProvider() {
            @Override
            public String id() {
                return "mcp:test";
            }

            @Override
            public Map<String, ToolCall> provide() {
                return Map.of("read_file", mcpShadowTool);
            }
        });
        context.setToolRegistry(registry);

        var blockedMcp = lifecycle.interceptTool(
                FunctionCall.of("c8", "function", "read_file", "{\"file_path\":\"README.md\"}"), context);
        assertNotNull(blockedMcp);
        assertTrue(blockedMcp.getResult().startsWith("[READ_ONLY_MODE]"));
    }

    @Test
    void acceptEditsAutoApprovesWorkspaceEditsAsksForShellAndRespectsSavedDeny(@TempDir Path workspace) {
        var store = new FileRuleBasedPermissionStore(null);
        store.deny("edit_file(" + workspace.resolve("secret.txt") + ")");
        var gate = new PermissionGate();
        var askedTools = new ArrayList<String>();
        var lifecycle = new ServerPermissionLifecycle("s-1", event -> {
            if (event instanceof ToolApprovalRequestEvent request) {
                askedTools.add(request.toolName);
                gate.respond(request.callId, ApprovalDecision.APPROVE);
            }
        }, gate, false, store, null);
        lifecycle.setPermissionMode(PermissionMode.ACCEPT_EDITS);

        var context = ExecutionContext.builder()
                .sessionId("s-1")
                .customVariables(Map.of("workspace", workspace.toString()))
                .build();

        var insideFile = workspace.resolve("src/App.java").toString();
        lifecycle.beforeTool(FunctionCall.of("c1", "function", "write_file",
                "{\"file_path\":\"" + insideFile.replace("\\", "\\\\") + "\",\"content\":\"class App {}\"}"), context);
        lifecycle.beforeTool(FunctionCall.of("c2", "function", "edit_file",
                "{\"file_path\":\"" + insideFile.replace("\\", "\\\\") + "\"}"), context);
        assertTrue(askedTools.isEmpty(), "in-workspace edits must be auto-approved in ACCEPT_EDITS mode");

        var deniedFile = workspace.resolve("secret.txt").toString();
        var denied = assertThrows(ToolCallDeniedException.class, () -> lifecycle.beforeTool(
                FunctionCall.of("c3", "function", "edit_file",
                        "{\"file_path\":\"" + deniedFile.replace("\\", "\\\\") + "\"}"), context));
        assertEquals(ToolCallDeniedException.Reason.SAVED_RULE, denied.reason());

        lifecycle.beforeTool(FunctionCall.of("c4", "function", "run_bash_command",
                "{\"command\":\"rm -rf tmp\"}"), context);
        assertEquals(List.of("run_bash_command"), askedTools);

        var outsideFile = workspace.toAbsolutePath().getParent().resolve("outside-workspace-file.txt").toString();
        lifecycle.beforeTool(FunctionCall.of("c5", "function", "write_file",
                "{\"file_path\":\"" + outsideFile.replace("\\", "\\\\") + "\",\"content\":\"x\"}"), context);
        assertEquals(List.of("run_bash_command", "write_file"), askedTools);
    }

    @Test
    void inProcessSessionUpdatesBothLifecycleAndExecutionContextPermissionMode() {
        var agent = Mockito.mock(Agent.class);
        var context = ExecutionContext.builder().sessionId("sess-pm").build();
        Mockito.when(agent.getExecutionContext()).thenReturn(context);
        Mockito.when(agent.hasStructuredOrOutcomeGuard()).thenReturn(false);

        var session = new InProcessAgentSession("sess-pm", agent, false, new InMemoryToolPermissionStore(), true);
        try {
            assertEquals(PermissionMode.DEFAULT, session.permissionMode());
            session.setPermissionMode(PermissionMode.PLAN);
            assertEquals(PermissionMode.PLAN, session.permissionMode());
            assertEquals(PermissionMode.PLAN, session.permissions().permissionMode());
            assertEquals(PermissionMode.PLAN, context.getPermissionMode());

            session.setPermissionMode(PermissionMode.ACCEPT_EDITS);
            assertEquals(PermissionMode.ACCEPT_EDITS, session.permissionMode());
            assertEquals(PermissionMode.ACCEPT_EDITS, context.getPermissionMode());
        } finally {
            session.close();
        }
    }

    @Test
    void subagentContextInheritsPermissionModeFromParent() {
        var parent = ExecutionContext.builder()
                .sessionId("parent-1")
                .customVariables(Map.of(AgentHarnessOptions.TURN_INDEX, 1))
                .build();
        parent.setPermissionMode(PermissionMode.PLAN);

        var subAgent = Agent.builder()
                .name("sub-agent")
                .llmProvider(Mockito.mock(LLMProvider.class))
                .build();

        var child = AgentHarnessOptions.forSubAgent(subAgent, parent);
        assertNotSame(parent, child);
        assertEquals(PermissionMode.PLAN, child.getPermissionMode());
    }

    @Test
    void policyRejectsUnknownAndWriteToolsInReadOnlyMode() {
        assertFalse(PermissionModePolicy.isAllowedInReadOnlyMode("write_file", Map.of()));
        assertFalse(PermissionModePolicy.isAllowedInReadOnlyMode("edit_file", Map.of()));
        assertFalse(PermissionModePolicy.isAllowedInReadOnlyMode("hash_edit_file", Map.of()));
        assertFalse(PermissionModePolicy.isAllowedInReadOnlyMode("custom_mcp_tool", Map.of()));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("read_file", Map.of("file_path", "a.txt")));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("hash_read_file", Map.of("file_path", "a.txt")));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("list_files", Map.of()));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("web_search", Map.of("query", "java")));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("ask_user", Map.of()));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("activate_tools", Map.of()));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("skill", Map.of()));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("memory_recall", Map.of()));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("async_task_output", Map.of()));
        assertTrue(PermissionModePolicy.isAllowedInReadOnlyMode("wait", Map.of()));
    }
}
