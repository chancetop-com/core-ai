package ai.core.server.agent;

import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviders;
import ai.core.persistence.PersistenceProviders;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.skill.SkillToolAssembler;
import ai.core.server.tool.ToolRegistryService;
import ai.core.tool.approval.ToolApprovalMode;
import ai.core.tool.registry.ToolRegistryFactory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies {@link SubAgentAssembler} attaches child agents' own tool approval policies.
 *
 * @author Stephen
 */
class SubAgentApprovalPolicyTest {
    @Test
    void subAgentAssemblerAttachesChildToolApprovalPolicy() {
        var assembler = new SubAgentAssembler();
        var toolRegistryService = mock(ToolRegistryService.class);
        when(toolRegistryService.resolveToToolRegistry(any(), any(), any())).thenReturn(ToolRegistryFactory.createEmpty());
        when(toolRegistryService.listTools(null)).thenReturn(List.of());
        var llmProviders = mock(LLMProviders.class);
        when(llmProviders.getProvider()).thenReturn(mock(LLMProvider.class));
        var settings = mock(SystemSettingsService.class);
        when(settings.configuredLlmModel()).thenReturn("gpt-4.1");

        assembler.toolRegistryService = toolRegistryService;
        assembler.llmProviders = llmProviders;
        assembler.persistenceProviders = mock(PersistenceProviders.class);
        assembler.skillToolAssembler = mock(SkillToolAssembler.class);
        assembler.systemSettingsService = settings;
        assembler.gatewayRoutingEngine = mock(GatewayRoutingEngine.class);

        var ref = ToolRef.of("api-op:billing:RefundService:issueRefund", ToolSourceType.API, "billing");
        ref.approvalMode = ToolApprovalMode.REQUIRE_APPROVAL;
        var published = new AgentPublishedConfig();
        published.model = "gpt-4.1";
        published.multiModalModel = "gpt-4.1";
        published.tools = List.of(ref);
        var def = new AgentDefinition();
        def.id = "sub-1";
        def.name = "billing-sub";
        def.type = DefinitionType.AGENT;
        def.status = AgentStatus.PUBLISHED;
        def.publishedConfig = published;

        var subAgent = assembler.buildSubAgent(def, "sess-1", "u-1");
        assertNotNull(subAgent.getExecutionContext());
        assertNotNull(subAgent.getExecutionContext().getToolApprovalPolicy());
        assertFalse(subAgent.getExecutionContext().getToolApprovalPolicy().isEmpty());
    }
}
