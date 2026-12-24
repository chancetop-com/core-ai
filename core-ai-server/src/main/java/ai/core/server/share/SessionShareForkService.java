package ai.core.server.share;

import ai.core.api.server.share.ForkSharedSessionRequest;
import ai.core.api.server.share.ForkSharedSessionResponse;
import ai.core.api.server.share.ShareForkPreviewResponse;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentKnowledgeConfig;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.SessionShare;
import ai.core.server.session.ChatMessageQuery;
import ai.core.server.session.ChatMessageStore;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.server.session.context.SessionLlmMessageStore;
import ai.core.server.session.context.SessionTurnStore;
import ai.core.server.session.fork.SessionForkCloner;
import ai.core.server.session.fork.SessionForkIdempotencyStore;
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
 * Zero-trust cross-user fork service for public session shares: enforces {@code allowFork},
 * strips private thinking/tools/events/traces, enforces Plan 1 agent selection when the caller
 * lacks access to the source agent, copies temporal-allowlisted attachments with ETag validation,
 * and re-validates share generation and session state inside the commit transaction.
 *
 * @author xander
 */
public class SessionShareForkService {
    public static final String ERROR_AGENT_SELECTION_REQUIRED = "FORK_AGENT_SELECTION_REQUIRED";
    private static final int MAX_MESSAGES = 10_000;
    private static final int MAX_TITLE_LENGTH = 100;
    private static final String EMPTY_AGENT_FALLBACK = "[no text content]";

    private static String computeRequestHash(String callerUserId, String shareId, ForkSharedSessionRequest req) {
        var canonical = String.join("\u0000",
                Objects.toString(callerUserId, ""),
                Objects.toString(shareId, ""),
                Objects.toString(req.upToMessageSeq, ""),
                Objects.toString(req.targetAgentId, ""),
                String.valueOf(Boolean.TRUE.equals(req.detachAgent)),
                Objects.toString(req.title, ""));
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String normalizeTitle(String requestedTitle, String sanitizedSourceTitle) {
        var fallback = sanitizedSourceTitle != null && !sanitizedSourceTitle.isBlank()
                ? sanitizedSourceTitle : "Shared conversation";
        var raw = requestedTitle != null && !requestedTitle.isBlank() ? requestedTitle : "Fork of " + fallback;
        var cleaned = raw.replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) cleaned = "Fork of Shared conversation";
        return cleaned.length() > MAX_TITLE_LENGTH ? cleaned.substring(0, MAX_TITLE_LENGTH) : cleaned;
    }

    private static List<AgentDatasetConfig> effectiveDatasetConfig(AgentDefinition definition) {
        if (definition == null) return null;
        var cfg = definition.publishedConfig != null ? definition.publishedConfig.datasetConfig : definition.datasetConfig;
        return cfg == null || cfg.isEmpty() ? null : cfg;
    }

    @Inject
    SessionShareService shareService;
    @Inject
    SessionShareStore shareStore;
    @Inject
    SessionShareProjection projection;
    @Inject
    SessionShareForkFileCopier fileCopier;
    @Inject
    ChatSessionStore chatSessionStore;
    @Inject
    ChatMessageStore chatMessageStore;
    @Inject
    SessionTurnStore turnStore;
    @Inject
    SessionLlmMessageStore llmMessageStore;
    @Inject
    SessionForkIdempotencyStore idempotencyStore;
    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    PersonalAssistantService personalAssistantService;
    @Inject
    PermissionService permissionService;
    @Inject
    ApiUserQuotaService apiUserQuotaService;

    public ShareForkPreviewResponse preview(String token, String callerUserId) {
        var share = shareService.requirePublic(token);
        var source = requireSourceSession(share);
        var response = new ShareForkPreviewResponse();
        response.maxMessageSeq = share.maxMessageSeq;
        response.messageCount = share.messageCount;
        if (!Boolean.TRUE.equals(share.allowFork)) {
            response.forkable = Boolean.FALSE;
            response.sourceAgentAccessible = Boolean.FALSE;
            response.estimatedTokens = 0L;
            return response;
        }
        response.forkable = Boolean.TRUE;
        populateSourceAgentPreview(source, callerUserId, response);
        response.estimatedTokens = estimateSanitizedTokens(share);
        return response;
    }

