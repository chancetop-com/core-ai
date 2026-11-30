package ai.core.server.trace.domain;

import java.time.ZonedDateTime;

/**
 * One unique inline payload (currently an image data URL) referenced by a trace.
 * Scoped by trace id so the row can be deleted together with the trace after archiving.
 *
 * @author stephen
 */
public class TracePayloadBlob {
    public String id; // traceId + ":" + sha256(dataUrl)

    public String traceId;

    public String data;

    public String contentType;

    // object storage reference; data stays null for rows written in object mode
    public String objectHash;

    public String storageKey;

    public Long sizeBytes;

    public ZonedDateTime createdAt;
}
