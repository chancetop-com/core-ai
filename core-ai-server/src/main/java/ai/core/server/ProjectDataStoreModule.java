package ai.core.server;

import ai.core.server.project.PgProjectAttributionRepository;
import ai.core.server.project.PgProjectEventStore;
import ai.core.server.project.PgProjectReportDraftStore;
import ai.core.server.project.PgProjectStatsStore;
import ai.core.server.project.PgProjectStore;
import ai.core.server.project.PgProjectSubjectStore;
import ai.core.server.project.PgProjectTargetScanRepository;
import ai.core.server.project.ProjectStore;
import ai.core.server.project.ProjectAttributionRepository;
import ai.core.server.project.ProjectEventStore;
import ai.core.server.project.ProjectReportDraftStore;
import ai.core.server.project.ProjectStatsStore;
import ai.core.server.project.ProjectSubjectStore;
import ai.core.server.project.ProjectTargetScanRepository;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class ProjectDataStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(ProjectStore.class, bind(PgProjectStore.class));
        bind(ProjectSubjectStore.class, bind(PgProjectSubjectStore.class));
        bind(ProjectEventStore.class, bind(PgProjectEventStore.class));
        bind(ProjectAttributionRepository.class, bind(PgProjectAttributionRepository.class));
        bind(ProjectTargetScanRepository.class, bind(PgProjectTargetScanRepository.class));
        bind(ProjectReportDraftStore.class, bind(PgProjectReportDraftStore.class));
        bind(ProjectStatsStore.class, bind(PgProjectStatsStore.class));
    }
}
