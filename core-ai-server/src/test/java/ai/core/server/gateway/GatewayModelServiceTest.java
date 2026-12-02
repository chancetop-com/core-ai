package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayModelRequest;
import ai.core.api.server.gateway.ImportGatewayModelsRequest;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GatewayModelServiceTest {
    private GatewayModelStore modelStore;
    private GatewayProviderStore providerStore;

    @Test
    void createAppliesDefaultsAndNormalizesEndpointTypes() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "fast-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "deepseek/deepseek-v4-flash";
        request.endpointTypes = List.of("chat", "responses", "chat.completions");

        var view = service.create(request, "admin-1");

        assertEquals("fast-chat", view.modelId);
        assertEquals("LiteLLM", view.providerName);
        assertEquals(List.of("chat.completions", "responses"), view.endpointTypes);
        assertEquals(100L, view.priority);

        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).insert(captor.capture());
        assertEquals(Boolean.TRUE, captor.getValue().enabled);
    }

    @Test
    void createPersistsMessagesFallbackAndClearsOtherModels() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "deepseek-fallback";
        request.providerId = "provider-1";
        request.upstreamModel = "deepseek/deepseek-v4-flash";
        request.messagesFallback = Boolean.TRUE;

        var view = service.create(request, "admin-1");

        assertEquals(Boolean.TRUE, view.messagesFallback);
        verify(modelStore).clearMessagesFallbackExcept(view.id);
    }

    @Test
    void rejectsMissingProvider() {
        var service = serviceWithUser(admin("admin-1"), null);
        var request = new GatewayModelRequest();
        request.modelId = "fast-chat";
        request.providerId = "missing";
        request.upstreamModel = "gpt-4o";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void rejectsInvalidEndpointType() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "fast-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "gpt-4o";
        request.endpointTypes = List.of("images");

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void createPersistsOrderedFallbackModelIds() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var backup = new GatewayModelConfig();
        backup.id = "backup-1";
        backup.modelId = "gpt-6";
        when(modelStore.listByModelId("gpt-6")).thenReturn(List.of(backup));

        var request = new GatewayModelRequest();
        request.modelId = "deepseek-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "deepseek/deepseek-chat";
        request.fallbackModelIds = List.of(" gpt-6 ", "gpt-6");

        var view = service.create(request, "admin-1");

        assertEquals(List.of("gpt-6"), view.fallbackModelIds);
        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).insert(captor.capture());
        assertEquals(List.of("gpt-6"), captor.getValue().fallbackModelIds);
    }

    @Test
    void rejectsFallbackToItself() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "deepseek-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "deepseek/deepseek-chat";
        request.fallbackModelIds = List.of("deepseek-chat");

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void rejectsUnknownFallbackModel() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "deepseek-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "deepseek/deepseek-chat";
        request.fallbackModelIds = List.of("missing-model");

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void updateClearsNullableNumericFields() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var existing = new GatewayModelConfig();
        existing.id = "model-1";
        existing.modelId = "fast-chat";
        existing.providerId = "provider-1";
        existing.upstreamModel = "gpt-4o";
        existing.endpointTypes = List.of("chat.completions");
        existing.enabled = Boolean.TRUE;
        existing.priority = 10L;
        existing.contextWindow = 128_000L;
        existing.inputPricePer1MTokens = 1.25D;
        existing.outputPricePer1MTokens = 5D;
        when(modelStore.get("model-1")).thenReturn(Optional.of(existing));

        var request = new GatewayModelRequest();
        request.fields = Map.of("priority", Boolean.TRUE, "contextWindow", Boolean.TRUE, "inputPricePer1MTokens", Boolean.TRUE, "outputPricePer1MTokens", Boolean.TRUE);

        service.update("model-1", request, "admin-1");

        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).replace(captor.capture());
        assertEquals(100L, captor.getValue().priority);
        assertNull(captor.getValue().contextWindow);
        assertNull(captor.getValue().inputPricePer1MTokens);
        assertNull(captor.getValue().outputPricePer1MTokens);
    }

    @Test
    void createAppliesResponseFormatNormalization() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "deepseek-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "deepseek/deepseek-chat";
        request.responseFormat = "JSON_OBJECT";

        var view = service.create(request, "admin-1");

        assertEquals("json_object", view.responseFormat);
        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).insert(captor.capture());
        assertEquals("json_object", captor.getValue().responseFormat);
    }

    @Test
    void rejectsInvalidResponseFormat() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "fast-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "gpt-4o";
        request.responseFormat = "yaml";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void updateClearsResponseFormat() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var existing = new GatewayModelConfig();
        existing.id = "model-1";
        existing.modelId = "fast-chat";
        existing.providerId = "provider-1";
        existing.upstreamModel = "deepseek/deepseek-chat";
        existing.endpointTypes = List.of("chat.completions");
        existing.enabled = Boolean.TRUE;
        existing.responseFormat = "json_object";
        when(modelStore.get("model-1")).thenReturn(Optional.of(existing));

        var request = new GatewayModelRequest();
        request.fields = Map.of("responseFormat", Boolean.TRUE);

        service.update("model-1", request, "admin-1");

        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).replace(captor.capture());
        assertNull(captor.getValue().responseFormat);
    }

    @Test
    void createAppliesTemperature() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "Azure"));
        var request = new GatewayModelRequest();
        request.modelId = "gpt-6.1-sol";
        request.providerId = "provider-1";
        request.upstreamModel = "gpt-6.1-sol";
        request.temperature = 1D;

        var view = service.create(request, "admin-1");

        assertEquals(1D, view.temperature);
        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).insert(captor.capture());
        assertEquals(1D, captor.getValue().temperature);
    }

    @Test
    void rejectsOutOfRangeTemperature() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "Azure"));
        var request = new GatewayModelRequest();
        request.modelId = "gpt-6.1-sol";
        request.providerId = "provider-1";
        request.upstreamModel = "gpt-6.1-sol";
        request.temperature = 2.5D;

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void updateClearsTemperature() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "Azure"));
        var existing = new GatewayModelConfig();
        existing.id = "model-1";
        existing.modelId = "gpt-6.1-sol";
        existing.providerId = "provider-1";
        existing.upstreamModel = "gpt-6.1-sol";
        existing.endpointTypes = List.of("chat.completions");
        existing.enabled = Boolean.TRUE;
        existing.temperature = 1D;
        when(modelStore.get("model-1")).thenReturn(Optional.of(existing));

        var request = new GatewayModelRequest();
        request.fields = Map.of("temperature", Boolean.TRUE);

        service.update("model-1", request, "admin-1");

        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).replace(captor.capture());
        assertNull(captor.getValue().temperature);
    }

    @Test
    void updateDefaultFalseUnmarksDefaultModel() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var existing = new GatewayModelConfig();
        existing.id = "model-1";
        existing.modelId = "fast-chat";
        existing.providerId = "provider-1";
        existing.upstreamModel = "gpt-4o";
        existing.endpointTypes = List.of("chat.completions");
        existing.enabled = Boolean.TRUE;
        existing.isDefault = Boolean.TRUE;
        when(modelStore.get("model-1")).thenReturn(Optional.of(existing));

        var view = service.updateDefault("model-1", false, "admin-1");

        assertEquals(Boolean.FALSE, view.isDefault);
        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).replace(captor.capture());
        assertEquals(Boolean.FALSE, captor.getValue().isDefault);
    }

    @Test
    void updateDefaultFalseLeavesNonDefaultModelUntouched() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        var existing = new GatewayModelConfig();
        existing.id = "model-1";
        existing.modelId = "fast-chat";
        existing.providerId = "provider-1";
        existing.upstreamModel = "gpt-4o";
        existing.endpointTypes = List.of("chat.completions");
        existing.enabled = Boolean.TRUE;
        existing.isDefault = Boolean.FALSE;
        when(modelStore.get("model-1")).thenReturn(Optional.of(existing));

        var view = service.updateDefault("model-1", false, "admin-1");

        assertEquals(Boolean.FALSE, view.isDefault);
        verify(modelStore, never()).replace(any(GatewayModelConfig.class));
    }

    @Test
    void rejectsNonAdminForUpdateDefault() {
        var service = serviceWithUser(user("user-1"), provider("provider-1", "LiteLLM"));

        assertThrows(ForbiddenException.class, () -> service.updateDefault("model-1", false, "user-1"));
    }

    @Test
    void importUsesOfficialModelIdAsDefaultAlias() {
        var service = serviceWithUser(admin("admin-1"), provider("provider-1", "LiteLLM"));
        service.gatewayModelDiscoveryService = new StubModelDiscoveryService();
        when(modelStore.listByProviderId("provider-1")).thenReturn(List.of());
        var request = new ImportGatewayModelsRequest();
        var model = new ImportGatewayModelsRequest.Model();
        model.upstreamModel = "deepseek/deepseek-chat";
        request.models = List.of(model);

        var response = service.importModels("provider-1", request, "admin-1");

        assertEquals(1, response.models.size());
        assertEquals("deepseek/deepseek-chat", response.models.get(0).modelId);
        assertEquals("deepseek/deepseek-chat", response.models.get(0).upstreamModel);
        assertEquals(List.of("chat.completions"), response.models.get(0).endpointTypes);
        assertTrue(response.models.get(0).supportsStream);
        assertTrue(response.models.get(0).supportsTools);
        assertEquals(64_000L, response.models.get(0).contextWindow);
        assertEquals(1D, response.models.get(0).inputPricePer1MTokens);

        var captor = ArgumentCaptor.forClass(GatewayModelConfig.class);
        verify(modelStore).insert(captor.capture());
        assertEquals("deepseek/deepseek-chat", captor.getValue().modelId);
    }

    @Test
    void rejectsNonAdmin() {
        var service = serviceWithUser(user("user-1"), provider("provider-1", "LiteLLM"));
        var request = new GatewayModelRequest();
        request.modelId = "fast-chat";
        request.providerId = "provider-1";
        request.upstreamModel = "gpt-4o";

        assertThrows(ForbiddenException.class, () -> service.create(request, "user-1"));
    }

    @Test
    void rejectsGeminiResponsesEndpoint() {
        var service = serviceWithUser(admin("admin-1"), vertexGeminiProvider());
        var request = new GatewayModelRequest();
        request.modelId = "gemini-resp";
        request.providerId = "google";
        request.upstreamModel = "gemini-3.8-flash";
        request.endpointTypes = List.of("responses");

        var exception = assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
        assertTrue(exception.getMessage().contains("responses"));
    }

    @Test
    void rejectsVertexGeminiChatWithoutProjectId() {
        var provider = vertexGeminiProvider();
        provider.vertexProjectId = null;
        var service = serviceWithUser(admin("admin-1"), provider);
        var request = new GatewayModelRequest();
        request.modelId = "gemini-chat";
        request.providerId = "google";
        request.upstreamModel = "gemini-3.8-flash";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void rejectsVertexGeminiChatWithoutCredentials() {
        var provider = vertexGeminiProvider();
        provider.googleCredentialsEncrypted = null;
        var service = serviceWithUser(admin("admin-1"), provider);
        var request = new GatewayModelRequest();
        request.modelId = "gemini-chat";
        request.providerId = "google";
        request.upstreamModel = "gemini-3.8-flash";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void rejectsDeveloperGeminiChatWithoutApiKey() {
        var provider = new GatewayProviderConfig();
        provider.id = "google-dev";
        provider.name = "google-dev";
        provider.type = "gemini";
        provider.baseUrl = "https://generativelanguage.googleapis.com/v1beta";
        provider.enabled = Boolean.TRUE;
        var service = serviceWithUser(admin("admin-1"), provider);
        var request = new GatewayModelRequest();
        request.modelId = "gemini-chat";
        request.providerId = "google-dev";
        request.upstreamModel = "gemini-3.8-flash";

        assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
    }

    @Test
    void acceptsVertexGeminiChatWithFullCredentials() {
        var service = serviceWithUser(admin("admin-1"), vertexGeminiProvider());
        var request = new GatewayModelRequest();
        request.modelId = "gemini-chat";
        request.providerId = "google";
        request.upstreamModel = "gemini-3.8-flash";

        var view = service.create(request, "admin-1");

        assertEquals("gemini-chat", view.modelId);
    }

    @Test
    void ignoresMediaEndpointsForGeminiProvider() {
        var provider = new GatewayProviderConfig();
        provider.id = "google-dev";
        provider.name = "google-dev";
        provider.type = "gemini";
        provider.baseUrl = "https://generativelanguage.googleapis.com/v1beta";
        provider.enabled = Boolean.TRUE;
        var service = serviceWithUser(admin("admin-1"), provider);
        var request = new GatewayModelRequest();
        request.modelId = "gemini-video";
        request.providerId = "google-dev";
        request.upstreamModel = "gemini-3.8-flash";
        request.endpointTypes = List.of("video.generations");

        var view = service.create(request, "admin-1");

        assertEquals("gemini-video", view.modelId);
    }

    @Test
    void acceptsAnthropicMessagesEndpoint() {
        var provider = anthropicProvider();
        var service = serviceWithUser(admin("admin-1"), provider);
        var request = new GatewayModelRequest();
        request.modelId = "claude-sonnet";
        request.providerId = "anthropic";
        request.upstreamModel = "claude-sonnet-4-6";
        request.endpointTypes = List.of("message");

        var view = service.create(request, "admin-1");

        assertEquals("claude-sonnet", view.modelId);
        assertEquals(List.of("messages"), view.endpointTypes);
    }

    @Test
    void rejectsAnthropicChatEndpoint() {
        var service = serviceWithUser(admin("admin-1"), anthropicProvider());
        var request = new GatewayModelRequest();
        request.modelId = "claude-chat";
        request.providerId = "anthropic";
        request.upstreamModel = "claude-sonnet-4-6";
        request.endpointTypes = List.of("chat.completions");

        var exception = assertThrows(BadRequestException.class, () -> service.create(request, "admin-1"));
        assertTrue(exception.getMessage().contains("messages"));
    }

    private GatewayProviderConfig anthropicProvider() {
        var provider = new GatewayProviderConfig();
        provider.id = "anthropic";
        provider.name = "anthropic";
        provider.type = "anthropic";
        provider.baseUrl = "https://api.anthropic.com";
        provider.enabled = Boolean.TRUE;
        return provider;
    }

    private GatewayProviderConfig vertexGeminiProvider() {
        var provider = new GatewayProviderConfig();
        provider.id = "google";
        provider.name = "google";
        provider.type = "gemini";
        provider.baseUrl = "https://aiplatform.googleapis.com/v1beta1";
        provider.enabled = Boolean.TRUE;
        provider.vertexProjectId = "my-project";
        provider.vertexLocation = "us-central1";
        provider.googleCredentialsEncrypted = "enc:v1:credentials";
        return provider;
    }

    private GatewayModelService serviceWithUser(User user, GatewayProviderConfig provider) {
        var service = new GatewayModelService();
        modelStore = mock(GatewayModelStore.class);
        providerStore = mock(GatewayProviderStore.class);
        var userStore = mock(UserStore.class);
        service.modelStore = modelStore;
        service.providerStore = providerStore;
        service.userStore = userStore;
        when(userStore.get(user.id)).thenReturn(Optional.of(user));
        when(modelStore.listByProviderId(any())).thenReturn(List.of());
        if (provider != null) {
            when(providerStore.get(provider.id)).thenReturn(Optional.of(provider));
            when(providerStore.listAll()).thenReturn(List.of(provider));
        } else {
            when(providerStore.get("missing")).thenReturn(Optional.empty());
            when(providerStore.listAll()).thenReturn(List.of());
        }
        return service;
    }

    private GatewayProviderConfig provider(String id, String name) {
        var provider = new GatewayProviderConfig();
        provider.id = id;
        provider.name = name;
        provider.enabled = Boolean.TRUE;
        return provider;
    }

    @Test
    void deleteRejectsLastOfficialModelReferencedByBindingsProvider() {
        var official = provider("official-1", "Official");
        official.pool = "official";
        var neolink = provider("coding-1", "Neolink");
        neolink.pool = "coding";
        neolink.modelManagementMode = "BINDINGS";
        neolink.modelBindings = Map.of("deepseek-chat", "neolink/deepseek-chat");

        var service = serviceWithUser(admin("admin-1"), official);
        when(providerStore.listAll()).thenReturn(List.of(official, neolink));

        var row = new GatewayModelConfig();
        row.id = "model-1";
        row.providerId = "official-1";
        row.modelId = "deepseek-chat";
        row.enabled = Boolean.TRUE;
        when(modelStore.get("model-1")).thenReturn(Optional.of(row));
        when(modelStore.listByModelId("deepseek-chat")).thenReturn(List.of(row));

        var error = assertThrows(BadRequestException.class, () -> service.delete("model-1", "admin-1"));
        assertTrue(error.getMessage().contains("Neolink"));
        verify(modelStore, never()).delete("model-1");
    }

    @Test
    void deleteAllowsOfficialModelWhenAnotherOfficialRowExists() {
        var officialA = provider("official-1", "Official-A");
        officialA.pool = "official";
        var officialB = provider("official-2", "Official-B");
        officialB.pool = "official";
        var neolink = provider("coding-1", "Neolink");
        neolink.pool = "coding";
        neolink.modelManagementMode = "BINDINGS";
        neolink.modelBindings = Map.of("deepseek-chat", "neolink/deepseek-chat");

        var service = serviceWithUser(admin("admin-1"), officialA);
        when(providerStore.listAll()).thenReturn(List.of(officialA, officialB, neolink));

        var rowA = new GatewayModelConfig();
        rowA.id = "model-1";
        rowA.providerId = "official-1";
        rowA.modelId = "deepseek-chat";
        rowA.enabled = Boolean.TRUE;
        var rowB = new GatewayModelConfig();
        rowB.id = "model-2";
        rowB.providerId = "official-2";
        rowB.modelId = "deepseek-chat";
        rowB.enabled = Boolean.TRUE;
        when(modelStore.get("model-1")).thenReturn(Optional.of(rowA));
        when(modelStore.listByModelId("deepseek-chat")).thenReturn(List.of(rowA, rowB));

        service.delete("model-1", "admin-1");

        verify(modelStore).delete("model-1");
    }

    @Test
    void rejectsImportAndCreateOnBindingsProvider() {
        var neolink = provider("coding-1", "Neolink");
        neolink.pool = "coding";
        neolink.modelManagementMode = "BINDINGS";
        var service = serviceWithUser(admin("admin-1"), neolink);

        var importRequest = new ImportGatewayModelsRequest();
        var item = new ImportGatewayModelsRequest.Model();
        item.upstreamModel = "deepseek/deepseek-chat";
        importRequest.models = List.of(item);
        assertThrows(BadRequestException.class, () -> service.importModels("coding-1", importRequest, "admin-1"));

        var createRequest = new GatewayModelRequest();
        createRequest.modelId = "deepseek-chat";
        createRequest.providerId = "coding-1";
        createRequest.upstreamModel = "deepseek/deepseek-chat";
        assertThrows(BadRequestException.class, () -> service.create(createRequest, "admin-1"));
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

    private static final class StubModelDiscoveryService extends GatewayModelDiscoveryService {
        @Override
        List<GatewayModelMetadata> discover(GatewayProviderConfig provider) {
            return List.of(new GatewayModelMetadata(
                    "deepseek/deepseek-chat",
                    "DeepSeek Chat",
                    List.of("chat.completions"),
                    64_000L,
                    true,
                    true,
                    false,
                    null,
                    1D,
                    2D
            ));
        }
    }
}
