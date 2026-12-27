package de.splatgames.aether.connex.examples.docs.tutorial.part5;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.tutorial.Printed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class Part5Test {

    @TempDir
    private Path folder;

    @Test
    void theReadingsAreInTheFileInOrder() throws Exception {
        final Path file = this.folder.resolve("readings.csv");
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0, new ReadingFile(file))) {
            StationClient.run(server.localAddress(), "secret");
            assertThat(printed.byStation()).isEqualTo(Printed.file("part3/station-output.txt"));
            assertThat(withoutNumbers(printed.byCollector()))
                    .isEqualTo(withoutNumbers(Printed.file("part5/offloaded-output.txt")));
        }
        assertThat(Files.readString(file)).isEqualTo(Printed.file("part5/readings.csv"));
    }

    /** The numbers of the threads change from run to run. */
    private static String withoutNumbers(final String output) {
        return output.replaceAll("-\\d+-\\d+\n", "-N-N\n");
    }
}
