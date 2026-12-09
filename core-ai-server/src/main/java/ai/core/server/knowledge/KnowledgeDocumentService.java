package ai.core.server.knowledge;

import ai.core.server.knowledge.store.PgKnowledgeDocumentRow;
import ai.core.server.knowledge.store.PgKnowledgeDocumentStore;
import ai.core.server.knowledge.store.PgKnowledgeRevisionRow;
import core.framework.db.UncheckedSQLException;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Document reads and writes inside a knowledge space: NATIVE documents are edited directly by editors with revisions,
 * EXTERNAL documents are read-only mirrors that only {@link #batchUpsert} may change, guarded by monotonic source versions.
 *
 * @author xander
 */
public class KnowledgeDocumentService {
    private static final String SOURCE_MANUAL = "manual";
    private static final String SOURCE_BATCH = "batch-upsert";

    static String title(String requested, String content, String path) {
        if (requested != null && !requested.isBlank()) return requested.trim();
        for (var line : content.split("\n", 50)) {
            var trimmed = line.trim();
            if (trimmed.startsWith("# ")) return trimmed.substring(2).trim();
        }
        return KnowledgeValues.titleFromPath(path);
    }

    static String sha256(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new Error(e);
        }
    }

    private static long contentBytes(String content) {
        return content == null ? 0 : content.getBytes(StandardCharsets.UTF_8).length;
    }

    @Inject
    KnowledgeBaseService baseService;
    @Inject
    PgKnowledgeDocumentStore documentStore;

    public List<PgKnowledgeDocumentRow> list(String userId, String kbId, String prefix, boolean includeArchived, KnowledgeChannel channel) {
        var access = baseService.get(userId, kbId, KnowledgeRole.VIEWER, channel);
        var normalizedPrefix = prefix(prefix);
        List<String> statuses;
        if (!access.role().atLeast(KnowledgeRole.EDITOR)) {
            statuses = List.of(KnowledgeValues.DOC_PUBLISHED);
        } else if (includeArchived) {
            statuses = List.of();
        } else {
            statuses = List.of(KnowledgeValues.DOC_DRAFT, KnowledgeValues.DOC_PUBLISHED);
        }
        return documentStore.list(kbId, normalizedPrefix, statuses);
    }

    public DocumentRead get(String userId, String kbId, String docId, Integer version, KnowledgeChannel channel) {
        var access = baseService.get(userId, kbId, KnowledgeRole.VIEWER, channel);
        var doc = visibleDocument(kbId, docId, access.role());
        if (version == null || version.equals(doc.version)) return new DocumentRead(doc, null);
        var revision = documentStore.getRevision(docId, version)
                .orElseThrow(() -> new NotFoundException("document revision not found, id=" + docId + ", version=" + version));
        return new DocumentRead(doc, revision);
    }

    public List<PgKnowledgeRevisionRow> listRevisions(String userId, String kbId, String docId, KnowledgeChannel channel) {
        var access = baseService.get(userId, kbId, KnowledgeRole.VIEWER, channel);
        visibleDocument(kbId, docId, access.role());
        return documentStore.listRevisions(docId);
    }

    public PgKnowledgeDocumentRow create(String userId, String kbId, CreateDocument request, KnowledgeChannel channel) {
        return createInternal(userId, kbId, request, SOURCE_MANUAL, channel, true);
    }

    PgKnowledgeDocumentRow createInTransaction(String userId, String kbId, CreateDocument request, String sourceRef, KnowledgeChannel channel) {
        return createInternal(userId, kbId, request, sourceRef, channel, false);
    }

    private PgKnowledgeDocumentRow createInternal(String userId, String kbId, CreateDocument request, String sourceRef, KnowledgeChannel channel, boolean openTx) {
        var access = baseService.requireWritable(userId, kbId, KnowledgeRole.EDITOR, channel);
        if (Boolean.TRUE.equals(request.pinned())) requirePinning(access.role(), true);
        var path = path(request.path());
        var content = content(request.content());
        requireQuota(kbId, 1, contentBytes(content));
        var now = ZonedDateTime.now();
        var row = new PgKnowledgeDocumentRow();
        row.id = UUID.randomUUID().toString();
        row.kbId = kbId;
        row.path = path;
        row.docType = docType(request.docType());
        row.managedBy = KnowledgeValues.MANAGED_NATIVE;
        row.title = title(request.title(), content, path);
        row.summary = KnowledgeValues.extractSummary(request.summary(), content);
        row.version = 1;
        row.sourceRef = sourceRef != null ? sourceRef : SOURCE_MANUAL;
        row.staleAfter = request.staleAfter() != null ? request.staleAfter() : defaultStaleAfter(access.base().defaultStaleDays);
        row.pinned = Boolean.TRUE.equals(request.pinned());
        row.pinnedPriority = request.pinnedPriority() != null ? request.pinnedPriority() : 100;
        row.status = status(request.status());
        row.readCount = 0;
        row.createdBy = userId;
        row.createdAt = now;
        applyContent(row, content, userId, now);
        try {
            var sections = KnowledgeSectionSplitter.split(row.title, content);
            if (openTx) documentStore.create(row, sections, request.changeNote());
            else documentStore.createInTransaction(row, sections, request.changeNote());
        } catch (UncheckedSQLException e) {
            throw duplicatePath(e, path);
        }
        return row;
    }

    public PgKnowledgeDocumentRow update(String userId, String kbId, String docId, UpdateDocument request, KnowledgeChannel channel) {
        return updateInternal(new UpdateCall(userId, kbId, docId, request, SOURCE_MANUAL, channel, true));
    }

    PgKnowledgeDocumentRow updateInTransaction(String userId, String kbId, String docId, UpdateDocument request, String sourceRef, KnowledgeChannel channel) {
        return updateInternal(new UpdateCall(userId, kbId, docId, request, sourceRef, channel, false));
    }

    private PgKnowledgeDocumentRow updateInternal(UpdateCall call) {
        var request = call.request();
        var access = baseService.requireWritable(call.userId(), call.kbId(), KnowledgeRole.EDITOR, call.channel());
        var doc = document(call.kbId(), call.docId());
        if (KnowledgeValues.MANAGED_EXTERNAL.equals(doc.managedBy)) {
            throw new ConflictException("EXTERNAL documents are read-only, update the source and sync again, id=" + call.docId());
        }
        if (KnowledgeValues.DOC_ARCHIVED.equals(doc.status)) throw new ConflictException("document is archived, id=" + call.docId());
        if (!Objects.equals(request.baseVersion(), doc.version)) {
            throw new ConflictException("document was changed by someone else, base_version=" + request.baseVersion() + ", current=" + doc.version);
        }
        boolean pinChange = request.pinned() != null && !request.pinned().equals(doc.pinned)
                || request.pinnedPriority() != null && !request.pinnedPriority().equals(doc.pinnedPriority);
        requirePinning(access.role(), pinChange);
        int expectedVersion = doc.version;
        var now = ZonedDateTime.now();
        if (request.path() != null) doc.path = path(request.path());
        if (request.docType() != null) doc.docType = docType(request.docType());
        if (request.summary() != null) doc.summary = request.summary();
        if (request.status() != null) doc.status = status(request.status());
        if (Boolean.TRUE.equals(request.clearStaleAfter())) doc.staleAfter = null;
        else if (request.staleAfter() != null) doc.staleAfter = request.staleAfter();
        if (request.pinned() != null) doc.pinned = request.pinned();
        if (request.pinnedPriority() != null) doc.pinnedPriority = request.pinnedPriority();
        var content = request.content() != null ? content(request.content()) : doc.content;
        if (request.content() != null) {
            long delta = contentBytes(content) - contentBytes(doc.content);
            if (delta > 0) requireQuota(call.kbId(), 0, delta);
        }
        if (request.title() != null) doc.title = title(request.title(), content, doc.path);
        if (request.summary() == null && (doc.summary == null || doc.summary.isBlank())) doc.summary = KnowledgeValues.extractSummary(null, content);
        doc.version = expectedVersion + 1;
        doc.sourceRef = call.sourceRef() != null ? call.sourceRef() : SOURCE_MANUAL;
        applyContent(doc, content, call.userId(), now);
        boolean updated;
        try {
            var sections = KnowledgeSectionSplitter.split(doc.title, content);
            updated = call.openTx()
                    ? documentStore.update(doc, expectedVersion, sections, request.changeNote())
                    : documentStore.updateInTransaction(doc, expectedVersion, sections, request.changeNote());
        } catch (UncheckedSQLException e) {
            throw duplicatePath(e, doc.path);
        }
        if (!updated) throw new ConflictException("document was changed by someone else, id=" + call.docId());
        return doc;
    }

    public PgKnowledgeDocumentRow verify(String userId, String kbId, String docId, KnowledgeChannel channel) {
        var access = baseService.requireWritable(userId, kbId, KnowledgeRole.EDITOR, channel);
        var doc = document(kbId, docId);
        if (KnowledgeValues.DOC_ARCHIVED.equals(doc.status)) throw new ConflictException("document is archived, id=" + docId);
        var today = LocalDate.now();
        doc.verifiedBy = userId;
        doc.verifiedAt = ZonedDateTime.now();
        var defaultStaleAfter = defaultStaleAfter(access.base().defaultStaleDays);
        if (defaultStaleAfter != null) doc.staleAfter = defaultStaleAfter;
        else if (doc.staleAfter != null && !doc.staleAfter.isAfter(today)) doc.staleAfter = null;
        documentStore.updateVerification(doc);
        return doc;
    }

    public void archive(String userId, String kbId, String docId, KnowledgeChannel channel) {
        baseService.requireWritable(userId, kbId, KnowledgeRole.EDITOR, channel);
        var doc = document(kbId, docId);
        if (KnowledgeValues.DOC_ARCHIVED.equals(doc.status)) return;
        int expectedVersion = doc.version;
        doc.status = KnowledgeValues.DOC_ARCHIVED;
        doc.version = expectedVersion + 1;
        doc.updatedBy = userId;
        doc.updatedAt = ZonedDateTime.now();
        if (!documentStore.update(doc, expectedVersion, List.of(), "archived")) {
            throw new ConflictException("document was changed by someone else, id=" + docId);
        }
    }

    public BatchResult batchUpsert(String userId, String kbId, List<BatchItem> items, String sourceRef, KnowledgeChannel channel) {
        baseService.requireWritable(userId, kbId, KnowledgeRole.EDITOR, channel);
        if (items == null || items.isEmpty()) throw new BadRequestException("items is required");
        if (items.size() > KnowledgeValues.MAX_BATCH_ITEMS) {
            throw new BadRequestException("batch-upsert accepts at most " + KnowledgeValues.MAX_BATCH_ITEMS + " items per request");
        }
        var lineage = sourceRef == null || sourceRef.isBlank() ? SOURCE_BATCH : sourceRef.trim();
        var context = new BatchContext(userId, kbId, lineage, documentStore.countActive(kbId, KnowledgeValues.DOC_ARCHIVED),
                documentStore.sumActiveBytes(kbId, KnowledgeValues.DOC_ARCHIVED));
        var outcomes = new ArrayList<BatchOutcome>(items.size());
        for (var item : items) {
            outcomes.add(upsertOne(context, item));
        }
        return new BatchResult(outcomes);
    }

    private BatchOutcome upsertOne(BatchContext context, BatchItem item) {
        String path = item.path();
        try {
            path = path(item.path());
            if (!context.seen.add(path)) return BatchOutcome.rejected(path, "duplicate path in the same batch");
            if (item.sourceVersion() == null || item.sourceVersion() < 0) return BatchOutcome.rejected(path, "source_version is required");
            var content = content(item.content());
            var existing = documentStore.findActiveByPath(context.kbId, path, KnowledgeValues.DOC_ARCHIVED).orElse(null);
            if (existing == null) return createExternal(context, path, item, content);
            if (!KnowledgeValues.MANAGED_EXTERNAL.equals(existing.managedBy)) {
                return BatchOutcome.rejected(path, "path is used by a NATIVE document");
            }
            boolean sameContent = sha256(content).equals(existing.contentSha256);
            boolean sameUrl = item.sourceUrl() == null || item.sourceUrl().equals(existing.sourceUrl);
            if (sameContent && sameUrl) return new BatchOutcome(path, existing.id, BatchOutcomeType.UNCHANGED, existing.version, null);
            if (existing.sourceVersion != null && item.sourceVersion() <= existing.sourceVersion) {
                return sameContent
                        ? new BatchOutcome(path, existing.id, BatchOutcomeType.UNCHANGED, existing.version, null)
                        : new BatchOutcome(path, existing.id, BatchOutcomeType.SKIPPED_STALE, existing.version,
                        "source_version " + item.sourceVersion() + " is not newer than " + existing.sourceVersion);
            }
            return updateExternal(context, existing, item, content);
        } catch (IllegalArgumentException | BadRequestException | ConflictException e) {
            return BatchOutcome.rejected(path, e.getMessage());
        }
    }

    private BatchOutcome createExternal(BatchContext context, String path, BatchItem item, String content) {
        long bytes = contentBytes(content);
        if (context.documents + 1 > KnowledgeValues.MAX_DOCUMENTS_PER_BASE) return BatchOutcome.rejected(path, "document quota exceeded");
        if (context.bytes + bytes > KnowledgeValues.MAX_BYTES_PER_BASE) return BatchOutcome.rejected(path, "storage quota exceeded");
        var now = ZonedDateTime.now();
        var row = new PgKnowledgeDocumentRow();
        row.id = UUID.randomUUID().toString();
        row.kbId = context.kbId;
        row.path = path;
        row.docType = docType(item.docType());
        row.managedBy = KnowledgeValues.MANAGED_EXTERNAL;
        row.title = title(item.title(), content, path);
        row.summary = KnowledgeValues.extractSummary(item.summary(), content);
        row.version = 1;
        row.sourceVersion = item.sourceVersion();
        row.sourceUrl = item.sourceUrl();
        row.sourceRef = context.lineage;
        row.pinned = Boolean.FALSE;
        row.pinnedPriority = 100;
        row.status = KnowledgeValues.DOC_PUBLISHED;
        row.readCount = 0;
        row.createdBy = context.userId;
        row.createdAt = now;
        applyContent(row, content, context.userId, now);
        try {
            documentStore.create(row, KnowledgeSectionSplitter.split(row.title, content), context.lineage);
        } catch (UncheckedSQLException e) {
            if (e.errorType == UncheckedSQLException.ErrorType.INTEGRITY_CONSTRAINT_VIOLATION) {
                return BatchOutcome.rejected(path, "path was created concurrently, retry the sync");
            }
            throw e;
        }
        context.documents++;
        context.bytes += bytes;
        return new BatchOutcome(path, row.id, BatchOutcomeType.CREATED, row.version, null);
    }

    private BatchOutcome updateExternal(BatchContext context, PgKnowledgeDocumentRow existing, BatchItem item, String content) {
        long delta = contentBytes(content) - contentBytes(existing.content);
        if (context.bytes + delta > KnowledgeValues.MAX_BYTES_PER_BASE) return BatchOutcome.rejected(existing.path, "storage quota exceeded");
        int expectedVersion = existing.version;
        existing.version = expectedVersion + 1;
        existing.sourceVersion = item.sourceVersion();
        existing.sourceRef = context.lineage;
        if (item.sourceUrl() != null) existing.sourceUrl = item.sourceUrl();
        if (item.docType() != null) existing.docType = docType(item.docType());
        existing.summary = KnowledgeValues.extractSummary(item.summary(), content);
        existing.title = title(item.title(), content, existing.path);
        applyContent(existing, content, context.userId, ZonedDateTime.now());
        if (!documentStore.update(existing, expectedVersion, KnowledgeSectionSplitter.split(existing.title, content), context.lineage)) {
            return BatchOutcome.rejected(existing.path, "document changed concurrently, retry the sync");
        }
        context.bytes += delta;
        return new BatchOutcome(existing.path, existing.id, BatchOutcomeType.UPDATED, existing.version, null);
    }

    private PgKnowledgeDocumentRow visibleDocument(String kbId, String docId, KnowledgeRole role) {
        var doc = document(kbId, docId);
        if (!KnowledgeValues.DOC_PUBLISHED.equals(doc.status) && !role.atLeast(KnowledgeRole.EDITOR)) {
            throw new NotFoundException("document not found, id=" + docId);
        }
        return doc;
    }

    private PgKnowledgeDocumentRow document(String kbId, String docId) {
        var doc = documentStore.get(docId).orElse(null);
        if (doc == null || !kbId.equals(doc.kbId)) throw new NotFoundException("document not found, id=" + docId);
        return doc;
    }

    private void requireQuota(String kbId, int newDocuments, long newBytes) {
        if (newDocuments > 0 && documentStore.countActive(kbId, KnowledgeValues.DOC_ARCHIVED) + newDocuments > KnowledgeValues.MAX_DOCUMENTS_PER_BASE) {
            throw new BadRequestException("knowledge base document quota exceeded, max=" + KnowledgeValues.MAX_DOCUMENTS_PER_BASE);
        }
        if (documentStore.sumActiveBytes(kbId, KnowledgeValues.DOC_ARCHIVED) + newBytes > KnowledgeValues.MAX_BYTES_PER_BASE) {
            throw new BadRequestException("knowledge base storage quota exceeded, max_bytes=" + KnowledgeValues.MAX_BYTES_PER_BASE);
        }
    }

    private void requirePinning(KnowledgeRole role, boolean pinChange) {
        if (pinChange && !role.atLeast(KnowledgeRole.ADMIN)) throw new ForbiddenException("only space admins can pin documents");
    }

    private void applyContent(PgKnowledgeDocumentRow row, String content, String userId, ZonedDateTime now) {
        row.content = content;
        row.contentSha256 = sha256(content);
        row.charCount = content.length();
        row.updatedBy = userId;
        row.updatedAt = now;
    }

    private LocalDate defaultStaleAfter(Integer staleDays) {
        return staleDays == null ? null : LocalDate.now().plusDays(staleDays);
    }

    private String path(String raw) {
        return badRequest(() -> KnowledgeValues.normalizePath(raw));
    }

    private String prefix(String raw) {
        return badRequest(() -> KnowledgeValues.normalizePrefix(raw));
    }

    private String docType(String raw) {
        return badRequest(() -> KnowledgeValues.docType(raw));
    }

    private String status(String raw) {
        return badRequest(() -> KnowledgeValues.editableStatus(raw));
    }

    private String badRequest(Supplier<String> supplier) {
        try {
            return supplier.get();
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage(), "BAD_REQUEST", e);
        }
    }

    private String content(String raw) {
        var content = raw == null ? "" : raw.replace("\r\n", "\n");
        if (contentBytes(content) > KnowledgeValues.MAX_DOCUMENT_BYTES) {
            throw new BadRequestException("document is larger than " + KnowledgeValues.MAX_DOCUMENT_BYTES + " bytes");
        }
        return content;
    }

    private RuntimeException duplicatePath(UncheckedSQLException e, String path) {
        if (e.errorType == UncheckedSQLException.ErrorType.INTEGRITY_CONSTRAINT_VIOLATION) {
            return new ConflictException("a document with this path already exists, path=" + path);
        }
        return e;
    }

    public enum BatchOutcomeType { CREATED, UPDATED, UNCHANGED, SKIPPED_STALE, REJECTED }
    public record DocumentRead(PgKnowledgeDocumentRow document, PgKnowledgeRevisionRow revision) { }
    public record CreateDocument(String path, String title, String summary, String content, String docType, String status,
                                 LocalDate staleAfter, Boolean pinned, Integer pinnedPriority, String changeNote) { }
    public record UpdateDocument(Integer baseVersion, String path, String title, String summary, String content, String docType,
                                 String status, LocalDate staleAfter, Boolean clearStaleAfter, Boolean pinned, Integer pinnedPriority,
                                 String changeNote) { }
    public record BatchItem(String path, String title, String summary, String content, String docType, String sourceUrl,
                            Long sourceVersion) { }
    public record BatchOutcome(String path, String documentId, BatchOutcomeType type, Integer version, String message) {
        static BatchOutcome rejected(String path, String message) {
            return new BatchOutcome(path, null, BatchOutcomeType.REJECTED, null, message);
        }
    }
    public record BatchResult(List<BatchOutcome> outcomes) {
        public int count(BatchOutcomeType type) {
            int total = 0;
            for (var outcome : outcomes) if (outcome.type() == type) total++;
            return total;
        }
    }
    private record UpdateCall(String userId, String kbId, String docId, UpdateDocument request, String sourceRef,
                              KnowledgeChannel channel, boolean openTx) { }

    private static final class BatchContext {
        final String userId;
        final String kbId;
        final String lineage;
        final Set<String> seen = new HashSet<>();
        long documents;
        long bytes;

        BatchContext(String userId, String kbId, String lineage, long documents, long bytes) {
            this.userId = userId;
            this.kbId = kbId;
            this.lineage = lineage;
            this.documents = documents;
            this.bytes = bytes;
        }
    }
}
