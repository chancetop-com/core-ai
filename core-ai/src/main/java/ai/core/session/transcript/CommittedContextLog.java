package ai.core.session.transcript;

import ai.core.llm.domain.Message;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextProjector;

import java.nio.file.Path;
import java.util.List;

/**
 * What the context log says about the transcript when a session opens.
 *
 * @param eventSeq   the transcript seq up to which the log holds every finished turn; null when it cannot tell
 * @param unrecorded messages of the turns after that which no transcript recorder saw, because an editor ran them
 * @author xander
 */
public record CommittedContextLog(Long eventSeq, List<Message> unrecorded) {
    public static final CommittedContextLog NONE = new CommittedContextLog(null, List.of());

    public static CommittedContextLog read(Path sessionsDir, String sessionId) {
        if (!SessionSnapshotReader.hasRecoverableLlmLog(sessionsDir, sessionId)) return NONE;
        var snapshot = SessionSnapshotReader.readLlmLog(sessionsDir, sessionId);
        var turns = snapshot.turns().stream().filter(turn -> snapshot.unrecordedTurnIds().contains(turn.turnId())).toList();
        return new CommittedContextLog(snapshot.lastCommittedEventSeq(), SessionContextProjector.project(turns,
                snapshot.messages(), List.of(), snapshot::readBlob, ContextProjectionOptions.forResume()));
    }
}
