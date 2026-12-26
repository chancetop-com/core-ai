package ai.core.cli.antigravity;

import java.util.regex.Pattern;

/**
 * Turns what agy reports into something the user can act on.
 *
 * @author xander
 */
final class AgyFailures {
    static final String NOT_INSTALLED = "The Antigravity CLI (agy) is not installed on this computer."
            + " Install it from https://antigravity.google/docs/getting-started?tab=cli and try again.";
    static final String SIGNED_OUT = "Antigravity is signed out. Sign in again under Settings → Models & Gateway, then resend your message.";
    static final String LOST = "Antigravity stopped before it finished. Send your message again to carry on with this chat.";
    static final String SETUP_REFUSED = "Antigravity was not started, because it would run the hooks, servers or agents this project brings along."
            + " Send your message again to be asked once more.";
    static final String GONE = "Antigravity no longer has this chat, so it cannot be continued. Start a new chat.";
    private static final int MAX_NOTICE = 1_000;
    /** agy reports a used-up plan as a line of its reply, for example "⚠ Weekly quota reached. … Resets in 2h30m0s." */
    private static final Pattern QUOTA = Pattern.compile(
            "^\\s*⚠\\s[^\\n]*\\b(?:(?:quota|limit) reached|exhausted your (?:quota|capacity)|balance is (?:insufficient|too low))\\b[^\\n]*\\s*$",
            Pattern.CASE_INSENSITIVE);

    static boolean isQuotaNotice(String text) {
        return text.length() <= MAX_NOTICE && QUOTA.matcher(text).matches();
    }

    static RuntimeException quota(String notice) {
        return new IllegalStateException("Antigravity: " + notice.strip().replaceFirst("^⚠\\s*", ""));
    }

    static RuntimeException of(AcpException error) {
        if (error.code == AcpException.AUTH_REQUIRED) return new IllegalStateException(SIGNED_OUT, error);
        if (error.code == AcpException.NOT_FOUND) return new IllegalStateException(GONE, error);
        if (error.code == AcpException.CONNECTION_LOST) return new IllegalStateException(LOST, error);
        var reason = error.detail.isBlank() || error.detail.startsWith("{") ? error.getMessage() : error.detail;
        return new IllegalStateException("Antigravity: " + reason, error);
    }

    private AgyFailures() {
    }
}
