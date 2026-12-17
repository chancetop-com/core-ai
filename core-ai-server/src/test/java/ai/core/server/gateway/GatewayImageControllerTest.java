package ai.core.server.gateway;

import ai.core.media.domain.ImageData;
import ai.core.media.domain.ImageGenerationResponse;
import ai.core.media.domain.Usage;
import ai.core.server.domain.MediaJob;
import ai.core.server.hub.HubCallAuditService;
import ai.core.server.web.auth.AuthContext;
import core.framework.web.MultipartFile;
import core.framework.web.Request;
import core.framework.web.WebContext;
import core.framework.web.exception.TooManyRequestsException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GatewayImageControllerTest {
    @Test
    void parsesOpenAiShapedImageRequestIncludingReferencesAndProviderExtra() {
        var request = new GatewayImageController().imageRequest("""
                {
                  "model": "gpt-image-2.5-flare",
                  "prompt": "turn the lemon into a lime",
                  "n": 1,
                  "size": "1024x1536",
                  "quality": "high",
                  "output_format": "png",
                  "output_compression": 90,
                  "background": "transparent",
                  "input_images": [{"media_id":"gateway-media-v1.img.am9iLTE","name":"source"}],
                  "mask": {"b64_json":"data:image/png;base64,AAAA"},
                  "provider_extra": {"input":{"watermark":false}},
                  "previous_interaction_id": "interaction-1"
                }
                """.getBytes(StandardCharsets.UTF_8), true);

        assertThat(request.model()).isEqualTo("gpt-image-2.5-flare");
        assertThat(request.prompt()).isEqualTo("turn the lemon into a lime");
        assertThat(request.n()).isEqualTo(1);
        assertThat(request.size()).isEqualTo("1024x1536");
        assertThat(request.outputCompression()).isEqualTo(90);
        assertThat(request.inputImages()).hasSize(1);
        assertThat(request.inputImages().getFirst().mediaId()).startsWith("gateway-media-v1.img");
        assertThat(request.mask().b64Json()).startsWith("data:image/png");
        assertThat(request.providerExtra()).contains("watermark");
        assertThat(request.previousInteractionId()).isEqualTo("interaction-1");
    }

    @Test
    void dispatchesImageGenerationThroughGatewayMediaProviderWithOwner() {
        var provider = mock(GatewayMediaProvider.class);
        var controller = new GatewayImageController();
        controller.gatewayMediaProvider = provider;
        var owner = new MediaJobOwner("user-1", null, null);
        when(provider.generateImageWithJob(any(), eq(owner)))
                .thenReturn(new GatewayMediaProvider.SettledImageGeneration(
                        new ImageGenerationResponse(List.of(new ImageData("aW1hZ2U=", null, "revised")), null, null,
                                "gateway-media-v1.img.am9iLTE", List.of()), null));

        controller.generate("""
                {"model":"gpt-image-2.5-flare","prompt":"a purple cat"}
                """.getBytes(StandardCharsets.UTF_8), owner, false);

        var request = ArgumentCaptor.forClass(ai.core.media.domain.ImageGenerationRequest.class);
        verify(provider).generateImageWithJob(request.capture(), eq(owner));
        assertThat(request.getValue().model()).isEqualTo("gpt-image-2.5-flare");
    }

    @Test
    void parsesOpenAiMultipartImageEdit() throws Exception {
        var image = Files.createTempFile("gateway-image-edit-", ".png");
        var mask = Files.createTempFile("gateway-image-mask-", ".png");
        Files.write(image, new byte[]{1, 2, 3});
        Files.write(mask, new byte[]{4, 5, 6});
        var request = mock(Request.class);
        when(request.formParams()).thenReturn(Map.of(
                "model", "gpt-image-2.5-flare", "prompt", "replace the sky", "n", "1", "size", "1024x1024"));
        when(request.files()).thenReturn(Map.of(
                "image[]", new MultipartFile(image, "source.png", "image/png"),
                "mask", new MultipartFile(mask, "mask.png", "image/png")));

        var parsed = new GatewayImageController().multipartImageRequest(request);

        assertThat(parsed.model()).isEqualTo("gpt-image-2.5-flare");
        assertThat(parsed.inputImages()).hasSize(1);
        assertThat(parsed.inputImages().getFirst().b64Json()).startsWith("data:image/png;base64,");
        assertThat(parsed.mask().b64Json()).startsWith("data:image/png;base64,");
    }

    @Test
    void rejectsInvalidImageRequestsBeforeCallingProvider() {
        var controller = new GatewayImageController();
        assertThatThrownBy(() -> controller.imageRequest("{}".getBytes(StandardCharsets.UTF_8), false))
                .isInstanceOf(core.framework.web.exception.BadRequestException.class)
                .hasMessageContaining("model");
        assertThatThrownBy(() -> controller.imageRequest(
                "{\"model\":\"gpt-image-2.5-flare\"}".getBytes(StandardCharsets.UTF_8), false))
                .isInstanceOf(core.framework.web.exception.BadRequestException.class)
                .hasMessageContaining("prompt");
        assertThatThrownBy(() -> controller.imageRequest("""
                {"model":"gpt-image-2.5-flare","prompt":"edit this"}
                """.getBytes(StandardCharsets.UTF_8), true))
                .isInstanceOf(core.framework.web.exception.BadRequestException.class)
                .hasMessageContaining("input_images or mask");
    }

    @Test
    void scopesTheMediaJobOwnerToTheClientSession() {
        var provider = mock(GatewayMediaProvider.class);
        var audit = mock(GatewayCallAuditService.class);
        var controller = new GatewayImageController();
        controller.gatewayMediaProvider = provider;
        controller.gatewayCallAudit = audit;
        var webContext = mock(WebContext.class);
        var request = mock(Request.class);
        controller.webContext = webContext;
        when(webContext.get(AuthContext.USER_ID_KEY)).thenReturn("user-1");
        when(webContext.request()).thenReturn(request);
        when(request.header("x-session-id")).thenReturn(Optional.of("session-7"));
        when(request.body()).thenReturn(Optional.of("""
                {"model":"gpt-image-2","prompt":"a cafe"}
                """.getBytes(StandardCharsets.UTF_8)));
        when(audit.begin(any(), any(), any(), any(), any(), any())).thenReturn("audit-1");
        when(provider.generateImageWithJob(any(), any()))
                .thenReturn(new GatewayMediaProvider.SettledImageGeneration(
                        new ImageGenerationResponse(List.of(new ImageData("aW1n", null, null)), null), null));

        controller.generate(request);

        verify(provider).generateImageWithJob(any(), eq(new MediaJobOwner("user-1", "session-7", null)));
        verify(audit).begin(eq(HubCallAuditService.KIND_MEDIA), eq("generate_image"), eq("image"),
                eq("gpt-image-2"), any(), eq(new MediaJobOwner("user-1", "session-7", null)));
        var result = ArgumentCaptor.forClass(GatewayCallAuditService.Result.class);
        verify(audit).finish(eq("audit-1"), any(), result.capture());
        assertThat(result.getValue().success()).isTrue();
    }

    @Test
    void recordsRateLimitFailuresAs429AndRethrowsThem() {
        var provider = mock(GatewayMediaProvider.class);
        var audit = mock(GatewayCallAuditService.class);
        var controller = new GatewayImageController();
        controller.gatewayMediaProvider = provider;
        controller.gatewayCallAudit = audit;
        var error = new TooManyRequestsException("Gemini image request failed: HTTP 429");
        var webContext = mock(WebContext.class);
        var request = mock(Request.class);
        controller.webContext = webContext;
        when(webContext.get(AuthContext.USER_ID_KEY)).thenReturn("user-1");
        when(webContext.request()).thenReturn(request);
        when(request.body()).thenReturn(Optional.of("""
                {"model":"gpt-image-2","prompt":"a cafe"}
                """.getBytes(StandardCharsets.UTF_8)));
        when(audit.begin(any(), any(), any(), any(), any(), any())).thenReturn("audit-1");
        when(audit.failureStatus(error)).thenCallRealMethod();
        when(provider.generateImageWithJob(any(), any())).thenThrow(error);

        assertThatThrownBy(() -> controller.generate(request)).isSameAs(error);

        var result = ArgumentCaptor.forClass(GatewayCallAuditService.Result.class);
        verify(audit).finish(eq("audit-1"), any(), result.capture());
        assertThat(result.getValue().success()).isFalse();
        assertThat(result.getValue().statusCode()).isEqualTo(429);
        assertThat(result.getValue().errorMessage()).contains("HTTP 429");
    }

    @Test
    @SuppressWarnings("unchecked")
    void reportsSettledCostAndUpstreamCredits() {
        var job = new MediaJob();
        job.costUsd = 0.12;
        job.costSource = "upstream";
        var usage = new Usage(null, 1, null, null, null, null, null, null, null, 7.5);
        var settled = new GatewayMediaProvider.SettledImageGeneration(
                new ImageGenerationResponse(List.of(new ImageData("aW1n", null, null)), usage, null,
                        "gateway-media-v1.img.am9iLTE", List.of()), job);

        var body = new GatewayImageController().responseBody(settled);

        assertThat(body.get("cost_usd")).isEqualTo(0.12);
        assertThat(body.get("cost_source")).isEqualTo("upstream");
        assertThat(body.get("media_id")).isEqualTo("gateway-media-v1.img.am9iLTE");
        assertThat(((Map<String, Object>) body.get("usage")).get("credits_consumed")).isEqualTo(7.5);
    }
}
