package ai.core.server.knowledge;

import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import ai.core.server.knowledge.store.PgKnowledgeProposalRow;
import ai.core.server.knowledge.store.PgKnowledgeProposalStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.NotFoundException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Agent and CLI change proposals against NATIVE documents: supports CREATE, APPEND and REPLACE_SECTION only (no whole-file
 * overwrite), binds updates to immutable document_id + base_version CAS, and requires explicit confirmation when an edit
 * shrinks a document by more than 10%.
 *
 * @author xander
 */
public class KnowledgeProposalService {
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;
    private static final int MAX_REASON_LENGTH = 500;
    private static final int MAX_NOTE_LENGTH = 500;

    static String applyPatch(PgKnowledgeProposalRow proposal, PgKnowledgeDocumentRow target) {
        var current = target.content == null ? "" : target.content;
        if (KnowledgeValues.PROPOSAL_APPEND.equals(proposal.patchMode)) {
            var base = current.stripTrailing();
            var addition = proposal.newText.stripLeading();
            return base.isEmpty() ? addition : base + "\n\n" + addition;
        }
        if (KnowledgeValues.PROPOSAL_REPLACE_SECTION.equals(proposal.patchMode)) {
            return replaceUnique(current, proposal.headingPath, proposal.oldText, proposal.newText);
        }
        throw new BadRequestException("unsupported patch_mode: " + proposal.patchMode);
    }

    static String replaceUnique(String content, String headingPath, String oldText, String newText) {
        if (oldText == null || oldText.isEmpty()) {
            throw new BadRequestException("old_text is required for REPLACE_SECTION");
        }
        var region = sectionRange(content, headingPath);
        var slice = content.substring(region.start(), region.end());
        int first = slice.indexOf(oldText);
        if (first < 0) {
            throw new ConflictException("old_text was not found in the target document or section");
        }
        if (slice.indexOf(oldText, first + 1) >= 0) {
            throw new BadRequestException("old_text matches multiple places; pass a more specific old_text or heading_path");
        }
        int absStart = region.start() + first;
        return content.substring(0, absStart) + newText + content.substring(absStart + oldText.length());
    }

    private static Range sectionRange(String content, String headingPath) {
        if (headingPath == null || headingPath.isBlank()) return new Range(0, content.length());
        var wanted = headingPath.trim();
        var sections = KnowledgeSectionSplitter.split("", content);
        var matched = sections.stream()
            .filter(s -> s.headingPath() != null && (s.headingPath().equalsIgnoreCase(wanted)
                || s.headingPath().toLowerCase(Locale.ROOT).endsWith(" > " + wanted.toLowerCase(Locale.ROOT))))
            .toList();
        if (matched.isEmpty()) throw new ConflictException("heading_path not found in target document: " + wanted);
        if (matched.size() > 1) throw new BadRequestException("heading_path matches multiple sections: " + wanted);
        var section = matched.getFirst();
        return lineRangeToCharRange(content, section.startLine(), section.endLine());
    }

