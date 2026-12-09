package ai.core.server.session;

import ai.core.agent.Agent;
import ai.core.api.server.session.SessionConfig;
import ai.core.server.knowledge.KnowledgeBaseService;
import ai.core.server.knowledge.KnowledgeChannel;
import ai.core.server.knowledge.KnowledgeRole;
import ai.core.server.knowledge.KnowledgeSearchService;
import ai.core.server.knowledge.tool.KnowledgePinnedLifecycle;
import ai.core.server.knowledge.tool.KnowledgeToolProvider;
import ai.core.server.knowledge.tool.KnowledgeToolScope;
import ai.core.tool.registry.ToolRegistry;
import core.framework.web.exception.BadRequestException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Mounts knowledge spaces on chat sessions: validates the requested spaces against the creating user's live access,
 * registers the in-process knowledge tools and the pinned-document lifecycle on every build path (create from config,
 * create from agent, rebuild). The services are installed by KnowledgeModule; when the module is absent, mounting is a
 * no-op and a request that asks for spaces is rejected.
 *
 * @author xander
 */
public final class SessionKnowledgeHelper {
    public static final int MAX_SPACES = 5;
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionKnowledgeHelper.class);
    private static volatile KnowledgeToolScope.KnowledgeServices services;

    @SuppressFBWarnings("EI_EXPOSE_STATIC_REP2")
    public static void install(KnowledgeSearchService searchService, KnowledgeBaseService baseService) {
        services = searchService == null ? null : new KnowledgeToolScope.KnowledgeServices(searchService, baseService);
    }

    public static List<String> normalize(List<String> kbIds) {
        if (kbIds == null || kbIds.isEmpty()) return List.of();
        var ids = new LinkedHashSet<String>();
        for (var kbId : kbIds) {
            if (kbId != null && !kbId.isBlank()) ids.add(kbId.strip());
        }
        if (ids.size() > MAX_SPACES) throw new BadRequestException("a session can mount at most " + MAX_SPACES + " knowledge spaces");
        return new ArrayList<>(ids);
    }

    public static void validateConfig(String userId, SessionConfig config) {
        if (config != null && config.knowledgeBaseIds != null) {
            config.knowledgeBaseIds = validate(userId, config.knowledgeBaseIds);
        }
    }

    public static List<String> validate(String userId, List<String> kbIds) {
        var ids = normalize(kbIds);
        if (ids.isEmpty()) return ids;
        var current = services;
        if (current == null) throw new BadRequestException("knowledge spaces are not available on this server");
        for (var kbId : ids) {
            current.baseService().get(userId, kbId, KnowledgeRole.VIEWER, KnowledgeChannel.AGENT);
        }
        return ids;
    }

    public static KnowledgeToolScope attachTools(ToolRegistry registry, SessionConfig config, String userId, String sessionId, String agentId) {
        if (config == null || registry == null || userId == null) return null;
        List<String> ids;
        try {
            ids = normalize(config.knowledgeBaseIds);
        } catch (BadRequestException e) {
            LOGGER.warn("ignoring invalid knowledge mount, sessionId={}, error={}", sessionId, e.getMessage());
            return null;
        }
        var current = services;
        if (ids.isEmpty() || current == null) return null;
        var scope = new KnowledgeToolScope(current, userId, sessionId, agentId, ids);
        registry.registerProvider(new KnowledgeToolProvider(scope));
        return scope;
    }

    public static void attachLifecycle(Agent agent, KnowledgeToolScope scope) {
        if (agent == null || scope == null) return;
        agent.addLifecycle(new KnowledgePinnedLifecycle(scope));
    }

    private SessionKnowledgeHelper() {
    }
}
