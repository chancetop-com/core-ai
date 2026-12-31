package ai.core.prompt;

/**
 * A structured prompt section that contributes to the system prompt.
 * Each implementation injects a distinct piece of the system prompt — identity, environment,
 * instructions, memory, hooks, etc. — which the Agent composes and renders together.
 */
@FunctionalInterface
public interface PromptInject {
    String inject();

    default SectionType type() {
        return SectionType.CUSTOM;
    }

    default boolean volatileSection() {
        var sectionType = type();
        return sectionType == SectionType.MEMORY || sectionType == SectionType.HOOK;
    }

    enum SectionType {
        IDENTITY,
        ENVIRONMENT,
        INSTRUCTIONS,
        MEMORY,
        HOOK,
        CUSTOM
    }
}
