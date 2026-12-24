package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WindCodecTest {

    @Test
    void theSwappedFieldsAreFound() throws Exception {
        CodecProperties.Falsification found = assertThrows(
                CodecProperties.Falsification.class, WindCodecTest::theWindCodecIsConsistent);
        assertEquals(CodecProperties.Property.ROUND_TRIP, found.property());
        try (InputStream expected = WindCodecTest.class.getResourceAsStream("swapped-fields.txt")) {
            // By lines, because the message ends its lines as the operating system does.
            assertEquals(new String(expected.readAllBytes(), StandardCharsets.UTF_8).strip().lines().toList(),
                    found.getMessage().strip().lines().toList());
        }
    }

    private static void theWindCodecIsConsistent() {
        // @start region="test-a-codec-with-generated-values-wind"
        CodecProperties.checkAll(Wind.CODEC, random -> new Wind(
                random.nextInt(360), random.nextInt(100)));
        // @end
    }
}
