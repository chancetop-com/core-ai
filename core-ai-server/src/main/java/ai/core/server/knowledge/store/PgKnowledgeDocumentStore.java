package ai.core.server.knowledge.store;

import ai.core.server.knowledge.KnowledgeSectionSplitter;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Documents, their append-only revisions and heading sections; every content write rewrites all three in one transaction.
 *
 * @author xander
 */
public class PgKnowledgeDocumentStore {
    private static final String TABLE = "knowledge.documents";
    private static final String REVISIONS = "knowledge.document_revisions";
    private static final String SECTIONS = "knowledge.sections";
    private static final String META_COLUMNS = "id, kb_id, path, doc_type, managed_by, title, summary, content_sha256, version, "
            + "source_version, source_url, source_ref, stale_after, verified_by, verified_at, pinned, pinned_priority, status, "
            + "char_count, read_count, last_read_at, created_by, created_at, updated_by, updated_at";
    private static final String COLUMNS = META_COLUMNS + ", content";
    private static final String REVISION_COLUMNS = "document_id, kb_id, version, path, title, content, status, change_note, "
            + "source_ref, changed_by, changed_at";
    private static final String REVISION_META_COLUMNS = "document_id, kb_id, version, path, title, status, change_note, "
            + "source_ref, changed_by, changed_at";
    private static final String INSERT_SECTION = "INSERT INTO " + SECTIONS + " (id, kb_id, document_id, ordinal, heading_path, "
            + "content, search_text, search_tsv, start_line, end_line) VALUES (?, ?, ?, ?, ?, ?, ?, knowledge.build_tsv(?, ?, ?), ?, ?)";
    private static final int MAX_LIST = 5000;
    private static final int MAX_REVISIONS = 200;

    @Inject
    public Database database;

    public Optional<PgKnowledgeDocumentRow> get(String id) {
        return database.selectOne("SELECT " + COLUMNS + " FROM " + TABLE + " WHERE id = ?", PgKnowledgeDocumentRow.class, id);
    }

    public Optional<PgKnowledgeDocumentRow> findActiveByPath(String kbId, String path, String archivedStatus) {
        return database.selectOne("SELECT " + COLUMNS + " FROM " + TABLE + " WHERE kb_id = ? AND path = ? AND status <> ?",
                PgKnowledgeDocumentRow.class, kbId, path, archivedStatus);
    }

    public List<PgKnowledgeDocumentRow> list(String kbId, String prefix, List<String> statuses) {
        var sql = new StringBuilder(256).append("SELECT ").append(META_COLUMNS).append(", NULL AS content FROM ").append(TABLE)
                .append(" WHERE kb_id = ?");
        var params = new ArrayList<Object>();
        params.add(kbId);
        if (prefix != null) {
            sql.append(" AND starts_with(path, ?)");
            params.add(prefix);
        }
        if (statuses != null && !statuses.isEmpty()) {
            sql.append(" AND status IN (");
            for (int i = 0; i < statuses.size(); i++) {
                if (i > 0) sql.append(", ");
                sql.append('?');
                params.add(statuses.get(i));
            }
            sql.append(')');
        }
        sql.append(" ORDER BY path LIMIT ?");
        params.add(MAX_LIST);
        return database.select(sql.toString(), PgKnowledgeDocumentRow.class, params.toArray());
    }

    public long countActive(String kbId, String archivedStatus) {
        return database.selectOne("SELECT count(id) AS total FROM " + TABLE + " WHERE kb_id = ? AND status <> ?",
                PgKnowledgeCountRow.class, kbId, archivedStatus).map(row -> row.total).orElse(0L);
    }

    public long sumActiveBytes(String kbId, String archivedStatus) {
        return database.selectOne("SELECT coalesce(sum(octet_length(content)), 0)::bigint AS total FROM " + TABLE
                        + " WHERE kb_id = ? AND status <> ?", PgKnowledgeCountRow.class, kbId, archivedStatus)
                .map(row -> row.total).orElse(0L);
    }

    public void create(PgKnowledgeDocumentRow row, List<KnowledgeSectionSplitter.Section> sections, String changeNote) {
        try (var transaction = database.beginTransaction()) {
            createInTransaction(row, sections, changeNote);
            transaction.commit();
        }
    }

