package ai.core.api.server.share;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * Request body for toggling {@code allow_fork} on an active session share generation.
 *
 * @author xander
 */
public class UpdateSessionShareAllowForkRequest {
    @NotNull
    @Property(name = "allow_fork")
    public Boolean allowFork;
}
