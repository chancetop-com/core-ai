package ai.core.server.speech;

import ai.core.api.server.speech.SpeechVoiceView;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.audio.AzureCustomVoiceClient;
import ai.core.server.audio.AzureCustomVoiceClient.ConsentRequest;
import ai.core.server.audio.AzureCustomVoiceClient.Operation;
import ai.core.server.audio.AzureCustomVoiceClient.OperationStatus;
import ai.core.server.audio.AzureCustomVoiceClient.PersonalVoiceRequest;
import ai.core.server.audio.AzureCustomVoiceClient.VoiceAudio;
import ai.core.server.audio.VoiceCloningErrors;
import ai.core.server.domain.User;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.user.UserStore;
import core.framework.log.ErrorCode;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import core.framework.web.service.RemoteServiceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SpeechVoiceServiceTest {
    private static final String ENDPOINT = "https://res.cognitiveservices.azure.com";

    private final ZonedDateTime[] now = {ZonedDateTime.parse("2026-12-04T10:00:00Z")};
    private final AtomicInteger sleeps = new AtomicInteger();
    private final AtomicInteger sequence = new AtomicInteger();
    private final AzureCustomVoiceClient azure = mock(AzureCustomVoiceClient.class);
    private final SystemSettingsService settings = mock(SystemSettingsService.class);
    private final PermissionService permissions = mock(PermissionService.class);
    private final UserStore users = mock(UserStore.class);
    private InMemorySpeechVoiceStore store;
    private SpeechVoiceService service;

    @BeforeEach
    void setUp() {
        store = new InMemorySpeechVoiceStore(() -> now[0]);
        when(settings.azureSpeechKey()).thenReturn("key");
        when(settings.azureSpeechRegion()).thenReturn("eastus2");
        when(settings.azureSpeechEndpoint()).thenReturn(ENDPOINT + "/");
        when(users.get("u1")).thenReturn(Optional.of(user("user")));
        when(users.get("u2")).thenReturn(Optional.of(user("user")));
        when(users.get("admin")).thenReturn(Optional.of(user("admin")));
        when(permissions.isApiUser("api-1")).thenReturn(Boolean.TRUE);
        service = new SpeechVoiceService();
        service.store = store;
        service.azure = azure;
        service.settingsService = settings;
        service.permissionService = permissions;
        service.userStore = users;
        service.clock = () -> now[0];
        service.sleeper = duration -> sleeps.incrementAndGet();
        service.idGenerator = () -> String.format("%016d", sequence.incrementAndGet());
        service.consentPollAttempts = 3;
    }

    @Test
    void refusesToCreateWhenAzureIsNotConfiguredForCloning() {
        when(settings.azureSpeechEndpoint()).thenReturn(" ");
        assertEquals("VOICE_CLONING_ENDPOINT_REQUIRED", code(assertThrows(BadRequestException.class, () -> service.create("u1", command("a")))));

        when(settings.azureSpeechEndpoint()).thenReturn(ENDPOINT);
        when(settings.azureSpeechRegion()).thenReturn("centralus");
        var unsupported = assertThrows(BadRequestException.class, () -> service.create("u1", command("a")));
        assertEquals("VOICE_CLONING_REGION_UNSUPPORTED", code(unsupported));
        assertTrue(unsupported.getMessage().contains("eastus2"));

        when(settings.azureSpeechKey()).thenReturn(null);
        assertEquals("SPEECH_NOT_CONFIGURED", code(assertThrows(BadRequestException.class, () -> service.create("u1", command("a")))));
        assertEquals(0, store.size());
        verifyNoInteractions(azure);
    }

    @Test
    void validatesTheCreateRequestBeforeTouchingTheDatabaseOrAzure() {
        assertEquals("BAD_REQUEST", code(assertThrows(BadRequestException.class, () -> service.create("u1", command(" ")))));
        var noSamples = new SpeechVoiceService.CreateCommand("a", "S", "C", "zh-CN", null, null, audio("c.wav", 10), List.of());
        assertEquals("INVALID_VOICE_AUDIO", code(assertThrows(BadRequestException.class, () -> service.create("u1", noSamples))));
        var tooMany = new SpeechVoiceService.CreateCommand("a", "S", "C", "zh-CN", null, null, audio("c.wav", 10),
                List.of(audio("1.wav", 1), audio("2.wav", 1), audio("3.wav", 1), audio("4.wav", 1), audio("5.wav", 1), audio("6.wav", 1)));
        assertEquals("INVALID_VOICE_AUDIO", code(assertThrows(BadRequestException.class, () -> service.create("u1", tooMany))));
        var big = new SpeechVoiceService.CreateCommand("a", "S", "C", "zh-CN", null, null, audio("c.wav", 5 * 1024 * 1024),
                List.of(audio("s.wav", 5 * 1024 * 1024)));
        assertEquals("AUDIO_TOO_LARGE", code(assertThrows(BadRequestException.class, () -> service.create("u1", big))));
        var locale = new SpeechVoiceService.CreateCommand("a", "S", "C", "fr-FR", null, null, audio("c.wav", 10), List.of(audio("s.wav", 10)));
        assertEquals("UNSUPPORTED_LOCALE", code(assertThrows(BadRequestException.class, () -> service.create("u1", locale))));
        var baseModel = new SpeechVoiceService.CreateCommand("a", "S", "C", "zh-CN", "gpt-4", null, audio("c.wav", 10), List.of(audio("s.wav", 10)));
        assertEquals("BAD_REQUEST", code(assertThrows(BadRequestException.class, () -> service.create("u1", baseModel))));
        assertEquals(0, store.size());
        verifyNoInteractions(azure);
    }

    @Test
    void apiKeyUsersCannotCreateOrDelete() {
        assertEquals("VOICE_CLONING_API_USER_FORBIDDEN", code(assertThrows(ForbiddenException.class, () -> service.create("api-1", command("a")))));
        assertEquals("VOICE_CLONING_API_USER_FORBIDDEN", code(assertThrows(ForbiddenException.class, () -> service.delete("api-1", "vp_x"))));
        verifyNoInteractions(azure);
        assertEquals(0, store.size());
    }

    @Test
    void movesThroughConsentThenVoiceThenReady() {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.NOT_STARTED, "spk-1"));

        var created = service.create("u1", command("stephen-cn"));

        assertEquals("vp_0000000000000001", created.id);
        assertEquals(SpeechVoiceStatus.CREATING_VOICE, created.status);
        assertEquals(SpeechVoiceConsentStatus.SUCCEEDED, created.consentStatus);
        assertEquals("vp-0000000000000001", created.azurePersonalVoiceId);
        assertEquals("spk-1", created.speakerProfileId);
        assertEquals(2, sleeps.get());
        var consent = ArgumentCaptor.forClass(ConsentRequest.class);
        verify(azure).createConsent(consent.capture());
        assertEquals("vp-0000000000000001-consent", consent.getValue().consentId());
        assertEquals("core-ai-personal-voice", consent.getValue().projectId());
        assertEquals("zh-CN", consent.getValue().locale());
        var voice = ArgumentCaptor.forClass(PersonalVoiceRequest.class);
        verify(azure).createPersonalVoice(voice.capture());
        assertEquals("vp-0000000000000001", voice.getValue().personalVoiceId());
        assertEquals("vp-0000000000000001-consent", voice.getValue().consentId());
        verify(azure).ensureProject(any(), any());

        when(azure.getPersonalVoice("vp-0000000000000001")).thenReturn(op(OperationStatus.RUNNING, null))
                .thenReturn(op(OperationStatus.SUCCEEDED, "spk-1"));
        now[0] = now[0].plusSeconds(6);
        assertEquals(SpeechVoiceStatus.CREATING_VOICE, service.get("u1", created.id).status);
        now[0] = now[0].plusSeconds(6);
        var ready = service.get("u1", created.id);

        assertEquals(SpeechVoiceStatus.READY, ready.status);
        assertEquals("spk-1", ready.speakerProfileId);
        assertEquals(SpeechVoiceStatus.READY, store.get(created.id).orElseThrow().status);
    }

    @Test
    void anImmediatelySucceededVoiceIsReadyWithoutPolling() {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.SUCCEEDED, "spk-1"));

        var created = service.create("u1", command("fast"));

        assertEquals(SpeechVoiceStatus.READY, created.status);
        verify(azure, never()).getPersonalVoice(anyString());
    }

    @Test
    void aFailedConsentFailsTheProfileKeepsTheReasonAndCleansTheConsent() {
        when(azure.createConsent(any())).thenReturn(new Operation(OperationStatus.RUNNING, null, null, null));
        when(azure.getConsent(anyString())).thenReturn(new Operation(OperationStatus.FAILED, null, "ConsentMismatch", "statement differs"));

        var created = service.create("u1", command("bad-consent"));

        assertEquals(SpeechVoiceStatus.FAILED, created.status);
        assertEquals(SpeechVoiceConsentStatus.FAILED, created.consentStatus);
        assertEquals("ConsentMismatch", created.consentFailureCode);
        assertEquals("CONSENT_VERIFICATION_FAILED", created.failureCode);
        assertTrue(created.failureMessage.contains("consent-text"));
        assertNotNull(created.consentCleanedAt);
        verify(azure, never()).createPersonalVoice(any());
        verify(azure).deleteConsent("vp-0000000000000001-consent");
        assertEquals(1, sleeps.get());
    }

    @Test
    void aConsentThatNeverFinishesFailsTheProfileInsteadOfHangingTheRequest() {
        when(azure.createConsent(any())).thenReturn(new Operation(OperationStatus.RUNNING, null, null, null));
        when(azure.getConsent(anyString())).thenReturn(new Operation(OperationStatus.RUNNING, null, null, null));

        var created = service.create("u1", command("slow"));

        assertEquals(SpeechVoiceStatus.FAILED, created.status);
        assertEquals("CONSENT_VERIFICATION_TIMEOUT", created.failureCode);
        assertEquals(SpeechVoiceConsentStatus.RUNNING, created.consentStatus);
        verify(azure, times(3)).getConsent("vp-0000000000000001-consent");
        verify(azure, never()).createPersonalVoice(any());
    }

    @Test
    void aFailedPersonalVoiceUploadFailsTheProfileAndPropagatesTheUpstreamError() {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenThrow(VoiceCloningErrors.upstream("azure down"));

        var error = assertThrows(RemoteServiceException.class, () -> service.create("u1", command("a")));

        assertEquals(502, error.status.code);
        var row = store.get("vp_0000000000000001").orElseThrow();
        assertEquals(SpeechVoiceStatus.FAILED, row.status);
        assertEquals("AZURE_SPEECH_UPSTREAM_ERROR", row.failureCode);
        assertEquals(SpeechVoiceConsentStatus.SUCCEEDED, row.consentStatus);
    }

    @Test
    void speakerVerificationFailureIsReportedWithItsOwnCode() {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.NOT_STARTED, "spk-1"));
        var created = service.create("u1", command("mismatch"));
        when(azure.getPersonalVoice(anyString())).thenReturn(new Operation(OperationStatus.FAILED, null, "SpeakerVerificationFailed", "differs"));
        now[0] = now[0].plusSeconds(6);

        var failed = service.get("u1", created.id);

        assertEquals(SpeechVoiceStatus.FAILED, failed.status);
        assertEquals("SPEAKER_VERIFICATION_FAILED", failed.failureCode);
        assertTrue(failed.failureMessage.contains("same speaker"));
    }

    @Test
    void theInsertHappensBeforeAnyAzureCallAndARetriedUploadReusesTheSameProfileAndAzureIds() {
        when(azure.createConsent(any())).thenThrow(VoiceCloningErrors.upstream("boom"));

        var error = assertThrows(RemoteServiceException.class, () -> service.create("u1", command("retry-me")));

        assertTrue(error.getMessage().contains("vp_0000000000000001"), error.getMessage());
        assertEquals(502, error.status.code);
        var recorded = store.get("vp_0000000000000001").orElseThrow();
        assertEquals(SpeechVoiceStatus.CREATING_CONSENT, recorded.status);
        assertEquals(SpeechVoiceConsentStatus.NOT_STARTED, recorded.consentStatus);
        assertTrue(recorded.failureMessage.contains("boom"));
        assertNull(recorded.lastRefreshedAt);

        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.NOT_STARTED, "spk-1"));
        var retried = service.create("u1", command("Retry-Me"));

        assertEquals(1, store.size());
        assertEquals("vp_0000000000000001", retried.id);
        assertEquals(SpeechVoiceStatus.CREATING_VOICE, retried.status);
        var consents = ArgumentCaptor.forClass(ConsentRequest.class);
        verify(azure, times(2)).createConsent(consents.capture());
        assertEquals(consents.getAllValues().getFirst().consentId(), consents.getAllValues().getLast().consentId());

        var duplicate = assertThrows(ConflictException.class, () -> service.create("u1", command("retry-me")));
        assertEquals("VOICE_NAME_DUPLICATE", duplicate.errorCode());
        verify(azure, times(2)).createConsent(any());
    }

    @Test
    void aRejectedUploadFailsTheProfileSoTheNameCanBeUsedAgain() {
        when(azure.createConsent(any())).thenThrow(new BadRequestException("too short", "INVALID_VOICE_AUDIO"));

        assertThrows(BadRequestException.class, () -> service.create("u1", command("short-clip")));

        assertEquals(SpeechVoiceStatus.FAILED, store.get("vp_0000000000000001").orElseThrow().status);
        assertEquals("INVALID_VOICE_AUDIO", store.get("vp_0000000000000001").orElseThrow().failureCode);
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.NOT_STARTED, "spk-2"));
        var again = service.create("u1", command("short-clip"));
        assertEquals("vp_0000000000000002", again.id);
        assertEquals(2, store.size());
    }

    @Test
    void activeProfilesWithTheSameNameConflictCaseInsensitivelyButOtherUsersAreIndependent() {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.NOT_STARTED, "spk-1"));
        service.create("u1", command("Stephen"));

        var conflict = assertThrows(ConflictException.class, () -> service.create("u1", command("stephen")));
        assertEquals("VOICE_NAME_DUPLICATE", conflict.errorCode());
        assertEquals("vp_0000000000000003", service.create("u2", command("stephen")).id);
    }

    @Test
    void sixConcurrentCreatesOnlyFiveFitTheActiveQuota() throws Exception {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.NOT_STARTED, "spk-1"));
        service.maxCreationsPerHour = 0;
        var start = new CountDownLatch(1);
        var created = new ConcurrentLinkedQueue<String>();
        var rejected = new ConcurrentLinkedQueue<String>();
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < 6; i++) {
            var name = "voice-" + i;
            threads.add(new Thread(() -> {
                try {
                    start.await();
                    created.add(service.create("u1", command(name)).id);
                } catch (RemoteServiceException e) {
                    rejected.add(e.errorCode());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        threads.forEach(Thread::start);
        start.countDown();
        for (var thread : threads) thread.join(20_000);

        assertEquals(5, created.size());
        assertEquals(List.of("VOICE_QUOTA_EXCEEDED"), List.copyOf(rejected));
        assertEquals(5, store.size());
        assertEquals(429, assertThrows(RemoteServiceException.class, () -> service.create("u1", command("one-more"))).status.code);
    }

    @Test
    void failedAndDeletedProfilesDoNotCountAgainstTheQuota() {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.SUCCEEDED, "spk-1"));
        service.maxCreationsPerHour = 0;
        service.maxActiveVoices = 2;
        var first = service.create("u1", command("one"));
        service.create("u1", command("two"));
        assertEquals("VOICE_QUOTA_EXCEEDED", assertThrows(RemoteServiceException.class, () -> service.create("u1", command("three"))).errorCode());

        service.delete("u1", first.id);

        assertEquals(SpeechVoiceStatus.READY, service.create("u1", command("three")).status);
    }

    @Test
    void creationAttemptsAreRateLimitedPerHour() {
        stubHappyConsent();
        when(azure.createPersonalVoice(any())).thenReturn(op(OperationStatus.SUCCEEDED, "spk-1"));
        service.maxActiveVoices = 0;
        service.maxCreationsPerHour = 2;
        service.create("u1", command("one"));
        service.create("u1", command("two"));

        var limited = assertThrows(RemoteServiceException.class, () -> service.create("u1", command("three")));

        assertEquals("VOICE_CREATION_RATE_LIMITED", limited.errorCode());
        assertEquals(429, limited.status.code);
        now[0] = now[0].plusMinutes(61);
        assertEquals("vp_0000000000000004", service.create("u1", command("three")).id);
    }

    @Test
    void onlyTheOwnerOrAnAdminCanSeeAProfile() {
        var row = seed("vp_own", "u1", SpeechVoiceStatus.READY);

        assertEquals("VOICE_PROFILE_FORBIDDEN", code(assertThrows(ForbiddenException.class, () -> service.get("u2", row.id))));
        assertEquals(row.id, service.get("u1", row.id).id);
        assertEquals(row.id, service.get("admin", row.id).id);
        assertEquals("VOICE_PROFILE_NOT_FOUND", code(assertThrows(NotFoundException.class, () -> service.get("u1", "vp_missing"))));
        assertEquals(List.of(), service.list("u2", null, false));
        assertEquals(1, service.list("u1", null, false).size());
        assertEquals("VOICE_PROFILE_FORBIDDEN", code(assertThrows(ForbiddenException.class, () -> service.list("u1", null, true))));
        assertEquals(1, service.list("admin", null, true).size());
        assertEquals(0, service.list("u1", SpeechVoiceStatus.FAILED, false).size());
    }

    @Test
    void lazyRefreshIsThrottledToOneUpstreamQueryPerFiveSeconds() {
        var row = seed("vp_lazy", "u1", SpeechVoiceStatus.CREATING_VOICE);
        when(azure.getPersonalVoice(anyString())).thenReturn(op(OperationStatus.RUNNING, null));

        service.get("u1", row.id);
        service.get("u1", row.id);
        verify(azure, times(1)).getPersonalVoice("vp-lazy");

        now[0] = now[0].plusSeconds(6);
        service.get("u1", row.id);
        verify(azure, times(2)).getPersonalVoice("vp-lazy");
    }

    @Test
    void readyAndFailedProfilesNeverQueryAzureOnRead() {
        seed("vp_ready", "u1", SpeechVoiceStatus.READY);
        seed("vp_failed", "u1", SpeechVoiceStatus.FAILED);

        service.get("u1", "vp_ready");
        service.get("u1", "vp_failed");

        verifyNoInteractions(azure);
    }

    @Test
    void upstreamErrorsDuringARefreshSurfaceAndLeaveTheLocalStateUntouched() {
        var row = seed("vp_err", "u1", SpeechVoiceStatus.CREATING_VOICE);
        when(azure.getPersonalVoice(anyString())).thenThrow(VoiceCloningErrors.upstream("azure down"));

        assertEquals(502, assertThrows(RemoteServiceException.class, () -> service.get("u1", row.id)).status.code);

        assertEquals(SpeechVoiceStatus.CREATING_VOICE, store.get(row.id).orElseThrow().status);
    }

    @Test
    void resolveReadyVoiceChecksExistenceOwnershipStatusAndResourceDrift() {
        var ready = seed("vp_ready", "u1", SpeechVoiceStatus.READY);
        assertEquals("spk-vp_ready", service.resolveReadyVoice(ready.id, "u1").speakerProfileId);
        assertEquals(ready.id, service.resolveReadyVoice(ready.id, "admin").id);
        assertEquals("VOICE_PROFILE_FORBIDDEN", code(assertThrows(ForbiddenException.class, () -> service.resolveReadyVoice(ready.id, "u2"))));
        assertEquals("VOICE_PROFILE_NOT_FOUND", code(assertThrows(NotFoundException.class, () -> service.resolveReadyVoice("vp_nope", "u1"))));

        var failed = seed("vp_failed", "u1", SpeechVoiceStatus.FAILED);
        store.updateIf(failed.id, row -> true, row -> {
            row.failureCode = "SPEAKER_VERIFICATION_FAILED";
            row.failureMessage = "differs";
        });
        var failure = assertThrows(BadRequestException.class, () -> service.resolveReadyVoice(failed.id, "u1"));
        assertEquals("VOICE_PROFILE_FAILED", code(failure));
        assertTrue(failure.getMessage().contains("SPEAKER_VERIFICATION_FAILED"));

        seed("vp_deleting", "u1", SpeechVoiceStatus.DELETING);
        assertEquals("VOICE_PROFILE_NOT_FOUND", code(assertThrows(NotFoundException.class, () -> service.resolveReadyVoice("vp_deleting", "u1"))));

        when(settings.azureSpeechRegion()).thenReturn("westus2");
        var drift = assertThrows(BadRequestException.class, () -> service.resolveReadyVoice(ready.id, "u1"));
        assertEquals("VOICE_PROFILE_REGION_MISMATCH", code(drift));
        assertTrue(drift.getMessage().contains("eastus2") && drift.getMessage().contains("westus2"), drift.getMessage());

        when(settings.azureSpeechRegion()).thenReturn("eastus2");
        when(settings.azureSpeechEndpoint()).thenReturn("https://other.cognitiveservices.azure.com");
        assertEquals("VOICE_PROFILE_REGION_MISMATCH", code(assertThrows(BadRequestException.class, () -> service.resolveReadyVoice(ready.id, "u1"))));
    }

    @Test
    void resolveReadyVoiceReportsProfilesStillBeingCreatedAsNotReady() {
        seed("vp_c1", "u1", SpeechVoiceStatus.CREATING_CONSENT);
        store.updateIf("vp_c1", row -> true, row -> row.consentStatus = SpeechVoiceConsentStatus.RUNNING);
        seed("vp_c2", "u1", SpeechVoiceStatus.CREATING_VOICE);
        when(azure.getPersonalVoice(anyString())).thenReturn(op(OperationStatus.RUNNING, null));
        when(azure.getConsent(anyString())).thenReturn(new Operation(OperationStatus.RUNNING, null, null, null));

        var consent = assertThrows(ConflictException.class, () -> service.resolveReadyVoice("vp_c1", "u1"));
        var voice = assertThrows(ConflictException.class, () -> service.resolveReadyVoice("vp_c2", "u1"));

        assertEquals("VOICE_PROFILE_NOT_READY", consent.errorCode());
        assertEquals("VOICE_PROFILE_NOT_READY", voice.errorCode());
    }

    @Test
    void resolveReadyVoiceUsesTheFreshStateAfterALazyRefresh() {
        seed("vp_c2", "u1", SpeechVoiceStatus.CREATING_VOICE);
        when(azure.getPersonalVoice(anyString())).thenReturn(op(OperationStatus.SUCCEEDED, "spk-vp_c2"));

        assertEquals(SpeechVoiceStatus.READY, service.resolveReadyVoice("vp_c2", "u1").status);
    }

    @Test
    void deleteCascadesPersonalVoiceThenConsentAndClearsTheProviderHandles() {
        var row = seed("vp_del", "u1", SpeechVoiceStatus.READY);

        var deleted = service.delete("u1", row.id);

        assertEquals(SpeechVoiceStatus.DELETED, deleted.status);
        assertNotNull(deleted.deletedAt);
        assertNull(deleted.speakerProfileId);
        assertNull(deleted.azurePersonalVoiceId);
        InOrder order = inOrder(azure);
        order.verify(azure).deletePersonalVoice("vp-del");
        order.verify(azure).deleteConsent("vp-del-consent");
        order.verifyNoMoreInteractions();
        assertEquals("VOICE_PROFILE_NOT_FOUND", code(assertThrows(NotFoundException.class, () -> service.delete("u1", row.id))));
        assertEquals(0, service.list("u1", null, false).size());
    }

    @Test
    void deleteRejectsOtherUsersButAllowsAnAdmin() {
        seed("vp_a", "u1", SpeechVoiceStatus.READY);
        seed("vp_b", "u1", SpeechVoiceStatus.READY);

        assertEquals("VOICE_PROFILE_FORBIDDEN", code(assertThrows(ForbiddenException.class, () -> service.delete("u2", "vp_a"))));
        verifyNoInteractions(azure);
        assertEquals(SpeechVoiceStatus.DELETED, service.delete("admin", "vp_b").status);
    }

    @Test
    void anUpstreamDeleteFailureKeepsDeletingAndIsRetryable() {
        var row = seed("vp_retry", "u1", SpeechVoiceStatus.READY);
        doThrow(VoiceCloningErrors.upstream("azure down")).when(azure).deleteConsent("vp-retry-consent");

        assertEquals(502, assertThrows(RemoteServiceException.class, () -> service.delete("u1", row.id)).status.code);
        var pending = store.get(row.id).orElseThrow();
        assertEquals(SpeechVoiceStatus.DELETING, pending.status);
        assertNull(pending.deletedAt);
        assertTrue(pending.failureMessage.contains("azure down"));

        doNothing().when(azure).deleteConsent("vp-retry-consent");
        now[0] = now[0].plusSeconds(10);
        assertEquals(SpeechVoiceStatus.DELETED, service.delete("u1", row.id).status);
    }

    @Test
    void aProviderConflictLeavesTheProfileDeletingForTheReconciler() {
        var row = seed("vp_busy", "u1", SpeechVoiceStatus.CREATING_VOICE);
        doThrow(new ConflictException("processing", "AZURE_RESOURCE_CONFLICT")).when(azure).deletePersonalVoice("vp-busy");

        var result = service.delete("u1", row.id);

        assertEquals(SpeechVoiceStatus.DELETING, result.status);
        verify(azure, never()).deleteConsent(anyString());
    }

    @Test
    void concurrentDeletesHaveASingleWinnerThatDoesTheProviderCleanup() throws Exception {
        var row = seed("vp_race", "u1", SpeechVoiceStatus.READY);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return null;
        }).when(azure).deletePersonalVoice("vp-race");
        var winnerResult = new AtomicReference<PgSpeechVoiceRow>();
        var winner = new Thread(() -> winnerResult.set(service.delete("u1", row.id)));
        winner.start();
        assertTrue(entered.await(10, TimeUnit.SECONDS));

        var loser = service.delete("u1", row.id);

        assertEquals(SpeechVoiceStatus.DELETING, loser.status);
        release.countDown();
        winner.join(10_000);
        assertEquals(SpeechVoiceStatus.DELETED, winnerResult.get().status);
        verify(azure, times(1)).deletePersonalVoice("vp-race");
        verify(azure, times(1)).deleteConsent("vp-race-consent");
    }

    @Test
    void deletingAnUnfinishedProfileStillCleansTheDerivedAzureResources() {
        var row = seed("vp_half", "u1", SpeechVoiceStatus.CREATING_CONSENT);
        store.updateIf(row.id, current -> true, current -> current.azurePersonalVoiceId = null);

        assertEquals(SpeechVoiceStatus.DELETED, service.delete("u1", row.id).status);

        verify(azure).deletePersonalVoice("vp-half");
        verify(azure).deleteConsent("vp-half-consent");
    }

    @Test
    void deletingIsRefusedWhenTheAzureResourceChangedSoNothingIsOrphaned() {
        var row = seed("vp_moved", "u1", SpeechVoiceStatus.READY);
        when(settings.azureSpeechRegion()).thenReturn("westus2");

        assertEquals("VOICE_PROFILE_REGION_MISMATCH", code(assertThrows(BadRequestException.class, () -> service.delete("u1", row.id))));

        assertEquals(SpeechVoiceStatus.DELETING, store.get(row.id).orElseThrow().status);
        verifyNoInteractions(azure);
    }

    @Test
    void stalePendingRowsAreResolvedWithoutCreatingAnything() {
        var abandoned = seed("vp_abandon", "u1", SpeechVoiceStatus.CREATING_CONSENT);
        store.updateIf(abandoned.id, row -> true, row -> {
            row.consentStatus = SpeechVoiceConsentStatus.NOT_STARTED;
            row.updatedAt = now[0].minusMinutes(11);
        });
        var lost = seed("vp_lost", "u1", SpeechVoiceStatus.CREATING_CONSENT);
        store.updateIf(lost.id, row -> true, row -> {
            row.consentStatus = SpeechVoiceConsentStatus.RUNNING;
            row.updatedAt = now[0].minusMinutes(5);
        });
        var inflight = seed("vp_inflight", "u1", SpeechVoiceStatus.CREATING_CONSENT);
        store.updateIf(inflight.id, row -> true, row -> row.consentStatus = SpeechVoiceConsentStatus.RUNNING);
        when(azure.getConsent(anyString())).thenReturn(new Operation(OperationStatus.SUCCEEDED, null, null, null));

        assertEquals("UPLOAD_ABANDONED", service.advance(store.get(abandoned.id).orElseThrow()).failureCode);
        assertEquals("VOICE_SAMPLE_UNAVAILABLE", service.advance(store.get(lost.id).orElseThrow()).failureCode);
        assertEquals(SpeechVoiceStatus.CREATING_CONSENT, service.advance(store.get(inflight.id).orElseThrow()).status);
        verify(azure, never()).createPersonalVoice(any());
        verify(azure, never()).createConsent(any());
    }

    @Test
    void aFailedConsentSeenByARefreshFailsTheProfile() {
        var row = seed("vp_cf", "u1", SpeechVoiceStatus.CREATING_CONSENT);
        store.updateIf(row.id, current -> true, current -> current.consentStatus = SpeechVoiceConsentStatus.RUNNING);
        when(azure.getConsent(anyString())).thenReturn(new Operation(OperationStatus.FAILED, null, "Mismatch", null));

        var failed = service.advance(store.get(row.id).orElseThrow());

        assertEquals(SpeechVoiceStatus.FAILED, failed.status);
        assertEquals("Mismatch", failed.consentFailureCode);
        assertEquals(SpeechVoiceConsentStatus.FAILED, failed.consentStatus);
        verify(azure).deleteConsent("vp-cf-consent");
    }

    @Test
    void consentTextUsesTheOfficialStatementAndRejectsUnknownLocales() {
        var zh = service.consentText(null, "张三", "Acme");
        assertEquals("zh-CN", zh.locale);
        assertEquals("我（填入你的姓名）确认我的声音将会被（填入公司名称）使用于创建合成版本语音。", zh.template);
        assertEquals("我，张三，确认我的声音将会被 Acme 使用于创建合成版本语音。", zh.rendered);
        assertEquals(9 * 1024 * 1024L, zh.maxTotalUploadBytes);
        assertEquals(List.of("wav", "mp3"), zh.sampleAudioFormats);
        assertEquals("MAI-Voice-2", zh.defaultBaseModel);

        var en = service.consentText("en-US", "Jane Doe", null);
        assertEquals("I [state your first and last name] am aware that recordings of my voice will be used by [state the name of the company]"
                + " to create and use a synthetic version of my voice.", en.template);
        assertEquals("I Jane Doe am aware that recordings of my voice will be used by {companyName} to create and use a synthetic version"
                + " of my voice.", en.rendered);
        assertEquals("UNSUPPORTED_LOCALE", code(assertThrows(BadRequestException.class, () -> service.consentText("ja-JP", null, null))));
    }

    @Test
    void theClientNeverDeletesTheSharedProjectAndTheViewHidesProviderHandles() {
        for (var method : AzureCustomVoiceClient.class.getDeclaredMethods()) {
            assertFalse(method.getName().toLowerCase(Locale.ROOT).contains("deleteproject"), method.getName());
        }
        for (var field : SpeechVoiceView.class.getDeclaredFields()) {
            var name = field.getName().toLowerCase(Locale.ROOT);
            assertFalse(name.contains("azure") || name.contains("speakerprofile") || name.contains("projectid")
                    || name.contains("consentid") || name.contains("personalvoiceid"), name);
        }
    }

    private void stubHappyConsent() {
        doReturn(new Operation(OperationStatus.NOT_STARTED, null, null, null)).when(azure).createConsent(any());
        doReturn(new Operation(OperationStatus.RUNNING, null, null, null), new Operation(OperationStatus.SUCCEEDED, null, null, null))
                .when(azure).getConsent(anyString());
    }

    private Operation op(OperationStatus status, String speakerProfileId) {
        return new Operation(status, speakerProfileId, null, null);
    }

    private PgSpeechVoiceRow seed(String id, String owner, SpeechVoiceStatus status) {
        var row = new PgSpeechVoiceRow();
        var suffix = id.substring("vp_".length());
        row.id = id;
        row.ownerUserId = owner;
        row.displayName = "name-" + suffix;
        row.provider = SpeechVoiceService.PROVIDER;
        row.azureRegion = "eastus2";
        row.azureEndpoint = ENDPOINT;
        row.azureProjectId = "core-ai-personal-voice";
        row.azureConsentId = "vp-" + suffix + "-consent";
        row.azurePersonalVoiceId = "vp-" + suffix;
        row.speakerProfileId = "spk-" + id;
        row.consentStatus = SpeechVoiceConsentStatus.SUCCEEDED;
        row.baseModel = "MAI-Voice-2";
        row.locale = "zh-CN";
        row.voiceTalentName = "Stephen";
        row.companyName = "ChanceTop";
        row.sampleCount = 1;
        row.sampleTotalBytes = 10L;
        row.status = status;
        row.createdAt = now[0];
        row.updatedAt = now[0];
        store.seed(row);
        return row;
    }

    private SpeechVoiceService.CreateCommand command(String name) {
        return new SpeechVoiceService.CreateCommand(name, "Stephen", "ChanceTop", "zh-CN", null, "demo", audio("consent.wav", 8),
                List.of(audio("sample.wav", 8)));
    }

    private VoiceAudio audio(String name, int size) {
        return new VoiceAudio(name, "audio/wav", new byte[size]);
    }

    private User user(String role) {
        var user = new User();
        user.role = role;
        return user;
    }

    private String code(RuntimeException error) {
        return ((ErrorCode) error).errorCode();
    }
}
