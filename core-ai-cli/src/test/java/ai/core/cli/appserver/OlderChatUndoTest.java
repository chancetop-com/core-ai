package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.llm.LLMProvider;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.FileSessionPersistence;
import ai.core.session.InProcessAgentSession;
import ai.core.session.SessionLoad;
import ai.core.session.SessionLoads;
import ai.core.session.transcript.CommittedContextLog;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The desktop takes back a turn of a chat whose editor wrote no transcript.
 *
 * @author xander
 */
class OlderChatUndoTest {
    private static final String ID = "acp-old";

    @TempDir
    Path dir;

    @Test
    void keepsTheAnsweredTurnsBeforeIt() {
        olderEditorChat();
        var session = open();
        assertEquals(List.of("q1", "stopped", "q3", "q4"), chat(session));
        session.undo();
        session.close();

        for (int i = 0; i < 2; i++) {
            session = open();
            assertEquals(List.of("q1", "stopped", "q3"), chat(session));
            session.close();
        }
    }

    /** The stopped question is only in the snapshot, the context log leaves it out. */
    private void olderEditorChat() {
        var agent = agent();
        agent.getMessages().add(Message.of(RoleType.SYSTEM, "system"));
        for (var turn : List.of("1", "3", "4")) {
            agent.getMessages().add(Message.of(RoleType.USER, "q" + turn));
            agent.getMessages().add(Message.of(RoleType.ASSISTANT, "a" + turn));
        }
        try (var log = LlmContextLogRecorder.attachToAgent(dir, ID, agent, null, false)) {
            log.onStatusChange(StatusChangeEvent.of(ID, SessionStatus.RUNNING));
        }
        agent.getMessages().addAll(3, List.of(Message.of(RoleType.USER, "stopped"), Message.of(RoleType.ASSISTANT, "half an ans")));
        agent.save(ID);
    }

    /** Wires a session from the files the way EngineSessionRegistry.build does. */
    private EngineSession open() {
        var agent = agent();
        agent.restore(ID, ((SessionLoad.Ok) SessionLoads.load(new FileSessionPersistence(dir.toString()), ID)).domain());
        var recorder = new TranscriptRecorder(TranscriptStore.open(dir, ID), new TranscriptMetadata("ws", "test", "cli", () -> "m", null),
                () -> agent.getMessages().size(), null);
        recorder.sessionStart(agent.getMessages(), CommittedContextLog.read(dir, ID));
        var inProcess = new InProcessAgentSession(ID, agent, true, null, false, recorder);
        var session = new EngineSession(ID, agent, inProcess, null, recorder);
        session.setLlmContextLogRecorder(LlmContextLogRecorder.attach(dir, ID, inProcess, recorder, true));
        return session;
    }

    private Agent agent() {
        var agent = Agent.builder().name("test").llmProvider(Mockito.mock(LLMProvider.class)).systemPrompt("system")
                .persistenceProvider(new FileSessionPersistence(dir.toString())).build();
        agent.setExecutionContext(ExecutionContext.builder().sessionId(ID).build());
        return agent;
    }

    private List<String> chat(EngineSession session) {
        return session.visibleRecords().stream().filter(record -> TranscriptKinds.TURN_START.equals(record.kind))
                .map(record -> String.valueOf(record.objects("inputs").getFirst().get("text"))).toList();
    }
}
