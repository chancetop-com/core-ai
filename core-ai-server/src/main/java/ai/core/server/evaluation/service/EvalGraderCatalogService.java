package ai.core.server.evaluation.service;

import ai.core.api.server.evaluation.response.EvalGraderCatalogItemView;
import ai.core.api.server.evaluation.response.EvalGraderCatalogResponse;
import ai.core.api.server.evaluation.response.EvalGraderConfigFieldView;
import ai.core.server.evaluation.domain.EvalEnums;

import java.util.List;

/**
 * Provides the built-in catalog of supported evaluation graders, default templates, and
 * {@code configJson} parameter schemas.
 *
 * @author stephen
 */
public class EvalGraderCatalogService {
    public EvalGraderCatalogResponse catalog() {
        var response = new EvalGraderCatalogResponse();
        response.graders = List.of(
            exact(),
            contains(),
            regex(),
            jsonAssertion(),
            trajectoryMatch(),
            llmRubric(),
            toolCallAccuracy(),
            intentResolution(),
            taskAdherence(),
            groundedness()
        );
        return response;
    }

    private EvalGraderCatalogItemView exact() {
        return item(EvalEnums.GraderKind.EXACT, "DETERMINISTIC",
            "Checks exact equality against reference.output or reference.answers.",
            "BOOLEAN", "{\"normalization\":\"TRIM\"}",
            List.of(field("normalization", "STRING", false, "TRIM",
                "NONE | TRIM | TRIM_LOWERCASE | COLLAPSE_WHITESPACE")));
    }

    private EvalGraderCatalogItemView contains() {
        return item(EvalEnums.GraderKind.CONTAINS, "DETERMINISTIC",
            "Checks substring containment against reference.output or reference.answers.",
            "BOOLEAN", "{\"normalization\":\"TRIM\"}",
            List.of(field("normalization", "STRING", false, "TRIM",
                "NONE | TRIM | TRIM_LOWERCASE | COLLAPSE_WHITESPACE")));
    }

    private EvalGraderCatalogItemView regex() {
        return item(EvalEnums.GraderKind.REGEX, "DETERMINISTIC",
            "Checks output against a validated regular expression.",
            "BOOLEAN", "{\"pattern\":\"\",\"normalization\":\"TRIM\"}",
            List.of(
                field("pattern", "STRING", true, null, "Regular expression pattern (nested quantifiers disallowed)"),
                field("normalization", "STRING", false, "TRIM",
                    "NONE | TRIM | TRIM_LOWERCASE | COLLAPSE_WHITESPACE")));
    }

    private EvalGraderCatalogItemView jsonAssertion() {
        return item(EvalEnums.GraderKind.JSON_ASSERTION, "DETERMINISTIC",
            "Evaluates typed JSON pointer assertions declared in reference.assertions.",
            "BOOLEAN", "{}", List.of());
    }

    private EvalGraderCatalogItemView trajectoryMatch() {
        return item(EvalEnums.GraderKind.TRAJECTORY_MATCH, "TRAJECTORY",
            "Compares executed tool-call trajectory against reference.trajectory.",
            "BOUNDED_SCORE",
            "{\"matchMode\":\"IN_ORDER\",\"defaultArgMatchMode\":\"SUBSET\",\"ignoredTools\":[]}",
            List.of(
                field("matchMode", "STRING", false, "EXACT",
                    "EXACT | IN_ORDER | ANY_ORDER | PRECISION_RECALL"),
                field("defaultArgMatchMode", "STRING", false, "SUBSET",
                    "EXACT | SUBSET | IGNORE"),
                field("ignoredTools", "STRING_LIST", false, "[]",
                    "Tool names removed from actual trajectory prior to matching")));
    }

