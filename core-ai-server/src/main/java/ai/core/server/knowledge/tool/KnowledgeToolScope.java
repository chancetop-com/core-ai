package ai.core.server.knowledge.tool;

import ai.core.server.knowledge.KnowledgeBaseService;
import ai.core.server.knowledge.KnowledgeChannel;
import ai.core.server.knowledge.KnowledgeProposalService;
import ai.core.server.knowledge.KnowledgeRole;
import ai.core.server.knowledge.KnowledgeSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The spaces mounted on one chat session and the user they are read as. Every tool call resolves spaces through
 * {@link #accessible()}, which re-checks live access, so a revoked membership takes effect on the next call.
 *
 * @author xander
 */
public final class KnowledgeToolScope {
    private static final Logger LOGGER = LoggerFactory.getLogger(KnowledgeToolScope.class);

    final KnowledgeSearchService searchService;
    final KnowledgeBaseService baseService;
    final KnowledgeProposalService proposalService;
    final String userId;
    final String sessionId;
    final String agentId;
    final List<String> kbIds;
    final Set<String> proposeKbIds;

    public KnowledgeToolScope(KnowledgeServices services, String userId, String sessionId, String agentId, List<String> kbIds) {
        this(services, userId, sessionId, agentId, kbIds, Set.of());
    }

    public KnowledgeToolScope(KnowledgeServices services, String userId, String sessionId, String agentId, List<String> kbIds,
                              Set<String> proposeKbIds) {
        this.searchService = services.searchService();
        this.baseService = services.baseService();
        this.proposalService = services.proposalService();
        this.userId = userId;
        this.sessionId = sessionId;
        this.agentId = agentId;
        this.kbIds = List.copyOf(kbIds);
        this.proposeKbIds = proposeKbIds == null ? Set.of() : Set.copyOf(proposeKbIds);
    }

    public List<String> kbIds() {
        return kbIds;
    }

    public Set<String> proposeKbIds() {
        return proposeKbIds;
    }

    public boolean canPropose(String kbId) {
        return kbId != null && proposeKbIds.contains(kbId);
    }

    List<KnowledgeBaseService.Access> accessible() {
        var result = new ArrayList<KnowledgeBaseService.Access>(kbIds.size());
        for (var kbId : kbIds) {
            try {
                result.add(baseService.get(userId, kbId, KnowledgeRole.VIEWER, KnowledgeChannel.AGENT));
            } catch (RuntimeException e) {
                LOGGER.debug("knowledge space no longer accessible, kbId={}", kbId, e);
            }
        }
        return result;
    }

    KnowledgeBaseService.Access resolve(String ref, List<KnowledgeBaseService.Access> accessible) {
        if (ref == null || ref.isBlank()) return null;
        var value = ref.strip();
        for (var access : accessible) {
            if (access.base().id.equals(value)) return access;
        }
        KnowledgeBaseService.Access match = null;
        for (var access : accessible) {
            if (access.base().name != null && access.base().name.strip().toLowerCase(Locale.ROOT).equals(value.toLowerCase(Locale.ROOT))) {
                if (match != null) throw new IllegalArgumentException("space name is ambiguous, pass the space id: " + ref);
                match = access;
            }
        }
        if (match == null) throw new IllegalArgumentException("space is not mounted on this session or no longer accessible: " + ref);
        return match;
    }

    public record KnowledgeServices(KnowledgeSearchService searchService, KnowledgeBaseService baseService,
                                    KnowledgeProposalService proposalService) {
        public KnowledgeServices(KnowledgeSearchService searchService, KnowledgeBaseService baseService) {
            this(searchService, baseService, null);
        }
    }
}
