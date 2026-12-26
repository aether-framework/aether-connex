package de.splatgames.aether.connex.api.annotation;

import org.jetbrains.annotations.NotNull;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * How a repeated field is written onto a buffer and read back off it: a count, then that many
 * elements, with a maximum stated for the count and for every element that takes a length of its
 * own off the wire.
 *
 * <p>This is {@link Wire} one level out, and it splits the same three ways for the same reason.
 * {@code Element} itself covers a repetition whose elements cost what their form costs - a
 * fixed-width number, a variable-length integer, a boolean, an enum ordinal - and names that form
 * through {@link #of()}. {@link Texts} and {@link ByteArrays} cover the two element shapes that
 * take a length off the wire, and each of them requires the maximum that length is checked against
 * alongside the maximum the count is checked against.
 *
 * <h2>One maximum per level, and no level derives another's</h2>
 *
 * <p>A repeated field has two levels and they are two independent numbers. The count arrives as a
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarInt()} and decides how many
 * times the element read runs; each element of a {@link Texts} field arrives as a
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)} and decides how much
 * one of those runs allocates. Neither number can be computed from the other, and a single outer
 * maximum would bound one of them while leaving the other unbounded - the same unbounded read this
 * framework refuses to offer by hand, one level further in. So every element of every annotation
 * type here is mandatory and none has a default: a field that leaves out the count's maximum, the
 * element's maximum or the element's form does not compile, and {@code javac} says so at the
 * declaration before any annotation processor has run.
 *
 * <p>What that mechanism proves is that a maximum was <em>stated</em>, which is not the same as
 * usable, exactly as it is for {@link Wire.Text#maxBytes()}. The count arrives as
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readVarInt()}, so no
 * {@link #maxElements()} above {@code 2097151} can ever be reached: a value past that ceiling is a
 * maximum the read can never fail to satisfy, which makes the mandatory annotation satisfied
 * unconditionally rather than checked. An annotation element carries no numeric range, so
 * {@code @Element.Texts(maxElements = Integer.MAX_VALUE, maxBytes = -1)} compiles here. The
 * annotation processor in {@code aether-connex-apt} refuses both numbers with {@code AC5002} at the
 * field; a build without that processor on its processor path refuses them nowhere.
 *
 * <h2>What this family cannot express, and the level this row chose to stop at</h2>
 *
 * <p>Java forbids a cyclic annotation type: an element may not return its own type, an array of its
 * own type, or the type of a second annotation that leads back to it, and {@code javac} refuses all
 * three with {@code type of element is cyclic}. That is a language limit rather than a decision made
 * here, and it is absolute - no family built from annotation types can ever express the
 * self-referential composition {@code de.splatgames.aether.connex.codec.CodecCombinators} supports,
 * or reach its depth of 64, because both require a type to name itself somewhere along the chain.
 *
 * <p>What is <em>not</em> a language limit is stopping at one level of repetition. A second, distinct
 * level is an ordinary, non-cyclic annotation type - a {@code Lists} annotation whose {@code of()}
 * names a {@link Texts} instance compiles today, because {@code Lists} and {@code Texts} are two
 * different types and neither refers back to the other. This family reaches exactly one level
 * because that is what this row declared, not because Java stops it there; reaching further means
 * declaring another type, the same way this row declared {@link Texts} and {@link ByteArrays} next
 * to the plain form. A field past what is declared today - a list of lists, a map, an optional, a
 * nested record - carries no annotation from this package, and its codec is written by hand against
 * {@code de.splatgames.aether.connex.codec.CodecCombinators}, which is what such a field needs until
 * a further type closes that gap.
 *
 * <h2>What this family does not check</h2>
 *
 * <p>Nothing here pairs a shape with a Java type. A {@link Texts} field stating both its maximums
 * compiles on a {@code String} field, which is a repetition claimed for a field that has none, and
 * it compiles on a {@code List<List<String>>} field, where it bounds the outer count and each
 * innermost string and leaves the inner list's own count unstated - half a bound, reading as a
 * bound. Nor does anything here stop two annotations from this package landing on the same field,
 * each naming a read of its own. None of them is checked here; the annotation processor in
 * {@code aether-connex-apt} checks all of them where it generates the codec, with {@code AC5003} for
 * a repetition that does not match the field and {@code AC5001} for a second annotation.
 *
 * <p>What this surface does guarantee, and the whole of what it guarantees, is narrower and it is
 * the direction that carries the safety: <strong>every level of the shape an annotation here names
 * carries its own mandatory maximum.</strong> There is no arrangement of these annotations in which
 * a length arrives off the wire with no maximum beside it - the compiler refuses the declaration
 * before that arrangement exists. Whether the number stated is one the read can ever reach, and
 * whether it is small enough to be worth stating, is a question this file does not answer:
 * {@code javac} enforces presence, and the range - greater than zero, no higher than the reachable
 * {@code VarInt} ceiling above - is refused by an annotation processor, not by this file.
 * {@link #of()} opens no hole in either: it is typed as {@link Wire.Encoding}, every constant of
 * which names a read taking no maximum, so no value of it can name an element that takes a length
 * off the wire.
 *
 * <h2>Retention</h2>
 *
 * <p>{@link RetentionPolicy#SOURCE}, as everything in this package is. A processor reads these off
 * the source during a compilation round and nothing needs them afterwards, so they reach no class
 * file, no reflective lookup and no compiled packet. Written on a record component, each of them is
 * visible twice for one declared field, for the reason {@link Wire} documents.
 *
 * {@snippet lang=java :
 * public record Roster(
 *         @Element.Texts(maxElements = 8, maxBytes = 16) List<String> names,
 *         @Element(maxElements = 64, of = Wire.Encoding.VAR_INT) List<Integer> entityIds,
 *         @Element.ByteArrays(maxElements = 4, maxLength = 1024) List<byte[]> signatures) {
 * }
 *
 * // This one does not compile: javac refuses the declaration for the missing count maximum, so a
 * // field bounding each name while letting a peer choose how many names arrive never reaches a
 * // processor at all.
 * public record BadRoster(@Element.Texts(maxBytes = 16) List<String> names) {
 * }
 * }
 *
 * @author Erik Pförtner
 * @see Wire
 * @since 0.1.0
 */
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
public @interface Element {

    /**
     * The largest number of elements a read of this field will accept.
     *
     * <p>There is no default and there will not be one. The count is the first thing a peer gets to
     * choose about this field and it multiplies whatever each element costs, so a field that does
     * not say how many elements it is willing to read does not compile.
     *
     * @return the largest number of elements this field accepts
     */
    int maxElements();

    /**
     * The form each element of this field takes on the wire.
     *
     * <p>Mandatory, for the reason {@link Wire#value()} gives: three forms produce an {@code int}
     * and three more produce a {@code long}, so inferring one from the element type would make the
     * encoding a guess. Every constant of {@link Wire.Encoding} names a read that takes no maximum,
     * which is what makes {@link #maxElements()} the only number this shape needs; an element that
     * takes a length off the wire is not one of them and is {@link Texts} or {@link ByteArrays}
     * instead.
     *
     * @return the form every element of this field is written in and read back from
     */
    @NotNull Wire.Encoding of();

    /**
     * A repeated length-prefixed UTF-8 string: at most {@link #maxElements()} of them, each of at
     * most {@link #maxBytes()} encoded bytes.
     *
     * <p>Read as a count followed by that many calls of
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)}, each comparing
     * its declared length against {@link #maxBytes()} before any array exists. The two maximums
     * bound different things, and {@link #maxElements()} is the dominant term rather than a factor
     * in a product: every element retained also costs a fixed overhead - an array slot, a
     * {@code String} header, its own {@code byte[]} - of roughly forty bytes that neither number
     * states by itself. A field stating a hundred thousand elements against a one-byte
     * {@link #maxBytes()} retains on the order of four megabytes for about a hundred kilobytes of
     * wire, some forty times the product of the two maximums, and that ratio grows as
     * {@link #maxBytes()} shrinks. The product of the two maximums is a lower bound on what this
     * field can be made to hold, never the figure to budget against.
     *
     * {@snippet lang=java :
     * public record Tags(@Element.Texts(maxElements = 8, maxBytes = 16) List<String> tags) {
     * }
     * }
     *
     * @author Erik Pförtner
     * @see ByteArrays
     * @since 0.1.0
     */
    @Documented
    @Retention(RetentionPolicy.SOURCE)
    @Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
    @interface Texts {

        /**
         * The largest number of strings a read of this field will accept.
         *
         * <p>There is no default, for the reason {@link Element#maxElements()} gives: an omitted
         * count maximum is a compile error rather than a repetition a peer gets to size.
         *
         * @return the largest number of strings this field accepts
         */
        int maxElements();

        /**
         * The largest number of encoded UTF-8 bytes each string of this field may carry.
         *
         * <p>There is no default, and it is not derived from {@link #maxElements()} in either
         * direction. A count bounding a string, or a string bounding a count, would be a number
         * nobody chose standing in for one somebody had to.
         *
         * @return the largest number of encoded bytes one string of this field accepts
         */
        int maxBytes();
    }

    /**
     * A repeated length-prefixed byte array: at most {@link #maxElements()} of them, each of at
     * most {@link #maxLength()} bytes.
     *
     * <p>Read as a count followed by that many calls of
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readByteArray(int)}, each
     * comparing its declared length against {@link #maxLength()} before the array is created.
     * Allocating first and complaining afterwards has already spent the memory, and that ordering
     * is the reason both maximums have to be here rather than in whatever inspects the value later.
     *
     * {@snippet lang=java :
     * public record Chunks(
     *         @Element.ByteArrays(maxElements = 4, maxLength = 1024) List<byte[]> chunks) {
     * }
     * }
     *
     * @author Erik Pförtner
     * @see Texts
     * @since 0.1.0
     */
    @Documented
    @Retention(RetentionPolicy.SOURCE)
    @Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
    @interface ByteArrays {

        /**
         * The largest number of byte arrays a read of this field will accept.
         *
         * <p>There is no default, for the reason {@link Element#maxElements()} gives: an omitted
         * count maximum is a compile error rather than a repetition a peer gets to size.
         *
         * @return the largest number of byte arrays this field accepts
         */
        int maxElements();

        /**
         * The largest number of bytes each array of this field may carry.
         *
         * <p>There is no default, and it is not derived from {@link #maxElements()} in either
         * direction, for the reason {@link Texts#maxBytes()} gives.
         *
         * @return the largest number of bytes one array of this field accepts
         */
        int maxLength();
    }
}
