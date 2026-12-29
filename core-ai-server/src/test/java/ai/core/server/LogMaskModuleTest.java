package ai.core.server;

import ai.core.api.server.agent.SandboxConfigView;
import ai.core.api.server.agent.UpdateAgentRequest;
import ai.core.api.server.async.TestAdminKafkaRequest;
import ai.core.api.server.async.UpdateAdminKafkaConfigRequest;
import ai.core.api.server.auth.LoginRequest;
import ai.core.api.server.auth.RegisterRequest;
import ai.core.api.server.auth.ResetUserPasswordRequest;
import ai.core.api.server.channel.ChannelConfigRequest;
import ai.core.api.server.gateway.GatewayProviderRequest;
import ai.core.api.server.ocg.OcgConfigRequest;
import ai.core.api.server.settings.SystemSettingsRequest;
import ai.core.api.server.tool.ImportMcpServersRequest;
import ai.core.api.server.tool.UpdateMcpServerRequest;
import ai.core.api.server.trigger.CreateTriggerRequest;
import ai.core.api.server.user.ChangePasswordRequest;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.server.channel.openclaw.OcgConfigView;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.ToolRegistryEntry;
import ai.core.server.domain.User;
import ai.core.utils.JsonUtil;
import com.sun.net.httpserver.HttpServer;
import core.framework.internal.log.LogManager;
import core.framework.internal.log.filter.BytesLogParam;
import core.framework.internal.log.filter.FieldMapLogParam;
import core.framework.internal.module.ModuleContext;
import core.framework.json.JSON;
import core.framework.log.ActionLogContext;
import core.framework.log.LogAppender;
import core.framework.log.message.ActionLogMessage;
import core.framework.log.message.StatMessage;
import core.framework.module.Module;
import core.framework.util.Strings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Initializes {@link ServerApp}, so it fails when a name or a prefix is missing and also when the server stops loading the
 * module. {@code trace} reads what core-ng itself masks by field name, {@code printed} what reaches the log appender after a
 * warning. Request bodies are built from the API classes, which ties the masked names to the ones clients really send.
 *
 * @author Xander
 */
class LogMaskModuleTest {
    private static final Logger LOGGER = LoggerFactory.getLogger(LogMaskModuleTest.class);
    private static final String CREDENTIAL = "made-up-credential";
    private static final String KEY = Base64.getUrlEncoder().withoutPadding().encodeToString(Strings.bytes("made-up-key-for-tests-32-bytes--"));
    private static final MaskOnlyApp APP = new MaskOnlyApp();

    @BeforeAll
    static void initializeServer() {
        APP.initialize();
    }

    private static String trace(Runnable action) {
        return new LogManager().run("test", null, log -> {
            action.run();
            return log.trace();
        });
    }

    private static String printed(Runnable action) {
        return APP.print(action).traceLog;
    }

