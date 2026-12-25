package ai.core.api.server;

import ai.core.api.server.hubcatalog.HubCatalogResponse;
import core.framework.api.web.service.GET;
import core.framework.api.web.service.Path;

/**
 * One-shot catalog of everything the authenticated user may reach: the MCP tools, the Service API
 * operations, the agent / LLM_CALL definitions and the knowledge spaces, in a single response.
 * <p>
 * It exists so a local consumer — {@code core-ai-cli}, and the {@code core_ai_session} SDK through
 * it — builds its catalog in one round trip instead of one listing per MCP server and per API app.
 * The sandbox hub serves the same shape to a script inside a sandbox, so both places start their
 * script from one catalog call.
 * <p>
 * Each section is gated by the same permission as its own read surface ({@code mcp.call},
 * {@code apitool.call}, {@code chat.use}, {@code knowledge.view}); a section the caller cannot read
 * comes back empty rather than failing the request, and a caller with none of them is refused.
 * Knowledge spaces follow the knowledge read surface: only internal users see them, and the
 * caller's channel decides whether spaces without {@code allow_cli_access} are listed.
 *
 * @author stephen
 */
public interface HubCatalogWebService {
    @GET
    @Path("/api/hub/catalog")
    HubCatalogResponse catalog();
}
