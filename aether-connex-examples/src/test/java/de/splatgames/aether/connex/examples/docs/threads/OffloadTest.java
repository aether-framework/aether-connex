package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.connections.OnlineStations;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OffloadTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    /** Keeps the first insert waiting until the test releases it, and remembers the threads. */
    private static final class SlowDatabase implements StationDatabase {

        private final Queue<String> threads = new ConcurrentLinkedQueue<>();
        private final Queue<Integer> inserted = new ConcurrentLinkedQueue<>();
        private final Queue<String> stations = new ConcurrentLinkedQueue<>();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public boolean knows(final Login login) {
            this.threads.add(Thread.currentThread().getName());
            return login.token().equals("secret");
        }

        @Override
        public void insert(final String station, final Reading reading) {
            this.threads.add(Thread.currentThread().getName());
            if (reading.number() == 1) {
                this.entered.countDown();
                try {
                    this.release.await(5, TimeUnit.SECONDS);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            this.inserted.add(reading.number());
            this.stations.add(station);
        }
    }

    @Test
    void theDatabaseIsAskedOffTheEventLoopAndTheOrderIsKept() throws Exception {
        final SlowDatabase database = new SlowDatabase();
        try (Connex.Server server = OffloadedServer.start(ANY_PORT, database)) {
            final BlockingQueue<ReadingStored> slowAnswers = new LinkedBlockingQueue<>();
            final BlockingQueue<ReadingStored> otherAnswers = new LinkedBlockingQueue<>();
            final Connection slow = connect(server, slowAnswers);
            for (int number = 1; number <= 3; number++) {
                slow.send(new Reading(number, 0));
            }
            assertThat(database.entered.await(5, TimeUnit.SECONDS)).isTrue();

            final Connection other = connect(server, otherAnswers);
            other.send(new Reading(7, 0));
            assertThat(otherAnswers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(7));
            assertThat(slowAnswers).isEmpty();

            database.release.countDown();
            for (int number = 1; number <= 3; number++) {
                assertThat(slowAnswers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(number));
            }
            assertThat(database.inserted).containsExactly(7, 1, 2, 3);
            assertThat(database.stations).containsOnly("north-pier");
            assertThat(database.threads).allMatch(name -> name.startsWith("connex-offload-"));
            slow.close();
            other.close();
        }
    }

    @Test
    void aReadingThatIsBeingStoredIsStoredAfterTheConnectionHasEnded() throws Exception {
        final SlowDatabase database = new SlowDatabase();
        final CountDownLatch gone = new CountDownLatch(1);
        final Protocol protocol = OffloadedProtocol.create(DispatchMode.ORDERED_OFFLOAD);
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    connection.onClose(closed -> gone.countDown());
                    return new DatabaseCollector(connection, database);
                })) {
            final Connection station = connect(server, new LinkedBlockingQueue<>());
            station.send(new Reading(1, 0));
            station.send(new Reading(2, 0));
            // Only a call that is already running when the connection ends finishes; a reading that
            // still waits then is skipped. So the station leaves once reading 1 is being stored.
            assertThat(database.entered.await(5, TimeUnit.SECONDS)).isTrue();
            station.close();
            assertThat(gone.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(database.inserted).isEmpty();
            database.release.countDown();
            final long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (database.inserted.isEmpty() && System.nanoTime() < limit) {
                Thread.onSpinWait();
            }
            assertThat(database.inserted).as("reading 1 is stored, reading 2 waited and is skipped")
                    .containsExactly(1);
        }
    }

    @Test
    void enterPhaseIsRefusedInAnOffloadedListener() throws Exception {
        final CompletableFuture<PhaseBoundaryRefusedException> refused = new CompletableFuture<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        final Protocol protocol = OffloadedProtocol.create(DispatchMode.ORDERED_OFFLOAD);

        class Hasty implements LoginListener, ReadingListener {

            private final Connection connection;

            Hasty(final Connection connection) {
                this.connection = connection;
            }

            @Override
            public void onLogin(final Login login) {
                try {
                    this.connection.enterPhase(StationProtocol.REPORTING);
                } catch (final PhaseBoundaryRefusedException refusal) {
                    refused.complete(refusal);
                    throw refusal;
                }
            }

            @Override
            public void onReading(final Reading reading) {
                throw new AssertionError("the collector never entered this phase");
            }
        }

        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Hasty(connection))) {
            final Connection station = Connex.client(OffloadedProtocol.create(DispatchMode.EVENT_LOOP),
                    server.localAddress(), StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new OffloadedStation(connection, new CompletableFuture<>(), answer -> { }));
            station.onClose(closed::complete);
            station.send(new Login("north-pier", "secret"));
            station.enterPhase(StationProtocol.REPORTING);
            assertThat(refused.get(5, TimeUnit.SECONDS).code())
                    .isEqualTo(Diagnostics.PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER);
            assertThat(closed).isNotDone();
            station.send(new Reading(1, 0));
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(station);
        }
    }

    /** Plain sockets that send a reading as soon as the answer is there, many at a time. */
    @Test
    void everyStationThatWaitsForTheAnswerCanSendItsReading() throws Exception {
        final int logins = 500;
        final byte[] login = frame(0, "\nnorth-pier\u0006secret");
        final Semaphore open = new Semaphore(64);
        final AtomicInteger stored = new AtomicInteger();
        final StationDatabase database = new StationDatabase() {
            @Override
            public boolean knows(final Login asked) {
                return asked.equals(new Login("north-pier", "secret"));
            }

            @Override
            public void insert(final String station, final Reading reading) {
                stored.incrementAndGet();
            }
        };
        try (Connex.Server server = OffloadedServer.start(ANY_PORT, database);
             ExecutorService stations = Executors.newVirtualThreadPerTaskExecutor()) {
            final List<Future<byte[]>> answers = new ArrayList<>();
            for (int station = 0; station < logins; station++) {
                answers.add(stations.submit(() -> {
                    open.acquire();
                    try (Socket socket = new Socket(server.localAddress().getAddress(),
                            server.localAddress().getPort())) {
                        socket.setSoTimeout(10_000);
                        socket.getOutputStream().write(login);
                        assertThat(socket.getInputStream().readNBytes(3)).containsExactly(2, 0, 60);
                        socket.getOutputStream().write(new byte[]{3, 1, 1, 0});
                        return socket.getInputStream().readNBytes(3);
                    } finally {
                        open.release();
                    }
                }));
            }
            for (final Future<byte[]> answer : answers) {
                assertThat(answer.get(60, TimeUnit.SECONDS)).containsExactly(2, 1, 1);
            }
        }
        assertThat(stored).hasValue(logins);
    }

    /** The answer comes at once, so it often arrives while the station still does something else. */
    @Test
    void everyStationLogsInAtACollectorThatAnswersAtOnce() throws Exception {
        final int logins = 200;
        final StationDatabase database = new StationDatabase() {
            @Override
            public boolean knows(final Login login) {
                return true;
            }

            @Override
            public void insert(final String station, final Reading reading) {
                // Nothing to wait for: the answer leaves at once.
            }
        };
        try (Connex.Server server = OffloadedServer.start(ANY_PORT, database);
             ExecutorService stations = Executors.newFixedThreadPool(16)) {
            final List<Future<ReadingStored>> answers = new ArrayList<>();
            for (int login = 0; login < logins; login++) {
                answers.add(stations.submit(() -> {
                    final BlockingQueue<ReadingStored> stored = new LinkedBlockingQueue<>();
                    final Visitor station = visit(server, stored);
                    try {
                        station.connection().send(new Reading(1, 0));
                        return stored.poll(5, TimeUnit.SECONDS);
                    } finally {
                        station.leave();
                    }
                }));
            }
            for (final Future<ReadingStored> answer : answers) {
                assertThat(answer.get(30, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1));
            }
        }
    }

    /** The server sends more right behind its answer, while another thread sends to every station that is ready. */
    @Test
    void everyStationReceivesWhatFollowsTheAnswer() throws Exception {
        final int logins = 400;
        final int toAll = 99;
        final OnlineStations stations = new OnlineStations();
        final AtomicInteger names = new AtomicInteger();
        final AtomicBoolean stopped = new AtomicBoolean();
        final Thread everybody = new Thread(() -> {
            while (!stopped.get()) {
                stations.sendToAll(new ReadingStored(toAll));
                LockSupport.parkNanos(20_000);
            }
        });
        final Protocol protocol = OffloadedProtocol.create(DispatchMode.ORDERED_OFFLOAD);
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> phase.equals(StationProtocol.LOGIN) ? (LoginListener) login -> {
                    stations.add("station " + names.incrementAndGet(), connection);
                    connection.requestPhase(StationProtocol.REPORTING);
                    connection.send(new LoginAccepted(60));
                    stations.ready(connection);
                    for (int number = 1; number <= 5; number++) {
                        connection.send(new ReadingStored(number));
                    }
                } : (ReadingListener) reading -> { });
             ExecutorService clients = Executors.newFixedThreadPool(8)) {
            everybody.start();
            final List<Future<List<Integer>>> received = new ArrayList<>();
            for (int login = 0; login < logins; login++) {
                received.add(clients.submit(() -> {
                    final BlockingQueue<ReadingStored> packets = new LinkedBlockingQueue<>();
                    final Visitor station = visit(server, packets);
                    try {
                        final List<Integer> numbers = new ArrayList<>();
                        while (numbers.size() < 5) {
                            final ReadingStored packet = packets.poll(5, TimeUnit.SECONDS);
                            if (packet == null) {
                                clients.shutdownNow();
                                return numbers;
                            }
                            if (packet.number() != toAll) {
                                numbers.add(packet.number());
                            }
                        }
                        return numbers;
                    } finally {
                        station.leave();
                    }
                }));
            }
            for (final Future<List<Integer>> numbers : received) {
                assertThat(numbers.get(50, TimeUnit.SECONDS)).containsExactly(1, 2, 3, 4, 5);
            }
        } finally {
            stopped.set(true);
            everybody.join();
        }
    }

    @Test
    void aRefusedLoginEndsAtOnce() throws Exception {
        final StationDatabase nobody = new StationDatabase() {
            @Override
            public boolean knows(final Login login) {
                return false;
            }

            @Override
            public void insert(final String station, final Reading reading) {
                throw new AssertionError("nobody has logged in");
            }
        };
        try (Connex.Server server = OffloadedServer.start(ANY_PORT, nobody)) {
            assertThatThrownBy(() -> connect(server, new LinkedBlockingQueue<>()))
                    .isInstanceOf(ExecutionException.class).hasRootCauseMessage("Connection closed");
        }
    }

    @Test
    void aConnectionHasOneAttemptToLogIn() throws Exception {
        final AtomicInteger asked = new AtomicInteger();
        final StationDatabase nobody = new StationDatabase() {
            @Override
            public boolean knows(final Login login) {
                asked.incrementAndGet();
                return false;
            }

            @Override
            public void insert(final String station, final Reading reading) {
                throw new AssertionError("nobody has logged in");
            }
        };
        final byte[] login = frame(0, "\nnorth-pier\u0006secret");
        try (Connex.Server server = OffloadedServer.start(ANY_PORT, nobody);
             Socket socket = new Socket(server.localAddress().getAddress(), server.localAddress().getPort())) {
            socket.setSoTimeout(5_000);
            final ByteArrayOutputStream twice = new ByteArrayOutputStream();
            twice.write(login);
            twice.write(login);
            socket.getOutputStream().write(twice.toByteArray());
            assertThat(socket.getInputStream().read()).isEqualTo(-1);
        }
        assertThat(asked).hasValue(1);
    }

    private static byte[] frame(final int id, final String content) {
        final byte[] bytes = content.getBytes(StandardCharsets.US_ASCII);
        final byte[] frame = new byte[bytes.length + 2];
        frame[0] = (byte) (bytes.length + 1);
        frame[1] = (byte) id;
        System.arraycopy(bytes, 0, frame, 2, bytes.length);
        return frame;
    }

    private static Connection connect(final Connex.Server server,
                                      final BlockingQueue<ReadingStored> answers) throws Exception {
        return OffloadedStation.logIn(server.localAddress(), answers::add);
    }

    private static Visitor visit(final Connex.Server server,
                                 final BlockingQueue<ReadingStored> answers) throws Exception {
        final AtomicReference<Thread> loop = new AtomicReference<>();
        final Connection connection = OffloadedStation.logIn(server.localAddress(), answer -> {
            loop.compareAndSet(null, Thread.currentThread());
            answers.add(answer);
        });
        return new Visitor(connection, loop);
    }

    /**
     * One of many stations that log in one after the other, with the event loop thread its answers
     * arrived on.
     *
     * <p>Every client has an event loop thread of its own, and closing the client lets that thread
     * end without waiting for it. On Java 25 and later, a thread that ends gives back the direct
     * memory it used, and the JVM checks every other thread while it does so. Hundreds of clients
     * that come and go quickly on few processors leave so many threads ending at once that each
     * of them takes longer, until the server's own threads hardly get their turn. So each station
     * waits for its thread before the next one starts.
     */
    private record Visitor(Connection connection, AtomicReference<Thread> loop) {

        void leave() throws InterruptedException {
            this.connection.close();
            final Thread thread = this.loop.get();
            if (thread != null) {
                thread.join(TimeUnit.SECONDS.toMillis(10));
            }
        }
    }
}
