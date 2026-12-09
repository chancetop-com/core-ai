package ai.core.cli.hub.knowledge;

import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import ai.core.api.server.knowledge.KnowledgeLinkedDocumentView;
import ai.core.api.server.knowledge.KnowledgeSearchHitView;
import ai.core.api.server.knowledge.ReadKnowledgeResponse;
import ai.core.api.server.knowledge.SearchKnowledgeResponse;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class KnowledgeReadCommandsTest {
    @Test
    void rendersSpacesWithPinnedPaths() {
        var base = new KnowledgeBaseView();
        base.id = "kb-1";
        base.name = "Biz Processes";
        base.visibility = "PUBLIC";
        base.myRole = "EDITOR";
        base.description = "Workflows and handbooks";
        base.pinnedPaths = List.of("/rules/redlines.md");

        var text = KnowledgeSpacesCommand.render(List.of(base));
        assertTrue(text.contains("Biz Processes (id: kb-1, PUBLIC, role: EDITOR)"));
        assertTrue(text.contains("pinned: /rules/redlines.md"));
    }

    @Test
    void rendersLsIndexAndLargeSpaceFolderSummary() {
        var doc = new KnowledgeDocumentSummaryView();
        doc.id = "d1";
        doc.path = "/agents/refund.md";
        doc.title = "refund guide";
        doc.summary = "Domestic refunds only";
        doc.version = 3;
        doc.pinned = Boolean.TRUE;

        var small = KnowledgeLsCommand.render("Biz", null, false, List.of(doc));
        assertTrue(small.contains("/agents/refund.md — refund guide: Domestic refunds only"));
        assertTrue(small.contains("PINNED"));

        var many = new ArrayList<KnowledgeDocumentSummaryView>();
        for (int i = 0; i < KnowledgeLsCommand.INDEX_THRESHOLD + 2; i++) {
            var item = new KnowledgeDocumentSummaryView();
            item.id = "d" + i;
            item.path = "/site/p" + i + ".md";
            item.title = "p" + i;
            item.version = 1;
            many.add(item);
        }
        var summary = KnowledgeLsCommand.render("Site", null, false, many);
        assertTrue(summary.contains("showing top-level folders"));
        assertTrue(summary.contains("/site/ (202 docs)"));
    }

    @Test
    void rendersGrepHitsAndWeakHint() {
        var hit = new KnowledgeSearchHitView();
        hit.docId = "d1";
        hit.path = "/processes/refund.md";
        hit.title = "Refund Process";
        hit.docVersion = 2;
        hit.headingPath = "Partial Refund";
        hit.snippet = "Deduct coupons proportionally";
        hit.snippetStartLine = 10;
        hit.snippetEndLine = 12;
        hit.coverage = 1.0;
        hit.citation = "kb:kb-1:d1@v2#L10-L12";
        var resp = new SearchKnowledgeResponse();
        resp.parsedTerms = List.of("refund", "coupon");
        resp.hits = List.of(hit);
        resp.hint = "partial match hint";

        var text = KnowledgeGrepCommand.render("Biz", resp);
        assertTrue(text.contains("terms: refund coupon"));
        assertTrue(text.contains("cite kb:kb-1:d1@v2#L10-L12"));
        assertTrue(text.contains("hint: partial match hint"));
    }

    @Test
    void detectsPathsAndWrapsExternalReadContentWithLinks() {
        assertTrue(KnowledgeReadCommand.isPath("/processes/refund.md"));
        assertTrue(KnowledgeReadCommand.isPath("processes/refund.md"));
        assertFalse(KnowledgeReadCommand.isPath("8d21b7a9-1234-4567-89ab-cdef01234567"));

        var link = new KnowledgeLinkedDocumentView();
        link.docId = "d-agent";
        link.path = "/agents/refund.md";
        link.title = "refund-assistant";

        var resp = new ReadKnowledgeResponse();
        resp.docId = "d1";
        resp.path = "/site/faq.md";
        resp.title = "FAQ";
        resp.docVersion = 1;
        resp.currentVersion = 1;
        resp.managedBy = "EXTERNAL";
        resp.untrusted = Boolean.TRUE;
        resp.sourceUrl = "https://example.com/faq";
        resp.stale = Boolean.TRUE;
        resp.staleAfter = LocalDate.now().minusDays(2);
        resp.startLine = 1;
        resp.endLine = 2;
        resp.totalLines = 50;
        resp.nextStartLine = 3;
        resp.content = "Line one\nLine two";
        resp.citation = "kb:kb-1:d1@v1#L1-L2";
        resp.links = List.of(link);

        var text = KnowledgeReadCommand.render("Acme", resp);
        assertTrue(text.contains(KnowledgeReadCommand.UNTRUSTED_OPEN));
        assertTrue(text.contains(KnowledgeReadCommand.UNTRUSTED_CLOSE));
        assertTrue(text.contains("[STALE]"));
        assertTrue(text.contains("1| Line one"));
        assertTrue(text.contains("linked docs:"));
        assertTrue(text.contains("doc_id: d-agent"));
        assertTrue(text.contains("--start-line 3"));
    }
}
