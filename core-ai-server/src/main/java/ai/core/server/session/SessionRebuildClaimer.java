package ai.core.server.session;

import ai.core.session.InProcessAgentSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.BiConsumer;

/**
 * Rebuilds a session on demand with balanced live-session budget acquisition and ownership claim.
 *
 * @author xander
 */
final class SessionRebuildClaimer {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionRebuildClaimer.class);

    static InProcessAgentSession rebuildAndClaim(String sessionId, SessionState effectiveState, String callerUserId,
                                                 Deps deps) {
        var budgetUserId = effectiveState.userId != null ? effectiveState.userId : callerUserId;
        boolean acquired = acquireBudget(deps.budget(), budgetUserId);
        try {
            var rebuilt = deps.rebuildManager().rebuildSession(sessionId, effectiveState, callerUserId);
            if (rebuilt == null) {
                releaseBudget(deps.budget(), budgetUserId, acquired);
                return null;
            }
            rebuilt.setOnIdle(() -> deps.heartbeat().accept(sessionId, rebuilt));
            if (!deps.helper().claimOrConfirmOwnership(sessionId)) {
                LOGGER.warn("failed to claim rebuilt session ownership, sessionId={}", sessionId);
                rebuilt.close();
                releaseBudget(deps.budget(), budgetUserId, acquired);
                return null;
            }
            deps.runtimeStats().onCreated(sessionId);
            return rebuilt;
        } catch (RuntimeException | Error e) {
            releaseBudget(deps.budget(), budgetUserId, acquired);
            throw e;
        }
    }

    private static boolean acquireBudget(UserSessionBudget budget, String userId) {
        if (budget == null || userId == null) return false;
        budget.acquire(userId);
        return true;
    }

    private static void releaseBudget(UserSessionBudget budget, String userId, boolean acquired) {
        if (acquired && budget != null) budget.release(userId);
    }

    private SessionRebuildClaimer() {
    }

    record Deps(UserSessionBudget budget, SessionRebuildManager rebuildManager, SessionAgentHelper helper,
                SessionRuntimeStats runtimeStats, BiConsumer<String, InProcessAgentSession> heartbeat) { }
}
