package ai.core.server.tool;

import ai.core.api.server.tool.ApprovalWaitTimeoutActionView;
import ai.core.api.server.tool.ToolApprovalModeView;
import ai.core.api.server.tool.ToolRefView;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;
import ai.core.tool.approval.ToolApprovalMode;
import core.framework.web.exception.BadRequestException;

import java.util.List;

/**
 * Bidirectional mapping and validation between domain {@link ToolRef} and API {@link ToolRefView}.
 *
 * @author Stephen
 */
public final class ToolRefMapper {
    public static final int MIN_WAIT_TIMEOUT_SECONDS = 300;
    public static final int MIN_TOKEN_TTL_SECONDS = 300;
    public static final int MAX_TOKEN_TTL_SECONDS = 604800;
    public static final int MAX_GUIDE_URL_LENGTH = 512;

    public static ToolRef toDomain(ToolRefView view) {
        var ref = new ToolRef();
        ref.id = view.id;
        ref.type = view.type != null ? ToolSourceType.valueOf(view.type) : null;
        ref.source = view.source;
        if (ref.type == null) ref.inferTypeFromId();
        ref.approvalMode = view.approvalMode != null ? ToolApprovalMode.valueOf(view.approvalMode.name()) : null;
        ref.approvalWaitTimeoutSeconds = validateWaitTimeout(view.approvalWaitTimeoutSeconds);
        ref.approvalTokenTtlSeconds = validateTokenTtl(view.approvalTokenTtlSeconds);
        ref.onWaitTimeout = view.onWaitTimeout != null ? view.onWaitTimeout.name() : null;
        ref.requireApprovalToolNames = normalizeToolNames(view.requireApprovalToolNames);
        ref.approvalGuideUrl = validateGuideUrl(view.approvalGuideUrl);
        return ref;
    }

    public static ToolRefView toView(ToolRef ref) {
        var view = new ToolRefView();
        view.id = ref.id;
        view.type = ref.type != null ? ref.type.name() : null;
        view.source = ref.source;
        view.approvalMode = ref.approvalMode != null ? ToolApprovalModeView.valueOf(ref.approvalMode.name()) : null;
        view.approvalWaitTimeoutSeconds = ref.approvalWaitTimeoutSeconds;
        view.approvalTokenTtlSeconds = ref.approvalTokenTtlSeconds;
        view.onWaitTimeout = ref.onWaitTimeout != null ? ApprovalWaitTimeoutActionView.valueOf(ref.onWaitTimeout) : null;
        view.requireApprovalToolNames = ref.requireApprovalToolNames != null && !ref.requireApprovalToolNames.isEmpty()
                ? List.copyOf(ref.requireApprovalToolNames) : null;
        view.approvalGuideUrl = ref.approvalGuideUrl;
        return view;
    }

    private static Integer validateWaitTimeout(Integer seconds) {
        if (seconds == null) return null;
        if (seconds < MIN_WAIT_TIMEOUT_SECONDS) {
            throw new BadRequestException("approval_wait_timeout_seconds must be at least " + MIN_WAIT_TIMEOUT_SECONDS,
                    "INVALID_APPROVAL_CONFIG");
        }
        return seconds;
    }

    private static Integer validateTokenTtl(Integer seconds) {
        if (seconds == null) return null;
        if (seconds < MIN_TOKEN_TTL_SECONDS || seconds > MAX_TOKEN_TTL_SECONDS) {
            throw new BadRequestException("approval_token_ttl_seconds must be between "
                    + MIN_TOKEN_TTL_SECONDS + " and " + MAX_TOKEN_TTL_SECONDS, "INVALID_APPROVAL_CONFIG");
        }
        return seconds;
    }

    private static List<String> normalizeToolNames(List<String> names) {
        if (names == null || names.isEmpty()) return null;
        var cleaned = names.stream().filter(n -> n != null && !n.isBlank()).map(String::trim).distinct().toList();
        return cleaned.isEmpty() ? null : cleaned;
    }

    private static String validateGuideUrl(String url) {
        if (url == null || url.isBlank()) return null;
        var trimmed = url.trim();
        if (trimmed.length() > MAX_GUIDE_URL_LENGTH) {
            throw new BadRequestException("approval_guide_url must not exceed " + MAX_GUIDE_URL_LENGTH + " characters",
                    "INVALID_APPROVAL_CONFIG");
        }
        if (!trimmed.startsWith("https://")) {
            throw new BadRequestException("approval_guide_url must start with https://", "INVALID_APPROVAL_CONFIG");
        }
        return trimmed;
    }

    private ToolRefMapper() {
    }
}
