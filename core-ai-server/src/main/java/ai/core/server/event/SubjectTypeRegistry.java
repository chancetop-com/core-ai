package ai.core.server.event;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of subscribable subject types and their existence/access policies.
 *
 * @author stephen
 */
public class SubjectTypeRegistry {
    private final Map<String, SubjectTypeDescriptor> descriptors = new ConcurrentHashMap<>();

    public void register(SubjectTypeDescriptor descriptor) {
        if (descriptor == null || descriptor.subjectType() == null || descriptor.subjectType().isBlank()) {
            throw new IllegalArgumentException("subject type descriptor requires a non-blank subjectType");
        }
        descriptors.put(descriptor.subjectType(), descriptor);
    }

    public Optional<SubjectTypeDescriptor> get(String subjectType) {
        if (subjectType == null) return Optional.empty();
        return Optional.ofNullable(descriptors.get(subjectType));
    }
}
