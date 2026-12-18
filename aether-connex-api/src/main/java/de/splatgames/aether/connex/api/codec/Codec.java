package de.splatgames.aether.connex.api.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * A rule for writing one value into a packet buffer and reading that value back out again.
 *
 * <p>This is the smallest unit of composition the framework has. A codec for a packet is assembled
 * from codecs for its fields, and none of those fields knows which packet it ended up in, which is
 * why the interface is generic over a value rather than over a packet and why it has exactly two
 * methods to implement.
 *
 * <h2>There is no context parameter, and the door was left open on purpose</h2>
 *
 * <p>{@link #encode} and {@link #decode} see a buffer and nothing else: no protocol version, no
 * connection, no negotiated limit. Nothing in this framework asks a codec to consult any of those
 * while it works. Everything a codec needs beyond the bytes is bound when the codec is built, and
 * the one question that would need a version - what to do when two peers disagree about the shape
 * of a packet - is answered by the migration layer on a neutral tree, not by a codec reading a
 * version number mid-decode.
 *
 * <p>That is written down because a missing parameter reads as an oversight otherwise. A type
 * parameter every later signature inherits is expensive to remove and free to add, so it was not
 * added. If some codec one day does need information per decode, it gets an interface of its own at
 * that point and this one stays as it is. The common case is not made to pay for the rare one.
 *
 * <h2>A codec over a primitive boxes</h2>
 *
 * <p>A {@code Codec<Integer>} returns a boxed {@link java.lang.Integer} from every decode and
 * unboxes on every encode, because Java offers no way for one generic interface to span {@code int}
 * and {@link java.lang.String}. The cost is one allocation per field per packet outside the small
 * value cache, and it is named here rather than left to be discovered: anyone weighing
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarInt()} against a
 * {@code Codecs.VAR_INT.decode(buffer)} is choosing between no allocation and one.
 *
 * <p>The framework's own per-packet path reads the buffer directly for exactly that reason. A codec
 * is what a caller reaches for when composition is worth more than the allocation - a field inside
 * a record, a list, an optional - and that is a decision each caller makes rather than a default
 * imposed on all of them.
 *
 * <h2>A variable-length codec carries its maximum from the moment it is built</h2>
 *
 * <p>{@link #decode} takes no limit, and that is not a gap: a codec over a string, an array or any
 * other length-bearing value is handed its maximum by the factory that made it, and there is no way
 * to build one without a maximum. A limit passed at the call site would be a limit the one call site
 * that forgot could omit, and it would leave the budget of a composed codec unknowable until the
 * moment it ran. Binding it to the codec makes the total cost of a packet a property of its
 * definition.
 *
 * <h2>Failures stay in the family that caused them</h2>
 *
 * <p>A decode that meets malformed input fails with
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException}, which carries the {@code AC####}
 * code saying what was wrong; the peer misbehaved, and that is a normal operating condition rather
 * than a bug. An encode handed a value the wire format cannot carry fails with
 * {@link java.lang.IllegalArgumentException}, because that is the calling application's mistake.
 *
 * <p>An implementation built on {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} gets both
 * without writing either, and must not catch one to rethrow it as the other. A caller has to be able
 * to tell a misbehaving peer from a defect by the type alone, and a translation both loses the
 * original cause and moves the failure into the wrong family.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An implementation is expected to be immutable and safe to share. One instance is registered
 * once and read by every connection on every event loop without coordination, so a codec that keeps
 * decode state in a field is a data race with as many participants as the server has connections.
 * Everything that varies between two decodes belongs to the buffer or to the value, never to the
 * codec.
 *
 * <h2>Performance</h2>
 *
 * <p>An implementation runs on the event loop and must not block, allocate beyond the value it is
 * building, or reach for anything that could. Most of the ready-made codecs in {@code Codecs}
 * allocate nothing but the box around a primitive and the array or string a length-bearing read
 * returns. {@code Codecs.string(int)} is the one that spends more:
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)} allocates a fresh
 * {@link java.nio.charset.CharsetDecoder} on every call, plus the intermediate {@link java.nio.CharBuffer}
 * and byte array a UTF-8 decode needs before the returned {@link String} exists - a small constant
 * multiple of the string's length, not one allocation. That cost is the buffer's own documentation to
 * read in full; it is named here because a reader budgeting a packet's cost from this interface alone
 * should not have to find it by profiling.
 *
 * {@snippet lang=java :
 * // Implementing a codec needs this module alone. The ready-made codecs the body below composes
 * // - Codecs and CodecCombinators - are published by aether-connex-codec, which is downstream of
 * // this module and therefore an artifact the calling application adds for itself.
 * import de.splatgames.aether.connex.codec.Codecs;
 *
 * record Greeting(String name, int repeat) { }
 *
 * final class GreetingCodec implements Codec<Greeting> {
 *
 *     // The maximum belongs to the codec, so it is bound once here rather than at every decode.
 *     private static final Codec<String> NAME = Codecs.string(32);
 *
 *     @Override
 *     public void encode(PacketBuffer buffer, Greeting value) {
 *         NAME.encode(buffer, value.name());
 *         Codecs.VAR_INT.encode(buffer, value.repeat());
 *     }
 *
 *     @Override
 *     public Greeting decode(PacketBuffer buffer) {
 *         return new Greeting(NAME.decode(buffer), Codecs.VAR_INT.decode(buffer));
 *     }
 * }
 * }
 *
 * @param <T> the type of value this codec writes and reads
 * @author Erik Pförtner
 * @since 0.1.0
 */
