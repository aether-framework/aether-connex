package de.splatgames.aether.connex.examples.hello.packet;

import de.splatgames.aether.connex.api.packet.PacketListener;
import org.jetbrains.annotations.NotNull;

/**
 * What a hello is dispatched to, implemented by the end that accepted the connection.
 *
 * {@snippet lang=java :
 * // The accepting end answers on the connection it was built for.
 * ListenerFactory acceptor = (phase, connection) ->
 *         (AcceptorBoundHelloListener) hello -> connection.send(
 *                 new InitiatorBoundGreetingPacket("Hello, " + hello.name() + "!"));
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public interface AcceptorBoundHelloListener extends PacketListener {

    /**
     * Answers a hello.
     *
     * @param packet the hello that arrived
     */
    void onHello(@NotNull AcceptorBoundHelloPacket packet);
}
