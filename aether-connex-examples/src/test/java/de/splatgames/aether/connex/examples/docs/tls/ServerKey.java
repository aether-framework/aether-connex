package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.crypto.TlsCryptoStage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Arrays;

/** Reads the key and the certificates that a server presents. */
// @start region="encrypt-a-server-with-tls-key"
public record ServerKey(PrivateKey key, X509Certificate[] chain) {

    public static ServerKey read(Path file, String alias, char[] password)
            throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, password);
        }
        if (!store.isKeyEntry(alias)) {
            throw new KeyStoreException("No key " + alias + " in " + file);
        }
        X509Certificate[] chain = Arrays
                .stream(store.getCertificateChain(alias))
                .map(X509Certificate.class::cast)
                .toArray(X509Certificate[]::new);
        return new ServerKey((PrivateKey) store.getKey(alias, password), chain);
    }

    public TlsCryptoStage tls() {
        return TlsCryptoStage.forAcceptor(this.key, this.chain);
    }
}
// @end
