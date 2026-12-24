package ai.core.server.share;

import ai.core.api.server.share.ForkSharedSessionRequest;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.FileRecord;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.domain.SessionShare;
import ai.core.server.domain.SessionShareFile;
import ai.core.server.domain.User;
import ai.core.server.file.FileRecordStore;
import ai.core.server.file.FileService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.session.ChatMessageQuery;
import ai.core.server.session.ChatMessageStore;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionLlmMessageStore;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.server.session.context.SessionTurnStore;
import ai.core.server.session.fork.SessionForkIdempotencyStore;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies cross-user share fork security boundaries: {@code allowFork} enforcement, Plan 1 agent
 * selection, zero-trust text extraction, temporal file allowlisting with ETag checks, pre-commit
 * share-generation re-validation with blob rollback, and idempotency.
 *
 * @author xander
 */
class SessionShareForkServiceTest {
    private static final String TOKEN = "b".repeat(43);
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2026-12-24T08:00:00Z");

    private static AgentDefinition agent(String id, String ownerId) {
        var def = new AgentDefinition();
        def.id = id;
        def.name = "Agent " + id;
        def.userId = ownerId;
        def.type = DefinitionType.AGENT;
        return def;
    }

    private static ChatMessage richMessage(long seq, String role, String content) {
        var m = new ChatMessage();
        m.id = "src-m-" + seq;
        m.sessionId = "src-session";
        m.seq = seq;
        m.role = role;
        m.content = content;
        m.thinking = "private chain of thought";
        m.traceId = "trace-" + seq;
        var tool = new ChatMessage.ToolCallRecord();
        tool.name = "internal_sql";
        tool.result = "secret rows";
        m.tools = List.of(tool);
        var event = new ChatMessage.EventRecord();
        event.name = "internal_event";
        event.data = "internal payload";
        m.events = List.of(event);
        m.createdAt = NOW;
        return m;
    }

    private Map<String, ChatSession> sessions;
    private Map<String, List<ChatMessage>> messagesBySession;
    private Map<String, SessionShare> sharesByToken;
    private Map<String, List<SessionTurnRecord>> turnsBySession;
    private Map<String, List<SessionLlmMessageRecord>> llmBySession;
    private Map<String, SessionForkIdempotencyStore.Record> idempotencyMap;
    private Map<String, FileRecord> fileRecords;
    private Map<String, SessionAttachmentRef> attachmentRefs;
    private Map<String, byte[]> blobs;
    private Map<String, String> etags;
    private Runnable onCopyHook;
    private SessionShareForkService service;

    @BeforeEach
    void setUp() {
        sessions = new HashMap<>();
        messagesBySession = new HashMap<>();
        sharesByToken = new HashMap<>();
        turnsBySession = new HashMap<>();
        llmBySession = new HashMap<>();
        idempotencyMap = new HashMap<>();
        fileRecords = new HashMap<>();
        attachmentRefs = new HashMap<>();
        blobs = new HashMap<>();
        etags = new HashMap<>();
        onCopyHook = null;
        wireService();
        seedShareFixture(true);
    }

