package ai.core.server.async;

import ai.core.api.server.async.AsyncAttachmentRef;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import core.framework.util.Encodings;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;

/**
 * Computes canonical SHA-256 hashes over normalized asynchronous invocation requests so retries
 * with identical content deduplicate while mismatched payloads with the same {@code request_id}
 * fail with {@code IDEMPOTENCY_CONFLICT}.
 *
 * @author xander
 */
public final class AsyncRequestHasher {
    private static void appendField(MessageDigest digest, String name, String value) {
        updateToken(digest, name);
        if (value == null) {
            digest.update((byte) 0);
            return;
        }
        digest.update((byte) 1);
        updateToken(digest, value);
    }

    private static void updateToken(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        byte[] lenBytes = (bytes.length + ":").getBytes(StandardCharsets.UTF_8);
        digest.update(lenBytes);
        digest.update(bytes);
        digest.update((byte) '\n');
    }

    public static String hash(HashInput input) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            appendField(digest, "schema_version", Integer.toString(input.schemaVersion()));
            appendField(digest, "target_type", input.targetType() != null ? input.targetType().name() : null);
            appendField(digest, "target_id", input.targetId());
            appendField(digest, "input", input.input());
            appendField(digest, "timeout_seconds", input.timeoutSeconds() != null ? input.timeoutSeconds().toString() : null);
            appendField(digest, "notify_mode", input.requestedNotifyMode() != null ? input.requestedNotifyMode().name() : "AUTO");
            appendField(digest, "correlation_id", input.correlationId());
            var attachments = input.attachments();
            int count = attachments != null ? attachments.size() : 0;
            appendField(digest, "attachments_count", Integer.toString(count));
            if (attachments != null) {
                for (var attachment : attachments) {
                    appendField(digest, "att.type", attachment != null && attachment.type != null ? attachment.type.name() : null);
                    appendField(digest, "att.file_id", attachment != null ? attachment.fileId : null);
                    appendField(digest, "att.url", attachment != null ? attachment.url : null);
                    appendField(digest, "att.data", attachment != null ? attachment.data : null);
                    appendField(digest, "att.media_type", attachment != null ? attachment.mediaType : null);
                }
            }
            return Encodings.hex(digest.digest()).toLowerCase(Locale.ROOT);
        } catch (NoSuchAlgorithmException e) {
            throw new Error("SHA-256 not available", e);
        }
    }

    private AsyncRequestHasher() {
    }

    public record HashInput(int schemaVersion, AsyncTargetType targetType, String targetId, String input,
                            List<AsyncAttachmentRef> attachments, Integer timeoutSeconds,
                            AsyncNotifyMode requestedNotifyMode, String correlationId) {
    }
}
