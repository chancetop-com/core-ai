package ai.core.session;

import ai.core.agent.AgentPersistence;
import ai.core.agent.NodeStatus;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextMessage;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.transcript.SessionSnapshotReader;
import core.framework.json.JSON;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/**
 * Single entry point for session snapshot reads: it classifies every outcome so the listing, the
 * resume path and the CLI pickers agree on what a file means.
 *
 * @author stephen
 */
public final class SessionLoads {
    public static SessionLoad load(SessionPersistence persistence, String id) {
        try {
            if (!persistence.exists(id)) return new SessionLoad.Missing();
        } catch (IllegalArgumentException e) {
            return new SessionLoad.Corrupt(e.getMessage());
        }
        try {
            var content = persistence.load(id).orElse(null);
            if (content == null) return loadFromLlmLogFallback(persistence, id);
            if (content.isBlank()) return new SessionLoad.Corrupt("empty file");
            var domain = JSON.fromJSON(AgentPersistence.AgentPersistenceDomain.class, content);
            SnapshotVersion.check(domain);
            return new SessionLoad.Ok(domain);
        } catch (UnsupportedSnapshotVersionException e) {
            return new SessionLoad.NewerVersion(e.version());
        } catch (UncheckedIOException e) {
            if (isJsonFailure(e)) return new SessionLoad.Corrupt(e.getMessage());
            return new SessionLoad.IoError(e.getCause());
        } catch (RuntimeException e) {
            return new SessionLoad.Corrupt(e.getMessage());
        }
    }

    private static SessionLoad loadFromLlmLogFallback(SessionPersistence persistence, String id) {
        if (!(persistence instanceof FileSessionPersistence filePersistence)) {
            return new SessionLoad.Missing();
        }
        var dir = filePersistence.directoryPath();
        if (!SessionSnapshotReader.hasReadableLlmLog(dir, id)) {
            return new SessionLoad.Missing();
        }
        var snapshot = SessionSnapshotReader.readLlmLogWithOpenTurn(dir, id);
        var projected = SessionContextProjector.project(
                snapshot.turns(), snapshot.messages(), snapshot.views(),
                snapshot::readBlob, ContextProjectionOptions.forResume());
        var fullHistory = buildFullDisplayHistory(snapshot);
        return new SessionLoad.Ok(AgentPersistence.AgentPersistenceDomain.of(
                projected, fullHistory.isEmpty() ? null : fullHistory, NodeStatus.COMPLETED));
    }

    private static List<Message> buildFullDisplayHistory(SessionSnapshotReader.LlmLogSnapshot snapshot) {
        var eligibleTurnIds = new HashSet<String>();
        for (var turn : snapshot.turns()) {
            if (turn.isEligibleForProjection()) eligibleTurnIds.add(turn.turnId());
        }
        if (eligibleTurnIds.isEmpty()) return List.of();
        var ordered = snapshot.messages().stream()
                .filter(m -> m != null && eligibleTurnIds.contains(m.turnId())
                        && (m.role() == RoleType.USER || m.role() == RoleType.ASSISTANT))
                .sorted(Comparator.comparingLong(SessionContextMessage::seq))
                .toList();
        var history = new ArrayList<Message>(ordered.size());
        for (var entry : ordered) {
            var message = MessageSerializer.fromJson(entry.payloadJson());
            if (message == null) continue;
            if (entry.blobRef() != null && !entry.blobRef().isBlank()) {
                var resolved = snapshot.readBlob(entry.blobRef());
                if (resolved != null) {
                    message.content = new ArrayList<>(MessageSerializer.decodeExternalizedContent(resolved));
                }
            }
            var text = message.getTextContent();
            if (text != null && !text.isBlank()) {
                history.add(Message.of(message.role, text));
            }
        }
        return history;
    }

    private static boolean isJsonFailure(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            var name = cause.getClass().getName();
            if (name.startsWith("com.fasterxml.jackson") || name.startsWith("tools.jackson")) return true;
        }
        return false;
    }

    public static SessionTitle title(SessionPersistence persistence, String id) {
        var load = load(persistence, id);
        return switch (load) {
            case SessionLoad.Ok ok -> new SessionTitle(AgentPersistence.firstUserMessage(ok.domain()), SessionLoadState.OK);
            case SessionLoad.Missing ignored -> new SessionTitle(null, SessionLoadState.MISSING);
            case SessionLoad.Corrupt ignored -> new SessionTitle(null, SessionLoadState.CORRUPT);
            case SessionLoad.NewerVersion ignored -> new SessionTitle(null, SessionLoadState.NEWER_VERSION);
            case SessionLoad.IoError ignored -> new SessionTitle(null, SessionLoadState.IO_ERROR);
        };
    }

    private SessionLoads() {
    }
}
