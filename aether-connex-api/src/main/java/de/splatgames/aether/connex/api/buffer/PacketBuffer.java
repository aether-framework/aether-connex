package de.splatgames.aether.connex.api.buffer;

import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import org.jetbrains.annotations.NotNull;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * The protocol-shaped view of a byte buffer, where every read that could allocate is bounded.
 *
 * <p>A packet is written into one of these and read back out of one, and nothing else in this
 * framework hands a codec raw bytes. That is the whole reason the type exists: a length field on the
 * wire is attacker-controlled input driving an allocation, and the place to stop a peer from turning
 * one into a handle on the server's heap is the single method that reads it.
 *
 * <h2>Every variable-length read takes a maximum</h2>
 *
 * <p>{@link #readString(int)} and {@link #readByteArray(int)} require a maximum, and the overload
 * without one does not exist. It is not offered for tests, it is not offered with a default that
 * means unlimited, and it is not offered as a convenience, because the one call site that would
 * reach for the convenience is the one that needed the limit. The maximum is compared against the
 * declared length <em>before</em> anything is allocated, so a peer that announces two million bytes
 * for a sixteen-byte field costs an exception and not a buffer.
 *
 * <p>The reads that carry no maximum carry none because their own grammar already bounds them: a
 * fixed-width read consumes a fixed number of bytes, {@link #readVarInt()} is capped at three encoded
 * bytes and {@link #readVarLong()} at ten, and {@link #readEnum(Class)} is bounded by the number of
 * constants the type declares. A second limit beside those would be a parameter every caller has to
 * get right for no gain.
 *
 * <h2>Variable-length integers</h2>
 *
 * <p>Numbers are encoded seven bits per byte, least significant group first, with the high bit set on
 * every byte but the last. Three properties are enforced on the way in, and each one is checked
 * separately because none of them implies another.
 *
 * <ul>
 *   <li><b>The byte count.</b> A {@code VarInt} that reaches a fourth byte and a {@code VarLong} that
 *       reaches an eleventh are refused with {@code AC2000}, counted in bytes and never inferred from
 *       the value: a fourth byte shifted into an {@code int} wraps silently, and the wrapped result
 *       looks like an ordinary number to every comparison that follows.</li>
 *   <li><b>The tenth byte of a {@code VarLong}.</b> It contributes one meaningful bit. A payload
 *       above {@code 1} names a value wider than a {@code long}, and the shift that would place it
 *       drops the excess without complaint, so it is refused with {@code AC2002} on the byte rather
 *       than on the result.</li>
 *   <li><b>Canonicity.</b> The number of bytes consumed must be the fewest the decoded value needs.
 *       Padding a small value with continuation bytes whose payload is zero decodes to the same
 *       number from different bytes; that is refused with {@code AC2001}, because two byte sequences
 *       carrying one packet invalidates every transcript hash, deduplication key and signature
 *       computed over a frame.</li>
 * </ul>
 *
 * <p>Canonicity is not only a rule about numbers. {@link #readBoolean()} accepts {@code 0} and
 * {@code 1} and refuses every other byte with {@code AC2010}, because {@link #writeBoolean(boolean)}
 * emits exactly those two and a read that folded any non-zero byte to {@code true} would give one
 * value 255 encodings. Every read on this class that decodes a value has that property on this
 * build: exactly one byte sequence decodes to any given value, so re-encoding what a read returns
 * reproduces the bytes it consumed. {@link #readFloat()} and {@link #readDouble()} carry one
 * platform-dependent exception to that claim rather than a guarantee this class controls: they
 * delegate to {@link Float#intBitsToFloat(int)} and {@link Double#longBitsToDouble(long)}, and the
 * JDK documents neither as required to preserve a {@code NaN} payload. It holds bit for bit on every
 * JVM this project has run against, but a future JVM is free to change it for those two reads alone.
 *
 * <p>{@link #readVarIntIfComplete()} is outside that claim rather than a counterexample to it,
 * because an incomplete answer is not a decode: {@link #VAR_INT_INCOMPLETE} is the answer to "the
 * bytes have not all arrived", not the decoded value of any of them, and {@link #writeVarInt(int)}
 * refuses to write it back. Three different byte sequences can each answer incomplete having
 * consumed nothing, and none of them has one canonical spelling to be re-encoded into, the same way
 * "no value yet" has no bytes of its own on the write side either. That is why this read has no
 * entry in this class's own canonicity sweep, {@code PacketBufferPropertiesTest.EVERY_SHAPE}: the
 * property is about the bytes a decode consumes, and an incomplete answer consumes none.
 *
 * <p>Plain and zig-zag are kept strictly apart, and a value written one way is not readable the
 * other. Plain is for a value that is never negative: the three-byte cap gives it the range
 * {@code 0} to {@code 2097151}, and a negative number has no short plain encoding at all. Zig-zag
 * folds the sign into the low bit and is the spelling for a value that may be negative, at the cost
 * of halving the range to {@code -1048576} through {@code 1048575}. A {@code VarLong} spans the whole
 * of {@code long} either way; plain reads its bytes as an unsigned 64-bit number, so a value with the
 * top bit set comes back as a negative {@code long} and occupies all ten bytes.
 *
 * <p>One caller reads a variable-length integer whose bytes may still be arriving, and that is a
 * framing layer cutting a stream on a length prefix. Nothing in a buffer tells a truncated encoding
 * from a lying one - both are bytes running out - but that caller knows whether the socket may
 * deliver more, so {@link #readVarIntIfComplete()} answers {@link #VAR_INT_INCOMPLETE} for that one
 * case and refuses everything else exactly as {@link #readVarInt()} does. Every other read here
 * treats bytes running out as {@code AC2004}, because everywhere else the frame has already arrived
 * and a field that outruns it is a lie rather than a delay.
 *
 * <h2>What malformed input does</h2>
 *
 * <p>Every rejection is a {@link ProtocolViolationException}. Nothing here lets an
 * {@link IndexOutOfBoundsException} out of the underlying buffer and nothing constructs an array
 * before the length that sizes it has been checked, so a {@link NegativeArraySizeException} is
 * unreachable. A violation raised here carries no {@linkplain ProtocolViolationException#context()
 * context}: the first variable-length integer in a frame is the packet id, so at the moment an
 * over-long one is rejected there is no id, no direction and no phase to name, and inventing them
 * would be worse than admitting it.
 *
 * <h2>Ownership</h2>
 *
 * <p>This is a view and never an owner. It does not retain the wrapped buffer, it does not release
 * it, and it is deliberately not {@link AutoCloseable}: the pipeline that allocated the buffer is
 * the one that frees it. A wrapper that released under some conditions and not others is how a
 * double free happens.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Not thread-safe, exactly as the buffer it wraps is not. A packet is decoded on one event loop
 * thread and the view lives no longer than that call.
 *
 * {@snippet lang=java :
 * // The caller allocated this buffer and the caller releases it; the view does neither.
 * ByteBuf frame = Unpooled.buffer();
 *
 * PacketBuffer out = PacketBuffer.wrapping(frame);
 * out.writeVarInt(0x00);
 * out.writeString("player-one");
 * out.writeVarIntZigZag(-17);
 *
 * PacketBuffer in = PacketBuffer.wrapping(frame);
 * int packetId = in.readVarInt();
 * String name = in.readString(64);   // 64 is not advice; it is the bound on the allocation
 * int offset = in.readVarIntZigZag();
 * }
 *
 * @author Erik Pförtner
 * @see ProtocolViolationException
 * @see Diagnostics
 * @since 0.1.0
 */
public final class PacketBuffer {

    /**
     * The answer {@link #readVarIntIfComplete()} gives when the encoding has not all arrived:
     * {@code -1}.
     *
     * <p>It cannot be mistaken for a value that read returns. A plain {@code VarInt} spans three
     * bytes at most and decodes to {@code 0} through {@code 2097151}, so no length a peer can spell
     * collides with this one, and a caller comparing against it is asking a question the answer can
     * always settle.
     */
    public static final int VAR_INT_INCOMPLETE = -1;

    /**
     * Set on every byte of a variable-length integer except the last.
     */
    private static final int CONTINUATION_BIT = 0x80;

    /**
     * The seven bits of a variable-length integer byte that carry value.
     */
    private static final int PAYLOAD_MASK = 0x7F;

    /**
     * How far the next byte's payload is shifted, which is also how many bits each byte carries.
     */
    private static final int PAYLOAD_BITS = 7;

    /**
     * The most bytes a {@code VarInt} may span, counted rather than inferred from the value.
     */
    private static final int VAR_INT_MAX_BYTES = 3;

    /**
     * The most bytes a {@code VarLong} may span, counted rather than inferred from the value.
     */
    private static final int VAR_LONG_MAX_BYTES = 10;

    /**
     * Every bit the tenth byte of a {@code VarLong} may not carry. Bit {@code 0} is the only one of
     * its payload that still fits inside a {@code long} once shifted into place.
     */
    private static final int VAR_LONG_LAST_BYTE_OVERFLOW_MASK = 0x7E;

    /**
     * The largest value three encoded bytes can carry, which is the whole range of a plain
     * {@code VarInt}.
     */
    private static final int VAR_INT_MAX_VALUE = (1 << (PAYLOAD_BITS * VAR_INT_MAX_BYTES)) - 1;

    /**
     * The largest value a zig-zag {@code VarInt} can carry, which is half the plain range because
     * the low bit of the encoding holds the sign.
     */
    private static final int ZIG_ZAG_VAR_INT_MAX_VALUE = VAR_INT_MAX_VALUE >>> 1;

    /**
     * The smallest value a zig-zag {@code VarInt} can carry.
     */
    private static final int ZIG_ZAG_VAR_INT_MIN_VALUE = -ZIG_ZAG_VAR_INT_MAX_VALUE - 1;

    /**
     * Caches the constant array {@link #readEnum(Class)} indexes, so a per-packet read does not pay
     * for the fresh clone {@link Class#getEnumConstants()} hands out on every call. Safe to share
     * across threads: the value published for a type is immutable from the caller's side - nothing
     * here ever writes into the array it returns - and {@link ClassValue} itself guarantees safe
     * publication of whatever {@code computeValue} returns.
     */
    private static final ClassValue<Enum<?>[]> ENUM_CONSTANTS = new ClassValue<>() {
        /**
         * Returns the constants of the given type, refusing a type that is not itself an enum.
         *
         * <p>Narrower than {@link ClassValue#computeValue(Class)}, which says nothing about failure:
         * {@link Class#getEnumConstants()} answers {@code null} rather than an empty array for a
         * constant with a body, and letting that {@code null} be cached would turn a caller's mistake
         * into a {@link NullPointerException} raised on some later read.
         *
         * @param type the type to look constants up for
         * @return the constants the type declares, in ordinal order
         * @throws IllegalArgumentException if the type is not itself an enum type
         */
        @Override
        protected Enum<?>[] computeValue(final Class<?> type) {
            final Enum<?>[] constants = (Enum<?>[]) type.getEnumConstants();
            if (constants == null) {
                throw new IllegalArgumentException(type.getName() + " is not itself an enum type. A "
                        + "constant with a body has its own anonymous class; pass getDeclaringClass().");
            }
            return constants;
        }
    };

    /**
     * The buffer this is a view of. Never retained and never released here: see the class
     * documentation on ownership.
     */
    private final ByteBuf buffer;

    /**
     * Binds the view to the buffer it reads and writes through.
     *
     * <p>Private because {@link #wrapping(ByteBuf)} is where the argument is checked, and a second way
     * in would be a second place that has to remember to check it.
     *
     * @param buffer the buffer to read from and write to, already known to be non-{@code null}
     */
    private PacketBuffer(final @NotNull ByteBuf buffer) {
        this.buffer = buffer;
    }

    /**
     * Returns a protocol-shaped view of the given buffer.
     *
     * <p>The view reads and writes through the buffer's own reader and writer indices, so wrapping
     * the same buffer twice gives two views that see each other's progress. The buffer is not
     * retained and will not be released by anything on this class.
     *
     * @param buffer the buffer to read from and write to, owned by the caller
     * @return a view of that buffer
     * @throws NullPointerException if the buffer is {@code null}
     */
    public static @NotNull PacketBuffer wrapping(final @NotNull ByteBuf buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new PacketBuffer(buffer);
    }

    /**
     * Returns how many bytes are still readable from the wrapped buffer.
     *
     * <p>Useful for a codec that wants to know whether a frame has been consumed exactly. It reads
     * nothing and moves nothing.
     *
     * @return the number of bytes between the reader and the writer index, never negative
     */
    public int readableBytes() {
        return this.buffer.readableBytes();
    }

    /**
     * Reads one byte as a boolean, accepting {@code 0} and {@code 1} and refusing every other byte.
     *
     * <p>Netty's own {@code readBoolean} answers {@code true} for any non-zero byte, which would give
     * {@code true} 255 wire representations while {@link #writeBoolean(boolean)} emits exactly one.
     * That is the same defect {@code AC2001} refuses for a variable-length integer, in the smallest
     * value the wire format has, so a byte outside those two is refused with {@code AC2010} rather
     * than folded.
     *
     * @return {@code true} for {@code 1} and {@code false} for {@code 0}
     * @throws ProtocolViolationException if the buffer holds no readable byte ({@code AC2004}) or the
     *                                    byte is neither {@code 0} nor {@code 1} ({@code AC2010})
     */
    public boolean readBoolean() {
        requireReadable(Byte.BYTES, "a boolean");
        final int encoded = this.buffer.readByte() & 0xFF;
        if (encoded > 1) {
            throw new ProtocolViolationException(Diagnostics.BOOLEAN_NOT_CANONICAL,
                    "A boolean is encoded as 0 or 1, and this one is " + encoded
                            + ", so true would have more than one encoding.");
        }
        return encoded == 1;
    }

    /**
     * Reads one signed byte.
     *
     * @return the byte that was read
     * @throws ProtocolViolationException if the buffer holds no readable byte, with code
     *                                    {@code AC2004}
     */
    public byte readByte() {
        requireReadable(Byte.BYTES, "a byte");
        return this.buffer.readByte();
    }

    /**
     * Reads two bytes as a signed big-endian {@code short}.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the buffer holds fewer than two readable bytes, with
     *                                    code {@code AC2004}
     */
    public short readShort() {
        requireReadable(Short.BYTES, "a short");
        return this.buffer.readShort();
    }

    /**
     * Reads four bytes as a signed big-endian {@code int}.
     *
     * <p>This is the fixed-width spelling. {@link #readVarInt()} is the compact one, and the two are
     * not interchangeable on the wire.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the buffer holds fewer than four readable bytes, with
     *                                    code {@code AC2004}
     */
    public int readInt() {
        requireReadable(Integer.BYTES, "an int");
        return this.buffer.readInt();
    }

    /**
     * Reads eight bytes as a signed big-endian {@code long}.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the buffer holds fewer than eight readable bytes, with
     *                                    code {@code AC2004}
     */
    public long readLong() {
        requireReadable(Long.BYTES, "a long");
        return this.buffer.readLong();
    }

    /**
     * Reads four bytes as an IEEE 754 single-precision value.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the buffer holds fewer than four readable bytes, with
     *                                    code {@code AC2004}
     */
    public float readFloat() {
        requireReadable(Float.BYTES, "a float");
        return this.buffer.readFloat();
    }

    /**
     * Reads eight bytes as an IEEE 754 double-precision value.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the buffer holds fewer than eight readable bytes, with
     *                                    code {@code AC2004}
     */
    public double readDouble() {
        requireReadable(Double.BYTES, "a double");
        return this.buffer.readDouble();
    }

    /**
     * Reads a plain variable-length {@code int} of at most three bytes.
     *
     * <p>The range is {@code 0} through {@code 2097151}. A negative value has no plain encoding that
     * fits the cap, which is why {@link #readVarIntZigZag()} exists rather than this method quietly
     * accepting five bytes.
     *
     * @return the value that was read, never negative
     * @throws ProtocolViolationException if the encoding reaches a fourth byte ({@code AC2000}), uses
     *                                    more bytes than its value needs ({@code AC2001}) or runs
     *                                    past the end of the buffer ({@code AC2004})
     */
    public int readVarInt() {
        return readVarIntValue();
    }

    /**
     * Reads a plain variable-length {@code int} where more bytes may still be on their way, answering
     * {@link #VAR_INT_INCOMPLETE} instead of refusing when the encoding has not all arrived.
     *
     * <p>This is the read for a framing layer and for nothing else. A buffer cannot tell a truncated
     * encoding from a lying one - both are bytes running out - but the caller who owns the socket
     * knows whether more are coming, and this read exists so that the one caller who knows does not
     * pay an exception to be told what it already knew. Everywhere the frame has already arrived,
     * inside a packet or inside a codec, {@link #readVarInt()} is the read and bytes running out are
     * {@code AC2004}.
     *
     * <p>An incomplete encoding leaves the reader index exactly where this call found it, so the next
     * attempt sees the same bytes and whatever has arrived since. Nothing is consumed and nothing is
     * remembered between calls.
     *
     * <p>Incomplete is not the same as malformed, and malformed is not softened here: an encoding
     * that reaches a fourth byte is refused with {@code AC2000} and one that spends more bytes than
     * its value needs with {@code AC2001}, both before the answer could be taken for a length. Only
     * running out of bytes is answered rather than thrown, and only that outcome rewinds: a refusal
     * on either of those two codes leaves the reader index exactly where the encoding was refused,
     * not where this call found it, the same as {@link #readVarInt()} leaves it on the same codes.
     *
     * <p><b>Performance.</b> The answer allocates nothing at all. A refusal allocated an exception,
     * its message and its stack trace, which came to about 1400 bytes, and a peer trickling a length
     * prefix one byte at a time drives one of those per byte it sends. The reading is in
     * aether-connex-core's {@code FrameDecoderUnderrunCostTest}.
     *
     * {@snippet lang=java :
     * ByteBuf cumulated = Unpooled.buffer(); // the bytes a framing layer has cumulated so far
     *
     * PacketBuffer prefix = PacketBuffer.wrapping(cumulated);
     * int length = prefix.readVarIntIfComplete();
     * if (length == PacketBuffer.VAR_INT_INCOMPLETE) {
     *     return;   // the reader index is untouched; wait for the socket to deliver more
     * }
     * }
     *
     * @return the value that was read, from {@code 0} through {@code 2097151}, or
     *         {@link #VAR_INT_INCOMPLETE} if the encoding has not all arrived
     * @throws ProtocolViolationException if the encoding reaches a fourth byte ({@code AC2000}) or
     *                                    uses more bytes than its value needs ({@code AC2001}); either
     *                                    way the reader index stands where the encoding was refused,
     *                                    not where this call was made
     */
    public int readVarIntIfComplete() {
        final int start = this.buffer.readerIndex();
        final int value = readVarIntValueOrIncomplete();
        if (value == VAR_INT_INCOMPLETE) {
            this.buffer.readerIndex(start);
        }
        return value;
    }

    /**
     * Reads a zig-zag variable-length {@code int} of at most three bytes.
     *
     * <p>Zig-zag folds the sign into the low bit, so a small negative value stays short. The range is
     * {@code -1048576} through {@code 1048575}, half of the plain range in each direction.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the encoding reaches a fourth byte ({@code AC2000}), uses
     *                                    more bytes than its value needs ({@code AC2001}) or runs
     *                                    past the end of the buffer ({@code AC2004})
     */
    public int readVarIntZigZag() {
        final int encoded = readVarIntValue();
        return (encoded >>> 1) ^ -(encoded & 1);
    }

    /**
     * Reads a plain variable-length {@code long} of at most ten bytes.
     *
     * <p>The bytes are read as an unsigned 64-bit number, so a value with the top bit set comes back
     * as a negative {@code long} and occupies all ten bytes. Use {@link #readVarLongZigZag()} where a
     * small negative value should stay short.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the encoding reaches an eleventh byte ({@code AC2000}),
     *                                    carries bits past 64 in its tenth ({@code AC2002}), uses
     *                                    more bytes than its value needs ({@code AC2001}) or runs
     *                                    past the end of the buffer ({@code AC2004})
     */
    public long readVarLong() {
        return readVarLongValue();
    }

    /**
     * Reads a zig-zag variable-length {@code long} of at most ten bytes.
     *
     * <p>Zig-zag folds the sign into the low bit, so a small negative value stays short. The whole
     * range of {@code long} is representable.
     *
     * @return the value that was read
     * @throws ProtocolViolationException if the encoding reaches an eleventh byte ({@code AC2000}),
     *                                    carries bits past 64 in its tenth ({@code AC2002}), uses
     *                                    more bytes than its value needs ({@code AC2001}) or runs
     *                                    past the end of the buffer ({@code AC2004})
     */
    public long readVarLongZigZag() {
        final long encoded = readVarLongValue();
        return (encoded >>> 1) ^ -(encoded & 1L);
    }

    /**
     * Reads a length-prefixed UTF-8 string of at most {@code maxBytes} encoded bytes.
     *
     * <p>The maximum bounds the declared length in the frame, compared against it before any array
     * exists, so a peer that announces more than the caller allowed is refused with {@code AC2003}
     * before that length drives an allocation. It does not bound everything this call spends: the
     * bytes are decoded into a {@link CharBuffer} of the same length in {@code char}s and then copied
     * once more into the returned {@link String}, so the transient peak is a small, constant multiple
     * of {@code maxBytes} rather than exactly {@code maxBytes}. A caller sizing its exposure from this
     * number should budget for that multiple, not for one array.
     *
     * <p>The bytes must be well-formed UTF-8. Substituting {@code U+FFFD} for a malformed sequence,
     * which is what the JDK's lenient decoders do, would map many different byte sequences onto one
     * string and make two peers with different names compare equal, so they are refused with
     * {@code AC2005} instead.
     *
     * <p><b>Performance.</b> One {@link java.nio.charset.CharsetDecoder} is allocated per call. It is
     * not cached, because a decoder is not thread-safe and this class has no thread affinity to bind
     * one to - a decode running on the wrong event loop thread would be a worse defect than one small
     * allocation per string read.
     *
     * @param maxBytes the largest number of encoded bytes this read will accept, greater than zero
     * @return the string that was read
     * @throws IllegalArgumentException   if the maximum is not greater than zero
     * @throws ProtocolViolationException if the declared length exceeds the maximum ({@code AC2003}),
     *                                    the buffer holds fewer bytes than were declared
     *                                    ({@code AC2004}), the bytes are not well-formed UTF-8
     *                                    ({@code AC2005}) or the length prefix is itself malformed
     *                                    ({@code AC2000}, {@code AC2001})
     */
    public @NotNull String readString(final int maxBytes) {
        requirePositiveLimit(maxBytes, "maxBytes");
        final int length = readVarIntValue();
        requireWithinLimit(length, maxBytes, "a string");
        requireReadable(length, "a string");

        final byte[] encoded = new byte[length];
        this.buffer.readBytes(encoded);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(encoded))
                    .toString();
        } catch (final CharacterCodingException malformed) {
            throw new ProtocolViolationException(Diagnostics.STRING_NOT_VALID_UTF_8,
                    "A string of " + length + " bytes is not well-formed UTF-8.", malformed);
        }
    }

    /**
     * Reads a length-prefixed byte array of at most {@code maxLength} bytes.
     *
     * <p>The maximum is compared against the declared length before the array is created. Allocating
     * first and complaining afterwards has already spent the memory, which is the entire failure this
     * ordering exists to prevent.
     *
     * @param maxLength the largest number of bytes this read will accept, greater than zero
     * @return the bytes that were read, in a fresh array the caller owns
     * @throws IllegalArgumentException   if the maximum is not greater than zero
     * @throws ProtocolViolationException if the declared length exceeds the maximum ({@code AC2003}),
     *                                    the buffer holds fewer bytes than were declared
     *                                    ({@code AC2004}) or the length prefix is itself malformed
     *                                    ({@code AC2000}, {@code AC2001})
     */
    public byte @NotNull [] readByteArray(final int maxLength) {
        requirePositiveLimit(maxLength, "maxLength");
        final int length = readVarIntValue();
        requireWithinLimit(length, maxLength, "a byte array");
        requireReadable(length, "a byte array");

        final byte[] bytes = new byte[length];
        this.buffer.readBytes(bytes);
        return bytes;
    }

    /**
     * Reads an enum constant by the ordinal it was written under.
     *
     * <p>This read takes no maximum because the type already is one: the number of constants the enum
     * declares is the bound, and a second limit beside it would be a parameter every caller has to
     * get right for no gain. An ordinal outside that range is refused with {@code AC2006} before it
     * ever indexes the constant array. An enum that declares no constants at all is legal, if
     * useless, and needs no case of its own: every ordinal is outside a range of zero, so every read
     * against it is refused with {@code AC2006} exactly as any other unknown ordinal is.
     *
     * <p>What is <em>not</em> a peer's doing is a {@code type} that is not an enum type. That is what
     * {@code getClass()} reports for a constant with a body - the anonymous subclass the body compiled
     * into - and {@link Class#getEnumConstants()} answers {@code null} for it rather than an empty
     * array. It is the calling code's mistake, so it is an {@link IllegalArgumentException} naming the
     * fix and never a violation; a caller must be able to tell a misbehaving peer from a defect by the
     * type of what was thrown.
     *
     * <p>An ordinal is a positional value, so reordering the constants of an enum is a wire-breaking
     * change. That is a property of the encoding rather than of this method, and it is stated here
     * because it is the mistake this read invites.
     *
     * <p><b>Performance.</b> The ordinal is read before the type's constants are looked up, so a
     * malformed ordinal never pays for a lookup it is about to be rejected for anyway. The constants
     * themselves come from {@link #ENUM_CONSTANTS}, which clones {@link Class#getEnumConstants()} at
     * most once per type: {@code getEnumConstants()} itself hands out a fresh clone on every call, and
     * this is the per-packet read this project's first such path exists to keep allocation-free after
     * that first lookup.
     *
     * @param type the enum type to read a constant of
     * @param <E>  the enum type
     * @return the constant the ordinal names
     * @throws NullPointerException       if the type is {@code null}
     * @throws IllegalArgumentException   if the type is not itself an enum type, which is what
     *                                    {@code getClass()} returns for a constant with a body; pass
     *                                    {@link Enum#getDeclaringClass()} instead
     * @throws ProtocolViolationException if the ordinal names no constant, which includes every
     *                                    ordinal read against a type that declares none
     *                                    ({@code AC2006}), or the ordinal is itself malformed
     *                                    ({@code AC2000}, {@code AC2001}, {@code AC2004})
     */
    public <E extends Enum<E>> @NotNull E readEnum(final @NotNull Class<E> type) {
        Objects.requireNonNull(type, "type");
        final int ordinal = readVarIntValue();
        final Enum<?>[] constants = ENUM_CONSTANTS.get(type);
        if (ordinal >= constants.length) {
            throw new ProtocolViolationException(Diagnostics.UNKNOWN_ENUM_CONSTANT,
                    "Ordinal " + ordinal + " names no constant of " + type.getSimpleName()
                            + ", which declares " + constants.length + ".");
        }
        @SuppressWarnings("unchecked")
        final E constant = (E) constants[ordinal];
        return constant;
    }

    /**
     * Writes one byte, {@code 1} for {@code true} and {@code 0} for {@code false}.
     *
     * <p>Those two bytes are the whole of the encoding. {@link #readBoolean()} refuses every other one
     * with {@code AC2010}, so neither value has a second spelling on the wire.
     *
     * @param value the value to write
     */
    public void writeBoolean(final boolean value) {
        this.buffer.writeBoolean(value);
    }

    /**
     * Writes one signed byte.
     *
     * @param value the value to write
     */
    public void writeByte(final byte value) {
        this.buffer.writeByte(value);
    }

    /**
     * Writes two bytes as a signed big-endian {@code short}.
     *
     * @param value the value to write
     */
    public void writeShort(final short value) {
        this.buffer.writeShort(value);
    }

    /**
     * Writes four bytes as a signed big-endian {@code int}.
     *
     * @param value the value to write
     */
    public void writeInt(final int value) {
        this.buffer.writeInt(value);
    }

    /**
     * Writes eight bytes as a signed big-endian {@code long}.
     *
     * @param value the value to write
     */
    public void writeLong(final long value) {
        this.buffer.writeLong(value);
    }

    /**
     * Writes four bytes as an IEEE 754 single-precision value.
     *
     * @param value the value to write
     */
    public void writeFloat(final float value) {
        this.buffer.writeFloat(value);
    }

    /**
     * Writes eight bytes as an IEEE 754 double-precision value.
     *
     * @param value the value to write
     */
    public void writeDouble(final double value) {
        this.buffer.writeDouble(value);
    }

    /**
     * Writes a plain variable-length {@code int} in the fewest bytes it needs.
     *
     * <p>The range is {@code 0} through {@code 2097151}, because the reader refuses a fourth byte. A
     * value outside it is a mistake in the calling code rather than anything a peer did, so it is
     * refused with the JDK's own {@link IllegalArgumentException} rather than with a violation. Write
     * a value that may be negative with {@link #writeVarIntZigZag(int)}.
     *
     * @param value the value to write, between {@code 0} and {@code 2097151}
     * @throws IllegalArgumentException if the value is negative or larger than {@code 2097151}
     */
    public void writeVarInt(final int value) {
        if (value < 0 || value > VAR_INT_MAX_VALUE) {
            throw new IllegalArgumentException("A plain VarInt spans 0 to " + VAR_INT_MAX_VALUE
                    + " because its reader refuses a fourth byte, but was " + value
                    + ". Use writeVarIntZigZag for a value that may be negative.");
        }
        writeVarIntValue(value);
    }

    /**
     * Writes a zig-zag variable-length {@code int} in the fewest bytes it needs.
     *
     * <p>The range is {@code -1048576} through {@code 1048575}, half of the plain range in each
     * direction, because the low bit of the encoding holds the sign.
     *
     * @param value the value to write, between {@code -1048576} and {@code 1048575}
     * @throws IllegalArgumentException if the value is outside that range
     */
    public void writeVarIntZigZag(final int value) {
        if (value < ZIG_ZAG_VAR_INT_MIN_VALUE || value > ZIG_ZAG_VAR_INT_MAX_VALUE) {
            throw new IllegalArgumentException("A zig-zag VarInt spans "
                    + ZIG_ZAG_VAR_INT_MIN_VALUE + " to " + ZIG_ZAG_VAR_INT_MAX_VALUE
                    + " because its reader refuses a fourth byte, but was " + value + ".");
        }
        writeVarIntValue((value << 1) ^ (value >> 31));
    }

    /**
     * Writes a plain variable-length {@code long} in the fewest bytes it needs.
     *
     * <p>The bytes carry an unsigned 64-bit number, so a negative value occupies all ten. Write a
     * small negative value compactly with {@link #writeVarLongZigZag(long)}.
     *
     * @param value the value to write
     */
    public void writeVarLong(final long value) {
        writeVarLongValue(value);
    }

    /**
     * Writes a zig-zag variable-length {@code long} in the fewest bytes it needs.
     *
     * @param value the value to write
     */
    public void writeVarLongZigZag(final long value) {
        writeVarLongValue((value << 1) ^ (value >> 63));
    }

    /**
     * Writes a string as a length-prefixed run of UTF-8 bytes.
     *
     * <p>The string must be well-formed UTF-16. An unpaired surrogate has no UTF-8 encoding, and the
     * JDK's lenient encoder would substitute {@code ?} for it, so a value that survived the write
     * would not survive the round trip. That is a mistake in the calling code rather than anything a
     * peer did, so it is refused with {@link IllegalArgumentException}.
     *
     * @param value the string to write
     * @throws NullPointerException     if the string is {@code null}
     * @throws IllegalArgumentException if the string is not well-formed UTF-16, or its encoded form
     *                                  is longer than a three-byte length prefix can name
     */
    public void writeString(final @NotNull String value) {
        Objects.requireNonNull(value, "value");
        final ByteBuffer encoded;
        try {
            encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value));
        } catch (final CharacterCodingException malformed) {
            throw new IllegalArgumentException(
                    "A string written to a packet buffer must be well-formed UTF-16, and this one "
                            + "has an unpaired surrogate.", malformed);
        }
        writeVarInt(encoded.remaining());
        this.buffer.writeBytes(encoded);
    }

    /**
     * Writes a byte array as a length-prefixed run of bytes.
     *
     * @param value the bytes to write
     * @throws NullPointerException     if the array is {@code null}
     * @throws IllegalArgumentException if the array is longer than a three-byte length prefix can
     *                                  name
     */
    public void writeByteArray(final byte @NotNull [] value) {
        Objects.requireNonNull(value, "value");
        writeVarInt(value.length);
        this.buffer.writeBytes(value);
    }

    /**
     * Writes an enum constant as its ordinal.
     *
     * @param value the constant to write
     * @throws NullPointerException if the constant is {@code null}
     */
    public void writeEnum(final @NotNull Enum<?> value) {
        Objects.requireNonNull(value, "value");
        writeVarInt(value.ordinal());
    }

    /**
     * Decodes a plain variable-length {@code int} for a caller whose bytes have all arrived, where an
     * encoding that runs out is a truncated field rather than a slow socket.
     *
     * <p>The refusal is built where the encoding ran out rather than where it began, so it counts the
     * bytes that were actually missing - the same sentence, and the same reader index behind it, that
     * a check before every byte of the loop produced.
     *
     * @return the decoded value, never negative
     * @throws ProtocolViolationException if the encoding is over-long, non-canonical or truncated
     */
    private int readVarIntValue() {
        final int value = readVarIntValueOrIncomplete();
        if (value == VAR_INT_INCOMPLETE) {
            throw underrun(this.buffer.readableBytes(), Byte.BYTES, "a VarInt");
        }
        return value;
    }

    /**
     * Decodes a plain variable-length {@code int}, enforcing the byte cap and canonicity, and
     * answering {@link #VAR_INT_INCOMPLETE} rather than refusing when the bytes run out.
     *
     * <p>The two readers of a length prefix differ in one outcome and in nothing else, so they share
     * this one loop: a truncated encoding is a violation to a caller holding a whole frame and a
     * reason to wait to a caller holding a stream, and a second loop for the second answer would be a
     * second grammar to keep in step with this one.
     *
     * <p>The cap is a count of bytes consumed and not a test on the value, because the value cannot
     * report it: a fourth byte would shift its payload into bits {@code 21} through {@code 27} of an
     * {@code int} and the result would look like an ordinary number to every comparison afterwards.
     * The count is checked before the byte is read, so the reader index never advances past the cap.
     *
     * <p>An incomplete encoding leaves the reader index where the bytes ran out rather than where the
     * encoding began. That is what lets {@link #readVarIntValue()} report how many bytes were
     * actually missing, and it is why {@link #readVarIntIfComplete()} rewinds for itself.
     *
     * @return the decoded value, never negative, or {@link #VAR_INT_INCOMPLETE} if the encoding ran
     *         past the end of the buffer
     * @throws ProtocolViolationException if the encoding is over-long or non-canonical
     */
    private int readVarIntValueOrIncomplete() {
        // Every refusal below is a throw, and C2 expands a throwing callee into its caller once it
        // profiles the throw as common - the "many throws" rule, which ignores callee size rather
        // than being bounded by it. That grows this method's own compiled code, and past
        // InlineSmallCode it stops being inlined into a decode, which is what turns a caller's
        // PacketBuffer view from a scalar-replaced sixteen bytes into a real per-decode allocation.
        //
        // So a sentence added to a refusal message here is a performance change wearing the clothes
        // of a wording change, and the headroom is smaller than it looks. Re-measure before keeping
        // one: aether-connex-api's PacketBufferViewCostTest reads what a decode allocates, and
        // aether-connex-benchmarks' VarIntInlineExtentDriver drives this read to a chosen refusal
        // count under -XX:+LogCompilation. Buying the headroom back with a private subtype of
        // ProtocolViolationException nested here was measured and refused: it saves a compiled size
        // nothing observes, and FrameDecoderTest pins the exact type that refusal keeps.
        int value = 0;
        int bytesRead = 0;
        while (true) {
            if (bytesRead == VAR_INT_MAX_BYTES) {
                throw tooLong("A VarInt", VAR_INT_MAX_BYTES);
            }
            if (this.buffer.readableBytes() < Byte.BYTES) {
                return VAR_INT_INCOMPLETE;
            }
            final int encoded = this.buffer.readByte();
            value |= (encoded & PAYLOAD_MASK) << (PAYLOAD_BITS * bytesRead);
            bytesRead++;
            if ((encoded & CONTINUATION_BIT) == 0) {
                break;
            }
        }
        requireCanonical("A VarInt", bytesRead, minimalVarIntBytes(value));
        return value;
    }

    /**
     * Decodes a plain variable-length {@code long}, enforcing the byte cap, the tenth byte's range
     * and canonicity.
     *
     * @return the decoded value, read as an unsigned 64-bit number
     * @throws ProtocolViolationException if the encoding is over-long, wider than 64 bits,
     *                                    non-canonical or truncated
     */
    private long readVarLongValue() {
        long value = 0;
        int bytesRead = 0;
        while (true) {
            if (bytesRead == VAR_LONG_MAX_BYTES) {
                throw tooLong("A VarLong", VAR_LONG_MAX_BYTES);
            }
            requireReadable(Byte.BYTES, "a VarLong");
            final int encoded = this.buffer.readByte();
            final int payload = encoded & PAYLOAD_MASK;
            if (bytesRead == VAR_LONG_MAX_BYTES - 1 && (payload & VAR_LONG_LAST_BYTE_OVERFLOW_MASK) != 0) {
                throw new ProtocolViolationException(Diagnostics.VAR_LONG_OUT_OF_RANGE,
                        "The tenth byte of a VarLong carries only bit 63, but this one has payload "
                                + payload + ", which names a value wider than 64 bits.");
            }
            value |= ((long) payload) << (PAYLOAD_BITS * bytesRead);
            bytesRead++;
            if ((encoded & CONTINUATION_BIT) == 0) {
                break;
            }
        }
        requireCanonical("A VarLong", bytesRead, minimalVarLongBytes(value));
        return value;
    }

    /**
     * Writes a non-negative value seven bits at a time, least significant group first.
     *
     * @param value the value to write, already known to be within the plain range
     */
    private void writeVarIntValue(final int value) {
        int remaining = value;
        while ((remaining & ~PAYLOAD_MASK) != 0) {
            this.buffer.writeByte((remaining & PAYLOAD_MASK) | CONTINUATION_BIT);
            remaining >>>= PAYLOAD_BITS;
        }
        this.buffer.writeByte(remaining);
    }

    /**
     * Writes a value seven bits at a time, least significant group first, treating it as unsigned so
     * that a negative value occupies all ten bytes rather than looping forever on a signed shift.
     *
     * @param value the value to write
     */
    private void writeVarLongValue(final long value) {
        long remaining = value;
        while ((remaining & ~((long) PAYLOAD_MASK)) != 0) {
            this.buffer.writeByte(((int) remaining & PAYLOAD_MASK) | CONTINUATION_BIT);
            remaining >>>= PAYLOAD_BITS;
        }
        this.buffer.writeByte((int) remaining);
    }

    /**
     * Returns the fewest bytes a plain {@code VarInt} needs for the given non-negative value.
     *
     * @param value the decoded value, never negative
     * @return the minimal encoded length, between {@code 1} and {@link #VAR_INT_MAX_BYTES}
     */
    private static int minimalVarIntBytes(final int value) {
        if (value < (1 << PAYLOAD_BITS)) {
            return 1;
        }
        if (value < (1 << (PAYLOAD_BITS * 2))) {
            return 2;
        }
        return VAR_INT_MAX_BYTES;
    }

    /**
     * Returns the fewest bytes a plain {@code VarLong} needs for the given value read as unsigned.
     *
     * @param value the decoded value, read as an unsigned 64-bit number
     * @return the minimal encoded length, between {@code 1} and {@link #VAR_LONG_MAX_BYTES}
     */
    private static int minimalVarLongBytes(final long value) {
        final int significantBits = Long.SIZE - Long.numberOfLeadingZeros(value);
        if (significantBits == 0) {
            return 1;
        }
        return (significantBits + PAYLOAD_BITS - 1) / PAYLOAD_BITS;
    }

    /**
     * Refuses an encoding that spent more bytes than its value needs.
     *
     * <p>The one place {@code AC2001} is reported. Canonicity is the property that a value has
     * exactly one encoding; without it, a frame has more than one byte sequence and every hash,
     * deduplication key and signature taken over that frame answers a question nobody asked.
     *
     * @param what      the kind of number being read, capitalized, for the message
     * @param bytesRead how many bytes the encoding actually spent
     * @param minimal   how many bytes the decoded value needs
     * @throws ProtocolViolationException if more bytes were spent than the value needs
     */
    private static void requireCanonical(final @NotNull String what, final int bytesRead, final int minimal) {
        if (bytesRead != minimal) {
            throw new ProtocolViolationException(Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL,
                    what + " was encoded in " + bytesRead + " bytes but its value needs " + minimal
                            + ", and every value has exactly one encoding.");
        }
    }

    /**
     * Builds the refusal for an encoding that ran past its byte cap.
     *
     * <p>The one place {@code AC2000} is reported. It returns the exception rather than throwing it
     * so that the caller's {@code throw} keeps the decode loop's control flow visible.
     *
     * @param what    the kind of number being read, capitalized, for the message
     * @param maximum the most bytes that kind of number may span
     * @return the violation to throw
     */
    private static @NotNull ProtocolViolationException tooLong(final @NotNull String what, final int maximum) {
        return new ProtocolViolationException(Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG,
                what + " spans at most " + maximum + " bytes, and this one did not end within them.");
    }

    /**
     * Refuses a declared length larger than the maximum the caller passed in.
     *
     * <p>The one place {@code AC2003} is reported, and it is called before anything is allocated on
     * the strength of the declared length. Both values are non-negative here - the length because a
     * {@code VarInt} cannot decode to a negative number, the maximum because
     * {@link #requirePositiveLimit(int, String)} already ran - so the comparison cannot be defeated
     * by a wrapped sum.
     *
     * @param length  the length the peer declared, never negative
     * @param maximum the largest length the caller will accept, greater than zero
     * @param what    the kind of value being read, for the message
     * @throws ProtocolViolationException if the declared length exceeds the maximum
     */
    private static void requireWithinLimit(final int length, final int maximum, final @NotNull String what) {
        if (length > maximum) {
            throw new ProtocolViolationException(Diagnostics.LENGTH_EXCEEDS_LIMIT,
                    "The peer declared " + what + " of " + length + " bytes, and this read accepts "
                            + maximum + " at most.");
        }
    }

    /**
     * Refuses a read that would run past the writer index.
     *
     * <p>It exists so that the wrapped buffer never gets the chance to throw an
     * {@link IndexOutOfBoundsException}, which belongs to neither of this framework's error families
     * and would make a misbehaving peer indistinguishable from a defect.
     *
     * @param count how many bytes the read needs, never negative
     * @param what  the kind of value being read, for the message
     * @throws ProtocolViolationException if fewer than that many bytes are readable
     */
    private void requireReadable(final int count, final @NotNull String what) {
        final int readable = this.buffer.readableBytes();
        if (readable < count) {
            throw underrun(readable, count, what);
        }
    }

    /**
     * Builds the refusal for a read that found fewer bytes than it needs.
     *
     * <p>The one place {@code AC2004} is reported. Two paths reach it - a fixed-width or bounded read
     * through {@link #requireReadable(int, String)}, and a variable-length integer whose loop stopped
     * for want of a byte - and they share this method rather than each composing the same sentence,
     * so that one code is still built in one place. It returns the exception rather than throwing it
     * so that the caller's {@code throw} keeps its own control flow visible.
     *
     * @param readable how many bytes the buffer actually holds, never negative
     * @param count    how many bytes the read needs, never negative
     * @param what     the kind of value being read, for the message
     * @return the violation to throw
     */
    private static @NotNull ProtocolViolationException underrun(final int readable, final int count,
                                                                final @NotNull String what) {
        return new ProtocolViolationException(Diagnostics.BUFFER_UNDERRUN,
                "The buffer holds " + readable + " readable bytes, but " + what + " needs "
                        + count + ".");
    }

    /**
     * Refuses a maximum that is not a usable bound.
     *
     * <p>A maximum of zero or less is a mistake in the calling code rather than anything a peer did:
     * zero forbids even the empty value and a negative number forbids everything, so neither is a
     * limit anyone meant to write.
     *
     * @param maximum the maximum the caller passed in
     * @param name    the parameter's name, for the message
     * @throws IllegalArgumentException if the maximum is not greater than zero
     */
    private static void requirePositiveLimit(final int maximum, final @NotNull String name) {
        if (maximum <= 0) {
            throw new IllegalArgumentException("A read's " + name
                    + " is the bound on what it will allocate and must be greater than zero, but was "
                    + maximum + ".");
        }
    }
}
