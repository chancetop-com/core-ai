package ai.core.server.skill;

import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillRepoConfig;
import ai.core.server.domain.SkillSourceType;
import ai.core.server.skill.quality.SkillQualityGate;
import ai.core.server.skill.quality.SkillQualityGateException;
import ai.core.server.skill.quality.SkillQualityReport;
import ai.core.skill.SkillMetadata;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SkillServiceTest {
    private static final String REPO_URL = "https://github.com/wuyoscar/GPT-Image2-Skill";

    @Test
    void repoRegistrationUsesInjectedSkillCollection() {
        var service = new SkillService();
        service.skillStore = skillStore();

        assertEquals("nextlevelbuilder", service.extractRepoOwner("https://github.com/nextlevelbuilder/ui-ux-pro-max-skill"));
    }

    @Test
    void listAppliesDbPagingWithoutInMemoryFilters() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;

        var matchingName = skill("1", "Admin", "seo-audit", null);
        when(skillStore.list(null, null, 20, 10)).thenReturn(List.of(matchingName));

        var result = service.list(null, null, null, null, 20, 10);

        assertEquals(List.of(matchingName), result);
        verify(skillStore).list(null, null, 20, 10);
    }

    @Test
    void listFiltersAndPagesQueryInMemory() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;

        var matchingName = skill("1", "Admin", "seo-audit", null);
        var notMatching = skill("2", "Admin", "prompt-pack", "Prompt templates");
        var matchingDescription = skill("3", "Admin", "content-helper", "Run SEO audit checks");
        when(skillStore.list(null, null, null, null)).thenReturn(List.of(matchingName, notMatching, matchingDescription));

        var result = service.list(null, null, "audit", null, 1, 1);

        assertEquals(List.of(matchingDescription), result);
        verify(skillStore).list(null, null, null, null);
    }

    @Test
    void listFiltersCreatorInMemory() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;

        var matchingCreator = skill("1", "Admin", "seo-audit", null);
        matchingCreator.userId = "alice@example.com";
        var notMatching = skill("2", "Admin", "prompt-pack", null);
        notMatching.userId = "bob@example.com";
        when(skillStore.list(null, null, null, null)).thenReturn(List.of(matchingCreator, notMatching));

        var result = service.list(null, "ali", null, null, 0, 10);

        assertEquals(List.of(matchingCreator), result);
        verify(skillStore).list(null, null, null, null);
    }

    @Test
    void countFiltersQueryInMemory() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;

        var matchingName = skill("1", "Admin", "seo-audit", null);
        var notMatching = skill("2", "Admin", "prompt-pack", "Prompt templates");
        var matchingTool = skill("3", "Admin", "content-helper", null);
        matchingTool.allowedTools = List.of("audit-tool");
        var matchingMetadata = skill("4", "Admin", "report-helper", null);
        matchingMetadata.metadata = Map.of("category", "audit");
        when(skillStore.listSummaries(null, null, null, null)).thenReturn(List.of(matchingName, notMatching, matchingTool, matchingMetadata));

        var result = service.count(null, null, "audit", "metadata");

        assertEquals(3, result);
        verify(skillStore).listSummaries(null, null, null, null);
        verify(skillStore, never()).count(any(), any());
    }

    @Test
    void defaultQuerySearchesNameAndDescriptionOnly() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;

        var matchingDescription = skill("1", "Admin", "content-helper", "Run SEO audit checks");
        var metadataOnly = skill("2", "Admin", "prompt-pack", null);
        metadataOnly.allowedTools = List.of("audit-tool");
        when(skillStore.list(null, null, null, null)).thenReturn(List.of(matchingDescription, metadataOnly));

        var result = service.list(null, null, "audit", null, 0, 10);

        assertEquals(List.of(matchingDescription), result);
    }

    @Test
    void contentSearchSearchesSkillMdContentOnly() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;

        var contentMatch = skill("1", "Admin", "review-helper", "Review pull requests");
        contentMatch.content = "Use this skill when auditing database migrations.";
        var descriptionMatch = skill("2", "Admin", "db-helper", "Audit database migrations");
        when(skillStore.list(null, null, null, null)).thenReturn(List.of(contentMatch, descriptionMatch));

        var result = service.list(null, null, "auditing", "content", 0, 10);

        assertEquals(List.of(contentMatch), result);
    }

    @Test
    void getThrowsNotFoundForMissingSkill() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;
        when(skillStore.get("missing")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.get("missing"));
    }

    @Test
    void resolveAccessibleSkillsAllowsExistingSkillForItsOwner() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;
        var owned = skill("skill-1", "Admin", "seo-audit", null);
        owned.userId = "caller-1";
        when(skillStore.get("skill-1")).thenReturn(Optional.of(owned));

        var result = service.resolveAccessibleSkills(List.of("skill-1"), "caller-1");

        assertEquals(List.of("Admin/seo-audit"),
                result.stream().map(SkillMetadata::getQualifiedName).toList());
    }

    @Test
    void resolveAccessibleSkillsAllowsExistingSkillAcrossUsersAndWithoutCaller() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;
        var foreign = skill("foreign", "Admin", "seo-audit", null);
        foreign.userId = "owner-1";
        when(skillStore.get("foreign")).thenReturn(Optional.of(foreign));

        var crossUser = service.resolveAccessibleSkills(List.of("foreign"), "caller-1");
        var callerless = service.resolveAccessibleSkills(List.of("foreign"), null);

        assertEquals(List.of("Admin/seo-audit"),
                crossUser.stream().map(SkillMetadata::getQualifiedName).toList());
        assertEquals(List.of("Admin/seo-audit"),
                callerless.stream().map(SkillMetadata::getQualifiedName).toList());
    }

    @Test
    void resolveAccessibleSkillsStillRejectsUnknownSkill() {
        var service = new SkillService();
        var skillStore = skillStore();
        service.skillStore = skillStore;
        when(skillStore.get("missing")).thenReturn(Optional.empty());

        var error = assertThrows(ForbiddenException.class,
                () -> service.resolveAccessibleSkills(List.of("missing"), "caller-1"));

        assertEquals("skill is unavailable", error.getMessage());
    }

    @Test
    void scheduledSyncSkipsTheCloneWhenTheRemoteCommitIsUnchanged() throws Exception {
        var skillStore = skillStore();
        var entity = repoSkill("abc123");
        when(skillStore.get("repo-1")).thenReturn(Optional.of(entity));
        var manager = spy(manager(skillStore));
        doReturn("abc123").when(manager).remoteHead(REPO_URL, "main");
        var service = service(manager, skillStore);

        var result = service.syncFromRepoIfChanged("repo-1");

        assertSame(entity, result);
        verify(manager, never()).cloneRepo(anyString(), anyString(), any());
        verify(skillStore, never()).replace(any());
        verify(skillStore, never()).replaceIfRevision(any(), anyInt());
    }

    @Test
    void scheduledSyncSkipsTheCloneWhenTheRemoteCommitWasPermanentlyRejected() throws Exception {
        var skillStore = skillStore();
        var entity = repoSkill("abc123");
        entity.repoConfig.lastRejectedCommitHash = "bad999";
        entity.repoConfig.lastSyncStatus = SkillRepoSyncHelper.STATUS_REJECTED;
        when(skillStore.get("repo-1")).thenReturn(Optional.of(entity));
        var manager = spy(manager(skillStore));
        doReturn("bad999").when(manager).remoteHead(REPO_URL, "main");
        var service = service(manager, skillStore);

        var result = service.syncFromRepoIfChanged("repo-1");

        assertSame(entity, result);
        verify(manager, never()).cloneRepo(anyString(), anyString(), any());
        verify(skillStore, never()).replace(any());
        verify(skillStore, never()).replaceIfRevision(any(), anyInt());
    }

    @Test
    void scheduledSyncClonesWhenTheRemoteCommitMoved() throws Exception {
        var skillStore = skillStore();
        var entity = repoSkill("abc123");
        when(skillStore.get("repo-1")).thenReturn(Optional.of(entity));
        var manager = spy(manager(skillStore));
        doReturn("def456").when(manager).remoteHead(REPO_URL, "main");
        doNothing().when(manager).cloneRepo(anyString(), anyString(), any());
        var service = service(manager, skillStore);

        var error = assertThrows(RuntimeException.class, () -> service.syncFromRepoIfChanged("repo-1"));

        assertEquals("skill not found in repo after sync, name=gpt-image", error.getMessage());
        verify(manager).cloneRepo(eq(REPO_URL), eq("main"), any());
    }

    @Test
    void manualSyncClonesWithoutAskingTheRemote() throws Exception {
        var skillStore = skillStore();
        var entity = repoSkill("abc123");
        when(skillStore.get("repo-1")).thenReturn(Optional.of(entity));
        var manager = spy(manager(skillStore));
        doReturn("abc123").when(manager).remoteHead(anyString(), anyString());
        doNothing().when(manager).cloneRepo(anyString(), anyString(), any());
        var service = service(manager, skillStore);

        assertThrows(RuntimeException.class, () -> service.syncFromRepo("repo-1"));

        verify(manager).cloneRepo(eq(REPO_URL), eq("main"), any());
        verify(manager, never()).remoteHead(anyString(), anyString());
    }

    @Test
    void syncRejectsSkillsThatDoNotComeFromARepo() {
        var skillStore = skillStore();
        var uploaded = skill("upload-1", "Admin", "seo-audit", null);
        when(skillStore.get("upload-1")).thenReturn(Optional.of(uploaded));

        var service = service(manager(skillStore), skillStore);

        assertThrows(RuntimeException.class, () -> service.syncFromRepoIfChanged("upload-1"));
    }

    @Test
    void checkQualitySendsTheUnsavedDraftWithoutWriting() {
        var skillStore = skillStore();
        var entity = skill("1", "Admin", "review", "desc");
        entity.content = "---\nname: review\ndescription: desc\n---\n";
        entity.directoryName = "review";
        entity.revision = 1;
        when(skillStore.get("1")).thenReturn(Optional.of(entity));
        var publishService = mock(SkillPublishService.class);
        var report = new SkillQualityReport();
        when(publishService.checkUpdate(any(), any(), any(), any(), any())).thenReturn(report);
        var service = new SkillService();
        service.skillStore = skillStore;
        service.blobStore = mock(SkillBlobStore.class);
        service.publishService = publishService;
        var draft = "---\nname: review\ndescription: desc\n---\n## Draft workflow\n";

        var result = service.checkQuality("1", "desc", draft, null, null);

        assertSame(report, result);
        verify(publishService).checkUpdate(eq(entity), eq("desc"), eq(draft), isNull(), isNull());
        verify(skillStore, never()).replace(any());
        verify(skillStore, never()).replaceIfRevision(any(), anyInt());
    }

    @Test
    void uploadRejectsSkillThatFailsQualityGateBeforeWriting() {
        var skillStore = skillStore();
        when(skillStore.findByQualifiedName("Admin/demo")).thenReturn(Optional.empty());
        var blobStore = mock(SkillBlobStore.class);
        var service = new SkillService();
        service.skillStore = skillStore;
        service.blobStore = blobStore;
        service.publishService = publishService(skillStore, blobStore);
        var content = "---\nname: demo\ndescription: demo\n---\n";

        var error = assertThrows(SkillQualityGateException.class,
            () -> service.upload("u1", "Admin", "demo", content.getBytes(StandardCharsets.UTF_8), null));

        assertEquals(SkillQualityGateException.REJECTED, error.errorCode());
        verify(skillStore, never()).insert(any());
        verify(skillStore, never()).insertIfAbsent(any());
        verify(blobStore, never()).put(anyString(), anyString(), any(byte[].class));
    }

    @Test
    void updateRejectsInvalidContentBeforeWriting() {
        var skillStore = skillStore();
        var entity = skill("1", "Admin", "review", "desc");
        entity.content = "---\nname: review\ndescription: demo\n---\n";
        entity.directoryName = "review";
        entity.revision = 1;
        when(skillStore.get("1")).thenReturn(Optional.of(entity));
        var blobStore = mock(SkillBlobStore.class);
        var service = new SkillService();
        service.skillStore = skillStore;
        service.blobStore = blobStore;
        service.publishService = publishService(skillStore, blobStore);

        assertThrows(SkillQualityGateException.class,
            () -> service.update("1", null, null, null, null));

        verify(skillStore, never()).replace(any());
        verify(skillStore, never()).replaceIfRevision(any(), anyInt());
    }

    @Test
    void updateRejectsKeepForUnknownResource() {
        var skillStore = skillStore();
        var entity = skill("1", "Admin", "review", "desc");
        when(skillStore.get("1")).thenReturn(Optional.of(entity));
        var blobStore = mock(SkillBlobStore.class);
        var service = new SkillService();
        service.skillStore = skillStore;
        service.blobStore = blobStore;
        service.publishService = publishService(skillStore, blobStore);

        var error = assertThrows(BadRequestException.class, () -> service.update("1", null, null, null,
                List.of(new SkillResourceUpdate("missing.md", true, null))));

        assertTrue(error.getMessage().contains("missing.md"));
        verify(skillStore, never()).replace(any());
        verify(skillStore, never()).replaceIfRevision(any(), anyInt());
    }

    private SkillPublishService publishService(SkillStore store, SkillBlobStore blobStore) {
        var publishService = new SkillPublishService();
        publishService.skillStore = store;
        publishService.blobStore = blobStore;
        publishService.gate = new SkillQualityGate();
        return publishService;
    }

    private SkillStore skillStore() {
        return mock(SkillStore.class);
    }

    private SkillRepoManager manager(SkillStore skillStore) {
        return new SkillRepoManager(skillStore, mock(SkillBlobStore.class));
    }

    private SkillService service(SkillRepoManager manager, SkillStore skillStore) {
        var service = new SkillService() {
            @Override
            SkillRepoManager repoManager() {
                return manager;
            }
        };
        service.skillStore = skillStore;
        return service;
    }

    private SkillDefinition repoSkill(String lastCommitHash) {
        var skill = skill("repo-1", "wuyoscar", "gpt-image", "Generate images");
        skill.sourceType = SkillSourceType.REPO;
        var config = new SkillRepoConfig();
        config.repoUrl = REPO_URL;
        config.branch = "main";
        config.skillPath = "skills/gpt-image";
        config.lastCommitHash = lastCommitHash;
        skill.repoConfig = config;
        return skill;
    }

    private SkillDefinition skill(String id, String namespace, String name, String description) {
        var skill = new SkillDefinition();
        skill.id = id;
        skill.namespace = namespace;
        skill.name = name;
        skill.qualifiedName = namespace + "/" + name;
        skill.description = description;
        skill.sourceType = SkillSourceType.UPLOAD;
        skill.userId = namespace.toLowerCase(Locale.ROOT) + "@example.com";
        return skill;
    }
}
