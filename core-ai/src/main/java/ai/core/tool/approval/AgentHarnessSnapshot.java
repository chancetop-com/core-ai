package ai.core.tool.approval;

import ai.core.agent.guard.ToolEvidenceRecord;
import ai.core.agent.todo.TodoSnapshot;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * @author Stephen
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentHarnessSnapshot(String originalQuery, String accumulatedOutput, int turnsUsed, long activeElapsedMs,
                                   List<ToolEvidenceRecord> evidenceRecords, long stageLlmMs, long stageMcpMs,
                                   long stageDecisionMs, long stageOutcomeGradeMs, int schemaRetryCount,
                                   boolean nativeResponseFormatDegraded, Map<Integer, Integer> guardIterationsByIndex,
                                   Map<Integer, List<String>> failedCriteriaByIndex, TodoTrackerSnapshot todoSnapshot,
                                   BudgetUsageSnapshot budgetUsage) {
    public AgentHarnessSnapshot {
        evidenceRecords = evidenceRecords == null ? List.of() : List.copyOf(evidenceRecords);
        guardIterationsByIndex = guardIterationsByIndex == null ? Map.of() : Map.copyOf(guardIterationsByIndex);
        failedCriteriaByIndex = failedCriteriaByIndex == null ? Map.of() : Map.copyOf(failedCriteriaByIndex);
    }

    public static AgentHarnessSnapshot empty(String originalQuery) {
        return new AgentHarnessSnapshot(originalQuery, "", 0, 0L, List.of(), 0L, 0L, 0L, 0L, 0, false,
                Map.of(), Map.of(), null, null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TodoTrackerSnapshot(int currentRunSeq, List<TodoSnapshot.TodoEntry> v1Entries, String v1Fingerprint,
                                      int v1UpdatedRunSeq, int v2UpdatedRunSeq, boolean hydratedFromHistory,
                                      boolean directReturnInCurrentRun, List<String> suppressedFingerprints) {
        public TodoTrackerSnapshot {
            v1Entries = v1Entries == null ? null : List.copyOf(v1Entries);
            suppressedFingerprints = suppressedFingerprints == null ? List.of() : List.copyOf(suppressedFingerprints);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BudgetUsageSnapshot(long activeElapsedMs, long promptTokens, long completionTokens,
                                      long cachedTokens, long costMicros, long mediaCostMicros) {
    }
}
