package ai.core.api.server.knowledge;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class ListKnowledgeMembersResponse {
    @Property(name = "members")
    public List<KnowledgeMemberView> members;
}
