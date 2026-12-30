package ai.core.server.apiuser;

import ai.core.api.server.apiuser.request.OutboundCallerHeaderRequest;
import ai.core.api.server.apiuser.request.ResourcePermissionRequest;
import ai.core.api.server.apiuser.request.UpdateApiUserConfigRequest;
import ai.core.api.server.apiuser.response.ApiUserQuotaView;
import ai.core.api.server.apiuser.response.ApiUserView;
import ai.core.api.server.apiuser.response.ResourcePermissionView;
import ai.core.server.domain.OutboundCallerHeaderConfig;
import ai.core.server.domain.ResourcePermission;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * API user lifecycle: create (idempotent by ownerId+externalId), query, permissions & quota config.
 *
 * @author stephen
 */
public class ApiUserService {
    public static final String USER_TYPE_API = "api";

    @Inject
    UserStore userStore;

    /**
     * Creates an API user owned by the given manager user (business system).
     * Idempotent: same externalId under the same owner returns the existing user
     * (business systems may retry creation; duplicates are guarded by the partial unique index
     * on (owner_id, external_id) plus a re-fetch after insert conflict).
     */
    public User createApiUser(String ownerId, String externalId, String name, Map<String, String> metadata) {
        if (ownerId == null || ownerId.isBlank()) throw new BadRequestException("owner required");
        if (externalId == null || externalId.isBlank()) throw new BadRequestException("external_id required");
        var normalizedExternalId = externalId.trim();
        var normalizedName = name != null ? name.trim() : null;

        var existing = findByOwnerAndExternalId(ownerId, normalizedExternalId);
        if (existing != null) return existing;

        var user = new User();
        user.id = "api:" + UUID.randomUUID();
        user.userType = USER_TYPE_API;
        user.ownerId = ownerId;
        user.externalId = normalizedExternalId;
        user.name = normalizedName;
        user.metadata = normalizeMetadata(metadata);
        user.role = "user";
        user.status = "active";
        user.createdAt = ZonedDateTime.now();
        try {
            userStore.insert(user);
        } catch (RuntimeException e) {
            // concurrent create with same (owner_id, external_id): return the winning record
            var winner = findByOwnerAndExternalId(ownerId, normalizedExternalId);
            if (winner != null) return winner;
            throw e;
        }
        return user;
    }

    /**
     * Creates a manager-type API user (business system subject). Admin-only.
     */
    public User createManager(String name, String createdBy) {
        var user = new User();
        user.id = "api:" + UUID.randomUUID();
        user.userType = USER_TYPE_API;
        user.name = name;
        user.role = "user";
        user.status = "active";
        user.createdBy = createdBy;
        user.createdAt = ZonedDateTime.now();
        userStore.insert(user);
        return user;
    }

    public User getApiUser(String managerUserId, String userId) {
        var user = requireApiUser(userId);
        requireOwnership(managerUserId, user);
        return user;
    }

    public User updateConfig(String managerUserId, String userId, UpdateApiUserConfigRequest request) {
        var user = requireApiUser(userId);
        requireOwnership(managerUserId, user);
        if (user.ownerId == null) throw new ForbiddenException("cannot configure manager user");
        if (request.outboundCallerHeaders != null) {
            throw new BadRequestException("outbound_caller_headers can only be configured by admin on manager users");
        }
        if (request.costQuotaUsd != null) {
            throw new BadRequestException("cost_quota_usd can only be configured by admin");
        }
        applyConfig(user, request);
        userStore.replace(user);
        return user;
    }

    /**
     * Admin surface for configuring any user's permissions & quota.
     * Manager users only accept outbound_caller_headers (per-business header injection config) and the
     * daily spending limit; what the request leaves out stays as it is.
     * sub users accept permissions/quota/metadata but never outbound_caller_headers.
     */
    public User updateConfigByAdmin(String adminUserId, String userId, UpdateApiUserConfigRequest request) {
        var admin = userStore.get(adminUserId).orElse(null);
        if (admin == null || !"admin".equals(admin.role)) throw new ForbiddenException("admin required");
        var user = userStore.get(userId).orElse(null);
        if (user == null) throw new NotFoundException("user not found, userId=" + userId);
        var isManager = "api".equals(user.userType) && user.ownerId == null;
        if (isManager) {
            if (request.permissions != null || request.inputTokenQuota != null || request.outputTokenQuota != null
                    || request.metadata != null) {
                throw new BadRequestException("manager users only support outbound_caller_headers and cost_quota_usd config");
            }
            if (request.outboundCallerHeaders != null) user.outboundCallerHeaders = toHeaderEntities(request.outboundCallerHeaders);
            applyCostQuota(user, request.costQuotaUsd);
        } else {
            if (request.outboundCallerHeaders != null) {
                throw new BadRequestException("outbound_caller_headers can only be configured on manager users");
            }
            applyConfig(user, request);
        }
        userStore.replace(user);
        return user;
    }

