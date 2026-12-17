package ai.core.server.skill;

import ai.core.server.domain.SkillDefinition;

/**
 * Outcome of the atomic namespace transfer transaction. {@code changed=false} means the skill was
 * already in the target namespace and nothing was written.
 *
 * @author core-ai
 */
public record SkillTransferResult(SkillDefinition skill, String fromNamespace, String fromQualifiedName,
                                  boolean changed, boolean aliasCreated, String failureCode) {
    public static final String FAILURE_NOT_FOUND = "SKILL_NOT_FOUND";
    public static final String FAILURE_STALE_REVISION = "SKILL_STALE_REVISION";
    public static final String FAILURE_QUALIFIED_NAME_CONFLICT = "SKILL_QUALIFIED_NAME_CONFLICT";
    public static final String FAILURE_ALIAS_CONFLICT = "SKILL_ALIAS_CONFLICT";

    public static SkillTransferResult failure(String failureCode) {
        return new SkillTransferResult(null, null, null, false, false, failureCode);
    }

    public static SkillTransferResult unchanged(SkillDefinition skill) {
        return new SkillTransferResult(skill, skill.namespace, skill.qualifiedName, false, false, null);
    }

    public static SkillTransferResult transferred(SkillDefinition skill, String fromNamespace,
                                                  String fromQualifiedName, boolean aliasCreated) {
        return new SkillTransferResult(skill, fromNamespace, fromQualifiedName, true, aliasCreated, null);
    }

    public boolean succeeded() {
        return failureCode == null;
    }
}
