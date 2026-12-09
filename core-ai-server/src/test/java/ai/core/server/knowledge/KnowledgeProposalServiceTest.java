package ai.core.server.knowledge;

import ai.core.server.knowledge.store.PgKnowledgeBaseRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import ai.core.server.knowledge.store.PgKnowledgeProposalRow;
import ai.core.server.knowledge.store.PgKnowledgeProposalStore;
import ai.core.server.knowledge.tool.KnowledgeProposeTool;
import ai.core.server.knowledge.tool.KnowledgeToolProvider;
import ai.core.server.knowledge.tool.KnowledgeToolScope;
import ai.core.tool.ToolCallResult;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KnowledgeProposalService} and {@link KnowledgeProposeTool}.
 *
 * @author xander
 */
class KnowledgeProposalServiceTest {
    private KnowledgeBaseService baseService;
    private KnowledgeDocumentService documentService;
    private PgKnowledgeDocumentStore documentStore;
    private PgKnowledgeProposalStore proposalStore;
    private KnowledgeProposalService service;

    @BeforeEach
    void setUp() {
        baseService = mock(KnowledgeBaseService.class);
        documentService = mock(KnowledgeDocumentService.class);
        documentStore = mock(PgKnowledgeDocumentStore.class);
        proposalStore = mock(PgKnowledgeProposalStore.class);
        service = new KnowledgeProposalService();
        service.baseService = baseService;
        service.documentService = documentService;
        service.documentStore = documentStore;
        service.proposalStore = proposalStore;

        var base = new PgKnowledgeBaseRow();
        base.id = "kb-1";
        base.name = "Biz Processes";
        base.status = KnowledgeValues.BASE_ACTIVE;
        when(baseService.requireWritable("u-1", "kb-1", KnowledgeRole.EDITOR, KnowledgeChannel.WEB))
            .thenReturn(new KnowledgeBaseService.Access(base, KnowledgeRole.EDITOR));
        when(baseService.requireWritable("u-1", "kb-1", KnowledgeRole.EDITOR, KnowledgeChannel.AGENT))
            .thenReturn(new KnowledgeBaseService.Access(base, KnowledgeRole.EDITOR));
        when(baseService.get("u-1", "kb-1", KnowledgeRole.VIEWER, KnowledgeChannel.AGENT))
            .thenReturn(new KnowledgeBaseService.Access(base, KnowledgeRole.EDITOR));
        when(proposalStore.inTransaction(any())).thenAnswer(invocation -> {
            Supplier<?> work = invocation.getArgument(0);
            return work.get();
        });
    }

    @Test
    void createAndApproveNewDocumentProposalAttachesCreatedDocId() {
        when(documentStore.findActiveByPath("kb-1", "/processes/refund.md", KnowledgeValues.DOC_ARCHIVED))
            .thenReturn(Optional.empty());
        var createdDoc = nativeDoc("doc-new", "/processes/refund.md", 1, "# Refund\nSteps");
        when(documentService.createInTransaction(eq("u-1"), eq("kb-1"), any(), any(), eq(KnowledgeChannel.WEB))).thenReturn(createdDoc);
        when(proposalStore.transition(eq("kb-1"), any(), eq(KnowledgeValues.PROPOSAL_PENDING), any())).thenReturn(Boolean.TRUE);

        var proposal = service.create("u-1", "kb-1", new KnowledgeProposalService.CreateProposal(
            "create", null, "/processes/refund", null, null, null, "# Refund\r\nSteps", "Process", null,
            "document refund workflow", "session:s-1", null, "s-1"), KnowledgeChannel.WEB);

        assertEquals(KnowledgeValues.PROPOSAL_CREATE, proposal.patchMode);
        assertEquals("/processes/refund.md", proposal.targetPath);
        assertEquals("Refund", proposal.title);
        assertEquals("# Refund\nSteps", proposal.newText);

        when(proposalStore.get("kb-1", proposal.id)).thenReturn(Optional.of(proposal));
        var approved = service.approve("u-1", "kb-1", proposal.id, new KnowledgeProposalService.ReviewProposal("LGTM", Boolean.FALSE), KnowledgeChannel.WEB);

        assertEquals(KnowledgeValues.PROPOSAL_APPROVED, approved.status);
        assertEquals("doc-new", approved.targetDocumentId);
        var order = inOrder(proposalStore, documentService);
        order.verify(proposalStore).transition(eq("kb-1"), eq(proposal.id), eq(KnowledgeValues.PROPOSAL_PENDING), any());
        order.verify(documentService).createInTransaction(eq("u-1"), eq("kb-1"), any(), eq("proposal:" + proposal.id), eq(KnowledgeChannel.WEB));
        order.verify(proposalStore).attachTargetDocument("kb-1", proposal.id, "doc-new");
    }

