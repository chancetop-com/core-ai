package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Server-side plugin registry entry. The package itself stays at {@code downloadUrl}; this document
 * pins identity, manifest and digest so a desktop install can verify what it downloads.
 *
 * @author stephen
 */
public class PluginRegistryEntry {
    public String id;

    @NotNull
    public String name;

    @NotNull
    public String version;

    public String description;

    public String vendor;

    public String homepage;

    @NotNull
    public String downloadUrl;

    @NotNull
    public String sha256;

    public Long size;

    @NotNull
    public String manifest;

    public List<String> requiredCapabilities;

    public List<String> optionalCapabilities;

    public List<String> components;

    public String ownerId;

    @NotNull
    public ZonedDateTime createdAt;

    @NotNull
    public ZonedDateTime updatedAt;
}
