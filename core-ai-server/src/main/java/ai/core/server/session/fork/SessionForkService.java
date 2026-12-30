package ai.core.server.session.fork;

import ai.core.api.server.session.ForkSessionRequest;
import ai.core.api.server.session.ForkSessionResponse;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentKnowledgeConfig;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.media.BlobSessionMediaStore;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.session.ChatMessageStore;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.server.session.SessionRegistry;
import ai.core.server.session.context.SessionContextPayloadStore;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionContextViewStore;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionLlmMessageStore;
import ai.core.server.session.context.SessionTurnStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Orchestrates durable session forks across immutable context tables, display messages,
 * object-storage blobs/media, idempotency receipts, and same-transaction prompt dispatch.
 *
 * @author xander
 */
public class SessionForkService {
    private static final int MAX_TITLE_LENGTH = 100;

    static SessionForkService withDeps(Deps deps) {
        var service = new SessionForkService();
        service.sessionRegistry = deps.sessionRegistry();
        service.chatSessionStore = deps.chatSessionStore();
        service.chatMessageStore = deps.chatMessageStore();
        service.turnStore = deps.turnStore();
        service.llmMessageStore = deps.llmMessageStore();
        service.viewStore = deps.viewStore();
        service.payloadStore = deps.payloadStore();
        service.mediaStore = deps.mediaStore();
        service.idempotencyStore = deps.idempotencyStore();
        service.pgCommandQueue = deps.pgCommandQueue();
        service.turnStateRegistry = deps.turnStateRegistry();
        service.agentDefinitionStore = deps.agentDefinitionStore();
        service.permissionService = deps.permissionService();
        service.apiUserQuotaService = deps.apiUserQuotaService();
        service.personalAssistantService = deps.personalAssistantService();
        return service;
    }

    private static String computeRequestHash(ForkCommand command) {
        var req = command.request();
        var canonical = String.join("\u0000",
                safe(command.callerUserId()),
                safe(command.sourceSessionId()),
                req.upToMessageSeq != null ? req.upToMessageSeq.toString() : "",
                safe(req.targetAgentId),
                String.valueOf(Boolean.TRUE.equals(req.detachAgent)),
                safe(req.source),
                safe(req.title),
                safe(req.prompt));
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String normalizeTitle(String requestedTitle, String sourceTitle) {
        String raw = requestedTitle != null && !requestedTitle.isBlank()
                ? requestedTitle
                : "Fork of " + (sourceTitle != null && !sourceTitle.isBlank() ? sourceTitle : "Untitled");
        var cleaned = raw.replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) cleaned = "Fork of Untitled";
        return cleaned.length() > MAX_TITLE_LENGTH ? cleaned.substring(0, MAX_TITLE_LENGTH) : cleaned;
    }

    private static String normalizeSource(String requested, String defaultSource) {
        if (requested != null && !requested.isBlank()) return requested.trim();
        return defaultSource != null && !defaultSource.isBlank() ? defaultSource : "chat";
    }

    @Inject
    SessionRegistry sessionRegistry;
    @Inject
    ChatSessionStore chatSessionStore;
    @Inject
    ChatMessageStore chatMessageStore;
    @Inject
    SessionTurnStore turnStore;
    @Inject
    SessionLlmMessageStore llmMessageStore;
    @Inject
    SessionContextViewStore viewStore;
    @Inject
    SessionContextPayloadStore payloadStore;
    @Inject
    BlobSessionMediaStore mediaStore;
    @Inject
    SessionForkIdempotencyStore idempotencyStore;
    @Inject
    PgCommandQueue pgCommandQueue;
    @Inject
    TurnStateRegistry turnStateRegistry;
    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    PermissionService permissionService;
    @Inject
    ApiUserQuotaService apiUserQuotaService;
    @Inject
    PersonalAssistantService personalAssistantService;

