package ai.core.server.session;

import ai.core.api.server.session.CompressionEvent;
import ai.core.api.server.session.CustomEvent;
import ai.core.api.server.session.ReasoningCompleteEvent;
import ai.core.api.server.session.SandboxEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.messaging.ChatMessageAttachments;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatMessageServiceTest {
    @Test
    void userMessagePersistsContentAndUpdatesExistingRegistryRow() {
        var service = service();

        service.writeUserMessage("s-1", "hello");

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        assertEquals("s-1", captor.getValue().sessionId);
        assertEquals("user", captor.getValue().role);
        assertEquals("hello", captor.getValue().content);
        assertEquals(1L, captor.getValue().seq);
        verify(service.sessionRegistry).recordUserMessage("s-1", "hello");
    }

    @Test
    void theNoteForTheAgentStaysOutOfTheTitle() {
        var service = service();
        var stored = new ChatMessageAttachments(null, null, null).appendSandboxPaths("describe this", List.of("Video -> /tmp/attachments/clip.mp4"));

        service.writeUserMessage("s-1", stored);

        verify(service.sessionRegistry).recordUserMessage("s-1", "describe this\n\n[Attached: clip.mp4]");
    }

    @Test
    void completedAgentTurnPersistsContentAndUpdatesExistingRegistryRow() {
        var service = service();

        service.listener("s-1").onTurnComplete(TurnCompleteEvent.of("s-1", "done"));

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        assertEquals("agent", captor.getValue().role);
        assertEquals("done", captor.getValue().content);
        verify(service.sessionRegistry).recordAgentMessage("s-1");
    }

    @Test
    void flushPendingTurnSavesWorkFromATurnThatNeverCompleted() {
        var service = service();
        var listener = service.listener("s-1");
        listener.onToolStart(ToolStartEvent.of("s-1", "call-1", "run_bash_command", "{}"));

        // the session is torn down mid-turn: no turn-complete event ever arrives
        service.flushPendingTurn("s-1");

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        assertEquals("agent", captor.getValue().role);
        assertEquals(1, captor.getValue().tools.size());
        assertEquals("run_bash_command", captor.getValue().tools.getFirst().name);
    }

    @Test
    void flushPendingTurnWritesNothingWhenTheTurnAlreadyPersisted() {
        var service = service();
        service.listener("s-1").onTurnComplete(TurnCompleteEvent.of("s-1", "done"));

        service.flushPendingTurn("s-1");

        verify(service.chatMessageStore, times(1)).insertIfAbsent(any(ChatMessage.class));
    }

    @Test
    void completedAgentTurnPersistsLatestSandboxStateForHistoryReload() {
        var service = service();
        var listener = service.listener("s-1");

        listener.onSandbox(SandboxEvent.creating("s-1", "sandbox-1"));
        listener.onSandbox(SandboxEvent.ready("s-1", "sandbox-1", 1108L,
                "sandbox-host", "10.0.65.162", "sandbox-runtime:latest"));
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "done"));

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        var sandbox = captor.getValue().sandbox;
        assertNotNull(sandbox);
        assertEquals("ready", sandbox.sandboxType);
        assertEquals("sandbox-1", sandbox.sandboxId);
        assertEquals("Sandbox is ready", sandbox.message);
        assertEquals(1108L, sandbox.durationMs);
        assertEquals("sandbox-host", sandbox.hostname);
        assertEquals("10.0.65.162", sandbox.ip);
        assertEquals("sandbox-runtime:latest", sandbox.image);
    }

    @Test
    void finishedCompressionIsPersistedWithTheTurnItShortened() {
        var service = service();
        var listener = service.listener("s-1");

        listener.onCompression(CompressionEvent.of("s-1", 16, 16, false));
        listener.onCompression(CompressionEvent.of("s-1", 16, 14, true).withContext(6979, 1200, 8192, 0.8));
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "done"));

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        var compression = captor.getValue().compression;
        assertNotNull(compression);
        assertEquals(16, compression.beforeCount);
        assertEquals(14, compression.afterCount);
        assertEquals(6979, compression.contextTokens);
        assertEquals(1200, compression.afterContextTokens);
        assertEquals(8192, compression.maxContextTokens);
        assertEquals(0.8, compression.triggerThreshold);
    }

    @Test
    void unfinishedCompressionIsNotPersisted() {
        var service = service();
        var listener = service.listener("s-1");

        listener.onCompression(CompressionEvent.of("s-1", 16, 16, false));
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "done"));

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        assertNull(captor.getValue().compression);
    }

    @Test
    void reasoningSectionsAndToolOriginSurviveHistoryReload() {
        var service = service();
        var listener = service.listener("s-1");

        listener.onReasoningComplete(ReasoningCompleteEvent.of("s-1", "first"));
        var second = ReasoningCompleteEvent.of("s-1", "second");
        second.durationMs = 800L;
        listener.onReasoningComplete(second);

        var start = ToolStartEvent.of("s-1", "call-1", "mcp_query", "{\"q\":\"x\"}");
        start.toolType = "mcp";
        listener.onToolStart(start);
        var result = ToolResultEvent.of("s-1", "call-1", "mcp_query", "success", "ok");
        result.toolType = "mcp";
        result.durationMs = 30L;
        listener.onToolResult(result);
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "done"));

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        var message = captor.getValue();
        assertEquals("first\n\nsecond", message.thinking);
        assertNotNull(message.thinkingBlocks);
        assertEquals(2, message.thinkingBlocks.size());
        assertEquals("first", message.thinkingBlocks.getFirst().text);
        assertEquals(800L, message.thinkingBlocks.get(1).durationMs);
        assertEquals("mcp", message.tools.getFirst().toolType);
        assertEquals(30L, message.tools.getFirst().durationMs);
    }

    @Test
    void metadataReadsComeFromDurableRegistry() {
        var service = service();
        var stored = new ChatSession();
        stored.id = "s-1";
        when(service.sessionRegistry.get("s-1")).thenReturn(stored);

        assertSame(stored, service.getSessionMeta("s-1"));
    }

    @Test
    void customEventsAreBufferedAndPersistedWithTheTurn() {
        var service = service();
        var listener = service.listener("s-1");

        listener.onCustomEvent(CustomEvent.of("s-1", "menu_table", "{\"rows\":[]}", "{\"blocks\":[{\"type\":\"divider\"}]}", "call-1"));
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "done"));

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        var events = captor.getValue().events;
        assertNotNull(events);
        assertEquals(1, events.size());
        assertEquals("menu_table", events.getFirst().name);
        assertEquals("{\"rows\":[]}", events.getFirst().data);
        assertEquals("{\"blocks\":[{\"type\":\"divider\"}]}", events.getFirst().card);
        assertEquals("call-1", events.getFirst().callId);
    }

    @Test
    void flushPendingTurnSavesBufferedEventsFromATurnThatNeverCompleted() {
        var service = service();
        var listener = service.listener("s-1");
        listener.onCustomEvent(CustomEvent.of("s-1", "state_update", "{}", null, null));

        service.flushPendingTurn("s-1");

        var captor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(service.chatMessageStore).insertIfAbsent(captor.capture());
        var events = captor.getValue().events;
        assertNotNull(events, "an events-only buffer must not be treated as empty");
        assertEquals("state_update", events.getFirst().name);
    }

    @Test
    void turnConsumesOnlyExecutedInputSeqsAndKeepsQueuedInputForNextTurn() {
        var service = service();
        long seqA = service.writeUserMessageForInput("s-1", "first", "input-a");
        long seqB = service.writeUserMessageForInput("s-1", "queued second", "input-b");

        var currentInputs = new AtomicReference<>(List.of("input-a"));
        var listener = service.listener("s-1", currentInputs::get);
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "reply a"));
        var turnA = service.consumeLastPersistedTurn("s-1");
        assertEquals(List.of(seqA), turnA.userSeqs());
        assertNotNull(turnA.agentSeq());

        currentInputs.set(List.of("input-b"));
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "reply b"));
        var turnB = service.consumeLastPersistedTurn("s-1");
        assertEquals(List.of(seqB), turnB.userSeqs());
        assertNotNull(turnB.agentSeq());
    }

    @Test
    void registryStatsFailureDoesNotClearPersistedAgentSeq() {
        var service = service();
        doThrow(new IllegalStateException("stats update failed")).when(service.sessionRegistry).recordAgentMessage("s-1");
        long userSeq = service.writeUserMessageForInput("s-1", "hello", "input-1");

        var listener = service.listener("s-1", () -> List.of("input-1"));
        listener.onTurnComplete(TurnCompleteEvent.of("s-1", "answer"));

        var turn = service.consumeLastPersistedTurn("s-1");
        assertEquals(List.of(userSeq), turn.userSeqs());
        assertEquals(2L, turn.agentSeq());
    }

    private ChatMessageService service() {
        var service = new ChatMessageService();
        var store = mock(ChatMessageStore.class);
        when(store.latestSeq(anyString())).thenReturn(0L);
        when(store.insertIfAbsent(any(ChatMessage.class))).thenReturn(Boolean.TRUE);
        service.chatMessageStore = store;
        service.sessionRegistry = mock(SessionRegistry.class);
        return service;
    }
}
