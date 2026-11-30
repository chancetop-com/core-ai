package ai.core.server.gateway;

import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import java.util.List;
import java.util.Objects;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
public final class GatewayStoreTestSupport {
    public static GatewayProviderStore providerStore(List<GatewayProviderConfig> providers) {
        var list = providers == null ? List.<GatewayProviderConfig>of() : providers;
        var store = mock(GatewayProviderStore.class);
        when(store.listAll()).thenReturn(list);
        when(store.get(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return list.stream().filter(provider -> Objects.equals(provider.id, id)).findFirst();
        });
        return store;
    }

    public static GatewayModelStore modelStore(List<GatewayModelConfig> models) {
        var list = models == null ? List.<GatewayModelConfig>of() : models;
        var store = mock(GatewayModelStore.class);
        when(store.listAll()).thenReturn(list);
        when(store.get(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return list.stream().filter(model -> Objects.equals(model.id, id)).findFirst();
        });
        when(store.listByProviderId(anyString())).thenAnswer(invocation -> {
            String providerId = invocation.getArgument(0);
            return list.stream().filter(model -> Objects.equals(model.providerId, providerId)).toList();
        });
        when(store.listByModelId(anyString())).thenAnswer(invocation -> {
            String modelId = invocation.getArgument(0);
            return list.stream().filter(model -> Objects.equals(model.modelId, modelId)).toList();
        });
        when(store.existsEnabledModel(anyString())).thenAnswer(invocation -> {
            String modelId = invocation.getArgument(0);
            return list.stream().anyMatch(model -> Objects.equals(model.modelId, modelId) && !Boolean.FALSE.equals(model.enabled));
        });
        when(store.existsEnabledModelWithEndpoint(anyString(), anyString())).thenAnswer(invocation -> {
            String modelId = invocation.getArgument(0);
            String endpointType = invocation.getArgument(1);
            return list.stream().anyMatch(model -> model.endpointTypes != null
                    && model.endpointTypes.contains(endpointType)
                    && !Boolean.FALSE.equals(model.enabled)
                    && Objects.equals(model.modelId, modelId));
        });
        return store;
    }

    private GatewayStoreTestSupport() {
    }
}
