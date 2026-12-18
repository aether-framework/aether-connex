package de.splatgames.aether.connex.examples.hello.listener;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.hello.HelloProtocol;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloListener;
import org.jetbrains.annotations.NotNull;

/**
 * The accepting end: it answers a hello with a greeting and reads nothing else.
 *
 * <p>Public because {@link HelloProtocol#acceptorListeners()} constructs it from a different
 * package - the definition and its listener implementations no longer share one package - so a
 * reader who wants to see how the accepting end actually answers finds a named, documented type
 * rather than something built and hidden inline.
 *
 * {@snippet lang=java :
 * ListenerFactory acceptor = (phase, connection) -> new AnsweringHelloListener(connection);
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class AnsweringHelloListener implements AcceptorBoundHelloListener {

    /**
     * The connection this listener was built for, which is where its answer goes.
     */
    private final Connection connection;

    /**
     * Holds the connection the greeting is sent back over.
     *
     * @param connection the connection this listener belongs to
     */
    public AnsweringHelloListener(final @NotNull Connection connection) {
        this.connection = connection;
    }

    @Override
    public void onHello(final @NotNull AcceptorBoundHelloPacket packet) {
        this.connection.send(new InitiatorBoundGreetingPacket("Hello, " + packet.name() + "!"));
    }
}
