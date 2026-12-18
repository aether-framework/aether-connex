package de.splatgames.aether.connex.examples.hello.listener;

import de.splatgames.aether.connex.examples.hello.HelloProtocol;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingListener;
import org.jetbrains.annotations.NotNull;

import java.util.function.Consumer;

/**
 * The initiating end: it hands each greeting on and answers nothing.
 *
 * <p>Public for the same reason as {@link AnsweringHelloListener}: {@link HelloProtocol#initiatorListeners(Consumer)}
 * constructs it from a different package, so it is a named, documented type rather than something
 * built and hidden inline.
 *
 * {@snippet lang=java :
 * ListenerFactory initiator = (phase, connection) -> new ForwardingGreetingListener(onGreeting);
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class ForwardingGreetingListener implements InitiatorBoundGreetingListener {

    /**
     * What each greeting is handed to, on the connection's own event loop.
     */
    private final Consumer<InitiatorBoundGreetingPacket> onGreeting;

    /**
     * Holds what the greetings are handed to.
     *
     * @param onGreeting what each greeting is handed to
     */
    public ForwardingGreetingListener(final @NotNull Consumer<InitiatorBoundGreetingPacket> onGreeting) {
        this.onGreeting = onGreeting;
    }

    @Override
    public void onGreeting(final @NotNull InitiatorBoundGreetingPacket packet) {
        this.onGreeting.accept(packet);
    }
}
