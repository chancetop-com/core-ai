package ai.core.server.skillhub;

import ai.core.api.server.skillhub.AlwaysOnSkillListResponse;
import ai.core.api.server.skillhub.AlwaysOnSkillView;
import ai.core.api.server.skillhub.SkillHubDetail;
import ai.core.api.server.skillhub.SkillHubLookupResponse;
import ai.core.api.server.skillhub.SkillHubNamespaceMatch;
import ai.core.api.server.skillhub.SkillHubResourceRef;
import ai.core.api.server.skillhub.SkillHubResourceResponse;
import ai.core.api.server.skillhub.SkillHubSearchResponse;
import ai.core.api.server.skillhub.SkillHubSummary;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.server.domain.SkillTier;
import ai.core.server.skill.SkillArchiveBuilder;
import ai.core.server.skill.SkillBlobStore;
import ai.core.server.skill.SkillResourceLimits;
import ai.core.server.skillhub.SkillCatalogService.CatalogSkill;
import ai.core.server.skillhub.SkillCatalogService.SearchOutcome;
import ai.core.server.skill.SkillStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;

/**
 * Orchestrates Skill Hub operations over the metadata catalog, with content and
 * archive bodies loaded on demand from the store. Read endpoints bump lightweight
 * per-skill counters (fire-and-forget, failures only warn).
 *
 * @author stephen
 */
