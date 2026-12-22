package ai.core.server.run;

import ai.core.agent.ExecutionContext;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunRequestRecord;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.utils.JsonUtil;
import core.framework.crypto.Hash;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ConflictException;

import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * @author Lim Chen
 */
public class AgentRunIdempotencyService {
    private static final int MAX_KEYS = 32;
    private static final int MAX_BYTES = 16_384;
    private static final int MAX_KEY_LENGTH = 256;

    static void validate(Map<String, String> variables, String key) {
        if (key != null && (key.isBlank() || key.length() > MAX_KEY_LENGTH || key.codePoints().anyMatch(Character::isISOControl))) {
            throw new BadRequestException("Invalid idempotency_key");
        }
        if (variables == null) return;
        if (variables.size() > MAX_KEYS) throw new BadRequestException("Too many runtime_variables");
        variables.forEach((name, value) -> {
            if (name == null || name.isBlank() || name.startsWith(ExecutionContext.INTERNAL_VARIABLE_PREFIX) || value == null) {
                throw new BadRequestException("Invalid runtime_variables");
            }
        });
        if (JsonUtil.toJson(variables).getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new BadRequestException("runtime_variables exceed 16 KiB");
        }
    }

    static String payloadHash(String input, Map<String, String> variables, List<LLMCallRequest.Attachment> attachments) {
        var payload = JsonUtil.OBJECT_MAPPER.createObjectNode();
        payload.put("input", input == null ? "" : input);
        payload.set("runtime_variables", JsonUtil.OBJECT_MAPPER.valueToTree(variables == null ? Map.of() : new TreeMap<>(variables)));
        var files = payload.putArray("attachments");
        var items = attachments == null ? List.<LLMCallRequest.Attachment>of() : attachments;
        for (var file : items) {
            if (file == null) throw new BadRequestException("Invalid attachment");
            var entry = files.addObject();
            entry.put("type", file.type == null ? null : file.type.name());
            entry.put("url", file.url);
            entry.put("media_type", file.mediaType);
            entry.put("data_hash", file.data == null ? null : Hash.sha256Hex(file.data));
        }
        return Hash.sha256Hex(JsonUtil.toJson(payload));
    }

    @Inject
    AgentRunIdempotencyStore store;
    @Inject
    AgentRunStore runs;
    @Inject
    AgentRunLifecycleTransitions transitions;
    @Inject
    RunHarnessCounters counters;
    @Inject
    RunCompletionRegistry completions = new RunCompletionRegistry();

    String submit(AgentRun run, RunParams params, String key, Supplier<String> start) {
        run.requestKeyHash = Hash.sha256Hex(JsonUtil.toJson(List.of(run.userId, run.agentId, key)));
        ActionLogContext.put("idempotency_key_hash", run.requestKeyHash);
        var receipt = new AgentRunRequestRecord();
        receipt.id = UUID.randomUUID().toString();
        receipt.callerUserId = run.userId;
        receipt.agentId = run.agentId;
        receipt.idempotencyKey = key;
        receipt.payloadHash = payloadHash(params.input(), params.runtimeVariables(), params.attachments());
        receipt.runId = run.id;
        receipt.createdAt = ZonedDateTime.now();
        receipt.expiresAt = receipt.createdAt.plusHours(24);
        completions.register(run.id);
        boolean accepted = false;
        try {
            var id = resolve(receipt, run, start);
            accepted = run.id.equals(id);
            ActionLogContext.put("run_id", id);
            return id;
        } finally {
            if (!accepted) completions.complete(run.id);
        }
    }

    private String resolve(AgentRunRequestRecord receipt, AgentRun run, Supplier<String> start) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (transitions.inTransaction(() -> claim(receipt, run))) return startOrRollback(receipt, start);
            var stored = store.find(run.userId, run.agentId, receipt.idempotencyKey).orElse(null);
            if (stored != null && stored.expiresAt.isAfter(receipt.createdAt)) {
                if (!receipt.payloadHash.equals(stored.payloadHash)) {
                    throw new ConflictException("Idempotency key reused with a different payload", "IDEMPOTENCY_CONFLICT");
                }
                counters.recordHit();
                return stored.runId;
            }
        }
        throw new ConflictException("Run claim changed, retry the request", "IDEMPOTENCY_CONFLICT");
    }

    private boolean claim(AgentRunRequestRecord receipt, AgentRun run) {
        if (!store.tryInsert(receipt) && !store.replaceIfExpired(receipt, receipt.createdAt)) return false;
        runs.insert(run);
        return true;
    }

    private String startOrRollback(AgentRunRequestRecord receipt, Supplier<String> start) {
        try {
            return start.get();
        } catch (CapacityExceededException e) {
            store.deleteByKeyAndRunId(receipt.callerUserId, receipt.agentId, receipt.idempotencyKey, receipt.runId);
            throw e;
        }
    }
}
