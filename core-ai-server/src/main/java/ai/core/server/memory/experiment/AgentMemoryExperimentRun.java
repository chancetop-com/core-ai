package ai.core.server.memory.experiment;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * Per-run experiment record: captures the policy applied and which memories
 * were injected for a single agent run.
 *
 * Outcome is patched later when feedback arrives.
 *
 * @author stephen
 */
public class AgentMemoryExperimentRun {
    public String id;

    public String agentId;

    public String sessionId;

    public String runId;

    // ── Policy snapshot (what was actually applied) ──
    public Boolean enabled;

    public List<MemoryLayer> enabledLayers;

    public RankingStrategy rankingStrategy;

    public Integer topK;

    public Double injectionProbability;

    public InjectionMode injectionMode;

    public Boolean injectionDecision;

    // ── What was injected ──
    public List<String> injectedMemoryIds;

    public Integer injectedMemoryCount;

    /** layer name → count of memories from that layer */
    public Map<String, Integer> layerBreakdown;

    public Long promptTokens;

    // ── Attribution (per-memory, set later by LLM judge) ──
    public List<MemoryAttribution> attributions;

    // ── Outcome (patched from feedback) ──
    public String outcome;

    public Integer userRating;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
