package ai.core.mcp.server.apiserver;

import ai.core.api.apidefinition.ApiDefinition;
import ai.core.api.apidefinition.ApiDefinitionType;
import ai.core.internal.http.PatchedHTTPClientBuilder;
import ai.core.tool.CallerHeaderProvider;
import ai.core.tool.OutboundCallerContext;
import ai.core.utils.JsonUtil;
import core.framework.http.ContentType;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.http.HTTPResponse;
import core.framework.json.JSON;
import core.framework.log.ActionLogContext;
import core.framework.util.Strings;

import java.time.Duration;
import java.util.AbstractMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Executes Service API operations over HTTP against the base URLs of the loaded API
 * definitions. One shared {@link HTTPClient} per caller instance (created per tool
 * reload, not per call) with a 5s connect timeout and a request timeout defaulting to
 * 60s, overridable via {@code apitool.request.timeout.seconds}.
 * <p>
 * Transport failures (connection refused, DNS, timeouts, ...) throw — callers decide
 * how to surface them; HTTP 4xx/5xx responses are returned as-is so business rejections
 * keep their real status/body.
 *
 * @author stephen
 */
public class DynamicApiCaller {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    private final Map<String, ApiDefinition.Operation> operationMap;
    private final Map<String, Map<String, ApiDefinitionType>> typeMap;
    private final Map<String, ApiDefinition> apiDefinitionMap;
    private final DynamicApiCallerRequestInterceptor interceptor;
    private final HTTPClient httpClient;

    public DynamicApiCaller(List<ApiDefinition> apiDefinitions) {
        this(apiDefinitions, null);
    }

    public DynamicApiCaller(List<ApiDefinition> apiDefinitions, DynamicApiCallerRequestInterceptor interceptor) {
        this.interceptor = interceptor;
        this.operationMap = apiDefinitions.stream()
                .flatMap(api -> api.services.stream()
                        .flatMap(service -> service.operations.stream()
                                .map(operation -> new ApiMcpToolLoader.OperationContext(api, service, operation))))
                .collect(Collectors.toMap(v -> ApiMcpToolLoader.OperationContext.toFunctionCallName(v.operation(), v.service(), v.api()), ApiMcpToolLoader.OperationContext::operation, (left, right) -> left));
        this.apiDefinitionMap = apiDefinitions.stream()
                .flatMap(api -> api.services.stream()
                        .flatMap(service -> service.operations.stream()
                                .map(operation -> new ApiMcpToolLoader.OperationContext(api, service, operation))))
                .collect(Collectors.toMap(v -> ApiMcpToolLoader.OperationContext.toFunctionCallName(v.operation(), v.service(), v.api()), ApiMcpToolLoader.OperationContext::api, (left, right) -> left));
        // merge function keeps the first entry when duplicate api definitions exist (e.g. multiple service_api records with same app),
        // otherwise Collectors.toMap throws IllegalStateException and fails the whole server startup
        this.typeMap = apiDefinitions.stream().collect(Collectors.toMap(v -> v.app, v -> v.types.stream().collect(Collectors.toMap(t -> t.name, Function.identity())), (left, right) -> left));
        this.httpClient = new PatchedHTTPClientBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .timeout(Duration.ofSeconds(Integer.getInteger("apitool.request.timeout.seconds", 60)))
                .build();
    }

    public String callApi(String name, String args) {
        ActionLogContext.triggerTrace(false);
        return callApiWithRsp(name, args).text();
    }

    public HTTPResponse callApiWithRsp(String name, String args) {
        ActionLogContext.put("mcp-call-api", name);
        ActionLogContext.put("mcp-call-api-args", args);
        var operation = operationMap.get(name);
        if (operation == null) {
            throw new IllegalArgumentException("Operation not found: " + name);
        }
        return call(name, operation, args);
    }

