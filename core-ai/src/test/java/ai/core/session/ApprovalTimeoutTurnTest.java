package ai.core.session;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that denied and rule-blocked tool calls persist the turn, surface structured cancel
 * metadata to the client and transcript, and leave a reminder in model history.
 *
 * @author xander
 */
class ApprovalTimeoutTurnTest {
    @TempDir
    Path dir;

    @Test
    void deniedToolCallPersistsTurnRecordsReasonAndNotifiesModelHistory() throws InterruptedException {
        var persistence = new RunFailurePersistenceTest.InMemoryPersistenceProvider();
        var provider = new MockLLMProvider();
        var call = FunctionCall.of("call-1", "function", "edit_file", "{\"file_path\":\"a.txt\"}");
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "", null, null, List.of(call)))),
                new Usage(10, 5, 15)));

        var tool = fakeEditTool();
        var agent = Agent.builder()
                .llmProvider(provider)
                .toolCalls(List.of(tool))
                .persistenceProvider(persistence)
                .build();
        agent.setExecutionContext(ExecutionContext.builder()
                .sessionId("deny-session")
                .persistenceProvider(persistence)
                .build());

        var store = TranscriptStore.open(dir, "deny-session");
        var recorder = new TranscriptRecorder(store,
                new TranscriptMetadata(dir.toString(), "test", "desktop", agent::getModel, () -> "off"),
                () -> agent.getMessages().size(),
                record -> {
                });
        recorder.sessionStart(agent.getMessages());

        var session = new InProcessAgentSession("deny-session", agent, false,
                new FileRuleBasedPermissionStore(null), false, recorder);
        session.onEvent(recorder);

        var terminal = new AtomicReference<TurnCompleteEvent>();
        var done = new CountDownLatch(1);
        session.onEvent(new AgentEventListener() {
            @Override
            public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
                session.approveToolCall(event.callId, ApprovalDecision.DENY);
            }

            @Override
            public void onTurnComplete(TurnCompleteEvent event) {
                terminal.set(event);
                done.countDown();
            }
        });

        session.sendMessage("fix a.txt");
        assertTrue(done.await(10, TimeUnit.SECONDS));

        var event = terminal.get();
        assertNotNull(event);
        assertEquals(Boolean.TRUE, event.cancelled);
        assertEquals("approval_denied", event.cancelReason);
        assertTrue(event.cancelDetail.contains("edit_file"));

        var saved = persistence.load("deny-session");
        assertTrue(saved.isPresent(), "denied turn should be persisted immediately");
        assertTrue(saved.get().contains("system-reminder"), "model history should explain the denied call");
        assertTrue(saved.get().contains("edit_file"));

        var turnComplete = store.records().stream()
                .filter(record -> "turn_complete".equals(record.kind))
                .findFirst()
                .orElseThrow();
        assertEquals("approval_denied", turnComplete.text("cancel_reason"));
        assertTrue(turnComplete.text("cancel_detail").contains("edit_file"));

        session.close();
    }

    @Test
    void savedDenyRuleSurfacesPermissionDeniedReason() throws InterruptedException {
        var provider = new MockLLMProvider();
        var call = FunctionCall.of("call-1", "function", "edit_file", "{\"file_path\":\"a.txt\"}");
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "", null, null, List.of(call)))),
                new Usage(10, 5, 15)));

        var tool = fakeEditTool();
        var agent = Agent.builder().llmProvider(provider).toolCalls(List.of(tool)).build();
        agent.setExecutionContext(ExecutionContext.builder().sessionId("rule-session").build());

        var rules = new FileRuleBasedPermissionStore(null);
        rules.deny("edit_file");
        var session = new InProcessAgentSession("rule-session", agent, false, rules);

        var terminal = new AtomicReference<TurnCompleteEvent>();
        var done = new CountDownLatch(1);
        session.onEvent(new AgentEventListener() {
            @Override
            public void onTurnComplete(TurnCompleteEvent event) {
                terminal.set(event);
                done.countDown();
            }
        });

        session.sendMessage("edit a.txt");
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals("permission_denied", terminal.get().cancelReason);
        assertTrue(terminal.get().cancelDetail.contains("saved permission rule"));

        session.close();
    }

    @Test
    void asyncDenyAlwaysPersistsRuleRecordsReasonAndUpdatesCompletedEventSeq() throws InterruptedException {
        var persistence = new RunFailurePersistenceTest.InMemoryPersistenceProvider();
        var provider = new MockLLMProvider();
        var call = FunctionCall.of("call-1", "function", "edit_file", "{\"file_path\":\"a.txt\"}");
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "", null, null, List.of(call)))),
                new Usage(10, 5, 15)));

        var agent = Agent.builder()
                .llmProvider(provider)
                .toolCalls(List.of(fakeEditTool()))
                .persistenceProvider(persistence)
                .build();
        agent.setExecutionContext(ExecutionContext.builder()
                .sessionId("deny-always-session")
                .persistenceProvider(persistence)
                .build());

        var store = TranscriptStore.open(dir, "deny-always-session");
        var recorder = new TranscriptRecorder(store,
                new TranscriptMetadata(dir.toString(), "test", "desktop", agent::getModel, () -> "off"),
                () -> agent.getMessages().size(),
                record -> {
                });
        recorder.sessionStart(agent.getMessages());

        var rules = new FileRuleBasedPermissionStore(dir.resolve("tool-permissions.json"));
        var session = new InProcessAgentSession("deny-always-session", agent, false, rules, false, recorder);
        session.onEvent(recorder);
        var llmLog = LlmContextLogRecorder.attach(dir, "deny-always-session", session, recorder, false);

        var terminal = new AtomicReference<TurnCompleteEvent>();
        var done = new CountDownLatch(1);
        session.onEvent(new AgentEventListener() {
            @Override
            public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
                // Answer asynchronously on another thread after the turn thread has parked in PermissionGate.await,
                // reproducing Desktop's RPC thread timing where parentToken.cancel() interrupts the turn thread.
                CompletableFuture.delayedExecutor(60, TimeUnit.MILLISECONDS)
                        .execute(() -> session.approveToolCall(event.callId, ApprovalDecision.DENY_ALWAYS, event.approvalId));
            }

            @Override
            public void onTurnComplete(TurnCompleteEvent event) {
                terminal.set(event);
                done.countDown();
            }
        });

        session.sendMessage("edit a.txt");
        assertTrue(done.await(10, TimeUnit.SECONDS));

        assertEquals("approval_denied", terminal.get().cancelReason);
        assertEquals(Optional.of(Boolean.FALSE), rules.checkPermission("edit_file", Map.of("file_path", "a.txt")),
                "DENY_ALWAYS rule must be saved even when answered asynchronously on an RPC thread");

        var turnComplete = store.records().stream()
                .filter(record -> "turn_complete".equals(record.kind))
                .findFirst()
                .orElseThrow();
        assertEquals(turnComplete.seq, recorder.latestCompletedEventSeq(),
                "approval-stopped turn_complete must advance latestCompletedEventSeq to match LlmContextLogRecorder");

        llmLog.close();
        session.close();
    }

    @Test
    void closingSessionDuringApprovalWaitDoesNotRecreateDeletedPersistence() throws InterruptedException {
        var persistence = new RunFailurePersistenceTest.InMemoryPersistenceProvider();
        var provider = new MockLLMProvider();
        var call = FunctionCall.of("call-1", "function", "edit_file", "{\"file_path\":\"a.txt\"}");
        provider.addResponse(CompletionResponse.of(
                List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "", null, null, List.of(call)))),
                new Usage(10, 5, 15)));

        var agent = Agent.builder()
                .llmProvider(provider)
                .toolCalls(List.of(fakeEditTool()))
                .persistenceProvider(persistence)
                .build();
        agent.setExecutionContext(ExecutionContext.builder()
                .sessionId("delete-race-session")
                .persistenceProvider(persistence)
                .build());

        var session = new InProcessAgentSession("delete-race-session", agent, false, new FileRuleBasedPermissionStore(null));
        var waiting = new CountDownLatch(1);
        session.onEvent(new AgentEventListener() {
            @Override
            public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
                waiting.countDown();
            }
        });

        session.sendMessage("edit a.txt");
        assertTrue(waiting.await(10, TimeUnit.SECONDS));
        Thread.sleep(50);

        session.close();
        persistence.delete(List.of("delete-race-session"));
        Thread.sleep(150);

        assertFalse(persistence.load("delete-race-session").isPresent(),
                "a turn unwinding after close() must not recreate deleted session persistence");
    }

    private ToolCall fakeEditTool() {
        var tool = new ToolCall() {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed("ok");
            }
        };
        tool.setName("edit_file");
        tool.setDescription("Edit a file");
        tool.setParameters(List.of());
        return tool;
    }
}
