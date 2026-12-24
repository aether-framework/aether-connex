package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.migration.MigrationDirection;
import de.splatgames.aether.connex.migration.MigrationDirectionRefusedException;
import de.splatgames.aether.connex.migration.PacketMigrator;
import de.splatgames.aether.connex.migration.PacketTree;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VersionsTest {

    private static final Login LOGIN = new Login("north-pier", "secret");

    private final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
    private final StationVersions versions = new StationVersions();
    private final CompletableFuture<Integer> ready = new CompletableFuture<>();

    @Test
    void twoEndsOfVersion2UseVersion2() throws Exception {
        final BlockingQueue<ReadingStored> answers = new LinkedBlockingQueue<>();
        try (Connex.Server server = collector()) {
            final Connection station = connect(VersionedProtocol.create(), server,
                    (phase, connection) -> new VersionedStation(connection, LOGIN, this.ready, answers::add));
            try {
                station.send(new Hello(2));
                assertThat(this.ready.get(5, TimeUnit.SECONDS)).isEqualTo(2);
                station.send(new Reading(1, -125, "roof"));
                assertThat(this.readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125, "roof"));
                assertThat(answers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1, 60));
                assertThat(this.versions.stationsOn(1)).isEmpty();
                assertThat(this.versions.stationsOn(2)).containsExactly("north-pier");
            } finally {
                station.close();
            }
        }
    }

    @Test
    void anOldStationReachesTheListenerOfToday() throws Exception {
        final BlockingQueue<de.splatgames.aether.connex.examples.docs.station.ReadingStored> answers =
                new LinkedBlockingQueue<>();
        try (Connex.Server server = collector()) {
            final Connection station = connect(VersionOne.protocol(), server,
                    (phase, connection) -> new VersionOne.Station(connection, LOGIN, this.ready, answers::add));
            try {
                station.send(new Hello(1));
                assertThat(this.ready.get(5, TimeUnit.SECONDS)).isEqualTo(1);
                station.send(new de.splatgames.aether.connex.examples.docs.station.Reading(1, -125));
                assertThat(this.readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125, "main"));
                assertThat(answers.poll(5, TimeUnit.SECONDS))
                        .isEqualTo(new de.splatgames.aether.connex.examples.docs.station.ReadingStored(1));
                assertThat(this.versions.stationsOn(1)).containsExactly("north-pier");
            } finally {
                station.close();
            }
        }
    }

    @Test
    void aNewStationStillWorksWithAnOldCollector() throws Exception {
        final BlockingQueue<de.splatgames.aether.connex.examples.docs.station.Reading> stored =
                new LinkedBlockingQueue<>();
        final BlockingQueue<ReadingStored> answers = new LinkedBlockingQueue<>();
        try (Connex.Server server = Connex.server(VersionOne.protocol(), anyPort(),
                VersionedProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new VersionOne.Collector(connection, stored::add))) {
            final Connection station = connect(VersionedProtocol.create(), server,
                    (phase, connection) -> new VersionedStation(connection, LOGIN, this.ready, answers::add));
            try {
                station.send(new Hello(2));
                assertThat(this.ready.get(5, TimeUnit.SECONDS)).isEqualTo(1);
                station.send(new Reading(1, -125, "roof"));
                assertThat(stored.poll(5, TimeUnit.SECONDS))
                        .isEqualTo(new de.splatgames.aether.connex.examples.docs.station.Reading(1, -125));
                assertThat(answers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1, 60));
            } finally {
                station.close();
            }
        }
    }

    // @start region="roll-out-way-back-test"
    @Test
    void anUpdatedStationLogsInAtTheOldCollector() throws Exception {
        CompletableFuture<Integer> ready = new CompletableFuture<>();
        try (Connex.Server old = Connex.server(VersionOne.protocol(), anyPort(),
                1024, (phase, connection) -> new VersionOne.Collector(
                        connection, reading -> { }))) {
            Connection station = connect(VersionedProtocol.create(), old,
                    (phase, connection) -> new VersionedStation(
                            connection, LOGIN, ready, answer -> { }));
            station.send(new Hello(2));
            assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(1);
            station.close();
        }
    }
    // @end

    @Test
    void aStationNewerThanTheCollectorGetsTheVersionOfTheCollector() throws Exception {
        try (Connex.Server server = collector()) {
            final Connection station = connect(VersionedProtocol.create(), server,
                    (phase, connection) -> new VersionedStation(connection, LOGIN, this.ready, answer -> { }));
            try {
                station.send(new Hello(3));
                assertThat(this.ready.get(5, TimeUnit.SECONDS)).isEqualTo(2);
            } finally {
                station.close();
            }
        }
    }

    // @start region="agree-version-refused"
    @Test
    void aStationWithoutACommonVersionLearnsWhy() throws Exception {
        CompletableFuture<Integer> ready = new CompletableFuture<>();
        try (Connex.Server server = collector()) {
            Connection station = connect(VersionedProtocol.create(), server,
                    (phase, connection) -> new VersionedStation(
                            connection, LOGIN, ready, answer -> { }));
            station.send(new Hello(0));
            assertThatThrownBy(() -> ready.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasMessageContaining("No common version");
        }
    }
    // @end

    @Test
    void aStationFromBeforeTheVersionPacketIsUnderstood() throws Exception {
        final CompletableFuture<LoginAccepted> accepted = new CompletableFuture<>();
        final BlockingQueue<de.splatgames.aether.connex.examples.docs.station.ReadingStored> answers =
                new LinkedBlockingQueue<>();
        try (Connex.Server server = collectorThatJoinedLater()) {
            final Connection station = connect(StationProtocol.create(), server,
                    (phase, connection) -> new Station(connection, accepted, answers::add));
            try {
                station.send(LOGIN);
                assertThat(accepted.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
                station.send(new de.splatgames.aether.connex.examples.docs.station.Reading(1, -125));
                assertThat(this.readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125, "main"));
                assertThat(answers.poll(5, TimeUnit.SECONDS))
                        .isEqualTo(new de.splatgames.aether.connex.examples.docs.station.ReadingStored(1));
            } finally {
                station.close();
            }
        }
    }

    @Test
    void aStationThatSaysHelloFirstGetsVersion2() throws Exception {
        try (Connex.Server server = collectorThatJoinedLater()) {
            final Connection station = connect(JoinedLaterProtocol.create(), server,
                    (phase, connection) -> new JoinedLaterStation(connection, this.ready));
            try {
                station.send(new Hello(2));
                assertThat(this.ready.get(5, TimeUnit.SECONDS)).isEqualTo(2);
                station.send(new Reading(1, -125, "roof"));
                assertThat(this.readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125, "roof"));
            } finally {
                station.close();
            }
        }
    }

    @Test
    void anOldCollectorClosesAStationThatSaysHelloFirst() throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (Connex.Server old = Connex.server(StationProtocol.create(), anyPort(), StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection, LOGIN::equals, reading -> { }))) {
            final Connection station = connect(JoinedLaterProtocol.create(), old,
                    (phase, connection) -> new JoinedLaterStation(connection, this.ready));
            station.onClose(closed::complete);
            station.send(new Hello(2));
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(station);
            assertThat(this.ready).isNotDone();
        }
    }

    @Test
    void aStationReportsWithTheVersionOfTheCollector() throws Exception {
        final Reading reading = new Reading(1, -125, "roof");
        try (Connex.Server server = collector()) {
            assertThat(VersionedReport.send(server.localAddress(), LOGIN, reading)).isEqualTo(new ReadingStored(1, 60));
            assertThat(this.readings.poll(5, TimeUnit.SECONDS)).isEqualTo(reading);
        }
    }

    @Test
    void theMigratorGivesTheSameBytesAsTheCodecWrittenByHand() {
        final Codec<Reading> byHand = new ReadingOfVersion1();
        final Codec<Reading> migrating = ReadingShapes.VERSION_1;
        final PacketBuffer first = PacketBuffer.wrapping(Unpooled.buffer());
        final PacketBuffer second = PacketBuffer.wrapping(Unpooled.buffer());
        byHand.encode(first, new Reading(1, -125, "roof"));
        migrating.encode(second, new Reading(1, -125, "roof"));
        assertThat(migrating.decode(first)).isEqualTo(new Reading(1, -125, "main"));
        assertThat(byHand.decode(second)).isEqualTo(new Reading(1, -125, "main"));
        assertThat(first.readableBytes()).isZero();
        assertThat(second.readableBytes()).isZero();
    }

    @Test
    void aMigratorRefusesADirectionItDoesNotSupport() {
        final PacketMigrator<PacketTree> forwardOnly = new PacketMigrator<>() {
            @Override
            protected boolean supportsDirection(final MigrationDirection direction) {
                return direction == MigrationDirection.FORWARD;
            }

            @Override
            protected PacketTree migrateSupported(final PacketTree tree, final MigrationDirection direction) {
                return tree;
            }
        };
        final Codec<Reading> codec = new OlderVersionCodec<>(Reading.CODEC,
                ReadingShapes::version1, ReadingShapes::version2, forwardOnly);
        assertThatThrownBy(() -> codec.encode(PacketBuffer.wrapping(Unpooled.buffer()), new Reading(1, 2, "roof")))
                .isInstanceOf(MigrationDirectionRefusedException.class);
    }

    /** The station of {@link JoinedLaterProtocol}. */
    private record JoinedLaterStation(Connection connection, CompletableFuture<Integer> ready)
            implements WelcomeListener, LoginAnswerListener, ReadingAnswerListener {

        @Override
        public void onWelcome(final Welcome welcome) {
            this.connection.enterPhase(JoinedLaterProtocol.LOGIN_2);
            this.connection.send(LOGIN);
        }

        @Override
        public void onLoginAccepted(final LoginAccepted answer) {
            this.connection.enterPhase(JoinedLaterProtocol.REPORTING_2);
            this.ready.complete(2);
        }

        @Override
        public void onReadingStored(final ReadingStored answer) {
            // Nothing waits for it here.
        }
    }

    private Connex.Server collector() throws Exception {
        return Connex.server(VersionedProtocol.create(), anyPort(), VersionedProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new VersionedCollector(connection, LOGIN::equals,
                        this.versions, this.readings::add));
    }

    private Connex.Server collectorThatJoinedLater() throws Exception {
        return Connex.server(JoinedLaterProtocol.create(), anyPort(), VersionedProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new JoinedLaterCollector(connection, LOGIN::equals, this.readings::add));
    }

    private static Connection connect(final Protocol protocol, final Connex.Server server,
                                      final ListenerFactory listeners) throws Exception {
        return Connex.client(protocol, server.localAddress(), VersionedProtocol.MAX_FRAME_LENGTH, listeners);
    }

    private static InetSocketAddress anyPort() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    }
}
