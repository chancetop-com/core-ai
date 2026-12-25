package ai.core.agent.guard;

import java.util.ArrayList;
import java.util.List;

/**
 * @author Lim Chen
 */
public final class RunEvidenceCollector {
    private final List<ToolEvidenceRecord> results = new ArrayList<>();
    private String taskInput;

    public void beginRun(String query) {
        synchronized (results) {
            taskInput = query;
            results.clear();
        }
    }

    public void restore(String query, List<ToolEvidenceRecord> records) {
        synchronized (results) {
            taskInput = query;
            results.clear();
            if (records != null && !records.isEmpty()) {
                results.addAll(records);
            }
        }
    }

    public String taskInput() {
        synchronized (results) {
            return taskInput;
        }
    }

    public void recordToolResult(ToolEvidenceRecord result) {
        synchronized (results) {
            results.add(result);
        }
    }

    public List<ToolEvidenceRecord> snapshot() {
        synchronized (results) {
            return List.copyOf(results);
        }
    }
}
