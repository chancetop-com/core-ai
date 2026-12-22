package ai.core.server.run;

import ai.core.server.messaging.SessionOwnershipRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * @author Lim Chen
 */
public class RunCompletionRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(RunCompletionRegistry.class);
    private static final int RENEW_SECONDS = 30;

    private final Map<String, Signal> pending = new ConcurrentHashMap<>();

    public CompletableFuture<Void> register(String runId) {
        return pending.computeIfAbsent(runId, ignored -> new Signal()).done;
    }

    CompletableFuture<Void> route(String runId, SessionOwnershipRegistry owners, ScheduledExecutorService scheduler) {
        var done = register(runId);
        if (owners == null) return done;
        if (!owners.claimOrRenew(runId)) {
            LOGGER.warn("unable to register run owner, runId={}", runId);
            return done;
        }
        try {
            var lease = scheduler.scheduleAtFixedRate(() -> owners.renew(runId), RENEW_SECONDS, RENEW_SECONDS, TimeUnit.SECONDS);
            done.whenComplete((ignored, error) -> {
                lease.cancel(false);
                owners.release(runId);
            });
            return done;
        } catch (RuntimeException e) {
            owners.release(runId);
            throw e;
        }
    }

    public CompletableFuture<Void> future(String runId) {
        var signal = pending.get(runId);
        return signal == null ? null : signal.done;
    }

    public void complete(String runId) {
        completeAfter(runId, () -> { });
    }

    void completeAfter(String runId, Runnable transition) {
        var signal = pending.get(runId);
        boolean notify = signal != null && signal.finishing.compareAndSet(false, true);
        try {
            transition.run();
        } finally {
            if (notify && pending.remove(runId, signal)) signal.done.complete(null);
        }
    }

    private static final class Signal {
        private final CompletableFuture<Void> done = new CompletableFuture<>();
        private final AtomicBoolean finishing = new AtomicBoolean();
    }
}
