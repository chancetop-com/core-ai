package ai.core.server.knowledge.store;

import ai.core.server.knowledge.KnowledgeSearchTerms;
import ai.core.server.knowledge.KnowledgeSectionSplitter;
import core.framework.db.Database;
import core.framework.db.Transaction;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies knowledge store SQL complies with core-ng prepared-statement validation (no quotes, no wildcard).
 *
 * @author xander
 */
class PgKnowledgeStoreSqlTest {
    @Test
    void documentStoreSqlHasNoLiterals() {
        var db = mock(Database.class);
        when(db.beginTransaction()).thenReturn(mock(Transaction.class));
        when(db.execute(anyString(), any(Object[].class))).thenReturn(1);
        when(db.selectOne(anyString(), eq(PgKnowledgeDocumentRow.class), any(Object[].class))).thenReturn(Optional.empty());
        when(db.selectOne(anyString(), eq(PgKnowledgeCountRow.class), any(Object[].class))).thenReturn(Optional.empty());
        when(db.selectOne(anyString(), eq(PgKnowledgeRevisionRow.class), any(Object[].class))).thenReturn(Optional.empty());
        var store = new PgKnowledgeDocumentStore();
        store.database = db;
        var row = new PgKnowledgeDocumentRow();
        row.id = "d";
        row.kbId = "kb";
        row.version = 2;
        row.updatedAt = ZonedDateTime.now();
        var sections = KnowledgeSectionSplitter.split("t", "# h\nbody");

        store.get("d");
        store.findActiveByPath("kb", "/a.md", "ARCHIVED");
        store.list("kb", "/site/", List.of("PUBLISHED", "DRAFT"));
        store.countActive("kb", "ARCHIVED");
        store.sumActiveBytes("kb", "ARCHIVED");
        store.create(row, sections, "note");
        assertTrue(store.update(row, 1, sections, "note"));
        store.updateVerification(row);
        store.listRevisions("d");
        store.getRevision("d", 1);

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db, atLeastOnce()).execute(sql.capture(), any(Object[].class));
        verify(db, atLeastOnce()).selectOne(sql.capture(), any(), any(Object[].class));
        verify(db, atLeastOnce()).select(sql.capture(), any(), any(Object[].class));
        verify(db, atLeastOnce()).batchExecute(sql.capture(), anyList());
        assertSafe(sql.getAllValues());
    }

    @Test
    void baseStoreSqlHasNoLiterals() {
        var db = mock(Database.class);
        when(db.selectOne(anyString(), eq(PgKnowledgeBaseRow.class), any(Object[].class))).thenReturn(Optional.empty());
        var store = new PgKnowledgeBaseStore();
        store.database = db;
        var row = new PgKnowledgeBaseRow();
        var member = new PgKnowledgeMemberRow();

        store.insert(row);
        store.get("kb", "u");
        store.listAccessible("u", "PUBLIC");
        store.listAll("u");
        store.update(row);
        store.delete("kb");
        store.listMembers("kb");
        store.upsertMember(member);
        store.deleteMember("kb", "u");

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db, atLeastOnce()).execute(sql.capture(), any(Object[].class));
        verify(db, atLeastOnce()).selectOne(sql.capture(), any(), any(Object[].class));
        verify(db, atLeastOnce()).select(sql.capture(), any(), any(Object[].class));
        assertSafe(sql.getAllValues());
    }

    @Test
    void proposalStoreSqlHasNoLiterals() {
        var db = mock(Database.class);
        when(db.execute(anyString(), any(Object[].class))).thenReturn(1);
        when(db.selectOne(anyString(), eq(PgKnowledgeProposalRow.class), any(Object[].class))).thenReturn(Optional.empty());
        var store = new PgKnowledgeProposalStore();
        store.database = db;
        var row = new PgKnowledgeProposalRow();
        row.id = "p-1";
        row.kbId = "kb-1";
        row.patchMode = "APPEND";
        row.targetPath = "/a.md";
        row.newText = "body";
        row.docType = "Note";
        row.reason = "reason";
        row.status = "PENDING";
        row.proposedByUserId = "u-1";
        row.createdAt = ZonedDateTime.now();

        store.insert(row);
        store.get("kb-1", "p-1");
        store.list("kb-1", "PENDING", 20);
        store.list("kb-1", null, 20);
        assertTrue(store.transition("kb-1", "p-1", "PENDING",
            new PgKnowledgeProposalStore.ReviewDecision("APPROVED", "u-1", ZonedDateTime.now(), "ok")));
        store.attachTargetDocument("kb-1", "p-1", "doc-1");

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db, atLeastOnce()).execute(sql.capture(), any(Object[].class));
        verify(db, atLeastOnce()).selectOne(sql.capture(), any(), any(Object[].class));
        verify(db, atLeastOnce()).select(sql.capture(), any(), any(Object[].class));
        assertSafe(sql.getAllValues());
    }

    @Test
    void searchStoreSqlHasNoLiterals() {
        var db = mock(Database.class);
        when(db.beginTransaction()).thenReturn(mock(Transaction.class));
        var store = new PgKnowledgeSearchStore();
        store.database = db;
        var terms = KnowledgeSearchTerms.parse("refund-assistant 退款 retry");

        store.candidates(new PgKnowledgeSearchStore.CandidateQuery("kb", "PUBLISHED", "/processes/", "doc-1", terms, true, 50));
        store.candidates(new PgKnowledgeSearchStore.CandidateQuery("kb", "PUBLISHED", null, null, terms, false, 50));
        store.resolveLinks("kb", List.of("/agents/refund.md", "/skills/check.md"), "PUBLISHED");
        store.insertLog(new KnowledgeSearchLog("l1", "kb", "cli", "u1", null, null, "refund", "refund", 1, "d1", 12, ZonedDateTime.now()));
        store.recordRead("d1", ZonedDateTime.now());
        store.pinned("kb", "PUBLISHED");
        store.pinnedPaths(List.of("kb", "kb2"), "PUBLISHED");

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db, atLeastOnce()).execute(sql.capture(), any(Object[].class));
        verify(db, atLeastOnce()).select(sql.capture(), any(), any(Object[].class));
        assertSafe(sql.getAllValues());
        assertTrue(sql.getAllValues().stream().anyMatch(statement -> statement.startsWith("SELECT set_config(")),
                "the search timeout must be set through an explain-safe SELECT, not SET LOCAL");
        assertFalse(sql.getAllValues().stream().anyMatch(statement -> statement.startsWith("SET ")));
    }

    private void assertSafe(List<String> statements) {
        for (var statement : statements) {
            assertFalse(statement.contains("'"), "SQL must not contain single quotes: " + statement);
            assertFalse(statement.contains("*"), "SQL must not contain wildcard: " + statement);
        }
    }
}