    public ForkSessionResponse fork(ForkCommand command) {
        var req = command.request() != null ? command.request() : new ForkSessionRequest();
        validateRequest(req);

        var idempotencyKey = normalizeKey(command.idempotencyKey());
        var requestHash = idempotencyKey != null ? computeRequestHash(command) : null;
        if (idempotencyKey != null) {
            var existing = lookupIdempotency(command.callerUserId(), command.sourceSessionId(), idempotencyKey, requestHash);
            if (existing != null) return existing;
        }

        var source = command.enforceUserVisible()
                ? sessionRegistry.requireUserVisible(command.sourceSessionId(), command.callerUserId())
                : sessionRegistry.requireAccessible(command.sourceSessionId(), command.callerUserId());
        SessionKnowledgeHelper.requireSessionNotSealed(command.callerUserId(), source);
        if (apiUserQuotaService != null) apiUserQuotaService.checkQuota(command.callerUserId());

        var target = resolveTarget(source, req, command);
        var anchorResolver = new SessionForkAnchorResolver(turnStore, chatMessageStore, turnStateRegistry);
        var anchor = anchorResolver.resolve(source, req.upToMessageSeq);
        var plan = new ForkExecutionPlan(command, req, source, target, anchor, idempotencyKey, requestHash);
        return executeCloneAndCommit(plan, anchorResolver);
    }

    private void validateRequest(ForkSessionRequest req) {
        boolean hasTargetAgent = req.targetAgentId != null && !req.targetAgentId.isBlank();
        if (hasTargetAgent && Boolean.TRUE.equals(req.detachAgent)) {
            throw new BadRequestException("target_agent_id and detach_agent cannot both be specified");
        }
        if (req.upToMessageSeq != null && req.upToMessageSeq <= 0) {
            throw new BadRequestException("up_to_message_seq must be positive");
        }
    }

    private TargetResolution resolveTarget(ChatSession source, ForkSessionRequest req, ForkCommand command) {
        boolean explicitTarget = req.targetAgentId != null && !req.targetAgentId.isBlank();
        boolean detach = Boolean.TRUE.equals(req.detachAgent)
                || !explicitTarget && ChatSession.isDetachedNoTools(source);
        String resolvedAgentId = null;
        AgentDefinition executableTarget = null;
        if (!detach) {
            var requestedAgent = explicitTarget
                    ? personalAssistantService.resolve(req.targetAgentId.trim(), command.callerUserId())
                    : source.agentId;
            resolvedAgentId = requestedAgent;
            if (resolvedAgentId != null && !resolvedAgentId.isBlank()) {
                var targetId = resolvedAgentId;
                permissionService.check(command.callerUserId(), PermissionService.RESOURCE_TYPE_AGENT, targetId);
                var def = agentDefinitionStore.get(targetId)
                        .orElseThrow(() -> new NotFoundException("target agent not found, agentId=" + targetId));
                try {
                    executableTarget = AgentDependencyAccessPolicy.executableSessionAgent(def, command.callerUserId());
                } catch (IllegalArgumentException e) {
                    throw new ForbiddenException("target agent is unavailable for this user", "AGENT_UNAVAILABLE", e);
                }
            }
        }

        boolean sameAgent = !detach && Objects.equals(resolvedAgentId, source.agentId);
        List<AgentKnowledgeConfig> childKnowledge = detach ? null
                : sameAgent ? source.knowledgeConfig : SessionKnowledgeHelper.effectiveAgentConfig(executableTarget);
        if (childKnowledge != null && childKnowledge.isEmpty()) childKnowledge = null;
        var entryChannel = command.defaultSource() != null && !command.defaultSource().isBlank()
                ? command.defaultSource() : command.apiKeyId() != null ? "api" : "chat";
        if (childKnowledge != null) {
            SessionKnowledgeHelper.validateSessionMount(command.callerUserId(), entryChannel, childKnowledge);
        }

        var inheritedKbIds = SessionKnowledgeHelper.collectAllKnowledgeBaseIds(source);
        if (!inheritedKbIds.isEmpty()) {
            SessionKnowledgeHelper.validateSessionMount(command.callerUserId(), entryChannel,
                    inheritedKbIds.stream().map(id -> {
                        var cfg = new AgentKnowledgeConfig();
                        cfg.knowledgeBaseId = id;
                        cfg.allowPropose = Boolean.FALSE;
                        return cfg;
                    }).toList());
        }

        List<AgentDatasetConfig> childDatasets = detach ? null
                : sameAgent ? source.datasetConfig : effectiveDatasetConfig(executableTarget);
        boolean foldTools = detach || !Objects.equals(resolvedAgentId, source.agentId);
        return new TargetResolution(resolvedAgentId, detach, sameAgent, foldTools, childKnowledge, childDatasets,
                inheritedKbIds.isEmpty() ? null : inheritedKbIds);
    }

