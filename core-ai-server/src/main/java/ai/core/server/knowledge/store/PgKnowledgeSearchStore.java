package ai.core.server.knowledge.store;

import ai.core.server.knowledge.KnowledgeSearchTerms;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Lexical retrieval over {@code knowledge.sections}: strict AND matching first (using {@code search_tsv} for English
 * stemming alongside exact {@code LIKE} matching), with an optional partial-OR fallback only when strict AND finds
 * nothing. Also records search logs, read counters, pinned documents and internal link lookups.
 *
 * @author xander
 */
public class PgKnowledgeSearchStore {
    /**
     * core-ng runs EXPLAIN on every statement it executes, and PostgreSQL rejects {@code EXPLAIN SET LOCAL};
     * {@code set_config(..., true)} is a plain SELECT that sets the same transaction-local statement timeout.
     */
    private static final String SEARCH_TIMEOUT = "SELECT set_config(?, ?, true) AS value";
    private static final String STATEMENT_TIMEOUT_MILLIS = "3000";
    private static final int MAX_PINNED = 50;

    static String escapeLike(String term) {
        var escaped = new StringBuilder(term.length() + 2);
        for (int i = 0; i < term.length(); i++) {
            char c = term.charAt(i);
            if (c == '\\' || c == '%' || c == '_') escaped.append('\\');
            escaped.append(c);
        }
        return "%" + escaped + "%";
    }

    static String candidateSql(List<KnowledgeSearchTerms.Term> terms, boolean requireAll, boolean hasPrefix, boolean hasExclude) {
        var sql = new StringBuilder(1024);
        sql.append("SELECT s.id AS section_id, s.kb_id, s.document_id, s.heading_path, s.content, s.start_line, s.end_line, "
            + "d.path, d.title, d.version, d.managed_by, d.stale_after, d.verified_at, d.pinned, d.updated_at, (");
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) sql.append(" + ");
            sql.append("CASE WHEN ");
            appendTermPredicate(sql, terms.get(i));
            sql.append(" THEN 1 ELSE 0 END");
        }
        sql.append(") AS raw_hits FROM knowledge.sections s JOIN knowledge.documents d ON d.id = s.document_id "
            + "WHERE s.kb_id = ? AND d.status = ?");
        if (hasPrefix) sql.append(" AND starts_with(d.path, ?)");
        if (hasExclude) sql.append(" AND d.id <> ?");
        sql.append(" AND (");
        var joiner = requireAll ? " AND " : " OR ";
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) sql.append(joiner);
            appendTermPredicate(sql, terms.get(i));
        }
        sql.append(") ORDER BY raw_hits DESC, d.pinned DESC, d.updated_at DESC LIMIT ?");
        return sql.toString();
    }

    private static void appendTermPredicate(StringBuilder sql, KnowledgeSearchTerms.Term term) {
        if (term.asciiWord()) {
            sql.append("(s.search_tsv @@ knowledge.build_tsquery(?) OR s.search_text LIKE ?)");
        } else {
            sql.append("s.search_text LIKE ?");
        }
    }

    private static void addTermParams(List<Object> params, List<KnowledgeSearchTerms.Term> terms) {
        for (var term : terms) {
            if (term.asciiWord()) params.add(term.text());
            params.add(escapeLike(term.text()));
        }
    }

    @Inject
    public Database database;

    public List<PgKnowledgeSectionHitRow> candidates(CandidateQuery query) {
        var params = new ArrayList<Object>(query.terms().size() * 4 + 5);
        addTermParams(params, query.terms());
        params.add(query.kbId());
        params.add(query.publishedStatus());
        if (query.prefix() != null) params.add(query.prefix());
        if (query.excludeDocId() != null) params.add(query.excludeDocId());
        addTermParams(params, query.terms());
        params.add(query.limit());
        var sql = candidateSql(query.terms(), query.requireAll(), query.prefix() != null, query.excludeDocId() != null);
        try (var transaction = database.beginTransaction()) {
            database.select(SEARCH_TIMEOUT, PgKnowledgeTextRow.class, "statement_timeout", STATEMENT_TIMEOUT_MILLIS);
            var rows = database.select(sql, PgKnowledgeSectionHitRow.class, params.toArray());
            transaction.commit();
            return rows;
        }
    }

    public List<PgKnowledgeLinkedDocRow> resolveLinks(String kbId, List<String> paths, String publishedStatus) {
        if (paths == null || paths.isEmpty()) return List.of();
        var sql = new StringBuilder(256)
            .append("SELECT id, path, title FROM knowledge.documents WHERE kb_id = ? AND status = ? AND path IN (");
        var params = new ArrayList<Object>(paths.size() + 2);
        params.add(kbId);
        params.add(publishedStatus);
        for (int i = 0; i < paths.size(); i++) {
            if (i > 0) sql.append(", ");
            sql.append('?');
            params.add(paths.get(i));
        }
        sql.append(')');
        return database.select(sql.toString(), PgKnowledgeLinkedDocRow.class, params.toArray());
    }

    public void insertLog(KnowledgeSearchLog log) {
        database.execute("INSERT INTO knowledge.search_logs (id, kb_id, source, user_id, agent_id, session_id, query, parsed_terms, "
                + "hit_count, top_doc_ids, latency_ms, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            log.id(), log.kbId(), log.source(), log.userId(), log.agentId(), log.sessionId(), log.query(), log.parsedTerms(),
            log.hitCount(), log.topDocIds(), log.latencyMs(), log.createdAt());
    }

    public void recordRead(String documentId, ZonedDateTime readAt) {
        database.execute("UPDATE knowledge.documents SET read_count = read_count + 1, last_read_at = ? WHERE id = ?", readAt, documentId);
    }

    public List<PgKnowledgePinnedRow> pinned(String kbId, String publishedStatus) {
        return database.select("SELECT id, kb_id, path, title, version, pinned_priority, managed_by, content FROM knowledge.documents "
                + "WHERE kb_id = ? AND pinned AND status = ? ORDER BY pinned_priority, path LIMIT ?",
            PgKnowledgePinnedRow.class, kbId, publishedStatus, MAX_PINNED);
    }

    public List<PgKnowledgePinnedRow> pinnedPaths(List<String> kbIds, String publishedStatus) {
        if (kbIds.isEmpty()) return List.of();
        var sql = new StringBuilder(256).append("SELECT id, kb_id, path, title, version, pinned_priority, managed_by, NULL AS content "
            + "FROM knowledge.documents WHERE pinned AND status = ? AND kb_id IN (");
        var params = new ArrayList<Object>(kbIds.size() + 1);
        params.add(publishedStatus);
        for (int i = 0; i < kbIds.size(); i++) {
            if (i > 0) sql.append(", ");
            sql.append('?');
            params.add(kbIds.get(i));
        }
        sql.append(") ORDER BY kb_id, pinned_priority, path");
        return database.select(sql.toString(), PgKnowledgePinnedRow.class, params.toArray());
    }

    public record CandidateQuery(String kbId, String publishedStatus, String prefix, String excludeDocId,
                                 List<KnowledgeSearchTerms.Term> terms, boolean requireAll, int limit) {
    }
}
