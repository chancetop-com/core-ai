package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayProviderRequest;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GatewayProviderServiceTest {
    private GatewayProviderStore providerStore;
    private GatewayModelStore modelStore;

    @Test
    void createMasksApiKeyAndAppliesDefaults() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "OpenAI";
        request.type = "openai";
        request.baseUrl = "https://api.openai.com/v1/";
        request.apiKey = "sk-test-123456";

        var view = service.create(request, "admin-1");

        assertEquals("OpenAI", view.name);
        assertEquals("openai", view.type);
        assertEquals("https://api.openai.com/v1", view.baseUrl);
        assertEquals("openai/", view.modelPrefix);
        assertEquals("sk-t...3456", view.apiKeyMasked);
        assertTrue(view.hasApiKey);
        assertEquals(120L, view.timeoutSeconds);
        assertEquals(10L, view.connectTimeoutSeconds);

        var captor = ArgumentCaptor.forClass(GatewayProviderConfig.class);
        verify(providerStore).insert(captor.capture());
        assertNull(captor.getValue().apiKey);
        assertTrue(service.secretProtector.isProtected(captor.getValue().apiKeyEncrypted));
        assertEquals("sk-test-123456", service.secretProtector.unprotect(captor.getValue().apiKeyEncrypted));
    }

    @Test
    void rejectsApiKeyWithInvisibleCharacterWithoutRepeatingIt() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Azure";
        request.type = "azure";
        request.baseUrl = "https://example.openai.azure.com";
        request.apiKey = "sk-test\u200B-123456";

        var error = assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));

        assertTrue(error.getMessage().startsWith("apiKey contains a character"), error.getMessage());
        assertFalse(error.getMessage().contains("sk-test"), error.getMessage());
        verify(providerStore, never()).insert(any());
    }

    @Test
    void createAcceptsKieTypeAndDerivesPrefix() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "KIE";
        request.type = "KIE";
        request.baseUrl = "https://api.kie.ai";
        request.apiKey = "sk-kie-test";

        var view = service.create(request, "admin-1");

        assertEquals("kie", view.type);
        assertEquals("kie/", view.modelPrefix);
    }

    @Test
    void createAcceptsAnthropicTypeAndDerivesPrefix() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Anthropic";
        request.type = "claude";
        request.baseUrl = "https://api.anthropic.com";
        request.apiKey = "sk-ant-test";

        var view = service.create(request, "admin-1");

        assertEquals("anthropic", view.type);
        assertEquals("anthropic/", view.modelPrefix);
    }

    @Test
    void updateKeepsExistingApiKeyWhenBlank() {
        var service = serviceWithUser(admin("admin-1"));
        var existing = new GatewayProviderConfig();
        existing.id = "provider-1";
        existing.name = "DeepSeek";
        existing.type = "deepseek";
        existing.baseUrl = "https://api.deepseek.com/v1";
        existing.apiKey = "old-secret";
        existing.enabled = Boolean.TRUE;
        when(providerStore.get("provider-1")).thenReturn(Optional.of(existing));

        var request = new GatewayProviderRequest();
        request.name = "DeepSeek Updated";
        request.apiKey = "";

        service.update("provider-1", request, "admin-1");

        var captor = ArgumentCaptor.forClass(GatewayProviderConfig.class);
        verify(providerStore).replace(captor.capture());
        assertEquals("DeepSeek Updated", captor.getValue().name);
        assertEquals("old-secret", captor.getValue().apiKey);
    }

    @Test
    void normalizesDecisionProtocolAndKeepsTheDefaultDecisionModel() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Foundry";
        request.type = "azure";
        request.baseUrl = "https://fbruatai.services.ai.azure.com";
        request.apiKey = "decision-key";
        request.decisionProtocol = "azure_foundry_decision";
        request.defaultDecisionModel = "Decision-1";

        var view = service.create(request, "admin-1");

        assertEquals("AZURE_FOUNDRY_DECISION", view.decisionProtocol);
        assertEquals("Decision-1", view.defaultDecisionModel);
    }

    @Test
    void normalizesTheGeminiDecisionProtocol() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "google-decision";
        request.type = "gemini";
        request.baseUrl = "https://generativelanguage.googleapis.com";
        request.apiKey = "decision-key";
        request.decisionProtocol = "gemini_decisions";
        request.defaultDecisionModel = "gemini-decision-1";

        var view = service.create(request, "admin-1");

        assertEquals("GEMINI_DECISIONS", view.decisionProtocol);
        assertEquals("gemini-decision-1", view.defaultDecisionModel);
    }

    @Test
    void createTreatsBlankProtocolsAsAutomatic() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "azure-decision";
        request.type = "azure";
        request.baseUrl = "https://fbruatai.services.ai.azure.com";
        request.apiKey = "decision-key";
        request.mediaProtocol = "";
        request.mediaAuthType = "";
        request.decisionProtocol = "";
        request.defaultDecisionModel = "Decision-1";

        var view = service.create(request, "admin-1");

        assertNull(view.mediaProtocol);
        assertNull(view.mediaAuthType);
        assertNull(view.decisionProtocol);
        assertEquals("Decision-1", view.defaultDecisionModel);
    }

    @Test
    void rejectsUnknownDecisionProtocol() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Foundry";
        request.type = "azure";
        request.baseUrl = "https://fbruatai.services.ai.azure.com";
        request.decisionProtocol = "MADE_UP";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void rejectsInvalidExtraBodyJson() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "OpenAI";
        request.type = "openai";
        request.baseUrl = "https://api.openai.com/v1";
        request.requestExtraBody = "[1, 2]";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void blocksPrivateNetworkUnlessAllowed() {
        assertThrows(BadRequestException.class, () -> GatewayNetworkGuard.validateOutboundUrl("http://127.0.0.1:4000/models", false));
        GatewayNetworkGuard.validateOutboundUrl("http://127.0.0.1:4000/models", true);
    }

    @Test
    void rejectsNonAdmin() {
        var service = serviceWithUser(user("user-1"));
        var request = new GatewayProviderRequest();
        request.name = "OpenAI";
        request.type = "openai";
        request.baseUrl = "https://api.openai.com/v1";

        assertThrows(ForbiddenException.class, () -> service.create(request, "user-1"));
    }

    @Test
    void deleteRejectsProviderWithModelsUnlessCascading() {
        var service = serviceWithUser(admin("admin-1"));
        when(providerStore.get("provider-1")).thenReturn(Optional.of(provider("provider-1")));
        var model = new GatewayModelConfig();
        model.id = "model-1";
        when(modelStore.listByProviderId("provider-1")).thenReturn(List.of(model));

        assertThrows(BadRequestException.class, () -> service.delete("provider-1", "admin-1", false));
    }

    @Test
    void deleteCascadesModelsWhenRequested() {
        var service = serviceWithUser(admin("admin-1"));
        when(providerStore.get("provider-1")).thenReturn(Optional.of(provider("provider-1")));
        var model = new GatewayModelConfig();
        model.id = "model-1";
        when(modelStore.listByProviderId("provider-1")).thenReturn(List.of(model));

        service.delete("provider-1", "admin-1", true);

        verify(modelStore).deleteByProviderId("provider-1");
        verify(providerStore).delete("provider-1");
    }

    @Test
    void deleteRejectsMissingProvider() {
        var service = serviceWithUser(admin("admin-1"));
        when(providerStore.get("missing")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> service.delete("missing", "admin-1", false));
    }

    @Test
    void createAppliesPoolBillingAndManagementDefaults() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Official DeepSeek";
        request.type = "deepseek";
        request.baseUrl = "https://api.deepseek.com/v1";
        request.pool = "official";
        request.monthlyFixedCostUsd = 0D;

        var view = service.create(request, "admin-1");

        assertEquals("official", view.pool);
        assertEquals(100L, view.poolPriority);
        assertEquals("PAY_PER_TOKEN", view.billingMode);
        assertEquals("EXPLICIT_ROWS", view.modelManagementMode);
        assertNull(view.modelBindings);
    }

    @Test
    void rejectsInvalidPoolNameRegex() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Bad Pool";
        request.type = "openai";
        request.baseUrl = "https://api.openai.com/v1";
        request.pool = "Invalid_Pool";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void rejectsUnsupportedBillingModeAndModelManagementMode() {
        var service = serviceWithUser(admin("admin-1"));
        var badBilling = new GatewayProviderRequest();
        badBilling.name = "Neolink";
        badBilling.type = "openai-compatible";
        badBilling.baseUrl = "https://neolink.example.com/v1";
        badBilling.billingMode = "PREPAID";
        assertThrows(BadRequestException.class, () -> service.create(badBilling, "admin-1"));

        var badMode = new GatewayProviderRequest();
        badMode.name = "Neolink";
        badMode.type = "openai-compatible";
        badMode.baseUrl = "https://neolink.example.com/v1";
        badMode.modelManagementMode = "HYBRID";
        assertThrows(BadRequestException.class, () -> service.create(badMode, "admin-1"));
    }

    @Test
    void rejectsBindingsProviderWithEmptyBindings() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Neolink";
        request.type = "openai-compatible";
        request.baseUrl = "https://neolink.example.com/v1";
        request.pool = "coding";
        request.billingMode = "SUBSCRIPTION";
        request.monthlyFixedCostUsd = 199D;
        request.modelManagementMode = "BINDINGS";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void rejectsBindingsReferencingModelAbsentFromOfficialPool() {
        var service = serviceWithUser(admin("admin-1"));
        var official = provider("official-1");
        official.pool = "official";
        official.enabled = Boolean.TRUE;
        when(providerStore.listAll()).thenReturn(List.of(official));

        var officialModel = new GatewayModelConfig();
        officialModel.id = "m-1";
        officialModel.providerId = "official-1";
        officialModel.modelId = "deepseek-chat";
        officialModel.enabled = Boolean.TRUE;
        when(modelStore.listAll()).thenReturn(List.of(officialModel));

        var request = new GatewayProviderRequest();
        request.name = "Neolink";
        request.type = "openai-compatible";
        request.baseUrl = "https://neolink.example.com/v1";
        request.pool = "coding";
        request.billingMode = "SUBSCRIPTION";
        request.modelManagementMode = "BINDINGS";
        request.modelBindings = Map.of("deepseek-chat", "neolink/deepseek-chat", "ghost-model", "neolink/ghost");

        var error = assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
        assertTrue(error.getMessage().contains("ghost-model"));
    }

    @Test
    void createsBindingsProviderWhenModelsExistInOfficialPool() {
        var service = serviceWithUser(admin("admin-1"));
        var official = provider("official-1");
        official.pool = "official";
        official.enabled = Boolean.TRUE;
        when(providerStore.listAll()).thenReturn(List.of(official));

        var officialModel = new GatewayModelConfig();
        officialModel.id = "m-1";
        officialModel.providerId = "official-1";
        officialModel.modelId = "deepseek-chat";
        officialModel.enabled = Boolean.TRUE;
        when(modelStore.listAll()).thenReturn(List.of(officialModel));

        var request = new GatewayProviderRequest();
        request.name = "Neolink";
        request.type = "openai-compatible";
        request.baseUrl = "https://neolink.example.com/v1";
        request.pool = "coding";
        request.poolPriority = 50L;
        request.billingMode = "subscription";
        request.monthlyFixedCostUsd = 299D;
        request.modelManagementMode = "bindings";
        request.modelBindings = Map.of("deepseek-chat", "neolink/deepseek-chat");

        var view = service.create(request, "admin-1");

        assertEquals("coding", view.pool);
        assertEquals(50L, view.poolPriority);
        assertEquals("SUBSCRIPTION", view.billingMode);
        assertEquals(299D, view.monthlyFixedCostUsd);
        assertEquals("BINDINGS", view.modelManagementMode);
        assertEquals(Map.of("deepseek-chat", "neolink/deepseek-chat"), view.modelBindings);
    }

    @Test
    void rejectsModelBindingsOnExplicitRowsProvider() {
        var service = serviceWithUser(admin("admin-1"));
        var request = new GatewayProviderRequest();
        request.name = "Official";
        request.type = "openai";
        request.baseUrl = "https://api.openai.com/v1";
        request.pool = "official";
        request.modelManagementMode = "EXPLICIT_ROWS";
        request.modelBindings = Map.of("gpt-5", "gpt-5");

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    private GatewayProviderService serviceWithUser(User user) {
        var service = new GatewayProviderService();
        providerStore = mock(GatewayProviderStore.class);
        modelStore = mock(GatewayModelStore.class);
        var userStore = mock(UserStore.class);
        service.providerStore = providerStore;
        service.modelStore = modelStore;
        service.userStore = userStore;
        service.secretProtector = new GatewaySecretProtector("test-secret");
        when(userStore.get(user.id)).thenReturn(Optional.of(user));
        when(modelStore.listByProviderId(any())).thenReturn(List.of());
        return service;
    }

    private User admin(String id) {
        var user = new User();
        user.id = id;
        user.role = "admin";
        return user;
    }

    private User user(String id) {
        var user = new User();
        user.id = id;
        user.role = "user";
        return user;
    }

    private GatewayProviderConfig provider(String id) {
        var provider = new GatewayProviderConfig();
        provider.id = id;
        provider.name = "Provider";
        return provider;
    }
}