public class SkillHubService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SkillHubService.class);

    @Inject
    SkillCatalogService catalog;
    @Inject
    SkillHubAccessPolicy accessPolicy;
    @Inject
    SkillStore skillStore;
    @Inject
    SkillArchiveBuilder archiveBuilder;
    @Inject
    SkillBlobStore blobStore;

    public SkillHubSearchResponse search(String query, String namespace, String sourceType, Integer limit) {
        SearchOutcome outcome = catalog.search(query, namespace, sourceType, limit);
        var response = new SkillHubSearchResponse();
        response.namespaces = outcome.namespaces().stream().map(hit -> {
            var view = new SkillHubNamespaceMatch();
            view.namespace = hit.namespace();
            view.matchedCount = hit.matchedCount();
            view.score = hit.score();
            return view;
        }).toList();
        response.skills = outcome.skills().stream().map(hit -> toSummary(hit.skill(), hit.score())).toList();
        return response;
    }

    public SkillHubLookupResponse lookup(String name) {
        var candidates = catalog.lookupByName(name);
        var response = new SkillHubLookupResponse();
        if (candidates.isEmpty()) {
            throw new NotFoundException("skill not found: " + name);
        }
        if (candidates.size() > 1) {
            var listed = candidates.stream().map(CatalogSkill::qualifiedName).toList();
            throw new ConflictException("ambiguous skill name \"" + name + "\", candidates: " + String.join(", ", listed),
                    "AMBIGUOUS_NAME");
        }
        response.candidates = candidates.stream().map(skill -> toSummary(skill, 0)).toList();
        return response;
    }

    public SkillHubDetail show(String namespace, String name) {
        var definition = definition(namespace, name);
        recordShow(definition.id, namespace, name);
        return toDetail(definition);
    }

    public SkillHubResourceResponse resource(String namespace, String name, String path) {
        var definition = definition(namespace, name);
        var resource = findResource(definition, path);
        if (resource == null) {
            throw new NotFoundException("skill resource not found: " + namespace + "/" + name + " path=" + path);
        }
        var response = new SkillHubResourceResponse();
        response.path = resource.path;
        if (resource.storagePath != null) {
            response.kind = "blob";
            if (resource.size == null || resource.size > SkillResourceLimits.MAX_INLINE_RESOURCE_BYTES) {
                throw new BadRequestException("binary resource is too large for the JSON endpoint, use the archive endpoint"
                    + " (core-ai-cli skill pull): " + path);
            }
            var bytes = blobStore.fetch(resource.storagePath);
            response.content = Base64.getEncoder().encodeToString(bytes);
            response.encoding = "base64";
            response.size = bytes.length;
            response.sha256 = resource.sha256 != null ? resource.sha256 : sha256(bytes);
            return response;
        }
        response.kind = "text";
        response.content = resource.content == null ? "" : resource.content;
        response.size = sizeOf(resource);
        response.sha256 = shaOf(resource);
        return response;
    }

    public ArchiveBundle archive(String namespace, String name) {
        var definition = definition(namespace, name);
        byte[] bytes = archiveBuilder.build(definition);
        recordPull(definition.id, namespace, name);
        return new ArchiveBundle(definition, bytes);
    }

    public AlwaysOnSkillListResponse alwaysOn() {
        var skills = skillStore.listByTier(SkillTier.ALWAYS_ON).stream()
            .filter(accessPolicy::canView)
            .sorted(Comparator.comparing(skill -> skill.qualifiedName))
            .map(def -> {
                var view = new AlwaysOnSkillView();
                view.id = def.id;
                view.qualifiedName = def.qualifiedName;
                view.description = def.description;
                view.digest = def.digest;
                return view;
            })
            .toList();
        var response = new AlwaysOnSkillListResponse();
        response.skills = skills;
        return response;
    }

    private SkillDefinition definition(String namespace, String name) {
        var entry = catalog.find(namespace, name);
        SkillDefinition definition;
        if (entry != null) {
            definition = skillStore.get(entry.id())
                    .orElseThrow(() -> new NotFoundException("skill not found: " + namespace + "/" + name));
        } else {
            definition = skillStore.findAliasSkillId(namespace + "/" + name).flatMap(skillStore::get)
                    .orElseThrow(() -> new NotFoundException("skill not found: " + namespace + "/" + name));
        }
        if (!accessPolicy.canView(definition)) {
            throw new ForbiddenException("skill is not accessible: " + namespace + "/" + name);
        }
        return definition;
    }

    private SkillResource findResource(SkillDefinition definition, String path) {
        if (definition.resources == null || path == null) return null;
        for (var resource : definition.resources) {
            if (path.equals(resource.path)) return resource;
        }
        return null;
    }

    private SkillHubDetail toDetail(SkillDefinition def) {
        var view = new SkillHubDetail();
        view.id = def.id;
        view.qualifiedName = def.qualifiedName;
        view.namespace = def.namespace;
        view.name = def.name;
        view.description = def.description;
        view.sourceType = def.sourceType != null ? def.sourceType.name().toLowerCase(java.util.Locale.ROOT) : null;
        view.digest = def.digest;
        view.allowedTools = def.allowedTools;
        view.uiEvents = def.uiEvents;
        view.metadata = def.metadata;
        view.content = def.content;
        view.updatedAt = def.updatedAt;
        if (def.resources != null) {
            view.resources = def.resources.stream().map(resource -> {
                var ref = new SkillHubResourceRef();
                ref.path = resource.path;
                ref.kind = resource.storagePath != null ? "blob" : "text";
                ref.size = sizeOf(resource);
                ref.sha256 = shaOf(resource);
                return ref;
            }).toList();
        }
        return view;
    }

    /** Size and hash come from the stored metadata; legacy inline rows are computed on the fly. */
    private Integer sizeOf(SkillResource resource) {
        if (resource.size != null) return Math.toIntExact(resource.size);
        return resource.content == null ? 0 : resource.content.getBytes(StandardCharsets.UTF_8).length;
    }

    private String shaOf(SkillResource resource) {
        if (resource.sha256 != null) return resource.sha256;
        return sha256(resource.content == null ? "" : resource.content);
    }

    private SkillHubSummary toSummary(CatalogSkill skill, int score) {
        var view = new SkillHubSummary();
        view.id = skill.id();
        view.qualifiedName = skill.qualifiedName();
        view.namespace = skill.namespace();
        view.name = skill.name();
        view.description = skill.description();
        view.sourceType = skill.sourceType();
        view.digest = skill.digest();
        view.resourceCount = skill.resourcePaths().size();
        view.score = score;
        view.updatedAt = skill.updatedAt();
        return view;
    }

    private void recordShow(String skillId, String namespace, String name) {
        try {
            skillStore.recordShowById(skillId);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to record skill show, qualifiedName={}/{}", namespace, name, e);
        }
    }

    private void recordPull(String id, String namespace, String name) {
        try {
            skillStore.recordPull(id);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to record skill pull, qualifiedName={}/{}", namespace, name, e);
        }
    }

    private String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private String sha256(byte[] value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public record ArchiveBundle(SkillDefinition definition, byte[] bytes) {
    }
}
