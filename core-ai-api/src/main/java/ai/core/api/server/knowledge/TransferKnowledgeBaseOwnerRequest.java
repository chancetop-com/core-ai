package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author xander
 */
public class TransferKnowledgeBaseOwnerRequest {
    @NotNull
    @Property(name = "user_id")
    public String userId;
}
