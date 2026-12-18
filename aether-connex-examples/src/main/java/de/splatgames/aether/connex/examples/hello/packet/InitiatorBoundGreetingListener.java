package de.splatgames.aether.connex.examples.hello.packet;

import de.splatgames.aether.connex.api.packet.PacketListener;
import org.jetbrains.annotations.NotNull;

/**
 * What a greeting is dispatched to, implemented by the end that opened the connection.
 *
 * {@snippet lang=java :
 * // The initiating end hands each greeting on and answers nothing.
 * ListenerFactory initiator = (phase, connection) ->
 *         (InitiatorBoundGreetingListener) greeting -> System.out.println(greeting.text());
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public interface InitiatorBoundGreetingListener extends PacketListener {

    /**
     * Receives a greeting.
     *
     * @param packet the greeting that arrived
     */
    void onGreeting(@NotNull InitiatorBoundGreetingPacket packet);
}
