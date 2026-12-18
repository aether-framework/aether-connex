package de.splatgames.aether.connex.examples.hello.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.examples.hello.HelloProtocol;
import de.splatgames.aether.connex.examples.hello.packet.InitiatorBoundGreetingPacket;
import org.jetbrains.annotations.NotNull;

/**
 * Reads a greeting off a frame and writes one onto it.
 *
 * <p>Public because {@link HelloProtocol} constructs it from a different package, so it is a named,
 * documented type rather than something built and hidden inline.
 *
 * <p>This is the half of the example written out by hand. The hello traveling the other way is
 * built by {@link AcceptorBoundHelloCodec} from
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder)} instead, one line rather than two overrides; what
 * a reader gets here in exchange is a place to put
 * an encoding that is not the packet's own write. This one is the packet's own write, so today the
 * two forms differ only in ceremony - see this package's documentation.
 *
 * {@snippet lang=java :
 * PacketRegistry registry = new PacketRegistry();
 * registry.register(login, PacketDirection.TO_INITIATOR, 0x00, InitiatorBoundGreetingPacket.class,
 *         InitiatorBoundGreetingListener.class, InitiatorBoundGreetingCodec.CODEC);
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public record InitiatorBoundGreetingCodec() implements Codec<InitiatorBoundGreetingPacket> {

    /**
     * The one instance this example registers, shared the way {@link HelloProtocol#protocol()}
     * shares {@link AcceptorBoundHelloCodec#HELLO_CODEC}: a codec is required to be immutable and
     * safe to share, and this one holds no state at all, so building one per call would buy nothing
     * a shared constant does not already give.
     */
    public static final Codec<InitiatorBoundGreetingPacket> CODEC = new InitiatorBoundGreetingCodec();

    /**
     * Writes the packet's own fields, which is what a codec whose packet has nothing else to say
     * about its encoding does.
     *
     * @param buffer the buffer to write into
     * @param value  the greeting to write
     */
    @Override
    public void encode(final @NotNull PacketBuffer buffer, final @NotNull InitiatorBoundGreetingPacket value) {
        value.write(buffer);
    }

    /**
     * Reads a greeting back, bounded at {@link HelloProtocol#LARGEST_GREETING} bytes because the
     * length that drives the read arrives off the wire.
     *
     * @param buffer the buffer to read from
     * @return the greeting those bytes encode
     */
    @Override
    public @NotNull InitiatorBoundGreetingPacket decode(final @NotNull PacketBuffer buffer) {
        return new InitiatorBoundGreetingPacket(buffer.readString(HelloProtocol.LARGEST_GREETING));
    }
}
