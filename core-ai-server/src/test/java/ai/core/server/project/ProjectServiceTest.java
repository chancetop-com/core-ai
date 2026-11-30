package ai.core.server.project;

import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.Project;
import ai.core.server.domain.ProjectMemberRef;
import ai.core.server.domain.ProjectSubject;
import ai.core.server.user.UserStore;
import ai.core.server.workflow.WorkflowDefinitionStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Project scaffold unit tests: subject CRUD, membership and the attribution table
 * (the subject-state write surface is covered by {@link ProjectStateServiceTest}).
 *
 * @author core-ai
 */
class ProjectServiceTest {
    private static Project project(String id) {
        var project = new Project();
        project.id = id;
        project.userId = "user-1";
        project.name = "campaign";
        project.status = ProjectService.STATUS_ACTIVE;
        return project;
    }

    private static ProjectSubject subject(String id) {
        var subject = new ProjectSubject();
        subject.id = id;
        subject.projectId = "p-1";
        subject.userId = "user-1";
        subject.name = "merchant";
        return subject;
    }

    private ProjectService service;
    private ProjectStore projectStore;
    private ProjectSubjectStore subjectStore;
    private ProjectAttributionRepository attributionRepository;
    private AgentDefinitionStore agentDefinitionStore;
    private ProjectAttributionStore attributionStore;
    private ProjectArtifactBinder artifactBinder;

    @BeforeEach
    void setUp() {
        service = new ProjectService();
        projectStore = mock(ProjectStore.class);
        subjectStore = mock(ProjectSubjectStore.class);
        service.projectStore = projectStore;
        service.subjectStore = subjectStore;
        attributionRepository = mock(ProjectAttributionRepository.class);
        service.attributionRepository = attributionRepository;
        agentDefinitionStore = mock(AgentDefinitionStore.class);
        service.agentDefinitionStore = agentDefinitionStore;
        service.workflowDefinitionStore = mock(WorkflowDefinitionStore.class);
        service.permissionService = mock(PermissionService.class);
        service.userStore = mock(UserStore.class);
        service.stateService = mock(ProjectStateService.class);
        attributionStore = mock(ProjectAttributionStore.class);
        service.attributionStore = attributionStore;
        artifactBinder = mock(ProjectArtifactBinder.class);
        service.artifactBinder = artifactBinder;
        when(attributionStore.attribute(any(), any(), any(), any(), any())).thenReturn(ProjectAttributionStore.Result.INSERTED);
        when(projectStore.get("p-1")).thenReturn(Optional.of(project("p-1")));
        when(subjectStore.insertIfAbsent(any())).thenReturn(Boolean.TRUE);
        when(attributionRepository.countBySubject(any())).thenReturn(0L);
    }

    @Test
    void createAutoSubjectStampsSourceNameKeyAndProposal() {
        var subject = service.createAutoSubject("p-1", "Acme Spa Inc", "the spa account", "run mentions acme", ProjectService.SUBJECT_PROPOSED);

        assertEquals(ProjectService.SOURCE_AUTO, subject.source);
        assertEquals("acme", subject.nameKey);
        assertEquals(ProjectService.SUBJECT_PROPOSED, subject.status);
        assertNotNull(subject.proposedAt);
        verify(subjectStore).insertIfAbsent(subject);
        verify(projectStore).update(eq("p-1"), any());
    }

    @Test
    void updateAutoSubjectsValidatesMode() {
        assertThrows(BadRequestException.class, () -> service.updateAutoSubjects("p-1", "user-1", false, "sometimes"));
        service.updateAutoSubjects("p-1", "user-1", false, ProjectService.AUTO_SUBJECTS_CREATE);
        verify(projectStore, times(1)).update(eq("p-1"), any());
    }

    @Test
    void autoSubjectModeDefaultsToPropose() {
        assertEquals(ProjectService.AUTO_SUBJECTS_PROPOSE, ProjectService.autoSubjectMode(new Project()));
        assertEquals(ProjectService.AUTO_SUBJECTS_PROPOSE, ProjectService.autoSubjectMode(project("p-1")));
        var off = project("p-1");
        off.autoSubjects = ProjectService.AUTO_SUBJECTS_OFF;
        assertEquals(ProjectService.AUTO_SUBJECTS_OFF, ProjectService.autoSubjectMode(off));
    }

    @Test
    void deleteSubjectBlocksWhenAttributed() {
        when(projectStore.get("p-1")).thenReturn(Optional.of(project("p-1")));
        when(subjectStore.get("s-1")).thenReturn(Optional.of(subject("s-1")));
        when(attributionRepository.countBySubject("s-1")).thenReturn(1L);

        assertThrows(BadRequestException.class, () -> service.deleteSubject("p-1", "user-1", false, "s-1"));
    }

