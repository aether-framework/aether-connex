package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class PhasesTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private static final Login LOGIN = new Login("north-pier", "secret");

    private final BlockingQueue<String> collector = new LinkedBlockingQueue<>();

    private final BlockingQueue<String> station = new LinkedBlockingQueue<>();

    @Test
    void bothEndsMoveAndTheFirstReadingArrives() throws Exception {
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = open(protocol, PhaseListeners.collector(this.collector::add))) {
            final Connection connection = connect(protocol, server, PhaseListeners.station(this.station::add));
            connection.send(LOGIN);
            assertThat(lines(this.collector, 2)).isEqualTo(resource("move-collector-output.txt"));
            assertThat(lines(this.station, 2)).isEqualTo(resource("move-station-output.txt"));
            connection.close();
        }
    }

    @Test
    void anAnswerSentAfterTheMoveHasNoIdInTheNewPhase() throws Exception {
        final CompletableFuture<Throwable> thrown = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = open(protocol, (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                ? (LoginListener) login -> {
                    connection.enterPhase(StationProtocol.REPORTING);
                    try {
                        connection.send(new LoginAccepted(60));
                    } catch (final IllegalArgumentException refused) {
                        thrown.complete(refused);
                        throw refused;
                    }
                }
                : new CollectorReports(connection, this.collector::add))) {
            final Connection connection = connect(protocol, server, PhaseListeners.station(this.station::add));
            final CompletableFuture<Connection> closed = new CompletableFuture<>();
            connection.onClose(closed::complete);
            connection.send(LOGIN);
            assertThat(thrown.get(5, TimeUnit.SECONDS)).hasMessageStartingWith("Phase reporting registers no id for ")
                    .hasMessageContaining("LoginAccepted in direction TO_INITIATOR");
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.station).isEmpty();
        }
    }

    @Test
    void aStationThatStaysInLoginClosesItsOwnConnection() throws Exception {
        final Protocol protocol = StationProtocol.create();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        final CompletableFuture<LoginAccepted> accepted = new CompletableFuture<>();
        try (Connex.Server server = open(protocol, PhaseListeners.collector(this.collector::add))) {
            final Connection connection = connect(protocol, server, (phase, established) ->
                    phase.equals(StationProtocol.LOGIN) ? (LoginAnswerListener) accepted::complete
                            : new StationReports(this.station::add));
            connection.onClose(closed::complete);
            connection.send(LOGIN);
            accepted.get(5, TimeUnit.SECONDS);
            assertThat(connection.phase()).isEqualTo(StationProtocol.LOGIN);
            connection.send(new Reading(1, -125));
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.collector).containsExactly("north-pier is logged in");
        }
    }

    @Test
    void aMoveThatIsNotDeclaredIsRefused() throws Exception {
        final CompletableFuture<Throwable> thrown = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = open(protocol, PhaseListeners.collector(this.collector::add))) {
            final Connection connection = connect(protocol, server, (phase, established) ->
                    phase.equals(StationProtocol.LOGIN) ? (LoginAnswerListener) answer -> {
                        established.enterPhase(StationProtocol.REPORTING);
                        try {
                            established.enterPhase(StationProtocol.LOGIN);
                        } catch (final IllegalArgumentException refused) {
                            thrown.complete(refused);
                        }
                    } : new StationReports(this.station::add));
            connection.send(LOGIN);
            final Throwable refused = thrown.get(5, TimeUnit.SECONDS);
            assertThat(refused.getMessage() + "\n").isEqualTo(resource("move-refused.txt"));
            connection.close();
        }
    }

    @Test
    void closeEndsTheConnectionOfAnEarlyStation() throws Exception {
        final EarlyResult result = sendEarly(UnexpectedPacketPolicy.close());
        assertThat(result).isEqualTo(new EarlyResult(true, false));
        assertThat(this.collector).isEmpty();
    }

    @Test
    void dropKeepsTheConnectionAndLosesTheReading() throws Exception {
        final EarlyResult result = sendEarly(UnexpectedPacketPolicy.drop());
        assertThat(result).isEqualTo(new EarlyResult(false, true));
        assertThat(this.collector).containsExactly("north-pier is logged in");
    }

    @Test
    void aCallbackCountsAndTheReadingIsLostAsWell() throws Exception {
        final LoginPolicies.EarlyPackets early = new LoginPolicies.EarlyPackets();
        final EarlyResult result = sendEarly(UnexpectedPacketPolicy.custom(early));
        assertThat(result).isEqualTo(new EarlyResult(false, true));
        assertThat(this.collector).containsExactly("north-pier is logged in");
        assertThat(early.report() + "\n").isEqualTo(resource("early-packets.txt"));
    }

    /** Sends a reading before the login and tells how it ended. */
    private EarlyResult sendEarly(final UnexpectedPacketPolicy policy) throws Exception {
        final CompletableFuture<EarlyResult> result = new CompletableFuture<>();
        try (Connex.Server server = open(LoginPolicies.create(policy),
                PhaseListeners.collector(this.collector::add))) {
            final Connection connection = connect(EarlyStation.create(), server, (phase, established) ->
                    (LoginAnswerListener) answer -> result.complete(new EarlyResult(false, true)));
            connection.onClose(ended -> result.complete(new EarlyResult(true, false)));
            connection.send(new Reading(1, -125));
            connection.send(LOGIN);
            final EarlyResult ended = result.get(5, TimeUnit.SECONDS);
            connection.close();
            return ended;
        }
    }

    private static Connex.Server open(final Protocol protocol, final ListenerFactory listeners)
            throws IOException {
        return Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH, listeners);
    }

    private static Connection connect(final Protocol protocol, final Connex.Server server,
                                      final ListenerFactory listeners) throws IOException {
        return Connex.client(protocol, server.localAddress(), StationProtocol.MAX_FRAME_LENGTH, listeners);
    }

    private static String lines(final BlockingQueue<String> log, final int count) throws InterruptedException {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append(log.poll(5, TimeUnit.SECONDS)).append('\n');
        }
        return text.toString();
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = PhasesTest.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private record EarlyResult(boolean closed, boolean accepted) {
    }
}
