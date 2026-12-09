package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionInputBlock;
import ai.core.decision.DecisionInputParser;
import ai.core.decision.DecisionModelHint;
import ai.core.decision.DecisionOptions;
import ai.core.decision.DecisionProvider;
import ai.core.decision.DecisionQuestion;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameters;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;
import core.framework.util.Strings;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sends one state or typed multimodal content blocks plus typed questions to a decision model and returns
 * structured verdicts. The tool never acts on the answers: high-impact actions stay with the agent or the user.
 *
 * @author stephen
 */
public final class DecideTool extends ToolCall {
    public static final String TOOL_NAME = "decide";

    public static final String TOOL_DESC = """
            Ask a decision model for structured verdicts about one shared context. Unlike a chat model it
            produces no text: you send a shared input (either plain/JSON `state` for text-only calls, or a
            JSON array of typed `input` content blocks for text, image, audio, video, or PDF document calls)
            plus typed questions and get probabilities, a chosen option, or a score back.

            Input rules:
            - Prefer `state` for text-only calls.
            - Use `input` (mutually exclusive with `state`) when passing image/audio/video/document blocks
              (public or signed HTTPS URI or Gemini Files API URI; inline base64 data, gs://, and YouTube
              URLs are not supported). Prefer low resolution and fps=1 for video unless fine detail is needed.
            - Media blocks require a model tagged with the needed modalities. Omit `model` to let the gateway
              auto-route to a capable model; explicitly passing a `[text]`-only model with media blocks fails.

            Question types:
            - noul: a yes/no gate. Returns a 0-1 probability (higher means yes).
            - choice: pick one of the labels in criteria (an object of label -> description).
            - score: rate on an ordered scale. criteria is a list of levels from lowest to highest; the score
              may fall between levels.

            Ask several questions in one call when they share the same context. Use the returned probabilities
            and confidence to gate or rank; do not treat the verdict as an explanation, and never let the
            tool trigger a side effect by itself.
            """;

    private static final int MAX_STATE_LENGTH = 64_000;
    private static final long TEXT_TIMEOUT_MS = 60_000L;
    private static final long MULTIMODAL_TIMEOUT_MS = 180_000L;
    private static final int MAX_TRACE_ARGUMENTS_CHARS = 32 * 1024;
    private static final String TRUNCATED_SUFFIX = "...[truncated]";

    public static String buildDescription(List<DecisionModelHint> models) {
        return buildDescription(models, null);
    }

    public static String buildDescription(List<DecisionModelHint> models, String defaultTextModel) {
        var lines = new ArrayList<String>();
        lines.add(TOOL_DESC);
        if (models == null || models.isEmpty()) {
            lines.add("No decision model catalog is available; leave model unset to use the gateway default.");
        } else {
            lines.add("Available decision models (omit model to use the default):");
            for (var model : models) lines.add(modelLine(model));
        }
        if (defaultTextModel != null && !defaultTextModel.isBlank()) {
            lines.add("");
            lines.add("Default text decision model for this session: " + defaultTextModel + ".");
            lines.add("For multimodal input (image/audio/video/document), omit `model` for capability-aware auto-routing, "
                    + "or explicitly choose a model tagged with the required modality — do NOT explicitly pass a [text]-only model.");
        }
        return String.join("\n", lines);
    }

    private static String modelLine(DecisionModelHint model) {
        var line = new StringBuilder("- ").append(model.modelId());
        if (model.displayName() != null && !model.displayName().isBlank()
                && !model.displayName().equals(model.modelId())) {
            line.append(" (").append(model.displayName()).append(')');
        }
        if (model.providerName() != null && !model.providerName().isBlank()) {
            line.append(" — ").append(model.providerName());
        }
        line.append(" [").append(String.join(", ", model.inputModalities())).append(']');
        return line.toString();
    }

    public static Builder builder() {
        return new Builder();
    }

    private DecideTool() {
    }

    @Override
    public ToolCallResult execute(String arguments) {
        return ToolCallResult.failed("decide requires execution context");
    }