    @Test
    void concurrentReviewPreventsDocumentWriteAndOversizedProposalIsRejected() {
        var proposal = new PgKnowledgeProposalRow();
        proposal.id = "p-race";
        proposal.kbId = "kb-1";
        proposal.patchMode = KnowledgeValues.PROPOSAL_CREATE;
        proposal.targetPath = "/notes/race.md";
        proposal.newText = "body";
        proposal.status = KnowledgeValues.PROPOSAL_PENDING;
        when(proposalStore.get("kb-1", "p-race")).thenReturn(Optional.of(proposal));
        when(proposalStore.transition(eq("kb-1"), eq("p-race"), eq(KnowledgeValues.PROPOSAL_PENDING), any())).thenReturn(Boolean.FALSE);

        assertThrows(ConflictException.class, () -> service.approve("u-1", "kb-1", "p-race", null, KnowledgeChannel.WEB));
        verify(documentService, never()).createInTransaction(any(), any(), any(), any(), any());

        var oversized = "x".repeat(KnowledgeValues.MAX_DOCUMENT_BYTES + 1);
        assertThrows(BadRequestException.class, () -> service.create("u-1", "kb-1", new KnowledgeProposalService.CreateProposal(
            "CREATE", null, "/notes/big.md", null, null, null, oversized, null, null, "too big", null, null, null), KnowledgeChannel.WEB));
    }

    @Test
    void rejectsExternalOrNonPublishedDocumentTargets() {
        var external = nativeDoc("doc-ext", "/eng/spec.md", 2, "content");
        external.managedBy = KnowledgeValues.MANAGED_EXTERNAL;
        when(documentStore.get("doc-ext")).thenReturn(Optional.of(external));

        assertThrows(ConflictException.class, () -> service.create("u-1", "kb-1", new KnowledgeProposalService.CreateProposal(
            "APPEND", "doc-ext", null, 2, null, null, "extra", null, null, "add note", null, null, null), KnowledgeChannel.WEB));

        var draft = nativeDoc("doc-draft", "/notes/wip.md", 1, "wip");
        draft.status = KnowledgeValues.DOC_DRAFT;
        when(documentStore.get("doc-draft")).thenReturn(Optional.of(draft));

        assertThrows(ConflictException.class, () -> service.create("u-1", "kb-1", new KnowledgeProposalService.CreateProposal(
            "APPEND", "doc-draft", null, 1, null, null, "extra", null, null, "add note", null, null, null), KnowledgeChannel.WEB));
    }

    @Test
    void replaceSectionEnforcesUniquenessVersionCasAndShrinkageConfirmation() {
        var content = "# Refund\n\n## Limits\nMaximum refund window is 30 days for all standard orders and requires manager approval above 500 RMB.\n\n## Exceptions\nCross-border orders are final.";
        var doc = nativeDoc("doc-1", "/processes/refund.md", 3, content);
        when(documentStore.get("doc-1")).thenReturn(Optional.of(doc));

        assertThrows(BadRequestException.class, () -> service.create("u-1", "kb-1", new KnowledgeProposalService.CreateProposal(
            "REPLACE_SECTION", "doc-1", null, 3, null, "orders", "changed", null, null, "ambiguous", null, null, null), KnowledgeChannel.WEB));

        var proposal = service.create("u-1", "kb-1", new KnowledgeProposalService.CreateProposal(
            "REPLACE_SECTION", "doc-1", null, 3, "Limits",
            "Maximum refund window is 30 days for all standard orders and requires manager approval above 500 RMB.",
            "Max 14 days.", null, null, "tighten window", "session:s-2", null, "s-2"), KnowledgeChannel.WEB);

        when(proposalStore.get("kb-1", proposal.id)).thenReturn(Optional.of(proposal));
        when(proposalStore.transition(eq("kb-1"), eq(proposal.id), eq(KnowledgeValues.PROPOSAL_PENDING), any())).thenReturn(Boolean.TRUE);

        doc.version = 4;
        assertThrows(ConflictException.class, () -> service.approve("u-1", "kb-1", proposal.id, null, KnowledgeChannel.WEB));

        doc.version = 3;
        var shrinkError = assertThrows(ConflictException.class, () -> service.approve("u-1", "kb-1", proposal.id, null, KnowledgeChannel.WEB));
        assertEquals(KnowledgeValues.SHRINKAGE_ERROR_CODE, shrinkError.errorCode());

        var approved = service.approve("u-1", "kb-1", proposal.id, new KnowledgeProposalService.ReviewProposal("verified", Boolean.TRUE), KnowledgeChannel.WEB);
        assertEquals(KnowledgeValues.PROPOSAL_APPROVED, approved.status);

        var captor = ArgumentCaptor.forClass(KnowledgeDocumentService.UpdateDocument.class);
        verify(documentService).updateInTransaction(eq("u-1"), eq("kb-1"), eq("doc-1"), captor.capture(), eq("proposal:" + proposal.id), eq(KnowledgeChannel.WEB));
        assertTrue(captor.getValue().content().contains("Max 14 days."));
        assertTrue(captor.getValue().content().contains("Cross-border orders are final."));
    }

