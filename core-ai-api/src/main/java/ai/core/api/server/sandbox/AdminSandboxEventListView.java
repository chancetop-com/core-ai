package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class AdminSandboxEventListView {
    @Property(name = "total")
    public Long total;

    @Property(name = "items")
    public List<AdminSandboxEventView> items;
}
