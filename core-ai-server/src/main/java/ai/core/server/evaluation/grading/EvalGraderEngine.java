package ai.core.server.evaluation.grading;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.deterministic.DeterministicGraderSupport;
import core.framework.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Orchestrates trial grading across registered SPI graders while enforcing applicability,
 * target-failure isolation and bounded verdict rules.
 *
 * @author stephen
 */
public class EvalGraderEngine {
    public static final String SUCCESS_POLICY = "ALL_APPLICABLE_REQUIRED_PASS";

    @Inject
    EvalGraderRegistry registry;

    private EvalGraderRegistry fallbackRegistry;

    public void setRegistry(EvalGraderRegistry registry) {
        this.registry = registry;
    }

    public EvalBodies.GradingBundle grade(EvalBodies.GraderSuiteBody suite, EvalBodies.CaseBody caseBody,
                                          String output, EvalEnums.ExecutionResult executionResult) {
        return grade(suite, GradingContext.ofOutput(caseBody, output, executionResult, null));
    }

    public EvalBodies.GradingBundle grade(EvalBodies.GraderSuiteBody suite, GradingContext context) {
        var bundle = new EvalBodies.GradingBundle();
        bundle.graderSuiteId = context == null ? null : context.graderSuiteId();
        bundle.results = new ArrayList<>(8);
        if (suite == null || suite.graders == null || context == null) return bundle;
        var applicable = applicable(suite, context.evalCase());
        for (var grader : applicable) {
            bundle.results.add(gradeOne(grader, context));
        }
        return bundle;
    }

    public List<EvalBodies.GraderDefinition> applicable(EvalBodies.GraderSuiteBody suite, EvalBodies.CaseBody caseBody) {
        var result = new ArrayList<EvalBodies.GraderDefinition>();
        if (suite == null || suite.graders == null || caseBody == null) return result;
        if (caseBody.graderRefs != null && !caseBody.graderRefs.isEmpty()) {
            return matchExplicitRefs(suite.graders, caseBody.graderRefs);
        }
        var caseTags = caseBody.metadata == null ? null : caseBody.metadata.tags;
        for (var grader : suite.graders) {
            if (grader == null || grader.id == null) continue;
            if (Boolean.FALSE.equals(grader.defaultApplicable)) continue;
            if (matchesTagFilter(grader.tagFilter, caseTags)) {
                result.add(grader);
            }
        }
        return result;
    }

    public String normalize(String value, String normalization) {
        return DeterministicGraderSupport.normalize(value, normalization);
    }

