package ai.core.server.web;

import ai.core.api.server.CapabilitiesWebService;
import ai.core.api.server.ServerCapabilities;
import ai.core.server.async.AsyncKafkaControlStore;

/**
 * Exposes non-sensitive server capabilities to web clients, including whether the global Admin
 * Kafka async channel is enabled and its configured public topic names.
 *
 * @author stephen
 */
public class CapabilitiesWebServiceImpl implements CapabilitiesWebService {
    public boolean authDisabled;
    public boolean sandboxTerminalEnabled;
    public boolean datasetReports;
    public String sandboxTerminalGatewayUrl = "";
    private volatile AsyncKafkaControlStore asyncKafkaControlStore;

    public void setAsyncKafkaControlStore(AsyncKafkaControlStore asyncKafkaControlStore) {
        this.asyncKafkaControlStore = asyncKafkaControlStore;
    }

    @Override
    public ServerCapabilities get() {
        var caps = new ServerCapabilities();
        caps.chat = Boolean.TRUE;
        caps.traces = Boolean.TRUE;
        caps.prompts = Boolean.TRUE;
        caps.dashboard = Boolean.TRUE;
        caps.plugins = Boolean.TRUE;
        caps.datasetReports = datasetReports ? Boolean.TRUE : Boolean.FALSE;
        caps.authRequired = authDisabled ? Boolean.FALSE : Boolean.TRUE;
        caps.sandboxTerminalEnabled = sandboxTerminalEnabled ? Boolean.TRUE : Boolean.FALSE;
        caps.sandboxTerminalGatewayUrl = sandboxTerminalGatewayUrl;
        caps.asyncKafka = resolveAsyncKafka();
        return caps;
    }

    private ServerCapabilities.AsyncKafkaCapabilities resolveAsyncKafka() {
        var view = new ServerCapabilities.AsyncKafkaCapabilities();
        var store = asyncKafkaControlStore;
        if (store == null) {
            view.enabled = Boolean.FALSE;
            view.inboundEnabled = Boolean.FALSE;
            view.outboundEnabled = Boolean.FALSE;
            return view;
        }
        var control = store.get();
        boolean enabled = Boolean.TRUE.equals(control.enabled);
        view.enabled = enabled;
        view.inboundEnabled = enabled && Boolean.TRUE.equals(control.inboundEnabled);
        view.outboundEnabled = enabled && Boolean.TRUE.equals(control.outboundEnabled);
        view.requestTopic = enabled ? control.requestTopic : null;
        view.resultTopic = enabled ? control.resultTopic : null;
        return view;
    }
}
