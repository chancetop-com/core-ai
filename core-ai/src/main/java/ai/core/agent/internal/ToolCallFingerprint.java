package ai.core.agent.internal;

import ai.core.llm.domain.FunctionCall;
import ai.core.tool.approval.CanonicalToolArguments;
import core.framework.crypto.Hash;

import java.util.Objects;

/**
 * Canonical fingerprint of a tool call based on tool name and canonicalized arguments hash.
 *
 * @author Stephen
 */
public class ToolCallFingerprint {
    public static ToolCallFingerprint of(FunctionCall call) {
        return new ToolCallFingerprint(
                call.function.name,
                hashArguments(call.function.arguments)
        );
    }

    static String hashArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) return "";
        var stripped = arguments.strip();
        try {
            return CanonicalToolArguments.canonicalizeJson(stripped).sha256Hex();
        } catch (RuntimeException e) {
            return Hash.sha256Hex(stripped);
        }
    }

    private final String toolName;
    private final String argumentsHash;

    public ToolCallFingerprint(String toolName, String argumentsHash) {
        this.toolName = toolName;
        this.argumentsHash = argumentsHash;
    }

    public String getToolName() {
        return toolName;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ToolCallFingerprint that)) return false;
        return Objects.equals(toolName, that.toolName) && Objects.equals(argumentsHash, that.argumentsHash);
    }

    @Override
    public int hashCode() {
        return Objects.hash(toolName, argumentsHash);
    }
}
