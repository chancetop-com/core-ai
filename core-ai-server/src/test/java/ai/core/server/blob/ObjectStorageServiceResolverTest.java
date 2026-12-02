package ai.core.server.blob;

import ai.core.server.settings.SystemSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class ObjectStorageServiceResolverTest {
    private static final String ACCOUNT_KEY = Base64.getEncoder().encodeToString("account-key".getBytes(StandardCharsets.UTF_8));

    private ObjectStorageServiceResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new ObjectStorageServiceResolver();
        resolver.settings = mock(SystemSettingsService.class);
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
