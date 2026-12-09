package ai.core.server.knowledge;

import core.framework.web.Request;

/**
 * Where a knowledge request comes from; bearer-key requests are core-ai-cli (or scripts), cookie sessions are the web console,
 * and AGENT is a core-ai-server chat agent calling knowledge tools in-process on behalf of the session user.
 *
 * @author xander
 */
public enum KnowledgeChannel {
    WEB("web"),
    CLI("cli"),
    AGENT("server_chat");

    public static KnowledgeChannel of(Request request) {
        var authorization = request.header("Authorization").orElse(null);
        return authorization != null && authorization.startsWith("Bearer ") ? CLI : WEB;
    }

    public final String source;

    KnowledgeChannel(String source) {
        this.source = source;
    }
}
