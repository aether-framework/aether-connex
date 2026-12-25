package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.login.LoginCheck;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

class ReconnectTest {

    private static final InetSocketAddress ANY_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    private static final Login NORTH = new Login("north-pier", "secret");

    @TempDir
    private Path folder;

    private final BlockingQueue<NumberedReading> saved = new LinkedBlockingQueue<>();
    private final ReadingStore store = new ReadingStore((station, reading) -> this.saved.add(reading));

    @Test
    void aStationComesBackAndEachReadingIsStoredOnce() throws Exception {
        final UnconfirmedReadings readings = readings();
        final Connex.Server first = NumberedEnds.server(ANY_PORT, NORTH::equals, this.store);
        final InetSocketAddress address = first.localAddress();
        try (StationLink link = link(address, readings)) {
            assertThat(link).isNotNull();
            readings.report(-125);
            assertThat(this.saved.poll(10, SECONDS)).isEqualTo(new NumberedReading(1, -125));
            first.close();
            readings.report(-118);
            final Connex.Server second = openAgain(address);
            try {
                assertThat(this.saved.poll(20, SECONDS)).isEqualTo(new NumberedReading(2, -118));
                assertThat(await(() -> readings.size() == 0)).isTrue();
                assertThat(this.saved).isEmpty();
            } finally {
                second.close();
            }
        } finally {
            first.close();
        }
    }

    @Test
    void theNumbersGoOnAfterARestartOfTheStation() throws Exception {
        final Set<Long> numbers = new HashSet<>();
        try (Connex.Server server = NumberedEnds.server(ANY_PORT, NORTH::equals, this.store)) {
            final InetSocketAddress address = server.localAddress();
            for (int run = 0; run < 3; run++) {
                try (StationLink link = NumberedEnds.reportOne(address.getHostString(), address.getPort(),
                        this.folder, NORTH)) {
                    assertThat(link).isNotNull();
                    final NumberedReading reading = this.saved.poll(20, SECONDS);
                    assertThat(reading).isNotNull();
                    assertThat(numbers.add(reading.number())).isTrue();
                }
            }
        }
        assertThat(numbers).containsExactlyInAnyOrder(1L, 1_001L, 2_001L);
    }

    @Test
    void theNumbersGoBeyondABlockAndAreUnique() throws Exception {
        final ReadingNumbers first = new ReadingNumbers(this.folder.resolve("next"));
        for (long expected = 1; expected <= 2_500; expected++) {
            assertThat(first.take()).isEqualTo(expected);
        }
        assertThat(new ReadingNumbers(this.folder.resolve("next")).take()).isEqualTo(3_001);
        assertThat(Files.size(this.folder.resolve("next"))).isEqualTo(Long.BYTES);
    }

    @Test
    void anEmptyFileOfAnInterruptedFirstRunCountsFromOne() throws Exception {
        final Path file = Files.createFile(this.folder.resolve("next"));
        assertThat(new ReadingNumbers(file).take()).isEqualTo(1);
        assertThat(new ReadingNumbers(file).take()).isEqualTo(1_001);
    }

    @Test
    void aReadingWhoseAnswerWasLostIsConfirmedAndNotStoredAgain() throws Exception {
        final AtomicReference<Connection> current = new AtomicReference<>();
        final AtomicBoolean cut = new AtomicBoolean();
        final ReadingStore cutting = new ReadingStore((station, reading) -> {
            this.saved.add(reading);
            if (cut.compareAndSet(false, true)) {
                current.get().close();
            }
        });
        final BlockingQueue<Login> logins = new LinkedBlockingQueue<>();
        try (Connex.Server server = Connex.server(NumberedProtocol.create(), ANY_PORT,
                StationProtocol.MAX_FRAME_LENGTH, (phase, connection) -> {
                    current.set(connection);
                    return phase.equals(StationProtocol.LOGIN)
                            ? new LoginCheck(connection, logins::add) : new NumberedSession(connection, cutting);
                })) {
            final UnconfirmedReadings readings = readings();
            readings.report(-125);
            try (StationLink link = link(server.localAddress(), readings)) {
                assertThat(link).isNotNull();
                assertThat(await(() -> readings.size() == 0)).isTrue();
                assertThat(this.saved).containsExactly(new NumberedReading(1, -125));
                assertThat(logins).hasSize(2);
            }
        }
    }