    @Test
    void rejectTransitionsPendingProposal() {
        var proposal = new PgKnowledgeProposalRow();
        proposal.id = "p-1";
        proposal.kbId = "kb-1";
        proposal.status = KnowledgeValues.PROPOSAL_PENDING;
        when(proposalStore.get("kb-1", "p-1")).thenReturn(Optional.of(proposal));
        when(proposalStore.transition(eq("kb-1"), eq("p-1"), eq(KnowledgeValues.PROPOSAL_PENDING), any())).thenReturn(Boolean.TRUE);

        var rejected = service.reject("u-1", "kb-1", "p-1", new KnowledgeProposalService.ReviewProposal("duplicate", null), KnowledgeChannel.WEB);

        assertEquals(KnowledgeValues.PROPOSAL_REJECTED, rejected.status);
        assertEquals("duplicate", rejected.reviewNote);
        assertNotNull(rejected.reviewedAt);
    }

    @Test
    void proposeToolOnlyRegisteredWhenAllowProposeEnabledAndEmitsMarker() {
        var searchService = mock(KnowledgeSearchService.class);
        var readOnlyScope = new KnowledgeToolScope(new KnowledgeToolScope.KnowledgeServices(searchService, baseService, service),
            "u-1", "s-1", "a-1", List.of("kb-1"), Set.of());
        assertFalse(new KnowledgeToolProvider(readOnlyScope).provide().containsKey(KnowledgeProposeTool.TOOL_NAME));

        var writeScope = new KnowledgeToolScope(new KnowledgeToolScope.KnowledgeServices(searchService, baseService, service),
            "u-1", "s-1", "a-1", List.of("kb-1"), Set.of("kb-1"));
        var provider = new KnowledgeToolProvider(writeScope);
        assertTrue(provider.provide().containsKey(KnowledgeProposeTool.TOOL_NAME));
        assertFalse(provider.inheritInSubagent());

        when(documentStore.findActiveByPath("kb-1", "/rules/tone.md", KnowledgeValues.DOC_ARCHIVED)).thenReturn(Optional.empty());
        var tool = provider.provide().get(KnowledgeProposeTool.TOOL_NAME);
        var result = tool.execute("{\"patch_mode\":\"CREATE\",\"path\":\"/rules/tone.md\",\"new_text\":\"# Tone\\nBe direct.\",\"reason\":\"capture rule\"}");

        assertEquals(ToolCallResult.Status.COMPLETED, result.getStatus());
        assertTrue(result.getResult().contains("kb_proposal:kb-1:"));
    }

    private PgKnowledgeDocumentRow nativeDoc(String id, String path, int version, String content) {
        var doc = new PgKnowledgeDocumentRow();
        doc.id = id;
        doc.kbId = "kb-1";
        doc.path = path;
        doc.docType = "Process";
        doc.managedBy = KnowledgeValues.MANAGED_NATIVE;
        doc.status = KnowledgeValues.DOC_PUBLISHED;
        doc.version = version;
        doc.content = content;
        doc.createdAt = ZonedDateTime.now();
        return doc;
    }
}
