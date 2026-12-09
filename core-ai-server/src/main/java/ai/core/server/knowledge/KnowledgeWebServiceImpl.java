package ai.core.server.knowledge;

import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentResult;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.CreateKnowledgeBaseRequest;
import ai.core.api.server.knowledge.CreateKnowledgeDocumentRequest;
import ai.core.api.server.knowledge.GetKnowledgeDocumentRequest;
import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import ai.core.api.server.knowledge.KnowledgeDocumentView;
import ai.core.api.server.knowledge.KnowledgeMemberView;
import ai.core.api.server.knowledge.KnowledgeRevisionView;
import ai.core.api.server.knowledge.KnowledgeWebService;
import ai.core.api.server.knowledge.ListKnowledgeBasesResponse;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.ListKnowledgeMembersResponse;
import ai.core.api.server.knowledge.ListKnowledgeRevisionsResponse;
import ai.core.api.server.knowledge.PutKnowledgeMemberRequest;
import ai.core.api.server.knowledge.TransferKnowledgeBaseOwnerRequest;
import ai.core.api.server.knowledge.UpdateKnowledgeBaseRequest;
import ai.core.api.server.knowledge.UpdateKnowledgeDocumentRequest;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeMemberRow;
import ai.core.server.knowledge.store.PgKnowledgeRevisionRow;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.WebContext;

import java.time.LocalDate;

/**
 * @author xander
 */
