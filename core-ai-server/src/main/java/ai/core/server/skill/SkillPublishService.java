package ai.core.server.skill;

import ai.core.server.domain.SkillDefinition;
import ai.core.server.domain.SkillQualityReceipt;
import ai.core.server.quality.domain.QualityGateResult;
import ai.core.server.skill.quality.SkillPublishCandidate;
import ai.core.server.skill.quality.SkillPublishCandidateBuilder;
import ai.core.server.skill.quality.SkillQualityGate;
import ai.core.server.skill.quality.SkillQualityGateException;
import ai.core.server.skill.quality.SkillQualityReport;
import ai.core.server.skill.quality.SkillQualityResult;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The only write path for skill packages. It builds one candidate, runs the gate on it, then projects the
 * entity from that same candidate. Resource blobs are written only after the gate passes.
 *
 * @author core-ai
 */
public class SkillPublishService {
    private static final Logger LOGGER = LoggerFactory.getLogger(SkillPublishService.class);

    @Inject
    SkillStore skillStore;

    @Inject
    SkillBlobStore blobStore;

    @Inject
    SkillQualityGate gate;

    public SkillQualityReport check(SkillPublishRequest request) {
        var evaluated = evaluate(request);
        return SkillQualityReport.of(evaluated.candidate(), evaluated.result());
    }

    public SkillPublishOutcome publishUpdate(SkillDefinition entity, String description, String content,
                                             List<String> allowedTools, List<SkillResourceUpdate> updates) {
        return publishUpdate(entity, description, content, allowedTools, updates, entity.userId);
    }

    public SkillPublishOutcome publishUpdate(SkillDefinition entity, String description, String content,
                                             List<String> allowedTools, List<SkillResourceUpdate> updates,
                                             String actorUserId) {
        return publish(updateRequest(entity, description, content, allowedTools, updates, actorUserId));
    }

    public SkillQualityReport checkUpdate(SkillDefinition entity, String description, String content,
                                          List<String> allowedTools, List<SkillResourceUpdate> updates) {
        return check(updateRequest(entity, description, content, allowedTools, updates, entity.userId));
    }

    public SkillPublishOutcome publish(SkillPublishRequest request) {
        var evaluated = evaluate(request);
        var candidate = evaluated.candidate();
        var result = evaluated.result();
        var existing = request.existing;
        var report = SkillQualityReport.of(candidate, result);
        if (!result.passed()) throw failure(result, report);
        if (result.exempted()) {
            LOGGER.info("skill quality gate exempted, qualifiedName={}, reason={}",
                candidate.qualifiedName(), result.exemptionReason());
        }

        var previous = existing == null ? null : existing.resources;
        var expected = existing == null || existing.revision == null ? 0 : existing.revision;
        var entity = project(request, candidate, result);
        write(entity, existing, expected);
        blobStore.deleteReplaced(previous, entity.resources);
        LOGGER.info("published skill, id={}, qualifiedName={}, tier={}, revision={}, gate={}, warns={}",
            entity.id, entity.qualifiedName, entity.tier, entity.revision, result.gateResult(), result.warnCount());
        return new SkillPublishOutcome(entity, report);
    }

    private Evaluated evaluate(SkillPublishRequest request) {
        var content = request.content != null ? request.content : existingContent(request.existing);
        var existing = request.existing;
        var targetTier = request.targetTier != null
            ? request.targetTier
            : SkillTiers.defaultFor(request.sourceType, existing);
        var candidate = new SkillPublishCandidateBuilder()
            .withTargetTier(targetTier)
            .build(request.namespace, directoryName(request), content, request.resources, request.sourceType, existing);
        if (existing == null && skillStore.findAliasSkillId(candidate.qualifiedName()).isPresent()) {
            throw new ConflictException("skill name is reserved by a namespace transfer alias: " + candidate.qualifiedName(),
                "SKILL_ALIAS_CONFLICT");
        }
        verifyMirrors(request, candidate);
        verifyImmutableIdentity(existing, candidate);
        return new Evaluated(candidate, gate.evaluate(candidate));
    }

    private SkillPublishRequest updateRequest(SkillDefinition entity, String description, String content,
                                              List<String> allowedTools, List<SkillResourceUpdate> updates,
                                              String actorUserId) {
        var writer = new SkillResourceWriter(blobStore);
        Map<String, byte[]> resources = updates != null
            ? writer.mergeBytes(entity.resources, updates)
            : writer.bytesOf(entity.resources);
        var request = new SkillPublishRequest();
        request.userId = entity.userId;
        request.actorUserId = actorUserId != null ? actorUserId : entity.userId;
        request.namespace = entity.namespace;
        request.directoryName = entity.directoryName != null ? entity.directoryName : entity.name;
        request.content = content;
        request.resources = resources;
        request.existing = entity;
        request.sourceType = entity.sourceType;
        request.targetTier = SkillTiers.resolve(entity);
        request.repoConfig = entity.repoConfig;
        request.mirroredDescription = description;
        request.mirroredAllowedTools = allowedTools;
        return request;
    }