    private List<AgentDatasetConfig> effectiveDatasetConfig(AgentDefinition definition) {
        if (definition == null) return null;
        var cfg = definition.publishedConfig != null ? definition.publishedConfig.datasetConfig : definition.datasetConfig;
        return cfg == null || cfg.isEmpty() ? null : cfg;
    }

    private ForkSessionResponse executeCloneAndCommit(ForkExecutionPlan plan, SessionForkAnchorResolver anchorResolver) {
        var now = ZonedDateTime.now();
        var childSessionId = UUID.randomUUID().toString();
        var sourceDisplay = anchorResolver.loadDisplayMessages(plan.source().id, plan.anchor().forkedFromMessageSeq());
        var sourceLlmMessages = plan.anchor().anchorTurn() != null
                ? llmMessageStore.listBySession(plan.source().id) : List.<SessionLlmMessageRecord>of();
        var sourceViews = plan.anchor().anchorTurn() != null
                ? viewStore.listBySession(plan.source().id) : List.<SessionContextViewRecord>of();

        var refIds = SessionForkMediaHelper.extractRefIds(sourceDisplay, sourceLlmMessages, sourceViews,
                plan.anchor().anchorTurn() != null ? plan.anchor().anchorTurn().lastLlmSeq : null, payloadStore);
        var preparedMedia = mediaStore != null
                ? mediaStore.prepareCopyForFork(plan.source().id, childSessionId, plan.command().callerUserId(), refIds)
                : new BlobSessionMediaStore.PreparedMediaCopy(Map.of(), Map.of(), List.of());

        SessionForkCloner.ClonedContext clonedContext = null;
        try {
            var rewrittenDisplay = SessionForkCloner.rewriteDisplayMessages(
                    plan.source().id, childSessionId, sourceDisplay, preparedMedia.mediaIdMap());
            var prepared = new PreparedClone(childSessionId, now, preparedMedia, rewrittenDisplay);
            clonedContext = cloneContext(plan, prepared, sourceLlmMessages, sourceViews);
            return commitForkTransaction(plan, prepared, clonedContext);
        } catch (IdempotencyRaceException race) {
            cleanupExternalCopies(preparedMedia, clonedContext);
            var existing = lookupIdempotency(plan.command().callerUserId(), plan.source().id,
                    plan.idempotencyKey(), plan.requestHash());
            if (existing != null) return existing;
            throw new ConflictException("concurrent fork conflict; please retry", "FORK_CONFLICT", race);
        } catch (RuntimeException | Error e) {
            cleanupExternalCopies(preparedMedia, clonedContext);
            throw e;
        }
    }

    private SessionForkCloner.ClonedContext cloneContext(ForkExecutionPlan plan, PreparedClone prepared,
                                                         List<SessionLlmMessageRecord> sourceLlmMessages,
                                                         List<SessionContextViewRecord> sourceViews) {
        if (plan.anchor().anchorTurn() == null) {
            return SessionForkCloner.cloneFromLegacyDisplay(prepared.childSessionId(), prepared.rewrittenDisplay(), prepared.now());
        }
        return SessionForkCloner.cloneStructured(new SessionForkCloner.CloneContextInput(
                plan.source().id, prepared.childSessionId(), plan.anchor().anchorTurn(), plan.anchor().sourceTurns(),
                sourceLlmMessages, sourceViews, plan.target().foldTools(), prepared.media().mediaIdMap(),
                prepared.media().copiedByOldId(), payloadStore, prepared.now()));
    }

