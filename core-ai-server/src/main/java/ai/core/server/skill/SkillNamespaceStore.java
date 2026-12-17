package ai.core.server.skill;

import ai.core.server.domain.SkillNamespace;
import ai.core.server.domain.SkillNamespaceTransfer;

import java.util.List;
import java.util.Optional;

/**
 * Persistence for shared skill namespaces, old qualified-name aliases and transfer audit records.
 *
 * @author core-ai
 */
public interface SkillNamespaceStore {
    boolean insertNamespace(SkillNamespace namespace);

    Optional<SkillNamespace> getNamespace(String name);

    List<SkillNamespace> listNamespaces();

    Optional<String> findAliasSkillId(String qualifiedName);

    List<SkillNamespaceTransfer> listTransfers(String skillId);

    /**
     * Moves a skill to another registered namespace in one transaction: locks the skill row, checks revision
     * and name conflicts, updates namespace/qualifiedName/revision/updatedBy, writes the old-name alias and
     * appends the audit row.
     */
    SkillTransferResult transfer(SkillTransferCommand command);
}
