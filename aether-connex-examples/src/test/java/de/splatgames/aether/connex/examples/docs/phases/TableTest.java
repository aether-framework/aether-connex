package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class TableTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    @Test
    void allMistakesAreReportedTogether() throws IOException {
        final ProtocolDefinitionException refused = catchThrowableOfType(
                ProtocolDefinitionException.class, BrokenProtocol::create);
        assertThat(refused.problems()).extracting(problem -> problem.code().id())
                .containsExactly("AC1015", "AC1001", "AC1019");
        assertThat(refused).hasMessageStartingWith("The protocol definition has 3 problems.");
        final StringBuilder lines = new StringBuilder();
        refused.problems().forEach(problem -> lines.append(problem.code().id()).append(": ")
                .append(problem.description()).append(System.lineSeparator()));
        assertThat(lines.toString()).isEqualToNormalizingNewlines(resource("table-mistakes.txt"));
    }

    // @start region="build-the-protocol-table-test"
    @Test
    void theProtocolBuilds() {
        Protocol protocol = StationProtocol.create();
        assertThat(protocol.initialPhase()).isEqualTo(StationProtocol.LOGIN);
        assertThat(protocol.registrations()).hasSize(4);
    }
    // @end

    private static String resource(final String name) throws IOException {
        try (InputStream in = TableTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theIdOfTheFirstByteDependsOnThePhase() throws Exception {
        final BlockingQueue<Object> received = new LinkedBlockingQueue<>();
        try (Connex.Server server = Connex.server(SameId.create(), ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                        ? (LoginListener) login -> {
                            received.add(login);
                            connection.enterPhase(StationProtocol.REPORTING);
                        }
                        : (ReadingListener) received::add);
             Socket socket = new Socket()) {
            socket.connect(server.localAddress(), 5_000);
            socket.getOutputStream().write(new byte[] {10, 0, 1, 'a', 6, 's', 'e', 'c', 'r', 'e', 't', 3, 0, 1, 2});
            assertThat(received.poll(5, TimeUnit.SECONDS)).isEqualTo(new Login("a", "secret"));
            assertThat(received.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, 1));
        }
    }

    @Test
    void readingsUnderWaySurviveAMoveThatTheCollectorStarts() throws Exception {
        final int readings = 200;
        final BlockingQueue<Reading> stored = new LinkedBlockingQueue<>();
        final BlockingQueue<ReadingStored> answers = new LinkedBlockingQueue<>();
        final CompletableFuture<String> end = new CompletableFuture<>();
        final Protocol protocol = ServiceProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new ServiceCollector(connection, stored::add,
                        () -> end.complete("in service")))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, established) -> new ServiceStation(established, answer -> {
                        answers.add(answer);
                        if (answer.number() == 1) {
                            // The order to stop is behind this answer: these readings cross it.
                            for (int number = 2; number <= readings; number++) {
                                established.send(new Reading(number, 200));
                            }
                        }
                    }));
            connection.onClose(ended -> end.complete("closed"));
            connection.send(new Reading(1, 200));
            for (int number = 1; number <= readings; number++) {
                assertThat(answers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(number));
            }
            assertThat(end.get(5, TimeUnit.SECONDS)).isEqualTo("in service");
            assertThat(stored).hasSize(readings);
            assertThat(connection.phase()).isEqualTo(ServiceProtocol.SERVICE);
            connection.close();
        }
    }
}
