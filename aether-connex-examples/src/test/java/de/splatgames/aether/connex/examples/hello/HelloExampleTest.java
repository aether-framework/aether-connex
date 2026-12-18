package de.splatgames.aether.connex.examples.hello;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HelloExampleTest {

    @Test
    @Timeout(5)
    void aNameLongerThanTheLimitIsRefusedByThePeerRatherThanTimingOut() {
        final String tooLong = "a".repeat(HelloProtocol.LARGEST_NAME + 1);

        assertThatThrownBy(() -> HelloExample.greetOverALoopbackSocket(tooLong))
                .as("a name one byte past the read's own limit is refused by the peer that decodes "
                        + "it, and that refusal closes the connection promptly instead of running out "
                        + "the ten-second answer timeout - the @Timeout above is what proves \"promptly\"")
                .isInstanceOf(IOException.class)
                .hasMessageContaining("closed");
    }

    @Test
    void theExampleSaysHelloAndIsAnsweredOverARealSocketOnAnEphemeralPort() throws Exception {
        assertThat(HelloExample.greetOverALoopbackSocket("ada"))
                .as("a server and a client built by the example from one protocol exchanged a "
                        + "packet each over a socket the operating system chose the port for")
                .isEqualTo("Hello, ada!");
    }

    @Test
    void theExampleHoldsNoStaticStateThatPreventsASecondRun() throws Exception {
        HelloExample.greetOverALoopbackSocket("ada");

        assertThat(HelloExample.greetOverALoopbackSocket("grace"))
                .as("a second run, over a fresh pair of sockets bound after the first pair was closed, "
                        + "says hello as the first one did - which it could not if the first run had "
                        + "left static state of its own behind")
                .isEqualTo("Hello, grace!");
    }

    @Test
    void aHelloWithoutANameIsRefusedByThePacketRatherThanBeingSent() {
        assertThatThrownBy(() -> new AcceptorBoundHelloPacket(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("name");
    }

    @Test
    void theProtocolRunsUnchangedThroughConnexServerAndConnexClientDirectly() throws Exception {
        final CompletableFuture<InitiatorBoundGreetingPacket> answer = new CompletableFuture<>();
        try (Connex.Server server = Connex.server(HelloProtocol.protocol(),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), HelloProtocol.MAX_FRAME_LENGTH,
                HelloProtocol.acceptorListeners())) {

            assertThat(server.localAddress().getPort())
                    .as("the ephemeral port Connex.server bound is reported back rather than left at "
                            + "zero, which is what a caller reads to reach it")
                    .isNotZero();

            final Connection connection = Connex.client(HelloProtocol.protocol(), server.localAddress(),
                    HelloProtocol.MAX_FRAME_LENGTH, HelloProtocol.initiatorListeners(answer::complete));
            try {
                connection.send(new AcceptorBoundHelloPacket("lovelace"));
                assertThat(answer.get(10, TimeUnit.SECONDS).text())
                        .as("the example's own protocol and listener factories, driven through the "
                                + "front door directly rather than through greetOverALoopbackSocket, "
                                + "still exchange one hello for one greeting")
                        .isEqualTo("Hello, lovelace!");
            } finally {
                connection.close();
            }
        }
    }

    @Test
    void mainCompletesAndPrintsTheDefaultGreetingWhenGivenNoArguments() throws Exception {
        assertThat(printedByMain(new String[0]))
                .as("main says hello as \"world\" when it is given no argument, which is the only "
                        + "path that ever reads DEFAULT_NAME")
                .isEqualTo("Hello, world!");
    }

    @Test
    void mainCompletesAndPrintsTheGivenNamesGreetingWhenGivenOne() throws Exception {
        assertThat(printedByMain(new String[] {"grace"}))
                .as("main says hello with the name it was given")
                .isEqualTo("Hello, grace!");
    }

    /**
     * Runs {@link HelloExample#main(String[])} with the given arguments and returns what it printed,
     * with the trailing line separator stripped.
     */
    private static String printedByMain(final String[] args) throws Exception {
        final PrintStream originalOut = System.out;
        final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            HelloExample.main(args);
        } finally {
            System.setOut(originalOut);
        }
        return captured.toString(StandardCharsets.UTF_8).strip();
    }
}
