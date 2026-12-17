package ai.core.server;

import ai.core.api.server.AgentDefinitionWebService;
import ai.core.server.agent.AgentCallAccessPolicy;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.AgentNameResolutionService;
import ai.core.server.agent.AgentDraftGenerator;
import ai.core.server.agent.AgentPortService;
import ai.core.server.agent.AgentPublishService;
import ai.core.server.agent.AgentQualityHistoryService;
import ai.core.server.agent.GenerateService;
import ai.core.server.agent.JavaToSchemaService;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.run.LLMCallExecutor;
import ai.core.server.web.AgentDefinitionWebServiceImpl;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class AgentDefinitionModule extends Module {
    @Override
    protected void initialize() {
        // resolved by AgentDefinitionService, and later by every agent execution surface (SessionModule,
        // AgentRunnerModule, A2AModule, AgentHubModule, ChannelModule, TriggerModule)
        bind(PersonalAssistantService.class);
        // the publish write path is a dependency of AgentDefinitionService and of PersonalAssistantService
        bind(AgentPublishService.class);
        bind(AgentDefinitionService.class);
        bind(AgentQualityHistoryService.class);
        bind(AgentPortService.class);
        // shared by every agent execution surface (A2AModule's ServerA2AService, AgentHubModule)
        bind(AgentCallAccessPolicy.class);
        bind(AgentNameResolutionService.class);
        // LLMCallExecutor must be bound before ToolRegistryModule, which injects it
        // for resolving llm-call:{id} tool refs at agent runtime.
        bind(LLMCallExecutor.class);
        bind(JavaToSchemaService.class);
        bind(AgentDraftGenerator.class);
        bind(GenerateService.class);
        api().service(AgentDefinitionWebService.class, bind(AgentDefinitionWebServiceImpl.class));
    }
}
