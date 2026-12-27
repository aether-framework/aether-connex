package de.splatgames.aether.connex.examples.docs.quickstart;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class FirstPacketTest {

    @Test
    void theStationIsWelcomed() throws Exception {
        assertThat(printedBy(() -> FirstPacket.main(new String[0]))).isEqualTo(resource("output.txt"));
    }

    @Test
    void aPacketSentTheWrongWayClosesTheConnection() throws Exception {
        assertThat(printedBy(() -> WrongWayPacket.main(new String[0])))
                .isEqualTo(resource("wrong-way-output.txt"));
    }

    @Test
    void theBuildFilesNameTheVersionOfTheSite() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.exists(root.resolve("docs/v.list"))) {
            root = root.getParent();
        }
        final Matcher version = Pattern.compile("name=\"version\" value=\"([^\"]+)\"")
                .matcher(Files.readString(root.resolve("docs/v.list")));
        assertThat(version.find()).isTrue();
        assertThat(resource("pom.xml")).contains("<version>" + version.group(1) + "</version>");
        assertThat(resource("build.gradle.kts")).contains("bom:" + version.group(1) + "\"");
    }

    private static String printedBy(final Program program) throws Exception {
        final PrintStream before = System.out;
        final ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            program.run();
        } finally {
            System.setOut(before);
        }
        return printed.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = FirstPacketTest.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    @FunctionalInterface
    private interface Program {

        void run() throws Exception;
    }
}
