package ai.core.server.session.fork;

import ai.core.api.server.session.ForkSessionRequest;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.media.MediaRef;
import ai.core.media.SessionMediaKey;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.media.BlobSessionMediaStore;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.messaging.TurnStateRegistry.TurnLiveness;
import ai.core.server.session.ChatMessageQuery;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.server.session.SessionRegistry;
import ai.core.server.session.context.SessionContextPayloadStore;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static ai.core.server.session.fork.SessionForkTestDoubles.agentDef;
import static ai.core.server.session.fork.SessionForkTestDoubles.displayMsg;
import static ai.core.server.session.fork.SessionForkTestDoubles.llmRecord;
import static ai.core.server.session.fork.SessionForkTestDoubles.turnRecord;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
 * End-to-end tests for {@link SessionForkService} covering pre/post compaction anchors,
 * A->B->C multi-level forks, agent switch and detach tool folding, media/blob independence,
 * idempotency + same-transaction prompt enqueue, and security guardrails.
 *
 * @author xander
 */
class SessionForkServiceTest {
    private SessionForkTestDoubles.InMemorySessionStore sessionStore;
    private SessionForkTestDoubles.InMemoryMessageStore chatMessageStore;
    private SessionForkTestDoubles.InMemoryTurnStore turnStore;
    private SessionForkTestDoubles.InMemoryLlmStore llmStore;
    private SessionForkTestDoubles.InMemoryViewStore viewStore;
    private SessionForkTestDoubles.InMemoryAttachmentRepo attachmentRepo;
    private Map<String, byte[]> blobs;
    private List<SessionCommand> queuedCommands;
    private TurnStateRegistry turnStateRegistry;
    private SessionRegistry sessionRegistry;
    private SessionContextPayloadStore payloadStore;
    private BlobSessionMediaStore mediaStore;
    private SessionForkService forkService;

    @BeforeEach
    void setUp() {
        sessionStore = new SessionForkTestDoubles.InMemorySessionStore();
        chatMessageStore = new SessionForkTestDoubles.InMemoryMessageStore();
        turnStore = new SessionForkTestDoubles.InMemoryTurnStore();
        llmStore = new SessionForkTestDoubles.InMemoryLlmStore();
        viewStore = new SessionForkTestDoubles.InMemoryViewStore();
        attachmentRepo = new SessionForkTestDoubles.InMemoryAttachmentRepo();
        blobs = new HashMap<>();
        queuedCommands = new ArrayList<>();

        var storage = mockStorage();
        var resolver = mock(ObjectStorageServiceResolver.class);
        when(resolver.resolve()).thenReturn(storage);
        when(resolver.artifactContainer()).thenReturn("artifacts");
        when(resolver.multimodalContainer()).thenReturn("multimodal");
        payloadStore = new SessionContextPayloadStore(resolver);
        mediaStore = new BlobSessionMediaStore(resolver, attachmentRepo);

        var pgQueue = mock(PgCommandQueue.class);
        doAnswer(inv -> {
            queuedCommands.add(inv.getArgument(0));
            return null;
        }).when(pgQueue).publish(any(SessionCommand.class), any());

        turnStateRegistry = mock(TurnStateRegistry.class);
        when(turnStateRegistry.liveness(anyString())).thenReturn(TurnLiveness.NOT_RUNNING);

        var agentDefinitionStore = mock(AgentDefinitionStore.class);
        when(agentDefinitionStore.get("agent-a")).thenReturn(Optional.of(agentDef("agent-a", "u1")));
        when(agentDefinitionStore.get("agent-b")).thenReturn(Optional.of(agentDef("agent-b", "u1")));

        var paService = mock(PersonalAssistantService.class);
        when(paService.resolve(anyString(), anyString())).thenAnswer(inv -> inv.getArgument(0));

        sessionRegistry = new SessionRegistry();
        SessionForkTestDoubles.injectField(sessionRegistry, "chatSessionStore", sessionStore);

        forkService = SessionForkService.withDeps(new SessionForkService.Deps(
                sessionRegistry, sessionStore, chatMessageStore, turnStore, llmStore, viewStore,
                payloadStore, mediaStore, new SessionForkTestDoubles.InMemoryIdempotencyStore(), pgQueue,
                turnStateRegistry, agentDefinitionStore, mock(PermissionService.class),
                mock(ApiUserQuotaService.class), paService));
    }

