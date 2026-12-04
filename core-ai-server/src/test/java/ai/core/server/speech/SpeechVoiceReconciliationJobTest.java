package ai.core.server.speech;

import ai.core.server.apiuser.PermissionService;
import ai.core.server.audio.AzureCustomVoiceClient;
import ai.core.server.audio.AzureCustomVoiceClient.Operation;
import ai.core.server.audio.AzureCustomVoiceClient.OperationStatus;
import ai.core.server.audio.VoiceCloningErrors;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.user.UserStore;
import core.framework.scheduler.JobContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SpeechVoiceReconciliationJobTest {
    private static final String ENDPOINT = "https://res.cognitiveservices.azure.com";

    private final ZonedDateTime[] now = {ZonedDateTime.parse("2026-12-04T10:00:00Z")};
    private final AzureCustomVoiceClient azure = mock(AzureCustomVoiceClient.class);
    private final SystemSettingsService settings = mock(SystemSettingsService.class);
    private InMemorySpeechVoiceStore store;
    private SpeechVoiceReconciliationJob job;

    @BeforeEach
    void setUp() {
        store = new InMemorySpeechVoiceStore(() -> now[0]);
        when(settings.azureSpeechKey()).thenReturn("key");
        when(settings.azureSpeechRegion()).thenReturn("eastus2");
        when(settings.azureSpeechEndpoint()).thenReturn(ENDPOINT);
        var service = new SpeechVoiceService();
        service.store = store;
        service.azure = azure;
        service.settingsService = settings;
        service.permissionService = mock(PermissionService.class);
        service.userStore = mock(UserStore.class);
        service.clock = () -> now[0];
        job = new SpeechVoiceReconciliationJob();
        job.store = store;
        job.voiceService = service;
    }

    @Test
    void advancesStaleCreatingRowsAndLeavesFreshOnesAlone() {
        seed("vp_stale", SpeechVoiceStatus.CREATING_VOICE, Duration.ofMinutes(20));
        seed("vp_fresh", SpeechVoiceStatus.CREATING_VOICE, Duration.ofMinutes(2));
        when(azure.getPersonalVoice("vp-stale")).thenReturn(new Operation(OperationStatus.SUCCEEDED, "spk-1", null, null));

        run();

        assertEquals(SpeechVoiceStatus.READY, status("vp_stale"));
        assertEquals(SpeechVoiceStatus.CREATING_VOICE, status("vp_fresh"));
        verify(azure, never()).getPersonalVoice("vp-fresh");
    }

    @Test
    void aRowClaimedByOneRunIsSkippedByTheNextUntilItGoesStaleAgain() {
        seed("vp_lease", SpeechVoiceStatus.CREATING_VOICE, Duration.ofMinutes(20));
        when(azure.getPersonalVoice("vp-lease")).thenReturn(new Operation(OperationStatus.RUNNING, null, null, null));

        run();
        run();
        verify(azure, times(1)).getPersonalVoice("vp-lease");

        now[0] = now[0].plusMinutes(11);
        run();
        verify(azure, times(2)).getPersonalVoice("vp-lease");
    }

    @Test
    void retriesStaleDeletingRowsAndSkipsRecentOnes() {
        seed("vp_old", SpeechVoiceStatus.DELETING, Duration.ofMinutes(6));
        seed("vp_new", SpeechVoiceStatus.DELETING, Duration.ofMinutes(1));

        run();

        assertEquals(SpeechVoiceStatus.DELETED, status("vp_old"));
        assertNull(store.get("vp_old").orElseThrow().speakerProfileId);
        assertEquals(SpeechVoiceStatus.DELETING, status("vp_new"));
        verify(azure).deletePersonalVoice("vp-old");
        verify(azure).deleteConsent("vp-old-consent");
        verify(azure, never()).deletePersonalVoice("vp-new");
    }

    @Test
    void cleanupFailingForADayIsFlaggedButKeepsBeingRetried() {
        seed("vp_stuck", SpeechVoiceStatus.DELETING, Duration.ofHours(25));
        doThrow(VoiceCloningErrors.upstream("azure down")).when(azure).deleteConsent("vp-stuck-consent");

        run();

        var row = store.get("vp_stuck").orElseThrow();
        assertEquals(SpeechVoiceStatus.DELETING, row.status);
        assertEquals("AZURE_CLEANUP_FAILED", row.failureCode);

        now[0] = now[0].plusMinutes(6);
        run();
        verify(azure, times(2)).deleteConsent("vp-stuck-consent");
        assertEquals(SpeechVoiceStatus.DELETING, status("vp_stuck"));
    }

    @Test
    void removesProviderResourcesOfFailedRowsExactlyOnce() {
        var consentFailed = seed("vp_cf", SpeechVoiceStatus.FAILED, Duration.ofMinutes(30));
        consentFailed.consentStatus = SpeechVoiceConsentStatus.FAILED;
        store.seed(consentFailed);
        var voiceFailed = seed("vp_vf", SpeechVoiceStatus.FAILED, Duration.ofMinutes(30));
        voiceFailed.consentStatus = SpeechVoiceConsentStatus.SUCCEEDED;
        store.seed(voiceFailed);

        run();
        run();

        verify(azure, times(1)).deleteConsent("vp-cf-consent");
        verify(azure, never()).deletePersonalVoice("vp-cf");
        verify(azure, times(1)).deletePersonalVoice("vp-vf");
        verify(azure, times(1)).deleteConsent("vp-vf-consent");
        assertNotNull(store.get("vp_cf").orElseThrow().consentCleanedAt);
        assertNotNull(store.get("vp_vf").orElseThrow().consentCleanedAt);
    }

    @Test
    void anonymizesOnlyProfilesDeletedLongAgo() {
        seedDeleted("vp_ancient", 181);
        seedDeleted("vp_recent", 10);

        run();

        var ancient = store.get("vp_ancient").orElseThrow();
        assertEquals("", ancient.voiceTalentName);
        assertEquals("", ancient.companyName);
        assertEquals(SpeechVoiceStatus.DELETED, ancient.status);
        assertEquals("u1", ancient.ownerUserId);
        assertNotNull(ancient.deletedAt);
        assertEquals("Stephen", store.get("vp_recent").orElseThrow().voiceTalentName);
    }

    @Test
    void oneFailingRowDoesNotStopTheRestOfTheRun() {
        seed("vp_a", SpeechVoiceStatus.CREATING_VOICE, Duration.ofMinutes(20));
        seed("vp_b", SpeechVoiceStatus.CREATING_VOICE, Duration.ofMinutes(20));
        seed("vp_del", SpeechVoiceStatus.DELETING, Duration.ofMinutes(10));
        seedDeleted("vp_ancient", 200);
        when(azure.getPersonalVoice("vp-a")).thenThrow(VoiceCloningErrors.upstream("azure down"));
        when(azure.getPersonalVoice("vp-b")).thenReturn(new Operation(OperationStatus.SUCCEEDED, "spk-b", null, null));

        run();

        assertEquals(SpeechVoiceStatus.CREATING_VOICE, status("vp_a"));
        assertEquals(SpeechVoiceStatus.READY, status("vp_b"));
        assertEquals(SpeechVoiceStatus.DELETED, status("vp_del"));
        assertEquals("", store.get("vp_ancient").orElseThrow().voiceTalentName);
    }

    @Test
    void neverStartsACreationAndFailsRowsWhoseUploadNeverCompleted() {
        var abandoned = seed("vp_abandoned", SpeechVoiceStatus.CREATING_CONSENT, Duration.ofMinutes(30));
        abandoned.consentStatus = SpeechVoiceConsentStatus.NOT_STARTED;
        store.seed(abandoned);

        run();

        assertEquals(SpeechVoiceStatus.FAILED, status("vp_abandoned"));
        assertEquals("UPLOAD_ABANDONED", store.get("vp_abandoned").orElseThrow().failureCode);
        verify(azure, never()).createConsent(any());
        verify(azure, never()).createPersonalVoice(any());
        verify(azure, never()).getConsent(anyString());
    }

    @Test
    void claimsEachWorkQueueOncePerRun() {
        run();

        assertEquals(3, store.claimCalls());
    }

    private void run() {
        job.execute(new JobContext("speech-voice-reconcile", now[0]));
    }

    private SpeechVoiceStatus status(String id) {
        return store.get(id).orElseThrow().status;
    }

    private PgSpeechVoiceRow seed(String id, SpeechVoiceStatus status, Duration age) {
        var row = new PgSpeechVoiceRow();
        var suffix = id.substring("vp_".length());
        row.id = id;
        row.ownerUserId = "u1";
        row.displayName = "name-" + suffix;
        row.provider = SpeechVoiceService.PROVIDER;
        row.azureRegion = "eastus2";
        row.azureEndpoint = ENDPOINT;
        row.azureProjectId = "core-ai-personal-voice";
        row.azureConsentId = "vp-" + suffix + "-consent";
        row.azurePersonalVoiceId = "vp-" + suffix;
        row.speakerProfileId = "spk-" + suffix;
        row.consentStatus = SpeechVoiceConsentStatus.RUNNING;
        row.baseModel = "MAI-Voice-2";
        row.locale = "zh-CN";
        row.voiceTalentName = "Stephen";
        row.companyName = "ChanceTop";
        row.sampleCount = 1;
        row.sampleTotalBytes = 10L;
        row.status = status;
        row.createdAt = now[0].minus(age);
        row.updatedAt = row.createdAt;
        store.seed(row);
        return row;
    }

    private void seedDeleted(String id, int daysAgo) {
        var row = seed(id, SpeechVoiceStatus.DELETED, Duration.ofDays(daysAgo));
        row.deletedAt = now[0].minusDays(daysAgo);
        row.speakerProfileId = null;
        row.azurePersonalVoiceId = null;
        store.seed(row);
    }
}