    private ForkSessionResponse commitForkTransaction(ForkExecutionPlan plan, PreparedClone prepared,
                                                      SessionForkCloner.ClonedContext clonedContext) {
        var childTitle = normalizeTitle(plan.req().title, plan.source().title);
        boolean hasPrompt = plan.req().prompt != null && !plan.req().prompt.isBlank();
        var initialCommandId = hasPrompt ? UUID.randomUUID().toString() : null;
        var childSession = buildChildSession(plan, prepared.childSessionId(), childTitle,
                prepared.rewrittenDisplay(), prepared.now());
        var response = buildResponse(childSession, plan.anchor(), hasPrompt, initialCommandId);
        turnStore.runInTransaction(() -> persistForkRecords(plan, prepared, childSession, clonedContext, response));
        return response;
    }

    private void persistForkRecords(ForkExecutionPlan plan, PreparedClone prepared, ChatSession childSession,
                                    SessionForkCloner.ClonedContext clonedContext, ForkSessionResponse response) {
        if (!chatSessionStore.insertIfAbsent(childSession)) {
            throw new IllegalStateException("child session id collision: " + childSession.id);
        }
        if (mediaStore != null) {
            mediaStore.insertPreparedRefs(prepared.media().preparedRefs());
            mediaStore.carrySandboxFilesOver(plan.source().id, childSession.id, plan.command().callerUserId(), prepared.rewrittenDisplay());
        }
        for (var turn : clonedContext.turns()) turnStore.insert(turn);
        if (!clonedContext.llmMessages().isEmpty()) llmMessageStore.insertBatch(clonedContext.llmMessages());
        for (var view : clonedContext.views()) viewStore.insert(view);
        for (var msg : prepared.rewrittenDisplay()) chatMessageStore.insertIfAbsent(msg);
        if (Boolean.TRUE.equals(response.promptDispatched)) {
            var sendCmd = SessionCommand.sendMessage(childSession.id, plan.command().callerUserId(), plan.req().prompt, null)
                    .withRequestId(response.initialCommandId);
            pgCommandQueue.publish(sendCmd, null);
        }
        if (idempotencyStore != null && plan.idempotencyKey() != null) {
            var inserted = idempotencyStore.insertIfAbsent(new SessionForkIdempotencyStore.Record(
                    plan.command().callerUserId(), plan.source().id, plan.idempotencyKey(), plan.requestHash(),
                    childSession.id, JsonUtil.toJson(response), prepared.now()));
            if (!inserted) throw new IdempotencyRaceException();
        }
    }

    private ChatSession buildChildSession(ForkExecutionPlan plan, String childSessionId, String childTitle,
                                          List<ChatMessage> display, ZonedDateTime now) {
        var source = plan.source();
        var target = plan.target();
        var anchor = plan.anchor();
        var command = plan.command();
        var child = new ChatSession();
        child.id = childSessionId;
        child.userId = command.callerUserId();
        child.agentId = target.targetAgentId();
        child.source = normalizeSource(plan.req().source, command.defaultSource());
        child.apiKeyId = command.apiKeyId();
        child.title = childTitle;
        child.messageCount = (long) display.size();
        child.createdAt = now;
        child.lastMessageAt = now;
        child.loadedTools = target.sameAgent() && source.loadedTools != null ? new ArrayList<>(source.loadedTools) : new ArrayList<>();
        child.loadedSkillIds = target.sameAgent() && source.loadedSkillIds != null ? new ArrayList<>(source.loadedSkillIds) : new ArrayList<>();
        child.loadedSubAgentIds = target.sameAgent() && source.loadedSubAgentIds != null ? new ArrayList<>(source.loadedSubAgentIds) : new ArrayList<>();
        child.datasetConfig = target.datasetConfig();
        child.knowledgeConfig = target.knowledgeConfig();
        child.artifacts = inheritArtifacts(source.artifacts, display);
        child.forkedFromSessionId = source.id;
        child.forkedFromTurnId = anchor.anchorTurn() != null ? anchor.anchorTurn().id : null;
        child.forkedFromMessageSeq = anchor.forkedFromMessageSeq();
        child.forkSource = ChatSession.FORK_SOURCE_SELF_SERVER;
        child.forkedAt = now;
        child.detachedNoTools = target.detachAgent();
        child.internalAccessScope = source.internalAccessScope;
        child.inheritedKnowledgeBaseIds = target.inheritedKnowledgeBaseIds();
        return child;
    }

