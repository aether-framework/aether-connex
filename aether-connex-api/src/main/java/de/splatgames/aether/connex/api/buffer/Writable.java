package de.splatgames.aether.connex.api.buffer;

import org.jetbrains.annotations.NotNull;

/**
 * A value that knows how to write itself into a {@link PacketBuffer}.
 *
 * <p>This is one capability and nothing else: given a buffer, put this value's fields on it. It says
 * nothing about how the value is read back, which id it travels under, or which listener it reaches -
 * a value that can write itself is a value that can write itself, and everything else about it is
 * decided somewhere else.
 *
 * <h2>Why the capability has a name of its own</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.packet.Packet} extends this, so every packet is a
 * {@code Writable} and no packet gains a method it did not already have. What that buys is the
 * factory:
 * {@link de.splatgames.aether.connex.api.codec.Codec#decoding(java.lang.Class,
 * de.splatgames.aether.connex.api.codec.Decoder) Codec.decoding} builds a codec out of a read half
 * alone, with the write half taken from the value itself, and it can only do that if it is allowed
 * to name the type that declares the write. It is
 * not allowed to name a packet - a codec does not know which packet it ended up in, and a packet does
 * not know how it is decoded - so the capability is declared here, in the one place both of them
 * already rest on, and the factory is bound to it instead.
 *
 * <p>The consequence is worth having on its own: nothing about that factory is packet-shaped. A
 * value that is not a packet and never travels a wire may implement this interface and get a codec
 * from its read half exactly the same way.
 *
 * <h2>The buffer is the only sink</h2>
 *
 * <p>{@link #write(PacketBuffer)} accepts a {@link PacketBuffer} and this interface offers no other
 * destination: no {@code ByteBuf}, no {@code byte[]}, no stream. That is what makes the buffer's
 * limits unavoidable rather than merely available, because a length-prefixed field written through
 * the buffer is refused at the write when it is longer than its prefix can name.
 *
 * <h2>Thread safety</h2>
 *
 * <p>This interface promises nothing on behalf of an implementation. Where the value is a packet the
 * write runs on the encoding path, which is the connection's event loop, so such an implementation
 * must not block; one that is immutable needs no further thought.
 *
 * {@snippet lang=java :
 * record Greeting(String text) implements Writable {
 *
 *     @Override
 *     public void write(PacketBuffer buffer) {
 *         buffer.writeString(text());
 *     }
 * }
 * }
 *
 * @author Erik Pförtner
 * @see PacketBuffer
 * @since 0.1.0
 */
public interface Writable {

    /**
     * Writes this value's fields into the given buffer, in the order the read side takes them back
     * out.
     *
     * <p>The buffer is advanced by exactly the bytes this value needs. What reads those bytes back is
     * not decided here: a value is paired with its read half where it is registered, and nothing ties
     * this method to any particular one.
     *
     * <p>A write that fails partway does not roll back what it already wrote. There is no undo, so a
     * caller that wants to recover from a failed write has to discard the buffer rather than reuse
     * it.
     *
     * @param buffer the buffer this value's fields are written into
     * @throws NullPointerException     if the buffer is {@code null}
     * @throws IllegalArgumentException if a field is longer than the length prefix carrying it can
     *                                  name, which is a mistake in this code rather than anything a
     *                                  peer did
     */
    void write(final @NotNull PacketBuffer buffer);
}
