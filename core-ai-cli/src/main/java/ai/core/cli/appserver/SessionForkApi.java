package ai.core.cli.appserver;

import ai.core.cli.CliAppHelper;
import ai.core.cli.antigravity.AntigravityChats;
import ai.core.session.SessionLock;
import ai.core.session.transcript.LocalSessionForker;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Local app-server RPC handler for {@code session/fork}, preserving workspace trust checks and
 * routing optional initial prompts through {@link SessionRunApi}.
 *
 * @author xander
 */
final class SessionForkApi {
    private static final int MAX_TITLE_LENGTH = 100;

    private final EngineBootstrap bootstrap;
    private final EngineSessionRegistry registry;
    private final SessionRunApi runApi;

    SessionForkApi(EngineBootstrap bootstrap, EngineSessionRegistry registry, SessionRunApi runApi) {
        this.bootstrap = bootstrap;
        this.registry = registry;
        this.runApi = runApi;
    }

    ObjectNode fork(ObjectNode params) {
        registry.intake.requireIdle("forking a session");
        var sourceId = SessionIds.check(Params.requiredText(params, "sessionId"));
        var title = Params.optionalText(params, "title");
        Long upToTurnSeq = params.hasNonNull("upToTurnSeq") ? params.path("upToTurnSeq").asLong() : null;
        var prompt = Params.optionalText(params, "prompt");
        if (prompt != null) {
            bootstrap.requireTrusted("forking a session with an initial prompt");
        }
        var live = registry.find(sourceId);
        var connection = registry.resolveStoredConnection(registry.storedModel(sourceId));
        if (connection != null && AntigravityChats.isAntigravity(connection.provider())) throw EngineSession.notInAntigravity("Forking");
        if (live != null) {
            live.save();
        } else if (!bootstrap.sessionPersistence.exists(sourceId)) {
            throw RpcException.business("SESSION_NOT_FOUND", "session not found: " + sourceId, "sessionId", sourceId);
        }

        var forkResult = createForkedSession(sourceId, upToTurnSeq);
        var resolvedTitle = resolveTitle(title, registry.sessionTitle(sourceId));
        registry.setTitle(forkResult.sessionId(), resolvedTitle);

        var node = Params.object();
        node.put("sessionId", forkResult.sessionId());
        node.put("title", resolvedTitle);
        node.put("forkedFromSessionId", sourceId);
        node.put("forkedTurnSeq", forkResult.forkedTurnSeq());
        node.put("messageCount", forkResult.messageCount());
        node.put("promptDispatched", prompt != null);
        if (prompt != null) {
            var sendParams = Params.object();
            sendParams.put("sessionId", forkResult.sessionId());
            sendParams.put("message", prompt);
            var sendResult = runApi.send(sendParams);
            if (sendResult.has("requestId")) node.put("initialCommandId", sendResult.path("requestId").asText());
            if (sendResult.has("taskRun")) node.set("taskRun", sendResult.get("taskRun"));
        }
        return node;
    }

    private LocalSessionForker.ForkResult createForkedSession(String sourceId, Long upToTurnSeq) {
        for (int attempt = 0; attempt < 3; attempt++) {
            var childId = CliAppHelper.defaultSessionId("cli-");
            var acquire = SessionLock.tryAcquire(bootstrap.sessionsDir, childId, "engine");
            if (!(acquire instanceof SessionLock.AcquireResult.Acquired acquired)) continue;
            try (var _ = acquired.lock()) {
                return LocalSessionForker.fork(bootstrap.sessionsDir, sourceId, childId, upToTurnSeq);
            } catch (IllegalArgumentException e) {
                throw RpcException.invalidParams(e.getMessage(), e);
            }
        }
        throw RpcException.business("SESSION_ID_EXHAUSTED", "could not allocate a unique session id");
    }

    private String resolveTitle(String requestedTitle, String sourceTitle) {
        String raw = requestedTitle != null && !requestedTitle.isBlank()
                ? requestedTitle
                : "Fork of " + (sourceTitle != null && !sourceTitle.isBlank() ? sourceTitle : "Untitled");
        var cleaned = raw.replaceAll("\\s+", " ").trim();
        return cleaned.length() > MAX_TITLE_LENGTH ? cleaned.substring(0, MAX_TITLE_LENGTH) : cleaned;
    }
}
