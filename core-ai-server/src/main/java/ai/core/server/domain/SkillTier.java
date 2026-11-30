package ai.core.server.domain;

/**
 * Governance tier for skills. Each tier owns an independent quality policy scope.
 *
 * @author stephen
 */
public enum SkillTier {
    IMPORTED("skill:tier:imported"),

    DOMAIN("skill:tier:domain"),

    CORE("skill:tier:core"),

    ALWAYS_ON("skill:tier:always-on");

    public static final String SCOPE_IMPORTED = "skill:tier:imported";
    public static final String SCOPE_DOMAIN = "skill:tier:domain";
    public static final String SCOPE_CORE = "skill:tier:core";
    public static final String SCOPE_ALWAYS_ON = "skill:tier:always-on";

    private final String scope;

    SkillTier(String scope) {
        this.scope = scope;
    }

    public String scope() {
        return scope;
    }
}
