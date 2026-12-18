package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

class SelfReferentialDepthTest {

    private static final Codec<Integer> ONE_INT = CodecCombinators.declaring(Codecs.VAR_INT, 1);

    // The self-referential composition spends two counts per level of nesting - one for the list and
    // one for the declaring(...) wrapper the hand-written glue enters through - so the deepest nesting
    // it accepts is half the limit. Written out as an expression rather than as 32 so that the two
    // move together, and pinned to 32 by a test of its own.
    private static final int DEEPEST_ACCEPTED_LEVELS = CodecCombinators.MAX_DECODE_DEPTH / 2;

    // A nest of one shape over the declared leaf spends one count for each wrapper and one for the
    // leaf, so this many wrappers is a composition exactly at the limit.
    private static final int DEEPEST_ACCEPTED_WRAPPERS = CodecCombinators.MAX_DECODE_DEPTH - 1;

    // The margin the measured stack ceiling has to keep over the depth the bound actually reaches.
    private static final int REQUIRED_MARGIN = 10;

    private static final int LEVELS_BEYOND_ANY_STACK = 500_000;

    // A code no catalog entry spends, so that a test can fail a decode with a violation without
    // borrowing a code that means something else.
    private static final DiagnosticCode INVENTED_CODE = new DiagnosticCode(9999);

    record Nest(@NotNull List<Nest> children) {
    }

    // --- A composition spelled out too deeply is refused where it is written -------------------------

    @Test
    void aCompositionSpelledOutOneLevelPastTheBoundIsRefusedWhenItIsBuilt() {
        assertThatThrownBy(() -> listNest(CodecCombinators.MAX_DECODE_DEPTH))
                .as("a bound that only fires while decoding accepts a composition here and refuses it "
                        + "on a connection, in the family that says a peer misbehaved")
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2013")
                .hasMessageContaining("would nest 65 composed decodes")
                .hasMessageContaining("at most 64");
    }

