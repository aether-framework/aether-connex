package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/** A station that waits for its answer is served, whichever thread gives the answer. */
class LaterAnswerTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    /**
     * Enough logins that an answer sent before the move meets a reading in the old phase: that happens to nearly every
     * one. Not many more, because each login takes a port, and a system has only some thousands of them to give.
     */
    private static final int LOGINS = 1_000;

    private static final int AT_ONCE = 16;

    private static final byte[] LOGIN = HexFormat.of().parseHex(
            "13" + "00" + "0a6e6f7274682d70696572" + "06736563726574");

    private static final byte[] READING = HexFormat.of().parseHex("04" + "01" + "01" + "f901");

    @Test
    void noStationIsRefusedWhenAThreadOfTheApplicationAnswers() throws Exception {
        try (ExecutorService operators = Executors.newFixedThreadPool(4)) {
            assertThat(loginsWithoutAStoredReading(LaterAnswer.create(),
                    connection -> operators.execute(() -> LaterAnswer.accept(connection)))).isZero();
        }
    }

    @Test
    void noStationIsRefusedWhenAnOffloadedListenerAnswers() throws Exception {
        final ConcurrentHashMap<String, Boolean> threads = new ConcurrentHashMap<>();
        assertThat(loginsWithoutAStoredReading(LaterAnswer.createOffloaded(), connection -> {
            threads.put(Thread.currentThread().getName(), true);
            LaterAnswer.accept(connection);
        })).isZero();
        assertThat(threads.keySet()).isNotEmpty().allMatch(name -> name.startsWith("connex-offload"));
    }

    @Test
    void noStationIsRefusedWhenAThreadOfTheApplicationAnswersInOneStep() throws Exception {
        try (ExecutorService operators = Executors.newFixedThreadPool(4)) {
            assertThat(loginsWithoutAStoredReading(LaterAnswer.createForOneStep(false),
                    connection -> operators.execute(() -> LaterAnswer.acceptInOneStep(connection)))).isZero();
        }
    }

    @Test
    void noStationIsRefusedWhenAnOffloadedListenerAnswersInOneStep() throws Exception {
        assertThat(loginsWithoutAStoredReading(LaterAnswer.createForOneStep(true), LaterAnswer::acceptInOneStep))
                .isZero();
    }

    @Test
    void theStationMovesInItsListenerAsUsual() throws Exception {
        final BlockingQueue<String> collector = new LinkedBlockingQueue<>();
        final BlockingQueue<Integer> stored = new LinkedBlockingQueue<>();
        for (final Protocol protocol : List.of(LaterAnswer.create(), LaterAnswer.createOffloaded())) {
            try (ExecutorService operator = Executors.newSingleThreadExecutor();
                 Connex.Server server = open(protocol,
                         connection -> operator.execute(() -> LaterAnswer.accept(connection)), collector::add)) {
                final Connection connection = Connex.client(LaterAnswer.create(), server.localAddress(),
                        StationProtocol.MAX_FRAME_LENGTH,
                        (phase, established) -> new BothAnswers(established, stored::add));
                connection.send(new Login("north-pier", "secret"));
                assertThat(stored.poll(5, TimeUnit.SECONDS)).isEqualTo(1);
                assertThat(collector.poll(5, TimeUnit.SECONDS)).isEqualTo("Reading 1: -12.5 degrees");
                connection.close();
            }
        }
    }

    /** Logs in many times, sends each reading only after the answer, and counts the readings that were not stored. */
    private static int loginsWithoutAStoredReading(final Protocol protocol, final Consumer<Connection> answer)
            throws Exception {
        int lost = 0;
        try (Connex.Server server = open(protocol, answer, line -> { });
             ExecutorService stations = Executors.newFixedThreadPool(AT_ONCE)) {
            final List<Future<Integer>> results = new ArrayList<>();
            for (int station = 0; station < AT_ONCE; station++) {
                final int logins = LOGINS / AT_ONCE;
                results.add(stations.submit(() -> {
                    int refused = 0;
                    for (int login = 0; login < logins; login++) {
                        refused += readingIsStored(server.localAddress()) ? 0 : 1;
                    }
                    return refused;
                }));
            }
            for (final Future<Integer> result : results) {
                lost += result.get(60, TimeUnit.SECONDS);
            }
        }
        return lost;
    }

    private static boolean readingIsStored(final InetSocketAddress address) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(address, 30_000);
            socket.setSoTimeout(30_000);
            socket.setTcpNoDelay(true);
            final InputStream in = socket.getInputStream();
            socket.getOutputStream().write(LOGIN);
            assertThat(in.readNBytes(3)).as("the answer to the login").containsExactly(2, 0, 60);
            try {
                socket.getOutputStream().write(READING);
                return in.readNBytes(3).length == 3;
            } catch (final IOException closedByTheCollector) {
                return false;
            }
        }
    }

    private static Connex.Server open(final Protocol protocol, final Consumer<Connection> answer,
                                      final Consumer<String> log) throws IOException {
        return Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                        ? (LoginListener) login -> answer.accept(connection)
                        : new CollectorReports(connection, log));
    }

    /** The station: one listener for both phases, because the answer to the login has a place in both. */
    private record BothAnswers(Connection connection, Consumer<Integer> stored)
            implements LoginAnswerListener, ReadingAnswerListener {

        @Override
        public void onLoginAccepted(final LoginAccepted answer) {
            this.connection.enterPhase(StationProtocol.REPORTING);
            this.connection.send(new Reading(1, -125));
        }

        @Override
        public void onReadingStored(final ReadingStored answer) {
            this.stored.accept(answer.number());
        }
    }
}
