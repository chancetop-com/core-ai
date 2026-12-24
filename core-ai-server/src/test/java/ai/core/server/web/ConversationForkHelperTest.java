package ai.core.server.web;

import ai.core.api.server.conversation.ConversationForkSessionRequest;
import ai.core.api.server.session.ForkSessionResponse;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.conversation.ConversationRequestStore;
import ai.core.server.domain.ChatSession;
import ai.core.server.session.SessionRegistry;
import ai.core.server.session.fork.SessionForkService;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests remote-desktop conversation fork allowlist enforcement, idempotency replay,
 * and payload conflict rejection.
 *
 * @author xander
 */
class ConversationForkHelperTest {
    private static ChatSession session(String id, String userId, String agentId) {
        var s = new ChatSession();
        s.id = id;
        s.userId = userId;
        s.agentId = agentId;
        return s;
    }

    private static ForkSessionResponse forkResponse(String sessionId, String parentId, long seq) {
        var r = new ForkSessionResponse();
        r.sessionId = sessionId;
        r.forkedFromSessionId = parentId;
        r.forkedFromMessageSeq = seq;
        r.title = "Fork of Origin";
        r.truncatedActiveTurn = Boolean.FALSE;
        r.promptDispatched = Boolean.FALSE;
        return r;
    }

    private SessionRegistry sessionRegistry;
    private PersonalAssistantService paService;
    private InMemoryRequestStore requestStore;
    private SessionForkService forkService;

    @BeforeEach
    void setUp() {
        sessionRegistry = mock(SessionRegistry.class);
        paService = mock(PersonalAssistantService.class);
        requestStore = new InMemoryRequestStore();
        forkService = mock(SessionForkService.class);
        when(paService.resolve(any(), any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void enforcesAgentAllowlistUnlessDetached() {
        var source = session("s-1", "u1", "agent-disallowed");
        when(sessionRegistry.requireUserVisible("s-1", "u1")).thenReturn(source);

        var deps = new ConversationForkHelper.Deps(
                sessionRegistry, paService, requestStore, forkService,
                "agent-allowed"::equals, id -> "Agent " + id);

        var blockedReq = new ConversationForkSessionRequest();
        blockedReq.clientRequestId = "req-1";
        assertThrows(ForbiddenException.class,
                () -> ConversationForkHelper.fork(deps, "u1", "s-1", blockedReq));
        verifyNoInteractions(forkService);

        var detachedReq = new ConversationForkSessionRequest();
        detachedReq.clientRequestId = "req-2";
        detachedReq.detachAgent = Boolean.TRUE;
        when(forkService.fork(any())).thenReturn(forkResponse("child-detached", "s-1", 4L));

        var detachedRes = ConversationForkHelper.fork(deps, "u1", "s-1", detachedReq);
        assertEquals("child-detached", detachedRes.sessionId);
        assertNull(detachedRes.agentId);
        assertNull(detachedRes.agentName);
        assertEquals(Boolean.TRUE, detachedRes.created);
    }

    @Test
    void replaysSameClientRequestIdAndRejectsDifferentPayload() {
        var source = session("s-1", "u1", "agent-allowed");
        when(sessionRegistry.requireUserVisible("s-1", "u1")).thenReturn(source);
        when(forkService.fork(any())).thenReturn(forkResponse("child-1", "s-1", 2L));

        var deps = new ConversationForkHelper.Deps(
                sessionRegistry, paService, requestStore, forkService,
                "agent-allowed"::equals, id -> "Allowed Agent");

        var req = new ConversationForkSessionRequest();
        req.clientRequestId = "req-idem-1";
        req.upToMessageSeq = 2L;
        req.title = "Branch A";

        var first = ConversationForkHelper.fork(deps, "u1", "s-1", req);
        assertEquals(Boolean.TRUE, first.created);
        assertEquals("child-1", first.sessionId);
        assertEquals("Allowed Agent", first.agentName);

        var replay = ConversationForkHelper.fork(deps, "u1", "s-1", req);
        assertEquals(Boolean.FALSE, replay.created);
        assertEquals("child-1", replay.sessionId);
        verify(forkService, times(1)).fork(any());

        var conflicting = new ConversationForkSessionRequest();
        conflicting.clientRequestId = "req-idem-1";
        conflicting.upToMessageSeq = 4L;
        conflicting.title = "Branch B";
        assertThrows(ConflictException.class,
                () -> ConversationForkHelper.fork(deps, "u1", "s-1", conflicting));
    }

    private static final class InMemoryRequestStore implements ConversationRequestStore {
        private final Map<String, Receipt> receipts = new HashMap<>();

        @Override
        public Optional<Receipt> find(String requestKey) {
            return Optional.ofNullable(receipts.get(requestKey));
        }

        @Override
        public Claim claim(String requestKey, String subject, String kind, String sessionId,
                           String payloadHash, String claimToken) {
            if (receipts.containsKey(requestKey)) return Claim.EXISTS;
            receipts.put(requestKey, new Receipt(subject, kind, sessionId, payloadHash,
                    STATUS_PENDING, null, null, claimToken));
            return Claim.CLAIMED;
        }

        @Override
        public void succeed(String requestKey, String claimToken, String responseJson) {
            var current = receipts.get(requestKey);
            if (current != null && claimToken.equals(current.claimToken())) {
                receipts.put(requestKey, new Receipt(current.subject(), current.kind(), current.sessionId(),
                        current.payloadHash(), STATUS_READY, responseJson, null, claimToken));
            }
        }

        @Override
        public void fail(String requestKey, String claimToken, String errorMessage) {
            var current = receipts.get(requestKey);
            if (current != null && claimToken.equals(current.claimToken())) {
                receipts.put(requestKey, new Receipt(current.subject(), current.kind(), current.sessionId(),
                        current.payloadHash(), STATUS_FAILED, null, errorMessage, claimToken));
            }
        }
    }
}