public class KnowledgeWebServiceImpl implements KnowledgeWebService {
    @Inject
    WebContext webContext;
    @Inject
    KnowledgeBaseService baseService;
    @Inject
    KnowledgeDocumentService documentService;

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_MANAGE)
    public KnowledgeBaseView createBase(CreateKnowledgeBaseRequest request) {
        var access = baseService.create(userId(), new KnowledgeBaseService.CreateBase(request.name, request.description, request.visibility,
                request.allowCliAccess, request.pinnedBudget, request.defaultStaleDays));
        return baseView(access);
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ListKnowledgeBasesResponse listBases() {
        var response = new ListKnowledgeBasesResponse();
        response.bases = baseService.list(userId(), channel()).stream().map(this::baseView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView getBase(String kbId) {
        return baseView(baseService.get(userId(), kbId, KnowledgeRole.VIEWER, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView updateBase(String kbId, UpdateKnowledgeBaseRequest request) {
        var update = new KnowledgeBaseService.UpdateBase(request.name, request.description, request.visibility, request.allowCliAccess,
                request.pinnedBudget, request.defaultStaleDays);
        return baseView(baseService.update(userId(), kbId, update, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView transferOwner(String kbId, TransferKnowledgeBaseOwnerRequest request) {
        return baseView(baseService.transferOwner(userId(), kbId, request.userId, channel()));
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeBaseView archiveBase(String kbId) {
        return baseView(baseService.archive(userId(), kbId, channel()));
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
        response.members = baseService.listMembers(userId(), kbId, channel()).stream().map(this::memberView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeMemberView putMember(String kbId, String memberUserId, PutKnowledgeMemberRequest request) {
        return memberView(baseService.putMember(userId(), kbId, memberUserId, request.role, channel()));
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
        response.documents = documentService.list(userId(), kbId, prefix, includeArchived, channel()).stream().map(this::summaryView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeDocumentView createDocument(String kbId, CreateKnowledgeDocumentRequest request) {
        var create = new KnowledgeDocumentService.CreateDocument(request.path, request.title, request.summary, request.content,
                request.docType, request.status, request.staleAfter, request.pinned, request.pinnedPriority, request.changeNote);
        return documentView(documentService.create(userId(), kbId, create, channel()), null);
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
        response.results = result.outcomes().stream().map(this::resultView).toList();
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
        return documentView(read.document(), read.revision());
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeDocumentView updateDocument(String kbId, String docId, UpdateKnowledgeDocumentRequest request) {
        var update = new KnowledgeDocumentService.UpdateDocument(request.baseVersion, request.path, request.title, request.summary,
                request.content, request.docType, request.status, request.staleAfter, request.clearStaleAfter, request.pinned,
                request.pinnedPriority, request.changeNote);
        return documentView(documentService.update(userId(), kbId, docId, update, channel()), null);
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public KnowledgeDocumentView verifyDocument(String kbId, String docId) {
        return documentView(documentService.verify(userId(), kbId, docId, channel()), null);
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
        response.revisions = documentService.listRevisions(userId(), kbId, docId, channel()).stream().map(this::revisionView).toList();
        return response;
    }

    private String userId() {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        return userId;
    }

    private KnowledgeChannel channel() {
        return KnowledgeChannel.of(webContext.request());
    }

    private KnowledgeBaseView baseView(KnowledgeBaseService.Access access) {
        var row = access.base();
        var view = new KnowledgeBaseView();
        view.id = row.id;
        view.name = row.name;
        view.description = row.description;
        view.ownerUserId = row.ownerUserId;
        view.visibility = row.visibility;
        view.allowCliAccess = row.allowCliAccess;
        view.pinnedBudget = row.pinnedBudget;
        view.defaultStaleDays = row.defaultStaleDays;
        view.status = row.status;
        view.myRole = access.role() != null ? access.role().name() : null;
        view.createdAt = row.createdAt;
        view.updatedAt = row.updatedAt;
        return view;
    }

    private KnowledgeMemberView memberView(PgKnowledgeMemberRow row) {
        var view = new KnowledgeMemberView();
        view.userId = row.userId;
        view.role = row.role;
        view.createdBy = row.createdBy;
        view.createdAt = row.createdAt;
        return view;
    }

    private KnowledgeDocumentSummaryView summaryView(PgKnowledgeDocumentRow row) {
        var view = new KnowledgeDocumentSummaryView();
        view.id = row.id;
        view.path = row.path;
        view.title = row.title;
        view.summary = row.summary;
        view.docType = row.docType;
        view.managedBy = row.managedBy;
        view.status = row.status;
        view.version = row.version;
        view.sourceUrl = row.sourceUrl;
        view.pinned = row.pinned;
        view.pinnedPriority = row.pinnedPriority;
        view.staleAfter = row.staleAfter;
        view.stale = stale(row.staleAfter);
        view.verifiedAt = row.verifiedAt;
        view.charCount = row.charCount;
        view.readCount = row.readCount;
        view.lastReadAt = row.lastReadAt;
        view.updatedBy = row.updatedBy;
        view.updatedAt = row.updatedAt;
        return view;
    }

    private KnowledgeDocumentView documentView(PgKnowledgeDocumentRow row, PgKnowledgeRevisionRow revision) {
        var view = new KnowledgeDocumentView();
        view.id = row.id;
        view.kbId = row.kbId;
        view.path = revision != null ? revision.path : row.path;
        view.title = revision != null ? revision.title : row.title;
        view.summary = row.summary;
        view.content = revision != null ? revision.content : row.content;
        view.docType = row.docType;
        view.managedBy = row.managedBy;
        view.status = revision != null ? revision.status : row.status;
        view.version = revision != null ? revision.version : row.version;
        view.currentVersion = row.version;
        view.sourceVersion = row.sourceVersion;
        view.sourceUrl = row.sourceUrl;
        view.sourceRef = revision != null ? revision.sourceRef : row.sourceRef;
        view.pinned = row.pinned;
        view.pinnedPriority = row.pinnedPriority;
        view.staleAfter = row.staleAfter;
        view.stale = stale(row.staleAfter);
        view.verifiedBy = row.verifiedBy;
        view.verifiedAt = row.verifiedAt;
        view.charCount = row.charCount;
        if (revision != null && revision.content != null) view.charCount = revision.content.length();
        view.createdBy = row.createdBy;
        view.createdAt = row.createdAt;
        view.updatedBy = revision != null ? revision.changedBy : row.updatedBy;
        view.updatedAt = revision != null ? revision.changedAt : row.updatedAt;
        return view;
    }

    private KnowledgeRevisionView revisionView(PgKnowledgeRevisionRow row) {
        var view = new KnowledgeRevisionView();
        view.version = row.version;
        view.path = row.path;
        view.title = row.title;
        view.status = row.status;
        view.changeNote = row.changeNote;
        view.sourceRef = row.sourceRef;
        view.changedBy = row.changedBy;
        view.changedAt = row.changedAt;
        return view;
    }

    private BatchUpsertKnowledgeDocumentResult resultView(KnowledgeDocumentService.BatchOutcome outcome) {
        var view = new BatchUpsertKnowledgeDocumentResult();
        view.path = outcome.path();
        view.documentId = outcome.documentId();
        view.outcome = outcome.type().name();
        view.version = outcome.version();
        view.message = outcome.message();
        return view;
    }

    private Boolean stale(LocalDate staleAfter) {
        return staleAfter != null && !staleAfter.isAfter(LocalDate.now());
    }
}
