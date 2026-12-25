package ai.core.tool.approval;

import ai.core.llm.domain.FunctionCall;
import ai.core.tool.ToolCall;

import java.util.Optional;

/**
 * @author Stephen
 */
@FunctionalInterface
public interface ToolApprovalPolicy {
    ToolApprovalPolicy AUTO_ALL = (tool, call, providerId) -> Optional.empty();

    Optional<ToolApprovalRule> match(ToolCall tool, FunctionCall call, String providerId);

    default boolean isEmpty() {
        return this == AUTO_ALL;
    }
}
