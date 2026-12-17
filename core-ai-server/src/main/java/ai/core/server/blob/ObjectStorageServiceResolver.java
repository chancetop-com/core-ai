package ai.core.server.blob;

import ai.core.server.settings.SystemSettingsService;
import core.framework.crypto.Hash;
import core.framework.inject.Inject;

/**
 * Resolves the active object storage service from current system settings.
 * <p>
 * Reads settings on every call and caches the built service by configuration fingerprint,
 * so multi-replica deployments stay consistent without restart: azure credentials come
 * from system settings, minio config is injected from properties.
 *
 * @author stephen
 */
public class ObjectStorageServiceResolver {
    public static final String DEFAULT_PUBLIC_ARTIFACT_CONTAINER = "public-artifacts";

    @Inject
    SystemSettingsService settings;

    public String provider = "";
    public String minioEndpoint;
    public String minioAccessKey;
    public String minioSecretKey;
    public String minioRegion = "us-east-1";
    public String minioMultimodalBucket = "uploads";
    public String minioSandboxBucket = "sandbox-uploads";
    public String minioPublicArtifactBucket;
    public String minioPublicBaseUrl;

    private String cachedFingerprint;
    private ObjectStorageService cached;

    public ObjectStorageService resolve() {
        var config = settings.objectStorageSettings();
        if (config == null) config = new Settings(null, null, null, null, null);
        var activeProvider = effectiveProvider(config.provider);
        var fingerprint = fingerprint(activeProvider, config.accountName, config.accountKey, config.publicBaseUrl, config.cdnBaseUrl,
                minioEndpoint, minioRegion, minioAccessKey, minioSecretKey, minioPublicBaseUrl);
        synchronized (this) {
            if (!fingerprint.equals(cachedFingerprint)) {
                cached = build(activeProvider, config);
                cachedFingerprint = fingerprint;
            }
            return cached;
        }
    }

    private String effectiveProvider() {
        return effectiveProvider(settings.storageProvider());
    }

    private String effectiveProvider(String configured) {
        return configured != null && !configured.isBlank() ? configured : provider;
    }

    private String fingerprint(String... values) {
        var input = new StringBuilder();
        for (var value : values) {
            input.append(value == null ? -1 : value.length()).append(':').append(value);
        }
        return Hash.sha256Hex(input.toString());
    }

    private ObjectStorageService build(String provider, Settings config) {
        if (provider == null || provider.isBlank() || "azure".equals(provider)) {
            var sas = AzureBlobSasService.tryCreate(config.accountName, config.accountKey);
            if (sas != null) {
                return new AzureObjectStorageService(sas, ensureHttps(config.publicBaseUrl), ensureHttps(config.cdnBaseUrl));
            }
        }
        if (minioEndpoint != null && minioAccessKey != null
                && !minioEndpoint.isBlank() && !minioAccessKey.isBlank()) {
            return new MinioObjectStorageService(minioEndpoint, minioRegion, minioAccessKey, minioSecretKey, ensureHttps(minioPublicBaseUrl));
        }
        return null;
    }

    /**
     * Whether the deployment would still resolve an object storage service with the given Azure credentials.
     * Callers use it to reject a settings update that would strip the deployment of its only file store:
     * PostgreSQL keeps no inline file content, so a resolvable storage service is mandatory.
     */
    public boolean canBuild(String provider, String accountName, String accountKey) {
        return build(provider, new Settings(provider, accountName, accountKey, null, null)) != null;
    }

    public String multimodalContainer() {
        var activeProvider = effectiveProvider();
        if (activeProvider.isEmpty() || "azure".equals(activeProvider)) {
            var container = settings.azureBlobMultimodalContainer();
            if (container != null && !container.isBlank()) return container;
            return "static";
        }
        return minioMultimodalBucket;
    }

    public String sandboxContainer() {
        if (provider.isEmpty() || "azure".equals(provider)) return "sandbox";
        return minioSandboxBucket;
    }

