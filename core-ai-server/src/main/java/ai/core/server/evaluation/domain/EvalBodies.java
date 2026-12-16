package ai.core.server.evaluation.domain;

import java.util.List;
import java.util.Map;

/**
 * Versioned JSON payloads stored in evaluation tables. These are internal shapes; the
 * externally visible contracts are the WebService DTOs.
 *
 * @author stephen
 */
public final class EvalBodies {
    private EvalBodies() {
    }

    public static class CaseBody {
        public String caseId;
        public CaseInput input;
        public CaseReference reference;
        public List<String> graderRefs;
        public String graderParametersJson;
        public CaseEnvironment environment;
        public CaseMetadata metadata;
    }

    public static class CaseInput {
        public String mode;
        public String text;
        public List<String> turns;
        public ConversationScenario scenario;
        public Map<String, String> variables;
    }

    public static class ConversationScenario {
        public String startingPrompt;
        public String conversationPlan;
        public String userPersona;
        public Integer maxUserTurns;
    }

    public static class CaseReference {
        public String output;
        public List<String> answers;
        public String rubric;
        public List<EvalAssertion> assertions;
        public List<ExpectedToolCall> trajectory;
        public List<String> contextDocuments;
    }

    public static class ExpectedToolCall {
        public String toolName;
        public String argsJson;
        public String argMatchMode;
    }

    public static class EvalAssertion {
        public String kind;
        public String path;
        public String jsonPointer;
        public Double expectedNumber;
        public Double tolerance;
        public String expectedString;
        public Boolean expectedBoolean;
    }

    public static class CaseEnvironment {
        public String fixtureRef;
        public String clock;
        public List<MockToolRule> mockResponses;
        public Boolean strictMock;
    }

    public static class MockToolRule {
        public String toolName;
        public String argMatchMode;
        public String argsJson;
        public String argsPattern;
        public String response;
        public String error;
    }

    public static class CaseMetadata {
        public List<String> tags;
        public String split;
        public Double weight;
        public String source;
        public String note;
    }

    public static class GraderSuiteBody {
        public List<GraderDefinition> graders;
        public String successPolicy;
    }

    public static class GraderDefinition {
        public String id;
        public String kind;
        public Boolean required;
        public String mode;
        public Boolean defaultApplicable;
        public List<String> tagFilter;
        public String configJson;
        public String expectedRouteFingerprint;
        public String normalization;
        public String pattern;
        public String contains;
        public Double failMax;
        public Double passMin;
        public String metricName;
    }

    public static class EvalSpecBody {
        public String datasetRevisionId;
        public String datasetFingerprint;
        public String graderSuiteId;
        public String profile;
        public Integer repetitions;
        public Integer agentConcurrency;
        public Integer trialDeadlineSeconds;
        public Integer trialMaxTurns;
        public Integer runDeadlineSeconds;
        public String defaultEvaluationClock;
        public String split;
        public List<String> caseIds;
        public String simulatorModel;
        public Double simulatorTemperature;
    }

    public static class CandidateSnapshotBody {
        public String agentId;
        public String source;
        public String sourceRevision;
        public String name;
        public String description;
        public String definitionType;
        public String systemPrompt;
        public String model;
        public String multiModalModel;
        public Double temperature;
        public String thinkingEffort;
        public Integer maxTurns;
        public Integer timeoutSeconds;
        public String inputTemplate;
        public Map<String, String> variables;
        public String responseSchema;
        public Boolean memoryEnabled;
        public Boolean modelVersionPinned;
        public List<DeclaredTool> declaredTools;
        public List<String> capabilityNotes;
    }

    public static class DeclaredTool {
        public String name;
        public String description;
        public String source;
        public String parametersSchemaJson;
        public String schemaHash;
    }

    public static class GradingBundle {
        public String graderSuiteId;
        public List<GraderResult> results;
    }

    public static class GraderResult {
        public String graderId;
        public Boolean required;
        public String status;
        public String verdict;
        public Double score;
        public String feedback;
        public List<MetricValue> metrics;
        public List<Evidence> evidence;
        public JudgeUsage judgeUsage;
        public Long durationMs;
        public String error;
    }

    public static class JudgeUsage {
        public String model;
        public String routeFingerprint;
        public Integer inputTokens;
        public Integer outputTokens;
        public Double costUsd;
    }

