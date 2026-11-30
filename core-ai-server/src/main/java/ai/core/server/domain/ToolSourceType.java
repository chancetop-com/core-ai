package ai.core.server.domain;

/**
 * Enum representing the source type of a tool reference.
 * Used in ToolRef to indicate where to look up the tool.
 */
public enum ToolSourceType {
    BUILTIN,
    MCP,
    API,
    AGENT,
    LLM_CALL
}