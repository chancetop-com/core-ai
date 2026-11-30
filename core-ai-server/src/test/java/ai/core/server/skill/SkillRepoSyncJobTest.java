package ai.core.server.skill;

import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillRepoConfig;
import ai.core.server.domain.SkillSourceType;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.skill.quality.SkillQualityGateException;
import ai.core.server.skill.quality.SkillQualityReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SkillRepoSyncJobTest {
    private static final String REPO_URL = "https://github.com/wuyoscar/GPT-Image2-Skill";

    @Test
    void syncsRepoSkillsAndDefersARepoThatKeepsFailing() {
        var skillStore = mock(SkillStore.class);
        when(skillStore.listBySourceType(SkillSourceType.REPO)).thenReturn(List.of(repoSkill()));
        var service = mock(SkillService.class);
        when(service.syncFromRepoIfChanged("repo-1")).thenThrow(new RuntimeException("cannot read remote head"));
        // interval 0 keeps every tick due so the backoff behavior is isolated from the interval throttle
        var job = job(service, skillStore, settingsService(true, 0));

        job.execute(null);
        job.execute(null);

        verify(service, times(2)).sweepStaleRepoTempDirs();
        verify(service, times(1)).syncFromRepoIfChanged("repo-1");
    }

    @Test
    void syncsEveryRepoSkillInTheCatalog() {
        var skillStore = mock(SkillStore.class);
        when(skillStore.listBySourceType(SkillSourceType.REPO)).thenReturn(List.of(repoSkill(), repoSkill("repo-2")));
        var service = mock(SkillService.class);
        var job = job(service, skillStore, settingsService(true, 30));

        job.execute(null);

        verify(service).syncFromRepoIfChanged("repo-1");
        verify(service).syncFromRepoIfChanged("repo-2");
    }

    @Test
    void scheduledSyncStopsWhenDisabledButTempDirHousekeepingContinues() {
        var skillStore = mock(SkillStore.class);
        var service = mock(SkillService.class);
        var job = job(service, skillStore, settingsService(false, 30));

        job.execute(null);

        verify(service, times(1)).sweepStaleRepoTempDirs();
        verify(service, never()).syncFromRepoIfChanged(any());
        verify(skillStore, never()).listBySourceType(any());
    }

    @Test
    void waitsForTheConfiguredIntervalBetweenSweeps() {
        var skillStore = mock(SkillStore.class);
        when(skillStore.listBySourceType(SkillSourceType.REPO)).thenReturn(List.of(repoSkill()));
        var service = mock(SkillService.class);
        var job = job(service, skillStore, settingsService(true, 30));

        job.execute(null);
        job.execute(null);

        verify(service, times(1)).syncFromRepoIfChanged("repo-1");
    }

    @Test
    void qualityRejectionIsolatesBadSkillWithoutBackingOffSiblingInSameRepo() {
        var skillStore = mock(SkillStore.class);
        when(skillStore.listBySourceType(SkillSourceType.REPO)).thenReturn(List.of(repoSkill("bad-skill"), repoSkill("good-skill")));
        var service = mock(SkillService.class);
        var report = new SkillQualityReport();
        when(service.syncFromRepoIfChanged("bad-skill")).thenThrow(SkillQualityGateException.rejected(report));
        var job = job(service, skillStore, settingsService(true, 0));

        job.execute(null);

        verify(service, times(1)).syncFromRepoIfChanged("bad-skill");
        verify(service, times(1)).syncFromRepoIfChanged("good-skill");
    }

    private SkillRepoSyncJob job(SkillService service, SkillStore skillStore, SystemSettingsService settings) {
        var job = new SkillRepoSyncJob();
        job.skillService = service;
        job.skillStore = skillStore;
        job.systemSettingsService = settings;
        return job;
    }

    private SystemSettingsService settingsService(boolean enabled, int intervalMinutes) {
        var settings = mock(SystemSettingsService.class);
        when(settings.skillRepoSyncEnabled()).thenReturn(enabled);
        when(settings.skillRepoSyncIntervalMinutes()).thenReturn(intervalMinutes);
        return settings;
    }

    private SkillDefinition repoSkill() {
        return repoSkill("repo-1");
    }

    private SkillDefinition repoSkill(String id) {
        var skill = new SkillDefinition();
        skill.id = id;
        skill.namespace = "wuyoscar";
        skill.name = "gpt-image";
        skill.qualifiedName = "wuyoscar/gpt-image";
        skill.sourceType = SkillSourceType.REPO;
        skill.userId = "admin@example.com";
        var config = new SkillRepoConfig();
        config.repoUrl = REPO_URL;
        config.branch = "main";
        skill.repoConfig = config;
        return skill;
    }
}
