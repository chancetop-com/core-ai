package ai.core.server.agent;

import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentStatus;
import core.framework.util.Strings;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;

/**
 * Platform-global uniqueness guard for canonical agent names: every non-fork definition reserves its
 * normalized draft name and, once published, its normalized published name.
 *
 * @author stephen
 */
public final class AgentNameUniqueness {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentNameUniqueness.class);
    public static final String ERROR_CODE = "AGENT_NAME_CONFLICT";

    public static void requireAvailable(AgentDefinitionStore store, String targetName, String excludeId,
                                        String userId, String operation) {
        if (Strings.isBlank(targetName)) {
            throw new BadRequestException("agent name is required", "INVALID_AGENT_NAME");
        }
        if (!conflicts(store, targetName, excludeId, true, null).isEmpty()) {
            LOGGER.warn("agent name conflict, userId={}, nameKey={}, operation={}",
                userId, AgentNameKey.normalize(targetName), operation);
            throw new ConflictException("agent name is already in use: " + targetName, ERROR_CODE);
        }
    }

    public static void requireRenameAvailable(AgentDefinitionStore store, AgentDefinition entity, String requestedName,
                                              String userId) {
        if (Strings.isBlank(requestedName)) {
            throw new BadRequestException("agent name is required", "INVALID_AGENT_NAME");
        }
        if (entity.forkedFrom == null
            && !AgentNameKey.normalize(requestedName).equals(AgentNameKey.normalize(entity.name))) {
            requireAvailable(store, requestedName, entity.id, userId, "update");
        }
    }

    /** Import and fork naming treat every record, including private forks, as occupied. */
    public static boolean isAvailable(AgentDefinitionStore store, String targetName) {
        return conflicts(store, targetName, null, true, null).isEmpty();
    }

    /** Fork naming avoids global non-fork records and the owner's own records; other users' forks do not reserve names. */
    public static boolean isForkNameAvailable(AgentDefinitionStore store, String targetName, String ownerUserId) {
        return conflicts(store, targetName, null, false, ownerUserId).isEmpty();
    }

    static List<AgentDefinition> conflicts(AgentDefinitionStore store, String targetName, String excludeId,
                                           boolean includeForks, String ownerUserId) {
        var key = AgentNameKey.normalize(targetName);
        if (key.isEmpty()) return List.of();
        var candidates = store.findNameConflicts(key, excludeId, includeForks, ownerUserId);
        if (candidates == null || candidates.isEmpty()) return List.of();
        return candidates.stream()
            .filter(def -> def != null
                && (excludeId == null || !Objects.equals(excludeId, def.id))
                && (includeForks || def.forkedFrom == null || Objects.equals(ownerUserId, def.userId))
                && reserves(def, key))
            .toList();
    }

    private static boolean reserves(AgentDefinition definition, String key) {
        if (key.equals(AgentNameKey.normalize(definition.name))) return true;
        return definition.status == AgentStatus.PUBLISHED
            && definition.publishedName != null
            && key.equals(AgentNameKey.normalize(definition.publishedName));
    }

    private AgentNameUniqueness() {
    }
}
