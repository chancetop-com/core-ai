package ai.core.cli.hub.model;

import ai.core.api.server.gateway.GatewayAvailableModelView;
import ai.core.cli.hub.HubCommandBase;
import ai.core.cli.hub.HubExitCodes;
import ai.core.cli.hub.HubRenderer;
import picocli.CommandLine.Command;

import java.util.ArrayList;
import java.util.List;

/**
 * Lists the chat models the caller may pass to {@code model call}, with their capabilities
 * (vision / PDF / video input) and declared reasoning-effort levels.
 *
 * @author stephen
 */
@Command(name = "list", description = "List the chat models you can call")
class ModelListCommand extends HubCommandBase {
    @Override
    protected Integer execute() {
        var credentials = credentials();
        var response = new ModelHubClient(credentials.serverUrl(), credentials.apiKey(), credentials.insecure()).models();
        if (json()) {
            HubRenderer.printJson(response);
            return HubExitCodes.SUCCESS;
        }
        var models = response.models == null ? List.<GatewayAvailableModelView>of() : response.models;
        if (models.isEmpty()) {
            println("No models available.");
            return HubExitCodes.SUCCESS;
        }
        for (var model : models) {
            println(line(model));
        }
        return HubExitCodes.SUCCESS;
    }

    private String line(GatewayAvailableModelView model) {
        var builder = new StringBuilder("  ").append(model.modelId);
        if (model.providerName != null) builder.append("  (").append(model.providerName).append(')');
        var details = new ArrayList<String>();
        if (model.contextWindow != null) details.add("context=" + model.contextWindow);
        var inputs = new ArrayList<String>();
        if (Boolean.TRUE.equals(model.supportsVision)) inputs.add("image");
        if (Boolean.TRUE.equals(model.supportsFile)) inputs.add("pdf");
        if (Boolean.TRUE.equals(model.supportsVideo)) inputs.add("video");
        if (!inputs.isEmpty()) details.add("input=" + String.join(",", inputs));
        if (model.reasoningEfforts != null && !model.reasoningEfforts.isEmpty()) {
            details.add("reasoning=" + String.join(",", model.reasoningEfforts));
        }
        if (!details.isEmpty()) builder.append("  ").append(String.join("  ", details));
        return builder.toString();
    }
}