    private void verifyMirrors(SkillPublishRequest request, SkillPublishCandidate candidate) {
        if (request.mirroredDescription != null && !request.mirroredDescription.equals(candidate.description)) {
            throw SkillQualityGateException.metadataMismatch("description");
        }
        if (request.mirroredAllowedTools != null
            && !normalized(request.mirroredAllowedTools).equals(normalized(candidate.allowedTools))) {
            throw SkillQualityGateException.metadataMismatch("allowed_tools");
        }
    }

    private void verifyImmutableIdentity(SkillDefinition existing, SkillPublishCandidate candidate) {
        if (existing == null) return;
        if (!candidate.name.equals(existing.name)) throw SkillQualityGateException.nameImmutable();
        var storedDirectory = existing.directoryName != null ? existing.directoryName : existing.name;
        if (!candidate.name.equals(storedDirectory)) throw SkillQualityGateException.nameImmutable();
        if (existing.qualifiedName != null && !candidate.qualifiedName().equals(existing.qualifiedName)) {
            throw new BadRequestException("skill namespace is immutable; use the namespace transfer API",
                "SKILL_NAMESPACE_IMMUTABLE");
        }
    }

    private SkillDefinition project(SkillPublishRequest request, SkillPublishCandidate candidate,
                                    SkillQualityResult result) {
        var entity = request.existing == null ? new SkillDefinition() : request.existing;
        if (entity.id == null) {
            entity.id = UUID.randomUUID().toString();
            entity.createdAt = ZonedDateTime.now();
        }
        entity.namespace = request.namespace;
        entity.name = candidate.name;
        entity.qualifiedName = candidate.qualifiedName();
        entity.directoryName = candidate.directoryName;
        entity.description = candidate.description;
        entity.sourceType = request.sourceType;
        entity.tier = candidate.targetTier;
        entity.content = candidate.content;
        entity.resources = new SkillResourceWriter(blobStore).toResources(entity.id, candidate.content, candidate.resources);
        entity.allowedTools = candidate.allowedTools.isEmpty() ? null : new ArrayList<>(candidate.allowedTools);
        entity.uiEvents = candidate.uiEvents.isEmpty() ? null : new ArrayList<>(candidate.uiEvents);
        entity.metadata = candidate.metadata.isEmpty() ? null : Map.copyOf(candidate.metadata);
        entity.version = candidate.version;
        entity.userId = request.userId;
        entity.updatedBy = request.actorUserId != null ? request.actorUserId : request.userId;
        entity.digest = candidate.packageDigest;
        entity.revision = candidate.revision;
        entity.updatedAt = ZonedDateTime.now();
        if (request.repoConfig != null) entity.repoConfig = request.repoConfig;
        entity.qualityReceipt = receipt(candidate, result);
        return entity;
    }

    private SkillQualityReceipt receipt(SkillPublishCandidate candidate, SkillQualityResult result) {
        var receipt = new SkillQualityReceipt();
        receipt.runId = result.runId();
        receipt.policyRevision = result.policyRevision();
        receipt.revision = candidate.revision;
        receipt.packageDigest = candidate.packageDigest;
        receipt.metadataHash = candidate.metadataHash;
        receipt.gateResult = QualityGateResult.PASSED;
        receipt.exempted = result.exempted();
        receipt.exemptionReason = result.exemptionReason();
        receipt.checksComplete = result.checksComplete();
        receipt.warnCount = result.warnCount();
        receipt.ruleResultDigest = result.ruleResultDigest();
        receipt.checkedAt = ZonedDateTime.now();
        return receipt;
    }

    private void write(SkillDefinition entity, SkillDefinition existing, int expected) {
        if (existing == null) {
            if (!skillStore.insertIfAbsent(entity)) {
                throw SkillQualityGateException.stale("A skill with this name was created by another request; refresh and retry.");
            }
            return;
        }
        if (!skillStore.replaceIfRevision(entity, expected)) {
            throw SkillQualityGateException.stale("The skill changed after the quality check; refresh and retry.");
        }
    }

    private SkillQualityGateException failure(SkillQualityResult result, SkillQualityReport report) {
        return result.gateResult() == QualityGateResult.REJECTED
            ? SkillQualityGateException.rejected(report)
            : SkillQualityGateException.unavailable(report);
    }

    private String existingContent(SkillDefinition existing) {
        if (existing == null || existing.content == null) {
            throw new BadRequestException("SKILL.md content is required", "SKILL_DOCUMENT_INVALID");
        }
        return existing.content;
    }

    private String directoryName(SkillPublishRequest request) {
        if (request.directoryName != null && !request.directoryName.isBlank()) return request.directoryName;
        if (request.existing != null && request.existing.directoryName != null) return request.existing.directoryName;
        if (request.existing != null) return request.existing.name;
        throw SkillQualityGateException.directoryRequired();
    }

    private List<String> normalized(List<String> values) {
        if (values == null) return List.of();
        return values.stream().map(value -> value == null ? "" : value.trim())
            .filter(value -> !value.isEmpty()).sorted().toList();
    }

    private record Evaluated(SkillPublishCandidate candidate, SkillQualityResult result) {
    }
}
