package ai.core.server.web;

import ai.core.api.server.conversation.ConversationForkSessionRequest;
import ai.core.api.server.conversation.ConversationForkSessionResponse;
import ai.core.api.server.session.ForkSessionRequest;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.conversation.ConversationRequestKeys;
import ai.core.server.conversation.ConversationRequestStore;
import ai.core.server.session.SessionRegistry;
import ai.core.server.session.fork.SessionForkService;
import ai.core.utils.JsonUtil;
import core.framework.log.ActionLogContext;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;

import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Handles idempotent remote-desktop conversation forks with agent allowlist enforcement.
 *
 * @author xander
 */
final class ConversationForkHelper {
    private static final String ENTRY_SOURCE = "desktop";

    static ConversationForkSessionResponse fork(Deps deps, String userId, String sessionId,
                                                ConversationForkSessionRequest request) {
        var source = deps.sessionRegistry().requireUserVisible(sessionId, userId);
        boolean detach = Boolean.TRUE.equals(request.detachAgent);
        var effectiveAgentId = resolveEffectiveAgent(deps, userId, source.agentId, request.targetAgentId, detach);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);

        var key = ConversationRequestKeys.requestKey(userId, "fork", sessionId, request.clientRequestId);
        var payloadHash = ConversationRequestKeys.payloadHash(userId, "fork", sessionId, fingerprint(request));
        var existing = existingFork(deps.requestStore(), key, payloadHash);
        if (existing != null) return existing;

        var claimToken = UUID.randomUUID().toString();
        if (deps.requestStore().claim(key, userId, "fork", sessionId, payloadHash, claimToken)
                == ConversationRequestStore.Claim.EXISTS) {
            var raced = existingFork(deps.requestStore(), key, payloadHash);
            if (raced != null) return raced;
            throw new ConflictException("REQUEST_IN_PROGRESS");
        }

        try {
            var response = executeFork(deps, userId, sessionId, request, detach, effectiveAgentId);
            deps.requestStore().succeed(key, claimToken, JsonUtil.toJson(response));
            return response;
        } catch (RuntimeException | Error e) {
            deps.requestStore().fail(key, claimToken, e.getMessage());
            throw e;
        }
    }

    private static String resolveEffectiveAgent(Deps deps, String userId, String sourceAgentId,
                                                String requestedTargetAgentId, boolean detach) {
        if (detach) return null;
        var effectiveAgentId = requestedTargetAgentId != null && !requestedTargetAgentId.isBlank()
                ? deps.personalAssistantService().resolve(requestedTargetAgentId.trim(), userId)
                : sourceAgentId;
        if (effectiveAgentId != null && !effectiveAgentId.isBlank() && !deps.agentAllowed().test(effectiveAgentId)) {
            throw new ForbiddenException("direct conversation is not enabled for this agent");
        }
        return effectiveAgentId;
    }

    private static ConversationForkSessionResponse executeFork(Deps deps, String userId, String sessionId,
                                                               ConversationForkSessionRequest request,
                                                               boolean detach, String effectiveAgentId) {
        var forkRequest = new ForkSessionRequest();
        forkRequest.upToMessageSeq = request.upToMessageSeq;
        forkRequest.targetAgentId = request.targetAgentId;
        forkRequest.detachAgent = request.detachAgent;
        forkRequest.source = ENTRY_SOURCE;
        forkRequest.title = request.title;
        forkRequest.prompt = request.prompt;
        var result = deps.sessionForkService().fork(new SessionForkService.ForkCommand(
                sessionId, userId, null, ENTRY_SOURCE, null, forkRequest, true));

        var response = new ConversationForkSessionResponse();
        response.sessionId = result.sessionId;
        response.agentId = detach ? null : effectiveAgentId;
        response.agentName = detach ? null : deps.agentNameResolver().apply(effectiveAgentId);
        response.title = result.title;
        response.forkedFromSessionId = result.forkedFromSessionId;
        response.forkedFromMessageSeq = result.forkedFromMessageSeq;
        response.truncatedActiveTurn = result.truncatedActiveTurn;
        response.promptDispatched = result.promptDispatched;
        response.initialCommandId = result.initialCommandId;
        response.created = Boolean.TRUE;
        response.requestStatus = ConversationRequestStore.STATUS_READY;
        return response;
    }

    private static ConversationForkSessionResponse existingFork(ConversationRequestStore store,
                                                                String key, String payloadHash) {
        var receipt = store.find(key).orElse(null);
        if (receipt == null) return null;
        if (!payloadHash.equals(receipt.payloadHash())) throw new ConflictException("IDEMPOTENCY_CONFLICT");
        return switch (receipt.status()) {
            case ConversationRequestStore.STATUS_READY -> {
                var response = JsonUtil.fromJson(ConversationForkSessionResponse.class, receipt.responseJson());
                response.created = Boolean.FALSE;
                yield response;
            }
            case ConversationRequestStore.STATUS_PENDING -> throw new ConflictException("REQUEST_IN_PROGRESS");
            default -> throw new ConflictException("REQUEST_FAILED: " + receipt.errorMessage());
        };
    }

    private static String fingerprint(ConversationForkSessionRequest request) {
        return String.join("\u0000",
                request.upToMessageSeq != null ? request.upToMessageSeq.toString() : "",
                request.targetAgentId != null ? request.targetAgentId : "",
                String.valueOf(Boolean.TRUE.equals(request.detachAgent)),
                request.title != null ? request.title : "",
                request.prompt != null ? request.prompt : "");
    }

    private ConversationForkHelper() {
    }

    record Deps(SessionRegistry sessionRegistry, PersonalAssistantService personalAssistantService,
                ConversationRequestStore requestStore, SessionForkService sessionForkService,
                Predicate<String> agentAllowed, Function<String, String> agentNameResolver) { }
}
