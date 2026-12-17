package ai.core.server;

import ai.core.api.server.evaluation.EvaluationWebService;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.grading.EvalGraderRegistry;
import ai.core.server.evaluation.grading.model.EvalDecisionJudgeGateway;
import ai.core.server.evaluation.service.EvalAgentRunGateway;
import ai.core.server.evaluation.service.EvalComparator;
import ai.core.server.evaluation.service.EvalDatasetImporter;
import ai.core.server.evaluation.service.EvalDatasetParser;
import ai.core.server.evaluation.service.EvalFromRunsImporter;
import ai.core.server.evaluation.service.EvalGraderCatalogService;
import ai.core.server.evaluation.service.EvalGradingExecutor;
import ai.core.server.evaluation.service.EvalGraderSuiteService;
import ai.core.server.evaluation.service.EvalRegradeService;
import ai.core.server.evaluation.service.EvalReportBuilder;
import ai.core.server.evaluation.service.EvalRunService;
import ai.core.server.evaluation.service.EvalSchedulerJob;
import ai.core.server.evaluation.service.EvalSnapshotBuilder;
import ai.core.server.evaluation.service.EvalSpecService;
import ai.core.server.evaluation.service.EvalTrialExecutor;
import ai.core.server.evaluation.service.EvaluationService;
import ai.core.server.evaluation.simulator.EvalUserSimulator;
import ai.core.server.evaluation.store.EvalAuditStore;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.server.evaluation.store.PgEvalAuditStore;
import ai.core.server.evaluation.store.PgEvalRunStore;
import ai.core.server.evaluation.store.PgEvaluationStore;
import ai.core.server.web.EvaluationWebServiceImpl;
import core.framework.module.Module;

import java.time.Duration;

/**
 * Offline agent evaluation on the PostgreSQL store.
 *
 * @author stephen
 */
public class EvaluationModule extends Module {
    @Override
    protected void initialize() {
        bind(EvaluationStore.class, bind(PgEvaluationStore.class));
        bind(EvalRunStore.class, bind(PgEvalRunStore.class));
        bind(EvalAuditStore.class, bind(PgEvalAuditStore.class));
        bind(EvalDatasetParser.class);
        var judgeGateway = bind(EvalDecisionJudgeGateway.class);
        bind(EvalGraderRegistry.class, new EvalGraderRegistry(judgeGateway));
        bind(EvalGraderEngine.class);
        bind(EvalGraderCatalogService.class);
        bind(EvalDatasetImporter.class);
        bind(EvalFromRunsImporter.class);
        bind(EvalGraderSuiteService.class);
        bind(EvalSpecService.class);
        bind(EvalSnapshotBuilder.class);
        bind(EvalReportBuilder.class);
        bind(EvalComparator.class);
        bind(EvaluationService.class);
        bind(EvalAgentRunGateway.class);
        bind(EvalRunService.class);
        bind(EvalRegradeService.class);
        bind(EvalUserSimulator.class);
        bind(EvalTrialExecutor.class);
        bind(EvalGradingExecutor.class);
        schedule().fixedRate("evaluation-trial-scheduler", bind(EvalSchedulerJob.class), Duration.ofSeconds(2));
        api().service(EvaluationWebService.class, bind(EvaluationWebServiceImpl.class));
    }
}
