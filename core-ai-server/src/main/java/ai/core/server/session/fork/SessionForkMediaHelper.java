package ai.core.server.session.fork;

import ai.core.server.domain.ChatMessage;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.utils.JsonUtil;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Extracts and rewrites session-scoped media references during session fork cloning.
 *
 * @author xander
 */
final class SessionForkMediaHelper {
    private static final Pattern MEDIA_ID_PATTERN = Pattern.compile("media_[A-Za-z0-9-]+");

    static Set<String> extractMediaIds(List<ChatMessage> displayMessages, List<SessionLlmMessageRecord> llmMessages) {
        var ids = new LinkedHashSet<String>();
        if (displayMessages != null) {
            for (var msg : displayMessages) {
                if (msg != null) scanText(JsonUtil.toJson(msg), ids);
            }
        }
        if (llmMessages != null) {
            for (var msg : llmMessages) {
                if (msg != null && msg.payloadJson != null) scanText(msg.payloadJson, ids);
            }
        }
        return ids;
    }

    static String rewriteText(String text, String sourceSessionId, String targetSessionId, Map<String, String> mediaIdMap) {
        if (text == null || mediaIdMap == null || text.isEmpty() || mediaIdMap.isEmpty()) return text;
        var rewritten = text;
        for (var entry : mediaIdMap.entrySet()) {
            var oldPath = "/api/sessions/" + sourceSessionId + "/media/" + entry.getKey();
            var newPath = "/api/sessions/" + targetSessionId + "/media/" + entry.getValue();
            rewritten = rewritten.replace(oldPath, newPath);
            rewritten = rewritten.replace(entry.getKey(), entry.getValue());
        }
        return rewritten;
    }

    private static void scanText(String text, Set<String> out) {
        if (text == null || !text.contains("media_")) return;
        var matcher = MEDIA_ID_PATTERN.matcher(text);
        while (matcher.find()) {
            out.add(matcher.group());
        }
    }

    private SessionForkMediaHelper() {
    }
}