    private void wireService() {
        var sessionStore = mockSessionStore();
        var messageStore = mockMessageStore();
        var shareStore = mockShareStore();
        var resolver = mockResolver();
        var fileRecordStore = mockFileRecordStore();
        var fileService = mockFileService();
        var attachmentRepo = mockAttachmentRepo();

        var shareFileService = new SessionShareFileService();
        shareFileService.fileService = fileService;
        shareFileService.attachmentRepository = attachmentRepo;
        shareFileService.storageResolver = resolver;
        shareFileService.publicUrl = new PublicUrlConfiguration("https://core.example");
        var projection = new SessionShareProjection();
        projection.fileService = shareFileService;

        var permissions = mock(PermissionService.class);
        when(permissions.has("owner-1", PermissionCodes.TRACE_VIEW)).thenReturn(Boolean.TRUE);
        var shareService = buildShareService(shareStore, sessionStore, messageStore, permissions, shareFileService, projection);

        var agents = mock(AgentDefinitionStore.class);
        when(agents.get("owner-private-agent")).thenReturn(Optional.of(agent("owner-private-agent", "owner-1")));
        when(agents.get("receiver-agent")).thenReturn(Optional.of(agent("receiver-agent", "receiver-2")));
        var pa = mock(PersonalAssistantService.class);
        when(pa.resolve(anyString(), anyString())).thenAnswer(inv -> inv.getArgument(0));

        var copier = buildCopier(fileService, fileRecordStore, attachmentRepo, resolver, projection);

        service = new SessionShareForkService();
        service.shareService = shareService;
        service.shareStore = shareStore;
        service.projection = projection;
        service.fileCopier = copier;
        service.chatSessionStore = sessionStore;
        service.chatMessageStore = messageStore;
        service.turnStore = mockTurnStore();
        service.llmMessageStore = mockLlmStore();
        service.idempotencyStore = mockIdempotencyStore();
        service.agentDefinitionStore = agents;
        service.personalAssistantService = pa;
        service.permissionService = permissions;
        service.apiUserQuotaService = mock(ApiUserQuotaService.class);
    }

    private SessionShareForkFileCopier buildCopier(FileService fileService, FileRecordStore fileRecordStore,
                                                   SessionAttachmentRefRepository attachmentRepo,
                                                   ObjectStorageServiceResolver resolver,
                                                   SessionShareProjection projection) {
        var copier = new SessionShareForkFileCopier();
        copier.fileService = fileService;
        copier.fileRecordStore = fileRecordStore;
        copier.attachmentRepository = attachmentRepo;
        copier.storageResolver = resolver;
        copier.projection = projection;
        return copier;
    }

    private SessionShareService buildShareService(SessionShareStore shareStore, ChatSessionStore sessionStore,
                                                  ChatMessageStore messageStore, PermissionService permissions,
                                                  SessionShareFileService shareFileService,
                                                  SessionShareProjection projection) {
        var owner = new User();
        owner.id = "owner-1";
        owner.status = "active";
        var userStore = mock(UserStore.class);
        when(userStore.get("owner-1")).thenReturn(Optional.of(owner));
        var shareService = new SessionShareService();
        shareService.shareStore = shareStore;
        shareService.sessionStore = sessionStore;
        shareService.messageStore = messageStore;
        shareService.userStore = userStore;
        shareService.permissionService = permissions;
        shareService.fileService = shareFileService;
        shareService.projection = projection;
        shareService.clock = Clock.fixed(NOW.toInstant(), ZoneOffset.UTC);
        return shareService;
    }

    private ObjectStorageServiceResolver mockResolver() {
        var storage = mockStorage();
        var resolver = mock(ObjectStorageServiceResolver.class);
        when(resolver.resolve()).thenReturn(storage);
        when(resolver.artifactContainer()).thenReturn("artifacts");
        when(resolver.multimodalContainer()).thenReturn("multimodal");
        return resolver;
    }

    private FileRecordStore mockFileRecordStore() {
        var store = mock(FileRecordStore.class);
        doAnswer(inv -> {
            FileRecord r = inv.getArgument(0);
            fileRecords.put(r.id, r);
            return null;
        }).when(store).insert(any(FileRecord.class));
        return store;
    }

    private FileService mockFileService() {
        var fs = mock(FileService.class);
        when(fs.getOwned(anyString(), anyString())).thenAnswer(inv -> {
            var r = fileRecords.get(inv.getArgument(0));
            if (r == null || !inv.getArgument(1).equals(r.userId)) throw new NotFoundException("missing");
            return r;
        });
        return fs;
    }