    public static class SimulatorUsage {
        public Integer turnIndex;
        public String model;
        public String resolvedModel;
        public String providerId;
        public Integer inputTokens;
        public Integer outputTokens;
        public Integer cachedInputTokens;
        public Double costUsd;
    }

    public static class MetricValue {
        public String name;
        public Double value;
        public String unit;
        public String direction;
    }

    public static class Evidence {
        public String kind;
        public String artifactPath;
        public String jsonPointer;
        public String expected;
        public String actual;
    }

    public static class RunReport {
        public Integer plannedTrials;
        public Integer success;
        public Integer failure;
        public Integer unmeasured;
        public Double successLowerBound;
        public Double successUpperBound;
        public Double measurementCoverage;
        public Double measuredSuccessRate;
        public Double weightedSuccessLowerBound;
        public Double weightedSuccessUpperBound;
        public List<CaseReport> cases;
        public List<GraderReport> graders;
        public Long p50DurationMs;
        public Long p95DurationMs;
        public Integer inputTokens;
        public Integer outputTokens;
        public Double targetCostUsd;
        public Double judgeCostUsd;
        public Double simulatorCostUsd;
        public Double totalCostUsd;
        public Double costCoverage;
        public Boolean costKnown;
        public List<String> notes;
    }

    public static class CaseReport {
        public String caseId;
        public String split;
        public Double weight;
        public Integer success;
        public Integer failure;
        public Integer unmeasured;
        public Double successFraction;
        public Boolean anySuccess;
        public Boolean allSuccess;
        public List<TrialSummary> trials;
    }

    public static class TrialSummary {
        public Integer repetitionIndex;
        public String executionResult;
        public String taskResult;
        public Long durationMs;
        public Integer inputTokens;
        public Integer outputTokens;
    }

    public static class TrialUsage {
        public String model;
        public String resolvedModel;
        public String providerId;
        public Integer inputTokens;
        public Integer outputTokens;
        public Integer cachedInputTokens;
        public Double targetCostUsd;
        public Integer judgeInputTokens;
        public Integer judgeOutputTokens;
        public Double judgeCostUsd;
        public Integer simulatorInputTokens;
        public Integer simulatorOutputTokens;
        public Double simulatorCostUsd;
    }

    public static class GraderReport {
        public String graderId;
        public Boolean required;
        public Integer applicable;
        public Integer completed;
        public Integer pass;
        public Integer fail;
        public Integer indeterminate;
        public Integer error;
        public Integer notRunTargetFailed;
        public Double passRate;
        public Double meanScore;
        public Double p50Score;
        public Double minScore;
        public Double maxScore;
        public List<MetricSummary> metricSummaries;
    }

    public static class MetricSummary {
        public String name;
        public Double mean;
        public Integer count;
    }

    public static class ComparisonReport {
        public String grade;
        public List<String> differences;
        public Integer pairedCases;
        public Integer candidateWins;
        public Integer ties;
        public Integer baselineWins;
        public Double meanDelta;
        public Double ciLow;
        public Double ciHigh;
        public Integer regressions;
        public Integer newHardFailures;
        public String statisticsVersion;
        public List<CaseDelta> cases;
        public List<GraderDelta> graderDeltas;
    }

    public static class GraderDelta {
        public String graderId;
        public Integer pairedCases;
        public Double baselineMeanScore;
        public Double candidateMeanScore;
        public Double meanDelta;
        public Double ciLow;
        public Double ciHigh;
        public Integer regressions;
    }

    public static class EvalTrajectory {
        public String traceId;
        public List<String> agentRunIds;
        public List<String> traceIds;
        public Integer turnCount;
        public List<TrajectoryStep> steps;
        public List<ToolCallRecord> toolCalls;
    }

    public static class TrajectoryStep {
        public Integer stepIndex;
        public Integer turnIndex;
        public String timestamp;
        public String role;
        public String content;
        public String toolName;
        public String toolArgsJson;
        public String toolStatus;
        public String toolResult;
    }

    public static class ToolCallRecord {
        public Integer sequenceIndex;
        public Integer turnIndex;
        public String toolName;
        public String argsJson;
        public String status;
        public String result;
    }

    public static class CaseDelta {
        public String caseId;
        public Double baselineSuccessFraction;
        public Double candidateSuccessFraction;
        public Double delta;
    }
}
