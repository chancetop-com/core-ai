package ai.core.server.gateway;

import ai.core.server.domain.GatewayProviderConfig;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * @author stephen
 */
class DecisionProviderAdapterFactoryTest {
    @Test
    void resolvesEveryProfilePathAndCredentialHeader() {
        assertEquals("/providers/microsoft/v1/systemone", DecisionProviderAdapterFactory.path("AZURE_FOUNDRY_DECISION"));
        assertEquals("api-key", DecisionProviderAdapterFactory.credentialHeader("AZURE_FOUNDRY_DECISION"));
        assertEquals("/v1/systemone", DecisionProviderAdapterFactory.path("SYSTEMONE"));
        assertEquals("Authorization", DecisionProviderAdapterFactory.credentialHeader("SYSTEMONE"));
        assertEquals("/api/alpha/decisions", DecisionProviderAdapterFactory.path("OPENROUTER_DECISIONS"));
        assertEquals("Authorization", DecisionProviderAdapterFactory.credentialHeader("OPENROUTER_DECISIONS"));
        assertEquals("/v1beta/decisions", DecisionProviderAdapterFactory.path("GEMINI_DECISIONS"));
        assertEquals("x-goog-api-key", DecisionProviderAdapterFactory.credentialHeader("GEMINI_DECISIONS"));
    }

    @Test
    void fallsBackToProviderTypeWhenNoProtocolIsConfigured() {
        assertEquals("AZURE_FOUNDRY_DECISION", DecisionProviderAdapterFactory.protocol(provider("azure")));
        assertEquals("SYSTEMONE", DecisionProviderAdapterFactory.protocol(provider("openai")));
        assertEquals("SYSTEMONE", DecisionProviderAdapterFactory.protocol(provider("openai-compatible")));
        assertEquals("OPENROUTER_DECISIONS", DecisionProviderAdapterFactory.protocol(provider("openrouter")));
    }

    @Test
    void requiresAProtocolForUnrelatedProviderTypes() {
        assertThrows(BadRequestException.class, () -> DecisionProviderAdapterFactory.protocol(provider("gemini")));
    }

    @Test
    void stripsTheAzureChatApiSuffixFromTheResourceBaseUrl() {
        var provider = provider("azure");
        provider.baseUrl = "https://fbruatai.services.ai.azure.com/openai/v1/";
        assertEquals("https://fbruatai.services.ai.azure.com", DecisionProviderAdapterFactory.baseUrl(provider, "AZURE_FOUNDRY_DECISION"));

        provider.baseUrl = "https://fbruatai.services.ai.azure.com/openai";
        assertEquals("https://fbruatai.services.ai.azure.com", DecisionProviderAdapterFactory.baseUrl(provider, "AZURE_FOUNDRY_DECISION"));

        provider.baseUrl = "https://fbruatai.services.ai.azure.com";
        assertEquals("https://fbruatai.services.ai.azure.com", DecisionProviderAdapterFactory.baseUrl(provider, "AZURE_FOUNDRY_DECISION"));
    }

    @Test
    void stripsTheGeminiApiVersionFromTheBaseUrl() {
        var provider = provider("gemini");
        provider.baseUrl = "https://generativelanguage.googleapis.com/v1beta";
        assertEquals("https://generativelanguage.googleapis.com", DecisionProviderAdapterFactory.baseUrl(provider, "GEMINI_DECISIONS"));

        provider.baseUrl = "https://generativelanguage.googleapis.com";
        assertEquals("https://generativelanguage.googleapis.com", DecisionProviderAdapterFactory.baseUrl(provider, "GEMINI_DECISIONS"));
    }

    private GatewayProviderConfig provider(String type) {
        var provider = new GatewayProviderConfig();
        provider.id = "p";
        provider.type = type;
        return provider;
    }
}
