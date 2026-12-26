package ai.core.session.transcript;

import ai.core.agent.Agent;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextTurn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Keeps the turn a process was running when it died. Its finished steps are in the context log without a
 * commit, where the next turn would bury them; this commits them and puts them back into the agent.
 *
 * @author xander
 */
public final class InterruptedTurnRecovery {
    private static final Logger LOGGER = LoggerFactory.getLogger(InterruptedTurnRecovery.class);

    /**
     * Must run under the session lock, after the snapshot was restored into the agent and before the
     * transcript opens, which closes the same turn.
     *
     * @return true when a turn was recovered; the host should save the session, its snapshot is behind now
     */
    public static boolean recover(Path sessionsDir, String sessionId, Agent agent) {
        if (!LlmContextLogStore.exists(sessionsDir, sessionId)) return false;
        var snapshot = SessionSnapshotReader.readLlmLogWithOpenTurn(sessionsDir, sessionId);
        if (snapshot.openTurnId() == null) return false;
        var open = snapshot.turns().getLast();
        var transcript = SessionSnapshotReader.readTranscriptRecords(sessionsDir, sessionId);
        // the snapshot may hold turns the log never received; then the commit must not vouch for them
        var behind = isBehind(transcript, snapshot);
        var messages = SessionContextProjector.project(List.of(open), snapshot.messages(), List.of(),
                snapshot::readBlob, ContextProjectionOptions.forResume());
        try (var store = LlmContextLogStore.open(sessionsDir, sessionId)) {
            var cutOff = openTurnStart(transcript);
            if (cutOff == null || !asks(messages, cutOff)) {
                // a turn that an older version stopped without saying so, or that died in an editor
                store.appendTurnRewind(open.turnId());
                return false;
            }
            store.appendTurnCommit(open.turnId(), open.firstLlmSeq(), open.lastLlmSeq(),
                    behind ? null : transcript.getLast().seq, false);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to recover the interrupted turn, sessionId={}", sessionId, e);
            return false;
        }
        // without a snapshot file the agent was rebuilt from this very log, open turn included
        if (Files.notExists(sessionsDir.resolve(sessionId + ".data"))) return true;
        if (!behind) {
            LlmContextLogRecorder.restoreIntoAgent(sessionsDir, sessionId, agent);
            appendDisplayHistory(agent, messages);
        } else if (!isShown(agent, messages)) {
            agent.restoreHistory(messages);
        }
        return true;
    }

    /** The transcript's newest turn when the process died in it, else null. */
    private static TranscriptRecord openTurnStart(List<TranscriptRecord> transcript) {
        TranscriptRecord open = null;
        for (var record : transcript) {
            if (TranscriptKinds.TURN_START.equals(record.kind)) {
                open = record;
            } else if (open != null && ends(record) && Objects.equals(open.turnId, record.turnId)) {
                open = null;
            }
        }
        return open;
    }

    private static boolean asks(List<Message> turn, TranscriptRecord start) {
        var inputs = start.objects("inputs");
        if (inputs == null) return true;
        var requests = inputs.stream().map(input -> input.get("text") != null ? input.get("text") : input.get("text_preview"))
                .filter(Objects::nonNull).map(text -> text.toString().strip()).filter(text -> !text.isEmpty()).toList();
        return requests.isEmpty() || requests.stream().anyMatch(request -> turn.stream().anyMatch(message -> message.role == RoleType.USER
                && message.getJoinedTextContent() != null && message.getJoinedTextContent().contains(request)));
    }

    private static boolean ends(TranscriptRecord record) {
        if (TranscriptKinds.TURN_COMPLETE.equals(record.kind)) return true;
        return TranscriptKinds.ERROR.equals(record.kind) && Boolean.TRUE.equals(record.bool("terminal"));
    }

    private static boolean isBehind(List<TranscriptRecord> transcript, SessionSnapshotReader.LlmLogSnapshot snapshot) {
        // the older conversation was copied into the log right before the open turn, by versions that did not say up to where
        if (snapshot.lastCommittedEventSeq() == null && snapshot.turns().stream().anyMatch(SessionContextTurn::legacyBaseline)) return false;
        long committed = snapshot.lastCommittedEventSeq() == null ? 0 : snapshot.lastCommittedEventSeq();
        var rewinds = TranscriptRewind.of(transcript);
        return transcript.stream()
                .filter(record -> record.seq > committed && TranscriptKinds.TURN_COMPLETE.equals(record.kind))
                .anyMatch(record -> !Boolean.TRUE.equals(record.bool("cancelled")) && !rewinds.covers(record.turnId));
    }

    /** A snapshot saved during the turn already shows it. */
    private static boolean isShown(Agent agent, List<Message> turn) {
        var asked = turn.stream().filter(message -> message.role == RoleType.USER).findFirst().map(Message::getTextContent).orElse(null);
        var latest = agent.getHistory().stream().filter(message -> message.role == RoleType.USER).reduce((first, second) -> second)
                .map(Message::getTextContent).orElse(null);
        return asked == null || asked.equals(latest);
    }

    private static void appendDisplayHistory(Agent agent, List<Message> turn) {
        if (isShown(agent, turn)) return;
        var history = agent.getHistory();
        for (var message : turn) {
            var text = message.getTextContent();
            if (message.role == RoleType.TOOL || text == null || text.isBlank()) continue;
            history.add(Message.of(message.role, text));
        }
    }

    private InterruptedTurnRecovery() {
    }
}
