package de.splatgames.aether.connex.examples.docs.tutorial.part5;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.tutorial.Printed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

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
        }
        assertThat(Files.readString(file)).isEqualTo(Printed.file("part5/readings.csv"));
    }

    @Test
    void theStoreRunsOnAThreadForSlowWork() throws Exception {
        final List<String> threads = new CopyOnWriteArrayList<>();
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0,
                (station, number, tenths) -> threads.add(Thread.currentThread().getName()))) {
            StationClient.run(server.localAddress(), "secret");
            assertThat(printed.byStation()).isEqualTo(Printed.file("part3/station-output.txt"));
        }
        assertThat(threads).hasSize(5).allMatch(name -> name.startsWith("connex-offload-"));
        assertThat(threads.stream().distinct()).hasSize(1);
    }
}
