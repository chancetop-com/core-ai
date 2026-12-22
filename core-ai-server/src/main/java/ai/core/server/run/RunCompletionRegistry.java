package ai.core.server.run;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author Lim Chen
 */
public class RunCompletionRegistry {
    private final Map<String, CompletableFuture<Void>> pending = new ConcurrentHashMap<>();

    public CompletableFuture<Void> register(String runId) {
        return pending.computeIfAbsent(runId, ignored -> new CompletableFuture<>());
    }

    public CompletableFuture<Void> future(String runId) {
        return pending.get(runId);
    }

    public void complete(String runId) {
        var signal = pending.remove(runId);
        if (signal != null) signal.complete(null);
    }
}
