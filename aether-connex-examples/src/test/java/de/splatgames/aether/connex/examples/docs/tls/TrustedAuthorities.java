package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.crypto.TlsCryptoStage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;

/** Decides whose certificates a client accepts. */
// @start region="connect-a-client-with-tls-trust"
public final class TrustedAuthorities {

    private TrustedAuthorities() {
    }

    /** Accepts certificates that an authority of the JDK has signed. */
    public static TlsCryptoStage ofTheJdk() throws GeneralSecurityException {
        return TlsCryptoStage.forInitiator(trustManager(null));
    }

    /** Accepts certificates that an authority in the file has signed. */
    public static TlsCryptoStage in(Path file, char[] password)
            throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, password);
        }
        if (store.size() == 0) {
            throw new KeyStoreException("No authority in " + file);
        }
        return TlsCryptoStage.forInitiator(trustManager(store));
    }

    static TrustManager trustManager(KeyStore authorities)
            throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm());
        factory.init(authorities);
        return factory.getTrustManagers()[0];
    }
}
// @end