    @Override
    public ToolCallResult execute(String arguments, ExecutionContext context) {
        var startTime = System.currentTimeMillis();
        DecisionProvider provider = context.getDecisionProvider();
        if (provider == null) return ToolCallResult.failed("no decision provider configured");
        try {
            var args = parseArguments(arguments);
            var request = buildRequest(args);
            long timeoutMs = request.hasMediaBlocks() ? MULTIMODAL_TIMEOUT_MS : TEXT_TIMEOUT_MS;
            var response = provider.decide(request, DecisionOptions.withTimeout(Duration.ofMillis(timeoutMs)));
            return ToolCallResult.completed(render(response)).withDuration(System.currentTimeMillis() - startTime);
        } catch (IllegalArgumentException e) {
            return ToolCallResult.failed("Invalid decision request: " + e.getMessage())
                    .withDuration(System.currentTimeMillis() - startTime);
        } catch (Exception e) {
            return ToolCallResult.failed("Decision request failed: " + DecisionInputParser.sanitizeErrorMessage(e.getMessage()), e)
                    .withDuration(System.currentTimeMillis() - startTime);
        }
    }

    private DecisionRequest buildRequest(Map<String, Object> args) {
        var state = getStringValue(args, "state");
        var inputJson = getStringValue(args, "input");
        boolean hasState = !Strings.isBlank(state);
        boolean hasInput = !Strings.isBlank(inputJson);
        if (!hasState && !hasInput) {
            throw new IllegalArgumentException("decision state or input is required");
        }
        if (hasState && hasInput) {
            throw new IllegalArgumentException("decision state and input are mutually exclusive; provide only one");
        }
        var questions = questions(getStringValue(args, "questions"));
        var model = getStringValue(args, "model");
        if (hasInput) {
            var blocks = DecisionInputParser.parseJson(inputJson);
            DecisionInputParser.validateNoInlineData(blocks);
            DecisionInputParser.validateBlockLimits(blocks, MAX_STATE_LENGTH);
            for (var block : blocks) {
                if (block.isMedia()) DecisionInputParser.validateUriSchemeAndSource(block.uri());
            }
            return DecisionRequest.ofInputs(model, blocks, questions);
        }
        if (state.length() > MAX_STATE_LENGTH) {
            throw new IllegalArgumentException("state is too long (max " + MAX_STATE_LENGTH + " characters)");
        }
        return new DecisionRequest(model, state, questions);
    }

    @Override
    public long getTimeoutMs() {
        return MULTIMODAL_TIMEOUT_MS;
    }

    @Override
    public long getRequestedTimeoutMs(String arguments) {
        return hasMediaInput(arguments) ? MULTIMODAL_TIMEOUT_MS : TEXT_TIMEOUT_MS;
    }

    @Override
    public String sanitizeTraceArguments(String arguments) {
        if (arguments == null || arguments.isEmpty()) return arguments;
        String sanitized;
        try {
            var args = new LinkedHashMap<>(JsonUtil.toMap(arguments));
            if (args.containsKey("input") && args.get("input") != null) {
                args.put("input", sanitizeInputField(args.get("input")));
            }
            sanitized = JsonUtil.toJson(args);
        } catch (RuntimeException e) {
            sanitized = DecisionInputParser.sanitizeErrorMessage(arguments);
        }
        if (sanitized.length() <= MAX_TRACE_ARGUMENTS_CHARS) return sanitized;
        int limit = Math.max(0, MAX_TRACE_ARGUMENTS_CHARS - TRUNCATED_SUFFIX.length());
        return sanitized.substring(0, limit) + TRUNCATED_SUFFIX;
    }