    @Test
    void rejectsLegacyAndDisabledAllowForkSharesWithoutLeakingAgentInfo() {
        var share = sharesByToken.get(TOKEN);
        share.allowFork = null;

        var preview = service.preview(TOKEN, "receiver-2");
        assertEquals(Boolean.FALSE, preview.forkable);
        assertEquals(Boolean.FALSE, preview.sourceAgentAccessible);
        assertNull(preview.sourceAgentId);
        assertNull(preview.sourceAgentName);
        assertThrows(ForbiddenException.class, () -> service.fork(TOKEN, "receiver-2", null, new ForkSharedSessionRequest()));

        share.allowFork = Boolean.FALSE;
        assertEquals(Boolean.FALSE, service.preview(TOKEN, "receiver-2").forkable);
        assertThrows(ForbiddenException.class, () -> service.fork(TOKEN, "receiver-2", null, new ForkSharedSessionRequest()));
    }

    @Test
    void enforcesPlan1AgentSelectionAndAllowsDetachOrReceiverAgent() {
        var preview = service.preview(TOKEN, "receiver-2");
        assertEquals(Boolean.TRUE, preview.forkable);
        assertEquals(Boolean.FALSE, preview.sourceAgentAccessible);
        assertNull(preview.sourceAgentId);
        assertNull(preview.sourceAgentName);
        assertTrue(preview.estimatedTokens > 0);

        var missingChoice = assertThrows(ForbiddenException.class,
                () -> service.fork(TOKEN, "receiver-2", null, new ForkSharedSessionRequest()));
        assertEquals(SessionShareForkService.ERROR_AGENT_SELECTION_REQUIRED, missingChoice.errorCode());

        var bothReq = new ForkSharedSessionRequest();
        bothReq.detachAgent = Boolean.TRUE;
        bothReq.targetAgentId = "receiver-agent";
        assertThrows(BadRequestException.class, () -> service.fork(TOKEN, "receiver-2", null, bothReq));

        var detachReq = new ForkSharedSessionRequest();
        detachReq.detachAgent = Boolean.TRUE;
        var detached = service.fork(TOKEN, "receiver-2", "idem-1", detachReq);
        assertNull(detached.agentId);
        assertEquals(Boolean.TRUE, detached.detachedNoTools);
        var childMeta = sessions.get(detached.sessionId);
        assertEquals("receiver-2", childMeta.userId);
        assertEquals(ChatSession.FORK_SOURCE_SHARE_LINK, childMeta.forkSource);
        assertEquals("share-1", childMeta.forkedFromShareId);
        assertNull(childMeta.forkedFromSessionId);

        var replay = service.fork(TOKEN, "receiver-2", "idem-1", detachReq);
        assertEquals(detached.sessionId, replay.sessionId);

        var conflictReq = new ForkSharedSessionRequest();
        conflictReq.targetAgentId = "receiver-agent";
        assertThrows(ConflictException.class, () -> service.fork(TOKEN, "receiver-2", "idem-1", conflictReq));

        var targetRes = service.fork(TOKEN, "receiver-2", null, conflictReq);
        assertEquals("receiver-agent", targetRes.agentId);
        assertEquals(Boolean.FALSE, targetRes.detachedNoTools);
    }

