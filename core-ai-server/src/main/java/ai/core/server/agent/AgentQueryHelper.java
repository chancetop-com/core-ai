package ai.core.server.agent;

/**
 * Static query/filter helpers extracted from {@link AgentDefinitionService}
 * to keep file length under the checkstyle limit.
 *
 * @author stephen
 */
final class AgentQueryHelper {
    static Boolean myAgentsFilter(String myAgents) {
        if (myAgents == null) return null;
        return "true".equalsIgnoreCase(myAgents) || "1".equals(myAgents);
    }

    static String sortField(String sort) {
        if ("created_at".equals(sort)) return "created_at";
        return "updated_at";
    }

    static String trimToNull(String query) {
        return query == null || query.isBlank() ? null : query.trim();
    }
}
