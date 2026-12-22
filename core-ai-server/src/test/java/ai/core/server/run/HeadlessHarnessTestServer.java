package ai.core.server.run;

import ai.core.llm.LLMModelContextRegistry;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviders;
import ai.core.mcp.client.McpClientManagerRegistry;
import ai.core.server.PgSchemaMigrator;
import ai.core.server.ServerApp;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.apiuser.ApiUserKeyService;
import ai.core.server.apiuser.ApiUserService;
import ai.core.server.domain.AgentBudgetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentDoomLoopConfig;
import ai.core.server.domain.AgentOutcomeGuardConfig;
import ai.core.server.domain.AgentQualityReceipt;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.OnGraderError;
import ai.core.server.domain.OutcomeGraderMode;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.server.domain.SkillSourceType;
import ai.core.server.domain.SkillTier;
import ai.core.server.quality.PublishCandidateBuilder;
import ai.core.server.skill.SkillStore;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.user.UserStore;
import ai.core.session.SessionRuntimeLimits;
import ai.core.telemetry.TracerRegistry;
import ai.core.tool.CallerHeaderProvider;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import core.framework.db.Database;
import core.framework.internal.log.LogManager;
import core.framework.internal.module.ModuleContext;
import core.framework.log.LogAppender;
import core.framework.log.message.ActionLogMessage;
import core.framework.log.message.StatMessage;
import core.framework.module.Module;
import core.framework.module.SystemModule;
import io.opentelemetry.api.GlobalOpenTelemetry;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
final class HeadlessHarnessTestServer extends ServerApp implements AutoCloseable {
    static final String SKILL_TEXT = "Read the reference before deciding.";
    static final String RUBRIC = "The returned value must be verified.";
    static final String GUIDE = "Use the number forty-two.";
    static final String PATH = "references/guide.md";
    private static final String SCHEMA = """
        {"type":"object","required":["value"],"properties":{"value":{"type":"integer","minimum":0}}}
        """;

    private final CallerHeaderProvider savedHeaderProvider = CallerHeaderProvider.get();
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Queue<String> logs = new ConcurrentLinkedQueue<>();
    private final SkillDefinition skill = new SkillDefinition();
    private final String id = UUID.randomUUID().toString();
    private String manager;
    private String key;
    private String baseUrl;
    String first;
    String second;

    void open() throws IOException {
        GlobalOpenTelemetry.resetForTest();
        context = new ModuleContext(new LogManager());
        context.initialize();
        var props = context.propertyManager.properties;
        var url = System.getenv("CORE_AI_PG_TEST_URL");
        var user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
        var password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
        props.set("sys.db.url", url);
        props.set("sys.db.user", user);
        props.set("sys.db.password", password);
        props.set("sys.internal.token", UUID.randomUUID().toString());
        props.set("sys.gateway.secret.key", UUID.randomUUID().toString());
        site().session().local();
        initialize();
        context.validate();
        PgSchemaMigrator.migrateMain(url, user, password);
        bean(ToolRegistryService.class).initialize(null);
        var users = bean(ApiUserService.class);
        manager = users.createManager("test-owner", "test").id;
        first = users.createApiUser(manager, "a", "First", null).id;
        second = users.createApiUser(manager, "b", "Second", null).id;
        key = bean(ApiUserKeyService.class).issueManagementKey(manager).key;
        publish();
        startHttp();
    }

    @Override
    protected void load(Module module) {
        super.load(module instanceof SystemModule ? new SystemModule("apidef-e2e.properties") : module);
    }

    @Override
    public void loadProperties(String classpath) {
        if (!"agent.properties".equals(classpath)) super.loadProperties(classpath);
    }

    Integer replacePublishedTimeout(Integer seconds) {
        var store = bean(AgentDefinitionStore.class);
        var current = store.get(id).orElseThrow();
        var old = current.publishedConfig.timeoutSeconds;
        current.publishedConfig.timeoutSeconds = seconds;
        store.replace(current);
        return old;
    }

    void useTransport(LLMProvider provider) {
        var providers = bean(LLMProviders.class);
        providers.addProvider("offline", provider);
        providers.setDefaultProviderId("offline");
    }

    String callPath() {
        return "/api/agents/" + id + "/call";
    }

    String triggerPath() {
        return "/api/runs/agent/" + id + "/trigger";
    }

    String skillName() {
        return skill.qualifiedName;
    }

    String actionLogs() {
        return String.join("\n", logs);
    }

