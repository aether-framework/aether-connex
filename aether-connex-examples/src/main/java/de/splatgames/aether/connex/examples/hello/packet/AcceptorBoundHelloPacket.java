package de.splatgames.aether.connex.examples.hello.packet;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.examples.hello.HelloProtocol;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * The packet the initiating end sends: a name, and nothing else.
 *
 * <p>A name whose UTF-8 form is longer than sixty-four bytes is refused by the peer that reads
 * it, because that bound belongs to the read rather than to the write. The write is bounded too,
 * though, by {@link HelloProtocol#MAX_FRAME_LENGTH} rather than by the read's own limit: a name so
 * long that the frame carrying it would exceed that maximum is refused here, before anything leaves
 * this end, and the peer never sees a byte of it. Only a name between the two bounds - longer than
 * the read allows and short enough for the frame to carry - is written in full and refused by the
 * peer. This example says hello with short names and leaves both checks where the framework puts
 * them.
 *
 * {@snippet lang=java :
 * // Travels TO_ACCEPTOR, and arrives at an AcceptorBoundHelloListener on the accepting end.
 * connection.send(new AcceptorBoundHelloPacket("ada"));
 * }
 *
 * @param name the name saying hello
 * @author Erik Pförtner
 * @since 0.1.0
 */
public record AcceptorBoundHelloPacket(@NotNull String name) implements Packet<AcceptorBoundHelloListener> {

    /**
     * Creates a hello carrying the given name.
     *
     * @param name the name saying hello
     * @throws NullPointerException if the name is {@code null}
     */
    public AcceptorBoundHelloPacket {
        Objects.requireNonNull(name, "name");
    }

    @Override
    public void write(final @NotNull PacketBuffer buffer) {
        buffer.writeString(this.name);
    }

    @Override
    public void handle(final @NotNull AcceptorBoundHelloListener listener) {
        listener.onHello(this);
    }
}
