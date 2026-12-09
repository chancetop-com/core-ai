package ai.core.cli.memory;

import ai.core.agent.Agent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;

/**
 * Decides when a live session may take a new memory snapshot. The snapshot lives in the system
 * message, i.e. the request's absolute prefix, so rewriting it mid-conversation throws away the
 * provider's prefix cache. Refreshes are therefore confined to moments that already rebuild the
 * prefix (compression) or that cost nothing extra (a cold session, the first turn after resume,
 * an idle window longer than the cache TTL). The rest of the time a change only marks the session
 * dirty.
 *
 * @author stephen
 */
final class MemoryRefreshPolicy {
    private static final Logger LOGGER = LoggerFactory.getLogger(MemoryRefreshPolicy.class);
    // Approximates provider prompt-cache TTL; rewriting the system prompt after this idle window avoids extra cache-write cost.
    static final long MEMORY_REFRESH_TTL_SECONDS = 480;

    private final MemoryTriggerService service;
    private final MdMemoryProvider memoryProvider;

    MemoryRefreshPolicy(MemoryTriggerService service, MdMemoryProvider memoryProvider) {
        this.service = service;
        this.memoryProvider = memoryProvider;
    }

    void markAllDirty() {
        for (Agent agent : service.liveAgents()) {
            var state = service.state(agent);
            if (!state.modelRequested.get() && !state.agentBusy.get()) {
                apply(agent, state, "maintenance-cold");
            } else {
                state.memoryDirty.set(true);
            }
        }
    }

    void refreshIfDue(Agent agent) {
        refreshIfDue(agent, Instant.now());
    }

    void refreshIfDue(Agent agent, Instant now) {
        var state = service.existingState(agent);
        if (state == null || !state.memoryDirty.get()) return;
        long elapsedMs = now.toEpochMilli() - state.lastModelRequestEpochMs.get();
        if (elapsedMs < MEMORY_REFRESH_TTL_SECONDS * 1000L && state.modelRequested.get()) return;
        apply(agent, state, "ttl-idle");
    }

    /**
     * A resumed session carries the memory snapshot it was persisted with, while this process seeds its
     * baseline from disk. Compare once, on the first turn, so a snapshot that fell behind disk is
     * refreshed while the prefix is still cold instead of serving stale memory until memory changes again.
     */
    void reconcileLoaded(Agent agent) {
        var state = service.existingState(agent);
        if (state == null || !state.prefixReconciled.compareAndSet(false, true)) return;
        String current = MemorySectionManager.currentMemoriesSection(agent);
        if (current == null) return;
        String disk = MemorySectionManager.memoriesBlock(memoryProvider.load());
        if (MemorySectionManager.fingerprint(current).equals(MemorySectionManager.fingerprint(disk))) return;
        state.loadedMemoryFingerprint.set(MemorySectionManager.fingerprint(current));
        state.memoryDirty.set(true);
    }

    boolean apply(Agent agent, AgentMemoryState state, String reason) {
        String fresh = memoryProvider.load();
        String fp = MemorySectionManager.fingerprint(MemorySectionManager.memoriesBlock(fresh));
        if (fp.equals(state.loadedMemoryFingerprint.get())) {
            state.memoryDirty.set(false);
            return false;
        }
        MemorySectionManager.applyAgentMemorySection(agent, fresh);
        state.loadedMemoryFingerprint.set(fp);
        state.memoryDirty.set(false);
        LOGGER.debug("Memory section applied (reason={}, chars={})", reason, fresh.length());
        return true;
    }
}
