package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What a composition refuses, when it refuses it, and what the bytes it writes look like.
 *
 * <p>The arithmetic comes first: two maximums that are each reasonable multiply into one that is
 * not, and every such refusal is a definition error rather than a violation, because nobody
 * misbehaved.
 *
 * <p>The golden encodings are not optional. Round trip, canonicity and split invariance all compare
 * a codec against its own inverse, so a composition that wrote its two fields in one order and read
 * them back in the other would pass every one of them. Only a known value against known bytes sees
 * that, and it is a defect this module has already had once.
 */
class CodecCombinatorsTest {

    /**
     * Written outside this class, so it declares nothing about what it yields.
     */
    private static final Codec<Integer> HAND_WRITTEN = new HandWrittenCodec();

    private static final Codec<Integer> ONE_INT = CodecCombinators.declaring(Codecs.VAR_INT, 1);

    // --- The count-bearing combinators, and the maximum none of them has an overload without ---------

    @Test
    void aListCodecCannotBeBuiltWithAMaximumThatBoundsNothing() {
        assertThatThrownBy(() -> CodecCombinators.list(ONE_INT, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxElements")
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aMapCodecCannotBeBuiltWithANegativeMaximum() {
        assertThatThrownBy(() -> CodecCombinators.map(ONE_INT, ONE_INT, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxEntries")
                .hasMessageContaining("greater than zero");
    }

    @Test
    void everyCombinatorThatReadsACountTakesAMaximumAndNoneHasAnOverloadWithoutOne() {
        assertThat(publicFactorySignatures())
                .containsExactlyInAnyOrder(
                        "declaring(Codec,int)",
                        "list(Codec,int)",
                        "map(Codec,Codec,int)",
                        "optional(Codec)",
                        "union(Class,Function,Map)",
                        "record2(Codec,Function,Codec,Function,BiFunction)",
                        "record3(Codec,Function,Codec,Function,Codec,Function,Constructor3)");

        assertThat(publicFactorySignatures().stream().filter(signature -> signature.startsWith("list(")))
                .as("every overload of list takes a maximum as its last argument")
                .allMatch(signature -> signature.endsWith(",int)"));
        assertThat(publicFactorySignatures().stream().filter(signature -> signature.startsWith("map(")))
                .as("every overload of map takes a maximum as its last argument")
                .allMatch(signature -> signature.endsWith(",int)"));
    }

    // --- The budget, worked out when the composition is built ----------------------------------------

    @Test
    void aListOfListsWhoseProductExceedsTheCeilingIsRefusedWhenTheCompositionIsBuilt() {
        final Codec<List<Integer>> thousandInts = CodecCombinators.list(ONE_INT, 1000);

        assertThatThrownBy(() -> CodecCombinators.list(thousandInts, 1000))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining("1000")
                .hasMessageContaining("1000000")
                .hasMessageContaining("65536")
                .hasMessageContaining("Fix:");
    }

    @Test
    void theRefusedCompositionReportsOneProblemCarryingTheBudgetCodeAndAnActionLine() {
        final Codec<List<Integer>> thousandInts = CodecCombinators.list(ONE_INT, 1000);

        final ProtocolDefinitionException refusal = catchDefinitionException(
                () -> CodecCombinators.list(thousandInts, 1000));

        assertThat(refusal.problems()).singleElement()
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.COMPOSED_ELEMENT_BUDGET_REFUSED);
                    assertThat(problem.description()).contains("1000000");
                    assertThat(problem.action()).isNotBlank();
                });
    }

    @Test
    void eachOfTheTwoLimitsThatMultiplyPastTheCeilingIsAcceptableOnItsOwn() {
        assertThat(CodecCombinators.list(ONE_INT, 1000)).isNotNull();
        assertThat(CodecCombinators.list(CodecCombinators.declaring(HAND_WRITTEN, 1000), 1)).isNotNull();
    }

    @Test
    void aCompositionThatWorksOutToExactlyTheCeilingIsAccepted() {
        final Codec<List<Integer>> inner = CodecCombinators.list(ONE_INT, 256);

        assertThat(CodecCombinators.list(inner, 256))
                .as("256 * 256 is 65536, which is the ceiling and not past it")
                .isNotNull();
    }

    @Test
    void aCompositionOneElementPastTheCeilingIsRefused() {
        final Codec<List<Integer>> inner = CodecCombinators.list(ONE_INT, 256);

        assertThatThrownBy(() -> CodecCombinators.list(inner, 257))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("65792")
                .hasMessageContaining("65536");
    }

    @Test
    void aMapCountsItsKeyAndItsValueSeparatelyWhenTheBudgetIsWorkedOut() {
        assertThatThrownBy(() -> CodecCombinators.map(ONE_INT, ONE_INT, 40_000))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("80000")
                .hasMessageContaining("65536");
    }

    @Test
    void aRecordWhoseFieldsSumPastTheCeilingIsRefused() {
        final Codec<List<Integer>> half = CodecCombinators.list(ONE_INT, 40_000);

        assertThatThrownBy(() -> CodecCombinators.record2(half, TwoLists::first, half, TwoLists::second,
                TwoLists::new))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("80000")
                .hasMessageContaining("65536");
    }

    @Test
    void aUnionBudgetsForTheLargestOfItsCasesRatherThanForAllOfThem() {
        final Codec<Integer> big = CodecCombinators.declaring(new HandWrittenCodec(), 60_000);
        final Codec<Long> alsoBig = CodecCombinators.declaring(new HandWrittenLongCodec(), 60_000);

        final Codec<Number> either = CodecCombinators.union(TwoCases.class,
                value -> value instanceof Integer ? TwoCases.FIRST : TwoCases.SECOND,
                Map.of(TwoCases.FIRST, new CodecCombinators.UnionCase<>(Integer.class, big),
                        TwoCases.SECOND, new CodecCombinators.UnionCase<>(Long.class, alsoBig)));

        assertThat(either)
                .as("60000 and 60000 sum past the ceiling, but only one case is ever decoded")
                .isNotNull();
    }

    @Test
    void aUnionWithTwoCasesCarryingTheSameJavaTypeIsRefusedAtConstruction() {
        assertThatThrownBy(() -> CodecCombinators.union(TwoCases.class, value -> TwoCases.FIRST,
                Map.of(TwoCases.FIRST, new CodecCombinators.UnionCase<>(Integer.class, ONE_INT),
                        TwoCases.SECOND, new CodecCombinators.UnionCase<>(Integer.class, ONE_INT))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("FIRST")
                .hasMessageContaining("SECOND")
                .hasMessageContaining(Integer.class.getName());
    }

    // --- Every shape's declared bound is what a parent actually multiplies ---------------------------

    @Test
    void anOptionalDeclaresItsElementsBoundRatherThanOne() {
        final Codec<Integer> big = CodecCombinators.declaring(new HandWrittenCodec(), 40_000);
        final Codec<Optional<Integer>> optionalBig = CodecCombinators.optional(big);

        assertThatThrownBy(() -> CodecCombinators.list(optionalBig, 2))
                .as("2 * 40000 is 80000, past the ceiling - a bound of 1 would leave 2 * 1, well within it")
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining("80000")
                .hasMessageContaining("65536");
    }

    @Test
    void aUnionDeclaresTheLargestOfItsCasesRatherThanOne() {
        final Codec<Integer> big = CodecCombinators.declaring(new HandWrittenCodec(), 40_000);
        final Codec<Long> alsoBig = CodecCombinators.declaring(new HandWrittenLongCodec(), 40_000);
        final Codec<Number> either = CodecCombinators.union(TwoCases.class,
                value -> value instanceof Integer ? TwoCases.FIRST : TwoCases.SECOND,
                Map.of(TwoCases.FIRST, new CodecCombinators.UnionCase<>(Integer.class, big),
                        TwoCases.SECOND, new CodecCombinators.UnionCase<>(Long.class, alsoBig)));

        assertThatThrownBy(() -> CodecCombinators.list(either, 2))
                .as("2 * 40000 is 80000, past the ceiling - a bound of 1 would leave 2 * 1, well within it")
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining("80000")
                .hasMessageContaining("65536");
    }

    @Test
    void aRecord2DeclaresTheSumOfItsFieldsRatherThanOne() {
        final Codec<Integer> firstField = CodecCombinators.declaring(new HandWrittenCodec(), 20_000);
        final Codec<Integer> secondField = CodecCombinators.declaring(new HandWrittenCodec(), 20_000);
        final Codec<TwoInts> pair = CodecCombinators.record2(
                firstField, TwoInts::first, secondField, TwoInts::second, TwoInts::new);

        assertThatThrownBy(() -> CodecCombinators.list(pair, 2))
                .as("2 * 40000 is 80000, past the ceiling - a bound of 1 would leave 2 * 1, well within it")
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining("80000")
                .hasMessageContaining("65536");
    }

    @Test
    void aRecord3DeclaresTheSumOfItsFieldsRatherThanOne() {
        final Codec<Integer> firstField = CodecCombinators.declaring(new HandWrittenCodec(), 15_000);
        final Codec<Integer> secondField = CodecCombinators.declaring(new HandWrittenCodec(), 15_000);
        final Codec<Integer> thirdField = CodecCombinators.declaring(new HandWrittenCodec(), 15_000);
        final Codec<ThreeInts> triple = CodecCombinators.record3(firstField, ThreeInts::first,
                secondField, ThreeInts::second, thirdField, ThreeInts::third, ThreeInts::new);

        assertThatThrownBy(() -> CodecCombinators.list(triple, 2))
                .as("2 * 45000 is 90000, past the ceiling - a bound of 1 would leave 2 * 1, well within it")
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining("90000")
                .hasMessageContaining("65536");
    }

    // --- A codec written by hand has to state what it yields ------------------------------------------

    @Test
    void composingAHandWrittenCodecWithoutStatingItsElementBoundIsRefused() {
        assertThatThrownBy(() -> CodecCombinators.list(HAND_WRITTEN, 8))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining(HandWrittenCodec.class.getName())
                .hasMessageContaining("declaring(codec, maxElements)");
    }

    @Test
    void theRefusalOfAnUndeclaredCodecBuildsNothingRatherThanDefaultingToANumber() {
        final ProtocolDefinitionException refusal = catchDefinitionException(
                () -> CodecCombinators.map(HAND_WRITTEN, ONE_INT, 8));

        assertThat(refusal.problems()).singleElement()
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo(Diagnostics.COMPOSED_ELEMENT_BUDGET_REFUSED);
                    assertThat(problem.description()).contains("key");
                    assertThat(problem.action()).contains("declaring(codec, maxElements)");
                });
    }

    @Test
    void aHandWrittenCodecComposesOnceItsBoundIsStated() {
        final Codec<List<Integer>> list = CodecCombinators.list(CodecCombinators.declaring(HAND_WRITTEN, 1), 8);

        final ByteBuf bytes = Unpooled.buffer();
        try {
            list.encode(PacketBuffer.wrapping(bytes), List.of(1, 2));

            assertThat(list.decode(PacketBuffer.wrapping(bytes))).containsExactly(1, 2);
        } finally {
            bytes.release();
        }
    }

    @Test
    void statingABoundForACodecThisClassAlreadyComposedIsRefused() {
        final Codec<List<Integer>> composed = CodecCombinators.list(ONE_INT, 1000);

        assertThatThrownBy(() -> CodecCombinators.declaring(composed, 1))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining("1000");
    }

    @Test
    void aStatedBoundLargerThanTheCeilingIsRefusedWhereItIsStated() {
        assertThatThrownBy(() -> CodecCombinators.declaring(HAND_WRITTEN, MAX + 1))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("65537")
                .hasMessageContaining("65536");
    }

    @Test
    void aStatedBoundOfZeroIsRefusedAsAnArgumentRatherThanAsADefinitionError() {
        assertThatThrownBy(() -> CodecCombinators.declaring(HAND_WRITTEN, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
    }

    // --- What a decode refuses, and in which family ---------------------------------------------------

    @Test
    void aListDeclaringMoreElementsThanItsMaximumIsRefusedAsAViolationBeforeTheListExists() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarInt(5000);

            assertThatThrownBy(() -> CodecCombinators.list(ONE_INT, 4).decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2007")
                    .hasMessageContaining("5000")
                    .hasMessageContaining("4");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aListDecodingExactlyItsMaximumSucceedsAndOneMoreIsRefused() {
        final ByteBuf exact = Unpooled.buffer();
        final ByteBuf overByOne = Unpooled.buffer();
        try {
            final PacketBuffer exactBuffer = PacketBuffer.wrapping(exact);
            exactBuffer.writeVarInt(4);
            for (int value = 0; value < 4; value++) {
                ONE_INT.encode(exactBuffer, value);
            }

            assertThat(CodecCombinators.list(ONE_INT, 4).decode(PacketBuffer.wrapping(exact)))
                    .as("a count exactly at the maximum decodes")
                    .containsExactly(0, 1, 2, 3);

            PacketBuffer.wrapping(overByOne).writeVarInt(5);

            assertThatThrownBy(() -> CodecCombinators.list(ONE_INT, 4).decode(PacketBuffer.wrapping(overByOne)))
                    .as("a count one past the maximum is refused")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2007")
                    .hasMessageContaining("5")
                    .hasMessageContaining("4");
        } finally {
            exact.release();
            overByOne.release();
        }
    }

    @Test
    void aMapDecodingExactlyItsMaximumSucceedsAndOneMoreIsRefused() {
        final ByteBuf exact = Unpooled.buffer();
        final ByteBuf overByOne = Unpooled.buffer();
        try {
            final PacketBuffer exactBuffer = PacketBuffer.wrapping(exact);
            exactBuffer.writeVarInt(4);
            for (int value = 0; value < 4; value++) {
                ONE_INT.encode(exactBuffer, value);
                ONE_INT.encode(exactBuffer, value + 100);
            }

            assertThat(CodecCombinators.map(ONE_INT, ONE_INT, 4).decode(PacketBuffer.wrapping(exact)))
                    .as("a count exactly at the maximum decodes")
                    .hasSize(4);

            PacketBuffer.wrapping(overByOne).writeVarInt(5);

            assertThatThrownBy(() -> CodecCombinators.map(ONE_INT, ONE_INT, 4)
                    .decode(PacketBuffer.wrapping(overByOne)))
                    .as("a count one past the maximum is refused")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2007")
                    .hasMessageContaining("5")
                    .hasMessageContaining("4");
        } finally {
            exact.release();
            overByOne.release();
        }
    }

    @Test
    void listAndMapCapTheirInitialCapacityByWhatTheBufferActuallyHolds() throws Exception {
        final Method cappedInitialCapacity =
                CodecCombinators.class.getDeclaredMethod("cappedInitialCapacity", int.class, PacketBuffer.class);
        cappedInitialCapacity.setAccessible(true);

        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            buffer.writeVarInt(65_536);
            assertThat(buffer.readVarInt())
                    .as("the count itself, consumed the way the real decode consumes it")
                    .isEqualTo(65_536);
            assertThat(buffer.readableBytes())
                    .as("nothing is left behind the count")
                    .isZero();

            final int capacity = (int) cappedInitialCapacity.invoke(null, 65_536, buffer);

            assertThat(capacity)
                    .as("a declared count of 65536 over a buffer with no bytes behind it caps at 0, "
                            + "not at 65536")
                    .isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aDeclaredCountSmallerThanTheReadableBytesIsNotCappedFurther() throws Exception {
        final Method cappedInitialCapacity =
                CodecCombinators.class.getDeclaredMethod("cappedInitialCapacity", int.class, PacketBuffer.class);
        cappedInitialCapacity.setAccessible(true);

        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeLong(0L);
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            final int capacity = (int) cappedInitialCapacity.invoke(null, 3, buffer);

            assertThat(capacity).isEqualTo(3);
        } finally {
            bytes.release();
        }
    }

    @Test
    void anOverLongCountIsRefusedWithoutReadingASingleElement() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            buffer.writeVarInt(5000);
            final int countBytes = bytes.readableBytes();
            buffer.writeVarInt(1);
            buffer.writeVarInt(2);
            buffer.writeVarInt(3);
            final int elementBytes = bytes.readableBytes() - countBytes;

            assertThatThrownBy(() -> CodecCombinators.list(ONE_INT, 4).decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class);

            assertThat(bytes.readableBytes())
                    .as("the elements behind the over-long count were never read")
                    .isEqualTo(elementBytes);
        } finally {
            bytes.release();
        }
    }

    @Test
    void aMapDeclaringMoreEntriesThanItsMaximumIsRefusedAsAViolation() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarInt(99);

            assertThatThrownBy(() -> CodecCombinators.map(ONE_INT, ONE_INT, 4)
                    .decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2007")
                    .hasMessageContaining("99");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aMapCarryingTheSameKeyTwiceIsRefusedRatherThanResolved() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            buffer.writeVarInt(2);
            buffer.writeVarInt(7);
            buffer.writeVarInt(1);
            buffer.writeVarInt(7);
            buffer.writeVarInt(2);

            assertThatThrownBy(() -> CodecCombinators.map(ONE_INT, ONE_INT, 4)
                    .decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2008")
                    .hasMessageContaining("entry 2 of 2")
                    .hasMessageContaining("1 bytes long")
                    .hasMessageNotContaining("carries the key");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aMapCarryingATwoHundredThousandCharacterDuplicateKeyProducesAShortMessage() {
        final Codec<String> hugeKey = CodecCombinators.declaring(Codecs.string(200_000), 1);
        final String duplicateKey = "\n".repeat(200_000);
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            buffer.writeVarInt(2);
            hugeKey.encode(buffer, duplicateKey);
            ONE_INT.encode(buffer, 1);
            hugeKey.encode(buffer, duplicateKey);
            ONE_INT.encode(buffer, 2);

            final ProtocolViolationException violation = catchViolationException(
                    () -> CodecCombinators.map(hugeKey, ONE_INT, 4).decode(PacketBuffer.wrapping(bytes)));

            assertThat(violation.getMessage())
                    .as("the message names the key's encoded size rather than embedding 200,000 newlines")
                    .doesNotContain(duplicateKey)
                    .doesNotContain("\n\n")
                    .contains("bytes long")
                    .hasSizeLessThan(300);
        } finally {
            bytes.release();
        }
    }

    @Test
    void encodingAListLongerThanItsMaximumIsTheCallersMistakeRatherThanThePeersFault() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> CodecCombinators.list(ONE_INT, 2)
                    .encode(PacketBuffer.wrapping(bytes), List.of(1, 2, 3)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("3")
                    .hasMessageContaining("2");
        } finally {
            bytes.release();
        }
    }

    @Test
    void encodingAMapLargerThanItsMaximumIsTheCallersMistake() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> CodecCombinators.map(ONE_INT, ONE_INT, 1)
                    .encode(PacketBuffer.wrapping(bytes), Map.of(1, 1, 2, 2)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("2")
                    .hasMessageContaining("1");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aDecodeThatFailsPartWayThroughLeavesTheBytesItAlreadyReadConsumed() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{0x03, 0x01, 0x02});
        try {
            assertThatThrownBy(() -> CodecCombinators.list(ONE_INT, 8).decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2004");

            assertThat(bytes.readableBytes())
                    .as("the count and the two elements that did decode stay consumed")
                    .isZero();
        } finally {
            bytes.release();
        }
    }

    // --- Unions -----------------------------------------------------------------------------------

    @Test
    void aUnionNeedsACaseForEveryConstantOfItsDiscriminator() {
        assertThatThrownBy(() -> CodecCombinators.union(TwoCases.class, value -> TwoCases.FIRST,
                Map.of(TwoCases.FIRST, new CodecCombinators.UnionCase<>(Integer.class, ONE_INT))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SECOND");
    }

    @Test
    void aUnionTagNamingNoConstantIsRefusedAsAViolation() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{0x07, 0x01});
        try {
            assertThatThrownBy(() -> shapeCodec().decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2006");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aClassifierThatNamesTheWrongCaseIsRefusedNamingBothTypes() {
        final Codec<Shape> confused = CodecCombinators.union(ShapeKind.class, shape -> ShapeKind.SQUARE,
                Map.of(ShapeKind.CIRCLE, new CodecCombinators.UnionCase<>(Circle.class, CIRCLE_CODEC),
                        ShapeKind.SQUARE, new CodecCombinators.UnionCase<>(Square.class, SQUARE_CODEC)));

        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> confused.encode(PacketBuffer.wrapping(bytes), new Circle(3)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(Circle.class.getName())
                    .hasMessageContaining(Square.class.getName());
        } finally {
            bytes.release();
        }
    }

    // --- A known encoding per shape, because every property compares a codec against itself ----------

    @Test
    void aListWritesItsCountBeforeItsElementsInTheKnownByteLayout() {
        assertThat(encodedBy(CodecCombinators.list(ONE_INT, 4), List.of(1, 300, 3)))
                .containsExactly(0x03, 0x01, 0xAC, 0x02, 0x03);
    }

    @Test
    void aMapWritesItsCountThenEachKeyBeforeItsValueInTheKnownByteLayout() {
        final Map<String, Integer> entries = new LinkedHashMap<>();
        entries.put("a", 1);
        entries.put("b", 300);

        assertThat(encodedBy(CodecCombinators.map(SHORT_NAME, ONE_INT, 4), entries))
                .containsExactly(0x02, 0x01, 0x61, 0x01, 0x01, 0x62, 0xAC, 0x02);
    }

    @Test
    void anOptionalWritesItsPresenceByteBeforeTheValueAndNothingWhenThereIsNone() {
        final Codec<Optional<String>> codec = CodecCombinators.optional(SHORT_NAME);

        assertThat(encodedBy(codec, Optional.of("hi"))).containsExactly(0x01, 0x02, 0x68, 0x69);
        assertThat(encodedBy(codec, Optional.<String>empty())).containsExactly(0x00);
    }

    @Test
    void aUnionWritesItsTagBeforeTheCaseInTheKnownByteLayout() {
        assertThat(encodedBy(shapeCodec(), new Circle(7))).containsExactly(0x00, 0x07);
        assertThat(encodedBy(shapeCodec(), new Square("hi", 5))).containsExactly(0x01, 0x02, 0x68, 0x69, 0x05);
    }

    @Test
    void aRecordOfTwoFieldsWritesThemInTheOrderTheyWereGiven() {
        assertThat(encodedBy(greetingCodec(), new Greeting("hi", 5)))
                .containsExactly(0x02, 0x68, 0x69, 0x05);
    }

    @Test
    void aRecordOfThreeFieldsWritesThemInTheOrderTheyWereGiven() {
        assertThat(encodedBy(placementCodec(), new Placement("hi", 5, -1)))
                .containsExactly(0x02, 0x68, 0x69, 0x05, 0x01);
    }

    @Test
    void aRecordNestedInsideARecordWritesTheSameBytesAsItsFieldsWrittenInPlace() {
        final Codec<Greeting> inner = greetingCodec();
        final Codec<Placement> asTwoPlusOne = CodecCombinators.record2(
                inner, placement -> new Greeting(placement.name(), placement.repeat()),
                CodecCombinators.declaring(Codecs.VAR_INT_ZIG_ZAG, 1), Placement::offset,
                (greeting, offset) -> new Placement(greeting.name(), greeting.repeat(), offset));

        assertThat(encodedBy(asTwoPlusOne, new Placement("hi", 5, -1)))
                .isEqualTo(encodedBy(placementCodec(), new Placement("hi", 5, -1)));
    }

    // --- Fixtures ------------------------------------------------------------------------------------

    private static final int MAX = CodecCombinators.MAX_COMPOSED_ELEMENTS;

    private static final Codec<String> SHORT_NAME = CodecCombinators.declaring(Codecs.string(16), 1);

    private static final Codec<Circle> CIRCLE_CODEC = CodecCombinators.declaring(new CircleCodec(), 1);

    private static final Codec<Square> SQUARE_CODEC = CodecCombinators.record2(
            SHORT_NAME, Square::label, ONE_INT, Square::side, Square::new);

    private static Codec<Shape> shapeCodec() {
        return CodecCombinators.union(ShapeKind.class, Shape::kind,
                Map.of(ShapeKind.CIRCLE, new CodecCombinators.UnionCase<>(Circle.class, CIRCLE_CODEC),
                        ShapeKind.SQUARE, new CodecCombinators.UnionCase<>(Square.class, SQUARE_CODEC)));
    }

    private static Codec<Greeting> greetingCodec() {
        return CodecCombinators.record2(SHORT_NAME, Greeting::name, ONE_INT, Greeting::repeat, Greeting::new);
    }

    private static Codec<Placement> placementCodec() {
        return CodecCombinators.record3(SHORT_NAME, Placement::name, ONE_INT, Placement::repeat,
                CodecCombinators.declaring(Codecs.VAR_INT_ZIG_ZAG, 1), Placement::offset, Placement::new);
    }

    private static ProtocolDefinitionException catchDefinitionException(final @NotNull Runnable composition) {
        try {
            composition.run();
        } catch (final ProtocolDefinitionException refusal) {
            return refusal;
        }
        throw new AssertionError("The composition was accepted where it should have been refused.");
    }

    private static ProtocolViolationException catchViolationException(final @NotNull Runnable decode) {
        try {
            decode.run();
        } catch (final ProtocolViolationException violation) {
            return violation;
        }
        throw new AssertionError("The decode was accepted where it should have been refused.");
    }

    private static Set<String> publicFactorySignatures() {
        return Arrays.stream(CodecCombinators.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .map(CodecCombinatorsTest::signatureOf)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static String signatureOf(final Method method) {
        return Arrays.stream(method.getParameterTypes())
                .map(Class::getSimpleName)
                .collect(Collectors.joining(",", method.getName() + "(", ")"));
    }

    private static <T> byte[] encodedBy(final Codec<T> codec, final T value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            codec.encode(PacketBuffer.wrapping(bytes), value);
            final byte[] copy = new byte[bytes.readableBytes()];
            bytes.getBytes(bytes.readerIndex(), copy);
            return copy;
        } finally {
            bytes.release();
        }
    }

    private enum TwoCases {
        FIRST,
        SECOND
    }

    private enum ShapeKind {
        CIRCLE,
        SQUARE
    }

    private sealed interface Shape permits Circle, Square {

        @NotNull
        ShapeKind kind();
    }

    private record Circle(int radius) implements Shape {

        @Override
        public @NotNull ShapeKind kind() {
            return ShapeKind.CIRCLE;
        }
    }

    private record Square(@NotNull String label, int side) implements Shape {

        @Override
        public @NotNull ShapeKind kind() {
            return ShapeKind.SQUARE;
        }
    }

    private record Greeting(@NotNull String name, int repeat) {
    }

    private record Placement(@NotNull String name, int repeat, int offset) {
    }

    /**
     * Two fields of the same shape, so that a record's budget can be pushed past the ceiling by its
     * fields alone.
     */
    private record TwoLists(@NotNull List<Integer> first, @NotNull List<Integer> second) {
    }

    private record TwoInts(int first, int second) {
    }

    private record ThreeInts(int first, int second, int third) {
    }

    /**
     * Written the way a caller writes one, outside this class and therefore saying nothing about what
     * it yields.
     */
    private static final class HandWrittenCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarInt();
        }
    }

    /**
     * The same shape over a different Java type, so that a union of two hand-written cases does not
     * trip the "no two cases share a type" check.
     */
    private static final class HandWrittenLongCodec implements Codec<Long> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Long value) {
            buffer.writeVarLong(value);
        }

        @Override
        public @NotNull Long decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarLong();
        }
    }

    private static final class CircleCodec implements Codec<Circle> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Circle value) {
            buffer.writeVarInt(value.radius());
        }

        @Override
        public @NotNull Circle decode(final @NotNull PacketBuffer buffer) {
            return new Circle(buffer.readVarInt());
        }
    }
}
