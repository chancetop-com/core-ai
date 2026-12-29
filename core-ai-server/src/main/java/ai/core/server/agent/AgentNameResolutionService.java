package ai.core.server.agent;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import core.framework.inject.Inject;
import core.framework.util.Strings;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.NotFoundException;

import java.util.ArrayList;
import java.util.List;

/**
 * Resolves a canonical agent name to one runnable or visible agent for the caller.
 *
 * @author stephen
 */
public class AgentNameResolutionService {
    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    PermissionService permissionService;

    public String resolve(String rawName, String callerUserId) {
        if (Strings.isBlank(rawName)) {
            throw new BadRequestException("agent name is required", "INVALID_AGENT_NAME");
        }
        var targetKey = AgentNameKey.normalize(rawName);
        var rows = agentDefinitionStore.findByCanonicalNameKey(targetKey, DefinitionType.AGENT);
        var candidates = new ArrayList<AgentDefinition>();
        for (var definition : rows) {
            if (definition == null) continue;
            if (isForeignFork(definition, callerUserId)) continue;
            boolean ownedEditable = AgentDependencyAccessPolicy.isOwnedEditable(definition, callerUserId);
            if (!ownedEditable && !AgentDependencyAccessPolicy.hasUsablePublishedConfig(definition)) continue;
            var effectiveName = effectiveName(definition, ownedEditable);
            if (!targetKey.equals(AgentNameKey.normalize(effectiveName))) continue;
            if (!permissionService.checkResource(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, definition.id)) {
                continue;
            }
            candidates.add(definition);
        }
        return requireUnique(rawName, candidates).id;
    }

    public AgentDefinition resolveForView(String rawName, String callerUserId) {
        if (Strings.isBlank(rawName)) {
            throw new BadRequestException("agent name is required", "INVALID_AGENT_NAME");
        }
        var targetKey = AgentNameKey.normalize(rawName);
        var rows = agentDefinitionStore.findNameConflicts(targetKey, null, false, callerUserId);
        var candidates = new ArrayList<AgentDefinition>();
        for (var definition : rows) {
            if (definition == null) continue;
            if (isForeignFork(definition, callerUserId)) continue;
            boolean ownedEditable = AgentDependencyAccessPolicy.isOwnedEditable(definition, callerUserId);
            boolean ownedSystem = isOwnedSystemDefault(definition, callerUserId);
            if (!ownedEditable && !ownedSystem && definition.status != AgentStatus.PUBLISHED) continue;
            var effectiveName = effectiveName(definition, ownedEditable);
            if (!targetKey.equals(AgentNameKey.normalize(effectiveName))) continue;
            if (!ownedEditable && !ownedSystem
                && !permissionService.checkResource(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, definition.id)) {
                continue;
            }
            candidates.add(definition);
        }
        return requireUnique(rawName, candidates);
    }

    private boolean isForeignFork(AgentDefinition definition, String callerUserId) {
        return definition.forkedFrom != null
            && (callerUserId == null || !callerUserId.equals(definition.userId));
    }

    private boolean isOwnedSystemDefault(AgentDefinition definition, String callerUserId) {
        return callerUserId != null
            && callerUserId.equals(definition.userId)
            && Boolean.TRUE.equals(definition.systemDefault);
    }

    private String effectiveName(AgentDefinition definition, boolean ownedEditable) {
        if (ownedEditable) return definition.name;
        return definition.publishedName != null ? definition.publishedName : definition.name;
    }

    private AgentDefinition requireUnique(String rawName, List<AgentDefinition> candidates) {
        if (candidates.isEmpty()) {
            throw new NotFoundException("agent not found, name=" + rawName.trim(), "AGENT_NOT_FOUND");
        }
        if (candidates.size() > 1) {
            var ids = candidates.stream().map(candidate -> candidate.id).sorted().toList();
            throw new ConflictException("ambiguous agent name: " + rawName.trim() + ", candidates=" + ids,
                "AMBIGUOUS_AGENT_NAME");
        }
        return candidates.get(0);
    }
}
