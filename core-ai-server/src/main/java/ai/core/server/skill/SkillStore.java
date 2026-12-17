package ai.core.server.skill;

import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillSourceType;
import ai.core.server.domain.SkillTier;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * @author stephen
 */
public interface SkillStore {
    Optional<SkillDefinition> get(String id);

    Optional<SkillDefinition> findByQualifiedName(String qualifiedName);

    /** Resolves an old qualified name kept as a transfer alias to the id of the skill that used to own it. */
    default Optional<String> findAliasSkillId(String qualifiedName) {
        return Optional.empty();
    }

    default Optional<SkillDefinition> findByQualifiedNameOrAlias(String qualifiedName) {
        var direct = findByQualifiedName(qualifiedName);
        if (direct.isPresent()) return direct;
        return findAliasSkillId(qualifiedName).flatMap(this::get);
    }

    List<SkillDefinition> findByName(String name);

    List<SkillDefinition> listByIds(Collection<String> ids);

    List<SkillDefinition> list(String namespace, SkillSourceType sourceType, Integer offset, Integer limit);

    /** Same rows as {@link #list} but without the content/resources payload, for listing and pickers. */
    List<SkillDefinition> listSummaries(String namespace, SkillSourceType sourceType, Integer offset, Integer limit);

    /** id to name only, for resolving references without reading skill bodies. */
    Map<String, String> findNames(Collection<String> ids);

    long count(String namespace, SkillSourceType sourceType);

    List<SkillDefinition> listBySourceType(SkillSourceType sourceType);

    List<SkillDefinition> listAll();

    List<SkillDefinition> listCatalog();

    long countByNamespace(String namespace);

    long countBySourceType(SkillSourceType sourceType);

    long countByTier(SkillTier tier);

    List<SkillDefinition> listByTier(SkillTier tier);

    void insert(SkillDefinition definition);

    /** Inserts only when the id does not exist yet; false means a concurrent writer won. */
    boolean insertIfAbsent(SkillDefinition definition);

    void replace(SkillDefinition definition);

    /** Replaces the document only when its current revision equals {@code expectedRevision}. */
    boolean replaceIfRevision(SkillDefinition definition, int expectedRevision);

    void delete(String id);

    void recordShow(String qualifiedName);

    default void recordShowById(String id) {
    }

    void recordPull(String id);
}
