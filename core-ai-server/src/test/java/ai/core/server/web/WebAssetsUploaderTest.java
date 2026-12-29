package ai.core.server.web;

import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebAssetsUploaderTest {
    private static final String REDIRECT_BASE = "https://assets.example.com/static/web-assets";

    @TempDir
    Path tempDir;

    private WebAssetsUploader uploader;
    private ObjectStorageServiceResolver resolver;
    private ObjectStorageService storage;
    private StaticFileController controller;

    @BeforeEach
    void setUp() {
        uploader = new WebAssetsUploader();
        resolver = mock(ObjectStorageServiceResolver.class);
        storage = mock(ObjectStorageService.class);
        uploader.storageResolver = resolver;
        controller = new StaticFileController(tempDir);
        when(resolver.resolve()).thenReturn(storage);
        when(resolver.webAssetsPublicBaseUrl()).thenReturn("https://assets.example.com");
        when(resolver.multimodalContainer()).thenReturn("static");
        when(resolver.webAssetsRedirectBase()).thenReturn(REDIRECT_BASE);
    }

    @Test
    void keepsLocalServingWhenStorageNotConfigured() throws IOException {
        when(resolver.resolve()).thenReturn(null);
        createAsset("app.js");

        uploader.upload(tempDir, controller);

        assertNull(controller.webAssetsRedirectBase);
        verify(storage, never()).exists(anyString(), anyString());
    }

    @Test
    void keepsLocalServingWhenPublicBaseUrlMissing() throws IOException {
        when(resolver.webAssetsPublicBaseUrl()).thenReturn(null);
        createAsset("app.js");

        uploader.upload(tempDir, controller);

        assertNull(controller.webAssetsRedirectBase);
    }

    @Test
    void uploadsMissingFilesOnly() throws Exception {
        createAsset("app.js");
        createAsset("app.css");
        when(storage.exists("static", "web-assets/assets/app.js")).thenReturn(Boolean.TRUE);
        when(storage.exists("static", "web-assets/assets/app.css")).thenReturn(Boolean.FALSE);
        mockProbe(200);

        uploader.upload(tempDir, controller);

        verify(storage, never()).uploadObject(eq("static"), eq("web-assets/assets/app.js"), any(Path.class), anyString());
        verify(storage).uploadObject(eq("static"), eq("web-assets/assets/app.css"), any(Path.class), eq("text/css"));
        assertEquals(REDIRECT_BASE, controller.webAssetsRedirectBase);
    }

    @Test
    void keepsLocalServingWhenPublicProbeFails() throws Exception {
        createAsset("app.js");
        when(storage.exists("static", "web-assets/assets/app.js")).thenReturn(Boolean.FALSE);
        mockProbe(403);

        uploader.upload(tempDir, controller);

        assertNull(controller.webAssetsRedirectBase);
        verify(storage).uploadObject(eq("static"), eq("web-assets/assets/app.js"), any(Path.class), eq("application/javascript"));
    }

    @Test
    void keepsLocalServingWhenUploadThrows() throws IOException {
        createAsset("app.js");
        when(storage.exists("static", "web-assets/assets/app.js")).thenThrow(new RuntimeException("storage down"));

        uploader.upload(tempDir, controller);

        assertNull(controller.webAssetsRedirectBase);
    }

    @Test
    void triesAgainUntilTheUploadSucceeds() throws Exception {
        createAsset("app.js");
        var outOfConnections = new RuntimeException("FATAL: remaining connection slots are reserved");
        when(resolver.resolve()).thenThrow(outOfConnections).thenThrow(outOfConnections).thenReturn(storage);
        mockProbe(200);

        startAndFinish();

        verify(resolver, times(3)).resolve();
        assertEquals(REDIRECT_BASE, controller.webAssetsRedirectBase);
    }

    @Test
    void triesAgainWhenPublicProbeFails() throws Exception {
        createAsset("app.js");
        mockProbe(503, 200);

        startAndFinish();

        assertEquals(REDIRECT_BASE, controller.webAssetsRedirectBase);
    }

    @Test
    void doesNotTryAgainWhenRedirectIsNotConfigured() throws Exception {
        createAsset("app.js");
        when(resolver.webAssetsPublicBaseUrl()).thenReturn(null);

        startAndFinish();

        verify(resolver, times(1)).resolve();
        assertNull(controller.webAssetsRedirectBase);
    }

    @Test
    void stopsTryingOnceRedirectTurnsOutNotToBeConfigured() throws Exception {
        createAsset("app.js");
        when(resolver.resolve()).thenThrow(new RuntimeException("database down")).thenReturn(null);

        startAndFinish();

        verify(resolver, times(2)).resolve();
        assertNull(controller.webAssetsRedirectBase);
    }

    @Test
    void redirectsBeforeTheServerTakesVisitors() throws Exception {
        createAsset("app.js");
        mockProbe(200);

        uploader.start(tempDir, controller);

        assertEquals(REDIRECT_BASE, controller.webAssetsRedirectBase);
        assertNull(uploader.worker);
    }

    @Test
    void repeatsAFailedAttemptWithoutKeepingTheServerWaiting() {
        when(resolver.resolve()).thenThrow(new RuntimeException("database down"));
        uploader.firstPause = Duration.ofHours(1);

        uploader.start(tempDir, controller);

        assertTrue(uploader.worker.isAlive());
        uploader.stop();
    }

    @Test
    void probesAScript() throws Exception {
        createAsset("Chat.css");
        createAsset("js/index.js");
        mockProbe(200);

        uploader.start(tempDir, controller);

        verify(uploader.httpClient).send(argThat(request -> URI.create(REDIRECT_BASE + "/assets/js/index.js").equals(request.uri())), any());
    }

    @Test
    void stopsTryingOnShutdown() throws Exception {
        when(resolver.resolve()).thenThrow(new RuntimeException("database down"));
        uploader.firstPause = Duration.ofHours(1);
        uploader.start(tempDir, controller);
        verify(resolver, timeout(10_000)).resolve();

        uploader.stop();

        assertTrue(uploader.worker.join(Duration.ofSeconds(10)));
        verify(resolver, times(1)).resolve();
    }

    @Test
    void pausesGrowUpToTenMinutes() {
        assertEquals(Duration.ofSeconds(10), WebAssetsUploader.nextPause(Duration.ofSeconds(5)));
        assertEquals(Duration.ofMinutes(10), WebAssetsUploader.nextPause(Duration.ofMinutes(6)));
        assertEquals(Duration.ofMinutes(10), WebAssetsUploader.nextPause(Duration.ofMinutes(10)));
    }

    private void startAndFinish() throws InterruptedException {
        uploader.firstPause = Duration.ofMillis(1);
        uploader.start(tempDir, controller);
        if (uploader.worker != null) assertTrue(uploader.worker.join(Duration.ofSeconds(10)));
    }

    private void createAsset(String name) throws IOException {
        var file = tempDir.resolve("assets").resolve(name);
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.writeString(file, "content");
    }

    @SuppressWarnings("unchecked")
    private void mockProbe(Integer firstStatus, Integer... nextStatuses) throws IOException, InterruptedException {
        var client = mock(HttpClient.class);
        var response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(firstStatus, nextStatuses);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        uploader.httpClient = client;
    }
}
