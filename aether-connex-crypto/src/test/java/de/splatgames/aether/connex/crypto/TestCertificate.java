package de.splatgames.aether.connex.crypto;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

// A self-signed certificate for one host name, issued by the keytool of the running JDK. Netty's
// SelfSignedCertificate does the same, but looks for a file named "keytool", which Windows calls
// "keytool.exe", and so it issues nothing there.
record TestCertificate(@NotNull PrivateKey key, @NotNull X509Certificate cert) {

    private static final String ALIAS = "test";

    private static final String PASSWORD = "insecurepassword";

    static @NotNull TestCertificate issuedFor(final @NotNull String host)
            throws IOException, GeneralSecurityException, InterruptedException {
        final Path directory = Files.createTempDirectory("test-certificate");
        final Path keyStore = directory.resolve("keystore.p12");
        try {
            final Process keytool = new ProcessBuilder(keytool().toString(),
                    "-genkeypair", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                    "-startdate", "-1d", "-dname", "CN=" + host, "-alias", ALIAS,
                    "-storetype", "PKCS12", "-keystore", keyStore.toString(),
                    "-storepass", PASSWORD, "-keypass", PASSWORD)
                    .redirectErrorStream(true)
                    .start();
            final String output;
            try (InputStream printed = keytool.getInputStream()) {
                output = new String(printed.readAllBytes(), StandardCharsets.UTF_8);
            }
            final int exit = keytool.waitFor();
            if (exit != 0) {
                throw new IOException("keytool ended with " + exit + ": " + output);
            }
            final KeyStore issued = KeyStore.getInstance("PKCS12");
            try (InputStream stored = Files.newInputStream(keyStore)) {
                issued.load(stored, PASSWORD.toCharArray());
            }
            return new TestCertificate((PrivateKey) issued.getKey(ALIAS, PASSWORD.toCharArray()),
                    (X509Certificate) issued.getCertificate(ALIAS));
        } finally {
            Files.deleteIfExists(keyStore);
            Files.deleteIfExists(directory);
        }
    }

    private static @NotNull Path keytool() {
        final Path programs = Path.of(System.getProperty("java.home"), "bin");
        final Path onWindows = programs.resolve("keytool.exe");
        return Files.exists(onWindows) ? onWindows : programs.resolve("keytool");
    }
}