    @Test
    void extractsZeroTrustPlainTextAndCopiesOnlyEligibleFilesWithETagVerification() {
        var req = new ForkSharedSessionRequest();
        req.detachAgent = Boolean.TRUE;
        req.upToMessageSeq = 2L;

        var res = service.fork(TOKEN, "receiver-2", null, req);
        assertEquals(2L, res.forkedFromMessageSeq);
        assertEquals(1, res.importedFileCount);

        var childMsgs = messagesBySession.get(res.sessionId);
        assertEquals(2, childMsgs.size());
        for (var msg : childMsgs) {
            assertNull(msg.thinking);
            assertNull(msg.tools);
            assertNull(msg.events);
            assertNull(msg.traceId);
            assertFalse(msg.content.contains("secret-tok-123456"));
            assertFalse(msg.content.contains("f-later"));
            assertFalse(msg.content.contains("f-legacy"));
        }
        assertTrue(childMsgs.get(1).content.contains("[redacted]"));
        assertTrue(childMsgs.get(1).content.contains("/api/files/"));
        assertTrue(childMsgs.get(1).content.contains("[attachment unavailable]"));
        assertEquals(1, turnsBySession.get(res.sessionId).size());
        assertEquals(2, llmBySession.get(res.sessionId).size());
        assertTrue(llmBySession.get(res.sessionId).stream().allMatch(m -> Boolean.TRUE.equals(m.inherited)));

        var importedFile = sessions.get(res.sessionId).artifacts.getFirst();
        blobs.remove("artifacts::artifacts/owner-file-1.txt");
        assertNotNull(blobs.get("artifacts::artifacts/" + importedFile.fileId + ".txt"));

        var missingSourceRes = service.fork(TOKEN, "receiver-2", null, req);
        assertEquals(0, missingSourceRes.importedFileCount);

        blobs.put("artifacts::artifacts/owner-file-1.txt", "tampered-data".getBytes(StandardCharsets.UTF_8));
        etags.put("artifacts::artifacts/owner-file-1.txt", "tampered-etag");
        fileRecords.get("owner-file-1").contentHash = "tampered-hash";
        assertThrows(ConflictException.class, () -> service.fork(TOKEN, "receiver-2", null, req));
    }

    @Test
    void abortsCommitAndCleansUpCopiedBlobsWhenShareRevokedMidCopy() {
        int blobsBefore = blobs.size();
        onCopyHook = () -> sharesByToken.get(TOKEN).revokedAt = NOW;

        var req = new ForkSharedSessionRequest();
        req.detachAgent = Boolean.TRUE;
        req.upToMessageSeq = 2L;

        assertThrows(NotFoundException.class, () -> service.fork(TOKEN, "receiver-2", null, req));
        assertEquals(1, sessions.size());
        assertEquals(blobsBefore, blobs.size());
    }

    @Test
    void copiesSharedImageAttachmentAsDurableFileRecordInsteadOfExpiringMedia() {
        var imgRef = new SessionAttachmentRef();
        imgRef.id = "att-img-1";
        imgRef.sessionId = "src-session";
        imgRef.userId = "owner-1";
        imgRef.container = "uploads";
        imgRef.blobName = "pic.png";
        imgRef.fileName = "pic.png";
        imgRef.contentType = "image/png";
        imgRef.sourceETag = "etag-img";
        attachmentRefs.put(imgRef.id, imgRef);
        blobs.put("uploads::pic.png", "PNG".getBytes(StandardCharsets.UTF_8));
        etags.put("uploads::pic.png", "etag-img");

        var sfImg = new SessionShareFile();
        sfImg.id = "sf-img";
        sfImg.attachmentRefId = "att-img-1";
        sfImg.container = "uploads";
        sfImg.blobName = "pic.png";
        sfImg.fileName = "pic.png";
        sfImg.contentType = "image/png";
        sfImg.firstMessageSeq = 2L;
        sfImg.sourceETag = "etag-img";
        sharesByToken.get(TOKEN).files = List.of(sfImg);
        messagesBySession.get("src-session").get(1).content =
                "See /api/public/session-shares/" + TOKEN + "/files/sf-img/content";

        var req = new ForkSharedSessionRequest();
        req.detachAgent = Boolean.TRUE;
        req.upToMessageSeq = 2L;
        var res = service.fork(TOKEN, "receiver-2", null, req);

        assertEquals(1, res.importedFileCount);
        assertEquals(1, attachmentRefs.size());
        var childContent = messagesBySession.get(res.sessionId).get(1).content;
        assertTrue(childContent.contains("/api/files/"));
        assertFalse(childContent.contains("/media/"));
    }

