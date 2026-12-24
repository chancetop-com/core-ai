package ai.core.server.session;

import ai.core.agent.Agent;
import ai.core.api.server.agent.AgentKnowledgeConfigView;
import ai.core.api.server.session.SessionConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentKnowledgeConfig;
import ai.core.server.domain.ChatSession;
import ai.core.server.knowledge.KnowledgeBaseService;
import ai.core.server.knowledge.KnowledgeChannel;
import ai.core.server.knowledge.KnowledgeProposalService;
import ai.core.server.knowledge.KnowledgeRole;
import ai.core.server.knowledge.KnowledgeSearchService;
import ai.core.server.knowledge.KnowledgeValues;
import ai.core.server.knowledge.tool.KnowledgePinnedLifecycle;
import ai.core.server.knowledge.tool.KnowledgeToolProvider;
import ai.core.server.knowledge.tool.KnowledgeToolScope;
import ai.core.tool.registry.ToolRegistry;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Mounts knowledge spaces on chat sessions and enforces knowledge security boundaries across session creation,
 * agent publishing, session continuation/rebuild sealing, and non-interactive fail-closed paths.
 *
 * @author xander
 */
public final class SessionKnowledgeHelper {
    public static final int MAX_SPACES = 5;
    private static final Set<String> INTERACTIVE_SOURCES = Set.of("chat", "desktop", "test");
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionKnowledgeHelper.class);
    private static volatile KnowledgeToolScope.KnowledgeServices services;

    @SuppressFBWarnings("EI_EXPOSE_STATIC_REP2")
    public static void install(KnowledgeSearchService searchService, KnowledgeBaseService baseService) {
        install(searchService, baseService, null);
    }

    @SuppressFBWarnings("EI_EXPOSE_STATIC_REP2")
    public static void install(KnowledgeSearchService searchService, KnowledgeBaseService baseService,
                               KnowledgeProposalService proposalService) {
        services = searchService == null && baseService == null
            ? null
            : new KnowledgeToolScope.KnowledgeServices(searchService, baseService, proposalService);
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

    public static List<AgentKnowledgeConfig> resolveFromConfig(SessionConfig config) {
        if (config == null) return List.of();
        var byId = new LinkedHashMap<String, AgentKnowledgeConfig>();
        if (config.knowledgeConfig != null) {
            for (var view : config.knowledgeConfig) {
                if (view == null || view.knowledgeBaseId == null || view.knowledgeBaseId.isBlank()) continue;
                var id = view.knowledgeBaseId.strip();
                var entry = new AgentKnowledgeConfig();
                entry.knowledgeBaseId = id;
                entry.allowPropose = Boolean.TRUE.equals(view.allowPropose);
                byId.put(id, entry);
            }
        }
        if (config.knowledgeBaseIds != null) {
            for (var raw : config.knowledgeBaseIds) {
                if (raw == null || raw.isBlank()) continue;
                var id = raw.strip();
                byId.computeIfAbsent(id, k -> {
                    var entry = new AgentKnowledgeConfig();
                    entry.knowledgeBaseId = k;
                    entry.allowPropose = Boolean.FALSE;
                    return entry;
                });
            }
        }
        if (byId.size() > MAX_SPACES) throw new BadRequestException("a session can mount at most " + MAX_SPACES + " knowledge spaces");
        return new ArrayList<>(byId.values());
    }

    public static List<AgentKnowledgeConfig> effectiveAgentConfig(AgentDefinition definition) {
        if (definition == null) return List.of();
        var source = definition.publishedConfig != null ? definition.publishedConfig.knowledgeConfig : definition.knowledgeConfig;
        return source == null ? List.of() : source;
    }

    public static boolean hasKnowledge(AgentDefinition definition) {
        if (definition == null) return false;
        if (definition.publishedConfig != null) {
            return definition.publishedConfig.knowledgeConfig != null && !definition.publishedConfig.knowledgeConfig.isEmpty();
        }
        return definition.knowledgeConfig != null && !definition.knowledgeConfig.isEmpty();
    }

    public static List<AgentKnowledgeConfig> mergeSessionKnowledge(AgentDefinition definition, SessionConfig config,
                                                                   SessionConfig overrides) {
        var overrideConfigs = resolveFromConfig(overrides);
        var resolved = !overrideConfigs.isEmpty() ? overrideConfigs : effectiveAgentConfig(definition);
        if (config != null && !resolved.isEmpty()) {
            config.knowledgeConfig = toViews(resolved);
            config.knowledgeBaseIds = resolved.stream().map(c -> c.knowledgeBaseId).toList();
        }
        return resolved;
    }

    public static void applySnapshotKnowledge(SessionConfig config, SessionState state, List<AgentKnowledgeConfig> snapshotConfig) {
        if (config == null) return;
        var stateConfigs = state != null ? resolveFromConfig(state.config) : List.<AgentKnowledgeConfig>of();
        var resolved = !stateConfigs.isEmpty() ? stateConfigs : snapshotConfig == null ? List.<AgentKnowledgeConfig>of() : snapshotConfig;
        if (!resolved.isEmpty()) {
            config.knowledgeConfig = toViews(resolved);
            config.knowledgeBaseIds = resolved.stream().map(c -> c.knowledgeBaseId).toList();
        }
    }

    public static void populateStateFromMeta(SessionState state, ChatSession meta) {
        if (state == null || meta == null || meta.knowledgeConfig == null || meta.knowledgeConfig.isEmpty()) return;
        if (state.config == null) state.config = new SessionConfig();
        state.config.knowledgeConfig = toViews(meta.knowledgeConfig);
        state.config.knowledgeBaseIds = meta.knowledgeConfig.stream().map(c -> c.knowledgeBaseId).toList();
    }

    public static void validateConfig(String userId, SessionConfig config) {
        if (config == null) return;
        var resolved = resolveFromConfig(config);
        if (resolved.isEmpty()) return;
        validateAccess(userId, resolved, KnowledgeChannel.AGENT);
        config.knowledgeConfig = toViews(resolved);
        config.knowledgeBaseIds = resolved.stream().map(c -> c.knowledgeBaseId).toList();
    }

    public static void validateAgentKnowledge(String userId, List<AgentKnowledgeConfig> configs) {
        if (configs == null || configs.isEmpty()) return;
        if (configs.size() > MAX_SPACES) {
            throw new BadRequestException("an agent can mount at most " + MAX_SPACES + " knowledge spaces");
        }
        validateAccess(userId, configs, KnowledgeChannel.WEB);
    }

    public static void requireAllPublicForPublish(AgentDefinition entity, String userId) {
        if (entity == null || entity.knowledgeConfig == null || entity.knowledgeConfig.isEmpty()) return;
        if (entity.forkedFrom != null && !entity.forkedFrom.isBlank()) return;
        var current = services;
        if (current == null || current.baseService() == null) {
            throw new BadRequestException("knowledge spaces are not available on this server");
        }
        for (var entry : entity.knowledgeConfig) {
            if (entry == null || entry.knowledgeBaseId == null || entry.knowledgeBaseId.isBlank()) continue;
            var access = current.baseService().get(userId, entry.knowledgeBaseId.strip(), KnowledgeRole.VIEWER, KnowledgeChannel.WEB);
            if (!KnowledgeValues.BASE_ACTIVE.equals(access.base().status)
                || !KnowledgeValues.VISIBILITY_PUBLIC.equals(access.base().visibility)) {
                throw new BadRequestException("published agents can only mount active PUBLIC knowledge spaces, kbId="
                    + entry.knowledgeBaseId);
            }
        }
    }

    public static List<String> collectAllKnowledgeBaseIds(ChatSession meta) {
        if (meta == null) return List.of();
        var ids = new LinkedHashSet<String>();
        if (meta.knowledgeConfig != null) {
            for (var entry : meta.knowledgeConfig) {
                if (entry != null && entry.knowledgeBaseId != null && !entry.knowledgeBaseId.isBlank()) {
                    ids.add(entry.knowledgeBaseId.strip());
                }
            }
        }
        if (meta.inheritedKnowledgeBaseIds != null) {
            for (var id : meta.inheritedKnowledgeBaseIds) {
                if (id != null && !id.isBlank()) ids.add(id.strip());
            }
        }
        return ids.isEmpty() ? List.of() : new ArrayList<>(ids);
    }

    public static boolean hasAnyKnowledge(ChatSession meta) {
        return !collectAllKnowledgeBaseIds(meta).isEmpty();
    }

    public static void requireSessionNotSealed(String userId, ChatSession meta) {
        var kbIds = collectAllKnowledgeBaseIds(meta);
        if (kbIds.isEmpty()) return;
        var current = services;
        if (current == null || current.baseService() == null) {
            throw new ForbiddenException("this session is sealed because knowledge spaces are unavailable; start a new chat");
        }
        for (var kbId : kbIds) {
            KnowledgeBaseService.Access access;
            try {
                access = current.baseService().get(userId, kbId, KnowledgeRole.VIEWER, KnowledgeChannel.AGENT);
            } catch (BadRequestException | ForbiddenException | NotFoundException e) {
                throw sealedException(e);
            }
            if (!KnowledgeValues.BASE_ACTIVE.equals(access.base().status)) {
                throw sealedException();
            }
        }
    }

    public static void requireNoKnowledgeForRun(AgentDefinition definition) {
        if (hasKnowledge(definition)) {
            throw new IllegalArgumentException("agents with mounted knowledge spaces are only supported in interactive chat sessions");
        }
    }

    public static void requireNoKnowledgeOnSession(ChatSession meta) {
        if (hasAnyKnowledge(meta)) {
            throw new ForbiddenException("sessions with mounted knowledge spaces are only supported in interactive chat");
        }
    }

    public static List<String> validate(String userId, List<String> kbIds) {
        var ids = normalize(kbIds);
        if (ids.isEmpty()) return ids;
        var configs = ids.stream().map(id -> {
            var entry = new AgentKnowledgeConfig();
            entry.knowledgeBaseId = id;
            entry.allowPropose = Boolean.FALSE;
            return entry;
        }).toList();
        validateAccess(userId, configs, KnowledgeChannel.AGENT);
        return ids;
    }

    public static void validateDomainConfigs(String userId, List<AgentKnowledgeConfig> configs) {
        if (configs == null || configs.isEmpty()) return;
        validateAccess(userId, configs, KnowledgeChannel.AGENT);
    }

    public static void validateSessionMount(String userId, String source, List<AgentKnowledgeConfig> configs) {
        if (configs == null || configs.isEmpty()) return;
        if (source != null && !source.isBlank() && !INTERACTIVE_SOURCES.contains(source.trim().toLowerCase(Locale.ROOT))) {
            throw new ForbiddenException("agents with mounted knowledge spaces are only supported in interactive chat sessions, source=" + source);
        }
        validateAccess(userId, configs, KnowledgeChannel.AGENT);
    }

    public static KnowledgeToolScope attachTools(ToolRegistry registry, SessionConfig config, String userId, String sessionId, String agentId) {
        if (config == null || registry == null || userId == null) return null;
        List<AgentKnowledgeConfig> resolved;
        try {
            resolved = resolveFromConfig(config);
        } catch (BadRequestException e) {
            LOGGER.warn("ignoring invalid knowledge mount, sessionId={}, error={}", sessionId, e.getMessage());
            return null;
        }
        var current = services;
        if (resolved.isEmpty() || current == null) return null;
        var ids = resolved.stream().map(c -> c.knowledgeBaseId).toList();
        Set<String> proposeIds = new LinkedHashSet<>();
        for (var entry : resolved) {
            if (Boolean.TRUE.equals(entry.allowPropose)) proposeIds.add(entry.knowledgeBaseId);
        }
        var scope = new KnowledgeToolScope(current, userId, sessionId, agentId, ids, proposeIds);
        registry.registerProvider(new KnowledgeToolProvider(scope));
        return scope;
    }

    public static void attachLifecycle(Agent agent, KnowledgeToolScope scope) {
        if (agent == null || scope == null) return;
        agent.addLifecycle(new KnowledgePinnedLifecycle(scope));
    }

    public static List<AgentKnowledgeConfigView> toViews(List<AgentKnowledgeConfig> configs) {
        if (configs == null || configs.isEmpty()) return null;
        return configs.stream().map(c -> {
            var view = new AgentKnowledgeConfigView();
            view.knowledgeBaseId = c.knowledgeBaseId;
            view.allowPropose = Boolean.TRUE.equals(c.allowPropose);
            return view;
        }).toList();
    }

    private static void validateAccess(String userId, List<AgentKnowledgeConfig> configs, KnowledgeChannel channel) {
        var current = services;
        if (current == null || current.baseService() == null) {
            throw new BadRequestException("knowledge spaces are not available on this server");
        }
        for (var entry : configs) {
            if (entry == null || entry.knowledgeBaseId == null || entry.knowledgeBaseId.isBlank()) {
                throw new BadRequestException("knowledge_base_id is required");
            }
            var access = current.baseService().get(userId, entry.knowledgeBaseId.strip(), KnowledgeRole.VIEWER, channel);
            if (!KnowledgeValues.BASE_ACTIVE.equals(access.base().status)) {
                throw new BadRequestException("knowledge space is archived, id=" + entry.knowledgeBaseId);
            }
        }
    }

    private static ForbiddenException sealedException() {
        return new ForbiddenException("this session is sealed because access to a mounted knowledge space was revoked or removed; please start a new chat");
    }

    private static ForbiddenException sealedException(Throwable cause) {
        return new ForbiddenException("this session is sealed because access to a mounted knowledge space was revoked or removed; please start a new chat",
            "SESSION_SEALED", cause);
    }

    private SessionKnowledgeHelper() {
    }
}
