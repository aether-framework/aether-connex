package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs both programs of the page "The station example" against each other and compares what they print. */
class StationExampleTest {

    @Test
    void theStationReportsAndTheCollectorStores() throws Exception {
        List<String> collector = Collections.synchronizedList(new ArrayList<>());
        try (Connex.Server server = CollectorProgram.start(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                reading -> collector.add("Stored " + reading))) {
            ReadingStored answer = StationProgram.report(server.localAddress(), new Reading(1, -125));
            assertThat(answer).isEqualTo(new ReadingStored(1));
            Vectors.assertEqualToResource("collector-prints.txt", List.copyOf(collector));
            Vectors.assertEqualToResource("station-prints.txt", List.of(answer.toString()));
        }
    }
}
