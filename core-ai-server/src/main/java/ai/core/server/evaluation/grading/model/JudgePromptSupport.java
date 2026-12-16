package ai.core.server.evaluation.grading.model;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.GradingContext;

import java.util.List;

/**
 * Formats bounded, structured evaluation evidence into state text for judge decision requests.
 *
 * @author stephen
 */
public final class JudgePromptSupport {
    private static final int MAX_SECTION_CHARS = 8000;
    private static final int MAX_ITEM_CHARS = 2000;

    public static void appendSection(StringBuilder sb, String title, String content) {
        if (content == null || content.isBlank()) return;
        sb.append("### ").append(title).append('\n')
            .append(truncate(content, MAX_SECTION_CHARS)).append("\n\n");
    }

    public static void appendInputAndOutput(StringBuilder sb, GradingContext context) {
        var input = context.evalCase() == null ? null : context.evalCase().input;
        var mode = input == null ? null : input.mode;
        boolean multiTurn = EvalEnums.InputMode.SCRIPTED_TURNS.name().equals(mode)
            || EvalEnums.InputMode.SIMULATED_SCENARIO.name().equals(mode);
        if (multiTurn) {
            if (EvalEnums.InputMode.SIMULATED_SCENARIO.name().equals(mode) && input.scenario != null) {
                appendSection(sb, "Conversation Scenario (Plan)", input.scenario.conversationPlan);
            }
            var transcript = formatConversationTranscript(context.trajectory());
            if (transcript != null) {
                appendSection(sb, "Conversation Transcript", transcript);
            } else {
                appendSection(sb, "User Input", fallbackMultiTurnInput(input));
            }
            appendSection(sb, "Agent Final Output", context.actualOutput());
            return;
        }
        var inputText = input == null ? null : input.text;
        appendSection(sb, "User Input", inputText);
        appendSection(sb, "Agent Final Output", context.actualOutput());
    }

    private static String formatConversationTranscript(EvalBodies.EvalTrajectory trajectory) {
        if (trajectory == null || trajectory.steps == null || trajectory.steps.isEmpty()) return null;
        var transcript = new StringBuilder(1024);
        for (var step : trajectory.steps) {
            if (step == null || step.role == null || step.content == null || step.content.isBlank()) continue;
            String label;
            if ("user".equalsIgnoreCase(step.role)) {
                label = "User";
            } else if ("assistant".equalsIgnoreCase(step.role)) {
                label = "Assistant";
            } else {
                continue;
            }
            int turnNumber = (step.turnIndex == null ? 0 : step.turnIndex) + 1;
            if (!transcript.isEmpty()) transcript.append("\n\n");
            transcript.append("[Turn ").append(turnNumber).append(" - ").append(label).append("]\n")
                .append(truncate(step.content, MAX_ITEM_CHARS));
        }
        return transcript.isEmpty() ? null : transcript.toString();
    }

    private static String fallbackMultiTurnInput(EvalBodies.CaseInput input) {
        if (input == null) return null;
        if (input.turns != null && !input.turns.isEmpty() && EvalEnums.InputMode.SCRIPTED_TURNS.name().equals(input.mode)) {
            return String.join("\n", input.turns);
        }
        if (input.scenario != null && EvalEnums.InputMode.SIMULATED_SCENARIO.name().equals(input.mode)) {
            return input.scenario.startingPrompt;
        }
        return input.text;
    }

    public static void appendDeclaredTools(StringBuilder sb, EvalBodies.CandidateSnapshotBody snapshot) {
        if (snapshot == null || snapshot.declaredTools == null || snapshot.declaredTools.isEmpty()) return;
        var toolsText = new StringBuilder(512);
        for (var tool : snapshot.declaredTools) {
            toolsText.append("- ").append(tool.name);
            if (tool.description != null && !tool.description.isBlank()) {
                toolsText.append(": ").append(truncate(tool.description, 300));
            }
            if (tool.parametersSchemaJson != null && !tool.parametersSchemaJson.isBlank()) {
                toolsText.append(" | schema=").append(truncate(tool.parametersSchemaJson, 500));
            }
            toolsText.append('\n');
        }
        appendSection(sb, "Declared Tools", toolsText.toString());
    }

    public static void appendToolCalls(StringBuilder sb, EvalBodies.EvalTrajectory trajectory) {
        if (trajectory == null || trajectory.toolCalls == null || trajectory.toolCalls.isEmpty()) {
            appendSection(sb, "Tool Call Trajectory", "(no tool calls executed)");
            return;
        }
        var callsText = new StringBuilder(1024);
        for (var call : trajectory.toolCalls) {
            callsText.append(call.sequenceIndex).append(". tool=").append(call.toolName)
                .append(" status=").append(call.status == null ? "UNKNOWN" : call.status)
                .append(" args=").append(truncate(call.argsJson, MAX_ITEM_CHARS))
                .append(" result=").append(truncate(call.result, MAX_ITEM_CHARS))
                .append('\n');
        }
        appendSection(sb, "Tool Call Trajectory", callsText.toString());
    }

    public static String collectToolResults(EvalBodies.EvalTrajectory trajectory) {
        if (trajectory == null || trajectory.toolCalls == null || trajectory.toolCalls.isEmpty()) return null;
        var sb = new StringBuilder(1024);
        for (var call : trajectory.toolCalls) {
            if (call.result == null || call.result.isBlank()) continue;
            sb.append("[tool:").append(call.toolName).append("] ")
                .append(truncate(call.result, MAX_ITEM_CHARS)).append('\n');
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    public static String formatDocuments(List<String> docs) {
        if (docs == null || docs.isEmpty()) return null;
        var sb = new StringBuilder(1024);
        for (int i = 0; i < docs.size(); i++) {
            sb.append("[doc ").append(i + 1).append("] ")
                .append(truncate(docs.get(i), MAX_ITEM_CHARS)).append('\n');
        }
        return sb.toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        if (value.length() <= max) return value;
        return value.substring(0, max) + "...(truncated)";
    }

    private JudgePromptSupport() {
    }
}
