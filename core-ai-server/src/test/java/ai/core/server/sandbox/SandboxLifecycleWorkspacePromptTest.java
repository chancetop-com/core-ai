package ai.core.server.sandbox;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProvider;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxConfig;
import ai.core.server.workspace.WorkspaceService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;

class SandboxLifecycleWorkspacePromptTest {

    @Test
    void decidingWhereAToolRunsDoesNotWakeTheWorkspace() {
        var service = Mockito.mock(WorkspaceService.class);
        var sandbox = new WorkspaceSandbox(new SandboxConfig(),
                new WorkspaceSandbox.SessionRef("s1", "u1", "ws-1"), service, null, null, null);

        assertFalse(sandbox.shouldIntercept("memory_search"));
        assertTrue(sandbox.shouldIntercept("run_bash_command"));
        assertTrue(sandbox.shouldIntercept("read_file"));
        Mockito.verifyNoInteractions(service);

        sandbox.close();
        assertThrows(IllegalStateException.class, () -> sandbox.execute("run_bash_command", "{}", null));
    }

    @Test
    void persistentWorkspacePromptCoversBothGreetingAndLaterWorkspaceTask() {
        var lifecycle = new SandboxLifecycle(null, null, null, null);
        var llm = Mockito.mock(LLMProvider.class);
        var reply = Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "ok"));
        Mockito.when(llm.completionStream(any(), any(), any())).thenReturn(CompletionResponse.of(List.of(reply), new Usage(1, 1, 2)));
        var wsAgent = Agent.builder().name("ws-agent").systemPrompt("base").llmProvider(llm).model("mock-model")
                .addAgentLifecycle(lifecycle).build();
        var wsSandbox = new WorkspaceSandbox(new SandboxConfig(),
                new WorkspaceSandbox.SessionRef("s1", "u1", "ws-1"), null, null, null, null);
        var wsCtx = ExecutionContext.builder().sessionId("s1").sandbox(wsSandbox).build();

        wsAgent.run("你好", wsCtx);
        var system = wsAgent.getMessages().getFirst();
        assertEquals(RoleType.SYSTEM, system.role);
        var prompt = system.getTextContent();
        assertFalse(prompt.contains("Before starting work, read"));
        assertTrue(prompt.contains("Reply directly to standalone greetings, casual conversation, and general questions"));
        assertTrue(prompt.contains("Do not call tools, start a sandbox, or read files"));
        assertTrue(prompt.contains("Only when the current request requires workspace files or sandbox execution"));
        assertTrue(prompt.contains("even if it starts with a greeting"));
        assertTrue(prompt.contains("read `/workspace/AGENTS.md` and `/workspace/.core-ai/NOTES.md` if present"));

        wsAgent.run("Hi, please review the README in this workspace.", wsCtx);
        assertEquals(prompt, wsAgent.getMessages().getFirst().getTextContent());
        assertEqualsOneOccurrence(wsAgent.getSystemPromptAppendix(), "# Persistent workspace");
    }

    @Test
    void ephemeralSessionsDoNotGetWorkspaceNotesPrompt() {
        var lifecycle = new SandboxLifecycle(null, null, null, null);
        var llm = Mockito.mock(LLMProvider.class);
        var regularAgent = Agent.builder().name("ephemeral-agent").systemPrompt("base").llmProvider(llm).build();
        var regularCtx = ExecutionContext.builder().sessionId("s2").sandbox(Mockito.mock(Sandbox.class)).build();
        lifecycle.beforeAgentRun(regularAgent, new AtomicReference<>("hi"), regularCtx);

        var regularAppendix = regularAgent.getSystemPromptAppendix();
        assertNotNull(regularAppendix);
        assertFalse(regularAppendix.contains("# Persistent workspace"));
        assertFalse(regularAppendix.contains("/workspace/.core-ai/NOTES.md"));
    }

    private void assertEqualsOneOccurrence(String text, String marker) {
        var first = text.indexOf(marker);
        assertTrue(first >= 0);
        assertTrue(text.indexOf(marker, first + marker.length()) < 0);
    }
}
