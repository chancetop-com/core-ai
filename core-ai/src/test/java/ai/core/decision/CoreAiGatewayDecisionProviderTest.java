package ai.core.decision;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class CoreAiGatewayDecisionProviderTest {
    private final AtomicInteger statusCode = new AtomicInteger(400);
    private final AtomicBoolean catalogHasModels = new AtomicBoolean(false);
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/decisions", exchange -> {
            int code = statusCode.get();
            var payload = code == 200
                    ? "{\"model\":\"decision-1\",\"answers\":{\"q\":{\"type\":\"noul\",\"noul\":0.5}}}"
                    : "{\"message\":\"no enabled gateway model configured for endpoint: decision\"}";
            var bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void backsOffAvailabilityWhenGatewayHasNoDecisionModelsAndRecoversWhenCatalogLoads() {
        var baseUrl = "http://" + InetAddress.getLoopbackAddress().getHostName() + ":" + server.getAddress().getPort();
        var provider = new CoreAiGatewayDecisionProvider(baseUrl, "hub-token", catalogHasModels::get);
        var sessionScoped = provider.withSessionId("s-1");
        assertTrue(sessionScoped.isAvailable());

        var request = new DecisionRequest(null, "ping", List.of(DecisionQuestion.noul("q", "?", null)));
        assertThrows(DecisionException.class, () -> sessionScoped.decide(request));

        assertFalse(provider.isAvailable());
        assertFalse(sessionScoped.isAvailable());

        catalogHasModels.set(true);
        assertTrue(sessionScoped.isAvailable());
    }
}
