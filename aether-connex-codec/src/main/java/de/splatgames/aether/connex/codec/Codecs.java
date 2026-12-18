package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * The codecs for the values a packet buffer already knows how to read and write.
 *
 * <p>Every entry here is a thin delegation to one pair of methods on
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer}. Nothing is re-encoded, nothing is validated
 * twice and no exception is caught and rethrown, so a value read through a codec is the same value,
 * read the same way and failing the same way, as one read through the buffer directly. The codecs
 * exist so that those reads can be composed, not so that they can behave differently.
 *
 * <h2>Constants and factories, and why they are not all the same shape</h2>
 *
 * <p>A codec that needs no configuration is a constant: it is stateless, so one shared instance
 * serves every connection and no allocation happens when a protocol is defined. A codec that needs a
 * bound is a factory, because the bound differs per field and belongs to the codec rather than to
 * the call that uses it. Building one allocates, which is fine: a codec is built when a packet is
 * registered, not when a packet arrives.
 *
 * <h2>Plain and zig-zag are separate names on purpose</h2>
 *
 * <p>{@link #VAR_INT} and {@link #VAR_INT_ZIG_ZAG} are two encodings, not two settings of one, and
 * the same holds for {@link #VAR_LONG} and {@link #VAR_LONG_ZIG_ZAG}. A single name with a flag
 * would make picking the wrong one a mistake that round-trips perfectly against itself and fails
 * against every other implementation of the protocol, which is the hardest kind of wire bug to find.
 * The buffer already keeps them apart by name for the same reason. {@link #INT} and {@link #LONG}
 * are fixed-width and are a third thing again: four and eight bytes whatever the value.
 *
 * <h2>Boxing</h2>
 *
 * <p>Each of the primitive codecs boxes, once per value, in both directions. {@link Codec} explains
 * why that is unavoidable for a generic interface and when reading the buffer directly is the better
 * answer.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The class has no instances. Every constant and everything a factory returns is immutable and
 * safe to share across threads without coordination.
 *
 * {@snippet lang=java :
 * // Fixed-width, variable-length and zig-zag are three different encodings of an int.
 * Codec<Integer> fixed = Codecs.INT;              // always four bytes
 * Codec<Integer> compact = Codecs.VAR_INT;        // one to three bytes, 0 .. 2097151
 * Codec<Integer> signed = Codecs.VAR_INT_ZIG_ZAG; // one to three bytes, -1048576 .. 1048575
 *
 * // A variable-length codec is handed its maximum once, here, and never at a decode.
 * Codec<String> name = Codecs.string(32);
 * Codec<byte[]> payload = Codecs.byteArray(1024);
 * }
 *
 * @author Erik Pförtner
 * @see Codec
 * @since 0.1.0
 */
public final class Codecs {

    /**
     * A single byte, {@code 1} for {@code true} and {@code 0} for {@code false}. Delegates to
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readBoolean()}, so a byte that is
     * neither is refused with {@code AC2010} rather than decoded as {@code true}.
     */
    public static final Codec<Boolean> BOOLEAN = new BooleanCodec();

    /**
     * One signed byte.
     */
    public static final Codec<Byte> BYTE = new ByteCodec();

    /**
     * Two bytes, big-endian, as a signed 16-bit number.
     */
    public static final Codec<Short> SHORT = new ShortCodec();

    /**
     * Four bytes, big-endian, whatever the value.
     *
     * <p>This is the fixed-width encoding. {@link #VAR_INT} spends one to three bytes instead and
     * gives up the upper part of the range for it; the two are not interchangeable on the wire.
     */
    public static final Codec<Integer> INT = new IntCodec();

    /**
     * Eight bytes, big-endian, whatever the value.
     *
     * <p>This is the fixed-width encoding. {@link #VAR_LONG} spends one to ten bytes instead; the
     * two are not interchangeable on the wire.
     */
    public static final Codec<Long> LONG = new LongCodec();

    /**
     * Four bytes, as an IEEE 754 single-precision value.
     */
    public static final Codec<Float> FLOAT = new FloatCodec();

    /**
     * Eight bytes, as an IEEE 754 double-precision value.
     */
    public static final Codec<Double> DOUBLE = new DoubleCodec();

    /**
     * A plain variable-length {@code int} of one to three bytes, over the range {@code 0} through
     * {@code 2097151}.
     *
     * <p>A negative value has no encoding here and is refused on the encode side, because the reader
     * stops at a third byte rather than accepting the five a negative number would need. Use
     * {@link #VAR_INT_ZIG_ZAG} for a value that may be negative.
     */
    public static final Codec<Integer> VAR_INT = new VarIntCodec();

    /**
     * A zig-zag variable-length {@code int} of one to three bytes, over the range {@code -1048576}
     * through {@code 1048575}.
     *
     * <p>Zig-zag folds the sign into the low bit, so a small negative value stays short at the cost
     * of halving the range in each direction. A value written this way is not readable as a
     * {@link #VAR_INT} and the two must never be confused for one another.
     */
    public static final Codec<Integer> VAR_INT_ZIG_ZAG = new VarIntZigZagCodec();

    /**
     * A plain variable-length {@code long} of one to ten bytes, over the whole range of
     * {@code long}.
     *
     * <p>The bytes carry an unsigned 64-bit number, so a negative value occupies all ten of them.
     * Use {@link #VAR_LONG_ZIG_ZAG} where a small negative value should stay short.
     */
    public static final Codec<Long> VAR_LONG = new VarLongCodec();

    /**
     * A zig-zag variable-length {@code long} of one to ten bytes, over the whole range of
     * {@code long}.
     *
     * <p>A value written this way is not readable as a {@link #VAR_LONG}.
     */
    public static final Codec<Long> VAR_LONG_ZIG_ZAG = new VarLongZigZagCodec();

    /**
     * Returns a codec for a length-prefixed UTF-8 string of at most the given number of encoded
     * bytes.
     *
     * <p>The maximum is bound to the codec here and is compared against the length a peer declares
     * before anything is allocated for it. There is no way to build a string codec without one and
     * no decode that accepts a different one, so the largest string a packet can cost is settled
     * when the packet is defined.
     *
     * <p>The maximum counts encoded bytes, not characters: a string of ASCII fits one character per
     * byte and one outside the Basic Multilingual Plane costs four. It does not bound everything the
     * decode spends, either, because the bytes become a string by way of an intermediate buffer of
     * the same length in characters. Budget a small constant multiple of this number rather than one
     * array.
     *
     * <p>The maximum bounds what a decode accepts and only part of what an encode writes. UTF-8 never
     * spends fewer than one byte per {@code char}, so a value longer than the maximum in {@code char}s
     * is refused with {@link IllegalArgumentException} before anything is encoded - that comparison is
     * sound and free, and it can never reject a value that would actually have fit. It is one-sided:
     * a value that passes it can still spend more than {@code maxBytes} once encoded, because a
     * character outside the Basic Multilingual Plane costs up to four bytes, and the only check that
     * would catch that case costs a second UTF-8 encoding of the value. A value that passes here and
     * is still too long once encoded is written in full and refused by this same codec's own
     * {@link Codec#decode(PacketBuffer)}, which is a packet the peer rejects rather than a packet
     * nobody notices.
     *
     * @param maxBytes the largest number of encoded bytes a decode will accept, greater than zero and
     *                 no larger than what a three-byte length prefix can name
     * @return a codec bound to that maximum
     * @throws IllegalArgumentException if the maximum is not greater than zero, or is larger than a
     *                                  three-byte length prefix can ever declare
     */
    @NotNull
    public static Codec<String> string(final int maxBytes) {
        requireReachableLimit(maxBytes, "maxBytes");
        return new StringCodec(maxBytes);
    }

    /**
     * Returns a codec for a length-prefixed byte array of at most the given length.
     *
     * <p>The maximum is bound to the codec here and is compared against the length a peer declares
     * before the array exists. Allocating first and complaining afterwards has already spent the
     * memory, which is the whole reason the limit is a required part of building this codec rather
     * than an argument to a decode somebody could omit.
     *
     * <p>Unlike {@link #string(int)}, the maximum bounds the encode side exactly rather than only in
     * part: for a byte array, {@code value.length} already <em>is</em> the number of bytes this codec
     * would write, so the check costs nothing beyond the comparison itself and there is no reason to
     * skip it. Encoding an array longer than the maximum is refused here with
     * {@link IllegalArgumentException} rather than written and left for the peer to reject as if it
     * had misbehaved.
     *
     * @param maxLength the largest number of bytes a decode will accept, greater than zero and no
     *                  larger than what a three-byte length prefix can name
     * @return a codec bound to that maximum
     * @throws IllegalArgumentException if the maximum is not greater than zero, or is larger than a
     *                                  three-byte length prefix can ever declare
     */
    @NotNull
    public static Codec<byte[]> byteArray(final int maxLength) {
        requireReachableLimit(maxLength, "maxLength");
        return new ByteArrayCodec(maxLength);
    }

    /**
     * Returns a codec that writes an enum constant as its ordinal and reads it back.
     *
     * <p>This one takes no maximum because the type already is one: the number of constants the enum
     * declares is the bound, and an ordinal outside that range is refused before it indexes anything.
     * A type that declares no constants is accepted here - it is a legal, if useless, enum - and is
     * refused at {@link Codec#decode(PacketBuffer)} instead, with {@code AC2006}, the moment an
     * ordinal is read against
     * it; that diagnostic is reported from exactly one place, on
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readEnum(Class)}, and this factory does not
     * report it a second time under a different exception family.
     *
     * <p>What this factory does refuse at construction is a {@code type} that is not itself an enum
     * type: {@link Class#getEnumConstants()} returns {@code null} rather than an empty array for
     * exactly one case in practice, an enum constant with a body, whose {@code getClass()} reports the
     * anonymous subclass the body compiled into rather than the enum. That is a caller mistake with a
     * fix worth stating, which is why it stays here rather than being folded into the same diagnostic
     * as a genuinely empty enum.
     *
     * <p>An ordinal is positional, so reordering or removing a constant is a wire-breaking change to
     * every protocol that uses this codec. That is a property of the encoding rather than of this
     * method, and it is said here because it is the mistake the convenience invites.
     *
     * @param type the enum type whose constants are carried
     * @param <E>  the enum type
     * @return a codec bound to that type
     * @throws NullPointerException     if the type is {@code null}
     * @throws IllegalArgumentException if the type is not itself an enum type, which is what
     *                                  {@code getClass()} returns for a constant with a body; pass
     *                                  {@link java.lang.Enum#getDeclaringClass()} instead
     */
    @NotNull
    public static <E extends Enum<E>> Codec<E> enumConstant(final @NotNull Class<E> type) {
        Objects.requireNonNull(type, "type");
        final E[] constants = type.getEnumConstants();
        if (constants == null) {
            throw new IllegalArgumentException("An enum codec needs a type that is itself an enum, and "
                    + type.getName() + " is not one. A constant with a body reports such a type from getClass(); "
                    + "pass getDeclaringClass() instead.");
        }
        return new EnumCodec<>(type);
    }

    /**
     * The largest value a plain, three-byte {@code VarInt} length prefix can ever declare.
     *
     * <p>{@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)} and
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readByteArray(int)} read their declared
     * length as a plain {@code VarInt}, and that encoding is refused past its third byte
     * ({@code AC2000}), so no length it carries ever exceeds this value. A maximum above it describes
     * a budget the wire format cannot reach.
     */
    private static final int MAX_LENGTH_PREFIX_VALUE = 2_097_151;

    /**
     * Refuses a maximum that is not a usable bound, at the moment the codec is built rather than at
     * the moment it first reads.
     *
     * <p>Zero forbids even the empty value and a negative number forbids everything, so neither is a
     * limit anyone meant to write. It is the calling code's mistake and not a peer's, which is why it
     * is an {@link IllegalArgumentException} here exactly as it is on the buffer's own reads.
     *
     * @param maximum the maximum the caller passed in
     * @param name    the parameter's name, for the message
     * @throws IllegalArgumentException if the maximum is not greater than zero
     */
    private static void requirePositiveLimit(final int maximum, final @NotNull String name) {
        if (maximum <= 0) {
            throw new IllegalArgumentException("A codec's " + name
                    + " is the bound on what its decode will allocate and must be greater than zero, but was "
                    + maximum + ".");
        }
    }

    /**
     * Refuses a maximum that is either not a usable bound or one the wire format can never reach.
     *
     * <p>The length prefix a bounded decode compares its maximum against is itself a plain
     * {@code VarInt} capped at three bytes, so nothing above {@link #MAX_LENGTH_PREFIX_VALUE} is ever
     * declared by a well-formed frame. A caller asking for more than that is describing a budget the
     * wire format cannot carry, which is exactly the kind of definition-time mistake this check exists
     * to catch before it is discovered as a surprising gap between a documented limit and an enforced
     * one.
     *
     * @param maximum the maximum the caller passed in
     * @param name    the parameter's name, for the message
     * @throws IllegalArgumentException if the maximum is not greater than zero, or exceeds what a
     *                                  three-byte {@code VarInt} length prefix can declare
     */
    private static void requireReachableLimit(final int maximum, final @NotNull String name) {
        requirePositiveLimit(maximum, name);
        if (maximum > MAX_LENGTH_PREFIX_VALUE) {
            throw new IllegalArgumentException("A codec's " + name
                    + " is compared against a length prefix that is a three-byte VarInt and cannot name a value "
                    + "above " + MAX_LENGTH_PREFIX_VALUE + ", but was " + maximum + ".");
        }
    }

    /**
     * Prevents instantiation.
     *
     * <p>A catalog is read, never constructed: every codec here is a constant or a factory on the
     * class itself, so an instance would hold nothing and mean nothing.
     */
    private Codecs() {
    }

    private record BooleanCodec() implements Codec<Boolean> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as {@code 1} for {@code true} and {@code 0} for {@code false}
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Boolean value) {
            buffer.writeBoolean(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value the byte encodes
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if no byte is
         *         readable ({@code AC2004}), or the byte is neither {@code 0} nor {@code 1}
         *         ({@code AC2010})
         */
        @Override
        public @NotNull Boolean decode(final @NotNull PacketBuffer buffer) {
            return buffer.readBoolean();
        }
    }

    private record ByteCodec() implements Codec<Byte> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as one signed byte
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Byte value) {
            buffer.writeByte(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the byte that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if no byte is
         *         readable ({@code AC2004})
         */
        @Override
        public @NotNull Byte decode(final @NotNull PacketBuffer buffer) {
            return buffer.readByte();
        }
    }

    private record ShortCodec() implements Codec<Short> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as two big-endian bytes
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Short value) {
            buffer.writeShort(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if fewer than two
         *         bytes are readable ({@code AC2004})
         */
        @Override
        public @NotNull Short decode(final @NotNull PacketBuffer buffer) {
            return buffer.readShort();
        }
    }

    private record IntCodec() implements Codec<Integer> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as four big-endian bytes whatever the value
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeInt(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if fewer than four
         *         bytes are readable ({@code AC2004})
         */
        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readInt();
        }
    }

    private record LongCodec() implements Codec<Long> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as eight big-endian bytes whatever the value
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Long value) {
            buffer.writeLong(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if fewer than eight
         *         bytes are readable ({@code AC2004})
         */
        @Override
        public @NotNull Long decode(final @NotNull PacketBuffer buffer) {
            return buffer.readLong();
        }
    }

    private record FloatCodec() implements Codec<Float> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as four IEEE 754 single-precision bytes
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Float value) {
            buffer.writeFloat(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if fewer than four
         *         bytes are readable ({@code AC2004})
         */
        @Override
        public @NotNull Float decode(final @NotNull PacketBuffer buffer) {
            return buffer.readFloat();
        }
    }

    private record DoubleCodec() implements Codec<Double> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, as eight IEEE 754 double-precision bytes
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Double value) {
            buffer.writeDouble(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if fewer than eight
         *         bytes are readable ({@code AC2004})
         */
        @Override
        public @NotNull Double decode(final @NotNull PacketBuffer buffer) {
            return buffer.readDouble();
        }
    }

    private record VarIntCodec() implements Codec<Integer> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, in the fewest bytes it needs
         * @throws NullPointerException     if the buffer or the value is {@code null}
         * @throws IllegalArgumentException if the value is negative or above {@code 2097151}, which a
         *                                  plain three-byte encoding cannot carry
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read, never negative
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
         *         reaches a fourth byte ({@code AC2000}), spends more bytes than its value needs
         *         ({@code AC2001}) or runs past the end of the buffer ({@code AC2004})
         */
        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarInt();
        }
    }

    private record VarIntZigZagCodec() implements Codec<Integer> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, with its sign folded into the low bit
         * @throws NullPointerException     if the buffer or the value is {@code null}
         * @throws IllegalArgumentException if the value is outside {@code -1048576} through
         *                                  {@code 1048575}, which a three-byte encoding cannot carry
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarIntZigZag(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
         *         reaches a fourth byte ({@code AC2000}), spends more bytes than its value needs
         *         ({@code AC2001}) or runs past the end of the buffer ({@code AC2004})
         */
        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarIntZigZag();
        }
    }

    private record VarLongCodec() implements Codec<Long> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, in the fewest bytes it needs; a negative value occupies all
         *               ten, because the bytes carry an unsigned 64-bit number
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Long value) {
            buffer.writeVarLong(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
         *         reaches an eleventh byte ({@code AC2000}), carries bits past 64 in its tenth
         *         ({@code AC2002}), spends more bytes than its value needs ({@code AC2001}) or runs past
         *         the end of the buffer ({@code AC2004})
         */
        @Override
        public @NotNull Long decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarLong();
        }
    }

    private record VarLongZigZagCodec() implements Codec<Long> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the value to write, with its sign folded into the low bit
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Long value) {
            buffer.writeVarLongZigZag(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the value that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
         *         reaches an eleventh byte ({@code AC2000}), carries bits past 64 in its tenth
         *         ({@code AC2002}), spends more bytes than its value needs ({@code AC2001}) or runs past
         *         the end of the buffer ({@code AC2004})
         */
        @Override
        public @NotNull Long decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarLongZigZag();
        }
    }

    /**
     * A string codec carrying the maximum it was built with. The maximum is a component rather than
     * a captured local so that the bound a codec enforces is visible in what the codec prints.
     *
     * @param maxBytes the largest number of encoded bytes a decode accepts
     */
    private record StringCodec(int maxBytes) implements Codec<String> {

        /**
         * Refuses a string that cannot possibly fit the maximum before writing anything, and then
         * writes it.
         *
         * <p>UTF-8 never spends fewer than one byte per {@code char}, so a value longer than
         * {@code maxBytes} in {@code char}s can only be longer once encoded. The check is one-sided by
         * design: a value that passes it may still encode to more than {@code maxBytes} and is written
         * in full, which is the exception to the round trip that {@link Codecs#string(int)} documents.
         *
         * @param buffer the buffer to write into
         * @param value  the string to write, length-prefixed and encoded as UTF-8
         * @throws NullPointerException     if the buffer or the value is {@code null}
         * @throws IllegalArgumentException if the string is longer than the maximum in {@code char}s, or
         *                                  is not well-formed UTF-16
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull String value) {
            if (value.length() > this.maxBytes) {
                throw new IllegalArgumentException("A string of " + value.length() + " characters cannot encode "
                        + "within " + this.maxBytes + " bytes: UTF-8 spends at least one byte per character, so "
                        + "the encoded form can only be longer.");
            }
            buffer.writeString(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the string that was read
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the declared
         *         length exceeds this codec's maximum ({@code AC2003}), the buffer holds fewer bytes than
         *         were declared ({@code AC2004}), the bytes are not well-formed UTF-8 ({@code AC2005}) or
         *         the length prefix is itself malformed ({@code AC2000}, {@code AC2001})
         */
        @Override
        public @NotNull String decode(final @NotNull PacketBuffer buffer) {
            return buffer.readString(this.maxBytes);
        }
    }

    /**
     * A byte array codec carrying the maximum it was built with.
     *
     * @param maxLength the largest number of bytes a decode accepts
     */
    private record ByteArrayCodec(int maxLength) implements Codec<byte[]> {

        /**
         * Refuses an array longer than the maximum before writing anything, and then writes it.
         *
         * <p>Unlike {@link StringCodec}, this check is exact: {@code value.length} already is the number
         * of bytes that would be written, so an array the decode side would refuse never reaches the
         * wire.
         *
         * @param buffer the buffer to write into
         * @param value  the bytes to write, length-prefixed
         * @throws NullPointerException     if the buffer or the value is {@code null}
         * @throws IllegalArgumentException if the array is longer than the maximum
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final byte @NotNull [] value) {
            if (value.length > this.maxLength) {
                throw new IllegalArgumentException("A byte array of " + value.length + " bytes cannot encode "
                        + "within " + this.maxLength + " bytes.");
            }
            buffer.writeByteArray(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the bytes that were read, in a fresh array the caller owns
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the declared
         *         length exceeds this codec's maximum ({@code AC2003}), the buffer holds fewer bytes than
         *         were declared ({@code AC2004}) or the length prefix is itself malformed
         *         ({@code AC2000}, {@code AC2001})
         */
        @Override
        public byte @NotNull [] decode(final @NotNull PacketBuffer buffer) {
            return buffer.readByteArray(this.maxLength);
        }
    }

    /**
     * An enum codec carrying the type whose constants it reads.
     *
     * @param type the enum type
     * @param <E>  the enum type
     */
    private record EnumCodec<E extends Enum<E>>(@NotNull Class<E> type) implements Codec<E> {

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to write into
         * @param value  the constant to write, as its ordinal
         * @throws NullPointerException if the buffer or the value is {@code null}
         */
        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull E value) {
            buffer.writeEnum(value);
        }

        /**
         * {@inheritDoc}
         *
         * @param buffer the buffer to read from
         * @return the constant the ordinal names
         * @throws NullPointerException if the buffer is {@code null}
         * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the ordinal
         *         names no constant of this codec's type, which includes every ordinal read against a
         *         type that declares none ({@code AC2006}), or the ordinal is itself malformed
         *         ({@code AC2000}, {@code AC2001}, {@code AC2004})
         */
        @Override
        public @NotNull E decode(final @NotNull PacketBuffer buffer) {
            return buffer.readEnum(this.type);
        }
    }
}
