package ai.core.internal.http;

import okhttp3.OkHttpClient;
import org.jspecify.annotations.Nullable;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.Socket;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

/**
 * Verifies every server certificate except for the hosts listed in {@link InsecureTlsHosts}.
 *
 * @author stephen
 */
final class HostAwareTrustManager extends X509ExtendedTrustManager {
    private static final HostnameVerifier DEFAULT_HOSTNAME_VERIFIER = new OkHttpClient().hostnameVerifier();

    static boolean verifyHostname(String hostname, SSLSession session) {
        return InsecureTlsHosts.matches(hostname) || DEFAULT_HOSTNAME_VERIFIER.verify(hostname, session);
    }

    @Nullable
    private static String peerHost(@Nullable SSLSession session) {
        return session == null ? null : session.getPeerHost();
    }

    /** What to do comes first: terminals cut long errors off. */
    private static CertificateException untrusted(@Nullable String host, CertificateException cause) {
        return new CertificateException("certificate of " + host + " is not trusted, add it to " + InsecureTlsHosts.PROPERTY
                + " if it is known to be self-signed: " + cause.getMessage(), cause);
    }

    private final X509ExtendedTrustManager delegate;

    HostAwareTrustManager(X509ExtendedTrustManager delegate) {
        this.delegate = delegate;
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
        var host = socket instanceof SSLSocket sslSocket ? peerHost(sslSocket.getHandshakeSession()) : null;
        if (InsecureTlsHosts.matches(host)) return;
        try {
            delegate.checkServerTrusted(chain, authType, socket);
        } catch (CertificateException e) {
            throw untrusted(host, e);
        }
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
        var host = peerHost(engine.getHandshakeSession());
        if (InsecureTlsHosts.matches(host)) return;
        try {
            delegate.checkServerTrusted(chain, authType, engine);
        } catch (CertificateException e) {
            throw untrusted(host, e);
        }
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        delegate.checkServerTrusted(chain, authType);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
        delegate.checkClientTrusted(chain, authType, socket);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
        delegate.checkClientTrusted(chain, authType, engine);
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        delegate.checkClientTrusted(chain, authType);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return delegate.getAcceptedIssuers();
    }
}
