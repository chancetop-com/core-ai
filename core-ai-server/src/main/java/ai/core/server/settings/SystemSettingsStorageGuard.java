package ai.core.server.settings;

import ai.core.api.server.settings.SystemSettingsRequest;
import ai.core.server.blob.ObjectStorageServiceResolver;
import core.framework.web.exception.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Guards the settings write path against dropping the deployment's object storage.
 *
 * <p>Every save replaces the whole settings document, so a request that omits the storage fields would strip the
 * deployment of its only file store: PostgreSQL rejects inline file content, and every upload tool then fails with
 * "inline file content requires object storage in pg mode". The guard refuses a save that would remove the working
 * store while it is still working, so an unrelated field can never take file storage down with it. A deployment that
 * never had a store keeps accepting edits, and adding one is always allowed.
 *
 * @author core-ai
 */
final class SystemSettingsStorageGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger(SystemSettingsStorageGuard.class);

    static void validate(SystemSettingsService settings, SystemSettingsRequest request) {
        var resolver = settings.storageResolver;
        if (resolver == null || !currentlyResolves(resolver)) return;
        var accountKey = request.azureBlobAccountKey != null && !request.azureBlobAccountKey.isBlank()
                ? request.azureBlobAccountKey.trim()
                : settings.azureBlobAccountKey();
        if (!resolver.canBuild(normalize(request.storageProvider), normalize(request.azureBlobAccountName), accountKey)) {
            throw new BadRequestException("this update would leave the deployment without usable object storage, "
                    + "and PostgreSQL file storage cannot keep inline content; keep the Azure Blob account name and key "
                    + "or configure an available replacement provider in the same request", "OBJECT_STORAGE_REQUIRED");
        }
    }

    private static boolean currentlyResolves(ObjectStorageServiceResolver resolver) {
        try {
            return resolver.resolve() != null;
        } catch (RuntimeException e) {
            LOGGER.warn("cannot read the current object storage configuration, skipping its update guard", e);
            return false;
        }
    }

    private static String normalize(String value) {
        if (value == null) return null;
        var trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private SystemSettingsStorageGuard() {
    }
}
