package de.splatgames.aether.connex.examples.docs.generated;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Reads the files that the pages show. */
final class Outputs {

    private Outputs() {
    }

    /** The text of a file beside this class, without the last line break, with the line breaks of the system. */
    static String read(final String name) throws IOException {
        try (InputStream in = Outputs.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("There is no file " + name + ".");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing()
                    .replace("\n", System.lineSeparator());
        }
    }
}
