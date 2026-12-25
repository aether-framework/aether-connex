package de.splatgames.aether.connex.examples.docs.tutorial.part2;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.tutorial.Printed;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class Part2Test {

    private final List<String> stored = new CopyOnWriteArrayList<>();

    @Test
    void aKnownStationLogsInAndReports() throws Exception {
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0, CollectorServer::print)) {
            StationClient.run(server.localAddress(), "secret");
            assertThat(printed.byStation()).isEqualTo(Printed.file("part2/station-output.txt"));
            assertThat(printed.byCollector()).isEqualTo(Printed.file("part2/collector-output.txt"));
        }
    }

    @Test
    void aWrongTokenClosesTheConnection() throws Exception {
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0, this::keep)) {
            StationClient.run(server.localAddress(), "guessed");
            assertThat(printed.byStation()).isEqualTo("Closed by the collector.\n");
            assertThat(this.stored).isEmpty();
        }
    }

    @Test
    void aStrangerIsDisconnectedWithoutAStoredReading() throws Exception {
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0, this::keep)) {
            Stranger.run(server.localAddress());
            assertThat(printed.byStation()).isEqualTo("Closed without an answer.\n");
            assertThat(this.stored).isEmpty();
        }
    }

    private void keep(final String station, final int number, final int tenthsOfDegree) {
        this.stored.add(station + " " + number + " " + tenthsOfDegree);
    }
}
