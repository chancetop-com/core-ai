package ai.core.server.knowledge;

import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.CreateKnowledgeBaseRequest;
import ai.core.api.server.knowledge.CreateKnowledgeDocumentRequest;
import ai.core.api.server.knowledge.CreateKnowledgeProposalRequest;
import ai.core.api.server.knowledge.GetKnowledgeDocumentRequest;
import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.KnowledgeDocumentView;
import ai.core.api.server.knowledge.KnowledgeMemberView;
import ai.core.api.server.knowledge.KnowledgeProposalView;
import ai.core.api.server.knowledge.KnowledgeWebService;
import ai.core.api.server.knowledge.ListKnowledgeBasesResponse;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.ListKnowledgeMembersResponse;
import ai.core.api.server.knowledge.ListKnowledgeProposalsRequest;
import ai.core.api.server.knowledge.ListKnowledgeProposalsResponse;
import ai.core.api.server.knowledge.ListKnowledgeRevisionsResponse;
import ai.core.api.server.knowledge.PutKnowledgeMemberRequest;
import ai.core.api.server.knowledge.ReadKnowledgeRequest;
import ai.core.api.server.knowledge.ReadKnowledgeResponse;
import ai.core.api.server.knowledge.ReviewKnowledgeProposalRequest;
import ai.core.api.server.knowledge.SearchKnowledgeRequest;
import ai.core.api.server.knowledge.SearchKnowledgeResponse;
import ai.core.api.server.knowledge.TransferKnowledgeBaseOwnerRequest;
import ai.core.api.server.knowledge.UpdateKnowledgeBaseRequest;
import ai.core.api.server.knowledge.UpdateKnowledgeDocumentRequest;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.WebContext;

import java.util.List;

/**
 * REST surface for knowledge spaces, documents, search, read and change proposals.
 *
 * @author xander
 */
