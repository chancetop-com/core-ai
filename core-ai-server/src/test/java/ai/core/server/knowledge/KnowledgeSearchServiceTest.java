package ai.core.server.knowledge;

import ai.core.server.knowledge.store.KnowledgeSearchLog;
import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import ai.core.server.knowledge.store.PgKnowledgeLinkedDocRow;
import ai.core.server.knowledge.store.PgKnowledgeSearchStore;
import ai.core.server.knowledge.store.PgKnowledgeSectionHitRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class KnowledgeSearchServiceTest {
    private static final String KB = "kb-1";

    private KnowledgeSearchService service;
    private PgKnowledgeDocumentStore documentStore;
    private PgKnowledgeSearchStore searchStore;

    @BeforeEach
    void setUp() {
        var baseService = mock(KnowledgeBaseService.class);
        documentStore = mock(PgKnowledgeDocumentStore.class);
        searchStore = mock(PgKnowledgeSearchStore.class);
        service = new KnowledgeSearchService();
        service.baseService = baseService;
        service.documentStore = documentStore;
        service.searchStore = searchStore;

        var base = new PgKnowledgeBaseRow();
        base.id = KB;
        base.name = "Biz Processes";
        base.status = KnowledgeValues.BASE_ACTIVE;
        when(baseService.get(eq("alice"), eq(KB), eq(KnowledgeRole.VIEWER), any()))
            .thenReturn(new KnowledgeBaseService.Access(base, KnowledgeRole.VIEWER));
    }

    @Test
    void fallsBackToPartialSearchOnlyWhenStrictAndReturnsEmptyAndLogsSearch() {
        var hit = new PgKnowledgeSectionHitRow();
        hit.sectionId = "s1";
        hit.kbId = KB;
        hit.documentId = "doc-1";
        hit.path = "/processes/refund.md";
        hit.title = "退款流程";
        hit.version = 3;
        hit.managedBy = KnowledgeValues.MANAGED_NATIVE;
        hit.headingPath = "部分退款";
        hit.content = "国内部分退款说明";
        hit.startLine = 5;
        hit.endLine = 6;
        hit.rawHits = 1;
        hit.updatedAt = ZonedDateTime.now();

        when(searchStore.candidates(argThat(q -> q != null && q.requireAll()))).thenReturn(List.of());
        when(searchStore.candidates(argThat(q -> q != null && !q.requireAll()))).thenReturn(List.of(hit));

        var result = service.search(new KnowledgeSearchService.SearchRequest("alice", List.of(KB), "部分退款 汇率", null, null, 8,
            KnowledgeChannel.AGENT, "agent-1", "sess-1"));

        assertTrue(result.ranked().weakMatch());
        assertEquals(1, result.ranked().hits().size());
        var logCaptor = ArgumentCaptor.forClass(KnowledgeSearchLog.class);
        verify(searchStore).insertLog(logCaptor.capture());
        assertEquals("server_chat", logCaptor.getValue().source());
        assertEquals(1, logCaptor.getValue().hitCount());
        assertEquals("doc-1", logCaptor.getValue().topDocIds());
    }

    @Test
    void readResolvesInternalLinksAndIncrementsReadsForAgentAndCliOnly() {
        var doc = new PgKnowledgeDocumentRow();
        doc.id = "doc-1";
        doc.kbId = KB;
        doc.path = "/processes/order-refund.md";
        doc.title = "订单退款流程";
        doc.version = 4;
        doc.status = KnowledgeValues.DOC_PUBLISHED;
        doc.managedBy = KnowledgeValues.MANAGED_NATIVE;
        doc.content = "# 订单退款流程\n承担：[refund-assistant](/agents/refund-assistant.md)\n外链：[site](https://example.com)";
        when(documentStore.findActiveByPath(KB, "/processes/order-refund.md", KnowledgeValues.DOC_ARCHIVED)).thenReturn(Optional.of(doc));

        var linked = new PgKnowledgeLinkedDocRow();
        linked.id = "doc-agent";
        linked.path = "/agents/refund-assistant.md";
        linked.title = "refund-assistant 用途手册";
        when(searchStore.resolveLinks(KB, List.of("/agents/refund-assistant.md"), KnowledgeValues.DOC_PUBLISHED)).thenReturn(List.of(linked));

        var read = service.read(new KnowledgeSearchService.ReadRequest("alice", KB, null, "/processes/order-refund.md", null, 1, 200,
            KnowledgeChannel.AGENT, true));
        assertEquals(1, read.links().size());
        assertEquals("doc-agent", read.links().getFirst().docId());
        verify(searchStore).recordRead(eq("doc-1"), any());

        var webRead = service.read(new KnowledgeSearchService.ReadRequest("alice", KB, null, "/processes/order-refund.md", null, 1, 200,
            KnowledgeChannel.WEB, false));
        assertFalse(webRead.slice().lines().isEmpty());
        verify(searchStore).recordRead(eq("doc-1"), any());
    }

    @Test
    void slicesLargeContentWithinCharCapAndExtractsAutoSummary() {
        var big = "a".repeat(9_000) + "\n" + "b".repeat(9_000) + "\n" + "c";
        var slice = KnowledgeSearchService.slice(big, 1, 200);
        assertEquals(1, slice.startLine());
        assertEquals(1, slice.endLine());
        assertEquals(2, slice.nextStartLine());

        var summary = KnowledgeValues.extractSummary(null, "# Title\n\n```java\ncode()\n```\n\nHandles **domestic** [refunds](/rules/r.md).");
        assertEquals("Handles domestic refunds.", summary);
        assertNull(KnowledgeValues.extractSummary(null, "# Heading only"));
        assertNotNull(KnowledgeValues.extractSummary("Explicit summary", "# Heading"));
        verify(searchStore, never()).insertLog(any());
    }
}
