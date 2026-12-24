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
    return TlsCryptoStage.forInitiator(trustManager(store));
}

static TrustManager trustManager(KeyStore authorities)
        throws GeneralSecurityException {
    TrustManagerFactory factory = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm());
    factory.init(authorities);
    return factory.getTrustManagers()[0];
}
