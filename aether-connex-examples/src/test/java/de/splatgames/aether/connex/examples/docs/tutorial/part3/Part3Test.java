package de.splatgames.aether.connex.examples.docs.tutorial.part3;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.tutorial.Printed;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class Part3Test {

    private final List<String> stored = new CopyOnWriteArrayList<>();

    @Test
    void theKeptReadingsAreStoredFirst() throws Exception {
        try (Printed printed = new Printed(); Connex.Server server = CollectorServer.start(0, CollectorServer::print)) {
            StationClient.run(server.localAddress(), "secret");
            assertThat(printed.byStation()).isEqualTo(Printed.file("part3/station-output.txt"));
            assertThat(printed.byCollector()).isEqualTo(Printed.file("part3/collector-output.txt"));
        }
    }

    @Test
    void aReportWithOneReadingTooManyClosesTheConnection() throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (Connex.Server server = CollectorServer.start(0,
                (station, number, tenths) -> this.stored.add(station + " " + number))) {
            final Connection collector = Connex.client(StationProtocol.create(), server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH, (phase, self) -> new Station(self, ready, answer -> { }));
            collector.onClose(closed::complete);
            collector.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            // @start region="tutorial-3-too-many"
            collector.send(new Report(1, Collections.nCopies(101, -125)));
            // @end
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.stored).isEmpty();
        }
    }
}
