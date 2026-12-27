package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.apt.idl.Parser;
import de.splatgames.aether.connex.apt.idl.SchemaCodeGenerator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The schema file of the page "Schema file format" has every form of a declaration and no mistake. */
class SchemaPageTest {

    @Test
    void theFileWithEveryDeclarationIsAccepted() throws IOException {
        try (InputStream file = SchemaPageTest.class.getResourceAsStream("all-declarations.connex")) {
            Parser.Result result = Parser.parse(file, 100, 200);
            assertThat(result.problems()).isEmpty();
            assertThat(SchemaCodeGenerator.generate(result.schema()))
                    .extracting(SchemaCodeGenerator.GeneratedCodec::fileName)
                    .containsExactly("StationStatusCodec.java",
                            "GoodbyeCodec.java");
        }
    }
}
