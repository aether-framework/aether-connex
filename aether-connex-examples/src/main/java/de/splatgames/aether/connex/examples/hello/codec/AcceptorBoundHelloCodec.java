package de.splatgames.aether.connex.examples.hello.codec;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.examples.hello.HelloProtocol;
import de.splatgames.aether.connex.examples.hello.packet.AcceptorBoundHelloPacket;

/**
 * The codec for the hello, built from its read half alone.
 *
 * <p>{@link AcceptorBoundHelloPacket} already writes itself, so the codec's encode half would be
 * one line calling that and nothing else.
 * {@link Codec#decoding(Class, de.splatgames.aether.connex.api.codec.Decoder)} takes the write half
 * from the packet and asks only for the read, which is the half that carries a decision - here, that
 * a name is a string read under {@link HelloProtocol#LARGEST_NAME} bytes.
 *
 * <p>A constant rather than a record, unlike {@link InitiatorBoundGreetingCodec}: there is no
 * encode or decode to override here, only a value to name, and this package is where it is named -
 * {@code package-info.java} says why a codec sits here rather than beside the packet it reads, and
 * that reason does not stop applying just because this one was built by a factory instead of written
 * out by hand.
 *
 * {@snippet lang=java :
 * PacketRegistry registry = new PacketRegistry();
 * registry.register(login, PacketDirection.TO_ACCEPTOR, 0x00, AcceptorBoundHelloPacket.class,
 *         AcceptorBoundHelloListener.class, AcceptorBoundHelloCodec.HELLO_CODEC);
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
public final class AcceptorBoundHelloCodec {

    /**
     * The codec for the hello.
     *
     * <p>Public because what comes back is an ordinary codec like any other: it is named here, kept
     * in this constant, registered by {@link HelloProtocol}, and handed to the property checks in
     * this example's own tests, none of which can tell it apart from one written out by hand.
     */
    public static final Codec<AcceptorBoundHelloPacket> HELLO_CODEC = Codec.decoding(
            AcceptorBoundHelloPacket.class,
            buffer -> new AcceptorBoundHelloPacket(buffer.readString(HelloProtocol.LARGEST_NAME)));

    /**
     * Prevents instantiation.
     *
     * <p>The class holds one constant and nothing else; an instance would hold nothing an instance
     * needs.
     */
    private AcceptorBoundHelloCodec() {
    }
}
