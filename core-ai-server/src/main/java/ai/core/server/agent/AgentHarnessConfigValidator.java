package ai.core.server.agent;

import ai.core.agent.guard.JsonPathEscalationMatcher;
import ai.core.agent.guard.JsonSchemaValidator;
import ai.core.api.server.agent.AgentBudgetConfigView;
import ai.core.api.server.agent.AgentDoomLoopConfigView;
import ai.core.api.server.agent.AgentOutcomeGuardConfigView;
import ai.core.api.server.agent.AgentOutcomeProbeConfigView;
import ai.core.api.server.agent.OutcomeProbeTypeView;
import ai.core.server.skill.SkillService;
import core.framework.util.Strings;
import core.framework.web.exception.BadRequestException;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public final class AgentHarnessConfigValidator {
    private static final int MAX_EVIDENCE_CHARS = 1_000_000;

    public static String resolveRubric(SkillService skills, String ref, String owner) {
        var parts = reference(ref);
        var skill = skills.findByQualifiedNameOrNull(parts[0]);
        if (skill == null || skill.resources == null) throw invalidReference();
        skills.resolveAccessibleSkills(List.of(skill.id), owner);
        for (var resource : skill.resources) {
            if (resource != null && parts[1].equals(resource.path) && !Strings.isBlank(resource.content)) {
                return resource.content;
            }
        }
        throw invalidReference();
    }

    static void validate(String schema, AgentOutcomeGuardConfigView guard, AgentBudgetConfigView budget, AgentDoomLoopConfigView doomLoop) {
        if (!Strings.isBlank(schema)) {
            try {
                new JsonSchemaValidator(schema);
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("Invalid response_schema", "INVALID_RESPONSE_SCHEMA", e);
            }
        }
        if (guard != null) validateGuard(guard);
        if (budget != null) validateBudget(budget);
        if (doomLoop != null && (doomLoop.windowSize != null && doomLoop.windowSize <= 0 || doomLoop.threshold != null && doomLoop.threshold <= 0)) {
            throw new BadRequestException("Doom loop window and threshold must be positive");
        }
    }

    private static void validateGuard(AgentOutcomeGuardConfigView guard) {
        if (Boolean.TRUE.equals(guard.enabled) && Strings.isBlank(guard.rubric) && Strings.isBlank(guard.rubricRef)) {
            throw new BadRequestException("An enabled outcome_guard requires rubric or rubric_ref");
        }
        if (!Strings.isBlank(guard.rubricRef)) reference(guard.rubricRef);
        if (guard.maxIterations != null && (guard.maxIterations < 1 || guard.maxIterations > 5)) {
            throw new BadRequestException("max_iterations must be between 1 and 5");
        }
        double low = guard.grayZoneLow == null ? 0.25 : guard.grayZoneLow;
        double high = guard.grayZoneHigh == null ? 0.65 : guard.grayZoneHigh;
        if (!(low >= 0 && low < high && high <= 1)) throw new BadRequestException("Invalid gray zone");
        if (guard.toolEvidenceMaxChars != null && (guard.toolEvidenceMaxChars <= 0 || guard.toolEvidenceMaxChars > MAX_EVIDENCE_CHARS)) {
            throw new BadRequestException("Invalid tool_evidence_max_chars");
        }
        validateNames(guard.evidenceIncludeTools);
        validateNames(guard.evidenceExcludeTools);
        validateNames(guard.requiredEvidenceTools);
        validateNames(guard.escalationTriggerJsonPaths);
        try {
            new JsonPathEscalationMatcher(guard.escalationTriggerJsonPaths);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Invalid escalation_trigger_json_paths", "INVALID_ESCALATION_CONDITION", e);
        }
        if (guard.probes != null) validateProbes(guard.probes, high);
        validateMap(guard.decisionConfig);
        validateMap(guard.llmConfig);
        validateMap(guard.agentConfig);
        validateMap(guard.externalConfig);
    }

    private static void validateProbes(List<AgentOutcomeProbeConfigView> probes, double high) {
        var names = new HashSet<String>();
        for (var probe : probes) {
            if (probe == null || Strings.isBlank(probe.name) || probe.type == null || !names.add(probe.name)) {
                throw new BadRequestException("Each probe must have a unique name and type");
            }
            validateNames(probe.levels);
            validateMap(probe.criteria);
            if (probe.type == OutcomeProbeTypeView.CHOICE && (probe.criteria == null || probe.criteria.isEmpty())) {
                throw new BadRequestException("Choice probes require criteria");
            }
            if (probe.type == OutcomeProbeTypeView.CHOICE && probe.failWhen != null && !probe.criteria.containsKey(probe.failWhen)) {
                throw new BadRequestException("fail_when must match an available choice");
            }
            if (probe.type == OutcomeProbeTypeView.SCORE && (probe.levels == null || probe.levels.isEmpty())) {
                throw new BadRequestException("Score probes require ordered levels");
            }
            if (probe.grayZoneLow != null && !(probe.grayZoneLow >= 0 && probe.grayZoneLow < high)) {
                throw new BadRequestException("Invalid probe gray zone");
            }
            if (probe.failThreshold != null && !Double.isFinite(probe.failThreshold)) throw new BadRequestException("Invalid probe threshold");
        }
    }

    private static void validateBudget(AgentBudgetConfigView budget) {
        if (budget.maxTokens != null && budget.maxTokens < 0 || budget.maxOutputTokens != null && budget.maxOutputTokens < 0) {
            throw new BadRequestException("Token limits cannot be negative");
        }
        if (budget.maxCostUsd != null && (!Double.isFinite(budget.maxCostUsd) || budget.maxCostUsd < 0)) {
            throw new BadRequestException("Invalid cost limit");
        }
        if (budget.maxTimeSeconds != null && (budget.maxTimeSeconds <= 0 || budget.maxTimeSeconds > Long.MAX_VALUE / 1000)) {
            throw new BadRequestException("Invalid time limit");
        }
    }

    private static void validateNames(List<String> names) {
        if (names != null && names.stream().anyMatch(Strings::isBlank)) throw new BadRequestException("Names must not be blank");
    }

    private static void validateMap(Map<String, String> values) {
        if (values == null) return;
        values.forEach((key, value) -> {
            if (Strings.isBlank(key) || value == null) throw new BadRequestException("Invalid outcome_guard map entry");
        });
    }

    private static String[] reference(String ref) {
        var parts = ref.split(":", -1);
        if (parts.length != 2 || Strings.isBlank(parts[0]) || Strings.isBlank(parts[1])) throw invalidReference();
        if (!parts[0].contains("/") || parts[1].startsWith("/") || parts[1].contains("\\")) throw invalidReference();
        for (var segment : parts[1].split("/", -1)) {
            if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) throw invalidReference();
        }
        return parts;
    }

    private static BadRequestException invalidReference() {
        return new BadRequestException("rubric_ref must resolve to a readable inline Skill resource", "INVALID_RUBRIC_REFERENCE");
    }

    private AgentHarnessConfigValidator() {
    }
}