    private void seedShareFixture(boolean allowFork) {
        var source = new ChatSession();
        source.id = "src-session";
        source.userId = "owner-1";
        source.agentId = "owner-private-agent";
        source.title = "Shared Analysis";
        sessions.put(source.id, source);

        var share = new SessionShare();
        share.id = "share-1";
        share.sessionId = "src-session";
        share.ownerUserId = "owner-1";
        share.token = TOKEN;
        share.title = "Shared Analysis";
        share.maxMessageSeq = 4L;
        share.messageCount = 4L;
        share.createdAt = NOW.minusHours(1);
        share.expiresAt = NOW.plusDays(7);
        share.allowFork = allowFork;
        share.traceIds = List.of("trace-2", "trace-4");
        share.files = seedShareFiles();
        sharesByToken.put(TOKEN, share);

        messagesBySession.put("src-session", new ArrayList<>(List.of(
                richMessage(1L, "user", "Analyze this"),
                richMessage(2L, "agent", "Done Bearer secret-tok-123456 "
                        + "/api/files/owner-file-1/content "
                        + "/api/public/session-shares/" + TOKEN + "/files/sf-later/content "
                        + "/api/public/session-shares/" + TOKEN + "/files/sf-legacy/content"),
                richMessage(3L, "user", "Follow up"),
                richMessage(4L, "agent", "Second reply")
        )));
    }

    private List<SessionShareFile> seedShareFiles() {
        var f1Record = new FileRecord();
        f1Record.id = "owner-file-1";
        f1Record.userId = "owner-1";
        f1Record.fileName = "report.txt";
        f1Record.contentType = "text/plain";
        f1Record.contentHash = "hash-ok-1";
        f1Record.size = 12L;
        f1Record.storagePath = "artifacts/artifacts/owner-file-1.txt";
        fileRecords.put(f1Record.id, f1Record);
        blobs.put("artifacts::artifacts/owner-file-1.txt", "hello-report".getBytes(StandardCharsets.UTF_8));
        etags.put("artifacts::artifacts/owner-file-1.txt", "etag-1");

        var f1 = new SessionShareFile();
        f1.id = "sf-1";
        f1.fileId = "owner-file-1";
        f1.fileName = "report.txt";
        f1.contentType = "text/plain";
        f1.size = 12L;
        f1.firstMessageSeq = 2L;
        f1.sourceETag = "hash-ok-1";

        var fLater = new SessionShareFile();
        fLater.id = "sf-later";
        fLater.fileId = "owner-file-1";
        fLater.fileName = "later.txt";
        fLater.size = 12L;
        fLater.firstMessageSeq = 4L;
        fLater.sourceETag = "hash-ok-1";

        var fLegacy = new SessionShareFile();
        fLegacy.id = "sf-legacy";
        fLegacy.fileId = "owner-file-1";
        fLegacy.fileName = "legacy.txt";
        fLegacy.size = 12L;
        fLegacy.firstMessageSeq = null;
        return List.of(f1, fLater, fLegacy);
    }

