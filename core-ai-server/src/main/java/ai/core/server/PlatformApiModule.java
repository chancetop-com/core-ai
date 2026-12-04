package ai.core.server;

import ai.core.api.server.CapabilitiesWebService;
import ai.core.api.server.speech.ListSpeechVoicesResponse;
import ai.core.api.server.speech.SpeechTranscriptSegmentView;
import ai.core.api.server.speech.SpeechTranscriptionView;
import ai.core.api.server.speech.SpeechVoiceConsentTextView;
import ai.core.api.server.speech.SpeechVoiceDeleteView;
import ai.core.api.server.speech.SpeechVoiceView;
import ai.core.api.server.speech.SpeechWebService;
import ai.core.server.audio.AzureCustomVoiceClient;
import ai.core.server.gateway.GatewayAudioController;
import ai.core.server.speech.PgSpeechVoiceStore;
import ai.core.server.speech.SpeechVoiceController;
import ai.core.server.speech.SpeechVoiceReconciliationJob;
import ai.core.server.speech.SpeechVoiceService;
import ai.core.server.speech.SpeechVoiceStore;
import ai.core.server.speech.SpeechSynthesisController;
import ai.core.server.speech.SpeechSynthesisService;
import ai.core.server.speech.SpeechTranscriptionController;
import ai.core.server.speech.SpeechTranscriptionService;
import ai.core.server.web.CapabilitiesWebServiceImpl;
import ai.core.server.web.SpeechWebServiceImpl;
import core.framework.http.HTTPMethod;
import core.framework.module.Module;

import java.time.Duration;

/**
 * @author stephen
 */
public class PlatformApiModule extends Module {
    @Override
    protected void initialize() {
        configureSpeechToken();
        registerCapabilities();
    }

    private void configureSpeechToken() {
        // the transcription service must be bound before the WebService impl resolves its @Inject fields
        bind(SpeechTranscriptionService.class);
        configureSpeechVoices();
        bind(SpeechSynthesisService.class);
        api().service(SpeechWebService.class, bind(SpeechWebServiceImpl.class));
        // the raw controllers return beans/bytes directly; api() service registration does not cover them
        http().bean(SpeechTranscriptionView.class);
        http().bean(SpeechTranscriptSegmentView.class);
        http().route(HTTPMethod.POST, "/api/speech/transcriptions",
                bind(SpeechTranscriptionController.class)::transcribe);
        http().route(HTTPMethod.POST, "/api/speech/synthesis",
                bind(SpeechSynthesisController.class)::synthesize);
        // OpenAI-compatible audio surface for clients that point their SDK at /api/gateway/v1
        var gatewayAudio = bind(GatewayAudioController.class);
        http().route(HTTPMethod.POST, "/api/gateway/v1/audio/transcriptions", gatewayAudio::transcribe);
        http().route(HTTPMethod.POST, "/api/gateway/v1/audio/speech", gatewayAudio::synthesize);
    }

    private void configureSpeechVoices() {
        // bind() resolves @Inject immediately: store -> Azure client -> service, all before the synthesis service and controllers
        bind(SpeechVoiceStore.class, bind(PgSpeechVoiceStore.class));
        bind(AzureCustomVoiceClient.class);
        var voiceService = bind(SpeechVoiceService.class);
        voiceService.projectId = property("sys.speech.voice.projectId").filter(value -> !value.isBlank())
                .orElse(SpeechVoiceService.DEFAULT_PROJECT_ID);
        voiceService.maxActiveVoices = intProperty("sys.speech.voice.maxActivePerUser", voiceService.maxActiveVoices);
        voiceService.maxCreationsPerHour = intProperty("sys.speech.voice.maxCreationsPerHour", voiceService.maxCreationsPerHour);
        http().bean(SpeechVoiceView.class);
        http().bean(ListSpeechVoicesResponse.class);
        http().bean(SpeechVoiceConsentTextView.class);
        http().bean(SpeechVoiceDeleteView.class);
        var voices = bind(SpeechVoiceController.class);
        // the literal route must precede /:id so consent-template is not read as a voice id
        http().route(HTTPMethod.GET, "/api/speech/voices/consent-template", voices::consentText);
        http().route(HTTPMethod.POST, "/api/speech/voices", voices::create);
        http().route(HTTPMethod.GET, "/api/speech/voices", voices::list);
        http().route(HTTPMethod.GET, "/api/speech/voices/:id", voices::get);
        http().route(HTTPMethod.DELETE, "/api/speech/voices/:id", voices::delete);
        schedule().fixedRate("speech-voice-reconcile", bind(SpeechVoiceReconciliationJob.class), Duration.ofMinutes(5));
    }

    private int intProperty(String key, int defaultValue) {
        var value = property(key).orElse(null);
        if (value == null || value.isBlank()) return defaultValue;
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private void registerCapabilities() {
        var impl = bind(CapabilitiesWebServiceImpl.class);
        impl.authDisabled = "true".equals(property("sys.auth.disabled").orElse("false"));
        var terminalEnabledProperty = Boolean.parseBoolean(property("sys.sandbox.terminal.enabled").orElse("false"));
        var ticketSecretConfigured = !property("sys.sandbox.terminal.ticketSecret").orElse("").isBlank();
        var gatewayUrl = property("sys.sandbox.terminal.gatewayUrl").orElse("");
        // Never expose the secret value itself -- only whether it is configured -- and only
        // report the feature enabled when the ticket-signing secret AND the gateway URL are
        // both present, matching SandboxTerminalService's own gate so capabilities never claims
        // the feature is on when the service would actually reject every request.
        impl.sandboxTerminalEnabled = terminalEnabledProperty && ticketSecretConfigured && !gatewayUrl.isBlank();
        impl.sandboxTerminalGatewayUrl = gatewayUrl;
        impl.datasetReports = Boolean.parseBoolean(property("sys.report.enabled").orElse("false"));
        api().service(CapabilitiesWebService.class, impl);
    }
}
