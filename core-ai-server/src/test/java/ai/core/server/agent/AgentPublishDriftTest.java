package ai.core.server.agent;

import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentQualityReceipt;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author core-ai
 */
class AgentPublishDriftTest {
    @Test
    void detectsAllHarnessFieldsButNotTheResolvedSnapshot() {
        var entity = AgentHarnessConfigTest.configured();
        entity.publishedConfig = AgentExecutableConfigFactory.fromEditableDefinition(entity);
        entity.publishedConfig.outcomeGuard.resolvedRubricSnapshot = "snapshot";
        assertTrue(AgentPublishDrift.changedFields(entity, null).isEmpty());
        entity.responseSchemaStrict = Boolean.FALSE;
        entity.outcomeGuard.maxIterations = 4;
        entity.budgetConfig.maxTokens = 2000L;
        entity.doomLoopConfig.threshold = 3;
        entity.decideFailClosed = Boolean.FALSE;
        assertEquals(List.of("responseSchemaStrict", "outcomeGuard", "budgetConfig", "doomLoopConfig", "decideFailClosed"),
            AgentPublishDrift.changedFields(entity, null));
    }

    @Test
    void agentWithoutPublishReceiptHasNothingUnpublished() {
        var entity = published(3, 3);
        entity.qualityReceipt = null;

        assertFalse(AgentPublishDrift.hasUnpublishedChanges(entity));
    }

    @Test
    void draftAtThePublishedRevisionIsInSync() {
        assertFalse(AgentPublishDrift.hasUnpublishedChanges(published(4, 4)));
    }

    @Test
    void draftAheadOfThePublishedRevisionHasUnpublishedChanges() {
        assertTrue(AgentPublishDrift.hasUnpublishedChanges(published(5, 4)));
    }

    @Test
    void changedFieldsReportsOnlyTheEditedExecutionFields() {
        var entity = published(5, 4);
        entity.timeoutSeconds = 2400;
        entity.maxTurns = 60;

        assertEquals(List.of("maxTurns", "timeoutSeconds"), AgentPublishDrift.changedFields(entity, null));
    }

    @Test
    void changedFieldsIsEmptyWhenTheDraftWasEditedBack() {
        assertEquals(List.of(), AgentPublishDrift.changedFields(published(5, 4), null));
    }

    @Test
    void changedFieldsIgnoresReferenceOrder() {
        var entity = published(5, 4);
        entity.skillIds = List.of("skill-2", "skill-1");

        assertEquals(List.of(), AgentPublishDrift.changedFields(entity, null));
    }

    @Test
    void changedFieldsReportsToolsAndSubAgents() {
        var entity = published(5, 4);
        entity.tools = List.of(ToolRef.of("builtin-files", ToolSourceType.BUILTIN));
        entity.subAgentIds = List.of("sub-2");

        assertEquals(List.of("tools", "subAgentIds"), AgentPublishDrift.changedFields(entity, null));
    }

    @Test
    void managedPromptIsComparedAgainstItsResolvedContent() {
        var entity = published(5, 4);
        entity.systemPromptId = "prompt-1";
        entity.systemPrompt = "stale inline copy";
        entity.publishedConfig.systemPrompt = "resolved prompt";

        assertEquals(List.of(), AgentPublishDrift.changedFields(entity, "resolved prompt"));
        assertEquals(List.of("systemPrompt"), AgentPublishDrift.changedFields(entity, "rewritten prompt"));
    }

    @Test
    void unresolvableManagedPromptIsNotReportedAsChanged() {
        var entity = published(5, 4);
        entity.systemPromptId = "prompt-1";
        entity.publishedConfig.systemPrompt = "resolved prompt";

        assertEquals(List.of(), AgentPublishDrift.changedFields(entity, null));
    }

    @Test
    void changedFieldsReportsCatalogMetadata() {
        var entity = published(5, 4);
        entity.name = "renamed";
        entity.description = "rewritten";
        entity.displayName = "New Title";

        assertEquals(List.of("name", "description", "displayName"),
            AgentPublishDrift.changedFields(entity, null));
    }

    @Test
    void agentWithoutPublishedConfigHasNoComparableFields() {
        var entity = published(5, 4);
        entity.publishedConfig = null;

        assertEquals(List.of(), AgentPublishDrift.changedFields(entity, null));
    }

    private AgentDefinition published(int draftRevision, int publishedRevision) {
        var entity = new AgentDefinition();
        entity.name = "agent";
        entity.description = "description";
        entity.systemPrompt = "prompt";
        entity.model = "model-1";
        entity.maxTurns = 50;
        entity.timeoutSeconds = 600;
        entity.tools = List.of(ToolRef.of("builtin-web", ToolSourceType.BUILTIN));
        entity.skillIds = List.of("skill-1", "skill-2");
        entity.subAgentIds = List.of("sub-1");
        entity.definitionRevision = draftRevision;
        entity.publishedName = entity.name;
        entity.publishedDescription = entity.description;
        entity.publishedConfig = AgentExecutableConfigFactory.fromEditableDefinition(entity);
        var receipt = new AgentQualityReceipt();
        receipt.definitionRevision = publishedRevision;
        entity.qualityReceipt = receipt;
        return entity;
    }
}
