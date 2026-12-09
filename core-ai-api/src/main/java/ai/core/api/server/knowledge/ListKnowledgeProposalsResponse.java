package ai.core.api.server.knowledge;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.List;

/**
 * Proposals in a knowledge space ordered newest first.
 *
 * @author xander
 */
public class ListKnowledgeProposalsResponse {
    @NotNull
    @Property(name = "proposals")
    public List<KnowledgeProposalView> proposals;
}
