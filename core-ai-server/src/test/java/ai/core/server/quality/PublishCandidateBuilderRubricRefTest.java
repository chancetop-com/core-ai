package ai.core.server.quality;

import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentOutcomeGuardConfig;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.server.skill.SkillService;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class PublishCandidateBuilderRubricRefTest {
    private final PublishCandidateBuilder builder = new PublishCandidateBuilder();
    private final AgentDefinition agent = new AgentDefinition();
    private final SkillResource resource = new SkillResource();

    PublishCandidateBuilderRubricRefTest() {
        builder.skillService = mock(SkillService.class);
        agent.name = "example";
        agent.userId = "owner";
        agent.outcomeGuard = new AgentOutcomeGuardConfig();
        agent.outcomeGuard.enabled = Boolean.TRUE;
        agent.outcomeGuard.rubricRef = "team/check:references/guide.md";
        var skill = new SkillDefinition();
        skill.id = "check";
        resource.path = "references/guide.md";
        resource.content = "verified criteria";
        skill.resources = List.of(resource);
        when(builder.skillService.findByQualifiedNameOrNull("team/check")).thenReturn(skill);
    }

    @Test
    void freezesTheExactContentBeforeHashingWithoutMutatingTheDraft() {
        var candidate = builder.build(agent);
        var published = candidate.config().outcomeGuard;
        assertEquals(agent.outcomeGuard.rubricRef, published.rubricRef);
        verify(builder.skillService).resolveAccessibleSkills(List.of("check"), "owner");
        assertNull(agent.outcomeGuard.resolvedRubricSnapshot);
        resource.content = "changed";
        var next = builder.build(agent);
        assertEquals("verified criteria", published.resolvedRubricSnapshot);
        assertEquals("changed", next.config().outcomeGuard.resolvedRubricSnapshot);
        assertNotEquals(candidate.executionCandidateHash(), next.executionCandidateHash());
        assertEquals(candidate.executionCandidateHash(), QualityHashes.candidateHash(candidate.config()));
    }

    @Test
    void missingOrNonTextResourcesCannotBePublishedAsAnEnabledRubric() {
        resource.content = null;
        assertThrows(BadRequestException.class, () -> builder.build(agent));
        agent.outcomeGuard.rubricRef = "team/missing:guide.md";
        assertThrows(BadRequestException.class, () -> builder.build(agent));
        agent.outcomeGuard.enabled = Boolean.FALSE;
        assertNull(builder.build(agent).config().outcomeGuard.resolvedRubricSnapshot);
    }
}
