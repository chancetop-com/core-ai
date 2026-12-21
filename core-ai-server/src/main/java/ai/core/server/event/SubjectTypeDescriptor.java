package ai.core.server.event;

import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Descriptor registered in {@link SubjectTypeRegistry} for a subscribable subject type.
 *
 * @author stephen
 */
public record SubjectTypeDescriptor(
        String subjectType,
        boolean generationAware,
        Predicate<String> exists,
        Function<String, SubjectScope> scopeOf,
        SubjectAccessPolicy accessPolicy,
        Function<String, String> stateLookup) {

    public record SubjectScope(String scopeType, String scopeId, String subjectKey) {
    }
}