public class KnowledgeWebServiceImpl implements KnowledgeWebService {
    @Inject
    WebContext webContext;
    @Inject
    KnowledgeBaseService baseService;
    @Inject
    KnowledgeDocumentService documentService;
    @Inject
    KnowledgeSearchService searchService;
    @Inject
    KnowledgeProposalService proposalService;

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_MANAGE)
    public KnowledgeBaseView createBase(CreateKnowledgeBaseRequest request) {
        var access = baseService.create(userId(), new KnowledgeBaseService.CreateBase(request.name, request.description, request.visibility,
                request.allowCliAccess, request.pinnedBudget, request.defaultStaleDays));
        return KnowledgeViews.baseView(access);
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ListKnowledgeBasesResponse listBases() {
        var accesses = baseService.list(userId(), channel());
        var pinned = searchService.pinnedPaths(accesses.stream().map(access -> access.base().id).toList());
        var response = new ListKnowledgeBasesResponse();
        response.bases = accesses.stream().map(access -> KnowledgeViews.baseView(access, pinned)).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView getBase(String kbId) {
        return KnowledgeViews.baseView(baseService.get(userId(), kbId, KnowledgeRole.VIEWER, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView updateBase(String kbId, UpdateKnowledgeBaseRequest request) {
        var update = new KnowledgeBaseService.UpdateBase(request.name, request.description, request.visibility, request.allowCliAccess,
                request.pinnedBudget, request.defaultStaleDays);
        return KnowledgeViews.baseView(baseService.update(userId(), kbId, update, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView transferOwner(String kbId, TransferKnowledgeBaseOwnerRequest request) {
        return KnowledgeViews.baseView(baseService.transferOwner(userId(), kbId, request.userId, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView archiveBase(String kbId) {
        return KnowledgeViews.baseView(baseService.archive(userId(), kbId, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public void deleteBase(String kbId) {
        baseService.delete(userId(), kbId, channel());
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ListKnowledgeMembersResponse listMembers(String kbId) {
        var response = new ListKnowledgeMembersResponse();
        response.members = baseService.listMembers(userId(), kbId, channel()).stream().map(KnowledgeViews::memberView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeMemberView putMember(String kbId, String memberUserId, PutKnowledgeMemberRequest request) {
        return KnowledgeViews.memberView(baseService.putMember(userId(), kbId, memberUserId, request.role, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public void deleteMember(String kbId, String memberUserId) {
        baseService.deleteMember(userId(), kbId, memberUserId, channel());
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ListKnowledgeDocumentsResponse listDocuments(String kbId, ListKnowledgeDocumentsRequest request) {
        var prefix = request != null ? request.prefix : null;
        var includeArchived = request != null && Boolean.TRUE.equals(request.includeArchived);
        var response = new ListKnowledgeDocumentsResponse();
        response.documents = documentService.list(userId(), kbId, prefix, includeArchived, channel()).stream()
                .map(KnowledgeViews::summaryView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeDocumentView createDocument(String kbId, CreateKnowledgeDocumentRequest request) {
        var create = new KnowledgeDocumentService.CreateDocument(request.path, request.title, request.summary, request.content,
                request.docType, request.status, request.staleAfter, request.pinned, request.pinnedPriority, request.changeNote);
        return KnowledgeViews.documentView(documentService.create(userId(), kbId, create, channel()), null);
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public BatchUpsertKnowledgeDocumentsResponse batchUpsert(String kbId, BatchUpsertKnowledgeDocumentsRequest request) {
        var items = request.items.stream()
                .map(item -> new KnowledgeDocumentService.BatchItem(item.path, item.title, item.summary, item.content, item.docType,
                        item.sourceUrl, item.sourceVersion))
                .toList();
        var result = documentService.batchUpsert(userId(), kbId, items, request.sourceRef, channel());
        var response = new BatchUpsertKnowledgeDocumentsResponse();
        response.results = result.outcomes().stream().map(KnowledgeViews::batchOutcomeView).toList();
        response.created = result.count(KnowledgeDocumentService.BatchOutcomeType.CREATED);
        response.updated = result.count(KnowledgeDocumentService.BatchOutcomeType.UPDATED);
        response.unchanged = result.count(KnowledgeDocumentService.BatchOutcomeType.UNCHANGED);
        response.skipped = result.count(KnowledgeDocumentService.BatchOutcomeType.SKIPPED_STALE);
        response.rejected = result.count(KnowledgeDocumentService.BatchOutcomeType.REJECTED);
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeDocumentView getDocument(String kbId, String docId, GetKnowledgeDocumentRequest request) {
        var version = request != null ? request.version : null;
        var read = documentService.get(userId(), kbId, docId, version, channel());
        return KnowledgeViews.documentView(read.document(), read.revision());
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeDocumentView updateDocument(String kbId, String docId, UpdateKnowledgeDocumentRequest request) {
        var update = new KnowledgeDocumentService.UpdateDocument(request.baseVersion, request.path, request.title, request.summary,
                request.content, request.docType, request.status, request.staleAfter, request.clearStaleAfter, request.pinned,
                request.pinnedPriority, request.changeNote);
        return KnowledgeViews.documentView(documentService.update(userId(), kbId, docId, update, channel()), null);
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeDocumentView verifyDocument(String kbId, String docId) {
        return KnowledgeViews.documentView(documentService.verify(userId(), kbId, docId, channel()), null);
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public void archiveDocument(String kbId, String docId) {
        documentService.archive(userId(), kbId, docId, channel());
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ListKnowledgeRevisionsResponse listRevisions(String kbId, String docId) {
        var response = new ListKnowledgeRevisionsResponse();
        response.revisions = documentService.listRevisions(userId(), kbId, docId, channel()).stream()
                .map(KnowledgeViews::revisionView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public SearchKnowledgeResponse search(String kbId, SearchKnowledgeRequest request) {
        var result = searchService.search(new KnowledgeSearchService.SearchRequest(userId(), List.of(kbId), request.query, request.prefix,
                request.excludeDocId, request.limit, channel(), null, null));
        var response = new SearchKnowledgeResponse();
        response.query = result.query();
        response.parsedTerms = result.parsedTerms();
        response.hits = result.ranked().hits().stream().map(KnowledgeViews::hitView).toList();
        response.weakMatch = result.ranked().weakMatch();
        response.bestCoverage = result.ranked().bestCoverage();
        response.hint = result.ranked().hint();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ReadKnowledgeResponse read(String kbId, ReadKnowledgeRequest request) {
        var result = searchService.read(new KnowledgeSearchService.ReadRequest(userId(), kbId, request.docId, request.path, request.version,
                request.startLine, request.maxLines, channel(), false));
        return KnowledgeViews.readResponse(result);
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ListKnowledgeProposalsResponse listProposals(String kbId, ListKnowledgeProposalsRequest request) {
        var status = request != null ? request.status : null;
        var limit = request != null ? request.limit : null;
        var response = new ListKnowledgeProposalsResponse();
        response.proposals = proposalService.list(userId(), kbId, status, limit, channel()).stream()
                .map(KnowledgeViews::proposalView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeProposalView getProposal(String kbId, String proposalId) {
        return KnowledgeViews.proposalView(proposalService.get(userId(), kbId, proposalId, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeProposalView createProposal(String kbId, CreateKnowledgeProposalRequest request) {
        var create = new KnowledgeProposalService.CreateProposal(request.patchMode, request.targetDocumentId, request.targetPath,
                request.baseVersion, request.headingPath, request.oldText, request.newText, request.docType, request.title,
                request.reason, request.evidenceRef, request.staleAfter, request.sessionId);
        return KnowledgeViews.proposalView(proposalService.create(userId(), kbId, create, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeProposalView approveProposal(String kbId, String proposalId, ReviewKnowledgeProposalRequest request) {
        var review = request == null ? null : new KnowledgeProposalService.ReviewProposal(request.reviewNote, request.confirmShrinkage);
        return KnowledgeViews.proposalView(proposalService.approve(userId(), kbId, proposalId, review, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeProposalView rejectProposal(String kbId, String proposalId, ReviewKnowledgeProposalRequest request) {
        var review = request == null ? null : new KnowledgeProposalService.ReviewProposal(request.reviewNote, request.confirmShrinkage);
        return KnowledgeViews.proposalView(proposalService.reject(userId(), kbId, proposalId, review, channel()));
    }

    private String userId() {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        return userId;
    }

    private KnowledgeChannel channel() {
        return KnowledgeChannel.of(webContext.request());
    }
}