    public ForkSharedSessionResponse fork(String token, String callerUserId, String idempotencyKey,
                                          ForkSharedSessionRequest request) {
        var req = request == null ? new ForkSharedSessionRequest() : request;
        validateRequest(req);
        var share = shareService.requirePublic(token);
        if (!Boolean.TRUE.equals(share.allowFork)) {
            throw new ForbiddenException("forking is not enabled for this share");
        }
        var source = requireSourceSession(share);
        apiUserQuotaService.checkQuota(callerUserId);

        var key = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey.strip();
        var idempotencyScope = "share:" + share.id;
        var requestHash = key != null ? computeRequestHash(callerUserId, share.id, req) : null;
        if (key != null) {
            var existing = lookupIdempotency(callerUserId, idempotencyScope, key, requestHash);
            if (existing != null) return existing;
        }

        var target = resolveTargetAgent(source, req, callerUserId);
        var bounded = loadBoundedMessages(share);
        long anchorSeq = resolveAnchorSeq(share, bounded, req.upToMessageSeq);
        var sliced = sliceUpToAnchor(bounded, anchorSeq);
        var plan = new ForkPlan(token, share, callerUserId, key, idempotencyScope, requestHash,
                req, target, anchorSeq, sliced);
        return executeCloneAndCommit(plan);
    }

    private void validateRequest(ForkSharedSessionRequest req) {
        boolean hasTarget = req.targetAgentId != null && !req.targetAgentId.isBlank();
        if (hasTarget && Boolean.TRUE.equals(req.detachAgent)) {
            throw new BadRequestException("target_agent_id and detach_agent cannot both be specified");
        }
        if (req.upToMessageSeq != null && req.upToMessageSeq <= 0) {
            throw new BadRequestException("up_to_message_seq must be positive");
        }
    }

    private ChatSession requireSourceSession(SessionShare share) {
        var source = chatSessionStore.get(share.sessionId)
                .orElseThrow(() -> new NotFoundException("shared content is unavailable"));
        if (source.deletedAt != null || !Objects.equals(source.userId, share.ownerUserId)
                || ChatSession.isInternalDerived(source)
                || SessionKnowledgeHelper.hasAnyKnowledge(source)) {
            throw new NotFoundException("shared content is unavailable");
        }
        return source;
    }

    private void populateSourceAgentPreview(ChatSession source, String callerUserId,
                                            ShareForkPreviewResponse response) {
        if (source.agentId == null || source.agentId.isBlank() || ChatSession.isDetachedNoTools(source)) {
            response.sourceAgentAccessible = Boolean.TRUE;
            return;
        }
        var def = tryResolveAccessibleAgent(source.agentId, callerUserId);
        if (def != null) {
            response.sourceAgentAccessible = Boolean.TRUE;
            response.sourceAgentId = def.id;
            response.sourceAgentName = def.name;
        } else {
            response.sourceAgentAccessible = Boolean.FALSE;
        }
    }

    private long estimateSanitizedTokens(SessionShare share) {
        long chars = 0L;
        for (var msg : loadBoundedMessages(share)) {
            if (!"user".equals(msg.role) && !"agent".equals(msg.role)) continue;
            var text = projection.text(msg.content, share);
            if (text != null) chars += text.length();
        }
        return chars == 0L ? 0L : Math.max(1L, chars / 4L);
    }

    private TargetSelection resolveTargetAgent(ChatSession source, ForkSharedSessionRequest req, String callerUserId) {
        boolean explicitTarget = req.targetAgentId != null && !req.targetAgentId.isBlank();
        if (Boolean.TRUE.equals(req.detachAgent)) {
            return new TargetSelection(null, true, null, null);
        }
        if (!explicitTarget) {
            if (source.agentId == null || source.agentId.isBlank() || ChatSession.isDetachedNoTools(source)) {
                return new TargetSelection(null, true, null, null);
            }
            var executable = tryResolveAccessibleAgent(source.agentId, callerUserId);
            if (executable == null) {
                throw new ForbiddenException(
                        "you do not have access to the original agent; choose an agent or pure conversation mode",
                        ERROR_AGENT_SELECTION_REQUIRED);
            }
            return selectionFromAgent(executable);
        }
        var targetId = personalAssistantService.resolve(req.targetAgentId.trim(), callerUserId);
        permissionService.check(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, targetId);
        var def = agentDefinitionStore.get(targetId)
                .orElseThrow(() -> new NotFoundException("target agent not found, agentId=" + targetId));
        AgentDefinition executable;
        try {
            executable = AgentDependencyAccessPolicy.executableSessionAgent(def, callerUserId);
        } catch (IllegalArgumentException e) {
            throw new ForbiddenException("target agent is unavailable for this user", "AGENT_UNAVAILABLE", e);
        }
        var knowledge = SessionKnowledgeHelper.effectiveAgentConfig(executable);
        if (knowledge != null && !knowledge.isEmpty()) {
            SessionKnowledgeHelper.validateSessionMount(callerUserId, "chat", knowledge);
        }
        return selectionFromAgent(executable);
    }

