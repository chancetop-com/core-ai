package ai.core.server.skill;

import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillNamespace;
import ai.core.server.domain.SkillNamespaceTransfer;
import ai.core.server.pg.PgDocumentRow;
import ai.core.server.util.MigrationErrors;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;
import core.framework.db.Transaction;
import core.framework.inject.Inject;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL store for shared namespaces, qualified-name aliases and transfer audit rows. The transfer
 * runs as one transaction with a row lock and a revision CAS so concurrent edits cannot be overwritten.
 *
 * @author core-ai
 */
public class PgSkillNamespaceStore implements SkillNamespaceStore {
    private static final String NAMESPACES = "app.skill_namespaces";
    private static final String ALIASES = "app.skill_qualified_name_aliases";
    private static final String TRANSFERS = "app.skill_namespace_transfers";
    private static final String SKILLS = "app.skills";
    private static final String SELECT_NAMESPACE = "SELECT name, description, created_by, created_at FROM " + NAMESPACES;
    private static final String SELECT_TRANSFER = "SELECT id, skill_id, from_namespace, to_namespace, from_qualified_name,"
        + " to_qualified_name, from_user_id, actor_user_id, reason, alias_created, created_at FROM " + TRANSFERS;
    private static final int ALIAS_NONE = 0;
    private static final int ALIAS_CREATED = 1;
    private static final int ALIAS_DUPLICATE = -1;
    private static final int UPDATE_DUPLICATE = -1;

    private static SkillNamespace toNamespace(PgSkillNamespaceRow row) {
        var namespace = new SkillNamespace();
        namespace.name = row.name;
        namespace.description = row.description;
        namespace.createdBy = row.createdBy;
        namespace.createdAt = row.createdAt;
        return namespace;
    }

    private static SkillNamespaceTransfer toTransfer(PgSkillNamespaceTransferRow row) {
        var transfer = new SkillNamespaceTransfer();
        transfer.id = row.id;
        transfer.skillId = row.skillId;
        transfer.fromNamespace = row.fromNamespace;
        transfer.toNamespace = row.toNamespace;
        transfer.fromQualifiedName = row.fromQualifiedName;
        transfer.toQualifiedName = row.toQualifiedName;
        transfer.fromUserId = row.fromUserId;
        transfer.actorUserId = row.actorUserId;
        transfer.reason = row.reason;
        transfer.aliasCreated = row.aliasCreated;
        transfer.createdAt = row.createdAt;
        return transfer;
    }

    @Inject
    Database database;

    @Override
    public boolean insertNamespace(SkillNamespace namespace) {
        try {
            database.execute("INSERT INTO " + NAMESPACES + " (name, description, created_by, created_at) VALUES (?, ?, ?, ?)",
                namespace.name, namespace.description, namespace.createdBy, namespace.createdAt);
            return true;
        } catch (RuntimeException e) {
            if (MigrationErrors.isDuplicateKey(e)) return false;
            throw e;
        }
    }

    @Override
    public Optional<SkillNamespace> getNamespace(String name) {
        return database.selectOne(SELECT_NAMESPACE + " WHERE name = ?", PgSkillNamespaceRow.class, name)
            .map(PgSkillNamespaceStore::toNamespace);
    }

    @Override
    public List<SkillNamespace> listNamespaces() {
        return database.select(SELECT_NAMESPACE + " ORDER BY name", PgSkillNamespaceRow.class)
            .stream().map(PgSkillNamespaceStore::toNamespace).toList();
    }

    @Override
    public Optional<String> findAliasSkillId(String qualifiedName) {
        return database.selectOne("SELECT skill_id AS ref FROM " + ALIASES + " WHERE qualified_name = ?",
            PgSkillRefRow.class, qualifiedName).map(row -> row.ref);
    }

    @Override
    public List<SkillNamespaceTransfer> listTransfers(String skillId) {
        return database.select(SELECT_TRANSFER + " WHERE skill_id = ? ORDER BY created_at, id", PgSkillNamespaceTransferRow.class, skillId)
            .stream().map(PgSkillNamespaceStore::toTransfer).toList();
    }

