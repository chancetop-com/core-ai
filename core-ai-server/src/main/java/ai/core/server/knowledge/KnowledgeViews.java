package ai.core.server.knowledge;

import ai.core.api.server.knowledge.BatchUpsertKnowledgeDocumentResult;
import ai.core.api.server.knowledge.KnowledgeBaseView;
import ai.core.api.server.knowledge.KnowledgeDocumentSummaryView;
import ai.core.api.server.knowledge.KnowledgeDocumentView;
import ai.core.api.server.knowledge.KnowledgeLinkedDocumentView;
import ai.core.api.server.knowledge.KnowledgeMemberView;
import ai.core.api.server.knowledge.KnowledgeProposalView;
import ai.core.api.server.knowledge.KnowledgeRevisionView;
import ai.core.api.server.knowledge.KnowledgeSearchHitView;
import ai.core.api.server.knowledge.ReadKnowledgeResponse;
import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeMemberRow;
import ai.core.server.knowledge.store.PgKnowledgeProposalRow;
import ai.core.server.knowledge.store.PgKnowledgeRevisionRow;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Static view mappers shared by {@link KnowledgeWebServiceImpl}.
 *
 * @author xander
 */
final class KnowledgeViews {
    static KnowledgeBaseView baseView(KnowledgeBaseService.Access access, Map<String, List<String>> pinned) {
        var view = baseView(access);
        view.pinnedPaths = pinned.getOrDefault(access.base().id, List.of());
        return view;
    }

    static KnowledgeBaseView baseView(KnowledgeBaseService.Access access) {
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

    static KnowledgeMemberView memberView(PgKnowledgeMemberRow row) {
        var view = new KnowledgeMemberView();
        view.userId = row.userId;
        view.role = row.role;
        view.createdBy = row.createdBy;
        view.createdAt = row.createdAt;
        return view;
    }

    static KnowledgeDocumentSummaryView summaryView(PgKnowledgeDocumentRow row) {
        var view = new KnowledgeDocumentSummaryView();
        view.id = row.id;
        view.path = row.path;
        view.docType = row.docType;
        view.managedBy = row.managedBy;
        view.title = row.title;
        view.summary = row.summary;
        view.version = row.version;
        view.sourceUrl = row.sourceUrl;
        view.staleAfter = row.staleAfter;
        view.stale = stale(row.staleAfter);
        view.verifiedAt = row.verifiedAt;
        view.pinned = row.pinned;
        view.pinnedPriority = row.pinnedPriority;
        view.status = row.status;
        view.charCount = row.charCount;
        view.readCount = row.readCount;
        view.lastReadAt = row.lastReadAt;
        view.updatedBy = row.updatedBy;
        view.updatedAt = row.updatedAt;
        return view;
    }

    static KnowledgeDocumentView documentView(PgKnowledgeDocumentRow row, PgKnowledgeRevisionRow revision) {
        var view = new KnowledgeDocumentView();
        view.id = row.id;
        view.kbId = row.kbId;
        view.path = revision != null ? revision.path : row.path;
        view.docType = row.docType;
        view.managedBy = row.managedBy;
        view.title = revision != null ? revision.title : row.title;
        view.summary = row.summary;
        view.content = revision != null ? revision.content : row.content;
        view.version = revision != null ? revision.version : row.version;
        view.currentVersion = row.version;
        view.sourceVersion = row.sourceVersion;
        view.sourceUrl = row.sourceUrl;
        view.sourceRef = revision != null ? revision.sourceRef : row.sourceRef;
        view.staleAfter = row.staleAfter;
        view.stale = stale(row.staleAfter);
        view.verifiedBy = row.verifiedBy;
        view.verifiedAt = row.verifiedAt;
        view.pinned = row.pinned;
        view.pinnedPriority = row.pinnedPriority;
        view.status = revision != null ? revision.status : row.status;
        view.charCount = view.content != null ? view.content.length() : 0;
        view.createdBy = row.createdBy;
        view.createdAt = row.createdAt;
        view.updatedBy = revision != null ? revision.changedBy : row.updatedBy;
        view.updatedAt = revision != null ? revision.changedAt : row.updatedAt;
        return view;
    }

    static KnowledgeRevisionView revisionView(PgKnowledgeRevisionRow row) {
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

    static BatchUpsertKnowledgeDocumentResult batchOutcomeView(KnowledgeDocumentService.BatchOutcome outcome) {
        var view = new BatchUpsertKnowledgeDocumentResult();
        view.path = outcome.path();
        view.documentId = outcome.documentId();
        view.outcome = outcome.type().name();
        view.version = outcome.version();
        view.message = outcome.message();
        return view;
    }

    static KnowledgeSearchHitView hitView(KnowledgeSearchRanker.Hit hit) {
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

    static ReadKnowledgeResponse readResponse(KnowledgeSearchService.ReadResult result) {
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
        response.links = result.links().stream().map(KnowledgeViews::linkedView).toList();
        return response;
    }

    static KnowledgeProposalView proposalView(PgKnowledgeProposalRow row) {
        var view = new KnowledgeProposalView();
        view.id = row.id;
        view.kbId = row.kbId;
        view.patchMode = row.patchMode;
        view.targetDocumentId = row.targetDocumentId;
        view.targetPath = row.targetPath;
        view.baseVersion = row.baseVersion;
        view.headingPath = row.headingPath;
        view.oldText = row.oldText;
        view.newText = row.newText;
        view.docType = row.docType;
        view.title = row.title;
        view.reason = row.reason;
        view.evidenceRef = row.evidenceRef;
        view.staleAfter = row.staleAfter;
        view.status = row.status;
        view.proposedByUserId = row.proposedByUserId;
        view.sessionId = row.sessionId;
        view.reviewedBy = row.reviewedBy;
        view.reviewedAt = row.reviewedAt;
        view.reviewNote = row.reviewNote;
        view.createdAt = row.createdAt;
        return view;
    }

    private static KnowledgeLinkedDocumentView linkedView(KnowledgeSearchService.LinkedDocument link) {
        var view = new KnowledgeLinkedDocumentView();
        view.docId = link.docId();
        view.path = link.path();
        view.title = link.title();
        return view;
    }

    private static boolean stale(LocalDate staleAfter) {
        return staleAfter != null && !staleAfter.isAfter(LocalDate.now());
    }

    private KnowledgeViews() {
    }
}
