package de.splatgames.aether.connex.examples.hello;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

interface HelloConversation {

    void connect(@NotNull Protocol protocol,
                 @NotNull ListenerFactory acceptorListeners,
                 @NotNull ListenerFactory initiatorListeners,
                 int maxFrameLength);

    @NotNull Connection initiatorSide();

    void awaitUntil(@NotNull BooleanSupplier condition);

    @Test
    default void theExamplesOwnHelloIsAnsweredWithItsOwnGreeting() {
        final List<String> heard = new CopyOnWriteArrayList<>();
        connect(HelloProtocol.protocol(),
                HelloProtocol.acceptorListeners(),
                HelloProtocol.initiatorListeners(greeting -> heard.add(greeting.text())),
                HelloProtocol.MAX_FRAME_LENGTH);

        initiatorSide().send(new AcceptorBoundHelloPacket("ada"));

        awaitUntil(() -> !heard.isEmpty());
        assertThat(heard).containsExactly("Hello, ada!");
    }
}
