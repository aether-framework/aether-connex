package de.splatgames.aether.connex.api.annotation;

import org.jetbrains.annotations.NotNull;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * How one field of a packet is written onto a buffer and read back off it.
 *
 * <p>Three annotation types live on this one, and which of them a field carries is decided by what
 * the field costs to read rather than by what its Java type is. {@code Wire} itself covers every
 * shape whose cost is settled by its form alone - a boolean, a fixed-width number, a
 * variable-length integer, an enum constant - and names that form explicitly. {@link Text} and
 * {@link Bytes} cover the two shapes that take a length off the wire, and each of them requires the
 * maximum that length is checked against. All three describe one value; a field carrying many of
 * them is {@link Element}.
 *
 * <h2>The maximum is an element with no default</h2>
 *
 * <p>{@link Text#maxBytes()} and {@link Bytes#maxLength()} have no default value, so a field that
 * omits one does not compile. {@code javac} refuses the declaration itself, saying that
 * {@code @Wire.Text} is missing a default value for the element {@code maxBytes}, at the field and
 * before any annotation processor has run. A default meaning "no bound" would be the unlimited read
 * this framework does not offer by hand, arriving in generated form instead: the length prefix of a
 * string is attacker-controlled input driving an allocation, and a generated read is no less
 * reachable from a network than a hand-written one.
 *
 * <p>What the mechanism proves is that a maximum was <em>stated</em>, which is not the same as
 * usable. A limit travels the wire as a three-byte {@code VarInt} length prefix, so
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)} refuses a maximum
 * that is not greater than zero and no maximum above {@code 2097151} can ever be reached. An
 * annotation element carries no numeric range, so {@code @Wire.Text(maxBytes = -1)} compiles here.
 * The annotation processor in {@code aether-connex-apt} is where such a value is refused: it reports
 * {@code AC5002} at the field for a maximum outside {@code 1} to {@code 2097151}. A build without that
 * processor on its processor path refuses it nowhere.
 *
 * <h2>The form is named, never inferred</h2>
 *
 * <p>{@code int} is the Java type of a fixed 32-bit field, of a {@code VarInt} field and of a
 * zig-zag {@code VarInt} field alike, and {@code long} of three more. Choosing between them from
 * the field's Java type would make the encoding a guess, and a wrong guess produces a peer reading
 * a different number out of the same bytes rather than an error anyone sees. So {@link #value()}
 * has no default either, and every field says which form it is in.
 *
 * <h2>A composed field carries {@code Element}, or nothing from this package</h2>
 *
 * <p>A list, a map, an optional or a nested record needs one maximum per level, and no level's can
 * be derived from another: a {@code List<String>} needs the list's own element count and each
 * string's own byte count, independently. None of the three types on this one can say that, and a
 * single outer maximum would bound the list while leaving each string unbounded - the same
 * unbounded read, one level further in. A field that repeats one of the shapes described here
 * states both numbers through {@link Element}, which splits the same three ways as this type and
 * requires a maximum at each of its two levels.
 *
 * <p>A shape past that one level of repetition - a list of lists, a map, an optional, a nested
 * record - <strong>must not</strong> carry an annotation from this package today, and its codec is
 * written by hand against {@code de.splatgames.aether.connex.codec.CodecCombinators}, which is what
 * such a field needs until a further annotation type closes the gap. {@link Element} explains what
 * is and is not a language limit here: Java forbids only a cyclic annotation type, so this family
 * could reach a further level by declaring another type, and stopping at one level is this row's
 * own choice rather than something Java refused. Which type a field carries is a convention this
 * package states rather than one it enforces: nothing refuses {@code @Wire.Text} written on a
 * {@code List<String>} field, which bounds each string and leaves the list's own element count
 * unstated.
 *
 * <h2>What these annotations do not check</h2>
 *
 * <p>Nothing here pairs a form with a Java type: {@code @Wire(Wire.Encoding.DOUBLE)} on a
 * {@code String} field compiles, and so does {@link Text} on an {@code int}. An annotation type has
 * no way to constrain what it is written on beyond {@link Target}, so that pairing is checked by the
 * annotation processor in {@code aether-connex-apt}, which generates the codec. Nor does anything here
 * stop more than one annotation from this package
 * landing on the same field, or an encoding whose read cannot decode the field's declared type -
 * {@code @Wire(Wire.Encoding.INT) @Wire.Text(maxBytes = 16) String username} compiles, naming two
 * mutually exclusive reads with no rule here saying which one wins.
 *
 * <p>What this surface does guarantee, and the only thing it guarantees, is narrower than any of
 * that: <strong>no element naming a bounded read lacks a mandatory maximum.</strong> That is a
 * statement about the read an annotation names, never about the field it was written on, and the
 * difference is where every counterexample lives, and the two counterexamples below are two
 * different defects rather than one. {@link Text} carries no restriction to {@code String}, so it
 * compiles on a {@code List<String>} field and bounds only the string, leaving the list's own
 * element count unstated - one level of the shape with no annotation speaking for it, which is
 * still a maximum stated at the wrong level rather than a missing one. {@link #value()} chosen for
 * a variable-length shape such as {@code String} is not that: {@code Wire.Encoding.INT} names a
 * read of {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readInt()}, which produces an
 * {@code int} and can never produce the field's declared {@code String}, so the read named cannot
 * decode the type it was written on at all - a mismatch between the read and the field, not a
 * missing maximum, and not an unstated level either, since {@code Wire.Encoding.INT} names a read
 * that takes no maximum in the first place. None of them is checked here. The annotation processor
 * in {@code aether-connex-apt} checks all of them where it generates the codec, at the field and with
 * a number: {@code AC5000} for a read that cannot produce the field's type, {@code AC5001} for more
 * than one annotation on one field, {@code AC5002} for a maximum out of range and {@code AC5003} for
 * a repetition that does not match.
 *
 * <h2>What the processor generates, and what stays handwritten</h2>
 *
 * <p>The processor generates only the read half of a codec: a class named after the packet with
 * {@code Codec} appended, holding the phase and direction from {@link PacketType} and a
 * {@code codec()} that reads the fields in the order the record declares them. The packet's own
 * {@code write} stays handwritten, and nothing compares it with these annotations: two fields written
 * in the wrong order arrive with their values swapped and no message. A round-trip test catches that,
 * for example with {@code CodecProperties} in {@code aether-connex-testkit}. The line in the
 * {@code PacketRegistry} that registers the packet stays handwritten as well.
 *
 * <h2>Retention</h2>
 *
 * <p>{@link RetentionPolicy#SOURCE}. An annotation processor reads these off the source during a
 * compilation round and nothing needs them afterwards, so they reach no class file, no reflective
 * lookup and no compiled packet.
 *
 * {@snippet lang=java :
 * public record LoginRequest(
 *         @Wire.Text(maxBytes = 16) String username,
 *         @Wire(Wire.Encoding.VAR_INT) int protocolVersion,
 *         @Wire.Bytes(maxLength = 512) byte[] clientToken,
 *         @Wire(Wire.Encoding.BOOLEAN) boolean wantsCompression) {
 * }
 *
 * // This one does not compile: javac refuses the declaration for the missing maximum, and the
 * // field never reaches a processor at all.
 * public record BadRequest(@Wire.Text String username) {
 * }
 * }
 *
 * <h2>A record component carries this mirror twice</h2>
 *
 * <p>{@link ElementType#RECORD_COMPONENT} and {@link ElementType#FIELD} are both named here because
 * a record component needs the annotation reachable from either kind of element depending on how a
 * reader walks the tree. The consequence is verified rather than assumed: written on a record
 * component, the same {@code Wire} mirror is visible both on the {@code RECORD_COMPONENT} and on the
 * synthesized {@code FIELD} it produces. Code walking
 * {@code javax.lang.model.element.Element.getEnclosedElements()} - the processing model's element,
 * not {@link Element} in this package - and reading this annotation off every element it finds sees
 * it twice for one declared field and emits the read twice unless it filters by
 * {@link javax.lang.model.element.ElementKind}.
 *
 * @author Erik Pförtner
 * @see Element
 * @see PacketType
 * @since 0.1.0
 */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface Wire {

    /**
     * The form this field takes on the wire.
     *
     * <p>Mandatory, because the Java type does not decide it: three forms produce an {@code int}
     * and three more produce a {@code long}, and picking one of them for a developer is the wire
     * bug that surfaces as a peer decoding a different value rather than as a failure.
     *
     * @return the form this field is written in and read back from
     */
    @NotNull Encoding value();

    /**
     * The forms a field can take when nothing about it has to be bounded.
     *
     * <p>Every constant here names exactly one read on
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer}, and every read it names takes no
     * maximum: the cost is fixed by the form itself, by the three-byte ceiling a variable-length
     * integer's own grammar imposes, or by the number of constants an enum type declares. A shape
     * that does take a length off the wire is not in this enum and cannot be: it is
     * {@link Text} or {@link Bytes}, which is where the maximum is required.
     *
     * {@snippet lang=java :
     * @Wire(Wire.Encoding.VAR_INT) int entityId;
     * @Wire(Wire.Encoding.VAR_INT_ZIG_ZAG) int temperature;
     * @Wire(Wire.Encoding.ENUM_ORDINAL) ChatMode chatMode;
     * }
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    enum Encoding {

        /**
         * One byte, {@code 1} for {@code true} and {@code 0} for {@code false}, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readBoolean()}. Any other byte
         * is refused rather than treated as {@code true}, so the encoding has exactly two
         * spellings.
         */
        BOOLEAN,

        /**
         * One signed byte, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readByte()}.
         */
        BYTE,

        /**
         * Two bytes, big-endian, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readShort()}.
         */
        SHORT,

        /**
         * Four bytes, big-endian, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readInt()}. Costs four bytes
         * whatever the value is, which is what makes it the right form for a field that is large
         * as often as it is small.
         */
        INT,

        /**
         * Eight bytes, big-endian, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readLong()}.
         */
        LONG,

        /**
         * Four bytes in IEEE 754 single precision, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readFloat()}.
         */
        FLOAT,

        /**
         * Eight bytes in IEEE 754 double precision, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readDouble()}.
         */
        DOUBLE,

        /**
         * One to three bytes, seven payload bits each, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarInt()}. The read refuses
         * a fourth continuation byte, so the value this form can carry spans {@code 0} through
         * {@code 2097151} rather than the full range of {@code int}, and
         * {@code PacketBuffer#writeVarInt} throws for any negative value - there is no encoding of a
         * negative number in this form at all. Use {@link #VAR_INT_ZIG_ZAG} for a field that may be
         * negative.
         */
        VAR_INT,

        /**
         * A {@code VarInt} over the zig-zag transform of the value, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarIntZigZag()}. The same
         * one-to-three-byte grammar as {@link #VAR_INT} carries the zig-zag transform of the value
         * rather than the value itself, which is what lets a negative number encode at all and is
         * also what bounds it: this form spans {@code -1048576} through {@code 1048575}, an eighth
         * of the range of {@code int}, and nothing wider reaches the wire through it.
         */
        VAR_INT_ZIG_ZAG,

        /**
         * One to ten bytes, seven payload bits each, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarLong()}.
         */
        VAR_LONG,

        /**
         * A {@code VarLong} over the zig-zag transform of the value, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarLongZigZag()}. Unlike
         * {@link #VAR_INT_ZIG_ZAG}, this form genuinely spans the full range of {@code long}, so a
         * field of this form has no narrower bound than its own Java type already states.
         */
        VAR_LONG_ZIG_ZAG,

        /**
         * The ordinal of an enum constant as a {@code VarInt}, read by
         * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readEnum(java.lang.Class)}.
         *
         * <p>No maximum belongs beside it because the type already is one: an ordinal naming no
         * constant of the field's own enum type is refused before it indexes anything. The cost of
         * this form is that an ordinal is positional, so reordering the constants of that enum is a
         * wire-breaking change.
         */
        ENUM_ORDINAL
    }

    /**
     * A length-prefixed UTF-8 string, of at most {@link #maxBytes()} encoded bytes.
     *
     * <p>Read by {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)}, which
     * compares the declared length against the maximum before any array exists. The maximum bounds
     * the encoded bytes rather than the characters, and the read spends a small constant multiple
     * of it while decoding, so a field sizing its exposure budgets for that multiple rather than for
     * one array.
     *
     * {@snippet lang=java :
     * public record Chat(@Wire.Text(maxBytes = 256) String message) {
     * }
     * }
     *
     * @author Erik Pförtner
     * @see Bytes
     * @since 0.1.0
     */
    @Documented
    @Retention(RetentionPolicy.SOURCE)
    @Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
    @interface Text {

        /**
         * The largest number of encoded UTF-8 bytes a read of this field will accept.
         *
         * <p>There is no default and there will not be one. A field that does not say how much of a
         * peer's message it is willing to allocate for does not compile, which is the whole
         * mechanism: a sentinel standing in for "unlimited" would compile and would be the
         * unbounded read this framework refuses to offer.
         *
         * @return the largest number of encoded bytes this field accepts
         */
        int maxBytes();
    }

    /**
     * A length-prefixed byte array, of at most {@link #maxLength()} bytes.
     *
     * <p>Read by {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readByteArray(int)},
     * which compares the declared length against the maximum before the array is created.
     * Allocating first and complaining afterwards has already spent the memory, and that ordering is
     * the reason the maximum has to be here rather than in whatever inspects the value later.
     *
     * {@snippet lang=java :
     * public record Handshake(@Wire.Bytes(maxLength = 1024) byte[] challenge) {
     * }
     * }
     *
     * @author Erik Pförtner
     * @see Text
     * @since 0.1.0
     */
    @Documented
    @Retention(RetentionPolicy.SOURCE)
    @Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
    @interface Bytes {

        /**
         * The largest number of bytes a read of this field will accept.
         *
         * <p>There is no default, for the reason {@link Text#maxBytes()} gives: an omitted maximum
         * is a compile error rather than an allocation a peer gets to size.
         *
         * @return the largest number of bytes this field accepts
         */
        int maxLength();
    }
}
