package ai.core.agent;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.ToolCallDeniedException;
import ai.core.session.TurnPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * @author stephen
 */
final class AgentInterruptionHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentInterruptionHandler.class);

    static boolean shouldInjectMarker(CancelReason reason) {
        return reason == CancelReason.USER_CANCELLED
                || reason == CancelReason.REPLACED
                || reason == CancelReason.TIMEOUT;
    }

    static boolean isInterruptionMarker(Message msg) {
        if (msg.role != RoleType.USER) return false;
        var text = msg.getTextContent();
        if (text == null) return false;
        return text.startsWith("<system-reminder>The previous")
                || text.startsWith("<system-reminder>The user interrupted");
    }

    static CancellationToken getCancellationToken(Agent agent) {
        if (agent.rootToken == null) {
            agent.rootToken = CancellationToken.create();
        }
        return agent.rootToken;
    }

    static void cancel(Agent agent) {
        cancel(agent, CancelReason.USER_CANCELLED);
    }

    static void cancel(Agent agent, CancelReason reason) {
        boolean alreadyCancelled = getCancellationToken(agent).isCancelled();
        getCancellationToken(agent).cancel(reason);
        if (!alreadyCancelled) {
            injectInterruptionMarker(agent, reason);
            persistInterruptionMarkerIfExists(agent);
        }
    }

    /**
     * Marks the interrupted turn without cancelling the root token: injects the interruption
     * marker with the given reason and persists immediately, so the cancelled turn's user
     * message survives even if the process dies before the next save point (e.g. CLI ESC).
     */
    static void persistInterruption(Agent agent, CancelReason reason) {
        if (!shouldInjectMarker(reason)) return;
        injectInterruptionMarker(agent, reason);
        persistInterruptionMarkerIfExists(agent);
    }

    static void injectInterruptionMarker(Agent agent) {
        injectInterruptionMarker(agent, getCancellationToken(agent).getReason());
    }

    static void injectInterruptionMarker(Agent agent, CancelReason reason) {
        if (!shouldInjectMarker(reason)) return;

        var marker = reason == CancelReason.USER_CANCELLED
                ? "<system-reminder>The user interrupted the previous action. Do not continue what you were doing.</system-reminder>"
                : reason == CancelReason.REPLACED
                ? "<system-reminder>The previous turn was replaced by a new request. The results above may be incomplete.</system-reminder>"
                : "<system-reminder>The previous action was cancelled (reason: " + reason.name().toLowerCase(Locale.ENGLISH) + ").</system-reminder>";

        agent.addMessage(Message.of(RoleType.USER, marker));
    }

    static void injectApprovalDeniedMarker(Agent agent, ToolCallDeniedException denied) {
        if (denied == null || denied.reason() == ToolCallDeniedException.Reason.CANCELLED) return;
        var tool = denied.toolName() != null ? denied.toolName() : "a tool";
        var marker = switch (denied.reason()) {
            case UNANSWERED -> "<system-reminder>The previous turn stopped because the approval request for "
                    + tool + " timed out after nobody answered within 5 minutes. The call did not run. "
                    + "If the user asks what happened, briefly explain that the approval timed out; "
                    + "do not blindly repeat the same call without confirming or choosing a simpler approach.</system-reminder>";
            case SAVED_RULE -> "<system-reminder>The previous turn stopped because " + denied.getMessage()
                    + ". The call did not run. Do not repeat the blocked call.</system-reminder>";
            default -> "<system-reminder>The previous turn stopped because approval for "
                    + tool + " was denied. The call did not run. Do not repeat the denied call unless the user asks or grants approval.</system-reminder>";
        };
        agent.addMessage(Message.of(RoleType.USER, marker));
    }

    static void persistInterruptionMarkerIfExists(Agent agent) {
        if (!agent.hasPersistenceProvider()) return;
        if (!agent.hasUserMessage()) return;
        var sessionId = agent.getExecutionContext().getSessionId();
        if (sessionId != null) {
            TurnPersistence.save(agent, sessionId, LOGGER, "interruption marker");
        }
    }

    private AgentInterruptionHandler() {
    }
}
