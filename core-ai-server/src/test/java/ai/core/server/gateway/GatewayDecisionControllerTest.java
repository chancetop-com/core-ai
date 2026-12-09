package ai.core.server.gateway;

import ai.core.agent.ExecutionContext;
import ai.core.decision.CoreAiGatewayDecisionProvider;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionException;
import ai.core.decision.DecisionInputBlock;
import ai.core.decision.DecisionQuestion;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.SystemSettings;
import ai.core.server.domain.User;
import ai.core.server.hub.HubCallAuditService;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.tool.tools.DecideTool;
import ai.core.utils.JsonUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import core.framework.internal.web.response.ResponseImpl;
import core.framework.web.Request;
import core.framework.web.Response;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.TooManyRequestsException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class GatewayDecisionControllerTest {
    @Test
    void parsesTheSystemOneBodyShape() {
        var controller = new GatewayDecisionController();

        var request = controller.decisionRequest("""
                {"model":"decision-1",
                 "state":{"message":"down"},
                 "questions":{
                   "team":{"type":"choice","instructions":"Which team?","criteria":{"billing":"Billing","engineering":"Engineering"}},
                   "urgent":{"type":"noul","instructions":"Is it urgent?"},
                   "severity":{"type":"score","instructions":"How severe?","criteria":["Low","Medium","Critical"]}}}""".getBytes(StandardCharsets.UTF_8));

        assertThat(request.model()).isEqualTo("decision-1");
        assertThat(request.state()).contains("\"message\":\"down\"");
        assertThat(request.questions()).extracting(DecisionQuestion::name).containsExactly("team", "urgent", "severity");
        assertThat(request.questions().getFirst().criteria()).containsEntry("engineering", "Engineering");
        assertThat(request.questions().get(1).criteria()).isNull();
        assertThat(request.questions().get(2).levels()).containsExactly("Low", "Medium", "Critical");
    }

    @Test
    void rejectsAnEmptyQuestionMap() {
        var controller = new GatewayDecisionController();

        assertThatThrownBy(() -> controller.decisionRequest("""
                {"state":"x","questions":{}}""".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("questions are required");
    }

    @Test
    void dispatchesThroughTheGatewayAndNormalizesAnswers() {
        var provider = mock(GatewayDecisionProvider.class);
        when(provider.decide(any())).thenReturn(new DecisionResponse(
                Map.of("q", new DecisionAnswer("q", DecisionType.NOUL, 0.25, null, null, null, null, null)),
                "microsoft-decision-1", null));
        var controller = new GatewayDecisionController();
        controller.gatewayDecisionProvider = provider;

        var response = controller.decide("""
                {"state":"x","questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8));

        var captor = ArgumentCaptor.forClass(DecisionRequest.class);
        verify(provider).decide(captor.capture());
        assertThat(captor.getValue().questions()).hasSize(1);
        assertThat(response.answers().get("q").probability()).isEqualTo(0.25);
    }

    @Test
    void auditsDecisionRequestsWithTheRequestedModel() {
        var provider = mock(GatewayDecisionProvider.class);
        var audit = mock(GatewayCallAuditService.class);
        when(provider.decide(any())).thenReturn(new DecisionResponse(
                Map.of("q", new DecisionAnswer("q", DecisionType.NOUL, 0.25, null, null, null, null, null)),
                "microsoft-decision-1", null));
        when(audit.begin(any(), any(), any(), any(), any(), any())).thenReturn("audit-1");
        var request = mock(Request.class);
        when(request.body()).thenReturn(Optional.of("""
                {"model":"decision-1","state":"x","questions":{"q":{"type":"noul","instructions":"?"}}}
                """.getBytes(StandardCharsets.UTF_8)));
        var controller = new GatewayDecisionController();
        controller.gatewayDecisionProvider = provider;
        controller.gatewayCallAudit = audit;

        controller.decide(request);

        verify(audit).begin(eq(HubCallAuditService.KIND_DECISION), eq("decide"), eq("decision"),
                eq("decision-1"), any(), isNull());
        var result = ArgumentCaptor.forClass(GatewayCallAuditService.Result.class);
        verify(audit).finish(eq("audit-1"), any(), result.capture());
        assertThat(result.getValue().success()).isTrue();
    }

    @Test
    void mapsUpstreamRateLimitAndClientErrors() {
        var provider = mock(GatewayDecisionProvider.class);
        doThrow(new DecisionException(429, "rate_limited", "slow down")).when(provider).decide(any());
        var controller = new GatewayDecisionController();
        controller.gatewayDecisionProvider = provider;

        assertThatThrownBy(() -> controller.decide("""
                {"state":"x","questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(TooManyRequestsException.class);

        doThrow(new DecisionException(422, "unsupported_request_argument", "bad question")).when(provider).decide(any());
        assertThatThrownBy(() -> controller.decide("""
                {"state":"x","questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("bad question");
    }

    @Test
    void rejectsMalformedJson() {
        var controller = new GatewayDecisionController();

        assertThatThrownBy(() -> controller.decisionRequest("not json".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("invalid JSON body");
    }

    @Test
    void acceptsEveryQuestionTypeByName() {
        var controller = new GatewayDecisionController();
        var request = controller.decisionRequest("""
                {"state":"x","questions":{
                  "a":{"type":"noul","instructions":"?"},
                  "b":{"type":"choice","criteria":{"x":"X","y":"Y"}},
                  "c":{"type":"score","criteria":["low","high"]}}}""".getBytes(StandardCharsets.UTF_8));

        assertThat(request.questions()).extracting(DecisionQuestion::type)
                .containsExactly(DecisionType.NOUL, DecisionType.CHOICE, DecisionType.SCORE);
    }

    @Test
    void normalizesStringSingleObjectAndArrayInputsWhenEnabled() {
        var controller = controllerWithSettings(true, null);

        var fromString = controller.decisionRequest("""
                {"input":"plain text","questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8));
        assertThat(fromString.state()).isNull();
        assertThat(fromString.inputs()).hasSize(1);
        assertThat(fromString.inputs().getFirst()).isInstanceOf(DecisionInputBlock.Text.class);

        var fromObject = controller.decisionRequest("""
                {"input":{"type":"video","uri":"https://cdn.example.com/clip.mp4","mime_type":"video/mp4"},
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8));
        assertThat(fromObject.hasMediaBlocks()).isTrue();
        assertThat(fromObject.inputs()).hasSize(1);

        var fromArray = controller.decisionRequest("""
                {"input":[{"type":"text","text":"ctx"},{"type":"image","uri":"https://cdn.example.com/a.png","mime_type":"image/png"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8));
        assertThat(fromArray.inputs()).hasSize(2);
    }

    @Test
    void enforcesMultimodalGuardErrorCodeMatrix() {
        var disabled = controllerWithSettings(false, null);
        assertBadRequestCode(() -> disabled.decisionRequest("""
                {"input":[{"type":"video","uri":"https://cdn.example.com/a.mp4","mime_type":"video/mp4"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "MULTIMODAL_DISABLED");

        var enabled = controllerWithSettings(true, "cdn.example.com");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"state":"a","input":"b","questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "BAD_REQUEST");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"input":[{"type":"image","data":"AAAA","mime_type":"image/png"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "INLINE_DATA_NOT_SUPPORTED");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"input":[{"type":"video","uri":"http://cdn.example.com/a.mp4","mime_type":"video/mp4"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "INVALID_MEDIA_URI");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"input":[{"type":"video","uri":"gs://bucket/a.mp4","mime_type":"video/mp4"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "UNSUPPORTED_MEDIA_URI");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"input":[{"type":"video","uri":"https://youtube.com/watch?v=123","mime_type":"video/mp4"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "UNSUPPORTED_MEDIA_URI");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"input":[{"type":"video","uri":"https://other.example.com/a.mp4","mime_type":"video/mp4"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "FORBIDDEN_MEDIA_URI");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"input":[{"type":"video","uri":"https://cdn.example.com/a.bin","mime_type":"application/octet-stream"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "UNSUPPORTED_MIME_TYPE");
        assertBadRequestCode(() -> enabled.decisionRequest("""
                {"input":[{"type":"video","uri":"https://cdn.example.com/a.mp4","mime_type":"video/mp4","resolution":"ultra_high"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "INVALID_PROCESSING_OPTION");

        var privateGuard = controllerWithPrivateDns();
        assertBadRequestCode(() -> privateGuard.decisionRequest("""
                {"input":[{"type":"video","uri":"https://169.254.169.254/latest/meta-data/","mime_type":"video/mp4"}],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)), "FORBIDDEN_MEDIA_URI");
    }

    @Test
    void auditsInputOnlyMultimodalRequestWithoutNpeAndAppliesHashedPathDefault() {
        var provider = mock(GatewayDecisionProvider.class);
        when(provider.decide(any())).thenReturn(new DecisionResponse(
                Map.of("q", new DecisionAnswer("q", DecisionType.NOUL, 0.96, null, null, null, 0.99, null)),
                "gemini-decision-1",
                new DecisionUsage(1824, 0, Map.of("text", 64, "image", 1500, "audio", 260))));
        var hubAudit = mock(HubCallAuditService.class);
        when(hubAudit.begin(any())).thenReturn("audit-mm");
        var auditService = realAuditService(hubAudit, false);

        var controller = controllerWithSettings(true, null);
        controller.gatewayDecisionProvider = provider;
        controller.gatewayCallAudit = auditService;

        var httpRequest = mock(Request.class);
        when(httpRequest.body()).thenReturn(Optional.of("""
                {"model":"gemini-decision-1",
                 "input":[
                   {"type":"text","text":"secret user prompt"},
                   {"type":"video","uri":"https://cdn.example.com/secret-case-99/clip.mp4?sig=super_secret","mime_type":"video/mp4"}
                 ],
                 "questions":{"q":{"type":"noul","instructions":"?"}}}""".getBytes(StandardCharsets.UTF_8)));

        var httpResponse = controller.decide(httpRequest);
        assertThat(httpResponse).isNotNull();
        var bodyText = new String(responseBytes(httpResponse), StandardCharsets.UTF_8);
        assertThat(bodyText).contains("\"input_tokens_by_modality\"", "\"text\":64", "\"image\":1500", "\"audio\":260");
        assertThat(bodyText).doesNotContain("\"confidence\"");

        var beginCaptor = ArgumentCaptor.forClass(HubCallAuditService.BeginRequest.class);
        verify(hubAudit).begin(beginCaptor.capture());
        var argsJson = beginCaptor.getValue().argumentsJson();
        assertThat(argsJson).doesNotContain("state_bytes");
        assertThat(argsJson).doesNotContain("secret user prompt");
        assertThat(argsJson).doesNotContain("secret-case-99");
        assertThat(argsJson).doesNotContain("super_secret");
        assertThat(argsJson).contains("\"input_mode\":\"blocks\"", "https://cdn.example.com/#", ".mp4");
        assertThat(argsJson.length()).isLessThanOrEqualTo(512);
    }

    private GatewayDecisionController controllerWithSettings(boolean multimodalEnabled, String allowedHosts) {
        var settings = new SystemSettings();
        settings.decisionMultimodalEnabled = multimodalEnabled;
        settings.decisionMultimodalAllowedUriHosts = allowedHosts;
        var settingsService = mock(SystemSettingsService.class);
        when(settingsService.current()).thenReturn(settings);
        var guard = new GatewayDecisionInputGuard();
        guard.setDnsResolver(host -> new InetAddress[]{publicAddress()});
        guard.systemSettingsService = settingsService;
        var controller = new GatewayDecisionController();
        controller.decisionInputGuard = guard;
        return controller;
    }

    private GatewayDecisionController controllerWithPrivateDns() {
        var settings = new SystemSettings();
        settings.decisionMultimodalEnabled = Boolean.TRUE;
        var settingsService = mock(SystemSettingsService.class);
        when(settingsService.current()).thenReturn(settings);
        var guard = new GatewayDecisionInputGuard();
        guard.setDnsResolver(host -> new InetAddress[]{linkLocalAddress()});
        guard.systemSettingsService = settingsService;
        var controller = new GatewayDecisionController();
        controller.decisionInputGuard = guard;
        return controller;
    }

    private GatewayCallAuditService realAuditService(HubCallAuditService hubAudit, boolean fullMediaPath) {
        var settings = new SystemSettings();
        settings.decisionAuditFullMediaPath = fullMediaPath;
        var settingsService = mock(SystemSettingsService.class);
        when(settingsService.current()).thenReturn(settings);
        var userStore = mock(UserStore.class);
        var user = new User();
        user.userType = "internal";
        when(userStore.get("user-1")).thenReturn(Optional.of(user));
        var webContext = mock(WebContext.class);
        var req = mock(Request.class);
        when(webContext.get(AuthContext.USER_ID_KEY)).thenReturn("user-1");
        when(webContext.request()).thenReturn(req);
        when(req.header(any(String.class))).thenReturn(Optional.empty());
        var service = new GatewayCallAuditService();
        service.auditService = hubAudit;
        service.userStore = userStore;
        service.webContext = webContext;
        service.systemSettingsService = settingsService;
        return service;
    }

    private InetAddress publicAddress() {
        try {
            return InetAddress.getByAddress(new byte[]{93, (byte) 184, (byte) 216, 34});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private InetAddress linkLocalAddress() {
        try {
            return InetAddress.getByAddress(new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void endToEndWireContractMatchesGoogleDecisionsSchema() throws IOException {
        var capturedGoogleBody = new AtomicReference<String>();
        var googleServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        var gatewayServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        try {
            googleServer.createContext("/v1beta/decisions", exchange -> {
                capturedGoogleBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                var payload = """
                        {"answers":{"shows_damage":{"type":"noul","noul":0.94,"confidence":0.95}},
                         "usage":{"total_tokens":1824,"total_input_tokens":1824,"total_output_tokens":0,
                                  "input_tokens_by_modality":[
                                    {"modality":"text","tokens":64},
                                    {"modality":"image","tokens":1500},
                                    {"modality":"audio","tokens":260}]}}""".getBytes(StandardCharsets.UTF_8);
                writeJson(exchange, payload);
            });
            googleServer.start();

            var controller = endToEndController(googleServer.getAddress().getPort());
            gatewayServer.createContext("/decisions", exchange -> {
                var reqBytes = exchange.getRequestBody().readAllBytes();
                var req = mock(Request.class);
                when(req.body()).thenReturn(Optional.of(reqBytes));
                writeJson(exchange, responseBytes(controller.decide(req)));
            });
            gatewayServer.start();

            var gwUrl = "http://" + InetAddress.getLoopbackAddress().getHostName() + ":" + gatewayServer.getAddress().getPort();
            var context = ExecutionContext.builder().build();
            context.setDecisionProvider(new CoreAiGatewayDecisionProvider(gwUrl, "hub-token"));
            var result = DecideTool.builder().build().execute("""
                    {"input":[
                       {"type":"text","text":"Unboxing claim"},
                       {"type":"image","uri":"https://cdn.example.com/p.png","mime_type":"image/png","resolution":"high"},
                       {"type":"audio","uri":"https://cdn.example.com/a.mp3","mime_type":"audio/mp3","processing":{"type":"static","start_offset":"1s","end_offset":"10s"}},
                       {"type":"video","uri":"https://cdn.example.com/v.mp4","mime_type":"video/mp4","resolution":"low","processing":{"type":"static","start_offset":"2s","end_offset":"20s","fps":1}},
                       {"type":"document","uri":"https://cdn.example.com/d.pdf","mime_type":"application/pdf","processing":{"page_options":["page_image"]}}
                     ],
                     "questions":{"shows_damage":{"type":"noul","instructions":"Any damage?"}}}""", context);

            assertThat(result.isCompleted()).as(result.getResult()).isTrue();
            var googleBody = (Map<String, Object>) JsonUtil.fromJson(Map.class, capturedGoogleBody.get());
            assertThat(googleBody.get("model")).isEqualTo("gemini-decision-1");
            assertThat(googleBody).doesNotContainKey("state");
            var blocks = (List<Map<String, Object>>) googleBody.get("input");
            assertThat(blocks).hasSize(5);
            assertThat(blocks).extracting(b -> b.get("type")).containsExactly("text", "image", "audio", "video", "document");

            var toolResult = JsonUtil.toMap(result.getResult());
            var usage = (Map<String, Object>) toolResult.get("usage");
            assertThat(usage.get("input_tokens_by_modality")).isEqualTo(Map.of("text", 64, "image", 1500, "audio", 260));
        } finally {
            gatewayServer.stop(0);
            googleServer.stop(0);
        }
    }

    private GatewayDecisionController endToEndController(int googlePort) {
        var provider = new GatewayProviderConfig();
        provider.id = "p-gemini";
        provider.name = "google-decision";
        provider.type = "gemini";
        provider.baseUrl = "http://" + InetAddress.getLoopbackAddress().getHostName() + ":" + googlePort;
        provider.apiKey = "google-key";
        provider.decisionProtocol = "GEMINI_DECISIONS";
        provider.allowPrivateNetwork = Boolean.TRUE;
        provider.enabled = Boolean.TRUE;
        var model = new GatewayModelConfig();
        model.id = "m-gemini";
        model.modelId = "gemini-decision-1";
        model.providerId = "p-gemini";
        model.upstreamModel = "gemini-decision-1";
        model.endpointTypes = List.of("decision");
        model.enabled = Boolean.TRUE;
        model.priority = 200L;
        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(provider));
        engine.modelStore = GatewayStoreTestSupport.modelStore(List.of(model));
        var controller = controllerWithSettings(true, null);
        controller.gatewayDecisionProvider = new GatewayDecisionProvider(engine, new GatewaySecretProtector("secret"));
        controller.gatewayCallAudit = realAuditService(mock(HubCallAuditService.class), false);
        return controller;
    }

    private void writeJson(HttpExchange exchange, byte[] payload) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    private byte[] responseBytes(Response response) {
        try {
            Object body = ((ResponseImpl) response).body;
            var bytesField = body.getClass().getDeclaredField("bytes");
            bytesField.setAccessible(true);
            return (byte[]) bytesField.get(body);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void assertBadRequestCode(ThrowableAssert.ThrowingCallable action, String expectedCode) {
        assertThatThrownBy(action)
                .isInstanceOf(BadRequestException.class)
                .satisfies(error -> assertThat(((BadRequestException) error).errorCode()).isEqualTo(expectedCode));
    }
}
