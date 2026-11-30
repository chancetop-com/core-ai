package ai.core.server;

import ai.core.server.workflow.PgWorkflowDefinitionStore;
import ai.core.server.workflow.PgWorkflowNodeRunStore;
import ai.core.server.workflow.PgWorkflowRunStore;
import ai.core.server.workflow.PgWorkflowVersionStore;
import ai.core.server.workflow.WorkflowDefinitionStore;
import ai.core.server.workflow.WorkflowNodeRunStore;
import ai.core.server.workflow.WorkflowRunStore;
import ai.core.server.workflow.WorkflowVersionStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class WorkflowStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(WorkflowDefinitionStore.class, bind(PgWorkflowDefinitionStore.class));
        bind(WorkflowVersionStore.class, bind(PgWorkflowVersionStore.class));
        bind(WorkflowRunStore.class, bind(PgWorkflowRunStore.class));
        bind(WorkflowNodeRunStore.class, bind(PgWorkflowNodeRunStore.class));
    }
}
