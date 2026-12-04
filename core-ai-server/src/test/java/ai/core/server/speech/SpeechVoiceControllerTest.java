package ai.core.server.speech;

import ai.core.api.server.speech.ListSpeechVoicesResponse;
import ai.core.api.server.speech.SpeechVoiceConsentTextView;
import ai.core.api.server.speech.SpeechVoiceDeleteView;
import ai.core.api.server.speech.SpeechVoiceStatusView;
import ai.core.api.server.speech.SpeechVoiceView;
import ai.core.server.audio.AzureCustomVoiceClient.VoiceAudio;
import ai.core.server.audio.VoiceCloningErrors;
import ai.core.server.gateway.GatewayCallAuditTestSupport;
import ai.core.server.hub.HubCallAuditService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.utils.JsonUtil;
import core.framework.api.http.HTTPStatus;
import core.framework.internal.web.response.BeanBody;
import core.framework.internal.web.response.ResponseImpl;
import core.framework.web.MultipartFile;
import core.framework.web.Request;
import core.framework.web.Response;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SpeechVoiceControllerTest {
    private final SpeechVoiceService service = mock(SpeechVoiceService.class);
    private final HubCallAuditService hubAudit = mock(HubCallAuditService.class);
    private final WebContext webContext = mock(WebContext.class);
    private SpeechVoiceController controller;

    @BeforeEach
    void setUp() {
        var audit = GatewayCallAuditTestSupport.service(hubAudit, mock(UserStore.class), webContext);
        when(webContext.get(AuthContext.USER_ID_KEY)).thenReturn("u1");
        when(hubAudit.begin(any(HubCallAuditService.BeginRequest.class))).thenReturn("audit-1");
        controller = new SpeechVoiceController();
        controller.voiceService = service;
        controller.gatewayCallAudit = audit;
        controller.webContext = webContext;
    }

    @Test
    void createParsesTheConsentAndNumberedSamplesInOrderAndAnswersAccepted() throws IOException {
        var request = multipart(Map.of("displayName", "stephen-cn", "voiceTalentName", "Stephen", "companyName", "ChanceTop",
                        "locale", "zh-CN", "baseModel", "MAI-Voice-2", "description", "demo"),
                Map.of("consent", file("consent.wav", new byte[]{1, 2, 3}), "sample_1", file("b.mp3", new byte[]{5}),
                        "sample_0", file("a.wav", new byte[]{4}), "ignored", file("other.wav", new byte[]{9})));
        when(service.create(eq("u1"), any())).thenReturn(row("vp_1", SpeechVoiceStatus.CREATING_CONSENT));

        var response = controller.create(request);

        assertEquals(HTTPStatus.ACCEPTED, response.status());
        var command = ArgumentCaptor.forClass(SpeechVoiceService.CreateCommand.class);
        verify(service).create(eq("u1"), command.capture());
        assertEquals("stephen-cn", command.getValue().displayName());
        assertEquals("Stephen", command.getValue().voiceTalentName());
        assertEquals("ChanceTop", command.getValue().companyName());
        assertEquals("zh-CN", command.getValue().locale());
        assertEquals("MAI-Voice-2", command.getValue().baseModel());
        assertEquals("demo", command.getValue().description());
        assertArrayEquals(new byte[]{1, 2, 3}, command.getValue().consent().data());
        assertEquals("audio/wav", command.getValue().consent().contentType());
        assertEquals(List.of("a.wav", "b.mp3"), command.getValue().samples().stream().map(VoiceAudio::fileName).toList());
        assertEquals("audio/mpeg", command.getValue().samples().getLast().contentType());
    }

    @Test
    void createAcceptsASingleFieldNamedSample() throws IOException {
        var request = multipart(Map.of("displayName", "x"), Map.of("consent", file("c.mp3", new byte[]{1}), "sample", file("s.wav", new byte[]{2})));
        when(service.create(eq("u1"), any())).thenReturn(row("vp_1", SpeechVoiceStatus.CREATING_VOICE));

        controller.create(request);

        var command = ArgumentCaptor.forClass(SpeechVoiceService.CreateCommand.class);
        verify(service).create(eq("u1"), command.capture());
        assertEquals(1, command.getValue().samples().size());
    }

    @Test
    void createRejectsNonWavMp3ConsentAndSamplesWithoutCallingTheService() throws IOException {
        var badConsent = multipart(Map.of("displayName", "x"), Map.of("consent", file("c.m4a", new byte[]{1}), "sample_0", file("s.wav", new byte[]{2})));
        var badSample = multipart(Map.of("displayName", "x"), Map.of("consent", file("c.wav", new byte[]{1}), "sample_0", file("s.flac", new byte[]{2})));
        var missingConsent = multipart(Map.of("displayName", "x"), Map.of("sample_0", file("s.wav", new byte[]{2})));

        assertEquals("INVALID_VOICE_AUDIO", assertThrows(BadRequestException.class, () -> controller.create(badConsent)).errorCode());
        assertEquals("INVALID_VOICE_AUDIO", assertThrows(BadRequestException.class, () -> controller.create(badSample)).errorCode());
        assertEquals("INVALID_VOICE_AUDIO", assertThrows(BadRequestException.class, () -> controller.create(missingConsent)).errorCode());
        verify(service, never()).create(any(), any());
        verify(hubAudit, never()).begin(any(HubCallAuditService.BeginRequest.class));
    }

    @Test
    void createRejectsAnEmptyUpload() throws IOException {
        var request = multipart(Map.of("displayName", "x"), Map.of("consent", file("c.wav", new byte[0]), "sample_0", file("s.wav", new byte[]{2})));

        assertEquals("INVALID_VOICE_AUDIO", assertThrows(BadRequestException.class, () -> controller.create(request)).errorCode());
    }

    @Test
    void createRejectsMoreThanNineMegabytesInTotal() throws IOException {
        var request = multipart(Map.of("displayName", "x"), Map.of("consent", file("c.wav", new byte[5 * 1024 * 1024]),
                "sample_0", file("s.wav", new byte[5 * 1024 * 1024])));

        var error = assertThrows(BadRequestException.class, () -> controller.create(request));

        assertEquals("AUDIO_TOO_LARGE", error.errorCode());
        assertTrue(error.getMessage().contains("ffmpeg"));
        verify(service, never()).create(any(), any());
    }

    @Test
    void createAuditsTheRequestWithoutAudioBytesOrProviderHandles() throws IOException {
        var request = multipart(Map.of("displayName", "stephen-cn", "locale", "en-US"),
                Map.of("consent", file("c.wav", new byte[]{1, 2}), "sample_0", file("s.wav", new byte[]{3, 4, 5})));
        when(service.create(eq("u1"), any())).thenReturn(row("vp_1", SpeechVoiceStatus.CREATING_VOICE));

        controller.create(request);

        var begin = ArgumentCaptor.forClass(HubCallAuditService.BeginRequest.class);
        verify(hubAudit).begin(begin.capture());
        assertEquals(HubCallAuditService.KIND_MEDIA, begin.getValue().kind());
        assertEquals("create_voice_profile", begin.getValue().name());
        assertEquals("audio", begin.getValue().group());
        assertEquals("azure-speech", begin.getValue().target());
        var arguments = JsonUtil.toMap(begin.getValue().argumentsJson());
        assertEquals("stephen-cn", arguments.get("displayName"));
        assertEquals("MAI-Voice-2", arguments.get("baseModel"));
        assertEquals("en-US", arguments.get("locale"));
        assertEquals(1, ((Number) arguments.get("sampleCount")).intValue());
        assertEquals(5, ((Number) arguments.get("totalBytes")).intValue());
        assertFalse(begin.getValue().argumentsJson().toLowerCase(Locale.ROOT).contains("speaker"));
        verify(hubAudit).finishWithOutputBytes(eq("audit-1"), anyLong(), isNull(), eq(true), isNull(), isNull());
    }

    @Test
    void createRecordsConflictsAndUpstreamErrorsWithTheirRealStatusInTheAudit() throws IOException {
        var request = multipart(Map.of("displayName", "x"), Map.of("consent", file("c.wav", new byte[]{1}), "sample_0", file("s.wav", new byte[]{2})));
        when(service.create(any(), any())).thenThrow(new ConflictException("dup", "VOICE_NAME_DUPLICATE"))
                .thenThrow(VoiceCloningErrors.upstream("azure down"));

        assertThrows(ConflictException.class, () -> controller.create(request));
        verify(hubAudit).finishWithOutputBytes(eq("audit-1"), anyLong(), isNull(), eq(false), eq(409), eq("dup"));
        assertThrows(RuntimeException.class, () -> controller.create(request));
        verify(hubAudit).finishWithOutputBytes(eq("audit-1"), anyLong(), isNull(), eq(false), eq(502), eq("azure down"));
    }

    @Test
    void theResponseBodyCarriesNoProviderHandles() throws IOException {
        var source = row("vp_1", SpeechVoiceStatus.READY);
        source.speakerProfileId = "spk-secret";
        source.azureConsentId = "consent-secret";
        source.azurePersonalVoiceId = "pv-secret";
        source.azureProjectId = "project-secret";
        when(service.get("u1", "vp_1")).thenReturn(source);
        var request = mock(Request.class);
        when(request.pathParam("id")).thenReturn("vp_1");

        var response = controller.get(request);

        var view = (SpeechVoiceView) bean(response);
        assertEquals("vp_1", view.id);
        assertEquals(SpeechVoiceStatusView.READY, view.status);
        assertEquals("eastus2", view.region);
        var json = JsonUtil.toJson(view);
        assertFalse(json.contains("secret"), json);
        assertFalse(json.toLowerCase(Locale.ROOT).contains("speakerprofile"), json);
    }

    @Test
    void pendingProfilesAdvertiseThePollingInterval() throws IOException {
        when(service.get("u1", "vp_1")).thenReturn(row("vp_1", SpeechVoiceStatus.CREATING_VOICE));
        var request = mock(Request.class);
        when(request.pathParam("id")).thenReturn("vp_1");

        var view = (SpeechVoiceView) bean(controller.get(request));

        assertEquals(SpeechVoiceService.RETRY_AFTER_SECONDS, view.retryAfterSeconds);
    }

    @Test
    void listFiltersByStatusAndAllAndReportsTheCatalog() {
        when(service.list("u1", SpeechVoiceStatus.READY, true)).thenReturn(List.of(row("vp_1", SpeechVoiceStatus.READY)));
        when(service.azureConfigured()).thenReturn(Boolean.TRUE);
        when(service.regionSupported()).thenReturn(Boolean.FALSE);
        var request = mock(Request.class);
        when(request.queryParams()).thenReturn(Map.of("status", "ready", "all", "true"));

        var response = (ListSpeechVoicesResponse) bean(controller.list(request));

        assertEquals(1, response.voices.size());
        assertEquals("MAI-Voice-2", response.defaultBaseModel);
        assertEquals(SpeechVoiceService.SUPPORTED_BASE_MODELS, response.supportedBaseModels);
        assertTrue(response.azureConfigured);
        assertFalse(response.voiceCloningSupportedRegion);
    }

    @Test
    void listRejectsAnUnknownStatus() {
        var request = mock(Request.class);
        when(request.queryParams()).thenReturn(Map.of("status", "bogus"));

        assertThrows(BadRequestException.class, () -> controller.list(request));
    }

    @Test
    void deleteAnswersOkWhenDoneAndAcceptedWhenStillDeleting() {
        var done = row("vp_1", SpeechVoiceStatus.DELETED);
        var pending = row("vp_2", SpeechVoiceStatus.DELETING);
        when(service.delete("u1", "vp_1")).thenReturn(done);
        when(service.delete("u1", "vp_2")).thenReturn(pending);

        var finished = controller.delete(pathRequest("vp_1"));
        var running = controller.delete(pathRequest("vp_2"));

        assertEquals(HTTPStatus.OK, finished.status());
        assertEquals(SpeechVoiceStatusView.DELETED, ((SpeechVoiceDeleteView) bean(finished)).status);
        assertEquals(HTTPStatus.ACCEPTED, running.status());
        assertEquals(SpeechVoiceStatusView.DELETING, ((SpeechVoiceDeleteView) bean(running)).status);
        var begin = ArgumentCaptor.forClass(HubCallAuditService.BeginRequest.class);
        verify(hubAudit, times(2)).begin(begin.capture());
        assertEquals("delete_voice_profile", begin.getAllValues().getFirst().name());
        assertEquals("{\"voiceProfileId\":\"vp_1\"}", begin.getAllValues().getFirst().argumentsJson());
    }

    @Test
    void consentTemplateDelegatesTheQueryToTheService() {
        var view = new SpeechVoiceConsentTextView();
        view.locale = "en-US";
        when(service.consentText("en-US", "Jane", "Acme")).thenReturn(view);
        var request = mock(Request.class);
        when(request.queryParams()).thenReturn(Map.of("locale", "en-US", "talentName", "Jane", "companyName", "Acme"));

        assertEquals("en-US", ((SpeechVoiceConsentTextView) bean(controller.consentText(request))).locale);
    }

    @Test
    void everyRouteMethodDeclaresItsPermissionAndManagementNeedsTheVoiceManageCode() throws NoSuchMethodException {
        assertPermission("consentText", PermissionCodes.SPEECH_VOICE_MANAGE);
        assertPermission("create", PermissionCodes.SPEECH_VOICE_MANAGE);
        assertPermission("delete", PermissionCodes.SPEECH_VOICE_MANAGE);
        assertPermission("list", PermissionCodes.CHAT_USE);
        assertPermission("get", PermissionCodes.CHAT_USE);
        assertTrue(PermissionCodes.ALL.contains(PermissionCodes.SPEECH_VOICE_MANAGE));
        assertEquals("speech.voice.manage", PermissionCodes.SPEECH_VOICE_MANAGE);
        for (Method method : SpeechVoiceController.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers())) {
                assertNotNull(method.getAnnotation(PermissionsRequired.class), method.getName());
            }
        }
    }

    private void assertPermission(String method, String expected) throws NoSuchMethodException {
        var annotation = SpeechVoiceController.class.getMethod(method, Request.class).getAnnotation(PermissionsRequired.class);
        assertNotNull(annotation, method);
        assertEquals(List.of(expected), List.of(annotation.value()));
    }

    private Request pathRequest(String id) {
        var request = mock(Request.class);
        when(request.pathParam("id")).thenReturn(id);
        when(request.header("x-session-id")).thenReturn(Optional.empty());
        return request;
    }

    private Request multipart(Map<String, String> fields, Map<String, MultipartFile> files) {
        var request = mock(Request.class);
        when(request.formParams()).thenReturn(new LinkedHashMap<>(fields));
        when(request.files()).thenReturn(new LinkedHashMap<>(files));
        when(request.header("x-session-id")).thenReturn(Optional.empty());
        return request;
    }

    private MultipartFile file(String name, byte[] data) throws IOException {
        Path path = Files.createTempFile("voice-controller-", ".bin");
        path.toFile().deleteOnExit();
        Files.write(path, data);
        return new MultipartFile(path, name, "application/octet-stream");
    }

    private Object bean(Response response) {
        return ((BeanBody) ((ResponseImpl) response).body).bean;
    }

    private PgSpeechVoiceRow row(String id, SpeechVoiceStatus status) {
        var row = new PgSpeechVoiceRow();
        row.id = id;
        row.ownerUserId = "u1";
        row.displayName = "name";
        row.provider = SpeechVoiceService.PROVIDER;
        row.azureRegion = "eastus2";
        row.baseModel = "MAI-Voice-2";
        row.locale = "zh-CN";
        row.voiceTalentName = "Stephen";
        row.companyName = "ChanceTop";
        row.sampleCount = 1;
        row.status = status;
        row.createdAt = ZonedDateTime.parse("2026-12-04T10:00:00Z");
        row.updatedAt = row.createdAt;
        return row;
    }
}
