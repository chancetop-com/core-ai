package ai.core.server.run;

import ai.core.api.server.run.RunStatus;

/**
 * Maps a stored run status onto the public API enum. Both enums share their constant names, and the
 * mapping goes by name so this class never has to see the stored enum under the same simple name.
 *
 * @author xander
 */
final class RunStatusViews {
    static RunStatus of(String statusName) {
        return statusName == null ? null : RunStatus.valueOf(statusName);
    }

    private RunStatusViews() {
    }
}
