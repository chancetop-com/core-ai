package ai.core.api.server.run;

import core.framework.api.json.Property;
import core.framework.api.validate.NotBlank;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * @author stephen
 */
public class TriggerRunByNameRequest {
    @NotNull
    @NotBlank
    @Property(name = "name")
    public String name;

    @Property(name = "input")
    public String input;

    @Property(name = "attachments")
    public List<LLMCallRequest.Attachment> attachments;
}
