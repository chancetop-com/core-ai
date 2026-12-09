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
import ai.core.api.server.knowledge.KnowledgeLinkedDocumentView;
import ai.core.api.server.knowledge.KnowledgeMemberView;
import ai.core.api.server.knowledge.KnowledgeRevisionView;
import ai.core.api.server.knowledge.KnowledgeWebService;
import ai.core.api.server.knowledge.ListKnowledgeBasesResponse;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsRequest;
import ai.core.api.server.knowledge.ListKnowledgeDocumentsResponse;
import ai.core.api.server.knowledge.ListKnowledgeMembersResponse;
import ai.core.api.server.knowledge.ListKnowledgeRevisionsResponse;
import ai.core.api.server.knowledge.KnowledgeSearchHitView;
import ai.core.api.server.knowledge.PutKnowledgeMemberRequest;
import ai.core.api.server.knowledge.ReadKnowledgeRequest;
import ai.core.api.server.knowledge.ReadKnowledgeResponse;
import ai.core.api.server.knowledge.SearchKnowledgeRequest;
import ai.core.api.server.knowledge.SearchKnowledgeResponse;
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
import java.util.List;
import java.util.Map;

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
    @Inject
    KnowledgeSearchService searchService;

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
        var accesses = baseService.list(userId(), channel());
        var pinned = searchService.pinnedPaths(accesses.stream().map(access -> access.base().id).toList());
        var response = new ListKnowledgeBasesResponse();
        response.bases = accesses.stream().map(access -> baseView(access, pinned)).toList();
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

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public SearchKnowledgeResponse search(String kbId, SearchKnowledgeRequest request) {
        var userId = userId();
        var result = searchService.search(new KnowledgeSearchService.SearchRequest(userId, List.of(kbId), request.query, request.prefix,
            request.excludeDocId, request.limit, channel(), null, null));
        var response = new SearchKnowledgeResponse();
        response.query = result.query();
        response.parsedTerms = result.parsedTerms();
        response.hits = result.ranked().hits().stream().map(this::hitView).toList();
        response.weakMatch = result.ranked().weakMatch();
        response.bestCoverage = result.ranked().bestCoverage();
        response.hint = result.ranked().hint();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.KNOWLEDGE_VIEW)
    public ReadKnowledgeResponse read(String kbId, ReadKnowledgeRequest request) {
        var userId = userId();
        var result = searchService.read(new KnowledgeSearchService.ReadRequest(userId, kbId, request.docId, request.path, request.version,
            request.startLine, request.maxLines, channel(), false));
        var doc = result.document();
        var slice = result.slice();
        var response = new ReadKnowledgeResponse();
        response.kbId = result.kbId();
        response.docId = doc.id;
        response.path = result.path();
        response.title = result.title();
        response.docVersion = result.version();
        response.currentVersion = doc.version;
        response.managedBy = doc.managedBy;
        response.untrusted = KnowledgeValues.MANAGED_EXTERNAL.equals(doc.managedBy);
        response.sourceUrl = doc.sourceUrl;
        response.stale = stale(doc.staleAfter);
        response.staleAfter = doc.staleAfter;
        response.verifiedAt = doc.verifiedAt;
        response.startLine = slice.startLine();
        response.endLine = slice.endLine();
        response.totalLines = slice.totalLines();
        response.nextStartLine = slice.nextStartLine();
        response.content = String.join("\n", slice.lines());
        response.citation = KnowledgeSearchService.citation(result.kbId(), doc.id, result.version(), slice.startLine(),
            Math.max(slice.startLine(), slice.endLine()));
        response.links = result.links().stream().map(this::linkedView).toList();
        return response;
    }

    private KnowledgeLinkedDocumentView linkedView(KnowledgeSearchService.LinkedDocument link) {
        var view = new KnowledgeLinkedDocumentView();
        view.docId = link.docId();
        view.path = link.path();
        view.title = link.title();
        return view;
    }

    private KnowledgeSearchHitView hitView(KnowledgeSearchRanker.Hit hit) {
        var candidate = hit.candidate();
        var view = new KnowledgeSearchHitView();
        view.kbId = candidate.kbId();
        view.docId = candidate.documentId();
        view.path = candidate.path();
        view.title = candidate.title();
        view.docVersion = candidate.version();
        view.headingPath = candidate.headingPath();
        view.snippet = hit.snippet();
        view.snippetStartLine = hit.snippetStartLine();
        view.snippetEndLine = hit.snippetEndLine();
        view.sectionStartLine = candidate.startLine();
        view.sectionEndLine = candidate.endLine();
        view.score = hit.score();
        view.coverage = hit.coverage();
        view.managedBy = candidate.managedBy();
        view.pinned = candidate.pinned();
        view.stale = stale(candidate.staleAfter());
        view.staleAfter = candidate.staleAfter();
        view.verifiedAt = candidate.verifiedAt();
        view.citation = KnowledgeSearchService.citation(candidate.kbId(), candidate.documentId(), candidate.version(),
            hit.snippetStartLine(), hit.snippetEndLine());
        return view;
    }

    private String userId() {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        return userId;
    }

    private KnowledgeChannel channel() {
        return KnowledgeChannel.of(webContext.request());
    }

    private KnowledgeBaseView baseView(KnowledgeBaseService.Access access, Map<String, List<String>> pinned) {
        var view = baseView(access);
        view.pinnedPaths = pinned.getOrDefault(access.base().id, List.of());
        return view;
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
