package de.splatgames.aether.connex.examples.docs.tls;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The certificates of the tests, made once for each run in a temporary folder. The commands are the ones that the
 * documentation shows, read from its file, and run without a shell so that they work on every system.
 */
public final class TestCertificates {

    public static final char[] PASSWORD = "changeit".toCharArray();

    private static final Pattern WORD = Pattern.compile("\"([^\"]*)\"|(\\S+)");

    private TestCertificates() {
    }

    /** Returns a file that the commands of the documentation wrote. */
    public static Path file(final String name) {
        return Folder.PATH.resolve(name);
    }

    /** Returns the certificate of the test authority as a key store. */
    static KeyStore authorities() throws IOException, GeneralSecurityException {
        final KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file("trust.p12"))) {
            store.load(in, PASSWORD);
        }
        return store;
    }

    /** Returns a key store with a key named "server", which the authority signed with the given options. */
    static Path signed(final String file, final String... options) {
        return signedFor("CN=localhost", file, options);
    }

    /** Returns the same for a certificate with another owner. */
    static Path signedFor(final String owner, final String file, final String... options) {
        final Path store = file(file);
        if (Files.exists(store)) {
            return store;
        }
        final String request = file + ".csr";
        final String certificate = file + ".crt";
        keytool(Folder.PATH, List.of("-genkeypair", "-alias", "server", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", owner, "-keystore", file, "-storepass:env", "STOREPASS"));
        keytool(Folder.PATH, List.of("-certreq", "-alias", "server", "-file", request, "-keystore", file,
                "-storepass:env", "STOREPASS"));
        final List<String> sign = new ArrayList<>(List.of("-gencert", "-rfc", "-alias", "authority", "-infile", request,
                "-outfile", certificate, "-keystore", "authority.p12", "-storepass:env", "STOREPASS"));
        sign.addAll(List.of(options));
        keytool(Folder.PATH, sign);
        keytool(Folder.PATH, List.of("-importcert", "-noprompt", "-alias", "authority", "-file", "authority.crt",
                "-keystore", file, "-storepass:env", "STOREPASS"));
        keytool(Folder.PATH, List.of("-importcert", "-alias", "server", "-file", certificate, "-keystore", file,
                "-storepass:env", "STOREPASS"));
        return store;
    }

    /** Returns a key store with a key named "server" whose certificate no authority signed. */
    static Path selfSigned(final String file) {
        final Path store = file(file);
        if (!Files.exists(store)) {
            keytool(Folder.PATH, List.of("-genkeypair", "-alias", "server", "-keyalg", "EC", "-groupname", "secp256r1",
                    "-dname", "CN=localhost", "-ext", "san=dns:localhost,ip:127.0.0.1", "-keystore", file,
                    "-storepass:env", "STOREPASS"));
        }
        return store;
    }

    private static void keytool(final Path folder, final List<String> arguments) {
        final Path programs = Path.of(System.getProperty("java.home"), "bin");
        final Path onWindows = programs.resolve("keytool.exe");
        final List<String> command = new ArrayList<>();
        command.add((Files.exists(onWindows) ? onWindows : programs.resolve("keytool")).toString());
        command.addAll(arguments);
        final ProcessBuilder builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        builder.environment().put("STOREPASS", new String(PASSWORD));
        try {
            final Process process = builder.start();
            process.getOutputStream().close();
            final String output;
            try (InputStream printed = process.getInputStream()) {
                output = new String(printed.readAllBytes(), StandardCharsets.UTF_8);
            }
            final int exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("keytool ended with " + exit + ": " + output);
            }
        } catch (final IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while keytool ran", interrupted);
        }
    }

    private static final class Folder {

        private static final Path PATH = create();

        private Folder() {
        }

        private static Path create() {
            try (InputStream commands = Objects.requireNonNull(
                    TestCertificates.class.getResourceAsStream("make-certificates.sh"))) {
                final Path folder = Files.createTempDirectory("docs-certificates");
                Runtime.getRuntime().addShutdownHook(new Thread(() -> delete(folder)));
                final String text = new String(commands.readAllBytes(), StandardCharsets.UTF_8);
                for (final String line : text.replace("\r\n", "\n").replace("\\\n", " ").split("\n")) {
                    if (line.startsWith("keytool ")) {
                        keytool(folder, words(line.substring("keytool ".length())));
                    }
                }
                return folder;
            } catch (final IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }

        private static List<String> words(final String line) {
            final List<String> words = new ArrayList<>();
            final Matcher matcher = WORD.matcher(line);
            while (matcher.find()) {
                words.add(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
            }
            return words;
        }

        private static void delete(final Path folder) {
            try (var files = Files.list(folder)) {
                for (final Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
                Files.deleteIfExists(folder);
            } catch (final IOException failure) {
                System.err.println("The test certificates stay in " + folder + ": " + failure);
            }
        }
    }
}
