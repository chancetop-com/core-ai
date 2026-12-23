package ai.core.server.skill;

import ai.core.sandbox.SandboxConstants;
import ai.core.server.skill.quality.SkillCapabilityCatalog;
import ai.core.server.skill.quality.SkillPermissionDeclaration;
import ai.core.tool.BuiltinTools;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolProvider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reports which model-visible runtime tools a skill's {@code allowed-tools} declaration needs the agent to bind.
 * <p>
 * Skill script dependencies and model tool bindings belong to different maintainers: the skill author declares
 * the fixed capabilities its scripts call, while the agent author decides whether the model gets bash, file or
 * Python tools. This analysis only finds the gap for the agent editor; it grants nothing and changes no tool
 * registry.
 *
 * @author core-ai
 */
public final class SkillRuntimeRequirements {
    private static final String BUILTIN_REF_PREFIX = "builtin:";

    private static final List<String> GROUP_ORDER = List.of(
            ToolProvider.BUILTIN_BASH, ToolProvider.BUILTIN_CODE_EXECUTION, ToolProvider.BUILTIN_FILE_READ_ONLY,
            ToolProvider.BUILTIN_FILES, ToolProvider.BUILTIN_FILE_OPERATIONS, ToolProvider.BUILTIN_PLANNING,
            ToolProvider.BUILTIN_MULTIMODAL, ToolProvider.BUILTIN_WEB, ToolProvider.BUILTIN_GITHUB,
            ToolProvider.BUILTIN_MEDIA_GENERATION, ToolProvider.BUILTIN_DECISION, ToolProvider.BUILTIN_EVENTS,
            ToolProvider.BUILTIN_ALL);

    private static final Map<String, String> RUNTIME_TOOL_BY_CANONICAL = runtimeToolsByCanonical();
    private static final Map<String, List<String>> GROUPS_BY_TOOL = groupsByTool();

    public static Analysis analyze(List<String> allowedTools) {
        var required = new ArrayList<>(requiredRuntimeTools(allowedTools));
        if (required.isEmpty()) return new Analysis(List.of(), List.of());
        required.sort(String::compareTo);
        var requirements = new ArrayList<Requirement>(required.size());
        for (var tool : required) {
            requirements.add(new Requirement(tool, GROUPS_BY_TOOL.getOrDefault(tool, List.of())));
        }
        return new Analysis(List.copyOf(requirements), suggestedRefs(required));
    }

    private static Set<String> requiredRuntimeTools(List<String> allowedTools) {
        var required = new LinkedHashSet<String>();
        var declaration = SkillPermissionDeclaration.parse(allowedTools);
        for (var entry : declaration.entries()) {
            if (!"tool".equals(entry.kind()) || entry.parts().isEmpty()) continue;
            var selector = entry.parts().getFirst();
            var direct = RUNTIME_TOOL_BY_CANONICAL.get(selector);
            if (direct != null) {
                required.add(direct);
                continue;
            }
            if (!SkillCapabilityCatalog.isKnownGroup(selector)) continue;
            for (var member : SkillCapabilityCatalog.groupMembers(selector)) {
                var tool = RUNTIME_TOOL_BY_CANONICAL.get(member);
                if (tool != null) required.add(tool);
            }
        }
        return required;
    }

    private static List<String> suggestedRefs(List<String> required) {
        var remaining = new LinkedHashSet<>(required);
        var refs = new ArrayList<String>();
        while (!remaining.isEmpty()) {
            String bestGroup = null;
            var bestCover = 0;
            var bestSize = Integer.MAX_VALUE;
            for (var group : GROUP_ORDER) {
                if (ToolProvider.BUILTIN_ALL.equals(group)) continue;
                var covered = covered(group, remaining);
                if (covered.isEmpty()) continue;
                var size = BuiltinTools.GROUPED_SETS.getOrDefault(group, List.of()).size();
                if (covered.size() > bestCover || covered.size() == bestCover && size < bestSize) {
                    bestGroup = group;
                    bestCover = covered.size();
                    bestSize = size;
                }
            }
            if (bestGroup == null) break;
            refs.add(BUILTIN_REF_PREFIX + bestGroup);
            remaining.removeAll(covered(bestGroup, remaining));
        }
        return List.copyOf(refs);
    }

    private static List<String> covered(String group, Set<String> remaining) {
        var result = new ArrayList<String>();
        for (var tool : BuiltinTools.GROUPED_SETS.getOrDefault(group, List.of())) {
            if (remaining.contains(tool.getName())) result.add(tool.getName());
        }
        return result;
    }

    private static Map<String, String> runtimeToolsByCanonical() {
        var result = new LinkedHashMap<String, String>();
        for (var name : SandboxConstants.INTERCEPTED_TOOLS) {
            result.put(SkillCapabilityCatalog.canonical(name), name);
        }
        return Map.copyOf(result);
    }

    private static Map<String, List<String>> groupsByTool() {
        var result = new LinkedHashMap<String, List<String>>();
        for (var group : GROUP_ORDER) {
            for (ToolCall tool : BuiltinTools.GROUPED_SETS.getOrDefault(group, List.of())) {
                if (!RUNTIME_TOOL_BY_CANONICAL.containsValue(tool.getName())) continue;
                result.computeIfAbsent(tool.getName(), ignored -> new ArrayList<>()).add(BUILTIN_REF_PREFIX + group);
            }
        }
        var immutable = new LinkedHashMap<String, List<String>>();
        result.forEach((tool, refs) -> immutable.put(tool, List.copyOf(refs)));
        return Map.copyOf(immutable);
    }

    private SkillRuntimeRequirements() {
    }

    /**
     * @param tool         runtime tool the model must be able to call, e.g. {@code run_bash_command}
     * @param satisfiedBy  builtin registry ids that provide the tool, e.g. {@code builtin:builtin-bash}
     */
    public record Requirement(String tool, List<String> satisfiedBy) {
        public Requirement {
            satisfiedBy = satisfiedBy == null ? List.of() : List.copyOf(satisfiedBy);
        }
    }

    /**
     * @param requirements one entry per required runtime tool
     * @param suggestedRefs minimal builtin registry ids whose binding satisfies every requirement
     */
    public record Analysis(List<Requirement> requirements, List<String> suggestedRefs) {
        public Analysis {
            requirements = requirements == null ? List.of() : List.copyOf(requirements);
            suggestedRefs = suggestedRefs == null ? List.of() : List.copyOf(suggestedRefs);
        }
    }
}