    private static Range lineRangeToCharRange(String content, int startLine, int endLine) {
        var lines = content.split("\n", -1);
        int start = 0;
        int end = content.length();
        int cursor = 0;
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            if (lineNo == startLine) start = cursor;
            cursor += lines[i].length();
            if (lineNo == endLine) {
                end = cursor;
                break;
            }
            if (i + 1 < lines.length) cursor++;
        }
        return new Range(Math.min(start, content.length()), Math.min(end, content.length()));
    }

    static boolean exceedsShrinkageThreshold(String original, String merged) {
        if (original == null || original.isEmpty()) return false;
        int next = merged == null ? 0 : merged.length();
        return next * 10L < original.length() * 9L;
    }

    @Inject
    KnowledgeBaseService baseService;
    @Inject
    KnowledgeDocumentService documentService;
    @Inject
    PgKnowledgeDocumentStore documentStore;
    @Inject
    PgKnowledgeProposalStore proposalStore;

    public List<PgKnowledgeProposalRow> list(String userId, String kbId, String status, Integer limit, KnowledgeChannel channel) {
        baseService.get(userId, kbId, KnowledgeRole.VIEWER, channel);
        String parsedStatus = parseStatus(status);
        int bounded = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));
        return proposalStore.list(kbId, parsedStatus, bounded);
    }

    public PgKnowledgeProposalRow get(String userId, String kbId, String proposalId, KnowledgeChannel channel) {
        baseService.get(userId, kbId, KnowledgeRole.VIEWER, channel);
        return proposalStore.get(kbId, proposalId)
            .orElseThrow(() -> new NotFoundException("knowledge proposal not found, id=" + proposalId));
    }

    public PgKnowledgeProposalRow create(String userId, String kbId, CreateProposal request, KnowledgeChannel channel) {
        baseService.requireWritable(userId, kbId, KnowledgeRole.EDITOR, channel);
        var mode = parsePatchMode(request.patchMode());
        var reason = requireReason(request.reason());
        var newText = requireNewText(request.newText());
        var row = new PgKnowledgeProposalRow();
        row.id = UUID.randomUUID().toString();
        row.kbId = kbId;
        row.patchMode = mode;
        row.newText = newText;
        row.reason = reason;
        row.evidenceRef = trimOrNull(request.evidenceRef());
        row.staleAfter = request.staleAfter();
        row.status = KnowledgeValues.PROPOSAL_PENDING;
        row.proposedByUserId = userId;
        row.sessionId = trimOrNull(request.sessionId());
        row.createdAt = ZonedDateTime.now();
        if (KnowledgeValues.PROPOSAL_CREATE.equals(mode)) {
            populateCreateProposal(kbId, request, row);
        } else {
            populatePatchProposal(kbId, request, row);
        }
        proposalStore.insert(row);
        return row;
    }

    public PgKnowledgeProposalRow approve(String userId, String kbId, String proposalId, ReviewProposal request,
                                          KnowledgeChannel channel) {
        baseService.requireWritable(userId, kbId, KnowledgeRole.EDITOR, channel);
        var proposal = proposalStore.get(kbId, proposalId)
            .orElseThrow(() -> new NotFoundException("knowledge proposal not found, id=" + proposalId));
        if (!KnowledgeValues.PROPOSAL_PENDING.equals(proposal.status)) {
            throw new ConflictException("proposal is already " + proposal.status + ", id=" + proposalId);
        }
        String note = trimNote(request == null ? null : request.reviewNote());
        boolean confirmShrinkage = request != null && Boolean.TRUE.equals(request.confirmShrinkage());
        var now = ZonedDateTime.now();
        var decision = new PgKnowledgeProposalStore.ReviewDecision(KnowledgeValues.PROPOSAL_APPROVED, userId, now, note);
        String createdDocId = proposalStore.inTransaction(() -> {
            if (!proposalStore.transition(kbId, proposalId, KnowledgeValues.PROPOSAL_PENDING, decision)) {
                throw new ConflictException("proposal was reviewed concurrently, id=" + proposalId);
            }
            String docId = applyApprovedProposal(userId, kbId, proposal, confirmShrinkage, channel);
            if (docId != null) proposalStore.attachTargetDocument(kbId, proposalId, docId);
            return docId;
        });
        if (createdDocId != null) proposal.targetDocumentId = createdDocId;
        proposal.status = KnowledgeValues.PROPOSAL_APPROVED;
        proposal.reviewedBy = userId;
        proposal.reviewedAt = now;
        proposal.reviewNote = note;
        return proposal;
    }

    public PgKnowledgeProposalRow reject(String userId, String kbId, String proposalId, ReviewProposal request,
                                         KnowledgeChannel channel) {
        baseService.requireWritable(userId, kbId, KnowledgeRole.EDITOR, channel);
        var proposal = proposalStore.get(kbId, proposalId)
            .orElseThrow(() -> new NotFoundException("knowledge proposal not found, id=" + proposalId));
        if (!KnowledgeValues.PROPOSAL_PENDING.equals(proposal.status)) {
            throw new ConflictException("proposal is already " + proposal.status + ", id=" + proposalId);
        }
        var note = trimNote(request == null ? null : request.reviewNote());
        var now = ZonedDateTime.now();
        var decision = new PgKnowledgeProposalStore.ReviewDecision(KnowledgeValues.PROPOSAL_REJECTED, userId, now, note);
        if (!proposalStore.transition(kbId, proposalId, KnowledgeValues.PROPOSAL_PENDING, decision)) {
            throw new ConflictException("proposal was reviewed concurrently, id=" + proposalId);
        }
        proposal.status = KnowledgeValues.PROPOSAL_REJECTED;
        proposal.reviewedBy = userId;
        proposal.reviewedAt = now;
        proposal.reviewNote = note;
        return proposal;
    }

    private void populateCreateProposal(String kbId, CreateProposal request, PgKnowledgeProposalRow row) {
        var path = normalizePath(request.targetPath());
        if (documentStore.findActiveByPath(kbId, path, KnowledgeValues.DOC_ARCHIVED).isPresent()) {
            throw new ConflictException("an active document already exists at path=" + path + "; use APPEND or REPLACE_SECTION");
        }
        row.targetPath = path;
        row.docType = parseDocType(request.docType());
        row.title = KnowledgeDocumentService.title(request.title(), row.newText, path);
    }

    private void populatePatchProposal(String kbId, CreateProposal request, PgKnowledgeProposalRow row) {
        var doc = resolveTargetDocument(kbId, request.targetDocumentId(), request.targetPath());
        requirePatchableDocument(doc);
        if (request.baseVersion() != null && !Objects.equals(request.baseVersion(), doc.version)) {
            throw new ConflictException("target document version mismatch, base_version=" + request.baseVersion()
                + ", current=" + doc.version);
        }
        row.targetDocumentId = doc.id;
        row.targetPath = doc.path;
        row.baseVersion = doc.version;
        row.docType = request.docType() != null && !request.docType().isBlank() ? parseDocType(request.docType()) : doc.docType;
        row.title = trimOrNull(request.title());
        row.headingPath = trimOrNull(request.headingPath());
        row.oldText = normalizeOptionalText(request.oldText(), "old_text");
        if (KnowledgeValues.PROPOSAL_REPLACE_SECTION.equals(row.patchMode)) {
            replaceUnique(doc.content == null ? "" : doc.content, row.headingPath, row.oldText, row.newText);
        }
    }

    private String applyApprovedProposal(String userId, String kbId, PgKnowledgeProposalRow proposal,
                                         boolean confirmShrinkage, KnowledgeChannel channel) {
        var sourceRef = "proposal:" + proposal.id;
        var changeNote = "Approved proposal " + proposal.id + ": " + proposal.reason;
        if (KnowledgeValues.PROPOSAL_CREATE.equals(proposal.patchMode)) {
            var created = documentService.createInTransaction(userId, kbId, new KnowledgeDocumentService.CreateDocument(
                proposal.targetPath, proposal.title, null, proposal.newText, proposal.docType,
                KnowledgeValues.DOC_PUBLISHED, proposal.staleAfter, Boolean.FALSE, null, changeNote), sourceRef, channel);
            return created.id;
        }
        if (proposal.targetDocumentId == null || proposal.targetDocumentId.isBlank()) {
            throw new ConflictException("proposal is missing target_document_id, id=" + proposal.id);
        }
        var doc = documentStore.get(proposal.targetDocumentId)
            .filter(d -> kbId.equals(d.kbId))
            .orElseThrow(() -> new ConflictException("target document no longer exists, id=" + proposal.targetDocumentId));
        requirePatchableDocument(doc);
        if (!Objects.equals(proposal.baseVersion, doc.version)) {
            throw new ConflictException("target document changed since proposal was created, base_version="
                + proposal.baseVersion + ", current=" + doc.version);
        }
        var merged = applyPatch(proposal, doc);
        if (!confirmShrinkage && exceedsShrinkageThreshold(doc.content, merged)) {
            throw new ConflictException("approving this proposal reduces document length by more than 10% ("
                + doc.content.length() + " -> " + merged.length()
                + " chars); re-submit with confirm_shrinkage=true to confirm", KnowledgeValues.SHRINKAGE_ERROR_CODE);
        }
        documentService.updateInTransaction(userId, kbId, doc.id, new KnowledgeDocumentService.UpdateDocument(
            proposal.baseVersion, null, proposal.title, null, merged, proposal.docType,
            null, proposal.staleAfter, null, null, null, changeNote), sourceRef, channel);
        return null;
    }

    private PgKnowledgeDocumentRow resolveTargetDocument(String kbId, String docId, String path) {
        if (docId != null && !docId.isBlank()) {
            return documentStore.get(docId.trim())
                .filter(d -> kbId.equals(d.kbId))
                .orElseThrow(() -> new NotFoundException("target document not found, id=" + docId));
        }
        if (path != null && !path.isBlank()) {
            var normalized = normalizePath(path);
            return documentStore.findActiveByPath(kbId, normalized, KnowledgeValues.DOC_ARCHIVED)
                .orElseThrow(() -> new NotFoundException("target document not found, path=" + normalized));
        }
        throw new BadRequestException("target_document_id or target_path is required for " + KnowledgeValues.PROPOSAL_APPEND
            + " / " + KnowledgeValues.PROPOSAL_REPLACE_SECTION);
    }

    private void requirePatchableDocument(PgKnowledgeDocumentRow doc) {
        if (KnowledgeValues.MANAGED_EXTERNAL.equals(doc.managedBy)) {
            throw new ConflictException("EXTERNAL documents are read-only mirrors; edit the source repository instead, id=" + doc.id);
        }
        if (!KnowledgeValues.DOC_PUBLISHED.equals(doc.status)) {
            throw new ConflictException("proposals can only patch PUBLISHED NATIVE documents, status=" + doc.status + ", id=" + doc.id);
        }
    }

    private String parsePatchMode(String raw) {
        try {
            return KnowledgeValues.patchMode(raw);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
        }
    }

    private String parseStatus(String raw) {
        try {
            return KnowledgeValues.proposalStatus(raw);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
        }
    }

    private String parseDocType(String raw) {
        try {
            return KnowledgeValues.docType(raw);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
        }
    }

    private String normalizePath(String raw) {
        try {
            return KnowledgeValues.normalizePath(raw);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
        }
    }

    private String requireReason(String raw) {
        if (raw == null || raw.isBlank()) throw new BadRequestException("reason is required");
        var trimmed = raw.trim();
        if (trimmed.length() > MAX_REASON_LENGTH) {
            throw new BadRequestException("reason is longer than " + MAX_REASON_LENGTH + " characters");
        }
        return trimmed;
    }

    private String requireNewText(String raw) {
        if (raw == null || raw.isBlank()) throw new BadRequestException("new_text is required");
        return normalizeOptionalText(raw, "new_text");
    }

    private String normalizeOptionalText(String raw, String field) {
        if (raw == null) return null;
        var normalized = raw.replace("\r\n", "\n");
        if (normalized.getBytes(StandardCharsets.UTF_8).length > KnowledgeValues.MAX_DOCUMENT_BYTES) {
            throw new BadRequestException(field + " is larger than " + KnowledgeValues.MAX_DOCUMENT_BYTES + " bytes");
        }
        return normalized;
    }

    private String trimNote(String raw) {
        if (raw == null || raw.isBlank()) return null;
        var trimmed = raw.trim();
        return trimmed.length() <= MAX_NOTE_LENGTH ? trimmed : trimmed.substring(0, MAX_NOTE_LENGTH);
    }

    private String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return raw.trim();
    }

    private record Range(int start, int end) {
    }

    public record CreateProposal(String patchMode, String targetDocumentId, String targetPath, Integer baseVersion,
                                 String headingPath, String oldText, String newText, String docType, String title,
                                 String reason, String evidenceRef, LocalDate staleAfter, String sessionId) {
    }

    public record ReviewProposal(String reviewNote, Boolean confirmShrinkage) {
    }
}
