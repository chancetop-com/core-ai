package ai.core.server.web;

import ai.core.api.server.SkillWebService;
import ai.core.api.server.skill.CreateMarketplaceRepoRequest;
import ai.core.api.server.skill.CreateSkillNamespaceRequest;
import ai.core.api.server.skill.ListSkillNamespacesResponse;
import ai.core.api.server.skill.ListSkillPapercutsRequest;
import ai.core.api.server.skill.ListSkillPapercutsResponse;
import ai.core.api.server.skill.ListSkillsRequest;
import ai.core.api.server.skill.ListSkillsResponse;
import ai.core.api.server.skill.MarketplaceListResponse;
import ai.core.api.server.skill.MarketplaceRepoDetailResponse;
import ai.core.api.server.skill.MarketplaceRepoView;
import ai.core.api.server.skill.RegisterRepoSkillRequest;
import ai.core.api.server.skill.RegisterRepoSkillsResponse;
import ai.core.api.server.skill.ReportSkillPapercutRequest;
import ai.core.api.server.skill.SkillDefinitionView;
import ai.core.api.server.skill.SkillDownloadResponse;
import ai.core.api.server.skill.SkillNamespaceView;
import ai.core.api.server.skill.SkillPapercutView;
import ai.core.api.server.skill.SkillQualityReportView;
import ai.core.api.server.skill.SkillSdkPlanRequest;
import ai.core.api.server.skill.SkillSdkPlanResponse;
import ai.core.api.server.skill.SkillTelemetryResponse;
import ai.core.api.server.skill.TransferSkillNamespaceRequest;
import ai.core.api.server.skill.TransferSkillNamespaceResponse;
import ai.core.api.server.skill.UpdateSkillPapercutStatusRequest;
import ai.core.api.server.skill.UpdateSkillRequest;
import ai.core.server.domain.MarketplaceRepo;
import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillResource;
import ai.core.server.skill.MarketplaceService;
import ai.core.server.skill.SkillFilter;
import ai.core.server.skill.SkillNamespaceService;
import ai.core.server.skill.SkillResourceUpdate;
import ai.core.server.skill.SkillSdkAssignmentPlanService;
import ai.core.server.skill.SkillService;
import ai.core.server.skill.SkillViewMapper;
import ai.core.server.skill.telemetry.SkillTelemetryService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.user.UserStore;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.web.WebContext;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * @author stephen
 */
public class SkillWebServiceImpl implements SkillWebService {
    private static Integer resourceSize(SkillResource resource) {
        if (resource.size != null) return resource.size.intValue();
        return resource.content == null ? null : resource.content.getBytes(StandardCharsets.UTF_8).length;
    }

    @Inject
    SkillService skillService;

    @Inject
    MarketplaceService marketplaceService;

    @Inject
    SkillSdkAssignmentPlanService sdkAssignmentPlanService;

    @Inject
    SkillTelemetryService telemetryService;

    @Inject
    SkillNamespaceService namespaceService;

    @Inject
    UserStore userStore;

