package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

import java.util.List;

/**
 * @author xander
 */
public class AdminSandboxListView {
    @Property(name = "enabled")
    public Boolean enabled;

    @Property(name = "providerType")
    public String providerType;

    @Property(name = "total")
    public Integer total;

    @Property(name = "items")
    public List<AdminSandboxItemView> items;
}
