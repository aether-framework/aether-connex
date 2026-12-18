package de.splatgames.aether.connex.architecture.fixtures.crypto;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.Socket;
import java.security.cert.X509Certificate;

// Extends the trust manager interface with every check left empty, which is exactly the gap
// the list of key types closes: a certificate is accepted or refused entirely in application code, so
// nothing that watches for a service provider interface or a raw engine sees this at all unless the
// trust manager interfaces are named on that list themselves.
public final class TrustEverythingFixture extends X509ExtendedTrustManager {

    @Override
    public void checkClientTrusted(final X509Certificate[] chain, final String authType) {
        // A fixture verifies nothing; that is the shape under test.
    }

    @Override
    public void checkServerTrusted(final X509Certificate[] chain, final String authType) {
        // A fixture verifies nothing; that is the shape under test.
    }

    @Override
    public void checkClientTrusted(final X509Certificate[] chain, final String authType,
                                    final Socket socket) {
        // A fixture verifies nothing; that is the shape under test.
    }

    @Override
    public void checkServerTrusted(final X509Certificate[] chain, final String authType,
                                    final Socket socket) {
        // A fixture verifies nothing; that is the shape under test.
    }

    @Override
    public void checkClientTrusted(final X509Certificate[] chain, final String authType,
                                    final SSLEngine engine) {
        // A fixture verifies nothing; that is the shape under test.
    }

    @Override
    public void checkServerTrusted(final X509Certificate[] chain, final String authType,
                                    final SSLEngine engine) {
        // A fixture verifies nothing; that is the shape under test.
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
    }
}