    private EvalGraderCatalogItemView llmRubric() {
        return item(EvalEnums.GraderKind.LLM_RUBRIC, "MODEL_JUDGE",
            "Scores agent output against a static suite rubric and/or case reference.rubric via DecisionProvider.",
            "BOUNDED_SCORE",
            "{\"modelAlias\":\"default\",\"rubricPrompt\":\"\",\"scale\":\"LIKERT_5\",\"useCaseRubric\":true,\"timeoutSeconds\":30}",
            List.of(
                modelAliasField(),
                field("rubricPrompt", "STRING", false, null, "Static grading rubric instructions"),
                field("scale", "STRING", false, "LIKERT_5", "LIKERT_5 | BINARY"),
                field("useCaseRubric", "BOOLEAN", false, "true", "Whether to include case.reference.rubric"),
                timeoutField()));
    }

    private EvalGraderCatalogItemView toolCallAccuracy() {
        return item(EvalEnums.GraderKind.TOOL_CALL_ACCURACY, "MODEL_JUDGE",
            "Evaluates tool selection relevance, argument extraction, output utilization, and call efficiency.",
            "BOUNDED_SCORE",
            "{\"modelAlias\":\"default\",\"checkOutputUtilization\":true,\"timeoutSeconds\":30}",
            List.of(
                modelAliasField(),
                field("checkOutputUtilization", "BOOLEAN", false, "true",
                    "Whether to grade how accurately tool outputs were incorporated"),
                field("maxRedundantCalls", "INTEGER", false, null,
                    "Optional threshold before penalizing redundant tool calls"),
                timeoutField()));
    }

    private EvalGraderCatalogItemView intentResolution() {
        return item(EvalEnums.GraderKind.INTENT_RESOLUTION, "MODEL_JUDGE",
            "Evaluates whether the agent understood and resolved the user's underlying intent.",
            "BOUNDED_SCORE", "{\"modelAlias\":\"default\",\"timeoutSeconds\":30}",
            List.of(modelAliasField(), timeoutField()));
    }

    private EvalGraderCatalogItemView taskAdherence() {
        return item(EvalEnums.GraderKind.TASK_ADHERENCE, "MODEL_JUDGE",
            "Evaluates adherence to the frozen agent system prompt and workflow constraints.",
            "BOUNDED_SCORE", "{\"modelAlias\":\"default\",\"timeoutSeconds\":30}",
            List.of(modelAliasField(), timeoutField()));
    }

    private EvalGraderCatalogItemView groundedness() {
        return item(EvalEnums.GraderKind.GROUNDEDNESS, "MODEL_JUDGE",
            "Evaluates whether claims in the final output are strictly supported by tool outputs or context documents.",
            "BOUNDED_SCORE",
            "{\"modelAlias\":\"default\",\"groundingSource\":\"AUTO\",\"timeoutSeconds\":30}",
            List.of(
                modelAliasField(),
                field("groundingSource", "STRING", false, "AUTO",
                    "AUTO | TOOL_RESULTS | CONTEXT_DOCS"),
                timeoutField()));
    }

    private EvalGraderConfigFieldView modelAliasField() {
        return field("modelAlias", "STRING", true, null, "Decision gateway model alias used by the judge");
    }

    private EvalGraderConfigFieldView timeoutField() {
        return field("timeoutSeconds", "INTEGER", false, "30", "Judge call timeout in seconds (5-180)");
    }

    private EvalGraderCatalogItemView item(EvalEnums.GraderKind kind, String category, String description,
                                           String defaultMode, String defaultConfigJson,
                                           List<EvalGraderConfigFieldView> fields) {
        var view = new EvalGraderCatalogItemView();
        view.kind = kind.name();
        view.category = category;
        view.description = description;
        view.defaultMode = defaultMode;
        view.defaultConfigJson = defaultConfigJson;
        view.configFields = fields;
        return view;
    }

    private EvalGraderConfigFieldView field(String name, String type, boolean required, String defaultValue, String description) {
        var view = new EvalGraderConfigFieldView();
        view.name = name;
        view.type = type;
        view.required = required;
        view.defaultValue = defaultValue;
        view.description = description;
        return view;
    }
}
