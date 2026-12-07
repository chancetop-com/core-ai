package ai.core.server.trace.service;

import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.gateway.GatewayModelStore;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModelPricingServiceTest {
    @Test
    void resolvesPriceByServingProvider() {
        var service = service(model("provider-1", 2D, 4D), model("provider-2", 1D, 2D));

        var price = service.resolve("deepseek-flash", "provider-1", 1_000_000L, 1_000_000L, 0L, null, null);

        assertEquals(6D, price.costUsd(), 1e-9);
        assertEquals("gateway_model", price.source());
        assertEquals("deepseek-flash", price.modelId());
    }

    @Test
    void fallsBackToAliasPriceWhenProviderUnknown() {
        var service = service(model("provider-1", 2D, 4D), model("provider-2", 1D, 2D));

        var price = service.resolve("deepseek-flash", 1_000_000L, 1_000_000L, 0L, null, null);

        assertEquals(3D, price.costUsd(), 1e-9);
        assertEquals("gateway_model", price.source());
    }

    @Test
    void pricesTheModelThatActuallyServedAfterFailover() {
        var store = mock(GatewayModelStore.class);
        var primary = model("provider-1", 0.15D, 0.6D);
        var fallback = model("azure", 2.5D, 10D);
        fallback.modelId = "gpt-6-luna";
        when(store.listByModelId("deepseek-flash")).thenReturn(List.of(primary));
        when(store.listByProviderId("provider-1")).thenReturn(List.of(primary));
        when(store.listByModelId("gpt-6-luna")).thenReturn(List.of(fallback));
        var service = new ModelPricingService();
        service.gatewayModelStore = store;

        var price = service.resolve("deepseek-flash", "gpt-6-luna", "azure", 1_000_000L, 1_000_000L, 0L, null, null);

        assertEquals(12.5D, price.costUsd(), 1e-9);
        assertEquals("gpt-6-luna", price.modelId());
    }

    @Test
    void cliSpanPricesTheAliasRowOnTheServingProviderNotTheUpstreamNameRow() {
        var store = aliasStore();
        var service = new ModelPricingService();
        service.gatewayModelStore = store;

        var price = service.resolve("deepseek-flash-3p-promax", "deepseek-flash", "provider-promax",
                1_000_000L, 1_000_000L, 0L, null, null);

        assertEquals(6D, price.costUsd(), 1e-9);
        assertEquals("deepseek-flash-3p-promax", price.modelId());
    }

    @Test
    void gatewayProxiedSpanStillPricesTheServedAliasRow() {
        var store = aliasStore();
        var service = new ModelPricingService();
        service.gatewayModelStore = store;

        var price = service.resolve("deepseek-flash", "deepseek-flash-3p-promax", "provider-promax",
                1_000_000L, 1_000_000L, 0L, null, null);

        assertEquals(6D, price.costUsd(), 1e-9);
        assertEquals("deepseek-flash-3p-promax", price.modelId());
    }

    @Test
    void gatewayProxiedSpanKeepsServedAliasWhenProviderAlsoRegistersTheUpstreamName() {
        var store = aliasStore();
        var upstreamNameRowOnSameProvider = model("provider-promax", 0.15D, 0.6D);
        upstreamNameRowOnSameProvider.upstreamModel = "deepseek-flash";
        when(store.listByProviderId("provider-promax")).thenReturn(List.of(aliasRow(), upstreamNameRowOnSameProvider));
        var service = new ModelPricingService();
        service.gatewayModelStore = store;

        var price = service.resolve("deepseek-flash", "deepseek-flash-3p-promax", "provider-promax",
                1_000_000L, 1_000_000L, 0L, null, null);

        assertEquals(6D, price.costUsd(), 1e-9);
        assertEquals("deepseek-flash-3p-promax", price.modelId());
    }

    @Test
    void legacyPrefixedSpanEstimatesFromTheUpstreamNameWhenTheAliasIsUnknown() {
        var store = mock(GatewayModelStore.class);
        when(store.listByModelId(anyString())).thenReturn(List.of());
        when(store.listByProviderId(anyString())).thenReturn(List.of());
        var service = new ModelPricingService();
        service.gatewayModelStore = store;

        var price = service.resolve("neolink/gpt-6-luna", "gpt-6-luna", "provider-1", 1000L, 200L, 400L, null, null);

        assertEquals("model_catalog", price.source());
        assertEquals("gpt-6-luna", price.modelId());
    }

    private GatewayModelStore aliasStore() {
        var store = mock(GatewayModelStore.class);
        var alias = aliasRow();
        var official = model("provider-official", 0.15D, 0.6D);
        when(store.listByModelId("deepseek-flash-3p-promax")).thenReturn(List.of(alias));
        when(store.listByModelId("deepseek-flash")).thenReturn(List.of(official));
        when(store.listByProviderId("provider-promax")).thenReturn(List.of(alias));
        when(store.listByProviderId("provider-official")).thenReturn(List.of(official));
        return store;
    }

    private GatewayModelConfig aliasRow() {
        var alias = model("provider-promax", 2D, 4D);
        alias.id = "provider-promax-alias";
        alias.modelId = "deepseek-flash-3p-promax";
        alias.upstreamModel = "deepseek-flash";
        return alias;
    }

    private ModelPricingService service(GatewayModelConfig... models) {
        var store = mock(GatewayModelStore.class);
        when(store.listByModelId("deepseek-flash")).thenReturn(List.of(models[1], models[0]));
        when(store.listByProviderId("provider-1")).thenReturn(List.of(models[0]));
        when(store.listByProviderId("provider-2")).thenReturn(List.of(models[1]));
        var service = new ModelPricingService();
        service.gatewayModelStore = store;
        return service;
    }

    private GatewayModelConfig model(String providerId, double inputPrice, double outputPrice) {
        var model = new GatewayModelConfig();
        model.id = providerId + "-deepseek-flash";
        model.modelId = "deepseek-flash";
        model.providerId = providerId;
        model.inputPricePer1MTokens = inputPrice;
        model.outputPricePer1MTokens = outputPrice;
        return model;
    }
}
