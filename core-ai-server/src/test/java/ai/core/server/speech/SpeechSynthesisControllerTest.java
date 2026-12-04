package ai.core.server.speech;

import ai.core.api.server.speech.SynthesizeSpeechRequest;
import ai.core.server.audio.VoiceCloningErrors;
import ai.core.server.gateway.GatewayCallAuditTestSupport;
import ai.core.server.hub.HubCallAuditService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.utils.JsonUtil;
import core.framework.web.Request;
import core.framework.web.WebContext;
import core.framework.web.exception.ConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;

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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SpeechSynthesisControllerTest {
    private final SpeechSynthesisService service = mock(SpeechSynthesisService.class);
    private final HubCallAuditService hubAudit = mock(HubCallAuditService.class);
    private SpeechSynthesisController controller;

    @BeforeEach
    void setUp() {
        var webContext = mock(WebContext.class);
        when(webContext.get(AuthContext.USER_ID_KEY)).thenReturn("u1");
        var audit = GatewayCallAuditTestSupport.service(hubAudit, mock(UserStore.class), webContext);
        when(hubAudit.begin(any(HubCallAuditService.BeginRequest.class))).thenReturn("audit-1");
        controller = new SpeechSynthesisController();
        controller.synthesisService = service;
        controller.gatewayCallAudit = audit;
        controller.webContext = webContext;
    }

    @Test
    void aVoiceProfileRequestPassesTheUserAndReturnsTheProfileHeaders() {
        when(service.synthesize(any(), eq("u1"))).thenReturn(new SpeechSynthesisService.SpeechSynthesis(new byte[]{1, 2, 3}, "audio/mpeg",
                "azure-speech", "Azure Speech", "stephen-cn", "vp_1"));

        var response = controller.synthesize(request("{\"text\":\"hello\",\"voiceProfileId\":\"vp_1\"}"));

        var speech = ArgumentCaptor.forClass(SynthesizeSpeechRequest.class);
        verify(service).synthesize(speech.capture(), eq("u1"));
        assertEquals("vp_1", speech.getValue().voiceProfileId);
        assertEquals("azure-speech", response.header("x-speech-model").orElseThrow());
        assertEquals("Azure Speech", response.header("x-speech-provider").orElseThrow());
        assertEquals("stephen-cn", response.header("x-speech-voice").orElseThrow());
        assertEquals("vp_1", response.header("x-speech-voice-profile-id").orElseThrow());
    }

    @Test
    void aPresetVoiceResponseHasNoProfileHeader() {
        when(service.synthesize(any(), eq("u1"))).thenReturn(new SpeechSynthesisService.SpeechSynthesis(new byte[]{1}, "audio/mpeg",
                "azure-speech", "Azure Speech", "en-US-Ethan:MAI-Voice-2"));

        var response = controller.synthesize(request("{\"text\":\"hello\",\"voice\":\"en-US-Ethan:MAI-Voice-2\"}"));

        assertTrue(response.header("x-speech-voice-profile-id").isEmpty());
        assertEquals("en-US-Ethan:MAI-Voice-2", response.header("x-speech-voice").orElseThrow());
    }

    @Test
    void theAuditNamesTheProfileAndAzureModelButNeverTheAudioOrSpeakerProfile() {
        when(service.synthesize(any(), eq("u1"))).thenReturn(new SpeechSynthesisService.SpeechSynthesis(new byte[]{1, 2, 3}, "audio/mpeg",
                "azure-speech", "Azure Speech", "stephen-cn", "vp_1"));

        controller.synthesize(request("{\"text\":\"hello\",\"voiceProfileId\":\"vp_1\",\"language\":\"zh-CN\"}"));

        var begin = ArgumentCaptor.forClass(HubCallAuditService.BeginRequest.class);
        verify(hubAudit).begin(begin.capture());
        assertEquals("synthesize_speech", begin.getValue().name());
        assertEquals("azure-speech", begin.getValue().target());
        var arguments = JsonUtil.toMap(begin.getValue().argumentsJson());
        assertEquals("vp_1", arguments.get("voiceProfileId"));
        assertEquals("zh-CN", arguments.get("language"));
        assertEquals(5, ((Number) arguments.get("characters")).intValue());
        assertFalse(begin.getValue().argumentsJson().toLowerCase(Locale.ROOT).contains("speaker"));
        verify(hubAudit).finishWithOutputBytes(eq("audit-1"), anyLong(), eq(3), eq(true), isNull(), isNull());
    }

    @Test
    void notReadyAndUpstreamFailuresAreAuditedWithTheirRealStatus() {
        when(service.synthesize(any(), eq("u1"))).thenThrow(new ConflictException("still being created", "VOICE_PROFILE_NOT_READY"))
                .thenThrow(VoiceCloningErrors.upstream("azure down"));

        assertThrows(ConflictException.class, () -> controller.synthesize(request("{\"text\":\"hello\",\"voiceProfileId\":\"vp_1\"}")));
        verify(hubAudit).finishWithOutputBytes(eq("audit-1"), anyLong(), isNull(), eq(false), eq(409), eq("still being created"));
        assertThrows(RuntimeException.class, () -> controller.synthesize(request("{\"text\":\"hello\",\"voiceProfileId\":\"vp_1\"}")));
        verify(hubAudit).finishWithOutputBytes(eq("audit-1"), anyLong(), isNull(), eq(false), eq(502), eq("azure down"));
    }

    @Test
    void synthesisStillOnlyNeedsChatUse() {
        var annotation = SpeechSynthesisController.class.getAnnotation(PermissionsRequired.class);

        assertNotNull(annotation);
        assertEquals(PermissionCodes.CHAT_USE, annotation.value()[0]);
    }

    private Request request(String json) {
        var request = mock(Request.class);
        when(request.body()).thenReturn(Optional.of(json.getBytes(StandardCharsets.UTF_8)));
        when(request.header("x-session-id")).thenReturn(Optional.empty());
        return request;
    }
}