    private ChatSessionStore mockSessionStore() {
        var store = mock(ChatSessionStore.class);
        when(store.get(anyString())).thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.getArgument(0))));
        when(store.insertIfAbsent(any(ChatSession.class))).thenAnswer(inv -> {
            ChatSession s = inv.getArgument(0);
            return sessions.putIfAbsent(s.id, s) == null;
        });
        return store;
    }

    private ChatMessageStore mockMessageStore() {
        var store = mock(ChatMessageStore.class);
        when(store.find(any(ChatMessageQuery.class))).thenAnswer(inv -> {
            ChatMessageQuery q = inv.getArgument(0);
            return messagesBySession.getOrDefault(q.sessionId, List.of()).stream()
                    .filter(m -> q.maxSeq == null || m.seq != null && m.seq <= q.maxSeq)
                    .toList();
        });
        when(store.insertIfAbsent(any(ChatMessage.class))).thenAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            messagesBySession.computeIfAbsent(m.sessionId, k -> new ArrayList<>()).add(m);
            return Boolean.TRUE;
        });
        return store;
    }

    private SessionShareStore mockShareStore() {
        var store = mock(SessionShareStore.class);
        when(store.getByToken(anyString())).thenAnswer(inv -> Optional.ofNullable(sharesByToken.get(inv.getArgument(0))));
        when(store.lockForShareByToken(anyString())).thenAnswer(inv -> Optional.ofNullable(sharesByToken.get(inv.getArgument(0))));
        return store;
    }

    private SessionTurnStore mockTurnStore() {
        var store = mock(SessionTurnStore.class);
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        }).when(store).runInTransaction(any(Runnable.class));
        doAnswer(inv -> {
            SessionTurnRecord t = inv.getArgument(0);
            turnsBySession.computeIfAbsent(t.sessionId, k -> new ArrayList<>()).add(t);
            return null;
        }).when(store).insert(any(SessionTurnRecord.class));
        return store;
    }

    private SessionLlmMessageStore mockLlmStore() {
        var store = mock(SessionLlmMessageStore.class);
        doAnswer(inv -> {
            List<SessionLlmMessageRecord> list = inv.getArgument(0);
            if (!list.isEmpty()) {
                llmBySession.computeIfAbsent(list.getFirst().sessionId, k -> new ArrayList<>()).addAll(list);
            }
            return null;
        }).when(store).insertBatch(any());
        return store;
    }

    private SessionForkIdempotencyStore mockIdempotencyStore() {
        var store = mock(SessionForkIdempotencyStore.class);
        when(store.find(anyString(), anyString(), anyString())).thenAnswer(inv ->
                Optional.ofNullable(idempotencyMap.get(inv.getArgument(0) + "|" + inv.getArgument(1) + "|" + inv.getArgument(2))));
        when(store.insertIfAbsent(any())).thenAnswer(inv -> {
            SessionForkIdempotencyStore.Record r = inv.getArgument(0);
            return idempotencyMap.putIfAbsent(r.userId() + "|" + r.sourceSessionId() + "|" + r.idempotencyKey(), r) == null;
        });
        return store;
    }

    private SessionAttachmentRefRepository mockAttachmentRepo() {
        var repo = mock(SessionAttachmentRefRepository.class);
        doAnswer(inv -> {
            SessionAttachmentRef r = inv.getArgument(0);
            attachmentRefs.put(r.id, r);
            return null;
        }).when(repo).insert(any(SessionAttachmentRef.class));
        when(repo.findOwned(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            var r = attachmentRefs.get(inv.getArgument(0));
            return r != null && inv.getArgument(1).equals(r.sessionId) && inv.getArgument(2).equals(r.userId) ? r : null;
        });
        return repo;
    }

    private ObjectStorageService mockStorage() {
        var storage = mock(ObjectStorageService.class);
        doAnswer(inv -> {
            var data = blobs.get(inv.getArgument(0) + "::" + inv.getArgument(1));
            blobs.put(inv.getArgument(2) + "::" + inv.getArgument(3), data);
            if (onCopyHook != null) onCopyHook.run();
            return null;
        }).when(storage).copyObject(anyString(), anyString(), anyString(), anyString());
        doAnswer(inv -> {
            blobs.remove(inv.getArgument(0) + "::" + inv.getArgument(1));
            return null;
        }).when(storage).deleteObject(anyString(), anyString());
        when(storage.headObject(anyString(), anyString())).thenAnswer(inv -> {
            var key = inv.getArgument(0) + "::" + inv.getArgument(1);
            var data = blobs.get(key);
            return data == null ? null : new ObjectStorageService.ObjectMetadata((long) data.length, etags.get(key), "text/plain", null);
        });
        return storage;
    }
}