    JsonNode exchange(String path, String request, String delegatedUser, int expected) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(30));
        builder.header("X-Forwarded-Proto", "https");
        if (delegatedUser != null) {
            builder.header("Authorization", "Bearer " + key);
            builder.header("X-Subuser-Id", delegatedUser);
        }
        if (request != null) builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(request));
        var response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        if (expected == 429) assertTrue(response.headers().firstValueAsLong("Retry-After").orElseThrow() > 0);
        return JsonUtil.OBJECT_MAPPER.readTree(response.body());
    }

    @Override
    public void close() {
        httpClient.close();
        try {
            if (manager != null) cleanFixtures();
        } finally {
            context.shutdownHook.run();
            CallerHeaderProvider.set(savedHeaderProvider);
            LLMModelContextRegistry.setExternalContextWindowProvider(null);
            SessionRuntimeLimits.configure(null);
            TracerRegistry.clear();
            McpClientManagerRegistry.clear();
            GlobalOpenTelemetry.resetForTest();
        }
    }

    private void startHttp() throws IOException {
        try (var socket = new ServerSocket(0)) {
            var address = "127.0.0.1:" + socket.getLocalPort();
            http().listenHTTP(address);
            baseUrl = "http://" + address;
        }
        context.logManager.appender = new LogAppender() {
            @Override
            public void append(ActionLogMessage message) {
                logs.add(message.action + " " + message.context + " " + message.errorMessage + " " + message.traceLog);
            }

            @Override
            public void append(StatMessage message) {
            }
        };
        context.httpServer.start(context.httpServerConfig);
    }

    private void publish() {
        var guide = new SkillResource();
        guide.path = PATH;
        guide.content = RUBRIC;
        skill.id = UUID.randomUUID().toString();
        skill.userId = manager;
        skill.namespace = "test";
        skill.name = "check-" + id;
        skill.qualifiedName = "test/" + skill.name;
        skill.sourceType = SkillSourceType.UPLOAD;
        skill.tier = SkillTier.DOMAIN;
        skill.content = SKILL_TEXT;
        skill.resources = List.of(guide);
        skill.createdAt = ZonedDateTime.now();
        skill.updatedAt = skill.createdAt;
        bean(SkillStore.class).insert(skill);

        var definition = definition();
        definition.publishedConfig = bean(PublishCandidateBuilder.class).build(definition).config();
        guide.content = GUIDE;
        bean(SkillStore.class).replace(skill);
        definition.definitionRevision = 2;
        definition.qualityReceipt = new AgentQualityReceipt();
        definition.qualityReceipt.definitionRevision = 1;
        definition.responseSchemaStrict = Boolean.FALSE;
        definition.outcomeGuard.enabled = Boolean.FALSE;
        definition.budgetConfig.maxTokens = 1L;
        definition.skillIds = List.of();
        bean(AgentDefinitionStore.class).insert(definition);
    }

    private AgentDefinition definition() {
        var agent = new AgentDefinition();
        agent.id = id;
        agent.name = "headless-" + id;
        agent.nameKey = agent.name;
        agent.userId = manager;
        agent.type = DefinitionType.AGENT;
        agent.status = AgentStatus.PUBLISHED;
        agent.createdAt = ZonedDateTime.now();
        agent.updatedAt = agent.createdAt;
        agent.definitionRevision = 1;
        agent.systemPrompt = "Return a JSON value.";
        agent.model = "main";
        agent.enableMemory = Boolean.FALSE;
        agent.skillIds = List.of(skill.id);
        agent.responseSchema = SCHEMA;
        agent.responseSchemaStrict = Boolean.TRUE;
        agent.budgetConfig = new AgentBudgetConfig();
        agent.budgetConfig.maxTokens = 50_000L;
        agent.doomLoopConfig = new AgentDoomLoopConfig();
        agent.doomLoopConfig.windowSize = 5;
        agent.doomLoopConfig.threshold = 3;
        agent.decideFailClosed = Boolean.TRUE;
        agent.outcomeGuard = new AgentOutcomeGuardConfig();
        agent.outcomeGuard.enabled = Boolean.TRUE;
        agent.outcomeGuard.rubricRef = skill.qualifiedName + ":" + PATH;
        agent.outcomeGuard.graderMode = OutcomeGraderMode.LLM_ONLY;
        agent.outcomeGuard.llmGraderModel = "judge";
        agent.outcomeGuard.maxIterations = 2;
        agent.outcomeGuard.onGraderError = OnGraderError.FAIL_CLOSED;
        return agent;
    }

    private void cleanFixtures() {
        var db = bean(Database.class);
        db.execute("DELETE FROM app.event_log WHERE subject_id IN (SELECT id FROM app.agent_runs WHERE agent_id = ?)", id);
        db.execute("DELETE FROM app.agent_run_requests WHERE agent_id = ?", id);
        db.execute("DELETE FROM app.agent_runs WHERE agent_id = ?", id);
        db.execute("DELETE FROM app.api_keys WHERE user_id = ?", manager);
        bean(AgentDefinitionStore.class).delete(id);
        if (skill.id != null) bean(SkillStore.class).delete(skill.id);
        var users = bean(UserStore.class);
        if (first != null) users.delete(first);
        if (second != null) users.delete(second);
        users.delete(manager);
    }
}