    @Test
    void attributeValidatesTargetType() {
        when(subjectStore.get("s-1")).thenReturn(Optional.of(subject("s-1")));
        assertThrows(BadRequestException.class, () -> service.attribute("p-1", "s-1", "trace", "t-1"));
    }

    @Test
    void attributeInsertsAttributionAndCascadesToArtifacts() {
        when(subjectStore.get("s-1")).thenReturn(Optional.of(subject("s-1")));
        service.attribute("p-1", "s-1", "session", "session-1");
        verify(attributionStore).attribute("p-1", "s-1", "session", "session-1", ProjectAttributionStore.SOURCE_ATTRIBUTOR);
        verify(artifactBinder).cascade("p-1", "s-1", "session", "session-1");
    }

    @Test
    void attributeRejectsFileAlreadyHomedElsewhere() {
        when(subjectStore.get("s-1")).thenReturn(Optional.of(subject("s-1")));
        when(attributionStore.attribute("p-1", "s-1", "file", "f-1", ProjectAttributionStore.SOURCE_ATTRIBUTOR))
            .thenReturn(ProjectAttributionStore.Result.CONFLICT);
        assertThrows(BadRequestException.class, () -> service.attribute("p-1", "s-1", "file", "f-1"));
        verify(artifactBinder, never()).cascade(any(), any(), any(), any());
    }

    @Test
    void moveReportRehomesFileAndAllowsUnassigning() {
        when(subjectStore.get("s-1")).thenReturn(Optional.of(subject("s-1")));
        service.moveReport("p-1", "user-1", false, "f-1", "s-1");
        verify(attributionStore).moveFile("p-1", "s-1", "f-1", ProjectAttributionStore.SOURCE_MANUAL);
        service.moveReport("p-1", "user-1", false, "f-1", "");
        verify(attributionStore).moveFile("p-1", null, "f-1", ProjectAttributionStore.SOURCE_MANUAL);
    }

    @Test
    void addMemberWritesMembersWithTargetedUpdate() {
        var stored = project("p-1");
        when(projectStore.get("p-1")).thenReturn(Optional.of(stored));
        var agent = new AgentDefinition();
        agent.id = "agent-1";
        agent.userId = "user-1";
        agent.name = "audit-agent";
        when(agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(agent));

        service.addMember("p-1", "user-1", false, "agent", "agent-1");

        verify(projectStore).update(eq("p-1"), any());
    }

    @Test
    void addMemberRejectsUnpublishedAgentOwnedByAnotherUser() {
        var agent = new AgentDefinition();
        agent.id = "agent-1";
        agent.userId = "another-user";
        when(agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(agent));

        assertThrows(ForbiddenException.class,
            () -> service.addMember("p-1", "user-1", false, "agent", "agent-1"));
    }

    @Test
    void addMemberAllowsPublishedSharedAgent() {
        var stored = project("p-1");
        when(projectStore.get("p-1")).thenReturn(Optional.of(stored));
        var agent = new AgentDefinition();
        agent.id = "agent-1";
        agent.userId = "another-user";
        agent.status = AgentStatus.PUBLISHED;
        agent.publishedConfig = new AgentPublishedConfig();
        when(agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(agent));

        service.addMember("p-1", "user-1", false, "agent", "agent-1");

        verify(projectStore).update(eq("p-1"), any());
    }

    @Test
    void addMemberRejectsUnknownType() {
        assertThrows(BadRequestException.class, () -> service.addMember("p-1", "user-1", false, "dataset", "d-1"));
    }

    @Test
    void addMemberAllowsManagePermissionHolder() {
        var stored = project("p-1");
        when(projectStore.get("p-1")).thenReturn(Optional.of(stored));
        var agent = new AgentDefinition();
        agent.id = "agent-1";
        agent.userId = "agent-owner";
        agent.name = "shared-agent";
        agent.status = AgentStatus.PUBLISHED;
        agent.publishedConfig = new AgentPublishedConfig();
        when(agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(agent));
        when(service.permissionService.has("user-2", "project.manage")).thenReturn(Boolean.TRUE);

        service.addMember("p-1", "user-2", false, "agent", "agent-1");

        verify(projectStore).update(eq("p-1"), any());
    }

    @Test
    void requireViewRejectsUnrelatedUser() {
        var stored = project("p-1");
        assertThrows(ForbiddenException.class,
            () -> service.requireView(stored, "user-3"));
    }

    @Test
    void removeMemberWritesMembersWithTargetedUpdate() {
        var stored = project("p-1");
        var member = new ProjectMemberRef();
        member.type = "workflow";
        member.id = "wf-1";
        member.name = "seo-workflow";
        stored.members = new ArrayList<>(List.of(member));
        when(projectStore.get("p-1")).thenReturn(Optional.of(stored));

        service.removeMember("p-1", "user-1", false, "workflow", "wf-1");

        verify(projectStore).update(eq("p-1"), any());
    }
}