    @SuppressWarnings("unchecked")
    private HTTPResponse call(String name, ApiDefinition.Operation operation, String args) {
        var argsMap = (Map<String, Object>) JsonUtil.fromJsonSafe(Map.class, args);
        ActionLogContext.put("mcp-call-api-args-map", argsMap);
        var apiDefinition = apiDefinitionMap.get(name);
        var baseUrl = apiDefinition.baseUrl.replaceAll("/+$", "");
        var url = baseUrl + operation.path;
        for (var pathParam : operation.pathParams) {
            if (!argsMap.containsKey(pathParam.name)) {
                throw new IllegalArgumentException("Missing path parameter: " + pathParam.name);
            }
            url = url.replace(":" + pathParam.name, (String) argsMap.get(pathParam.name));
        }
        var req = new HTTPRequest(HTTPMethod.valueOf(operation.method), url);
        req.headers.put("Content-Type", ContentType.APPLICATION_JSON.toString());
//        req.headers.put("ref-id", ActionLogContext.id());
        ActionLogContext.put("mcp-call-api-url", url);
        if (operation.requestType != null) {
            var requestType = typeMap.get(apiDefinition.app).get(operation.requestType);
            if (requestType == null) {
                throw new IllegalArgumentException("Request type not found: " + operation.requestType);
            }
            if (req.method == HTTPMethod.GET || req.method == HTTPMethod.DELETE) {
                req.params.putAll(setupParams(apiDefinition, requestType, argsMap));
                req.uri = req.requestURI();
                req.params.clear();   // params are baked into uri; otherwise the client appends them again and duplicates every query parameter
            } else {
                req.body(setupBody(apiDefinition, requestType, argsMap), ContentType.APPLICATION_JSON);
            }
        }
        try {
            ActionLogContext.put("mcp-call-api-req", JSON.toJSON(req));
            if (interceptor != null) {
                req = interceptor.invoke(req);
            }
            injectCallerHeaders(req);
            var rsp = httpClient.execute(req);
            ActionLogContext.put("mcp-call-api-rsp", JSON.toJSON(rsp));
            return rsp;
        } catch (RuntimeException e) {
            // transport failures propagate: the Function tool wrapper turns them into a failed
            // ToolCallResult and hub callers map them to is_error — never fake a 500 text body
            throw new IllegalStateException(Strings.format("Call api[{}, {}] failed: {}", url, JSON.toJSON(req), e.getMessage()), e);
        }
    }

    // Platform-controlled caller identity headers (configured per business account on the manager user);
    // overwrites anything present so agents cannot forge identity headers via tool arguments.
    private void injectCallerHeaders(HTTPRequest req) {
        var caller = OutboundCallerContext.current();
        if (caller == null) return;
        var headers = CallerHeaderProvider.get().headersFor(caller);
        if (!headers.isEmpty()) {
            req.headers.putAll(headers);
        }
    }

    private Map<String, String> setupParams(ApiDefinition apiDefinition, ApiDefinitionType type, Map<String, Object> argsMap) {
        var mapper = new ApiDefinitionTypeMapper(typeMap.get(apiDefinition.app).values().stream().toList());
        Map<String, AbstractMap.SimpleEntry<Object, Class<?>>> typedArgsMap = argsMap
                .entrySet()
                .stream()
                .filter(entry -> entry.getValue() != null)
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> new AbstractMap.SimpleEntry<>(entry.getValue(), entry.getValue().getClass())
                ));
        var paramMap = mapper.buildParamsMap(type, typedArgsMap);
        var params = new HashMap<String, String>();
        for (var entry : paramMap.entrySet()) {
            if (entry.getValue() == null) {
                continue;
            }
            // omit params whose value resolves to null/empty instead of failing the whole call (Collectors.toMap rejects null values)
            var paramValue = QueryParamHelper.toString(entry.getValue().getKey(), entry.getValue().getValue());
            if (paramValue != null) {
                params.put(entry.getKey(), paramValue);
            }
        }
        return params;
    }

    private String setupBody(ApiDefinition apiDefinition, ApiDefinitionType type, Map<String, Object> argsMap) {
        var mapper = new ApiDefinitionTypeMapper(typeMap.get(apiDefinition.app).values().stream().toList());
        return JSON.toJSON(mapper.buildMap(type, argsMap));
    }
}
