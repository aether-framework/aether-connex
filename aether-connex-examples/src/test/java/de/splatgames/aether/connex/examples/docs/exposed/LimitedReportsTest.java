package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class LimitedReportsTest {

    @Test
    void theRateStartsAgainAfterAMinute() {
        final ReadingRate rate = new ReadingRate();
        for (int i = 0; i < 60; i++) {
            assertThat(rate.allows(i)).isTrue();
        }
        assertThat(rate.allows(60)).isFalse();
        assertThat(rate.allows(TimeUnit.MINUTES.toNanos(1))).isTrue();
    }

    @Test
    void theSixtyFirstReadingClosesTheConnection() throws Exception {
        final PhaseId reporting = PhaseId.of("reporting");
        final Protocol protocol = new PacketRegistry().declarePhase(reporting).declareInitialPhase(reporting)
                .register(reporting, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(reporting, PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class, ReadingStored.CODEC)
                .build();
        final BlockingQueue<Reading> stored = new LinkedBlockingQueue<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (Connex.Server server = Connex.server(protocol,
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1024,
                (phase, connection) -> new LimitedReports(connection, stored::add))) {
            final Connection station = Connex.client(protocol, server.localAddress(), 1024,
                    (phase, connection) -> (ReadingAnswerListener) answer -> { });
            station.onClose(closed::complete);
            for (int number = 1; number <= 61; number++) {
                station.send(new Reading(number, 0));
            }
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(station);
            assertThat(stored).hasSize(60).doesNotContain(new Reading(61, 0));
        }
    }
}
