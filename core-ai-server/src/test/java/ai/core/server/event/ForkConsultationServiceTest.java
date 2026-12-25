package ai.core.server.event;

import ai.core.agent.Agent;
import ai.core.agent.CancellationToken;
import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProvider;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.RunStatus;
import ai.core.server.run.AgentRunQuery;
import ai.core.server.run.AgentRunStore;
import ai.core.server.sandboxhub.RunAgentRegistry;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.context.SessionContextService;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class ForkConsultationServiceTest {

    private static AgentDefinition targetAgent() {
        var def = new AgentDefinition();
        def.id = "worker-1";
        def.name = "worker-agent";
        def.description = "finds creators";
        def.type = DefinitionType.AGENT;
        def.status = AgentStatus.PUBLISHED;
        return def;
    }

    @Test
    void preparesIsolatedForkWithProjectedContextAndDispatchedState() {
        var assembler = mock(SubAgentAssembler.class);
        var contextService = mock(SessionContextService.class);
        var chatMessageService = mock(ChatMessageService.class);
        var runStore = mock(AgentRunStore.class);
        var runAgents = mock(RunAgentRegistry.class);
        var forkAgent = mock(Agent.class);
        var target = targetAgent();

        when(assembler.buildSubAgent(target, "sess-1", "user-1")).thenReturn(forkAgent);
        List<Message> projected = List.of(Message.of(RoleType.USER, "earlier question"),
                Message.of(RoleType.ASSISTANT, "earlier answer"));
        when(contextService.projectForkContext("sess-1")).thenReturn(projected);

        var run = new AgentRun();
        run.id = "run-1";
        run.agentId = target.id;
        run.status = RunStatus.RUNNING;
        run.input = "find creators for campaign";
        run.startedAt = ZonedDateTime.now();
        when(runStore.find(any(AgentRunQuery.class))).thenReturn(List.of(run));
        var live = mock(Agent.class);
        when(live.getMessages()).thenReturn(List.of(Message.of(RoleType.ASSISTANT, "looking for creators now")));
        when(runAgents.agent("run-1")).thenReturn(live);

        var parentToken = CancellationToken.create();
        var parent = ExecutionContext.builder().sessionId("sess-1").userId("user-1")
                .customVariable("k", "v").cancellationToken(parentToken).build();
        var service = new ForkConsultationService(assembler, contextService, chatMessageService, runStore, runAgents);

        var prepared = service.prepare(target, "sess-1", "user-1", "What are you doing right now?", parent);

        verify(forkAgent).restorePersistedState(projected, null);
        var queryCaptor = ArgumentCaptor.forClass(AgentRunQuery.class);
        verify(runStore).find(queryCaptor.capture());
        assertEquals(target.id, queryCaptor.getValue().agentId);
        assertEquals("sess-1", queryCaptor.getValue().parentSessionId);
        assertTrue(prepared.prompt().contains("find creators for campaign"));
        assertTrue(prepared.prompt().contains("status=RUNNING"));
        assertTrue(prepared.prompt().contains("looking for creators now"));
        assertTrue(prepared.prompt().contains("What are you doing right now?"));
        assertNotSame(parent, prepared.context());
        assertEquals("sess-1", prepared.context().getSessionId());
        assertEquals("v", prepared.context().getCustomVariable("k"));
        assertNotEquals(parent.getCancellationToken(), prepared.cancellationToken());
        parentToken.cancel();
        assertTrue(prepared.cancellationToken().isCancelled());
    }

    @Test
    void fallsBackToDisplayHistoryWhenNoStructuredContext() {
        var assembler = mock(SubAgentAssembler.class);
        var contextService = mock(SessionContextService.class);
        var chatMessageService = mock(ChatMessageService.class);
        var forkAgent = mock(Agent.class);
        var target = targetAgent();
        when(assembler.buildSubAgent(target, "sess-1", "user-1")).thenReturn(forkAgent);
        when(contextService.projectForkContext("sess-1")).thenReturn(List.of());
        var question = new ChatMessage();
        question.role = "user";
        question.content = "legacy question";
        var answer = new ChatMessage();
        answer.role = "agent";
        answer.content = "legacy answer";
        when(chatMessageService.history("sess-1")).thenReturn(List.of(question, answer));

        var service = new ForkConsultationService(assembler, contextService, chatMessageService, null, null);
        var prepared = service.prepare(target, "sess-1", "user-1", "hello",
                ExecutionContext.builder().sessionId("sess-1").userId("user-1").build());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Message>> captor = ArgumentCaptor.forClass(List.class);
        verify(forkAgent).restorePersistedState(captor.capture(), eq(null));
        assertEquals(2, captor.getValue().size());
        assertEquals("legacy question", captor.getValue().get(0).getTextContent());
        assertEquals("legacy answer", captor.getValue().get(1).getTextContent());
        assertFalse(prepared.prompt().contains("<dispatched-jobs>"));
    }

    @Test
    void consultToolReturnsSynchronousForkAnswerAndGuardsInvocationContext() {
        var service = mock(ForkConsultationService.class);
        var llmProvider = mock(LLMProvider.class);
        var response = CompletionResponse.of(List.of(Choice.of(FinishReason.STOP,
                Message.of(RoleType.ASSISTANT, "FORK-ANSWER"))), new Usage(10, 5, 15));
        when(llmProvider.completionStream(any(CompletionRequest.class), any(), any())).thenReturn(response);
        var forkAgent = Agent.builder().name("worker-agent").systemPrompt("worker prompt").llmProvider(llmProvider).build();
        var forkContext = ExecutionContext.builder().sessionId("sess-1").userId("user-1").build();
        when(service.prepare(any(), eq("sess-1"), eq("user-1"), eq("what is your rule?"), any()))
                .thenReturn(new ForkConsultationService.PreparedConsultation(forkAgent, forkContext,
                        "fork prompt", forkContext.getCancellationToken()));

        var tool = ConsultSubAgentToolCall.create("worker-agent", targetAgent(), "user-1", service);
        assertTrue(tool.isSubAgent());
        assertTrue(tool.getDescription().contains("Read-only consultation"));
        assertTrue(tool.getDescription().contains("dispatch_worker-agent"));

        var context = ExecutionContext.builder().sessionId("sess-1").userId("user-1").build();
        var result = tool.execute("{\"query\":\"what is your rule?\"}", context);
        assertEquals(ToolCallResult.Status.COMPLETED, result.getStatus());
        assertTrue(result.getResult().contains("FORK-ANSWER"));
        assertEquals("worker-1", result.getStats().get("subagent_id"));

        assertTrue(tool.execute("{\"query\":\"\"}", context).isFailed());
        assertTrue(tool.execute("{\"query\":\"hi\"}", ExecutionContext.builder().sessionId("run:r-1").userId("user-1").build()).isFailed());
        assertTrue(tool.execute("{\"query\":\"hi\"}", ExecutionContext.builder().sessionId("subagent:x").userId("user-1").build()).isFailed());
        assertTrue(ConsultSubAgentToolCall.create("x", targetAgent(), "user-1", null)
                .execute("{\"query\":\"hi\"}", context).isFailed());
    }

    @Test
    void missingRunStoreProducesPromptWithoutDispatchedJobs() {
        var assembler = mock(SubAgentAssembler.class);
        var forkAgent = mock(Agent.class);
        var target = targetAgent();
        when(assembler.buildSubAgent(target, "sess-1", "user-1")).thenReturn(forkAgent);
        var service = new ForkConsultationService(assembler, null, null, null, null);
        var prepared = service.prepare(target, "sess-1", "user-1", "question",
                ExecutionContext.builder().sessionId("sess-1").userId("user-1").build());
        assertTrue(prepared.prompt().contains("question"));
        assertFalse(prepared.prompt().contains("<dispatched-jobs>"));
        verify(forkAgent, never()).restorePersistedState(any(), any());
    }
}
