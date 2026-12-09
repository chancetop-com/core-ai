package ai.core.server.knowledge;

import core.framework.web.Request;

/**
 * Where a knowledge request comes from; bearer-key requests are core-ai-cli (or scripts), cookie sessions are the web console.
 *
 * @author xander
 */
public enum KnowledgeChannel {
    WEB,
    CLI;

    public static KnowledgeChannel of(Request request) {
        var authorization = request.header("Authorization").orElse(null);
        return authorization != null && authorization.startsWith("Bearer ") ? CLI : WEB;
    }
}
