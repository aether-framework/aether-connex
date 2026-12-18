package de.splatgames.aether.connex.examples.hello;

import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.hello.codec.AcceptorBoundHelloCodec;
import de.splatgames.aether.connex.examples.hello.codec.InitiatorBoundGreetingCodec;
import de.splatgames.aether.connex.examples.hello.listener.ForwardingGreetingListener;
import de.splatgames.aether.connex.examples.hello.listener.AnsweringHelloListener;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingListener;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloListener;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * The definition both ends of the hello example speak: one phase, one packet in each direction.
 *
 * <p>{@link #protocol()} is the definition, and both ends are built from the same one. It declares
 * the single phase {@code login}, says a connection starts there, and files each packet under an id
 * in one direction: the hello travels {@link PacketDirection#TO_ACCEPTOR} and the greeting travels
 * {@link PacketDirection#TO_INITIATOR}. Which half of it an end reads is decided by how that end
 * came to exist rather than by anything written here, which is why one definition serves both.
 *
 * <p>{@link #acceptorListeners()} and {@link #initiatorListeners(Consumer)} build the listener each
 * end dispatches into. Each end only ever implements the interfaces its own reading direction
 * declares - the accepting end is a {@link AcceptorBoundHelloListener} and nothing more, the initiating end a
 * {@link InitiatorBoundGreetingListener} and nothing more - so neither carries a method for a packet it can never
 * be sent.
 *
 * <p>{@link #MAX_FRAME_LENGTH} is the largest frame either end accepts, and it is a required
 * argument rather than a default because a length arriving off a socket is what drives an
 * allocation. Both ends are normally built with the same number.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method here is static and holds nothing between calls. A listener built by either factory
 * runs on its connection's event loop, one packet at a time, and so does the {@link Consumer} handed
 * to {@link #initiatorListeners(Consumer)} - which is why that consumer must not block.
 *
 * {@snippet lang=java :
 * Protocol protocol = HelloProtocol.protocol();
 * ListenerFactory acceptor = HelloProtocol.acceptorListeners();
 * ListenerFactory initiator = HelloProtocol.initiatorListeners(greeting -> System.out.println(greeting.text()));
 *
 * try (Connex.Server server = Connex.server(protocol, local, HelloProtocol.MAX_FRAME_LENGTH, acceptor)) {
 *     Connection connection = Connex.client(protocol, server.localAddress(),
 *             HelloProtocol.MAX_FRAME_LENGTH, initiator);
 *     connection.send(new AcceptorBoundHelloPacket("ada"));
 * }
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.Connex
 * @see HelloExample
 * @since 0.1.0
 */
public final class HelloProtocol {

    /**
     * The largest frame either end of this example accepts or sends, in bytes.
     *
     * <p>A kilobyte is far more than a name and a greeting need, and it is written down rather than
     * defaulted because there is no default: every call that installs this protocol is handed a
     * limit, and a peer that frames anything larger has its connection closed rather than its bytes
     * buffered.
     */
    public static final int MAX_FRAME_LENGTH = 1024;

    /**
     * The largest name this protocol reads off a frame, in bytes, which is the bound
     * {@link AcceptorBoundHelloCodec} is required to pass to its read.
     *
     * <p>Public rather than package-private so a public packet's javadoc - {@link AcceptorBoundHelloPacket}'s - can
     * link to it: a link from a public type into a package-private one is the kind of thing doclint
     * objects to.
     */
    public static final int LARGEST_NAME = 64;

    /**
     * The largest greeting this protocol reads off a frame, in bytes, which is the bound
     * {@link InitiatorBoundGreetingCodec} is required to pass to its read.
     *
     * <p>Public for the same reason as {@link #LARGEST_NAME}: a public packet's javadoc has to be
     * able to link it, not because a caller of this protocol is expected to read it.
     */
    public static final int LARGEST_GREETING = 128;

    /**
     * The one phase this protocol has, and the one a connection starts in.
     */
    private static final PhaseId LOGIN = PhaseId.of("login");

    /**
     * The id the hello carries within the login phase, traveling to the accepting end.
     */
    private static final int HELLO_ID = 0x00;

    /**
     * The id the greeting carries within the login phase, traveling to the initiating end.
     *
     * <p>The same number as the hello's on purpose: an id is unique within one phase and one
     * direction, and these two travel opposite ways.
     */
    private static final int GREETING_ID = 0x00;

    /**
     * Prevents instantiation.
     *
     * <p>The class is a protocol definition and nothing else; an instance would hold nothing.
     */
    private HelloProtocol() {
    }

    /**
     * Returns the definition both ends of this example speak.
     *
     * <p>A new frozen protocol each time, built from a fresh registry, so nothing a caller does with
     * one reaches another.
     *
     * @return the protocol declaring one phase and one packet in each direction
     */
    public static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        AcceptorBoundHelloPacket.class, AcceptorBoundHelloListener.class,
                        AcceptorBoundHelloCodec.HELLO_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        InitiatorBoundGreetingPacket.class, InitiatorBoundGreetingListener.class,
                        InitiatorBoundGreetingCodec.CODEC)
                .build();
    }

    /**
     * Returns what builds the listener for the end that accepted the connection.
     *
     * <p>The listener it builds answers every hello with a greeting on the connection it was handed,
     * which is the whole behavior of the accepting end.
     *
     * @return a factory answering with a listener that greets whoever says hello
     */
    public static @NotNull ListenerFactory acceptorListeners() {
        return (phase, connection) -> new AnsweringHelloListener(connection);
    }

    /**
     * Returns what builds the listener for the end that opened the connection.
     *
     * <p>The listener it builds hands every greeting it is dispatched to the given consumer and does
     * nothing else, so what an application does with a greeting stays outside the protocol.
     *
     * @param onGreeting what each greeting is handed to, called on the connection's event loop and
     *                   so required not to block
     * @return a factory answering with a listener that forwards greetings to that consumer
     * @throws NullPointerException if the consumer is {@code null}
     */
    public static @NotNull ListenerFactory initiatorListeners(
            final @NotNull Consumer<InitiatorBoundGreetingPacket> onGreeting) {
        Objects.requireNonNull(onGreeting, "onGreeting");
        return (phase, connection) -> new ForwardingGreetingListener(onGreeting);
    }
}