public interface Codec<T> {

    /**
     * Returns a codec that writes a value through the value's own {@link Writable#write(PacketBuffer)
     * write} and reads one back through the given decoder.
     *
     * <p>A value that declares its own write has already said everything its {@code encode} could
     * say, and writing that out a second time as a codec is three words a reader cannot derive
     * anything from. Only the read half carries a decision, so only the read half is asked for. What
     * comes back is an ordinary {@code Codec}: it can be named, kept in a constant, registered, and
     * handed to whatever tests a codec, exactly like one written out by hand.
     *
     * <p>The bound is {@link Writable} rather than a packet on purpose, and the gain is not only that
     * this package may not name a packet. Nothing about the pairing is packet-shaped: any value that
     * can write itself gets its codec from its read half the same way, whether or not it ever travels
     * a wire.
     *
     * <p><b>This does not make the two halves agree.</b> A decoder that reads fields in a different
     * order, or with a different limit, than the value's write put them in has no round trip, and
     * nothing here can see that - the write is the value's and the read is the caller's. A codec
     * built here is held to the same four properties as any other, and running them is how a
     * disagreement is found rather than discovered on a live connection.
     *
     * <p>The returned codec holds the type and the decoder and nothing else. It allocates nothing per
     * encode or per decode beyond what the value's own write and the decoder themselves allocate, and
     * it is immutable and safe to share for as long as the decoder is.
     *
     * <p>The type is asked for besides the decoder for a reason that has nothing to do with what the
     * returned codec does at runtime: every call to this factory compiles into the same class file,
     * generic over whichever type each call bound it to, so nothing in that class file can say what
     * one particular instance decodes the way a hand-written {@code implements Codec<T>} already
     * does. A registration's own {@code AC1008} check reads a hand-written codec's class file for
     * exactly that reason, and would otherwise read nothing back for a codec built here and silently
     * decline to check it at all. The returned codec answers instead, through
     * {@link Bound#decodedType()} - it is worth naming even though it repeats the {@code Class<P>}
     * argument the registration already has, because keeping the diagnostic live is worth a repeated
     * argument.
     *
     * <p>What the given decoder does beyond returning a value is this method's contract too. Anything
     * it throws that is neither a {@link RuntimeException} this method's own words describe nor a
     * checked exception - in particular a
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} - reaches the
     * caller of {@link #decode} exactly as thrown, because this factory does not catch to translate. A
     * decoder that returns {@code null} makes the returned codec's {@code decode} return {@code null}
     * as well, against {@link #decode}'s own {@code @NotNull} and "never {@code null}"; nothing here
     * guards against it on the hot path, because whatever calls {@code decode} already has to handle a
     * codec that breaks its contract, and the mistake is the decoder's rather than this factory's to
     * repeat as a redundant check.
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
     * // The write half is the record's own; the read half is the one line that says what the bytes
     * // mean, and the limit it reads under is written down here rather than passed in later.
     * static final Codec<Greeting> GREETING =
     *         Codec.decoding(Greeting.class, buffer -> new Greeting(buffer.readString(128)));
     * }
     *
     * @param type    the exact type the returned codec decodes, reported through
     *                {@link Bound#decodedType()} rather than derived from the decoder, which a
     *                lambda's class file cannot answer at all
     * @param decoder the read half, called by the returned codec's {@code decode}
     * @param <T>     the type of value the returned codec writes and reads, which supplies the write
     *                half itself
     * @return a codec pairing the value's own write with that decoder
     * @throws NullPointerException if the type or the decoder is {@code null}
     */
    @NotNull
    static <T extends Writable> Codec<T> decoding(final @NotNull Class<T> type,
                                                  final @NotNull Decoder<T> decoder) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(decoder, "decoder");
        return new DecodingCodec<>(type, decoder);
    }

    /**
     * Writes the value into the buffer, in the encoding this codec reads back.
     *
     * <p>The buffer is advanced by exactly the bytes the value needs and nothing is written that
     * {@link #decode} would not consume. A codec that writes a value it cannot read back has no
     * round trip, which is the first property every codec in this project is held to.
     *
     * <p><b>The string codec published by {@code aether-connex-codec} keeps one exception to that, on
     * purpose.</b> Its maximum bounds what {@link #decode} accepts and only part of what
     * {@code encode} can be asked to write: a {@code String} whose {@code char} count is within the
     * maximum but whose UTF-8 encoding is not - every character outside the Basic Multilingual Plane
     * costs up to four bytes for one {@code char} - is still written in full, and the codec that wrote
     * it then refuses to read its own output back. The reason is cost rather than principle: the only
     * check that would catch every such value is a second UTF-8 encoding of it, and the byte-array
     * codec beside it does not need the same exception because for a byte array the encoded length and
     * {@code value.length} are the same number, so that check is exact and free and is made. This is
     * named here because a reader of this contract alone would otherwise expect a round trip that
     * {@code Codecs.string(int)} does not always give.
     *
     * <p>A composed codec that fails partway - a later field refusing a value after an earlier one has
     * already written its bytes - does not roll that earlier write back. {@code encode} has no undo:
     * the buffer is left holding whatever was written before the failure, and a caller that wants to
     * recover from a failed encode has to discard the buffer rather than reuse it, because there is no
     * way to ask how much of it was this codec's doing.
     *
     * @param buffer the buffer to write into
     * @param value  the value to write
     * @throws NullPointerException     if the buffer or the value is {@code null}
     * @throws IllegalArgumentException if the value is outside what this encoding can carry, which
     *                                  is a mistake in the calling code rather than anything a peer
     *                                  did; the buffer may already hold a partial write when this is
     *                                  thrown, see above
     */
    void encode(final @NotNull PacketBuffer buffer, final @NotNull T value);

    /**
     * Reads one value out of the buffer, consuming exactly the bytes that value occupies.
     *
     * <p>Either a value is returned and the buffer has advanced, or the read fails. There is no
     * third outcome and in particular no "not enough yet": a codec is handed a frame that has
     * already arrived in full, and incremental delivery is the frame decoder's problem rather than
     * this one's.
     *
     * @param buffer the buffer to read from
     * @return the value that was read, never {@code null}
     * @throws NullPointerException       if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the bytes do not encode
     *                                    a value this codec accepts, carrying the {@code AC####}
     *                                    code that says which rule they broke
     */
    @NotNull
    T decode(final @NotNull PacketBuffer buffer);
}