    private boolean hasMediaInput(String arguments) {
        if (Strings.isBlank(arguments)) return false;
        try {
            var args = parseArguments(arguments);
            var inputJson = getStringValue(args, "input");
            if (Strings.isBlank(inputJson)) return false;
            var blocks = DecisionInputParser.parseJson(inputJson);
            return blocks.stream().anyMatch(DecisionInputBlock::isMedia);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Object sanitizeInputField(Object rawInput) {
        if (rawInput instanceof String text) {
            var trimmed = text.trim();
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                try {
                    var parsed = JsonUtil.fromJson(Object.class, trimmed);
                    return JsonUtil.toJson(sanitizeInputValue(parsed));
                } catch (RuntimeException e) {
                    return DecisionInputParser.sanitizeErrorMessage(text);
                }
            }
            return DecisionInputParser.sanitizeErrorMessage(text);
        }
        return sanitizeInputValue(rawInput);
    }

    private Object sanitizeInputValue(Object value) {
        if (value instanceof List<?> list) {
            var sanitizedList = new ArrayList<Object>(list.size());
            for (var item : list) sanitizedList.add(sanitizeBlockValue(item));
            return sanitizedList;
        }
        if (value instanceof Map<?, ?> map) {
            return sanitizeBlockMap(map);
        }
        return value;
    }

    private Object sanitizeBlockValue(Object item) {
        if (item instanceof Map<?, ?> map) return sanitizeBlockMap(map);
        return item;
    }

    private Map<String, Object> sanitizeBlockMap(Map<?, ?> map) {
        var copy = new LinkedHashMap<String, Object>();
        for (var entry : map.entrySet()) {
            var key = String.valueOf(entry.getKey());
            var val = entry.getValue();
            if ("uri".equals(key) && val instanceof String uri) {
                copy.put(key, DecisionInputParser.redactUriForTrace(uri));
            } else if ("data".equals(key) && val instanceof String data) {
                copy.put(key, "<omitted:" + data.length() + " chars>");
            } else {
                copy.put(key, val);
            }
        }
        return copy;
    }

    private List<DecisionQuestion> questions(String json) {
        if (Strings.isBlank(json)) throw new IllegalArgumentException("questions is required");
        Object parsed;
        try {
            parsed = JsonUtil.fromJson(Object.class, json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("questions must be valid JSON: " + e.getMessage(), e);
        }
        var questions = new ArrayList<DecisionQuestion>();
        if (parsed instanceof List<?> list) {
            for (var item : list) {
                if (!(item instanceof Map<?, ?> map)) throw new IllegalArgumentException("each question must be an object");
                questions.add(question(string(map.get("name")), map));
            }
        } else if (parsed instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> item)) {
                    throw new IllegalArgumentException("question '" + entry.getKey() + "' must be an object");
                }
                questions.add(question(String.valueOf(entry.getKey()), item));
            }
        } else {
            throw new IllegalArgumentException("questions must be a JSON array or object");
        }
        if (questions.isEmpty()) throw new IllegalArgumentException("questions is required");
        return questions;
    }

    private DecisionQuestion question(String name, Map<?, ?> value) {
        if (Strings.isBlank(name)) throw new IllegalArgumentException("question name is required");
        var type = DecisionType.from(string(value.get("type")));
        if (type == null) throw new IllegalArgumentException("unsupported question type for '" + name + "': " + value.get("type"));
        var instructions = string(value.get("instructions"));
        var criteria = value.get("criteria");
        if (type == DecisionType.SCORE) {
            var levels = levels(criteria);
            return new DecisionQuestion(name, type, instructions, null, levels);
        }
        if (type == DecisionType.NOUL && criteria == null) {
            return new DecisionQuestion(name, type, instructions, null, null);
        }
        var options = options(criteria);
        return new DecisionQuestion(name, type, instructions, options, null);
    }

    private List<String> levels(Object value) {
        var parsed = parseEmbeddedJson(value);
        if (!(parsed instanceof List<?> list)) {
            throw new IllegalArgumentException("score criteria must be an ordered JSON array of levels");
        }
        var levels = new ArrayList<String>(list.size());
        for (var level : list) {
            if (level instanceof Map<?, ?> map && map.get("label") != null) {
                levels.add(String.valueOf(map.get("label")));
            } else if (level != null) {
                levels.add(level instanceof String text ? text : JsonUtil.toJson(level));
            }
        }
        if (levels.isEmpty()) throw new IllegalArgumentException("score criteria must contain at least one level");
        return levels;
    }

    private Map<String, String> options(Object value) {
        var parsed = parseEmbeddedJson(value);
        if (!(parsed instanceof Map<?, ?> map) || map.isEmpty()) {
            throw new IllegalArgumentException("noul/choice criteria must be a JSON object of label -> description");
        }
        var options = new LinkedHashMap<String, String>();
        for (var entry : map.entrySet()) {
            var option = String.valueOf(entry.getKey());
            var description = entry.getValue() == null ? null : String.valueOf(entry.getValue());
            options.put(option, description);
        }
        return options;
    }

    private Object parseEmbeddedJson(Object value) {
        if (!(value instanceof String text)) return value;
        var trimmed = text.trim();
        if (!(trimmed.startsWith("{") && trimmed.endsWith("}") || trimmed.startsWith("[") && trimmed.endsWith("]"))) {
            return value;
        }
        try {
            return JsonUtil.fromJson(Object.class, trimmed);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("criteria is not valid JSON: " + e.getMessage(), e);
        }
    }

    private String string(Object value) {
        return value instanceof String text ? text : null;
    }

    private String render(DecisionResponse response) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", response.model());
        var answers = new LinkedHashMap<String, Object>();
        for (var entry : response.answers().entrySet()) answers.put(entry.getKey(), answer(entry.getValue()));
        body.put("answers", answers);
        if (response.usage() != null) {
            var usage = new LinkedHashMap<String, Object>();
            usage.put("input_tokens", response.usage().inputTokens());
            usage.put("output_tokens", response.usage().outputTokens());
            if (!response.usage().inputTokensByModality().isEmpty()) {
                usage.put("input_tokens_by_modality", response.usage().inputTokensByModality());
            }
            body.put("usage", usage);
        }
        return JsonUtil.toJson(body);
    }

    private Map<String, Object> answer(DecisionAnswer answer) {
        var value = new LinkedHashMap<String, Object>();
        if (answer.type() == null) return value;
        value.put("type", answer.type().value());
        if (answer.type() == DecisionType.NOUL) {
            value.put("noul", answer.probability());
        } else if (answer.type() == DecisionType.CHOICE) {
            value.put("choice", answer.choice());
            if (answer.probabilities() != null) value.put("probabilities", answer.probabilities());
            if (answer.confidence() != null) value.put("confidence", answer.confidence());
        } else if (answer.type() == DecisionType.SCORE) {
            value.put("score", answer.score());
            if (answer.legend() != null) value.put("legend", answer.legend());
            if (answer.probabilities() != null) value.put("probabilities", answer.probabilities());
            if (answer.confidence() != null) value.put("confidence", answer.confidence());
        }
        return value;
    }

    public static class Builder extends ToolCall.Builder<Builder, DecideTool> {
        private boolean customDescriptionSet;

        @Override
        public Builder description(String description) {
            customDescriptionSet = true;
            super.description(description);
            return this;
        }

        @Override
        protected Builder self() {
            return this;
        }

        public DecideTool build() {
            this.name(TOOL_NAME);
            if (!customDescriptionSet) super.description(TOOL_DESC);
            this.parameters(ToolCallParameters.of(
                    ToolCallParameters.ParamSpec.of(String.class, "state", "The text or serialized JSON state being judged. Provide either state or input (mutually exclusive)."),
                    ToolCallParameters.ParamSpec.of(String.class, "input", "JSON array of typed content blocks for multimodal inputs (requires a multimodal decision model such as gemini-decision-1). Supported block types: {type:'text', text}, {type:'image'|'audio'|'video'|'document', uri:'https://...', mime_type:'...', processing?:{...}}. resolution is optional on image ('low|medium|high|ultra_high') and video ('low|medium|high'); processing is {type:'static', start_offset?, end_offset?, fps?, content_layers?} for audio/video and {page_options?, content_layers?} for documents. Inline base64 data, gs://, and YouTube URLs are not supported."),
                    ToolCallParameters.ParamSpec.of(String.class, "questions", "JSON array (or object keyed by name) of questions: {name, type: noul|choice|score, instructions, criteria}. noul/choice criteria is an object of label -> description; score criteria is an ordered array of levels from lowest to highest").required(),
                    ToolCallParameters.ParamSpec.of(String.class, "model", "Decision model id (uses capability-aware auto-routing when omitted); do not pass a [text]-only model with media blocks")
            ));
            var tool = new DecideTool();
            build(tool);
            return tool;
        }
    }
}
