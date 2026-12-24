package ai.core.session.context;

/**
 * @author xander
 */
public record SessionContextTurn(String turnId, long turnSeq, String status, boolean rewound,
                                 Long firstLlmSeq, Long lastLlmSeq, boolean legacyBaseline) {
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_FAILED = "FAILED";

    public boolean isEligibleForProjection() {
        return !rewound && lastLlmSeq != null && STATUS_COMPLETED.equals(status);
    }
}
