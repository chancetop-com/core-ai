package ai.core.server.evaluation.service;

import ai.core.agent.ExecutionContext;
import ai.core.api.jsonschema.JsonSchema;
import ai.core.llm.domain.Function;
import ai.core.llm.domain.Tool;
import ai.core.llm.domain.ToolType;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.grading.trajectory.TrajectoryMatcher;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.registry.ToolExposure;
import ai.core.tool.registry.ToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.utils.JsonUtil;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;

/**
 * Isolated tool provider for {@code MOCK_TOOLS} evaluation trials. Exposes frozen tool schemas
 * to the model while intercepting every invocation against case mock rules so real tools never run.
 *
 * @author stephen
 */
public class EvalMockToolProvider implements ToolProvider {
    public static final String PROVIDER_ID = "eval-mock-tools";
    public static final String MOCK_CONFIG_VARIABLE = "__eval_mock_tools_config";
    public static final String INVOCATIONS_VARIABLE = "__eval_mock_invocations";

    public static EvalMockToolProvider fromJson(String configJson) {
        var config = JsonUtil.fromJson(RuntimeConfig.class, configJson);
        return new EvalMockToolProvider(config);
    }

    public static String extractConfig(Map<String, Object> variables) {
        if (variables == null) return null;
        var value = variables.get(MOCK_CONFIG_VARIABLE);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    public static ToolRegistry createIsolatedRegistry(String configJson) {
        var registry = ToolRegistryFactory.createEmpty();
        registry.registerProvider(fromJson(configJson));
        return registry;
    }

    @SuppressWarnings("unchecked")
    public static String consumeInvocationStatus(ExecutionContext context, String toolName) {
        if (context == null) return null;
        var raw = context.getCustomVariables().get(INVOCATIONS_VARIABLE);
        if (!(raw instanceof Queue<?> queue)) return null;
        var invocations = (Queue<MockInvocation>) queue;
        for (var iterator = invocations.iterator(); iterator.hasNext(); ) {
            var item = iterator.next();
            if (toolName == null || Objects.equals(item.toolName(), toolName)) {
                iterator.remove();
                return item.status();
            }
        }
        return null;
    }

    private static boolean matchesRule(EvalBodies.MockToolRule rule, String toolName, String arguments) {
        if (rule == null || !Objects.equals(rule.toolName, toolName)) return false;
        var mode = rule.argMatchMode == null ? "SUBSET" : rule.argMatchMode;
        if ("REGEX".equals(mode)) {
            if (rule.argsPattern == null || rule.argsPattern.isBlank()) return false;
            return Pattern.compile(rule.argsPattern).matcher(arguments == null ? "" : arguments).find();
        }
        return TrajectoryMatcher.argsMatch(rule.argsJson, arguments, mode);
    }

    @SuppressWarnings("unchecked")
    private static void recordInvocation(ExecutionContext context, String toolName, String arguments, String status) {
        if (context == null) return;
        var raw = context.getCustomVariables().computeIfAbsent(INVOCATIONS_VARIABLE,
            key -> new ConcurrentLinkedQueue<MockInvocation>());
        if (raw instanceof Queue<?> queue) {
            ((Queue<MockInvocation>) queue).add(new MockInvocation(toolName, arguments, status));
        }
    }

    private final List<EvalBodies.DeclaredTool> declaredTools;
    private final List<EvalBodies.MockToolRule> mockResponses;
    private final boolean strictMock;

    public EvalMockToolProvider(RuntimeConfig config) {
        this.declaredTools = config == null || config.declaredTools == null ? List.of() : List.copyOf(config.declaredTools);
        this.mockResponses = config == null || config.mockResponses == null ? List.of() : List.copyOf(config.mockResponses);
        this.strictMock = config == null || !Boolean.FALSE.equals(config.strictMock);
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public RefreshPolicy refreshPolicy() {
        return RefreshPolicy.ONCE;
    }

    @Override
    public Map<String, ToolCall> provide() {
        var map = new LinkedHashMap<String, ToolCall>();
        for (var tool : declaredTools) {
            if (tool == null || tool.name == null || tool.name.isBlank()) continue;
            map.put(tool.name, new MockEvalToolCall(tool, mockResponses, strictMock));
        }
        return map;
    }

    public static class RuntimeConfig {
        public List<EvalBodies.DeclaredTool> declaredTools;
        public List<EvalBodies.MockToolRule> mockResponses;
        public Boolean strictMock;
    }

    public record MockInvocation(String toolName, String arguments, String status) {
    }

    private static final class MockEvalToolCall extends ToolCall {
        private final String parametersSchemaJson;
        private final List<EvalBodies.MockToolRule> mockResponses;
        private final boolean strictMock;

        private MockEvalToolCall(EvalBodies.DeclaredTool declared, List<EvalBodies.MockToolRule> mockResponses,
                                 boolean strictMock) {
            setName(declared.name);
            setDescription(declared.description == null ? "" : declared.description);
            setExposure(ToolExposure.DIRECT);
            this.parametersSchemaJson = declared.parametersSchemaJson;
            this.mockResponses = mockResponses;
            this.strictMock = strictMock;
        }

        @Override
        public Tool toTool(ExecutionContext context) {
            var tool = new Tool();
            tool.type = ToolType.FUNCTION;
            var func = new Function();
            func.name = getName();
            func.description = getDescription();
            func.parameters = parseSchema(parametersSchemaJson);
            tool.function = func;
            return tool;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return execute(arguments, null);
        }

        @Override
        public ToolCallResult execute(String arguments, ExecutionContext context) {
            recordInvocation(context, getName(), arguments, "MOCKED");
            for (var rule : mockResponses) {
                if (matchesRule(rule, getName(), arguments)) {
                    if (rule.error != null && !rule.error.isBlank()) {
                        return ToolCallResult.failed(rule.error);
                    }
                    return ToolCallResult.completed(rule.response == null ? "" : rule.response);
                }
            }
            if (strictMock) {
                return ToolCallResult.failed("strictMock: no mock rule matched tool '" + getName()
                    + "' with arguments " + (arguments == null ? "{}" : arguments));
            }
            return ToolCallResult.completed("");
        }

        private JsonSchema parseSchema(String schemaJson) {
            if (schemaJson == null || schemaJson.isBlank()) {
                var empty = new JsonSchema();
                empty.type = JsonSchema.PropertyType.OBJECT;
                empty.properties = new LinkedHashMap<>();
                return empty;
            }
            return JsonUtil.fromJson(JsonSchema.class, schemaJson);
        }
    }
}
