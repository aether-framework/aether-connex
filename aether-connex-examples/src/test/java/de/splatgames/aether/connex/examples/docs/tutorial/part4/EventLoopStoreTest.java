package de.splatgames.aether.connex.examples.docs.tutorial.part4;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.tutorial.Printed;
import de.splatgames.aether.connex.examples.docs.tutorial.part5.ReadingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** What part 5 shows before its phase moves: the file as store, with the protocol of this part. */
class EventLoopStoreTest {

    @TempDir
    private Path folder;

    @Test
    void theEventLoopWritesTheFile() throws Exception {
        final ReadingStore store = new ReadingFile(this.folder.resolve("readings.csv"))::store;
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0, store)) {
            StationClient.run(server.localAddress(), "secret");
            assertThat(withoutNumbers(printed.byCollector()))
                    .isEqualTo(withoutNumbers(Printed.file("part5/event-loop-output.txt")));
        }
    }

    /** The numbers of the threads change from run to run. */
    private static String withoutNumbers(final String output) {
        return output.replaceAll("-\\d+-\\d+\n", "-N-N\n");
    }
}
