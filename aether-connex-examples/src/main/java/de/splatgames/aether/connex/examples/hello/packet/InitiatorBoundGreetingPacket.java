package de.splatgames.aether.connex.examples.hello.packet;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * The packet the accepting end answers with: the greeting it made of the name it was told.
 *
 * {@snippet lang=java :
 * connection.send(new InitiatorBoundGreetingPacket("Hello, ada!"));   // the answer, TO_INITIATOR
 * }
 *
 * @param text the greeting as it is read out
 * @author Erik Pförtner
 * @since 0.1.0
 */
public record InitiatorBoundGreetingPacket(@NotNull String text) implements Packet<InitiatorBoundGreetingListener> {

    /**
     * Creates a greeting carrying the given text.
     *
     * @param text the greeting as it is read out
     * @throws NullPointerException if the text is {@code null}
     */
    public InitiatorBoundGreetingPacket {
        Objects.requireNonNull(text, "text");
    }

    @Override
    public void write(final @NotNull PacketBuffer buffer) {
        buffer.writeString(this.text);
    }

    @Override
    public void handle(final @NotNull InitiatorBoundGreetingListener listener) {
        listener.onGreeting(this);
    }
}
