package ai.core.server.blob;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class MinioObjectStorageServiceTest {
    private static Map<String, String> parseQuery(String rawQuery) {
        var result = new TreeMap<String, String>();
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

    private static String encodeRfc3986(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static String computeExpectedSigV4(String method, String rawPath, Map<String, String> query,
                                                 String host, String copySource, String secret) throws Exception {
        var canonicalQuery = new StringBuilder(128);
        for (var entry : query.entrySet()) {
            if ("X-Amz-Signature".equals(entry.getKey())) continue;
            if (!canonicalQuery.isEmpty()) canonicalQuery.append('&');
            canonicalQuery.append(encodeRfc3986(entry.getKey())).append('=').append(encodeRfc3986(entry.getValue()));
        }
        var canonicalHeaders = "host:" + host + "\nx-amz-copy-source:" + copySource + "\n";
        var canonicalRequest = method + "\n" + rawPath + "\n" + canonicalQuery + "\n"
                + canonicalHeaders + "\nhost;x-amz-copy-source\nUNSIGNED-PAYLOAD";
        var dateStamp = query.get("X-Amz-Date").substring(0, 8);
        var stringToSign = "AWS4-HMAC-SHA256\n" + query.get("X-Amz-Date") + "\n"
                + dateStamp + "/us-east-1/s3/aws4_request\n" + sha256Hex(canonicalRequest);
        var kDate = hmac(("AWS4" + secret).getBytes(StandardCharsets.UTF_8), dateStamp);
        var kRegion = hmac(kDate, "us-east-1");
        var kService = hmac(kRegion, "s3");
        var kSigning = hmac(kService, "aws4_request");
        return hex(hmac(kSigning, stringToSign));
    }

    private static byte[] hmac(byte[] key, String data) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(String data) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(data.getBytes(StandardCharsets.UTF_8)));
    }

    private static String hex(byte[] bytes) {
        var sb = new StringBuilder(bytes.length * 2);
        for (var b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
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
    void copyObjectComputesValidSigV4WithAccessKeyPortAndEncodedSegments() throws Exception {
        var receivedMethod = new AtomicReference<String>();
        var receivedPath = new AtomicReference<String>();
        var receivedCopySource = new AtomicReference<String>();
        var receivedQuery = new AtomicReference<Map<String, String>>();

        server.createContext("/media/", exchange -> {
            receivedMethod.set(exchange.getRequestMethod());
            receivedPath.set(exchange.getRequestURI().getRawPath());
            receivedCopySource.set(exchange.getRequestHeaders().getFirst("x-amz-copy-source"));
            receivedQuery.set(parseQuery(exchange.getRequestURI().getRawQuery()));
            var body = "<CopyObjectResult><ETag>\"abc\"</ETag></CopyObjectResult>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        var service = new MinioObjectStorageService("http://127.0.0.1:" + port, "us-east-1", "myAccessKey", "mySecretKey", null);
        service.copyObject("media", "ai/s1/my file 中.png", "media", "ai/s2/target copy.png");

        var query = receivedQuery.get();
        assertEquals("PUT", receivedMethod.get());
        assertEquals("/media/ai/s2/target%20copy.png", receivedPath.get());
        assertEquals("/media/ai/s1/my%20file%20%E4%B8%AD.png", receivedCopySource.get());
        assertTrue(query.get("X-Amz-Credential").startsWith("myAccessKey/"));
        assertEquals("host;x-amz-copy-source", query.get("X-Amz-SignedHeaders"));

        var expectedSig = computeExpectedSigV4("PUT", receivedPath.get(), query,
                "127.0.0.1:" + port, receivedCopySource.get(), "mySecretKey");
        assertEquals(expectedSig, query.get("X-Amz-Signature"));
    }

    @Test
    void copyObjectRejectsNamespacedErrorXmlAndEmptyResponses() {
        server.createContext("/media/ai/s2/err.png", exchange -> {
            var body = "<Error xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"><Code>InternalError</Code></Error>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/media/ai/s2/empty.png", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });

        var service = new MinioObjectStorageService("http://127.0.0.1:" + port, "us-east-1", "access", "secret", null);
        var errEx = assertThrows(RuntimeException.class,
                () -> service.copyObject("media", "ai/s1/a.png", "media", "ai/s2/err.png"));
        assertTrue(errEx.getMessage().contains("copy returned error payload"));

        var emptyEx = assertThrows(RuntimeException.class,
                () -> service.copyObject("media", "ai/s1/a.png", "media", "ai/s2/empty.png"));
        assertTrue(emptyEx.getMessage().contains("copy returned empty response"));
    }
}
