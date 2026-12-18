package de.splatgames.aether.connex.examples.hello;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A hello answered with a greeting: the smallest protocol that is still a whole one, run end to
 * end.
 *
 * <p>{@link HelloProtocol} is the definition and the pieces that speak it; this class is only the
 * runner. {@link #greetOverALoopbackSocket(String)} is the whole conversation over a real socket,
 * and it is what {@link #main(String[])} runs. Nothing in it is specific to a socket except the two
 * calls that open one: the protocol and the two listener factories are the same objects whether the
 * connection they are installed into is a socket, a local channel or an embedded one.
 *
 * <p>The whole conversation, with {@code name} the name to say hello with. It ends on the greeting,
 * on the connection closing without one - which is how a peer that refuses the hello answers - or on
 * the wait running out, and never on none of the three:
 *
 * {@snippet lang=java :
 * Protocol protocol = HelloProtocol.protocol();
 * InetSocketAddress local = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
 * BlockingQueue<InitiatorBoundGreetingPacket> answer = new ArrayBlockingQueue<>(1);
 * InitiatorBoundGreetingPacket closed = new InitiatorBoundGreetingPacket("");
 *
 * try (Connex.Server server = Connex.server(protocol, local, HelloProtocol.MAX_FRAME_LENGTH,
 *         HelloProtocol.acceptorListeners())) {
 *     Connection connection = Connex.client(protocol, server.localAddress(), HelloProtocol.MAX_FRAME_LENGTH,
 *             HelloProtocol.initiatorListeners(answer::offer));
 *     connection.onClose(ended -> answer.offer(closed));
 *     try {
 *         connection.send(new AcceptorBoundHelloPacket(name));
 *         InitiatorBoundGreetingPacket greeting = answer.poll(10, TimeUnit.SECONDS);
 *         if (greeting == null) {
 *             throw new TimeoutException("No greeting arrived within ten seconds.");
 *         }
 *         if (greeting == closed) {
 *             throw new IOException("The connection closed before a greeting arrived.");
 *         }
 *         System.out.println(greeting.text());   // Hello, ada! for a name of "ada"
 *     } finally {
 *         connection.close();
 *     }
 * }
 * }
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method here is static and holds nothing between calls.
 * {@link #greetOverALoopbackSocket(String)} blocks the thread that calls it until the greeting
 * arrives or the wait runs out, so it is called from a thread that can afford to wait and never from
 * a listener.
 *
 * @author Erik Pförtner
 * @see HelloProtocol
 * @since 0.1.0
 */
public final class HelloExample {

    /**
     * How long {@link #greetOverALoopbackSocket(String)} waits for the answer before giving up.
     */
    private static final int ANSWER_TIMEOUT_SECONDS = 10;

    /**
     * The name {@link #main(String[])} says hello with when it is given no argument.
     */
    private static final String DEFAULT_NAME = "world";

    /**
     * Put into the answer queue when the connection closes without a greeting, so that one wait ends
     * on either outcome. Compared by identity and never sent, read or shown to anyone.
     */
    private static final InitiatorBoundGreetingPacket CONNECTION_CLOSED = new InitiatorBoundGreetingPacket("");

    /**
     * Prevents instantiation.
     *
     * <p>The class is a runnable entry point; an instance would hold nothing.
     */
    private HelloExample() {
    }

    /**
     * Says hello over a real socket on the loopback interface and answers with the greeting that
     * came back.
     *
     * <p>Opens a server on an ephemeral port, connects a client to the port it actually bound,
     * sends one hello and waits for the greeting. Both ends are closed, or closing, by the time this
     * returns, however it returns - see {@link Connex.Server#close()} and {@link Connection#close()}
     * for what "closing" promises on its own.
     *
     * <p>The wait ends as soon as either the greeting arrives or the connection closes without one -
     * a peer that refused the hello closes the connection promptly, and that closing is what ends
     * this call rather than the ten-second bound below, which exists only for a peer that never
     * answers and never closes either.
     *
     * @param name the name to say hello with
     * @return the text of the greeting the accepting end answered with
     * @throws NullPointerException if the name is {@code null}
     * @throws IOException          if the socket could not be bound or connected, or if the
     *                              connection closed before a greeting arrived
     * @throws InterruptedException if the calling thread was interrupted while waiting for the
     *                              answer
     * @throws TimeoutException     if no greeting arrived within ten seconds and the connection
     *                              never closed either, which on a loopback connection means one end
     *                              never spoke rather than that the network was slow
     */
    public static @NotNull String greetOverALoopbackSocket(final @NotNull String name)
            throws IOException, InterruptedException, TimeoutException {
        Objects.requireNonNull(name, "name");

        final Protocol protocol = HelloProtocol.protocol();
        final InetSocketAddress local = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        final BlockingQueue<InitiatorBoundGreetingPacket> answer = new ArrayBlockingQueue<>(1);

        try (Connex.Server server = Connex.server(protocol, local, HelloProtocol.MAX_FRAME_LENGTH,
                HelloProtocol.acceptorListeners())) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    HelloProtocol.MAX_FRAME_LENGTH, HelloProtocol.initiatorListeners(answer::offer));
            // A peer that refuses the hello closes the connection instead of answering. Offering the
            // sentinel here is what ends the wait on that, rather than leaving it to the timeout.
            connection.onClose(closed -> answer.offer(CONNECTION_CLOSED));
            try {
                connection.send(new AcceptorBoundHelloPacket(name));
                final InitiatorBoundGreetingPacket greeting = answer.poll(ANSWER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (greeting == null) {
                    throw new TimeoutException("No greeting arrived within " + ANSWER_TIMEOUT_SECONDS
                            + " seconds of the hello, and the connection never closed either.");
                }
                if (greeting == CONNECTION_CLOSED) {
                    throw new IOException("The connection closed before a greeting arrived.");
                }
                return greeting.text();
            } finally {
                connection.close();
            }
        }
    }

    /**
     * Runs the example and prints the greeting it received.
     *
     * @param args the name to say hello with, or nothing to say hello as {@code world}
     * @throws IOException          if the socket could not be bound or connected
     * @throws InterruptedException if this thread was interrupted while waiting for the answer
     * @throws TimeoutException     if no greeting arrived within ten seconds
     */
    public static void main(final String @NotNull [] args)
            throws IOException, InterruptedException, TimeoutException {
        final String name = args.length > 0 ? args[0] : DEFAULT_NAME;
        System.out.println(greetOverALoopbackSocket(name));
    }
}
