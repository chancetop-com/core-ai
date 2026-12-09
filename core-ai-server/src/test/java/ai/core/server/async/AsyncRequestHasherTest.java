package ai.core.server.async;

import ai.core.api.server.async.AsyncAttachmentRef;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.api.server.run.LLMCallRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Unit tests for {@link AsyncRequestHasher}.
 *
 * @author xander
 */
class AsyncRequestHasherTest {
    @Test
    void producesDeterministicHashForEquivalentRequests() {
        var att = attachment(LLMCallRequest.AttachmentType.IMAGE, "file-1", null);
        var h1 = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello  world", List.of(att), 120, AsyncNotifyMode.KAFKA, "corr-1"));
        var h2 = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello  world", List.of(att), 120, AsyncNotifyMode.KAFKA, "corr-1"));
        assertEquals(h1, h2);
        assertEquals(64, h1.length());
    }

    @Test
    void preservesInputWhitespaceAndDistinguishesSemanticFields() {
        var base = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello world", null, 120, AsyncNotifyMode.POLL_ONLY, "corr-1"));
        var whitespace = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello  world", null, 120, AsyncNotifyMode.POLL_ONLY, "corr-1"));
        var diffTarget = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.LLM_CALL, "agent-1", "hello world", null, 120, AsyncNotifyMode.POLL_ONLY, "corr-1"));
        var diffNotify = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello world", null, 120, AsyncNotifyMode.KAFKA, "corr-1"));
        var diffTimeout = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello world", null, 60, AsyncNotifyMode.POLL_ONLY, "corr-1"));
        var diffCorr = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello world", null, 120, AsyncNotifyMode.POLL_ONLY, "corr-2"));
        var withAtt = AsyncRequestHasher.hash(new AsyncRequestHasher.HashInput(
                1, AsyncTargetType.AGENT, "agent-1", "hello world",
                List.of(attachment(LLMCallRequest.AttachmentType.PDF, null, "https://example.com/a.pdf")),
                120, AsyncNotifyMode.POLL_ONLY, "corr-1"));

        assertNotEquals(base, whitespace);
        assertNotEquals(base, diffTarget);
        assertNotEquals(base, diffNotify);
        assertNotEquals(base, diffTimeout);
        assertNotEquals(base, diffCorr);
        assertNotEquals(base, withAtt);
    }

    private AsyncAttachmentRef attachment(LLMCallRequest.AttachmentType type, String fileId, String url) {
        var ref = new AsyncAttachmentRef();
        ref.type = type;
        ref.fileId = fileId;
        ref.url = url;
        return ref;
    }
}
