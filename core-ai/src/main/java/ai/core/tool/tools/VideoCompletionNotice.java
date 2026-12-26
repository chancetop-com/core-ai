package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;

/**
 * Lets a session that can start a turn on its own take a submitted video over from the model: the model ends
 * its turn, and the session reports the finished video in a new one. A host installs it only when somebody
 * reads that later turn. Without it the model stays in its turn and waits through {@code get_video_status}.
 *
 * @author stephen
 */
public interface VideoCompletionNotice {
    /** Context variable holding the session's notice; absent when the host cannot report a video by itself. */
    String CONTEXT_KEY = "__video_completion_notice";
    /** Context variable, true while the turn's sender reads only this turn's reply and would miss a later turn. */
    String REPLY_ONLY_CONTEXT_KEY = "__turn_reply_only";

    /** @return true when the session now follows the video, so the model must not wait for it */
    static boolean takeOver(ExecutionContext context, String videoId) {
        var notice = of(context);
        return notice != null && notice.follow(videoId);
    }

    /** @return true when the session is following the video and will report its end */
    static boolean isFollowed(ExecutionContext context, String videoId) {
        var notice = of(context);
        return notice != null && notice.follows(videoId);
    }

    /** @return true when the end of a video can be reported in a later turn */
    static boolean isAvailable(ExecutionContext context) {
        return of(context) != null;
    }

    private static VideoCompletionNotice of(ExecutionContext context) {
        // a subagent's own result is what its caller waits for; the notice would go to the session instead
        if (context.isSubagent() || Boolean.TRUE.equals(context.getCustomVariable(REPLY_ONLY_CONTEXT_KEY))) return null;
        return context.getCustomVariable(CONTEXT_KEY) instanceof VideoCompletionNotice notice ? notice : null;
    }

    boolean follow(String videoId);

    boolean follows(String videoId);
}
