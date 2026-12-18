package de.splatgames.aether.connex.migration;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The neutral, tree-shaped form a packet takes while it is being migrated between protocol versions.
 *
 * <p>A packet only ever takes this shape when the two versions on a connection disagree about it.
 * Where they agree it is decoded straight into its own type and no node here is built at all, so
 * this form is what a version mismatch costs rather than what a packet costs.
 *
 * <h2>The wire form travels with the value</h2>
 *
 * <p>The wire format is not self-describing, and a decoded Java value alone cannot say how it was
 * written. {@link WireForm#INT}, {@link WireForm#VAR_INT} and {@link WireForm#VAR_INT_ZIG_ZAG} all
 * decode to a Java {@code int}, and the zig-zag transform means one decoded value writes different
 * bytes under each of them; {@link WireForm#LONG}, {@link WireForm#VAR_LONG} and
 * {@link WireForm#VAR_LONG_ZIG_ZAG} do the same to a {@code long}. A node holding only the value
 * could not be written back the way it was read, so every {@link Leaf} carries its {@link WireForm}
 * too - as a component where one Java type spans several forms, and as its own type where it does
 * not.
 *
 * <h2>Where a maximum comes from</h2>
 *
 * <p>Two shapes take their length off the wire, and both carry the maximum that bounds it:
 * {@link Text} carries {@code maxBytes} and {@link Bytes} carries {@code maxLength}. That number is
 * not this type's to choose. It comes from the field's own declaration - the same maximum
 * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)} demands of the read
 * that produced the node, which is what
 * {@link de.splatgames.aether.connex.api.annotation.Wire.Text} states on an annotated field - and it
 * travels on the node so that the read reconstructing the field is bounded by exactly the number the
 * read that produced it was. There is no factory here that omits it and no value of it that means
 * unlimited: a migration that had to invent a maximum would be the unbounded read one layer up. A
 * node cannot be built holding a value longer than its own maximum either, so a migrator cannot
 * widen a field past what the destination is willing to read.
 *
 * <h2>Nothing here holds a buffer</h2>
 *
 * <p>No node holds an {@code io.netty.buffer.ByteBuf}, a slice of one or a view onto one. Every read
 * on a {@link de.splatgames.aether.connex.api.buffer.PacketBuffer} hands back a plain Java value or a
 * fresh array, and {@link Bytes} copies that array again on the way in and on the way out, so a tree
 * owns nothing that has to be released and outlives the buffer it was read from. That is worth more
 * than it looks: an unpooled heap buffer is invisible to Netty's leak detector at every level, so a
 * tree retaining one would hide a leak rather than report it.
 *
 * <h2>A tree is bounded in depth, not only in width</h2>
 *
 * <p>No read on this type is recursive: each one reads exactly one leaf, and a {@link Fields} node is
 * assembled from children the caller already holds. That makes this type's own reads unable to turn a
 * few kilobytes of peer bytes into unbounded recursion by themselves - but the property that matters is
 * broader than that one path. {@link Fields#depth()} is a property of the tree itself, not of how the
 * tree came to exist, and a migrator that maps a peer-supplied structure onto nested groups one level
 * at a time (an adapter over a third-party tree model, say) makes that depth a property of the bytes a
 * peer sent, with no nested read off a {@link PacketBuffer} ever appearing anywhere in the chain. A
 * {@link StackOverflowError} reached that way is an {@link Error} arriving from the network, which is
 * neither family of protocol failure, so every {@link Fields} node refuses to be built past
 * {@link #MAX_TREE_DEPTH} levels deep with {@link Diagnostics#TREE_DEPTH_EXCEEDS_LIMIT}, computed once
 * when it is constructed from the depth its immediate children already carry.
 *
 * <h2>Composed shapes are what {@link Fields} already expresses</h2>
 *
 * <p>This type adds no framing of its own beyond {@link Fields}: a count-prefixed list of some element
 * shape is a {@link WireForm#VAR_INT} leaf naming the count, followed by that many leaves or groups in
 * turn, exactly as {@link Fields} already writes any run of children one after another. Nothing further
 * is needed to express it, and nothing further is provided - a shape with its own framing on the wire
 * would be a new leaf form, not a new composite.
 *
 * <h2>Split invariance does not apply here</h2>
 *
 * <p>Every read in this type takes a whole {@link PacketBuffer}, never a fragment of one, so there is
 * no split for a node to be invariant under. Reassembling a frame out of whatever arrived over the wire
 * is the frame decoder's job, one layer below this type, and a {@link PacketBuffer} handed to a read
 * here has already been made whole by the time it arrives.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every node is immutable and safe to share between threads. {@link Bytes} copies its array both
 * on the way in and on the way out, so neither the array a caller passed in nor the array it is
 * handed back can be changed underneath the node.
 *
 * {@snippet lang=java :
 * // The field shapes come from the packet's own declaration. The bytes never carry them.
 * PacketBuffer incoming = PacketBuffer.wrapping(frame);
 * PacketTree tree = new PacketTree.Fields(List.of(
 *         new PacketTree.NamedField("name", PacketTree.readString(incoming, 96)),
 *         new PacketTree.NamedField("entityId", PacketTree.readVarInt(incoming)),
 *         new PacketTree.NamedField("temperature", PacketTree.readVarIntZigZag(incoming))));
 *
 * if (migrator.supports(MigrationDirection.FORWARD)) {
 *     PacketTree migrated = migrator.migrate(tree, MigrationDirection.FORWARD);
 *
 *     // entityId is written back as a plain VarInt and temperature as a zig-zag one, because each
 *     // node still knows which of them it came off the wire as.
 *     migrated.write(PacketBuffer.wrapping(outgoing));
 * }
 * }
 *
 * @author Erik Pförtner
 * @see PacketMigrator
 * @see WireForm
 * @since 0.1.0
 */
public sealed interface PacketTree extends Writable permits PacketTree.Leaf, PacketTree.Fields {

    /**
     * The largest maximum a length-bearing node accepts, {@code 2097151}.
     *
     * <p>A string and a byte array are both written behind a variable-length length prefix that spans
     * three bytes at most, so no longer value can reach the wire at all. A maximum above this one
     * could never refuse anything, which makes it the "unlimited" value this type does not have; it
     * is refused where it is passed instead.
     */
    int MAX_LENGTH_PREFIX_VALUE = 2_097_151;

    /**
     * The deepest a {@link Fields} node may nest another one inside it, {@code 64}.
     *
     * <p>This is this type's own ceiling, independently declared and measured against this type's own
     * failure rather than reused from {@code aether-connex-codec}'s {@code CodecCombinators} - a
     * module this one does not and must not depend on. Building a chain of nested single-field groups
     * and calling {@link #write(PacketBuffer)} on it overflows the stack at a depth of 20&#160;000,
     * measured stably across repeated runs because writing recurses exactly one
     * {@link Fields#write(PacketBuffer)} call per level. Calling the generated {@code hashCode()} on the
     * same shape overflows sooner and less predictably - in the low thousands on this machine, moving
     * from run to run because {@code hashCode()} and {@code equals(Object)} additionally recurse into
     * {@link List}'s own generated support, and how many stack frames that spends depends on how much
     * of it the JIT has already compiled. {@code 64} stays comfortably below either figure, including
     * the least favorable one observed, while remaining far deeper than any packet shape in this
     * repository nests fields by hand.
     */
    int MAX_TREE_DEPTH = 64;

    /**
     * Returns how many {@link Fields} levels this node nests inside, counting itself.
     *
     * <p>A leaf never composes anything and always reports {@code 0}. A {@link Fields} node reports
     * one more than the deepest of its own immediate children, or {@code 1} if it holds none - the
     * group itself is always one level, whatever it holds. Every node computes and stores this once,
     * when it is built, so asking a child for its depth while building its parent costs one field read
     * rather than a walk of the child's own subtree.
     *
     * @return the depth, {@code 0} for every leaf and at least {@code 1} for every {@link Fields} node
     */
    int depth();

    /**
     * Reads one boolean and returns it as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#BOOLEAN}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the buffer
     *                              holds no readable byte or the byte is neither {@code 0} nor
     *                              {@code 1}
     */
    static @NotNull Bool readBoolean(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Bool(buffer.readBoolean());
    }

    /**
     * Reads one signed byte and returns it as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#BYTE}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the buffer
     *                              holds no readable byte
     */
    static @NotNull Int8 readByte(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int8(buffer.readByte());
    }

    /**
     * Reads two bytes as a signed big-endian {@code short} and returns them as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#SHORT}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the buffer
     *                              holds fewer than two readable bytes
     */
    static @NotNull Int16 readShort(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int16(buffer.readShort());
    }

    /**
     * Reads four bytes as a signed big-endian {@code int} and returns them as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#INT}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the buffer
     *                              holds fewer than four readable bytes
     */
    static @NotNull Int32 readInt(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int32(WireForm.INT, buffer.readInt());
    }

    /**
     * Reads a plain variable-length {@code int} and returns it as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#VAR_INT}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
     *                              runs past three bytes, is not the shortest spelling of its value
     *                              or does not all arrive
     */
    static @NotNull Int32 readVarInt(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int32(WireForm.VAR_INT, buffer.readVarInt());
    }

    /**
     * Reads a zig-zag variable-length {@code int} and returns it as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#VAR_INT_ZIG_ZAG}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
     *                              runs past three bytes, is not the shortest spelling of its value
     *                              or does not all arrive
     */
    static @NotNull Int32 readVarIntZigZag(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int32(WireForm.VAR_INT_ZIG_ZAG, buffer.readVarIntZigZag());
    }

    /**
     * Reads eight bytes as a signed big-endian {@code long} and returns them as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#LONG}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the buffer
     *                              holds fewer than eight readable bytes
     */
    static @NotNull Int64 readLong(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int64(WireForm.LONG, buffer.readLong());
    }

    /**
     * Reads a plain variable-length {@code long} and returns it as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#VAR_LONG}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
     *                              runs past ten bytes, is not the shortest spelling of its value or
     *                              does not all arrive
     */
    static @NotNull Int64 readVarLong(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int64(WireForm.VAR_LONG, buffer.readVarLong());
    }

    /**
     * Reads a zig-zag variable-length {@code long} and returns it as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#VAR_LONG_ZIG_ZAG}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the encoding
     *                              runs past ten bytes, is not the shortest spelling of its value or
     *                              does not all arrive
     */
    static @NotNull Int64 readVarLongZigZag(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Int64(WireForm.VAR_LONG_ZIG_ZAG, buffer.readVarLongZigZag());
    }

    /**
     * Reads four bytes as an IEEE 754 single-precision value and returns them as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#FLOAT}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the buffer
     *                              holds fewer than four readable bytes
     */
    static @NotNull Float32 readFloat(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Float32(buffer.readFloat());
    }

    /**
     * Reads eight bytes as an IEEE 754 double-precision value and returns them as a node.
     *
     * @param buffer the buffer to read from
     * @return the node, carrying {@link WireForm#DOUBLE}
     * @throws NullPointerException if the buffer is {@code null}
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the buffer
     *                              holds fewer than eight readable bytes
     */
    static @NotNull Float64 readDouble(final @NotNull PacketBuffer buffer) {
        Objects.requireNonNull(buffer, "buffer");
        return new Float64(buffer.readDouble());
    }

    /**
     * Reads a length-prefixed UTF-8 string of at most {@code maxBytes} encoded bytes and returns it
     * as a node that remembers that maximum.
     *
     * <p>The maximum is a required parameter here for the same reason it is one on
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer#readString(int)}: a length field is
     * attacker-controlled input driving an allocation, and it is compared against the maximum before
     * any array exists. The node keeps the number so the field can be reconstructed under the same
     * bound rather than under one somebody had to invent later.
     *
     * @param buffer   the buffer to read from
     * @param maxBytes the largest number of encoded bytes this read accepts, greater than zero and
     *                 no larger than {@link #MAX_LENGTH_PREFIX_VALUE}
     * @return the node, carrying {@link WireForm#TEXT} and the maximum it was read under
     * @throws NullPointerException     if the buffer is {@code null}
     * @throws IllegalArgumentException if the maximum is outside the range a maximum can usefully
     *                                  take
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the declared
     *                                  length exceeds the maximum, the bytes do not all arrive, they
     *                                  are not well-formed UTF-8, or the length prefix is malformed
     */
    static @NotNull Text readString(final @NotNull PacketBuffer buffer, final int maxBytes) {
        Objects.requireNonNull(buffer, "buffer");
        requireUsableMaximum(maxBytes, "maxBytes");
        return new Text(buffer.readString(maxBytes), maxBytes);
    }

    /**
     * Reads a length-prefixed byte array of at most {@code maxLength} bytes and returns it as a node
     * that remembers that maximum.
     *
     * <p>The array the buffer hands back is freshly allocated and copied once more into the node, so
     * nothing the node holds is shared with the buffer it came from.
     *
     * @param buffer    the buffer to read from
     * @param maxLength the largest number of bytes this read accepts, greater than zero and no larger
     *                  than {@link #MAX_LENGTH_PREFIX_VALUE}
     * @return the node, carrying {@link WireForm#BYTES} and the maximum it was read under
     * @throws NullPointerException     if the buffer is {@code null}
     * @throws IllegalArgumentException if the maximum is outside the range a maximum can usefully
     *                                  take
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the declared
     *                                  length exceeds the maximum, the bytes do not all arrive, or
     *                                  the length prefix is malformed
     */
    static @NotNull Bytes readByteArray(final @NotNull PacketBuffer buffer, final int maxLength) {
        Objects.requireNonNull(buffer, "buffer");
        requireUsableMaximum(maxLength, "maxLength");
        return new Bytes(buffer.readByteArray(maxLength), maxLength);
    }

    /**
     * Reads an enum constant by the ordinal it was written under and returns it as a node.
     *
     * <p>This read takes no maximum because the type already is one: the number of constants the enum
     * declares bounds the ordinal, and an ordinal naming none of them is refused before it indexes
     * anything.
     *
     * @param buffer the buffer to read from
     * @param type   the enum type whose constant the ordinal names
     * @param <E>    the enum type
     * @return the node, carrying {@link WireForm#ENUM_ORDINAL}
     * @throws NullPointerException     if the buffer or the type is {@code null}
     * @throws IllegalArgumentException if the type is not itself an enum type
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException if the ordinal
     *                                  names no constant of that type or is itself malformed
     */
    static <E extends Enum<E>> @NotNull EnumConstant readEnum(final @NotNull PacketBuffer buffer,
                                                              final @NotNull Class<E> type) {
        Objects.requireNonNull(buffer, "buffer");
        Objects.requireNonNull(type, "type");
        return new EnumConstant(buffer.readEnum(type));
    }

    /**
     * Refuses a maximum that could never bind, before it is stored on a node or spent on a read.
     *
     * @param maximum the maximum the caller passed in
     * @param name    the parameter's name, for the message
     * @throws IllegalArgumentException if the maximum is not greater than zero, or is larger than
     *                                  {@link #MAX_LENGTH_PREFIX_VALUE}
     */
    private static void requireUsableMaximum(final int maximum, final @NotNull String name) {
        if (maximum <= 0) {
            throw new IllegalArgumentException("A node's " + name
                    + " bounds what reconstructing it will allocate and must be greater than zero, but was "
                    + maximum + ".");
        }
        if (maximum > MAX_LENGTH_PREFIX_VALUE) {
            throw new IllegalArgumentException("A node's " + name + " of " + maximum
                    + " can never refuse anything: a three-byte length prefix names at most "
                    + MAX_LENGTH_PREFIX_VALUE + " bytes, so no longer value reaches the wire at all.");
        }
    }

    /**
     * Refuses a value that is not well-formed UTF-16 or does not fit the maximum it is stored under.
     *
     * @param value    the string a node is being built around
     * @param maxBytes the maximum that node carries
     * @throws IllegalArgumentException if the string has an unpaired surrogate, or its UTF-8 form is
     *                                  longer than the maximum
     */
    private static void requireTextWithinMaximum(final @NotNull String value, final int maxBytes) {
        // UTF-8 spends at least one byte per char, surrogate halves included, so a value whose char
        // length alone already exceeds the maximum cannot fit once encoded either. Refusing here
        // skips encoding a value this node could never hold at all - the whole point, since encoding
        // is what costs memory in proportion to the value and the maximum is what bounds that cost.
        if (value.length() > maxBytes) {
            throw new IllegalArgumentException("A text node bounded at " + maxBytes
                    + " bytes cannot hold " + value.length() + " characters, which is already more "
                    + "bytes than that once UTF-8 encoded. The maximum comes from the field's own "
                    + "declaration and is not a migration's to widen.");
        }
        final int encodedLength;
        try {
            encodedLength = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value))
                    .remaining();
        } catch (final CharacterCodingException malformed) {
            throw new IllegalArgumentException("A text node's value must be well-formed UTF-16, and this "
                    + "one has an unpaired surrogate.", malformed);
        }
        if (encodedLength > maxBytes) {
            throw new IllegalArgumentException("A text node bounded at " + maxBytes
                    + " bytes cannot hold " + encodedLength + " bytes of UTF-8. The maximum comes from "
                    + "the field's own declaration and is not a migration's to widen.");
        }
    }

    /**
     * Refuses a {@link Fields} node one level deeper than {@link #MAX_TREE_DEPTH} allows.
     *
     * <p>Reported as a violation rather than a definition mistake: this type's own reads are never
     * recursive, so nothing about a shape this framework decoded on its own can reach here, but a
     * migrator mapping a peer-supplied structure onto nested groups one level at a time makes the depth
     * a property of the bytes a peer sent, and that is a normal, if hostile, thing for a peer to do.
     *
     * @param depth the depth the group being built would report
     * @throws ProtocolViolationException if the depth exceeds {@link #MAX_TREE_DEPTH} ({@code AC6000})
     */
    private static void requireDepthWithinCeiling(final int depth) {
        if (depth > MAX_TREE_DEPTH) {
            throw new ProtocolViolationException(Diagnostics.TREE_DEPTH_EXCEEDS_LIMIT,
                    "A tree nests " + depth + " levels deep, and at most " + MAX_TREE_DEPTH
                            + " may be held at once.");
        }
    }

    /**
     * The form a single field takes on the wire.
     *
     * <p>Every constant names exactly one read and one write on
     * {@link de.splatgames.aether.connex.api.buffer.PacketBuffer}. The set is closed because the wire
     * format's own leaf vocabulary is: a shape this enum cannot name is a shape no field can be
     * written in.
     *
     * <p>The three {@code int} forms and the three {@code long} forms are why this enum exists at all.
     * They share a Java type and produce different bytes, so a node that knew only its value would
     * have to guess between them, and guessing from a Java type is the wire bug that surfaces as a
     * peer decoding a different value rather than as a failure.
     *
     * {@snippet lang=java :
     * PacketTree.Int32 entityId = PacketTree.readVarInt(buffer);
     * PacketTree.Int32 temperature = PacketTree.readVarIntZigZag(buffer);
     *
     * entityId.form();     // PacketTree.WireForm.VAR_INT
     * temperature.form();  // PacketTree.WireForm.VAR_INT_ZIG_ZAG
     * }
     *
     * @author Erik Pförtner
     * @see Leaf#form()
     * @since 0.1.0
     */
    enum WireForm {

        /**
         * One byte, {@code 1} for {@code true} and {@code 0} for {@code false}. Carried by
         * {@link Bool}.
         */
        BOOLEAN,

        /**
         * One signed byte. Carried by {@link Int8}.
         */
        BYTE,

        /**
         * Two bytes, big-endian. Carried by {@link Int16}.
         */
        SHORT,

        /**
         * Four bytes, big-endian. Carried by {@link Int32}, which is also where
         * {@link #VAR_INT} and {@link #VAR_INT_ZIG_ZAG} live.
         */
        INT,

        /**
         * Eight bytes, big-endian. Carried by {@link Int64}.
         */
        LONG,

        /**
         * Four bytes in IEEE 754 single precision. Carried by {@link Float32}.
         */
        FLOAT,

        /**
         * Eight bytes in IEEE 754 double precision. Carried by {@link Float64}.
         */
        DOUBLE,

        /**
         * One to three bytes, seven payload bits each, spanning {@code 0} through {@code 2097151}.
         * There is no encoding of a negative number in this form; {@link #VAR_INT_ZIG_ZAG} is the one
         * that has one.
         */
        VAR_INT,

        /**
         * The same one-to-three-byte grammar as {@link #VAR_INT}, carrying the zig-zag transform of
         * the value rather than the value itself, which is what lets it be negative and also what
         * bounds it to {@code -1048576} through {@code 1048575}.
         */
        VAR_INT_ZIG_ZAG,

        /**
         * One to ten bytes, seven payload bits each, carrying the value unsigned. A negative value
         * occupies all ten.
         */
        VAR_LONG,

        /**
         * A {@code VarLong} over the zig-zag transform of the value, which spans the whole range of
         * {@code long} and spends fewer bytes on a small negative one than {@link #VAR_LONG} does.
         */
        VAR_LONG_ZIG_ZAG,

        /**
         * The ordinal of an enum constant, written as a plain {@code VarInt}. Carried by
         * {@link EnumConstant}, which holds the constant itself rather than the number, because the
         * constant is what names the type the ordinal is read back against.
         */
        ENUM_ORDINAL,

        /**
         * A length-prefixed run of UTF-8 bytes. Carried by {@link Text}, which is one of the two forms
         * that takes its length off the wire and therefore one of the two that carries a maximum.
         */
        TEXT,

        /**
         * A length-prefixed run of raw bytes. Carried by {@link Bytes}, the other form that takes its
         * length off the wire.
         */
        BYTES
    }

    /**
     * One field of a packet, with the form it takes on the wire.
     *
     * <p>The set of leaves is closed and matches the wire format's own leaf vocabulary exactly. Where
     * one Java type spans several forms the form is a component of the node; where a Java type has
     * only one form the node's own type is the form, and {@link #form()} answers the same question
     * either way.
     *
     * {@snippet lang=java :
     * PacketTree.Leaf leaf = PacketTree.readVarInt(buffer);
     *
     * leaf.form();  // PacketTree.WireForm.VAR_INT
     * leaf.depth(); // 0 - a leaf never composes anything
     * }
     *
     * @author Erik Pförtner
     * @see WireForm
     * @since 0.1.0
     */
    sealed interface Leaf extends PacketTree
            permits Bool, Int8, Int16, Int32, Int64, Float32, Float64, Text, Bytes, EnumConstant {

        /**
         * Returns the form this leaf was read in and is written back in.
         *
         * @return the wire form, never {@code null}
         */
        @NotNull WireForm form();

        /**
         * Returns {@code 0}: a leaf composes nothing, so it never adds a level of depth.
         *
         * @return {@code 0}, always
         */
        @Override
        default int depth() {
            return 0;
        }
    }

    /**
     * A boolean field.
     *
     * {@snippet lang=java :
     * PacketTree.Bool flag = PacketTree.readBoolean(buffer);
     * flag.value(); // true or false
     * }
     *
     * @param value the value this field carries
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Bool(boolean value) implements Leaf {

        @Override
        public @NotNull WireForm form() {
            return WireForm.BOOLEAN;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeBoolean(this.value);
        }
    }

    /**
     * A one-byte signed integer field.
     *
     * {@snippet lang=java :
     * PacketTree.Int8 flags = PacketTree.readByte(buffer);
     * flags.value(); // the signed byte, unchanged
     * }
     *
     * @param value the value this field carries
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Int8(byte value) implements Leaf {

        @Override
        public @NotNull WireForm form() {
            return WireForm.BYTE;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeByte(this.value);
        }
    }

    /**
     * A two-byte signed integer field.
     *
     * {@snippet lang=java :
     * PacketTree.Int16 count = PacketTree.readShort(buffer);
     * count.value(); // the signed short, unchanged
     * }
     *
     * @param value the value this field carries
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Int16(short value) implements Leaf {

        @Override
        public @NotNull WireForm form() {
            return WireForm.SHORT;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeShort(this.value);
        }
    }

    /**
     * An {@code int} field, in whichever of the three forms an {@code int} has.
     *
     * <p>This is the node the whole tree is shaped around. {@link WireForm#INT},
     * {@link WireForm#VAR_INT} and {@link WireForm#VAR_INT_ZIG_ZAG} all decode to a Java {@code int}
     * and all write different bytes from one, so the form is a component here rather than something
     * inferred later from the value.
     *
     * <p>The form also decides which values this node may hold at all, and it decides that when the
     * node is built rather than when it is written: a plain {@code VarInt} spans {@code 0} through
     * {@code 2097151} and a zig-zag one spans {@code -1048576} through {@code 1048575}, because
     * neither reader accepts a fourth byte. A migrator that puts a wider value under one of those
     * forms is told so where it made the mistake.
     *
     * {@snippet lang=java :
     * PacketTree.Int32 negative = new PacketTree.Int32(PacketTree.WireForm.VAR_INT_ZIG_ZAG, -40);
     * PacketTree.Int32 refused = new PacketTree.Int32(PacketTree.WireForm.VAR_INT, -40); // throws
     * }
     *
     * @param form  the form this field takes on the wire, one of {@link WireForm#INT},
     *              {@link WireForm#VAR_INT} and {@link WireForm#VAR_INT_ZIG_ZAG}
     * @param value the value this field carries, within the range that form can spell
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Int32(@NotNull WireForm form, int value) implements Leaf {

        /**
         * The largest value a plain {@code VarInt} can spell, because its reader refuses a fourth
         * byte.
         */
        private static final int VAR_INT_MAX_VALUE = 2_097_151;

        /**
         * The largest value a zig-zag {@code VarInt} can spell: half the plain range, because the low
         * bit of the encoding holds the sign.
         */
        private static final int ZIG_ZAG_VAR_INT_MAX_VALUE = 1_048_575;

        /**
         * The smallest value a zig-zag {@code VarInt} can spell.
         */
        private static final int ZIG_ZAG_VAR_INT_MIN_VALUE = -1_048_576;

        /**
         * Creates the node, refusing a form that does not produce an {@code int} and a value the form
         * cannot spell.
         *
         * @throws NullPointerException     if the form is {@code null}
         * @throws IllegalArgumentException if the form is not one of the three {@code int} forms, or
         *                                  the value is outside the range that form can spell
         */
        public Int32 {
            Objects.requireNonNull(form, "form");
            switch (form) {
                case INT -> {
                    // Every int has a four-byte spelling, so there is nothing to refuse here.
                }
                case VAR_INT -> {
                    if (value < 0 || value > VAR_INT_MAX_VALUE) {
                        throw new IllegalArgumentException("A VAR_INT node spans 0 to " + VAR_INT_MAX_VALUE
                                + " because its reader refuses a fourth byte, but was " + value
                                + ". Use VAR_INT_ZIG_ZAG for a value that may be negative.");
                    }
                }
                case VAR_INT_ZIG_ZAG -> {
                    if (value < ZIG_ZAG_VAR_INT_MIN_VALUE || value > ZIG_ZAG_VAR_INT_MAX_VALUE) {
                        throw new IllegalArgumentException("A VAR_INT_ZIG_ZAG node spans "
                                + ZIG_ZAG_VAR_INT_MIN_VALUE + " to " + ZIG_ZAG_VAR_INT_MAX_VALUE
                                + " because its reader refuses a fourth byte, but was " + value + ".");
                    }
                }
                default -> throw new IllegalArgumentException("An Int32 node carries one of INT, VAR_INT "
                        + "and VAR_INT_ZIG_ZAG, which are the three forms an int is written in, but was "
                        + form + ".");
            }
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            switch (this.form) {
                case INT -> buffer.writeInt(this.value);
                case VAR_INT -> buffer.writeVarInt(this.value);
                default -> buffer.writeVarIntZigZag(this.value);
            }
        }
    }

    /**
     * A {@code long} field, in whichever of the three forms a {@code long} has.
     *
     * <p>{@link WireForm#LONG}, {@link WireForm#VAR_LONG} and {@link WireForm#VAR_LONG_ZIG_ZAG} all
     * decode to a Java {@code long} and all write different bytes from one, so the form is a component
     * here for the same reason it is one on {@link Int32}. Unlike the {@code int} forms, all three
     * span the whole range of {@code long}, so the form constrains the bytes rather than the value.
     *
     * {@snippet lang=java :
     * PacketTree.Int64 plain = PacketTree.readLong(buffer);
     * PacketTree.Int64 varying = PacketTree.readVarLong(buffer);
     *
     * plain.form();   // PacketTree.WireForm.LONG
     * varying.form(); // PacketTree.WireForm.VAR_LONG
     * }
     *
     * @param form  the form this field takes on the wire, one of {@link WireForm#LONG},
     *              {@link WireForm#VAR_LONG} and {@link WireForm#VAR_LONG_ZIG_ZAG}
     * @param value the value this field carries
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Int64(@NotNull WireForm form, long value) implements Leaf {

        /**
         * Creates the node, refusing a form that does not produce a {@code long}.
         *
         * @throws NullPointerException     if the form is {@code null}
         * @throws IllegalArgumentException if the form is not one of the three {@code long} forms
         */
        public Int64 {
            Objects.requireNonNull(form, "form");
            if (form != WireForm.LONG && form != WireForm.VAR_LONG && form != WireForm.VAR_LONG_ZIG_ZAG) {
                throw new IllegalArgumentException("An Int64 node carries one of LONG, VAR_LONG and "
                        + "VAR_LONG_ZIG_ZAG, which are the three forms a long is written in, but was "
                        + form + ".");
            }
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            switch (this.form) {
                case LONG -> buffer.writeLong(this.value);
                case VAR_LONG -> buffer.writeVarLong(this.value);
                default -> buffer.writeVarLongZigZag(this.value);
            }
        }
    }

    /**
     * A single-precision floating point field.
     *
     * <p>The value is held as a {@code float} rather than as its bits, and every bit pattern survives
     * the round trip including a {@code NaN} payload. What does not survive is {@code equals}:
     * {@link Float#equals(Object)} folds every {@code NaN} together, so two nodes carrying different
     * {@code NaN} payloads compare equal while writing different bytes. Compare the bytes where that
     * distinction matters.
     *
     * {@snippet lang=java :
     * PacketTree.Float32 temperature = PacketTree.readFloat(buffer);
     * temperature.value(); // the float, unchanged, NaN payload included
     * }
     *
     * @param value the value this field carries
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Float32(float value) implements Leaf {

        @Override
        public @NotNull WireForm form() {
            return WireForm.FLOAT;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeFloat(this.value);
        }
    }

    /**
     * A double-precision floating point field.
     *
     * <p>Carries the same {@code NaN} caveat as {@link Float32}: every bit pattern survives the round
     * trip, and {@code equals} does not tell two {@code NaN} payloads apart.
     *
     * {@snippet lang=java :
     * PacketTree.Float64 precise = PacketTree.readDouble(buffer);
     * precise.value(); // the double, unchanged, NaN payload included
     * }
     *
     * @param value the value this field carries
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Float64(double value) implements Leaf {

        @Override
        public @NotNull WireForm form() {
            return WireForm.DOUBLE;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeDouble(this.value);
        }
    }

    /**
     * A length-prefixed UTF-8 string field, together with the maximum it is read and written under.
     *
     * <p>The maximum is a component because a string is one of the two shapes whose length comes off
     * the wire. It is the field's own declared maximum, carried here so the read that reconstructs the
     * field is bounded by the same number as the read that produced it; a node cannot be built around
     * a string longer than it, so a migration cannot widen a field past what its reader accepts. Today
     * nothing else reads it back - it is carried for the migrator that will compare a tree it produced
     * against one it read, which is also why {@code equals} includes it: two nodes over the same string
     * under different maxima write identical bytes but are not equal, because they do not agree on what
     * either side may write next time.
     *
     * <p><b>{@code toString} prints the value.</b> Unlike {@link Bytes}, which is redacted because raw
     * bytes are as likely to be a credential as anything else, a string field's value is printed in
     * full - deliberately, since a migrator logging the tree it was handed to debug a version mismatch
     * is the ordinary use of this type and redacting every string would defeat it for the fields that
     * are not sensitive. A field the caller knows carries a secret is a field the caller's own logging
     * should not print regardless of what this node's {@code toString} does.
     *
     * {@snippet lang=java :
     * PacketTree.Text name = PacketTree.readString(buffer, 96);
     *
     * // Refused where the mistake is made, rather than by the peer that receives the bytes.
     * PacketTree.Text tooLong = new PacketTree.Text("x".repeat(97), 96);
     * }
     *
     * @param value    the string this field carries, well-formed UTF-16 and no longer than the
     *                 maximum once encoded
     * @param maxBytes the largest number of encoded bytes this field accepts, greater than zero and
     *                 no larger than {@link PacketTree#MAX_LENGTH_PREFIX_VALUE}
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Text(@NotNull String value, int maxBytes) implements Leaf {

        /**
         * Creates the node, refusing a maximum that could never bind and a value that does not fit the
         * one given.
         *
         * @throws NullPointerException     if the string is {@code null}
         * @throws IllegalArgumentException if the maximum is not greater than zero or is larger than
         *                                  {@link PacketTree#MAX_LENGTH_PREFIX_VALUE}, or the string
         *                                  has an unpaired surrogate or does not fit the maximum
         */
        public Text {
            Objects.requireNonNull(value, "value");
            requireUsableMaximum(maxBytes, "maxBytes");
            requireTextWithinMaximum(value, maxBytes);
        }

        @Override
        public @NotNull WireForm form() {
            return WireForm.TEXT;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeString(this.value);
        }
    }

    /**
     * A length-prefixed raw byte field, together with the maximum it is read and written under.
     *
     * <p>The array is copied on the way in and on the way out, so the node is immutable and shares
     * nothing with the buffer it was read from or with the caller that supplied it. {@code equals} and
     * {@code hashCode} compare the bytes rather than the array identity a record would otherwise use,
     * and {@code toString} reports the length instead of the contents, because these bytes are as
     * likely to be a credential as anything else.
     *
     * {@snippet lang=java :
     * PacketTree.Bytes challenge = PacketTree.readByteArray(buffer, 96);
     *
     * challenge.value();     // a fresh copy, never the array the node holds
     * challenge.toString();  // "Bytes[N bytes, maxLength=96]" - never the bytes themselves
     * }
     *
     * @param value     the bytes this field carries, no longer than the maximum
     * @param maxLength the largest number of bytes this field accepts, greater than zero and no larger
     *                  than {@link PacketTree#MAX_LENGTH_PREFIX_VALUE}
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record Bytes(byte @NotNull [] value, int maxLength) implements Leaf {

        /**
         * Creates the node, refusing a maximum that could never bind and an array longer than the one
         * given, and copying the array so the node cannot be changed underneath.
         *
         * @throws NullPointerException     if the array is {@code null}
         * @throws IllegalArgumentException if the maximum is not greater than zero or is larger than
         *                                  {@link PacketTree#MAX_LENGTH_PREFIX_VALUE}, or the array is
         *                                  longer than the maximum
         */
        public Bytes {
            Objects.requireNonNull(value, "value");
            requireUsableMaximum(maxLength, "maxLength");
            if (value.length > maxLength) {
                throw new IllegalArgumentException("A bytes node bounded at " + maxLength
                        + " bytes cannot hold " + value.length + ". The maximum comes from the field's "
                        + "own declaration and is not a migration's to widen.");
            }
            value = value.clone();
        }

        /**
         * Returns a copy of the bytes this field carries.
         *
         * @return a fresh array the caller owns, never {@code null}
         */
        @Override
        public byte @NotNull [] value() {
            return this.value.clone();
        }

        @Override
        public @NotNull WireForm form() {
            return WireForm.BYTES;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeByteArray(this.value);
        }

        /**
         * Compares the bytes and the maximum, rather than comparing array identity.
         *
         * @param other the object to compare against
         * @return {@code true} if the other object is a bytes node with the same maximum over the same
         *         bytes
         */
        @Override
        public boolean equals(final @Nullable Object other) {
            return other instanceof Bytes bytes
                    && this.maxLength == bytes.maxLength
                    && Arrays.equals(this.value, bytes.value);
        }

        /**
         * Returns a hash over the bytes and the maximum, consistent with {@link #equals(Object)}.
         *
         * @return the hash code
         */
        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(this.value) + this.maxLength;
        }

        /**
         * Returns a description naming the number of bytes rather than the bytes themselves.
         *
         * @return the description, never {@code null}
         */
        @Override
        public @NotNull String toString() {
            return "Bytes[" + this.value.length + " bytes, maxLength=" + this.maxLength + "]";
        }
    }

    /**
     * An enum constant field, written as the ordinal the constant declares.
     *
     * <p>The constant itself is held rather than the bare number, because the constant is what carries
     * the type the ordinal is read back against and what a migrator can compare without knowing the
     * ordinal by heart. An ordinal is positional, so reordering an enum's constants is a wire-breaking
     * change; that is a property of the encoding rather than of this node.
     *
     * {@snippet lang=java :
     * enum TrafficLight { RED, AMBER, GREEN }
     *
     * PacketTree.EnumConstant light = PacketTree.readEnum(buffer, TrafficLight.class);
     * light.value(); // the constant itself, e.g. TrafficLight.RED
     * }
     *
     * @param value the constant this field carries
     * @author Erik Pförtner
     * @since 0.1.0
     */
    record EnumConstant(@NotNull Enum<?> value) implements Leaf {

        /**
         * Creates the node.
         *
         * @throws NullPointerException if the constant is {@code null}
         */
        public EnumConstant {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public @NotNull WireForm form() {
            return WireForm.ENUM_ORDINAL;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            buffer.writeEnum(this.value);
        }
    }

    /**
     * Several fields together, in the order they occupy the wire.
     *
     * <p>This is the only branch the tree has, and it is what makes a packet expressible rather than a
     * single field. Writing it writes each child in turn, so the bytes a group produces are exactly
     * the bytes its children produce, in order.
     *
     * <p><b>A name is not on the wire.</b> Names exist so that a migrator can say which field it means
     * without counting positions, which is the one addressing scheme that survives a field being
     * inserted; they are never written and never read. Order is what the wire has, so order is what
     * this node preserves, and two groups holding the same fields in a different order are different
     * groups.
     *
     * <p><b>An empty group is accepted.</b> {@code new Fields(List.of())} writes nothing, because there
     * is no field whose absence is a reason to refuse the group holding it - a packet with no fields
     * left to migrate is a legitimate, if degenerate, shape.
     *
     * <p><b>A count-prefixed list of some element shape is already expressible.</b> This node adds no
     * framing beyond writing its children in order, so a list is a {@link WireForm#VAR_INT} leaf naming
     * the count, followed by that many leaves or groups - a flat shape built from this node and
     * {@link #readVarInt(PacketBuffer)} alone, needing nothing further from this type.
     *
     * {@snippet lang=java :
     * PacketTree.Fields packet = new PacketTree.Fields(List.of(
     *         new PacketTree.NamedField("name", PacketTree.readString(buffer, 96)),
     *         new PacketTree.NamedField("entityId", PacketTree.readVarInt(buffer))));
     *
     * packet.write(PacketBuffer.wrapping(outgoing)); // the name field's bytes, then the id field's
     * }
     *
     * @param fields the fields, in wire order, with no two of them named the same
     * @param depth  how many levels deep this group nests, counting itself; always
     *               {@code 1 + max(child depth)}, or {@code 1} for an empty group
     * @author Erik Pförtner
     * @see NamedField
     * @since 0.1.0
     */
    record Fields(@NotNull List<NamedField> fields, int depth) implements PacketTree {

        /**
         * Creates the group, copying the list so the group is immutable, refusing two fields that share
         * a name, and refusing a depth that either disagrees with what the fields actually nest to or
         * is deeper than {@link #MAX_TREE_DEPTH}.
         *
         * <p>Java requires a record's canonical constructor to be at least as accessible as the record
         * itself, so this one cannot be hidden behind {@link #Fields(List)} the way a private helper
         * would be. What stands in for that is the cross-check above: {@code depth} is recomputed from
         * {@code fields} and compared, so a caller cannot make this node claim a depth other than the
         * one its own fields produce, whichever constructor built it. {@link #Fields(List)} is the one
         * to call; this is the one every call eventually reaches.
         *
         * @throws NullPointerException     if the list or any field in it is {@code null}
         * @throws IllegalArgumentException if two fields share a name, which would leave a migrator
         *                                  addressing one of them with no way to say which, or if
         *                                  {@code depth} does not equal what the fields nest to
         * @throws ProtocolViolationException if the depth exceeds {@link #MAX_TREE_DEPTH}
         *                                  ({@code AC6000})
         */
        public Fields {
            fields = List.copyOf(fields);
            final Set<String> seen = new HashSet<>(fields.size());
            for (final NamedField field : fields) {
                if (!seen.add(field.name())) {
                    throw new IllegalArgumentException("Two fields of one group are both named '"
                            + field.name() + "', so nothing addressing that name could say which it "
                            + "meant. Give them different names.");
                }
            }
            final int actualDepth = depthOf(fields);
            if (depth != actualDepth) {
                throw new IllegalArgumentException("A group's depth is derived from its fields and is "
                        + "not a caller's to assert: these fields nest " + actualDepth + " levels deep, "
                        + "not the " + depth + " given. Use Fields(List) instead of stating a depth.");
            }
            requireDepthWithinCeiling(depth);
        }

        /**
         * Creates the group, deriving its depth from the fields given.
         *
         * @param fields the fields, in wire order, with no two of them named the same
         * @throws NullPointerException     if the list or any field in it is {@code null}
         * @throws IllegalArgumentException if two fields share a name, which would leave a migrator
         *                                  addressing one of them with no way to say which
         * @throws ProtocolViolationException if nesting the given fields one level deeper than the
         *                                  deepest of them already nests would exceed
         *                                  {@link #MAX_TREE_DEPTH} ({@code AC6000})
         */
        public Fields(final @NotNull List<NamedField> fields) {
            this(fields, depthOf(fields));
        }

        /**
         * Works out the depth a group holding these fields would nest to, without re-walking any
         * child's own subtree: every child already knows its own depth, computed when it was built, so
         * this is one field read per immediate child rather than a walk of the whole tree beneath it.
         *
         * @param fields the fields a group is being built from
         * @return one more than the deepest immediate child's depth, or {@code 1} if there are none
         * @throws NullPointerException if the list or any field in it is {@code null}
         */
        private static int depthOf(final @NotNull List<NamedField> fields) {
            Objects.requireNonNull(fields, "fields");
            int deepestChild = 0;
            for (final NamedField field : fields) {
                deepestChild = Math.max(deepestChild, field.value().depth());
            }
            return deepestChild + 1;
        }

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            Objects.requireNonNull(buffer, "buffer");
            for (final NamedField field : this.fields) {
                field.value().write(buffer);
            }
        }
    }

    /**
     * One field of a {@link Fields} group: the name a migrator addresses it by, and the subtree under
     * it.
     *
     * <p>The subtree is a {@link PacketTree} rather than a {@link Leaf}, so a field may hold a group of
     * its own. Nothing about the name reaches the wire.
     *
     * {@snippet lang=java :
     * PacketTree.NamedField entityId = new PacketTree.NamedField("entityId", PacketTree.readVarInt(buffer));
     * entityId.name();  // "entityId" - never written
     * entityId.value(); // the VAR_INT leaf itself
     * }
     *
     * @param name  the name this field is addressed by, neither empty nor blank
     * @param value the subtree under this field
     * @author Erik Pförtner
     * @see Fields
     * @since 0.1.0
     */
    record NamedField(@NotNull String name, @NotNull PacketTree value) {

        /**
         * Creates the field, refusing a name nothing could usefully address it by.
         *
         * @throws NullPointerException     if the name or the subtree is {@code null}
         * @throws IllegalArgumentException if the name is empty or entirely whitespace
         */
        public NamedField {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            if (name.isBlank()) {
                throw new IllegalArgumentException("A field's name is what a migrator addresses it by, "
                        + "so it cannot be empty or blank.");
            }
        }
    }
}
