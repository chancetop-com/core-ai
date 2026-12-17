package ai.core.server.agent;

import core.framework.web.exception.BadRequestException;

/**
 * Normalization and validation for the optional, non-unique display name.
 *
 * @author stephen
 */
public final class AgentDisplayName {
    private static final int MAX_LENGTH = 128;

    public static String normalizeAndValidate(String raw) {
        if (raw == null) return null;
        var trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.codePointCount(0, trimmed.length()) > MAX_LENGTH) {
            throw new BadRequestException("display_name must not exceed 128 characters", "INVALID_DISPLAY_NAME");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x1F || ch == 0x7F) {
                throw new BadRequestException("display_name must not contain control characters", "INVALID_DISPLAY_NAME");
            }
        }
        return trimmed;
    }

    private AgentDisplayName() {
    }
}
