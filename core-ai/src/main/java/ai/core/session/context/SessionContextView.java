package ai.core.session.context;

/**
 * @author xander
 */
public record SessionContextView(String id, long viewSeq, String afterTurnId, long afterLlmSeq,
                                 String viewType, String syntheticMessagesJson, String keptMessageIdsJson,
                                 boolean invalidatedByRewind) {
    public static final String TYPE_AUTO_COMPRESSION = "AUTO_COMPRESSION";
    public static final String TYPE_FORCE_COMPRESSION = "FORCE_COMPRESSION";
    public static final String TYPE_MANUAL_COMPACT = "MANUAL_COMPACT";
}