    @Test
    void aReadingThatCannotBeStoredIsRefusedAndTheOthersPass() throws Exception {
        final BlockingQueue<Login> logins = new LinkedBlockingQueue<>();
        final ReadingStore picky = new ReadingStore((station, reading) -> {
            if (reading.number() == 2) {
                throw new IllegalStateException("No place for this one");
            }
            this.saved.add(reading);
        });
        try (Connex.Server server = NumberedEnds.server(ANY_PORT, logins::add, picky)) {
            final UnconfirmedReadings readings = readings();
            for (int i = 1; i <= 4; i++) {
                readings.report(i);
            }
            try (StationLink link = link(server.localAddress(), readings)) {
                assertThat(link).isNotNull();
                assertThat(await(() -> readings.size() == 0)).isTrue();
                assertThat(this.saved).extracting(NumberedReading::number).containsExactly(1L, 3L, 4L);
                assertThat(logins).hasSize(1);
            }
        }
    }

    @Test
    void theWaitGrowsIfEachConnectionEndsSoonAfterTheLogin() throws Exception {
        final BlockingQueue<Long> logins = new LinkedBlockingQueue<>();
        final ReadingStore broken = new ReadingStore((station, reading) -> {
            throw new AssertionError("ends the connection");
        });
        try (Connex.Server server = NumberedEnds.server(ANY_PORT, login -> logins.add(System.nanoTime()), broken)) {
            final UnconfirmedReadings readings = readings();
            readings.report(-125);
            try (StationLink link = link(server.localAddress(), readings)) {
                assertThat(link).isNotNull();
                final List<Long> times = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    final Long time = logins.poll(20, SECONDS);
                    assertThat(time).isNotNull();
                    times.add(time);
                }
                for (int i = 0; i < 3; i++) {
                    assertThat(Duration.ofNanos(times.get(i + 1) - times.get(i)))
                            .isGreaterThanOrEqualTo(Duration.ofMillis(250L << i));
                }
            }
        }
    }

    @Test
    void aClosedLinkStopsTrying() throws Exception {
        final int port;
        try (ServerSocket free = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }
        final StationLink link = new StationLink("127.0.0.1", port, NORTH, readings());
        link.close();
        link.close();
        assertThat(await(link::isStopped)).isTrue();
    }

    @Test
    void theWaitsGrowUpToAMinute() {
        for (int i = 0; i < 1_000; i++) {
            assertThat(StationLink.waitMillis(1)).isBetween(250L, 500L);
            assertThat(StationLink.waitMillis(2)).isBetween(500L, 1_000L);
            assertThat(StationLink.waitMillis(5)).isBetween(4_000L, 8_000L);
            assertThat(StationLink.waitMillis(8)).isBetween(30_000L, 60_000L);
            assertThat(StationLink.waitMillis(1_000)).isBetween(30_000L, 60_000L);
        }
        assertThat(StationLink.failuresAfter(4, Duration.ZERO)).isEqualTo(5);
        assertThat(StationLink.failuresAfter(4, Duration.ofSeconds(59))).isEqualTo(5);
        assertThat(StationLink.failuresAfter(4, Duration.ofMinutes(1))).isEqualTo(1);
    }

    private UnconfirmedReadings readings() throws IOException {
        return new UnconfirmedReadings(new ReadingNumbers(this.folder.resolve("next-number")));
    }

    private static StationLink link(final InetSocketAddress address, final UnconfirmedReadings readings) {
        return new StationLink(address.getHostString(), address.getPort(), NORTH, readings);
    }

    private Connex.Server openAgain(final InetSocketAddress address) throws IOException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return NumberedEnds.server(address, NORTH::equals, this.store);
            } catch (final IOException portIsNotFreeYet) {
                if (attempt == 500) {
                    throw portIsNotFreeYet;
                }
                Thread.sleep(10);
            }
        }
    }

    private static boolean await(final BooleanSupplier condition) throws InterruptedException {
        final long end = System.nanoTime() + SECONDS.toNanos(20);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                return false;
            }
            Thread.sleep(1);
        }
        return true;
    }
}