    /** Private container for artifact files; downloads go through pre-signed URLs. */
    public String artifactContainer() {
        var activeProvider = effectiveProvider();
        if (activeProvider.isEmpty() || "azure".equals(activeProvider)) {
            var container = settings.azureBlobArtifactContainer();
            if (container != null && !container.isBlank()) return container;
        }
        return "artifacts";
    }

    /**
     * Public-read container artifacts are published to when the agent asks for external access.
     * Falls back to the default container name, so the destination stays stable until an admin
     * moves it; uploads that land here are served straight from object storage, no share link.
     */
    public String publicArtifactContainer() {
        var activeProvider = effectiveProvider();
        if (activeProvider.isEmpty() || "azure".equals(activeProvider)) {
            var container = settings.azureBlobPublicArtifactContainer();
            return container == null || container.isBlank() ? DEFAULT_PUBLIC_ARTIFACT_CONTAINER : container;
        }
        return minioPublicArtifactBucket == null || minioPublicArtifactBucket.isBlank()
                ? DEFAULT_PUBLIC_ARTIFACT_CONTAINER : minioPublicArtifactBucket;
    }

    /** Public base URL for frontend assets; null when not configured keeps serving from the local image. */
    public String webAssetsPublicBaseUrl() {
        var activeProvider = effectiveProvider();
        if (activeProvider.isEmpty() || "azure".equals(activeProvider)) {
            return ensureHttps(settings.azureBlobPublicBaseUrl());
        }
        return ensureHttps(minioPublicBaseUrl);
    }

    /**
     * Base URL for the /assets/* redirect. Prefers the CDN base (container-scoped, e.g. Front Door)
     * when configured; otherwise falls back to the blob domain + container path.
     */
    public String webAssetsRedirectBase() {
        var cdnBase = settings.azureBlobCdnBaseUrl();
        if (cdnBase != null && !cdnBase.isBlank()) {
            return stripTrailingSlash(ensureHttps(cdnBase)) + "/web-assets";
        }
        return webAssetsPublicBaseUrl() + "/" + multimodalContainer() + "/web-assets";
    }

    /**
     * Where a URL of ours lives in object storage, or null when it is not our storage at all.
     * A browser upload (chat attachment) is handed out either as a container-scoped CDN/Front Door
     * URL (the path is the blob name inside the multimodal container) or as a plain blob-domain URL
     * ({@code https://{account}.blob.core.windows.net/{container}/{blob}}).
     */
    public BlobLocation locate(String url) {
        if (url == null || url.isBlank()) return null;
        var normalized = stripTrailingSlash(url.trim());
        var cdnBase = settings.azureBlobCdnBaseUrl();
        if (cdnBase != null && !cdnBase.isBlank()) {
            var base = stripTrailingSlash(ensureHttps(cdnBase));
            if (normalized.startsWith(base + "/")) {
                return new BlobLocation(multimodalContainer(), normalized.substring(base.length() + 1));
            }
        }
        var marker = "blob.core.windows.net/";
        var index = normalized.indexOf(marker);
        if (index < 0) return null;
        var path = normalized.substring(index + marker.length());
        var slash = path.indexOf('/');
        if (slash <= 0 || slash == path.length() - 1) return null;
        return new BlobLocation(path.substring(0, slash), path.substring(slash + 1));
    }

    private String ensureHttps(String value) {
        if (value == null || value.isBlank()) return value;
        if (value.startsWith("http://") || value.startsWith("https://")) return value;
        return "https://" + value;
    }

    private String stripTrailingSlash(String value) {
        var result = value;
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    public record BlobLocation(String container, String blobName) {
    }

    public static final class Settings {
        public final String provider;
        private final String accountName;
        private final String accountKey;
        private final String publicBaseUrl;
        private final String cdnBaseUrl;

        public Settings(String provider, String accountName, String accountKey, String publicBaseUrl, String cdnBaseUrl) {
            this.provider = provider;
            this.accountName = accountName;
            this.accountKey = accountKey;
            this.publicBaseUrl = publicBaseUrl;
            this.cdnBaseUrl = cdnBaseUrl;
        }

        @Override
        public String toString() {
            return "ObjectStorageServiceResolver.Settings[redacted]";
        }
    }
}
