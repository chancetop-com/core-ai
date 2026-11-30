package ai.core.server.memory.experiment;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Per-agent experiment configuration: defines HOW memory is injected.
 * Stored in collection "agent_memory_experiment_configs".
 *
 * Four-layer policy:
 *   1. Should Inject  — enabled + injectionProbability (A/B)
 *   2. Which Layers   — enabledLayers
 *   3. Which Memories — topK
 *   4. Ranking        — rankingStrategy
 *
 * @author stephen
 */
public class AgentMemoryExperimentConfig {
    public String id;

    public String agentId;

    // ── Layer 1: Should Inject ──
    public Boolean enabled;

    public Double injectionProbability;

    // ── Layer 2: Which Layers ──
    public List<MemoryLayer> enabledLayers;

    // ── Layer 3: Which Memories ──
    public Integer topK;

    // ── Layer 4: Ranking ──
    public RankingStrategy rankingStrategy;

    // ── Layer 5: How the selected memories are rendered ──
    public InjectionMode injectionMode;

    public ZonedDateTime createdAt;

    public ZonedDateTime updatedAt;
}
