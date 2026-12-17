package ai.core.server.skill;

import ai.core.api.server.skill.CreateSkillNamespaceRequest;
import ai.core.api.server.skill.TransferSkillNamespaceRequest;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillNamespace;
import ai.core.server.domain.SkillSourceType;
import ai.core.server.domain.SkillTier;
import ai.core.server.domain.User;
import ai.core.server.skill.quality.SkillQualityPolicyService;
import ai.core.server.skill.quality.domain.SkillQualityPolicyHead;
import ai.core.server.skill.quality.domain.SkillQualityPolicyRevision;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SkillNamespaceServiceTest {
    private static CreateSkillNamespaceRequest createRequest(String name) {
        var request = new CreateSkillNamespaceRequest();
        request.name = name;
        return request;
    }

    private static TransferSkillNamespaceRequest transferRequest(String targetNamespace) {
        var request = new TransferSkillNamespaceRequest();
        request.targetNamespace = targetNamespace;
        return request;
    }

    private static SkillNamespace namespace(String name) {
        var namespace = new SkillNamespace();
        namespace.name = name;
        namespace.createdBy = "alice";
        namespace.createdAt = ZonedDateTime.now();
        return namespace;
    }

    private static User user(String name, String role, String userType) {
        var user = new User();
        user.id = name;
        user.name = name;
        user.role = role;
        user.userType = userType;
        return user;
    }

    private static SkillDefinition skill(String id, String userId, String namespace, SkillSourceType sourceType,
                                         SkillTier tier) {
        var entity = new SkillDefinition();
        entity.id = id;
        entity.namespace = namespace;
        entity.name = "demo";
        entity.qualifiedName = namespace + "/demo";
        entity.directoryName = "demo";
        entity.sourceType = sourceType;
        entity.tier = tier;
        entity.userId = userId;
        entity.revision = 1;
        entity.createdAt = ZonedDateTime.now();
        entity.updatedAt = ZonedDateTime.now();
        return entity;
    }

    private SkillNamespaceStore namespaceStore;
    private SkillStore skillStore;
    private SkillService skillService;
    private UserStore userStore;
    private SkillQualityPolicyService policyService;
    private SkillNamespaceService service;

    @BeforeEach
    void setUp() {
        namespaceStore = mock(SkillNamespaceStore.class);
        skillStore = mock(SkillStore.class);
        skillService = mock(SkillService.class);
        userStore = mock(UserStore.class);
        policyService = mock(SkillQualityPolicyService.class);

        service = new SkillNamespaceService();
        service.namespaceStore = namespaceStore;
        service.skillStore = skillStore;
        service.skillService = skillService;
        service.userStore = userStore;
        service.policyService = policyService;

        when(userStore.get("alice")).thenReturn(Optional.of(user("alice", "user", "internal")));
        when(userStore.get("bob")).thenReturn(Optional.of(user("bob", "user", "internal")));
        when(userStore.get("admin")).thenReturn(Optional.of(user("admin", "admin", "internal")));
        when(userStore.get("api-user")).thenReturn(Optional.of(user("api-user", "user", "api")));
        when(policyService.findActive(any())).thenReturn(Optional.empty());
    }

    @Test
    void createsNamespaceForHumanUser() {
        when(namespaceStore.getNamespace("team-a")).thenReturn(Optional.empty());
        when(skillStore.countByNamespace("team-a")).thenReturn(0L);
        when(userStore.existsByNameIgnoreCase("team-a")).thenReturn(Boolean.FALSE);
        when(namespaceStore.insertNamespace(any())).thenReturn(Boolean.TRUE);

        var request = new CreateSkillNamespaceRequest();
        request.name = "  team-a  ";
        request.description = " shared team skills ";
        var view = service.createNamespace("alice", request);

        assertThat(view.name).isEqualTo("team-a");
        assertThat(view.description).isEqualTo("shared team skills");
        assertThat(view.createdBy).isEqualTo("alice");
        assertThat(view.createdAt).isNotNull();
    }

    @Test
    void createRejectsInvalidReservedAndConflictingNames() {
        assertThatThrownBy(() -> service.createNamespace("alice", createRequest("Builtin")))
            .isInstanceOf(BadRequestException.class)
            .satisfies(ex -> assertThat(((BadRequestException) ex).errorCode()).isEqualTo("INVALID_SKILL_NAMESPACE"));
        assertThatThrownBy(() -> service.createNamespace("alice", createRequest("builtin")))
            .isInstanceOf(BadRequestException.class)
            .satisfies(ex -> assertThat(((BadRequestException) ex).errorCode()).isEqualTo("INVALID_SKILL_NAMESPACE"));
        assertThatThrownBy(() -> service.createNamespace("alice", createRequest("bad/name")))
            .isInstanceOf(BadRequestException.class);

        when(namespaceStore.getNamespace("existing")).thenReturn(Optional.of(new SkillNamespace()));
        assertThatThrownBy(() -> service.createNamespace("alice", createRequest("existing")))
            .isInstanceOf(ConflictException.class)
            .satisfies(ex -> assertThat(((ConflictException) ex).errorCode()).isEqualTo("SKILL_NAMESPACE_ALREADY_EXISTS"));

        when(skillStore.countByNamespace("taken")).thenReturn(2L);
        assertThatThrownBy(() -> service.createNamespace("alice", createRequest("taken")))
            .isInstanceOf(ConflictException.class)
            .satisfies(ex -> assertThat(((ConflictException) ex).errorCode()).isEqualTo("SKILL_NAMESPACE_IN_USE"));

        when(userStore.existsByNameIgnoreCase("alice")).thenReturn(Boolean.TRUE);
        assertThatThrownBy(() -> service.createNamespace("alice", createRequest("alice")))
            .isInstanceOf(ConflictException.class)
            .satisfies(ex -> assertThat(((ConflictException) ex).errorCode()).isEqualTo("SKILL_NAMESPACE_CONFLICT"));
    }

    @Test
    void createRejectsApiUser() {
        assertThatThrownBy(() -> service.createNamespace("api-user", createRequest("team-a")))
            .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void ownerTransfersOwnUploadedSkill() {
        var skill = skill("s1", "alice", "alice", SkillSourceType.UPLOAD, SkillTier.DOMAIN);
        when(skillStore.get("s1")).thenReturn(Optional.of(skill));
        when(namespaceStore.getNamespace("team-a")).thenReturn(Optional.of(namespace("team-a")));
        var transferred = skill("s1", "alice", "team-a", SkillSourceType.UPLOAD, SkillTier.DOMAIN);
        transferred.qualifiedName = "team-a/demo";
        transferred.revision = 4;
        transferred.updatedBy = "alice";
        when(namespaceStore.transfer(any())).thenReturn(
            SkillTransferResult.transferred(transferred, "alice", "alice/demo", true));

        var view = service.transfer("alice", "s1", transferRequest("team-a"));

        assertThat(view.skill.namespace).isEqualTo("team-a");
        assertThat(view.skill.qualifiedName).isEqualTo("team-a/demo");
        assertThat(view.skill.revision).isEqualTo(4);
        assertThat(view.skill.userId).isEqualTo("alice");
        assertThat(view.skill.updatedBy).isEqualTo("alice");
        assertThat(view.fromNamespace).isEqualTo("alice");
        assertThat(view.toNamespace).isEqualTo("team-a");
        assertThat(view.aliasCreated).isTrue();
        verify(skillService).invalidateCatalogCache();
    }

    @Test
    void nonOwnerNonAdminIsForbiddenButAdminCanTransfer() {
        var skill = skill("s1", "alice", "alice", SkillSourceType.UPLOAD, SkillTier.DOMAIN);
        when(skillStore.get("s1")).thenReturn(Optional.of(skill));
        when(namespaceStore.getNamespace("team-a")).thenReturn(Optional.of(namespace("team-a")));
        when(namespaceStore.transfer(any())).thenAnswer(invocation -> {
            var command = invocation.getArgument(0, SkillTransferCommand.class);
            var moved = skill("s1", "alice", command.targetNamespace(), SkillSourceType.UPLOAD, SkillTier.DOMAIN);
            moved.qualifiedName = command.targetNamespace() + "/demo";
            moved.revision = 2;
            moved.updatedBy = command.actorUserId();
            return SkillTransferResult.transferred(moved, "alice", "alice/demo", true);
        });

        assertThatThrownBy(() -> service.transfer("bob", "s1", transferRequest("team-a")))
            .isInstanceOf(ForbiddenException.class);

        var view = service.transfer("admin", "s1", transferRequest("team-a"));
        assertThat(view.skill.userId).isEqualTo("alice");
        assertThat(view.skill.updatedBy).isEqualTo("admin");
        verify(skillService).invalidateCatalogCache();
    }

    @Test
    void apiUserAndUnregisteredTargetAreRejected() {
        assertThatThrownBy(() -> service.transfer("api-user", "s1", transferRequest("team-a")))
            .isInstanceOf(ForbiddenException.class);

        when(skillStore.get("s1")).thenReturn(Optional.of(skill("s1", "alice", "alice",
            SkillSourceType.UPLOAD, SkillTier.DOMAIN)));
        when(namespaceStore.getNamespace("personal-space")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.transfer("alice", "s1", transferRequest("personal-space")))
            .isInstanceOf(BadRequestException.class)
            .satisfies(ex -> assertThat(((BadRequestException) ex).errorCode()).isEqualTo("SKILL_NAMESPACE_NOT_FOUND"));
    }

    @Test
    void protectedBuiltinAndRepoSkillsCannotBeTransferred() {
        when(namespaceStore.getNamespace("team-a")).thenReturn(Optional.of(namespace("team-a")));

        when(skillStore.get("builtin")).thenReturn(Optional.of(skill("builtin", "system", "builtin",
            SkillSourceType.UPLOAD, SkillTier.CORE)));
        assertThatThrownBy(() -> service.transfer("admin", "builtin", transferRequest("team-a")))
            .isInstanceOf(BadRequestException.class)
            .satisfies(ex -> assertThat(((BadRequestException) ex).errorCode()).isEqualTo("SKILL_TRANSFER_PROTECTED_BUILTIN"));

        when(skillStore.get("repo")).thenReturn(Optional.of(skill("repo", "alice", "alice",
            SkillSourceType.REPO, SkillTier.IMPORTED)));
        assertThatThrownBy(() -> service.transfer("alice", "repo", transferRequest("team-a")))
            .isInstanceOf(BadRequestException.class)
            .satisfies(ex -> assertThat(((BadRequestException) ex).errorCode()).isEqualTo("SKILL_TRANSFER_UNSUPPORTED_SOURCE"));
    }

    @Test
    void sameNamespaceTransferIsIdempotent() {
        var skill = skill("s1", "alice", "team-a", SkillSourceType.UPLOAD, SkillTier.DOMAIN);
        skill.revision = 5;
        when(skillStore.get("s1")).thenReturn(Optional.of(skill));
        when(namespaceStore.getNamespace("team-a")).thenReturn(Optional.of(namespace("team-a")));

        var view = service.transfer("alice", "s1", transferRequest("team-a"));

        assertThat(view.aliasCreated).isFalse();
        assertThat(view.skill.revision).isEqualTo(5);
        verify(namespaceStore, never()).transfer(any());
        verify(skillService, never()).invalidateCatalogCache();
    }

    @Test
    void mapsStoreFailuresToConflictErrors() {
        var skill = skill("s1", "alice", "alice", SkillSourceType.UPLOAD, SkillTier.DOMAIN);
        when(skillStore.get("s1")).thenReturn(Optional.of(skill));
        when(namespaceStore.getNamespace("team-a")).thenReturn(Optional.of(namespace("team-a")));

        when(namespaceStore.transfer(any())).thenReturn(
            SkillTransferResult.failure(SkillTransferResult.FAILURE_QUALIFIED_NAME_CONFLICT));
        assertThatThrownBy(() -> service.transfer("alice", "s1", transferRequest("team-a")))
            .isInstanceOf(ConflictException.class)
            .satisfies(ex -> assertThat(((ConflictException) ex).errorCode()).isEqualTo("SKILL_QUALIFIED_NAME_CONFLICT"));

        when(namespaceStore.transfer(any())).thenReturn(
            SkillTransferResult.failure(SkillTransferResult.FAILURE_ALIAS_CONFLICT));
        assertThatThrownBy(() -> service.transfer("alice", "s1", transferRequest("team-a")))
            .isInstanceOf(ConflictException.class)
            .satisfies(ex -> assertThat(((ConflictException) ex).errorCode()).isEqualTo("SKILL_ALIAS_CONFLICT"));

        when(namespaceStore.transfer(any())).thenReturn(
            SkillTransferResult.failure(SkillTransferResult.FAILURE_STALE_REVISION));
        var request = transferRequest("team-a");
        request.expectedRevision = 3;
        assertThatThrownBy(() -> service.transfer("alice", "s1", request))
            .isInstanceOf(ConflictException.class)
            .satisfies(ex -> assertThat(((ConflictException) ex).errorCode()).isEqualTo("SKILL_STALE_REVISION"));
    }

    @Test
    void warnsWhenOldQualifiedNameWasQualityExempted() {
        var skill = skill("s1", "alice", "alice", SkillSourceType.UPLOAD, SkillTier.DOMAIN);
        when(skillStore.get("s1")).thenReturn(Optional.of(skill));
        when(namespaceStore.getNamespace("team-a")).thenReturn(Optional.of(namespace("team-a")));
        var moved = skill("s1", "alice", "team-a", SkillSourceType.UPLOAD, SkillTier.DOMAIN);
        moved.qualifiedName = "team-a/demo";
        when(namespaceStore.transfer(any())).thenReturn(
            SkillTransferResult.transferred(moved, "alice", "alice/demo", true));
        var policyRevision = new SkillQualityPolicyRevision();
        policyRevision.exemptions = List.of("alice/demo");
        var activePolicy = new SkillQualityPolicyService.ActivePolicy(policyRevision,
            new SkillQualityPolicyHead(), List.of());
        when(policyService.findActive(any())).thenReturn(Optional.of(activePolicy));

        var view = service.transfer("alice", "s1", transferRequest("team-a"));

        assertThat(view.warnings).hasSize(1);
        assertThat(view.warnings.getFirst()).contains("alice/demo");
    }
}