    public void validateSuite(EvalBodies.GraderSuiteBody suite) {
        if (suite == null || suite.graders == null || suite.graders.isEmpty()) {
            throw new IllegalArgumentException("suite must contain at least one grader");
        }
        if (suite.successPolicy != null && !SUCCESS_POLICY.equals(suite.successPolicy)) {
            throw new IllegalArgumentException("unsupported success_policy: " + suite.successPolicy);
        }
        var ids = new HashMap<String, Boolean>();
        int required = 0;
        for (var grader : suite.graders) {
            validateGraderEntry(grader, ids);
            if (Boolean.TRUE.equals(grader.required)) required++;
        }
        if (required == 0) throw new IllegalArgumentException("suite must contain at least one required grader");
    }

    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        if (grader == null || grader.kind == null) return List.of();
        var kind = EvalEnums.GraderKind.valueOf(grader.kind);
        return registry().get(kind).validateCaseRequirements(grader, caseBody);
    }

    public BodiesResult splitApplicable(EvalBodies.GraderSuiteBody suite, EvalBodies.CaseBody caseBody) {
        var applicable = applicable(suite, caseBody);
        var required = new ArrayList<EvalBodies.GraderDefinition>();
        for (var grader : applicable) {
            if (Boolean.TRUE.equals(grader.required)) required.add(grader);
        }
        return new BodiesResult(applicable, required);
    }

    private EvalBodies.GraderResult gradeOne(EvalBodies.GraderDefinition grader, GradingContext context) {
        var result = new EvalBodies.GraderResult();
        result.graderId = grader.id;
        result.required = Boolean.TRUE.equals(grader.required);
        result.status = EvalEnums.GradingStatus.COMPLETED.name();
        result.metrics = new ArrayList<>();
        result.evidence = new ArrayList<>();
        long started = System.nanoTime();
        try {
            if (context.executionResult() != EvalEnums.ExecutionResult.SUCCEEDED) {
                result.status = EvalEnums.GradingStatus.NOT_RUN_TARGET_FAILED.name();
                result.verdict = null;
                result.feedback = "target execution did not succeed: " + context.executionResult();
                return result;
            }
            var kind = EvalEnums.GraderKind.valueOf(grader.kind);
            var impl = registry().get(kind);
            var score = impl.grade(grader, context, result);
            applyVerdict(grader, result, score);
        } catch (GraderInputException e) {
            result.status = EvalEnums.GradingStatus.ERROR.name();
            result.error = e.getMessage();
        } catch (IllegalArgumentException e) {
            result.status = EvalEnums.GradingStatus.ERROR.name();
            result.error = "invalid grader configuration: " + e.getMessage();
        } catch (RuntimeException e) {
            result.status = EvalEnums.GradingStatus.ERROR.name();
            result.error = "grader failed: " + e.getMessage();
        } finally {
            result.durationMs = (System.nanoTime() - started) / 1_000_000;
        }
        return result;
    }

    private void validateGraderEntry(EvalBodies.GraderDefinition grader, Map<String, Boolean> ids) {
        if (grader == null || grader.id == null || grader.id.isBlank()) {
            throw new IllegalArgumentException("grader id is required");
        }
        if (ids.put(grader.id, Boolean.TRUE) != null) {
            throw new IllegalArgumentException("duplicate grader id: " + grader.id);
        }
        if (grader.kind == null) throw new IllegalArgumentException("grader " + grader.id + " kind is required");
        var kind = EvalEnums.GraderKind.valueOf(grader.kind);
        registry().get(kind).validateDefinition(grader);
        var mode = EvalEnums.GraderMode.valueOf(grader.mode == null ? "BOOLEAN" : grader.mode);
        if (mode == EvalEnums.GraderMode.BOUNDED_SCORE) {
            var failMax = grader.failMax == null ? 0.2 : grader.failMax;
            var passMin = grader.passMin == null ? 0.8 : grader.passMin;
            if (!(failMax >= 0 && failMax < passMin && passMin <= 1)) {
                throw new IllegalArgumentException("grader " + grader.id + " requires 0 <= failMax < passMin <= 1");
            }
        }
    }

    private List<EvalBodies.GraderDefinition> matchExplicitRefs(List<EvalBodies.GraderDefinition> graders, List<String> refs) {
        var result = new ArrayList<EvalBodies.GraderDefinition>();
        var byId = new HashMap<String, EvalBodies.GraderDefinition>();
        for (var grader : graders) {
            if (grader != null && grader.id != null) byId.put(grader.id, grader);
        }
        for (var ref : refs) {
            var grader = byId.get(ref);
            if (grader != null) result.add(grader);
        }
        return result;
    }

    private boolean matchesTagFilter(List<String> tagFilter, List<String> caseTags) {
        if (tagFilter == null || tagFilter.isEmpty()) return true;
        if (caseTags == null || caseTags.isEmpty()) return false;
        var tagSet = new HashSet<>(caseTags);
        for (var tag : tagFilter) {
            if (tagSet.contains(tag)) return true;
        }
        return false;
    }

    private void applyVerdict(EvalBodies.GraderDefinition grader, EvalBodies.GraderResult result, Double passScore) {
        if (passScore == null) {
            result.score = null;
            result.verdict = EvalEnums.Verdict.INDETERMINATE.name();
            return;
        }
        var mode = EvalEnums.GraderMode.valueOf(grader.mode == null ? "BOOLEAN" : grader.mode);
        if (mode == EvalEnums.GraderMode.BOOLEAN) {
            result.verdict = passScore > 0 ? EvalEnums.Verdict.PASS.name() : EvalEnums.Verdict.FAIL.name();
            result.score = passScore;
            return;
        }
        var failMax = grader.failMax == null ? 0.2 : grader.failMax;
        var passMin = grader.passMin == null ? 0.8 : grader.passMin;
        result.score = passScore;
        if (passScore <= failMax) {
            result.verdict = EvalEnums.Verdict.FAIL.name();
        } else if (passScore >= passMin) {
            result.verdict = EvalEnums.Verdict.PASS.name();
        } else {
            result.verdict = EvalEnums.Verdict.INDETERMINATE.name();
        }
    }

    private EvalGraderRegistry registry() {
        if (registry != null) return registry;
        if (fallbackRegistry == null) fallbackRegistry = new EvalGraderRegistry();
        return fallbackRegistry;
    }

    public static class BodiesResult {
        public final List<EvalBodies.GraderDefinition> applicable;
        public final List<EvalBodies.GraderDefinition> required;

        public BodiesResult(List<EvalBodies.GraderDefinition> applicable, List<EvalBodies.GraderDefinition> required) {
            this.applicable = applicable;
            this.required = required;
        }
    }
}
