package ai.core.server.skill;

import ai.core.agent.ExecutionContext;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.skill.SkillMetadata;
import ai.core.skill.SkillRegistry;
import core.framework.internal.log.LogLevel;
import core.framework.internal.log.LogManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class ServerSkillToolLoggingTest {
    @Test
    void inlineResourcesStayQuietWhileScriptsAndStoredFilesWarn() {
        var resource = new SkillResource();
        resource.path = "references/guide.md";
        resource.content = "inline";
        assertEquals(LogLevel.INFO, level(List.of()));
        assertEquals(LogLevel.INFO, level(List.of(resource)));
        resource.path = "scripts/execute";
        assertEquals(LogLevel.WARN, level(List.of(resource)));
        resource.path = "data.bin";
        resource.storagePath = "stored";
        assertEquals(LogLevel.WARN, level(List.of(resource)));
    }

    private LogLevel level(List<SkillResource> resources) {
        var registry = mock(SkillRegistry.class);
        var service = mock(SkillService.class);
        var meta = SkillMetadata.builder("demo", "demo", null).namespace("sample").skillId("demo").build();
        var definition = new SkillDefinition();
        definition.id = "demo";
        definition.name = "demo";
        definition.qualifiedName = "sample/demo";
        definition.content = "# Instructions";
        definition.resources = resources;
        when(registry.listAll()).thenReturn(List.of(meta));
        when(registry.find("sample/demo")).thenReturn(meta);
        when(service.findOrNull("demo")).thenReturn(definition);
        var tool = ServerSkillTool.builder().registry(registry).skillService(service).archiveBuilder(mock(SkillArchiveBuilder.class)).build();
        return new LogManager().run("skill", "id", log -> {
            var result = tool.execute("{\"name\":\"sample/demo\"}", ExecutionContext.empty());
            assertTrue(result.isCompleted());
            assertTrue(result.getResult().contains("# Instructions"));
            return log.result;
        });
    }
}
