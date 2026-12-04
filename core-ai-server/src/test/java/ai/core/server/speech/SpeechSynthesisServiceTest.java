package ai.core.server.speech;

import ai.core.api.server.speech.SynthesizeSpeechRequest;
import ai.core.media.audio.AudioProvider;
import ai.core.media.audio.SpeechSynthesisResult;
import ai.core.media.audio.TtsResult;
import ai.core.media.audio.TtsSpec;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewaySpeechSynthesisProvider;
import ai.core.server.settings.SystemSettingsService;
import ai.core.tool.tools.MediaModelHint;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SpeechSynthesisServiceTest {
    private final GatewayRoutingEngine routing = mock(GatewayRoutingEngine.class);
    private final GatewaySpeechSynthesisProvider gateway = mock(GatewaySpeechSynthesisProvider.class);
    private final SystemSettingsService settings = mock(SystemSettingsService.class);
    private final AudioProvider audio = mock(AudioProvider.class);
    private final SpeechVoiceService voiceService = mock(SpeechVoiceService.class);

    @Test
    void followsTheConfiguredDefaultModel() {
        when(routing.explicitMediaModelHints(ai.core.server.gateway.GatewayEndpointType.AUDIO_SPEECH)).thenReturn(List.of(
                new MediaModelHint("tts-1", "tts-1", "openai"),
                new MediaModelHint("gpt-4o-mini-tts", "gpt-4o-mini-tts", "openai")));
        when(settings.speechSynthesisModel()).thenReturn("gpt-4o-mini-tts");

        var response = service().models();

        assertEquals("gpt-4o-mini-tts", response.defaultModel);
        assertEquals(2, response.models.size());
    }

    @Test
    void azureFallbackUsesTheSystemSpeechCredential() {
        when(settings.speechSynthesisModel()).thenReturn("azure-speech");
        when(settings.azureSpeechKey()).thenReturn("key");
        when(settings.azureSpeechRegion()).thenReturn("eastus");
        when(audio.synthesize(any())).thenReturn(new TtsResult(new byte[]{1, 2}, "audio/mpeg", List.of()));

        var request = new SynthesizeSpeechRequest();
        request.text = "hello";
        var result = service().synthesize(request);

        assertEquals("azure-speech", result.model());
        assertEquals("audio/mpeg", result.contentType());
        assertEquals(2, result.audio().length);
    }

    @Test
    void gatewaySynthesisReturnsModelAndProviderMetadata() {
        when(settings.speechSynthesisModel()).thenReturn("tts-1");
        when(gateway.synthesize(any())).thenReturn(new SpeechSynthesisResult(new byte[]{9}, "audio/mpeg", "alloy"));

        var request = new SynthesizeSpeechRequest();
        request.text = "hello";
        var result = service().synthesize(request);

        assertEquals("tts-1", result.model());
        assertEquals("alloy", result.voice());
        assertEquals(1, result.audio().length);
    }

    @Test
    void oneArgumentOverloadDelegatesToTheUserAwareOneWithoutAUser() {
        azureConfigured();
        when(audio.synthesize(any())).thenReturn(new TtsResult(new byte[]{1}, "audio/mpeg", List.of()));
        var request = new SynthesizeSpeechRequest();
        request.text = "hello";
        request.voice = "en-US-Ethan:MAI-Voice-2";
        request.speed = 1.1;
        request.language = "auto";

        var oneArgument = service().synthesize(request);
        var twoArguments = service().synthesize(request, "u1");

        assertEquals(oneArgument, twoArguments);
        assertEquals("en-US-Ethan:MAI-Voice-2", oneArgument.voice());
        assertNull(oneArgument.voiceProfileId());
        var spec = ArgumentCaptor.forClass(TtsSpec.class);
        verify(audio, times(2)).synthesize(spec.capture());
        assertEquals(new TtsSpec("hello", "en-US-Ethan:MAI-Voice-2", null, null, 1.1, null, null), spec.getAllValues().getFirst());
        assertNull(spec.getAllValues().getLast().voiceProfileRef());
        verifyNoInteractions(voiceService);
    }

    @Test
    void aVoiceProfileWithoutAUserIsRejectedSoTheGatewayCannotBypassOwnership() {
        azureConfigured();
        var request = profileRequest();

        var gatewayStyle = assertThrows(BadRequestException.class, () -> service().synthesize(request));
        var nullUser = assertThrows(BadRequestException.class, () -> service().synthesize(request, null));
        var blankUser = assertThrows(BadRequestException.class, () -> service().synthesize(request, " "));

        assertEquals("VOICE_PROFILE_REQUIRES_USER", gatewayStyle.errorCode());
        assertEquals("VOICE_PROFILE_REQUIRES_USER", nullUser.errorCode());
        assertEquals("VOICE_PROFILE_REQUIRES_USER", blankUser.errorCode());
        verifyNoInteractions(voiceService, audio, gateway);
    }

    @Test
    void voiceAndVoiceProfileIdAreMutuallyExclusive() {
        azureConfigured();
        var request = profileRequest();
        request.voice = "en-US-Ethan:MAI-Voice-2";

        var error = assertThrows(BadRequestException.class, () -> service().synthesize(request, "u1"));

        assertEquals("CONFLICTING_VOICE_PARAMETERS", error.errorCode());
        verifyNoInteractions(voiceService, audio);
    }

    @Test
    void aVoiceProfileRoutesToAzureEvenWhenTheDefaultModelIsAGatewayModel() {
        azureConfigured();
        when(settings.speechSynthesisModel()).thenReturn("tts-1");
        when(voiceService.resolveReadyVoice("vp_1", "u1")).thenReturn(readyProfile());
        when(audio.synthesize(any())).thenReturn(new TtsResult(new byte[]{1, 2}, "audio/mpeg", List.of()));
        var request = profileRequest();
        request.speed = 1.25;
        request.language = "en-US";

        var result = service().synthesize(request, "u1");

        assertEquals("azure-speech", result.model());
        assertEquals("Azure Speech", result.provider());
        assertEquals("stephen-cn", result.voice());
        assertEquals("vp_1", result.voiceProfileId());
        var spec = ArgumentCaptor.forClass(TtsSpec.class);
        verify(audio).synthesize(spec.capture());
        assertEquals(new TtsSpec("hello", "MAI-Voice-2", null, null, 1.25, null, "en-US", "spk-1"), spec.getValue());
        verifyNoInteractions(gateway);
    }

    @Test
    void aVoiceProfileAcceptsAnExplicitAzureModelAndRejectsOthers() {
        azureConfigured();
        when(voiceService.resolveReadyVoice("vp_1", "u1")).thenReturn(readyProfile());
        when(audio.synthesize(any())).thenReturn(new TtsResult(new byte[]{1}, "audio/mpeg", List.of()));
        var explicit = profileRequest();
        explicit.model = " azure-speech ";
        assertEquals("azure-speech", service().synthesize(explicit, "u1").model());

        var other = profileRequest();
        other.model = "tts-1";
        var mismatch = assertThrows(BadRequestException.class, () -> service().synthesize(other, "u1"));

        assertEquals("VOICE_PROFILE_MODEL_MISMATCH", mismatch.errorCode());
    }

    @Test
    void aVoiceProfileOnlySupportsMp3AndNeedsAzureConfigured() {
        var request = profileRequest();
        var notConfigured = assertThrows(BadRequestException.class, () -> service().synthesize(request, "u1"));
        assertEquals("SPEECH_NOT_CONFIGURED", notConfigured.errorCode());

        azureConfigured();
        request.format = "wav";
        var format = assertThrows(BadRequestException.class, () -> service().synthesize(request, "u1"));
        assertEquals("SPEECH_UNSUPPORTED_FORMAT", format.errorCode());
        verifyNoInteractions(voiceService, audio);
    }

    @Test
    void profileResolutionFailuresPropagateWithoutSynthesizing() {
        azureConfigured();
        when(voiceService.resolveReadyVoice(any(), any())).thenThrow(new ConflictException("still being created", "VOICE_PROFILE_NOT_READY"))
                .thenThrow(new BadRequestException("failed", "VOICE_PROFILE_FAILED"))
                .thenThrow(new BadRequestException("moved", "VOICE_PROFILE_REGION_MISMATCH"))
                .thenThrow(new ForbiddenException("nope", "VOICE_PROFILE_FORBIDDEN"))
                .thenThrow(new NotFoundException("gone", "VOICE_PROFILE_NOT_FOUND"));
        var request = profileRequest();

        assertEquals("VOICE_PROFILE_NOT_READY", assertThrows(ConflictException.class, () -> service().synthesize(request, "u1")).errorCode());
        assertEquals("VOICE_PROFILE_FAILED", assertThrows(BadRequestException.class, () -> service().synthesize(request, "u1")).errorCode());
        assertEquals("VOICE_PROFILE_REGION_MISMATCH", assertThrows(BadRequestException.class, () -> service().synthesize(request, "u1")).errorCode());
        assertEquals("VOICE_PROFILE_FORBIDDEN", assertThrows(ForbiddenException.class, () -> service().synthesize(request, "u1")).errorCode());
        assertEquals("VOICE_PROFILE_NOT_FOUND", assertThrows(NotFoundException.class, () -> service().synthesize(request, "u1")).errorCode());
        verifyNoInteractions(audio);
    }

    private void azureConfigured() {
        when(settings.azureSpeechKey()).thenReturn("key");
        when(settings.azureSpeechRegion()).thenReturn("eastus2");
    }

    private SynthesizeSpeechRequest profileRequest() {
        var request = new SynthesizeSpeechRequest();
        request.text = "hello";
        request.voiceProfileId = "vp_1";
        return request;
    }

    private PgSpeechVoiceRow readyProfile() {
        var row = new PgSpeechVoiceRow();
        row.id = "vp_1";
        row.displayName = "stephen-cn";
        row.baseModel = "MAI-Voice-2";
        row.speakerProfileId = "spk-1";
        return row;
    }

    private SpeechSynthesisService service() {
        var service = new SpeechSynthesisService();
        service.routingEngine = routing;
        service.gatewaySpeechSynthesisProvider = gateway;
        service.settingsService = settings;
        service.audioProvider = audio;
        service.voiceService = voiceService;
        return service;
    }
}
