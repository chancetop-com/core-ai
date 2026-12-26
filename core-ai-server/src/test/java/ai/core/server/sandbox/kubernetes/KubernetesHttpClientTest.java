package ai.core.server.sandbox.kubernetes;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * @author stephen
 */
class KubernetesHttpClientTest {
    private static final char[] PASSWORD = "changeit".toCharArray();

    @TempDir
    Path dir;
    private KeyStore clusterKeyStore;
    private HttpsServer apiServer;

    @BeforeEach
    void startApiServer() throws Exception {
        clusterKeyStore = keyStore("cluster");
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(clusterKeyStore, PASSWORD);
        var context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), null, null);
        apiServer = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        apiServer.setHttpsConfigurator(new HttpsConfigurator(context));
        apiServer.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        apiServer.start();
    }

    @AfterEach
    void stopApiServer() {
        apiServer.stop(0);
    }

    @Test
    void trustEveryCaInBundle() throws Exception {
        var bundle = Files.writeString(dir.resolve("ca.crt"), pem(keyStore("rotated")) + pem(clusterKeyStore));

        assertThat(KubernetesHttpClient.create(5, bundle).execute(request()).statusCode).isEqualTo(200);
    }

    @Test
    void rejectApiServerOfAnotherCa() throws Exception {
        var bundle = Files.writeString(dir.resolve("ca.crt"), pem(keyStore("other")));

        assertThatThrownBy(() -> KubernetesHttpClient.create(5, bundle).execute(request())).isInstanceOf(HTTPClientException.class);
    }

    @Test
    void rejectPrivateCertificateWithoutClusterCa() {
        assertThatThrownBy(() -> KubernetesHttpClient.create(5, dir.resolve("missing.crt")).execute(request()))
                .isInstanceOf(HTTPClientException.class);
    }

    private HTTPRequest request() {
        return new HTTPRequest(HTTPMethod.GET, "https://localhost:" + apiServer.getAddress().getPort() + "/version");
    }

    private String pem(KeyStore keyStore) throws GeneralSecurityException {
        var encoded = Base64.getMimeEncoder(64, "\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII))
                .encodeToString(keyStore.getCertificate("key").getEncoded());
        return "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----\n";
    }

    private KeyStore keyStore(String name) throws GeneralSecurityException, IOException, InterruptedException {
        var file = dir.resolve(name + ".p12");
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "key", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
                "-dname", "CN=" + name, "-ext", "SAN=dns:localhost",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", new String(PASSWORD))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertThat(process.waitFor()).isZero();
        var keyStore = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(file)) {
            keyStore.load(input, PASSWORD);
        }
        return keyStore;
    }
}
