package de.splatgames.aether.connex.examples.docs.diagnose;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/** The files beside the samples of this package that hold their printed output. */
final class Output {

    static final InetSocketAddress ANY_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private Output() {
    }

    static String of(final String file) throws IOException {
        try (InputStream in = Output.class.getResourceAsStream(file)) {
            if (in == null) {
                throw new IOException("There is no output file " + file + " beside this class.");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }
}
