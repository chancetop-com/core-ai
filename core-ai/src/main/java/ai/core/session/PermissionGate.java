package ai.core.session;

import ai.core.agent.CancellationToken;
import ai.core.api.server.session.ApprovalDecision;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Parks a tool call until its approval is answered. Some providers number call ids per conversation, so
 * two subagents can ask under the same id: {@code prepare} holds the later one back until the earlier one
 * is settled, otherwise the answer to one command would release the other. It returns false when the
 * calling agent was cancelled while it waited. {@code waitForApproval} returns null when nobody answered
 * in time. A request that could not be delivered is given up with {@code abandon}, otherwise its call id stays taken.
 *
 * @author stephen
 */
public class PermissionGate {
    private final Logger logger = LoggerFactory.getLogger(PermissionGate.class);
    private final ConcurrentMap<String, CompletableFuture<ApprovalDecision>> pending = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, CancellationToken> parentTokens = new ConcurrentHashMap<>();
    private final Object settled = new Object();

    public boolean prepare(String callId) {
        logger.debug("preparing approval future, callId={}", callId);
        synchronized (settled) {
            try {
                while (pending.containsKey(callId)) settled.wait();
            } catch (InterruptedException e) {
                logger.debug("cancelled before the approval was requested, callId={}", callId);
                return false;
            }
            pending.put(callId, new CompletableFuture<>());
        }
        return true;
    }

    public ApprovalDecision waitForApproval(String callId, long timeoutMs, CancellationToken parentToken) {
        var future = pending.get(callId);
        if (future == null) {
            logger.error("no prepared future for callId={}, this should not happen", callId);
            return ApprovalDecision.DENY;
        }
        logger.debug("waiting for tool approval, callId={}", callId);
        CancellationToken childToken = null;
        if (parentToken != null) {
            parentTokens.put(callId, parentToken);
            childToken = parentToken.createChild();
            childToken.onCancel(() -> {
                future.complete(ApprovalDecision.DENY);
            });
        }
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            logger.warn("approval timeout, callId={}", callId);
            return null;
        } catch (InterruptedException e) {
            logger.debug("cancelled while waiting for approval, callId={}", callId);
            Thread.currentThread().interrupt();
            return ApprovalDecision.DENY;
        } catch (ExecutionException e) {
            logger.error("failed to wait for approval, callId={}", callId, e);
            return ApprovalDecision.DENY;
        } finally {
            parentTokens.remove(callId);
            if (childToken != null) {
                childToken.disconnect();
            }
            release(callId);
        }
    }

    public void abandon(String callId) {
        logger.debug("approval request was not delivered, callId={}", callId);
        release(callId);
    }

    private void release(String callId) {
        synchronized (settled) {
            pending.remove(callId);
            settled.notifyAll();
        }
    }

    public void respond(String callId, ApprovalDecision decision) {
        var parentToken = parentTokens.remove(callId);
        var future = pending.get(callId);
        if (future != null) {
            logger.debug("received tool approval response, callId={}, decision={}", callId, decision);
            future.complete(decision);
        } else {
            logger.warn("received response for unknown or expired callId, callId={}", callId);
        }
        if ((decision == ApprovalDecision.DENY || decision == ApprovalDecision.DENY_ALWAYS) && parentToken != null) {
            parentToken.cancel();
        }
    }
}
