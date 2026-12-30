package ai.core.server.session;

import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.messaging.ChatMessageAttachments;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionSearchServiceTest {
    private final ChatSessionStore chatSessionStore = mock(ChatSessionStore.class);
    private final ChatMessageStore chatMessageStore = mock(ChatMessageStore.class);
    private final SessionSearchService service = service();
    private final ZonedDateTime now = ZonedDateTime.now();

    @Test
    void withoutAnOwnerOrKeywordsNothingIsQueried() {
        assertEquals(List.of(), service.search(search("terraform", null)));
        assertEquals(List.of(), service.search(search("terraform", "  ")));
        assertEquals(List.of(), service.search(search("  ", "user-1")));
        assertEquals(List.of(), service.search(search("the and for", "user-1")));

        verify(chatSessionStore, never()).find(any(ChatSessionQuery.class));
    }

    @Test
    void noCandidateConversationSkipsTheMessageQuery() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of());

        assertEquals(List.of(), service.search(search("terraform", "user-1")));

        verify(chatMessageStore, never()).find(any(ChatMessageQuery.class));
    }

    @Test
    void candidateConversationsAreScopedToOwnerAgentAndWindow() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of());
        var request = search("terraform", "user-1");
        request.agentId = "agent-1";

        service.search(request);

        var query = capturedSessionQuery();
        assertEquals("user-1", query.userId);
        assertEquals(List.of("agent-1"), query.agentIds);
        assertFalse(query.includeDeleted, "a deleted conversation must stay out of the search");
        assertNotNull(query.from, "without a bound window the scan has no anchor");
        assertNull(query.ids, "a plain search looks at every conversation of the agent");
    }

    @Test
    void widenedSearchDropsTheAgentScopeOnly() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of());

        service.search(search("terraform", "user-1"));

        assertNull(capturedSessionQuery().agentIds);
    }

    @Test
    void drillDownPinsOneConversationById() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(session("session-2", "old chat", now.minusDays(1))));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(List.of(message("session-2", "user", "terraform notes", now.minusDays(1))));
        var request = search("terraform", "user-1");
        request.sessionId = "session-2";

        service.search(request);

        var query = capturedSessionQuery();
        assertEquals(List.of("session-2"), query.ids);
        assertNull(query.from, "a pinned conversation is searched whatever its age");
    }

    @Test
    void onlyConversationsWithAMatchingMessageAreReported() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(
                session("session-1", "terraform run", now.minusMinutes(10)),
                session("session-2", "other chat", now.minusDays(2))));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(List.of(
                message("session-1", "user", "apply the terraform stack", now.minusMinutes(12)),
                message("session-2", "assistant", "unrelated answer", now.minusDays(2))));

        var hits = service.search(search("terraform", "user-1"));

        assertEquals(1, hits.size());
        assertEquals("session-1", hits.getFirst().sessionId);
        assertEquals("terraform run", hits.getFirst().title);
        assertEquals(1, hits.getFirst().matchCount);
        assertEquals(now.minusMinutes(10), hits.getFirst().lastMessageAt);
        assertEquals("user", hits.getFirst().snippets.getFirst().role);
        assertTrue(hits.getFirst().snippets.getFirst().text.contains("terraform stack"));
    }

    @Test
    void theNoteForTheAgentIsNotSearched() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(session("session-1", "a cat", now)));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(List.of(message("session-1", "user",
                new ChatMessageAttachments(null, null, null).appendSandboxPaths("what breed is this cat", List.of("Image 1 -> /tmp/attachments/cat.png")), now)));

        assertTrue(service.search(search("container", "user-1")).isEmpty());
        assertEquals("what breed is this cat [Attached: cat.png]",
                service.search(search("breed", "user-1")).getFirst().snippets.getFirst().text.replaceAll("\\s+", " "));
    }

    @Test
    void currentConversationIsExcluded() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(
                session("session-current", "current chat", now),
                session("session-old", "old chat", now.minusDays(3))));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(List.of(
                message("session-current", "user", "terraform now", now),
                message("session-old", "user", "terraform before", now.minusDays(3))));
        var request = search("terraform", "user-1");
        request.currentSessionId = "session-current";

        var hits = service.search(request);

        assertEquals(1, hits.size());
        assertEquals("session-old", hits.getFirst().sessionId);
    }

    @Test
    void conversationsRankByMatchCountThenRecency() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(
                session("session-old-many", "many", now.minusDays(5)),
                session("session-recent", "recent", now)));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(List.of(
                message("session-old-many", "user", "terraform and aks again", now.minusDays(5)),
                message("session-old-many", "assistant", "the aks terraform plan", now.minusDays(5)),
                message("session-recent", "user", "terraform only", now)));

        var hits = service.search(search("terraform aks", "user-1"));

        assertEquals(List.of("session-old-many", "session-recent"), hits.stream().map(hit -> hit.sessionId).toList());
        assertEquals(2, hits.getFirst().matchCount);
        assertEquals(1, hits.getLast().matchCount);
    }

    @Test
    void limitCapsTheReturnedConversations() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(
                session("session-1", "one", now),
                session("session-2", "two", now.minusMinutes(1))));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(List.of(
                message("session-1", "user", "terraform", now),
                message("session-2", "user", "terraform", now.minusMinutes(1))));
        var request = search("terraform", "user-1");
        request.limit = 1;

        assertEquals(List.of("session-1"), service.search(request).stream().map(hit -> hit.sessionId).toList());
    }

    @Test
    void pinnedConversationReturnsMoreExcerptsThanAPlainSearch() {
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(session("session-1", "many matches", now)));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(messages("session-1", 8));

        var hits = service.search(search("terraform", "user-1"));
        assertEquals(8, hits.getFirst().matchCount);
        assertEquals(3, hits.getFirst().snippets.size());

        var pinned = search("terraform", "user-1");
        pinned.sessionId = "session-1";

        assertEquals(8, service.search(pinned).getFirst().snippets.size());
    }

    @Test
    void everyExcerptIsShortenedAroundTheMatch() {
        var longLine = "terraform".repeat(200);
        when(chatSessionStore.find(any(ChatSessionQuery.class))).thenReturn(List.of(session("session-1", "long", now)));
        when(chatMessageStore.find(any(ChatMessageQuery.class))).thenReturn(List.of(message("session-1", "user", longLine, now)));

        var snippet = service.search(search("terraform", "user-1")).getFirst().snippets.getFirst();

        assertEquals(81, snippet.text.length());
        assertTrue(snippet.text.endsWith("…"));
    }

    private SessionSearchService service() {
        var service = new SessionSearchService();
        service.chatSessionStore = chatSessionStore;
        service.chatMessageStore = chatMessageStore;
        return service;
    }

    private SessionSearchQuery search(String text, String userId) {
        var request = new SessionSearchQuery();
        request.query = text;
        request.userId = userId;
        return request;
    }

    private ChatSessionQuery capturedSessionQuery() {
        var captor = ArgumentCaptor.forClass(ChatSessionQuery.class);
        verify(chatSessionStore, atLeastOnce()).find(captor.capture());
        return captor.getValue();
    }

    private List<ChatMessage> messages(String sessionId, int count) {
        return IntStream.range(0, count)
                .mapToObj(index -> message(sessionId, "user", "terraform " + index, now.minusMinutes(index)))
                .toList();
    }

    private ChatSession session(String id, String title, ZonedDateTime lastMessageAt) {
        var session = new ChatSession();
        session.id = id;
        session.userId = "user-1";
        session.agentId = "agent-1";
        session.title = title;
        session.lastMessageAt = lastMessageAt;
        return session;
    }

    private ChatMessage message(String sessionId, String role, String content, ZonedDateTime createdAt) {
        var message = new ChatMessage();
        message.sessionId = sessionId;
        message.role = role;
        message.content = content;
        message.createdAt = createdAt;
        return message;
    }
}
