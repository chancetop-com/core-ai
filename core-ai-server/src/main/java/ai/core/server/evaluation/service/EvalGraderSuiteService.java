package ai.core.server.evaluation.service;

import ai.core.server.evaluation.EvalHashing;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.domain.GraderSuiteEntity;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.grading.EvalGraderRegistry;
import ai.core.server.evaluation.grading.model.EvalDecisionJudgeGateway;
import ai.core.server.evaluation.grading.model.JudgeConfigSupport;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Validates, tests, and freezes immutable grader suites including judge route fingerprints.
 *
 * @author stephen
 */
public class EvalGraderSuiteService {
    @Inject
    EvaluationStore evaluationStore;
    @Inject
    EvalGraderEngine graderEngine;
    @Inject
    EvalDecisionJudgeGateway judgeGateway;

    public EvalBodies.GraderSuiteBody parse(String bodyJson) {
        if (bodyJson == null || bodyJson.isBlank()) throw new EvalValidationException("body", "suite body is required");
        try {
            var suite = JsonUtil.fromJson(EvalBodies.GraderSuiteBody.class, bodyJson);
            graderEngine.validateSuite(suite);
            return suite;
        } catch (EvalValidationException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new EvalValidationException("body", e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new EvalValidationException("body", "invalid suite JSON: " + e.getMessage(), e);
        }
    }

    public String test(String bodyJson) {
        var suite = parse(bodyJson);
        var checks = new ArrayList<Map<String, Object>>();
        boolean hasJudgeError = false;
        for (var grader : suite.graders) {
            var check = buildGraderCheck(grader);
            if ("ERROR".equals(check.get("status"))) hasJudgeError = true;
            checks.add(check);
        }
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("status", hasJudgeError ? "ERROR" : "STRUCTURAL_ONLY");
        receipt.put("validated_at", ZonedDateTime.now().toString());
        receipt.put("success_policy", EvalGraderEngine.SUCCESS_POLICY);
        receipt.put("checks", checks);
        receipt.put("note", hasJudgeError
            ? "one or more judge graders cannot execute because decision judge runtime is unavailable"
            : "structural validation passed for deterministic, trajectory, and judge graders");
        return JsonUtil.toJson(receipt);
    }

    public GraderSuiteEntity create(EvaluationEntity evaluation, String bodyJson, String name, String actorId) {
        var suiteBody = parse(bodyJson);
        freezeJudgeRoutes(suiteBody);
        var entity = new GraderSuiteEntity();
        entity.id = UUID.randomUUID().toString();
        entity.evaluationId = evaluation.id;
        entity.revision = evaluationStore.nextGraderSuiteRevision(evaluation.id);
        entity.name = name == null || name.isBlank() ? "suite-" + entity.revision : name.trim();
        entity.fingerprint = EvalHashing.hashObject(suiteBody);
        entity.bodyJson = JsonUtil.toJson(suiteBody);
        entity.testReceiptJson = test(entity.bodyJson);
        entity.createdBy = actorId;
        entity.createdAt = ZonedDateTime.now();
        evaluationStore.insertGraderSuite(entity);
        return entity;
    }

    public List<String> validateCaseCoverage(EvalBodies.GraderSuiteBody suite, EvalBodies.CaseBody caseBody) {
        var errors = new ArrayList<String>();
        var split = graderEngine.splitApplicable(suite, caseBody);
        if (split.applicable.isEmpty()) {
            errors.add("no applicable grader in suite for grader_refs");
            return errors;
        }
        if (split.required.isEmpty()) {
            errors.add("no applicable required grader for grader_refs");
        }
        for (var grader : split.applicable) {
            errors.addAll(graderEngine.validateCaseRequirements(grader, caseBody));
        }
        return errors;
    }

    private void freezeJudgeRoutes(EvalBodies.GraderSuiteBody suiteBody) {
        if (suiteBody.graders == null) return;
        for (var grader : suiteBody.graders) {
            var kind = EvalEnums.GraderKind.valueOf(grader.kind);
            if (!EvalGraderRegistry.isJudgeKind(kind)) continue;
            var root = JudgeConfigSupport.requireObject(grader);
            var explicit = JudgeConfigSupport.optionalString(root, "expectedRouteFingerprint", grader.id);
            if (explicit != null && !explicit.isBlank()) {
                grader.expectedRouteFingerprint = explicit;
                continue;
            }
            if (grader.expectedRouteFingerprint != null && !grader.expectedRouteFingerprint.isBlank()) {
                continue;
            }
            if (judgeGateway != null) {
                var modelAlias = JudgeConfigSupport.requireModelAlias(root, grader.id);
                grader.expectedRouteFingerprint = judgeGateway.currentRouteFingerprint(modelAlias);
            }
        }
    }

    private Map<String, Object> buildGraderCheck(EvalBodies.GraderDefinition grader) {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("grader_id", grader.id);
        check.put("kind", grader.kind);
        check.put("valid", Boolean.TRUE);
        check.put("mode", grader.mode == null ? "BOOLEAN" : grader.mode);
        var kind = EvalEnums.GraderKind.valueOf(grader.kind);
        if (!EvalGraderRegistry.isJudgeKind(kind)) {
            check.put("status", "OK");
            return check;
        }
        var root = JudgeConfigSupport.requireObject(grader);
        var modelAlias = JudgeConfigSupport.requireModelAlias(root, grader.id);
        check.put("model_alias", modelAlias);
        if (judgeGateway == null || !judgeGateway.isAvailable()) {
            check.put("valid", Boolean.FALSE);
            check.put("status", "ERROR");
            check.put("error", "judge decision provider is unavailable in this runtime");
            return check;
        }
        var routeFingerprint = grader.expectedRouteFingerprint != null && !grader.expectedRouteFingerprint.isBlank()
            ? grader.expectedRouteFingerprint
            : judgeGateway.currentRouteFingerprint(modelAlias);
        check.put("status", "OK");
        if (routeFingerprint != null) {
            check.put("route_fingerprint", routeFingerprint);
        }
        return check;
    }
}
