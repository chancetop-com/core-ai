package ai.core.server.workspace;

import java.util.List;

/**
 * Validates and normalizes workspace container image references against the configured prefix allowlist.
 *
 * @author stephen
 */
final class WorkspaceImages {
    private static final int MAX_IMAGE_LENGTH = 256;

    static String normalize(String image) {
        var trimmed = image == null ? "" : image.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > MAX_IMAGE_LENGTH || trimmed.chars().anyMatch(Character::isWhitespace)) {
            throw new WorkspaceException(WorkspaceException.INVALID_REQUEST, "invalid workspace image");
        }
        return trimmed;
    }

    static String normalizeOptional(String image, WorkspaceConfig config) {
        var normalized = normalize(image);
        if (normalized == null) return null;
        var prefixes = config == null || config.allowedImagePrefixes == null
                ? List.<String>of()
                : config.allowedImagePrefixes;
        for (var prefix : prefixes) {
            if (prefix != null && !prefix.isEmpty() && normalized.startsWith(prefix)) {
                return normalized;
            }
        }
        throw new WorkspaceException(WorkspaceException.INVALID_REQUEST, "workspace image is not allowed: " + normalized);
    }

    static String requireAllowed(String image, WorkspaceConfig config) {
        var normalized = normalizeOptional(image, config);
        if (normalized == null) {
            throw new WorkspaceException(WorkspaceException.INVALID_REQUEST, "invalid workspace image");
        }
        return normalized;
    }

    private WorkspaceImages() {
    }
}
