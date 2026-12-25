package ai.core.server.agent;

import ai.core.api.server.agent.UpdateAgentRequest;
import ai.core.api.server.comparison.ComparisonVariantConfigView;
import ai.core.server.comparison.ComparisonVariantDefinitionFactory;
import ai.core.server.comparison.ComparisonViews;
import ai.core.server.comparison.domain.AgentComparison;
import ai.core.server.comparison.domain.ComparisonVariant;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SubAgentDispatchConfigPropagationTest {

    private static AgentDefinition publishedSub(String id, String name) {
        var sub = new AgentDefinition();
        sub.id = id;
        sub.name = name;
        sub.type = DefinitionType.AGENT;
        sub.status = AgentStatus.PUBLISHED;
        sub.publishedConfig = new AgentPublishedConfig();
        sub.publishedConfig.systemPrompt = "hi";
        AgentDependencyAccessPolicy.markPublishedSkillsValidated(sub.publishedConfig);
        return sub;
    }

    @Test
    void propagatesAndCleansSubAgentDispatchIdsAcrossConfigDriftUpdateViewAndComparison() {
        var def = new AgentDefinition();
        def.id = "parent-1";
        def.name = "parent";
        def.type = DefinitionType.AGENT;
        def.subAgentIds = List.of("sub-1", "sub-2");
        def.subAgentDispatchIds = List.of("sub-1", "sub-unknown");

        var published = AgentExecutableConfigFactory.fromEditableDefinition(def);
        assertEquals(List.of("sub-1", "sub-2"), published.subAgentIds);
        assertEquals(List.of("sub-1"), published.subAgentDispatchIds);

        def.publishedConfig = published;
        assertTrue(AgentPublishDrift.changedFields(def, null).isEmpty());

        def.subAgentDispatchIds = List.of("sub-1", "sub-2");
        assertTrue(AgentPublishDrift.changedFields(def, null).contains("subAgentDispatchIds"));

        var view = AgentViewHelper.buildView(def, Map.of("sub-1", "A", "sub-2", "B"), Map.of());
        assertEquals(List.of("sub-1", "sub-2"), view.subAgentDispatchIds);

        var update = new UpdateAgentRequest();
        update.subAgentIds = List.of("sub-2");
        AgentUpdateHelper.apply(def, update, false);
        assertEquals(List.of("sub-2"), def.subAgentDispatchIds);

        var clearDispatch = new UpdateAgentRequest();
        clearDispatch.subAgentDispatchIds = List.of();
        AgentUpdateHelper.apply(def, clearDispatch, false);
        assertNull(def.subAgentDispatchIds);
    }

    @Test
    void propagatesSubAgentDispatchIdsAcrossComparisonViewsAndVariantFactory() {
        var variantConfig = new AgentPublishedConfig();
        variantConfig.subAgentIds = List.of("sub-1", "sub-2");
        variantConfig.subAgentDispatchIds = List.of("sub-1");
        var variantView = ComparisonViews.toConfigView(variantConfig);
        assertEquals(List.of("sub-1"), variantView.subAgentDispatchIds);

        var patch = new ComparisonVariantConfigView();
        patch.subAgentDispatchIds = List.of("sub-2", "not-present");
        ComparisonViews.applyConfigPatch(variantConfig, patch);
        assertEquals(List.of("sub-2"), variantConfig.subAgentDispatchIds);

        var comparison = new AgentComparison();
        comparison.agentId = "parent-1";
        comparison.agentName = "parent";
        var variant = new ComparisonVariant();
        variant.config = variantConfig;
        variant.effectiveTools = List.of();
        var built = ComparisonVariantDefinitionFactory.build(comparison, variant, "user-1", null);
        assertEquals(List.of("sub-2"), built.subAgentDispatchIds);
        assertEquals(List.of("sub-2"), built.publishedConfig.subAgentDispatchIds);
    }

    @Test
    void publishPrecheckRejectsDispatchToolNameConflict() {
        var store = mock(AgentDefinitionStore.class);
        when(store.get("sub-1")).thenReturn(Optional.of(publishedSub("sub-1", "research")));
        when(store.get("sub-2")).thenReturn(Optional.of(publishedSub("sub-2", "dispatch_research")));

        var parent = new AgentDefinition();
        parent.id = "parent-1";
        parent.name = "main";
        parent.type = DefinitionType.AGENT;
        parent.subAgentIds = List.of("sub-1", "sub-2");
        parent.subAgentDispatchIds = List.of("sub-1");

        var ex = assertThrows(BadRequestException.class, () -> AgentDependencyPrecheck.check(parent, store));
        assertEquals("TOOL_NAME_CONFLICT", ex.errorCode());
    }

    @Test
    void publishPrecheckRejectsDispatchConsultNameConflictWithNormalMount() {
        var store = mock(AgentDefinitionStore.class);
        when(store.get("sub-1")).thenReturn(Optional.of(publishedSub("sub-1", "research")));
        when(store.get("sub-2")).thenReturn(Optional.of(publishedSub("sub-2", "Research")));

        var parent = new AgentDefinition();
        parent.id = "parent-1";
        parent.name = "main";
        parent.type = DefinitionType.AGENT;
        parent.subAgentIds = List.of("sub-1", "sub-2");
        parent.subAgentDispatchIds = List.of("sub-1");

        var ex = assertThrows(BadRequestException.class, () -> AgentDependencyPrecheck.check(parent, store));
        assertEquals("TOOL_NAME_CONFLICT", ex.errorCode());
    }
}
