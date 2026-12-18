package de.splatgames.aether.connex.api.codec;

import org.jetbrains.annotations.NotNull;

/**
 * A codec that can name the exact type its {@link Codec#decode} returns, without anyone having to
 * ask its class file for the answer.
 *
 * <p>A hand-written {@code implements Codec<SomePacket>} already answers this question in its class
 * file: the type argument is compiled in, and a registration reads it back reflectively to refuse a
 * codec that decodes a type the packet it was registered against is not. A codec built by a factory
 * such as {@link Codec#decoding(Class, Decoder)} has no such class file of its own to read - every
 * value the factory builds shares one compiled class, generic over whichever type each call bound it
 * to, and a class file cannot record a binding that differs per instance. This interface is how such
 * a codec answers the same question anyway: by being asked directly, at the one instance that knows.
 *
 * <p>Nothing requires a hand-written codec to implement this. The check that reads it falls back to
 * reading the class file exactly as it did before this interface existed, so an ordinary
 * {@code implements Codec<T>} keeps working unchanged; this is only for a codec whose class file
 * cannot say what a specific instance decodes.
 *
 * {@snippet lang=java :
 * record Greeting(String text) implements Writable {
 *
 *     @Override
 *     public void write(PacketBuffer buffer) {
 *         buffer.writeString(text());
 *     }
 * }
 *
 * Codec<Greeting> codec = Codec.decoding(Greeting.class, buffer -> new Greeting(buffer.readString(128)));
 * assert codec instanceof Bound<?> bound && bound.decodedType() == Greeting.class;
 * }
 *
 * @param <T> the type this codec decodes
 * @author Erik Pförtner
 * @see Codec#decoding(Class, Decoder)
 * @since 0.1.0
 */
public interface Bound<T> {

    /**
     * Returns the exact class this codec's {@link Codec#decode} returns.
     *
     * @return the class this codec decodes
     */
    @NotNull Class<T> decodedType();
}
