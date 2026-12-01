package ai.core.server.hub;

/**
 * Test seam: lets tests in other packages install a fake {@link HubCallStore} on
 * {@link HubCallAuditService} without reflection. Production code never calls it.
 *
 * @author stephen
 */
public final class HubCallAuditTestSupport {
    public static void useStore(HubCallAuditService service, HubCallStore store) {
        service.callStore = store;
    }

    private HubCallAuditTestSupport() {
    }
}
