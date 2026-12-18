package de.splatgames.aether.connex.api.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import org.jetbrains.annotations.NotNull;

/**
 * Reads one value out of a buffer, as the half of a codec that a value cannot supply itself.
 *
 * <p>A value that knows its own encoding declares
 * {@link de.splatgames.aether.connex.api.buffer.Writable#write(PacketBuffer) write} and that is the
 * whole of what a codec's {@link Codec#encode encode} has to do. Nothing on the value can be the
 * other half: reading builds an instance that does not exist yet, and Java has no way for an
 * interface to require a constructor or a static factory of its implementors. So the read half is
 * supplied from outside, it is what this interface carries, and
 * {@link Codec#decoding(Class, Decoder)} is what pairs the two into an ordinary {@link Codec}.
 *
 * <h2>The contract is {@code Codec.decode}'s contract</h2>
 *
 * <p>An implementation consumes exactly the bytes its value occupies and either returns a value or
 * fails: there is no "not enough yet", because a decoder is handed a frame that has already arrived
 * in full. Malformed input fails with
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} - the peer
 * misbehaved, which is a normal operating condition rather than a defect - and an implementation
 * built on {@link PacketBuffer} gets that for nothing, because every read the buffer offers raises
 * it already.
 *
 * <h2>Every limit is bound when the decoder is written</h2>
 *
 * <p>{@link #decode(PacketBuffer)} takes no maximum and is not to be given one. A length arriving off
 * the wire is what drives an allocation, so the bound belongs to the read that consumes it -
 * {@link PacketBuffer#readString(int)} and every other length-bearing read require one - and a
 * decoder written against a constant is a decoder no call site can talk out of its budget.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An implementation is expected to be immutable and safe to share, because the codec built from it
 * is: one instance is registered once and read by every connection on every event loop without
 * coordination. A decoder that keeps state in a captured variable is a data race with as many
 * participants as the server has connections.
 *
 * {@snippet lang=java :
 * import de.splatgames.aether.connex.api.buffer.Writable;
 *
 * record Greeting(String text) implements Writable {
 *
 *     @Override
 *     public void write(PacketBuffer buffer) {
 *         buffer.writeString(text());
 *     }
 * }
 *
 * // The bound is written down once, here, rather than passed in by whoever calls the decode.
 * static final Decoder<Greeting> READS_A_GREETING = buffer -> new Greeting(buffer.readString(128));
 * }
 *
 * @param <T> the type of value this decoder reads
 * @author Erik Pförtner
 * @see Codec#decoding(Class, Decoder)
 * @since 0.1.0
 */
@FunctionalInterface
public interface Decoder<T> {

    /**
     * Reads one value out of the buffer, consuming exactly the bytes that value occupies.
     *
     * @param buffer the buffer to read from
     * @return the value that was read, never {@code null}
     * @throws NullPointerException       if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the bytes do
     *                                    not encode a value this decoder accepts, carrying the
     *                                    {@code AC####} code that says which rule they broke
     */
    @NotNull
    T decode(final @NotNull PacketBuffer buffer);
}
