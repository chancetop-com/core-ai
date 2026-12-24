package ai.core.server.blob;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class AzureObjectStorageServiceTest {
    private static final Pattern LATEST_BLOCK_PATTERN = Pattern.compile("<Latest>([^<]+)</Latest>");

    private static Map<String, String> parseQuery(String rawQuery) {
        var result = new LinkedHashMap<String, String>();
        if (rawQuery == null || rawQuery.isBlank()) return result;
        for (var part : rawQuery.split("&")) {
            int idx = part.indexOf('=');
            if (idx > 0) {
                result.put(
                        URLDecoder.decode(part.substring(0, idx), StandardCharsets.UTF_8),
                        URLDecoder.decode(part.substring(idx + 1), StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private HttpServer server;
    private int port;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void uploadSmallFileUsesSinglePutBlob(@TempDir Path tempDir) throws Exception {
        var receivedBody = new AtomicReference<byte[]>();
        var receivedBlobType = new AtomicReference<String>();
        var receivedContentType = new AtomicReference<String>();
        var requestCount = new AtomicInteger();

        server.createContext("/snapshots/u1/small.tar.gz", exchange -> {
            requestCount.incrementAndGet();
            receivedBlobType.set(exchange.getRequestHeaders().getFirst("x-ms-blob-type"));
            receivedContentType.set(exchange.getRequestHeaders().getFirst("x-ms-blob-content-type"));
            receivedBody.set(exchange.getRequestBody().readAllBytes());
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        });

        var sas = mock(AzureBlobSasService.class);
        var uploadUrl = "http://127.0.0.1:" + port + "/snapshots/u1/small.tar.gz?sv=2018-11-09&sp=cw";
        when(sas.generateContainerSas("snapshots", "u1/small.tar.gz", 30))
                .thenReturn(new AzureBlobSasService.SasResult(uploadUrl, uploadUrl, "snapshots", "u1/small.tar.gz", "2099-01-01T00:00:00Z"));

        var service = new AzureObjectStorageService(sas, null, null, 16, 6);
        var file = tempDir.resolve("small.bin");
        var payload = "hello-small".getBytes(StandardCharsets.UTF_8);
        Files.write(file, payload);
        service.uploadObject("snapshots", "u1/small.tar.gz", file, "application/gzip");

        assertEquals(1, requestCount.get());
        assertEquals("BlockBlob", receivedBlobType.get());
        assertEquals("application/gzip", receivedContentType.get());
        assertArrayEquals(payload, receivedBody.get());
    }

    @Test
    void uploadLargeFileUsesPutBlockAndPutBlockList(@TempDir Path tempDir) throws Exception {
        Map<String, byte[]> stagedBlocks = new LinkedHashMap<>();
        List<String> blockHeaderTypes = new ArrayList<>();
        var commitXml = new AtomicReference<String>();
        var commitContentType = new AtomicReference<String>();

        server.createContext("/snapshots/u1/large.tar.gz", exchange -> {
            var query = parseQuery(exchange.getRequestURI().getRawQuery());
            var comp = query.get("comp");
            var body = exchange.getRequestBody().readAllBytes();
            if ("block".equals(comp)) {
                blockHeaderTypes.add(exchange.getRequestHeaders().getFirst("x-ms-blob-type"));
                stagedBlocks.put(query.get("blockid"), body);
            } else if ("blocklist".equals(comp)) {
                commitContentType.set(exchange.getRequestHeaders().getFirst("x-ms-blob-content-type"));
                commitXml.set(new String(body, StandardCharsets.UTF_8));
            }
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        });

        var sas = mock(AzureBlobSasService.class);
        var uploadUrl = "http://127.0.0.1:" + port + "/snapshots/u1/large.tar.gz?sv=2018-11-09&sp=cw";
        when(sas.generateContainerSas("snapshots", "u1/large.tar.gz", 30))
                .thenReturn(new AzureBlobSasService.SasResult(uploadUrl, uploadUrl, "snapshots", "u1/large.tar.gz", "2099-01-01T00:00:00Z"));

        var service = new AzureObjectStorageService(sas, null, null, 10, 6);
        var file = tempDir.resolve("large.bin");
        var payload = "0123456789abcdefghijk".getBytes(StandardCharsets.UTF_8);
        Files.write(file, payload);
        service.uploadObject("snapshots", "u1/large.tar.gz", file, "application/gzip");

        assertEquals(4, stagedBlocks.size());
        for (var header : blockHeaderTypes) {
            assertNull(header);
        }
        assertEquals("application/gzip", commitContentType.get());
        assertTrue(commitXml.get().startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?><BlockList>"));

        var reassembled = new ByteArrayOutputStream();
        Matcher matcher = LATEST_BLOCK_PATTERN.matcher(commitXml.get());
        int committedCount = 0;
        while (matcher.find()) {
            var blockId = matcher.group(1);
            assertTrue(stagedBlocks.containsKey(blockId));
            reassembled.write(stagedBlocks.get(blockId));
            committedCount++;
        }
        assertEquals(4, committedCount);
        assertArrayEquals(payload, reassembled.toByteArray());
    }

    @Test
    void uploadLargeFileAbortsCommitWhenBlockFails(@TempDir Path tempDir) throws Exception {
        var blockRequests = new AtomicInteger();
        var commitCalled = new AtomicInteger();

        server.createContext("/snapshots/u1/fail.tar.gz", exchange -> {
            var query = parseQuery(exchange.getRequestURI().getRawQuery());
            var comp = query.get("comp");
            exchange.getRequestBody().readAllBytes();
            if ("block".equals(comp)) {
                int current = blockRequests.incrementAndGet();
                if (current == 2) {
                    var err = "block error".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(500, err.length);
                    exchange.getResponseBody().write(err);
                    exchange.close();
                    return;
                }
            } else if ("blocklist".equals(comp)) {
                commitCalled.incrementAndGet();
            }
            exchange.sendResponseHeaders(201, -1);
            exchange.close();
        });

        var sas = mock(AzureBlobSasService.class);
        var uploadUrl = "http://127.0.0.1:" + port + "/snapshots/u1/fail.tar.gz?sv=2018-11-09&sp=cw";
        when(sas.generateContainerSas("snapshots", "u1/fail.tar.gz", 30))
                .thenReturn(new AzureBlobSasService.SasResult(uploadUrl, uploadUrl, "snapshots", "u1/fail.tar.gz", "2099-01-01T00:00:00Z"));

        var service = new AzureObjectStorageService(sas, null, null, 10, 6);
        var file = tempDir.resolve("fail.bin");
        Files.write(file, "0123456789abcdefghijk".getBytes(StandardCharsets.UTF_8));
        var ex = assertThrows(RuntimeException.class,
                () -> service.uploadObject("snapshots", "u1/fail.tar.gz", file, "application/gzip"));
        assertTrue(ex.getMessage().contains("upload block failed"));

        assertEquals(2, blockRequests.get());
        assertEquals(0, commitCalled.get());
    }

    @Test
    void copyObjectUsesSyncCopyFromSourceUrl() throws Exception {
        var receivedMethod = new AtomicReference<String>();
        var receivedCopySource = new AtomicReference<String>();
        var receivedRequiresSync = new AtomicReference<String>();
        var receivedVersion = new AtomicReference<String>();

        server.createContext("/media/u1/s2/img.png", exchange -> {
            receivedMethod.set(exchange.getRequestMethod());
            receivedCopySource.set(exchange.getRequestHeaders().getFirst("x-ms-copy-source"));
            receivedRequiresSync.set(exchange.getRequestHeaders().getFirst("x-ms-requires-sync"));
            receivedVersion.set(exchange.getRequestHeaders().getFirst("x-ms-version"));
            exchange.getResponseHeaders().add("x-ms-copy-status", "success");
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });

        var sas = mock(AzureBlobSasService.class);
        var sourceUrl = "http://127.0.0.1:" + port + "/media/u1/s1/img.png?sv=2018-11-09&sp=r";
        var targetUrl = "http://127.0.0.1:" + port + "/media/u1/s2/img.png?sv=2018-11-09&sp=cw";
        when(sas.generateReadBlobSas("media", "u1/s1/img.png", 10))
                .thenReturn(new AzureBlobSasService.SasResult(sourceUrl, sourceUrl, "media", "u1/s1/img.png", "2099-01-01T00:00:00Z"));
        when(sas.generateContainerSas("media", "u1/s2/img.png", 10))
                .thenReturn(new AzureBlobSasService.SasResult(targetUrl, targetUrl, "media", "u1/s2/img.png", "2099-01-01T00:00:00Z"));

        var service = new AzureObjectStorageService(sas, null);
        service.copyObject("media", "u1/s1/img.png", "media", "u1/s2/img.png");

        assertEquals("PUT", receivedMethod.get());
        assertEquals(sourceUrl, receivedCopySource.get());
        assertEquals("true", receivedRequiresSync.get());
        assertEquals("2020-04-08", receivedVersion.get());
    }

    @Test
    void copyObjectFailsWhenCopyStatusIsNotSuccess() throws Exception {
        server.createContext("/media/u1/s2/pending.png", exchange -> {
            exchange.getResponseHeaders().add("x-ms-copy-status", "pending");
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });

        var sas = mock(AzureBlobSasService.class);
        var sourceUrl = "http://127.0.0.1:" + port + "/media/u1/s1/pending.png?sv=2018-11-09&sp=r";
        var targetUrl = "http://127.0.0.1:" + port + "/media/u1/s2/pending.png?sv=2018-11-09&sp=cw";
        when(sas.generateReadBlobSas("media", "u1/s1/pending.png", 10))
                .thenReturn(new AzureBlobSasService.SasResult(sourceUrl, sourceUrl, "media", "u1/s1/pending.png", "2099-01-01T00:00:00Z"));
        when(sas.generateContainerSas("media", "u1/s2/pending.png", 10))
                .thenReturn(new AzureBlobSasService.SasResult(targetUrl, targetUrl, "media", "u1/s2/pending.png", "2099-01-01T00:00:00Z"));

        var service = new AzureObjectStorageService(sas, null);
        var ex = assertThrows(RuntimeException.class,
                () -> service.copyObject("media", "u1/s1/pending.png", "media", "u1/s2/pending.png"));
        assertTrue(ex.getMessage().contains("copy did not complete synchronously"));
    }

    @Test
    void copyObjectFailsWhenAcceptedResponseLacksCopyStatusHeader() throws Exception {
        server.createContext("/media/u1/s2/missing-status.png", exchange -> {
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });

        var sas = mock(AzureBlobSasService.class);
        var sourceUrl = "http://127.0.0.1:" + port + "/media/u1/s1/missing-status.png?sv=2018-11-09&sp=r";
        var targetUrl = "http://127.0.0.1:" + port + "/media/u1/s2/missing-status.png?sv=2018-11-09&sp=cw";
        when(sas.generateReadBlobSas("media", "u1/s1/missing-status.png", 10))
                .thenReturn(new AzureBlobSasService.SasResult(sourceUrl, sourceUrl, "media", "u1/s1/missing-status.png", "2099-01-01T00:00:00Z"));
        when(sas.generateContainerSas("media", "u1/s2/missing-status.png", 10))
                .thenReturn(new AzureBlobSasService.SasResult(targetUrl, targetUrl, "media", "u1/s2/missing-status.png", "2099-01-01T00:00:00Z"));

        var service = new AzureObjectStorageService(sas, null);
        var ex = assertThrows(RuntimeException.class,
                () -> service.copyObject("media", "u1/s1/missing-status.png", "media", "u1/s2/missing-status.png"));
        assertTrue(ex.getMessage().contains("copy did not complete synchronously"));
    }
}