    @Override
    public SkillTransferResult transfer(SkillTransferCommand command) {
        try (var transaction = database.beginTransaction()) {
            var row = database.selectOne("SELECT data::text AS data FROM " + SKILLS + " WHERE id = ? FOR UPDATE",
                PgDocumentRow.class, command.skillId()).orElse(null);
            if (row == null) return rollback(transaction, SkillTransferResult.FAILURE_NOT_FOUND);
            var entity = JsonUtil.fromJson(SkillDefinition.class, row.data);
            int currentRevision = entity.revision == null ? 0 : entity.revision;
            if (command.expectedRevision() != null && command.expectedRevision() != currentRevision) {
                return rollback(transaction, SkillTransferResult.FAILURE_STALE_REVISION);
            }
            if (command.targetNamespace().equals(entity.namespace)) {
                transaction.commit();
                return SkillTransferResult.unchanged(entity);
            }

            var targetQualifiedName = command.targetNamespace() + "/" + entity.name;
            if (isNameOccupied(entity.id, targetQualifiedName)) {
                return rollback(transaction, SkillTransferResult.FAILURE_QUALIFIED_NAME_CONFLICT);
            }
            if (isAliasOccupied(entity.id, targetQualifiedName)) {
                return rollback(transaction, SkillTransferResult.FAILURE_ALIAS_CONFLICT);
            }
            database.execute("DELETE FROM " + ALIASES + " WHERE qualified_name = ? AND skill_id = ?",
                targetQualifiedName, entity.id);
            var oldNamespace = entity.namespace;
            var oldQualifiedName = entity.qualifiedName;
            entity.namespace = command.targetNamespace();
            entity.qualifiedName = targetQualifiedName;
            entity.revision = currentRevision + 1;
            entity.updatedBy = command.actorUserId();
            entity.updatedAt = command.now();
            int updated = updateSkill(entity, currentRevision);
            if (updated == UPDATE_DUPLICATE) {
                return rollback(transaction, SkillTransferResult.FAILURE_QUALIFIED_NAME_CONFLICT);
            }
            if (updated == 0) return rollback(transaction, SkillTransferResult.FAILURE_STALE_REVISION);

            int aliasStatus = insertAlias(command, entity, oldNamespace, oldQualifiedName, targetQualifiedName);
            if (aliasStatus == ALIAS_DUPLICATE) {
                return rollback(transaction, SkillTransferResult.FAILURE_ALIAS_CONFLICT);
            }
            boolean aliasCreated = aliasStatus == ALIAS_CREATED;
            insertTransfer(command, entity, oldNamespace, oldQualifiedName, aliasCreated);
            transaction.commit();
            return SkillTransferResult.transferred(entity, oldNamespace, oldQualifiedName, aliasCreated);
        }
    }

    private boolean isNameOccupied(String skillId, String targetQualifiedName) {
        return database.selectOne("SELECT id AS ref FROM " + SKILLS + " WHERE data ->> ? = ? AND id <> ?",
            PgSkillRefRow.class, "qualifiedName", targetQualifiedName, skillId).isPresent();
    }

    private boolean isAliasOccupied(String skillId, String targetQualifiedName) {
        return database.selectOne("SELECT skill_id AS ref FROM " + ALIASES + " WHERE qualified_name = ? AND skill_id <> ?",
            PgSkillRefRow.class, targetQualifiedName, skillId).isPresent();
    }

    private int updateSkill(SkillDefinition entity, int currentRevision) {
        try {
            return database.execute("UPDATE " + SKILLS + " SET data = ?::jsonb, updated_at = now()"
                    + " WHERE id = ? AND COALESCE((data ->> ?)::int, 0) = ?",
                JsonUtil.toJson(entity), entity.id, "revision", currentRevision);
        } catch (RuntimeException e) {
            if (MigrationErrors.isDuplicateKey(e)) return UPDATE_DUPLICATE;
            throw e;
        }
    }

    private int insertAlias(SkillTransferCommand command, SkillDefinition entity, String oldNamespace,
                            String oldQualifiedName, String targetQualifiedName) {
        if (!command.createAlias()) return ALIAS_NONE;
        if (oldQualifiedName == null || oldQualifiedName.equals(targetQualifiedName)) return ALIAS_NONE;
        try {
            database.execute("INSERT INTO " + ALIASES
                    + " (qualified_name, skill_id, namespace, name, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                oldQualifiedName, entity.id, oldNamespace, entity.name, command.actorUserId(), command.now());
            return ALIAS_CREATED;
        } catch (RuntimeException e) {
            if (MigrationErrors.isDuplicateKey(e)) return ALIAS_DUPLICATE;
            throw e;
        }
    }

    private void insertTransfer(SkillTransferCommand command, SkillDefinition entity, String oldNamespace,
                                String oldQualifiedName, boolean aliasCreated) {
        database.execute("INSERT INTO " + TRANSFERS
                + " (id, skill_id, from_namespace, to_namespace, from_qualified_name, to_qualified_name,"
                + " from_user_id, actor_user_id, reason, alias_created, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID().toString(), entity.id, oldNamespace, entity.namespace, oldQualifiedName,
            entity.qualifiedName, entity.userId, command.actorUserId(), command.reason(), aliasCreated, command.now());
    }

    private SkillTransferResult rollback(Transaction transaction, String failureCode) {
        transaction.rollback();
        return SkillTransferResult.failure(failureCode);
    }
}
