package de.splatgames.aether.connex.migration;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PacketTreeTest {

    // readableBytes reports what has arrived and readVarIntIfComplete is the frame decoder's
    // partial-read probe; neither reads a field, so neither has a shape in the tree.
    private static final Set<String> READS_THAT_ARE_NOT_FIELD_SHAPES =
            Set.of("readableBytes", "readVarIntIfComplete");

    private static final Map<String, PacketTree.WireForm> FORM_PER_READ = formPerRead();

    // Keyed by the erased signature - name and parameter types - rather than by name alone. A name
    // alone collapses two overloads into one entry in a Set, so a second readString(int) added beside
    // an existing one (for instance an unlimited readString()) would be indistinguishable from the
    // original and this walk would report nothing added.
    private static Map<String, PacketTree.WireForm> formPerRead() {
        final Map<String, PacketTree.WireForm> forms = new LinkedHashMap<>();
        forms.put("readBoolean()", PacketTree.WireForm.BOOLEAN);
        forms.put("readByte()", PacketTree.WireForm.BYTE);
        forms.put("readShort()", PacketTree.WireForm.SHORT);
        forms.put("readInt()", PacketTree.WireForm.INT);
        forms.put("readLong()", PacketTree.WireForm.LONG);
        forms.put("readFloat()", PacketTree.WireForm.FLOAT);
        forms.put("readDouble()", PacketTree.WireForm.DOUBLE);
        forms.put("readVarInt()", PacketTree.WireForm.VAR_INT);
        forms.put("readVarIntZigZag()", PacketTree.WireForm.VAR_INT_ZIG_ZAG);
        forms.put("readVarLong()", PacketTree.WireForm.VAR_LONG);
        forms.put("readVarLongZigZag()", PacketTree.WireForm.VAR_LONG_ZIG_ZAG);
        forms.put("readString(int)", PacketTree.WireForm.TEXT);
        forms.put("readByteArray(int)", PacketTree.WireForm.BYTES);
        forms.put("readEnum(java.lang.Class)", PacketTree.WireForm.ENUM_ORDINAL);
        return Map.copyOf(forms);
    }

    // --- Every shape the wire format has ------------------------------------------------------------

    // What this walk sees: every public method PacketBuffer itself declares (not one it merely
    // inherits) whose name starts with "read", keyed by name and parameter types together so that a
    // second overload of an existing name is a new entry rather than one the set absorbs. What it does
    // not see: a read spelled some other way, such as a hypothetical peekVarInt or getString - this
    // walk is a guard on the "read" vocabulary this type already mirrors, not on every way a value
    // could be pulled off a buffer.
    @Test
    void everyFieldReadPacketBufferPublishesIsNamedByExactlyOneWireForm() {
        final Set<String> fieldReads = Arrays.stream(PacketBuffer.class.getMethods())
                .filter(method -> method.getDeclaringClass() == PacketBuffer.class)
                .filter(method -> method.getName().startsWith("read"))
                .filter(method -> !READS_THAT_ARE_NOT_FIELD_SHAPES.contains(method.getName()))
                .map(PacketTreeTest::erasedSignature)
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(fieldReads)
                .as("a read added to PacketBuffer, or a second overload of one already there, is a "
                        + "field shape the tree cannot yet express")
                .containsExactlyInAnyOrderElementsOf(FORM_PER_READ.keySet());
    }

    private static String erasedSignature(final Method method) {
        return method.getName() + "(" + Arrays.stream(method.getParameterTypes())
                .map(Class::getName)
                .collect(Collectors.joining(",")) + ")";
    }

    @Test
    void everyWireFormIsTheFormOfExactlyOneFieldReadPacketBufferPublishes() {
        assertThat(FORM_PER_READ.values())
                .as("a form with no read behind it names a shape the wire format does not have")
                .containsExactlyInAnyOrderElementsOf(Arrays.asList(PacketTree.WireForm.values()));
    }

    // --- The form travels with the value ------------------------------------------------------------

    @Test
    void aValueReadAsZigZagIsWrittenBackAsZigZagRatherThanAsThePlainVarIntItWouldAlsoSpell() {
        final byte[] onTheWire = {0x0A};

        final PacketTree.Int32 asZigZag = readFrom(onTheWire, PacketTree::readVarIntZigZag);
        final PacketTree.Int32 asPlain = readFrom(onTheWire, PacketTree::readVarInt);

        assertThat(asZigZag.value()).as("the zig-zag transform of 0x0A is 5").isEqualTo(5);
        assertThat(asPlain.value()).as("the plain reading of 0x0A is 10").isEqualTo(10);
        assertThat(writtenBy(asZigZag)).containsExactly(0x0A);
        assertThat(writtenBy(asPlain)).containsExactly(0x0A);
    }

    @Test
    void oneIntWritesThreeDifferentByteSequencesUnderTheThreeFormsAnIntHas() {
        assertThat(writtenBy(new PacketTree.Int32(PacketTree.WireForm.INT, 5)))
                .containsExactly(0x00, 0x00, 0x00, 0x05);
        assertThat(writtenBy(new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 5)))
                .containsExactly(0x05);
        assertThat(writtenBy(new PacketTree.Int32(PacketTree.WireForm.VAR_INT_ZIG_ZAG, 5)))
                .containsExactly(0x0A);
    }

    @Test
    void oneLongWritesThreeDifferentByteSequencesUnderTheThreeFormsALongHas() {
        assertThat(writtenBy(new PacketTree.Int64(PacketTree.WireForm.LONG, -1L)))
                .hasSize(Long.BYTES);
        assertThat(writtenBy(new PacketTree.Int64(PacketTree.WireForm.VAR_LONG, -1L)))
                .as("a plain VarLong carries the value unsigned, so a negative one spends ten bytes")
                .hasSize(10);
        assertThat(writtenBy(new PacketTree.Int64(PacketTree.WireForm.VAR_LONG_ZIG_ZAG, -1L)))
                .containsExactly(0x01);
    }

    @Test
    void anInt32NodeRefusesAFormThatDoesNotProduceAnInt() {
        assertThatThrownBy(() -> new PacketTree.Int32(PacketTree.WireForm.VAR_LONG, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("one of INT, VAR_INT and VAR_INT_ZIG_ZAG")
                .hasMessageContaining("VAR_LONG");
    }

    @Test
    void anInt64NodeRefusesAFormThatDoesNotProduceALong() {
        assertThatThrownBy(() -> new PacketTree.Int64(PacketTree.WireForm.VAR_INT, 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("one of LONG, VAR_LONG and VAR_LONG_ZIG_ZAG")
                .hasMessageContaining("VAR_INT");
    }

    @Test
    void aPlainVarIntNodeRefusesANegativeValueAndNamesTheZigZagFormInstead() {
        assertThatThrownBy(() -> new PacketTree.Int32(PacketTree.WireForm.VAR_INT, -40))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Use VAR_INT_ZIG_ZAG");
    }

    @Test
    void aZigZagVarIntNodeRefusesAValueWiderThanThreeBytesCanSpell() {
        assertThatThrownBy(() -> new PacketTree.Int32(PacketTree.WireForm.VAR_INT_ZIG_ZAG, 1_048_576))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("-1048576 to 1048575");
    }

    @Test
    void aPlainVarIntNodeRefusesAValueWiderThanThreeBytesCanSpell() {
        assertThatThrownBy(() -> new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 2_097_152))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0 to 2097151");
    }

    @Test
    void aZigZagVarIntNodeRefusesAValueMoreNegativeThanThreeBytesCanSpell() {
        assertThatThrownBy(() -> new PacketTree.Int32(PacketTree.WireForm.VAR_INT_ZIG_ZAG, -1_048_577))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("-1048576 to 1048575");
    }

    @Test
    void everyLeafReportsTheFormItWasReadIn() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer writing = PacketBuffer.wrapping(bytes);
            writing.writeBoolean(true);
            writing.writeByte((byte) 7);
            writing.writeShort((short) 9);
            writing.writeInt(11);
            writing.writeVarInt(13);
            writing.writeVarIntZigZag(-15);
            writing.writeLong(17L);
            writing.writeVarLong(19L);
            writing.writeVarLongZigZag(-21L);
            writing.writeFloat(1.5f);
            writing.writeDouble(2.5d);
            writing.writeString("hi");
            writing.writeByteArray(new byte[]{1, 2});
            writing.writeEnum(MigrationDirection.BACKWARD);

            final PacketBuffer reading = PacketBuffer.wrapping(bytes);
            assertThat(List.of(
                    PacketTree.readBoolean(reading).form(),
                    PacketTree.readByte(reading).form(),
                    PacketTree.readShort(reading).form(),
                    PacketTree.readInt(reading).form(),
                    PacketTree.readVarInt(reading).form(),
                    PacketTree.readVarIntZigZag(reading).form(),
                    PacketTree.readLong(reading).form(),
                    PacketTree.readVarLong(reading).form(),
                    PacketTree.readVarLongZigZag(reading).form(),
                    PacketTree.readFloat(reading).form(),
                    PacketTree.readDouble(reading).form(),
                    PacketTree.readString(reading, 96).form(),
                    PacketTree.readByteArray(reading, 96).form(),
                    PacketTree.readEnum(reading, MigrationDirection.class).form()))
                    .containsExactly(
                            PacketTree.WireForm.BOOLEAN,
                            PacketTree.WireForm.BYTE,
                            PacketTree.WireForm.SHORT,
                            PacketTree.WireForm.INT,
                            PacketTree.WireForm.VAR_INT,
                            PacketTree.WireForm.VAR_INT_ZIG_ZAG,
                            PacketTree.WireForm.LONG,
                            PacketTree.WireForm.VAR_LONG,
                            PacketTree.WireForm.VAR_LONG_ZIG_ZAG,
                            PacketTree.WireForm.FLOAT,
                            PacketTree.WireForm.DOUBLE,
                            PacketTree.WireForm.TEXT,
                            PacketTree.WireForm.BYTES,
                            PacketTree.WireForm.ENUM_ORDINAL);
        } finally {
            bytes.release();
        }
    }

    // --- The maximum a length-bearing node carries --------------------------------------------------

    @Test
    void readStringRefusesAMaximumOfZeroBeforeItTouchesTheBuffer() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            PacketBuffer.wrapping(bytes).writeString("hi");

            assertThatThrownBy(() -> PacketTree.readString(buffer, 0))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("maxBytes")
                    .hasMessageContaining("greater than zero");
            assertThat(bytes.readerIndex()).as("nothing was read before the maximum was refused").isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void readByteArrayRefusesANegativeMaximumBeforeItTouchesTheBuffer() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            PacketBuffer.wrapping(bytes).writeByteArray(new byte[]{1, 2});

            assertThatThrownBy(() -> PacketTree.readByteArray(buffer, -1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("maxLength");
            assertThat(bytes.readerIndex()).as("nothing was read before the maximum was refused").isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aTextNodeRefusesAMaximumNoLengthPrefixCouldEverName() {
        assertThatThrownBy(() -> new PacketTree.Text("hi", PacketTree.MAX_LENGTH_PREFIX_VALUE + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("can never refuse anything");
    }

    @Test
    void aTextNodeRefusesAStringLongerThanTheMaximumItCarries() {
        assertThatThrownBy(() -> new PacketTree.Text("x".repeat(97), 96))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bounded at 96 bytes cannot hold 97");
    }

    @Test
    void aTextNodeMeasuresItsMaximumInEncodedBytesRatherThanInCharacters() {
        // Each of these characters is two bytes of UTF-8, so four of them exhaust a maximum of eight.
        assertThatThrownBy(() -> new PacketTree.Text("\u00e4\u00e4\u00e4\u00e4\u00e4", 8))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot hold 10");
    }

    @Test
    void aTextNodeRefusesAnUnpairedSurrogateWhereItIsBuiltRatherThanWhereItIsWritten() {
        assertThatThrownBy(() -> new PacketTree.Text("\ud800", 96))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unpaired surrogate");
    }

    @Test
    void aTextNodeRefusesByCharacterCountBeforeEncodingAValueThatCouldNeverFit() {
        // UTF-8 spends at least one byte a char, so a value whose character count alone already
        // exceeds the maximum is refused without the encoder ever running over it - this is the check
        // that keeps building a refused node from costing memory in proportion to the value.
        final String tooLongEvenInCharacters = "x".repeat(1_000_000);

        assertThatThrownBy(() -> new PacketTree.Text(tooLongEvenInCharacters, 8))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bounded at 8 bytes cannot hold 1000000 characters");
    }

    @Test
    void aBytesNodeRefusesAnArrayLongerThanTheMaximumItCarries() {
        assertThatThrownBy(() -> new PacketTree.Bytes(new byte[5], 4))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bounded at 4 bytes cannot hold 5");
    }

    @Test
    void aTextNodeKeepsTheMaximumItWasReadUnderSoTheFieldIsReconstructedUnderTheSameBound() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeString("hi");

            assertThat(PacketTree.readString(PacketBuffer.wrapping(bytes), 96).maxBytes()).isEqualTo(96);
        } finally {
            bytes.release();
        }
    }

    // --- Nothing here holds a buffer -----------------------------------------------------------------

    @Test
    void aTreeBuiltFromABufferSurvivesThatBuffersRelease() {
        // Direct rather than heap, because an unpooled heap buffer is invisible to the leak detector
        // and this fixture's whole subject is what the tree does and does not keep hold of.
        final ByteBuf source = Unpooled.directBuffer();
        final PacketTree tree;
        try {
            final PacketBuffer writing = PacketBuffer.wrapping(source);
            writing.writeString("hi");
            writing.writeByteArray(new byte[]{7, 8, 9});

            final PacketBuffer reading = PacketBuffer.wrapping(source);
            tree = new PacketTree.Fields(List.of(
                    new PacketTree.NamedField("name", PacketTree.readString(reading, 96)),
                    new PacketTree.NamedField("challenge", PacketTree.readByteArray(reading, 96))));
        } finally {
            source.release();
        }

        assertThat(writtenBy(tree)).containsExactly(0x02, 0x68, 0x69, 0x03, 0x07, 0x08, 0x09);
    }

    @Test
    void aBytesNodeCopiesTheArrayItWasGivenAndTheArrayItHandsBack() {
        final byte[] supplied = {1, 2, 3};
        final PacketTree.Bytes node = new PacketTree.Bytes(supplied, 96);

        supplied[0] = 99;
        node.value()[1] = 99;

        assertThat(node.value()).containsExactly(1, 2, 3);
    }

    @Test
    void twoBytesNodesOverEqualBytesAndTheSameMaximumAreEqual() {
        assertThat(new PacketTree.Bytes(new byte[]{1, 2}, 96))
                .isEqualTo(new PacketTree.Bytes(new byte[]{1, 2}, 96))
                .hasSameHashCodeAs(new PacketTree.Bytes(new byte[]{1, 2}, 96))
                .isNotEqualTo(new PacketTree.Bytes(new byte[]{1, 2}, 95));
    }

    @Test
    void aBytesNodeDescribesItsLengthRatherThanItsContents() {
        assertThat(new PacketTree.Bytes(new byte[]{1, 2, 3}, 96))
                .hasToString("Bytes[3 bytes, maxLength=96]");
    }

    @Test
    void aTextNodeDescribesItsValueUnlikeABytesNode() {
        // Documented, not an oversight: a Text field is printed in full because a migrator debugging a
        // version mismatch by logging the tree it was handed is this type's ordinary use, and a caller
        // that knows a particular field is sensitive is responsible for not logging that field.
        assertThat(new PacketTree.Text("hunter2", 96).toString()).contains("hunter2");
    }

    @Test
    void twoTextNodesOverTheSameStringUnderDifferentMaximaAreNotEqualDespiteWritingIdenticalBytes() {
        final PacketTree.Text narrow = new PacketTree.Text("hi", 8);
        final PacketTree.Text wide = new PacketTree.Text("hi", 96);

        assertThat(narrow).isNotEqualTo(wide);
        assertThat(writtenBy(narrow)).isEqualTo(writtenBy(wide));
    }

    // --- Fields ---------------------------------------------------------------------------------------

    @Test
    void aGroupRefusesTwoFieldsSharingAName() {
        final List<PacketTree.NamedField> clashing = List.of(
                new PacketTree.NamedField("id", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 1)),
                new PacketTree.NamedField("id", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 2)));

        assertThatThrownBy(() -> new PacketTree.Fields(clashing))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("both named 'id'");
    }

    @Test
    void aFieldRefusesABlankName() {
        assertThatThrownBy(() -> new PacketTree.NamedField("  ", new PacketTree.Bool(true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot be empty or blank");
    }

    @Test
    void aGroupWritesItsFieldsInOrderAndWritesNoNameAtAll() {
        final PacketTree.Fields group = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("entityId", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 5)),
                new PacketTree.NamedField("alive", new PacketTree.Bool(true))));

        assertThat(writtenBy(group)).containsExactly(0x05, 0x01);
    }

    @Test
    void aGroupThatHoldsAGroupWritesTheInnerFieldsWhereTheOuterFieldSits() {
        final PacketTree.Fields inner = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("x", new PacketTree.Int8((byte) 2)),
                new PacketTree.NamedField("y", new PacketTree.Int8((byte) 3))));
        final PacketTree.Fields outer = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("id", new PacketTree.Int8((byte) 1)),
                new PacketTree.NamedField("position", inner)));

        assertThat(writtenBy(outer)).containsExactly(0x01, 0x02, 0x03);
    }

    @Test
    void aGroupKeepsItsFieldsWhenTheListItWasBuiltFromIsChangedAfterwards() {
        final List<PacketTree.NamedField> supplied = new ArrayList<>(List.of(
                new PacketTree.NamedField("alive", new PacketTree.Bool(true))));
        final PacketTree.Fields group = new PacketTree.Fields(supplied);

        supplied.clear();

        assertThat(group.fields()).hasSize(1);
    }

    @Test
    void anEmptyGroupIsAcceptedAndWritesNothing() {
        final PacketTree.Fields empty = new PacketTree.Fields(List.of());

        assertThat(empty.fields()).isEmpty();
        assertThat(writtenBy(empty)).isEmpty();
    }

    @Test
    void aCountPrefixedListOfElementsRoundTripsAsAGroupOfThatManyElementsPlusItsCount() {
        // Nothing beyond Fields is needed to express a list: a VAR_INT leaf naming the count, followed
        // by that many leaves in turn.
        final PacketTree.Fields list = new PacketTree.Fields(List.of(
                new PacketTree.NamedField("count", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 3)),
                new PacketTree.NamedField("0", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 5)),
                new PacketTree.NamedField("1", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 7)),
                new PacketTree.NamedField("2", new PacketTree.Int32(PacketTree.WireForm.VAR_INT, 9))));

        final ByteBuf source = Unpooled.wrappedBuffer(writtenBy(list));
        try {
            final PacketBuffer reading = PacketBuffer.wrapping(source);
            final PacketTree.Int32 count = PacketTree.readVarInt(reading);
            final List<PacketTree.NamedField> readBack = new ArrayList<>();
            readBack.add(new PacketTree.NamedField("count", count));
            for (int index = 0; index < count.value(); index++) {
                readBack.add(new PacketTree.NamedField(Integer.toString(index), PacketTree.readVarInt(reading)));
            }

            assertThat(new PacketTree.Fields(readBack)).isEqualTo(list);
            assertThat(source.readableBytes()).as("the list's own framing consumed every byte").isZero();
        } finally {
            source.release();
        }
    }

    // --- A tree is bounded in depth, not only in width ------------------------------------------------

    @Test
    void aGroupNestedExactlyAtTheCeilingIsAccepted() {
        final PacketTree.Fields atCeiling = (PacketTree.Fields) chainOfDepth(PacketTree.MAX_TREE_DEPTH);

        assertThat(atCeiling.depth()).isEqualTo(PacketTree.MAX_TREE_DEPTH);
    }

    @Test
    void aGroupNestedOneLevelPastTheCeilingIsRefusedAsAViolationRatherThanOverflowingTheStack() {
        assertThatThrownBy(() -> chainOfDepth(PacketTree.MAX_TREE_DEPTH + 1))
                .isInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC6000");
    }

    @Test
    void aLeafAlwaysReportsADepthOfZero() {
        assertThat(new PacketTree.Bool(true).depth()).isZero();
        assertThat(new PacketTree.Bytes(new byte[]{1}, 8).depth()).isZero();
    }

    @Test
    void aGroupsCanonicalConstructorRefusesADepthThatDisagreesWithItsFields() {
        final List<PacketTree.NamedField> oneLeaf = List.of(
                new PacketTree.NamedField("alive", new PacketTree.Bool(true)));

        assertThatThrownBy(() -> new PacketTree.Fields(oneLeaf, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a caller's to assert");
    }

    // Builds a chain of nested single-field groups, each holding only the one built before it, so the
    // result is a PacketTree.Fields whose depth() is exactly the depth requested.
    private static PacketTree chainOfDepth(final int depth) {
        PacketTree node = new PacketTree.Bool(true);
        for (int level = 0; level < depth; level++) {
            node = new PacketTree.Fields(List.of(new PacketTree.NamedField("child", node)));
        }
        return node;
    }

    // --- A malformed field is a violation and never anything else ------------------------------------

    @Test
    void aTruncatedStringIsRefusedAsAViolationRatherThanAsAnIndexFailure() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{0x05, 0x68});
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            assertThatThrownBy(() -> PacketTree.readString(buffer, 96))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2004");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aStringLongerThanItsMaximumIsRefusedBeforeTheArrayForItExists() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeString("abcdef");
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            assertThatThrownBy(() -> PacketTree.readString(buffer, 4))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2003");
        } finally {
            bytes.release();
        }
    }

    // --- Helpers ---------------------------------------------------------------------------------------

    private static <T> T readFrom(final byte[] onTheWire, final Function<PacketBuffer, T> read) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(onTheWire.clone());
        try {
            return read.apply(PacketBuffer.wrapping(bytes));
        } finally {
            bytes.release();
        }
    }

    private static byte[] writtenBy(final PacketTree tree) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            tree.write(PacketBuffer.wrapping(bytes));
            final byte[] copy = new byte[bytes.readableBytes()];
            bytes.getBytes(bytes.readerIndex(), copy);
            return copy;
        } finally {
            bytes.release();
        }
    }
}
