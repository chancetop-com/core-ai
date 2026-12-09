package ai.core.api.server.async;

import ai.core.api.server.run.LLMCallRequest;
import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * Attachment reference passed with an asynchronous agent or LLM invocation.
 *
 * @author xander
 */
public class AsyncAttachmentRef {
    @NotNull
    @Property(name = "type")
    public LLMCallRequest.AttachmentType type;

    @Property(name = "file_id")
    public String fileId;

    @Property(name = "url")
    public String url;

    @Property(name = "data")
    public String data;

    @Property(name = "media_type")
    public String mediaType;
}
