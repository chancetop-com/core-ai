package ai.core.server.knowledge.store;

import core.framework.db.Database;
import core.framework.inject.Inject;

import java.util.List;
import java.util.Optional;

/**
 * Knowledge spaces and their explicit members.
 *
 * @author xander
 */
public class PgKnowledgeBaseStore {
    private static final String TABLE = "knowledge.knowledge_bases";
    private static final String MEMBERS = "knowledge.kb_members";
    private static final String COLUMNS = "id, name, description, owner_user_id, visibility, allow_cli_access, pinned_budget, "
            + "default_stale_days, status, created_at, updated_at";
    private static final String B_COLUMNS = "b.id, b.name, b.description, b.owner_user_id, b.visibility, b.allow_cli_access, "
            + "b.pinned_budget, b.default_stale_days, b.status, b.created_at, b.updated_at";
    private static final String MEMBER_COLUMNS = "kb_id, user_id, role, created_by, created_at";
    private static final int MAX_LIST = 500;

    @Inject
    public Database database;

    public void insert(PgKnowledgeBaseRow row) {
        database.execute("INSERT INTO " + TABLE + " (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id, row.name, row.description, row.ownerUserId, row.visibility, row.allowCliAccess, row.pinnedBudget,
                row.defaultStaleDays, row.status, row.createdAt, row.updatedAt);
    }

    public Optional<PgKnowledgeBaseRow> get(String id, String userId) {
        return database.selectOne("SELECT " + B_COLUMNS + ", m.role AS member_role FROM " + TABLE + " b LEFT JOIN " + MEMBERS
                + " m ON m.kb_id = b.id AND m.user_id = ? WHERE b.id = ?", PgKnowledgeBaseRow.class, userId, id);
    }

    public List<PgKnowledgeBaseRow> listAccessible(String userId, String publicVisibility) {
        return database.select("SELECT " + B_COLUMNS + ", m.role AS member_role FROM " + TABLE + " b LEFT JOIN " + MEMBERS
                        + " m ON m.kb_id = b.id AND m.user_id = ? WHERE b.owner_user_id = ? OR m.user_id IS NOT NULL OR b.visibility = ?"
                        + " ORDER BY b.updated_at DESC LIMIT ?",
                PgKnowledgeBaseRow.class, userId, userId, publicVisibility, MAX_LIST);
    }

    public List<PgKnowledgeBaseRow> listAll(String userId) {
        return database.select("SELECT " + B_COLUMNS + ", m.role AS member_role FROM " + TABLE + " b LEFT JOIN " + MEMBERS
                + " m ON m.kb_id = b.id AND m.user_id = ? ORDER BY b.updated_at DESC LIMIT ?", PgKnowledgeBaseRow.class, userId, MAX_LIST);
    }

    public void update(PgKnowledgeBaseRow row) {
        database.execute("UPDATE " + TABLE + " SET name = ?, description = ?, owner_user_id = ?, visibility = ?, allow_cli_access = ?, "
                        + "pinned_budget = ?, default_stale_days = ?, status = ?, updated_at = ? WHERE id = ?",
                row.name, row.description, row.ownerUserId, row.visibility, row.allowCliAccess, row.pinnedBudget,
                row.defaultStaleDays, row.status, row.updatedAt, row.id);
    }

    public int delete(String id) {
        return database.execute("DELETE FROM " + TABLE + " WHERE id = ?", id);
    }

    public List<PgKnowledgeMemberRow> listMembers(String kbId) {
        return database.select("SELECT " + MEMBER_COLUMNS + " FROM " + MEMBERS + " WHERE kb_id = ? ORDER BY created_at",
                PgKnowledgeMemberRow.class, kbId);
    }

    public void upsertMember(PgKnowledgeMemberRow row) {
        database.execute("INSERT INTO " + MEMBERS + " (" + MEMBER_COLUMNS + ") VALUES (?, ?, ?, ?, ?)"
                        + " ON CONFLICT (kb_id, user_id) DO UPDATE SET role = EXCLUDED.role",
                row.kbId, row.userId, row.role, row.createdBy, row.createdAt);
    }

    public int deleteMember(String kbId, String userId) {
        return database.execute("DELETE FROM " + MEMBERS + " WHERE kb_id = ? AND user_id = ?", kbId, userId);
    }
}
