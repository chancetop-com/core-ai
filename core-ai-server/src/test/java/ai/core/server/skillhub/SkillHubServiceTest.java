package ai.core.server.skillhub;

import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.server.domain.SkillSourceType;
import ai.core.server.domain.SkillTier;
import ai.core.server.skill.SkillArchiveBuilder;
import ai.core.server.skill.SkillBlobStore;
import ai.core.server.skill.SkillStore;
import ai.core.server.skillhub.SkillCatalogService.CatalogSkill;
import ai.core.server.skillhub.SkillCatalogService.ScoredSkill;
import ai.core.server.skillhub.SkillCatalogService.SearchOutcome;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SkillHubServiceTest {
    private SkillCatalogService catalog;
    private SkillStore skillStore;
    private SkillBlobStore blobStore;
    private SkillHubService hubService;

    @BeforeEach
    void setUp() {
        catalog = mock(SkillCatalogService.class);
        skillStore = mock(SkillStore.class);
        blobStore = mock(SkillBlobStore.class);
        hubService = new SkillHubService();
        hubService.catalog = catalog;
        hubService.accessPolicy = new SkillHubAccessPolicy();
        hubService.skillStore = skillStore;
        hubService.archiveBuilder = new SkillArchiveBuilder();
        hubService.blobStore = blobStore;
    }

    @Test
    void searchMapsTwoLevelOutcome() {
        var skill = catalogSkill("stephen", "code-review");
        when(catalog.search("review", null, null, null)).thenReturn(
                new SearchOutcome(List.of(new SkillCatalogService.NamespaceSearchHit("stephen", 0, 1)),
                        List.of(new ScoredSkill(skill, 12))));

        var response = hubService.search("review", null, null, null);

        assertEquals(1, response.skills.size());
        var summary = response.skills.getFirst();
        assertEquals("stephen/code-review", summary.qualifiedName);
        assertEquals("id-1", summary.id);
        assertEquals("digest-1", summary.digest);
        assertEquals(2, summary.resourceCount);
        assertEquals(12, summary.score);
        assertEquals("stephen", response.namespaces.getFirst().namespace);
        assertEquals(1, response.namespaces.getFirst().matchedCount);
        String json = JsonUtil.toJson(response);
        assertFalse(json.contains("user_id"), "hub responses never expose user_id");
        assertFalse(json.contains("repo_config"), "hub responses never expose repo_config");
    }

    @Test
    void lookupReturnsSingleCandidate() {
        when(catalog.lookupByName("code-review")).thenReturn(List.of(catalogSkill("stephen", "code-review")));

        var response = hubService.lookup("code-review");

        assertEquals(1, response.candidates.size());
        assertEquals("stephen/code-review", response.candidates.getFirst().qualifiedName);
    }

    @Test
    void lookupThrowsWhenUnknownOrAmbiguous() {
        when(catalog.lookupByName("missing")).thenReturn(List.of());
        assertThrows(NotFoundException.class, () -> hubService.lookup("missing"));

        when(catalog.lookupByName("code-review")).thenReturn(List.of(
                catalogSkill("stephen", "code-review"), catalogSkill("anthropics", "code-review")));
        var error = assertThrows(ConflictException.class, () -> hubService.lookup("code-review"));
        assertTrue(error.getMessage().contains("stephen/code-review"));
    }

    @Test
    void showReturnsDetailWithoutResourceContentAndRecordsShow() {
        var def = definition("stephen", "code-review");
        def.content = "# Code review";
        def.resources = List.of(resource("references/style.md", "style body"));
        when(catalog.find("stephen", "code-review")).thenReturn(catalogSkill("stephen", "code-review"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));

        var detail = hubService.show("stephen", "code-review");

        assertEquals("# Code review", detail.content);
        assertEquals(1, detail.resources.size());
        assertEquals("references/style.md", detail.resources.getFirst().path);
        assertEquals("text", detail.resources.getFirst().kind);
        assertEquals("style body".getBytes(StandardCharsets.UTF_8).length, detail.resources.getFirst().size);
        assertNotNull(detail.resources.getFirst().sha256);
        verify(skillStore).recordShowById("id-1");
    }

    @Test
    void showExposesDeclaredUiEvents() {
        var def = definition("stephen", "code-review");
        def.uiEvents = List.of("show_campaign_setup");
        when(catalog.find("stephen", "code-review")).thenReturn(catalogSkill("stephen", "code-review"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));

        var detail = hubService.show("stephen", "code-review");

        assertEquals(List.of("show_campaign_setup"), detail.uiEvents);
    }

    @Test
    void showResolvesOldQualifiedNameThroughAlias() {
        var def = definition("platform", "code-review");
        when(catalog.find("alice", "code-review")).thenReturn(null);
        when(skillStore.findAliasSkillId("alice/code-review")).thenReturn(Optional.of("id-1"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));

        var detail = hubService.show("alice", "code-review");

        assertEquals("platform/code-review", detail.qualifiedName);
        verify(skillStore).recordShowById("id-1");
    }

    @Test
    void showUsesStoredMetadataAndKindForBlobResources() {
        var def = definition("stephen", "code-review");
        def.content = "# Code review";
        var blob = new SkillResource();
        blob.path = "canvas-fonts/font.ttf";
        blob.storagePath = "artifacts/skills/id-1/resources/abc";
        blob.size = 46_443L;
        blob.sha256 = "hash-1";
        def.resources = List.of(blob);
        when(catalog.find("stephen", "code-review")).thenReturn(catalogSkill("stephen", "code-review"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));

        var detail = hubService.show("stephen", "code-review");

        assertEquals("blob", detail.resources.getFirst().kind);
        assertEquals(46443, detail.resources.getFirst().size);
        assertEquals("hash-1", detail.resources.getFirst().sha256);
    }

    @Test
    void resourceReturnsOnlyRegisteredPaths() {
        var def = definition("stephen", "code-review");
        def.content = "# Code review";
        def.resources = List.of(resource("references/style.md", "style body"));
        when(catalog.find("stephen", "code-review")).thenReturn(catalogSkill("stephen", "code-review"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));

        var response = hubService.resource("stephen", "code-review", "references/style.md");
        assertEquals("style body", response.content);
        assertEquals("text", response.kind);
        assertNull(response.encoding);
        assertEquals(10, response.size);
        assertNotNull(response.sha256);

        assertThrows(NotFoundException.class, () -> hubService.resource("stephen", "code-review", "../SKILL.md"));
        assertThrows(NotFoundException.class, () -> hubService.resource("stephen", "code-review", "references/other.md"));
    }

    @Test
    void resourceReturnsBase64ForSmallBlobResources() {
        var def = definition("stephen", "code-review");
        var blob = new SkillResource();
        blob.path = "canvas-fonts/font.ttf";
        blob.storagePath = "artifacts/skills/id-1/resources/abc";
        blob.size = 4L;
        def.resources = List.of(blob);
        when(catalog.find("stephen", "code-review")).thenReturn(catalogSkill("stephen", "code-review"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));
        var bytes = new byte[]{1, 2, 3, 4};
        when(blobStore.fetch("artifacts/skills/id-1/resources/abc")).thenReturn(bytes);

        var response = hubService.resource("stephen", "code-review", "canvas-fonts/font.ttf");

        assertEquals("blob", response.kind);
        assertEquals("base64", response.encoding);
        assertEquals(Base64.getEncoder().encodeToString(bytes), response.content);
        assertEquals(4, response.size);
    }

    @Test
    void resourceRejectsLargeBlobResourcesWithArchiveGuidance() {
        var def = definition("stephen", "code-review");
        var blob = new SkillResource();
        blob.path = "canvas-fonts/font.ttf";
        blob.storagePath = "artifacts/skills/id-1/resources/abc";
        blob.size = 2 * 1024 * 1024L;
        def.resources = List.of(blob);
        when(catalog.find("stephen", "code-review")).thenReturn(catalogSkill("stephen", "code-review"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));

        var error = assertThrows(BadRequestException.class,
                () -> hubService.resource("stephen", "code-review", "canvas-fonts/font.ttf"));

        assertTrue(error.getMessage().contains("archive"));
    }

    @Test
    void archiveBuildsZipAndRecordsPull() {
        var def = definition("stephen", "code-review");
        def.content = "# Code review";
        def.digest = "digest-1";
        when(catalog.find("stephen", "code-review")).thenReturn(catalogSkill("stephen", "code-review"));
        when(skillStore.get("id-1")).thenReturn(Optional.of(def));

        var bundle = hubService.archive("stephen", "code-review");

        assertNotNull(bundle.bytes());
        assertTrue(bundle.bytes().length > 0);
        assertEquals("digest-1", bundle.definition().digest);
        verify(skillStore).recordPull("id-1");
    }

    @Test
    void missingSkillIsNotFound() {
        when(catalog.find("stephen", "missing")).thenReturn(null);
        assertThrows(NotFoundException.class, () -> hubService.show("stephen", "missing"));
        assertThrows(NotFoundException.class, () -> hubService.archive("stephen", "missing"));
    }

    private CatalogSkill catalogSkill(String namespace, String name) {
        return new CatalogSkill("id-1", namespace, name, namespace + "/" + name,
                "desc", "upload", SkillTier.DOMAIN, List.of("web_search"), Map.of("vendor", "anthropic"),
                "digest-1", List.of("references/a.md", "scripts/run.sh"), ZonedDateTime.now());
    }

    private SkillDefinition definition(String namespace, String name) {
        var def = new SkillDefinition();
        def.id = "id-1";
        def.namespace = namespace;
        def.name = name;
        def.qualifiedName = namespace + "/" + name;
        def.description = "desc";
        def.sourceType = SkillSourceType.UPLOAD;
        def.userId = "u1";
        def.createdAt = ZonedDateTime.now();
        def.updatedAt = ZonedDateTime.now();
        return def;
    }

    private SkillResource resource(String path, String content) {
        var resource = new SkillResource();
        resource.path = path;
        resource.content = content;
        return resource;
    }
}
