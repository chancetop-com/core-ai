package ai.core.server.settings;

import ai.core.api.server.settings.SystemSettingsRequest;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.SystemSettings;
import ai.core.server.domain.User;
import ai.core.server.gateway.GatewayModelStore;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.user.UserStore;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SystemSettingsServiceTest {
    private SystemSettingsService service;
    private SystemSettingsStore settings;
    private GatewayModelStore models;
    private GatewayRoutingEngine routingEngine;

    @BeforeEach
    void setUp() {
        service = new SystemSettingsService();
        settings = mock(SystemSettingsStore.class);
        var users = mock(UserStore.class);
        models = mock(GatewayModelStore.class);
        routingEngine = mock(GatewayRoutingEngine.class);

        var admin = new User();
        admin.role = "admin";
        when(users.get("admin")).thenReturn(Optional.of(admin));

        service.systemSettingsStore = settings;
        service.userStore = users;
        service.gatewayModelStore = models;
        service.gatewayRoutingEngine = routingEngine;
        service.secretProtector = mock(GatewaySecretProtector.class);
    }

    @Test
    void objectStorageSettingsKeepsAccountKeyOutOfStringsAndJson() {
        var row = new SystemSettings();
        row.azureBlobAccountName = "account-name";
        row.azureBlobAccountKey = "enc:v1:protected";
        when(settings.get("default")).thenReturn(Optional.of(row));
        when(service.secretProtector.unprotect(row.azureBlobAccountKey)).thenReturn("account-key");

        var config = service.objectStorageSettings();
        verify(service.secretProtector).unprotect(row.azureBlobAccountKey);
        assertFalse(config.toString().contains("account-key"));
        assertFalse(JsonUtil.toJson(config).contains("account-key"));
        assertFalse(JsonUtil.toJsonNotOnlyPublic(config).contains("account-key"));
    }

    @Test
    void missingSettingDefaultsSnapshotRequestToFalse() {
        when(settings.get("default")).thenReturn(Optional.empty());

        assertFalse(service.sandboxSnapshotEnabled());
    }

    @Test
    void legacyNullSnapshotRequestDefaultsAccessorAndViewToFalse() {
        var legacy = new SystemSettings();
        legacy.id = "default";
        when(settings.get("default")).thenReturn(Optional.of(legacy));

        assertFalse(service.sandboxSnapshotEnabled());
        assertFalse(service.get("admin").sandboxSnapshotEnabled);
    }

    @Test
    void updatePersistsAndReturnsSnapshotRequest() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var request = new SystemSettingsRequest();
        request.sandboxSnapshotEnabled = Boolean.TRUE;

        var view = service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        assertEquals(Boolean.TRUE, entity.getValue().sandboxSnapshotEnabled);
        assertEquals(Boolean.TRUE, view.sandboxSnapshotEnabled);
    }

    @Test
    void omittedSnapshotRequestPreservesExistingValue() {
        var existing = new SystemSettings();
        existing.id = "default";
        existing.sandboxSnapshotEnabled = Boolean.TRUE;
        when(settings.get("default")).thenReturn(Optional.of(existing));

        service.update(new SystemSettingsRequest(), "admin");

        assertEquals(Boolean.TRUE, existing.sandboxSnapshotEnabled);
        verify(settings).replace(existing);
    }

    @Test
    void enabledGatewayModelsReachTheAgents() {
        var existing = new SystemSettings();
        existing.id = "default";
        existing.llmModel = "deepseek-v4-pro";
        existing.imageGenerationModel = "gemini-3.1-flash-image";
        existing.videoGenerationModel = "bytedance-seedance-2-5";
        when(settings.get("default")).thenReturn(Optional.of(existing));
        when(models.existsEnabledChatModel("deepseek-v4-pro")).thenReturn(Boolean.TRUE);
        when(routingEngine.isRoutableInPlane("deepseek-v4-pro", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.TRUE);
        when(models.existsEnabledModel("gemini-3.1-flash-image")).thenReturn(Boolean.TRUE);
        when(models.existsEnabledModel("bytedance-seedance-2-5")).thenReturn(Boolean.TRUE);

        assertEquals("deepseek-v4-pro", service.configuredLlmModel());
        assertEquals("gemini-3.1-flash-image", service.imageGenerationModel());
        assertEquals("bytedance-seedance-2-5", service.videoGenerationModel());
    }

    @Test
    void chatModelOutsideTheAgentPlaneReadsAsUnset() {
        var existing = new SystemSettings();
        existing.id = "default";
        existing.llmModel = "deepseek-v4-pro";
        when(settings.get("default")).thenReturn(Optional.of(existing));
        when(routingEngine.isRoutableInPlane("deepseek-v4-pro", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.FALSE);

        assertNull(service.configuredLlmModel());
    }

    @Test
    void disabledGatewayModelReadsAsUnsetSoAgentsNeverSeeIt() {
        var existing = new SystemSettings();
        existing.id = "default";
        existing.llmModel = "deepseek-v4-pro";
        existing.imageGenerationModel = "gemini-3.1-flash-image";
        when(settings.get("default")).thenReturn(Optional.of(existing));
        when(routingEngine.isRoutableInPlane(any(), any())).thenReturn(Boolean.FALSE);
        when(models.existsEnabledModel(any())).thenReturn(Boolean.FALSE);

        assertNull(service.configuredLlmModel());
        assertNull(service.imageGenerationModel());
    }

    @Test
    void persistsSpeechDefaultsWhenModelsAreEnabled() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledModelWithEndpoint("asr-1", "audio.transcriptions")).thenReturn(Boolean.TRUE);
        when(models.existsEnabledModelWithEndpoint("tts-1", "audio.speech")).thenReturn(Boolean.TRUE);
        var request = new SystemSettingsRequest();
        request.speechTranscriptionModel = "asr-1";
        request.speechSynthesisModel = "tts-1";

        var view = service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        assertEquals("asr-1", entity.getValue().speechTranscriptionModel);
        assertEquals("tts-1", entity.getValue().speechSynthesisModel);
        assertEquals("asr-1", view.speechTranscriptionModel);
        assertEquals("tts-1", view.speechSynthesisModel);
    }

    @Test
    void rejectsSpeechDefaultsForUnknownModels() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledModelWithEndpoint("missing-asr", "audio.transcriptions")).thenReturn(Boolean.FALSE);
        var request = new SystemSettingsRequest();
        request.speechTranscriptionModel = "missing-asr";

        assertThrows(BadRequestException.class, () -> service.update(request, "admin"));
    }

    @Test
    void rejectsAzureSpeechDefaultWithoutCredentials() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var request = new SystemSettingsRequest();
        request.speechSynthesisModel = "azure-speech";

        assertThrows(BadRequestException.class, () -> service.update(request, "admin"));
    }

    @Test
    void mediaModelGuardAcceptsLegacyRowsWithoutTheEnabledField() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledModel("legacy-image")).thenReturn(Boolean.TRUE);
        var request = new SystemSettingsRequest();
        request.imageGenerationModel = "legacy-image";

        service.update(request, "admin");

        verify(models).existsEnabledModel("legacy-image");
    }

    @Test
    void skillRepoSyncDefaultsToEnabledEveryThirtyMinutes() {
        when(settings.get("default")).thenReturn(Optional.empty());

        assertTrue(service.skillRepoSyncEnabled());
        assertEquals(30, service.skillRepoSyncIntervalMinutes());
        var view = service.get("admin");
        assertEquals(Boolean.TRUE, view.skillRepoSyncEnabled);
        assertEquals(30, view.skillRepoSyncIntervalMinutes);
    }

    @Test
    void legacyDocumentWithoutSkillSyncFieldsReadsAsDefaults() {
        var legacy = new SystemSettings();
        legacy.id = "default";
        when(settings.get("default")).thenReturn(Optional.of(legacy));

        assertTrue(service.skillRepoSyncEnabled());
        assertEquals(30, service.skillRepoSyncIntervalMinutes());
    }

    @Test
    void updatePersistsSkillRepoSyncSettings() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var request = new SystemSettingsRequest();
        request.skillRepoSyncEnabled = Boolean.FALSE;
        request.skillRepoSyncIntervalMinutes = 120;

        var view = service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        assertEquals(Boolean.FALSE, entity.getValue().skillRepoSyncEnabled);
        assertEquals(120, entity.getValue().skillRepoSyncIntervalMinutes.intValue());
        assertEquals(Boolean.FALSE, view.skillRepoSyncEnabled);
        assertEquals(120, view.skillRepoSyncIntervalMinutes.intValue());
    }

    @Test
    void omittedSkillRepoSyncFieldsPreserveExistingValues() {
        var existing = new SystemSettings();
        existing.id = "default";
        existing.skillRepoSyncEnabled = Boolean.FALSE;
        existing.skillRepoSyncIntervalMinutes = 15;
        when(settings.get("default")).thenReturn(Optional.of(existing));

        service.update(new SystemSettingsRequest(), "admin");

        assertEquals(Boolean.FALSE, existing.skillRepoSyncEnabled);
        assertEquals(15, existing.skillRepoSyncIntervalMinutes);
        verify(settings).replace(existing);
    }

    @Test
    void rejectsOutOfRangeSkillRepoSyncInterval() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var tooSmall = new SystemSettingsRequest();
        tooSmall.skillRepoSyncIntervalMinutes = 1;
        assertThrows(BadRequestException.class, () -> service.update(tooSmall, "admin"));
        var tooLarge = new SystemSettingsRequest();
        tooLarge.skillRepoSyncIntervalMinutes = 10081;
        assertThrows(BadRequestException.class, () -> service.update(tooLarge, "admin"));
    }

    @Test
    void traceArchiveIntervalDefaultsToOneDayWhenUnset() {
        when(settings.get("default")).thenReturn(Optional.empty());

        assertEquals(1440, service.get("admin").traceArchiveIntervalMinutes.intValue());
    }

    @Test
    void legacyDocumentWithoutTraceArchiveFieldReadsAsDefault() {
        var legacy = new SystemSettings();
        legacy.id = "default";
        when(settings.get("default")).thenReturn(Optional.of(legacy));

        assertEquals(1440, service.get("admin").traceArchiveIntervalMinutes.intValue());
    }

    @Test
    void updatePersistsTraceArchiveInterval() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var request = new SystemSettingsRequest();
        request.traceArchiveIntervalMinutes = 120;

        var view = service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        assertEquals(120, entity.getValue().traceArchiveIntervalMinutes.intValue());
        assertEquals(120, view.traceArchiveIntervalMinutes.intValue());
    }

    @Test
    void omittedTraceArchiveIntervalPreservesExistingValue() {
        var existing = new SystemSettings();
        existing.id = "default";
        existing.traceArchiveIntervalMinutes = 120;
        when(settings.get("default")).thenReturn(Optional.of(existing));

        service.update(new SystemSettingsRequest(), "admin");

        assertEquals(120, existing.traceArchiveIntervalMinutes.intValue());
        verify(settings).replace(existing);
    }

    @Test
    void rejectsOutOfRangeTraceArchiveInterval() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var tooSmall = new SystemSettingsRequest();
        tooSmall.traceArchiveIntervalMinutes = 1;
        assertThrows(BadRequestException.class, () -> service.update(tooSmall, "admin"));
        var tooLarge = new SystemSettingsRequest();
        tooLarge.traceArchiveIntervalMinutes = 10081;
        assertThrows(BadRequestException.class, () -> service.update(tooLarge, "admin"));
    }

    @Test
    void sandboxAttachmentLimitFallsBackToTheDeploymentDefault() {
        when(settings.get("default")).thenReturn(Optional.empty());

        var view = service.get("admin");
        assertNull(view.sandboxAttachmentMaxBytes);
        assertEquals(SandboxAttachmentLimit.DEFAULT_BYTES, view.defaultSandboxAttachmentMaxBytes.longValue());
        assertEquals(SandboxAttachmentLimit.DEFAULT_BYTES, SandboxAttachmentLimit.liveLimit(service, SandboxAttachmentLimit.DEFAULT_BYTES).getAsLong());
    }

    @Test
    void liveLimitPrefersTheConfiguredValueOverTheDeploymentDefault() {
        var stored = new SystemSettings();
        stored.id = "default";
        stored.sandboxAttachmentMaxBytes = 64L * 1024 * 1024;
        when(settings.get("default")).thenReturn(Optional.of(stored));

        var limit = SandboxAttachmentLimit.liveLimit(service, SandboxAttachmentLimit.DEFAULT_BYTES);

        assertEquals(64L * 1024 * 1024, limit.getAsLong());
    }

    @Test
    void updatePersistsAndReturnsSandboxAttachmentLimit() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var request = new SystemSettingsRequest();
        request.sandboxAttachmentMaxBytes = 64L * 1024 * 1024;

        var view = service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        assertEquals(64L * 1024 * 1024, entity.getValue().sandboxAttachmentMaxBytes.longValue());
        assertEquals(64L * 1024 * 1024, view.sandboxAttachmentMaxBytes.longValue());
    }

    @Test
    void rejectsOutOfRangeSandboxAttachmentLimit() {
        when(settings.get("default")).thenReturn(Optional.empty());
        var tooSmall = new SystemSettingsRequest();
        tooSmall.sandboxAttachmentMaxBytes = 512L * 1024;
        assertThrows(BadRequestException.class, () -> service.update(tooSmall, "admin"));
        var tooLarge = new SystemSettingsRequest();
        tooLarge.sandboxAttachmentMaxBytes = SandboxAttachmentLimit.MAX_BYTES + 1;
        assertThrows(BadRequestException.class, () -> service.update(tooLarge, "admin"));
    }

    @Test
    void persistsLlmModelWhenEnabledChatModelExists() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("kie-gpt-6.2-sol")).thenReturn(Boolean.TRUE);
        when(routingEngine.isRoutableInPlane("kie-gpt-6.2-sol", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.TRUE);
        var request = new SystemSettingsRequest();
        request.llmModel = "kie-gpt-6.2-sol";

        var view = service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        verify(models).existsEnabledChatModel("kie-gpt-6.2-sol");
        assertEquals("kie-gpt-6.2-sol", entity.getValue().llmModel);
        assertEquals("kie-gpt-6.2-sol", view.llmModel);
    }

    @Test
    void rejectsLlmModelWhenNotAnEnabledChatModel() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("image-only-model")).thenReturn(Boolean.FALSE);
        var request = new SystemSettingsRequest();
        request.llmModel = "image-only-model";

        var error = assertThrows(BadRequestException.class, () -> service.update(request, "admin"));

        verify(models).existsEnabledChatModel("image-only-model");
        assertTrue(error.getMessage().contains("chat.completions"));
        assertTrue(error.getMessage().contains("responses"));
    }

    @Test
    void persistsMemoryExtractionModelWhenEnabledChatModelExists() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("kie-gpt-6.2-sol")).thenReturn(Boolean.TRUE);
        when(routingEngine.isRoutableInPlane("kie-gpt-6.2-sol", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.TRUE);
        var request = new SystemSettingsRequest();
        request.memoryExtractionModel = "kie-gpt-6.2-sol";

        var view = service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        verify(models).existsEnabledChatModel("kie-gpt-6.2-sol");
        assertEquals("kie-gpt-6.2-sol", entity.getValue().memoryExtractionModel);
        assertEquals("kie-gpt-6.2-sol", view.memoryExtractionModel);
    }

    @Test
    void rejectsMemoryExtractionModelWhenNotAnEnabledChatModel() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("image-only-model")).thenReturn(Boolean.FALSE);
        var request = new SystemSettingsRequest();
        request.memoryExtractionModel = "image-only-model";

        var error = assertThrows(BadRequestException.class, () -> service.update(request, "admin"));

        verify(models).existsEnabledChatModel("image-only-model");
        assertTrue(error.getMessage().contains("chat.completions"));
        assertTrue(error.getMessage().contains("responses"));
    }

    @Test
    void agentPlaneConfigurationSurvivesTheWriteAndReadRoundTrip() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("agent-pool-chat")).thenReturn(Boolean.TRUE);
        when(routingEngine.isRoutableInPlane("agent-pool-chat", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.TRUE);
        var request = new SystemSettingsRequest();
        request.llmModel = "agent-pool-chat";

        service.update(request, "admin");

        var entity = ArgumentCaptor.forClass(SystemSettings.class);
        verify(settings).insert(entity.capture());
        // both halves of the criterion must be consulted on each side; a valid model alone cannot show
        // that the write path asks the plane or that the read path asks the store for chat capability
        verify(routingEngine).isRoutableInPlane("agent-pool-chat", GatewayTrafficPlane.AGENT);

        clearInvocations(models, routingEngine);
        when(settings.get("default")).thenReturn(Optional.of(entity.getValue()));

        assertEquals("agent-pool-chat", service.configuredLlmModel());
        verify(models).existsEnabledChatModel("agent-pool-chat");
        verify(routingEngine).isRoutableInPlane("agent-pool-chat", GatewayTrafficPlane.AGENT);
    }

    @Test
    void rejectsLlmModelTheAgentPlaneCannotRoute() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("external-only-chat")).thenReturn(Boolean.TRUE);
        when(routingEngine.isRoutableInPlane("external-only-chat", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.FALSE);
        var request = new SystemSettingsRequest();
        request.llmModel = "external-only-chat";

        var error = assertThrows(BadRequestException.class, () -> service.update(request, "admin"));

        assertTrue(error.getMessage().contains("agent plane"));
        verify(settings, never()).insert(any());
    }

    @Test
    void rejectsCaptionModelTheAgentPlaneCannotRoute() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("external-only-chat")).thenReturn(Boolean.TRUE);
        when(routingEngine.isRoutableInPlane("external-only-chat", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.FALSE);
        var request = new SystemSettingsRequest();
        request.captionImageModel = "external-only-chat";

        var error = assertThrows(BadRequestException.class, () -> service.update(request, "admin"));

        assertTrue(error.getMessage().contains("agent plane"));
        verify(settings, never()).insert(any());
    }

    @Test
    void rejectsMemoryExtractionModelTheAgentPlaneCannotRoute() {
        when(settings.get("default")).thenReturn(Optional.empty());
        when(models.existsEnabledChatModel("external-only-chat")).thenReturn(Boolean.TRUE);
        when(routingEngine.isRoutableInPlane("external-only-chat", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.FALSE);
        var request = new SystemSettingsRequest();
        request.memoryExtractionModel = "external-only-chat";

        var error = assertThrows(BadRequestException.class, () -> service.update(request, "admin"));

        assertTrue(error.getMessage().contains("agent plane"));
        verify(settings, never()).insert(any());
    }

    @Test
    void modelWithoutChatCapabilityReadsAsUnsetEvenWhenThePlaneCanRouteIt() {
        var existing = new SystemSettings();
        existing.id = "default";
        existing.llmModel = "messages-only-model";
        when(settings.get("default")).thenReturn(Optional.of(existing));
        when(models.existsEnabledChatModel("messages-only-model")).thenReturn(Boolean.FALSE);
        when(routingEngine.isRoutableInPlane("messages-only-model", GatewayTrafficPlane.AGENT)).thenReturn(Boolean.TRUE);

        assertNull(service.configuredLlmModel());
    }

    @Test
    void partialUpdateCannotStripTheOnlyObjectStorage() {
        var existing = usableStorageSettings();
        when(settings.get("default")).thenReturn(Optional.of(existing));
        var resolver = storageResolvingTo(mock(ObjectStorageService.class));
        when(resolver.canBuild(null, null, "account-key")).thenReturn(Boolean.FALSE);

        var request = new SystemSettingsRequest();
        request.sandboxSnapshotEnabled = Boolean.TRUE;

        var error = assertThrows(BadRequestException.class, () -> service.update(request, "admin"));

        assertEquals("OBJECT_STORAGE_REQUIRED", error.errorCode());
        assertTrue(error.getMessage().contains("object storage"));
        verify(settings, never()).replace(any());
    }

    @Test
    void rejectsSpeechKeyWithInvisibleCharacterWithoutRepeatingIt() {
        var request = new SystemSettingsRequest();
        request.azureSpeechKey = "speech\u200B-key";

        var error = assertThrows(BadRequestException.class, () -> service.update(request, "admin"));

        assertTrue(error.getMessage().startsWith("azure speech key contains a character"), error.getMessage());
        assertFalse(error.getMessage().contains("speech\u200B"), error.getMessage());
        verify(settings, never()).insert(any());
    }

    @Test
    void storageUpdateThatResendsCredentialsIsAllowed() {
        var newKey = Base64.getEncoder().encodeToString("new-key".getBytes(StandardCharsets.UTF_8));
        var existing = usableStorageSettings();
        when(settings.get("default")).thenReturn(Optional.of(existing));
        when(service.secretProtector.protect(newKey)).thenReturn("enc:v1:new-key");
        var resolver = storageResolvingTo(mock(ObjectStorageService.class));
        when(resolver.canBuild(null, "fbrdevbostorage", newKey)).thenReturn(Boolean.TRUE);

        var request = new SystemSettingsRequest();
        request.azureBlobAccountName = "fbrdevbostorage";
        request.azureBlobAccountKey = newKey;

        service.update(request, "admin");

        verify(settings).replace(existing);
        assertEquals("fbrdevbostorage", existing.azureBlobAccountName);
        assertEquals("enc:v1:new-key", existing.azureBlobAccountKey);
    }

    @Test
    void switchingToAPreconfiguredMinioReplacementIsAllowed() {
        var existing = usableStorageSettings();
        when(settings.get("default")).thenReturn(Optional.of(existing));
        var resolver = storageResolvingTo(mock(ObjectStorageService.class));
        when(resolver.canBuild("minio", null, "account-key")).thenReturn(Boolean.TRUE);

        var request = new SystemSettingsRequest();
        request.storageProvider = "minio";

        service.update(request, "admin");

        verify(settings).replace(existing);
        assertEquals("minio", existing.storageProvider);
    }

    @Test
    void deploymentWithoutStorageStillSavesUnrelatedSettings() {
        when(settings.get("default")).thenReturn(Optional.empty());
        service.storageResolver = mock(ObjectStorageServiceResolver.class);

        var request = new SystemSettingsRequest();
        request.sandboxSnapshotEnabled = Boolean.TRUE;

        service.update(request, "admin");

        verify(settings).insert(any());
    }

    private SystemSettings usableStorageSettings() {
        var entity = new SystemSettings();
        entity.id = "default";
        entity.azureBlobAccountName = "fbrdevbostorage";
        entity.azureBlobAccountKey = "enc:v1:key";
        when(service.secretProtector.unprotect("enc:v1:key")).thenReturn("account-key");
        return entity;
    }

    private ObjectStorageServiceResolver storageResolvingTo(ObjectStorageService storage) {
        var resolver = mock(ObjectStorageServiceResolver.class);
        when(resolver.resolve()).thenReturn(storage);
        service.storageResolver = resolver;
        return resolver;
    }
}
