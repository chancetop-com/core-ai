package ai.core.server.knowledge.store;

import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * PostgreSQL store for {@code knowledge.proposals}.
 *
 * @author xander
 */
public class PgKnowledgeProposalStore {
    static final String COLUMNS = "id, kb_id, patch_mode, target_document_id, target_path, base_version, heading_path, "
        + "old_text, new_text, doc_type, title, reason, evidence_ref, stale_after, status, proposed_by_user_id, "
        + "session_id, reviewed_by, reviewed_at, review_note, created_at";

    static final String SELECT_BY_ID = "SELECT " + COLUMNS + " FROM knowledge.proposals WHERE kb_id = ? AND id = ?";
    static final String SELECT_BY_KB = "SELECT " + COLUMNS + " FROM knowledge.proposals WHERE kb_id = ?";
    static final String INSERT = "INSERT INTO knowledge.proposals (" + COLUMNS + ") "
        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    static final String TRANSITION = "UPDATE knowledge.proposals SET status = ?, reviewed_by = ?, reviewed_at = ?, review_note = ? "
        + "WHERE kb_id = ? AND id = ? AND status = ?";
    static final String ATTACH_TARGET_DOC = "UPDATE knowledge.proposals SET target_document_id = ? WHERE kb_id = ? AND id = ?";

    @Inject
    Database database;

    public void insert(PgKnowledgeProposalRow row) {
        database.execute(INSERT, row.id, row.kbId, row.patchMode, row.targetDocumentId, row.targetPath, row.baseVersion,
            row.headingPath, row.oldText, row.newText, row.docType, row.title, row.reason, row.evidenceRef, row.staleAfter,
            row.status, row.proposedByUserId, row.sessionId, row.reviewedBy, row.reviewedAt, row.reviewNote, row.createdAt);
    }

    public Optional<PgKnowledgeProposalRow> get(String kbId, String proposalId) {
        return database.selectOne(SELECT_BY_ID, PgKnowledgeProposalRow.class, kbId, proposalId);
    }

    public List<PgKnowledgeProposalRow> list(String kbId, String status, int limit) {
        var sql = new StringBuilder(SELECT_BY_KB.length() + 64).append(SELECT_BY_KB);
        var params = new ArrayList<>();
        params.add(kbId);
        if (status != null) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        sql.append(" ORDER BY created_at DESC LIMIT ?");
        params.add(limit);
        return database.select(sql.toString(), PgKnowledgeProposalRow.class, params.toArray());
    }

    public boolean transition(String kbId, String proposalId, String expectedStatus, ReviewDecision decision) {
        return database.execute(TRANSITION, decision.nextStatus(), decision.reviewedBy(), decision.reviewedAt(),
            decision.reviewNote(), kbId, proposalId, expectedStatus) > 0;
    }

    public void attachTargetDocument(String kbId, String proposalId, String targetDocumentId) {
        database.execute(ATTACH_TARGET_DOC, targetDocumentId, kbId, proposalId);
    }

    public <T> T inTransaction(Supplier<T> work) {
        try (var transaction = database.beginTransaction()) {
            var result = work.get();
            transaction.commit();
            return result;
        }
    }

    public record ReviewDecision(String nextStatus, String reviewedBy, ZonedDateTime reviewedAt, String reviewNote) {
    }
}