    @Inject
    WebContext webContext;

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public SkillSdkPlanResponse sdkPlan(SkillSdkPlanRequest request) {
        return sdkAssignmentPlanService.plan(request == null ? List.of() : request.skillIds);
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public RegisterRepoSkillsResponse registerFromRepo(RegisterRepoSkillRequest request) {
        var userId = AuthContext.userId(webContext);
        var skills = skillService.registerFromRepo(userId, request.repoUrl, request.branch, request.skillPath);
        var response = new RegisterRepoSkillsResponse();
        response.skills = skills.stream().map(this::toView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public ListSkillsResponse list(ListSkillsRequest request) {
        var effectiveRequest = request != null ? request : new ListSkillsRequest();
        var filter = new SkillFilter(effectiveRequest.namespace, effectiveRequest.sourceType);
        var skills = skillService.list(
            filter,
            effectiveRequest.userId,
            new SkillService.ListOptions(effectiveRequest.query, effectiveRequest.searchIn,
                effectiveRequest.offset, effectiveRequest.limit, false)
        );
        var response = new ListSkillsResponse();
        response.skills = skills.stream().map(this::toView).toList();
        response.total = skillService.count(
            filter,
            effectiveRequest.userId,
            effectiveRequest.query,
            effectiveRequest.searchIn
        );
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public SkillDefinitionView get(String id) {
        return toView(skillService.get(id));
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public SkillDefinitionView update(String id, UpdateSkillRequest request) {
        var outcome = skillService.updateOutcome(id, request.description, request.content, request.allowedTools,
            SkillResourceUpdate.fromRequests(request.resources), AuthContext.userId(webContext));
        ai.core.server.skill.quality.SkillQualityHeaders.put(webContext, outcome.report());
        return toView(outcome.entity());
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public TransferSkillNamespaceResponse transferNamespace(String id, TransferSkillNamespaceRequest request) {
        return namespaceService.transfer(AuthContext.userId(webContext), id, request);
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public SkillNamespaceView createSkillNamespace(CreateSkillNamespaceRequest request) {
        return namespaceService.createNamespace(AuthContext.userId(webContext), request);
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public ListSkillNamespacesResponse listSkillNamespaces() {
        var response = new ListSkillNamespacesResponse();
        response.namespaces = namespaceService.listNamespaces();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public SkillQualityReportView checkQuality(String id, UpdateSkillRequest request) {
        var report = skillService.checkQuality(id, request.description, request.content, request.allowedTools,
            SkillResourceUpdate.fromRequests(request.resources));
        return ai.core.server.skill.quality.SkillQualityReportMapper.toView(report);
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public void delete(String id) {
        skillService.delete(id, AuthContext.userId(webContext));
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public SkillDefinitionView syncFromRepo(String id) {
        return toView(skillService.syncFromRepo(id, AuthContext.userId(webContext)));
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public SkillDownloadResponse download(String id) {
        var entity = skillService.download(id);
        var response = new SkillDownloadResponse();
        response.id = entity.id;
        response.name = entity.name;
        response.namespace = entity.namespace;
        response.qualifiedName = entity.qualifiedName;
        response.digest = entity.digest;
        response.content = entity.content;
        if (entity.resources != null) {
            response.resources = entity.resources.stream().map(r -> {
                var rv = new SkillDownloadResponse.SkillResourceView();
                rv.path = r.path;
                rv.kind = r.storagePath != null ? "blob" : "text";
                rv.size = resourceSize(r);
                rv.content = r.content;
                return rv;
            }).toList();
        }
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public MarketplaceRepoView createMarketplaceRepo(CreateMarketplaceRepoRequest request) {
        var repo = marketplaceService.register(request.repoUrl, request.branch);
        var view = toRepoView(repo);
        view.installed = Boolean.TRUE;
        return view;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public MarketplaceListResponse marketplace() {
        var repos = marketplaceService.listRepos();
        long uploadedCount = marketplaceService.countUploadedSkills();
        var response = new MarketplaceListResponse();
        response.repos = repos.stream().map(repo -> {
            var view = toRepoView(repo);
            view.installed = marketplaceService.isInstalled(repo.id);
            return view;
        }).toList();
        response.uploadedCount = uploadedCount;
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public MarketplaceRepoDetailResponse marketplaceRepo(String repoId) {
        var repo = marketplaceService.getRepo(repoId);
        var skills = marketplaceService.listRepoSkills(repoId);
        var response = new MarketplaceRepoDetailResponse();
        response.id = repo.id;
        response.name = repo.name;
        response.repoUrl = repo.repoUrl;
        response.description = repo.description;
        response.iconUrl = repo.iconUrl;
        response.branch = repo.branch;
        response.skillPath = repo.skillPath;
        response.skillCount = repo.skillCount;
        response.category = repo.category;
        response.installed = !skills.isEmpty();
        response.createdAt = repo.createdAt;
        response.skills = skills.stream().map(this::toView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public RegisterRepoSkillsResponse installMarketplaceRepo(String repoId) {
        var userId = AuthContext.userId(webContext);
        var skills = marketplaceService.installRepo(userId, repoId);
        var response = new RegisterRepoSkillsResponse();
        response.skills = skills.stream().map(this::toView).toList();
        return response;
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public void deleteMarketplaceRepo(String repoId) {
        marketplaceService.delete(repoId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public SkillTelemetryResponse telemetry(String id) {
        return telemetryService.getTelemetry(id);
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public ListSkillPapercutsResponse listPapercuts(String id, ListSkillPapercutsRequest request) {
        return telemetryService.listPapercuts(id, request != null ? request.status : null, AuthContext.userId(webContext));
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_VIEW)
    public SkillPapercutView reportPapercut(String id, ReportSkillPapercutRequest request) {
        return telemetryService.reportPapercut(id, request, AuthContext.userId(webContext));
    }

    @Override
    @PermissionsRequired(PermissionCodes.SKILL_MANAGE)
    public SkillPapercutView updatePapercutStatus(String id, String papercutId, UpdateSkillPapercutStatusRequest request) {
        return telemetryService.updatePapercutStatus(id, papercutId, request, AuthContext.userId(webContext));
    }

    private MarketplaceRepoView toRepoView(MarketplaceRepo repo) {
        var view = new MarketplaceRepoView();
        view.id = repo.id;
        view.name = repo.name;
        view.repoUrl = repo.repoUrl;
        view.description = repo.description;
        view.iconUrl = repo.iconUrl;
        view.skillCount = repo.skillCount;
        view.featured = repo.featured;
        view.category = repo.category;
        view.createdAt = repo.createdAt;
        return view;
    }

    private SkillDefinitionView toView(SkillDefinition entity) {
        return SkillViewMapper.toView(entity, userStore);
    }
}