    @Test
    void masksProviderKeyOfFailedModelCall() throws IOException {
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(401, -1);
            }
        });
        upstream.start();
        try {
            var url = "http://127.0.0.1:" + upstream.getAddress().getPort();
            var config = new LLMProviderConfig("model", 0.0, null);
            verifyFailedCall("Authorization", new LiteLLMProvider(config, url, CREDENTIAL));
            verifyFailedCall("api-key", new LiteLLMProvider(config, url, CREDENTIAL, "api-key", ""));
        } finally {
            upstream.stop(0);
        }
    }

    private void verifyFailedCall(String header, LiteLLMProvider provider) {
        var request = CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), null, 0.0, "model", "test");
        var trace = trace(() -> assertThrows(RuntimeException.class, () -> provider.completion(request)));
        assertTrue(trace.contains(header + "=******"), trace);
        assertFalse(trace.contains(CREDENTIAL), trace);
    }

    @Test
    void masksEveryCredentialHeaderAsSentOrReceived() {
        var headers = List.of("Authorization", "authorization", "api-key", "API-Key", "apikey", "x-api-key", "X-Api-Key", "X-API-Key", "X-API-KEY", "x-goog-api-key",
            "Ocp-Apim-Subscription-Key", "X-Internal-Token", "x-internal-token", "X-Telegram-Bot-Api-Secret-Token");
        for (var header : headers) {
            var trace = trace(() -> LOGGER.debug("[request] headers={}", new FieldMapLogParam(Map.of(header, CREDENTIAL))));
            assertTrue(trace.contains("headers={" + header + "=******}"), trace);
        }
    }

    @Test
    void masksSecretsInRequestBodies() {
        for (var request : List.of(login(), register(), resetPassword(), changePassword(), provider(), settings(),
            kafka(), kafkaTest(), channel(), trigger(), openClaw(), mcpServer(), mcpImport())) {
            var body = JSON.toJSON(request);
            assertTrue(body.contains(CREDENTIAL), body);
            var trace = trace(() -> LOGGER.debug("[request] body={}", new BytesLogParam(Strings.bytes(body))));
            assertTrue(trace.contains("[request] body={"), trace);
            assertFalse(trace.contains(CREDENTIAL), trace);
        }
    }

    @Test
    void masksSecretsInStoredDocuments() {
        for (var document : List.of(JsonUtil.toJson(user()), JsonUtil.toJson(storedMcpServer()), JsonUtil.toJson(storedOpenClaw()),
            JSON.toJSON(channel()), JSON.toJSON(trigger()))) {
            assertTrue(document.contains(CREDENTIAL), document);
            var trace = printed(() -> LOGGER.debug("execute, sql=UPDATE app.documents SET data = ?::jsonb WHERE id = ?, params={}",
                List.of(document, "document-1")));
            assertTrue(trace.contains("document-1]"), trace);
            assertFalse(trace.contains(CREDENTIAL), trace);
        }
    }

    @Test
    void masksEnvironmentVariablesUnderAnyName() {
        var variables = Map.of("SERVICE_PIN", CREDENTIAL, "SETTINGS", "{\"pin\":\"" + CREDENTIAL + "\"}");
        var request = new UpdateAgentRequest();
        request.sandboxConfig = new SandboxConfigView();
        request.sandboxConfig.envVars = variables;
        request.sandboxConfig.image = "image-1";
        var stored = new AgentSandboxConfig();
        stored.environmentVariables = variables;
        stored.image = "image-1";
        var runtimeRequest = Map.of("command", "image-1", "env", variables);
        var pod = Map.of("env", List.of(Map.of("name", "SETTINGS", "value", variables.get("SETTINGS"))), "image", "image-1");
        for (var document : List.of(JSON.toJSON(request), JsonUtil.toJson(stored), JsonUtil.toJson(runtimeRequest), JsonUtil.toJson(pod))) {
            assertTrue(document.contains(CREDENTIAL), document);
            var trace = printed(() -> LOGGER.debug("[request] body={}", new BytesLogParam(Strings.bytes(document))));
            assertFalse(trace.contains(CREDENTIAL), trace);
            assertTrue(trace.contains("image-1"), trace);
        }
    }

    @Test
    void masksSecretOfDocumentThatWasCutOff() {
        var trace = printed(() -> {
            LOGGER.debug("execute, params=[{\"bot_token\":\"{}...(truncated), document-1]", CREDENTIAL);
            LOGGER.debug("the next line stays");
        });
        assertFalse(trace.contains(CREDENTIAL), trace);
        assertTrue(trace.contains("the next line stays"), trace);
    }

    @Test
    void masksIssuedKeysWhereverTheyAppear() {
        for (var prefix : List.of("coreai_", "cai_", "ctk_", "cmk_", "cst_", "whk_", "cap_")) {
            var message = APP.print(() -> {
                ActionLogContext.put("tool_arguments", "--key " + prefix + KEY);
                LOGGER.debug("selectOne, sql=SELECT id FROM app.users WHERE api_key = ?, params={}", List.of(prefix + KEY));
                LOGGER.debug("[request] body={}", "{\"query\":\"this is my key:\\n" + prefix + KEY + "\"}");
                LOGGER.warn("tool failed, arguments={}", prefix + KEY);
            });
            var printed = message.context + message.errorMessage + message.traceLog;
            assertTrue(printed.contains("params=[" + prefix + "******]"), printed);
            assertFalse(printed.contains(KEY), printed);
        }
    }

    @Test
    void masksBotTokenInTelegramUrl() {
        var trace = printed(() -> LOGGER.debug("[request] method=POST, uri={}", "https://api.telegram.org/bot123456789:" + CREDENTIAL + "/sendMessage"));
        assertTrue(trace.contains("https://api.telegram.org/bot******/sendMessage"), trace);
    }

    @Test
    void leavesOrdinaryTextReadable() {
        var text = "{\"name\":\"provider\",\"config\":{\"url\":\"https://example.com/bot/1\"},\"$coreai_blob_ref\":\"a\",\"has_api_key\":\"true\"}";
        assertTrue(printed(() -> LOGGER.debug("params={}", text)).contains(text));
        assertTrue(printed(() -> LOGGER.debug("[request] body={}", new BytesLogParam(Strings.bytes(text)))).contains(text));
    }

    private LoginRequest login() {
        var request = new LoginRequest();
        request.email = "user@example.com";
        request.password = CREDENTIAL;
        return request;
    }

    private RegisterRequest register() {
        var request = new RegisterRequest();
        request.password = CREDENTIAL;
        return request;
    }

    private ResetUserPasswordRequest resetPassword() {
        var request = new ResetUserPasswordRequest();
        request.password = CREDENTIAL;
        return request;
    }

    private ChangePasswordRequest changePassword() {
        var request = new ChangePasswordRequest();
        request.currentPassword = CREDENTIAL;
        request.newPassword = CREDENTIAL;
        return request;
    }

    private GatewayProviderRequest provider() {
        var request = new GatewayProviderRequest();
        request.apiKey = CREDENTIAL;
        request.googleCredentialsJson = "{\"private_key\":\"" + CREDENTIAL + "\"}";
        return request;
    }

    private SystemSettingsRequest settings() {
        var request = new SystemSettingsRequest();
        request.azureSpeechKey = CREDENTIAL;
        request.azureBlobAccountKey = CREDENTIAL;
        request.githubAppPrivateKey = CREDENTIAL;
        return request;
    }

    private UpdateAdminKafkaConfigRequest kafka() {
        var request = new UpdateAdminKafkaConfigRequest();
        request.saslPassword = CREDENTIAL;
        return request;
    }

    private TestAdminKafkaRequest kafkaTest() {
        var request = new TestAdminKafkaRequest();
        request.saslPassword = CREDENTIAL;
        return request;
    }

    private ChannelConfigRequest channel() {
        var request = new ChannelConfigRequest();
        request.config = Map.of("bot_token", CREDENTIAL, "slack_signing_secret", CREDENTIAL, "secret_token", CREDENTIAL);
        return request;
    }

    private CreateTriggerRequest trigger() {
        var request = new CreateTriggerRequest();
        request.config = Map.of("secret", CREDENTIAL, "slack_signing_secret", CREDENTIAL);
        return request;
    }

    private OcgConfigRequest openClaw() {
        var request = new OcgConfigRequest();
        request.configJson = "{\"telegram\":{\"botToken\":\"" + CREDENTIAL + "\"}}";
        return request;
    }

    private UpdateMcpServerRequest mcpServer() {
        var request = new UpdateMcpServerRequest();
        request.config = mcpConfig();
        request.rawConfig = "{\"env\":{\"SERVICE_PIN\":\"" + CREDENTIAL + "\"}}";
        return request;
    }

    private ImportMcpServersRequest mcpImport() {
        var request = new ImportMcpServersRequest();
        request.config = "{\"mcpServers\":{\"demo\":{\"env\":{\"SERVICE_PIN\":\"" + CREDENTIAL + "\"}}}}";
        return request;
    }

    private Map<String, String> mcpConfig() {
        return Map.of("headers", "{\"Authorization\":\"Bearer " + CREDENTIAL + "\"}", "env", "{\"SERVICE_PIN\":\"" + CREDENTIAL + "\"}");
    }

    private User user() {
        var user = new User();
        user.passwordHash = CREDENTIAL;
        user.apiKey = CREDENTIAL;
        return user;
    }

    private ToolRegistryEntry storedMcpServer() {
        var entry = new ToolRegistryEntry();
        entry.config = mcpConfig();
        entry.rawConfig = "{\"env\":{\"SERVICE_PIN\":\"" + CREDENTIAL + "\"}}";
        return entry;
    }

    private OcgConfigView storedOpenClaw() {
        var config = new OcgConfigView();
        config.callbackSecret = CREDENTIAL;
        config.configJson = "{\"telegram\":{\"botToken\":\"" + CREDENTIAL + "\"}}";
        return config;
    }

    private static final class MaskOnlyApp extends ServerApp implements LogAppender {
        private ActionLogMessage printed;

        MaskOnlyApp() {
            context = new ModuleContext(new LogManager());
            context.logManager.appender = this;
        }

        ActionLogMessage print(Runnable action) {
            context.logManager.run("test", null, log -> {
                action.run();
                LOGGER.warn("a warning makes core-ng print the whole action");
                return null;
            });
            return printed;
        }

        @Override
        public void append(ActionLogMessage message) {
            printed = message;
        }

        @Override
        public void append(StatMessage message) {
        }

        @Override
        protected void load(Module module) {
            if (module instanceof LogMaskModule) super.load(module);
        }

        @Override
        public void loadProperties(String classpath) {
        }
    }
}
