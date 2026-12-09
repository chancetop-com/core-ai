package ai.core.server.knowledge.store;

import java.time.ZonedDateTime;

/**
 * One row of {@code knowledge.search_logs}: who searched what, through which channel, and how many documents came back.
 *
 * @author xander
 */
public record KnowledgeSearchLog(String id, String kbId, String source, String userId, String agentId, String sessionId, String query,
                                 String parsedTerms, int hitCount, String topDocIds, int latencyMs, ZonedDateTime createdAt) {
}
