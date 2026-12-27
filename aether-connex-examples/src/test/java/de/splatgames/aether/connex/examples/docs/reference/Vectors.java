package de.splatgames.aether.connex.examples.docs.reference;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Compares printed lines with a file that a page shows. */
final class Vectors {

    private Vectors() {
    }

    static void assertEqualToResource(String name, List<String> lines) throws IOException {
        try (InputStream file = Vectors.class.getResourceAsStream(name)) {
            String expected = file == null ? "" : new String(file.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(String.join("\n", lines) + "\n").isEqualTo(expected);
        }
    }
}