    private void applyConfig(User user, UpdateApiUserConfigRequest request) {
        if (request.permissions != null) {
            user.permissions = toEntities(request.permissions);
        }
        applyCostQuota(user, request.costQuotaUsd);
        if (request.inputTokenQuota != null) {
            if (request.inputTokenQuota < 0) throw new BadRequestException("input_token_quota must be >= 0");
            user.quotaInputTokens = request.inputTokenQuota;
            if (request.inputTokenQuota == 0) {
                user.quotaConsumedInputTokens = 0L;
            }
        }
        if (request.outputTokenQuota != null) {
            if (request.outputTokenQuota < 0) throw new BadRequestException("output_token_quota must be >= 0");
            user.quotaOutputTokens = request.outputTokenQuota;
            if (request.outputTokenQuota == 0) {
                user.quotaConsumedOutputTokens = 0L;
            }
        }
        if (request.metadata != null) {
            user.metadata = normalizeMetadata(request.metadata);
        }
    }

    private void applyCostQuota(User user, Double costQuotaUsd) {
        if (costQuotaUsd == null) return;
        if (!Double.isFinite(costQuotaUsd) || costQuotaUsd < 0) throw new BadRequestException("cost_quota_usd must be >= 0");
        user.quotaCostUsd = costQuotaUsd;
    }

    private Map<String, String> normalizeMetadata(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) return null;
        var normalized = new LinkedHashMap<String, String>();
        for (var entry : metadata.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) continue;
            normalized.put(entry.getKey().trim(), entry.getValue().trim());
        }
        return normalized.isEmpty() ? null : normalized;
    }

    public User updateStatus(String adminUserId, String userId, String status) {
        var user = requireApiUser(userId);
        if (!"active".equals(status) && !"disabled".equals(status)) {
            throw new BadRequestException("invalid status, must be active or disabled");
        }
        user.status = status;
        userStore.replace(user);
        return user;
    }

    public List<User> listApiUsers(String adminUserId) {
        return userStore.listByUserType(USER_TYPE_API);
    }

    public ApiUserView toView(User user) {
        var view = new ApiUserView();
        view.userId = user.id;
        view.externalId = user.externalId;
        view.name = user.name;
        view.status = user.status;
        view.metadata = user.metadata;
        if (user.permissions != null && !user.permissions.isEmpty()) {
            view.permissions = user.permissions.stream().map(p -> {
                var pv = new ResourcePermissionView();
                pv.resourceType = p.resourceType;
                pv.resourceId = p.resourceId;
                return pv;
            }).toList();
        }
        var quota = new ApiUserQuotaView();
        quota.inputTokenQuota = user.quotaInputTokens;
        quota.outputTokenQuota = user.quotaOutputTokens;
        quota.consumedInputTokens = user.quotaConsumedInputTokens;
        quota.consumedOutputTokens = user.quotaConsumedOutputTokens;
        view.quota = quota;
        return view;
    }

    private User requireApiUser(String userId) {
        var user = userStore.get(userId).orElse(null);
        if (user == null || !USER_TYPE_API.equals(user.userType)) {
            throw new NotFoundException("api user not found, userId=" + userId);
        }
        return user;
    }

    private void requireOwnership(String managerUserId, User user) {
        if (user.ownerId != null && !user.ownerId.equals(managerUserId)) {
            throw new ForbiddenException("api user does not belong to current manager");
        }
    }

    private User findByOwnerAndExternalId(String ownerId, String externalId) {
        return userStore.findByOwnerAndExternalId(ownerId, externalId).orElse(null);
    }

    private List<ResourcePermission> toEntities(List<ResourcePermissionRequest> requests) {
        var permissions = new ArrayList<ResourcePermission>(requests.size());
        for (var request : requests) {
            if (request.resourceType == null || request.resourceType.isBlank()
                    || request.resourceId == null || request.resourceId.isBlank()) {
                throw new BadRequestException("resource_type and resource_id are required");
            }
            var permission = new ResourcePermission();
            permission.resourceType = request.resourceType;
            permission.resourceId = request.resourceId;
            permissions.add(permission);
        }
        return permissions;
    }

    private List<OutboundCallerHeaderConfig> toHeaderEntities(List<OutboundCallerHeaderRequest> headers) {
        validateOutboundCallerHeaders(headers);
        if (headers == null) return null;
        var entities = new ArrayList<OutboundCallerHeaderConfig>(headers.size());
        for (var header : headers) {
            var entity = new OutboundCallerHeaderConfig();
            entity.headerName = header.headerName.trim();
            entity.valueSource = header.valueSource.trim();
            entities.add(entity);
        }
        return entities;
    }

    private void validateOutboundCallerHeaders(List<OutboundCallerHeaderRequest> headers) {
        if (headers == null) return;
        var seen = new HashSet<String>();
        for (var header : headers) {
            if (header.headerName == null || header.headerName.isBlank()) {
                throw new BadRequestException("outbound_caller_headers: header_name is required");
            }
            var name = header.headerName.trim();
            if (!name.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]+")) {
                throw new BadRequestException("outbound_caller_headers: invalid header name: " + name);
            }
            if (!seen.add(name)) {
                throw new BadRequestException("outbound_caller_headers: duplicate header name: " + name);
            }
            var source = header.valueSource;
            if (source == null || source.isBlank()) {
                throw new BadRequestException("outbound_caller_headers: value_source is required for " + name);
            }
            var value = source.trim();
            if (!"external_id".equals(value) && !"user_id".equals(value) && !"manager_id".equals(value)
                    && !value.startsWith("metadata.")) {
                throw new BadRequestException("outbound_caller_headers: invalid value_source: " + value
                        + " (supported: external_id, user_id, manager_id, metadata.<key>)");
            }
        }
    }
}