    private List<AgentRunArtifact> inheritArtifacts(List<AgentRunArtifact> sourceArtifacts, List<ChatMessage> display) {
        if (sourceArtifacts == null || sourceArtifacts.isEmpty()) return null;
        var displayJson = JsonUtil.toJson(display);
        var inherited = new ArrayList<AgentRunArtifact>();
        for (var artifact : sourceArtifacts) {
            if (artifact != null && artifact.fileId != null && displayJson.contains(artifact.fileId)) {
                inherited.add(artifact);
            }
        }
        return inherited.isEmpty() ? null : inherited;
    }

    private ForkSessionResponse buildResponse(ChatSession child, SessionForkAnchorResolver.AnchorResolution anchor,
                                              boolean hasPrompt, String initialCommandId) {
        var response = new ForkSessionResponse();
        response.sessionId = child.id;
        response.title = child.title;
        response.forkedFromSessionId = child.forkedFromSessionId;
        response.forkedFromMessageSeq = anchor.forkedFromMessageSeq();
        response.truncatedActiveTurn = anchor.truncatedActiveTurn();
        response.promptDispatched = hasPrompt;
        response.initialCommandId = initialCommandId;
        return response;
    }

    private void cleanupExternalCopies(BlobSessionMediaStore.PreparedMediaCopy preparedMedia,
                                       SessionForkCloner.ClonedContext clonedContext) {
        if (mediaStore != null && preparedMedia != null) {
            mediaStore.cleanupCopiedBlobs(preparedMedia.preparedRefs());
        }
        if (clonedContext != null) {
            SessionForkCloner.cleanupPayloads(payloadStore, clonedContext.copiedPayloadRefs());
        }
    }

    private ForkSessionResponse lookupIdempotency(String userId, String sourceSessionId,
                                                  String idempotencyKey, String requestHash) {
        if (idempotencyStore == null) return null;
        var existing = idempotencyStore.find(userId, sourceSessionId, idempotencyKey).orElse(null);
        if (existing == null) return null;
        if (!Objects.equals(requestHash, existing.requestHash())) {
            throw new ConflictException("Idempotency-Key was already used with different fork parameters");
        }
        return JsonUtil.fromJson(ForkSessionResponse.class, existing.responseJson());
    }

    private String normalizeKey(String key) {
        return key == null || key.isBlank() ? null : key.strip();
    }

    public record ForkCommand(String sourceSessionId, String callerUserId, String apiKeyId,
                              String defaultSource, String idempotencyKey,
                              ForkSessionRequest request, boolean enforceUserVisible) { }

    public record Deps(SessionRegistry sessionRegistry, ChatSessionStore chatSessionStore,
                       ChatMessageStore chatMessageStore, SessionTurnStore turnStore,
                       SessionLlmMessageStore llmMessageStore, SessionContextViewStore viewStore,
                       SessionContextPayloadStore payloadStore, BlobSessionMediaStore mediaStore,
                       SessionForkIdempotencyStore idempotencyStore, PgCommandQueue pgCommandQueue,
                       TurnStateRegistry turnStateRegistry, AgentDefinitionStore agentDefinitionStore,
                       PermissionService permissionService, ApiUserQuotaService apiUserQuotaService,
                       PersonalAssistantService personalAssistantService) { }

    private record TargetResolution(String targetAgentId, boolean detachAgent, boolean sameAgent, boolean foldTools,
                                    List<AgentKnowledgeConfig> knowledgeConfig,
                                    List<AgentDatasetConfig> datasetConfig,
                                    List<String> inheritedKnowledgeBaseIds) { }

    private record ForkExecutionPlan(ForkCommand command, ForkSessionRequest req, ChatSession source,
                                     TargetResolution target, SessionForkAnchorResolver.AnchorResolution anchor,
                                     String idempotencyKey, String requestHash) { }

    private record PreparedClone(String childSessionId, ZonedDateTime now,
                                 BlobSessionMediaStore.PreparedMediaCopy media,
                                 List<ChatMessage> rewrittenDisplay) { }

    private static final class IdempotencyRaceException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