    private AgentDefinition tryResolveAccessibleAgent(String agentId, String callerUserId) {
        try {
            permissionService.check(callerUserId, PermissionService.RESOURCE_TYPE_AGENT, agentId);
            var def = agentDefinitionStore.get(agentId).orElse(null);
            if (def == null) return null;
            var executable = AgentDependencyAccessPolicy.executableSessionAgent(def, callerUserId);
            var knowledge = SessionKnowledgeHelper.effectiveAgentConfig(executable);
            if (knowledge != null && !knowledge.isEmpty()) {
                SessionKnowledgeHelper.validateSessionMount(callerUserId, "chat", knowledge);
            }
            return executable;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private TargetSelection selectionFromAgent(AgentDefinition executable) {
        var knowledge = SessionKnowledgeHelper.effectiveAgentConfig(executable);
        if (knowledge != null && knowledge.isEmpty()) knowledge = null;
        return new TargetSelection(executable.id, false, knowledge, effectiveDatasetConfig(executable));
    }

    private List<ChatMessage> loadBoundedMessages(SessionShare share) {
        var query = new ChatMessageQuery();
        query.sessionId = share.sessionId;
        query.maxSeq = share.maxMessageSeq;
        query.ascending = true;
        query.limit = MAX_MESSAGES;
        return chatMessageStore.find(query);
    }

    private long resolveAnchorSeq(SessionShare share, List<ChatMessage> bounded, Long requestedSeq) {
        long anchorSeq = requestedSeq != null ? requestedSeq : share.maxMessageSeq;
        if (anchorSeq > share.maxMessageSeq) {
            throw new BadRequestException("up_to_message_seq exceeds the shared conversation boundary");
        }
        for (var msg : bounded) {
            if (Objects.equals(msg.seq, anchorSeq)) {
                if (!"agent".equals(msg.role)) {
                    throw new BadRequestException("up_to_message_seq must reference a completed agent response");
                }
                return anchorSeq;
            }
        }
        throw new BadRequestException("up_to_message_seq was not found in the shared conversation");
    }

    private List<ChatMessage> sliceUpToAnchor(List<ChatMessage> bounded, long anchorSeq) {
        return bounded.stream()
                .filter(m -> m != null && m.seq != null && m.seq <= anchorSeq
                        && ("user".equals(m.role) || "agent".equals(m.role)))
                .toList();
    }

    private ForkSharedSessionResponse executeCloneAndCommit(ForkPlan plan) {
        var now = ZonedDateTime.now();
        var childSessionId = UUID.randomUUID().toString();
        var preparedFiles = fileCopier.prepareCopies(
                plan.share(), plan.anchorSeq(), plan.callerUserId(), now);
        try {
            var childDisplay = buildSanitizedDisplayMessages(
                    plan.share(), plan.sliced(), childSessionId, preparedFiles.urlByShareFileId(), now);
            var clonedContext = SessionForkCloner.cloneFromLegacyDisplay(childSessionId, childDisplay, now);
            var sanitizedTitle = projection.text(plan.share().title, plan.share());
            var childTitle = normalizeTitle(plan.req().title, sanitizedTitle);
            var childSession = buildChildSession(plan, childSessionId, childTitle,
                    childDisplay.size(), preparedFiles, now);
            var response = buildResponse(childSession, plan.anchorSeq(), preparedFiles.importedCount());
            var commitPayload = new CommitPayload(childSession, preparedFiles, childDisplay, clonedContext, response, now);
            turnStore.runInTransaction(() -> persistTransaction(plan, commitPayload));
            return response;
        } catch (IdempotencyRaceException race) {
            fileCopier.cleanupCopiedBlobs(preparedFiles);
            var existing = lookupIdempotency(plan.callerUserId(), plan.idempotencyScope(),
                    plan.idempotencyKey(), plan.requestHash());
            if (existing != null) return existing;
            throw new ConflictException("concurrent fork conflict; please retry", "FORK_CONFLICT", race);
        } catch (RuntimeException | Error e) {
            fileCopier.cleanupCopiedBlobs(preparedFiles);
            throw e;
        }
    }

    private List<ChatMessage> buildSanitizedDisplayMessages(SessionShare share, List<ChatMessage> sliced,
                                                            String childSessionId,
                                                            Map<String, String> urlByShareFileId,
                                                            ZonedDateTime now) {
        var result = new ArrayList<ChatMessage>(sliced.size());
        long nextSeq = 0L;
        for (var src : sliced) {
            var sanitized = projection.text(src.content, share);
            var rewritten = SessionShareForkFileCopier.rewriteSharedFileUrls(sanitized, share.token, urlByShareFileId);
            if (rewritten == null || rewritten.isBlank()) {
                if (!"agent".equals(src.role)) continue;
                rewritten = EMPTY_AGENT_FALLBACK;
            }
            nextSeq++;
            var copy = new ChatMessage();
            copy.id = UUID.randomUUID().toString();
            copy.sessionId = childSessionId;
            copy.seq = nextSeq;
            copy.role = src.role;
            copy.content = rewritten;
            copy.createdAt = now;
            result.add(copy);
        }
        return result;
    }

    private ChatSession buildChildSession(ForkPlan plan, String childSessionId, String childTitle, int displayCount,
                                          SessionShareForkFileCopier.PreparedShareFiles preparedFiles,
                                          ZonedDateTime now) {
        var child = new ChatSession();
        child.id = childSessionId;
        child.userId = plan.callerUserId();
        child.agentId = plan.target().targetAgentId();
        child.source = "chat";
        child.title = childTitle;
        child.messageCount = (long) displayCount;
        child.createdAt = now;
        child.lastMessageAt = now;
        child.loadedTools = new ArrayList<>();
        child.loadedSkillIds = new ArrayList<>();
        child.loadedSubAgentIds = new ArrayList<>();
        child.datasetConfig = plan.target().datasetConfig();
        child.knowledgeConfig = plan.target().knowledgeConfig();
        if (!preparedFiles.artifacts().isEmpty()) {
            child.artifacts = new ArrayList<>(preparedFiles.artifacts());
        }
        child.forkSource = ChatSession.FORK_SOURCE_SHARE_LINK;
        child.forkedFromShareId = plan.share().id;
        child.forkedFromMessageSeq = plan.anchorSeq();
        child.forkedAt = now;
        child.detachedNoTools = plan.target().detachAgent();
        return child;
    }

    private void persistTransaction(ForkPlan plan, CommitPayload payload) {
        revalidateShareBeforeCommit(plan.token(), plan.share());
        if (!chatSessionStore.insertIfAbsent(payload.childSession())) {
            throw new IllegalStateException("child session id collision: " + payload.childSession().id);
        }
        fileCopier.persistPrepared(payload.preparedFiles());
        for (var turn : payload.clonedContext().turns()) turnStore.insert(turn);
        if (!payload.clonedContext().llmMessages().isEmpty()) {
            llmMessageStore.insertBatch(payload.clonedContext().llmMessages());
        }
        for (var msg : payload.childDisplay()) chatMessageStore.insertIfAbsent(msg);
        if (idempotencyStore != null && plan.idempotencyKey() != null) {
            var inserted = idempotencyStore.insertIfAbsent(new SessionForkIdempotencyStore.Record(
                    plan.callerUserId(), plan.idempotencyScope(), plan.idempotencyKey(), plan.requestHash(),
                    payload.childSession().id, JsonUtil.toJson(payload.response()), payload.now()));
            if (!inserted) throw new IdempotencyRaceException();
        }
        revalidateShareBeforeCommit(plan.token(), plan.share());
    }

    private void revalidateShareBeforeCommit(String token, SessionShare expectedShare) {
        var liveShare = shareStore.lockForShareByToken(token).orElse(null);
        if (liveShare == null || !Objects.equals(expectedShare.id, liveShare.id)
                || !Boolean.TRUE.equals(liveShare.allowFork)) {
            throw new NotFoundException("shared content is unavailable");
        }
        shareService.requirePublicShareValid(liveShare);
    }

    private ForkSharedSessionResponse buildResponse(ChatSession child, long anchorSeq, int importedFileCount) {
        var response = new ForkSharedSessionResponse();
        response.sessionId = child.id;
        response.title = child.title;
        response.forkedFromMessageSeq = anchorSeq;
        response.agentId = child.agentId;
        response.detachedNoTools = child.detachedNoTools;
        response.importedFileCount = importedFileCount;
        return response;
    }

    private ForkSharedSessionResponse lookupIdempotency(String userId, String scope, String key, String hash) {
        if (idempotencyStore == null) return null;
        var existing = idempotencyStore.find(userId, scope, key).orElse(null);
        if (existing == null) return null;
        if (!Objects.equals(hash, existing.requestHash())) {
            throw new ConflictException("Idempotency-Key was already used with different fork parameters");
        }
        return JsonUtil.fromJson(ForkSharedSessionResponse.class, existing.responseJson());
    }

    private record TargetSelection(String targetAgentId, boolean detachAgent,
                                   List<AgentKnowledgeConfig> knowledgeConfig,
                                   List<AgentDatasetConfig> datasetConfig) { }

    private record ForkPlan(String token, SessionShare share, String callerUserId, String idempotencyKey,
                            String idempotencyScope, String requestHash, ForkSharedSessionRequest req,
                            TargetSelection target, long anchorSeq, List<ChatMessage> sliced) { }

    private record CommitPayload(ChatSession childSession,
                                 SessionShareForkFileCopier.PreparedShareFiles preparedFiles,
                                 List<ChatMessage> childDisplay, SessionForkCloner.ClonedContext clonedContext,
                                 ForkSharedSessionResponse response, ZonedDateTime now) { }

    private static final class IdempotencyRaceException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
