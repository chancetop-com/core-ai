package ai.core.server.blob;

import ai.core.server.domain.SystemSettings;
import ai.core.server.gateway.GatewaySecretProtector;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.settings.SystemSettingsStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ObjectStorageServiceResolverTest {
    private static final String ACCOUNT_KEY = Base64.getEncoder().encodeToString("account-key".getBytes(StandardCharsets.UTF_8));

    @Mock
    private SystemSettingsStore store;
    @Mock
    private GatewaySecretProtector secrets;
    @InjectMocks
    private SystemSettingsService settings;
    private AutoCloseable mocks;
    private ObjectStorageServiceResolver resolver;

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        resolver = new ObjectStorageServiceResolver();
        resolver.settings = settings;
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    @Test
    void readsSettingsOncePerResolveAndRefreshesWhenCdnChanges() {
        var row = new SystemSettings();
        row.storageProvider = " azure ";
        row.azureBlobAccountName = " account ";
        row.azureBlobAccountKey = "protected";
        row.azureBlobPublicBaseUrl = " assets.example.com ";
        when(store.get("default")).thenReturn(Optional.of(row));
        when(secrets.unprotect("protected")).thenReturn(ACCOUNT_KEY);

        var service = assertInstanceOf(AzureObjectStorageService.class, resolver.resolve());
        assertEquals("https://assets.example.com/uploads/test.png", service.publicUrl("uploads", "test.png"));
        verify(store).get("default");
        assertSame(service, resolver.resolve());
        verify(store, times(2)).get("default");

        row.azureBlobCdnBaseUrl = " cdn.example.com ";
        var refreshed = resolver.resolve();
        assertNotSame(service, refreshed);
        assertEquals("https://cdn.example.com/test.png", refreshed.generateUploadCredential("uploads", "test.png").blobUrl());
        verify(store, times(3)).get("default");
        verify(secrets, times(3)).unprotect("protected");

        when(store.get("default")).thenReturn(Optional.empty());
        assertNull(resolver.resolve());
        verify(store, times(4)).get("default");
    }

    @Test
    void deploymentProviderAppliesUntilOverriddenAndKeyChangesTakeEffectImmediately() {
        resolver.provider = "minio";
        var row = new SystemSettings();
        row.azureBlobAccountName = "account";
        row.azureBlobAccountKey = "protected";
        when(store.get("default")).thenReturn(Optional.of(row));
        when(secrets.unprotect("protected")).thenReturn(ACCOUNT_KEY);

        assertNull(resolver.resolve());
        row.storageProvider = "azure";
        assertInstanceOf(AzureObjectStorageService.class, resolver.resolve());
        row.azureBlobAccountKey = null;
        assertNull(resolver.resolve());
        verify(store, times(3)).get("default");
    }

    @Test
    void fallsBackToMinioWhenAzureCredentialsAreMissing() {
        resolver.minioEndpoint = "http://minio:9000";
        resolver.minioAccessKey = "access-key";
        resolver.minioSecretKey = "secret-key";
        when(store.get("default")).thenReturn(Optional.empty());

        assertInstanceOf(MinioObjectStorageService.class, resolver.resolve());
        verify(store).get("default");
    }

    @Test
    void azureCredentialsBuildAService() {
        assertTrue(resolver.canBuild(null, "account", ACCOUNT_KEY));
    }

    @Test
    void missingAccountNameCannotBuildAService() {
        assertFalse(resolver.canBuild(null, null, ACCOUNT_KEY));
    }

    @Test
    void placeholderKeyCannotBuildAService() {
        assertFalse(resolver.canBuild(null, "account", "***"));
    }

    @Test
    void invalidBase64KeyCannotBuildAService() {
        assertFalse(resolver.canBuild(null, "account", "not-base64"));
    }

    @Test
    void configuredMinioServesAsReplacement() {
        resolver.minioEndpoint = "http://minio:9000";
        resolver.minioAccessKey = "access-key";
        resolver.minioSecretKey = "secret-key";
        assertTrue(resolver.canBuild("minio", null, null));
    }

    @Test
    void nothingConfiguredCannotBuildAService() {
        assertFalse(resolver.canBuild(null, null, null));
    }
}
