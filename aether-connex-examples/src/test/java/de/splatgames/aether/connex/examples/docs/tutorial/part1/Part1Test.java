package de.splatgames.aether.connex.examples.docs.tutorial.part1;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.tutorial.Printed;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class Part1Test {

    @Test
    void theCollectorStoresAReading() throws Exception {
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0)) {
            StationClient.run(server.localAddress());
            assertThat(printed.byStation()).isEqualTo(Printed.file("part1/station-output.txt"));
            assertThat(printed.byCollector()).isEqualTo(Printed.file("part1/collector-output.txt"));
        }
    }
}
