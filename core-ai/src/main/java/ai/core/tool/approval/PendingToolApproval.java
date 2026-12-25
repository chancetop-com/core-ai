package ai.core.tool.approval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * @author Stephen
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PendingToolApproval(String callId, String toolName, String toolSourceType, String toolNamespace,
                                  String toolDisplaySource, String matchedRefId, String canonicalArgsJson,
                                  String argsSha256, Integer waitTimeoutSeconds, Integer tokenTtlSeconds,
                                  String onWaitTimeout, String businessGuideUrl) {
}
