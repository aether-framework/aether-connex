package de.splatgames.aether.connex.testkit.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class CodecPropertiesTest {

    private static final int LABEL_MAX_BYTES = 64;

    private static final int ONE_BYTE_VAR_INT_LIMIT = 128;

    private static final int BYTE_VALUES = 256;

    private static final int LARGE_VALUE_BYTES = 2048;

    private static final float NAN_FLOAT_WITH_A_PAYLOAD = Float.intBitsToFloat(0x7fc0_0001);

    private static final double NAN_DOUBLE_WITH_A_PAYLOAD = Double.longBitsToDouble(0x7ff8_0000_0000_0001L);

    private static final CodecProperties.Values<Flagged> FLAGGED =
            random -> new Flagged(random.nextBoolean(), "label" + random.nextInt(1000));

    private static final CodecProperties.Values<Integer> ONE_BYTE_NUMBERS =
            random -> random.nextInt(ONE_BYTE_VAR_INT_LIMIT);

    private static final CodecProperties.Values<Integer> BYTES =
            random -> random.nextInt(BYTE_VALUES);

    private static final CodecProperties.Values<Tagged> TAGGED_ONE_BYTE_NUMBERS =
            random -> new Tagged(1 + random.nextInt(ONE_BYTE_VAR_INT_LIMIT - 1),
                    1 + random.nextInt(ONE_BYTE_VAR_INT_LIMIT - 1));

    private static final CodecProperties.Values<Tagged> TAGGED_BYTES =
            random -> new Tagged(random.nextInt(BYTE_VALUES), random.nextInt(BYTE_VALUES));

    @Test
    void aWellBehavedCodecSatisfiesAllFourProperties() {
        assertThatCode(() -> CodecProperties.checkAll(new CanonicalFlaggedCodec(), FLAGGED))
                .doesNotThrowAnyException();
    }

    @Test
    void aCodecThatAcceptsTwoSpellingsOfOneFlagFailsCanonicityAndPassesTheOtherThree() {
        final Codec<Flagged> permissive = new PermissiveFlaggedCodec();

        assertThatThrownBy(() -> CodecProperties.canonicity(permissive, FLAGGED))
                .isInstanceOf(CodecProperties.Falsification.class)
                .hasMessageContaining("CANONICITY");
        assertThatCode(() -> CodecProperties.roundTrip(permissive, FLAGGED)).doesNotThrowAnyException();
        assertThatCode(() -> CodecProperties.splitInvariance(permissive, FLAGGED)).doesNotThrowAnyException();
        assertThatCode(() -> CodecProperties.progress(permissive, FLAGGED)).doesNotThrowAnyException();
    }

    @Test
    void checkAllNamesTheOnePropertyThatDoesNotHoldRatherThanTheFirstOneItRan() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.checkAll(new PermissiveFlaggedCodec(), FLAGGED));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.CANONICITY);
    }

    @Test
    void aFailedCanonicityReportsThePropertyTheSeedBytesAndHowToReproduceTheRun() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.canonicity(new PermissiveFlaggedCodec(), FLAGGED));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.CANONICITY);
        assertThat(falsified.input()).isInstanceOf(byte[].class);
        assertThat(falsified.seed()).isEqualTo(CodecProperties.DEFAULT_SEED);
        assertThat(falsified.trial()).isBetween(1, falsified.trials());
        assertThat(falsified)
                .hasMessageContaining("CANONICITY")
                .hasMessageContaining(Arrays.toString((byte[]) falsified.input()))
                .hasMessageContaining("one value has two encodings")
                .hasMessageContaining("-D" + CodecProperties.SEED_PROPERTY + "=" + CodecProperties.DEFAULT_SEED);
    }

    @Test
    void aFailedRoundTripReportsThePropertyAndTheValueItFailedOn() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.roundTrip(new OffByOneCodec(), ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.ROUND_TRIP);
        assertThat(falsified.input()).isInstanceOf(Integer.class);
        assertThat(falsified)
                .hasMessageContaining("ROUND_TRIP")
                .hasMessageContaining("from an encoding of " + falsified.input());
    }

    @Test
    void aFailedSplitInvarianceReportsThePropertyAndTheValueItFailedOn() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.splitInvariance(new OffByOneCodec(), ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.SPLIT_INVARIANCE);
        assertThat(falsified.input()).isInstanceOf(Integer.class);
        assertThat(falsified)
                .hasMessageContaining("SPLIT_INVARIANCE")
                .hasMessageContaining("from fragments")
                .hasMessageContaining("from an encoding of " + falsified.input());
    }

    @Test
    void aDecodeThatConsumesNothingFailsProgressAndTheReportNamesTheFrame() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.progress(new ConsumesNothingCodec(), ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.PROGRESS);
        assertThat(falsified.input()).isInstanceOf(byte[].class);
        assertThat(falsified)
                .hasMessageContaining("PROGRESS")
                .hasMessageContaining(Arrays.toString((byte[]) falsified.input()))
                .hasMessageContaining("consumed no bytes");
    }

    @Test
    void aDecodeThatEscapesWithAnUndeclaredExceptionFailsProgressAndTheReportNamesThatException() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.progress(new UndeclaredFailureCodec(), ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.PROGRESS);
        assertThat(falsified.input()).isInstanceOf(byte[].class);
        assertThat(falsified)
                .hasMessageContaining("PROGRESS")
                .hasMessageContaining(Arrays.toString((byte[]) falsified.input()))
                .hasMessageContaining(IllegalStateException.class.getName())
                .cause()
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aLongerSpellingOfAOneByteValueFalsifiesCanonicityAlthoughReplacingAByteNeverCould() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.canonicity(new PermissiveVarIntCodec(), ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.CANONICITY);
        assertThat((byte[]) falsified.input())
                .as("the seed that falsified it is longer than the one byte this codec would ever emit, "
                        + "which is a seed no replacement of a byte in place could have produced")
                .hasSizeGreaterThan(1);
    }

    @Test
    void aSecondFieldThatAcceptsALongerSpellingFalsifiesCanonicityAlthoughTheFirstFieldIsStrict() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.canonicity(new StrictHeadPermissiveTailCodec(), TAGGED_ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.CANONICITY);
        final byte[] seed = (byte[]) falsified.input();
        assertThat(seed)
                .as("the seed grew past the two bytes this codec emits, so a group was spelled the long way")
                .hasSizeGreaterThan(2);
        assertThat(seed[0] & 0x80)
                .as("the leading group is untouched: growing it is what the strict first field refuses, "
                        + "so only a group chosen further along could have produced this seed")
                .isZero();
    }

    @Test
    void aCodecThatSkipsAnInsertedFillerByteFailsCanonicityAlthoughNoOtherMoveReachesIt() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.canonicity(new FillerTolerantCodec(), TAGGED_ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.CANONICITY);
        assertThat((byte[]) falsified.input())
                .as("one byte longer than this codec's own encoding, which is what inserting a byte produces; "
                        + "every other move leaves a seed this codec either refuses or re-encodes unchanged")
                .hasSize(3);
    }

    @Test
    void aCodecThatFillsInAMissingTrailingFieldFailsCanonicityAlthoughNoOtherMoveReachesIt() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.canonicity(new OptionalTailCodec(), TAGGED_BYTES));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.CANONICITY);
        assertThat((byte[]) falsified.input())
                .as("one byte shorter than this codec's own encoding, which only deleting a byte produces")
                .hasSize(1);
    }

    @Test
    void aCodecThatRefusesEverySeedIsReportedAsProvingNothingRatherThanAsHolding() {
        assertThatThrownBy(() -> CodecProperties.canonicity(new RefusesEveryFrameCodec(), ONE_BYTE_NUMBERS))
                .isInstanceOf(AssertionError.class)
                .isNotInstanceOf(CodecProperties.Falsification.class)
                .hasMessageContaining("refused every one of them")
                .hasMessageContaining("proved nothing");
    }

    @Test
    void aDecodeThatStopsOneByteShortOfItsOwnEncodingFailsRoundTrip() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.roundTrip(new LeavesOneByteUnreadCodec(), ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.ROUND_TRIP);
        assertThat(falsified).hasMessageContaining("left 1 of the 2 bytes the matching encode wrote unread");
    }

    @Test
    void aDecodeThatStopsOneByteShortOfItsOwnEncodingFailsSplitInvariance() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.splitInvariance(new LeavesOneByteUnreadCodec(), ONE_BYTE_NUMBERS));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.SPLIT_INVARIANCE);
        assertThat(falsified).hasMessageContaining("from fragments left 1 of 2 bytes unread");
    }

    @Test
    void aCodecThatCanonicalizesAFloatNaNPayloadFailsRoundTripAlthoughEqualsCannotTellThemApart() {
        final Float canonicalized = Float.intBitsToFloat(Float.floatToIntBits(NAN_FLOAT_WITH_A_PAYLOAD));
        assertThat(Objects.deepEquals(canonicalized, NAN_FLOAT_WITH_A_PAYLOAD))
                .as("Float.equals folds every NaN payload together, so only a raw-bit comparison sees this")
                .isTrue();

        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.roundTrip(new NaNCanonicalizingFloatCodec(),
                        random -> NAN_FLOAT_WITH_A_PAYLOAD));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.ROUND_TRIP);
        assertThat(falsified).hasMessageContaining("a decode returned NaN from an encoding of NaN");
    }

    @Test
    void aCodecThatCanonicalizesADoubleNaNPayloadFailsRoundTripAlthoughEqualsCannotTellThemApart() {
        final Double canonicalized = Double.longBitsToDouble(Double.doubleToLongBits(NAN_DOUBLE_WITH_A_PAYLOAD));
        assertThat(Objects.deepEquals(canonicalized, NAN_DOUBLE_WITH_A_PAYLOAD))
                .as("Double.equals folds every NaN payload together, so only a raw-bit comparison sees this")
                .isTrue();

        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.roundTrip(new NaNCanonicalizingDoubleCodec(),
                        random -> NAN_DOUBLE_WITH_A_PAYLOAD));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.ROUND_TRIP);
        assertThat(falsified).hasMessageContaining("a decode returned NaN from an encoding of NaN");
    }

    @Test
    void aCodecThatReadsNothingFromAFrameLongerThanItEverEmitsFailsProgress() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.progress(new ReadsNothingFromALongFrameCodec(), BYTES));

        assertThat(falsified.property()).isEqualTo(CodecProperties.Property.PROGRESS);
        assertThat((byte[]) falsified.input())
                .as("longer than this codec's own encoding and every perturbation of it, so the frame that "
                        + "caught it can only have come from the arbitrary-bytes third of the seeds")
                .hasSizeGreaterThan(ReadsNothingFromALongFrameCodec.SHORT_FRAME);
    }

    @Test
    void aValueTheCodecRefusesToEncodeIsBlamedOnTheValueSourceRatherThanReportedAsAFalsifiedProperty() {
        final List<BiConsumer<Codec<Integer>, CodecProperties.Values<Integer>>> checks = everyCheck();
        for (final BiConsumer<Codec<Integer>, CodecProperties.Values<Integer>> check : checks) {
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> check.accept(new RefusesLargeValuesCodec(),
                            random -> RefusesLargeValuesCodec.LIMIT + 1))
                    .withMessageContaining("a value source produced " + (RefusesLargeValuesCodec.LIMIT + 1))
                    .withMessageContaining("mistake in the calling code")
                    .withCauseInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void anErrorRaisedWhileCheckingIsRaisedAsItselfRatherThanReportedAsAFalsifiedProperty() {
        assertThatThrownBy(() -> CodecProperties.roundTrip(new RunsOutOfMemoryCodec(), ONE_BYTE_NUMBERS))
                .isInstanceOf(OutOfMemoryError.class)
                .isNotInstanceOf(CodecProperties.Falsification.class)
                .hasMessageContaining("an allocation this decode could not make");
    }

    @Test
    void aFailedRoundTripOverStringsQuotesTheValueItFailedOn() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.roundTrip(new AppendingStringCodec(), random -> "label"));

        assertThat(falsified.input()).isEqualTo("label");
        assertThat(falsified).hasMessageContaining("\"label!\" from an encoding of \"label\"");
    }

    @Test
    void aValueTooLargeToSpellOutIsRenderedAsItsFirstElementsAndItsRealLength() {
        final CodecProperties.Falsification falsified = falsificationOf(
                () -> CodecProperties.roundTrip(new FlipsOneBitOfAByteArrayCodec(), random -> {
                    final byte[] value = new byte[LARGE_VALUE_BYTES];
                    random.nextBytes(value);
                    return value;
                }));

        assertThat(falsified.getMessage())
                .as("a value spelled out in full would run to five figures of characters, and a report is "
                        + "built at the moment an allocation may already have failed")
                .contains(", ...] (" + LARGE_VALUE_BYTES + " bytes in all)")
                .hasSizeLessThan(2000);
    }

    @Test
    void twoRunsOfTheSameCheckReportTheSameTrialAndTheSameInput() {
        final CodecProperties.Falsification first =
                falsificationOf(() -> CodecProperties.canonicity(new PermissiveFlaggedCodec(), FLAGGED));
        final CodecProperties.Falsification second =
                falsificationOf(() -> CodecProperties.canonicity(new PermissiveFlaggedCodec(), FLAGGED));

        assertThat(second.trial()).isEqualTo(first.trial());
        assertThat((byte[]) second.input()).isEqualTo((byte[]) first.input());
    }

    @Test
    void aSeedGivenOnTheCommandLineReplacesTheDefaultAndIsReportedBack() {
        System.setProperty(CodecProperties.SEED_PROPERTY, "424242");
        try {
            final CodecProperties.Falsification falsified =
                    falsificationOf(() -> CodecProperties.canonicity(new PermissiveFlaggedCodec(), FLAGGED));

            assertThat(falsified.seed()).isEqualTo(424242L);
            assertThat(falsified).hasMessageContaining("-D" + CodecProperties.SEED_PROPERTY + "=424242");
        } finally {
            System.clearProperty(CodecProperties.SEED_PROPERTY);
        }
    }

    @Test
    void aSeedOfRandomDrawsAFreshOneOnEveryRunAndReportsTheOneItDrew() {
        System.setProperty(CodecProperties.SEED_PROPERTY, CodecProperties.RANDOM_SEED);
        try {
            final CodecProperties.Falsification first =
                    falsificationOf(() -> CodecProperties.canonicity(new PermissiveFlaggedCodec(), FLAGGED));
            final CodecProperties.Falsification second =
                    falsificationOf(() -> CodecProperties.canonicity(new PermissiveFlaggedCodec(), FLAGGED));

            assertThat(second.seed()).isNotEqualTo(first.seed());
            assertThat(first).hasMessageContaining("-D" + CodecProperties.SEED_PROPERTY + "=" + first.seed());
        } finally {
            System.clearProperty(CodecProperties.SEED_PROPERTY);
        }
    }

    @Test
    void theReproductionLineNamesTheTrialCountAsWellAsTheSeed() {
        System.setProperty(CodecProperties.TRIALS_PROPERTY, "25");
        try {
            final CodecProperties.Falsification falsified =
                    falsificationOf(() -> CodecProperties.roundTrip(new OffByOneCodec(), ONE_BYTE_NUMBERS));

            assertThat(falsified.trials()).isEqualTo(25);
            assertThat(falsified).hasMessageContaining("-D" + CodecProperties.SEED_PROPERTY + "="
                    + CodecProperties.DEFAULT_SEED + " -D" + CodecProperties.TRIALS_PROPERTY + "=25");
        } finally {
            System.clearProperty(CodecProperties.TRIALS_PROPERTY);
        }
    }

    @Test
    void aTrialCountThatProvesNothingIsRefusedBeforeAnythingIsChecked() {
        System.setProperty(CodecProperties.TRIALS_PROPERTY, "0");
        try {
            assertThatThrownBy(() -> CodecProperties.roundTrip(new CanonicalFlaggedCodec(), FLAGGED))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("proves nothing");
        } finally {
            System.clearProperty(CodecProperties.TRIALS_PROPERTY);
        }
    }

    @Test
    void aTrialCountPastTheMaximumIsRefusedRatherThanRunningTheCounterPastItsEnd() {
        System.setProperty(CodecProperties.TRIALS_PROPERTY, String.valueOf(Integer.MAX_VALUE));
        try {
            assertThatThrownBy(() -> CodecProperties.roundTrip(new CanonicalFlaggedCodec(), FLAGGED))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("the maximum is " + CodecProperties.MAX_TRIALS);
        } finally {
            System.clearProperty(CodecProperties.TRIALS_PROPERTY);
        }
    }

    @Test
    void aTrialCountThatIsNotANumberIsRefusedBeforeAnythingIsChecked() {
        System.setProperty(CodecProperties.TRIALS_PROPERTY, "maybe");
        try {
            assertThatThrownBy(() -> CodecProperties.roundTrip(new CanonicalFlaggedCodec(), FLAGGED))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(CodecProperties.TRIALS_PROPERTY)
                    .hasMessageContaining("maybe");
        } finally {
            System.clearProperty(CodecProperties.TRIALS_PROPERTY);
        }
    }

    @Test
    void aSeedThatIsNotANumberIsRefusedWithTheNameOfThePropertyThatCarriedIt() {
        System.setProperty(CodecProperties.SEED_PROPERTY, "yesterday");
        try {
            assertThatThrownBy(() -> CodecProperties.roundTrip(new CanonicalFlaggedCodec(), FLAGGED))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(CodecProperties.SEED_PROPERTY)
                    .hasMessageContaining("yesterday");
        } finally {
            System.clearProperty(CodecProperties.SEED_PROPERTY);
        }
    }

    @Test
    void everyCheckRefusesANullCodec() {
        final List<BiConsumer<Codec<Flagged>, CodecProperties.Values<Flagged>>> checks = everyCheck();
        for (final BiConsumer<Codec<Flagged>, CodecProperties.Values<Flagged>> check : checks) {
            assertThatNullPointerException()
                    .isThrownBy(() -> check.accept(null, FLAGGED))
                    .withMessageContaining("codec");
        }
    }

    @Test
    void everyCheckRefusesANullValueSource() {
        final List<BiConsumer<Codec<Flagged>, CodecProperties.Values<Flagged>>> checks = everyCheck();
        for (final BiConsumer<Codec<Flagged>, CodecProperties.Values<Flagged>> check : checks) {
            assertThatNullPointerException()
                    .isThrownBy(() -> check.accept(new CanonicalFlaggedCodec(), null))
                    .withMessageContaining("values");
        }
    }

    @Test
    void aValueSourceThatReturnsNullIsRefusedRatherThanCheckedAsAValue() {
        final List<BiConsumer<Codec<Flagged>, CodecProperties.Values<Flagged>>> checks = everyCheck();
        for (final BiConsumer<Codec<Flagged>, CodecProperties.Values<Flagged>> check : checks) {
            assertThatNullPointerException()
                    .isThrownBy(() -> check.accept(new CanonicalFlaggedCodec(), random -> null))
                    .withMessageContaining("a value source returned null");
        }
    }

    private static <T> List<BiConsumer<Codec<T>, CodecProperties.Values<T>>> everyCheck() {
        return List.of(CodecProperties::roundTrip, CodecProperties::canonicity, CodecProperties::splitInvariance,
                CodecProperties::progress, CodecProperties::checkAll);
    }

    private static CodecProperties.Falsification falsificationOf(final ThrowingCallable check) {
        final CodecProperties.Falsification falsified =
                catchThrowableOfType(CodecProperties.Falsification.class, check);
        assertThat(falsified).as("the check was expected to report a falsification and reported none").isNotNull();
        return falsified;
    }

    private static int permissiveVarInt(final PacketBuffer buffer) {
        int result = 0;
        for (int group = 0; group < 5; group++) {
            final byte read = buffer.readByte();
            result |= (read & 0x7f) << (group * 7);
            if ((read & 0x80) == 0) {
                break;
            }
        }
        return result;
    }

    private record Flagged(boolean flag, @NotNull String label) {
    }

    private record Tagged(int tag, int number) {
    }

    private static final class CanonicalFlaggedCodec implements Codec<Flagged> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Flagged value) {
            buffer.writeBoolean(value.flag());
            buffer.writeString(value.label());
        }

        @Override
        public @NotNull Flagged decode(final @NotNull PacketBuffer buffer) {
            return new Flagged(buffer.readBoolean(), buffer.readString(LABEL_MAX_BYTES));
        }
    }

    // Byte for byte the encoder above; only the flag's decoder differs, reading any non-zero byte as
    // true. The other three properties still hold because of that: a value it wrote survives its own
    // decode unchanged, whether the bytes arrive together or one at a time, and every decode still
    // consumes bytes or refuses the frame. What is wrong with it is that true has 255 spellings.
    private static final class PermissiveFlaggedCodec implements Codec<Flagged> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Flagged value) {
            buffer.writeByte((byte) (value.flag() ? 1 : 0));
            buffer.writeString(value.label());
        }

        @Override
        public @NotNull Flagged decode(final @NotNull PacketBuffer buffer) {
            return new Flagged(buffer.readByte() != 0, buffer.readString(LABEL_MAX_BYTES));
        }
    }

    // Accepts a number spelled in more bytes than it needs and always writes the short spelling. Its
    // values fit in one byte, so replacing a byte in place only ever produces a seed it decodes
    // canonically or refuses outright; a seed that falsifies it has to be longer than the encoder
    // would emit, which only an insertion or a re-spelled variable-length group can produce.
    private static final class PermissiveVarIntCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return permissiveVarInt(buffer);
        }
    }

    // The permissive read sits behind a strict one. readVarInt refuses a leading group spelled long,
    // so growing the front of a seed only ever gets it skipped; the second group is the one that has
    // to be reached, and it is reached by nothing that always pads the first.
    private static final class StrictHeadPermissiveTailCodec implements Codec<Tagged> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Tagged value) {
            buffer.writeVarInt(value.tag());
            buffer.writeVarInt(value.number());
        }

        @Override
        public @NotNull Tagged decode(final @NotNull PacketBuffer buffer) {
            final int tag = buffer.readVarInt();
            return new Tagged(tag, permissiveVarInt(buffer));
        }
    }

    // Writes the number with its top bit set and skips any byte without one, so a byte inserted in
    // front of the number is swallowed. A group grown the long way cannot reach it: the only byte
    // whose continuation bit is clear is the strict tag, and growing that one is refused.
    private static final class FillerTolerantCodec implements Codec<Tagged> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Tagged value) {
            buffer.writeVarInt(value.tag());
            buffer.writeByte((byte) (0x80 | value.number()));
        }

        @Override
        public @NotNull Tagged decode(final @NotNull PacketBuffer buffer) {
            final int tag = buffer.readVarInt();
            int read = buffer.readByte() & 0xff;
            while ((read & 0x80) == 0) {
                read = buffer.readByte() & 0xff;
            }
            return new Tagged(tag, read & 0x7f);
        }
    }

    // Two fixed bytes out, and a decode that invents the second one when the frame ends early. Only a
    // deleted byte reaches that: anything the same length or longer re-encodes to the bytes it
    // consumed.
    private static final class OptionalTailCodec implements Codec<Tagged> {

        private static final int MISSING = 0;

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Tagged value) {
            buffer.writeByte((byte) value.tag());
            buffer.writeByte((byte) value.number());
        }

        @Override
        public @NotNull Tagged decode(final @NotNull PacketBuffer buffer) {
            final int tag = buffer.readByte() & 0xff;
            return new Tagged(tag, buffer.readableBytes() > 0 ? buffer.readByte() & 0xff : MISSING);
        }
    }

    // Stands in for a codec whose frames carry a header so wide that no generated seed is ever one of
    // its encodings: canonicity has nothing to compare and must say so rather than hold vacuously.
    private static final class RefusesEveryFrameCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            throw new ProtocolViolationException(Diagnostics.BUFFER_UNDERRUN,
                    "These bytes are not an encoding of anything this codec reads.");
        }
    }

    private static final class OffByOneCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarInt() + 1;
        }
    }

    private static final class LeavesOneByteUnreadCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
            buffer.writeByte((byte) 0);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarInt();
        }
    }

    private static final class NaNCanonicalizingFloatCodec implements Codec<Float> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Float value) {
            buffer.writeInt(Float.floatToIntBits(value));
        }

        @Override
        public @NotNull Float decode(final @NotNull PacketBuffer buffer) {
            return Float.intBitsToFloat(buffer.readInt());
        }
    }

    private static final class NaNCanonicalizingDoubleCodec implements Codec<Double> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Double value) {
            buffer.writeLong(Double.doubleToLongBits(value));
        }

        @Override
        public @NotNull Double decode(final @NotNull PacketBuffer buffer) {
            return Double.longBitsToDouble(buffer.readLong());
        }
    }

    // One byte out, so every seed built from its own encodings is at most three bytes long. The frame
    // it reads nothing from is longer than that, and only the arbitrary-bytes seeds are.
    private static final class ReadsNothingFromALongFrameCodec implements Codec<Integer> {

        private static final int SHORT_FRAME = 4;

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeByte((byte) (int) value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            if (buffer.readableBytes() > SHORT_FRAME) {
                return 0;
            }
            return buffer.readByte() & 0xff;
        }
    }

    private static final class RefusesLargeValuesCodec implements Codec<Integer> {

        private static final int LIMIT = 100;

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            if (value > LIMIT) {
                throw new IllegalArgumentException("this codec carries values up to " + LIMIT + ", not " + value);
            }
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return buffer.readVarInt();
        }
    }

    private static final class RunsOutOfMemoryCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            throw new OutOfMemoryError("an allocation this decode could not make");
        }
    }

    private static final class AppendingStringCodec implements Codec<String> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull String value) {
            buffer.writeString(value);
        }

        @Override
        public @NotNull String decode(final @NotNull PacketBuffer buffer) {
            return buffer.readString(LABEL_MAX_BYTES) + "!";
        }
    }

    private static final class FlipsOneBitOfAByteArrayCodec implements Codec<byte[]> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final byte @NotNull [] value) {
            buffer.writeByteArray(value);
        }

        @Override
        public byte @NotNull [] decode(final @NotNull PacketBuffer buffer) {
            final byte[] read = buffer.readByteArray(LARGE_VALUE_BYTES);
            read[0] ^= 1;
            return read;
        }
    }

    private static final class ConsumesNothingCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            return 0;
        }
    }

    private static final class UndeclaredFailureCodec implements Codec<Integer> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Integer value) {
            buffer.writeVarInt(value);
        }

        @Override
        public @NotNull Integer decode(final @NotNull PacketBuffer buffer) {
            throw new IllegalStateException("a decode that answers malformed input with this is the defect");
        }
    }
}