    public void createInTransaction(PgKnowledgeDocumentRow row, List<KnowledgeSectionSplitter.Section> sections, String changeNote) {
        database.execute("INSERT INTO " + TABLE + " (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "?, ?, ?, ?, ?, ?)",
                row.id, row.kbId, row.path, row.docType, row.managedBy, row.title, row.summary, row.contentSha256, row.version,
                row.sourceVersion, row.sourceUrl, row.sourceRef, row.staleAfter, row.verifiedBy, row.verifiedAt, row.pinned,
                row.pinnedPriority, row.status, row.charCount, row.readCount, row.lastReadAt, row.createdBy, row.createdAt,
                row.updatedBy, row.updatedAt, row.content);
        insertRevision(row, changeNote);
        insertSections(row, sections);
    }

    public boolean update(PgKnowledgeDocumentRow row, int expectedVersion, List<KnowledgeSectionSplitter.Section> sections, String changeNote) {
        try (var transaction = database.beginTransaction()) {
            if (!updateInTransaction(row, expectedVersion, sections, changeNote)) return false;
            transaction.commit();
            return true;
        }
    }

    public boolean updateInTransaction(PgKnowledgeDocumentRow row, int expectedVersion, List<KnowledgeSectionSplitter.Section> sections, String changeNote) {
        int updated = database.execute("UPDATE " + TABLE + " SET path = ?, doc_type = ?, title = ?, summary = ?, content = ?, "
                        + "content_sha256 = ?, version = ?, source_version = ?, source_url = ?, source_ref = ?, stale_after = ?, "
                        + "pinned = ?, pinned_priority = ?, status = ?, char_count = ?, updated_by = ?, updated_at = ? "
                        + "WHERE id = ? AND version = ?",
                row.path, row.docType, row.title, row.summary, row.content, row.contentSha256, row.version, row.sourceVersion,
                row.sourceUrl, row.sourceRef, row.staleAfter, row.pinned, row.pinnedPriority, row.status, row.charCount,
                row.updatedBy, row.updatedAt, row.id, expectedVersion);
        if (updated == 0) return false;
        insertRevision(row, changeNote);
        database.execute("DELETE FROM " + SECTIONS + " WHERE document_id = ?", row.id);
        insertSections(row, sections);
        return true;
    }

    public void updateVerification(PgKnowledgeDocumentRow row) {
        database.execute("UPDATE " + TABLE + " SET verified_by = ?, verified_at = ?, stale_after = ? WHERE id = ?",
                row.verifiedBy, row.verifiedAt, row.staleAfter, row.id);
    }

    public List<PgKnowledgeRevisionRow> listRevisions(String documentId) {
        return database.select("SELECT " + REVISION_META_COLUMNS + " FROM " + REVISIONS + " WHERE document_id = ? ORDER BY version DESC LIMIT ?",
                PgKnowledgeRevisionRow.class, documentId, MAX_REVISIONS);
    }

    public Optional<PgKnowledgeRevisionRow> getRevision(String documentId, int version) {
        return database.selectOne("SELECT " + REVISION_COLUMNS + " FROM " + REVISIONS + " WHERE document_id = ? AND version = ?",
                PgKnowledgeRevisionRow.class, documentId, version);
    }

    private void insertRevision(PgKnowledgeDocumentRow row, String changeNote) {
        database.execute("INSERT INTO " + REVISIONS + " (" + REVISION_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id, row.kbId, row.version, row.path, row.title, row.content, row.status, changeNote, row.sourceRef,
                row.updatedBy, row.updatedAt);
    }

    private void insertSections(PgKnowledgeDocumentRow row, List<KnowledgeSectionSplitter.Section> sections) {
        if (sections == null || sections.isEmpty()) return;
        var batch = new ArrayList<Object[]>(sections.size());
        for (var section : sections) {
            batch.add(new Object[]{UUID.randomUUID().toString(), row.kbId, row.id, section.ordinal(), section.headingPath(),
                section.content(), section.searchText(), row.title, section.headingPath(), section.content(),
                section.startLine(), section.endLine()});
        }
        database.batchExecute(INSERT_SECTION, batch);
    }
}
