package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

class LoginTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private static final Duration LONG = Duration.ofSeconds(30);

    private final StationTokens tokens = new StationTokens(Map.of("north-pier", "secret"));

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    private final BlockingQueue<String> log = new LinkedBlockingQueue<>();

    private final BlockingQueue<String> answers = new LinkedBlockingQueue<>();

    @AfterEach
    void stopTheTimer() {
        this.timer.shutdownNow();
    }

    @Test
    void aKnownStationReportsUnderItsName() throws Exception {
        assertThat(logIn(new Login("north-pier", "secret"), LONG)).isEqualTo("accepted");
        assertThat(this.log.poll(5, TimeUnit.SECONDS)).isEqualTo("north-pier: reading 1");
    }

    // @start region="let-only-known-peers-in-test"
    @Test
    void aStationWithAWrongTokenIsDisconnected() throws Exception {
        assertThat(logIn(new Login("north-pier", "guess"), LONG))
                .isEqualTo("closed");
        assertThat(logIn(new Login("south-pier", "secret"), LONG))
                .isEqualTo("closed");
        assertThat(this.log).isEmpty();
    }

    @Test
    void aSilentStationIsDisconnected() throws Exception {
        assertThat(logIn(null, Duration.ofMillis(200))).isEqualTo("closed");
    }
    // @end

    @Test
    void aStationThatLoggedInInTimeStays() throws Exception {
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = open(protocol, Duration.ofMillis(300))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH, this::station);
            connection.onClose(ended -> this.answers.add("closed"));
            connection.send(new Login("north-pier", "secret"));
            assertThat(this.answers.poll(5, TimeUnit.SECONDS)).isEqualTo("accepted");
            assertThat(this.answers.poll(5, TimeUnit.SECONDS)).isEqualTo("stored 1");
            assertThat(this.answers.poll(700, TimeUnit.MILLISECONDS)).isNull();
            connection.close();
        }
    }

    @Test
    void aSecondAttemptOnTheSameConnectionCountsForNothing() throws Exception {
        final BlockingQueue<String> asked = new LinkedBlockingQueue<>();
        final Predicate<Login> known = login -> {
            asked.add(login.token());
            return this.tokens.isKnown(login);
        };
        try (Connex.Server server = Connex.server(StationProtocol.create(), ANY_PORT,
                StationProtocol.MAX_FRAME_LENGTH, new LoginDeadline(known, this.log::add, this.timer, LONG));
             Socket socket = new Socket()) {
            socket.connect(server.localAddress(), 5_000);
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(HexFormat.of().parseHex(
                    "12" + "00" + "0a6e6f7274682d70696572" + "056775657373"
                            + "13" + "00" + "0a6e6f7274682d70696572" + "06736563726574"));
            assertThat(socket.getInputStream().read()).isEqualTo(-1);
        }
        assertThat(asked).containsExactly("guess");
    }

    @Test
    void aLookUpThatWaitsRunsBesideTheEventLoop() throws Exception {
        final BlockingQueue<String> threads = new LinkedBlockingQueue<>();
        final Predicate<Login> lookUp = login -> {
            threads.add(Thread.currentThread().getName());
            return this.tokens.isKnown(login);
        };
        final Protocol protocol = WaitingProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                        ? new WaitingLoginCheck(connection, lookUp)
                        : new NamedReports(connection, this.log::add))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH, (phase, established) -> phase.equals(StationProtocol.LOGIN)
                            ? new WaitingStation(established)
                            : (ReadingAnswerListener) stored -> this.answers.add("stored " + stored.number()));
            connection.send(new Login("north-pier", "secret"));
            assertThat(this.log.poll(5, TimeUnit.SECONDS)).isEqualTo("north-pier: reading 1");
            assertThat(this.answers.poll(5, TimeUnit.SECONDS)).isEqualTo("stored 1");
            assertThat(threads.poll(5, TimeUnit.SECONDS)).startsWith("connex-offload");
            connection.close();
        }
    }

    /** Logs in, or stays silent for {@code null}, and tells what came first. */
    private String logIn(final Login login, final Duration limit) throws Exception {
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = open(protocol, limit)) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH, this::station);
            connection.onClose(ended -> this.answers.add("closed"));
            if (login != null) {
                connection.send(login);
            }
            final String first = this.answers.poll(5, TimeUnit.SECONDS);
            if ("accepted".equals(first)) {
                assertThat(this.answers.poll(5, TimeUnit.SECONDS)).isEqualTo("stored 1");
            }
            connection.close();
            this.answers.clear();
            return first;
        }
    }

    private Connex.Server open(final Protocol protocol, final Duration limit) throws IOException {
        return Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                new LoginDeadline(this.tokens::isKnown, this.log::add, this.timer, limit));
    }

    private PacketListener station(final PhaseId phase, final Connection connection) {
        if (!phase.equals(StationProtocol.LOGIN)) {
            return (ReadingAnswerListener) stored -> this.answers.add("stored " + stored.number());
        }
        return (LoginAnswerListener) answer -> {
            this.answers.add("accepted");
            connection.enterPhase(StationProtocol.REPORTING);
            connection.send(new Reading(1, -125));
        };
    }
}