    @Test
    void theRefusalOfADeepCompositionNamesTheShapeThatWasBeingBuiltAndWhatToDoInstead() {
        assertThatThrownBy(() -> CodecCombinators.optional(listNest(DEEPEST_ACCEPTED_WRAPPERS)))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("An optional over a codec 64 levels deep")
                .hasMessageContaining("Flatten the composition");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyShapeThatCanCloseACycle")
    void aNestOfOneShapeOneLevelPastTheBoundIsRefusedByTheShapeThatWouldCloseIt(final String shape,
                                                                               final NestedShape nested) {
        assertThatThrownBy(() -> nested.codecFor(CodecCombinators.MAX_DECODE_DEPTH))
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2013")
                .hasMessageContaining("would nest 65 composed decodes");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyShapeThatCanCloseACycle")
    void aNestOfOneShapeExactlyAtTheBoundIsBuiltAndStillDecodes(final String shape,
                                                                final NestedShape nested) {
        final Codec<?> codec = nested.codecFor(DEEPEST_ACCEPTED_WRAPPERS);
        final ByteBuf bytes = nested.bytesFor(DEEPEST_ACCEPTED_WRAPPERS);

        try {
            assertThat(codec.decode(PacketBuffer.wrapping(bytes))).isNotNull();
        } finally {
            bytes.release();
        }
    }

    @Test
    void theDeepestCompositionThatCanBeBuiltDecodesTheBytesItsOwnEncoderProduced() {
        final Codec<Object> composition = widen(listNest(DEEPEST_ACCEPTED_WRAPPERS));
        final ByteBuf bytes = Unpooled.buffer();

        try {
            composition.encode(PacketBuffer.wrapping(bytes), nestedValue(DEEPEST_ACCEPTED_WRAPPERS));

            assertThat(composition.decode(PacketBuffer.wrapping(bytes)))
                    .as("a composition that encodes bytes its own decoder refuses is not round tripping, "
                            + "whichever family the refusal comes from")
                    .isEqualTo(nestedValue(DEEPEST_ACCEPTED_WRAPPERS));
        } finally {
            bytes.release();
        }
    }

    @Test
    void aCodecPassedThroughDeclaringSpendsALevelOfTheBoundLikeEveryOtherShape() {
        assertThatThrownBy(() -> listNest(CodecCombinators.MAX_DECODE_DEPTH))
                .as("64 lists over a declared leaf is 65 levels, because the leaf is one of them")
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageContaining("AC2013");

        assertThat(listNest(DEEPEST_ACCEPTED_WRAPPERS)).isNotNull();
    }

    // --- A cycle, which has no depth to measure until it decodes -------------------------------------

    @Test
    void aSelfReferentialCompositionFedFarMoreNestingThanTheBoundRaisesAViolationRatherThanAStackOverflowError() {
        final Codec<List<Nest>> composition = selfReferential();
        final ByteBuf bytes = nestedBytes(5_000);

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2012")
                    .hasMessageContaining("65 composed decodes deep")
                    .hasMessageContaining("at most 64 nested levels");
        } finally {
            bytes.release();
        }
    }

    @Test
    void theViolationTheBoundRaisesCarriesTheDepthCodeRatherThanAnyOtherCodeInTheBand() {
        final Codec<List<Nest>> composition = selfReferential();
        final ByteBuf bytes = nestedBytes(5_000);

        try {
            final ProtocolViolationException violation = catchViolation(
                    () -> composition.decode(PacketBuffer.wrapping(bytes)));

            assertThat(violation.code()).isEqualTo(Diagnostics.DECODE_NESTING_EXCEEDS_LIMIT);
        } finally {
            bytes.release();
        }
    }

    @Test
    void theViolationNamesTheShapeThatWasBeingReadRatherThanOnlyTheDepth() {
        final ByteBuf throughAList = nestedBytes(5_000);
        final ByteBuf throughDeclaringAlone = Unpooled.wrappedBuffer(new byte[]{0});
        final Codec<List<Nest>> closedByAList = selfReferential();
        final Codec<Nest> closedByDeclaringAlone = cycleClosedThroughDeclaringAlone();

        try {
            assertThatThrownBy(() -> closedByAList.decode(PacketBuffer.wrapping(throughAList)))
                    .as("a protocol of a hundred compositions otherwise reports a depth and a limit "
                            + "with nothing saying which composition reached them")
                    .hasMessageContaining("A list is being read");

            assertThatThrownBy(() -> closedByDeclaringAlone.decode(
                    PacketBuffer.wrapping(throughDeclaringAlone)))
                    .hasMessageContaining("A codec passed through declaring(...) is being read");
        } finally {
            throughAList.release();
            throughDeclaringAlone.release();
        }
    }

    @Test
    void aCycleClosedThroughDeclaringAloneIsBoundedThoughNoOtherShapeStandsBetweenItsTwoEnds() {
        final Codec<Nest> composition = cycleClosedThroughDeclaringAlone();
        final ByteBuf nothingToRead = Unpooled.wrappedBuffer(new byte[]{0});

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(nothingToRead)))
                    .as("the glue consumes no bytes, so nothing but the count stands between this "
                            + "composition and the stack")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2012");
        } finally {
            nothingToRead.release();
        }
    }

    @Test
    void aSelfReferentialCompositionNestedThirtyThreeLevelsDeepIsRefused() {
        final Codec<List<Nest>> composition = selfReferential();
        final ByteBuf bytes = nestedBytes(DEEPEST_ACCEPTED_LEVELS + 1);

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2012");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aSelfReferentialCompositionNestedThirtyTwoLevelsDeepStillDecodes() {
        assertThat(DEEPEST_ACCEPTED_LEVELS).isEqualTo(32);

        final Codec<List<Nest>> composition = selfReferential();
        final ByteBuf bytes = nestedBytes(DEEPEST_ACCEPTED_LEVELS);

        try {
            assertThat(depthOf(composition.decode(PacketBuffer.wrapping(bytes))))
                    .isEqualTo(DEEPEST_ACCEPTED_LEVELS);
        } finally {
            bytes.release();
        }
    }

    @Test
    void theBoundFiresThoughNothingButABufferIsEverPassedToDecode() {
        assertThat(decodeSignaturesOf(Codec.class))
                .as("a depth a caller passes is a depth the one call site that forgot can leave out")
                .containsExactly("decode(PacketBuffer)");

        final Codec<List<Nest>> composition = selfReferential();
        final ByteBuf bytes = nestedBytes(5_000);

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2012");
        } finally {
            bytes.release();
        }
    }

    // --- The counter goes back where it was, however the decode under it ended -----------------------

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyShapeOfFailureADecodeCanEndIn")
    void aDecodeThatFailedPartWayLeavesNoLevelBehindForTheNextDecodeOnThatThread(
            final String failure, final Class<? extends Throwable> thrown, final Codec<?> failing,
            final byte[] bytesPastTheCount) {
        final Codec<List<Object>> composition = CodecCombinators.list(widen(failing), 1);
        final ByteBuf failingBytes = Unpooled.wrappedBuffer(withCountOfOne(bytesPastTheCount));

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(failingBytes)))
                    .isInstanceOf(thrown)
                    .hasMessageContaining("refused");
        } finally {
            failingBytes.release();
        }

        assertTheCounterIsBackAtZero();
    }

    // A composition that spends exactly MAX_DECODE_DEPTH counts decodes only from a counter at zero,
    // so it refuses one level left behind. A self-referential nest spends two counts a level and would
    // let a leak of one go unseen.
    private static void assertTheCounterIsBackAtZero() {
        final Codec<?> saturating = listNest(DEEPEST_ACCEPTED_WRAPPERS);
        final ByteBuf bytes = listNestBytes(DEEPEST_ACCEPTED_WRAPPERS);

        try {
            assertThat(saturating.decode(PacketBuffer.wrapping(bytes)))
                    .as("a counter that leaks a level on a failure turns the first failure a "
                            + "connection sees into a permanent one for its event loop")
                    .isNotNull();
        } finally {
            bytes.release();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyShapeThatCanCloseACycle")
    void everyShapeGivesItsLevelBackWhenTheDecodeUnderItThrew(final String shape,
                                                              final NestedShape nested) {
        final Codec<?> composition = nested.wrap().apply(
                throwing(() -> new IllegalStateException("the element refused the bytes")));
        final ByteBuf bytes = nested.bytesFor(1);

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            bytes.release();
        }

        assertTheCounterIsBackAtZero();
    }

    @Test
    void aDecodeCutShortByATruncatedFrameLeavesNoLevelBehindEither() {
        final Codec<List<Nest>> composition = selfReferential();
        final ByteBuf truncated = Unpooled.wrappedBuffer(onesThenZero(20, false));

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(truncated)))
                    .isInstanceOf(ProtocolViolationException.class);
        } finally {
            truncated.release();
        }

        assertTheCounterIsBackAtZero();
    }

    @Test
    void aDecodeRefusedByTheBoundLeavesNoLevelBehindEither() {
        final Codec<List<Nest>> composition = selfReferential();
        final ByteBuf tooDeep = nestedBytes(5_000);

        try {
            assertThatThrownBy(() -> composition.decode(PacketBuffer.wrapping(tooDeep)))
                    .isInstanceOf(ProtocolViolationException.class);
        } finally {
            tooDeep.release();
        }

        assertTheCounterIsBackAtZero();
    }

    @Test
    void twoThreadsDecodingOneSharedCompositionAtTheDeepestAcceptedLevelDoNotShareACount()
            throws InterruptedException {
        final Codec<List<Nest>> shared = selfReferential();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CyclicBarrier startTogether = new CyclicBarrier(2);

        final Runnable decodeRepeatedly = () -> {
            try {
                startTogether.await();
                for (int round = 0; round < 2_000; round++) {
                    final ByteBuf bytes = nestedBytes(DEEPEST_ACCEPTED_LEVELS);
                    try {
                        shared.decode(PacketBuffer.wrapping(bytes));
                    } finally {
                        bytes.release();
                    }
                }
            } catch (final Throwable thrown) {
                failure.compareAndSet(null, thrown);
            }
        };

        final Thread first = new Thread(decodeRepeatedly, "depth-first");
        final Thread second = new Thread(decodeRepeatedly, "depth-second");
        first.start();
        second.start();
        first.join();
        second.join();

        assertThat(failure.get())
                .as("one counter shared by two event loops would refuse a composition each of them "
                        + "builds within the limit")
                .isNull();
    }

    // --- What neither check covers, written as a test rather than as a sentence ----------------------

    @Test
    void aHandWrittenCodecThatRecursesWithoutPassingThroughACombinatorIsNotBoundedByThisLimit() {
        final Outcome outcome = onAFreshThreadWithTheDefaultStack(() -> {
            final HandWrittenRecursion unbounded = new HandWrittenRecursion();
            final ByteBuf bytes = Unpooled.wrappedBuffer(onesThenZero(LEVELS_BEYOND_ANY_STACK, true));
            try {
                unbounded.decode(PacketBuffer.wrapping(bytes));
                return new Outcome(null, unbounded.entered);
            } catch (final StackOverflowError overflow) {
                return new Outcome(overflow, unbounded.entered);
            } finally {
                bytes.release();
            }
        });

        assertThat(outcome.thrown())
                .as("the limit counts decodes through codecs the combinators built and can count "
                        + "nothing else; a hand-written decode that calls itself is the gap, and it is "
                        + "documented rather than closed")
                .isInstanceOf(StackOverflowError.class);
        assertThat(outcome.levels()).isGreaterThan(CodecCombinators.MAX_DECODE_DEPTH);
    }

    @Test
    void encodingAValueNestedFarBeyondTheBoundIsNotCoveredByEitherCheckEither() {
        final Codec<List<Nest>> composition = selfReferential();
        final List<Nest> farDeeperThanAnyFrameCouldProduce = nestOfNests(100_000);

        final Outcome outcome = onAFreshThreadWithTheDefaultStack(() -> {
            final ByteBuf written = Unpooled.buffer();
            try {
                composition.encode(PacketBuffer.wrapping(written), farDeeperThanAnyFrameCouldProduce);
                return new Outcome(null, 0);
            } catch (final StackOverflowError overflow) {
                return new Outcome(overflow, 0);
            } finally {
                written.release();
            }
        });

        assertThat(outcome.thrown())
                .as("both checks are about a decode, and a value this deep is one the calling "
                        + "application built rather than one a peer sent")
                .isInstanceOf(StackOverflowError.class);
    }

    // --- The number the bound is set to, measured rather than remembered -----------------------------

    @Test
    void theBoundStopsADecodeAtLeastTenTimesShallowerThanTheStackItRunsOnAllows() {
        final Measurement measurement = onAFreshThreadWithTheDefaultStack(
                SelfReferentialDepthTest::measureTheStackCeilingAgainstTheBound);

        assertThat(measurement.framesBeforeOverflow())
                .as("the measurement is worth nothing unless the stack really was exhausted")
                .isPositive();

        assertThat(measurement.framesTheBoundAllows())
                .as("both sides are counted by reading a stack trace, so a virtual machine that "
                        + "omits traces, or one that truncates both samples at "
                        + "MaxJavaStackTraceDepth, measures zero frames a level and turns the margin "
                        + "below into a division that means nothing")
                .isPositive();

        assertThat(measurement.framesBeforeOverflow() / measurement.framesTheBoundAllows())
                .as("measured on this machine: a decode of one frame per level overflowed after %d "
                                + "frames, and the bound stops a composition after %d of its own",
                        measurement.framesBeforeOverflow(), measurement.framesTheBoundAllows())
                .isGreaterThanOrEqualTo(REQUIRED_MARGIN);
    }

    private static @NotNull Measurement measureTheStackCeilingAgainstTheBound() {
        final int probeFramesPerLevel = (framesReachedAt(200) - framesReachedAt(100)) / 100;
        final int levelsBeforeOverflow = levelsBeforeOverflow();
        final int compositionFramesPerLevel =
                (compositionFramesAtLevel(30) - compositionFramesAtLevel(10)) / 20;
        return new Measurement(levelsBeforeOverflow * probeFramesPerLevel,
                compositionFramesPerLevel * DEEPEST_ACCEPTED_LEVELS);
    }

    // Two samples rather than one absolute reading, so that the frames of the harness underneath both
    // of them cancel and what is left is the frames one level of the composition costs.
    private static int compositionFramesAtLevel(final int level) {
        final int[] entered = new int[1];
        final int[] framesAtThatLevel = new int[1];
        final Codec<List<Nest>> composition = selfReferential(() -> {
            entered[0]++;
            if (entered[0] == level) {
                framesAtThatLevel[0] = new Throwable().getStackTrace().length;
            }
        });
        // One level more than the sample, because the innermost list of a nest reads the terminating
        // count rather than another element, so the glue is entered one time fewer than there are lists.
        final ByteBuf bytes = nestedBytes(level + 1);
        try {
            composition.decode(PacketBuffer.wrapping(bytes));
            return framesAtThatLevel[0];
        } finally {
            bytes.release();
        }
    }

    private static int framesReachedAt(final int level) {
        final HandWrittenRecursion probe = new HandWrittenRecursion();
        probe.reportFramesAtLevel = level;
        final ByteBuf bytes = nestedBytes(level);
        try {
            probe.decode(PacketBuffer.wrapping(bytes));
            return probe.framesAtReportedLevel;
        } finally {
            bytes.release();
        }
    }

    private static int levelsBeforeOverflow() {
        final HandWrittenRecursion probe = new HandWrittenRecursion();
        final ByteBuf bytes = Unpooled.wrappedBuffer(onesThenZero(LEVELS_BEYOND_ANY_STACK, true));
        try {
            probe.decode(PacketBuffer.wrapping(bytes));
            return -1;
        } catch (final StackOverflowError overflow) {
            return probe.entered;
        } finally {
            bytes.release();
        }
    }

    // A fresh thread with stackSize 0 takes the virtual machine's default, which is the stack an event
    // loop runs on. Provoking a StackOverflowError anywhere else would measure the harness's stack.
    private static <T> T onAFreshThreadWithTheDefaultStack(final @NotNull ThrowingSupplier<T> work) {
        final AtomicReference<T> result = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread = new Thread(null, () -> {
            try {
                result.set(work.get());
            } catch (final Throwable thrown) {
                failure.set(thrown);
            }
        }, "depth-measurement", 0);
        thread.start();
        try {
            thread.join();
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return fail("the measurement thread was interrupted", interrupted);
        }
        if (failure.get() != null) {
            return fail("the measurement thread failed", failure.get());
        }
        return result.get();
    }

    private static @NotNull Codec<List<Nest>> selfReferential() {
        return selfReferential(() -> {
        });
    }

    @SuppressWarnings("unchecked")
    private static @NotNull Codec<List<Nest>> selfReferential(final @NotNull Runnable onEachLevel) {
        final Codec<List<Nest>>[] holder = (Codec<List<Nest>>[]) new Codec<?>[1];
        final Codec<Nest> glue = new Codec<>() {
            @Override
            public void encode(final @NotNull PacketBuffer buffer, final @NotNull Nest value) {
                holder[0].encode(buffer, value.children());
            }

            @Override
            public @NotNull Nest decode(final @NotNull PacketBuffer buffer) {
                onEachLevel.run();
                return new Nest(holder[0].decode(buffer));
            }
        };
        final Codec<List<Nest>> children = CodecCombinators.list(CodecCombinators.declaring(glue, 1), 1);
        holder[0] = children;
        return children;
    }

    // The cycle the count in declaring(...) was put there for: the glue reads nothing and reaches
    // straight back to the codec that wraps it, so no other shape stands between the two ends of it.
    @SuppressWarnings("unchecked")
    private static @NotNull Codec<Nest> cycleClosedThroughDeclaringAlone() {
        final Codec<Nest>[] holder = (Codec<Nest>[]) new Codec<?>[1];
        final Codec<Nest> glue = new Codec<>() {
            @Override
            public void encode(final @NotNull PacketBuffer buffer, final @NotNull Nest value) {
                throw new UnsupportedOperationException("the fixture is a cycle over no bytes at all");
            }

            @Override
            public @NotNull Nest decode(final @NotNull PacketBuffer buffer) {
                return new Nest(List.of(holder[0].decode(buffer)));
            }
        };
        final Codec<Nest> declared = CodecCombinators.declaring(glue, 1);
        holder[0] = declared;
        return declared;
    }

    private static @NotNull ByteBuf nestedBytes(final int levels) {
        return Unpooled.wrappedBuffer(onesThenZero(levels - 1, true));
    }

    private static byte[] onesThenZero(final int ones, final boolean terminate) {
        final byte[] bytes = new byte[terminate ? ones + 1 : ones];
        Arrays.fill(bytes, 0, ones, (byte) 1);
        return bytes;
    }

    private static byte[] withCountOfOne(final byte[] rest) {
        final byte[] bytes = new byte[rest.length + 1];
        bytes[0] = 1;
        System.arraycopy(rest, 0, bytes, 1, rest.length);
        return bytes;
    }

    private static int depthOf(final @NotNull List<Nest> children) {
        return children.isEmpty() ? 1 : 1 + depthOf(children.get(0).children());
    }

    private static @NotNull List<Nest> nestOfNests(final int levels) {
        List<Nest> nest = List.of();
        for (int level = 0; level < levels; level++) {
            nest = List.of(new Nest(nest));
        }
        return nest;
    }

    private static @NotNull Codec<?> listNest(final int levels) {
        Codec<Object> nested = widen(ONE_INT);
        for (int level = 0; level < levels; level++) {
            nested = widen(CodecCombinators.list(nested, 1));
        }
        return nested;
    }

    private static @NotNull ByteBuf listNestBytes(final int levels) {
        final byte[] bytes = new byte[levels + 1];
        Arrays.fill(bytes, 0, levels, (byte) 1);
        return Unpooled.wrappedBuffer(bytes);
    }

    private static @NotNull Object nestedValue(final int levels) {
        Object value = 0;
        for (int level = 0; level < levels; level++) {
            value = List.of(value);
        }
        return value;
    }

    private static @NotNull Stream<Arguments> everyShapeThatCanCloseACycle() {
        return Stream.of(
                arguments("list", new NestedShape(
                        child -> CodecCombinators.list(child, 1),
                        new byte[]{1})),
                arguments("map", new NestedShape(
                        child -> CodecCombinators.map(ONE_INT, child, 1),
                        new byte[]{1, 0})),
                arguments("optional", new NestedShape(
                        CodecCombinators::optional,
                        new byte[]{1})),
                arguments("union", new NestedShape(
                        SelfReferentialDepthTest::singleCaseUnion,
                        new byte[]{0})),
                arguments("record2", new NestedShape(
                        child -> CodecCombinators.record2(ONE_INT, value -> 0, child, value -> null,
                                (first, second) -> second),
                        new byte[]{0})),
                arguments("record3", new NestedShape(
                        child -> CodecCombinators.record3(ONE_INT, value -> 0, ONE_INT, value -> 0,
                                child, value -> null, (first, second, third) -> third),
                        new byte[]{0, 0})));
    }

    private static @NotNull Stream<Arguments> everyShapeOfFailureADecodeCanEndIn() {
        return Stream.of(
                Arguments.of("a violation", ProtocolViolationException.class,
                        throwing(() -> new ProtocolViolationException(INVENTED_CODE,
                                "the element refused its own bytes")),
                        new byte[]{}),
                Arguments.of("a runtime exception that is not a violation", IllegalStateException.class,
                        throwing(() -> new IllegalStateException("the element refused to be written")),
                        new byte[]{}),
                Arguments.of("an error", AssertionError.class,
                        throwing(() -> new AssertionError("the element refused and gave up")),
                        new byte[]{}),
                Arguments.of("an out of memory error", OutOfMemoryError.class,
                        throwing(() -> new OutOfMemoryError("the element refused for want of memory")),
                        new byte[]{}),
                Arguments.of("a record constructor throwing after both fields decoded",
                        IllegalStateException.class,
                        CodecCombinators.record2(ONE_INT, value -> 0, ONE_INT, value -> 0,
                                (first, second) -> {
                                    throw new IllegalStateException("the constructor refused the fields");
                                }),
                        new byte[]{0, 0}));
    }

    private static @NotNull Codec<Object> throwing(
            final @NotNull Supplier<Throwable> failure) {
        return CodecCombinators.declaring(new Codec<>() {
            @Override
            public void encode(final @NotNull PacketBuffer buffer, final @NotNull Object value) {
                throw new UnsupportedOperationException("the fixture exists to fail a decode");
            }

            @Override
            public @NotNull Object decode(final @NotNull PacketBuffer buffer) {
                return sneakyThrow(failure.get());
            }
        }, 1);
    }

    // An Error and an OutOfMemoryError have to leave a decode the way they would leave a real one, and
    // Codec.decode declares no checked exception to carry them through.
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> Object sneakyThrow(final @NotNull Throwable thrown) throws T {
        throw (T) thrown;
    }

    private static @NotNull Arguments arguments(final String name, final NestedShape shape) {
        return Arguments.of(name, shape);
    }

    private static @NotNull Codec<?> singleCaseUnion(final @NotNull Codec<Object> child) {
        final Map<OneTag, CodecCombinators.UnionCase<Object>> cases =
                Map.of(OneTag.ONLY, new CodecCombinators.UnionCase<>(Object.class, child));
        return CodecCombinators.union(OneTag.class, value -> OneTag.ONLY, cases);
    }

    // Every level of a nest has a different value type and Java has no way to spell a type that
    // changes with a loop counter. Only the depth matters here, never the value.
    @SuppressWarnings("unchecked")
    private static @NotNull Codec<Object> widen(final @NotNull Codec<?> codec) {
        return (Codec<Object>) codec;
    }

    private static @NotNull List<String> decodeSignaturesOf(final @NotNull Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> "decode".equals(method.getName()))
                .map(SelfReferentialDepthTest::signatureOf)
                .sorted()
                .toList();
    }

    private static @NotNull String signatureOf(final @NotNull Method method) {
        return Arrays.stream(method.getParameterTypes())
                .map(Class::getSimpleName)
                .reduce((left, right) -> left + "," + right)
                .map(parameters -> method.getName() + "(" + parameters + ")")
                .orElse(method.getName() + "()");
    }

    private static @NotNull ProtocolViolationException catchViolation(final @NotNull Runnable decode) {
        try {
            decode.run();
        } catch (final ProtocolViolationException violation) {
            return violation;
        }
        return fail("the decode was expected to be refused and was not");
    }

    enum OneTag {
        ONLY
    }

    record Measurement(int framesBeforeOverflow, int framesTheBoundAllows) {
    }

    record Outcome(Throwable thrown, int levels) {
    }

    @FunctionalInterface
    interface ThrowingSupplier<T> {
        T get();
    }

    // One shape wrapped around itself as many times as a test asks for, with the bytes one level of
    // it reads.
    record NestedShape(@NotNull Function<Codec<Object>, Codec<?>> wrap, byte @NotNull [] bytesPerLevel) {

        @NotNull
        Codec<?> codecFor(final int levels) {
            Codec<Object> nested = widen(ONE_INT);
            for (int level = 0; level < levels; level++) {
                nested = widen(this.wrap.apply(nested));
            }
            return nested;
        }

        @NotNull
        ByteBuf bytesFor(final int levels) {
            final byte[] bytes = new byte[levels * this.bytesPerLevel.length + 1];
            for (int level = 0; level < levels; level++) {
                System.arraycopy(this.bytesPerLevel, 0, bytes, level * this.bytesPerLevel.length,
                        this.bytesPerLevel.length);
            }
            return Unpooled.wrappedBuffer(bytes);
        }
    }

    // The gap neither check covers, written out so that the gap is a test rather than a sentence:
    // a decode that calls itself directly never passes through a codec the combinators built.
    static final class HandWrittenRecursion implements Codec<Nest> {

        int entered;
        int reportFramesAtLevel = -1;
        int framesAtReportedLevel;

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Nest value) {
            buffer.writeVarInt(value.children().size());
            for (final Nest child : value.children()) {
                encode(buffer, child);
            }
        }

        @Override
        public @NotNull Nest decode(final @NotNull PacketBuffer buffer) {
            this.entered++;
            if (this.entered == this.reportFramesAtLevel) {
                this.framesAtReportedLevel = new Throwable().getStackTrace().length;
            }
            final int count = buffer.readVarInt();
            final List<Nest> children = new ArrayList<>(Math.min(count, buffer.readableBytes()));
            for (int index = 0; index < count; index++) {
                children.add(decode(buffer));
            }
            return new Nest(children);
        }
    }
}
