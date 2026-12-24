package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.login.LoginCheck;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectionsTest {

    private static final InetSocketAddress ANY_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    private static final Login NORTH = new Login("north-pier", "secret");
    private static final Login SOUTH = new Login("south-pier", "secret");
    private static final int LIMIT = StationProtocol.MAX_FRAME_LENGTH;

    private final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();

    // ---- start-and-stop-a-server, connect-a-client

    @Test
    void aStationReportsToACollectorAndTheCollectorStops() throws Exception {
        final CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add);
        final InetSocketAddress address = collector.address();
        assertThat(StationClient.report(address, NORTH, new Reading(1, -125))).isEqualTo(new ReadingStored(1));
        assertThat(this.readings.poll(5, SECONDS)).isEqualTo(new Reading(1, -125));

        assertThatThrownBy(() -> new CollectorServer(address, ConnectionsTest::isKnown, this.readings::add))
                .isInstanceOf(IOException.class).hasMessageContaining("Address already in use");

        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final CompletableFuture<Connection> ended = new CompletableFuture<>();
        final Connection open = Connex.client(StationProtocol.create(), address, LIMIT,
                (phase, self) -> new Station(self, ready, answer -> { }));
        open.onClose(ended::complete);
        open.send(NORTH);
        ready.get(5, SECONDS);
        collector.close();
        collector.close();
        ended.get(5, SECONDS);
        assertThatThrownBy(() -> StationClient.report(address, NORTH, new Reading(2, 0)))
                .isInstanceOf(ConnectException.class).hasMessageContaining("Connection refused");
    }

    @Test
    void closeWaitsForConnectionsThatArriveWhileItStops() throws Exception {
        final CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add);
        final InetSocketAddress address = collector.address();
        final CountDownLatch connected = new CountDownLatch(20);
        final List<Thread> strangers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            strangers.add(Thread.startVirtualThread(() -> {
                for (int round = 0; round < 2_000; round++) {
                    try (Socket stranger = new Socket(address.getAddress(), address.getPort())) {
                        connected.countDown();
                        stranger.setSoTimeout(2);
                        stranger.getInputStream().read();
                    } catch (final SocketTimeoutException stillOpen) {
                        // The collector says nothing to a stranger, so the next one comes.
                    } catch (final IOException stopped) {
                        return;
                    }
                }
            }));
        }
        assertThat(connected.await(5, SECONDS)).isTrue();
        collector.close();
        assertThat(collector.size()).isZero();
        for (final Thread stranger : strangers) {
            assertThat(stranger.join(Duration.ofSeconds(5))).isTrue();
        }
        assertThat(collector.size()).isZero();
    }

    @Test
    void aRefusedLoginEndsTheWaitAtOnce() {
        try (CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add)) {
            assertThatThrownBy(() -> StationClient.report(collector.address(),
                    new Login("north-pier", "guessed"), new Reading(1, 0)))
                    .isInstanceOf(ExecutionException.class).hasRootCauseMessage("Connection closed");
        } catch (final IOException noPort) {
            throw new AssertionError(noPort);
        }
    }

    @Test
    void anUnknownHostIsAnIOException() {
        assertThatThrownBy(() -> StationClient.report(new InetSocketAddress("collector.invalid", 7400),
                NORTH, new Reading(1, 0))).isInstanceOf(UnknownHostException.class);
    }

    // ---- write-listeners-with-state

    @Test
    void eachConnectionHasItsOwnSessions() throws Exception {
        final BlockingQueue<String> log = new LinkedBlockingQueue<>();
        try (Connex.Server server = Sessions.server(ANY_PORT, ConnectionsTest::isKnown, log::add)) {
            StationClient.report(server.localAddress(), NORTH, new Reading(1, -125));
            StationClient.report(server.localAddress(), SOUTH, new Reading(1, -90));
            assertThat(log.poll(5, SECONDS) + "\n" + log.poll(5, SECONDS) + "\n")
                    .isEqualTo(resource("two-sessions.txt"));
        }
    }

    @Test
    void aLoginCheckDecidesOncePerConnection() {
        final List<String> calls = new ArrayList<>();
        final List<Login> checked = new ArrayList<>();
        final LoginCheck session = new LoginCheck(recording(calls),
                login -> checked.add(login) && isKnown(login));
        session.onLogin(new Login("north-pier", "guessed"));
        session.onLogin(NORTH);
        assertThat(checked).containsExactly(new Login("north-pier", "guessed"));
        assertThat(calls).containsExactly("close");
    }

    @Test
    void theFactoryRunsOncePerPhaseAndCannotSend() throws Exception {
        final BlockingQueue<String> calls = new LinkedBlockingQueue<>();
        final CompletableFuture<Throwable> refused = new CompletableFuture<>();
        try (Connex.Server server = Connex.server(StationProtocol.create(), ANY_PORT, LIMIT, (phase, connection) -> {
            calls.add(phase.name());
            try {
                connection.send(new LoginAccepted(60));
            } catch (final IllegalStateException tooEarly) {
                refused.complete(tooEarly);
            }
            return new Collector(connection, ConnectionsTest::isKnown, this.readings::add);
        })) {
            StationClient.report(server.localAddress(), NORTH, new Reading(1, -125));
            assertThat(calls).containsExactlyInAnyOrder("login", "reporting");
            assertThat(refused.get(5, SECONDS)).hasMessageStartingWith("This connection has nothing to send through "
                    + "until the install that is building it has returned.");
        }
    }

    @Test
    void aCloseListenerOfAFactoryThatThrowsDoesNotRun() throws Exception {
        final CountDownLatch thrown = new CountDownLatch(1);
        final BlockingQueue<Connection> closed = new LinkedBlockingQueue<>();
        try (Connex.Server server = Connex.server(StationProtocol.create(), ANY_PORT, LIMIT, (phase, connection) -> {
            connection.onClose(closed::add);
            thrown.countDown();
            throw new IllegalStateException("No listener for this one");
        }); Socket stranger = new Socket(server.localAddress().getAddress(), server.localAddress().getPort())) {
            stranger.setSoTimeout(5_000);
            assertThat(thrown.await(5, SECONDS)).isTrue();
            assertThat(stranger.getInputStream().read()).isEqualTo(-1);
            assertThat(closed).isEmpty();
        }
    }

    // ---- send-packets

    @Test
    void aListenerSeesItsMistakeAndGoesOn() throws Exception {
        final BlockingQueue<String> log = new LinkedBlockingQueue<>();
        try (CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add)) {
            final Connection station = Connex.client(StationProtocol.create(), collector.address(), LIMIT,
                    (phase, self) -> new EagerStation(self, log::add));
            try {
                station.send(NORTH);
                assertThat(log.poll(5, SECONDS) + "\n" + log.poll(5, SECONDS) + "\n")
                        .isEqualTo(resource("send-from-a-listener.txt"));
                assertThat(this.readings.poll(5, SECONDS)).isEqualTo(new Reading(2, -118));
            } finally {
                station.close();
            }
        }
    }

    @Test
    void aMistakeFromAnotherThreadClosesTheConnection() throws Exception {
        final CompletableFuture<Connection> ended = new CompletableFuture<>();
        try (CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add)) {
            final Connection station = Connex.client(StationProtocol.create(), collector.address(), LIMIT,
                    (phase, self) -> new Station(self, new CompletableFuture<>(), answer -> { }));
            station.onClose(ended::complete);
            station.send(new Reading(1, -125));
            ended.get(5, SECONDS);
            station.send(NORTH);
            assertThat(this.readings).isEmpty();
        }
    }

    @Test
    void aPacketThatIsTooLongForAFrameIsRefusedInTheListener() throws Exception {
        final CompletableFuture<String> refused = new CompletableFuture<>();
        try (Connex.Server server = Connex.server(StationProtocol.create(), ANY_PORT, 2, (phase, connection) ->
                new Collector(connection, ConnectionsTest::isKnown, this.readings::add));
             Connex.Server small = Connex.server(RefusalProtocol.create(), ANY_PORT, 60, (phase, connection) ->
                     new LoginOnly(login -> {
                         try {
                             connection.send(new LoginRefused("x".repeat(100)));
                         } catch (final IllegalArgumentException tooLong) {
                             refused.complete(tooLong.getMessage());
                         }
                     }))) {
            assertThat(server.localAddress()).isNotEqualTo(small.localAddress());
            final Connection station = Connex.client(RefusalProtocol.create(), small.localAddress(), 60,
                    (phase, self) -> new ClosingStation(self, reason -> { }));
            station.send(NORTH);
            assertThat(refused.get(5, SECONDS) + "\n").isEqualTo(resource("send-too-long.txt"));
            station.close();
        }
    }

    // ---- wait-for-an-answer

    @Test
    void answersReachTheCallerThatAsked() throws Exception {
        try (CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add)) {
            assertThat(ReadingReport.reportTwo(collector.address(), NORTH))
                    .isEqualTo(List.of(new ReadingStored(0), new ReadingStored(1)));
        }
    }

    @Test
    void aSilentCollectorACloseAndTooManyCallsEndTheWait() throws Exception {
        final PendingReadings pending = new PendingReadings(Duration.ofMillis(200));
        final PendingReadings patient = new PendingReadings(Duration.ofSeconds(30));
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        try (Connex.Server server = Connex.server(StationProtocol.create(), ANY_PORT, LIMIT,
                (phase, connection) -> new ForgetfulCollector(connection))) {
            final Connection station = Connex.client(StationProtocol.create(), server.localAddress(), LIMIT,
                    (phase, self) -> new Station(self, ready, pending::answered));
            station.onClose(ended -> patient.connectionClosed());
            station.send(NORTH);
            ready.get(5, SECONDS);

            assertThatThrownBy(() -> pending.report(station, 1).get(5, SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(TimeoutException.class);
            assertThat(pending.size()).isZero();
            pending.answered(new ReadingStored(0));

            final CompletableFuture<ReadingStored> waiting = patient.report(station, 1);
            for (int i = 1; i < 100; i++) {
                patient.report(station, 1);
            }
            assertThatThrownBy(() -> patient.report(station, 1).get(5, SECONDS)).hasRootCauseMessage("Too many");
            assertThat(waiting).isNotDone();
            station.close();
            assertThatThrownBy(() -> waiting.get(5, SECONDS)).hasRootCauseMessage("Connection closed");
            assertThatThrownBy(() -> patient.report(station, 1).get(5, SECONDS))
                    .hasRootCauseMessage("Connection closed");
        }
        assertThat(awaitTrue(() -> patient.size() == 0)).isTrue();
    }

    // ---- send-to-many-connections

    @Test
    void aNewIntervalReachesEveryStationThatIsLoggedIn() throws Exception {
        final OnlineStations stations = new OnlineStations();
        final BlockingQueue<String> log = new LinkedBlockingQueue<>();
        final Protocol protocol = IntervalProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, LIMIT, (phase, connection) ->
                new IntervalCollector(connection, ConnectionsTest::isKnown, stations))) {
            final Connection stranger = interval(protocol, server, "stranger", log);
            final Connection north = interval(protocol, server, "north", log);
            north.send(NORTH);
            assertThat(log.poll(5, SECONDS)).isEqualTo("north in");
            final Connection south = interval(protocol, server, "south", log);
            south.send(SOUTH);
            assertThat(log.poll(5, SECONDS)).isEqualTo("south in");
            // The answer to the login leaves before the collector changes the phase, so this can take a moment.
            assertThat(awaitTrue(() -> stations.sendTo("north-pier", new NewInterval(10))
                    && stations.sendTo("south-pier", new NewInterval(10)))).isTrue();
            stations.sendToAll(new NewInterval(30));
            assertThat(drainUntil(log, "north 30", "south 30")).isTrue();

            final CompletableFuture<Connection> refused = new CompletableFuture<>();
            final Connection second = interval(protocol, server, "second", log);
            second.onClose(refused::complete);
            second.send(NORTH);
            refused.get(5, SECONDS);
            assertThat(stations.sendTo("north-pier", new NewInterval(20))).isTrue();
            assertThat(drainUntil(log, "north 20")).isTrue();

            north.close();
            assertThat(awaitTrue(() -> !stations.sendTo("north-pier", new NewInterval(5)))).isTrue();
            final Connection again = interval(protocol, server, "again", log);
            again.send(NORTH);
            assertThat(drainUntil(log, "again in")).isTrue();
            assertThat(awaitTrue(() -> stations.sendTo("north-pier", new NewInterval(5)))).isTrue();
            assertThat(drainUntil(log, "again 5")).isTrue();
            south.close();
            assertThat(awaitTrue(() -> !stations.sendTo("south-pier", new NewInterval(5)))).isTrue();
            assertThat(log).noneMatch(line -> line.startsWith("stranger"));
            stranger.close();
            again.close();
        }
    }

    @Test
    void aCollectorWithAListDecidesOncePerConnection() {
        final OnlineStations stations = new OnlineStations();
        final List<String> calls = new ArrayList<>();
        final List<Login> checked = new ArrayList<>();
        final IntervalCollector collector = new IntervalCollector(recording(calls),
                login -> checked.add(login) && isKnown(login), stations);
        collector.onLogin(new Login("north-pier", "guessed"));
        collector.onLogin(NORTH);
        assertThat(checked).containsExactly(new Login("north-pier", "guessed"));
        assertThat(calls).containsExactly("close");
        assertThat(stations.add("north-pier", recording(new ArrayList<>()))).isTrue();
    }

    private static Connection interval(final Protocol protocol, final Connex.Server server, final String name,
                                       final BlockingQueue<String> log) throws IOException {
        return Connex.client(protocol, server.localAddress(), LIMIT, (phase, self) ->
                new IntervalStation(self, ready -> log.add(name + " in"), seconds -> log.add(name + " " + seconds)));
    }

    // ---- close-and-notice-a-close

    @Test
    void theLastPacketArrivesBeforeTheClose() throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        try (CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add)) {
            final Connection station = Connex.client(StationProtocol.create(), collector.address(), LIMIT,
                    (phase, self) -> new Station(self, ready, answer -> { }));
            station.send(NORTH);
            ready.get(5, SECONDS);
            ClosingEnds.sayGoodbye(station);
            assertThat(this.readings.poll(5, SECONDS)).isEqualTo(new Reading(2, -118));
        }
    }

    @Test
    void aRefusedStationLearnsTheReason() throws Exception {
        try (Connex.Server server = Connex.server(RefusalProtocol.create(), ANY_PORT, LIMIT,
                (phase, connection) -> new RefusingCollector(connection, ConnectionsTest::isKnown))) {
            assertThat(printed(() -> ClosingEnds.loginAndWaitForTheEnd(server.localAddress(),
                    new Login("north-pier", "guessed")))).isEqualTo(resource("refused-output.txt"));
        }
    }

    @Test
    void aRefusingCollectorDecidesOncePerConnection() {
        final List<String> calls = new ArrayList<>();
        final List<Login> checked = new ArrayList<>();
        final RefusingCollector collector = new RefusingCollector(recording(calls),
                login -> checked.add(login) && isKnown(login));
        collector.onLogin(new Login("north-pier", "guessed"));
        collector.onLogin(NORTH);
        assertThat(checked).containsExactly(new Login("north-pier", "guessed"));
        assertThat(calls).containsExactly("send", "close");
    }

    @Test
    void theEndIsNoticedAfterTheClose() throws Exception {
        try (CollectorServer collector = new CollectorServer(ANY_PORT, ConnectionsTest::isKnown, this.readings::add)) {
            final Connection station = Connex.client(StationProtocol.create(), collector.address(), LIMIT,
                    (phase, self) -> new Station(self, new CompletableFuture<>(), answer -> { }));
            assertThat(printed(() -> ClosingEnds.closeAndWait(station))).isEqualTo("Connection ended\n");
        }
    }

    // ---- detect-a-silent-peer

    @Test
    void bothEndsStayConnectedWhileTheySendSignsOfLife() throws Exception {
        final CountDownLatch signs = new CountDownLatch(30);
        try (Heartbeat heartbeat = new Heartbeat(Duration.ofMillis(50), Duration.ofSeconds(1));
             Connex.Server server = WatchedEnds.server(ANY_PORT, heartbeat)) {
            final CompletableFuture<Connection> ended = new CompletableFuture<>();
            final Connection station = Connex.client(StillHereProtocol.create(), server.localAddress(), LIMIT,
                    (phase, self) -> new WatchedStation(self, heartbeat, signs::countDown));
            heartbeat.watch(station);
            station.onClose(ended::complete);
            station.send(NORTH);
            assertThat(signs.await(10, SECONDS)).isTrue();
            assertThat(ended).isNotDone();
            assertThat(station.phase()).isEqualTo(StationProtocol.REPORTING);
            station.close();
            ended.get(5, SECONDS);
        }
    }

    @Test
    void theCollectorClosesASilentStation() throws Exception {
        try (Heartbeat heartbeat = new Heartbeat(Duration.ofMillis(50), Duration.ofMillis(200));
             Connex.Server server = WatchedEnds.server(ANY_PORT, heartbeat)) {
            // @start region="detect-a-silent-peer-check"
            InetSocketAddress address = server.localAddress();
            try (Socket silent = new Socket(address.getAddress(),
                    address.getPort())) {
                silent.setSoTimeout(5_000);
                byte[] signs = silent.getInputStream().readAllBytes();
                assertThat(signs).startsWith(1, 9);
            }
            // @end
        }
    }

    @Test
    void theStationClosesTheConnectionToASilentCollector() throws Exception {
        try (Heartbeat heartbeat = new Heartbeat(Duration.ofMillis(50), Duration.ofMillis(200));
             ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            final CompletableFuture<Connection> ended = new CompletableFuture<>();
            WatchedEnds.client((InetSocketAddress) silent.getLocalSocketAddress(), heartbeat)
                    .onClose(ended::complete);
            ended.get(5, SECONDS);
        }
    }

    // ---- helpers

    private static Connection recording(final List<String> calls) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (self, method, arguments) -> {
                    calls.add(method.getName());
                    return null;
                });
    }

    private static String printed(final ThrowingCallable sample) throws Exception {
        final PrintStream before = System.out;
        final ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            sample.call();
        } catch (final Error | Exception failure) {
            throw failure;
        } catch (final Throwable other) {
            throw new AssertionError(other);
        } finally {
            System.setOut(before);
        }
        return printed.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static boolean isKnown(final Login login) {
        return login.equals(NORTH) || login.equals(SOUTH);
    }

    private static boolean drainUntil(final BlockingQueue<String> log, final String... wanted)
            throws InterruptedException {
        final List<String> missing = new ArrayList<>(List.of(wanted));
        while (!missing.isEmpty()) {
            final String line = log.poll(5, SECONDS);
            if (line == null) {
                return false;
            }
            missing.remove(line);
        }
        return true;
    }

    private static boolean awaitTrue(final BooleanSupplier condition) {
        final long end = System.nanoTime() + SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = ConnectionsTest.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private record LoginOnly(Consumer<Login> seen) implements LoginListener, ReadingListener {

        @Override
        public void onLogin(final Login login) {
            this.seen.accept(login);
        }

        @Override
        public void onReading(final Reading reading) {
            throw new AssertionError(reading);
        }
    }

    private record ForgetfulCollector(Connection connection) implements LoginListener, ReadingListener {

        @Override
        public void onLogin(final Login login) {
            this.connection.send(new LoginAccepted(60));
            this.connection.enterPhase(StationProtocol.REPORTING);
        }

        @Override
        public void onReading(final Reading reading) {
            // Never answers.
        }
    }
}
