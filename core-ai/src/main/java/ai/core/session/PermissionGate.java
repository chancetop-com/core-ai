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
import java.util.concurrent.atomic.AtomicBoolean;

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
    private final ConcurrentMap<String, PendingEntry> pending = new ConcurrentHashMap<>();
    private final Object settled = new Object();

    public boolean prepare(String callId) {
        return prepare(callId, null);
    }

    public boolean prepare(String callId, String approvalId) {
        logger.debug("preparing approval future, callId={}", callId);
        synchronized (settled) {
            try {
                while (pending.containsKey(callId)) settled.wait();
            } catch (InterruptedException e) {
                logger.debug("cancelled before the approval was requested, callId={}", callId);
                return false;
            }
            pending.put(callId, new PendingEntry(approvalId));
        }
        return true;
    }

    public ApprovalDecision waitForApproval(String callId, long timeoutMs, CancellationToken parentToken) {
        var outcome = await(callId, timeoutMs, parentToken);
        return outcome.timedOut() ? null : outcome.decision();
    }

    WaitOutcome await(String callId, long timeoutMs, CancellationToken parentToken) {
        var entry = pending.get(callId);
        if (entry == null) {
            logger.error("no prepared future for callId={}, this should not happen", callId);
            return new WaitOutcome(ApprovalDecision.DENY, false, false, false);
        }
        logger.debug("waiting for tool approval, callId={}", callId);
        var childToken = bindCancellation(entry, parentToken);
        try {
            var decision = entry.future.get(timeoutMs, TimeUnit.MILLISECONDS);
            return resolvedOutcome(entry, decision);
        } catch (TimeoutException e) {
            return expire(callId, entry);
        } catch (InterruptedException e) {
            return handleInterrupt(callId, entry);
        } catch (ExecutionException e) {
            logger.error("failed to wait for approval, callId={}", callId, e);
            return new WaitOutcome(ApprovalDecision.DENY, false, false, false);
        } finally {
            synchronized (entry) {
                entry.parentToken = null;
            }
            if (childToken != null) {
                childToken.disconnect();
            }
            release(callId, entry);
        }
    }

    private CancellationToken bindCancellation(PendingEntry entry, CancellationToken parentToken) {
        if (parentToken == null) return null;
        synchronized (entry) {
            entry.parentToken = parentToken;
        }
        var childToken = parentToken.createChild();
        childToken.onCancel(() -> {
            synchronized (entry) {
                if (!entry.future.isDone()) {
                    entry.cancelledByToken.set(true);
                    entry.future.complete(ApprovalDecision.DENY);
                }
            }
        });
        return childToken;
    }

    private WaitOutcome resolvedOutcome(PendingEntry entry, ApprovalDecision decision) {
        synchronized (entry) {
            if (entry.answered.get()) return new WaitOutcome(decision, false, false, true);
            return new WaitOutcome(decision, false, entry.cancelledByToken.get(), false);
        }
    }

    private WaitOutcome expire(String callId, PendingEntry entry) {
        synchronized (entry) {
            if (!entry.future.isDone()) {
                entry.future.cancel(false);
                entry.parentToken = null;
                logger.warn("approval timeout, callId={}", callId);
                return new WaitOutcome(null, true, false, false);
            }
            if (entry.answered.get()) {
                return new WaitOutcome(entry.future.getNow(ApprovalDecision.DENY), false, false, true);
            }
            return new WaitOutcome(ApprovalDecision.DENY, false, entry.cancelledByToken.get(), false);
        }
    }

    private WaitOutcome handleInterrupt(String callId, PendingEntry entry) {
        synchronized (entry) {
            if (entry.answered.get() && entry.future.isDone() && !entry.future.isCancelled()) {
                return new WaitOutcome(entry.future.getNow(ApprovalDecision.DENY), false, false, true);
            }
            if (!entry.future.isDone()) {
                entry.future.cancel(false);
                entry.parentToken = null;
            }
        }
        logger.debug("cancelled while waiting for approval, callId={}", callId);
        Thread.currentThread().interrupt();
        return new WaitOutcome(ApprovalDecision.DENY, false, true, false);
    }

    public void abandon(String callId) {
        logger.debug("approval request was not delivered, callId={}", callId);
        release(callId, null);
    }

    private void release(String callId, PendingEntry expected) {
        synchronized (settled) {
            if (expected == null) {
                pending.remove(callId);
            } else {
                pending.remove(callId, expected);
            }
            settled.notifyAll();
        }
    }

    public void respond(String callId, ApprovalDecision decision) {
        tryRespond(callId, decision, null);
    }

    public boolean tryRespond(String callId, ApprovalDecision decision) {
        return tryRespond(callId, decision, null);
    }

    public boolean tryRespond(String callId, ApprovalDecision decision, String expectedApprovalId) {
        var entry = pending.get(callId);
        if (entry == null) {
            logger.warn("received response for unknown or expired callId, callId={}", callId);
            return false;
        }
        boolean completed = false;
        CancellationToken parentToken = null;
        synchronized (entry) {
            if (expectedApprovalId != null && !expectedApprovalId.equals(entry.approvalId)) {
                logger.warn("received response for stale approvalId, callId={}, expected={}, actual={}",
                        callId, expectedApprovalId, entry.approvalId);
                return false;
            }
            if (!entry.future.isDone()) {
                logger.debug("received tool approval response, callId={}, decision={}", callId, decision);
                entry.answered.set(true);
                completed = entry.future.complete(decision);
                if (completed) {
                    parentToken = entry.parentToken;
                    entry.parentToken = null;
                } else {
                    entry.answered.set(false);
                }
            }
        }
        if (completed && (decision == ApprovalDecision.DENY || decision == ApprovalDecision.DENY_ALWAYS) && parentToken != null) {
            parentToken.cancel();
        }
        return completed;
    }

    record WaitOutcome(ApprovalDecision decision, boolean timedOut, boolean cancelled, boolean answered) {
    }

    private static final class PendingEntry {
        final String approvalId;
        final CompletableFuture<ApprovalDecision> future = new CompletableFuture<>();
        final AtomicBoolean answered = new AtomicBoolean(false);
        final AtomicBoolean cancelledByToken = new AtomicBoolean(false);
        CancellationToken parentToken;

        PendingEntry(String approvalId) {
            this.approvalId = approvalId;
        }
    }
}
