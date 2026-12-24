package ai.core.server.skill;

import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillSourceType;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillViewMapperTest {
    @Test
    void exposesRuntimeRequirementsAndSuggestedBuiltinRefs() {
        var entity = new SkillDefinition();
        entity.id = "skill-1";
        entity.namespace = "Admin";
        entity.name = "probe";
        entity.qualifiedName = "Admin/probe";
        entity.sourceType = SkillSourceType.UPLOAD;
        entity.allowedTools = List.of("bash", "tool:web-fetch");
        entity.userId = "user-1";
        entity.createdAt = ZonedDateTime.now();
        entity.updatedAt = ZonedDateTime.now();

        var view = SkillViewMapper.toView(entity);

        assertEquals(2, view.runtimeRequirements.size());
        assertEquals("run_bash_command", view.runtimeRequirements.get(0).tool);
        assertEquals("run_python_script", view.runtimeRequirements.get(1).tool);
        assertEquals(List.of("builtin:builtin-code-execution"), view.runtimeSuggestedRefs);
    }

    @Test
    void skillsWithoutRuntimeDeclarationsExposeEmptyLists() {
        var entity = new SkillDefinition();
        entity.id = "skill-2";
        entity.namespace = "Admin";
        entity.name = "web";
        entity.qualifiedName = "Admin/web";
        entity.sourceType = SkillSourceType.UPLOAD;
        entity.allowedTools = List.of("tool:web-fetch");
        entity.userId = "user-1";
        entity.createdAt = ZonedDateTime.now();
        entity.updatedAt = ZonedDateTime.now();

        var view = SkillViewMapper.toView(entity);

        assertTrue(view.runtimeRequirements.isEmpty());
        assertTrue(view.runtimeSuggestedRefs.isEmpty());
    }

    @Test
    void exposesDeclaredUiEvents() {
        var entity = new SkillDefinition();
        entity.id = "skill-3";
        entity.namespace = "Admin";
        entity.name = "campaign";
        entity.qualifiedName = "Admin/campaign";
        entity.sourceType = SkillSourceType.UPLOAD;
        entity.uiEvents = List.of("show_campaign_setup");
        entity.userId = "user-1";
        entity.createdAt = ZonedDateTime.now();
        entity.updatedAt = ZonedDateTime.now();

        var view = SkillViewMapper.toView(entity);

        assertEquals(List.of("show_campaign_setup"), view.uiEvents);
    }
}
