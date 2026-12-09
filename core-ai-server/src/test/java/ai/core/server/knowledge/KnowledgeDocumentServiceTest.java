package ai.core.server.knowledge;

import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class KnowledgeDocumentServiceTest {
    private static final String KB = "kb-1";
    private static final String ARCHIVED = KnowledgeValues.DOC_ARCHIVED;

    private KnowledgeDocumentService service;
    private KnowledgeBaseService baseService;
    private PgKnowledgeDocumentStore store;
    private PgKnowledgeBaseRow base;

    @BeforeEach
    void setUp() {
        baseService = mock(KnowledgeBaseService.class);
        store = mock(PgKnowledgeDocumentStore.class);
        service = new KnowledgeDocumentService();
        service.baseService = baseService;
        service.documentStore = store;
        base = new PgKnowledgeBaseRow();
        base.id = KB;
        base.status = KnowledgeValues.BASE_ACTIVE;
        base.defaultStaleDays = 90;
        grant(KnowledgeRole.EDITOR);
    }

    @Test
    void batchUpsertCreatesUpdatesSkipsAndRejects() {
        var fresh = external("/site/a.md", 5L, "old");
        var same = external("/site/b.md", 7L, "same body");
        var stale = external("/site/c.md", 9L, "current");
        var nativeDoc = external("/site/d.md", null, "native");
        nativeDoc.managedBy = KnowledgeValues.MANAGED_NATIVE;
        var rerun = external("/site/e.md", 3L, "unchanged body");
        rerun.sourceUrl = "https://example.com/site/e.md";
        when(store.findActiveByPath(KB, "/site/e.md", ARCHIVED)).thenReturn(Optional.of(rerun));
        when(store.findActiveByPath(KB, "/site/a.md", ARCHIVED)).thenReturn(Optional.of(fresh));
        when(store.findActiveByPath(KB, "/site/b.md", ARCHIVED)).thenReturn(Optional.of(same));
        when(store.findActiveByPath(KB, "/site/c.md", ARCHIVED)).thenReturn(Optional.of(stale));
        when(store.findActiveByPath(KB, "/site/d.md", ARCHIVED)).thenReturn(Optional.of(nativeDoc));
        when(store.findActiveByPath(KB, "/site/new.md", ARCHIVED)).thenReturn(Optional.empty());
        when(store.update(any(), anyInt(), anyList(), anyString())).thenReturn(Boolean.TRUE);

        var result = service.batchUpsert("alice", KB, List.of(
                item("/site/new.md", 1L, "# New page\nbody"),
                item("/site/a.md", 6L, "new body"),
                item("/site/b.md", 7L, "same body"),
                item("/site/c.md", 8L, "rolled back"),
                item("/site/d.md", 1L, "x"),
                item("site/new", 2L, "duplicate"),
                item("/site/../x.md", 1L, "bad"),
                item("/site/e.md", 99L, "unchanged body")), "git:abc", KnowledgeChannel.CLI);

        var outcomes = result.outcomes();
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.CREATED, outcomes.get(0).type());
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.UPDATED, outcomes.get(1).type());
        assertEquals(2, outcomes.get(1).version());
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.UNCHANGED, outcomes.get(2).type());
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.SKIPPED_STALE, outcomes.get(3).type());
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.REJECTED, outcomes.get(4).type());
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.REJECTED, outcomes.get(5).type());
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.REJECTED, outcomes.get(6).type());
        assertEquals(KnowledgeDocumentService.BatchOutcomeType.UNCHANGED, outcomes.get(7).type());
        assertEquals(3L, rerun.sourceVersion);
        assertEquals(3, result.count(KnowledgeDocumentService.BatchOutcomeType.REJECTED));
        assertEquals(6L, fresh.sourceVersion);
        assertEquals("git:abc", fresh.sourceRef);
        verify(store).create(any(), anyList(), eq("git:abc"));
        verify(store).update(eq(fresh), eq(1), anyList(), eq("git:abc"));
    }

    @Test
    void createAppliesDefaultsAndTitleFromHeading() {
        var created = service.create("alice", KB, create("processes/order", "# Order fulfilment\nsteps", null), KnowledgeChannel.WEB);

        assertEquals("/processes/order.md", created.path);
        assertEquals("Order fulfilment", created.title);
        assertEquals(KnowledgeValues.MANAGED_NATIVE, created.managedBy);
        assertEquals(KnowledgeValues.DOC_PUBLISHED, created.status);
        assertEquals(LocalDate.now().plusDays(90), created.staleAfter);
        assertEquals(1, created.version);
        verify(store).create(eq(created), anyList(), any());
    }

    @Test
    void pinningRequiresSpaceAdmin() {
        assertThrows(ForbiddenException.class, () -> service.create("alice", KB, create("/a.md", "x", Boolean.TRUE), KnowledgeChannel.WEB));
        grant(KnowledgeRole.ADMIN);
        var created = service.create("alice", KB, create("/a.md", "x", Boolean.TRUE), KnowledgeChannel.WEB);
        assertEquals(Boolean.TRUE, created.pinned);
    }

    @Test
    void updateRejectsExternalAndStaleBaseVersion() {
        var external = external("/site/a.md", 1L, "body");
        external.id = "doc-ext";
        when(store.get("doc-ext")).thenReturn(Optional.of(external));
        assertThrows(ConflictException.class, () -> service.update("alice", KB, "doc-ext", update(1, "new"), KnowledgeChannel.WEB));

        var nativeDoc = external("/guides/a.md", null, "body");
        nativeDoc.id = "doc-native";
        nativeDoc.managedBy = KnowledgeValues.MANAGED_NATIVE;
        nativeDoc.version = 3;
        when(store.get("doc-native")).thenReturn(Optional.of(nativeDoc));
        assertThrows(ConflictException.class, () -> service.update("alice", KB, "doc-native", update(2, "new"), KnowledgeChannel.WEB));
        verify(store, never()).update(any(), anyInt(), anyList(), any());

        when(store.update(any(), eq(3), anyList(), any())).thenReturn(Boolean.TRUE);
        var updated = service.update("alice", KB, "doc-native", update(3, "new body"), KnowledgeChannel.WEB);
        assertEquals(4, updated.version);
        assertEquals("new body", updated.content);
    }

    @Test
    void viewersCannotSeeDraftsOrDocumentsOfOtherSpaces() {
        grant(KnowledgeRole.VIEWER);
        var draft = external("/a.md", null, "draft");
        draft.id = "doc-draft";
        draft.status = KnowledgeValues.DOC_DRAFT;
        when(store.get("doc-draft")).thenReturn(Optional.of(draft));
        assertThrows(NotFoundException.class, () -> service.get("bob", KB, "doc-draft", null, KnowledgeChannel.WEB));

        var foreign = external("/b.md", null, "other");
        foreign.id = "doc-foreign";
        foreign.kbId = "kb-2";
        when(store.get("doc-foreign")).thenReturn(Optional.of(foreign));
        assertThrows(NotFoundException.class, () -> service.get("bob", KB, "doc-foreign", null, KnowledgeChannel.WEB));

        service.list("bob", KB, "/site", true, KnowledgeChannel.WEB);
        verify(store).list(KB, "/site", List.of(KnowledgeValues.DOC_PUBLISHED));
    }

    @Test
    void verifyExtendsStalePeriod() {
        var doc = external("/a.md", null, "x");
        doc.id = "doc-1";
        doc.staleAfter = LocalDate.now().minusDays(1);
        when(store.get("doc-1")).thenReturn(Optional.of(doc));

        var verified = service.verify("alice", KB, "doc-1", KnowledgeChannel.WEB);

        assertEquals("alice", verified.verifiedBy);
        assertEquals(LocalDate.now().plusDays(90), verified.staleAfter);
        verify(store).updateVerification(doc);
    }

    private void grant(KnowledgeRole role) {
        var access = new KnowledgeBaseService.Access(base, role);
        when(baseService.requireWritable(anyString(), eq(KB), any(), any())).thenReturn(access);
        when(baseService.get(anyString(), eq(KB), any(), any())).thenReturn(access);
    }

    private PgKnowledgeDocumentRow external(String path, Long sourceVersion, String content) {
        var row = new PgKnowledgeDocumentRow();
        row.id = "doc-" + path;
        row.kbId = KB;
        row.path = path;
        row.title = "t";
        row.managedBy = KnowledgeValues.MANAGED_EXTERNAL;
        row.status = KnowledgeValues.DOC_PUBLISHED;
        row.version = 1;
        row.sourceVersion = sourceVersion;
        row.content = content;
        row.contentSha256 = KnowledgeDocumentService.sha256(content);
        row.pinned = Boolean.FALSE;
        row.pinnedPriority = 100;
        return row;
    }

    private KnowledgeDocumentService.BatchItem item(String path, Long sourceVersion, String content) {
        return new KnowledgeDocumentService.BatchItem(path, null, null, content, null, "https://example.com" + path, sourceVersion);
    }

    private KnowledgeDocumentService.CreateDocument create(String path, String content, Boolean pinned) {
        return new KnowledgeDocumentService.CreateDocument(path, null, null, content, "Process", null, null, pinned, null, null);
    }

    private KnowledgeDocumentService.UpdateDocument update(int baseVersion, String content) {
        return new KnowledgeDocumentService.UpdateDocument(baseVersion, null, null, null, content, null, null, null, null, null, null, null);
    }
}
