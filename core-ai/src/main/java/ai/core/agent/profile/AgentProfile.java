package ai.core.agent.profile;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * Pure data object representing a user-defined agent configuration.
 * No filesystem or persistence knowledge — populated by AgentProfileProvider implementations.
 *
 * @author lim chen
 */
public class AgentProfile {
    private String name;
    private String description;
    private String systemPrompt;
    private String model;
    private Double temperature;
    private Integer maxTurnNumber;
    private List<String> tools;
    private List<String> disallowedTools;
    private AgentProfileKind kind = AgentProfileKind.SUBAGENT;
    private Integer turnTimeoutSeconds;
    private String path;
    private String source;
    private int priority;
    private String reasoningEffort;

    public String name() {
        return name;
    }

    public AgentProfile name(String name) {
        this.name = name;
        return this;
    }

    public String description() {
        return description;
    }

    public AgentProfile description(String description) {
        this.description = description;
        return this;
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public AgentProfile systemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
        return this;
    }

    public String model() {
        return model;
    }

    public AgentProfile model(String model) {
        this.model = model;
        return this;
    }

    public Double temperature() {
        return temperature;
    }

    public AgentProfile temperature(Double temperature) {
        this.temperature = temperature;
        return this;
    }

    public Integer maxTurnNumber() {
        return maxTurnNumber;
    }

    public AgentProfile maxTurnNumber(Integer maxTurnNumber) {
        this.maxTurnNumber = maxTurnNumber;
        return this;
    }

    public List<String> tools() {
        return tools;
    }

    public AgentProfile tools(List<String> tools) {
        this.tools = tools;
        return this;
    }

    public List<String> disallowedTools() {
        return disallowedTools;
    }

    public AgentProfile disallowedTools(List<String> disallowedTools) {
        this.disallowedTools = disallowedTools;
        return this;
    }

    public AgentProfileKind kind() {
        return kind;
    }

    public AgentProfile kind(AgentProfileKind kind) {
        this.kind = kind == null ? AgentProfileKind.SUBAGENT : kind;
        return this;
    }

    public boolean isSession() {
        return kind == AgentProfileKind.SESSION;
    }

    public Integer turnTimeoutSeconds() {
        return turnTimeoutSeconds;
    }

    public AgentProfile turnTimeoutSeconds(Integer turnTimeoutSeconds) {
        this.turnTimeoutSeconds = turnTimeoutSeconds;
        return this;
    }

    /**
     * The allowlist after removing disallowed names. A null allowlist stays null (inherit all tools).
     */
    public List<String> effectiveTools() {
        if (tools == null) return null;
        if (disallowedTools == null || disallowedTools.isEmpty()) return tools;
        var denied = new HashSet<String>();
        for (var name : disallowedTools) {
            if (name != null && !name.isBlank()) denied.add(name.trim().toLowerCase(Locale.ROOT));
        }
        var allowed = new ArrayList<String>();
        for (var name : tools) {
            if (name != null && !name.isBlank() && !denied.contains(name.trim().toLowerCase(Locale.ROOT))) {
                allowed.add(name);
            }
        }
        return allowed;
    }

    public String path() {
        return path;
    }

    public AgentProfile path(String path) {
        this.path = path;
        return this;
    }

    public String source() {
        return source;
    }

    public AgentProfile source(String source) {
        this.source = source;
        return this;
    }

    public int priority() {
        return priority;
    }

    public AgentProfile priority(int priority) {
        this.priority = priority;
        return this;
    }

    public String reasoningEffort() {
        return reasoningEffort;
    }

    public AgentProfile reasoningEffort(String reasoningEffort) {
        this.reasoningEffort = reasoningEffort;
        return this;
    }
}