    @Test
    void forksPreCompactionPostCompactionAndGrandchildWithIndependentBlobsAndMedia() {
        var source = seedCompressedStructuredSession("src-1", "u1", "agent-a");

        var preReq = new ForkSessionRequest();
        preReq.upToMessageSeq = 2L;
        var preRes = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, preReq, true));
        assertEquals(2L, preRes.forkedFromMessageSeq);
        assertFalse(preRes.truncatedActiveTurn);
        assertEquals(0, viewStore.listBySession(preRes.sessionId).size());
        var preProjected = projectResume(preRes.sessionId);
        assertEquals(4, preProjected.size());
        assertTrue(preProjected.get(2).getJoinedTextContent().startsWith("LARGE-TOOL-"));

        var postRes = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, new ForkSessionRequest(), true));
        assertEquals(4L, postRes.forkedFromMessageSeq);
        assertEquals(1, viewStore.listBySession(postRes.sessionId).size());
        var postDisplay = loadDisplay(postRes.sessionId);
        assertEquals(4, postDisplay.size());
        for (var msg : postDisplay) {
            assertEquals(postRes.sessionId, msg.sessionId);
            assertNull(msg.traceId);
        }
        assertFalse(postDisplay.get(0).content.contains("media_src-img-1"));
        assertTrue(postDisplay.get(0).content.contains("/api/sessions/" + postRes.sessionId + "/media/media_"));

        var grandRes = forkService.fork(new SessionForkService.ForkCommand(
                postRes.sessionId, "u1", null, "chat", null, new ForkSessionRequest(), true));
        assertEquals(postRes.sessionId, grandRes.forkedFromSessionId);
        var grandProjected = projectResume(grandRes.sessionId);
        assertEquals(3, grandProjected.size());
        assertEquals("summary of turn 1", grandProjected.get(0).getJoinedTextContent());
        assertEquals("second answer", grandProjected.get(2).getJoinedTextContent());

        for (var srcMsg : llmStore.listBySession(source.id)) {
            if (srcMsg.blobRef != null) payloadStore.deletePayload(srcMsg.blobRef);
        }
        blobs.remove("multimodal::ai/session-media/src-1/pic.png");
        assertTrue(projectResume(preRes.sessionId).get(2).getJoinedTextContent().startsWith("LARGE-TOOL-"));
        assertEquals(1, attachmentRepo.findOwnedMedia(postRes.sessionId, "u1").size());
    }

    @Test
    void enforcesRunningConflictVsTipTruncationAndIdempotentPromptDispatch() {
        var source = seedCompressedStructuredSession("src-run", "u1", "agent-a");
        var runningTurn = new SessionTurnRecord();
        runningTurn.id = "t-run";
        runningTurn.sessionId = source.id;
        runningTurn.turnSeq = 3L;
        runningTurn.status = SessionContextTurn.STATUS_RUNNING;
        runningTurn.displayAgentSeq = 6L;
        runningTurn.createdAt = ZonedDateTime.now();
        turnStore.insert(runningTurn);
        chatMessageStore.insertIfAbsent(displayMsg(source.id, 6L, "agent", "partial", "tr-6"));
        when(turnStateRegistry.liveness(source.id)).thenReturn(TurnLiveness.RUNNING);

        var explicitRunning = new ForkSessionRequest();
        explicitRunning.upToMessageSeq = 6L;
        assertThrows(ConflictException.class, () -> forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, explicitRunning, true)));

        var tipWithPrompt = new ForkSessionRequest();
        tipWithPrompt.prompt = "Summarize what we decided";
        var first = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", "key-1", "api", "idem-1", tipWithPrompt, false));
        assertTrue(first.truncatedActiveTurn);
        assertEquals(4L, first.forkedFromMessageSeq);
        assertTrue(first.promptDispatched);
        assertNotNull(first.initialCommandId);
        assertEquals(1, queuedCommands.size());
        assertEquals(first.initialCommandId, queuedCommands.getFirst().requestId());

        var retry = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", "key-1", "api", "idem-1", tipWithPrompt, false));
        assertEquals(first.sessionId, retry.sessionId);
        assertEquals(first.initialCommandId, retry.initialCommandId);
        assertEquals(1, queuedCommands.size());

        var differentPrompt = new ForkSessionRequest();
        differentPrompt.prompt = "Different prompt";
        assertThrows(ConflictException.class, () -> forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", "key-1", "api", "idem-1", differentPrompt, false)));
    }

    @Test
    void switchesAgentAndDetachesWithToolFoldingAndLocksMutableTools() {
        var source = seedCompressedStructuredSession("src-switch", "u1", "agent-a");
        var bothReq = new ForkSessionRequest();
        bothReq.targetAgentId = "agent-b";
        bothReq.detachAgent = Boolean.TRUE;
        assertThrows(BadRequestException.class, () -> forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, bothReq, true)));

        var switchReq = new ForkSessionRequest();
        switchReq.targetAgentId = "agent-b";
        switchReq.upToMessageSeq = 2L;
        var switched = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, switchReq, true));
        var switchedMeta = sessionStore.get(switched.sessionId).orElseThrow();
        assertEquals("agent-b", switchedMeta.agentId);
        assertNotEquals(Boolean.TRUE, switchedMeta.detachedNoTools);
        var switchedMsgs = projectResume(switched.sessionId);
        assertTrue(switchedMsgs.stream().noneMatch(m -> m.role == RoleType.TOOL || m.role == RoleType.SYSTEM));
        assertTrue(switchedMsgs.stream().noneMatch(m -> m.toolCalls != null && !m.toolCalls.isEmpty()));

        var detachReq = new ForkSessionRequest();
        detachReq.detachAgent = Boolean.TRUE;
        var detached = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, detachReq, true));
        var detachedMeta = sessionStore.get(detached.sessionId).orElseThrow();
        assertNull(detachedMeta.agentId);
        assertEquals(Boolean.TRUE, detachedMeta.detachedNoTools);
        assertThrows(BadRequestException.class, () -> sessionRegistry.requireMutableTools(detached.sessionId));
    }

    @Test
    void forksPureLegacySessionAndEnforcesInternalScopeAndKnowledgeGuards() {
        var legacy = new ChatSession();
        legacy.id = "src-legacy";
        legacy.userId = "u1";
        legacy.agentId = "agent-a";
        legacy.source = "chat";
        legacy.title = "Old Chat";
        legacy.createdAt = ZonedDateTime.now();
        sessionStore.insertIfAbsent(legacy);
        chatMessageStore.insertIfAbsent(displayMsg(legacy.id, 1L, "user", "legacy u1", null));
        chatMessageStore.insertIfAbsent(displayMsg(legacy.id, 2L, "agent", "legacy a1", "tr-1"));
        chatMessageStore.insertIfAbsent(displayMsg(legacy.id, 3L, "user", "legacy u2", null));
        chatMessageStore.insertIfAbsent(displayMsg(legacy.id, 4L, "agent", "legacy a2", "tr-2"));

        var req = new ForkSessionRequest();
        req.upToMessageSeq = 2L;
        var forked = forkService.fork(new SessionForkService.ForkCommand(
                legacy.id, "u1", null, "chat", null, req, true));
        assertEquals(1, turnStore.listBySession(forked.sessionId).size());
        assertEquals(2, projectResume(forked.sessionId).size());
        assertEquals("legacy a1", projectResume(forked.sessionId).get(1).getJoinedTextContent());

        var internal = new ChatSession();
        internal.id = "src-internal";
        internal.userId = "u1";
        internal.agentId = "agent-a";
        internal.source = "api";
        internal.internalAccessScope = ChatSession.SCOPE_INTERNAL_DERIVED;
        internal.createdAt = ZonedDateTime.now();
        sessionStore.insertIfAbsent(internal);
        chatMessageStore.insertIfAbsent(displayMsg(internal.id, 1L, "user", "hidden", null));
        chatMessageStore.insertIfAbsent(displayMsg(internal.id, 2L, "agent", "hidden reply", "tr-h"));

        assertThrows(NotFoundException.class, () -> forkService.fork(new SessionForkService.ForkCommand(
                internal.id, "u1", null, "chat", null, new ForkSessionRequest(), true)));

        var apiChild = forkService.fork(new SessionForkService.ForkCommand(
                internal.id, "u1", "key-1", "api", null, new ForkSessionRequest(), false));
        assertEquals(ChatSession.SCOPE_INTERNAL_DERIVED,
                sessionStore.get(apiChild.sessionId).orElseThrow().internalAccessScope);
        assertNotEquals(internal.id, apiChild.sessionId);

        var kbChild = sessionStore.get(forked.sessionId).orElseThrow();
        kbChild.inheritedKnowledgeBaseIds = List.of("kb-1");
        assertTrue(SessionKnowledgeHelper.hasAnyKnowledge(kbChild));
        assertThrows(ForbiddenException.class, () -> SessionKnowledgeHelper.requireNoKnowledgeOnSession(kbChild));
    }

    @Test
    void preservesMidTurnCompressedReplyAndRewritesFullImageRefAndArtifacts() {
        var source = seedMidTurnCompressedWithImageRef("src-mid", "u1", "agent-a");

        var directRes = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, new ForkSessionRequest(), true));
        var directMsgs = projectResume(directRes.sessionId);
        assertEquals("mid-turn answer", directMsgs.getLast().getJoinedTextContent());
        var childMeta = sessionStore.get(directRes.sessionId).orElseThrow();
        assertNotNull(childMeta.artifacts);
        assertEquals("art-file-1", childMeta.artifacts.getFirst().fileId);

        var imagePart = directMsgs.stream()
                .flatMap(m -> m.content == null ? List.<Content>of().stream() : m.content.stream())
                .filter(c -> c.imageRef != null).findFirst().orElseThrow();
        assertNotEquals("media_src-ref-1", imagePart.imageRef.id);
        assertTrue(imagePart.imageRef.blobName.contains(directRes.sessionId));
        var readBytes = mediaStore.read(new SessionMediaKey(directRes.sessionId, "u1"), imagePart.imageRef);
        assertTrue(readBytes.isPresent());

        var detachReq = new ForkSessionRequest();
        detachReq.detachAgent = Boolean.TRUE;
        var foldedRes = forkService.fork(new SessionForkService.ForkCommand(
                source.id, "u1", null, "chat", null, detachReq, true));
        var foldedMsgs = projectResume(foldedRes.sessionId);
        var lastFolded = foldedMsgs.getLast().getJoinedTextContent();
        assertTrue(lastFolded.contains("[Tool Call: inspect"));
        assertTrue(lastFolded.contains("mid-turn answer"));
    }

    private ChatSession seedMidTurnCompressedWithImageRef(String sessionId, String userId, String agentId) {
        var now = ZonedDateTime.now();
        var session = new ChatSession();
        session.id = sessionId;
        session.userId = userId;
        session.agentId = agentId;
        session.source = "chat";
        session.title = "MidTurn";
        session.createdAt = now;
        var art = new AgentRunArtifact();
        art.fileId = "art-file-1";
        art.fileName = "summary.md";
        session.artifacts = List.of(art);
        sessionStore.insertIfAbsent(session);

        var mediaBlob = seedMidTurnMedia(sessionId, userId, now);
        seedMidTurnMessagesAndView(sessionId, mediaBlob, now);
        return session;
    }

    private String seedMidTurnMedia(String sessionId, String userId, ZonedDateTime now) {
        var blobName = "ai/session-media/" + sessionId + "/img.png";
        blobs.put("multimodal::" + blobName, "PNGDATA".getBytes(StandardCharsets.UTF_8));
        var media = new SessionAttachmentRef();
        media.id = "media_src-ref-1";
        media.sessionId = sessionId;
        media.userId = userId;
        media.container = "multimodal";
        media.blobName = blobName;
        media.kind = SessionAttachmentRef.KIND_MEDIA;
        media.contentType = "image/png";
        media.sourceSizeBytes = 7L;
        media.createdAt = now;
        attachmentRepo.insert(media);
        chatMessageStore.insertIfAbsent(displayMsg(sessionId, 1L, "user", "q1", null));
        chatMessageStore.insertIfAbsent(displayMsg(sessionId, 2L, "agent", "mid-turn answer art-file-1", "tr-m1"));
        return blobName;
    }

    private void seedMidTurnMessagesAndView(String sessionId, String blobName, ZonedDateTime now) {
        turnStore.insert(turnRecord(sessionId, "t1", 1L, 2L, 1L, 3L));
        var imgMsg = Message.of(RoleType.USER, "look at image");
        imgMsg.content = List.of(
                Content.of("look at image"),
                Content.of(MediaRef.blob("media_src-ref-1", "multimodal", blobName, "image/png", "png", 7L)));
        llmStore.insertBatch(List.of(
                llmRecord(sessionId, "m1", "t1", 1L, RoleType.USER, MessageSerializer.toJson(imgMsg)),
                llmRecord(sessionId, "m2", "t1", 2L, RoleType.ASSISTANT, MessageSerializer.toJson(
                        Message.of(RoleType.ASSISTANT, null, null, null,
                                List.of(FunctionCall.of("c1", "function", "inspect", "{}")), ""))),
                llmRecord(sessionId, "m3", "t1", 3L, RoleType.ASSISTANT, MessageSerializer.toJson(
                        Message.of(RoleType.ASSISTANT, "mid-turn answer")))));
        var view = new SessionContextViewRecord();
        view.id = "v-mid";
        view.sessionId = sessionId;
        view.viewSeq = 1L;
        view.afterTurnId = "t1";
        view.afterLlmSeq = 1L;
        view.viewType = SessionContextView.TYPE_AUTO_COMPRESSION;
        view.syntheticMessagesJson = MessageSerializer.toJsonList(List.of(Message.of(RoleType.USER, "mid summary")));
        view.keptMessageIdsJson = MessageSerializer.toStringListJson(List.of("m1"));
        view.invalidatedByRewind = Boolean.FALSE;
        view.createdAt = now;
        viewStore.insert(view);
    }

    private ObjectStorageService mockStorage() {
        var storage = mock(ObjectStorageService.class);
        doAnswer(inv -> {
            blobs.put(inv.getArgument(0) + "::" + inv.getArgument(1), inv.getArgument(2));
            return null;
        }).when(storage).uploadObject(anyString(), anyString(), any(byte[].class), anyString());
        when(storage.downloadObject(anyString(), anyString())).thenAnswer(inv ->
                blobs.get(inv.getArgument(0) + "::" + inv.getArgument(1)));
        doAnswer(inv -> {
            var data = blobs.get(inv.getArgument(0) + "::" + inv.getArgument(1));
            blobs.put(inv.getArgument(2) + "::" + inv.getArgument(3), data);
            return null;
        }).when(storage).copyObject(anyString(), anyString(), anyString(), anyString());
        doAnswer(inv -> {
            blobs.remove(inv.getArgument(0) + "::" + inv.getArgument(1));
            return null;
        }).when(storage).deleteObject(anyString(), anyString());
        when(storage.headObject(anyString(), anyString())).thenAnswer(inv -> {
            var data = blobs.get(inv.getArgument(0) + "::" + inv.getArgument(1));
            return data == null ? null
                    : new ObjectStorageService.ObjectMetadata((long) data.length, "etag-1", "image/png", null);
        });
        return storage;
    }

    private ChatSession seedCompressedStructuredSession(String sessionId, String userId, String agentId) {
        var now = ZonedDateTime.now();
        var session = new ChatSession();
        session.id = sessionId;
        session.userId = userId;
        session.agentId = agentId;
        session.source = "chat";
        session.title = "Origin";
        session.createdAt = now;
        session.lastMessageAt = now;
        sessionStore.insertIfAbsent(session);

        seedMediaAndDisplay(sessionId, userId, now);
        seedLlmAndView(sessionId, now);
        return session;
    }

    private void seedMediaAndDisplay(String sessionId, String userId, ZonedDateTime now) {
        blobs.put("multimodal::ai/session-media/" + sessionId + "/pic.png", "PNG".getBytes(StandardCharsets.UTF_8));
        var media = new SessionAttachmentRef();
        media.id = "media_src-img-1";
        media.sessionId = sessionId;
        media.userId = userId;
        media.container = "multimodal";
        media.blobName = "ai/session-media/" + sessionId + "/pic.png";
        media.kind = SessionAttachmentRef.KIND_MEDIA;
        media.contentType = "image/png";
        media.sourceSizeBytes = 3L;
        media.createdAt = now;
        attachmentRepo.insert(media);

        chatMessageStore.insertIfAbsent(displayMsg(sessionId, 1L, "user",
                "see /api/sessions/" + sessionId + "/media/media_src-img-1", null));
        chatMessageStore.insertIfAbsent(displayMsg(sessionId, 2L, "agent", "first answer", "tr-parent-1"));
        chatMessageStore.insertIfAbsent(displayMsg(sessionId, 3L, "user", "second question", null));
        chatMessageStore.insertIfAbsent(displayMsg(sessionId, 4L, "agent", "second answer", "tr-parent-2"));
    }

    private void seedLlmAndView(String sessionId, ZonedDateTime now) {
        turnStore.insert(turnRecord(sessionId, "t1", 1L, 2L, 1L, 4L));
        turnStore.insert(turnRecord(sessionId, "t2", 2L, 4L, 5L, 6L));
        var largeText = "LARGE-TOOL-" + "Z".repeat(SessionContextPayloadStore.BLOB_THRESHOLD_UTF8_BYTES + 1024);
        var ext = payloadStore.externalizeIfNeeded(sessionId, 3L, Message.of(RoleType.TOOL, largeText, "read", "c1", null));
        var m3 = llmRecord(sessionId, "m3", "t1", 3L, RoleType.TOOL, ext.payloadJson());
        m3.blobRef = ext.blobRef();
        llmStore.insertBatch(List.of(
                llmRecord(sessionId, "m1", "t1", 1L, RoleType.USER,
                        MessageSerializer.toJson(Message.of(RoleType.USER, "see /api/sessions/" + sessionId + "/media/media_src-img-1"))),
                llmRecord(sessionId, "m2", "t1", 2L, RoleType.ASSISTANT,
                        MessageSerializer.toJson(Message.of(RoleType.ASSISTANT, null, null, null,
                                List.of(FunctionCall.of("c1", "function", "read", "{}")), ""))),
                m3,
                llmRecord(sessionId, "m4", "t1", 4L, RoleType.ASSISTANT,
                        MessageSerializer.toJson(Message.of(RoleType.ASSISTANT, "first answer"))),
                llmRecord(sessionId, "m5", "t2", 5L, RoleType.USER,
                        MessageSerializer.toJson(Message.of(RoleType.USER, "second question"))),
                llmRecord(sessionId, "m6", "t2", 6L, RoleType.ASSISTANT,
                        MessageSerializer.toJson(Message.of(RoleType.ASSISTANT, "second answer")))));
        var view = new SessionContextViewRecord();
        view.id = "v1";
        view.sessionId = sessionId;
        view.viewSeq = 1L;
        view.afterTurnId = "t2";
        view.afterLlmSeq = 6L;
        view.viewType = SessionContextView.TYPE_MANUAL_COMPACT;
        view.syntheticMessagesJson = MessageSerializer.toJsonList(List.of(Message.of(RoleType.USER, "summary of turn 1")));
        view.keptMessageIdsJson = MessageSerializer.toStringListJson(List.of("m5", "m6"));
        view.invalidatedByRewind = Boolean.FALSE;
        view.createdAt = now;
        viewStore.insert(view);
    }

    private List<Message> projectResume(String sessionId) {
        var turns = turnStore.listBySession(sessionId).stream().map(SessionTurnRecord::toContextTurn).toList();
        var msgs = llmStore.listBySession(sessionId).stream().map(SessionLlmMessageRecord::toContextMessage).toList();
        var views = viewStore.listBySession(sessionId).stream().map(SessionContextViewRecord::toContextView).toList();
        return SessionContextProjector.project(turns, msgs, views, payloadStore::readPayload,
                ContextProjectionOptions.forResume());
    }

    private List<ChatMessage> loadDisplay(String sessionId) {
        var query = new ChatMessageQuery();
        query.sessionId = sessionId;
        query.ascending = true;
        return chatMessageStore.find(query);
    }
}
